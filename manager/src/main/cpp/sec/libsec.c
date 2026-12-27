/*
 * libsec.c — Axter 全局安全设置 · 文件层禁写（LD_PRELOAD）
 *
 * 作用：拦截写类文件系统调用，命中策略里的 `path=<前缀>` 时返回 EACCES（默认），
 * 读类调用一律放行。日志追加到 <security>/log/deny.log（与命令层共用格式：
 * `<epoch>\t<类型>\t<说明>`）。
 *
 * 约定与约束：
 *  - 必须排在 LD_PRELOAD 最前面（先看用户原始路径，再交给 ShimMount 的映射层）；
 *  - 一律经 dlsym(RTLD_NEXT) 转发给下一层（ShimMount 或 libc），不能直接 syscall，
 *    否则会绕掉 ShimMount 的映射；
 *  - hook 内部读策略 / 写日志只用原始 syscall（openat/read/write/close），
 *    并用线程内标志防重入；
 *  - 路径归一化：相对路径按 AT_FDCWD(cwd) / dirfd(/proc/self/fd) 补全 →
 *    词法归一（. / .. / 重复斜杠）→ 别名（/sdcard、/storage/self/primary →
 *    /storage/emulated/0）→ 父目录 realpath（解软链）再拼最后一段；
 *  - 策略按 mtime+size 缓存，policy.conf 改了立刻热生效。
 */

#define _GNU_SOURCE

#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/xattr.h>
#include <time.h>
#include <unistd.h>

#ifndef PATH_MAX
#define PATH_MAX 4096
#endif

#define SEC_DEF_POLICY "/data/user_de/0/com.android.shell/axeron/security/policy.conf"
#define SEC_DEF_LOG    "/data/user_de/0/com.android.shell/axeron/security/log/deny.log"
#define SEC_MAX_PATHS  256
#define SEC_READ_CAP   (256 * 1024)

/* ------------------------------------------------------------------ 状态 */

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static char *g_paths[SEC_MAX_PATHS];
static int g_path_count = 0;
static int g_pol_loaded = 0;
static long long g_pol_mtime = 0;
static long long g_pol_size = -1;

/* 线程内重入标志：命中后调用真函数会再次进入 hook，直接放过即可。
 *
 * 【v5.8】原来用 `__thread`：target API 28 时 clang 走 emulated TLS，
 * 生成未解析符号 `__emutls_get_address`（-nostdlib 没链接 compiler-rt），
 * BIND_NOW 下 linker 直接拒绝加载整个 .so → 带 LD_PRELOAD 的 sh 全起不来。
 * 改用 pthread_key（bionic 自带，不依赖 ELF TLS），各 API 版本都兼容。 */
static pthread_key_t g_tls_key;
static pthread_once_t g_tls_once = PTHREAD_ONCE_INIT;
static void sec_tls_init(void) { (void)pthread_key_create(&g_tls_key, NULL); }
static int sec_in_hook(void) {
    pthread_once(&g_tls_once, sec_tls_init);
    return pthread_getspecific(g_tls_key) != NULL;
}
static void sec_set_in_hook(int on) {
    pthread_once(&g_tls_once, sec_tls_init);
    (void)pthread_setspecific(g_tls_key, on ? (void *)1 : NULL);
}

/* ------------------------------------------------------------- 原始 syscall */

static int raw_open(const char *path, int flags, int mode) {
    return (int)syscall(SYS_openat, AT_FDCWD, path, flags, mode);
}

static long raw_read(int fd, void *buf, size_t n) {
    return (long)syscall(SYS_read, fd, buf, n);
}

static long raw_write(int fd, const void *buf, size_t n) {
    return (long)syscall(SYS_write, fd, buf, n);
}

static int raw_close(int fd) {
    return (int)syscall(SYS_close, fd);
}

static char *sec_read_all(const char *path, size_t cap, size_t *out_len) {
    int fd = raw_open(path, O_RDONLY | O_CLOEXEC, 0);
    if (fd < 0) return NULL;
    char *buf = (char *)malloc(cap + 1);
    if (!buf) {
        raw_close(fd);
        return NULL;
    }
    size_t n = 0;
    for (;;) {
        if (n >= cap) break;
        long r = raw_read(fd, buf + n, cap - n);
        if (r <= 0) break;
        n += (size_t)r;
    }
    raw_close(fd);
    buf[n] = 0;
    if (out_len) *out_len = n;
    return buf;
}

/* ------------------------------------------------------------ 路径归一化 */

/* 词法归一：就地折叠 //、/./，解 /../（不碰软链） */
static void sec_lexnorm(char *p) {
    char *w = p;
    const char *r = p;
    while (*r) {
        if (*r != '/') {
            *w++ = *r++;
            continue;
        }
        while (*r == '/') r++;
        if (!*r) break;
        const char *start = r;
        while (*r && *r != '/') r++;
        size_t len = (size_t)(r - start);
        if (len == 1 && start[0] == '.') continue;
        if (len == 2 && start[0] == '.' && start[1] == '.') {
            if (w > p) {
                w--;
                while (w > p && *w != '/') w--;
            }
            continue;
        }
        *w++ = '/';
        memmove(w, start, len);
        w += len;
    }
    if (w == p) *w++ = '/';
    *w = 0;
}

/* 别名：/sdcard、/mnt/sdcard、/storage/self/primary → /storage/emulated/0 */
static void sec_alias(char *p) {
    static const char *const FROM[] = { "/sdcard", "/mnt/sdcard", "/storage/self/primary" };
    const char *to = "/storage/emulated/0";
    for (size_t i = 0; i < sizeof(FROM) / sizeof(FROM[0]); i++) {
        size_t fl = strlen(FROM[i]);
        if (strncmp(p, FROM[i], fl) == 0 && (p[fl] == 0 || p[fl] == '/')) {
            char tmp[PATH_MAX];
            int n = snprintf(tmp, sizeof tmp, "%s%s", to, p + fl);
            if (n > 0 && (size_t)n < sizeof tmp) strcpy(p, tmp);
            return;
        }
    }
}

/* 相对路径 → 绝对路径（dirfd 由 /proc/self/fd/<n> 还原） */
static int sec_make_abs(int dirfd, const char *in, char *out, size_t outsz) {
    if (!in || !*in) return -1;
    if (in[0] == '/') {
        size_t il = strlen(in);
        if (il + 1 > outsz) return -1;
        memcpy(out, in, il + 1);
        return 0;
    }
    char base[PATH_MAX];
    if (dirfd == AT_FDCWD) {
        if (!getcwd(base, sizeof base)) return -1;
    } else {
        char linkp[64];
        snprintf(linkp, sizeof linkp, "/proc/self/fd/%d", dirfd);
        ssize_t n = readlink(linkp, base, sizeof base - 1);
        if (n <= 0) return -1;
        base[n] = 0;
    }
    size_t bl = strlen(base), il = strlen(in);
    if (bl + 1 + il + 1 > outsz) return -1;
    memcpy(out, base, bl);
    out[bl] = '/';
    memcpy(out + bl + 1, in, il + 1);
    return 0;
}

/*
 * 归一化入口：dirfd + 原始路径 → 归一化绝对路径。
 * 失败返回 -1（调用方按「不命中」处理）。
 */
static int sec_normalize(int dirfd, const char *in, char *out, size_t outsz) {
    char abs[PATH_MAX];
    if (sec_make_abs(dirfd, in, abs, sizeof abs) != 0) return -1;
    sec_lexnorm(abs);
    sec_alias(abs);

    char *slash = strrchr(abs, '/');
    if (!slash) return -1;
    if (slash == abs) { /* 根目录 */
        int n = snprintf(out, outsz, "%s", abs);
        return (n > 0 && (size_t)n < outsz) ? 0 : -1;
    }
    *slash = 0;
    const char *base = slash + 1;
    char rp[PATH_MAX];
    int n;
    if (realpath(abs, rp) != NULL) {
        if (strcmp(rp, "/") == 0) n = snprintf(out, outsz, "/%s", base);
        else n = snprintf(out, outsz, "%s/%s", rp, base);
        return (n > 0 && (size_t)n < outsz) ? 0 : -1;
    }
    /* 父目录不存在（例如写入一个还没建的目录）→ 退回词法结果 */
    *slash = '/';
    n = snprintf(out, outsz, "%s", abs);
    return (n > 0 && (size_t)n < outsz) ? 0 : -1;
}

/* --------------------------------------------------------------- 策略加载 */

static const char *sec_policy_path(void) {
    const char *p = getenv("AXM_SEC_POLICY");
    if (p && *p) return p;
    return SEC_DEF_POLICY;
}

static void sec_clear_paths_locked(void) {
    for (int i = 0; i < g_path_count; i++) {
        free(g_paths[i]);
        g_paths[i] = NULL;
    }
    g_path_count = 0;
}

static void sec_load_policy_locked(void) {
    const char *pf = sec_policy_path();
    struct stat st;
    if (stat(pf, &st) != 0) {
        if (g_pol_loaded) sec_clear_paths_locked();
        g_pol_loaded = 1;
        g_pol_mtime = -1;
        g_pol_size = -1;
        return;
    }
    if (g_pol_loaded &&
        (long long)st.st_mtime == g_pol_mtime &&
        (long long)st.st_size == g_pol_size) {
        return;
    }
    size_t len = 0;
    char *buf = sec_read_all(pf, SEC_READ_CAP, &len);
    sec_clear_paths_locked();
    g_pol_loaded = 1;
    g_pol_mtime = (long long)st.st_mtime;
    g_pol_size = (long long)st.st_size;
    if (!buf) return;

    char *p = buf;
    while (*p) {
        char *nl = strchr(p, '\n');
        if (nl) *nl = 0;
        size_t l = strlen(p);
        while (l > 0 && p[l - 1] == '\r') p[--l] = 0;
        if (strncmp(p, "path=", 5) == 0) {
            char *v = p + 5;
            while (*v == ' ' || *v == '\t') v++;
            char *e = v + strlen(v);
            while (e > v && (e[-1] == ' ' || e[-1] == '\t')) *--e = 0;
            if (*v == '/' && g_path_count < SEC_MAX_PATHS) {
                char norm[PATH_MAX];
                if (sec_normalize(AT_FDCWD, v, norm, sizeof norm) == 0) {
                    int dup = 0;
                    for (int i = 0; i < g_path_count; i++) {
                        if (strcmp(g_paths[i], norm) == 0) {
                            dup = 1;
                            break;
                        }
                    }
                    if (!dup) {
                        char *cp = strdup(norm);
                        if (cp) g_paths[g_path_count++] = cp;
                    }
                }
            }
        }
        if (!nl) break;
        p = nl + 1;
    }
    free(buf);
}

static int sec_match_locked(const char *norm) {
    for (int i = 0; i < g_path_count; i++) {
        const char *p = g_paths[i];
        size_t n = strlen(p);
        if (n > 0 && strncmp(norm, p, n) == 0 && (norm[n] == 0 || norm[n] == '/')) {
            return 1;
        }
    }
    return 0;
}

/* ------------------------------------------------------------------- 日志 */

static void sec_log_locked(const char *op, const char *norm) {
    const char *lp = getenv("AXM_SEC_LOG");
    char pathbuf[PATH_MAX];
    if (!lp || !*lp) {
        const char *pf = sec_policy_path();
        const char *slash = strrchr(pf, '/');
        if (slash) {
            size_t dl = (size_t)(slash - pf);
            if (dl + 16 < sizeof pathbuf) {
                memcpy(pathbuf, pf, dl);
                strcpy(pathbuf + dl, "/log/deny.log");
                lp = pathbuf;
            }
        }
    }
    if (!lp || !*lp) lp = SEC_DEF_LOG;

    /* 限速：同一秒最多 50 条 */
    static time_t last_sec = 0;
    static int cnt = 0;
    time_t now = time(NULL);
    if (now == last_sec) {
        if (++cnt > 50) return;
    } else {
        last_sec = now;
        cnt = 1;
    }

    int fd = raw_open(lp, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    if (fd < 0) return;
    char line[PATH_MAX + 64];
    int n = snprintf(line, sizeof line, "%ld\tpath\t%s %s\n", (long)now, op, norm);
    if (n > 0) {
        size_t len = (size_t)n < sizeof line ? (size_t)n : sizeof line - 1;
        raw_write(fd, line, len);
    }
    raw_close(fd);
}

/* --------------------------------------------------------------- 命中判定 */

/*
 * 写类操作命中检查：返回 1 = 拒绝（EACCES），0 = 放行。
 * 只对写类操作调用（读类不判）。
 */
static int sec_check(int dirfd, const char *path, const char *op) {
    if (!path || sec_in_hook()) return 0;
    sec_set_in_hook(1);
    int denied = 0;
    pthread_mutex_lock(&g_lock);
    sec_load_policy_locked();
    if (g_path_count > 0) {
        char norm[PATH_MAX];
        if (sec_normalize(dirfd, path, norm, sizeof norm) == 0 && sec_match_locked(norm)) {
            sec_log_locked(op, norm);
            denied = 1;
        }
    }
    pthread_mutex_unlock(&g_lock);
    sec_set_in_hook(0);
    return denied;
}

static int sec_is_write_open(int flags) {
    int w = O_WRONLY | O_RDWR | O_CREAT | O_TRUNC | O_APPEND;
#ifdef O_TMPFILE
    w |= O_TMPFILE;
#endif
    return (flags & w) != 0;
}

static int sec_is_write_mode(const char *mode) {
    if (!mode) return 0;
    return strchr(mode, 'w') != NULL || strchr(mode, 'a') != NULL || strchr(mode, '+') != NULL;
}

/* =================================================================== hooks */

int open(const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (flags & (O_CREAT
#ifdef O_TMPFILE
                 | O_TMPFILE
#endif
                 )) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, int);
        va_end(ap);
    }
    static int (*real_fn)(const char *, int, ...);
    if (!real_fn) real_fn = (int (*)(const char *, int, ...))dlsym(RTLD_NEXT, "open");
    if (sec_is_write_open(flags) && sec_check(AT_FDCWD, pathname, "open")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(pathname, flags, mode);
}

int open64(const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (flags & (O_CREAT
#ifdef O_TMPFILE
                 | O_TMPFILE
#endif
                 )) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, int);
        va_end(ap);
    }
    static int (*real_fn)(const char *, int, ...);
    if (!real_fn) real_fn = (int (*)(const char *, int, ...))dlsym(RTLD_NEXT, "open64");
    if (sec_is_write_open(flags) && sec_check(AT_FDCWD, pathname, "open64")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(pathname, flags, mode);
}

int __open_2(const char *pathname, int flags) {
    static int (*real_fn)(const char *, int);
    if (!real_fn) real_fn = (int (*)(const char *, int))dlsym(RTLD_NEXT, "__open_2");
    if (sec_is_write_open(flags) && sec_check(AT_FDCWD, pathname, "open")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(pathname, flags);
}

int openat(int dirfd, const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (flags & (O_CREAT
#ifdef O_TMPFILE
                 | O_TMPFILE
#endif
                 )) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, int);
        va_end(ap);
    }
    static int (*real_fn)(int, const char *, int, ...);
    if (!real_fn) real_fn = (int (*)(int, const char *, int, ...))dlsym(RTLD_NEXT, "openat");
    if (sec_is_write_open(flags) && sec_check(dirfd, pathname, "openat")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(dirfd, pathname, flags, mode);
}

int openat64(int dirfd, const char *pathname, int flags, ...) {
    mode_t mode = 0;
    if (flags & (O_CREAT
#ifdef O_TMPFILE
                 | O_TMPFILE
#endif
                 )) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, int);
        va_end(ap);
    }
    static int (*real_fn)(int, const char *, int, ...);
    if (!real_fn) real_fn = (int (*)(int, const char *, int, ...))dlsym(RTLD_NEXT, "openat64");
    if (sec_is_write_open(flags) && sec_check(dirfd, pathname, "openat64")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(dirfd, pathname, flags, mode);
}

int __openat_2(int dirfd, const char *pathname, int flags) {
    static int (*real_fn)(int, const char *, int);
    if (!real_fn) real_fn = (int (*)(int, const char *, int))dlsym(RTLD_NEXT, "__openat_2");
    if (sec_is_write_open(flags) && sec_check(dirfd, pathname, "openat")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(dirfd, pathname, flags);
}

int creat(const char *pathname, mode_t mode) {
    static int (*real_fn)(const char *, mode_t);
    if (!real_fn) real_fn = (int (*)(const char *, mode_t))dlsym(RTLD_NEXT, "creat");
    if (sec_check(AT_FDCWD, pathname, "creat")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(pathname, mode);
}

FILE *fopen(const char *pathname, const char *mode) {
    static FILE *(*real_fn)(const char *, const char *);
    if (!real_fn) real_fn = (FILE * (*)(const char *, const char *)) dlsym(RTLD_NEXT, "fopen");
    if (sec_is_write_mode(mode) && sec_check(AT_FDCWD, pathname, "fopen")) {
        errno = EACCES;
        return NULL;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return NULL;
    }
    return real_fn(pathname, mode);
}

FILE *fopen64(const char *pathname, const char *mode) {
    static FILE *(*real_fn)(const char *, const char *);
    if (!real_fn) real_fn = (FILE * (*)(const char *, const char *)) dlsym(RTLD_NEXT, "fopen64");
    if (sec_is_write_mode(mode) && sec_check(AT_FDCWD, pathname, "fopen64")) {
        errno = EACCES;
        return NULL;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return NULL;
    }
    return real_fn(pathname, mode);
}

int mkdir(const char *pathname, mode_t mode) {
    static int (*real_fn)(const char *, mode_t);
    if (!real_fn) real_fn = (int (*)(const char *, mode_t))dlsym(RTLD_NEXT, "mkdir");
    if (sec_check(AT_FDCWD, pathname, "mkdir")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(pathname, mode);
}

int mkdirat(int dirfd, const char *pathname, mode_t mode) {
    static int (*real_fn)(int, const char *, mode_t);
    if (!real_fn) real_fn = (int (*)(int, const char *, mode_t))dlsym(RTLD_NEXT, "mkdirat");
    if (sec_check(dirfd, pathname, "mkdirat")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(dirfd, pathname, mode);
}

int rmdir(const char *pathname) {
    static int (*real_fn)(const char *);
    if (!real_fn) real_fn = (int (*)(const char *))dlsym(RTLD_NEXT, "rmdir");
    if (sec_check(AT_FDCWD, pathname, "rmdir")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(pathname);
}

int unlink(const char *pathname) {
    static int (*real_fn)(const char *);
    if (!real_fn) real_fn = (int (*)(const char *))dlsym(RTLD_NEXT, "unlink");
    if (sec_check(AT_FDCWD, pathname, "unlink")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(pathname);
}

int unlinkat(int dirfd, const char *pathname, int flags) {
    static int (*real_fn)(int, const char *, int);
    if (!real_fn) real_fn = (int (*)(int, const char *, int))dlsym(RTLD_NEXT, "unlinkat");
    if (sec_check(dirfd, pathname, "unlinkat")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(dirfd, pathname, flags);
}

int rename(const char *oldpath, const char *newpath) {
    static int (*real_fn)(const char *, const char *);
    if (!real_fn) real_fn = (int (*)(const char *, const char *))dlsym(RTLD_NEXT, "rename");
    if ((sec_check(AT_FDCWD, oldpath, "rename") || sec_check(AT_FDCWD, newpath, "rename"))) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(oldpath, newpath);
}

int renameat(int olddirfd, const char *oldpath, int newdirfd, const char *newpath) {
    static int (*real_fn)(int, const char *, int, const char *);
    if (!real_fn) real_fn = (int (*)(int, const char *, int, const char *))dlsym(RTLD_NEXT, "renameat");
    if ((sec_check(olddirfd, oldpath, "renameat") || sec_check(newdirfd, newpath, "renameat"))) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(olddirfd, oldpath, newdirfd, newpath);
}

int renameat2(int olddirfd, const char *oldpath, int newdirfd, const char *newpath, unsigned int flags) {
    static int (*real_fn)(int, const char *, int, const char *, unsigned int);
    if (!real_fn) real_fn = (int (*)(int, const char *, int, const char *, unsigned int))dlsym(RTLD_NEXT, "renameat2");
    if ((sec_check(olddirfd, oldpath, "renameat2") || sec_check(newdirfd, newpath, "renameat2"))) {
        errno = EACCES;
        return -1;
    }
    if (real_fn) return real_fn(olddirfd, oldpath, newdirfd, newpath, flags);
    /* bionic 老系统没有 renameat2：退到 renameat（flags 通常为 0） */
    static int (*fallback)(int, const char *, int, const char *);
    if (!fallback) fallback = (int (*)(int, const char *, int, const char *))dlsym(RTLD_NEXT, "renameat");
    if (!fallback) {
        errno = ENOSYS;
        return -1;
    }
    return fallback(olddirfd, oldpath, newdirfd, newpath);
}

int link(const char *oldpath, const char *newpath) {
    static int (*real_fn)(const char *, const char *);
    if (!real_fn) real_fn = (int (*)(const char *, const char *))dlsym(RTLD_NEXT, "link");
    if ((sec_check(AT_FDCWD, oldpath, "link") || sec_check(AT_FDCWD, newpath, "link"))) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(oldpath, newpath);
}

int linkat(int olddirfd, const char *oldpath, int newdirfd, const char *newpath, int flags) {
    static int (*real_fn)(int, const char *, int, const char *, int);
    if (!real_fn) real_fn = (int (*)(int, const char *, int, const char *, int))dlsym(RTLD_NEXT, "linkat");
    if ((sec_check(olddirfd, oldpath, "linkat") || sec_check(newdirfd, newpath, "linkat"))) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(olddirfd, oldpath, newdirfd, newpath, flags);
}

int symlink(const char *target, const char *linkpath) {
    static int (*real_fn)(const char *, const char *);
    if (!real_fn) real_fn = (int (*)(const char *, const char *))dlsym(RTLD_NEXT, "symlink");
    if (sec_check(AT_FDCWD, linkpath, "symlink")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(target, linkpath);
}

int symlinkat(const char *target, int newdirfd, const char *linkpath) {
    static int (*real_fn)(const char *, int, const char *);
    if (!real_fn) real_fn = (int (*)(const char *, int, const char *))dlsym(RTLD_NEXT, "symlinkat");
    if (sec_check(newdirfd, linkpath, "symlinkat")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(target, newdirfd, linkpath);
}

int chmod(const char *pathname, mode_t mode) {
    static int (*real_fn)(const char *, mode_t);
    if (!real_fn) real_fn = (int (*)(const char *, mode_t))dlsym(RTLD_NEXT, "chmod");
    if (sec_check(AT_FDCWD, pathname, "chmod")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(pathname, mode);
}

int fchmodat(int dirfd, const char *pathname, mode_t mode, int flags) {
    static int (*real_fn)(int, const char *, mode_t, int);
    if (!real_fn) real_fn = (int (*)(int, const char *, mode_t, int))dlsym(RTLD_NEXT, "fchmodat");
    if (sec_check(dirfd, pathname, "fchmodat")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(dirfd, pathname, mode, flags);
}

int truncate(const char *path, off_t length) {
    static int (*real_fn)(const char *, off_t);
    if (!real_fn) real_fn = (int (*)(const char *, off_t))dlsym(RTLD_NEXT, "truncate");
    if (sec_check(AT_FDCWD, path, "truncate")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(path, length);
}

int ftruncate(int fd, off_t length) {
    static int (*real_fn)(int, off_t);
    if (!real_fn) real_fn = (int (*)(int, off_t))dlsym(RTLD_NEXT, "ftruncate");
    if (fd >= 0) {
        char linkp[64];
        char buf[PATH_MAX];
        snprintf(linkp, sizeof linkp, "/proc/self/fd/%d", fd);
        ssize_t n = readlink(linkp, buf, sizeof buf - 1);
        if (n > 0) {
            buf[n] = 0;
            if (sec_check(AT_FDCWD, buf, "ftruncate")) {
                errno = EACCES;
                return -1;
            }
        }
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(fd, length);
}

int setxattr(const char *path, const char *name, const void *value, size_t size, int flags) {
    static int (*real_fn)(const char *, const char *, const void *, size_t, int);
    if (!real_fn) real_fn = (int (*)(const char *, const char *, const void *, size_t, int))dlsym(RTLD_NEXT, "setxattr");
    if (sec_check(AT_FDCWD, path, "setxattr")) {
        errno = EACCES;
        return -1;
    }
    if (!real_fn) {
        errno = ENOSYS;
        return -1;
    }
    return real_fn(path, name, value, size, flags);
}

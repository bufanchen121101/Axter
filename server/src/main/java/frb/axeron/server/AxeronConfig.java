package frb.axeron.server;

import androidx.annotation.NonNull;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;

public class AxeronConfig {

    public static final int LATEST_VERSION = 3;

    @SerializedName("version")
    public int version = LATEST_VERSION;

    @SerializedName("packages")
    public List<PackageEntry> packages = new ArrayList<>();

    public AxeronConfig() {
    }

    public AxeronConfig(@NonNull List<PackageEntry> packages) {
        this.version = LATEST_VERSION;
        this.packages = packages;
    }

    public static class PackageEntry extends ConfigPackageEntry {
        @SerializedName("uid")
        public final int uid;
        @SerializedName("flags")
        public int flags;
        @SerializedName("packages")
        public List<String> packages;
        /**
         * 【v1.6.4 · Shell API 授权管理】禁止调用的 shell API（`shell:<func>`，支持通配）。
         * 空 = 不限制（与旧行为一致）。
         */
        @SerializedName("shell_denied_apis")
        public List<String> shellDeniedApis = new ArrayList<>();
        /**
         * 【v1.6.5】该软件经本服务执行命令时的真实 uid：0 / 1000 / 2000。
         * 用包装类型：旧配置没有这个字段时读到 null → 按默认 2000 处理
         * （Gson 反序列化不会执行构造器里的初始化，所以这里必须允许 null）。
         */
        @SerializedName("shell_exec_uid")
        public Integer shellExecUid;
        /** 【v1.6.4】`newProcess` 的命令级禁止（如 `pm grant`）。 */
        @SerializedName("shell_denied_commands")
        public List<String> shellDeniedCommands = new ArrayList<>();
        /** 【v1.6.4】是否允许无法安全解析的复杂 shell 命令。 */
        @SerializedName("shell_allow_raw_shell")
        public Boolean shellAllowRawShell;
        /**
         * 【v1.6.6】是否允许任意 Binder 转发（transactRemote）。
         * 缺省 false：它可绕过逐 API 名单，必须显式打开。
         */
        @SerializedName("shell_allow_binder_transact")
        public Boolean shellAllowBinderTransact;
        public PackageEntry(int uid, int flags) {
            this.uid = uid;
            this.flags = flags;
            this.packages = new ArrayList<>();
            this.shellDeniedApis = new ArrayList<>();
            this.shellDeniedCommands = new ArrayList<>();
            this.shellExecUid = 2000;
            this.shellAllowRawShell = false;
            this.shellAllowBinderTransact = false;
        }
        /** execUid 的安全读取（null → 默认 2000）。 */
        public int shellExecUidOrDefault() {
            return shellExecUid == null ? 2000 : shellExecUid;
        }
        /** allowRawShell 的安全读取（null → false）。 */
        public boolean shellAllowRawShellOrDefault() {
            return shellAllowRawShell != null && shellAllowRawShell;
        }
        /** allowBinderTransact 的安全读取（null → false）。 */
        public boolean shellAllowBinderTransactOrDefault() {
            return shellAllowBinderTransact != null && shellAllowBinderTransact;
        }

        @Override
        public boolean isAllowed() {
            return (flags & ConfigManager.FLAG_ALLOWED) != 0;
        }

        @Override
        public boolean isDenied() {
            return (flags & ConfigManager.FLAG_DENIED) != 0;
        }
    }
}

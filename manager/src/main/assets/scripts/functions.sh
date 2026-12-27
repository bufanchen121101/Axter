#!/system/bin/sh
# 【版本标记】仅作可读标识：安装器自愈现在按「内容 sha256」比对 APK asset 与设备
# 上的 functions.sh，不再依赖这一行。改了本脚本内容时仍请顺手把数字 +1，便于排查。
# 旧文件里也含 `install_plugin` 字样，所以**绝不能**再用 `grep install_plugin` 判定。
AXM_FUNCS_REV=10
# 【自愈】AXERONDIR / AXERONVER 兜底。
#   本脚本固定位于 $AXERONDIR/bin/functions.sh，若环境变量缺失（服务端环境
#   注入失败、或经 busybox standalone 启动导致环境为空），这里按脚本自身
#   位置反推 AXERONDIR，避免 MODROOT 退化成 /plugins；AXERONVER 缺失时置 0，
#   让版本校验退化为「一律放行」而不是触发算术错误（exit 2）。
if [ -z "$AXERONDIR" ]; then
  if [ -n "$AXERONBIN" ]; then
    AXERONDIR="${AXERONBIN%/bin}"
  elif [ -n "$0" ] && [ -f "$0" ]; then
    AXERONDIR=$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)
  else
    AXERONDIR=/data/user_de/0/com.android.shell/axeron
  fi
fi
# AXERONVER 缺失时置为一个极大值，令下方版本校验
#   [ "$MODPLUGIN" -gt "$AXERONVER" ] 恒为假 → 退化为「一律放行」，
# 既不触发算术错误（避免 exit 2），也不会误拦任何新格式模块。
[ -z "$AXERONVER" ] && AXERONVER=999999999
ui_print() {
  echo "$1"
}

abort() {
  ui_print "$1"
  [ -n "$PLUGPATH" ] && rm -rf "$PLUGPATH"
  rm -rf "$TMPDIR"
  exit 1
}

print_title() {
  local len line1len line2len bar
  line1len=$(echo -n "$1" | wc -c)
  line2len=$(echo -n "$2" | wc -c)
  len=$line2len
  [ "$line1len" -gt "$line2len" ] && len=$line1len
  len=$((len + 2))
  bar=$(printf "%${len}s" | tr ' ' '*')
  ui_print "$bar"
  ui_print " $1 "
  [ "$2" ] && ui_print " $2 "
  ui_print "$bar"
}


grep_prop() {
  local REGEX="s/^$1=//p"
  shift
  local FILES=$@
  [ -z "$FILES" ] && FILES='/system/build.prop'
  cat "$FILES" 2>/dev/null | dos2unix | sed -n "$REGEX" | head -n 1
}

grep_get_prop() {
  result=$(grep_prop "$@")
  if [ -z "$result" ]; then
    # Fallback to getprop
    getprop "$1"
  else
    echo "$result"
  fi
}

#PLUGIN_INSTALLER

api_level_arch_detect() {
  API=$(grep_get_prop ro.build.version.sdk)
  ABI=$(grep_get_prop ro.product.cpu.abi)
  if [ "$ABI" = "arm64-v8a" ]; then
    ARCH=arm64
    ABI32=armeabi-v7a
    IS64BIT=true
  elif [ "$ABI" = "x86_64" ]; then
    ARCH=x64
    ABI32=x86
    IS64BIT=true
  elif [ "$ABI" = "armeabi-v7a" ]; then
    ARCH=arm
    ABI32=armeabi-v7a
    IS64BIT=false
  elif [ "$ABI" = "x86" ]; then
    ARCH=x86
    ABI32=x86
    IS64BIT=false
  elif [ "$ABI" = "riscv64" ]; then
    ARCH=riscv64
    ABI32=riscv32
    IS64BIT=true
  fi
}

set_perm() {
  chown "$2":"$3" "$1" || return 1
  chmod "$4" "$1" || return 1
}

# $1 = MODPATH
set_perm_recursive() {
  find "$1" -type d 2>/dev/null | while read -r dir; do
    set_perm "$dir" "$2" "$3" "$4" "$6"
  done
  find "$1" -type f -o -type l 2>/dev/null | while read -r file; do
    set_perm "$file" "$2" "$3" "$5" "$6"
  done
}

reset_manager() {
  local debug=$1

  print_title "Resetting AxManager"
  ui_print
  ui_print "$AXERONDIR"
  ui_print "- Removing plugins"

  for plugin in "$AXERONDIR"/plugins/*; do
      [ -d "$plugin" ] || continue

      echo "- Mark to remove $plugin"
      touch "$plugin/remove"
  done

  export CLASSPATH="${AXERONBIN}/ax_reignite.dex";
  app_process / frb.axeron.reignite.Igniter "$debug"

  rm -rf "$AXERONDIR"

  ui_print "Complete"
}

uninstall_axmanager() {
  local debug=$1
  local package=$2

  print_title "Uninstalling AxManager"
  ui_print

  for plugin in "$AXERONDIR"/plugins/*; do
      [ -d "$plugin" ] || continue

      echo "- Mark to remove $plugin"
      touch "$plugin/remove"
  done

  export CLASSPATH="${AXERONBIN}/ax_reignite.dex";
  app_process / frb.axeron.reignite.Igniter "$debug"

  rm -rf "$AXERONDIR"

  echo "GoodBye :)"

  sleep 3

  pm uninstall "$package"
  pkill -f axeron_server
}

# 【v1.4.1】把模块 id 规范成「安全的目录名」。
#
# 只做目录名安全化，**不参与任何识别判断**（模块能不能装由结构决定，见
# module_structure_supported）。之所以必须做：
#   - 旧实现直接把 module.prop 里的 id 拼进路径，id 里带空格/斜杠/中文就会拼出
#     坏路径，mkdir 失败 → 安装失败（这正是「因模块 ID 导致装不上」的来源）；
#   - id 为空时旧实现会得到 MODPATH=$MODROOT/ ，随后的 rm -rf "$MODPATH" 会
#     把整个插件目录删掉，属于危险路径。
# 合法 id（[A-Za-z0-9._-]）经过本函数保持不变，因此不影响已装模块的目录名。
sanitize_module_id() {
  local raw="$1"
  local zip="$2"
  local out
  out=$(printf '%s' "$raw" | tr -c 'a-zA-Z0-9._-' '_')
  out=$(printf '%s' "$out" | tr -s '_')
  out=$(printf '%s' "$out" | sed 's/^[._-]*//; s/[._-]*$//')
  if [ -z "$out" ]; then
    out=$(basename "$zip" 2>/dev/null | sed 's/\.zip$//' | tr -c 'a-zA-Z0-9._-' '_')
    out=$(printf '%s' "$out" | tr -s '_' | sed 's/^[._-]*//; s/[._-]*$//')
  fi
  [ -z "$out" ] && out="module_$(date +%s)"
  printf '%s' "$out"
}
# 【v1.4.1】按 Zip 内的**结构**判断是不是 shell 类模块（与模块 id 无关）。
# 只要存在下列任一结构，就认为它可以按 shell 模块安装：
# service.sh / post-fs-data.sh / action.sh / uninstall.sh / customize.sh / system/
module_structure_supported() {
  local zip="$1"
  local list
  list=$(unzip -l "$zip" 2>/dev/null)
  [ -z "$list" ] && list=$(unzip -Z1 "$zip" 2>/dev/null)
  [ -z "$list" ] && return 1
  printf '%s\n' "$list" | grep -Eq '(service\.sh|post-fs-data\.sh|action\.sh|uninstall\.sh|customize\.sh|system/)$'
}
install_plugin() {
  local AUTO_ENABLE=$1
  local COMPAT=$2
  local BACKUP=$3
  local RUNTIME=$4
  rm -rf "$TMPDIR"
  mkdir -p "$TMPDIR"
  cd "$TMPDIR" || exit
  
  api_level_arch_detect
  
  TMPPROP=$TMPDIR/module.prop
  unzip -o "$ZIPFILE" module.prop -d "$TMPDIR" >&2
  [ ! -f "$TMPPROP" ] && abort "! Error: module.prop not detected!"
  # 备份安装使用独立目录，避免与默认安装（plugins/）冲突
  local MODROOT="$AXERONDIR/plugins"
  [ "$BACKUP" = "true" ] && MODROOT="$AXERONDIR/plugins_backup"
  # 运行时模块装到独立目录，与普通插件完全隔离
  [ "$RUNTIME" = "true" ] && MODROOT="$AXERONDIR/runtime_plugins"
  local MODROOT_UPDATE="$AXERONDIR/plugins_update"
  MODID=$(grep_prop id "$TMPPROP")
  MODNAME=$(grep_prop name "$TMPPROP")
  MODAUTH=$(grep_prop author "$TMPPROP")
  MODPLUGIN=$(grep_prop axeronPlugin "$TMPPROP")

  # 【v1.4.1 修复 · 插件兼容按「结构」识别，不再依赖模块 ID / axeronPlugin】
  #
  # 旧行为：module.prop 里没有 axeronPlugin 时，非兼容模式一律 abort；兼容模式虽然放行，
  # 但后续仍拿原始 id 拼目录名，Magisk/KernelSU 模块的 id 常带大写、点、空格甚至中文，
  # 拼出来的路径非法 → mkdir 失败 → 用户看到「安装失败」，却与模块本身无关。
  #
  # 现在：兼容模式改为**只看 Zip 结构**（service.sh / post-fs-data.sh / action.sh /
  # uninstall.sh / customize.sh / system/ 任一即视为 shell 类模块），完全不看 id；
  # 关闭兼容模式时保持原有的严格校验（未声明 axeronPlugin 即拒绝）。
  if [ -z "$MODPLUGIN" ]; then
    if [ "$COMPAT" = "true" ]; then
      ui_print "- Compatibility mode: detecting module by layout (module id is ignored)"
      if module_structure_supported "$ZIPFILE"; then
        ui_print "- Shell module layout detected, treating as compatible module"
        MODPLUGIN=0
      else
        abort "! This zip is not a shell module (no service.sh / post-fs-data.sh / action.sh / system)"
      fi
    else
      abort "! This module not supporting AxManager Plugin!"
    fi
  fi

  # 版本兼容：旧版 AxManager 用 major*10000+minor*1000+patch 编码（如 1.4.0 -> 14000），
  # 新版改为简单递增整数。两者数值域不重叠，故对 axeronPlugin >= 10000 的旧格式声明
  # 直接放行（无法用新编码的整数比较），仅对新格式（< 10000）做版本校验。
  case "$MODPLUGIN" in
    ''|*[!0-9]*) : ;;                                  # 空或非数字：无法比较，放行
    *)
      if [ "$MODPLUGIN" -lt 10000 ]; then
        [ "$MODPLUGIN" -gt "$AXERONVER" ] && abort "! This module need AxManager Version >= $MODPLUGIN!"
      else
        ui_print "- Legacy axeronPlugin encoding ($MODPLUGIN), skipping version check"
      fi
      ;;
  esac
  # 【v1.4.1】模块 id 在这里只当「目录名」用：非法字符降级为下划线、空值用 zip 名兜底。
  # 无论 id 长成什么样，都不会再拼出坏路径或删错目录（这也是「因 ID 装不上」的根治点）。
  MODID=$(sanitize_module_id "$MODID" "$ZIPFILE")
  ui_print "- Install dir: $MODID"

  MODPATH=$MODROOT/$MODID
  MODPATH_UPDATE=$MODROOT_UPDATE/$MODID
  
  rm -rf "$MODPATH"
  mkdir -p "$MODPATH"
  
  print_title "$MODNAME" "by $MODAUTH"
  print_title "Powered by AxManager"

  unzip -o "$ZIPFILE" customize.sh -d "$MODPATH" >&2

  if ! grep -q '^SKIPUNZIP=1$' "$MODPATH"/customize.sh 2>/dev/null; then
    ui_print "- Extracting module files"
    unzip -o "$ZIPFILE" -x 'META-INF/*' -d "$MODPATH" >&2
    set_perm_recursive "$MODPATH" 2000 2000 0755 0755
  fi

  # Load customization script
  if [ "$BACKUP" = "true" ]; then
    ui_print "- Backup install: snapshotting original state for rollback"
    mkdir -p "$MODPATH/.backup"
    # 1) 系统属性全量快照（卸载时用 diff 还原被改的属性）
    getprop > "$MODPATH/.backup/props.snapshot" 2>/dev/null || true
    # 2) 记录脚本内容，供卸载还原时解析参考
    cp -f "$MODPATH/customize.sh" "$MODPATH/.backup/customize.sh" 2>/dev/null || true
    touch "$MODPATH/.backup/backup_install"
  fi
  # 【映射 · 安装期】模块脚本的每一次执行都必须在映射层里跑（核心实现：VFS映射/）。
  #
  # 两层的注入方式不同，不能混：
  #   文件路径   → LD_PRELOAD=libaxmmap.so + AXM_MAP=map.txt
  #                （01-VFS层：open/openat/fopen/mkdir/unlink/rename 全走 mp()，写也只落替换路径）
  #   settings/pm → PATH 前置 bin/cmd + AXM_BINDER_MAP=binder.txt
  #                （02-命令层：/system/bin/settings 内部 exec cmd，只伪造读，未命中照样 exec 真 cmd）
  #
  # 【时序】必须在执行 customize.sh 之**前**把这个模块的规则生成并合并进 map.txt，
  # 否则注入进去读到的也是空表（n=0），mp() 全返回原路径，等于没挂载。
  local _SM_DIR="$AXERONDIR/linkmount/shimmount"
  local _SM_ENGINE="$AXERONDIR/linkmount/shimmount.sh"
  local _SM_SO="$_SM_DIR/libaxmmap.so"
  local _SM_MAP="$_SM_DIR/map.txt"
  local _SM_BIN="$_SM_DIR/bin"
  local _SM_BINDER="$_SM_DIR/binder.txt"
  local _OLD_PATH="$PATH"
  # 【1.6.0 · 全局安全设置】独立安全层（命令层 PATH 最前）
  #   安装期唯一判据：$AXERONDIR/security/enabled 与 security/bin/cmd 都在。
  #   与挂载层互不污染：只在子进程 PATH 前缀里拼，不动任何挂载变量。
  # 【v5.7 · 禁写路径文件层】安全库走 LD_PRELOAD（必须排最前）；缺库时只做命令层。
  local _SEC_DIR="$AXERONDIR/security"
  local _SEC_BIN="$_SEC_DIR/bin"
  local _SEC_LIB="$_SEC_DIR/lib/libsec.so"
  local _SEC_POLICY="$_SEC_DIR/policy.conf"
  local _SEC_ON=0
  local _SEC_PREFIX=""
  local _SEC_LD=""
  if [ -f "$_SEC_DIR/enabled" ] && [ -x "$_SEC_BIN/cmd" ]; then
    _SEC_ON=1
    _SEC_PREFIX="$_SEC_BIN:"
    # 【v5.8】加载自检：带 LD_PRELOAD 起一个最小 shell 成功才挂（坏库会让所有带预加载的
    # sh 起不来 → customize.sh rc=1 → 安装失败）。自检不过就只保留命令层。
    if [ -f "$_SEC_LIB" ] && LD_PRELOAD="$_SEC_LIB" /system/bin/sh -c : >/dev/null 2>&1; then
      _SEC_LD="$_SEC_LIB"
    fi
  fi
  local _SM_ON=0
  if [ -f "$_SM_DIR/enabled" ] && [ -f "$_SM_SO" ] && [ -f "$_SM_ENGINE" ]; then
    # 规则来源（方案只认这两处）：模块的 mount/manifest（或 manifest）；模块自带的 binder.txt
    /system/bin/sh "$_SM_ENGINE" add "$MODID" "$MODPATH" >&2 || true
    /system/bin/sh "$_SM_ENGINE" merge >&2 || true
    # 【方案口径 · 每模块独立规则表】方案里每个模块的规则放在自己的
    # `mods/<id>/map.txt` 与 `binder.txt`，注入时 AXM_MAP 指该文件。
    # 这里对应 `rules/<id>.map` / `rules/<id>.binder`：只注入本模块那份，
    # 模块之间互不串规则。
    local _SM_RULES="$_SM_DIR/rules"
    # 无条件指向本模块那份规则：文件不存在就是「没有规则」（空表），绝不能退回
    # 合并表 —— 否则 A 模块的 settings 伪造值会被 B 模块读到（跨模块串味）。
    _SM_MAP="$_SM_RULES/$MODID.map"
    _SM_BINDER="$_SM_RULES/$MODID.binder"
    export LD_PRELOAD="$_SM_SO"
    export AXM_MAP="$_SM_MAP"
    export AXM_BINDER_MAP="$_SM_BINDER"
    if [ -x "$_SM_BIN/cmd" ]; then PATH="$_SM_BIN:$PATH"; export PATH; fi
    _SM_ON=1
  fi
  # 【1.6.0 · LinkMount】ShimMount 未开时：安装期就把命令层注入给 customize
  #   （v5.1 P0-1：否则安装期 customize 里的 settings put 不入账本）
  local _LM_DIR="$AXERONDIR/linkmount"
  local _LM_BIN="$_LM_DIR/bin"
  local _LM_ON=0
  if [ "$_SM_ON" = "0" ] && [ -f "$_LM_DIR/enabled" ] && [ -x "$_LM_BIN/cmd" ]; then
    PATH="$_LM_BIN:$PATH"; export PATH
    export AXM_ID="$MODID"
    export AXM_RULES="$_LM_DIR/rules"
    export AXM_ENGINE="$_LM_DIR/linkmount.sh"
    _LM_ON=1
  fi
  # 【v5.2 §3】auto 路径存在性快照：unzip 之后、customize 之前记 .pre
  #   pre=1 → mount 记 flag=1（卸载不删）；pre=0 → flag=0（卸载 rm -rf）
  if [ "$_LM_ON" = "1" ]; then
    /system/bin/sh "$_LM_DIR/linkmount.sh" snap "$MODID" "$MODPATH" >&2 || true
  fi
  if [ "$_SM_ON" = "1" ] && [ -f "$MODPATH"/customize.sh ]; then
    # 【进程边界】LD_PRELOAD 只在**进程启动时**被动态链接器读取（方案 01-VFS层 §7.6）：
    # 在当前安装器 shell 里 export 对已经起来的进程完全无效，模块脚本仍然是真写。
    # 所以安装脚本必须另起一个带注入的子进程，在子进程里 source 一次
    # functions.sh（拿 ui_print / abort / set_perm 等）再 source customize.sh，
    # 这样它的 open/mkdir/stat/settings 才真的经过映射层。
    MODPATH="$MODPATH" MODID="$MODID" MODROOT="$MODROOT" TMPDIR="$TMPDIR" \
    AXERONDIR="$AXERONDIR" AXERONBIN="$AXERONBIN" AXERONVER="$AXERONVER" \
    ZIPFILE="$ZIPFILE" BUSYBOX="$BUSYBOX" \
    LD_PRELOAD="${_SEC_LD}${_SEC_LD:+ }$_SM_SO" AXM_SEC_POLICY="$_SEC_POLICY" \
    AXM_MAP="$_SM_MAP" AXM_BINDER_MAP="$_SM_BINDER" \
    AXM_WRITE="real" \
    AXM_ID="$MODID" AXM_RULES="$_SM_DIR/rules" AXM_ENGINE="$_SM_ENGINE" \
    PATH="${_SEC_PREFIX}$_SM_BIN:$PATH" \
    /system/bin/sh -c '. "$1"; . "$2"' sh "$AXERONDIR/bin/functions.sh" "$MODPATH/customize.sh"
    __cust_rc=$?
    if [ "$__cust_rc" != "0" ]; then
      # 【v5.8】安装失败残留：abort() 只清 $PLUGPATH/$TMPDIR（本脚本内 PLUGPATH 从未赋值），
      # 半成品的 $MODPATH 留着会被扫描成一张「鬼卡片」——失败即整目录删掉。
      rm -rf "$MODPATH" "$MODPATH_UPDATE"
      abort "! customize.sh failed (rc=$__cust_rc)"
    fi
  elif [ "$_LM_ON" = "1" ] && [ -f "$MODPATH"/customize.sh ]; then
    # 【1.6.0 · LinkMount】与 ShimMount 一样另起子进程：PATH 前置命令层 + AXM_ID，
    # 让 customize.sh 里的 settings/pm 写操作走 wrapper 入账本。
    MODPATH="$MODPATH" MODID="$MODID" MODROOT="$MODROOT" TMPDIR="$TMPDIR" \
    AXERONDIR="$AXERONDIR" AXERONBIN="$AXERONBIN" AXERONVER="$AXERONVER" \
    ZIPFILE="$ZIPFILE" BUSYBOX="$BUSYBOX" \
    PATH="${_SEC_PREFIX}$_LM_BIN:$PATH" AXM_ID="$MODID" AXM_RULES="$_LM_DIR/rules" \
    AXM_ENGINE="$_LM_DIR/linkmount.sh" \
    LD_PRELOAD="${_SEC_LD}${_SEC_LD:+ }${LD_PRELOAD}" AXM_SEC_POLICY="$_SEC_POLICY" \
    /system/bin/sh -c '. "$1"; . "$2"' sh "$AXERONDIR/bin/functions.sh" "$MODPATH/customize.sh"
    __cust_rc=$?
    if [ "$__cust_rc" != "0" ]; then
      # 【v5.8】安装失败残留：同 SM 分支，失败即删半成品目录，避免「鬼卡片」。
      rm -rf "$MODPATH" "$MODPATH_UPDATE"
      abort "! customize.sh failed (rc=$__cust_rc)"
    fi
  elif [ "$_SEC_ON" = "1" ] && [ -f "$MODPATH"/customize.sh ]; then
    # 【1.6.0 · 全局安全设置】挂载层都未开时安全层单独生效：另起子进程把安全 bin 前置。
    MODPATH="$MODPATH" MODID="$MODID" MODROOT="$MODROOT" TMPDIR="$TMPDIR" \
    AXERONDIR="$AXERONDIR" AXERONBIN="$AXERONBIN" AXERONVER="$AXERONVER" \
    ZIPFILE="$ZIPFILE" BUSYBOX="$BUSYBOX" \
    PATH="$_SEC_BIN:$PATH" AXM_ID="$MODID" \
    LD_PRELOAD="${_SEC_LD}${_SEC_LD:+ }${LD_PRELOAD}" AXM_SEC_POLICY="$_SEC_POLICY" \
    /system/bin/sh -c '. "$1"; . "$2"' sh "$AXERONDIR/bin/functions.sh" "$MODPATH/customize.sh"
    __cust_rc=$?
    if [ "$__cust_rc" != "0" ]; then
      # 【v5.8】安装失败残留：同 SM 分支，失败即删半成品目录，避免「鬼卡片」。
      rm -rf "$MODPATH" "$MODPATH_UPDATE"
      abort "! customize.sh failed (rc=$__cust_rc)"
    fi
  elif [ -f "$MODPATH"/customize.sh ]; then
    . "$MODPATH"/customize.sh
  fi
  # 安装期结束立刻还原：后续步骤（写 update 标记、清理）不受注入影响
  if [ "$_SM_ON" = "1" ] || [ "$_LM_ON" = "1" ] || [ "$_SEC_ON" = "1" ]; then
    PATH=$_OLD_PATH
    unset LD_PRELOAD AXM_MAP AXM_BINDER_MAP AXM_ID AXM_RULES AXM_ENGINE AXM_SEC_POLICY
  fi
  
  # 【方案24·A】不再删除 customize.sh：sm_auto_rules 恢复/重装时还要扫它里面的
  # 可写区路径（删了以后 rules/<id>.map 会写出 0 字节 → 卸载恢复失效），
  # 卡片「恢复」也要重跑它（方案24·C）。
  rm -rf \
  "$MODPATH"/system/placeholder \
  "$MODPATH"/README.md "$MODPATH"/.git*
  rmdir "$MODPATH" 2>/dev/null
  
  cd /
  rm -rf "$TMPDIR"

  rm -rf "$MODPATH_UPDATE"
  mkdir -p "$MODPATH_UPDATE"
  mkdir -p "$MODPATH"
  touch "$MODPATH"/update
  touch "$MODPATH_UPDATE"/update_install
  [ -n "$AUTO_ENABLE" ] && [ "$AUTO_ENABLE" != "true" ] && touch "$MODPATH/disable"
  
  ui_print "- Done"
}

BOOTMODE=true
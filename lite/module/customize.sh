#!/system/bin/sh
# A2HHook Lite v2.0 — KernelSU / Magisk module installer
umask 022
type ui_print >/dev/null 2>&1 || ui_print() { echo "$1"; }
type abort >/dev/null 2>&1 || abort() { ui_print "! $1"; exit 1; }

MODDIR="${MODPATH:-${0%/*}}"; [ "$MODDIR" = "$0" ] && MODDIR=.
OLD_MOD=/data/adb/modules/a2h_hook
PINNED_CERT=a720807dc0eed98fee8d0d86ace7d4648551b174e574e9dc78294c47af1ae7db
COMP_PKG=io.github.bbbomb0.a2hhook

rm -f /data/adb/service.d/a2h_hook_v2_cleanup.sh /data/adb/service.d/a2h_hook_companion_cleanup.sh \
  /data/adb/service.d/.a2h_hook_*cleanup.* 2>/dev/null

# Clean historical UTF-8 BOM module dir if present
BOM=$(printf '\357\273\277')
for r in /data/adb/modules /data/adb/modules_update; do
  [ -d "$r/${BOM}a2h_hook" ] && [ "$r/${BOM}a2h_hook" != "$MODDIR" ] && rm -rf "$r/${BOM}a2h_hook" 2>/dev/null
done
mkdir -p "$MODDIR/bin" "$MODDIR/config" "$MODDIR/webroot" "$MODDIR/companion" 2>/dev/null

# Preserve config seamlessly across both v2.0 -> v2.0 and v1.5.9.8 -> v2.0 upgrades
if [ "$MODDIR" != "$OLD_MOD" ] && [ -d "$OLD_MOD/config" ] && [ ! -L "$OLD_MOD/config" ]; then
  for f in config.json committed.v1 state packages.txt package_states revision log_enabled game_auto_pause route_options; do
    [ -f "$OLD_MOD/config/$f" ] && [ ! -L "$OLD_MOD/config/$f" ] && cp -f "$OLD_MOD/config/$f" "$MODDIR/config/$f" 2>/dev/null
  done
  if [ -d "$OLD_MOD/config/.v1_backup" ] && [ ! -L "$OLD_MOD/config/.v1_backup" ]; then
    mkdir -p "$MODDIR/config/.v1_backup" 2>/dev/null
    for b in "$OLD_MOD/config/.v1_backup/"*; do
      [ -f "$b" ] && [ ! -L "$b" ] && cp -f "$b" "$MODDIR/config/.v1_backup/" 2>/dev/null || true
    done
  fi
fi

# Clean retired v1.5.9.8 artifacts and stale wrap prop
rm -rf "$MODDIR/bin/render" "$MODDIR/compatibility" "$MODDIR/zygisk" "$MODDIR/system" \
  "$MODDIR/wrapper.sh" "$MODDIR/share_logs.sh" "$MODDIR/bin/a2h_patch" "$MODDIR/bin/a2h_trigger" \
  "$MODDIR/bin/a2h_apply" "$MODDIR/bin/a2h_inject" "$MODDIR/bin/a2h_audio_watch" 2>/dev/null
wp=wrap.vendor.audio-hal-aidl
case "$(getprop "$wp" 2>/dev/null)" in
  */a2h_hook/wrapper.sh)
    if command -v resetprop >/dev/null 2>&1; then resetprop --delete "$wp" 2>/dev/null || resetprop -n "$wp" '' 2>/dev/null
    else setprop "$wp" '' 2>/dev/null; fi ;;
esac

# Enforce strict ownership and permissions
chmod 0755 "$MODDIR/bin/a2hd" "$MODDIR/bin/a2hctl" "$MODDIR/action.sh" "$MODDIR/service.sh" \
  "$MODDIR/post-fs-data.sh" "$MODDIR/uninstall.sh" 2>/dev/null || abort "核心组件权限设置失败"
chown 0:0 "$MODDIR/bin/helper.dex" 2>/dev/null || true
chmod 0700 "$MODDIR/bin/helper.dex" 2>/dev/null || abort "helper.dex 权限设置失败"
chmod 0644 "$MODDIR/module.prop" "$MODDIR/webui.png" "$MODDIR/LICENSE" "$MODDIR/THIRD_PARTY_NOTICES.md" \
  "$MODDIR/webroot/index.html" "$MODDIR/companion/a2h_companion.apk" "$MODDIR/companion/apk-identity" \
  "$MODDIR/licenses/"*.txt "$MODDIR/config/config.json" 2>/dev/null || true

# Migrate v1.5.9.8 config only when Schema v2 config.json does not exist yet
if [ ! -f "$MODDIR/config/config.json" ] && { [ -f "$MODDIR/config/committed.v1" ] || [ -f "$MODDIR/config/state" ]; }; then
  if A2H_MODULE_DIR="$MODDIR" "$MODDIR/bin/a2hctl" --migrate-v1 --config-dir "$MODDIR/config" >/dev/null 2>&1; then
    ui_print "- 已将 v1.5.9.8 配置无损迁移至 Schema v2"
  else
    ui_print "! 配置将在首次启动时由 a2hd 自动迁移"
  fi
elif [ -f "$MODDIR/config/config.json" ]; then
  ui_print "- 已保留现有 Schema v2 配置文件 (config.json)"
fi

# Verify companion APK identity pin (versionCode + pinned cert + SHA-256) and install if PM is ready
CODE=$(sed -n 's/^versionCode=//p' "$MODDIR/module.prop" 2>/dev/null | head -n 1)
APK="$MODDIR/companion/a2h_companion.apk"; ID="$MODDIR/companion/apk-identity"; APK_SHA=''
verify_apk() {
  case "$CODE" in ''|*[!0-9]*) return 65 ;; esac
  [ -f "$APK" ] && [ ! -L "$APK" ] && [ -f "$ID" ] && [ ! -L "$ID" ] || return 65
  exec 6< "$ID" || return 65
  IFS= read -r l1 <&6 && IFS= read -r l2 <&6 && IFS= read -r l3 <&6 && IFS= read -r l4 <&6 || { exec 6<&-; return 65; }
  l5=; if IFS= read -r l5 <&6 || [ -n "$l5" ]; then exec 6<&-; return 65; fi
  exec 6<&-
  [ "$l1" = 'A2H_APK_IDENTITY 1' ] && [ "$l2" = "$CODE" ] && [ "$l3" = "$PINNED_CERT" ] && [ "${#l4}" -eq 64 ] || return 65
  case "$l4" in *[!a-f0-9]*) return 65 ;; esac
  actual=$(sha256sum "$APK" 2>/dev/null) || return 74
  APK_SHA="${actual%% *}"
  [ "$APK_SHA" = "$l4" ]
}

if verify_apk; then
  if [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ] && command -v pm >/dev/null 2>&1 && pm path android >/dev/null 2>&1; then
    cur_code=$(dumpsys package "$COMP_PKG" 2>/dev/null | sed -n 's/^[[:space:]]*versionCode=\([0-9][0-9]*\).*/\1/p' | head -n 1)
    cur_path=$(pm path "$COMP_PKG" 2>/dev/null | sed -n 's/^package://p' | head -n 1)
    skip=0
    case "$cur_code" in ''|*[!0-9]*) ;; *)
      if [ "$cur_code" -gt "$CODE" ]; then skip=1; ui_print "- 保留更高版本伴侣应用 (versionCode=$cur_code)"
      elif [ "$cur_code" -eq "$CODE" ] && [ -f "$cur_path" ]; then
        c_sha=$(sha256sum "$cur_path" 2>/dev/null)
        [ "${c_sha%% *}" = "$APK_SHA" ] && skip=1 && ui_print "- 伴侣应用已是最新 (versionCode=$cur_code)"
      fi ;;
    esac
    if [ "$skip" -eq 0 ]; then
      sz=$(stat -c '%s' "$APK" 2>/dev/null || wc -c < "$APK" 2>/dev/null | tr -cd '0-9')
      case "$sz" in ''|*[!0-9]*|0)
        ui_print "! 伴侣应用体积读取失败，将在开机后自动补装" ;;
      *)
        out=$(pm install --user 0 -r -S "$sz" < "$APK" 2>&1)
        case "$out" in *Success*) ui_print "- 伴侣应用已就绪，用户数据与 Root 授权保留" ;; *) ui_print "! 伴侣应用将在开机后自动补装 ($out)" ;; esac ;;
      esac
    fi
  else ui_print "- 非开机环境，伴侣应用将在开机后由 service.sh 自动安装"; fi
else ui_print "! 伴侣应用身份校验失败，已跳过安装（仍可使用 KSU WebUI）"; fi
ui_print "- A2HHook Lite v2.0.0-lite 安装完成（WebUI 已就绪）"

#!/system/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# A2H 音乐触感 (A2HHook) v3.0.0 — KernelSU / Magisk in-place upgrade installer
umask 022
type ui_print >/dev/null 2>&1 || ui_print() { echo "$1"; }
type abort >/dev/null 2>&1 || abort() { ui_print "! $1"; exit 1; }

MODDIR="${MODPATH:-${0%/*}}"; [ "$MODDIR" = "$0" ] && MODDIR=.
OLD_MOD=/data/adb/modules/a2h_hook
PINNED_CERT=a720807dc0eed98fee8d0d86ace7d4648551b174e574e9dc78294c47af1ae7db
COMP_PKG=io.github.bbbomb0.a2hhook

# 1. Remove any deferred companion cleanup script immediately so re-flash never uninstalls Companion
rm -f /data/adb/service.d/a2h_hook_v2_cleanup.sh /data/adb/service.d/a2h_hook_companion_cleanup.sh \
  /data/adb/service.d/.a2h_hook_*cleanup.* 2>/dev/null || true

# 2. Clean historical UTF-8 BOM module dir if present
BOM=$(printf '\357\273\277')
for r in /data/adb/modules /data/adb/modules_update; do
  [ -d "$r/${BOM}a2h_hook" ] && [ "$r/${BOM}a2h_hook" != "$MODDIR" ] && rm -rf "$r/${BOM}a2h_hook" 2>/dev/null || true
done
mkdir -p "$MODDIR/bin" "$MODDIR/config" "$MODDIR/webroot" "$MODDIR/companion" "$MODDIR/licenses" 2>/dev/null || true

# 3. Preserve existing config & WebUI prefs seamlessly (v2 -> v3, v1.5.9.8 -> v3, v3 -> v3)
# CRITICAL: Never modify or delete $OLD_MOD/config/* or /data/local/tmp/a2h_v2/rollback.bin during staging!
if [ "$MODDIR" != "$OLD_MOD" ] && [ -d "$OLD_MOD/config" ] && [ ! -L "$OLD_MOD/config" ]; then
  for f in config.json config.v2.bak.json webui_prefs.json committed.v1 state packages.txt package_states revision log_enabled game_auto_pause route_options .disable_hot_install; do
    [ -f "$OLD_MOD/config/$f" ] && [ ! -L "$OLD_MOD/config/$f" ] && cp -f "$OLD_MOD/config/$f" "$MODDIR/config/$f" 2>/dev/null || true
  done
  for bdir in .v1_backup .v2_backup; do
    if [ -d "$OLD_MOD/config/$bdir" ] && [ ! -L "$OLD_MOD/config/$bdir" ]; then
      mkdir -p "$MODDIR/config/$bdir" 2>/dev/null || true
      for b in "$OLD_MOD/config/$bdir/"*; do
        [ -f "$b" ] && [ ! -L "$b" ] && cp -f "$b" "$MODDIR/config/$bdir/" 2>/dev/null || true
      done
    fi
  done
fi

# 4. Clean retired v1.5.9.8 artifacts inside $MODDIR and stale wrap prop
rm -rf "$MODDIR/bin/render" "$MODDIR/compatibility" "$MODDIR/zygisk" "$MODDIR/system" "$MODDIR/vendor" \
  "$MODDIR/wrapper.sh" "$MODDIR/share_logs.sh" "$MODDIR/bin/a2h_patch" "$MODDIR/bin/a2h_trigger" \
  "$MODDIR/bin/a2h_apply" "$MODDIR/bin/a2h_inject" "$MODDIR/bin/a2h_audio_watch" 2>/dev/null || true
wp=wrap.vendor.audio-hal-aidl
case "$(getprop "$wp" 2>/dev/null)" in
  */a2h_hook/wrapper.sh)
    if command -v resetprop >/dev/null 2>&1; then resetprop --delete "$wp" 2>/dev/null || resetprop -n "$wp" '' 2>/dev/null || true
    else setprop "$wp" '' 2>/dev/null || true; fi ;;
esac

# 5. Enforce exact ownership and permissions (NEVER chcon or chmod 0777 webroot/)
chmod 0755 "$MODDIR/bin/a2hd" "$MODDIR/bin/a2hctl" "$MODDIR/bin/a2h_dsp" \
  "$MODDIR/action.sh" "$MODDIR/service.sh" "$MODDIR/post-fs-data.sh" \
  "$MODDIR/uninstall.sh" "$MODDIR/hotinstall.sh" 2>/dev/null || abort "核心组件权限设置失败"
chown 0:0 "$MODDIR/bin/helper.dex" 2>/dev/null || true
chmod 0700 "$MODDIR/bin/helper.dex" 2>/dev/null || abort "helper.dex 权限设置失败"
chmod 0644 "$MODDIR/module.prop" "$MODDIR/webui.png" "$MODDIR/LICENSE" "$MODDIR/THIRD_PARTY_NOTICES.md" \
  "$MODDIR/webroot/index.html" "$MODDIR/companion/a2h_companion.apk" "$MODDIR/companion/apk-identity" \
  "$MODDIR/licenses/"*.txt "$MODDIR/config/config.json" "$MODDIR/config/config.v2.bak.json" 2>/dev/null || true
[ -f "$MODDIR/config/webui_prefs.json" ] && [ ! -L "$MODDIR/config/webui_prefs.json" ] && chmod 0644 "$MODDIR/config/webui_prefs.json" 2>/dev/null || true

# 6. Lossless config migration (v2 -> v3 with pristine dual backup, or v1 -> v3)
if [ -f "$MODDIR/config/config.json" ] && [ ! -L "$MODDIR/config/config.json" ]; then
  if grep -Eq '"schema"[[:space:]]*:[[:space:]]*3([,[:space:]]|$)' "$MODDIR/config/config.json" 2>/dev/null; then
    ui_print "- 已保留现有 Schema v3 配置文件 (config.json)"
  else
    # Atomically snapshot pristine v2 config on first v3 upgrade (never overwrite existing backup)
    if [ ! -f "$MODDIR/config/.v2_backup/config.json" ]; then
      mkdir -p "$MODDIR/config/.v2_backup" 2>/dev/null || true
      tmp_b="$MODDIR/config/.v2_backup/.config.json.tmp.$$"
      if cp -f "$MODDIR/config/config.json" "$tmp_b" 2>/dev/null; then
        chmod 0644 "$tmp_b" 2>/dev/null || true
        mv -f "$tmp_b" "$MODDIR/config/.v2_backup/config.json" 2>/dev/null || rm -f "$tmp_b" 2>/dev/null
      fi
    fi
    if [ ! -f "$MODDIR/config/config.v2.bak.json" ]; then
      tmp_b2="$MODDIR/config/.config.v2.bak.tmp.$$"
      if cp -f "$MODDIR/config/config.json" "$tmp_b2" 2>/dev/null; then
        chmod 0644 "$tmp_b2" 2>/dev/null || true
        mv -f "$tmp_b2" "$MODDIR/config/config.v2.bak.json" 2>/dev/null || rm -f "$tmp_b2" 2>/dev/null
      fi
    fi
    if A2H_MODULE_DIR="$MODDIR" "$MODDIR/bin/a2hctl" --migrate-v2 --config-dir "$MODDIR/config" >/dev/null 2>&1; then
      chmod 0644 "$MODDIR/config/config.json" 2>/dev/null || true
      ui_print "- 已备份 v2 配置并无损迁移至 Schema v3"
    else
      ui_print "! Schema v2 配置将在首次启动时由 a2hd 自动迁移"
    fi
  fi
elif [ -f "$MODDIR/config/committed.v1" ] || [ -f "$MODDIR/config/state" ]; then
  if A2H_MODULE_DIR="$MODDIR" "$MODDIR/bin/a2hctl" --migrate-v1 --config-dir "$MODDIR/config" >/dev/null 2>&1; then
    chmod 0644 "$MODDIR/config/config.json" 2>/dev/null || true
    ui_print "- 已将 v1.5.9.8 配置无损迁移至 Schema v3"
  else
    ui_print "! v1 配置将在首次启动时由 a2hd 自动迁移"
  fi
fi

# 7. Verify 4-line LF companion/apk-identity pinned to a2h-companion.jks and install/upgrade APK
CODE=$(sed -n 's/^versionCode=//p' "$MODDIR/module.prop" 2>/dev/null | head -n 1)
APK="$MODDIR/companion/a2h_companion.apk"
ID="$MODDIR/companion/apk-identity"
APK_SHA=''

verify_apk_identity() {
  case "$CODE" in ''|*[!0-9]*) return 65 ;; esac
  [ -f "$APK" ] && [ ! -L "$APK" ] && [ -f "$ID" ] && [ ! -L "$ID" ] || return 65
  exec 6< "$ID" || return 65
  IFS= read -r l1 <&6 && IFS= read -r l2 <&6 && IFS= read -r l3 <&6 && IFS= read -r l4 <&6 || { exec 6<&-; return 65; }
  l5=
  if IFS= read -r l5 <&6 || [ -n "$l5" ]; then exec 6<&-; return 65; fi
  exec 6<&-
  [ "$l1" = 'A2H_APK_IDENTITY 1' ] && [ "$l2" = "$CODE" ] && [ "$l3" = "$PINNED_CERT" ] && [ "${#l4}" -eq 64 ] || return 65
  case "$l4" in *[!a-f0-9]*) return 65 ;; esac
  actual=$(sha256sum "$APK" 2>/dev/null) || return 74
  APK_SHA="${actual%% *}"
  [ "$APK_SHA" = "$l4" ]
}

if verify_apk_identity; then
  if [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ] && command -v pm >/dev/null 2>&1 && pm path android >/dev/null 2>&1; then
    cur_code=$(dumpsys package "$COMP_PKG" 2>/dev/null | sed -n 's/^[[:space:]]*versionCode=\([0-9][0-9]*\).*/\1/p' | head -n 1)
    cur_path=$(pm path "$COMP_PKG" 2>/dev/null | sed -n 's/^package://p' | head -n 1)
    skip=0
    case "$cur_code" in ''|*[!0-9]*) ;; *)
      if [ "$cur_code" -gt "$CODE" ]; then
        skip=1
        rm -f "$MODDIR/config/.apk_sig_mismatch" 2>/dev/null || true
        ui_print "- 保留更高版本伴侣应用 (versionCode=$cur_code)"
      elif [ "$cur_code" -eq "$CODE" ] && [ -f "$cur_path" ]; then
        c_sha=$(sha256sum "$cur_path" 2>/dev/null)
        if [ "${c_sha%% *}" = "$APK_SHA" ]; then
          skip=1
          rm -f "$MODDIR/config/.apk_sig_mismatch" 2>/dev/null || true
          ui_print "- 伴侣应用已是最新 (versionCode=$cur_code)"
        fi
      fi ;;
    esac
    if [ "$skip" -eq 0 ]; then
      sz=$(stat -c '%s' "$APK" 2>/dev/null || wc -c < "$APK" 2>/dev/null | tr -cd '0-9')
      case "$sz" in ''|*[!0-9]*|0)
        ui_print "! 伴侣应用体积读取失败，将在开机后自动补装" ;;
      *)
        if command -v cmd >/dev/null 2>&1; then
          out=$(cmd package install --user 0 -r -S "$sz" < "$APK" 2>&1)
        else
          out=$(pm install --user 0 -r -S "$sz" < "$APK" 2>&1)
        fi
        case "$out" in
          *Success*)
            rm -f "$MODDIR/config/.apk_sig_mismatch" 2>/dev/null || true
            ui_print "- 伴侣应用已升级至 v3.0.0 (versionCode=$CODE)，数据与 Root 授权完整保留" ;;
          *INSTALL_FAILED_UPDATE_INCOMPATIBLE*)
            printf '%s\n' "INSTALL_FAILED_UPDATE_INCOMPATIBLE" > "$MODDIR/config/.apk_sig_mismatch" 2>/dev/null || true
            chmod 0644 "$MODDIR/config/.apk_sig_mismatch" 2>/dev/null || true
            ui_print "! 检测到不同签名的旧版伴侣应用 ($COMP_PKG)"
            ui_print "! 为防止丢失设置已停止覆盖（绝不自动卸载），请手动备份后卸载旧 App 再安装 companion/a2h_companion.apk" ;;
          *)
            ui_print "! 伴侣应用将在开机后自动补装 ($out)" ;;
        esac ;;
      esac
    fi
  else
    ui_print "- 非开机环境，伴侣应用将在开机后由 service.sh 自动安装"
  fi
else
  ui_print "! 伴侣应用身份校验失败，已跳过安装（仍可使用 KSU WebUI）"
fi

# 8. Optional KernelSU Hot Install (only when ksud explicitly supports it)
if [ "${KSU_HAS_HOT_INSTALL:-}" = "true" ] && [ ! -f "$OLD_MOD/config/.disable_hot_install" ]; then
  export MODULE_HOT_INSTALL_REQUEST=true
  export MODULE_HOT_RUN_SCRIPT=hotinstall.sh
  ui_print "- 检测到 KernelSU Hot Install，将自动平滑切换至 A2H 音乐触感 v3.0.0（无需重启）"
else
  ui_print "- A2H 音乐触感 v3.0.0 已暂存就绪（未自动重启，方便时重启生效）"
fi

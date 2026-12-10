#!/system/bin/sh
# A2HHook Lite v2.0 — Ultra-thin race-free late-start service launcher
umask 022
MODDIR=${0%/*}; [ "$MODDIR" = "$0" ] && MODDIR=.
RUN_DIR=/data/local/tmp/a2h_v2
COMP_PKG=io.github.bbbomb0.a2hhook
PINNED_CERT=a720807dc0eed98fee8d0d86ace7d4648551b174e574e9dc78294c47af1ae7db

rm -f /data/adb/service.d/a2h_hook_v2_cleanup.sh /data/adb/service.d/a2h_hook_companion_cleanup.sh \
  /data/adb/service.d/.a2h_hook_*cleanup.* 2>/dev/null
[ -L "$RUN_DIR" ] && rm -f "$RUN_DIR" 2>/dev/null
mkdir -p "$RUN_DIR" "$MODDIR/config" 2>/dev/null
chown 0:0 "$RUN_DIR" "$MODDIR/bin/helper.dex" 2>/dev/null || true
chmod 0700 "$RUN_DIR" "$MODDIR/bin/helper.dex" 2>/dev/null || true
chmod 0755 "$MODDIR/bin/a2hd" "$MODDIR/bin/a2hctl" 2>/dev/null || true

# Race-free singleton launch: never kill or disturb an already-healthy live a2hd
a2hd_healthy() {
  [ -S "$RUN_DIR/ctl.sock" ] && [ -r "$RUN_DIR/a2hd.lock" ] || return 1
  dp=$(head -n 1 "$RUN_DIR/a2hd.lock" 2>/dev/null | tr -cd '0-9')
  [ -n "$dp" ] && grep -a -F -q a2hd "/proc/$dp/cmdline" 2>/dev/null
}
if [ -x "$MODDIR/bin/a2hd" ] && ! a2hd_healthy; then
  if [ ! -x "$MODDIR/bin/a2hctl" ] || "$MODDIR/bin/a2hctl" version >/dev/null 2>&1; then
    "$MODDIR/bin/a2hd" --daemon --module-dir "$MODDIR" </dev/null >/dev/null 2>&1 &
  fi
fi

# Detached deferred companion APK install once PackageManager is ready (never stalls boot)
install_companion_deferred() {
  APK="$MODDIR/companion/a2h_companion.apk"; ID="$MODDIR/companion/apk-identity"
  CODE=$(sed -n 's/^versionCode=//p' "$MODDIR/module.prop" 2>/dev/null | head -n 1)
  case "$CODE" in ''|*[!0-9]*) exit 0 ;; esac
  [ -f "$APK" ] && [ ! -L "$APK" ] && [ -f "$ID" ] && [ ! -L "$ID" ] || exit 0
  i=0
  while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] || ! pm path android >/dev/null 2>&1; do
    [ "$i" -lt 45 ] || exit 0; sleep 2; i=$((i + 1))
  done
  command -v pm >/dev/null 2>&1 || exit 0

  exec 6< "$ID" || exit 0
  IFS= read -r s1 <&6 && IFS= read -r s2 <&6 && IFS= read -r s3 <&6 && IFS= read -r s4 <&6 || { exec 6<&-; exit 0; }
  s5=; if IFS= read -r s5 <&6 || [ -n "$s5" ]; then exec 6<&-; exit 0; fi; exec 6<&-
  [ "$s1" = 'A2H_APK_IDENTITY 1' ] && [ "$s2" = "$CODE" ] && [ "$s3" = "$PINNED_CERT" ] && [ "${#s4}" -eq 64 ] || exit 0
  case "$s4" in *[!a-f0-9]*) exit 0 ;; esac
  a_sha=$(sha256sum "$APK" 2>/dev/null) || exit 0; [ "${a_sha%% *}" = "$s4" ] || exit 0

  cur_code=$(dumpsys package "$COMP_PKG" 2>/dev/null | sed -n 's/^[[:space:]]*versionCode=\([0-9][0-9]*\).*/\1/p' | head -n 1)
  cur_path=$(pm path "$COMP_PKG" 2>/dev/null | sed -n 's/^package://p' | head -n 1)
  case "$cur_code" in ''|*[!0-9]*) ;; *)
    [ "$cur_code" -gt "$CODE" ] && exit 0
    if [ "$cur_code" -eq "$CODE" ] && [ -f "$cur_path" ]; then
      c_sha=$(sha256sum "$cur_path" 2>/dev/null); [ "${c_sha%% *}" = "$s4" ] && exit 0
    fi ;;
  esac
  sz=$(stat -c '%s' "$APK" 2>/dev/null || wc -c < "$APK" 2>/dev/null | tr -cd '0-9')
  case "$sz" in ''|*[!0-9]*|0) exit 0 ;; esac
  pm install --user 0 -r -S "$sz" < "$APK" >/dev/null 2>&1 || true
}
install_companion_deferred </dev/null >/dev/null 2>&1 &
exit 0

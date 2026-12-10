#!/system/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# A2H 音乐触感 (A2HHook) v3.0.0 — Version-aware race-free late-start service launcher
umask 022
MODDIR=${0%/*}; [ "$MODDIR" = "$0" ] && MODDIR=.
RUN_DIR=/data/local/tmp/a2h_v2
COMP_PKG=io.github.bbbomb0.a2hhook
PINNED_CERT=a720807dc0eed98fee8d0d86ace7d4648551b174e574e9dc78294c47af1ae7db

rm -f /data/adb/service.d/a2h_hook_v2_cleanup.sh /data/adb/service.d/a2h_hook_companion_cleanup.sh \
  /data/adb/service.d/.a2h_hook_*cleanup.* 2>/dev/null || true
[ -L "$RUN_DIR" ] && rm -f "$RUN_DIR" 2>/dev/null || true
mkdir -p "$RUN_DIR" "$MODDIR/config" 2>/dev/null || true
chown 0:0 "$RUN_DIR" "$MODDIR/bin/helper.dex" 2>/dev/null || true
chmod 0700 "$RUN_DIR" "$MODDIR/bin/helper.dex" 2>/dev/null || true
chmod 0755 "$MODDIR/bin/a2hd" "$MODDIR/bin/a2hctl" "$MODDIR/bin/a2h_dsp" 2>/dev/null || true

# Version-aware singleton health check (guards against KSU/Magisk pre-reboot module.prop overwrite trap!)
a2hd_healthy() {
  [ -S "$RUN_DIR/ctl.sock" ] && [ -r "$RUN_DIR/a2hd.lock" ] || return 1
  dp=$(head -n 1 "$RUN_DIR/a2hd.lock" 2>/dev/null | tr -cd '0-9')
  [ -n "$dp" ] && grep -a -F -q a2hd "/proc/$dp/cmdline" 2>/dev/null || return 1
  # If update flag exists, live bin/a2hd is still previous edition until reboot — do NOT thrash!
  [ -f "$MODDIR/update" ] && return 0
  want_ver=$("$MODDIR/bin/a2hd" --version 2>/dev/null | head -n 1 | tr -d '\r\n')
  [ -n "$want_ver" ] || want_ver=$(sed -n 's/^version=//p' "$MODDIR/module.prop" 2>/dev/null | head -n 1 | sed 's/^v//')
  cur_ver=$("$MODDIR/bin/a2hctl" status --json 2>/dev/null | sed -n 's/.*"daemon_version"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n 1)
  [ -n "$want_ver" ] && [ "$cur_ver" = "$want_ver" ]
}

run_bounded() {
  lim=$1; shift
  "$@" >/dev/null 2>&1 &
  p=$!; i=0
  while kill -0 "$p" 2>/dev/null; do
    [ "$i" -ge "$lim" ] && { kill -9 "$p" 2>/dev/null || true; break; }
    sleep 1; i=$((i + 1))
  done
  wait "$p" 2>/dev/null || true
}

# Cleanly hand over if an older Lite daemon is still running on the live dir (never deletes rollback.bin!)
handover_old_daemon() {
  [ -f "$MODDIR/update" ] && return 0
  old_pid=''
  if [ -r "$RUN_DIR/a2hd.lock" ]; then
    old_pid=$(head -n 1 "$RUN_DIR/a2hd.lock" 2>/dev/null | tr -cd '0-9')
  fi
  if [ -S "$RUN_DIR/ctl.sock" ] && [ -x "$MODDIR/bin/a2hctl" ]; then
    run_bounded 4 "$MODDIR/bin/a2hctl" shutdown
  fi
  if [ -n "$old_pid" ] && grep -a -F -q a2hd "/proc/$old_pid/cmdline" 2>/dev/null; then
    i=0
    while [ "$i" -lt 3 ] && grep -a -F -q a2hd "/proc/$old_pid/cmdline" 2>/dev/null; do
      sleep 1; i=$((i + 1))
    done
  fi
  # Reap any lingering older daemon / dsp / helper that failed to exit cleanly after shutdown
  hit=0
  for c in /proc/[0-9]*/cmdline; do
    [ -r "$c" ] || continue
    pid=${c#/proc/}; pid=${pid%/cmdline}
    [ "$pid" = "$$" ] && continue
    if grep -a -F -q '/bin/a2hd' "$c" 2>/dev/null || grep -a -F -q '/bin/a2h_dsp' "$c" 2>/dev/null || grep -a -F -q 'AudioWatchEvents' "$c" 2>/dev/null; then
      kill -TERM "$pid" 2>/dev/null || true; hit=1
    fi
  done
  if [ "$hit" -eq 1 ]; then
    sleep 1
    for c in /proc/[0-9]*/cmdline; do
      [ -r "$c" ] || continue
      pid=${c#/proc/}; pid=${pid%/cmdline}
      [ "$pid" = "$$" ] && continue
      if grep -a -F -q '/bin/a2hd' "$c" 2>/dev/null || grep -a -F -q '/bin/a2h_dsp' "$c" 2>/dev/null || grep -a -F -q 'AudioWatchEvents' "$c" 2>/dev/null; then
        kill -KILL "$pid" 2>/dev/null || true
      fi
    done
  fi
}

if [ -x "$MODDIR/bin/a2hd" ] && ! a2hd_healthy; then
  if [ -S "$RUN_DIR/ctl.sock" ] || [ -r "$RUN_DIR/a2hd.lock" ]; then
    handover_old_daemon
  fi
  if [ ! -x "$MODDIR/bin/a2hctl" ] || "$MODDIR/bin/a2hctl" version >/dev/null 2>&1; then
    if command -v setsid >/dev/null 2>&1; then
      setsid "$MODDIR/bin/a2hd" --daemon --module-dir "$MODDIR" </dev/null >/dev/null 2>&1 &
    else
      "$MODDIR/bin/a2hd" --daemon --module-dir "$MODDIR" </dev/null >/dev/null 2>&1 &
    fi
  fi
fi

# Detached deferred companion APK install once PackageManager is ready (never stalls boot)
install_companion_deferred() {
  [ -f "$MODDIR/config/.apk_sig_mismatch" ] && exit 0
  APK="$MODDIR/companion/a2h_companion.apk"
  ID="$MODDIR/companion/apk-identity"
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
  s5=
  if IFS= read -r s5 <&6 || [ -n "$s5" ]; then exec 6<&-; exit 0; fi
  exec 6<&-
  [ "$s1" = 'A2H_APK_IDENTITY 1' ] && [ "$s2" = "$CODE" ] && [ "$s3" = "$PINNED_CERT" ] && [ "${#s4}" -eq 64 ] || exit 0
  case "$s4" in *[!a-f0-9]*) exit 0 ;; esac
  a_sha=$(sha256sum "$APK" 2>/dev/null) || exit 0
  [ "${a_sha%% *}" = "$s4" ] || exit 0

  cur_code=$(dumpsys package "$COMP_PKG" 2>/dev/null | sed -n 's/^[[:space:]]*versionCode=\([0-9][0-9]*\).*/\1/p' | head -n 1)
  cur_path=$(pm path "$COMP_PKG" 2>/dev/null | sed -n 's/^package://p' | head -n 1)
  case "$cur_code" in ''|*[!0-9]*) ;; *)
    [ "$cur_code" -gt "$CODE" ] && exit 0
    if [ "$cur_code" -eq "$CODE" ] && [ -f "$cur_path" ]; then
      c_sha=$(sha256sum "$cur_path" 2>/dev/null)
      [ "${c_sha%% *}" = "$s4" ] && exit 0
    fi ;;
  esac
  sz=$(stat -c '%s' "$APK" 2>/dev/null || wc -c < "$APK" 2>/dev/null | tr -cd '0-9')
  case "$sz" in ''|*[!0-9]*|0) exit 0 ;; esac
  if command -v cmd >/dev/null 2>&1; then
    out=$(cmd package install --user 0 -r -S "$sz" < "$APK" 2>&1)
  else
    out=$(pm install --user 0 -r -S "$sz" < "$APK" 2>&1)
  fi
  case "$out" in
    *INSTALL_FAILED_UPDATE_INCOMPATIBLE*)
      printf '%s\n' "INSTALL_FAILED_UPDATE_INCOMPATIBLE" > "$MODDIR/config/.apk_sig_mismatch" 2>/dev/null || true
      chmod 0644 "$MODDIR/config/.apk_sig_mismatch" 2>/dev/null || true ;;
  esac
}
install_companion_deferred </dev/null >/dev/null 2>&1 &
exit 0

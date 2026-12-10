#!/system/bin/sh
# A2HHook Lite v2.0 — Clean rollback, daemon shutdown, orphan reaping, runtime & companion cleanup
umask 022
MODDIR=${MODPATH:-${0%/*}}; [ "$MODDIR" = "$0" ] && MODDIR=.; [ -d "$MODDIR" ] || MODDIR=/data/adb/modules/a2h_hook
CTL="$MODDIR/bin/a2hctl"; RUN_DIR=/data/local/tmp/a2h_v2
COMP_PKG=io.github.bbbomb0.a2hhook; CLEANUP_SH=/data/adb/service.d/a2h_hook_v2_cleanup.sh

run_bounded() {
  "$@" >/dev/null 2>&1 &
  p=$!; i=0
  while kill -0 "$p" 2>/dev/null; do
    [ "$i" -ge 4 ] && { kill -9 "$p" 2>/dev/null || true; break; }
    sleep 1; i=$((i + 1))
  done; wait "$p" 2>/dev/null || true
}
if [ -x "$CTL" ]; then run_bounded "$CTL" rollback; run_bounded "$CTL" shutdown; fi

# Reap any remaining a2hd or helper.dex (AudioWatchEvents) so zero orphans survive uninstall
reap_matching() {
  sig=$1; hit=0
  if [ -r "$RUN_DIR/a2hd.lock" ]; then
    dp=$(head -n 1 "$RUN_DIR/a2hd.lock" 2>/dev/null | tr -cd '0-9')
    if [ -n "$dp" ] && [ "$dp" != "$$" ] && grep -a -F -q a2hd "/proc/$dp/cmdline" 2>/dev/null; then
      kill "-$sig" "$dp" 2>/dev/null || true; hit=1
    fi
  fi
  for c in /proc/[0-9]*/cmdline; do
    [ -r "$c" ] || continue
    pid=${c#/proc/}; pid=${pid%/cmdline}
    [ "$pid" = "$$" ] && continue
    if grep -a -F -q '/bin/a2hd' "$c" 2>/dev/null || grep -a -F -q AudioWatchEvents "$c" 2>/dev/null; then
      kill "-$sig" "$pid" 2>/dev/null || true; hit=1
    fi
  done
  [ "$hit" -eq 1 ]
}
if reap_matching TERM; then sleep 1; reap_matching KILL || true; fi

rm -rf "$RUN_DIR" /data/local/tmp/a2h_hook_runtime /data/local/tmp/a2h_hook_service.lock \
  /data/local/tmp/a2h_apply.worker /data/local/tmp/a2h_apply.lock /data/local/tmp/a2h_config.lock 2>/dev/null || true
rm -f /data/local/tmp/a2h_config.changed /data/local/tmp/a2h_config.wake \
  /data/local/tmp/a2h_apply.pending /data/local/tmp/a2h_packages.txt /data/local/tmp/a2h_state 2>/dev/null || true

uninstall_now() {
  [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ] && command -v pm >/dev/null 2>&1 || return 1
  pm uninstall "$COMP_PKG" >/dev/null 2>&1 || true
  pm path "$COMP_PKG" >/dev/null 2>&1 && pm uninstall --user 0 "$COMP_PKG" >/dev/null 2>&1 || true
  ! pm path "$COMP_PKG" >/dev/null 2>&1
}
if uninstall_now; then
  rm -f "$CLEANUP_SH" /data/adb/service.d/a2h_hook_companion_cleanup.sh 2>/dev/null || true
else
  mkdir -p /data/adb/service.d 2>/dev/null || true; tmp="/data/adb/service.d/.a2h_hook_v2_cleanup.$$"
  cat > "$tmp" <<'EOF'
#!/system/bin/sh
umask 022
PKG=io.github.bbbomb0.a2hhook; SELF=/data/adb/service.d/a2h_hook_v2_cleanup.sh
if [ -f /data/adb/modules/a2h_hook/module.prop ] || [ -f /data/adb/modules_update/a2h_hook/module.prop ]; then rm -f "$SELF" 2>/dev/null; exit 0; fi
i=0
while [ "$i" -lt 90 ]; do
  if [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ] && command -v pm >/dev/null 2>&1; then
    pm uninstall "$PKG" >/dev/null 2>&1 || true
    pm path "$PKG" >/dev/null 2>&1 && pm uninstall --user 0 "$PKG" >/dev/null 2>&1 || true
    if ! pm path "$PKG" >/dev/null 2>&1; then rm -f "$SELF" 2>/dev/null; exit 0; fi
  fi
  sleep 2; i=$((i + 1))
done
EOF
  chmod 0700 "$tmp" 2>/dev/null && mv -f "$tmp" "$CLEANUP_SH" 2>/dev/null || rm -f "$tmp" 2>/dev/null
fi
exit 0

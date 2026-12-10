#!/system/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# A2H 音乐触感 (A2HHook) v3.0.0 — Early-boot lightweight stale runtime & wrap-prop cleanup
umask 022
if [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ]; then
  rm -rf /data/local/tmp/a2h_v2 /data/local/tmp/a2h_hook_runtime /data/local/tmp/a2h_hook_service.lock \
    /data/local/tmp/a2h_apply.worker /data/local/tmp/a2h_apply.lock /data/local/tmp/a2h_config.lock 2>/dev/null || true
  rm -f /data/local/tmp/a2h_config.changed /data/local/tmp/a2h_config.wake /data/local/tmp/a2h_apply.pending \
    /data/local/tmp/a2h_packages.txt /data/local/tmp/a2h_state 2>/dev/null || true
fi
wp=wrap.vendor.audio-hal-aidl
case "$(getprop "$wp" 2>/dev/null)" in
  */a2h_hook/wrapper.sh)
    if command -v resetprop >/dev/null 2>&1; then resetprop --delete "$wp" 2>/dev/null || resetprop -n "$wp" '' 2>/dev/null || true
    else setprop "$wp" '' 2>/dev/null || true; fi ;;
esac
exit 0

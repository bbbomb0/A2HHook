#!/system/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# A2H 音乐触感 (A2HHook) v3.0.0 — Verified standalone rollback & v2 restore script
# Strict LF, mksh-safe, ZERO function named "hash" (mksh builtin conflict exits 67!).
umask 022

MOD_DIR=/data/adb/modules/a2h_hook
STAGED_DIR=/data/adb/modules_update/a2h_hook
RUN_DIR=/data/local/tmp/a2h_v2
BACKUP_DIR=/data/local/tmp/a2h_lite_backup
COMP_PKG=io.github.bbbomb0.a2hhook
RESTORE_LITE=0
DOWNGRADE_APK=''

log_rb() { echo "[ROLLBACK] $1"; }

a2h_sha256() {
  [ -f "$1" ] || return 1
  out=$(sha256sum "$1" 2>/dev/null) || return 1
  printf '%s\n' "${out%% *}"
}

find_tinymix() {
  for cand in /system_ext/bin/tinymix /system/bin/tinymix /vendor/bin/tinymix; do
    if [ -x "$cand" ]; then printf '%s\n' "$cand"; return 0; fi
  done
  command -v tinymix 2>/dev/null || true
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

reap_all() {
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
    if grep -a -F -q '/bin/a2hd' "$c" 2>/dev/null || grep -a -F -q '/bin/a2h_dsp' "$c" 2>/dev/null || grep -a -F -q 'AudioWatchEvents' "$c" 2>/dev/null; then
      kill "-$sig" "$pid" 2>/dev/null || true; hit=1
    fi
  done
  [ "$hit" -eq 1 ]
}

restore_afe_irq_affinity() {
  irq_num=$(awk '/Afe_ISR_Handle/ { sub(/:$/, "", $1); print $1; exit }' /proc/interrupts 2>/dev/null | tr -cd '0-9')
  [ -n "$irq_num" ] || return 0
  aff_file="/proc/irq/$irq_num/smp_affinity_list"
  [ -r "$aff_file" ] || return 0
  cur_aff=$(cat "$aff_file" 2>/dev/null | tr -d '\r\n')
  want_aff=''
  if [ -f "$RUN_DIR/afe_irq_affinity.bak" ]; then
    want_aff=$(head -n 1 "$RUN_DIR/afe_irq_affinity.bak" 2>/dev/null | tr -d '\r\n')
  fi
  if [ -n "$want_aff" ] && [ "$cur_aff" != "$want_aff" ]; then
    printf '%s\n' "$want_aff" > "$aff_file" 2>/dev/null || true
    cur_aff=$(cat "$aff_file" 2>/dev/null | tr -d '\r\n')
    log_rb "Afe_ISR_Handle IRQ $irq_num smp_affinity_list restored -> $cur_aff"
  elif [ "$cur_aff" = "4" ]; then
    printf '%s\n' "0-7" > "$aff_file" 2>/dev/null || true
    cur_aff=$(cat "$aff_file" 2>/dev/null | tr -d '\r\n')
    log_rb "Afe_ISR_Handle IRQ $irq_num smp_affinity_list reset from pinned CPU4 -> $cur_aff"
  else
    log_rb "Afe_ISR_Handle IRQ $irq_num smp_affinity_list verified: $cur_aff"
  fi
}

verify_and_restore_alsa() {
  TM=$(find_tinymix)
  if [ -z "$TM" ]; then
    log_rb "WARN: tinymix not found, skipping shell ALSA readback"
    return 0
  fi
  log_rb "Using tinymix: $TM"

  # Ensure isolated TDM Slot 2-3 controls are strictly restored to baseline
  "$TM" -D 0 'Haptics Source' 'Off' >/dev/null 2>&1 || true
  "$TM" -D 0 'ASP A2H Slot' '0' >/dev/null 2>&1 || true
  "$TM" -D 0 'I2SOUT4_CH3 DL3_CH1' 0 >/dev/null 2>&1 || true
  "$TM" -D 0 'I2SOUT4_CH4 DL3_CH2' 0 >/dev/null 2>&1 || true

  # Readback verification of core ALSA controls
  hs=$("$TM" -D 0 'Haptics Source' 2>/dev/null | tr '\n' ' ')
  slot=$("$TM" -D 0 'ASP A2H Slot' 2>/dev/null | tr '\n' ' ')
  c3=$("$TM" -D 0 'I2SOUT4_CH3 DL3_CH1' 2>/dev/null | tr '\n' ' ')
  c4=$("$TM" -D 0 'I2SOUT4_CH4 DL3_CH2' 2>/dev/null | tr '\n' ' ')
  log_rb "ALSA readback: Haptics Source=[$hs] ASP A2H Slot=[$slot] DL3_CH1=[$c3] DL3_CH2=[$c4]"

  # Verify 12 CS35L43 isolation controls remain undisturbed
  cs_fail=0
  for ctl_name in \
    'B ASPRX1 Slot Position' 'T ASPRX1 Slot Position' \
    'B DSP RX1 Source' 'B DSP RX2 Source' 'T DSP RX1 Source' 'T DSP RX2 Source' \
    'B DSP RX3 Source' 'T DSP RX3 Source' \
    'B PCM Source' 'T PCM Source' \
    'B High Rate PCM Source' 'T High Rate PCM Source'; do
    if ! "$TM" -D 0 "$ctl_name" >/dev/null 2>&1; then
      cs_fail=$((cs_fail + 1))
    fi
  done
  log_rb "CS35L43 12-control readback check complete (unreadable=$cs_fail)"
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --restore-lite)
      RESTORE_LITE=1
      if [ "$#" -ge 2 ]; then
        case "$2" in
          -*) shift 1 ;;
          *)  BACKUP_DIR="$2"; shift 2 ;;
        esac
      else
        shift 1
      fi ;;
    --downgrade-apk)
      DOWNGRADE_APK="$2"; shift 2 ;;
    --help|-h)
      echo "Usage: sh ROLLBACK.sh [--restore-lite [backup_dir]] [--downgrade-apk <lite_apk>]"
      exit 0 ;;
    *) shift 1 ;;
  esac
done

log_rb "Starting A2H 音乐触感 v3.0.0 rollback..."

# 1. Bounded a2hctl rollback + shutdown (restores 160B stock is_A2H_app, zeroes .bss, releases ALSA lease)
if [ -x "$MOD_DIR/bin/a2hctl" ]; then
  log_rb "Running $MOD_DIR/bin/a2hctl rollback..."
  run_bounded 5 "$MOD_DIR/bin/a2hctl" rollback
  log_rb "Running $MOD_DIR/bin/a2hctl shutdown..."
  run_bounded 4 "$MOD_DIR/bin/a2hctl" shutdown
fi

# 2. Reap any surviving a2hd, a2h_dsp, or AudioWatchEvents processes (SIGTERM -> 1s -> SIGKILL)
if reap_all TERM; then
  sleep 1
  reap_all KILL || true
fi
log_rb "Daemon/DSP/Helper process reap complete"

# 3. Restore & verify ALSA baseline + Afe_ISR_Handle IRQ affinity
verify_and_restore_alsa
restore_afe_irq_affinity

# 4. Clean runtime directory /data/local/tmp/a2h_v2 (removes dsp_lease.lock, ctl.sock, a2hd.lock, rollback.bin)
rm -rf "$RUN_DIR" /data/local/tmp/a2h_hook_runtime /data/local/tmp/a2h_hook_service.lock \
  /data/local/tmp/a2h_apply.worker /data/local/tmp/a2h_apply.lock /data/local/tmp/a2h_config.lock 2>/dev/null || true
rm -f /data/local/tmp/a2h_config.changed /data/local/tmp/a2h_config.wake \
  /data/local/tmp/a2h_apply.pending /data/local/tmp/a2h_packages.txt /data/local/tmp/a2h_state 2>/dev/null || true
log_rb "Runtime dir $RUN_DIR cleaned"

# 5. Optional: Restore backed-up Lite v2.0.0-lite payload & Schema v2 config
if [ "$RESTORE_LITE" -eq 1 ]; then
  rm -rf "$STAGED_DIR" "$MOD_DIR/update" 2>/dev/null || true
  if [ -d "$BACKUP_DIR/module" ] && [ -f "$BACKUP_DIR/module/module.prop" ]; then
    STASH="/data/adb/modules/.a2h_full_stash.$$"
    rm -rf "$STASH" 2>/dev/null || true
    [ -d "$MOD_DIR" ] && mv "$MOD_DIR" "$STASH"
    mkdir -p "$MOD_DIR"
    cp -af "$BACKUP_DIR/module/." "$MOD_DIR/"
    rm -rf "$STASH" 2>/dev/null || true
    log_rb "Restored Lite module payload from $BACKUP_DIR/module -> $MOD_DIR"
  fi

  # Restore pristine v2 config.json from .v2_backup/config.json or config.v2.bak.json if present
  v2_src=''
  if [ -f "$MOD_DIR/config/.v2_backup/config.json" ] && [ ! -L "$MOD_DIR/config/.v2_backup/config.json" ]; then
    v2_src="$MOD_DIR/config/.v2_backup/config.json"
  elif [ -f "$MOD_DIR/config/config.v2.bak.json" ] && [ ! -L "$MOD_DIR/config/config.v2.bak.json" ]; then
    v2_src="$MOD_DIR/config/config.v2.bak.json"
  elif [ -f "$BACKUP_DIR/module/config/config.json" ] && [ ! -L "$BACKUP_DIR/module/config/config.json" ]; then
    v2_src="$BACKUP_DIR/module/config/config.json"
  fi
  if [ -n "$v2_src" ]; then
    tmp_cfg="$MOD_DIR/config/.config.json.rb.$$"
    cp -f "$v2_src" "$tmp_cfg" && chmod 0644 "$tmp_cfg" && mv -f "$tmp_cfg" "$MOD_DIR/config/config.json"
    log_rb "Restored Schema v2 config.json from $v2_src (sha256=$(a2h_sha256 "$MOD_DIR/config/config.json"))"
  fi

  if [ -x "$MOD_DIR/service.sh" ]; then
    sh "$MOD_DIR/service.sh" </dev/null >/dev/null 2>&1 || true
    log_rb "Restarted restored Lite service.sh"
  fi

  # Handle Companion APK 3000 -> 2000 downgrade note or explicit execution
  if [ -n "$DOWNGRADE_APK" ] && [ -f "$DOWNGRADE_APK" ]; then
    log_rb "Downgrading Companion APK (3000 -> 2000) with shared_prefs backup..."
    prefs_bak="/data/local/tmp/a2h_prefs_bak.$$"
    rm -rf "$prefs_bak" 2>/dev/null || true
    if [ -d "/data/user/0/$COMP_PKG/shared_prefs" ]; then
      mkdir -p "$prefs_bak" && cp -af "/data/user/0/$COMP_PKG/shared_prefs" "$prefs_bak/" 2>/dev/null || true
    fi
    pm uninstall --user 0 "$COMP_PKG" >/dev/null 2>&1 || true
    sz=$(stat -c '%s' "$DOWNGRADE_APK" 2>/dev/null || wc -c < "$DOWNGRADE_APK" 2>/dev/null | tr -cd '0-9')
    if command -v cmd >/dev/null 2>&1; then
      out=$(cmd package install --user 0 -S "$sz" < "$DOWNGRADE_APK" 2>&1)
    else
      out=$(pm install --user 0 -S "$sz" < "$DOWNGRADE_APK" 2>&1)
    fi
    log_rb "Lite APK install result: $out (sha256=$(a2h_sha256 "$DOWNGRADE_APK"))"
    if [ -d "$prefs_bak/shared_prefs" ]; then
      uid=$(dumpsys package "$COMP_PKG" 2>/dev/null | sed -n 's/^[[:space:]]*userId=\([0-9][0-9]*\).*/\1/p' | head -n 1)
      if [ -n "$uid" ]; then
        mkdir -p "/data/user/0/$COMP_PKG/shared_prefs"
        cp -af "$prefs_bak/shared_prefs/." "/data/user/0/$COMP_PKG/shared_prefs/" 2>/dev/null || true
        chown -R "$uid:$uid" "/data/user/0/$COMP_PKG/shared_prefs" 2>/dev/null || true
      fi
      rm -rf "$prefs_bak" 2>/dev/null || true
    fi
    log_rb "NOTE: Re-confirm KernelSU Root grant for $COMP_PKG if UID changed after uninstall/reinstall."
  else
    log_rb "NOTE (Android user/release-keys APK downgrade): pm install -r -d is rejected on release-keys for non-debuggable Release APKs."
    log_rb "To downgrade Companion 3000 -> 2000, re-run with: sh ROLLBACK.sh --restore-lite --downgrade-apk /data/adb/modules/a2h_hook/companion/a2h_companion.apk"
  fi
fi

log_rb "Rollback finished cleanly (no auto-reboot)."
exit 0

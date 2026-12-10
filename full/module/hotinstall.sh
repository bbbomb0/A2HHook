#!/system/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# A2H 音乐触感 (A2HHook) v3.0.0 — Safe live hot-upgrade & KSU MODULE_HOT_RUN_SCRIPT handler
# Never calls reboot! Strictly <= 8 s in KSU Hot Install mode with detached daemon FDs.
umask 022
MODDIR=${MODPATH:-${0%/*}}; [ "$MODDIR" = "$0" ] && MODDIR=.
LIVE_MOD=/data/adb/modules/a2h_hook
STAGED_MOD=/data/adb/modules_update/a2h_hook
RUN_DIR=/data/local/tmp/a2h_v2
BACKUP_DIR=/data/local/tmp/a2h_lite_backup
PINNED_CERT=a720807dc0eed98fee8d0d86ace7d4648551b174e574e9dc78294c47af1ae7db
COMP_PKG=io.github.bbbomb0.a2hhook

log_hi() { echo "[hotinstall] $1"; }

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

reap_daemons() {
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

install_companion_apk() {
  mod="$1"
  APK="$mod/companion/a2h_companion.apk"
  ID="$mod/companion/apk-identity"
  CODE=$(sed -n 's/^versionCode=//p' "$mod/module.prop" 2>/dev/null | head -n 1)
  case "$CODE" in ''|*[!0-9]*) return 0 ;; esac
  [ -f "$APK" ] && [ ! -L "$APK" ] && [ -f "$ID" ] && [ ! -L "$ID" ] || return 0
  exec 6< "$ID" || return 0
  IFS= read -r l1 <&6 && IFS= read -r l2 <&6 && IFS= read -r l3 <&6 && IFS= read -r l4 <&6 || { exec 6<&-; return 0; }
  l5=
  if IFS= read -r l5 <&6 || [ -n "$l5" ]; then exec 6<&-; return 0; fi
  exec 6<&-
  [ "$l1" = 'A2H_APK_IDENTITY 1' ] && [ "$l2" = "$CODE" ] && [ "$l3" = "$PINNED_CERT" ] && [ "${#l4}" -eq 64 ] || return 0
  case "$l4" in *[!a-f0-9]*) return 0 ;; esac
  a_sha=$(sha256sum "$APK" 2>/dev/null) || return 0
  [ "${a_sha%% *}" = "$l4" ] || return 0

  cur_code=$(dumpsys package "$COMP_PKG" 2>/dev/null | sed -n 's/^[[:space:]]*versionCode=\([0-9][0-9]*\).*/\1/p' | head -n 1)
  cur_path=$(pm path "$COMP_PKG" 2>/dev/null | sed -n 's/^package://p' | head -n 1)
  case "$cur_code" in ''|*[!0-9]*) ;; *)
    [ "$cur_code" -gt "$CODE" ] && return 0
    if [ "$cur_code" -eq "$CODE" ] && [ -f "$cur_path" ]; then
      c_sha=$(sha256sum "$cur_path" 2>/dev/null)
      [ "${c_sha%% *}" = "$l4" ] && return 0
    fi ;;
  esac
  sz=$(stat -c '%s' "$APK" 2>/dev/null || wc -c < "$APK" 2>/dev/null | tr -cd '0-9')
  case "$sz" in ''|*[!0-9]*|0) return 0 ;; esac
  if command -v cmd >/dev/null 2>&1; then
    out=$(cmd package install --user 0 -r -S "$sz" < "$APK" 2>&1)
  else
    out=$(pm install --user 0 -r -S "$sz" < "$APK" 2>&1)
  fi
  case "$out" in
    *Success*)
      rm -f "$mod/config/.apk_sig_mismatch" 2>/dev/null || true
      log_hi "Companion APK upgraded to versionCode=$CODE" ;;
    *INSTALL_FAILED_UPDATE_INCOMPATIBLE*)
      printf '%s\n' "INSTALL_FAILED_UPDATE_INCOMPATIBLE" > "$mod/config/.apk_sig_mismatch" 2>/dev/null || true
      chmod 0644 "$mod/config/.apk_sig_mismatch" 2>/dev/null || true
      log_hi "FAIL-CLOSED: INSTALL_FAILED_UPDATE_INCOMPATIBLE (not auto-uninstalling)" ;;
    *)
      log_hi "Companion APK install deferred: $out" ;;
  esac
}

# Parse optional standalone hot-swap arguments: --from-staged <dir> | --from-zip <zip> | --backup-dir <dir>
SRC_DIR=''
SRC_ZIP=''
DO_ROLLBACK_FIRST=0
while [ "$#" -gt 0 ]; do
  case "$1" in
    --from-staged) SRC_DIR="$2"; DO_ROLLBACK_FIRST=1; shift 2 ;;
    --from-zip)    SRC_ZIP="$2"; DO_ROLLBACK_FIRST=1; shift 2 ;;
    --backup-dir)  BACKUP_DIR="$2"; shift 2 ;;
    --rollback-first) DO_ROLLBACK_FIRST=1; shift 1 ;;
    *) shift 1 ;;
  esac
done

# Mode 2: Manual live hot-swap from staged dir or ZIP (for non-reboot testing over Lite)
if [ -n "$SRC_ZIP" ]; then
  [ -f "$SRC_ZIP" ] || { log_hi "ERROR: ZIP not found: $SRC_ZIP"; exit 1; }
  SRC_DIR="/data/local/tmp/a2h_hot_unpack.$$"
  rm -rf "$SRC_DIR" 2>/dev/null || true
  mkdir -p "$SRC_DIR" || exit 1
  unzip -oq "$SRC_ZIP" -d "$SRC_DIR" || { rm -rf "$SRC_DIR"; log_hi "ERROR: unzip failed"; exit 1; }
fi

if [ -n "$SRC_DIR" ]; then
  [ -f "$SRC_DIR/module.prop" ] && [ -f "$SRC_DIR/bin/a2hd" ] || { log_hi "ERROR: invalid source dir $SRC_DIR"; exit 1; }

  # Step 1: Back up live Lite payload & config (once, or refresh if Lite versionCode < 3000)
  if [ -d "$LIVE_MOD" ] && [ ! -L "$LIVE_MOD" ]; then
    cur_vc=$(sed -n 's/^versionCode=//p' "$LIVE_MOD/module.prop" 2>/dev/null | head -n 1)
    if [ ! -d "$BACKUP_DIR/module" ] || { [ -n "$cur_vc" ] && [ "$cur_vc" -lt 3000 ] 2>/dev/null; }; then
      rm -rf "$BACKUP_DIR" 2>/dev/null || true
      mkdir -p "$BACKUP_DIR/module" || exit 1
      cp -af "$LIVE_MOD/." "$BACKUP_DIR/module/" 2>/dev/null || true
      if [ -f "$RUN_DIR/state.json" ]; then cp -f "$RUN_DIR/state.json" "$BACKUP_DIR/lite_state.json" 2>/dev/null || true; fi
      log_hi "Backed up existing module (versionCode=${cur_vc:-unknown}) to $BACKUP_DIR"
    fi
  fi

  # Step 2: Snapshot live user config/ (config.json, webui_prefs.json, .v1_backup/, .v2_backup/)
  # BEFORE a2hctl rollback! Rollback mutates $LIVE_MOD/config/config.json to mode=off & increments revision.
  mkdir -p "$SRC_DIR/config" 2>/dev/null || true
  if [ -d "$LIVE_MOD/config" ] && [ ! -L "$LIVE_MOD/config" ]; then
    for f in config.json config.v2.bak.json webui_prefs.json committed.v1 state packages.txt package_states revision log_enabled game_auto_pause route_options .disable_hot_install; do
      [ -f "$LIVE_MOD/config/$f" ] && [ ! -L "$LIVE_MOD/config/$f" ] && cp -f "$LIVE_MOD/config/$f" "$SRC_DIR/config/$f" 2>/dev/null || true
    done
    for bdir in .v1_backup .v2_backup; do
      if [ -d "$LIVE_MOD/config/$bdir" ] && [ ! -L "$LIVE_MOD/config/$bdir" ]; then
        mkdir -p "$SRC_DIR/config/$bdir" 2>/dev/null || true
        for b in "$LIVE_MOD/config/$bdir/"*; do
          [ -f "$b" ] && [ ! -L "$b" ] && cp -f "$b" "$SRC_DIR/config/$bdir/" 2>/dev/null || true
        done
      fi
    done
    log_hi "Preserved live user config snapshot prior to rollback"
  fi

  # Step 3: Stop existing daemon cleanly (rollback HAL if requested + shutdown daemon)
  if [ -x "$LIVE_MOD/bin/a2hctl" ]; then
    if [ "$DO_ROLLBACK_FIRST" -eq 1 ]; then
      run_bounded 3 "$LIVE_MOD/bin/a2hctl" rollback
    fi
    run_bounded 3 "$LIVE_MOD/bin/a2hctl" shutdown
  fi
  reap_daemons

  # Preserve daemon log AFTER shutdown so rollback/shutdown entries stay intact (never overwrite snapshotted config!)
  [ -f "$LIVE_MOD/a2h_v2.log" ] && [ ! -L "$LIVE_MOD/a2h_v2.log" ] && cp -f "$LIVE_MOD/a2h_v2.log" "$SRC_DIR/a2h_v2.log" 2>/dev/null || true

  # Step 4: Set strict permissions on staged v3 payload & migrate v2 -> v3
  chmod 0755 "$SRC_DIR/bin/a2hd" "$SRC_DIR/bin/a2hctl" "$SRC_DIR/bin/a2h_dsp" \
    "$SRC_DIR/action.sh" "$SRC_DIR/service.sh" "$SRC_DIR/post-fs-data.sh" \
    "$SRC_DIR/uninstall.sh" "$SRC_DIR/hotinstall.sh" 2>/dev/null || exit 1
  chown 0:0 "$SRC_DIR/bin/helper.dex" 2>/dev/null || true
  chmod 0700 "$SRC_DIR/bin/helper.dex" 2>/dev/null || exit 1
  chmod 0644 "$SRC_DIR/module.prop" "$SRC_DIR/webui.png" "$SRC_DIR/LICENSE" "$SRC_DIR/THIRD_PARTY_NOTICES.md" \
    "$SRC_DIR/webroot/index.html" "$SRC_DIR/companion/a2h_companion.apk" "$SRC_DIR/companion/apk-identity" \
    "$SRC_DIR/licenses/"*.txt "$SRC_DIR/config/config.json" 2>/dev/null || true
  [ -f "$SRC_DIR/config/webui_prefs.json" ] && [ ! -L "$SRC_DIR/config/webui_prefs.json" ] && chmod 0644 "$SRC_DIR/config/webui_prefs.json" 2>/dev/null || true

  if [ -f "$SRC_DIR/config/config.json" ] && ! grep -Eq '"schema"[[:space:]]*:[[:space:]]*3([,[:space:]]|$)' "$SRC_DIR/config/config.json" 2>/dev/null; then
    mkdir -p "$SRC_DIR/config/.v2_backup" 2>/dev/null || true
    [ -f "$SRC_DIR/config/.v2_backup/config.json" ] || cp -f "$SRC_DIR/config/config.json" "$SRC_DIR/config/.v2_backup/config.json" 2>/dev/null || true
    [ -f "$SRC_DIR/config/config.v2.bak.json" ] || cp -f "$SRC_DIR/config/config.json" "$SRC_DIR/config/config.v2.bak.json" 2>/dev/null || true
    A2H_MODULE_DIR="$SRC_DIR" "$SRC_DIR/bin/a2hctl" --migrate-v2 --config-dir "$SRC_DIR/config" >/dev/null 2>&1 || true
    chmod 0644 "$SRC_DIR/config/config.json" 2>/dev/null || true
  fi

  # Step 5: Atomic swap into /data/adb/modules/a2h_hook
  STASH="/data/adb/modules/.a2h_hook_old.$$"
  rm -rf "$STASH" "$LIVE_MOD/update" 2>/dev/null || true
  if [ -d "$LIVE_MOD" ]; then
    mv "$LIVE_MOD" "$STASH" || { log_hi "ERROR: failed to stash old module"; exit 1; }
  fi
  if ! mv "$SRC_DIR" "$LIVE_MOD"; then
    [ -d "$STASH" ] && mv "$STASH" "$LIVE_MOD" 2>/dev/null || true
    log_hi "ERROR: atomic swap failed, restored previous module"
    exit 1
  fi
  rm -rf "$STASH" "$STAGED_MOD" 2>/dev/null || true
  MODDIR="$LIVE_MOD"
  install_companion_apk "$MODDIR"
  log_hi "Atomic swap complete -> $MODDIR"
else
  # Mode 1: KernelSU official MODULE_HOT_RUN_SCRIPT=hotinstall.sh (ksud already swapped LIVE_MOD!)
  # Preserve rollback.bin so v3 a2hd can attach live over armed HAL without repatching!
  rm -f "$MODDIR/update" 2>/dev/null || true
  if [ -S "$RUN_DIR/ctl.sock" ] && [ -x "$MODDIR/bin/a2hctl" ]; then
    run_bounded 3 "$MODDIR/bin/a2hctl" shutdown
  fi
  reap_daemons
fi

# Start v3 service.sh (completely detached daemon; exits well under 8s)
rm -f /data/adb/service.d/a2h_hook_v2_cleanup.sh /data/adb/service.d/a2h_hook_companion_cleanup.sh \
  /data/adb/service.d/.a2h_hook_*cleanup.* 2>/dev/null || true
mkdir -p "$RUN_DIR" 2>/dev/null || true
chown 0:0 "$RUN_DIR" "$MODDIR/bin/helper.dex" 2>/dev/null || true
chmod 0700 "$RUN_DIR" "$MODDIR/bin/helper.dex" 2>/dev/null || true
chmod 0755 "$MODDIR/bin/a2hd" "$MODDIR/bin/a2hctl" "$MODDIR/bin/a2h_dsp" 2>/dev/null || true

if [ -x "$MODDIR/bin/a2hd" ]; then
  if command -v setsid >/dev/null 2>&1; then
    setsid "$MODDIR/bin/a2hd" --daemon --module-dir "$MODDIR" </dev/null >/dev/null 2>&1 &
  else
    "$MODDIR/bin/a2hd" --daemon --module-dir "$MODDIR" </dev/null >/dev/null 2>&1 &
  fi
  log_hi "A2H 音乐触感 daemon launched detached"
fi
exit 0

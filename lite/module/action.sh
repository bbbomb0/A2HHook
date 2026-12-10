#!/system/bin/sh
# A2HHook Lite v2.0 — KernelSU Manager Action (status readout + quick toggle/reprobe)
umask 022
MODDIR=${0%/*}; [ "$MODDIR" = "$0" ] && MODDIR=.
CTL="$MODDIR/bin/a2hctl"
jstr() { printf '%s' "$1" | sed -n 's/.*"'"$2"'"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n 1; }
jnum() { printf '%s' "$1" | sed -n 's/.*"'"$2"'"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p' | head -n 1; }

[ -x "$CTL" ] || { echo "! 未找到可执行文件: $CTL"; exit 1; }
ST=$("$CTL" status --json 2>/dev/null)
if [ -z "$ST" ] && [ -x "$MODDIR/bin/a2hd" ]; then
  "$MODDIR/bin/a2hd" --daemon --module-dir "$MODDIR" </dev/null >/dev/null 2>&1 &
  sleep 1
  ST=$("$CTL" status --json 2>/dev/null)
fi
SYNC=$(jstr "$ST" sync_state); MODE=$(jstr "$ST" mode)
echo "=== A2HHook Lite v2.0 ==="
echo "同步状态 : ${SYNC:-unknown} · 当前模式: ${MODE:-unknown}"
echo "白名单池 : $(jnum "$ST" active_count) 应用 ($(jnum "$ST" bytes_used)/$(jnum "$ST" bytes_max) B)"
echo "Audio HAL: PID $(jnum "$ST" pid) · Build-ID $(jstr "$ST" build_id)"
echo "CS40L26  : Haptics Source = $(jstr "$ST" haptics_source)"

case "$SYNC" in
  unsupported|error|'') echo "-> 重新探测并应用 (reprobe)..."; NEXT=$("$CTL" reprobe 2>/dev/null) ;;
  *) case "$MODE" in
       global|whitelist) echo "-> 切换模式 (全局 <-> 白名单)..."; NEXT=$("$CTL" toggle-mode 2>/dev/null) ;;
       *) echo "-> 恢复白名单模式..."; NEXT=$("$CTL" set-mode whitelist 2>/dev/null) ;;
     esac ;;
esac
if [ -n "$NEXT" ]; then
  echo "最新状态 : sync=$(jstr "$NEXT" sync_state) · mode=$(jstr "$NEXT" mode)"
else
  echo "! 操作未返回状态，请稍后重试或打开 WebUI / 实验室查看日志"
fi

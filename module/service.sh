#!/system/bin/sh
# Supervisor: keeps the padtouch daemon alive when enabled. At boot it exits
# without spawning anything when the daemon was left stopped, so the stopped
# state persists across reboots.
MODDIR=${0%/*}
. "$MODDIR/common.sh"
LOG=/data/adb/padtouch/padtouch.log

mkdir -p /data/adb/padtouch

if [ -f "$LOG" ]; then
  SIZE=$(wc -c < "$LOG" 2>/dev/null || echo 0)
  [ "$SIZE" -gt 262144 ] && : > "$LOG"
fi

if ! is_enabled; then
  set_module_status Stopped
  write_stopped_status
  rm -f "$PIDFILE"
  exit 0
fi

echo $$ > "$PIDFILE"
set_module_status Running

# wait for the uinput node (root can write it; SELinux ksu domain is permitted)
until [ -e /dev/uinput ]; do
  if ! is_enabled; then
    write_stopped_status
    set_module_status Stopped
    rm -f "$PIDFILE"
    exit 0
  fi
  sleep 1
done

trap 'rm -f "$PIDFILE"; exit 0' TERM INT

while is_enabled; do
  "$MODDIR/bin/padtouch" >> "$LOG" 2>&1 &
  CHILD=$!
  wait "$CHILD"
  sleep 2 &
  wait $!
done

write_stopped_status
set_module_status Stopped
rm -f "$PIDFILE"

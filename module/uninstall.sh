#!/system/bin/sh
# Stop daemon + supervisor and remove runtime state on uninstall.
PIDFILE=/data/adb/padtouch/supervisor.pid
OLD=$(cat "$PIDFILE" 2>/dev/null)
[ -n "$OLD" ] && kill "$OLD" 2>/dev/null
pkill -x padtouch 2>/dev/null
rm -rf /data/adb/padtouch

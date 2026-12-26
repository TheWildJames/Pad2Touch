#!/system/bin/sh
# Runs after a hot install: stop the old supervisor + daemon, start the new ones.
MODPATH="${0%/*}"
[ "$MODPATH" = "$0" ] && MODPATH="$(pwd)"
PIDFILE=/data/adb/padtouch/supervisor.pid

mkdir -p /data/adb/padtouch
OLD=$(cat "$PIDFILE" 2>/dev/null)
[ -n "$OLD" ] && kill "$OLD" 2>/dev/null
pkill -x padtouch 2>/dev/null
sleep 1
pkill -x padtouch 2>/dev/null

APK="$MODPATH/padtouch-overlay.apk"
if [ -f "$APK" ]; then
  cp -f "$APK" /data/local/tmp/padtouch-overlay.apk 2>/dev/null
  pm install -r "$APK" >/dev/null 2>&1
fi

nohup setsid sh "$MODPATH/service.sh" >/dev/null 2>&1 &
exit 0

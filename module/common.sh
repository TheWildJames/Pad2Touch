#!/system/bin/sh
# Shared lifecycle helpers for PadTouch module scripts.
MODDIR=${MODDIR:-${0%/*}}
[ "$MODDIR" = "$0" ] && MODDIR="$(pwd)"
DATA=/data/adb/padtouch
CFG="$DATA/config.conf"
PROP="$MODDIR/module.prop"
PIDFILE="$DATA/supervisor.pid"
STATUS="$DATA/status"
MIRROR_STATUS=/data/local/tmp/padtouch/status

is_enabled() {
  [ "$(grep -m1 '^enabled=' "$CFG" 2>/dev/null | cut -d= -f2 | tr -d ' \r')" = "1" ]
}

set_enabled() {
  v="$1"
  [ -f "$CFG" ] || return 0
  if grep -q '^enabled=' "$CFG"; then
    sed -i "s/^enabled=.*/enabled=$v/" "$CFG"
  else
    printf 'enabled=%s\n' "$v" >> "$CFG"
  fi
  chmod 644 "$CFG" 2>/dev/null
}

# module.prop description mirrors the daemon state, like NoMount/SUSFS do:
# no separate status file is read by KernelSU Manager.
set_module_status() {
  st="$1"
  [ -f "$PROP" ] || return 0
  line=$(grep -m1 '^description=' "$PROP")
  base=${line#description=}
  case "$base" in
    \[*\]\ *) base=${base#*] } ;;
  esac
  tmp="$PROP.tmp.$$"
  grep -v '^description=' "$PROP" > "$tmp" 2>/dev/null
  printf 'description=[%s] %s\n' "$st" "$base" >> "$tmp"
  mv "$tmp" "$PROP"
  chmod 644 "$PROP" 2>/dev/null
}

write_stopped_status() {
  mkdir -p "$DATA" /data/local/tmp/padtouch 2>/dev/null
  en=$(grep -m1 '^enabled=' "$CFG" 2>/dev/null | cut -d= -f2 | tr -d ' \r')
  printf 'running=0\nenabled=%s\n' "${en:-0}" > "$STATUS"
  printf 'running=0\nenabled=%s\n' "${en:-0}" > "$MIRROR_STATUS"
  chmod 644 "$STATUS" "$MIRROR_STATUS" 2>/dev/null
}

stop_daemon() {
  if [ -f "$PIDFILE" ]; then
    kill "$(cat "$PIDFILE" 2>/dev/null)" 2>/dev/null
  fi
  pkill -x padtouch 2>/dev/null
  i=0
  while pidof padtouch >/dev/null 2>&1 && [ "$i" -lt 20 ]; do
    sleep 0.1
    i=$((i + 1))
  done
  pkill -x padtouch 2>/dev/null
  rm -f "$PIDFILE"
  write_stopped_status
}

start_daemon() {
  if [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE" 2>/dev/null)" 2>/dev/null; then
    for p in $(pidof padtouch); do kill -HUP "$p" 2>/dev/null; done
    return 0
  fi
  rm -f "$PIDFILE"
  nohup setsid sh "$MODDIR/service.sh" >/dev/null 2>&1 &
}

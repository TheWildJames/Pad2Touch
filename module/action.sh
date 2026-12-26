#!/system/bin/sh
# KernelSU action button: start/stop the padtouch daemon and mirror it in
# module.prop description. `action.sh sync` applies config enabled= without toggling
# (used by the PadTouch app switch).
MODDIR=${0%/*}
. "$MODDIR/common.sh"

if [ ! -f "$CFG" ]; then
  echo "PadTouch: config not found"
  exit 1
fi

if [ "$1" = "sync" ]; then
  if is_enabled; then
    set_module_status Running
    start_daemon
    echo "PadTouch daemon ENABLED"
  else
    stop_daemon
    set_module_status Stopped
    echo "PadTouch daemon STOPPED"
  fi
  exit 0
fi

if is_enabled; then
  set_enabled 0
  stop_daemon
  set_module_status Stopped
  echo "PadTouch daemon STOPPED"
else
  set_enabled 1
  set_module_status Running
  start_daemon
  echo "PadTouch daemon ENABLED"
fi

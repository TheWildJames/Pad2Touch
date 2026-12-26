#!/system/bin/sh
# Creates the default config on first install. Config lives outside the module
# dir so updates never touch it; daemon reloads it on SIGHUP.
CFG_DIR=/data/adb/padtouch
CFG=$CFG_DIR/config.conf

mkdir -p "$CFG_DIR"

if [ ! -f "$CFG" ]; then
  cat > "$CFG" <<'EOF'
# PadTouch config - edited by the PadTouch Overlay app. Reloaded on SIGHUP.
enabled=1
# gamepad=8BitDo        # substring of gamepad name; empty = first gamepad found
screen_x=1080
screen_y=2400
pointer_x=540
pointer_y=1200
pointer_speed=1400
deadzone=15
look_sens_x=100
look_sens_y=100
look_curve=140
# look_box=x1,y1,x2,y2 canonical camera drag box; drag the LOOK box in the overlay editor to set it (omit = default right-side area).
tap_ms=70
long_ms=650
# On-screen virtual joystick widgets: centre x,y and drag radius in px (0,0,0 = off).
# Place them by dragging L and R in the PadTouch Overlay app's edit layout.
stick_l=0,0,0
stick_r=0,0,0

# Actions: none | tap | hold | long | recenter
#          tap:X,Y | long:X,Y | swipe:X1,Y1,X2,Y2,MS
bind_a=tap
bind_b=none
bind_x=long
bind_y=none
bind_l1=none
bind_r1=none
bind_l2=none
bind_r2=none
bind_select=recenter
bind_start=none
bind_l3=none
bind_r3=none
bind_up=none
bind_down=none
bind_left=none
bind_right=none
EOF
  chmod 644 "$CFG"
fi

chmod 755 "$MODPATH/bin/padtouch"
chmod 755 "$MODPATH/service.sh" "$MODPATH/hotinstall.sh" "$MODPATH/uninstall.sh" "$MODPATH/action.sh" "$MODPATH/common.sh" 2>/dev/null

# Install/update the PadTouch Overlay app while the module installs.
# pm is available from the module install context (root, Android booted).
APK="$MODPATH/padtouch-overlay.apk"
if [ -f "$APK" ]; then
  cp -f "$APK" /data/local/tmp/padtouch-overlay.apk 2>/dev/null
  if pm install -r "$APK" >/dev/null 2>&1; then
    echo "- PadTouch Overlay app installed"
  else
    echo "! Could not install PadTouch Overlay app automatically; APK at $APK"
  fi
fi

# No reboot needed: hot install replaces the files and the run script restarts the daemon.
export MODULE_HOT_INSTALL_REQUEST=true
export MODULE_HOT_RUN_SCRIPT=hotinstall.sh

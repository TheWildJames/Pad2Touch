package io.github.thewildjames.padtouch.overlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.view.Gravity;
import android.view.WindowManager;

/** Full-screen overlay window hosting the marker editor and live pointer. */
public class OverlayService extends Service {
    public static final String ACTION_SHOW = "show";
    public static final String ACTION_EDIT = "edit";
    public static final String ACTION_TEST = "test";
    public static final String ACTION_HIDE = "hide";

    public static volatile boolean running;
    public static volatile boolean testing;

    private WindowManager wm;
    private OverlayView view;
    private WindowManager.LayoutParams lp;

    @Override
    public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        view = new OverlayView(this);

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 0;
        lp.y = 0;
        lp.alpha = 1f;
        wm.addView(view, lp);

        startForeground(1, buildNotification());
        running = true;
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel("padtouch", "PadTouch overlay",
                    NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, "padtouch")
                : new Notification.Builder(this);
        return b.setContentTitle("PadTouch Overlay")
                .setContentText("Controller-to-touch layout overlay")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        testing = false;
        if (view.isCollapsed()) setCollapsed(false);
        if (ACTION_HIDE.equals(action)) {
            setTesterFlag(false);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_EDIT.equals(action)) {
            setTesterFlag(false);
            view.setTestMode(false);
            setEditMode(true);
        } else if (ACTION_TEST.equals(action)) {
            setEditMode(false);
            view.setTestMode(true);
            setTesterFlag(true);
            testing = true;
        } else {
            setTesterFlag(false);
            view.setTestMode(false);
            setEditMode(false);
        }
        return START_STICKY;
    }

    /** While the tester overlay is open the daemon must not inject any touches. */
    private void setTesterFlag(final boolean on) {
        final String cmd = on
                ? "mkdir -p /data/adb/padtouch; : > /data/adb/padtouch/tester; chmod 644 /data/adb/padtouch/tester"
                : "rm -f /data/adb/padtouch/tester";
        new Thread(() -> {
            try {
                new ProcessBuilder("su", "-c", cmd).start().waitFor();
            } catch (Exception ignored) {
            }
        }).start();
    }

    public void exitEditMode() {
        view.setTestMode(false);
        setEditMode(false);
    }

    /** HIDE button in edit mode: drop the overlay so the app below can be used. */
    public void hideOverlay() {
        setTesterFlag(false);
        stopSelf();
    }

    /** Collapse the overlay down to just the floating HIDE/SHOW button so touches reach the game/app. */
    public void setCollapsed(boolean collapsed) {
        view.setCollapsed(collapsed);
        if (lp == null || view == null) return;
        if (collapsed) {
            int[] b = view.collapsedBounds();
            lp.width = b[2];
            lp.height = b[3];
            lp.x = b[0];
            lp.y = b[1];
        } else {
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.MATCH_PARENT;
            lp.x = 0;
            lp.y = 0;
        }
        try {
            wm.updateViewLayout(view, lp);
        } catch (Throwable ignored) {
        }
    }

    /** Restrict touches in edit mode to the interactive items; the rest passes to the app below. */
    public void setTouchableRegion(android.graphics.Region region) {
        try {
            java.lang.reflect.Field f;
            try {
                f = WindowManager.LayoutParams.class.getField("touchableRegion");
                f.set(lp, region);
            } catch (NoSuchFieldException e) {
                java.lang.reflect.Method m = WindowManager.LayoutParams.class
                        .getMethod("setTouchableRegion", android.graphics.Region.class);
                m.invoke(lp, region);
            }
            wm.updateViewLayout(view, lp);
        } catch (Throwable t) {
            android.util.Log.w("PadTouch", "touchableRegion failed: " + t);
        }
    }

    private void setEditMode(boolean edit) {
        view.setEditMode(edit);
        if (edit) {
            lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
            lp.alpha = 1f;
        } else {
            // touch-through: touches land on the app below the overlay
            lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            // stay at/below the untrusted-touch blocking threshold (0.8)
            lp.alpha = 0.79f;
        }
        try {
            wm.updateViewLayout(view, lp);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        testing = false;
        setTesterFlag(false);
        try {
            if (view != null) wm.removeView(view);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

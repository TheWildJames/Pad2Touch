package io.github.thewildjames.padtouch.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Edit overlay: place the L/R joystick widgets, add/remove/move/resize button
 * marker instances (a controller button can own several markers) and a single
 * draggable toolbar (SAVE / HIDE / ADD / REMOVE). All layout coordinates are
 * canonical portrait screen px mapped into the display rotation via fwd/inv.
 */
public class OverlayView extends View {

    private static final String CFG_MIRROR = "/data/local/tmp/padtouch/config.conf";
    private static final String STATUS_MIRROR = "/data/local/tmp/padtouch/status";
    private static final String REAL_CFG = "/data/adb/padtouch/config.conf";

    private static final String[] KEYS = {"a", "b", "x", "y", "l1", "r1", "l2", "r2", "select", "start", "l3", "r3",
            "up", "down", "left", "right", "t1", "t2", "t3", "t4", "t5"};
    private static final String[] LABELS = {"A", "B", "X", "Y", "L1", "R1", "L2", "R2", "SEL", "STA", "L3", "R3",
            "DU", "DD", "DL", "DR", "1", "2", "3", "4", "5"};
    private static final int[] COLORS = {
            0xFF4CAF50, 0xFFE53935, 0xFF1E88E5, 0xFFFFB300,
            0xFF8E24AA, 0xFF8E24AA, 0xFFFF7043, 0xFFFF7043,
            0xFF00ACC1, 0xFF00ACC1, 0xFF7CB342, 0xFFD81B60,
            0xFF3949AB, 0xFF3949AB, 0xFF3949AB, 0xFF3949AB,
            0xFFFDD835, 0xFFFDD835, 0xFFFDD835, 0xFFFDD835, 0xFFFDD835
    };

    private static class Marker {
        String key, label;
        int color;
        int bit;          // controller-button index for tester highlight, or -1 for targets
        float x, y, size; // canonical centre + radius px
    }

    private static class Joy {
        String key, label;
        int cx, cy, r;
        boolean placed;
    }

    private static final float[] BAR_W = {56, 56, 56, 56, 56};   // equal square: save / hide / add / remove / edit
    private static final float BAR_H = 56, BAR_GAP = 6;
    private static final String[] BAR_LABEL = {"\u2714", "\uD83D\uDC41", "+", "\u2212", "\u270E"};
    private static final int[] BAR_COLOR = {0xFF2FB98A, 0xFF607D8B, 0xFF3D8BFD, 0xFFD9534F, 0xFFF5A623};
    private static final float SUB_W = 52, SUB_H = 52, SUB_GAP = 6;
    private static final float KEY_W = 56;   // chosen-key chip beside the edit button
    private static final String[] SUB_LABEL = {"\u2212", "+", "\u2714"};
    private static final int[] SUB_COLOR = {0xFFD9534F, 0xFF3D8BFD, 0xFF2FB98A};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Map<String, String> raw = new LinkedHashMap<>();
    private final List<Marker> markers = new ArrayList<>();
    private final java.util.Set<String> disabled = new java.util.HashSet<>();
    private final Joy joyL = new Joy();
    /* Draggable look-drag box in canonical coords (replaces right joystick). */
    private final float LOOK_MIN = 240f;
    private float lookX1, lookY1, lookX2, lookY2;
    private boolean lookPlaced = false;
    private boolean lookDefault = true;
    private int dragLook = 0;          // 0 none, 1 move, 2..5 corner (0..3)
    private float lookDragOffX, lookDragOffY;
    private String configText = "";
    private long configStamp = -1;
    private boolean editMode = false;
    private boolean testMode = false;
    private boolean addMode = false, removeMode = false;
    private int btnMask = 0;
    private final android.content.SharedPreferences prefs;

    private float lstickX, lstickY, rstickX, rstickY;

    private int width = 1080, height = 2400;
    private int canonW = 1080, canonH = 2400;
    private int rot = 0, rotSent = -1;
    private boolean collapsed = false;

    private float barX = -1, barY = -1;
    private boolean barDown = false, barMoved = false;
    private int barBtn = -1;
    private float barDragOffX, barDragOffY, barStartX, barStartY;

    private int dragMarker = -1;
    private Joy dragJoy = null;
    private float dragOffX, dragOffY;
    private int editMarker = -1;        // single-marker edit mode (- / + size, move, per-button save)
    private boolean editSelectMode = false; // pencil pressed: next tap picks a marker
    private boolean subDown = false;
    private int subBtn = -1;

    private int[] viewLoc = new int[2];
    private float offX = 0, offY = 0;

    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            syncRotation();
            pollStatus();
            maybeReloadConfig();
            invalidate();
            handler.postDelayed(this, 16);
        }
    };

    public OverlayView(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        prefs = ctx.getSharedPreferences("padtouch", Context.MODE_PRIVATE);
        width = ctx.getResources().getDisplayMetrics().widthPixels;
        height = ctx.getResources().getDisplayMetrics().heightPixels;
        joyL.key = "stick_l"; joyL.label = "L";

        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setColor(Color.WHITE);
        strokePaint.setStrokeWidth(dp(2));
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(dp(12));
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);
        dimPaint.setColor(0xB0000000);

        loadConfig(true);
    }

    public void setEditMode(boolean edit) {
        editMode = edit;
        dragMarker = -1;
        dragJoy = null;
        barDown = false;
        if (!edit) { addMode = false; removeMode = false; editSelectMode = false; editMarker = -1; }
        dragLook = 0;
        invalidate();
    }

    public void setTestMode(boolean test) {
        testMode = test;
        invalidate();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        handler.post(poller);
    }

    @Override
    protected void onDetachedFromWindow() {
        handler.removeCallbacks(poller);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) { width = w; height = h; }
    }

    private float dp(float v) { return v * density; }

    private int currentRotation() {
        try {
            android.view.WindowManager wm =
                    (android.view.WindowManager) getContext().getSystemService(Context.WINDOW_SERVICE);
            return wm.getDefaultDisplay().getRotation();
        } catch (Exception e) {
            return 0;
        }
    }

    private float[] fwd(float cx, float cy) {
        switch (rot) {
            case 1: return new float[]{cy, canonW - cx};
            case 2: return new float[]{canonW - cx, canonH - cy};
            case 3: return new float[]{canonH - cy, cx};
            default: return new float[]{cx, cy};
        }
    }

    private float[] inv(float sx, float sy) {
        switch (rot) {
            case 1: return new float[]{canonW - sy, sx};
            case 2: return new float[]{canonW - sx, canonH - sy};
            case 3: return new float[]{sy, canonH - sx};
            default: return new float[]{sx, sy};
        }
    }

    private void sendRotation(final int r) {
        new Thread(() -> {
            try {
                new ProcessBuilder("su", "-c",
                        "mkdir -p /data/adb/padtouch; echo " + r + " > /data/adb/padtouch/rotation")
                        .start().waitFor();
            } catch (Exception ignored) {
            }
        }).start();
    }

    private void syncRotation() {
        int r = currentRotation();
        if (r != rotSent) {
            rot = r;
            rotSent = r;
            if (lookDefault) lookPlaced = false;
            sendRotation(r);
            if (collapsed && getContext() instanceof OverlayService)
                ((OverlayService) getContext()).setCollapsed(true);
        }
    }

    private float[] vp(float cx, float cy) {
        float[] l = fwd(cx, cy);
        return new float[]{l[0] - offX, l[1] - offY};
    }

    // ---- config / status -------------------------------------------------

    private String readFile(String path) {
        try (FileInputStream in = new FileInputStream(path)) {
            byte[] buf = new byte[8192];
            int n = in.read(buf);
            return n > 0 ? new String(buf, 0, n, StandardCharsets.UTF_8) : "";
        } catch (Exception e) {
            return null;
        }
    }

    private long lastCfgCheck = 0;
    private void maybeReloadConfig() {
        if (dragMarker >= 0 || dragJoy != null || dragLook != 0 || barDown) return;
        long now = System.currentTimeMillis();
        if (now - lastCfgCheck < 500) return;
        lastCfgCheck = now;
        File f = new File(CFG_MIRROR);
        long stamp = f.exists() ? f.lastModified() : -1;
        if (stamp != configStamp) loadConfig(true);
    }

    private void loadConfig(boolean rebuild) {
        File f = new File(CFG_MIRROR);
        configStamp = f.exists() ? f.lastModified() : -1;
        String text = readFile(CFG_MIRROR);
        if (text == null) return;
        configText = text;
        raw.clear();
        for (String line : text.split("\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            int i = s.indexOf('=');
            if (i > 0) raw.put(s.substring(0, i).trim(), s.substring(i + 1).trim());
        }
        canonW = parseInt(raw.get("screen_x"), canonW);
        canonH = parseInt(raw.get("screen_y"), canonH);
        if (canonW < 200) canonW = 1080;
        if (canonH < 200) canonH = 2400;
        disabled.clear(); // legacy hide/disable feature removed; never mask buttons
        parseJoy(joyL, raw.get("stick_l"));
        lookPlaced = false;
        lookDefault = true;
        String lb = raw.get("look_box");
        if (lb != null) {
            String[] q = lb.split(",");
            if (q.length == 4) {
                float ax = parseFloat(q[0], 0), ay = parseFloat(q[1], 0);
                float bx = parseFloat(q[2], 0), by = parseFloat(q[3], 0);
                if (ax > bx) { float t = ax; ax = bx; bx = t; }
                if (ay > by) { float t = ay; ay = by; by = t; }
                ax = clamp(ax, 0, canonW - 1); bx = clamp(bx, 0, canonW - 1);
                ay = clamp(ay, 0, canonH - 1); by = clamp(by, 0, canonH - 1);
                if (bx - ax >= LOOK_MIN && by - ay >= LOOK_MIN) {
                    lookX1 = ax; lookY1 = ay; lookX2 = bx; lookY2 = by;
                    lookPlaced = true;
                    lookDefault = false;
                }
            }
        }
        if (rebuild) rebuildMarkers();
    }

    private void parseJoy(Joy j, String v) {
        j.placed = false;
        j.r = 0;
        if (v == null) return;
        String[] p = v.split(",");
        if (p.length < 3) return;
        int x = parseInt(p[0], 0), y = parseInt(p[1], 0), r = parseInt(p[2], 0);
        if (r > 0) { j.cx = x; j.cy = y; j.r = r; j.placed = true; }
    }

    private static int parseInt(String s, int def) {
        if (s == null) return def;
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private static float parseFloat(String s, float def) {
        try { return Float.parseFloat(s.trim()); } catch (Exception e) { return def; }
    }

    private static int keyIndex(String key) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(key)) return i;
        return -1;
    }

    private boolean isCycleKey(String key) {
        String b = raw.get("bind_" + key);
        return b != null && (b.startsWith("cycle:") || b.startsWith("cycleup:") || b.startsWith("cycledown:"));
    }

    private Marker newMarker(int keyIdx, float x, float y, float size) {
        Marker m = new Marker();
        m.key = KEYS[keyIdx];
        m.label = LABELS[keyIdx];
        m.color = COLORS[keyIdx];
        m.bit = keyIdx < 16 ? keyIdx : -1;
        m.x = x; m.y = y; m.size = size;
        return m;
    }

    private void rebuildMarkers() {
        markers.clear();
        String line = raw.get("markers");
        if (line != null) {
            if (line.isEmpty()) return;
            for (String seg : line.split(";")) {
                seg = seg.trim();
                if (seg.isEmpty()) continue;
                String[] p = seg.split(":");
                if (p.length < 4) continue;
                String mk = p[0].trim();
                if (isCycleKey(mk)) continue; // cycle triggers own their button now
                int ki = keyIndex(mk);
                if (ki < 0) continue;
                int x = parseInt(p[1], 0), y = parseInt(p[2], 0), sz = parseInt(p[3], 63);
                if (sz < 12) sz = 12;
                markers.add(newMarker(ki, x, y, sz));
            }
            return;
        }
        // legacy: synthesize marker instances from old bind_<key>=tap:x,y layout
        for (int ki = 0; ki < KEYS.length; ki++) {
            String b = raw.get("bind_" + KEYS[ki]);
            if (b == null) continue;
            if (b.startsWith("cycle:") || b.startsWith("cycleup:") || b.startsWith("cycledown:")) continue;
            String coords = null;
            if (b.startsWith("tap:")) coords = b.substring(4);
            else if (b.startsWith("long:")) coords = b.substring(5);
            if (coords == null) continue;
            String[] p = coords.split(",");
            if (p.length >= 2)
                markers.add(newMarker(ki, parseInt(p[0], 0), parseInt(p[1], 0), dp(24)));
        }
    }

    private float[] joyPos(Joy j) {
        if (j.placed) return new float[]{j.cx, j.cy};
        if (j == joyL) return new float[]{canonW - dp(196), canonH - dp(90)};
        return new float[]{canonW - dp(72), canonH - dp(90)};
    }

    private void pollStatus() {
        String s = readFile(STATUS_MIRROR);
        if (s == null) return;
        for (String line : s.split("\n")) {
            int i = line.indexOf('=');
            if (i <= 0) continue;
            String k = line.substring(0, i).trim();
            String v = line.substring(i + 1).trim();
            if (k.equals("lstick")) {
                String[] p = v.split(",");
                if (p.length >= 2) { lstickX = parseFloat(p[0], 0); lstickY = parseFloat(p[1], 0); }
            } else if (k.equals("rstick")) {
                String[] p = v.split(",");
                if (p.length >= 2) { rstickX = parseFloat(p[0], 0); rstickY = parseFloat(p[1], 0); }
            } else if (k.equals("btn_mask")) {
                try { btnMask = Integer.parseInt(v.trim(), 16); } catch (Exception ignored) {}
            }
        }
    }

    // ---- toolbar ----------------------------------------------------------

    private float barButtonsW() {
        float w = 0;
        for (int i = 0; i < BAR_W.length; i++) w += dp(BAR_W[i]) + (i > 0 ? dp(BAR_GAP) : 0);
        return w;
    }

    private float barTotalW() { return barButtonsW() + dp(BAR_GAP) + dp(KEY_W); }

    private void loadBarPosOnce() {
        if (barX >= 0) return;
        float px = prefs.getFloat("bar_x", -1), py = prefs.getFloat("bar_y", -1);
        if (px >= 0 && py >= 0) {
            barX = px; barY = py;
        } else {
            barX = canonW - barTotalW() - dp(10);
            barY = dp(110);
        }
        barX = clamp(barX, 0, Math.max(0, canonW - barTotalW()));
    }

    private float[] barRect(int idx) {
        loadBarPosOnce();
        float x = barX;
        for (int i = 0; i < idx; i++) x += dp(BAR_W[i]) + dp(BAR_GAP);
        return new float[]{x, barY, x + dp(BAR_W[idx]), barY + dp(BAR_H)};
    }

    private float subPanelW() { return dp(SUB_W) * 3 + dp(SUB_GAP) * 2; }

    private float[] subRect(int idx) {
        loadBarPosOnce();
        float x0 = barX + (barButtonsW() - subPanelW()) / 2f;
        float y0 = barY + dp(BAR_H) + dp(12);
        float x = x0;
        for (int i = 0; i < idx; i++) x += dp(SUB_W) + dp(SUB_GAP);
        return new float[]{x, y0, x + dp(SUB_W), y0 + dp(SUB_H)};
    }

    // ---- collapsed floating SHOW button -----------------------------------

    public int[] collapsedBounds() {
        float[] r = barRect(1); // HIDE button centre
        float[] lc = fwd((r[0] + r[2]) / 2f, (r[1] + r[3]) / 2f);
        int w = (int) (dp(76) + dp(20)), h = (int) (dp(48) + dp(20));
        if (rot % 2 == 1) { int t = w; w = h; h = t; }
        return new int[]{(int) lc[0] - w / 2, (int) lc[1] - h / 2, w, h};
    }

    public boolean isCollapsed() { return collapsed; }

    public void setCollapsed(boolean v) { collapsed = v; invalidate(); }

    // ---- drawing ----------------------------------------------------------

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        getLocationOnScreen(viewLoc);
        offX = viewLoc[0];
        offY = viewLoc[1];
        if (currentRotation() != rot) syncRotation();

        if (collapsed) {
            drawCollapsedButton(c);
            return;
        }
        boolean showAll = editMode || testMode;
        drawJoyWidget(c, joyL, editMode ? 0 : lstickX, editMode ? 0 : lstickY, showAll);
        // Right stick is a drag box now: drawn only while editing/testing.
        if (editMode || testMode) drawLookBox(c);

        for (int i = 0; i < markers.size(); i++) {
            Marker m = markers.get(i);
            float alpha = editMode && i == editMarker ? 0.95f : (editMode ? 0.65f : (testMode ? 0.5f : 0.3f));
            float[] q = vp(m.x, m.y);
            boolean pressed = m.bit >= 0 && (btnMask & (1 << m.bit)) != 0 && !editMode;
            drawMarker(c, q[0], q[1], m.size, m.color, m.label, pressed ? 0.95f : alpha);
            if (pressed) {
                strokePaint.setAlpha(255);
                c.drawCircle(q[0], q[1], m.size + dp(4), strokePaint);
            }
        }

        if (editMode) {
            drawToolbar(c);
            if (addMode) drawPicker(c);
            if (removeMode) drawHint(c, "Tap a button marker to remove it");
            if (editSelectMode) drawHint(c, "Tap a button marker to edit it");
            if (editMarker >= 0) drawSubPanel(c);
        }
    }

    private void ensureLookBox() {
        if (lookPlaced) return;
        // Default matches daemon CameraMode.SWIPE rect 0.50-0.98 x 0.15-0.90 in current orientation.
        float lw = (rot % 2 == 1) ? canonH : canonW;
        float lh = (rot % 2 == 1) ? canonW : canonH;
        float[] pts = {0.50f * lw, 0.15f * lh, 0.98f * lw, 0.15f * lh,
                0.50f * lw, 0.90f * lh, 0.98f * lw, 0.90f * lh};
        float ax = Float.MAX_VALUE, ay = Float.MAX_VALUE, bx = -Float.MAX_VALUE, by = -Float.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            float[] cc = inv(pts[i * 2], pts[i * 2 + 1]);
            ax = Math.min(ax, cc[0]); bx = Math.max(bx, cc[0]);
            ay = Math.min(ay, cc[1]); by = Math.max(by, cc[1]);
        }
        lookX1 = clamp(ax, 0, canonW - 1); lookX2 = clamp(bx, 0, canonW - 1);
        lookY1 = clamp(ay, 0, canonH - 1); lookY2 = clamp(by, 0, canonH - 1);
        if (lookX2 - lookX1 < LOOK_MIN) lookX2 = Math.min(canonW - 1, lookX1 + LOOK_MIN);
        if (lookY2 - lookY1 < LOOK_MIN) lookY2 = Math.min(canonH - 1, lookY1 + LOOK_MIN);
        lookPlaced = true;
    }

    private float[] lookCornerCanon(int k) {
        switch (k) {
            case 0: return new float[]{lookX1, lookY1};
            case 1: return new float[]{lookX2, lookY1};
            case 2: return new float[]{lookX2, lookY2};
            default: return new float[]{lookX1, lookY2};
        }
    }

    private int lookCornerHit(float x, float y) {
        ensureLookBox();
        float bestD = dp(32);
        int best = -1;
        for (int k = 0; k < 4; k++) {
            float[] p = lookCornerCanon(k);
            float d = dist(x, y, p[0], p[1]);
            if (d <= bestD) { bestD = d; best = k; }
        }
        return best;
    }

    private void drawLookBox(Canvas c) {
        ensureLookBox();
        float[] q = new float[8];
        for (int k = 0; k < 4; k++) {
            float[] p = lookCornerCanon(k);
            float[] v = vp(p[0], p[1]);
            q[k * 2] = v[0]; q[k * 2 + 1] = v[1];
        }
        float l = Math.min(Math.min(q[0], q[2]), Math.min(q[4], q[6]));
        float t = Math.min(Math.min(q[1], q[3]), Math.min(q[5], q[7]));
        float r = Math.max(Math.max(q[0], q[2]), Math.max(q[4], q[6]));
        float b = Math.max(Math.max(q[1], q[3]), Math.max(q[5], q[7]));
        fillPaint.setColor(0x3320C997);
        c.drawRoundRect(l, t, r, b, dp(10), dp(10), fillPaint);
        strokePaint.setColor(0xFF20C997);
        strokePaint.setAlpha(255);
        strokePaint.setStrokeWidth(dp(3));
        c.drawRoundRect(l, t, r, b, dp(10), dp(10), strokePaint);
        strokePaint.setStrokeWidth(dp(2));
        for (int k = 0; k < 4; k++) {
            fillPaint.setColor(0xFF20C997);
            c.drawCircle(q[k * 2], q[k * 2 + 1], dp(11), fillPaint);
            strokePaint.setColor(0xFFFFFFFF);
            c.drawCircle(q[k * 2], q[k * 2 + 1], dp(11), strokePaint);
            strokePaint.setColor(0xFF20C997);
        }
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setAlpha(255);
        textPaint.setTextSize(dp(13));
        c.drawText("LOOK DRAG", (l + r) / 2f, t - dp(10), textPaint);
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(dp(12));
        strokePaint.setColor(Color.WHITE);
        strokePaint.setAlpha(255);
    }

    private void drawMarker(Canvas c, float x, float y, float r, int color, String label, float alpha) {
        fillPaint.setColor(color);
        fillPaint.setAlpha((int) (255 * alpha));
        c.drawCircle(x, y, r, fillPaint);
        strokePaint.setAlpha((int) (255 * Math.min(1f, alpha + 0.3f)));
        c.drawCircle(x, y, r, strokePaint);
        textPaint.setAlpha(255);
        c.drawText(label, x, y + textPaint.getTextSize() / 3f, textPaint);
        strokePaint.setAlpha(255);
    }

    private void drawJoyWidget(Canvas c, Joy j, float dx, float dy, boolean showAll) {
        if (!j.placed) {
            if (!editMode) return;
            float[] p = joyPos(j);
            float[] q = vp(p[0], p[1]);
            drawMarker(c, q[0], q[1], dp(24), 0xFF616161, j.label, 0.5f);
            return;
        }
        float[] lp = vp(j.cx, j.cy);
        float cx = lp[0], cy = lp[1];
        float r = j.r;
        float knobR = r * 0.36f;
        boolean active = Math.abs(dx) > 0.02f || Math.abs(dy) > 0.02f;
        fillPaint.setColor(0x22FFFFFF);
        c.drawCircle(cx, cy, r, fillPaint);
        strokePaint.setAlpha(220);
        c.drawCircle(cx, cy, r, strokePaint);
        float max = r - knobR;
        float kx = cx + dx * max, ky = cy + dy * max;
        fillPaint.setColor(active ? 0xFFFF4081 : 0xE0FFFFFF);
        c.drawCircle(kx, ky, knobR, fillPaint);
        strokePaint.setAlpha(200);
        c.drawCircle(kx, ky, knobR, strokePaint);
        if (showAll) {
            textPaint.setAlpha(255);
            c.drawText(j.label, kx, ky + textPaint.getTextSize() / 3f, textPaint);
        }
        strokePaint.setAlpha(255);
    }

    private void drawIconButton(Canvas c, float[] r, int color, String icon, boolean pressed) {
        boolean vert = rot % 2 == 1;
        float ccx = (r[0] + r[2]) / 2f, ccy = (r[1] + r[3]) / 2f;
        float[] lc = fwd(ccx, ccy);
        float cx = lc[0] - offX, cy = lc[1] - offY;
        float lw = vert ? (r[3] - r[1]) : (r[2] - r[0]);
        float lh = vert ? (r[2] - r[0]) : (r[3] - r[1]);
        float x0 = cx - lw / 2f, y0 = cy - lh / 2f, x1 = cx + lw / 2f, y1 = cy + lh / 2f;
        fillPaint.setColor(color);
        fillPaint.setAlpha(pressed ? 255 : 235);
        c.drawRoundRect(x0, y0, x1, y1, dp(12), dp(12), fillPaint);
        strokePaint.setAlpha(255);
        c.drawRoundRect(x0, y0, x1, y1, dp(12), dp(12), strokePaint);
        textPaint.setAlpha(255);
        textPaint.setTextSize(dp(22));
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        c.drawText(icon, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint);
        textPaint.setTextSize(dp(12));
    }

    private void drawToolbar(Canvas c) {
        for (int i = 0; i < BAR_W.length; i++) {
            drawIconButton(c, barRect(i), BAR_COLOR[i], BAR_LABEL[i], barBtn == i && barDown);
        }
        if (editMarker < 0 || editMarker >= markers.size()) return;
        Marker m = markers.get(editMarker);
        float[] r = barRect(BAR_W.length - 1);
        float x1 = r[2] + dp(BAR_GAP);
        float[] lc = fwd((x1 + x1 + dp(KEY_W)) / 2f, (r[1] + r[3]) / 2f);
        float cx = lc[0] - offX, cy = lc[1] - offY;
        boolean vert = rot % 2 == 1;
        float lw = vert ? (r[3] - r[1]) : dp(KEY_W);
        float lh = vert ? dp(KEY_W) : (r[3] - r[1]);
        float x0 = cx - lw / 2f, y0 = cy - lh / 2f;
        fillPaint.setColor(0xEE11161D);
        fillPaint.setAlpha(240);
        c.drawRoundRect(x0, y0, x0 + lw, y0 + lh, dp(12), dp(12), fillPaint);
        strokePaint.setColor(BAR_COLOR[4]);
        strokePaint.setAlpha(255);
        c.drawRoundRect(x0, y0, x0 + lw, y0 + lh, dp(12), dp(12), strokePaint);
        strokePaint.setColor(0xFFFFFFFF);
        textPaint.setAlpha(255);
        textPaint.setTextSize(dp(15));
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        c.drawText(m.label, cx, cy - (fm.ascent + fm.descent) / 2f, textPaint);
        textPaint.setTextSize(dp(12));
    }

    private void drawSubPanel(Canvas c) {
        if (editMarker < 0 || editMarker >= markers.size()) return;
        Marker m = markers.get(editMarker);
        for (int i = 0; i < 3; i++) {
            drawIconButton(c, subRect(i), SUB_COLOR[i], SUB_LABEL[i], subBtn == i && subDown);
        }
        float[] q = vp(m.x, m.y);
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setAlpha(255);
        strokePaint.setStrokeWidth(dp(3));
        c.drawCircle(q[0], q[1], m.size + dp(8), strokePaint);
        strokePaint.setStrokeWidth(dp(2));
    }

    private void drawHint(Canvas c, String text) {
        float cx = getWidth() / 2f, y = dp(80);
        textPaint.setTextSize(dp(16));
        fillPaint.setColor(0xCC000000);
        float tw = textPaint.measureText(text);
        c.drawRoundRect(cx - tw / 2 - dp(16), y - dp(28), cx + tw / 2 + dp(16), y + dp(12), dp(12), dp(12), fillPaint);
        textPaint.setAlpha(255);
        c.drawText(text, cx, y, textPaint);
        textPaint.setTextSize(dp(12));
    }

    private void drawCollapsedButton(Canvas c) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float w = dp(76), h = dp(48);
        float r0 = cx - w / 2f, t0 = cy - h / 2f, r1 = cx + w / 2f, b1 = cy + h / 2f;
        fillPaint.setColor(0xFF607D8B);
        fillPaint.setAlpha(240);
        c.drawRoundRect(r0, t0, r1, b1, dp(12), dp(12), fillPaint);
        strokePaint.setAlpha(255);
        c.drawRoundRect(r0, t0, r1, b1, dp(12), dp(12), strokePaint);
        textPaint.setAlpha(255);
        textPaint.setTextSize(dp(14));
        c.drawText("SHOW", cx, cy + textPaint.getTextSize() / 3f, textPaint);
        textPaint.setTextSize(dp(12));
    }

    private int pickerCell() { return (int) dp(60); }

    private int[] pickerItems() {
        // buttons currently assigned to cycle stepping are not addable targets
        int[] tmp = new int[KEYS.length];
        int n = 0;
        for (int i = 0; i < KEYS.length; i++) if (!isCycleKey(KEYS[i])) tmp[n++] = i;
        int[] out = new int[n];
        System.arraycopy(tmp, 0, out, 0, n);
        return out;
    }

    private float[] pickerOrigin() {
        int cell = pickerCell();
        int rows = (pickerItems().length + 3) / 4;
        return new float[]{(getWidth() - cell * 4) / 2f, (getHeight() - cell * rows) / 2f, cell};
    }

    private void drawPicker(Canvas c) {
        c.drawRect(0, 0, getWidth(), getHeight(), dimPaint);
        float[] o = pickerOrigin();
        float ox = o[0], oy = o[1], cell = o[2];
        int[] items = pickerItems();
        int rows = (items.length + 3) / 4;
        fillPaint.setColor(0xEE181D25);
        c.drawRoundRect(ox - dp(12), oy - dp(44), ox + cell * 4 + dp(12), oy + cell * rows + dp(12), dp(16), dp(16), fillPaint);
        textPaint.setAlpha(255);
        textPaint.setTextSize(dp(15));
        c.drawText("ADD BUTTON — tap one", ox + cell * 2, oy - dp(14), textPaint);
        textPaint.setTextSize(dp(12));
        for (int j = 0; j < items.length; j++) {
            int i = items[j];
            int col = j % 4, row = j / 4;
            float cx = ox + col * cell + cell / 2f, cy = oy + row * cell + cell / 2f;
            fillPaint.setColor(COLORS[i]);
            fillPaint.setAlpha(255);
            c.drawCircle(cx, cy, cell * 0.38f, fillPaint);
            strokePaint.setAlpha(255);
            c.drawCircle(cx, cy, cell * 0.38f, strokePaint);
            textPaint.setAlpha(255);
            c.drawText(LABELS[i], cx, cy + textPaint.getTextSize() / 3f, textPaint);
        }
    }

    // ---- touch ------------------------------------------------------------

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (collapsed) {
            if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                if (getContext() instanceof OverlayService)
                    ((OverlayService) getContext()).setCollapsed(false);
            }
            return true;
        }
        if (!editMode) return false;

        getLocationOnScreen(viewLoc);
        offX = viewLoc[0];
        offY = viewLoc[1];
        syncRotation();

        if (addMode) {
            if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                float vx = e.getRawX() - offX, vy = e.getRawY() - offY;
                float[] o = pickerOrigin();
                int col = (int) ((vx - o[0]) / o[2]);
                int row = (int) ((vy - o[1]) / o[2]);
                int[] items = pickerItems();
                int rows = (items.length + 3) / 4;
                if (col >= 0 && col < 4 && row >= 0 && row < rows) {
                    int j = row * 4 + col;
                    if (j < items.length) {
                        int ki = items[j];
                        markers.add(newMarker(ki, canonW / 2f, canonH / 2f, dp(24)));
                        editMarker = markers.size() - 1;
                        addMode = false;
                        Toast.makeText(getContext(), LABELS[ki] + " added — move it, set size, then ✓",
                                Toast.LENGTH_SHORT).show();
                    }
                } else {
                    addMode = false;
                }
                invalidate();
            }
            return true;
        }

        float[] cc = inv(e.getRawX(), e.getRawY());
        float x = cc[0], y = cc[1];

        if (removeMode) {
            if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                int hit = markerHit(x, y);
                if (hit >= 0) {
                    String k = markers.get(hit).key;
                    markers.remove(hit);
                    editMarker = -1;
                    Toast.makeText(getContext(), k + " marker removed", Toast.LENGTH_SHORT).show();
                }
                removeMode = false;
                invalidate();
            }
            return true;
        }

        if (editSelectMode) {
            if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                int hit = markerHit(x, y);
                if (hit >= 0) editMarker = hit;
                editSelectMode = false;
                invalidate();
            }
            return true;
        }

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                for (int i = 0; i < BAR_W.length; i++) {
                    float[] r = barRect(i);
                    if (x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3]) {
                        barDown = true;
                        barBtn = i;
                        barMoved = false;
                        barStartX = x; barStartY = y;
                        barDragOffX = barX - x;
                        barDragOffY = barY - y;
                        invalidate();
                        return true;
                    }
                }
                if (editMarker >= 0) {
                    for (int i = 0; i < 3; i++) {
                        float[] r = subRect(i);
                        if (x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3]) {
                            subDown = true;
                            subBtn = i;
                            invalidate();
                            return true;
                        }
                    }
                }
                int hit = markerHit(x, y);
                if (hit >= 0 && (editMarker < 0 || hit == editMarker)) {
                    dragMarker = hit;
                    dragOffX = markers.get(hit).x - x;
                    dragOffY = markers.get(hit).y - y;
                    invalidate();
                    return true;
                }
                Joy joyHit = null;
                float joyHitD = Float.MAX_VALUE;
                if (joyL.placed) {
                    float d = dist(x, y, joyL.cx, joyL.cy);
                    if (d <= Math.max(joyL.r * 0.55f, dp(36)) && d < joyHitD) { joyHitD = d; joyHit = joyL; }
                } else {
                    float[] p = joyPos(joyL);
                    float d = dist(x, y, p[0], p[1]);
                    if (d <= dp(40) && d < joyHitD) { joyHitD = d; joyHit = joyL; }
                }
                if (joyHit != null) {
                    dragJoy = joyHit;
                    float[] p = joyPos(joyHit);
                    dragOffX = p[0] - x;
                    dragOffY = p[1] - y;
                    return true;
                }
                ensureLookBox();
                int lc = lookCornerHit(x, y);
                if (lc >= 0) {
                    dragLook = 2 + lc;
                    lookDefault = false;
                    invalidate();
                    return true;
                }
                if (x >= lookX1 && x <= lookX2 && y >= lookY1 && y <= lookY2) {
                    dragLook = 1;
                    lookDefault = false;
                    lookDragOffX = x - lookX1;
                    lookDragOffY = y - lookY1;
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_MOVE: {
                if (subDown) return true;
                if (barDown) {
                    if (!barMoved && dist(x, y, barStartX, barStartY) > dp(12)) barMoved = true;
                    if (barMoved) {
                        barX = clamp(x + barDragOffX, 0, canonW - barTotalW());
                        barY = clamp(y + barDragOffY, 0, canonH - dp(BAR_H));
                        invalidate();
                    }
                    return true;
                }
                if (dragMarker >= 0) {
                    Marker m = markers.get(dragMarker);
                    m.x = clamp(x + dragOffX, m.size, canonW - m.size);
                    m.y = clamp(y + dragOffY, m.size, canonH - m.size);
                    invalidate();
                    return true;
                }
                if (dragLook != 0) {
                    ensureLookBox();
                    if (dragLook == 1) {
                        float w = lookX2 - lookX1, h = lookY2 - lookY1;
                        float nx = clamp(x - lookDragOffX, 0, Math.max(0, canonW - w));
                        float ny = clamp(y - lookDragOffY, 0, Math.max(0, canonH - h));
                        lookX1 = nx; lookX2 = nx + w;
                        lookY1 = ny; lookY2 = ny + h;
                    } else {
                        int k = dragLook - 2;
                        if (k == 0 || k == 3) lookX1 = clamp(x, 0, lookX2 - LOOK_MIN);
                        else lookX2 = clamp(x, lookX1 + LOOK_MIN, canonW - 1);
                        if (k == 0 || k == 1) lookY1 = clamp(y, 0, lookY2 - LOOK_MIN);
                        else lookY2 = clamp(y, lookY1 + LOOK_MIN, canonH - 1);
                    }
                    invalidate();
                    return true;
                }
                if (dragJoy != null) {
                    if (!dragJoy.placed) {
                        dragJoy.placed = true;
                        dragJoy.r = (int) dp(66);
                    }
                    float half = dragJoy.r * 0.5f;
                    dragJoy.cx = (int) clamp(x + dragOffX, half, canonW - half);
                    dragJoy.cy = (int) clamp(y + dragOffY, half, canonH - half);
                    invalidate();
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (subDown) {
                    int sb = subBtn;
                    subDown = false;
                    subBtn = -1;
                    if (e.getActionMasked() == MotionEvent.ACTION_UP && editMarker >= 0 && editMarker < markers.size()) {
                        Marker m = markers.get(editMarker);
                        if (sb == 0) m.size = Math.max(20f, m.size - 8f);
                        else if (sb == 1) m.size = Math.min(240f, m.size + 8f);
                        else if (sb == 2) saveCurrent(false, "Button saved", true);
                    }
                    invalidate();
                    return true;
                }
                if (barDown) {
                    boolean moved = barMoved;
                    int btn = barBtn;
                    barDown = false;
                    barBtn = -1;
                    barMoved = false;
                    if (moved) {
                        prefs.edit().putFloat("bar_x", barX).putFloat("bar_y", barY).apply();
                    } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                        if (btn == 0) saveLayoutAndExit();
                        else if (btn == 1) {
                            if (getContext() instanceof OverlayService)
                                ((OverlayService) getContext()).setCollapsed(true);
                        } else if (btn == 2) {
                            addMode = true; removeMode = false; editSelectMode = false; editMarker = -1;
                        } else if (btn == 3) {
                            removeMode = true; addMode = false; editSelectMode = false; editMarker = -1;
                        } else if (btn == 4) {
                            editSelectMode = true; addMode = false; removeMode = false; editMarker = -1;
                        }
                    }
                    invalidate();
                    return true;
                }
                if (dragMarker >= 0) {
                    dragMarker = -1;
                    invalidate();
                    return true;
                }
                if (dragLook != 0) {
                    dragLook = 0;
                    invalidate();
                    return true;
                }
                if (dragJoy != null) {
                    dragJoy = null;
                    invalidate();
                    return true;
                }
                return false;
            }
        }
        return super.onTouchEvent(e);
    }

    private int markerHit(float x, float y) {
        int best = -1;
        float bestD = Float.MAX_VALUE;
        for (int i = 0; i < markers.size(); i++) {
            Marker m = markers.get(i);
            float d = dist(x, y, m.x, m.y);
            if (d <= m.size + dp(8) && d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    private static float dist(float x1, float y1, float x2, float y2) {
        float dx = x1 - x2, dy = y1 - y2;
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ---- saving ---------------------------------------------------------

    private static String setConfigLine(String text, String key, String value) {
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        boolean set = false;
        for (String line : lines) {
            if (line.startsWith(key + "=")) {
                sb.append(key).append('=').append(value).append('\n');
                set = true;
            } else {
                sb.append(line).append('\n');
            }
        }
        if (!set) sb.append(key).append('=').append(value).append('\n');
        return sb.toString();
    }

    private String buildSavedConfig() {
        String text = configText;
        StringBuilder ms = new StringBuilder();
        for (Marker m : markers) {
            if (ms.length() > 0) ms.append(';');
            ms.append(m.key).append(':').append(Math.round(m.x)).append(':')
                    .append(Math.round(m.y)).append(':').append(Math.round(m.size));
        }
        text = setConfigLine(text, "disabled", ""); // legacy field; hide/disable UI removed
        text = setConfigLine(text, "markers", ms.toString());
        // coordinate bind_ lines are now represented by markers=; clear them so a
        // removed marker never falls back to a stale position
        for (String key : KEYS) {
            String b = raw.get("bind_" + key);
            if (b != null && (b.startsWith("tap:") || b.startsWith("long:"))) {
                text = setConfigLine(text, "bind_" + key, "none");
            }
        }
        if (joyL.placed)
            text = setConfigLine(text, "stick_l", joyL.cx + "," + joyL.cy + "," + joyL.r);
        ensureLookBox();
        lookDefault = false;
        text = setConfigLine(text, "look_box", Math.round(lookX1) + "," + Math.round(lookY1)
                + "," + Math.round(lookX2) + "," + Math.round(lookY2));
        prefs.edit().putFloat("bar_x", barX).putFloat("bar_y", barY).apply();
        return text;
    }

    private void saveLayoutAndExit() {
        saveCurrent(true, "Layout saved", false);
    }

    private void saveCurrent(final boolean exitEdit, final String okMsg, final boolean closeMarkerPanel) {
        final String newText = buildSavedConfig();
        configText = newText;
        raw.clear();
        for (String line : newText.split("\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            int i = s.indexOf('=');
            if (i > 0) raw.put(s.substring(0, i).trim(), s.substring(i + 1).trim());
        }
        final String b64 = Base64.encodeToString(newText.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        final String cmd = "echo " + b64 + " | base64 -d > " + REAL_CFG
                + " && p=$(pidof padtouch); [ -n \"$p\" ] && kill -HUP $p; true";
        addMode = false;
        removeMode = false;
        editSelectMode = false;
        new Thread(() -> {
            boolean ok = false;
            try {
                Process p = new ProcessBuilder("su", "-c", cmd)
                        .redirectErrorStream(true).start();
                ok = p.waitFor() == 0;
            } catch (Exception ignored) {
            }
            final boolean success = ok;
            post(() -> {
                Toast.makeText(getContext(),
                        success ? okMsg : "Root denied - not saved",
                        Toast.LENGTH_SHORT).show();
                if (success) {
                    if (closeMarkerPanel) editMarker = -1;
                    if (exitEdit && getContext() instanceof OverlayService)
                        ((OverlayService) getContext()).exitEditMode();
                }
                invalidate();
            });
        }).start();
    }
}

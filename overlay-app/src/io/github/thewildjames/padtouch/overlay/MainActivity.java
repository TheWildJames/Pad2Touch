package io.github.thewildjames.padtouch.overlay;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Scanner;

public class MainActivity extends Activity {
    // palette
    private static final int C_BG = 0xFF0E1116;
    private static final int C_CARD = 0xFF181D25;
    private static final int C_CARD2 = 0xFF232A34;
    private static final int C_STROKE = 0xFF2B3440;
    private static final int C_TEXT = 0xFFFFFFFF;
    private static final int C_MUTED = 0xFF96A0AE;
    private static final int C_ACCENT = 0xFF2FB98A;
    private static final int C_DANGER = 0xFFD9534F;

    private static final String CFG = "/data/adb/padtouch/config.conf";
    private static final String STATUS_FILE = "/data/local/tmp/padtouch/status";

    private static final String[] KEYS = {"a", "b", "x", "y", "l1", "r1", "l2", "r2", "select", "start", "l3", "r3",
            "up", "down", "left", "right", "t1", "t2", "t3", "t4", "t5"};
    private static final String[] LABELS = {"A", "B", "X", "Y", "L1", "R1", "L2", "R2", "Select", "Start", "L3", "R3",
            "D-Up", "D-Down", "D-Left", "D-Right", "Touch 1", "Touch 2", "Touch 3", "Touch 4", "Touch 5"};

    private final List<CheckBox> btnBoxes = new ArrayList<>();
    private final Map<CheckBox, String> boxKey = new LinkedHashMap<>();
    private final Object cfgLock = new Object();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView statusLine, daemonLine;
    private Switch enableSwitch;
    private boolean loadingEnabled = false;
    private boolean loadingTune = false;
    private Spinner upSpin, downSpin;
    private final CheckBox[] cycTargetBoxes = new CheckBox[5];
    private LinearLayout sizeList;
    private Button testBtn;
    private static final String[] BTN_NAMES = {"A", "B", "X", "Y", "L1", "R1", "L2", "R2", "Select", "Start", "L3", "R3",
            "D-Up", "D-Down", "D-Left", "D-Right"};
    private SeekBar sizeL, sizeR, deadBar, sensXBar, sensYBar, curveBar;
    private TextView sizeLVal, sizeRVal, deadVal, sensXVal, sensYVal, curveVal;
    private CheckBox invX, invY;

    // ------------------------------------------------------------------ UI

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(C_BG);
        sv.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(18);
        root.setPadding(p, p, p, dp(40));

        // header
        TextView title = new TextView(this);
        title.setText("PadTouch");
        title.setTextColor(C_TEXT);
        title.setTextSize(28);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);
        TextView sub = new TextView(this);
        sub.setText("Controller → touch mapper");
        sub.setTextColor(C_MUTED);
        sub.setTextSize(13);
        sub.setPadding(0, dp(2), 0, dp(14));
        root.addView(sub);

        // status card
        LinearLayout statusCard = card(root);
        statusLine = new TextView(this);
        statusLine.setTextColor(C_TEXT);
        statusLine.setTextSize(14);
        statusLine.setText("Overlay service: …");
        statusCard.addView(statusLine);
        daemonLine = new TextView(this);
        daemonLine.setTextColor(C_MUTED);
        daemonLine.setTextSize(13);
        daemonLine.setPadding(0, dp(4), 0, 0);
        daemonLine.setText("Daemon: …");
        statusCard.addView(daemonLine);

        // controls card
        LinearLayout controls = card(root);
        Button toggleBtn = makeButton("Show / Hide Overlay", C_ACCENT, C_TEXT);
        toggleBtn.setOnClickListener(v -> {
            if (OverlayService.running) start(OverlayService.ACTION_HIDE);
            else ensureOverlayThen(OverlayService.ACTION_SHOW);
        });
        controls.addView(toggleBtn, btnLp());

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, 0);
        Button editBtn = makeButton("Edit Layout", C_CARD2, C_TEXT);
        editBtn.setOnClickListener(v -> ensureOverlayThen(OverlayService.ACTION_EDIT));
        testBtn = makeButton("Button Tester", C_CARD2, C_TEXT);
        testBtn.setOnClickListener(v -> {
            if (OverlayService.testing) start(OverlayService.ACTION_HIDE);
            else ensureOverlayThen(OverlayService.ACTION_TEST);
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        half.rightMargin = dp(4);
        row.addView(editBtn, half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        half2.leftMargin = dp(4);
        row.addView(testBtn, half2);
        controls.addView(row);

        View divider = new View(this);
        divider.setBackgroundColor(C_STROKE);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dlp.topMargin = dp(12);
        dlp.bottomMargin = dp(10);
        controls.addView(divider, dlp);

        enableSwitch = new Switch(this);
        enableSwitch.setText("Controller input enabled");
        enableSwitch.setTextColor(C_TEXT);
        enableSwitch.setTextSize(15);
        enableSwitch.setPadding(0, dp(2), 0, dp(2));
        enableSwitch.setOnCheckedChangeListener((btn, checked) -> {
            if (!loadingEnabled) pushKeyValue("enabled", checked ? "1" : "0");
        });
        controls.addView(enableSwitch);

        // cycle card
        LinearLayout cycleCard = card(root);
        addCardTitle(cycleCard, "Cycle buttons");
        addHint(cycleCard, "Step through placed touch targets 1–5. Pick one button to step forward and one to step back, then tick which targets are in the list.");
        upSpin = addSpinner(cycleCard, "Step forward (ascend) button");
        downSpin = addSpinner(cycleCard, "Step back (descend) button");
        TextView cycTargetLabel = new TextView(this);
        cycTargetLabel.setText("Targets to step through");
        cycTargetLabel.setTextColor(C_MUTED);
        cycTargetLabel.setTextSize(13);
        cycTargetLabel.setPadding(0, dp(10), 0, dp(2));
        cycleCard.addView(cycTargetLabel);
        LinearLayout cycRows = new LinearLayout(this);
        cycRows.setOrientation(LinearLayout.VERTICAL);
        LinearLayout cycRow1 = new LinearLayout(this);
        cycRow1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout cycRow2 = new LinearLayout(this);
        cycRow2.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 5; i++) {
            CheckBox cb = makeCheck("Touch " + (i + 1));
            cb.setTextSize(13);
            cb.setPadding(0, 0, 0, 0);
            cb.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            cycTargetBoxes[i] = cb;
            (i < 3 ? cycRow1 : cycRow2).addView(cb);
        }
        cycRows.addView(cycRow1);
        cycRows.addView(cycRow2);
        cycleCard.addView(cycRows);
        Button applyCycle = makeButton("Apply Cycle", C_CARD2, C_TEXT);
        applyCycle.setOnClickListener(v -> applyCycles());
        LinearLayout.LayoutParams aclp = btnLp();
        aclp.topMargin = dp(10);
        cycleCard.addView(applyCycle, aclp);
        loadCycles();

        // tuning card
        LinearLayout tuneCard = card(root);
        addCardTitle(tuneCard, "Joysticks & stick tuning");
        sizeLVal = addSeek(tuneCard, "Left joystick size", 40, 360, true, "stick_l");
        sizeRVal = addSeek(tuneCard, "Right joystick size", 40, 360, true, "stick_r");
        deadVal = addSeek(tuneCard, "Stick deadzone", 2, 50, false, "deadzone");
        sensXVal = addTuneSeek(tuneCard, "Look sensitivity X", 25, 300, "look_sens_x", false);
        sensYVal = addTuneSeek(tuneCard, "Look sensitivity Y", 25, 300, "look_sens_y", false);
        curveVal = addTuneSeek(tuneCard, "Look response curve (1.00 = linear)", 100, 200, "look_curve", true);
        LinearLayout invRow = new LinearLayout(this);
        invRow.setOrientation(LinearLayout.HORIZONTAL);
        invRow.setPadding(0, dp(8), 0, 0);
        invX = makeCheck("Invert right stick X");
        invX.setOnCheckedChangeListener((btn, checked) -> pushBoolTune());
        invY = makeCheck("Invert right stick Y");
        invY.setOnCheckedChangeListener((btn, checked) -> pushBoolTune());
        invRow.addView(invX, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        invRow.addView(invY, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        tuneCard.addView(invRow);

        sv.addView(root);
        setContentView(sv);

        ui.post(ticker);
        loadEnabled();
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refresh();
            ui.postDelayed(this, 1000);
        }
    };

    // ------------------------------------------------------------------ styling helpers

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable round(int fill, float radiusDp, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp((int) radiusDp));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(C_CARD, 16, C_STROKE));
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        parent.addView(c, lp);
        return c;
    }

    private void addCardTitle(LinearLayout card, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(C_TEXT);
        tv.setTextSize(17);
        tv.setTypeface(null, Typeface.BOLD);
        card.addView(tv);
    }

    private void addHint(LinearLayout card, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(C_MUTED);
        tv.setTextSize(12);
        tv.setPadding(0, dp(4), 0, dp(4));
        card.addView(tv);
    }

    private Button makeButton(String text, int bg, int fg) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(15);
        b.setBackground(round(bg, 12, C_STROKE));
        b.setPadding(dp(14), dp(12), dp(14), dp(12));
        return b;
    }

    private LinearLayout.LayoutParams btnLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        return lp;
    }

    private CheckBox makeCheck(String text) {
        CheckBox cb = new CheckBox(this);
        cb.setText(text);
        cb.setTextColor(C_TEXT);
        cb.setTextSize(14);
        cb.setPadding(0, dp(4), 0, dp(4));
        return cb;
    }

    private TextView addSeek(LinearLayout card, String label, int min, int max, boolean stockSize, String cfgKey) {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setPadding(0, dp(10), 0, 0);
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(C_MUTED);
        tv.setTextSize(13);
        head.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView val = new TextView(this);
        val.setTextColor(C_TEXT);
        val.setTextSize(13);
        val.setGravity(Gravity.END);
        head.addView(val);
        card.addView(head);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setPadding(0, dp(4), 0, dp(4));
        card.addView(sb);
        if (stockSize) {
            if (cfgKey.equals("stick_l")) { sizeL = sb; sizeLVal = val; }
            else { sizeR = sb; sizeRVal = val; }
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar bar, int prog, boolean fromUser) {
                    val.setText(String.valueOf(prog + min));
                    if (fromUser) pushStickSize(cfgKey, prog + min);
                }
                public void onStartTrackingTouch(SeekBar bar) {}
                public void onStopTrackingTouch(SeekBar bar) {}
            });
        } else {
            deadBar = sb;
            deadVal = val;
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar bar, int prog, boolean fromUser) {
                    int v = prog + min;
                    val.setText(v + "%");
                    if (fromUser) pushKeyValue("deadzone", String.valueOf(v));
                }
                public void onStartTrackingTouch(SeekBar bar) {}
                public void onStopTrackingTouch(SeekBar bar) {}
            });
        }
        return val;
    }

    private TextView addTuneSeek(LinearLayout card, String label, int min, int max, String cfgKey, boolean curveFmt) {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setPadding(0, dp(10), 0, 0);
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(C_MUTED);
        tv.setTextSize(13);
        head.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView val = new TextView(this);
        val.setTextColor(C_TEXT);
        val.setTextSize(13);
        val.setGravity(Gravity.END);
        head.addView(val);
        card.addView(head);
        SeekBar sb = new SeekBar(this);
        sb.setMax(max - min);
        sb.setPadding(0, dp(4), 0, dp(4));
        card.addView(sb);
        if (cfgKey.equals("look_sens_x")) { sensXBar = sb; sensXVal = val; }
        else if (cfgKey.equals("look_sens_y")) { sensYBar = sb; sensYVal = val; }
        else { curveBar = sb; curveVal = val; }
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar, int prog, boolean fromUser) {
                int v = prog + min;
                if (curveFmt) val.setText(String.format(java.util.Locale.US, "%.2f", v / 100f));
                else val.setText(v + "%");
                if (fromUser) pushKeyValue(cfgKey, String.valueOf(v));
            }
            public void onStartTrackingTouch(SeekBar bar) {}
            public void onStopTrackingTouch(SeekBar bar) {}
        });
        return val;
    }

    // ------------------------------------------------------------------ status

    private static String su(String cmd) {
        try {
            Process p = new ProcessBuilder("su", "-c", cmd).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line).append('\n');
            }
            p.waitFor();
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private boolean runSu(String cmd) {
        try {
            Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private void refresh() {
        if (statusLine == null) return;
        if (testBtn != null)
            testBtn.setText(OverlayService.testing ? "Stop Button Tester" : "Button Tester");
        boolean overlay = OverlayService.running;
        statusLine.setText("Overlay service: " + (overlay ? "Running" : "Stopped")
                + "   ·   permission: " + (Settings.canDrawOverlays(this) ? "OK" : "missing"));
        statusLine.setTextColor(overlay ? C_ACCENT : C_TEXT);
        String st = "";
        try {
            File f = new File(STATUS_FILE);
            if (f.canRead()) {
                try (Scanner sc = new Scanner(f).useDelimiter("\\Z")) {
                    if (sc.hasNext()) st = sc.next();
                }
            }
        } catch (Exception ignored) {
        }
        String running = "?", enabled = "?";
        for (String line : st.split("\n")) {
            if (line.startsWith("running=")) running = line.substring(8).trim();
            if (line.startsWith("enabled=")) enabled = line.substring(8).trim();
        }
        daemonLine.setText("Daemon: " + ("1".equals(running) ? "running" : "not running")
                + "   ·   input: " + ("1".equals(enabled) ? "enabled" : "disabled"));
        daemonLine.setTextColor("1".equals(enabled) ? C_MUTED : C_DANGER);
    }

    private void loadEnabled() {
        new Thread(() -> {
            String txt = su("cat " + CFG + " 2>/dev/null");
            int en = 1;
            for (String line : txt.split("\n")) {
                if (line.startsWith("enabled=")) {
                    try { en = Integer.parseInt(line.substring(8).trim()); } catch (Exception ignored) {}
                }
            }
            final boolean on = en != 0;
            runOnUiThread(() -> {
                loadingEnabled = true;
                enableSwitch.setChecked(on);
                loadingEnabled = false;
            });
        }).start();
    }

    // ------------------------------------------------------------------ config writes

    private void writeConfigLineLocked(String txt, String key, String value) {
        StringBuilder out = new StringBuilder();
        boolean set = false;
        for (String line : txt.split("\n", -1)) {
            if (line.startsWith(key + "=")) {
                out.append(key).append('=').append(value).append('\n');
                set = true;
            } else {
                out.append(line).append('\n');
            }
        }
        if (!set) out.append(key).append('=').append(value).append('\n');
        String b64 = Base64.encodeToString(out.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        String sync = "enabled".equals(key)
                ? " sh /data/adb/modules/padtouch/action.sh sync >/dev/null 2>&1;"
                : "";
        su("echo " + b64 + " | base64 -d > " + CFG + " &&" + sync
                + " p=$(pidof padtouch); [ -n \"$p\" ] && kill -HUP $p; true");
    }

    private void pushKeyValue(final String key, final String value) {
        new Thread(() -> {
            synchronized (cfgLock) {
                String txt = su("cat " + CFG + " 2>/dev/null");
                writeConfigLineLocked(txt, key, value);
            }
        }).start();
    }

    private void pushStickSize(final String key, final int radius) {
        new Thread(() -> {
            synchronized (cfgLock) {
                String txt = su("cat " + CFG + " 2>/dev/null");
                String[] xy = null;
                for (String line : txt.split("\n")) {
                    if (line.startsWith(key + "=")) {
                        String[] pr = line.substring(key.length() + 1).split(",");
                        if (pr.length == 3) xy = new String[]{pr[0].trim(), pr[1].trim()};
                    }
                }
                if (xy == null) return;
                writeConfigLineLocked(txt, key, xy[0] + "," + xy[1] + "," + radius);
            }
        }).start();
    }

    // ------------------------------------------------------------------ loaders

    private void loadDisabled() {
        new Thread(() -> {
            final String txt = su("cat " + CFG + " 2>/dev/null");
            final List<String> dis = new ArrayList<>();
            for (String line : txt.split("\n")) {
                if (line.startsWith("disabled=")) {
                    for (String k : line.substring(9).split(",")) {
                        if (!k.trim().isEmpty()) dis.add(k.trim());
                    }
                }
            }
            runOnUiThread(() -> {
                for (CheckBox cb : btnBoxes) {
                    cb.setOnCheckedChangeListener(null);
                    cb.setChecked(!dis.contains(boxKey.get(cb)));
                    cb.setOnCheckedChangeListener((btn, checked) -> pushDisabled());
                }
            });
        }).start();
    }

    private void pushDisabled() {
        final StringBuilder csv = new StringBuilder();
        for (CheckBox cb : btnBoxes) {
            if (!cb.isChecked()) {
                if (csv.length() > 0) csv.append(',');
                csv.append(boxKey.get(cb));
            }
        }
        final String value = csv.toString();
        new Thread(() -> {
            synchronized (cfgLock) {
                String txt = su("cat " + CFG + " 2>/dev/null");
                writeConfigLineLocked(txt, "disabled", value);
            }
        }).start();
    }

    private Spinner addSpinner(LinearLayout card, String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(C_MUTED);
        tv.setTextSize(13);
        tv.setPadding(0, dp(10), 0, dp(4));
        card.addView(tv);
        Spinner sp = new Spinner(this);
        List<String> items = new ArrayList<>();
        items.add("None");
        for (String n : BTN_NAMES) items.add(n);
        ArrayAdapter<String> ad = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        sp.setBackground(round(0xFF11161D, 8, C_STROKE));
        sp.setPadding(dp(10), dp(8), dp(10), dp(8));
        card.addView(sp);
        return sp;
    }

    private static int keyPos(String key) {
        if (key == null) return 0;
        for (int i = 0; i < 16; i++) if (KEYS[i].equals(key)) return i + 2; // +1 because KEYS includes? actually index in KEYS
        return 0;
    }

    private static int keyIndex16(String key) {
        if (key == null) return -1;
        for (int i = 0; i < 16; i++) if (KEYS[i].equals(key)) return i;
        return -1;
    }

    private static int listMask(String list) {
        int m = 0;
        for (String t : list.split(",")) {
            try {
                int n = Integer.parseInt(t.trim());
                if (n >= 1 && n <= 5) m |= 1 << (n - 1);
            } catch (Exception ignored) {}
        }
        return m;
    }

    private void loadCycles() {
        new Thread(() -> {
            String txt = su("cat " + CFG + " 2>/dev/null");
            String upKey = null, downKey = null;
            int mask = 0;
            for (String line : txt.split("\n")) {
                String t = line.trim();
                int eq = t.indexOf('=');
                if (eq <= 0) continue;
                String k = t.substring(0, eq).trim(), v = t.substring(eq + 1).trim();
                if (!k.startsWith("bind_")) continue;
                String key = k.substring(5);
                if (v.startsWith("cycleup:")) {
                    upKey = key;
                    if (mask == 0) mask = listMask(v.substring(8));
                } else if (v.startsWith("cycledown:")) {
                    downKey = key;
                    if (mask == 0) mask = listMask(v.substring(10));
                }
            }
            final String fUp = upKey, fDown = downKey;
            final int fmask = mask;
            runOnUiThread(() -> {
                int ui = keyIndex16(fUp), di = keyIndex16(fDown);
                upSpin.setSelection(ui >= 0 ? ui + 1 : 0);
                downSpin.setSelection(di >= 0 ? di + 1 : 0);
                for (int i = 0; i < 5; i++) cycTargetBoxes[i].setChecked((fmask & (1 << i)) != 0);
            });
        }).start();
    }

    private void applyCycles() {
        final int upSel = upSpin.getSelectedItemPosition();
        final int downSel = downSpin.getSelectedItemPosition();
        final StringBuilder targets = new StringBuilder();
        for (int i = 0; i < 5; i++) {
            if (cycTargetBoxes[i].isChecked()) {
                if (targets.length() > 0) targets.append(',');
                targets.append(i + 1);
            }
        }
        final String list = targets.toString();
        if (upSel > 0 && upSel == downSel) {
            Toast.makeText(this, "Pick a different button for step back", Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            synchronized (cfgLock) {
                String txt = su("cat " + CFG + " 2>/dev/null");
                final java.util.Set<String> cycleKeys = new java.util.HashSet<>();
                if (!list.isEmpty()) {
                    if (upSel > 0) cycleKeys.add(KEYS[upSel - 1]);
                    if (downSel > 0) cycleKeys.add(KEYS[downSel - 1]);
                }
                StringBuilder out = new StringBuilder();
                for (String line : txt.split("\n")) {
                    String t = line.trim();
                    int eq = t.indexOf('=');
                    if (eq > 0) {
                        String k = t.substring(0, eq).trim();
                        String v = t.substring(eq + 1).trim();
                        if (k.equals("markers") && !cycleKeys.isEmpty()) {
                            // cycle trigger buttons no longer host tap markers
                            StringBuilder nm = new StringBuilder();
                            for (String seg : v.split(";")) {
                                seg = seg.trim();
                                if (seg.isEmpty()) continue;
                                int ci = seg.indexOf(':');
                                String mk = ci > 0 ? seg.substring(0, ci) : seg;
                                if (cycleKeys.contains(mk)) continue;
                                if (nm.length() > 0) nm.append(';');
                                nm.append(seg);
                            }
                            out.append("markers=").append(nm).append('\n');
                            continue;
                        }
                        if (k.startsWith("bind_") && (v.startsWith("cycle:") || v.startsWith("cycleup:")
                                || v.startsWith("cycledown:") || cycleKeys.contains(k.substring(5)))) {
                            out.append(k).append("=none\n");
                            continue;
                        }
                    }
                    out.append(line).append('\n');
                }
                if (!list.isEmpty() && upSel > 0)
                    out.append("bind_").append(KEYS[upSel - 1]).append("=cycleup:").append(list).append('\n');
                if (!list.isEmpty() && downSel > 0)
                    out.append("bind_").append(KEYS[downSel - 1]).append("=cycledown:").append(list).append('\n');
                String b64 = Base64.encodeToString(out.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                su("echo " + b64 + " | base64 -d > " + CFG + " && p=$(pidof padtouch); [ -n \"$p\" ] && kill -HUP $p; true");
                runOnUiThread(() -> {
                    Toast.makeText(this, list.isEmpty() || (upSel == 0 && downSel == 0)
                            ? "Cycle cleared" : "Cycle applied", Toast.LENGTH_SHORT).show();
                    loadCycles();
                });
            }
        }).start();
    }

    private static class MInfo {
        String key; int x, y, size;
    }

    private List<MInfo> readMarkerInfos(String txt) {
        List<MInfo> list = new ArrayList<>();
        Map<String, String> kv = new LinkedHashMap<>();
        String markers = null;
        for (String line : txt.split("\n")) {
            String t = line.trim();
            int eq = t.indexOf('=');
            if (eq <= 0) continue;
            String k = t.substring(0, eq).trim(), v = t.substring(eq + 1).trim();
            kv.put(k, v);
            if (k.equals("markers")) markers = v;
        }
        if (markers != null) {
            if (markers.isEmpty()) return list;
            for (String seg : markers.split(";")) {
                seg = seg.trim();
                if (seg.isEmpty()) continue;
                String[] p = seg.split(":");
                if (p.length < 4) continue;
                MInfo mi = new MInfo();
                mi.key = p[0].trim();
                try { mi.x = Integer.parseInt(p[1].trim()); } catch (Exception ignored) {}
                try { mi.y = Integer.parseInt(p[2].trim()); } catch (Exception ignored) {}
                try { mi.size = Integer.parseInt(p[3].trim()); } catch (Exception e) { mi.size = 63; }
                list.add(mi);
            }
            return list;
        }
        for (String key : KEYS) {
            String b = kv.get("bind_" + key);
            if (b == null) continue;
            if (b.startsWith("cycle:") || b.startsWith("cycleup:") || b.startsWith("cycledown:")) continue;
            String coords = null;
            if (b.startsWith("tap:")) coords = b.substring(4);
            else if (b.startsWith("long:")) coords = b.substring(5);
            if (coords == null) continue;
            String[] p = coords.split(",");
            if (p.length >= 2) {
                MInfo mi = new MInfo();
                mi.key = key;
                try { mi.x = Integer.parseInt(p[0].trim()); } catch (Exception ignored) {}
                try { mi.y = Integer.parseInt(p[1].trim()); } catch (Exception ignored) {}
                mi.size = 63;
                list.add(mi);
            }
        }
        return list;
    }

    private static String keyLabel(String key) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(key)) return LABELS[i];
        return key;
    }

    private void loadMarkerSizes() {
        new Thread(() -> {
            String txt = su("cat " + CFG + " 2>/dev/null");
            final List<MInfo> list = readMarkerInfos(txt);
            runOnUiThread(() -> {
                if (sizeList == null) return;
                sizeList.removeAllViews();
                if (list.isEmpty()) {
                    TextView empty = new TextView(this);
                    empty.setText("No placed markers yet. Use Edit Layout → ADD to place buttons.");
                    empty.setTextColor(C_MUTED);
                    empty.setTextSize(12);
                    sizeList.addView(empty);
                    return;
                }
                Map<String, Integer> seen = new HashMap<>();
                for (int idx = 0; idx < list.size(); idx++) {
                    final int fi = idx;
                    final MInfo mi = list.get(idx);
                    int n = seen.containsKey(mi.key) ? seen.get(mi.key) + 1 : 1;
                    seen.put(mi.key, n);
                    String lab = keyLabel(mi.key) + (n > 1 ? " #" + n : "");
                    LinearLayout head = new LinearLayout(this);
                    head.setOrientation(LinearLayout.HORIZONTAL);
                    head.setPadding(0, dp(8), 0, 0);
                    TextView tv = new TextView(this);
                    tv.setText(lab);
                    tv.setTextColor(C_TEXT);
                    tv.setTextSize(14);
                    head.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                    final TextView val = new TextView(this);
                    val.setText(mi.size + " px");
                    val.setTextColor(C_MUTED);
                    val.setTextSize(13);
                    val.setGravity(Gravity.END);
                    head.addView(val);
                    sizeList.addView(head);
                    SeekBar sb = new SeekBar(this);
                    sb.setMax(220);
                    int prog = Math.max(20, Math.min(220, mi.size));
                    sb.setProgress(prog);
                    sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                        public void onProgressChanged(SeekBar bar, int p, boolean fromUser) {
                            val.setText(Math.max(20, p) + " px");
                        }
                        public void onStartTrackingTouch(SeekBar bar) {}
                        public void onStopTrackingTouch(SeekBar bar) {
                            int nv = Math.max(20, bar.getProgress());
                            updateMarkerSize(fi, nv);
                        }
                    });
                    sizeList.addView(sb);
                }
            });
        }).start();
    }

    private void updateMarkerSize(final int idx, final int newSize) {
        new Thread(() -> {
            synchronized (cfgLock) {
                String txt = su("cat " + CFG + " 2>/dev/null");
                List<MInfo> list = readMarkerInfos(txt);
                if (idx < 0 || idx >= list.size()) return;
                list.get(idx).size = newSize;
                StringBuilder ms = new StringBuilder();
                for (MInfo mi : list) {
                    if (ms.length() > 0) ms.append(';');
                    ms.append(mi.key).append(':').append(mi.x).append(':').append(mi.y).append(':').append(mi.size);
                }
                writeConfigLineLocked(txt, "markers", ms.toString());
            }
        }).start();
    }

    private void loadTuning() {
        new Thread(() -> {
            String txt = su("cat " + CFG + " 2>/dev/null");
            int rl = 173, rr = 173, dz = 15, inv = 0, sx = 100, sy = 100, lc = 140;
            for (String line : txt.split("\n")) {
                String[] kv = line.split("=", 2);
                if (kv.length != 2) continue;
                String k = kv[0].trim(), v = kv[1].trim();
                if (k.equals("stick_l")) {
                    String[] pr = v.split(",");
                    if (pr.length == 3) try { rl = Integer.parseInt(pr[2].trim()); } catch (Exception ignored) {}
                } else if (k.equals("stick_r")) {
                    String[] pr = v.split(",");
                    if (pr.length == 3) try { rr = Integer.parseInt(pr[2].trim()); } catch (Exception ignored) {}
                } else if (k.equals("deadzone")) {
                    try { dz = Integer.parseInt(v); } catch (Exception ignored) {}
                } else if (k.equals("stick_r_inv")) {
                    try { inv = Integer.parseInt(v); } catch (Exception ignored) {}
                } else if (k.equals("look_sens_x")) {
                    try { sx = Integer.parseInt(v); } catch (Exception ignored) {}
                } else if (k.equals("look_sens_y")) {
                    try { sy = Integer.parseInt(v); } catch (Exception ignored) {}
                } else if (k.equals("look_curve")) {
                    try { lc = Integer.parseInt(v); } catch (Exception ignored) {}
                }
            }
            final int frl = rl, frr = rr, fdz = dz, finv = inv;
            final int fsx = sx, fsy = sy, flc = lc;
            runOnUiThread(() -> {
                loadingTune = true;
                sizeL.setProgress(Math.max(0, Math.min(320, frl - 40)));
                sizeR.setProgress(Math.max(0, Math.min(320, frr - 40)));
                int cdz = Math.max(2, Math.min(50, fdz));
                deadBar.setMax(48);
                deadBar.setProgress(cdz - 2);
                sizeLVal.setText(String.valueOf(frl));
                sizeRVal.setText(String.valueOf(frr));
                deadVal.setText(cdz + "%");
                int csx = Math.max(25, Math.min(300, fsx));
                int csy = Math.max(25, Math.min(300, fsy));
                int clc = Math.max(100, Math.min(200, flc));
                sensXBar.setProgress(csx - 25);
                sensXVal.setText(csx + "%");
                sensYBar.setProgress(csy - 25);
                sensYVal.setText(csy + "%");
                curveBar.setProgress(clc - 100);
                curveVal.setText(String.format(java.util.Locale.US, "%.2f", clc / 100f));
                invX.setChecked((finv & 1) != 0);
                invY.setChecked((finv & 2) != 0);
                loadingTune = false;
            });
        }).start();
    }

    private void pushBoolTune() {
        if (loadingTune) return;
        int v = (invX.isChecked() ? 1 : 0) | (invY.isChecked() ? 2 : 0);
        pushKeyValue("stick_r_inv", String.valueOf(v));
    }

    // ------------------------------------------------------------------ overlay start

    private void start(String action) {
        Intent i = new Intent(this, OverlayService.class).setAction(action);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i);
        else startService(i);
        ui.postDelayed(this::refresh, 400);
    }

    private void ensureOverlayThen(String action) {
        if (Settings.canDrawOverlays(this)) {
            start(action);
            return;
        }
        new Thread(() -> {
            boolean ok = runSu("appops set " + getPackageName() + " SYSTEM_ALERT_WINDOW allow");
            runOnUiThread(() -> {
                if (ok && Settings.canDrawOverlays(this)) {
                    start(action);
                } else {
                    Toast.makeText(this, "Grant 'Display over other apps' then try again",
                            Toast.LENGTH_LONG).show();
                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                }
            });
        }).start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
        loadTuning();
        loadEnabled();
    }
}

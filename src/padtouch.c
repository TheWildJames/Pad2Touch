/*
 * padtouch - gamepad to touch input daemon for rooted Android (KernelSU)
 *
 * Reads a gamepad from evdev and drives a uinput virtual touchscreen.
 * Pointer mode: left stick/dpad moves an internal finger; buttons tap,
 * hold (drag) or long-press at the pointer or at configured coordinates.
 *
 * Config: /data/adb/padtouch/config.conf (simple key=value, SIGHUP reloads)
 * Status: /data/adb/padtouch/status (key=value, updated ~4 Hz while active)
 *
 * Build: aarch64-linux-android29-clang -O2 -o padtouch padtouch.c -lm
 */
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <math.h>
#include <poll.h>
#include <sched.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <time.h>
#include <unistd.h>

#define CFG_DIR "/data/adb/padtouch"
#define CFG_PATH CFG_DIR "/config.conf"
#define STATUS_PATH CFG_DIR "/status"
/* world-readable mirror for the overlay app (/data/adb is root-only) */
#define MIRROR_DIR "/data/local/tmp/padtouch"
#define MIRROR_STATUS MIRROR_DIR "/status"
#define MIRROR_CFG MIRROR_DIR "/config.conf"
#define TOUCH_NAME "padtouch_touchscreen"
#define MAX_DEV 32

/* ---- config ------------------------------------------------------------ */
enum action_kind { ACT_NONE = 0, ACT_TAP_PTR, ACT_HOLD_PTR, ACT_LONG_PTR,
                   ACT_TAP_XY, ACT_LONG_XY, ACT_SWIPE, ACT_RECENTER, ACT_CYCLE,
                   ACT_CYCLE_UP, ACT_CYCLE_DOWN, ACT_MARKERS };

#define CYCLE_MAX 8
#define MAX_PER_BTN 4

struct action {
    enum action_kind kind;
    int x1, y1, x2, y2, ms;
    int nx;                 /* ACT_CYCLE: number of targets */
    int tsel[CYCLE_MAX];    /* cycle actions: target numbers 1..4 from config */
    int cx[CYCLE_MAX], cy[CYCLE_MAX]; /* cycle actions: resolved target coords */
    int gid;                /* shared group for cycleup/cycledown (same target list) */
    int nm;                 /* ACT_MARKERS: number of marker instances bound to this button */
    int mx[MAX_PER_BTN], my[MAX_PER_BTN];
};

enum { B_A = 0, B_B, B_X, B_Y, B_L1, B_R1, B_L2, B_R2, B_SELECT, B_START, B_L3, B_R3,
       B_UP, B_DOWN, B_LEFT, B_RIGHT, B_COUNT };
static const char *btn_names[B_COUNT] = { "a", "b", "x", "y", "l1", "r1", "l2", "r2",
                                          "select", "start", "l3", "r3",
                                          "up", "down", "left", "right" };
static const int btn_codes[B_COUNT] = { BTN_SOUTH, BTN_EAST, BTN_NORTH, BTN_WEST,
                                        BTN_TL, BTN_TR, BTN_TL2, BTN_TR2, BTN_SELECT, BTN_START,
                                        BTN_THUMBL, BTN_THUMBR,
                                        BTN_DPAD_UP, BTN_DPAD_DOWN, BTN_DPAD_LEFT, BTN_DPAD_RIGHT };

struct config {
    int enabled;
    char gamepad[64];
    int screen_x, screen_y;
    int pointer_x, pointer_y;
    int pointer_speed;   /* px/sec at full stick deflection */
    int deadzone_pct;    /* 0-50 */
    int tap_ms, long_ms;
    /* on-screen virtual joystick driven by a physical stick: centre x,y and drag radius (r=0 disabled) */
    int stick_lx, stick_ly, stick_lr;
    int stick_rx, stick_ry, stick_rr;
    int stick_r_inv;             /* bit0 invert right X, bit1 invert right Y */
    int look_sens_x, look_sens_y; /* look sensitivity percent (100 = 1.0x) */
    int look_curve_pct;           /* look response curve exponent *100 (140 = 1.40) */
    int look_box_x1, look_box_y1, look_box_x2, look_box_y2; /* canonical drag box */
    int has_look_box;             /* look_box= present and valid */
    int tx[6], ty[6], thas[6];   /* extra touch targets 1..5 (markers= t1:.. or legacy bind_t1=tap:x,y) */
    int nmk[B_COUNT];            /* marker instances per button (markers=key:x:y:size;...) */
    int mkx[B_COUNT][MAX_PER_BTN], mky[B_COUNT][MAX_PER_BTN];
    int has_markers_line;
    unsigned int disabled_mask;   /* buttons hidden/disabled in the app */
    struct action bind[B_COUNT];
};

static struct config cfg;

#define CYCLE_GROUPS 8
static struct { int nx; int idx; int tsel[CYCLE_MAX]; } cycle_groups[CYCLE_GROUPS];
static int n_cycle_groups;

static void set_default_action(struct action *a, const char *s) {
    memset(a, 0, sizeof(*a));
    if (!s || !*s || !strcmp(s, "none")) return;
    if (!strcmp(s, "tap")) { a->kind = ACT_TAP_PTR; return; }
    if (!strcmp(s, "hold")) { a->kind = ACT_HOLD_PTR; return; }
    if (!strcmp(s, "long")) { a->kind = ACT_LONG_PTR; return; }
    if (!strcmp(s, "recenter")) { a->kind = ACT_RECENTER; return; }
    if (!strncmp(s, "tap:", 4) || !strncmp(s, "long:", 5)) {
        int is_long = !strncmp(s, "long:", 5);
        int x, y;
        if (sscanf(s + (is_long ? 5 : 4), "%d,%d", &x, &y) == 2) {
            a->kind = is_long ? ACT_LONG_XY : ACT_TAP_XY;
            a->x1 = x; a->y1 = y;
            return;
        }
    }
    {
        const char *rest = NULL;
        enum action_kind k = ACT_NONE;
        if (!strncmp(s, "cycle:", 6)) { rest = s + 6; k = ACT_CYCLE; }
        else if (!strncmp(s, "cycleup:", 8)) { rest = s + 8; k = ACT_CYCLE_UP; }
        else if (!strncmp(s, "cycledown:", 10)) { rest = s + 10; k = ACT_CYCLE_DOWN; }
        if (rest) {
            char buf[128];
            snprintf(buf, sizeof(buf), "%s", rest);
            char *save = NULL;
            a->kind = k;
            for (char *t = strtok_r(buf, ",", &save); t && a->nx < CYCLE_MAX; t = strtok_r(NULL, ",", &save)) {
                int n = atoi(t);
                if (n >= 1 && n <= 5) a->tsel[a->nx++] = n;
            }
            if (a->nx == 0) a->kind = ACT_NONE;
            return;
        }
    }
    if (!strncmp(s, "swipe:", 6)) {
        int x1, y1, x2, y2, ms;
        if (sscanf(s + 6, "%d,%d,%d,%d,%d", &x1, &y1, &x2, &y2, &ms) == 5) {
            a->kind = ACT_SWIPE;
            a->x1 = x1; a->y1 = y1; a->x2 = x2; a->y2 = y2;
            a->ms = ms > 10 ? ms : 10;
            return;
        }
    }
    fprintf(stderr, "padtouch: bad action '%s', ignored\n", s);
}

static void config_defaults(void) {
    memset(&cfg, 0, sizeof(cfg));
    cfg.enabled = 1;
    cfg.screen_x = 1080;
    cfg.screen_y = 2400;
    cfg.pointer_x = 540;
    cfg.pointer_y = 1200;
    cfg.pointer_speed = 1400;
    cfg.deadzone_pct = 15;
    cfg.look_sens_x = 100;
    cfg.look_sens_y = 100;
    cfg.look_curve_pct = 140;
    cfg.tap_ms = 70;
    cfg.long_ms = 650;
    set_default_action(&cfg.bind[B_A], "tap");
    set_default_action(&cfg.bind[B_X], "long");
    set_default_action(&cfg.bind[B_SELECT], "recenter");
}

static void write_mirror(const char *dst, const char *data, int len) {
    mkdir(MIRROR_DIR, 0755);
    chmod(MIRROR_DIR, 0755);
    FILE *f = fopen(dst, "w");
    if (!f) return;
    fwrite(data, 1, len, f);
    fclose(f);
    chmod(dst, 0644);
}

static char *trim(char *s) {
    while (*s == ' ' || *s == '\t') s++;
    char *e = s + strlen(s);
    while (e > s && (e[-1] == ' ' || e[-1] == '\t' || e[-1] == '\r' || e[-1] == '\n')) *--e = 0;
    return s;
}

static void config_load(void) {
    config_defaults();
    n_cycle_groups = 0;
    FILE *f = fopen(CFG_PATH, "r");
    if (!f) return;
    char line[512];
    while (fgets(line, sizeof(line), f)) {
        char *s = trim(line);
        if (!*s || *s == '#') continue;
        char *eq = strchr(s, '=');
        if (!eq) continue;
        *eq = 0;
        char *k = trim(s), *v = trim(eq + 1);
        if (!strcmp(k, "enabled")) cfg.enabled = atoi(v);
        else if (!strcmp(k, "gamepad")) snprintf(cfg.gamepad, sizeof(cfg.gamepad), "%s", v);
        else if (!strcmp(k, "screen_x")) cfg.screen_x = atoi(v);
        else if (!strcmp(k, "screen_y")) cfg.screen_y = atoi(v);
        else if (!strcmp(k, "pointer_x")) cfg.pointer_x = atoi(v);
        else if (!strcmp(k, "pointer_y")) cfg.pointer_y = atoi(v);
        else if (!strcmp(k, "pointer_speed")) cfg.pointer_speed = atoi(v);
        else if (!strcmp(k, "deadzone")) cfg.deadzone_pct = atoi(v);
        else if (!strcmp(k, "tap_ms")) cfg.tap_ms = atoi(v);
        else if (!strcmp(k, "long_ms")) cfg.long_ms = atoi(v);
        else if (!strcmp(k, "stick_l")) sscanf(v, "%d,%d,%d", &cfg.stick_lx, &cfg.stick_ly, &cfg.stick_lr);
        else if (!strcmp(k, "stick_r")) sscanf(v, "%d,%d,%d", &cfg.stick_rx, &cfg.stick_ry, &cfg.stick_rr);
        else if (!strcmp(k, "stick_r_inv")) cfg.stick_r_inv = atoi(v);
        else if (!strcmp(k, "look_sens_x")) cfg.look_sens_x = atoi(v);
        else if (!strcmp(k, "look_sens_y")) cfg.look_sens_y = atoi(v);
        else if (!strcmp(k, "look_curve")) cfg.look_curve_pct = atoi(v);
        else if (!strcmp(k, "look_box")) {
            if (sscanf(v, "%d,%d,%d,%d", &cfg.look_box_x1, &cfg.look_box_y1,
                       &cfg.look_box_x2, &cfg.look_box_y2) == 4) cfg.has_look_box = 1;
        }
        else if (!strcmp(k, "markers")) {
            cfg.has_markers_line = 1;
            char buf[1024];
            snprintf(buf, sizeof(buf), "%s", v);
            char *save = NULL;
            for (char *seg = strtok_r(buf, ";", &save); seg; seg = strtok_r(NULL, ";", &save)) {
                char key[32]; int x, y, sz;
                if (sscanf(seg, " %31[^:]:%d:%d:%d", key, &x, &y, &sz) != 4) continue;
                for (int i = 0; i < B_COUNT; i++) {
                    if (!strcmp(key, btn_names[i])) {
                        if (cfg.nmk[i] < MAX_PER_BTN) {
                            cfg.mkx[i][cfg.nmk[i]] = x;
                            cfg.mky[i][cfg.nmk[i]] = y;
                            cfg.nmk[i]++;
                        }
                        break;
                    }
                }
                int tn = 0;
                if (sscanf(key, "t%d", &tn) == 1 && tn >= 1 && tn <= 5) {
                    cfg.tx[tn] = x; cfg.ty[tn] = y; cfg.thas[tn] = 1;
                }
            }
        }
        else if (!strcmp(k, "disabled")) {
            char buf[256];
            snprintf(buf, sizeof(buf), "%s", v);
            char *save = NULL;
            for (char *t = strtok_r(buf, ",", &save); t; t = strtok_r(NULL, ",", &save)) {
                t = trim(t);
                for (int i = 0; i < B_COUNT; i++)
                    if (!strcmp(t, btn_names[i])) cfg.disabled_mask |= (1u << i);
            }
        }
        else {
            int tn = 0;
            if (sscanf(k, "bind_t%d", &tn) == 1 && tn >= 1 && tn <= 5) {
                int x, y;
                if (sscanf(v, "tap:%d,%d", &x, &y) == 2 || sscanf(v, "%d,%d", &x, &y) == 2) {
                    cfg.tx[tn] = x; cfg.ty[tn] = y; cfg.thas[tn] = 1;
                }
                continue;
            }
            for (int i = 0; i < B_COUNT; i++) {
                char key[32];
                snprintf(key, sizeof(key), "bind_%s", btn_names[i]);
                if (!strcmp(k, key)) { set_default_action(&cfg.bind[i], v); break; }
            }
        }
    }
    fclose(f);
    /* resolve cycle:TP lists against the placed touch targets bind_t1..t5 */
    for (int i = 0; i < B_COUNT; i++) {
        struct action *a = &cfg.bind[i];
        if (a->kind != ACT_CYCLE && a->kind != ACT_CYCLE_UP && a->kind != ACT_CYCLE_DOWN) continue;
        int nx = 0;
        for (int j = 0; j < a->nx && j < CYCLE_MAX; j++) {
            int n = a->tsel[j];
            if (n >= 1 && n <= 5 && cfg.thas[n]) {
                a->cx[nx] = cfg.tx[n];
                a->cy[nx] = cfg.ty[n];
                a->tsel[nx] = n;
                nx++;
            }
        }
        a->nx = nx;
        a->gid = -1;
        if (nx == 0) { a->kind = ACT_NONE; continue; }
        if (a->kind != ACT_CYCLE) {
            for (int g = 0; g < n_cycle_groups; g++) {
                if (cycle_groups[g].nx == nx && !memcmp(cycle_groups[g].tsel, a->tsel, sizeof(int) * nx)) {
                    a->gid = g;
                    break;
                }
            }
            if (a->gid < 0 && n_cycle_groups < CYCLE_GROUPS) {
                int g = n_cycle_groups++;
                cycle_groups[g].nx = nx;
                memcpy(cycle_groups[g].tsel, a->tsel, sizeof(int) * nx);
                cycle_groups[g].idx = -1;
                a->gid = g;
            }
        }
    }
    /* buttons with placed marker instances: press = tap every instance at once */
    for (int i = 0; i < B_COUNT; i++) {
        if (cfg.nmk[i] <= 0) continue;
        struct action *a = &cfg.bind[i];
        /* placed markers define the button's touch; only explicit special
         * actions (cycle / swipe / recenter) keep their own behaviour */
        if (a->kind != ACT_SWIPE && a->kind != ACT_RECENTER && a->kind != ACT_CYCLE &&
            a->kind != ACT_CYCLE_UP && a->kind != ACT_CYCLE_DOWN) {
            a->kind = ACT_MARKERS;
            a->nm = cfg.nmk[i] < MAX_PER_BTN ? cfg.nmk[i] : MAX_PER_BTN;
            for (int k = 0; k < a->nm; k++) { a->mx[k] = cfg.mkx[i][k]; a->my[k] = cfg.mky[i][k]; }
        }
    }
    /* republish the config for the overlay app */
    FILE *mf = fopen(CFG_PATH, "r");
    if (mf) {
        char buf[8192];
        size_t n = fread(buf, 1, sizeof(buf), mf);
        write_mirror(MIRROR_CFG, buf, (int)n);
        fclose(mf);
    }
    if (cfg.screen_x < 2) cfg.screen_x = 1080;
    if (cfg.screen_y < 2) cfg.screen_y = 2400;
    if (cfg.pointer_speed < 50) cfg.pointer_speed = 50;
    if (cfg.tap_ms < 10) cfg.tap_ms = 10;
    if (cfg.long_ms < 100) cfg.long_ms = 100;
    if (cfg.deadzone_pct < 2) cfg.deadzone_pct = 2;   /* reference DeadzoneLimits.MIN */
    if (cfg.deadzone_pct > 50) cfg.deadzone_pct = 50;
    if (cfg.pointer_x < 0) cfg.pointer_x = 0;
    if (cfg.pointer_x >= cfg.screen_x) cfg.pointer_x = cfg.screen_x - 1;
    if (cfg.pointer_y < 0) cfg.pointer_y = 0;
    if (cfg.pointer_y >= cfg.screen_y) cfg.pointer_y = cfg.screen_y - 1;
    if (cfg.stick_lr < 0) cfg.stick_lr = 0;
    if (cfg.stick_rr < 0) cfg.stick_rr = 0;
    if (cfg.stick_lr > 600) cfg.stick_lr = 600;
    if (cfg.stick_rr > 600) cfg.stick_rr = 600;
    if (cfg.look_sens_x < 25) cfg.look_sens_x = 25;
    if (cfg.look_sens_x > 300) cfg.look_sens_x = 300;
    if (cfg.look_sens_y < 25) cfg.look_sens_y = 25;
    if (cfg.look_sens_y > 300) cfg.look_sens_y = 300;
    if (cfg.look_curve_pct < 100) cfg.look_curve_pct = 100;
    if (cfg.look_curve_pct > 200) cfg.look_curve_pct = 200;
    if (cfg.has_look_box) {
        if (cfg.look_box_x1 > cfg.look_box_x2) { int t = cfg.look_box_x1; cfg.look_box_x1 = cfg.look_box_x2; cfg.look_box_x2 = t; }
        if (cfg.look_box_y1 > cfg.look_box_y2) { int t = cfg.look_box_y1; cfg.look_box_y1 = cfg.look_box_y2; cfg.look_box_y2 = t; }
        if (cfg.look_box_x1 < 0) cfg.look_box_x1 = 0;
        if (cfg.look_box_y1 < 0) cfg.look_box_y1 = 0;
        if (cfg.look_box_x2 > cfg.screen_x - 1) cfg.look_box_x2 = cfg.screen_x - 1;
        if (cfg.look_box_y2 > cfg.screen_y - 1) cfg.look_box_y2 = cfg.screen_y - 1;
        if (cfg.look_box_x2 - cfg.look_box_x1 < 240 || cfg.look_box_y2 - cfg.look_box_y1 < 240)
            cfg.has_look_box = 0;
    }
}

/* ---- virtual touchscreen -------------------------------------------------
 * Multi-touch slots: 0 = left-stick on-screen joystick, 1 = right-stick
 * joystick, 2..25 = dynamic pool for button taps / marker instances / cycles
 * / swipes, 26 = pointer-mode slot. A joystick touch goes down at the widget
 * centre and drags away by the stick deflection * radius. */
#define SLOT_L 0
#define SLOT_R 1        /* right-stick look pointer A */
#define SLOT_LOOK_B 2   /* right-stick look pointer B (low slot: some inputs cap slots) */
#define SLOT_DYN_BASE 3
#define DYN_SLOTS 22    /* 3..24 dynamic pool */
#define SLOT_PTR 25
#define NSLOT 26
/* Raw touchscreen resolution: 16 sub-pixels per display pixel (real digitizers
 * report >display-resolution coords; Android maps them to float screen coords).
 * Gives smooth low-speed camera drags instead of 1-pixel staircase steps. */
#define TOUCH_SCALE 16

static int ufd = -1;
static int slot_down[NSLOT];
static int slot_x[NSLOT], slot_y[NSLOT];
static int tracking_id = 0;
static int hold_btn = -1;         /* pointer-mode button currently holding the finger */
static long release_at = 0;       /* ms deadline for pointer-mode scheduled release */
static long slot_release_at[NSLOT];   /* scheduled release per dynamic slot */
static int act_slots[B_COUNT][MAX_PER_BTN];
static int act_nslots[B_COUNT];
static int cycle_idx[B_COUNT];        /* per-button ACT_CYCLE position */
static long now_ms(void);
static struct { int active, slot, bi, x1, y1, x2, y2, ms; long start; } swipe;
static int ptr_x, ptr_y;
/* Right-stick camera swipe (android-open-mapper CameraMode.SWIPE model). */
static int look_active = 0;
static int look_slot = SLOT_R;
static float look_x, look_y;       /* canonical float finger position */
static float look_sdx, look_sdy;   /* EMA-smoothed per-step delta */
static long look_last;             /* last look step time (ms) */
static int status_dirty = 1;
static int daemon_running = 1;
static unsigned int btn_state = 0;   /* currently pressed mapped buttons (bit per B_*) */
static int tester_active = 0;       /* display-only: no touch injection while the tester is open */
static int disp_rot = 0;            /* display rotation 0..3 (written by the overlay app) */

/* logical stick direction -> canonical (portrait raw) direction for the current display rotation */
static void dir_to_canon(float lx, float ly, float *cx, float *cy) {
    switch (disp_rot) {
        case 1: *cx = -ly; *cy = lx; break;
        case 2: *cx = -lx; *cy = -ly; break;
        case 3: *cx = ly; *cy = -lx; break;
        default: *cx = lx; *cy = ly;
    }
}

/* Canonical (portrait raw screen) <-> logical (current display rotation). */
static void logical_to_canon(float lx, float ly, float *cx, float *cy) {
    switch (disp_rot) {
        case 1: *cx = (float)cfg.screen_x - ly; *cy = lx; break;
        case 2: *cx = (float)cfg.screen_x - lx; *cy = (float)cfg.screen_y - ly; break;
        case 3: *cx = ly; *cy = (float)cfg.screen_y - lx; break;
        default: *cx = lx; *cy = ly;
    }
}
/* Canonical (portrait raw) -> current logical display coords (inverse of logical_to_canon). */
static void canon_to_logical(float cx, float cy, float *lx, float *ly) {
    switch (disp_rot) {
        case 1: *lx = cy; *ly = (float)cfg.screen_x - cx; break;
        case 2: *lx = (float)cfg.screen_x - cx; *ly = (float)cfg.screen_y - cy; break;
        case 3: *lx = (float)cfg.screen_y - cy; *ly = cx; break;
        default: *lx = cx; *ly = cy; break;
    }
}
/* Camera swipe rect in logical display coordinates:
 * outer rect = draggable user look_box converted to logical bounds, or
 * reference CameraMode.SWIPE rect 0.50-0.98 x 0.15-0.90 when absent;
 * start rect = inner safe rect after 15% border margin (new touches down here). */
static void camera_outer_logical(float *x1, float *y1, float *x2, float *y2) {
    int odd = disp_rot & 1;
    float w = (float)(odd ? cfg.screen_y : cfg.screen_x);
    float h = (float)(odd ? cfg.screen_x : cfg.screen_y);
    if (cfg.has_look_box) {
        float xs[4], ys[4];
        canon_to_logical((float)cfg.look_box_x1, (float)cfg.look_box_y1, &xs[0], &ys[0]);
        canon_to_logical((float)cfg.look_box_x2, (float)cfg.look_box_y1, &xs[1], &ys[1]);
        canon_to_logical((float)cfg.look_box_x1, (float)cfg.look_box_y2, &xs[2], &ys[2]);
        canon_to_logical((float)cfg.look_box_x2, (float)cfg.look_box_y2, &xs[3], &ys[3]);
        *x1 = *x2 = xs[0]; *y1 = *y2 = ys[0];
        for (int i = 1; i < 4; i++) {
            if (xs[i] < *x1) *x1 = xs[i];
            if (xs[i] > *x2) *x2 = xs[i];
            if (ys[i] < *y1) *y1 = ys[i];
            if (ys[i] > *y2) *y2 = ys[i];
        }
        if (*x1 < 0) *x1 = 0;
        if (*y1 < 0) *y1 = 0;
        if (*x2 > w - 1) *x2 = w - 1;
        if (*y2 > h - 1) *y2 = h - 1;
        if (*x2 - *x1 >= 100.0f && *y2 - *y1 >= 100.0f) return;
        /* invalid after clamping: fall through to default */
    }
    *x1 = 0.50f * w; *x2 = 0.98f * w;
    *y1 = 0.15f * h; *y2 = 0.90f * h;
}
static void camera_start_rect_logical(float *x1, float *y1, float *x2, float *y2) {
    camera_outer_logical(x1, y1, x2, y2);
    float mx = (*x2 - *x1) * 0.15f, my = (*y2 - *y1) * 0.15f;
    *x1 += mx; *x2 -= mx; *y1 += my; *y2 -= my;
}
static void camera_bounds_canon(float *x1, float *y1, float *x2, float *y2) {
    float lx1, ly1, lx2, ly2;
    camera_outer_logical(&lx1, &ly1, &lx2, &ly2);
    float xs[4], ys[4];
    logical_to_canon(lx1, ly1, &xs[0], &ys[0]);
    logical_to_canon(lx2, ly1, &xs[1], &ys[1]);
    logical_to_canon(lx1, ly2, &xs[2], &ys[2]);
    logical_to_canon(lx2, ly2, &xs[3], &ys[3]);
    *x1 = *x2 = xs[0]; *y1 = *y2 = ys[0];
    for (int i = 1; i < 4; i++) {
        if (xs[i] < *x1) *x1 = xs[i];
        if (xs[i] > *x2) *x2 = xs[i];
        if (ys[i] < *y1) *y1 = ys[i];
        if (ys[i] > *y2) *y2 = ys[i];
    }
}
/* PetitPad smart recenter lead: start opposite travel direction, clamped to the
 * inner safe rect (reference profile bounds + cloudphone-bridge anchor pattern). */
static void camera_start_point(float dirx, float diry, float *ocx, float *ocy) {
    float ox1, oy1, ox2, oy2, sx1, sy1, sx2, sy2;
    camera_outer_logical(&ox1, &oy1, &ox2, &oy2);
    camera_start_rect_logical(&sx1, &sy1, &sx2, &sy2);
    float boxW = ox2 - ox1, boxH = oy2 - oy1;
    float olx = (ox1 + ox2) * 0.5f, oly = (oy1 + oy2) * 0.5f;
    float sx = olx, sy = oly;
    if (fabsf(dirx) > 0.25f) sx -= copysignf(boxW * 0.28f, dirx);
    if (fabsf(diry) > 0.25f) sy -= copysignf(boxH * 0.22f, diry);
    if (sx < sx1) sx = sx1;
    if (sx > sx2) sx = sx2;
    if (sy < sy1) sy = sy1;
    if (sy > sy2) sy = sy2;
    logical_to_canon(sx, sy, ocx, ocy);
}

static int clampx(int x) { return x < 0 ? 0 : (x >= cfg.screen_x ? cfg.screen_x - 1 : x); }
static int clampy(int y) { return y < 0 ? 0 : (y >= cfg.screen_y ? cfg.screen_y - 1 : y); }

static void ui_emit(int type, int code, int value) {
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = type; ev.code = code; ev.value = value;
    if (write(ufd, &ev, sizeof(ev)) < 0) { /* device gone; keep daemon alive */ }
}

static int any_slot_down(void) {
    for (int i = 0; i < NSLOT; i++) if (slot_down[i]) return 1;
    return 0;
}

static int rawx(float x) {
    if (x < 0.0f) x = 0.0f;
    if (x > (float)(cfg.screen_x - 1)) x = (float)(cfg.screen_x - 1);
    int r = (int)lroundf(x * (float)TOUCH_SCALE);
    int mx = cfg.screen_x * TOUCH_SCALE - 1;
    if (r < 0) r = 0;
    if (r > mx) r = mx;
    return r;
}
static int rawy(float y) {
    if (y < 0.0f) y = 0.0f;
    if (y > (float)(cfg.screen_y - 1)) y = (float)(cfg.screen_y - 1);
    int r = (int)lroundf(y * (float)TOUCH_SCALE);
    int mx = cfg.screen_y * TOUCH_SCALE - 1;
    if (r < 0) r = 0;
    if (r > mx) r = mx;
    return r;
}

static void slot_press_f(int s, float x, float y) {
    if (slot_down[s]) return;
    slot_x[s] = rawx(x); slot_y[s] = rawy(y);
    slot_down[s] = 1;
    ui_emit(EV_ABS, ABS_MT_SLOT, s);
    ui_emit(EV_ABS, ABS_MT_TRACKING_ID, ++tracking_id);
    ui_emit(EV_ABS, ABS_MT_POSITION_X, slot_x[s]);
    ui_emit(EV_ABS, ABS_MT_POSITION_Y, slot_y[s]);
    ui_emit(EV_ABS, ABS_MT_TOUCH_MAJOR, 4);
    ui_emit(EV_ABS, ABS_MT_PRESSURE, 100);
    ui_emit(EV_KEY, BTN_TOUCH, 1);
    ui_emit(EV_SYN, SYN_REPORT, 0);
    status_dirty = 1;
}

static void slot_press(int s, int x, int y) {
    slot_press_f(s, (float)clampx(x), (float)clampy(y));
}

static void slot_move_f(int s, float x, float y) {
    if (!slot_down[s]) return;
    int rx = rawx(x), ry = rawy(y);
    if (rx == slot_x[s] && ry == slot_y[s]) return;
    slot_x[s] = rx; slot_y[s] = ry;
    ui_emit(EV_ABS, ABS_MT_SLOT, s);
    ui_emit(EV_ABS, ABS_MT_POSITION_X, rx);
    ui_emit(EV_ABS, ABS_MT_POSITION_Y, ry);
    ui_emit(EV_SYN, SYN_REPORT, 0);
}

static void slot_move(int s, int x, int y) {
    slot_move_f(s, (float)clampx(x), (float)clampy(y));
}

static void slot_release(int s) {
    if (!slot_down[s]) return;
    ui_emit(EV_ABS, ABS_MT_SLOT, s);
    ui_emit(EV_ABS, ABS_MT_TRACKING_ID, -1);
    slot_down[s] = 0;
    ui_emit(EV_KEY, BTN_TOUCH, any_slot_down() ? 1 : 0);
    ui_emit(EV_SYN, SYN_REPORT, 0);
    status_dirty = 1;
}

/* pointer-mode touch wrapper (dedicated slot) */
#define touch_down (slot_down[SLOT_PTR])

static void touch_release(void) {
    if (!slot_down[SLOT_PTR]) return;
    slot_release(SLOT_PTR);
    hold_btn = -1;
    release_at = 0;
    swipe.active = 0;
}

static void touch_press(int x, int y) {
    if (slot_down[SLOT_PTR]) return;
    slot_press(SLOT_PTR, x, y);
}

static void touch_move(int x, int y) {
    slot_move(SLOT_PTR, x, y);
}

/* dynamic slot pool helpers (button touches, marker instances, cycles, swipes) */
static int alloc_slot(void) {
    for (int s = SLOT_DYN_BASE; s < SLOT_DYN_BASE + DYN_SLOTS; s++)
        if (!slot_down[s]) return s;
    return -1;
}

static void dyn_press(int bi, int k, int x, int y, long hold_ms) {
    int s = alloc_slot();
    if (s < 0) return;
    slot_press(s, x, y);
    if (k < MAX_PER_BTN) {
        act_slots[bi][k] = s;
        if (k + 1 > act_nslots[bi]) act_nslots[bi] = k + 1;
    }
    if (hold_ms > 0) slot_release_at[s] = now_ms() + hold_ms;
}

static void dyn_free_slot(int s) {
    slot_release(s);
    slot_release_at[s] = 0;
    for (int bi = 0; bi < B_COUNT; bi++) {
        int n = 0;
        for (int k = 0; k < act_nslots[bi]; k++)
            if (act_slots[bi][k] != s) act_slots[bi][n++] = act_slots[bi][k];
        act_nslots[bi] = n;
    }
}

/* release every touch slot and clear per-button state (reload / tester / disable) */
static void release_everything(void) {
    for (int i = 0; i < NSLOT; i++) { slot_release(i); slot_release_at[i] = 0; }
    memset(act_nslots, 0, sizeof(act_nslots));
    memset(act_slots, 0, sizeof(act_slots));
    memset(cycle_idx, 0, sizeof(cycle_idx));
    for (int g = 0; g < n_cycle_groups; g++) cycle_groups[g].idx = -1;
    swipe.active = 0;
    hold_btn = -1;
    release_at = 0;
    look_active = 0;
    look_slot = SLOT_R;
    look_sdx = look_sdy = 0.0f;
    look_last = 0;
}

static int uinput_create(void) {
    ufd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (ufd < 0) { fprintf(stderr, "padtouch: open /dev/uinput: %s\n", strerror(errno)); return -1; }
    ioctl(ufd, UI_SET_EVBIT, EV_ABS);
    ioctl(ufd, UI_SET_EVBIT, EV_KEY);
    ioctl(ufd, UI_SET_EVBIT, EV_SYN);
    ioctl(ufd, UI_SET_PROPBIT, INPUT_PROP_DIRECT);
    ioctl(ufd, UI_SET_ABSBIT, ABS_MT_SLOT);
    ioctl(ufd, UI_SET_ABSBIT, ABS_MT_TRACKING_ID);
    ioctl(ufd, UI_SET_ABSBIT, ABS_MT_POSITION_X);
    ioctl(ufd, UI_SET_ABSBIT, ABS_MT_POSITION_Y);
    ioctl(ufd, UI_SET_ABSBIT, ABS_MT_TOUCH_MAJOR);
    ioctl(ufd, UI_SET_ABSBIT, ABS_MT_PRESSURE);
    ioctl(ufd, UI_SET_KEYBIT, BTN_TOUCH);

    struct uinput_abs_setup a;
    memset(&a, 0, sizeof(a));
    a.code = ABS_MT_SLOT; a.absinfo.maximum = NSLOT - 1; ioctl(ufd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_TRACKING_ID; a.absinfo.maximum = 65535; ioctl(ufd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_POSITION_X; a.absinfo.maximum = cfg.screen_x * TOUCH_SCALE - 1; ioctl(ufd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_POSITION_Y; a.absinfo.maximum = cfg.screen_y * TOUCH_SCALE - 1; ioctl(ufd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_TOUCH_MAJOR; a.absinfo.maximum = 10; ioctl(ufd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_PRESSURE; a.absinfo.maximum = 255; ioctl(ufd, UI_ABS_SETUP, &a);

    struct uinput_setup us;
    memset(&us, 0, sizeof(us));
    strncpy(us.name, TOUCH_NAME, sizeof(us.name) - 1);
    us.id.bustype = BUS_USB;
    us.id.vendor = 0x7064;   /* "pd" */
    us.id.product = 0x0001;
    us.id.version = 1;
    ioctl(ufd, UI_DEV_SETUP, &us);
    if (ioctl(ufd, UI_DEV_CREATE) < 0) {
        fprintf(stderr, "padtouch: UI_DEV_CREATE: %s\n", strerror(errno));
        close(ufd); ufd = -1; return -1;
    }
    return 0;
}

/* ---- gamepad reading -------------------------------------------------- */
struct pad {
    int fd;
    char path[64];
    char priv[128];
    char name[64];
    int ax_min, ax_max, ay_min, ay_max;
    int hx, hy;          /* hat state (dpad as abs) */
    int sx, sy;          /* left stick raw */
    int rx, ry;          /* right stick raw */
    int rx_min, rx_max, ry_min, ry_max, has_r;
    int rcx, rcy;        /* evdev codes the right stick is actually on */
};
static struct pad pad = { .fd = -1 };
static int need_scan = 1;

static int is_gamepad(int fd, char *name_out, size_t nlen) {
    unsigned char evbits[4] = {0}, keybits[96] = {0}, absbits[8] = {0};
    char name[64] = "";
    if (ioctl(fd, EVIOCGNAME(sizeof(name) - 1), name) < 0) return 0;
    if (!strcmp(name, TOUCH_NAME) || !strncmp(name, "padtouch", 8)) return 0;
    if (ioctl(fd, EVIOCGBIT(0, sizeof(evbits)), evbits) < 0) return 0;
    if (!(evbits[0] & (1 << EV_KEY)) || !(evbits[0] & (1 << EV_ABS))) return 0;
    ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(keybits)), keybits);
    ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(absbits)), absbits);
    int has_btn = (keybits[BTN_SOUTH / 8] >> (BTN_SOUTH % 8)) & 1;
    if (!has_btn) has_btn = (keybits[BTN_GAMEPAD / 8] >> (BTN_GAMEPAD % 8)) & 1;
    int has_xy = (absbits[ABS_X / 8] >> (ABS_X % 8)) & 1;
    if (!has_btn || !has_xy) return 0;
    if (name_out) snprintf(name_out, nlen, "%s", name);
    return 1;
}

static void pad_close(void) {
    if (pad.fd >= 0) {
        close(pad.fd);
        if (pad.priv[0]) unlink(pad.priv);
        fprintf(stderr, "padtouch: gamepad disconnected: %s\n", pad.name);
        pad.fd = -1;
        pad.priv[0] = 0;
        btn_state = 0;
        status_dirty = 1;
        release_everything();
    }
    need_scan = 1;
}

static void pad_try_open(int fd, const char *path, const char *name, const char *priv) {
    struct input_absinfo ax, ay, hx, hy;
    memset(&ax, 0, sizeof(ax));
    if (ioctl(fd, EVIOCGABS(ABS_X), &ax) < 0) return;
    ioctl(fd, EVIOCGABS(ABS_Y), &ay);
    pad.fd = fd;
    snprintf(pad.path, sizeof(pad.path), "%s", path);
    snprintf(pad.priv, sizeof(pad.priv), "%s", priv);
    snprintf(pad.name, sizeof(pad.name), "%s", name);
    pad.ax_min = ax.minimum; pad.ax_max = ax.maximum;
    pad.ay_min = ay.minimum; pad.ay_max = ay.maximum;
    pad.sx = ax.value; pad.sy = ay.value;
    pad.hx = pad.hy = 0;
    if (ioctl(fd, EVIOCGABS(ABS_HAT0X), &hx) == 0) pad.hx = hx.value;
    if (ioctl(fd, EVIOCGABS(ABS_HAT0Y), &hy) == 0) pad.hy = hy.value;
    pad.has_r = 0;
    pad.rx = pad.ry = 0;
    pad.rcx = pad.rcy = -1;
    btn_state = 0;
    /* Right stick lives on different axes depending on the pad/driver mode:
     * RX/RY on xpad, Z/RZ on many Bluetooth HID pads, GAS/BRAKE on some.
     * Choose by capability in priority order. Do not test the resting value:
     * evdev reports 0 for an axis until its first event, so a centered-rest
     * check wrongly rejects Z/RZ right after connect. */
    {
        static const int pairs[3][2] = {
            { ABS_RX, ABS_RY }, { ABS_Z, ABS_RZ }, { ABS_GAS, ABS_BRAKE }
        };
        for (int k = 0; k < 3 && !pad.has_r; k++) {
            struct input_absinfo ax2, ay2;
            memset(&ax2, 0, sizeof(ax2)); memset(&ay2, 0, sizeof(ay2));
            if (ioctl(fd, EVIOCGABS(pairs[k][0]), &ax2) < 0) continue;
            if (ioctl(fd, EVIOCGABS(pairs[k][1]), &ay2) < 0) continue;
            if (ax2.maximum <= ax2.minimum || ay2.maximum <= ay2.minimum) continue;
            pad.has_r = 1;
            pad.rcx = pairs[k][0]; pad.rcy = pairs[k][1];
            pad.rx_min = ax2.minimum; pad.rx_max = ax2.maximum;
            pad.ry_min = ay2.minimum; pad.ry_max = ay2.maximum;
            pad.rx = ax2.value; pad.ry = ay2.value;
            /* if the axis has never reported, start at the centre instead of 0 */
            if (pad.rx == 0 && ax2.minimum == 0) pad.rx = (ax2.minimum + ax2.maximum) / 2;
            if (pad.ry == 0 && ay2.minimum == 0) pad.ry = (ay2.minimum + ay2.maximum) / 2;
        }
    }
    /* Android must never see this controller: take exclusive evdev ownership
     * (EVIOCGRAB) and remove the /dev node so InputReader drops the device.
     * Our open fd keeps the kernel evdev alive; the node comes back on replug. */
    if (ioctl(fd, EVIOCGRAB, 1) < 0)
        fprintf(stderr, "padtouch: EVIOCGRAB failed: %s\n", strerror(errno));
    /* ueventd may create the node a moment after sysfs shows the device */
    for (int i = 0; i < 6; i++) {
        if (unlink(path) == 0) break;
        if (errno != ENOENT) {
            fprintf(stderr, "padtouch: unlink %s failed: %s\n", path, strerror(errno));
            break;
        }
        usleep(50000);
    }
    fprintf(stderr, "padtouch: gamepad connected: %s (%s) stick %d..%d x %d..%d rightstick=%s(%d,%d)\n",
            name, path, ax.minimum, ax.maximum, ay.minimum, ay.maximum,
            pad.has_r ? "yes" : "no", pad.rcx, pad.rcy);
    status_dirty = 1;
}

static void pad_scan(void) {
    need_scan = 0;
    /* Scan sysfs, not /dev/input: once a gamepad node is unlinked to hide it
     * from Android, the kernel device is still there and can be reopened
     * through a private root-only node made from its major:minor.
     * The node must live in /dev (device label); nodes created under
     * /data/adb get adb_data_file and SELinux denies the open. */
    for (int i = 0; i < MAX_DEV; i++) {
        char spath[64], priv[128], real[64], name[64];
        snprintf(spath, sizeof(spath), "/sys/class/input/event%d/dev", i);
        FILE *f = fopen(spath, "r");
        if (!f) continue;
        int maj = 0, mn = 0;
        int got = fscanf(f, "%d:%d", &maj, &mn);
        fclose(f);
        if (got != 2) continue;

        snprintf(priv, sizeof(priv), "/dev/padtouch-ev%d", i);
        unlink(priv);
        if (mknod(priv, S_IFCHR | 0600, makedev(maj, mn)) < 0 && errno != EEXIST) continue;
        int fd = open(priv, O_RDONLY | O_NONBLOCK);
        if (fd < 0) { unlink(priv); continue; }
        if (!is_gamepad(fd, name, sizeof(name))) { close(fd); unlink(priv); continue; }
        if (cfg.gamepad[0] && !strstr(name, cfg.gamepad)) { close(fd); unlink(priv); continue; }
        snprintf(real, sizeof(real), "/dev/input/event%d", i);
        pad_try_open(fd, real, name, priv);
        if (pad.fd >= 0) return;
        close(fd);
        unlink(priv);
    }
}

/* ---- input handling --------------------------------------------------- */
static long now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000L + ts.tv_nsec / 1000000L;
}

static float norm_axis(int v, int mn, int mx) {
    int c = (mn + mx) / 2;
    if (v == c) return 0.0f;
    float n = v > c ? (float)(v - c) / (float)(mx - c) : (float)(v - c) / (float)(c - mn);
    float dz = cfg.deadzone_pct / 100.0f;
    float a = n < 0 ? -n : n;
    if (a <= dz) return 0.0f;
    a = (a - dz) / (1.0f - dz);
    return n < 0 ? -a : a;
}

/* right-stick normalised value with optional per-axis inversion (stick_r_inv) */
/* raw normalised axis (-1..1) without deadzone; camera swipe uses radial deadzone */
static float raw_axis(int v, int mn, int mx) {
    int c = (mn + mx) / 2;
    if (v == c) return 0.0f;
    return v > c ? (float)(v - c) / (float)(mx - c) : (float)(v - c) / (float)(c - mn);
}
static float rnorm_x(int v, int mn, int mx) {
    float x = norm_axis(v, mn, mx);
    return (cfg.stick_r_inv & 1) ? -x : x;
}
static float rnorm_y(int v, int mn, int mx) {
    float y = norm_axis(v, mn, mx);
    return (cfg.stick_r_inv & 2) ? -y : y;
}

static int find_btn(int code) {
    for (int i = 0; i < B_COUNT; i++) if (btn_codes[i] == code) return i;
    return -1;
}

static void run_action(int bi, int pressed) {
    if (tester_active) return;
    struct action *a = &cfg.bind[bi];
    long t = now_ms();
    switch (a->kind) {
    case ACT_NONE: break;
    case ACT_RECENTER:
        if (pressed) {
            ptr_x = cfg.pointer_x; ptr_y = cfg.pointer_y;
            status_dirty = 1;
        }
        break;
    case ACT_TAP_PTR:
        if (pressed && !touch_down && !swipe.active) {
            touch_press(ptr_x, ptr_y);
            release_at = t + cfg.tap_ms;
            status_dirty = 1;
        }
        break;
    case ACT_LONG_PTR:
        if (pressed && !touch_down && !swipe.active) {
            touch_press(ptr_x, ptr_y);
            release_at = t + cfg.long_ms;
            status_dirty = 1;
        }
        break;
    case ACT_HOLD_PTR:
        if (pressed) {
            if (!touch_down && !swipe.active) { touch_press(ptr_x, ptr_y); hold_btn = bi; }
        } else if (hold_btn == bi) {
            touch_release();
        }
        break;
    case ACT_TAP_XY:
        if (pressed && act_nslots[bi] == 0) dyn_press(bi, 0, a->x1, a->y1, cfg.tap_ms);
        break;
    case ACT_LONG_XY:
        if (pressed && act_nslots[bi] == 0) dyn_press(bi, 0, a->x1, a->y1, cfg.long_ms);
        break;
    case ACT_SWIPE:
        if (pressed && !swipe.active && act_nslots[bi] == 0) {
            int slot = alloc_slot();
            if (slot < 0) break;
            swipe.active = 1;
            swipe.slot = slot;
            swipe.bi = bi;
            swipe.x1 = a->x1; swipe.y1 = a->y1;
            swipe.x2 = a->x2; swipe.y2 = a->y2;
            swipe.ms = a->ms;
            swipe.start = t;
            act_slots[bi][0] = slot; act_nslots[bi] = 1;
            slot_release_at[slot] = 0;
            slot_press(slot, a->x1, a->y1);
        }
        break;
    case ACT_CYCLE:
        if (pressed && a->nx > 0 && act_nslots[bi] == 0) {
            int k = cycle_idx[bi] % a->nx;
            cycle_idx[bi] = (k + 1) % a->nx;
            dyn_press(bi, 0, a->cx[k], a->cy[k], cfg.tap_ms);
        }
        break;
    case ACT_CYCLE_UP:
    case ACT_CYCLE_DOWN:
        if (pressed && a->nx > 0 && act_nslots[bi] == 0 && a->gid >= 0) {
            int g = a->gid;
            int k;
            if (a->kind == ACT_CYCLE_UP) k = (cycle_groups[g].idx + 1) % a->nx;
            else k = (cycle_groups[g].idx - 1 + a->nx) % a->nx;
            cycle_groups[g].idx = k;
            dyn_press(bi, 0, a->cx[k], a->cy[k], cfg.tap_ms);
        }
        break;
    case ACT_MARKERS:
        if (pressed && act_nslots[bi] == 0) {
            for (int k = 0; k < a->nm && k < MAX_PER_BTN; k++)
                dyn_press(bi, k, a->mx[k], a->my[k], cfg.tap_ms);
        }
        break;
    }
}

/* Called once per controller report (EV_SYN/SYN_REPORT): the joystick touch
 * position follows the controller's own report rate (e.g. 250 Hz), not a timer. */
static void apply_joysticks(void) {
    if (pad.fd < 0 || !cfg.enabled || tester_active) return;
    if (cfg.stick_lr > 0) {
        float lx = norm_axis(pad.sx, pad.ax_min, pad.ax_max);
        float ly = norm_axis(pad.sy, pad.ay_min, pad.ay_max);
        if (lx != 0 || ly != 0) {
            float cx, cy; dir_to_canon(lx, ly, &cx, &cy);
            if (!slot_down[SLOT_L]) slot_press(SLOT_L, cfg.stick_lx, cfg.stick_ly);
            slot_move(SLOT_L, cfg.stick_lx + (int)(cx * cfg.stick_lr),
                             cfg.stick_ly + (int)(cy * cfg.stick_lr));
        } else if (slot_down[SLOT_L]) {
            slot_release(SLOT_L);
        }
    }
}

static void handle_event(const struct input_event *ev) {
    if (!cfg.enabled) return;
    if (ev->type == EV_ABS) {
        if (ev->code == ABS_X) { pad.sx = ev->value; status_dirty = 1; }
        else if (ev->code == ABS_Y) { pad.sy = ev->value; status_dirty = 1; }
        else if (pad.has_r && ev->code == pad.rcx) { pad.rx = ev->value; status_dirty = 1; }
        else if (pad.has_r && ev->code == pad.rcy) { pad.ry = ev->value; status_dirty = 1; }
        else if (ev->code == ABS_HAT0X) pad.hx = ev->value;
        else if (ev->code == ABS_HAT0Y) pad.hy = ev->value;
    } else if (ev->type == EV_KEY) {
        int bi = find_btn(ev->code);
        if (bi >= 0) {
            if (ev->value) btn_state |= (1u << bi);
            else btn_state &= ~(1u << bi);
            status_dirty = 1;
            int dpad_unbound = cfg.bind[bi].kind == ACT_NONE;
            if (dpad_unbound && ev->value &&
                (ev->code == BTN_DPAD_UP || ev->code == BTN_DPAD_DOWN ||
                 ev->code == BTN_DPAD_LEFT || ev->code == BTN_DPAD_RIGHT)) {
                /* no binding on this d-pad direction: keep old pointer-nudge behaviour */
                if (ev->code == BTN_DPAD_UP) ptr_y = clampy(ptr_y - cfg.pointer_speed / 4);
                if (ev->code == BTN_DPAD_DOWN) ptr_y = clampy(ptr_y + cfg.pointer_speed / 4);
                if (ev->code == BTN_DPAD_LEFT) ptr_x = clampx(ptr_x - cfg.pointer_speed / 4);
                if (ev->code == BTN_DPAD_RIGHT) ptr_x = clampx(ptr_x + cfg.pointer_speed / 4);
                if (hold_btn >= 0) touch_move(ptr_x, ptr_y);
            }
            if (ev->value) run_action(bi, 1);
            else run_action(bi, 0);
        } else if (ev->code == BTN_DPAD_UP || ev->code == BTN_DPAD_DOWN ||
                   ev->code == BTN_DPAD_LEFT || ev->code == BTN_DPAD_RIGHT) {
            /* dpad key form moves the pointer on press */
            if (ev->value) {
                if (ev->code == BTN_DPAD_UP) ptr_y = clampy(ptr_y - cfg.pointer_speed / 4);
                if (ev->code == BTN_DPAD_DOWN) ptr_y = clampy(ptr_y + cfg.pointer_speed / 4);
                if (ev->code == BTN_DPAD_LEFT) ptr_x = clampx(ptr_x - cfg.pointer_speed / 4);
                if (ev->code == BTN_DPAD_RIGHT) ptr_x = clampx(ptr_x + cfg.pointer_speed / 4);
                if (hold_btn >= 0) touch_move(ptr_x, ptr_y);
                status_dirty = 1;
            }
        }
    } else if (ev->type == EV_SYN && ev->code == SYN_REPORT) {
        apply_joysticks();
    }
}

static void tick(long now, long *next_dt) {
    /* swipe animation */
    if (swipe.active) {
        long el = now - swipe.start;
        if (el >= swipe.ms) {
            slot_move(swipe.slot, swipe.x2, swipe.y2);
            dyn_free_slot(swipe.slot);
            swipe.active = 0;
        } else {
            int x = swipe.x1 + (int)((long)(swipe.x2 - swipe.x1) * el / swipe.ms);
            int y = swipe.y1 + (int)((long)(swipe.y2 - swipe.y1) * el / swipe.ms);
            slot_move(swipe.slot, x, y);
            *next_dt = 8;
        }
    }
    /* scheduled releases for dynamic button slots (taps, long presses, marker instances) */
    for (int s = SLOT_DYN_BASE; s < SLOT_DYN_BASE + DYN_SLOTS; s++) {
        if (!slot_release_at[s]) continue;
        if (now >= slot_release_at[s]) dyn_free_slot(s);
        else {
            long wait = slot_release_at[s] - now;
            if (*next_dt < 0 || wait < *next_dt) *next_dt = wait;
        }
    }
    /* pointer-mode scheduled tap */
    if (release_at) {
        if (now >= release_at) touch_release();
        else {
            long wait = release_at - now;
            if (*next_dt < 0 || wait < *next_dt) *next_dt = wait;
        }
    }
    /* Right-stick camera swipe. Converged model from android-open-mapper,
     * PetitPad, cloudphone-gamepad-bridge and TwinBridge:
     * bounded right-side camera rect, radial deadzone + release hysteresis,
     * isotropic power response curve, independent X/Y sensitivity, conditional
     * velocity smoothing, sub-pixel touch coords, smart-lead recenter with
     * immediate new touch + step (no lift gap). Neutral stick lifts cleanly. */
    if (pad.fd >= 0 && cfg.enabled && !tester_active && (cfg.has_look_box || cfg.stick_rr > 0)) {
        float rx = 0, ry = 0;
        if (pad.has_r) {
            rx = raw_axis(pad.rx, pad.rx_min, pad.rx_max);
            ry = raw_axis(pad.ry, pad.ry_min, pad.ry_max);
            if (cfg.stick_r_inv & 1) rx = -rx;
            if (cfg.stick_r_inv & 2) ry = -ry;
        }
        float mag = sqrtf(rx * rx + ry * ry);
        float dz = (float)cfg.deadzone_pct / 100.0f;
        if (dz < 0.02f) dz = 0.02f;
        if (dz > 0.5f) dz = 0.5f;
        float dz_off = dz * 0.65f;
        if (dz_off < 0.01f) dz_off = 0.01f;
        float thresh = look_active ? dz_off : dz;
        if (mag > thresh) {
            float dirx = rx / mag, diry = ry / mag;
            long dt = look_active ? now - look_last : 8;
            if (dt < 1) dt = 1;
            if (dt > 32) dt = 32;
            look_last = now;

            float outer = 0.95f;
            if (outer < dz + 0.05f) outer = dz + 0.05f;
            if (outer > 1.0f) outer = 1.0f;
            float norm = (mag - dz) / (outer - dz);
            if (norm < 0.0f) norm = 0.0f;
            if (norm > 1.0f) norm = 1.0f;
            float curve = powf(norm, (float)cfg.look_curve_pct / 100.0f);

            float sens_x = (float)cfg.look_sens_x / 100.0f;
            float sens_y = (float)cfg.look_sens_y / 100.0f;
            float cx, cy;
            dir_to_canon(dirx * curve * sens_x, diry * curve * sens_y, &cx, &cy);
            float speed = cfg.pointer_speed > 0 ? (float)cfg.pointer_speed : 1400.0f;
            float target_dx = cx * speed * (float)dt / 1000.0f;
            float target_dy = cy * speed * (float)dt / 1000.0f;

            /* Conditional velocity smoothing: blend only when heading is similar
             * and speed isn't dropping sharply; direct target on turns/slowdowns. */
            float oldMag = sqrtf(look_sdx * look_sdx + look_sdy * look_sdy);
            float newMag = sqrtf(target_dx * target_dx + target_dy * target_dy);
            float alpha = 0.0f;   /* old weight */
            if (look_active && oldMag > 0.0001f && newMag > 0.0001f &&
                (look_sdx * target_dx + look_sdy * target_dy) > 0.5f * oldMag * newMag &&
                newMag >= 0.6f * oldMag) {
                alpha = powf(0.20f, (float)dt / 8.0f);
            }
            look_sdx = alpha * look_sdx + (1.0f - alpha) * target_dx;
            look_sdy = alpha * look_sdy + (1.0f - alpha) * target_dy;

            if (!look_active) {
                look_active = 1;
                look_slot = SLOT_R;
                float sx, sy;
                camera_start_point(dirx, diry, &sx, &sy);
                look_x = sx; look_y = sy;
                slot_press_f(look_slot, look_x, look_y);
            }

            float bx1, by1, bx2, by2;
            camera_bounds_canon(&bx1, &by1, &bx2, &by2);
            float nx = look_x + look_sdx, ny = look_y + look_sdy;
            if (nx < bx1 || nx > bx2 || ny < by1 || ny > by2) {
                /* Recenter: lift, new touch at smart-lead start, apply this tick's
                 * step immediately (cloudphone-gamepad-bridge pattern). */
                float sx, sy;
                camera_start_point(dirx, diry, &sx, &sy);
                slot_release(look_slot);
                slot_press_f(look_slot, sx, sy);
                look_x = sx; look_y = sy;
                nx = look_x + look_sdx; ny = look_y + look_sdy;
                if (nx < bx1) nx = bx1;
                if (nx > bx2) nx = bx2;
                if (ny < by1) ny = by1;
                if (ny > by2) ny = by2;
            }
            look_x = nx; look_y = ny;
            slot_move_f(look_slot, look_x, look_y);
            *next_dt = 8;
        } else if (look_active) {
            slot_release(look_slot);
            look_active = 0;
            look_sdx = look_sdy = 0.0f;
            look_last = 0;
        }
    } else if (look_active) {
        slot_release(look_slot);
        look_active = 0;
        look_sdx = look_sdy = 0.0f;
        look_last = 0;
    }

    /* pointer-mode motion: only sticks that are NOT mapped to a joystick widget */
    if (pad.fd >= 0 && cfg.enabled && !tester_active) {
        float px = 0, py = 0;
        if (cfg.stick_lr <= 0) {
            px += norm_axis(pad.sx, pad.ax_min, pad.ax_max);
            py += norm_axis(pad.sy, pad.ay_min, pad.ay_max);
        }
        if (cfg.stick_rr <= 0 && pad.has_r) {
            px += rnorm_x(pad.rx, pad.rx_min, pad.rx_max);
            py += rnorm_y(pad.ry, pad.ry_min, pad.ry_max);
        }
        if (px > 1.0f) px = 1.0f; if (px < -1.0f) px = -1.0f;
        if (py > 1.0f) py = 1.0f; if (py < -1.0f) py = -1.0f;
        { float cx, cy; dir_to_canon(px, py, &cx, &cy); px = cx; py = cy; }
        int dx = 0, dy = 0;
        if (px || py) {
            long dt = 8;
            float vx = px * cfg.pointer_speed * dt / 1000.0f;
            float vy = py * cfg.pointer_speed * dt / 1000.0f;
            if (vx > -1 && vx < 1 && vx) vx = vx > 0 ? 1 : -1;
            if (vy > -1 && vy < 1 && vy) vy = vy > 0 ? 1 : -1;
            dx += (int)vx; dy += (int)vy;
            *next_dt = 8;
        }
        if (pad.hx || pad.hy) {
            dx += pad.hx * (cfg.pointer_speed / 3 * 8 / 1000 + 1);
            dy += pad.hy * (cfg.pointer_speed / 3 * 8 / 1000 + 1);
            *next_dt = 8;
        }
        if (dx || dy) {
            ptr_x = clampx(ptr_x + dx);
            ptr_y = clampy(ptr_y + dy);
            if (hold_btn >= 0) touch_move(ptr_x, ptr_y);
            status_dirty = 1;
        }
    }
}

static void write_status(void) {
    char tmp[768];
    float lx = 0, ly = 0, rx = 0, ry = 0;
    if (pad.fd >= 0) {
        lx = norm_axis(pad.sx, pad.ax_min, pad.ax_max);
        ly = norm_axis(pad.sy, pad.ay_min, pad.ay_max);
        if (pad.has_r) {
            rx = rnorm_x(pad.rx, pad.rx_min, pad.rx_max);
            ry = rnorm_y(pad.ry, pad.ry_min, pad.ry_max);
        }
    }
    int n = snprintf(tmp, sizeof(tmp),
        "running=%d\nenabled=%d\ngamepad=%s\npointer_x=%d\npointer_y=%d\ntouching=%d\nstick_x=%d\nstick_y=%d\nstick_rx=%d\nstick_ry=%d\nlstick=%.3f,%.3f\nrstick=%.3f,%.3f\nbtn_mask=%x\ntester=%d\npid=%d\n",
        daemon_running, cfg.enabled, pad.fd >= 0 ? pad.name : "", ptr_x, ptr_y, any_slot_down(),
        pad.sx, pad.sy, pad.rx, pad.ry, lx, ly, rx, ry, btn_state, tester_active, (int)getpid());
    /* keep the status files open: no open/close on the hot path */
    static int status_fd = -1, mirror_fd = -1;
    if (status_fd < 0) status_fd = open(STATUS_PATH, O_WRONLY | O_CREAT, 0644);
    if (status_fd >= 0) {
        lseek(status_fd, 0, SEEK_SET);
        if (write(status_fd, tmp, n) > 0) ftruncate(status_fd, n);
    }
    if (mirror_fd < 0) {
        mkdir(MIRROR_DIR, 0755);
        chmod(MIRROR_DIR, 0755);
        mirror_fd = open(MIRROR_STATUS, O_WRONLY | O_CREAT, 0644);
        if (mirror_fd >= 0) chmod(MIRROR_STATUS, 0644);
    }
    if (mirror_fd >= 0) {
        lseek(mirror_fd, 0, SEEK_SET);
        if (write(mirror_fd, tmp, n) > 0) ftruncate(mirror_fd, n);
    }
    status_dirty = 0;
}

static volatile sig_atomic_t quit = 0, want_reload = 0, want_test_tap = 0;
static void on_term(int sig) { (void)sig; quit = 1; }
static void on_hup(int sig) { (void)sig; want_reload = 1; }
static void on_usr1(int sig) { (void)sig; want_test_tap = 1; }

int main(int argc, char **argv) {
    (void)argc; (void)argv;
    mkdir(CFG_DIR, 0755);
    mkdir(MIRROR_DIR, 0755);
    chmod(MIRROR_DIR, 0755);
    config_load();
    ptr_x = cfg.pointer_x; ptr_y = cfg.pointer_y;

    signal(SIGTERM, on_term);
    signal(SIGINT, on_term);
    signal(SIGHUP, on_hup);
    signal(SIGUSR1, on_usr1);

    if (uinput_create() < 0) return 1;
    /* latency: run real-time and lock pages so a wakeup is not delayed by the scheduler or a fault */
    {
        struct sched_param sp;
        memset(&sp, 0, sizeof(sp));
        sp.sched_priority = 20;
        if (sched_setscheduler(0, SCHED_FIFO, &sp) < 0)
            fprintf(stderr, "padtouch: sched_setscheduler: %s\n", strerror(errno));
        if (mlockall(MCL_CURRENT | MCL_FUTURE) < 0)
            fprintf(stderr, "padtouch: mlockall: %s\n", strerror(errno));
    }
    fprintf(stderr, "padtouch: started (pid %d), screen %dx%d\n", (int)getpid(), cfg.screen_x, cfg.screen_y);

    long last_scan = 0, last_status = 0, last_tester = 0;
    while (!quit) {
        if (now_ms() - last_tester >= 150) {
            last_tester = now_ms();
            FILE *rf = fopen(CFG_DIR "/rotation", "r");
            if (rf) {
                int r;
                if (fscanf(rf, "%d", &r) == 1 && r >= 0 && r <= 3 && r != disp_rot) {
                    disp_rot = r;
                    status_dirty = 1;
                }
                fclose(rf);
            }
            int was = tester_active;
            tester_active = (access(CFG_DIR "/tester", F_OK) == 0);
            if (tester_active && !was) {
                release_everything();
                status_dirty = 1;
                fprintf(stderr, "padtouch: tester mode on (touch injection paused)\n");
            } else if (!tester_active && was) {
                status_dirty = 1;
                fprintf(stderr, "padtouch: tester mode off\n");
            }
        }
        if (want_reload) {
            want_reload = 0;
            release_everything();
            config_load();
            ptr_x = cfg.pointer_x; ptr_y = cfg.pointer_y;
            fprintf(stderr, "padtouch: config reloaded\n");
            last_scan = 0;
            status_dirty = 1;
        }
        long now = now_ms();
        if (need_scan || (now - last_scan) > 750) {
            last_scan = now;
            if (pad.fd < 0) pad_scan();
            else {
                /* evdev fds do not report HUP on unplug; ioctl fails with ENODEV */
                int ver = 0;
                if (ioctl(pad.fd, EVIOCGVERSION, &ver) < 0) pad_close();
            }
        }

        if (!cfg.enabled) release_everything();
        if (want_test_tap) {
            want_test_tap = 0;
            if (cfg.enabled && !tester_active && !touch_down && !swipe.active) {
                touch_press(ptr_x, ptr_y);
                release_at = now_ms() + cfg.tap_ms;
                status_dirty = 1;
            }
        }
        long dt = 100;
        tick(now, &dt);
        if (dt > 100) dt = 100;

        struct pollfd pfd[2];
        int nf = 0;
        if (pad.fd >= 0) { pfd[nf].fd = pad.fd; pfd[nf].events = POLLIN; nf++; }
        int r = poll(pfd, nf, (int)dt);
        if (r > 0 && pad.fd >= 0 && (pfd[0].revents & POLLIN)) {
            struct input_event evs[64];
            ssize_t n = read(pad.fd, evs, sizeof(evs));
            if (n < 0 && errno != EAGAIN) { pad_close(); }
            else if (n > 0) {
                for (ssize_t i = 0; i < n / (ssize_t)sizeof(struct input_event); i++)
                    handle_event(&evs[i]);
            }
        } else if (nf == 0) {
            usleep(dt * 1000);
        }
        if (now - last_status >= 15 && status_dirty) {
            last_status = now;
            write_status();
        }
    }
    daemon_running = 0;
    write_status();
    release_everything();
    if (ufd >= 0) { ioctl(ufd, UI_DEV_DESTROY); close(ufd); }
    if (pad.fd >= 0) close(pad.fd);
    fprintf(stderr, "padtouch: exiting\n");
    return 0;
}
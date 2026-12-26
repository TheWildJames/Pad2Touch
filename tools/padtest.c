/* padtest: create a uinput virtual gamepad and replay scripted events.
 * Test helper for padtouch when no physical gamepad is attached to the phone.
 *
 * Usage: padtest <cmd> [<cmd>...]
 *   key <CODE|name> <ms>    press, hold ms, release
 *   stick <x> <y> <ms>      set left stick (-32768..32767), hold ms, leave set
 *   rstick <x> <y> <ms>     set right stick (ABS_RX/ABS_RY), hold ms, leave set
 *   hat <x> <y> <ms>        set dpad hat (-1/0/1), hold ms, leave set
 *   wait <ms>
 *   stay <ms>               keep device alive (no input)
 */
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

static int fd;

static void emit(int type, int code, int value) {
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = type; ev.code = code; ev.value = value;
    write(fd, &ev, sizeof(ev));
    if (type != EV_SYN) emit(EV_SYN, SYN_REPORT, 0);
}

static int code_of(const char *s) {
    if (!strcmp(s, "a")) return BTN_SOUTH;
    if (!strcmp(s, "b")) return BTN_EAST;
    if (!strcmp(s, "x")) return BTN_NORTH;
    if (!strcmp(s, "y")) return BTN_WEST;
    if (!strcmp(s, "l1")) return BTN_TL;
    if (!strcmp(s, "r1")) return BTN_TR;
    if (!strcmp(s, "l2")) return BTN_TL2;
    if (!strcmp(s, "r2")) return BTN_TR2;
    if (!strcmp(s, "select")) return BTN_SELECT;
    if (!strcmp(s, "start")) return BTN_START;
    if (!strcmp(s, "up")) return BTN_DPAD_UP;
    if (!strcmp(s, "down")) return BTN_DPAD_DOWN;
    if (!strcmp(s, "left")) return BTN_DPAD_LEFT;
    if (!strcmp(s, "right")) return BTN_DPAD_RIGHT;
    return atoi(s);
}

int main(int argc, char **argv) {
    fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) { perror("open /dev/uinput"); return 1; }
    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    ioctl(fd, UI_SET_EVBIT, EV_ABS);
    ioctl(fd, UI_SET_EVBIT, EV_SYN);
    ioctl(fd, UI_SET_KEYBIT, BTN_SOUTH);
    ioctl(fd, UI_SET_KEYBIT, BTN_EAST);
    ioctl(fd, UI_SET_KEYBIT, BTN_NORTH);
    ioctl(fd, UI_SET_KEYBIT, BTN_WEST);
    ioctl(fd, UI_SET_KEYBIT, BTN_TL);
    ioctl(fd, UI_SET_KEYBIT, BTN_TR);
    ioctl(fd, UI_SET_KEYBIT, BTN_TL2);
    ioctl(fd, UI_SET_KEYBIT, BTN_TR2);
    ioctl(fd, UI_SET_KEYBIT, BTN_SELECT);
    ioctl(fd, UI_SET_KEYBIT, BTN_START);
    ioctl(fd, UI_SET_KEYBIT, BTN_DPAD_UP);
    ioctl(fd, UI_SET_KEYBIT, BTN_DPAD_DOWN);
    ioctl(fd, UI_SET_KEYBIT, BTN_DPAD_LEFT);
    ioctl(fd, UI_SET_KEYBIT, BTN_DPAD_RIGHT);
    ioctl(fd, UI_SET_ABSBIT, ABS_X);
    ioctl(fd, UI_SET_ABSBIT, ABS_Y);
    ioctl(fd, UI_SET_ABSBIT, ABS_RX);
    ioctl(fd, UI_SET_ABSBIT, ABS_RY);
    ioctl(fd, UI_SET_ABSBIT, ABS_HAT0X);
    ioctl(fd, UI_SET_ABSBIT, ABS_HAT0Y);

    struct uinput_abs_setup a;
    memset(&a, 0, sizeof(a));
    a.code = ABS_X; a.absinfo.minimum = -32768; a.absinfo.maximum = 32767; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_Y; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_RX; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_RY; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_HAT0X; a.absinfo.minimum = -1; a.absinfo.maximum = 1; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_HAT0Y; ioctl(fd, UI_ABS_SETUP, &a);

    struct uinput_setup us;
    memset(&us, 0, sizeof(us));
    strcpy(us.name, "padtest virtual pad");
    us.id.bustype = BUS_USB; us.id.vendor = 0x1111; us.id.product = 0x2222;
    ioctl(fd, UI_DEV_SETUP, &us);
    if (ioctl(fd, UI_DEV_CREATE) < 0) { perror("UI_DEV_CREATE"); return 1; }
    usleep(400000);

    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "key") && i + 2 < argc) {
            int c = code_of(argv[i + 1]);
            int ms = atoi(argv[i + 2]);
            emit(EV_KEY, c, 1); usleep(ms * 1000); emit(EV_KEY, c, 0);
            i += 2;
        } else if (!strcmp(argv[i], "down") && i + 1 < argc) {
            emit(EV_KEY, code_of(argv[i + 1]), 1);
            i += 1;
        } else if (!strcmp(argv[i], "up") && i + 1 < argc) {
            emit(EV_KEY, code_of(argv[i + 1]), 0);
            i += 1;
        } else if (!strcmp(argv[i], "stick") && i + 3 < argc) {
            emit(EV_ABS, ABS_X, atoi(argv[i + 1]));
            emit(EV_ABS, ABS_Y, atoi(argv[i + 2]));
            usleep(atoi(argv[i + 3]) * 1000);
            i += 3;
        } else if (!strcmp(argv[i], "rstick") && i + 3 < argc) {
            emit(EV_ABS, ABS_RX, atoi(argv[i + 1]));
            emit(EV_ABS, ABS_RY, atoi(argv[i + 2]));
            usleep(atoi(argv[i + 3]) * 1000);
            i += 3;
        } else if (!strcmp(argv[i], "hat") && i + 3 < argc) {
            emit(EV_ABS, ABS_HAT0X, atoi(argv[i + 1]));
            emit(EV_ABS, ABS_HAT0Y, atoi(argv[i + 2]));
            usleep(atoi(argv[i + 3]) * 1000);
            i += 3;
        } else if (!strcmp(argv[i], "wait") && i + 1 < argc) {
            usleep(atoi(argv[i + 1]) * 1000);
            i += 1;
        } else if (!strcmp(argv[i], "stay") && i + 1 < argc) {
            usleep(atoi(argv[i + 1]) * 1000);
            i += 1;
        }
    }
    usleep(200000);
    ioctl(fd, UI_DEV_DESTROY);
    close(fd);
    return 0;
}

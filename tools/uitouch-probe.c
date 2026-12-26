/* uitouch-probe: create a uinput virtual touchscreen and tap once.
 * Verifies Android InputReader accepts a uinput touch device.
 * Build: aarch64-linux-android29-clang -O2 -o uitouch-probe uitouch-probe.c
 */
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>

static int fd;

static void emit(int type, int code, int value) {
    struct input_event ev = {0};
    ev.type = type; ev.code = code; ev.value = value;
    write(fd, &ev, sizeof(ev));
}

int main(int argc, char **argv) {
    int x = argc > 1 ? atoi(argv[1]) : 540;
    int y = argc > 2 ? atoi(argv[2]) : 1200;
    fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) { perror("open /dev/uinput"); return 1; }
    ioctl(fd, UI_SET_EVBIT, EV_ABS);
    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    ioctl(fd, UI_SET_EVBIT, EV_SYN);
    ioctl(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_SLOT);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_TRACKING_ID);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_X);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_POSITION_Y);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_TOUCH_MAJOR);
    ioctl(fd, UI_SET_ABSBIT, ABS_MT_PRESSURE);
    ioctl(fd, UI_SET_KEYBIT, BTN_TOUCH);

    struct uinput_abs_setup a;
    memset(&a, 0, sizeof(a));
    a.code = ABS_MT_SLOT; a.absinfo.maximum = 9; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_TRACKING_ID; a.absinfo.maximum = 65535; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_POSITION_X; a.absinfo.maximum = 1079; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_POSITION_Y; a.absinfo.maximum = 2399; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_TOUCH_MAJOR; a.absinfo.maximum = 10; ioctl(fd, UI_ABS_SETUP, &a);
    a.code = ABS_MT_PRESSURE; a.absinfo.maximum = 255; ioctl(fd, UI_ABS_SETUP, &a);

    struct uinput_setup us;
    memset(&us, 0, sizeof(us));
    strcpy(us.name, "padtouch-probe");
    us.id.bustype = BUS_USB; us.id.vendor = 0x1; us.id.product = 0x1;
    ioctl(fd, UI_DEV_SETUP, &us);
    if (ioctl(fd, UI_DEV_CREATE) < 0) { perror("UI_DEV_CREATE"); return 1; }
    sleep(1);

    emit(EV_ABS, ABS_MT_SLOT, 0);
    emit(EV_ABS, ABS_MT_TRACKING_ID, 1);
    emit(EV_ABS, ABS_MT_POSITION_X, x);
    emit(EV_ABS, ABS_MT_POSITION_Y, y);
    emit(EV_ABS, ABS_MT_TOUCH_MAJOR, 5);
    emit(EV_ABS, ABS_MT_PRESSURE, 100);
    emit(EV_KEY, BTN_TOUCH, 1);
    emit(EV_SYN, SYN_REPORT, 0);
    usleep(80000);
    emit(EV_ABS, ABS_MT_TRACKING_ID, -1);
    emit(EV_KEY, BTN_TOUCH, 0);
    emit(EV_SYN, SYN_REPORT, 0);
    usleep(200000);
    if (argc > 3) { printf("holding device 8s\n"); fflush(stdout); sleep(8); }
    ioctl(fd, UI_DEV_DESTROY);
    close(fd);
    printf("tapped %d,%d\n", x, y);
    return 0;
}

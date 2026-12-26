/* absprobe: dump evdev absinfo (min/max/value) for every ABS code on a node. */
#include <fcntl.h>
#include <linux/input.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

int main(int argc, char **argv) {
    const char *path = argc > 1 ? argv[1] : "/dev/padtouch-ev6";
    int fd = open(path, O_RDONLY | O_NONBLOCK);
    if (fd < 0) { perror("open"); return 1; }
    for (int c = 0; c < ABS_MAX; c++) {
        struct input_absinfo ai;
        memset(&ai, 0, sizeof(ai));
        if (ioctl(fd, EVIOCGABS(c), &ai) == 0 && (ai.maximum != 0 || ai.minimum != 0)) {
            printf("ABS code %d: min=%d max=%d value=%d fuzz=%d flat=%d\n",
                   c, ai.minimum, ai.maximum, ai.value, ai.fuzz, ai.flat);
        }
    }
    close(fd);
    return 0;
}

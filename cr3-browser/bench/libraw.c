#include <libraw/libraw.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <sys/resource.h>

static double now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000. + t.tv_nsec / 1e6;
}

static void check(int code) {
    if (code) {
        fprintf(stderr, "%s\n", libraw_strerror(code));
        exit(1);
    }
}

int main(int argc, char **argv) {
    if (argc != 3) return 2;
    double start = now();
    libraw_data_t *raw = libraw_init(0);
    if (!raw) return 1;
    check(libraw_open_file(raw, argv[2]));
    check(libraw_unpack(raw));
    int width = raw->sizes.raw_width, height = raw->sizes.raw_height;
    libraw_processed_image_t *image = NULL;
    if (!strcmp(argv[1], "rgb")) {
        raw->params.output_bps = 16;
        raw->params.user_qual = 0;
        raw->params.use_camera_wb = 1;
        raw->params.no_auto_bright = 1;
        raw->params.gamm[0] = raw->params.gamm[1] = 1;
        check(libraw_dcraw_process(raw));
        int code;
        image = libraw_dcraw_make_mem_image(raw, &code);
        check(code);
        if (!image || image->bits != 16 || image->colors != 3) return 1;
        width = image->width;
        height = image->height;
    }
    double elapsed = now() - start;
    struct rusage usage;
    getrusage(RUSAGE_SELF, &usage);
    printf("%s %s %dx%d %.1f %.1f\n", libraw_version(), argv[1], width, height,
           elapsed, usage.ru_maxrss / 1024.);
    if (image) libraw_dcraw_clear_mem(image);
    libraw_close(raw);
}

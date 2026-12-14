/*
 * Executes the production BufferQueue swap-interval poke from swap_interval_no_egl.c.
 *
 * The bug this pins: the function compared ANativeWindow::common.version, which is the *platform's*
 * sizeof(ANativeWindow), for equality with the launcher's local prefix copy. The real struct grew
 * with every Android release, so from Android 10 on every window was rejected and the
 * "unlock the frame rate / FORCE_VSYNC" policy silently did nothing - the frame rate stayed at the
 * BufferQueue's vsync interval. The check must accept a larger (newer) struct and reject only one
 * too small to contain setSwapInterval.
 */
#include <android/native_window.h>
#include <assert.h>
#include <stdio.h>
#include <stdarg.h>
#include <string.h>

#include "ctxbridges/swap_interval_no_egl.c"

int __android_log_print(int priority, const char *tag, const char *fmt, ...) {
    (void) priority; (void) tag; (void) fmt;
    return 0;
}

static int calls;
static int last_interval;

static int record_swap_interval(struct ANativeWindow *window, int interval) {
    assert(window != NULL);
    calls++;
    last_interval = interval;
    return 0;
}

/* Not const-qualified as a whole: the probe edits common.version/common.magic between cases. */
static struct ANativeWindow_real window = {
        .common = { .magic = 0, .version = 0, .reserved = {0}, .incRef = 0, .decRef = 0 },
        .flags = 0,
        .minSwapInterval = 0,
        .maxSwapInterval = 1,
        .xdpi = 0.0f,
        .ydpi = 0.0f,
        .oem = {0},
        .setSwapInterval = record_swap_interval,
};

static void reset(int version) {
    window.common.magic = ANDROID_NATIVE_WINDOW_MAGIC;
    window.common.version = version;
    calls = 0;
    last_interval = -1;
}

int main(void) {
    struct ANativeWindow *as_window = (struct ANativeWindow *) &window;

    /* A modern platform: sizeof(ANativeWindow) is far larger than this prefix copy. Must work. */
    reset(4096);
    setNativeWindowSwapIntervalForced(as_window, 0);
    assert(calls == 1);
    assert(last_interval == 0);

    /* FORCE_VSYNC pins the interval to 1 through the same path. */
    reset(4096);
    setNativeWindowSwapIntervalForced(as_window, 1);
    assert(calls == 1);
    assert(last_interval == 1);

    /* Older-but-compatible struct: exactly the size needed is accepted. */
    reset((int) (offsetof(struct ANativeWindow_real, setSwapInterval)
                 + sizeof(window.setSwapInterval)));
    setNativeWindowSwapIntervalForced(as_window, 0);
    assert(calls == 1);

    /* Too small to contain setSwapInterval: must be refused, not read out of bounds. */
    reset(8);
    setNativeWindowSwapIntervalForced(as_window, 0);
    assert(calls == 0);

    /* Not an ANativeWindow at all. */
    reset(4096);
    window.common.magic = 0x12345678;
    setNativeWindowSwapIntervalForced(as_window, 0);
    assert(calls == 0);

    /* A released/absent surface is tolerated. */
    reset(4096);
    setNativeWindowSwapIntervalForced(NULL, 0);
    assert(calls == 0);

    /* The zink-only entry point stays gated by POJAV_VSYNC_IN_ZINK and otherwise reuses the same poke. */
    reset(4096);
    unsetenv("POJAV_VSYNC_IN_ZINK");
    setNativeWindowSwapInterval(as_window, 0);
    assert(calls == 0);
    setenv("POJAV_VSYNC_IN_ZINK", "1", 1);
    setNativeWindowSwapInterval(as_window, 0);
    assert(calls == 1);
    assert(last_interval == 0);

    printf("swap interval probe: ok\n");
    return 0;
}

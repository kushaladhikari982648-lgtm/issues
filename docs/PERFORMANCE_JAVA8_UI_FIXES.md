# FPS, Java 8 runtime and launcher-UI fixes

Source + tests only. **No APK was released in this round and no phone was used.** Everything below is
derived from reading the production code and executing the parts that can run on a desktop
(`python3 -m unittest discover -s tests` plus the native probes).

## 1. Frame rate: the BufferQueue swap interval was never actually set

`ctxbridges/swap_interval_no_egl.c` is the one place every renderer backend (LTW, RustGL, GL4ES, Zink)
shares for the "uncapped FPS when Force V-Sync is off" policy. It pokes `ANativeWindow::setSwapInterval`
directly, because some drivers clamp `eglSwapInterval(0)` while the BufferQueue itself stays
vsync-locked - the reported "FPS is capped on this device" case.

It validated the window with:

```c
if (nativeWindowReal->common.version != sizeof(struct ANativeWindow_real)) { ... return; }
```

`common.version` is the **platform's** `sizeof(ANativeWindow)`, not the size of the launcher's local
prefix copy. The real struct grows with every Android release, so the two are never equal on a modern
device: every real window was rejected with a warning, the poke did nothing, and the frame-rate unlock
existed only on paper. It is now a minimum-size check - accept any window large enough to contain
`setSwapInterval`, reject anything older - and a `NULL` surface is tolerated:

```c
size_t needed = offsetof(struct ANativeWindow_real, setSwapInterval) + sizeof(window->setSwapInterval);
return (size_t) window->common.version >= needed;
```

`tests/native/swap_interval_probe.c` compiles the production file and drives it with a fake window: a
modern size is poked for both interval 0 and interval 1, an exactly-minimal size is accepted, a too-old
struct and a wrong magic are refused, and the `POJAV_VSYNC_IN_ZINK` gate on
`setNativeWindowSwapInterval` still holds.

## 2. Frame rate / picture: the resolution scale could only change by restarting

`MinecraftGLSurface.refreshSize()` sized the game's buffer from `AllStaticSettings.scaleFactor`, which
is a **snapshot** captured when that class is first touched - and the settings screen touches it (it
reads the notch size) before the resolution slider is moved. The launch arguments, however, are built
from `AllSettings.resolutionRatio` read at launch time (`-Dglfwstub.windowWidth/Height`).

Results of the mismatch, depending on the order of events:

* the game rendered at the new ratio into a buffer sized with the old one, so the compositor scaled
  every frame instead of the game rendering fewer pixels (the resolution slider silently not doing
  anything for performance, and a blurrier picture);
* touch coordinates (which also read the static) mapped to a different resolution than the surface.

`refreshSize()` now reads the saved setting through a `resolutionScaleFactor()` helper and writes the
static copy back, so the buffer, the touch mapping and the launch-time window size agree. The settings
slider also updates the static copy immediately.

## 3. UI: Force V-Sync was hidden, but still applied

`VideoSettingsFragment.computeVisibility()` showed the **Force V-Sync** row only while "Use SurfaceView"
was enabled. The setting itself is not conditional: `JREUtils.setJavaEnv()` writes `FORCE_VSYNC` from it
on every launch, whatever the surface type. A player who enabled it once on the SurfaceView path and
then switched back could neither see nor turn off a switch that pins every frame to the panel's V-Sync
rate - a self-inflicted 60 (or 30) FPS cap with no visible cause. The row is now always visible.

## 4. UI: the game-menu FPS label could stay on "FPS: 0"

`GameMenuViewWrapper` only rewrites the label when the value changes (`lastFpsText`), which is what
keeps the overlay from re-laying-out every tick. The cache survived the overlay view being recreated:
the new `TextView` starts at the layout's `FPS: 0`, and if the frame rate had not changed since the
previous view the update was skipped as "unchanged", leaving a frozen "FPS: 0". The cache is now reset
when a view is created and when the label is hidden, and the newbie-guide tap target is posted to the UI
thread (it could be reached from a background caller).

The memory label is anchored to the FPS label in the layout; with FPS hidden it is now re-anchored to the
menu button, so RelativeLayout no longer reserves the hidden label's margins.

## 5. Java 8 runtime: a failed `unpack200` left a permanently broken runtime

Java 8 is the only bundled runtime whose classes ship packed (`lib/rt.jar.pack`, `lib/charsets.jar.pack`,
...). `MultiRTUtils.unpack200()` ran `libunpack200.so` and **ignored both the exit code and the output**,
then `installRuntimeNamedBinpack()` wrote the version marker anyway. A failed or interrupted unpack
therefore looked like a complete Java 8 install (right `release`, right ABI) until a game needed it, at
which point the JVM died with a missing `rt.jar` / "Could not find or load main class", and no restart
ever retried. Java 17/21/25 have no `.pack` files, which is why only the Java 8 versions were affected.

* `unpack200()` now drains the process output (a full pipe could block it), checks the exit code and the
  produced jar, deletes a partial jar, and throws an `IOException` naming the archive, the exit code and
  the captured output. The version marker is written after it, so a failure keeps the runtime "not
  installed" and the next launcher start re-unpacks it.
* A missing `libunpack200.so` (a trimmed APK) is reported with an actionable message instead of a
  generic log line.
* `MultiRTUtils.read()` reports a Java 8 runtime that still has `.pack` files without their `.jar` as
  unusable, so the launch path cannot select a runtime that cannot start; `UnpackJreTask.isNeedUnpack()`
  repairs it even when the version marker matches (which is the state an earlier build left behind).

## Tests

* `tests/native/swap_interval_probe.c` (new, executed by `tests/test_native_launch_hardening.py`).
* `tests/test_performance_java8_ui_fixes.py` (new, 12 cases): swap-interval validation, the resolution
  scale source, Force V-Sync visibility, the overlay's FPS cache/threading, and the Java 8 unpack
  ordering/verification.
* Whole suite: `Ran 181 tests ... OK (skipped=8)` locally; the skips are the JDK/Android-gated tests CI
  runs.

## Not claimed

No device measurement was taken, so this does not promise a specific frame rate; it removes three states
in which the launcher itself forced a lower one (a dead swap-interval poke, a stale buffer/viewport
scale, a hidden V-Sync switch). The Java 8 change does not repair a runtime that is already broken on a
device by itself - it makes the next launcher start re-unpack it, and makes the failure readable in
`latestlog.txt`.

# Frozen virtual mouse, modded lag, random crashes

Source + tests only. **No APK was released in this round**, and nothing here was device-verified.

## 1. "The cursor is on screen but it does not move" (all devices)

The earlier cursor rounds fixed the *geometry* (the pointer lived in two coordinate spaces and stopped at
56 % of the screen at the 75 % default). This round fixes the three ways the pointer can be drawn and still
refuse to follow the finger.

### a. The finger was routed to the camera, not to the pointer
`MinecraftGLSurface` chose the touch processor from a **cached** grab flag:

```java
return isGrabbing ? mIngameProcessor : mInGUIProcessor;   // before
```

The flag arrives from `CallbackBridge` through a frame callback (`postFrameCallbackDelayed(..., 16)`), and the
choice was only recomputed when the *flag changed*. Two pieces of state describe the mouse - Minecraft's grab
state and the touchpad's visibility - and they can disagree for a frame or, when a notification is missed
(activity recreated while grabbing, a launch that already has the virtual mouse on), much longer. In that
window every movement went to `InGameEventProcessor`, which moves Minecraft's own cursor and **never the drawn
glyph**: a cursor that is visible and frozen.

- New pure rule `TouchRouting.useVirtualMouse(grabbing, displayed)`: **visibility wins**.
- The choice is made per touch (`currentTouchProcessor()`), not only on a grab change, and switching cancels
  pending actions so a held button cannot be left down.
- Routing asks `isPointerVisible()` (what is drawn), not `getDisplayState()` (what is intended). The private
  `touchpadDisplayed()` now uses the same predicate, so a tap clicks at the pointer exactly when it is visible.

### b. A zeroed "Mouse Speed" multiplied every movement to zero
`applyMotionVector()` used `getMouseSpeed().getValue() / 100f` directly. The slider's floor is 25 %, so a 0 can
only come from an old or damaged preference file - and it froze the pointer while keeping it drawn.
`TouchRouting.speedFactor()` now falls back to 100 %.

### c. A lost grab notification hid a pointer that should be visible
`Touchpad.onWindowFocusChanged()` now resynchronises: if the pointer is meant to be shown and the game is not
grabbing, it is shown again. Nothing is ever forced visible while the game owns the mouse.

## 2. Modded lag and the "random crash"

### The default heap stopped growing at 2048 MB
`LauncherPreferences.findBestRAMAllocation` ended with an unconditional `return 2048` for every 64-bit device,
including 8/12/16 GB phones. A Sodium/Iris-style pack with several GB of mods needs more than that for the
client **and** its integrated server (same heap). The result is the classic pair of symptoms: the collector
runs almost continuously (stutter, "the game lags") and a large chunk load throws `OutOfMemoryError` (a crash
with no message, at no particular moment - "it just crashes randomly sometimes").

New `HeapAllocationPolicy` (pure, tested): every tier below 8 GB is **unchanged**, and from 8 GB the default is
a quarter of the device, capped at 4096 MB. The slider ceiling is unchanged in behaviour (device RAM minus
800 MB below 3 GB, minus 1 GB above; 1 GB cap on 32-bit or under 2 GB).

### `Xms` committed the whole heap before the game loaded
Outside Low-End mode `Xms` equals `Xmx`, so the entire allocation is committed and zeroed at JVM startup. When
the saved allocation was larger than what is free right now - the modded case on a phone with other apps in
RAM - Android could kill the process during startup, which reads as a crash that happens "sometimes". The
initial heap is now reduced to what actually fits (leaving a quarter of the free RAM to the OS); `Xmx` remains
the player's ceiling and the heap still grows into it.

### A crash left no report to read
`ErrorActivity.showGameCrash()` already tried to show `jvm_crash_report.log`, but **nothing ever wrote that
file**: the screen only ever showed the exit code. The JVM now writes its own `hs_err` report there
(`-XX:ErrorFile`), and `-XX:OnOutOfMemoryError` prints a plain-language "OUT OF MEMORY ... raise the memory
allocation or lower the render distance" line into the log the crash screen shows. A user-supplied
`-XX:ErrorFile` / `-XX:OnOutOfMemoryError` still wins.

## Tests

- `tests/test_cursor_geometry.py` (17): routing rule, per-touch dispatch, visible-vs-intended predicate, the
  zero-speed guard, the focus resync, and the CI wiring.
- `tests/test_refresh_rate_and_performance.py` (+3): the heap tiers, that no hard-coded table is left, and the
  crash-report arguments.
- `tests/java/TouchRoutingTest.java` and `tests/java/HeapAllocationPolicyTest.java`: compiled and run by
  CompatibilityChecks (this sandbox has no JDK, so the same arithmetic was mirrored in Python first - that is
  how the `toGameCoordinate(1080, 2160, 2) = 2159` mistake was caught earlier).
- Whole suite: `Ran 146 tests ... OK (skipped=8)`.

## Not claimed

- No phone was used: the frozen-pointer fix removes states in which movement provably cannot reach the drawn
  pointer, but it is not confirmed against the reporter's device.
- Chunk loading speed was **not** addressed directly. The heap and startup fixes remove memory-pressure stalls
  during chunk generation, but no measurement was taken.
- The crash fix explains and reports two failure modes (heap pressure, startup commit). It does **not** prove
  that every reported crash is a JVM one: a native `SIGSEGV` still needs its `hs_err`/`latestlog` to diagnose,
  which is exactly what the new report makes possible.

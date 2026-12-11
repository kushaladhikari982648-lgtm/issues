# Diagnosing a launch that stops advancing

A launch that never reaches the title screen used to be undiagnosable: the log simply ended, and nothing recorded
which thread stopped or where. Two things in this tree now make that observable, and one of them fixes a Fabric
freeze that has shipped in every build so far.

## Reading a stall dump

When neither the UI thread nor the game's log output has moved for 90 seconds, the launcher writes a thread dump
into `latestlog.txt` (the same file the crash screen already shows). Up to three dumps are taken per stall, at
least two minutes apart, because a resumed game must not be reported as hanging.

```
--------- STALL DETECTED: no progress for 97 seconds
Info: thread dump 1 of at most 3 (48 threads). The stack that matters is usually the one whose frames are in
the game or renderer rather than a JVM internal; the top of the log shows where the game itself stopped printing.
"main" RUNNABLE
    at net.minecraft.client.main.Main.main(Main.java:234)
    ...
"Render thread" WAITING
    at ...
--------- STALL DUMP END
```

The threads whose names look like the main, render or GLFW thread are printed first: those explain a hang that
stops the window updating. A `WAITING` render thread with a lock in its frame names the thread that never
released it; look for the other thread whose stack holds the same lock.

Rules, in `StallDetector.java` (tested on a plain JVM, no device needed):

| Rule | Value |
| --- | --- |
| No-progress threshold | 90 s |
| Minimum gap between dumps of one stall | 120 s |
| Dumps per stall | 3 |
| Progress signals | the main looper running a posted message, or a line written to the log |

A launch that has never shown *any* progress is not treated as stalled: downloading, unpacking a runtime and the
JVM loading its first classes all take time, and that is the caller's timeout, not a hang.

## Fabric profiles: the "preparing JARs" freeze

Fabric Loader caches prepared jars in `<game dir>/.fabric` and prepares them on first launch. Players report a
freeze on every Fabric version up to and including 1.21.11 — the client starts and then never reaches its window,
with nothing in the log after the loader's first lines — and clearing `.fabric` is the usual fix.

`FabricCacheRepair.java` does that automatically, without touching anything the player would miss:

* the cache is cleared only when a marker file (`.fabric/zalith-cache-stamp`) records a different Fabric Loader
  version or Minecraft version than the launch is using;
* a current cache costs one small read and nothing else, so a normal launch never deletes a working cache;
* only `.fabric` is ever deleted — never `mods`, `saves` or `options.txt`;
* a partial delete does not write the marker, so the next launch retries instead of trusting a half-cleared cache.

It applies to any Fabric profile; nothing about it is specific to 1.21.11.

## The game log can no longer go silently dead

`stdio_is.c` keeps one descriptor open for `latestlog.txt`. If that file is removed or replaced while the game
runs, the descriptor points at an inode nothing links to: every later `write()` succeeds, and the rest of the
session never reaches the file. The logger now remembers the path and reopens it (`O_APPEND`, never `O_TRUNC`)
when the link breaks. `tests/native/log_reopen_probe.c` reproduces the failure mode and asserts the recovery.

## Frame limiter

`glfwWaitEventsTimeout` ends each frame by sleeping for the remaining time, re-measuring the deadline after every
sleep because `Thread.sleep` can overshoot a timer tick. Only a sub-millisecond remainder is spent yielding. The
previous version ended every frame with a fixed ~2 ms of `Thread.yield()`, which costs about a tenth of a core at
60 FPS — taken from the game thread and the audio thread for no scheduling benefit.

## The first real device log changed the diagnosis

A 32-bit report (Redmi Note 5 Pro, armeabi-v7a, Internal-21, 800 MB) **reached the title-screen code path**:
`Environment: PROD`, `Setting user`, then the authlib 401 that every offline account produces. So on that device
1.21.11 Fabric does bootstrap. The report to investigate is not "stuck at vanilla bootstrap".

What that log did show, and what is now fixed:

* **The heap was bounded by RAM but not by address space** (`93c2520`). `-Xmx800M` against a 967 MB largest free
  block leaves ~167 MB for metaspace (the game plus 135 mods), the code cache, thread stacks, LWJGL and driver
  buffers. `getMaxContinuousAddressSpaceSize()` measured this and only logged it. It is now enforced for 32-bit
  processes, without the blocking dialog an earlier revision was removed for.
* **Sodium was loadable on armeabi-v7a**, with `exordium`, `vmp` and 135 mods, at 2160x1080 (the full 6-inch
  screen at 1080-class pixels, not a scaled-down buffer). `dynamic_fps`, `exordium` and `vmp` all cut frame rate
  under load, which reads as "the game stops".

## What these changes do not establish

Nothing here is a device test. The Fabric cache repair addresses a widely reported freeze, but the report that
reached this repository had already booted, so it was not that freeze. If a stall still happens, the dump above
says which thread is stuck, which is what the next fix needs.

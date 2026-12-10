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

## What these changes do not establish

Nothing here is a device test. The Fabric cache repair addresses a freeze that is widely reported with that cause,
but it is not proven to be the cause of the specific 1.21.11 report on the reporter's device. If the stall
persists, the dump above now says which thread is stuck, which is what the next fix needs.

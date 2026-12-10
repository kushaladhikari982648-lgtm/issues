package com.movtery.zalithlauncher.launch;

import java.util.ArrayList;
import java.util.List;

/**
 * Decides when a launch has stopped making progress, so the launcher can write a thread dump into the game log.
 *
 * <p>A hang is invisible today: when the client stops advancing after "loading terrain" or after the loader's
 * first lines, the log simply ends, and nothing records which thread stopped or where. The JVM cannot be
 * interrupted for a dump once it is wedged, so the only way to see the stacks is to take them from outside the
 * stalled thread, which is what this decides the timing for.
 *
 * <p>Pure arithmetic and state, with no Android or timing dependency of its own: callers pass the current time
 * in, which makes every rule testable without a device or a sleeping test.
 */
public final class StallDetector {
    /** No progress for this long starts looking like a stall. */
    public static final long STALL_THRESHOLD_MS = 90_000L;
    /** Dumps are taken at most this often, so a long stall does not flood the log. */
    public static final long REPEAT_INTERVAL_MS = 120_000L;
    /** Attempts per stall; each one catches a different place, so they are worth having but not unbounded. */
    public static final int MAX_DUMPS = 3;

    private final long stallThresholdMs;
    private final long repeatIntervalMs;
    private final int maxDumps;

    private long lastProgressMs = -1L;
    private long lastDumpMs = -1L;
    private int dumps;
    private boolean dumpedSinceProgress;

    public StallDetector() {
        this(STALL_THRESHOLD_MS, REPEAT_INTERVAL_MS, MAX_DUMPS);
    }

    public StallDetector(long stallThresholdMs, long repeatIntervalMs, int maxDumps) {
        if (stallThresholdMs <= 0 || repeatIntervalMs <= 0 || maxDumps < 0) {
            throw new IllegalArgumentException("Invalid stall thresholds");
        }
        this.stallThresholdMs = stallThresholdMs;
        this.repeatIntervalMs = repeatIntervalMs;
        this.maxDumps = maxDumps;
    }

    /** Called whenever the game showed progress (a frame, a new log line); restarts the stall clock. */
    public synchronized void progress(long nowMs) {
        lastProgressMs = nowMs;
        dumpedSinceProgress = false;
        dumps = 0;
    }

    /**
     * Whether to take a thread dump now.
     *
     * @param nowMs        the current time
     * @param everProgressed whether the launch has shown any progress at all; a launch that has not is still
     *                     starting up (downloading, unpacking, the JVM loading classes) and its stall is the
     *                     caller's own timeout rule, not this one
     */
    public synchronized boolean shouldDump(long nowMs, boolean everProgressed) {
        if (!everProgressed || lastProgressMs < 0) return false;
        if (dumps >= maxDumps) return false;
        if (nowMs - lastProgressMs < stallThresholdMs) return false;
        if (dumpedSinceProgress && lastDumpMs >= 0 && nowMs - lastDumpMs < repeatIntervalMs) return false;
        lastDumpMs = nowMs;
        dumps++;
        dumpedSinceProgress = true;
        return true;
    }

    /** The most dumps one stall gets, so a caller can say so in the log. */
    public synchronized int maxDumps() {
        return maxDumps;
    }

    /** The number of dumps taken for the current stall. */
    public synchronized int dumpCount() {
        return dumps;
    }

    /** How long there has been no progress at {@code nowMs}; 0 when no progress was ever recorded. */
    public synchronized long stalledFor(long nowMs) {
        if (lastProgressMs < 0) return 0L;
        return Math.max(0L, nowMs - lastProgressMs);
    }

    /**
     * The lines that describe a stall in the game log, before the thread stacks.
     *
     * @param stalledMs     how long there has been no progress
     * @param dumpNumber    which dump this is for the stall (1-based)
     * @param maxDumps      how many dumps this stall gets, so the log says when the last one is
     * @param activeThreads how many threads were alive when the dump was taken
     */
    public static List<String> describe(long stalledMs, int dumpNumber, int maxDumps, int activeThreads) {
        List<String> lines = new ArrayList<>();
        lines.add("--------- STALL DETECTED: no progress for " + (stalledMs / 1000L) + " seconds");
        lines.add("Info: thread dump " + dumpNumber + " of at most " + maxDumps
                + " (" + activeThreads + " threads). The stack that matters is usually the one whose frames"
                + " are in the game or renderer rather than a JVM internal; the top of the log shows where the"
                + " game itself stopped printing.");
        return lines;
    }

    /** Renders one thread's state and stack the way a crash report reads, without depending on Throwable. */
    public static List<String> describeThread(String name, String state, StackTraceElement[] stack) {
        List<String> lines = new ArrayList<>();
        lines.add("\"" + (name == null ? "<unnamed>" : name) + "\" " + (state == null ? "" : state));
        if (stack != null) {
            for (StackTraceElement frame : stack) {
                lines.add("    at " + frame.toString());
            }
        }
        lines.add("");
        return lines;
    }
}

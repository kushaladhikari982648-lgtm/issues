package com.movtery.zalithlauncher.launch;

import java.util.ArrayList;
import java.util.List;

/**
 * The JVM options the launcher adds to every launch, and the frame-limit rules that go with them.
 * Pure policy, independently tested without a device or a particular JVM.
 * <p>
 * <b>One default set for every device</b> (the same options the launcher has been started with since 1.0.4,
 * which players report as steadier than G1's region bookkeeping on phones):
 * <pre>
 *   -XX:+UseParallelGC -XX:MaxGCPauseMillis=50 -XX:GCTimeRatio=4
 *   -XX:+UseStringDeduplication -Djava.awt.headless=true -XX:-UseAdaptiveSizePolicy
 * </pre>
 * Notes that matter on phones:
 * <ul>
 *   <li>Parallel GC has no remembered sets or write barriers, so the collector does not cost frames while
 *   Minecraft is running; it is also what the arm32 runtimes select anyway.</li>
 *   <li>{@code MaxGCPauseMillis=50} is honoured by Parallel GC (it is a pause goal, not a G1-only option).</li>
 *   <li>{@code GCTimeRatio=4} lets the collector use up to 20 % of the time before it grows the heap, which
 *   avoids the long young pauses of a heap that is grown too late.</li>
 *   <li>{@code UseStringDeduplication} is only implemented by G1/Shenandoah below Java 18; from Java 18 every
 *   collector implements it (JDK-8272609), so on older JVMs the flag is only passed together with G1 and it
 *   is left to {@link LowMemoryProfile}'s Java 18+ rules otherwise.</li>
 *   <li>{@code -XX:-UseAdaptiveSizePolicy} stops the collector from re-sizing the generations while the game
 *   runs (Java 8-24); newer JVMs warn once and ignore it, which does not stop the launch.</li>
 *   <li>{@code -Djava.awt.headless=true} skips AWT/desktop initialisation. A profile that needs AWT (the
 *   "external display" / Caciocavallo option) sets {@code -Djava.awt.headless=false} itself and that wins.</li>
 * </ul>
 * A user argument with the same option name always wins: nothing here overrides a custom value, and none of
 * it changes the saved heap size.
 */
public final class PerformanceProfile {
    private PerformanceProfile() {}

    /** {@code -XX:+UseStringDeduplication} is available with Parallel/Serial GC from this Java version. */
    public static final int STRING_DEDUPLICATION_ANY_COLLECTOR_JAVA = 18;

    /**
     * @param javaVersion  the selected runtime's major version
     * @param allocationMb the user's heap allocation (Xmx)
     * @param userArgs     the user's Java arguments, which keep precedence
     * @return extra arguments, in the order they should be appended
     */
    public static List<String> getJvmArgs(int javaVersion, int allocationMb, List<String> userArgs) {
        List<String> args = new ArrayList<>();
        if (allocationMb <= 0) return args;
        List<String> user = userArgs == null ? new ArrayList<String>() : userArgs;

        boolean userPickedCollector = userSet(user, "UseG1GC") || userSet(user, "UseParallelGC")
                || userSet(user, "UseSerialGC") || userSet(user, "UseShenandoahGC") || userSet(user, "UseZGC");
        boolean parallelOrSerial;
        if (userPickedCollector) {
            // Their collector stays; only add the goals that collector understands.
            parallelOrSerial = userSet(user, "UseParallelGC") || userSet(user, "UseSerialGC");
            if (parallelOrSerial) {
                if (!userSet(user, "MaxGCPauseMillis")) args.add("-XX:MaxGCPauseMillis=50");
                if (!userSet(user, "GCTimeRatio")) args.add("-XX:GCTimeRatio=4");
                if (!userSet(user, "UseAdaptiveSizePolicy")) args.add("-XX:-UseAdaptiveSizePolicy");
            }
        } else {
            parallelOrSerial = true;
            if (!userSet(user, "UseParallelGC")) args.add("-XX:+UseParallelGC");
            if (!userSet(user, "MaxGCPauseMillis")) args.add("-XX:MaxGCPauseMillis=50");
            if (!userSet(user, "GCTimeRatio")) args.add("-XX:GCTimeRatio=4");
            if (!userSet(user, "UseAdaptiveSizePolicy")) args.add("-XX:-UseAdaptiveSizePolicy");
        }

        // String deduplication: an implementation of G1/Shenandoah below Java 18, of every collector from 18.
        boolean deduplicationSupported = javaVersion >= STRING_DEDUPLICATION_ANY_COLLECTOR_JAVA
                || !parallelOrSerial;
        if (deduplicationSupported && !userSet(user, "UseStringDeduplication")) {
            args.add("-XX:+UseStringDeduplication");
        }
        return args;
    }

    /**
     * Extra JVM arguments that shorten the pauses other threads cause on the render thread, rather than changing
     * the heap or the collector:
     * - <b>PerfDisableSharedMem</b>: the JVM otherwise memory-maps the hsperfdata file and faults it in on writes
     *   from every thread; on Android that file is on /data, so a fault can block a frame. The only cost is that
     *   attach-based profilers see no counters, which this launcher does not use.
     * - <b>Headless AWT</b>: see {@link #needsAwt}.
     * Nothing here changes the heap size or the collector, and a user argument with the same option name wins.
     *
     * @param userArgs  the user's Java arguments, which keep precedence
     * @param needsAwt  the launch keeps AWT and needs a display ({@code java.awt.headless=false})
     * @return extra arguments, in the order they should be appended
     */
    public static List<String> getRenderThreadJvmArgs(List<String> userArgs, boolean needsAwt) {
        List<String> args = new ArrayList<>();
        List<String> user = userArgs == null ? new ArrayList<String>() : userArgs;
        if (!userSet(user, "PerfDisableSharedMem")) {
            args.add("-XX:+PerfDisableSharedMem");
        }
        if (!needsAwt && !userSet(user, "java.awt.headless")) {
            args.add("-Djava.awt.headless=true");
        }
        return args;
    }

    /**
     * Whether a launch needs a real AWT display: only the "external display" option (Caciocavallo) does, and it
     * sets {@code -Djava.awt.headless=false} itself.
     *
     * @param jvmArgs the complete argument list of the launch, including the user's own
     */
    public static boolean needsAwt(List<String> jvmArgs) {
        if (jvmArgs == null) return false;
        for (String arg : jvmArgs) {
            if (arg == null) continue;
            if (arg.startsWith("-Djava.awt.headless=false") || arg.startsWith("-Dawt.toolkit=")) return true;
        }
        return false;
    }

    /** Minecraft's FPS slider maximum, which the game's video settings label "Unlimited". */
    public static final int MINECRAFT_UNLIMITED_FPS = 260;

    /**
     * Minecraft's own frame-rate limit for this launch. Minecraft writes 60 FPS whenever V-Sync is on, and its
     * slider caps at 260 ("Unlimited"). A saved limit below what the panel can show would leave the requested
     * refresh mode unused (a 120 limit on a 144/165 Hz screen), so with "Highest Refresh Rate" on and V-Sync off
     * the limit is raised to unlimited. Turning the setting off never changes what the game has saved.
     *
     * @param configuredLimit the value in options.txt (0/unknown is treated as the game default)
     * @param forceVsync      the launcher's Force V-Sync setting
     * @param panelHz         the refresh rate the launcher requested or measured, 0 when unknown
     * @param highestRefresh  the "Highest Refresh Rate" setting
     * @return the limit to write, or 0 when it should be left untouched
     */
    public static int frameRateLimit(int configuredLimit, boolean forceVsync, float panelHz, boolean highestRefresh) {
        if (forceVsync || !highestRefresh || panelHz < 60f) return 0;
        if (configuredLimit >= MINECRAFT_UNLIMITED_FPS) return 0;
        // Only raise when the panel can actually show more than the saved limit.
        return ((float) configuredLimit) < panelHz ? MINECRAFT_UNLIMITED_FPS : 0;
    }

    /**
     * The limit to restore when the setting that raised it is turned off again. The launcher only rewrites the
     * saved value when it raised it, and the original is remembered per game directory (see FpsLimitStore), so
     * turning the setting off gives the player's own limit back instead of leaving 260 behind.
     *
     * @param currentLimit   the value currently in options.txt
     * @param storedOriginal the value saved before the launcher raised it, or 0 when it never did
     * @return the limit to write, or 0 to leave the file alone
     */
    public static int restoredLimit(int currentLimit, int storedOriginal, boolean forceVsync, boolean highestRefresh) {
        if (highestRefresh || forceVsync || storedOriginal <= 0) return 0;
        if (currentLimit != MINECRAFT_UNLIMITED_FPS) return 0;
        return storedOriginal;
    }

    private static boolean userSet(List<String> args, String name) {
        for (String arg : args) {
            if (arg != null && arg.contains(name)) return true;
        }
        return false;
    }
}

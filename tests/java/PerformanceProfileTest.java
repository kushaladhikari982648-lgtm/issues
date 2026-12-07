import com.movtery.zalithlauncher.launch.FpsLimitStore;
import com.movtery.zalithlauncher.launch.PerformanceProfile;
import com.movtery.zalithlauncher.utils.platform.DisplayRefreshPolicy;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Runs without Android: the refresh-mode choice, the FPS limit rule and the JVM policy for both ends. */
public final class PerformanceProfileTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static DisplayRefreshPolicy.Mode mode(int id, float hz, int w, int h) {
        return new DisplayRefreshPolicy.Mode(id, hz, w, h);
    }

    private static boolean has(List<String> args, String flag) {
        return args.contains(flag);
    }

    private static boolean noPrefix(List<String> args, String prefix) {
        for (String arg : args) if (arg.startsWith(prefix)) return false;
        return true;
    }

    public static void main(String[] args) throws Exception {
        refreshModes();
        fpsLimit();
        jvmPolicy();
        renderThreadArgs();
        fpsLimitStore();
        System.out.println("PASS: refresh modes, FPS limit, JVM profile (Parallel GC default set)");
    }

    private static void refreshModes() {
        List<DisplayRefreshPolicy.Mode> modes = Arrays.asList(
                mode(0, 60f, 1080, 2400),
                mode(1, 90f, 1080, 2400),
                mode(2, 120f, 1080, 2400));
        DisplayRefreshPolicy.Mode best = DisplayRefreshPolicy.highestRefreshMode(modes, 1080, 2400);
        check(best != null && best.modeId == 2 && best.refreshRate == 120f, "120 Hz panel");

        List<DisplayRefreshPolicy.Mode> highEnd = Arrays.asList(
                mode(0, 60f, 1440, 3200), mode(1, 120f, 1440, 3200), mode(2, 165f, 1440, 3200));
        check(DisplayRefreshPolicy.highestRefreshMode(highEnd, 1440, 3200).refreshRate == 165f, "165 Hz panel");

        List<DisplayRefreshPolicy.Mode> entry = Collections.singletonList(mode(0, 90f, 720, 1600));
        check(DisplayRefreshPolicy.highestRefreshMode(entry, 720, 1600).refreshRate == 90f, "90 Hz entry panel");

        // A bogus 0 Hz report while the display sleeps must never win.
        List<DisplayRefreshPolicy.Mode> dirty = Arrays.asList(mode(0, 0f, 1080, 2400), mode(1, 60f, 1080, 2400));
        check(DisplayRefreshPolicy.highestRefreshMode(dirty, 1080, 2400).refreshRate == 60f, "ignore 0 Hz");

        // A mode for another geometry (a scaled or presentation mode) is ignored when a matching one exists.
        List<DisplayRefreshPolicy.Mode> mixed = Arrays.asList(
                mode(0, 60f, 1080, 2400),
                mode(1, 3840, 2160, 3840),
                mode(2, 120f, 1080, 2400));
        DisplayRefreshPolicy.Mode chosen = DisplayRefreshPolicy.highestRefreshMode(mixed, 1080, 2400);
        check(chosen.modeId == 2, "geometry-specific mode wins over a 4K out-of-process one");

        // Rotation: the panel reports the other orientation.
        check(DisplayRefreshPolicy.highestRefreshMode(highEnd, 3200, 1440).refreshRate == 165f, "rotated window");

        check(DisplayRefreshPolicy.highestRefreshMode(new ArrayList<>(), 1080, 2400) == null, "no modes");
        check(DisplayRefreshPolicy.highestRefreshMode(null, 1080, 2400) == null, "null modes");
        check(DisplayRefreshPolicy.matchingMode(new ArrayList<>(), 1080, 2400) == null, "matching none");

        // What the game is told: the measured 60 Hz stays 60 Hz unless a faster mode was requested.
        check(DisplayRefreshPolicy.reportedRefreshRate(60f, 0f, false) == 60f, "measured rate without the setting");
        check(DisplayRefreshPolicy.reportedRefreshRate(60f, 144f, true) == 144f, "requested mode wins");
        check(DisplayRefreshPolicy.reportedRefreshRate(120f, 120f, true) == 120f, "already at max");
        check(DisplayRefreshPolicy.reportedRefreshRate(0f, 0f, false) == 60f, "unknown rate falls back to 60");
        check(DisplayRefreshPolicy.unlocksFasterMode(highEnd, 60f), "faster mode available");
        check(!DisplayRefreshPolicy.unlocksFasterMode(highEnd, 165f), "already at the panel maximum");
    }

    private static void fpsLimit() {
        int unlimited = PerformanceProfile.MINECRAFT_UNLIMITED_FPS;
        check(PerformanceProfile.frameRateLimit(120, false, 165f, true) == unlimited, "120 cap on a 165 Hz panel");
        check(PerformanceProfile.frameRateLimit(60, false, 90f, true) == unlimited, "60 cap on a 90 Hz panel");
        check(PerformanceProfile.frameRateLimit(260, false, 165f, true) == 0, "already unlimited");
        check(PerformanceProfile.frameRateLimit(144, false, 144f, true) == 0, "limit equals the panel rate");
        check(PerformanceProfile.frameRateLimit(120, true, 165f, true) == 0, "V-Sync keeps the game's own value");
        check(PerformanceProfile.frameRateLimit(120, false, 165f, false) == 0, "setting off changes nothing");
        check(PerformanceProfile.frameRateLimit(120, false, 60f, true) == 0, "60 Hz panel needs no change");
        check(PerformanceProfile.frameRateLimit(120, false, 0f, true) == 0, "unknown panel rate");

        check(PerformanceProfile.restoredLimit(unlimited, 120, false, false) == 120, "restore the player's limit");
        check(PerformanceProfile.restoredLimit(unlimited, 0, false, false) == 0, "nothing recorded");
        check(PerformanceProfile.restoredLimit(200, 120, false, false) == 0, "player changed it afterwards");
        check(PerformanceProfile.restoredLimit(unlimited, 120, false, true) == 0, "setting still on");
        check(PerformanceProfile.restoredLimit(unlimited, 120, true, false) == 0, "V-Sync on: leave it alone");
    }

    private static void renderThreadArgs() {
        // The shared memory perf file is what the flag below avoids; a user's own value always wins.
        check(has(PerformanceProfile.getRenderThreadJvmArgs(new ArrayList<String>(), false),
                "-XX:+PerfDisableSharedMem"), "perf shared memory disabled by default");
        check(!has(PerformanceProfile.getRenderThreadJvmArgs(Arrays.asList("-XX:-PerfDisableSharedMem"), false),
                "-XX:+PerfDisableSharedMem"), "user argument wins");
        // Headless AWT: default on, skipped for the Caciocavallo launch, and a user value wins.
        check(has(PerformanceProfile.getRenderThreadJvmArgs(new ArrayList<String>(), false),
                "-Djava.awt.headless=true"), "AWT stays headless by default");
        check(!has(PerformanceProfile.getRenderThreadJvmArgs(new ArrayList<String>(), true),
                "-Djava.awt.headless=true"), "the external-display profile needs a real AWT");
        check(!has(PerformanceProfile.getRenderThreadJvmArgs(Arrays.asList("-Djava.awt.headless=false"), true),
                "-Djava.awt.headless=true"), "own headless choice respected");
        check(PerformanceProfile.needsAwt(Arrays.asList("-Djava.awt.headless=false")), "awt property detected");
        check(PerformanceProfile.needsAwt(Arrays.asList("-Dawt.toolkit=com.github.caciocavallosilano.cacio.ctc.CTCToolkit")),
                "cacio toolkit detected");
        check(!PerformanceProfile.needsAwt(Collections.<String>emptyList()), "nothing to detect");
    }

    private static void jvmPolicy() {
        List<String> none = Collections.emptyList();

        // One default set for every device: the options players report as steadier than G1 on phones.
        for (int[] device : new int[][]{ {25, 1024}, {21, 3072}, {17, 8192}, {8, 2048} }) {
            List<String> args = PerformanceProfile.getJvmArgs(device[0], device[1], none);
            String where = "Java " + device[0] + ", " + device[1] + " MB";
            check(has(args, "-XX:+UseParallelGC"), where + ": Parallel GC");
            check(has(args, "-XX:MaxGCPauseMillis=50"), where + ": 50 ms pause goal");
            check(has(args, "-XX:GCTimeRatio=4"), where + ": growth ratio");
            check(has(args, "-XX:-UseAdaptiveSizePolicy"), where + ": no generation resizing");
            check(!args.contains("-XX:+UseSerialGC") && !args.contains("-XX:+UseG1GC"), where + ": one collector only");
        }

        // String deduplication is a G1/Shenandoah implementation below Java 18, and works with every collector
        // from Java 18 (JDK-8272609). Passing it to Parallel GC on an older JVM only disables it with a warning.
        check(has(PerformanceProfile.getJvmArgs(17, 2048, none), "-XX:+UseStringDeduplication") == false,
                "Java 17 + Parallel GC cannot deduplicate strings");
        check(has(PerformanceProfile.getJvmArgs(18, 2048, none), "-XX:+UseStringDeduplication"),
                "Java 18 + Parallel GC deduplicates strings");
        check(has(PerformanceProfile.getJvmArgs(25, 512, none), "-XX:+UseStringDeduplication"),
                "small heaps deduplicate too");

        // The user's own collector always wins, and only the goals it understands are added.
        List<String> userG1 = PerformanceProfile.getJvmArgs(21, 4096,
                Arrays.asList("-XX:+UseG1GC", "-XX:MaxGCPauseMillis=120"));
        check(!has(userG1, "-XX:+UseParallelGC"), "user collector respected");
        check(!has(userG1, "-XX:MaxGCPauseMillis=50"), "user pause goal respected");
        check(!has(userG1, "-XX:GCTimeRatio=4"), "G1 does not read GCTimeRatio");
        check(!has(userG1, "-XX:-UseAdaptiveSizePolicy"), "G1 does not resize generations");
        check(has(userG1, "-XX:+UseStringDeduplication"), "G1 deduplicates strings");

        List<String> userSerial = PerformanceProfile.getJvmArgs(17, 1024, Arrays.asList("-XX:+UseSerialGC"));
        check(!has(userSerial, "-XX:+UseParallelGC"), "user Serial GC respected");
        check(has(userSerial, "-XX:GCTimeRatio=4"), "Serial gets the growth ratio");
        check(!has(userSerial, "-XX:+UseStringDeduplication"), "Serial below Java 18 cannot deduplicate");

        // A pause goal alone (no collector) keeps their value: the launcher must not add a second one.
        List<String> ownPause = PerformanceProfile.getJvmArgs(25, 2048,
                Arrays.asList("-XX:MaxGCPauseMillis=90"));
        check(!has(ownPause, "-XX:MaxGCPauseMillis=50"), "user pause goal is not overridden");
        check(has(ownPause, "-XX:+UseParallelGC"), "still the default collector");

        // No flags at all when there is no heap to reason about.
        check(PerformanceProfile.getJvmArgs(25, 0, none).isEmpty(), "no allocation, no policy");
    }

    private static void fpsLimitStore() throws Exception {
        File dir = Files.createTempDirectory("fps-limit").toFile();
        try {
            check(FpsLimitStore.load(dir) == 0, "nothing recorded yet");
            FpsLimitStore.save(dir, 120);
            check(FpsLimitStore.load(dir) == 120, "recorded the original");
            FpsLimitStore.save(dir, 90);
            check(FpsLimitStore.load(dir) == 120, "never overwrite the first record");
            FpsLimitStore.clear(dir);
            check(FpsLimitStore.load(dir) == 0, "cleared after restore");
            FpsLimitStore.save(new File(dir, "missing"), 120);
            check(FpsLimitStore.load(new File(dir, "missing")) == 0, "missing directory is not fatal");
            Files.write(new File(dir, FpsLimitStore.FILE_NAME).toPath(), "garbage".getBytes());
            check(FpsLimitStore.load(dir) == 0, "unreadable record is ignored");
        } finally {
            for (File file : dir.listFiles()) file.delete();
            dir.delete();
        }
    }
}

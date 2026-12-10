import com.movtery.zalithlauncher.launch.StallDetector;

import java.util.List;

/**
 * Runs without Android: the rules that decide when a stalled launch gets a thread dump in the game log.
 *
 * Time is passed in, so a 90 second threshold is tested instantly rather than slept through.
 */
public final class StallDetectorTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        noProgressNoDump();
        stallTriggersOnce();
        repeatIsRateLimited();
        dumpsAreBounded();
        progressResets();
        invalidArgumentsRejected();
        descriptionMentionsTheUsefulParts();
        System.out.println("PASS: stall detection thresholds, rate limiting, dump description");
    }

    private static void noProgressNoDump() {
        StallDetector detector = new StallDetector();
        // A launch that has never shown progress is still starting up; that is the caller's timeout, not this.
        check(!detector.shouldDump(10_000_000L, false), "no dump before the launch ever progressed");
        check(!detector.shouldDump(90_001L, false), "still no dump without progress");
    }

    private static void stallTriggersOnce() {
        StallDetector detector = new StallDetector(1_000L, 5_000L, 3);
        detector.progress(0L);
        check(!detector.shouldDump(999L, true), "a dump before the threshold is wrong");
        check(detector.shouldDump(1_000L, true), "the threshold must trigger a dump");
        check(detector.dumpCount() == 1, "one dump happened");
        check(!detector.shouldDump(1_100L, true), "a second dump immediately after is rate limited");
    }

    private static void repeatIsRateLimited() {
        StallDetector detector = new StallDetector(1_000L, 5_000L, 3);
        detector.progress(0L);
        check(detector.shouldDump(1_000L, true), "first dump");
        check(!detector.shouldDump(5_999L, true), "inside the repeat interval");
        check(detector.shouldDump(6_000L, true), "after the repeat interval a second dump is worth having");
    }

    private static void dumpsAreBounded() {
        StallDetector detector = new StallDetector(1_000L, 1_000L, 2);
        detector.progress(0L);
        int taken = 0;
        for (long now = 1_000L; now <= 20_000L; now += 1_000L) {
            if (detector.shouldDump(now, true)) taken++;
        }
        check(taken == 2, "a long stall must not flood the log: " + taken);
        check(detector.dumpCount() == 2, "dump count matches");
    }

    private static void progressResets() {
        StallDetector detector = new StallDetector(1_000L, 1_000L, 1);
        detector.progress(0L);
        check(detector.shouldDump(1_000L, true), "first stall dumps");
        check(!detector.shouldDump(2_000L, true), "the budget for this stall is used up");
        detector.progress(3_000L);
        check(detector.dumpCount() == 0, "progress clears the budget for the next stall");
        check(detector.shouldDump(4_000L, true), "a new stall gets its own dump");
    }

    private static void invalidArgumentsRejected() {
        for (Runnable invalid : new Runnable[]{
                () -> new StallDetector(0L, 1L, 1),
                () -> new StallDetector(1L, 0L, 1),
                () -> new StallDetector(1L, 1L, -1)}) {
            boolean thrown = false;
            try {
                invalid.run();
            } catch (IllegalArgumentException expected) {
                thrown = true;
            }
            check(thrown, "invalid thresholds must be rejected");
        }
    }

    private static void descriptionMentionsTheUsefulParts() {
        List<String> lines = StallDetector.describe(125_000L, 2, 3, 37);
        String text = String.join("\n", lines);
        check(text.contains("STALL DETECTED"), "the log line must be findable");
        check(text.contains("125 seconds"), "the stall length must be in seconds: " + text);
        check(text.contains("dump 2"), "which dump it is");
        check(text.contains("37 threads"), "the thread count");
        check(text.contains("game itself stopped printing"), "where to look first");

        List<String> thread = StallDetector.describeThread("Render thread", "RUNNABLE",
                new StackTraceElement[]{new StackTraceElement("net.minecraft.Foo", "bar", "Foo.java", 12)});
        String threadText = String.join("\n", thread);
        check(threadText.contains("\"Render thread\" RUNNABLE"), "thread name and state: " + threadText);
        check(threadText.contains("at net.minecraft.Foo.bar(Foo.java:12)"), "stack frames: " + threadText);
    }
}

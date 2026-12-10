import net.kdt.pojavlaunch.prefs.HeapAllocationPolicy;

/**
 * The default game heap, run on a plain JVM by CompatibilityChecks.
 *
 * <p>The regression this guards: the table stopped at 2048 MB for every phone with 6 GB or more, so a modded
 * profile ran the client and its integrated server in less heap than the mods need. That shows up as constant
 * collection (stutter) and, on a big chunk load, as an OutOfMemoryError - the "random crash".
 */
public final class HeapAllocationPolicyTest {
    private static int failures = 0;

    public static void main(String[] args) {
        // Every value below 8 GB is unchanged from the shipped table: existing devices keep their settings.
        check(HeapAllocationPolicy.defaultAllocationMb(1000, true) == 296, "1 GB phone");
        check(HeapAllocationPolicy.defaultAllocationMb(2000, true) == 656, "2 GB phone");
        check(HeapAllocationPolicy.defaultAllocationMb(3000, true) == 936, "3 GB phone");
        check(HeapAllocationPolicy.defaultAllocationMb(4000, true) == 1144, "4 GB phone");
        check(HeapAllocationPolicy.defaultAllocationMb(6000, true) == 1536, "6 GB phone");
        check(HeapAllocationPolicy.defaultAllocationMb(8000, true) == 2048, "8 GB phone");
        // 32-bit address space is the limit, not the RAM.
        check(HeapAllocationPolicy.defaultAllocationMb(16000, false) == 696, "a 32-bit process stays small");

        // Above 8 GB the heap grows again: a quarter of the device, capped.
        check(HeapAllocationPolicy.defaultAllocationMb(12288, true) == 3072, "12 GB phone gets 3 GB");
        check(HeapAllocationPolicy.defaultAllocationMb(16384, true) == 4096, "16 GB phone gets the 4 GB cap");
        check(HeapAllocationPolicy.defaultAllocationMb(32768, true) == HeapAllocationPolicy.MAX_DEFAULT_MB,
                "the default never exceeds the cap");
        check(HeapAllocationPolicy.defaultAllocationMb(12288, true) > 2048,
                "a big phone is no longer stuck at 2048 MB");

        // The slider still cannot be dragged into territory that would kill Android.
        check(HeapAllocationPolicy.sliderMaxMb(2000, true) == 1024, "small phones cap at 1 GB");
        check(HeapAllocationPolicy.sliderMaxMb(3000, true) == 2200, "under 3 GB leaves 800 MB for the OS");
        check(HeapAllocationPolicy.sliderMaxMb(8000, true) == 6976, "8 GB keeps 1 GB for the OS");
        check(HeapAllocationPolicy.sliderMaxMb(16000, false) == 1024, "32-bit stays at the 1 GB ceiling");

        // A saved allocation that no longer fits the free RAM is reduced, not launched into a crash.
        check(HeapAllocationPolicy.oversubscribed(4096, 3000), "4 GB heap on 3 GB free is too much");
        check(!HeapAllocationPolicy.oversubscribed(1024, 20000), "a modest heap is fine");
        check(!HeapAllocationPolicy.oversubscribed(4096, 0), "unknown free RAM changes nothing");
        check(HeapAllocationPolicy.reducedAllocationMb(4096, 3000) == 2250, "leaves a quarter of free RAM");
        check(HeapAllocationPolicy.reducedAllocationMb(1024, 20000) == 0, "nothing to change");

        if (failures != 0) {
            System.out.println(failures + " FAILED");
            System.exit(1);
        }
        System.out.println("HeapAllocationPolicyTest passed");
    }

    private static void check(boolean condition, String what) {
        if (condition) {
            System.out.println("ok   " + what);
        } else {
            System.out.println("FAIL " + what);
            failures++;
        }
    }
}

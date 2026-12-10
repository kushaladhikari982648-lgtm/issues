import net.kdt.pojavlaunch.customcontrols.mouse.TouchRouting;

/**
 * Touch routing and the virtual mouse's speed factor, run on a plain JVM by CompatibilityChecks.
 *
 * <p>A pointer that is drawn but never moves comes from two places: the finger being routed to the camera
 * processor because the grab flag is stale, and a zero "Mouse Speed" preference multiplying every movement
 * to zero. Both are pure functions, so they are checked here.
 */
public final class TouchRoutingTest {
    private static int failures = 0;

    public static void main(String[] args) {
        // A visible pointer always owns the finger, whatever the (possibly stale) grab flag says.
        check(TouchRouting.useVirtualMouse(false, true), "virtual mouse wins over a stale grab flag");
        check(TouchRouting.useVirtualMouse(true, true), "virtual mouse wins even while grabbing");
        check(TouchRouting.useVirtualMouse(false, false), "no pointer and no grab: virtual mouse (GUI)");
        check(!TouchRouting.useVirtualMouse(true, false), "grabbing without a pointer moves the camera");

        // Speed: 100 % is unchanged, 25 % (the slider minimum) still moves, and a damaged 0 is not a freeze.
        check(TouchRouting.speedFactor(100) == 1f, "100 % is a factor of 1");
        check(TouchRouting.speedFactor(50) == 0.5f, "50 % halves the movement");
        check(TouchRouting.speedFactor(25) == 0.25f, "the slider minimum still moves");
        check(TouchRouting.speedFactor(0) == 1f, "a zero speed falls back to 100 % instead of freezing");
        check(TouchRouting.speedFactor(-40) == 1f, "a negative speed also falls back");
        check(TouchRouting.speedFactor(100) != 0f, "the default never multiplies movement to zero");

        if (failures != 0) {
            System.out.println(failures + " FAILED");
            System.exit(1);
        }
        System.out.println("TouchRoutingTest passed");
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

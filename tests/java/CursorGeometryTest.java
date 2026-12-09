import net.kdt.pojavlaunch.customcontrols.mouse.CursorGeometry;

/**
 * The virtual mouse pointer's geometry, run on a plain JVM by CompatibilityChecks.
 *
 * <p>These reproduce the bug shipped in 1.0.4: the pointer was clamped to
 * {@code gameWindow * scaleFactor} while it is stored and drawn in view pixels, so at the 75 % default
 * resolution it could only reach 56 % of the screen. The touchpad itself needs Android, so the arithmetic
 * lives in {@link net.kdt.pojavlaunch.customcontrols.mouse.CursorGeometry} and is checked here.
 */
public final class CursorGeometryTest {
    private static int failures = 0;

    public static void main(String[] args) {
        int display = 1080;
        int displayHeight = 2340;

        // The regression: at 75 % the old limit was window * scale = 810 * 0.75 = 607, i.e. 56 % of the screen.
        float scale = 0.75f;
        int window = Math.round(display * scale);
        float oldLimit = window * scale;
        float limit = CursorGeometry.limit(display, window);
        check("limit is the on-screen width, not the double-scaled window", limit == 1080f, limit);
        check("the old formula really did stop short", oldLimit < display * 0.6f, oldLimit);

        // A full swipe to the right must reach the right edge, and not beyond it.
        float x = 0f;
        for (int i = 0; i < 200; i++) x = CursorGeometry.move(x, 100f, limit);
        check("a long right swipe reaches the right edge", x == 1080f, x);
        x = CursorGeometry.move(x, 100f, limit);
        check("it cannot leave the view on the right", x == 1080f, x);

        // ...and the same to the left.
        for (int i = 0; i < 200; i++) x = CursorGeometry.move(x, -100f, limit);
        check("a long left swipe reaches the left edge", x == 0f, x);

        // Vertical span uses the height, so a portrait screen is not clamped to the width.
        int windowHeight = Math.round(displayHeight * scale);
        float limitY = CursorGeometry.limit(displayHeight, windowHeight);
        check("vertical limit is the screen height", limitY == 2340f, limitY);
        float y = 0f;
        for (int i = 0; i < 200; i++) y = CursorGeometry.move(y, 100f, limitY);
        check("a long downward swipe reaches the bottom", y == 2340f, y);

        // The centre the pointer starts at on enable is the centre of the picture.
        check("starting point is the screen centre", limit / 2f == 540f, limit / 2f);

        // While unmeasured, the limit must not be 0 (that pinned the cursor at the corner).
        check("an unmeasured display still leaves a usable span", CursorGeometry.limit(1080, 0) == 1080f,
                CursorGeometry.limit(1080, 0));
        check("a nonsense limit falls back to the display", CursorGeometry.limit(0, 0) == 1f,
                CursorGeometry.limit(0, 0));

        // Conversion to game coordinates happens once, at send time.
        check("view x maps to the game window", CursorGeometry.toGameCoordinate(1080f, scale) == 810f,
                CursorGeometry.toGameCoordinate(1080f, scale));
        check("the centre maps to the game centre",
                CursorGeometry.toGameCoordinate(540f, scale) == 405f,
                CursorGeometry.toGameCoordinate(540f, scale));
        check("100 % scaling is the identity",
                CursorGeometry.toGameCoordinate(1080f, 1f) == 1080f,
                CursorGeometry.toGameCoordinate(1080f, 1f));
        check("a broken scale factor does not zero the cursor",
                CursorGeometry.toGameCoordinate(500f, 0f) == 500f,
                CursorGeometry.toGameCoordinate(500f, 0f));
        float back = CursorGeometry.toViewPosition(CursorGeometry.toGameCoordinate(700f, scale), scale);
        check("conversion round-trips", Math.abs(back - 700f) < 0.01f, back);

        // A resolution change while the pointer sits near the old edge must not leave it outside the view.
        float clamped = CursorGeometry.move(limit, 0f, 810f);
        check("a shrinking span still clamps the position", clamped == 810f, clamped);

        if (failures > 0) {
            throw new AssertionError("CursorGeometryTest: " + failures + " failure(s)");
        }
        System.out.println("CursorGeometryTest: OK");
    }

    private static void check(String what, boolean condition, float actual) {
        if (condition) return;
        failures++;
        System.out.println("FAIL: " + what + " (got " + actual + ")");
    }
}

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
        float limit = CursorGeometry.limit(display, 0);
        check("limit is the view width, not the double-scaled window", limit == 1080f, limit);
        check("the old formula really did stop short", oldLimit < display * 0.6f, oldLimit);
        // And the other direction: above 100 % the game window is larger than the screen, and using it as the
        // view-space limit let the pointer (and its clicks) run off the picture.
        float at200 = CursorGeometry.limit(display, Math.round(display * 2f));
        check("200 % rendering does not stretch the pointer span", at200 == 1080f, at200);
        float at300 = CursorGeometry.limit(display, Math.round(display * 3f));
        check("300 % rendering does not stretch the pointer span", at300 == 1080f, at300);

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
        float limitY = CursorGeometry.limit(displayHeight, 0);
        check("vertical limit is the screen height", limitY == 2340f, limitY);
        float y = 0f;
        for (int i = 0; i < 200; i++) y = CursorGeometry.move(y, 100f, limitY);
        check("a long downward swipe reaches the bottom", y == 2340f, y);

        // The centre the pointer starts at on enable is the centre of the picture.
        check("starting point is the screen centre", limit / 2f == 540f, limit / 2f);

        // While unmeasured, the limit must not be 0 (that pinned the cursor at the corner).
        check("an unmeasured display still leaves a usable span", CursorGeometry.limit(1080, 0) == 1080f,
                CursorGeometry.limit(1080, 0));
        check("a laid-out view wins over the display fallback",
                CursorGeometry.limit(900, 1080) == 900f, CursorGeometry.limit(900, 1080));
        check("a nonsense limit falls back to the display", CursorGeometry.limit(0, 0) == 1f,
                CursorGeometry.limit(0, 0));

        // Conversion to game coordinates happens once, at send time, and never leaves the game window.
        check("view x maps to the game window",
                CursorGeometry.toGameCoordinate(540f, window, scale) == 405f,
                CursorGeometry.toGameCoordinate(540f, window, scale));
        check("100 % scaling is the identity",
                CursorGeometry.toGameCoordinate(1080f, 1080f, 1f) == 1079f,
                CursorGeometry.toGameCoordinate(1080f, 1080f, 1f));
        check("a position at the edge stays inside the game window",
                CursorGeometry.toGameCoordinate(1080f, window, scale) == window - 1f,
                CursorGeometry.toGameCoordinate(1080f, window, scale));
        check("above 100 % the cursor still maps inside the window",
                CursorGeometry.toGameCoordinate(1080f, 2160f, 2f) == 2159f,
                CursorGeometry.toGameCoordinate(1080f, 2160f, 2f));
        check("a broken scale factor does not zero the cursor",
                CursorGeometry.toGameCoordinate(500f, 0f, 0f) == 500f,
                CursorGeometry.toGameCoordinate(500f, 0f, 0f));
        float back = CursorGeometry.toViewPosition(CursorGeometry.toGameCoordinate(700f, 0f, scale), scale);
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

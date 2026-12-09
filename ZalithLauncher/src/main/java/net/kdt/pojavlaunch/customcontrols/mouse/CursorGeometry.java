package net.kdt.pojavlaunch.customcontrols.mouse;

/**
 * Geometry of the virtual mouse pointer.
 *
 * <p>Two coordinate spaces are involved and mixing them up is what breaks the cursor:
 *
 * <ul>
 *   <li><b>View pixels</b>: what the touchpad draws with ({@code canvas.translate}) and what it places the
 *       pointer at. This is the on-screen size, because the touchpad fills the screen.</li>
 *   <li><b>Game-window coordinates</b>: what {@code CallbackBridge.sendCursorPos} and Minecraft use. The game
 *       window is the display size multiplied by the resolution scale (75 % on low-end devices).</li>
 * </ul>
 *
 * <p>The pointer position is kept in view pixels, so it must be clamped in view pixels and converted only when
 * it is sent. Clamping it to the game-window size leaves a cursor that stops at 56 % of the screen at 75 %
 * resolution. Plain static methods so this can be tested on a desktop JVM.
 */
public final class CursorGeometry {
    private CursorGeometry() {}

    /**
     * The view span the pointer may move over.
     *
     * <p>Normally the on-screen width. It can be larger than the game window when the resolution scale is
     * below 100 %, and never smaller: a pointer whose limit shrank with the scale would not reach the right
     * and bottom edges of the picture the player sees.
     */
    public static float limit(int displayPixels, int gameWindowPixels) {
        int limit = Math.max(displayPixels, gameWindowPixels);
        if (limit > 1) return limit;
        // Nothing measured yet: keep the pointer usable instead of pinning it at 0,0.
        return Math.max(displayPixels, 1);
    }

    /** Moves one axis by {@code delta} and keeps it inside {@code [0, limit]}. */
    public static float move(float position, float delta, float limit) {
        if (limit <= 0f) return 0f;
        float moved = position + delta;
        if (moved < 0f) return 0f;
        if (moved > limit) return limit;
        return moved;
    }

    /**
     * Converts a view-pixel position to the game-window coordinate the game expects.
     *
     * <p>{@code scaleFactor} is the resolution ratio as a fraction (0.75 for 75 %), the same value
     * {@code MinecraftGLSurface.refreshSize} multiplies the display size by.
     */
    public static float toGameCoordinate(float viewPosition, float scaleFactor) {
        if (scaleFactor <= 0f) return viewPosition;
        return viewPosition * scaleFactor;
    }

    /** Inverse of {@link #toGameCoordinate}, for pointer positions that arrive in game coordinates. */
    public static float toViewPosition(float gamePosition, float scaleFactor) {
        if (scaleFactor <= 0f) return gamePosition;
        return gamePosition / scaleFactor;
    }
}

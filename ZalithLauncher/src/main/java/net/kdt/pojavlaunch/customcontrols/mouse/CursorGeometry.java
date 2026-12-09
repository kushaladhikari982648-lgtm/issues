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
     * The view span the pointer may move over: the touchpad's own size.
     *
     * <p>The pointer is drawn on the touchpad, which covers the picture the player sees, so its size is what
     * the pointer must be able to traverse. The resolution scale must not enter this: the game window is
     * {@code viewSize * scaleFactor}, so a view-space limit derived from it stops the cursor at
     * {@code scaleFactor²} of the screen (56 % at the 75 % default) and, above 100 %, lets the pointer leave
     * the picture altogether.
     *
     * <p>{@code fallbackPixels} is only used until the view has been laid out.
     */
    public static float limit(int viewPixels, int fallbackPixels) {
        if (viewPixels > 1) return viewPixels;
        if (fallbackPixels > 1) return fallbackPixels;
        return 1f;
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
     * {@code MinecraftGLSurface.refreshSize} multiplies the display size by. The result is then clamped to the
     * game window: a rounding difference of one pixel must not put the cursor outside the GUI Minecraft is
     * hit-testing (that loses clicks on buttons at the screen edge).
     */
    public static float toGameCoordinate(float viewPosition, float gameWindowSize, float scaleFactor) {
        float coordinate = position((double) viewPosition, scaleFactor);
        if (gameWindowSize <= 0f) return coordinate;
        float max = gameWindowSize - 1f;
        if (coordinate < 0f) return 0f;
        if (coordinate > max) return max;
        return coordinate;
    }

    private static float position(double value, float scaleFactor) {
        if (scaleFactor <= 0f) return (float) value;
        return (float) (value * scaleFactor);
    }

    /** Inverse of {@link #toGameCoordinate}, for pointer positions that arrive in game coordinates. */
    public static float toViewPosition(float gamePosition, float scaleFactor) {
        if (scaleFactor <= 0f) return gamePosition;
        return gamePosition / scaleFactor;
    }
}

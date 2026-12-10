package net.kdt.pojavlaunch.customcontrols.mouse;

/**
 * Which touch processor owns a finger while the game is running.
 *
 * <p>Two independent pieces of state describe the mouse:
 *
 * <ul>
 *   <li>Minecraft's grab state ({@code CallbackBridge.isGrabbing()}) — "the game owns the pointer".</li>
 *   <li>Whether the virtual mouse is actually drawn ({@link AbstractTouchpad#isPointerVisible()}).</li>
 * </ul>
 *
 * <p>They are delivered by different callbacks and can disagree for a frame or, when a grab change is
 * missed (activity recreated while the game was grabbing, a launch that starts with the virtual mouse on),
 * for much longer. The old routing only looked at the grab state: with a visible pointer and a stale
 * "grabbing" flag, every finger movement went to the in-game processor, which moves Minecraft's own cursor
 * but never the drawn glyph. The player sees a cursor that does not follow the finger.
 *
 * <p>So visibility wins: if the pointer is on screen, the finger moves it. Plain arithmetic so it can be
 * checked on a desktop JVM by CompatibilityChecks.
 */
public final class TouchRouting {
    private TouchRouting() {}

    /**
     * @param grabbing          Minecraft's grab state
     * @param touchpadDisplayed whether the virtual mouse is currently shown
     * @return true when the touch should move the virtual mouse instead of the camera
     */
    public static boolean useVirtualMouse(boolean grabbing, boolean touchpadDisplayed) {
        return touchpadDisplayed || !grabbing;
    }

    /**
     * The multiplier applied to a finger movement for the "Mouse Speed" setting, in percent.
     *
     * <p>The slider never offers less than 25 %, so a zero (or negative) value can only come from an old or
     * damaged preference file — and it multiplies every movement to zero: a visible cursor that never moves.
     * Such a value falls back to the 100 % default instead of freezing the pointer.
     */
    public static float speedFactor(int percent) {
        if (percent <= 0) return 1f;
        return percent / 100f;
    }
}

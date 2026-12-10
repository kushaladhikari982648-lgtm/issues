"""Virtual mouse cursor: the pointer must live in one coordinate space.

The touchpad stores and draws the pointer in view pixels, while the game is addressed in game-window
coordinates (the display size multiplied by the resolution scale). 1.0.4 clamped the pointer to
`gameWindow * scaleFactor` - a third of the screen at the 75 % default - so the cursor stopped before the
right and bottom edges. These tests pin the split so it cannot come back.

The arithmetic itself is compiled and executed for real by CompatibilityChecks
(tests/java/CursorGeometryTest.java); this file guards the wiring around it.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MOUSE = ROOT / 'ZalithLauncher/src/main/java/net/kdt/pojavlaunch/customcontrols/mouse'
TOUCHPAD = MOUSE / 'Touchpad.java'
GEOMETRY = MOUSE / 'CursorGeometry.java'


class CursorGeometryTests(unittest.TestCase):
    def setUp(self):
        self.touchpad = TOUCHPAD.read_text(encoding='utf-8')
        self.geometry = GEOMETRY.read_text(encoding='utf-8')

    def test_pointer_is_clamped_in_view_pixels_not_game_pixels(self):
        # The regression: the clamp multiplied the game window by the scale factor a second time.
        self.assertNotIn('windowWidth() * AllStaticSettings.scaleFactor', self.touchpad)
        self.assertNotIn('windowHeight() * AllStaticSettings.scaleFactor', self.touchpad)
        # The span is the touchpad's own size: the picture it covers, at any resolution scale.
        self.assertIn('CursorGeometry.limit(getWidth(), currentDisplayMetrics.widthPixels)', self.touchpad)
        self.assertIn('CursorGeometry.limit(getHeight(), currentDisplayMetrics.heightPixels)', self.touchpad)
        span = re.search(r'public static float limit\(int viewPixels, int fallbackPixels\)\s*\{(.*?)\n    \}',
                         self.geometry, re.S).group(1)
        self.assertIn('if (viewPixels > 1) return viewPixels;', span)
        # Above 100 % the game window is bigger than the screen; it must not become the pointer span.
        self.assertNotIn('gameWindowPixels', span)
        # The glyph may hang over the right/bottom edge so it stays fully reachable.
        self.assertIn('spanX() + glyphWidth()', self.touchpad)
        self.assertIn('spanY() + glyphHeight()', self.touchpad)

    def test_scale_factor_is_applied_exactly_once_per_axis_on_send(self):
        send = re.search(r'private void sendMousePosition\(\)\s*\{(.*?)\}', self.touchpad, re.S).group(1)
        # Once per axis: one conversion, at the moment the position leaves the view.
        self.assertEqual(2, send.count('AllStaticSettings.scaleFactor'))
        self.assertEqual(2, send.count('CursorGeometry.toGameCoordinate'))
        # Each axis is also clamped to the game window the click is hit-tested against.
        self.assertEqual(2, send.count('CallbackBridge.windowWidth') + send.count('CallbackBridge.windowHeight'))
        for axis in ('mMouseX', 'mMouseY'):
            self.assertIn(axis, send)

    def test_motion_goes_through_the_shared_helpers(self):
        motion = re.search(r'public void applyMotionVector\(float x, float y\)\s*\{(.*?)\n    \}',
                           self.touchpad, re.S).group(1)
        self.assertIn('CursorGeometry.move(mMouseX', motion)
        self.assertIn('CursorGeometry.move(mMouseY', motion)
        # Speed is still the user's setting, not folded into the geometry - but it goes through the
        # TouchRouting guard so a damaged 0 % cannot multiply every movement to zero.
        self.assertIn('TouchRouting.speedFactor(AllSettings.getMouseSpeed().getValue())', motion)

    def test_pointer_starts_in_the_middle_of_the_picture(self):
        enable = re.search(r'private void _enable\(\)\s*\{(.*?)\}', self.touchpad, re.S).group(1)
        # Centre of the visible span, not of the glyph-inflated limit (which would start it off-centre).
        self.assertIn('spanX() / 2f', enable)
        self.assertIn('spanY() / 2f', enable)

    def test_position_is_reclamped_when_the_span_changes(self):
        # Rotation, a resolution change or a new pointer size can leave the stored position outside the new
        # span; the next drag would then appear to do nothing.
        self.assertIn('protected void onSizeChanged(int w, int h, int oldw, int oldh)', self.touchpad)
        self.assertIn('clampPointerToSpan();', self.touchpad)
        clamp = re.search(r'private void clampPointerToSpan\(\)\s*\{(.*?)\n    \}', self.touchpad, re.S).group(1)
        self.assertIn('CursorGeometry.move(mMouseX, 0f, spanX())', clamp)
        self.assertIn('CursorGeometry.move(mMouseY, 0f, spanY())', clamp)
        # A new drawable changes the glyph overflow that is part of the limit.
        update = re.search(r'public void updateMouseDrawable\(\)\s*\{(.*?)\n    \}', self.touchpad, re.S).group(1)
        self.assertIn('clampPointerToSpan();', update)

    def test_tapping_with_the_virtual_mouse_clicks_in_place(self):
        gui = (MOUSE / 'InGUIEventProcessor.java').read_text(encoding='utf-8')
        down = re.search(r'case MotionEvent\.ACTION_DOWN:(.*?)break;', gui, re.S).group(1)
        # The pointer is only moved to the touch point when the touchpad is hidden.
        self.assertIn('if(!touchpadDisplayed())', down)
        self.assertIn('sendTouchCoordinates', down)
        self.assertLess(down.index('if(!touchpadDisplayed())'), down.index('sendTouchCoordinates'))
        # A tap with the touchpad on screen uses the pointer's current position for the click.
        up = gui[gui.index('case MotionEvent.ACTION_UP:'):]
        self.assertIn('CallbackBridge.mouseX, CallbackBridge.mouseY', up)

    def test_geometry_module_has_no_android_dependency(self):
        # It is compiled and run on a desktop JVM by CI, so it must stay plain Java.
        self.assertNotIn('import android', self.geometry)
        self.assertNotIn('import androidx', self.geometry)
        self.assertIn('public final class CursorGeometry', self.geometry)

    def test_jvm_test_imports_the_package_class(self):
        # CursorGeometry lives in a named package while the test is in the default one: without the import
        # javac fails with "cannot find symbol", which is how this was caught once already.
        jvm_test = (ROOT / 'tests/java/CursorGeometryTest.java').read_text(encoding='utf-8')
        self.assertIn('import net.kdt.pojavlaunch.customcontrols.mouse.CursorGeometry;', jvm_test)

    def test_ci_runs_the_jvm_test(self):
        workflow = (ROOT / '.github/workflows/android.yml').read_text(encoding='utf-8')
        self.assertIn('CursorGeometry.java tests/java/CursorGeometryTest.java', workflow)
        self.assertIn('java -cp "$RUNNER_TEMP/cursor-tests" CursorGeometryTest', workflow)


class TouchRoutingTests(unittest.TestCase):
    """A cursor that is drawn but never moves: the finger reaches the wrong processor, or speed is zero."""

    def setUp(self):
        self.routing = (MOUSE / 'TouchRouting.java').read_text(encoding='utf-8')
        self.surface = (ROOT / 'ZalithLauncher/src/main/java/net/kdt/pojavlaunch/MinecraftGLSurface.java'
                        ).read_text(encoding='utf-8')
        self.gui = (MOUSE / 'InGUIEventProcessor.java').read_text(encoding='utf-8')
        self.touchpad = TOUCHPAD.read_text(encoding='utf-8')

    def test_visibility_wins_over_a_stale_grab_flag(self):
        # Mirror the pure rule: the drawn pointer must own the finger at all times.
        def use_virtual_mouse(grabbing, displayed):
            return displayed or not grabbing
        self.assertTrue(use_virtual_mouse(True, True))
        self.assertTrue(use_virtual_mouse(False, True))
        self.assertFalse(use_virtual_mouse(True, False))
        self.assertTrue(use_virtual_mouse(False, False))
        # ...and the Java has exactly that rule, not "grabbing ? in-game : GUI".
        self.assertIn('return touchpadDisplayed || !grabbing;', self.routing)
        pick = re.search(r'private TouchEventProcessor pickEventProcessor\(boolean isGrabbing\)\s*\{(.*?)\n    \}',
                         self.surface, re.S).group(1)
        self.assertIn('TouchRouting.useVirtualMouse(isGrabbing, mInGUIProcessor.isTouchpadDisplayed())', pick)
        self.assertNotIn('isGrabbing ? mIngameProcessor : mInGUIProcessor', pick)

    def test_every_touch_is_routed_against_the_current_state(self):
        # The grab flag is cached from a frame callback; routing must not wait for the next change to notice
        # that the pointer appeared or disappeared, so the choice is made per touch.
        self.assertIn('TouchEventProcessor currentTouchProcessor()', self.surface)
        touch = re.search(r'public boolean onTouchEvent\(MotionEvent e\)\s*\{(.*?)\n    \}', self.surface, re.S).group(1)
        self.assertIn('currentTouchProcessor().processTouchEvent(e)', touch)
        self.assertNotIn('mCurrentTouchProcessor.processTouchEvent(e)', touch)
        helper = re.search(r'private TouchEventProcessor currentTouchProcessor\(\)\s*\{(.*?)\n    \}',
                           self.surface, re.S).group(1)
        self.assertIn('pickEventProcessor(CallbackBridge.isGrabbing())', helper)
        # Switching mid-stream must not leave a held mouse button behind.
        self.assertIn('cancelPendingActions()', helper)

    def test_the_render_view_asks_whether_the_pointer_is_actually_drawn(self):
        self.assertIn('public boolean isTouchpadDisplayed()', self.gui)
        # getDisplayState() is only what the pointer *should* be; routing must follow what is drawn, so that
        # a touch never moves an invisible pointer while the player looks at the game's own cursor.
        displayed = re.search(r'public boolean isTouchpadDisplayed\(\)\s*\{(.*?)\n    \}', self.gui, re.S).group(1)
        self.assertIn('return touchpadDisplayed();', displayed)
        # ...and the private predicate it delegates to is the drawn state, not the intended one.
        predicate = re.search(r'private boolean touchpadDisplayed\(\)\s*\{(.*?)\n    \}', self.gui, re.S).group(1)
        self.assertIn('mTouchpad.isPointerVisible()', predicate)
        self.assertNotIn('getDisplayState()', predicate)
        self.assertIn('return getVisibility() == VISIBLE;', self.touchpad)
        abstract = (MOUSE / 'AbstractTouchpad.java').read_text(encoding='utf-8')
        self.assertIn('default boolean isPointerVisible()', abstract)

    def test_zero_mouse_speed_cannot_freeze_the_pointer(self):
        self.assertIn('if (percent <= 0) return 1f;', self.routing)
        self.assertIn('return percent / 100f;', self.routing)
        # The touchpad multiplies through the guarded helper, not the raw setting.
        self.assertIn('TouchRouting.speedFactor(AllSettings.getMouseSpeed().getValue())', self.touchpad)
        self.assertNotIn('getMouseSpeed().getValue() / 100f', self.touchpad)

    def test_a_missed_grab_change_is_repaired_on_focus(self):
        grab = re.search(r'public void onGrabState\(boolean isGrabbing\)\s*\{(.*?)\n    \}', self.touchpad, re.S).group(1)
        self.assertIn('updateGrabState(isGrabbing)', grab)
        self.assertIn('onWindowFocusChanged(boolean hasWindowFocus)', self.touchpad)
        sync = re.search(r'private void syncWithGrabState\(\)\s*\{(.*?)\n    \}', self.touchpad, re.S).group(1)
        # Only a pointer that is supposed to be visible is restored, and never while the game owns the mouse.
        self.assertIn('mDisplayState', sync)
        self.assertIn('CallbackBridge.isGrabbing()', sync)
        self.assertIn('_enable()', sync)

    def test_ci_runs_the_routing_test(self):
        workflow = (ROOT / '.github/workflows/android.yml').read_text(encoding='utf-8')
        self.assertIn('TouchRouting.java tests/java/TouchRoutingTest.java', workflow)
        self.assertIn('java -cp "$RUNNER_TEMP/touch-routing-tests" TouchRoutingTest', workflow)
        jvm_test = (ROOT / 'tests/java/TouchRoutingTest.java').read_text(encoding='utf-8')
        self.assertIn('import net.kdt.pojavlaunch.customcontrols.mouse.TouchRouting;', jvm_test)


class CursorDrawableTests(unittest.TestCase):
    """A missing or undecodable custom cursor used to leave the touchpad with a null drawable."""

    def setUp(self):
        self.touchpad = TOUCHPAD.read_text(encoding='utf-8')

    def test_undecodable_custom_cursor_falls_back_to_the_builtin_pointer(self):
        update = re.search(r'public void updateMouseDrawable\(\)\s*\{(.*?)\n    \}',
                           self.touchpad, re.S).group(1)
        self.assertIn('ZHTools.customMouse(getContext())', update)
        self.assertIn('if (drawable == null)', update)
        self.assertIn('R.drawable.ic_mouse_pointer', update)
        # init() no longer relies on an assert that only runs in debug builds.
        self.assertNotIn('assert mMousePointerDrawable != null', self.touchpad)

    def test_draw_and_measure_tolerate_a_missing_or_empty_drawable(self):
        on_draw = re.search(r'protected void onDraw\(Canvas canvas\)\s*\{(.*?)\n    \}',
                            self.touchpad, re.S).group(1)
        self.assertIn('if (mMousePointerDrawable == null) return;', on_draw)
        scale = re.search(r'public void updateMouseScale\(\)\s*\{(.*?)\n    \}',
                          self.touchpad, re.S).group(1)
        # Intrinsic size of -1 would make resizeWithRatio produce negative bounds (an invisible pointer).
        self.assertIn('if (width <= 0 || height <= 0) return;', scale)
        self.assertIn('if (mousescale.width < 1 || mousescale.height < 1) return;', scale)


if __name__ == '__main__':
    unittest.main()

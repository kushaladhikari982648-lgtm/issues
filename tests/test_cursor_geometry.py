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
        # Speed is still the user's setting, not folded into the geometry.
        self.assertIn('AllSettings.getMouseSpeed().getValue() / 100f', motion)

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

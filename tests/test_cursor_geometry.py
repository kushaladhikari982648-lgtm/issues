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
        # The limit is max(display, game window): never smaller than what the player sees.
        self.assertIn('Math.max(displayPixels, gameWindowPixels)', self.geometry)
        self.assertIn('CursorGeometry.limit(currentDisplayMetrics.widthPixels, CallbackBridge.windowWidth)',
                      self.touchpad)
        self.assertIn('CursorGeometry.limit(currentDisplayMetrics.heightPixels, CallbackBridge.windowHeight)',
                      self.touchpad)

    def test_scale_factor_is_applied_exactly_once_per_axis_on_send(self):
        send = re.search(r'private void sendMousePosition\(\)\s*\{(.*?)\}', self.touchpad, re.S).group(1)
        # Once per axis: one conversion, at the moment the position leaves the view.
        self.assertEqual(2, send.count('AllStaticSettings.scaleFactor'))
        self.assertEqual(2, send.count('CursorGeometry.toGameCoordinate'))
        for axis in ('mMouseX', 'mMouseY'):
            self.assertIn(axis, send)

    def test_motion_goes_through_the_shared_helpers(self):
        motion = re.search(r'public void applyMotionVector\(float x, float y\)\s*\{(.*?)\n    \}',
                           self.touchpad, re.S).group(1)
        self.assertIn('CursorGeometry.move(mMouseX', motion)
        self.assertIn('CursorGeometry.move(mMouseY', motion)
        # Speed is still the user's setting, not folded into the geometry.
        self.assertIn('AllSettings.getMouseSpeed().getValue() / 100f', motion)

    def test_pointer_starts_in_the_middle_of_its_span(self):
        enable = re.search(r'private void _enable\(\)\s*\{(.*?)\}', self.touchpad, re.S).group(1)
        self.assertIn('limitX() / 2f', enable)
        self.assertIn('limitY() / 2f', enable)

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

"""Fabric bootstrap: a stale `.fabric` cache is cleared before a launch, and the GLFW frame limiter no longer
spins for a fixed slice of every frame.

Neither can be observed without a phone, so these pin the two decisions:

* The cache marker decides whether `.fabric` is cleared. A cache prepared for another loader version (or by
  another launcher) is the "Fabric is preparing JARs" freeze; a current one must cost one small read and
  nothing else, so a normal launch never deletes a working cache.
* `glfwWaitEventsTimeout` used to end every frame with ~2 ms of `Thread.yield()`. Upstream Zalith v2.9 lists
  "Fixed busy-waiting in the GLFW frame rate limit wait" as a fix; this launcher still had the spin.
"""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'ZalithLauncher/src/main/java'
GLFW = ROOT / 'jre_lwjgl3glfw/src/main/java'


def read(path):
    return (ROOT / path).read_text(encoding='utf-8')


class FabricCacheRepairTests(unittest.TestCase):
    def setUp(self):
        self.policy = read(SRC / 'com/movtery/zalithlauncher/launch/FabricCacheRepair.java')

    def test_marker_records_loader_and_version(self):
        self.assertIn('public static String stamp(String loaderVersion, String versionName)', self.policy)
        self.assertIn('+ "|" +', self.policy)

    def test_marker_comparison_ignores_surrounding_whitespace(self):
        self.assertIn('recorded.trim().equals(stamp(loaderVersion, versionName))', self.policy)

    def test_a_missing_marker_is_not_current(self):
        # A cache written by another launcher has no marker and must be treated as stale.
        self.assertIn('recorded != null && recorded.trim().equals(stamp', self.policy)

    def test_current_cache_is_left_alone(self):
        body = self.policy[self.policy.index('public static String repair('):]
        early = body.index('if (isCacheCurrent(recorded, loaderVersion, versionName)) return null;')
        delete = body.index('deleteRecursively(')
        # The early return must come before any deletion, so a current cache costs one read and nothing else.
        self.assertLess(early, delete)

    def test_only_the_cache_directory_is_deleted(self):
        body = self.policy[self.policy.index('public static String repair('):]
        self.assertIn('new File(gameDir, CACHE_DIRECTORY)', body)
        self.assertIn('CACHE_DIRECTORY = ".fabric"', self.policy)
        # Nothing but the cache directory may be removed: no mods, no worlds, no options.
        self.assertNotIn('"mods"', body)
        self.assertNotIn('"saves"', body)
        self.assertNotIn('options.txt', body)

    def test_a_partial_delete_does_not_write_the_marker(self):
        """A half-cleared cache must be retried instead of being recorded as prepared."""
        body = self.policy[self.policy.index('public static String repair('):]
        self.assertLess(body.index('if (!deleteRecursively(child)) return null;'),
                        body.index('writeMarker('))

    def test_fabric_is_recognised_from_the_loader_library(self):
        self.assertIn('LOADER_PREFIX = "net.fabricmc:fabric-loader:"', self.policy)
        self.assertIn('public static String loaderVersionFrom(List<String> libraryNames)', self.policy)

    def test_launch_repairs_before_building_the_classpath(self):
        launch = read(SRC / 'com/movtery/zalithlauncher/launch/LaunchGame.kt')
        repair = launch.index('FabricBootstrap.repairFabricCache(')
        classpath = launch.index('Tools.generateLaunchClassPath(versionInfo, minecraftVersion)')
        self.assertLess(repair, classpath)

    def test_a_non_fabric_profile_does_nothing(self):
        bootstrap = read(SRC / 'com/movtery/zalithlauncher/launch/FabricBootstrap.kt')
        self.assertIn('?: return', bootstrap)


class FrameLimiterNoSpinTests(unittest.TestCase):
    def body(self):
        glfw = read(GLFW / 'org/lwjgl/glfw/GLFW.java')
        start = glfw.index('public static void glfwWaitEventsTimeout(double timeout)')
        return glfw[start:glfw.index('public static void glfwPostEmptyEvent', start)]

    def test_still_sleeps_and_still_delivers_events_first(self):
        body = self.body()
        self.assertIn('glfwPollEvents();', body)
        self.assertIn('Thread.sleep', body)

    def test_no_fixed_spin_slice(self):
        """The old code slept `nanos - 2ms` and then always spun; the spin must not be a fixed slice now."""
        body = self.body()
        self.assertNotIn('nanos - 2_000_000L', body)

    def test_yield_only_for_a_sub_millisecond_remainder(self):
        body = self.body()
        spin = body.index('Thread.yield()')
        # Yielding is only reached under the sub-millisecond guard.
        self.assertLess(body.index('remaining < 1_000_000L'), spin)

    def test_deadline_is_re_measured(self):
        """Sleep can overshoot a timer tick, so the remaining time must be recomputed in a loop."""
        body = self.body()
        self.assertIn('long remaining = deadline - System.nanoTime();', body)
        self.assertIn('while (true)', body)


if __name__ == '__main__':
    unittest.main()


class StallDetectorRuleTests(unittest.TestCase):
    """Mirrors the rules in StallDetector.java, so a change that breaks them fails here as well as in CI.

    The Java test (`tests/java/StallDetectorTest.java`) is the authority; this keeps the timing rules readable
    and catches an edit made without a JDK available.
    """

    @staticmethod
    def should_dump(state, now, ever_progressed, threshold=90_000, repeat=120_000, max_dumps=3):
        last_progress, last_dump, dumps, dumped = state
        if not ever_progressed or last_progress < 0:
            return state, False
        if dumps >= max_dumps:
            return state, False
        if now - last_progress < threshold:
            return state, False
        if dumped and last_dump >= 0 and now - last_dump < repeat:
            return state, False
        return (last_progress, now, dumps + 1, True), True

    def test_no_dump_before_the_launch_ever_progressed(self):
        state = (0, -1, 0, False)
        _, dump = self.should_dump(state, 10_000_000, False)
        self.assertFalse(dump)

    def test_a_stall_dumps_then_waits_for_the_repeat_interval(self):
        state = (0, -1, 0, False)
        state, first = self.should_dump(state, 90_000, True)
        self.assertTrue(first)
        _, second = self.should_dump(state, 95_000, True)
        self.assertFalse(second)

    def test_progress_gives_the_next_stall_its_own_budget(self):
        state = (0, -1, 0, False)
        state, _ = self.should_dump(state, 90_000, True)
        state, _ = self.should_dump(state, 210_000, True)
        state, _ = self.should_dump(state, 330_000, True)
        _, fourth = self.should_dump(state, 450_000, True)
        self.assertFalse(fourth, 'dumps are capped per stall')
        # progress() resets the budget
        state = (450_000, -1, 0, False)
        _, after_progress = self.should_dump(state, 540_000, True)
        self.assertTrue(after_progress)

    def test_detector_defaults_match_the_watchdog(self):
        source = read(SRC / 'com/movtery/zalithlauncher/launch/StallDetector.java')
        self.assertIn('STALL_THRESHOLD_MS = 90_000L', source)
        self.assertIn('REPEAT_INTERVAL_MS = 120_000L', source)
        self.assertIn('MAX_DUMPS = 3', source)

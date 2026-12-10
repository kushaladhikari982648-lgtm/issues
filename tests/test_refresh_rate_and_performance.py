"""Highest-refresh-rate setting and the performance profile.

The setting itself cannot be exercised without a phone panel, so these tests pin the parts that decide what
the launcher asks Android for and what it tells Minecraft, and the pure JVM policy (built and run for real by
CompatibilityChecks in CI).
"""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'ZalithLauncher/src/main/java'
GLFW = ROOT / 'jre_lwjgl3glfw/src/main/java'
RES = ROOT / 'ZalithLauncher/src/main/res'


def read(path):
    return (ROOT / path).read_text(encoding='utf-8')


class RefreshRateSettingTests(unittest.TestCase):
    def test_video_settings_has_a_highest_refresh_rate_switch(self):
        root = ET.parse(RES / 'layout/settings_fragment_video.xml').getroot()
        ids = [e.get('{http://schemas.android.com/apk/res/android}id', '').split('/')[-1]
               for e in root.iter()]
        for control in ('highest_refresh_rate_layout', 'highest_refresh_rate_title',
                        'highest_refresh_rate_summary', 'highest_refresh_rate'):
            self.assertIn(control, ids)
        # Exactly one switch, so the row cannot be toggled from two places.
        self.assertEqual(1, ids.count('highest_refresh_rate'))
        switches = [e for e in root.iter()
                    if e.get('{http://schemas.android.com/apk/res/android}id', '').endswith('/highest_refresh_rate')]
        self.assertEqual('Switch', switches[0].tag)
        self.assertEqual('@string/setting_highest_refresh_rate_title',
                         next(e for e in root.iter()
                              if e.get('{http://schemas.android.com/apk/res/android}id', '').endswith(
                                  '/highest_refresh_rate_title')).get(
                             '{http://schemas.android.com/apk/res/android}text'))

    def test_setting_is_saved_and_bound_to_the_switch(self):
        settings = read('ZalithLauncher/src/main/java/com/movtery/zalithlauncher/setting/AllSettings.kt')
        self.assertIn('val forceHighestRefreshRate = BooleanSettingUnit("force_highest_refresh_rate", false)', settings)
        fragment = read('ZalithLauncher/src/main/java/com/movtery/zalithlauncher/ui/fragment/settings/'
                        'VideoSettingsFragment.kt')
        self.assertIn('AllSettings.forceHighestRefreshRate', fragment)
        self.assertIn('binding.highestRefreshRateLayout', fragment)
        self.assertIn('binding.highestRefreshRate', fragment)
        # The row reports what the panel really offers instead of promising frames.
        self.assertIn('showRefreshRateResult', fragment)
        strings = read('ZalithLauncher/src/main/res/values/strings.xml')
        for name in ('setting_highest_refresh_rate_title', 'setting_highest_refresh_rate_desc',
                     'setting_highest_refresh_rate_applied', 'setting_highest_refresh_rate_no_faster_mode'):
            self.assertIn('name="%s"' % name, strings)

    def test_game_window_requests_the_mode_and_reapplies_on_focus(self):
        controller = read('ZalithLauncher/src/main/java/com/movtery/zalithlauncher/utils/platform/'
                          'DisplayRefreshController.java')
        self.assertIn('preferredDisplayModeId', controller)
        self.assertIn('setFrameRate(', controller)
        self.assertIn('getSupportedModes()', controller)
        activity = read('ZalithLauncher/src/main/java/net/kdt/pojavlaunch/MainActivity.java')
        self.assertIn('DisplayRefreshController.reapply(this);', activity)
        # onCreate, onResume and the focus change all re-apply: vendors drop the mode when backgrounded.
        self.assertGreaterEqual(activity.count('DisplayRefreshController.reapply(this)'), 3)
        self.assertIn('if (hasFocus) DisplayRefreshController.reapply(this);', activity)
        surface = read('ZalithLauncher/src/main/java/net/kdt/pojavlaunch/MinecraftGLSurface.java')
        self.assertIn('DisplayRefreshController.applySurfaceFrameRate(surface);', surface)

    def test_minecraft_is_not_left_thinking_every_screen_is_60hz(self):
        glfw = read('jre_lwjgl3glfw/src/main/java/org/lwjgl/glfw/GLFW.java')
        self.assertIn('PROP_REFRESH_RATE = "glfwstub.refreshRate"', glfw)
        self.assertIn('internalChangeMonitorRefreshRate', glfw)
        self.assertNotIn('mGLFWVideoMode.REFRESHRATE, 60);', glfw)
        launch = read('ZalithLauncher/src/main/java/net/kdt/pojavlaunch/utils/JREUtils.java')
        self.assertIn('"-Dglfwstub.refreshRate="', launch)
        # The classes reach the APK through the Gradle build, not only through the committed prebuilt jar.
        gradle = read('ZalithLauncher/build.gradle.kts')
        prebuild = gradle.split('tasks.named("preBuild")')[1].split('}')[0]
        self.assertIn('dependsOn(":jre_lwjgl3glfw:jar")', prebuild)
        self.assertIn('dependsOn(":jre_lwjgl3glfw:stubJar")', prebuild)
        self.assertIn('DisplayRefreshPolicy.reportedRefreshRate(', launch)
        tools = read('ZalithLauncher/src/main/java/net/kdt/pojavlaunch/Tools.java')
        self.assertIn('currentDisplayMetricsRefreshHz = activity.getWindowManager()', tools)

    def test_fps_limit_is_raised_only_when_it_would_bound_the_panel(self):
        surface = read('ZalithLauncher/src/main/java/net/kdt/pojavlaunch/MinecraftGLSurface.java')
        self.assertIn('PerformanceProfile.frameRateLimit(', surface)
        self.assertIn('FpsLimitStore.save(gameDir, configuredLimit);', surface)
        self.assertIn('PerformanceProfile.restoredLimit(', surface)
        profile = read('ZalithLauncher/src/main/java/com/movtery/zalithlauncher/launch/PerformanceProfile.java')
        self.assertIn('MINECRAFT_UNLIMITED_FPS = 260', profile)
        # Raising the limit must not happen with V-Sync on, where the game forces 60 FPS anyway.
        self.assertIn('if (forceVsync || !highestRefresh || panelHz < 60f) return 0;', profile)


class SettingsScrollTests(unittest.TestCase):
    """Touching a slider must not scroll the settings page (the page jumped to the top on every press)."""

    def test_settings_pages_use_the_focus_filtering_scroll_view(self):
        for name in ('control', 'game', 'launcher', 'video', 'experimental'):
            root = ET.parse(RES / ('layout/settings_fragment_%s.xml' % name)).getroot()
            # The root itself must be the filtering ScrollView, not a plain one wrapping it.
            self.assertEqual('com.movtery.zalithlauncher.ui.view.NoFocusScrollView', root.tag, name)
            # It must really be a ScrollView subclass, or the layout changes behaviour.
            source = read('ZalithLauncher/src/main/java/com/movtery/zalithlauncher/ui/view/NoFocusScrollView.kt')
            self.assertIn(') : ScrollView(context, attrs, defStyleAttr)', source)

    def test_focus_driven_scrolling_is_filtered(self):
        source = read('ZalithLauncher/src/main/java/com/movtery/zalithlauncher/ui/view/NoFocusScrollView.kt')
        # Both paths ScrollView uses to reveal a focused child are neutralised ...
        self.assertIn('override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect?): Int', source)
        self.assertIn('override fun requestChildRectangleOnScreen(', source)
        self.assertIn('if (!isEditTextFocused(this)) return 0', source)
        self.assertIn('if (!isEditTextFocused(this)) return false', source)
        # ... while an EditText keeps its row on screen, because the keyboard would cover it.
        self.assertIn('view.findFocus() is EditText', source)


class PerformanceProfileTests(unittest.TestCase):
    def test_one_default_jvm_set_is_added_to_every_launch(self):
        profile = read('ZalithLauncher/src/main/java/com/movtery/zalithlauncher/launch/PerformanceProfile.java')
        # The set players asked for: Parallel GC with a 50 ms goal, a growth ratio, deduplication, headless AWT.
        for flag in ('"-XX:+UseParallelGC"', '"-XX:MaxGCPauseMillis=50"', '"-XX:GCTimeRatio=4"',
                     '"-XX:-UseAdaptiveSizePolicy"', '"-XX:+UseStringDeduplication"',
                     '"-Djava.awt.headless=true"'):
            self.assertIn(flag, profile)
        # LowMemoryProfile must not add the deduplication flag a second time.
        low = read('ZalithLauncher/src/main/java/com/movtery/zalithlauncher/launch/LowMemoryProfile.kt')
        self.assertNotIn('args.add("-XX:+UseStringDeduplication")', low)
        # Nor a second PerfDisableSharedMem (PerformanceProfile.getRenderThreadJvmArgs adds it).
        self.assertNotIn('args.add("-XX:+PerfDisableSharedMem")', low)
        launch = read('ZalithLauncher/src/main/java/net/kdt/pojavlaunch/utils/JREUtils.java')
        self.assertIn('PerformanceProfile.getJvmArgs(', launch)
        self.assertIn('PerformanceProfile.getRenderThreadJvmArgs(userArgs, needsAwt)', launch)
        # The external-display (Caciocavallo) launch keeps a real AWT and must not be made headless.
        args = read('ZalithLauncher/src/main/java/com/movtery/zalithlauncher/launch/LaunchArgs.kt')
        self.assertIn('"-Djava.awt.headless=false"', args)
        self.assertIn('PerformanceProfile.needsAwt', launch)

    @unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'JDK required; executed in CI')
    def test_modern_options_repair_for_sdl_and_vulkan_launches(self):
        with tempfile.TemporaryDirectory() as out:
            compiled = subprocess.run(['javac', '--release', '8', '-d', out,
                            str(SRC / 'com/movtery/zalithlauncher/launch/PerformanceProfile.java'),
                            str(SRC / 'com/movtery/zalithlauncher/launch/ModernOptionsRepair.java'),
                            str(ROOT / 'tests/java/ModernOptionsRepairTest.java')],
                            capture_output=True, text=True)
            # Surface the compiler's own message: the CI annotation only shows this assertion otherwise.
            self.assertEqual(0, compiled.returncode,
                             'javac failed: ' + compiled.stdout.replace('\n', ' | ') + ' / ' +
                             compiled.stderr.replace('\n', ' | '))
            run = subprocess.run(['java', '-ea', '-cp', out, 'ModernOptionsRepairTest'],
                                 capture_output=True, text=True, timeout=60)
            self.assertEqual(0, run.returncode, run.stdout.replace('\n', ' | ') + run.stderr.replace('\n', ' | '))

    def test_26_3_and_vulkan_launches_repair_the_saved_limit(self):
        launch = read('ZalithLauncher/src/main/java/com/movtery/zalithlauncher/launch/LaunchGame.kt')
        self.assertIn('if (MinecraftGLSurface.sdlVersion) {', launch)
        self.assertIn('ModernOptionsFiles.repairGameDir(', launch)
        # 26.4 Snapshot 1 defaults to Vulkan, so the SDL pass has to run before the runtime starts.
        self.assertLess(launch.index('ModernOptionsFiles.repairGameDir('), launch.index('launch(activity, account'))

    @unittest.skipUnless(shutil.which('javac') and shutil.which('java'), 'JDK required; executed in CI')
    def test_real_policy_on_both_device_ends(self):
        with tempfile.TemporaryDirectory() as out:
            subprocess.run(['javac', '--release', '8', '-d', out,
                            str(SRC / 'com/movtery/zalithlauncher/launch/PerformanceProfile.java'),
                            str(SRC / 'com/movtery/zalithlauncher/launch/FpsLimitStore.java'),
                            str(SRC / 'com/movtery/zalithlauncher/utils/platform/DisplayRefreshPolicy.java'),
                            str(ROOT / 'tests/java/PerformanceProfileTest.java')], check=True)
            subprocess.run(['java', '-ea', '-cp', out, 'PerformanceProfileTest'], check=True, timeout=60)


class HeapAllocationTests(unittest.TestCase):
    """Modded profiles lag (GC thrash) and crash (OOM) when the default heap stops growing."""

    def setUp(self):
        self.policy = read('ZalithLauncher/src/main/java/net/kdt/pojavlaunch/prefs/HeapAllocationPolicy.java')
        self.prefs = read('ZalithLauncher/src/main/java/net/kdt/pojavlaunch/prefs/LauncherPreferences.java')
        self.settings = read(
            'ZalithLauncher/src/main/java/com/movtery/zalithlauncher/ui/fragment/settings/GameSettingsFragment.kt')
        self.launch = read('ZalithLauncher/src/main/java/net/kdt/pojavlaunch/utils/JREUtils.java')

    def test_the_default_heap_grows_on_large_phones(self):
        # The old table ended with an unconditional 2048, so a 12 GB phone got less than the mods need.
        self.assertNotIn('return 2048; //Default RAM allocation', self.prefs)
        self.assertIn('if (deviceRamMb < 8192) return 2048;', self.policy)
        self.assertIn('return Math.min(MAX_DEFAULT_MB, Math.max(2048, deviceRamMb / 4));', self.policy)
        self.assertIn('public static final int MAX_DEFAULT_MB = 4096;', self.policy)
        # Every value below 8 GB must stay exactly what shipped, so no existing device changes behaviour.
        self.assertIn('public static final int MIN_MB = 296;', self.policy)
        for old in ('448', '656', '696', '936', '1144', '1536'):
            self.assertIn('return ' + old + ';', self.policy)

    def test_the_launcher_uses_the_policy_and_never_a_hard_coded_table(self):
        self.assertIn('HeapAllocationPolicy.defaultAllocationMb(', self.prefs)
        self.assertIn('HeapAllocationPolicy.sliderMaxMb(', self.settings)
        self.assertNotIn('deviceRam - (if (deviceRam < 3064) 800 else 1024)', self.settings)

    def test_a_crash_leaves_a_report_the_crash_screen_can_show(self):
        # ErrorActivity reads jvm_crash_report.log; the JVM has to be told to write it.
        self.assertIn('-XX:ErrorFile=', self.launch)
        self.assertIn('jvm_crash_report.log', self.launch)
        # Out-of-memory is the common modded crash: name it in the log instead of exiting silently.
        self.assertIn('-XX:OnOutOfMemoryError=', self.launch)
        self.assertIn('OUT OF MEMORY', self.launch)
        # A user's own option always wins.
        self.assertIn('startsWith("-XX:ErrorFile")', self.launch)
        self.assertIn('startsWith("-XX:OnOutOfMemoryError")', self.launch)
        # The path must be the game home the crash screen reads from, not a hard-coded /sdcard path.
        self.assertIn('PathManager.DIR_GAME_HOME', self.launch)
        error_activity = read('ZalithLauncher/src/main/java/com/movtery/zalithlauncher/ui/activity/ErrorActivity.kt')
        self.assertIn('jvm_crash_report.log', error_activity)


if __name__ == '__main__':
    unittest.main()

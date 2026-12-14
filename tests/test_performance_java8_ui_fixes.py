"""Regression pins for the FPS, Java 8 runtime and launcher-UI fixes.

Everything here is checked against the production sources: the sandbox has no Android SDK, so the
behaviour is asserted where it lives (native code is additionally executed by
tests/test_native_launch_hardening.py and tests/native/swap_interval_probe.c).
"""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
SRC = ROOT / 'ZalithLauncher/src/main/java'
JNI = ROOT / 'ZalithLauncher/src/main/jni'


def read(path):
    return path.read_text(encoding='utf-8')


class SwapIntervalTests(unittest.TestCase):
    """The BufferQueue-level swap interval is what unlocks FPS on drivers that clamp eglSwapInterval(0)."""

    def setUp(self):
        self.source = read(JNI / 'ctxbridges/swap_interval_no_egl.c')

    def test_window_version_is_a_minimum_not_an_equality(self):
        # common.version is the platform's sizeof(ANativeWindow) and grows every Android release.
        self.assertNotIn('common.version != sizeof(struct ANativeWindow_real)', self.source)
        self.assertIn('offsetof(struct ANativeWindow_real, setSwapInterval)', self.source)
        check = self.source[self.source.index('static int window_prefix_is_usable'):]
        check = check[:check.index('\n}')]
        self.assertIn('>=', check)

    def test_publish_still_forces_the_interval(self):
        slot = read(JNI / 'ctxbridges/window_slot.c')
        self.assertIn('setNativeWindowSwapIntervalForced', slot)
        self.assertIn('FORCE_VSYNC', slot)
        # Every renderer draws into this window, so the poke must not be gated on a renderer option.
        self.assertNotIn('POJAV_VSYNC_IN_ZINK', slot.split('bridge_publish_window')[1])


class ResolutionScaleTests(unittest.TestCase):
    """The game's buffer and glfwstub window size must use the same, current resolution ratio."""

    def setUp(self):
        self.surface = read(SRC / 'net/kdt/pojavlaunch/MinecraftGLSurface.java')
        self.video = read(SRC / 'com/movtery/zalithlauncher/ui/fragment/settings/VideoSettingsFragment.kt')

    def test_refresh_size_reads_the_saved_setting(self):
        body = self.surface[self.surface.index('public void refreshSize()'):]
        body = body[:body.index('\n    }')]
        self.assertIn('resolutionScaleFactor()', body)
        # The stale static snapshot must not be the source of the game's buffer size.
        self.assertNotIn('AllStaticSettings.scaleFactor);', body)
        helper = self.surface[self.surface.index('private float resolutionScaleFactor()'):]
        helper = helper[:helper.index('\n    }')]
        self.assertIn('AllSettings.getResolutionRatio().getValue()', helper)
        self.assertIn('AllStaticSettings.scaleFactor = scale;', helper)

    def test_settings_slider_updates_the_static_copy(self):
        listener = self.video[self.video.index('AllSettings.resolutionRatio,'):]
        listener = listener[:listener.index('}')]
        self.assertIn('AllStaticSettings.scaleFactor = progress / 100f', listener)


class SettingsVisibilityTests(unittest.TestCase):
    """Force V-Sync applies to every launch, so its switch must never become unreachable."""

    def test_force_vsync_row_is_not_hidden_behind_surface_view(self):
        video = read(SRC / 'com/movtery/zalithlauncher/ui/fragment/settings/VideoSettingsFragment.kt')
        body = video[video.index('private fun computeVisibility()'):]
        body = body[:body.index('\n    }')]
        self.assertNotIn('alternateSurface', body)
        self.assertIn('forceVsyncLayout.visibility = View.VISIBLE', body)


class GameMenuOverlayTests(unittest.TestCase):
    """The overlay caches the last FPS text; a recycled view must not stay on "FPS: 0"."""

    def setUp(self):
        self.overlay = read(SRC / 'com/movtery/zalithlauncher/ui/subassembly/view/GameMenuViewWrapper.kt')

    def test_new_overlay_view_resets_the_fps_cache(self):
        init_view = self.overlay[self.overlay.index('override fun initView'):]
        init_view = init_view[:init_view.index('updateInfoText(holder.view)')]
        self.assertIn('lastFpsText = null', init_view)

    def test_hidden_fps_label_is_refilled(self):
        block = self.overlay[self.overlay.index('fpsText.visibility = if (showFPS)'):]
        block = block[:block.index('if (!showFPS)') + 40]
        self.assertIn('if (!showFPS) lastFpsText = null', block)

    def test_newbie_guide_is_shown_on_the_ui_thread(self):
        body = self.overlay[self.overlay.index('private fun startNewbieGuide'):]
        body = body[:body.index('\n    }')]
        self.assertIn('runOnUiThread', body)


class Java8UnpackTests(unittest.TestCase):
    """Java 8 is the only packed runtime: a silently failed unpack200 is a permanently broken Java 8."""

    def setUp(self):
        self.multirt = read(SRC / 'net/kdt/pojavlaunch/multirt/MultiRTUtils.java')
        self.task = read(SRC / 'com/movtery/zalithlauncher/feature/unpack/UnpackJreTask.kt')

    def test_unpack_checks_exit_code_and_output(self):
        body = self.multirt[self.multirt.index('private static void unpack200'):]
        body = body[:body.index('/** Reads a stream')]
        self.assertIn('exitCode != 0', body)
        self.assertIn('throw new IOException', body)
        self.assertIn('redirectErrorStream(true)', body)
        self.assertIn('readCapped', body)
        # A partial jar from an interrupted run must not be accepted as the unpacked archive.
        self.assertIn('jar.exists() && !jar.delete()', body)
        self.assertIn('exitCode != 0 || length <= 0L', body)

    def test_unpack_runs_before_the_version_marker(self):
        body = self.multirt[self.multirt.index('public static void installRuntimeNamedBinpack'):]
        body = body[:body.index('public static String readInternalRuntimeVersion')]
        self.assertLess(body.index('unpack200('), body.index('pojav_version'))
        # The marker write must not be reachable when unpack200 throws.
        marker = body[body.index('unpack200('):]
        self.assertIn('throws IOException', self.multirt[
            self.multirt.index('public static void installRuntimeNamedBinpack'):][:400])

    def test_broken_runtime_is_not_offered_for_launch(self):
        read_body = self.multirt[self.multirt.index('public static Runtime read(String name)'):]
        read_body = read_body[:read_body.index('private static void unpack200')]
        self.assertIn('hasUnpackedArchives(home)', read_body)
        self.assertIn('hasUnpackedPacks(jre.jreName)', self.task)

    def test_unpacker_missing_is_reported(self):
        body = self.multirt[self.multirt.index('private static void unpack200'):]
        body = body[:body.index('/** Reads a stream')]
        self.assertIn('libunpack200.so', body)
        self.assertIn('reinstall the launcher', body)


if __name__ == '__main__':
    unittest.main()

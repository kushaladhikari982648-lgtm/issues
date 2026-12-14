from pathlib import Path
import hashlib
import json
import shutil
import subprocess
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
JNI = ROOT/'ZalithLauncher/src/main/jni'
SRC = ROOT/'ZalithLauncher/src/main/java'

class NativeLaunchHardeningTests(unittest.TestCase):
    @unittest.skipUnless(shutil.which('cc'), 'C compiler required')
    def test_actual_egl_loader_and_surface_state(self):
        with tempfile.TemporaryDirectory() as out:
            executable=str(Path(out)/'egl-probe')
            subprocess.run(['cc','-std=gnu11','-Wall','-Wextra','-Werror','-Wno-unused-function',
                '-DGURKHA_BRIDGE_TEST','-Ddlopen=test_dlopen','-Ddlclose=test_dlclose','-Ddlerror=test_dlerror',
                '-I'+str(ROOT/'tests/native/stubs'),'-I'+str(JNI),str(ROOT/'tests/native/egl_probe.c'),
                *[str(JNI/'ctxbridges'/name) for name in ('egl_loader.c','gl_bridge.c','window_slot.c','window_present.c')],
                '-pthread','-o',executable],check=True)
            for mode in ('missing-provider','missing-symbol','invalid-es','bind-failure','no-config',
                         'context-failure','current-failure','lost-context','lifecycle'):
                subprocess.run([executable,mode],check=True,timeout=15)

    @unittest.skipUnless(shutil.which('javac'), 'JDK required; executed in CI')
    def test_real_java_policy_and_bounded_log_copy(self):
        with tempfile.TemporaryDirectory() as out:
            subprocess.run(['javac','--release','8','-d',out,str(ROOT/'tests/java/NativeLaunchPolicyTest.java'),
                str(SRC/'net/kdt/pojavlaunch/utils/NativeLaunchPolicy.java'),
                str(SRC/'net/kdt/pojavlaunch/utils/RuntimeLibraryPaths.java'),
                str(SRC/'com/movtery/zalithlauncher/utils/file/CompactLogs.java')],check=True)
            subprocess.run(['java','-ea','-cp',out,'NativeLaunchPolicyTest'],check=True)

    @unittest.skipUnless(shutil.which('cc'), 'C compiler required')
    def test_log_buffer_never_reads_beyond_read_result(self):
        with tempfile.TemporaryDirectory() as out:
            exe = str(Path(out)/'log-buffer-probe')
            subprocess.run(['cc','-std=gnu11','-Wall','-Wextra','-Werror','-I'+str(JNI),
                            str(ROOT/'tests/native/log_buffer_probe.c'),'-o',exe],check=True)
            subprocess.run([exe],check=True,timeout=10)

    @unittest.skipUnless(shutil.which('cc'), 'C compiler required')
    def test_buffer_queue_swap_interval_accepts_a_newer_android_window(self):
        """The swap-interval poke must not compare ANativeWindow::common.version for equality.

        That field is the platform's sizeof(ANativeWindow) and grows with each Android release, so an
        equality check rejected every real window and silently left drivers that clamp
        eglSwapInterval(0) vsync-locked (the 'FPS capped on some devices' case).
        """
        with tempfile.TemporaryDirectory() as out:
            exe = str(Path(out)/'swap-interval-probe')
            subprocess.run(['cc','-std=gnu11','-Wall','-Wextra','-Werror','-Wno-unused-function',
                '-I'+str(ROOT/'tests/native/stubs'),'-I'+str(JNI),
                str(ROOT/'tests/native/swap_interval_probe.c'),'-o',exe],check=True)
            subprocess.run([exe],check=True,timeout=10)
        source = (JNI/'ctxbridges/swap_interval_no_egl.c').read_text()
        self.assertNotIn('common.version != sizeof(struct ANativeWindow_real)', source)
        self.assertIn('offsetof(struct ANativeWindow_real, setSwapInterval)', source)

    @unittest.skipUnless(shutil.which('cc'), 'C compiler required')
    def test_log_descriptor_survives_its_file_being_unlinked(self):
        """A log file removed underneath the process must be reopened: otherwise the session's log is lost."""
        with tempfile.TemporaryDirectory() as out:
            exe = str(Path(out)/'log-reopen-probe')
            subprocess.run(['cc','-std=gnu11','-Wall','-Wextra','-Werror',
                            str(ROOT/'tests/native/log_reopen_probe.c'),'-o',exe],check=True)
            subprocess.run([exe],check=True,timeout=10)

    def test_native_logger_publishes_progress_for_the_stall_watchdog(self):
        """The watchdog reads this counter instead of a listener, so every log line must move it."""
        source = (JNI/'stdio_is.c').read_text()
        self.assertIn('static volatile long long last_output_ms;', source)
        record = source[source.index('static bool recordBytes('):]
        record = record[:record.index('\n}\n')]
        # Updated before the sensitive check's early return would matter: the counter is what says the game
        # is alive, and reading it must not depend on whether a line is redacted from the UI.
        self.assertIn('clock_gettime(CLOCK_MONOTONIC, &now)', record)
        self.assertIn('last_output_ms =', record)
        # The JNI entry point must exist with the name and return type Logger.java declares.
        self.assertIn('Java_net_kdt_pojavlaunch_Logger_lastOutputMillis', source)
        self.assertIn('return (jlong) last_output_ms;', source)
        logger = (SRC/'net/kdt/pojavlaunch/Logger.java').read_text()
        self.assertIn('public static native long lastOutputMillis();', logger)

    def test_logger_reopens_an_unlinked_log(self):
        """The probe above mirrors stdio_is.c; this keeps the two from drifting apart."""
        source = (JNI/'stdio_is.c').read_text()
        self.assertIn('static int latestlog_fd = -1;', source)
        self.assertIn('reopen_latestlog_locked', source)
        # Reopening must append: O_TRUNC there would erase the lines already written this session.
        reopen = source[source.index('static bool reopen_latestlog_locked'):]
        reopen = reopen[:reopen.index('}')]
        self.assertIn('O_APPEND', reopen)
        self.assertNotIn('O_TRUNC', reopen)
        # The path is remembered while the descriptor is fresh, or the reopen has nothing to open. The copy has
        # to happen before ReleaseStringUTFChars, not after it.
        self.assertIn('memcpy(latestlog_path, path, path_length + 1);', source)
        self.assertLess(source.index('memcpy(latestlog_path, path'),
                        source.index('ReleaseStringUTFChars(env, logPath, path);'))
        # The link is checked before writing, not after, so no line lands in the orphaned inode.
        body = source[source.index('static bool recordBytes('):]
        body = body[:body.index('\n}\n')]
        self.assertLess(body.index('path_stat.st_ino != open_stat.st_ino'),
                        body.index('write(latestlog_fd'))

    @unittest.skipUnless(shutil.which('javac') and shutil.which('cc'), 'JDK and C compiler required; executed in CI')
    def test_actual_native_logger_without_logcat(self):
        java_home = Path(shutil.which('javac')).resolve().parents[1]
        with tempfile.TemporaryDirectory() as out:
            folder = Path(out)
            annotation = folder/'Keep.java'
            annotation.write_text('package androidx.annotation; public @interface Keep {}')
            subprocess.run(['javac','--release','8','-d',out,str(annotation),str(SRC/'net/kdt/pojavlaunch/Logger.java'),
                            str(ROOT/'tests/java/NativeLoggerTest.java')],check=True)
            library = folder/'libloggerprobe.so'
            subprocess.run(['cc','-std=gnu11','-fPIC','-shared','-pthread',
                            '-I'+str(java_home/'include'),'-I'+str(java_home/'include/linux'),'-I'+str(JNI),
                            str(JNI/'stdio_is.c'),str(ROOT/'tests/native/logger_jni_probe.c'),'-o',str(library)],check=True)
            result = subprocess.run(['java','-Xcheck:jni','-cp',out,'NativeLoggerTest',str(library),out],timeout=20)
            if result.returncode:
                self.fail('Native logger probe failed: '+str([(f.name,f.read_text(errors='replace')[-3000:]) for f in folder.glob('*.log')]))

    def test_diagnostics_survive_logcat_eof(self):
        jre=(SRC/'net/kdt/pojavlaunch/utils/JREUtils.java').read_text()
        self.assertNotIn('command("logcat", "-c")',jre)
        self.assertNotIn('failTime',jre)
        self.assertNotIn('dlopen("libjvm.so")',jre)
        self.assertIn('requireRuntimeLibrary(jvm)',jre)
        self.assertIn('LD_LIBRARY_PATH = jvmLibraryPath + ":" + LD_LIBRARY_PATH',jre)
        self.assertIn('lockedNativeProperties.put("java.library.path", libraryPath)',jre)
        native=(JNI/'utils.c').read_text()
        self.assertIn('fprintf(stderr, "RuntimeLoader:',native)
        self.assertIn('JLI_Launch returned %d', (JNI/'jre_launcher.c').read_text())
        stdio=(JNI/'stdio_is.c').read_text()
        self.assertNotIn('strstr(buf',stdio)
        self.assertNotIn('char newChars[',stdio)

    def test_locked_bundle_really_matches_all_four_abis(self):
        manifest=json.loads((ROOT/'ZalithLauncher/src/main/assets/components/lwjgl3-sdl/native-manifest.json').read_text())
        aar=ROOT/'ZalithLauncher/libs/lwjgl-3.4.1-natives-release.aar'
        self.assertEqual(hashlib.sha256(aar.read_bytes()).hexdigest(),manifest['aar_sha256'])
        with zipfile.ZipFile(aar) as z:
            self.assertEqual(set(manifest['natives']),{'armeabi-v7a','arm64-v8a','x86','x86_64'})
            for abi,files in manifest['natives'].items():
                self.assertIn('liblwjgl.so',files)
                for name,digest in files.items():
                    self.assertEqual(hashlib.sha256(z.read('assets/components/lwjgl-3.4.1-natives/'+abi+'/'+name)).hexdigest(),digest)
        support=(SRC/'com/movtery/zalithlauncher/launch/SdlSupport.kt').read_text()
        self.assertIn(manifest['bundle'],support)

    def test_error_and_argument_boundaries(self):
        jre=(SRC/'net/kdt/pojavlaunch/utils/JREUtils.java').read_text()
        self.assertIn('NativeLaunchPolicy.enforceProperties(userArgs, lockedNativeProperties);\n            userArgs.addAll(mainArgs);',jre)
        self.assertNotIn('!dlopen(rendererLib) &&',jre)
        adapter=(JNI/'ltw_sdl_egl.c').read_text()
        self.assertNotIn('abort();',adapter)
        self.assertIn('static __thread EGLint bridge_error',adapter)
        self.assertIn('if (!init()) return',adapter)
        bridge=(JNI/'egl_bridge.c').read_text()
        self.assertIn('return valid ? pojavInitOpenGL() : 0',bridge)
        self.assertIn('bridge_publish_window(NULL)',bridge)
        self.assertNotIn('ANativeWindow_release(pojav_environ->pojavWindow)',bridge)
        shim=(ROOT/'jre_lwjgl3glfw/src/main/java/org/lwjgl/glfw/GLFW.java').read_text()
        self.assertIn('if (ptr == 0L) throw new IllegalStateException',shim)
        input_bridge = (JNI/'input_bridge_v3.c').read_text()
        self.assertIn('keepAttachedForSdl', input_bridge)
        self.assertIn('if (attachedHere && !keepAttachedForSdl) (*dalvikVM)->DetachCurrentThread(dalvikVM);', input_bridge)
        self.assertIn('if (attachedHere && !isSdl) (*dalvikVM)->DetachCurrentThread(dalvikVM);', input_bridge)

    def test_arm32_26_3_sdl_and_crash_diagnostics_hardening(self):
        jre = (SRC/'net/kdt/pojavlaunch/utils/JREUtils.java').read_text()
        self.assertIn('if ("libfreetype.so".equals(name) || "libjsig.so".equals(name)) continue;', jre)
        self.assertIn('new File(DIR_NATIVE_LIB, "libfreetype.so")', jre)
        self.assertIn('lockedNativeProperties.put("org.lwjgl.openal.libname", DIR_NATIVE_LIB + "/libopenal.so");', jre)
        self.assertIn('args.add("-Xss1024k");', jre)
        self.assertIn('JVMArg: <classpath: ', jre)

        utils_c = (JNI/'utils.c').read_text()
        self.assertNotIn('RuntimeLoader: dlopen %s success', utils_c)

        stdio_c = (JNI/'stdio_is.c').read_text()
        self.assertIn('static void drainPipeToLog(void)', stdio_c)
        self.assertIn('drainPipeToLog();', stdio_c)

        jre_launcher_c = (JNI/'jre_launcher.c').read_text()
        self.assertIn('memset(sigactions, 0, sizeof(sigactions));', jre_launcher_c)

        sdl_support = (SRC/'com/movtery/zalithlauncher/launch/SdlSupport.kt').read_text()
        self.assertIn('"-Dorg.lwjgl.librarypath=$natives:$nativeLibDir"', sdl_support)
        self.assertIn('"-Dorg.lwjgl.openal.libname=$nativeLibDir/libopenal.so"', sdl_support)
        self.assertIn('customEgl == null || customEgl == "libEGL.so"', sdl_support)

        ltw_egl = (JNI/'ltw_sdl_egl.c').read_text()
        self.assertIn('EGL_KHR_create_context', ltw_egl)
        self.assertIn('{ "eglQueryString", (proc_t) eglQueryString }', ltw_egl)

        gl_surface = (SRC/'net/kdt/pojavlaunch/MinecraftGLSurface.java').read_text()
        self.assertEqual(gl_surface.count('if (sdlVersion) SDLSurface.setNativeSurface(mNativeSurface);'), 2)

        sdl_class = (ROOT/'jre_lwjgl3sdl/src/main/java/org/lwjgl/sdl/SDL.java').read_text()
        self.assertIn('CallbackBridge.initializeSdl();', sdl_class)
        sdl_bridge = (ROOT/'jre_lwjgl3sdl/src/main/java/org/lwjgl/glfw/CallbackBridge.java').read_text()
        self.assertIn('private static volatile boolean sdlInitialized;', sdl_bridge)

        launch_args = (SRC/'com/movtery/zalithlauncher/launch/LaunchArgs.kt').read_text()
        self.assertIn('if (runtime.javaVersion <= 17)', launch_args)

        error_activity = (SRC/'com/movtery/zalithlauncher/ui/activity/ErrorActivity.kt').read_text()
        self.assertNotIn('FLAG_SECURE', error_activity)
        self.assertIn('jvm_crash_report.log', error_activity)
        self.assertIn('latestlog.txt (tail)', error_activity)

    @unittest.skipUnless(shutil.which('cc'), 'C compiler required')
    def test_sdl_single_window_and_opengl_fallback_hooks(self):
        with tempfile.TemporaryDirectory() as out:
            exe = str(Path(out)/'sdl-hook-probe')
            subprocess.run([
                'cc', '-std=gnu11', '-Wall', '-Wextra', '-Werror',
                '-Ddlopen=test_dlopen', '-Ddlsym=test_dlsym',
                '-I'+str(ROOT/'tests/native/stubs'), '-I'+str(JNI),
                str(JNI/'sdl_hook.c'), str(JNI/'sdl_dlopen_hook.c'),
                str(ROOT/'tests/native/sdl_hook_probe.c'),
                '-o', exe
            ], check=True)
            subprocess.run([exe], check=True, timeout=10)

        android_mk = (JNI/'Android.mk').read_text()
        self.assertIn('sdl_hook.c', android_mk)
        self.assertIn('sdl_dlopen_hook.c', android_mk)

        sdl_hook_c = (JNI/'sdl_hook.c').read_text()
        self.assertIn('#define SDL_GL_CONTEXT_FLAGS 19', sdl_hook_c)
        self.assertIn('#define SDL_GL_CONTEXT_PROFILE_MASK 20', sdl_hook_c)
        self.assertIn('sBytehookHookAll(NULL, "SDL_GL_GetAttribute",', sdl_hook_c)
        self.assertIn('sBytehookHookAll(NULL, "SDL_ShowSimpleMessageBox",', sdl_hook_c)
        self.assertIn('sBytehookHookAll(NULL, "SDL_ShowMessageBox",', sdl_hook_c)

        exit_hook = (JNI/'exit_hook.c').read_text()
        self.assertIn('create_sdl_hooks(bytehook_hook_all_p);', exit_hook)
        self.assertIn('create_sdl_dlopen_hooks(bytehook_hook_all_p);', exit_hook)

        lwjgl_hook = (JNI/'lwjgl_dlopen_hook.c').read_text()
        self.assertIn('{"ndlsym", "(JJ)J", &ndlsym_bugfix}', lwjgl_hook)
        self.assertIn('strcmp(filename, "libglfw.so") == 0', lwjgl_hook)

        sdl_support = (SRC/'com/movtery/zalithlauncher/launch/SdlSupport.kt').read_text()
        self.assertIn('"-Dorg.lwjgl.glfw.libname=$nativeLibDir/libpojavexec.so"', sdl_support)
        self.assertIn('"SDL_ORIENTATIONS" to "LandscapeLeft LandscapeRight"', sdl_support)

        sdl_activity = (SRC/'org/libsdl/app/SDLActivity.java').read_text()
        self.assertIn('int req = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;', sdl_activity)
        self.assertNotIn('ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT', sdl_activity)

        jre_utils = (SRC/'net/kdt/pojavlaunch/utils/JREUtils.java').read_text()
        self.assertIn('envMap.remove("POJAV_RENDERER");', jre_utils)

        graphics_backend = (SRC/'com/movtery/zalithlauncher/launch/GraphicsBackend.kt').read_text()
        self.assertIn('const val STARTED_CLEANLY_OPTION = "startedCleanly"', graphics_backend)
        self.assertIn('fun isVulkanHardwareSupported(): Boolean', graphics_backend)
        self.assertIn('MCOptions.set(OPTION, "\\"$normalized\\"")', graphics_backend)
        self.assertIn('MCOptions.set(STARTED_CLEANLY_OPTION, "true")', graphics_backend)

        main_activity = (SRC/'net/kdt/pojavlaunch/MainActivity.java').read_text()
        self.assertIn('public int messageboxShowMessageBox(', main_activity)

        input_bridge = (JNI/'input_bridge_v3.c').read_text()
        self.assertIn('jboolean ensureGlfwRuntimeBridgeInitialized(JNIEnv *env)', input_bridge)
        self.assertIn('Java_org_lwjgl_glfw_GLFW_nativeInitializeGLFWNativeBridge', input_bridge)
        jni_onload_slice = input_bridge[input_bridge.index('jint JNI_OnLoad'):input_bridge.index('#define ADD_CALLBACK_WWIN')]
        self.assertNotIn('gurkha_init_runtime_bridge', jni_onload_slice)

        egl_bridge = (JNI/'egl_bridge.c').read_text()
        self.assertIn('ensureGlfwRuntimeBridgeInitialized(pojav_environ->runtimeJNIEnvPtr_JRE)', egl_bridge)
        self.assertIn('pojavInitVulkanLoader', egl_bridge)
        self.assertIn('pojavCreateWindowSurface', egl_bridge)
        self.assertIn('gl_release_window_surface_for_vulkan();', egl_bridge)

        gl_bridge = (JNI/'ctxbridges/gl_bridge.c').read_text()
        self.assertIn('void gl_release_window_surface_for_vulkan(void)', gl_bridge)

        self.assertIn('fun hasVulkanMod(gameDir: File?): Boolean', sdl_support)
        self.assertIn('fun usesLwjgl341WithGlfw(versionInfo: JMinecraftVersionList.Version?, gameDir: File?): Boolean', sdl_support)
        self.assertIn('fun resolveBackendForLaunch(', graphics_backend)
        self.assertIn('SdlSupport.usesLwjgl341WithGlfw(mVersionInfo, minecraftVersion.getGameDir())', main_activity)
        self.assertIn('dlopen_with_lwjgl_natives_fallback("libshaderc.so"', lwjgl_hook)
        self.assertIn('dlopen_with_lwjgl_natives_fallback("liblwjgl_vma.so"', lwjgl_hook)
        for module in ('jre_lwjgl3glfw', 'jre_lwjgl3sdl'):
            dll_java = (ROOT/module/'src/main/java/org/lwjgl/system/linux/DynamicLinkLoader.java').read_text()
            self.assertIn('Library.initialize();', dll_java)
            self.assertIn('System.loadLibrary("pojavexec");', dll_java)

        glfw_java = (ROOT/'jre_lwjgl3glfw/src/main/java/org/lwjgl/glfw/GLFW.java').read_text()
        self.assertIn('Library.initialize();', glfw_java)
        self.assertIn('nativeInitializeGLFWNativeBridge();', glfw_java)
        self.assertLess(glfw_java.index('Library.initialize();'), glfw_java.index('mGLFWErrorCallback = GLFWErrorCallback.createPrint();'))
        self.assertIn('if (mainContext == window) {', glfw_java)
        self.assertIn('findPreferredShowingWindow()', glfw_java)

        callback_bridge = (SRC/'org/lwjgl/glfw/CallbackBridge.java').read_text()
        self.assertIn('nativeEnsureSdlKeyboardFocus(true);', callback_bridge)
        self.assertIn('SDLInputConnection.nativeCommitText(String.valueOf(keychar), 1);', callback_bridge)

        touch_char_input = (SRC/'net/kdt/pojavlaunch/customcontrols/keyboard/TouchCharInput.java').read_text()
        self.assertIn('public void showKeyboard()', touch_char_input)
        self.assertIn('public void hideKeyboard()', touch_char_input)

        environ_h = (JNI/'environ/environ.h').read_text()
        self.assertIn('atomic_int currentFps;', environ_h)
        self.assertIn('void pojavRecordFrame(void);', environ_h)

        all_settings = (SRC/'com/movtery/zalithlauncher/setting/AllSettings.kt').read_text()
        self.assertIn('val gameMenuShowFPS = BooleanSettingUnit("gameMenuShowFPS", true)', all_settings)

    def test_lwjgl_mapping_native_loading_and_background_overhead_fixes(self):
        input_bridge = (JNI/'input_bridge_v3.c').read_text()
        self.assertIn('short idx = (short)(key - 31);', input_bridge)
        self.assertIn('if (pojav_environ->keyDownBuffer != NULL && idx >= 0 && idx < 317) {', input_bridge)
        self.assertIn('if (pojav_environ->mouseDownBuffer != NULL && button >= 0 && button < 8) {', input_bridge)
        self.assertIn('int masked_mods = (int)(mods & 0xFF);', input_bridge)

        lwjgl_hook = (JNI/'lwjgl_dlopen_hook.c').read_text()
        self.assertIn('resolve_bare_library_in_paths', lwjgl_hook)
        self.assertIn('dlopen_with_lwjgl_natives_fallback', lwjgl_hook)
        self.assertIn('strstr(filename, "libopenal") != NULL', lwjgl_hook)
        self.assertIn('strstr(filename, "libfreetype") != NULL', lwjgl_hook)

        stdio_is = (JNI/'stdio_is.c').read_text()
        self.assertIn('bool hasActiveListener = (logListener != NULL);', stdio_is)

        glfw_java = (ROOT/'jre_lwjgl3glfw/src/main/java/org/lwjgl/glfw/GLFW.java').read_text()
        self.assertIn('if (key < GLFW_KEY_SPACE || key > GLFW_KEY_LAST) {', glfw_java)
        self.assertIn('if (button < 0 || button >= mouseDownBuffer.capacity()) {', glfw_java)

        keycode_map = (SRC/'net/kdt/pojavlaunch/EfficientAndroidLWJGLKeycode.java').read_text()
        self.assertIn('public static short resolveLwjglKeycode(int keycodeOrIndex)', keycode_map)
        self.assertIn('if (index < 0 || index >= sLwjglKeycodes.length)', keycode_map)

        memory_utils = (SRC/'com/movtery/zalithlauncher/utils/platform/MemoryUtils.kt').read_text()
        self.assertIn('MEMORY_CACHE_TTL_MS = 1500L', memory_utils)
        self.assertIn('getMemoryInfoCached', memory_utils)

        discord_mgr = (SRC/'com/movtery/zalithlauncher/feature/discord/DiscordPresenceManager.java').read_text()
        self.assertIn('mReconnectAttempts', discord_mgr)
        self.assertIn('intent.setPackage("com.discord");', discord_mgr)
        self.assertNotIn('fos.getFD().sync()', discord_mgr)


if __name__ == '__main__':
    unittest.main()


import com.movtery.zalithlauncher.launch.LwjglSelection;
import com.movtery.zalithlauncher.utils.runtime.RuntimeAbi;
import com.movtery.zalithlauncher.utils.runtime.RuntimeDownloadPlan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The two download decisions, on a plain JVM (no Android).
 *
 * <p>They are pure policy on purpose: "which Java runtime can this process run" and "which LWJGL
 * generation does this version need" are exactly the places where a 32/64-bit mistake crashes the
 * game in native code, and they run in the CompatibilityChecks job.
 */
public class RuntimeDownloadTest {
    public static void main(String[] args) {
        abiMapping();
        javaVersions();
        plans();
        releaseFileNames();
        lwjglApiDetection();
        lwjglGeneration();
        releaseManifest();
        System.out.println("Runtime download and LWJGL selection tests passed");
    }

    private static void abiMapping() {
        assert RuntimeAbi.abiName(RuntimeAbi.ARM64).equals("arm64-v8a");
        assert RuntimeAbi.abiName(RuntimeAbi.ARM).equals("armeabi-v7a");
        assert RuntimeAbi.abiName(RuntimeAbi.X86).equals("x86");
        assert RuntimeAbi.abiName(RuntimeAbi.X86_64).equals("x86_64");
        assert RuntimeAbi.abiName(RuntimeAbi.UNSUPPORTED) == null;
        assert RuntimeAbi.is64Bit(RuntimeAbi.ARM64) && RuntimeAbi.is64Bit(RuntimeAbi.X86_64);
        assert !RuntimeAbi.is64Bit(RuntimeAbi.ARM) && !RuntimeAbi.is64Bit(RuntimeAbi.X86);
        // Archive tokens, not ABI directory names: bin-<token>.tar.xz.
        assert RuntimeAbi.token(RuntimeAbi.ARM64).equals("arm64");
        assert RuntimeAbi.token(RuntimeAbi.ARM).equals("arm");
        assert RuntimeAbi.token("arm64-v8a").equals("arm64");
        assert RuntimeAbi.token("armeabi-v7a").equals("arm");
        assert RuntimeAbi.token("x86").equals("x86");
        assert RuntimeAbi.isAbiName("arm64-v8a") && RuntimeAbi.isAbiName("x86_64");
        assert !RuntimeAbi.isAbiName("lib") && !RuntimeAbi.isAbiName(null);
        // A 64-bit phone can be running the 32-bit APK: the process decides, and the name says so.
        assert RuntimeAbi.describe(RuntimeAbi.ARM).equals("armeabi-v7a (32-bit process)");
        assert RuntimeAbi.describe(RuntimeAbi.ARM64).equals("arm64-v8a (64-bit process)");
    }

    private static void javaVersions() {
        assert RuntimeAbi.supportsJavaVersion(RuntimeAbi.ARM64, 25);
        assert !RuntimeAbi.supportsJavaVersion(RuntimeAbi.X86, 25);
        assert RuntimeAbi.supportsJavaVersion(RuntimeAbi.X86, 21);
        assert !RuntimeAbi.supportsJavaVersion(RuntimeAbi.ARM64, 7);
        assert !RuntimeAbi.supportsJavaVersion(RuntimeAbi.UNSUPPORTED, 17);
        assert Arrays.equals(RuntimeAbi.downloadableJavaVersions(RuntimeAbi.X86), new int[]{21, 17, 8});
        assert Arrays.equals(RuntimeAbi.downloadableJavaVersions(RuntimeAbi.ARM64), new int[]{25, 21, 17, 8});
    }

    private static void releaseFileNames() {
        // OS_ARCH values of the upstream builds (repackjre.sh: aarch32/aarch64/i386/amd64).
        assert RuntimeAbi.releaseMatches("aarch64", RuntimeAbi.ARM64);
        assert RuntimeAbi.releaseMatches("aarch32", RuntimeAbi.ARM);
        assert RuntimeAbi.releaseMatches("arm", RuntimeAbi.ARM);
        assert RuntimeAbi.releaseMatches("i386", RuntimeAbi.X86);
        assert RuntimeAbi.releaseMatches("amd64", RuntimeAbi.X86_64);
        assert !RuntimeAbi.releaseMatches("aarch64", RuntimeAbi.ARM);
        assert !RuntimeAbi.releaseMatches("i386", RuntimeAbi.X86_64);
        assert !RuntimeAbi.releaseMatches(null, RuntimeAbi.ARM64);
        assert !RuntimeAbi.releaseMatches("aarch64", RuntimeAbi.UNSUPPORTED);
        assert RuntimeAbi.digestFromApiValue("sha256:" + repeat('a', 64)).equals(repeat('a', 64));
        assert RuntimeAbi.digestFromApiValue("sha256:nothex") == null;
        assert RuntimeAbi.digestFromApiValue(null) == null;
    }

    private static void plans() {
        // Nothing installed: the matching archive is downloaded.
        RuntimeDownloadPlan.Plan plan = RuntimeDownloadPlan.plan(17, RuntimeAbi.ARM64, new ArrayList<>());
        assert plan.reason == RuntimeDownloadPlan.Reason.DOWNLOAD;
        assert plan.javaVersion == 17;
        assert plan.needsDownload();
        // A runtime of the other ABI does not count: a 64-bit JVM cannot start in a 32-bit process.
        List<RuntimeDownloadPlan.Installed> arm = Arrays.asList(
                new RuntimeDownloadPlan.Installed("Internal-17", 17, "aarch64", true));
        assert RuntimeDownloadPlan.plan(17, RuntimeAbi.ARM, arm).needsDownload();
        assert !RuntimeDownloadPlan.plan(17, RuntimeAbi.ARM64, arm).needsDownload();
        // Newer than required is fine (a 1.17 profile runs on Java 21).
        List<RuntimeDownloadPlan.Installed> newer = Arrays.asList(
                new RuntimeDownloadPlan.Installed("Internal-21", 21, "aarch64", true));
        assert !RuntimeDownloadPlan.plan(17, RuntimeAbi.ARM64, newer).needsDownload();
        // Java 25 on 32-bit x86 has no build at all: report it instead of downloading garbage.
        assert RuntimeDownloadPlan.plan(25, RuntimeAbi.X86, new ArrayList<>()).reason
                == RuntimeDownloadPlan.Reason.UNSUPPORTED;
        // 1.17 needs 16: the launcher's 17 is the nearest bundled version.
        assert RuntimeDownloadPlan.nearestBundledVersion(16) == 17;
        assert RuntimeDownloadPlan.nearestBundledVersion(8) == 8;
        assert RuntimeDownloadPlan.nearestBundledVersion(1) == 8;
        assert RuntimeDownloadPlan.nearestBundledVersion(24) == 25;
        // The directory name records the ABI, so switching APK bitness cannot reuse the wrong runtime.
        assert RuntimeDownloadPlan.runtimeName(17, RuntimeAbi.ARM64).equals("Orbit-17-arm64");
        assert RuntimeDownloadPlan.runtimeName(17, RuntimeAbi.ARM).equals("Orbit-17-arm");
        // The archive name is the upstream one, and the newest version is offered first.
        assert RuntimeDownloadPlan.assetName(21).equals("jre21-pojav.zip");
        assert RuntimeDownloadPlan.downloadableVersions(RuntimeAbi.ARM).get(0) == 25;
        assert RuntimeDownloadPlan.bestInstalledName(17, RuntimeAbi.ARM64, newer).equals("Internal-21");
        assert RuntimeDownloadPlan.bestInstalledName(17, RuntimeAbi.ARM, newer).isEmpty();
        assert RuntimeDownloadPlan.describe(17, RuntimeAbi.ARM64, plan).contains("arm64-v8a");
    }

    private static void releaseManifest() {
        String digest = repeat('b', 64);
        String json = "{\"tag_name\":\"rolling\",\"assets\":["
                + "{\"name\":\"jre17-pojav.zip\",\"size\":41740769,\"digest\":\"sha256:" + digest + "\"},"
                + "{\"name\":\"jre21-pojav.zip\",\"size\":44439761}]}";
        RuntimeDownloadPlan.Asset asset = RuntimeDownloadPlan.asset(17, json);
        assert asset != null;
        assert asset.sha256.equals(digest);
        assert asset.size == 41740769;
        assert asset.url().equals(
                "https://github.com/MojoLauncher/android-openjdk-build-multiarch/releases/download/rolling/jre17-pojav.zip");
        // An asset without a published digest cannot be verified, so it is not used.
        assert RuntimeDownloadPlan.asset(21, json) == null;
        assert RuntimeDownloadPlan.asset(25, json) == null;
        assert RuntimeDownloadPlan.asset(17, "not json") == null;
        assert RuntimeDownloadPlan.asset(17, null) == null;
    }

    private static void lwjglApiDetection() {
        String legacy = "org.lwjgl.lwjgl:lwjgl:2.9.4\norg.lwjgl.lwjgl:lwjgl_util:2.9.4\nnet.java.jinput:jinput:2.0.5";
        String modern = "org.lwjgl:lwjgl:3.3.3\norg.lwjgl:lwjgl-glfw:3.3.3";
        assert LwjglSelection.detectApi(legacy, "1.12.2") == LwjglSelection.Api.LWJGL2;
        assert LwjglSelection.detectApi(modern, "1.20.1") == LwjglSelection.Api.LWJGL3;
        // Forge 1.12 profiles list LWJGL 2 too, and 1.7.10 (no libraries) is decided by its name.
        assert LwjglSelection.detectApi("", "1.7.10-Forge10.13.4.1614") == LwjglSelection.Api.LWJGL2;
        assert LwjglSelection.detectApi("", "1.13") == LwjglSelection.Api.LWJGL3;
        assert LwjglSelection.detectApi("", "26.3-snapshot-1") == LwjglSelection.Api.UNKNOWN;
        assert LwjglSelection.detectApi("com.example:mod:1", "custom") == LwjglSelection.Api.UNKNOWN;
        // A mixed classpath is what crashed VulkanMod: the metadata must never win over the component.
        assert LwjglSelection.usesLauncherClasspath(LwjglSelection.Generation.LWJGL_2);
    }

    private static void lwjglGeneration() {
        assert LwjglSelection.choose(LwjglSelection.Api.LWJGL2, false, false, false, true)
                == LwjglSelection.Generation.LWJGL_2;
        // Not installed yet: the caller has to download it (see LaunchGame.ensureLwjgl2).
        assert LwjglSelection.choose(LwjglSelection.Api.LWJGL2, false, false, false, false) == null;
        assert LwjglSelection.choose(LwjglSelection.Api.LWJGL3, true, false, false, false)
                == LwjglSelection.Generation.LWJGL_341;
        assert LwjglSelection.choose(LwjglSelection.Api.LWJGL3, false, false, true, false)
                == LwjglSelection.Generation.LWJGL_333;
        assert LwjglSelection.choose(LwjglSelection.Api.LWJGL3, false, true, false, false)
                == LwjglSelection.Generation.LWJGL_341;
        assert LwjglSelection.choose(LwjglSelection.Api.LWJGL3, false, false, false, false)
                == LwjglSelection.Generation.LWJGL_33;
        // The native archive is one jar per ABI, and the classpath jars are the upstream ones.
        assert LwjglSelection.nativeAsset("arm64-v8a").equals("lwjgl-native-arm64-v8a.jar");
        assert Arrays.asList(LwjglSelection.LWJGL2_JARS).contains("jinput.jar");
        assert LwjglSelection.lwjgl2UnavailableMessage(true, RuntimeAbi.ARM64) == null;
        assert LwjglSelection.lwjgl2UnavailableMessage(false, RuntimeAbi.ARM).contains("armeabi-v7a");
        assert LwjglSelection.describe(LwjglSelection.Generation.LWJGL_2, LwjglSelection.Api.LWJGL2)
                .contains("2.9.4");
    }

    private static String repeat(char c, int count) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < count; i++) builder.append(c);
        return builder.toString();
    }
}

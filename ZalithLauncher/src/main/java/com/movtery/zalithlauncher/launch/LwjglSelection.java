package com.movtery.zalithlauncher.launch;

import com.movtery.zalithlauncher.utils.runtime.MiniJson;
import com.movtery.zalithlauncher.utils.runtime.RuntimeAbi;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which LWJGL generation a launch runs on, and why - the "two LWJGL" split.
 *
 * <p>The launcher ships three LWJGL 3 generations, and a game version only ever works with one of
 * them:
 * <table>
 *   <tr><th>Minecraft</th><th>Classpath</th><th>Why</th></tr>
 *   <tr><td>1.13 - 26.2 (GLFW)</td><td>{@code lwjgl3} 3.3.6</td>
 *       <td>The metadata asks for 3.2 - 3.3.x, and the launcher's patched GLFW window backend is
 *           built against this generation.</td></tr>
 *   <tr><td>26.2 GLFW / 26.3+ SDL3</td><td>{@code lwjgl3-sdl} 3.4.1</td>
 *       <td>26.2 added the Vulkan renderer (lwjgl-vulkan, vma, shaderc, spvc), 26.3 needs
 *           lwjgl-sdl; neither exists in 3.3.6.</td></tr>
 *   <tr><td>VulkanMod on any version</td><td>{@code lwjgl3-333} 3.3.3</td>
 *       <td>VulkanMod nests lwjgl-vulkan 3.3.3 and its structs read the
 *           {@code sun.misc.Unsafe UNSAFE} field that 3.3.5 removed.</td></tr>
 * </table>
 *
 * <p>Old versions (before 1.13) do not use LWJGL 3 at all: they call the LWJGL <b>2</b> API
 * ({@code org.lwjgl.opengl.Display}, {@code org.lwjgl.input.Keyboard}). Running those on LWJGL 3
 * only works through lwjglx, a compatibility layer that re-implements the LWJGL 2 API on top of
 * LWJGL 3, which is fragile with the old mod loaders (Forge 1.7 - 1.12 rewrites the LWJGL classes at
 * runtime). Like MJLauncher, this launcher therefore keeps a real LWJGL 2 - the Android port of
 * LWJGL 2 that runs on GLFW 3 instead of desktop X11 - and runs the pre-1.13 versions on it.
 *
 * <p>Pure policy: no Android imports, no file access. The caller does the file checks and passes the
 * result in.
 */
public final class LwjglSelection {
    private LwjglSelection() {}

    /** The LWJGL API generation a version's classes were compiled against. */
    public enum Api {
        /** Pre-1.13: {@code org.lwjgl.opengl.Display}, no LWJGL 3 in the metadata. */
        LWJGL2,
        /** 1.13+: LWJGL 3 modules in the metadata. */
        LWJGL3,
        /** No LWJGL at all in the metadata (a non-Minecraft profile): leave it alone. */
        UNKNOWN
    }

    public enum Generation {
        /** {@code lwjgl3} (3.3.6 + the launcher's GLFW classes). */
        LWJGL_33("3.3.6", "lwjgl3"),
        /** {@code lwjgl3-333}, the generation VulkanMod is built against. */
        LWJGL_333("3.3.3", "lwjgl3-333"),
        /** {@code lwjgl3-sdl} (3.4.1). */
        LWJGL_341("3.4.1", "lwjgl3-sdl"),
        /** The downloaded LWJGL 2 build. */
        LWJGL_2("2.9.4", "lwjgl2");

        public final String version;
        public final String component;

        Generation(String version, String component) {
            this.version = version;
            this.component = component;
        }
    }

    /**
     * Where the Android LWJGL 2 build comes from: the upstream LWJGL 2 port to GLFW, built for
     * Android ABIs by its own CI. Each release carries {@code lwjgl.jar}, {@code lwjgl_util.jar},
     * {@code jinput.jar}, one {@code lwjgl-native-<abi>.jar} per ABI and {@code hashes.sha1}.
     *
     * <p>The newest release whose assets are complete is read from the API instead of hard-coding a
     * tag, so a new upstream build does not need a launcher update. Which jars go on the classpath,
     * and where they land on the device, is this launcher's decision.
     */
    public static final String LWJGL2_REPOSITORY = "MojoLauncher/lwjgl2-glfw";
    /** GitHub API path listing the repository's releases, newest first. */
    public static final String LWJGL2_MANIFEST = "https://api.github.com/repos/" + LWJGL2_REPOSITORY + "/releases?per_page=5";
    /** User-visible build name; the concrete tag comes from the manifest. */
    public static final String LWJGL2_VERSION = "LWJGL 2 (Android GLFW port)";
    /**
     * The GLFW major.minor Android LWJGL 2 needs. Android has no libGLFW.so: the launcher's
     * {@code libpojavexec.so} provides the GLFW entry points on the same native surface the LWJGL 3
     * path uses, which is why the GLFW build of LWJGL 2 is the one used here.
     */
    public static final String LWJGL2_GLFW = "3.3";
    /** Files the LWJGL 2 classpath needs (jinput is Minecraft's own dependency of that era). */
    public static final String[] LWJGL2_JARS = {"lwjgl.jar", "lwjgl_util.jar", "jinput.jar"};
    /** Directory under the game home that holds the downloaded LWJGL 2 jars and natives. */
    public static final String LWJGL2_DIRECTORY = "lwjgl2";
    public static final String LWJGL2_NATIVES_DIRECTORY = "natives";
    /**
     * The launcher-side glue the upstream LWJGL 2 build needs to run inside the game JVM.
     *
     * <p>The upstream native library ({@code liblwjgl.so}) opens windows through GLFW 3.4, and that GLFW
     * build talks to Java: it loads {@code git.artdeell.dnbootstrap.glfw.GLFW}, which creates the
     * native surface and receives input. It also asks {@code libpojavexec.so} for a render spec
     * ({@code pojavexec_getRenderSpec}) to pick the EGL provider. Neither exists in this launcher yet,
     * so until that glue is built and shipped, the jars alone cannot start a game: the launch keeps
     * LWJGL 3 and lwjglx instead of failing inside LWJGL 2. {@code getLwjgl2ClassPath()} adds this jar
     * when it is present.
     */
    public static final String LWJGL2_BRIDGE_JAR = "lwjgl2-bridge.jar";
    /**
     * Asset directory holding the support libraries the upstream release does not publish
     * ({@code assets/lwjgl2/<abi>/libglfw.so}, {@code libjawt.so}).
     *
     * <p>{@code liblwjgl.so} has them as {@code NEEDED} entries, so it cannot even be loaded without
     * them. {@code tools/fetch_lwjgl2_natives.py} puts them there at build time, pinned to
     * {@code tools/renderer-lock.json}.
     */
    public static final String LWJGL2_PACKAGED_NATIVES = "lwjgl2";

    /** One release asset of the LWJGL 2 build, with the digest GitHub publishes for it. */
    public static final class Asset {
        public final String tag;
        public final String name;
        public final String sha256;
        public final long size;

        public Asset(String tag, String name, String sha256, long size) {
            this.tag = tag;
            this.name = name;
            this.sha256 = sha256;
            this.size = size;
        }

        public String url() {
            return "https://github.com/" + LWJGL2_REPOSITORY + "/releases/download/" + tag + "/" + name;
        }

        @Override
        public String toString() {
            return name + " (" + tag + ")";
        }
    }

    /** Native archive for an ABI, e.g. {@code lwjgl-native-arm64-v8a.jar}. */
    public static String nativeAsset(String abiName) {
        return abiName == null ? null : "lwjgl-native-" + abiName + ".jar";
    }

    /**
     * The files to download for {@code abiName}: the three jars of the classpath plus the ABI's
     * native archive, from the newest release that carries all of them with a published digest.
     * Empty when no release qualifies.
     */
    public static List<Asset> selectAssets(String manifestJson, String abiName) {
        List<Asset> assets = new ArrayList<>();
        if (manifestJson == null || abiName == null) return assets;
        Map<String, Object>[] releases = releases(manifestJson);
        for (Map<String, Object> release : releases) {
            String tag = MiniJson.string(release, "tag_name");
            if (tag == null) continue;
            List<Asset> candidate = new ArrayList<>();
            for (String name : LWJGL2_JARS) {
                Asset asset = asset(release, tag, name);
                if (asset != null) candidate.add(asset);
            }
            Asset nativeJar = asset(release, tag, nativeAsset(abiName));
            if (nativeJar != null) candidate.add(nativeJar);
            if (candidate.size() == LWJGL2_JARS.length + 1) {
                assets.addAll(candidate);
                return assets;
            }
        }
        return assets;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object>[] releases(String manifestJson) {
        Object parsed;
        try {
            parsed = MiniJson.parse(manifestJson);
        } catch (IllegalArgumentException e) {
            return new Map[0];
        }
        List<Object> list = MiniJson.asArray(parsed);
        List<Map<String, Object>> objects = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map) objects.add((Map<String, Object>) item);
        }
        return objects.toArray(new Map[0]);
    }

    private static Asset asset(Map<String, Object> release, String tag, String name) {
        String digest = assetDigest(release, name);
        if (digest == null) return null;
        long size = assetSize(release, name);
        return new Asset(tag, name, digest, size);
    }

    /** The SHA-256 GitHub publishes for {@code assetName} in this release, or null. */
    @SuppressWarnings("unchecked")
    public static String assetDigest(Map<String, Object> release, String assetName) {
        for (Object item : MiniJson.asArray(release.get("assets"))) {
            if (!(item instanceof Map)) continue;
            Map<String, Object> asset = (Map<String, Object>) item;
            if (!assetName.equals(MiniJson.string(asset, "name"))) continue;
            return RuntimeAbi.digestFromApiValue(MiniJson.string(asset, "digest"));
        }
        return null;
    }

    /** The published size of an asset, or -1 when the API does not say. */
    @SuppressWarnings("unchecked")
    public static long assetSize(Map<String, Object> release, String assetName) {
        for (Object item : MiniJson.asArray(release.get("assets"))) {
            if (!(item instanceof Map)) continue;
            Map<String, Object> asset = (Map<String, Object>) item;
            if (!assetName.equals(MiniJson.string(asset, "name"))) continue;
            return MiniJson.number(asset, "size", -1);
        }
        return -1;
    }

    /**
     * 1.13 is the first version whose libraries list LWJGL 3. Every earlier version - including the
     * mod-loader profiles that inherit from them - uses the LWJGL 2 API.
     */
    public static final String FIRST_LWJGL3_VERSION = "1.13";

    /** Whether the metadata names an LWJGL 2 artifact ({@code org.lwjgl.lwjgl:lwjgl:2.9.4}). */
    public static boolean listsLwjgl2(String libraryNames) {
        if (libraryNames == null) return false;
        for (String line : libraryNames.split("\n")) {
            String name = line.trim();
            if (name.length() == 0) continue;
            // org.lwjgl.lwjgl:lwjgl:2.9.4 is LWJGL 2; org.lwjgl:lwjgl:3.x is LWJGL 3.
            if (name.startsWith("org.lwjgl.lwjgl:")) return true;
            if (name.startsWith("net.java.jinput:")) return true;
            if (name.startsWith("org.lwjgl:lwjgl:2.")) return true;
        }
        return false;
    }

    /** Whether the metadata names an LWJGL 3 module ({@code org.lwjgl:lwjgl:3.3.3}). */
    public static boolean listsLwjgl3(String libraryNames) {
        if (libraryNames == null) return false;
        String lower = libraryNames.toLowerCase(Locale.ROOT);
        return lower.contains("org.lwjgl:lwjgl:3") || lower.contains("org.lwjgl:lwjgl-glfw:3");
    }

    /**
     * The API a version runs on. {@code versionId} is only used when the metadata lists no LWJGL at
     * all (package-format JSON keeps it in {@code requires}); it may be null.
     */
    public static Api detectApi(String libraryNames, String versionId) {
        if (listsLwjgl3(libraryNames)) return Api.LWJGL3;
        if (listsLwjgl2(libraryNames)) return Api.LWJGL2;
        String id = versionId == null ? "" : versionId.trim();
        Matcher matcher = Pattern.compile("(\\d+)\\.(\\d+)").matcher(id);
        if (!matcher.find()) return Api.UNKNOWN;
        try {
            int major = Integer.parseInt(matcher.group(1));
            int minor = Integer.parseInt(matcher.group(2));
            if (major == 1) return minor < 13 ? Api.LWJGL2 : Api.LWJGL3;
        } catch (NumberFormatException ignored) {
        }
        return Api.UNKNOWN;
    }

    /**
     * The generation to run, given what the version needs and which components are installed.
     * {@code sdl}, {@code lwjgl341Glfw} and {@code vulkanMod} come from {@code SdlSupport}.
     *
     * @param lwjgl2Installed whether the downloaded LWJGL 2 jars and natives are present
     * @return null for a pre-1.13 version when LWJGL 2 is not installed: the caller must download it
     */
    public static Generation choose(Api api, boolean sdl, boolean lwjgl341Glfw, boolean vulkanMod,
                                    boolean lwjgl2Installed) {
        if (api == Api.LWJGL2) return lwjgl2Installed ? Generation.LWJGL_2 : null;
        if (sdl) return Generation.LWJGL_341;
        if (vulkanMod) return Generation.LWJGL_333;
        if (lwjgl341Glfw) return Generation.LWJGL_341;
        return Generation.LWJGL_33;
    }

    /** Why a pre-1.13 launch cannot run on LWJGL 2, for the user, or null when it can. */
    public static String lwjgl2UnavailableMessage(boolean installed, int processArch) {
        if (installed) return null;
        return "This Minecraft version uses the LWJGL 2 API, and the Android LWJGL 2 build is not installed "
                + "for " + processArchLabel(processArch) + ". It is downloaded automatically when the device "
                + "has a network connection.";
    }

    private static String processArchLabel(int arch) {
        switch (arch) {
            case 0x1: return "arm64-v8a";
            case 0x2: return "armeabi-v7a";
            case 0x4: return "x86";
            case 0x8: return "x86_64";
            default: return "unsupported ABI";
        }
    }

    /** One line for the game log. */
    public static String describe(Generation generation, Api api) {
        if (generation == null) {
            return "Info: LWJGL plan: version needs the " + api + " API and no usable LWJGL is installed";
        }
        return "Info: LWJGL plan: " + api + " API -> " + generation.name() + " ("
                + generation.version + ", component " + generation.component + ")";
    }

    /**
     * Whether the launcher's classpath replaces Minecraft's own LWJGL jars, which the metadata lists
     * for desktop: true for every generation (a mixed classpath is what crashed VulkanMod).
     */
    public static boolean usesLauncherClasspath(Generation generation) {
        return generation != null;
    }
}

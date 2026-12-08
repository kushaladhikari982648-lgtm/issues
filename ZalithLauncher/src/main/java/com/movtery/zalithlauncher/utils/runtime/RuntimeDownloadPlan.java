package com.movtery.zalithlauncher.utils.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Which Java runtime a launch has to download, when none of the installed ones fits.
 *
 * <p>The launcher ships a runtime per Java version and per CPU (see {@code UnpackJreTask}): a
 * 32-bit-ARM APK gets {@code bin-arm.tar.xz}, a 64-bit-ARM APK {@code bin-arm64.tar.xz}, and so on.
 * That covers a fresh install, but not:
 * <ul>
 *   <li>a user who switched from the 32-bit APK to the 64-bit one - the splash screen repairs the
 *       bundled runtimes, but a runtime imported by hand does not match anymore;</li>
 *   <li>a game that needs a Java version the APK does not bundle (a Java 11 or 16 profile);</li>
 *   <li>an unpack that was interrupted and left no usable runtime.</li>
 * </ul>
 * In those cases this decides whether downloading a matching runtime can help, and which one.
 *
 * <p>The archives come from the upstream Android OpenJDK build (the project the bundled runtimes are
 * built from). Its release assets are {@code jre<n>-pojav.zip}: one zip per Java version, holding a
 * per-ABI directory for every Android CPU, so the same download serves 32- and 64-bit devices and the
 * launcher only unpacks the ABI this process runs.
 *
 * <p>Pure policy (no Android imports) so it is unit tested on a plain JVM.
 */
public final class RuntimeDownloadPlan {
    private RuntimeDownloadPlan() {}

    /** The upstream project that publishes the per-ABI Java runtimes. */
    public static final String UPSTREAM_REPOSITORY = "MojoLauncher/android-openjdk-build-multiarch";
    /** Release the runtime zips are published to (the tag is overwritten by its CI). */
    public static final String UPSTREAM_TAG = "rolling";
    /** GitHub API path listing that release, including each asset's published digest. */
    public static final String UPSTREAM_MANIFEST =
            "https://api.github.com/repos/" + UPSTREAM_REPOSITORY + "/releases/tags/" + UPSTREAM_TAG;

    public static String assetName(int javaVersion) {
        return "jre" + javaVersion + "-pojav.zip";
    }

    public static String downloadUrl(String assetName) {
        return "https://github.com/" + UPSTREAM_REPOSITORY + "/releases/download/" + UPSTREAM_TAG + "/" + assetName;
    }

    /** One downloadable runtime archive: Java version, file name and the published SHA-256. */
    public static final class Asset {
        public final int javaVersion;
        public final String name;
        public final String sha256;
        public final long size;
        /** Release tag or date of the asset, used as the runtime's {@code pojav_version}. */
        public final String version;

        public Asset(int javaVersion, String name, String sha256, long size, String version) {
            this.javaVersion = javaVersion;
            this.name = name;
            this.sha256 = sha256;
            this.size = size;
            this.version = version;
        }

        public String url() {
            return downloadUrl(name);
        }

        @Override
        public String toString() {
            return "Java " + javaVersion + " (" + name + ")";
        }
    }

    /**
     * The published archive for a Java version, or null when the release does not carry it (or does
     * not publish its digest, so it could not be verified).
     */
    @SuppressWarnings("unchecked")
    public static Asset asset(int javaVersion, String releaseJson) {
        if (releaseJson == null) return null;
        Object parsed;
        try {
            parsed = MiniJson.parse(releaseJson);
        } catch (IllegalArgumentException e) {
            return null;
        }
        Map<String, Object> release = MiniJson.asObject(parsed);
        String wanted = assetName(javaVersion);
        for (Object item : MiniJson.asArray(release.get("assets"))) {
            if (!(item instanceof Map)) continue;
            Map<String, Object> asset = (Map<String, Object>) item;
            if (!wanted.equals(MiniJson.string(asset, "name"))) continue;
            String digest = RuntimeAbi.digestFromApiValue(MiniJson.string(asset, "digest"));
            if (digest == null) return null;
            return new Asset(javaVersion, wanted, digest, MiniJson.number(asset, "size", -1),
                    MiniJson.string(asset, "updated_at") != null
                            ? MiniJson.string(asset, "updated_at")
                            : UPSTREAM_TAG + "-" + digest.substring(0, 12));
        }
        return null;
    }

    /** Why a runtime is needed; the caller shows the matching string. */
    public enum Reason {
        /** An installed runtime matches: nothing to do. */
        NONE,
        /** Nothing usable is installed, and upstream publishes no archive this ABI can run. */
        UNSUPPORTED,
        /** Nothing usable is installed, but an archive for this Java version and ABI exists. */
        DOWNLOAD
    }

    /** One installed runtime, reduced to what the decision needs. */
    public static final class Installed {
        public final String name;
        public final int javaVersion;
        public final String arch;
        /** Whether the launcher unpacked it from the APK (those are repaired on start). */
        public final boolean bundled;

        public Installed(String name, int javaVersion, String arch, boolean bundled) {
            this.name = name;
            this.javaVersion = javaVersion;
            this.arch = arch;
            this.bundled = bundled;
        }
    }

    public static final class Plan {
        public final Reason reason;
        /** The Java version the game needs (the bundled one at or above its requirement). */
        public final int javaVersion;

        Plan(Reason reason, int javaVersion) {
            this.reason = reason;
            this.javaVersion = javaVersion;
        }

        /** Whether a download is the next step (the concrete asset is resolved from the manifest). */
        public boolean needsDownload() {
            return reason == Reason.DOWNLOAD;
        }

        @Override
        public String toString() {
            return reason + " (Java " + javaVersion + ")";
        }
    }

    /**
     * @param minimumJavaVersion the game's required Java (8, 17, 21, 25)
     * @param processArch        {@code Tools.DEVICE_ARCHITECTURE}
     * @param installed          every runtime the launcher can see
     */
    public static Plan plan(int minimumJavaVersion, int processArch, List<Installed> installed) {
        int wanted = nearestBundledVersion(minimumJavaVersion);
        if (!RuntimeAbi.supportsJavaVersion(processArch, wanted)) {
            return new Plan(Reason.UNSUPPORTED, wanted);
        }
        // Any installed runtime that is new enough and built for this process ABI will do: the JVM
        // runs inside the app process, so a runtime for the other CPU cannot be used.
        for (Installed runtime : installed) {
            if (runtime == null) continue;
            if (runtime.javaVersion >= wanted
                    && RuntimeAbi.supportsJavaVersion(processArch, runtime.javaVersion)
                    && RuntimeAbi.releaseMatches(runtime.arch, processArch)) {
                return new Plan(Reason.NONE, wanted);
            }
        }
        return new Plan(Reason.DOWNLOAD, wanted);
    }

    /**
     * The bundled runtime a game gets: the next bundled Java version at or above the game's minimum
     * (a 1.17 game needs 16, the launcher ships 17). Mirrors {@code RuntimeSelection.select}.
     */
    public static int nearestBundledVersion(int minimumJavaVersion) {
        int required = Math.max(8, minimumJavaVersion);
        if (required <= 8) return 8;
        if (required <= 17) return 17;
        if (required <= 21) return 21;
        return 25;
    }

    /**
     * Directory name of a downloaded runtime. It must not collide with a bundled one
     * ({@code Internal-17}) and names the ABI, so switching APK bitness cannot pick the wrong one.
     */
    public static String runtimeName(int javaVersion, int processArch) {
        String arch = RuntimeAbi.token(processArch);
        return "Orbit-" + javaVersion + (arch == null ? "" : "-" + arch);
    }

    /** Picks the runtime for the wanted version out of everything installed, or "" when there is none. */
    public static String bestInstalledName(int wantedJavaVersion, int processArch, List<Installed> installed) {
        String best = "";
        int bestVersion = Integer.MAX_VALUE;
        for (Installed runtime : installed) {
            if (runtime == null) continue;
            if (!RuntimeAbi.releaseMatches(runtime.arch, processArch)) continue;
            if (runtime.javaVersion < wantedJavaVersion) continue;
            if (runtime.javaVersion < bestVersion) {
                bestVersion = runtime.javaVersion;
                best = runtime.name;
            }
        }
        return best;
    }

    /** The Java versions the download dialog offers for this ABI (newest first). */
    public static List<Integer> downloadableVersions(int processArch) {
        List<Integer> versions = new ArrayList<>();
        for (int version : RuntimeAbi.downloadableJavaVersions(processArch)) versions.add(version);
        return versions;
    }

    public static String describe(int minimumJavaVersion, int processArch, Plan plan) {
        return String.format(Locale.ROOT, "runtime plan: java %d on %s -> %s",
                nearestBundledVersion(minimumJavaVersion), RuntimeAbi.describe(processArch), plan);
    }
}

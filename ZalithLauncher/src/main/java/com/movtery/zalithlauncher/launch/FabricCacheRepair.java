package com.movtery.zalithlauncher.launch;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/**
 * Fabric Loader prepares its jars into {@code <game dir>/.fabric} on first launch and reuses that cache
 * afterwards ("Fabric is preparing JARs on first launch, this may take a few seconds..."). The cache records
 * the loader version and the Minecraft version it was built against.
 *
 * <p>When either changes - the loader is updated, the version is reinstalled, or the game directory was moved
 * or copied between launchers - the entries left behind can make the preparing step stall on startup: the
 * client never reaches its window, with nothing in the log after the loader's first lines. The same freeze is
 * reported on every Fabric version up to and including 1.21.11, and clearing {@code .fabric} is the usual fix.
 *
 * <p>The launcher can do that itself without deleting anything the player would miss: the directory holds only
 * generated, reproducible jars. It is cleared when a marker recording what the cache was built for no longer
 * matches, so a normal launch (marker present and current) does no work beyond one small read.
 *
 * <p>Pure policy and file operations, with no Android dependency, independently tested without a device like
 * the launcher's other launch policies. Nothing here is Minecraft-version specific: it applies to any Fabric
 * profile. Logging is left to the caller, which is where the game log lives.
 */
public final class FabricCacheRepair {
    /** The cache directory Fabric Loader creates in the game directory. */
    public static final String CACHE_DIRECTORY = ".fabric";
    /** Launcher-written record of what {@link #CACHE_DIRECTORY} was built for, inside that directory. */
    public static final String MARKER_FILE = "zalith-cache-stamp";
    /** The library Fabric profiles identify themselves with. */
    public static final String LOADER_PREFIX = "net.fabricmc:fabric-loader:";

    private FabricCacheRepair() {}

    /** The single-line marker contents for a loader version and version name. */
    public static String stamp(String loaderVersion, String versionName) {
        return (loaderVersion == null ? "" : loaderVersion) + "|" + (versionName == null ? "" : versionName);
    }

    /**
     * Whether the cache was last prepared for this loader version and version name.
     *
     * @param recorded the marker file contents, or null when there is no marker (a cache from another
     *                 launcher, or a first launch)
     */
    public static boolean isCacheCurrent(String recorded, String loaderVersion, String versionName) {
        return recorded != null && recorded.trim().equals(stamp(loaderVersion, versionName));
    }

    /**
     * The Fabric Loader version from the names of a profile's libraries, or null when the profile is not a
     * Fabric profile. {@code net.fabricmc:fabric-loader:0.18.5} yields {@code 0.18.5}.
     */
    public static String loaderVersionFrom(List<String> libraryNames) {
        if (libraryNames == null) return null;
        for (String name : libraryNames) {
            if (name == null || !name.startsWith(LOADER_PREFIX)) continue;
            String version = name.substring(LOADER_PREFIX.length());
            int separator = version.indexOf(':');
            if (separator >= 0) version = version.substring(0, separator);
            if (!version.trim().isEmpty()) return stripWhitespace(version);
        }
        return null;
    }

    /**
     * Removes a stale {@link #CACHE_DIRECTORY} and records what it was cleared for.
     *
     * @return a message describing what was cleared, or null when nothing was (no cache, or it is current)
     */
    public static String repair(File gameDir, String loaderVersion, String versionName) {
        if (gameDir == null) return null;
        File cacheDir = new File(gameDir, CACHE_DIRECTORY);
        if (!cacheDir.isDirectory()) return null;
        File marker = new File(cacheDir, MARKER_FILE);
        String recorded = marker.isFile() ? readMarker(marker) : null;
        if (isCacheCurrent(recorded, loaderVersion, versionName)) return null;

        File[] children = cacheDir.listFiles();
        if (children == null) return null;
        for (File child : children) {
            // A file left behind (a cache in use, or a read-only entry) means the state is still unclear, so
            // the marker is not written: the next launch tries again instead of trusting a half-cleared cache.
            if (!deleteRecursively(child)) return null;
        }
        writeMarker(marker, loaderVersion, versionName);
        return "Fabric cache in " + cacheDir.getAbsolutePath()
                + " was prepared for '" + (recorded == null ? "another launcher" : recorded.trim())
                + "' and not for '" + stamp(loaderVersion, versionName)
                + "'; cleared it so the loader prepares it again";
    }

    private static String stripWhitespace(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && Character.isWhitespace(value.charAt(start))) start++;
        while (end > start && Character.isWhitespace(value.charAt(end - 1))) end--;
        return value.substring(start, end);
    }

    private static String readMarker(File marker) {
        try {
            return new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static void writeMarker(File marker, String loaderVersion, String versionName) {
        try {
            Files.write(marker.toPath(),
                    (stamp(loaderVersion, versionName) + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException ignored) {
            // The cache is already cleared; only the record of it failed, so the next launch clears it again.
        }
    }

    private static boolean deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (!deleteRecursively(child)) return false;
                }
            }
        }
        return file.delete();
    }
}

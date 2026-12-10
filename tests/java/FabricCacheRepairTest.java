import com.movtery.zalithlauncher.launch.FabricCacheRepair;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

/**
 * Runs without Android: the `.fabric` cache marker decides whether a stale Fabric cache is cleared.
 *
 * A cache prepared for another loader version is the "Fabric is preparing JARs" freeze. A current cache must
 * cost one read and nothing else, and a launch must never delete anything outside `.fabric`.
 */
public final class FabricCacheRepairTest {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void write(File file, String text) throws Exception {
        file.getParentFile().mkdirs();
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        stampAndCurrent();
        staleCacheIsCleared();
        currentCacheIsKept();
        missingMarkerIsStale();
        onlyTheCacheIsTouched();
        loaderVersionParsing();
        System.out.println("PASS: Fabric cache marker, stale-cache repair, loader detection");
    }

    private static void stampAndCurrent() {
        String stamp = FabricCacheRepair.stamp("0.18.5", "1.21.11");
        check(stamp.equals("0.18.5|1.21.11"), "stamp must join loader and version: " + stamp);
        check(FabricCacheRepair.isCacheCurrent(stamp, "0.18.5", "1.21.11"), "exact stamp is current");
        check(FabricCacheRepair.isCacheCurrent("  0.18.5|1.21.11\n", "0.18.5", "1.21.11"),
                "surrounding whitespace is ignored");
        check(!FabricCacheRepair.isCacheCurrent(stamp, "0.19.0", "1.21.11"), "another loader version is stale");
        check(!FabricCacheRepair.isCacheCurrent(stamp, "0.18.5", "1.21.10"), "another game version is stale");
        check(!FabricCacheRepair.isCacheCurrent(null, "0.18.5", "1.21.11"), "a missing marker is not current");
    }

    private static void staleCacheIsCleared() throws Exception {
        File gameDir = Files.createTempDirectory("fabric-stale").toFile();
        write(new File(gameDir, ".fabric/remappedJars/minecraft-1.21.11/x.jar"), "generated");
        write(new File(gameDir, ".fabric/zalith-cache-stamp"),
                FabricCacheRepair.stamp("0.17.0", "1.21.11") + "\n");

        String message = FabricCacheRepair.repair(gameDir, "0.18.5", "1.21.11");
        check(message != null, "a cache prepared for another loader must be cleared");
        check(!new File(gameDir, ".fabric/remappedJars/minecraft-1.21.11/x.jar").exists(),
                "the stale generated jar must be gone");
        check(read(new File(gameDir, ".fabric/zalith-cache-stamp")).trim()
                        .equals(FabricCacheRepair.stamp("0.18.5", "1.21.11")),
                "the marker must record what the cache was cleared for");
    }

    private static void currentCacheIsKept() throws Exception {
        File gameDir = Files.createTempDirectory("fabric-current").toFile();
        File jar = new File(gameDir, ".fabric/remappedJars/minecraft-1.21.11/x.jar");
        write(jar, "generated");
        write(new File(gameDir, ".fabric/zalith-cache-stamp"),
                FabricCacheRepair.stamp("0.18.5", "1.21.11") + "\n");

        check(FabricCacheRepair.repair(gameDir, "0.18.5", "1.21.11") == null,
                "a current cache must not be repaired");
        check(jar.exists(), "a current cache must not be deleted");
    }

    private static void missingMarkerIsStale() throws Exception {
        File gameDir = Files.createTempDirectory("fabric-unmarked").toFile();
        // A cache left by another launcher has no marker at all.
        File jar = new File(gameDir, ".fabric/remappedJars/minecraft-1.21.11/x.jar");
        write(jar, "generated");

        check(FabricCacheRepair.repair(gameDir, "0.18.5", "1.21.11") != null, "an unmarked cache is stale");
        check(!jar.exists(), "an unmarked cache must be cleared");
    }

    private static void onlyTheCacheIsTouched() throws Exception {
        File gameDir = Files.createTempDirectory("fabric-scope").toFile();
        File mod = new File(gameDir, "mods/sodium.jar");
        File world = new File(gameDir, "saves/world/level.dat");
        File options = new File(gameDir, "options.txt");
        write(mod, "mod");
        write(world, "world");
        write(options, "renderDistance:12\n");
        write(new File(gameDir, ".fabric/stale/x.jar"), "generated");

        check(FabricCacheRepair.repair(gameDir, "0.18.5", "1.21.11") != null,
                "the stale cache must be repaired");
        check(mod.exists(), "mods must never be deleted");
        check(world.exists(), "worlds must never be deleted");
        check(options.exists(), "options.txt must never be deleted");
    }

    private static void loaderVersionParsing() {
        check(FabricCacheRepair.loaderVersionFrom(null) == null, "null libraries are not Fabric");
        check("0.18.5".equals(FabricCacheRepair.loaderVersionFrom(Arrays.asList(
                "com.mojang:brigadier:1.0.18",
                "net.fabricmc:fabric-loader:0.18.5"))),
                "the loader version comes from the fabric-loader library");
        check(FabricCacheRepair.loaderVersionFrom(
                Collections.singletonList("com.mojang:brigadier:1.0.18")) == null,
                "a vanilla profile is not Fabric");
        check(FabricCacheRepair.loaderVersionFrom(
                Collections.singletonList("org.quiltmc:quilt-loader:0.27.1")) == null,
                "a Quilt profile is not Fabric");
        // A classifier on the library name must not leak into the version.
        check("0.18.5".equals(FabricCacheRepair.loaderVersionFrom(
                Collections.singletonList("net.fabricmc:fabric-loader:0.18.5:extra"))),
                "a classifier is not part of the version");
        check(FabricCacheRepair.loaderVersionFrom(
                Collections.singletonList("net.fabricmc:fabric-loader:")) == null,
                "an empty version is not a Fabric profile");
    }
}

package com.movtery.zalithlauncher.feature.download;

import com.movtery.zalithlauncher.launch.LwjglSelection;
import com.movtery.zalithlauncher.utils.runtime.RuntimeAbi;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * Installs downloaded Java runtimes and the LWJGL 2 build into the launcher's own directories.
 *
 * <p>A runtime archive is unpacked first into a {@code .install} directory and only renamed to its
 * final name when every file is there, so an interrupted download never leaves a runtime the launcher
 * would try to start. Natives are extracted entry by entry: the LWJGL 2 native archives also carry a
 * desktop layout (windows, macosx), which must not land in the Android directory.
 *
 * <p>No Android imports: everything is driven through {@link EntrySink}, which the caller implements
 * with the existing tar/xz unpacker.
 */
public final class RuntimeInstaller {
    private RuntimeInstaller() {}

    /** Receives the entries of a runtime archive. */
    public interface EntrySink {
        /** Extracts one archive (a {@code .tar.xz}) into {@code destination}. */
        void unpack(File archive, File destination) throws IOException;
    }

    /** The support libraries {@code liblwjgl.so} links against but upstream does not publish. */
    public static final String[] LWJGL2_SUPPORT_NATIVES = {"libglfw.so", "libjawt.so"};

    /** Reads the packaged assets for {@link #unpackPackagedNatives}, so this class stays Android-free. */
    public interface AssetVerifier {
        /** SHA-256 of the named asset, or null when the APK does not carry it. */
        String digestOf(String asset) throws IOException;
        /** Copies the named asset to {@code target}. */
        void copy(String asset, File target) throws IOException;
    }

    /** Result of an LWJGL 2 install: the jars to put on the classpath and the native directory. */
    public static final class Lwjgl2Layout {
        public final File directory;
        public final List<File> jars;
        public final File nativesDirectory;
        /** The GLFW library the LWJGL 2 natives open windows through ({@code libglfw.so}). */
        public final File glfwLibrary;

        public Lwjgl2Layout(File directory, List<File> jars, File nativesDirectory, File glfwLibrary) {
            this.directory = directory;
            this.jars = jars;
            this.nativesDirectory = nativesDirectory;
            this.glfwLibrary = glfwLibrary;
        }

        public boolean isComplete() {
            for (File jar : jars) if (!jar.isFile()) return false;
            return nativesDirectory.isDirectory() && glfwLibrary.isFile();
        }

        public String classPath() {
            StringBuilder builder = new StringBuilder();
            for (File jar : jars) {
                if (builder.length() > 0) builder.append(':');
                builder.append(jar.getAbsolutePath());
            }
            return builder.toString();
        }
    }

    /**
     * Installs a runtime archive as {@code runtimeName}.
     *
     * @param archive   the verified archive (a {@code jre<n>-pojav.zip}, or a plain {@code .tar.xz})
     * @param abiName   the ABI directory to take out of the zip ({@code arm64-v8a}, ...); a plain
     *                  {@code .tar.xz} is unpacked as is
     * @param tarSink   extracts a {@code .tar.xz} (the launcher's existing tar/xz unpacker)
     * @return the installed runtime directory
     */
    public static File installRuntime(File archive, File libDirectory, String runtimeName, String abiName,
                                      EntrySink tarSink) throws IOException {
        File destination = new File(libDirectory, runtimeName);
        File staging = new File(libDirectory, runtimeName + ".install");
        deleteTree(staging);
        if (!staging.mkdirs()) throw new IOException("Cannot create " + staging);
        boolean moved = false;
        try {
            if (isZip(archive)) {
                extractRuntimeZip(archive, abiName, staging, tarSink);
            } else {
                tarSink.unpack(archive, staging);
            }
            requireRuntime(staging);
            deleteTree(destination);
            if (!staging.renameTo(destination)) throw new IOException("Cannot move " + staging + " into place");
            moved = true;
            return destination;
        } finally {
            if (!moved) deleteTree(staging);
        }
    }

    /**
     * A runtime root has a {@code release} file, the JVM launcher in {@code bin/} and a JVM library
     * ({@code lib/server/libjvm.so}, or {@code lib/<arch>/server/libjvm.so} in repacked archives).
     * This is what {@code MultiRTUtils.read} needs to see a Java version.
     */
    public static void requireRuntime(File root) throws IOException {
        if (!new File(root, "release").isFile()) {
            throw new IOException("The archive has no release file: it is not a Java runtime");
        }
        if (!new File(root, "bin").isDirectory()) {
            throw new IOException("The runtime archive has no bin directory");
        }
        if (findJvmLibrary(root, 0) == null) {
            throw new IOException("The runtime archive has no libjvm.so");
        }
    }

    /** The JVM library of an installed runtime, or null: {@code lib/server/libjvm.so} (and arch variants). */
    public static File findJvmLibrary(File root, int depth) {
        File direct = new File(root, "server/libjvm.so");
        if (direct.isFile()) return direct;
        File[] children = root.listFiles();
        if (children == null || depth > 3) return null;
        for (File child : children) {
            if (!child.isDirectory()) continue;
            File found = findJvmLibrary(child, depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    private static boolean isZip(File file) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            byte[] magic = new byte[4];
            int read = input.read(magic);
            return read == 4 && magic[0] == 'P' && magic[1] == 'K';
        }
    }

    /**
     * Unpacks a {@code jre<n>-pojav.zip} into {@code destination}.
     *
     * <p>The upstream zip is flat ({@code zip -j -r}): it holds {@code universal.tar.xz},
     * {@code bin-<abi>.tar.xz}, {@code version} and a per-ABI {@code lib/<arch>/} tree at its root, for
     * every Android CPU at once. The universal archive carries the shared files, {@code bin-<abi>.tar.xz}
     * the device-specific JVM binaries, and {@code lib/<arch>/} holds the native libraries; the
     * per-ABI archives are selected by the ABI name of the process, so a 32-bit APK on a 64-bit phone
     * installs the 32-bit runtime. Zip entries that are not needed for this ABI are ignored, and an
     * archive that already is a plain runtime tree is handled by the directory branch at the end.
     */
    public static void extractRuntimeZip(File archive, String abiName, File destination, EntrySink tarSink)
            throws IOException {
        String abiToken = RuntimeAbi.token(abiName);
        if (abiToken == null) throw new IOException("Unknown APK ABI: " + abiName);
        File staged = new File(destination.getParentFile(), destination.getName() + ".zip-root");
        deleteTree(staged);
        if (!staged.mkdirs()) throw new IOException("Cannot create " + staged);
        boolean unpackedArchives = false;
        int files = 0;
        try {
            // 1. Entry-per-file archives (one directory per ABI, or a complete runtime tree).
            try (ZipFile zip = new ZipFile(archive)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (name.startsWith("/") || name.contains("..")) {
                        throw new IOException("Unsafe path in runtime archive: " + name);
                    }
                    String relative = stripAbiDirectory(name, abiName);
                    if (relative == null || relative.length() == 0) continue;
                    if (entry.isDirectory()) continue;
                    File target = new File(staged, relative);
                    if (!inside(staged, target)) throw new IOException("Unsafe path in runtime archive: " + name);
                    File parent = target.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                        throw new IOException("Cannot create " + parent);
                    }
                    try (InputStream input = zip.getInputStream(entry);
                         OutputStream output = new FileOutputStream(target)) {
                        copy(input, output);
                    }
                    files++;
                }
            }
            // 2. The nested per-CPU archives of the upstream layout.
            File universal = new File(staged, "universal.tar.xz");
            File bins = new File(staged, "bin-" + abiToken + ".tar.xz");
            if (universal.isFile()) {
                tarSink.unpack(universal, destination);
                unpackedArchives = true;
            }
            if (bins.isFile()) {
                tarSink.unpack(bins, destination);
                unpackedArchives = true;
            }
            // 3. Everything else (lib/<arch>/, release, bin/) moves into place, merged over the archives.
            File[] children = staged.listFiles();
            if (children != null) {
                for (File child : children) {
                    File target = new File(destination, child.getName());
                    if (child.isDirectory()) copyTree(child, target);
                    else if (!child.renameTo(target)) {
                        target.getParentFile().mkdirs();
                        Files.copy(child.toPath(), target.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        } finally {
            deleteTree(staged);
        }
        if (!unpackedArchives && files == 0) {
            throw new IOException("The runtime archive has no runtime for " + abiName);
        }
    }

    /**
     * Drops the ABI directory of an archive that has one ({@code arm64-v8a/lib/...}) and keeps
     * everything else as is. Null means "not for this ABI".
     */
    private static String stripAbiDirectory(String name, String abiName) {
        if (!name.contains("/")) return name;
        String first = name.substring(0, name.indexOf('/'));
        if (RuntimeAbi.isAbiName(first)) {
            if (!first.equals(abiName)) return null;
            String rest = name.substring(first.length() + 1);
            return rest;
        }
        return name;
    }

    /**
     * Writes the {@code pojav_version} marker of an installed archive, the way the bundled runtimes
     * get one: it lets {@code MultiRTUtils.readInternalRuntimeVersion} compare archives later instead
     * of treating a downloaded runtime as an outdated bundle and unpacking over it on every start.
     */
    public static void writeArchiveVersion(File runtime, String version) throws IOException {
        if (version == null || version.isEmpty()) return;
        Files.write(new File(runtime, "pojav_version").toPath(), version.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Installs the LWJGL 2 jars and the natives for one ABI. Each jar is verified against the digest
     * the release manifest published before it is kept.
     */
    public static Lwjgl2Layout installLwjgl2(File gameHome, String abiName, List<LwjglSelection.Asset> assets,
                                            List<File> downloaded, File nativeArchive,
                                            AssetVerifier packaged) throws IOException {
        if (abiName == null) throw new IOException("Unknown APK ABI");
        File directory = new File(gameHome, LwjglSelection.LWJGL2_DIRECTORY);
        File natives = new File(directory, LwjglSelection.LWJGL2_NATIVES_DIRECTORY);
        if (!natives.isDirectory() && !natives.mkdirs()) throw new IOException("Cannot create " + natives);
        List<File> jars = new ArrayList<>();
        String nativeDigest = null;
        for (int i = 0; i < assets.size(); i++) {
            LwjglSelection.Asset asset = assets.get(i);
            File file = downloaded.get(i);
            String actual = VerifiedDownload.sha256(file);
            if (asset.sha256 != null && !asset.sha256.equalsIgnoreCase(actual)) {
                throw new IOException("Checksum mismatch for " + asset.name);
            }
            if (asset.name.equals(LwjglSelection.nativeAsset(abiName))) {
                nativeDigest = actual;
                continue;
            }
            File target = new File(directory, asset.name);
            if (!file.renameTo(target)) {
                Files.copy(file.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            jars.add(target);
        }
        for (String jar : LwjglSelection.LWJGL2_JARS) {
            if (!new File(directory, jar).isFile()) throw new IOException("Missing " + jar + " in the download");
        }
        if (nativeDigest == null) throw new IOException("The LWJGL 2 native archive was not downloaded");
        extractNatives(nativeArchive, abiName, natives);
        // The upstream jar only carries liblwjgl{,64}.so; libglfw.so and libjawt.so come from the APK
        // (see tools/fetch_lwjgl2_natives.py), because the release does not publish them.
        File support = packaged == null ? null : unpackPackagedNatives(
                LwjglSelection.LWJGL2_PACKAGED_NATIVES + "/" + abiName, new File(directory, ".natives"), packaged);
        if (support != null) copyPackagedNatives(support, natives);
        File glfw = new File(natives, "libglfw.so");
        if (!glfw.isFile()) throw new IOException("The LWJGL 2 natives have no libglfw.so for " + abiName);
        Lwjgl2Layout layout = new Lwjgl2Layout(directory, jars, natives, glfw);
        if (!layout.isComplete()) throw new IOException("The LWJGL 2 install is incomplete");
        // The marker is written last: an interrupted install is simply repeated on the next start.
        Files.write(new File(directory, "version").toPath(),
                LwjglSelection.LWJGL2_VERSION.getBytes(StandardCharsets.UTF_8));
        // Only needed until the natives are in place; the checks above already read them.
        File temporary = new File(directory, ".natives");
        if (temporary.isDirectory()) {
            File[] leftovers = temporary.listFiles();
            if (leftovers != null) for (File leftover : leftovers) leftover.delete();
            temporary.delete();
        }
        return layout;
    }

    /**
     * Extracts the LWJGL 2 support libraries this APK packages for the current ABI.
     *
     * <p>They live in {@code assets/lwjgl2/<abi>/} (fetched at build time, see
     * {@link LwjglSelection#LWJGL2_PACKAGED_NATIVES}) and are checked against the digests recorded
     * there before any of them is written, so a corrupted or mismatched APK fails with a clear error
     * instead of a dlopen failure inside the game.
     *
     * @param verifier reads an asset and returns its SHA-256, or null when it does not exist
     * @return the directory holding the verified files
     */
    public static File unpackPackagedNatives(String assetDirectory, File destination,
                                             AssetVerifier verifier) throws IOException {
        if (!destination.isDirectory() && !destination.mkdirs() && !destination.isDirectory()) {
            throw new IOException("Cannot create " + destination);
        }
        int copied = 0;
        for (String name : LWJGL2_SUPPORT_NATIVES) {
            String asset = assetDirectory + "/" + name;
            String expected = verifier.digestOf(asset + ".sha256");
            if (expected == null) continue;
            File target = new File(destination, name);
            verifier.copy(asset, target);
            String actual = VerifiedDownload.sha256(target);
            if (!actual.equalsIgnoreCase(expected.trim())) {
                target.delete();
                throw new IOException(name + " does not match its recorded digest");
            }
            copied++;
        }
        if (copied != LWJGL2_SUPPORT_NATIVES.length) {
            throw new IOException("This build has no LWJGL 2 support libraries for its ABI");
        }
        return destination;
    }

    /**
     * Copies the LWJGL 2 support libraries next to the downloaded ones.
     *
     * <p>{@code liblwjgl.so} links against {@code libglfw.so} and {@code libjawt.so}; upstream builds
     * the first into the release jar and keeps the other two only in its source tree, so the APK
     * ships them in {@code assets/lwjgl2/<abi>/} (see tools/fetch_lwjgl2_natives.py). Copying rather
     * than adding them to {@code jniLibs} keeps this {@code libjawt.so} away from the launcher's own,
     * and lets the verifier check it before anything is copied. Missing files are not an error here:
     * the layout check below reports the install as unusable.
     */
    public static int copyPackagedNatives(File packagedNatives, File natives) throws IOException {
        if (packagedNatives == null || !packagedNatives.isDirectory()) return 0;
        File[] files = packagedNatives.listFiles();
        if (files == null) return 0;
        int copied = 0;
        for (File file : files) {
            if (!file.isFile() || !file.getName().endsWith(".so")) continue;
            Files.copy(file.toPath(), new File(natives, file.getName()).toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            copied++;
        }
        return copied;
    }

    /**
     * Extracts the shared libraries of a native archive.
     *
     * <p>The upstream build zips {@code liblwjgl.so} and {@code liblwjgl64.so} at the archive root
     * ({@code zip ../libs/lwjgl-native-$1.jar liblwjgl.so liblwjgl64.so} in its {@code build_ci.sh}),
     * while other archives keep them under an ABI directory. Both layouts are accepted, and only
     * {@code *.so} files are ever written. Every entry name is checked before writing, so an archive
     * cannot escape {@code natives}.
     */
    public static void extractNatives(File archive, String abiName, File natives) throws IOException {
        String prefix = abiName + "/";
        int extracted = 0;
        try (ZipInputStream zip = new ZipInputStream(new FileInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory() || !name.endsWith(".so")) continue;
                String fileName = name.contains("/") ? name.substring(name.lastIndexOf('/') + 1) : name;
                // A prefixed archive only contributes its own ABI; a flat one contributes everything.
                boolean prefixed = name.contains("/");
                if (prefixed && !name.startsWith(prefix)) continue;
                if (fileName.isEmpty() || fileName.contains("/")) continue;
                File target = new File(natives, fileName);
                if (!inside(natives, target)) throw new IOException("Unsafe path in native archive: " + name);
                try (OutputStream out = new FileOutputStream(target)) {
                    copy(zip, out);
                }
                extracted++;
            }
        } catch (ZipException e) {
            throw new IOException("Damaged LWJGL 2 native archive: " + e.getMessage(), e);
        }
        if (extracted == 0) {
            throw new IOException("The LWJGL 2 native archive has no " + abiName + " libraries");
        }
    }

    /**
     * Whether the LWJGL 2 build is installed for this ABI: every jar, the ABI's natives and a
     * {@code version} marker.
     */
    public static boolean isLwjgl2Installed(File gameHome, String abiName) {
        return layoutIfInstalled(gameHome, abiName) != null;
    }

    /**
     * The installed LWJGL 2 layout, or null when it is missing or incomplete.
     *
     * <p>Linux LWJGL 2 loads {@code liblwjgl.so} or {@code liblwjgl64.so} depending on
     * {@code os.arch} (aarch64 takes the non-64 name first, see {@code Sys.loadLibrary}), so either
     * one is accepted; the window backend, {@code libglfw.so}, is always required.
     */
    public static Lwjgl2Layout layoutIfInstalled(File gameHome, String abiName) {
        if (abiName == null) return null;
        File directory = new File(gameHome, LwjglSelection.LWJGL2_DIRECTORY);
        if (!new File(directory, "version").isFile()) return null;
        List<File> jars = new ArrayList<>();
        for (String jar : LwjglSelection.LWJGL2_JARS) {
            File file = new File(directory, jar);
            if (!file.isFile()) return null;
            jars.add(file);
        }
        File natives = new File(directory, LwjglSelection.LWJGL2_NATIVES_DIRECTORY);
        File glfw = new File(natives, "libglfw.so");
        boolean jni = new File(natives, "liblwjgl.so").isFile() || new File(natives, "liblwjgl64.so").isFile();
        if (!jni || !glfw.isFile()) return null;
        return new Lwjgl2Layout(directory, jars, natives, glfw);
    }

    /** Whether {@code directory} has room for {@code neededBytes} more; unknown space counts as room. */
    public static boolean hasFreeSpace(File directory, long neededBytes) {
        long usable = directory == null ? 0 : directory.getUsableSpace();
        return usable <= 0 || usable > neededBytes;
    }

    /** Deletes a file or directory tree; missing paths are not an error. */
    public static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static boolean inside(File root, File file) throws IOException {
        String canonicalRoot = root.getCanonicalPath();
        String canonicalFile = file.getCanonicalPath();
        return canonicalFile.equals(canonicalRoot) || canonicalFile.startsWith(canonicalRoot + File.separator);
    }

    private static void copyTree(File source, File target) throws IOException {
        if (!target.isDirectory() && !target.mkdirs()) throw new IOException("Cannot create " + target);
        File[] children = source.listFiles();
        if (children == null) return;
        for (File child : children) {
            File destination = new File(target, child.getName());
            if (child.isDirectory()) copyTree(child, destination);
            else {
                try (InputStream input = new FileInputStream(child);
                     OutputStream output = new FileOutputStream(destination)) {
                    copy(input, output);
                }
            }
        }
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
    }
}

package net.kdt.pojavlaunch.multirt;

import static org.apache.commons.io.FileUtils.listFiles;

import android.system.Os;

import com.kdt.mcgui.ProgressLayout;
import com.movtery.zalithlauncher.R;
import com.movtery.zalithlauncher.feature.log.Logging;
import com.movtery.zalithlauncher.feature.unpack.Jre;
import com.movtery.zalithlauncher.utils.path.PathManager;
import com.movtery.zalithlauncher.utils.stringutils.SortStrings;

import net.kdt.pojavlaunch.Tools;
import net.kdt.pojavlaunch.utils.MathUtils;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;

public class MultiRTUtils {

    private static final HashMap<String,Runtime> sCache = new HashMap<>();

    private static final File RUNTIME_FOLDER = new File(PathManager.DIR_MULTIRT_HOME);
    private static final String JAVA_VERSION_STR = "JAVA_VERSION=\"";
    private static final String OS_ARCH_STR = "OS_ARCH=\"";

    public static List<Runtime> getRuntimes() {
        if (!RUNTIME_FOLDER.exists() && !RUNTIME_FOLDER.mkdirs()) {
            throw new RuntimeException("Failed to create runtime directory");
        }

        ArrayList<Runtime> runtimes = new ArrayList<>();
        File[] files = RUNTIME_FOLDER.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isFile()) continue;

                String fileName = file.getName();
                Runtime runtime = read(fileName);

                for (Jre jre : Jre.getEntries()) {
                    if (jre.getJreName().equals(fileName)) {
                        runtime.isProvidedByLauncher = true;
                        break;
                    }
                }

                runtimes.add(runtime);
            }
        } else {
            throw new RuntimeException("The runtime directory does not exist");
        }

        runtimes.sort((o1, o2) -> {
            String thisRuntime = o1.versionString != null ? o1.versionString : o1.name;
            String otherRuntime = o2.versionString != null ? o2.versionString : o2.name;
            return -SortStrings.compareClassVersions(thisRuntime, otherRuntime);
        });

        return runtimes;
    }

    public static String getExactJreName(int majorVersion) {
        for (Runtime runtime : getRuntimes()) {
            if (runtime.javaVersion == majorVersion && RuntimeSelection.compatible(runtime, majorVersion, Tools.DEVICE_ARCHITECTURE))
                return runtime.name;
        }
        return null;
    }

    public static String getNearestJreName(int majorVersion) {
        Runtime selected = RuntimeSelection.select(getRuntimes(), majorVersion, Tools.DEVICE_ARCHITECTURE, null);
        return selected == null ? null : selected.name;
    }

    public static void installRuntimeNamed(String nativeLibDir, InputStream runtimeInputStream, String name) throws IOException {
        File dest = new File(RUNTIME_FOLDER,"/"+name);
        if(dest.exists()) FileUtils.deleteDirectory(dest);
        uncompressTarXZ(runtimeInputStream,dest);
        runtimeInputStream.close();
        unpack200(nativeLibDir,RUNTIME_FOLDER + "/" + name);
        ProgressLayout.clearProgress(ProgressLayout.UNPACK_RUNTIME);
        read(name);
    }

    public static void postPrepare(String name) throws IOException {
        File dest = new File(RUNTIME_FOLDER,"/" + name);
        if(!dest.exists()) return;
        Runtime runtime = read(name);
        String libFolder = "lib";
        if(new File(dest,libFolder + "/" + runtime.arch).exists()) libFolder = libFolder + "/" + runtime.arch;
        File ftIn = new File(dest, libFolder + "/libfreetype.so.6");
        File ftOut = new File(dest, libFolder + "/libfreetype.so");
        if (ftIn.exists() && (!ftOut.exists() || ftIn.length() != ftOut.length())) {
            if(!ftIn.renameTo(ftOut)) throw new IOException("Failed to rename freetype");
        }

        // Refresh libraries
        copyDummyNativeLib("libawt_xawt.so", dest, libFolder);
    }

    public static void installRuntimeNamedBinpack(InputStream universalFileInputStream, InputStream platformBinsInputStream, String name, String binpackVersion) throws IOException {
        File dest = new File(RUNTIME_FOLDER,"/"+name);
        if(dest.exists()) FileUtils.deleteDirectory(dest);
        installRuntimeNamedNoRemove(universalFileInputStream,dest);
        installRuntimeNamedNoRemove(platformBinsInputStream,dest);

        unpack200(PathManager.DIR_NATIVE_LIB,RUNTIME_FOLDER + "/" + name);

        File binpack_verfile = new File(RUNTIME_FOLDER,"/"+name+"/pojav_version");
        FileOutputStream fos = new FileOutputStream(binpack_verfile);
        fos.write(binpackVersion.getBytes());
        fos.close();

        ProgressLayout.clearProgress(ProgressLayout.UNPACK_RUNTIME);

        forceReread(name);
    }


    public static String readInternalRuntimeVersion(String name) {
        File versionFile = new File(RUNTIME_FOLDER,"/" + name + "/pojav_version");
        try {
            if (versionFile.exists()) {
                return Tools.read(versionFile.getAbsolutePath());
            }else{
                return null;
            }
        }catch (IOException e) {
            Logging.e("ReadInternalRuntimeVersion", Tools.printToString(e));
            return null;
        }
    }

    public static void removeRuntimeNamed(String name) throws IOException {
        File dest = new File(RUNTIME_FOLDER, name);
        if(dest.exists()) {
            FileUtils.deleteDirectory(dest);
            sCache.remove(name);
        }
    }

    public static File getRuntimeHome(String name) {
        File dest = new File(RUNTIME_FOLDER, name);
        Logging.i("MiltiRTUitls", "Dest exists? "+dest.exists());
        if((!dest.exists()) || MultiRTUtils.forceReread(name).versionString == null) throw new RuntimeException("Selected runtime is broken!");
        return dest;
    }

    public static Runtime forceReread(String name) {
        sCache.remove(name);
        return read(name);
    }

    public static Runtime read(String name) {
        Runtime returnRuntime = sCache.get(name);
        if(returnRuntime != null) return returnRuntime;
        File release = new File(RUNTIME_FOLDER,name+"/release");
        if(!release.exists()) {
            return new Runtime(name);
        }
        try {
            String content = Tools.read(release.getAbsolutePath());
            String javaVersion = Tools.extractUntilCharacter(content, JAVA_VERSION_STR, '"');
            String osArch = Tools.extractUntilCharacter(content, OS_ARCH_STR, '"');
            if(javaVersion != null && osArch != null) {
                int javaVersionInt = RuntimeSelection.majorVersion(javaVersion);
                File home = new File(RUNTIME_FOLDER, name);
                // A packed runtime (Java 8) whose archives were never unpacked cannot start a game. Report it
                // as unusable instead of offering it for selection: the splash screen re-unpacks it because the
                // version marker was never written (see unpack200 and UnpackJreTask.isNeedUnpack).
                if (javaVersionInt == 8 && hasUnpackedArchives(home)) {
                    Logging.w("MULTIRT", "Runtime '" + name + "' is missing its unpacked Java archives; it will be repaired on the next launcher start");
                    returnRuntime = new Runtime(name);
                } else {
                    returnRuntime = new Runtime(name, javaVersion, osArch, javaVersionInt);
                }
            }else{
                returnRuntime =  new Runtime(name);
            }
        }catch(IOException | NumberFormatException e) {
            returnRuntime =  new Runtime(name);
        }
        sCache.put(name, returnRuntime);
        return returnRuntime;
    }

    /**
     * Unpacks all .pack files into .jar. Serves only Java 8, as Java 9 brought project jigsaw.
     *
     * <p>Java 8 is the only bundled runtime whose classes are shipped packed, so a failed
     * {@code unpack200} leaves a runtime that looks installed (a {@code release} file, the right ABI) but
     * cannot start a game: {@code rt.jar} is missing and the JVM dies with "Could not find or load main
     * class". The old code ignored the exit code, so that state was permanent - the version marker was
     * written anyway and the splash screen never retried. Every failure is now thrown, which keeps the
     * marker unwritten (see UnpackJreTask) so the next launcher start unpacks the runtime again, and the
     * captured output says why it failed.
     *
     * @param nativeLibraryDir The native lib path, required to execute the unpack200 binary
     * @param runtimePath The path to the runtime to walk into
     */
    private static void unpack200(String nativeLibraryDir, String runtimePath) throws IOException {
        Collection<File> files = listFiles(new File(runtimePath), new String[]{"pack"}, true);
        if (files.isEmpty()) return; // Java 9+ runtimes have no packed classes

        File tool = new File(nativeLibraryDir, "libunpack200.so");
        if (!tool.isFile()) {
            throw new IOException("The Java 8 unpacker is missing from this installation (" + tool
                    + "); reinstall the launcher to repair it.");
        }

        List<String> failures = new ArrayList<>();
        for (File pack : files) {
            String path = pack.getAbsolutePath();
            File jar = new File(path.substring(0, path.length() - ".pack".length()));
            // A zero-length or half-written jar from an interrupted run must not be mistaken for success.
            if (jar.exists() && !jar.delete()) {
                failures.add(pack.getName() + " (could not delete the previous " + jar.getName() + ")");
                continue;
            }
            int exitCode;
            String output;
            Process process = null;
            try {
                process = new ProcessBuilder()
                        .directory(new File(nativeLibraryDir))
                        .command(tool.getAbsolutePath(), "-r", path, jar.getAbsolutePath())
                        .redirectErrorStream(true)
                        .start();
                // Drain the pipe before waiting: a full stdout buffer would block unpack200 forever.
                output = readCapped(process.getInputStream(), 2048);
                exitCode = process.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (process != null) process.destroy();
                throw new IOException("Interrupted while unpacking " + pack.getName(), e);
            } finally {
                if (process != null) process.destroy();
            }
            long length = jar.isFile() ? jar.length() : 0L;
            if (exitCode != 0 || length <= 0L) {
                if (jar.isFile()) //noinspection ResultOfMethodCallIgnored
                    jar.delete();
                failures.add(pack.getName() + " (exit " + exitCode + ", "
                        + (output.isEmpty() ? "no output" : output) + ")");
            }
        }
        if (!failures.isEmpty()) {
            throw new IOException("Could not unpack the Java 8 runtime, so it would not start: "
                    + String.join("; ", failures));
        }
        Logging.i("MULTIRT", "Unpacked " + files.size() + " Java 8 archive(s) for " + runtimePath);
    }

    /** Reads a stream to its end as UTF-8, keeping at most {@code maxChars} characters. Never blocks on EOF. */
    private static String readCapped(java.io.InputStream stream, int maxChars) throws IOException {
        StringBuilder out = new StringBuilder();
        try (java.io.Reader reader = new java.io.InputStreamReader(stream, "UTF-8")) {
            char[] buffer = new char[1024];
            int count;
            while ((count = reader.read(buffer)) != -1) {
                if (out.length() < maxChars) out.append(buffer, 0, Math.min(count, maxChars - out.length()));
            }
        }
        return out.toString().replace('\n', ' ').trim();
    }

    /**
     * Whether the named runtime still holds packed classes that were never unpacked. Java 8 is the only
     * runtime that ships them, so this is false for every other version; it is the marker-independent
     * signal the splash screen uses to repair a Java 8 runtime left broken by an interrupted install.
     */
    public static boolean hasUnpackedPacks(String name) {
        return hasUnpackedArchives(new File(RUNTIME_FOLDER, name));
    }

    /**
     * Whether the runtime directory holds {@code .pack} archives whose {@code .jar} was never produced.
     * Only Java 8 runtimes are packed, and an unpacked one is what a launch needs.
     */
    private static boolean hasUnpackedArchives(File runtimeHome) {
        Collection<File> packs = listFiles(runtimeHome, new String[]{"pack"}, true);
        for (File pack : packs) {
            String path = pack.getAbsolutePath();
            File jar = new File(path.substring(0, path.length() - ".pack".length()));
            if (!jar.isFile() || jar.length() <= 0L) return true;
        }
        return false;
    }

    @SuppressWarnings("SameParameterValue")
    private static void copyDummyNativeLib(String name, File dest, String libFolder) throws IOException {
        File fileLib = new File(dest, "/"+libFolder + "/" + name);
        FileInputStream is = new FileInputStream(new File(PathManager.DIR_NATIVE_LIB, name));
        FileOutputStream os = new FileOutputStream(fileLib);
        IOUtils.copy(is, os);
        is.close();
        os.close();
    }

    private static void installRuntimeNamedNoRemove(InputStream runtimeInputStream, File dest) throws IOException {
        uncompressTarXZ(runtimeInputStream,dest);
        runtimeInputStream.close();
    }

    private static void uncompressTarXZ(final InputStream tarFileInputStream, final File dest) throws IOException {
        net.kdt.pojavlaunch.utils.FileUtils.ensureDirectory(dest);
        final String canonicalDest = dest.getCanonicalPath();

        byte[] buffer = new byte[8192];
        try (TarArchiveInputStream tarIn = new TarArchiveInputStream(
                new XZCompressorInputStream(tarFileInputStream))) {
            TarArchiveEntry tarEntry;
            while ((tarEntry = tarIn.getNextTarEntry()) != null) {
                final String tarEntryName = tarEntry.getName();
                // publishProgress(null, "Unpacking " + tarEntry.getName());
                ProgressLayout.setProgress(ProgressLayout.UNPACK_RUNTIME, 100, R.string.generic_unpacking, tarEntryName);

                // Runtimes can be imported by the user, so entry names are untrusted:
                // refuse anything that would be written outside of the runtime directory.
                File destPath = net.kdt.pojavlaunch.utils.FileUtils.resolveSafeChild(canonicalDest, dest, tarEntryName);
                net.kdt.pojavlaunch.utils.FileUtils.ensureParentDirectory(destPath);
                if (tarEntry.isSymbolicLink()) {
                    try {
                        // android.system.Os.symlink(target, linkPath): the link is created at destPath and
                        // points to the archived link target. (The arguments used to be swapped, so the
                        // link was created relative to the process working directory and always failed.)
                        Os.symlink(tarEntry.getLinkName(), destPath.getAbsolutePath());
                    } catch (Throwable e) {
                        Logging.e("MultiRT", Tools.printToString(e));
                    }
                } else if (tarEntry.isDirectory()) {
                    net.kdt.pojavlaunch.utils.FileUtils.ensureDirectory(destPath);
                } else if (!destPath.exists() || destPath.length() != tarEntry.getSize()) {
                    try (FileOutputStream os = new FileOutputStream(destPath)) {
                        IOUtils.copyLarge(tarIn, os, buffer);
                    }
                }
            }
        }
    }
}

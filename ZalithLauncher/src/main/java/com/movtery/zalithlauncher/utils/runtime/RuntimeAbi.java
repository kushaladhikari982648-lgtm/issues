package com.movtery.zalithlauncher.utils.runtime;

/**
 * Which Java runtime a device can actually run, and how to name its download.
 *
 * <p>Android has two different answers to "is this phone 32 or 64 bit", and the launcher must use the
 * second one:
 * <ul>
 *   <li>the phone may be 64-bit while the installed APK is the 32-bit one (Android installs the 32-bit
 *       APK on 64-bit phones when only that ABI is available, or when the user sideloaded it);</li>
 *   <li>the embedded JVM runs inside the app process, so its bitness, and the bitness of every native
 *       library it loads, must match the process - not the CPU.</li>
 * </ul>
 * {@code Tools.DEVICE_ARCHITECTURE} is resolved from the APK's native library directory plus
 * {@code Process.is64Bit()} and is therefore the process ABI. This class turns that value into the
 * names used by the runtime archives ({@code arm}, {@code arm64}, {@code x86}, {@code x86_64}) and
 * checks that a downloaded runtime really matches it.
 *
 * <p>Pure policy (no Android imports) so it is unit tested on a plain JVM; the constants mirror
 * {@code net.kdt.pojavlaunch.Architecture}.
 */
public final class RuntimeAbi {
    private RuntimeAbi() {}

    /** Mirrors {@code Architecture.UNSUPPORTED_ARCH}. */
    public static final int UNSUPPORTED = -1;
    public static final int ARM64 = 0x1;
    public static final int ARM = 0x2;
    public static final int X86 = 0x4;
    public static final int X86_64 = 0x8;

    /** Runtime archive name of the ABI ({@code bin-<token>.tar.xz}), or null when unknown. */
    public static String token(int processArch) {
        switch (processArch) {
            case ARM64: return "arm64";
            case ARM: return "arm";
            case X86: return "x86";
            case X86_64: return "x86_64";
            default: return null;
        }
    }

    /** Whether {@code name} is an Android ABI directory name ({@code arm64-v8a}, {@code x86_64}, ...). */
    public static boolean isAbiName(String name) {
        if (name == null) return false;
        switch (name) {
            case "arm64-v8a": case "armeabi-v7a": case "armeabi": case "x86": case "x86_64": case "mips": case "mips64":
                return true;
            default:
                return false;
        }
    }

    /**
     * The runtime archive token ({@code arm}, {@code arm64}, {@code x86}, {@code x86_64}) of an
     * Android ABI directory name: what {@code bin-<token>.tar.xz} and {@code lib/<arch>/} use.
     * Null when the ABI is unknown.
     */
    public static String token(String abiName) {
        if (abiName == null) return null;
        switch (abiName) {
            case "arm64-v8a": return "arm64";
            case "armeabi-v7a": case "armeabi": return "arm";
            case "x86": return "x86";
            case "x86_64": return "x86_64";
            default: return null;
        }
    }

    /** Android ABI directory name ({@code lib/<this>/}), or null when unknown. */
    public static String abiName(int processArch) {
        switch (processArch) {
            case ARM64: return "arm64-v8a";
            case ARM: return "armeabi-v7a";
            case X86: return "x86";
            case X86_64: return "x86_64";
            default: return null;
        }
    }

    public static boolean is64Bit(int processArch) {
        return processArch == ARM64 || processArch == X86_64;
    }

    /** Human readable ABI for the settings screen and the log, e.g. {@code arm64-v8a (64-bit)}. */
    public static String describe(int processArch) {
        String abi = abiName(processArch);
        if (abi == null) return "unknown ABI";
        int bits = is64Bit(processArch) ? 64 : 32;
        return abi + " (" + bits + "-bit process)";
    }

    /** {@code bin-<token>.tar.xz}: the per-CPU part of a runtime archive. */
    public static String binPackName(int processArch) {
        String token = token(processArch);
        return token == null ? null : "bin-" + token + ".tar.xz";
    }

    /**
     * The Java runtimes a device can run. Java 25 has no 32-bit x86 build, so an x86 process must
     * not be offered it (UnpackJreTask skips the same combination for the bundled runtimes).
     */
    public static boolean supportsJavaVersion(int processArch, int javaVersion) {
        if (processArch == UNSUPPORTED) return false;
        if (javaVersion < 8) return false;
        if (processArch == X86 && javaVersion >= 25) return false;
        return javaVersion == 8 || javaVersion == 11 || javaVersion == 17 || javaVersion == 21 || javaVersion == 25;
    }

    /**
     * The Java versions offered for download, newest first: the ones a 32-bit x86 device cannot run
     * are left out here, so callers never try to install a runtime that cannot start.
     */
    public static int[] downloadableJavaVersions(int processArch) {
        int[] all = {25, 21, 17, 8};
        int count = 0;
        for (int version : all) if (supportsJavaVersion(processArch, version)) count++;
        int[] result = new int[count];
        int index = 0;
        for (int version : all) if (supportsJavaVersion(processArch, version)) result[index++] = version;
        return result;
    }

    /**
     * Whether the {@code release} file of a runtime describes an architecture this process can run.
     * The file contains {@code OS_ARCH="aarch64"} (or {@code i386}, {@code amd64}, {@code arm}, ...).
     */
    public static boolean releaseMatches(String releaseOsArch, int processArch) {
        if (releaseOsArch == null || processArch == UNSUPPORTED) return false;
        String arch = releaseOsArch.toLowerCase(java.util.Locale.ROOT).trim();
        if (processArch == ARM64) return arch.equals("aarch64") || arch.contains("arm64");
        if (processArch == ARM) return arch.equals("arm") || arch.contains("arm32") || arch.equals("aarch32");
        if (processArch == X86_64) return arch.equals("amd64") || arch.equals("x86_64") || arch.contains("x86_64");
        return arch.equals("i386") || arch.equals("i486") || arch.equals("i586") || arch.equals("i686") || arch.equals("x86");
    }

    /**
     * The SHA-256 published by the GitHub release API ({@code "digest": "sha256:..."}), or null when
     * the API returned nothing usable. Older uploads have no digest at all.
     */
    public static String digestFromApiValue(String digest) {
        if (digest == null) return null;
        String value = digest.trim();
        int colon = value.indexOf(':');
        if (colon >= 0) value = value.substring(colon + 1);
        value = value.toLowerCase(java.util.Locale.ROOT);
        if (value.length() != 64) return null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) return null;
        }
        return value;
    }

    /** A runtime is "the right one" when both its Java version and its ABI match the process. */
    public static boolean isUsable(int processArch, int wantedJavaVersion, int runtimeJavaVersion, String runtimeArch) {
        return supportsJavaVersion(processArch, wantedJavaVersion)
                && runtimeJavaVersion == wantedJavaVersion
                && releaseMatches(runtimeArch, processArch);
    }
}

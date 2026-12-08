package com.movtery.zalithlauncher.feature.download

import android.content.Context
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.context.ContextExecutor
import com.movtery.zalithlauncher.feature.log.Logging
import com.movtery.zalithlauncher.launch.LwjglSelection
import com.movtery.zalithlauncher.task.TaskExecutors
import com.movtery.zalithlauncher.utils.path.PathManager
import com.movtery.zalithlauncher.utils.path.UrlManager
import com.movtery.zalithlauncher.utils.runtime.RuntimeAbi
import com.movtery.zalithlauncher.utils.runtime.RuntimeDownloadPlan
import com.movtery.zalithlauncher.utils.runtime.RuntimeDownloadPlan.Installed
import java.io.File
import java.io.IOException
import net.kdt.pojavlaunch.Architecture
import net.kdt.pojavlaunch.Tools
import net.kdt.pojavlaunch.multirt.MultiRTUtils
import net.kdt.pojavlaunch.multirt.RuntimeSelection
import okhttp3.OkHttpClient

/**
 * Detects which runtimes this device can actually run (the process ABI, not the phone CPU) and
 * downloads the ones that are missing.
 *
 * Two things are managed here:
 *
 * 1. **Java runtimes.** The APK bundles Java 8/17/21/25 for the ABI it was built for, and the splash
 *    screen repairs them when the ABI does not match. That still leaves devices with no usable
 *    runtime: a Java 11 profile, or a runtime directory left over from the 32-bit APK after switching
 *    to the 64-bit one. When a launch finds no compatible runtime, the matching upstream Android
 *    OpenJDK build is downloaded, verified against its published SHA-256 and installed as
 *    `Orbit-<java>-<abi>` - the ABI directory of the zip this process can run.
 * 2. **LWJGL 2.** Pre-1.13 versions use the LWJGL 2 API. Instead of the lwjglx compatibility layer
 *    (which the old Forge versions break), the Android LWJGL 2 build is downloaded once and used
 *    through the launcher's own GLFW bridge.
 *
 * Network work runs on [TaskExecutors]' pool; callers get progress callbacks.
 */
object RuntimeManager {
    private const val LOG_TAG = "RuntimeManager"
    /** Runtime zips are ~30-45 MB; the cap only stops a wrong URL from filling the storage. */
    private const val MAX_RUNTIME_BYTES = 200L * 1024 * 1024
    private const val MAX_LWJGL_BYTES = 20L * 1024 * 1024
    /** A runtime needs ~350 MB unpacked next to the download itself. */
    private const val REQUIRED_FREE_BYTES = 400L * 1024 * 1024

    private val client: OkHttpClient by lazy { UrlManager.createOkHttpClient() }

    /** Progress of a download; a Kotlin lambda can be passed directly, so it must stay a fun interface. */
    fun interface Progress {
        fun onProgress(text: String, downloaded: Long, total: Long)
    }

    private fun downloadDir(): File = File(PathManager.DIR_APP_CACHE, "runtime_download").also { it.mkdirs() }

    fun processArch(): Int = Tools.DEVICE_ARCHITECTURE

    fun abiName(arch: Int = processArch()): String? = RuntimeAbi.abiName(arch)

    fun deviceDescription(): String = RuntimeAbi.describe(processArch())

    private fun installed(): List<Installed> = MultiRTUtils.getRuntimes().map {
        Installed(it.name, it.javaVersion, it.arch ?: "", it.isProvidedByLauncher)
    }

    /** Whether a Minecraft version can start on this device now, and what is missing when it cannot. */
    fun checkJavaRuntime(minimumJavaVersion: Int): RuntimeDownloadPlan.Plan =
        RuntimeDownloadPlan.plan(minimumJavaVersion, processArch(), installed())

    /**
     * A JVM property that makes Java report the Android ABI instead of the host name the interpreter
     * was built for.
     *
     * <p>LWJGL 2 picks its native library from {@code os.arch}: {@code amd64}/{@code x86_64} makes it
     * load {@code liblwjgl64.so}, {@code aarch64} the plain {@code liblwjgl.so}. The Android OpenJDK
     * builds are configured for their target (the 64-bit ARM one reports {@code aarch64}), but a
     * runtime built with a different host triplet would look for a library that is not in the
     * downloaded natives - so the ABI is pinned here, for the pre-1.13 launches only.
     */
    fun lwjgl2ArchProperty(): String? {
        val arch = processArch()
        val name = when (arch) {
            RuntimeAbi.ARM64 -> "aarch64"
            RuntimeAbi.ARM -> "arm"
            RuntimeAbi.X86_64 -> "amd64"
            RuntimeAbi.X86 -> "i386"
            else -> return null
        }
        return "-Dos.arch=$name"
    }

    /** The installed runtime that fits this game, or "" when there is none. */
    fun findUsableRuntime(minimumJavaVersion: Int): String {
        val wanted = RuntimeDownloadPlan.nearestBundledVersion(minimumJavaVersion)
        val selected = RuntimeSelection.select(MultiRTUtils.getRuntimes(), wanted, processArch(), "") ?: return ""
        return selected.name
    }

    /** Runs [work] on the launcher's background pool; [onError] is called on the UI thread. */
    fun runAsync(work: () -> Unit, onError: (Throwable) -> Unit) {
        TaskExecutors.getDefault().execute {
            try {
                work()
            } catch (e: Throwable) {
                Logging.e(LOG_TAG, "Background task failed: ${Tools.printToString(e)}")
                TaskExecutors.runInUIThread { onError(e) }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Java runtimes
    // ---------------------------------------------------------------------------------------------

    /** The release document of the upstream runtime project, or null when it cannot be read. */
    private fun runtimeManifest(): String? = try {
        val request = UrlManager.createRequestBuilder(RuntimeDownloadPlan.UPSTREAM_MANIFEST)
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) response.body?.string() else null
        }
    } catch (e: Exception) {
        Logging.w(LOG_TAG, "Cannot read the runtime manifest: ${e.message}")
        null
    }

    /**
     * Downloads and installs the runtime [plan] asks for. Must not run on the UI thread.
     * @return the installed runtime's name
     */
    fun installPlannedRuntime(plan: RuntimeDownloadPlan.Plan, progress: Progress?): String {
        if (!plan.needsDownload()) throw IOException("No runtime download is needed")
        return downloadAndInstall(plan.javaVersion, progress)
    }

    /** The Java versions this ABI can run that upstream publishes a download for (newest first). */
    fun availableJavaVersions(): List<Int> = RuntimeDownloadPlan.downloadableVersions(processArch())

    /**
     * Whether a runtime for this Java version, built for this process ABI, is installed.
     * A half-unpacked directory is skipped: every install is staged (see RuntimeInstaller), so a
     * directory without a readable version is a leftover, not a runtime.
     */
    fun hasRuntime(javaVersion: Int): Boolean =
        MultiRTUtils.getRuntimes().any {
            it.versionString != null && it.javaVersion == javaVersion &&
                    RuntimeAbi.releaseMatches(it.arch ?: "", processArch())
        }

    /**
     * Downloads and installs [javaVersion] for this device. Must not run on the UI thread.
     * @return the installed runtime's name
     */
    fun installJavaVersion(javaVersion: Int, progress: Progress?): String =
        downloadAndInstall(javaVersion, progress)

    /**
     * The one download path: resolve the per-ABI archive out of the release manifest, verify and
     * install it under a name that records the ABI. The zip holds every ABI, so a 32-bit APK on a
     * 64-bit phone still gets a 32-bit runtime (see RuntimeDownloadPlan).
     */
    private fun downloadAndInstall(javaVersion: Int, progress: Progress?): String {
        val arch = processArch()
        if (abiName(arch) == null) throw IOException("Unknown APK ABI")
        val manifest = runtimeManifest() ?: throw IOException("The runtime list cannot be downloaded")
        val asset = RuntimeDownloadPlan.asset(javaVersion, manifest)
            ?: throw IOException("No Java $javaVersion build is published for this device")
        val directory = downloadDir()
        if (!RuntimeInstaller.hasFreeSpace(directory, REQUIRED_FREE_BYTES)) {
            throw IOException("Not enough free storage for a Java runtime")
        }
        val target = File(directory, asset.name)
        progress?.onProgress(asset.name, 0, -1)
        VerifiedDownload.download(
            client, asset.url(), target, asset.sha256, asset.size, MAX_RUNTIME_BYTES
        ) { downloaded, total -> progress?.onProgress(asset.name, downloaded, total) }
        try {
            val name = RuntimeDownloadPlan.runtimeName(javaVersion, arch)
            installRuntimeArchive(target, name, abiName(arch), asset.version)
            return name
        } finally {
            target.delete()
        }
    }

    /** Unpacks a verified runtime archive as [name] and prepares it for the JVM loader. */
    fun installRuntimeArchive(archive: File, name: String, abi: String?, archiveVersion: String? = null) {
        val libDirectory = File(PathManager.DIR_MULTIRT_HOME)
        if (!libDirectory.isDirectory && !libDirectory.mkdirs()) throw IOException("Cannot create $libDirectory")
        RuntimeInstaller.installRuntime(archive, libDirectory, name, abi) { source, destination ->
            unpackTarXz(source, destination)
        }
        // Same post-processing the bundled runtimes get: freetype naming and the AWT stub library.
        MultiRTUtils.postPrepare(name)
        // The marker the splash screen compares: without it this runtime would look like an outdated
        // bundled one and be re-unpacked over on every launcher start.
        RuntimeInstaller.writeArchiveVersion(File(libDirectory, name), archiveVersion)
        val runtime = MultiRTUtils.forceReread(name)
        check(runtime.javaVersion > 0) { "The downloaded archive is not a usable Java runtime" }
        Logging.i(LOG_TAG, "Installed Java ${runtime.javaVersion} (${runtime.arch}) as $name")
    }

    private fun unpackTarXz(archive: File, destination: File) {
        if (!destination.isDirectory && !destination.mkdirs()) throw IOException("Cannot create $destination")
        val canonical = destination.canonicalPath
        archive.inputStream().use { raw ->
            org.tukaani.xz.XZInputStream(raw, 8 * 1024 * 1024).use { xz ->
                org.apache.commons.compress.archivers.tar.TarArchiveInputStream(xz).use { tar ->
                    var entry = tar.nextTarEntry
                    while (entry != null) {
                        val target = File(destination, entry.name)
                        // Refuse paths that would escape the runtime directory.
                        check(target.canonicalPath == canonical ||
                                target.canonicalPath.startsWith(canonical + File.separator)) {
                            "Unsafe path in runtime archive: ${entry.name}"
                        }
                        if (entry.isDirectory) {
                            target.mkdirs()
                        } else {
                            target.parentFile?.mkdirs()
                            target.outputStream().use { out -> tar.copyTo(out) }
                        }
                        entry = tar.nextTarEntry
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // LWJGL 2
    // ---------------------------------------------------------------------------------------------

    /**
     * Reads the LWJGL 2 support libraries from this APK's assets. The {@code .sha256} files next to
     * them are written at build time, so a mismatched or trimmed APK is caught before the game runs.
     */
    private fun packagedNatives(): RuntimeInstaller.AssetVerifier = object : RuntimeInstaller.AssetVerifier {
        private val assets = ContextExecutor.getApplication().assets

        override fun digestOf(asset: String): String? = try {
            assets.open(asset).use { it.readBytes().decodeToString().trim() }
        } catch (e: IOException) {
            null
        }

        override fun copy(asset: String, target: File) {
            assets.open(asset).use { input -> target.outputStream().use { input.copyTo(it) } }
        }
    }

    fun isLwjgl2Installed(): Boolean = RuntimeInstaller.isLwjgl2Installed(File(PathManager.DIR_GAME_HOME), abiName())

    fun lwjgl2Layout(): RuntimeInstaller.Lwjgl2Layout? =
        RuntimeInstaller.layoutIfInstalled(File(PathManager.DIR_GAME_HOME), abiName())

    /**
     * The classpath of the LWJGL 2 build when a launch can actually use it, or null.
     *
     * <p>It delegates to {@code Tools.getLwjgl2ClassPath()}, which also requires the launcher-side GLFW
     * bridge the upstream natives talk to (see {@code LwjglSelection.LWJGL2_BRIDGE_JAR}); downloaded
     * jars without it would only crash inside LWJGL 2.
     */
    fun lwjgl2ClassPath(): String? = Tools.getLwjgl2ClassPath()

    /**
     * Downloads the LWJGL 2 build (jars + this ABI's natives) from the newest complete upstream
     * release and installs it. Must not run on the UI thread.
     */
    fun installLwjgl2(progress: Progress?): RuntimeInstaller.Lwjgl2Layout {
        val abi = abiName() ?: throw IOException("Unknown APK ABI")
        val manifest = try {
            val request = UrlManager.createRequestBuilder(LwjglSelection.LWJGL2_MANIFEST)
                .header("Accept", "application/vnd.github+json")
                .build()
            client.newCall(request).execute().use { if (it.isSuccessful) it.body?.string() else null }
        } catch (e: Exception) {
            null
        } ?: throw IOException("The LWJGL 2 build list cannot be downloaded")
        val assets = LwjglSelection.selectAssets(manifest, abi)
        if (assets.isEmpty()) throw IOException("No complete LWJGL 2 build is published for $abi")
        val directory = downloadDir()
        if (!RuntimeInstaller.hasFreeSpace(directory, 120L * 1024 * 1024)) {
            throw IOException("Not enough free storage for LWJGL")
        }
        val files = ArrayList<File>()
        var nativeArchive: File? = null
        for (asset in assets) {
            val target = File(directory, asset.name)
            progress?.onProgress(asset.name, 0, -1)
            VerifiedDownload.download(
                client, asset.url(), target, asset.sha256, asset.size, MAX_LWJGL_BYTES
            ) { downloaded, total -> progress?.onProgress(asset.name, downloaded, total) }
            files.add(target)
            if (asset.name == LwjglSelection.nativeAsset(abi)) nativeArchive = target
        }
        val layout = RuntimeInstaller.installLwjgl2(
            File(PathManager.DIR_GAME_HOME), abi, assets, files,
            nativeArchive ?: throw IOException("The LWJGL 2 native archive is missing"),
            // The APK's own copy of libglfw.so/libjawt.so: the upstream release does not publish them.
            packagedNatives()
        )
        files.forEach { it.delete() }
        Logging.i(LOG_TAG, "Installed LWJGL ${LwjglSelection.LWJGL2_VERSION} for $abi")
        return layout
    }

    /** Message for a launch that needs LWJGL 2 and cannot use it, or null when it can. */
    fun lwjgl2Blocker(): String? =
        LwjglSelection.lwjgl2UnavailableMessage(Tools.getLwjgl2ClassPath() != null, processArch())

    /** Human readable device line for the settings screen, e.g. "arm64-v8a (64-bit)". */
    fun deviceSummary(context: Context): String {
        val arch = processArch()
        val base = context.getString(
            R.string.runtime_detect_summary,
            abiName(arch) ?: "?",
            if (RuntimeAbi.is64Bit(arch)) 64 else 32
        )
        // A 64-bit phone running the 32-bit APK can only use 32-bit runtimes: say so.
        return if (!RuntimeAbi.is64Bit(arch) && Architecture.is64BitsDevice()) {
            context.getString(R.string.runtime_detect_32bit_apk_on_64bit_phone, base)
        } else base
    }
}

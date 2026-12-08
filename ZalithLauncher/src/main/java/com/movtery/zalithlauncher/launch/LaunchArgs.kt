package com.movtery.zalithlauncher.launch

import net.kdt.pojavlaunch.MinecraftGLSurface
import androidx.collection.ArrayMap
import com.movtery.zalithlauncher.InfoDistributor
import com.movtery.zalithlauncher.feature.accounts.AccountUtils
import com.movtery.zalithlauncher.feature.customprofilepath.ProfilePathHome
import com.movtery.zalithlauncher.feature.customprofilepath.ProfilePathHome.Companion.getLibrariesHome
import com.movtery.zalithlauncher.feature.download.RuntimeManager
import com.movtery.zalithlauncher.feature.version.Version
import com.movtery.zalithlauncher.utils.ZHTools
import com.movtery.zalithlauncher.setting.AllSettings
import com.movtery.zalithlauncher.utils.path.LibPath
import com.movtery.zalithlauncher.utils.path.PathManager
import net.kdt.pojavlaunch.AWTCanvasView
import net.kdt.pojavlaunch.JMinecraftVersionList
import net.kdt.pojavlaunch.Logger
import net.kdt.pojavlaunch.Tools
import net.kdt.pojavlaunch.multirt.Runtime
import net.kdt.pojavlaunch.utils.NativeLaunchPolicy
import net.kdt.pojavlaunch.utils.JSONUtils
import net.kdt.pojavlaunch.value.MinecraftAccount
import org.jackhuang.hmcl.util.versioning.VersionNumber
import java.io.File

class LaunchArgs(
    private val account: MinecraftAccount,
    private val gameDirPath: File,
    private val minecraftVersion: Version,
    private val versionInfo: JMinecraftVersionList.Version,
    private val versionFileName: String,
    private val runtime: Runtime,
    private val launchClassPath: String
) {
    /**
     * Whether this launch runs on the downloaded Android LWJGL 2 build: the version calls the
     * LWJGL 2 API (pre-1.13, see LwjglSelection.detectApi) *and* that build is installed. Without it
     * the launch keeps the old path (LWJGL 3 with lwjglx's compatibility layer), so a failed or
     * skipped download never blocks a game that used to start.
     */
    private val lwjgl2: Boolean = LwjglSelection.detectApi(
        versionInfo.libraries?.joinToString("\n") { it?.name ?: "" } ?: "",
        versionInfo.id ?: minecraftVersion.getVersionName()
    ) == LwjglSelection.Api.LWJGL2 && Tools.getLwjgl2ClassPath() != null

    fun getAllArgs(): List<String> = getVmArgs() + getMainArgs()

    fun getVmArgs(): List<String> {
        val argsList: MutableList<String> = ArrayList()

        argsList.addAll(getJavaArgs())
        // Package-style metadata pins diagnostic JVM flags ("+jvmArgs") for the Java 25 runtime
        // of Minecraft 26.x (e.g. -XX:-UseBASE64Intrinsics). Older JVMs may not know the flags,
        // so only pass them when the selected runtime is the one they were written for.
        if (runtime.javaVersion >= 25) {
            versionInfo.plusJvmArgs?.let { pinnedArgs -> argsList.addAll(pinnedArgs) }
        }
        argsList.addAll(getMinecraftJVMArgs())
        if (lwjgl2) {
            // Where the Android LWJGL 2 build keeps its natives (LWJGL 2 loads them from this path and
            // picks liblwjgl.so or liblwjgl64.so from os.arch), plus the ABI name its loader expects.
            // JREUtils puts the same directory on LD_LIBRARY_PATH: liblwjgl.so links against libglfw.so.
            argsList.add("-Dorg.lwjgl.librarypath=" +
                    File(PathManager.DIR_GAME_HOME, LwjglSelection.LWJGL2_DIRECTORY).absolutePath +
                    "/" + LwjglSelection.LWJGL2_NATIVES_DIRECTORY)
            RuntimeManager.lwjgl2ArchProperty()?.let { argsList.add(it) }
        }
        argsList.add("-cp")
        // Minecraft 26.3+ (SDL3) gets LWJGL 3.4.1 instead of the launcher's LWJGL 3.3.6 + GLFW stub, and so do the
        // GLFW versions that need LWJGL 3.4.1 (26.2, see SdlSupport.usesLwjgl341WithGlfw), with the GLFW stub
        val lwjglClassPath = when {
            // Pre-1.13 versions call the LWJGL 2 API: they run on the downloaded Android LWJGL 2 build
            // (see LwjglSelection), not on lwjglx's emulation of it on top of LWJGL 3.
            lwjgl2 -> Tools.getLwjgl2ClassPath() ?: ""
            MinecraftGLSurface.sdlVersion -> SdlSupport.getClassPath()
            // VulkanMod's own binding is LWJGL 3.3.3: running it on 3.3.6/3.4.1 is the NoSuchFieldError crash,
            // so those launches take the launcher's 3.3.3 component (see SdlSupport.prepareVulkanMod).
            SdlSupport.vulkanModLwjgl -> SdlSupport.getVulkanModClassPath()
            SdlSupport.lwjgl341Glfw -> SdlSupport.getGlfwClassPath()
            else -> Tools.getLWJGL3ClassPath()
        }
        argsList.add(if (lwjglClassPath.isEmpty()) launchClassPath else "$lwjglClassPath:$launchClassPath")

        if (runtime.javaVersion > 8) {
            argsList.add("--add-exports")
            val pkg: String = versionInfo.mainClass.substring(0, versionInfo.mainClass.lastIndexOf("."))
            argsList.add("$pkg/$pkg=ALL-UNNAMED")
        }

        return argsList
    }

    fun getMainArgs(): List<String> = listOf(versionInfo.mainClass) + getMinecraftClientArgs()

    private fun getJavaArgs(): List<String> {
        val argsList: MutableList<String> = ArrayList()

        if (AccountUtils.isOtherLoginAccount(account)) {
            if (account.otherBaseUrl.contains("auth.mc-user.com")) {
                argsList.add("-javaagent:${LibPath.NIDE_8_AUTH.absolutePath}=${account.otherBaseUrl.replace("https://auth.mc-user.com:233/", "")}")
                argsList.add("-Dnide8auth.client=true")
            } else {
                argsList.add("-javaagent:${LibPath.AUTHLIB_INJECTOR.absolutePath}=${account.otherBaseUrl}")
            }
        }

        if (runtime.javaVersion <= 17) {
            argsList.addAll(getCacioJavaArgs(runtime.javaVersion == 8))
        }

        // Minecraft 1.14 - 1.20.4: smaller spawn area with small allocations, see LowMemoryProfile
        val allocation = AllSettings.ramAllocation.value.getValue()
        LowMemoryProfile.getSpawnAreaAgentArg(minecraftVersion, allocation)?.let { agent ->
            argsList.add(agent)
            Logger.appendToLog("Info: $allocation MB allocation, Minecraft ${minecraftVersion.getVersionName()} gets the smaller spawn area of Minecraft 1.20.5 (5 x 5 chunks instead of 21 x 21) so that worlds fit into memory")
        }

        val is7 = VersionNumber.compare(VersionNumber.asVersion(versionInfo.id ?: "0.0").canonical, "1.12") < 0
        val configFilePath = if (is7) LibPath.LOG4J_XML_1_7 else LibPath.LOG4J_XML_1_12
        argsList.add("-Dlog4j.configurationFile=${configFilePath.absolutePath}")

        val versionSpecificNativesDir = File(PathManager.DIR_CACHE, "natives/${minecraftVersion.getVersionName()}")
        if (versionSpecificNativesDir.exists()) {
            val dirPath = versionSpecificNativesDir.absolutePath
            argsList.add("-Djava.library.path=$dirPath:${PathManager.DIR_NATIVE_LIB}")
            argsList.add("-Djna.boot.library.path=$dirPath")
        }

        return argsList
    }

    private fun getMinecraftJVMArgs(): Array<String> {
        val versionInfo = Tools.getVersionInfo(minecraftVersion, true)

//        // Parse Forge 1.17+ additional JVM Arguments
//        if (versionInfo.inheritsFrom == null || versionInfo.arguments == null || versionInfo.arguments.jvm == null) {
//            return emptyArray()
//        }

        val varArgMap: MutableMap<String, String?> = android.util.ArrayMap()
        varArgMap["classpath_separator"] = ":"
        varArgMap["library_directory"] = getLibrariesHome()
        varArgMap["version_name"] = versionInfo.id
        varArgMap["natives_directory"] = PathManager.DIR_NATIVE_LIB
        varArgMap["launcher_name"] = InfoDistributor.LAUNCHER_NAME
        varArgMap["launcher_version"] = ZHTools.getVersionName()

        val minecraftArgs: MutableList<String> = java.util.ArrayList()
        versionInfo.arguments?.let {
            fun String.addIgnoreListIfHas(): String {
                if (startsWith("-DignoreList=")) return "$this,$versionFileName.jar"
                return this
            }
            it.jvm?.forEach { arg ->
                if (arg is String) {
                    minecraftArgs.add(arg.addIgnoreListIfHas())
                }
            }
        }
        return NativeLaunchPolicy.manifestVmArgs(minecraftArgs, varArgMap)
    }

    private fun getMinecraftClientArgs(): Array<String> {
        val verArgMap: MutableMap<String, String> = ArrayMap()
        verArgMap["auth_session"] = account.accessToken
        verArgMap["auth_access_token"] = account.accessToken
        verArgMap["auth_player_name"] = account.username
        verArgMap["auth_uuid"] = account.profileId.replace("-", "")
        verArgMap["auth_xuid"] = account.xuid
        verArgMap["assets_root"] = ProfilePathHome.getAssetsHome()
        verArgMap["assets_index_name"] = versionInfo.assets
        verArgMap["game_assets"] = ProfilePathHome.getAssetsHome()
        verArgMap["game_directory"] = gameDirPath.absolutePath
        verArgMap["user_properties"] = "{}"
        verArgMap["user_type"] = "msa"
        verArgMap["version_name"] = versionInfo.inheritsFrom ?: versionInfo.id

        setLauncherInfo(verArgMap)

        val minecraftArgs: MutableList<String> = ArrayList()
        versionInfo.arguments?.apply {
            // Support Minecraft 1.13+
            game.forEach { if (it is String) minecraftArgs.add(it) }
        }

        return JSONUtils.insertJSONValueList(
            splitAndFilterEmpty(
                versionInfo.minecraftArguments ?:
                Tools.fromStringArray(minecraftArgs.toTypedArray())
            ), verArgMap
        ) + GraphicsBackend.getGameArgs(versionInfo, gameDirPath).toTypedArray()
    }

    private fun setLauncherInfo(verArgMap: MutableMap<String, String>) {
        verArgMap["launcher_name"] = InfoDistributor.LAUNCHER_NAME
        verArgMap["launcher_version"] = ZHTools.getVersionName()
        verArgMap["version_type"] = minecraftVersion.getCustomInfo()
            .takeIf { it.isNotEmpty() && it.isNotBlank() }
            ?: versionInfo.type
    }

    private fun splitAndFilterEmpty(arg: String): Array<String> {
        val list: MutableList<String> = ArrayList()
        arg.split(" ").forEach {
            if (it.isNotEmpty()) list.add(it)
        }
        return list.toTypedArray()
    }

    companion object {
        @JvmStatic
        fun getCacioJavaArgs(isJava8: Boolean): List<String> {
            val argsList: MutableList<String> = ArrayList()

            // Caciocavallo config AWT-enabled version
            argsList.add("-Djava.awt.headless=false")
            argsList.add("-Dcacio.managed.screensize=" + AWTCanvasView.AWT_CANVAS_WIDTH + "x" + AWTCanvasView.AWT_CANVAS_HEIGHT)
            argsList.add("-Dcacio.font.fontmanager=sun.awt.X11FontManager")
            argsList.add("-Dcacio.font.fontscaler=sun.font.FreetypeFontScaler")
            argsList.add("-Dswing.defaultlaf=javax.swing.plaf.nimbus.NimbusLookAndFeel")
            if (isJava8) {
                argsList.add("-Dawt.toolkit=net.java.openjdk.cacio.ctc.CTCToolkit")
                argsList.add("-Djava.awt.graphicsenv=net.java.openjdk.cacio.ctc.CTCGraphicsEnvironment")
            } else {
                argsList.add("-Dawt.toolkit=com.github.caciocavallosilano.cacio.ctc.CTCToolkit")
                argsList.add("-Djava.awt.graphicsenv=com.github.caciocavallosilano.cacio.ctc.CTCGraphicsEnvironment")
                argsList.add("-javaagent:" + LibPath.CACIO_17_AGENT.getAbsolutePath())
                argsList.add("--add-exports=java.desktop/java.awt=ALL-UNNAMED")
                argsList.add("--add-exports=java.desktop/java.awt.peer=ALL-UNNAMED")
                argsList.add("--add-exports=java.desktop/sun.awt.image=ALL-UNNAMED")
                argsList.add("--add-exports=java.desktop/sun.java2d=ALL-UNNAMED")
                argsList.add("--add-exports=java.desktop/java.awt.dnd.peer=ALL-UNNAMED")
                argsList.add("--add-exports=java.desktop/sun.awt=ALL-UNNAMED")
                argsList.add("--add-exports=java.desktop/sun.awt.event=ALL-UNNAMED")
                argsList.add("--add-exports=java.desktop/sun.awt.datatransfer=ALL-UNNAMED")
                argsList.add("--add-exports=java.desktop/sun.font=ALL-UNNAMED")
                argsList.add("--add-exports=java.base/sun.security.action=ALL-UNNAMED")
                argsList.add("--add-opens=java.base/java.util=ALL-UNNAMED")
                argsList.add("--add-opens=java.desktop/java.awt=ALL-UNNAMED")
                argsList.add("--add-opens=java.desktop/sun.font=ALL-UNNAMED")
                argsList.add("--add-opens=java.desktop/sun.java2d=ALL-UNNAMED")
                argsList.add("--add-opens=java.base/java.lang.reflect=ALL-UNNAMED")

                // Opens the java.net package to Arc DNS injector on Java 9+
                argsList.add("--add-opens=java.base/java.net=ALL-UNNAMED")
            }

            val cacioClassPath = StringBuilder()
            cacioClassPath.append("-Xbootclasspath/").append(if (isJava8) "p" else "a")
            val cacioFiles = if (isJava8) LibPath.CACIO_8 else LibPath.CACIO_17
            cacioFiles.listFiles()?.onEach {
                if (it.name.endsWith(".jar")) cacioClassPath.append(":").append(it.absolutePath)
            }

            argsList.add(cacioClassPath.toString())

            return argsList
        }
    }
}

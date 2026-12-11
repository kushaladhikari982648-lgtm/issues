package com.movtery.zalithlauncher.launch

import android.app.Activity
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.kdt.mcgui.ProgressLayout
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.event.single.AccountUpdateEvent
import com.movtery.zalithlauncher.feature.accounts.AccountType
import com.movtery.zalithlauncher.feature.accounts.AccountUtils
import com.movtery.zalithlauncher.feature.accounts.AccountsManager
import com.movtery.zalithlauncher.feature.download.RuntimeInstallPrompt
import com.movtery.zalithlauncher.feature.download.RuntimeManager
import com.movtery.zalithlauncher.feature.log.Logging
import com.movtery.zalithlauncher.feature.version.Version
import com.movtery.zalithlauncher.renderer.Renderers
import com.movtery.zalithlauncher.setting.AllSettings
import com.movtery.zalithlauncher.setting.AllStaticSettings
import com.movtery.zalithlauncher.support.touch_controller.ControllerProxy
import com.movtery.zalithlauncher.task.TaskExecutors
import com.movtery.zalithlauncher.ui.dialog.LifecycleAwareTipDialog
import com.movtery.zalithlauncher.ui.dialog.TipDialog
import com.movtery.zalithlauncher.utils.ZHTools
import com.movtery.zalithlauncher.utils.http.NetworkUtils
import com.movtery.zalithlauncher.utils.runtime.RuntimeDownloadPlan
import com.movtery.zalithlauncher.utils.stringutils.StringUtils
import net.kdt.pojavlaunch.Architecture
import net.kdt.pojavlaunch.MinecraftGLSurface
import com.movtery.zalithlauncher.utils.path.PathManager
import net.kdt.pojavlaunch.JMinecraftVersionList
import net.kdt.pojavlaunch.Logger
import net.kdt.pojavlaunch.Tools
import net.kdt.pojavlaunch.authenticator.microsoft.PresentedException
import net.kdt.pojavlaunch.lifecycle.ContextAwareDoneListener
import net.kdt.pojavlaunch.prefs.HeapAllocationPolicy
import net.kdt.pojavlaunch.multirt.RuntimeSelection
import net.kdt.pojavlaunch.multirt.MultiRTUtils
import net.kdt.pojavlaunch.plugins.FFmpegPlugin
import net.kdt.pojavlaunch.progresskeeper.ProgressKeeper
import net.kdt.pojavlaunch.services.GameService
import net.kdt.pojavlaunch.tasks.AsyncMinecraftDownloader
import net.kdt.pojavlaunch.tasks.MinecraftDownloader
import net.kdt.pojavlaunch.utils.JREUtils
import net.kdt.pojavlaunch.value.MinecraftAccount
import org.greenrobot.eventbus.EventBus

class LaunchGame {
    companion object {
        /**
         * 改为启动游戏前进行的操作
         * - 进行登录，同时也能及时的刷新账号的信息（这明显更合理不是吗，PojavLauncher？）
         * - 复制 options.txt 文件到游戏目录
         * @param version 选择的版本
         */
        @JvmStatic
        fun preLaunch(context: Context, version: Version) {
            val networkAvailable = NetworkUtils.isNetworkAvailable(context)

            fun launch(setOfflineAccount: Boolean = false) {
                version.offlineAccountLogin = setOfflineAccount

                val versionName = version.getVersionName()
                val mcVersion = AsyncMinecraftDownloader.getListedVersion(versionName)
                val listener = ContextAwareDoneListener(context, version)
                //若网络未连接，跳过下载任务直接启动
                if (!networkAvailable) {
                    listener.onDownloadDone()
                } else {
                    MinecraftDownloader().start(mcVersion, versionName, listener)
                }
            }

            fun setGameProgress(pull: Boolean) {
                if (pull) {
                    ProgressKeeper.submitProgress(ProgressLayout.CHECKING_MODS, 0, R.string.mod_check_progress_message, 0, 0, 0)
                    ProgressKeeper.submitProgress(ProgressLayout.DOWNLOAD_MINECRAFT, 0, R.string.newdl_downloading_game_files, 0, 0, 0)
                } else {
                    ProgressLayout.clearProgress(ProgressLayout.DOWNLOAD_MINECRAFT)
                    ProgressLayout.clearProgress(ProgressLayout.CHECKING_MODS)
                }
            }

            if (!networkAvailable) {
                // 网络未链接，无法登录，但是依旧允许玩家启动游戏 (临时创建一个同名的离线账号启动游戏)
                Toast.makeText(context, context.getString(R.string.account_login_no_network), Toast.LENGTH_SHORT).show()
                launch(true)
                return
            }

            if (AccountUtils.isNoLoginRequired(AccountsManager.currentAccount)) {
                launch()
                return
            }

            AccountsManager.performLogin(
                context, AccountsManager.currentAccount!!,
                { _ ->
                    EventBus.getDefault().post(AccountUpdateEvent())
                    TaskExecutors.runInUIThread {
                        Toast.makeText(context, context.getString(R.string.account_login_done), Toast.LENGTH_SHORT).show()
                    }
                    //登录完成，正式启动游戏！
                    launch()
                },
                { exception ->
                    val errorMessage = if (exception is PresentedException) exception.toString(context)
                    else exception.message

                    TaskExecutors.runInUIThread {
                        TipDialog.Builder(context)
                            .setTitle(R.string.generic_error)
                            .setMessage("${context.getString(R.string.account_login_skip)}\r\n$errorMessage")
                            .setWarning()
                            .setConfirmClickListener { launch(true) }
                            .setCenterMessage(false)
                            .showDialog()
                    }

                    setGameProgress(false)
                }
            )
            setGameProgress(true)
        }

        /**
         * Selects the LWJGL generation the VulkanMod launch needs, or explains why it cannot run.
         * @return false when the launch must stop (the activity was destroyed while the dialog was shown)
         */
        private fun prepareVulkanMod(
            activity: AppCompatActivity,
            version: JMinecraftVersionList.Version,
            minecraftVersion: Version
        ): Boolean {
            val plan = try {
                SdlSupport.prepareVulkanMod(version, minecraftVersion.getGameDir())
            } catch (e: IllegalStateException) {
                Logger.appendToLog("Warning: ${e.message}")
                val builder = TipDialog.Builder(activity)
                    .setTitle(R.string.generic_error)
                    .setMessage(e.message)
                    .setWarning()
                    .setCenterMessage(false)
                    .setShowCancel(false)
                return !LifecycleAwareTipDialog.haltOnDialog(activity.lifecycle, builder)
            }
            Logger.appendToLog("Info: ${VulkanModSupport.describe(plan)}")
            return true
        }

        /**
         * Makes sure a Java runtime built for this APK's process ABI is installed. Nothing is
         * downloaded when the bundled (or an imported) runtime already fits; when nothing fits, the
         * matching upstream runtime is downloaded with a progress dialog, and the launch stops with an
         * explanation if that is not possible.
         *
         * @return false when the launch must stop
         */
        private fun ensureJavaRuntime(activity: AppCompatActivity, version: JMinecraftVersionList.Version): Boolean {
            val requiredJava = version.javaVersion?.majorVersion ?: 8
            val plan = RuntimeManager.checkJavaRuntime(requiredJava)
            Logger.appendToLog("Info: " + RuntimeDownloadPlan.describe(requiredJava, RuntimeManager.processArch(), plan))
            if (!plan.needsDownload()) {
                if (plan.reason == RuntimeDownloadPlan.Reason.UNSUPPORTED) {
                    return showLaunchError(activity, activity.getString(
                        R.string.game_runtime_unavailable, plan.javaVersion,
                        Architecture.archAsString(Tools.DEVICE_ARCHITECTURE)
                    ))
                }
                return true
            }
            if (!NetworkUtils.isNetworkAvailable(activity)) {
                return showLaunchError(activity, activity.getString(
                    R.string.runtime_download_no_network, plan.javaVersion,
                    Architecture.archAsString(Tools.DEVICE_ARCHITECTURE)
                ))
            }
            val install = RuntimeInstallPrompt(activity, plan.javaVersion, false)
            if (!install.confirm()) return false
            return try {
                val runtimeName = RuntimeManager.installPlannedRuntime(plan) { text, downloaded, total ->
                    install.update(text, downloaded, total)
                }
                install.done()
                Logger.appendToLog("Info: Installed the ${Architecture.archAsString(Tools.DEVICE_ARCHITECTURE)} " +
                    "runtime as $runtimeName")
                true
            } catch (e: Throwable) {
                Logging.e("LaunchGame", Tools.printToString(e))
                install.done()
                showLaunchError(activity, activity.getString(R.string.runtime_download_failed, e.message ?: ""))
            }
        }

        /**
         * Offers the Android LWJGL 2 build when the version uses the LWJGL 2 API and it is not
         * installed yet. This never blocks the launch: without it the game keeps the old path
         * (LWJGL 3 + lwjglx's compatibility layer), with it, the old mod loaders get a real LWJGL 2.
         */
        private fun ensureLwjgl2(
            activity: AppCompatActivity,
            version: JMinecraftVersionList.Version,
            minecraftVersion: Version
        ): Boolean {
            val api = LwjglSelection.detectApi(
                version.libraries?.joinToString("\n") { it?.name ?: "" } ?: "",
                version.id ?: minecraftVersion.getVersionName()
            )
            if (api != LwjglSelection.Api.LWJGL2 || RuntimeManager.isLwjgl2Installed()) return true
            if (!NetworkUtils.isNetworkAvailable(activity)) {
                Logger.appendToLog("Warning: LWJGL 2 is not installed and cannot be downloaded now; " +
                        "this launch keeps the LWJGL 3 compatibility layer")
                return true
            }
            val install = RuntimeInstallPrompt(activity, -1, true)
            if (!install.confirm()) {
                Logger.appendToLog("Info: LWJGL 2 download skipped; keeping the LWJGL 3 compatibility layer")
                return true
            }
            return try {
                RuntimeManager.installLwjgl2 { text, downloaded, total -> install.update(text, downloaded, total) }
                install.done()
                // The download is kept for the launch path that can use it; until the launcher-side
                // GLFW bridge ships, Tools.getLwjgl2ClassPath() still reports "not usable" and this
                // launch runs on LWJGL 3 + lwjglx (see LwjglSelection.LWJGL2_BRIDGE_JAR).
                Logger.appendToLog(if (Tools.getLwjgl2ClassPath() != null) {
                    LwjglSelection.describe(LwjglSelection.Generation.LWJGL_2, api)
                } else {
                    "Info: LWJGL 2 files are ready; this build has no launcher-side GLFW bridge yet, " +
                            "so the launch keeps LWJGL 3 + lwjglx"
                })
                true
            } catch (e: Throwable) {
                // A failed download must not stop a game that can still run on LWJGL 3.
                Logging.e("LaunchGame", Tools.printToString(e))
                install.done()
                Logger.appendToLog("Warning: LWJGL 2 install failed (${e.message}); " +
                        "this launch keeps the LWJGL 3 compatibility layer")
                true
            }
        }

        /** Shows an error and reports whether the launch may continue (never) or must stop. */
        private fun showLaunchError(activity: AppCompatActivity, message: String?): Boolean {
            val builder = TipDialog.Builder(activity)
                .setTitle(R.string.generic_error)
                .setMessage(message)
                .setWarning()
                .setCenterMessage(false)
                .setShowCancel(false)
            LifecycleAwareTipDialog.haltOnDialog(activity.lifecycle, builder)
            return false
        }

        @Throws(Throwable::class)
        @JvmStatic
        fun runGame(activity: AppCompatActivity, minecraftVersion: Version, version: JMinecraftVersionList.Version) {
            if (!Renderers.isCurrentRendererValid()) {
                Renderers.setCurrentRenderer(activity, AllSettings.renderer.getValue())
            }
            // Switch to a renderer that can run this version (LTW for 1.21.5+, GL4ES before 1.17, ...)
            if (!RendererPolicy.apply(activity, minecraftVersion)) return

            // VulkanMod brings its own LWJGL 3.3.x binding: pick the matching launcher component now, so a
            // mismatch stops here with an explanation instead of crashing inside Minecraft with
            // "NoSuchFieldError: sun.misc.Unsafe UNSAFE" (see VulkanModSupport).
            if (!prepareVulkanMod(activity, version, minecraftVersion)) return

            // 26.3+ (SDL3) and the Vulkan backend never go through MinecraftGLSurface's GLFW option pass, so a
            // frame limit the game saved itself (60 FPS with V-Sync, or a panel rate) is repaired here.
            if (MinecraftGLSurface.sdlVersion) {
                ModernOptionsFiles.repairGameDir(
                    minecraftVersion.getGameDir(), AllSettings.forceVsync.getValue())
            }

            // A device only runs a JVM whose bitness matches the APK process, so make sure there is a
            // runtime built for this ABI before anything is started (a game needing Java 11, or a
            // runtime left over from the other APK ABI, has none).
            if (!ensureJavaRuntime(activity, version)) return
            // Pre-1.13 versions use the LWJGL 2 API: download the Android LWJGL 2 build on first use
            // instead of falling back to the lwjglx compatibility layer (see LwjglSelection).
            if (!ensureLwjgl2(activity, version, minecraftVersion)) return

            var account = AccountsManager.currentAccount!!
            if (minecraftVersion.offlineAccountLogin) {
                account = MinecraftAccount().apply {
                    this.username = account.username
                    this.accountType = AccountType.LOCAL.type
                }
            }

            val customArgs = minecraftVersion.getJavaArgs().takeIf { it.isNotBlank() } ?: ""

            val javaRuntime = getRuntime(activity, minecraftVersion, version.javaVersion?.majorVersion ?: 8)

            printLauncherInfo(
                minecraftVersion,
                customArgs.takeIf { it.isNotBlank() } ?: "NONE",
                javaRuntime,
                account
            )

            minecraftVersion.modCheckResult?.let { modCheckResult ->
                if (modCheckResult.hasTouchController) {
                    Logger.appendToLog("Mod Perception: TouchController Mod found, attempting to automatically enable control proxy!")
                    ControllerProxy.startProxy(activity)
                    AllStaticSettings.useControllerProxy = true
                }

                if (modCheckResult.hasSodiumOrEmbeddium) {
                    Logger.appendToLog("Mod Perception: Sodium or Embeddium Mod found, attempting to load the disable warning tool later!")
                }
            }

            if (AllSettings.enableLogOutput.getValue()) {
                JREUtils.redirectAndPrintJRELog()
            }

            launch(activity, account, minecraftVersion, javaRuntime, customArgs)

            //Note that we actually stall in the above function, even if the game crashes. But let's be safe.
            GameService.setActive(false)
        }

        private fun getRuntime(activity: Activity, version: Version, targetJavaVersion: Int): String {
            val versionRuntime = version.getJavaDir()
                .takeIf { it.isNotEmpty() && it.startsWith(Tools.LAUNCHERPROFILES_RTPREFIX) }
                ?.removePrefix(Tools.LAUNCHERPROFILES_RTPREFIX)
                ?: ""

            val preferred = versionRuntime.ifEmpty { AllSettings.defaultRuntime.getValue() }
            val selected = RuntimeSelection.select(
                MultiRTUtils.getRuntimes(), targetJavaVersion.coerceAtLeast(8),
                Tools.DEVICE_ARCHITECTURE, preferred
            ) ?: throw IllegalStateException(activity.getString(
                R.string.game_runtime_unavailable, targetJavaVersion,
                Architecture.archAsString(Tools.DEVICE_ARCHITECTURE)
            ))
            if (selected.name != preferred) {
                Logger.appendToLog("Info: Runtime '$preferred' is absent, too old or the wrong ABI; using ${selected.name} for this launch")
            }
            // Never rewrite a user's runtime/profile setting just to start a different version.
            return selected.name
        }

        private fun printLauncherInfo(
            minecraftVersion: Version,
            javaArguments: String,
            javaRuntime: String,
            account: MinecraftAccount
        ) {
            var mcInfo = minecraftVersion.getVersionName()
            minecraftVersion.getVersionInfo()?.let { info ->
                mcInfo = info.getInfoString()
            }

            Logger.appendToLog("--------- Start launching the game")
            Logger.appendToLog("Info: Launcher version: ${ZHTools.getVersionName()} (${ZHTools.getVersionCode()})")
            Logger.appendToLog("Info: Architecture: ${Architecture.archAsString(Tools.DEVICE_ARCHITECTURE)}")
            Logger.appendToLog("Info: Device model: ${StringUtils.insertSpace(Build.MANUFACTURER, Build.MODEL)}")
            Logger.appendToLog("Info: API version: ${Build.VERSION.SDK_INT}")
            Logger.appendToLog("Info: Renderer: ${Renderers.getCurrentRenderer().getRendererName()}")
            Logger.appendToLog("Info: Selected Minecraft version: ${minecraftVersion.getVersionName()}")
            Logger.appendToLog("Info: Minecraft Info: $mcInfo")
            Logger.appendToLog("Info: Game Path: ${minecraftVersion.getGameDir().absolutePath} (Isolation: ${minecraftVersion.isIsolation()})")
            Logger.appendToLog("Info: Custom Java arguments: $javaArguments")
            Logger.appendToLog("Info: Java Runtime: $javaRuntime")
            Logger.appendToLog("Info: Account: ${account.username} (${account.accountType})")
            Logger.appendToLog("---------\r\n")
        }

        @Throws(Throwable::class)
        @JvmStatic
        private fun launch(
            activity: AppCompatActivity,
            account: MinecraftAccount,
            minecraftVersion: Version,
            javaRuntime: String,
            customArgs: String
        ) {
            if (!checkMemory(activity)) return

            val runtime = MultiRTUtils.forceReread(javaRuntime)

            val versionInfo = Tools.getVersionInfo(minecraftVersion)
            check(RuntimeSelection.compatible(runtime, versionInfo.javaVersion?.majorVersion ?: 8, Tools.DEVICE_ARCHITECTURE)) {
                "The selected runtime changed or is incompatible with this Minecraft version and APK architecture"
            }
            SdlSupport.validateRequestedVersion(versionInfo)
            if (MinecraftGLSurface.sdlVersion || SdlSupport.lwjgl341Glfw) {
                SdlSupport.validateInstallation(PathManager.DIR_NATIVE_LIB,
                    MinecraftGLSurface.sdlVersion)
            }
            val gameDirPath = minecraftVersion.getGameDir()

            //预处理
            Tools.disableSplash(gameDirPath)
            // A stale Fabric cache (loader or version changed since it was prepared) is what leaves the client
            // stuck after the loader's first lines on Fabric profiles, 1.21.11 included.
            FabricBootstrap.repairFabricCache(gameDirPath, versionInfo, minecraftVersion.getVersionName())
            val launchClassPath = Tools.generateLaunchClassPath(versionInfo, minecraftVersion)

            val launchArgs = LaunchArgs(
                account,
                gameDirPath,
                minecraftVersion,
                versionInfo,
                minecraftVersion.getVersionName(),
                runtime,
                launchClassPath
            )

            FFmpegPlugin.discover(activity)

            JREUtils.launchWithUtils(activity, runtime, minecraftVersion, launchArgs.getVmArgs(), launchArgs.getMainArgs(), customArgs)
        }

        /**
         * Warns when the RAM allocation is higher than the free RAM.
         * @return false if the game must not be launched (the activity was destroyed while the warning
         * was shown), so that it can be started again once the activity is shown again
         */
        private fun checkMemory(activity: AppCompatActivity): Boolean {
            val freeDeviceMemory = Tools.getFreeDeviceMemory(activity)
            val allocation = AllSettings.ramAllocation.value.getValue()
            Logging.i("MemStat", "Free RAM: $freeDeviceMemory")

            if (!Architecture.is64BitProcess()) {
                // A 32-bit process has 4 GB of address space and the heap is only one user of it. The largest
                // free block is what a heap this size actually has to fit in, so it bounds the allocation
                // instead of only being reported: a heap that fills the block leaves nothing for metaspace,
                // the code cache, thread stacks and native buffers, and the JVM dies while the game initialises.
                val largestBlock = Tools.getMaxContinuousAddressSpaceSize()
                val safeAllocation = HeapAllocationPolicy.addressSpaceFitMb(
                        allocation, largestBlock, false)
                Logger.appendToLog("Info: 32-bit device, largest free address space block: " +
                        "$largestBlock MB, RAM allocation: $allocation MB" +
                        (if (safeAllocation != allocation)
                            "; using $safeAllocation MB so the heap fits the block" else ""))
                if (safeAllocation < allocation) {
                    AllSettings.ramAllocation.value.put(safeAllocation).save()
                }
            }

            if (allocation > freeDeviceMemory) {
                val builder = TipDialog.Builder(activity)
                    .setTitle(R.string.generic_warning)
                    .setMessage(activity.getString(R.string.memory_warning_msg, freeDeviceMemory, allocation))
                    .setWarning()
                    .setCenterMessage(false)
                    .setShowCancel(false)
                // If the dialog's lifecycle has ended, don't launch the game, thus giving us the
                // opportunity to start after the activity is shown again
                if (LifecycleAwareTipDialog.haltOnDialog(activity.lifecycle, builder)) return false
            }
            return true
        }
    }
}
package com.movtery.zalithlauncher.ui.fragment.settings

import android.content.res.Configuration
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.ActivityResultLauncher
import com.movtery.anim.AnimPlayer
import com.movtery.anim.animations.Animations
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.databinding.SettingsFragmentVideoBinding
import com.movtery.zalithlauncher.event.single.LauncherIgnoreNotchEvent
import androidx.appcompat.app.AlertDialog
import com.movtery.zalithlauncher.feature.log.Logging
import com.movtery.zalithlauncher.feature.version.VersionsManager
import com.movtery.zalithlauncher.launch.GraphicsBackend
import com.movtery.zalithlauncher.plugins.driver.DriverPluginManager
import com.movtery.zalithlauncher.plugins.renderer.RendererPluginManager
import com.movtery.zalithlauncher.renderer.Renderers
import com.movtery.zalithlauncher.setting.AllSettings
import com.movtery.zalithlauncher.setting.AllStaticSettings
import com.movtery.zalithlauncher.task.Task
import com.movtery.zalithlauncher.task.TaskExecutors
import com.movtery.zalithlauncher.ui.dialog.LocalRendererPluginDialog
import com.movtery.zalithlauncher.ui.dialog.TipDialog
import com.movtery.zalithlauncher.ui.fragment.settings.wrapper.BaseSettingsWrapper
import com.movtery.zalithlauncher.ui.fragment.settings.wrapper.ListSettingsWrapper
import com.movtery.zalithlauncher.ui.fragment.settings.wrapper.SeekBarSettingsWrapper
import com.movtery.zalithlauncher.ui.fragment.settings.wrapper.SwitchSettingsWrapper
import com.movtery.zalithlauncher.utils.ZHTools
import com.movtery.zalithlauncher.utils.platform.DisplayRefreshController
import com.movtery.zalithlauncher.utils.platform.DisplayRefreshPolicy
import com.movtery.zalithlauncher.utils.file.FileTools
import com.movtery.zalithlauncher.utils.path.PathManager
import com.movtery.zalithlauncher.utils.path.UrlManager
import net.kdt.pojavlaunch.Tools
import net.kdt.pojavlaunch.contracts.OpenDocumentWithExtension
import org.apache.commons.io.FileUtils
import org.greenrobot.eventbus.EventBus
import java.io.File
import java.util.Locale

class VideoSettingsFragment : AbstractSettingsFragment(R.layout.settings_fragment_video, SettingCategory.VIDEO) {
    private lateinit var binding: SettingsFragmentVideoBinding
    private lateinit var openDocumentLauncher: ActivityResultLauncher<Any>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openDocumentLauncher = registerForActivityResult(OpenDocumentWithExtension("zip", true)) { uris: List<Uri>? ->
            uris?.let { uriList ->
                val dialog = ZHTools.showTaskRunningDialog(requireActivity())
                Task.runTask {
                    val pluginFiles = mutableListOf<File>()
                    uriList.forEach { uri ->
                        val file = FileTools.copyFileInBackground(requireActivity(), uri, PathManager.DIR_CACHE.absolutePath)
                        pluginFiles.add(file)
                    }
                    pluginFiles.takeIf { it.isNotEmpty() }
                }.beforeStart(TaskExecutors.getAndroidUI()) {
                    dialog.show()
                }.ended { pluginFiles ->
                    pluginFiles?.let { files ->
                        var requiresRestart = false
                        files.forEach { pluginFile ->
                            val info = if (RendererPluginManager.importLocalRendererPlugin(pluginFile)) {
                                requiresRestart = true
                                "The renderer plugin has been successfully imported!"
                            } else {
                                "The renderer plugin import failed!"
                            }
                            Logging.i("VideoSettings", info)
                            FileUtils.deleteQuietly(pluginFile)
                        }
                        TaskExecutors.runInUIThread {
                            if (requiresRestart) {
                                TipDialog.Builder(requireActivity())
                                    .setTitle(R.string.generic_warning)
                                    .setMessage(R.string.setting_renderer_local_import_restart)
                                    .setWarning()
                                    .setConfirmClickListener { ZHTools.killProcess() }
                                    .showDialog()
                            } else {
                                TipDialog.Builder(requireActivity())
                                    .setTitle(R.string.generic_tip)
                                    .setMessage(R.string.setting_renderer_local_import_failed)
                                    .showDialog()
                            }
                        }
                    }
                }.onThrowable { e ->
                    Tools.showErrorRemote(e)
                }.finallyTask(TaskExecutors.getAndroidUI()) {
                    dialog.dismiss()
                }.execute()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = SettingsFragmentVideoBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val context = requireActivity()

        val renderers = Renderers.getCompatibleRenderers(context).first
        ListSettingsWrapper(
            context,
            AllSettings.renderer,
            binding.rendererLayout,
            binding.rendererTitle,
            binding.rendererValue,
            renderers.rendererNames.toTypedArray(),
            renderers.rendererIdentifier.toTypedArray()
        )

        binding.rendererDownload.setOnClickListener { ZHTools.openLink(context, UrlManager.URL_FCL_RENDERER_PLUGIN) }

        val graphicsApiEntries = arrayOf(
            getString(R.string.setting_graphics_api_opengl),
            getString(R.string.setting_graphics_api_vulkan)
        )
        val graphicsApiValues = arrayOf(GraphicsBackend.OPENGL, GraphicsBackend.VULKAN)

        fun applyGraphicsApi(selected: String) {
            val normalized = GraphicsBackend.normalize(selected)
            AllSettings.graphicsApi.put(normalized).save()
            VersionsManager.getCurrentVersion()?.getGameDir()?.let { gameDir ->
                GraphicsBackend.writeOption(File(gameDir, "options.txt"), normalized)
            }
            val isVulkan = normalized == GraphicsBackend.VULKAN
            binding.graphicsApiValue.text = if (isVulkan) {
                getString(R.string.setting_graphics_api_vulkan)
            } else {
                getString(R.string.setting_graphics_api_opengl)
            }
            binding.graphicsApiSwitchButton.text = getString(
                if (isVulkan) R.string.setting_graphics_api_switch_to_opengl
                else R.string.setting_graphics_api_switch_to_vulkan
            )
        }

        applyGraphicsApi(AllSettings.graphicsApi.getValue())
        binding.graphicsApiSwitchButton.setOnClickListener {
            applyGraphicsApi(GraphicsBackend.toggle(AllSettings.graphicsApi.getValue()))
        }
        binding.graphicsApiLayout.setOnClickListener {
            val currentIndex = graphicsApiValues.indexOf(GraphicsBackend.normalize(AllSettings.graphicsApi.getValue())).coerceAtLeast(0)
            AlertDialog.Builder(context, R.style.CustomAlertDialogTheme)
                .setTitle(binding.graphicsApiTitle.text)
                .setSingleChoiceItems(graphicsApiEntries, currentIndex) { dialog, which ->
                    applyGraphicsApi(graphicsApiValues[which])
                    dialog.dismiss()
                }
                .setPositiveButton(android.R.string.cancel, null)
                .show()
        }

        BaseSettingsWrapper(
            context,
            binding.rendererLocalImportLayout
        ) {
            openDocumentLauncher.launch("zip")
        }

        binding.rendererLocalImportManage.setOnClickListener {
            if (RendererPluginManager.getAllLocalRendererList().isNotEmpty()) {
                LocalRendererPluginDialog(requireActivity()).show()
            }
        }

        val driverNames = DriverPluginManager.getDriverNameList().toTypedArray()
        ListSettingsWrapper(
            context,
            AllSettings.driver,
            binding.driverLayout,
            binding.driverTitle,
            binding.driverValue,
            driverNames,
            driverNames
        )

        binding.driverDownload.setOnClickListener { ZHTools.openLink(context, UrlManager.URL_FCL_DRIVER_PLUGIN) }

        val ignoreNotch = SwitchSettingsWrapper(
            context,
            AllSettings.ignoreNotch,
            binding.ignoreNotchLayout,
            binding.ignoreNotch
        )

        val ignoreNotchLauncher = SwitchSettingsWrapper(
            context,
            AllSettings.ignoreNotchLauncher,
            binding.ignoreNotchLauncherLayout,
            binding.ignoreNotchLauncher
        ).setOnCheckedChangeListener { _, _, listener ->
            listener.onSave()
            EventBus.getDefault().post(LauncherIgnoreNotchEvent())
        }

        if (!(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && AllStaticSettings.notchSize > 0)) {
            ignoreNotch.setGone()
            ignoreNotchLauncher.setGone()
        }

        SeekBarSettingsWrapper(
            context,
            AllSettings.resolutionRatio,
            binding.resolutionRatioLayout,
            binding.resolutionRatioTitle,
            binding.resolutionRatioSummary,
            binding.resolutionRatioValue,
            binding.resolutionRatio,
            "%"
        ).setOnSeekBarProgressChangeListener { progress ->
            changeResolutionRatioPreview(progress)
            // Touch coordinates and the in-game resolution slider both read the static copy; keep it in
            // step with the saved setting so a launch in this session uses the ratio the user just chose.
            AllStaticSettings.scaleFactor = progress / 100f
        }

        SwitchSettingsWrapper(
            context,
            AllSettings.sustainedPerformance,
            binding.sustainedPerformanceLayout,
            binding.sustainedPerformance
        )

        SwitchSettingsWrapper(
            context,
            AllSettings.alternateSurface,
            binding.alternateSurfaceLayout,
            binding.alternateSurface
        )

        SwitchSettingsWrapper(
            context,
            AllSettings.forceHighestRefreshRate,
            binding.highestRefreshRateLayout,
            binding.highestRefreshRate
        ).setOnCheckedChangeListener { _, isChecked, listener ->
            listener.onSave()
            showRefreshRateResult(isChecked)
        }

        SwitchSettingsWrapper(
            context,
            AllSettings.forceVsync,
            binding.forceVsyncLayout,
            binding.forceVsync
        )

        SwitchSettingsWrapper(
            context,
            AllSettings.vsyncInZink,
            binding.vsyncInZinkLayout,
            binding.vsyncInZink
        )

        val zinkPreferSystemDriver = SwitchSettingsWrapper(
            context,
            AllSettings.zinkPreferSystemDriver,
            binding.zinkPreferSystemDriverLayout,
            binding.zinkPreferSystemDriver
        )
        if (!Tools.checkVulkanSupport(context.packageManager)) {
            zinkPreferSystemDriver.setGone()
        } else {
            zinkPreferSystemDriver.setOnCheckedChangeListener { buttonView, isChecked, listener ->
                if (isChecked and ZHTools.isAdrenoGPU()) {
                    TipDialog.Builder(requireActivity())
                        .setTitle(R.string.generic_warning)
                        .setMessage(R.string.setting_zink_driver_adreno)
                        .setWarning()
                        .setCancelable(false)
                        .setConfirmClickListener { listener.onSave() }
                        .setCancelClickListener { buttonView.isChecked = false }
                        .showDialog()
                } else {
                    listener.onSave()
                }
            }
        }

        changeResolutionRatioPreview(AllSettings.resolutionRatio.getValue())
        computeVisibility()
    }

    /**
     * Applies the switch to the launcher window right away and reports what this screen actually offers, so the
     * setting never promises more than the panel can do.
     */
    private fun showRefreshRateResult(enabled: Boolean) {
        val activity = activity ?: return
        val context = activity
        if (!enabled) {
            DisplayRefreshController.clearMode(requireActivity().window)
            return
        }
        val requested = DisplayRefreshController.requestHighestMode(activity)
        val maxHz = DisplayRefreshController.panelMaxHz(context)
        val message = if (requested >= DisplayRefreshPolicy.MIN_REFRESH_HZ) {
            context.getString(
                R.string.setting_highest_refresh_rate_applied,
                formatHz(requested),
                formatHz(if (maxHz > requested) maxHz else requested)
            )
        } else {
            context.getString(
                R.string.setting_highest_refresh_rate_no_faster_mode,
                formatHz(DisplayRefreshController.getCurrentHz(context))
            )
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    private fun formatHz(hz: Float): String = if (hz <= 0f) "60" else String.format(Locale.US, "%.0f", hz)

    private fun changeResolutionRatioPreview(progress: Int) {
        binding.resolutionRatioPreview.text = getResolutionRatioPreview(resources, progress)
    }

    override fun onChange() {
        super.onChange()
        computeVisibility()
    }

    private fun computeVisibility() {
        // Force V-Sync is applied to every launch (JREUtils writes FORCE_VSYNC from this setting whatever the
        // surface type is). Hiding the row whenever "Use SurfaceView" was off left the switch enabled but
        // unreachable, with the frame rate pinned to the panel's V-Sync rate and no way to turn it off.
        binding.forceVsyncLayout.visibility = View.VISIBLE
    }

    override fun slideIn(animPlayer: AnimPlayer) {
        animPlayer.apply(AnimPlayer.Entry(binding.root, Animations.BounceInDown))
    }

    companion object {
        @JvmStatic
        fun getResolutionRatioPreview(resources: Resources, progress: Int): String {
            val metrics = Tools.currentDisplayMetrics
            val width = metrics.widthPixels
            val height = metrics.heightPixels
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE || width > height

            val progressFloat = progress.toFloat() / 100F
            val previewWidth = Tools.getDisplayFriendlyRes((if (isLandscape) width else height), progressFloat)
            val previewHeight = Tools.getDisplayFriendlyRes((if (isLandscape) height else width), progressFloat)

            return "$previewWidth x $previewHeight"
        }
    }
}
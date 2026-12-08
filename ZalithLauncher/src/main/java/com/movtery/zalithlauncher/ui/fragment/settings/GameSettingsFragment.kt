package com.movtery.zalithlauncher.ui.fragment.settings

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.movtery.anim.AnimPlayer
import com.movtery.anim.animations.Animations
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.databinding.SettingsFragmentGameBinding
import com.movtery.zalithlauncher.feature.download.RuntimeManager
import com.movtery.zalithlauncher.feature.log.Logging
import com.movtery.zalithlauncher.ui.dialog.TipDialog
import com.movtery.zalithlauncher.feature.download.RuntimeInstallPrompt
import com.movtery.zalithlauncher.setting.AllSettings
import com.movtery.zalithlauncher.task.TaskExecutors
import com.movtery.zalithlauncher.utils.http.NetworkUtils
import com.movtery.zalithlauncher.ui.fragment.settings.wrapper.BaseSettingsWrapper
import com.movtery.zalithlauncher.ui.fragment.settings.wrapper.EditTextSettingsWrapper
import com.movtery.zalithlauncher.ui.fragment.settings.wrapper.ListSettingsWrapper
import com.movtery.zalithlauncher.ui.fragment.settings.wrapper.SeekBarSettingsWrapper
import com.movtery.zalithlauncher.ui.fragment.settings.wrapper.SwitchSettingsWrapper
import com.movtery.zalithlauncher.utils.file.FileTools.Companion.formatFileSize
import com.movtery.zalithlauncher.utils.platform.MemoryUtils.Companion.getFreeDeviceMemory
import com.movtery.zalithlauncher.utils.platform.MemoryUtils.Companion.getTotalDeviceMemory
import com.movtery.zalithlauncher.utils.platform.MemoryUtils.Companion.getUsedDeviceMemory
import com.movtery.zalithlauncher.utils.stringutils.StringUtils
import net.kdt.pojavlaunch.Architecture
import net.kdt.pojavlaunch.Tools
import net.kdt.pojavlaunch.contracts.OpenDocumentWithExtension
import net.kdt.pojavlaunch.multirt.MultiRTConfigDialog
import kotlin.math.min

class GameSettingsFragment : AbstractSettingsFragment(R.layout.settings_fragment_game, SettingCategory.GAME) {
    private lateinit var binding: SettingsFragmentGameBinding
    private val mVmInstallLauncher = registerForActivityResult(
        OpenDocumentWithExtension("xz")
    ) { uris: List<Uri>? ->
        uris?.let { uriList ->
            uriList[0].let { data ->
                Tools.installRuntimeFromUri(context, data)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        binding = SettingsFragmentGameBinding.inflate(layoutInflater)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val context = requireContext()

        SwitchSettingsWrapper(
            context,
            AllSettings.versionIsolation,
            binding.versionIsolationLayout,
            binding.versionIsolation
        )

        EditTextSettingsWrapper(
            AllSettings.versionCustomInfo,
            binding.versionCustomInfoLayout,
            binding.versionCustomInfoEdittext
        )

        SwitchSettingsWrapper(
            context,
            AllSettings.autoSetGameLanguage,
            binding.autoSetGameLanguageLayout,
            binding.autoSetGameLanguage
        )

        SwitchSettingsWrapper(
            context,
            AllSettings.gameLanguageOverridden,
            binding.gameLanguageOverriddenLayout,
            binding.gameLanguageOverridden
        )

        ListSettingsWrapper(
            context,
            AllSettings.setGameLanguage,
            binding.setGameLanguageLayout,
            binding.setGameLanguageTitle,
            binding.setGameLanguageValue,
            R.array.all_game_language, R.array.all_game_language_value
        )

        // Device build (32/64-bit process ABI) and the one-time runtime downloads it needs. The
        // launch path downloads automatically; these rows let a user do it ahead of time and see
        // what the device can run.
        binding.runtimeDeviceValue.text = RuntimeManager.deviceSummary(context)
        binding.runtimeDownloadValue.text = runtimeDownloadStatus()
        binding.lwjgl2Value.text = lwjgl2Status()
        binding.runtimeDownloadLayout.setOnClickListener { downloadRuntime(context) }
        binding.lwjgl2Layout.setOnClickListener { downloadLwjgl2(context) }

        BaseSettingsWrapper(
            context,
            binding.installJreLayout
        ) {
            MultiRTConfigDialog().apply {
                prepare(context, mVmInstallLauncher)
            }.show()
        }

        ListSettingsWrapper(
            context,
            AllSettings.selectRuntimeMode,
            binding.selectRuntimeModeLayout,
            binding.selectRuntimeModeTitle,
            binding.selectRuntimeModeValue,
            R.array.select_java_runtime_names, R.array.select_java_runtime_values
        )

        EditTextSettingsWrapper(
            AllSettings.javaArgs,
            binding.javaArgsLayout,
            binding.javaArgsEdittext
        )

        val deviceRam = Tools.getTotalDeviceMemory(context)
        val maxRAM = if (!Architecture.is64BitProcess() || deviceRam < 2048) min(
            1024.0,
            deviceRam.toDouble()
        ).toInt()
        else deviceRam - (if (deviceRam < 3064) 800 else 1024) //To have a minimum for the device to breathe

        SeekBarSettingsWrapper(
            context,
            AllSettings.ramAllocation.value,
            binding.allocationLayout,
            binding.allocationTitle,
            binding.allocationSummary,
            binding.allocationValue,
            binding.allocation,
            "MB"
        ) { wrapper ->
            wrapper.seekbarView.max = maxRAM
            wrapper.seekbarView.progress = AllSettings.ramAllocation.value.getValue()
            wrapper.setSeekBarValueTextView()

            updateMemoryInfo(context, wrapper.seekbarView.progress.toLong())
        }.apply {
            setOnSeekBarProgressChangeListener {
                updateMemoryInfo(
                    requireContext(),
                    seekbarView.progress.toLong()
                )
            }
        }

        SwitchSettingsWrapper(
            context,
            AllSettings.javaSandbox,
            binding.javaSandboxLayout,
            binding.javaSandbox
        )

        SwitchSettingsWrapper(
            context,
            AllSettings.gameMenuShowMemory,
            binding.gameMenuShowMemoryLayout,
            binding.gameMenuShowMemory
        ).setOnCheckedChangeListener { _, _, listener ->
            listener.onSave()
            openGameMenuMemory()
        }

        SwitchSettingsWrapper(
            context,
            AllSettings.gameMenuShowFPS,
            binding.gameMenuShowFPSLayout,
            binding.gameMenuShowFPS
        ).setOnCheckedChangeListener { _, _, listener ->
            listener.onSave()
            openGameMenuFPS()
        }

        EditTextSettingsWrapper(
            AllSettings.gameMenuMemoryText,
            binding.gameMenuMemoryTextLayout,
            binding.gameMenuMemoryText
        ).setOnTextChangedListener {
            updateGameMenuMemoryText()
        }.setMaxLength(40)

        ListSettingsWrapper(
            context,
            AllSettings.gameMenuLocation,
            binding.gameMenuLocationLayout,
            binding.gameMenuLocationTitle,
            binding.gameMenuLocationValue,
            R.array.game_menu_location_names, R.array.game_menu_location_values
        )

        SeekBarSettingsWrapper(
            context,
            AllSettings.gameMenuInfoRefreshRate,
            binding.gameMenuInfoRefreshRateLayout,
            binding.gameMenuInfoRefreshRateTitle,
            binding.gameMenuInfoRefreshRateSummary,
            binding.gameMenuInfoRefreshRateValue,
            binding.gameMenuInfoRefreshRate,
            "ms"
        )

        SeekBarSettingsWrapper(
            context,
            AllSettings.gameMenuAlpha,
            binding.gameMenuAlphaLayout,
            binding.gameMenuAlphaTitle,
            binding.gameMenuAlphaSummary,
            binding.gameMenuAlphaValue,
            binding.gameMenuAlpha,
            "%"
        ).setOnSeekBarProgressChangeListener { progress ->
            setGameMenuAlpha(progress.toFloat() / 100F)
        }

        openGameMenuMemory()
        openGameMenuFPS()
        updateGameMenuMemoryText()
        setGameMenuAlpha(AllSettings.gameMenuAlpha.getValue().toFloat() / 100F)
    }

    override fun slideIn(animPlayer: AnimPlayer) {
        animPlayer.apply(AnimPlayer.Entry(binding.root, Animations.BounceInDown))
    }

    private fun updateMemoryInfo(context: Context, seekValue: Long) {
        val value = seekValue * 1024 * 1024
        val freeDeviceMemory = getFreeDeviceMemory(context)

        val isMemorySizeExceeded = value > freeDeviceMemory

        var summary = getMemoryInfoText(context, freeDeviceMemory)
        if (isMemorySizeExceeded) summary =
            StringUtils.insertNewline(summary, getString(R.string.setting_java_memory_exceeded))

        TaskExecutors.runInUIThread { binding.allocationMemory.text = summary }
    }

    private fun getMemoryInfoText(context: Context, freeDeviceMemory: Long): String {
        return getString(
            R.string.setting_java_memory_info,
            formatFileSize(getUsedDeviceMemory(context)),
            formatFileSize(getTotalDeviceMemory(context)),
            formatFileSize(freeDeviceMemory)
        )
    }

    private fun openGameMenuMemory() {
        binding.gameMenuPreview.memoryText.visibility = if (AllSettings.gameMenuShowMemory.getValue()) View.VISIBLE else View.GONE
    }

    private fun openGameMenuFPS() {
        binding.gameMenuPreview.fpsText.visibility = if (AllSettings.gameMenuShowFPS.getValue()) View.VISIBLE else View.GONE
    }

    private fun setGameMenuAlpha(alpha: Float) {
        binding.gameMenuPreview.root.alpha = alpha
    }

    private fun updateGameMenuMemoryText() {
        val text = "${AllSettings.gameMenuMemoryText.getValue()} 0MB/0MB"
        binding.gameMenuPreview.memoryText.text = text.trim()
    }

    /** What the download row would fetch: the missing runtime for this device, or "up to date". */
    private fun runtimeDownloadStatus(): String {
        val versions = RuntimeManager.availableJavaVersions()
        if (versions.isEmpty()) return requireContext().getString(R.string.runtime_download_none)
        val missing = versions.filter { !RuntimeManager.hasRuntime(it) }
        return if (missing.isEmpty()) requireContext().getString(R.string.runtime_download_all_installed)
        else missing.joinToString(", ") { "Java $it" }
    }

    private fun lwjgl2Status(): String = requireContext().getString(
        when {
            // Downloaded files alone cannot run a game: the classpath also needs the launcher-side
            // GLFW bridge (see LwjglSelection.LWJGL2_BRIDGE_JAR), and Tools reports that honestly.
            Tools.getLwjgl2ClassPath() != null -> R.string.setting_lwjgl2_installed
            RuntimeManager.isLwjgl2Installed() -> R.string.setting_lwjgl2_not_ready
            else -> R.string.setting_lwjgl2_missing
        }
    )

    private fun downloadRuntime(context: Context) {
        val missing = RuntimeManager.availableJavaVersions().filter { !RuntimeManager.hasRuntime(it) }
        if (missing.isEmpty()) {
            Toast.makeText(context, R.string.runtime_download_all_installed, Toast.LENGTH_SHORT).show()
            return
        }
        if (!NetworkUtils.isNetworkAvailable(context)) {
            Toast.makeText(context, R.string.generic_no_network, Toast.LENGTH_SHORT).show()
            return
        }
        val labels = missing.map { "Java $it" }.toTypedArray()
        AlertDialog.Builder(context, R.style.CustomAlertDialogTheme)
            .setTitle(R.string.setting_runtime_download_title)
            .setItems(labels) { _, which -> installRuntime(context, missing[which]) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun installRuntime(context: Context, javaVersion: Int) {
        val prompt = RuntimeInstallPrompt(requireActivity() as AppCompatActivity, javaVersion, false)
        // The download blocks: run it off the UI thread, report when it ends.
        TaskExecutors.getDefault().execute {
            try {
                val name = RuntimeManager.installJavaVersion(javaVersion) { text, downloaded, total ->
                    prompt.update(text, downloaded, total)
                }
                TaskExecutors.runInUIThread {
                    prompt.done()
                    binding.runtimeDownloadValue.text = runtimeDownloadStatus()
                    Toast.makeText(context, context.getString(R.string.runtime_download_done, javaVersion), Toast.LENGTH_SHORT).show()
                }
                Logging.i("GameSettings", "Installed runtime $name")
            } catch (e: Throwable) {
                TaskExecutors.runInUIThread {
                    prompt.done()
                    TipDialog.Builder(context)
                        .setTitle(R.string.generic_error)
                        .setMessage(context.getString(R.string.runtime_download_failed, e.message ?: ""))
                        .setWarning()
                        .showDialog()
                }
            }
        }
    }

    private fun downloadLwjgl2(context: Context) {
        if (RuntimeManager.isLwjgl2Installed()) {
            Toast.makeText(context, R.string.setting_lwjgl2_installed, Toast.LENGTH_SHORT).show()
            return
        }
        if (!NetworkUtils.isNetworkAvailable(context)) {
            Toast.makeText(context, R.string.generic_no_network, Toast.LENGTH_SHORT).show()
            return
        }
        val prompt = RuntimeInstallPrompt(requireActivity() as AppCompatActivity, -1, true)
        binding.lwjgl2Value.setText(R.string.setting_lwjgl2_busy)
        TaskExecutors.getDefault().execute {
            try {
                RuntimeManager.installLwjgl2 { text, downloaded, total -> prompt.update(text, downloaded, total) }
                TaskExecutors.runInUIThread {
                    prompt.done()
                    binding.lwjgl2Value.text = lwjgl2Status()
                    Toast.makeText(context, R.string.lwjgl2_download_done, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Throwable) {
                TaskExecutors.runInUIThread {
                    prompt.done()
                    binding.lwjgl2Value.text = lwjgl2Status()
                    TipDialog.Builder(context)
                        .setTitle(R.string.generic_error)
                        .setMessage(context.getString(R.string.lwjgl2_download_failed, e.message ?: ""))
                        .setWarning()
                        .showDialog()
                }
            }
        }
    }
}

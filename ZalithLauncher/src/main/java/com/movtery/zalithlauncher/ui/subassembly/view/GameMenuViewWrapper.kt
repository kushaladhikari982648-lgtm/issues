package com.movtery.zalithlauncher.ui.subassembly.view

import android.app.Activity
import android.view.View
import android.widget.RelativeLayout
import android.widget.TextView
import com.getkeepsafe.taptargetview.TapTargetView
import com.movtery.zalithlauncher.R
import com.movtery.zalithlauncher.setting.AllSettings
import com.movtery.zalithlauncher.task.TaskExecutors
import com.movtery.zalithlauncher.utils.NewbieGuideUtils
import com.movtery.zalithlauncher.utils.file.FileTools.Companion.formatFileSize
import com.movtery.zalithlauncher.utils.platform.MemoryUtils
import com.petterp.floatingx.assist.FxGravity
import com.petterp.floatingx.assist.helper.FxScopeHelper
import com.petterp.floatingx.listener.IFxViewLifecycle
import com.petterp.floatingx.listener.control.IFxScopeControl
import com.petterp.floatingx.view.FxViewHolder
import org.lwjgl.glfw.CallbackBridge
import java.util.Timer
import java.util.TimerTask

class GameMenuViewWrapper(
    private val activity: Activity,
    private val listener: View.OnClickListener,
    private val showInfo: Boolean
) {
    companion object {
        private const val TAG = "GameMenuViewWrapper"
    }

    private var timer: Timer? = null
    private val memoryText: String = AllSettings.gameMenuMemoryText.getValue()
    private var showMemory: Boolean = false
    private var showFPS: Boolean = false
    private var visible: Boolean = false

    private var scopeFx: IFxScopeControl? = null
    /** Last value pushed to the FPS label; the timer runs while the game renders, so avoid needless UI work. */
    private var lastFpsText: Int? = null

    init {
        refreshState()
    }

    private fun getWindow(): IFxScopeControl {
        return FxScopeHelper.Builder().apply {
            setLayout(R.layout.view_game_menu_window)
            setOnClickListener(0L, listener)
            setEnableEdgeAdsorption(false)
            addViewLifecycle(object : IFxViewLifecycle {
                override fun initView(holder: FxViewHolder) {
                    // A new overlay view starts with the layout's "FPS: 0" text. The value cache has to start
                    // empty with it, or a frame rate that did not change since the last view keeps the label
                    // on "FPS: 0" for the whole session (the update is skipped as "unchanged").
                    lastFpsText = null
                    holder.view.alpha = AllSettings.gameMenuAlpha.getValue().toFloat() / 100f
                    holder.view.elevation = 16f
                    holder.view.translationZ = 16f

                    updateInfoText(holder.view)
                }

                override fun detached(view: View) {
                    cancelInfoTimer()
                }
            })
            setGravity(getCurrentGravity())
        }.build().toControl(activity)
    }

    private fun startNewbieGuide(mainView: View) {
        // thinkForVisibility() can be reached from a background caller (a service or a settings callback);
        // TapTargetView must be shown from the UI thread.
        activity.runOnUiThread { showNewbieGuide(mainView) }
    }

    private fun showNewbieGuide(mainView: View) {
        if (NewbieGuideUtils.showOnlyOne(TAG)) return
        TapTargetView.showFor(
            activity,
            NewbieGuideUtils.getSimpleTarget(activity, mainView,
                activity.getString(R.string.setting_category_game_menu),
                activity.getString(R.string.newbie_guide_game_menu)
            )
        )
    }

    fun setVisibility(visible: Boolean) {
        this.visible = visible
        thinkForVisibility()
    }

    fun refreshSettingsState() {
        refreshState()
        thinkForVisibility()
    }

    /**
     * 根据三个条件判断是否显示悬浮窗（是否想要显示、是否展示内存信息、是否展示FPS）
     */
    private fun thinkForVisibility() {
        val v1 = visible || showMemory || showFPS
        if (v1) {
            if (scopeFx != null) {
                updateInfoText()
            } else {
                val window = getWindow()
                scopeFx = window
                window.show()
                updateInfoText()
                window.getView()?.let { startNewbieGuide(it) }
            }
        } else {
            scopeFx?.cancel()
            scopeFx = null
            cancelInfoTimer()
        }
    }

    private fun refreshState() {
        showMemory = AllSettings.gameMenuShowMemory.getValue()
        showFPS = AllSettings.gameMenuShowFPS.getValue()
    }

    private fun updateInfoText() {
        scopeFx?.getView()?.apply {
            updateInfoText(this)
        }
    }

    private fun updateInfoText(view: View) {
        cancelInfoTimer()

        val memoryText: TextView = view.findViewById(R.id.memory_text)
        val fpsText: TextView = view.findViewById(R.id.fps_text)

        fun updateInfoText() {
            if (showMemory) {
                val memoryString = "${this@GameMenuViewWrapper.memoryText} ${getUsedDeviceMemory()}/${getTotalDeviceMemory()}".let { string ->
                    if (string.length > 40) return@let string.take(40)
                    string
                }
                TaskExecutors.runInUIThread { memoryText.text = memoryString }
            }
            if (showFPS) {
                // Only touch the TextView when the value changed: a text set during gameplay invalidates and
                // re-lays-out the overlay window on the UI thread, which shows up as frame-time spikes.
                val fps = CallbackBridge.getCurrentFps()
                if (fps != lastFpsText) {
                    lastFpsText = fps
                    val fpsString = "FPS: $fps"
                    TaskExecutors.runInUIThread { fpsText.text = fpsString }
                }
            }
        }

        updateInfoText()

        if (showInfo) {
            memoryText.visibility = if (showMemory) View.VISIBLE else View.GONE
            fpsText.visibility = if (showFPS) View.VISIBLE else View.GONE
            // The label is hidden now; when it comes back it must be filled even if the frame rate is the
            // same number as before it was hidden.
            if (!showFPS) lastFpsText = null

            // The memory label sits after the FPS label in the layout. When FPS is hidden, keep anchoring it
            // to the menu button: RelativeLayout still reserves the (zero-width) FPS label's margins, which
            // pushes the memory text away from the button instead of next to it.
            (memoryText.layoutParams as? RelativeLayout.LayoutParams)?.let { params ->
                params.removeRule(RelativeLayout.END_OF)
                params.addRule(RelativeLayout.END_OF,
                    if (showFPS) R.id.fps_text else R.id.settings_button)
                memoryText.layoutParams = params
            }

            if (showMemory || showFPS) {
                val refreshIntervalMs = Math.max(500L, AllSettings.gameMenuInfoRefreshRate.getValue().toLong())
                timer = Timer("GameMenuInfoTimer", true).apply {
                    schedule(object : TimerTask() {
                        override fun run() {
                            updateInfoText()
                        }
                    }, 0, refreshIntervalMs)
                }
            }
        }
    }

    private fun getUsedDeviceMemory(): String = formatFileSize(MemoryUtils.getUsedDeviceMemory(activity))

    private fun getTotalDeviceMemory(): String = formatFileSize(MemoryUtils.getTotalDeviceMemory(activity))

    private fun cancelInfoTimer() {
        timer?.cancel()
        timer = null
    }

    private fun getCurrentGravity(): FxGravity {
        return when(AllSettings.gameMenuLocation.getValue()) {
            "left_or_top" -> FxGravity.LEFT_OR_TOP
            "left_or_bottom" -> FxGravity.LEFT_OR_BOTTOM
            "right_or_top" -> FxGravity.RIGHT_OR_TOP
            "right_or_bottom" -> FxGravity.RIGHT_OR_BOTTOM
            "top_or_center" -> FxGravity.TOP_OR_CENTER
            "bottom_or_center" -> FxGravity.BOTTOM_OR_CENTER
            "center" -> FxGravity.CENTER
            else -> FxGravity.CENTER
        }
    }
}
package com.movtery.zalithlauncher.feature.download;

import androidx.appcompat.app.AppCompatActivity;
import android.content.Context;

import com.movtery.zalithlauncher.R;
import com.movtery.zalithlauncher.task.TaskExecutors;
import com.movtery.zalithlauncher.ui.dialog.ProgressDialog;
import com.movtery.zalithlauncher.ui.dialog.TipDialog;

/**
 * Asks before a launch downloads something, then shows the download's progress.
 *
 * <p>The confirmation is a blocking {@link TipDialog} (the launch thread waits for it, exactly like
 * the RAM warning does), and the progress dialog is created on the UI thread and closed from the
 * background thread that downloads. The activity is checked before every UI call: a user who leaves
 * the game screen while a runtime downloads must not crash the launcher.
 */
public class RuntimeInstallPrompt {
    private final AppCompatActivity activity;
    private final int javaVersion;
    private final boolean lwjgl2;
    private ProgressDialog progress;

    public RuntimeInstallPrompt(AppCompatActivity activity, int javaVersion, boolean lwjgl2) {
        this.activity = activity;
        this.javaVersion = javaVersion;
        this.lwjgl2 = lwjgl2;
    }

    /**
     * Shows the confirmation. Must be called from the launch thread (it blocks until the dialog is
     * closed, see TipDialog/LifecycleAwareTipDialog).
     *
     * @return false when the user cancelled or the activity went away
     */
    public boolean confirm() {
        final boolean[] accepted = {false};
        Context context = activity;
        String message = lwjgl2
                ? context.getString(R.string.lwjgl2_download_message)
                : context.getString(R.string.runtime_download_message, javaVersion,
                        javaVersion == 11 ? "11" : String.valueOf(javaVersion));
        com.movtery.zalithlauncher.ui.dialog.LifecycleAwareTipDialog.haltOnDialog(
                activity.getLifecycle(),
                new TipDialog.Builder(context)
                        .setTitle(R.string.runtime_download_title)
                        .setMessage(message)
                        .setCenterMessage(false)
                        .setConfirm(R.string.runtime_download_start)
                        .setConfirmClickListener(checked -> accepted[0] = true)
                        .setDialogDismissListener(() -> {
                            if (!accepted[0]) closeProgress();
                            return true;
                        })
        );
        return accepted[0] && !activity.isFinishing();
    }

    /** Starts (or updates) the progress dialog; safe to call from any thread. */
    public void update(String text, long downloaded, long total) {
        if (activity.isFinishing()) return;
        TaskExecutors.runInUIThread(() -> {
            if (activity.isFinishing()) return;
            if (progress == null) {
                progress = new ProgressDialog(activity, () -> false);
                progress.setCancelable(true);
                progress.show();
            }
            progress.updateText(text);
            if (total > 0) progress.updateProgress(downloaded, total);
            progress.updateRate(0L);
        });
    }

    /** Closes the progress dialog; safe to call from any thread and more than once. */
    public void done() {
        closeProgress();
    }

    private void closeProgress() {
        if (activity.isFinishing()) return;
        TaskExecutors.runInUIThread(() -> {
            if (progress == null) return;
            try {
                if (progress.isShowing()) progress.dismiss();
            } catch (IllegalArgumentException ignored) {
                // the window is already gone
            }
            progress = null;
        });
    }
}

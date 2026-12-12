package com.vigil.app;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import java.io.File;
import java.io.IOException;
import java.time.ZoneId;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Shared UI controller for the "Export logs" flow used by both {@link MainActivity} (Settings tab)
 * and {@link AboutActivity}. Enforces single-flight collection, end-to-end cancellation (task
 * Future, child dumpsys processes, and uncommitted temp files), brief-pause deferred presentation,
 * active file leases, inline in-dialog status feedback, and compact 320dp + 1.3x layout clarity.
 */
final class DiagnosticLogExportController {
    interface Host {
        AnalyticsRuntime.ExportLogSurface analyticsSurface();

        void showMessage(String message);

        void setExportBusy(boolean busy);
    }

    interface ShareLauncher {
        void launch(AppCompatActivity activity, Intent chooserIntent);
    }

    private static final ShareLauncher DEFAULT_SHARE_LAUNCHER =
            (activity, chooserIntent) -> activity.startActivity(chooserIntent);

    /** Optional test hook for deterministic share/no-share-target testing; null in production. */
    static volatile ShareLauncher shareLauncherOverrideForTest;

    private record PendingResult(
            long generation,
            DiagnosticLogFormatter.DiagnosticLogReport report,
            String logText,
            File logFile,
            boolean grantReady) { }

    private final AppCompatActivity activity;
    private final Host host;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vigil-log-export");
        t.setDaemon(true);
        return t;
    });

    private boolean resumed;
    private boolean collecting;
    private long activeGeneration;
    private BoundedDumpProcess.CancelSignal activeCancel;
    private Future<?> activeFuture;
    private PendingResult pendingResult;
    private File leasedFile;

    AlertDialog activeProgressDialog;
    AlertDialog activeResultDialog;

    DiagnosticLogExportController(AppCompatActivity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    boolean hasActiveDialogOrWork() {
        return collecting
                || pendingResult != null
                || (activeProgressDialog != null && activeProgressDialog.isShowing())
                || (activeResultDialog != null && activeResultDialog.isShowing());
    }

    void onResume() {
        resumed = true;
        PendingResult deferred = pendingResult;
        if (deferred != null && !activity.isFinishing() && !activity.isDestroyed()) {
            pendingResult = null;
            if (deferred.generation() == activeGeneration) {
                presentResult(deferred.report(), deferred.logText(), deferred.logFile(), deferred.grantReady());
            } else {
                DiagnosticLogStore.releaseLeaseAndDelete(deferred.logFile());
            }
        }
    }

    void onPause() {
        resumed = false;
    }

    void onStop() {
        cancelActiveCollection();
        clearPendingResult();
    }

    void onDestroy() {
        cancelActiveCollection();
        clearPendingResult();
        dismissResultDialog();
        executor.shutdownNow();
    }

    void startExport() {
        if (collecting || activity.isFinishing() || activity.isDestroyed()) return;
        clearPendingResult();
        collecting = true;
        final long generation = ++activeGeneration;
        final BoundedDumpProcess.CancelSignal cancelSignal = new BoundedDumpProcess.CancelSignal();
        activeCancel = cancelSignal;
        host.setExportBusy(true);
        showProgressDialog(generation, cancelSignal);

        final Context appContext = activity.getApplicationContext();
        activeFuture = executor.submit(() -> {
            DiagnosticLogCollector.CollectionOutput output;
            File logFile = null;
            try {
                output = DiagnosticLogCollector.collect(appContext, cancelSignal);
                if (!output.cancelled() && !cancelSignal.isCancelled()
                        && !Thread.currentThread().isInterrupted()
                        && output.formattedText() != null && !output.formattedText().isEmpty()) {
                    try {
                        logFile = DiagnosticLogStore.writeLogWithLease(
                                appContext,
                                output.formattedText(),
                                output.report() != null ? output.report().exportedAtMs() : System.currentTimeMillis(),
                                output.report() != null ? output.report().zone() : ZoneId.systemDefault(),
                                cancelSignal);
                        if (logFile != null && (cancelSignal.isCancelled() || Thread.currentThread().isInterrupted())) {
                            DiagnosticLogStore.releaseLeaseAndDelete(logFile);
                            logFile = null;
                        }
                    } catch (IOException | RuntimeException ignored) {
                        logFile = null;
                    }
                }
            } catch (RuntimeException e) {
                output = new DiagnosticLogCollector.CollectionOutput(null, "", false);
            }
            final DiagnosticLogCollector.CollectionOutput finalOutput = output;
            final File finalLogFile = logFile;
            mainHandler.post(() -> onCollectionFinished(generation, cancelSignal, finalOutput, finalLogFile));
        });
    }

    private void showProgressDialog(long generation, BoundedDumpProcess.CancelSignal cancelSignal) {
        dismissDialog(activeProgressDialog);
        View content = LayoutInflater.from(activity).inflate(R.layout.dialog_update_download, null);
        TextView status = content.findViewById(R.id.updateDownloadStatus);
        LinearProgressIndicator progress = content.findViewById(R.id.updateDownloadProgress);
        if (status != null) {
            status.setText(R.string.export_log_generating);
        }
        if (progress != null) {
            progress.setIndeterminate(true);
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.export_log_title)
                .setView(content)
                .setCancelable(true)
                .setOnCancelListener(d -> {
                    if (activeGeneration == generation) {
                        cancelSignal.cancel();
                        cancelActiveCollection();
                    }
                })
                .setNegativeButton(R.string.cancel_action, (d, which) -> {
                    if (activeGeneration == generation) {
                        cancelSignal.cancel();
                        cancelActiveCollection();
                    }
                })
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d -> {
            if (activeProgressDialog == dialog) activeProgressDialog = null;
        });
        activeProgressDialog = dialog;
        dialog.show();
    }

    private void cancelActiveCollection() {
        activeGeneration++;
        BoundedDumpProcess.CancelSignal signal = activeCancel;
        activeCancel = null;
        if (signal != null) {
            signal.cancel();
        }
        Future<?> future = activeFuture;
        activeFuture = null;
        if (future != null) {
            future.cancel(true);
        }
        collecting = false;
        host.setExportBusy(false);
        dismissDialog(activeProgressDialog);
        activeProgressDialog = null;
    }

    private void clearPendingResult() {
        PendingResult old = pendingResult;
        pendingResult = null;
        if (old != null) {
            DiagnosticLogStore.releaseLeaseAndDelete(old.logFile());
        }
    }

    private void onCollectionFinished(
            long generation,
            BoundedDumpProcess.CancelSignal cancelSignal,
            DiagnosticLogCollector.CollectionOutput output,
            File logFile) {
        if (generation != activeGeneration || cancelSignal.isCancelled() || output.cancelled()) {
            DiagnosticLogStore.releaseLeaseAndDelete(logFile);
            return;
        }
        collecting = false;
        activeCancel = null;
        activeFuture = null;
        host.setExportBusy(false);
        dismissDialog(activeProgressDialog);
        activeProgressDialog = null;

        if (activity.isFinishing() || activity.isDestroyed()) {
            DiagnosticLogStore.releaseLeaseAndDelete(logFile);
            return;
        }
        String text = output.formattedText();
        DiagnosticLogFormatter.DiagnosticLogReport report = output.report();
        boolean grantReady = report != null && report.device() != null && report.device().grantReady();
        if (text == null || text.isEmpty() || report == null) {
            DiagnosticLogStore.releaseLeaseAndDelete(logFile);
            AnalyticsRuntime.recordExportLogAction(
                    activity, AnalyticsRuntime.ExportLogAction.EXPORT_LOG,
                    host.analyticsSurface(), grantReady, false);
            if (resumed) {
                host.showMessage(activity.getString(R.string.export_log_failed));
            }
            return;
        }

        if (!resumed) {
            clearPendingResult();
            pendingResult = new PendingResult(generation, report, text, logFile, grantReady);
            return;
        }
        presentResult(report, text, logFile, grantReady);
    }

    private void presentResult(
            DiagnosticLogFormatter.DiagnosticLogReport report,
            String logText,
            File logFile,
            boolean grantReady) {
        AnalyticsRuntime.recordExportLogAction(
                activity, AnalyticsRuntime.ExportLogAction.EXPORT_LOG,
                host.analyticsSurface(), grantReady, true);
        showResultDialog(report, logText, logFile, grantReady);
    }

    private void showResultDialog(
            DiagnosticLogFormatter.DiagnosticLogReport report,
            String logText,
            File initialLogFile,
            boolean grantReady) {
        dismissResultDialog();
        leasedFile = initialLogFile;

        View content = LayoutInflater.from(activity).inflate(R.layout.dialog_export_log, null);
        TextView notice = content.findViewById(R.id.exportLogNoticeText);
        TextView watchTip = content.findViewById(R.id.exportLogWatchTipText);
        TextView feedback = content.findViewById(R.id.exportLogFeedbackText);
        MaterialButton shareBtn = content.findViewById(R.id.exportLogShareBtn);
        MaterialButton copyBtn = content.findViewById(R.id.exportLogCopyBtn);
        TextView preview = content.findViewById(R.id.exportLogPreviewText);

        if (notice != null) {
            notice.setText(R.string.export_log_redaction_notice);
        }
        if (watchTip != null) {
            int watchedCount = report.watchedApps() != null ? report.watchedApps().size() : 0;
            if (!grantReady && watchedCount == 0) {
                watchTip.setText(R.string.export_log_ungranted_empty_tip);
            } else if (!grantReady) {
                watchTip.setText(R.string.export_log_ungranted_tip);
            } else if (watchedCount == 0) {
                watchTip.setText(R.string.export_log_empty_watched_tip);
            } else {
                watchTip.setText(R.string.export_log_watched_tip);
            }
            watchTip.setTextColor(resolveThemeColor(com.google.android.material.R.attr.colorOnSurfaceVariant));
        }
        if (preview != null) {
            preview.setText(logText);
        }

        final File[] currentFile = { initialLogFile };
        if (shareBtn != null) {
            shareBtn.setOnClickListener(v -> shareLogFile(report, logText, currentFile, grantReady, feedback));
        }
        if (copyBtn != null) {
            copyBtn.setOnClickListener(v -> copyLogText(logText, grantReady, feedback));
        }

        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.export_log_ready_title)
                .setView(content)
                .setNegativeButton(R.string.about_close_action, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (activeResultDialog == dialog) {
                activeResultDialog = null;
                releaseLeasedFile();
            }
        });
        activeResultDialog = dialog;
        dialog.show();
        UpdateFlowController.ensureDialogButtonsVisible(dialog);
    }

    private void shareLogFile(
            DiagnosticLogFormatter.DiagnosticLogReport report,
            String logText,
            File[] fileHolder,
            boolean grantReady,
            TextView feedback) {
        File file = fileHolder[0];
        if (file == null || !file.isFile()) {
            try {
                File rewritten = DiagnosticLogStore.writeLogWithLease(
                        activity.getApplicationContext(),
                        logText,
                        report != null ? report.exportedAtMs() : System.currentTimeMillis(),
                        report != null && report.zone() != null ? report.zone() : ZoneId.systemDefault(),
                        null);
                if (rewritten != null) {
                    releaseLeasedFile();
                    leasedFile = rewritten;
                    fileHolder[0] = rewritten;
                    file = rewritten;
                }
            } catch (IOException | RuntimeException ignored) {
                file = null;
            }
        }
        if (file == null || !file.isFile()) {
            AnalyticsRuntime.recordExportLogAction(
                    activity, AnalyticsRuntime.ExportLogAction.EXPORT_LOG_SHARE,
                    host.analyticsSurface(), grantReady, false);
            showInlineFeedback(feedback, activity.getString(R.string.export_log_failed), true);
            return;
        }
        ShareLauncher launcher = shareLauncherOverrideForTest != null
                ? shareLauncherOverrideForTest : DEFAULT_SHARE_LAUNCHER;
        try {
            Intent chooser = DiagnosticLogStore.createShareIntent(
                    activity, file, activity.getString(R.string.export_log_title));
            // Mark a bounded share grace period BEFORE launching so receiver apps can still read
            // the URI even if Vigil is backgrounded/destroyed and cleanup runs.
            DiagnosticLogStore.markShared(file, System.currentTimeMillis());
            launcher.launch(activity, chooser);
            UpdateRuntime.notifyOutboundNavigation();
            AnalyticsRuntime.recordExportLogAction(
                    activity, AnalyticsRuntime.ExportLogAction.EXPORT_LOG_SHARE,
                    host.analyticsSurface(), grantReady, true);
            clearInlineFeedback(feedback);
        } catch (ActivityNotFoundException | IOException | IllegalArgumentException | SecurityException e) {
            AnalyticsRuntime.recordExportLogAction(
                    activity, AnalyticsRuntime.ExportLogAction.EXPORT_LOG_SHARE,
                    host.analyticsSurface(), grantReady, false);
            showInlineFeedback(feedback, activity.getString(R.string.export_log_share_unavailable), true);
        }
    }

    private void copyLogText(String logText, boolean grantReady, TextView feedback) {
        boolean copied = false;
        try {
            ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("Vigil diagnostic log", logText));
                copied = true;
            }
        } catch (RuntimeException ignored) { }
        AnalyticsRuntime.recordExportLogAction(
                activity, AnalyticsRuntime.ExportLogAction.EXPORT_LOG_COPY,
                host.analyticsSurface(), grantReady, copied);
        if (copied) {
            showInlineFeedback(feedback, activity.getString(R.string.export_log_copied), false);
        } else {
            showInlineFeedback(feedback, activity.getString(R.string.export_log_copy_failed), true);
        }
    }

    private void showInlineFeedback(TextView feedback, String message, boolean isError) {
        if (feedback != null) {
            feedback.setText(message);
            feedback.setTextColor(resolveThemeColor(isError
                    ? androidx.appcompat.R.attr.colorError
                    : androidx.appcompat.R.attr.colorPrimary));
            feedback.setVisibility(View.VISIBLE);
        } else {
            host.showMessage(message);
        }
    }

    private static void clearInlineFeedback(TextView feedback) {
        if (feedback != null) {
            feedback.setText("");
            feedback.setVisibility(View.GONE);
        }
    }

    private void dismissResultDialog() {
        AlertDialog dialog = activeResultDialog;
        activeResultDialog = null;
        dismissDialog(dialog);
        releaseLeasedFile();
    }

    private void releaseLeasedFile() {
        File old = leasedFile;
        leasedFile = null;
        if (old != null) {
            DiagnosticLogStore.releaseLease(old);
        }
    }

    private int resolveThemeColor(int attrRes) {
        TypedValue tv = new TypedValue();
        activity.getTheme().resolveAttribute(attrRes, tv, true);
        return tv.data;
    }

    private static void dismissDialog(AlertDialog dialog) {
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
    }
}

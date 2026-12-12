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
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import java.io.File;
import java.io.IOException;
import java.time.ZoneId;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Shared UI controller for the "Export logs" flow used by both {@link MainActivity} (Settings tab)
 * and {@link AboutActivity}. Enforces single-flight collection, end-to-end cancellation (task
 * Future, child dumpsys processes, and uncommitted temp files), brief-pause deferred presentation,
 * active file leases, inline in-dialog status feedback, and compact 320dp + 1.3x layout clarity.
 */
final class DiagnosticLogExportController {
    interface Host {
        AnalyticsRuntime.ExportLogSurface analyticsSurface();

        void showMessage(String message, VigilToast.Tone tone);

        void setExportBusy(boolean busy);
    }

    interface ShareLauncher {
        void launch(AppCompatActivity activity, Intent chooserIntent);
    }

    interface DownloadsSaver {
        DiagnosticLogStore.SavedDownload save(
                Context appContext, String logText, long exportedAtMs, ZoneId zone) throws IOException;
    }

    private static final ShareLauncher DEFAULT_SHARE_LAUNCHER =
            (activity, chooserIntent) -> activity.startActivity(chooserIntent);

    private static final DownloadsSaver DEFAULT_DOWNLOADS_SAVER = DiagnosticLogStore::saveLogToDownloads;

    /**
     * Detached single-thread daemon executor for user-initiated Downloads writes so saving
     * completes cleanly across Activity teardown and never blocks a subsequent log collection.
     */
    private static final ExecutorService SAVE_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vigil-log-save");
        t.setDaemon(true);
        return t;
    });

    /** Optional test hook for deterministic share/no-share-target testing; null in production. */
    static volatile ShareLauncher shareLauncherOverrideForTest;

    /** Optional test hook for deterministic Download save testing; null in production. */
    static volatile DownloadsSaver downloadsSaverOverrideForTest;

    static void awaitPendingSavesForTest()
            throws InterruptedException, ExecutionException, TimeoutException {
        SAVE_EXECUTOR.submit(() -> { }).get(3, TimeUnit.SECONDS);
    }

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
    BottomSheetDialog activeResultSheet;

    DiagnosticLogExportController(AppCompatActivity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    boolean hasActiveDialogOrWork() {
        return collecting
                || pendingResult != null
                || (activeProgressDialog != null && activeProgressDialog.isShowing())
                || (activeResultSheet != null && activeResultSheet.isShowing());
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
                host.showMessage(activity.getString(R.string.export_log_failed), VigilToast.Tone.ERROR);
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

        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        sheet.setContentView(R.layout.bottom_sheet_export_log);
        sheet.setDismissWithAnimation(true);

        View root = sheet.findViewById(R.id.exportLogSheetRoot);
        TextView notice = root != null ? root.findViewById(R.id.exportLogNoticeText) : null;
        TextView watchTip = root != null ? root.findViewById(R.id.exportLogWatchTipText) : null;
        TextView feedback = root != null ? root.findViewById(R.id.exportLogFeedbackText) : null;
        MaterialButton closeBtn = root != null ? root.findViewById(R.id.exportLogCloseBtn) : null;
        MaterialButton shareBtn = root != null ? root.findViewById(R.id.exportLogShareBtn) : null;
        MaterialButton saveBtn = root != null ? root.findViewById(R.id.exportLogSaveBtn) : null;
        MaterialButton copyBtn = root != null ? root.findViewById(R.id.exportLogCopyBtn) : null;
        TextView preview = root != null ? root.findViewById(R.id.exportLogPreviewText) : null;
        View footer = root != null ? root.findViewById(R.id.exportLogFooter) : null;

        if (notice != null) {
            notice.setText(R.string.export_log_redaction_notice);
        }
        if (watchTip != null) {
            int watchedCount = report.watchedApps() != null ? report.watchedApps().size() : 0;
            if (!grantReady && watchedCount == 0) {
                watchTip.setText(R.string.export_log_ungranted_empty_tip);
                watchTip.setVisibility(View.VISIBLE);
            } else if (!grantReady) {
                watchTip.setText(R.string.export_log_ungranted_tip);
                watchTip.setVisibility(View.VISIBLE);
            } else if (watchedCount == 0) {
                watchTip.setText(R.string.export_log_empty_watched_tip);
                watchTip.setVisibility(View.VISIBLE);
            } else {
                watchTip.setVisibility(View.GONE);
            }
            watchTip.setTextColor(resolveThemeColor(com.google.android.material.R.attr.colorOnSurfaceVariant));
        }
        if (preview != null) {
            preview.setText(logText);
        }
        if (footer != null) {
            final int baseBottom = footer.getPaddingBottom();
            ViewCompat.setOnApplyWindowInsetsListener(footer, (v, insets) -> {
                Insets nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
                v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), baseBottom + nav.bottom);
                return insets;
            });
        }

        final File[] currentFile = { initialLogFile };
        final boolean[] savingToDownloads = { false };
        if (closeBtn != null) {
            closeBtn.setOnClickListener(v -> sheet.dismiss());
        }
        if (shareBtn != null) {
            shareBtn.setOnClickListener(v -> shareLogFile(report, logText, currentFile, grantReady, feedback));
        }
        if (saveBtn != null) {
            saveBtn.setOnClickListener(v -> saveLogToDownloads(
                    sheet, report, logText, grantReady, saveBtn, feedback, savingToDownloads));
        }
        if (copyBtn != null) {
            copyBtn.setOnClickListener(v -> copyLogText(logText, grantReady, feedback));
        }

        BottomSheetBehavior<FrameLayout> behavior = sheet.getBehavior();
        behavior.setSkipCollapsed(true);
        int maxHeight = Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.88f);
        if (maxHeight > 0) {
            behavior.setMaxHeight(maxHeight);
        }
        behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        sheet.setOnShowListener(d -> {
            if (footer != null) {
                ViewCompat.requestApplyInsets(footer);
            }
        });
        sheet.setOnDismissListener(d -> {
            if (activeResultSheet == sheet) {
                activeResultSheet = null;
                releaseLeasedFile();
            }
        });
        activeResultSheet = sheet;
        sheet.show();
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

    private void saveLogToDownloads(
            BottomSheetDialog sheet,
            DiagnosticLogFormatter.DiagnosticLogReport report,
            String logText,
            boolean grantReady,
            MaterialButton saveBtn,
            TextView feedback,
            boolean[] savingHolder) {
        if (savingHolder[0]
                || activeResultSheet != sheet
                || !sheet.isShowing()
                || activity.isFinishing()
                || activity.isDestroyed()) {
            return;
        }
        savingHolder[0] = true;
        saveBtn.setEnabled(false);

        final Context appContext = activity.getApplicationContext();
        final long exportedAtMs = report != null ? report.exportedAtMs() : System.currentTimeMillis();
        final ZoneId zone = report != null && report.zone() != null ? report.zone() : ZoneId.systemDefault();
        final DownloadsSaver saver = downloadsSaverOverrideForTest != null
                ? downloadsSaverOverrideForTest : DEFAULT_DOWNLOADS_SAVER;
        final AnalyticsRuntime.ExportLogSurface surface = host.analyticsSurface();

        SAVE_EXECUTOR.execute(() -> {
            DiagnosticLogStore.SavedDownload saved = null;
            try {
                saved = saver.save(appContext, logText, exportedAtMs, zone);
            } catch (IOException | RuntimeException ignored) {
                saved = null;
            }
            final DiagnosticLogStore.SavedDownload finalSaved = saved;
            mainHandler.post(() -> {
                savingHolder[0] = false;
                boolean succeeded = finalSaved != null && finalSaved.uri() != null;
                String displayName = finalSaved != null && finalSaved.displayName() != null
                        ? finalSaved.displayName().trim() : "";
                AnalyticsRuntime.recordExportLogAction(
                        appContext, AnalyticsRuntime.ExportLogAction.EXPORT_LOG_SAVE,
                        surface, grantReady, succeeded);
                if (activeResultSheet != sheet || !sheet.isShowing()
                        || activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                saveBtn.setEnabled(true);
                if (succeeded) {
                    String message = !displayName.isEmpty()
                            ? activity.getString(R.string.export_log_saved, displayName)
                            : activity.getString(R.string.export_log_saved_generic);
                    showInlineFeedback(feedback, message, false);
                } else {
                    showInlineFeedback(
                            feedback,
                            activity.getString(R.string.export_log_save_failed),
                            true);
                }
            });
        });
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
            host.showMessage(message, isError ? VigilToast.Tone.ERROR : VigilToast.Tone.SUCCESS);
        }
    }

    private static void clearInlineFeedback(TextView feedback) {
        if (feedback != null) {
            feedback.setText("");
            feedback.setVisibility(View.GONE);
        }
    }

    private void dismissResultDialog() {
        BottomSheetDialog sheet = activeResultSheet;
        activeResultSheet = null;
        dismissDialog(sheet);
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

    private static void dismissDialog(android.app.Dialog dialog) {
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
    }
}

package com.vigil.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.format.Formatter;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Shared in-app update dialog, foreground APK download, SHA-256 & signing-certificate verification,
 * unknown-sources permission guidance, and explicit system installer launcher for both MainActivity
 * and AboutActivity.
 */
final class UpdateFlowController {
    private static final String STATE_PENDING_INSTALL_STATE = "update_flow_pending_install_state";
    private static final String STATE_PENDING_INSTALL_NAME = "update_flow_pending_install_name";
    private static final String STATE_PENDING_INSTALL_SHA256 = "update_flow_pending_install_sha256";
    private static final String STATE_PENDING_INSTALL_RELEASE_URL = "update_flow_pending_install_release_url";
    private static final String STATE_ATTEMPT_TARGET_VERSION = "update_flow_attempt_target_version";
    private static final String STATE_ATTEMPT_FROM_FALLBACK = "update_flow_attempt_from_fallback";
    private static final String STATE_ATTEMPT_SURFACE = "update_flow_attempt_surface";
    private static final String STATE_ATTEMPT_AUTO_PROMPT = "update_flow_attempt_auto_prompt";
    private static final String STATE_ATTEMPT_IS_RETRY = "update_flow_attempt_is_retry";
    private static final String STATE_ATTEMPT_PERMISSION_PROMPTED = "update_flow_attempt_permission_prompted";
    private static final String STATE_ATTEMPT_SETTINGS_ROUND_TRIPS = "update_flow_attempt_settings_round_trips";
    private static final String STATE_AWAITING_INSTALLER_RETURN = "update_flow_awaiting_installer_return";
    private static final String STATE_INSTALLER_HANDOFF_ELAPSED_MS = "update_flow_installer_handoff_elapsed_ms";
    private static final String STATE_INSTALLER_HANDOFF_ORIGIN_VERSION_CODE =
            "update_flow_installer_handoff_origin_version_code";
    private static final String STATE_INSTALLER_HANDOFF_ORIGIN_VERSION_NAME =
            "update_flow_installer_handoff_origin_version_name";

    private enum PendingInstallState {
        NONE,
        NEEDS_PERMISSION,
        WAITING_SETTINGS,
        REVERIFYING,
        READY_TO_LAUNCH
    }

    private static final class InstallAttemptContext {
        final String targetVersion;
        final boolean fromFallback;
        final String surface;
        final boolean autoPrompt;
        boolean isRetry;
        boolean permissionPrompted;
        int settingsRoundTrips;

        InstallAttemptContext(
                String targetVersion,
                boolean fromFallback,
                String surface,
                boolean autoPrompt,
                boolean isRetry,
                boolean permissionPrompted,
                int settingsRoundTrips) {
            this.targetVersion = targetVersion;
            this.fromFallback = fromFallback;
            this.surface = surface;
            this.autoPrompt = autoPrompt;
            this.isRetry = isRetry;
            this.permissionPrompted = permissionPrompted;
            this.settingsRoundTrips = Math.max(0, settingsRoundTrips);
        }
    }

    interface Host {
        void showMessage(String message, VigilToast.Tone tone);
        void openExternalUrl(String url);

        default AboutActivity.UpdateDownloader downloader() {
            return UpdateInstaller::downloadAndVerify;
        }

        default AboutActivity.UpdateVerifier verifier() {
            return UpdateInstaller::verifyDownloadedApk;
        }

        default AboutActivity.InstallerIntentResolver installerResolver() {
            return UpdateInstaller::resolveSystemInstallerIntent;
        }

        default void onDialogsChanged(UpdateFlowController controller) { }

        default String analyticsSurface() {
            return "about";
        }

        default boolean isInternalRecreateInProgress() {
            return false;
        }
    }

    private final AppCompatActivity activity;
    private final Host host;
    private final ExecutorService downloadWorker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "vigil-update-download");
        thread.setDaemon(true);
        return thread;
    });

    private Future<?> activeDownloadTask;
    private Future<?> activeVerifyTask;
    private UpdateInstaller.CancelHandle activeDownloadCancel;
    private boolean downloadingUpdate;
    private boolean resumed;
    private int downloadRequestGen;
    private int verifyRequestGen;
    private File pendingInstallFile;
    private String pendingInstallSha256;
    private String pendingInstallReleaseUrl;
    private boolean pendingInstallNeedsReverify;
    private PendingInstallState pendingInstallState = PendingInstallState.NONE;
    private boolean activeUpdateDialogIsAutoPrompt;
    private InstallAttemptContext activeAttempt;
    private boolean awaitingInstallerPause;
    private boolean awaitingInstallerReturn;
    private long installerHandoffElapsedMs;
    private int installerHandoffOriginVersionCode;
    private String installerHandoffOriginVersionName;

    AlertDialog activeUpdateDialog;
    AlertDialog activeDownloadDialog;
    AlertDialog activeInstallPermissionDialog;
    AlertDialog activeDownloadErrorDialog;
    AlertDialog activeInstallErrorDialog;

    UpdateFlowController(AppCompatActivity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    void onCreate(Bundle savedInstanceState) {
        restorePendingInstall(savedInstanceState);
        restoreInstallAnalyticsState(savedInstanceState);
        syncOutboundInstallFlowFlag();
    }

    void onResume() {
        resumed = true;
        maybeRecordInstallerReturnOnResume();
        maybeContinuePendingInstall();
    }

    void onPause() {
        resumed = false;
        if (awaitingInstallerPause
                && !activity.isChangingConfigurations()
                && !host.isInternalRecreateInProgress()) {
            awaitingInstallerPause = false;
            awaitingInstallerReturn = true;
        }
    }

    void onStop() {
        cancelActiveDownload(false);
        cancelActiveReverify();
    }

    void onSaveInstanceState(Bundle outState) {
        boolean hasPendingInstall = pendingInstallFile != null
                && pendingInstallState != PendingInstallState.NONE
                && UpdateInstaller.isValidSha256Hex(pendingInstallSha256);
        if (hasPendingInstall) {
            outState.putString(STATE_PENDING_INSTALL_STATE, pendingInstallState.name());
            outState.putString(STATE_PENDING_INSTALL_NAME, pendingInstallFile.getName());
            outState.putString(STATE_PENDING_INSTALL_SHA256, pendingInstallSha256);
            outState.putString(STATE_PENDING_INSTALL_RELEASE_URL, pendingInstallReleaseUrl);
        }
        if (hasPendingInstall || awaitingInstallerReturn) {
            saveAttemptToBundle(outState, activeAttempt);
        }
        if (awaitingInstallerReturn) {
            outState.putBoolean(STATE_AWAITING_INSTALLER_RETURN, true);
            outState.putLong(STATE_INSTALLER_HANDOFF_ELAPSED_MS, installerHandoffElapsedMs);
            outState.putInt(STATE_INSTALLER_HANDOFF_ORIGIN_VERSION_CODE, installerHandoffOriginVersionCode);
            outState.putString(STATE_INSTALLER_HANDOFF_ORIGIN_VERSION_NAME, installerHandoffOriginVersionName);
        }
    }

    void onDestroy() {
        cancelActiveDownload(false);
        cancelActiveReverify();
        UpdateRuntime.setInstallFlowOwnerActive(this, false);
        dismissDialog(activeUpdateDialog);
        activeUpdateDialog = null;
        dismissDialog(activeDownloadDialog);
        activeDownloadDialog = null;
        dismissDialog(activeInstallPermissionDialog);
        activeInstallPermissionDialog = null;
        dismissDialog(activeDownloadErrorDialog);
        activeDownloadErrorDialog = null;
        dismissDialog(activeInstallErrorDialog);
        activeInstallErrorDialog = null;
        notifyDialogsChanged();
        downloadWorker.shutdownNow();
    }

    boolean hasActiveDialogOrWork() {
        return downloadingUpdate
                || pendingInstallState != PendingInstallState.NONE
                || isShowing(activeUpdateDialog)
                || isShowing(activeDownloadDialog)
                || isShowing(activeInstallPermissionDialog)
                || isShowing(activeDownloadErrorDialog)
                || isShowing(activeInstallErrorDialog);
    }

    void dismissAutoUpdateDialogIfShowing() {
        if (activeUpdateDialogIsAutoPrompt && isShowing(activeUpdateDialog)) {
            dismissDialog(activeUpdateDialog);
            activeUpdateDialog = null;
            activeUpdateDialogIsAutoPrompt = false;
            notifyDialogsChanged();
        }
    }

    void showUpdateDialog(UpdateChecker.ReleaseInfo release, boolean autoPrompt) {
        if (release == null || activity.isFinishing() || activity.isDestroyed()) return;
        dismissDialog(activeUpdateDialog);
        activeUpdateDialog = null;
        activeUpdateDialogIsAutoPrompt = false;

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity);
        Context dialogContext = builder.getContext();

        SpannableStringBuilder body = new SpannableStringBuilder();
        int variantColor = MaterialColors.getColor(
                dialogContext, com.google.android.material.R.attr.colorOnSurfaceVariant,
                dialogContext.getColor(R.color.md_on_surface_variant));

        int metaStart = body.length();
        body.append(activity.getString(R.string.about_update_dialog_versions,
                BuildConfig.VERSION_NAME, release.tagName));
        if (release.apkSizeBytes > 0L) {
            body.append('\n');
            body.append(activity.getString(R.string.about_update_dialog_apk_size,
                    Formatter.formatShortFileSize(activity, release.apkSizeBytes)));
        }
        body.setSpan(new ForegroundColorSpan(variantColor), metaStart, body.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        body.append('\n');
        int spacerStart = body.length();
        body.append('\n');
        body.setSpan(new RelativeSizeSpan(0.55f), spacerStart, body.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        String rawNotes = release.notes != null ? release.notes.trim() : "";
        if (!rawNotes.isEmpty()) {
            CharSequence formattedNotes = ReleaseNotesMarkdown.render(dialogContext, rawNotes,
                    host::openExternalUrl);
            if (formattedNotes.length() > 0) {
                body.append(formattedNotes);
            } else {
                body.append(activity.getString(R.string.about_update_no_notes));
            }
        } else {
            body.append(activity.getString(R.string.about_update_no_notes));
        }

        View content = inflateScrollableDialogText(activity.getLayoutInflater(), body);
        TextView notesView = content.findViewById(R.id.dialogScrollText);
        if (notesView != null) {
            attachSelectableLinkTapHandler(notesView);
        }
        final String releasePageUrl = UpdateChecker.isTrustedGitHubRepoUrl(release.releaseUrl)
                ? release.releaseUrl : UpdateChecker.RELEASES_URL;

        int negativeLabel = autoPrompt ? R.string.update_later_action : R.string.cancel_action;
        builder.setTitle(activity.getString(R.string.about_update_dialog_title, release.tagName))
                .setView(content)
                .setNegativeButton(negativeLabel, null);

        if (UpdateInstaller.canDownloadInApp(release)) {
            builder.setPositiveButton(R.string.about_update_download_apk,
                    (d, w) -> startApkDownload(release, autoPrompt, false));
            builder.setNeutralButton(R.string.about_update_open_release,
                    (d, w) -> host.openExternalUrl(releasePageUrl));
        } else {
            builder.setPositiveButton(R.string.about_update_open_release,
                    (d, w) -> host.openExternalUrl(releasePageUrl));
        }

        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> {
            if (activeUpdateDialog == dialog) {
                activeUpdateDialog = null;
                activeUpdateDialogIsAutoPrompt = false;
                notifyDialogsChanged();
            }
        });
        activeUpdateDialog = dialog;
        activeUpdateDialogIsAutoPrompt = autoPrompt;
        notifyDialogsChanged();
        dialog.show();
        ensureDialogButtonsVisible(dialog);
    }

    void startApkDownload(UpdateChecker.ReleaseInfo release) {
        startApkDownload(release, false, false);
    }

    void startApkDownload(UpdateChecker.ReleaseInfo release, boolean autoPrompt, boolean isRetry) {
        if (release == null || activity.isFinishing() || activity.isDestroyed() || downloadWorker.isShutdown()) {
            return;
        }
        final String releasePageUrl = UpdateChecker.isTrustedGitHubRepoUrl(release.releaseUrl)
                ? release.releaseUrl : UpdateChecker.RELEASES_URL;
        if (!UpdateInstaller.canDownloadInApp(release)) {
            host.openExternalUrl(releasePageUrl);
            return;
        }
        if (downloadingUpdate) return;
        clearInstallerReturnTracking();
        AnalyticsRuntime.recordUpdateInstallStart(
                activity, release, host.analyticsSurface(), autoPrompt, isRetry, canInstallPackages());
        cancelActiveReverify();
        clearPendingInstall(true);
        final InstallAttemptContext attempt = new InstallAttemptContext(
                release.tagName,
                release.fromFallbackPage,
                host.analyticsSurface(),
                autoPrompt,
                isRetry,
                false,
                0);
        activeAttempt = attempt;
        downloadingUpdate = true;
        dismissDialog(activeDownloadErrorDialog);
        activeDownloadErrorDialog = null;
        dismissDialog(activeInstallErrorDialog);
        activeInstallErrorDialog = null;
        dismissDialog(activeInstallPermissionDialog);
        activeInstallPermissionDialog = null;

        final int generation = ++downloadRequestGen;
        final UpdateInstaller.CancelHandle cancelHandle = new UpdateInstaller.CancelHandle();
        activeDownloadCancel = cancelHandle;

        View content = activity.getLayoutInflater().inflate(R.layout.dialog_update_download, null);
        TextView statusView = content.findViewById(R.id.updateDownloadStatus);
        LinearProgressIndicator progressView = content.findViewById(R.id.updateDownloadProgress);
        statusView.setText(R.string.about_update_downloading);
        progressView.setIndeterminate(true);

        dismissDialog(activeDownloadDialog);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.about_update_downloading_title, release.tagName))
                .setView(content)
                .setCancelable(false)
                .setNegativeButton(R.string.cancel_action, (d, w) -> cancelActiveDownload(true))
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d -> {
            if (activeDownloadDialog == dialog) {
                activeDownloadDialog = null;
                notifyDialogsChanged();
            }
        });
        activeDownloadDialog = dialog;
        notifyDialogsChanged();
        dialog.show();

        final Context app = activity.getApplicationContext();
        final AboutActivity.UpdateDownloader downloader = host.downloader();
        UpdateInstaller.ProgressListener progressListener = new UpdateInstaller.ProgressListener() {
            @Override
            public void onProgress(long downloadedBytes, long totalBytes) {
                activity.runOnUiThread(() -> {
                    if (generation != downloadRequestGen || activity.isFinishing() || activity.isDestroyed()
                            || activeDownloadDialog != dialog) return;
                    if (totalBytes > 0L) {
                        int percent = (int) Math.min(100L, (downloadedBytes * 100L) / totalBytes);
                        if (progressView.isIndeterminate()) {
                            progressView.setIndeterminate(false);
                            progressView.setMax(100);
                        }
                        progressView.setProgressCompat(percent, false);
                        statusView.setText(activity.getString(R.string.about_update_downloading_progress,
                                percent,
                                Formatter.formatShortFileSize(activity, downloadedBytes),
                                Formatter.formatShortFileSize(activity, totalBytes)));
                    } else if (downloadedBytes > 0L) {
                        statusView.setText(activity.getString(R.string.about_update_downloading_bytes,
                                Formatter.formatShortFileSize(activity, downloadedBytes)));
                    }
                });
            }

            @Override
            public void onVerifying() {
                activity.runOnUiThread(() -> {
                    if (generation != downloadRequestGen || activity.isFinishing() || activity.isDestroyed()
                            || activeDownloadDialog != dialog) return;
                    progressView.setIndeterminate(true);
                    statusView.setText(R.string.about_update_verifying);
                });
            }
        };

        activeDownloadTask = downloadWorker.submit(() -> {
            UpdateInstaller.DownloadResult result =
                    downloader.download(app, release, progressListener, cancelHandle);
            activity.runOnUiThread(() -> {
                if (generation != downloadRequestGen) {
                    if (result != null && result.apkFile != null) {
                        UpdateInstaller.releaseAndDeleteFile(result.apkFile);
                    }
                    return;
                }
                downloadingUpdate = false;
                activeDownloadTask = null;
                activeDownloadCancel = null;
                if (activeDownloadDialog == dialog) {
                    dismissDialog(dialog);
                    activeDownloadDialog = null;
                    notifyDialogsChanged();
                }
                if (activity.isFinishing() || activity.isDestroyed()) {
                    if (result != null && result.apkFile != null) {
                        UpdateInstaller.releaseAndDeleteFile(result.apkFile);
                    }
                    return;
                }
                if (result == null) {
                    recordInstallResult("download", "download_failed", attempt);
                    if (activeAttempt == attempt) activeAttempt = null;
                    showDownloadFailedDialog(release, UpdateInstaller.DownloadStatus.DOWNLOAD_FAILED,
                            attempt.autoPrompt);
                    return;
                }
                switch (result.status) {
                    case SUCCESS:
                        handleVerifiedApkReady(result.apkFile, release.apkSha256, releasePageUrl);
                        break;
                    case CANCELLED:
                        recordInstallResult("download", "download_cancelled", attempt);
                        if (activeAttempt == attempt) activeAttempt = null;
                        if (result.apkFile != null) {
                            UpdateInstaller.releaseAndDeleteFile(result.apkFile);
                        }
                        break;
                    case OFFLINE:
                        recordInstallResult("download", "offline", attempt);
                        if (activeAttempt == attempt) activeAttempt = null;
                        showDownloadFailedDialog(release, result.status, attempt.autoPrompt);
                        break;
                    case VERIFY_FAILED:
                        recordInstallResult("download", "verify_failed", attempt);
                        if (activeAttempt == attempt) activeAttempt = null;
                        showDownloadFailedDialog(release, result.status, attempt.autoPrompt);
                        break;
                    case DOWNLOAD_FAILED:
                    default:
                        recordInstallResult("download", "download_failed", attempt);
                        if (activeAttempt == attempt) activeAttempt = null;
                        showDownloadFailedDialog(release, result.status, attempt.autoPrompt);
                        break;
                }
            });
        });
    }

    private void cancelActiveDownload(boolean byUser) {
        boolean wasDownloading = downloadingUpdate;
        InstallAttemptContext attempt = activeAttempt;
        downloadRequestGen++;
        downloadingUpdate = false;
        if (activeDownloadCancel != null) {
            activeDownloadCancel.cancel();
            activeDownloadCancel = null;
        }
        if (activeDownloadTask != null) {
            activeDownloadTask.cancel(true);
            activeDownloadTask = null;
        }
        dismissDialog(activeDownloadDialog);
        activeDownloadDialog = null;
        notifyDialogsChanged();
        if (wasDownloading) {
            recordInstallResult(
                    "download",
                    byUser ? "download_cancelled" : "download_aborted_stop",
                    attempt);
            if (activeAttempt == attempt) {
                activeAttempt = null;
            }
        }
    }

    private void cancelActiveReverify() {
        verifyRequestGen++;
        if (activeVerifyTask != null) {
            activeVerifyTask.cancel(true);
            activeVerifyTask = null;
        }
    }

    private void clearPendingInstall(boolean deleteFile) {
        File toCleanup = pendingInstallFile;
        pendingInstallFile = null;
        pendingInstallSha256 = null;
        pendingInstallReleaseUrl = null;
        pendingInstallNeedsReverify = false;
        pendingInstallState = PendingInstallState.NONE;
        if (!awaitingInstallerPause && !awaitingInstallerReturn) {
            activeAttempt = null;
        }
        syncOutboundInstallFlowFlag();
        if (deleteFile && toCleanup != null) {
            UpdateInstaller.releaseAndDeleteFile(toCleanup);
        }
    }

    private void showDownloadFailedDialog(
            UpdateChecker.ReleaseInfo release,
            UpdateInstaller.DownloadStatus status,
            boolean autoPrompt) {
        if (release == null || !resumed || activity.isFinishing() || activity.isDestroyed()) return;
        dismissDialog(activeDownloadErrorDialog);
        int messageRes = status == UpdateInstaller.DownloadStatus.OFFLINE
                ? R.string.about_update_offline
                : status == UpdateInstaller.DownloadStatus.VERIFY_FAILED
                ? R.string.about_update_verify_failed
                : R.string.about_update_download_failed;
        String releasePageUrl = UpdateChecker.isTrustedGitHubRepoUrl(release.releaseUrl)
                ? release.releaseUrl : UpdateChecker.RELEASES_URL;
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.about_update_download_failed_title)
                .setMessage(messageRes)
                .setPositiveButton(R.string.about_update_retry,
                        (d, w) -> startApkDownload(release, autoPrompt, true))
                .setNeutralButton(R.string.about_update_open_release,
                        (d, w) -> host.openExternalUrl(releasePageUrl))
                .setNegativeButton(R.string.about_close_action, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (activeDownloadErrorDialog == dialog) {
                activeDownloadErrorDialog = null;
                notifyDialogsChanged();
            }
        });
        activeDownloadErrorDialog = dialog;
        notifyDialogsChanged();
        dialog.show();
        ensureDialogButtonsVisible(dialog);
    }

    private boolean canInstallPackages() {
        return AboutActivity.canRequestInstallsOverrideForTest != null
                ? AboutActivity.canRequestInstallsOverrideForTest
                : UpdateInstaller.canRequestPackageInstalls(activity);
    }

    private void handleVerifiedApkReady(File apkFile, String expectedSha256, String releasePageUrl) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            UpdateInstaller.releaseAndDeleteFile(apkFile);
            return;
        }
        String safeReleaseUrl = UpdateChecker.isTrustedGitHubRepoUrl(releasePageUrl)
                ? releasePageUrl : UpdateChecker.RELEASES_URL;
        if (apkFile == null || !apkFile.isFile() || !UpdateInstaller.isValidSha256Hex(expectedSha256)) {
            recordInstallResult("installer", "installer_launch_failed", activeAttempt);
            activeAttempt = null;
            UpdateInstaller.releaseAndDeleteFile(apkFile);
            showInstallFailedDialog(null, null, safeReleaseUrl);
            return;
        }
        UpdateInstaller.protectFile(apkFile);
        pendingInstallFile = apkFile;
        pendingInstallSha256 = expectedSha256;
        pendingInstallReleaseUrl = safeReleaseUrl;
        pendingInstallNeedsReverify = false;

        if (!canInstallPackages()) {
            if (activeAttempt != null) {
                activeAttempt.permissionPrompted = true;
            }
            pendingInstallState = PendingInstallState.NEEDS_PERMISSION;
            syncOutboundInstallFlowFlag();
            if (resumed) {
                showInstallPermissionDialog();
            }
            return;
        }
        pendingInstallState = PendingInstallState.READY_TO_LAUNCH;
        syncOutboundInstallFlowFlag();
        if (!resumed) {
            return;
        }
        launchSystemInstaller(apkFile, expectedSha256, safeReleaseUrl);
    }

    private void launchSystemInstaller(File apkFile, String expectedSha256, String releasePageUrl) {
        if (!resumed || activity.isFinishing() || activity.isDestroyed()) {
            if (apkFile != null && apkFile.isFile() && UpdateInstaller.isValidSha256Hex(expectedSha256)) {
                pendingInstallFile = apkFile;
                pendingInstallSha256 = expectedSha256;
                pendingInstallReleaseUrl = releasePageUrl;
                pendingInstallState = PendingInstallState.READY_TO_LAUNCH;
                syncOutboundInstallFlowFlag();
            }
            return;
        }
        String safeReleaseUrl = UpdateChecker.isTrustedGitHubRepoUrl(releasePageUrl)
                ? releasePageUrl : UpdateChecker.RELEASES_URL;
        if (apkFile == null || !apkFile.isFile()) {
            recordInstallResult("installer", "installer_launch_failed", activeAttempt);
            clearPendingInstall(false);
            showInstallFailedDialog(null, null, safeReleaseUrl);
            return;
        }
        Intent installIntent;
        try {
            installIntent = host.installerResolver().resolve(activity, apkFile);
        } catch (RuntimeException ignored) {
            installIntent = null;
        }
        if (installIntent == null) {
            recordInstallResult("installer", "installer_launch_failed", activeAttempt);
            pendingInstallState = PendingInstallState.READY_TO_LAUNCH;
            syncOutboundInstallFlowFlag();
            showInstallFailedDialog(apkFile, expectedSha256, safeReleaseUrl);
            return;
        }
        try {
            activity.startActivity(installIntent);
            InstallAttemptContext handoffAttempt = activeAttempt;
            UpdateRuntime.notifyInstallerHandoff();
            // Release active protection and stamp handoff time so the APK expires after the grace window.
            UpdateInstaller.markHandedOffToInstaller(apkFile);
            recordInstallResult("installer", "installer_handoff", handoffAttempt);
            awaitingInstallerPause = true;
            awaitingInstallerReturn = false;
            installerHandoffElapsedMs = SystemClock.elapsedRealtime();
            installerHandoffOriginVersionCode = BuildConfig.VERSION_CODE;
            installerHandoffOriginVersionName = BuildConfig.VERSION_NAME;
            clearPendingInstall(false);
        } catch (RuntimeException ignored) {
            recordInstallResult("installer", "installer_launch_failed", activeAttempt);
            pendingInstallState = PendingInstallState.READY_TO_LAUNCH;
            syncOutboundInstallFlowFlag();
            showInstallFailedDialog(apkFile, expectedSha256, safeReleaseUrl);
        }
    }

    private void showInstallFailedDialog(File apkFile, String expectedSha256, String releasePageUrl) {
        if (!resumed || activity.isFinishing() || activity.isDestroyed()) return;
        dismissDialog(activeInstallErrorDialog);
        String safeReleaseUrl = UpdateChecker.isTrustedGitHubRepoUrl(releasePageUrl)
                ? releasePageUrl : UpdateChecker.RELEASES_URL;
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.about_update_install_failed_title)
                .setMessage(R.string.about_update_install_failed)
                .setNeutralButton(R.string.about_update_open_release, (d, w) -> {
                    clearPendingInstall(true);
                    host.openExternalUrl(safeReleaseUrl);
                })
                .setNegativeButton(R.string.about_close_action, (d, w) -> clearPendingInstall(true))
                .setOnCancelListener(d -> clearPendingInstall(true));
        if (apkFile != null && apkFile.isFile() && UpdateInstaller.isValidSha256Hex(expectedSha256)) {
            builder.setPositiveButton(R.string.about_update_retry, (d, w) -> {
                if (activeAttempt != null) {
                    activeAttempt.isRetry = true;
                }
                launchSystemInstaller(apkFile, expectedSha256, safeReleaseUrl);
            });
        }
        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> {
            if (activeInstallErrorDialog == dialog) {
                activeInstallErrorDialog = null;
                notifyDialogsChanged();
            }
        });
        activeInstallErrorDialog = dialog;
        notifyDialogsChanged();
        dialog.show();
        ensureDialogButtonsVisible(dialog);
    }

    private void showInstallPermissionDialog() {
        if (!resumed || activity.isFinishing() || activity.isDestroyed()) return;
        dismissDialog(activeInstallPermissionDialog);
        final String releasePageUrl = UpdateChecker.isTrustedGitHubRepoUrl(pendingInstallReleaseUrl)
                ? pendingInstallReleaseUrl : UpdateChecker.RELEASES_URL;
        final boolean[] resolved = {false};
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.about_update_install_permission_title)
                .setMessage(R.string.about_update_install_permission_message)
                .setPositiveButton(R.string.about_update_open_install_settings, (d, w) -> {
                    resolved[0] = true;
                    if (activeAttempt != null) {
                        activeAttempt.permissionPrompted = true;
                        if (activeAttempt.settingsRoundTrips > 0) {
                            activeAttempt.isRetry = true;
                        }
                        activeAttempt.settingsRoundTrips++;
                    }
                    Intent settingsIntent = UpdateInstaller.buildUnknownSourcesSettingsIntent(activity);
                    if (settingsIntent == null) {
                        launchSystemInstaller(pendingInstallFile, pendingInstallSha256, releasePageUrl);
                        return;
                    }
                    pendingInstallState = PendingInstallState.WAITING_SETTINGS;
                    syncOutboundInstallFlowFlag();
                    try {
                        activity.startActivity(settingsIntent);
                        UpdateRuntime.notifyOutboundNavigation();
                    } catch (RuntimeException ignored) {
                        recordInstallResult("permission", "permission_settings_failed", activeAttempt);
                        pendingInstallState = PendingInstallState.NEEDS_PERMISSION;
                        syncOutboundInstallFlowFlag();
                        showInstallFailedDialog(pendingInstallFile, pendingInstallSha256, releasePageUrl);
                    }
                })
                .setNeutralButton(R.string.about_update_open_release, (d, w) -> {
                    if (!resolved[0]) {
                        resolved[0] = true;
                        recordInstallResult("permission", "permission_open_release", activeAttempt);
                    }
                    clearPendingInstall(true);
                    host.openExternalUrl(releasePageUrl);
                })
                .setNegativeButton(R.string.cancel_action, (d, w) -> {
                    if (!resolved[0]) {
                        resolved[0] = true;
                        recordInstallResult("permission", "permission_cancelled", activeAttempt);
                    }
                    clearPendingInstall(true);
                })
                .setOnCancelListener(d -> {
                    if (!resolved[0]) {
                        resolved[0] = true;
                        recordInstallResult("permission", "permission_cancelled", activeAttempt);
                    }
                    clearPendingInstall(true);
                })
                .create();
        dialog.setOnDismissListener(d -> {
            if (activeInstallPermissionDialog == dialog) {
                activeInstallPermissionDialog = null;
                notifyDialogsChanged();
            }
        });
        activeInstallPermissionDialog = dialog;
        notifyDialogsChanged();
        dialog.show();
        ensureDialogButtonsVisible(dialog);
    }

    private void maybeContinuePendingInstall() {
        if (pendingInstallState == PendingInstallState.NONE || pendingInstallFile == null) return;
        File candidate = pendingInstallFile;
        String expectedSha = pendingInstallSha256;
        String releasePageUrl = pendingInstallReleaseUrl != null
                ? pendingInstallReleaseUrl : UpdateChecker.RELEASES_URL;
        if (!candidate.isFile() || !UpdateInstaller.isValidSha256Hex(expectedSha)) {
            recordInstallResult("installer", "installer_launch_failed", activeAttempt);
            clearPendingInstall(true);
            return;
        }
        if (!canInstallPackages()) {
            boolean returnedFromSettings = pendingInstallState == PendingInstallState.WAITING_SETTINGS;
            if (activeAttempt != null) {
                activeAttempt.permissionPrompted = true;
            }
            if (returnedFromSettings) {
                recordInstallResult("permission", "permission_not_granted", activeAttempt);
            }
            pendingInstallState = PendingInstallState.NEEDS_PERMISSION;
            syncOutboundInstallFlowFlag();
            if (activeInstallPermissionDialog == null || !activeInstallPermissionDialog.isShowing()) {
                showInstallPermissionDialog();
            }
            return;
        }
        dismissDialog(activeInstallPermissionDialog);
        activeInstallPermissionDialog = null;
        notifyDialogsChanged();
        if (!pendingInstallNeedsReverify && pendingInstallState != PendingInstallState.REVERIFYING) {
            launchSystemInstaller(candidate, expectedSha, releasePageUrl);
            return;
        }
        startPendingReverify(candidate, expectedSha, releasePageUrl);
    }

    private void startPendingReverify(File candidate, String expectedSha, String releasePageUrl) {
        if (downloadWorker.isShutdown() || activity.isFinishing() || activity.isDestroyed()) return;
        cancelActiveReverify();
        pendingInstallState = PendingInstallState.REVERIFYING;
        syncOutboundInstallFlowFlag();
        final int generation = ++verifyRequestGen;
        final Context app = activity.getApplicationContext();
        final AboutActivity.UpdateVerifier verifier = host.verifier();
        activeVerifyTask = downloadWorker.submit(() -> {
            boolean valid = verifier.verify(app, candidate, expectedSha);
            activity.runOnUiThread(() -> {
                if (generation != verifyRequestGen || activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                activeVerifyTask = null;
                if (valid) {
                    pendingInstallNeedsReverify = false;
                    if (!resumed) {
                        pendingInstallState = PendingInstallState.READY_TO_LAUNCH;
                        syncOutboundInstallFlowFlag();
                        return;
                    }
                    launchSystemInstaller(candidate, expectedSha, releasePageUrl);
                } else {
                    recordInstallResult("reverify", "verify_failed", activeAttempt);
                    clearPendingInstall(true);
                    host.showMessage(activity.getString(R.string.about_update_verify_failed), VigilToast.Tone.ERROR);
                }
            });
        });
    }

    private void restorePendingInstall(Bundle state) {
        if (state == null || !state.containsKey(STATE_PENDING_INSTALL_STATE)) return;
        String rawState = state.getString(STATE_PENDING_INSTALL_STATE);
        PendingInstallState restoredState;
        try {
            restoredState = rawState == null
                    ? PendingInstallState.NONE : PendingInstallState.valueOf(rawState);
        } catch (IllegalArgumentException e) {
            return;
        }
        if (restoredState == PendingInstallState.NONE) return;
        String fileName = state.getString(STATE_PENDING_INSTALL_NAME);
        String sha256 = state.getString(STATE_PENDING_INSTALL_SHA256);
        String releaseUrl = state.getString(STATE_PENDING_INSTALL_RELEASE_URL, UpdateChecker.RELEASES_URL);
        if (fileName == null || fileName.isEmpty() || fileName.contains("/") || fileName.contains("\\")
                || fileName.contains("..") || !UpdateInstaller.isValidSha256Hex(sha256)) {
            return;
        }
        File dir = UpdateInstaller.updatesDir(activity);
        File candidate = new File(dir, fileName);
        try {
            File canonicalDir = dir.getCanonicalFile();
            File canonicalCandidate = candidate.getCanonicalFile();
            if (!canonicalDir.equals(canonicalCandidate.getParentFile()) || !canonicalCandidate.isFile()) {
                return;
            }
            UpdateInstaller.protectFile(canonicalCandidate);
            pendingInstallFile = canonicalCandidate;
            pendingInstallSha256 = sha256.trim().toLowerCase(Locale.ROOT);
            pendingInstallReleaseUrl = UpdateChecker.isTrustedGitHubRepoUrl(releaseUrl)
                    ? releaseUrl : UpdateChecker.RELEASES_URL;
            pendingInstallNeedsReverify = true;
            pendingInstallState = restoredState;
        } catch (IOException ignored) { }
    }

    private void restoreInstallAnalyticsState(Bundle state) {
        if (state == null) return;
        InstallAttemptContext restoredAttempt = restoreAttemptFromBundle(state);
        boolean restoredAwaitingReturn = state.getBoolean(STATE_AWAITING_INSTALLER_RETURN, false);
        long handoffElapsed = state.getLong(STATE_INSTALLER_HANDOFF_ELAPSED_MS, 0L);
        int originVersion = state.getInt(STATE_INSTALLER_HANDOFF_ORIGIN_VERSION_CODE, 0);
        String originVersionName = state.getString(STATE_INSTALLER_HANDOFF_ORIGIN_VERSION_NAME);
        long nowElapsed = SystemClock.elapsedRealtime();
        boolean validReturnWindow = restoredAwaitingReturn
                && originVersion == BuildConfig.VERSION_CODE
                && BuildConfig.VERSION_NAME.equals(originVersionName)
                && handoffElapsed > 0L
                && nowElapsed >= handoffElapsed
                && nowElapsed - handoffElapsed < UpdateRuntime.INSTALLER_HANDOFF_GRACE_MS;
        if (validReturnWindow) {
            awaitingInstallerPause = false;
            awaitingInstallerReturn = true;
            installerHandoffElapsedMs = handoffElapsed;
            installerHandoffOriginVersionCode = originVersion;
            installerHandoffOriginVersionName = originVersionName;
            activeAttempt = restoredAttempt;
        } else if (pendingInstallState != PendingInstallState.NONE) {
            activeAttempt = restoredAttempt;
        }
    }

    private void maybeRecordInstallerReturnOnResume() {
        if (!awaitingInstallerReturn) return;
        InstallAttemptContext returnedAttempt = activeAttempt;
        long handoffElapsed = installerHandoffElapsedMs;
        int originVersion = installerHandoffOriginVersionCode;
        String originVersionName = installerHandoffOriginVersionName;
        clearInstallerReturnTracking();
        if (pendingInstallState == PendingInstallState.NONE && !downloadingUpdate) {
            activeAttempt = null;
        }
        long nowElapsed = SystemClock.elapsedRealtime();
        if (originVersion == BuildConfig.VERSION_CODE
                && BuildConfig.VERSION_NAME.equals(originVersionName)
                && handoffElapsed > 0L
                && nowElapsed >= handoffElapsed
                && nowElapsed - handoffElapsed < UpdateRuntime.INSTALLER_HANDOFF_GRACE_MS) {
            recordInstallResult("installer", "installer_returned", returnedAttempt);
        }
    }

    private void clearInstallerReturnTracking() {
        awaitingInstallerPause = false;
        awaitingInstallerReturn = false;
        installerHandoffElapsedMs = 0L;
        installerHandoffOriginVersionCode = 0;
        installerHandoffOriginVersionName = null;
    }

    private void recordInstallResult(String stage, String outcome, InstallAttemptContext ctx) {
        if (ctx != null) {
            AnalyticsRuntime.recordUpdateInstallResult(
                    activity,
                    stage,
                    outcome,
                    ctx.targetVersion,
                    ctx.fromFallback,
                    ctx.surface,
                    ctx.autoPrompt,
                    ctx.isRetry,
                    ctx.permissionPrompted);
        } else {
            AnalyticsRuntime.recordUpdateInstallResult(
                    activity,
                    stage,
                    outcome,
                    null,
                    false,
                    host.analyticsSurface(),
                    false,
                    false,
                    false);
        }
    }

    private static void saveAttemptToBundle(Bundle outState, InstallAttemptContext ctx) {
        if (outState == null || ctx == null) return;
        outState.putString(STATE_ATTEMPT_TARGET_VERSION, ctx.targetVersion);
        outState.putBoolean(STATE_ATTEMPT_FROM_FALLBACK, ctx.fromFallback);
        outState.putString(STATE_ATTEMPT_SURFACE, ctx.surface);
        outState.putBoolean(STATE_ATTEMPT_AUTO_PROMPT, ctx.autoPrompt);
        outState.putBoolean(STATE_ATTEMPT_IS_RETRY, ctx.isRetry);
        outState.putBoolean(STATE_ATTEMPT_PERMISSION_PROMPTED, ctx.permissionPrompted);
        outState.putInt(STATE_ATTEMPT_SETTINGS_ROUND_TRIPS, ctx.settingsRoundTrips);
    }

    private InstallAttemptContext restoreAttemptFromBundle(Bundle state) {
        if (state == null || !state.containsKey(STATE_ATTEMPT_SURFACE)) return null;
        return new InstallAttemptContext(
                state.getString(STATE_ATTEMPT_TARGET_VERSION),
                state.getBoolean(STATE_ATTEMPT_FROM_FALLBACK, false),
                state.getString(STATE_ATTEMPT_SURFACE, host.analyticsSurface()),
                state.getBoolean(STATE_ATTEMPT_AUTO_PROMPT, false),
                state.getBoolean(STATE_ATTEMPT_IS_RETRY, false),
                state.getBoolean(STATE_ATTEMPT_PERMISSION_PROMPTED, false),
                state.getInt(STATE_ATTEMPT_SETTINGS_ROUND_TRIPS, 0));
    }

    private void syncOutboundInstallFlowFlag() {
        UpdateRuntime.setInstallFlowOwnerActive(this, pendingInstallState != PendingInstallState.NONE);
    }

    private void notifyDialogsChanged() {
        host.onDialogsChanged(this);
    }

    private static boolean isShowing(AlertDialog dialog) {
        return dialog != null && dialog.isShowing();
    }

    private static void dismissDialog(AlertDialog dialog) {
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            if (dialog.isShowing()) {
                dialog.dismiss();
            }
        }
    }

    static View inflateScrollableDialogText(LayoutInflater inflater, CharSequence text) {
        View view = inflater.inflate(R.layout.dialog_scrollable_text, null);
        TextView textView = view.findViewById(R.id.dialogScrollText);
        textView.setText(text);
        return view;
    }

    /**
     * Handles single-tap ClickableSpan invocations without replacing the TextView's selection
     * MovementMethod, so users can both tap Markdown links and long-press to copy SHA-256 hashes.
     */
    @SuppressLint("ClickableViewAccessibility")
    static void attachSelectableLinkTapHandler(TextView textView) {
        final int touchSlop = ViewConfiguration.get(textView.getContext()).getScaledTouchSlop();
        final float[] downPos = new float[2];
        final boolean[] trackingTap = {false};
        textView.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downPos[0] = event.getX();
                downPos[1] = event.getY();
                trackingTap[0] = true;
                return false;
            }
            if (action == MotionEvent.ACTION_MOVE && trackingTap[0]) {
                if (Math.hypot(event.getX() - downPos[0], event.getY() - downPos[1]) > touchSlop) {
                    trackingTap[0] = false;
                }
                return false;
            }
            if (action == MotionEvent.ACTION_CANCEL) {
                trackingTap[0] = false;
                return false;
            }
            if (action == MotionEvent.ACTION_UP && trackingTap[0]) {
                trackingTap[0] = false;
                if (textView.hasSelection()) return false;
                CharSequence text = textView.getText();
                Layout layout = textView.getLayout();
                if (!(text instanceof Spanned) || layout == null) return false;
                int x = (int) event.getX() - textView.getTotalPaddingLeft() + textView.getScrollX();
                int y = (int) event.getY() - textView.getTotalPaddingTop() + textView.getScrollY();
                if (y < 0 || y >= layout.getHeight()) return false;
                int line = layout.getLineForVertical(y);
                if (x < layout.getLineLeft(line) || x > layout.getLineRight(line)) return false;
                int offset = layout.getOffsetForHorizontal(line, x);
                ClickableSpan[] spans = ((Spanned) text).getSpans(offset, offset, ClickableSpan.class);
                if (spans.length > 0) {
                    spans[0].onClick(textView);
                    return true;
                }
            }
            return false;
        });
    }

    /**
     * Prevents AlertDialogLayout from starving stacked multi-button panels when custom scrollable
     * content consumes the dialog's remaining vertical budget.
     */
    static void ensureDialogButtonsVisible(AlertDialog dialog) {
        if (dialog == null) return;
        Button positive = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (positive == null) return;
        ViewParent barParent = positive.getParent();
        if (!(barParent instanceof View)) return;
        View buttonBar = (View) barParent;
        ViewParent panelParent = buttonBar.getParent();
        if (!(panelParent instanceof ScrollView)) return;
        ScrollView buttonPanel = (ScrollView) panelParent;
        final int baseMinHeight = buttonPanel.getMinimumHeight();
        final int minContentPx = Math.round(88f * buttonPanel.getResources().getDisplayMetrics().density);
        final int[] adjustCount = {0};
        final ViewTreeObserver.OnPreDrawListener preDrawListener = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (!dialog.isShowing() || !buttonPanel.isAttachedToWindow()) {
                    ViewTreeObserver observer = buttonPanel.getViewTreeObserver();
                    if (observer.isAlive()) observer.removeOnPreDrawListener(this);
                    return true;
                }
                int naturalBar = naturalButtonBarHeight(buttonBar);
                int desired = naturalBar + buttonPanel.getPaddingTop() + buttonPanel.getPaddingBottom();
                if (desired <= 0) return true;
                int maxAllowed = computeMaxButtonPanelHeight(buttonPanel, baseMinHeight, minContentPx, desired);
                int targetMin = Math.max(baseMinHeight, Math.min(desired, maxAllowed));
                int currentMin = buttonPanel.getMinimumHeight();
                if (currentMin != targetMin
                        && (buttonPanel.getHeight() < targetMin || currentMin > targetMin)
                        && adjustCount[0] < 3) {
                    adjustCount[0]++;
                    buttonPanel.setMinimumHeight(targetMin);
                    buttonPanel.requestLayout();
                    return false;
                }
                return true;
            }
        };
        buttonPanel.getViewTreeObserver().addOnPreDrawListener(preDrawListener);
        buttonPanel.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) { }

            @Override
            public void onViewDetachedFromWindow(View v) {
                ViewTreeObserver observer = v.getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnPreDrawListener(preDrawListener);
                v.removeOnAttachStateChangeListener(this);
            }
        });
    }

    private static int naturalButtonBarHeight(View buttonBar) {
        if (!(buttonBar instanceof LinearLayout)) {
            return buttonBar.getMeasuredHeight();
        }
        LinearLayout bar = (LinearLayout) buttonBar;
        boolean vertical = bar.getOrientation() == LinearLayout.VERTICAL;
        int childrenHeight = 0;
        for (int i = 0, count = bar.getChildCount(); i < count; i++) {
            View child = bar.getChildAt(i);
            if (child.getVisibility() == View.GONE) continue;
            int childHeight = child.getMeasuredHeight();
            ViewGroup.LayoutParams rawLp = child.getLayoutParams();
            if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) rawLp;
                childHeight += lp.topMargin + lp.bottomMargin;
            }
            if (vertical) {
                childrenHeight += childHeight;
            } else {
                childrenHeight = Math.max(childrenHeight, childHeight);
            }
        }
        if (childrenHeight <= 0) return bar.getMeasuredHeight();
        return childrenHeight + bar.getPaddingTop() + bar.getPaddingBottom();
    }

    private static int computeMaxButtonPanelHeight(
            ScrollView buttonPanel, int baseMinHeight, int minContentPx, int fallback) {
        ViewParent dialogParent = buttonPanel.getParent();
        if (dialogParent instanceof ViewGroup) {
            ViewGroup container = (ViewGroup) dialogParent;
            int available = container.getHeight() - container.getPaddingTop() - container.getPaddingBottom();
            if (available > 0) {
                int topUsed = 0;
                for (int i = 0, count = container.getChildCount(); i < count; i++) {
                    View sibling = container.getChildAt(i);
                    if (sibling == buttonPanel || sibling.getVisibility() == View.GONE) continue;
                    if (sibling.findViewById(R.id.dialogScrollText) != null) continue;
                    topUsed += sibling.getMeasuredHeight();
                }
                int budget = available - topUsed - minContentPx;
                return Math.max(baseMinHeight, budget);
            }
        }
        View root = buttonPanel.getRootView();
        if (root != null && root.getHeight() > 0) {
            return Math.max(baseMinHeight, root.getHeight() - minContentPx);
        }
        return fallback;
    }
}

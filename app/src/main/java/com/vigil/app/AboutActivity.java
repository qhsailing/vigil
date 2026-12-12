package com.vigil.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.LocaleList;
import android.view.View;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Material 3 About screen with GitHub update checks, project links, diagnostics info, and licenses. */
public class AboutActivity extends AppCompatActivity {
    private static final int MAX_ASSET_BYTES = 65536;
    private static final String STATE_UPDATE_STATUS = "update_status";
    private static final String STATE_TAG_NAME = "update_tag_name";
    private static final String STATE_TITLE = "update_title";
    private static final String STATE_NOTES = "update_notes";
    private static final String STATE_RELEASE_URL = "update_release_url";
    private static final String STATE_APK_URL = "update_apk_url";
    private static final String STATE_APK_SIZE = "update_apk_size";
    private static final String STATE_APK_SHA256 = "update_apk_sha256";

    interface UpdateDownloader {
        UpdateInstaller.DownloadResult download(Context app, UpdateChecker.ReleaseInfo release,
                UpdateInstaller.ProgressListener listener, UpdateInstaller.CancelHandle cancelHandle);
    }

    interface UpdateVerifier {
        boolean verify(Context app, File apkFile, String expectedSha256);
    }

    interface InstallerIntentResolver {
        Intent resolve(Context context, File apkFile);
    }

    private boolean checkingUpdate;
    private boolean resumed;
    private boolean awaitingRecreate;
    private int updateRequestGen;
    private UpdateChecker.Result lastUpdateResult;
    private UpdateFlowController updateFlow;
    DiagnosticLogExportController logExport;

    private final UpdateRuntime.Listener updateListener = availableUpdate -> {
        if (isFinishing() || isDestroyed()) return;
        syncWithRuntimeState();
        maybePresentPendingAutoUpdatePrompt();
    };

    UpdateDownloader updateDownloader = UpdateInstaller::downloadAndVerify;
    UpdateVerifier updateVerifier = UpdateInstaller::verifyDownloadedApk;
    InstallerIntentResolver installerIntentResolver = UpdateInstaller::resolveSystemInstallerIntent;
    static Boolean canRequestInstallsOverrideForTest;

    AlertDialog activeUpdateDialog;
    AlertDialog activeDownloadDialog;
    AlertDialog activeInstallPermissionDialog;
    AlertDialog activeDownloadErrorDialog;
    AlertDialog activeInstallErrorDialog;
    AlertDialog activeLicensePickerDialog;
    AlertDialog activeLicenseDialog;
    AlertDialog activePrivacyDialog;

    <T extends View> T ui(int id) {
        return findViewById(id);
    }

    @Override
    protected void onCreate(Bundle state) {
        String mode = ThemeHelper.getMode(this);
        getDelegate().setLocalNightMode(ThemeHelper.MODE_DARK.equals(mode) ? AppCompatDelegate.MODE_NIGHT_YES :
                ThemeHelper.MODE_LIGHT.equals(mode) ? AppCompatDelegate.MODE_NIGHT_NO : AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_about);

        updateFlow = new UpdateFlowController(this, new UpdateFlowController.Host() {
            @Override
            public void showMessage(String message, VigilToast.Tone tone) {
                AboutActivity.this.showMessage(message, tone);
            }

            @Override
            public void openExternalUrl(String url) {
                AboutActivity.this.openUrl(url);
            }

            @Override
            public UpdateDownloader downloader() {
                return updateDownloader;
            }

            @Override
            public UpdateVerifier verifier() {
                return updateVerifier;
            }

            @Override
            public InstallerIntentResolver installerResolver() {
                return installerIntentResolver;
            }

            @Override
            public void onDialogsChanged(UpdateFlowController controller) {
                syncFlowDialogs(controller);
            }

            @Override
            public boolean isInternalRecreateInProgress() {
                return awaitingRecreate;
            }
        });
        updateFlow.onCreate(state);

        logExport = new DiagnosticLogExportController(this, new DiagnosticLogExportController.Host() {
            @Override
            public AnalyticsRuntime.ExportLogSurface analyticsSurface() {
                return AnalyticsRuntime.ExportLogSurface.ABOUT;
            }

            @Override
            public void showMessage(String message, VigilToast.Tone tone) {
                AboutActivity.this.showMessage(message, tone);
            }

            @Override
            public void setExportBusy(boolean busy) {
                View row = ui(R.id.aboutExportLogRow);
                if (row != null) {
                    row.setEnabled(!busy);
                    row.setAlpha(busy ? 0.5f : 1.0f);
                }
            }
        });

        MaterialToolbar toolbar = ui(R.id.aboutToolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        View toolbarContainer = ui(R.id.aboutToolbarContainer);
        final int toolbarLeft = toolbarContainer.getPaddingLeft();
        final int toolbarTop = toolbarContainer.getPaddingTop();
        final int toolbarRight = toolbarContainer.getPaddingRight();
        final int toolbarBottom = toolbarContainer.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(toolbarContainer, (v, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(toolbarLeft + safe.left, toolbarTop + safe.top, toolbarRight + safe.right, toolbarBottom);
            return insets;
        });

        View scroll = ui(R.id.aboutScroll);
        final int scrollLeft = scroll.getPaddingLeft();
        final int scrollTop = scroll.getPaddingTop();
        final int scrollRight = scroll.getPaddingRight();
        final int scrollBottom = scroll.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(scroll, (v, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(scrollLeft + safe.left, scrollTop, scrollRight + safe.right, scrollBottom + safe.bottom);
            return insets;
        });

        TextView versionText = ui(R.id.aboutVersionText);
        versionText.setText(getString(R.string.about_version_format, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));

        ui(R.id.aboutVersionRow).setOnClickListener(v -> {
            boolean copied = copyToClipboard(
                    getString(R.string.app_name),
                    getString(R.string.about_version_copy_value, getString(R.string.app_name),
                            BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                    R.string.about_version_copied);
            AnalyticsRuntime.recordAboutAction(this, "copy_version", copied);
        });

        ui(R.id.checkUpdateBtn).setOnClickListener(v -> startUpdateCheck());
        ui(R.id.viewUpdateDetailsBtn).setOnClickListener(v -> {
            UpdateChecker.ReleaseInfo target = resolveDetailsRelease();
            if (target != null) {
                showUpdateDialog(target);
            }
        });

        ui(R.id.aboutRepoRow).setOnClickListener(v -> openUrl(UpdateChecker.REPO_URL, "open_repo"));
        ui(R.id.aboutReleasesRow).setOnClickListener(v -> openUrl(UpdateChecker.RELEASES_URL, "open_releases"));
        ui(R.id.aboutIssuesRow).setOnClickListener(v -> openUrl(UpdateChecker.ISSUES_URL, "open_issues"));
        ui(R.id.aboutDocsRow).setOnClickListener(
                v -> openUrl(UpdateChecker.docsUrlForLanguage(primaryLanguageTag()), "open_docs"));

        ui(R.id.aboutExportLogRow).setOnClickListener(v -> logExport.startExport());
        ui(R.id.aboutCopyEnvRow).setOnClickListener(v -> {
            boolean copied = copyToClipboard(
                    getString(R.string.about_copy_env_title),
                    UpdateChecker.buildEnvironmentSummary(
                            BuildConfig.VERSION_NAME,
                            BuildConfig.VERSION_CODE,
                            getPackageName(),
                            Build.VERSION.RELEASE,
                            Build.VERSION.SDK_INT,
                            HyperOsVersion.readCurrent(),
                            Build.MANUFACTURER,
                            Build.MODEL,
                            android.os.Process.is64Bit(),
                            DirectGmsAccess.isReady(this),
                            GmsFreezeGuard.formatEnvironmentSummary(this)),
                    R.string.about_env_copied);
            AnalyticsRuntime.recordAboutAction(this, "copy_env", copied);
        });
        ui(R.id.aboutShareRow).setOnClickListener(v -> shareApp());
        ui(R.id.aboutAppInfoRow).setOnClickListener(v -> {
            AnalyticsRuntime.recordSettingsShortcutClick(this, "own_app_info", "about", null, null);
            if (!HyperOsSettings.openApplicationSettings(this, getPackageName())) {
                showMessage(getString(R.string.page_missing), VigilToast.Tone.ERROR);
            }
        });

        ui(R.id.aboutLicenseRow).setOnClickListener(v ->
                showAssetLicenseDialog(R.string.about_license_title, "licenses/FCMGuard-MIT.txt", true));
        ui(R.id.aboutThirdPartyRow).setOnClickListener(v -> showThirdPartyNoticesPicker());
        ui(R.id.aboutUpstreamRow).setOnClickListener(v -> openUrl(UpdateChecker.UPSTREAM_URL, "open_upstream"));
        ui(R.id.aboutPrivacyRow).setOnClickListener(v -> showPrivacyDialog());

        UpdateChecker.Result restored = restoreUpdateResult(state);
        if (restored == null) {
            restored = initialRuntimeUpdateResult();
        }
        renderUpdateResult(restored, false);
    }

    @Override
    public void recreate() {
        awaitingRecreate = true;
        UpdateRuntime.notifyInternalRecreate();
        super.recreate();
    }

    @Override
    protected void onStart() {
        super.onStart();
        UpdateRuntime.addListener(updateListener);
        syncWithRuntimeState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(!ThemeHelper.isDark(this));
        bars.setAppearanceLightNavigationBars(!ThemeHelper.isDark(this));
        updateFlow.onResume();
        logExport.onResume();
        maybePresentPendingAutoUpdatePrompt();
    }

    @Override
    protected void onPause() {
        resumed = false;
        logExport.onPause();
        updateFlow.onPause();
        super.onPause();
    }

    @Override
    protected void onStop() {
        UpdateRuntime.removeListener(updateListener);
        logExport.onStop();
        updateFlow.onStop();
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        if (lastUpdateResult != null) {
            outState.putString(STATE_UPDATE_STATUS, lastUpdateResult.status.name());
            if (lastUpdateResult.release != null) {
                outState.putString(STATE_TAG_NAME, lastUpdateResult.release.tagName);
                outState.putString(STATE_TITLE, lastUpdateResult.release.title);
                outState.putString(STATE_NOTES, lastUpdateResult.release.notes);
                outState.putString(STATE_RELEASE_URL, lastUpdateResult.release.releaseUrl);
                outState.putString(STATE_APK_URL, lastUpdateResult.release.apkDownloadUrl);
                outState.putLong(STATE_APK_SIZE, lastUpdateResult.release.apkSizeBytes);
                outState.putString(STATE_APK_SHA256, lastUpdateResult.release.apkSha256);
            }
        }
        updateFlow.onSaveInstanceState(outState);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onDestroy() {
        updateRequestGen++;
        UpdateRuntime.removeListener(updateListener);
        if (logExport != null) {
            logExport.onDestroy();
        }
        updateFlow.onDestroy();
        dismissDialog(activeLicensePickerDialog);
        activeLicensePickerDialog = null;
        dismissDialog(activeLicenseDialog);
        activeLicenseDialog = null;
        dismissDialog(activePrivacyDialog);
        activePrivacyDialog = null;
        VigilToast.dismissFor(this);
        super.onDestroy();
    }

    private void syncFlowDialogs(UpdateFlowController controller) {
        activeUpdateDialog = controller.activeUpdateDialog;
        activeDownloadDialog = controller.activeDownloadDialog;
        activeInstallPermissionDialog = controller.activeInstallPermissionDialog;
        activeDownloadErrorDialog = controller.activeDownloadErrorDialog;
        activeInstallErrorDialog = controller.activeInstallErrorDialog;
    }

    private void startUpdateCheck() {
        if (checkingUpdate) return;
        checkingUpdate = true;
        final int generation = ++updateRequestGen;
        MaterialButton checkBtn = ui(R.id.checkUpdateBtn);
        checkBtn.setEnabled(false);
        checkBtn.setText(R.string.about_checking_update);
        UpdateRuntime.checkManually(this, (result, sessionId) -> {
            if (generation != updateRequestGen) return;
            checkingUpdate = false;
            if (isFinishing() || isDestroyed()) return;
            renderUpdateResult(result, true);
        });
    }

    void renderUpdateResult(UpdateChecker.Result result, boolean showDialogIfAvailable) {
        lastUpdateResult = result;
        MaterialButton checkBtn = ui(R.id.checkUpdateBtn);
        MaterialButton detailsBtn = ui(R.id.viewUpdateDetailsBtn);
        TextView statusView = ui(R.id.updateStatusText);

        checkBtn.setEnabled(!checkingUpdate);
        checkBtn.setText(checkingUpdate ? R.string.about_checking_update : R.string.about_check_update);

        if (result == null) {
            detailsBtn.setVisibility(View.GONE);
            statusView.setText(R.string.about_update_idle_hint);
            renderLogoUpdateDot();
            return;
        }

        switch (result.status) {
            case UPDATE_AVAILABLE:
                if (result.release != null) {
                    statusView.setText(getString(R.string.about_update_available, result.release.tagName));
                    detailsBtn.setVisibility(View.VISIBLE);
                    if (showDialogIfAvailable && (logExport == null || !logExport.hasActiveDialogOrWork())) {
                        showUpdateDialog(result.release);
                    }
                } else {
                    detailsBtn.setVisibility(View.GONE);
                    statusView.setText(R.string.about_update_failed);
                }
                break;
            case UP_TO_DATE:
                detailsBtn.setVisibility(View.GONE);
                statusView.setText(getString(R.string.about_update_up_to_date, BuildConfig.VERSION_NAME));
                break;
            case AHEAD_OF_LATEST:
                detailsBtn.setVisibility(View.GONE);
                String latestTag = result.release != null ? result.release.tagName : "";
                statusView.setText(getString(R.string.about_update_ahead, BuildConfig.VERSION_NAME, latestTag));
                break;
            case OFFLINE:
                renderTransientFailureStatus(R.string.about_update_offline, detailsBtn, statusView);
                break;
            case RATE_LIMITED:
                renderTransientFailureStatus(R.string.about_update_rate_limited, detailsBtn, statusView);
                break;
            case ERROR:
            default:
                renderTransientFailureStatus(R.string.about_update_failed, detailsBtn, statusView);
                break;
        }
        renderLogoUpdateDot();
    }

    private void syncWithRuntimeState() {
        if (isFinishing() || isDestroyed()) return;
        if (checkingUpdate) {
            renderLogoUpdateDot();
            return;
        }
        UpdateChecker.ReleaseInfo runtimeAvailable = UpdateRuntime.availableUpdate();
        if (runtimeAvailable != null) {
            if (lastUpdateResult == null
                    || lastUpdateResult.status == UpdateChecker.Status.UP_TO_DATE
                    || lastUpdateResult.status == UpdateChecker.Status.AHEAD_OF_LATEST
                    || (lastUpdateResult.status == UpdateChecker.Status.UPDATE_AVAILABLE
                            && !UpdateRuntime.sameRelease(runtimeAvailable, lastUpdateResult.release))) {
                renderUpdateResult(
                        new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, runtimeAvailable),
                        false);
                return;
            }
            if (isTransientFailure(lastUpdateResult.status)) {
                renderUpdateResult(lastUpdateResult, false);
                return;
            }
            renderLogoUpdateDot();
            return;
        }
        UpdateChecker.Result confirmed = UpdateRuntime.lastConfirmedResult();
        if (confirmed != null && confirmed.status != UpdateChecker.Status.UPDATE_AVAILABLE) {
            if (!sameResult(confirmed, lastUpdateResult)) {
                renderUpdateResult(confirmed, false);
                return;
            }
        } else if (lastUpdateResult != null && isTransientFailure(lastUpdateResult.status)) {
            renderUpdateResult(lastUpdateResult, false);
            return;
        }
        renderLogoUpdateDot();
    }

    private static boolean isTransientFailure(UpdateChecker.Status status) {
        return status == UpdateChecker.Status.OFFLINE
                || status == UpdateChecker.Status.RATE_LIMITED
                || status == UpdateChecker.Status.ERROR;
    }

    private static boolean sameResult(UpdateChecker.Result a, UpdateChecker.Result b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.status == b.status && UpdateRuntime.sameRelease(a.release, b.release);
    }

    private void renderTransientFailureStatus(int failureResId, MaterialButton detailsBtn, TextView statusView) {
        UpdateChecker.ReleaseInfo cachedAvailable = UpdateRuntime.availableUpdate();
        if (cachedAvailable != null) {
            detailsBtn.setVisibility(View.VISIBLE);
            statusView.setText(getString(R.string.about_update_available_refresh_failed,
                    cachedAvailable.tagName, getString(failureResId)));
        } else {
            detailsBtn.setVisibility(View.GONE);
            statusView.setText(failureResId);
        }
    }

    private UpdateChecker.Result initialRuntimeUpdateResult() {
        UpdateChecker.ReleaseInfo runtimeAvailable = UpdateRuntime.availableUpdate();
        if (runtimeAvailable != null) {
            return new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, runtimeAvailable);
        }
        return UpdateRuntime.lastConfirmedResult();
    }

    private UpdateChecker.ReleaseInfo resolveDetailsRelease() {
        if (lastUpdateResult != null
                && lastUpdateResult.status == UpdateChecker.Status.UPDATE_AVAILABLE
                && lastUpdateResult.release != null
                && UpdateRuntime.isReleaseNewerThanCurrent(
                        lastUpdateResult.release, UpdateRuntime.currentVersion())) {
            return lastUpdateResult.release;
        }
        return UpdateRuntime.availableUpdate();
    }

    private void maybePresentPendingAutoUpdatePrompt() {
        if (!resumed || awaitingRecreate || isFinishing() || isDestroyed()) {
            return;
        }
        UpdateRuntime.PendingPrompt pending = UpdateRuntime.peekPendingAutoPrompt();
        if (pending == null) {
            return;
        }
        if (!canPresentAutoUpdateDialog()) {
            UpdateRuntime.consumePendingAutoPrompt(pending.sessionId);
            return;
        }
        UpdateRuntime.PendingPrompt claimed = UpdateRuntime.claimPendingAutoPrompt();
        if (claimed != null) {
            updateFlow.showUpdateDialog(claimed.release, true);
        }
    }

    private boolean canPresentAutoUpdateDialog() {
        if (!resumed || awaitingRecreate || isFinishing() || isDestroyed() || checkingUpdate) return false;
        if (updateFlow != null && updateFlow.hasActiveDialogOrWork()) return false;
        if (logExport != null && logExport.hasActiveDialogOrWork()) return false;
        return !isDialogShowing(activeLicensePickerDialog)
                && !isDialogShowing(activeLicenseDialog)
                && !isDialogShowing(activePrivacyDialog);
    }

    private static boolean isDialogShowing(AlertDialog dialog) {
        return dialog != null && dialog.isShowing();
    }

    private void renderLogoUpdateDot() {
        View dot = ui(R.id.aboutLogoUpdateDot);
        if (dot == null) return;
        boolean hasLocalAvailable = lastUpdateResult != null
                && lastUpdateResult.status == UpdateChecker.Status.UPDATE_AVAILABLE
                && lastUpdateResult.release != null
                && UpdateRuntime.isReleaseNewerThanCurrent(
                        lastUpdateResult.release, UpdateRuntime.currentVersion());
        boolean settledUpToDateLocally = lastUpdateResult != null
                && (lastUpdateResult.status == UpdateChecker.Status.UP_TO_DATE
                        || lastUpdateResult.status == UpdateChecker.Status.AHEAD_OF_LATEST);
        boolean showLogoDot = hasLocalAvailable
                || (!settledUpToDateLocally && UpdateRuntime.availableUpdate() != null);
        dot.setVisibility(showLogoDot ? View.VISIBLE : View.GONE);
    }

    void showUpdateDialog(UpdateChecker.ReleaseInfo release) {
        updateFlow.showUpdateDialog(release, false);
    }

    void showUpdateDialog(UpdateChecker.ReleaseInfo release, boolean autoPrompt) {
        updateFlow.showUpdateDialog(release, autoPrompt);
    }

    void startApkDownload(UpdateChecker.ReleaseInfo release) {
        updateFlow.startApkDownload(release);
    }

    private void showThirdPartyNoticesPicker() {
        if (isFinishing() || isDestroyed()) return;
        dismissDialog(activeLicensePickerDialog);
        final int[] itemTitles = {
                R.string.about_license_notice_item,
                R.string.about_license_fcmguard_item,
                R.string.about_license_shizuku_item,
                R.string.about_license_apache_item,
                R.string.about_license_kotlin_item
        };
        final String[] assetPaths = {
                "licenses/NOTICE.txt",
                "licenses/FCMGuard-MIT.txt",
                "licenses/Shizuku-API-MIT.txt",
                "licenses/Apache-2.0.txt",
                "licenses/Kotlin-COPYRIGHT.txt"
        };
        CharSequence[] items = new CharSequence[itemTitles.length];
        for (int i = 0; i < itemTitles.length; i++) {
            items[i] = getString(itemTitles[i]);
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.about_third_party_title)
                .setItems(items, (d, which) -> {
                    if (which >= 0 && which < assetPaths.length) {
                        showAssetLicenseDialog(itemTitles[which], assetPaths[which], false);
                    }
                })
                .setNegativeButton(R.string.about_close_action, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (activeLicensePickerDialog == dialog) activeLicensePickerDialog = null;
        });
        activeLicensePickerDialog = dialog;
        dialog.show();
        AnalyticsRuntime.recordAboutAction(this, "open_licenses", true);
    }

    private void showAssetLicenseDialog(int titleResId, String assetPath, boolean recordAnalytics) {
        if (isFinishing() || isDestroyed()) return;
        dismissDialog(activeLicenseDialog);
        String contentText = readAssetText(assetPath);
        boolean loaded = contentText != null && !contentText.isEmpty();
        if (!loaded) {
            contentText = getString(R.string.about_license_load_failed);
        }
        View content = UpdateFlowController.inflateScrollableDialogText(getLayoutInflater(), contentText);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(titleResId)
                .setView(content)
                .setPositiveButton(R.string.about_close_action, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (activeLicenseDialog == dialog) activeLicenseDialog = null;
        });
        activeLicenseDialog = dialog;
        dialog.show();
        if (recordAnalytics) {
            AnalyticsRuntime.recordAboutAction(this, "open_licenses", loaded);
        }
    }

    private void showPrivacyDialog() {
        if (isFinishing() || isDestroyed()) return;
        dismissDialog(activePrivacyDialog);
        View content = UpdateFlowController.inflateScrollableDialogText(
                getLayoutInflater(), getString(R.string.about_privacy_body));
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.about_privacy_title)
                .setView(content)
                .setPositiveButton(R.string.about_close_action, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (activePrivacyDialog == dialog) activePrivacyDialog = null;
        });
        activePrivacyDialog = dialog;
        dialog.show();
        AnalyticsRuntime.recordAboutAction(this, "open_privacy", true);
    }

    private String readAssetText(String assetPath) {
        try (InputStream input = getAssets().open(assetPath)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int total = 0;
            int count;
            while ((count = input.read(chunk)) != -1) {
                int writable = Math.min(count, MAX_ASSET_BYTES - total);
                if (writable > 0) {
                    buffer.write(chunk, 0, writable);
                    total += writable;
                }
                if (total >= MAX_ASSET_BYTES) break;
            }
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        }
    }

    private UpdateChecker.Result restoreUpdateResult(Bundle state) {
        if (state == null || !state.containsKey(STATE_UPDATE_STATUS)) return null;
        String rawStatus = state.getString(STATE_UPDATE_STATUS);
        if (rawStatus == null) return null;
        UpdateChecker.Status status;
        try {
            status = UpdateChecker.Status.valueOf(rawStatus);
        } catch (IllegalArgumentException e) {
            return null;
        }
        String tagName = state.getString(STATE_TAG_NAME);
        UpdateChecker.ReleaseInfo release = null;
        if (tagName != null && !tagName.trim().isEmpty()) {
            String title = state.getString(STATE_TITLE, tagName);
            String notes = state.getString(STATE_NOTES, "");
            String releaseUrl = state.getString(STATE_RELEASE_URL, UpdateChecker.RELEASES_URL);
            String apkUrl = state.getString(STATE_APK_URL);
            long apkSize = state.getLong(STATE_APK_SIZE, -1L);
            String apkSha256 = state.getString(STATE_APK_SHA256);
            release = new UpdateChecker.ReleaseInfo(tagName, title, notes, releaseUrl, apkUrl, apkSize, apkSha256);
        }
        if ((status == UpdateChecker.Status.UPDATE_AVAILABLE
                || status == UpdateChecker.Status.UP_TO_DATE
                || status == UpdateChecker.Status.AHEAD_OF_LATEST) && release == null) {
            return null;
        }
        if (status == UpdateChecker.Status.UPDATE_AVAILABLE
                && !UpdateRuntime.isReleaseNewerThanCurrent(release, UpdateRuntime.currentVersion())) {
            return null;
        }
        return new UpdateChecker.Result(status, release);
    }

    private String primaryLanguageTag() {
        LocaleList locales = getResources().getConfiguration().getLocales();
        if (locales.isEmpty()) return "";
        Locale primary = locales.get(0);
        return primary == null ? "" : primary.toLanguageTag();
    }

    private boolean copyToClipboard(String label, String text, int feedbackResId) {
        try {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            if (clipboard == null) {
                return false;
            }
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text));
        } catch (RuntimeException ignored) {
            return false;
        }
        showMessage(getString(feedbackResId), VigilToast.Tone.SUCCESS);
        return true;
    }

    private void shareApp() {
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.app_name))
                .putExtra(Intent.EXTRA_TEXT, getString(R.string.about_share_text, UpdateChecker.REPO_URL));
        try {
            startActivity(Intent.createChooser(send, getString(R.string.about_share_title)));
            UpdateRuntime.notifyOutboundNavigation();
            AnalyticsRuntime.recordAboutAction(this, "share_app", true);
        } catch (RuntimeException ignored) {
            AnalyticsRuntime.recordAboutAction(this, "share_app", false);
            showMessage(getString(R.string.page_missing), VigilToast.Tone.ERROR);
        }
    }

    private void openUrl(String url) {
        openUrl(url, null);
    }

    private void openUrl(String url, String aboutAction) {
        if (!UpdateChecker.isSafeExternalHttpsUrl(url)) {
            if (aboutAction != null) {
                AnalyticsRuntime.recordAboutAction(this, aboutAction, false);
            }
            showMessage(getString(R.string.page_missing), VigilToast.Tone.ERROR);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            startActivity(intent);
            UpdateRuntime.notifyOutboundNavigation();
            if (aboutAction != null) {
                AnalyticsRuntime.recordAboutAction(this, aboutAction, true);
            }
        } catch (RuntimeException ignored) {
            if (aboutAction != null) {
                AnalyticsRuntime.recordAboutAction(this, aboutAction, false);
            }
            showMessage(getString(R.string.page_missing), VigilToast.Tone.ERROR);
        }
    }

    private void showMessage(String message, VigilToast.Tone tone) {
        VigilToast.builder(this)
                .setMessage(message)
                .setTone(tone)
                .show();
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

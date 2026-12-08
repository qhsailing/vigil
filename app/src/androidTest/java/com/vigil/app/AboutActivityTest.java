package com.vigil.app;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.os.LocaleList;
import android.provider.Settings;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import androidx.core.content.IntentCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.appbar.MaterialToolbar;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class AboutActivityTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context context = instrumentation.getTargetContext();
    private AboutActivity aboutActivity;

    @After
    public void tearDown() {
        AboutActivity.canRequestInstallsOverrideForTest = null;
        if (aboutActivity != null) {
            AboutActivity target = aboutActivity;
            aboutActivity = null;
            instrumentation.runOnMainSync(() -> {
                if (!target.isFinishing() && !target.isDestroyed()) {
                    target.finish();
                }
            });
            instrumentation.waitForIdleSync();
        }
    }

    private AboutActivity launchAbout() {
        aboutActivity = (AboutActivity) instrumentation.startActivitySync(
                new Intent(context, AboutActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        instrumentation.waitForIdleSync();
        return aboutActivity;
    }

    private String currentDocsUrl(Activity activity) {
        LocaleList locales = activity.getResources().getConfiguration().getLocales();
        Locale primary = locales.isEmpty() ? null : locales.get(0);
        return UpdateChecker.docsUrlForLanguage(primary == null ? "" : primary.toLanguageTag());
    }

    @Test
    public void settingsTabOpensAboutActivityWithVersionInfo() {
        DiagnosticPreferences.prefs(context).edit().clear().commit();
        instrumentation.runOnMainSync(() -> PushRuntime.setMonitoringEnabledForTest(context, false));
        MainActivity main = (MainActivity) instrumentation.startActivitySync(
                new Intent(context, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        instrumentation.waitForIdleSync();
        PushDashboardTest.awaitApps(main);

        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(
                AboutActivity.class.getName(), null, false);
        try {
            instrumentation.runOnMainSync(() -> {
                main.selectTab(R.id.nav_settings);
                TextView summary = main.ui(R.id.aboutVersionSummary);
                assertTrue(summary.isShown());
                assertEquals(
                        context.getString(R.string.about_entry_summary,
                                context.getString(R.string.app_name),
                                BuildConfig.VERSION_NAME,
                                BuildConfig.VERSION_CODE),
                        summary.getText().toString());
                main.ui(R.id.aboutCard).performClick();
            });
            Activity launched = instrumentation.waitForMonitorWithTimeout(monitor, 10000);
            assertTrue("Expected AboutActivity to open", launched instanceof AboutActivity);
            aboutActivity = (AboutActivity) launched;
            instrumentation.waitForIdleSync();

            instrumentation.runOnMainSync(() -> {
                TextView versionView = aboutActivity.ui(R.id.aboutVersionText);
                assertEquals(
                        context.getString(R.string.about_version_format,
                                BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                        versionView.getText().toString());
                MaterialToolbar toolbar = aboutActivity.ui(R.id.aboutToolbar);
                ArrayList<View> navButtons = new ArrayList<>();
                toolbar.findViewsWithText(navButtons,
                        context.getString(R.string.about_navigate_up),
                        View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                assertFalse("Toolbar navigation button must exist", navButtons.isEmpty());
                navButtons.get(0).performClick();
                assertTrue("Toolbar back should finish AboutActivity", aboutActivity.isFinishing());
            });
        } finally {
            instrumentation.removeMonitor(monitor);
            instrumentation.runOnMainSync(() -> {
                main.finish();
                PushRuntime.resetMonitoringForTest(context);
            });
            DiagnosticPreferences.prefs(context).edit().clear().commit();
        }
    }

    @Test
    public void projectLinksLaunchExpectedHttpsUrls() {
        AboutActivity about = launchAbout();
        List<Intent> viewed = new ArrayList<>();
        Instrumentation.ActivityMonitor monitor = new Instrumentation.ActivityMonitor() {
            @Override
            public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (Intent.ACTION_VIEW.equals(intent.getAction())) {
                    viewed.add(new Intent(intent));
                    return new Instrumentation.ActivityResult(0, null);
                }
                return null;
            }
        };
        instrumentation.addMonitor(monitor);
        try {
            String expectedDocs = currentDocsUrl(about);
            instrumentation.runOnMainSync(() -> {
                about.ui(R.id.aboutRepoRow).performClick();
                about.ui(R.id.aboutReleasesRow).performClick();
                about.ui(R.id.aboutIssuesRow).performClick();
                about.ui(R.id.aboutDocsRow).performClick();
                about.ui(R.id.aboutUpstreamRow).performClick();
            });
            assertEquals(5, viewed.size());
            String[] expectedUrls = {
                    UpdateChecker.REPO_URL,
                    UpdateChecker.RELEASES_URL,
                    UpdateChecker.ISSUES_URL,
                    expectedDocs,
                    UpdateChecker.UPSTREAM_URL
            };
            for (int i = 0; i < expectedUrls.length; i++) {
                Intent launched = viewed.get(i);
                assertEquals(expectedUrls[i], launched.getDataString());
                assertTrue(launched.getDataString().startsWith("https://"));
                assertTrue(launched.hasCategory(Intent.CATEGORY_BROWSABLE));
            }
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    @Test
    public void shareActionLaunchesChooserWithRepositoryUrl() {
        AboutActivity about = launchAbout();
        List<Intent> choosers = new ArrayList<>();
        Instrumentation.ActivityMonitor monitor = new Instrumentation.ActivityMonitor() {
            @Override
            public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (Intent.ACTION_CHOOSER.equals(intent.getAction())) {
                    choosers.add(new Intent(intent));
                    return new Instrumentation.ActivityResult(0, null);
                }
                return null;
            }
        };
        instrumentation.addMonitor(monitor);
        try {
            instrumentation.runOnMainSync(() -> about.ui(R.id.aboutShareRow).performClick());
            assertEquals(1, choosers.size());
            Intent inner = IntentCompat.getParcelableExtra(choosers.get(0), Intent.EXTRA_INTENT, Intent.class);
            assertNotNull(inner);
            assertEquals(Intent.ACTION_SEND, inner.getAction());
            assertEquals("text/plain", inner.getType());
            String sharedText = inner.getStringExtra(Intent.EXTRA_TEXT);
            assertNotNull(sharedText);
            assertTrue(sharedText.contains(UpdateChecker.REPO_URL));
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    @Test
    public void copyVersionAndEnvironmentPopulateClipboard() {
        AboutActivity about = launchAbout();
        instrumentation.runOnMainSync(() -> {
            about.ui(R.id.aboutVersionRow).performClick();
            ClipboardManager clipboard = about.getSystemService(ClipboardManager.class);
            assertNotNull(clipboard);
            ClipData versionClip = clipboard.getPrimaryClip();
            assertNotNull(versionClip);
            assertTrue(versionClip.getItemCount() > 0);
            String versionCopied = versionClip.getItemAt(0).getText().toString();
            assertTrue(versionCopied.contains(BuildConfig.VERSION_NAME));
            assertTrue(versionCopied.contains(String.valueOf(BuildConfig.VERSION_CODE)));

            about.ui(R.id.aboutCopyEnvRow).performClick();
            ClipData envClip = clipboard.getPrimaryClip();
            assertNotNull(envClip);
            assertTrue(envClip.getItemCount() > 0);
            String envCopied = envClip.getItemAt(0).getText().toString();
            assertTrue(envCopied.contains(BuildConfig.VERSION_NAME));
            assertTrue(envCopied.contains(String.valueOf(BuildConfig.VERSION_CODE)));
            assertTrue(envCopied.contains(context.getPackageName()));
            if (Build.VERSION.INCREMENTAL != null && !Build.VERSION.INCREMENTAL.trim().isEmpty()) {
                assertEquals(Build.VERSION.INCREMENTAL.trim(),
                        HyperOsVersion.readSystemProperty("ro.build.version.incremental"));
            }
            HyperOsVersion.Info osInfo = HyperOsVersion.readCurrent();
            if (osInfo != null) {
                assertTrue(envCopied.contains(osInfo.formatLine()));
            } else {
                assertFalse(envCopied.contains("HyperOS:"));
                assertFalse(envCopied.contains("MIUI:"));
            }
            if (Build.MODEL != null && !Build.MODEL.trim().isEmpty()) {
                assertTrue(envCopied.contains(Build.MODEL.trim()));
            }
        });
    }

    @Test
    public void licenseThirdPartyAndPrivacyDialogsDisplayBundledContent() {
        AboutActivity about = launchAbout();
        instrumentation.runOnMainSync(() -> {
            about.ui(R.id.aboutLicenseRow).performClick();
            assertNotNull(about.activeLicenseDialog);
            assertTrue(about.activeLicenseDialog.isShowing());
            String mitText = ((TextView) about.activeLicenseDialog.findViewById(R.id.dialogScrollText))
                    .getText().toString();
            assertTrue(mitText.contains("MIT License"));
            assertTrue(mitText.contains("Yijie Gao"));
            about.activeLicenseDialog.dismiss();

            about.ui(R.id.aboutThirdPartyRow).performClick();
            assertNotNull(about.activeLicensePickerDialog);
            assertTrue(about.activeLicensePickerDialog.isShowing());
        });
        instrumentation.waitForIdleSync();
        instrumentation.runOnMainSync(() -> {
            ListView pickerList = about.activeLicensePickerDialog.getListView();
            assertNotNull(pickerList);
            assertEquals(5, pickerList.getCount());
            pickerList.performItemClick(pickerList.getChildAt(0), 0, pickerList.getAdapter().getItemId(0));
            assertNotNull(about.activeLicenseDialog);
            assertTrue(about.activeLicenseDialog.isShowing());
            String noticeText = ((TextView) about.activeLicenseDialog.findViewById(R.id.dialogScrollText))
                    .getText().toString();
            assertTrue(noticeText.contains("Shizuku API"));
            about.activeLicenseDialog.dismiss();

            about.ui(R.id.aboutPrivacyRow).performClick();
            assertNotNull(about.activePrivacyDialog);
            assertTrue(about.activePrivacyDialog.isShowing());
            String privacyText = ((TextView) about.activePrivacyDialog.findViewById(R.id.dialogScrollText))
                    .getText().toString();
            assertEquals(context.getString(R.string.about_privacy_body), privacyText);
            about.activePrivacyDialog.dismiss();
        });
    }

    @Test
    public void updateStatesAndDialogRenderDeterministicallyAndSurviveRecreation() {
        AboutActivity about = launchAbout();
        List<Intent> viewed = new ArrayList<>();
        Instrumentation.ActivityMonitor monitor = new Instrumentation.ActivityMonitor() {
            @Override
            public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (Intent.ACTION_VIEW.equals(intent.getAction())) {
                    viewed.add(new Intent(intent));
                    return new Instrumentation.ActivityResult(0, null);
                }
                return null;
            }
        };
        instrumentation.addMonitor(monitor);
        try {
            String sampleSha = "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68";
            UpdateChecker.ReleaseInfo noApkRelease = new UpdateChecker.ReleaseInfo(
                    "v9.1.0",
                    "Vigil v9.1.0",
                    "",
                    "https://github.com/qhsailing/vigil/releases/tag/v9.1.0",
                    null,
                    -1L);
            UpdateChecker.ReleaseInfo missingDigestRelease = new UpdateChecker.ReleaseInfo(
                    "v9.1.5",
                    "Vigil v9.1.5",
                    "Missing checksum falls back to release page.",
                    "https://github.com/qhsailing/vigil/releases/tag/v9.1.5",
                    "https://github.com/qhsailing/vigil/releases/download/v9.1.5/Vigil.apk",
                    1800000L,
                    null);
            UpdateChecker.ReleaseInfo withApkRelease = new UpdateChecker.ReleaseInfo(
                    "v9.2.0",
                    "Vigil v9.2.0",
                    "Fix push checks and add new release notes.",
                    "https://github.com/qhsailing/vigil/releases/tag/v9.2.0",
                    "https://github.com/qhsailing/vigil/releases/download/v9.2.0/Vigil.apk",
                    1800000L,
                    sampleSha);

            instrumentation.runOnMainSync(() -> {
                TextView status = about.ui(R.id.updateStatusText);
                View detailsBtn = about.ui(R.id.viewUpdateDetailsBtn);

                about.renderUpdateResult(UpdateChecker.Result.offline(), true);
                assertEquals(context.getString(R.string.about_update_offline), status.getText().toString());
                assertEquals(View.GONE, detailsBtn.getVisibility());

                about.renderUpdateResult(UpdateChecker.Result.rateLimited(), true);
                assertEquals(context.getString(R.string.about_update_rate_limited), status.getText().toString());
                assertEquals(View.GONE, detailsBtn.getVisibility());

                about.renderUpdateResult(UpdateChecker.Result.error(), true);
                assertEquals(context.getString(R.string.about_update_failed), status.getText().toString());
                assertEquals(View.GONE, detailsBtn.getVisibility());

                about.renderUpdateResult(new UpdateChecker.Result(UpdateChecker.Status.UP_TO_DATE, noApkRelease), true);
                assertEquals(context.getString(R.string.about_update_up_to_date, BuildConfig.VERSION_NAME),
                        status.getText().toString());
                assertEquals(View.GONE, detailsBtn.getVisibility());

                about.renderUpdateResult(new UpdateChecker.Result(UpdateChecker.Status.AHEAD_OF_LATEST,
                        new UpdateChecker.ReleaseInfo("v3.8.0", "Vigil v3.8.0", "",
                                UpdateChecker.RELEASES_URL, null, -1L)), true);
                assertEquals(context.getString(R.string.about_update_ahead, BuildConfig.VERSION_NAME, "v3.8.0"),
                        status.getText().toString());
                assertEquals(View.GONE, detailsBtn.getVisibility());

                about.renderUpdateResult(new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, noApkRelease), true);
                assertEquals(context.getString(R.string.about_update_available, "v9.1.0"),
                        status.getText().toString());
                assertEquals(View.VISIBLE, detailsBtn.getVisibility());
                assertNotNull(about.activeUpdateDialog);
                assertTrue(about.activeUpdateDialog.isShowing());
                assertEquals(context.getString(R.string.about_update_open_release),
                        about.activeUpdateDialog.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
                String noNotesBody = ((TextView) about.activeUpdateDialog.findViewById(R.id.dialogScrollText))
                        .getText().toString();
                assertTrue(noNotesBody.contains(context.getString(R.string.about_update_no_notes)));
                about.activeUpdateDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            instrumentation.waitForIdleSync();
            assertEquals(1, viewed.size());
            assertEquals(noApkRelease.releaseUrl, viewed.get(0).getDataString());

            instrumentation.runOnMainSync(() -> {
                about.renderUpdateResult(new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, missingDigestRelease), true);
                assertNotNull(about.activeUpdateDialog);
                assertTrue(about.activeUpdateDialog.isShowing());
                assertEquals("Release without SHA-256 digest must fall back to Open release",
                        context.getString(R.string.about_update_open_release),
                        about.activeUpdateDialog.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
                about.activeUpdateDialog.dismiss();
            });
            instrumentation.waitForIdleSync();

            instrumentation.runOnMainSync(() -> {
                about.renderUpdateResult(new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, withApkRelease), true);
                assertNotNull(about.activeUpdateDialog);
                assertTrue(about.activeUpdateDialog.isShowing());
                String dialogBody = ((TextView) about.activeUpdateDialog.findViewById(R.id.dialogScrollText))
                        .getText().toString();
                assertTrue(dialogBody.contains(withApkRelease.notes));
                assertEquals(context.getString(R.string.about_update_download_apk),
                        about.activeUpdateDialog.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
                assertEquals(context.getString(R.string.about_update_open_release),
                        about.activeUpdateDialog.getButton(DialogInterface.BUTTON_NEUTRAL).getText().toString());
                about.activeUpdateDialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
            });
            instrumentation.waitForIdleSync();
            assertEquals(2, viewed.size());
            assertEquals(withApkRelease.releaseUrl, viewed.get(1).getDataString());

            instrumentation.runOnMainSync(() -> {
                about.ui(R.id.viewUpdateDetailsBtn).performClick();
                assertNotNull(about.activeUpdateDialog);
                assertTrue(about.activeUpdateDialog.isShowing());
                about.activeUpdateDialog.dismiss();
            });
            instrumentation.waitForIdleSync();

            Instrumentation.ActivityMonitor recreateMonitor = instrumentation.addMonitor(
                    AboutActivity.class.getName(), null, false);
            try {
                instrumentation.runOnMainSync(about::recreate);
                Activity recreated = instrumentation.waitForMonitorWithTimeout(recreateMonitor, 10000);
                assertTrue("Recreated AboutActivity did not resume", recreated instanceof AboutActivity);
                assertNotSame(about, recreated);
                aboutActivity = (AboutActivity) recreated;
                instrumentation.waitForIdleSync();

                instrumentation.runOnMainSync(() -> {
                    assertEquals(context.getString(R.string.about_update_available, "v9.2.0"),
                            ((TextView) aboutActivity.ui(R.id.updateStatusText)).getText().toString());
                    assertEquals(View.VISIBLE, aboutActivity.ui(R.id.viewUpdateDetailsBtn).getVisibility());
                    aboutActivity.ui(R.id.viewUpdateDetailsBtn).performClick();
                    assertNotNull(aboutActivity.activeUpdateDialog);
                    assertTrue(aboutActivity.activeUpdateDialog.isShowing());
                    String restoredBody = ((TextView) aboutActivity.activeUpdateDialog
                            .findViewById(R.id.dialogScrollText)).getText().toString();
                    assertTrue(restoredBody.contains(withApkRelease.notes));
                    aboutActivity.activeUpdateDialog.dismiss();
                });
            } finally {
                instrumentation.removeMonitor(recreateMonitor);
            }
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    @Test
    public void systemAppInfoRowTargetsCurrentPackage() {
        AboutActivity about = launchAbout();
        List<Intent> launched = new ArrayList<>();
        Instrumentation.ActivityMonitor monitor = new Instrumentation.ActivityMonitor() {
            @Override
            public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                String action = intent.getAction();
                if (Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(action)
                        || "miui.intent.action.APP_MANAGER_APPLICATION_DETAIL".equals(action)) {
                    launched.add(new Intent(intent));
                    return new Instrumentation.ActivityResult(0, null);
                }
                return null;
            }
        };
        instrumentation.addMonitor(monitor);
        try {
            instrumentation.runOnMainSync(() -> about.ui(R.id.aboutAppInfoRow).performClick());
            assertFalse("Expected app info row to launch system settings", launched.isEmpty());
            Intent target = launched.get(0);
            if (Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(target.getAction())) {
                assertEquals("package:" + context.getPackageName(), target.getDataString());
            } else {
                assertEquals(context.getPackageName(), target.getStringExtra("package_name"));
            }
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    @Test
    public void updateDialogRendersMarkdownAndKeepsAllButtonsVisible() {
        AboutActivity about = launchAbout();
        List<Intent> viewed = new ArrayList<>();
        Instrumentation.ActivityMonitor monitor = new Instrumentation.ActivityMonitor() {
            @Override
            public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (Intent.ACTION_VIEW.equals(intent.getAction())) {
                    viewed.add(new Intent(intent));
                    return new Instrumentation.ActivityResult(0, null);
                }
                return null;
            }
        };
        instrumentation.addMonitor(monitor);
        try {
            StringBuilder longMarkdown = new StringBuilder();
            longMarkdown.append("## 更新内容\n\n")
                    .append("- **「选择关注应用」弹窗边界与交互优化**\n")
                    .append("  - 优化弹窗列表高度为自适应测量（上限 `360dp`），详见 [发布说明](https://github.com/qhsailing/vigil/releases)。\n");
            for (int i = 1; i <= 18; i++) {
                longMarkdown.append("  - 第 ").append(i).append(" 项更新细节：确保长更新日志滚动时 `Vigil` 弹窗按钮完整可见。\n");
            }
            longMarkdown.append("\n## SHA-256 校验\n\n")
                    .append("```\n")
                    .append("1222758827b34b4f7bbbe1a8d5502b4a801daaa32c5c6de5680bf6a232bced95  Vigil.apk\n")
                    .append("```");

            UpdateChecker.ReleaseInfo markdownRelease = new UpdateChecker.ReleaseInfo(
                    "v9.3.0",
                    "Vigil v9.3.0",
                    longMarkdown.toString(),
                    "https://github.com/qhsailing/vigil/releases/tag/v9.3.0",
                    "https://github.com/qhsailing/vigil/releases/download/v9.3.0/Vigil.apk",
                    1887436L,
                    "1222758827b34b4f7bbbe1a8d5502b4a801daaa32c5c6de5680bf6a232bced95");

            instrumentation.runOnMainSync(() -> about.renderUpdateResult(
                    new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, markdownRelease), true));
            instrumentation.waitForIdleSync();

            instrumentation.runOnMainSync(() -> {
                assertNotNull(about.activeUpdateDialog);
                assertTrue(about.activeUpdateDialog.isShowing());

                TextView bodyView = about.activeUpdateDialog.findViewById(R.id.dialogScrollText);
                assertNotNull(bodyView);
                CharSequence rendered = bodyView.getText();
                assertTrue("Update notes should use Spanned Markdown formatting", rendered instanceof Spanned);
                Spanned spanned = (Spanned) rendered;

                String text = rendered.toString();
                int headingStart = text.indexOf("更新内容");
                assertTrue(headingStart >= 0);
                StyleSpan[] headingStyles = spanned.getSpans(headingStart, headingStart + 4, StyleSpan.class);
                assertTrue("Heading should be bold", headingStyles.length > 0 && headingStyles[0].getStyle() == Typeface.BOLD);
                RelativeSizeSpan[] headingSizes = spanned.getSpans(headingStart, headingStart + 4, RelativeSizeSpan.class);
                assertTrue("Heading should be scaled larger", headingSizes.length > 0 && headingSizes[0].getSizeChange() > 1.0f);

                int inlineCodeStart = text.indexOf("360dp");
                assertTrue(inlineCodeStart >= 0);
                TypefaceSpan[] inlineCodeSpans = spanned.getSpans(inlineCodeStart, inlineCodeStart + 5, TypefaceSpan.class);
                assertTrue("Inline code should use monospace", inlineCodeSpans.length > 0);

                int fencedCodeStart = text.indexOf("Vigil.apk");
                assertTrue(fencedCodeStart >= 0);
                assertTrue("Fenced code should use monospace",
                        spanned.getSpans(fencedCodeStart, fencedCodeStart + 9, TypefaceSpan.class).length > 0);

                int bulletStart = text.indexOf("「选择关注应用」");
                assertTrue(bulletStart >= 0);
                assertTrue("Bullet item should have LeadingMarginSpan",
                        spanned.getSpans(bulletStart, bulletStart + 4, LeadingMarginSpan.class).length > 0);

                int linkStart = text.indexOf("发布说明");
                assertTrue(linkStart >= 0);
                ClickableSpan[] linkSpans = spanned.getSpans(linkStart, linkStart + 4, ClickableSpan.class);
                assertEquals("Safe HTTPS link should attach ClickableSpan", 1, linkSpans.length);
                linkSpans[0].onClick(bodyView);

                assertFalse("Raw heading syntax should not appear", text.contains("## "));
                assertFalse("Raw bold syntax should not appear", text.contains("**"));
                assertFalse("Raw backtick syntax should not appear", text.contains("`"));

                assertDialogButtonsUnclipped(about.activeUpdateDialog);

                // Also constrain the dialog to a short window height to verify stacked buttons stay visible.
                Window window = about.activeUpdateDialog.getWindow();
                assertNotNull(window);
                int shortHeight = Math.round(420f * about.getResources().getDisplayMetrics().density);
                window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, shortHeight);
            });
            instrumentation.waitForIdleSync();
            assertEquals(1, viewed.size());
            assertEquals("https://github.com/qhsailing/vigil/releases", viewed.get(0).getDataString());

            instrumentation.runOnMainSync(() -> {
                assertDialogButtonsUnclipped(about.activeUpdateDialog);
                about.activeUpdateDialog.dismiss();
            });
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    @Test
    public void inAppUpdateDownloadGuidesPermissionHandlesFailureCancelAndLaunchesInstaller() throws Exception {
        // Real on-device archive signature verification check against this running APK.
        android.content.pm.PackageManager pm = context.getPackageManager();
        String sourceApkPath = context.getApplicationInfo().sourceDir;
        android.content.pm.PackageInfo installedInfo = UpdateInstaller.getInstalledPackageInfoWithSigners(pm, context.getPackageName());
        android.content.pm.PackageInfo archiveInfo = UpdateInstaller.getArchivePackageInfoWithSigners(pm, sourceApkPath);
        assertNotNull("Archive PackageInfo must parse on device", archiveInfo);
        java.util.Set<String> installedSigners = UpdateInstaller.extractSignerSha256Set(installedInfo);
        java.util.Set<String> archiveSigners = UpdateInstaller.extractSignerSha256Set(archiveInfo);
        assertFalse("Installed signers must be non-empty", installedSigners.isEmpty());
        assertEquals("Archive signers must match installed APK signers", installedSigners, archiveSigners);
        long installedCode = installedInfo.getLongVersionCode();
        long archiveCode = archiveInfo.getLongVersionCode();
        assertFalse("Same version APK must be rejected as update",
                UpdateInstaller.verifyApkPackageMetadata(context, new File(sourceApkPath)));
        assertTrue("Higher version with identical archive signers must be accepted",
                UpdateInstaller.isValidUpdateMetadata(context.getPackageName(), installedCode - 1L,
                        installedSigners, archiveInfo.packageName, archiveCode, archiveSigners));

        AboutActivity about = launchAbout();
        File updatesDir = UpdateInstaller.updatesDir(context);
        assertTrue(updatesDir.exists() || updatesDir.mkdirs());
        File stagedApk = new File(updatesDir, "Vigil-v9.4.0-test.apk");
        byte[] fakePayload = "fake-apk-bytes".getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream out = new FileOutputStream(stagedApk)) {
            out.write(fakePayload);
        }
        String stagedSha = "8c5d99923892d65d505e4f58f48c014cb6cf136021db1108583804e18b4739a8";
        assertFalse("Non-APK file must fail package verification",
                UpdateInstaller.verifyApkPackageMetadata(context, stagedApk));

        List<Intent> intercepted = new ArrayList<>();
        Instrumentation.ActivityMonitor monitor = new Instrumentation.ActivityMonitor() {
            @Override
            public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                String action = intent.getAction();
                if (Intent.ACTION_VIEW.equals(action)
                        || Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES.equals(action)) {
                    intercepted.add(new Intent(intent));
                    return new Instrumentation.ActivityResult(0, null);
                }
                return null;
            }
        };
        instrumentation.addMonitor(monitor);
        try {
            UpdateChecker.ReleaseInfo release = new UpdateChecker.ReleaseInfo(
                    "v9.4.0",
                    "Vigil v9.4.0",
                    "In-app updater test release.",
                    "https://github.com/qhsailing/vigil/releases/tag/v9.4.0",
                    "https://github.com/qhsailing/vigil/releases/download/v9.4.0/Vigil.apk",
                    1800000L,
                    stagedSha);

            // 1. Download succeeds, permission initially denied -> settings prompt -> recreate preserves prompt -> resume installs via explicit system installer.
            instrumentation.runOnMainSync(() -> {
                AboutActivity.canRequestInstallsOverrideForTest = Boolean.FALSE;
                about.updateDownloader = (app, info, listener, cancel) -> {
                    listener.onProgress(900_000L, 1_800_000L);
                    listener.onVerifying();
                    UpdateInstaller.protectFile(stagedApk);
                    return UpdateInstaller.DownloadResult.success(stagedApk, stagedSha, fakePayload.length);
                };
                about.renderUpdateResult(new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, release), true);
                about.activeUpdateDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            awaitDialogLaidOut(() -> about.activeInstallPermissionDialog,
                    DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE);
            instrumentation.runOnMainSync(() -> {
                assertNull("Download dialog should dismiss after completion", about.activeDownloadDialog);
                assertDialogButtonsUnclipped(about.activeInstallPermissionDialog);
                about.activeInstallPermissionDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            instrumentation.waitForIdleSync();
            assertEquals(1, intercepted.size());
            assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intercepted.get(0).getAction());
            assertEquals("package:" + context.getPackageName(), intercepted.get(0).getDataString());

            // Returning without granting still re-presents the permission guidance instead of dropping silently.
            instrumentation.runOnMainSync(() -> {
                instrumentation.callActivityOnPause(about);
                instrumentation.callActivityOnResume(about);
            });
            awaitDialogLaidOut(() -> about.activeInstallPermissionDialog,
                    DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE);

            // Recreating while permission is pending preserves the pending install prompt across configuration change.
            Instrumentation.ActivityMonitor recreateMonitor = instrumentation.addMonitor(
                    AboutActivity.class.getName(), null, false);
            try {
                instrumentation.runOnMainSync(about::recreate);
                Activity recreated = instrumentation.waitForMonitorWithTimeout(recreateMonitor, 10000);
                assertTrue("Recreated AboutActivity did not resume", recreated instanceof AboutActivity);
                aboutActivity = (AboutActivity) recreated;
            } finally {
                instrumentation.removeMonitor(recreateMonitor);
            }
            AboutActivity liveAbout = aboutActivity;
            awaitDialogLaidOut(() -> liveAbout.activeInstallPermissionDialog,
                    DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE);
            instrumentation.runOnMainSync(() -> {
                AboutActivity.canRequestInstallsOverrideForTest = Boolean.TRUE;
                liveAbout.updateVerifier = (app, file, expectedSha) ->
                        stagedApk.getName().equals(file.getName()) && stagedSha.equals(expectedSha);
                instrumentation.callActivityOnPause(liveAbout);
                instrumentation.callActivityOnResume(liveAbout);
            });
            awaitCondition(() -> intercepted.size() >= 2);
            Intent installIntent = intercepted.get(1);
            assertEquals(Intent.ACTION_VIEW, installIntent.getAction());
            assertEquals(UpdateInstaller.APK_MIME_TYPE, installIntent.getType());
            assertNotNull("Installer intent must explicitly target a system package installer", installIntent.getComponent());
            assertTrue((installIntent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
            assertNotNull(installIntent.getData());
            assertEquals("content", installIntent.getData().getScheme());
            assertEquals(context.getPackageName() + UpdateInstaller.FILE_PROVIDER_SUFFIX,
                    installIntent.getData().getAuthority());

            // 2. Verification failure shows dedicated error dialog with release page fallback.
            instrumentation.runOnMainSync(() -> {
                liveAbout.updateDownloader = (app, info, listener, cancel) ->
                        UpdateInstaller.DownloadResult.failure(UpdateInstaller.DownloadStatus.VERIFY_FAILED);
                liveAbout.startApkDownload(release);
            });
            awaitDialogLaidOut(() -> liveAbout.activeDownloadErrorDialog,
                    DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE);
            instrumentation.runOnMainSync(() -> {
                TextView msg = liveAbout.activeDownloadErrorDialog.findViewById(android.R.id.message);
                assertNotNull(msg);
                assertEquals(context.getString(R.string.about_update_verify_failed), msg.getText().toString());
                assertDialogButtonsUnclipped(liveAbout.activeDownloadErrorDialog);
                liveAbout.activeDownloadErrorDialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick();
            });
            instrumentation.waitForIdleSync();
            assertEquals(3, intercepted.size());
            assertEquals(release.releaseUrl, intercepted.get(2).getDataString());

            // 3. Backgrounding (onStop) cancels an in-flight download cleanly without showing errors.
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch observedCancel = new CountDownLatch(1);
            AtomicBoolean sawCancel = new AtomicBoolean(false);
            instrumentation.runOnMainSync(() -> {
                liveAbout.updateDownloader = (app, info, listener, cancel) -> {
                    started.countDown();
                    long deadline = android.os.SystemClock.elapsedRealtime() + 5000L;
                    while (android.os.SystemClock.elapsedRealtime() < deadline) {
                        if (cancel.isCancelled()) {
                            sawCancel.set(true);
                            observedCancel.countDown();
                            return UpdateInstaller.DownloadResult.failure(UpdateInstaller.DownloadStatus.CANCELLED);
                        }
                        android.os.SystemClock.sleep(15L);
                    }
                    return UpdateInstaller.DownloadResult.failure(UpdateInstaller.DownloadStatus.DOWNLOAD_FAILED);
                };
                liveAbout.startApkDownload(release);
            });
            assertTrue("Download task should start", started.await(5, TimeUnit.SECONDS));
            instrumentation.runOnMainSync(() -> {
                assertNotNull(liveAbout.activeDownloadDialog);
                assertTrue(liveAbout.activeDownloadDialog.isShowing());
                instrumentation.callActivityOnPause(liveAbout);
                instrumentation.callActivityOnStop(liveAbout);
            });
            assertTrue("Stopping the activity should cancel in-flight download", observedCancel.await(5, TimeUnit.SECONDS));
            assertTrue(sawCancel.get());
            instrumentation.runOnMainSync(() -> {
                instrumentation.callActivityOnStart(liveAbout);
                instrumentation.callActivityOnResume(liveAbout);
            });
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(() -> {
                assertNull(liveAbout.activeDownloadDialog);
                assertNull("Stopping an active download should not display an error dialog", liveAbout.activeDownloadErrorDialog);
            });
        } finally {
            instrumentation.removeMonitor(monitor);
            UpdateInstaller.releaseAndDeleteFile(stagedApk);
        }
    }

    private void awaitDialogLaidOut(java.util.concurrent.Callable<androidx.appcompat.app.AlertDialog> supplier,
            int... buttonIds) throws Exception {
        awaitCondition(() -> {
            androidx.appcompat.app.AlertDialog dialog = supplier.call();
            if (dialog == null || !dialog.isShowing()) return false;
            for (int id : buttonIds) {
                Button button = dialog.getButton(id);
                if (button == null || !button.isShown() || button.getWidth() <= 0 || button.getHeight() <= 0) {
                    return false;
                }
            }
            return true;
        });
    }

    private void awaitCondition(java.util.concurrent.Callable<Boolean> condition) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 5000L;
        AtomicReference<Boolean> matched = new AtomicReference<>(false);
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(() -> {
                try {
                    matched.set(Boolean.TRUE.equals(condition.call()));
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            });
            if (Boolean.TRUE.equals(matched.get())) return;
            android.os.SystemClock.sleep(20L);
        }
        assertTrue("Condition did not become true within timeout", Boolean.TRUE.equals(matched.get()));
    }

    private static void assertDialogButtonsUnclipped(androidx.appcompat.app.AlertDialog dialog) {
        assertDialogButtonsUnclipped(dialog,
                DialogInterface.BUTTON_POSITIVE,
                DialogInterface.BUTTON_NEGATIVE,
                DialogInterface.BUTTON_NEUTRAL);
    }

    private static void assertDialogButtonsUnclipped(androidx.appcompat.app.AlertDialog dialog, int... buttonIds) {
        for (int id : buttonIds) {
            Button button = dialog.getButton(id);
            assertNotNull("Expected dialog button " + id, button);
            assertTrue("Dialog button should be shown", button.isShown());
            assertTrue("Dialog button should have non-zero height", button.getHeight() > 0);
            Rect visible = new Rect();
            assertTrue("Dialog button should be visible on screen", button.getGlobalVisibleRect(visible));
            assertEquals("Dialog button must not be clipped vertically", button.getHeight(), visible.height());
        }
    }
}

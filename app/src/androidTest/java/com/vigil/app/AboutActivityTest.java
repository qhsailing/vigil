package com.vigil.app;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.LocaleList;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Layout;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import androidx.core.content.IntentCompat;
import androidx.core.view.ViewCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.time.ZoneId;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
        DiagnosticLogCollector.dumpRunnerOverrideForTest = null;
        DiagnosticLogCollector.grantReadyOverrideForTest = null;
        DiagnosticLogCollector.networkProbeOverrideForTest = null;
        DiagnosticLogExportController.shareLauncherOverrideForTest = null;
        DiagnosticLogExportController.downloadsSaverOverrideForTest = null;
        GmsFreezeGuard.hyperOsOverrideForTest = null;
        GmsFreezeGuard.gmsAvailableOverrideForTest = null;
        GmsFreezeGuard.gmsListedOverrideForTest = null;
        DiagnosticPreferences.selected(context, Collections.emptySet());
        UpdateRuntime.resetForTest(context);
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
            VigilToast versionToast = VigilToast.activeFor(about);
            assertNotNull("Copying version must show bottom VigilToast", versionToast);
            assertEquals(VigilToast.Tone.SUCCESS, versionToast.getTone());
            assertEquals(context.getString(R.string.about_version_copied),
                    ((TextView) versionToast.getView().findViewById(R.id.vigilToastMessage)).getText().toString());
        });
        instrumentation.waitForIdleSync();
        instrumentation.runOnMainSync(() -> {
            VigilToast versionToast = VigilToast.activeFor(about);
            assertNotNull(versionToast);
            View versionCard = versionToast.getView();
            View overlay = about.findViewById(R.id.vigilToastOverlay);
            assertNotNull(overlay);
            float density = about.getResources().getDisplayMetrics().density;
            int[] versionPos = new int[2];
            versionCard.getLocationInWindow(versionPos);
            assertTrue("Short About toast must sit in lower half of window",
                    versionPos[1] > about.getWindow().getDecorView().getHeight() / 2);
            assertTrue("Short About toast must wrap into a compact pill rather than full width",
                    versionCard.getWidth() < overlay.getWidth() - Math.round(48f * density));
            float cardCenterX = versionCard.getLeft() + versionCard.getWidth() / 2f;
            float safeCenterX = overlay.getPaddingLeft()
                    + (overlay.getWidth() - overlay.getPaddingLeft() - overlay.getPaddingRight()) / 2f;
            assertTrue("Short About toast must be horizontally centered", Math.abs(cardCenterX - safeCenterX) <= 2f);

            about.ui(R.id.aboutCopyEnvRow).performClick();
            ClipboardManager clipboard = about.getSystemService(ClipboardManager.class);
            assertNotNull(clipboard);
            ClipData envClip = clipboard.getPrimaryClip();
            assertNotNull(envClip);
            assertTrue(envClip.getItemCount() > 0);
            String envCopied = envClip.getItemAt(0).getText().toString();
            VigilToast envToast = VigilToast.activeFor(about);
            assertNotNull("Copying diagnostic environment must replace bottom VigilToast", envToast);
            assertNotSame(versionToast, envToast);
            assertFalse(versionToast.isShowing());
            assertEquals(VigilToast.Tone.SUCCESS, envToast.getTone());
            assertEquals(context.getString(R.string.about_env_copied),
                    ((TextView) envToast.getView().findViewById(R.id.vigilToastMessage)).getText().toString());
            android.view.ViewGroup content = about.findViewById(android.R.id.content);
            int overlayCount = 0;
            for (int i = 0; i < content.getChildCount(); i++) {
                if (content.getChildAt(i).getId() == R.id.vigilToastOverlay) overlayCount++;
            }
            assertEquals("Only a single bottom toast overlay may exist in host", 1, overlayCount);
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
        instrumentation.waitForIdleSync();
        instrumentation.runOnMainSync(() -> {
            VigilToast envToast = VigilToast.activeFor(about);
            assertNotNull(envToast);
            int[] envPos = new int[2];
            envToast.getView().getLocationInWindow(envPos);
            assertTrue("Replaced About toast must sit in lower half of window",
                    envPos[1] > about.getWindow().getDecorView().getHeight() / 2);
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

    @Test
    public void launchAutoCheckPromptsOncePerSessionLightsThreeRedDotsAndClearsOnUpToDate() throws Exception {
        DiagnosticPreferences.prefs(context).edit().clear().commit();
        UpdateRuntime.resetForTest(context);
        String sampleSha = "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68";
        UpdateChecker.ReleaseInfo newerRelease = new UpdateChecker.ReleaseInfo(
                "v9.8.0",
                "Vigil v9.8.0",
                "## 更新内容\n\n- 启动自动检查更新并展示更新日志。",
                "https://github.com/qhsailing/vigil/releases/tag/v9.8.0",
                "https://github.com/qhsailing/vigil/releases/download/v9.8.0/Vigil.apk",
                1_887_436L,
                sampleSha);
        AtomicReference<UpdateChecker.Result> nextResult = new AtomicReference<>(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, newerRelease));
        UpdateRuntime.checkRunnerForTest = (app, currentVersion) -> nextResult.get();

        MainActivity main = null;
        Instrumentation.ActivityMonitor aboutMonitor = instrumentation.addMonitor(
                AboutActivity.class.getName(), null, false);
        try {
            instrumentation.runOnMainSync(() -> PushRuntime.setMonitoringEnabledForTest(context, false));
            main = (MainActivity) instrumentation.startActivitySync(
                    new Intent(context, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            PushDashboardTest.awaitApps(main);
            final MainActivity liveMain = main;

            // 1. Launch auto-check displays the update dialog with rendered Markdown and "Not now" button.
            awaitDialogLaidOut(() -> liveMain.activeUpdateDialog,
                    DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE);
            instrumentation.runOnMainSync(() -> {
                assertEquals(context.getString(R.string.update_later_action),
                        liveMain.activeUpdateDialog.getButton(DialogInterface.BUTTON_NEGATIVE).getText().toString());
                assertEquals(context.getString(R.string.about_update_download_apk),
                        liveMain.activeUpdateDialog.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
                TextView body = liveMain.activeUpdateDialog.findViewById(R.id.dialogScrollText);
                assertNotNull(body);
                assertTrue(body.getText().toString().contains("启动自动检查更新并展示更新日志"));
                assertDialogButtonsUnclipped(liveMain.activeUpdateDialog);
                liveMain.activeUpdateDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
            });
            instrumentation.waitForIdleSync();

            // 2. Dismissing keeps bottom-nav Settings red dot and Settings -> About card red dot lit.
            instrumentation.runOnMainSync(() -> {
                assertNull(liveMain.activeUpdateDialog);
                BottomNavigationView nav = liveMain.ui(R.id.bottomNav);
                BadgeDrawable settingsBadge = nav.getBadge(R.id.nav_settings);
                assertNotNull("Settings tab red dot must stay visible after dismissing update prompt", settingsBadge);
                assertTrue(settingsBadge.isVisible());
                assertFalse(settingsBadge.hasNumber());
                assertEquals(context.getString(R.string.nav_settings_update_badge_a11y, "v9.8.0"),
                        String.valueOf(settingsBadge.getContentDescription()));

                liveMain.selectTab(R.id.nav_settings);
                assertEquals(View.VISIBLE, liveMain.ui(R.id.aboutUpdateDot).getVisibility());
                assertEquals(context.getString(R.string.nav_settings_update_badge_a11y, "v9.8.0"),
                        String.valueOf(ViewCompat.getStateDescription(liveMain.ui(R.id.aboutCard))));
                assertEquals(
                        context.getString(R.string.about_entry_summary,
                                context.getString(R.string.app_name),
                                BuildConfig.VERSION_NAME,
                                BuildConfig.VERSION_CODE),
                        ((TextView) liveMain.ui(R.id.aboutVersionSummary)).getText().toString());
            });

            // 3. Combining with HyperOS unlisted GMS uses combined a11y copy while keeping dot visible.
            GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
            GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
            GmsFreezeGuard.gmsListedOverrideForTest = Boolean.FALSE;
            instrumentation.runOnMainSync(() -> {
                liveMain.renderConnection();
                BadgeDrawable combinedBadge = ((BottomNavigationView) liveMain.ui(R.id.bottomNav))
                        .getBadge(R.id.nav_settings);
                assertNotNull(combinedBadge);
                assertEquals(context.getString(R.string.nav_settings_combined_badge_a11y, "v9.8.0"),
                        String.valueOf(combinedBadge.getContentDescription()));
            });

            // 4. Opening About immediately displays the cached update, logo red dot, and details button.
            instrumentation.runOnMainSync(() -> liveMain.ui(R.id.aboutCard).performClick());
            Activity launched = instrumentation.waitForMonitorWithTimeout(aboutMonitor, 10000);
            assertTrue("Expected AboutActivity to launch", launched instanceof AboutActivity);
            aboutActivity = (AboutActivity) launched;
            instrumentation.waitForIdleSync();

            final AboutActivity liveAbout = aboutActivity;
            instrumentation.runOnMainSync(() -> {
                assertEquals(View.VISIBLE, liveAbout.ui(R.id.aboutLogoUpdateDot).getVisibility());
                assertEquals(View.VISIBLE, liveAbout.ui(R.id.viewUpdateDetailsBtn).getVisibility());
                assertEquals(context.getString(R.string.about_update_available, "v9.8.0"),
                        ((TextView) liveAbout.ui(R.id.updateStatusText)).getText().toString());
            });

            // 5. Manual check returning UP_TO_DATE clears logo dot, About card dot, and shifts Settings tab back to GMS-only a11y.
            UpdateChecker.ReleaseInfo currentRelease = new UpdateChecker.ReleaseInfo(
                    "v" + BuildConfig.VERSION_NAME,
                    "Vigil v" + BuildConfig.VERSION_NAME,
                    "",
                    UpdateChecker.RELEASES_URL,
                    null,
                    -1L);
            nextResult.set(new UpdateChecker.Result(UpdateChecker.Status.UP_TO_DATE, currentRelease));
            instrumentation.runOnMainSync(() -> liveAbout.ui(R.id.checkUpdateBtn).performClick());
            awaitCondition(() -> liveAbout.ui(R.id.aboutLogoUpdateDot).getVisibility() == View.GONE
                    && liveAbout.ui(R.id.viewUpdateDetailsBtn).getVisibility() == View.GONE);
            instrumentation.runOnMainSync(() -> {
                assertEquals(context.getString(R.string.about_update_up_to_date, BuildConfig.VERSION_NAME),
                        ((TextView) liveAbout.ui(R.id.updateStatusText)).getText().toString());
                liveAbout.finish();
            });
            instrumentation.waitForIdleSync();
            aboutActivity = null;

            awaitCondition(() -> liveMain.ui(R.id.aboutUpdateDot).getVisibility() == View.GONE);
            instrumentation.runOnMainSync(() -> {
                assertNull("Auto-update dialog must not re-open in the same session", liveMain.activeUpdateDialog);
                assertNull(ViewCompat.getStateDescription(liveMain.ui(R.id.aboutCard)));
                BadgeDrawable gmsOnlyBadge = ((BottomNavigationView) liveMain.ui(R.id.bottomNav))
                        .getBadge(R.id.nav_settings);
                assertNotNull("GMS unlisted badge must remain after update clears", gmsOnlyBadge);
                assertEquals(context.getString(R.string.nav_settings_badge_a11y),
                        String.valueOf(gmsOnlyBadge.getContentDescription()));

                GmsFreezeGuard.hyperOsOverrideForTest = Boolean.FALSE;
                liveMain.renderConnection();
                assertNull("Settings badge must disappear once both update and GMS warning clear",
                        ((BottomNavigationView) liveMain.ui(R.id.bottomNav)).getBadge(R.id.nav_settings));
            });
        } finally {
            instrumentation.removeMonitor(aboutMonitor);
            GmsFreezeGuard.hyperOsOverrideForTest = null;
            GmsFreezeGuard.gmsAvailableOverrideForTest = null;
            GmsFreezeGuard.gmsListedOverrideForTest = null;
            if (main != null) {
                MainActivity toFinish = main;
                instrumentation.runOnMainSync(() -> {
                    if (!toFinish.isFinishing() && !toFinish.isDestroyed()) toFinish.finish();
                    PushRuntime.resetMonitoringForTest(context);
                });
            } else {
                instrumentation.runOnMainSync(() -> PushRuntime.resetMonitoringForTest(context));
            }
            UpdateRuntime.resetForTest(context);
            DiagnosticPreferences.prefs(context).edit().clear().commit();
        }
    }

    @Test
    public void mainActivityUpdateDialogSupportsInPlaceDownloadPermissionContinuationAndInstallerHandoff()
            throws Exception {
        DiagnosticPreferences.prefs(context).edit().clear().commit();
        UpdateRuntime.resetForTest(context);
        File updatesDir = UpdateInstaller.updatesDir(context);
        assertTrue(updatesDir.exists() || updatesDir.mkdirs());
        File stagedApk = new File(updatesDir, "Vigil-v9.9.0-main-test.apk");
        byte[] fakePayload = "fake-main-apk-bytes".getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream out = new FileOutputStream(stagedApk)) {
            out.write(fakePayload);
        }
        String stagedSha = "a5d936c33c20b9f681b47e2ff3219f1f58a542f0d92097319d4be3c233f4a130";
        UpdateChecker.ReleaseInfo release = new UpdateChecker.ReleaseInfo(
                "v9.9.0",
                "Vigil v9.9.0",
                "In-place MainActivity update test.",
                "https://github.com/qhsailing/vigil/releases/tag/v9.9.0",
                "https://github.com/qhsailing/vigil/releases/download/v9.9.0/Vigil.apk",
                1_800_000L,
                stagedSha);
        UpdateRuntime.checkRunnerForTest = (app, currentVersion) ->
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, release);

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
        MainActivity main = null;
        try {
            instrumentation.runOnMainSync(() -> PushRuntime.setMonitoringEnabledForTest(context, false));
            main = (MainActivity) instrumentation.startActivitySync(
                    new Intent(context, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            PushDashboardTest.awaitApps(main);
            final MainActivity initialMain = main;

            awaitDialogLaidOut(() -> initialMain.activeUpdateDialog,
                    DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE);
            instrumentation.runOnMainSync(() -> {
                AboutActivity.canRequestInstallsOverrideForTest = Boolean.FALSE;
                initialMain.updateDownloaderForTest = (app, info, listener, cancel) -> {
                    listener.onProgress(900_000L, 1_800_000L);
                    listener.onVerifying();
                    UpdateInstaller.protectFile(stagedApk);
                    return UpdateInstaller.DownloadResult.success(stagedApk, stagedSha, fakePayload.length);
                };
                initialMain.activeUpdateDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });

            awaitDialogLaidOut(() -> initialMain.activeInstallPermissionDialog,
                    DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE);
            instrumentation.runOnMainSync(() ->
                    initialMain.activeInstallPermissionDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick());
            instrumentation.waitForIdleSync();
            assertEquals(1, intercepted.size());
            assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, intercepted.get(0).getAction());

            // Recreate MainActivity while install permission is pending; continuation must survive and launch installer.
            Instrumentation.ActivityMonitor recreateMonitor = instrumentation.addMonitor(
                    MainActivity.class.getName(), null, false);
            try {
                instrumentation.runOnMainSync(initialMain::recreate);
                Activity recreated = instrumentation.waitForMonitorWithTimeout(recreateMonitor, 10000);
                assertTrue("Recreated MainActivity did not resume", recreated instanceof MainActivity);
                main = (MainActivity) recreated;
            } finally {
                instrumentation.removeMonitor(recreateMonitor);
            }
            final MainActivity liveMain = main;
            awaitDialogLaidOut(() -> liveMain.activeInstallPermissionDialog,
                    DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE);
            instrumentation.runOnMainSync(() -> {
                AboutActivity.canRequestInstallsOverrideForTest = Boolean.TRUE;
                liveMain.updateVerifierForTest = (app, file, expectedSha) ->
                        stagedApk.getName().equals(file.getName()) && stagedSha.equals(expectedSha);
                instrumentation.callActivityOnPause(liveMain);
                instrumentation.callActivityOnResume(liveMain);
            });
            awaitCondition(() -> intercepted.size() >= 2);
            Intent installIntent = intercepted.get(1);
            assertEquals(Intent.ACTION_VIEW, installIntent.getAction());
            assertEquals(UpdateInstaller.APK_MIME_TYPE, installIntent.getType());
            assertNotNull(installIntent.getComponent());
            assertNull("Launch auto-prompt must not reappear during install continuation",
                    liveMain.activeUpdateDialog);
        } finally {
            instrumentation.removeMonitor(monitor);
            AboutActivity.canRequestInstallsOverrideForTest = null;
            UpdateInstaller.releaseAndDeleteFile(stagedApk);
            if (main != null) {
                MainActivity toFinish = main;
                instrumentation.runOnMainSync(() -> {
                    if (!toFinish.isFinishing() && !toFinish.isDestroyed()) toFinish.finish();
                    PushRuntime.resetMonitoringForTest(context);
                });
            } else {
                instrumentation.runOnMainSync(() -> PushRuntime.resetMonitoringForTest(context));
            }
            UpdateRuntime.resetForTest(context);
            DiagnosticPreferences.prefs(context).edit().clear().commit();
        }
    }

    @Test
    public void aboutUpdateDotsDoNotClipOrEllipsizeOnCompactLargeFontAndRtl() {
        Locale[] locales = { Locale.US, new Locale("ar") };
        for (Locale locale : locales) {
            Configuration compactConfig = new Configuration(context.getResources().getConfiguration());
            compactConfig.screenWidthDp = 320;
            compactConfig.smallestScreenWidthDp = 320;
            compactConfig.fontScale = 1.3f;
            compactConfig.setLocale(locale);
            compactConfig.setLayoutDirection(locale);
            Context compactContext = context.createConfigurationContext(compactConfig);
            compactContext.setTheme(R.style.AppTheme);
            int widthPx = Math.round(320 * compactContext.getResources().getDisplayMetrics().density);
            boolean rtl = compactConfig.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;

            // 1. Settings -> About card with update red dot visible.
            View settingsRoot = LayoutInflater.from(compactContext).inflate(R.layout.tab_settings, null);
            settingsRoot.setVisibility(View.VISIBLE);
            settingsRoot.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
            View aboutCard = settingsRoot.findViewById(R.id.aboutCard);
            TextView aboutTitle = settingsRoot.findViewById(R.id.aboutCardTitle);
            TextView aboutSummary = settingsRoot.findViewById(R.id.aboutVersionSummary);
            View aboutDot = settingsRoot.findViewById(R.id.aboutUpdateDot);
            View aboutChevron = settingsRoot.findViewById(R.id.aboutChevron);
            aboutSummary.setText(compactContext.getString(R.string.about_entry_summary,
                    compactContext.getString(R.string.app_name),
                    BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
            aboutDot.setVisibility(View.VISIBLE);
            measureLayoutForCompactCheck(settingsRoot, widthPx);
            assertTrue(aboutCard.getMeasuredWidth() <= widthPx);
            assertTrue(aboutDot.getWidth() > 0 && aboutDot.getHeight() > 0);
            assertTrue(aboutChevron.getWidth() > 0 && aboutChevron.getHeight() > 0);
            assertFalse("About card dot must not overlap chevron",
                    Rect.intersects(boundsIn(settingsRoot, aboutDot), boundsIn(settingsRoot, aboutChevron)));
            assertFalse("About card dot must not overlap summary text",
                    Rect.intersects(boundsIn(settingsRoot, aboutDot), boundsIn(settingsRoot, aboutSummary)));
            assertNoEllipsis(aboutTitle);
            assertNoEllipsis(aboutSummary);

            // 2. AboutActivity hero card with logo update red dot, update status, and details button visible.
            View aboutRoot = LayoutInflater.from(compactContext).inflate(R.layout.activity_about, null);
            aboutRoot.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
            View logoContainer = aboutRoot.findViewById(R.id.aboutLogoContainer);
            View logoImage = aboutRoot.findViewById(R.id.aboutLogoImage);
            View logoDot = aboutRoot.findViewById(R.id.aboutLogoUpdateDot);
            TextView versionText = aboutRoot.findViewById(R.id.aboutVersionText);
            TextView statusText = aboutRoot.findViewById(R.id.updateStatusText);
            Button checkBtn = aboutRoot.findViewById(R.id.checkUpdateBtn);
            Button detailsBtn = aboutRoot.findViewById(R.id.viewUpdateDetailsBtn);
            versionText.setText(compactContext.getString(R.string.about_version_format,
                    BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
            statusText.setText(compactContext.getString(R.string.about_update_available, "v9.9.0"));
            detailsBtn.setVisibility(View.VISIBLE);
            logoDot.setVisibility(View.VISIBLE);
            measureLayoutForCompactCheck(aboutRoot, widthPx);

            Rect containerRect = boundsIn(aboutRoot, logoContainer);
            Rect dotRect = boundsIn(aboutRoot, logoDot);
            Rect imageRect = boundsIn(aboutRoot, logoImage);
            assertTrue("Logo dot must have positive dimensions", dotRect.width() > 0 && dotRect.height() > 0);
            assertTrue("Logo dot must stay unclipped inside logo container", containerRect.contains(dotRect));
            if (rtl) {
                assertTrue("Logo dot must mirror to top-left in RTL", dotRect.left <= imageRect.left);
            } else {
                assertTrue("Logo dot must sit at top-right in LTR", dotRect.right >= imageRect.right);
            }
            assertNoEllipsis(versionText);
            assertNoEllipsis(statusText);
            assertNoEllipsis(checkBtn);
            assertNoEllipsis(detailsBtn);
        }
    }

    @Test
    public void recreateDuringInFlightAutoCheckAndAboutTopResumeDeliverPromptOnce() throws Exception {
        DiagnosticPreferences.prefs(context).edit().clear().commit();
        UpdateRuntime.resetForTest(context);
        String sampleSha = "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68";
        UpdateChecker.ReleaseInfo newerRelease = new UpdateChecker.ReleaseInfo(
                "v9.8.5",
                "Vigil v9.8.5",
                "## 更新内容\n\n- 重建与栈顶恢复均不漏弹。",
                "https://github.com/qhsailing/vigil/releases/tag/v9.8.5",
                "https://github.com/qhsailing/vigil/releases/download/v9.8.5/Vigil.apk",
                1_887_436L,
                sampleSha);
        CountDownLatch checkStarted = new CountDownLatch(1);
        CountDownLatch allowFinish = new CountDownLatch(1);
        AtomicReference<UpdateChecker.Result> runnerResult = new AtomicReference<>(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, newerRelease));
        UpdateRuntime.checkRunnerForTest = (app, currentVersion) -> {
            checkStarted.countDown();
            try {
                allowFinish.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) { }
            return runnerResult.get();
        };

        MainActivity main = null;
        try {
            instrumentation.runOnMainSync(() -> PushRuntime.setMonitoringEnabledForTest(context, false));
            main = (MainActivity) instrumentation.startActivitySync(
                    new Intent(context, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            assertTrue("Launch auto-check should begin on worker", checkStarted.await(5, TimeUnit.SECONDS));

            // 1. Complete the auto-check so its main-thread callback is queued BEFORE oldMain.recreate()'s
            //    onPause() runs; oldMain must not consume the prompt and recreated MainActivity must show it.
            Instrumentation.ActivityMonitor recreateMonitor = instrumentation.addMonitor(
                    MainActivity.class.getName(), null, false);
            try {
                final MainActivity oldMain = main;
                instrumentation.runOnMainSync(() -> {
                    allowFinish.countDown();
                    UpdateRuntime.awaitWorkerIdleForTest();
                    oldMain.recreate();
                });
                Activity recreated = instrumentation.waitForMonitorWithTimeout(recreateMonitor, 10000);
                assertTrue("Recreated MainActivity must resume", recreated instanceof MainActivity);
                main = (MainActivity) recreated;
            } finally {
                instrumentation.removeMonitor(recreateMonitor);
            }
            final MainActivity liveMain = main;
            awaitDialogLaidOut(() -> liveMain.activeUpdateDialog,
                    DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE);
            instrumentation.runOnMainSync(() ->
                    liveMain.activeUpdateDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick());
            instrumentation.waitForIdleSync();

            // 2. Open About with pending update cached, then trigger a manual OFFLINE check:
            //    logo dot & "View update details" must stay available alongside the offline notice.
            Instrumentation.ActivityMonitor aboutMonitor = instrumentation.addMonitor(
                    AboutActivity.class.getName(), null, false);
            try {
                instrumentation.runOnMainSync(() -> {
                    liveMain.selectTab(R.id.nav_settings);
                    liveMain.ui(R.id.aboutCard).performClick();
                });
                Activity launched = instrumentation.waitForMonitorWithTimeout(aboutMonitor, 10000);
                assertTrue("Expected AboutActivity to open", launched instanceof AboutActivity);
                aboutActivity = (AboutActivity) launched;
            } finally {
                instrumentation.removeMonitor(aboutMonitor);
            }
            final AboutActivity liveAbout = aboutActivity;
            UpdateRuntime.checkRunnerForTest = (app, currentVersion) -> UpdateChecker.Result.offline();
            instrumentation.runOnMainSync(() -> liveAbout.ui(R.id.checkUpdateBtn).performClick());
            awaitCondition(() -> {
                String text = ((TextView) liveAbout.ui(R.id.updateStatusText)).getText().toString();
                return text.contains(context.getString(R.string.about_update_offline));
            });
            instrumentation.runOnMainSync(() -> {
                String text = ((TextView) liveAbout.ui(R.id.updateStatusText)).getText().toString();
                assertEquals(
                        context.getString(R.string.about_update_available_refresh_failed,
                                "v9.8.5", context.getString(R.string.about_update_offline)),
                        text);
                assertEquals("Logo red dot must stay visible on transient offline check",
                        View.VISIBLE, liveAbout.ui(R.id.aboutLogoUpdateDot).getVisibility());
                assertEquals("Details button must stay available when cached update remains valid",
                        View.VISIBLE, liveAbout.ui(R.id.viewUpdateDetailsBtn).getVisibility());
                liveAbout.ui(R.id.viewUpdateDetailsBtn).performClick();
                assertNotNull(liveAbout.activeUpdateDialog);
                assertTrue(liveAbout.activeUpdateDialog.isShowing());
                liveAbout.activeUpdateDialog.dismiss();
            });
            instrumentation.waitForIdleSync();

            // 3. New foreground session (past the 15s recent-check reuse window) resuming directly onto About
            //    on top of the task stack runs auto-check and updates About immediately when UP_TO_DATE is confirmed.
            UpdateChecker.ReleaseInfo currentRelease = new UpdateChecker.ReleaseInfo(
                    "v" + BuildConfig.VERSION_NAME,
                    "Vigil v" + BuildConfig.VERSION_NAME,
                    "",
                    UpdateChecker.RELEASES_URL,
                    null,
                    -1L);
            UpdateRuntime.checkRunnerForTest = (app, currentVersion) ->
                    new UpdateChecker.Result(UpdateChecker.Status.UP_TO_DATE, currentRelease);
            instrumentation.runOnMainSync(() -> {
                UpdateRuntime.clearRecentCheckCacheForTest();
                UpdateRuntime.startExplicitSessionForTest();
                instrumentation.callActivityOnPause(liveAbout);
                instrumentation.callActivityOnResume(liveAbout);
            });
            awaitCondition(() -> liveAbout.ui(R.id.aboutLogoUpdateDot).getVisibility() == View.GONE
                    && liveAbout.ui(R.id.viewUpdateDetailsBtn).getVisibility() == View.GONE);
            instrumentation.runOnMainSync(() ->
                    assertEquals(context.getString(R.string.about_update_up_to_date, BuildConfig.VERSION_NAME),
                            ((TextView) liveAbout.ui(R.id.updateStatusText)).getText().toString()));

            // 4. While About is stopped showing UP_TO_DATE, a newer release arrives in runtime;
            //    returning to onStart() must sync About to UPDATE_AVAILABLE with logo dot & details button.
            instrumentation.runOnMainSync(() -> {
                instrumentation.callActivityOnPause(liveAbout);
                instrumentation.callActivityOnStop(liveAbout);
            });
            UpdateRuntime.checkRunnerForTest = (app, currentVersion) ->
                    new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, newerRelease);
            UpdateRuntime.checkManually(context, (res, sid) -> { });
            UpdateRuntime.awaitWorkerIdleForTest();
            instrumentation.runOnMainSync(() -> {
                instrumentation.callActivityOnRestart(liveAbout);
                instrumentation.callActivityOnStart(liveAbout);
                instrumentation.callActivityOnResume(liveAbout);
                assertEquals(View.VISIBLE, liveAbout.ui(R.id.aboutLogoUpdateDot).getVisibility());
                assertEquals(View.VISIBLE, liveAbout.ui(R.id.viewUpdateDetailsBtn).getVisibility());
                assertEquals(context.getString(R.string.about_update_available, "v9.8.5"),
                        ((TextView) liveAbout.ui(R.id.updateStatusText)).getText().toString());
            });
        } finally {
            allowFinish.countDown();
            if (aboutActivity != null) {
                AboutActivity toFinishAbout = aboutActivity;
                aboutActivity = null;
                instrumentation.runOnMainSync(() -> {
                    if (!toFinishAbout.isFinishing() && !toFinishAbout.isDestroyed()) toFinishAbout.finish();
                });
            }
            if (main != null) {
                MainActivity toFinishMain = main;
                instrumentation.runOnMainSync(() -> {
                    if (!toFinishMain.isFinishing() && !toFinishMain.isDestroyed()) toFinishMain.finish();
                    PushRuntime.resetMonitoringForTest(context);
                });
            } else {
                instrumentation.runOnMainSync(() -> PushRuntime.resetMonitoringForTest(context));
            }
            UpdateRuntime.resetForTest(context);
            DiagnosticPreferences.prefs(context).edit().clear().commit();
        }
    }

    @Test
    public void dismissedPromptStaysQuietAcrossShortSwitchAndInFlightManualCheckWinsOverRecentCache()
            throws Exception {
        DiagnosticPreferences.prefs(context).edit().clear().commit();
        UpdateRuntime.resetForTest(context);
        String sampleSha = "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68";
        UpdateChecker.ReleaseInfo newerRelease = new UpdateChecker.ReleaseInfo(
                "v9.8.6",
                "Vigil v9.8.6",
                "Short switch & in-flight precedence test.",
                "https://github.com/qhsailing/vigil/releases/tag/v9.8.6",
                "https://github.com/qhsailing/vigil/releases/download/v9.8.6/Vigil.apk",
                1_887_436L,
                sampleSha);
        UpdateRuntime.checkRunnerForTest = (app, currentVersion) ->
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, newerRelease);

        MainActivity main = null;
        CountDownLatch manualStarted = new CountDownLatch(1);
        CountDownLatch allowManualFinish = new CountDownLatch(1);
        try {
            instrumentation.runOnMainSync(() -> PushRuntime.setMonitoringEnabledForTest(context, false));
            main = (MainActivity) instrumentation.startActivitySync(
                    new Intent(context, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            PushDashboardTest.awaitApps(main);
            final MainActivity liveMain = main;

            // 1. Hot suppress_auto_update_prompt intent dismisses an already-showing auto update dialog.
            awaitDialogLaidOut(() -> liveMain.activeUpdateDialog,
                    DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE);
            instrumentation.runOnMainSync(() -> instrumentation.callActivityOnNewIntent(
                    liveMain,
                    new Intent(context, MainActivity.class)
                            .putExtra(UpdateRuntime.EXTRA_SUPPRESS_AUTO_UPDATE_PROMPT, true)));
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(() ->
                    assertNull("Hot suppress extra must dismiss active auto-update dialog",
                            liveMain.activeUpdateDialog));

            // 2. Simulate leaving the app briefly (< 30m) and returning: dialog must not reopen, dots stay lit.
            instrumentation.runOnMainSync(() -> {
                instrumentation.callActivityOnPause(liveMain);
                instrumentation.callActivityOnStop(liveMain);
            });
            android.os.SystemClock.sleep(150L);
            instrumentation.runOnMainSync(() -> {
                instrumentation.callActivityOnRestart(liveMain);
                instrumentation.callActivityOnStart(liveMain);
                instrumentation.callActivityOnResume(liveMain);
            });
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(() -> {
                assertNull("Short app switch must not re-open dismissed update dialog", liveMain.activeUpdateDialog);
                BottomNavigationView nav = liveMain.ui(R.id.bottomNav);
                assertNotNull("Settings red dot must stay visible after short switch",
                        nav.getBadge(R.id.nav_settings));
                liveMain.selectTab(R.id.nav_settings);
                assertEquals(View.VISIBLE, liveMain.ui(R.id.aboutUpdateDot).getVisibility());
            });

            // 3. Within the 15s recent-check window, start a fresh manual check returning UP_TO_DATE and
            //    open a new session while it is still in flight. Coalescing must win over the stale cache.
            UpdateChecker.ReleaseInfo currentRelease = new UpdateChecker.ReleaseInfo(
                    "v" + BuildConfig.VERSION_NAME,
                    "Vigil v" + BuildConfig.VERSION_NAME,
                    "",
                    UpdateChecker.RELEASES_URL,
                    null,
                    -1L);
            UpdateRuntime.checkRunnerForTest = (app, currentVersion) -> {
                manualStarted.countDown();
                try {
                    allowManualFinish.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) { }
                return new UpdateChecker.Result(UpdateChecker.Status.UP_TO_DATE, currentRelease);
            };
            UpdateRuntime.checkManually(context, (result, sessionId) -> { });
            assertTrue("Manual check should start on worker", manualStarted.await(5, TimeUnit.SECONDS));

            instrumentation.runOnMainSync(() -> {
                UpdateRuntime.startExplicitSessionForTest();
                instrumentation.callActivityOnPause(liveMain);
                instrumentation.callActivityOnResume(liveMain);
                assertNull("Auto-check must wait for in-flight fresh check instead of reusing stale cache",
                        liveMain.activeUpdateDialog);
            });

            allowManualFinish.countDown();
            awaitCondition(() -> liveMain.ui(R.id.aboutUpdateDot).getVisibility() == View.GONE);
            instrumentation.runOnMainSync(() -> {
                assertNull("No dialog should appear once in-flight check confirms UP_TO_DATE",
                        liveMain.activeUpdateDialog);
                assertNull(((BottomNavigationView) liveMain.ui(R.id.bottomNav)).getBadge(R.id.nav_settings));
            });
        } finally {
            allowManualFinish.countDown();
            if (main != null) {
                MainActivity toFinishMain = main;
                instrumentation.runOnMainSync(() -> {
                    if (!toFinishMain.isFinishing() && !toFinishMain.isDestroyed()) toFinishMain.finish();
                    PushRuntime.resetMonitoringForTest(context);
                });
            } else {
                instrumentation.runOnMainSync(() -> PushRuntime.resetMonitoringForTest(context));
            }
            UpdateRuntime.resetForTest(context);
            DiagnosticPreferences.prefs(context).edit().clear().commit();
        }
    }

    private static void measureLayoutForCompactCheck(View root, int widthPx) {
        root.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
    }

    private static Rect boundsIn(View ancestor, View child) {
        Rect rect = new Rect(0, 0, child.getWidth(), child.getHeight());
        ((android.view.ViewGroup) ancestor).offsetDescendantRectToMyCoords(child, rect);
        return rect;
    }

    private static void assertNoEllipsis(TextView tv) {
        assertTrue("Expected positive width for " + tv.getText(), tv.getMeasuredWidth() > 0);
        Layout layout = tv.getLayout();
        assertNotNull("Expected layout for " + tv.getText(), layout);
        for (int line = 0; line < layout.getLineCount(); line++) {
            assertEquals("Text must not ellipsize: " + tv.getText(), 0, layout.getEllipsisCount(line));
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

    @Test
    public void exportLogFromAboutGeneratesRedactedReportCopiesAndSharesTxtViaFileProvider() throws Exception {
        DiagnosticLogCollector.grantReadyOverrideForTest = false;
        DiagnosticLogCollector.networkProbeOverrideForTest = () -> NetworkProbe.State.REACHABLE;
        AtomicReference<Intent> capturedChooser = new AtomicReference<>();
        AtomicBoolean failShare = new AtomicBoolean(false);
        DiagnosticLogExportController.shareLauncherOverrideForTest = (act, chooserIntent) -> {
            if (failShare.get()) {
                throw new ActivityNotFoundException("No share target");
            }
            capturedChooser.set(chooserIntent);
        };
        AtomicInteger saveCalls = new AtomicInteger(0);
        AtomicBoolean failSave = new AtomicBoolean(false);
        AtomicBoolean omitDisplayName = new AtomicBoolean(false);
        AtomicReference<String> capturedSavedText = new AtomicReference<>();
        CountDownLatch saveStarted = new CountDownLatch(1);
        CountDownLatch allowSaveFinish = new CountDownLatch(1);
        DiagnosticLogExportController.downloadsSaverOverrideForTest = (appCtx, logText, exportedAtMs, zone) -> {
            int call = saveCalls.incrementAndGet();
            capturedSavedText.set(logText);
            if (call == 1) {
                saveStarted.countDown();
                try {
                    allowSaveFinish.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failSave.get()) {
                throw new java.io.IOException("Simulated MediaStore failure");
            }
            String name = omitDisplayName.get() ? null : "vigil-log-20261212-221500.txt";
            return new DiagnosticLogStore.SavedDownload(Uri.EMPTY, name);
        };

        AboutActivity activity = launchAbout();
        instrumentation.runOnMainSync(() -> {
            View row = activity.ui(R.id.aboutExportLogRow);
            assertNotNull(row);
            row.performClick();
            // Duplicate tap while active must be ignored.
            row.performClick();
        });

        awaitCondition(() -> {
            com.google.android.material.bottomsheet.BottomSheetDialog sheet = activity.logExport.activeResultSheet;
            if (sheet == null || !sheet.isShowing()) return false;
            Button shareBtn = sheet.findViewById(R.id.exportLogShareBtn);
            Button saveBtn = sheet.findViewById(R.id.exportLogSaveBtn);
            Button copyBtn = sheet.findViewById(R.id.exportLogCopyBtn);
            View closeBtn = sheet.findViewById(R.id.exportLogCloseBtn);
            return shareBtn != null && shareBtn.isShown() && shareBtn.getWidth() > 0 && shareBtn.getHeight() > 0
                    && saveBtn != null && saveBtn.isShown() && saveBtn.getWidth() > 0 && saveBtn.getHeight() > 0
                    && copyBtn != null && copyBtn.isShown() && copyBtn.getWidth() > 0 && copyBtn.getHeight() > 0
                    && closeBtn != null && closeBtn.isShown() && closeBtn.getWidth() > 0;
        });

        AtomicReference<String> previewRef = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            com.google.android.material.bottomsheet.BottomSheetDialog sheet = activity.logExport.activeResultSheet;
            assertNotNull(sheet);
            View dragHandle = sheet.findViewById(R.id.exportLogDragHandle);
            TextView title = sheet.findViewById(R.id.exportLogSheetTitle);
            Button shareBtn = sheet.findViewById(R.id.exportLogShareBtn);
            Button saveBtn = sheet.findViewById(R.id.exportLogSaveBtn);
            Button copyBtn = sheet.findViewById(R.id.exportLogCopyBtn);
            View closeBtn = sheet.findViewById(R.id.exportLogCloseBtn);
            TextView feedback = sheet.findViewById(R.id.exportLogFeedbackText);
            TextView preview = sheet.findViewById(R.id.exportLogPreviewText);
            assertNotNull(dragHandle);
            assertNotNull(title);
            assertNotNull(shareBtn);
            assertNotNull(saveBtn);
            assertNotNull(copyBtn);
            assertNotNull(closeBtn);
            assertNotNull(feedback);
            assertNotNull(preview);
            assertTrue("Drag handle should be shown", dragHandle.isShown());
            assertEquals(context.getString(R.string.export_log_ready_title), title.getText().toString());
            assertEquals(View.GONE, feedback.getVisibility());

            Rect visibleShare = new Rect();
            Rect visibleSave = new Rect();
            Rect visibleCopy = new Rect();
            assertTrue("Share button should be visible on screen", shareBtn.getGlobalVisibleRect(visibleShare));
            assertEquals("Share button must not be clipped vertically", shareBtn.getHeight(), visibleShare.height());
            assertTrue("Save button should be visible on screen", saveBtn.getGlobalVisibleRect(visibleSave));
            assertEquals("Save button must not be clipped vertically", saveBtn.getHeight(), visibleSave.height());
            assertTrue("Copy button should be visible on screen", copyBtn.getGlobalVisibleRect(visibleCopy));
            assertEquals("Copy button must not be clipped vertically", copyBtn.getHeight(), visibleCopy.height());

            String text = preview.getText().toString();
            previewRef.set(text);
            assertTrue(text.contains("=== VIGIL DIAGNOSTIC LOG (v1) ==="));
            assertTrue(text.contains("[SUMMARY / QUICK FLAGS]"));
            assertTrue(text.contains("overview: "));
            assertTrue(text.contains("user_notes: "));
            assertTrue(text.contains("[WATCHED APPS]"));

            // Trigger share via FileProvider (keeps sheet open).
            shareBtn.performClick();
            assertTrue("Sheet should stay open after launching share sheet", sheet.isShowing());
        });

        Intent chooser = capturedChooser.get();
        assertNotNull("Expected chooser intent to be launched", chooser);
        assertEquals(Intent.ACTION_CHOOSER, chooser.getAction());
        assertTrue("Chooser must carry FLAG_GRANT_READ_URI_PERMISSION",
                (chooser.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        assertNotNull("Chooser must carry ClipData for Android 14+ URI grant propagation", chooser.getClipData());
        Intent send = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent.class);
        assertNotNull(send);
        assertEquals(Intent.ACTION_SEND, send.getAction());
        assertEquals("text/plain", send.getType());
        assertTrue((send.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        assertNotNull("Send intent must carry ClipData", send.getClipData());
        Uri uri = IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri.class);
        assertNotNull(uri);
        assertEquals(context.getPackageName() + ".fileprovider", uri.getAuthority());
        assertTrue(uri.toString().contains("/logs/vigil-diagnostic-log-"));

        // Verify FileProvider stream content matches preview text.
        try (InputStream is = context.getContentResolver().openInputStream(uri)) {
            assertNotNull(is);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            assertEquals(previewRef.get(), new String(baos.toByteArray(), StandardCharsets.UTF_8));
        }

        // Verify missing share target shows inline error feedback while keeping sheet open,
        // and copy shows inline confirmation while keeping sheet open until explicitly closed.
        failShare.set(true);
        instrumentation.runOnMainSync(() -> {
            com.google.android.material.bottomsheet.BottomSheetDialog sheet = activity.logExport.activeResultSheet;
            assertNotNull(sheet);
            Button shareBtn = sheet.findViewById(R.id.exportLogShareBtn);
            Button copyBtn = sheet.findViewById(R.id.exportLogCopyBtn);
            View closeBtn = sheet.findViewById(R.id.exportLogCloseBtn);
            TextView feedback = sheet.findViewById(R.id.exportLogFeedbackText);
            assertNotNull(shareBtn);
            assertNotNull(copyBtn);
            assertNotNull(closeBtn);
            assertNotNull(feedback);

            shareBtn.performClick();
            assertTrue("Sheet should stay open on share fallback", sheet.isShowing());
            assertEquals(View.VISIBLE, feedback.getVisibility());
            assertEquals(context.getString(R.string.export_log_share_unavailable), feedback.getText().toString());

            copyBtn.performClick();
            assertTrue("Sheet should stay open after copy so user can inspect feedback or share", sheet.isShowing());
            assertEquals(View.VISIBLE, feedback.getVisibility());
            assertEquals(context.getString(R.string.export_log_copied), feedback.getText().toString());

            ClipboardManager cm = context.getSystemService(ClipboardManager.class);
            assertNotNull(cm);
            ClipData clip = cm.getPrimaryClip();
            assertNotNull(clip);
            assertTrue(clip.getItemCount() > 0);
            assertEquals(previewRef.get(), clip.getItemAt(0).getText().toString());

            // Verify Save to Downloads disables duplicate taps while saving, shows filename on success,
            // and reports inline error on failure without closing the sheet.
            Button saveBtn = sheet.findViewById(R.id.exportLogSaveBtn);
            assertNotNull(saveBtn);
            saveBtn.performClick();
            assertFalse("Save button must disable while write is in-flight", saveBtn.isEnabled());
            saveBtn.performClick();
        });
        assertTrue("Expected DownloadsSaver to start", saveStarted.await(3, TimeUnit.SECONDS));
        allowSaveFinish.countDown();
        awaitCondition(() -> {
            com.google.android.material.bottomsheet.BottomSheetDialog sheet = activity.logExport.activeResultSheet;
            if (sheet == null || !sheet.isShowing()) return false;
            Button saveBtn = sheet.findViewById(R.id.exportLogSaveBtn);
            TextView feedback = sheet.findViewById(R.id.exportLogFeedbackText);
            return saveBtn != null && saveBtn.isEnabled()
                    && feedback != null && feedback.getVisibility() == View.VISIBLE
                    && context.getString(R.string.export_log_saved, "vigil-log-20261212-221500.txt")
                            .equals(feedback.getText().toString());
        });
        DiagnosticLogExportController.awaitPendingSavesForTest();
        assertEquals("Duplicate tap while saving must be dropped rather than queued", 1, saveCalls.get());
        assertEquals(previewRef.get(), capturedSavedText.get());

        // Verify null displayName after successful publish shows generic confirmation without fabricating a filename.
        omitDisplayName.set(true);
        instrumentation.runOnMainSync(() -> {
            com.google.android.material.bottomsheet.BottomSheetDialog sheet = activity.logExport.activeResultSheet;
            assertNotNull(sheet);
            sheet.findViewById(R.id.exportLogSaveBtn).performClick();
        });
        awaitCondition(() -> {
            com.google.android.material.bottomsheet.BottomSheetDialog sheet = activity.logExport.activeResultSheet;
            if (sheet == null || !sheet.isShowing()) return false;
            Button saveBtn = sheet.findViewById(R.id.exportLogSaveBtn);
            TextView feedback = sheet.findViewById(R.id.exportLogFeedbackText);
            return saveBtn != null && saveBtn.isEnabled()
                    && feedback != null && feedback.getVisibility() == View.VISIBLE
                    && context.getString(R.string.export_log_saved_generic).equals(feedback.getText().toString());
        });
        DiagnosticLogExportController.awaitPendingSavesForTest();
        assertEquals(2, saveCalls.get());

        omitDisplayName.set(false);
        failSave.set(true);
        instrumentation.runOnMainSync(() -> {
            com.google.android.material.bottomsheet.BottomSheetDialog sheet = activity.logExport.activeResultSheet;
            assertNotNull(sheet);
            sheet.findViewById(R.id.exportLogSaveBtn).performClick();
        });
        awaitCondition(() -> {
            com.google.android.material.bottomsheet.BottomSheetDialog sheet = activity.logExport.activeResultSheet;
            if (sheet == null || !sheet.isShowing()) return false;
            Button saveBtn = sheet.findViewById(R.id.exportLogSaveBtn);
            TextView feedback = sheet.findViewById(R.id.exportLogFeedbackText);
            return saveBtn != null && saveBtn.isEnabled()
                    && feedback != null && feedback.getVisibility() == View.VISIBLE
                    && context.getString(R.string.export_log_save_failed).equals(feedback.getText().toString());
        });
        DiagnosticLogExportController.awaitPendingSavesForTest();
        assertEquals("Exactly 3 distinct save actions should have executed", 3, saveCalls.get());

        instrumentation.runOnMainSync(() -> {
            com.google.android.material.bottomsheet.BottomSheetDialog sheet = activity.logExport.activeResultSheet;
            assertNotNull(sheet);
            assertTrue("Sheet should remain open until explicitly dismissed", sheet.isShowing());
            sheet.findViewById(R.id.exportLogCloseBtn).performClick();
        });
        awaitCondition(() -> activity.logExport.activeResultSheet == null);
    }

    @Test
    public void exportLogSaveToDownloadsWritesReadableFileAndDisambiguatesCollisions() throws Exception {
        // Verify sync error classifier only tolerates unsupported-fd errnos and propagates real I/O failures.
        java.io.SyncFailedException einval = new java.io.SyncFailedException("fsync failed");
        einval.initCause(new android.system.ErrnoException("fsync", android.system.OsConstants.EINVAL));
        java.io.SyncFailedException eopnotsupp = new java.io.SyncFailedException("fsync failed");
        eopnotsupp.initCause(new android.system.ErrnoException("fsync", android.system.OsConstants.EOPNOTSUPP));
        java.io.SyncFailedException enosys = new java.io.SyncFailedException("fsync failed");
        enosys.initCause(new android.system.ErrnoException("fsync", android.system.OsConstants.ENOSYS));
        java.io.SyncFailedException enospc = new java.io.SyncFailedException("fsync failed");
        enospc.initCause(new android.system.ErrnoException("fsync", android.system.OsConstants.ENOSPC));
        java.io.SyncFailedException eio = new java.io.SyncFailedException("fsync failed");
        eio.initCause(new android.system.ErrnoException("fsync", android.system.OsConstants.EIO));
        java.io.SyncFailedException erofs = new java.io.SyncFailedException("fsync failed");
        erofs.initCause(new android.system.ErrnoException("fsync", android.system.OsConstants.EROFS));
        assertTrue(DiagnosticLogStore.isUnsupportedSyncError(einval));
        assertTrue(DiagnosticLogStore.isUnsupportedSyncError(eopnotsupp));
        assertTrue(DiagnosticLogStore.isUnsupportedSyncError(enosys));
        assertFalse(DiagnosticLogStore.isUnsupportedSyncError(enospc));
        assertFalse(DiagnosticLogStore.isUnsupportedSyncError(eio));
        assertFalse(DiagnosticLogStore.isUnsupportedSyncError(erofs));
        assertFalse(DiagnosticLogStore.isUnsupportedSyncError(new java.io.IOException("generic")));

        long fixedMs = java.time.Instant.parse("2026-12-12T14:15:30Z").toEpochMilli();
        String firstBody = "=== VIGIL DIAGNOSTIC LOG (v1) ===\nfirst-save-payload\n";
        String secondBody = "=== VIGIL DIAGNOSTIC LOG (v1) ===\nsecond-save-payload\n";
        DiagnosticLogStore.SavedDownload first = null;
        DiagnosticLogStore.SavedDownload second = null;
        try {
            first = DiagnosticLogStore.saveLogToDownloads(
                    context, firstBody, fixedMs, java.time.ZoneOffset.UTC);
            assertNotNull(first);
            assertNotNull(first.uri());
            assertNotNull(first.displayName());
            assertTrue("Expected vigil-log filename, got: " + first.displayName(),
                    first.displayName().startsWith("vigil-log-20261212-141530")
                            && first.displayName().endsWith(".txt"));
            assertEquals(firstBody, readUriUtf8(first.uri()));
            assertEquals(0, queryMediaStoreInt(first.uri(), MediaStore.MediaColumns.IS_PENDING));

            second = DiagnosticLogStore.saveLogToDownloads(
                    context, secondBody, fixedMs, java.time.ZoneOffset.UTC);
            assertNotNull(second);
            assertNotNull(second.uri());
            assertNotEquals("Second save must allocate a distinct MediaStore URI", first.uri(), second.uri());
            assertNotEquals("Same-second collision must report MediaStore disambiguated display name",
                    first.displayName(), second.displayName());
            assertEquals(secondBody, readUriUtf8(second.uri()));
            assertEquals(0, queryMediaStoreInt(second.uri(), MediaStore.MediaColumns.IS_PENDING));
        } finally {
            if (first != null && first.uri() != null) {
                context.getContentResolver().delete(first.uri(), null, null);
            }
            if (second != null && second.uri() != null) {
                context.getContentResolver().delete(second.uri(), null, null);
            }
        }
    }

    private String readUriUtf8(Uri uri) throws Exception {
        try (InputStream is = context.getContentResolver().openInputStream(uri)) {
            assertNotNull("Expected readable MediaStore stream for " + uri, is);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private int queryMediaStoreInt(Uri uri, String column) {
        try (Cursor cursor = context.getContentResolver().query(uri, new String[] { column }, null, null, null)) {
            assertNotNull("Expected MediaStore cursor for " + uri, cursor);
            assertTrue("Expected row for " + uri, cursor.moveToFirst());
            int idx = cursor.getColumnIndex(column);
            assertTrue("Missing column " + column, idx >= 0);
            return cursor.getInt(idx);
        }
    }

    @Test
    public void exportLogFromSettingsWorksWithoutGrantsCancelsOnStopAndFitsCompact320dp() throws Exception {
        DiagnosticLogCollector.grantReadyOverrideForTest = false;
        DiagnosticLogCollector.networkProbeOverrideForTest = () -> NetworkProbe.State.REACHABLE;
        MainActivity main = (MainActivity) instrumentation.startActivitySync(
                new Intent(context, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        instrumentation.waitForIdleSync();
        try {
            instrumentation.runOnMainSync(() -> {
                BottomNavigationView nav = main.ui(R.id.bottomNav);
                nav.setSelectedItemId(R.id.nav_settings);
                View exportBtn = main.ui(R.id.settingsExportLogBtn);
                assertNotNull(exportBtn);
                exportBtn.performClick();
            });

            awaitCondition(() -> {
                com.google.android.material.bottomsheet.BottomSheetDialog sheet = main.logExport.activeResultSheet;
                if (sheet == null || !sheet.isShowing()) return false;
                Button shareBtn = sheet.findViewById(R.id.exportLogShareBtn);
                return shareBtn != null && shareBtn.isShown() && shareBtn.getWidth() > 0;
            });

            instrumentation.runOnMainSync(() -> {
                com.google.android.material.bottomsheet.BottomSheetDialog sheet = main.logExport.activeResultSheet;
                assertNotNull(sheet);
                TextView tip = sheet.findViewById(R.id.exportLogWatchTipText);
                assertNotNull(tip);
                String tipText = tip.getText().toString();
                assertEquals("Ungranted + 0 watched must show combined diagnostic access & watched tip",
                        context.getString(R.string.export_log_ungranted_empty_tip), tipText);
                TextView preview = sheet.findViewById(R.id.exportLogPreviewText);
                assertNotNull(preview);
                String text = preview.getText().toString();
                assertTrue(text.contains("DIAGNOSTIC_ACCESS_NOT_GRANTED"));
                assertTrue(text.contains("gcm_dump_status: not_granted"));
                sheet.dismiss();
            });

            // Verify in-flight dump cancels cleanly on stop without leaving dialogs behind.
            CountDownLatch dumpStarted = new CountDownLatch(1);
            CountDownLatch cancelledObserved = new CountDownLatch(1);
            DiagnosticLogCollector.grantReadyOverrideForTest = true;
            DiagnosticLogCollector.dumpRunnerOverrideForTest = new DiagnosticLogCollector.DumpRunner() {
                private <T> DiagnosticLogFormatter.SourceResult<T> blockUntilCancel(
                        BoundedDumpProcess.CancelSignal cancel) {
                    dumpStarted.countDown();
                    long deadline = android.os.SystemClock.elapsedRealtime() + 4000L;
                    while (android.os.SystemClock.elapsedRealtime() < deadline) {
                        if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) {
                            cancelledObserved.countDown();
                            return DiagnosticLogFormatter.SourceResult.of(
                                    DiagnosticLogFormatter.SourceStatus.CANCELLED, null, 0L);
                        }
                        android.os.SystemClock.sleep(20L);
                    }
                    return DiagnosticLogFormatter.SourceResult.of(
                            DiagnosticLogFormatter.SourceStatus.TIMEOUT, null, 4000L);
                }

                @Override public DiagnosticLogFormatter.SourceResult<GcmDiagnosticDumpParser.Report> dumpGcm(
                        int userId, Set<String> watched, long now, ZoneId zone, BoundedDumpProcess.CancelSignal c) {
                    return blockUntilCancel(c);
                }
                @Override public DiagnosticLogFormatter.SourceResult<ConnectivityDumpParser.Report> dumpConnectivity(
                        BoundedDumpProcess.CancelSignal c) { return blockUntilCancel(c); }
                @Override public DiagnosticLogFormatter.SourceResult<ContentSyncDumpParser.Report> dumpContent(
                        int userId, Set<String> watched, BoundedDumpProcess.CancelSignal c) { return blockUntilCancel(c); }
                @Override public DiagnosticLogFormatter.SourceResult<NotificationDumpParser.Report> dumpNotification(
                        int userId, Set<String> watched, BoundedDumpProcess.CancelSignal c) { return blockUntilCancel(c); }
                @Override public DiagnosticLogFormatter.SourceResult<NetPolicyDumpParser.Report> dumpNetPolicy(
                        Set<Integer> targetUids, BoundedDumpProcess.CancelSignal c) { return blockUntilCancel(c); }
                @Override public DiagnosticLogFormatter.SourceResult<GreezerParser.MultiUidReport> dumpGreezer(
                        Set<Integer> targetUids, long now, ZoneId zone, boolean isHyperOs, BoundedDumpProcess.CancelSignal c) {
                    return blockUntilCancel(c);
                }
                @Override public DiagnosticLogFormatter.SourceResult<DeviceIdleParser.DeepDozeInfo> dumpDeviceIdle(
                        BoundedDumpProcess.CancelSignal c) { return blockUntilCancel(c); }
            };

            instrumentation.runOnMainSync(() -> main.ui(R.id.settingsExportLogBtn).performClick());
            assertTrue("Expected blocking dump runner to start", dumpStarted.await(3, TimeUnit.SECONDS));
            instrumentation.runOnMainSync(() -> main.logExport.onStop());
            assertTrue("Expected cancel signal to propagate onStop", cancelledObserved.await(3, TimeUnit.SECONDS));
            instrumentation.runOnMainSync(() -> {
                assertFalse("Controller must not remain busy after stop", main.logExport.hasActiveDialogOrWork());
                assertTrue("Export button must be re-enabled after cancel",
                        main.ui(R.id.settingsExportLogBtn).isEnabled());
            });

            // Verify 320dp + 1.3x compact layout for export bottom sheet in English, zh-CN, zh-TW.
            for (Locale locale : new Locale[]{Locale.US, Locale.SIMPLIFIED_CHINESE, Locale.TRADITIONAL_CHINESE}) {
                Configuration config = new Configuration(context.getResources().getConfiguration());
                config.setLocale(locale);
                config.fontScale = 1.3f;
                config.screenWidthDp = 320;
                Context compactCtx = context.createConfigurationContext(config);
                compactCtx.setTheme(R.style.AppTheme);
                float density = compactCtx.getResources().getDisplayMetrics().density;
                int widthSpec = View.MeasureSpec.makeMeasureSpec(Math.round(320 * density), View.MeasureSpec.EXACTLY);
                int heightSpec = View.MeasureSpec.makeMeasureSpec(Math.round(520 * density), View.MeasureSpec.AT_MOST);

                View sheetView = LayoutInflater.from(compactCtx).inflate(R.layout.bottom_sheet_export_log, null);
                TextView title = sheetView.findViewById(R.id.exportLogSheetTitle);
                TextView notice = sheetView.findViewById(R.id.exportLogNoticeText);
                TextView tip = sheetView.findViewById(R.id.exportLogWatchTipText);
                TextView preview = sheetView.findViewById(R.id.exportLogPreviewText);
                Button shareBtn = sheetView.findViewById(R.id.exportLogShareBtn);
                Button saveBtn = sheetView.findViewById(R.id.exportLogSaveBtn);
                Button copyBtn = sheetView.findViewById(R.id.exportLogCopyBtn);
                TextView feedback = sheetView.findViewById(R.id.exportLogFeedbackText);
                notice.setText(compactCtx.getString(R.string.export_log_redaction_notice));
                tip.setText(compactCtx.getString(R.string.export_log_ungranted_empty_tip));
                preview.setText("=== VIGIL DIAGNOSTIC LOG (v1) ===\nline1\nline2\nline3\nline4\nline5");
                feedback.setText(compactCtx.getString(R.string.export_log_saved, "vigil-log-20261212-221444.txt"));
                feedback.setVisibility(View.VISIBLE);
                sheetView.measure(widthSpec, heightSpec);
                sheetView.layout(0, 0, sheetView.getMeasuredWidth(), sheetView.getMeasuredHeight());
                assertNoEllipsis(title);
                assertNoEllipsis(notice);
                assertNoEllipsis(tip);
                assertNoEllipsis(shareBtn);
                assertNoEllipsis(saveBtn);
                assertNoEllipsis(copyBtn);
                assertNoEllipsis(feedback);
                assertTrue("Scrollable preview region must keep positive height on compact screen",
                        sheetView.findViewById(R.id.exportLogScroll).getHeight() > 0);
            }
        } finally {
            instrumentation.runOnMainSync(() -> {
                if (!main.isFinishing() && !main.isDestroyed()) {
                    main.finish();
                }
            });
            instrumentation.waitForIdleSync();
        }
    }

    @Test
    public void exportLogWithRealDeviceDumpGrantProducesCleanStructuredSectionsWithoutRawLeaks() throws Exception {
        String pkg = context.getPackageName();
        int uid = android.os.Process.myUid();
        int userId = uid / 100000;
        boolean hadDump = context.checkSelfPermission("android.permission.DUMP")
                == PackageManager.PERMISSION_GRANTED;
        boolean hadUsagePerm = context.checkSelfPermission("android.permission.PACKAGE_USAGE_STATS")
                == PackageManager.PERMISSION_GRANTED;
        String origUsageOpMode = queryPackageAppOpMode(userId, pkg, "GET_USAGE_STATS");
        boolean grantedDump = false;
        boolean grantedUsagePerm = false;
        boolean changedUsageOp = false;
        try {
            if (!hadDump) {
                assertShellOk(runShellCommand("pm grant --user " + userId + " " + pkg + " android.permission.DUMP"));
                grantedDump = true;
            }
            if (!hadUsagePerm) {
                assertShellOk(runShellCommand("pm grant --user " + userId + " " + pkg + " android.permission.PACKAGE_USAGE_STATS"));
                grantedUsagePerm = true;
            }
            if (!"allow".equals(origUsageOpMode)) {
                assertShellOk(runShellCommand("appops set --user " + userId + " " + pkg + " GET_USAGE_STATS allow"));
                changedUsageOp = true;
                assertEquals("allow", queryPackageAppOpMode(userId, pkg, "GET_USAGE_STATS"));
            }

            DiagnosticLogCollector.grantReadyOverrideForTest = null;
            DiagnosticLogCollector.dumpRunnerOverrideForTest = null;
            DiagnosticLogCollector.networkProbeOverrideForTest = () -> NetworkProbe.State.REACHABLE;
            DiagnosticLogCollector.CollectionOutput output = DiagnosticLogCollector.collect(
                    context, new BoundedDumpProcess.CancelSignal());
            assertFalse("Collection should not be cancelled", output.cancelled());
            assertNotNull(output.report());
            String text = output.formattedText();
            assertNotNull(text);
            assertTrue(text.contains("=== VIGIL DIAGNOSTIC LOG (v1) ==="));
            assertTrue(text.contains("[SUMMARY / QUICK FLAGS]"));
            assertTrue(text.contains("overview: "));
            assertTrue(text.contains("[DEVICE & VIGIL]"));
            assertTrue(text.contains("diagnostic_access: READY"));
            assertTrue(text.contains("[WATCHED APPS]"));
            assertTrue(text.contains("[FCM CONNECTION & 24H TELEMETRY]"));
            assertTrue(text.contains("[NETWORK & VPN ROUTING]"));
            assertTrue(text.contains("[ACCOUNT SYNC]"));
            assertTrue(text.contains("[HYPEROS FREEZE & DOZE]"));
            assertTrue(text.contains("[NOTIFICATION & DND]"));
            assertFalse("Must not report not_granted when real grants are active",
                    text.contains("DIAGNOSTIC_ACCESS_NOT_GRANTED"));

            // Verify real app-UID dumpsys sources actually succeeded instead of silently failing.
            assertTrue("Expected connectivity dump ok:\n" + text, text.contains("connectivity_dump_status: ok"));
            assertTrue("Expected content dump ok:\n" + text, text.contains("content_dump_status: ok"));
            assertTrue("Expected notification dump ok:\n" + text, text.contains("notification_dump_status: ok"));
            assertTrue("Expected netpolicy dump ok:\n" + text, text.contains("netpolicy_dump_status: ok"));
            assertTrue("Expected deviceidle dump ok:\n" + text, text.contains("deviceidle_dump_status: ok"));
            boolean gmsInstalled;
            try {
                context.getPackageManager().getPackageInfo("com.google.android.gms", 0);
                gmsInstalled = true;
            } catch (PackageManager.NameNotFoundException ignored) {
                gmsInstalled = false;
            }
            if (gmsInstalled) {
                assertTrue("Expected gcm dump ok when GMS is installed:\n" + text,
                        text.contains("gcm_dump_status: ok"));
                assertTrue("Expected fcm_verdict when GMS is installed:\n" + text,
                        text.contains("fcm_verdict: "));
            } else {
                assertTrue("Expected service_not_found when GMS is absent:\n" + text,
                        text.contains("gcm_dump_status: service_not_found"));
            }

            // Strict zero-leak assertions against real emulator dumpsys outputs.
            assertFalse("DeviceID must never leak", text.contains("DeviceID:"));
            assertFalse("Emulator SSID must never leak", text.contains("AndroidWifi"));
            assertFalse("Raw emulator MAC must never leak", text.contains("02:15:b2:00:00"));
            assertFalse("Raw notification content must never leak", text.contains("NotificationRecord("));
            assertFalse("Raw notification channel records must never leak", text.contains("NotificationChannel{"));
        } finally {
            if (grantedDump) {
                assertShellOk(runShellCommand("pm revoke --user " + userId + " " + pkg + " android.permission.DUMP"));
                assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission("android.permission.DUMP"));
            }
            if (grantedUsagePerm) {
                assertShellOk(runShellCommand("pm revoke --user " + userId + " " + pkg + " android.permission.PACKAGE_USAGE_STATS"));
                assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission("android.permission.PACKAGE_USAGE_STATS"));
            }
            if (changedUsageOp) {
                assertShellOk(runShellCommand("appops set --user " + userId + " " + pkg + " GET_USAGE_STATS " + origUsageOpMode));
                assertEquals(origUsageOpMode, queryPackageAppOpMode(userId, pkg, "GET_USAGE_STATS"));
            }
        }
    }

    private String queryPackageAppOpMode(int userId, String pkg, String op) throws Exception {
        String out = runShellCommand("appops get --user " + userId + " " + pkg + " " + op);
        assertShellOk(out);
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\\b" + op + ":\\s*(allow|ignore|deny|default|foreground)\\b")
                .matcher(out);
        if (m.find()) {
            return m.group(1);
        }
        return "default";
    }

    private static void assertShellOk(String output) {
        if (output == null) return;
        String lower = output.toLowerCase(Locale.ROOT);
        assertFalse("Unexpected shell error output: " + output,
                lower.contains("exception") || lower.contains("error:") || lower.contains("securityexception"));
    }

    private String runShellCommand(String command) throws Exception {
        try (ParcelFileDescriptor pfd = instrumentation.getUiAutomation().executeShellCommand(command);
             InputStream is = new FileInputStream(pfd.getFileDescriptor())) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}

package com.vigil.app;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.Settings;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileOutputStream;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Explicit CI-only visual captures; ordinary device tests never change display settings. */
@RunWith(AndroidJUnit4.class)
public class MaterialUiScreenshotTest {
    @Test public void captureNativeMaterialScreens() throws Exception {
        Assume.assumeTrue(Boolean.parseBoolean(InstrumentationRegistry.getArguments()
                .getString("captureScreenshots", "false")));
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = instrumentation.getTargetContext();
        assertEquals("Visual captures modify display settings; use a disposable emulator", "1",
                shell(instrumentation, "getprop ro.kernel.qemu").trim());
        String oldTheme = ThemeHelper.getMode(context);
        float oldFont = Settings.System.getFloat(context.getContentResolver(), Settings.System.FONT_SCALE, 1f);
        try {
            DiagnosticPreferences.selected(context, java.util.Collections.emptySet());
            capture(instrumentation, context, "01-light", ThemeHelper.MODE_LIGHT);
            capture(instrumentation, context, "02-dark", ThemeHelper.MODE_DARK);
            shell(instrumentation, "wm size 960x2160");
            shell(instrumentation, "wm density 480");
            capture(instrumentation, context, "03-compact-320dp", ThemeHelper.MODE_LIGHT);
            shell(instrumentation, "settings put system font_scale 1.3");
            capture(instrumentation, context, "04-compact-large-font", ThemeHelper.MODE_LIGHT);
        } finally {
            DiagnosticPreferences.selected(context, java.util.Collections.emptySet());
            shell(instrumentation, "wm size reset");
            shell(instrumentation, "wm density reset");
            shell(instrumentation, "settings put system font_scale " + oldFont);
            ThemeHelper.setMode(context, oldTheme);
        }
    }

    private static void capture(Instrumentation instrumentation, Context context, String name, String mode)
            throws Exception {
        DiagnosticPreferences.selected(context, java.util.Collections.emptySet());
        ThemeHelper.setMode(context, mode);
        MainActivity activity = (MainActivity) instrumentation.startActivitySync(
                new Intent(context, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        instrumentation.waitForIdleSync();
        PushDashboardTest.awaitViewShown(activity, R.id.bottomNav);
        PushDashboardTest.awaitApps(activity);
        SystemClock.sleep(400);
        if ("03-compact-320dp".equals(name) || "04-compact-large-font".equals(name)) {
            instrumentation.runOnMainSync(() -> {
                android.widget.TextView refreshStatus = activity.ui(R.id.toolbarRefreshStatus);
                refreshStatus.setText(R.string.refresh_failed);
                refreshStatus.setTextColor(com.google.android.material.color.MaterialColors.getColor(
                        refreshStatus, androidx.appcompat.R.attr.colorError));
                refreshStatus.setVisibility(android.view.View.VISIBLE);
                activity.ui(R.id.toolbarContainer).requestLayout();
            });
            instrumentation.waitForIdleSync();
            SystemClock.sleep(250);
            instrumentation.runOnMainSync(() -> {
                android.view.View nav = activity.ui(R.id.bottomNav);
                android.graphics.Rect visible = new android.graphics.Rect();
                assertTrue("Bottom navigation must be visible", nav.isShown() && nav.getGlobalVisibleRect(visible));
                assertTrue("Bottom navigation must have non-zero size", nav.getWidth() > 0 && nav.getHeight() > 0);
                assertEquals("Bottom navigation must not be clipped horizontally", nav.getWidth(), visible.width());
                assertEquals("Bottom navigation must not be clipped vertically", nav.getHeight(), visible.height());

                android.widget.TextView title = activity.ui(R.id.toolbarTitle);
                android.widget.TextView refreshStatus = activity.ui(R.id.toolbarRefreshStatus);
                android.view.View refreshBtn = activity.ui(R.id.toolbarRefreshBtn);
                android.graphics.Rect titleRect = new android.graphics.Rect();
                android.graphics.Rect statusRect = new android.graphics.Rect();
                android.graphics.Rect btnRect = new android.graphics.Rect();
                assertTrue("Toolbar title must be visible", title.isShown() && title.getGlobalVisibleRect(titleRect));
                assertEquals("Toolbar title must not clip horizontally", title.getWidth(), titleRect.width());
                assertEquals("Toolbar title must not clip vertically", title.getHeight(), titleRect.height());
                assertTrue("Toolbar refresh status must be visible", refreshStatus.isShown() && refreshStatus.getGlobalVisibleRect(statusRect));
                assertEquals("Toolbar refresh status must not clip horizontally", refreshStatus.getWidth(), statusRect.width());
                assertEquals("Toolbar refresh status must not clip vertically", refreshStatus.getHeight(), statusRect.height());
                android.text.Layout statusLayout = refreshStatus.getLayout();
                assertNotNull("Toolbar refresh status layout must be measured", statusLayout);
                assertEquals("Toolbar refresh status must stay single-line", 1, statusLayout.getLineCount());
                assertEquals("Toolbar refresh status must not ellipsize", 0, statusLayout.getEllipsisCount(0));
                assertTrue("Toolbar refresh button must be visible", refreshBtn.isShown() && refreshBtn.getGlobalVisibleRect(btnRect));
                assertEquals("Toolbar refresh button must not clip horizontally", refreshBtn.getWidth(), btnRect.width());
                assertEquals("Toolbar refresh button must not clip vertically", refreshBtn.getHeight(), btnRect.height());
                assertFalse("Toolbar title and refresh status must not overlap", android.graphics.Rect.intersects(titleRect, statusRect));
                assertFalse("Toolbar refresh status and button must not overlap", android.graphics.Rect.intersects(statusRect, btnRect));

                int[] cardIds = {R.id.connectionHeroCard, R.id.environmentCard, R.id.appsSummaryCard};
                for (int cardId : cardIds) {
                    android.view.View card = activity.ui(cardId);
                    android.graphics.Rect cardRect = new android.graphics.Rect();
                    assertTrue("Connection card must be shown", card.isShown() && card.getWidth() > 0);
                    if (card.getGlobalVisibleRect(cardRect)) {
                        assertEquals("Connection card must not clip horizontally", card.getWidth(), cardRect.width());
                    }
                }
                android.widget.TextView envBadge = activity.ui(R.id.envStatusBadge);
                android.text.Layout badgeLayout = envBadge.getLayout();
                if (badgeLayout != null) {
                    for (int line = 0; line < badgeLayout.getLineCount(); line++) {
                        assertEquals("Environment badge must not ellipsize", 0, badgeLayout.getEllipsisCount(line));
                    }
                }
            });
            saveScreenshot(instrumentation, context, name + "-refresh-status");
            instrumentation.runOnMainSync(() -> {
                android.widget.TextView refreshStatus = activity.ui(R.id.toolbarRefreshStatus);
                refreshStatus.setText("");
                refreshStatus.setVisibility(android.view.View.GONE);
            });
            instrumentation.waitForIdleSync();
            saveScreenshot(instrumentation, context, name);
            EnhancedRuntime.periodicRefreshPausedForTest = true;
            try {
                EnhancedRuntime.awaitWorkerIdleForTest();
                instrumentation.runOnMainSync(() -> {
                    long nowWall = System.currentTimeMillis();
                    long nowElapsed = SystemClock.elapsedRealtime();
                    GmsConnectionState.Stability sampleStability = new GmsConnectionState.Stability(
                            "2:10:18", 2, 1661, "IO_EOF");
                    activity.renderEnhanced(new EnhancedStatus.Snapshot(
                            EnhancedStatus.Access.READY,
                            EnhancedStatus.Result.CONNECTED,
                            nowWall,
                            nowElapsed,
                            sampleStability));
                    activity.ui(R.id.connectionScroll).scrollTo(0, 0);
                    activity.ui(R.id.connectionHeroCard).requestLayout();
                });
                instrumentation.waitForIdleSync();
                SystemClock.sleep(150);
                instrumentation.runOnMainSync(() -> {
                    android.view.View stabilityCard = activity.ui(R.id.stabilityCard);
                    android.graphics.Rect stabilityRect = new android.graphics.Rect();
                    assertTrue("24h stability card must be shown",
                            stabilityCard.isShown() && stabilityCard.getWidth() > 0);
                    assertTrue("24h stability card must be visible on screen",
                            stabilityCard.getGlobalVisibleRect(stabilityRect));
                    assertEquals("24h stability card must not clip horizontally",
                            stabilityCard.getWidth(), stabilityRect.width());
                    android.widget.LinearLayout metricsRow = activity.ui(R.id.stabilityMetricsRow);
                    int expectedOrientation = "04-compact-large-font".equals(name)
                            ? android.widget.LinearLayout.VERTICAL
                            : android.widget.LinearLayout.HORIZONTAL;
                    assertEquals("24h stability metrics orientation must match screen width & font scale",
                            expectedOrientation, metricsRow.getOrientation());
                    int[] metricTextIds = {
                            R.id.stabilityText,
                            R.id.stabilityDropsLabel,
                            R.id.stabilityDropsValue,
                            R.id.stabilityDelayLabel,
                            R.id.stabilityDelayValue,
                            R.id.stabilityReasonText,
                            R.id.stabilityGuidanceText
                    };
                    for (int textId : metricTextIds) {
                        android.widget.TextView tv = activity.ui(textId);
                        assertTrue("Stability text must be shown", tv.isShown());
                        android.text.Layout layout = tv.getLayout();
                        assertNotNull("Stability text layout must be measured", layout);
                        for (int line = 0; line < layout.getLineCount(); line++) {
                            assertEquals("Stability text must not ellipsize", 0, layout.getEllipsisCount(line));
                        }
                    }
                    activity.renderConnection();
                });
            } finally {
                EnhancedRuntime.periodicRefreshPausedForTest = false;
            }
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(() -> {
                PushDashboardTest.showExamples(activity);
                activity.selectTab(R.id.nav_apps);
                activity.ui(R.id.attentionFilterBtn).performClick();
                activity.ui(R.id.pageApps).requestLayout();
            });
            instrumentation.waitForIdleSync();
            SystemClock.sleep(150);
            instrumentation.runOnMainSync(() -> {
                int minTouchPx = Math.round(48f * activity.getResources().getDisplayMetrics().density);
                int[] buttonIds = {
                        R.id.chooseAppsBtn,
                        R.id.scanFcmAppsBtn,
                        R.id.showAllBtn,
                        R.id.attentionFilterBtn
                };
                for (int btnId : buttonIds) {
                    android.widget.TextView btn = activity.ui(btnId);
                    android.graphics.Rect rect = new android.graphics.Rect();
                    assertTrue("Apps tab button must be shown: " + btnId, btn.isShown() && btn.getWidth() > 0);
                    assertTrue("Apps tab button must be visible on screen: " + btnId, btn.getGlobalVisibleRect(rect));
                    assertEquals("Apps tab button must not clip horizontally: " + btnId, btn.getWidth(), rect.width());
                    assertTrue("Apps tab button must meet 48dp touch height: " + btnId, btn.getHeight() >= minTouchPx);
                    android.text.Layout layout = btn.getLayout();
                    assertNotNull("Apps tab button layout must be measured: " + btnId, layout);
                    for (int line = 0; line < layout.getLineCount(); line++) {
                        assertEquals("Apps tab button must not ellipsize: " + btnId, 0, layout.getEllipsisCount(line));
                    }
                }
                android.widget.TextView status = activity.ui(R.id.fcmAppsStatusText);
                android.graphics.Rect statusRect = new android.graphics.Rect();
                assertTrue("Apps status text must be visible", status.isShown() && status.getGlobalVisibleRect(statusRect));
                assertEquals("Apps status text must not clip horizontally", status.getWidth(), statusRect.width());
                android.text.Layout statusLayout = status.getLayout();
                assertNotNull("Apps status text layout must be measured", statusLayout);
                for (int line = 0; line < statusLayout.getLineCount(); line++) {
                    assertEquals("Apps status text must not ellipsize", 0, statusLayout.getEllipsisCount(line));
                }
                androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
                android.graphics.Rect listRect = new android.graphics.Rect();
                assertTrue("Apps list must retain usable height",
                        recycler.isShown() && recycler.getHeight() > 0 && recycler.getGlobalVisibleRect(listRect));
                assertTrue("Apps list must display at least one visible row", recycler.getChildCount() > 0);
                android.view.View firstRow = recycler.getChildAt(0);
                android.graphics.Rect rowRect = new android.graphics.Rect();
                assertTrue("First app row must be visible on screen",
                        firstRow.isShown() && firstRow.getGlobalVisibleRect(rowRect) && rowRect.height() > 0);
                activity.ui(R.id.attentionFilterBtn).performClick();
                DiagnosticPreferences.selected(context, java.util.Collections.emptySet());
                activity.renderApps();
            });
            instrumentation.waitForIdleSync();
            instrumentation.runOnMainSync(() -> {
                activity.selectTab(R.id.nav_settings);
                activity.showShizukuNotInstalledDialog();
            });
            instrumentation.waitForIdleSync();
            SystemClock.sleep(250);
            instrumentation.runOnMainSync(() -> {
                androidx.appcompat.app.AlertDialog dialog = activity.activeShizukuMissingDialog;
                assertNotNull("Compact missing-Shizuku dialog must be shown", dialog);
                assertTrue("Compact missing-Shizuku dialog must be visible", dialog.isShowing());
                int[] buttonIds = {
                        android.content.DialogInterface.BUTTON_POSITIVE,
                        android.content.DialogInterface.BUTTON_NEUTRAL,
                        android.content.DialogInterface.BUTTON_NEGATIVE
                };
                for (int buttonId : buttonIds) {
                    android.widget.Button btn = dialog.getButton(buttonId);
                    assertNotNull("Dialog button must exist: " + buttonId, btn);
                    assertTrue("Dialog button must be shown: " + buttonId, btn.isShown());
                    android.graphics.Rect visible = new android.graphics.Rect();
                    assertTrue("Dialog button must be visible on screen: " + buttonId, btn.getGlobalVisibleRect(visible));
                    assertEquals("Dialog button must not be clipped horizontally: " + buttonId, btn.getWidth(), visible.width());
                    assertEquals("Dialog button must not be clipped vertically: " + buttonId, btn.getHeight(), visible.height());
                    android.text.Layout layout = btn.getLayout();
                    if (layout != null) {
                        for (int line = 0; line < layout.getLineCount(); line++) {
                            assertEquals("Dialog button text must not ellipsize: " + buttonId, 0, layout.getEllipsisCount(line));
                        }
                    }
                }
                dialog.dismiss();
                activity.selectTab(R.id.nav_connection);
            });
            instrumentation.waitForIdleSync();
            ChooseAppsActivity compactPicker = (ChooseAppsActivity) instrumentation.startActivitySync(
                    new Intent(context, ChooseAppsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            PushDashboardTest.awaitPickerCatalog(compactPicker);
            SystemClock.sleep(400);
            instrumentation.runOnMainSync(() -> {
                android.view.View search = compactPicker.ui(R.id.pickerSearchInput);
                android.view.View filterScroll = compactPicker.ui(R.id.pickerFilterScroll);
                android.view.View recycler = compactPicker.ui(R.id.pickerRecycler);
                android.graphics.Rect visible = new android.graphics.Rect();
                assertTrue("Compact picker search input must be visible",
                        search.isShown() && search.getGlobalVisibleRect(visible) && visible.height() == search.getHeight());
                assertTrue("Compact picker filter bar must be visible",
                        filterScroll.isShown() && filterScroll.getGlobalVisibleRect(visible) && visible.height() == filterScroll.getHeight());
                assertTrue("Compact picker list must have usable height",
                        recycler.isShown() && recycler.getHeight() > 0 && recycler.getGlobalVisibleRect(visible));
            });
            saveScreenshot(instrumentation, context, name + "-app-picker");
            instrumentation.runOnMainSync(compactPicker::finish);
            instrumentation.waitForIdleSync();
        } else {
            saveScreenshot(instrumentation, context, name);
        }
        if ("01-light".equals(name) || "02-dark".equals(name)) {
            instrumentation.runOnMainSync(() -> {
                PushDashboardTest.showExamples(activity);
                activity.selectTab(R.id.nav_apps);
                androidx.recyclerview.widget.RecyclerView scroll = activity.ui(R.id.scroll);
                scroll.post(() -> scroll.scrollToPosition(0));
            });
            instrumentation.waitForIdleSync();
            SystemClock.sleep(400);
            saveScreenshot(instrumentation, context, name + "-app-list-examples");
            ChooseAppsActivity picker = (ChooseAppsActivity) instrumentation.startActivitySync(
                    new Intent(context, ChooseAppsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            PushDashboardTest.awaitPickerCatalog(picker);
            SystemClock.sleep(400);
            saveScreenshot(instrumentation, context, name + "-app-picker");
            instrumentation.runOnMainSync(picker::finish);
            instrumentation.waitForIdleSync();
            PushDashboardTest.awaitViewShown(activity, R.id.bottomNav);
            PushDashboardTest.awaitApps(activity);
            instrumentation.runOnMainSync(() -> {
                PushDashboardTest.showExamples(activity);
                activity.selectTab(R.id.nav_apps);
                activity.showApp(activity.appAdapter.row(0));
            });
            instrumentation.waitForIdleSync();
            SystemClock.sleep(400);
            saveScreenshot(instrumentation, context, name + "-app-checks");
            instrumentation.runOnMainSync(() -> {
                if (activity.activeAppSheet != null) activity.activeAppSheet.dismiss();
                activity.selectTab(R.id.nav_settings);
            });
            instrumentation.waitForIdleSync();
            SystemClock.sleep(400);
            saveScreenshot(instrumentation, context, name + "-settings");
            AboutActivity about = (AboutActivity) instrumentation.startActivitySync(
                    new Intent(context, AboutActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            instrumentation.waitForIdleSync();
            SystemClock.sleep(400);
            saveScreenshot(instrumentation, context, name + "-about");
            instrumentation.runOnMainSync(about::finish);
            instrumentation.waitForIdleSync();
        }
        instrumentation.runOnMainSync(activity::finish);
        instrumentation.waitForIdleSync();
    }

    private static void saveScreenshot(Instrumentation instrumentation, Context context, String name)
            throws Exception {
        Bitmap screenshot = instrumentation.getUiAutomation().takeScreenshot();
        assertNotNull("Native screenshot unavailable", screenshot);
        File directory = context.getExternalFilesDir("screenshots");
        assertNotNull(directory);
        assertTrue(directory.exists() || directory.mkdirs());
        File file = new File(directory, name + ".png");
        try (FileOutputStream output = new FileOutputStream(file)) {
            assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, output));
        }
        screenshot.recycle();
        // AGP uninstalls the target APK after instrumentation, deleting its private
        // external directory. Export each capture before that teardown occurs.
        shell(instrumentation, "mkdir -p /sdcard/Download/Vigil");
        shell(instrumentation, "cp " + file.getAbsolutePath()
                + " /sdcard/Download/Vigil/" + name + ".png");
        String result = shell(instrumentation, "ls /sdcard/Download/Vigil/" + name + ".png");
        assertTrue("Cannot export screenshot: " + result, result.contains(name + ".png"));
    }

    private static String shell(Instrumentation instrumentation, String command) throws Exception {
        try (ParcelFileDescriptor descriptor = instrumentation.getUiAutomation().executeShellCommand(command);
             java.io.InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] bytes = new byte[1024];
            int count;
            while ((count = input.read(bytes)) != -1) output.write(bytes, 0, count);
            return output.toString("UTF-8");
        }
    }
}

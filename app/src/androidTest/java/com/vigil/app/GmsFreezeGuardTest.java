package com.vigil.app;

import android.app.Instrumentation;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.os.LocaleList;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.text.Layout;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.color.MaterialColors;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class GmsFreezeGuardTest {

    private Instrumentation in;
    private Context context;

    @Before public void setUp() {
        in = InstrumentationRegistry.getInstrumentation();
        context = in.getTargetContext();
        resetOverrides();
        GmsFreezeGuard.awaitWorkerIdleForTest();
    }

    @After public void tearDown() {
        resetOverrides();
        GmsFreezeGuard.awaitWorkerIdleForTest();
    }

    private void resetOverrides() {
        GmsFreezeGuard.hyperOsOverrideForTest = null;
        GmsFreezeGuard.gmsAvailableOverrideForTest = null;
        GmsFreezeGuard.rpcRunnerForTest = null;
        GmsFreezeGuard.legacyJobCancellerForTest = null;
        GmsFreezeGuard.setDebugSimulateHyperOs(false);
        ShizukuBridge.installedOverrideForTest = null;
        ShizukuBridge.runningOverrideForTest = null;
        ShizukuBridge.authorizedOverrideForTest = null;
        ShizukuBridge.guardPermissionTimeoutOverrideMsForTest = -1L;
        EnhancedRuntime.periodicRefreshPausedForTest = false;
        in.runOnMainSync(ShizukuBridge::cancelGuardPermissionRequestForTest);
    }

    private static String shellRaw(String command) throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        try (ParcelFileDescriptor descriptor = instrumentation.getUiAutomation().executeShellCommand(command);
                InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String shellScript(String script) throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        ParcelFileDescriptor[] fds = instrumentation.getUiAutomation().executeShellCommandRw("sh");
        try (OutputStream stdin = new ParcelFileDescriptor.AutoCloseOutputStream(fds[1]);
                InputStream stdout = new ParcelFileDescriptor.AutoCloseInputStream(fds[0]);
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            stdin.write(script.getBytes(StandardCharsets.UTF_8));
            stdin.flush();
            stdin.close();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = stdout.read(buffer)) != -1) output.write(buffer, 0, count);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String stripSingleNewline(String text) {
        if (text.endsWith("\r\n")) return text.substring(0, text.length() - 2);
        if (text.endsWith("\n")) return text.substring(0, text.length() - 1);
        return text;
    }

    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static void requireEmulator() throws Exception {
        assertEquals("Settings-mutating instrumentation tests must run only on an emulator",
                "1", shellRaw("getprop ro.kernel.qemu").trim());
    }

    private static String readSystemWhitelistRaw(int user) throws Exception {
        return stripSingleNewline(shellRaw("settings --user " + user + " get system " + SettingsGuard.KEY));
    }

    private static void putSystemWhitelist(int user, String value) throws Exception {
        shellScript("settings --user " + user + " put system " + SettingsGuard.KEY + " " + shellQuote(value) + "\n");
    }

    private static void deleteSystemWhitelist(int user) throws Exception {
        shellRaw("settings --user " + user + " delete system " + SettingsGuard.KEY);
    }

    private static void restoreSystemWhitelist(int user, String originalRaw) throws Exception {
        if ("null".equals(originalRaw)) {
            deleteSystemWhitelist(user);
        } else {
            putSystemWhitelist(user, originalRaw);
        }
        assertEquals("Whitelist must be restored cleanly after test",
                originalRaw, readSystemWhitelistRaw(user));
    }

    private MainActivity launchMain() {
        Intent intent = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        MainActivity activity = (MainActivity) in.startActivitySync(intent);
        in.waitForIdleSync();
        return activity;
    }

    private void awaitRuntimeIdle() {
        PushRuntime.awaitProbeWorkerIdleForTest();
        EnhancedRuntime.awaitWorkerIdleForTest();
        GmsFreezeGuard.awaitWorkerIdleForTest();
        long deadline = SystemClock.elapsedRealtime() + 10_000L;
        while ((PushRuntime.isDiagnosticsBusy() || PushRuntime.busy())
                && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(20L);
        }
        in.waitForIdleSync();
    }

    private void awaitCondition(long timeoutMs, String message, java.util.function.BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < deadline) {
            boolean[] matched = new boolean[1];
            in.runOnMainSync(() -> matched[0] = condition.getAsBoolean());
            if (matched[0]) return;
            SystemClock.sleep(40L);
        }
        boolean[] matched = new boolean[1];
        in.runOnMainSync(() -> matched[0] = condition.getAsBoolean());
        assertTrue(message, matched[0]);
    }

    @Test public void normalAppIdentityCannotInvokeEnsureGmsUnrestrictedAndManifestStaysZeroBackground()
            throws Exception {
        SettingsUserService service = new SettingsUserService();
        try {
            service.ensureGmsUnrestricted();
            fail("Ordinary app UID must not be allowed to invoke ensureGmsUnrestricted directly");
        } catch (SecurityException expected) { }

        PackageManager pm = context.getPackageManager();
        PackageInfo info = pm.getPackageInfo(
                context.getPackageName(),
                PackageManager.PackageInfoFlags.of(
                        PackageManager.GET_PERMISSIONS
                                | PackageManager.GET_SERVICES
                                | PackageManager.GET_RECEIVERS));
        if (info.requestedPermissions != null) {
            for (String permission : info.requestedPermissions) {
                assertNotEquals("Zero-background app must not request RECEIVE_BOOT_COMPLETED",
                        android.Manifest.permission.RECEIVE_BOOT_COMPLETED, permission);
            }
        }
        if (info.services != null) {
            for (ServiceInfo si : info.services) {
                assertFalse("GmsGuardJobService must be removed",
                        si.name.endsWith(".GmsGuardJobService"));
            }
        }
        if (info.receivers != null) {
            for (ActivityInfo ri : info.receivers) {
                assertFalse("GmsGuardBootReceiver must be removed",
                        ri.name.endsWith(".GmsGuardBootReceiver"));
            }
        }
        assertEquals("Legacy switch ID must not exist",
                0, context.getResources().getIdentifier("gmsGuardSwitch", "id", context.getPackageName()));
    }

    @Test public void legacyPreviewPreferencesAndJobsCleanUpWithoutTouchingWatchedApps() {
        SharedPreferences sp = DiagnosticPreferences.prefs(context);
        Set<String> prevSelected = new HashSet<>(DiagnosticPreferences.selected(context));
        boolean prevTileAdded = DiagnosticPreferences.isQuickSettingsTileAdded(context);
        long prevRequestElapsed = sp.getLong("request_elapsed", Long.MIN_VALUE);
        long prevRequestTime = sp.getLong("request_time", Long.MIN_VALUE);
        String[] legacyKeys = {
                "gms_guard_enabled",
                "gms_guard_consented",
                "gms_guard_restore_count",
                "gms_guard_last_restore_at",
                "gms_guard_last_outcome",
                "gms_guard_last_write_elapsed",
                "gms_guard_window_start_elapsed",
                "gms_guard_window_writes",
                "gms_guard_backoff_until_elapsed"
        };
        try {
            Set<String> sentinelSelected = new HashSet<>(Collections.singletonList("com.example.watched"));
            sp.edit()
                    .putStringSet("selected", sentinelSelected)
                    .putBoolean(DiagnosticPreferences.QUICK_SETTINGS_TILE_ADDED, true)
                    .putLong("request_elapsed", 12345L)
                    .putLong("request_time", 1_700_000_000_000L)
                    .putBoolean("gms_guard_enabled", true)
                    .putBoolean("gms_guard_consented", true)
                    .putInt("gms_guard_restore_count", 4)
                    .putLong("gms_guard_last_restore_at", 1_700_000_000_000L)
                    .putString("gms_guard_last_outcome", "RESTORED")
                    .putLong("gms_guard_last_write_elapsed", 555L)
                    .putLong("gms_guard_window_start_elapsed", 500L)
                    .putInt("gms_guard_window_writes", 2)
                    .putLong("gms_guard_backoff_until_elapsed", 999L)
                    .commit();
            assertTrue(DiagnosticPreferences.hasLegacyGmsGuardPrefs(context));

            // 1. If cancelling a legacy job fails, legacy markers remain so the next startup retries.
            GmsFreezeGuard.legacyJobCancellerForTest = (app, jobId) -> {
                throw new IllegalStateException("Simulated JobScheduler failure");
            };
            GmsFreezeGuard.cleanupLegacyState(context);
            assertTrue("Legacy markers must stay intact if JobScheduler.cancel fails",
                    DiagnosticPreferences.hasLegacyGmsGuardPrefs(context));

            // 2. When cancellation succeeds, both 4101 and 4102 are cancelled before prefs are removed.
            List<Integer> cancelledIds = new ArrayList<>();
            GmsFreezeGuard.legacyJobCancellerForTest = (app, jobId) -> cancelledIds.add(jobId);
            GmsFreezeGuard.cleanupLegacyState(context);

            assertEquals(java.util.Arrays.asList(
                    GmsFreezeGuard.LEGACY_JOB_ID_CONTENT_TRIGGER,
                    GmsFreezeGuard.LEGACY_JOB_ID_RETRY_BACKOFF), cancelledIds);
            assertFalse(DiagnosticPreferences.hasLegacyGmsGuardPrefs(context));
            for (String key : legacyKeys) {
                assertFalse("Legacy key must be removed: " + key, sp.contains(key));
            }
            JobScheduler scheduler = context.getSystemService(JobScheduler.class);
            assertNotNull(scheduler);
            assertNull(scheduler.getPendingJob(GmsFreezeGuard.LEGACY_JOB_ID_CONTENT_TRIGGER));
            assertNull(scheduler.getPendingJob(GmsFreezeGuard.LEGACY_JOB_ID_RETRY_BACKOFF));

            assertEquals(sentinelSelected, DiagnosticPreferences.selected(context));
            assertTrue(DiagnosticPreferences.isQuickSettingsTileAdded(context));
            assertEquals(12345L, sp.getLong("request_elapsed", -1L));
            assertEquals(1_700_000_000_000L, sp.getLong("request_time", -1L));

            // 3. Subsequent cleanup calls must be zero-write, zero-JobScheduler no-ops.
            cancelledIds.clear();
            GmsFreezeGuard.cleanupLegacyState(context);
            assertTrue("Clean startup must not invoke JobScheduler.cancel", cancelledIds.isEmpty());
            assertFalse("Second cleanup call must be a zero-write no-op",
                    DiagnosticPreferences.clearLegacyGmsGuardPrefs(context));
        } finally {
            SharedPreferences.Editor restore = sp.edit()
                    .putStringSet("selected", prevSelected)
                    .putBoolean(DiagnosticPreferences.QUICK_SETTINGS_TILE_ADDED, prevTileAdded);
            if (prevRequestElapsed == Long.MIN_VALUE) restore.remove("request_elapsed");
            else restore.putLong("request_elapsed", prevRequestElapsed);
            if (prevRequestTime == Long.MIN_VALUE) restore.remove("request_time");
            else restore.putLong("request_time", prevRequestTime);
            for (String key : legacyKeys) restore.remove(key);
            restore.commit();
        }
    }

    @Test public void nonHyperOsDeviceHidesGmsGuardCardAndPreservesDefaultEnvironmentCopy() {
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.FALSE;
        MainActivity activity = launchMain();
        try {
            awaitRuntimeIdle();
            GreezerParser.Report freezeReport = new GreezerParser.Report(2, 12000L, true);
            SystemPushPolicy advisoryPolicy = SystemPushPolicy.evaluate(
                    Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, freezeReport, null);

            in.runOnMainSync(() -> {
                activity.selectTab(R.id.nav_settings);
                activity.renderConnection();
                assertEquals(View.GONE, activity.ui(R.id.gmsGuardCard).getVisibility());
                BottomNavigationView bottomNav = activity.ui(R.id.bottomNav);
                assertNull("Non-HyperOS device must not show Settings red dot badge",
                        bottomNav.getBadge(R.id.nav_settings));

                activity.envAccessChecker = () -> true;
                activity.selectTab(R.id.nav_connection);
                activity.setEnvironmentExpanded(true);
                activity.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, true, false, false);
                assertEquals("Legacy duplicate unrestricted row ID must be removed",
                        0, context.getResources().getIdentifier(
                                "envRowGmsUnrestricted", "id", context.getPackageName()));
                assertEquals("Legacy duplicate unrestricted button ID must be removed",
                        0, context.getResources().getIdentifier(
                                "envUnrestrictedActionBtn", "id", context.getPackageName()));
                assertEquals(View.GONE, activity.ui(R.id.envKeepAliveActionBtn).getVisibility());

                activity.ui(R.id.envRowGmsKeepAlive).performClick();
                assertNotNull(activity.activeEnvInfoDialog);
                TextView msg = activity.activeEnvInfoDialog.findViewById(android.R.id.message);
                assertEquals(context.getString(R.string.env_gms_freezer_dialog_body), msg.getText().toString());
                Button positive = activity.activeEnvInfoDialog.getButton(DialogInterface.BUTTON_POSITIVE);
                assertEquals(context.getString(R.string.env_action_gms_battery), positive.getText().toString());
                Button neutral = activity.activeEnvInfoDialog.getButton(DialogInterface.BUTTON_NEUTRAL);
                assertTrue("Non-HyperOS freezer dialog must not expose unrestricted-list jump button",
                        neutral == null || neutral.getVisibility() != View.VISIBLE);
                activity.activeEnvInfoDialog.dismiss();
            });
            assertNull(GmsFreezeGuard.formatEnvironmentSummary(context));
        } finally {
            activity.finish();
            in.waitForIdleSync();
        }
    }

    @Test public void hyperOsCardReflectsLiveReadOnlyMilletStateAndHidesButtonWhenProtectedOrUnavailable()
            throws Exception {
        requireEmulator();
        int user = Process.myUid() / 100000;
        String original = readSystemWhitelistRaw(user);
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.FALSE;
        ShizukuBridge.installedOverrideForTest = Boolean.FALSE;
        ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
        MainActivity activity = null;
        try {
            deleteSystemWhitelist(user);
            activity = launchMain();
            awaitRuntimeIdle();
            final MainActivity act = activity;

            // 1. GMS unavailable: visible card, neutral status, button & pitfall note hidden, no Settings red dot.
            in.runOnMainSync(() -> {
                act.selectTab(R.id.nav_settings);
                act.renderConnection();
                BottomNavigationView nav = act.ui(R.id.bottomNav);
                TextView statusView = act.ui(R.id.gmsGuardStatusText);
                View statusDot = act.ui(R.id.gmsGuardStatusDot);
                int outlineColor = MaterialColors.getColor(
                        statusDot, com.google.android.material.R.attr.colorOutline);
                assertNull("Settings badge must stay absent when GMS is unavailable",
                        nav.getBadge(R.id.nav_settings));
                assertEquals(View.VISIBLE, act.ui(R.id.gmsGuardCard).getVisibility());
                assertEquals(outlineColor, statusDot.getBackgroundTintList().getDefaultColor());
                assertEquals(context.getString(R.string.gms_guard_gms_unavailable),
                        statusView.getText().toString());
                assertErrorPrefixSpanCount(statusView, 0, 0);
                assertEquals(View.GONE, act.ui(R.id.gmsGuardAddBtn).getVisibility());
                assertEquals(View.GONE, act.ui(R.id.gmsGuardAdbBtn).getVisibility());
                assertEquals(View.GONE, act.ui(R.id.gmsGuardDivider).getVisibility());
                assertEquals(View.GONE, act.ui(R.id.gmsGuardNoteText).getVisibility());
            });

            // 2. GMS available but MILLET_NO_RESTRICT_APP absent (null): Unknown / Unavailable, button hidden, no red dot.
            GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
            in.runOnMainSync(() -> {
                act.renderConnection();
                BottomNavigationView nav = act.ui(R.id.bottomNav);
                TextView statusView = act.ui(R.id.gmsGuardStatusText);
                View statusDot = act.ui(R.id.gmsGuardStatusDot);
                int outlineColor = MaterialColors.getColor(
                        statusDot, com.google.android.material.R.attr.colorOutline);
                assertNull("Settings badge must stay absent when list key is unreadable",
                        nav.getBadge(R.id.nav_settings));
                assertEquals(outlineColor, statusDot.getBackgroundTintList().getDefaultColor());
                assertEquals(context.getString(R.string.gms_guard_list_unavailable),
                        statusView.getText().toString());
                assertErrorPrefixSpanCount(statusView, 0, 0);
                assertEquals(View.GONE, act.ui(R.id.gmsGuardAddBtn).getVisibility());
                assertEquals(View.GONE, act.ui(R.id.gmsGuardAdbBtn).getVisibility());
                assertEquals(View.GONE, act.ui(R.id.gmsGuardDivider).getVisibility());
                assertEquals(View.GONE, act.ui(R.id.gmsGuardNoteText).getVisibility());
            });
            assertEquals("Unknown", GmsFreezeGuard.formatEnvironmentSummary(context));

            // 3. MILLET_NO_RESTRICT_APP readable & omits GMS: red dot on Settings tab, red status dot & red prefix span.
            putSystemWhitelist(user, "com.example.only");
            awaitCondition(5_000L, "Expected Settings card to show unlisted state once key is readable", () ->
                    act.ui(R.id.gmsGuardAddBtn).getVisibility() == View.VISIBLE
                            && act.ui(R.id.gmsGuardAdbBtn).getVisibility() == View.VISIBLE
                            && context.getString(R.string.gms_guard_status_unlisted_no_shizuku)
                                    .equals(((TextView) act.ui(R.id.gmsGuardStatusText)).getText().toString())
                            && act.ui(R.id.gmsGuardNoteText).getVisibility() == View.VISIBLE);
            in.runOnMainSync(() -> {
                BottomNavigationView nav = act.ui(R.id.bottomNav);
                BadgeDrawable badge = nav.getBadge(R.id.nav_settings);
                assertNotNull("Expected numberless red dot badge on Settings tab when unlisted", badge);
                assertTrue(badge.isVisible());
                assertFalse("Settings tab badge must be a numberless red dot", badge.hasNumber());
                assertEquals(context.getString(R.string.nav_settings_badge_a11y),
                        String.valueOf(badge.getContentDescription()));
                View statusDot = act.ui(R.id.gmsGuardStatusDot);
                TextView statusView = act.ui(R.id.gmsGuardStatusText);
                int errorColor = MaterialColors.getColor(statusDot, androidx.appcompat.R.attr.colorError);
                assertEquals(errorColor, statusDot.getBackgroundTintList().getDefaultColor());
                assertErrorPrefixSpanCount(statusView, 1, errorColor);
            });
            assertEquals("Not listed", GmsFreezeGuard.formatEnvironmentSummary(context));

            // 4. External write adds GMS -> live observer clears Settings badge, switches dot to OK green, clears red span.
            putSystemWhitelist(user, "com.example.only," + SystemPushPolicy.GMS_PACKAGE);
            awaitCondition(5_000L, "Expected Settings card to update live when GMS is added to MILLET list", () ->
                    act.ui(R.id.gmsGuardAddBtn).getVisibility() == View.GONE
                            && act.ui(R.id.gmsGuardAdbBtn).getVisibility() == View.GONE
                            && context.getString(R.string.gms_guard_status_protected)
                                    .equals(((TextView) act.ui(R.id.gmsGuardStatusText)).getText().toString())
                            && act.ui(R.id.gmsGuardNoteText).getVisibility() == View.VISIBLE);
            in.runOnMainSync(() -> {
                BottomNavigationView nav = act.ui(R.id.bottomNav);
                assertNull("Settings red dot must clear immediately once GMS is listed",
                        nav.getBadge(R.id.nav_settings));
                View statusDot = act.ui(R.id.gmsGuardStatusDot);
                TextView statusView = act.ui(R.id.gmsGuardStatusText);
                int okColor = MaterialColors.harmonizeWithPrimary(act, act.getColor(R.color.md_status_ok));
                assertEquals(okColor, statusDot.getBackgroundTintList().getDefaultColor());
                assertErrorPrefixSpanCount(statusView, 0, 0);
            });
            assertEquals("Listed", GmsFreezeGuard.formatEnvironmentSummary(context));

            // 5. Stale snapshot still says GMS enabled, but GMS just became disabled while list omits GMS:
            //    Home Environment row/button, Settings card, and Settings tab red dot must all clear in one pass.
            putSystemWhitelist(user, "com.example.only");
            GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.FALSE;
            PushRuntime.PolicySnapshot staleEnabledSnapshot = new PushRuntime.PolicySnapshot(
                    new PushRuntime.AppPolicy("com.example.only", null),
                    SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE),
                    999);
            in.runOnMainSync(() -> {
                act.setEnvironmentExpanded(true);
                act.renderConnection(staleEnabledSnapshot);
                BottomNavigationView nav = act.ui(R.id.bottomNav);
                assertNull("Settings badge must clear immediately when GMS becomes disabled despite stale snapshot",
                        nav.getBadge(R.id.nav_settings));
                assertEquals(View.GONE, act.ui(R.id.envRowGmsKeepAlive).getVisibility());
                assertEquals(View.GONE, act.ui(R.id.envKeepAliveActionBtn).getVisibility());
                assertEquals(View.GONE, act.ui(R.id.envGmsGuardActionBtn).getVisibility());
                assertEquals(context.getString(R.string.gms_guard_gms_unavailable),
                        ((TextView) act.ui(R.id.gmsGuardStatusText)).getText().toString());
                assertEquals(View.GONE, act.ui(R.id.gmsGuardAddBtn).getVisibility());
            });
        } finally {
            if (activity != null) {
                activity.finish();
                in.waitForIdleSync();
            }
            restoreSystemWhitelist(user, original);
        }
    }

    @Test public void consentCancelStaysReadOnlyAndConfirmAppendsGmsOnceWhenShizukuReady() throws Exception {
        requireEmulator();
        int user = Process.myUid() / 100000;
        String original = readSystemWhitelistRaw(user);
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
        ShizukuBridge.installedOverrideForTest = Boolean.TRUE;
        ShizukuBridge.runningOverrideForTest = Boolean.TRUE;
        ShizukuBridge.authorizedOverrideForTest = Boolean.TRUE;
        AtomicInteger rpcCalls = new AtomicInteger();
        GmsFreezeGuard.rpcRunnerForTest = timeoutMs -> {
            rpcCalls.incrementAndGet();
            try {
                String current = readSystemWhitelistRaw(user);
                PackageList.AppendResult appended = PackageList.appendIfAbsent(
                        "null".equals(current) ? "" : current,
                        SystemPushPolicy.GMS_PACKAGE);
                if (!appended.changed()) {
                    return new ShizukuBridge.GuardRpcResult(ShizukuBridge.GuardRpcStatus.ALREADY_PRESENT, false);
                }
                putSystemWhitelist(user, appended.value());
                return new ShizukuBridge.GuardRpcResult(ShizukuBridge.GuardRpcStatus.APPLIED, false);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        MainActivity activity = null;
        try {
            putSystemWhitelist(user, "com.example.a, com.example.b");
            activity = launchMain();
            awaitRuntimeIdle();
            final MainActivity act = activity;

            // 1. Tap Add -> Cancel -> zero RPCs and list stays untouched.
            in.runOnMainSync(() -> {
                act.selectTab(R.id.nav_settings);
                act.renderConnection();
                act.ui(R.id.gmsGuardAddBtn).performClick();
                assertNotNull("Expected consent dialog before writing", act.activeGmsGuardConsentDialog);
                assertTrue(act.activeGmsGuardConsentDialog.isShowing());
                act.activeGmsGuardConsentDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
            });
            in.waitForIdleSync();
            GmsFreezeGuard.awaitWorkerIdleForTest();
            assertEquals(0, rpcCalls.get());
            assertEquals("com.example.a, com.example.b", readSystemWhitelistRaw(user));

            // 2. Tap Add -> Confirm -> appends GMS verbatim once, hides button, switches to Protected.
            in.runOnMainSync(() -> {
                act.ui(R.id.gmsGuardAddBtn).performClick();
                assertNotNull(act.activeGmsGuardConsentDialog);
                assertTrue(act.activeGmsGuardConsentDialog.isShowing());
                act.activeGmsGuardConsentDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            in.waitForIdleSync();
            GmsFreezeGuard.awaitWorkerIdleForTest();
            assertEquals(1, rpcCalls.get());
            assertEquals("com.example.a, com.example.b, " + SystemPushPolicy.GMS_PACKAGE,
                    readSystemWhitelistRaw(user));
            awaitCondition(5_000L, "Expected card to converge to Protected after one-time add", () ->
                    act.ui(R.id.gmsGuardAddBtn).getVisibility() == View.GONE
                            && context.getString(R.string.gms_guard_status_protected)
                                    .equals(((TextView) act.ui(R.id.gmsGuardStatusText)).getText().toString()));
        } finally {
            if (activity != null) {
                activity.finish();
                in.waitForIdleSync();
            }
            restoreSystemWhitelist(user, original);
        }
    }

    @Test public void addGuidesShizukuBeforeConsentEnforcesPermissionTimeoutAndHandlesWriteFailure() throws Exception {
        requireEmulator();
        int user = Process.myUid() / 100000;
        String original = readSystemWhitelistRaw(user);
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
        List<Intent> viewed = new ArrayList<>();
        Instrumentation.ActivityMonitor viewMonitor = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (Intent.ACTION_VIEW.equals(intent.getAction())) {
                    viewed.add(new Intent(intent));
                    return new Instrumentation.ActivityResult(0, null);
                }
                return null;
            }
        };
        in.addMonitor(viewMonitor);
        MainActivity activity = null;
        try {
            putSystemWhitelist(user, "com.example.only");
            ShizukuBridge.installedOverrideForTest = Boolean.FALSE;
            ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
            activity = launchMain();
            awaitRuntimeIdle();
            final MainActivity act = activity;
            LocaleList locales = act.getResources().getConfiguration().getLocales();
            String expectedDownloadUrl = DiagnosticGrantTarget.shizukuDownloadUrl(
                    locales.isEmpty() ? Locale.getDefault() : locales.get(0));

            // 1. Shizuku missing: tapping button guides directly (no wasted consent dialog) -> download URL.
            in.runOnMainSync(() -> {
                act.selectTab(R.id.nav_settings);
                act.renderConnection();
                act.ui(R.id.gmsGuardAddBtn).performClick();
                assertNull("Must not ask for consent before Shizuku is installed", act.activeGmsGuardConsentDialog);
                assertNotNull("Expected Shizuku missing dialog", act.activeGmsGuardShizukuDialog);
                assertTrue(act.activeGmsGuardShizukuDialog.isShowing());
                TextView msg = act.activeGmsGuardShizukuDialog.findViewById(android.R.id.message);
                assertEquals(context.getString(R.string.gms_guard_shizuku_missing_message),
                        msg.getText().toString());
                Button positive = act.activeGmsGuardShizukuDialog.getButton(DialogInterface.BUTTON_POSITIVE);
                assertEquals(context.getString(R.string.shizuku_get_action), positive.getText().toString());
                positive.performClick();
            });
            in.waitForIdleSync();
            assertEquals(1, viewed.size());
            assertEquals(expectedDownloadUrl, viewed.get(0).getDataString());
            assertTrue(viewed.get(0).hasCategory(Intent.CATEGORY_BROWSABLE));

            // 1b. Missing dialog auto-dismisses when Shizuku binder becomes alive.
            in.runOnMainSync(() -> {
                act.ui(R.id.gmsGuardAddBtn).performClick();
                assertNotNull(act.activeGmsGuardShizukuDialog);
                assertTrue(act.activeGmsGuardShizukuDialog.isShowing());
                ShizukuBridge.runningOverrideForTest = Boolean.TRUE;
                ShizukuBridge.notifyChangedForTest();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> assertNull("Missing dialog must auto-dismiss once Shizuku is alive",
                    act.activeGmsGuardShizukuDialog));

            // 2. Shizuku installed but stopped: guides directly without wasted consent -> auto-dismisses when started.
            ShizukuBridge.installedOverrideForTest = Boolean.TRUE;
            ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
            in.runOnMainSync(() -> {
                act.renderConnection();
                assertEquals(context.getString(R.string.gms_guard_status_unlisted_shizuku_stopped),
                        ((TextView) act.ui(R.id.gmsGuardStatusText)).getText().toString());
                act.ui(R.id.gmsGuardAddBtn).performClick();
                assertNull("Must not ask for consent before Shizuku is running", act.activeGmsGuardConsentDialog);
                assertNotNull("Expected Shizuku stopped dialog", act.activeGmsGuardShizukuDialog);
                assertTrue(act.activeGmsGuardShizukuDialog.isShowing());
                TextView msg = act.activeGmsGuardShizukuDialog.findViewById(android.R.id.message);
                assertEquals(context.getString(R.string.gms_guard_shizuku_stopped_message),
                        msg.getText().toString());
                Button positive = act.activeGmsGuardShizukuDialog.getButton(DialogInterface.BUTTON_POSITIVE);
                assertEquals(context.getString(R.string.gms_guard_action_open_shizuku),
                        positive.getText().toString());
                ShizukuBridge.runningOverrideForTest = Boolean.TRUE;
                ShizukuBridge.notifyChangedForTest();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> assertNull("Stopped dialog must auto-dismiss once Shizuku starts",
                    act.activeGmsGuardShizukuDialog));

            // 3. Independent permission request ownership + timeout: wrong ID cannot cancel, timeout denies & unlocks.
            ShizukuBridge.guardPermissionTimeoutOverrideMsForTest = 200L;
            CountDownLatch timedOut = new CountDownLatch(1);
            AtomicInteger timeoutResult = new AtomicInteger(Integer.MIN_VALUE);
            long[] reqId = new long[1];
            in.runOnMainSync(() -> {
                reqId[0] = ShizukuBridge.startPendingGuardPermissionForTest(result -> {
                    timeoutResult.set(result);
                    timedOut.countDown();
                });
                assertTrue(ShizukuBridge.isRequestingGuardPermission(reqId[0]));
                ShizukuBridge.cancelGuardPermissionRequest(reqId[0] + 999L);
                assertTrue("Unowned request ID must not cancel active permission request",
                        ShizukuBridge.isRequestingGuardPermission(reqId[0]));
                act.renderConnection();
                View statusDot = act.ui(R.id.gmsGuardStatusDot);
                TextView statusView = act.ui(R.id.gmsGuardStatusText);
                int primaryColor = MaterialColors.getColor(statusDot, androidx.appcompat.R.attr.colorPrimary);
                assertEquals("Connecting state should switch status dot to primary advisory color",
                        primaryColor, statusDot.getBackgroundTintList().getDefaultColor());
                assertEquals("Connecting state should announce connection progress instead of repeating unlisted text",
                        context.getString(R.string.shizuku_grant_connect_first), statusView.getText().toString());
                assertErrorPrefixSpanCount(statusView, 0, 0);
                assertFalse("Guard button must disable while awaiting permission",
                        act.ui(R.id.gmsGuardAddBtn).isEnabled());
                assertFalse("Diagnostic Shizuku button must disable while guard awaits permission",
                        act.ui(R.id.shizukuGrantBtn).isEnabled());
            });
            assertTrue("Independent timeout must terminate hung permission request without onResume",
                    timedOut.await(3, TimeUnit.SECONDS));
            assertEquals(PackageManager.PERMISSION_DENIED, timeoutResult.get());
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertFalse(ShizukuBridge.isRequestingGuardPermission());
                act.renderConnection();
                View statusDot = act.ui(R.id.gmsGuardStatusDot);
                TextView statusView = act.ui(R.id.gmsGuardStatusText);
                int errorColor = MaterialColors.getColor(statusDot, androidx.appcompat.R.attr.colorError);
                assertEquals("Returning from connecting to unlisted must restore error dot color",
                        errorColor, statusDot.getBackgroundTintList().getDefaultColor());
                assertEquals(context.getString(R.string.gms_guard_status_unlisted), statusView.getText().toString());
                assertErrorPrefixSpanCount(statusView, 1, errorColor);
                assertTrue(act.ui(R.id.gmsGuardAddBtn).isEnabled());
            });
            ShizukuBridge.guardPermissionTimeoutOverrideMsForTest = -1L;

            // 3b. Expired elapsedRealtime deadline coerces a late GRANTED callback to DENIED (deep-sleep safe).
            AtomicInteger lateResult = new AtomicInteger(Integer.MIN_VALUE);
            in.runOnMainSync(() -> {
                long lateReqId = ShizukuBridge.startPendingGuardPermissionForTest(lateResult::set);
                ShizukuBridge.expireGuardPermissionDeadlineForTest(lateReqId);
                ShizukuBridge.deliverGuardPermissionResultForTest(lateReqId, PackageManager.PERMISSION_GRANTED);
            });
            in.waitForIdleSync();
            assertEquals("Expired permission request must never accept a late GRANTED callback",
                    PackageManager.PERMISSION_DENIED, lateResult.get());

            // 4. Write failure (even with incomplete helper cleanup): leaves list untouched and keeps button enabled.
            ShizukuBridge.authorizedOverrideForTest = Boolean.TRUE;
            AtomicInteger failedCalls = new AtomicInteger();
            GmsFreezeGuard.rpcRunnerForTest = timeoutMs -> {
                failedCalls.incrementAndGet();
                return new ShizukuBridge.GuardRpcResult(ShizukuBridge.GuardRpcStatus.FAILED, true);
            };
            in.runOnMainSync(() -> {
                act.renderConnection();
                act.ui(R.id.gmsGuardAddBtn).performClick();
                assertNotNull(act.activeGmsGuardConsentDialog);
                TextView consentMsg = act.activeGmsGuardConsentDialog.findViewById(android.R.id.message);
                assertEquals(context.getString(R.string.gms_guard_consent_body),
                        consentMsg.getText().toString());
                act.activeGmsGuardConsentDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            in.waitForIdleSync();
            GmsFreezeGuard.awaitWorkerIdleForTest();
            assertEquals(1, failedCalls.get());
            assertEquals("com.example.only", readSystemWhitelistRaw(user));
            in.runOnMainSync(() -> {
                assertEquals(View.VISIBLE, act.ui(R.id.gmsGuardAddBtn).getVisibility());
                assertTrue("Button must remain enabled after write failure for retry",
                        act.ui(R.id.gmsGuardAddBtn).isEnabled());
            });
        } finally {
            in.removeMonitor(viewMonitor);
            if (activity != null) {
                activity.finish();
                in.waitForIdleSync();
            }
            restoreSystemWhitelist(user, original);
        }
    }

    @Test public void connectionEnvironmentAndFreezerDialogLinkToSettingsCardOnHyperOs() throws Exception {
        requireEmulator();
        int user = Process.myUid() / 100000;
        String original = readSystemWhitelistRaw(user);
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
        ShizukuBridge.installedOverrideForTest = Boolean.FALSE;
        ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
        MainActivity activity = null;
        PushRuntime.PolicySnapshot previousSnapshot = PushRuntime.policySnapshot;
        List<Intent> openedSettings = new ArrayList<>();
        Instrumentation.ActivityMonitor settingsMonitor = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                String action = intent.getAction();
                boolean standard = android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS.equals(action)
                        || android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(action)
                        || android.provider.Settings.ACTION_SYNC_SETTINGS.equals(action);
                boolean resolvableMiui = intent.getComponent() != null
                        && "com.miui.securitycenter".equals(intent.getComponent().getPackageName())
                        && context.getPackageManager().resolveActivity(
                                intent, PackageManager.ResolveInfoFlags.of(0)) != null;
                if (standard || resolvableMiui) {
                    openedSettings.add(new Intent(intent));
                    return new Instrumentation.ActivityResult(0, null);
                }
                return null;
            }
        };
        in.addMonitor(settingsMonitor);
        EnhancedRuntime.periodicRefreshPausedForTest = true;
        PushRuntime.setMonitoringEnabledForTest(context, false);
        try {
            putSystemWhitelist(user, "com.example.a");
            activity = launchMain();
            awaitRuntimeIdle();
            final MainActivity act = activity;
            boolean gmsInstalled = HyperOsSettings.isPackageInstalled(context, SystemPushPolicy.GMS_PACKAGE);
            GreezerParser.Report zeroFreeze = new GreezerParser.Report(0, null, false);
            GreezerParser.Report freezeReport = new GreezerParser.Report(2, 12000L, true);
            DeviceIdleParser.DeepDozeInfo normalDoze = new DeviceIdleParser.DeepDozeInfo(
                    1_800_000L, 240_000L, 30_000L, 1_800_000L);
            SystemPushPolicy healthyPolicy = SystemPushPolicy.evaluate(
                    Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, zeroFreeze, normalDoze);
            SystemPushPolicy freezerOnlyPolicy = SystemPushPolicy.evaluate(
                    Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, freezeReport, normalDoze);
            SystemPushPolicy dozeRestrictedPolicy = SystemPushPolicy.evaluate(
                    Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, freezeReport, normalDoze);

            // 1. Collapsed unlisted state pins unified envRowGmsKeepAlive in red with Settings action button -> jumps to Settings card.
            in.runOnMainSync(() -> {
                act.envAccessChecker = () -> true;
                act.selectTab(R.id.nav_connection);
                act.setEnvironmentExpanded(false);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                TextView badge = act.ui(R.id.envStatusBadge);
                View rowKeepAlive = act.ui(R.id.envRowGmsKeepAlive);
                View dotKeepAlive = act.ui(R.id.envGmsKeepAliveDot);
                TextView statusKeepAlive = act.ui(R.id.envGmsKeepAliveStatus);
                Button actionBtn = act.ui(R.id.envKeepAliveActionBtn);
                Button secondaryGuardBtn = act.ui(R.id.envGmsGuardActionBtn);
                TextView expandText = act.ui(R.id.envExpandText);
                LinearLayout items = act.ui(R.id.envItemsContainer);
                int errorColor = MaterialColors.getColor(statusKeepAlive, androidx.appcompat.R.attr.colorError);

                assertEquals(context.getString(R.string.env_badge_attention_one), badge.getText().toString());
                assertEquals(View.VISIBLE, items.getVisibility());
                assertEquals(View.VISIBLE, rowKeepAlive.getVisibility());
                assertEquals(0, items.indexOfChild(rowKeepAlive));
                assertEquals(context.getString(R.string.env_gms_keepalive_hyperos_unlisted),
                        statusKeepAlive.getText().toString());
                assertEquals(errorColor, statusKeepAlive.getCurrentTextColor());
                assertEquals(errorColor, dotKeepAlive.getBackgroundTintList().getDefaultColor());
                assertEquals(View.VISIBLE, actionBtn.getVisibility());
                assertEquals(View.GONE, secondaryGuardBtn.getVisibility());
                assertEquals(context.getString(R.string.env_action_open_gms_guard), actionBtn.getText().toString());
                assertEquals(context.getString(R.string.env_expand_all_details, 5), expandText.getText().toString());
                actionBtn.performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertEquals(R.id.nav_settings, act.currentTab());
                assertEquals(View.VISIBLE, act.ui(R.id.gmsGuardCard).getVisibility());
                // Also verify tapping the unified row itself jumps to the Settings card.
                act.selectTab(R.id.nav_connection);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                act.ui(R.id.envRowGmsKeepAlive).performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertEquals(R.id.nav_settings, act.currentTab());
                assertEquals(View.VISIBLE, act.ui(R.id.gmsGuardCard).getVisibility());
            });

            // 2. Unlisted + 24h freezes combines both signals in the same row and jumps straight to Settings card.
            in.runOnMainSync(() -> {
                act.selectTab(R.id.nav_connection);
                act.setEnvironmentExpanded(true);
            });
            awaitRuntimeIdle();
            in.runOnMainSync(() -> {
                act.renderEnvironment(NetworkProbe.State.REACHABLE, freezerOnlyPolicy, true, false, false);
                String keepAliveText = ((TextView) act.ui(R.id.envGmsKeepAliveStatus)).getText().toString();
                assertEquals(context.getString(R.string.env_gms_keepalive_hyperos_unlisted) + "\n"
                        + context.getString(R.string.gms_freezer_anomaly_max_net, 2,
                                context.getString(R.string.duration_seconds, 12)),
                        keepAliveText);
                assertEquals(context.getString(R.string.env_action_open_gms_guard),
                        ((Button) act.ui(R.id.envKeepAliveActionBtn)).getText().toString());
                assertEquals(View.GONE, act.ui(R.id.envGmsGuardActionBtn).getVisibility());
                act.ui(R.id.envRowGmsKeepAlive).performClick();
                assertNull("Unlisted row should navigate straight to Settings without an extra dialog",
                        act.activeEnvInfoDialog);
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertEquals(R.id.nav_settings, act.currentTab());
                assertEquals(View.VISIBLE, act.ui(R.id.gmsGuardCard).getVisibility());
            });

            // 2b. Dual Doze anomaly + Unlisted exposes standard battery-optimization button + direct guard button,
            //     keeps Settings red dot active, sets accurate a11y ACTION_CLICK label, and launches expected intent.
            in.runOnMainSync(() -> {
                act.selectTab(R.id.nav_connection);
                act.setEnvironmentExpanded(false);
                PushRuntime.setProbeStateForTest(NetworkProbe.State.REACHABLE);
                PushRuntime.PolicySnapshot dualSnapshot = new PushRuntime.PolicySnapshot(
                        new PushRuntime.AppPolicy("com.example.a", null), dozeRestrictedPolicy, 201);
                PushRuntime.policySnapshot = dualSnapshot;
                act.renderConnection(dualSnapshot);
                assertEquals(context.getString(R.string.env_gms_keepalive_hyperos_doze_and_unlisted) + "\n"
                        + context.getString(R.string.gms_freezer_anomaly_max_net, 2,
                                context.getString(R.string.duration_seconds, 12)),
                        ((TextView) act.ui(R.id.envGmsKeepAliveStatus)).getText().toString());
                assertEquals(View.VISIBLE, act.ui(R.id.envKeepAliveActionBtn).getVisibility());
                assertEquals(context.getString(R.string.env_action_gms_doze_settings),
                        ((Button) act.ui(R.id.envKeepAliveActionBtn)).getText().toString());
                assertEquals(View.VISIBLE, act.ui(R.id.envGmsGuardActionBtn).getVisibility());
                assertEquals(context.getString(R.string.env_action_open_gms_guard),
                        ((Button) act.ui(R.id.envGmsGuardActionBtn)).getText().toString());
                BottomNavigationView nav = act.ui(R.id.bottomNav);
                BadgeDrawable settingsBadge = nav.getBadge(R.id.nav_settings);
                assertNotNull("Dual anomaly must still light Settings tab red dot", settingsBadge);
                assertTrue(settingsBadge.isVisible());
                androidx.core.view.accessibility.AccessibilityNodeInfoCompat info =
                        androidx.core.view.accessibility.AccessibilityNodeInfoCompat.obtain();
                androidx.core.view.ViewCompat.onInitializeAccessibilityNodeInfo(act.ui(R.id.envRowGmsKeepAlive), info);
                CharSequence clickLabel = null;
                for (androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat a
                        : info.getActionList()) {
                    if (a.getId() == androidx.core.view.accessibility.AccessibilityNodeInfoCompat.ACTION_CLICK) {
                        clickLabel = a.getLabel();
                        break;
                    }
                }
                assertEquals(context.getString(gmsInstalled
                        ? R.string.env_a11y_open_gms_doze_settings : R.string.env_a11y_open_sync_settings),
                        clickLabel);
                // Render with synthetic revision -1 to test intent without live PowerManager overriding Doze=FALSE.
                act.renderEnvironment(NetworkProbe.State.REACHABLE, dozeRestrictedPolicy, true, false, false);
                openedSettings.clear();
                act.ui(R.id.envKeepAliveActionBtn).performClick();
                assertEquals(1, openedSettings.size());
                assertEquals(gmsInstalled
                        ? android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
                        : android.provider.Settings.ACTION_SYNC_SETTINGS,
                        openedSettings.get(0).getAction());
                // Secondary guard button jumps straight to Settings guard card from the dual anomaly state.
                act.ui(R.id.envGmsGuardActionBtn).performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertEquals(R.id.nav_settings, act.currentTab());
                assertEquals(View.VISIBLE, act.ui(R.id.gmsGuardCard).getVisibility());
            });

            // 3. List absent (null): converges to Healthy (5 items) without trapping in INCOMPLETE;
            //    ungranted taps route to Settings top; granted freezes show HyperOS dialog with battery settings escape hatch;
            //    double-clicking positive fires only once; live list mutation blocks stale dialog clicks (both rev -1 and >= 0).
            deleteSystemWhitelist(user);
            in.runOnMainSync(() -> {
                act.selectTab(R.id.nav_connection);
                act.setEnvironmentExpanded(false);
            });
            awaitRuntimeIdle();
            in.runOnMainSync(() -> {
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                assertEquals(context.getString(R.string.env_badge_normal),
                        ((TextView) act.ui(R.id.envStatusBadge)).getText().toString());
                assertEquals(context.getString(R.string.env_summary_healthy_full),
                        ((TextView) act.ui(R.id.envSummaryText)).getText().toString());
                assertEquals(context.getString(R.string.env_expand_details, 5),
                        ((TextView) act.ui(R.id.envExpandText)).getText().toString());
                assertEquals(View.GONE, act.ui(R.id.envItemsContainer).getVisibility());
                assertEquals(View.GONE, act.ui(R.id.envKeepAliveActionBtn).getVisibility());

                act.setEnvironmentExpanded(true);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                assertEquals(context.getString(R.string.env_gms_keepalive_hyperos_ok_unavailable_full),
                        ((TextView) act.ui(R.id.envGmsKeepAliveStatus)).getText().toString());

                // Ungranted unavailable routes to Settings top (diagnostic access + guard cards).
                act.envAccessChecker = () -> false;
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, false, false, false);
                assertEquals(context.getString(R.string.env_gms_keepalive_hyperos_ungranted_unavailable),
                        ((TextView) act.ui(R.id.envGmsKeepAliveStatus)).getText().toString());
                act.ui(R.id.envRowGmsKeepAlive).performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertEquals(R.id.nav_settings, act.currentTab());

                // Granted unavailable with 24h freezes -> dialog retains battery settings action, and double-click fires once.
                act.envAccessChecker = () -> true;
                act.selectTab(R.id.nav_connection);
                act.setEnvironmentExpanded(true);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, freezerOnlyPolicy, true, false, false);
                TextView statusKeepAlive = act.ui(R.id.envGmsKeepAliveStatus);
                int bodyColor = MaterialColors.getColor(
                        statusKeepAlive, com.google.android.material.R.attr.colorOnSurfaceVariant);
                assertEquals(context.getString(R.string.env_gms_keepalive_hyperos_ok_unavailable_doze) + "\n"
                        + context.getString(R.string.gms_freezer_anomaly_max_net, 2,
                                context.getString(R.string.duration_seconds, 12)),
                        statusKeepAlive.getText().toString());
                assertEquals(bodyColor, statusKeepAlive.getCurrentTextColor());

                act.ui(R.id.envRowGmsKeepAlive).performClick();
                assertNotNull(act.activeEnvInfoDialog);
                TextView msg = act.activeEnvInfoDialog.findViewById(android.R.id.message);
                assertEquals(context.getString(R.string.env_gms_freezer_dialog_body_hyperos),
                        msg.getText().toString());
                Button positive = act.activeEnvInfoDialog.getButton(DialogInterface.BUTTON_POSITIVE);
                Button neutral = act.activeEnvInfoDialog.getButton(DialogInterface.BUTTON_NEUTRAL);
                assertEquals(context.getString(R.string.env_action_gms_battery), positive.getText().toString());
                assertTrue(neutral == null || neutral.getVisibility() != View.VISIBLE);

                openedSettings.clear();
                positive.performClick();
                positive.performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertEquals("Back-to-back dialog positive clicks must launch settings only once",
                        1, openedSettings.size());
                assertNull(act.activeEnvInfoDialog);

                // Live list mutation under rev >= 0 must block stale battery-settings dialog positive click.
                PushRuntime.setProbeStateForTest(NetworkProbe.State.REACHABLE);
                PushRuntime.PolicySnapshot unavailableFreezeSnapshot = new PushRuntime.PolicySnapshot(
                        new PushRuntime.AppPolicy(null, null), freezerOnlyPolicy, 202);
                PushRuntime.policySnapshot = unavailableFreezeSnapshot;
                act.renderConnection(unavailableFreezeSnapshot);
                act.ui(R.id.envRowGmsKeepAlive).performClick();
                assertNotNull(act.activeEnvInfoDialog);
            });
            putSystemWhitelist(user, "com.example.a," + SystemPushPolicy.GMS_PACKAGE);
            in.runOnMainSync(() -> {
                openedSettings.clear();
                assertNotNull(act.activeEnvInfoDialog);
                act.activeEnvInfoDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertEquals("Stale dialog click under rev >= 0 must not launch settings after list becomes listed",
                        0, openedSettings.size());
                assertNull("Stale dialog must dismiss when live list state changed", act.activeEnvInfoDialog);
            });

            // 4. Listed: collapsed converges to Healthy (5 items); expanded shows OK green dot + merged copy,
            //    tapping routes to Settings guard card; freezes show single-button Close listed dialog (zero dead-end jump).
            in.runOnMainSync(() -> {
                act.selectTab(R.id.nav_connection);
                act.setEnvironmentExpanded(false);
            });
            awaitRuntimeIdle();
            in.runOnMainSync(() -> {
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                assertEquals(context.getString(R.string.env_badge_normal),
                        ((TextView) act.ui(R.id.envStatusBadge)).getText().toString());
                assertEquals(context.getString(R.string.env_expand_details, 5),
                        ((TextView) act.ui(R.id.envExpandText)).getText().toString());
                assertEquals(View.GONE, act.ui(R.id.envKeepAliveActionBtn).getVisibility());

                act.setEnvironmentExpanded(true);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                View dotKeepAlive = act.ui(R.id.envGmsKeepAliveDot);
                TextView statusKeepAlive = act.ui(R.id.envGmsKeepAliveStatus);
                int okColor = MaterialColors.harmonizeWithPrimary(act, act.getColor(R.color.md_status_ok));
                int bodyColor = MaterialColors.getColor(
                        statusKeepAlive, com.google.android.material.R.attr.colorOnSurfaceVariant);
                assertEquals(okColor, dotKeepAlive.getBackgroundTintList().getDefaultColor());
                assertEquals(context.getString(R.string.env_gms_keepalive_hyperos_ok_full),
                        statusKeepAlive.getText().toString());
                assertEquals(bodyColor, statusKeepAlive.getCurrentTextColor());
                act.ui(R.id.envRowGmsKeepAlive).performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertEquals("Tapping listed healthy keep-alive row on HyperOS must route to Settings guard card",
                        R.id.nav_settings, act.currentTab());
                assertEquals(View.VISIBLE, act.ui(R.id.gmsGuardCard).getVisibility());

                act.selectTab(R.id.nav_connection);
                act.setEnvironmentExpanded(true);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, freezerOnlyPolicy, true, false, false);
                assertEquals(context.getString(R.string.env_gms_keepalive_hyperos_ok_listed) + "\n"
                        + context.getString(R.string.gms_freezer_anomaly_max_net, 2,
                                context.getString(R.string.duration_seconds, 12)),
                        ((TextView) act.ui(R.id.envGmsKeepAliveStatus)).getText().toString());

                act.ui(R.id.envRowGmsKeepAlive).performClick();
                assertNotNull(act.activeEnvInfoDialog);
                TextView msg = act.activeEnvInfoDialog.findViewById(android.R.id.message);
                assertEquals(context.getString(R.string.env_gms_freezer_dialog_body_listed),
                        msg.getText().toString());
                Button positive = act.activeEnvInfoDialog.getButton(DialogInterface.BUTTON_POSITIVE);
                Button negative = act.activeEnvInfoDialog.getButton(DialogInterface.BUTTON_NEGATIVE);
                Button neutral = act.activeEnvInfoDialog.getButton(DialogInterface.BUTTON_NEUTRAL);
                assertEquals(context.getString(R.string.about_close_action), positive.getText().toString());
                assertTrue("Listed freezer dialog should only show Close",
                        negative == null || negative.getVisibility() != View.VISIBLE);
                assertTrue(neutral == null || neutral.getVisibility() != View.VISIBLE);
                positive.performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertNull(act.activeEnvInfoDialog);
                assertEquals(R.id.nav_connection, act.currentTab());
            });
        } finally {
            in.removeMonitor(settingsMonitor);
            PushRuntime.policySnapshot = previousSnapshot;
            EnhancedRuntime.periodicRefreshPausedForTest = false;
            PushRuntime.setMonitoringEnabledForTest(context, true);
            if (activity != null) {
                activity.finish();
                in.waitForIdleSync();
            }
            restoreSystemWhitelist(user, original);
        }
    }

    @Test public void environmentQuickAddConfirmsInPlaceWhenShizukuRunningAndHandlesBusyAndRaceStates()
            throws Exception {
        requireEmulator();
        int user = Process.myUid() / 100000;
        String original = readSystemWhitelistRaw(user);
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
        ShizukuBridge.installedOverrideForTest = Boolean.TRUE;
        ShizukuBridge.runningOverrideForTest = Boolean.TRUE;
        ShizukuBridge.authorizedOverrideForTest = Boolean.TRUE;
        AtomicInteger rpcCalls = new AtomicInteger();
        GmsFreezeGuard.rpcRunnerForTest = timeoutMs -> {
            rpcCalls.incrementAndGet();
            try {
                String current = readSystemWhitelistRaw(user);
                PackageList.AppendResult appended = PackageList.appendIfAbsent(
                        "null".equals(current) ? "" : current,
                        SystemPushPolicy.GMS_PACKAGE);
                if (!appended.changed()) {
                    return new ShizukuBridge.GuardRpcResult(ShizukuBridge.GuardRpcStatus.ALREADY_PRESENT, false);
                }
                putSystemWhitelist(user, appended.value());
                return new ShizukuBridge.GuardRpcResult(ShizukuBridge.GuardRpcStatus.APPLIED, false);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        PushRuntime.PolicySnapshot previousSnapshot = PushRuntime.policySnapshot;
        EnhancedRuntime.periodicRefreshPausedForTest = true;
        PushRuntime.setMonitoringEnabledForTest(context, false);
        MainActivity activity = null;
        try {
            putSystemWhitelist(user, "com.example.a");
            activity = launchMain();
            awaitRuntimeIdle();
            final MainActivity act = activity;
            GreezerParser.Report zeroFreeze = new GreezerParser.Report(0, null, false);
            DeviceIdleParser.DeepDozeInfo normalDoze = new DeviceIdleParser.DeepDozeInfo(
                    1_800_000L, 240_000L, 30_000L, 1_800_000L);
            SystemPushPolicy healthyPolicy = SystemPushPolicy.evaluate(
                    Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, zeroFreeze, normalDoze);
            SystemPushPolicy dozeRestrictedPolicy = SystemPushPolicy.evaluate(
                    Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, zeroFreeze, normalDoze);

            // 1. Shizuku running + unlisted: Home Environment exposes in-place quick add on button and row,
            //    keeping user on Connection tab; cancel performs zero writes.
            in.runOnMainSync(() -> {
                act.envAccessChecker = () -> true;
                act.selectTab(R.id.nav_connection);
                act.setEnvironmentExpanded(false);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                TextView statusKeepAlive = act.ui(R.id.envGmsKeepAliveStatus);
                Button actionBtn = act.ui(R.id.envKeepAliveActionBtn);
                assertEquals(context.getString(R.string.env_gms_keepalive_hyperos_unlisted_shizuku_ready),
                        statusKeepAlive.getText().toString());
                assertEquals(View.VISIBLE, actionBtn.getVisibility());
                assertTrue(actionBtn.isEnabled());
                assertEquals(context.getString(R.string.env_action_add_gms_guard), actionBtn.getText().toString());
                assertEquals(context.getString(R.string.env_action_add_gms_guard),
                        readClickA11yLabel(act.ui(R.id.envRowGmsKeepAlive)));

                actionBtn.performClick();
                assertEquals("Quick add must keep user on Connection tab", R.id.nav_connection, act.currentTab());
                assertNotNull("Expected in-place consent dialog", act.activeGmsGuardConsentDialog);
                assertTrue(act.activeGmsGuardConsentDialog.isShowing());
                act.activeGmsGuardConsentDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
            });
            in.waitForIdleSync();
            GmsFreezeGuard.awaitWorkerIdleForTest();
            assertEquals(0, rpcCalls.get());
            assertEquals("com.example.a", readSystemWhitelistRaw(user));

            // 2. Tapping the unified row directly also opens the in-place consent dialog on Connection tab.
            in.runOnMainSync(() -> {
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                act.ui(R.id.envRowGmsKeepAlive).performClick();
                assertEquals(R.id.nav_connection, act.currentTab());
                assertNotNull(act.activeGmsGuardConsentDialog);
                assertTrue(act.activeGmsGuardConsentDialog.isShowing());
                act.activeGmsGuardConsentDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
            });
            in.waitForIdleSync();

            // 3. Dual Doze + unlisted anomaly exposes in-place quick add on secondary guard button.
            in.runOnMainSync(() -> {
                act.renderEnvironment(NetworkProbe.State.REACHABLE, dozeRestrictedPolicy, true, false, false);
                Button primaryBtn = act.ui(R.id.envKeepAliveActionBtn);
                Button secondaryBtn = act.ui(R.id.envGmsGuardActionBtn);
                assertEquals(View.VISIBLE, primaryBtn.getVisibility());
                assertTrue(primaryBtn.isEnabled());
                assertEquals(context.getString(R.string.env_action_gms_doze_settings), primaryBtn.getText().toString());
                assertEquals(View.VISIBLE, secondaryBtn.getVisibility());
                assertTrue(secondaryBtn.isEnabled());
                assertEquals(context.getString(R.string.env_action_add_gms_guard), secondaryBtn.getText().toString());
                secondaryBtn.performClick();
                assertEquals(R.id.nav_connection, act.currentTab());
                assertNotNull(act.activeGmsGuardConsentDialog);
                assertTrue(act.activeGmsGuardConsentDialog.isShowing());
                act.activeGmsGuardConsentDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
            });
            in.waitForIdleSync();

            // 4. Pending guard permission request disables home quick-add button, shows Connecting...,
            //    removes TalkBack ACTION_CLICK in favor of state description, updates status text,
            //    and re-enables properly when switching to Doze settings or clearing request.
            in.runOnMainSync(() -> {
                long reqId = ShizukuBridge.startPendingGuardPermissionForTest(result -> { });
                assertTrue(ShizukuBridge.isRequestingGuardPermission(reqId));
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                Button actionBtn = act.ui(R.id.envKeepAliveActionBtn);
                TextView statusKeepAlive = act.ui(R.id.envGmsKeepAliveStatus);
                assertFalse("Home quick-add button must disable while connecting Shizuku", actionBtn.isEnabled());
                assertEquals(context.getString(R.string.shizuku_connecting), actionBtn.getText().toString());
                assertEquals(context.getString(R.string.shizuku_grant_connect_first),
                        statusKeepAlive.getText().toString());
                androidx.core.view.accessibility.AccessibilityNodeInfoCompat connectingInfo =
                        readA11yNodeInfo(act.ui(R.id.envRowGmsKeepAlive));
                assertFalse("Blocked keep-alive row must not advertise clickable to TalkBack",
                        connectingInfo.isClickable());
                assertNull("Blocked keep-alive row must not advertise ACTION_CLICK",
                        readClickA11yLabel(act.ui(R.id.envRowGmsKeepAlive)));
                assertEquals(context.getString(R.string.shizuku_grant_connect_first),
                        String.valueOf(connectingInfo.getStateDescription()));
                act.ui(R.id.envRowGmsKeepAlive).performClick();
                assertNull("Row tap while connecting must not open consent dialog", act.activeGmsGuardConsentDialog);
                assertEquals(R.id.nav_connection, act.currentTab());

                // Switching to Doze settings must re-enable primary button & row Doze action while keeping
                // secondary guard button disabled.
                act.renderEnvironment(NetworkProbe.State.REACHABLE, dozeRestrictedPolicy, true, false, false);
                assertTrue("Primary Doze button must remain enabled", actionBtn.isEnabled());
                assertEquals(context.getString(R.string.env_action_gms_doze_settings), actionBtn.getText().toString());
                assertNotNull("Dual-anomaly row must keep Doze ACTION_CLICK enabled",
                        readClickA11yLabel(act.ui(R.id.envRowGmsKeepAlive)));
                Button secondaryBtn = act.ui(R.id.envGmsGuardActionBtn);
                assertFalse("Secondary guard button must stay disabled while connecting", secondaryBtn.isEnabled());
                assertEquals(context.getString(R.string.shizuku_connecting), secondaryBtn.getText().toString());

                ShizukuBridge.cancelGuardPermissionRequestForTest();
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                assertTrue(actionBtn.isEnabled());
                assertEquals(context.getString(R.string.env_action_add_gms_guard), actionBtn.getText().toString());
                assertEquals(context.getString(R.string.env_action_add_gms_guard),
                        readClickA11yLabel(act.ui(R.id.envRowGmsKeepAlive)));
            });

            // 5. Race: Shizuku stops right before user taps quick-add button -> opens Shizuku-stopped guidance dialog.
            in.runOnMainSync(() -> {
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
                act.ui(R.id.envKeepAliveActionBtn).performClick();
                assertNull("Must not open consent dialog when Shizuku stopped", act.activeGmsGuardConsentDialog);
                assertNotNull("Expected Shizuku stopped guidance dialog on race", act.activeGmsGuardShizukuDialog);
                assertTrue(act.activeGmsGuardShizukuDialog.isShowing());
                act.activeGmsGuardShizukuDialog.dismiss();
                ShizukuBridge.runningOverrideForTest = Boolean.TRUE;
            });
            in.waitForIdleSync();

            // 5b. Race: GMS is added externally right before user taps quick-add -> stays on Connection tab without consent dialog.
            in.runOnMainSync(() -> {
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
            });
            putSystemWhitelist(user, "com.example.a," + SystemPushPolicy.GMS_PACKAGE);
            in.runOnMainSync(() -> {
                act.ui(R.id.envKeepAliveActionBtn).performClick();
                assertEquals("Already-listed race must stay on Connection tab", R.id.nav_connection, act.currentTab());
                assertNull("Already-listed race must not open consent dialog", act.activeGmsGuardConsentDialog);
            });
            putSystemWhitelist(user, "com.example.a");
            in.waitForIdleSync();

            // 6. Confirming in-place quick add appends GMS once, stays on Connection tab, and clears red dot & list anomaly
            //    deterministically regardless of whether the emulator image's live GMS Doze state is true, false, or null.
            boolean liveDozeRestricted = Boolean.FALSE.equals(PushRuntime.readGmsDoze(context));
            in.runOnMainSync(() -> {
                PushRuntime.setProbeStateForTest(NetworkProbe.State.REACHABLE);
                PushRuntime.PolicySnapshot listedWatchSnapshot = new PushRuntime.PolicySnapshot(
                        new PushRuntime.AppPolicy("com.example.a", null),
                        liveDozeRestricted ? dozeRestrictedPolicy : healthyPolicy,
                        301);
                PushRuntime.policySnapshot = listedWatchSnapshot;
                act.renderConnection(listedWatchSnapshot);
                View quickAddBtn = act.ui(liveDozeRestricted
                        ? R.id.envGmsGuardActionBtn
                        : R.id.envKeepAliveActionBtn);
                assertEquals(View.VISIBLE, quickAddBtn.getVisibility());
                assertEquals(context.getString(R.string.env_action_add_gms_guard),
                        ((Button) quickAddBtn).getText().toString());
                quickAddBtn.performClick();
                assertNotNull(act.activeGmsGuardConsentDialog);
                assertTrue(act.activeGmsGuardConsentDialog.isShowing());
                act.activeGmsGuardConsentDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            in.waitForIdleSync();
            GmsFreezeGuard.awaitWorkerIdleForTest();
            assertEquals(1, rpcCalls.get());
            assertEquals("com.example.a," + SystemPushPolicy.GMS_PACKAGE, readSystemWhitelistRaw(user));
            awaitCondition(5_000L, "Expected Connection tab to clear unlisted anomaly in place after quick add", () ->
                    act.currentTab() == R.id.nav_connection
                            && act.ui(R.id.envGmsGuardActionBtn).getVisibility() == View.GONE
                            && (liveDozeRestricted
                                    ? context.getString(R.string.env_action_gms_doze_settings)
                                            .equals(((Button) act.ui(R.id.envKeepAliveActionBtn)).getText().toString())
                                    : act.ui(R.id.envKeepAliveActionBtn).getVisibility() == View.GONE)
                            && ((BottomNavigationView) act.ui(R.id.bottomNav)).getBadge(R.id.nav_settings) == null);
            in.runOnMainSync(() -> {
                act.setEnvironmentExpanded(true);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                assertEquals(context.getString(R.string.env_badge_normal),
                        ((TextView) act.ui(R.id.envStatusBadge)).getText().toString());
                assertEquals(context.getString(R.string.env_gms_keepalive_hyperos_ok_full),
                        ((TextView) act.ui(R.id.envGmsKeepAliveStatus)).getText().toString());
                assertNull(act.ui(R.id.settingsScroll));
                act.selectTab(R.id.nav_settings);
                assertEquals(context.getString(R.string.gms_guard_status_protected),
                        ((TextView) act.ui(R.id.gmsGuardStatusText)).getText().toString());
            });
        } finally {
            PushRuntime.policySnapshot = previousSnapshot;
            EnhancedRuntime.periodicRefreshPausedForTest = false;
            PushRuntime.setMonitoringEnabledForTest(context, true);
            if (activity != null) {
                activity.finish();
                in.waitForIdleSync();
            }
            restoreSystemWhitelist(user, original);
        }
    }

    @Test public void environmentStartShizukuShortcutAndSettingsAdbDialogWorkEndToEnd() throws Exception {
        requireEmulator();
        int user = Process.myUid() / 100000;
        String original = readSystemWhitelistRaw(user);
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
        ShizukuBridge.installedOverrideForTest = Boolean.TRUE;
        ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
        PushRuntime.PolicySnapshot previousSnapshot = PushRuntime.policySnapshot;
        EnhancedRuntime.periodicRefreshPausedForTest = true;
        PushRuntime.setMonitoringEnabledForTest(context, false);
        MainActivity activity = null;
        try {
            putSystemWhitelist(user, "android,com.acme.one:0,@keep,com.acme.two");
            activity = launchMain();
            awaitRuntimeIdle();
            final MainActivity act = activity;
            GreezerParser.Report zeroFreeze = new GreezerParser.Report(0, null, false);
            DeviceIdleParser.DeepDozeInfo normalDoze = new DeviceIdleParser.DeepDozeInfo(
                    1_800_000L, 240_000L, 30_000L, 1_800_000L);
            SystemPushPolicy healthyPolicy = SystemPushPolicy.evaluate(
                    Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, zeroFreeze, normalDoze);
            SystemPushPolicy dozeRestrictedPolicy = SystemPushPolicy.evaluate(
                    Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, zeroFreeze, normalDoze);

            // 1. Shizuku installed but stopped: Home Environment surfaces Start Shizuku shortcut + neutral Open Settings.
            in.runOnMainSync(() -> {
                act.envAccessChecker = () -> true;
                act.selectTab(R.id.nav_connection);
                act.setEnvironmentExpanded(false);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                TextView statusKeepAlive = act.ui(R.id.envGmsKeepAliveStatus);
                Button actionBtn = act.ui(R.id.envKeepAliveActionBtn);
                assertEquals(context.getString(R.string.env_gms_keepalive_hyperos_unlisted_shizuku_stopped),
                        statusKeepAlive.getText().toString());
                assertEquals(View.VISIBLE, actionBtn.getVisibility());
                assertTrue(actionBtn.isEnabled());
                assertEquals(context.getString(R.string.env_action_start_shizuku_gms_guard),
                        actionBtn.getText().toString());
                assertEquals(context.getString(R.string.env_action_start_shizuku_gms_guard),
                        readClickA11yLabel(act.ui(R.id.envRowGmsKeepAlive)));

                // Dual anomaly exposes Start Shizuku on the secondary button.
                act.renderEnvironment(NetworkProbe.State.REACHABLE, dozeRestrictedPolicy, true, false, false);
                assertEquals(context.getString(R.string.env_action_start_shizuku_gms_guard),
                        ((Button) act.ui(R.id.envGmsGuardActionBtn)).getText().toString());

                // Tapping Start Shizuku on Connection opens guidance dialog in place with Open Settings neutral button.
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                actionBtn.performClick();
                assertEquals(R.id.nav_connection, act.currentTab());
                assertNull("Must not ask for consent before Shizuku runs", act.activeGmsGuardConsentDialog);
                assertNotNull("Expected Shizuku stopped dialog from Connection", act.activeGmsGuardShizukuDialog);
                assertTrue(act.activeGmsGuardShizukuDialog.isShowing());
                Button positive = act.activeGmsGuardShizukuDialog.getButton(DialogInterface.BUTTON_POSITIVE);
                Button neutral = act.activeGmsGuardShizukuDialog.getButton(DialogInterface.BUTTON_NEUTRAL);
                assertEquals(context.getString(R.string.gms_guard_action_open_shizuku), positive.getText().toString());
                assertEquals(View.VISIBLE, neutral.getVisibility());
                assertEquals(context.getString(R.string.gms_guard_action_open_settings), neutral.getText().toString());
                neutral.performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertEquals(R.id.nav_settings, act.currentTab());
                assertEquals(View.VISIBLE, act.ui(R.id.gmsGuardCard).getVisibility());
                assertEquals(View.VISIBLE, act.ui(R.id.gmsGuardAdbBtn).getVisibility());
                assertTrue(act.ui(R.id.gmsGuardAdbBtn).isEnabled());

                // Returning to Connection: uninstalling Shizuku while stopped dialog is open auto-dismisses it.
                act.selectTab(R.id.nav_connection);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                act.ui(R.id.envKeepAliveActionBtn).performClick();
                assertNotNull(act.activeGmsGuardShizukuDialog);
                ShizukuBridge.installedOverrideForTest = Boolean.FALSE;
                ShizukuBridge.notifyChangedForTest();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertNull("Stopped dialog must auto-dismiss if Shizuku is uninstalled", act.activeGmsGuardShizukuDialog);

                // Race: tapping Open Shizuku right after uninstall preserves the Open Settings fallback.
                ShizukuBridge.installedOverrideForTest = Boolean.TRUE;
                ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                act.ui(R.id.envKeepAliveActionBtn).performClick();
                assertNotNull(act.activeGmsGuardShizukuDialog);
                ShizukuBridge.installedOverrideForTest = Boolean.FALSE;
                act.activeGmsGuardShizukuDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertNotNull("Expected Shizuku missing fallback dialog", act.activeGmsGuardShizukuDialog);
                assertTrue(act.activeGmsGuardShizukuDialog.isShowing());
                assertEquals(context.getString(R.string.shizuku_get_action),
                        act.activeGmsGuardShizukuDialog.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
                Button fallbackNeutral = act.activeGmsGuardShizukuDialog.getButton(DialogInterface.BUTTON_NEUTRAL);
                assertEquals(View.VISIBLE, fallbackNeutral.getVisibility());
                assertEquals(context.getString(R.string.gms_guard_action_open_settings),
                        fallbackNeutral.getText().toString());
                act.activeGmsGuardShizukuDialog.dismiss();

                // Race: stopping Shizuku after opening Consent from Connection preserves Open Settings fallback.
                ShizukuBridge.installedOverrideForTest = Boolean.TRUE;
                ShizukuBridge.runningOverrideForTest = Boolean.TRUE;
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                act.ui(R.id.envKeepAliveActionBtn).performClick();
                assertNotNull("Expected consent dialog when Shizuku is running", act.activeGmsGuardConsentDialog);
                ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
                act.activeGmsGuardConsentDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertNotNull("Expected Shizuku stopped dialog after mid-consent stop", act.activeGmsGuardShizukuDialog);
                assertTrue(act.activeGmsGuardShizukuDialog.isShowing());
                Button midConsentNeutral = act.activeGmsGuardShizukuDialog.getButton(DialogInterface.BUTTON_NEUTRAL);
                assertEquals(View.VISIBLE, midConsentNeutral.getVisibility());
                assertEquals(context.getString(R.string.gms_guard_action_open_settings),
                        midConsentNeutral.getText().toString());

                // Starting Shizuku auto-dismisses the stopped dialog & upgrades button.
                ShizukuBridge.runningOverrideForTest = Boolean.TRUE;
                ShizukuBridge.notifyChangedForTest();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertNull("Stopped dialog must auto-dismiss once Shizuku starts", act.activeGmsGuardShizukuDialog);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                assertEquals(context.getString(R.string.env_action_add_gms_guard),
                        ((Button) act.ui(R.id.envKeepAliveActionBtn)).getText().toString());
            });

            // 2. Settings Add via ADB dialog displays safe single-line command, copies to clipboard, and
            //    executing its inner shell command appends GMS while preserving non-standard entries verbatim.
            PushRuntime.setMonitoringEnabledForTest(context, true);
            ShizukuBridge.installedOverrideForTest = Boolean.FALSE;
            ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
            String expectedCommand = DiagnosticGrantTarget.adbGmsGuardCommand(user);
            String sentinel = "vigil-gms-adb-sentinel-" + SystemClock.elapsedRealtime();
            String[] displayedCommand = new String[1];
            in.runOnMainSync(() -> {
                act.selectTab(R.id.nav_settings);
                act.renderConnection();
                android.content.ClipboardManager cm = act.getSystemService(android.content.ClipboardManager.class);
                assertNotNull(cm);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("sentinel", sentinel));
                act.ui(R.id.gmsGuardAdbBtn).performClick();
                assertNotNull("Expected ADB dialog for GMS guard", act.activeGmsGuardAdbDialog);
                assertTrue(act.activeGmsGuardAdbDialog.isShowing());
                TextView guide = act.activeGmsGuardAdbDialog.findViewById(R.id.adbGrantGuideText);
                TextView cmdView = act.activeGmsGuardAdbDialog.findViewById(R.id.adbGrantCommands);
                assertEquals(context.getString(R.string.gms_guard_adb_guide), guide.getText().toString());
                displayedCommand[0] = cmdView.getText().toString();
                assertEquals(expectedCommand, displayedCommand[0]);
                // Test Copy button updates clipboard & dismisses dialog cleanly.
                act.activeGmsGuardAdbDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            java.util.concurrent.atomic.AtomicReference<String> copied = new java.util.concurrent.atomic.AtomicReference<>();
            java.util.concurrent.atomic.AtomicReference<Boolean> dialogCleared =
                    new java.util.concurrent.atomic.AtomicReference<>(false);
            long clipDeadline = SystemClock.elapsedRealtime() + 5_000L;
            do {
                in.waitForIdleSync();
                in.runOnMainSync(() -> {
                    dialogCleared.set(act.activeGmsGuardAdbDialog == null);
                    if (act.hasWindowFocus()) {
                        android.content.ClipboardManager cm =
                                act.getSystemService(android.content.ClipboardManager.class);
                        android.content.ClipData clip = cm == null ? null : cm.getPrimaryClip();
                        if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
                            copied.set(clip.getItemAt(0).getText().toString());
                        }
                    }
                });
                if (Boolean.TRUE.equals(dialogCleared.get()) && expectedCommand.equals(copied.get())) break;
                SystemClock.sleep(50L);
            } while (SystemClock.elapsedRealtime() < clipDeadline);
            assertTrue("Copying ADB command should dismiss dialog", Boolean.TRUE.equals(dialogCleared.get()));
            assertEquals(expectedCommand, copied.get());
            in.runOnMainSync(() -> {
                VigilToast toast = VigilToast.activeFor(act);
                assertNotNull("Expected success toast after copying ADB command", toast);
                assertEquals(VigilToast.Tone.SUCCESS, toast.getTone());
                assertEquals(context.getString(R.string.gms_guard_adb_copied),
                        ((TextView) toast.getView().findViewById(R.id.vigilToastMessage)).getText().toString());

                // Reopen ADB dialog to verify external execution auto-dismisses it and flips card to Protected.
                act.ui(R.id.gmsGuardAdbBtn).performClick();
                assertNotNull(act.activeGmsGuardAdbDialog);
                assertTrue(act.activeGmsGuardAdbDialog.isShowing());
            });
            assertTrue(displayedCommand[0].startsWith("adb shell \"") && displayedCommand[0].endsWith("\""));
            String innerShellCmd = displayedCommand[0].substring("adb shell \"".length(), displayedCommand[0].length() - 1);
            String appendOut = shellScript(innerShellCmd + "\necho EXIT=$?\n");
            assertTrue("Expected exit 0 from ADB helper, got: " + appendOut, appendOut.contains("EXIT=0"));
            assertTrue("Expected OK marker from ADB helper, got: " + appendOut,
                    appendOut.contains(GmsGuardAdbHelper.SUCCESS_PREFIX));
            assertEquals("android,com.acme.one:0,@keep,com.acme.two," + SystemPushPolicy.GMS_PACKAGE,
                    readSystemWhitelistRaw(user));
            awaitCondition(5_000L, "Expected ADB execution to auto-dismiss dialog and converge Settings card to Protected", () ->
                    act.activeGmsGuardAdbDialog == null
                            && act.ui(R.id.gmsGuardAddBtn).getVisibility() == View.GONE
                            && act.ui(R.id.gmsGuardAdbBtn).getVisibility() == View.GONE
                            && context.getString(R.string.gms_guard_status_protected)
                                    .equals(((TextView) act.ui(R.id.gmsGuardStatusText)).getText().toString()));

            // 3. Running ADB helper when GMS is already present is a no-op that preserves order verbatim.
            String alreadyListed = "android," + SystemPushPolicy.GMS_PACKAGE + ",com.acme.one:0,@keep";
            putSystemWhitelist(user, alreadyListed);
            String noopOut = shellScript(innerShellCmd + "\necho EXIT=$?\n");
            assertTrue("Expected exit 0 when already listed, got: " + noopOut, noopOut.contains("EXIT=0"));
            assertTrue("Expected OK marker when already listed, got: " + noopOut,
                    noopOut.contains(GmsGuardAdbHelper.SUCCESS_PREFIX));
            assertEquals(alreadyListed, readSystemWhitelistRaw(user));

            // 4. Running ADB helper when MILLET_NO_RESTRICT_APP is absent (null) reports error and exits non-zero.
            deleteSystemWhitelist(user);
            String absentOut = shellScript("(" + innerShellCmd + ") 2>&1\necho EXIT=$?\n");
            assertFalse("Expected non-zero exit when key absent, got: " + absentOut, absentOut.contains("EXIT=0"));
            assertTrue("Expected helper error message when key absent, got: " + absentOut,
                    absentOut.contains("VIGIL_GMS_GUARD_ERROR: Whitelist key is absent on this ROM"));
            assertEquals("null", readSystemWhitelistRaw(user));

            // 5. Missing target package reports an explicit error and exits 1 without invoking helper.
            String missingPkgCmd = innerShellCmd.replace(BuildConfig.APPLICATION_ID, "com.vigil.nonexistent");
            String missingOut = shellScript("(" + missingPkgCmd + ") 2>&1\necho EXIT=$?\n");
            assertTrue("Expected exit 1 when package missing, got: " + missingOut, missingOut.contains("EXIT=1"));
            assertTrue("Expected explicit not-found error, got: " + missingOut,
                    missingOut.contains("VIGIL_GMS_GUARD_ERROR: com.vigil.nonexistent not found for user " + user));

            // 6. Async SHIZUKU_UNAVAILABLE outcome preserves fallback origin across Activity recreation.
            putSystemWhitelist(user, "com.example.a");
            ShizukuBridge.installedOverrideForTest = Boolean.TRUE;
            ShizukuBridge.runningOverrideForTest = Boolean.TRUE;
            ShizukuBridge.authorizedOverrideForTest = Boolean.TRUE;
            CountDownLatch workerEntered = new CountDownLatch(1);
            CountDownLatch releaseWorker = new CountDownLatch(1);
            GmsFreezeGuard.rpcRunnerForTest = timeoutMs -> {
                workerEntered.countDown();
                try {
                    releaseWorker.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return new ShizukuBridge.GuardRpcResult(ShizukuBridge.GuardRpcStatus.SHIZUKU_UNAVAILABLE, false);
            };
            in.runOnMainSync(() -> {
                act.selectTab(R.id.nav_connection);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
                act.ui(R.id.envKeepAliveActionBtn).performClick();
                assertNotNull(act.activeGmsGuardConsentDialog);
                act.activeGmsGuardConsentDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            in.waitForIdleSync();
            assertTrue("Expected helper worker to start", workerEntered.await(5, TimeUnit.SECONDS));
            activity.finish();
            in.waitForIdleSync();
            activity = null;
            ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
            releaseWorker.countDown();
            GmsFreezeGuard.awaitWorkerIdleForTest();
            MainActivity recreated = launchMain();
            activity = recreated;
            awaitCondition(5_000L, "Expected recreated activity to show Shizuku stopped dialog with Open Settings", () ->
                    recreated.activeGmsGuardShizukuDialog != null
                            && recreated.activeGmsGuardShizukuDialog.isShowing()
                            && recreated.activeGmsGuardShizukuDialog.getButton(DialogInterface.BUTTON_NEUTRAL).getVisibility() == View.VISIBLE
                            && context.getString(R.string.gms_guard_action_open_settings)
                                    .equals(recreated.activeGmsGuardShizukuDialog.getButton(DialogInterface.BUTTON_NEUTRAL).getText().toString()));
            in.runOnMainSync(() -> recreated.activeGmsGuardShizukuDialog.dismiss());
        } finally {
            PushRuntime.policySnapshot = previousSnapshot;
            EnhancedRuntime.periodicRefreshPausedForTest = false;
            PushRuntime.setMonitoringEnabledForTest(context, true);
            if (activity != null) {
                activity.finish();
                in.waitForIdleSync();
            }
            restoreSystemWhitelist(user, original);
        }
    }
    private static androidx.core.view.accessibility.AccessibilityNodeInfoCompat readA11yNodeInfo(View view) {
        androidx.core.view.accessibility.AccessibilityNodeInfoCompat info =
                androidx.core.view.accessibility.AccessibilityNodeInfoCompat.obtain();
        androidx.core.view.ViewCompat.onInitializeAccessibilityNodeInfo(view, info);
        return info;
    }

    private static CharSequence readClickA11yLabel(View view) {
        androidx.core.view.accessibility.AccessibilityNodeInfoCompat info = readA11yNodeInfo(view);
        for (androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat a
                : info.getActionList()) {
            if (a.getId() == androidx.core.view.accessibility.AccessibilityNodeInfoCompat.ACTION_CLICK) {
                return a.getLabel();
            }
        }
        return null;
    }

    @Test public void gmsGuardCardDoesNotClipOrEllipsizeOnCompactLargeFontScreen() {
        for (Locale locale : new Locale[] { Locale.US, Locale.SIMPLIFIED_CHINESE, Locale.TAIWAN }) {
            assertGmsGuardCompactLayoutForLocale(locale);
        }
    }

    private void assertGmsGuardCompactLayoutForLocale(Locale locale) {
        Configuration compactConfig = new Configuration(context.getResources().getConfiguration());
        compactConfig.setLocale(locale);
        compactConfig.screenWidthDp = 320;
        compactConfig.smallestScreenWidthDp = 320;
        compactConfig.fontScale = 1.3f;
        Context compactContext = context.createConfigurationContext(compactConfig);
        compactContext.setTheme(R.style.AppTheme);

        View root = LayoutInflater.from(compactContext).inflate(R.layout.tab_settings, null);
        View card = root.findViewById(R.id.gmsGuardCard);
        TextView title = root.findViewById(R.id.gmsGuardTitle);
        TextView status = root.findViewById(R.id.gmsGuardStatusText);
        Button addBtn = root.findViewById(R.id.gmsGuardAddBtn);
        Button adbBtn = root.findViewById(R.id.gmsGuardAdbBtn);
        View divider = root.findViewById(R.id.gmsGuardDivider);
        TextView note = root.findViewById(R.id.gmsGuardNoteText);

        int widthPx = Math.round(320 * compactContext.getResources().getDisplayMetrics().density);

        // State 1: Unlisted (both Shizuku & ADB buttons + pitfall note visible)
        card.setVisibility(View.VISIBLE);
        status.setText(R.string.gms_guard_status_unlisted_no_shizuku);
        addBtn.setVisibility(View.VISIBLE);
        addBtn.setText(R.string.gms_guard_add_action);
        adbBtn.setVisibility(View.VISIBLE);
        adbBtn.setText(R.string.gms_guard_adb_title);
        divider.setVisibility(View.VISIBLE);
        note.setVisibility(View.VISIBLE);
        measureAndAssertNoEllipsis(root, card, widthPx, title, status, addBtn, adbBtn, note);

        // State 2: Protected (buttons hidden, pitfall note visible)
        status.setText(R.string.gms_guard_status_protected);
        addBtn.setVisibility(View.GONE);
        adbBtn.setVisibility(View.GONE);
        measureAndAssertNoEllipsis(root, card, widthPx, title, status, note);

        // State 3: List unavailable (button and note hidden)
        status.setText(R.string.gms_guard_list_unavailable);
        divider.setVisibility(View.GONE);
        note.setVisibility(View.GONE);
        measureAndAssertNoEllipsis(root, card, widthPx, title, status);

        // State 4: Connection tab Environment card with unified pinned HyperOS unlisted + 24h freeze row and button.
        View connRoot = LayoutInflater.from(compactContext).inflate(R.layout.tab_connection, null);
        View envCard = connRoot.findViewById(R.id.environmentCard);
        View envItems = connRoot.findViewById(R.id.envItemsContainer);
        View rowKeepAlive = connRoot.findViewById(R.id.envRowGmsKeepAlive);
        TextView keepAliveStatus = connRoot.findViewById(R.id.envGmsKeepAliveStatus);
        View actionsRow = connRoot.findViewById(R.id.envActionsRow);
        Button keepAliveBtn = connRoot.findViewById(R.id.envKeepAliveActionBtn);
        Button secondaryGuardBtn = connRoot.findViewById(R.id.envGmsGuardActionBtn);
        envItems.setVisibility(View.VISIBLE);
        rowKeepAlive.setVisibility(View.VISIBLE);
        keepAliveStatus.setText(compactContext.getString(R.string.env_gms_keepalive_hyperos_unlisted) + "\n"
                + compactContext.getString(R.string.gms_freezer_anomaly_max_net, 12,
                        compactContext.getString(R.string.duration_minutes_seconds, 18, 13)));
        actionsRow.setVisibility(View.VISIBLE);
        keepAliveBtn.setVisibility(View.VISIBLE);
        keepAliveBtn.setText(R.string.env_action_open_gms_guard);
        measureAndAssertNoEllipsis(connRoot, envCard, widthPx, keepAliveStatus, keepAliveBtn);

        // State 5: Connection tab quick-add state (Shizuku running) + dual-anomaly secondary button.
        keepAliveStatus.setText(compactContext.getString(R.string.env_gms_keepalive_hyperos_unlisted_shizuku_ready)
                + "\n" + compactContext.getString(R.string.gms_freezer_anomaly_max_net, 12,
                        compactContext.getString(R.string.duration_minutes_seconds, 18, 13)));
        keepAliveBtn.setText(R.string.env_action_add_gms_guard);
        measureAndAssertNoEllipsis(connRoot, envCard, widthPx, keepAliveStatus, keepAliveBtn);

        keepAliveBtn.setText(R.string.env_action_gms_doze_settings);
        secondaryGuardBtn.setVisibility(View.VISIBLE);
        secondaryGuardBtn.setText(R.string.env_action_add_gms_guard);
        measureAndAssertNoEllipsis(connRoot, envCard, widthPx, keepAliveBtn, secondaryGuardBtn);

        // State 6: Connection tab Start Shizuku shortcut (installed but stopped) + dual-anomaly secondary button.
        keepAliveStatus.setText(compactContext.getString(R.string.env_gms_keepalive_hyperos_unlisted_shizuku_stopped)
                + "\n" + compactContext.getString(R.string.gms_freezer_anomaly_max_net, 12,
                        compactContext.getString(R.string.duration_minutes_seconds, 18, 13)));
        keepAliveBtn.setText(R.string.env_action_start_shizuku_gms_guard);
        secondaryGuardBtn.setVisibility(View.GONE);
        measureAndAssertNoEllipsis(connRoot, envCard, widthPx, keepAliveStatus, keepAliveBtn);

        keepAliveBtn.setText(R.string.env_action_gms_doze_settings);
        secondaryGuardBtn.setVisibility(View.VISIBLE);
        secondaryGuardBtn.setText(R.string.env_action_start_shizuku_gms_guard);
        measureAndAssertNoEllipsis(connRoot, envCard, widthPx, keepAliveBtn, secondaryGuardBtn);
    }

    private static void assertErrorPrefixSpanCount(TextView tv, int expectedCount, int expectedColor) {
        CharSequence cs = tv.getText();
        if (expectedCount == 0) {
            if (cs instanceof Spanned) {
                ForegroundColorSpan[] spans = ((Spanned) cs).getSpans(0, cs.length(), ForegroundColorSpan.class);
                assertEquals("Expected no ForegroundColorSpan on " + cs, 0, spans.length);
            }
            return;
        }
        assertTrue("Expected Spanned text for error prefix highlight: " + cs, cs instanceof Spanned);
        Spanned spanned = (Spanned) cs;
        ForegroundColorSpan[] spans = spanned.getSpans(0, cs.length(), ForegroundColorSpan.class);
        assertEquals(expectedCount, spans.length);
        assertEquals(expectedColor, spans[0].getForegroundColor());
        String plain = cs.toString();
        int sep = plain.indexOf(" · ");
        int expectedEnd = sep > 0 ? sep : plain.length();
        assertEquals(0, spanned.getSpanStart(spans[0]));
        assertEquals(expectedEnd, spanned.getSpanEnd(spans[0]));
    }

    private static void measureAndAssertNoEllipsis(View root, View card, int widthPx, TextView... views) {
        root.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
        assertTrue(card.getMeasuredWidth() <= widthPx);
        for (TextView tv : views) {
            assertTrue("Expected positive width for " + tv, tv.getMeasuredWidth() > 0);
            assertTrue("Expected view to fit inside compact width: " + tv.getText(),
                    tv.getMeasuredWidth() <= widthPx);
            Layout layout = tv.getLayout();
            assertNotNull("Expected layout for " + tv.getText(), layout);
            for (int line = 0; line < layout.getLineCount(); line++) {
                assertEquals("Text must not ellipsize on 320dp 1.3x screen: " + tv.getText(),
                        0, layout.getEllipsisCount(line));
            }
        }
    }
}

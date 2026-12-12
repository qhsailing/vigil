package com.vigil.app;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.chip.Chip;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class AnalyticsInstrumentationTest {
    private static final Pattern DISTINCT_ID_PATTERN =
            Pattern.compile("\"distinct_id\":\"([^\"]+)\"");
    private static final Pattern TIMESTAMP_PATTERN =
            Pattern.compile("\"timestamp\":\"([^\"]+)\"");

    private Instrumentation in;
    private Context context;

    @Before
    public void setUp() {
        in = InstrumentationRegistry.getInstrumentation();
        context = in.getTargetContext();
        AnalyticsRuntime.resetForTest(context);
        UpdateRuntime.resetForTest(context);
    }

    @After
    public void tearDown() {
        AboutActivity.canRequestInstallsOverrideForTest = null;
        ChooseAppsActivity.searchDebounceOverrideMsForTest = null;
        DiagnosticLogCollector.dumpRunnerOverrideForTest = null;
        DiagnosticLogCollector.grantReadyOverrideForTest = null;
        DiagnosticLogCollector.networkProbeOverrideForTest = null;
        DiagnosticLogExportController.shareLauncherOverrideForTest = null;
        DiagnosticLogExportController.downloadsSaverOverrideForTest = null;
        EnhancedRuntime.resetForTest();
        AnalyticsRuntime.resetForTest(context);
        UpdateRuntime.resetForTest(context);
        DiagnosticPreferences.selected(context, Collections.emptySet());
        DiagnosticPreferences.prefs(context).edit().remove("request_elapsed").commit();
    }

    private void awaitCondition(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 5_000L;
        while (SystemClock.elapsedRealtime() < deadline) {
            final boolean[] met = {false};
            in.runOnMainSync(() -> met[0] = condition.getAsBoolean());
            if (met[0]) return;
            Thread.sleep(25L);
        }
        fail("Timed out waiting for condition");
    }

    private static int countOccurrences(String haystack, String needle) {
        if (haystack == null || needle == null || needle.isEmpty()) return 0;
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private MainActivity launchMain() {
        Intent intent = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        MainActivity activity = (MainActivity) in.startActivitySync(intent);
        in.waitForIdleSync();
        return activity;
    }

    private static final class RecordingTransport {
        final List<String> payloads = Collections.synchronizedList(new ArrayList<>());
        final AnalyticsTransport transport = new AnalyticsTransport(url -> new StubConnection(url, payloads));

        private static final class StubConnection extends HttpURLConnection {
            private final List<String> payloads;
            private final ByteArrayOutputStream out = new ByteArrayOutputStream();

            StubConnection(URL url, List<String> payloads) {
                super(url);
                this.payloads = payloads;
            }

            @Override public void connect() { }
            @Override public void disconnect() { }
            @Override public boolean usingProxy() { return false; }
            @Override public OutputStream getOutputStream() { return out; }

            @Override public int getResponseCode() {
                payloads.add(out.toString(StandardCharsets.UTF_8));
                return 200;
            }

            @Override public InputStream getInputStream() {
                return new ByteArrayInputStream("{\"status\":1}".getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    @Test
    public void configuredLaunchRecordsAndFlushesAutomaticallyInForegroundWithoutSettingsToggle() throws Exception {
        CountDownLatch delivered = new CountDownLatch(1);
        List<String> payloads = Collections.synchronizedList(new ArrayList<>());
        AnalyticsTransport autoTransport = new AnalyticsTransport(url -> new HttpURLConnection(url) {
            private final ByteArrayOutputStream out = new ByteArrayOutputStream();
            @Override public void connect() { }
            @Override public void disconnect() { }
            @Override public boolean usingProxy() { return false; }
            @Override public OutputStream getOutputStream() { return out; }

            @Override public int getResponseCode() {
                payloads.add(out.toString(StandardCharsets.UTF_8));
                delivered.countDown();
                return 200;
            }

            @Override public InputStream getInputStream() {
                return new ByteArrayInputStream("{\"status\":1}".getBytes(StandardCharsets.UTF_8));
            }
        });

        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = autoTransport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 50L;
        AnalyticsRuntime.onlineOverrideForTest = true;

        MainActivity activity = launchMain();
        try {
            // Verify automatic scheduled flush fires on its own without calling flushNowForTest().
            assertTrue("Foreground launch should automatically schedule and flush app_open",
                    delivered.await(5, TimeUnit.SECONDS));
            in.runOnMainSync(() -> {
                activity.selectTab(R.id.nav_settings);
                assertNotNull(activity.ui(R.id.aboutCard));
            });
            String body = payloads.get(0);
            assertTrue(body.contains("\"event\":\"app_open\""));
            assertTrue(body.contains("\"$process_person_profile\":false"));
            assertTrue(body.contains("\"$ip\":\"0.0.0.0\""));
            assertFalse(body.contains("package_name"));
        } finally {
            in.runOnMainSync(activity::finish);
            in.waitForIdleSync();
        }
    }

    @Test
    public void coreEventsRecordSanitizedPropertiesWithoutPackageNames() {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.onlineOverrideForTest = true;
        AnalyticsRuntime.foregroundOverrideForTest = true;

        assertTrue(DiagnosticPreferences.canRequestNow(context));
        AnalyticsRuntime.recordTabView(context, "apps", "bottom_nav");
        AnalyticsRuntime.recordTabView(context, "apps", "bottom_nav");
        AnalyticsRuntime.recordReconnectClick(context, "connection_card", false,
                EnhancedStatus.Result.NOT_CHECKED, true, !DiagnosticPreferences.canRequestNow(context));
        assertTrue("Read-only rate-limit check must not consume reconnect quota",
                DiagnosticPreferences.canRequestNow(context));
        AnalyticsRuntime.recordSettingsShortcutClick(context, "app_battery", "app_detail", true, true);
        AnalyticsRuntime.recordDiagnosticSnapshot(
                context,
                false,
                new EnhancedStatus.Snapshot(EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, 0L),
                NetworkProbe.State.REACHABLE,
                new SystemPushPolicy(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE),
                true,
                Boolean.FALSE,
                null,
                2,
                1);
        AnalyticsRuntime.recordDiagnosticSnapshot(
                context,
                false,
                new EnhancedStatus.Snapshot(EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, 0L),
                NetworkProbe.State.REACHABLE,
                new SystemPushPolicy(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE),
                true,
                Boolean.FALSE,
                null,
                2,
                1);

        AnalyticsRuntime.flushNowForTest();
        assertEquals(1, recorder.payloads.size());
        String body = recorder.payloads.get(0);
        assertTrue(body.contains("\"event\":\"tab_view\""));
        assertTrue(body.contains("\"event\":\"reconnect_click\""));
        assertTrue(body.contains("\"event\":\"settings_shortcut_click\""));
        assertTrue(body.contains("\"event\":\"diagnostic_snapshot\""));
        assertFalse(body.contains("package_name"));
        assertEquals("diagnostic_snapshot must appear only once per session",
                body.indexOf("\"diagnostic_snapshot\""), body.lastIndexOf("\"diagnostic_snapshot\""));
        assertEquals("tab_view must deduplicate consecutive views of same tab",
                body.indexOf("\"tab_view\""), body.lastIndexOf("\"tab_view\""));
    }

    @Test
    public void unlinkedWatchedAppSignalsStaggerSeparatelyAndHandleNullAospWhitelist() {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.unlinkedDelayOverrideMsForTest = 5_000L;
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 100_000L;
        AnalyticsRuntime.onlineOverrideForTest = true;
        AnalyticsRuntime.foregroundOverrideForTest = true;

        String installId = AnalyticsPreferences.getOrCreateDistinctId(context);
        assertNotNull(installId);

        AnalyticsRuntime.recordTabView(context, "apps", "bottom_nav");

        // Explicitly pass null inSystemList + null policy whitelist to cover AOSP non-HyperOS devices.
        AppDiagnostics app1 = new AppDiagnostics(
                new FcmAppScanner.AppEntry("org.telegram.messenger", "Telegram", true),
                AutostartStatusReader.Status.ENABLED, null, Boolean.TRUE, Boolean.TRUE,
                Boolean.FALSE, null, false);
        AppDiagnostics app2 = new AppDiagnostics(
                new FcmAppScanner.AppEntry("com.discord", "Discord", true),
                AutostartStatusReader.Status.DISABLED, null, Boolean.TRUE, Boolean.FALSE,
                Boolean.FALSE, null, false);
        Set<String> chosen = new HashSet<>(Arrays.asList("org.telegram.messenger", "com.discord"));
        PushRuntime.PolicySnapshot nullWhitelistPolicy = new PushRuntime.PolicySnapshot(
                new PushRuntime.AppPolicy(null, null, false),
                new SystemPushPolicy(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE),
                1,
                0L,
                0L);
        AnalyticsRuntime.maybeSampleWatchedApps(
                context,
                Arrays.asList(app1, app2),
                chosen,
                nullWhitelistPolicy,
                new EnhancedStatus.Snapshot(EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, 0L),
                false,
                false);

        // 1) First flush sends ONLY the regular batch (never back-to-back with unlinked signals).
        AnalyticsRuntime.flushNowForTest();
        assertEquals(1, recorder.payloads.size());
        assertEquals(2, AnalyticsRuntime.queuedUnlinkedCountForTest());
        assertEquals("Daily sample quota must not be consumed before delivery",
                0L, AnalyticsPreferences.prefs(context).getLong(AnalyticsPreferences.KEY_LAST_WATCHED_SAMPLE_MS, 0L));

        // 2) At 4_999ms after regular batch, unlinked signal must STILL NOT send.
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 104_999L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals("Regular -> unlinked stagger must hold for the full 5_000ms", 1, recorder.payloads.size());

        // 3) Once 5_000ms has elapsed, exactly ONE isolated single-app signal sends.
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 105_000L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals(2, recorder.payloads.size());
        assertEquals(1, AnalyticsRuntime.queuedUnlinkedCountForTest());
        assertTrue("Daily sample timestamp recorded once a sample delivers",
                AnalyticsPreferences.prefs(context).getLong(AnalyticsPreferences.KEY_LAST_WATCHED_SAMPLE_MS, 0L) > 0L);

        // 4) Bidirectional stagger: enqueueing a regular event right after an unlinked signal must
        // ALSO wait the full 5_000ms before either the regular batch or next unlinked signal sends.
        AnalyticsRuntime.recordTabView(context, "settings", "bottom_nav");
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 109_999L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals("Unlinked -> regular stagger must hold for the full 5_000ms", 2, recorder.payloads.size());

        // 5) After 5_000ms, fair alternation lets regular batch send (never back-to-back with unlinked).
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 110_000L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals(3, recorder.payloads.size());
        assertEquals(0, AnalyticsRuntime.queuedRegularCountForTest());
        assertEquals(1, AnalyticsRuntime.queuedUnlinkedCountForTest());

        // 6) After another 5_000ms, even if another regular event is enqueued, fair alternation
        // guarantees the remaining single-app signal gets its turn without starvation!
        AnalyticsRuntime.recordTabView(context, "connection", "bottom_nav");
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 115_000L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals(4, recorder.payloads.size());
        assertEquals(0, AnalyticsRuntime.queuedUnlinkedCountForTest());
        assertEquals(1, AnalyticsRuntime.queuedRegularCountForTest());

        String regularPayload1 = recorder.payloads.get(0);
        String regularPayload2 = recorder.payloads.get(2);
        assertTrue(regularPayload1.contains(installId));
        assertTrue(regularPayload2.contains(installId));
        assertTrue(regularPayload1.contains("\"device_model\":"));
        assertTrue(regularPayload1.contains("\"rom_version\":"));
        assertTrue(regularPayload1.contains("\"rom_region\":"));
        assertFalse(regularPayload1.contains("org.telegram.messenger"));
        assertFalse(regularPayload1.contains("com.discord"));
        assertFalse(regularPayload2.contains("org.telegram.messenger"));
        assertFalse(regularPayload2.contains("com.discord"));

        Set<String> seenPackages = new HashSet<>();
        Set<String> seenUnlinkedIds = new HashSet<>();
        int[] unlinkedIndices = {1, 3};
        for (int idx : unlinkedIndices) {
            String unlinkedPayload = recorder.payloads.get(idx);
            assertTrue(unlinkedPayload.contains("\"event\":\"watched_app_signal\""));
            assertTrue(unlinkedPayload.contains("\"hyperos_unrestricted\":\"unknown\""));
            assertFalse("Unlinked signal must never include sandbox install_id",
                    unlinkedPayload.contains(installId));
            assertFalse(unlinkedPayload.contains("\"device_model\""));
            assertFalse(unlinkedPayload.contains("\"rom_version\""));
            assertFalse(unlinkedPayload.contains("\"rom_region\""));
            assertFalse(unlinkedPayload.contains("\"locale\""));
            assertFalse(unlinkedPayload.contains("\"android_api\""));
            assertFalse(unlinkedPayload.contains("\"$lib_version\""));
            assertFalse(unlinkedPayload.contains("\"channel\""));
            assertFalse(unlinkedPayload.contains("\"app_version_code\""));

            Matcher ts = TIMESTAMP_PATTERN.matcher(unlinkedPayload);
            assertTrue(ts.find());
            assertTrue("Unlinked timestamp must be UTC day-level midnight: " + ts.group(1),
                    ts.group(1).endsWith("T00:00:00Z"));

            Matcher m = DISTINCT_ID_PATTERN.matcher(unlinkedPayload);
            assertTrue(m.find());
            String oneTimeId = m.group(1);
            assertTrue(AnalyticsPreferences.isValidUuidV4(oneTimeId));
            assertNotEquals(installId, oneTimeId);
            assertTrue(seenUnlinkedIds.add(oneTimeId));
            assertFalse("Each unlinked request must contain exactly 1 event", m.find());

            boolean hasTg = unlinkedPayload.contains("org.telegram.messenger");
            boolean hasDiscord = unlinkedPayload.contains("com.discord");
            assertTrue("Exactly one package per request", hasTg ^ hasDiscord);
            seenPackages.add(hasTg ? "org.telegram.messenger" : "com.discord");
        }
        assertEquals(chosen, seenPackages);
    }

    @Test
    public void backgroundEventsNeverSendAndBackgroundingAbortsInFlightConnection() throws Exception {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 0L;
        AnalyticsRuntime.onlineOverrideForTest = true;

        // 1) Background-only tile callback queues in memory but sends 0 requests while not foreground.
        AnalyticsRuntime.foregroundOverrideForTest = false;
        AnalyticsRuntime.recordTileAction(context, "system_tile_added", "na", null);
        AnalyticsRuntime.flushNowForTest();
        assertEquals(0, recorder.payloads.size());

        // Reset queues so step 2 isolates a single unlinked signal hitting ABORTED_AFTER_WRITE.
        AnalyticsRuntime.resetForTest(context);
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.onlineOverrideForTest = true;

        // 2) Active backgrounding while response read is blocked must actively invoke
        // CancelHandle.cancel() -> disconnect() BEFORE the worker unwinds, and preserve the full
        // 12_000ms bidirectional stagger on a subsequent regular batch after returning to foreground.
        CountDownLatch enteredResponseRead = new CountDownLatch(1);
        CountDownLatch activelyDisconnected = new CountDownLatch(1);
        List<String> completedPayloads = Collections.synchronizedList(new ArrayList<>());

        AnalyticsTransport blockingTransport = new AnalyticsTransport(url -> new HttpURLConnection(url) {
            private final ByteArrayOutputStream out = new ByteArrayOutputStream();
            @Override public void connect() { }
            @Override public boolean usingProxy() { return false; }
            @Override public OutputStream getOutputStream() { return out; }

            @Override public void disconnect() {
                activelyDisconnected.countDown();
            }

            @Override public int getResponseCode() {
                enteredResponseRead.countDown();
                try {
                    // Only unblocks if CancelHandle.cancel() actively calls disconnect().
                    if (activelyDisconnected.await(5, TimeUnit.SECONDS)) {
                        throw new RuntimeException("aborted");
                    }
                } catch (InterruptedException ignored) { }
                completedPayloads.add(out.toString(StandardCharsets.UTF_8));
                return 200;
            }
        });

        AnalyticsRuntime.transportOverrideForTest = blockingTransport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.unlinkedDelayOverrideMsForTest = 5_000L;
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 300_000L;
        AnalyticsRuntime.foregroundOverrideForTest = true;
        AnalyticsRuntime.recordWatchedAppAdded(context, "org.telegram.messenger", true, null, null, null, null);

        Thread flushTrigger = new Thread(AnalyticsRuntime::flushNowForTest);
        flushTrigger.start();
        assertTrue("Worker should enter response wait", enteredResponseRead.await(5, TimeUnit.SECONDS));

        // Trigger active background cancellation BEFORE flipping foregroundOverrideForTest so the
        // test fails if CancelHandle.cancel() does not actively invoke disconnect().
        AnalyticsRuntime.simulateBackgroundForTest();
        assertTrue("Backgrounding must actively disconnect the in-flight connection",
                activelyDisconnected.await(2, TimeUnit.SECONDS));
        AnalyticsRuntime.foregroundOverrideForTest = false;
        flushTrigger.join(5_000L);
        AnalyticsRuntime.awaitWorkerIdleForTest();

        assertEquals(0, completedPayloads.size());
        assertEquals(1, AnalyticsRuntime.queuedUnlinkedCountForTest());

        // Quick return to foreground after ABORTED_AFTER_WRITE on an unlinked signal must STILL
        // block a newly enqueued regular batch for the full 5_000ms bidirectional stagger.
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.foregroundOverrideForTest = true;
        AnalyticsRuntime.recordTabView(context, "apps", "bottom_nav");
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 304_999L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals("ABORTED_AFTER_WRITE must preserve 5_000ms unlinked -> regular stagger",
                0, recorder.payloads.size());

        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 305_000L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals(1, recorder.payloads.size());
        assertTrue(recorder.payloads.get(0).contains("\"event\":\"tab_view\""));
    }

    @Test
    public void unconfiguredBuildPerformsZeroAnalyticsPreferenceWrites() {
        AnalyticsRuntime.configuredOverrideForTest = false;

        AnalyticsRuntime.observeAndRecordGrantState(context);
        AnalyticsRuntime.recordTabView(context, "settings", "bottom_nav");

        assertFalse("Unconfigured build must not write last_grant_ready",
                AnalyticsPreferences.prefs(context).contains(AnalyticsPreferences.KEY_LAST_GRANT_READY));
        assertFalse("Unconfigured build must not generate a sandbox UUID",
                AnalyticsPreferences.prefs(context).contains(AnalyticsPreferences.KEY_DISTINCT_ID));
        assertEquals(0, AnalyticsRuntime.queuedRegularCountForTest());
    }

    @Test
    public void shizukuInFlightGrantSuppressesDuplicateExternalAdbAttribution() {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.onlineOverrideForTest = true;
        AnalyticsRuntime.foregroundOverrideForTest = true;

        // Seed previous state as ungranted.
        AnalyticsPreferences.prefs(context).edit()
                .putBoolean(AnalyticsPreferences.KEY_LAST_GRANT_READY, false)
                .commit();

        // Simulate AppOps callback observing ready state while Shizuku grant is in flight.
        AnalyticsPreferences.GrantTransition transition = AnalyticsPreferences.observeGrantState(
                context, true, true, true, true, false, true);
        assertEquals(AnalyticsPreferences.GrantTransition.NONE, transition);
        assertTrue(AnalyticsPreferences.prefs(context).getBoolean(AnalyticsPreferences.KEY_LAST_GRANT_READY, false));

        // Subsequent observation after completion must not re-fire external ADB grant either.
        AnalyticsPreferences.GrantTransition followUp = AnalyticsPreferences.observeGrantState(
                context, true, true, true, true, false, false);
        assertEquals(AnalyticsPreferences.GrantTransition.NONE, followUp);
    }

    @Test
    public void updateInstallLifecycleRecordsFailurePermissionHandoffAndCancelReturnWithoutFalseRecreateTrigger()
            throws Exception {
        String sampleSha = "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68";
        UpdateChecker.ReleaseInfo release = new UpdateChecker.ReleaseInfo(
                "v9.9.0",
                "Vigil v9.9.0",
                "## Notes\n\n- Test update lifecycle",
                "https://github.com/qhsailing/vigil/releases/tag/v9.9.0",
                "https://github.com/qhsailing/vigil/releases/download/v9.9.0/Vigil.apk",
                1_024_000L,
                sampleSha,
                true);

        File updatesDir = UpdateInstaller.updatesDir(context);
        assertTrue(updatesDir.exists() || updatesDir.mkdirs());
        File stagedApk1 = new File(updatesDir, "analytics-test-1.apk");
        File stagedApk2 = new File(updatesDir, "analytics-test-2.apk");
        try (FileOutputStream fos = new FileOutputStream(stagedApk1)) {
            fos.write("apk-1".getBytes(StandardCharsets.UTF_8));
        }
        try (FileOutputStream fos = new FileOutputStream(stagedApk2)) {
            fos.write("apk-2".getBytes(StandardCharsets.UTF_8));
        }

        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.onlineOverrideForTest = true;
        AnalyticsRuntime.deviceProfileOverrideForTest = new AnalyticsRuntime.DeviceProfile(
                "hyperos_2", "24031PN0DC", "2.0.105.0.VNACNXM", "cn");

        List<Intent> intercepted = Collections.synchronizedList(new ArrayList<>());
        Instrumentation.ActivityMonitor intentMonitor = new Instrumentation.ActivityMonitor() {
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
        in.addMonitor(intentMonitor);

        AboutActivity initialAbout = (AboutActivity) in.startActivitySync(
                new Intent(context, AboutActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        AboutActivity currentAbout = initialAbout;
        in.waitForIdleSync();
        try {
            AtomicReference<AboutActivity.UpdateDownloader> downloaderRef = new AtomicReference<>();
            initialAbout.updateDownloader = (app, rel, listener, cancelHandle) ->
                    downloaderRef.get().download(app, rel, listener, cancelHandle);
            initialAbout.updateVerifier = (app, file, sha) -> true;
            initialAbout.installerIntentResolver = (ctx, file) ->
                    new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/install.apk"));
            AboutActivity.canRequestInstallsOverrideForTest = Boolean.TRUE;

            // 1) Offline failure from auto_prompt=true dialog.
            downloaderRef.set((app, rel, listener, cancelHandle) ->
                    UpdateInstaller.DownloadResult.failure(UpdateInstaller.DownloadStatus.OFFLINE));
            in.runOnMainSync(() -> initialAbout.showUpdateDialog(release, true));
            in.waitForIdleSync();
            in.runOnMainSync(() -> initialAbout.activeUpdateDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick());
            awaitCondition(() -> initialAbout.activeDownloadErrorDialog != null && initialAbout.activeDownloadErrorDialog.isShowing());

            // 2) Retry from error dialog hits VERIFY_FAILED and must preserve auto_prompt=true & is_retry=true.
            downloaderRef.set((app, rel, listener, cancelHandle) ->
                    UpdateInstaller.DownloadResult.failure(UpdateInstaller.DownloadStatus.VERIFY_FAILED));
            in.runOnMainSync(() -> initialAbout.activeDownloadErrorDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick());
            awaitCondition(() -> initialAbout.activeDownloadErrorDialog != null && initialAbout.activeDownloadErrorDialog.isShowing());
            in.runOnMainSync(() -> initialAbout.activeDownloadErrorDialog.dismiss());

            // 3) User cancels active download via negative button -> download_cancelled.
            CountDownLatch enteredCancelDownload = new CountDownLatch(1);
            downloaderRef.set((app, rel, listener, cancelHandle) -> {
                enteredCancelDownload.countDown();
                while (!cancelHandle.isCancelled() && !Thread.currentThread().isInterrupted()) {
                    try {
                        Thread.sleep(10L);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                }
                return UpdateInstaller.DownloadResult.failure(UpdateInstaller.DownloadStatus.CANCELLED);
            });
            in.runOnMainSync(() -> initialAbout.startApkDownload(release));
            assertTrue(enteredCancelDownload.await(5, TimeUnit.SECONDS));
            awaitCondition(() -> initialAbout.activeDownloadDialog != null && initialAbout.activeDownloadDialog.isShowing());
            in.runOnMainSync(() -> initialAbout.activeDownloadDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick());
            in.waitForIdleSync();

            // 4) Activity onStop aborts active download -> download_aborted_stop.
            CountDownLatch enteredStopDownload = new CountDownLatch(1);
            downloaderRef.set((app, rel, listener, cancelHandle) -> {
                enteredStopDownload.countDown();
                while (!cancelHandle.isCancelled() && !Thread.currentThread().isInterrupted()) {
                    try {
                        Thread.sleep(10L);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                }
                return UpdateInstaller.DownloadResult.failure(UpdateInstaller.DownloadStatus.CANCELLED);
            });
            in.runOnMainSync(() -> initialAbout.startApkDownload(release));
            assertTrue(enteredStopDownload.await(5, TimeUnit.SECONDS));
            awaitCondition(() -> initialAbout.activeDownloadDialog != null && initialAbout.activeDownloadDialog.isShowing());
            in.runOnMainSync(() -> {
                in.callActivityOnPause(initialAbout);
                in.callActivityOnStop(initialAbout);
                in.callActivityOnStart(initialAbout);
                in.callActivityOnResume(initialAbout);
            });
            in.waitForIdleSync();

            AnalyticsRuntime.flushNowForTest();
            assertEquals(1, recorder.payloads.size());
            String phase1 = recorder.payloads.get(0);
            assertTrue(phase1.contains("\"device_model\":\"24031PN0DC\""));
            assertTrue(phase1.contains("\"rom_version\":\"2.0.105.0.VNACNXM\""));
            assertTrue(phase1.contains("\"rom_region\":\"cn\""));
            assertTrue(phase1.contains("\"stage\":\"download\",\"outcome\":\"offline\",\"target_version\":\"v9.9.0\",\"from_fallback\":true,\"surface\":\"about\",\"auto_prompt\":true,\"is_retry\":false"));
            assertTrue(phase1.contains("\"stage\":\"download\",\"outcome\":\"verify_failed\",\"target_version\":\"v9.9.0\",\"from_fallback\":true,\"surface\":\"about\",\"auto_prompt\":true,\"is_retry\":true"));
            assertTrue(phase1.contains("\"stage\":\"download\",\"outcome\":\"download_cancelled\""));
            assertTrue(phase1.contains("\"stage\":\"download\",\"outcome\":\"download_aborted_stop\""));

            // 5) Missing unknown-sources permission: open settings -> return still denied -> permission_not_granted ->
            // recreate preserves target_version & auto_prompt -> grant -> urgent installer_handoff flushes without 2.5s delay!
            recorder.payloads.clear();
            AboutActivity.canRequestInstallsOverrideForTest = Boolean.FALSE;
            downloaderRef.set((app, rel, listener, cancelHandle) ->
                    UpdateInstaller.DownloadResult.success(stagedApk1, sampleSha, 5L));
            in.runOnMainSync(() -> initialAbout.showUpdateDialog(release, true));
            in.waitForIdleSync();
            in.runOnMainSync(() -> initialAbout.activeUpdateDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick());
            awaitCondition(() -> initialAbout.activeInstallPermissionDialog != null
                    && initialAbout.activeInstallPermissionDialog.isShowing());
            in.runOnMainSync(() -> initialAbout.activeInstallPermissionDialog
                    .getButton(DialogInterface.BUTTON_POSITIVE).performClick());
            in.waitForIdleSync();
            // Simulate returning from unknown-sources settings with permission still denied.
            in.runOnMainSync(() -> {
                in.callActivityOnPause(initialAbout);
                in.callActivityOnResume(initialAbout);
            });
            awaitCondition(() -> initialAbout.activeInstallPermissionDialog != null
                    && initialAbout.activeInstallPermissionDialog.isShowing());

            // Now recreate activity while pending install waits for permission, then grant on recreated instance.
            CountDownLatch urgentDelivered = new CountDownLatch(1);
            List<String> urgentPayloads = Collections.synchronizedList(new ArrayList<>());
            AnalyticsRuntime.transportOverrideForTest = new AnalyticsTransport(url -> new HttpURLConnection(url) {
                private final ByteArrayOutputStream out = new ByteArrayOutputStream();
                @Override public void connect() { }
                @Override public void disconnect() { }
                @Override public boolean usingProxy() { return false; }
                @Override public OutputStream getOutputStream() { return out; }
                @Override public int getResponseCode() {
                    String body = out.toString(StandardCharsets.UTF_8);
                    urgentPayloads.add(body);
                    if (body.contains("\"outcome\":\"installer_handoff\"")) {
                        urgentDelivered.countDown();
                    }
                    return 200;
                }
                @Override public InputStream getInputStream() {
                    return new ByteArrayInputStream("{\"status\":1}".getBytes(StandardCharsets.UTF_8));
                }
            });
            // Clear flushDelayOverride so urgent flush must beat the default 2.5s timer on its own.
            AnalyticsRuntime.flushDelayOverrideMsForTest = null;

            Instrumentation.ActivityMonitor recreateMonitor = in.addMonitor(
                    AboutActivity.class.getName(), null, false);
            AboutActivity recreated;
            try {
                in.runOnMainSync(initialAbout::recreate);
                Activity next = in.waitForMonitorWithTimeout(recreateMonitor, 5_000L);
                assertTrue(next instanceof AboutActivity);
                recreated = (AboutActivity) next;
            } finally {
                in.removeMonitor(recreateMonitor);
            }
            currentAbout = recreated;
            final AboutActivity liveRecreated = recreated;
            liveRecreated.updateVerifier = (app, file, sha) -> true;
            liveRecreated.installerIntentResolver = (ctx, file) ->
                    new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/install.apk"));
            AboutActivity.canRequestInstallsOverrideForTest = Boolean.TRUE;
            in.runOnMainSync(() -> {
                in.callActivityOnPause(liveRecreated);
                in.callActivityOnResume(liveRecreated);
            });
            assertTrue("installer_handoff should flush urgently",
                    urgentDelivered.await(5_000L, TimeUnit.MILLISECONDS));
            String urgentCombined = String.join("\n", urgentPayloads);
            assertTrue(urgentCombined.contains("\"stage\":\"permission\",\"outcome\":\"permission_not_granted\""));
            assertTrue(urgentCombined.contains("\"stage\":\"installer\",\"outcome\":\"installer_handoff\",\"target_version\":\"v9.9.0\",\"from_fallback\":true,\"surface\":\"about\",\"auto_prompt\":true,\"is_retry\":false,\"permission_prompted\":true"));

            // Deterministic urgent delay verification (0ms vs 2500ms normal delay) without wall-clock racing.
            AnalyticsRuntime.awaitWorkerIdleForTest();
            AnalyticsRuntime.foregroundOverrideForTest = false;
            AnalyticsRuntime.flushDelayOverrideMsForTest = null;
            AnalyticsRuntime.recordTabView(context, "settings", "bottom_nav");
            assertEquals("Normal regular batch must wait 2500ms",
                    AnalyticsRuntime.NORMAL_FLUSH_DELAY_MS, AnalyticsRuntime.peekNextEligibleDelayMsForTest());
            AnalyticsRuntime.recordUpdateInstallResult(
                    context, "installer", "installer_handoff", "v9.9.0", false, "about", false, false, false);
            assertEquals("Urgent installer_handoff must drop regular wait to 0ms",
                    0L, AnalyticsRuntime.peekNextEligibleDelayMsForTest());
            AnalyticsRuntime.foregroundOverrideForTest = null;

            // 6) Verify internal recreate during awaitingInstallerPause does NOT falsely record installer_returned.
            AnalyticsRuntime.transportOverrideForTest = recorder.transport;
            AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
            recorder.payloads.clear();
            Instrumentation.ActivityMonitor recreateAfterHandoff = in.addMonitor(
                    AboutActivity.class.getName(), null, false);
            AboutActivity afterRecreate;
            try {
                in.runOnMainSync(liveRecreated::recreate);
                Activity next = in.waitForMonitorWithTimeout(recreateAfterHandoff, 5_000L);
                assertTrue(next instanceof AboutActivity);
                afterRecreate = (AboutActivity) next;
            } finally {
                in.removeMonitor(recreateAfterHandoff);
            }
            currentAbout = afterRecreate;
            in.waitForIdleSync();
            AnalyticsRuntime.flushNowForTest();
            String afterRecreateCombined = String.join("\n", recorder.payloads);
            assertFalse("recreate() must never fire false installer_returned",
                    afterRecreateCombined.contains("\"installer_returned\""));

            // 7) Real installer pause -> return to old version fires installer_returned exactly once.
            recorder.payloads.clear();
            final AboutActivity finalAbout = currentAbout;
            finalAbout.updateDownloader = (app, rel, listener, cancelHandle) ->
                    UpdateInstaller.DownloadResult.success(stagedApk2, sampleSha, 5L);
            finalAbout.installerIntentResolver = (ctx, file) ->
                    new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/install2.apk"));
            int beforeCount = intercepted.size();
            in.runOnMainSync(() -> finalAbout.startApkDownload(release));
            awaitCondition(() -> intercepted.size() > beforeCount);
            in.runOnMainSync(() -> {
                in.callActivityOnPause(finalAbout);
                in.callActivityOnResume(finalAbout);
                // Second pause/resume cycle must not re-fire installer_returned.
                in.callActivityOnPause(finalAbout);
                in.callActivityOnResume(finalAbout);
            });
            in.waitForIdleSync();
            AnalyticsRuntime.flushNowForTest();
            String cancelPayload = String.join("\n", recorder.payloads);
            assertEquals("installer_returned must be recorded exactly once",
                    1, countOccurrences(cancelPayload, "\"outcome\":\"installer_returned\""));
            assertTrue(cancelPayload.contains("\"stage\":\"installer\",\"outcome\":\"installer_returned\",\"target_version\":\"v9.9.0\""));
        } finally {
            in.removeMonitor(intentMonitor);
            final AboutActivity toFinish = currentAbout;
            in.runOnMainSync(() -> {
                if (toFinish != null && !toFinish.isFinishing() && !toFinish.isDestroyed()) {
                    toFinish.finish();
                }
            });
            in.waitForIdleSync();
            UpdateInstaller.releaseAndDeleteFile(stagedApk1);
            UpdateInstaller.releaseAndDeleteFile(stagedApk2);
        }
    }

    @Test
    public void chooseAppsSearchDebouncesStripsRawQueryHandlesRotationAndRecordsUnwatchWithoutPackage()
            throws Exception {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.onlineOverrideForTest = true;
        ChooseAppsActivity.searchDebounceOverrideMsForTest = 40L;

        DiagnosticPreferences.selected(context, Collections.singleton("org.telegram.messenger"));
        List<FcmAppScanner.AppEntry> catalog = Arrays.asList(
                new FcmAppScanner.AppEntry("org.telegram.messenger", "Telegram", true),
                new FcmAppScanner.AppEntry("com.discord", "Discord", true),
                new FcmAppScanner.AppEntry("com.example.notes", "Notes", false));

        ChooseAppsActivity initialPicker = (ChooseAppsActivity) in.startActivitySync(
                new Intent(context, ChooseAppsActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        ChooseAppsActivity currentPicker = initialPicker;
        in.waitForIdleSync();
        try {
            in.runOnMainSync(() -> {
                DiagnosticPreferences.selected(context, Collections.singleton("org.telegram.messenger"));
                initialPicker.setCatalogForTest(catalog);
                EditText input = initialPicker.ui(R.id.pickerSearchInput);
                input.setText("t");
                input.setText("te");
                input.setText("org.telegram");
            });
            Thread.sleep(160L);
            in.waitForIdleSync();

            AnalyticsRuntime.flushNowForTest();
            assertEquals(1, recorder.payloads.size());
            String searchBatch = recorder.payloads.get(0);
            assertEquals("Rapid typing must debounce to exactly 1 picker_search",
                    1, countOccurrences(searchBatch, "\"action\":\"picker_search\""));
            assertTrue(searchBatch.contains("\"surface\":\"app_picker\""));
            assertTrue(searchBatch.contains("\"query_len_bucket\":\"9_plus\""));
            assertTrue(searchBatch.contains("\"query_has_dot\":true"));
            assertTrue(searchBatch.contains("\"result_bucket\":\"1_5\""));
            assertFalse("Raw search text must never appear in analytics payloads",
                    searchBatch.toLowerCase(java.util.Locale.ROOT).contains("telegram"));

            // Recreating activity with restored EditText must not replay picker_search.
            recorder.payloads.clear();
            Instrumentation.ActivityMonitor recreateMonitor = in.addMonitor(
                    ChooseAppsActivity.class.getName(), null, false);
            ChooseAppsActivity recreated;
            try {
                in.runOnMainSync(initialPicker::recreate);
                Activity next = in.waitForMonitorWithTimeout(recreateMonitor, 5_000L);
                assertTrue(next instanceof ChooseAppsActivity);
                recreated = (ChooseAppsActivity) next;
            } finally {
                in.removeMonitor(recreateMonitor);
            }
            currentPicker = recreated;
            final ChooseAppsActivity livePicker = recreated;
            in.runOnMainSync(() -> {
                DiagnosticPreferences.selected(context, Collections.singleton("org.telegram.messenger"));
                livePicker.setCatalogForTest(catalog);
            });
            Thread.sleep(120L);
            in.waitForIdleSync();
            AnalyticsRuntime.flushNowForTest();
            assertEquals("Rotation restore must not replay picker_search", 0, recorder.payloads.size());

            // Clear search, newly watch Discord, switch filter chip (must NOT mutate initialSelected!),
            // then unwatch both Discord (was_preexisting_watch=false) and Telegram (was_preexisting_watch=true).
            in.runOnMainSync(() -> livePicker.ui(R.id.pickerClearSearchBtn).performClick());
            awaitCondition(() -> {
                androidx.recyclerview.widget.RecyclerView rv = livePicker.ui(R.id.pickerRecycler);
                return rv.findViewHolderForAdapterPosition(1) != null;
            });
            in.runOnMainSync(() -> {
                androidx.recyclerview.widget.RecyclerView rv = livePicker.ui(R.id.pickerRecycler);
                // Watch com.discord (not preexisting).
                rv.findViewHolderForAdapterPosition(1).itemView.performClick();
                ((Chip) livePicker.ui(R.id.filterFcmChip)).setChecked(true);
            });
            awaitCondition(() -> {
                androidx.recyclerview.widget.RecyclerView rv = livePicker.ui(R.id.pickerRecycler);
                return rv.findViewHolderForAdapterPosition(0) != null
                        && rv.findViewHolderForAdapterPosition(1) != null;
            });
            in.runOnMainSync(() -> {
                androidx.recyclerview.widget.RecyclerView rv = livePicker.ui(R.id.pickerRecycler);
                // Unwatch both watched apps in the FCM-only list.
                rv.findViewHolderForAdapterPosition(0).itemView.performClick();
                rv.findViewHolderForAdapterPosition(1).itemView.performClick();
            });
            in.waitForIdleSync();

            AnalyticsRuntime.flushNowForTest();
            assertEquals(1, recorder.payloads.size());
            String interactionBatch = recorder.payloads.get(0);
            assertTrue(interactionBatch.contains("\"action\":\"picker_search_clear\""));
            assertTrue(interactionBatch.contains("\"action\":\"picker_chip\""));
            assertTrue(interactionBatch.contains("\"picker_mode\":\"fcm_only\""));
            assertEquals(2, countOccurrences(interactionBatch, "\"event\":\"app_unwatch\""));
            assertTrue(interactionBatch.contains("\"surface\":\"app_picker\""));
            assertTrue(interactionBatch.contains("\"declares_fcm\":true"));
            assertTrue("Preexisting watched app must retain was_preexisting_watch=true across chip switch",
                    interactionBatch.contains("\"was_preexisting_watch\":true"));
            assertTrue("Newly watched app unwatched after chip switch must still have was_preexisting_watch=false",
                    interactionBatch.contains("\"was_preexisting_watch\":false"));
            assertTrue(interactionBatch.contains("\"remaining_watched_bucket\":\"0\""));
            assertFalse("app_unwatch must never leak watched package_name",
                    interactionBatch.contains("org.telegram.messenger"));
            assertFalse("app_unwatch must never leak watched package_name",
                    interactionBatch.contains("com.discord"));
        } finally {
            final ChooseAppsActivity toFinish = currentPicker;
            in.runOnMainSync(() -> {
                if (toFinish != null && !toFinish.isFinishing() && !toFinish.isDestroyed()) {
                    toFinish.finish();
                }
            });
            in.waitForIdleSync();
        }
    }

    @Test
    public void appsTabFiltersDetailUnwatchAndDisconnectGuidanceDeduplicatePerSession() throws Exception {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.onlineOverrideForTest = true;

        in.runOnMainSync(() -> PushRuntime.setMonitoringEnabledForTest(context, false));
        MainActivity activity = launchMain();
        try {
            PushDashboardTest.awaitApps(activity);
            in.runOnMainSync(() -> {
                activity.selectTab(R.id.nav_apps);
                activity.ui(R.id.attentionFilterBtn).performClick();
                activity.ui(R.id.showAllBtn).performClick();
            });
            PushDashboardTest.awaitApps(activity);
            in.waitForIdleSync();
            DiagnosticPreferences.selected(context, Collections.singleton("org.telegram.messenger"));
            AppDiagnostics sampleRow = new AppDiagnostics(
                    new FcmAppScanner.AppEntry("org.telegram.messenger", "Telegram", true),
                    AutostartStatusReader.Status.DISABLED,
                    Boolean.FALSE,
                    Boolean.TRUE,
                    Boolean.FALSE,
                    Boolean.FALSE,
                    Boolean.FALSE,
                    false);

            in.runOnMainSync(() -> activity.showApp(sampleRow));
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertNotNull(activity.activeAppSheet);
                activity.activeAppSheet.findViewById(R.id.detailWatchBtn).performClick();
                activity.activeAppSheet.dismiss();
            });
            in.waitForIdleSync();

            // Flush Apps-tab interactions first, then start a clean session for deterministic
            // disconnect_guidance_view + diagnostic_snapshot verification (immune to launch snapshots).
            AnalyticsRuntime.flushNowForTest();
            assertEquals(1, recorder.payloads.size());
            String appsBatch = recorder.payloads.get(0);
            assertTrue(appsBatch.contains("\"surface\":\"apps_tab\",\"action\":\"toggle_attention_only\""));
            assertTrue(appsBatch.contains("\"surface\":\"apps_tab\",\"action\":\"toggle_scope\""));
            assertTrue(appsBatch.contains("\"event\":\"app_unwatch\""));
            assertTrue(appsBatch.contains("\"surface\":\"app_detail\""));
            assertTrue(appsBatch.contains("\"needs_attention\":true"));
            assertTrue(appsBatch.contains("\"was_preexisting_watch\":true"));
            assertFalse("app_unwatch must never leak package name", appsBatch.contains("org.telegram.messenger"));

            // Pause EnhancedRuntime worker so background NOT_GRANTED refreshes cannot overwrite
            // our injected stability snapshot, then start a clean session for guidance verification.
            EnhancedRuntime.periodicRefreshPausedForTest = true;
            in.runOnMainSync(() -> {
                activity.selectTab(R.id.nav_connection);
                activity.setEnvironmentExpanded(true);
                activity.renderConnection();
            });
            EnhancedRuntime.awaitWorkerIdleForTest();
            in.waitForIdleSync();
            // Flush any renderConnection() snapshot from prior-test cached probe state before starting
            // the clean session used to assert the injected stability snapshot below.
            AnalyticsRuntime.flushNowForTest();
            recorder.payloads.clear();
            UpdateRuntime.startExplicitSessionForTest();

            long now = SystemClock.elapsedRealtime();
            GmsConnectionState.Stability stability =
                    new GmsConnectionState.Stability("1:08:52", 16, 1087, "HEARTBEAT_ACK_TIMEOUT");
            EnhancedStatus.Snapshot snapshot = new EnhancedStatus.Snapshot(
                    EnhancedStatus.Access.READY,
                    EnhancedStatus.Result.CONNECTED,
                    System.currentTimeMillis(),
                    now,
                    stability);

            // If connectionScroll is tall enough when environment details are expanded, scrolling to the
            // bottom pushes stabilityGuidanceText out of the viewport and must NOT consume exposure yet.
            final boolean[] testedOffScreenScroll = {false};
            in.runOnMainSync(() -> {
                androidx.core.widget.NestedScrollView scroll = activity.ui(R.id.connectionScroll);
                android.view.View child = scroll.getChildAt(0);
                int maxScroll = child != null ? Math.max(0, child.getHeight() - scroll.getHeight()) : 0;
                if (maxScroll > 0) {
                    scroll.scrollTo(0, maxScroll);
                    activity.renderEnhanced(snapshot);
                    testedOffScreenScroll[0] = true;
                }
            });
            in.waitForIdleSync();
            if (testedOffScreenScroll[0]) {
                final boolean[] guidanceStillOffScreen = {false};
                in.runOnMainSync(() -> {
                    android.view.View g = activity.ui(R.id.stabilityGuidanceText);
                    androidx.core.widget.NestedScrollView scroll = activity.ui(R.id.connectionScroll);
                    android.graphics.Rect gRect = new android.graphics.Rect();
                    android.graphics.Rect sRect = new android.graphics.Rect();
                    guidanceStillOffScreen[0] = g != null && g.getVisibility() == android.view.View.VISIBLE
                            && (!g.getGlobalVisibleRect(gRect) || !scroll.getGlobalVisibleRect(sRect)
                                    || !android.graphics.Rect.intersects(gRect, sRect));
                });
                if (guidanceStillOffScreen[0]) {
                    assertFalse("Off-screen disconnect guidance must not consume session exposure",
                            AnalyticsRuntime.hasRecordedDisconnectGuidanceInCurrentSession(
                                    DisconnectGuidancePolicy.Kind.HEARTBEAT_TIMEOUT));
                }
            }

            // Scroll back to top and render twice in the same session -> must record exactly once.
            in.runOnMainSync(() -> {
                androidx.core.widget.NestedScrollView scroll = activity.ui(R.id.connectionScroll);
                scroll.scrollTo(0, 0);
                activity.renderEnhanced(snapshot);
                activity.renderEnhanced(snapshot);
                AnalyticsRuntime.recordDiagnosticSnapshot(
                        activity,
                        true,
                        snapshot,
                        NetworkProbe.State.REACHABLE,
                        new SystemPushPolicy(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE),
                        true,
                        Boolean.TRUE,
                        null,
                        1,
                        1);
            });
            awaitCondition(() -> {
                android.view.View g = activity.ui(R.id.stabilityGuidanceText);
                return g != null && g.getVisibility() == android.view.View.VISIBLE && g.getHeight() > 0
                        && AnalyticsRuntime.hasRecordedDisconnectGuidanceInCurrentSession(
                                DisconnectGuidancePolicy.Kind.HEARTBEAT_TIMEOUT);
            });
            in.waitForIdleSync();

            AnalyticsRuntime.flushNowForTest();
            assertEquals(1, recorder.payloads.size());
            String batch1 = recorder.payloads.get(0);
            assertEquals("disconnect_guidance_view must deduplicate within the same session",
                    1, countOccurrences(batch1, "\"event\":\"disconnect_guidance_view\""));
            assertTrue(batch1.contains("\"guidance_kind\":\"heartbeat_timeout\""));
            assertTrue(batch1.contains("\"disconnect_guidance\":\"heartbeat_timeout\""));

            // Advancing to a genuinely new session WITHOUT resetting AnalyticsRuntime allows
            // disconnect_guidance_view to record once more.
            recorder.payloads.clear();
            UpdateRuntime.startExplicitSessionForTest();
            in.runOnMainSync(() -> activity.renderEnhanced(snapshot));
            awaitCondition(() -> AnalyticsRuntime.hasRecordedDisconnectGuidanceInCurrentSession(
                    DisconnectGuidancePolicy.Kind.HEARTBEAT_TIMEOUT));
            in.waitForIdleSync();
            AnalyticsRuntime.flushNowForTest();
            assertEquals(1, recorder.payloads.size());
            assertEquals(1, countOccurrences(recorder.payloads.get(0), "\"event\":\"disconnect_guidance_view\""));
        } finally {
            in.runOnMainSync(() -> PushRuntime.setMonitoringEnabledForTest(context, true));
            in.runOnMainSync(activity::finish);
            in.waitForIdleSync();
        }
    }

    @Test
    public void aboutActionsRecordCopyEnvAndShareWithoutLeakingClipboardText() {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.onlineOverrideForTest = true;

        AtomicBoolean sawChooser = new AtomicBoolean(false);
        AtomicBoolean sawUpstreamView = new AtomicBoolean(false);
        Instrumentation.ActivityMonitor chooserMonitor = new Instrumentation.ActivityMonitor() {
            @Override
            public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (Intent.ACTION_CHOOSER.equals(intent.getAction())) {
                    sawChooser.set(true);
                    return new Instrumentation.ActivityResult(0, null);
                }
                if (Intent.ACTION_VIEW.equals(intent.getAction())
                        && UpdateChecker.UPSTREAM_URL.equals(intent.getDataString())) {
                    sawUpstreamView.set(true);
                    return new Instrumentation.ActivityResult(0, null);
                }
                return null;
            }
        };
        in.addMonitor(chooserMonitor);

        AboutActivity about = (AboutActivity) in.startActivitySync(
                new Intent(context, AboutActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        in.waitForIdleSync();
        try {
            in.runOnMainSync(() -> {
                about.ui(R.id.aboutCopyEnvRow).performClick();
                about.ui(R.id.aboutVersionRow).performClick();
                about.ui(R.id.aboutShareRow).performClick();
                about.ui(R.id.aboutUpstreamRow).performClick();
                about.ui(R.id.aboutPrivacyRow).performClick();
                assertNotNull(about.activePrivacyDialog);
                assertTrue(about.activePrivacyDialog.isShowing());
                TextView body = about.activePrivacyDialog.findViewById(R.id.dialogScrollText);
                assertNotNull(body);
                assertEquals(context.getString(R.string.about_privacy_body), body.getText().toString());
                about.activePrivacyDialog.dismiss();
            });
            in.waitForIdleSync();
            assertTrue("Expected share row to launch chooser", sawChooser.get());
            assertTrue("Expected upstream row to launch browser intent", sawUpstreamView.get());

            AnalyticsRuntime.flushNowForTest();
            assertEquals(1, recorder.payloads.size());
            String batch = recorder.payloads.get(0);
            assertTrue(batch.contains("\"event\":\"about_action\""));
            assertTrue(batch.contains("\"action\":\"copy_env\",\"succeeded\":true"));
            assertTrue(batch.contains("\"action\":\"copy_version\",\"succeeded\":true"));
            assertTrue(batch.contains("\"action\":\"share_app\",\"succeeded\":true"));
            assertTrue(batch.contains("\"action\":\"open_upstream\",\"succeeded\":true"));
            assertTrue(batch.contains("\"action\":\"open_privacy\",\"succeeded\":true"));
            assertFalse("Clipboard environment summary must never leak into analytics",
                    batch.contains("Package: com.vigil.app"));
            assertFalse("Clipboard environment summary must never leak into analytics",
                    batch.contains("Diagnostic access:"));
        } finally {
            in.removeMonitor(chooserMonitor);
            in.runOnMainSync(about::finish);
            in.waitForIdleSync();
        }
    }

    @Test
    public void exportLogActionsRecordSanitizedAboutEventsWithoutLogPayload() throws Exception {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.onlineOverrideForTest = true;
        AnalyticsRuntime.foregroundOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        DiagnosticLogCollector.grantReadyOverrideForTest = false;
        DiagnosticLogCollector.networkProbeOverrideForTest = () -> NetworkProbe.State.REACHABLE;
        DiagnosticLogExportController.shareLauncherOverrideForTest = (act, chooser) -> { };
        DiagnosticLogExportController.downloadsSaverOverrideForTest = (appCtx, logText, exportedAtMs, zone) ->
                new DiagnosticLogStore.SavedDownload(android.net.Uri.EMPTY, "vigil-log-20261212-221500.txt");

        AboutActivity about = (AboutActivity) in.startActivitySync(
                new Intent(context, AboutActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        in.waitForIdleSync();
        try {
            in.runOnMainSync(() -> about.ui(R.id.aboutExportLogRow).performClick());
            awaitCondition(() -> about.logExport.activeResultSheet != null
                    && about.logExport.activeResultSheet.isShowing());
            in.runOnMainSync(() -> {
                about.logExport.activeResultSheet.findViewById(R.id.exportLogShareBtn).performClick();
                about.logExport.activeResultSheet.findViewById(R.id.exportLogSaveBtn).performClick();
            });
            awaitCondition(() -> {
                com.google.android.material.bottomsheet.BottomSheetDialog sheet = about.logExport.activeResultSheet;
                if (sheet == null || !sheet.isShowing()) return false;
                android.view.View saveBtn = sheet.findViewById(R.id.exportLogSaveBtn);
                android.widget.TextView feedback = sheet.findViewById(R.id.exportLogFeedbackText);
                return saveBtn != null && saveBtn.isEnabled()
                        && feedback != null && feedback.getVisibility() == android.view.View.VISIBLE
                        && feedback.getText().toString().contains("vigil-log-20261212-221500.txt");
            });
            in.runOnMainSync(() -> {
                about.logExport.activeResultSheet.findViewById(R.id.exportLogCopyBtn).performClick();
                about.logExport.activeResultSheet.findViewById(R.id.exportLogCloseBtn).performClick();
            });
            in.waitForIdleSync();

            AnalyticsRuntime.flushNowForTest();
            assertEquals(1, recorder.payloads.size());
            String batch = recorder.payloads.get(0);
            org.json.JSONArray events = new org.json.JSONObject(batch).getJSONArray("batch");
            org.json.JSONObject saveEventProps = null;
            boolean sawExport = false;
            boolean sawShare = false;
            boolean sawCopy = false;
            for (int i = 0; i < events.length(); i++) {
                org.json.JSONObject ev = events.getJSONObject(i);
                if (!"about_action".equals(ev.optString("event"))) continue;
                org.json.JSONObject props = ev.getJSONObject("properties");
                String action = props.optString("action");
                if ("export_log".equals(action)) sawExport = true;
                if ("export_log_share".equals(action)) sawShare = true;
                if ("export_log_copy".equals(action)) sawCopy = true;
                if ("export_log_save".equals(action)) saveEventProps = props;
            }
            assertTrue("Expected export_log event", sawExport);
            assertTrue("Expected export_log_share event", sawShare);
            assertTrue("Expected export_log_copy event", sawCopy);
            assertNotNull("Expected export_log_save event", saveEventProps);
            assertTrue("export_log_save succeeded must be true", saveEventProps.getBoolean("succeeded"));
            assertEquals("about", saveEventProps.getString("surface"));
            assertFalse(saveEventProps.getBoolean("grant_ready"));
            assertFalse("Log body must never leak into analytics", batch.contains("VIGIL DIAGNOSTIC LOG"));
            assertFalse("Log sections must never leak into analytics", batch.contains("WATCHED APPS"));
            assertFalse("Saved filename must never leak into analytics", batch.contains("vigil-log-20261212-221500.txt"));
        } finally {
            in.runOnMainSync(about::finish);
            in.waitForIdleSync();
        }
    }
}

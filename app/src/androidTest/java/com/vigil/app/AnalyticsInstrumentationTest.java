package com.vigil.app;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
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
        AnalyticsRuntime.resetForTest(context);
        UpdateRuntime.resetForTest(context);
        DiagnosticPreferences.selected(context, Collections.emptySet());
        DiagnosticPreferences.prefs(context).edit().remove("request_elapsed").commit();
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
}

package com.vigil.app;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Parcelable;
import android.text.Layout;
import android.util.SparseArray;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.materialswitch.MaterialSwitch;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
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
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
        return launchMainWithIntent(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    private MainActivity launchMainWithIntent(Intent intent) {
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
    public void firstLaunchNoticeTurnOffClearsQueueAndSendsZeroRequests() {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.noticeEnabledOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.onlineOverrideForTest = true;

        MainActivity activity = launchMain();
        try {
            in.runOnMainSync(() -> {
                assertEquals(View.VISIBLE, activity.ui(R.id.analyticsNoticeContainer).getVisibility());
                assertTrue("app_open should wait in grace window before sending",
                        AnalyticsRuntime.queuedRegularCountForTest() >= 1);
                assertEquals(0, recorder.payloads.size());

                activity.ui(R.id.analyticsNoticeTurnOffBtn).performClick();
            });
            in.waitForIdleSync();
            AnalyticsRuntime.flushNowForTest();

            in.runOnMainSync(() -> {
                assertEquals(View.GONE, activity.ui(R.id.analyticsNoticeContainer).getVisibility());
                assertFalse(AnalyticsPreferences.isEnabled(context));
                assertTrue(AnalyticsPreferences.isNoticeSeen(context));
                assertNull(AnalyticsPreferences.getOrCreateDistinctId(context));
                MaterialSwitch sw = activity.ui(R.id.analyticsSwitch);
                assertFalse(sw.isChecked());
                assertEquals(0, AnalyticsRuntime.queuedRegularCountForTest());
                assertEquals(0, AnalyticsRuntime.queuedUnlinkedCountForTest());
                assertEquals(0, recorder.payloads.size());
            });
        } finally {
            in.runOnMainSync(activity::finish);
            in.waitForIdleSync();
        }
    }

    @Test
    public void firstLaunchNoticeSettingsButtonPreservesGraceWindowAndDismissPersists() {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.noticeEnabledOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.onlineOverrideForTest = true;

        MainActivity activity = launchMain();
        try {
            in.runOnMainSync(() -> {
                assertEquals(View.VISIBLE, activity.ui(R.id.analyticsNoticeContainer).getVisibility());
                activity.ui(R.id.analyticsNoticeSettingsBtn).performClick();
            });
            in.waitForIdleSync();
            // Navigating to Settings must NOT mark notice_seen early or shorten the 15s grace window.
            AnalyticsRuntime.flushNowForTest();
            in.runOnMainSync(() -> {
                assertEquals(R.id.nav_settings, activity.currentTab());
                assertEquals(View.GONE, activity.ui(R.id.analyticsNoticeContainer).getVisibility());
                assertFalse("Opening Settings must preserve grace window until elapsed or dismissed",
                        AnalyticsPreferences.isNoticeSeen(context));
                assertEquals("Zero requests while still inside grace window", 0, recorder.payloads.size());
                // Explicitly dismissing persists notice_seen.
                AnalyticsRuntime.acknowledgeNotice(context);
                assertTrue(AnalyticsPreferences.isNoticeSeen(context));
            });
        } finally {
            in.runOnMainSync(activity::finish);
            in.waitForIdleSync();
        }

        MainActivity relaunched = launchMain();
        try {
            in.runOnMainSync(() ->
                    assertEquals(View.GONE, relaunched.ui(R.id.analyticsNoticeContainer).getVisibility()));
        } finally {
            in.runOnMainSync(relaunched::finish);
            in.waitForIdleSync();
        }
    }

    @Test
    public void settingsSwitchRotatesUuidOnReEnableAndIgnoresStaleViewStateRestore() {
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.noticeEnabledOverrideForTest = false;

        MainActivity activity = launchMain();
        try {
            in.runOnMainSync(() -> {
                activity.selectTab(R.id.nav_settings);
                MaterialSwitch sw = activity.ui(R.id.analyticsSwitch);
                assertFalse("Switch must disable View state saving to prevent stale restore opt-in",
                        sw.isSaveEnabled());
                assertTrue(sw.isChecked());

                // Build an explicit stale snapshot that ACTUALLY contains checked=true for analyticsSwitch.
                MaterialSwitch staleSource = new MaterialSwitch(activity);
                staleSource.setId(R.id.analyticsSwitch);
                staleSource.setSaveEnabled(true);
                staleSource.setChecked(true);
                SparseArray<Parcelable> savedWhileEnabled = new SparseArray<>();
                staleSource.saveHierarchyState(savedWhileEnabled);
                assertNotNull("Stale snapshot must contain saved checked=true switch state",
                        savedWhileEnabled.get(R.id.analyticsSwitch));

                String firstId = AnalyticsPreferences.getOrCreateDistinctId(context);
                assertTrue(AnalyticsPreferences.isValidUuidV4(firstId));

                AnalyticsRuntime.recordTabView(context, "settings", "bottom_nav");
                assertTrue(AnalyticsRuntime.queuedRegularCountForTest() > 0);

                // Toggle via row click to verify full-row tap target works too.
                activity.ui(R.id.analyticsToggleRow).performClick();
                assertFalse(sw.isChecked());
                assertFalse(AnalyticsPreferences.isEnabled(context));
                assertNull(AnalyticsPreferences.getOrCreateDistinctId(context));
                assertEquals(0, AnalyticsRuntime.queuedRegularCountForTest());
                assertEquals(0, AnalyticsRuntime.queuedUnlinkedCountForTest());

                // Restoring a stale hierarchy snapshot containing checked=true must NOT re-enable analytics.
                activity.ui(R.id.settingsScroll).restoreHierarchyState(savedWhileEnabled);
                assertFalse(sw.isChecked());
                assertFalse(AnalyticsPreferences.isEnabled(context));
                assertNull(AnalyticsPreferences.getOrCreateDistinctId(context));

                sw.setChecked(true);
                assertTrue(AnalyticsPreferences.isEnabled(context));
                String secondId = AnalyticsPreferences.getOrCreateDistinctId(context);
                assertTrue(AnalyticsPreferences.isValidUuidV4(secondId));
                assertNotEquals("Re-enabling analytics must rotate sandbox UUID", firstId, secondId);
            });
        } finally {
            in.runOnMainSync(activity::finish);
            in.waitForIdleSync();
        }
    }

    @Test
    public void samplePayloadDialogDisplaysExactRegularAndUnlinkedExamples() {
        MainActivity activity = launchMain();
        try {
            in.runOnMainSync(() -> {
                activity.selectTab(R.id.nav_settings);
                activity.ui(R.id.analyticsSampleBtn).performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertNotNull(activity.activeAnalyticsSampleDialog);
                assertTrue(activity.activeAnalyticsSampleDialog.isShowing());
                TextView regJsonView = activity.activeAnalyticsSampleDialog.findViewById(R.id.analyticsSampleRegularJson);
                TextView unlinkedJsonView = activity.activeAnalyticsSampleDialog.findViewById(R.id.analyticsSampleUnlinkedJson);
                assertNotNull(regJsonView);
                assertNotNull(unlinkedJsonView);
                String regText = regJsonView.getText().toString();
                String unlinkedText = unlinkedJsonView.getText().toString();

                assertTrue(regText.contains("\"diagnostic_snapshot\""));
                assertTrue(regText.contains("\"network_state\""));
                assertTrue(regText.contains("\"$process_person_profile\": false"));
                assertTrue(regText.contains("\"$ip\": \"0.0.0.0\""));
                assertFalse(regText.contains("\"locale\""));
                assertFalse(regText.contains("package_name"));

                assertTrue(unlinkedText.contains("\"watched_app_signal\""));
                assertTrue(unlinkedText.contains("T00:00:00Z"));
                assertTrue(unlinkedText.contains("\"package_name\": \"org.example.messenger\""));
                assertFalse(unlinkedText.contains("\"$lib_version\""));
                assertFalse(unlinkedText.contains("\"channel\""));

                Button close = activity.activeAnalyticsSampleDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
                assertNotNull(close);
                assertEquals(View.VISIBLE, close.getVisibility());
                close.performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> assertNull(activity.activeAnalyticsSampleDialog));
        } finally {
            in.runOnMainSync(activity::finish);
            in.waitForIdleSync();
        }
    }

    @Test
    public void compact320dpLargeFontAndRtlRenderBannerAndCardWithoutEllipsis() {
        Locale[] locales = {Locale.US, Locale.SIMPLIFIED_CHINESE, Locale.forLanguageTag("ar")};
        for (Locale locale : locales) {
            Configuration config = new Configuration(context.getResources().getConfiguration());
            config.screenWidthDp = 320;
            config.smallestScreenWidthDp = 320;
            config.fontScale = 1.3f;
            config.setLocale(locale);
            Context compactContext = context.createConfigurationContext(config);
            compactContext.setTheme(R.style.AppTheme);
            int widthPx = Math.round(320 * compactContext.getResources().getDisplayMetrics().density);

            View mainRoot = LayoutInflater.from(compactContext).inflate(R.layout.activity_main, null);
            View bannerContainer = mainRoot.findViewById(R.id.analyticsNoticeContainer);
            View bannerCard = mainRoot.findViewById(R.id.analyticsNoticeBanner);
            bannerContainer.setVisibility(View.VISIBLE);
            TextView noticeText = mainRoot.findViewById(R.id.analyticsNoticeText);
            Button turnOffBtn = mainRoot.findViewById(R.id.analyticsNoticeTurnOffBtn);
            Button settingsBtn = mainRoot.findViewById(R.id.analyticsNoticeSettingsBtn);
            measureAndAssertNoEllipsis(bannerContainer, bannerCard, widthPx, noticeText, turnOffBtn, settingsBtn);

            View settingsRoot = LayoutInflater.from(compactContext).inflate(R.layout.tab_settings, null);
            View analyticsCard = settingsRoot.findViewById(R.id.analyticsCard);
            TextView title = settingsRoot.findViewById(R.id.analyticsTitle);
            TextView summary = settingsRoot.findViewById(R.id.analyticsSummaryText);
            MaterialSwitch sw = settingsRoot.findViewById(R.id.analyticsSwitch);
            Button sampleBtn = settingsRoot.findViewById(R.id.analyticsSampleBtn);
            measureAndAssertNoEllipsis(settingsRoot, analyticsCard, widthPx, title, summary, sampleBtn);
            assertTrue("Switch and title must not overlap in " + locale,
                    title.getRight() <= sw.getLeft() || sw.getRight() <= title.getLeft());
        }
    }

    @Test
    public void coreEventsRecordSanitizedPropertiesWithoutPackageNames() {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.noticeEnabledOverrideForTest = false;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.onlineOverrideForTest = true;
        AnalyticsRuntime.foregroundOverrideForTest = true;
        AnalyticsPreferences.markNoticeSeen(context);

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
        AnalyticsRuntime.noticeEnabledOverrideForTest = false;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.unlinkedDelayOverrideMsForTest = 12_000L;
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 100_000L;
        AnalyticsRuntime.onlineOverrideForTest = true;
        AnalyticsRuntime.foregroundOverrideForTest = true;
        AnalyticsPreferences.markNoticeSeen(context);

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

        // 2) Within the 12s stagger window after regular batch, unlinked signal must NOT send.
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 105_000L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals("Regular -> unlinked stagger must hold for >= 12s", 1, recorder.payloads.size());

        // 3) Once 12s has elapsed, exactly ONE isolated single-app signal sends.
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 112_000L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals(2, recorder.payloads.size());
        assertEquals(1, AnalyticsRuntime.queuedUnlinkedCountForTest());
        assertTrue("Daily sample timestamp recorded once a sample delivers",
                AnalyticsPreferences.prefs(context).getLong(AnalyticsPreferences.KEY_LAST_WATCHED_SAMPLE_MS, 0L) > 0L);

        // 4) Bidirectional stagger: enqueueing a regular event right after an unlinked signal must
        // ALSO wait >= 12s before either the regular batch or the next unlinked signal can send.
        AnalyticsRuntime.recordTabView(context, "settings", "bottom_nav");
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 117_000L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals("Unlinked -> regular stagger must also hold for >= 12s", 2, recorder.payloads.size());

        // 5) After 12s, regular batch sends (still never back-to-back with remaining unlinked item).
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 124_000L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals(3, recorder.payloads.size());
        assertEquals(0, AnalyticsRuntime.queuedRegularCountForTest());
        assertEquals(1, AnalyticsRuntime.queuedUnlinkedCountForTest());

        // 6) After another 12s, the second single-app signal sends.
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 136_000L;
        AnalyticsRuntime.flushNowForTest();
        assertEquals(4, recorder.payloads.size());
        assertEquals(0, AnalyticsRuntime.queuedUnlinkedCountForTest());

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
    public void backgroundAndSuppressedNoticeLaunchesNeverSendRequests() {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.noticeEnabledOverrideForTest = true;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.onlineOverrideForTest = true;
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 200_000L;

        // 1) Background-only tile callback: queues in memory but sends 0 requests while not foreground.
        AnalyticsRuntime.foregroundOverrideForTest = false;
        AnalyticsRuntime.recordTileAction(context, "system_tile_added", "na", null);
        AnalyticsRuntime.flushNowForTest();
        assertEquals(0, recorder.payloads.size());

        // 2) Normal launch displays banner for only 2s, then backgrounds for 20s, then returns via
        // a suppressed shortcut launch: background time must NOT satisfy the 15s visible grace window.
        AnalyticsRuntime.foregroundOverrideForTest = true;
        MainActivity normalLaunch = launchMain();
        try {
            in.runOnMainSync(() -> assertEquals(View.VISIBLE,
                    normalLaunch.ui(R.id.analyticsNoticeContainer).getVisibility()));
            AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 202_000L;
            AnalyticsRuntime.simulateBackgroundForTest();
        } finally {
            in.runOnMainSync(normalLaunch::finish);
            in.waitForIdleSync();
        }

        // Advance monotonic clock by 20 seconds while app is in background.
        AnalyticsRuntime.elapsedRealtimeOverrideMsForTest = 222_000L;
        Intent suppressed = new Intent(context, MainActivity.class)
                .putExtra(UpdateRuntime.EXTRA_SUPPRESS_AUTO_UPDATE_PROMPT, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        MainActivity activity = launchMainWithIntent(suppressed);
        try {
            in.runOnMainSync(() -> assertEquals(View.GONE,
                    activity.ui(R.id.analyticsNoticeContainer).getVisibility()));
            AnalyticsRuntime.flushNowForTest();
            assertEquals("Background time must not count toward 15s visible grace window",
                    0, recorder.payloads.size());
            assertFalse("Notice must not be marked seen before 15s of foreground visibility",
                    AnalyticsPreferences.isNoticeSeen(context));
        } finally {
            in.runOnMainSync(activity::finish);
            in.waitForIdleSync();
        }
    }

    @Test
    public void optOutDuringInFlightSendAbortsConnectionAndReEnableNeverRequeuesOldUuid() throws Exception {
        CountDownLatch enteredOpen = new CountDownLatch(1);
        CountDownLatch releaseOpen = new CountDownLatch(1);
        AtomicBoolean aborted = new AtomicBoolean(false);
        AtomicBoolean outputStreamOpened = new AtomicBoolean(false);
        List<String> completedPayloads = Collections.synchronizedList(new ArrayList<>());

        AnalyticsTransport blockingTransport = new AnalyticsTransport(url -> {
            // Pause BEFORE AnalyticsTransport registers the connection to verify pre-register opt-out race.
            enteredOpen.countDown();
            try {
                releaseOpen.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) { }
            return new HttpURLConnection(url) {
                private final ByteArrayOutputStream out = new ByteArrayOutputStream();
                @Override public void connect() { }
                @Override public boolean usingProxy() { return false; }

                @Override public OutputStream getOutputStream() {
                    outputStreamOpened.set(true);
                    return out;
                }

                @Override public void disconnect() {
                    aborted.set(true);
                }

                @Override public int getResponseCode() {
                    completedPayloads.add(out.toString(StandardCharsets.UTF_8));
                    return 200;
                }
            };
        });

        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.noticeEnabledOverrideForTest = false;
        AnalyticsRuntime.transportOverrideForTest = blockingTransport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.onlineOverrideForTest = true;
        AnalyticsRuntime.foregroundOverrideForTest = true;
        AnalyticsPreferences.markNoticeSeen(context);

        String oldId = AnalyticsPreferences.getOrCreateDistinctId(context);
        assertNotNull(oldId);
        AnalyticsRuntime.recordTabView(context, "connection", "initial");

        Thread flushTrigger = new Thread(AnalyticsRuntime::flushNowForTest);
        flushTrigger.start();
        assertTrue("Worker should enter connection open", enteredOpen.await(5, TimeUnit.SECONDS));

        // Opt out BEFORE connection registration completes, then immediately re-enable.
        AnalyticsRuntime.setEnabled(context, false);
        AnalyticsRuntime.setEnabled(context, true);
        releaseOpen.countDown();
        flushTrigger.join(5_000L);
        AnalyticsRuntime.awaitWorkerIdleForTest();

        String newId = AnalyticsPreferences.getOrCreateDistinctId(context);
        assertNotNull(newId);
        assertNotEquals(oldId, newId);
        assertTrue("Connection opened during opt-out race must be disconnected immediately", aborted.get());
        assertFalse("Opted-out connection must never open OutputStream", outputStreamOpened.get());
        assertEquals("Opted-out batch must not remain queued after re-enable",
                0, AnalyticsRuntime.queuedRegularCountForTest());
        assertEquals(0, completedPayloads.size());
    }

    @Test
    public void unconfiguredBuildPerformsZeroAnalyticsPreferenceWrites() {
        AnalyticsRuntime.configuredOverrideForTest = false;
        AnalyticsRuntime.noticeEnabledOverrideForTest = null;

        AnalyticsRuntime.observeAndRecordGrantState(context);
        AnalyticsRuntime.recordTabView(context, "settings", "bottom_nav");
        AnalyticsRuntime.setEnabled(context, false);
        AnalyticsRuntime.setEnabled(context, true);

        assertFalse("Unconfigured build must not write last_grant_ready",
                AnalyticsPreferences.prefs(context).contains(AnalyticsPreferences.KEY_LAST_GRANT_READY));
        assertFalse("Unconfigured build switch toggle must not mark notice_seen for future official upgrades",
                AnalyticsPreferences.prefs(context).contains(AnalyticsPreferences.KEY_NOTICE_SEEN));
        assertFalse("Unconfigured build re-enabling switch must not generate a sandbox UUID",
                AnalyticsPreferences.prefs(context).contains(AnalyticsPreferences.KEY_DISTINCT_ID));
        assertEquals(0, AnalyticsRuntime.queuedRegularCountForTest());
    }

    @Test
    public void shizukuInFlightGrantSuppressesDuplicateExternalAdbAttribution() {
        RecordingTransport recorder = new RecordingTransport();
        AnalyticsRuntime.configuredOverrideForTest = true;
        AnalyticsRuntime.noticeEnabledOverrideForTest = false;
        AnalyticsRuntime.transportOverrideForTest = recorder.transport;
        AnalyticsRuntime.flushDelayOverrideMsForTest = 60_000L;
        AnalyticsRuntime.onlineOverrideForTest = true;
        AnalyticsRuntime.foregroundOverrideForTest = true;
        AnalyticsPreferences.markNoticeSeen(context);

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

package com.vigil.app;

import android.app.Instrumentation;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Layout;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.materialswitch.MaterialSwitch;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
        GmsFreezeGuard.hyperOsOverrideForTest = null;
        GmsFreezeGuard.gmsAvailableOverrideForTest = null;
        GmsFreezeGuard.rpcRunnerForTest = null;
        GmsFreezeGuard.setDebugSimulateHyperOs(false);
        GmsFreezeGuard.setEnabled(context, false);
        DiagnosticPreferences.clearGmsGuardStateForTest(context);
        GmsFreezeGuard.awaitWorkerIdleForTest();
    }

    @After public void tearDown() {
        GmsFreezeGuard.hyperOsOverrideForTest = null;
        GmsFreezeGuard.gmsAvailableOverrideForTest = null;
        GmsFreezeGuard.rpcRunnerForTest = null;
        GmsFreezeGuard.setDebugSimulateHyperOs(false);
        GmsFreezeGuard.setEnabled(context, false);
        DiagnosticPreferences.clearGmsGuardStateForTest(context);
        GmsFreezeGuard.awaitWorkerIdleForTest();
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

    private static void restoreSystemWhitelist(int user, String originalRaw) throws Exception {
        if ("null".equals(originalRaw)) {
            shellRaw("settings --user " + user + " delete system " + SettingsGuard.KEY);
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

    @Test public void normalAppIdentityCannotInvokeEnsureGmsUnrestrictedDirectly() {
        SettingsUserService service = new SettingsUserService();
        try {
            service.ensureGmsUnrestricted();
            fail("Ordinary app UID must not be allowed to invoke ensureGmsUnrestricted directly");
        } catch (SecurityException expected) { }
    }

    @Test public void gmsGuardCardDisablesCleanlyOnNonHyperOsDevicesByDefault() {
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.FALSE;
        MainActivity activity = launchMain();
        try {
            in.runOnMainSync(() -> {
                activity.selectTab(R.id.nav_settings);
                activity.renderConnection();
                MaterialSwitch sw = activity.ui(R.id.gmsGuardSwitch);
                TextView status = activity.ui(R.id.gmsGuardStatusText);
                assertFalse(sw.isChecked());
                assertFalse(sw.isEnabled());
                assertEquals(context.getString(R.string.gms_guard_unsupported), status.getText().toString());
                assertEquals(View.GONE, activity.ui(R.id.gmsGuardDivider).getVisibility());
                assertEquals(View.GONE, activity.ui(R.id.gmsGuardPrereqContainer).getVisibility());
            });
            JobScheduler scheduler = context.getSystemService(JobScheduler.class);
            assertNotNull(scheduler);
            assertNull(scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_CONTENT_TRIGGER));
            assertNull(scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_RETRY_BACKOFF));
            int receiverState = context.getPackageManager().getComponentEnabledSetting(
                    new ComponentName(context, GmsGuardBootReceiver.class));
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, receiverState);
        } finally {
            activity.finish();
            in.waitForIdleSync();
        }
    }

    @Test public void gmsGuardConsentCancelLeavesReadOnlyAndConfirmSchedulesJobAndEnablesBootReceiver() {
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.rpcRunnerForTest = (a, b, stillActive, gate) -> ShizukuBridge.GuardRpcStatus.SHIZUKU_UNAVAILABLE;
        MainActivity activity = launchMain();
        try {
            JobScheduler scheduler = context.getSystemService(JobScheduler.class);
            assertNotNull(scheduler);
            ComponentName receiver = new ComponentName(context, GmsGuardBootReceiver.class);

            // 1. Tapping switch shows consent dialog; canceling leaves guard off with zero jobs.
            in.runOnMainSync(() -> {
                activity.selectTab(R.id.nav_settings);
                activity.renderConnection();
                MaterialSwitch sw = activity.ui(R.id.gmsGuardSwitch);
                assertTrue(sw.isEnabled());
                assertFalse(sw.isChecked());
                sw.performClick();
                assertNotNull("Expected consent dialog on first enable", activity.activeGmsGuardConsentDialog);
                assertTrue(activity.activeGmsGuardConsentDialog.isShowing());
                assertFalse("Switch must remain unchecked while awaiting consent", sw.isChecked());
                activity.activeGmsGuardConsentDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
            });
            in.waitForIdleSync();
            assertFalse(GmsFreezeGuard.isEnabled(context));
            assertFalse(DiagnosticPreferences.isGmsGuardConsented(context));
            assertNull(scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_CONTENT_TRIGGER));
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    context.getPackageManager().getComponentEnabledSetting(receiver));

            // 2. Confirming consent enables guard, schedules non-persistent TriggerContentUri job, enables boot receiver.
            in.runOnMainSync(() -> {
                MaterialSwitch sw = activity.ui(R.id.gmsGuardSwitch);
                sw.performClick();
                assertNotNull(activity.activeGmsGuardConsentDialog);
                activity.activeGmsGuardConsentDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            });
            in.waitForIdleSync();
            GmsFreezeGuard.awaitWorkerIdleForTest();
            assertTrue(GmsFreezeGuard.isEnabled(context));
            assertTrue(DiagnosticPreferences.isGmsGuardConsented(context));
            JobInfo pending = scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_CONTENT_TRIGGER);
            assertNotNull("Expected pending TriggerContentUri job", pending);
            assertFalse("TriggerContentUri job must not be persisted", pending.isPersisted());
            JobInfo.TriggerContentUri[] uris = pending.getTriggerContentUris();
            assertNotNull(uris);
            assertEquals(1, uris.length);
            assertEquals(Settings.System.getUriFor(SettingsGuard.KEY), uris[0].getUri());
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    context.getPackageManager().getComponentEnabledSetting(receiver));
            in.runOnMainSync(() -> {
                activity.renderConnection();
                assertTrue(((MaterialSwitch) activity.ui(R.id.gmsGuardSwitch)).isChecked());
                assertEquals(View.VISIBLE, activity.ui(R.id.gmsGuardPrereqContainer).getVisibility());
            });

            // 3. Turning switch off cancels jobs and disables boot receiver.
            in.runOnMainSync(() -> ((MaterialSwitch) activity.ui(R.id.gmsGuardSwitch)).performClick());
            in.waitForIdleSync();
            GmsFreezeGuard.awaitWorkerIdleForTest();
            assertFalse(GmsFreezeGuard.isEnabled(context));
            assertNull(scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_CONTENT_TRIGGER));
            assertNull(scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_RETRY_BACKOFF));
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    context.getPackageManager().getComponentEnabledSetting(receiver));
        } finally {
            activity.finish();
            in.waitForIdleSync();
        }
    }

    @Test public void triggerContentUriFiresJobServiceOnExternalSettingsMutationAndConvergesWhenGmsListed() throws Exception {
        requireEmulator();
        int user = Process.myUid() / 100000;
        String original = readSystemWhitelistRaw(user);
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
        AtomicReference<Boolean> rpcInvoked = new AtomicReference<>(Boolean.FALSE);
        GmsFreezeGuard.rpcRunnerForTest = (a, b, stillActive, gate) -> {
            rpcInvoked.set(Boolean.TRUE);
            return ShizukuBridge.GuardRpcStatus.ALREADY_PRESENT;
        };
        try {
            putSystemWhitelist(user, "com.example.initial," + SystemPushPolicy.GMS_PACKAGE);
            DiagnosticPreferences.setGmsGuardConsented(context, true);
            GmsFreezeGuard.setEnabled(context, true);
            GmsFreezeGuard.awaitWorkerIdleForTest();

            CountDownLatch jobConverged = new CountDownLatch(1);
            Runnable listener = () -> {
                if (GmsFreezeGuard.lastOutcome(context) == GmsFreezeGuard.Outcome.ALREADY_LISTED) {
                    jobConverged.countDown();
                }
            };
            DiagnosticPreferences.setGmsGuardLastOutcome(context, GmsFreezeGuard.Outcome.NONE.name());
            GmsFreezeGuard.addListener(listener);
            try {
                putSystemWhitelist(user, "com.example.updated," + SystemPushPolicy.GMS_PACKAGE);
                assertTrue("Expected TriggerContentUri job to fire and converge",
                        jobConverged.await(10, TimeUnit.SECONDS));
            } finally {
                GmsFreezeGuard.removeListener(listener);
            }
            GmsFreezeGuard.awaitWorkerIdleForTest();
            assertEquals("Zero Shizuku RPCs should run when GMS is already listed", Boolean.FALSE, rpcInvoked.get());
            JobScheduler scheduler = context.getSystemService(JobScheduler.class);
            assertNotNull(scheduler);
            assertNotNull("Expected TriggerContentUri job to be re-armed after firing",
                    scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_CONTENT_TRIGGER));
        } finally {
            GmsFreezeGuard.setEnabled(context, false);
            GmsFreezeGuard.awaitWorkerIdleForTest();
            restoreSystemWhitelist(user, original);
        }
    }

    @Test public void disablingGuardCancelsInFlightWorkBeforePrivilegedWriteAndCommitsNoState() throws Exception {
        requireEmulator();
        int user = Process.myUid() / 100000;
        String original = readSystemWhitelistRaw(user);
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
        CountDownLatch enteredWait = new CountDownLatch(1);
        AtomicReference<Boolean> gateEntered = new AtomicReference<>(Boolean.TRUE);
        GmsFreezeGuard.rpcRunnerForTest = (a, b, stillActive, writeGate) -> {
            enteredWait.countDown();
            // Exercise the real BINDER_WAIT_LOCK wait while the main thread disables the guard.
            ShizukuBridge.awaitBinderReady(5_000L, stillActive);
            boolean entered = writeGate.tryEnter();
            gateEntered.set(entered);
            if (!entered) {
                return ShizukuBridge.GuardRpcStatus.CANCELLED;
            }
            writeGate.exit();
            return ShizukuBridge.GuardRpcStatus.APPLIED;
        };
        try {
            putSystemWhitelist(user, "com.example.only");
            DiagnosticPreferences.setGmsGuardConsented(context, true);
            GmsFreezeGuard.setEnabled(context, true);
            assertTrue("Expected worker to enter binder wait", enteredWait.await(5, TimeUnit.SECONDS));
            SystemClock.sleep(50L);
            // Phase 1: Main thread disables guard while worker waits in awaitBinderReady (verifies no deadlock).
            in.runOnMainSync(() -> GmsFreezeGuard.setEnabled(context, false));
            GmsFreezeGuard.awaitWorkerIdleForTest();

            assertEquals("writeGate must refuse entry after guard is disabled",
                    Boolean.FALSE, gateEntered.get());
            assertFalse(GmsFreezeGuard.isEnabled(context));
            assertEquals(0, DiagnosticPreferences.gmsGuardRestoreCount(context));
            assertEquals(0, DiagnosticPreferences.gmsGuardWindowWrites(context));
            JobScheduler scheduler = context.getSystemService(JobScheduler.class);
            assertNotNull(scheduler);
            assertNull(scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_CONTENT_TRIGGER));
            assertNull(scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_RETRY_BACKOFF));
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    context.getPackageManager().getComponentEnabledSetting(
                            new ComponentName(context, GmsGuardBootReceiver.class)));

            // Phase 2: Worker is already inside writeGate; background setEnabled(false) waits for exit and commits no stale state.
            CountDownLatch insideWrite = new CountDownLatch(1);
            CountDownLatch finishWrite = new CountDownLatch(1);
            try {
                GmsFreezeGuard.rpcRunnerForTest = (a, b, stillActive, writeGate) -> {
                    if (!writeGate.tryEnter()) return ShizukuBridge.GuardRpcStatus.CANCELLED;
                    try {
                        insideWrite.countDown();
                        try {
                            finishWrite.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return ShizukuBridge.GuardRpcStatus.APPLIED;
                    } finally {
                        writeGate.exit();
                    }
                };
                GmsFreezeGuard.setEnabled(context, true);
                assertTrue("Expected worker to cross writeGate", insideWrite.await(5, TimeUnit.SECONDS));
                CountDownLatch disableReturned = new CountDownLatch(1);
                Thread disabler = new Thread(() -> {
                    GmsFreezeGuard.setEnabled(context, false);
                    disableReturned.countDown();
                }, "test-disabler");
                disabler.start();
                assertFalse("Background disable must wait until in-flight writeGate exits",
                        disableReturned.await(150, TimeUnit.MILLISECONDS));
                finishWrite.countDown();
                assertTrue("Disable must finish once writeGate exits", disableReturned.await(5, TimeUnit.SECONDS));
                GmsFreezeGuard.awaitWorkerIdleForTest();
                assertFalse(GmsFreezeGuard.isEnabled(context));
                assertEquals("Stale in-flight write must not increment restore count after disable",
                        0, DiagnosticPreferences.gmsGuardRestoreCount(context));
                assertEquals("Stale in-flight write must not write rate-limit state after disable",
                        0, DiagnosticPreferences.gmsGuardWindowWrites(context));
                assertNull(scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_CONTENT_TRIGGER));
                assertNull(scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_RETRY_BACKOFF));
            } finally {
                finishWrite.countDown();
            }
        } finally {
            GmsFreezeGuard.setEnabled(context, false);
            GmsFreezeGuard.awaitWorkerIdleForTest();
            restoreSystemWhitelist(user, original);
        }
    }

    @Test public void failedWriteConsumesRateLimitQuotaAndEscalatesToBackoff() throws Exception {
        requireEmulator();
        int user = Process.myUid() / 100000;
        String original = readSystemWhitelistRaw(user);
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
        AtomicInteger rpcCalls = new AtomicInteger();
        GmsFreezeGuard.rpcRunnerForTest = (a, b, stillActive, gate) -> {
            rpcCalls.incrementAndGet();
            return ShizukuBridge.GuardRpcStatus.FAILED;
        };
        try {
            putSystemWhitelist(user, "com.example.only");
            DiagnosticPreferences.setGmsGuardConsented(context, true);
            GmsFreezeGuard.setEnabled(context, true);
            GmsFreezeGuard.awaitWorkerIdleForTest();
            assertEquals(1, rpcCalls.get());
            assertEquals(GmsFreezeGuard.Outcome.WRITE_FAILED, GmsFreezeGuard.lastOutcome(context));
            assertEquals("Failed write must still consume quota so storms escalate to backoff",
                    1, DiagnosticPreferences.gmsGuardWindowWrites(context));

            // Simulate 4 prior failed writes in the current monotonic window; next TriggerContentUri must defer.
            long nowElapsed = SystemClock.elapsedRealtime();
            DiagnosticPreferences.updateGmsGuardRateLimit(context, nowElapsed, Math.max(1L, nowElapsed - 5_000L), 4, 0L);
            CountDownLatch deferred = new CountDownLatch(1);
            Runnable listener = () -> {
                if (GmsFreezeGuard.lastOutcome(context) == GmsFreezeGuard.Outcome.BACKOFF_DEFERRED) {
                    deferred.countDown();
                }
            };
            GmsFreezeGuard.addListener(listener);
            try {
                putSystemWhitelist(user, "com.example.storm");
                assertTrue("Expected 5th attempt after failed writes to defer into backoff",
                        deferred.await(10, TimeUnit.SECONDS));
            } finally {
                GmsFreezeGuard.removeListener(listener);
            }
            GmsFreezeGuard.awaitWorkerIdleForTest();
            assertEquals("Backoff-deferred wake must not invoke RPC", 1, rpcCalls.get());
            JobScheduler scheduler = context.getSystemService(JobScheduler.class);
            assertNotNull(scheduler);
            JobInfo backoffJob = scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_RETRY_BACKOFF);
            assertNotNull("Expected backoff retry job to be scheduled", backoffJob);
            long scheduledMinLatency = backoffJob.getMinLatencyMillis();
            assertTrue("Expected backoff latency >= 3500 ms, got " + scheduledMinLatency,
                    scheduledMinLatency >= 3_500L);

            // Both app-initiated reschedules and system preemptions must preserve the existing longer backoff job.
            long gen = GmsFreezeGuard.currentGeneration();
            assertFalse(GmsFreezeGuard.handleJobStop(
                    context, GmsFreezeGuard.JOB_ID_CONTENT_TRIGGER, JobParameters.STOP_REASON_CANCELLED_BY_APP, gen));
            JobInfo afterAppCancel = scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_RETRY_BACKOFF);
            assertNotNull(afterAppCancel);
            assertEquals(scheduledMinLatency, afterAppCancel.getMinLatencyMillis());

            assertFalse(GmsFreezeGuard.handleJobStop(
                    context, GmsFreezeGuard.JOB_ID_CONTENT_TRIGGER, JobParameters.STOP_REASON_TIMEOUT, gen));
            in.waitForIdleSync();
            JobInfo afterPreempt = scheduler.getPendingJob(GmsFreezeGuard.JOB_ID_RETRY_BACKOFF);
            assertNotNull(afterPreempt);
            assertEquals("System preemption must not shorten active longer backoff job",
                    scheduledMinLatency, afterPreempt.getMinLatencyMillis());
        } finally {
            GmsFreezeGuard.setEnabled(context, false);
            GmsFreezeGuard.awaitWorkerIdleForTest();
            restoreSystemWhitelist(user, original);
        }
    }

    @Test public void connectionEnvironmentAndFreezerDialogLinkToGmsFreezeGuardWhenSupported() throws Exception {
        requireEmulator();
        int user = Process.myUid() / 100000;
        String original = readSystemWhitelistRaw(user);
        GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
        GmsFreezeGuard.rpcRunnerForTest = (a, b, stillActive, gate) -> ShizukuBridge.GuardRpcStatus.ALREADY_PRESENT;
        MainActivity activity = null;
        try {
            putSystemWhitelist(user, "com.example.a," + SystemPushPolicy.GMS_PACKAGE);
            activity = launchMain();
            awaitRuntimeIdle();

            final MainActivity act = activity;
            GreezerParser.Report freezeReport = new GreezerParser.Report(2, 12000L, true);
            SystemPushPolicy advisoryPolicy = SystemPushPolicy.evaluate(
                    Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, freezeReport, null);

            // 1. When HyperOS & guard OFF: freezer dialog offers "Open freeze guard" neutral button -> Settings card.
            in.runOnMainSync(() -> {
                act.envAccessChecker = () -> true;
                act.selectTab(R.id.nav_connection);
                act.setEnvironmentExpanded(true);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, true, false, false);
                act.ui(R.id.envRowGmsKeepAlive).performClick();
                assertNotNull("Expected freezer explanation dialog", act.activeEnvInfoDialog);
                TextView msg = act.activeEnvInfoDialog.findViewById(android.R.id.message);
                assertEquals(context.getString(R.string.env_gms_freezer_dialog_body), msg.getText().toString());
                Button positive = act.activeEnvInfoDialog.getButton(DialogInterface.BUTTON_POSITIVE);
                Button neutral = act.activeEnvInfoDialog.getButton(DialogInterface.BUTTON_NEUTRAL);
                assertEquals(context.getString(R.string.env_action_gms_battery), positive.getText().toString());
                assertEquals(View.VISIBLE, neutral.getVisibility());
                assertEquals(context.getString(R.string.env_action_open_gms_guard), neutral.getText().toString());
                neutral.performClick();
            });
            in.waitForIdleSync();
            in.runOnMainSync(() -> {
                assertEquals(R.id.nav_settings, act.currentTab());
                assertEquals(View.VISIBLE, act.ui(R.id.gmsGuardCard).getVisibility());
            });

            // 2. When guard is ON & GMS listed: keep-alive row shows active subtitle, dialog uses active body & hides neutral button.
            DiagnosticPreferences.setGmsGuardConsented(context, true);
            GmsFreezeGuard.setEnabled(context, true);
            awaitRuntimeIdle();
            in.runOnMainSync(() -> {
                act.selectTab(R.id.nav_connection);
                act.setEnvironmentExpanded(true);
                act.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, true, false, false);
                TextView keepAliveStatus = act.ui(R.id.envGmsKeepAliveStatus);
                assertTrue("Expected active guard subtitle on Connection tab",
                        keepAliveStatus.getText().toString().contains(
                                context.getString(R.string.env_gms_keepalive_guard_active)));
                act.ui(R.id.envRowGmsKeepAlive).performClick();
                assertNotNull(act.activeEnvInfoDialog);
                TextView msg = act.activeEnvInfoDialog.findViewById(android.R.id.message);
                assertEquals(context.getString(R.string.env_gms_freezer_dialog_body_guard_on), msg.getText().toString());
                Button neutral = act.activeEnvInfoDialog.getButton(DialogInterface.BUTTON_NEUTRAL);
                assertTrue("Neutral button should be hidden when freeze guard is already enabled",
                        neutral == null || neutral.getVisibility() != View.VISIBLE);
                act.activeEnvInfoDialog.dismiss();
            });
        } finally {
            if (activity != null) {
                activity.finish();
                in.waitForIdleSync();
            }
            GmsFreezeGuard.setEnabled(context, false);
            GmsFreezeGuard.awaitWorkerIdleForTest();
            restoreSystemWhitelist(user, original);
        }
    }

    @Test public void gmsGuardCardDoesNotClipOrEllipsizeOnCompactLargeFontScreen() {
        Configuration compactConfig = new Configuration(context.getResources().getConfiguration());
        compactConfig.screenWidthDp = 320;
        compactConfig.smallestScreenWidthDp = 320;
        compactConfig.fontScale = 1.3f;
        Context compactContext = context.createConfigurationContext(compactConfig);
        compactContext.setTheme(R.style.AppTheme);

        View root = LayoutInflater.from(compactContext).inflate(R.layout.tab_settings, null);
        View card = root.findViewById(R.id.gmsGuardCard);
        TextView title = root.findViewById(R.id.gmsGuardTitle);
        TextView status = root.findViewById(R.id.gmsGuardStatusText);
        View divider = root.findViewById(R.id.gmsGuardDivider);
        View prereq = root.findViewById(R.id.gmsGuardPrereqContainer);
        TextView autoStatus = root.findViewById(R.id.gmsGuardAutostartStatus);
        TextView batteryStatus = root.findViewById(R.id.gmsGuardBatteryStatus);
        TextView shizukuStatus = root.findViewById(R.id.gmsGuardShizukuStatus);
        View actionsRow = root.findViewById(R.id.gmsGuardActionsRow);
        Button repairBtn = root.findViewById(R.id.gmsGuardRepairBtn);
        Button autoBtn = root.findViewById(R.id.gmsGuardAutostartBtn);
        Button batteryBtn = root.findViewById(R.id.gmsGuardBatteryBtn);
        Button shizukuBtn = root.findViewById(R.id.gmsGuardShizukuBtn);

        status.setText(compactContext.getString(R.string.gms_guard_active_prereq_risk) + "\n"
                + compactContext.getString(R.string.gms_guard_restore_stats, 12, "12/09 01:51"));
        divider.setVisibility(View.VISIBLE);
        prereq.setVisibility(View.VISIBLE);
        autoStatus.setText(R.string.gms_guard_prereq_autostart_off);
        batteryStatus.setText(R.string.gms_guard_prereq_battery_not_exempt);
        shizukuStatus.setText(R.string.gms_guard_prereq_shizuku_not_running);
        actionsRow.setVisibility(View.VISIBLE);
        repairBtn.setVisibility(View.VISIBLE);
        autoBtn.setVisibility(View.VISIBLE);
        batteryBtn.setVisibility(View.VISIBLE);
        shizukuBtn.setVisibility(View.VISIBLE);

        int widthPx = Math.round(320 * compactContext.getResources().getDisplayMetrics().density);
        root.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());

        assertTrue(card.getMeasuredWidth() <= widthPx);
        for (TextView tv : new TextView[]{
                title, status, autoStatus, batteryStatus, shizukuStatus,
                repairBtn, autoBtn, batteryBtn, shizukuBtn}) {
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

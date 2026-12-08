package com.vigil.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Optional, zero-foreground-service HyperOS GMS freeze guard coordinator.
 *
 * <p>Disabled by default (opt-in). When enabled on HyperOS/MIUI, it registers a non-persistent
 * {@link JobScheduler} {@code TriggerContentUri} observer on {@code Settings.System.MILLET_NO_RESTRICT_APP}
 * and restores only {@code com.google.android.gms} through a short-lived Shizuku helper call
 * whenever HyperOS PowerKeeper overwrites the list.
 */
final class GmsFreezeGuard {
    static final int JOB_ID_CONTENT_TRIGGER = 4101;
    static final int JOB_ID_RETRY_BACKOFF = 4102;
    static final int HELPER_RESULT_ALREADY_PRESENT = 0;
    static final int HELPER_RESULT_APPLIED = 1;

    // Settle delay aligns with AOSP JobStatus's 500 ms TriggerContentUri minimum so burst writes settle first.
    static final long TRIGGER_UPDATE_DELAY_MS = 500L;
    static final long TRIGGER_MAX_DELAY_MS = 1_500L;
    static final long BINDER_WAIT_TIMEOUT_MS = 2_500L;
    static final long HELPER_BIND_TIMEOUT_MS = 5_000L;
    static final long MIN_WRITE_INTERVAL_MS = 1_500L;
    static final long STORM_WINDOW_MS = 60_000L;
    static final int MAX_FAST_WRITES_PER_WINDOW = 4;
    static final long[] BACKOFF_DELAYS_MS = { 5_000L, 15_000L, 60_000L, 300_000L };

    static final String EXTRA_DEBUG_SIMULATE_HYPEROS = "debug_simulate_hyperos";

    enum Outcome {
        NONE,
        ALREADY_LISTED,
        RESTORED,
        SHIZUKU_UNAVAILABLE,
        SHIZUKU_UNAUTHORIZED,
        GMS_UNAVAILABLE,
        BACKOFF_DEFERRED,
        WRITE_FAILED;

        static Outcome fromName(String raw) {
            if (raw == null || raw.isEmpty()) return NONE;
            try {
                return Outcome.valueOf(raw);
            } catch (IllegalArgumentException ignored) {
                return NONE;
            }
        }
    }

    record BackoffDecision(
            boolean allowNow,
            long delayMs,
            int nextWindowCount,
            long nextWindowStartElapsedMs) { }

    interface RpcRunner {
        ShizukuBridge.GuardRpcStatus run(
                long binderWaitTimeoutMs,
                long bindTimeoutMs,
                BooleanSupplier stillActive,
                ShizukuBridge.WriteGate writeGate);
    }

    private static final class MainHolder {
        static final Handler INSTANCE = new Handler(Looper.getMainLooper());
    }

    private static final Object STATE_LOCK = new Object();
    private static final ExecutorService GUARD_WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "vigil-gms-guard");
        thread.setDaemon(true);
        return thread;
    });
    private static final CopyOnWriteArraySet<Runnable> LISTENERS = new CopyOnWriteArraySet<>();

    static volatile Boolean hyperOsOverrideForTest;
    static volatile Boolean gmsAvailableOverrideForTest;
    static volatile RpcRunner rpcRunnerForTest;
    private static volatile boolean debugSimulateHyperOs;
    private static volatile boolean repairInFlight;
    private static volatile long guardGeneration = 1L;
    private static long activeWriteGeneration;

    private GmsFreezeGuard() { }

    static void addListener(Runnable listener) {
        if (listener != null) LISTENERS.add(listener);
    }

    static void removeListener(Runnable listener) {
        if (listener != null) LISTENERS.remove(listener);
    }

    private static void notifyListeners() {
        MainHolder.INSTANCE.post(() -> {
            for (Runnable listener : LISTENERS) {
                listener.run();
            }
        });
    }

    static void setDebugSimulateHyperOs(boolean simulate) {
        if (BuildConfig.DEBUG) {
            debugSimulateHyperOs = simulate;
        }
    }

    static boolean isHyperOsDevice() {
        Boolean override = hyperOsOverrideForTest;
        if (override != null) return override;
        if (BuildConfig.DEBUG && debugSimulateHyperOs) return true;
        return HyperOsVersion.readCurrent() != null;
    }

    static boolean isGmsAvailable(Context context) {
        Boolean override = gmsAvailableOverrideForTest;
        if (override != null) return override;
        if (context == null) return false;
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(
                    SystemPushPolicy.GMS_PACKAGE, PackageManager.ApplicationInfoFlags.of(0));
            return info != null && info.enabled;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return false;
        }
    }

    static boolean isGmsListed(Context context) {
        return context != null && PackageList.containsPackage(SettingsGuard.read(context), SystemPushPolicy.GMS_PACKAGE);
    }

    static boolean isEnabled(Context context) {
        return context != null && DiagnosticPreferences.isGmsGuardEnabled(context);
    }

    static boolean isRepairInFlight() {
        return repairInFlight;
    }

    static boolean isBackoffActive(Context context, long nowElapsedMs) {
        if (context == null) return false;
        long until = DiagnosticPreferences.gmsGuardBackoffUntilElapsed(context);
        long lastWrite = DiagnosticPreferences.gmsGuardLastWriteElapsed(context);
        long windowStart = DiagnosticPreferences.gmsGuardWindowStartElapsed(context);
        if (until <= 0L) return false;
        // Ignore stale monotonic timestamps from a previous boot session.
        if ((lastWrite > 0L && nowElapsedMs < lastWrite)
                || (windowStart > 0L && nowElapsedMs < windowStart)
                || until - nowElapsedMs > BACKOFF_DELAYS_MS[BACKOFF_DELAYS_MS.length - 1] + STORM_WINDOW_MS) {
            return false;
        }
        return nowElapsedMs < until;
    }

    static Outcome lastOutcome(Context context) {
        if (context == null) return Outcome.NONE;
        return Outcome.fromName(DiagnosticPreferences.gmsGuardLastOutcome(context));
    }

    static boolean isActivelyProtecting(Context context, String whitelistRaw) {
        return context != null
                && isHyperOsDevice()
                && isEnabled(context)
                && PackageList.containsPackage(whitelistRaw, SystemPushPolicy.GMS_PACKAGE);
    }

    static long currentGeneration() {
        synchronized (STATE_LOCK) {
            return guardGeneration;
        }
    }

    private static boolean isGenerationActive(Context app, long expectedGen) {
        synchronized (STATE_LOCK) {
            return guardGeneration == expectedGen && isEnabled(app) && isHyperOsDevice();
        }
    }

    static void setEnabled(Context context, boolean enabled) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        long activeGen;
        boolean disabled;
        synchronized (STATE_LOCK) {
            guardGeneration++;
            activeGen = guardGeneration;
            if (!enabled || !isHyperOsDevice()) {
                disableAndCleanupLocked(app);
                disabled = true;
            } else {
                DiagnosticPreferences.setGmsGuardEnabled(app, true);
                DiagnosticPreferences.resetGmsGuardRateLimit(app);
                setBootReceiverEnabled(app, true);
                ensureTriggerJobScheduledLocked(app);
                disabled = false;
            }
        }
        if (disabled) {
            // Signal wakeups strictly outside STATE_LOCK to prevent lock-order inversion with BINDER_WAIT_LOCK.
            ShizukuBridge.signalGuardWakeup();
            if (Looper.myLooper() != Looper.getMainLooper()) {
                awaitActiveWriteFinished(5_000L);
            }
            notifyListeners();
            return;
        }
        notifyListeners();
        submitCheck(app, activeGen, true, BINDER_WAIT_TIMEOUT_MS, false, null, null, null);
    }

    private static void awaitActiveWriteFinished(long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        boolean interrupted = false;
        synchronized (STATE_LOCK) {
            while (activeWriteGeneration != 0L) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0L) break;
                try {
                    STATE_LOCK.wait(remaining);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static void disableAndCleanupLocked(Context app) {
        DiagnosticPreferences.setGmsGuardEnabled(app, false);
        DiagnosticPreferences.resetGmsGuardRateLimit(app);
        DiagnosticPreferences.setGmsGuardLastOutcome(app, null);
        cancelAllJobs(app);
        setBootReceiverEnabled(app, false);
    }

    static void requestImmediateRepair(Context context) {
        requestImmediateRepair(context, null);
    }

    static void requestImmediateRepair(Context context, Consumer<Outcome> onOutcome) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        long activeGen;
        synchronized (STATE_LOCK) {
            if (!isEnabled(app) || !isHyperOsDevice()) return;
            activeGen = guardGeneration;
            DiagnosticPreferences.resetGmsGuardRateLimit(app);
            cancelBackoffJob(app);
            ensureTriggerJobScheduledLocked(app);
        }
        submitCheck(app, activeGen, true, BINDER_WAIT_TIMEOUT_MS, false, null, null, outcome -> {
            if (onOutcome != null && isGenerationActive(app, activeGen)) {
                MainHolder.INSTANCE.post(() -> onOutcome.accept(outcome));
            }
        });
    }

    static void onProcessActive(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        long activeGen;
        boolean disabled = false;
        synchronized (STATE_LOCK) {
            if (!isEnabled(app)) return;
            if (!isHyperOsDevice()) {
                guardGeneration++;
                disableAndCleanupLocked(app);
                disabled = true;
                activeGen = guardGeneration;
            } else {
                activeGen = guardGeneration;
                setBootReceiverEnabled(app, true);
                ensureTriggerJobScheduledLocked(app);
            }
        }
        if (disabled) {
            ShizukuBridge.signalGuardWakeup();
            notifyListeners();
            return;
        }
        if (!isGmsListed(app) && ShizukuBridge.isAuthorized()
                && !isBackoffActive(app, SystemClock.elapsedRealtime())) {
            submitCheck(app, activeGen, false, BINDER_WAIT_TIMEOUT_MS, false, null, null, null);
        }
    }

    static void onShizukuBinderReceived(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        long activeGen;
        synchronized (STATE_LOCK) {
            if (!isEnabled(app) || !isHyperOsDevice()) return;
            activeGen = guardGeneration;
            ensureTriggerJobScheduledLocked(app);
        }
        if (!isGmsListed(app) && ShizukuBridge.isAuthorized()
                && !isBackoffActive(app, SystemClock.elapsedRealtime())) {
            submitCheck(app, activeGen, false, BINDER_WAIT_TIMEOUT_MS, false, null, null, null);
        }
    }

    static boolean ensureTriggerJobScheduled(Context context) {
        if (context == null) return false;
        synchronized (STATE_LOCK) {
            return ensureTriggerJobScheduledLocked(context.getApplicationContext());
        }
    }

    private static boolean ensureTriggerJobScheduledLocked(Context app) {
        if (!isEnabled(app) || !isHyperOsDevice()) return false;
        JobScheduler scheduler = app.getSystemService(JobScheduler.class);
        if (scheduler == null) return false;
        if (scheduler.getPendingJob(JOB_ID_CONTENT_TRIGGER) != null) {
            return true;
        }
        return scheduleTriggerJobInternal(app, scheduler);
    }

    static boolean forceRescheduleTriggerJob(Context context, long expectedGen) {
        if (context == null) return false;
        Context app = context.getApplicationContext();
        synchronized (STATE_LOCK) {
            if (guardGeneration != expectedGen || !isEnabled(app) || !isHyperOsDevice()) {
                return false;
            }
            JobScheduler scheduler = app.getSystemService(JobScheduler.class);
            if (scheduler == null) return false;
            return scheduleTriggerJobInternal(app, scheduler);
        }
    }

    private static boolean scheduleTriggerJobInternal(Context context, JobScheduler scheduler) {
        try {
            JobInfo info = new JobInfo.Builder(
                    JOB_ID_CONTENT_TRIGGER,
                    new ComponentName(context, GmsGuardJobService.class))
                    .addTriggerContentUri(new JobInfo.TriggerContentUri(
                            Settings.System.getUriFor(SettingsGuard.KEY), 0))
                    .setTriggerContentUpdateDelay(TRIGGER_UPDATE_DELAY_MS)
                    .setTriggerContentMaxDelay(TRIGGER_MAX_DELAY_MS)
                    .build();
            return scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS;
        } catch (RuntimeException e) {
            android.util.Log.w("FCMGuardMillet", "Failed to schedule TriggerContentUri job", e);
            return false;
        }
    }

    static void scheduleImmediateBootCheckJob(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        synchronized (STATE_LOCK) {
            if (!isEnabled(app) || !isHyperOsDevice()) return;
            JobScheduler scheduler = app.getSystemService(JobScheduler.class);
            if (scheduler == null) return;
            try {
                JobInfo info = new JobInfo.Builder(
                        JOB_ID_RETRY_BACKOFF,
                        new ComponentName(app, GmsGuardJobService.class))
                        .setMinimumLatency(0L)
                        .setOverrideDeadline(5_000L)
                        .build();
                scheduler.schedule(info);
            } catch (RuntimeException e) {
                android.util.Log.w("FCMGuardMillet", "Failed to schedule boot check job", e);
            }
        }
    }

    private static void scheduleBackoffJobLocked(Context app, long expectedGen, long delayMs) {
        if (guardGeneration != expectedGen || !isEnabled(app) || !isHyperOsDevice()) return;
        JobScheduler scheduler = app.getSystemService(JobScheduler.class);
        if (scheduler == null) return;
        long clamped = Math.max(MIN_WRITE_INTERVAL_MS, delayMs);
        try {
            JobInfo info = new JobInfo.Builder(
                    JOB_ID_RETRY_BACKOFF,
                    new ComponentName(app, GmsGuardJobService.class))
                    .setMinimumLatency(clamped)
                    .setOverrideDeadline(clamped + 2_000L)
                    .build();
            scheduler.schedule(info);
        } catch (RuntimeException e) {
            android.util.Log.w("FCMGuardMillet", "Failed to schedule backoff retry job", e);
        }
    }

    private static void scheduleBackoffJobPreservingExisting(Context app, long expectedGen, long fallbackDelayMs) {
        synchronized (STATE_LOCK) {
            scheduleBackoffJobPreservingExistingLocked(app, expectedGen, fallbackDelayMs);
        }
    }

    private static void scheduleBackoffJobPreservingExistingLocked(
            Context app, long expectedGen, long fallbackDelayMs) {
        if (guardGeneration != expectedGen || !isEnabled(app) || !isHyperOsDevice()) return;
        JobScheduler scheduler = app.getSystemService(JobScheduler.class);
        if (scheduler == null) return;
        long nowElapsed = SystemClock.elapsedRealtime();
        long delayMs = fallbackDelayMs;
        if (isBackoffActive(app, nowElapsed)) {
            long remainingBackoff = DiagnosticPreferences.gmsGuardBackoffUntilElapsed(app) - nowElapsed;
            if (scheduler.getPendingJob(JOB_ID_RETRY_BACKOFF) != null && remainingBackoff > fallbackDelayMs) {
                return;
            }
            delayMs = Math.max(fallbackDelayMs, remainingBackoff);
        }
        scheduleBackoffJobLocked(app, expectedGen, delayMs);
    }

    private static void cancelBackoffJob(Context context) {
        if (context == null) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler != null) {
            try { scheduler.cancel(JOB_ID_RETRY_BACKOFF); } catch (RuntimeException ignored) { }
        }
    }

    static void cancelAllJobs(Context context) {
        if (context == null) return;
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler != null) {
            try { scheduler.cancel(JOB_ID_CONTENT_TRIGGER); } catch (RuntimeException ignored) { }
            try { scheduler.cancel(JOB_ID_RETRY_BACKOFF); } catch (RuntimeException ignored) { }
        }
    }

    static void setBootReceiverEnabled(Context context, boolean enabled) {
        if (context == null) return;
        try {
            PackageManager pm = context.getPackageManager();
            if (pm == null) return;
            ComponentName receiver = new ComponentName(context, GmsGuardBootReceiver.class);
            int target = enabled
                    ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            if (pm.getComponentEnabledSetting(receiver) != target) {
                pm.setComponentEnabledSetting(receiver, target, PackageManager.DONT_KILL_APP);
            }
        } catch (RuntimeException ignored) { }
    }

    static void handleJobStart(
            GmsGuardJobService service,
            JobParameters params,
            long jobGeneration,
            AtomicBoolean stopped,
            Runnable onRelease) {
        Context app = service.getApplicationContext();
        boolean fromContentTrigger = params.getJobId() == JOB_ID_CONTENT_TRIGGER;
        AtomicBoolean finishedOnce = new AtomicBoolean(false);
        Runnable finishRunningJob = () -> {
            if (!finishedOnce.compareAndSet(false, true)) return;
            try {
                if (!stopped.get()) {
                    try {
                        service.jobFinished(params, false);
                    } catch (RuntimeException ignored) { }
                }
            } finally {
                if (onRelease != null) onRelease.run();
            }
        };
        submitCheck(app, jobGeneration, false, BINDER_WAIT_TIMEOUT_MS, fromContentTrigger, stopped,
                finishRunningJob, outcome -> finishRunningJob.run());
    }

    /**
     * Handles system job preemption. Ignores app-initiated cancellations/replacements,
     * preserves any existing longer backoff deadline when scheduling compensation checks,
     * and re-arms the content trigger after {@code onStopJob} finishes closing the stopped job.
     */
    static boolean handleJobStop(Context context, JobParameters params, long jobGeneration) {
        if (context == null || params == null) return false;
        return handleJobStop(context, params.getJobId(), params.getStopReason(), jobGeneration);
    }

    static boolean handleJobStop(Context context, int jobId, int stopReason, long jobGeneration) {
        if (context == null) return false;
        Context app = context.getApplicationContext();
        if (stopReason == JobParameters.STOP_REASON_CANCELLED_BY_APP) {
            return false;
        }
        ShizukuBridge.signalGuardWakeup();
        if (!isGenerationActive(app, jobGeneration)) {
            return false;
        }
        if (jobId == JOB_ID_CONTENT_TRIGGER) {
            if (!isGmsListed(app)) {
                scheduleBackoffJobPreservingExisting(app, jobGeneration, MIN_WRITE_INTERVAL_MS);
            }
            MainHolder.INSTANCE.post(() -> {
                if (!forceRescheduleTriggerJob(app, jobGeneration) && isGenerationActive(app, jobGeneration)) {
                    scheduleBackoffJobPreservingExisting(app, jobGeneration, MIN_WRITE_INTERVAL_MS);
                }
            });
            return false;
        }
        if (jobId == JOB_ID_RETRY_BACKOFF) {
            ensureTriggerJobScheduled(app);
            return !isGmsListed(app);
        }
        return false;
    }

    private static void submitCheck(
            Context app,
            long expectedGen,
            boolean manualImmediate,
            long binderWaitMs,
            boolean rescheduleTriggerAfterCheck,
            AtomicBoolean jobStopped,
            Runnable finishRunningJob,
            Consumer<Outcome> onComplete) {
        GUARD_WORKER.execute(() -> {
            Outcome outcome = Outcome.NONE;
            try {
                outcome = executeGuardCheck(
                        app, expectedGen, manualImmediate, binderWaitMs, rescheduleTriggerAfterCheck,
                        jobStopped, finishRunningJob);
            } catch (RuntimeException e) {
                android.util.Log.w("FCMGuardMillet", "Unexpected guard worker failure", e);
                if (finishRunningJob != null) {
                    finishRunningJob.run();
                }
                if (isGenerationActive(app, expectedGen)) {
                    if (rescheduleTriggerAfterCheck) {
                        if (!forceRescheduleTriggerJob(app, expectedGen)) {
                            scheduleBackoffJobPreservingExisting(app, expectedGen, MIN_WRITE_INTERVAL_MS);
                        }
                    } else {
                        ensureTriggerJobScheduled(app);
                    }
                }
            } finally {
                if (finishRunningJob != null) {
                    finishRunningJob.run();
                }
                if (onComplete != null) {
                    onComplete.accept(outcome);
                }
            }
        });
    }

    private static Outcome executeGuardCheck(
            Context app,
            long expectedGen,
            boolean manualImmediate,
            long binderWaitMs,
            boolean rescheduleTriggerAfterCheck,
            AtomicBoolean jobStopped,
            Runnable finishRunningJob) {
        BooleanSupplier stillActive = () -> isGenerationActive(app, expectedGen)
                && (jobStopped == null || !jobStopped.get());
        if (!stillActive.getAsBoolean()) {
            return Outcome.NONE;
        }
        if (!isGmsAvailable(app)) {
            boolean committed = false;
            synchronized (STATE_LOCK) {
                if (guardGeneration == expectedGen && isEnabled(app) && isHyperOsDevice()) {
                    DiagnosticPreferences.setGmsGuardLastOutcome(app, Outcome.GMS_UNAVAILABLE.name());
                    committed = true;
                }
            }
            if (!committed) return Outcome.NONE;
            finishAndRearmTrigger(app, expectedGen, rescheduleTriggerAfterCheck, finishRunningJob, false);
            notifyListeners();
            return Outcome.GMS_UNAVAILABLE;
        }

        // Step 1: Zero-privilege local fast check avoids unnecessary Shizuku binding and self-trigger loops.
        if (isGmsListed(app)) {
            boolean committed = false;
            synchronized (STATE_LOCK) {
                if (guardGeneration == expectedGen && isEnabled(app) && isHyperOsDevice()) {
                    cancelBackoffJob(app);
                    DiagnosticPreferences.setGmsGuardLastOutcome(app, Outcome.ALREADY_LISTED.name());
                    committed = true;
                }
            }
            if (!committed) return Outcome.NONE;
            finishAndRearmTrigger(app, expectedGen, rescheduleTriggerAfterCheck, finishRunningJob, true);
            PushRuntime.refresh(app);
            notifyListeners();
            return Outcome.ALREADY_LISTED;
        }

        if (!stillActive.getAsBoolean()) {
            return Outcome.NONE;
        }

        // Step 2 & 3: Evaluate rate limit and atomically pre-reserve write quota inside STATE_LOCK
        // so disable-and-reset cannot race with quota writes and failed writes still escalate backoff.
        long nowElapsed = SystemClock.elapsedRealtime();
        long prevLastElapsed;
        long prevWindowStartElapsed;
        int prevWindowWrites;
        long prevBackoffUntil;
        BackoffDecision decision;
        boolean deferredToBackoff = false;
        synchronized (STATE_LOCK) {
            if (guardGeneration != expectedGen || !isEnabled(app) || !isHyperOsDevice()
                    || (jobStopped != null && jobStopped.get())) {
                return Outcome.NONE;
            }
            prevLastElapsed = DiagnosticPreferences.gmsGuardLastWriteElapsed(app);
            prevWindowStartElapsed = DiagnosticPreferences.gmsGuardWindowStartElapsed(app);
            prevWindowWrites = DiagnosticPreferences.gmsGuardWindowWrites(app);
            prevBackoffUntil = DiagnosticPreferences.gmsGuardBackoffUntilElapsed(app);

            if (manualImmediate) {
                DiagnosticPreferences.resetGmsGuardRateLimit(app);
                prevLastElapsed = 0L;
                prevWindowStartElapsed = 0L;
                prevWindowWrites = 0;
                prevBackoffUntil = 0L;
                decision = new BackoffDecision(true, 0L, 1, nowElapsed);
            } else {
                decision = evaluateWriteRateLimit(
                        nowElapsed, prevLastElapsed, prevWindowStartElapsed, prevWindowWrites);
                if (!decision.allowNow()) {
                    DiagnosticPreferences.updateGmsGuardRateLimit(
                            app,
                            prevLastElapsed,
                            decision.nextWindowStartElapsedMs(),
                            decision.nextWindowCount(),
                            nowElapsed + decision.delayMs());
                    DiagnosticPreferences.setGmsGuardLastOutcome(app, Outcome.BACKOFF_DEFERRED.name());
                    scheduleBackoffJobLocked(app, expectedGen, decision.delayMs());
                    deferredToBackoff = true;
                }
            }
            if (!deferredToBackoff) {
                DiagnosticPreferences.updateGmsGuardRateLimit(
                        app,
                        nowElapsed,
                        decision.nextWindowStartElapsedMs(),
                        decision.nextWindowCount(),
                        0L);
            }
        }
        if (deferredToBackoff) {
            finishAndRearmTrigger(app, expectedGen, rescheduleTriggerAfterCheck, finishRunningJob, false);
            notifyListeners();
            return Outcome.BACKOFF_DEFERRED;
        }

        ShizukuBridge.WriteGate writeGate = new ShizukuBridge.WriteGate() {
            @Override public boolean tryEnter() {
                synchronized (STATE_LOCK) {
                    if (guardGeneration != expectedGen
                            || !isEnabled(app)
                            || !isHyperOsDevice()
                            || (jobStopped != null && jobStopped.get())) {
                        return false;
                    }
                    activeWriteGeneration = expectedGen;
                    return true;
                }
            }

            @Override public void exit() {
                synchronized (STATE_LOCK) {
                    if (activeWriteGeneration == expectedGen) {
                        activeWriteGeneration = 0L;
                        STATE_LOCK.notifyAll();
                    }
                }
            }
        };

        repairInFlight = true;
        notifyListeners();
        ShizukuBridge.GuardRpcStatus rpcStatus;
        try {
            RpcRunner runner = rpcRunnerForTest;
            rpcStatus = runner != null
                    ? runner.run(binderWaitMs, HELPER_BIND_TIMEOUT_MS, stillActive, writeGate)
                    : ShizukuBridge.runEnsureGmsUnrestricted(
                            binderWaitMs, HELPER_BIND_TIMEOUT_MS, stillActive, writeGate);
        } finally {
            repairInFlight = false;
        }

        Outcome finalOutcome;
        long completedElapsed = SystemClock.elapsedRealtime();
        boolean committed;
        synchronized (STATE_LOCK) {
            if (guardGeneration != expectedGen || !isEnabled(app) || !isHyperOsDevice()) {
                // Guard was disabled or cycled to a newer generation while this worker ran; commit nothing.
                committed = false;
                finalOutcome = Outcome.NONE;
            } else {
                committed = true;
                switch (rpcStatus) {
                    case APPLIED:
                        DiagnosticPreferences.updateGmsGuardRateLimit(
                                app,
                                completedElapsed,
                                decision.nextWindowStartElapsedMs(),
                                decision.nextWindowCount(),
                                0L);
                        DiagnosticPreferences.recordGmsGuardRestored(app, System.currentTimeMillis());
                        cancelBackoffJob(app);
                        finalOutcome = Outcome.RESTORED;
                        break;
                    case ALREADY_PRESENT:
                        DiagnosticPreferences.updateGmsGuardRateLimit(
                                app, prevLastElapsed, prevWindowStartElapsed, prevWindowWrites, prevBackoffUntil);
                        DiagnosticPreferences.setGmsGuardLastOutcome(app, Outcome.ALREADY_LISTED.name());
                        cancelBackoffJob(app);
                        finalOutcome = Outcome.ALREADY_LISTED;
                        break;
                    case SHIZUKU_UNAVAILABLE:
                        DiagnosticPreferences.updateGmsGuardRateLimit(
                                app, prevLastElapsed, prevWindowStartElapsed, prevWindowWrites, prevBackoffUntil);
                        DiagnosticPreferences.setGmsGuardLastOutcome(app, Outcome.SHIZUKU_UNAVAILABLE.name());
                        finalOutcome = Outcome.SHIZUKU_UNAVAILABLE;
                        break;
                    case SHIZUKU_UNAUTHORIZED:
                        DiagnosticPreferences.updateGmsGuardRateLimit(
                                app, prevLastElapsed, prevWindowStartElapsed, prevWindowWrites, prevBackoffUntil);
                        DiagnosticPreferences.setGmsGuardLastOutcome(app, Outcome.SHIZUKU_UNAUTHORIZED.name());
                        finalOutcome = Outcome.SHIZUKU_UNAUTHORIZED;
                        break;
                    case CANCELLED:
                        DiagnosticPreferences.updateGmsGuardRateLimit(
                                app, prevLastElapsed, prevWindowStartElapsed, prevWindowWrites, prevBackoffUntil);
                        finalOutcome = Outcome.NONE;
                        break;
                    case FAILED:
                    default:
                        // Keep pre-reserved quota consumed so repeated post-write verification failures escalate backoff.
                        DiagnosticPreferences.setGmsGuardLastOutcome(app, Outcome.WRITE_FAILED.name());
                        finalOutcome = Outcome.WRITE_FAILED;
                        break;
                }
            }
        }
        if (!committed) {
            notifyListeners();
            return Outcome.NONE;
        }

        // Step 4: Finish the running TriggerContentUri job cleanly before re-arming 4101 so Android
        // does not fire a spurious onStopJob, then perform a gap-closing read-back check.
        finishAndRearmTrigger(
                app,
                expectedGen,
                rescheduleTriggerAfterCheck,
                finishRunningJob,
                rpcStatus == ShizukuBridge.GuardRpcStatus.APPLIED);

        PushRuntime.refresh(app);
        notifyListeners();
        return finalOutcome;
    }

    private static void finishAndRearmTrigger(
            Context app,
            long expectedGen,
            boolean forceReschedule,
            Runnable finishRunningJob,
            boolean checkGapAfterRearm) {
        if (forceReschedule && finishRunningJob != null) {
            finishRunningJob.run();
        }
        if (!isGenerationActive(app, expectedGen)) {
            return;
        }
        boolean rearmed = rearmTrigger(app, expectedGen, forceReschedule);
        if (!rearmed) {
            scheduleBackoffJobPreservingExisting(app, expectedGen, MIN_WRITE_INTERVAL_MS);
            return;
        }
        if (checkGapAfterRearm && isGenerationActive(app, expectedGen) && !isGmsListed(app)) {
            scheduleBackoffJobPreservingExisting(app, expectedGen, MIN_WRITE_INTERVAL_MS);
        }
    }

    private static boolean rearmTrigger(Context app, long expectedGen, boolean forceReschedule) {
        if (forceReschedule) {
            return forceRescheduleTriggerJob(app, expectedGen);
        }
        synchronized (STATE_LOCK) {
            if (guardGeneration != expectedGen || !isEnabled(app) || !isHyperOsDevice()) {
                return false;
            }
            return ensureTriggerJobScheduledLocked(app);
        }
    }

    /**
     * Pure rate-limit and exponential-backoff evaluation using monotonic uptime timestamps.
     *
     * <p>Always enforces {@link #MIN_WRITE_INTERVAL_MS} between consecutive writes (including across
     * window boundaries), allows up to {@link #MAX_FAST_WRITES_PER_WINDOW} fast writes per
     * {@link #STORM_WINDOW_MS}, then escalates delays across {@link #BACKOFF_DELAYS_MS}.
     * Resets cleanly after reboot when monotonic uptime restarts below persisted timestamps.
     */
    static BackoffDecision evaluateWriteRateLimit(
            long nowElapsedMs,
            long lastWriteElapsedMs,
            long windowStartElapsedMs,
            int windowWrites) {
        int safeWrites = Math.max(0, windowWrites);
        long safeLast = Math.max(0L, lastWriteElapsedMs);
        long safeWindowStart = Math.max(0L, windowStartElapsedMs);

        // Reboot or monotonic reset guard: never stall if uptime restarted below stored timestamps.
        if ((safeLast > 0L && nowElapsedMs < safeLast)
                || (safeWindowStart > 0L && nowElapsedMs < safeWindowStart)) {
            return new BackoffDecision(true, 0L, 1, nowElapsedMs);
        }

        if (safeWrites == 0 || safeWindowStart == 0L) {
            if (safeLast > 0L && nowElapsedMs - safeLast < MIN_WRITE_INTERVAL_MS) {
                return new BackoffDecision(false, MIN_WRITE_INTERVAL_MS - (nowElapsedMs - safeLast), 0, nowElapsedMs);
            }
            return new BackoffDecision(true, 0L, 1, nowElapsedMs);
        }

        long elapsedSinceLast = safeLast == 0L ? Long.MAX_VALUE : (nowElapsedMs - safeLast);

        if (safeWrites < MAX_FAST_WRITES_PER_WINDOW) {
            // Enforce minimum write spacing even across a 60s window boundary.
            if (elapsedSinceLast < MIN_WRITE_INTERVAL_MS) {
                return new BackoffDecision(
                        false, MIN_WRITE_INTERVAL_MS - elapsedSinceLast, safeWrites, safeWindowStart);
            }
            if (nowElapsedMs - safeWindowStart >= STORM_WINDOW_MS) {
                return new BackoffDecision(true, 0L, 1, nowElapsedMs);
            }
            return new BackoffDecision(true, 0L, safeWrites + 1, safeWindowStart);
        }

        long requiredDelay = backoffDelayForWrites(safeWrites);
        long quietResetThreshold = requiredDelay >= STORM_WINDOW_MS
                ? requiredDelay + STORM_WINDOW_MS
                : STORM_WINDOW_MS;
        if (elapsedSinceLast >= quietResetThreshold) {
            return new BackoffDecision(true, 0L, 1, nowElapsedMs);
        }
        if (elapsedSinceLast < requiredDelay) {
            return new BackoffDecision(false, requiredDelay - elapsedSinceLast, safeWrites, safeWindowStart);
        }
        return new BackoffDecision(true, 0L, safeWrites + 1, safeWindowStart);
    }

    private static long backoffDelayForWrites(int windowWrites) {
        int idx = Math.min(Math.max(0, windowWrites - MAX_FAST_WRITES_PER_WINDOW), BACKOFF_DELAYS_MS.length - 1);
        return BACKOFF_DELAYS_MS[idx];
    }

    static String formatEnvironmentGuardSummary(Context context) {
        if (context == null || !isHyperOsDevice()) return null;
        if (!isEnabled(context)) return "Off";
        boolean listed = isGmsListed(context);
        boolean shizukuReady = ShizukuBridge.isAuthorized();
        int count = DiagnosticPreferences.gmsGuardRestoreCount(context);
        return "On (" + (listed ? "GMS listed" : "GMS missing")
                + ", Shizuku " + (shizukuReady ? "ready" : "not ready")
                + ", restores=" + count + ")";
    }

    static void awaitWorkerIdleForTest() {
        try {
            GUARD_WORKER.submit(() -> { }).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("GmsFreezeGuard worker did not become idle in time", e);
        }
    }
}

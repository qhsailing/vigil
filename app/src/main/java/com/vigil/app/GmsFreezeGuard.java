package com.vigil.app;

import android.app.job.JobScheduler;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Zero-background HyperOS GMS unrestricted-list monitor and one-time Shizuku helper coordinator.
 *
 * <p>Reads {@code Settings.System.MILLET_NO_RESTRICT_APP} without privileges to show whether
 * {@code com.google.android.gms} is listed, and performs a single, user-confirmed Shizuku write
 * only when explicitly requested in Settings.
 */
final class GmsFreezeGuard {
    static final int LEGACY_JOB_ID_CONTENT_TRIGGER = 4101;
    static final int LEGACY_JOB_ID_RETRY_BACKOFF = 4102;
    static final int HELPER_RESULT_ALREADY_PRESENT = 0;
    static final int HELPER_RESULT_APPLIED = 1;
    static final long HELPER_BIND_TIMEOUT_MS = 5_000L;

    static final String EXTRA_DEBUG_SIMULATE_HYPEROS = "debug_simulate_hyperos";

    enum Outcome {
        ALREADY_LISTED,
        ALREADY_LISTED_CLEANUP_INCOMPLETE,
        RESTORED,
        RESTORED_CLEANUP_INCOMPLETE,
        LIST_UNAVAILABLE,
        SHIZUKU_UNAVAILABLE,
        SHIZUKU_UNAUTHORIZED,
        GMS_UNAVAILABLE,
        WRITE_FAILED,
        WRITE_FAILED_CLEANUP_INCOMPLETE
    }

    interface RpcRunner {
        ShizukuBridge.GuardRpcResult run(long bindTimeoutMs);
    }

    interface LegacyJobCanceller {
        void cancel(Context app, int jobId);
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
    static volatile Boolean gmsListedOverrideForTest;
    static volatile RpcRunner rpcRunnerForTest;
    static volatile LegacyJobCanceller legacyJobCancellerForTest;
    private static volatile boolean debugSimulateHyperOs;
    private static volatile boolean addingInFlight;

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
        return Boolean.TRUE.equals(readGmsAvailableState(context));
    }

    /**
     * Three-state read of Google Play services availability: {@code Boolean.TRUE} when installed
     * and enabled, {@code Boolean.FALSE} when missing or disabled, or {@code null} when package
     * inspection fails transiently (e.g. binder/runtime error) so callers never misreport disabled.
     */
    static Boolean readGmsAvailableState(Context context) {
        Boolean override = gmsAvailableOverrideForTest;
        if (override != null) return override;
        if (context == null) return null;
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(
                    SystemPushPolicy.GMS_PACKAGE, PackageManager.ApplicationInfoFlags.of(0));
            return info != null && info.enabled;
        } catch (PackageManager.NameNotFoundException ignored) {
            return Boolean.FALSE;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * Three-state read of {@code MILLET_NO_RESTRICT_APP}: {@code Boolean.TRUE} when GMS is listed,
     * {@code Boolean.FALSE} when the setting is readable and omits GMS, or {@code null} when the
     * setting is absent on this ROM or cannot be read.
     */
    static Boolean readGmsListed(Context context) {
        Boolean override = gmsListedOverrideForTest;
        if (override != null) return override;
        if (context == null) return null;
        String raw = SettingsGuard.read(context);
        if (raw == null) return null;
        return PackageList.containsPackage(raw, SystemPushPolicy.GMS_PACKAGE);
    }

    static boolean isAddingInFlight() {
        return addingInFlight;
    }

    /**
     * Cleans up legacy preview auto-guard jobs and preferences once on upgrade.
     * Cancels both legacy jobs before deleting the marker preferences so any cancellation failure
     * retries cleanly on the next startup. No-ops with zero disk writes or JobScheduler calls when
     * no legacy keys are present.
     */
    static void cleanupLegacyState(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (!DiagnosticPreferences.hasLegacyGmsGuardPrefs(app)) {
            return;
        }
        LegacyJobCanceller canceller = legacyJobCancellerForTest;
        if (canceller != null) {
            try {
                canceller.cancel(app, LEGACY_JOB_ID_CONTENT_TRIGGER);
                canceller.cancel(app, LEGACY_JOB_ID_RETRY_BACKOFF);
            } catch (RuntimeException e) {
                android.util.Log.w("FCMGuardMillet", "Legacy job cleanup failed; will retry on next launch", e);
                return;
            }
        } else {
            JobScheduler scheduler = app.getSystemService(JobScheduler.class);
            if (scheduler == null) {
                return;
            }
            try {
                scheduler.cancel(LEGACY_JOB_ID_CONTENT_TRIGGER);
                scheduler.cancel(LEGACY_JOB_ID_RETRY_BACKOFF);
            } catch (RuntimeException e) {
                android.util.Log.w("FCMGuardMillet", "Legacy job cleanup failed; will retry on next launch", e);
                return;
            }
        }
        DiagnosticPreferences.clearLegacyGmsGuardPrefs(app);
    }

    /**
     * Runs a one-time Shizuku write to append {@code com.google.android.gms} into
     * {@code MILLET_NO_RESTRICT_APP} after explicit user confirmation.
     *
     * @return non-zero guard permission request ID if waiting on Shizuku's permission prompt;
     *         {@code 0L} if started directly or completed immediately.
     */
    static long startConfirmedOneTimeAdd(Context context, Consumer<Outcome> onOutcome) {
        if (context == null || !isHyperOsDevice()) return 0L;
        Context app = context.getApplicationContext();
        if (!isGmsAvailable(app)) {
            deliverOutcome(onOutcome, Outcome.GMS_UNAVAILABLE);
            return 0L;
        }
        Boolean listed = readGmsListed(app);
        if (listed == null) {
            deliverOutcome(onOutcome, Outcome.LIST_UNAVAILABLE);
            return 0L;
        }
        if (Boolean.TRUE.equals(listed)) {
            deliverOutcome(onOutcome, Outcome.ALREADY_LISTED);
            return 0L;
        }
        if (!ShizukuBridge.isRunning()) {
            deliverOutcome(onOutcome, Outcome.SHIZUKU_UNAVAILABLE);
            return 0L;
        }
        if (!ShizukuBridge.isAuthorized()) {
            long requestId = ShizukuBridge.requestGuardPermission(grantResult -> {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    addGmsOnce(app, onOutcome);
                } else {
                    deliverOutcome(onOutcome, Outcome.SHIZUKU_UNAUTHORIZED);
                }
            });
            if (requestId == 0L) {
                deliverOutcome(onOutcome, Outcome.SHIZUKU_UNAVAILABLE);
            }
            return requestId;
        }
        addGmsOnce(app, onOutcome);
        return 0L;
    }

    private static void addGmsOnce(Context app, Consumer<Outcome> onOutcome) {
        synchronized (STATE_LOCK) {
            if (addingInFlight) return;
            addingInFlight = true;
        }
        notifyListeners();
        GUARD_WORKER.execute(() -> {
            Outcome outcome = Outcome.WRITE_FAILED;
            try {
                if (!isGmsAvailable(app)) {
                    outcome = Outcome.GMS_UNAVAILABLE;
                } else {
                    Boolean listed = readGmsListed(app);
                    if (listed == null) {
                        outcome = Outcome.LIST_UNAVAILABLE;
                    } else if (Boolean.TRUE.equals(listed)) {
                        outcome = Outcome.ALREADY_LISTED;
                    } else {
                        RpcRunner runner = rpcRunnerForTest;
                        ShizukuBridge.GuardRpcResult rpcResult = runner != null
                                ? runner.run(HELPER_BIND_TIMEOUT_MS)
                                : ShizukuBridge.runEnsureGmsUnrestricted(HELPER_BIND_TIMEOUT_MS);
                        outcome = mapRpcResult(rpcResult);
                    }
                }
            } catch (RuntimeException e) {
                android.util.Log.w("FCMGuardMillet", "Unexpected one-time GMS unrestricted-list failure", e);
                outcome = Outcome.WRITE_FAILED;
            } finally {
                synchronized (STATE_LOCK) {
                    addingInFlight = false;
                }
                PushRuntime.refresh(app);
                notifyListeners();
                deliverOutcome(onOutcome, outcome);
            }
        });
    }

    private static Outcome mapRpcResult(ShizukuBridge.GuardRpcResult result) {
        if (result == null || result.status == null) return Outcome.WRITE_FAILED;
        switch (result.status) {
            case APPLIED:
                return result.cleanupIncomplete ? Outcome.RESTORED_CLEANUP_INCOMPLETE : Outcome.RESTORED;
            case ALREADY_PRESENT:
                return result.cleanupIncomplete ? Outcome.ALREADY_LISTED_CLEANUP_INCOMPLETE : Outcome.ALREADY_LISTED;
            case SHIZUKU_UNAVAILABLE:
                return Outcome.SHIZUKU_UNAVAILABLE;
            case SHIZUKU_UNAUTHORIZED:
                return Outcome.SHIZUKU_UNAUTHORIZED;
            case FAILED:
            default:
                return result.cleanupIncomplete ? Outcome.WRITE_FAILED_CLEANUP_INCOMPLETE : Outcome.WRITE_FAILED;
        }
    }

    private static void deliverOutcome(Consumer<Outcome> onOutcome, Outcome outcome) {
        if (onOutcome == null || outcome == null) return;
        MainHolder.INSTANCE.post(() -> onOutcome.accept(outcome));
    }

    static String formatEnvironmentSummary(Context context) {
        if (context == null || !isHyperOsDevice()) return null;
        Boolean listed = readGmsListed(context);
        return listed == null ? "Unknown" : listed ? "Listed" : "Not listed";
    }

    static void awaitWorkerIdleForTest() {
        try {
            GUARD_WORKER.submit(() -> { }).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("GmsFreezeGuard worker did not become idle in time", e);
        }
    }
}

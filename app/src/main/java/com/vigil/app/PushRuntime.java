package com.vigil.app;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SyncStatusObserver;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Event-driven read-only snapshots. No foreground service, alarms or whitelist writes. */
final class PushRuntime {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService SETTINGS_WORKER = Executors.newSingleThreadExecutor();
    private static final ExecutorService DIAGNOSTICS_WORKER = Executors.newSingleThreadExecutor();
    private static final ExecutorService NETWORK_WORKER = Executors.newSingleThreadExecutor();
    private static final CopyOnWriteArraySet<Runnable> LISTENERS = new CopyOnWriteArraySet<>();
    private static final CopyOnWriteArraySet<Runnable> FOREGROUND_LISTENERS = new CopyOnWriteArraySet<>();
    private static final AtomicBoolean NOTIFICATION_PENDING = new AtomicBoolean();
    private static final Runnable NOTIFY_LISTENERS = () -> {
        NOTIFICATION_PENDING.set(false);
        for (Runnable listener : LISTENERS) listener.run();
    };
    private static boolean initialized, busy, pendingCheck, pendingRecovery, refreshing;
    private static boolean monitoringEnabled = true;
    private static boolean pendingNetworkProbe;
    private static boolean diagnosticsRunning;
    private static boolean diagnosticsPending;
    private static boolean pendingForegroundDiagnostics;
    private static Boolean pendingDiagnosticsGmsAvailable;
    private static Integer pendingDiagnosticsGmsUid;
    private static Integer latestPolicyGmsUid;
    private static long privilegedEpoch;
    private static long testResetGeneration;
    private static long activeProbeGeneration;
    private static int requestedPolicyRevision;
    private static int requestedProbeSequence;
    private static volatile int networkRevision;
    private static SettingsChangeMonitor observer;
    private static SettingsChangeMonitor lockedAppsObserver;
    private static ConnectivityManager.NetworkCallback callback;
    private static Object syncStatusObserver;
    private static SyncStatusObserver syncCallback;
    record AppPolicy(String whitelist, Set<String> lockedApps, boolean lockedAppsFromDump) {
        AppPolicy(String whitelist, Set<String> lockedApps) {
            this(whitelist, lockedApps, false);
        }

        AppPolicy withoutPrivilegedSignals() {
            return lockedAppsFromDump ? new AppPolicy(whitelist, null, false) : this;
        }
    }
    record PolicySnapshot(
            AppPolicy appPolicy,
            SystemPushPolicy systemPolicy,
            int revision,
            long greezerMeasuredElapsed,
            long greezerCacheGeneration) {
        static final PolicySnapshot INITIAL = new PolicySnapshot(
                new AppPolicy(null, null),
                new SystemPushPolicy(null, null, null),
                0,
                0L,
                -1L);

        PolicySnapshot(AppPolicy appPolicy, SystemPushPolicy systemPolicy, int revision) {
            this(appPolicy, systemPolicy, revision, 0L, -1L);
        }
    }
    record ProbeSnapshot(int sequence, int networkRevision, NetworkProbe.State state, long checkedAt) {
        static final ProbeSnapshot INITIAL = new ProbeSnapshot(0, 0, NetworkProbe.State.NOT_CHECKED, 0L);
    }
    record RefreshTicket(int policyRevision, int probeSequence, int enhancedSequence) { }
    interface ProbeRunner {
        NetworkProbe.State check(Context context);
    }
    static volatile PolicySnapshot policySnapshot = PolicySnapshot.INITIAL;
    static volatile ProbeSnapshot probeSnapshot = ProbeSnapshot.INITIAL;
    static volatile ProbeRunner probeRunnerForTest;
    static volatile String monitorError;

    static synchronized boolean isDiagnosticsBusy() {
        return refreshing || diagnosticsRunning || diagnosticsPending;
    }

    static int currentNetworkRevision() {
        return networkRevision;
    }
    static void add(Runnable listener) { LISTENERS.add(listener); }
    static void addForeground(Context context, Runnable listener) {
        LISTENERS.add(listener);
        FOREGROUND_LISTENERS.add(listener);
        boolean shouldProbe;
        boolean shouldRefreshDiagnostics = false;
        synchronized (PushRuntime.class) {
            shouldProbe = pendingNetworkProbe
                    || (monitoringEnabled && !busy
                            && probeSnapshot.state() == NetworkProbe.State.NOT_CHECKED
                            && (callback == null || !NetworkProbe.online(context)));
            if (pendingNetworkProbe) pendingNetworkProbe = false;
            if (pendingForegroundDiagnostics) {
                pendingForegroundDiagnostics = false;
                shouldRefreshDiagnostics = true;
            }
        }
        if (shouldProbe) probeNetwork(context, false);
        if (shouldRefreshDiagnostics && DirectGmsAccess.isReady(context)) {
            refresh(context);
        }
    }
    static void remove(Runnable listener) {
        LISTENERS.remove(listener);
        FOREGROUND_LISTENERS.remove(listener);
    }
    static boolean hasForegroundListener() {
        return !FOREGROUND_LISTENERS.isEmpty();
    }
    private static void changed() {
        // Listeners read current snapshots, so changes queued together need only one dispatch.
        if (NOTIFICATION_PENDING.compareAndSet(false, true)) MAIN.post(NOTIFY_LISTENERS);
    }
    static void signal() { changed(); }

    static void clearPrivilegedPolicySignals() {
        boolean strippedSnapshot = false;
        synchronized (PushRuntime.class) {
            SettingsGuard.invalidateLockedAppsCache();
            SystemPushDiagnostics.invalidateCache();
            privilegedEpoch++;
            diagnosticsPending = false;
            pendingForegroundDiagnostics = false;
            pendingDiagnosticsGmsAvailable = null;
            pendingDiagnosticsGmsUid = null;
            PolicySnapshot current = policySnapshot;
            AppPolicy strippedApp = current.appPolicy().withoutPrivilegedSignals();
            SystemPushPolicy strippedPolicy = current.systemPolicy().withoutDiagnosticDumpSignals();
            if (!strippedApp.equals(current.appPolicy())
                    || !strippedPolicy.equals(current.systemPolicy())
                    || current.greezerMeasuredElapsed() != 0L
                    || current.greezerCacheGeneration() != -1L) {
                policySnapshot = new PolicySnapshot(strippedApp, strippedPolicy, current.revision(), 0L, -1L);
                strippedSnapshot = true;
            }
        }
        if (strippedSnapshot) {
            changed();
        }
    }

    static synchronized void start(Context context) {
        Context c = context.getApplicationContext();
        if (!initialized) {
            initialized = true;
            if (monitoringEnabled) {
                int userId = android.os.Process.myUid() / 100000;
                try {
                    observer = new SettingsChangeMonitor(c.getContentResolver(), MAIN);
                    observer.start(SettingsGuard.KEY, userId, () -> refresh(c));
                } catch (RuntimeException e) { monitorError = "settings"; }
                try {
                    lockedAppsObserver = new SettingsChangeMonitor(c.getContentResolver(), MAIN);
                    lockedAppsObserver.start(SettingsGuard.LOCKED_APPS_KEY, userId, () -> {
                        SettingsGuard.invalidateLockedAppsCache();
                        refresh(c);
                    });
                } catch (RuntimeException e) { monitorError = "settings"; }
                try {
                    callback = new ConnectivityManager.NetworkCallback() {
                        private String last;
                        private Network active;
                        @Override public void onCapabilitiesChanged(Network net, NetworkCapabilities caps) {
                          MAIN.post(() -> {
                            synchronized (PushRuntime.class) {
                              if (callback != this) return;
                              String now = net.toString() + ":" + caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                              if (now.equals(last)) return;
                              last = now; active = net;
                            }
                            applyNetworkCapabilitiesChanged(c, this);
                          });
                        }
                        @Override public void onLost(Network net) {
                          MAIN.post(() -> {
                            synchronized (PushRuntime.class) {
                              if (callback != this || active != null && !active.equals(net)) return;
                              active = null; last = null;
                            }
                            applyNetworkLost(c, this);
                          });
                        }
                    };
                    c.getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(callback);
                } catch (RuntimeException e) { monitorError = "network"; }
                try {
                    final SyncStatusObserver registeredSync = new SyncStatusObserver() {
                        @Override public void onStatusChanged(int which) {
                            MAIN.post(() -> {
                                synchronized (PushRuntime.class) {
                                    if (syncCallback != this) return;
                                    refresh(c);
                                }
                            });
                        }
                    };
                    syncCallback = registeredSync;
                    syncStatusObserver = ContentResolver.addStatusChangeListener(
                            ContentResolver.SYNC_OBSERVER_TYPE_SETTINGS, registeredSync);
                } catch (RuntimeException e) {
                    syncCallback = null;
                    syncStatusObserver = null;
                    monitorError = "sync";
                }
            }
        }
    }

    static synchronized int refresh(Context context) {
        int target = ++requestedPolicyRevision;
        if (refreshing) return target;
        refreshing = true;
        Context c = context.getApplicationContext();
        SETTINGS_WORKER.execute(() -> {
            while (true) {
                int rev;
                long startEpoch;
                synchronized (PushRuntime.class) {
                    rev = requestedPolicyRevision;
                    startEpoch = privilegedEpoch;
                }
                String whitelist = readWhitelist(c);
                SettingsGuard.LockedAppsRead lockedRead =
                        readLockedAppsWithSource(c, PushRuntime::hasForegroundListener);
                GmsPackageState gmsState = readGmsPackageState(c);
                Boolean gms = gmsState.available();
                Boolean gmsDoze = Boolean.TRUE.equals(gms) ? readGmsDoze(c) : null;
                Boolean autoSync = readAutoSync();

                boolean grantReady = DirectGmsAccess.isReady(c);
                if (!grantReady) {
                    clearPrivilegedPolicySignals();
                }

                boolean done;
                boolean scheduleDiag = false;
                synchronized (PushRuntime.class) {
                    boolean epochValid = privilegedEpoch == startEpoch;
                    boolean acceptPrivilegedLocked = grantReady && epochValid && lockedRead.fromPrivilegedDump();
                    Set<String> lockedApps = lockedRead.fromPrivilegedDump()
                            ? (acceptPrivilegedLocked ? lockedRead.packages() : null)
                            : lockedRead.packages();
                    boolean lockedFromDump = acceptPrivilegedLocked && lockedApps != null;

                    SystemPushPolicy previousPolicy = policySnapshot.systemPolicy();
                    Integer previousGmsUid = latestPolicyGmsUid;
                    boolean foregroundActive = !FOREGROUND_LISTENERS.isEmpty();

                    GreezerParser.Report freezer = null;
                    long freezerMeasuredElapsed = 0L;
                    long freezerCacheGeneration = -1L;
                    DeviceIdleParser.DeepDozeInfo deepDoze = null;
                    boolean needDiagnostics = false;

                    if (grantReady && epochValid) {
                        SystemPushDiagnostics.Peek cachedDiag =
                                SystemPushDiagnostics.peekFreshAuthorized(gmsState.uid());
                        boolean needGreezer = Boolean.TRUE.equals(gms)
                                && gmsState.uid() != null
                                && gmsState.uid() >= 0
                                && !cachedDiag.greezerFresh();
                        boolean needDeepDoze = !cachedDiag.deepDozeFresh();
                        needDiagnostics = needGreezer || needDeepDoze;

                        SystemPushPolicy.DiagnosticSignals resolved = previousPolicy.resolveSignalsForRefresh(
                                true,
                                foregroundActive,
                                gms,
                                previousGmsUid,
                                gmsState.uid(),
                                cachedDiag.gmsFreezer(),
                                cachedDiag.greezerFresh(),
                                cachedDiag.deepDoze(),
                                cachedDiag.deepDozeFresh());
                        freezer = resolved.gmsFreezer();
                        if (cachedDiag.greezerFresh() && freezer != null) {
                            freezerMeasuredElapsed = cachedDiag.greezerMeasuredElapsed();
                            freezerCacheGeneration = cachedDiag.generation();
                        }
                        deepDoze = resolved.deepDoze();
                    }

                    latestPolicyGmsUid = Boolean.TRUE.equals(gms) ? gmsState.uid() : null;
                    policySnapshot = new PolicySnapshot(
                            new AppPolicy(whitelist, lockedApps, lockedFromDump),
                            SystemPushPolicy.evaluate(gms, gmsDoze, autoSync, freezer, deepDoze),
                            rev,
                            freezerMeasuredElapsed,
                            freezerCacheGeneration);
                    done = rev == requestedPolicyRevision;
                    if (done) refreshing = false;

                    if (grantReady && epochValid && lockedRead.needsPrivilegedFallback()) {
                        pendingForegroundDiagnostics = true;
                    }
                    if (grantReady && epochValid && needDiagnostics) {
                        if (foregroundActive) {
                            queueDiagnosticsLocked(gms, gmsState.uid());
                            scheduleDiag = !diagnosticsRunning;
                            if (scheduleDiag) diagnosticsRunning = true;
                        } else {
                            pendingForegroundDiagnostics = true;
                        }
                    } else if (epochValid && !needDiagnostics && !lockedRead.needsPrivilegedFallback()) {
                        pendingForegroundDiagnostics = false;
                    }
                }
                if (grantReady && !DirectGmsAccess.isReady(c)) {
                    clearPrivilegedPolicySignals();
                }
                changed();
                if (scheduleDiag) {
                    startDiagnosticsWorker(c);
                }
                if (done) return;
            }
        });
        return target;
    }

    private static void queueDiagnosticsLocked(Boolean gmsAvailable, Integer gmsUid) {
        diagnosticsPending = true;
        pendingDiagnosticsGmsAvailable = gmsAvailable;
        pendingDiagnosticsGmsUid = gmsUid;
    }

    private static boolean reconcileDiagnosticsLocked(
            Boolean targetGmsAvailable, Integer uidToQuery, SystemPushDiagnostics.Peek peek) {
        PolicySnapshot current = policySnapshot;
        if (!Objects.equals(current.systemPolicy().gmsAvailable(), targetGmsAvailable)
                || !Objects.equals(latestPolicyGmsUid, uidToQuery)) {
            return false;
        }
        SystemPushPolicy reconciled = current.systemPolicy().withDiagnosticSignals(
                peek.greezerFresh() ? peek.gmsFreezer() : null,
                peek.deepDozeFresh() ? peek.deepDoze() : null);
        long nextMeasured = peek.greezerFresh() && reconciled.gmsFreezer() != null
                ? peek.greezerMeasuredElapsed()
                : 0L;
        long nextGen = peek.greezerFresh() && reconciled.gmsFreezer() != null
                ? peek.generation()
                : -1L;
        if (!reconciled.equals(current.systemPolicy())
                || current.greezerMeasuredElapsed() != nextMeasured
                || current.greezerCacheGeneration() != nextGen) {
            policySnapshot = new PolicySnapshot(
                    current.appPolicy(), reconciled, current.revision(), nextMeasured, nextGen);
            return true;
        }
        return false;
    }

    private static void startDiagnosticsWorker(Context c) {
        DIAGNOSTICS_WORKER.execute(() -> {
            boolean completedCleanly = false;
            boolean needsNotify = false;
            int coldForegroundRetries = 0;
            try {
                while (true) {
                    final long startEpoch;
                    final Boolean targetGmsAvailable;
                    final Integer targetGmsUid;
                    synchronized (PushRuntime.class) {
                        if (!diagnosticsPending) {
                            diagnosticsRunning = false;
                            completedCleanly = true;
                            if (hasForegroundListener() && !refreshing) {
                                needsNotify = true;
                            }
                            break;
                        }
                        diagnosticsPending = false;
                        startEpoch = privilegedEpoch;
                        targetGmsAvailable = pendingDiagnosticsGmsAvailable;
                        targetGmsUid = pendingDiagnosticsGmsUid;
                    }
                    if (needsNotify) {
                        needsNotify = false;
                        changed();
                    }

                    Integer uidToQuery = Boolean.TRUE.equals(targetGmsAvailable) ? targetGmsUid : null;

                    if (!DirectGmsAccess.isReady(c)) {
                        clearPrivilegedPolicySignals();
                        continue;
                    }
                    if (!hasForegroundListener()) {
                        boolean reconciled = false;
                        boolean resumedInForeground = false;
                        synchronized (PushRuntime.class) {
                            if (privilegedEpoch == startEpoch) {
                                if (!hasForegroundListener()) {
                                    pendingForegroundDiagnostics = true;
                                    if (!diagnosticsPending) {
                                        SystemPushDiagnostics.Peek peek =
                                                SystemPushDiagnostics.peekFreshAuthorized(uidToQuery);
                                        reconciled = reconcileDiagnosticsLocked(targetGmsAvailable, uidToQuery, peek);
                                    }
                                } else {
                                    resumedInForeground = true;
                                }
                            }
                        }
                        if (reconciled) needsNotify = true;
                        if (!resumedInForeground) continue;
                    }

                    SystemPushDiagnostics.Result diagResult = SystemPushDiagnostics.query(
                            c, uidToQuery, PushRuntime::hasForegroundListener);

                    boolean stillReady = DirectGmsAccess.isReady(c);
                    if (!stillReady) {
                        clearPrivilegedPolicySignals();
                        continue;
                    }
                    if (!diagResult.fresh()) {
                        boolean reconciled = false;
                        synchronized (PushRuntime.class) {
                            if (privilegedEpoch == startEpoch) {
                                if (!hasForegroundListener()) {
                                    pendingForegroundDiagnostics = true;
                                    if (!diagnosticsPending) {
                                        SystemPushDiagnostics.Peek peek =
                                                SystemPushDiagnostics.peekFreshAuthorized(uidToQuery);
                                        reconciled = reconcileDiagnosticsLocked(targetGmsAvailable, uidToQuery, peek);
                                    }
                                } else if (!diagnosticsPending) {
                                    SystemPushDiagnostics.Peek peek =
                                            SystemPushDiagnostics.peekFreshAuthorized(uidToQuery);
                                    boolean stillCold = !peek.deepDozeFresh()
                                            || (Boolean.TRUE.equals(targetGmsAvailable)
                                                    && uidToQuery != null && uidToQuery >= 0 && !peek.greezerFresh());
                                    if (stillCold
                                            && coldForegroundRetries < 1
                                            && !Thread.currentThread().isInterrupted()
                                            && Objects.equals(policySnapshot.systemPolicy().gmsAvailable(), targetGmsAvailable)
                                            && Objects.equals(latestPolicyGmsUid, uidToQuery)) {
                                        coldForegroundRetries++;
                                        queueDiagnosticsLocked(targetGmsAvailable, targetGmsUid);
                                    } else {
                                        reconciled = reconcileDiagnosticsLocked(targetGmsAvailable, uidToQuery, peek);
                                    }
                                }
                            }
                        }
                        if (reconciled) needsNotify = true;
                        continue;
                    }
                    coldForegroundRetries = 0;

                    final boolean[] updated = {false};
                    synchronized (PushRuntime.class) {
                        if (privilegedEpoch == startEpoch
                                && Objects.equals(policySnapshot.systemPolicy().gmsAvailable(), targetGmsAvailable)
                                && Objects.equals(latestPolicyGmsUid, uidToQuery)) {
                            SystemPushDiagnostics.runIfGenerationMatches(diagResult.generation(), () -> {
                                PolicySnapshot current = policySnapshot;
                                SystemPushPolicy merged = current.systemPolicy().withDiagnosticSignals(
                                        diagResult.gmsFreezer(), diagResult.deepDoze());
                                long nextMeasured = merged.gmsFreezer() != null
                                        ? diagResult.greezerMeasuredElapsed()
                                        : 0L;
                                long nextGen = merged.gmsFreezer() != null
                                        ? diagResult.generation()
                                        : -1L;
                                if (!merged.equals(current.systemPolicy())
                                        || current.greezerMeasuredElapsed() != nextMeasured
                                        || current.greezerCacheGeneration() != nextGen) {
                                    policySnapshot = new PolicySnapshot(
                                            current.appPolicy(), merged, current.revision(), nextMeasured, nextGen);
                                    updated[0] = true;
                                }
                            });
                        }
                    }
                    if (!DirectGmsAccess.isReady(c)) {
                        clearPrivilegedPolicySignals();
                        continue;
                    }
                    if (updated[0]) {
                        needsNotify = true;
                    }
                }
            } finally {
                if (!completedCleanly) {
                    boolean relaunch = false;
                    synchronized (PushRuntime.class) {
                        if (diagnosticsPending) {
                            relaunch = true;
                        } else {
                            diagnosticsRunning = false;
                            if (hasForegroundListener() && !refreshing) {
                                needsNotify = true;
                            }
                        }
                    }
                    if (relaunch) startDiagnosticsWorker(c);
                }
                if (needsNotify) {
                    changed();
                }
            }
        });
    }

    static void check(Context context, boolean requestRecovery) {
        checkWithTicket(context, requestRecovery);
    }

    static RefreshTicket checkWithTicket(Context context, boolean requestRecovery) {
        int policyRev;
        synchronized (PushRuntime.class) {
            SettingsGuard.invalidateLockedAppsCache();
            SystemPushDiagnostics.invalidateCache();
            policyRev = refresh(context);
        }
        int enhancedSeq = EnhancedRuntime.request(context, true);
        int probeSeq = probeNetwork(context, requestRecovery);
        return new RefreshTicket(policyRev, probeSeq, enhancedSeq);
    }

    private static synchronized int probeNetwork(Context context, boolean requestRecovery) {
        pendingNetworkProbe = false;
        int targetSeq = ++requestedProbeSequence;
        if (busy) {
            pendingCheck = true;
            pendingRecovery |= requestRecovery;
            return targetSeq;
        }
        busy = true;
        activeProbeGeneration = testResetGeneration;
        Context c = context.getApplicationContext();
        runProbeLoop(c, requestRecovery, targetSeq, activeProbeGeneration);
        changed();
        return targetSeq;
    }

    private static void runProbeLoop(Context c, boolean initialRecovery, int initialTargetSeq, long runGeneration) {
        NETWORK_WORKER.execute(() -> {
            boolean recovery = initialRecovery;
            int targetSeq = initialTargetSeq;
            boolean completedCleanly = false;
            try {
                while (true) {
                    final int revision;
                    final ProbeRunner runner;
                    synchronized (PushRuntime.class) {
                        if (runGeneration != testResetGeneration) {
                            if (activeProbeGeneration == runGeneration) busy = false;
                            completedCleanly = true;
                            return;
                        }
                        if (probeSnapshot.sequence() >= targetSeq
                                && probeSnapshot.networkRevision() == networkRevision
                                && probeSnapshot.state() == NetworkProbe.State.OFFLINE
                                && !pendingCheck) {
                            if (activeProbeGeneration == runGeneration) busy = false;
                            completedCleanly = true;
                            return;
                        }
                        revision = networkRevision;
                        runner = probeRunnerForTest;
                    }
                    if (recovery && Boolean.TRUE.equals(readGmsAvailable(c)) && NetworkProbe.online(c)
                            && DiagnosticPreferences.requestAllowed(c)) {
                        FcmReconnect.requestHeartbeat(c);
                        DiagnosticPreferences.prefs(c).edit().putLong("request_time", System.currentTimeMillis()).apply();
                    }
                    NetworkProbe.State measured = runner != null ? runner.check(c) : NetworkProbe.check(c);
                    long measuredAt = System.currentTimeMillis();

                    boolean again;
                    synchronized (PushRuntime.class) {
                        if (runGeneration != testResetGeneration) {
                            if (activeProbeGeneration == runGeneration) busy = false;
                            completedCleanly = true;
                            return;
                        }
                        // A result for an old network must never overwrite a newer loss/capability event
                        // or a ticket already settled as OFFLINE.
                        if (revision == networkRevision
                                && (targetSeq > probeSnapshot.sequence()
                                        || probeSnapshot.state() == NetworkProbe.State.NOT_CHECKED)) {
                            probeSnapshot = new ProbeSnapshot(targetSeq, revision, measured, measuredAt);
                        }
                        boolean networkChangedWhileProbing = revision != networkRevision
                                && !FOREGROUND_LISTENERS.isEmpty()
                                && probeSnapshot.state() != NetworkProbe.State.OFFLINE;
                        again = pendingCheck || networkChangedWhileProbing;
                        if (again) {
                            recovery = pendingRecovery;
                            targetSeq = requestedProbeSequence;
                            pendingCheck = false;
                            pendingRecovery = false;
                        } else {
                            if (probeSnapshot.sequence() < requestedProbeSequence
                                    && probeSnapshot.state() != NetworkProbe.State.NOT_CHECKED) {
                                probeSnapshot = new ProbeSnapshot(
                                        requestedProbeSequence,
                                        networkRevision,
                                        probeSnapshot.state(),
                                        probeSnapshot.checkedAt());
                            }
                            if (activeProbeGeneration == runGeneration) busy = false;
                            completedCleanly = true;
                        }
                    }
                    changed();
                    if (!again) return;
                }
            } finally {
                if (!completedCleanly) {
                    boolean notify = false;
                    synchronized (PushRuntime.class) {
                        if (runGeneration == testResetGeneration) {
                            if (probeSnapshot.sequence() < requestedProbeSequence
                                    || probeSnapshot.state() == NetworkProbe.State.NOT_CHECKED) {
                                probeSnapshot = new ProbeSnapshot(
                                        Math.max(probeSnapshot.sequence(), requestedProbeSequence),
                                        networkRevision,
                                        NetworkProbe.State.UNAVAILABLE,
                                        probeSnapshot.checkedAt());
                            }
                            if (activeProbeGeneration == runGeneration) busy = false;
                            pendingCheck = false;
                            pendingRecovery = false;
                            notify = true;
                        } else if (activeProbeGeneration == runGeneration) {
                            busy = false;
                        }
                    }
                    if (notify) changed();
                }
            }
        });
    }
    private static String readWhitelist(Context context) {
        try { return SettingsGuard.read(context); }
        catch (RuntimeException e) { return null; }
    }
    private static SettingsGuard.LockedAppsRead readLockedAppsWithSource(
            Context context, BooleanSupplier isForeground) {
        try { return SettingsGuard.readLockedAppsWithSource(context, isForeground); }
        catch (RuntimeException e) { return SettingsGuard.LockedAppsRead.EMPTY; }
    }
    private record GmsPackageState(Boolean available, Integer uid) { }
    private static GmsPackageState readGmsPackageState(Context context) {
        Boolean override = GmsFreezeGuard.gmsAvailableOverrideForTest;
        if (Boolean.FALSE.equals(override)) {
            return new GmsPackageState(Boolean.FALSE, null);
        }
        try {
            android.content.pm.ApplicationInfo info = context.getPackageManager().getApplicationInfo(
                    SystemPushPolicy.GMS_PACKAGE, PackageManager.ApplicationInfoFlags.of(0));
            if (Boolean.TRUE.equals(override)) {
                return new GmsPackageState(Boolean.TRUE, info.uid);
            }
            return info.enabled
                    ? new GmsPackageState(Boolean.TRUE, info.uid)
                    : new GmsPackageState(Boolean.FALSE, null);
        } catch (PackageManager.NameNotFoundException e) {
            if (Boolean.TRUE.equals(override)) {
                return new GmsPackageState(Boolean.TRUE, null);
            }
            return new GmsPackageState(Boolean.FALSE, null);
        } catch (RuntimeException e) {
            if (Boolean.TRUE.equals(override)) {
                return new GmsPackageState(Boolean.TRUE, null);
            }
            return new GmsPackageState(null, null);
        }
    }
    private static Boolean readGmsAvailable(Context context) {
        return readGmsPackageState(context).available();
    }
    static Boolean readGmsDoze(Context context) {
        if (!HyperOsSettings.isPackageInstalled(context, SystemPushPolicy.GMS_PACKAGE)) {
            return null;
        }
        try {
            PowerManager power = context.getSystemService(PowerManager.class);
            return power == null ? null : power.isIgnoringBatteryOptimizations(SystemPushPolicy.GMS_PACKAGE);
        } catch (RuntimeException e) {
            return null;
        }
    }
    private static Boolean readAutoSync() {
        try {
            return ContentResolver.getMasterSyncAutomatically();
        } catch (RuntimeException e) {
            return null;
        }
    }
    static synchronized boolean busy() { return busy; }
    static synchronized int requestedPolicyRevisionForTest() { return requestedPolicyRevision; }
    static synchronized boolean hasPendingNetworkProbeForTest() { return pendingNetworkProbe; }
    static synchronized void setProbeStateForTest(NetworkProbe.State state) {
        ProbeSnapshot current = probeSnapshot;
        probeSnapshot = new ProbeSnapshot(
                current.sequence(), networkRevision, state, current.checkedAt());
    }
    static void handleNetworkCapabilitiesChangedForTest(Context context) {
        applyNetworkCapabilitiesChanged(context, null);
    }
    static void handleNetworkLostForTest(Context context) {
        applyNetworkLost(context, null);
    }
    private static void applyNetworkCapabilitiesChanged(Context context, ConnectivityManager.NetworkCallback source) {
        Context c = context.getApplicationContext();
        boolean probeNow;
        synchronized (PushRuntime.class) {
            if (source != null && callback != source) return;
            int netRev = ++networkRevision;
            probeNow = !FOREGROUND_LISTENERS.isEmpty();
            pendingNetworkProbe = !probeNow;
            probeSnapshot = new ProbeSnapshot(
                    probeSnapshot.sequence(), netRev, NetworkProbe.State.NOT_CHECKED, 0L);
        }
        changed();
        EnhancedRuntime.invalidate(c);
        refresh(c);
        if (probeNow) probeNetwork(c, false);
    }
    private static void applyNetworkLost(Context context, ConnectivityManager.NetworkCallback source) {
        Context c = context.getApplicationContext();
        synchronized (PushRuntime.class) {
            if (source != null && callback != source) return;
            int netRev = ++networkRevision;
            pendingNetworkProbe = false;
            pendingCheck = false;
            pendingRecovery = false;
            long now = System.currentTimeMillis();
            int settledSeq = Math.max(probeSnapshot.sequence(), requestedProbeSequence);
            probeSnapshot = new ProbeSnapshot(settledSeq, netRev, NetworkProbe.State.OFFLINE, now);
        }
        EnhancedRuntime.invalidate(c);
        changed();
    }
    static void awaitProbeWorkerIdleForTest() {
        try {
            NETWORK_WORKER.submit(() -> { }).get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) { }
    }
    static synchronized void setMonitoringEnabledForTest(Context context, boolean enabled) {
        monitoringEnabled = enabled;
        configure(context);
    }
    static synchronized void resetMonitoringForTest(Context context) {
        testResetGeneration++;
        stopMonitors(context);
        monitoringEnabled = true;
        initialized = false;
        monitorError = null;
        pendingCheck = false;
        pendingRecovery = false;
        pendingNetworkProbe = false;
        probeRunnerForTest = null;
        EnhancedRuntime.resetForTest();
        clearPrivilegedPolicySignals();
    }
    private static void stopMonitors(Context context) {
        if (observer != null) { observer.stop(); observer = null; }
        if (lockedAppsObserver != null) { lockedAppsObserver.stop(); lockedAppsObserver = null; }
        if (callback != null) {
            try { context.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(callback); }
            catch (RuntimeException ignored) { }
            callback = null;
        }
        syncCallback = null;
        if (syncStatusObserver != null) {
            try { ContentResolver.removeStatusChangeListener(syncStatusObserver); }
            catch (RuntimeException ignored) { }
            syncStatusObserver = null;
        }
    }
    static synchronized void configure(Context context) {
        stopMonitors(context);
        initialized = false; monitorError = null; pendingNetworkProbe = false;
        clearPrivilegedPolicySignals();
        start(context);
        refresh(context);
    }
}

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

/** Event-driven read-only snapshots. No foreground service, alarms or whitelist writes. */
final class PushRuntime {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService SETTINGS_WORKER = Executors.newSingleThreadExecutor();
    private static final ExecutorService DIAGNOSTICS_WORKER = Executors.newSingleThreadExecutor();
    private static final ExecutorService NETWORK_WORKER = Executors.newSingleThreadExecutor();
    private static final CopyOnWriteArraySet<Runnable> LISTENERS = new CopyOnWriteArraySet<>();
    private static final CopyOnWriteArraySet<Runnable> FOREGROUND_LISTENERS = new CopyOnWriteArraySet<>();
    private static boolean initialized, busy, pendingCheck, pendingRecovery, refreshing;
    private static boolean monitoringEnabled = true;
    private static boolean pendingNetworkProbe;
    private static boolean diagnosticsRunning;
    private static boolean diagnosticsPending;
    private static boolean pendingForegroundDiagnostics;
    private static Boolean pendingDiagnosticsGmsAvailable;
    private static Integer pendingDiagnosticsGmsUid;
    private static boolean pendingDiagnosticsNeedProcWhitelist;
    private static long privilegedEpoch;
    private static int requestedPolicyRevision;
    private static volatile int networkRevision;
    private static SettingsChangeMonitor observer;
    private static SettingsChangeMonitor lockedAppsObserver;
    private static SettingsChangeMonitor powerProcWhitelistObserver;
    private static ConnectivityManager.NetworkCallback callback;
    private static Object syncStatusObserver;
    private static SyncStatusObserver syncCallback;
    record AppPolicy(String whitelist, Set<String> lockedApps) { }
    record PolicySnapshot(AppPolicy appPolicy, SystemPushPolicy systemPolicy, int revision) {
        static final PolicySnapshot INITIAL = new PolicySnapshot(
                new AppPolicy(null, null),
                new SystemPushPolicy(null, null, null, null),
                0);
    }
    static volatile PolicySnapshot policySnapshot = PolicySnapshot.INITIAL;
    static volatile String monitorError;
    static volatile NetworkProbe.State network = NetworkProbe.State.NOT_CHECKED;
    static volatile long checkedAt;
    static void add(Runnable listener) { LISTENERS.add(listener); }
    static void addForeground(Context context, Runnable listener) {
        LISTENERS.add(listener);
        FOREGROUND_LISTENERS.add(listener);
        boolean shouldProbe;
        boolean shouldRefreshDiagnostics = false;
        synchronized (PushRuntime.class) {
            shouldProbe = pendingNetworkProbe;
            if (shouldProbe) pendingNetworkProbe = false;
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
    private static void changed() { MAIN.post(() -> { for (Runnable listener : LISTENERS) listener.run(); }); }
    static void signal() { changed(); }

    static void clearPrivilegedPolicySignals() {
        SettingsGuard.invalidateLockedAppsCache();
        SettingsGuard.invalidatePowerProcWhitelistCache();
        SystemPushDiagnostics.invalidateCache();
        boolean strippedSnapshot = false;
        synchronized (PushRuntime.class) {
            privilegedEpoch++;
            diagnosticsPending = false;
            pendingForegroundDiagnostics = false;
            pendingDiagnosticsGmsAvailable = null;
            pendingDiagnosticsGmsUid = null;
            pendingDiagnosticsNeedProcWhitelist = false;
            PolicySnapshot current = policySnapshot;
            SystemPushPolicy strippedPolicy = current.systemPolicy().withoutDiagnosticDumpSignals();
            if (!strippedPolicy.equals(current.systemPolicy())) {
                policySnapshot = new PolicySnapshot(current.appPolicy(), strippedPolicy, current.revision());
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
                    powerProcWhitelistObserver = new SettingsChangeMonitor(c.getContentResolver(), MAIN);
                    powerProcWhitelistObserver.start(SettingsGuard.POWER_PROC_WHITELIST_KEY, userId, () -> {
                        SettingsGuard.invalidatePowerProcWhitelistCache();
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
                synchronized (PushRuntime.class) { rev = requestedPolicyRevision; }
                String whitelist = readWhitelist(c);
                Set<String> locked = readLockedApps(c);
                GmsPackageState gmsState = readGmsPackageState(c);
                Boolean gms = gmsState.available();
                Boolean gmsDoze = Boolean.TRUE.equals(gms) ? readGmsDoze(c) : null;
                SettingsGuard.ProcWhitelistRead directProc = Boolean.TRUE.equals(gms)
                        ? readPowerProcWhitelistDirect(c)
                        : SettingsGuard.ProcWhitelistRead.EMPTY;
                Boolean autoSync = readAutoSync();

                boolean grantReady = DirectGmsAccess.isReady(c);
                if (!grantReady) {
                    clearPrivilegedPolicySignals();
                }

                boolean done;
                boolean scheduleDiag = false;
                synchronized (PushRuntime.class) {
                    String rawProc = directProc.value();
                    boolean procFromDump = false;
                    boolean needPrivilegedProc = false;
                    GreezerParser.Report freezer = null;
                    DeviceIdleParser.DeepDozeInfo deepDoze = null;
                    boolean needDiagnostics = false;

                    if (grantReady) {
                        if (Boolean.TRUE.equals(gms) && directProc.directBlocked()) {
                            SettingsGuard.ProcWhitelistRead cachedProc =
                                    SettingsGuard.peekFreshPowerProcWhitelistAuthorized();
                            if (cachedProc != null) {
                                rawProc = cachedProc.value();
                                procFromDump = true;
                            } else {
                                needPrivilegedProc = true;
                            }
                        }
                        SystemPushDiagnostics.Peek cachedDiag =
                                SystemPushDiagnostics.peekFreshAuthorized(gmsState.uid());
                        freezer = cachedDiag.gmsFreezer();
                        deepDoze = cachedDiag.deepDoze();
                        boolean needGreezer = Boolean.TRUE.equals(gms)
                                && gmsState.uid() != null
                                && gmsState.uid() >= 0
                                && !cachedDiag.greezerFresh();
                        boolean needDeepDoze = !cachedDiag.deepDozeFresh();
                        needDiagnostics = needPrivilegedProc || needGreezer || needDeepDoze;
                    }

                    policySnapshot = new PolicySnapshot(
                            new AppPolicy(whitelist, locked),
                            SystemPushPolicy.evaluate(
                                    gms, whitelist, gmsDoze, autoSync,
                                    rawProc, procFromDump, freezer, deepDoze),
                            rev);
                    done = rev == requestedPolicyRevision;
                    if (done) refreshing = false;

                    if (grantReady && needDiagnostics) {
                        if (!FOREGROUND_LISTENERS.isEmpty()) {
                            queueDiagnosticsLocked(gms, gmsState.uid(), needPrivilegedProc);
                            scheduleDiag = !diagnosticsRunning;
                            if (scheduleDiag) diagnosticsRunning = true;
                        } else {
                            pendingForegroundDiagnostics = true;
                        }
                    } else if (!needDiagnostics) {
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

    private static void queueDiagnosticsLocked(Boolean gmsAvailable, Integer gmsUid, boolean needProcWhitelist) {
        diagnosticsPending = true;
        pendingDiagnosticsGmsAvailable = gmsAvailable;
        pendingDiagnosticsGmsUid = gmsUid;
        pendingDiagnosticsNeedProcWhitelist = Boolean.TRUE.equals(gmsAvailable)
                && (pendingDiagnosticsNeedProcWhitelist || needProcWhitelist);
    }

    private static void startDiagnosticsWorker(Context c) {
        DIAGNOSTICS_WORKER.execute(() -> {
            boolean completedCleanly = false;
            try {
                while (true) {
                    final long startEpoch;
                    final Boolean targetGmsAvailable;
                    final Integer targetGmsUid;
                    final boolean needProcWhitelist;
                    synchronized (PushRuntime.class) {
                        if (!diagnosticsPending) {
                            diagnosticsRunning = false;
                            completedCleanly = true;
                            return;
                        }
                        diagnosticsPending = false;
                        startEpoch = privilegedEpoch;
                        targetGmsAvailable = pendingDiagnosticsGmsAvailable;
                        targetGmsUid = pendingDiagnosticsGmsUid;
                        needProcWhitelist = pendingDiagnosticsNeedProcWhitelist;
                        pendingDiagnosticsNeedProcWhitelist = false;
                    }

                    if (!hasForegroundListener()) {
                        if (DirectGmsAccess.isReady(c)) {
                            synchronized (PushRuntime.class) {
                                if (privilegedEpoch == startEpoch) {
                                    pendingForegroundDiagnostics = true;
                                }
                            }
                        } else {
                            clearPrivilegedPolicySignals();
                        }
                        continue;
                    }
                    if (!DirectGmsAccess.isReady(c)) {
                        clearPrivilegedPolicySignals();
                        continue;
                    }

                    SettingsGuard.ProcWhitelistRead procRead = null;
                    if (needProcWhitelist && Boolean.TRUE.equals(targetGmsAvailable)) {
                        procRead = SettingsGuard.readPowerProcWhitelistPrivileged(c, PushRuntime::hasForegroundListener);
                    }

                    Integer uidToQuery = Boolean.TRUE.equals(targetGmsAvailable) ? targetGmsUid : null;
                    SystemPushDiagnostics.Result diagResult = SystemPushDiagnostics.query(
                            c, uidToQuery, PushRuntime::hasForegroundListener);

                    boolean stillReady = DirectGmsAccess.isReady(c);
                    if (!stillReady) {
                        clearPrivilegedPolicySignals();
                        continue;
                    }
                    if (procRead == null && !diagResult.fresh()) {
                        if (!hasForegroundListener()) {
                            synchronized (PushRuntime.class) {
                                if (privilegedEpoch == startEpoch) {
                                    pendingForegroundDiagnostics = true;
                                }
                            }
                        }
                        continue;
                    }

                    boolean updated = false;
                    synchronized (PushRuntime.class) {
                        if (privilegedEpoch == startEpoch
                                && Objects.equals(policySnapshot.systemPolicy().gmsAvailable(), targetGmsAvailable)) {
                            PolicySnapshot current = policySnapshot;
                            SystemPushPolicy.ProcWhitelistState procOverlay = procRead != null
                                    ? SystemPushPolicy.parseProcWhitelist(procRead.value())
                                    : null;
                            SystemPushPolicy merged = current.systemPolicy().withDiagnosticOverlays(
                                    procRead != null,
                                    procOverlay,
                                    diagResult.fresh(),
                                    diagResult.gmsFreezer(),
                                    diagResult.fresh(),
                                    diagResult.deepDoze());
                            if (!merged.equals(current.systemPolicy())) {
                                policySnapshot = new PolicySnapshot(
                                        current.appPolicy(), merged, current.revision());
                                updated = true;
                            }
                        }
                    }
                    if (!DirectGmsAccess.isReady(c)) {
                        clearPrivilegedPolicySignals();
                        continue;
                    }
                    if (updated) {
                        changed();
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
                        }
                    }
                    if (relaunch) startDiagnosticsWorker(c);
                }
            }
        });
    }

    static boolean check(Context context, boolean requestRecovery) {
        SettingsGuard.invalidateLockedAppsCache();
        SettingsGuard.invalidatePowerProcWhitelistCache();
        SystemPushDiagnostics.invalidateCache();
        EnhancedRuntime.request(context, true);
        refresh(context);
        return probeNetwork(context, requestRecovery);
    }
    private static synchronized boolean probeNetwork(Context context, boolean requestRecovery) {
        pendingNetworkProbe = false;
        if (busy) {
            pendingCheck = true;
            pendingRecovery |= requestRecovery;
            return false;
        }
        busy = true;
        Context c = context.getApplicationContext();
        int revision = networkRevision;
        NETWORK_WORKER.execute(() -> {
            try {
                if (requestRecovery && Boolean.TRUE.equals(readGmsAvailable(c)) && NetworkProbe.online(c) && DiagnosticPreferences.requestAllowed(c)) {
                    FcmReconnect.requestHeartbeat(c);
                    DiagnosticPreferences.prefs(c).edit().putLong("request_time", System.currentTimeMillis()).apply();
                }
                NetworkProbe.State measured = NetworkProbe.check(c);
                long measuredAt = System.currentTimeMillis();
                // A result for an old network must never overwrite a newer loss/capability event.
                MAIN.post(() -> {
                    if (revision == networkRevision) { network = measured; checkedAt = measuredAt; }
                });
            } finally {
                boolean again, recovery;
                synchronized (PushRuntime.class) {
                    busy = false; again = pendingCheck || revision != networkRevision; recovery = pendingRecovery;
                    pendingCheck = false; pendingRecovery = false;
                }
                changed();
                if (again) MAIN.post(() -> probeNetwork(c, recovery));
            }
        });
        changed(); return true;
    }
    private static String readWhitelist(Context context) {
        try { return SettingsGuard.read(context); }
        catch (RuntimeException e) { return null; }
    }
    private static Set<String> readLockedApps(Context context) {
        try { return SettingsGuard.readLockedApps(context); }
        catch (RuntimeException e) { return null; }
    }
    private static SettingsGuard.ProcWhitelistRead readPowerProcWhitelistDirect(Context context) {
        try { return SettingsGuard.readPowerProcWhitelistDirect(context); }
        catch (RuntimeException e) { return SettingsGuard.ProcWhitelistRead.EMPTY; }
    }
    private record GmsPackageState(Boolean available, Integer uid) { }
    private static GmsPackageState readGmsPackageState(Context context) {
        try {
            android.content.pm.ApplicationInfo info = context.getPackageManager().getApplicationInfo(
                    SystemPushPolicy.GMS_PACKAGE, PackageManager.ApplicationInfoFlags.of(0));
            return info.enabled
                    ? new GmsPackageState(Boolean.TRUE, info.uid)
                    : new GmsPackageState(Boolean.FALSE, null);
        } catch (PackageManager.NameNotFoundException e) {
            return new GmsPackageState(Boolean.FALSE, null);
        } catch (RuntimeException e) {
            return new GmsPackageState(null, null);
        }
    }
    private static Boolean readGmsAvailable(Context context) {
        return readGmsPackageState(context).available();
    }
    private static Boolean readGmsDoze(Context context) {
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
            networkRevision++;
            network = NetworkProbe.State.NOT_CHECKED;
            probeNow = !FOREGROUND_LISTENERS.isEmpty();
            pendingNetworkProbe = !probeNow;
        }
        EnhancedRuntime.invalidate(c);
        refresh(c);
        if (probeNow) probeNetwork(c, false);
    }
    private static void applyNetworkLost(Context context, ConnectivityManager.NetworkCallback source) {
        Context c = context.getApplicationContext();
        synchronized (PushRuntime.class) {
            if (source != null && callback != source) return;
            networkRevision++;
            pendingNetworkProbe = false;
            network = NetworkProbe.State.OFFLINE;
            checkedAt = System.currentTimeMillis();
        }
        EnhancedRuntime.invalidate(c);
        changed();
    }
    static synchronized void setMonitoringEnabledForTest(Context context, boolean enabled) {
        monitoringEnabled = enabled;
        configure(context);
    }
    static synchronized void resetMonitoringForTest(Context context) {
        stopMonitors(context);
        monitoringEnabled = true;
        initialized = false;
        monitorError = null;
        pendingNetworkProbe = false;
        clearPrivilegedPolicySignals();
    }
    private static void stopMonitors(Context context) {
        if (observer != null) { observer.stop(); observer = null; }
        if (lockedAppsObserver != null) { lockedAppsObserver.stop(); lockedAppsObserver = null; }
        if (powerProcWhitelistObserver != null) { powerProcWhitelistObserver.stop(); powerProcWhitelistObserver = null; }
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

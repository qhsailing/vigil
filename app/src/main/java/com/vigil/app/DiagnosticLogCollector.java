package com.vigil.app;

import android.app.AppOpsManager;
import android.app.NotificationManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.InstallSourceInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.os.Build;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import java.net.InetAddress;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Foreground-only, strictly read-only collector that gathers public Android API telemetry and
 * (when app-owned diagnostic grants are ready) bounded {@code dumpsys} snapshots into an immutable
 * {@link DiagnosticLogFormatter.DiagnosticLogReport}.
 */
final class DiagnosticLogCollector {
    static final long TOTAL_DUMP_BUDGET_MS = 6_000L;
    private static final int MAX_GCM_BYTES = 512 * 1024;
    private static final int MAX_MEDIUM_DUMP_BYTES = 2 * 1024 * 1024;
    private static final int MAX_LARGE_STREAM_BYTES = 8 * 1024 * 1024;
    private static final String GSF_PACKAGE = "com.google.android.gsf";
    private static final String HYPEROS_SYNC_WIFI_ONLY_KEY = "sync_on_wifi_only";

    interface DumpRunner {
        DiagnosticLogFormatter.SourceResult<GcmDiagnosticDumpParser.Report> dumpGcm(
                int userId, Set<String> watchedPackages, long nowWallMs, ZoneId zone,
                BoundedDumpProcess.CancelSignal cancel);

        DiagnosticLogFormatter.SourceResult<ConnectivityDumpParser.Report> dumpConnectivity(
                BoundedDumpProcess.CancelSignal cancel);

        DiagnosticLogFormatter.SourceResult<ContentSyncDumpParser.Report> dumpContent(
                int userId, Set<String> watchedPackages, BoundedDumpProcess.CancelSignal cancel);

        DiagnosticLogFormatter.SourceResult<NotificationDumpParser.Report> dumpNotification(
                int userId, Set<String> watchedPackages, BoundedDumpProcess.CancelSignal cancel);

        DiagnosticLogFormatter.SourceResult<NetPolicyDumpParser.Report> dumpNetPolicy(
                Set<Integer> targetUids, BoundedDumpProcess.CancelSignal cancel);

        DiagnosticLogFormatter.SourceResult<GreezerParser.MultiUidReport> dumpGreezer(
                Set<Integer> targetUids, long nowWallMs, ZoneId zone, boolean isHyperOs,
                BoundedDumpProcess.CancelSignal cancel);

        DiagnosticLogFormatter.SourceResult<DeviceIdleParser.DeepDozeInfo> dumpDeviceIdle(
                BoundedDumpProcess.CancelSignal cancel);
    }

    /** Optional test seams; always null in production. */
    static volatile DumpRunner dumpRunnerOverrideForTest;
    static volatile Boolean grantReadyOverrideForTest;
    static volatile java.util.function.Supplier<NetworkProbe.State> networkProbeOverrideForTest;

    private static final DumpRunner SYSTEM_DUMP_RUNNER = new DumpRunner() {
        @Override
        public DiagnosticLogFormatter.SourceResult<GcmDiagnosticDumpParser.Report> dumpGcm(
                int userId, Set<String> watchedPackages, long nowWallMs, ZoneId zone,
                BoundedDumpProcess.CancelSignal cancel) {
            return BoundedDumpProcess.run(
                    "vigil-log-gcm",
                    MAX_GCM_BYTES,
                    BoundedDumpProcess.DEFAULT_TIMEOUT_MS,
                    cancel,
                    reader -> new BoundedDumpProcess.ParsedOutput<>(
                            GcmDiagnosticDumpParser.parse(reader, userId, watchedPackages, nowWallMs, zone),
                            false),
                    "/system/bin/dumpsys", "-t", "3", "activity",
                    "--user", Integer.toString(userId), "service",
                    "com.google.android.gms/.gcm.GcmService");
        }

        @Override
        public DiagnosticLogFormatter.SourceResult<ConnectivityDumpParser.Report> dumpConnectivity(
                BoundedDumpProcess.CancelSignal cancel) {
            return BoundedDumpProcess.run(
                    "vigil-log-conn",
                    MAX_MEDIUM_DUMP_BYTES,
                    BoundedDumpProcess.DEFAULT_TIMEOUT_MS,
                    cancel,
                    reader -> {
                        ConnectivityDumpParser.ParseOutcome outcome =
                                ConnectivityDumpParser.parseWithBoundary(reader);
                        return outcome == null ? null
                                : new BoundedDumpProcess.ParsedOutput<>(outcome.report(), outcome.stoppedAtBoundary());
                    },
                    "/system/bin/dumpsys", "-t", "3", "connectivity");
        }

        @Override
        public DiagnosticLogFormatter.SourceResult<ContentSyncDumpParser.Report> dumpContent(
                int userId, Set<String> watchedPackages, BoundedDumpProcess.CancelSignal cancel) {
            return BoundedDumpProcess.run(
                    "vigil-log-content",
                    MAX_MEDIUM_DUMP_BYTES,
                    BoundedDumpProcess.DEFAULT_TIMEOUT_MS,
                    cancel,
                    reader -> {
                        ContentSyncDumpParser.ParseOutcome outcome =
                                ContentSyncDumpParser.parseWithBoundary(reader, userId, watchedPackages);
                        return outcome == null ? null
                                : new BoundedDumpProcess.ParsedOutput<>(outcome.report(), outcome.stoppedAtBoundary());
                    },
                    "/system/bin/dumpsys", "-t", "3", "content");
        }

        @Override
        public DiagnosticLogFormatter.SourceResult<NotificationDumpParser.Report> dumpNotification(
                int userId, Set<String> watchedPackages, BoundedDumpProcess.CancelSignal cancel) {
            return BoundedDumpProcess.run(
                    "vigil-log-notif",
                    MAX_LARGE_STREAM_BYTES,
                    BoundedDumpProcess.DEFAULT_TIMEOUT_MS,
                    cancel,
                    reader -> {
                        NotificationDumpParser.ParseOutcome outcome =
                                NotificationDumpParser.parseWithBoundary(reader, userId, watchedPackages);
                        return outcome == null ? null
                                : new BoundedDumpProcess.ParsedOutput<>(outcome.report(), outcome.stoppedAtBoundary());
                    },
                    "/system/bin/dumpsys", "-t", "3", "notification");
        }

        @Override
        public DiagnosticLogFormatter.SourceResult<NetPolicyDumpParser.Report> dumpNetPolicy(
                Set<Integer> targetUids, BoundedDumpProcess.CancelSignal cancel) {
            return BoundedDumpProcess.run(
                    "vigil-log-netpol",
                    MAX_MEDIUM_DUMP_BYTES,
                    BoundedDumpProcess.DEFAULT_TIMEOUT_MS,
                    cancel,
                    reader -> {
                        NetPolicyDumpParser.ParseOutcome outcome =
                                NetPolicyDumpParser.parseWithBoundary(reader, targetUids);
                        return outcome == null ? null
                                : new BoundedDumpProcess.ParsedOutput<>(outcome.report(), outcome.stoppedAtBoundary());
                    },
                    "/system/bin/dumpsys", "-t", "3", "netpolicy");
        }

        @Override
        public DiagnosticLogFormatter.SourceResult<GreezerParser.MultiUidReport> dumpGreezer(
                Set<Integer> targetUids, long nowWallMs, ZoneId zone, boolean isHyperOs,
                BoundedDumpProcess.CancelSignal cancel) {
            if (!isHyperOs) {
                return DiagnosticLogFormatter.SourceResult.of(
                        DiagnosticLogFormatter.SourceStatus.SERVICE_NOT_FOUND, null, 0L);
            }
            return BoundedDumpProcess.run(
                    "vigil-log-greezer",
                    MAX_LARGE_STREAM_BYTES,
                    BoundedDumpProcess.DEFAULT_TIMEOUT_MS,
                    cancel,
                    reader -> new BoundedDumpProcess.ParsedOutput<>(
                            GreezerParser.parseMultiUid(reader, targetUids, nowWallMs, zone), false),
                    "/system/bin/dumpsys", "-t", "3", "greezer");
        }

        @Override
        public DiagnosticLogFormatter.SourceResult<DeviceIdleParser.DeepDozeInfo> dumpDeviceIdle(
                BoundedDumpProcess.CancelSignal cancel) {
            return BoundedDumpProcess.run(
                    "vigil-log-doze",
                    MAX_MEDIUM_DUMP_BYTES,
                    BoundedDumpProcess.DEFAULT_TIMEOUT_MS,
                    cancel,
                    reader -> {
                        DeviceIdleParser.ParseOutcome outcome = DeviceIdleParser.parseWithBoundary(reader);
                        return outcome == null ? null
                                : new BoundedDumpProcess.ParsedOutput<>(outcome.info(), outcome.stoppedAtBoundary());
                    },
                    "/system/bin/dumpsys", "-t", "3", "deviceidle");
        }
    };

    record CollectionOutput(
            DiagnosticLogFormatter.DiagnosticLogReport report,
            String formattedText,
            boolean cancelled) { }

    private DiagnosticLogCollector() { }

    static CollectionOutput collect(Context context, BoundedDumpProcess.CancelSignal cancelSignal) {
        BoundedDumpProcess.CancelSignal cancel = cancelSignal != null
                ? cancelSignal : new BoundedDumpProcess.CancelSignal();
        long startMono = SystemClock.elapsedRealtime();
        long nowWallMs = System.currentTimeMillis();
        ZoneId zone = ZoneId.systemDefault();
        Context app = context.getApplicationContext();
        int userId = Process.myUid() / 100000;

        Boolean grantOverride = grantReadyOverrideForTest;
        boolean grantReady = grantOverride != null ? grantOverride : DirectGmsAccess.isReady(app);

        HyperOsVersion.Info romInfo = HyperOsVersion.readCurrent();
        AnalyticsRuntime.DeviceProfile profile = AnalyticsRuntime.resolveDeviceProfile();
        boolean isHyperOs = romInfo != null;

        DiagnosticLogFormatter.DeviceInfo deviceInfo = collectDeviceInfo(app, userId, romInfo, profile, grantReady);

        // Read HyperOS MILLET whitelist & locked apps once for both GMS and watched apps.
        String rawWhitelist = SettingsGuard.read(app);
        Set<String> whitelist = rawWhitelist != null ? PackageList.parse(rawWhitelist) : null;
        SettingsGuard.LockedAppsRead lockedRead = SettingsGuard.readLockedAppsWithSource(
                app, () -> !cancel.isCancelled());
        Set<String> lockedApps = lockedRead.packages();
        String lockedSource = lockedApps == null
                ? "unavailable"
                : (lockedRead.fromPrivilegedDump() ? "dumpsys_settings" : "settings_system");

        NetworkProbe.State mtalkProbe;
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) {
            return new CollectionOutput(null, "", true);
        }
        java.util.function.Supplier<NetworkProbe.State> probeOverride = networkProbeOverrideForTest;
        mtalkProbe = probeOverride != null ? probeOverride.get() : NetworkProbe.check(app);
        if (cancel.isCancelled() || Thread.currentThread().isInterrupted()) {
            return new CollectionOutput(null, "", true);
        }
        DiagnosticLogFormatter.GmsInfo gmsInfo = collectGmsInfo(app, whitelist, mtalkProbe);
        DiagnosticLogFormatter.NetworkApiInfo networkApi = collectNetworkApiInfo(app);
        DiagnosticLogFormatter.SyncApiInfo syncApi = collectSyncApiInfo(app, isHyperOs);
        DiagnosticLogFormatter.SystemPowerApiInfo powerApi = collectPowerApiInfo(app, lockedSource, lockedApps);

        if (cancel.isCancelled()) {
            return new CollectionOutput(null, "", true);
        }

        List<DiagnosticLogFormatter.WatchedAppInfo> watchedApps =
                collectWatchedApps(app, whitelist, lockedApps);
        Set<String> watchedPackages = new LinkedHashSet<>();
        Set<Integer> targetUids = new HashSet<>();
        if (gmsInfo.uid() >= 0) {
            targetUids.add(gmsInfo.uid());
        }
        int gsfUid = lookupUid(app, GSF_PACKAGE);
        if (gsfUid >= 0) {
            targetUids.add(gsfUid);
        }
        for (DiagnosticLogFormatter.WatchedAppInfo w : watchedApps) {
            watchedPackages.add(w.packageName());
            if (w.uid() >= 0) {
                targetUids.add(w.uid());
            }
        }

        DiagnosticLogFormatter.SourceResult<GcmDiagnosticDumpParser.Report> gcmDump =
                DiagnosticLogFormatter.SourceResult.notGranted();
        DiagnosticLogFormatter.SourceResult<ConnectivityDumpParser.Report> connDump =
                DiagnosticLogFormatter.SourceResult.notGranted();
        DiagnosticLogFormatter.SourceResult<ContentSyncDumpParser.Report> contentDump =
                DiagnosticLogFormatter.SourceResult.notGranted();
        DiagnosticLogFormatter.SourceResult<NotificationDumpParser.Report> notifDump =
                DiagnosticLogFormatter.SourceResult.notGranted();
        DiagnosticLogFormatter.SourceResult<NetPolicyDumpParser.Report> netPolicyDump =
                DiagnosticLogFormatter.SourceResult.notGranted();
        DiagnosticLogFormatter.SourceResult<GreezerParser.MultiUidReport> greezerDump =
                DiagnosticLogFormatter.SourceResult.notGranted();
        DiagnosticLogFormatter.SourceResult<DeviceIdleParser.DeepDozeInfo> dozeDump =
                DiagnosticLogFormatter.SourceResult.notGranted();

        if (grantReady && !cancel.isCancelled()) {
            DumpRunner runner = dumpRunnerOverrideForTest != null ? dumpRunnerOverrideForTest : SYSTEM_DUMP_RUNNER;
            ExecutorService pool = Executors.newFixedThreadPool(2, runnable -> {
                Thread t = new Thread(runnable, "vigil-log-dump");
                t.setDaemon(true);
                return t;
            });
            try {
                long budgetDeadline = SystemClock.elapsedRealtime() + TOTAL_DUMP_BUDGET_MS;
                Future<DiagnosticLogFormatter.SourceResult<GcmDiagnosticDumpParser.Report>> fGcm =
                        pool.submit(() -> runner.dumpGcm(userId, watchedPackages, nowWallMs, zone, cancel));
                Future<DiagnosticLogFormatter.SourceResult<ConnectivityDumpParser.Report>> fConn =
                        pool.submit(() -> runner.dumpConnectivity(cancel));
                Future<DiagnosticLogFormatter.SourceResult<ContentSyncDumpParser.Report>> fContent =
                        pool.submit(() -> runner.dumpContent(userId, watchedPackages, cancel));
                Future<DiagnosticLogFormatter.SourceResult<NotificationDumpParser.Report>> fNotif =
                        pool.submit(() -> runner.dumpNotification(userId, watchedPackages, cancel));
                Future<DiagnosticLogFormatter.SourceResult<NetPolicyDumpParser.Report>> fNetPol =
                        pool.submit(() -> runner.dumpNetPolicy(targetUids, cancel));
                Future<DiagnosticLogFormatter.SourceResult<GreezerParser.MultiUidReport>> fGreezer =
                        pool.submit(() -> runner.dumpGreezer(targetUids, nowWallMs, zone, isHyperOs, cancel));
                Future<DiagnosticLogFormatter.SourceResult<DeviceIdleParser.DeepDozeInfo>> fDoze =
                        pool.submit(() -> runner.dumpDeviceIdle(cancel));

                gcmDump = awaitWithinBudget(fGcm, budgetDeadline, cancel);
                connDump = awaitWithinBudget(fConn, budgetDeadline, cancel);
                contentDump = awaitWithinBudget(fContent, budgetDeadline, cancel);
                notifDump = awaitWithinBudget(fNotif, budgetDeadline, cancel);
                netPolicyDump = awaitWithinBudget(fNetPol, budgetDeadline, cancel);
                greezerDump = awaitWithinBudget(fGreezer, budgetDeadline, cancel);
                dozeDump = awaitWithinBudget(fDoze, budgetDeadline, cancel);
            } finally {
                pool.shutdownNow();
            }
        }

        if (cancel.isCancelled()) {
            return new CollectionOutput(null, "", true);
        }

        long durationMs = SystemClock.elapsedRealtime() - startMono;
        DiagnosticLogFormatter.DiagnosticLogReport report = new DiagnosticLogFormatter.DiagnosticLogReport(
                nowWallMs,
                zone,
                durationMs,
                deviceInfo,
                gmsInfo,
                networkApi,
                syncApi,
                powerApi,
                gcmDump,
                connDump,
                contentDump,
                notifDump,
                netPolicyDump,
                greezerDump,
                dozeDump,
                watchedApps);
        String formatted = DiagnosticLogFormatter.format(report);
        return new CollectionOutput(report, formatted, false);
    }

    private static <T> DiagnosticLogFormatter.SourceResult<T> awaitWithinBudget(
            Future<DiagnosticLogFormatter.SourceResult<T>> future,
            long budgetDeadlineMs,
            BoundedDumpProcess.CancelSignal cancel) {
        if (cancel.isCancelled()) {
            future.cancel(true);
            return DiagnosticLogFormatter.SourceResult.of(
                    DiagnosticLogFormatter.SourceStatus.CANCELLED, null, 0L);
        }
        long remaining = Math.max(1L, budgetDeadlineMs - SystemClock.elapsedRealtime());
        try {
            DiagnosticLogFormatter.SourceResult<T> res = future.get(remaining, TimeUnit.MILLISECONDS);
            return res != null ? res : DiagnosticLogFormatter.SourceResult.of(
                    DiagnosticLogFormatter.SourceStatus.UNAVAILABLE, null, 0L);
        } catch (TimeoutException e) {
            future.cancel(true);
            return DiagnosticLogFormatter.SourceResult.of(
                    DiagnosticLogFormatter.SourceStatus.TIMEOUT, null, 0L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return DiagnosticLogFormatter.SourceResult.of(
                    DiagnosticLogFormatter.SourceStatus.CANCELLED, null, 0L);
        } catch (ExecutionException | RuntimeException e) {
            return DiagnosticLogFormatter.SourceResult.of(
                    DiagnosticLogFormatter.SourceStatus.UNAVAILABLE, null, 0L);
        }
    }

    private static DiagnosticLogFormatter.DeviceInfo collectDeviceInfo(
            Context app,
            int userId,
            HyperOsVersion.Info romInfo,
            AnalyticsRuntime.DeviceProfile profile,
            boolean grantReady) {
        boolean hasDump = app.checkSelfPermission(DirectGmsAccess.DUMP) == PackageManager.PERMISSION_GRANTED;
        boolean hasUsage = app.checkSelfPermission(DirectGmsAccess.USAGE) == PackageManager.PERMISSION_GRANTED;
        boolean usageAppOp = false;
        try {
            AppOpsManager ops = app.getSystemService(AppOpsManager.class);
            if (ops != null) {
                int mode = ops.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.getPackageName());
                usageAppOp = mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT;
            }
        } catch (RuntimeException ignored) { }

        String romDisplay = romInfo != null ? (romInfo.label + " " + romInfo.version) : "Android";
        return new DiagnosticLogFormatter.DeviceInfo(
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE,
                AnalyticsConfig.resolveChannel(
                        BuildConfig.ANALYTICS_CHANNEL, BuildConfig.VERSION_NAME, BuildConfig.DEBUG),
                app.getPackageName(),
                Process.is64Bit(),
                userId,
                Build.MANUFACTURER,
                Build.MODEL,
                Build.VERSION.RELEASE,
                Build.VERSION.SDK_INT,
                romDisplay,
                profile != null ? profile.romFamily() : "unknown",
                profile != null ? profile.romRegion() : "unknown",
                grantReady,
                hasDump,
                hasUsage,
                usageAppOp,
                DirectGmsAccess.isRestrictedSettingsDenied(app),
                ShizukuBridge.isInstalled(app),
                ShizukuBridge.isRunning(),
                ShizukuBridge.isAuthorized(),
                DiagnosticPreferences.isQuickSettingsTileAdded(app));
    }

    private static DiagnosticLogFormatter.GmsInfo collectGmsInfo(
            Context app, Set<String> whitelist, NetworkProbe.State mtalkProbe) {
        PackageManager pm = app.getPackageManager();
        boolean installed = false;
        boolean enabled = false;
        String versionName = "unknown";
        long versionCode = -1L;
        int uid = -1;
        int targetSdk = -1;
        try {
            PackageInfo pi = pm.getPackageInfo(
                    SystemPushPolicy.GMS_PACKAGE, PackageManager.PackageInfoFlags.of(0));
            installed = true;
            versionName = pi.versionName != null ? pi.versionName : "unknown";
            versionCode = pi.getLongVersionCode();
            ApplicationInfo ai = pi.applicationInfo;
            if (ai != null) {
                enabled = ai.enabled;
                uid = ai.uid;
                targetSdk = ai.targetSdkVersion;
            }
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) { }

        Boolean dozeExempt = null;
        if (installed) {
            try {
                PowerManager power = app.getSystemService(PowerManager.class);
                if (power != null) {
                    dozeExempt = power.isIgnoringBatteryOptimizations(SystemPushPolicy.GMS_PACKAGE);
                }
            } catch (RuntimeException ignored) { }
        }
        boolean whitelistReadable = whitelist != null;
        Boolean gmsListed = whitelistReadable ? whitelist.contains(SystemPushPolicy.GMS_PACKAGE) : null;
        int whitelistCount = whitelistReadable ? whitelist.size() : 0;

        return new DiagnosticLogFormatter.GmsInfo(
                installed, enabled, versionName, versionCode, uid, targetSdk,
                dozeExempt, gmsListed, whitelistReadable, whitelistCount, mtalkProbe);
    }

    private static DiagnosticLogFormatter.NetworkApiInfo collectNetworkApiInfo(Context app) {
        boolean online = false;
        List<String> transports = new ArrayList<>();
        boolean validated = false;
        boolean metered = false;
        boolean captivePortal = false;
        boolean suspended = false;
        boolean vpnActive = false;
        boolean privateDnsActive = false;
        String privateDnsServer = "none";
        String appDataSaver = "unknown";
        String iface = null;
        Integer mtu = null;
        Set<DiagnosticLogRedactor.IpCategory> addrTypes = new LinkedHashSet<>();
        Set<DiagnosticLogRedactor.IpCategory> dnsTypes = new LinkedHashSet<>();
        boolean defaultV4 = false;
        boolean defaultV6 = false;

        try {
            ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
            if (cm != null) {
                switch (cm.getRestrictBackgroundStatus()) {
                    case ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED:
                        appDataSaver = "DISABLED";
                        break;
                    case ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED:
                        appDataSaver = "WHITELISTED";
                        break;
                    case ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED:
                        appDataSaver = "ENABLED";
                        break;
                    default:
                        appDataSaver = "UNKNOWN";
                        break;
                }
                Network active = cm.getActiveNetwork();
                if (active != null) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                    if (caps != null) {
                        online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                        validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                        metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
                        captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL);
                        suspended = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED);
                        vpnActive = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
                        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) transports.add("WIFI");
                        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) transports.add("CELLULAR");
                        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) transports.add("ETHERNET");
                        if (vpnActive) transports.add("VPN");
                    }
                    LinkProperties lp = cm.getLinkProperties(active);
                    if (lp != null) {
                        iface = lp.getInterfaceName();
                        int rawMtu = lp.getMtu();
                        if (rawMtu > 0) mtu = rawMtu;
                        privateDnsActive = lp.isPrivateDnsActive();
                        privateDnsServer = DiagnosticLogRedactor.sanitizePrivateDnsHost(
                                lp.getPrivateDnsServerName());
                        for (LinkAddress la : lp.getLinkAddresses()) {
                            InetAddress addr = la.getAddress();
                            if (addr != null) {
                                DiagnosticLogRedactor.IpCategory cat =
                                        DiagnosticLogRedactor.classifyIpLiteral(addr.getHostAddress());
                                if (cat != DiagnosticLogRedactor.IpCategory.INVALID) addrTypes.add(cat);
                            }
                        }
                        for (InetAddress dns : lp.getDnsServers()) {
                            DiagnosticLogRedactor.IpCategory cat =
                                    DiagnosticLogRedactor.classifyIpLiteral(dns.getHostAddress());
                            if (cat != DiagnosticLogRedactor.IpCategory.INVALID) dnsTypes.add(cat);
                        }
                        for (RouteInfo route : lp.getRoutes()) {
                            if (route.isDefaultRoute()) {
                                InetAddress dest = route.getDestination().getAddress();
                                if (dest instanceof java.net.Inet4Address) defaultV4 = true;
                                else if (dest instanceof java.net.Inet6Address) defaultV6 = true;
                            }
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) { }

        return new DiagnosticLogFormatter.NetworkApiInfo(
                online,
                Collections.unmodifiableList(transports),
                validated,
                metered,
                captivePortal,
                suspended,
                vpnActive,
                privateDnsActive,
                privateDnsServer,
                appDataSaver,
                iface,
                mtu,
                Collections.unmodifiableSet(addrTypes),
                Collections.unmodifiableSet(dnsTypes),
                defaultV4,
                defaultV6);
    }

    private static DiagnosticLogFormatter.SyncApiInfo collectSyncApiInfo(Context app, boolean isHyperOs) {
        Boolean masterAutoSync = null;
        try {
            masterAutoSync = ContentResolver.getMasterSyncAutomatically();
        } catch (RuntimeException ignored) { }

        Boolean syncWifiOnly = null;
        if (isHyperOs) {
            try {
                int v = Settings.System.getInt(app.getContentResolver(), HYPEROS_SYNC_WIFI_ONLY_KEY, -1);
                if (v == 0) syncWifiOnly = Boolean.FALSE;
                else if (v == 1) syncWifiOnly = Boolean.TRUE;
            } catch (RuntimeException ignored) { }
        }
        return new DiagnosticLogFormatter.SyncApiInfo(masterAutoSync, syncWifiOnly);
    }

    private static DiagnosticLogFormatter.SystemPowerApiInfo collectPowerApiInfo(
            Context app, String lockedSource, Set<String> lockedApps) {
        Integer interruptionFilter = null;
        try {
            NotificationManager nm = app.getSystemService(NotificationManager.class);
            if (nm != null) {
                interruptionFilter = nm.getCurrentInterruptionFilter();
            }
        } catch (RuntimeException ignored) { }

        Boolean batterySaver = null;
        Boolean deepIdle = null;
        Boolean lightIdle = null;
        Boolean interactive = null;
        try {
            PowerManager pm = app.getSystemService(PowerManager.class);
            if (pm != null) {
                batterySaver = pm.isPowerSaveMode();
                deepIdle = pm.isDeviceIdleMode();
                lightIdle = pm.isDeviceLightIdleMode();
                interactive = pm.isInteractive();
            }
        } catch (RuntimeException ignored) { }

        Boolean customOverride = null;
        try {
            String raw = Settings.Global.getString(app.getContentResolver(), "device_idle_constants");
            customOverride = raw != null && !raw.trim().isEmpty();
        } catch (RuntimeException ignored) { }

        return new DiagnosticLogFormatter.SystemPowerApiInfo(
                interruptionFilter,
                batterySaver,
                deepIdle,
                lightIdle,
                interactive,
                lockedSource,
                lockedApps != null ? lockedApps.size() : null,
                customOverride);
    }

    private static List<DiagnosticLogFormatter.WatchedAppInfo> collectWatchedApps(
            Context app, Set<String> whitelist, Set<String> lockedApps) {
        Set<String> selected = DiagnosticPreferences.selected(app);
        if (selected.isEmpty()) return Collections.emptyList();

        List<FcmAppScanner.AppEntry> scanned = FcmAppScanner.scanAll(app);
        Map<String, FcmAppScanner.AppEntry> entryByPkg = new HashMap<>(scanned.size());
        for (FcmAppScanner.AppEntry entry : scanned) {
            entryByPkg.put(entry.packageName, entry);
        }

        PackageManager pm = app.getPackageManager();
        List<AppDiagnostics> diagRows = new ArrayList<>();
        for (String pkg : selected) {
            if (!PackageList.validPackage(pkg)) continue;
            FcmAppScanner.AppEntry entry = entryByPkg.get(pkg);
            if (entry == null) {
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0));
                    CharSequence labelCs = pm.getApplicationLabel(ai);
                    entry = new FcmAppScanner.AppEntry(pkg, labelCs != null ? labelCs.toString() : pkg, false);
                } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
                    continue;
                }
            }
            diagRows.add(new AppDiagnostics(app, entry, whitelist, lockedApps, false));
        }

        diagRows.sort((a, b) -> {
            int attentionCmp = Boolean.compare(b.needsAttention(), a.needsAttention());
            if (attentionCmp != 0) return attentionCmp;
            return a.app.packageName.compareTo(b.app.packageName);
        });

        List<DiagnosticLogFormatter.WatchedAppInfo> out = new ArrayList<>(diagRows.size());
        for (AppDiagnostics diag : diagRows) {
            String pkg = diag.app.packageName;
            String versionName = "unknown";
            long versionCode = -1L;
            int targetSdk = -1;
            Long firstInstall = null;
            Long lastUpdate = null;
            String installer = null;
            try {
                PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0));
                if (pi.versionName != null) versionName = pi.versionName;
                versionCode = pi.getLongVersionCode();
                firstInstall = pi.firstInstallTime;
                lastUpdate = pi.lastUpdateTime;
                if (pi.applicationInfo != null) {
                    targetSdk = pi.applicationInfo.targetSdkVersion;
                }
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) { }
            try {
                InstallSourceInfo src = pm.getInstallSourceInfo(pkg);
                if (src != null) {
                    installer = src.getInstallingPackageName();
                    if (installer == null || installer.isEmpty()) {
                        installer = src.getInitiatingPackageName();
                    }
                }
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) { }

            out.add(new DiagnosticLogFormatter.WatchedAppInfo(
                    pkg,
                    diag.app.label,
                    diag.uid,
                    versionName,
                    versionCode,
                    targetSdk,
                    firstInstall,
                    lastUpdate,
                    installer,
                    diag.app.declaresFcm,
                    diag.autostart,
                    diag.notificationPermission,
                    diag.stopped,
                    diag.inSystemList,
                    diag.ignoresDoze,
                    diag.lockedInRecents));
        }
        return Collections.unmodifiableList(out);
    }

    private static int lookupUid(Context app, String packageName) {
        try {
            return app.getPackageManager().getApplicationInfo(
                    packageName, PackageManager.ApplicationInfoFlags.of(0)).uid;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return -1;
        }
    }
}

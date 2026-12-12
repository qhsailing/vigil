package com.vigil.app;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure Java diagnostic report model, root-cause quick-flag evaluator, and structured text
 * formatter. Every formatted report passes through {@link DiagnosticLogRedactor#redactReport(String)}.
 */
final class DiagnosticLogFormatter {
    private static final DateTimeFormatter EXPORT_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX", Locale.ROOT);
    private static final DateTimeFormatter DATE_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);

    enum SourceStatus {
        OK("ok"),
        NOT_GRANTED("not_granted"),
        PERMISSION_DENIED("permission_denied"),
        SERVICE_NOT_FOUND("service_not_found"),
        TRUNCATED("truncated"),
        TIMEOUT("timeout"),
        CANCELLED("cancelled"),
        UNAVAILABLE("unavailable");

        final String wireName;

        SourceStatus(String wireName) {
            this.wireName = wireName;
        }
    }

    record SourceResult<T>(SourceStatus status, T data, long durationMs) {
        static <T> SourceResult<T> notGranted() {
            return new SourceResult<>(SourceStatus.NOT_GRANTED, null, 0L);
        }

        static <T> SourceResult<T> of(SourceStatus status, T data, long durationMs) {
            return new SourceResult<>(status == null ? SourceStatus.UNAVAILABLE : status, data,
                    Math.max(0L, durationMs));
        }

        String summaryTag() {
            return status == SourceStatus.OK
                    ? (status.wireName + "(" + durationMs + "ms)")
                    : status.wireName;
        }
    }

    enum FlagSeverity {
        ERR,
        WARN,
        INFO
    }

    record QuickFlag(FlagSeverity severity, String code, String message) { }

    record DeviceInfo(
            String vigilVersionName,
            int vigilVersionCode,
            String releaseChannel,
            String packageName,
            boolean is64Bit,
            int userId,
            String manufacturer,
            String model,
            String androidRelease,
            int androidSdk,
            String romDisplay,
            String romFamily,
            String romRegion,
            boolean grantReady,
            boolean hasDumpPerm,
            boolean hasUsagePerm,
            boolean usageAppOpAllowed,
            boolean restrictedSettingsBlocked,
            boolean shizukuInstalled,
            boolean shizukuRunning,
            boolean shizukuAuthorized,
            boolean qsTileAdded) { }

    record GmsInfo(
            boolean installed,
            boolean enabled,
            String versionName,
            long versionCode,
            int uid,
            int targetSdk,
            Boolean dozeExempt,
            Boolean hyperOsUnrestrictedListed,
            boolean hyperOsWhitelistReadable,
            int hyperOsWhitelistCount,
            NetworkProbe.State mtalkProbe) { }

    record NetworkApiInfo(
            boolean online,
            List<String> transports,
            boolean validated,
            boolean metered,
            boolean captivePortal,
            boolean suspended,
            boolean vpnActive,
            boolean privateDnsActive,
            String privateDnsServerSanitized,
            String appDataSaverStatus,
            String iface,
            Integer mtu,
            Set<DiagnosticLogRedactor.IpCategory> addrTypes,
            Set<DiagnosticLogRedactor.IpCategory> dnsTypes,
            boolean defaultIpv4Route,
            boolean defaultIpv6Route) { }

    record SyncApiInfo(
            Boolean masterAutoSync,
            Boolean hyperOsSyncWifiOnly) { }

    record SystemPowerApiInfo(
            Integer interruptionFilter,
            Boolean batterySaver,
            Boolean deepIdleMode,
            Boolean lightIdleMode,
            Boolean interactive,
            String lockedAppsSource,
            Integer lockedAppsTotalCount,
            Boolean customDeviceIdleOverridePresent) { }

    record WatchedAppInfo(
            String packageName,
            String label,
            int uid,
            String versionName,
            long versionCode,
            int targetSdk,
            Long firstInstallTimeMs,
            Long lastUpdateTimeMs,
            String rawInstallerPackage,
            boolean declaresFcm,
            AutostartStatusReader.Status autostart,
            Boolean postNotifications,
            Boolean forceStopped,
            Boolean hyperOsUnrestricted,
            Boolean androidDozeExempt,
            Boolean recentsLocked) { }

    record DiagnosticLogReport(
            long exportedAtMs,
            ZoneId zone,
            long collectionDurationMs,
            DeviceInfo device,
            GmsInfo gms,
            NetworkApiInfo networkApi,
            SyncApiInfo syncApi,
            SystemPowerApiInfo powerApi,
            SourceResult<GcmDiagnosticDumpParser.Report> gcmDump,
            SourceResult<ConnectivityDumpParser.Report> connectivityDump,
            SourceResult<ContentSyncDumpParser.Report> contentDump,
            SourceResult<NotificationDumpParser.Report> notificationDump,
            SourceResult<NetPolicyDumpParser.Report> netPolicyDump,
            SourceResult<GreezerParser.MultiUidReport> greezerDump,
            SourceResult<DeviceIdleParser.DeepDozeInfo> deviceIdleDump,
            List<WatchedAppInfo> watchedApps) { }

    private DiagnosticLogFormatter() { }

    static List<QuickFlag> evaluateQuickFlags(DiagnosticLogReport r) {
        if (r == null) return Collections.emptyList();
        List<QuickFlag> flags = new ArrayList<>();

        DeviceInfo dev = r.device();
        int userId = dev != null ? dev.userId() : 0;
        GmsInfo gms = r.gms();
        NetworkApiInfo netApi = r.networkApi();
        GcmDiagnosticDumpParser.Report gcm = r.gcmDump() != null ? r.gcmDump().data() : null;
        ConnectivityDumpParser.Report conn = r.connectivityDump() != null ? r.connectivityDump().data() : null;
        ContentSyncDumpParser.Report content = r.contentDump() != null ? r.contentDump().data() : null;
        NotificationDumpParser.Report notif = r.notificationDump() != null ? r.notificationDump().data() : null;
        NetPolicyDumpParser.Report netPol = r.netPolicyDump() != null ? r.netPolicyDump().data() : null;
        GreezerParser.MultiUidReport greezer = r.greezerDump() != null ? r.greezerDump().data() : null;
        DeviceIdleParser.DeepDozeInfo deepDoze = r.deviceIdleDump() != null ? r.deviceIdleDump().data() : null;

        if (dev != null && !dev.grantReady()) {
            flags.add(new QuickFlag(FlagSeverity.WARN, "DIAGNOSTIC_ACCESS_NOT_GRANTED",
                    "Diagnostic access (DUMP/USAGE_STATS) is not granted; deep dumpsys sections omitted."));
        }
        if (dev != null && dev.restrictedSettingsBlocked()) {
            flags.add(new QuickFlag(FlagSeverity.WARN, "RESTRICTED_SETTINGS_BLOCKED",
                    "Restricted settings are blocked for Vigil; HyperOS may revoke usage access."));
        }

        if (gms != null && (!gms.installed() || !gms.enabled())) {
            flags.add(new QuickFlag(FlagSeverity.ERR, "GMS_UNAVAILABLE",
                    "Google Play services is " + (!gms.installed() ? "not installed" : "disabled") + "."));
        }

        if (gcm != null && gcm.baseVerdict() != null
                && gcm.baseVerdict().result() == EnhancedStatus.Result.DISCONNECTED) {
            flags.add(new QuickFlag(FlagSeverity.ERR, "FCM_DISCONNECTED",
                    "GcmService reports DISCONNECTED."));
        }

        if (gms != null && (gms.mtalkProbe() == NetworkProbe.State.UNREACHABLE
                || gms.mtalkProbe() == NetworkProbe.State.OFFLINE)) {
            flags.add(new QuickFlag(FlagSeverity.ERR, "MTALK_UNREACHABLE",
                    "mtalk.google.com TCP probe returned " + gms.mtalkProbe().name() + "."));
        }

        if (netApi != null && netApi.captivePortal()) {
            flags.add(new QuickFlag(FlagSeverity.ERR, "CAPTIVE_PORTAL_ACTIVE",
                    "Active network requires captive portal login."));
        }

        ConnectivityDumpParser.NetworkSummary activeVpn = findActiveVpnForUser(conn, userId);
        boolean unattributedVpnPresent = hasUnattributedConnectedVpn(conn, userId);
        boolean vpnActiveUnknownRouting = activeVpn == null
                && (unattributedVpnPresent || (netApi != null && netApi.vpnActive()));
        if (activeVpn != null) {
            if (gms != null && gms.uid() >= 0 && !Integer.valueOf(gms.uid()).equals(activeVpn.ownerUid())) {
                Boolean coversGms = activeVpn.coversUid(gms.uid());
                if (Boolean.FALSE.equals(coversGms)) {
                    flags.add(new QuickFlag(FlagSeverity.ERR, "VPN_EXCLUDES_GMS",
                            "Active VPN (net#" + activeVpn.netId() + ") excludes com.google.android.gms (uid="
                                    + gms.uid() + ") from VPN UID ranges."));
                }
            }
            if (r.watchedApps() != null) {
                for (WatchedAppInfo app : r.watchedApps()) {
                    if (app.uid() < 0 || Integer.valueOf(app.uid()).equals(activeVpn.ownerUid())) continue;
                    Boolean covers = activeVpn.coversUid(app.uid());
                    if (Boolean.FALSE.equals(covers)) {
                        flags.add(new QuickFlag(FlagSeverity.WARN, "VPN_EXCLUDES_WATCHED_APP",
                                "Active VPN (net#" + activeVpn.netId() + ") excludes watched app "
                                        + app.packageName() + " (uid=" + app.uid() + ")."));
                    }
                }
            }
        }

        if ((r.syncApi() != null && Boolean.FALSE.equals(r.syncApi().masterAutoSync()))
                || (content != null && Boolean.FALSE.equals(content.userAutoSync()))) {
            flags.add(new QuickFlag(FlagSeverity.WARN, "MASTER_AUTO_SYNC_OFF",
                    "System master auto-sync is disabled."));
        }

        if (r.syncApi() != null && Boolean.TRUE.equals(r.syncApi().hyperOsSyncWifiOnly())) {
            flags.add(new QuickFlag(FlagSeverity.WARN, "SYNC_ONLY_WIFI_ON",
                    "HyperOS sync-on-Wi-Fi-only setting is enabled; cellular sync may stall."));
        }

        if ((netPol != null && Boolean.TRUE.equals(netPol.restrictBackground()))
                || (netApi != null && "ENABLED".equals(netApi.appDataSaverStatus()))) {
            flags.add(new QuickFlag(FlagSeverity.WARN, "DATA_SAVER_RESTRICTED",
                    "Background data restriction / Data Saver is enabled."));
        }

        if (r.powerApi() != null && Boolean.TRUE.equals(r.powerApi().batterySaver())) {
            flags.add(new QuickFlag(FlagSeverity.WARN, "BATTERY_SAVER_ON",
                    "System Battery Saver is enabled."));
        }

        boolean dndActive = (r.powerApi() != null && r.powerApi().interruptionFilter() != null
                && r.powerApi().interruptionFilter() > 1)
                || (notif != null && notif.zenMode() != null && !"ZEN_MODE_OFF".equals(notif.zenMode()));
        if (dndActive) {
            flags.add(new QuickFlag(FlagSeverity.WARN, "DND_ACTIVE",
                    "Do Not Disturb / Zen Mode is active (zen="
                            + (notif != null && notif.zenMode() != null ? notif.zenMode() : "filter_"
                                    + (r.powerApi() != null ? r.powerApi().interruptionFilter() : "unknown"))
                            + ")."));
        }

        if (gcm != null && gcm.shortIdleCloseCount() >= 3 && gcm.hbIntervalMs() != null) {
            flags.add(new QuickFlag(FlagSeverity.WARN, "IDLE_DROP_BEFORE_HEARTBEAT",
                    gcm.shortIdleCloseCount() + " recent FCM closes occurred before GMS heartbeat interval ("
                            + (gcm.hbIntervalMs() / 1000L) + "s); check NAT/proxy idle timeout."));
        }

        if (gcm != null && gcm.baseVerdict() != null && gcm.baseVerdict().stability() != null) {
            GmsConnectionState.Stability st = gcm.baseVerdict().stability();
            if (st.totalDrops24h() != null && st.totalDrops24h() >= 5) {
                String safeErr = GcmDiagnosticDumpParser.sanitizeGcmErrorCode(st.dominantError24h(), "unknown");
                GmsConnectionState.DisconnectReason classified =
                        GmsConnectionState.classifyDisconnectReason(safeErr);
                String errLabel = classified != null && !classified.name().equals(safeErr)
                        ? (safeErr + " / " + classified.name()) : safeErr;
                flags.add(new QuickFlag(FlagSeverity.WARN, "FREQUENT_FCM_DROPS_24H",
                        st.totalDrops24h() + " disconnects in 24h (max_lat="
                                + (st.maxLatencySec24h() != null ? st.maxLatencySec24h() + "s" : "unknown")
                                + ", dominant=" + errLabel + ")."));
            }
        }

        if (gms != null && gms.installed() && gms.enabled()) {
            if (Boolean.FALSE.equals(gms.dozeExempt())) {
                flags.add(new QuickFlag(FlagSeverity.ERR, "GMS_NOT_DOZE_EXEMPT",
                        "Google Play services is not exempt from Android battery optimization."));
            }
            if (gms.hyperOsWhitelistReadable() && Boolean.FALSE.equals(gms.hyperOsUnrestrictedListed())) {
                flags.add(new QuickFlag(FlagSeverity.WARN, "GMS_NOT_IN_HYPEROS_UNRESTRICTED_LIST",
                        "com.google.android.gms is missing from MILLET_NO_RESTRICT_APP."));
            }
            if (greezer != null && gms.uid() >= 0) {
                if (greezer.isUidCurrentlyFrozen(gms.uid())) {
                    flags.add(new QuickFlag(FlagSeverity.WARN, "GMS_CURRENTLY_FROZEN",
                            "Google Play services (uid=" + gms.uid() + ") is currently frozen by HyperOS greezer."));
                }
                GreezerParser.UidFreezeStats gmsFreeze = greezer.statsForUid(gms.uid());
                if (gmsFreeze.netFreezeObserved()) {
                    flags.add(new QuickFlag(FlagSeverity.WARN, "GMS_FROZEN_WITH_NET_SUSPENDED",
                            "GMS recorded " + gmsFreeze.freezeCount()
                                    + " freezes in 24h with network suspension markers."));
                }
            }
        }

        if (deepDoze != null && deepDoze.isAggressive()) {
            flags.add(new QuickFlag(FlagSeverity.INFO, "DEEP_DOZE_SHORTENED",
                    "Deep Doze entry delay is shortened to " + formatDurationMs(deepDoze.entryDelayMs())
                            + " (<5m); normal-priority notifications may batch while screen-off."));
        }

        List<WatchedAppInfo> watched = r.watchedApps() != null ? r.watchedApps() : Collections.emptyList();
        if (watched.isEmpty()) {
            flags.add(new QuickFlag(FlagSeverity.INFO, "NO_WATCHED_APPS",
                    "No apps are currently watched; watch affected apps and your VPN/proxy client for full per-app checks."));
        } else {
            for (WatchedAppInfo app : watched) {
                if (app.autostart() == AutostartStatusReader.Status.DISABLED
                        || app.autostart() == AutostartStatusReader.Status.PARTIAL
                        || Boolean.FALSE.equals(app.postNotifications())
                        || Boolean.TRUE.equals(app.forceStopped())) {
                    List<String> reasons = new ArrayList<>();
                    if (app.autostart() == AutostartStatusReader.Status.DISABLED
                            || app.autostart() == AutostartStatusReader.Status.PARTIAL) {
                        reasons.add("autostart=" + app.autostart().name());
                    }
                    if (Boolean.FALSE.equals(app.postNotifications())) {
                        reasons.add("post_notifications=DENIED");
                    }
                    if (Boolean.TRUE.equals(app.forceStopped())) {
                        reasons.add("force_stopped=true");
                    }
                    flags.add(new QuickFlag(FlagSeverity.ERR, "WATCHED_APP_BLOCKED",
                            app.packageName() + " has blocking state: " + String.join(", ", reasons) + "."));
                }

                if (content != null) {
                    for (ContentSyncDumpParser.SyncAuthorityRow row : content.watchedAuthorities()) {
                        if (!app.packageName().equals(row.packageName())) continue;
                        if (Boolean.FALSE.equals(row.enabled())) {
                            flags.add(new QuickFlag(FlagSeverity.WARN, "WATCHED_SYNC_DISABLED",
                                    app.packageName() + " authority '" + row.authority() + "' has enabled=false on "
                                            + row.accountRef() + " (" + row.accountType() + ")."));
                        } else if (row.backoff() != null && !"none".equals(row.backoff())) {
                            flags.add(new QuickFlag(FlagSeverity.WARN, "WATCHED_SYNC_BACKOFF",
                                    app.packageName() + " authority '" + row.authority() + "' is in sync backoff on "
                                            + row.accountRef() + "."));
                        }
                    }
                }

                if (notif != null) {
                    NotificationDumpParser.AppNotificationInfo ni = notif.watchedApps().get(app.packageName());
                    if (ni != null) {
                        int blockedGroups = ni.totalBlockedGroups();
                        if (ni.mutedStandardChannels() > 0 || blockedGroups > 0) {
                            flags.add(new QuickFlag(FlagSeverity.WARN, "APP_CHANNELS_MUTED",
                                    app.packageName() + " has " + ni.mutedStandardChannels()
                                            + " muted channel(s) and " + blockedGroups + " blocked group(s)."));
                        }
                    }
                }

                // Drive unacknowledged FCM alert strictly from latest-event 10-minute window in GmsConnectionState
                // so a newer successful broadcast clears stale historical failures.
                boolean recentUnacked = gcm != null && gcm.baseVerdict() != null
                        && gcm.baseVerdict().unacknowledgedBroadcasts().containsKey(app.packageName());
                if (recentUnacked) {
                    flags.add(new QuickFlag(FlagSeverity.ERR, "WATCHED_APP_UNACKED_FCM",
                            app.packageName() + " has an unacknowledged recent FCM broadcast"
                                    + (greezer != null && greezer.isUidCurrentlyFrozen(app.uid())
                                            ? " while currently frozen by greezer" : "")
                                    + "."));
                }

                boolean inClientQueue = gcm != null && gcm.watchedClientQueue().containsKey(app.packageName());
                if (app.declaresFcm()
                        && DiagnosticLogRedactor.isMigrationInstallSource(app.rawInstallerPackage())
                        && gcm != null && gcm.clientQueueTotal() > 0 && !inClientQueue) {
                    flags.add(new QuickFlag(FlagSeverity.WARN, "APP_POSSIBLE_MIGRATION_STALE_TOKEN",
                            app.packageName() + " declares FCM, was installed via "
                                    + DiagnosticLogRedactor.classifyInstallSource(app.rawInstallerPackage())
                                    + ", and is absent from GcmService client queue."));
                }
            }
        }

        // Stable sort by severity: ERR -> WARN -> INFO.
        flags.sort(Comparator.comparingInt(f -> f.severity().ordinal()));
        return Collections.unmodifiableList(flags);
    }

    static String format(DiagnosticLogReport r) {
        if (r == null) return "";
        ZoneId zone = r.zone() != null ? r.zone() : ZoneId.systemDefault();
        StringBuilder sb = new StringBuilder(8192);
        List<QuickFlag> flags = evaluateQuickFlags(r);

        DeviceInfo d = r.device();
        int userId = d != null ? d.userId() : 0;
        GmsInfo gms = r.gms();
        NetworkApiInfo netApi = r.networkApi();
        GcmDiagnosticDumpParser.Report gcm = r.gcmDump() != null ? r.gcmDump().data() : null;
        ConnectivityDumpParser.Report conn = r.connectivityDump() != null ? r.connectivityDump().data() : null;
        ContentSyncDumpParser.Report content = r.contentDump() != null ? r.contentDump().data() : null;
        NotificationDumpParser.Report notif = r.notificationDump() != null ? r.notificationDump().data() : null;
        NetPolicyDumpParser.Report netPol = r.netPolicyDump() != null ? r.netPolicyDump().data() : null;
        GreezerParser.MultiUidReport greezer = r.greezerDump() != null ? r.greezerDump().data() : null;
        DeviceIdleParser.DeepDozeInfo doze = r.deviceIdleDump() != null ? r.deviceIdleDump().data() : null;
        List<WatchedAppInfo> watched = r.watchedApps() != null ? r.watchedApps() : Collections.emptyList();
        ConnectivityDumpParser.NetworkSummary activeVpn = findActiveVpnForUser(conn, userId);
        boolean unattributedVpnPresent = hasUnattributedConnectedVpn(conn, userId);
        boolean vpnActiveUnknownRouting = activeVpn == null
                && (unattributedVpnPresent || (netApi != null && netApi.vpnActive()));

        sb.append("=== VIGIL DIAGNOSTIC LOG (v1) ===\n");
        sb.append("exported_at: ")
                .append(EXPORT_TIME_FORMAT.format(Instant.ofEpochMilli(r.exportedAtMs()).atZone(zone)))
                .append(" (").append(zone.getId()).append(")\n");
        sb.append("collection_duration_ms: ").append(Math.max(0L, r.collectionDurationMs())).append('\n');
        sb.append("redaction_policy: strict_v1 (no_raw_dumpsys, no_device_id, no_emails, no_notif_content, no_channel_names, no_ssid_mac, no_public_ip, watched_pkgs_only)\n");

        // 1. SUMMARY / QUICK FLAGS
        sb.append("\n[SUMMARY / QUICK FLAGS]\n");
        String fcmShort = gcm != null && gcm.baseVerdict() != null
                ? gcm.baseVerdict().result().name()
                : (d != null && !d.grantReady() ? "NOT_GRANTED" : sourceStatusName(r.gcmDump()).toUpperCase(Locale.ROOT));
        String mtalkShort = gms != null && gms.mtalkProbe() != null ? gms.mtalkProbe().name() : "UNKNOWN";
        String netShort = netApi != null
                ? (netApi.online() ? String.join("+", netApi.transports()) : "OFFLINE")
                : "UNKNOWN";
        if (netShort.isEmpty()) netShort = "ONLINE";
        boolean vpnOn = activeVpn != null || (netApi != null && netApi.vpnActive());
        sb.append("overview: fcm=").append(fcmShort)
                .append(", mtalk=").append(mtalkShort)
                .append(", net=").append(netShort)
                .append(", vpn=").append(vpnOn)
                .append(", grant=").append(d != null && d.grantReady() ? "READY" : "NOT_READY")
                .append(", watched=").append(watched.size()).append('\n');
        sb.append("user_notes: (optional: affected app, time, expected alert)\n");
        sb.append("attention_flags: ").append(flags.size()).append('\n');
        if (flags.isEmpty()) {
            sb.append("- [OK] No immediate anomalies detected in collected signals.\n");
        } else {
            for (QuickFlag f : flags) {
                sb.append("- [").append(f.severity().name()).append("] ")
                        .append(f.code()).append(": ").append(f.message()).append('\n');
            }
        }

        // 2. DEVICE & VIGIL
        sb.append("\n[DEVICE & VIGIL]\n");
        if (d != null) {
            sb.append("vigil_version: ").append(safe(d.vigilVersionName()))
                    .append(" (").append(d.vigilVersionCode()).append(") [")
                    .append(safe(d.releaseChannel())).append("]\n");
            sb.append("package_arch: ").append(safe(d.packageName()))
                    .append(" (").append(d.is64Bit() ? "64-bit" : "32-bit")
                    .append(", user_id=").append(d.userId()).append(")\n");
            sb.append("device: ").append(safe(d.manufacturer())).append(' ').append(safe(d.model())).append('\n');
            sb.append("android: ").append(safe(d.androidRelease())).append(" (API ").append(d.androidSdk()).append(")\n");
            sb.append("rom: ").append(safe(d.romDisplay()))
                    .append(" (family=").append(safe(d.romFamily()))
                    .append(", region=").append(safe(d.romRegion())).append(")\n");
            sb.append("diagnostic_access: ").append(d.grantReady() ? "READY" : "NOT_READY")
                    .append(" (dump_perm=").append(d.hasDumpPerm() ? "granted" : "denied")
                    .append(", usage_perm=").append(d.hasUsagePerm() ? "granted" : "denied")
                    .append(", usage_appop=").append(d.usageAppOpAllowed() ? "allowed" : "denied")
                    .append(", restricted_settings_blocked=").append(d.restrictedSettingsBlocked()).append(")\n");
            sb.append("shizuku_status: installed=").append(d.shizukuInstalled())
                    .append(", running=").append(d.shizukuRunning())
                    .append(", authorized=").append(d.shizukuAuthorized()).append('\n');
            sb.append("qs_tile_added: ").append(d.qsTileAdded()).append('\n');
        }
        sb.append("dumpsys_sources: gcm=").append(sourceTag(r.gcmDump()))
                .append(", connectivity=").append(sourceTag(r.connectivityDump()))
                .append(", content=").append(sourceTag(r.contentDump()))
                .append(", notification=").append(sourceTag(r.notificationDump()))
                .append(", netpolicy=").append(sourceTag(r.netPolicyDump()))
                .append(", greezer=").append(sourceTag(r.greezerDump()))
                .append(", deviceidle=").append(sourceTag(r.deviceIdleDump()))
                .append(", settings_lock=")
                .append(r.powerApi() != null ? safe(r.powerApi().lockedAppsSource()) : "unavailable")
                .append('\n');

        // 3. WATCHED APPS (placed early so 48KB truncation never drops per-app verdicts first)
        sb.append("\n[WATCHED APPS]\n");
        sb.append("watched_count: ").append(watched.size()).append('\n');
        for (int i = 0; i < watched.size(); i++) {
            WatchedAppInfo app = watched.get(i);
            sb.append('[').append(i + 1).append("] ").append(app.packageName())
                    .append(" (label=\"").append(DiagnosticLogRedactor.sanitizeSingleLine(app.label(), 48)).append('"')
                    .append(", uid=").append(app.uid())
                    .append(", version=").append(safe(app.versionName())).append(" (").append(app.versionCode()).append(')')
                    .append(", target_sdk=").append(app.targetSdk()).append(")\n");
            sb.append("    install: installed=").append(formatDate(app.firstInstallTimeMs(), zone))
                    .append(", updated=").append(formatDate(app.lastUpdateTimeMs(), zone))
                    .append(", source=").append(DiagnosticLogRedactor.classifyInstallSource(app.rawInstallerPackage()))
                    .append('\n');

            GcmDiagnosticDumpParser.ClientQueueEntry qe = gcm != null
                    ? gcm.watchedClientQueue().get(app.packageName()) : null;
            boolean recentUnacked = gcm != null && gcm.baseVerdict() != null
                    && gcm.baseVerdict().unacknowledgedBroadcasts().containsKey(app.packageName());
            GcmDiagnosticDumpParser.BroadcastCounts bc = gcm != null
                    ? gcm.watchedBroadcastCounts().getOrDefault(app.packageName(), GcmDiagnosticDumpParser.BroadcastCounts.ZERO)
                    : GcmDiagnosticDumpParser.BroadcastCounts.ZERO;
            sb.append("    fcm: declares_fcm=").append(app.declaresFcm())
                    .append(", in_gcm_client_queue=").append(gcm == null ? "unknown"
                            : (qe != null && qe.versionTag() != null ? "true(" + qe.versionTag() + ")" : "false"))
                    .append(", affinity=").append(qe != null && qe.affinityScore() != null ? qe.affinityScore() : "none")
                    .append(", recent_unacked_fcm=").append(recentUnacked)
                    .append(", broadcasts_history={ok=").append(bc.ok())
                    .append(", unacked=").append(bc.unacked())
                    .append(", stopped=").append(bc.stopped()).append("}\n");

            sb.append("    policy: autostart=").append(app.autostart() != null ? app.autostart().name() : "UNKNOWN")
                    .append(", post_notifications=").append(app.postNotifications() == null ? "UNKNOWN"
                            : (app.postNotifications() ? "GRANTED" : "DENIED"))
                    .append(", force_stopped=").append(tri(app.forceStopped()))
                    .append(", hyperos_unrestricted=").append(tri(app.hyperOsUnrestricted()))
                    .append(", android_doze_exempt=").append(tri(app.androidDozeExempt()))
                    .append(", recents_locked=").append(tri(app.recentsLocked())).append('\n');

            String freezePart;
            if (greezer != null && app.uid() >= 0) {
                GreezerParser.UidFreezeStats fs = greezer.statsForUid(app.uid());
                freezePart = "currently_frozen=" + greezer.isUidCurrentlyFrozen(app.uid())
                        + ", freezes_24h=" + fs.freezeCount()
                        + ", max_freeze=" + (fs.maxFreezeDurationMs() != null
                                ? formatDurationMs(fs.maxFreezeDurationMs()) : "none")
                        + ", freeze_net_suspended=" + fs.netFreezeObserved();
            } else {
                freezePart = "currently_frozen=unknown, freezes_24h=unknown";
            }
            String vpnRoutePart = formatAppVpnRoute(activeVpn, vpnActiveUnknownRouting, app.uid());
            NetPolicyDumpParser.UidPolicyInfo np = (netPol != null && app.uid() >= 0)
                    ? netPol.uidPolicies().get(app.uid()) : null;
            String netPolPart = np != null
                    ? (np.policyFlags() + "(" + np.policyLabel() + "), net_effective_block=" + safe(np.effectiveBlock()))
                    : (netPol != null ? "unlisted, net_effective_block=unknown" : "unknown");
            sb.append("    runtime: ").append(freezePart)
                    .append(", vpn_routed=").append(vpnRoutePart)
                    .append(", netpolicy=").append(netPolPart).append('\n');

            NotificationDumpParser.AppNotificationInfo ni = notif != null
                    ? notif.watchedApps().get(app.packageName()) : null;
            String notifPart = ni != null
                    ? ("notif_importance=" + safe(ni.appImportance())
                            + ", channels_muted=" + ni.mutedStandardChannels() + "/" + ni.totalStandardChannels()
                            + ", blocked_groups=" + ni.totalBlockedGroups())
                    : "notif_importance=unknown";
            String syncPart = formatAppSyncSummary(content, app.packageName());
            sb.append("    delivery: ").append(notifPart).append(", sync=").append(syncPart).append('\n');
        }

        // 4. FCM CONNECTION & 24H TELEMETRY
        sb.append("\n[FCM CONNECTION & 24H TELEMETRY]\n");
        if (gms != null) {
            sb.append("mtalk_probe: ").append(gms.mtalkProbe() != null ? gms.mtalkProbe().name() : "NOT_CHECKED").append('\n');
            sb.append("gms_package: installed=").append(gms.installed())
                    .append(", enabled=").append(gms.enabled())
                    .append(", version=").append(safe(gms.versionName())).append(" (").append(gms.versionCode()).append(')')
                    .append(", uid=").append(gms.uid())
                    .append(", target_sdk=").append(gms.targetSdk()).append('\n');
            sb.append("gms_keepalive: android_doze_exempt=").append(tri(gms.dozeExempt()))
                    .append(", hyperos_unrestricted_list=")
                    .append(!gms.hyperOsWhitelistReadable() ? "unavailable"
                            : (Boolean.TRUE.equals(gms.hyperOsUnrestrictedListed()) ? "listed" : "not_listed"))
                    .append('\n');
        }
        sb.append("gcm_dump_status: ").append(sourceStatusName(r.gcmDump())).append('\n');
        if (gcm != null) {
            EnhancedStatus.Result verdict = gcm.baseVerdict() != null
                    ? gcm.baseVerdict().result() : EnhancedStatus.Result.READ_FAILED;
            GmsConnectionState.Stability st = gcm.baseVerdict() != null
                    ? gcm.baseVerdict().stability() : GmsConnectionState.Stability.NONE;
            sb.append("fcm_verdict: ").append(verdict.name()).append('\n');
            sb.append("endpoint: ").append(safe(gcm.sanitizedEndpoint())).append('\n');
            sb.append("session_uptime: ").append(st.sessionUptime() != null ? st.sessionUptime() : "none")
                    .append(" (connects=").append(numOrUnknown(gcm.connectsCount()))
                    .append(", failed_logins=").append(numOrUnknown(gcm.failedLogins()))
                    .append(", last_duration_s=").append(numOrUnknown(gcm.lastConnDurationSec())).append(")\n");
            if (gcm.heartbeatLine() != null || gcm.lastPing() != null) {
                sb.append("heartbeat: ").append(safe(gcm.heartbeatLine()))
                        .append(", last_ping=").append(numOrUnknown(gcm.lastPing()))
                        .append(", adaptive_hb={type0=").append(tri(gcm.adaptiveHb0()))
                        .append(", type1=").append(tri(gcm.adaptiveHb1())).append("}\n");
            }
            if (gcm.hbIntervalMs() != null) {
                sb.append("hb_algorithm: interval_ms=").append(gcm.hbIntervalMs())
                        .append(" (").append(gcm.hbIntervalMs() / 1000L).append("s)")
                        .append(", range_ms=[").append(numOrUnknown(gcm.hbMinMs())).append(',')
                        .append(numOrUnknown(gcm.hbMaxMs())).append(']')
                        .append(", good_hb=").append(numOrUnknown(gcm.goodHbCount()))
                        .append(", bad_hb=").append(numOrUnknown(gcm.badHbCount()))
                        .append(", phase=").append(numOrUnknown(gcm.hbPhase()))
                        .append(", last_conn_good_hb=").append(tri(gcm.seenGoodHbLastConn())).append('\n');
            }
            sb.append("reconnect_state: alarm=").append(safe(gcm.reconnectAlarm()))
                    .append(", global_backoff=").append(safe(gcm.globalBackoff()))
                    .append(", fallback_mode=").append(safe(gcm.fallbackMode()))
                    .append(", restricted_net_supported=").append(tri(gcm.supportsRestrictedNet())).append('\n');
            sb.append("gcm_network_status: active=").append(safe(gcm.activeNet()))
                    .append(", preferred=").append(safe(gcm.preferredNet()))
                    .append(", in_use=").append(safe(gcm.inUseNet())).append('\n');
            sb.append("client_queue_apps_total: ").append(gcm.clientQueueTotal()).append('\n');
            if (st.totalDrops24h() != null || st.maxLatencySec24h() != null) {
                String safeDominant = GcmDiagnosticDumpParser.sanitizeGcmErrorCode(st.dominantError24h(), "none");
                GmsConnectionState.DisconnectReason classified =
                        "none".equals(safeDominant) ? null : GmsConnectionState.classifyDisconnectReason(safeDominant);
                sb.append("stability_24h: drops=").append(numOrUnknown(st.totalDrops24h()))
                        .append(", max_latency_s=").append(numOrUnknown(st.maxLatencySec24h()))
                        .append(", dominant_error=").append(safeDominant);
                if (classified != null && !classified.name().equals(safeDominant)) {
                    sb.append(" (").append(classified.name()).append(')');
                }
                sb.append('\n');
            }
            if (!gcm.hourlyRows().isEmpty()) {
                sb.append("hourly_24h_table:\n");
                for (GcmDiagnosticDumpParser.HourlyRow row : gcm.hourlyRows()) {
                    sb.append("  ").append(row.hourUtc())
                            .append(" | conns=").append(row.conns())
                            .append(" drops=").append(row.drops())
                            .append(" max_lat=").append(row.maxLat());
                    if (row.hiPri() != null) sb.append(" hi_pri=").append(row.hiPri());
                    if (row.delay() != null) sb.append(" delay=").append(row.delay());
                    if (row.hbGt2s() != null) sb.append(" hb_gt_2s=").append(row.hbGt2s());
                    sb.append(" err=").append(row.primaryError()).append('\n');
                }
            }
            if (!gcm.incidents().isEmpty()) {
                sb.append("outage_incidents:\n");
                for (GcmDiagnosticDumpParser.IncidentRow inc : gcm.incidents()) {
                    sb.append("  #").append(inc.index()).append(' ').append(inc.timestampUtc())
                            .append(" | duration=").append(inc.duration())
                            .append(" | status=").append(inc.status())
                            .append(" | root_failure=").append(inc.rootFailure()).append('\n');
                }
            }
            if (!gcm.recentConnectionEvents().isEmpty()) {
                sb.append("recent_connection_events:\n");
                for (String ev : gcm.recentConnectionEvents()) {
                    sb.append("  ").append(ev).append('\n');
                }
            }
            if (!gcm.watchedBroadcasts().isEmpty()
                    || gcm.unwatchedBroadcastCounts().ok() > 0
                    || gcm.unwatchedBroadcastCounts().unacked() > 0
                    || gcm.unwatchedBroadcastCounts().stopped() > 0) {
                sb.append("watched_fcm_broadcasts:\n");
                for (GcmDiagnosticDumpParser.WatchedBroadcastEvent ev : gcm.watchedBroadcasts()) {
                    sb.append("  ").append(ev.timestamp())
                            .append(" pkg=").append(ev.packageName())
                            .append(" outcome=").append(ev.outcome());
                    if (ev.priority() != null) sb.append(" priority=").append(ev.priority());
                    if (ev.duration() != null) sb.append(" time=").append(ev.duration());
                    sb.append('\n');
                }
                GcmDiagnosticDumpParser.BroadcastCounts uc = gcm.unwatchedBroadcastCounts();
                sb.append("  unwatched_broadcast_counts: ok=").append(uc.ok())
                        .append(", unacked=").append(uc.unacked())
                        .append(", stopped=").append(uc.stopped()).append('\n');
            }
            if (gcm.truncatedInput()) {
                sb.append("gcm_dump_note: truncated_at_512KB\n");
            }
        }

        // 5. NETWORK & VPN ROUTING
        sb.append("\n[NETWORK & VPN ROUTING]\n");
        if (netApi != null) {
            sb.append("active_network_api: online=").append(netApi.online())
                    .append(", transports=").append(formatStringList(netApi.transports()))
                    .append(", validated=").append(netApi.validated())
                    .append(", metered=").append(netApi.metered())
                    .append(", captive_portal=").append(netApi.captivePortal())
                    .append(", suspended=").append(netApi.suspended()).append('\n');
            sb.append("vpn_active_api: ").append(netApi.vpnActive()).append('\n');
            sb.append("private_dns_api: active=").append(netApi.privateDnsActive())
                    .append(", server=").append(safe(netApi.privateDnsServerSanitized())).append('\n');
            sb.append("app_data_saver_api: ").append(safe(netApi.appDataSaverStatus())).append('\n');
            sb.append("link_summary_api: iface=").append(safe(netApi.iface()))
                    .append(", mtu=").append(numOrUnknown(netApi.mtu()))
                    .append(", addr_types=").append(formatIpSet(netApi.addrTypes()))
                    .append(", dns_types=").append(formatIpSet(netApi.dnsTypes()))
                    .append(", default_routes=").append(formatRoutes(netApi.defaultIpv4Route(), netApi.defaultIpv6Route()))
                    .append('\n');
        }
        sb.append("connectivity_dump_status: ").append(sourceStatusName(r.connectivityDump())).append('\n');
        if (conn != null) {
            sb.append("active_default_net_id: ").append(numOrUnknown(conn.activeDefaultNetId())).append('\n');
            if (!conn.networks().isEmpty()) {
                sb.append("current_networks:\n");
                for (ConnectivityDumpParser.NetworkSummary n : conn.networks()) {
                    sb.append("  net#").append(n.netId())
                            .append(": transports=").append(formatStringList(n.transports()))
                            .append(" state=").append(safe(n.state()))
                            .append(" validated=").append(n.validated())
                            .append(" metered=").append(n.metered())
                            .append(" primary=").append(n.primary());
                    if (n.captivePortal()) sb.append(" captive_portal=true");
                    if (n.suspended()) sb.append(" suspended=true");
                    if (!n.underlyingNetIds().isEmpty()) {
                        sb.append(" underlying=").append(n.underlyingNetIds());
                    }
                    if (n.isVpn()) {
                        sb.append(" owner=").append(formatVpnOwner(n.ownerUid(), watched))
                                .append(" applies_to_user=").append(tri(n.appliesToUser(userId)));
                    }
                    sb.append(" iface=").append(safe(n.iface()))
                            .append(" mtu=").append(numOrUnknown(n.mtu()))
                            .append(" addr_types=").append(formatIpSet(n.addrTypes()))
                            .append(" dns_types=").append(formatIpSet(n.dnsTypes()))
                            .append(" default_routes=").append(formatRoutes(n.defaultIpv4Route(), n.defaultIpv6Route()));
                    if (n.isVpn() && Boolean.TRUE.equals(n.appliesToUser(userId))) {
                        sb.append(" vpn_uids={ranges=").append(n.vpnUidRanges().size());
                        if (gms != null && gms.uid() >= 0) {
                            sb.append(", covers_gms(").append(gms.uid()).append(")=")
                                    .append(tri(n.coversUid(gms.uid())));
                        }
                        List<String> excludedWatched = findExcludedWatchedApps(n, watched);
                        sb.append(", excluded_watched=").append(formatStringList(excludedWatched)).append('}');
                    }
                    sb.append('\n');
                }
            }
        }
        sb.append("netpolicy_dump_status: ").append(sourceStatusName(r.netPolicyDump())).append('\n');
        if (netPol != null) {
            sb.append("netpolicy_global: restrict_background=").append(tri(netPol.restrictBackground()))
                    .append(", restrict_power=").append(tri(netPol.restrictPower()))
                    .append(", device_idle=").append(tri(netPol.deviceIdle()))
                    .append(", restricted_networking_mode=").append(tri(netPol.restrictedNetworkingMode()))
                    .append(", low_power_standby=").append(tri(netPol.lowPowerStandbyMode()))
                    .append(", metered_ifaces=").append(formatStringList(new ArrayList<>(netPol.meteredIfaces())))
                    .append('\n');
            if (gms != null && gms.uid() >= 0) {
                NetPolicyDumpParser.UidPolicyInfo gp = netPol.uidPolicies().get(gms.uid());
                if (gp != null) {
                    sb.append("gms_netpolicy: uid=").append(gp.uid())
                            .append(", policy=").append(gp.policyFlags()).append('(').append(gp.policyLabel()).append(')')
                            .append(", power_save_allowlist=").append(gp.powerSaveAllowlist())
                            .append(", power_save_except_idle=").append(gp.powerSaveExceptIdleAllowlist())
                            .append(", proc_state=").append(safe(gp.procState()))
                            .append(", blocked=").append(safe(gp.blockedReasons()))
                            .append(", effective_block=").append(safe(gp.effectiveBlock())).append('\n');
                }
            }
        }

        // 6. ACCOUNT SYNC
        sb.append("\n[ACCOUNT SYNC]\n");
        if (r.syncApi() != null) {
            sb.append("master_auto_sync_api: ").append(tri(r.syncApi().masterAutoSync())).append('\n');
            if (r.syncApi().hyperOsSyncWifiOnly() != null) {
                sb.append("hyperos_sync_wifi_only: ").append(r.syncApi().hyperOsSyncWifiOnly()).append('\n');
            }
        }
        sb.append("content_dump_status: ").append(sourceStatusName(r.contentDump())).append('\n');
        if (content != null) {
            sb.append("sync_manager_state: data_connected=").append(tri(content.dataConnected()))
                    .append(", battery_saver=").append(tri(content.batterySaver()))
                    .append(", bg_network_restriction=").append(safe(content.bgNetRestriction()))
                    .append(", auto_sync_user=").append(tri(content.userAutoSync()))
                    .append(", storage_low=").append(tri(content.storageLow()))
                    .append(", clock_valid=").append(tri(content.clockValid()))
                    .append(", active_syncs=").append(numOrUnknown(content.activeSyncs()))
                    .append(", pending_syncs=").append(numOrUnknown(content.pendingSyncs())).append('\n');
            sb.append("google_accounts_count: ").append(content.googleAccountCount()).append('\n');
            if (!content.watchedAuthorities().isEmpty()) {
                sb.append("watched_sync_authorities:\n");
                for (ContentSyncDumpParser.SyncAuthorityRow row : content.watchedAuthorities()) {
                    sb.append("  ").append(row.accountRef()).append(" (type=").append(row.accountType()).append(')')
                            .append(" | authority=").append(row.authority())
                            .append(" | pkg=").append(row.packageName())
                            .append(" | syncable=").append(row.syncable())
                            .append(" | enabled=").append(tri(row.enabled()))
                            .append(" | tot=").append(numOrUnknown(row.totalCount()))
                            .append(" | fail=").append(numOrUnknown(row.failCount()))
                            .append(" | last_sync=").append(safe(row.lastSync()))
                            .append(" | backoff=").append(safe(row.backoff())).append('\n');
                }
            }
        }

        // 7. HYPEROS FREEZE & DOZE
        sb.append("\n[HYPEROS FREEZE & DOZE]\n");
        if (r.powerApi() != null) {
            sb.append("device_idle_api: deep_idle=").append(tri(r.powerApi().deepIdleMode()))
                    .append(", light_idle=").append(tri(r.powerApi().lightIdleMode()))
                    .append(", interactive=").append(tri(r.powerApi().interactive())).append('\n');
            if (r.powerApi().customDeviceIdleOverridePresent() != null) {
                sb.append("device_idle_custom_override: ").append(r.powerApi().customDeviceIdleOverridePresent()).append('\n');
            }
        }
        if (gms != null) {
            sb.append("hyperos_millet_whitelist: readable=").append(gms.hyperOsWhitelistReadable())
                    .append(", total_listed_count=").append(gms.hyperOsWhitelistCount())
                    .append(", gms_listed=").append(tri(gms.hyperOsUnrestrictedListed())).append('\n');
        }
        if (r.powerApi() != null) {
            sb.append("hyperos_recents_locked: source=").append(safe(r.powerApi().lockedAppsSource()))
                    .append(", total_locked_count=").append(numOrUnknown(r.powerApi().lockedAppsTotalCount())).append('\n');
        }
        sb.append("deviceidle_dump_status: ").append(sourceStatusName(r.deviceIdleDump())).append('\n');
        if (doze != null) {
            sb.append("deep_doze_timings: entry_delay=").append(formatDurationMs(doze.entryDelayMs()))
                    .append(doze.isAggressive() ? " (SHORTENED <5m)" : " (NORMAL)")
                    .append(" [inactive_to=").append(formatDurationMs(doze.inactiveToMs()))
                    .append(", sensing_to=").append(formatDurationMs(doze.sensingToMs()))
                    .append(", locating_to=").append(formatDurationMs(doze.locatingToMs()))
                    .append(", idle_after_inactive_to=").append(formatDurationMs(doze.idleAfterInactiveToMs()))
                    .append("]\n");
        }
        sb.append("greezer_dump_status: ").append(sourceStatusName(r.greezerDump())).append('\n');
        if (greezer != null) {
            sb.append("greezer_global: currently_frozen_uids_total=").append(greezer.currentlyFrozenUids().size()).append('\n');
            if (gms != null && gms.uid() >= 0) {
                GreezerParser.UidFreezeStats gs = greezer.statsForUid(gms.uid());
                sb.append("gms_greezer_24h: uid=").append(gms.uid())
                        .append(", currently_frozen=").append(greezer.isUidCurrentlyFrozen(gms.uid()))
                        .append(", freezes_24h=").append(gs.freezeCount())
                        .append(", max_duration=").append(gs.maxFreezeDurationMs() != null
                                ? formatDurationMs(gs.maxFreezeDurationMs()) : "none")
                        .append(", net_suspended=").append(gs.netFreezeObserved()).append('\n');
            }
        }

        // 8. NOTIFICATION & DND (channel-level details placed last so 48KB truncation never cuts watched app verdicts)
        sb.append("\n[NOTIFICATION & DND]\n");
        if (r.powerApi() != null) {
            sb.append("interruption_filter_api: ").append(formatInterruptionFilter(r.powerApi().interruptionFilter())).append('\n');
            sb.append("battery_saver_api: ").append(tri(r.powerApi().batterySaver())).append('\n');
        }
        sb.append("notification_dump_status: ").append(sourceStatusName(r.notificationDump())).append('\n');
        if (notif != null) {
            sb.append("zen_mode: mZenMode=").append(safe(notif.zenMode()))
                    .append(", mInterruptionFilter=").append(numOrUnknown(notif.interruptionFilter()))
                    .append(", active_rules=").append(notif.activeRuleCount()).append('\n');
            if (!notif.watchedApps().isEmpty()) {
                sb.append("watched_notification_channels (opaque refs; names/IDs omitted):\n");
                for (NotificationDumpParser.AppNotificationInfo ni : notif.watchedApps().values()) {
                    int blockedGroups = ni.totalBlockedGroups();
                    sb.append("  pkg=").append(ni.packageName()).append(" (uid=").append(ni.uid()).append(')')
                            .append(" app_importance=").append(safe(ni.appImportance()))
                            .append(" blocked_groups=").append(blockedGroups);
                    if (ni.groups().size() < ni.totalGroups()) {
                        sb.append(" groups_showing=").append(ni.groups().size()).append('/').append(ni.totalGroups());
                    }
                    sb.append(" active_channels=").append(ni.totalStandardChannels() - ni.mutedStandardChannels())
                            .append(" muted_channels=").append(ni.mutedStandardChannels())
                            .append(" conversation_channels={total=").append(ni.conversationChannelsTotal())
                            .append(", muted=").append(ni.conversationChannelsMuted()).append('}');
                    if (ni.channels().size() < ni.totalStandardChannels()) {
                        sb.append(" showing=").append(ni.channels().size()).append('/').append(ni.totalStandardChannels());
                    }
                    if (ni.skippedIncompleteChannels() > 0) {
                        sb.append(" skipped_incomplete=").append(ni.skippedIncompleteChannels());
                    }
                    sb.append(":\n");
                    for (NotificationDumpParser.ChannelGroupInfo grp : ni.groups()) {
                        if (grp.blocked()) {
                            sb.append("    group[").append(grp.groupRef()).append(", blocked=true]\n");
                        }
                    }
                    for (NotificationDumpParser.ChannelInfo ch : ni.channels()) {
                        sb.append("    ").append(ch.channelRef())
                                .append("[imp=").append(ch.importance()).append('(').append(importanceLabel(ch.importance())).append(')')
                                .append(", sound=").append(ch.sound().name())
                                .append(", bypass_dnd=").append(ch.bypassDnd())
                                .append(", group_blocked=").append(ch.groupBlocked()).append(']');
                        if (ch.isMuted()) {
                            sb.append(" <-- MUTED");
                        }
                        sb.append('\n');
                    }
                }
            }
        }

        return DiagnosticLogRedactor.redactReport(sb.toString());
    }

    private static ConnectivityDumpParser.NetworkSummary findActiveVpnForUser(
            ConnectivityDumpParser.Report conn, int userId) {
        if (conn == null) return null;
        for (ConnectivityDumpParser.NetworkSummary n : conn.networks()) {
            if (n.isVpn() && "CONNECTED".equals(n.state()) && Boolean.TRUE.equals(n.appliesToUser(userId))) {
                return n;
            }
        }
        return null;
    }

    private static boolean hasUnattributedConnectedVpn(
            ConnectivityDumpParser.Report conn, int userId) {
        if (conn == null) return false;
        for (ConnectivityDumpParser.NetworkSummary n : conn.networks()) {
            if (n.isVpn() && "CONNECTED".equals(n.state()) && n.appliesToUser(userId) == null) {
                return true;
            }
        }
        return false;
    }

    private static String formatVpnOwner(Integer ownerUid, List<WatchedAppInfo> watchedApps) {
        if (ownerUid == null) return "unknown";
        if (watchedApps != null) {
            for (WatchedAppInfo app : watchedApps) {
                if (app.uid() == ownerUid) {
                    return app.packageName() + "(uid=" + ownerUid + ")";
                }
            }
        }
        return "uid=" + ownerUid + "(unwatched_app)";
    }

    private static List<String> findExcludedWatchedApps(
            ConnectivityDumpParser.NetworkSummary vpn, List<WatchedAppInfo> watchedApps) {
        if (vpn == null || watchedApps == null || watchedApps.isEmpty()) return Collections.emptyList();
        List<String> excluded = new ArrayList<>();
        for (WatchedAppInfo app : watchedApps) {
            if (app.uid() < 0 || Integer.valueOf(app.uid()).equals(vpn.ownerUid())) continue;
            if (Boolean.FALSE.equals(vpn.coversUid(app.uid()))) {
                excluded.add(app.packageName());
            }
        }
        return excluded;
    }

    private static String formatAppVpnRoute(
            ConnectivityDumpParser.NetworkSummary vpn, boolean vpnActiveUnknownRouting, int uid) {
        if (vpn == null) return vpnActiveUnknownRouting ? "unknown" : "no_active_vpn";
        if (uid < 0) return "unknown";
        if (Integer.valueOf(uid).equals(vpn.ownerUid())) return "excluded_self_vpn_owner";
        Boolean covered = vpn.coversUid(uid);
        return covered == null ? "unknown" : Boolean.toString(covered);
    }

    private static String formatAppSyncSummary(ContentSyncDumpParser.Report content, String packageName) {
        if (content == null) return "unknown";
        List<String> items = new ArrayList<>();
        for (ContentSyncDumpParser.SyncAuthorityRow row : content.watchedAuthorities()) {
            if (packageName.equals(row.packageName())) {
                items.add(row.authority() + ":enabled=" + tri(row.enabled())
                        + ",fail=" + numOrUnknown(row.failCount()));
            }
        }
        return items.isEmpty() ? "none" : "[" + String.join("; ", items) + "]";
    }

    private static String formatInterruptionFilter(Integer filter) {
        if (filter == null) return "unknown";
        switch (filter) {
            case 1: return "ALL (1)";
            case 2: return "PRIORITY (2)";
            case 3: return "NONE (3)";
            case 4: return "ALARMS (4)";
            default: return "UNKNOWN (" + filter + ")";
        }
    }

    private static String importanceLabel(int imp) {
        switch (imp) {
            case 0: return "NONE";
            case 1: return "MIN";
            case 2: return "LOW";
            case 3: return "DEFAULT";
            case 4: return "HIGH";
            case 5: return "MAX";
            default: return "UNSPECIFIED";
        }
    }

    static String formatDurationMs(long ms) {
        if (ms < 0L) return "unknown";
        long totalSec = ms / 1000L;
        if (totalSec == 0L && ms > 0L) return ms + "ms";
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hours > 0L) return hours + "h" + mins + "m" + secs + "s";
        if (mins > 0L) return mins + "m" + secs + "s";
        return secs + "s";
    }

    private static String formatDate(Long epochMs, ZoneId zone) {
        if (epochMs == null || epochMs <= 0L) return "unknown";
        return DATE_FORMAT.format(Instant.ofEpochMilli(epochMs).atZone(zone));
    }

    private static String formatIpSet(Set<DiagnosticLogRedactor.IpCategory> set) {
        if (set == null || set.isEmpty()) return "[]";
        List<String> labels = new ArrayList<>(set.size());
        for (DiagnosticLogRedactor.IpCategory c : set) {
            labels.add(c.label);
        }
        return "[" + String.join(", ", labels) + "]";
    }

    private static String formatStringList(List<String> list) {
        if (list == null || list.isEmpty()) return "[]";
        return "[" + String.join(", ", list) + "]";
    }

    private static String formatRoutes(boolean v4, boolean v6) {
        if (!v4 && !v6) return "[]";
        if (v4 && v6) return "[v4, v6]";
        return v4 ? "[v4]" : "[v6]";
    }

    private static String sourceTag(SourceResult<?> sr) {
        return sr == null ? "unavailable" : sr.summaryTag();
    }

    private static String sourceStatusName(SourceResult<?> sr) {
        return sr == null ? "unavailable" : sr.status().wireName;
    }

    private static String safe(String s) {
        return (s == null || s.trim().isEmpty()) ? "unknown" : s.trim();
    }

    private static String tri(Boolean b) {
        return b == null ? "unknown" : Boolean.toString(b);
    }

    private static String numOrUnknown(Number n) {
        return n == null ? "unknown" : n.toString();
    }
}

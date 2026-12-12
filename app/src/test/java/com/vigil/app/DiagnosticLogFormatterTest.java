package com.vigil.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class DiagnosticLogFormatterTest {

    @Test
    public void formatsFullGrantedReportWithSortedQuickFlagsOverviewAndSectionOrdering() {
        long now = Instant.parse("2026-12-12T11:15:30Z").toEpochMilli();
        DiagnosticLogFormatter.DeviceInfo dev = new DiagnosticLogFormatter.DeviceInfo(
                "1.4.3", 19, "stable", "com.vigil.app", true, 0,
                "Xiaomi", "2410DPN6CC", "17", 37,
                "HyperOS 2.0.105.0.VNACNXM", "hyperos_2", "cn",
                true, true, true, true, false, true, false, false, true);
        DiagnosticLogFormatter.GmsInfo gms = new DiagnosticLogFormatter.GmsInfo(
                true, true, "26.11.34", 261134044L, 10228, 36,
                true, false, true, 9, NetworkProbe.State.REACHABLE);
        DiagnosticLogFormatter.NetworkApiInfo netApi = new DiagnosticLogFormatter.NetworkApiInfo(
                true, Arrays.asList("WIFI", "VPN"), true, false, false, false, true,
                false, "none", "DISABLED", "tun0", 9000,
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                Collections.singleton(DiagnosticLogRedactor.IpCategory.FAKEIP_198_18),
                true, false);
        DiagnosticLogFormatter.SyncApiInfo syncApi = new DiagnosticLogFormatter.SyncApiInfo(true, true);
        DiagnosticLogFormatter.SystemPowerApiInfo powerApi = new DiagnosticLogFormatter.SystemPowerApiInfo(
                1, false, false, false, true, "settings_system", 2, false);

        GmsConnectionState.QueryResult verdict = new GmsConnectionState.QueryResult(
                EnhancedStatus.Result.CONNECTED,
                new GmsConnectionState.Stability("02:46", 11, 433, "SSL_HANDSHAKE"));
        Map<String, GcmDiagnosticDumpParser.ClientQueueEntry> queue = new LinkedHashMap<>();
        queue.put("com.google.android.gm", new GcmDiagnosticDumpParser.ClientQueueEntry("v65123456", "1.000"));
        GcmDiagnosticDumpParser.Report gcm = new GcmDiagnosticDumpParser.Report(
                verdict,
                "mtalk.google.com (<fakeip_198_18>):5228",
                524, 0, 0, "alarm(06:13 initial: 540s)", 100, false, true,
                470000L, 110000L, 1730000L, 0, 0, 2, false,
                "OFF", "PT7.169S", "FALLBACK_NONE", true,
                "WiFi(1)#102", "WiFi(1)#102", "WiFi(1)#102",
                24, queue,
                Collections.singletonList(new GcmDiagnosticDumpParser.HourlyRow(
                        "12-12 10:00", 4, 11, "SSL_HANDSHAKE", 5, 1, "433s", 0)),
                Collections.emptyList(),
                Collections.singletonList("12-12 19:02:35.073 net=1 Close err:20 time:299"),
                8,
                Collections.emptyList(),
                // Historical unacked count in 24h without a recent unacked broadcast in baseVerdict must NOT fire ERR.
                Collections.singletonMap("com.google.android.gm", new GcmDiagnosticDumpParser.BroadcastCounts(5, 2, 0)),
                GcmDiagnosticDumpParser.BroadcastCounts.ZERO,
                false);

        ConnectivityDumpParser.NetworkSummary vpn = new ConnectivityDumpParser.NetworkSummary(
                105, Collections.singletonList("VPN"), "CONNECTED", true, false, false, false, false,
                "tun0", 9000,
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                Collections.singleton(DiagnosticLogRedactor.IpCategory.FAKEIP_198_18),
                true, false, 10310, Collections.singletonList(102),
                Arrays.asList(new ConnectivityDumpParser.UidRange(0, 10227),
                        new ConnectivityDumpParser.UidRange(10229, 99999)));
        ConnectivityDumpParser.Report conn = new ConnectivityDumpParser.Report(
                102, Collections.singletonList(vpn));

        ContentSyncDumpParser.Report content = new ContentSyncDumpParser.Report(
                true, false, "disabled", true, false, false, 0, 0, 1,
                Arrays.asList(
                        new ContentSyncDumpParser.SyncAuthorityRow(
                                "acct#1", "com.google", "gmail-ls", "com.google.android.gm",
                                "1", false, 14, 3, "2026-12-12 14:20", "none"),
                        new ContentSyncDumpParser.SyncAuthorityRow(
                                "acct#2", "com.google", "contacts", "org.telegram.messenger",
                                "1", true, 5, 1, "2026-12-12 14:25", "in 60s")));

        NotificationDumpParser.AppNotificationInfo gmNotif = new NotificationDumpParser.AppNotificationInfo(
                "com.google.android.gm", 10183, "DEFAULT",
                Collections.emptyList(), 25, 1,
                Collections.singletonList(new NotificationDumpParser.ChannelInfo(
                        "ch#1", 0, NotificationDumpParser.SoundKind.SILENT, false, false)),
                2, 1, 3, 0, 0, 1);
        NotificationDumpParser.Report notif = new NotificationDumpParser.Report(
                1, "ZEN_MODE_OFF", 0, Collections.emptyList(),
                Collections.singletonMap("com.google.android.gm", gmNotif));

        NetPolicyDumpParser.Report netPol = new NetPolicyDumpParser.Report(
                false, false, false, false, false, Collections.singleton("rmnet_data0"),
                Collections.singletonMap(10228, new NetPolicyDumpParser.UidPolicyInfo(
                        10228, 4, "ALLOW_METERED_BACKGROUND", true, true, true, "BFGS", "APP_BACKGROUND", "NONE")));

        GreezerParser.MultiUidReport greezer = new GreezerParser.MultiUidReport(
                Collections.singletonMap(10228, new GreezerParser.UidFreezeStats(2, 600_000L, true)),
                new java.util.HashSet<>(Arrays.asList(10228, 10294)));
        DeviceIdleParser.DeepDozeInfo doze = new DeviceIdleParser.DeepDozeInfo(15_000L, 15_000L, 5_000L, 15_000L);

        List<DiagnosticLogFormatter.WatchedAppInfo> watched = Arrays.asList(
                new DiagnosticLogFormatter.WatchedAppInfo(
                        "com.google.android.gm", "Gmail", 10183, "2026.11.24", 65123456L, 35,
                        now - 86_400_000L, now, "com.android.vending", true,
                        AutostartStatusReader.Status.ENABLED, true, false, false, false, false),
                new DiagnosticLogFormatter.WatchedAppInfo(
                        "org.telegram.messenger", "Telegram", 10294, "11.5.2", 54321L, 35,
                        now - 86_400_000L, now, "com.miui.huanji", true,
                        AutostartStatusReader.Status.ENABLED, true, false, false, false, false));

        DiagnosticLogFormatter.DiagnosticLogReport report = new DiagnosticLogFormatter.DiagnosticLogReport(
                now, ZoneOffset.UTC, 620L, dev, gms, netApi, syncApi, powerApi,
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.OK, gcm, 110L),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.OK, conn, 85L),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.OK, content, 70L),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.OK, notif, 120L),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.OK, netPol, 60L),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.OK, greezer, 90L),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.OK, doze, 40L),
                watched);

        List<DiagnosticLogFormatter.QuickFlag> flags = DiagnosticLogFormatter.evaluateQuickFlags(report);
        for (int i = 1; i < flags.size(); i++) {
            assertTrue("QuickFlags must be sorted ERR -> WARN -> INFO",
                    flags.get(i - 1).severity().ordinal() <= flags.get(i).severity().ordinal());
        }

        String formatted = DiagnosticLogFormatter.format(report);

        assertTrue(formatted.contains("=== VIGIL DIAGNOSTIC LOG (v1) ==="));
        assertTrue(formatted.contains("overview: fcm=CONNECTED, mtalk=REACHABLE, net=WIFI+VPN, vpn=true, grant=READY, watched=2"));
        assertTrue(formatted.contains("user_notes: (optional: affected app, time, expected alert)"));
        assertTrue(formatted.contains("VPN_EXCLUDES_GMS"));
        assertTrue(formatted.contains("IDLE_DROP_BEFORE_HEARTBEAT"));
        assertTrue(formatted.contains("FREQUENT_FCM_DROPS_24H"));
        assertTrue(formatted.contains("GMS_NOT_IN_HYPEROS_UNRESTRICTED_LIST"));
        assertTrue(formatted.contains("GMS_CURRENTLY_FROZEN"));
        assertTrue(formatted.contains("SYNC_ONLY_WIFI_ON"));
        assertTrue(formatted.contains("WATCHED_SYNC_DISABLED"));
        assertTrue(formatted.contains("WATCHED_SYNC_BACKOFF"));
        assertTrue(formatted.contains("APP_CHANNELS_MUTED"));
        assertTrue(formatted.contains("APP_POSSIBLE_MIGRATION_STALE_TOKEN"));
        assertTrue(formatted.contains("DEEP_DOZE_SHORTENED"));
        assertTrue(formatted.contains("SSL_HANDSHAKE (TLS_FAILED)"));
        assertTrue(formatted.contains("HyperOS 2.0.105.0.VNACNXM"));
        assertTrue(formatted.contains("skipped_incomplete=1"));
        assertTrue("Full blocked group count must appear even when groups list is capped",
                formatted.contains("blocked_groups=1"));
        assertTrue(formatted.contains("groups_showing=0/25"));
        assertTrue("Missing NetPolicy UID must report unlisted/unknown rather than NONE",
                formatted.contains("netpolicy=unlisted, net_effective_block=unknown"));

        // Non-regression for removed false-alarm flags.
        assertFalse("Clock valid=false must not fire SYSTEM_CLOCK_INVALID ERR",
                formatted.contains("SYSTEM_CLOCK_INVALID"));
        assertFalse("Cumulative historical sync failCount must not fire WATCHED_SYNC_FAILING",
                formatted.contains("WATCHED_SYNC_FAILING"));
        assertFalse("Historical unacked broadcast cleared by newer events must not fire WATCHED_APP_UNACKED_FCM",
                formatted.contains("WATCHED_APP_UNACKED_FCM"));

        // Section ordering: [WATCHED APPS] immediately after [DEVICE & VIGIL], before [NOTIFICATION & DND].
        int idxDevice = formatted.indexOf("[DEVICE & VIGIL]");
        int idxWatched = formatted.indexOf("[WATCHED APPS]");
        int idxFcm = formatted.indexOf("[FCM CONNECTION & 24H TELEMETRY]");
        int idxNotif = formatted.indexOf("[NOTIFICATION & DND]");
        assertTrue(idxDevice > 0 && idxDevice < idxWatched && idxWatched < idxFcm && idxFcm < idxNotif);
    }

    @Test
    public void multiUserWorkProfileVpnDoesNotTriggerUser0ExclusionFlag() {
        long now = Instant.parse("2026-12-12T12:00:00Z").toEpochMilli();
        DiagnosticLogFormatter.DeviceInfo dev = new DiagnosticLogFormatter.DeviceInfo(
                "1.4.3", 19, "stable", "com.vigil.app", true, 0,
                "Google", "Pixel", "17", 37, "Android", "aosp_other", "unknown",
                true, true, true, true, false, false, false, false, false);
        DiagnosticLogFormatter.GmsInfo gms = new DiagnosticLogFormatter.GmsInfo(
                true, true, "26.11.34", 261134044L, 10228, 36,
                true, null, false, 0, NetworkProbe.State.REACHABLE);
        DiagnosticLogFormatter.NetworkApiInfo netApi = new DiagnosticLogFormatter.NetworkApiInfo(
                true, Collections.singletonList("WIFI"), true, false, false, false, false,
                false, "none", "DISABLED", "wlan0", 1500,
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                true, false);

        // Work-profile VPN (user 10, uid 1010310) only covers 1000000-1099999; must NOT flag user 0 GMS!
        ConnectivityDumpParser.NetworkSummary workVpn = new ConnectivityDumpParser.NetworkSummary(
                109, Collections.singletonList("VPN"), "CONNECTED", true, false, false, false, false,
                "tun1", 1500,
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                true, false, 1010310, Collections.singletonList(102),
                Collections.singletonList(new ConnectivityDumpParser.UidRange(1000000, 1099999)));
        ConnectivityDumpParser.Report conn = new ConnectivityDumpParser.Report(
                102, Collections.singletonList(workVpn));

        DiagnosticLogFormatter.DiagnosticLogReport report = new DiagnosticLogFormatter.DiagnosticLogReport(
                now, ZoneOffset.UTC, 100L, dev, gms, netApi,
                new DiagnosticLogFormatter.SyncApiInfo(true, null),
                new DiagnosticLogFormatter.SystemPowerApiInfo(1, false, false, false, true, "unavailable", null, false),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.TRUNCATED, null, 200L),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.OK, conn, 50L),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                Collections.emptyList());

        String formatted = DiagnosticLogFormatter.format(report);
        assertFalse("Work-profile VPN must not fire VPN_EXCLUDES_GMS for user 0",
                formatted.contains("VPN_EXCLUDES_GMS"));
        assertTrue("Truncated dump status must render explicitly",
                formatted.contains("gcm_dump_status: truncated"));
    }

    @Test
    public void sanitizesHostileDominantErrorAndLeavesUnattributedVpnUnknown() {
        long now = Instant.parse("2026-12-12T12:00:00Z").toEpochMilli();
        DiagnosticLogFormatter.DeviceInfo dev = new DiagnosticLogFormatter.DeviceInfo(
                "1.4.3", 19, "stable", "com.vigil.app", true, 0,
                "Google", "Pixel", "17", 37, "Android", "aosp_other", "unknown",
                true, true, true, true, false, false, false, false, false);
        DiagnosticLogFormatter.GmsInfo gms = new DiagnosticLogFormatter.GmsInfo(
                true, true, "26.11.34", 261134044L, 10228, 36,
                true, null, false, 0, NetworkProbe.State.REACHABLE);
        DiagnosticLogFormatter.NetworkApiInfo netApi = new DiagnosticLogFormatter.NetworkApiInfo(
                true, Arrays.asList("WIFI", "VPN"), true, false, false, false, true,
                false, "none", "DISABLED", "tun0", 1500,
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                true, false);

        GmsConnectionState.QueryResult hostileVerdict = new GmsConnectionState.QueryResult(
                EnhancedStatus.Result.CONNECTED,
                new GmsConnectionState.Stability("01:00", 8, 90, "com.secret.pkg/leak"));
        GcmDiagnosticDumpParser.Report gcm = new GcmDiagnosticDumpParser.Report(
                hostileVerdict, "mtalk.google.com (<ipv4_public>):5228",
                10, 0, 0, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null,
                0, Collections.emptyMap(), Collections.emptyList(), Collections.emptyList(),
                Collections.emptyList(), 0, Collections.emptyList(), Collections.emptyMap(),
                GcmDiagnosticDumpParser.BroadcastCounts.ZERO, false);

        // Unattributed VPN (ownerUid=null, empty uidRanges) must render applies_to_user=unknown and vpn_routed=unknown.
        ConnectivityDumpParser.NetworkSummary unattributedVpn = new ConnectivityDumpParser.NetworkSummary(
                110, Collections.singletonList("VPN"), "CONNECTED", true, false, false, false, false,
                "tun0", 1500,
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                true, false, null, Collections.emptyList(), Collections.emptyList());
        ConnectivityDumpParser.Report conn = new ConnectivityDumpParser.Report(
                102, Collections.singletonList(unattributedVpn));

        DiagnosticLogFormatter.WatchedAppInfo app = new DiagnosticLogFormatter.WatchedAppInfo(
                "com.google.android.gm", "Gmail", 10183, "2026.11.24", 1L, 35,
                now, now, "com.android.vending", true,
                AutostartStatusReader.Status.ENABLED, true, false, false, false, false);

        DiagnosticLogFormatter.DiagnosticLogReport report = new DiagnosticLogFormatter.DiagnosticLogReport(
                now, ZoneOffset.UTC, 100L, dev, gms, netApi,
                new DiagnosticLogFormatter.SyncApiInfo(true, null),
                new DiagnosticLogFormatter.SystemPowerApiInfo(1, false, false, false, true, "unavailable", null, false),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.OK, gcm, 50L),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.OK, conn, 50L),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                Collections.singletonList(app));

        String formatted = DiagnosticLogFormatter.format(report);
        assertFalse("Hostile dominantError24h must never leak into flags or stability_24h",
                formatted.contains("com.secret.pkg"));
        assertTrue(formatted.contains("dominant_error=unknown"));
        assertTrue(formatted.contains("dominant=unknown"));
        assertTrue(formatted.contains("applies_to_user=unknown"));
        assertTrue(formatted.contains("vpn_routed=unknown"));
    }

    @Test
    public void formatsUngrantedAndPartialFailureGracefully() {
        long now = Instant.parse("2026-12-12T12:00:00Z").toEpochMilli();
        DiagnosticLogFormatter.DeviceInfo dev = new DiagnosticLogFormatter.DeviceInfo(
                "1.4.3", 19, "debug", "com.vigil.app", true, 0,
                "Google", "Pixel", "17", 37, "Android", "aosp_other", "unknown",
                false, false, false, false, false, false, false, false, false);
        DiagnosticLogFormatter.GmsInfo gms = new DiagnosticLogFormatter.GmsInfo(
                true, true, "26.11.34", 261134044L, 10228, 36,
                true, null, false, 0, NetworkProbe.State.REACHABLE);
        DiagnosticLogFormatter.NetworkApiInfo netApi = new DiagnosticLogFormatter.NetworkApiInfo(
                true, Collections.singletonList("WIFI"), true, false, false, false, false,
                false, "none", "DISABLED", "wlan0", 1500,
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                Collections.singleton(DiagnosticLogRedactor.IpCategory.PRIVATE_V4),
                true, false);

        DiagnosticLogFormatter.DiagnosticLogReport report = new DiagnosticLogFormatter.DiagnosticLogReport(
                now, ZoneOffset.UTC, 95L, dev, gms, netApi,
                new DiagnosticLogFormatter.SyncApiInfo(true, null),
                new DiagnosticLogFormatter.SystemPowerApiInfo(1, false, false, false, true, "unavailable", null, false),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.PERMISSION_DENIED, null, 15L),
                DiagnosticLogFormatter.SourceResult.of(DiagnosticLogFormatter.SourceStatus.TIMEOUT, null, 3500L),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                DiagnosticLogFormatter.SourceResult.notGranted(),
                Collections.emptyList());

        String formatted = DiagnosticLogFormatter.format(report);
        assertTrue(formatted.contains("DIAGNOSTIC_ACCESS_NOT_GRANTED"));
        assertTrue(formatted.contains("NO_WATCHED_APPS"));
        assertTrue(formatted.contains("gcm_dump_status: not_granted"));
        assertTrue(formatted.contains("connectivity_dump_status: permission_denied"));
        assertTrue(formatted.contains("content_dump_status: timeout"));
        assertEquals("overview must reflect NOT_GRANTED when grant is missing",
                true, formatted.contains("overview: fcm=NOT_GRANTED, mtalk=REACHABLE, net=WIFI, vpn=false, grant=NOT_READY, watched=0"));
        assertFalse(formatted.contains("VPN_EXCLUDES_GMS"));
    }
}

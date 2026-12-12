package com.vigil.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.Set;
import org.junit.Test;

public class GcmDiagnosticDumpParserTest {

    @Test
    public void parsesAndroid17GcmDumpStripsDeviceIdAndFiltersUnwatchedPackages() throws IOException {
        String dump = "SERVICE com.google.android.gms/.gcm.GcmService ec581d2 pid=1234 user=0\n"
                + "  Client:\n"
                + "    DeviceID: 3838383958488994539\n"
                + "    connected=mtalk.google.com/198.18.5.44,port=5228\n"
                + "    streamId=2/1,connects=523,failedLogins=0,lastConnectionDurationS=0\n"
                + "    connectTime=04:11/00:00\n"
                + "    Heartbeat: alarm(04:48 initial: 540s)\n"
                + "    Last ping: 100\n"
                + "    Adaptive Heartbeat type 0: false\n"
                + "    Adaptive Heartbeat type 1: true\n"
                + "    HB algorithm: FastSlowHeartbeatAlgorithm{interval_range: [110000, 1730000], good_heartbeat_count: 2, bad_heartbeat_count: 1, heartbeat_interval: 470000, phase: 2}\n"
                + "    Seen good heartbeat in last connection? false\n"
                + "    Reconnect Scheduler Alarm: OFF\n"
                + "    Global backoff: PT7.169S\n"
                + "    Fallback mode: FALLBACK_NONE\n"
                + "    Supports restricted networks: true\n"
                + "    Is client connected: true\n"
                + "    Network Status:\n"
                + "      Active:           GcmNetwork{102 WiFi(1)}\n"
                + "      Preferred:        GcmNetwork{102 WiFi(1)}\n"
                + "      In-use by client: GcmNetwork{102 WiFi(1)}\n"
                + "    12-12 18:45:00.100 net=1: Close err:20 time:300\n"
                + "    12-12 18:50:00.200 net=1: Close err:20 time:299\n"
                + "    12-12 18:55:00.300 net=1: Close err:20 time:301\n"
                + "    12-12 18:55:10.400 net=1: Sent LoginRequest; HB interval sent: 470000\n"
                + "    12-12 18:55:10.500 net=1: Connected\n"
                + "    12-12 18:56:00.100 net=1: Successful broadcast to com.google.android.gm:0 (HIGH 56ms 0:1797000000000000%abcd)\n"
                + "    12-12 18:56:05.200 net=1: No response to broadcast from com.secret.unwatched:0 (HIGH)\n"
                + "    12-12 18:56:08.300 net=1: Successful broadcast to com.secret.unwatched:0 (NORMAL)\n"
                + "    Apps supporting client queue:\n"
                + "    com.google.android.gm:0 v65123456\n"
                + "    com.secret.unwatched:0 v999\n"
                + "    Affinity Scores:\n"
                + "    com.google.android.gm:0 1.000\n"
                + "    com.secret.unwatched:0 0.500\n"
                + "=== Enhanced GcmService Diagnostics ===\n"
                + "Hour (UTC)        | Conns | Drops | MaxLat | HiPri | Delay | HB>2s | Primary Error\n"
                + "12-12 17:00       | 4     | 3     | 180s   | 12    | 2     | 1     | SSL_HANDSHAKE\n"
                + "12-12 18:00       | 2     | 1     | 45s    | 8     | 0     | 0     | IO_FIN\n";

        Set<String> watched = Collections.singleton("com.google.android.gm");
        long now = Instant.parse("2026-12-12T19:00:00Z").toEpochMilli();
        GcmDiagnosticDumpParser.Report report = GcmDiagnosticDumpParser.parse(
                new StringReader(dump), 0, watched, now, ZoneOffset.UTC);

        assertNotNull(report);
        assertEquals(EnhancedStatus.Result.CONNECTED, report.baseVerdict().result());
        assertEquals("mtalk.google.com (<fakeip_198_18>):5228", report.sanitizedEndpoint());
        assertEquals(Integer.valueOf(523), report.connectsCount());
        assertEquals(Long.valueOf(470000L), report.hbIntervalMs());
        assertEquals(3, report.shortIdleCloseCount());
        assertEquals(2, report.clientQueueTotal());
        assertTrue(report.watchedClientQueue().containsKey("com.google.android.gm"));
        assertFalse(report.watchedClientQueue().containsKey("com.secret.unwatched"));
        assertEquals("v65123456", report.watchedClientQueue().get("com.google.android.gm").versionTag());
        assertEquals("1.000", report.watchedClientQueue().get("com.google.android.gm").affinityScore());
        assertEquals(2, report.hourlyRows().size());
        assertEquals("SSL_HANDSHAKE", report.hourlyRows().get(0).primaryError());
        assertEquals(1, report.watchedBroadcasts().size());
        assertEquals("com.google.android.gm", report.watchedBroadcasts().get(0).packageName());
        assertEquals("HIGH", report.watchedBroadcasts().get(0).priority());
        assertEquals("56ms", report.watchedBroadcasts().get(0).duration());
        assertEquals(1, report.unwatchedBroadcastCounts().ok());
        assertEquals(1, report.unwatchedBroadcastCounts().unacked());

        // Ensure DeviceID, raw IP, and unwatched package never appear in events.
        for (String ev : report.recentConnectionEvents()) {
            assertFalse(ev.contains("3838383958488994539"));
            assertFalse(ev.contains("com.secret.unwatched"));
        }
    }

    @Test
    public void rejectsFreeTextInAllowlistedFieldsAndReturnsNullOnCommandFailures() throws IOException {
        long now = Instant.parse("2026-12-12T19:00:00Z").toEpochMilli();
        assertNull("Permission denial must return null",
                GcmDiagnosticDumpParser.parse(
                        new StringReader("Permission Denial: can't dump ActivityManager from pid=1"),
                        0, Collections.emptySet(), now, ZoneOffset.UTC));
        assertNull("No services match must return null",
                GcmDiagnosticDumpParser.parse(
                        new StringReader("ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  (nothing)\n"),
                        0, Collections.emptySet(), now, ZoneOffset.UTC));
        assertNull("Dump timeout must return null",
                GcmDiagnosticDumpParser.parse(
                        new StringReader("DUMP TIMEOUT (3s)\n"),
                        0, Collections.emptySet(), now, ZoneOffset.UTC));

        String hostileFields = "SERVICE com.google.android.gms/.gcm.GcmService ec581d2 pid=1234 user=0\n"
                + "  Client:\n"
                + "    connected=mtalk.google.com/142.250.199.188,port=5228\n"
                + "    Heartbeat: alarm(secret_token_leaked)\n"
                + "    Reconnect Scheduler Alarm: /data/user/0/com.secret.app\n"
                + "    Global backoff: free_text_secret\n"
                + "    Fallback mode: ARBITRARY_SECRET_FALLBACK\n"
                + "    Is client connected: true\n"
                + "=== Enhanced GcmService Diagnostics ===\n"
                + "Hour (UTC)        | Conns | Drops | MaxLat | Primary Error\n"
                + "12-12 17:00       | 4     | 3     | bad_val| com.secret.pkg/leak\n"
                + "12-12 18:00       | 2     | 2     | 10s    | SSL_SECRET_SUFFIX\n"
                + "=== Outage Incidents ===\n"
                + "#1 2026-12-12 18:00:00 UTC | duration=30s | status=SECRET_STATE | root_failure=MY_SECRET_ERR\n";

        GcmDiagnosticDumpParser.Report r = GcmDiagnosticDumpParser.parse(
                new StringReader(hostileFields), 0, Collections.emptySet(), now, ZoneOffset.UTC);
        assertNotNull(r);
        assertNull(r.heartbeatLine());
        assertNull(r.reconnectAlarm());
        assertNull(r.globalBackoff());
        assertNull("Non-allowlisted fallback mode must be rejected", r.fallbackMode());
        assertEquals(2, r.hourlyRows().size());
        assertEquals("unknown", r.hourlyRows().get(0).primaryError());
        assertEquals("unknown", r.hourlyRows().get(0).maxLat());
        assertEquals("SSL_SECRET_SUFFIX must normalize to canonical TLS_FAILED without echoing secret",
                "TLS_FAILED", r.hourlyRows().get(1).primaryError());
        assertEquals(1, r.incidents().size());
        assertEquals("unknown", r.incidents().get(0).status());
        assertEquals("unknown", r.incidents().get(0).rootFailure());
        assertFalse(r.toString().contains("secret"));
        assertFalse(r.toString().contains("SECRET"));
    }

    @Test
    public void scansFailureBeyond256KiBAndParsesLargeValidDumpBeyond256KiB() throws IOException {
        long now = Instant.parse("2026-12-12T19:00:00Z").toEpochMilli();
        StringBuilder large = new StringBuilder(310_000);
        large.append("SERVICE com.google.android.gms/.gcm.GcmService ec581d2 pid=1234 user=0\n")
                .append("  Client:\n")
                .append("    connected=mtalk.google.com/198.18.5.44,port=5228\n")
                .append("    Is client connected: true\n")
                .append("    Apps supporting client queue:\n");
        for (int i = 0; i < 6500; i++) {
            large.append("    com.example.bulk.package").append(i).append(":0 v100000001\n");
        }
        String basePrefix = large.toString();
        assertTrue("Fixture must exceed 256 KiB", basePrefix.length() > 262144);

        // 1. Failure marker after 256 KiB must still return null.
        String withLateTimeout = basePrefix + "*** SERVICE 'activity' DUMP TIMEOUT (3000ms) EXPIRED ***\n";
        assertNull("Late DUMP TIMEOUT past 256 KiB must fail parser",
                GcmDiagnosticDumpParser.parse(new StringReader(withLateTimeout), 0, Collections.emptySet(), now, ZoneOffset.UTC));

        // 2. Valid Enhanced Diagnostics table after 256 KiB must still parse cleanly via compact verdict slice.
        String withLateTable = basePrefix
                + "=== Enhanced GcmService Diagnostics ===\n"
                + "Hour (UTC)        | Conns | Drops | MaxLat | Primary Error\n"
                + "12-12 18:00       | 3     | 6     | 120s   | IO_FIN\n";
        GcmDiagnosticDumpParser.Report parsed = GcmDiagnosticDumpParser.parse(
                new StringReader(withLateTable), 0, Collections.emptySet(), now, ZoneOffset.UTC);
        assertNotNull("Large valid >256 KiB GCM dump must parse cleanly", parsed);
        assertEquals(EnhancedStatus.Result.CONNECTED, parsed.baseVerdict().result());
        assertEquals(Integer.valueOf(6), parsed.baseVerdict().stability().totalDrops24h());
        assertEquals(1, parsed.hourlyRows().size());
    }
}

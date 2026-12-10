package com.vigil.app;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class GmsConnectionStateTest {
    private static final String HEADER = "SERVICE com.google.android.gms/.gcm.GcmService abc123 pid=1234 user=0\n  Client:\n";
    private static final String LIVE = "    connected=mtalk.google.com/192.0.2.1,port=5228\n    streamId=2/1\n    ReconnectManager OFF Connected\n";
    @Test public void aDifferentServiceBeforeGmsCannotBypassTheSingleServiceRule() {
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED,GmsConnectionState.parse(
                "SERVICE com.example/.Other abcd pid=999 user=0\nClient:\n"+HEADER+LIVE,0));
    }
    @Test public void modernAndLegacyCurrentFieldsMustAgree() {
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED,GmsConnectionState.parse(
                HEADER+LIVE.replace("OFF Connected","ON Disconnected")+"Is client connected: true\n",0));
    }
    @Test public void currentEndpointAndManagerConfirmConnection() {
        assertEquals(EnhancedStatus.Result.CONNECTED, GmsConnectionState.parse(HEADER + LIVE, 0));
        assertEquals(EnhancedStatus.Result.CONNECTED, GmsConnectionState.parse(HEADER + LIVE.replace("OFF", "ON"), 0));
    }
    @Test public void historicalEventsAndNetworkStatusCannotConfirmConnection() {
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED, GmsConnectionState.parse(HEADER +
                "12-01 10:00 net=1: Connected\nLast network state notification: CONNECTED\n", 0));
    }
    @Test public void conflictingFieldsStayUnknown() {
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED, GmsConnectionState.parse(HEADER + LIVE.replace("OFF Connected", "OFF Disconnected"), 0));
    }
    @Test public void explicitDisconnectIsNotInferredFromAnAbsentSocket() {
        assertEquals(EnhancedStatus.Result.DISCONNECTED, GmsConnectionState.parse(HEADER + "connected=null\nReconnectManager ON Disconnected\n", 0));
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED, GmsConnectionState.parse(HEADER, 0));
    }
    @Test public void multipleProfilesAndMismatchedUserAreRejected() {
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED, GmsConnectionState.parse(HEADER + LIVE + HEADER + LIVE, 0));
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED, GmsConnectionState.parse(HEADER + LIVE, 999));
        assertEquals(EnhancedStatus.Result.CONNECTED, GmsConnectionState.parse(HEADER.replace("user=0", "user=999") + LIVE, 999));
    }
    @Test public void missingProfileIdentityAndOtherComponentsAreRejected() {
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED, GmsConnectionState.parse(HEADER.replace(" user=0", "") + LIVE, 0));
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED, GmsConnectionState.parse(HEADER.replace("GcmService", "OtherService") + LIVE, 0));
    }
    @Test public void deniedOrMissingServiceIsNotDisconnected() {
        assertEquals(EnhancedStatus.Result.SYSTEM_RESTRICTED, GmsConnectionState.parse("Permission Denial: " + HEADER + LIVE, 0));
        assertEquals(EnhancedStatus.Result.SERVICE_UNAVAILABLE, GmsConnectionState.parse("No services match: GcmService", 0));
    }
    @Test public void taskHistoryCannotOverrideCurrentState() {
        assertEquals(EnhancedStatus.Result.CONNECTED, GmsConnectionState.parse(HEADER + LIVE +
                "Apps supporting client queue:\nconnected=null\nReconnectManager ON Disconnected\n", 0));
    }
    @Test public void duplicateFieldsAndTruncatedRepliesCannotGiveAVerdict() {
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED, GmsConnectionState.parse(HEADER + LIVE + LIVE, 0));
        assertEquals(EnhancedStatus.Result.READ_FAILED, GmsConnectionState.parse(HEADER + LIVE + "\nFailure while dumping the service: timeout", 0));
        assertEquals(EnhancedStatus.Result.NO_DATA, GmsConnectionState.parse(HEADER + LIVE + new String(new char[262144]), 0));
    }
    @Test public void currentGmsClientFlagAndEndpointConfirmConnection() {
        assertEquals(EnhancedStatus.Result.CONNECTED,GmsConnectionState.parse(HEADER+
                "connected=mtalk.google.com/192.0.2.1,port=5228\nReconnect Scheduler Alarm: OFF\nIs client connected: true\n",0));
    }
    @Test public void currentGmsExplicitFalseConfirmsNotConnectedWithoutAnEndpoint() {
        assertEquals(EnhancedStatus.Result.DISCONNECTED,GmsConnectionState.parse(HEADER+
                "Reconnect Scheduler Alarm: OFF\nIs client connected: false\n",0));
    }
    @Test public void contradictoryModernFieldsAreRejected() {
        String peer="connected=mtalk.google.com/192.0.2.1,port=5228\n";
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED,GmsConnectionState.parse(HEADER+peer+"Is client connected: false\n",0));
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED,GmsConnectionState.parse(HEADER+"Is client connected: true\n",0));
        assertEquals(EnhancedStatus.Result.FORMAT_UNSUPPORTED,GmsConnectionState.parse(HEADER+peer+"Is client connected: true\nIs client connected: true\n",0));
    }
    @Test public void extractsSessionUptimeOnlyForConnectedClientBeforeQueueBoundary() {
        GmsConnectionState.QueryResult hours = GmsConnectionState.parseDetailed(HEADER
                + "    connected=mtalk.google.com/192.0.2.1,port=5228\n"
                + "    connectTime=1:08:52/00:00\n"
                + "    Is client connected: true\n", 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, hours.result());
        assertEquals("1:08:52", hours.stability().sessionUptime());
        assertNull(hours.stability().totalDrops24h());

        GmsConnectionState.QueryResult minutes = GmsConnectionState.parseDetailed(HEADER
                + "    connected=mtalk.google.com/192.0.2.1,port=5228\n"
                + "    connectTime=18:56/00:00\n"
                + "    Is client connected: true\n", 0);
        assertEquals("18:56", minutes.stability().sessionUptime());

        GmsConnectionState.QueryResult afterQueue = GmsConnectionState.parseDetailed(HEADER + LIVE
                + "Apps supporting client queue:\n"
                + "    connectTime=9:59:59/00:00\n", 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, afterQueue.result());
        assertNull(afterQueue.stability().sessionUptime());

        GmsConnectionState.QueryResult disconnected = GmsConnectionState.parseDetailed(HEADER
                + "    connectTime=00:00/04:12\n"
                + "    Is client connected: false\n", 0);
        assertEquals(EnhancedStatus.Result.DISCONNECTED, disconnected.result());
        assertNull(disconnected.stability().sessionUptime());
    }
    @Test public void parsesEnhancedDiagnostics24hTableAndPicksWeightedDominantError() {
        String table = "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "Hour (UTC)  | Conns | Drops | Primary Error               | HiPri | Delay | MaxLat | HB>2s\n"
                + "------------+-------+-------+-----------------------------+-------+-------+--------+------\n"
                + "12-07 04:00 |    13 |    13 | IO_FIN                      |    91 |    45 |   268s |     0\n"
                + "12-07 05:00 |     4 |     3 | CONNECTION_REFUSED_REMOTELY |   113 |    28 |  1087s |     1\n\n"
                + "Other trailing section\n";
        GmsConnectionState.QueryResult result = GmsConnectionState.parseDetailed(
                HEADER + LIVE + "    connectTime=1:08:52/00:00\n" + table, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, result.result());
        assertEquals("1:08:52", result.stability().sessionUptime());
        assertEquals(Integer.valueOf(16), result.stability().totalDrops24h());
        assertEquals(Integer.valueOf(1087), result.stability().maxLatencySec24h());
        assertEquals("IO_FIN", result.stability().dominantError24h());

        String tieTable = "Enhanced GcmService Diagnostics\n"
                + "Hour (UTC)  | Conns | Drops | Primary Error | MaxLat\n"
                + "12-07 04:00 |     5 |     4 | IO_FIN        |    12s\n"
                + "12-07 05:00 |     4 |     4 | TIMEOUT       |   850ms\n";
        GmsConnectionState.QueryResult tie = GmsConnectionState.parseDetailed(HEADER + LIVE + tieTable, 0);
        assertEquals(Integer.valueOf(8), tie.stability().totalDrops24h());
        assertEquals(Integer.valueOf(12), tie.stability().maxLatencySec24h());
        assertEquals("TIMEOUT", tie.stability().dominantError24h());
    }
    @Test public void preserves24hTableWhileOmittingSessionUptimeWhenDisconnected() {
        String dump = HEADER
                + "    connectTime=1:00:00/00:00\n"
                + "    Is client connected: false\n"
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "Hour (UTC)  | Conns | Drops | Primary Error | MaxLat\n"
                + "12-07 05:00 |     3 |     3 | IO_FIN        |   120s\n";
        GmsConnectionState.QueryResult result = GmsConnectionState.parseDetailed(dump, 0);
        assertEquals(EnhancedStatus.Result.DISCONNECTED, result.result());
        assertNull(result.stability().sessionUptime());
        assertEquals(Integer.valueOf(3), result.stability().totalDrops24h());
        assertEquals(Integer.valueOf(120), result.stability().maxLatencySec24h());
        assertEquals("IO_FIN", result.stability().dominantError24h());
    }
    @Test public void handlesZeroDropHealthyTableAndEmptyHeaderOnlyTable() {
        String healthy = HEADER + LIVE
                + "Enhanced GcmService Diagnostics\n"
                + "Hour (UTC)  | Conns | Drops | Primary Error | MaxLat\n"
                + "12-07 04:00 |     1 |     0 | NONE          |     -\n"
                + "12-07 05:00 |     0 |     0 | N/A           |  850ms\n";
        GmsConnectionState.QueryResult ok = GmsConnectionState.parseDetailed(healthy, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, ok.result());
        assertEquals(Integer.valueOf(0), ok.stability().totalDrops24h());
        assertEquals(Integer.valueOf(0), ok.stability().maxLatencySec24h());
        assertNull(ok.stability().dominantError24h());

        String empty = HEADER + LIVE
                + "Enhanced GcmService Diagnostics\n"
                + "Hour (UTC)  | Conns | Drops | Primary Error | MaxLat\n"
                + "------------+-------+-------+---------------+-------\n";
        GmsConnectionState.QueryResult none = GmsConnectionState.parseDetailed(empty, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, none.result());
        assertNull(none.stability().totalDrops24h());
        assertNull(none.stability().maxLatencySec24h());
        assertNull(none.stability().dominantError24h());
    }
    @Test public void malformedTelemetryNeverDowngradesValidVerdict() {
        String corruptTableAndDuplicateConnectTime = HEADER + LIVE
                + "    connectTime=1:00:00/00:00\n"
                + "    connectTime=2:00:00/00:00\n"
                + "Enhanced GcmService Diagnostics\n"
                + "Hour (UTC)  | Conns | Drops | Primary Error | MaxLat\n"
                + "12-07 04:00 |     1 |   bad | IO_FIN        |    10s\n";
        GmsConnectionState.QueryResult result = GmsConnectionState.parseDetailed(corruptTableAndDuplicateConnectTime, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, result.result());
        assertEquals(GmsConnectionState.Stability.NONE, result.stability());
        assertFalse(result.stability().hasAny());
    }

    @Test public void errorKeywordsIn24hTableOrHistoryDoNotCorruptLiveVerdictsWhileRealTimeoutsStillFail() {
        String connectedWithErrorStrings = HEADER
                + "    connected=mtalk.google.com/192.0.2.1,port=5228\n"
                + "    connectTime=0:45:10/00:00\n"
                + "    Is client connected: true\n"
                + "Apps supporting client queue:\n"
                + "    com.example.not_found_client\n"
                + "    12-07 04:15:22.100: Heartbeat timed out; RemoteException permission denied\n"
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "Hour (UTC)  | Conns | Drops | Primary Error   | MaxLat\n"
                + "12-07 04:00 |     3 |     2 | RemoteException |    45s\n"
                + "12-07 05:00 |     2 |     1 | Read timed out  |    30s\n";
        GmsConnectionState.QueryResult connected = GmsConnectionState.parseDetailed(connectedWithErrorStrings, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, connected.result());
        assertEquals("0:45:10", connected.stability().sessionUptime());
        assertEquals(Integer.valueOf(3), connected.stability().totalDrops24h());
        assertEquals(Integer.valueOf(45), connected.stability().maxLatencySec24h());
        assertEquals("RemoteException", connected.stability().dominantError24h());

        String disconnectedWithTableTimeout = HEADER
                + "    Is client connected: false\n"
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "Hour (UTC)  | Conns | Drops | Primary Error     | MaxLat\n"
                + "12-07 05:00 |     2 |     2 | permission denied |    15s\n";
        GmsConnectionState.QueryResult disconnected = GmsConnectionState.parseDetailed(disconnectedWithTableTimeout, 0);
        assertEquals(EnhancedStatus.Result.DISCONNECTED, disconnected.result());
        assertEquals(Integer.valueOf(2), disconnected.stability().totalDrops24h());
        assertEquals(Integer.valueOf(15), disconnected.stability().maxLatencySec24h());

        assertEquals(EnhancedStatus.Result.TIMEOUT, GmsConnectionState.parse(
                HEADER + LIVE + "\n*** SERVICE 'activity' DUMP TIMEOUT (3000ms) ***\n", 0));
        assertEquals(EnhancedStatus.Result.TIMEOUT, GmsConnectionState.parse(
                "Service dump timed out", 0));
    }

    @Test public void rejectsDuplicateHoursTruncatedHourRowsAndStopsCurrentAtDiagnosticsHeading() {
        String duplicateHour = HEADER + LIVE
                + "Enhanced GcmService Diagnostics\n"
                + "Hour (UTC)  | Conns | Drops | Primary Error | MaxLat\n"
                + "12-07 04:00 |     2 |     1 | IO_FIN        |    10s\n"
                + "12-07 04:00 |     3 |     2 | IO_FIN        |    20s\n";
        GmsConnectionState.QueryResult dupResult = GmsConnectionState.parseDetailed(duplicateHour, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, dupResult.result());
        assertNull(dupResult.stability().totalDrops24h());

        String truncatedHourRow = HEADER + LIVE
                + "Enhanced GcmService Diagnostics\n"
                + "Hour (UTC)  | Conns | Drops | Primary Error | MaxLat\n"
                + "12-07 04:00 |     2 |     1 | IO_FIN        |    10s\n"
                + "12-07 05:00 ";
        GmsConnectionState.QueryResult truncResult = GmsConnectionState.parseDetailed(truncatedHourRow, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, truncResult.result());
        assertNull(truncResult.stability().totalDrops24h());

        String diagnosticsBeforeQueue = HEADER + LIVE
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "Hour (UTC)  | Conns | Drops | Primary Error | MaxLat\n"
                + "12-07 04:00 |     1 |     0 | NONE          |     0s\n\n"
                + "    connectTime=9:59:59/00:00\n"
                + "    connected=null\n";
        GmsConnectionState.QueryResult bounded = GmsConnectionState.parseDetailed(diagnosticsBeforeQueue, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, bounded.result());
        assertNull(bounded.stability().sessionUptime());
        assertEquals(Integer.valueOf(0), bounded.stability().totalDrops24h());
    }

    @Test public void parsesRealGmsDiagnosticsBlockWithUptimeMetadataAndSubheading() {
        String realDump = HEADER
                + "    connected=mtalk.google.com/198.18.0.6,port=5228\n"
                + "    connectTime=24:15/00:00\n"
                + "    Is client connected: true\n"
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "    Diagnostics Uptime: 41h 30m 54s (Started: 12-05 15:07:05.744 UTC)\n"
                + "\n"
                + "    --- 24-Hour Hourly Activity & Anomaly Summary ---\n"
                + "    Hour (UTC)  | Conns | Drops | Primary Error               | HiPri | Delay | MaxLat | HB>2s\n"
                + "    12-06 09:00 |     1 |     1 | IO_CONNECTING               |     0 |     0 |     0s |     0\n"
                + "    12-06 10:00 |     5 |     4 | IO_FIN                      |    33 |    33 | 38955s |     0\n"
                + "    12-07 08:00 |     1 |     1 | HEARTBEAT_ACK_TIMEOUT       |    71 |    17 |   244s |     0\n"
                + "\n"
                + "    --- Outage & Incident History (Last 10 Episodes) ---\n"
                + "    [INCIDENT #1] 12-07 04:22:49.543 UTC (Duration: 464s, RESOLVED)\n"
                + "      Root Failure: ERR_IO_FIN\n"
                + "    Apps supporting client queue:\n";
        GmsConnectionState.QueryResult result = GmsConnectionState.parseDetailed(realDump, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, result.result());
        assertEquals("24:15", result.stability().sessionUptime());
        assertEquals(Integer.valueOf(6), result.stability().totalDrops24h());
        assertEquals(Integer.valueOf(38955), result.stability().maxLatencySec24h());
        assertEquals("IO_FIN", result.stability().dominantError24h());

        String equalsSubheading = realDump.replace(
                "--- 24-Hour Hourly Activity & Anomaly Summary ---",
                "=== 24-Hour Hourly Activity & Anomaly Summary ===");
        GmsConnectionState.QueryResult equalsResult = GmsConnectionState.parseDetailed(equalsSubheading, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, equalsResult.result());
        assertEquals(Integer.valueOf(6), equalsResult.stability().totalDrops24h());
        assertEquals(Integer.valueOf(38955), equalsResult.stability().maxLatencySec24h());
        assertEquals("IO_FIN", equalsResult.stability().dominantError24h());
    }

    @Test public void stopsDiagnosticsHeaderLookaheadAtUnrelatedSubsectionOrLimitWithoutDowngradingVerdict() {
        String outageSectionOnly = HEADER + LIVE
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "    Diagnostics Uptime: 1h 0m 0s\n"
                + "    --- Outage & Incident History (Last 10 Episodes) ---\n"
                + "    Hour (UTC) | Conns | Drops | Primary Error | MaxLat\n"
                + "    12-07 04:00 | 2 | 2 | IO_FIN | 10s\n";
        GmsConnectionState.QueryResult outageOnly = GmsConnectionState.parseDetailed(outageSectionOnly, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, outageOnly.result());
        assertEquals(GmsConnectionState.Stability.NONE, outageOnly.stability());

        String pipedSectionBanner = HEADER + LIVE
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "    Diagnostics Uptime: 1h 0m 0s\n"
                + "    --- Outage | Incident History ---\n"
                + "    Hour (UTC) | Conns | Drops | Primary Error | MaxLat\n"
                + "    12-07 04:00 | 2 | 2 | IO_FIN | 10s\n";
        GmsConnectionState.QueryResult pipedBanner = GmsConnectionState.parseDetailed(pipedSectionBanner, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, pipedBanner.result());
        assertEquals(GmsConnectionState.Stability.NONE, pipedBanner.stability());

        String unrelatedHourlyBanner = HEADER + LIVE
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "    Diagnostics Uptime: 1h 0m 0s\n"
                + "    --- Hourly Outage History ---\n"
                + "    Hour (UTC) | Conns | Drops | Primary Error | MaxLat\n"
                + "    12-07 04:00 | 2 | 2 | IO_FIN | 10s\n";
        GmsConnectionState.QueryResult unrelatedHourly = GmsConnectionState.parseDetailed(unrelatedHourlyBanner, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, unrelatedHourly.result());
        assertEquals(GmsConnectionState.Stability.NONE, unrelatedHourly.stability());

        String pipedActivityOutageBanner = HEADER + LIVE
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "    Diagnostics Uptime: 1h 0m 0s\n"
                + "    === 24-Hour Hourly Activity | Outage History ===\n"
                + "    Hour (UTC) | Conns | Drops | Primary Error | MaxLat\n"
                + "    12-07 04:00 | 17 | 17 | IO_FIN | 99s\n";
        GmsConnectionState.QueryResult pipedActivityOutage = GmsConnectionState.parseDetailed(pipedActivityOutageBanner, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, pipedActivityOutage.result());
        assertEquals(GmsConnectionState.Stability.NONE, pipedActivityOutage.stability());

        String hourlyOutageTableHeader = HEADER + LIVE
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "    Diagnostics Uptime: 1h 0m 0s\n"
                + "    Hourly Outage History | Drops | MaxLat\n"
                + "    12-07 04:00 | 17 | 99s\n";
        GmsConnectionState.QueryResult hourlyOutageHeader = GmsConnectionState.parseDetailed(hourlyOutageTableHeader, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, hourlyOutageHeader.result());
        assertEquals(GmsConnectionState.Stability.NONE, hourlyOutageHeader.stability());

        String headerlessHourRow = HEADER + LIVE
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "    Diagnostics Uptime: 1h 0m 0s\n"
                + "    12-07 04:00 | 2 | 2 | IO_FIN | 10s\n";
        GmsConnectionState.QueryResult headerless = GmsConnectionState.parseDetailed(headerlessHourRow, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, headerless.result());
        assertEquals(GmsConnectionState.Stability.NONE, headerless.stability());

        String leadingPipeHeaderless = HEADER + LIVE
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "    Diagnostics Uptime: 1h 0m 0s\n"
                + "    | 12-07 04:00 | 2 | 2 | IO_FIN | 10s\n"
                + "    Hour (UTC) | Conns | Drops | Primary Error | MaxLat\n"
                + "    12-07 05:00 | 1 | 1 | IO_FIN | 10s\n";
        GmsConnectionState.QueryResult leadingPipe = GmsConnectionState.parseDetailed(leadingPipeHeaderless, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, leadingPipe.result());
        assertEquals(GmsConnectionState.Stability.NONE, leadingPipe.stability());

        String unexpectedProseLine = HEADER + LIVE
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "    Unexpected section note\n"
                + "    Hour (UTC) | Conns | Drops | Primary Error | MaxLat\n"
                + "    12-07 04:00 | 2 | 2 | IO_FIN | 10s\n";
        GmsConnectionState.QueryResult proseStop = GmsConnectionState.parseDetailed(unexpectedProseLine, 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, proseStop.result());
        assertEquals(GmsConnectionState.Stability.NONE, proseStop.stability());

        StringBuilder beyondLookahead = new StringBuilder(HEADER).append(LIVE)
                .append("    ================== Enhanced GcmService Diagnostics ==================\n");
        for (int i = 0; i < 21; i++) {
            beyondLookahead.append("    Diagnostics Uptime: 1h 0m ").append(i).append("s\n");
        }
        beyondLookahead.append("    Hour (UTC) | Conns | Drops | Primary Error | MaxLat\n")
                .append("    12-07 04:00 | 2 | 2 | IO_FIN | 10s\n");
        GmsConnectionState.QueryResult tooFar = GmsConnectionState.parseDetailed(beyondLookahead.toString(), 0);
        assertEquals(EnhancedStatus.Result.CONNECTED, tooFar.result());
        assertEquals(GmsConnectionState.Stability.NONE, tooFar.stability());
    }

    @Test public void classifiesCommonGmsDisconnectReasonsAndFallsBackForUnknownCodes() {
        assertEquals(GmsConnectionState.DisconnectReason.CONNECTION_CLOSED,
                GmsConnectionState.classifyDisconnectReason("IO_FIN"));
        assertEquals(GmsConnectionState.DisconnectReason.CONNECTION_CLOSED,
                GmsConnectionState.classifyDisconnectReason("ERR_IO_FIN"));
        assertEquals(GmsConnectionState.DisconnectReason.CONNECTION_RESET,
                GmsConnectionState.classifyDisconnectReason("CONNECTION_RESET"));
        assertEquals(GmsConnectionState.DisconnectReason.CONNECT_FAILED,
                GmsConnectionState.classifyDisconnectReason("IO_CONNECTING"));
        assertEquals(GmsConnectionState.DisconnectReason.HEARTBEAT_TIMEOUT,
                GmsConnectionState.classifyDisconnectReason("HEARTBEAT_ACK_TIMEOUT"));
        assertEquals(GmsConnectionState.DisconnectReason.CONNECTION_REFUSED,
                GmsConnectionState.classifyDisconnectReason("CONNECTION_REFUSED_REMOTELY"));
        assertEquals(GmsConnectionState.DisconnectReason.NETWORK_TIMEOUT,
                GmsConnectionState.classifyDisconnectReason("Read timed out"));
        assertEquals(GmsConnectionState.DisconnectReason.NETWORK_UNAVAILABLE,
                GmsConnectionState.classifyDisconnectReason("NETWORK_LOST"));
        assertEquals(GmsConnectionState.DisconnectReason.TLS_FAILED,
                GmsConnectionState.classifyDisconnectReason("SSL_HANDSHAKE_FAILED"));
        assertEquals(GmsConnectionState.DisconnectReason.DNS_FAILED,
                GmsConnectionState.classifyDisconnectReason("DNS_RESOLUTION_ERROR"));
        assertEquals(GmsConnectionState.DisconnectReason.AUTH_FAILED,
                GmsConnectionState.classifyDisconnectReason("AUTH_TOKEN_FAILED"));
        assertEquals(GmsConnectionState.DisconnectReason.IO_INTERRUPTED,
                GmsConnectionState.classifyDisconnectReason("IO_EXCEPTION"));
        assertNull(GmsConnectionState.classifyDisconnectReason("CUSTOM_UNMAPPED_REASON"));
        assertNull(GmsConnectionState.classifyDisconnectReason(""));
        assertNull(GmsConnectionState.classifyDisconnectReason(null));
    }

    @Test public void extractsRecentUnacknowledgedBroadcastAgesAndClearsOnSubsequentSuccessOrStaleAge() {
        ZoneId utc = ZoneId.of("UTC");
        long nowWall = Instant.parse("2026-12-10T01:15:00.000Z").toEpochMilli();
        String dump = HEADER + LIVE
                // > 2 hours old: must be ignored even though no subsequent success appeared.
                + "    12-09 23:00:00.000 net=17: No response to broadcast from com.example.hoursold (id=0:0 time=1ms priority=HIGH)\n"
                // 3m ago, then recovered 1m ago -> cleared.
                + "    12-10 01:12:00.000 net=17: No response to broadcast from com.facebook.aura (id=0:1 time=1ms priority=HIGH)\n"
                // 6m ago, then another failure 2m ago -> retains latest age (2m = 120_000ms).
                + "    12-10 01:09:00.000 net=17: No response to broadcast from com.binance.dev (id=0:2 time=1ms priority=HIGH)\n"
                + "    12-10 01:13:00.000 net=17: No response to broadcast from com.binance.dev (id=0:3 time=2ms priority=HIGH)\n"
                + "    12-10 01:14:00.000 net=17: Successful broadcast to com.facebook.aura (id=0:4 time=4ms priority=HIGH)\n"
                // Future skew > 60s tolerance -> ignored.
                + "    12-10 01:20:00.000 net=17: No response to broadcast from com.example.future (id=0:5 time=1ms priority=HIGH)\n";
        GmsConnectionState.QueryResult res = GmsConnectionState.parseDetailed(dump, 0, nowWall, utc);
        assertEquals(EnhancedStatus.Result.CONNECTED, res.result());
        assertEquals(Collections.singleton("com.binance.dev"), res.unacknowledgedBroadcastPackages());
        assertEquals(Long.valueOf(120_000L), res.unacknowledgedBroadcastAgesMs().get("com.binance.dev"));
        assertFalse(res.unacknowledgedBroadcastPackages().contains("com.example.hoursold"));
        assertFalse(res.unacknowledgedBroadcastPackages().contains("com.example.future"));
    }

    @Test public void handlesYearRolloverStoppedClearAndRepeatedReadWithoutExtendingEventExpiry() {
        ZoneId utc = ZoneId.of("UTC");
        long nowWall = Instant.parse("2027-01-01T00:00:10.000Z").toEpochMilli();
        String dump = HEADER + LIVE
                + "    12-31 23:59:55.000 net=17: No response to broadcast from com.example.stopped (id=0:1 time=2ms priority=HIGH)\n"
                + "    12-31 23:59:58.000 net=17: No response to broadcast from com.example.recovering (id=0:2 time=2ms priority=HIGH)\n"
                + "    12-31 23:59:59.000 net=17: Successful broadcast to com.example.stuck (id=0:3 time=8ms priority=HIGH)\n"
                + "    01-01 00:00:01.000 net=17: Failed to broadcast to stopped app com.example.stopped (id=0:4 time=3ms priority=NORMAL)\n"
                + "    01-01 00:00:02.000 net=17: Successful broadcast to com.example.recovering (id=0:5 time=9ms priority=HIGH)\n"
                + "    12-31 23:50:30.000 net=17: No response to broadcast from com.example.aged (id=0:6 time=1ms priority=HIGH)\n"
                + "    01-01 00:00:03.000 net=17: No response to broadcast from com.example.stuck (id=0:7 time=1ms priority=HIGH)\n";
        GmsConnectionState.QueryResult res = GmsConnectionState.parseDetailed(dump, 0, nowWall, utc);
        assertEquals(EnhancedStatus.Result.CONNECTED, res.result());
        assertEquals(new HashSet<>(Arrays.asList("com.example.stuck", "com.example.aged")),
                res.unacknowledgedBroadcastPackages());
        assertEquals(Long.valueOf(7_000L), res.unacknowledgedBroadcastAgesMs().get("com.example.stuck"));
        assertEquals(Long.valueOf(580_000L), res.unacknowledgedBroadcastAgesMs().get("com.example.aged"));

        // Re-reading the exact same log 5 seconds later must keep the original monotonic deadline even
        // when the event is only 7 seconds old (far from the 10-minute ceiling), and re-reading after
        // expiry must keep it hidden rather than reviving a fresh 30s window.
        EnhancedStatus status = new EnhancedStatus();
        status.access(EnhancedStatus.Access.READY);
        assertTrue(status.finish(status.begin(), res.result(), res.stability(),
                res.unacknowledgedBroadcasts(), nowWall, 10_000L));
        assertEquals(Long.valueOf(30_000L), status.access(EnhancedStatus.Access.READY)
                .unacknowledgedBroadcastExpiryElapsed("com.example.aged", 10_000L));
        assertEquals(Long.valueOf(40_000L), status.access(EnhancedStatus.Access.READY)
                .unacknowledgedBroadcastExpiryElapsed("com.example.stuck", 10_000L));

        GmsConnectionState.QueryResult secondRead = GmsConnectionState.parseDetailed(
                dump, 0, nowWall + 5_000L, utc);
        assertTrue(status.finish(status.begin(), secondRead.result(), secondRead.stability(),
                secondRead.unacknowledgedBroadcasts(), nowWall + 5_000L, 15_000L));
        assertEquals(Long.valueOf(30_000L), status.access(EnhancedStatus.Access.READY)
                .unacknowledgedBroadcastExpiryElapsed("com.example.aged", 15_000L));
        assertEquals(Long.valueOf(40_000L), status.access(EnhancedStatus.Access.READY)
                .unacknowledgedBroadcastExpiryElapsed("com.example.stuck", 15_000L));

        // After 40_000ms has elapsed, re-reading the exact same dump must NOT revive com.example.stuck.
        GmsConnectionState.QueryResult postExpiryRead = GmsConnectionState.parseDetailed(
                dump, 0, nowWall + 35_000L, utc);
        assertTrue(status.finish(status.begin(), postExpiryRead.result(), postExpiryRead.stability(),
                postExpiryRead.unacknowledgedBroadcasts(), nowWall + 35_000L, 45_000L));
        assertNull(status.access(EnhancedStatus.Access.READY)
                .unacknowledgedBroadcastExpiryElapsed("com.example.stuck", 45_000L));
        assertTrue(status.access(EnhancedStatus.Access.READY)
                .currentUnacknowledgedBroadcastPackages(45_000L).isEmpty());

        // Once the event crosses the 10-minute age ceiling, re-reading the same dump drops it completely.
        GmsConnectionState.QueryResult expiredRead = GmsConnectionState.parseDetailed(
                dump, 0, nowWall + 25_000L, utc);
        assertFalse(expiredRead.unacknowledgedBroadcastPackages().contains("com.example.aged"));
        assertTrue(expiredRead.unacknowledgedBroadcastPackages().contains("com.example.stuck"));
    }

    @Test public void isolatesBroadcastEventsByUserSuffixAndRejectsMalformedPackageTokens() {
        ZoneId utc = ZoneId.of("UTC");
        long nowWall = Instant.parse("2026-12-10T01:02:00.000Z").toEpochMilli();
        String dump = HEADER + LIVE
                + "    12-10 01:00:00.000 net=17: No response to broadcast from com.example.u0:0 (id=0:1 time=1ms priority=HIGH)\n"
                + "    12-10 01:00:01.000 net=17: No response to broadcast from com.example.u10:10 (id=0:2 time=1ms priority=HIGH)\n"
                + "    12-10 01:00:02.000 net=17: No response to broadcast from bad_single_segment (id=0:3 time=1ms priority=HIGH)\n"
                + "    12-10 01:00:03.000 net=17: No response to broadcast from com.example..double (id=0:4 time=1ms priority=HIGH)\n"
                + "    Apps supporting client queue:\n"
                + "    12-10 01:00:04.000 net=17: No response to broadcast from com.example.afterqueue (id=0:5 time=1ms priority=HIGH)\n"
                + "    ================== Enhanced GcmService Diagnostics ==================\n"
                + "    12-10 01:00:05.000 net=17: No response to broadcast from com.example.afterdiag (id=0:6 time=1ms priority=HIGH)\n";
        GmsConnectionState.QueryResult res = GmsConnectionState.parseDetailed(dump, 0, nowWall, utc);
        assertEquals(EnhancedStatus.Result.CONNECTED, res.result());
        assertEquals(Collections.singleton("com.example.u0"), res.unacknowledgedBroadcastPackages());
        Map<String, Long> ages = res.unacknowledgedBroadcastAgesMs();
        assertEquals(Long.valueOf(120_000L), ages.get("com.example.u0"));
    }
}

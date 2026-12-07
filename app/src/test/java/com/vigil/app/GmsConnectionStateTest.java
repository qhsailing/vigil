package com.vigil.app;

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
}

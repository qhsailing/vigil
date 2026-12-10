package com.vigil.app;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class DisconnectGuidancePolicyTest {

    @Test
    public void mapsEveryDisconnectReasonToUniqueNonHiddenGuidanceKind() {
        Map<GmsConnectionState.DisconnectReason, String> sampleRawErrors =
                new EnumMap<>(GmsConnectionState.DisconnectReason.class);
        sampleRawErrors.put(GmsConnectionState.DisconnectReason.CONNECTION_CLOSED, "IO_FIN");
        sampleRawErrors.put(GmsConnectionState.DisconnectReason.CONNECTION_RESET, "ECONNRESET");
        sampleRawErrors.put(GmsConnectionState.DisconnectReason.CONNECT_FAILED, "IO_CONNECT");
        sampleRawErrors.put(GmsConnectionState.DisconnectReason.HEARTBEAT_TIMEOUT, "HEARTBEAT_ACK_TIMEOUT");
        sampleRawErrors.put(GmsConnectionState.DisconnectReason.CONNECTION_REFUSED, "CONNECTION_REFUSED_REMOTELY");
        sampleRawErrors.put(GmsConnectionState.DisconnectReason.NETWORK_TIMEOUT, "SOCKET_TIMEOUT");
        sampleRawErrors.put(GmsConnectionState.DisconnectReason.NETWORK_UNAVAILABLE, "NETWORK_LOST");
        sampleRawErrors.put(GmsConnectionState.DisconnectReason.TLS_FAILED, "SSL_HANDSHAKE");
        sampleRawErrors.put(GmsConnectionState.DisconnectReason.DNS_FAILED, "DNS_FAILURE");
        sampleRawErrors.put(GmsConnectionState.DisconnectReason.AUTH_FAILED, "AUTH_FAILED");
        sampleRawErrors.put(GmsConnectionState.DisconnectReason.IO_INTERRUPTED, "IO_ERROR");

        assertEquals(GmsConnectionState.DisconnectReason.values().length, sampleRawErrors.size());

        Set<DisconnectGuidancePolicy.Kind> seenKinds = EnumSet.noneOf(DisconnectGuidancePolicy.Kind.class);
        for (GmsConnectionState.DisconnectReason reason : GmsConnectionState.DisconnectReason.values()) {
            String raw = sampleRawErrors.get(reason);
            assertNotNull("Missing sample raw error for " + reason, raw);
            assertEquals(reason, GmsConnectionState.classifyDisconnectReason(raw));

            DisconnectGuidancePolicy.Kind fromReason = DisconnectGuidancePolicy.fromReason(reason);
            assertNotEquals(DisconnectGuidancePolicy.Kind.HIDDEN, fromReason);
            assertNotEquals(DisconnectGuidancePolicy.Kind.UNKNOWN_ERROR, fromReason);
            assertTrue("Duplicate guidance kind for " + reason, seenKinds.add(fromReason));

            GmsConnectionState.Stability stability = new GmsConnectionState.Stability("1:00:00", 3, 120, raw);
            assertEquals(fromReason, DisconnectGuidancePolicy.evaluate(stability));
            assertEquals(fromReason, DisconnectGuidancePolicy.evaluate(3, "  " + raw + "  "));
        }
        assertEquals(GmsConnectionState.DisconnectReason.values().length, seenKinds.size());
    }

    @Test
    public void unknownErrorFallsBackToGenericGuidanceWhenDropsPositive() {
        GmsConnectionState.Stability custom =
                new GmsConnectionState.Stability("2:00:00", 5, 300, "CUSTOM_GMS_CODE");
        assertEquals(DisconnectGuidancePolicy.Kind.UNKNOWN_ERROR, DisconnectGuidancePolicy.evaluate(custom));
        assertEquals(DisconnectGuidancePolicy.Kind.UNKNOWN_ERROR, DisconnectGuidancePolicy.evaluate(1, "RemoteException"));
        assertEquals(DisconnectGuidancePolicy.Kind.UNKNOWN_ERROR, DisconnectGuidancePolicy.fromReason(null));
    }

    @Test
    public void zeroNegativeNullDropsOrMissingErrorHideGuidance() {
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN, DisconnectGuidancePolicy.evaluate(null));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN,
                DisconnectGuidancePolicy.evaluate(GmsConnectionState.Stability.NONE));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN,
                DisconnectGuidancePolicy.evaluate(new GmsConnectionState.Stability("1:00:00", 3, null, "IO_FIN")));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN,
                DisconnectGuidancePolicy.evaluate(new GmsConnectionState.Stability("1:00:00", null, 60, "IO_FIN")));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN,
                DisconnectGuidancePolicy.evaluate(new GmsConnectionState.Stability("1:00:00", 0, 60, "IO_FIN")));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN,
                DisconnectGuidancePolicy.evaluate(new GmsConnectionState.Stability("1:00:00", -2, 60, "IO_FIN")));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN,
                DisconnectGuidancePolicy.evaluate(new GmsConnectionState.Stability("1:00:00", 4, 60, null)));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN,
                DisconnectGuidancePolicy.evaluate(new GmsConnectionState.Stability("1:00:00", 4, 60, "   ")));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN, DisconnectGuidancePolicy.evaluate(0, "IO_FIN"));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN, DisconnectGuidancePolicy.evaluate(-1, "IO_FIN"));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN, DisconnectGuidancePolicy.evaluate(null, "IO_FIN"));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN, DisconnectGuidancePolicy.evaluate(2, null));
        assertEquals(DisconnectGuidancePolicy.Kind.HIDDEN, DisconnectGuidancePolicy.evaluate(2, "\t "));
    }
}

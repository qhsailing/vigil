package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class ConnectionUiPolicyTest {
    @Test
    public void manualRefreshOutcomeDistinguishesDefinitiveStatesFromTimeouts() {
        // Definitive probe outcomes succeed when ungranted or when GMS read did not time out / fail.
        assertTrue(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.REACHABLE, EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, Boolean.TRUE));
        assertTrue(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.OFFLINE, EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, Boolean.TRUE));
        assertTrue(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.UNREACHABLE, EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, Boolean.TRUE));
        assertTrue(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.REACHABLE, EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, Boolean.TRUE));
        assertTrue(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.OFFLINE, EnhancedStatus.Access.READY, EnhancedStatus.Result.DISCONNECTED, Boolean.TRUE));
        assertTrue(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.REACHABLE, EnhancedStatus.Access.READY, EnhancedStatus.Result.SYSTEM_RESTRICTED, Boolean.TRUE));

        // Indeterminate probe outcomes always report refresh failure.
        assertFalse(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.UNAVAILABLE, EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, Boolean.TRUE));
        assertFalse(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.NOT_CHECKED, EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, Boolean.TRUE));
        assertFalse(ConnectionUiPolicy.isManualRefreshSuccessful(
                null, EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, Boolean.TRUE));

        // Authorized GMS read timeout / read failure reports failure only when GMS is available.
        assertFalse(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.REACHABLE, EnhancedStatus.Access.READY, EnhancedStatus.Result.TIMEOUT, Boolean.TRUE));
        assertFalse(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.REACHABLE, EnhancedStatus.Access.READY, EnhancedStatus.Result.READ_FAILED, Boolean.TRUE));

        // Revoked grant settles the enhanced stage as skipped rather than failing.
        assertTrue(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.REACHABLE, EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.TIMEOUT, Boolean.TRUE));

        // AOSP-only / GMS-absent images do not report failure for missing GMS service.
        assertTrue(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.REACHABLE, EnhancedStatus.Access.READY, EnhancedStatus.Result.SERVICE_UNAVAILABLE, Boolean.FALSE));
        assertTrue(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.REACHABLE, EnhancedStatus.Access.READY, EnhancedStatus.Result.TIMEOUT, Boolean.FALSE));
        assertTrue(ConnectionUiPolicy.isManualRefreshSuccessful(
                NetworkProbe.State.REACHABLE, EnhancedStatus.Access.READY, EnhancedStatus.Result.READ_FAILED, null));
    }

    @Test
    public void reconnectVisibilityHidesOnlyOnFreshConnectedAndHoldsDuringChecking() {
        long now = 20_000L;
        EnhancedStatus.Snapshot ungranted = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, 0, 0);
        assertTrue(ConnectionUiPolicy.shouldShowReconnectAction(null, now, true, false));
        assertTrue(ConnectionUiPolicy.shouldShowReconnectAction(ungranted, now, false, false));
        assertTrue(ConnectionUiPolicy.shouldShowReconnectAction(ungranted, now, true, false));

        // Cold-start pre-resume NOT_CHECKED holds previous visibility (false -> stays hidden until first verdict).
        EnhancedStatus.Snapshot notChecked = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.READY, EnhancedStatus.Result.NOT_CHECKED, 0, 0);
        assertFalse(ConnectionUiPolicy.shouldShowReconnectAction(notChecked, now, false, false));
        assertTrue(ConnectionUiPolicy.shouldShowReconnectAction(notChecked, now, false, true));
        // Once resumed, settled NOT_CHECKED shows Try reconnect.
        assertTrue(ConnectionUiPolicy.shouldShowReconnectAction(notChecked, now, true, false));

        // Fresh CONNECTED hides Try reconnect; expired STALE (15s monotonic window) shows it again.
        EnhancedStatus.Snapshot freshConnected = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, 42, now - 14_999L);
        assertFalse(ConnectionUiPolicy.shouldShowReconnectAction(freshConnected, now, true, true));
        assertFalse(ConnectionUiPolicy.shouldShowReconnectAction(freshConnected, now, false, true));

        EnhancedStatus.Snapshot staleConnected = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, 42, now - 15_000L);
        assertTrue(ConnectionUiPolicy.shouldShowReconnectAction(staleConnected, now, true, false));

        // Transient CHECKING preserves previous visibility in both directions to avoid UI flicker.
        EnhancedStatus.Snapshot checking = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.READY, EnhancedStatus.Result.CHECKING, 0, 0);
        assertFalse(ConnectionUiPolicy.shouldShowReconnectAction(checking, now, true, false));
        assertTrue(ConnectionUiPolicy.shouldShowReconnectAction(checking, now, true, true));

        // All other non-CONNECTED stable states show Try reconnect.
        EnhancedStatus.Result[] visibleResults = {
                EnhancedStatus.Result.DISCONNECTED,
                EnhancedStatus.Result.STALE,
                EnhancedStatus.Result.SYSTEM_RESTRICTED,
                EnhancedStatus.Result.COMMAND_UNSUPPORTED,
                EnhancedStatus.Result.FORMAT_UNSUPPORTED,
                EnhancedStatus.Result.TIMEOUT,
                EnhancedStatus.Result.READ_FAILED,
                EnhancedStatus.Result.NO_DATA,
                EnhancedStatus.Result.SERVICE_UNAVAILABLE
        };
        for (EnhancedStatus.Result result : visibleResults) {
            EnhancedStatus.Snapshot snap = new EnhancedStatus.Snapshot(
                    EnhancedStatus.Access.READY, result, 42, now - 1_000L);
            assertTrue("Expected reconnect visible for " + result,
                    ConnectionUiPolicy.shouldShowReconnectAction(snap, now, true, false));
        }
    }
}

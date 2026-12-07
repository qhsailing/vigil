package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class EnhancedStatusTest {
    @Test public void directRefreshRetainsOriginalExpiry() {
        EnhancedStatus state = new EnhancedStatus();
        state.access(EnhancedStatus.Access.READY);
        assertTrue(state.finish(state.begin(), EnhancedStatus.Result.CONNECTED, 42, 1000));
        state.begin();
        EnhancedStatus.Snapshot snapshot = state.access(EnhancedStatus.Access.READY);
        assertEquals(EnhancedStatus.Access.READY, snapshot.access);
        assertEquals(EnhancedStatus.Result.CONNECTED, snapshot.currentResult(15999));
        assertEquals(EnhancedStatus.Result.STALE, snapshot.currentResult(16000));
    }

    @Test public void readFailureIsNotAnAuthorizationFailure() {
        EnhancedStatus state = new EnhancedStatus();
        state.access(EnhancedStatus.Access.READY);
        assertTrue(state.finish(state.begin(), EnhancedStatus.Result.SYSTEM_RESTRICTED, 42, 1000));
        EnhancedStatus.Snapshot value = state.access(EnhancedStatus.Access.READY);
        assertEquals(EnhancedStatus.Access.READY, value.access);
        assertEquals(EnhancedStatus.Result.SYSTEM_RESTRICTED, value.result);
        assertEquals(42, value.checkedAt);
    }

    @Test public void revokedGrantRejectsLateSuccessfulReply() {
        EnhancedStatus state = new EnhancedStatus();
        state.access(EnhancedStatus.Access.READY);
        EnhancedStatus.Ticket old = state.begin();
        state.access(EnhancedStatus.Access.NOT_GRANTED);
        assertFalse(state.finish(old, EnhancedStatus.Result.CONNECTED, 42, 1000));
        EnhancedStatus.Snapshot current = state.access(EnhancedStatus.Access.NOT_GRANTED);
        assertEquals(0, current.checkedAt);
        assertEquals(EnhancedStatus.Result.NOT_CHECKED, current.result);
        assertEquals(EnhancedStatus.Result.NOT_CHECKED, current.currentResult(1001));
    }

    @Test public void supersededQueryCannotOverwriteNewerResult() {
        EnhancedStatus state = new EnhancedStatus();
        state.access(EnhancedStatus.Access.READY);
        EnhancedStatus.Ticket old = state.begin();
        EnhancedStatus.Ticket fresh = state.begin();
        assertTrue(state.finish(fresh, EnhancedStatus.Result.DISCONNECTED, 43, 1000));
        assertFalse(state.finish(old, EnhancedStatus.Result.CONNECTED, 42, 1000));
        assertEquals(EnhancedStatus.Result.DISCONNECTED, state.access(EnhancedStatus.Access.READY).result);
    }

    @Test public void networkChangeInvalidatesInFlightQuery() {
        EnhancedStatus state = new EnhancedStatus();
        state.access(EnhancedStatus.Access.READY);
        EnhancedStatus.Ticket old = state.begin();
        state.invalidate();
        assertFalse(state.finish(old, EnhancedStatus.Result.CONNECTED, 42, 1000));
    }

    @Test public void revokingAndRegrantingDoesNotAcceptStaleInFlightReply() {
        EnhancedStatus state = new EnhancedStatus();
        state.access(EnhancedStatus.Access.READY);
        EnhancedStatus.Ticket old = state.begin();
        state.access(EnhancedStatus.Access.NOT_GRANTED);
        state.access(EnhancedStatus.Access.READY);
        assertFalse(state.finish(old, EnhancedStatus.Result.CONNECTED, 42, 1000));
        assertEquals(EnhancedStatus.Result.NOT_CHECKED, state.access(EnhancedStatus.Access.READY).result);
    }

    @Test public void revokedGrantClearsResultsAndTimestamps() {
        EnhancedStatus state = new EnhancedStatus();
        state.access(EnhancedStatus.Access.READY);
        state.finish(state.begin(), EnhancedStatus.Result.CONNECTED, 42, 1000);
        EnhancedStatus.Snapshot revoked = state.access(EnhancedStatus.Access.NOT_GRANTED);
        assertEquals(0, revoked.checkedAt);
        assertEquals(0, revoked.measuredElapsed);
        assertEquals(EnhancedStatus.Result.NOT_CHECKED, revoked.result);
    }

    @Test public void startingAnotherReadClearsOldFailureReason() {
        EnhancedStatus state = new EnhancedStatus();
        state.access(EnhancedStatus.Access.READY);
        state.finish(state.begin(), EnhancedStatus.Result.NO_DATA, 42, 1000);
        state.begin();
        assertEquals(EnhancedStatus.Result.CHECKING, state.access(EnhancedStatus.Access.READY).result);
    }

    @Test public void ungrantedStateCannotBeginRead() {
        EnhancedStatus state = new EnhancedStatus();
        assertEquals(EnhancedStatus.Access.NOT_GRANTED, state.access(EnhancedStatus.Access.NOT_GRANTED).access);
        assertNull(state.begin());
    }

    @Test public void verdictExpiresUsingMonotonicTimeInsteadOfPhoneClock() {
        EnhancedStatus.Snapshot value = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, 42, 1000);
        assertEquals(EnhancedStatus.Result.CONNECTED, value.currentResult(15999));
        assertEquals(EnhancedStatus.Result.STALE, value.currentResult(16000));
        assertEquals(EnhancedStatus.Result.STALE, value.currentResult(999));
    }

    @Test public void refreshRetainsFreshStabilityAndExpiresWithMonotonicClock() {
        EnhancedStatus state = new EnhancedStatus();
        state.access(EnhancedStatus.Access.READY);
        GmsConnectionState.Stability telemetry = new GmsConnectionState.Stability("1:08:52", 16, 1087, "IO_FIN");
        assertTrue(state.finish(state.begin(), EnhancedStatus.Result.CONNECTED, telemetry, 42, 1000));
        state.begin();
        EnhancedStatus.Snapshot duringRefresh = state.access(EnhancedStatus.Access.READY);
        assertEquals(telemetry, duringRefresh.currentStability(15999));
        assertEquals(GmsConnectionState.Stability.NONE, duringRefresh.currentStability(16000));
    }

    @Test public void revokingGrantOrInvalidatingClearsStabilityImmediately() {
        EnhancedStatus state = new EnhancedStatus();
        state.access(EnhancedStatus.Access.READY);
        GmsConnectionState.Stability telemetry = new GmsConnectionState.Stability("18:56", 3, 268, "IO_FIN");
        assertTrue(state.finish(state.begin(), EnhancedStatus.Result.CONNECTED, telemetry, 42, 1000));

        state.invalidate();
        assertEquals(GmsConnectionState.Stability.NONE, state.access(EnhancedStatus.Access.READY).currentStability(1001));

        assertTrue(state.finish(state.begin(), EnhancedStatus.Result.CONNECTED, telemetry, 43, 2000));
        EnhancedStatus.Snapshot revoked = state.access(EnhancedStatus.Access.NOT_GRANTED);
        assertEquals(GmsConnectionState.Stability.NONE, revoked.currentStability(2001));
    }
}

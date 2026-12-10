package com.vigil.app;

import java.util.Collections;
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

    @Test public void unacknowledgedBroadcastEvidenceHonorsEventIdentityMonotonicExpiryInvalidateAndRevocation() {
        EnhancedStatus state = new EnhancedStatus();
        state.access(EnhancedStatus.Access.READY);
        long nearlyExpiredAge = GmsConnectionState.RECENT_UNACKED_BROADCAST_MAX_AGE_MS - 15_000L;
        java.util.Map<String, GmsConnectionState.UnacknowledgedBroadcast> first = new java.util.LinkedHashMap<>();
        first.put("com.example.twoMinOld", new GmsConnectionState.UnacknowledgedBroadcast(120_000L, "ev1"));
        first.put("com.example.aging", new GmsConnectionState.UnacknowledgedBroadcast(nearlyExpiredAge, "ev2"));
        first.put("com.example.stale", new GmsConnectionState.UnacknowledgedBroadcast(
                GmsConnectionState.RECENT_UNACKED_BROADCAST_MAX_AGE_MS, "ev3"));
        assertTrue(state.finish(
                state.begin(),
                EnhancedStatus.Result.CONNECTED,
                GmsConnectionState.Stability.NONE,
                first,
                42,
                10_000));

        EnhancedStatus.Snapshot snap = state.access(EnhancedStatus.Access.READY);
        assertEquals(Long.valueOf(40_000L),
                snap.unacknowledgedBroadcastExpiryElapsed("com.example.twoMinOld", 10_000));
        assertEquals(Long.valueOf(25_000L),
                snap.unacknowledgedBroadcastExpiryElapsed("com.example.aging", 10_000));
        assertNull(snap.unacknowledgedBroadcastExpiryElapsed("com.example.stale", 10_000));
        assertTrue(snap.currentUnacknowledgedBroadcastPackages(24_999).contains("com.example.aging"));
        assertFalse(snap.currentUnacknowledgedBroadcastPackages(25_000).contains("com.example.aging"));
        assertEquals(Collections.singleton("com.example.twoMinOld"),
                snap.currentUnacknowledgedBroadcastPackages(39_999));
        assertTrue(snap.currentUnacknowledgedBroadcastPackages(40_000).isEmpty());
        assertTrue(snap.currentUnacknowledgedBroadcastPackages(9_999).isEmpty());

        // Re-reading the same 2-minute-old event 5 seconds later must keep 40_000 (not extend to 45_000).
        java.util.Map<String, GmsConnectionState.UnacknowledgedBroadcast> reread = new java.util.LinkedHashMap<>();
        reread.put("com.example.twoMinOld", new GmsConnectionState.UnacknowledgedBroadcast(125_000L, "ev1"));
        reread.put("com.example.aging", new GmsConnectionState.UnacknowledgedBroadcast(nearlyExpiredAge + 5_000L, "ev2"));
        assertTrue(state.finish(
                state.begin(),
                EnhancedStatus.Result.CONNECTED,
                GmsConnectionState.Stability.NONE,
                reread,
                43,
                15_000));
        EnhancedStatus.Snapshot snap2 = state.access(EnhancedStatus.Access.READY);
        assertEquals(Long.valueOf(40_000L),
                snap2.unacknowledgedBroadcastExpiryElapsed("com.example.twoMinOld", 15_000));
        assertEquals(Long.valueOf(25_000L),
                snap2.unacknowledgedBroadcastExpiryElapsed("com.example.aging", 15_000));

        // Re-reading the exact same expired event after 40_000 must stay hidden and never revive it.
        assertTrue(state.finish(
                state.begin(),
                EnhancedStatus.Result.CONNECTED,
                GmsConnectionState.Stability.NONE,
                Collections.singletonMap("com.example.twoMinOld",
                        new GmsConnectionState.UnacknowledgedBroadcast(155_000L, "ev1")),
                44,
                45_000));
        assertTrue(state.access(EnhancedStatus.Access.READY)
                .currentUnacknowledgedBroadcastPackages(45_000).isEmpty());
        assertNull(state.access(EnhancedStatus.Access.READY)
                .unacknowledgedBroadcastExpiryElapsed("com.example.twoMinOld", 45_000));

        // A genuinely new event for the same package gets its own fresh deadline.
        assertTrue(state.finish(
                state.begin(),
                EnhancedStatus.Result.CONNECTED,
                GmsConnectionState.Stability.NONE,
                Collections.singletonMap("com.example.twoMinOld",
                        new GmsConnectionState.UnacknowledgedBroadcast(1_000L, "ev1-new")),
                45,
                50_000));
        assertEquals(Long.valueOf(80_000L),
                state.access(EnhancedStatus.Access.READY)
                        .unacknowledgedBroadcastExpiryElapsed("com.example.twoMinOld", 50_000));

        state.invalidate();
        assertTrue(state.access(EnhancedStatus.Access.READY)
                .currentUnacknowledgedBroadcastPackages(50_500).isEmpty());

        assertTrue(state.finish(
                state.begin(),
                EnhancedStatus.Result.CONNECTED,
                GmsConnectionState.Stability.NONE,
                Collections.singletonMap("com.example.fresh",
                        new GmsConnectionState.UnacknowledgedBroadcast(0L, "ev4")),
                46,
                55_000));
        EnhancedStatus.Snapshot revoked = state.access(EnhancedStatus.Access.NOT_GRANTED);
        assertTrue(revoked.currentUnacknowledgedBroadcastPackages(55_500).isEmpty());
        assertNull(revoked.unacknowledgedBroadcastExpiryElapsed("com.example.fresh", 55_500));
    }
}

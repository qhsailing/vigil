package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class GmsFreezeGuardPolicyTest {

    @Test public void allowsFourFastWritesSpacedByMinIntervalInWindow() {
        long t0 = 1_000_000L;
        GmsFreezeGuard.BackoffDecision d1 = GmsFreezeGuard.evaluateWriteRateLimit(t0, 0L, 0L, 0);
        assertTrue(d1.allowNow());
        assertEquals(0L, d1.delayMs());
        assertEquals(1, d1.nextWindowCount());
        assertEquals(t0, d1.nextWindowStartElapsedMs());

        GmsFreezeGuard.BackoffDecision d2 = GmsFreezeGuard.evaluateWriteRateLimit(
                t0 + 2_000L, t0, d1.nextWindowStartElapsedMs(), d1.nextWindowCount());
        assertTrue(d2.allowNow());
        assertEquals(2, d2.nextWindowCount());

        GmsFreezeGuard.BackoffDecision d3 = GmsFreezeGuard.evaluateWriteRateLimit(
                t0 + 4_000L, t0 + 2_000L, d2.nextWindowStartElapsedMs(), d2.nextWindowCount());
        assertTrue(d3.allowNow());
        assertEquals(3, d3.nextWindowCount());

        GmsFreezeGuard.BackoffDecision d4 = GmsFreezeGuard.evaluateWriteRateLimit(
                t0 + 6_000L, t0 + 4_000L, d3.nextWindowStartElapsedMs(), d3.nextWindowCount());
        assertTrue(d4.allowNow());
        assertEquals(4, d4.nextWindowCount());
    }

    @Test public void enforcesMinWriteIntervalEvenAcrossWindowBoundary() {
        long t0 = 3_000_000L;
        // Write occurred at t0 + 59_000ms (inside window). At t0 + 60_000ms, window elapsed >= 60s,
        // but elapsed since last write is only 1_000ms < 1_500ms -> must still defer by 500ms.
        GmsFreezeGuard.BackoffDecision crossWindow = GmsFreezeGuard.evaluateWriteRateLimit(
                t0 + 60_000L, t0 + 59_000L, t0, 3);
        assertFalse(crossWindow.allowNow());
        assertEquals(500L, crossWindow.delayMs());
    }

    @Test public void debouncesSubMinIntervalAndEscalatesExponentialBackoff() {
        long t0 = 2_000_000L;
        GmsFreezeGuard.BackoffDecision tooFast = GmsFreezeGuard.evaluateWriteRateLimit(
                t0 + 500L, t0, t0, 1);
        assertFalse(tooFast.allowNow());
        assertEquals(1_000L, tooFast.delayMs());
        assertEquals(1, tooFast.nextWindowCount());

        // 5th write triggers 5s backoff
        long t4 = t0 + 6_000L;
        GmsFreezeGuard.BackoffDecision fifthBlocked = GmsFreezeGuard.evaluateWriteRateLimit(
                t4, t4, t0, 4);
        assertFalse(fifthBlocked.allowNow());
        assertEquals(5_000L, fifthBlocked.delayMs());

        // After 5s, 5th write is allowed and escalates window count to 5
        long t5 = t4 + 5_000L;
        GmsFreezeGuard.BackoffDecision fifthAllowed = GmsFreezeGuard.evaluateWriteRateLimit(
                t5, t4, t0, 4);
        assertTrue(fifthAllowed.allowNow());
        assertEquals(5, fifthAllowed.nextWindowCount());

        // 6th write triggers 15s backoff
        GmsFreezeGuard.BackoffDecision sixthBlocked = GmsFreezeGuard.evaluateWriteRateLimit(
                t5, t5, t0, 5);
        assertFalse(sixthBlocked.allowNow());
        assertEquals(15_000L, sixthBlocked.delayMs());

        // 7th write after 15s executes and next triggers 60s backoff
        long t6 = t5 + 15_000L;
        GmsFreezeGuard.BackoffDecision sixthAllowed = GmsFreezeGuard.evaluateWriteRateLimit(
                t6, t5, t0, 5);
        assertTrue(sixthAllowed.allowNow());
        assertEquals(6, sixthAllowed.nextWindowCount());

        GmsFreezeGuard.BackoffDecision seventhBlocked = GmsFreezeGuard.evaluateWriteRateLimit(
                t6, t6, t0, 6);
        assertFalse(seventhBlocked.allowNow());
        assertEquals(60_000L, seventhBlocked.delayMs());

        // 8th write triggers max 300s backoff
        long t7 = t6 + 60_000L;
        GmsFreezeGuard.BackoffDecision seventhAllowed = GmsFreezeGuard.evaluateWriteRateLimit(
                t7, t6, t0, 6);
        assertTrue(seventhAllowed.allowNow());
        assertEquals(7, seventhAllowed.nextWindowCount());

        GmsFreezeGuard.BackoffDecision eighthBlocked = GmsFreezeGuard.evaluateWriteRateLimit(
                t7, t7, t0, 7);
        assertFalse(eighthBlocked.allowNow());
        assertEquals(300_000L, eighthBlocked.delayMs());
    }

    @Test public void resetsWindowAfterQuietPeriodAndOnClockRollback() {
        long t0 = 5_000_000L;
        // Normal window expires after 60s
        GmsFreezeGuard.BackoffDecision afterWindow = GmsFreezeGuard.evaluateWriteRateLimit(
                t0 + 60_000L, t0 + 10_000L, t0, 3);
        assertTrue(afterWindow.allowNow());
        assertEquals(1, afterWindow.nextWindowCount());
        assertEquals(t0 + 60_000L, afterWindow.nextWindowStartElapsedMs());

        // Storm mode resets after 60s quiet when backoff < 60s
        GmsFreezeGuard.BackoffDecision afterStormQuiet = GmsFreezeGuard.evaluateWriteRateLimit(
                t0 + 70_000L, t0 + 10_000L, t0, 4);
        assertTrue(afterStormQuiet.allowNow());
        assertEquals(1, afterStormQuiet.nextWindowCount());

        // Monotonic reset after reboot never deadlocks backoff
        GmsFreezeGuard.BackoffDecision rollback = GmsFreezeGuard.evaluateWriteRateLimit(
                t0 - 10_000L, t0 + 5_000L, t0, 7);
        assertTrue(rollback.allowNow());
        assertEquals(0L, rollback.delayMs());
        assertEquals(1, rollback.nextWindowCount());
        assertEquals(t0 - 10_000L, rollback.nextWindowStartElapsedMs());
    }
}

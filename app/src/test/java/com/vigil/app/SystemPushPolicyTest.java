package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class SystemPushPolicyTest {
    @Test public void healthyStateHasNoAnomaliesEvenWithNonAnomalyDumpSignals() {
        GreezerParser.Report zeroFreezer = new GreezerParser.Report(0, null, false);
        DeviceIdleParser.DeepDozeInfo standardDoze = new DeviceIdleParser.DeepDozeInfo(
                1_800_000L, 240_000L, 30_000L, 1_800_000L);
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, zeroFreezer, standardDoze);
        assertEquals(Boolean.TRUE, policy.gmsAvailable());
        assertEquals(Boolean.TRUE, policy.gmsIgnoresDoze());
        assertEquals(Boolean.TRUE, policy.autoSyncEnabled());
        assertFalse(policy.autoSyncNeedsAttention());
        assertFalse(policy.hasGmsDozeAnomaly());
        assertFalse(policy.hasGmsFreezerAnomaly());
        assertFalse(policy.hasDeepDozeAnomaly());
        assertFalse(policy.hasAnySystemAnomaly());
        assertTrue(policy.hasDiagnosticDumpSignals());
    }

    @Test public void disabledAutoSyncNeedsAttentionWithoutMarkingSystemAnomalies() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.FALSE);
        assertTrue(policy.autoSyncNeedsAttention());
        assertFalse(policy.hasAnySystemAnomaly());
        assertFalse(policy.hasDiagnosticDumpSignals());
    }

    @Test public void restrictedGmsDozeIsFlaggedOnlyWhenGmsIsAvailable() {
        SystemPushPolicy restricted = SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.FALSE, Boolean.TRUE);
        assertTrue(restricted.hasGmsDozeAnomaly());
        assertTrue(restricted.hasAnySystemAnomaly());
        assertFalse(restricted.autoSyncNeedsAttention());

        SystemPushPolicy disabledGms = SystemPushPolicy.evaluate(Boolean.FALSE, Boolean.FALSE, Boolean.FALSE);
        assertEquals(Boolean.FALSE, disabledGms.gmsAvailable());
        assertNull(disabledGms.gmsIgnoresDoze());
        assertFalse(disabledGms.hasGmsDozeAnomaly());
        assertFalse(disabledGms.hasAnySystemAnomaly());
        assertTrue(disabledGms.autoSyncNeedsAttention());

        SystemPushPolicy unknownGms = SystemPushPolicy.evaluate(null, Boolean.FALSE, Boolean.TRUE);
        assertNull(unknownGms.gmsAvailable());
        assertNull(unknownGms.gmsIgnoresDoze());
        assertFalse(unknownGms.hasGmsDozeAnomaly());
        assertFalse(unknownGms.hasAnySystemAnomaly());
    }

    @Test public void freezerAndDeepDozeAnomaliesFollowExactThresholdsAndGmsAvailability() {
        GreezerParser.Report activeFreezer = new GreezerParser.Report(5, 60_000L, true);
        DeviceIdleParser.DeepDozeInfo justUnderFiveMinutes = new DeviceIdleParser.DeepDozeInfo(
                100_000L, 100_000L, 50_000L, 49_999L);
        DeviceIdleParser.DeepDozeInfo exactlyFiveMinutes = new DeviceIdleParser.DeepDozeInfo(
                100_000L, 100_000L, 50_000L, 50_000L);

        SystemPushPolicy both = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, activeFreezer, justUnderFiveMinutes);
        assertTrue(both.hasGmsFreezerAnomaly());
        assertTrue(both.hasDeepDozeAnomaly());
        assertTrue(both.hasAnySystemAnomaly());

        SystemPushPolicy atThreshold = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, new GreezerParser.Report(0, null, false), exactlyFiveMinutes);
        assertFalse(atThreshold.hasGmsFreezerAnomaly());
        assertFalse(atThreshold.hasDeepDozeAnomaly());
        assertFalse(atThreshold.hasAnySystemAnomaly());

        SystemPushPolicy disabledGmsWithAggressiveDoze = SystemPushPolicy.evaluate(
                Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, activeFreezer, justUnderFiveMinutes);
        assertNull(disabledGmsWithAggressiveDoze.gmsIgnoresDoze());
        assertNull(disabledGmsWithAggressiveDoze.gmsFreezer());
        assertEquals(justUnderFiveMinutes, disabledGmsWithAggressiveDoze.deepDoze());
        assertFalse(disabledGmsWithAggressiveDoze.hasGmsDozeAnomaly());
        assertFalse(disabledGmsWithAggressiveDoze.hasGmsFreezerAnomaly());
        assertTrue(disabledGmsWithAggressiveDoze.hasDeepDozeAnomaly());
        assertTrue(disabledGmsWithAggressiveDoze.hasAnySystemAnomaly());
    }

    @Test public void withoutDiagnosticDumpSignalsStripsDumpFieldsAndWithDiagnosticSignalsMergesCleanly() {
        GreezerParser.Report freezer = new GreezerParser.Report(3, 30_000L, false);
        DeviceIdleParser.DeepDozeInfo doze = new DeviceIdleParser.DeepDozeInfo(15_000L, 15_000L, 5_000L, 15_000L);
        SystemPushPolicy full = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, freezer, doze);
        assertTrue(full.hasDiagnosticDumpSignals());

        SystemPushPolicy stripped = full.withoutDiagnosticDumpSignals();
        assertFalse(stripped.hasDiagnosticDumpSignals());
        assertNull(stripped.gmsFreezer());
        assertNull(stripped.deepDoze());
        assertEquals(Boolean.TRUE, stripped.gmsAvailable());
        assertEquals(Boolean.FALSE, stripped.gmsIgnoresDoze());
        assertEquals(Boolean.FALSE, stripped.autoSyncEnabled());
        assertTrue(stripped.hasGmsDozeAnomaly());
        assertFalse(stripped.hasGmsFreezerAnomaly());
        assertFalse(stripped.hasDeepDozeAnomaly());
        assertTrue(stripped.hasAnySystemAnomaly());

        SystemPushPolicy merged = stripped.withDiagnosticSignals(freezer, doze);
        assertEquals(full, merged);

        SystemPushPolicy noGmsBase = SystemPushPolicy.evaluate(Boolean.FALSE, Boolean.FALSE, Boolean.TRUE);
        SystemPushPolicy noGmsMerged = noGmsBase.withDiagnosticSignals(freezer, doze);
        assertNull(noGmsMerged.gmsFreezer());
        assertEquals(doze, noGmsMerged.deepDoze());
    }

    @Test public void resolveSignalsForRefreshPreservesPreviousSignalsDuringForegroundRevalidationOnly() {
        GreezerParser.Report prevFreezer = new GreezerParser.Report(39, 1_093_000L, true);
        DeviceIdleParser.DeepDozeInfo prevDoze = new DeviceIdleParser.DeepDozeInfo(
                15_000L, 15_000L, 5_000L, 15_000L);
        SystemPushPolicy previous = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, prevFreezer, prevDoze);

        // Foreground manual check invalidates cache -> retain previous signals while revalidating to avoid UI flicker.
        SystemPushPolicy.DiagnosticSignals revalidating = previous.resolveSignalsForRefresh(
                true, true, Boolean.TRUE, 10123, 10123, null, false, null, false);
        assertEquals(prevFreezer, revalidating.gmsFreezer());
        assertEquals(prevDoze, revalidating.deepDoze());

        // Fresh cache hit (including fresh null) must override previous signals instead of retaining stale values.
        GreezerParser.Report freshZero = new GreezerParser.Report(0, null, false);
        SystemPushPolicy.DiagnosticSignals freshOverride = previous.resolveSignalsForRefresh(
                true, true, Boolean.TRUE, 10123, 10123, freshZero, true, null, true);
        assertEquals(freshZero, freshOverride.gmsFreezer());
        assertNull(freshOverride.deepDoze());

        // Revoked grant must drop all privileged signals immediately.
        SystemPushPolicy.DiagnosticSignals revoked = previous.resolveSignalsForRefresh(
                false, true, Boolean.TRUE, 10123, 10123, prevFreezer, true, prevDoze, true);
        assertNull(revoked.gmsFreezer());
        assertNull(revoked.deepDoze());

        // Background refresh with cold cache must not carry forward stale signals without scheduling dumps.
        SystemPushPolicy.DiagnosticSignals backgroundCold = previous.resolveSignalsForRefresh(
                true, false, Boolean.TRUE, 10123, 10123, null, false, null, false);
        assertNull(backgroundCold.gmsFreezer());
        assertNull(backgroundCold.deepDoze());

        // GMS UID change or GMS disabled must never carry forward old GMS freezer signals.
        SystemPushPolicy.DiagnosticSignals uidChanged = previous.resolveSignalsForRefresh(
                true, true, Boolean.TRUE, 10123, 10999, null, false, null, false);
        assertNull(uidChanged.gmsFreezer());
        assertEquals(prevDoze, uidChanged.deepDoze());

        SystemPushPolicy.DiagnosticSignals gmsDisabled = previous.resolveSignalsForRefresh(
                true, true, Boolean.FALSE, 10123, null, null, false, null, false);
        assertNull(gmsDisabled.gmsFreezer());
        assertEquals(prevDoze, gmsDisabled.deepDoze());
    }
}

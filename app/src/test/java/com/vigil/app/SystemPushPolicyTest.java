package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class SystemPushPolicyTest {
    @Test public void healthyStateNeedsNoAttentionOrNote() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.TRUE,
                "com.example.a, " + SystemPushPolicy.GMS_PACKAGE + ", com.example.b",
                Boolean.TRUE,
                Boolean.TRUE);
        assertEquals(Boolean.TRUE, policy.gmsAvailable());
        assertEquals(Boolean.TRUE, policy.gmsInSystemList());
        assertEquals(Boolean.TRUE, policy.gmsIgnoresDoze());
        assertEquals(Boolean.TRUE, policy.autoSyncEnabled());
        assertFalse(policy.shouldShowGmsListNote());
        assertFalse(policy.autoSyncNeedsAttention());
    }

    @Test public void gmsMissingFromSystemListShowsNeutralNoteOnly() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.TRUE,
                "com.example.a,com.google.android.gms.fake",
                Boolean.TRUE,
                Boolean.TRUE);
        assertEquals(Boolean.TRUE, policy.gmsAvailable());
        assertEquals(Boolean.FALSE, policy.gmsInSystemList());
        assertTrue(policy.shouldShowGmsListNote());
        assertFalse(policy.autoSyncNeedsAttention());
    }

    @Test public void emptyWhitelistMarksGmsAsNotListed() {
        SystemPushPolicy empty = SystemPushPolicy.evaluate(Boolean.TRUE, "", Boolean.TRUE, Boolean.TRUE);
        SystemPushPolicy blank = SystemPushPolicy.evaluate(Boolean.TRUE, " ,  ", Boolean.TRUE, Boolean.TRUE);
        assertEquals(Boolean.FALSE, empty.gmsInSystemList());
        assertTrue(empty.shouldShowGmsListNote());
        assertEquals(Boolean.FALSE, blank.gmsInSystemList());
        assertTrue(blank.shouldShowGmsListNote());
    }

    @Test public void disabledAutoSyncNeedsAttentionWhileGmsDozeStaysInformational() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.TRUE,
                SystemPushPolicy.GMS_PACKAGE,
                Boolean.FALSE,
                Boolean.FALSE);
        assertEquals(Boolean.TRUE, policy.gmsInSystemList());
        assertEquals(Boolean.FALSE, policy.gmsIgnoresDoze());
        assertEquals(Boolean.FALSE, policy.autoSyncEnabled());
        assertFalse(policy.shouldShowGmsListNote());
        assertTrue(policy.autoSyncNeedsAttention());
    }

    @Test public void nullWhitelistLeavesMembershipUnknownWithoutNote() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(Boolean.TRUE, null, Boolean.TRUE, Boolean.TRUE);
        assertEquals(Boolean.TRUE, policy.gmsAvailable());
        assertNull(policy.gmsInSystemList());
        assertFalse(policy.shouldShowGmsListNote());
        assertFalse(policy.autoSyncNeedsAttention());
    }

    @Test public void disabledGmsClearsGmsSpecificFieldsWhilePreservingAutoSync() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.FALSE,
                SystemPushPolicy.GMS_PACKAGE,
                Boolean.FALSE,
                Boolean.FALSE);
        assertEquals(Boolean.FALSE, policy.gmsAvailable());
        assertNull(policy.gmsInSystemList());
        assertNull(policy.gmsIgnoresDoze());
        assertEquals(Boolean.FALSE, policy.autoSyncEnabled());
        assertFalse(policy.shouldShowGmsListNote());
        assertTrue(policy.autoSyncNeedsAttention());
    }

    @Test public void unknownGmsAndUnknownSignalsStayNeutral() {
        SystemPushPolicy unknownGms = SystemPushPolicy.evaluate(
                null,
                "com.example.a",
                Boolean.FALSE,
                Boolean.TRUE);
        assertNull(unknownGms.gmsAvailable());
        assertNull(unknownGms.gmsInSystemList());
        assertNull(unknownGms.gmsIgnoresDoze());
        assertEquals(Boolean.TRUE, unknownGms.autoSyncEnabled());
        assertFalse(unknownGms.shouldShowGmsListNote());
        assertFalse(unknownGms.autoSyncNeedsAttention());

        SystemPushPolicy allUnknown = SystemPushPolicy.evaluate(Boolean.TRUE, null, null, null);
        assertNull(allUnknown.gmsInSystemList());
        assertNull(allUnknown.gmsIgnoresDoze());
        assertNull(allUnknown.autoSyncEnabled());
        assertFalse(allUnknown.shouldShowGmsListNote());
        assertFalse(allUnknown.autoSyncNeedsAttention());
    }

    @Test public void parsesPowerProcWhitelistIntoFourStates() {
        assertEquals(SystemPushPolicy.ProcWhitelistState.UNKNOWN,
                SystemPushPolicy.parseProcWhitelist(null));
        assertEquals(SystemPushPolicy.ProcWhitelistState.UNKNOWN,
                SystemPushPolicy.parseProcWhitelist(" , ;  "));
        assertEquals(SystemPushPolicy.ProcWhitelistState.INCLUDES_MAIN_GMS,
                SystemPushPolicy.parseProcWhitelist("com.xiaomi.xmsf,com.google.android.gms.persistent,com.google.android.gms"));
        assertEquals(SystemPushPolicy.ProcWhitelistState.LEGACY_PERSISTENT_ONLY,
                SystemPushPolicy.parseProcWhitelist("com.xiaomi.xmsf; com.google.android.gms.persistent"));
        assertEquals(SystemPushPolicy.ProcWhitelistState.OMITS_GMS,
                SystemPushPolicy.parseProcWhitelist("com.xiaomi.xmsf,com.google.android.gms.fake"));
    }

    @Test public void hintPriorityPrefersActiveFreezerOverLegacyProcWhitelistAndStockNote() {
        GreezerParser.Report activeFreezer = new GreezerParser.Report(12, 60_000L, true);
        GreezerParser.Report zeroFreezer = new GreezerParser.Report(0, null, false);

        SystemPushPolicy frozen = SystemPushPolicy.evaluate(
                Boolean.TRUE, SystemPushPolicy.GMS_PACKAGE, Boolean.TRUE, Boolean.TRUE,
                SystemPushPolicy.GMS_PACKAGE, activeFreezer, null);
        assertEquals(SystemPushPolicy.GmsHintKind.FREEZER_ACTIVE, frozen.gmsHintKind());
        assertTrue(frozen.shouldShowGmsListNote());

        SystemPushPolicy legacyProc = SystemPushPolicy.evaluate(
                Boolean.TRUE, "com.example.other", Boolean.TRUE, Boolean.TRUE,
                SystemPushPolicy.GMS_PERSISTENT_PROCESS, zeroFreezer, null);
        assertEquals(SystemPushPolicy.GmsHintKind.LEGACY_PROC_WHITELIST, legacyProc.gmsHintKind());
        assertTrue(legacyProc.shouldShowGmsListNote());

        SystemPushPolicy stockNotListed = SystemPushPolicy.evaluate(
                Boolean.TRUE, "com.example.other", Boolean.TRUE, Boolean.TRUE,
                SystemPushPolicy.GMS_PACKAGE, zeroFreezer, null);
        assertEquals(SystemPushPolicy.GmsHintKind.STOCK_NOT_LISTED, stockNotListed.gmsHintKind());
        assertTrue(stockNotListed.shouldShowGmsListNote());

        SystemPushPolicy healthy = SystemPushPolicy.evaluate(
                Boolean.TRUE, SystemPushPolicy.GMS_PACKAGE, Boolean.TRUE, Boolean.TRUE,
                SystemPushPolicy.GMS_PACKAGE, zeroFreezer, null);
        assertEquals(SystemPushPolicy.GmsHintKind.NONE, healthy.gmsHintKind());
        assertFalse(healthy.shouldShowGmsListNote());
    }

    @Test public void withoutDiagnosticDumpSignalsClearsFreezerAndDeepDozeWhileKeepingUnprivilegedFields() {
        GreezerParser.Report freezer = new GreezerParser.Report(5, 30_000L, false);
        DeviceIdleParser.DeepDozeInfo doze = new DeviceIdleParser.DeepDozeInfo(15_000L, 15_000L, 5_000L, 15_000L);
        SystemPushPolicy full = SystemPushPolicy.evaluate(
                Boolean.TRUE, "com.example.other", Boolean.TRUE, Boolean.FALSE,
                SystemPushPolicy.GMS_PERSISTENT_PROCESS, freezer, doze);

        SystemPushPolicy stripped = full.withoutDiagnosticDumpSignals();
        assertNull(stripped.gmsFreezer());
        assertNull(stripped.deepDoze());
        assertEquals(Boolean.TRUE, stripped.gmsAvailable());
        assertEquals(Boolean.FALSE, stripped.gmsInSystemList());
        assertEquals(Boolean.TRUE, stripped.gmsIgnoresDoze());
        assertEquals(Boolean.FALSE, stripped.autoSyncEnabled());
        assertEquals(SystemPushPolicy.ProcWhitelistState.LEGACY_PERSISTENT_ONLY, stripped.gmsProcWhitelist());
        assertFalse(stripped.gmsProcWhitelistFromDump());
        assertEquals(SystemPushPolicy.GmsHintKind.LEGACY_PROC_WHITELIST, stripped.gmsHintKind());
    }

    @Test public void withoutDiagnosticDumpSignalsAlsoClearsDumpSourcedProcWhitelistAndOverlaysMergeSafely() {
        GreezerParser.Report freezer = new GreezerParser.Report(2, 15_000L, true);
        DeviceIdleParser.DeepDozeInfo doze = new DeviceIdleParser.DeepDozeInfo(15_000L, 15_000L, 5_000L, 15_000L);
        SystemPushPolicy dumpSourced = SystemPushPolicy.evaluate(
                Boolean.TRUE, "com.example.other", Boolean.TRUE, Boolean.TRUE,
                SystemPushPolicy.GMS_PERSISTENT_PROCESS, true, freezer, doze);
        assertTrue(dumpSourced.gmsProcWhitelistFromDump());
        assertTrue(dumpSourced.hasDiagnosticDumpSignals());

        SystemPushPolicy stripped = dumpSourced.withoutDiagnosticDumpSignals();
        assertFalse(stripped.hasDiagnosticDumpSignals());
        assertFalse(stripped.gmsProcWhitelistFromDump());
        assertEquals(SystemPushPolicy.ProcWhitelistState.UNKNOWN, stripped.gmsProcWhitelist());
        assertNull(stripped.gmsFreezer());
        assertNull(stripped.deepDoze());
        assertEquals(SystemPushPolicy.GmsHintKind.STOCK_NOT_LISTED, stripped.gmsHintKind());

        SystemPushPolicy reMerged = stripped.withDiagnosticOverlays(
                SystemPushPolicy.ProcWhitelistState.LEGACY_PERSISTENT_ONLY, freezer, doze);
        assertEquals(SystemPushPolicy.ProcWhitelistState.LEGACY_PERSISTENT_ONLY, reMerged.gmsProcWhitelist());
        assertTrue(reMerged.gmsProcWhitelistFromDump());
        assertEquals(freezer, reMerged.gmsFreezer());
        assertEquals(doze, reMerged.deepDoze());

        // Direct unprivileged proc whitelist must not be overwritten by a dump overlay.
        SystemPushPolicy directBase = SystemPushPolicy.evaluate(
                Boolean.TRUE, "com.example.other", Boolean.TRUE, Boolean.TRUE,
                SystemPushPolicy.GMS_PACKAGE, false, null, null);
        SystemPushPolicy directWithDiag = directBase.withDiagnosticOverlays(
                SystemPushPolicy.ProcWhitelistState.LEGACY_PERSISTENT_ONLY, freezer, doze);
        assertEquals(SystemPushPolicy.ProcWhitelistState.INCLUDES_MAIN_GMS, directWithDiag.gmsProcWhitelist());
        assertFalse(directWithDiag.gmsProcWhitelistFromDump());
    }

    @Test public void disabledGmsClearsProcWhitelistAndFreezerWhilePreservingDeepDozeAndAutoSync() {
        GreezerParser.Report freezer = new GreezerParser.Report(3, 10_000L, false);
        DeviceIdleParser.DeepDozeInfo doze = new DeviceIdleParser.DeepDozeInfo(15_000L, 15_000L, 5_000L, 15_000L);
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.FALSE, SystemPushPolicy.GMS_PACKAGE, Boolean.TRUE, Boolean.FALSE,
                SystemPushPolicy.GMS_PACKAGE, freezer, doze);

        assertEquals(Boolean.FALSE, policy.gmsAvailable());
        assertNull(policy.gmsInSystemList());
        assertNull(policy.gmsIgnoresDoze());
        assertEquals(SystemPushPolicy.ProcWhitelistState.UNKNOWN, policy.gmsProcWhitelist());
        assertNull(policy.gmsFreezer());
        assertEquals(doze, policy.deepDoze());
        assertEquals(Boolean.FALSE, policy.autoSyncEnabled());
        assertEquals(SystemPushPolicy.GmsHintKind.NONE, policy.gmsHintKind());
    }
}

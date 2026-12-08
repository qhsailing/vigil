package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class GmsFreezeGuardUiModelTest {

    @Test public void disablesCleanlyOnNonHyperOsAndUnavailableGms() {
        GmsFreezeGuardUiModel.Evaluation nonHyperOs = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(
                        false, true, false, false, false, false, GmsFreezeGuard.Outcome.NONE,
                        0, 0L, AutostartStatusReader.Status.DISABLED, false, false, false, false, false));
        assertFalse(nonHyperOs.switchChecked());
        assertFalse(nonHyperOs.switchEnabled());
        assertFalse(nonHyperOs.prereqVisible());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.UNSUPPORTED_ROM, nonHyperOs.statusKind());
        assertFalse(nonHyperOs.hasAnyAction());

        GmsFreezeGuardUiModel.Evaluation noGmsOff = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(
                        true, false, false, false, false, false, GmsFreezeGuard.Outcome.NONE,
                        0, 0L, AutostartStatusReader.Status.ENABLED, true, true, true, true, true));
        assertFalse(noGmsOff.switchChecked());
        assertFalse(noGmsOff.switchEnabled());
        assertFalse(noGmsOff.prereqVisible());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.GMS_UNAVAILABLE, noGmsOff.statusKind());

        // If previously enabled before GMS got disabled, switch stays enabled so user can turn it off.
        GmsFreezeGuardUiModel.Evaluation noGmsOn = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(
                        true, false, true, false, false, false, GmsFreezeGuard.Outcome.GMS_UNAVAILABLE,
                        0, 0L, AutostartStatusReader.Status.ENABLED, true, true, true, true, true));
        assertTrue(noGmsOn.switchChecked());
        assertTrue(noGmsOn.switchEnabled());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.GMS_UNAVAILABLE, noGmsOn.statusKind());
    }

    @Test public void offStateDistinguishesListedVsUnlistedWithoutShowingPrereqs() {
        GmsFreezeGuardUiModel.Evaluation offListed = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(
                        true, true, false, true, false, false, GmsFreezeGuard.Outcome.NONE,
                        0, 0L, AutostartStatusReader.Status.DISABLED, false, false, false, false, false));
        assertFalse(offListed.switchChecked());
        assertTrue(offListed.switchEnabled());
        assertFalse(offListed.prereqVisible());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.DISABLED_LISTED, offListed.statusKind());

        GmsFreezeGuardUiModel.Evaluation offUnlisted = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(
                        true, true, false, false, false, false, GmsFreezeGuard.Outcome.NONE,
                        0, 0L, AutostartStatusReader.Status.DISABLED, false, false, false, false, false));
        assertEquals(GmsFreezeGuardUiModel.StatusKind.DISABLED_UNLISTED, offUnlisted.statusKind());
    }

    @Test public void activeStatesCoverHealthyPrereqRiskShizukuBlockersAndBackoff() {
        // Fully healthy with restore stats
        GmsFreezeGuardUiModel.Evaluation healthy = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(
                        true, true, true, true, false, false, GmsFreezeGuard.Outcome.RESTORED,
                        3, 1_700_000_000_000L, AutostartStatusReader.Status.ENABLED, true, true,
                        true, true, true));
        assertTrue(healthy.switchChecked());
        assertTrue(healthy.prereqVisible());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.ACTIVE_PROTECTED, healthy.statusKind());
        assertTrue(healthy.showRestoreStats());
        assertEquals(GmsFreezeGuardUiModel.Tone.OK, healthy.autostartTone());
        assertEquals(GmsFreezeGuardUiModel.Tone.OK, healthy.batteryTone());
        assertEquals(GmsFreezeGuardUiModel.Tone.OK, healthy.shizukuTone());
        assertFalse(healthy.hasAnyAction());

        // Listed, but Autostart disabled + battery not exempt -> prereq risk + action buttons
        GmsFreezeGuardUiModel.Evaluation risk = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(
                        true, true, true, true, false, false, GmsFreezeGuard.Outcome.ALREADY_LISTED,
                        0, 0L, AutostartStatusReader.Status.DISABLED, false, false,
                        true, true, true));
        assertEquals(GmsFreezeGuardUiModel.StatusKind.ACTIVE_PROTECTED_PREREQ_RISK, risk.statusKind());
        assertFalse(risk.showRestoreStats());
        assertEquals(GmsFreezeGuardUiModel.Tone.ANOMALY, risk.autostartTone());
        assertEquals(GmsFreezeGuardUiModel.Tone.ADVISORY, risk.batteryTone());
        assertFalse(risk.showRepairAction());
        assertTrue(risk.showAutostartAction());
        assertTrue(risk.showBatteryAction());
        assertFalse(risk.showShizukuAction());

        // Unlisted + Shizuku not running
        GmsFreezeGuardUiModel.Evaluation noShizukuStart = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(
                        true, true, true, false, false, false, GmsFreezeGuard.Outcome.SHIZUKU_UNAVAILABLE,
                        1, 1_700_000_000_000L, AutostartStatusReader.Status.ENABLED, true, true,
                        true, false, false));
        assertEquals(GmsFreezeGuardUiModel.StatusKind.ACTIVE_NEEDS_SHIZUKU_START, noShizukuStart.statusKind());
        assertFalse(noShizukuStart.showRepairAction());
        assertTrue(noShizukuStart.showShizukuAction());
        assertEquals(GmsFreezeGuardUiModel.ShizukuDetail.NOT_RUNNING, noShizukuStart.shizukuDetail());

        // Unlisted + Shizuku running but unauthorized
        GmsFreezeGuardUiModel.Evaluation needsAuth = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(
                        true, true, true, false, false, false, GmsFreezeGuard.Outcome.SHIZUKU_UNAUTHORIZED,
                        0, 0L, AutostartStatusReader.Status.ENABLED, true, true,
                        true, true, false));
        assertEquals(GmsFreezeGuardUiModel.StatusKind.ACTIVE_NEEDS_SHIZUKU_AUTH, needsAuth.statusKind());
        assertEquals(GmsFreezeGuardUiModel.ShizukuDetail.NEEDS_AUTH, needsAuth.shizukuDetail());
        assertTrue(needsAuth.showShizukuAction());

        // Unlisted + Shizuku ready + backoff deferred -> exposes manual Repair now button
        GmsFreezeGuardUiModel.Evaluation backoff = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(
                        true, true, true, false, false, true, GmsFreezeGuard.Outcome.BACKOFF_DEFERRED,
                        4, 1_700_000_000_000L, AutostartStatusReader.Status.ENABLED, true, true,
                        true, true, true));
        assertEquals(GmsFreezeGuardUiModel.StatusKind.ACTIVE_BACKOFF_DEFERRED, backoff.statusKind());
        assertTrue(backoff.showRepairAction());
        assertFalse(backoff.showShizukuAction());

        // Repairing in flight suppresses Repair now button
        GmsFreezeGuardUiModel.Evaluation repairing = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(
                        true, true, true, false, true, false, GmsFreezeGuard.Outcome.NONE,
                        0, 0L, AutostartStatusReader.Status.ENABLED, true, true,
                        true, true, true));
        assertEquals(GmsFreezeGuardUiModel.StatusKind.REPAIRING, repairing.statusKind());
        assertFalse(repairing.showRepairAction());
    }
}

package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class GmsFreezeGuardUiModelTest {

    @Test public void hidesCardOnUnsupportedRomAndHandlesNullInput() {
        GmsFreezeGuardUiModel.Evaluation nullEval = GmsFreezeGuardUiModel.evaluate(null);
        assertFalse(nullEval.cardVisible());
        assertEquals(GmsFreezeGuardUiModel.Tone.NEUTRAL, nullEval.statusTone());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.HIDDEN_UNSUPPORTED_ROM, nullEval.statusKind());
        assertEquals(GmsFreezeGuardUiModel.ButtonState.HIDDEN, nullEval.buttonState());
        assertFalse(nullEval.showPitfallNote());

        GmsFreezeGuardUiModel.Evaluation nonHyperOs = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(false, true, Boolean.FALSE, false, false, true, true));
        assertFalse(nonHyperOs.cardVisible());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.HIDDEN_UNSUPPORTED_ROM, nonHyperOs.statusKind());
        assertEquals(GmsFreezeGuardUiModel.ButtonState.HIDDEN, nonHyperOs.buttonState());
        assertFalse(nonHyperOs.showPitfallNote());
    }

    @Test public void hidesActionAndPitfallNoteWhenGmsOrListUnavailable() {
        GmsFreezeGuardUiModel.Evaluation noGms = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(true, false, Boolean.FALSE, false, false, true, true));
        assertTrue(noGms.cardVisible());
        assertEquals(GmsFreezeGuardUiModel.Tone.NEUTRAL, noGms.statusTone());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.GMS_UNAVAILABLE, noGms.statusKind());
        assertEquals(GmsFreezeGuardUiModel.ButtonState.HIDDEN, noGms.buttonState());
        assertFalse(noGms.showPitfallNote());

        GmsFreezeGuardUiModel.Evaluation noList = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(true, true, null, false, false, true, true));
        assertTrue(noList.cardVisible());
        assertEquals(GmsFreezeGuardUiModel.Tone.NEUTRAL, noList.statusTone());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.LIST_UNAVAILABLE, noList.statusKind());
        assertEquals(GmsFreezeGuardUiModel.ButtonState.HIDDEN, noList.buttonState());
        assertFalse(noList.showPitfallNote());
    }

    @Test public void protectedStateShowsOkToneHidesWriteButtonAndKeepsPitfallNote() {
        GmsFreezeGuardUiModel.Evaluation protectedEval = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(true, true, Boolean.TRUE, false, false, false, false));
        assertTrue(protectedEval.cardVisible());
        assertEquals(GmsFreezeGuardUiModel.Tone.OK, protectedEval.statusTone());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.PROTECTED, protectedEval.statusKind());
        assertEquals(GmsFreezeGuardUiModel.ButtonState.HIDDEN, protectedEval.buttonState());
        assertTrue(protectedEval.showPitfallNote());
    }

    @Test public void unlistedStatesCoverInFlightConnectingAndThreeShizukuStates() {
        GmsFreezeGuardUiModel.Evaluation adding = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(true, true, Boolean.FALSE, true, false, true, true));
        assertTrue(adding.cardVisible());
        assertEquals(GmsFreezeGuardUiModel.Tone.ADVISORY, adding.statusTone());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.ADDING, adding.statusKind());
        assertEquals(GmsFreezeGuardUiModel.ButtonState.ADDING, adding.buttonState());
        assertTrue(adding.showPitfallNote());

        GmsFreezeGuardUiModel.Evaluation connecting = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(true, true, Boolean.FALSE, false, true, true, true));
        assertEquals(GmsFreezeGuardUiModel.Tone.ADVISORY, connecting.statusTone());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.CONNECTING_SHIZUKU, connecting.statusKind());
        assertEquals(GmsFreezeGuardUiModel.ButtonState.CONNECTING, connecting.buttonState());
        assertTrue(connecting.showPitfallNote());

        GmsFreezeGuardUiModel.Evaluation ready = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(true, true, Boolean.FALSE, false, false, true, true));
        assertEquals(GmsFreezeGuardUiModel.Tone.ANOMALY, ready.statusTone());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.UNLISTED_SHIZUKU_READY, ready.statusKind());
        assertEquals(GmsFreezeGuardUiModel.ButtonState.ADD_IDLE, ready.buttonState());
        assertTrue(ready.showPitfallNote());

        GmsFreezeGuardUiModel.Evaluation stopped = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(true, true, Boolean.FALSE, false, false, true, false));
        assertEquals(GmsFreezeGuardUiModel.Tone.ANOMALY, stopped.statusTone());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.UNLISTED_SHIZUKU_NOT_RUNNING, stopped.statusKind());
        assertEquals(GmsFreezeGuardUiModel.ButtonState.ADD_IDLE, stopped.buttonState());
        assertTrue(stopped.showPitfallNote());

        GmsFreezeGuardUiModel.Evaluation missing = GmsFreezeGuardUiModel.evaluate(
                new GmsFreezeGuardUiModel.Input(true, true, Boolean.FALSE, false, false, false, false));
        assertEquals(GmsFreezeGuardUiModel.Tone.ANOMALY, missing.statusTone());
        assertEquals(GmsFreezeGuardUiModel.StatusKind.UNLISTED_SHIZUKU_MISSING, missing.statusKind());
        assertEquals(GmsFreezeGuardUiModel.ButtonState.ADD_IDLE, missing.buttonState());
        assertTrue(missing.showPitfallNote());
    }

    @Test public void quickActionRoutesToInPlaceOnlyWhenUnlistedAndShizukuRunningOrInFlight() {
        GmsFreezeGuardUiModel.QuickActionEvaluation noAttention = GmsFreezeGuardUiModel.evaluateQuickAction(
                false, true, true, true, true);
        assertEquals(GmsFreezeGuardUiModel.QuickActionMode.OPEN_SETTINGS, noAttention.mode());
        assertTrue(noAttention.enabled());
        assertFalse(noAttention.usesInPlaceFlow());

        GmsFreezeGuardUiModel.QuickActionEvaluation adding = GmsFreezeGuardUiModel.evaluateQuickAction(
                true, false, true, true, false);
        assertEquals(GmsFreezeGuardUiModel.QuickActionMode.ADDING, adding.mode());
        assertFalse(adding.enabled());
        assertTrue(adding.usesInPlaceFlow());

        GmsFreezeGuardUiModel.QuickActionEvaluation connecting = GmsFreezeGuardUiModel.evaluateQuickAction(
                true, false, false, true, false);
        assertEquals(GmsFreezeGuardUiModel.QuickActionMode.CONNECTING, connecting.mode());
        assertFalse(connecting.enabled());
        assertTrue(connecting.usesInPlaceFlow());

        GmsFreezeGuardUiModel.QuickActionEvaluation inPlaceReady = GmsFreezeGuardUiModel.evaluateQuickAction(
                true, true, false, false, false);
        assertEquals(GmsFreezeGuardUiModel.QuickActionMode.ADD_IN_PLACE, inPlaceReady.mode());
        assertTrue(inPlaceReady.enabled());
        assertTrue(inPlaceReady.usesInPlaceFlow());

        GmsFreezeGuardUiModel.QuickActionEvaluation inPlaceGrantBusy = GmsFreezeGuardUiModel.evaluateQuickAction(
                true, true, false, false, true);
        assertEquals(GmsFreezeGuardUiModel.QuickActionMode.ADD_IN_PLACE, inPlaceGrantBusy.mode());
        assertFalse(inPlaceGrantBusy.enabled());
        assertTrue(inPlaceGrantBusy.usesInPlaceFlow());

        GmsFreezeGuardUiModel.QuickActionEvaluation stopped = GmsFreezeGuardUiModel.evaluateQuickAction(
                true, false, false, false, true);
        assertEquals(GmsFreezeGuardUiModel.QuickActionMode.OPEN_SETTINGS, stopped.mode());
        assertTrue(stopped.enabled());
        assertFalse(stopped.usesInPlaceFlow());

        GmsFreezeGuardUiModel.QuickActionEvaluation startShizukuReady = GmsFreezeGuardUiModel.evaluateQuickAction(
                true, true, false, false, false, false);
        assertEquals(GmsFreezeGuardUiModel.QuickActionMode.START_SHIZUKU, startShizukuReady.mode());
        assertTrue(startShizukuReady.enabled());
        assertTrue(startShizukuReady.usesInPlaceFlow());

        GmsFreezeGuardUiModel.QuickActionEvaluation startShizukuBusy = GmsFreezeGuardUiModel.evaluateQuickAction(
                true, true, false, false, false, true);
        assertEquals(GmsFreezeGuardUiModel.QuickActionMode.START_SHIZUKU, startShizukuBusy.mode());
        assertFalse(startShizukuBusy.enabled());
        assertTrue(startShizukuBusy.usesInPlaceFlow());

        GmsFreezeGuardUiModel.QuickActionEvaluation noAttentionIgnoresInstalled = GmsFreezeGuardUiModel.evaluateQuickAction(
                false, true, false, false, false, false);
        assertEquals(GmsFreezeGuardUiModel.QuickActionMode.OPEN_SETTINGS, noAttentionIgnoresInstalled.mode());
        assertTrue(noAttentionIgnoresInstalled.enabled());
        assertFalse(noAttentionIgnoresInstalled.usesInPlaceFlow());

        GmsFreezeGuardUiModel.QuickActionEvaluation runningBeatsInstalled = GmsFreezeGuardUiModel.evaluateQuickAction(
                true, true, true, false, false, false);
        assertEquals(GmsFreezeGuardUiModel.QuickActionMode.ADD_IN_PLACE, runningBeatsInstalled.mode());
        assertTrue(runningBeatsInstalled.enabled());
        assertTrue(runningBeatsInstalled.usesInPlaceFlow());
    }

    @Test public void tileUnrestrictedAlertOnlySurfacesOnFreshConnectedOrDisconnectedVerdicts() {
        long now = 50_000L;
        EnhancedStatus.Snapshot connected = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, 1_000L, now);
        EnhancedStatus.Snapshot disconnected = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.READY, EnhancedStatus.Result.DISCONNECTED, 1_000L, now);
        EnhancedStatus.Snapshot stale = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, 1_000L, now - 15_000L);
        EnhancedStatus.Snapshot checking = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.READY, EnhancedStatus.Result.CHECKING, 0L, now);
        EnhancedStatus.Snapshot notGranted = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, 0L, now);
        EnhancedStatus.Snapshot noData = new EnhancedStatus.Snapshot(
                EnhancedStatus.Access.READY, EnhancedStatus.Result.NO_DATA, 1_000L, now);

        assertTrue(GuardTileService.shouldSurfaceUnrestrictedAlertOnTile(connected, now, true));
        assertTrue(GuardTileService.shouldSurfaceUnrestrictedAlertOnTile(disconnected, now, true));
        assertFalse(GuardTileService.shouldSurfaceUnrestrictedAlertOnTile(connected, now, false));
        assertFalse(GuardTileService.shouldSurfaceUnrestrictedAlertOnTile(disconnected, now, false));
        assertFalse(GuardTileService.shouldSurfaceUnrestrictedAlertOnTile(stale, now, true));
        assertFalse(GuardTileService.shouldSurfaceUnrestrictedAlertOnTile(checking, now, true));
        assertFalse(GuardTileService.shouldSurfaceUnrestrictedAlertOnTile(notGranted, now, true));
        assertFalse(GuardTileService.shouldSurfaceUnrestrictedAlertOnTile(noData, now, true));
        assertFalse(GuardTileService.shouldSurfaceUnrestrictedAlertOnTile(null, now, true));
    }
}

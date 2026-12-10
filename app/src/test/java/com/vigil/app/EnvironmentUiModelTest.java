package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class EnvironmentUiModelTest {
    @Test
    public void notCheckedProbeDistinguishesActiveCheckFromIdleIncomplete() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
        EnvironmentUiModel.Evaluation busyEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.NOT_CHECKED, policy, false, true, false);
        assertEquals(0, busyEval.anomalyCount());
        assertEquals(0, busyEval.advisoryCount());
        assertEquals(5, busyEval.totalItems());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, busyEval.networkTone());
        assertEquals(EnvironmentUiModel.NetworkDetail.CHECKING, busyEval.networkDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_WIRELESS_SETTINGS, busyEval.networkAction());
        assertEquals(EnvironmentUiModel.BadgeState.CHECKING, busyEval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.CHECKING, busyEval.summaryKind());
        assertFalse(busyEval.hasActionableAnomalies());

        EnvironmentUiModel.Evaluation idleEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.NOT_CHECKED, policy, false, false, false);
        assertEquals(0, idleEval.anomalyCount());
        assertEquals(0, idleEval.advisoryCount());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, idleEval.networkTone());
        assertEquals(EnvironmentUiModel.NetworkDetail.NOT_CHECKED, idleEval.networkDetail());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, idleEval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.INCOMPLETE, idleEval.summaryKind());
    }

    @Test
    public void unavailableNetworkProbeIsNeutralIncompleteNotFalseAnomaly() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
        EnvironmentUiModel.Evaluation eval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.UNAVAILABLE, policy, false, false, false);
        assertEquals(0, eval.anomalyCount());
        assertEquals(0, eval.advisoryCount());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, eval.networkTone());
        assertEquals(EnvironmentUiModel.NetworkDetail.UNAVAILABLE, eval.networkDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_WIRELESS_SETTINGS, eval.networkAction());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, eval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.INCOMPLETE, eval.summaryKind());
    }

    @Test
    public void networkActionDistinguishesOfflineWirelessFromUnreachableVpn() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
        EnvironmentUiModel.Evaluation offline = EnvironmentUiModel.evaluate(
                NetworkProbe.State.OFFLINE, policy, false, false, false);
        assertEquals(EnvironmentUiModel.Tone.ANOMALY, offline.networkTone());
        assertEquals(1, offline.anomalyCount());
        assertTrue(offline.hasActionableAnomalies());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_WIRELESS_SETTINGS, offline.networkAction());

        EnvironmentUiModel.Evaluation unreachable = EnvironmentUiModel.evaluate(
                NetworkProbe.State.UNREACHABLE, policy, false, false, false);
        assertEquals(EnvironmentUiModel.Tone.ANOMALY, unreachable.networkTone());
        assertEquals(1, unreachable.anomalyCount());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_VPN_SETTINGS, unreachable.networkAction());

        EnvironmentUiModel.Evaluation reachable = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, policy, false, false, false);
        assertEquals(EnvironmentUiModel.Tone.OK, reachable.networkTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_WIRELESS_SETTINGS, reachable.networkAction());
    }

    @Test
    public void healthyUngrantedShowsBasicSummaryAndMarksPrivilegedItemsForGrant() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
        EnvironmentUiModel.Evaluation eval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, policy, false, false, false);
        assertEquals(0, eval.anomalyCount());
        assertEquals(0, eval.advisoryCount());
        assertEquals(5, eval.totalItems());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, eval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_BASIC, eval.summaryKind());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, eval.keepAliveTone());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.UNGRANTED_DOZE_OK, eval.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_BATTERY_SETTINGS, eval.keepAliveAction());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, eval.deepDozeTone());
        assertEquals(EnvironmentUiModel.DeepDozeDetail.REQUIRES_ACCESS, eval.deepDozeDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_SETTINGS_TAB, eval.deepDozeAction());
        assertFalse(eval.hasActionableAnomalies());
    }

    @Test
    public void unknownKeepAliveNeverClaimsHealthyFullEvenWhenDeepDozeIsOk() {
        DeviceIdleParser.DeepDozeInfo normalDoze = new DeviceIdleParser.DeepDozeInfo(
                1_800_000L, 240_000L, 30_000L, 1_800_000L);
        SystemPushPolicy unknownKeepAlive = SystemPushPolicy.evaluate(
                Boolean.TRUE, null, Boolean.TRUE, null, normalDoze);

        EnvironmentUiModel.Evaluation idleEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, unknownKeepAlive, true, false, false);
        assertEquals(0, idleEval.anomalyCount());
        assertEquals(0, idleEval.advisoryCount());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, idleEval.keepAliveTone());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.UNKNOWN, idleEval.keepAliveDetail());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, idleEval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.INCOMPLETE, idleEval.summaryKind());

        EnvironmentUiModel.Evaluation busyEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, unknownKeepAlive, true, false, true);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.CHECKING, busyEval.keepAliveDetail());
        assertEquals(EnvironmentUiModel.BadgeState.CHECKING, busyEval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.CHECKING, busyEval.summaryKind());
    }

    @Test
    public void nullAutoSyncDistinguishesCheckingFromIdleUnknown() {
        SystemPushPolicy nullSync = SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, null);
        EnvironmentUiModel.Evaluation busyEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, nullSync, false, false, true);
        assertEquals(EnvironmentUiModel.AutoSyncDetail.CHECKING, busyEval.autoSyncDetail());
        assertEquals(EnvironmentUiModel.BadgeState.CHECKING, busyEval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.CHECKING, busyEval.summaryKind());

        EnvironmentUiModel.Evaluation idleEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, nullSync, false, false, false);
        assertEquals(EnvironmentUiModel.AutoSyncDetail.UNKNOWN, idleEval.autoSyncDetail());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, idleEval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.INCOMPLETE, idleEval.summaryKind());
    }

    @Test
    public void freezerOnlyAndShortenedDeepDozeProduceCalmAdvisoryWithoutRedAttention() {
        GreezerParser.Report freezes = new GreezerParser.Report(5, 120_000L, true);
        GreezerParser.Report zeroFreezes = new GreezerParser.Report(0, null, false);
        DeviceIdleParser.DeepDozeInfo normalDoze = new DeviceIdleParser.DeepDozeInfo(
                1_800_000L, 240_000L, 30_000L, 1_800_000L);
        DeviceIdleParser.DeepDozeInfo shortDoze = new DeviceIdleParser.DeepDozeInfo(
                15_000L, 15_000L, 5_000L, 15_000L);

        EnvironmentUiModel.Evaluation freezerOnly = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE,
                SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, freezes, normalDoze),
                true, false, false);
        assertEquals(0, freezerOnly.anomalyCount());
        assertEquals(1, freezerOnly.advisoryCount());
        assertFalse(freezerOnly.hasActionableAnomalies());
        assertEquals(EnvironmentUiModel.Tone.ADVISORY, freezerOnly.keepAliveTone());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.FREEZER_ONLY, freezerOnly.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.SHOW_GMS_FREEZER_DIALOG, freezerOnly.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.ADVISORY, freezerOnly.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.ADVISORY, freezerOnly.summaryKind());

        EnvironmentUiModel.Evaluation dozeOnly = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE,
                SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, zeroFreezes, shortDoze),
                true, false, false);
        assertEquals(0, dozeOnly.anomalyCount());
        assertEquals(1, dozeOnly.advisoryCount());
        assertEquals(EnvironmentUiModel.Tone.ADVISORY, dozeOnly.deepDozeTone());
        assertEquals(EnvironmentUiModel.DeepDozeDetail.SHORTENED, dozeOnly.deepDozeDetail());
        assertEquals(EnvironmentUiModel.ActionKind.SHOW_DEEP_DOZE_DIALOG, dozeOnly.deepDozeAction());
        assertEquals(EnvironmentUiModel.BadgeState.ADVISORY, dozeOnly.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.ADVISORY, dozeOnly.summaryKind());

        EnvironmentUiModel.Evaluation both = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE,
                SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, freezes, shortDoze),
                true, false, false);
        assertEquals(0, both.anomalyCount());
        assertEquals(2, both.advisoryCount());
        assertEquals(EnvironmentUiModel.BadgeState.ADVISORY, both.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.ADVISORY, both.summaryKind());
    }

    @Test
    public void incompleteCheckCombinedWithAdvisoryUsesIncompleteAdvisorySummary() {
        GreezerParser.Report freezes = new GreezerParser.Report(3, 60_000L, false);
        DeviceIdleParser.DeepDozeInfo shortDoze = new DeviceIdleParser.DeepDozeInfo(
                15_000L, 15_000L, 5_000L, 15_000L);

        EnvironmentUiModel.Evaluation unavailableNet = EnvironmentUiModel.evaluate(
                NetworkProbe.State.UNAVAILABLE,
                SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, null, shortDoze),
                true, false, false);
        assertEquals(0, unavailableNet.anomalyCount());
        assertEquals(1, unavailableNet.advisoryCount());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, unavailableNet.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.INCOMPLETE_ADVISORY, unavailableNet.summaryKind());

        EnvironmentUiModel.Evaluation unknownDozeWithFreezes = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE,
                SystemPushPolicy.evaluate(Boolean.TRUE, null, Boolean.TRUE, freezes, shortDoze),
                true, false, false);
        assertEquals(0, unknownDozeWithFreezes.anomalyCount());
        assertEquals(2, unknownDozeWithFreezes.advisoryCount());
        assertEquals(EnvironmentUiModel.Tone.ADVISORY, unknownDozeWithFreezes.keepAliveTone());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.UNKNOWN_DOZE_AND_FREEZER, unknownDozeWithFreezes.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_BATTERY_SETTINGS, unknownDozeWithFreezes.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, unknownDozeWithFreezes.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.INCOMPLETE_ADVISORY, unknownDozeWithFreezes.summaryKind());
    }

    @Test
    public void deepDozeActionRoutesToSettingsTabWhenUngrantedAndDialogWhenGranted() {
        DeviceIdleParser.DeepDozeInfo normalDoze = new DeviceIdleParser.DeepDozeInfo(
                1_800_000L, 240_000L, 30_000L, 1_800_000L);
        DeviceIdleParser.DeepDozeInfo shortDoze = new DeviceIdleParser.DeepDozeInfo(
                15_000L, 15_000L, 5_000L, 15_000L);

        assertEquals(EnvironmentUiModel.ActionKind.OPEN_SETTINGS_TAB,
                EnvironmentUiModel.evaluate(
                        NetworkProbe.State.REACHABLE,
                        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, null, shortDoze),
                        false, false, false).deepDozeAction());
        assertEquals(EnvironmentUiModel.ActionKind.SHOW_DEEP_DOZE_DIALOG,
                EnvironmentUiModel.evaluate(
                        NetworkProbe.State.REACHABLE,
                        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, null, normalDoze),
                        true, false, false).deepDozeAction());
        assertEquals(EnvironmentUiModel.ActionKind.SHOW_DEEP_DOZE_DIALOG,
                EnvironmentUiModel.evaluate(
                        NetworkProbe.State.REACHABLE,
                        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, null, shortDoze),
                        true, false, false).deepDozeAction());
        assertEquals(EnvironmentUiModel.ActionKind.SHOW_DEEP_DOZE_DIALOG,
                EnvironmentUiModel.evaluate(
                        NetworkProbe.State.REACHABLE,
                        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, null, null),
                        true, false, false).deepDozeAction());
    }

    @Test
    public void ungrantedStripsPrivilegedAnomaliesWhilePreservingUnprivilegedDozeAnomaly() {
        GreezerParser.Report freezes = new GreezerParser.Report(4, 120_000L, true);
        DeviceIdleParser.DeepDozeInfo shortDoze = new DeviceIdleParser.DeepDozeInfo(
                15_000L, 15_000L, 10_000L, 20_000L);
        SystemPushPolicy raw = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, freezes, shortDoze);
        EnvironmentUiModel.Evaluation ungranted = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, raw, false, false, false);
        assertEquals(1, ungranted.anomalyCount());
        assertEquals(0, ungranted.advisoryCount());
        assertEquals(EnvironmentUiModel.Tone.ANOMALY, ungranted.keepAliveTone());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.DOZE_ONLY, ungranted.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_BATTERY_SETTINGS, ungranted.keepAliveAction());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, ungranted.deepDozeTone());
        assertEquals(EnvironmentUiModel.DeepDozeDetail.REQUIRES_ACCESS, ungranted.deepDozeDetail());
        assertTrue(ungranted.hasActionableAnomalies());

        EnvironmentUiModel.Evaluation granted = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, raw, true, false, false);
        assertEquals(1, granted.anomalyCount());
        assertEquals(1, granted.advisoryCount());
        assertEquals(EnvironmentUiModel.BadgeState.ATTENTION, granted.badgeState());
        assertEquals(EnvironmentUiModel.Tone.ANOMALY, granted.keepAliveTone());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.DOZE_AND_FREEZER, granted.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_BATTERY_SETTINGS, granted.keepAliveAction());
        assertEquals(EnvironmentUiModel.Tone.ADVISORY, granted.deepDozeTone());
        assertEquals(EnvironmentUiModel.DeepDozeDetail.SHORTENED, granted.deepDozeDetail());
    }

    @Test
    public void grantedHealthyDistinguishesFullFreezerVsDozeOnlyAndDiagnosticsBusy() {
        GreezerParser.Report zeroFreezes = new GreezerParser.Report(0, null, false);
        DeviceIdleParser.DeepDozeInfo normalDoze = new DeviceIdleParser.DeepDozeInfo(
                1_800_000L, 240_000L, 30_000L, 1_800_000L);
        SystemPushPolicy fullHealthy = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, zeroFreezes, normalDoze);
        EnvironmentUiModel.Evaluation fullEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, fullHealthy, true, false, false);
        assertEquals(0, fullEval.anomalyCount());
        assertEquals(0, fullEval.advisoryCount());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, fullEval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_FULL, fullEval.summaryKind());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.OK_FULL, fullEval.keepAliveDetail());
        assertEquals(EnvironmentUiModel.DeepDozeDetail.OK, fullEval.deepDozeDetail());

        SystemPushPolicy pixelLike = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, null, null);
        EnvironmentUiModel.Evaluation busyEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, pixelLike, true, false, true);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.OK_DOZE, busyEval.keepAliveDetail());
        assertEquals(EnvironmentUiModel.DeepDozeDetail.CHECKING, busyEval.deepDozeDetail());
        assertEquals(EnvironmentUiModel.BadgeState.CHECKING, busyEval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.CHECKING, busyEval.summaryKind());

        EnvironmentUiModel.Evaluation idleEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, pixelLike, true, false, false);
        assertEquals(EnvironmentUiModel.DeepDozeDetail.UNKNOWN, idleEval.deepDozeDetail());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, idleEval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.INCOMPLETE, idleEval.summaryKind());

        SystemPushPolicy pixelWithDoze = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, null, normalDoze);
        EnvironmentUiModel.Evaluation pixelHealthy = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, pixelWithDoze, true, false, false);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.OK_DOZE, pixelHealthy.keepAliveDetail());
        assertEquals(EnvironmentUiModel.DeepDozeDetail.OK, pixelHealthy.deepDozeDetail());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, pixelHealthy.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_FULL, pixelHealthy.summaryKind());
    }

    @Test
    public void disabledGmsHidesKeepAliveRowReducesTotalItemsAndCountsOnlyActionableAnomalies() {
        DeviceIdleParser.DeepDozeInfo shortDoze = new DeviceIdleParser.DeepDozeInfo(
                30_000L, 30_000L, 30_000L, 30_000L);
        SystemPushPolicy disabledGmsSyncOff = SystemPushPolicy.evaluate(
                Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, null, shortDoze);
        EnvironmentUiModel.Evaluation eval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.OFFLINE, disabledGmsSyncOff, true, false, false);
        assertEquals(4, eval.totalItems());
        assertEquals(3, eval.anomalyCount());
        assertEquals(1, eval.advisoryCount());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HIDDEN, eval.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.NONE, eval.keepAliveAction());
        assertEquals(EnvironmentUiModel.GmsDetail.MISSING, eval.gmsDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_APP_SETTINGS, eval.gmsAction());
        assertEquals(EnvironmentUiModel.AutoSyncDetail.DISABLED, eval.autoSyncDetail());
        assertEquals(EnvironmentUiModel.DeepDozeDetail.SHORTENED, eval.deepDozeDetail());
        assertEquals(EnvironmentUiModel.Tone.ADVISORY, eval.deepDozeTone());
        assertTrue(eval.hasActionableAnomalies());

        SystemPushPolicy disabledGmsSyncOn = SystemPushPolicy.evaluate(
                Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, null, null);
        EnvironmentUiModel.Evaluation syncOn = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, disabledGmsSyncOn, true, false, false);
        assertEquals(4, syncOn.totalItems());
        assertEquals(1, syncOn.anomalyCount());
        assertEquals(0, syncOn.advisoryCount());
        assertTrue(syncOn.hasActionableAnomalies());
    }

    @Test
    public void hyperOsUnifiedKeepAliveRowCoversListedUnlistedUnavailableDozeAndDisabledGms() {
        GreezerParser.Report zeroFreezes = new GreezerParser.Report(0, null, false);
        GreezerParser.Report activeFreezes = new GreezerParser.Report(3, 60_000L, true);
        DeviceIdleParser.DeepDozeInfo normalDoze = new DeviceIdleParser.DeepDozeInfo(
                1_800_000L, 240_000L, 30_000L, 1_800_000L);
        SystemPushPolicy healthyGms = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, zeroFreezes, normalDoze);
        SystemPushPolicy pixelLikeGms = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, null, normalDoze);
        SystemPushPolicy advisoryGms = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, activeFreezes, normalDoze);

        // Non-HyperOS ignores gmsUnrestrictedListed completely and stays 5 items with non-HyperOS details.
        EnvironmentUiModel.Evaluation nonHyperOs = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, healthyGms, true, false, false, false, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.OK_FULL, nonHyperOs.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.OK, nonHyperOs.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_BATTERY_SETTINGS, nonHyperOs.keepAliveAction());
        assertFalse(nonHyperOs.needsGmsGuardAttention());
        assertEquals(5, nonHyperOs.totalItems());
        assertEquals(0, nonHyperOs.anomalyCount());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, nonHyperOs.badgeState());

        // HyperOS + GMS disabled hides unified keep-alive row (4 items) and clears Settings badge attention.
        SystemPushPolicy disabledGms = SystemPushPolicy.evaluate(
                Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, null, normalDoze);
        EnvironmentUiModel.Evaluation disabledEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, disabledGms, true, false, false, true, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HIDDEN, disabledEval.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, disabledEval.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.NONE, disabledEval.keepAliveAction());
        assertFalse(disabledEval.needsGmsGuardAttention());
        assertEquals(4, disabledEval.totalItems());
        assertEquals(1, disabledEval.anomalyCount());

        // HyperOS + GMS availability unresolved must never raise a premature red anomaly.
        SystemPushPolicy pendingGms = SystemPushPolicy.evaluate(null, null, Boolean.TRUE);
        EnvironmentUiModel.Evaluation pendingBusy = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, pendingGms, false, false, true, true, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.CHECKING, pendingBusy.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, pendingBusy.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, pendingBusy.keepAliveAction());
        assertFalse(pendingBusy.needsGmsGuardAttention());
        assertEquals(5, pendingBusy.totalItems());
        assertEquals(0, pendingBusy.anomalyCount());
        assertEquals(EnvironmentUiModel.BadgeState.CHECKING, pendingBusy.badgeState());

        EnvironmentUiModel.Evaluation pendingIdleUnreadable = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, pendingGms, false, false, false, true, null);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.UNKNOWN, pendingIdleUnreadable.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, pendingIdleUnreadable.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_BATTERY_SETTINGS, pendingIdleUnreadable.keepAliveAction());
        assertFalse(pendingIdleUnreadable.needsGmsGuardAttention());
        assertEquals(0, pendingIdleUnreadable.anomalyCount());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, pendingIdleUnreadable.badgeState());

        // HyperOS + GMS enabled + Listed -> OK, 5 items, routes to Settings guard card (ungranted routes to Settings top).
        EnvironmentUiModel.Evaluation listedFull = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, healthyGms, true, false, false, true, Boolean.TRUE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_OK_FULL, listedFull.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.OK, listedFull.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, listedFull.keepAliveAction());
        assertFalse(listedFull.needsGmsGuardAttention());
        assertEquals(5, listedFull.totalItems());
        assertEquals(0, listedFull.anomalyCount());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, listedFull.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_FULL, listedFull.summaryKind());

        EnvironmentUiModel.Evaluation listedNoFreezerData = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, pixelLikeGms, true, false, false, true, Boolean.TRUE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_OK_LISTED, listedNoFreezerData.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.OK, listedNoFreezerData.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, listedNoFreezerData.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, listedNoFreezerData.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_FULL, listedNoFreezerData.summaryKind());

        EnvironmentUiModel.Evaluation listedBasic = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, healthyGms, false, false, false, true, Boolean.TRUE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNGRANTED_LISTED, listedBasic.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, listedBasic.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_SETTINGS_TAB, listedBasic.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, listedBasic.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_BASIC, listedBasic.summaryKind());

        EnvironmentUiModel.Evaluation listedWithFreezes = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, advisoryGms, true, false, false, true, Boolean.TRUE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_LISTED_AND_FREEZER,
                listedWithFreezes.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.ADVISORY, listedWithFreezes.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.SHOW_GMS_FREEZER_DIALOG, listedWithFreezes.keepAliveAction());
        assertFalse(listedWithFreezes.needsGmsGuardAttention());
        assertEquals(0, listedWithFreezes.anomalyCount());
        assertEquals(1, listedWithFreezes.advisoryCount());
        assertEquals(EnvironmentUiModel.BadgeState.ADVISORY, listedWithFreezes.badgeState());

        // HyperOS + GMS enabled + Unlisted -> ANOMALY (+1), ATTENTION badge, Settings badge attention, routes to Settings guard card.
        EnvironmentUiModel.Evaluation unlisted = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, healthyGms, true, false, false, true, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNLISTED, unlisted.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.ANOMALY, unlisted.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, unlisted.keepAliveAction());
        assertTrue(unlisted.needsGmsGuardAttention());
        assertEquals(5, unlisted.totalItems());
        assertEquals(1, unlisted.anomalyCount());
        assertTrue(unlisted.hasActionableAnomalies());
        assertEquals(EnvironmentUiModel.BadgeState.ATTENTION, unlisted.badgeState());

        // Unlisted + 24h freezes combines both signals in the same anomaly row (still 1 anomaly, 0 advisory).
        EnvironmentUiModel.Evaluation unlistedWithFreezes = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, advisoryGms, true, false, false, true, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNLISTED_AND_FREEZER,
                unlistedWithFreezes.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.ANOMALY, unlistedWithFreezes.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, unlistedWithFreezes.keepAliveAction());
        assertTrue(unlistedWithFreezes.needsGmsGuardAttention());
        assertEquals(1, unlistedWithFreezes.anomalyCount());
        assertEquals(0, unlistedWithFreezes.advisoryCount());

        // Unlisted + unknown Doze still surfaces actionable unlisted anomaly.
        SystemPushPolicy unknownDozeFreezes = SystemPushPolicy.evaluate(
                Boolean.TRUE, null, Boolean.TRUE, activeFreezes, normalDoze);
        EnvironmentUiModel.Evaluation unlistedUnknownDoze = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, unknownDozeFreezes, true, false, false, true, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNLISTED_AND_FREEZER,
                unlistedUnknownDoze.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, unlistedUnknownDoze.keepAliveAction());
        assertTrue(unlistedUnknownDoze.needsGmsGuardAttention());

        // Dual Doze anomaly + Unlisted routes to standard battery-optimization settings while preserving Settings badge attention.
        SystemPushPolicy dozeRestricted = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, zeroFreezes, normalDoze);
        EnvironmentUiModel.Evaluation dozeAndUnlisted = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, dozeRestricted, true, false, false, true, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_DOZE_AND_UNLISTED,
                dozeAndUnlisted.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.ANOMALY, dozeAndUnlisted.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_DOZE_SETTINGS, dozeAndUnlisted.keepAliveAction());
        assertTrue(dozeAndUnlisted.needsGmsGuardAttention());
        assertEquals(1, dozeAndUnlisted.anomalyCount());

        SystemPushPolicy dozeRestrictedFreezes = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, activeFreezes, normalDoze);
        EnvironmentUiModel.Evaluation dozeUnlistedFreezes = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, dozeRestrictedFreezes, true, false, false, true, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_DOZE_UNLISTED_AND_FREEZER,
                dozeUnlistedFreezes.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_DOZE_SETTINGS, dozeUnlistedFreezes.keepAliveAction());
        assertTrue(dozeUnlistedFreezes.needsGmsGuardAttention());

        // Doze anomaly when already listed preserves listed confirmation and routes to standard battery-optimization settings.
        EnvironmentUiModel.Evaluation dozeListed = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, dozeRestricted, true, false, false, true, Boolean.TRUE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_DOZE_LISTED, dozeListed.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_DOZE_SETTINGS, dozeListed.keepAliveAction());
        assertFalse(dozeListed.needsGmsGuardAttention());

        EnvironmentUiModel.Evaluation dozeListedFreezes = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, dozeRestrictedFreezes, true, false, false, true, Boolean.TRUE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_DOZE_LISTED_AND_FREEZER,
                dozeListedFreezes.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_DOZE_SETTINGS, dozeListedFreezes.keepAliveAction());
        assertFalse(dozeListedFreezes.needsGmsGuardAttention());

        // Doze anomaly when list is unreadable falls back to DOZE_AND_FREEZER + battery settings.
        EnvironmentUiModel.Evaluation dozeUnavailable = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, dozeRestrictedFreezes, true, false, false, true, null);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.DOZE_AND_FREEZER, dozeUnavailable.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_BATTERY_SETTINGS, dozeUnavailable.keepAliveAction());
        assertFalse(dozeUnavailable.needsGmsGuardAttention());

        // HyperOS + list unavailable (null) -> never traps card in INCOMPLETE and keeps battery settings reachable when granted.
        EnvironmentUiModel.Evaluation unavailableFull = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, healthyGms, true, false, false, true, null);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_OK_UNAVAILABLE_FULL,
                unavailableFull.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.OK, unavailableFull.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_BATTERY_SETTINGS, unavailableFull.keepAliveAction());
        assertFalse(unavailableFull.needsGmsGuardAttention());
        assertEquals(5, unavailableFull.totalItems());
        assertEquals(0, unavailableFull.anomalyCount());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, unavailableFull.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_FULL, unavailableFull.summaryKind());

        EnvironmentUiModel.Evaluation unavailableDozeOnly = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, pixelLikeGms, true, false, false, true, null);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_OK_UNAVAILABLE_DOZE,
                unavailableDozeOnly.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.OK, unavailableDozeOnly.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_BATTERY_SETTINGS, unavailableDozeOnly.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, unavailableDozeOnly.badgeState());

        EnvironmentUiModel.Evaluation unavailableUngranted = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, healthyGms, false, false, false, true, null);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNGRANTED_UNAVAILABLE,
                unavailableUngranted.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, unavailableUngranted.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_SETTINGS_TAB, unavailableUngranted.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, unavailableUngranted.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_BASIC, unavailableUngranted.summaryKind());

        EnvironmentUiModel.Evaluation unavailableAdvisory = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, advisoryGms, true, false, false, true, null);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNAVAILABLE_AND_FREEZER,
                unavailableAdvisory.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.ADVISORY, unavailableAdvisory.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.SHOW_GMS_FREEZER_DIALOG, unavailableAdvisory.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.ADVISORY, unavailableAdvisory.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.ADVISORY, unavailableAdvisory.summaryKind());

        // HyperOS + unknown Doze: listed routes to guard/dialog, unavailable retains battery settings fallback.
        EnvironmentUiModel.Evaluation unknownDozeListedFreezes = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, unknownDozeFreezes, true, false, false, true, Boolean.TRUE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNKNOWN_DOZE_LISTED_FREEZER,
                unknownDozeListedFreezes.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.ADVISORY, unknownDozeListedFreezes.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.SHOW_GMS_FREEZER_DIALOG, unknownDozeListedFreezes.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, unknownDozeListedFreezes.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.INCOMPLETE_ADVISORY, unknownDozeListedFreezes.summaryKind());

        EnvironmentUiModel.Evaluation unknownDozeUnavailableFreezes = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, unknownDozeFreezes, true, false, false, true, null);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNKNOWN_DOZE_UNAVAILABLE_FREEZER,
                unknownDozeUnavailableFreezes.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.ADVISORY, unknownDozeUnavailableFreezes.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.SHOW_GMS_FREEZER_DIALOG,
                unknownDozeUnavailableFreezes.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, unknownDozeUnavailableFreezes.badgeState());

        SystemPushPolicy unknownDozeZeroFreezes = SystemPushPolicy.evaluate(
                Boolean.TRUE, null, Boolean.TRUE, zeroFreezes, normalDoze);
        EnvironmentUiModel.Evaluation unknownDozeListedIdle = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, unknownDozeZeroFreezes, true, false, false, true, Boolean.TRUE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNKNOWN_DOZE_LISTED,
                unknownDozeListedIdle.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, unknownDozeListedIdle.keepAliveTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, unknownDozeListedIdle.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, unknownDozeListedIdle.badgeState());

        EnvironmentUiModel.Evaluation unknownDozeListedBusy = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, unknownDozeZeroFreezes, true, false, true, true, Boolean.TRUE);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.CHECKING, unknownDozeListedBusy.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, unknownDozeListedBusy.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.CHECKING, unknownDozeListedBusy.badgeState());

        EnvironmentUiModel.Evaluation unknownDozeUnavailableIdle = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, unknownDozeZeroFreezes, true, false, false, true, null);
        assertEquals(EnvironmentUiModel.KeepAliveDetail.UNKNOWN, unknownDozeUnavailableIdle.keepAliveDetail());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_BATTERY_SETTINGS,
                unknownDozeUnavailableIdle.keepAliveAction());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, unknownDozeUnavailableIdle.badgeState());
    }

    @Test
    public void stabilityMetricsStackOnlyOnNarrowLargeFontScreens() {
        assertFalse(MainActivity.shouldStackStabilityMetrics(411, 1.0f));
        assertFalse(MainActivity.shouldStackStabilityMetrics(411, 1.3f));
        assertFalse(MainActivity.shouldStackStabilityMetrics(360, 1.15f));
        assertFalse(MainActivity.shouldStackStabilityMetrics(320, 1.0f));
        assertTrue(MainActivity.shouldStackStabilityMetrics(320, 1.3f));
        assertTrue(MainActivity.shouldStackStabilityMetrics(280, 1.0f));
    }
}

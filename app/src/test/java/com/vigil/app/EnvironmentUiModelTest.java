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
    public void hyperOsUnrestrictedListEvaluatesListedUnlistedUnavailableAndDisabledGms() {
        GreezerParser.Report zeroFreezes = new GreezerParser.Report(0, null, false);
        GreezerParser.Report activeFreezes = new GreezerParser.Report(3, 60_000L, true);
        DeviceIdleParser.DeepDozeInfo normalDoze = new DeviceIdleParser.DeepDozeInfo(
                1_800_000L, 240_000L, 30_000L, 1_800_000L);
        SystemPushPolicy healthyGms = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, zeroFreezes, normalDoze);

        // Non-HyperOS ignores gmsUnrestrictedListed completely and stays 5 items.
        EnvironmentUiModel.Evaluation nonHyperOs = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, healthyGms, true, false, false, false, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.UnrestrictedListDetail.HIDDEN, nonHyperOs.unrestrictedListDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, nonHyperOs.unrestrictedListTone());
        assertEquals(EnvironmentUiModel.ActionKind.NONE, nonHyperOs.unrestrictedListAction());
        assertEquals(5, nonHyperOs.totalItems());
        assertEquals(0, nonHyperOs.anomalyCount());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, nonHyperOs.badgeState());

        // HyperOS + GMS disabled hides both keep-alive and unrestricted list rows (4 items).
        SystemPushPolicy disabledGms = SystemPushPolicy.evaluate(
                Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, null, normalDoze);
        EnvironmentUiModel.Evaluation disabledEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, disabledGms, true, false, false, true, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.UnrestrictedListDetail.HIDDEN, disabledEval.unrestrictedListDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, disabledEval.unrestrictedListTone());
        assertEquals(EnvironmentUiModel.ActionKind.NONE, disabledEval.unrestrictedListAction());
        assertEquals(4, disabledEval.totalItems());
        assertEquals(1, disabledEval.anomalyCount());

        // HyperOS + GMS availability unresolved must never raise a premature red anomaly.
        SystemPushPolicy pendingGms = SystemPushPolicy.evaluate(null, null, Boolean.TRUE);
        EnvironmentUiModel.Evaluation pendingBusy = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, pendingGms, false, false, true, true, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.UnrestrictedListDetail.CHECKING, pendingBusy.unrestrictedListDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, pendingBusy.unrestrictedListTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, pendingBusy.unrestrictedListAction());
        assertEquals(6, pendingBusy.totalItems());
        assertEquals(0, pendingBusy.anomalyCount());
        assertEquals(EnvironmentUiModel.BadgeState.CHECKING, pendingBusy.badgeState());

        EnvironmentUiModel.Evaluation pendingIdle = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, pendingGms, false, false, false, true, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.UnrestrictedListDetail.UNKNOWN, pendingIdle.unrestrictedListDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, pendingIdle.unrestrictedListTone());
        assertEquals(0, pendingIdle.anomalyCount());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, pendingIdle.badgeState());

        // HyperOS + GMS enabled + Listed -> OK, 6 items, healthy.
        EnvironmentUiModel.Evaluation listedFull = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, healthyGms, true, false, false, true, Boolean.TRUE);
        assertEquals(EnvironmentUiModel.UnrestrictedListDetail.LISTED, listedFull.unrestrictedListDetail());
        assertEquals(EnvironmentUiModel.Tone.OK, listedFull.unrestrictedListTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, listedFull.unrestrictedListAction());
        assertEquals(6, listedFull.totalItems());
        assertEquals(0, listedFull.anomalyCount());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, listedFull.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_FULL, listedFull.summaryKind());

        EnvironmentUiModel.Evaluation listedBasic = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, healthyGms, false, false, false, true, Boolean.TRUE);
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, listedBasic.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_BASIC, listedBasic.summaryKind());

        // HyperOS + GMS enabled + Unlisted -> ANOMALY (+1), ATTENTION badge, actionable.
        EnvironmentUiModel.Evaluation unlisted = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, healthyGms, true, false, false, true, Boolean.FALSE);
        assertEquals(EnvironmentUiModel.UnrestrictedListDetail.UNLISTED, unlisted.unrestrictedListDetail());
        assertEquals(EnvironmentUiModel.Tone.ANOMALY, unlisted.unrestrictedListTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, unlisted.unrestrictedListAction());
        assertEquals(6, unlisted.totalItems());
        assertEquals(1, unlisted.anomalyCount());
        assertTrue(unlisted.hasActionableAnomalies());
        assertEquals(EnvironmentUiModel.BadgeState.ATTENTION, unlisted.badgeState());

        // HyperOS + GMS enabled + list unavailable (null) -> NEUTRAL row without permanently trapping card in INCOMPLETE.
        EnvironmentUiModel.Evaluation unavailable = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, healthyGms, true, false, false, true, null);
        assertEquals(EnvironmentUiModel.UnrestrictedListDetail.UNAVAILABLE, unavailable.unrestrictedListDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, unavailable.unrestrictedListTone());
        assertEquals(EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS, unavailable.unrestrictedListAction());
        assertEquals(6, unavailable.totalItems());
        assertEquals(0, unavailable.anomalyCount());
        assertFalse(unavailable.hasActionableAnomalies());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, unavailable.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_FULL, unavailable.summaryKind());

        SystemPushPolicy advisoryGms = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, activeFreezes, normalDoze);
        EnvironmentUiModel.Evaluation unavailableAdvisory = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, advisoryGms, true, false, false, true, null);
        assertEquals(EnvironmentUiModel.BadgeState.ADVISORY, unavailableAdvisory.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.ADVISORY, unavailableAdvisory.summaryKind());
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

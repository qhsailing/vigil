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
        assertEquals(5, busyEval.totalItems());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, busyEval.networkTone());
        assertEquals(EnvironmentUiModel.NetworkDetail.CHECKING, busyEval.networkDetail());
        assertEquals(EnvironmentUiModel.BadgeState.CHECKING, busyEval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.CHECKING, busyEval.summaryKind());
        assertFalse(busyEval.showSyncAction(false));
        assertTrue(busyEval.showSyncAction(true));

        EnvironmentUiModel.Evaluation idleEval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.NOT_CHECKED, policy, false, false, false);
        assertEquals(0, idleEval.anomalyCount());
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
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, eval.networkTone());
        assertEquals(EnvironmentUiModel.NetworkDetail.UNAVAILABLE, eval.networkDetail());
        assertEquals(EnvironmentUiModel.BadgeState.INCOMPLETE, eval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.INCOMPLETE, eval.summaryKind());
    }

    @Test
    public void healthyUngrantedShowsBasicSummaryAndMarksPrivilegedItemsForGrant() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
        EnvironmentUiModel.Evaluation eval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, policy, false, false, false);
        assertEquals(0, eval.anomalyCount());
        assertEquals(5, eval.totalItems());
        assertEquals(EnvironmentUiModel.BadgeState.HEALTHY, eval.badgeState());
        assertEquals(EnvironmentUiModel.SummaryKind.HEALTHY_BASIC, eval.summaryKind());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, eval.keepAliveTone());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.UNGRANTED_DOZE_OK, eval.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, eval.deepDozeTone());
        assertEquals(EnvironmentUiModel.DeepDozeDetail.REQUIRES_ACCESS, eval.deepDozeDetail());
        assertFalse(eval.showSyncAction(false));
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
    public void ungrantedStripsPrivilegedAnomaliesWhilePreservingUnprivilegedDozeAnomaly() {
        GreezerParser.Report freezes = new GreezerParser.Report(4, 120_000L, true);
        DeviceIdleParser.DeepDozeInfo shortDoze = new DeviceIdleParser.DeepDozeInfo(
                15_000L, 15_000L, 10_000L, 20_000L);
        SystemPushPolicy raw = SystemPushPolicy.evaluate(
                Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, freezes, shortDoze);
        EnvironmentUiModel.Evaluation ungranted = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, raw, false, false, false);
        assertEquals(1, ungranted.anomalyCount());
        assertEquals(EnvironmentUiModel.Tone.ANOMALY, ungranted.keepAliveTone());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.DOZE_ONLY, ungranted.keepAliveDetail());
        assertEquals(EnvironmentUiModel.Tone.NEUTRAL, ungranted.deepDozeTone());
        assertEquals(EnvironmentUiModel.DeepDozeDetail.REQUIRES_ACCESS, ungranted.deepDozeDetail());
        assertFalse(ungranted.showSyncAction(false));

        EnvironmentUiModel.Evaluation granted = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, raw, true, false, false);
        assertEquals(2, granted.anomalyCount());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.DOZE_AND_FREEZER, granted.keepAliveDetail());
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
    public void disabledGmsHidesKeepAliveRowReducesTotalItemsAndShowsSyncActionOnlyWhenNeeded() {
        DeviceIdleParser.DeepDozeInfo shortDoze = new DeviceIdleParser.DeepDozeInfo(
                30_000L, 30_000L, 30_000L, 30_000L);
        SystemPushPolicy disabledGmsSyncOff = SystemPushPolicy.evaluate(
                Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, null, shortDoze);
        EnvironmentUiModel.Evaluation eval = EnvironmentUiModel.evaluate(
                NetworkProbe.State.OFFLINE, disabledGmsSyncOff, true, false, false);
        assertEquals(4, eval.totalItems());
        assertEquals(4, eval.anomalyCount());
        assertEquals(EnvironmentUiModel.KeepAliveDetail.HIDDEN, eval.keepAliveDetail());
        assertEquals(EnvironmentUiModel.GmsDetail.MISSING, eval.gmsDetail());
        assertEquals(EnvironmentUiModel.AutoSyncDetail.DISABLED, eval.autoSyncDetail());
        assertEquals(EnvironmentUiModel.DeepDozeDetail.SHORTENED, eval.deepDozeDetail());
        assertTrue(eval.showSyncAction(false));

        SystemPushPolicy disabledGmsSyncOn = SystemPushPolicy.evaluate(
                Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, null, null);
        EnvironmentUiModel.Evaluation syncOn = EnvironmentUiModel.evaluate(
                NetworkProbe.State.REACHABLE, disabledGmsSyncOn, true, false, false);
        assertEquals(4, syncOn.totalItems());
        assertEquals(1, syncOn.anomalyCount());
        assertFalse(syncOn.showSyncAction(false));
        assertTrue(syncOn.showSyncAction(true));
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

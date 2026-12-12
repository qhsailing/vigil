package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class AppDetailEvidenceUiModelTest {

    @Test
    public void hidesWhenNonHyperOsUnauthorizedUnknownListOrStopped() {
        assertEquals(AppDetailEvidenceUiModel.Evaluation.HIDDEN,
                AppDetailEvidenceUiModel.evaluate(null));
        assertEquals(AppDetailEvidenceUiModel.Evaluation.HIDDEN,
                AppDetailEvidenceUiModel.evaluate(new AppDetailEvidenceUiModel.Input(
                        false, true, Boolean.FALSE, Boolean.FALSE, true, true, true, true)));
        assertEquals(AppDetailEvidenceUiModel.Evaluation.HIDDEN,
                AppDetailEvidenceUiModel.evaluate(new AppDetailEvidenceUiModel.Input(
                        true, false, Boolean.FALSE, Boolean.FALSE, true, true, true, true)));
        assertEquals(AppDetailEvidenceUiModel.Evaluation.HIDDEN,
                AppDetailEvidenceUiModel.evaluate(new AppDetailEvidenceUiModel.Input(
                        true, true, null, Boolean.FALSE, true, true, true, true)));
        assertEquals(AppDetailEvidenceUiModel.Evaluation.HIDDEN,
                AppDetailEvidenceUiModel.evaluate(new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.FALSE, Boolean.TRUE, true, true, true, true)));
        assertEquals(AppDetailEvidenceUiModel.Evaluation.HIDDEN,
                AppDetailEvidenceUiModel.evaluate(new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.TRUE, Boolean.TRUE, true, true, true, false)));
    }

    @Test
    public void scenarioAShowsOpenActionOnlyWhenListedAppIsStillFrozen() {
        AppDetailEvidenceUiModel.Evaluation staleFreeze = AppDetailEvidenceUiModel.evaluate(
                new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.TRUE, Boolean.FALSE, true, true, true, false));
        assertTrue(staleFreeze.visible());
        assertEquals(AppDetailEvidenceUiModel.Kind.LISTED_STILL_FROZEN, staleFreeze.kind());
        assertTrue(staleFreeze.showOpenAppAction());

        // Listed + not frozen must hide even if unacknowledged broadcast was logged (avoids false alarms).
        AppDetailEvidenceUiModel.Evaluation listedAliveWithUnacked = AppDetailEvidenceUiModel.evaluate(
                new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.TRUE, Boolean.FALSE, true, true, false, true));
        assertEquals(AppDetailEvidenceUiModel.Evaluation.HIDDEN, listedAliveWithUnacked);

        // Listed non-FCM unwatched app that is still frozen still surfaces Scenario A honestly.
        AppDetailEvidenceUiModel.Evaluation listedNonFcmFrozen = AppDetailEvidenceUiModel.evaluate(
                new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.TRUE, Boolean.FALSE, false, false, true, false));
        assertTrue(listedNonFcmFrozen.visible());
        assertEquals(AppDetailEvidenceUiModel.Kind.LISTED_STILL_FROZEN, listedNonFcmFrozen.kind());
        assertTrue(listedNonFcmFrozen.showOpenAppAction());
    }

    @Test
    public void scenarioBRequiresRecentUnacknowledgedFcmBroadcastAndStaysSilentForNormalFrozenApps() {
        AppDetailEvidenceUiModel.Evaluation both = AppDetailEvidenceUiModel.evaluate(
                new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.FALSE, Boolean.FALSE, true, true, true, true));
        assertTrue(both.visible());
        assertEquals(AppDetailEvidenceUiModel.Kind.UNLISTED_FROZEN_AND_FCM_UNACKED, both.kind());
        assertFalse(both.showOpenAppAction());

        // Normal HyperOS background freeze without unacknowledged FCM broadcast (e.g. Gmail) stays hidden.
        AppDetailEvidenceUiModel.Evaluation frozenOnly = AppDetailEvidenceUiModel.evaluate(
                new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.FALSE, Boolean.FALSE, true, true, true, false));
        assertEquals(AppDetailEvidenceUiModel.Evaluation.HIDDEN, frozenOnly);

        AppDetailEvidenceUiModel.Evaluation unackedOnly = AppDetailEvidenceUiModel.evaluate(
                new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.FALSE, Boolean.FALSE, true, false, false, true));
        assertTrue(unackedOnly.visible());
        assertEquals(AppDetailEvidenceUiModel.Kind.UNLISTED_FCM_UNACKED_ONLY, unackedOnly.kind());
        assertFalse(unackedOnly.showOpenAppAction());

        AppDetailEvidenceUiModel.Evaluation neither = AppDetailEvidenceUiModel.evaluate(
                new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.FALSE, Boolean.FALSE, true, true, false, false));
        assertEquals(AppDetailEvidenceUiModel.Evaluation.HIDDEN, neither);
    }

    @Test
    public void scenarioBHonorsWatchedAppPackageLevelFcmEvidenceAndHidesUnwatchedNonFcmApps() {
        // Non-FCM + unwatched utility app in "Show all apps" hides Scenario B.
        assertEquals(AppDetailEvidenceUiModel.Evaluation.HIDDEN,
                AppDetailEvidenceUiModel.evaluate(new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.FALSE, Boolean.FALSE, false, false, true, true)));

        // Watched app whose static FCM scan missed a component still surfaces package-level FCM evidence.
        AppDetailEvidenceUiModel.Evaluation watchedFrozenAndUnacked = AppDetailEvidenceUiModel.evaluate(
                new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.FALSE, Boolean.FALSE, false, true, true, true));
        assertTrue(watchedFrozenAndUnacked.visible());
        assertEquals(AppDetailEvidenceUiModel.Kind.UNLISTED_FROZEN_AND_FCM_UNACKED, watchedFrozenAndUnacked.kind());
        assertFalse(watchedFrozenAndUnacked.showOpenAppAction());

        AppDetailEvidenceUiModel.Evaluation watchedUnackedOnly = AppDetailEvidenceUiModel.evaluate(
                new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.FALSE, Boolean.FALSE, false, true, false, true));
        assertTrue(watchedUnackedOnly.visible());
        assertEquals(AppDetailEvidenceUiModel.Kind.UNLISTED_FCM_UNACKED_ONLY, watchedUnackedOnly.kind());
        assertFalse(watchedUnackedOnly.showOpenAppAction());

        // Watched non-FCM app with only a normal freeze and no unacknowledged broadcast stays hidden.
        assertEquals(AppDetailEvidenceUiModel.Evaluation.HIDDEN,
                AppDetailEvidenceUiModel.evaluate(new AppDetailEvidenceUiModel.Input(
                        true, true, Boolean.FALSE, Boolean.FALSE, false, true, true, false)));
    }

    @Test
    public void greezerFreezeExpiryHonorsGenerationTtlAndClockRollback() {
        GreezerParser.Report report = new GreezerParser.Report(
                1, 5_000L, false, java.util.Collections.singleton(10320));
        assertEquals(11_000L, AppDetailEvidenceUiModel.greezerFreezeExpiryElapsed(
                report, 1_000L, 4L, 4L, 10_000L, 10_999L));
        assertEquals(0L, AppDetailEvidenceUiModel.greezerFreezeExpiryElapsed(
                report, 1_000L, 4L, 4L, 10_000L, 11_000L));
        assertEquals(0L, AppDetailEvidenceUiModel.greezerFreezeExpiryElapsed(
                report, 1_000L, 4L, 5L, 10_000L, 2_000L));
        assertEquals(0L, AppDetailEvidenceUiModel.greezerFreezeExpiryElapsed(
                report, 1_000L, 4L, 4L, 10_000L, 999L));
        assertEquals(0L, AppDetailEvidenceUiModel.greezerFreezeExpiryElapsed(
                report, 0L, 4L, 4L, 10_000L, 2_000L));
        assertEquals(0L, AppDetailEvidenceUiModel.greezerFreezeExpiryElapsed(
                null, 1_000L, 4L, 4L, 10_000L, 2_000L));
    }

    @Test
    public void listBadgeStringResMapsEachKindAndStaysZeroWhenHidden() {
        assertEquals(0, AppDetailEvidenceUiModel.listBadgeStringRes(null));
        assertEquals(0, AppDetailEvidenceUiModel.listBadgeStringRes(AppDetailEvidenceUiModel.Kind.HIDDEN));
        assertEquals(R.string.badge_evidence_frozen,
                AppDetailEvidenceUiModel.listBadgeStringRes(AppDetailEvidenceUiModel.Kind.LISTED_STILL_FROZEN));
        assertEquals(R.string.badge_evidence_frozen_fcm_pending,
                AppDetailEvidenceUiModel.listBadgeStringRes(AppDetailEvidenceUiModel.Kind.UNLISTED_FROZEN_AND_FCM_UNACKED));
        assertEquals(R.string.badge_evidence_fcm_pending,
                AppDetailEvidenceUiModel.listBadgeStringRes(AppDetailEvidenceUiModel.Kind.UNLISTED_FCM_UNACKED_ONLY));
    }
}

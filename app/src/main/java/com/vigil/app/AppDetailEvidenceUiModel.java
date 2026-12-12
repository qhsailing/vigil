package com.vigil.app;

/** Pure UI evaluation for read-only DUMP-backed runtime evidence in the app details sheet. */
final class AppDetailEvidenceUiModel {
    enum Kind {
        HIDDEN,
        /** inSystemList == true, but process is still frozen in greezer until opened once. */
        LISTED_STILL_FROZEN,
        /** inSystemList == false, currently frozen AND recent FCM broadcast unacknowledged. */
        UNLISTED_FROZEN_AND_FCM_UNACKED,
        /** inSystemList == false, recent FCM broadcast unacknowledged (not currently frozen). */
        UNLISTED_FCM_UNACKED_ONLY
    }

    record Input(
            boolean hyperOsSupported,
            boolean diagnosticAccessReady,
            Boolean inSystemList,
            Boolean stopped,
            boolean declaresFcm,
            boolean watched,
            boolean currentlyFrozen,
            boolean fcmBroadcastUnacknowledged) { }

    record Evaluation(
            boolean visible,
            Kind kind,
            boolean showOpenAppAction) {
        static final Evaluation HIDDEN = new Evaluation(false, Kind.HIDDEN, false);
    }

    private AppDetailEvidenceUiModel() { }

    static Evaluation evaluate(Input in) {
        if (in == null
                || !in.hyperOsSupported()
                || !in.diagnosticAccessReady()
                || in.inSystemList() == null
                || Boolean.TRUE.equals(in.stopped())) {
            return Evaluation.HIDDEN;
        }
        if (Boolean.TRUE.equals(in.inSystemList())) {
            return in.currentlyFrozen()
                    ? new Evaluation(true, Kind.LISTED_STILL_FROZEN, true)
                    : Evaluation.HIDDEN;
        }
        if (!in.declaresFcm() && !in.watched()) {
            return Evaluation.HIDDEN;
        }
        if (!in.fcmBroadcastUnacknowledged()) {
            return Evaluation.HIDDEN;
        }
        return in.currentlyFrozen()
                ? new Evaluation(true, Kind.UNLISTED_FROZEN_AND_FCM_UNACKED, false)
                : new Evaluation(true, Kind.UNLISTED_FCM_UNACKED_ONLY, false);
    }

    static int listBadgeStringRes(Kind kind) {
        if (kind == null) return 0;
        switch (kind) {
            case LISTED_STILL_FROZEN:
                return R.string.badge_evidence_frozen;
            case UNLISTED_FROZEN_AND_FCM_UNACKED:
                return R.string.badge_evidence_frozen_fcm_pending;
            case UNLISTED_FCM_UNACKED_ONLY:
                return R.string.badge_evidence_fcm_pending;
            case HIDDEN:
            default:
                return 0;
        }
    }

    /** Returns the monotonic expiry timestamp of a greezer freeze snapshot, or 0 if stale/invalidated. */
    static long greezerFreezeExpiryElapsed(
            GreezerParser.Report report,
            long measuredElapsed,
            long snapshotGeneration,
            long currentCacheGeneration,
            long ttlMs,
            long nowElapsed) {
        if (report == null || measuredElapsed <= 0L || ttlMs <= 0L || nowElapsed < measuredElapsed) {
            return 0L;
        }
        if (snapshotGeneration >= 0L && snapshotGeneration != currentCacheGeneration) {
            return 0L;
        }
        long expiry = measuredElapsed > Long.MAX_VALUE - ttlMs
                ? Long.MAX_VALUE
                : measuredElapsed + ttlMs;
        return nowElapsed < expiry ? expiry : 0L;
    }
}

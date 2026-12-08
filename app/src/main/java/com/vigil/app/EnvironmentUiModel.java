package com.vigil.app;

/** Pure UI state evaluation for the unified Connection-tab Environment card. */
final class EnvironmentUiModel {
    enum Tone { OK, ANOMALY, NEUTRAL }
    enum BadgeState { HEALTHY, CHECKING, INCOMPLETE, ATTENTION }
    enum SummaryKind { CHECKING, INCOMPLETE, HEALTHY_BASIC, HEALTHY_FULL }

    enum NetworkDetail { REACHABLE, OFFLINE, UNREACHABLE, UNAVAILABLE, CHECKING, NOT_CHECKED }
    enum GmsDetail { ENABLED, MISSING, CHECKING, UNKNOWN }
    enum AutoSyncDetail { ENABLED, DISABLED, CHECKING, UNKNOWN }
    enum KeepAliveDetail {
        HIDDEN,
        OK_FULL,
        OK_DOZE,
        UNGRANTED_DOZE_OK,
        DOZE_ONLY,
        FREEZER_ONLY,
        DOZE_AND_FREEZER,
        CHECKING,
        UNKNOWN
    }
    enum DeepDozeDetail { OK, SHORTENED, CHECKING, UNKNOWN, REQUIRES_ACCESS }

    record Evaluation(
            Tone networkTone,
            NetworkDetail networkDetail,
            Tone gmsTone,
            GmsDetail gmsDetail,
            Tone autoSyncTone,
            AutoSyncDetail autoSyncDetail,
            Tone keepAliveTone,
            KeepAliveDetail keepAliveDetail,
            Tone deepDozeTone,
            DeepDozeDetail deepDozeDetail,
            int totalItems,
            int anomalyCount,
            BadgeState badgeState,
            SummaryKind summaryKind) {
        boolean showSyncAction(boolean expanded) {
            return expanded || autoSyncTone == Tone.ANOMALY;
        }
    }

    private EnvironmentUiModel() { }

    static Evaluation evaluate(
            NetworkProbe.State probeState,
            SystemPushPolicy rawPolicy,
            boolean ownAccess,
            boolean networkBusy,
            boolean diagnosticsBusy) {
        NetworkProbe.State safeProbe = probeState == null ? NetworkProbe.State.NOT_CHECKED : probeState;
        SystemPushPolicy basePolicy = rawPolicy == null
                ? new SystemPushPolicy(null, null, null)
                : rawPolicy;
        SystemPushPolicy policy = ownAccess ? basePolicy : basePolicy.withoutDiagnosticDumpSignals();

        // 1. Push server network reachability (UNAVAILABLE and NOT_CHECKED stay neutral, never false anomalies).
        Tone networkTone;
        NetworkDetail networkDetail;
        switch (safeProbe) {
            case REACHABLE:
                networkTone = Tone.OK;
                networkDetail = NetworkDetail.REACHABLE;
                break;
            case OFFLINE:
                networkTone = Tone.ANOMALY;
                networkDetail = NetworkDetail.OFFLINE;
                break;
            case UNREACHABLE:
                networkTone = Tone.ANOMALY;
                networkDetail = NetworkDetail.UNREACHABLE;
                break;
            case UNAVAILABLE:
                networkTone = Tone.NEUTRAL;
                networkDetail = NetworkDetail.UNAVAILABLE;
                break;
            case NOT_CHECKED:
            default:
                networkTone = Tone.NEUTRAL;
                networkDetail = networkBusy ? NetworkDetail.CHECKING : NetworkDetail.NOT_CHECKED;
                break;
        }

        // 2. Google Play services availability.
        Tone gmsTone;
        GmsDetail gmsDetail;
        if (Boolean.TRUE.equals(policy.gmsAvailable())) {
            gmsTone = Tone.OK;
            gmsDetail = GmsDetail.ENABLED;
        } else if (Boolean.FALSE.equals(policy.gmsAvailable())) {
            gmsTone = Tone.ANOMALY;
            gmsDetail = GmsDetail.MISSING;
        } else {
            gmsTone = Tone.NEUTRAL;
            gmsDetail = diagnosticsBusy ? GmsDetail.CHECKING : GmsDetail.UNKNOWN;
        }

        // 3. System auto-sync.
        Tone autoSyncTone;
        AutoSyncDetail autoSyncDetail;
        if (Boolean.TRUE.equals(policy.autoSyncEnabled())) {
            autoSyncTone = Tone.OK;
            autoSyncDetail = AutoSyncDetail.ENABLED;
        } else if (policy.autoSyncNeedsAttention()) {
            autoSyncTone = Tone.ANOMALY;
            autoSyncDetail = AutoSyncDetail.DISABLED;
        } else {
            autoSyncTone = Tone.NEUTRAL;
            autoSyncDetail = diagnosticsBusy ? AutoSyncDetail.CHECKING : AutoSyncDetail.UNKNOWN;
        }

        // 4. GMS background keep-alive & freeze status (hidden when GMS is disabled/missing).
        Tone keepAliveTone;
        KeepAliveDetail keepAliveDetail;
        boolean gmsDisabled = Boolean.FALSE.equals(policy.gmsAvailable());
        if (gmsDisabled) {
            keepAliveTone = Tone.NEUTRAL;
            keepAliveDetail = KeepAliveDetail.HIDDEN;
        } else {
            boolean dozeAnomaly = policy.hasGmsDozeAnomaly();
            boolean freezerAnomaly = ownAccess && policy.hasGmsFreezerAnomaly();
            if (dozeAnomaly && freezerAnomaly) {
                keepAliveTone = Tone.ANOMALY;
                keepAliveDetail = KeepAliveDetail.DOZE_AND_FREEZER;
            } else if (dozeAnomaly) {
                keepAliveTone = Tone.ANOMALY;
                keepAliveDetail = KeepAliveDetail.DOZE_ONLY;
            } else if (freezerAnomaly) {
                keepAliveTone = Tone.ANOMALY;
                keepAliveDetail = KeepAliveDetail.FREEZER_ONLY;
            } else if (Boolean.TRUE.equals(policy.gmsAvailable())
                    && Boolean.TRUE.equals(policy.gmsIgnoresDoze())) {
                if (!ownAccess) {
                    keepAliveTone = Tone.NEUTRAL;
                    keepAliveDetail = KeepAliveDetail.UNGRANTED_DOZE_OK;
                } else if (policy.gmsFreezer() != null) {
                    keepAliveTone = Tone.OK;
                    keepAliveDetail = KeepAliveDetail.OK_FULL;
                } else {
                    keepAliveTone = Tone.OK;
                    keepAliveDetail = KeepAliveDetail.OK_DOZE;
                }
            } else {
                keepAliveTone = Tone.NEUTRAL;
                keepAliveDetail = diagnosticsBusy ? KeepAliveDetail.CHECKING : KeepAliveDetail.UNKNOWN;
            }
        }

        // 5. System deep sleep (requires DUMP access; global Android setting even when GMS is disabled).
        Tone deepDozeTone;
        DeepDozeDetail deepDozeDetail;
        if (!ownAccess) {
            deepDozeTone = Tone.NEUTRAL;
            deepDozeDetail = DeepDozeDetail.REQUIRES_ACCESS;
        } else if (policy.hasDeepDozeAnomaly()) {
            deepDozeTone = Tone.ANOMALY;
            deepDozeDetail = DeepDozeDetail.SHORTENED;
        } else if (policy.deepDoze() != null) {
            deepDozeTone = Tone.OK;
            deepDozeDetail = DeepDozeDetail.OK;
        } else if (diagnosticsBusy) {
            deepDozeTone = Tone.NEUTRAL;
            deepDozeDetail = DeepDozeDetail.CHECKING;
        } else {
            deepDozeTone = Tone.NEUTRAL;
            deepDozeDetail = DeepDozeDetail.UNKNOWN;
        }

        int totalItems = gmsDisabled ? 4 : 5;
        int anomalyCount = 0;
        if (networkTone == Tone.ANOMALY) anomalyCount++;
        if (gmsTone == Tone.ANOMALY) anomalyCount++;
        if (autoSyncTone == Tone.ANOMALY) anomalyCount++;
        if (!gmsDisabled && keepAliveTone == Tone.ANOMALY) anomalyCount++;
        if (deepDozeTone == Tone.ANOMALY) anomalyCount++;

        boolean anyActivelyChecking = (networkBusy && safeProbe == NetworkProbe.State.NOT_CHECKED)
                || (diagnosticsBusy && (
                        policy.gmsAvailable() == null
                        || policy.autoSyncEnabled() == null
                        || (!gmsDisabled && policy.gmsIgnoresDoze() == null)
                        || (ownAccess && (policy.deepDoze() == null
                                || (!gmsDisabled && policy.gmsFreezer() == null)))));
        boolean coreChecksOk = networkTone == Tone.OK
                && gmsTone == Tone.OK
                && autoSyncTone == Tone.OK
                && Boolean.TRUE.equals(policy.gmsIgnoresDoze());
        boolean privilegedChecksOk = !ownAccess
                || (keepAliveTone == Tone.OK && deepDozeTone == Tone.OK);

        BadgeState badgeState;
        SummaryKind summaryKind;
        if (anomalyCount > 0) {
            badgeState = BadgeState.ATTENTION;
            summaryKind = SummaryKind.HEALTHY_BASIC;
        } else if (anyActivelyChecking) {
            badgeState = BadgeState.CHECKING;
            summaryKind = SummaryKind.CHECKING;
        } else if (!coreChecksOk || !privilegedChecksOk) {
            badgeState = BadgeState.INCOMPLETE;
            summaryKind = SummaryKind.INCOMPLETE;
        } else if (ownAccess) {
            badgeState = BadgeState.HEALTHY;
            summaryKind = SummaryKind.HEALTHY_FULL;
        } else {
            badgeState = BadgeState.HEALTHY;
            summaryKind = SummaryKind.HEALTHY_BASIC;
        }

        return new Evaluation(
                networkTone,
                networkDetail,
                gmsTone,
                gmsDetail,
                autoSyncTone,
                autoSyncDetail,
                keepAliveTone,
                keepAliveDetail,
                deepDozeTone,
                deepDozeDetail,
                totalItems,
                anomalyCount,
                badgeState,
                summaryKind);
    }
}

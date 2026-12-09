package com.vigil.app;

/** Pure UI state evaluation for the unified Connection-tab Environment card. */
final class EnvironmentUiModel {
    enum Tone { OK, ADVISORY, ANOMALY, NEUTRAL }
    enum BadgeState { HEALTHY, ADVISORY, CHECKING, INCOMPLETE, ATTENTION }
    enum SummaryKind { CHECKING, INCOMPLETE, INCOMPLETE_ADVISORY, HEALTHY_BASIC, HEALTHY_FULL, ADVISORY }

    enum ActionKind {
        NONE,
        OPEN_WIRELESS_SETTINGS,
        OPEN_VPN_SETTINGS,
        OPEN_GMS_APP_SETTINGS,
        OPEN_SYNC_SETTINGS,
        OPEN_GMS_BATTERY_SETTINGS,
        SHOW_GMS_FREEZER_DIALOG,
        OPEN_GMS_GUARD_SETTINGS,
        OPEN_SETTINGS_TAB,
        SHOW_DEEP_DOZE_DIALOG
    }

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
        UNKNOWN_DOZE_AND_FREEZER,
        CHECKING,
        UNKNOWN
    }
    enum UnrestrictedListDetail { HIDDEN, LISTED, UNLISTED, UNAVAILABLE, CHECKING, UNKNOWN }
    enum DeepDozeDetail { OK, SHORTENED, CHECKING, UNKNOWN, REQUIRES_ACCESS }

    record Evaluation(
            Tone networkTone,
            NetworkDetail networkDetail,
            ActionKind networkAction,
            Tone gmsTone,
            GmsDetail gmsDetail,
            ActionKind gmsAction,
            Tone autoSyncTone,
            AutoSyncDetail autoSyncDetail,
            ActionKind autoSyncAction,
            Tone keepAliveTone,
            KeepAliveDetail keepAliveDetail,
            ActionKind keepAliveAction,
            Tone unrestrictedListTone,
            UnrestrictedListDetail unrestrictedListDetail,
            ActionKind unrestrictedListAction,
            Tone deepDozeTone,
            DeepDozeDetail deepDozeDetail,
            ActionKind deepDozeAction,
            int totalItems,
            int anomalyCount,
            int advisoryCount,
            BadgeState badgeState,
            SummaryKind summaryKind) {
        boolean hasActionableAnomalies() {
            return anomalyCount > 0;
        }
    }

    private EnvironmentUiModel() { }

    static Evaluation evaluate(
            NetworkProbe.State probeState,
            SystemPushPolicy rawPolicy,
            boolean ownAccess,
            boolean networkBusy,
            boolean diagnosticsBusy) {
        return evaluate(probeState, rawPolicy, ownAccess, networkBusy, diagnosticsBusy, false, null);
    }

    static Evaluation evaluate(
            NetworkProbe.State probeState,
            SystemPushPolicy rawPolicy,
            boolean ownAccess,
            boolean networkBusy,
            boolean diagnosticsBusy,
            boolean hyperOsSupported,
            Boolean gmsUnrestrictedListed) {
        NetworkProbe.State safeProbe = probeState == null ? NetworkProbe.State.NOT_CHECKED : probeState;
        SystemPushPolicy basePolicy = rawPolicy == null
                ? new SystemPushPolicy(null, null, null)
                : rawPolicy;
        SystemPushPolicy policy = ownAccess ? basePolicy : basePolicy.withoutDiagnosticDumpSignals();

        // 1. Push server network reachability (UNAVAILABLE and NOT_CHECKED stay neutral, never false anomalies).
        Tone networkTone;
        NetworkDetail networkDetail;
        ActionKind networkAction;
        switch (safeProbe) {
            case REACHABLE:
                networkTone = Tone.OK;
                networkDetail = NetworkDetail.REACHABLE;
                networkAction = ActionKind.OPEN_WIRELESS_SETTINGS;
                break;
            case OFFLINE:
                networkTone = Tone.ANOMALY;
                networkDetail = NetworkDetail.OFFLINE;
                networkAction = ActionKind.OPEN_WIRELESS_SETTINGS;
                break;
            case UNREACHABLE:
                networkTone = Tone.ANOMALY;
                networkDetail = NetworkDetail.UNREACHABLE;
                networkAction = ActionKind.OPEN_VPN_SETTINGS;
                break;
            case UNAVAILABLE:
                networkTone = Tone.NEUTRAL;
                networkDetail = NetworkDetail.UNAVAILABLE;
                networkAction = ActionKind.OPEN_WIRELESS_SETTINGS;
                break;
            case NOT_CHECKED:
            default:
                networkTone = Tone.NEUTRAL;
                networkDetail = networkBusy ? NetworkDetail.CHECKING : NetworkDetail.NOT_CHECKED;
                networkAction = ActionKind.OPEN_WIRELESS_SETTINGS;
                break;
        }

        // 2. Google Play services availability.
        Tone gmsTone;
        GmsDetail gmsDetail;
        ActionKind gmsAction = ActionKind.OPEN_GMS_APP_SETTINGS;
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
        ActionKind autoSyncAction = ActionKind.OPEN_SYNC_SETTINGS;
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
        // Unexempt GMS battery optimization is an actionable anomaly; system-level HyperOS freezes
        // when GMS is already exempt (or Doze state unknown) are non-root system advisories.
        Tone keepAliveTone;
        KeepAliveDetail keepAliveDetail;
        ActionKind keepAliveAction;
        boolean gmsDisabled = Boolean.FALSE.equals(policy.gmsAvailable());
        if (gmsDisabled) {
            keepAliveTone = Tone.NEUTRAL;
            keepAliveDetail = KeepAliveDetail.HIDDEN;
            keepAliveAction = ActionKind.NONE;
        } else {
            boolean dozeAnomaly = policy.hasGmsDozeAnomaly();
            boolean freezerObserved = ownAccess && policy.hasGmsFreezerAnomaly();
            if (dozeAnomaly && freezerObserved) {
                keepAliveTone = Tone.ANOMALY;
                keepAliveDetail = KeepAliveDetail.DOZE_AND_FREEZER;
                keepAliveAction = ActionKind.OPEN_GMS_BATTERY_SETTINGS;
            } else if (dozeAnomaly) {
                keepAliveTone = Tone.ANOMALY;
                keepAliveDetail = KeepAliveDetail.DOZE_ONLY;
                keepAliveAction = ActionKind.OPEN_GMS_BATTERY_SETTINGS;
            } else if (Boolean.TRUE.equals(policy.gmsAvailable())
                    && Boolean.TRUE.equals(policy.gmsIgnoresDoze())) {
                if (!ownAccess) {
                    keepAliveTone = Tone.NEUTRAL;
                    keepAliveDetail = KeepAliveDetail.UNGRANTED_DOZE_OK;
                    keepAliveAction = ActionKind.OPEN_GMS_BATTERY_SETTINGS;
                } else if (freezerObserved) {
                    keepAliveTone = Tone.ADVISORY;
                    keepAliveDetail = KeepAliveDetail.FREEZER_ONLY;
                    keepAliveAction = ActionKind.SHOW_GMS_FREEZER_DIALOG;
                } else if (policy.gmsFreezer() != null) {
                    keepAliveTone = Tone.OK;
                    keepAliveDetail = KeepAliveDetail.OK_FULL;
                    keepAliveAction = ActionKind.OPEN_GMS_BATTERY_SETTINGS;
                } else {
                    keepAliveTone = Tone.OK;
                    keepAliveDetail = KeepAliveDetail.OK_DOZE;
                    keepAliveAction = ActionKind.OPEN_GMS_BATTERY_SETTINGS;
                }
            } else if (freezerObserved) {
                keepAliveTone = Tone.ADVISORY;
                keepAliveDetail = KeepAliveDetail.UNKNOWN_DOZE_AND_FREEZER;
                keepAliveAction = ActionKind.OPEN_GMS_BATTERY_SETTINGS;
            } else {
                keepAliveTone = Tone.NEUTRAL;
                keepAliveDetail = diagnosticsBusy ? KeepAliveDetail.CHECKING : KeepAliveDetail.UNKNOWN;
                keepAliveAction = ActionKind.OPEN_GMS_BATTERY_SETTINGS;
            }
        }

        // 5. HyperOS Play services unrestricted battery list (shown only on HyperOS/MIUI while GMS is not disabled).
        Tone unrestrictedListTone;
        UnrestrictedListDetail unrestrictedListDetail;
        ActionKind unrestrictedListAction;
        boolean unrestrictedApplicable = hyperOsSupported && !gmsDisabled;
        if (!unrestrictedApplicable) {
            unrestrictedListTone = Tone.NEUTRAL;
            unrestrictedListDetail = UnrestrictedListDetail.HIDDEN;
            unrestrictedListAction = ActionKind.NONE;
        } else if (!Boolean.TRUE.equals(policy.gmsAvailable())) {
            unrestrictedListTone = Tone.NEUTRAL;
            unrestrictedListDetail = diagnosticsBusy
                    ? UnrestrictedListDetail.CHECKING
                    : UnrestrictedListDetail.UNKNOWN;
            unrestrictedListAction = ActionKind.OPEN_GMS_GUARD_SETTINGS;
        } else if (Boolean.TRUE.equals(gmsUnrestrictedListed)) {
            unrestrictedListTone = Tone.OK;
            unrestrictedListDetail = UnrestrictedListDetail.LISTED;
            unrestrictedListAction = ActionKind.OPEN_GMS_GUARD_SETTINGS;
        } else if (Boolean.FALSE.equals(gmsUnrestrictedListed)) {
            unrestrictedListTone = Tone.ANOMALY;
            unrestrictedListDetail = UnrestrictedListDetail.UNLISTED;
            unrestrictedListAction = ActionKind.OPEN_GMS_GUARD_SETTINGS;
        } else {
            unrestrictedListTone = Tone.NEUTRAL;
            unrestrictedListDetail = UnrestrictedListDetail.UNAVAILABLE;
            unrestrictedListAction = ActionKind.OPEN_GMS_GUARD_SETTINGS;
        }

        // 6. System deep sleep (requires DUMP access; shortened threshold has no system UI switch, so advisory).
        Tone deepDozeTone;
        DeepDozeDetail deepDozeDetail;
        ActionKind deepDozeAction;
        if (!ownAccess) {
            deepDozeTone = Tone.NEUTRAL;
            deepDozeDetail = DeepDozeDetail.REQUIRES_ACCESS;
            deepDozeAction = ActionKind.OPEN_SETTINGS_TAB;
        } else if (policy.hasDeepDozeAnomaly()) {
            deepDozeTone = Tone.ADVISORY;
            deepDozeDetail = DeepDozeDetail.SHORTENED;
            deepDozeAction = ActionKind.SHOW_DEEP_DOZE_DIALOG;
        } else if (policy.deepDoze() != null) {
            deepDozeTone = Tone.OK;
            deepDozeDetail = DeepDozeDetail.OK;
            deepDozeAction = ActionKind.SHOW_DEEP_DOZE_DIALOG;
        } else if (diagnosticsBusy) {
            deepDozeTone = Tone.NEUTRAL;
            deepDozeDetail = DeepDozeDetail.CHECKING;
            deepDozeAction = ActionKind.SHOW_DEEP_DOZE_DIALOG;
        } else {
            deepDozeTone = Tone.NEUTRAL;
            deepDozeDetail = DeepDozeDetail.UNKNOWN;
            deepDozeAction = ActionKind.SHOW_DEEP_DOZE_DIALOG;
        }

        int totalItems = gmsDisabled ? 4 : (hyperOsSupported ? 6 : 5);
        int anomalyCount = 0;
        if (networkTone == Tone.ANOMALY) anomalyCount++;
        if (gmsTone == Tone.ANOMALY) anomalyCount++;
        if (autoSyncTone == Tone.ANOMALY) anomalyCount++;
        if (!gmsDisabled && keepAliveTone == Tone.ANOMALY) anomalyCount++;
        if (unrestrictedApplicable && unrestrictedListTone == Tone.ANOMALY) anomalyCount++;

        int advisoryCount = 0;
        if (!gmsDisabled && keepAliveTone == Tone.ADVISORY) advisoryCount++;
        if (deepDozeTone == Tone.ADVISORY) advisoryCount++;

        boolean anyActivelyChecking = (networkBusy && safeProbe == NetworkProbe.State.NOT_CHECKED)
                || (diagnosticsBusy && (
                        policy.gmsAvailable() == null
                        || policy.autoSyncEnabled() == null
                        || (!gmsDisabled && policy.gmsIgnoresDoze() == null)
                        || (ownAccess && (policy.deepDoze() == null
                                || (!gmsDisabled && policy.gmsFreezer() == null)))));
        boolean unrestrictedResolvedOrUnsupported = !unrestrictedApplicable
                || unrestrictedListTone == Tone.OK
                || unrestrictedListDetail == UnrestrictedListDetail.UNAVAILABLE;
        boolean coreChecksOk = networkTone == Tone.OK
                && gmsTone == Tone.OK
                && autoSyncTone == Tone.OK
                && Boolean.TRUE.equals(policy.gmsIgnoresDoze())
                && unrestrictedResolvedOrUnsupported;
        boolean privilegedChecksResolved = !ownAccess
                || ((keepAliveTone == Tone.OK || keepAliveTone == Tone.ADVISORY)
                        && (deepDozeTone == Tone.OK || deepDozeTone == Tone.ADVISORY));

        BadgeState badgeState;
        SummaryKind summaryKind;
        if (anomalyCount > 0) {
            badgeState = BadgeState.ATTENTION;
            summaryKind = SummaryKind.HEALTHY_BASIC;
        } else if (anyActivelyChecking) {
            badgeState = BadgeState.CHECKING;
            summaryKind = SummaryKind.CHECKING;
        } else if (!coreChecksOk || !privilegedChecksResolved) {
            badgeState = BadgeState.INCOMPLETE;
            summaryKind = advisoryCount > 0 ? SummaryKind.INCOMPLETE_ADVISORY : SummaryKind.INCOMPLETE;
        } else if (advisoryCount > 0) {
            badgeState = BadgeState.ADVISORY;
            summaryKind = SummaryKind.ADVISORY;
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
                networkAction,
                gmsTone,
                gmsDetail,
                gmsAction,
                autoSyncTone,
                autoSyncDetail,
                autoSyncAction,
                keepAliveTone,
                keepAliveDetail,
                keepAliveAction,
                unrestrictedListTone,
                unrestrictedListDetail,
                unrestrictedListAction,
                deepDozeTone,
                deepDozeDetail,
                deepDozeAction,
                totalItems,
                anomalyCount,
                advisoryCount,
                badgeState,
                summaryKind);
    }
}

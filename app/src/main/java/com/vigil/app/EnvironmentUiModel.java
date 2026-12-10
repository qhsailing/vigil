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
        OPEN_GMS_DOZE_SETTINGS,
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
        // Non-HyperOS healthy & ungranted states
        OK_FULL,
        OK_DOZE,
        UNGRANTED_DOZE_OK,
        // HyperOS healthy & ungranted states (LISTED / UNAVAILABLE)
        HYPEROS_OK_FULL,
        HYPEROS_OK_LISTED,
        HYPEROS_OK_UNAVAILABLE_FULL,
        HYPEROS_OK_UNAVAILABLE_DOZE,
        HYPEROS_UNGRANTED_LISTED,
        HYPEROS_UNGRANTED_UNAVAILABLE,
        // Actionable anomaly states (Tone.ANOMALY)
        HYPEROS_UNLISTED,
        HYPEROS_UNLISTED_AND_FREEZER,
        DOZE_ONLY,
        DOZE_AND_FREEZER,
        HYPEROS_DOZE_LISTED,
        HYPEROS_DOZE_LISTED_AND_FREEZER,
        HYPEROS_DOZE_AND_UNLISTED,
        HYPEROS_DOZE_UNLISTED_AND_FREEZER,
        // Calm advisory states (Tone.ADVISORY; granted & 24h freezeCount > 0)
        FREEZER_ONLY,
        HYPEROS_LISTED_AND_FREEZER,
        HYPEROS_UNAVAILABLE_AND_FREEZER,
        UNKNOWN_DOZE_AND_FREEZER,
        HYPEROS_UNKNOWN_DOZE_LISTED_FREEZER,
        HYPEROS_UNKNOWN_DOZE_UNAVAILABLE_FREEZER,
        // Checking & neutral unknown states (Tone.NEUTRAL)
        HYPEROS_UNKNOWN_DOZE_LISTED,
        CHECKING,
        UNKNOWN
    }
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
            boolean needsGmsGuardAttention,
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

        // 4. Unified GMS background keep-alive, HyperOS unrestricted list, and 24h freeze status.
        // Hidden when GMS is disabled/missing. When MILLET_NO_RESTRICT_APP is readable (listed or
        // unlisted), HyperOS avoids per-app battery screens that hide Play services' toggle and
        // routes Doze anomalies to Android's battery-optimization screen; when the list key is
        // unreadable (null), battery-settings routing stays available for ROMs that expose a toggle.
        Tone keepAliveTone;
        KeepAliveDetail keepAliveDetail;
        ActionKind keepAliveAction;
        boolean gmsDisabled = Boolean.FALSE.equals(policy.gmsAvailable());
        boolean gmsReady = Boolean.TRUE.equals(policy.gmsAvailable());
        boolean hyperOsListReadable = hyperOsSupported && gmsUnrestrictedListed != null;
        boolean needsGmsGuardAttention = hyperOsSupported
                && gmsReady
                && Boolean.FALSE.equals(gmsUnrestrictedListed);
        if (gmsDisabled) {
            keepAliveTone = Tone.NEUTRAL;
            keepAliveDetail = KeepAliveDetail.HIDDEN;
            keepAliveAction = ActionKind.NONE;
        } else if (!gmsReady) {
            keepAliveTone = Tone.NEUTRAL;
            keepAliveDetail = diagnosticsBusy ? KeepAliveDetail.CHECKING : KeepAliveDetail.UNKNOWN;
            keepAliveAction = hyperOsListReadable
                    ? ActionKind.OPEN_GMS_GUARD_SETTINGS
                    : ActionKind.OPEN_GMS_BATTERY_SETTINGS;
        } else {
            boolean dozeAnomaly = policy.hasGmsDozeAnomaly();
            boolean freezerObserved = ownAccess && policy.hasGmsFreezerAnomaly();
            boolean hyperOsUnlisted = hyperOsSupported && Boolean.FALSE.equals(gmsUnrestrictedListed);
            boolean hyperOsListed = hyperOsSupported && Boolean.TRUE.equals(gmsUnrestrictedListed);
            if (dozeAnomaly && hyperOsUnlisted) {
                keepAliveTone = Tone.ANOMALY;
                keepAliveDetail = freezerObserved
                        ? KeepAliveDetail.HYPEROS_DOZE_UNLISTED_AND_FREEZER
                        : KeepAliveDetail.HYPEROS_DOZE_AND_UNLISTED;
                keepAliveAction = ActionKind.OPEN_GMS_DOZE_SETTINGS;
            } else if (dozeAnomaly && hyperOsListed) {
                keepAliveTone = Tone.ANOMALY;
                keepAliveDetail = freezerObserved
                        ? KeepAliveDetail.HYPEROS_DOZE_LISTED_AND_FREEZER
                        : KeepAliveDetail.HYPEROS_DOZE_LISTED;
                keepAliveAction = ActionKind.OPEN_GMS_DOZE_SETTINGS;
            } else if (dozeAnomaly) {
                keepAliveTone = Tone.ANOMALY;
                keepAliveDetail = freezerObserved
                        ? KeepAliveDetail.DOZE_AND_FREEZER
                        : KeepAliveDetail.DOZE_ONLY;
                keepAliveAction = ActionKind.OPEN_GMS_BATTERY_SETTINGS;
            } else if (hyperOsUnlisted) {
                keepAliveTone = Tone.ANOMALY;
                keepAliveDetail = freezerObserved
                        ? KeepAliveDetail.HYPEROS_UNLISTED_AND_FREEZER
                        : KeepAliveDetail.HYPEROS_UNLISTED;
                keepAliveAction = ActionKind.OPEN_GMS_GUARD_SETTINGS;
            } else if (Boolean.TRUE.equals(policy.gmsIgnoresDoze())) {
                if (!hyperOsSupported) {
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
                } else if (hyperOsListed) {
                    if (!ownAccess) {
                        keepAliveTone = Tone.NEUTRAL;
                        keepAliveDetail = KeepAliveDetail.HYPEROS_UNGRANTED_LISTED;
                        keepAliveAction = ActionKind.OPEN_SETTINGS_TAB;
                    } else if (freezerObserved) {
                        keepAliveTone = Tone.ADVISORY;
                        keepAliveDetail = KeepAliveDetail.HYPEROS_LISTED_AND_FREEZER;
                        keepAliveAction = ActionKind.SHOW_GMS_FREEZER_DIALOG;
                    } else if (policy.gmsFreezer() != null) {
                        keepAliveTone = Tone.OK;
                        keepAliveDetail = KeepAliveDetail.HYPEROS_OK_FULL;
                        keepAliveAction = ActionKind.OPEN_GMS_GUARD_SETTINGS;
                    } else {
                        keepAliveTone = Tone.OK;
                        keepAliveDetail = KeepAliveDetail.HYPEROS_OK_LISTED;
                        keepAliveAction = ActionKind.OPEN_GMS_GUARD_SETTINGS;
                    }
                } else {
                    // HyperOS with unreadable/absent MILLET_NO_RESTRICT_APP key (null):
                    // stays non-blocking and preserves system battery routing when granted
                    // so older MIUI / Global ROMs with a per-app toggle are never dead-ended.
                    if (!ownAccess) {
                        keepAliveTone = Tone.NEUTRAL;
                        keepAliveDetail = KeepAliveDetail.HYPEROS_UNGRANTED_UNAVAILABLE;
                        keepAliveAction = ActionKind.OPEN_SETTINGS_TAB;
                    } else if (freezerObserved) {
                        keepAliveTone = Tone.ADVISORY;
                        keepAliveDetail = KeepAliveDetail.HYPEROS_UNAVAILABLE_AND_FREEZER;
                        keepAliveAction = ActionKind.SHOW_GMS_FREEZER_DIALOG;
                    } else if (policy.gmsFreezer() != null) {
                        keepAliveTone = Tone.OK;
                        keepAliveDetail = KeepAliveDetail.HYPEROS_OK_UNAVAILABLE_FULL;
                        keepAliveAction = ActionKind.OPEN_GMS_BATTERY_SETTINGS;
                    } else {
                        keepAliveTone = Tone.OK;
                        keepAliveDetail = KeepAliveDetail.HYPEROS_OK_UNAVAILABLE_DOZE;
                        keepAliveAction = ActionKind.OPEN_GMS_BATTERY_SETTINGS;
                    }
                }
            } else if (freezerObserved) {
                keepAliveTone = Tone.ADVISORY;
                if (!hyperOsSupported) {
                    keepAliveDetail = KeepAliveDetail.UNKNOWN_DOZE_AND_FREEZER;
                    keepAliveAction = ActionKind.OPEN_GMS_BATTERY_SETTINGS;
                } else if (hyperOsListed) {
                    keepAliveDetail = KeepAliveDetail.HYPEROS_UNKNOWN_DOZE_LISTED_FREEZER;
                    keepAliveAction = ActionKind.SHOW_GMS_FREEZER_DIALOG;
                } else {
                    keepAliveDetail = KeepAliveDetail.HYPEROS_UNKNOWN_DOZE_UNAVAILABLE_FREEZER;
                    keepAliveAction = ActionKind.SHOW_GMS_FREEZER_DIALOG;
                }
            } else {
                keepAliveTone = Tone.NEUTRAL;
                if (diagnosticsBusy) {
                    keepAliveDetail = KeepAliveDetail.CHECKING;
                } else if (hyperOsListed) {
                    keepAliveDetail = KeepAliveDetail.HYPEROS_UNKNOWN_DOZE_LISTED;
                } else {
                    keepAliveDetail = KeepAliveDetail.UNKNOWN;
                }
                keepAliveAction = hyperOsListed
                        ? ActionKind.OPEN_GMS_GUARD_SETTINGS
                        : ActionKind.OPEN_GMS_BATTERY_SETTINGS;
            }
        }

        // 5. System deep sleep (requires DUMP access; shortened threshold has no system UI switch, so advisory).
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

        int totalItems = gmsDisabled ? 4 : 5;
        int anomalyCount = 0;
        if (networkTone == Tone.ANOMALY) anomalyCount++;
        if (gmsTone == Tone.ANOMALY) anomalyCount++;
        if (autoSyncTone == Tone.ANOMALY) anomalyCount++;
        if (!gmsDisabled && keepAliveTone == Tone.ANOMALY) anomalyCount++;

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
        boolean coreChecksOk = networkTone == Tone.OK
                && gmsTone == Tone.OK
                && autoSyncTone == Tone.OK
                && Boolean.TRUE.equals(policy.gmsIgnoresDoze())
                && !needsGmsGuardAttention;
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
                needsGmsGuardAttention,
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

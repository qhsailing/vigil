package com.vigil.app;

/** Pure UI state evaluation for the optional HyperOS GMS freeze guard Settings card. */
final class GmsFreezeGuardUiModel {
    enum Tone { OK, ADVISORY, ANOMALY, NEUTRAL }

    enum StatusKind {
        UNSUPPORTED_ROM,
        GMS_UNAVAILABLE,
        DISABLED_LISTED,
        DISABLED_UNLISTED,
        REPAIRING,
        ACTIVE_PROTECTED,
        ACTIVE_PROTECTED_PREREQ_RISK,
        ACTIVE_NEEDS_SHIZUKU_INSTALL,
        ACTIVE_NEEDS_SHIZUKU_START,
        ACTIVE_NEEDS_SHIZUKU_AUTH,
        ACTIVE_BACKOFF_DEFERRED,
        ACTIVE_WRITE_FAILED,
        ACTIVE_UNLISTED_PENDING
    }

    enum AutostartDetail { ENABLED, DISABLED, PARTIAL, UNKNOWN }
    enum BatteryDetail { UNRESTRICTED, DOZE_ONLY_NOT_IN_LIST, NOT_EXEMPT }
    enum ShizukuDetail { READY, NEEDS_AUTH, NOT_RUNNING, NOT_INSTALLED }

    record Input(
            boolean romSupported,
            boolean gmsAvailable,
            boolean enabled,
            boolean gmsListed,
            boolean repairInFlight,
            boolean backoffActive,
            GmsFreezeGuard.Outcome lastOutcome,
            int restoreCount,
            long lastRestoreAtMs,
            AutostartStatusReader.Status selfAutostart,
            boolean selfIgnoresDoze,
            Boolean selfInMilletList,
            boolean shizukuInstalled,
            boolean shizukuRunning,
            boolean shizukuAuthorized) { }

    record Evaluation(
            boolean switchChecked,
            boolean switchEnabled,
            boolean prereqVisible,
            StatusKind statusKind,
            boolean showRestoreStats,
            Tone autostartTone,
            AutostartDetail autostartDetail,
            Tone batteryTone,
            BatteryDetail batteryDetail,
            Tone shizukuTone,
            ShizukuDetail shizukuDetail,
            boolean showRepairAction,
            boolean showAutostartAction,
            boolean showBatteryAction,
            boolean showShizukuAction) {
        boolean hasAnyAction() {
            return showRepairAction || showAutostartAction || showBatteryAction || showShizukuAction;
        }
    }

    private GmsFreezeGuardUiModel() { }

    static Evaluation evaluate(Input input) {
        if (input == null || !input.romSupported()) {
            return new Evaluation(
                    false, false, false, StatusKind.UNSUPPORTED_ROM, false,
                    Tone.NEUTRAL, AutostartDetail.UNKNOWN,
                    Tone.NEUTRAL, BatteryDetail.NOT_EXEMPT,
                    Tone.NEUTRAL, ShizukuDetail.NOT_INSTALLED,
                    false, false, false, false);
        }

        if (!input.gmsAvailable()) {
            return new Evaluation(
                    input.enabled(), input.enabled(), false, StatusKind.GMS_UNAVAILABLE, false,
                    Tone.NEUTRAL, AutostartDetail.UNKNOWN,
                    Tone.NEUTRAL, BatteryDetail.NOT_EXEMPT,
                    Tone.NEUTRAL, ShizukuDetail.NOT_INSTALLED,
                    false, false, false, false);
        }

        if (!input.enabled()) {
            return new Evaluation(
                    false, true, false,
                    input.gmsListed() ? StatusKind.DISABLED_LISTED : StatusKind.DISABLED_UNLISTED,
                    false,
                    Tone.NEUTRAL, AutostartDetail.UNKNOWN,
                    Tone.NEUTRAL, BatteryDetail.NOT_EXEMPT,
                    Tone.NEUTRAL, ShizukuDetail.NOT_INSTALLED,
                    false, false, false, false);
        }

        // Prerequisite 1: Vigil Autostart (required on HyperOS to avoid AutoStartManagerService dropping the job).
        AutostartStatusReader.Status rawAuto = input.selfAutostart() == null
                ? AutostartStatusReader.Status.UNKNOWN
                : input.selfAutostart();
        Tone autostartTone;
        AutostartDetail autostartDetail;
        switch (rawAuto) {
            case ENABLED:
                autostartTone = Tone.OK;
                autostartDetail = AutostartDetail.ENABLED;
                break;
            case DISABLED:
                autostartTone = Tone.ANOMALY;
                autostartDetail = AutostartDetail.DISABLED;
                break;
            case PARTIAL:
                autostartTone = Tone.ANOMALY;
                autostartDetail = AutostartDetail.PARTIAL;
                break;
            case UNKNOWN:
            default:
                autostartTone = Tone.NEUTRAL;
                autostartDetail = AutostartDetail.UNKNOWN;
                break;
        }

        // Prerequisite 2: Vigil battery unrestricted (strongly recommended to avoid RARE bucket batching delay).
        Tone batteryTone;
        BatteryDetail batteryDetail;
        if (input.selfIgnoresDoze()) {
            if (Boolean.FALSE.equals(input.selfInMilletList())) {
                batteryTone = Tone.ADVISORY;
                batteryDetail = BatteryDetail.DOZE_ONLY_NOT_IN_LIST;
            } else {
                batteryTone = Tone.OK;
                batteryDetail = BatteryDetail.UNRESTRICTED;
            }
        } else {
            batteryTone = Tone.ADVISORY;
            batteryDetail = BatteryDetail.NOT_EXEMPT;
        }

        // Prerequisite 3: Shizuku service and authorization.
        Tone shizukuTone;
        ShizukuDetail shizukuDetail;
        if (input.shizukuAuthorized()) {
            shizukuTone = Tone.OK;
            shizukuDetail = ShizukuDetail.READY;
        } else if (input.shizukuRunning()) {
            shizukuTone = Tone.ANOMALY;
            shizukuDetail = ShizukuDetail.NEEDS_AUTH;
        } else if (input.shizukuInstalled()) {
            shizukuTone = Tone.ANOMALY;
            shizukuDetail = ShizukuDetail.NOT_RUNNING;
        } else {
            shizukuTone = Tone.ANOMALY;
            shizukuDetail = ShizukuDetail.NOT_INSTALLED;
        }

        boolean prereqRisk = autostartTone == Tone.ANOMALY
                || batteryTone != Tone.OK
                || shizukuTone != Tone.OK;

        StatusKind statusKind;
        if (input.repairInFlight()) {
            statusKind = StatusKind.REPAIRING;
        } else if (input.gmsListed()) {
            statusKind = prereqRisk
                    ? StatusKind.ACTIVE_PROTECTED_PREREQ_RISK
                    : StatusKind.ACTIVE_PROTECTED;
        } else if (shizukuDetail == ShizukuDetail.NOT_INSTALLED) {
            statusKind = StatusKind.ACTIVE_NEEDS_SHIZUKU_INSTALL;
        } else if (shizukuDetail == ShizukuDetail.NOT_RUNNING) {
            statusKind = StatusKind.ACTIVE_NEEDS_SHIZUKU_START;
        } else if (shizukuDetail == ShizukuDetail.NEEDS_AUTH) {
            statusKind = StatusKind.ACTIVE_NEEDS_SHIZUKU_AUTH;
        } else if (input.backoffActive() || input.lastOutcome() == GmsFreezeGuard.Outcome.BACKOFF_DEFERRED) {
            statusKind = StatusKind.ACTIVE_BACKOFF_DEFERRED;
        } else if (input.lastOutcome() == GmsFreezeGuard.Outcome.WRITE_FAILED) {
            statusKind = StatusKind.ACTIVE_WRITE_FAILED;
        } else {
            statusKind = StatusKind.ACTIVE_UNLISTED_PENDING;
        }

        boolean showRestoreStats = input.restoreCount() > 0 && input.lastRestoreAtMs() > 0L;
        boolean showRepairAction = !input.repairInFlight()
                && input.shizukuAuthorized()
                && (!input.gmsListed()
                        || input.backoffActive()
                        || input.lastOutcome() == GmsFreezeGuard.Outcome.WRITE_FAILED);
        boolean showAutostartAction = autostartDetail != AutostartDetail.ENABLED;
        boolean showBatteryAction = batteryDetail != BatteryDetail.UNRESTRICTED;
        boolean showShizukuAction = shizukuDetail != ShizukuDetail.READY;

        return new Evaluation(
                true,
                true,
                true,
                statusKind,
                showRestoreStats,
                autostartTone,
                autostartDetail,
                batteryTone,
                batteryDetail,
                shizukuTone,
                shizukuDetail,
                showRepairAction,
                showAutostartAction,
                showBatteryAction,
                showShizukuAction);
    }
}

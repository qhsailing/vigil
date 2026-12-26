package com.vigil.app;

/** Pure UI state evaluation for the HyperOS Play services unrestricted-list card in Settings. */
final class GmsFreezeGuardUiModel {

    enum Tone {
        NEUTRAL,
        OK,
        ADVISORY,
        ANOMALY
    }

    enum StatusKind {
        HIDDEN_UNSUPPORTED_ROM,
        GMS_UNAVAILABLE,
        LIST_UNAVAILABLE,
        PROTECTED,
        ADDING,
        CONNECTING_SHIZUKU,
        UNLISTED_SHIZUKU_READY,
        UNLISTED_SHIZUKU_NOT_RUNNING,
        UNLISTED_SHIZUKU_MISSING
    }

    enum ButtonState {
        HIDDEN,
        ADD_IDLE,
        CONNECTING,
        ADDING
    }

    enum QuickActionMode {
        OPEN_SETTINGS,
        START_SHIZUKU,
        ADD_IN_PLACE,
        CONNECTING,
        ADDING
    }

    record QuickActionEvaluation(QuickActionMode mode, boolean enabled) {
        boolean usesInPlaceFlow() {
            return mode != QuickActionMode.OPEN_SETTINGS;
        }
    }

    record Input(
            boolean romSupported,
            boolean gmsAvailable,
            Boolean gmsListed,
            boolean addingInFlight,
            boolean requestingPermission,
            boolean shizukuInstalled,
            boolean shizukuRunning) { }

    record Evaluation(
            boolean cardVisible,
            Tone statusTone,
            StatusKind statusKind,
            ButtonState buttonState,
            boolean showPitfallNote) { }

    private GmsFreezeGuardUiModel() { }

    static Evaluation evaluate(Input in) {
        if (in == null || !in.romSupported()) {
            return new Evaluation(
                    false,
                    Tone.NEUTRAL,
                    StatusKind.HIDDEN_UNSUPPORTED_ROM,
                    ButtonState.HIDDEN,
                    false);
        }
        if (!in.gmsAvailable()) {
            return new Evaluation(
                    true,
                    Tone.NEUTRAL,
                    StatusKind.GMS_UNAVAILABLE,
                    ButtonState.HIDDEN,
                    false);
        }
        if (in.gmsListed() == null) {
            return new Evaluation(
                    true,
                    Tone.NEUTRAL,
                    StatusKind.LIST_UNAVAILABLE,
                    ButtonState.HIDDEN,
                    false);
        }
        if (Boolean.TRUE.equals(in.gmsListed())) {
            return new Evaluation(
                    true,
                    Tone.OK,
                    StatusKind.PROTECTED,
                    ButtonState.HIDDEN,
                    true);
        }
        if (in.addingInFlight()) {
            return new Evaluation(
                    true,
                    Tone.ADVISORY,
                    StatusKind.ADDING,
                    ButtonState.ADDING,
                    true);
        }
        if (in.requestingPermission()) {
            return new Evaluation(
                    true,
                    Tone.ADVISORY,
                    StatusKind.CONNECTING_SHIZUKU,
                    ButtonState.CONNECTING,
                    true);
        }
        if (in.shizukuRunning()) {
            return new Evaluation(
                    true,
                    Tone.ANOMALY,
                    StatusKind.UNLISTED_SHIZUKU_READY,
                    ButtonState.ADD_IDLE,
                    true);
        }
        if (in.shizukuInstalled()) {
            return new Evaluation(
                    true,
                    Tone.ANOMALY,
                    StatusKind.UNLISTED_SHIZUKU_NOT_RUNNING,
                    ButtonState.ADD_IDLE,
                    true);
        }
        return new Evaluation(
                true,
                Tone.ANOMALY,
                StatusKind.UNLISTED_SHIZUKU_MISSING,
                ButtonState.ADD_IDLE,
                true);
    }

    static QuickActionEvaluation evaluateQuickAction(
            boolean needsAttention,
            boolean shizukuRunning,
            boolean addingInFlight,
            boolean requestingPermission,
            boolean diagnosticGrantBusy) {
        return evaluateQuickAction(
                needsAttention,
                false,
                shizukuRunning,
                addingInFlight,
                requestingPermission,
                diagnosticGrantBusy);
    }

    static QuickActionEvaluation evaluateQuickAction(
            boolean needsAttention,
            boolean shizukuInstalled,
            boolean shizukuRunning,
            boolean addingInFlight,
            boolean requestingPermission,
            boolean diagnosticGrantBusy) {
        if (!needsAttention) {
            return new QuickActionEvaluation(QuickActionMode.OPEN_SETTINGS, true);
        }
        if (addingInFlight) {
            return new QuickActionEvaluation(QuickActionMode.ADDING, false);
        }
        if (requestingPermission) {
            return new QuickActionEvaluation(QuickActionMode.CONNECTING, false);
        }
        if (shizukuRunning) {
            return new QuickActionEvaluation(QuickActionMode.ADD_IN_PLACE, !diagnosticGrantBusy);
        }
        if (shizukuInstalled) {
            return new QuickActionEvaluation(QuickActionMode.START_SHIZUKU, !diagnosticGrantBusy);
        }
        return new QuickActionEvaluation(QuickActionMode.OPEN_SETTINGS, true);
    }
}

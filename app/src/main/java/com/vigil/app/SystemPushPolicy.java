package com.vigil.app;

/** Pure evaluation of system-level push policy signals. */
record SystemPushPolicy(
        Boolean gmsAvailable,
        Boolean gmsIgnoresDoze,
        Boolean autoSyncEnabled,
        GreezerParser.Report gmsFreezer,
        DeviceIdleParser.DeepDozeInfo deepDoze) {
    static final String GMS_PACKAGE = "com.google.android.gms";

    SystemPushPolicy {
        if (!Boolean.TRUE.equals(gmsAvailable)) {
            gmsIgnoresDoze = null;
            gmsFreezer = null;
        }
    }

    SystemPushPolicy(
            Boolean gmsAvailable,
            Boolean gmsIgnoresDoze,
            Boolean autoSyncEnabled) {
        this(gmsAvailable, gmsIgnoresDoze, autoSyncEnabled, null, null);
    }

    static SystemPushPolicy evaluate(
            Boolean gmsAvailable,
            Boolean gmsIgnoresDoze,
            Boolean autoSyncEnabled) {
        return evaluate(gmsAvailable, gmsIgnoresDoze, autoSyncEnabled, null, null);
    }

    static SystemPushPolicy evaluate(
            Boolean gmsAvailable,
            Boolean gmsIgnoresDoze,
            Boolean autoSyncEnabled,
            GreezerParser.Report gmsFreezer,
            DeviceIdleParser.DeepDozeInfo deepDoze) {
        if (!Boolean.TRUE.equals(gmsAvailable)) {
            return new SystemPushPolicy(gmsAvailable, null, autoSyncEnabled, null, deepDoze);
        }
        return new SystemPushPolicy(Boolean.TRUE, gmsIgnoresDoze, autoSyncEnabled, gmsFreezer, deepDoze);
    }

    boolean autoSyncNeedsAttention() {
        return Boolean.FALSE.equals(autoSyncEnabled);
    }

    boolean hasGmsDozeAnomaly() {
        return Boolean.TRUE.equals(gmsAvailable) && Boolean.FALSE.equals(gmsIgnoresDoze);
    }

    boolean hasGmsFreezerAnomaly() {
        return Boolean.TRUE.equals(gmsAvailable)
                && gmsFreezer != null
                && gmsFreezer.freezeCount() > 0;
    }

    boolean hasDeepDozeAnomaly() {
        return deepDoze != null && deepDoze.isAggressive();
    }

    boolean hasAnySystemAnomaly() {
        return hasGmsDozeAnomaly() || hasGmsFreezerAnomaly() || hasDeepDozeAnomaly();
    }

    boolean hasDiagnosticDumpSignals() {
        return gmsFreezer != null || deepDoze != null;
    }

    SystemPushPolicy withoutDiagnosticDumpSignals() {
        if (!hasDiagnosticDumpSignals()) return this;
        return new SystemPushPolicy(gmsAvailable, gmsIgnoresDoze, autoSyncEnabled, null, null);
    }

    SystemPushPolicy withDiagnosticSignals(
            GreezerParser.Report freezer,
            DeviceIdleParser.DeepDozeInfo doze) {
        if (!Boolean.TRUE.equals(gmsAvailable)) {
            return new SystemPushPolicy(gmsAvailable, null, autoSyncEnabled, null, doze);
        }
        return new SystemPushPolicy(Boolean.TRUE, gmsIgnoresDoze, autoSyncEnabled, freezer, doze);
    }
}

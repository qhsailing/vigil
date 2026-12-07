package com.vigil.app;

import java.util.regex.Pattern;

/** Pure evaluation of system-level push policy signals. */
record SystemPushPolicy(
        Boolean gmsAvailable,
        Boolean gmsInSystemList,
        Boolean gmsIgnoresDoze,
        Boolean autoSyncEnabled,
        ProcWhitelistState gmsProcWhitelist,
        boolean gmsProcWhitelistFromDump,
        GreezerParser.Report gmsFreezer,
        DeviceIdleParser.DeepDozeInfo deepDoze) {
    static final String GMS_PACKAGE = "com.google.android.gms";
    static final String GMS_PERSISTENT_PROCESS = "com.google.android.gms.persistent";
    private static final Pattern PROC_SPLIT = Pattern.compile("[,;\\s]+");

    enum ProcWhitelistState {
        UNKNOWN,
        INCLUDES_MAIN_GMS,
        LEGACY_PERSISTENT_ONLY,
        OMITS_GMS
    }

    enum GmsHintKind {
        NONE,
        FREEZER_ACTIVE,
        LEGACY_PROC_WHITELIST,
        STOCK_NOT_LISTED
    }

    SystemPushPolicy {
        gmsProcWhitelist = gmsProcWhitelist == null ? ProcWhitelistState.UNKNOWN : gmsProcWhitelist;
        if (gmsProcWhitelist == ProcWhitelistState.UNKNOWN) {
            gmsProcWhitelistFromDump = false;
        }
    }

    SystemPushPolicy(
            Boolean gmsAvailable,
            Boolean gmsInSystemList,
            Boolean gmsIgnoresDoze,
            Boolean autoSyncEnabled) {
        this(gmsAvailable, gmsInSystemList, gmsIgnoresDoze, autoSyncEnabled,
                ProcWhitelistState.UNKNOWN, false, null, null);
    }

    SystemPushPolicy(
            Boolean gmsAvailable,
            Boolean gmsInSystemList,
            Boolean gmsIgnoresDoze,
            Boolean autoSyncEnabled,
            ProcWhitelistState gmsProcWhitelist,
            GreezerParser.Report gmsFreezer,
            DeviceIdleParser.DeepDozeInfo deepDoze) {
        this(gmsAvailable, gmsInSystemList, gmsIgnoresDoze, autoSyncEnabled,
                gmsProcWhitelist, false, gmsFreezer, deepDoze);
    }

    static SystemPushPolicy evaluate(
            Boolean gmsAvailable,
            String rawWhitelist,
            Boolean gmsIgnoresDoze,
            Boolean autoSyncEnabled) {
        return evaluate(gmsAvailable, rawWhitelist, gmsIgnoresDoze, autoSyncEnabled,
                null, false, null, null);
    }

    static SystemPushPolicy evaluate(
            Boolean gmsAvailable,
            String rawWhitelist,
            Boolean gmsIgnoresDoze,
            Boolean autoSyncEnabled,
            String rawProcWhitelist,
            GreezerParser.Report gmsFreezer,
            DeviceIdleParser.DeepDozeInfo deepDoze) {
        return evaluate(gmsAvailable, rawWhitelist, gmsIgnoresDoze, autoSyncEnabled,
                rawProcWhitelist, false, gmsFreezer, deepDoze);
    }

    static SystemPushPolicy evaluate(
            Boolean gmsAvailable,
            String rawWhitelist,
            Boolean gmsIgnoresDoze,
            Boolean autoSyncEnabled,
            String rawProcWhitelist,
            boolean procWhitelistFromDump,
            GreezerParser.Report gmsFreezer,
            DeviceIdleParser.DeepDozeInfo deepDoze) {
        if (!Boolean.TRUE.equals(gmsAvailable)) {
            return new SystemPushPolicy(
                    gmsAvailable, null, null, autoSyncEnabled,
                    ProcWhitelistState.UNKNOWN, false, null, deepDoze);
        }
        Boolean inList = rawWhitelist == null
                ? null
                : PackageList.parse(rawWhitelist).contains(GMS_PACKAGE);
        ProcWhitelistState procState = parseProcWhitelist(rawProcWhitelist);
        return new SystemPushPolicy(
                Boolean.TRUE, inList, gmsIgnoresDoze, autoSyncEnabled,
                procState, procWhitelistFromDump && procState != ProcWhitelistState.UNKNOWN,
                gmsFreezer, deepDoze);
    }

    static ProcWhitelistState parseProcWhitelist(String raw) {
        if (raw == null || raw.trim().isEmpty()) return ProcWhitelistState.UNKNOWN;
        boolean sawEntry = false;
        boolean sawPersistent = false;
        for (String token : PROC_SPLIT.split(raw)) {
            String item = token.trim();
            if (item.isEmpty()) continue;
            sawEntry = true;
            if (GMS_PACKAGE.equals(item)) return ProcWhitelistState.INCLUDES_MAIN_GMS;
            if (GMS_PERSISTENT_PROCESS.equals(item)) sawPersistent = true;
        }
        if (!sawEntry) return ProcWhitelistState.UNKNOWN;
        return sawPersistent ? ProcWhitelistState.LEGACY_PERSISTENT_ONLY : ProcWhitelistState.OMITS_GMS;
    }

    GmsHintKind gmsHintKind() {
        if (!Boolean.TRUE.equals(gmsAvailable)) return GmsHintKind.NONE;
        if (gmsFreezer != null && gmsFreezer.freezeCount() > 0) return GmsHintKind.FREEZER_ACTIVE;
        if (Boolean.FALSE.equals(gmsInSystemList)
                && gmsProcWhitelist == ProcWhitelistState.LEGACY_PERSISTENT_ONLY) {
            return GmsHintKind.LEGACY_PROC_WHITELIST;
        }
        if (Boolean.FALSE.equals(gmsInSystemList)) return GmsHintKind.STOCK_NOT_LISTED;
        return GmsHintKind.NONE;
    }

    boolean hasDiagnosticDumpSignals() {
        return gmsFreezer != null || deepDoze != null || gmsProcWhitelistFromDump;
    }

    SystemPushPolicy withoutDiagnosticDumpSignals() {
        if (!hasDiagnosticDumpSignals()) return this;
        ProcWhitelistState strippedProc = gmsProcWhitelistFromDump
                ? ProcWhitelistState.UNKNOWN
                : gmsProcWhitelist;
        return new SystemPushPolicy(
                gmsAvailable, gmsInSystemList, gmsIgnoresDoze, autoSyncEnabled,
                strippedProc, false, null, null);
    }

    SystemPushPolicy withDiagnosticOverlays(
            ProcWhitelistState procFromDump,
            GreezerParser.Report freezer,
            DeviceIdleParser.DeepDozeInfo doze) {
        return withDiagnosticOverlays(
                procFromDump != null, procFromDump,
                true, freezer,
                true, doze);
    }

    SystemPushPolicy withDiagnosticOverlays(
            boolean applyProcFromDump,
            ProcWhitelistState procFromDump,
            boolean applyFreezer,
            GreezerParser.Report freezer,
            boolean applyDeepDoze,
            DeviceIdleParser.DeepDozeInfo doze) {
        DeviceIdleParser.DeepDozeInfo nextDoze = applyDeepDoze ? doze : this.deepDoze;
        if (!Boolean.TRUE.equals(gmsAvailable)) {
            return new SystemPushPolicy(
                    gmsAvailable, null, null, autoSyncEnabled,
                    ProcWhitelistState.UNKNOWN, false, null, nextDoze);
        }
        ProcWhitelistState nextProc = this.gmsProcWhitelist;
        boolean nextProcFromDump = this.gmsProcWhitelistFromDump;
        if (applyProcFromDump && (this.gmsProcWhitelist == ProcWhitelistState.UNKNOWN || this.gmsProcWhitelistFromDump)) {
            ProcWhitelistState normalized = procFromDump == null ? ProcWhitelistState.UNKNOWN : procFromDump;
            nextProc = normalized;
            nextProcFromDump = normalized != ProcWhitelistState.UNKNOWN;
        }
        GreezerParser.Report nextFreezer = applyFreezer ? freezer : this.gmsFreezer;
        return new SystemPushPolicy(
                Boolean.TRUE, gmsInSystemList, gmsIgnoresDoze, autoSyncEnabled,
                nextProc, nextProcFromDump, nextFreezer, nextDoze);
    }

    boolean shouldShowGmsListNote() {
        return gmsHintKind() != GmsHintKind.NONE;
    }

    boolean autoSyncNeedsAttention() {
        return Boolean.FALSE.equals(autoSyncEnabled);
    }
}

package com.vigil.app;

/** Pure evaluation of system-level push policy signals. */
record SystemPushPolicy(
        Boolean gmsAvailable,
        Boolean gmsInSystemList,
        Boolean gmsIgnoresDoze,
        Boolean autoSyncEnabled) {
    static final String GMS_PACKAGE = "com.google.android.gms";

    static SystemPushPolicy evaluate(
            Boolean gmsAvailable,
            String rawWhitelist,
            Boolean gmsIgnoresDoze,
            Boolean autoSyncEnabled) {
        if (!Boolean.TRUE.equals(gmsAvailable)) {
            return new SystemPushPolicy(gmsAvailable, null, null, autoSyncEnabled);
        }
        Boolean inList = rawWhitelist == null
                ? null
                : PackageList.parse(rawWhitelist).contains(GMS_PACKAGE);
        return new SystemPushPolicy(Boolean.TRUE, inList, gmsIgnoresDoze, autoSyncEnabled);
    }

    boolean shouldShowGmsListNote() {
        return Boolean.FALSE.equals(gmsInSystemList);
    }

    boolean autoSyncNeedsAttention() {
        return Boolean.FALSE.equals(autoSyncEnabled);
    }
}

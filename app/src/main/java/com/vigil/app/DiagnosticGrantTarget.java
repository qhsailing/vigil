package com.vigil.app;

import java.util.Locale;

/** A one-time grant can target only this package in its actual Binder caller's profile. */
final class DiagnosticGrantTarget {
    static final String RESTRICTED_SETTINGS_OP = "ACCESS_RESTRICTED_SETTINGS";
    static final String RESTRICTED_SETTINGS_OPSTR = "android:access_restricted_settings";
    static final String USAGE_STATS_OP = "GET_USAGE_STATS";
    static final String SHIZUKU_DOWNLOAD_URL_EN = "https://shizuku.rikka.app/download/";
    static final String SHIZUKU_DOWNLOAD_URL_ZH_HANS = "https://shizuku.rikka.app/zh-hans/download/";
    static final String SHIZUKU_DOWNLOAD_URL_ZH_HANT = "https://shizuku.rikka.app/zh-hant/download/";
    private static final int APP_OP_MODE_IGNORED = 1;
    private static final int APP_OP_MODE_ERRORED = 2;

    static int userForUid(int uid) {
        int appId = uid % 100000;
        if (uid < 0 || appId < 10000 || appId > 19999) throw new SecurityException("Application caller required");
        return uid / 100000;
    }

    static void requireOwnPackage(String packages, int uid) {
        if (packages != null) for (String line : packages.split("\r?\n")) {
            if (line.trim().equals("package:" + BuildConfig.APPLICATION_ID + " uid:" + uid)) return;
        }
        throw new SecurityException("Caller does not own this application");
    }

    static String[] grantPermissionCommand(String user, String permission) {
        return new String[]{"/system/bin/pm", "grant", "--user", user, BuildConfig.APPLICATION_ID, permission};
    }

    static String[] restrictedSettingsCommand(String user) {
        return new String[]{"/system/bin/cmd", "appops", "set", "--user", user,
                BuildConfig.APPLICATION_ID, RESTRICTED_SETTINGS_OP, "allow"};
    }

    static String[] usageStatsCommand(String user) {
        return new String[]{"/system/bin/cmd", "appops", "set", "--user", user,
                BuildConfig.APPLICATION_ID, USAGE_STATS_OP, "allow"};
    }

    static String adbGrantCommands(int userId) {
        if (userId < 0) throw new IllegalArgumentException("Invalid user");
        String user = Integer.toString(userId);
        StringBuilder commands = new StringBuilder("adb shell \"");
        appendDeviceCommand(commands, grantPermissionCommand(user, DirectGmsAccess.DUMP)).append(" && ");
        appendDeviceCommand(commands, grantPermissionCommand(user, DirectGmsAccess.USAGE)).append(" && (");
        appendDeviceCommand(commands, restrictedSettingsCommand(user)).append(" || true) && ");
        appendDeviceCommand(commands, usageStatsCommand(user)).append('"');
        return commands.toString();
    }

    /**
     * Builds a cross-platform single-line ADB command (no host-shell variable or quote expansions)
     * that invokes {@link GmsGuardAdbHelper} via {@code app_process} for a best-effort append of
     * only {@code com.google.android.gms} to HyperOS's {@code MILLET_NO_RESTRICT_APP} for
     * {@code userId}. Reports a clear error if Vigil is not installed for that user, preserves
     * existing entries verbatim, no-ops when already listed, and shrinks (though cannot eliminate,
     * as Android {@code Settings.System} has no atomic CAS API) concurrent-write races via a
     * pre-write re-read.
     */
    static String adbGmsGuardCommand(int userId) {
        GmsGuardAdbHelper.validateUserId(userId);
        String user = Integer.toString(userId);
        return "adb shell \"(pm path --user " + user + " " + BuildConfig.APPLICATION_ID
                + " | grep -Fq package:/ || (echo VIGIL_GMS_GUARD_ERROR: " + BuildConfig.APPLICATION_ID
                + " not found for user " + user + " && false))"
                + " && (pm path --user " + user + " " + BuildConfig.APPLICATION_ID
                + " | grep -F package:/ | head -n 1 | sed s/package:/CLASSPATH=/ | grep -F CLASSPATH=/"
                + " && echo app_process /system/bin " + GmsGuardAdbHelper.HELPER_CLASS + " " + user
                + " || echo false) | xargs env\"";
    }

    private static StringBuilder appendDeviceCommand(StringBuilder out, String[] command) {
        for (int i = 0; i < command.length; i++) {
            String part = command[i];
            if (i == 0 && part.startsWith("/system/bin/")) {
                part = part.substring("/system/bin/".length());
            }
            if (i > 0) out.append(' ');
            out.append(part);
        }
        return out;
    }

    static boolean isRestrictedSettingsModeDenied(int mode) {
        return mode == APP_OP_MODE_IGNORED || mode == APP_OP_MODE_ERRORED;
    }

    static String shizukuDownloadUrl(Locale locale) {
        if (locale == null || !"zh".equalsIgnoreCase(locale.getLanguage())) {
            return SHIZUKU_DOWNLOAD_URL_EN;
        }
        String script = locale.getScript();
        if ("Hant".equalsIgnoreCase(script)) return SHIZUKU_DOWNLOAD_URL_ZH_HANT;
        if ("Hans".equalsIgnoreCase(script)) return SHIZUKU_DOWNLOAD_URL_ZH_HANS;
        String country = locale.getCountry();
        if ("TW".equalsIgnoreCase(country) || "HK".equalsIgnoreCase(country) || "MO".equalsIgnoreCase(country)) {
            return SHIZUKU_DOWNLOAD_URL_ZH_HANT;
        }
        return SHIZUKU_DOWNLOAD_URL_ZH_HANS;
    }
    private DiagnosticGrantTarget() { }
}

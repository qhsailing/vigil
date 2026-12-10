package com.vigil.app;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Process;
import android.provider.Settings;

/** HyperOS/MIUI settings deep links with safe Android fallbacks. */
public final class HyperOsSettings {
    private static final String SECURITY_CENTER = "com.miui.securitycenter";
    private static final String ACTION_APP_DETAILS = "miui.intent.action.APP_MANAGER_APPLICATION_DETAIL";
    static final String ACTION_OPTIMIZE_MANAGE_SETTINGS = "miui.intent.action.OPTIMIZE_MANAGE_SETTINGS";

    private HyperOsSettings() {}

    public static boolean openLockedAppsSettings(Context context) {
        Intent intent = new Intent(ACTION_OPTIMIZE_MANAGE_SETTINGS)
                .setPackage(SECURITY_CENTER)
                .addCategory(Intent.CATEGORY_DEFAULT);
        return launch(context, intent);
    }

    static Intent createSyncSettingsIntent() {
        return new Intent(Settings.ACTION_SYNC_SETTINGS).addCategory(Intent.CATEGORY_DEFAULT);
    }

    public static boolean openSyncSettings(Context context) {
        return launch(context, createSyncSettingsIntent());
    }

    static Intent createInternetPanelIntent() {
        return new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                .addCategory(Intent.CATEGORY_DEFAULT);
    }

    static Intent createWirelessSettingsIntent() {
        return new Intent(Settings.ACTION_WIRELESS_SETTINGS).addCategory(Intent.CATEGORY_DEFAULT);
    }

    static Intent createWifiSettingsIntent() {
        return new Intent(Settings.ACTION_WIFI_SETTINGS).addCategory(Intent.CATEGORY_DEFAULT);
    }

    static Intent createVpnSettingsIntent() {
        return new Intent(Settings.ACTION_VPN_SETTINGS).addCategory(Intent.CATEGORY_DEFAULT);
    }

    public static boolean openWirelessSettings(Context context) {
        return launch(context, createInternetPanelIntent())
                || launch(context, createWifiSettingsIntent())
                || launch(context, createWirelessSettingsIntent());
    }

    public static boolean openVpnSettings(Context context) {
        return launch(context, createVpnSettingsIntent())
                || openWirelessSettings(context);
    }

    static boolean isPackageInstalled(Context context, String packageName) {
        if (context == null || !PackageList.validPackage(packageName)) return false;
        try {
            context.getPackageManager().getApplicationInfo(
                    packageName, PackageManager.ApplicationInfoFlags.of(0));
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    public static boolean openGmsSettings(Context context) {
        return openGmsSettings(context, isPackageInstalled(context, SystemPushPolicy.GMS_PACKAGE));
    }

    static boolean openGmsSettings(Context context, boolean gmsPackageInstalled) {
        if (gmsPackageInstalled && openApplicationSettings(context, SystemPushPolicy.GMS_PACKAGE)) {
            return true;
        }
        return openSyncSettings(context);
    }

    public static boolean openGmsBatterySettings(Context context) {
        return openGmsBatterySettings(context, isPackageInstalled(context, SystemPushPolicy.GMS_PACKAGE));
    }

    static boolean openGmsBatterySettings(Context context, boolean gmsPackageInstalled) {
        if (gmsPackageInstalled && openBatterySettings(context, SystemPushPolicy.GMS_PACKAGE)) {
            return true;
        }
        return openSyncSettings(context);
    }

    static Intent createBatteryOptimizationSettingsIntent() {
        return new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                .addCategory(Intent.CATEGORY_DEFAULT);
    }

    /**
     * Opens Android's standard battery-optimization exemption list first so HyperOS builds that
     * hide Play services' per-app battery toggle still expose Doze exemption management, falling
     * back to Android's standard app details page rather than MIUI's PowerDetailActivity.
     */
    public static boolean openGmsDozeExemptionSettings(Context context) {
        return openGmsDozeExemptionSettings(context, isPackageInstalled(context, SystemPushPolicy.GMS_PACKAGE));
    }

    static boolean openGmsDozeExemptionSettings(Context context, boolean gmsPackageInstalled) {
        if (!gmsPackageInstalled) {
            return openSyncSettings(context);
        }
        return launch(context, createBatteryOptimizationSettingsIntent())
                || launch(context, createApplicationDetailsIntent(SystemPushPolicy.GMS_PACKAGE));
    }

    /** Returns the target application's standard launcher intent, or {@code null} if non-launchable. */
    static Intent createLaunchApplicationIntent(Context context, String packageName) {
        if (context == null || !PackageList.validPackage(packageName)) return null;
        try {
            return context.getPackageManager().getLaunchIntentForPackage(packageName);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public static boolean openTargetApplication(Context context, String packageName) {
        Intent launchIntent = createLaunchApplicationIntent(context, packageName);
        return launchIntent != null && launch(context, launchIntent);
    }

    /**
     * Opens the selected application's own settings, including the vendor battery,
     * notifications and Autostart controls when that ROM exposes them there.
     * There is no reliable public per-app Autostart-only intent. Never fall back
     * to a global application list and make the user find the package again.
     */
    public static boolean openApplicationSettings(Context context, String packageName) {
        if (!PackageList.validPackage(packageName)) return false;
        if (launch(context, createHyperOsApplicationDetailsIntent(
                packageName, Process.myUid() / 100000))) return true;
        return launch(context, createApplicationDetailsIntent(packageName));
    }

    public static boolean openNotificationSettings(Context context, String packageName) {
        requirePackage(packageName);
        return launch(context, new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) || openApplicationSettings(context, packageName);
    }

    public static boolean openBatterySettings(Context context, String packageName) {
        requirePackage(packageName);
        Intent intent = new Intent().setComponent(new ComponentName(SECURITY_CENTER,
                "com.miui.powercenter.legacypowerrank.PowerDetailActivity"))
                .putExtra("package_name", packageName).putExtra("package_label", packageName)
                .putExtra("uid", packageUid(context, packageName));
        return launch(context, intent) || openApplicationSettings(context, packageName);
    }
    private static int packageUid(Context context, String packageName) {
        try {
            return context.getPackageManager().getApplicationInfo(
                    packageName, PackageManager.ApplicationInfoFlags.of(0)).uid;
        } catch (PackageManager.NameNotFoundException e) { return -1; }
    }

    /** Standard Android fallback retains the exact selected package. */
    public static Intent createApplicationDetailsIntent(String packageName) {
        requirePackage(packageName);
        Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null));
        details.addCategory(Intent.CATEGORY_DEFAULT);
        return details;
    }

    static Intent createHyperOsApplicationDetailsIntent(String packageName, int userId) {
        requirePackage(packageName);
        if (userId < 0) throw new IllegalArgumentException("Invalid Android user");
        // Xiaomi's app-manager details activity reads package_name and USER_ID.
        // It is also used by current HyperOS ApplicationsDetailsFragment builds.
        return new Intent(ACTION_APP_DETAILS)
                .setComponent(new ComponentName(SECURITY_CENTER,
                        "com.miui.appmanager.ApplicationsDetailsActivity"))
                .putExtra("package_name", packageName)
                .putExtra("miui.intent.extra.USER_ID", userId);
    }

    private static void requirePackage(String packageName) {
        if (!PackageList.validPackage(packageName)) {
            throw new IllegalArgumentException("Invalid application package");
        }
    }

    private static boolean launch(Context context, Intent intent) {
        try {
            if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            // Package visibility can hide a resolvable settings activity. Attempt
            // the launch directly and handle missing/non-exported OEM pages.
            context.startActivity(intent);
            UpdateRuntime.notifyOutboundNavigation();
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}

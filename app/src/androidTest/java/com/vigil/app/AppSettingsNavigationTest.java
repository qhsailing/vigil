package com.vigil.app;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.provider.Settings;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class AppSettingsNavigationTest {
    @Test public void androidDetailsTargetsTheSelectedPackage() {
        Intent first = HyperOsSettings.createApplicationDetailsIntent("com.whatsapp");
        Intent second = HyperOsSettings.createApplicationDetailsIntent("org.example.messaging");
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, first.getAction());
        assertEquals("package:com.whatsapp", first.getDataString());
        assertEquals("package:org.example.messaging", second.getDataString());
        assertNotEquals(first.getData(), second.getData());
    }

    @Test public void hyperOsDetailsPinsTheApplicationAndUser() {
        Intent intent = HyperOsSettings.createHyperOsApplicationDetailsIntent("com.whatsapp", 10);
        assertEquals("miui.intent.action.APP_MANAGER_APPLICATION_DETAIL", intent.getAction());
        assertEquals("com.miui.securitycenter", intent.getComponent().getPackageName());
        assertEquals("com.miui.appmanager.ApplicationsDetailsActivity",
                intent.getComponent().getClassName());
        assertEquals("com.whatsapp", intent.getStringExtra("package_name"));
        assertEquals(10, intent.getIntExtra("miui.intent.extra.USER_ID", -1));
    }

    @Test public void blockedVendorPageFallsBackToTheSameApplication() {
        RecordingContext context = new RecordingContext(false);
        assertTrue(HyperOsSettings.openApplicationSettings(context, "com.whatsapp"));
        assertEquals(2, context.attempts.size());
        Intent fallback = context.attempts.get(1);
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, fallback.getAction());
        assertEquals("package:com.whatsapp", fallback.getDataString());
        assertTrue((fallback.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
    }

    @Test public void unavailablePagesNeverOpenAGlobalApplicationList() {
        RecordingContext context = new RecordingContext(true);
        assertFalse(HyperOsSettings.openApplicationSettings(context, "com.whatsapp"));
        assertEquals(2, context.attempts.size());
        for (Intent attempted : context.attempts) {
            assertNotEquals(Settings.ACTION_APPLICATION_SETTINGS, attempted.getAction());
            assertNotEquals("miui.intent.action.OP_AUTO_START", attempted.getAction());
            assertNotEquals(HyperOsSettings.ACTION_OPTIMIZE_MANAGE_SETTINGS, attempted.getAction());
        }
    }

    @Test public void malformedPackagesCannotOpenAnUnrelatedSettingsScreen() {
        RecordingContext context = new RecordingContext(false);
        assertFalse(HyperOsSettings.openApplicationSettings(context, null));
        assertFalse(HyperOsSettings.openApplicationSettings(context, ""));
        assertFalse(HyperOsSettings.openApplicationSettings(context, "com.whatsapp/other"));
        assertFalse(HyperOsSettings.openApplicationSettings(context, "com.whatsapp?other"));
        assertTrue(context.attempts.isEmpty());
    }

    @Test public void notificationRouteTargetsTheChosenPackage() {
        RecordingContext context = new RecordingContext(false);
        assertTrue(HyperOsSettings.openNotificationSettings(context, "com.whatsapp"));
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, context.attempts.get(0).getAction());
        assertEquals("com.whatsapp", context.attempts.get(0).getStringExtra(Settings.EXTRA_APP_PACKAGE));
    }
    @Test public void batteryRouteFallsBackToChosenAppRatherThanGeneralList() {
        RecordingContext context = new RecordingContext(false);
        assertTrue(HyperOsSettings.openBatterySettings(context, "com.android.settings"));
        assertEquals("com.android.settings", context.attempts.get(0).getStringExtra("package_name"));
        assertEquals("package:com.android.settings", context.attempts.get(context.attempts.size()-1).getDataString());
    }

    @Test public void lockedAppsRouteTargetsSecurityCenterOptimizeSettings() {
        RecordingContext context = new RecordingContext(false);
        assertTrue(HyperOsSettings.openLockedAppsSettings(context));
        assertEquals(1, context.attempts.size());
        Intent launched = context.attempts.get(0);
        assertEquals(HyperOsSettings.ACTION_OPTIMIZE_MANAGE_SETTINGS, launched.getAction());
        assertEquals("com.miui.securitycenter", launched.getPackage());
        assertTrue(launched.hasCategory(Intent.CATEGORY_DEFAULT));
        assertTrue((launched.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
    }

    @Test public void unavailableLockedAppsRouteReturnsFalseWithoutFallback() {
        RecordingContext context = new RecordingContext(true);
        assertFalse(HyperOsSettings.openLockedAppsSettings(context));
        assertEquals(1, context.attempts.size());
        assertEquals(HyperOsSettings.ACTION_OPTIMIZE_MANAGE_SETTINGS, context.attempts.get(0).getAction());
    }

    @Test public void syncSettingsRouteTargetsSystemSyncScreenAndReturnsFalseWhenUnavailable() {
        RecordingContext available = new RecordingContext(false);
        assertTrue(HyperOsSettings.openSyncSettings(available));
        assertEquals(1, available.attempts.size());
        Intent launched = available.attempts.get(0);
        assertEquals(Settings.ACTION_SYNC_SETTINGS, launched.getAction());
        assertTrue(launched.hasCategory(Intent.CATEGORY_DEFAULT));
        assertTrue((launched.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);

        RecordingContext unavailable = new RecordingContext(true);
        assertFalse(HyperOsSettings.openSyncSettings(unavailable));
        assertEquals(1, unavailable.attempts.size());
        assertEquals(Settings.ACTION_SYNC_SETTINGS, unavailable.attempts.get(0).getAction());
    }

    @Test public void wirelessSettingsRouteFallsBackToWifiAndReturnsFalseWhenUnavailable() {
        RecordingContext direct = new RecordingContext(false);
        assertTrue(HyperOsSettings.openWirelessSettings(direct));
        assertEquals(1, direct.attempts.size());
        assertEquals(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, direct.attempts.get(0).getAction());
        assertTrue(direct.attempts.get(0).hasCategory(Intent.CATEGORY_DEFAULT));

        RecordingContext wifiFallback = new RecordingContext(false, Settings.Panel.ACTION_INTERNET_CONNECTIVITY);
        assertTrue(HyperOsSettings.openWirelessSettings(wifiFallback));
        assertEquals(2, wifiFallback.attempts.size());
        assertEquals(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, wifiFallback.attempts.get(0).getAction());
        assertEquals(Settings.ACTION_WIFI_SETTINGS, wifiFallback.attempts.get(1).getAction());

        RecordingContext wirelessFallback = new RecordingContext(
                false, Settings.Panel.ACTION_INTERNET_CONNECTIVITY, Settings.ACTION_WIFI_SETTINGS);
        assertTrue(HyperOsSettings.openWirelessSettings(wirelessFallback));
        assertEquals(3, wirelessFallback.attempts.size());
        assertEquals(Settings.ACTION_WIRELESS_SETTINGS, wirelessFallback.attempts.get(2).getAction());

        RecordingContext unavailable = new RecordingContext(true);
        assertFalse(HyperOsSettings.openWirelessSettings(unavailable));
        assertEquals(3, unavailable.attempts.size());
        assertEquals(Settings.ACTION_WIRELESS_SETTINGS, unavailable.attempts.get(2).getAction());
    }

    @Test public void vpnSettingsRoutePrefersVpnAndFallsBackToWirelessSettings() {
        RecordingContext direct = new RecordingContext(false);
        assertTrue(HyperOsSettings.openVpnSettings(direct));
        assertEquals(1, direct.attempts.size());
        assertEquals(Settings.ACTION_VPN_SETTINGS, direct.attempts.get(0).getAction());

        RecordingContext fallback = new RecordingContext(false, Settings.ACTION_VPN_SETTINGS);
        assertTrue(HyperOsSettings.openVpnSettings(fallback));
        assertEquals(2, fallback.attempts.size());
        assertEquals(Settings.ACTION_VPN_SETTINGS, fallback.attempts.get(0).getAction());
        assertEquals(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, fallback.attempts.get(1).getAction());

        RecordingContext unavailable = new RecordingContext(true);
        assertFalse(HyperOsSettings.openVpnSettings(unavailable));
        assertEquals(4, unavailable.attempts.size());
        assertEquals(Settings.ACTION_VPN_SETTINGS, unavailable.attempts.get(0).getAction());
        assertEquals(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, unavailable.attempts.get(1).getAction());
        assertEquals(Settings.ACTION_WIFI_SETTINGS, unavailable.attempts.get(2).getAction());
        assertEquals(Settings.ACTION_WIRELESS_SETTINGS, unavailable.attempts.get(3).getAction());
    }

    @Test public void gmsSettingsAndBatteryRoutesFallBackToSyncSettingsWhenPackageAbsentOrBlocked() {
        RecordingContext installedApp = new RecordingContext(false);
        assertTrue(HyperOsSettings.openGmsSettings(installedApp, true));
        assertEquals(2, installedApp.attempts.size());
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, installedApp.attempts.get(1).getAction());
        assertEquals("package:" + SystemPushPolicy.GMS_PACKAGE, installedApp.attempts.get(1).getDataString());

        RecordingContext installedBlocked = new RecordingContext(false, Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        assertTrue(HyperOsSettings.openGmsSettings(installedBlocked, true));
        assertEquals(Settings.ACTION_SYNC_SETTINGS,
                installedBlocked.attempts.get(installedBlocked.attempts.size() - 1).getAction());

        RecordingContext missingApp = new RecordingContext(false);
        assertTrue(HyperOsSettings.openGmsSettings(missingApp, false));
        assertEquals(1, missingApp.attempts.size());
        assertEquals(Settings.ACTION_SYNC_SETTINGS, missingApp.attempts.get(0).getAction());

        RecordingContext installedBattery = new RecordingContext(false);
        assertTrue(HyperOsSettings.openGmsBatterySettings(installedBattery, true));
        assertEquals(SystemPushPolicy.GMS_PACKAGE, installedBattery.attempts.get(0).getStringExtra("package_name"));
        assertEquals("package:" + SystemPushPolicy.GMS_PACKAGE,
                installedBattery.attempts.get(installedBattery.attempts.size() - 1).getDataString());

        RecordingContext missingBattery = new RecordingContext(false);
        assertTrue(HyperOsSettings.openGmsBatterySettings(missingBattery, false));
        assertEquals(1, missingBattery.attempts.size());
        assertEquals(Settings.ACTION_SYNC_SETTINGS, missingBattery.attempts.get(0).getAction());

        RecordingContext installedDoze = new RecordingContext(false);
        assertTrue(HyperOsSettings.openGmsDozeExemptionSettings(installedDoze, true));
        assertEquals(1, installedDoze.attempts.size());
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, installedDoze.attempts.get(0).getAction());

        RecordingContext blockedDoze = new RecordingContext(false, Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
        assertTrue(HyperOsSettings.openGmsDozeExemptionSettings(blockedDoze, true));
        assertEquals(2, blockedDoze.attempts.size());
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, blockedDoze.attempts.get(0).getAction());
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, blockedDoze.attempts.get(1).getAction());
        assertEquals("package:" + SystemPushPolicy.GMS_PACKAGE, blockedDoze.attempts.get(1).getDataString());

        RecordingContext blockedDozeAll = new RecordingContext(
                false,
                Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        assertFalse(HyperOsSettings.openGmsDozeExemptionSettings(blockedDozeAll, true));
        assertEquals(2, blockedDozeAll.attempts.size());

        RecordingContext missingDoze = new RecordingContext(false);
        assertTrue(HyperOsSettings.openGmsDozeExemptionSettings(missingDoze, false));
        assertEquals(1, missingDoze.attempts.size());
        assertEquals(Settings.ACTION_SYNC_SETTINGS, missingDoze.attempts.get(0).getAction());
    }

    @Test public void targetApplicationLaunchRouteValidatesPackageAndHandlesMissingLauncherIntent() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertNull(HyperOsSettings.createLaunchApplicationIntent(null, context.getPackageName()));
        assertNull(HyperOsSettings.createLaunchApplicationIntent(context, null));
        assertNull(HyperOsSettings.createLaunchApplicationIntent(context, ""));
        assertNull(HyperOsSettings.createLaunchApplicationIntent(context, "bad/pkg"));
        assertNull(HyperOsSettings.createLaunchApplicationIntent(context, "com.example.definitely.not.installed.app"));

        Intent selfLaunch = HyperOsSettings.createLaunchApplicationIntent(context, context.getPackageName());
        assertNotNull(selfLaunch);
        assertEquals(Intent.ACTION_MAIN, selfLaunch.getAction());
        assertNotNull(selfLaunch.getComponent());
        assertEquals(context.getPackageName(), selfLaunch.getComponent().getPackageName());

        RecordingContext recording = new RecordingContext(false);
        assertFalse(HyperOsSettings.openTargetApplication(recording, null));
        assertFalse(HyperOsSettings.openTargetApplication(recording, "bad/pkg"));
        assertFalse(HyperOsSettings.openTargetApplication(recording, "com.example.definitely.not.installed.app"));
        assertTrue(recording.attempts.isEmpty());
    }

    private static final class RecordingContext extends ContextWrapper {
        final List<Intent> attempts = new ArrayList<>();
        final boolean rejectFallback;
        final Set<String> rejectActions;

        RecordingContext(boolean rejectFallback, String... rejectActions) {
            super(InstrumentationRegistry.getInstrumentation().getTargetContext());
            this.rejectFallback = rejectFallback;
            this.rejectActions = new HashSet<>(Arrays.asList(rejectActions));
        }

        @Override public void startActivity(Intent intent) {
            attempts.add(new Intent(intent));
            if (intent.getComponent() != null) throw new SecurityException("OEM page is not exported");
            if (rejectFallback || rejectActions.contains(intent.getAction())) {
                throw new ActivityNotFoundException("No matching settings page");
            }
        }
    }
}

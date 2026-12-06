package com.vigil.app;

import android.content.ActivityNotFoundException;
import android.content.ContextWrapper;
import android.content.Intent;
import android.provider.Settings;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.List;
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

    private static final class RecordingContext extends ContextWrapper {
        final List<Intent> attempts = new ArrayList<>();
        final boolean rejectFallback;

        RecordingContext(boolean rejectFallback) {
            super(InstrumentationRegistry.getInstrumentation().getTargetContext());
            this.rejectFallback = rejectFallback;
        }

        @Override public void startActivity(Intent intent) {
            attempts.add(new Intent(intent));
            if (intent.getComponent() != null) throw new SecurityException("OEM page is not exported");
            if (rejectFallback) throw new ActivityNotFoundException("No per-app settings page");
        }
    }
}

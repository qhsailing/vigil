package com.vigil.app;

import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

public class DiagnosticGrantTargetTest {
    @Test public void callerProfileIsDerivedFromActualUid() {
        assertEquals(0, DiagnosticGrantTarget.userForUid(10234));
        assertEquals(999, DiagnosticGrantTarget.userForUid(99910234));
    }
    @Test public void privilegedSandboxAndIsolatedCallersAreRejected() {
        for (int uid : new int[]{-1,0,1000,2000,9999,20000,99000,99902000}) {
            try { DiagnosticGrantTarget.userForUid(uid); fail("Accepted UID " + uid); }
            catch (SecurityException expected) { }
        }
    }
    @Test public void onlyTheExactPackageCanReceiveGrants() {
        DiagnosticGrantTarget.requireOwnPackage("package:"+BuildConfig.APPLICATION_ID+" uid:10234\n",10234);
        for (String output : new String[]{null,"","package:com.example.other uid:10234", "package:"+BuildConfig.APPLICATION_ID+".fake uid:10234", "prefixpackage:"+BuildConfig.APPLICATION_ID+" uid:10234", "package:"+BuildConfig.APPLICATION_ID+" uid:10235", "package:"+BuildConfig.APPLICATION_ID}) {
            try { DiagnosticGrantTarget.requireOwnPackage(output,10234); fail("Accepted unrelated package/UID"); }
            catch (SecurityException expected) { }
        }
    }
    @Test public void restrictedSettingsGrantTargetsOwnPackageInCallerProfile() {
        assertArrayEquals(
                new String[]{"/system/bin/cmd", "appops", "set", "--user", "0",
                        BuildConfig.APPLICATION_ID, "ACCESS_RESTRICTED_SETTINGS", "allow"},
                DiagnosticGrantTarget.restrictedSettingsCommand("0"));
        assertArrayEquals(
                new String[]{"/system/bin/cmd", "appops", "set", "--user", "999",
                        BuildConfig.APPLICATION_ID, "ACCESS_RESTRICTED_SETTINGS", "allow"},
                DiagnosticGrantTarget.restrictedSettingsCommand("999"));
        assertArrayEquals(
                new String[]{"/system/bin/cmd", "appops", "set", "--user", "0",
                        BuildConfig.APPLICATION_ID, "GET_USAGE_STATS", "allow"},
                DiagnosticGrantTarget.usageStatsCommand("0"));
    }
    @Test public void restrictedSettingsDeniedDetectionMatchesIgnoredAndErroredModes() {
        assertEquals("android:access_restricted_settings", DiagnosticGrantTarget.RESTRICTED_SETTINGS_OPSTR);
        assertFalse(DiagnosticGrantTarget.isRestrictedSettingsModeDenied(0));
        assertTrue(DiagnosticGrantTarget.isRestrictedSettingsModeDenied(1));
        assertTrue(DiagnosticGrantTarget.isRestrictedSettingsModeDenied(2));
        assertFalse(DiagnosticGrantTarget.isRestrictedSettingsModeDenied(3));
    }
    @Test public void adbGrantCommandsMatchCallerProfile() {
        assertArrayEquals(
                new String[]{"/system/bin/pm", "grant", "--user", "0",
                        BuildConfig.APPLICATION_ID, DirectGmsAccess.DUMP},
                DiagnosticGrantTarget.grantPermissionCommand("0", DirectGmsAccess.DUMP));
        String cmd0 = DiagnosticGrantTarget.adbGrantCommands(0);
        assertEquals(
                "adb shell \"pm grant --user 0 " + BuildConfig.APPLICATION_ID + " android.permission.DUMP"
                        + " && pm grant --user 0 " + BuildConfig.APPLICATION_ID + " android.permission.PACKAGE_USAGE_STATS"
                        + " && (cmd appops set --user 0 " + BuildConfig.APPLICATION_ID + " ACCESS_RESTRICTED_SETTINGS allow || true)"
                        + " && cmd appops set --user 0 " + BuildConfig.APPLICATION_ID + " GET_USAGE_STATS allow\"",
                cmd0);
        String cmd999 = DiagnosticGrantTarget.adbGrantCommands(999);
        assertEquals(
                "adb shell \"pm grant --user 999 " + BuildConfig.APPLICATION_ID + " android.permission.DUMP"
                        + " && pm grant --user 999 " + BuildConfig.APPLICATION_ID + " android.permission.PACKAGE_USAGE_STATS"
                        + " && (cmd appops set --user 999 " + BuildConfig.APPLICATION_ID + " ACCESS_RESTRICTED_SETTINGS allow || true)"
                        + " && cmd appops set --user 999 " + BuildConfig.APPLICATION_ID + " GET_USAGE_STATS allow\"",
                cmd999);
        for (String cmd : new String[]{cmd0, cmd999}) {
            assertFalse("ADB command must be a single line", cmd.contains("\n") || cmd.contains("\r"));
            assertFalse("Must not contain host-shell special chars",
                    cmd.contains("$") || cmd.contains("`") || cmd.contains("'") || cmd.contains("\\") || cmd.contains("%"));
            int restrictedIdx = cmd.indexOf("ACCESS_RESTRICTED_SETTINGS allow || true)");
            int usageIdx = cmd.indexOf("GET_USAGE_STATS allow");
            assertTrue("ACCESS_RESTRICTED_SETTINGS must be best-effort and precede GET_USAGE_STATS",
                    restrictedIdx > 0 && usageIdx > restrictedIdx);
        }
        try {
            DiagnosticGrantTarget.adbGrantCommands(-1);
            fail("Accepted negative user ID");
        } catch (IllegalArgumentException expected) { }
    }
    @Test public void adbGmsGuardCommandTargetsCallerProfileAndAvoidsHostShellExpansion() {
        String cmd0 = DiagnosticGrantTarget.adbGmsGuardCommand(0);
        assertEquals(
                "adb shell \"(pm path --user 0 " + BuildConfig.APPLICATION_ID
                        + " | grep -Fq package:/ || (echo VIGIL_GMS_GUARD_ERROR: " + BuildConfig.APPLICATION_ID
                        + " not found for user 0 && false))"
                        + " && (pm path --user 0 " + BuildConfig.APPLICATION_ID
                        + " | grep -F package:/ | head -n 1 | sed s/package:/CLASSPATH=/ | grep -F CLASSPATH=/"
                        + " && echo app_process /system/bin " + GmsGuardAdbHelper.HELPER_CLASS + " 0"
                        + " || echo false) | xargs env\"",
                cmd0);
        String cmd999 = DiagnosticGrantTarget.adbGmsGuardCommand(999);
        assertTrue(cmd999.contains("pm path --user 999 " + BuildConfig.APPLICATION_ID));
        assertTrue(cmd999.contains("not found for user 999"));
        assertTrue(cmd999.contains("app_process /system/bin " + GmsGuardAdbHelper.HELPER_CLASS + " 999"));
        for (String cmd : new String[]{cmd0, cmd999}) {
            assertFalse("ADB command must be a single line", cmd.contains("\n") || cmd.contains("\r"));
            for (String forbidden : new String[]{
                    "$", "`", "'", "\\", "%", "!", "^", ";", ">", "<", "*", "?", "{", "}"}) {
                assertFalse("Must not contain host-shell special char: " + forbidden, cmd.contains(forbidden));
            }
        }
        for (int badUser : new int[]{-1, GmsGuardAdbHelper.MAX_USER_ID + 1}) {
            try {
                DiagnosticGrantTarget.adbGmsGuardCommand(badUser);
                fail("Accepted invalid user ID: " + badUser);
            } catch (IllegalArgumentException expected) { }
        }
    }
    @Test public void shizukuDownloadUrlFollowsLocaleScriptAndRegion() {
        String expectedEn = "https://shizuku.rikka.app/download/";
        String expectedZhHans = "https://shizuku.rikka.app/zh-hans/download/";
        String expectedZhHant = "https://shizuku.rikka.app/zh-hant/download/";
        assertEquals(expectedEn, DiagnosticGrantTarget.shizukuDownloadUrl(null));
        assertEquals(expectedEn, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.US));
        assertEquals(expectedEn, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.JAPAN));
        assertEquals(expectedZhHans, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.CHINESE));
        assertEquals(expectedZhHans, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.SIMPLIFIED_CHINESE));
        assertEquals(expectedZhHans, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-Hans")));
        assertEquals(expectedZhHans, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-SG")));
        assertEquals(expectedZhHans, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-Hans-TW")));
        assertEquals(expectedZhHant, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.TRADITIONAL_CHINESE));
        assertEquals(expectedZhHant, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-Hant")));
        assertEquals(expectedZhHant, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-HK")));
        assertEquals(expectedZhHant, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-MO")));
        assertEquals(expectedZhHant, DiagnosticGrantTarget.shizukuDownloadUrl(Locale.forLanguageTag("zh-Hant-CN")));
        assertTrue(UpdateChecker.isSafeExternalHttpsUrl(expectedEn));
        assertTrue(UpdateChecker.isSafeExternalHttpsUrl(expectedZhHans));
        assertTrue(UpdateChecker.isSafeExternalHttpsUrl(expectedZhHant));
    }
}

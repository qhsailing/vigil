package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class AppDiagnosticsTest {

    @Test
    public void inSystemListFalseAndIgnoresDozeFalseAndUnlockedNeverTriggerNeedsAttention() {
        AutostartStatusReader.Status[] safeAutostart = {
                AutostartStatusReader.Status.ENABLED,
                AutostartStatusReader.Status.UNKNOWN
        };
        Boolean[] safeNotifications = { Boolean.TRUE, null };
        Boolean[] safeStopped = { Boolean.FALSE, null };
        Boolean[] listStates = { Boolean.FALSE, Boolean.TRUE, null };
        Boolean[] dozeStates = { Boolean.FALSE, Boolean.TRUE, null };
        boolean[] fcmFlags = { true, false };

        for (boolean declaresFcm : fcmFlags) {
            FcmAppScanner.AppEntry app = new FcmAppScanner.AppEntry(
                    declaresFcm ? "com.example.fcm" : "com.example.vpn",
                    declaresFcm ? "FCM App" : "VPN App",
                    declaresFcm);
            for (AutostartStatusReader.Status autostart : safeAutostart) {
                for (Boolean notifications : safeNotifications) {
                    for (Boolean stopped : safeStopped) {
                        for (Boolean inSystemList : listStates) {
                            for (Boolean ignoresDoze : dozeStates) {
                                AppDiagnostics row = new AppDiagnostics(
                                        app, autostart, inSystemList, notifications,
                                        ignoresDoze, stopped, Boolean.FALSE, false);
                                assertFalse("Expected neutral row for declaresFcm=" + declaresFcm
                                                + ", autostart=" + autostart
                                                + ", inSystemList=" + inSystemList
                                                + ", ignoresDoze=" + ignoresDoze,
                                        row.needsAttention());
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    public void notificationDeniedForceStoppedAndDisabledOrPartialAutostartTriggerNeedsAttention() {
        FcmAppScanner.AppEntry app = new FcmAppScanner.AppEntry("com.example.mail", "Mail", true);

        AppDiagnostics deniedNotifications = new AppDiagnostics(
                app, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
                Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, false);
        assertTrue(deniedNotifications.needsAttention());

        AppDiagnostics forceStopped = new AppDiagnostics(
                app, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, false);
        assertTrue(forceStopped.needsAttention());

        AppDiagnostics disabledAutostart = new AppDiagnostics(
                app, AutostartStatusReader.Status.DISABLED, Boolean.TRUE,
                Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, false);
        assertTrue(disabledAutostart.needsAttention());

        AppDiagnostics partialAutostart = new AppDiagnostics(
                app, AutostartStatusReader.Status.PARTIAL, Boolean.TRUE,
                Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, false);
        assertTrue(partialAutostart.needsAttention());
    }

    @Test
    public void prioritySortsAttentionBucketsBeforeNeutralUnknownAndEnabledRegardlessOfSystemList() {
        FcmAppScanner.AppEntry app = new FcmAppScanner.AppEntry("com.example.app", "App", true);

        AppDiagnostics tripleDisabled = new AppDiagnostics(
                app, AutostartStatusReader.Status.DISABLED, Boolean.TRUE,
                Boolean.FALSE, Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, false);
        AppDiagnostics dualStoppedNoNotif = new AppDiagnostics(
                app, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
                Boolean.FALSE, Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, false);
        AppDiagnostics stopped = new AppDiagnostics(
                app, AutostartStatusReader.Status.UNKNOWN, Boolean.TRUE,
                Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, false);
        AppDiagnostics noNotifications = new AppDiagnostics(
                app, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
                Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false);
        AppDiagnostics disabled = new AppDiagnostics(
                app, AutostartStatusReader.Status.DISABLED, Boolean.TRUE,
                Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false);
        AppDiagnostics partial = new AppDiagnostics(
                app, AutostartStatusReader.Status.PARTIAL, Boolean.TRUE,
                Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false);
        AppDiagnostics unknownUnlisted = new AppDiagnostics(
                app, AutostartStatusReader.Status.UNKNOWN, Boolean.FALSE,
                Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
        AppDiagnostics enabledUnlisted = new AppDiagnostics(
                app, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
                Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
        AppDiagnostics enabledListed = new AppDiagnostics(
                app, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
                Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, false);

        assertEquals(0, MainActivity.priority(tripleDisabled));
        assertEquals(2, MainActivity.priority(dualStoppedNoNotif));
        assertEquals(7, MainActivity.priority(stopped));
        assertEquals(8, MainActivity.priority(noNotifications));
        assertEquals(9, MainActivity.priority(disabled));
        assertEquals(10, MainActivity.priority(partial));
        assertEquals(11, MainActivity.priority(unknownUnlisted));
        assertEquals(12, MainActivity.priority(enabledUnlisted));
        assertEquals(12, MainActivity.priority(enabledListed));
    }

    @Test
    public void withoutPrivilegedLockedStateClearsOnlyDumpSourcedLockState() {
        FcmAppScanner.AppEntry app = new FcmAppScanner.AppEntry("com.example.app", "App", true);

        AppDiagnostics dumpLocked = new AppDiagnostics(
                app, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
                Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, true);
        AppDiagnostics cleaned = dumpLocked.withoutPrivilegedLockedState();
        assertNotSame(dumpLocked, cleaned);
        assertNull(cleaned.lockedInRecents);
        assertFalse(cleaned.lockedFromDump);
        assertEquals(Boolean.FALSE, cleaned.inSystemList);
        assertEquals(Boolean.FALSE, cleaned.ignoresDoze);

        AppDiagnostics directLocked = new AppDiagnostics(
                app, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
                Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, false);
        assertSame(directLocked, directLocked.withoutPrivilegedLockedState());
        assertEquals(Boolean.TRUE, directLocked.lockedInRecents);
    }

    @Test
    public void uidConstructorPreservesUidAcrossPrivilegedLockStripWithoutFlaggingAttention() {
        FcmAppScanner.AppEntry app = new FcmAppScanner.AppEntry("com.example.purefcm", "PureFCM", true);

        AppDiagnostics withUid = new AppDiagnostics(
                app, 10320, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
                Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, true);
        assertEquals(10320, withUid.uid);
        assertFalse(withUid.needsAttention());

        AppDiagnostics stripped = withUid.withoutPrivilegedLockedState();
        assertNotSame(withUid, stripped);
        assertEquals(10320, stripped.uid);
        assertNull(stripped.lockedInRecents);
        assertFalse(stripped.lockedFromDump);
        assertFalse(stripped.needsAttention());
    }
}

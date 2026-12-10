package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class UpdateRuntimePolicyTest {
    private static UpdateChecker.ReleaseInfo release(String tag) {
        return new UpdateChecker.ReleaseInfo(
                tag,
                "Vigil " + tag,
                "Notes for " + tag,
                "https://github.com/qhsailing/vigil/releases/tag/" + tag,
                "https://github.com/qhsailing/vigil/releases/download/" + tag + "/Vigil.apk",
                1_800_000L,
                "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68");
    }

    private static UpdateChecker.ReleaseInfo fallbackRelease(String tag) {
        return new UpdateChecker.ReleaseInfo(
                tag,
                tag,
                "",
                "https://github.com/qhsailing/vigil/releases/tag/" + tag,
                null,
                -1L,
                null,
                true);
    }

    @Test
    public void versionInvalidationClearsCachedUpdateAfterUpgrade() {
        UpdateChecker.ReleaseInfo v140 = release("v1.4.0");
        assertTrue(UpdateRuntime.isReleaseNewerThanCurrent(v140, "1.3.0"));
        assertTrue(UpdateRuntime.isReleaseNewerThanCurrent(v140, "1.4.0-rc.1"));
        assertFalse(UpdateRuntime.isReleaseNewerThanCurrent(v140, "1.4.0"));
        assertFalse(UpdateRuntime.isReleaseNewerThanCurrent(v140, "1.4.1-beta.1"));
        assertFalse(UpdateRuntime.isReleaseNewerThanCurrent(null, "1.3.0"));
        assertFalse(UpdateRuntime.isReleaseNewerThanCurrent(release("invalid"), "1.3.0"));
    }

    @Test
    public void stateTransitionsUpdateClearPreserveAndAvoidFallbackMetadataDowngrade() {
        UpdateChecker.ReleaseInfo v140 = release("v1.4.0");
        UpdateChecker.ReleaseInfo v150 = release("v1.5.0");

        // UPDATE_AVAILABLE replaces with the latest release.
        assertEquals(v140, UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, v140), null, "1.3.0"));
        assertEquals(v150, UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, v150), v140, "1.3.0"));

        // Rate-limited fallback page confirming the same tag must preserve rich verified metadata.
        UpdateChecker.ReleaseInfo sameTagFallback = fallbackRelease("v1.4.0");
        assertSame(v140, UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, sameTagFallback), v140, "1.3.0"));

        // Rate-limited fallback page for a strictly newer tag replaces the older release.
        UpdateChecker.ReleaseInfo newerTagFallback = fallbackRelease("v1.5.0");
        assertSame(newerTagFallback, UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, newerTagFallback), v140, "1.3.0"));

        // UP_TO_DATE and AHEAD_OF_LATEST clear any pending release immediately.
        assertNull(UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UP_TO_DATE, v140), v140, "1.4.0"));
        assertNull(UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.AHEAD_OF_LATEST, v140), v140, "1.5.0"));

        // Transient network errors preserve a still-valid pending update, but discard stale ones.
        assertEquals(v140, UpdateRuntime.nextAvailableUpdate(
                UpdateChecker.Result.offline(), v140, "1.3.0"));
        assertEquals(v140, UpdateRuntime.nextAvailableUpdate(
                UpdateChecker.Result.rateLimited(), v140, "1.3.0"));
        assertEquals(v140, UpdateRuntime.nextAvailableUpdate(
                UpdateChecker.Result.error(), v140, "1.3.0"));
        assertNull(UpdateRuntime.nextAvailableUpdate(
                UpdateChecker.Result.offline(), v140, "1.4.0"));
    }

    @Test
    public void settingsBadgeResolutionCoversAllFourCombinations() {
        assertEquals(UpdateRuntime.SettingsBadgeKind.NONE,
                UpdateRuntime.resolveSettingsBadge(false, false));
        assertEquals(UpdateRuntime.SettingsBadgeKind.GMS_UNLISTED,
                UpdateRuntime.resolveSettingsBadge(true, false));
        assertEquals(UpdateRuntime.SettingsBadgeKind.UPDATE_AVAILABLE,
                UpdateRuntime.resolveSettingsBadge(false, true));
        assertEquals(UpdateRuntime.SettingsBadgeKind.BOTH,
                UpdateRuntime.resolveSettingsBadge(true, true));
    }

    @Test
    public void recentCheckReuseRespectsConfirmedStatusAndInterval() {
        assertTrue(UpdateRuntime.shouldReuseRecentCheck(
                UpdateChecker.Status.UPDATE_AVAILABLE, 10_000L, 24_999L, 15_000L));
        assertTrue(UpdateRuntime.shouldReuseRecentCheck(
                UpdateChecker.Status.UP_TO_DATE, 10_000L, 10_000L, 15_000L));
        assertFalse(UpdateRuntime.shouldReuseRecentCheck(
                UpdateChecker.Status.UPDATE_AVAILABLE, 10_000L, 25_000L, 15_000L));
        assertFalse(UpdateRuntime.shouldReuseRecentCheck(
                UpdateChecker.Status.OFFLINE, 10_000L, 12_000L, 15_000L));
        assertFalse(UpdateRuntime.shouldReuseRecentCheck(
                UpdateChecker.Status.RATE_LIMITED, 10_000L, 12_000L, 15_000L));
        assertFalse(UpdateRuntime.shouldReuseRecentCheck(
                UpdateChecker.Status.ERROR, 10_000L, 12_000L, 15_000L));
        assertFalse(UpdateRuntime.shouldReuseRecentCheck(
                UpdateChecker.Status.UPDATE_AVAILABLE, -1L, 12_000L, 15_000L));
    }

    @Test
    public void sessionTrackerSeparatesLongReopensFromShortSwitchesRecreatesAndOutboundHops() {
        long thirtyMinutes = UpdateRuntime.BACKGROUND_RESET_THRESHOLD_MS;
        UpdateRuntime.SessionTracker tracker = new UpdateRuntime.SessionTracker(
                thirtyMinutes, UpdateRuntime.OUTBOUND_GRACE_MS, UpdateRuntime.INSTALLER_HANDOFF_GRACE_MS);

        // Cold launch starts session 1 and allows one auto-check and one prompt.
        tracker.onActivityCreated(false);
        tracker.onActivityStarted(1_000L);
        assertEquals(1L, tracker.currentSessionId());
        assertTrue(tracker.shouldStartAutoCheckForCurrentSession());
        assertEquals(1L, tracker.markAutoCheckStartedForCurrentSession());
        assertFalse(tracker.shouldStartAutoCheckForCurrentSession());
        assertTrue(tracker.canAutoPromptForSession(1L));
        tracker.consumeAutoPrompt(1L);
        assertFalse(tracker.canAutoPromptForSession(1L));

        // Navigating Main -> About -> Main keeps startedCount >= 1 and stays in session 1.
        tracker.onActivityCreated(false);
        tracker.onActivityStarted(2_000L);
        tracker.onActivityStopped(false, 2_100L);
        tracker.onActivityStarted(3_000L);
        tracker.onActivityStopped(false, 3_100L);
        assertEquals(1L, tracker.currentSessionId());

        // Configuration change recreation and theme switch recreate() stay in session 1.
        tracker.onActivityStopped(true, 4_000L);
        tracker.onActivityCreated(true);
        tracker.onActivityStarted(4_050L);
        assertEquals(1L, tracker.currentSessionId());

        tracker.notifyInternalRecreate();
        tracker.onActivityStopped(false, 5_000L);
        tracker.onActivityCreated(true);
        tracker.onActivityStarted(5_050L);
        assertEquals(1L, tracker.currentSessionId());

        // Short switch to another app (e.g. checking notifications for 5s or 10m) stays in session 1.
        tracker.onActivityStopped(false, 10_000L);
        tracker.onActivityStarted(15_000L);
        assertEquals(1L, tracker.currentSessionId());
        tracker.onActivityStopped(false, 20_000L);
        tracker.onActivityStarted(620_000L);
        assertEquals(1L, tracker.currentSessionId());

        // Returning after >= 30 minutes opens session 2 and restores prompt eligibility.
        tracker.onActivityStopped(false, 700_000L);
        tracker.onActivityStarted(700_000L + thirtyMinutes);
        assertEquals(2L, tracker.currentSessionId());
        assertTrue(tracker.shouldStartAutoCheckForCurrentSession());
        assertTrue(tracker.canAutoPromptForSession(2L));
        tracker.consumeAutoPrompt(2L);

        // Fresh non-recreated activity launch after backgrounding opens session 3 immediately.
        tracker.onActivityStopped(false, 700_000L + thirtyMinutes + 1_000L);
        tracker.onActivityCreated(false);
        tracker.onActivityStarted(700_000L + thirtyMinutes + 2_000L);
        assertEquals(3L, tracker.currentSessionId());
        assertTrue(tracker.shouldStartAutoCheckForCurrentSession());
        assertTrue(tracker.canAutoPromptForSession(3L));
    }

    @Test
    public void sessionTrackerIsolatesInstallOwnersAndProtectsLongInstallerHandoff() {
        UpdateRuntime.SessionTracker tracker = new UpdateRuntime.SessionTracker(
                3_000L, 30_000L, 10L * 60_000L);
        Object controllerA = new Object();
        Object controllerB = new Object();

        tracker.onActivityCreated(false);
        tracker.onActivityStarted(1_000L);
        assertEquals(1L, tracker.currentSessionId());

        // Interleaved controllers: B clearing its inactive flag must not erase A's active install flow.
        tracker.setInstallFlowOwnerActive(controllerA, true);
        tracker.setInstallFlowOwnerActive(controllerB, false);
        assertTrue(tracker.hasActiveInstallFlow());
        tracker.onActivityStopped(false, 2_000L);
        tracker.onActivityStarted(120_000L);
        assertEquals("Active install owner A must prevent reopening a new session",
                1L, tracker.currentSessionId());

        // Non-finishing destroy of A releases A so a later reopen to another activity is not stuck.
        tracker.setInstallFlowOwnerActive(controllerA, false);
        assertFalse(tracker.hasActiveInstallFlow());
        tracker.onActivityStopped(false, 125_000L);
        tracker.onActivityStarted(135_000L);
        assertEquals("After owner A is destroyed, reopening must advance session",
                2L, tracker.currentSessionId());

        // Handing off to system PackageInstaller and cancelling after 2 minutes (> 30s) stays in session 2.
        tracker.notifyInstallerHandoff(140_000L);
        tracker.onActivityStopped(false, 140_100L);
        tracker.onActivityStarted(260_000L);
        assertEquals("Returning from system installer after 2m must stay in same session",
                2L, tracker.currentSessionId());

        // Installer handoff flag is one-shot; a subsequent genuine reopen opens session 3.
        tracker.onActivityStopped(false, 265_000L);
        tracker.onActivityStarted(275_000L);
        assertEquals(3L, tracker.currentSessionId());

        // Stale outbound timestamp that never stopped the app expires cleanly after 30s.
        tracker.notifyOutboundNavigation(280_000L);
        tracker.onActivityStopped(false, 315_000L);
        tracker.onActivityStarted(320_000L);
        assertEquals("Expired outbound timestamp must not suppress a later genuine reopen",
                4L, tracker.currentSessionId());

        // Translucent overlay (chooser / installer dialog) that only runs onPause -> onResume
        // consumes one-shot outbound/handoff flags immediately so a subsequent fresh launch advances session.
        tracker.notifyInstallerHandoff(321_000L);
        tracker.notifyOutboundNavigation(321_000L);
        tracker.onActivityPaused();
        tracker.onActivityResumed();
        tracker.onActivityStopped(false, 322_000L);
        tracker.onActivityCreated(false);
        tracker.onActivityStarted(323_000L);
        assertEquals("Flags consumed on translucent overlay return must not leak to next launch",
                5L, tracker.currentSessionId());
    }

    @Test
    public void sessionTrackerSuppressesPromptQueuedBeforeFirstStart() {
        UpdateRuntime.SessionTracker tracker = new UpdateRuntime.SessionTracker(
                UpdateRuntime.BACKGROUND_RESET_THRESHOLD_MS,
                UpdateRuntime.OUTBOUND_GRACE_MS,
                UpdateRuntime.INSTALLER_HANDOFF_GRACE_MS);

        // Simulates MainActivity.onCreate(open_diagnostics=true) suppressing before onActivityStarted.
        tracker.onActivityCreated(false);
        tracker.suppressAutoPromptForNextOrCurrentSession();
        tracker.onActivityStarted(1_000L);

        assertEquals(1L, tracker.currentSessionId());
        assertFalse("Shortcut launch must suppress prompt for initial session",
                tracker.canAutoPromptForSession(1L));

        // Next genuine reopen after background threshold starts session 2 and restores prompt eligibility.
        tracker.onActivityStopped(false, 2_000L);
        tracker.onActivityStarted(2_000L + UpdateRuntime.BACKGROUND_RESET_THRESHOLD_MS);
        assertEquals(2L, tracker.currentSessionId());
        assertTrue(tracker.canAutoPromptForSession(2L));
    }
}

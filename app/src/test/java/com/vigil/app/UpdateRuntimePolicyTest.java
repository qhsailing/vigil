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

        // An enriched fallback (with verified APK URL + SHA-256 + notes) upgrades an incomplete cached fallback.
        UpdateChecker.ReleaseInfo enrichedFallback = new UpdateChecker.ReleaseInfo(
                "v1.4.0",
                "Vigil v1.4.0",
                "## 更新内容\n- 完整日志",
                "https://github.com/qhsailing/vigil/releases/tag/v1.4.0",
                "https://github.com/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk",
                -1L,
                "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68",
                true);
        assertSame(enrichedFallback, UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, enrichedFallback),
                sameTagFallback, "1.3.0"));
        // Conversely, an incomplete fallback must never downgrade an already-downloadable fallback.
        assertSame(enrichedFallback, UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, sameTagFallback),
                enrichedFallback, "1.3.0"));
        // A full API release (with exact byte size) stays preferred over an equally downloadable fallback
        // when notes and asset identity are unchanged; updated fallback notes preserve exact API byte size.
        UpdateChecker.ReleaseInfo sameAssetSameNotesFallback = new UpdateChecker.ReleaseInfo(
                "v1.4.0",
                "Vigil v1.4.0",
                "Notes for v1.4.0",
                "https://github.com/qhsailing/vigil/releases/tag/v1.4.0",
                "https://github.com/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk",
                -1L,
                "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68",
                true);
        assertSame(v140, UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, sameAssetSameNotesFallback),
                v140, "1.3.0"));
        UpdateChecker.ReleaseInfo mergedUpdatedNotes = UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, enrichedFallback),
                v140, "1.3.0");
        assertEquals("## 更新内容\n- 完整日志", mergedUpdatedNotes.notes);
        assertEquals(1_800_000L, mergedUpdatedNotes.apkSizeBytes);

        // Explicit checksum conflict must override cached downloadable metadata and disable in-app download.
        UpdateChecker.ReleaseInfo conflictFallback = new UpdateChecker.ReleaseInfo(
                "v1.4.0",
                "Vigil v1.4.0",
                "## 更新内容",
                "https://github.com/qhsailing/vigil/releases/tag/v1.4.0",
                "https://github.com/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk",
                -1L,
                null,
                true,
                true);
        UpdateChecker.ReleaseInfo afterConflict = UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, conflictFallback),
                v140, "1.3.0");
        assertSame(conflictFallback, afterConflict);
        assertTrue(afterConflict.checksumConflict);
        assertFalse(UpdateInstaller.canDownloadInApp(afterConflict));

        // Different raw Git tag with equivalent SemVer sorting must NOT inherit cached APK URL/digest/size.
        UpdateChecker.ReleaseInfo differentRawTag = fallbackRelease("1.4.0+build2");
        UpdateChecker.ReleaseInfo isolatedTag = UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, differentRawTag),
                v140, "1.3.0");
        assertSame(differentRawTag, isolatedTag);
        assertNull(isolatedTag.apkDownloadUrl);

        // Bidirectional partial recovery merge for exact same tag (notes-first then assets, and assets-first then notes).
        String shaA = "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68";
        String shaB = "1111111111111111111111111111111111111111111111111111111111111111";
        UpdateChecker.ReleaseInfo notesOnlyMatchA = new UpdateChecker.ReleaseInfo(
                "v1.4.0",
                "Vigil v1.4.0",
                "## 更新内容\n- 完整日志\n\n```\n" + shaA + "  Vigil.apk\n```",
                "https://github.com/qhsailing/vigil/releases/tag/v1.4.0",
                null,
                -1L,
                null,
                true);
        UpdateChecker.ReleaseInfo notesOnlyConflictB = new UpdateChecker.ReleaseInfo(
                "v1.4.0",
                "Vigil v1.4.0",
                "## 更新内容\n- 完整日志\n\n```\n" + shaB + "  Vigil.apk\n```",
                "https://github.com/qhsailing/vigil/releases/tag/v1.4.0",
                null,
                -1L,
                null,
                true);
        UpdateChecker.ReleaseInfo assetsOnlyShaA = new UpdateChecker.ReleaseInfo(
                "v1.4.0",
                "v1.4.0",
                "",
                "https://github.com/qhsailing/vigil/releases/tag/v1.4.0",
                "https://github.com/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk",
                -1L,
                shaA,
                true);
        UpdateChecker.ReleaseInfo assetsOnlyUrlNoDigest = new UpdateChecker.ReleaseInfo(
                "v1.4.0",
                "v1.4.0",
                "",
                "https://github.com/qhsailing/vigil/releases/tag/v1.4.0",
                "https://github.com/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk",
                -1L,
                null,
                true);

        // Matching split fetches merge cleanly in both orders.
        UpdateChecker.ReleaseInfo notesThenAssets = UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, assetsOnlyShaA),
                notesOnlyMatchA, "1.3.0");
        assertTrue(UpdateInstaller.canDownloadInApp(notesThenAssets));
        assertFalse(notesThenAssets.checksumConflict);
        assertEquals(shaA, notesThenAssets.apkSha256);
        assertEquals("Vigil v1.4.0", notesThenAssets.title);

        UpdateChecker.ReleaseInfo assetsThenNotes = UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, notesOnlyMatchA),
                assetsOnlyShaA, "1.3.0");
        assertTrue(UpdateInstaller.canDownloadInApp(assetsThenNotes));
        assertFalse(assetsThenNotes.checksumConflict);
        assertEquals(shaA, assetsThenNotes.apkSha256);

        // URL-only assets + notes carrying valid SHA-256 completes in-app downloadability.
        UpdateChecker.ReleaseInfo urlPlusNotesSha = UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, assetsOnlyUrlNoDigest),
                notesOnlyMatchA, "1.3.0");
        assertTrue(UpdateInstaller.canDownloadInApp(urlPlusNotesSha));
        assertEquals(shaA, urlPlusNotesSha.apkSha256);

        // Conflicting split fetches MUST fail closed with checksumConflict=true in BOTH directions.
        UpdateChecker.ReleaseInfo conflictNotesFirst = UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, assetsOnlyShaA),
                notesOnlyConflictB, "1.3.0");
        assertTrue(conflictNotesFirst.checksumConflict);
        assertNull(conflictNotesFirst.apkSha256);
        assertFalse(UpdateInstaller.canDownloadInApp(conflictNotesFirst));

        UpdateChecker.ReleaseInfo conflictAssetsFirst = UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, notesOnlyConflictB),
                assetsOnlyShaA, "1.3.0");
        assertTrue(conflictAssetsFirst.checksumConflict);
        assertNull(conflictAssetsFirst.apkSha256);
        assertFalse(UpdateInstaller.canDownloadInApp(conflictAssetsFirst));

        // An incomplete assets-only fallback must NOT clear an already-recorded conflict for the same tag.
        UpdateChecker.ReleaseInfo stillConflicted = UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, assetsOnlyShaA),
                conflictFallback, "1.3.0");
        assertTrue(stillConflicted.checksumConflict);
        assertNull(stillConflicted.apkSha256);
        assertFalse(UpdateInstaller.canDownloadInApp(stillConflicted));

        // A complete fresh fallback (both assets + notes verified cleanly) CAN supersede an old conflict.
        UpdateChecker.ReleaseInfo resolvedFresh = UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, enrichedFallback),
                conflictFallback, "1.3.0");
        assertFalse(resolvedFresh.checksumConflict);
        assertTrue(UpdateInstaller.canDownloadInApp(resolvedFresh));

        // Cached API release with empty notes accepts newly fetched Atom notes while keeping exact API size.
        UpdateChecker.ReleaseInfo apiEmptyNotes = new UpdateChecker.ReleaseInfo(
                "v1.4.0",
                "v1.4.0",
                "",
                "https://github.com/qhsailing/vigil/releases/tag/v1.4.0",
                "https://github.com/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk",
                1_800_000L,
                shaA,
                false);
        UpdateChecker.ReleaseInfo apiPlusAtomNotes = UpdateRuntime.nextAvailableUpdate(
                new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, notesOnlyMatchA),
                apiEmptyNotes, "1.3.0");
        assertTrue(UpdateInstaller.canDownloadInApp(apiPlusAtomNotes));
        assertEquals(1_800_000L, apiPlusAtomNotes.apkSizeBytes);
        assertTrue(apiPlusAtomNotes.notes.contains("完整日志"));

        // canDownloadInApp independently rejects checksumConflict=true even if URL and hex are non-null.
        UpdateChecker.ReleaseInfo inconsistent = new UpdateChecker.ReleaseInfo(
                "v1.4.0", "Vigil v1.4.0", "",
                "https://github.com/qhsailing/vigil/releases/tag/v1.4.0",
                "https://github.com/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk",
                1_800_000L, shaA, true, true);
        assertFalse(UpdateInstaller.canDownloadInApp(inconsistent));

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

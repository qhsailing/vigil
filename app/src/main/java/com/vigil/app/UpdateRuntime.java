package com.vigil.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Process-scoped foreground update checker, session tracker, persistent ETag/pending-update cache,
 * and listener registry. Runs zero background services, jobs, or persistent notifications.
 */
final class UpdateRuntime {
    static final String PREFS_NAME = "update_state_v1";
    static final String EXTRA_SUPPRESS_AUTO_UPDATE_PROMPT = "suppress_auto_update_prompt";
    static final String EXTRA_DEBUG_SIMULATE_UPDATE = "debug_simulate_update";
    static final long AUTO_CHECK_MIN_INTERVAL_MS = 15_000L;
    static final long BACKGROUND_RESET_THRESHOLD_MS = 30L * 60_000L;
    static final long OUTBOUND_GRACE_MS = 30_000L;
    static final long INSTALLER_HANDOFF_GRACE_MS = 10L * 60_000L;

    private static final String KEY_ETAG_URL = "etag_url";
    private static final String KEY_ETAG_VALUE = "etag_value";
    private static final String KEY_CACHED_TAG_NAME = "cached_tag_name";
    private static final String KEY_CACHED_TITLE = "cached_title";
    private static final String KEY_CACHED_NOTES = "cached_notes";
    private static final String KEY_CACHED_RELEASE_URL = "cached_release_url";
    private static final String KEY_CACHED_APK_URL = "cached_apk_url";
    private static final String KEY_CACHED_APK_SIZE = "cached_apk_size";
    private static final String KEY_CACHED_APK_SHA256 = "cached_apk_sha256";
    private static final String KEY_CACHED_FROM_FALLBACK = "cached_from_fallback";
    private static final String KEY_CACHED_CHECKSUM_CONFLICT = "cached_checksum_conflict";

    private static final String KEY_PENDING_TAG_NAME = "pending_tag_name";
    private static final String KEY_PENDING_TITLE = "pending_title";
    private static final String KEY_PENDING_NOTES = "pending_notes";
    private static final String KEY_PENDING_RELEASE_URL = "pending_release_url";
    private static final String KEY_PENDING_APK_URL = "pending_apk_url";
    private static final String KEY_PENDING_APK_SIZE = "pending_apk_size";
    private static final String KEY_PENDING_APK_SHA256 = "pending_apk_sha256";
    private static final String KEY_PENDING_FROM_FALLBACK = "pending_from_fallback";
    private static final String KEY_PENDING_CHECKSUM_CONFLICT = "pending_checksum_conflict";

    private static final String DEBUG_SAMPLE_SHA256 =
            "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68";

    enum SettingsBadgeKind {
        NONE,
        GMS_UNLISTED,
        UPDATE_AVAILABLE,
        BOTH
    }

    interface Listener {
        void onUpdateStateChanged(UpdateChecker.ReleaseInfo availableUpdate);
    }

    interface CheckCallback {
        void onCheckCompleted(UpdateChecker.Result result, long sessionId);
    }

    interface CheckRunner {
        UpdateChecker.Result check(Context appContext, String currentVersion);
    }

    static final class PendingPrompt {
        final long sessionId;
        final UpdateChecker.ReleaseInfo release;

        PendingPrompt(long sessionId, UpdateChecker.ReleaseInfo release) {
            this.sessionId = sessionId;
            this.release = release;
        }
    }

    private static final class PendingCallback {
        final CheckCallback callback;
        final long sessionId;
        final boolean autoSessionCheck;

        PendingCallback(CheckCallback callback, long sessionId, boolean autoSessionCheck) {
            this.callback = callback;
            this.sessionId = sessionId;
            this.autoSessionCheck = autoSessionCheck;
        }
    }

    /**
     * Pure foreground-session state machine distinguishing genuine app opens from in-app navigation,
     * configuration changes, theme recreations, short app switches, outbound system-settings hops,
     * translucent system overlays, and system installer handoffs.
     */
    static final class SessionTracker {
        private final long backgroundResetThresholdMs;
        private final long outboundGraceMs;
        private final long installerHandoffGraceMs;
        private final Set<Object> installFlowOwners =
                Collections.newSetFromMap(new IdentityHashMap<>());
        private int startedCount;
        private long sessionId;
        private long autoCheckedSessionId;
        private long promptConsumedSessionId;
        private boolean changingConfiguration;
        private boolean internalRecreatePending;
        private boolean freshActivityCreated;
        private boolean outboundNavigationPending;
        private boolean outboundArmedForReturn;
        private long outboundNavigationElapsedMs = -1L;
        private boolean installerHandoffPending;
        private boolean installerHandoffArmedForReturn;
        private long installerHandoffElapsedMs = -1L;
        private boolean suppressNextSessionPrompt;
        private long lastBackgroundElapsedMs = -1L;

        SessionTracker(long backgroundResetThresholdMs, long outboundGraceMs) {
            this(backgroundResetThresholdMs, outboundGraceMs, INSTALLER_HANDOFF_GRACE_MS);
        }

        SessionTracker(long backgroundResetThresholdMs, long outboundGraceMs,
                long installerHandoffGraceMs) {
            this.backgroundResetThresholdMs = backgroundResetThresholdMs;
            this.outboundGraceMs = outboundGraceMs;
            this.installerHandoffGraceMs = installerHandoffGraceMs;
        }

        void onActivityCreated(boolean hasSavedInstanceState) {
            if (startedCount == 0 && !hasSavedInstanceState
                    && !changingConfiguration && !internalRecreatePending) {
                freshActivityCreated = true;
            }
        }

        void onActivityStarted(long nowElapsedMs) {
            startedCount++;
            if (startedCount == 1) {
                boolean wasConfigOrRecreate = changingConfiguration || internalRecreatePending;
                changingConfiguration = false;
                internalRecreatePending = false;
                boolean wasFreshCreate = freshActivityCreated;
                freshActivityCreated = false;

                boolean inOutboundGrace = outboundNavigationPending
                        && outboundNavigationElapsedMs >= 0L
                        && nowElapsedMs >= outboundNavigationElapsedMs
                        && (nowElapsedMs - outboundNavigationElapsedMs) < outboundGraceMs;
                clearOutboundNavigation();

                boolean inInstallerHandoff = installerHandoffPending
                        && installerHandoffElapsedMs >= 0L
                        && nowElapsedMs >= installerHandoffElapsedMs
                        && (nowElapsedMs - installerHandoffElapsedMs) < installerHandoffGraceMs;
                clearInstallerHandoff();

                boolean hasActiveInstallFlow = !installFlowOwners.isEmpty();

                if (sessionId == 0L) {
                    sessionId = 1L;
                } else if (!wasConfigOrRecreate && !hasActiveInstallFlow
                        && !inInstallerHandoff && !inOutboundGrace) {
                    boolean awayLongEnough = lastBackgroundElapsedMs >= 0L
                            && (nowElapsedMs < lastBackgroundElapsedMs
                            || (nowElapsedMs - lastBackgroundElapsedMs) >= backgroundResetThresholdMs);
                    if (wasFreshCreate || awayLongEnough) {
                        sessionId++;
                    }
                }
                if (suppressNextSessionPrompt) {
                    suppressNextSessionPrompt = false;
                    promptConsumedSessionId = sessionId;
                }
            }
        }

        void onActivityPaused() {
            if (outboundNavigationPending) {
                outboundArmedForReturn = true;
            }
            if (installerHandoffPending) {
                installerHandoffArmedForReturn = true;
            }
        }

        void onActivityResumed() {
            // Returning from a translucent system chooser or installer dialog only runs onPause -> onResume
            // without stopping the underlying activity; consume the armed one-shot flags immediately.
            if (outboundArmedForReturn) {
                clearOutboundNavigation();
            }
            if (installerHandoffArmedForReturn) {
                clearInstallerHandoff();
            }
        }

        void onActivityStopped(boolean isChangingConfigurations, long nowElapsedMs) {
            if (startedCount > 0) {
                startedCount--;
            }
            if (isChangingConfigurations) {
                changingConfiguration = true;
            }
            if (startedCount == 0 && !isChangingConfigurations && !internalRecreatePending) {
                lastBackgroundElapsedMs = nowElapsedMs;
            }
        }

        void notifyInternalRecreate() {
            internalRecreatePending = true;
        }

        void notifyOutboundNavigation(long nowElapsedMs) {
            outboundNavigationPending = true;
            outboundArmedForReturn = false;
            outboundNavigationElapsedMs = nowElapsedMs;
        }

        void notifyInstallerHandoff(long nowElapsedMs) {
            installerHandoffPending = true;
            installerHandoffArmedForReturn = false;
            installerHandoffElapsedMs = nowElapsedMs;
        }

        void setInstallFlowOwnerActive(Object owner, boolean active) {
            if (owner == null) return;
            if (active) {
                installFlowOwners.add(owner);
            } else {
                installFlowOwners.remove(owner);
            }
        }

        boolean hasActiveInstallFlow() {
            return !installFlowOwners.isEmpty();
        }

        void startExplicitSession() {
            if (sessionId == 0L) {
                sessionId = 1L;
            } else {
                sessionId++;
            }
            suppressNextSessionPrompt = false;
        }

        void suppressAutoPromptForNextOrCurrentSession() {
            if (startedCount == 0 || sessionId == 0L) {
                suppressNextSessionPrompt = true;
            } else {
                promptConsumedSessionId = sessionId;
            }
        }

        long currentSessionId() {
            return sessionId;
        }

        boolean shouldStartAutoCheckForCurrentSession() {
            return sessionId > 0L && autoCheckedSessionId != sessionId;
        }

        long markAutoCheckStartedForCurrentSession() {
            if (sessionId == 0L) {
                sessionId = 1L;
            }
            autoCheckedSessionId = sessionId;
            return sessionId;
        }

        boolean canAutoPromptForSession(long targetSessionId) {
            return targetSessionId > 0L
                    && targetSessionId == sessionId
                    && promptConsumedSessionId != targetSessionId;
        }

        void consumeAutoPrompt(long targetSessionId) {
            if (targetSessionId > 0L && targetSessionId == sessionId) {
                promptConsumedSessionId = targetSessionId;
            }
        }

        void reset() {
            installFlowOwners.clear();
            startedCount = 0;
            sessionId = 0L;
            autoCheckedSessionId = 0L;
            promptConsumedSessionId = 0L;
            changingConfiguration = false;
            internalRecreatePending = false;
            freshActivityCreated = false;
            clearOutboundNavigation();
            clearInstallerHandoff();
            suppressNextSessionPrompt = false;
            lastBackgroundElapsedMs = -1L;
        }

        private void clearOutboundNavigation() {
            outboundNavigationPending = false;
            outboundArmedForReturn = false;
            outboundNavigationElapsedMs = -1L;
        }

        private void clearInstallerHandoff() {
            installerHandoffPending = false;
            installerHandoffArmedForReturn = false;
            installerHandoffElapsedMs = -1L;
        }
    }

    private static final Object LOCK = new Object();
    private static volatile Handler mainHandler;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "vigil-update-runtime");
        thread.setDaemon(true);
        return thread;
    });
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final SessionTracker SESSION_TRACKER =
            new SessionTracker(BACKGROUND_RESET_THRESHOLD_MS, OUTBOUND_GRACE_MS, INSTALLER_HANDOFF_GRACE_MS);
    private static final boolean IS_INSTRUMENTATION_PROCESS = detectInstrumentationProcess();

    private static boolean initialized;
    private static boolean cacheSeeded;
    private static Context appContext;
    private static UpdateChecker.ReleaseInfo availableUpdate;
    private static UpdateChecker.Result lastConfirmedResult;
    private static long lastConfirmedElapsedMs = -1L;
    private static long pendingPromptSessionId;
    private static UpdateChecker.ReleaseInfo pendingPromptRelease;
    private static boolean inFlight;
    private static int requestGen;
    private static Future<?> activeFuture;
    private static final List<PendingCallback> PENDING_CALLBACKS = new ArrayList<>();
    private static boolean debugSimulatedUpdate;

    // Test hooks; always null in production.
    static volatile CheckRunner checkRunnerForTest;
    static volatile Boolean autoCheckEnabledOverrideForTest;
    static volatile String currentVersionOverrideForTest;

    private UpdateRuntime() { }

    static SettingsBadgeKind resolveSettingsBadge(boolean gmsUnlisted, boolean hasUpdate) {
        if (gmsUnlisted && hasUpdate) return SettingsBadgeKind.BOTH;
        if (gmsUnlisted) return SettingsBadgeKind.GMS_UNLISTED;
        if (hasUpdate) return SettingsBadgeKind.UPDATE_AVAILABLE;
        return SettingsBadgeKind.NONE;
    }

    static boolean isReleaseNewerThanCurrent(UpdateChecker.ReleaseInfo release, String currentVersion) {
        if (release == null || release.tagName == null || release.tagName.trim().isEmpty()) {
            return false;
        }
        Integer cmp = UpdateChecker.compareVersions(release.tagName, currentVersion);
        return cmp != null && cmp > 0;
    }

    static boolean isConfirmedStatus(UpdateChecker.Status status) {
        return status == UpdateChecker.Status.UPDATE_AVAILABLE
                || status == UpdateChecker.Status.UP_TO_DATE
                || status == UpdateChecker.Status.AHEAD_OF_LATEST;
    }

    static boolean shouldReuseRecentCheck(UpdateChecker.Status lastStatus, long lastConfirmedMs,
            long nowElapsedMs, long minIntervalMs) {
        if (!isConfirmedStatus(lastStatus) || lastConfirmedMs < 0L) {
            return false;
        }
        return nowElapsedMs >= lastConfirmedMs && (nowElapsedMs - lastConfirmedMs) < minIntervalMs;
    }

    static UpdateChecker.ReleaseInfo nextAvailableUpdate(UpdateChecker.Result result,
            UpdateChecker.ReleaseInfo previousAvailable, String currentVersion) {
        UpdateChecker.ReleaseInfo validPrevious =
                isReleaseNewerThanCurrent(previousAvailable, currentVersion) ? previousAvailable : null;
        if (result == null) {
            return validPrevious;
        }
        switch (result.status) {
            case UPDATE_AVAILABLE:
                if (!isReleaseNewerThanCurrent(result.release, currentVersion)) {
                    return null;
                }
                return mergeSameTagFallbackMetadata(result.release, validPrevious);
            case UP_TO_DATE:
            case AHEAD_OF_LATEST:
                return null;
            case OFFLINE:
            case RATE_LIMITED:
            case ERROR:
            default:
                return validPrevious;
        }
    }

    private static UpdateChecker.ReleaseInfo mergeSameTagFallbackMetadata(
            UpdateChecker.ReleaseInfo incoming, UpdateChecker.ReleaseInfo previous) {
        if (incoming == null || previous == null) {
            return incoming;
        }
        // Explicit checksum conflict must always disable in-app download and override cached data.
        if (incoming.checksumConflict) {
            return incoming;
        }
        // Only merge fallback metadata when the raw Git tag matches verbatim.
        if (!incoming.fromFallbackPage || incoming.tagName == null
                || !incoming.tagName.equals(previous.tagName)) {
            return incoming;
        }

        boolean incomingDownloadable = UpdateInstaller.canDownloadInApp(incoming);
        boolean previousDownloadable = UpdateInstaller.canDownloadInApp(previous);
        boolean incomingHasNotes = incoming.notes != null && !incoming.notes.trim().isEmpty();
        boolean previousHasNotes = previous.notes != null && !previous.notes.trim().isEmpty();

        // An incomplete fallback must never clear a previously recorded checksum conflict for the
        // same tag; only a fresh check verifying both asset and notes together can supersede it.
        if (previous.checksumConflict) {
            if (incomingDownloadable && incomingHasNotes) {
                return incoming;
            }
            String keptTitle = incomingHasNotes ? incoming.title : previous.title;
            String keptNotes = incomingHasNotes ? incoming.notes : previous.notes;
            String keptUrl = incoming.releaseUrl != null ? incoming.releaseUrl : previous.releaseUrl;
            String keptApkUrl = incoming.apkDownloadUrl != null
                    ? incoming.apkDownloadUrl : previous.apkDownloadUrl;
            return new UpdateChecker.ReleaseInfo(
                    incoming.tagName, keptTitle, keptNotes, keptUrl,
                    keptApkUrl, -1L, null, true, true);
        }

        if (!previous.fromFallbackPage && previousDownloadable) {
            boolean noNewNotes = !incomingHasNotes || equalsNullable(incoming.notes, previous.notes);
            if (!incomingDownloadable && noNewNotes) {
                return previous;
            }
            boolean sameAsset = incomingDownloadable
                    && equalsNullable(incoming.apkDownloadUrl, previous.apkDownloadUrl)
                    && incoming.apkSha256 != null && previous.apkSha256 != null
                    && incoming.apkSha256.equalsIgnoreCase(previous.apkSha256);
            if (sameAsset && noNewNotes) {
                return previous;
            }
        }

        String mergedTitle = incomingHasNotes
                ? incoming.title
                : (previousHasNotes ? previous.title : incoming.title);
        String mergedNotes = incomingHasNotes
                ? incoming.notes
                : (previousHasNotes ? previous.notes : incoming.notes);
        String mergedReleaseUrl = incoming.releaseUrl != null ? incoming.releaseUrl : previous.releaseUrl;

        String mergedApkUrl;
        long mergedApkSize;
        String candidateSha256;
        if (incomingDownloadable) {
            mergedApkUrl = incoming.apkDownloadUrl;
            candidateSha256 = incoming.apkSha256;
            boolean sameAsset = previousDownloadable
                    && equalsNullable(incoming.apkDownloadUrl, previous.apkDownloadUrl)
                    && incoming.apkSha256 != null && previous.apkSha256 != null
                    && incoming.apkSha256.equalsIgnoreCase(previous.apkSha256);
            mergedApkSize = incoming.apkSizeBytes > 0L
                    ? incoming.apkSizeBytes
                    : (sameAsset && previous.apkSizeBytes > 0L ? previous.apkSizeBytes : -1L);
        } else if (previousDownloadable) {
            mergedApkUrl = previous.apkDownloadUrl;
            mergedApkSize = previous.apkSizeBytes;
            candidateSha256 = previous.apkSha256;
        } else {
            mergedApkUrl = incoming.apkDownloadUrl != null ? incoming.apkDownloadUrl : previous.apkDownloadUrl;
            mergedApkSize = incoming.apkSizeBytes > 0L ? incoming.apkSizeBytes : previous.apkSizeBytes;
            candidateSha256 = null;
        }

        // Always cross-check merged asset digest against merged notes before enabling download,
        // so split-fetch recoveries catch conflicts and can fill missing asset digests from notes.
        String mergedApkSha256 = null;
        boolean mergedConflict = false;
        if (mergedApkUrl != null) {
            String fileName = UpdateInstaller.extractApkFileNameFromDownloadUrl(mergedApkUrl);
            if (fileName != null) {
                UpdateInstaller.Sha256Resolution resolution = UpdateInstaller.resolveReleaseApkSha256Detailed(
                        candidateSha256, false, mergedNotes, fileName);
                mergedApkSha256 = resolution.sha256;
                mergedConflict = resolution.conflict;
            }
        }
        if (mergedConflict) {
            mergedApkSize = -1L;
        }

        if (equalsNullable(mergedTitle, incoming.title)
                && equalsNullable(mergedNotes, incoming.notes)
                && equalsNullable(mergedReleaseUrl, incoming.releaseUrl)
                && equalsNullable(mergedApkUrl, incoming.apkDownloadUrl)
                && mergedApkSize == incoming.apkSizeBytes
                && equalsNullable(mergedApkSha256, incoming.apkSha256)
                && mergedConflict == incoming.checksumConflict) {
            return incoming;
        }
        if (equalsNullable(mergedTitle, previous.title)
                && equalsNullable(mergedNotes, previous.notes)
                && equalsNullable(mergedReleaseUrl, previous.releaseUrl)
                && equalsNullable(mergedApkUrl, previous.apkDownloadUrl)
                && mergedApkSize == previous.apkSizeBytes
                && equalsNullable(mergedApkSha256, previous.apkSha256)
                && mergedConflict == previous.checksumConflict) {
            return previous;
        }
        return new UpdateChecker.ReleaseInfo(
                incoming.tagName,
                mergedTitle,
                mergedNotes,
                mergedReleaseUrl,
                mergedApkUrl,
                mergedApkSize,
                mergedApkSha256,
                true,
                mergedConflict);
    }

    static boolean isAutoCheckEnabled() {
        Boolean override = autoCheckEnabledOverrideForTest;
        if (override != null) {
            return override;
        }
        if (checkRunnerForTest != null) {
            return true;
        }
        if (BuildConfig.DEBUG && debugSimulatedUpdate) {
            return true;
        }
        return !IS_INSTRUMENTATION_PROCESS;
    }

    static void initialize(Application application) {
        if (application == null) return;
        Context app = application.getApplicationContext();
        synchronized (LOCK) {
            if (initialized) return;
            initialized = true;
            appContext = app;
        }
        if (!IS_INSTRUMENTATION_PROCESS) {
            loadPendingUpdateFromDisk(app);
        }
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                synchronized (LOCK) {
                    SESSION_TRACKER.onActivityCreated(savedInstanceState != null);
                }
            }

            @Override
            public void onActivityStarted(Activity activity) {
                synchronized (LOCK) {
                    long previousSession = SESSION_TRACKER.currentSessionId();
                    SESSION_TRACKER.onActivityStarted(SystemClock.elapsedRealtime());
                    if (SESSION_TRACKER.currentSessionId() != previousSession) {
                        pendingPromptSessionId = 0L;
                        pendingPromptRelease = null;
                    }
                }
            }

            @Override
            public void onActivityResumed(Activity activity) {
                synchronized (LOCK) {
                    SESSION_TRACKER.onActivityResumed();
                }
                onForegroundActivityResumed(activity);
            }

            @Override
            public void onActivityPaused(Activity activity) {
                synchronized (LOCK) {
                    SESSION_TRACKER.onActivityPaused();
                }
            }

            @Override
            public void onActivityStopped(Activity activity) {
                synchronized (LOCK) {
                    SESSION_TRACKER.onActivityStopped(
                            activity.isChangingConfigurations(), SystemClock.elapsedRealtime());
                }
            }

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle outState) { }

            @Override
            public void onActivityDestroyed(Activity activity) { }
        });
    }

    static void addListener(Listener listener) {
        if (listener == null) return;
        LISTENERS.addIfAbsent(listener);
    }

    static void removeListener(Listener listener) {
        if (listener == null) return;
        LISTENERS.remove(listener);
    }

    static UpdateChecker.ReleaseInfo availableUpdate() {
        UpdateChecker.ReleaseInfo staleToClear = null;
        Context ctxToClear = null;
        UpdateChecker.ReleaseInfo current;
        String currentVersion = currentVersion();
        synchronized (LOCK) {
            if (availableUpdate != null && !isReleaseNewerThanCurrent(availableUpdate, currentVersion)) {
                staleToClear = availableUpdate;
                availableUpdate = null;
                pendingPromptSessionId = 0L;
                pendingPromptRelease = null;
                ctxToClear = appContext;
            }
            current = availableUpdate;
        }
        if (staleToClear != null && ctxToClear != null) {
            clearPendingUpdateOnDisk(ctxToClear);
        }
        return current;
    }

    /** Returns the latest confirmed update-check result if still valid for the installed version. */
    static UpdateChecker.Result lastConfirmedResult() {
        String currentVersion = currentVersion();
        synchronized (LOCK) {
            if (lastConfirmedResult == null) return null;
            if (lastConfirmedResult.status == UpdateChecker.Status.UPDATE_AVAILABLE) {
                if (availableUpdate != null && isReleaseNewerThanCurrent(availableUpdate, currentVersion)) {
                    return new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, availableUpdate);
                }
                return null;
            }
            if (lastConfirmedResult.release != null) {
                Integer cmp = UpdateChecker.compareVersions(lastConfirmedResult.release.tagName, currentVersion);
                if (cmp != null && cmp > 0) {
                    return null;
                }
            }
            return lastConfirmedResult;
        }
    }

    static long currentSessionId() {
        synchronized (LOCK) {
            return SESSION_TRACKER.currentSessionId();
        }
    }

    static void notifyInternalRecreate() {
        synchronized (LOCK) {
            SESSION_TRACKER.notifyInternalRecreate();
        }
    }

    static void notifyOutboundNavigation() {
        synchronized (LOCK) {
            SESSION_TRACKER.notifyOutboundNavigation(SystemClock.elapsedRealtime());
        }
    }

    static void notifyInstallerHandoff() {
        synchronized (LOCK) {
            SESSION_TRACKER.notifyInstallerHandoff(SystemClock.elapsedRealtime());
        }
    }

    static void setInstallFlowOwnerActive(Object owner, boolean active) {
        synchronized (LOCK) {
            SESSION_TRACKER.setInstallFlowOwnerActive(owner, active);
        }
    }

    static void suppressAutoPromptForNextOrCurrentSession() {
        synchronized (LOCK) {
            SESSION_TRACKER.suppressAutoPromptForNextOrCurrentSession();
            pendingPromptSessionId = 0L;
            pendingPromptRelease = null;
        }
    }

    /** Returns the pending auto-prompt for the current foreground session without consuming it. */
    static PendingPrompt peekPendingAutoPrompt() {
        String currentVersion = currentVersion();
        synchronized (LOCK) {
            if (pendingPromptRelease == null || pendingPromptSessionId <= 0L) {
                return null;
            }
            if (!SESSION_TRACKER.canAutoPromptForSession(pendingPromptSessionId)
                    || !isReleaseNewerThanCurrent(pendingPromptRelease, currentVersion)) {
                pendingPromptSessionId = 0L;
                pendingPromptRelease = null;
                return null;
            }
            return new PendingPrompt(pendingPromptSessionId, pendingPromptRelease);
        }
    }

    /** Atomically claims and consumes the pending auto-prompt for the current foreground session. */
    static PendingPrompt claimPendingAutoPrompt() {
        String currentVersion = currentVersion();
        synchronized (LOCK) {
            if (pendingPromptRelease == null || pendingPromptSessionId <= 0L) {
                return null;
            }
            if (!SESSION_TRACKER.canAutoPromptForSession(pendingPromptSessionId)
                    || !isReleaseNewerThanCurrent(pendingPromptRelease, currentVersion)) {
                pendingPromptSessionId = 0L;
                pendingPromptRelease = null;
                return null;
            }
            PendingPrompt claimed = new PendingPrompt(pendingPromptSessionId, pendingPromptRelease);
            SESSION_TRACKER.consumeAutoPrompt(pendingPromptSessionId);
            pendingPromptSessionId = 0L;
            pendingPromptRelease = null;
            return claimed;
        }
    }

    static void consumePendingAutoPrompt(long sessionId) {
        synchronized (LOCK) {
            SESSION_TRACKER.consumeAutoPrompt(sessionId);
            if (pendingPromptSessionId == sessionId) {
                pendingPromptSessionId = 0L;
                pendingPromptRelease = null;
            }
        }
    }

    /**
     * Ensures the current foreground session runs its launch auto-check once, regardless of which
     * Vigil activity resumed on top of the task stack, and survives configuration/theme recreations.
     */
    static boolean onForegroundActivityResumed(Context context) {
        if (context == null || !isAutoCheckEnabled()) {
            return false;
        }
        final Context app = context.getApplicationContext();
        final long sessionId;
        final UpdateChecker.Result reusedResult;
        final boolean coalesceWithInFlight;
        final int generation;
        final UpdateChecker.ReleaseInfo notifyIfPromptQueued;
        synchronized (LOCK) {
            if (appContext == null) {
                appContext = app;
            }
            if (!SESSION_TRACKER.shouldStartAutoCheckForCurrentSession()) {
                return false;
            }
            sessionId = SESSION_TRACKER.markAutoCheckStartedForCurrentSession();

            // Always prefer coalescing with an already in-flight fresh check over reusing older cache.
            if (inFlight) {
                PENDING_CALLBACKS.add(new PendingCallback(null, sessionId, true));
                coalesceWithInFlight = true;
                reusedResult = null;
                generation = -1;
                notifyIfPromptQueued = null;
            } else {
                coalesceWithInFlight = false;
                long now = SystemClock.elapsedRealtime();
                String currentVersion = currentVersion();
                if (lastConfirmedResult != null
                        && shouldReuseRecentCheck(lastConfirmedResult.status, lastConfirmedElapsedMs,
                                now, AUTO_CHECK_MIN_INTERVAL_MS)) {
                    if (lastConfirmedResult.status == UpdateChecker.Status.UPDATE_AVAILABLE) {
                        UpdateChecker.ReleaseInfo candidate = availableUpdate != null
                                ? availableUpdate : lastConfirmedResult.release;
                        reusedResult = isReleaseNewerThanCurrent(candidate, currentVersion)
                                ? new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, candidate)
                                : null;
                    } else {
                        reusedResult = lastConfirmedResult;
                    }
                } else {
                    reusedResult = null;
                }

                if (reusedResult != null) {
                    generation = -1;
                    if (reusedResult.status == UpdateChecker.Status.UPDATE_AVAILABLE
                            && reusedResult.release != null
                            && SESSION_TRACKER.canAutoPromptForSession(sessionId)) {
                        pendingPromptSessionId = sessionId;
                        pendingPromptRelease = reusedResult.release;
                        notifyIfPromptQueued = availableUpdate != null
                                ? availableUpdate : reusedResult.release;
                    } else {
                        notifyIfPromptQueued = null;
                    }
                } else {
                    inFlight = true;
                    generation = ++requestGen;
                    PENDING_CALLBACKS.add(new PendingCallback(null, sessionId, true));
                    notifyIfPromptQueued = null;
                }
            }
        }
        if (coalesceWithInFlight) {
            return true;
        }
        if (reusedResult != null) {
            if (notifyIfPromptQueued != null) {
                notifyListeners(notifyIfPromptQueued);
            }
            return true;
        }
        activeFuture = WORKER.submit(() -> runCheckOnWorker(app, generation));
        return true;
    }

    /** Always performs a fresh update check (0s debounce) for manual taps in About. */
    static void checkManually(Context context, CheckCallback callback) {
        if (context == null) {
            if (callback != null) {
                postToMain(() -> callback.onCheckCompleted(UpdateChecker.Result.error(), 0L));
            }
            return;
        }
        Context app = context.getApplicationContext();
        final long sessionId;
        final int generation;
        final boolean alreadyInFlight;
        synchronized (LOCK) {
            if (appContext == null) {
                appContext = app;
            }
            sessionId = SESSION_TRACKER.currentSessionId();
            if (callback != null) {
                PENDING_CALLBACKS.add(new PendingCallback(callback, sessionId, false));
            }
            if (inFlight) {
                alreadyInFlight = true;
                generation = -1;
            } else {
                alreadyInFlight = false;
                inFlight = true;
                generation = ++requestGen;
            }
        }
        if (!alreadyInFlight) {
            activeFuture = WORKER.submit(() -> runCheckOnWorker(app, generation));
        }
    }

    /** Debug-only helper for deterministic local emulator testing of the update prompt and red dots. */
    static void setDebugSimulateUpdate(Context context, boolean enable) {
        if (!BuildConfig.DEBUG || context == null) return;
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            appContext = app;
            debugSimulatedUpdate = enable;
            lastConfirmedResult = null;
            lastConfirmedElapsedMs = -1L;
            pendingPromptSessionId = 0L;
            pendingPromptRelease = null;
            if (enable) {
                SESSION_TRACKER.startExplicitSession();
            } else {
                availableUpdate = null;
            }
        }
        if (!enable) {
            clearPendingUpdateOnDisk(app);
            notifyListeners(null);
        }
    }

    static UpdateChecker.ReleaseInfo buildDebugSampleRelease() {
        String notes = "## 更新内容\n\n"
                + "- 启动自动检查更新：打开应用时在前台自动检查 GitHub Releases 最新版本，发现新版本后直接展示更新日志并支持原地下载安装。\n"
                + "- 多入口小红点引导：有待更新版本时，在底栏「设置」、设置页「关于」入口以及关于页 Vigil Logo 右上角同步展示小红点提醒。\n"
                + "- 隐私与流量优化：使用 HTTP `ETag` 条件协商（`304 Not Modified`），零后台常驻、不触发匿名限流。\n\n"
                + "更多版本历史请查看 [GitHub Releases](https://github.com/qhsailing/vigil/releases)。\n\n"
                + "## APK SHA-256\n\n"
                + "```\n"
                + DEBUG_SAMPLE_SHA256 + "  Vigil.apk\n"
                + "```";
        return new UpdateChecker.ReleaseInfo(
                "v9.9.0",
                "Vigil v9.9.0",
                notes,
                "https://github.com/qhsailing/vigil/releases/tag/v9.9.0",
                "https://github.com/qhsailing/vigil/releases/download/v9.9.0/Vigil.apk",
                1_887_436L,
                DEBUG_SAMPLE_SHA256);
    }

    private static void runCheckOnWorker(Context app, int generation) {
        String version = currentVersion();
        UpdateChecker.Result result;
        try {
            CheckRunner testRunner = checkRunnerForTest;
            if (testRunner != null) {
                result = testRunner.check(app, version);
            } else if (BuildConfig.DEBUG && debugSimulatedUpdate) {
                result = new UpdateChecker.Result(
                        UpdateChecker.Status.UPDATE_AVAILABLE, buildDebugSampleRelease());
            } else {
                ensurePersistentCacheSeeded(app);
                result = UpdateChecker.checkLatest(app, version);
            }
        } catch (RuntimeException ignored) {
            result = UpdateChecker.Result.error();
        }
        if (result == null) {
            result = UpdateChecker.Result.error();
        }

        final UpdateChecker.Result finalResult;
        final List<PendingCallback> callbacksToRun;
        final UpdateChecker.ReleaseInfo updatedAvailable;
        final boolean shouldNotifyListeners;
        final boolean persistPending;
        final boolean clearPending;
        synchronized (LOCK) {
            if (generation != requestGen) {
                return;
            }
            inFlight = false;
            callbacksToRun = new ArrayList<>(PENDING_CALLBACKS);
            PENDING_CALLBACKS.clear();

            UpdateChecker.ReleaseInfo previous = availableUpdate;
            UpdateChecker.ReleaseInfo next = nextAvailableUpdate(result, previous, version);
            availableUpdate = next;
            boolean availableChanged = !sameRelease(previous, next);

            if (result.status == UpdateChecker.Status.UPDATE_AVAILABLE && next != null) {
                finalResult = new UpdateChecker.Result(UpdateChecker.Status.UPDATE_AVAILABLE, next);
            } else {
                finalResult = result;
            }

            if (isConfirmedStatus(finalResult.status)) {
                lastConfirmedResult = finalResult;
                lastConfirmedElapsedMs = SystemClock.elapsedRealtime();
            }

            boolean promptQueued = false;
            if (finalResult.status == UpdateChecker.Status.UPDATE_AVAILABLE && next != null) {
                for (PendingCallback pending : callbacksToRun) {
                    if (pending.autoSessionCheck && SESSION_TRACKER.canAutoPromptForSession(pending.sessionId)) {
                        pendingPromptSessionId = pending.sessionId;
                        pendingPromptRelease = next;
                        promptQueued = true;
                        break;
                    }
                }
            } else if (finalResult.status == UpdateChecker.Status.UP_TO_DATE
                    || finalResult.status == UpdateChecker.Status.AHEAD_OF_LATEST) {
                pendingPromptSessionId = 0L;
                pendingPromptRelease = null;
            }

            shouldNotifyListeners = availableChanged || promptQueued
                    || (finalResult.status == UpdateChecker.Status.UP_TO_DATE
                    || finalResult.status == UpdateChecker.Status.AHEAD_OF_LATEST);
            persistPending = finalResult.status == UpdateChecker.Status.UPDATE_AVAILABLE && next != null;
            clearPending = (finalResult.status == UpdateChecker.Status.UP_TO_DATE
                    || finalResult.status == UpdateChecker.Status.AHEAD_OF_LATEST)
                    || (previous != null && next == null);
            updatedAvailable = next;
        }

        if (persistPending && !IS_INSTRUMENTATION_PROCESS && !debugSimulatedUpdate) {
            savePendingUpdateToDisk(app, updatedAvailable);
        } else if (clearPending && !IS_INSTRUMENTATION_PROCESS) {
            clearPendingUpdateOnDisk(app);
        }

        if (!debugSimulatedUpdate) {
            boolean hasManual = false;
            for (PendingCallback pending : callbacksToRun) {
                if (!pending.autoSessionCheck) {
                    hasManual = true;
                    break;
                }
            }
            AnalyticsRuntime.recordUpdateCheckResult(
                    app, hasManual ? "manual" : "auto_launch", finalResult);
        }

        postToMain(() -> {
            if (shouldNotifyListeners) {
                for (Listener listener : LISTENERS) {
                    listener.onUpdateStateChanged(updatedAvailable);
                }
            }
            for (PendingCallback pending : callbacksToRun) {
                if (pending.callback != null) {
                    pending.callback.onCheckCompleted(finalResult, pending.sessionId);
                }
            }
        });
    }

    private static void notifyListeners(UpdateChecker.ReleaseInfo release) {
        postToMain(() -> {
            for (Listener listener : LISTENERS) {
                listener.onUpdateStateChanged(release);
            }
        });
    }

    private static void postToMain(Runnable runnable) {
        Handler handler = mainHandler;
        if (handler == null) {
            handler = new Handler(Looper.getMainLooper());
            mainHandler = handler;
        }
        handler.post(runnable);
    }

    private static void ensurePersistentCacheSeeded(Context app) {
        synchronized (LOCK) {
            if (cacheSeeded) return;
            cacheSeeded = true;
        }
        SharedPreferences sp = prefs(app);
        String url = sp.getString(KEY_ETAG_URL, null);
        String etag = sp.getString(KEY_ETAG_VALUE, null);
        UpdateChecker.ReleaseInfo cached = readRelease(sp,
                KEY_CACHED_TAG_NAME, KEY_CACHED_TITLE, KEY_CACHED_NOTES,
                KEY_CACHED_RELEASE_URL, KEY_CACHED_APK_URL, KEY_CACHED_APK_SIZE,
                KEY_CACHED_APK_SHA256, KEY_CACHED_FROM_FALLBACK, KEY_CACHED_CHECKSUM_CONFLICT);
        UpdateChecker.configurePersistentCache(url, etag, cached, (newUrl, newEtag, newRelease) -> {
            if (IS_INSTRUMENTATION_PROCESS) return;
            saveEtagCacheToDisk(app, newUrl, newEtag, newRelease);
        });
    }

    private static void loadPendingUpdateFromDisk(Context app) {
        SharedPreferences sp = prefs(app);
        UpdateChecker.ReleaseInfo pending = readRelease(sp,
                KEY_PENDING_TAG_NAME, KEY_PENDING_TITLE, KEY_PENDING_NOTES,
                KEY_PENDING_RELEASE_URL, KEY_PENDING_APK_URL, KEY_PENDING_APK_SIZE,
                KEY_PENDING_APK_SHA256, KEY_PENDING_FROM_FALLBACK, KEY_PENDING_CHECKSUM_CONFLICT);
        if (pending == null) return;
        if (isReleaseNewerThanCurrent(pending, currentVersion())) {
            synchronized (LOCK) {
                if (availableUpdate == null) {
                    availableUpdate = pending;
                }
            }
        } else {
            clearPendingUpdateOnDisk(app);
        }
    }

    private static void saveEtagCacheToDisk(Context app, String url, String etag,
            UpdateChecker.ReleaseInfo release) {
        SharedPreferences.Editor editor = prefs(app).edit();
        if (url == null || etag == null || release == null) {
            editor.remove(KEY_ETAG_URL)
                    .remove(KEY_ETAG_VALUE)
                    .remove(KEY_CACHED_TAG_NAME)
                    .remove(KEY_CACHED_TITLE)
                    .remove(KEY_CACHED_NOTES)
                    .remove(KEY_CACHED_RELEASE_URL)
                    .remove(KEY_CACHED_APK_URL)
                    .remove(KEY_CACHED_APK_SIZE)
                    .remove(KEY_CACHED_APK_SHA256)
                    .remove(KEY_CACHED_FROM_FALLBACK)
                    .remove(KEY_CACHED_CHECKSUM_CONFLICT);
        } else {
            editor.putString(KEY_ETAG_URL, url)
                    .putString(KEY_ETAG_VALUE, etag);
            writeRelease(editor, release,
                    KEY_CACHED_TAG_NAME, KEY_CACHED_TITLE, KEY_CACHED_NOTES,
                    KEY_CACHED_RELEASE_URL, KEY_CACHED_APK_URL, KEY_CACHED_APK_SIZE,
                    KEY_CACHED_APK_SHA256, KEY_CACHED_FROM_FALLBACK, KEY_CACHED_CHECKSUM_CONFLICT);
        }
        editor.apply();
    }

    private static void savePendingUpdateToDisk(Context app, UpdateChecker.ReleaseInfo release) {
        if (release == null) {
            clearPendingUpdateOnDisk(app);
            return;
        }
        SharedPreferences.Editor editor = prefs(app).edit();
        writeRelease(editor, release,
                KEY_PENDING_TAG_NAME, KEY_PENDING_TITLE, KEY_PENDING_NOTES,
                KEY_PENDING_RELEASE_URL, KEY_PENDING_APK_URL, KEY_PENDING_APK_SIZE,
                KEY_PENDING_APK_SHA256, KEY_PENDING_FROM_FALLBACK, KEY_PENDING_CHECKSUM_CONFLICT);
        editor.apply();
    }

    private static void clearPendingUpdateOnDisk(Context app) {
        prefs(app).edit()
                .remove(KEY_PENDING_TAG_NAME)
                .remove(KEY_PENDING_TITLE)
                .remove(KEY_PENDING_NOTES)
                .remove(KEY_PENDING_RELEASE_URL)
                .remove(KEY_PENDING_APK_URL)
                .remove(KEY_PENDING_APK_SIZE)
                .remove(KEY_PENDING_APK_SHA256)
                .remove(KEY_PENDING_FROM_FALLBACK)
                .remove(KEY_PENDING_CHECKSUM_CONFLICT)
                .apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static void writeRelease(SharedPreferences.Editor editor, UpdateChecker.ReleaseInfo release,
            String keyTag, String keyTitle, String keyNotes, String keyReleaseUrl,
            String keyApkUrl, String keyApkSize, String keyApkSha, String keyFromFallback,
            String keyChecksumConflict) {
        editor.putString(keyTag, release.tagName)
                .putString(keyTitle, release.title)
                .putString(keyNotes, release.notes)
                .putString(keyReleaseUrl, release.releaseUrl)
                .putString(keyApkUrl, release.apkDownloadUrl)
                .putLong(keyApkSize, release.apkSizeBytes)
                .putString(keyApkSha, release.apkSha256)
                .putBoolean(keyFromFallback, release.fromFallbackPage)
                .putBoolean(keyChecksumConflict, release.checksumConflict);
    }

    private static UpdateChecker.ReleaseInfo readRelease(SharedPreferences sp,
            String keyTag, String keyTitle, String keyNotes, String keyReleaseUrl,
            String keyApkUrl, String keyApkSize, String keyApkSha, String keyFromFallback,
            String keyChecksumConflict) {
        String tagName = sp.getString(keyTag, null);
        if (tagName == null || tagName.trim().isEmpty()) {
            return null;
        }
        String title = sp.getString(keyTitle, tagName);
        String notes = sp.getString(keyNotes, "");
        String releaseUrl = sp.getString(keyReleaseUrl, UpdateChecker.RELEASES_URL);
        if (!UpdateChecker.isTrustedGitHubRepoUrl(releaseUrl)) {
            releaseUrl = UpdateChecker.RELEASES_URL;
        }
        String apkUrl = sp.getString(keyApkUrl, null);
        long apkSize = sp.getLong(keyApkSize, -1L);
        String apkSha = sp.getString(keyApkSha, null);
        boolean fromFallback = sp.getBoolean(keyFromFallback, false);
        boolean checksumConflict = sp.getBoolean(keyChecksumConflict, false);
        return new UpdateChecker.ReleaseInfo(
                tagName, title, notes, releaseUrl, apkUrl, apkSize, apkSha, fromFallback, checksumConflict);
    }

    static String currentVersion() {
        String override = currentVersionOverrideForTest;
        return override != null ? override : BuildConfig.VERSION_NAME;
    }

    static boolean sameRelease(UpdateChecker.ReleaseInfo a, UpdateChecker.ReleaseInfo b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return equalsNullable(a.tagName, b.tagName)
                && equalsNullable(a.title, b.title)
                && equalsNullable(a.notes, b.notes)
                && equalsNullable(a.releaseUrl, b.releaseUrl)
                && equalsNullable(a.apkDownloadUrl, b.apkDownloadUrl)
                && a.apkSizeBytes == b.apkSizeBytes
                && equalsNullable(a.apkSha256, b.apkSha256)
                && a.fromFallbackPage == b.fromFallbackPage
                && a.checksumConflict == b.checksumConflict;
    }

    private static boolean equalsNullable(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static boolean detectInstrumentationProcess() {
        try {
            Class<?> registry = Class.forName("androidx.test.platform.app.InstrumentationRegistry");
            Object inst = registry.getMethod("getInstrumentation").invoke(null);
            return inst != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // --- Test-only helpers ---

    @SuppressLint("ApplySharedPref")
    static void resetForTest(Context context) {
        Future<?> pending;
        synchronized (LOCK) {
            requestGen++;
            inFlight = false;
            PENDING_CALLBACKS.clear();
            pending = activeFuture;
            activeFuture = null;
            availableUpdate = null;
            lastConfirmedResult = null;
            lastConfirmedElapsedMs = -1L;
            pendingPromptSessionId = 0L;
            pendingPromptRelease = null;
            cacheSeeded = false;
            debugSimulatedUpdate = false;
            checkRunnerForTest = null;
            autoCheckEnabledOverrideForTest = null;
            currentVersionOverrideForTest = null;
            SESSION_TRACKER.reset();
        }
        if (pending != null) {
            pending.cancel(true);
        }
        UpdateChecker.clearClientCacheForTest();
        if (context != null) {
            prefs(context).edit().clear().commit();
        }
        notifyListeners(null);
    }

    static void startExplicitSessionForTest() {
        synchronized (LOCK) {
            SESSION_TRACKER.startExplicitSession();
            pendingPromptSessionId = 0L;
            pendingPromptRelease = null;
        }
    }

    static void clearRecentCheckCacheForTest() {
        synchronized (LOCK) {
            lastConfirmedResult = null;
            lastConfirmedElapsedMs = -1L;
        }
    }

    static void awaitWorkerIdleForTest() {
        try {
            WORKER.submit(() -> { }).get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) { }
    }
}

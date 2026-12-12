package com.vigil.app;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * Process-scoped, strictly foreground-only, zero-background anonymous analytics dispatcher.
 *
 * Maintains two physically separated in-memory queues:
 * - REGULAR_QUEUE: product, diagnostic, and interaction events tied only to the sandbox random
 *   UUIDv4 (with device model, ROM build/region, and structural prohibition on app package names),
 *   sent in one foreground /batch/ POST.
 * - UNLINKED_QUEUE: single-app compatibility signals (`watched_app_signal`), each assigned a
 *   fresh one-time random UUIDv4 and UTC day-level timestamp, stripped of cross-fingerprinting
 *   fields (`install_id`, `device_model`, `rom_version`, `rom_region`, `android_api`, `locale`,
 *   `theme_mode`, `app_version_code`, `channel`, `$lib_version`), and dispatched in isolated
 *   single-event foreground POSTs with bidirectional 5–12s randomized stagger relative to regular
 *   batches and adjacent single-app requests.
 *
 * Never runs background services, jobs, wake locks, or post-background network flushes.
 */
final class AnalyticsRuntime {
    record DeviceProfile(String romFamily, String deviceModel, String romVersion, String romRegion) { }

    static final int MAX_REGULAR_QUEUE_SIZE = 32;
    static final int MAX_UNLINKED_QUEUE_SIZE = 20;
    static final int MAX_DAILY_WATCHED_SAMPLE = 8;
    static final int MAX_SEND_ATTEMPTS = 2;

    static final long NORMAL_FLUSH_DELAY_MS = 2_500L;
    static final long UNLINKED_STAGGER_MIN_MS = 5_000L;
    static final long UNLINKED_STAGGER_MAX_MS = 12_000L;
    static final long TRANSIENT_COOLDOWN_MS = 60_000L;
    static final long MAX_EVENT_AGE_MS = 10L * 60_000L;
    private static final long SHIZUKU_GRANT_SUPPRESS_EXTERNAL_MS = 10_000L;

    private static final Object LOCK = new Object();
    private static final boolean IS_INSTRUMENTATION_PROCESS = detectInstrumentationProcess();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "vigil-analytics");
        thread.setDaemon(true);
        return thread;
    });

    private static final ArrayDeque<AnalyticsJson.EventRecord> REGULAR_QUEUE = new ArrayDeque<>();
    private static final ArrayDeque<AnalyticsJson.EventRecord> UNLINKED_QUEUE = new ArrayDeque<>();

    private static volatile Handler mainHandler;
    private static Context appContext;
    private static boolean initialized;
    private static int startedActivityCount;
    private static long dispatchEpoch;
    private static boolean flushInFlight;
    private static boolean dailySampleInFlight;
    private static long cooldownUntilElapsedMs;

    // Bidirectional spacing and fair alternation between regular batches and single-app signals.
    private static long nextRegularAllowedElapsedMs;
    private static long nextUnlinkedAllowedElapsedMs;
    private static boolean lastFlushWasRegular;
    private static AnalyticsTransport.CancelHandle activeCancelHandle;

    // Session deduplication state (protected by LOCK).
    private static long lastAppOpenSessionId = -1L;
    private static long lastSnapshotSessionId = -1L;
    private static long lastTabSessionId = -1L;
    private static String lastTabId;
    private static long lastGuidanceSessionId = -1L;
    private static final Set<String> SEEN_GUIDANCE_KINDS_IN_SESSION = new HashSet<>();
    private static long lastShizukuGrantElapsedMs = -1L;
    private static DeviceProfile cachedDeviceProfile;

    // Test hooks; always null in production.
    static volatile Boolean configuredOverrideForTest;
    static volatile AnalyticsTransport transportOverrideForTest;
    static volatile Long flushDelayOverrideMsForTest;
    static volatile Long unlinkedDelayOverrideMsForTest;
    static volatile Boolean onlineOverrideForTest;
    static volatile Boolean foregroundOverrideForTest;
    static volatile Long elapsedRealtimeOverrideMsForTest;
    static volatile DeviceProfile deviceProfileOverrideForTest;

    private static final Runnable FLUSH_RUNNABLE = AnalyticsRuntime::triggerFlushIfEligible;
    private static final Runnable RESCHEDULE_FLUSH_RUNNABLE = AnalyticsRuntime::rescheduleFlushOnMain;

    private AnalyticsRuntime() { }

    static void initialize(Application application) {
        if (application == null) return;
        Context app = application.getApplicationContext();
        synchronized (LOCK) {
            if (initialized) return;
            initialized = true;
            appContext = app;
        }
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity activity, Bundle savedInstanceState) { }

            @Override public void onActivityStarted(Activity activity) {
                boolean becameForeground;
                synchronized (LOCK) {
                    boolean wasBackground = startedActivityCount == 0;
                    startedActivityCount++;
                    becameForeground = wasBackground;
                }
                if (becameForeground) {
                    onAppEnteredForeground(activity.getApplicationContext());
                }
            }

            @Override public void onActivityResumed(Activity activity) { }
            @Override public void onActivityPaused(Activity activity) { }

            @Override public void onActivityStopped(Activity activity) {
                boolean wentBackground;
                synchronized (LOCK) {
                    startedActivityCount = Math.max(0, startedActivityCount - 1);
                    wentBackground = startedActivityCount == 0 && !activity.isChangingConfigurations();
                }
                if (wentBackground) {
                    onAppEnteredBackground();
                }
            }

            @Override public void onActivitySaveInstanceState(Activity activity, Bundle outState) { }
            @Override public void onActivityDestroyed(Activity activity) { }
        });
    }

    static boolean isConfigured() {
        Boolean override = configuredOverrideForTest;
        if (override != null) return override;
        return !IS_INSTRUMENTATION_PROCESS && AnalyticsConfig.isConfigured();
    }

    static boolean canRecord(Context context) {
        return context != null && isConfigured();
    }

    static void markShizukuGrantJustCompleted() {
        synchronized (LOCK) {
            lastShizukuGrantElapsedMs = nowElapsedMs();
        }
    }

    static DeviceProfile resolveDeviceProfile() {
        DeviceProfile override = deviceProfileOverrideForTest;
        if (override != null) return override;
        synchronized (LOCK) {
            if (cachedDeviceProfile != null) return cachedDeviceProfile;
        }
        HyperOsVersion.Info info = HyperOsVersion.readCurrent();
        String romFamily = AnalyticsConfig.classifyRomFamily(info);
        String deviceModel = AnalyticsConfig.sanitizeDeviceModel(Build.MODEL);
        String romVersion = AnalyticsConfig.resolveRomVersion(
                info, Build.VERSION.INCREMENTAL, Build.DISPLAY);
        String miOsIncremental = HyperOsVersion.readSystemProperty(HyperOsVersion.PROP_MI_OS_INCREMENTAL);
        String miuiBuildRegion = HyperOsVersion.readSystemProperty(HyperOsVersion.PROP_MIUI_BUILD_REGION);
        String romRegion = AnalyticsConfig.resolveRomRegion(
                info,
                romVersion,
                miOsIncremental,
                Build.VERSION.INCREMENTAL,
                miuiBuildRegion,
                Build.MANUFACTURER,
                Build.BRAND);
        DeviceProfile resolved = new DeviceProfile(romFamily, deviceModel, romVersion, romRegion);
        synchronized (LOCK) {
            cachedDeviceProfile = resolved;
        }
        return resolved;
    }

    static String resolveRomFamily() {
        return resolveDeviceProfile().romFamily();
    }

    static String resolveChannel() {
        return AnalyticsConfig.resolveChannel(
                BuildConfig.ANALYTICS_CHANNEL, BuildConfig.VERSION_NAME, BuildConfig.DEBUG);
    }

    // --- 18 typed event recorders (17 regular + 1 unlinked single-app signal) ---

    static void recordAppOpen(
            Context context,
            String entry,
            boolean explicitExternalEntry,
            Locale locale,
            String themeMode,
            boolean darkActive,
            boolean grantReady,
            Boolean gmsAvailable,
            boolean tileAdded) {
        if (!canRecord(context)) return;
        long sessionId = UpdateRuntime.currentSessionId();
        synchronized (LOCK) {
            if (!explicitExternalEntry && sessionId == lastAppOpenSessionId) {
                return;
            }
            lastAppOpenSessionId = sessionId;
        }
        Map<String, Object> props = baseRegularProps();
        props.put("entry", safeEnum(entry, "other"));
        props.put("locale", AnalyticsConfig.classifyLocale(locale));
        props.put("theme_mode", safeEnum(themeMode, "system"));
        props.put("dark_active", darkActive);
        props.put("grant_ready", grantReady);
        props.put("gms_available", AnalyticsConfig.triState(gmsAvailable));
        props.put("tile_added", tileAdded);
        enqueueRegular(context, "app_open", props);
    }

    static void recordGrantFlowStart(
            Context context,
            String method,
            String trigger,
            String shizukuState,
            boolean restrictedFixOnly) {
        if (!canRecord(context)) return;
        Map<String, Object> props = baseRegularProps();
        props.put("method", safeEnum(method, "other"));
        props.put("trigger", safeEnum(trigger, "settings_button"));
        props.put("shizuku_state", safeEnum(shizukuState, "not_installed"));
        props.put("restricted_fix_only", restrictedFixOnly);
        enqueueRegular(context, "grant_flow_start", props);
    }

    static void recordGrantFlowResult(Context context, String method, String outcome) {
        if (!canRecord(context)) return;
        Map<String, Object> props = baseRegularProps();
        props.put("method", safeEnum(method, "other"));
        props.put("outcome", safeEnum(outcome, "failed"));
        enqueueRegular(context, "grant_flow_result", props);
    }

    static void observeAndRecordGrantState(Context context) {
        if (!canRecord(context)) return;
        Context app = context.getApplicationContext();
        boolean hasDump = app.checkSelfPermission(DirectGmsAccess.DUMP) == PackageManager.PERMISSION_GRANTED;
        boolean hasUsagePerm = app.checkSelfPermission(DirectGmsAccess.USAGE) == PackageManager.PERMISSION_GRANTED;
        boolean readyNow = DirectGmsAccess.isReady(app);
        boolean usageAppOpAllowed;
        if (readyNow) {
            usageAppOpAllowed = true;
        } else if (hasDump && hasUsagePerm) {
            usageAppOpAllowed = false;
        } else {
            usageAppOpAllowed = isUsageAppOpAllowed(app);
        }
        boolean restrictedDeniedNow = readyNow && DirectGmsAccess.isRestrictedSettingsDenied(app);
        boolean suppressExternal;
        synchronized (LOCK) {
            long now = nowElapsedMs();
            suppressExternal = ShizukuBridge.isGrantInFlight()
                    || ShizukuBridge.isGrantSessionActive()
                    || (lastShizukuGrantElapsedMs > 0L
                            && now >= lastShizukuGrantElapsedMs
                            && now - lastShizukuGrantElapsedMs < SHIZUKU_GRANT_SUPPRESS_EXTERNAL_MS);
        }
        AnalyticsPreferences.GrantTransition transition = AnalyticsPreferences.observeGrantState(
                app,
                readyNow,
                hasDump,
                hasUsagePerm,
                usageAppOpAllowed,
                restrictedDeniedNow,
                suppressExternal);
        if (transition == AnalyticsPreferences.GrantTransition.NONE) return;

        if (transition == AnalyticsPreferences.GrantTransition.EXTERNAL_ADB_GRANTED) {
            recordGrantFlowResult(
                    app,
                    "adb_external",
                    restrictedDeniedNow ? "success_restricted_blocked" : "success");
            return;
        }
        String degradeKind;
        switch (transition) {
            case DEGRADED_USAGE_APPOP_REVOKED:
                degradeKind = "usage_appop_revoked";
                break;
            case DEGRADED_ALL_PERMISSIONS_REVOKED:
                degradeKind = "all_permissions_revoked";
                break;
            case DEGRADED_PARTIAL_REVOKED:
                degradeKind = "partial_permission_revoked";
                break;
            case RESTRICTED_SETTINGS_WARNING:
                degradeKind = "restricted_settings_blocked_warning";
                break;
            default:
                return;
        }
        Map<String, Object> props = baseRegularProps();
        props.put("degrade_kind", degradeKind);
        props.put("has_dump", hasDump);
        props.put("has_usage_perm", hasUsagePerm);
        props.put("usage_appop_allowed", usageAppOpAllowed);
        props.put("restricted_settings_denied", restrictedDeniedNow);
        enqueueRegular(app, "grant_degraded", props);
    }

    static boolean hasRecordedDiagnosticSnapshotForCurrentSession() {
        long sessionId = UpdateRuntime.currentSessionId();
        synchronized (LOCK) {
            return sessionId == lastSnapshotSessionId;
        }
    }

    static void recordDiagnosticSnapshot(
            Context context,
            boolean grantReady,
            EnhancedStatus.Snapshot enhanced,
            NetworkProbe.State networkState,
            SystemPushPolicy policy,
            boolean romSupported,
            Boolean gmsListed,
            EnvironmentUiModel.Evaluation envEval,
            int watchedCount,
            int watchedAttentionCount) {
        if (!canRecord(context)) return;
        long sessionId = UpdateRuntime.currentSessionId();
        synchronized (LOCK) {
            if (sessionId == lastSnapshotSessionId) {
                return;
            }
            lastSnapshotSessionId = sessionId;
        }
        long nowElapsed = SystemClock.elapsedRealtime();
        EnhancedStatus.Result fcmResult = enhanced != null
                ? enhanced.currentResult(nowElapsed) : EnhancedStatus.Result.NOT_CHECKED;
        GmsConnectionState.Stability stability = enhanced != null
                ? enhanced.currentStability(nowElapsed) : GmsConnectionState.Stability.NONE;
        Boolean gmsAvailable = policy != null ? policy.gmsAvailable() : null;
        Boolean autoSync = policy != null ? policy.autoSyncEnabled() : null;
        Boolean gmsDoze = policy != null ? policy.gmsIgnoresDoze() : null;
        GreezerParser.Report freezer = grantReady && policy != null ? policy.gmsFreezer() : null;
        DeviceIdleParser.DeepDozeInfo deepDoze = grantReady && policy != null ? policy.deepDoze() : null;

        String gmsUnrestrictedState;
        if (!romSupported) {
            gmsUnrestrictedState = "not_applicable";
        } else if (!Boolean.TRUE.equals(gmsAvailable)) {
            gmsUnrestrictedState = "gms_unavailable";
        } else if (gmsListed == null) {
            gmsUnrestrictedState = "list_unavailable";
        } else {
            gmsUnrestrictedState = gmsListed ? "listed" : "unlisted";
        }

        Map<String, Object> props = baseRegularProps();
        props.put("grant_ready", grantReady);
        props.put("fcm_status", classifyFcmStatus(grantReady, fcmResult));
        props.put("network_state", classifyNetworkState(networkState));
        props.put("gms_available", AnalyticsConfig.triState(gmsAvailable));
        props.put("auto_sync", AnalyticsConfig.triState(autoSync));
        props.put("gms_doze_exempt", Boolean.TRUE.equals(gmsAvailable) ? AnalyticsConfig.triState(gmsDoze) : "na");
        props.put("gms_unrestricted_state", gmsUnrestrictedState);
        props.put("env_badge", classifyEnvBadge(envEval));
        props.put("drops_24h_bucket", AnalyticsConfig.bucketCount24h(stability.totalDrops24h()));
        props.put("max_delay_24h_bucket", AnalyticsConfig.bucketLatencySec24h(stability.maxLatencySec24h()));
        props.put("dominant_disconnect_reason",
                AnalyticsConfig.classifyDisconnectReason(stability.totalDrops24h(), stability.dominantError24h()));
        props.put("disconnect_guidance",
                AnalyticsConfig.classifyDisconnectGuidance(DisconnectGuidancePolicy.evaluate(stability)));
        props.put("freezes_24h_bucket",
                AnalyticsConfig.bucketCount24h(freezer != null ? freezer.freezeCount() : null));
        props.put("freeze_net_suspended",
                freezer == null ? "unavailable" : (freezer.netFreezeObserved() ? "true" : "false"));
        props.put("deep_doze_state", AnalyticsConfig.classifyDeepDoze(grantReady, deepDoze));
        props.put("watched_apps_bucket", AnalyticsConfig.bucketWatchedCount(watchedCount));
        props.put("watched_attention_bucket", AnalyticsConfig.bucketAttentionCount(watchedAttentionCount));
        enqueueRegular(context, "diagnostic_snapshot", props);
    }

    static void recordGmsUnrestrictedAction(Context context, String stage, String outcome) {
        if (!canRecord(context)) return;
        Map<String, Object> props = baseRegularProps();
        props.put("stage", safeEnum(stage, "execute"));
        props.put("outcome", safeEnum(outcome, "write_failed"));
        enqueueRegular(context, "gms_unrestricted_action", props);
    }

    static void recordTabView(Context context, String tab, String source) {
        if (!canRecord(context)) return;
        String safeTab = safeEnum(tab, "connection");
        long sessionId = UpdateRuntime.currentSessionId();
        synchronized (LOCK) {
            if (sessionId == lastTabSessionId && safeTab.equals(lastTabId)) {
                return;
            }
            lastTabSessionId = sessionId;
            lastTabId = safeTab;
        }
        Map<String, Object> props = baseRegularProps();
        props.put("tab", safeTab);
        props.put("source", safeEnum(source, "bottom_nav"));
        enqueueRegular(context, "tab_view", props);
    }

    static String sanitizeTileFcmState(String rawState) {
        if (rawState == null) return "unknown";
        String clean = rawState.trim().toLowerCase(Locale.ROOT);
        if ("connected".equals(clean) || "disconnected".equals(clean)
                || "unknown".equals(clean) || "na".equals(clean)) {
            return clean;
        }
        return "unknown";
    }

    static void recordTileAction(
            Context context,
            String action,
            String tileFcmState,
            Boolean keyguardLocked) {
        if (!canRecord(context)) return;
        Map<String, Object> props = baseRegularProps();
        props.put("action", safeEnum(action, "tile_click"));
        props.put("tile_fcm_state", sanitizeTileFcmState(tileFcmState));
        if (keyguardLocked != null) {
            props.put("keyguard_locked", keyguardLocked);
        }
        enqueueRegular(context, "tile_action", props);
    }

    static void recordReconnectClick(
            Context context,
            String source,
            boolean grantReady,
            EnhancedStatus.Result currentResult,
            boolean networkOnline,
            boolean rateLimited) {
        if (!canRecord(context)) return;
        String fcmBefore;
        if (!grantReady) {
            fcmBefore = "ungranted";
        } else if (currentResult == EnhancedStatus.Result.CONNECTED) {
            fcmBefore = "connected";
        } else if (currentResult == EnhancedStatus.Result.DISCONNECTED) {
            fcmBefore = "disconnected";
        } else {
            fcmBefore = "unknown";
        }
        Map<String, Object> props = baseRegularProps();
        props.put("source", safeEnum(source, "connection_card"));
        props.put("fcm_status_before", fcmBefore);
        props.put("network_online", networkOnline);
        props.put("rate_limited", rateLimited);
        enqueueRegular(context, "reconnect_click", props);
    }

    static void recordSettingsShortcutClick(
            Context context,
            String target,
            String surface,
            Boolean isWatched,
            Boolean declaresFcm) {
        if (!canRecord(context)) return;
        Map<String, Object> props = baseRegularProps();
        props.put("target", safeEnum(target, "other"));
        props.put("surface", safeEnum(surface, "environment"));
        if (isWatched != null) {
            props.put("is_watched", isWatched);
        }
        if (declaresFcm != null) {
            props.put("declares_fcm", declaresFcm);
        }
        enqueueRegular(context, "settings_shortcut_click", props);
    }

    static void recordUpdateCheckResult(
            Context context,
            String trigger,
            UpdateChecker.Result result) {
        if (!canRecord(context) || result == null || result.status == null) return;
        Map<String, Object> props = baseRegularProps();
        props.put("trigger", safeEnum(trigger, "auto_launch"));
        props.put("status", result.status.name().toLowerCase(Locale.ROOT));
        props.put("used_fallback", result.release != null && result.release.fromFallbackPage);
        props.put("in_app_downloadable", result.release != null && UpdateInstaller.canDownloadInApp(result.release));
        if (result.status == UpdateChecker.Status.UPDATE_AVAILABLE && result.release != null) {
            String cleanTag = AnalyticsConfig.sanitizeVersionTag(result.release.tagName);
            if (cleanTag != null) {
                props.put("target_version", cleanTag);
            }
        }
        enqueueRegular(context, "update_check_result", props);
    }

    static void recordUpdateInstallStart(
            Context context,
            UpdateChecker.ReleaseInfo release,
            String surface,
            boolean autoPrompt,
            boolean isRetry,
            boolean canInstallPackages) {
        if (!canRecord(context) || release == null) return;
        Map<String, Object> props = baseRegularProps();
        String cleanTag = AnalyticsConfig.sanitizeVersionTag(release.tagName);
        if (cleanTag != null) {
            props.put("target_version", cleanTag);
        }
        props.put("from_fallback", release.fromFallbackPage);
        props.put("surface", safeEnum(surface, "main"));
        props.put("auto_prompt", autoPrompt);
        props.put("is_retry", isRetry);
        props.put("can_install_packages", canInstallPackages);
        enqueueRegular(context, "update_install_start", props);
    }

    static void recordUpdateInstallResult(
            Context context,
            String stage,
            String outcome,
            String rawTargetVersion,
            boolean fromFallback,
            String surface,
            boolean autoPrompt,
            boolean isRetry,
            boolean permissionPrompted) {
        if (!canRecord(context)) return;
        String safeStage = safeEnum(stage, "download");
        String safeOutcome = safeEnum(outcome, "download_failed");
        Map<String, Object> props = baseRegularProps();
        props.put("stage", safeStage);
        props.put("outcome", safeOutcome);
        String cleanTag = AnalyticsConfig.sanitizeVersionTag(rawTargetVersion);
        if (cleanTag != null) {
            props.put("target_version", cleanTag);
        }
        props.put("from_fallback", fromFallback);
        props.put("surface", safeEnum(surface, "main"));
        props.put("auto_prompt", autoPrompt);
        props.put("is_retry", isRetry);
        props.put("permission_prompted", permissionPrompted);
        boolean urgent = "installer".equals(safeStage) && "installer_handoff".equals(safeOutcome);
        enqueueRegular(context, "update_install_result", props, urgent);
    }

    static boolean hasRecordedDisconnectGuidanceInCurrentSession(DisconnectGuidancePolicy.Kind guidanceKind) {
        if (guidanceKind == null || guidanceKind == DisconnectGuidancePolicy.Kind.HIDDEN) {
            return true;
        }
        String kindKey = AnalyticsConfig.classifyDisconnectGuidance(guidanceKind);
        long sessionId = UpdateRuntime.currentSessionId();
        synchronized (LOCK) {
            return sessionId == lastGuidanceSessionId && SEEN_GUIDANCE_KINDS_IN_SESSION.contains(kindKey);
        }
    }

    static void recordDisconnectGuidanceView(
            Context context,
            DisconnectGuidancePolicy.Kind guidanceKind,
            GmsConnectionState.Stability stability,
            boolean grantReady,
            EnhancedStatus.Result currentResult) {
        if (!canRecord(context) || guidanceKind == null
                || guidanceKind == DisconnectGuidancePolicy.Kind.HIDDEN) {
            return;
        }
        String kindKey = AnalyticsConfig.classifyDisconnectGuidance(guidanceKind);
        long sessionId = UpdateRuntime.currentSessionId();
        synchronized (LOCK) {
            if (sessionId != lastGuidanceSessionId) {
                lastGuidanceSessionId = sessionId;
                SEEN_GUIDANCE_KINDS_IN_SESSION.clear();
            }
            if (!SEEN_GUIDANCE_KINDS_IN_SESSION.add(kindKey)) {
                return;
            }
        }
        String fcmStatus;
        if (!grantReady) {
            fcmStatus = "unknown";
        } else if (currentResult == EnhancedStatus.Result.CONNECTED) {
            fcmStatus = "connected";
        } else if (currentResult == EnhancedStatus.Result.DISCONNECTED) {
            fcmStatus = "disconnected";
        } else {
            fcmStatus = "unknown";
        }
        Map<String, Object> props = baseRegularProps();
        props.put("guidance_kind", kindKey);
        props.put("drops_24h_bucket",
                AnalyticsConfig.bucketCount24h(stability != null ? stability.totalDrops24h() : null));
        props.put("max_delay_24h_bucket",
                AnalyticsConfig.bucketLatencySec24h(stability != null ? stability.maxLatencySec24h() : null));
        props.put("fcm_status", fcmStatus);
        enqueueRegular(context, "disconnect_guidance_view", props);
    }

    static void recordAppFilterAction(
            Context context,
            String surface,
            String action,
            String scope,
            Boolean attentionOnly,
            String pickerMode,
            Boolean hasQuery,
            String queryLenBucket,
            Boolean queryHasDot,
            String resultBucket) {
        if (!canRecord(context)) return;
        Map<String, Object> props = baseRegularProps();
        props.put("surface", safeEnum(surface, "apps_tab"));
        props.put("action", safeEnum(action, "toggle_attention_only"));
        if (scope != null) {
            props.put("scope", safeEnum(scope, "watched"));
        }
        if (attentionOnly != null) {
            props.put("attention_only", attentionOnly);
        }
        if (pickerMode != null) {
            props.put("picker_mode", safeEnum(pickerMode, "all"));
        }
        if (hasQuery != null) {
            props.put("has_query", hasQuery);
        }
        if (queryLenBucket != null) {
            props.put("query_len_bucket", safeEnum(queryLenBucket, "1"));
        }
        if (queryHasDot != null) {
            props.put("query_has_dot", queryHasDot);
        }
        if (resultBucket != null) {
            props.put("result_bucket", safeEnum(resultBucket, "0"));
        }
        enqueueRegular(context, "app_filter_action", props);
    }

    static void recordAppUnwatch(
            Context context,
            String surface,
            boolean declaresFcm,
            Boolean needsAttention,
            boolean wasPreexistingWatch,
            int remainingWatchedCount) {
        if (!canRecord(context)) return;
        Map<String, Object> props = baseRegularProps();
        props.put("surface", safeEnum(surface, "app_detail"));
        props.put("declares_fcm", declaresFcm);
        if (needsAttention != null) {
            props.put("needs_attention", needsAttention);
        }
        props.put("was_preexisting_watch", wasPreexistingWatch);
        props.put("remaining_watched_bucket", AnalyticsConfig.bucketWatchedCount(remainingWatchedCount));
        enqueueRegular(context, "app_unwatch", props);
    }

    static void recordAboutAction(Context context, String action, boolean succeeded) {
        if (!canRecord(context)) return;
        Map<String, Object> props = baseRegularProps();
        props.put("action", safeEnum(action, "copy_env"));
        props.put("succeeded", succeeded);
        enqueueRegular(context, "about_action", props);
    }

    enum ExportLogAction {
        EXPORT_LOG("export_log"),
        EXPORT_LOG_SHARE("export_log_share"),
        EXPORT_LOG_SAVE("export_log_save"),
        EXPORT_LOG_COPY("export_log_copy");

        final String wireName;

        ExportLogAction(String wireName) {
            this.wireName = wireName;
        }
    }

    enum ExportLogSurface {
        ABOUT("about"),
        SETTINGS("settings");

        final String wireName;

        ExportLogSurface(String wireName) {
            this.wireName = wireName;
        }
    }

    static void recordExportLogAction(
            Context context,
            ExportLogAction action,
            ExportLogSurface surface,
            boolean grantReady,
            boolean succeeded) {
        if (!canRecord(context) || action == null || surface == null) return;
        Map<String, Object> props = baseRegularProps();
        props.put("action", action.wireName);
        props.put("surface", surface.wireName);
        props.put("grant_ready", grantReady);
        props.put("succeeded", succeeded);
        enqueueRegular(context, "about_action", props);
    }

    /**
     * Records a single unlinked watched-app compatibility signal when the user watches an app.
     * Uses a one-time random distinct_id, UTC day-level timestamp, and an isolated staggered POST.
     */
    static void recordWatchedAppAdded(
            Context context,
            String packageName,
            boolean declaresFcm,
            AppDiagnostics row,
            Boolean effectiveInSystemList,
            Boolean currentlyFrozen,
            Boolean recentUnackedFcm) {
        if (!canRecord(context)) return;
        enqueueUnlinkedWatchedSignal(
                context,
                "watch_added",
                packageName,
                declaresFcm,
                row != null ? row.autostart : null,
                row != null ? row.notificationPermission : null,
                effectiveInSystemList != null ? effectiveInSystemList : (row != null ? row.inSystemList : null),
                row != null ? row.ignoresDoze : null,
                row != null ? row.lockedInRecents : null,
                row != null ? row.stopped : null,
                recentUnackedFcm,
                currentlyFrozen);
    }

    /**
     * At most once per 24 hours (marked upon first successful delivery), shuffles currently watched
     * apps and queues up to {@link #MAX_DAILY_WATCHED_SAMPLE} individual unlinked signals for
     * staggered single-event foreground dispatch. Checks live queue presence rather than a sticky
     * boolean so long-lived processes or failed deliveries can naturally sample in future windows.
     */
    static void maybeSampleWatchedApps(
            Context context,
            List<AppDiagnostics> rows,
            Set<String> chosen,
            PushRuntime.PolicySnapshot policySnapshot,
            EnhancedStatus.Snapshot enhancedSnapshot,
            boolean ownAccess,
            boolean hyperOs) {
        if (!canRecord(context) || rows == null || rows.isEmpty() || chosen == null || chosen.isEmpty()) {
            return;
        }
        Context app = context.getApplicationContext();
        long nowEpochMs = System.currentTimeMillis();
        long nowElapsed = nowElapsedMs();
        synchronized (LOCK) {
            pruneExpiredLocked(nowElapsed);
            if (dailySampleInFlight || hasQueuedDailySampleLocked()) return;
            if (!AnalyticsPreferences.shouldSampleWatchedApps(app, nowEpochMs, nowElapsed)) {
                return;
            }
        }
        List<AppDiagnostics> watchedRows = new ArrayList<>();
        for (AppDiagnostics row : rows) {
            if (row != null && row.app != null && chosen.contains(row.app.packageName)) {
                watchedRows.add(row);
            }
        }
        if (watchedRows.isEmpty()) return;

        Collections.shuffle(watchedRows);
        int limit = Math.min(MAX_DAILY_WATCHED_SAMPLE, watchedRows.size());

        long realElapsed = SystemClock.elapsedRealtime();
        GreezerParser.Report freezer = null;
        if (ownAccess && hyperOs && policySnapshot != null) {
            long freezeExpiry = MainActivity.greezerFreezeExpiryElapsed(
                    policySnapshot, SystemPushDiagnostics.currentGeneration(), realElapsed);
            if (freezeExpiry > 0L && policySnapshot.systemPolicy() != null) {
                freezer = policySnapshot.systemPolicy().gmsFreezer();
            }
        }
        String whitelist = policySnapshot != null && policySnapshot.appPolicy() != null
                ? policySnapshot.appPolicy().whitelist() : null;

        for (int i = 0; i < limit; i++) {
            AppDiagnostics row = watchedRows.get(i);
            // Box explicitly so null row.inSystemList on AOSP devices never unboxes to boolean.
            Boolean inList = whitelist != null
                    ? Boolean.valueOf(PackageList.containsPackage(whitelist, row.app.packageName))
                    : row.inSystemList;
            Boolean frozen = (ownAccess && hyperOs && freezer != null)
                    ? Boolean.valueOf(freezer.isUidCurrentlyFrozen(row.uid))
                    : null;
            Boolean unacked = (ownAccess && hyperOs && enhancedSnapshot != null
                    && enhancedSnapshot.access == EnhancedStatus.Access.READY)
                    ? Boolean.valueOf(enhancedSnapshot.unacknowledgedBroadcastExpiryElapsed(
                            row.app.packageName, realElapsed) != null)
                    : null;
            enqueueUnlinkedWatchedSignal(
                    app,
                    "daily_sample",
                    row.app.packageName,
                    row.app.declaresFcm,
                    row.autostart,
                    row.notificationPermission,
                    inList,
                    row.ignoresDoze,
                    row.lockedInRecents,
                    row.stopped,
                    unacked,
                    frozen);
        }
    }

    // --- Queueing & strictly foreground-only bidirectional staggered dispatch ---

    private static boolean hasQueuedDailySampleLocked() {
        for (AnalyticsJson.EventRecord rec : UNLINKED_QUEUE) {
            if ("daily_sample".equals(rec.properties().get("trigger"))) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> baseRegularProps() {
        DeviceProfile profile = resolveDeviceProfile();
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("$lib", "vigil-android");
        props.put("$lib_version", BuildConfig.VERSION_NAME);
        props.put("app_version_code", BuildConfig.VERSION_CODE);
        props.put("channel", resolveChannel());
        props.put("android_api", Build.VERSION.SDK_INT);
        props.put("rom_family", profile.romFamily());
        props.put("device_model", profile.deviceModel());
        props.put("rom_version", profile.romVersion());
        props.put("rom_region", profile.romRegion());
        return props;
    }

    private static void enqueueRegular(Context context, String eventName, Map<String, Object> rawProps) {
        enqueueRegular(context, eventName, rawProps, false);
    }

    private static void enqueueRegular(
            Context context, String eventName, Map<String, Object> rawProps, boolean urgent) {
        Context app = context.getApplicationContext();
        long nowEpochMs = System.currentTimeMillis();
        long nowElapsed = nowElapsedMs();
        boolean shouldSchedule;
        synchronized (LOCK) {
            if (!isConfigured()) return;
            String distinctId = AnalyticsPreferences.getOrCreateDistinctId(app);
            if (distinctId == null) return;
            if (appContext == null) appContext = app;
            AnalyticsJson.EventRecord record = AnalyticsJson.EventRecord.createRegular(
                    eventName, distinctId, rawProps, nowEpochMs, nowElapsed, urgent);
            while (REGULAR_QUEUE.size() >= MAX_REGULAR_QUEUE_SIZE) {
                REGULAR_QUEUE.pollFirst();
            }
            REGULAR_QUEUE.addLast(record);
            shouldSchedule = isForegroundLocked();
        }
        if (shouldSchedule) {
            scheduleFlush();
        }
    }

    private static boolean enqueueUnlinkedWatchedSignal(
            Context context,
            String trigger,
            String rawPackageName,
            boolean declaresFcm,
            AutostartStatusReader.Status autostart,
            Boolean notificationPermission,
            Boolean hyperOsUnrestricted,
            Boolean dozeExempt,
            Boolean recentsLocked,
            Boolean forceStopped,
            Boolean recentUnackedFcm,
            Boolean currentlyFrozen) {
        String cleanPkg = AnalyticsConfig.sanitizePackageName(rawPackageName);
        if (cleanPkg == null) return false;
        Context app = context.getApplicationContext();

        // Minimize shared fingerprint attributes: omit install_id, android_api, locale, theme,
        // app_version_code, channel, and $lib_version.
        Map<String, Object> rawProps = new LinkedHashMap<>();
        rawProps.put("$lib", "vigil-android");
        rawProps.put("rom_family", resolveRomFamily());
        rawProps.put("trigger", safeEnum(trigger, "daily_sample"));
        rawProps.put(AnalyticsJson.KEY_PACKAGE_NAME, cleanPkg);
        rawProps.put("declares_fcm", declaresFcm);
        rawProps.put("autostart", AnalyticsConfig.classifyAutostart(autostart));
        rawProps.put("notifications", AnalyticsConfig.classifyNotifications(notificationPermission));
        rawProps.put("hyperos_unrestricted", AnalyticsConfig.triState(hyperOsUnrestricted));
        rawProps.put("doze_exempt", AnalyticsConfig.triState(dozeExempt));
        rawProps.put("recents_locked", AnalyticsConfig.triState(recentsLocked));
        rawProps.put("force_stopped", AnalyticsConfig.triState(forceStopped));
        rawProps.put("recent_unacked_fcm", AnalyticsConfig.triState(recentUnackedFcm));
        rawProps.put("currently_frozen", AnalyticsConfig.triState(currentlyFrozen));

        long nowEpochMs = System.currentTimeMillis();
        long nowElapsed = nowElapsedMs();
        AnalyticsJson.EventRecord record =
                AnalyticsJson.EventRecord.createUnlinkedWatchedSignal(rawProps, nowEpochMs, nowElapsed);
        boolean shouldSchedule;
        synchronized (LOCK) {
            if (!isConfigured()) return false;
            if (appContext == null) appContext = app;
            while (UNLINKED_QUEUE.size() >= MAX_UNLINKED_QUEUE_SIZE) {
                UNLINKED_QUEUE.pollFirst();
            }
            UNLINKED_QUEUE.addLast(record);
            shouldSchedule = isForegroundLocked();
        }
        if (shouldSchedule) {
            scheduleFlush();
        }
        return true;
    }

    private static boolean isForegroundLocked() {
        Boolean override = foregroundOverrideForTest;
        if (override != null) return override;
        return startedActivityCount > 0;
    }

    private static boolean hasUrgentRegularLocked() {
        for (AnalyticsJson.EventRecord rec : REGULAR_QUEUE) {
            if (rec.urgent()) {
                return true;
            }
        }
        return false;
    }

    private static long nextEligibleDelayMsLocked(long nowElapsed) {
        long cooldownRemaining = cooldownUntilElapsedMs > nowElapsed
                ? (cooldownUntilElapsedMs - nowElapsed) : 0L;

        long regularDelay = Long.MAX_VALUE;
        if (!REGULAR_QUEUE.isEmpty()) {
            long minRegular = flushDelayOverrideMsForTest != null
                    ? Math.max(0L, flushDelayOverrideMsForTest)
                    : (hasUrgentRegularLocked() ? 0L : NORMAL_FLUSH_DELAY_MS);
            long staggerWait = nextRegularAllowedElapsedMs > nowElapsed
                    ? (nextRegularAllowedElapsedMs - nowElapsed) : 0L;
            regularDelay = Math.max(minRegular, staggerWait);
        }

        long unlinkedDelay = Long.MAX_VALUE;
        if (!UNLINKED_QUEUE.isEmpty()) {
            long staggerWait = nextUnlinkedAllowedElapsedMs > nowElapsed
                    ? (nextUnlinkedAllowedElapsedMs - nowElapsed) : 0L;
            unlinkedDelay = staggerWait > 0L ? staggerWait : nextStaggerIntervalMs();
        }

        long queueDelay = Math.min(regularDelay, unlinkedDelay);
        if (queueDelay == Long.MAX_VALUE) return -1L;
        return Math.max(queueDelay, cooldownRemaining);
    }

    private static void scheduleFlush() {
        Handler handler = getMainHandler();
        if (Looper.myLooper() == Looper.getMainLooper()) {
            handler.removeCallbacks(RESCHEDULE_FLUSH_RUNNABLE);
            rescheduleFlushOnMain();
        } else {
            handler.removeCallbacks(RESCHEDULE_FLUSH_RUNNABLE);
            handler.post(RESCHEDULE_FLUSH_RUNNABLE);
        }
    }

    private static void rescheduleFlushOnMain() {
        long delayMs;
        synchronized (LOCK) {
            long nowElapsed = nowElapsedMs();
            pruneExpiredLocked(nowElapsed);
            if (!isForegroundLocked() || (REGULAR_QUEUE.isEmpty() && UNLINKED_QUEUE.isEmpty())) {
                return;
            }
            delayMs = nextEligibleDelayMsLocked(nowElapsed);
            if (delayMs < 0L) {
                return;
            }
        }
        Handler handler = getMainHandler();
        handler.removeCallbacks(FLUSH_RUNNABLE);
        if (delayMs == 0L) {
            handler.post(FLUSH_RUNNABLE);
        } else {
            handler.postDelayed(FLUSH_RUNNABLE, delayMs);
        }
    }

    private static long nextStaggerIntervalMs() {
        Long override = unlinkedDelayOverrideMsForTest;
        if (override != null) return Math.max(0L, override);
        return ThreadLocalRandom.current().nextLong(UNLINKED_STAGGER_MIN_MS, UNLINKED_STAGGER_MAX_MS + 1L);
    }

    private static void removeScheduledFlush() {
        Handler handler = mainHandler;
        if (handler != null) {
            handler.removeCallbacks(RESCHEDULE_FLUSH_RUNNABLE);
            handler.removeCallbacks(FLUSH_RUNNABLE);
        }
    }

    private static void onAppEnteredForeground(Context app) {
        boolean hasQueued;
        synchronized (LOCK) {
            if (appContext == null) appContext = app;
            hasQueued = !REGULAR_QUEUE.isEmpty() || !UNLINKED_QUEUE.isEmpty();
        }
        if (hasQueued && isConfigured()) {
            scheduleFlush();
        }
    }

    /** Strictly foreground-only: backgrounding cancels pending timers and aborts any active send. */
    private static void onAppEnteredBackground() {
        AnalyticsTransport.CancelHandle toCancel;
        synchronized (LOCK) {
            toCancel = activeCancelHandle;
        }
        removeScheduledFlush();
        if (toCancel != null) {
            toCancel.cancel();
        }
    }

    private static void triggerFlushIfEligible() {
        final Context app;
        final long epoch;
        final AnalyticsTransport.CancelHandle cancelHandle;
        final boolean sendRegular;
        synchronized (LOCK) {
            app = appContext;
            if (app == null || flushInFlight || !isForegroundLocked()) return;
            long nowElapsed = nowElapsedMs();
            pruneExpiredLocked(nowElapsed);
            if (REGULAR_QUEUE.isEmpty() && UNLINKED_QUEUE.isEmpty()) return;
            if (!isConfigured()) return;
            if (cooldownUntilElapsedMs > nowElapsed) {
                scheduleFlush();
                return;
            }
            boolean regularReady = !REGULAR_QUEUE.isEmpty() && nowElapsed >= nextRegularAllowedElapsedMs;
            boolean unlinkedReady = !UNLINKED_QUEUE.isEmpty() && nowElapsed >= nextUnlinkedAllowedElapsedMs;
            if (!regularReady && !unlinkedReady) {
                scheduleFlush();
                return;
            }
            if (regularReady && unlinkedReady) {
                sendRegular = !lastFlushWasRegular;
            } else {
                sendRegular = regularReady;
            }
            epoch = dispatchEpoch;
            cancelHandle = new AnalyticsTransport.CancelHandle();
            activeCancelHandle = cancelHandle;
            flushInFlight = true;
        }
        if (!isOnline(app)) {
            synchronized (LOCK) {
                if (activeCancelHandle == cancelHandle) {
                    activeCancelHandle = null;
                    flushInFlight = false;
                }
            }
            return;
        }
        WORKER.submit(() -> flushOnWorker(app, epoch, cancelHandle, sendRegular));
    }

    /**
     * Dispatches either ONE regular /batch/ POST OR ONE isolated single-event `watched_app_signal`
     * POST per flush invocation, enforcing bidirectional stagger gaps in both directions.
     */
    private static void flushOnWorker(
            Context app,
            long startEpoch,
            AnalyticsTransport.CancelHandle cancelHandle,
            boolean sendRegular) {
        boolean transientFailure = false;
        boolean sendingDailySample = false;
        try {
            String endpoint = resolveEndpoint();
            String apiKey = resolveApiKey();
            if (endpoint == null || apiKey == null) {
                return;
            }
            AnalyticsTransport transport = transportOverrideForTest != null
                    ? transportOverrideForTest : new AnalyticsTransport();

            List<AnalyticsJson.EventRecord> regularBatch = Collections.emptyList();
            AnalyticsJson.EventRecord singleUnlinked = null;
            synchronized (LOCK) {
                long nowElapsed = nowElapsedMs();
                pruneExpiredLocked(nowElapsed);
                if (cancelHandle.isCancelled()
                        || startEpoch != dispatchEpoch
                        || !isForegroundLocked()) {
                    return;
                }
                if (sendRegular) {
                    if (!REGULAR_QUEUE.isEmpty() && nowElapsed >= nextRegularAllowedElapsedMs) {
                        regularBatch = new ArrayList<>(REGULAR_QUEUE);
                    }
                } else {
                    if (!UNLINKED_QUEUE.isEmpty() && nowElapsed >= nextUnlinkedAllowedElapsedMs) {
                        singleUnlinked = UNLINKED_QUEUE.peekFirst();
                        if (singleUnlinked != null
                                && "daily_sample".equals(singleUnlinked.properties().get("trigger"))) {
                            sendingDailySample = true;
                            dailySampleInFlight = true;
                        }
                    }
                }
            }

            java.util.function.BooleanSupplier stillAllowed = () -> {
                synchronized (LOCK) {
                    return !cancelHandle.isCancelled()
                            && startEpoch == dispatchEpoch
                            && isForegroundLocked();
                }
            };

            if (!regularBatch.isEmpty()) {
                if (!isOnline(app) || !stillAllowed.getAsBoolean()) return;
                String payload = AnalyticsJson.encodeBatchPayload(apiKey, regularBatch);
                AnalyticsTransport.SendOutcome outcome = transport.sendBatch(
                        endpoint, payload, BuildConfig.VERSION_NAME, cancelHandle, stillAllowed);
                synchronized (LOCK) {
                    if (startEpoch != dispatchEpoch) return;
                    if (outcome == AnalyticsTransport.SendOutcome.ABORTED_BEFORE_WRITE) {
                        return;
                    }
                    lastFlushWasRegular = true;
                    if (outcome == AnalyticsTransport.SendOutcome.ABORTED_AFTER_WRITE) {
                        // Body may have reached the server; preserve regular -> unlinked stagger.
                        nextUnlinkedAllowedElapsedMs = Math.max(
                                nextUnlinkedAllowedElapsedMs, nowElapsedMs() + nextStaggerIntervalMs());
                        return;
                    }
                    if (outcome == AnalyticsTransport.SendOutcome.SUCCESS
                            || outcome == AnalyticsTransport.SendOutcome.PERMANENT_FAILURE) {
                        removeSentRecordsLocked(REGULAR_QUEUE, regularBatch);
                        nextUnlinkedAllowedElapsedMs = Math.max(
                                nextUnlinkedAllowedElapsedMs, nowElapsedMs() + nextStaggerIntervalMs());
                    } else {
                        incrementAttemptsOrDropLocked(REGULAR_QUEUE, regularBatch);
                        cooldownUntilElapsedMs = nowElapsedMs() + TRANSIENT_COOLDOWN_MS;
                        transientFailure = true;
                    }
                }
                return;
            }

            if (singleUnlinked != null) {
                if (!isOnline(app) || !stillAllowed.getAsBoolean()) return;
                String payload = AnalyticsJson.encodeBatchPayload(
                        apiKey, Collections.singletonList(singleUnlinked));
                AnalyticsTransport.SendOutcome outcome = transport.sendBatch(
                        endpoint, payload, BuildConfig.VERSION_NAME, cancelHandle, stillAllowed);
                synchronized (LOCK) {
                    if (startEpoch != dispatchEpoch) return;
                    if (outcome == AnalyticsTransport.SendOutcome.ABORTED_BEFORE_WRITE) {
                        return;
                    }
                    lastFlushWasRegular = false;
                    if (outcome == AnalyticsTransport.SendOutcome.ABORTED_AFTER_WRITE) {
                        // Body may have reached the server; preserve bidirectional stagger in both directions.
                        long nowElapsed = nowElapsedMs();
                        long gap = nextStaggerIntervalMs();
                        nextRegularAllowedElapsedMs = Math.max(nextRegularAllowedElapsedMs, nowElapsed + gap);
                        nextUnlinkedAllowedElapsedMs = Math.max(nextUnlinkedAllowedElapsedMs, nowElapsed + gap);
                        return;
                    }
                    if (outcome == AnalyticsTransport.SendOutcome.SUCCESS
                            || outcome == AnalyticsTransport.SendOutcome.PERMANENT_FAILURE) {
                        UNLINKED_QUEUE.removeFirstOccurrence(singleUnlinked);
                        long nowElapsed = nowElapsedMs();
                        long gap = nextStaggerIntervalMs();
                        // Bidirectional stagger: space both the next regular batch AND the next single-app signal.
                        nextRegularAllowedElapsedMs = Math.max(nextRegularAllowedElapsedMs, nowElapsed + gap);
                        nextUnlinkedAllowedElapsedMs = Math.max(nextUnlinkedAllowedElapsedMs, nowElapsed + gap);
                        if (outcome == AnalyticsTransport.SendOutcome.SUCCESS && sendingDailySample) {
                            AnalyticsPreferences.markWatchedAppsSampled(
                                    app, System.currentTimeMillis(), nowElapsed);
                        }
                    } else {
                        incrementAttemptsOrDropLocked(
                                UNLINKED_QUEUE, Collections.singletonList(singleUnlinked));
                        cooldownUntilElapsedMs = nowElapsedMs() + TRANSIENT_COOLDOWN_MS;
                        transientFailure = true;
                    }
                }
            }
        } finally {
            boolean scheduleFollowUp;
            synchronized (LOCK) {
                if (sendingDailySample) {
                    dailySampleInFlight = false;
                }
                if (activeCancelHandle == cancelHandle) {
                    activeCancelHandle = null;
                    flushInFlight = false;
                }
                boolean hasMore = !REGULAR_QUEUE.isEmpty() || !UNLINKED_QUEUE.isEmpty();
                // Even if this handle was cancelled on backgrounding, reschedule if the app has
                // already returned to the foreground before worker teardown completed.
                scheduleFollowUp = hasMore
                        && !transientFailure
                        && startEpoch == dispatchEpoch
                        && isForegroundLocked()
                        && isConfigured();
            }
            if (scheduleFollowUp) {
                scheduleFlush();
            }
        }
    }

    private static long nowElapsedMs() {
        Long override = elapsedRealtimeOverrideMsForTest;
        return override != null ? override : SystemClock.elapsedRealtime();
    }

    private static void pruneExpiredLocked(long nowElapsed) {
        pruneQueueExpiredLocked(REGULAR_QUEUE, nowElapsed);
        pruneQueueExpiredLocked(UNLINKED_QUEUE, nowElapsed);
    }

    private static void pruneQueueExpiredLocked(
            ArrayDeque<AnalyticsJson.EventRecord> queue, long nowElapsed) {
        while (!queue.isEmpty()) {
            AnalyticsJson.EventRecord head = queue.peekFirst();
            if (head == null) break;
            if (head.attempts() >= MAX_SEND_ATTEMPTS
                    || (head.enqueuedElapsedMs() > 0L
                            && nowElapsed >= head.enqueuedElapsedMs()
                            && nowElapsed - head.enqueuedElapsedMs() > MAX_EVENT_AGE_MS)) {
                queue.pollFirst();
            } else {
                break;
            }
        }
    }

    private static void removeSentRecordsLocked(
            ArrayDeque<AnalyticsJson.EventRecord> queue,
            List<AnalyticsJson.EventRecord> sentBatch) {
        for (AnalyticsJson.EventRecord sent : sentBatch) {
            queue.removeFirstOccurrence(sent);
        }
    }

    private static void incrementAttemptsOrDropLocked(
            ArrayDeque<AnalyticsJson.EventRecord> queue,
            List<AnalyticsJson.EventRecord> failedBatch) {
        if (queue.isEmpty() || failedBatch.isEmpty()) return;
        ArrayDeque<AnalyticsJson.EventRecord> updated = new ArrayDeque<>(queue.size());
        for (AnalyticsJson.EventRecord item : queue) {
            boolean matched = false;
            for (AnalyticsJson.EventRecord failed : failedBatch) {
                if (item == failed) {
                    matched = true;
                    break;
                }
            }
            if (matched) {
                AnalyticsJson.EventRecord bumped = item.withIncrementedAttempts();
                if (bumped.attempts() < MAX_SEND_ATTEMPTS) {
                    updated.addLast(bumped);
                }
            } else {
                updated.addLast(item);
            }
        }
        queue.clear();
        queue.addAll(updated);
    }

    private static String resolveEndpoint() {
        String normalized = AnalyticsConfig.normalizeBatchEndpoint(BuildConfig.ANALYTICS_ENDPOINT);
        if (normalized != null) return normalized;
        if (Boolean.TRUE.equals(configuredOverrideForTest) && transportOverrideForTest != null) {
            return "https://analytics.test.invalid/batch/";
        }
        return null;
    }

    private static String resolveApiKey() {
        String clean = AnalyticsConfig.sanitizeApiKey(BuildConfig.ANALYTICS_API_KEY);
        if (clean != null) return clean;
        if (Boolean.TRUE.equals(configuredOverrideForTest) && transportOverrideForTest != null) {
            return "phc_test_key_1234";
        }
        return null;
    }

    private static boolean isOnline(Context app) {
        Boolean override = onlineOverrideForTest;
        if (override != null) return override;
        return NetworkProbe.online(app);
    }

    private static boolean isUsageAppOpAllowed(Context app) {
        try {
            android.app.AppOpsManager ops = app.getSystemService(android.app.AppOpsManager.class);
            if (ops == null) return false;
            int mode = ops.unsafeCheckOpNoThrow(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(),
                    app.getPackageName());
            return mode == android.app.AppOpsManager.MODE_ALLOWED
                    || mode == android.app.AppOpsManager.MODE_DEFAULT;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static String classifyFcmStatus(boolean grantReady, EnhancedStatus.Result result) {
        if (!grantReady) return "ungranted";
        if (result == null) return "unknown";
        switch (result) {
            case CONNECTED: return "connected";
            case DISCONNECTED: return "disconnected";
            case SERVICE_UNAVAILABLE: return "service_unavailable";
            case SYSTEM_RESTRICTED: return "system_restricted";
            case COMMAND_UNSUPPORTED:
            case FORMAT_UNSUPPORTED:
                return "unsupported";
            case TIMEOUT:
            case READ_FAILED:
            case NO_DATA:
                return "read_error";
            default:
                return "unknown";
        }
    }

    private static String classifyNetworkState(NetworkProbe.State state) {
        if (state == null) return "not_checked";
        return state.name().toLowerCase(Locale.ROOT);
    }

    private static String classifyEnvBadge(EnvironmentUiModel.Evaluation eval) {
        if (eval == null || eval.badgeState() == null) return "checking";
        switch (eval.badgeState()) {
            case HEALTHY: return "healthy";
            case ADVISORY: return "advisory";
            case ATTENTION: return "attention";
            case INCOMPLETE: return "incomplete";
            case CHECKING:
            default:
                return "checking";
        }
    }

    private static String safeEnum(String raw, String fallback) {
        if (raw == null) return fallback;
        String clean = raw.trim().toLowerCase(Locale.ROOT);
        return clean.isEmpty() ? fallback : clean;
    }

    private static Handler getMainHandler() {
        Handler handler = mainHandler;
        if (handler == null) {
            handler = new Handler(Looper.getMainLooper());
            mainHandler = handler;
        }
        return handler;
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

    static int queuedRegularCountForTest() {
        synchronized (LOCK) {
            return REGULAR_QUEUE.size();
        }
    }

    static long peekNextEligibleDelayMsForTest() {
        synchronized (LOCK) {
            long nowElapsed = nowElapsedMs();
            pruneExpiredLocked(nowElapsed);
            return nextEligibleDelayMsLocked(nowElapsed);
        }
    }

    static int queuedUnlinkedCountForTest() {
        synchronized (LOCK) {
            return UNLINKED_QUEUE.size();
        }
    }

    static void simulateBackgroundForTest() {
        onAppEnteredBackground();
    }

    static void flushNowForTest() {
        removeScheduledFlush();
        triggerFlushIfEligible();
        awaitWorkerIdleForTest();
    }

    static void awaitWorkerIdleForTest() {
        try {
            WORKER.submit(() -> { }).get(5, TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new AssertionError("Analytics worker failed to become idle", failure);
        }
    }

    static void resetForTest(Context context) {
        removeScheduledFlush();
        AnalyticsTransport.CancelHandle toCancel;
        synchronized (LOCK) {
            dispatchEpoch++;
            REGULAR_QUEUE.clear();
            UNLINKED_QUEUE.clear();
            cooldownUntilElapsedMs = 0L;
            nextRegularAllowedElapsedMs = 0L;
            nextUnlinkedAllowedElapsedMs = 0L;
            lastFlushWasRegular = false;
            flushInFlight = false;
            dailySampleInFlight = false;
            lastAppOpenSessionId = -1L;
            lastSnapshotSessionId = -1L;
            lastTabSessionId = -1L;
            lastTabId = null;
            lastGuidanceSessionId = -1L;
            SEEN_GUIDANCE_KINDS_IN_SESSION.clear();
            lastShizukuGrantElapsedMs = -1L;
            cachedDeviceProfile = null;
            configuredOverrideForTest = null;
            transportOverrideForTest = null;
            flushDelayOverrideMsForTest = null;
            unlinkedDelayOverrideMsForTest = null;
            onlineOverrideForTest = null;
            foregroundOverrideForTest = null;
            elapsedRealtimeOverrideMsForTest = null;
            deviceProfileOverrideForTest = null;
            toCancel = activeCancelHandle;
            activeCancelHandle = null;
            if (context != null) {
                appContext = context.getApplicationContext();
            }
        }
        if (toCancel != null) {
            toCancel.cancel();
        }
        awaitWorkerIdleForTest();
        if (context != null) {
            AnalyticsPreferences.clearForTest(context);
        }
    }
}

package com.vigil.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Isolated preferences store for the random sandbox installation ID (destroyed on uninstall or
 * data clear), grant-degradation transition tracking, and daily unlinked watched-app sampling
 * cadence.
 */
final class AnalyticsPreferences {
    static final String PREFS_NAME = "analytics_state_v1";
    static final String KEY_DISTINCT_ID = "distinct_id";
    static final String KEY_LAST_GRANT_READY = "last_grant_ready";
    static final String KEY_LAST_RESTRICTED_WARN = "last_restricted_warn";
    static final String KEY_LAST_WATCHED_SAMPLE_MS = "last_watched_sample_ms";

    static final long WATCHED_SAMPLE_INTERVAL_MS = 24L * 60L * 60L * 1000L;

    private static final Object PREFS_LOCK = new Object();
    private static final Pattern UUID_V4 = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

    private static long lastWatchedSampleElapsedMs = -1L;

    enum GrantTransition {
        NONE,
        EXTERNAL_ADB_GRANTED,
        DEGRADED_USAGE_APPOP_REVOKED,
        DEGRADED_ALL_PERMISSIONS_REVOKED,
        DEGRADED_PARTIAL_REVOKED,
        RESTRICTED_SETTINGS_WARNING
    }

    private AnalyticsPreferences() { }

    static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** Returns or lazily creates the app-sandbox random UUIDv4. */
    static String getOrCreateDistinctId(Context context) {
        if (context == null) return null;
        synchronized (PREFS_LOCK) {
            SharedPreferences sp = prefs(context);
            String existing = sp.getString(KEY_DISTINCT_ID, null);
            if (isValidUuidV4(existing)) {
                return existing;
            }
            String fresh = generateRandomUuidV4();
            sp.edit().putString(KEY_DISTINCT_ID, fresh).apply();
            return fresh;
        }
    }

    static String generateRandomUuidV4() {
        return UUID.randomUUID().toString().toLowerCase(Locale.ROOT);
    }

    static boolean isValidUuidV4(String value) {
        return value != null && UUID_V4.matcher(value).matches();
    }

    /**
     * Checks whether the 24h watched-app sampling window is open. Within the same boot, the
     * monotonic clock is authoritative so wall-clock adjustments cannot prematurely trigger or
     * delay resampling; across reboots, falls back to persisted wall-clock time.
     */
    static boolean shouldSampleWatchedApps(Context context, long nowEpochMs, long nowElapsedMs) {
        if (context == null || nowEpochMs <= 0L) return false;
        synchronized (PREFS_LOCK) {
            if (lastWatchedSampleElapsedMs > 0L && nowElapsedMs >= lastWatchedSampleElapsedMs) {
                return nowElapsedMs - lastWatchedSampleElapsedMs >= WATCHED_SAMPLE_INTERVAL_MS;
            }
            SharedPreferences sp = prefs(context);
            long lastEpoch = sp.getLong(KEY_LAST_WATCHED_SAMPLE_MS, 0L);
            if (lastEpoch <= 0L) return true;
            if (nowEpochMs < lastEpoch) {
                // Wall clock moved backward across reboot; only allow resampling if shifted by >= 24h.
                return (lastEpoch - nowEpochMs) >= WATCHED_SAMPLE_INTERVAL_MS;
            }
            return nowEpochMs - lastEpoch >= WATCHED_SAMPLE_INTERVAL_MS;
        }
    }

    static void markWatchedAppsSampled(Context context, long nowEpochMs, long nowElapsedMs) {
        if (context == null || nowEpochMs <= 0L) return;
        synchronized (PREFS_LOCK) {
            SharedPreferences sp = prefs(context);
            lastWatchedSampleElapsedMs = nowElapsedMs;
            sp.edit().putLong(KEY_LAST_WATCHED_SAMPLE_MS, nowEpochMs).apply();
        }
    }

    static GrantTransition observeGrantState(
            Context context,
            boolean readyNow,
            boolean hasDump,
            boolean hasUsagePerm,
            boolean usageAppOpAllowed,
            boolean restrictedDeniedNow,
            boolean suppressExternalGrantMatch) {
        if (context == null) return GrantTransition.NONE;
        synchronized (PREFS_LOCK) {
            SharedPreferences sp = prefs(context);
            boolean hadPreviousReady = sp.contains(KEY_LAST_GRANT_READY);
            boolean prevReady = sp.getBoolean(KEY_LAST_GRANT_READY, false);
            boolean prevRestrictedWarn = sp.getBoolean(KEY_LAST_RESTRICTED_WARN, false);

            GrantTransition transition = GrantTransition.NONE;
            if (hadPreviousReady && !prevReady && readyNow && !suppressExternalGrantMatch) {
                transition = GrantTransition.EXTERNAL_ADB_GRANTED;
            } else if (hadPreviousReady && prevReady && !readyNow) {
                if (hasDump && hasUsagePerm && !usageAppOpAllowed) {
                    transition = GrantTransition.DEGRADED_USAGE_APPOP_REVOKED;
                } else if (!hasDump && !hasUsagePerm) {
                    transition = GrantTransition.DEGRADED_ALL_PERMISSIONS_REVOKED;
                } else {
                    transition = GrantTransition.DEGRADED_PARTIAL_REVOKED;
                }
            } else if (readyNow && restrictedDeniedNow && !prevRestrictedWarn) {
                transition = GrantTransition.RESTRICTED_SETTINGS_WARNING;
            }

            boolean nextRestrictedWarn = readyNow && restrictedDeniedNow;
            if (!hadPreviousReady || prevReady != readyNow || prevRestrictedWarn != nextRestrictedWarn) {
                sp.edit()
                        .putBoolean(KEY_LAST_GRANT_READY, readyNow)
                        .putBoolean(KEY_LAST_RESTRICTED_WARN, nextRestrictedWarn)
                        .apply();
            }
            return transition;
        }
    }

    @SuppressLint("ApplySharedPref")
    static void clearForTest(Context context) {
        if (context == null) return;
        synchronized (PREFS_LOCK) {
            lastWatchedSampleElapsedMs = -1L;
            prefs(context).edit().clear().commit();
        }
    }
}

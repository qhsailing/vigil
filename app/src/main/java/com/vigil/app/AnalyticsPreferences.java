package com.vigil.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Isolated preferences store for anonymous analytics opt-out state, random sandbox installation ID
 * (destroyed immediately on opt-out and rotated on re-enable), first-launch notice acknowledgement,
 * grant-degradation transition tracking, and daily unlinked watched-app sampling cadence.
 */
final class AnalyticsPreferences {
    static final String PREFS_NAME = "analytics_state_v1";
    static final String KEY_ENABLED = "analytics_enabled";
    static final String KEY_DISTINCT_ID = "distinct_id";
    static final String KEY_NOTICE_SEEN = "notice_seen";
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

    static boolean isEnabled(Context context) {
        if (context == null) return false;
        synchronized (PREFS_LOCK) {
            return prefs(context).getBoolean(KEY_ENABLED, true);
        }
    }

    static void setEnabled(Context context, boolean enabled) {
        setEnabled(context, enabled, false, true);
    }

    /**
     * Toggles analytics state. Disabling immediately deletes the random sandbox installation UUID
     * and sampling timestamp; re-enabling generates a fresh random UUIDv4 only when
     * {@code createUuidIfEnabled} is true (unconfigured builds avoid writing unused UUIDs).
     */
    static void setEnabled(
            Context context,
            boolean enabled,
            boolean markNoticeSeen,
            boolean createUuidIfEnabled) {
        if (context == null) return;
        synchronized (PREFS_LOCK) {
            SharedPreferences sp = prefs(context);
            SharedPreferences.Editor editor = sp.edit().putBoolean(KEY_ENABLED, enabled);
            if (markNoticeSeen) {
                editor.putBoolean(KEY_NOTICE_SEEN, true);
            }
            if (!enabled) {
                editor.remove(KEY_DISTINCT_ID);
                editor.remove(KEY_LAST_WATCHED_SAMPLE_MS);
                lastWatchedSampleElapsedMs = -1L;
            } else if (createUuidIfEnabled) {
                String existing = sp.getString(KEY_DISTINCT_ID, null);
                if (!isValidUuidV4(existing)) {
                    editor.putString(KEY_DISTINCT_ID, generateRandomUuidV4());
                }
            }
            editor.apply();
        }
    }

    /** Returns the sandbox random UUIDv4 when analytics is enabled, or null when disabled. */
    static String getOrCreateDistinctId(Context context) {
        if (context == null) return null;
        synchronized (PREFS_LOCK) {
            SharedPreferences sp = prefs(context);
            if (!sp.getBoolean(KEY_ENABLED, true)) {
                return null;
            }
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

    static boolean isNoticeSeen(Context context) {
        if (context == null) return true;
        synchronized (PREFS_LOCK) {
            return prefs(context).getBoolean(KEY_NOTICE_SEEN, false);
        }
    }

    static void markNoticeSeen(Context context) {
        if (context == null) return;
        synchronized (PREFS_LOCK) {
            SharedPreferences sp = prefs(context);
            if (!sp.getBoolean(KEY_NOTICE_SEEN, false)) {
                sp.edit().putBoolean(KEY_NOTICE_SEEN, true).apply();
            }
        }
    }

    /**
     * Checks whether the 24h watched-app sampling window is open, using monotonic elapsed time
     * within the current boot to resist wall-clock rollback.
     */
    static boolean shouldSampleWatchedApps(Context context, long nowEpochMs, long nowElapsedMs) {
        if (context == null || nowEpochMs <= 0L) return false;
        synchronized (PREFS_LOCK) {
            SharedPreferences sp = prefs(context);
            if (!sp.getBoolean(KEY_ENABLED, true)) return false;
            if (lastWatchedSampleElapsedMs > 0L
                    && nowElapsedMs >= lastWatchedSampleElapsedMs
                    && nowElapsedMs - lastWatchedSampleElapsedMs < WATCHED_SAMPLE_INTERVAL_MS) {
                return false;
            }
            long lastEpoch = sp.getLong(KEY_LAST_WATCHED_SAMPLE_MS, 0L);
            if (lastEpoch <= 0L) return true;
            if (nowEpochMs < lastEpoch) {
                // Wall clock moved backward; only allow resampling if shifted back by more than 24h
                // and no monotonic in-boot sample was recorded.
                return (lastEpoch - nowEpochMs) >= WATCHED_SAMPLE_INTERVAL_MS;
            }
            return nowEpochMs - lastEpoch >= WATCHED_SAMPLE_INTERVAL_MS;
        }
    }

    static void markWatchedAppsSampled(Context context, long nowEpochMs, long nowElapsedMs) {
        if (context == null || nowEpochMs <= 0L) return;
        synchronized (PREFS_LOCK) {
            SharedPreferences sp = prefs(context);
            if (!sp.getBoolean(KEY_ENABLED, true)) return;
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

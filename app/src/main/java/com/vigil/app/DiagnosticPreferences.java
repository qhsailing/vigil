package com.vigil.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** User preferences and rate limits; connection verdicts come only from automatic reads. */
final class DiagnosticPreferences {
    static final String QUICK_SETTINGS_TILE_ADDED = "quick_settings_tile_added";
    static final String GMS_GUARD_ENABLED = "gms_guard_enabled";
    private static final String KEY_SELECTED = "selected";
    private static final String KEY_GMS_GUARD_CONSENTED = "gms_guard_consented";
    private static final String KEY_GMS_GUARD_RESTORE_COUNT = "gms_guard_restore_count";
    private static final String KEY_GMS_GUARD_LAST_RESTORE_AT = "gms_guard_last_restore_at";
    private static final String KEY_GMS_GUARD_LAST_OUTCOME = "gms_guard_last_outcome";
    private static final String KEY_GMS_GUARD_LAST_WRITE_ELAPSED = "gms_guard_last_write_elapsed";
    private static final String KEY_GMS_GUARD_WINDOW_START_ELAPSED = "gms_guard_window_start_elapsed";
    private static final String KEY_GMS_GUARD_WINDOW_WRITES = "gms_guard_window_writes";
    private static final String KEY_GMS_GUARD_BACKOFF_UNTIL_ELAPSED = "gms_guard_backoff_until_elapsed";
    private static final Object SELECTED_LOCK = new Object();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("push_diagnostics_v3", Context.MODE_PRIVATE); }
    static boolean isQuickSettingsTileAdded(Context c) {
        return prefs(c).getBoolean(QUICK_SETTINGS_TILE_ADDED, false);
    }
    static void setQuickSettingsTileAdded(Context c, boolean added) {
        prefs(c).edit().putBoolean(QUICK_SETTINGS_TILE_ADDED, added).apply();
    }
    static boolean isGmsGuardEnabled(Context c) {
        return prefs(c).getBoolean(GMS_GUARD_ENABLED, false);
    }
    static void setGmsGuardEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean(GMS_GUARD_ENABLED, enabled).apply();
    }
    static boolean isGmsGuardConsented(Context c) {
        return prefs(c).getBoolean(KEY_GMS_GUARD_CONSENTED, false);
    }
    static void setGmsGuardConsented(Context c, boolean consented) {
        prefs(c).edit().putBoolean(KEY_GMS_GUARD_CONSENTED, consented).apply();
    }
    static int gmsGuardRestoreCount(Context c) {
        return Math.max(0, prefs(c).getInt(KEY_GMS_GUARD_RESTORE_COUNT, 0));
    }
    static long gmsGuardLastRestoreAt(Context c) {
        return Math.max(0L, prefs(c).getLong(KEY_GMS_GUARD_LAST_RESTORE_AT, 0L));
    }
    static String gmsGuardLastOutcome(Context c) {
        return prefs(c).getString(KEY_GMS_GUARD_LAST_OUTCOME, null);
    }
    static void setGmsGuardLastOutcome(Context c, String outcomeName) {
        SharedPreferences.Editor editor = prefs(c).edit();
        if (outcomeName == null) editor.remove(KEY_GMS_GUARD_LAST_OUTCOME);
        else editor.putString(KEY_GMS_GUARD_LAST_OUTCOME, outcomeName);
        editor.apply();
    }
    static void recordGmsGuardRestored(Context c, long wallMs) {
        SharedPreferences sp = prefs(c);
        int nextCount = Math.max(0, sp.getInt(KEY_GMS_GUARD_RESTORE_COUNT, 0)) + 1;
        sp.edit()
                .putInt(KEY_GMS_GUARD_RESTORE_COUNT, nextCount)
                .putLong(KEY_GMS_GUARD_LAST_RESTORE_AT, Math.max(0L, wallMs))
                .putString(KEY_GMS_GUARD_LAST_OUTCOME, GmsFreezeGuard.Outcome.RESTORED.name())
                .putLong(KEY_GMS_GUARD_BACKOFF_UNTIL_ELAPSED, 0L)
                .apply();
    }
    static long gmsGuardLastWriteElapsed(Context c) {
        return Math.max(0L, prefs(c).getLong(KEY_GMS_GUARD_LAST_WRITE_ELAPSED, 0L));
    }
    static long gmsGuardWindowStartElapsed(Context c) {
        return Math.max(0L, prefs(c).getLong(KEY_GMS_GUARD_WINDOW_START_ELAPSED, 0L));
    }
    static int gmsGuardWindowWrites(Context c) {
        return Math.max(0, prefs(c).getInt(KEY_GMS_GUARD_WINDOW_WRITES, 0));
    }
    static long gmsGuardBackoffUntilElapsed(Context c) {
        return Math.max(0L, prefs(c).getLong(KEY_GMS_GUARD_BACKOFF_UNTIL_ELAPSED, 0L));
    }
    static void updateGmsGuardRateLimit(Context c, long lastWriteElapsed, long windowStartElapsed,
            int windowWrites, long backoffUntilElapsed) {
        prefs(c).edit()
                .putLong(KEY_GMS_GUARD_LAST_WRITE_ELAPSED, Math.max(0L, lastWriteElapsed))
                .putLong(KEY_GMS_GUARD_WINDOW_START_ELAPSED, Math.max(0L, windowStartElapsed))
                .putInt(KEY_GMS_GUARD_WINDOW_WRITES, Math.max(0, windowWrites))
                .putLong(KEY_GMS_GUARD_BACKOFF_UNTIL_ELAPSED, Math.max(0L, backoffUntilElapsed))
                .apply();
    }
    static void resetGmsGuardRateLimit(Context c) {
        prefs(c).edit()
                .remove(KEY_GMS_GUARD_LAST_WRITE_ELAPSED)
                .remove(KEY_GMS_GUARD_WINDOW_START_ELAPSED)
                .remove(KEY_GMS_GUARD_WINDOW_WRITES)
                .remove(KEY_GMS_GUARD_BACKOFF_UNTIL_ELAPSED)
                .apply();
    }
    static void clearGmsGuardStateForTest(Context c) {
        prefs(c).edit()
                .remove(GMS_GUARD_ENABLED)
                .remove(KEY_GMS_GUARD_CONSENTED)
                .remove(KEY_GMS_GUARD_RESTORE_COUNT)
                .remove(KEY_GMS_GUARD_LAST_RESTORE_AT)
                .remove(KEY_GMS_GUARD_LAST_OUTCOME)
                .remove(KEY_GMS_GUARD_LAST_WRITE_ELAPSED)
                .remove(KEY_GMS_GUARD_WINDOW_START_ELAPSED)
                .remove(KEY_GMS_GUARD_WINDOW_WRITES)
                .remove(KEY_GMS_GUARD_BACKOFF_UNTIL_ELAPSED)
                .apply();
    }
    static Set<String> selected(Context c) {
        synchronized (SELECTED_LOCK) {
            return readSelectedLocked(c);
        }
    }
    /** Replaces the full watched set; production mutations should use setSelected/removeSelected. */
    static void selected(Context c, Set<String> packages) {
        synchronized (SELECTED_LOCK) {
            Set<String> copy = packages == null ? new HashSet<>() : new HashSet<>(packages);
            prefs(c).edit().putStringSet(KEY_SELECTED, copy).apply();
        }
    }
    static Set<String> setSelected(Context c, String packageName, boolean checked) {
        synchronized (SELECTED_LOCK) {
            Set<String> current = readSelectedLocked(c);
            if (packageName == null || packageName.isEmpty()) return current;
            boolean changed = checked ? current.add(packageName) : current.remove(packageName);
            if (changed) {
                prefs(c).edit().putStringSet(KEY_SELECTED, new HashSet<>(current)).apply();
            }
            return current;
        }
    }
    static Set<String> removeSelected(Context c, Collection<String> packagesToRemove) {
        synchronized (SELECTED_LOCK) {
            Set<String> current = readSelectedLocked(c);
            if (packagesToRemove == null || packagesToRemove.isEmpty()) return current;
            if (current.removeAll(packagesToRemove)) {
                prefs(c).edit().putStringSet(KEY_SELECTED, new HashSet<>(current)).apply();
            }
            return current;
        }
    }
    private static Set<String> readSelectedLocked(Context c) {
        Set<String> stored = prefs(c).getStringSet(KEY_SELECTED, Collections.emptySet());
        return stored == null ? new HashSet<>() : new HashSet<>(stored);
    }
    static boolean requestAllowed(Context c) {
        long now = SystemClock.elapsedRealtime();
        long previous = prefs(c).getLong("request_elapsed", -60000);
        if (previous <= now && now - previous < 60000) return false;
        prefs(c).edit().putLong("request_elapsed", now).apply();
        return true;
    }
}

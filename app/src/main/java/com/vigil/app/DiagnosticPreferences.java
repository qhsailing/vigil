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
    private static final String KEY_SELECTED = "selected";
    private static final String[] LEGACY_GMS_GUARD_KEYS = {
            "gms_guard_enabled",
            "gms_guard_consented",
            "gms_guard_restore_count",
            "gms_guard_last_restore_at",
            "gms_guard_last_outcome",
            "gms_guard_last_write_elapsed",
            "gms_guard_window_start_elapsed",
            "gms_guard_window_writes",
            "gms_guard_backoff_until_elapsed"
    };
    private static final Object SELECTED_LOCK = new Object();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("push_diagnostics_v3", Context.MODE_PRIVATE); }
    static boolean isQuickSettingsTileAdded(Context c) {
        return prefs(c).getBoolean(QUICK_SETTINGS_TILE_ADDED, false);
    }
    static void setQuickSettingsTileAdded(Context c, boolean added) {
        prefs(c).edit().putBoolean(QUICK_SETTINGS_TILE_ADDED, added).apply();
    }
    /** Returns true if any legacy preview auto-guard preference key is still present. */
    static boolean hasLegacyGmsGuardPrefs(Context c) {
        SharedPreferences sp = prefs(c);
        for (String key : LEGACY_GMS_GUARD_KEYS) {
            if (sp.contains(key)) {
                return true;
            }
        }
        return false;
    }
    /** Removes legacy preview auto-guard keys if present; no-ops with zero disk writes otherwise. */
    static boolean clearLegacyGmsGuardPrefs(Context c) {
        if (!hasLegacyGmsGuardPrefs(c)) return false;
        SharedPreferences.Editor editor = prefs(c).edit();
        for (String key : LEGACY_GMS_GUARD_KEYS) {
            editor.remove(key);
        }
        editor.apply();
        return true;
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
    record SelectionChange(boolean changed, Set<String> selected) { }

    static Set<String> setSelected(Context c, String packageName, boolean checked) {
        return setSelectedWithChange(c, packageName, checked).selected();
    }

    static SelectionChange setSelectedWithChange(Context c, String packageName, boolean checked) {
        synchronized (SELECTED_LOCK) {
            Set<String> current = readSelectedLocked(c);
            if (packageName == null || packageName.isEmpty()) {
                return new SelectionChange(false, current);
            }
            boolean changed = checked ? current.add(packageName) : current.remove(packageName);
            if (changed) {
                prefs(c).edit().putStringSet(KEY_SELECTED, new HashSet<>(current)).apply();
            }
            return new SelectionChange(changed, current);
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
    /** Pure read-only check for whether the shared 60s reconnect rate limit is currently open. */
    static boolean canRequestNow(Context c) {
        long now = SystemClock.elapsedRealtime();
        long previous = prefs(c).getLong("request_elapsed", -60000);
        return previous > now || now - previous >= 60000;
    }

    static boolean requestAllowed(Context c) {
        if (!canRequestNow(c)) return false;
        prefs(c).edit().putLong("request_elapsed", SystemClock.elapsedRealtime()).apply();
        return true;
    }
}

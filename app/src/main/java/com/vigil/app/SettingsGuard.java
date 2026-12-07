package com.vigil.app;

import android.content.Context;
import android.os.SystemClock;
import android.provider.Settings;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Read-only access: no key editor, package injection or settings writes. */
public final class SettingsGuard {
    public static final String KEY = "MILLET_NO_RESTRICT_APP";
    public static final String LOCKED_APPS_KEY = "locked_apps";
    private static final long DUMP_CACHE_TTL_MS = 5000L;
    private static final Object DUMP_LOCK = new Object();
    private static long dumpGeneration;
    private static Set<String> cachedDumpResult;
    private static int cachedDumpUser = -1;
    private static long cachedDumpAtMs;
    private static boolean hasCachedDump;

    static void invalidateLockedAppsCache() {
        synchronized (DUMP_LOCK) {
            dumpGeneration++;
            clearDumpCacheLocked();
        }
    }

    private static void clearDumpCacheLocked() {
        cachedDumpResult = null;
        cachedDumpUser = -1;
        cachedDumpAtMs = 0L;
        hasCachedDump = false;
    }

    public static String read(Context context) {
        try { return Settings.System.getString(context.getContentResolver(), KEY); }
        catch (RuntimeException e) { return null; }
    }

    record LockedAppsRead(Set<String> packages, boolean fromPrivilegedDump, boolean needsPrivilegedFallback) {
        static final LockedAppsRead EMPTY = new LockedAppsRead(null, false, false);
    }

    public static Set<String> readLockedApps(Context context) {
        return readLockedAppsWithSource(context, () -> true).packages();
    }

    static LockedAppsRead readLockedAppsWithSource(Context context, BooleanSupplier isForeground) {
        if (context == null) return LockedAppsRead.EMPTY;
        int userId = android.os.Process.myUid() / 100000;
        try {
            String raw = Settings.System.getString(context.getContentResolver(), LOCKED_APPS_KEY);
            if (raw != null) return new LockedAppsRead(LockedAppsParser.parse(raw, userId), false, false);
        } catch (RuntimeException ignored) { }
        if (!DirectGmsAccess.isReady(context)) {
            invalidateLockedAppsCache();
            return LockedAppsRead.EMPTY;
        }
        long startGeneration;
        synchronized (DUMP_LOCK) {
            long now = SystemClock.elapsedRealtime();
            if (hasCachedDump && cachedDumpUser == userId && now >= cachedDumpAtMs
                    && now - cachedDumpAtMs < DUMP_CACHE_TTL_MS) {
                return new LockedAppsRead(cachedDumpResult, true, false);
            }
            startGeneration = dumpGeneration;
        }
        if (isForeground == null || !isForeground.getAsBoolean()) {
            return new LockedAppsRead(null, false, true);
        }
        if (!DirectGmsAccess.isReady(context)) {
            invalidateLockedAppsCache();
            return LockedAppsRead.EMPTY;
        }
        if (!isForeground.getAsBoolean()) {
            return new LockedAppsRead(null, false, true);
        }
        String dumped = dumpLockedApps(userId);
        if (Thread.currentThread().isInterrupted()) return LockedAppsRead.EMPTY;
        if (!DirectGmsAccess.isReady(context)) {
            invalidateLockedAppsCache();
            return LockedAppsRead.EMPTY;
        }
        Set<String> parsed = LockedAppsParser.parse(dumped, userId);
        long measuredAt = SystemClock.elapsedRealtime();
        synchronized (DUMP_LOCK) {
            if (dumpGeneration != startGeneration) {
                return LockedAppsRead.EMPTY;
            }
            cachedDumpResult = parsed;
            cachedDumpUser = userId;
            cachedDumpAtMs = measuredAt;
            hasCachedDump = true;
        }
        if (!DirectGmsAccess.isReady(context)) {
            invalidateLockedAppsCache();
            return LockedAppsRead.EMPTY;
        }
        return new LockedAppsRead(parsed, true, false);
    }

    private static String dumpLockedApps(int userId) {
        java.lang.Process process = null;
        try {
            process = new ProcessBuilder("/system/bin/dumpsys", "-t", "3", "settings")
                    .redirectErrorStream(true)
                    .start();
            final InputStream input = process.getInputStream();
            final AtomicReference<String> extracted = new AtomicReference<>();
            final AtomicBoolean readFailed = new AtomicBoolean();
            final CountDownLatch drained = new CountDownLatch(1);
            Thread reader = new Thread(() -> {
                try (Reader r = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                    extracted.set(LockedAppsParser.extractSettingsDumpValue(r, userId, LOCKED_APPS_KEY));
                } catch (IOException ignored) {
                    readFailed.set(true);
                } finally {
                    drained.countDown();
                }
            }, "locked-apps-dump");
            reader.setDaemon(true);
            reader.start();
            long deadline = SystemClock.elapsedRealtime() + 4000L;
            while (true) {
                try {
                    int exit = process.exitValue();
                    if (!drained.await(1, TimeUnit.SECONDS)) return null;
                    if (readFailed.get() || exit != 0) return null;
                    return extracted.get();
                } catch (IllegalThreadStateException running) {
                    if (SystemClock.elapsedRealtime() >= deadline) return null;
                    Thread.sleep(20);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException | RuntimeException ignored) {
            return null;
        } finally {
            if (process != null) process.destroy();
        }
    }
}

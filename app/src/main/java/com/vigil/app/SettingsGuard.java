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
    public static final String POWER_PROC_WHITELIST_KEY = "power_proc_white_list";
    private static final long DUMP_CACHE_TTL_MS = 5000L;
    private static final Object DUMP_LOCK = new Object();
    private static long dumpGeneration;
    private static Set<String> cachedDumpResult;
    private static int cachedDumpUser = -1;
    private static long cachedDumpAtMs;
    private static boolean hasCachedDump;

    private static final Object PROC_DUMP_LOCK = new Object();
    private static long procDumpGeneration;
    private static String cachedProcDumpResult;
    private static int cachedProcDumpUser = -1;
    private static long cachedProcDumpAtMs;
    private static boolean hasCachedProcDump;

    record ProcWhitelistRead(String value, boolean fromPrivilegedDump, boolean directBlocked) {
        static final ProcWhitelistRead EMPTY = new ProcWhitelistRead(null, false, false);
    }

    static void invalidateLockedAppsCache() {
        synchronized (DUMP_LOCK) {
            dumpGeneration++;
            clearDumpCacheLocked();
        }
    }

    static void invalidatePowerProcWhitelistCache() {
        synchronized (PROC_DUMP_LOCK) {
            procDumpGeneration++;
            clearProcDumpCacheLocked();
        }
    }

    private static void clearDumpCacheLocked() {
        cachedDumpResult = null;
        cachedDumpUser = -1;
        cachedDumpAtMs = 0L;
        hasCachedDump = false;
    }

    private static void clearProcDumpCacheLocked() {
        cachedProcDumpResult = null;
        cachedProcDumpUser = -1;
        cachedProcDumpAtMs = 0L;
        hasCachedProcDump = false;
    }

    public static String read(Context context) {
        try { return Settings.System.getString(context.getContentResolver(), KEY); }
        catch (RuntimeException e) { return null; }
    }

    static ProcWhitelistRead readPowerProcWhitelistDirect(Context context) {
        if (context == null) return ProcWhitelistRead.EMPTY;
        try {
            String value = Settings.System.getString(context.getContentResolver(), POWER_PROC_WHITELIST_KEY);
            return new ProcWhitelistRead(value, false, false);
        } catch (SecurityException denied) {
            return new ProcWhitelistRead(null, false, true);
        } catch (RuntimeException ignored) {
            return ProcWhitelistRead.EMPTY;
        }
    }

    static ProcWhitelistRead peekFreshPowerProcWhitelistDump(Context context) {
        if (context == null || !DirectGmsAccess.isReady(context)) {
            invalidatePowerProcWhitelistCache();
            return null;
        }
        return peekFreshPowerProcWhitelistAuthorized();
    }

    static ProcWhitelistRead peekFreshPowerProcWhitelistAuthorized() {
        int userId = android.os.Process.myUid() / 100000;
        synchronized (PROC_DUMP_LOCK) {
            long now = SystemClock.elapsedRealtime();
            if (hasCachedProcDump && cachedProcDumpUser == userId && now >= cachedProcDumpAtMs
                    && now - cachedProcDumpAtMs < DUMP_CACHE_TTL_MS) {
                return new ProcWhitelistRead(cachedProcDumpResult, true, true);
            }
            return null;
        }
    }

    static ProcWhitelistRead readPowerProcWhitelistPrivileged(Context context, BooleanSupplier isForeground) {
        if (context == null || !DirectGmsAccess.isReady(context)) {
            invalidatePowerProcWhitelistCache();
            return null;
        }
        if (isForeground == null || !isForeground.getAsBoolean()) {
            return null;
        }
        int userId = android.os.Process.myUid() / 100000;
        long startGeneration;
        synchronized (PROC_DUMP_LOCK) {
            long now = SystemClock.elapsedRealtime();
            if (hasCachedProcDump && cachedProcDumpUser == userId && now >= cachedProcDumpAtMs
                    && now - cachedProcDumpAtMs < DUMP_CACHE_TTL_MS) {
                return new ProcWhitelistRead(cachedProcDumpResult, true, true);
            }
            startGeneration = procDumpGeneration;
        }
        if (!isForeground.getAsBoolean()) {
            return null;
        }
        if (!DirectGmsAccess.isReady(context)) {
            invalidatePowerProcWhitelistCache();
            return null;
        }
        String dumped = dumpSettingValue(userId, POWER_PROC_WHITELIST_KEY, false, "proc-whitelist-dump");
        if (Thread.currentThread().isInterrupted()) {
            return null;
        }
        if (!DirectGmsAccess.isReady(context)) {
            invalidatePowerProcWhitelistCache();
            return null;
        }
        long measuredAt = SystemClock.elapsedRealtime();
        synchronized (PROC_DUMP_LOCK) {
            if (procDumpGeneration != startGeneration) {
                return null;
            }
            cachedProcDumpResult = dumped;
            cachedProcDumpUser = userId;
            cachedProcDumpAtMs = measuredAt;
            hasCachedProcDump = true;
        }
        if (!DirectGmsAccess.isReady(context)) {
            invalidatePowerProcWhitelistCache();
            return null;
        }
        return new ProcWhitelistRead(dumped, true, true);
    }

    public static String readPowerProcWhitelist(Context context) {
        ProcWhitelistRead direct = readPowerProcWhitelistDirect(context);
        if (!direct.directBlocked()) {
            return direct.value();
        }
        ProcWhitelistRead privileged = readPowerProcWhitelistPrivileged(context, PushRuntime::hasForegroundListener);
        return privileged == null ? null : privileged.value();
    }

    public static Set<String> readLockedApps(Context context) {
        if (context == null) return null;
        int userId = android.os.Process.myUid() / 100000;
        try {
            String raw = Settings.System.getString(context.getContentResolver(), LOCKED_APPS_KEY);
            if (raw != null) return LockedAppsParser.parse(raw, userId);
        } catch (RuntimeException ignored) { }
        if (!DirectGmsAccess.isReady(context)) {
            invalidateLockedAppsCache();
            return null;
        }
        long startGeneration;
        synchronized (DUMP_LOCK) {
            long now = SystemClock.elapsedRealtime();
            if (hasCachedDump && cachedDumpUser == userId && now >= cachedDumpAtMs
                    && now - cachedDumpAtMs < DUMP_CACHE_TTL_MS) {
                return cachedDumpResult;
            }
            startGeneration = dumpGeneration;
        }
        if (!DirectGmsAccess.isReady(context)) {
            invalidateLockedAppsCache();
            return null;
        }
        String dumped = dumpSettingValue(userId, LOCKED_APPS_KEY, true, "locked-apps-dump");
        if (Thread.currentThread().isInterrupted()) return null;
        if (!DirectGmsAccess.isReady(context)) {
            invalidateLockedAppsCache();
            return null;
        }
        Set<String> parsed = LockedAppsParser.parse(dumped, userId);
        long measuredAt = SystemClock.elapsedRealtime();
        synchronized (DUMP_LOCK) {
            if (dumpGeneration != startGeneration) {
                return null;
            }
            cachedDumpResult = parsed;
            cachedDumpUser = userId;
            cachedDumpAtMs = measuredAt;
            hasCachedDump = true;
        }
        if (!DirectGmsAccess.isReady(context)) {
            invalidateLockedAppsCache();
            return null;
        }
        return parsed;
    }

    private static String dumpSettingValue(int userId, String settingName, boolean jsonArrayOnly, String threadName) {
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
                    extracted.set(jsonArrayOnly
                            ? LockedAppsParser.extractSettingsDumpValue(r, userId, settingName)
                            : LockedAppsParser.extractPlainSettingsDumpValue(r, userId, settingName));
                } catch (IOException ignored) {
                    readFailed.set(true);
                } finally {
                    drained.countDown();
                }
            }, threadName);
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

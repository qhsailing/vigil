package com.vigil.app;

import android.content.Context;
import android.os.SystemClock;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Controlled read-only reader for HyperOS {@code dumpsys greezer} and Android {@code dumpsys deviceidle}.
 * Executes only when app-owned diagnostic permissions are active and a foreground surface is listening,
 * with monotonic TTL caching and immediate invalidation on revocation or explicit refresh.
 */
final class SystemPushDiagnostics {
    static final long GREEZER_CACHE_TTL_MS = 10_000L;
    private static final long GREEZER_WALL_CLOCK_DRIFT_TOLERANCE_MS = 2_000L;
    private static final long DEVICE_IDLE_CACHE_TTL_MS = 30_000L;
    private static final long PROCESS_TIMEOUT_MS = 4_500L;
    private static final Object CACHE_LOCK = new Object();

    private static long cacheGeneration;
    private static boolean hasGreezerCache;
    private static int cachedGmsUid = -1;
    private static long cachedGreezerAtMs;
    private static long cachedGreezerWallMs;
    private static ZoneId cachedGreezerZone;
    private static GreezerParser.Report cachedGreezer;

    private static boolean hasDeepDozeCache;
    private static long cachedDeepDozeAtMs;
    private static DeviceIdleParser.DeepDozeInfo cachedDeepDoze;

    record Result(
            GreezerParser.Report gmsFreezer,
            DeviceIdleParser.DeepDozeInfo deepDoze,
            boolean fresh,
            long generation,
            long greezerMeasuredElapsed) {
        static final Result EMPTY = new Result(null, null, false, -1L, 0L);

        Result(
                GreezerParser.Report gmsFreezer,
                DeviceIdleParser.DeepDozeInfo deepDoze,
                boolean fresh,
                long generation) {
            this(gmsFreezer, deepDoze, fresh, generation, 0L);
        }
    }

    record Peek(
            GreezerParser.Report gmsFreezer,
            DeviceIdleParser.DeepDozeInfo deepDoze,
            boolean greezerFresh,
            boolean deepDozeFresh,
            long greezerMeasuredElapsed,
            long generation) {
        static final Peek EMPTY = new Peek(null, null, false, false, 0L, -1L);

        Peek(
                GreezerParser.Report gmsFreezer,
                DeviceIdleParser.DeepDozeInfo deepDoze,
                boolean greezerFresh,
                boolean deepDozeFresh) {
            this(gmsFreezer, deepDoze, greezerFresh, deepDozeFresh, 0L, -1L);
        }
    }

    private SystemPushDiagnostics() { }

    static long currentGeneration() {
        synchronized (CACHE_LOCK) {
            return cacheGeneration;
        }
    }

    static void invalidateCache() {
        synchronized (CACHE_LOCK) {
            cacheGeneration++;
            clearCacheLocked();
        }
    }

    static boolean runIfGenerationMatches(long expectedGeneration, Runnable action) {
        synchronized (CACHE_LOCK) {
            if (cacheGeneration != expectedGeneration) return false;
            action.run();
            return true;
        }
    }

    private static void clearCacheLocked() {
        hasGreezerCache = false;
        cachedGmsUid = -1;
        cachedGreezerAtMs = 0L;
        cachedGreezerWallMs = 0L;
        cachedGreezerZone = null;
        cachedGreezer = null;
        hasDeepDozeCache = false;
        cachedDeepDozeAtMs = 0L;
        cachedDeepDoze = null;
    }

    static boolean isClockAndZoneConsistent(
            long baseMono, long baseWall, ZoneId baseZone,
            long nowMono, long nowWall, ZoneId nowZone) {
        if (baseZone == null || !baseZone.equals(nowZone) || nowMono < baseMono) {
            return false;
        }
        try {
            long monoDelta = Math.subtractExact(nowMono, baseMono);
            long wallDelta = Math.subtractExact(nowWall, baseWall);
            long drift = Math.subtractExact(wallDelta, monoDelta);
            return drift >= -GREEZER_WALL_CLOCK_DRIFT_TOLERANCE_MS
                    && drift <= GREEZER_WALL_CLOCK_DRIFT_TOLERANCE_MS;
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    private static boolean isGreezerCacheFreshLocked(
            int targetUid, long nowMono, long nowWall, ZoneId nowZone) {
        if (targetUid < 0
                || !hasGreezerCache
                || cachedGmsUid != targetUid
                || nowMono < cachedGreezerAtMs
                || nowMono - cachedGreezerAtMs >= GREEZER_CACHE_TTL_MS) {
            return false;
        }
        return isClockAndZoneConsistent(
                cachedGreezerAtMs, cachedGreezerWallMs, cachedGreezerZone,
                nowMono, nowWall, nowZone);
    }

    static Peek peekFresh(Context context, Integer gmsUid) {
        if (context == null || !DirectGmsAccess.isReady(context)) {
            invalidateCache();
            return Peek.EMPTY;
        }
        return peekFreshAuthorized(gmsUid);
    }

    static Peek peekFreshAuthorized(Integer gmsUid) {
        int targetUid = gmsUid != null && gmsUid >= 0 ? gmsUid : -1;
        synchronized (CACHE_LOCK) {
            long now = SystemClock.elapsedRealtime();
            long nowWall = System.currentTimeMillis();
            ZoneId nowZone = ZoneId.systemDefault();
            boolean greezerFresh = isGreezerCacheFreshLocked(targetUid, now, nowWall, nowZone);
            boolean dozeFresh = hasDeepDozeCache
                    && now >= cachedDeepDozeAtMs
                    && now - cachedDeepDozeAtMs < DEVICE_IDLE_CACHE_TTL_MS;
            return new Peek(
                    greezerFresh ? cachedGreezer : null,
                    dozeFresh ? cachedDeepDoze : null,
                    greezerFresh,
                    dozeFresh,
                    greezerFresh ? cachedGreezerAtMs : 0L,
                    cacheGeneration);
        }
    }

    static Result query(Context context, Integer gmsUid, BooleanSupplier isForeground) {
        if (context == null || !DirectGmsAccess.isReady(context)) {
            invalidateCache();
            return Result.EMPTY;
        }
        if (isForeground == null || !isForeground.getAsBoolean()) {
            return Result.EMPTY;
        }
        int targetUid = gmsUid != null && gmsUid >= 0 ? gmsUid : -1;
        long startGeneration;
        boolean needGreezer;
        boolean needDeepDoze;
        GreezerParser.Report freezer = null;
        long freezerMeasuredElapsed = 0L;
        DeviceIdleParser.DeepDozeInfo deepDoze = null;

        synchronized (CACHE_LOCK) {
            long now = SystemClock.elapsedRealtime();
            long nowWall = System.currentTimeMillis();
            ZoneId nowZone = ZoneId.systemDefault();
            startGeneration = cacheGeneration;
            boolean greezerFresh = isGreezerCacheFreshLocked(targetUid, now, nowWall, nowZone);
            boolean dozeFresh = hasDeepDozeCache
                    && now >= cachedDeepDozeAtMs
                    && now - cachedDeepDozeAtMs < DEVICE_IDLE_CACHE_TTL_MS;

            if (greezerFresh) {
                freezer = cachedGreezer;
                freezerMeasuredElapsed = cachedGreezerAtMs;
            }
            if (dozeFresh) deepDoze = cachedDeepDoze;

            needGreezer = targetUid >= 0 && !greezerFresh;
            needDeepDoze = !dozeFresh;
        }

        if (!needGreezer && !needDeepDoze) {
            if (!DirectGmsAccess.isReady(context)) {
                invalidateCache();
                return Result.EMPTY;
            }
            synchronized (CACHE_LOCK) {
                if (cacheGeneration != startGeneration) {
                    return Result.EMPTY;
                }
            }
            return new Result(freezer, deepDoze, true, startGeneration, freezerMeasuredElapsed);
        }

        if (needGreezer) {
            if (!isForeground.getAsBoolean()) {
                return Result.EMPTY;
            }
            if (!DirectGmsAccess.isReady(context)) {
                invalidateCache();
                return Result.EMPTY;
            }
            synchronized (CACHE_LOCK) {
                if (cacheGeneration != startGeneration) {
                    return Result.EMPTY;
                }
            }
            long queryMono = SystemClock.elapsedRealtime();
            long queryWall = System.currentTimeMillis();
            ZoneId queryZone = ZoneId.systemDefault();
            GreezerParser.Report measured = readGreezer(context, targetUid, queryWall, queryZone);
            if (Thread.currentThread().isInterrupted()) {
                return Result.EMPTY;
            }
            if (!DirectGmsAccess.isReady(context)) {
                invalidateCache();
                return Result.EMPTY;
            }
            long postMono = SystemClock.elapsedRealtime();
            long postWall = System.currentTimeMillis();
            ZoneId postZone = ZoneId.systemDefault();
            if (!isClockAndZoneConsistent(queryMono, queryWall, queryZone, postMono, postWall, postZone)) {
                return Result.EMPTY;
            }
            synchronized (CACHE_LOCK) {
                if (cacheGeneration != startGeneration) {
                    return Result.EMPTY;
                }
                hasGreezerCache = true;
                cachedGmsUid = targetUid;
                cachedGreezerAtMs = queryMono;
                cachedGreezerWallMs = queryWall;
                cachedGreezerZone = queryZone;
                cachedGreezer = measured;
            }
            freezer = measured;
            freezerMeasuredElapsed = measured != null ? queryMono : 0L;
        }

        if (needDeepDoze) {
            if (!isForeground.getAsBoolean()) {
                return Result.EMPTY;
            }
            if (!DirectGmsAccess.isReady(context)) {
                invalidateCache();
                return Result.EMPTY;
            }
            synchronized (CACHE_LOCK) {
                if (cacheGeneration != startGeneration) {
                    return Result.EMPTY;
                }
            }
            DeviceIdleParser.DeepDozeInfo measured = readDeepDoze(context);
            if (Thread.currentThread().isInterrupted()) {
                return Result.EMPTY;
            }
            if (!DirectGmsAccess.isReady(context)) {
                invalidateCache();
                return Result.EMPTY;
            }
            long measuredAt = SystemClock.elapsedRealtime();
            synchronized (CACHE_LOCK) {
                if (cacheGeneration != startGeneration) {
                    return Result.EMPTY;
                }
                hasDeepDozeCache = true;
                cachedDeepDozeAtMs = measuredAt;
                cachedDeepDoze = measured;
            }
            deepDoze = measured;
        }

        if (!DirectGmsAccess.isReady(context)) {
            invalidateCache();
            return Result.EMPTY;
        }
        synchronized (CACHE_LOCK) {
            if (cacheGeneration != startGeneration) {
                return Result.EMPTY;
            }
        }
        return new Result(freezer, deepDoze, true, startGeneration, freezerMeasuredElapsed);
    }

    private static GreezerParser.Report readGreezer(
            Context context, int gmsUid, long nowWallMs, ZoneId zone) {
        java.lang.Process process = null;
        try {
            process = new ProcessBuilder("/system/bin/dumpsys", "-t", "3", "greezer")
                    .redirectErrorStream(true)
                    .start();
            final InputStream input = process.getInputStream();
            final AtomicReference<GreezerParser.Report> parsed = new AtomicReference<>();
            final AtomicBoolean readFailed = new AtomicBoolean();
            final CountDownLatch drained = new CountDownLatch(1);
            Thread reader = new Thread(() -> {
                try (Reader r = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                    parsed.set(GreezerParser.parse(r, gmsUid, nowWallMs, zone));
                } catch (IOException ignored) {
                    readFailed.set(true);
                } finally {
                    drained.countDown();
                }
            }, "greezer-dump");
            reader.setDaemon(true);
            reader.start();

            long deadline = SystemClock.elapsedRealtime() + PROCESS_TIMEOUT_MS;
            while (true) {
                try {
                    int exit = process.exitValue();
                    if (!drained.await(1, TimeUnit.SECONDS)) return null;
                    if (exit != 0 || readFailed.get() || !DirectGmsAccess.isReady(context)) return null;
                    return parsed.get();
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

    private static DeviceIdleParser.DeepDozeInfo readDeepDoze(Context context) {
        java.lang.Process process = null;
        try {
            long deadline = SystemClock.elapsedRealtime() + PROCESS_TIMEOUT_MS;
            process = new ProcessBuilder("/system/bin/dumpsys", "-t", "3", "deviceidle")
                    .redirectErrorStream(true)
                    .start();
            final InputStream input = process.getInputStream();
            final AtomicReference<DeviceIdleParser.ParseOutcome> parsed = new AtomicReference<>();
            final AtomicBoolean readFailed = new AtomicBoolean();
            final CountDownLatch finished = new CountDownLatch(1);
            Thread reader = new Thread(() -> {
                try (Reader r = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                    parsed.set(DeviceIdleParser.parseWithBoundary(r));
                } catch (IOException ignored) {
                    readFailed.set(true);
                } finally {
                    finished.countDown();
                }
            }, "deviceidle-dump");
            reader.setDaemon(true);
            reader.start();

            long waitMs = Math.max(1L, deadline - SystemClock.elapsedRealtime());
            if (!finished.await(waitMs, TimeUnit.MILLISECONDS)) {
                return null;
            }
            if (readFailed.get() || !DirectGmsAccess.isReady(context)) {
                return null;
            }
            DeviceIdleParser.ParseOutcome outcome = parsed.get();
            if (outcome == null || outcome.info() == null) {
                return null;
            }
            // When DeviceIdleParser cleanly encountered the next section boundary after Settings:,
            // terminate dumpsys promptly so early pipe closure does not stall on trailing sections.
            if (outcome.stoppedAtBoundary()) {
                return outcome.info();
            }
            // When EOF arrived without a section boundary, require a clean exit code within the deadline.
            while (true) {
                try {
                    int exit = process.exitValue();
                    if (exit != 0 || !DirectGmsAccess.isReady(context)) {
                        return null;
                    }
                    return outcome.info();
                } catch (IllegalThreadStateException running) {
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        return null;
                    }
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

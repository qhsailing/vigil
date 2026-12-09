package com.vigil.app;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import rikka.shizuku.Shizuku;

/** Coordinates temporary, short-lived Shizuku helper sessions for one-time diagnostic grants and one-time GMS unrestricted-list updates. */
public final class ShizukuBridge {
    static final String MANAGER_PACKAGE = "moe.shizuku.privileged.api";
    private static final int GUARD_PERMISSION_REQUEST_BASE = 20000;
    private static final long GUARD_PERMISSION_TIMEOUT_MS = 30_000L;
    private static final long SESSION_TIMEOUT_MS = 120_000L;
    private static final long BIND_TIMEOUT_MS = 10_000L;
    private static final long GRANT_IN_FLIGHT_WAIT_MS = 3_000L;
    private static final long MAIN_DISPATCH_TIMEOUT_MS = 2_000L;
    private static final long HELPER_EXIT_WAIT_MS = 1_500L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArraySet<Runnable> LISTENERS = new CopyOnWriteArraySet<>();
    private static final Object GUARD_RPC_LOCK = new Object();
    private static final AtomicLong NEXT_GUARD_RPC_ATTEMPT = new AtomicLong();
    private static long nextSessionId;
    private static volatile long activeSessionId;
    private static volatile ISettingsService service;
    private static volatile long serviceSessionId;
    private static volatile long grantInFlightSessionId;
    private static SessionConnection activeConnection;
    private static Shizuku.UserServiceArgs args;
    private static ComponentName guardComponent;
    private static Context app;
    private static boolean binding;
    private static boolean requestingPermission;
    private static int activePermissionRequestCode;
    private static long permissionSessionId;
    private static volatile long activeGuardPermissionRequestId;
    private static int activeGuardPermissionRequestCode;
    private static long activeGuardPermissionDeadlineElapsedMs;
    private static long nextGuardPermissionRequestId;
    private static IntConsumer guardPermissionCallback;
    private static Runnable guardPermissionTimeoutRunnable;
    private static final AtomicReference<GuardServiceConnection> ACTIVE_GUARD_CONN = new AtomicReference<>();
    private static boolean initialized;
    private static boolean automaticRebindUsed;
    private static long binderEventGeneration;
    private static volatile boolean binderAlive;
    private static Runnable bindTimeoutRunnable;
    private static Runnable sessionTimeoutRunnable;

    static volatile Boolean installedOverrideForTest;
    static volatile Boolean runningOverrideForTest;
    static volatile Boolean authorizedOverrideForTest;
    static volatile long guardPermissionTimeoutOverrideMsForTest = -1L;

    static final class GuardRpcResult {
        final GuardRpcStatus status;
        final boolean cleanupIncomplete;

        GuardRpcResult(GuardRpcStatus status, boolean cleanupIncomplete) {
            this.status = status;
            this.cleanupIncomplete = cleanupIncomplete;
        }
    }

    enum GuardRpcStatus {
        ALREADY_PRESENT,
        APPLIED,
        SHIZUKU_UNAVAILABLE,
        SHIZUKU_UNAUTHORIZED,
        FAILED
    }

    private static final class SessionConnection implements ServiceConnection {
        final long sessionId;

        SessionConnection(long sessionId) {
            this.sessionId = sessionId;
        }

        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            MAIN.post(() -> handleServiceConnected(this, binder));
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            MAIN.post(() -> {
                if (sessionId != activeSessionId) return;
                ISettingsService current = service;
                if (current != null && !current.asBinder().pingBinder()) {
                    helperDisconnected(sessionId, current.asBinder());
                }
            });
        }
    }

    private static final class GuardServiceConnection implements ServiceConnection {
        final Object lock = new Object();
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicBoolean bindAttempted = new AtomicBoolean(false);
        IBinder binder;
        boolean disconnected;
        long wakeSeq;

        @Override public void onServiceConnected(ComponentName name, IBinder serviceBinder) {
            synchronized (lock) {
                if (cancelled.get()) return;
                binder = serviceBinder;
                disconnected = false;
                wakeSeq++;
                lock.notifyAll();
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            synchronized (lock) {
                disconnected = true;
                wakeSeq++;
                lock.notifyAll();
            }
        }

        void markBinderDead() {
            synchronized (lock) {
                disconnected = true;
                wakeSeq++;
                lock.notifyAll();
            }
        }

        void wake() {
            synchronized (lock) {
                wakeSeq++;
                lock.notifyAll();
            }
        }
    }

    private static void handleServiceConnected(SessionConnection conn, IBinder binder) {
        if (conn == null || conn.sessionId == 0L || conn.sessionId != activeSessionId || conn != activeConnection) {
            if (activeSessionId == 0L && args != null && conn != null) {
                try { Shizuku.unbindUserService(args, conn, true); } catch (RuntimeException ignored) { }
            }
            return;
        }
        if (!isAuthorized() || (app != null && DirectGmsAccess.isReady(app))) {
            endGrantSession(conn.sessionId);
            return;
        }
        cancelBindTimeout();
        binding = false;
        if (binder != null && binder.pingBinder()) {
            service = ISettingsService.Stub.asInterface(binder);
            serviceSessionId = conn.sessionId;
            final long expectedSessionId = conn.sessionId;
            try {
                binder.linkToDeath(() -> MAIN.post(() -> helperDisconnected(expectedSessionId, binder)), 0);
            } catch (RemoteException e) {
                service = null;
                serviceSessionId = 0L;
            }
        }
        changed();
    }

    static void deliverServiceConnectedForTest(long sessionId, IBinder binder) {
        handleServiceConnected(new SessionConnection(sessionId), binder);
    }

    public static void initialize(Context context) {
        if (initialized) return;
        initialized = true;
        app = context.getApplicationContext();
        args = new Shizuku.UserServiceArgs(new ComponentName(context, SettingsUserService.class))
                .daemon(false).processNameSuffix("settings").debuggable(false)
                .version(BuildConfig.VERSION_CODE);
        // Store component only; each guard attempt builds a fresh UserServiceArgs with a unique tag
        // so late death callbacks from a prior helper can never tear down a retry connection.
        guardComponent = new ComponentName(context, SettingsUserService.class);
        Shizuku.addBinderReceivedListenerSticky(() -> MAIN.post(ShizukuBridge::onBinderReceived));
        Shizuku.addBinderDeadListener(() -> {
            GuardServiceConnection conn = ACTIVE_GUARD_CONN.get();
            if (conn != null) conn.markBinderDead();
            MAIN.post(ShizukuBridge::onBinderDead);
        });
        final long expectedGeneration = binderEventGeneration;
        Thread probe = new Thread(() -> {
            boolean alive = isRunning();
            MAIN.post(() -> {
                if (binderEventGeneration == expectedGeneration && alive && !binderAlive) {
                    onBinderReceived();
                }
            });
        }, "shizuku-binder-probe");
        probe.setDaemon(true);
        probe.start();
        Shizuku.addRequestPermissionResultListener((requestCode, grantResult) -> MAIN.post(() -> {
            if (activeGuardPermissionRequestId != 0L && requestCode == activeGuardPermissionRequestCode) {
                completeGuardPermissionRequest(activeGuardPermissionRequestId, grantResult);
                return;
            }
            if (requestCode != activePermissionRequestCode
                    || permissionSessionId == 0L
                    || permissionSessionId != activeSessionId) {
                return;
            }
            long sid = permissionSessionId;
            requestingPermission = false;
            permissionSessionId = 0L;
            activePermissionRequestCode = 0;
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                connect(sid);
                changed();
            } else {
                endGrantSession(sid);
            }
        }));
    }

    static boolean isRequestingGuardPermission() {
        return activeGuardPermissionRequestId != 0L;
    }

    static boolean isRequestingGuardPermission(long requestId) {
        return requestId != 0L && activeGuardPermissionRequestId == requestId;
    }

    private static void cancelGuardPermissionTimeout() {
        if (guardPermissionTimeoutRunnable != null) {
            MAIN.removeCallbacks(guardPermissionTimeoutRunnable);
            guardPermissionTimeoutRunnable = null;
        }
    }

    private static void completeGuardPermissionRequest(long requestId, int grantResult) {
        if (requestId == 0L || activeGuardPermissionRequestId != requestId) return;
        // Enforce deadline via monotonic elapsedRealtime() so deep sleep cannot extend a stale grant.
        boolean expired = activeGuardPermissionDeadlineElapsedMs > 0L
                && SystemClock.elapsedRealtime() > activeGuardPermissionDeadlineElapsedMs;
        int effectiveResult = expired ? PackageManager.PERMISSION_DENIED : grantResult;
        cancelGuardPermissionTimeout();
        activeGuardPermissionRequestId = 0L;
        activeGuardPermissionRequestCode = 0;
        activeGuardPermissionDeadlineElapsedMs = 0L;
        IntConsumer callback = guardPermissionCallback;
        guardPermissionCallback = null;
        if (callback != null) {
            callback.accept(effectiveResult);
        }
        changed();
    }

    static void cancelGuardPermissionRequest(long requestId) {
        if (requestId == 0L || activeGuardPermissionRequestId != requestId) return;
        cancelGuardPermissionTimeout();
        activeGuardPermissionRequestId = 0L;
        activeGuardPermissionRequestCode = 0;
        activeGuardPermissionDeadlineElapsedMs = 0L;
        guardPermissionCallback = null;
        changed();
    }

    static void cancelGuardPermissionRequestForTest() {
        long current = activeGuardPermissionRequestId;
        if (current != 0L) {
            cancelGuardPermissionRequest(current);
        } else {
            cancelGuardPermissionTimeout();
            activeGuardPermissionRequestCode = 0;
            activeGuardPermissionDeadlineElapsedMs = 0L;
            guardPermissionCallback = null;
        }
    }

    static long requestGuardPermission(IntConsumer callback) {
        if (activeGuardPermissionRequestId != 0L) {
            return 0L;
        }
        try {
            if (!isRunning() || Shizuku.isPreV11()) return 0L;
            long requestId = ++nextGuardPermissionRequestId;
            int code = GUARD_PERMISSION_REQUEST_BASE + (int) Math.floorMod(requestId, 10000L);
            activeGuardPermissionRequestId = requestId;
            activeGuardPermissionRequestCode = code;
            guardPermissionCallback = callback;
            Shizuku.requestPermission(code);
            scheduleGuardPermissionTimeout(requestId);
            changed();
            return requestId;
        } catch (RuntimeException e) {
            cancelGuardPermissionTimeout();
            activeGuardPermissionRequestId = 0L;
            activeGuardPermissionRequestCode = 0;
            activeGuardPermissionDeadlineElapsedMs = 0L;
            guardPermissionCallback = null;
            changed();
            return 0L;
        }
    }

    private static void scheduleGuardPermissionTimeout(long requestId) {
        cancelGuardPermissionTimeout();
        long timeoutMs = guardPermissionTimeoutOverrideMsForTest > 0L
                ? guardPermissionTimeoutOverrideMsForTest
                : GUARD_PERMISSION_TIMEOUT_MS;
        activeGuardPermissionDeadlineElapsedMs = SystemClock.elapsedRealtime() + timeoutMs;
        guardPermissionTimeoutRunnable = () -> {
            guardPermissionTimeoutRunnable = null;
            completeGuardPermissionRequest(requestId, PackageManager.PERMISSION_DENIED);
        };
        MAIN.postDelayed(guardPermissionTimeoutRunnable, timeoutMs);
    }

    static long startPendingGuardPermissionForTest(IntConsumer callback) {
        cancelGuardPermissionRequestForTest();
        long requestId = ++nextGuardPermissionRequestId;
        activeGuardPermissionRequestId = requestId;
        activeGuardPermissionRequestCode = GUARD_PERMISSION_REQUEST_BASE + (int) Math.floorMod(requestId, 10000L);
        guardPermissionCallback = callback;
        scheduleGuardPermissionTimeout(requestId);
        changed();
        return requestId;
    }

    static void expireGuardPermissionDeadlineForTest(long requestId) {
        if (requestId != 0L && activeGuardPermissionRequestId == requestId) {
            activeGuardPermissionDeadlineElapsedMs = Math.max(1L, SystemClock.elapsedRealtime() - 1L);
        }
    }

    static void deliverGuardPermissionResultForTest(long requestId, int grantResult) {
        completeGuardPermissionRequest(requestId, grantResult);
    }

    static void clearStaleGuardPermissionRequest(long requestId) {
        // Stale or timed-out permission requests always terminate as denied without auto-writing.
        completeGuardPermissionRequest(requestId, PackageManager.PERMISSION_DENIED);
    }

    /**
     * Runs a one-time, cross-user/cross-process uniquely tagged Shizuku helper call to append GMS
     * into {@code MILLET_NO_RESTRICT_APP}, unbinding both remote and local connection state
     * synchronously and waiting briefly for helper exit under {@code GUARD_RPC_LOCK}.
     */
    static GuardRpcResult runEnsureGmsUnrestricted(long bindTimeoutMs) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Guard Shizuku RPC must run on a background thread");
        }
        synchronized (GUARD_RPC_LOCK) {
            if (isGrantInFlight()) {
                long grantWaitDeadline = SystemClock.elapsedRealtime() + GRANT_IN_FLIGHT_WAIT_MS;
                while (isGrantInFlight() && SystemClock.elapsedRealtime() < grantWaitDeadline) {
                    try {
                        Thread.sleep(100L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return new GuardRpcResult(GuardRpcStatus.FAILED, false);
                    }
                }
            }
            if (!isRunning()) {
                return new GuardRpcResult(GuardRpcStatus.SHIZUKU_UNAVAILABLE, false);
            }
            if (!isAuthorized()) {
                return new GuardRpcResult(GuardRpcStatus.SHIZUKU_UNAUTHORIZED, false);
            }
            final ComponentName localGuardComponent = guardComponent;
            if (localGuardComponent == null) {
                return new GuardRpcResult(GuardRpcStatus.FAILED, false);
            }
            // Include UID + PID + monotonic counter so primary user and work profile never collide on tag.
            final long attemptId = NEXT_GUARD_RPC_ATTEMPT.incrementAndGet();
            final String uniqueTag = "gms_guard_" + android.os.Process.myUid()
                    + "_" + android.os.Process.myPid() + "_" + attemptId;
            final Shizuku.UserServiceArgs localGuardArgs = new Shizuku.UserServiceArgs(localGuardComponent)
                    .tag(uniqueTag)
                    .daemon(false)
                    .processNameSuffix("settings_guard")
                    .debuggable(false)
                    .version(BuildConfig.VERSION_CODE);
            final GuardServiceConnection guardConn = new GuardServiceConnection();
            final CountDownLatch helperDied = new CountDownLatch(1);
            final IBinder.DeathRecipient deathRecipient = helperDied::countDown;
            IBinder connectedBinder = null;
            boolean deathLinked = false;
            GuardRpcStatus rpcStatus = GuardRpcStatus.FAILED;
            boolean cleanupIncomplete = false;
            ACTIVE_GUARD_CONN.set(guardConn);
            try {
                final AtomicBoolean bindDispatched = new AtomicBoolean(false);
                boolean postedCompleted = runOnMainSync(() -> {
                    if (guardConn.cancelled.get() || !isRunning()) {
                        return;
                    }
                    // Mark attempted BEFORE calling bindUserService so even if Shizuku registers
                    // guardConn locally and then throws, finally still unbinds and removes it.
                    guardConn.bindAttempted.set(true);
                    try {
                        Shizuku.bindUserService(localGuardArgs, guardConn);
                        bindDispatched.set(true);
                    } catch (RuntimeException ignored) { }
                });
                if (!postedCompleted || !bindDispatched.get()) {
                    rpcStatus = isRunning() ? GuardRpcStatus.FAILED : GuardRpcStatus.SHIZUKU_UNAVAILABLE;
                } else {
                    long connectDeadline = SystemClock.elapsedRealtime() + Math.max(500L, bindTimeoutMs);
                    IBinder binder = null;
                    boolean connectFailed = false;
                    while (true) {
                        long seenSeq;
                        synchronized (guardConn.lock) {
                            if (guardConn.binder != null) {
                                binder = guardConn.binder;
                                break;
                            }
                            if (guardConn.disconnected) {
                                rpcStatus = isRunning() ? GuardRpcStatus.FAILED : GuardRpcStatus.SHIZUKU_UNAVAILABLE;
                                connectFailed = true;
                                break;
                            }
                            seenSeq = guardConn.wakeSeq;
                        }
                        long remaining = connectDeadline - SystemClock.elapsedRealtime();
                        if (remaining <= 0L) {
                            rpcStatus = GuardRpcStatus.FAILED;
                            connectFailed = true;
                            break;
                        }
                        long waitMs = Math.min(100L, remaining);
                        synchronized (guardConn.lock) {
                            if (guardConn.binder != null) {
                                binder = guardConn.binder;
                                break;
                            }
                            if (guardConn.disconnected) {
                                rpcStatus = isRunning() ? GuardRpcStatus.FAILED : GuardRpcStatus.SHIZUKU_UNAVAILABLE;
                                connectFailed = true;
                                break;
                            }
                            if (guardConn.wakeSeq != seenSeq) continue;
                            guardConn.lock.wait(waitMs);
                        }
                    }
                    if (!connectFailed && binder != null && binder.pingBinder()) {
                        connectedBinder = binder;
                        connectedBinder.linkToDeath(deathRecipient, 0);
                        deathLinked = true;
                        ISettingsService helper = ISettingsService.Stub.asInterface(connectedBinder);
                        int result = helper.ensureGmsUnrestricted();
                        rpcStatus = result == GmsFreezeGuard.HELPER_RESULT_APPLIED
                                ? GuardRpcStatus.APPLIED
                                : GuardRpcStatus.ALREADY_PRESENT;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                rpcStatus = GuardRpcStatus.FAILED;
            } catch (RemoteException | RuntimeException e) {
                android.util.Log.w("FCMGuardMillet", "One-time GMS unrestricted-list RPC failed", e);
                rpcStatus = GuardRpcStatus.FAILED;
            } finally {
                guardConn.cancelled.set(true);
                guardConn.wake();
                ACTIVE_GUARD_CONN.compareAndSet(guardConn, null);
                final AtomicBoolean unbindFailed = new AtomicBoolean(false);
                boolean unbindDispatched = runOnMainSyncUninterruptibly(() -> {
                    if (guardConn.bindAttempted.getAndSet(false)) {
                        try {
                            Shizuku.unbindUserService(localGuardArgs, guardConn, true);
                        } catch (RuntimeException e) {
                            unbindFailed.set(true);
                            android.util.Log.w("FCMGuardMillet", "Failed to remove guard helper", e);
                        }
                        // Also detach local ServiceConnection entry in Shizuku SDK 13.1.5 so failed
                        // binds that never received a binder do not leak local callback entries.
                        try {
                            Shizuku.unbindUserService(localGuardArgs, guardConn, false);
                        } catch (RuntimeException ignored) { }
                    }
                });
                if (!unbindDispatched) {
                    unbindFailed.set(true);
                    android.util.Log.w("FCMGuardMillet", "Main-thread unbind dispatch timed out for guard helper");
                }
                boolean helperExited = !deathLinked;
                if (deathLinked) {
                    boolean interrupted = false;
                    long exitDeadline = SystemClock.elapsedRealtime() + HELPER_EXIT_WAIT_MS;
                    while (true) {
                        long rem = exitDeadline - SystemClock.elapsedRealtime();
                        if (rem <= 0L) break;
                        try {
                            if (helperDied.await(rem, TimeUnit.MILLISECONDS)) {
                                helperExited = true;
                                break;
                            }
                        } catch (InterruptedException e) {
                            interrupted = true;
                        }
                    }
                    if (interrupted) Thread.currentThread().interrupt();
                    try {
                        connectedBinder.unlinkToDeath(deathRecipient, 0);
                    } catch (RuntimeException ignored) { }
                    if (!helperExited) {
                        android.util.Log.w("FCMGuardMillet", "Guard helper did not exit before timeout");
                    }
                }
                cleanupIncomplete = unbindFailed.get() || !helperExited;
            }
            return new GuardRpcResult(rpcStatus, cleanupIncomplete);
        }
    }

    private static boolean runOnMainSync(Runnable task) {
        CountDownLatch done = new CountDownLatch(1);
        MAIN.post(() -> {
            try {
                task.run();
            } finally {
                done.countDown();
            }
        });
        try {
            return done.await(MAIN_DISPATCH_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static boolean runOnMainSyncUninterruptibly(Runnable task) {
        CountDownLatch done = new CountDownLatch(1);
        MAIN.post(() -> {
            try {
                task.run();
            } finally {
                done.countDown();
            }
        });
        boolean interrupted = false;
        boolean completed = false;
        long deadline = SystemClock.elapsedRealtime() + MAIN_DISPATCH_TIMEOUT_MS;
        while (true) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) break;
            try {
                if (done.await(remaining, TimeUnit.MILLISECONDS)) {
                    completed = true;
                    break;
                }
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        return completed;
    }

    public static void addListener(Runnable listener) { LISTENERS.add(listener); }
    private static void changed() { for (Runnable listener : LISTENERS) listener.run(); }

    private static void cancelBindTimeout() {
        if (bindTimeoutRunnable != null) {
            MAIN.removeCallbacks(bindTimeoutRunnable);
            bindTimeoutRunnable = null;
        }
    }

    private static void cancelTimers() {
        cancelBindTimeout();
        if (sessionTimeoutRunnable != null) {
            MAIN.removeCallbacks(sessionTimeoutRunnable);
            sessionTimeoutRunnable = null;
        }
    }

    static void onBinderReceived() {
        binderEventGeneration++;
        binderAlive = true;
        automaticRebindUsed = false;
        long sid = activeSessionId;
        if (sid != 0L) connect(sid);
        changed();
    }

    static void onBinderDead() {
        binderEventGeneration++;
        binderAlive = false;
        if (activeGuardPermissionRequestId != 0L) {
            completeGuardPermissionRequest(activeGuardPermissionRequestId, PackageManager.PERMISSION_DENIED);
        }
        long sid = activeSessionId;
        if (sid != 0L && grantInFlightSessionId == 0L) {
            endGrantSession(sid);
        } else {
            disconnected();
        }
    }

    private static void disconnected() {
        service = null;
        serviceSessionId = 0L;
        binding = false;
        requestingPermission = false;
        permissionSessionId = 0L;
        activePermissionRequestCode = 0;
        cancelBindTimeout();
        changed();
    }

    private static void helperDisconnected(long expectedSessionId, IBinder expectedBinder) {
        if (expectedSessionId != activeSessionId) return;
        ISettingsService current = service;
        // Death callbacks from a superseded helper must not clear a newer binding.
        if (current == null || current.asBinder() != expectedBinder) return;
        disconnected();
        if (activeSessionId == expectedSessionId && !automaticRebindUsed && isAuthorized()) {
            automaticRebindUsed = true;
            connect(expectedSessionId);
        }
    }

    public static boolean isRunning() {
        Boolean override = runningOverrideForTest;
        if (override != null) return override;
        try { return Shizuku.pingBinder(); } catch (RuntimeException e) { return false; }
    }

    static boolean isBinderAlive() {
        Boolean override = runningOverrideForTest;
        if (override != null) return override;
        return binderAlive;
    }

    static void notifyChangedForTest() {
        changed();
    }

    static boolean isInstalled(Context context) {
        Boolean override = installedOverrideForTest;
        if (override != null) return override;
        return isPackageInstalled(context, MANAGER_PACKAGE);
    }

    static boolean isPackageInstalled(Context context, String packageName) {
        if (context == null || packageName == null || packageName.isEmpty()) return false;
        try {
            PackageManager pm = context.getPackageManager();
            if (pm == null) return false;
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0));
            return true;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return false;
        }
    }

    public static boolean isAuthorized() {
        if (!isRunning()) return false;
        Boolean override = authorizedOverrideForTest;
        if (override != null) return override;
        try {
            return !Shizuku.isPreV11()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException e) { return false; }
    }

    public static boolean isReady() {
        return isReady(activeSessionId);
    }

    static boolean isReady(long sessionId) {
        ISettingsService current = service;
        return sessionId != 0L && sessionId == activeSessionId && sessionId == serviceSessionId
                && isAuthorized() && current != null && current.asBinder().pingBinder();
    }

    static ISettingsService serviceForSession(long sessionId) {
        return isReady(sessionId) ? service : null;
    }

    static boolean isGrantSessionActive() { return activeSessionId != 0L; }

    static boolean isGrantSessionActive(long sessionId) {
        return sessionId != 0L && sessionId == activeSessionId;
    }

    static boolean isGrantInFlight() { return grantInFlightSessionId != 0L; }

    static void markGrantInFlight(long sessionId) {
        if (sessionId != 0L && sessionId == activeSessionId) grantInFlightSessionId = sessionId;
    }

    static boolean isConnecting() { return binding; }

    static boolean isRequestingPermission() { return requestingPermission; }

    static void clearStalePermissionRequest() {
        if (!requestingPermission) return;
        requestingPermission = false;
        permissionSessionId = 0L;
        activePermissionRequestCode = 0;
        long sid = activeSessionId;
        if (sid != 0L) {
            if (isAuthorized()) {
                connect(sid);
                changed();
            } else {
                endGrantSession(sid);
            }
            return;
        }
        changed();
    }

    static long beginGrantSession() {
        SessionConnection previousConnection = activeConnection;
        cancelTimers();
        if (args != null && previousConnection != null && grantInFlightSessionId == 0L) {
            try { Shizuku.unbindUserService(args, previousConnection, false); } catch (RuntimeException ignored) { }
        }
        long id = ++nextSessionId;
        if (id == 0L) id = ++nextSessionId;
        activeSessionId = id;
        activeConnection = new SessionConnection(id);
        service = null;
        serviceSessionId = 0L;
        binding = false;
        requestingPermission = false;
        activePermissionRequestCode = 0;
        permissionSessionId = 0L;
        automaticRebindUsed = false;
        final long timeoutSessionId = id;
        sessionTimeoutRunnable = () -> {
            if (activeSessionId == timeoutSessionId && grantInFlightSessionId == 0L) {
                endGrantSession(timeoutSessionId);
            }
        };
        MAIN.postDelayed(sessionTimeoutRunnable, SESSION_TIMEOUT_MS);
        return id;
    }

    public static void connect() {
        connect(activeSessionId);
    }

    static void connect(long sessionId) {
        if (sessionId == 0L || sessionId != activeSessionId || activeConnection == null) return;
        if (app == null || DirectGmsAccess.isReady(app) || !isAuthorized() || isReady(sessionId) || binding) return;
        cancelBindTimeout();
        binding = true;
        final SessionConnection conn = activeConnection;
        try {
            Shizuku.bindUserService(args, conn);
            bindTimeoutRunnable = () -> {
                if (activeSessionId == sessionId && binding) {
                    binding = false;
                    if (!isReady(sessionId) && grantInFlightSessionId == 0L) {
                        endGrantSession(sessionId);
                    } else {
                        changed();
                    }
                }
            };
            MAIN.postDelayed(bindTimeoutRunnable, BIND_TIMEOUT_MS);
        } catch (RuntimeException e) {
            binding = false;
            endGrantSession(sessionId);
        }
    }

    public static void requestPermission() {
        requestPermission(activeSessionId);
    }

    static void requestPermission(long sessionId) {
        if (sessionId == 0L || sessionId != activeSessionId) return;
        automaticRebindUsed = false;
        if (isAuthorized()) {
            requestingPermission = false;
            permissionSessionId = 0L;
            activePermissionRequestCode = 0;
            connect(sessionId);
            return;
        }
        if (isRunning()) {
            int code = 1000 + (int) Math.floorMod(sessionId, 10000L);
            activePermissionRequestCode = code;
            permissionSessionId = sessionId;
            requestingPermission = true;
            try {
                Shizuku.requestPermission(code);
                changed();
            } catch (RuntimeException e) {
                requestingPermission = false;
                permissionSessionId = 0L;
                activePermissionRequestCode = 0;
                endGrantSession(sessionId);
            }
        }
    }

    static void endGrantSession() {
        long current = activeSessionId;
        if (current != 0L) endGrantSession(current);
    }

    static void endGrantSession(long sessionId) {
        if (sessionId == 0L || sessionId != activeSessionId) return;
        SessionConnection conn = activeConnection;
        activeSessionId = 0L;
        activeConnection = null;
        if (grantInFlightSessionId == sessionId) grantInFlightSessionId = 0L;
        cancelTimers();
        if (args != null && conn != null) {
            try { Shizuku.unbindUserService(args, conn, true); } catch (RuntimeException ignored) { }
        }
        disconnected();
    }

    static void grantDiagnosticAccess(long sessionId, ISettingsService targetService) throws RemoteException {
        if (sessionId == 0L || targetService == null || !isAuthorized() || !targetService.asBinder().pingBinder()) {
            throw new IllegalStateException("Shizuku unavailable");
        }
        targetService.grantDiagnosticAccess();
    }
}

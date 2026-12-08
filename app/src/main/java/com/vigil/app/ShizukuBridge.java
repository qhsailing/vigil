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
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import rikka.shizuku.Shizuku;

/** Coordinates temporary, short-lived Shizuku helper sessions for one-time diagnostic grants and optional GMS freeze guard. */
public final class ShizukuBridge {
    static final String MANAGER_PACKAGE = "moe.shizuku.privileged.api";
    private static final int GUARD_PERMISSION_REQUEST_BASE = 20000;
    private static final long SESSION_TIMEOUT_MS = 120_000L;
    private static final long BIND_TIMEOUT_MS = 10_000L;
    private static final long GRANT_IN_FLIGHT_WAIT_MS = 3_000L;
    private static final long MAIN_DISPATCH_TIMEOUT_MS = 2_000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArraySet<Runnable> LISTENERS = new CopyOnWriteArraySet<>();
    private static final Object BINDER_WAIT_LOCK = new Object();
    private static final Object GUARD_RPC_LOCK = new Object();
    private static long binderWakeupSeq;
    private static long nextSessionId;
    private static volatile long activeSessionId;
    private static volatile ISettingsService service;
    private static volatile long serviceSessionId;
    private static volatile long grantInFlightSessionId;
    private static SessionConnection activeConnection;
    private static Shizuku.UserServiceArgs args;
    private static Shizuku.UserServiceArgs guardArgs;
    private static Context app;
    private static boolean binding;
    private static boolean requestingPermission;
    private static int activePermissionRequestCode;
    private static long permissionSessionId;
    private static boolean requestingGuardPermission;
    private static int activeGuardPermissionRequestCode;
    private static long nextGuardPermissionGeneration;
    private static IntConsumer guardPermissionCallback;
    private static final AtomicReference<GuardServiceConnection> ACTIVE_GUARD_CONN = new AtomicReference<>();
    private static boolean initialized;
    private static boolean automaticRebindUsed;
    private static long binderEventGeneration;
    private static volatile boolean binderAlive;
    private static Runnable bindTimeoutRunnable;
    private static Runnable sessionTimeoutRunnable;

    enum GuardRpcStatus {
        ALREADY_PRESENT,
        APPLIED,
        CANCELLED,
        SHIZUKU_UNAVAILABLE,
        SHIZUKU_UNAUTHORIZED,
        FAILED
    }

    interface WriteGate {
        boolean tryEnter();
        void exit();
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
        // Dedicated Shizuku service tag + suffix isolates guard bind/unbind completely from one-time grants.
        guardArgs = new Shizuku.UserServiceArgs(new ComponentName(context, SettingsUserService.class))
                .tag("gms_guard").daemon(false).processNameSuffix("settings_guard").debuggable(false)
                .version(BuildConfig.VERSION_CODE);
        Shizuku.addBinderReceivedListenerSticky(() -> {
            signalGuardWakeup();
            MAIN.post(ShizukuBridge::onBinderReceived);
        });
        Shizuku.addBinderDeadListener(() -> {
            signalGuardWakeup();
            MAIN.post(ShizukuBridge::onBinderDead);
        });
        final long expectedGeneration = binderEventGeneration;
        Thread probe = new Thread(() -> {
            boolean alive = isRunning();
            if (alive) {
                signalGuardWakeup();
            }
            MAIN.post(() -> {
                if (binderEventGeneration == expectedGeneration && alive && !binderAlive) {
                    onBinderReceived();
                }
            });
        }, "shizuku-binder-probe");
        probe.setDaemon(true);
        probe.start();
        Shizuku.addRequestPermissionResultListener((requestCode, grantResult) -> MAIN.post(() -> {
            if (requestingGuardPermission && requestCode == activeGuardPermissionRequestCode) {
                requestingGuardPermission = false;
                activeGuardPermissionRequestCode = 0;
                IntConsumer callback = guardPermissionCallback;
                guardPermissionCallback = null;
                if (callback != null) {
                    callback.accept(grantResult);
                }
                if (grantResult == PackageManager.PERMISSION_GRANTED && app != null) {
                    GmsFreezeGuard.onShizukuBinderReceived(app);
                }
                changed();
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

    static void signalGuardWakeup() {
        synchronized (BINDER_WAIT_LOCK) {
            binderWakeupSeq++;
            BINDER_WAIT_LOCK.notifyAll();
        }
        GuardServiceConnection conn = ACTIVE_GUARD_CONN.get();
        if (conn != null) {
            conn.wake();
        }
    }

    static boolean awaitBinderReady(long timeoutMs, BooleanSupplier stillActive) {
        if (stillActive != null && !stillActive.getAsBoolean()) return false;
        if (isRunning()) return true;
        if (timeoutMs <= 0L) return false;
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        while (true) {
            long seenSeq;
            synchronized (BINDER_WAIT_LOCK) {
                seenSeq = binderWakeupSeq;
            }
            if (stillActive != null && !stillActive.getAsBoolean()) return false;
            if (isRunning()) return true;
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) return false;
            long waitMs = Math.min(100L, remaining);
            synchronized (BINDER_WAIT_LOCK) {
                if (binderWakeupSeq != seenSeq) continue;
                try {
                    BINDER_WAIT_LOCK.wait(waitMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
    }

    static boolean isRequestingGuardPermission() {
        return requestingGuardPermission;
    }

    static boolean requestGuardPermission(IntConsumer callback) {
        if (isAuthorized()) {
            if (callback != null) callback.accept(PackageManager.PERMISSION_GRANTED);
            return true;
        }
        if (requestingGuardPermission) {
            guardPermissionCallback = callback;
            return true;
        }
        try {
            if (!isRunning() || Shizuku.isPreV11()) return false;
            long gen = ++nextGuardPermissionGeneration;
            int code = GUARD_PERMISSION_REQUEST_BASE + (int) Math.floorMod(gen, 10000L);
            activeGuardPermissionRequestCode = code;
            guardPermissionCallback = callback;
            requestingGuardPermission = true;
            Shizuku.requestPermission(code);
            changed();
            return true;
        } catch (RuntimeException e) {
            requestingGuardPermission = false;
            activeGuardPermissionRequestCode = 0;
            guardPermissionCallback = null;
            changed();
            return false;
        }
    }

    static void clearStaleGuardPermissionRequest() {
        if (!requestingGuardPermission) return;
        requestingGuardPermission = false;
        activeGuardPermissionRequestCode = 0;
        IntConsumer callback = guardPermissionCallback;
        guardPermissionCallback = null;
        if (callback != null) {
            callback.accept(isAuthorized()
                    ? PackageManager.PERMISSION_GRANTED
                    : PackageManager.PERMISSION_DENIED);
        }
        changed();
    }

    /**
     * Runs a short-lived, tagged Shizuku helper call to ensure GMS is present in
     * {@code MILLET_NO_RESTRICT_APP}, checking {@code stillActive} before every privileged step,
     * crossing {@code writeGate} atomically right before the remote call, and unbinding
     * synchronously under {@code GUARD_RPC_LOCK} so {@code :settings_guard} exits cleanly.
     */
    static GuardRpcStatus runEnsureGmsUnrestricted(
            long binderWaitTimeoutMs,
            long bindTimeoutMs,
            BooleanSupplier stillActive,
            WriteGate writeGate) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Guard Shizuku RPC must run on a background thread");
        }
        synchronized (GUARD_RPC_LOCK) {
            if (stillActive != null && !stillActive.getAsBoolean()) {
                return GuardRpcStatus.CANCELLED;
            }
            if (isGrantInFlight()) {
                long grantWaitDeadline = SystemClock.elapsedRealtime() + GRANT_IN_FLIGHT_WAIT_MS;
                while (isGrantInFlight() && SystemClock.elapsedRealtime() < grantWaitDeadline) {
                    if (stillActive != null && !stillActive.getAsBoolean()) {
                        return GuardRpcStatus.CANCELLED;
                    }
                    try {
                        Thread.sleep(100L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return GuardRpcStatus.CANCELLED;
                    }
                }
            }
            if (!awaitBinderReady(binderWaitTimeoutMs, stillActive)) {
                return (stillActive != null && !stillActive.getAsBoolean())
                        ? GuardRpcStatus.CANCELLED
                        : GuardRpcStatus.SHIZUKU_UNAVAILABLE;
            }
            if (stillActive != null && !stillActive.getAsBoolean()) {
                return GuardRpcStatus.CANCELLED;
            }
            if (!isAuthorized()) {
                return GuardRpcStatus.SHIZUKU_UNAUTHORIZED;
            }
            final Shizuku.UserServiceArgs localGuardArgs = guardArgs;
            if (localGuardArgs == null) {
                return GuardRpcStatus.FAILED;
            }
            final GuardServiceConnection guardConn = new GuardServiceConnection();
            ACTIVE_GUARD_CONN.set(guardConn);
            try {
                final AtomicBoolean bindDispatched = new AtomicBoolean(false);
                boolean postedCompleted = runOnMainSync(() -> {
                    if (guardConn.cancelled.get()
                            || (stillActive != null && !stillActive.getAsBoolean())) {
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
                    return (stillActive != null && !stillActive.getAsBoolean())
                            ? GuardRpcStatus.CANCELLED
                            : GuardRpcStatus.FAILED;
                }
                long connectDeadline = SystemClock.elapsedRealtime() + Math.max(500L, bindTimeoutMs);
                IBinder binder = null;
                while (true) {
                    long seenSeq;
                    synchronized (guardConn.lock) {
                        if (guardConn.binder != null) {
                            binder = guardConn.binder;
                            break;
                        }
                        if (guardConn.disconnected) {
                            return GuardRpcStatus.FAILED;
                        }
                        seenSeq = guardConn.wakeSeq;
                    }
                    if (stillActive != null && !stillActive.getAsBoolean()) {
                        return GuardRpcStatus.CANCELLED;
                    }
                    long remaining = connectDeadline - SystemClock.elapsedRealtime();
                    if (remaining <= 0L) {
                        return GuardRpcStatus.FAILED;
                    }
                    long waitMs = Math.min(100L, remaining);
                    synchronized (guardConn.lock) {
                        if (guardConn.binder != null) {
                            binder = guardConn.binder;
                            break;
                        }
                        if (guardConn.disconnected) {
                            return GuardRpcStatus.FAILED;
                        }
                        if (guardConn.wakeSeq != seenSeq) continue;
                        guardConn.lock.wait(waitMs);
                    }
                }
                if (binder == null || !binder.pingBinder()) {
                    return (stillActive != null && !stillActive.getAsBoolean())
                            ? GuardRpcStatus.CANCELLED
                            : GuardRpcStatus.FAILED;
                }
                ISettingsService helper = ISettingsService.Stub.asInterface(binder);
                if (writeGate != null && !writeGate.tryEnter()) {
                    return GuardRpcStatus.CANCELLED;
                }
                try {
                    if (writeGate == null && stillActive != null && !stillActive.getAsBoolean()) {
                        return GuardRpcStatus.CANCELLED;
                    }
                    int result = helper.ensureGmsUnrestricted();
                    return result == GmsFreezeGuard.HELPER_RESULT_APPLIED
                            ? GuardRpcStatus.APPLIED
                            : GuardRpcStatus.ALREADY_PRESENT;
                } finally {
                    if (writeGate != null) {
                        writeGate.exit();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return GuardRpcStatus.CANCELLED;
            } catch (RemoteException | RuntimeException e) {
                android.util.Log.w("FCMGuardMillet", "GMS freeze-guard RPC failed", e);
                return GuardRpcStatus.FAILED;
            } finally {
                guardConn.cancelled.set(true);
                guardConn.wake();
                ACTIVE_GUARD_CONN.compareAndSet(guardConn, null);
                runOnMainSyncUninterruptibly(() -> {
                    if (guardConn.bindAttempted.getAndSet(false)) {
                        try {
                            Shizuku.unbindUserService(localGuardArgs, guardConn, true);
                        } catch (RuntimeException ignored) { }
                    }
                });
            }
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

    private static void runOnMainSyncUninterruptibly(Runnable task) {
        CountDownLatch done = new CountDownLatch(1);
        MAIN.post(() -> {
            try {
                task.run();
            } finally {
                done.countDown();
            }
        });
        boolean interrupted = false;
        long deadline = SystemClock.elapsedRealtime() + MAIN_DISPATCH_TIMEOUT_MS;
        while (true) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) break;
            try {
                if (done.await(remaining, TimeUnit.MILLISECONDS)) break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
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
        if (app != null) {
            GmsFreezeGuard.onShizukuBinderReceived(app);
        }
        changed();
    }

    static void onBinderDead() {
        binderEventGeneration++;
        binderAlive = false;
        if (requestingGuardPermission) {
            requestingGuardPermission = false;
            activeGuardPermissionRequestCode = 0;
            guardPermissionCallback = null;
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
        try { return Shizuku.pingBinder(); } catch (RuntimeException e) { return false; }
    }

    static boolean isBinderAlive() {
        return binderAlive;
    }

    static boolean isInstalled(Context context) {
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
        try {
            return isRunning() && !Shizuku.isPreV11()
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

package com.vigil.app;

import android.content.Context;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Shizuku helper; its fixed GMS reader also supports explicit app-UID diagnostic grants. */
public final class SettingsUserService extends ISettingsService.Stub {
    public SettingsUserService(Context context) { }
    public SettingsUserService() { }

    // Transactions 0/2/3 remain implemented to preserve the fixed ISettingsService Binder ABI verified by ShellSettingsProbe.
    @Override public synchronized String gcmConnectionState(int userId) {
        return queryGcmState(userId).name();
    }

    static EnhancedStatus.Result queryGcmState(int userId) {
        return queryGcmDetailed(userId).result();
    }

    static GmsConnectionState.QueryResult queryGcmDetailed(int userId) {
        validate(userId);
        try {
            return GmsConnectionState.parseDetailed(runBounded(262144, "/system/bin/dumpsys", "-t", "3", "activity",
                    "--user", Integer.toString(userId), "service", "com.google.android.gms/.gcm.GcmService"), userId);
        } catch (CommandFailure e) {
            return new GmsConnectionState.QueryResult(e.result, GmsConnectionState.Stability.NONE);
        } catch (RuntimeException e) {
            return new GmsConnectionState.QueryResult(EnhancedStatus.Result.READ_FAILED, GmsConnectionState.Stability.NONE);
        }
    }

    @Override public int runtimeBitness() { return android.os.Process.is64Bit() ? 64 : 32; }

    private static int verifyOwnCallerUserId() {
        int identity = android.os.Process.myUid();
        if (identity != 0 && identity != android.os.Process.SHELL_UID)
            throw new SecurityException("Privileged helper required");
        int caller = android.os.Binder.getCallingUid();
        int userId = DiagnosticGrantTarget.userForUid(caller);
        String user = Integer.toString(userId);
        DiagnosticGrantTarget.requireOwnPackage(run("/system/bin/cmd", "package", "list", "packages", "-U",
                "--user", user, "--uid", Integer.toString(caller)), caller);
        return userId;
    }

    @Override public synchronized void grantDiagnosticAccess() {
        String user = Integer.toString(verifyOwnCallerUserId());
        // The package, permissions and operations are constants; no caller-provided command is run.
        run(DiagnosticGrantTarget.grantPermissionCommand(user, DirectGmsAccess.DUMP));
        run(DiagnosticGrantTarget.grantPermissionCommand(user, DirectGmsAccess.USAGE));
        // Intentionally allow ACCESS_RESTRICTED_SETTINGS before GET_USAGE_STATS so
        // OEM permission sync (e.g. HyperOS) does not later downgrade GET_USAGE_STATS to ignore.
        try {
            run(DiagnosticGrantTarget.restrictedSettingsCommand(user));
        } catch (CommandFailure e) {
            // Best-effort: catch only CommandFailure (let thread interruption propagate) and
            // log the failure category without blocking core diagnostic grants.
            android.util.Log.w("FCMGuardGrant",
                    "Best-effort ACCESS_RESTRICTED_SETTINGS allow failed: " + e.result);
        }
        run(DiagnosticGrantTarget.usageStatsCommand(user));
    }

    @Override public synchronized int ensureGmsUnrestricted() {
        int userId = verifyOwnCallerUserId();
        return ensureGmsUnrestrictedForUser(userId);
    }

    static int ensureGmsUnrestrictedForShell(int userId) {
        int identity = android.os.Process.myUid();
        if (identity != 0 && identity != android.os.Process.SHELL_UID) {
            throw new SecurityException("Privileged helper required");
        }
        return ensureGmsUnrestrictedForUser(userId);
    }

    private static int ensureGmsUnrestrictedForUser(int userId) {
        validate(userId);
        return GmsGuardAdbHelper.ensureUnrestricted(userId, new GmsGuardAdbHelper.WhitelistStore() {
            @Override public String readRaw(int uid) {
                return readWhitelistRaw(uid);
            }

            @Override public void writeRaw(int uid, String value) {
                run("/system/bin/settings", "--user", Integer.toString(uid),
                        "put", "system", SettingsGuard.KEY, value);
            }
        });
    }

    private static String readWhitelistRaw(int userId) {
        validate(userId);
        String output = run("/system/bin/settings", "--user", Integer.toString(userId),
                "get", "system", SettingsGuard.KEY);
        if (output.isEmpty()) {
            throw new IllegalStateException("Empty settings output");
        }
        // Strip only the single trailing '\n' appended by Android's `settings get` println so any
        // stored '\r' or other control character remains visible to PackageList validation.
        if (output.endsWith("\n")) {
            output = output.substring(0, output.length() - 1);
        }
        return "null".equals(output) ? null : output;
    }

    private static void validate(int userId) {
        GmsGuardAdbHelper.validateUserId(userId);
    }
    @Override public synchronized String readWhitelist(int userId) {
        validate(userId);
        String value = run("/system/bin/settings", "--user", Integer.toString(userId),
                "get", "system", SettingsGuard.KEY).trim();
        return "null".equals(value) ? null : value;
    }
    private static final class CommandFailure extends IllegalStateException {
        final EnhancedStatus.Result result;
        CommandFailure(EnhancedStatus.Result result) { super(result.name()); this.result = result; }
    }

    private static String run(String... command) {
        return runBounded(65536, command);
    }
    private static String runBounded(int limit, String... command) {
        java.lang.Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            final InputStream input = process.getInputStream();
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            CountDownLatch drained = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicBoolean truncated = new java.util.concurrent.atomic.AtomicBoolean();
            java.util.concurrent.atomic.AtomicBoolean readFailed = new java.util.concurrent.atomic.AtomicBoolean();
            Thread reader = new Thread(() -> {
                try (InputStream stream = input) {
                    byte[] buffer = new byte[1024];
                    int count;
                    while ((count = stream.read(buffer)) != -1) {
                        if (output.size() + count > limit) { truncated.set(true); break; }
                        output.write(buffer, 0, count);
                    }
                } catch (java.io.IOException ignored) {
                    readFailed.set(true);
                } finally {
                    drained.countDown();
                }
            }, "settings-output");
            reader.setDaemon(true);
            reader.start();
            long deadline = SystemClock.elapsedRealtime() + 4000L;
            while (true) {
                try {
                    int exit = process.exitValue();
                    if (!drained.await(1, TimeUnit.SECONDS)) throw new CommandFailure(EnhancedStatus.Result.TIMEOUT);
                    String result = new String(output.toByteArray(), StandardCharsets.UTF_8);
                    if (truncated.get() || readFailed.get()) throw new CommandFailure(EnhancedStatus.Result.READ_FAILED);
                    if (exit != 0) {
                        EnhancedStatus.Result reason = CommandOutput.failure(result);
                        throw new CommandFailure(reason == null ? EnhancedStatus.Result.READ_FAILED : reason);
                    }
                    return result;
                } catch (IllegalThreadStateException running) {
                    if (SystemClock.elapsedRealtime() >= deadline) throw new CommandFailure(EnhancedStatus.Result.TIMEOUT);
                    Thread.sleep(20);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Settings operation interrupted", e);
        } catch (java.io.IOException e) {
            throw new CommandFailure(EnhancedStatus.Result.COMMAND_UNSUPPORTED);
        } finally {
            if (process != null) process.destroy();
        }
    }

    @Override public synchronized void destroy() {
        System.exit(0);
    }
}

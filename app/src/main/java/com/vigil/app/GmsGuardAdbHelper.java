package com.vigil.app;

import java.io.PrintStream;

/**
 * Explicit one-time ADB helper invoked via {@code app_process} from Settings -> Add via ADB.
 * Accepts only a target user ID and shares the exact read-check-append-verify routine with
 * {@link SettingsUserService#ensureGmsUnrestricted()}.
 */
public final class GmsGuardAdbHelper {
    static final String HELPER_CLASS = "com.vigil.app.GmsGuardAdbHelper";
    static final String SUCCESS_PREFIX = "VIGIL_GMS_GUARD_OK";
    static final int SHELL_UID = 2000;
    static final int MAX_USER_ID = 21474;

    interface WhitelistStore {
        String readRaw(int userId);
        void writeRaw(int userId, String value);
    }

    interface Runner {
        int ensureForUser(int userId);
    }

    private GmsGuardAdbHelper() { }

    public static void main(String[] args) {
        int code = execute(
                android.os.Process.myUid(),
                args,
                SettingsUserService::ensureGmsUnrestrictedForShell,
                System.out,
                System.err);
        System.out.flush();
        System.err.flush();
        System.exit(code);
    }

    static int execute(int uid, String[] args, Runner runner, PrintStream out, PrintStream err) {
        if (uid != 0 && uid != SHELL_UID) {
            err.println("VIGIL_GMS_GUARD_ERROR: shell or root UID required (got " + uid + ")");
            return 1;
        }
        int userId;
        try {
            userId = parseUserId(args);
        } catch (IllegalArgumentException e) {
            err.println("VIGIL_GMS_GUARD_ERROR: " + e.getMessage());
            return 1;
        }
        try {
            int result = runner.ensureForUser(userId);
            if (result == GmsFreezeGuard.HELPER_RESULT_ALREADY_PRESENT) {
                out.println(SUCCESS_PREFIX + ": " + SystemPushPolicy.GMS_PACKAGE
                        + " is already in " + SettingsGuard.KEY);
                return 0;
            }
            if (result == GmsFreezeGuard.HELPER_RESULT_APPLIED) {
                out.println(SUCCESS_PREFIX + ": added " + SystemPushPolicy.GMS_PACKAGE
                        + " to " + SettingsGuard.KEY);
                return 0;
            }
            err.println("VIGIL_GMS_GUARD_ERROR: unexpected result " + result);
            return 1;
        } catch (RuntimeException e) {
            err.println("VIGIL_GMS_GUARD_ERROR: " + e.getMessage());
            return 1;
        }
    }

    /**
     * Best-effort append of {@code com.google.android.gms} to {@code MILLET_NO_RESTRICT_APP}.
     * Re-reading before writing shrinks the race window, though Android {@code Settings.System}
     * exposes no atomic CAS/append API so a system write occurring strictly between the pre-write
     * re-read and {@code settings put} cannot be detected atomically.
     */
    static int ensureUnrestricted(int userId, WhitelistStore store) {
        validateUserId(userId);
        String initial = store.readRaw(userId);
        if (initial == null) {
            throw new IllegalStateException("Whitelist key is absent on this ROM");
        }
        PackageList.AppendResult next = PackageList.appendIfAbsent(initial, SystemPushPolicy.GMS_PACKAGE);
        if (!next.changed()) {
            return GmsFreezeGuard.HELPER_RESULT_ALREADY_PRESENT;
        }
        // Re-read immediately before writing and abort if another process modified the list
        // between reads, shrinking the non-atomic read-modify-write window on Settings.System.
        String beforeWrite = store.readRaw(userId);
        if (!initial.equals(beforeWrite)) {
            throw new IllegalStateException("Whitelist changed concurrently before write");
        }
        store.writeRaw(userId, next.value());
        String verified = store.readRaw(userId);
        if (verified == null
                || !PackageList.containsPackage(verified, SystemPushPolicy.GMS_PACKAGE)
                || !PackageList.parse(verified).containsAll(PackageList.parse(initial))) {
            throw new IllegalStateException("Whitelist update verification failed");
        }
        return GmsFreezeGuard.HELPER_RESULT_APPLIED;
    }

    static int parseUserId(String[] args) {
        if (args == null || args.length != 1 || args[0] == null || !args[0].matches("[0-9]{1,5}")) {
            throw new IllegalArgumentException("Expected a single non-negative user ID");
        }
        int userId = Integer.parseInt(args[0]);
        validateUserId(userId);
        return userId;
    }

    static void validateUserId(int userId) {
        if (userId < 0 || userId > MAX_USER_ID) {
            throw new IllegalArgumentException("Invalid user");
        }
    }
}

package com.vigil.app;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Process;

/** Explicit diagnostic grants are checked under this application's own identity. */
final class DirectGmsAccess {
    static final String DUMP = "android.permission.DUMP";
    static final String USAGE = "android.permission.PACKAGE_USAGE_STATS";

    static boolean isReady(Context context) {
        if (context.checkSelfPermission(DUMP) != PackageManager.PERMISSION_GRANTED ||
                context.checkSelfPermission(USAGE) != PackageManager.PERMISSION_GRANTED) return false;
        try {
            AppOpsManager ops = context.getSystemService(AppOpsManager.class);
            if (ops == null) return false;
            int mode = ops.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT;
        } catch (RuntimeException denied) { return false; }
    }

    static boolean isRestrictedSettingsDenied(Context context) {
        try {
            AppOpsManager ops = context.getSystemService(AppOpsManager.class);
            if (ops == null) return false;
            int mode = ops.unsafeCheckOpNoThrow(
                    DiagnosticGrantTarget.RESTRICTED_SETTINGS_OPSTR,
                    Process.myUid(),
                    context.getPackageName());
            return DiagnosticGrantTarget.isRestrictedSettingsModeDenied(mode);
        } catch (RuntimeException unsupported) {
            return false;
        }
    }

    static EnhancedStatus.Result query() { return queryDetailed().result(); }
    static GmsConnectionState.QueryResult queryDetailed() {
        return SettingsUserService.queryGcmDetailed(Process.myUid() / 100000);
    }
    private DirectGmsAccess() { }
}

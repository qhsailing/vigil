package com.vigil.app;

import android.app.Application;

public final class GuardApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        ShizukuBridge.initialize(this);
        ShizukuBridge.addListener(PushRuntime::signal);
        // Usage-access revocation must retire direct evidence; readiness is also rechecked on every read.
        try {
            getSystemService(android.app.AppOpsManager.class).startWatchingMode(
                    android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, getPackageName(), (op, pkg) -> {
                        if (pkg == null || getPackageName().equals(pkg)) {
                            onUsageAccessModeChanged(this);
                        }
                    });
        } catch (RuntimeException ignored) { /* Resuming or expanding the tile still rechecks access. */ }
        GmsFreezeGuard.cleanupLegacyState(this);
        DiagnosticLogStore.cleanupStaleLogsIfPresentAsync(this);
        UpdateRuntime.initialize(this);
        AnalyticsRuntime.initialize(this);
    }

    static void onUsageAccessModeChanged(android.content.Context context) {
        PushRuntime.clearPrivilegedPolicySignals();
        android.content.Context app = context.getApplicationContext();
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> EnhancedRuntime.invalidate(app));
    }
}

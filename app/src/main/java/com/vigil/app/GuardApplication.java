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
                            PushRuntime.clearPrivilegedPolicySignals();
                            new android.os.Handler(getMainLooper()).post(() -> EnhancedRuntime.invalidate(this));
                        }
                    });
        } catch (RuntimeException ignored) { /* Resuming or expanding the tile still rechecks access. */ }
        GmsFreezeGuard.cleanupLegacyState(this);
    }
}

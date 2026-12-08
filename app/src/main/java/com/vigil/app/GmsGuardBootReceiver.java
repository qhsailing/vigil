package com.vigil.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Disabled by default in the manifest. Enabled only while the optional HyperOS GMS freeze guard
 * is turned on so the non-persistent {@code TriggerContentUri} job is re-registered after reboot
 * or app update without performing blocking IPC inside the broadcast queue.
 */
public final class GmsGuardBootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        if (!GmsFreezeGuard.isEnabled(context) || !GmsFreezeGuard.isHyperOsDevice()) {
            GmsFreezeGuard.setBootReceiverEnabled(context, false);
            GmsFreezeGuard.cancelAllJobs(context);
            return;
        }
        GmsFreezeGuard.ensureTriggerJobScheduled(context);
        if (!GmsFreezeGuard.isGmsListed(context)) {
            GmsFreezeGuard.scheduleImmediateBootCheckJob(context);
        }
    }
}

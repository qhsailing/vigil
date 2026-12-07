package com.vigil.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Diagnostic GMS checks are refreshed independently of the potentially slow network probe. */
final class EnhancedRuntime {
    private static final EnhancedStatus STATUS = new EnhancedStatus();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Set<Object> VISIBLE_SURFACES = new HashSet<>();
    private static Runnable periodicRefresh;
    private static boolean busy, explicitRefreshPending;

    // Activity and tile lifecycle callbacks share one refresh while either surface is visible.
    static void startRefreshing(Context context, Object surface) {
        Context app = context.getApplicationContext();
        boolean added = VISIBLE_SURFACES.add(surface);
        if (periodicRefresh != null) {
            if (added) {
                EnhancedStatus.Result current = snapshot(app).currentResult(android.os.SystemClock.elapsedRealtime());
                if (current == EnhancedStatus.Result.NOT_CHECKED || current == EnhancedStatus.Result.STALE) {
                    request(app);
                }
            }
            return;
        }
        periodicRefresh = new Runnable() {
            @Override public void run() {
                request(app);
                MAIN.postDelayed(this, 5000L);
            }
        };
        periodicRefresh.run();
    }

    static void stopRefreshing(Object surface) {
        if (VISIBLE_SURFACES.remove(surface) && VISIBLE_SURFACES.isEmpty()) {
            MAIN.removeCallbacks(periodicRefresh);
            periodicRefresh = null;
        }
    }

    static EnhancedStatus.Snapshot snapshot(Context context) {
        return STATUS.access(DirectGmsAccess.isReady(context)
                ? EnhancedStatus.Access.READY
                : EnhancedStatus.Access.NOT_GRANTED);
    }
    static void invalidate(Context context) {
        STATUS.invalidate();
        request(context);
    }
    private static void request(Context context) {
        request(context, false);
    }

    static synchronized void request(Context context, boolean explicit) {
        Context app = context.getApplicationContext();
        EnhancedStatus.Snapshot state = snapshot(app);
        if (busy && explicit && state.access == EnhancedStatus.Access.READY) explicitRefreshPending = true;
        EnhancedStatus.Ticket ticket = busy ? null : STATUS.begin();
        PushRuntime.signal();
        if (ticket == null) return;
        busy = true;
        WORKER.execute(() -> {
            GmsConnectionState.QueryResult result;
            try { result = DirectGmsAccess.queryDetailed(); }
            catch (Exception e) {
                result = new GmsConnectionState.QueryResult(
                        EnhancedStatus.Result.READ_FAILED, GmsConnectionState.Stability.NONE);
            }
            final GmsConnectionState.QueryResult measured = result;
            final long measuredElapsed = android.os.SystemClock.elapsedRealtime();
            final long measuredAt = System.currentTimeMillis();
            MAIN.post(() -> {
                snapshot(app); // Re-evaluate own diagnostic grant before accepting the reply.
                boolean accepted = STATUS.finish(ticket, measured.result(), measured.stability(), measuredAt, measuredElapsed);
                boolean again;
                synchronized (EnhancedRuntime.class) {
                    busy = false;
                    again = !accepted || explicitRefreshPending;
                    explicitRefreshPending = false;
                }
                PushRuntime.signal();
                if (again && snapshot(app).access == EnhancedStatus.Access.READY) request(app);
            });
        });
    }
}

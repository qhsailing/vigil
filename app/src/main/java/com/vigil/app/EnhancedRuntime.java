package com.vigil.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Diagnostic GMS checks are refreshed independently of the potentially slow network probe. */
final class EnhancedRuntime {
    record Completion(int sequence, EnhancedStatus.Access access, EnhancedStatus.Result result) {
        static final Completion INITIAL = new Completion(
                0, EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED);
    }

    interface QueryRunner {
        GmsConnectionState.QueryResult query();
    }

    private static final EnhancedStatus STATUS = new EnhancedStatus();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Set<Object> VISIBLE_SURFACES = new HashSet<>();
    private static Runnable periodicRefresh;
    private static boolean busy, explicitRefreshPending;
    private static int requestedSequence;
    private static int inFlightSequence;
    private static int explicitTargetSequence;
    private static volatile int validFromSequence;
    private static long testResetGeneration;
    private static long activeRunGeneration;
    private static volatile Completion lastCompletion = Completion.INITIAL;
    private static volatile Completion explicitCompletion = Completion.INITIAL;
    static volatile QueryRunner queryRunnerForTest;
    static volatile Boolean accessReadyForTest;
    static volatile boolean periodicRefreshPausedForTest;

    static Completion completion() {
        return lastCompletion;
    }

    static Completion explicitCompletion() {
        return explicitCompletion;
    }

    static int validFromSequence() {
        return validFromSequence;
    }

    private static boolean isAccessReady(Context context) {
        Boolean override = accessReadyForTest;
        return override != null ? override : DirectGmsAccess.isReady(context);
    }

    // Activity and tile lifecycle callbacks share one refresh while either surface is visible.
    static void startRefreshing(Context context, Object surface) {
        Context app = context.getApplicationContext();
        boolean added = VISIBLE_SURFACES.add(surface);
        if (periodicRefresh != null) {
            if (added && !periodicRefreshPausedForTest) {
                EnhancedStatus.Result current = snapshot(app).currentResult(android.os.SystemClock.elapsedRealtime());
                if (current == EnhancedStatus.Result.NOT_CHECKED || current == EnhancedStatus.Result.STALE) {
                    request(app);
                }
            }
            return;
        }
        periodicRefresh = new Runnable() {
            @Override public void run() {
                if (!periodicRefreshPausedForTest) {
                    request(app);
                }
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
        EnhancedStatus.Access access = isAccessReady(context)
                ? EnhancedStatus.Access.READY
                : EnhancedStatus.Access.NOT_GRANTED;
        EnhancedStatus.Snapshot snap = STATUS.access(access);
        if (access != EnhancedStatus.Access.READY) {
            synchronized (EnhancedRuntime.class) {
                settleNotGrantedLocked();
            }
        }
        return snap;
    }

    static void invalidate(Context context) {
        synchronized (EnhancedRuntime.class) {
            STATUS.invalidate();
            if (isAccessReady(context)) {
                validFromSequence = ++requestedSequence;
                if (explicitTargetSequence > 0) {
                    explicitTargetSequence = Math.max(explicitTargetSequence, validFromSequence);
                    explicitCompletion = Completion.INITIAL;
                }
            } else {
                validFromSequence = 0;
                settleNotGrantedLocked();
            }
        }
        PushRuntime.signal();
        request(context);
    }

    private static void request(Context context) {
        request(context, false);
    }

    static synchronized int request(Context context, boolean explicit) {
        Context app = context.getApplicationContext();
        EnhancedStatus.Snapshot state = snapshot(app);
        if (state.access != EnhancedStatus.Access.READY) {
            settleNotGrantedLocked();
            PushRuntime.signal();
            return requestedSequence;
        }
        if (busy) {
            if (explicit) {
                int targetSeq = ++requestedSequence;
                explicitRefreshPending = true;
                explicitTargetSequence = targetSeq;
                explicitCompletion = Completion.INITIAL;
                return targetSeq;
            }
            return requestedSequence;
        }
        EnhancedStatus.Ticket ticket = STATUS.begin();
        PushRuntime.signal();
        if (ticket == null) {
            settleNotGrantedLocked();
            return requestedSequence;
        }
        int seq = ++requestedSequence;
        if (explicit) {
            explicitTargetSequence = seq;
            explicitCompletion = Completion.INITIAL;
        }
        startWorkerLocked(app, ticket, seq);
        return seq;
    }

    private static void settleNotGrantedLocked() {
        int settledSeq = Math.max(requestedSequence, explicitTargetSequence);
        Completion skipped = new Completion(
                settledSeq, EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED);
        lastCompletion = skipped;
        explicitCompletion = skipped;
    }

    private static void publishCompletionLocked(Completion completion) {
        lastCompletion = completion;
        if (explicitTargetSequence > 0
                && completion.sequence() >= explicitTargetSequence
                && explicitCompletion.sequence() < explicitTargetSequence) {
            explicitCompletion = completion;
        }
    }

    private static void startWorkerLocked(Context app, EnhancedStatus.Ticket ticket, int seq) {
        inFlightSequence = seq;
        busy = true;
        final long runGeneration = testResetGeneration;
        activeRunGeneration = runGeneration;
        final QueryRunner runner = queryRunnerForTest;
        WORKER.execute(() -> {
            GmsConnectionState.QueryResult result;
            try { result = runner != null ? runner.query() : DirectGmsAccess.queryDetailed(); }
            catch (Exception e) {
                result = new GmsConnectionState.QueryResult(
                        EnhancedStatus.Result.READ_FAILED, GmsConnectionState.Stability.NONE);
            }
            final GmsConnectionState.QueryResult measured = result;
            final long measuredElapsed = android.os.SystemClock.elapsedRealtime();
            final long measuredAt = System.currentTimeMillis();
            MAIN.post(() -> {
                synchronized (EnhancedRuntime.class) {
                    if (runGeneration != testResetGeneration) {
                        if (activeRunGeneration == runGeneration) busy = false;
                        return;
                    }
                }
                EnhancedStatus.Snapshot current = snapshot(app); // Re-evaluate own diagnostic grant before accepting the reply.
                boolean accepted = STATUS.finish(
                        ticket,
                        measured.result(),
                        measured.stability(),
                        measured.unacknowledgedBroadcasts(),
                        measuredAt,
                        measuredElapsed);
                synchronized (EnhancedRuntime.class) {
                    if (runGeneration != testResetGeneration) {
                        if (activeRunGeneration == runGeneration) busy = false;
                        return;
                    }
                    boolean ready = current.access == EnhancedStatus.Access.READY;
                    boolean again = ready && (!accepted || explicitRefreshPending);
                    explicitRefreshPending = false;
                    if (!ready) {
                        busy = false;
                        settleNotGrantedLocked();
                    } else if (!again) {
                        busy = false;
                        publishCompletionLocked(new Completion(
                                requestedSequence, EnhancedStatus.Access.READY, measured.result()));
                    } else {
                        if (accepted && inFlightSequence >= lastCompletion.sequence()) {
                            publishCompletionLocked(new Completion(
                                    inFlightSequence, EnhancedStatus.Access.READY, measured.result()));
                        }
                        EnhancedStatus.Ticket nextTicket = STATUS.begin();
                        if (nextTicket == null) {
                            busy = false;
                            settleNotGrantedLocked();
                        } else {
                            // Keep busy == true continuously across coalesced/invalidated retries.
                            int nextSeq = ++requestedSequence;
                            startWorkerLocked(app, nextTicket, nextSeq);
                        }
                    }
                }
                PushRuntime.signal();
            });
        });
    }

    static synchronized boolean isBusyForTest() {
        return busy;
    }

    static synchronized int triggerRefreshForTest(Context context) {
        return request(context, false);
    }

    static void awaitWorkerIdleForTest() {
        try {
            WORKER.submit(() -> { }).get(5, TimeUnit.SECONDS);
        } catch (Exception ignored) { }
    }

    static synchronized void resetForTest() {
        testResetGeneration++;
        periodicRefreshPausedForTest = false;
        queryRunnerForTest = null;
        accessReadyForTest = null;
        explicitRefreshPending = false;
        explicitTargetSequence = 0;
        validFromSequence = 0;
        STATUS.access(EnhancedStatus.Access.NOT_GRANTED);
        Completion settled = new Completion(
                requestedSequence, EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED);
        lastCompletion = settled;
        explicitCompletion = Completion.INITIAL;
    }
}

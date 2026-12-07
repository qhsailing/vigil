package com.vigil.app;

/** App-owned diagnostic grant state and the outcome of a GMS service query are independent facts. */
final class EnhancedStatus {
    enum Access { NOT_GRANTED, READY }
    enum Result {
        NOT_CHECKED, CHECKING, SYSTEM_RESTRICTED,
        COMMAND_UNSUPPORTED, FORMAT_UNSUPPORTED,
        TIMEOUT, READ_FAILED, NO_DATA, CONNECTED, DISCONNECTED, SERVICE_UNAVAILABLE, STALE
    }
    static final class Snapshot {
        final Access access;
        final Result result;
        final long checkedAt;
        final long measuredElapsed;
        final GmsConnectionState.Stability stability;
        Snapshot(Access access, Result result, long checkedAt) {
            this(access, result, checkedAt, 0, GmsConnectionState.Stability.NONE);
        }
        Snapshot(Access access, Result result, long checkedAt, long measuredElapsed) {
            this(access, result, checkedAt, measuredElapsed, GmsConnectionState.Stability.NONE);
        }
        Snapshot(Access access, Result result, long checkedAt, long measuredElapsed, GmsConnectionState.Stability stability) {
            this.access = access;
            this.result = result;
            this.checkedAt = checkedAt;
            this.measuredElapsed = measuredElapsed;
            this.stability = stability == null ? GmsConnectionState.Stability.NONE : stability;
        }
        Result currentResult(long nowElapsed) {
            if (access != Access.READY) return Result.NOT_CHECKED;
            if ((result == Result.CONNECTED || result == Result.DISCONNECTED) &&
                    (measuredElapsed <= 0 || nowElapsed < measuredElapsed || nowElapsed - measuredElapsed >= 15000))
                return Result.STALE;
            return result;
        }
        GmsConnectionState.Stability currentStability(long nowElapsed) {
            Result current = currentResult(nowElapsed);
            if (current != Result.CONNECTED && current != Result.DISCONNECTED) {
                return GmsConnectionState.Stability.NONE;
            }
            return stability;
        }
    }
    static final class Ticket {
        final long generation;
        Ticket(long generation) { this.generation = generation; }
    }
    private long generation;
    private Snapshot snapshot = new Snapshot(Access.NOT_GRANTED, Result.NOT_CHECKED, 0);

    synchronized Snapshot access(Access access) {
        Access normalized = access == null ? Access.NOT_GRANTED : access;
        if (normalized != snapshot.access) {
            generation++;
            snapshot = new Snapshot(normalized, Result.NOT_CHECKED, 0, 0, GmsConnectionState.Stability.NONE);
        }
        return snapshot;
    }
    synchronized void invalidate() {
        generation++;
        snapshot = new Snapshot(snapshot.access, Result.NOT_CHECKED, 0, 0, GmsConnectionState.Stability.NONE);
    }
    synchronized Ticket begin() {
        if (snapshot.access != Access.READY) return null;
        generation++;
        // Keep a still-fresh verdict visible during a refresh; its monotonic expiry remains unchanged.
        boolean verdict = snapshot.result == Result.CONNECTED || snapshot.result == Result.DISCONNECTED;
        snapshot = new Snapshot(Access.READY, verdict ? snapshot.result : Result.CHECKING,
                verdict ? snapshot.checkedAt : 0, verdict ? snapshot.measuredElapsed : 0,
                verdict ? snapshot.stability : GmsConnectionState.Stability.NONE);
        return new Ticket(generation);
    }
    synchronized boolean finish(Ticket ticket, Result result, long time, long elapsed) {
        return finish(ticket, result, GmsConnectionState.Stability.NONE, time, elapsed);
    }
    synchronized boolean finish(Ticket ticket, Result result, GmsConnectionState.Stability stability, long time, long elapsed) {
        if (ticket == null || result == null || ticket.generation != generation || snapshot.access != Access.READY) return false;
        boolean verdict = result == Result.CONNECTED || result == Result.DISCONNECTED;
        snapshot = new Snapshot(Access.READY, result, time, elapsed,
                verdict ? stability : GmsConnectionState.Stability.NONE);
        return true;
    }
}

package com.vigil.app;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** App-owned diagnostic grant state and the outcome of a GMS service query are independent facts. */
final class EnhancedStatus {
    enum Access { NOT_GRANTED, READY }
    enum Result {
        NOT_CHECKED, CHECKING, SYSTEM_RESTRICTED,
        COMMAND_UNSUPPORTED, FORMAT_UNSUPPORTED,
        TIMEOUT, READ_FAILED, NO_DATA, CONNECTED, DISCONNECTED, SERVICE_UNAVAILABLE, STALE
    }
    static final class Snapshot {
        static final long APP_BROADCAST_EVIDENCE_TTL_MS = 30_000L;

        final Access access;
        final Result result;
        final long checkedAt;
        final long measuredElapsed;
        final GmsConnectionState.Stability stability;
        final Map<String, Long> unacknowledgedBroadcastExpiriesElapsed;
        Snapshot(Access access, Result result, long checkedAt) {
            this(access, result, checkedAt, 0, GmsConnectionState.Stability.NONE, Collections.emptyMap());
        }
        Snapshot(Access access, Result result, long checkedAt, long measuredElapsed) {
            this(access, result, checkedAt, measuredElapsed, GmsConnectionState.Stability.NONE, Collections.emptyMap());
        }
        Snapshot(Access access, Result result, long checkedAt, long measuredElapsed, GmsConnectionState.Stability stability) {
            this(access, result, checkedAt, measuredElapsed, stability, Collections.emptyMap());
        }
        Snapshot(
                Access access,
                Result result,
                long checkedAt,
                long measuredElapsed,
                GmsConnectionState.Stability stability,
                Map<String, Long> unacknowledgedBroadcastExpiriesElapsed) {
            this.access = access;
            this.result = result;
            this.checkedAt = checkedAt;
            this.measuredElapsed = measuredElapsed;
            this.stability = stability == null ? GmsConnectionState.Stability.NONE : stability;
            this.unacknowledgedBroadcastExpiriesElapsed =
                    unacknowledgedBroadcastExpiriesElapsed == null || unacknowledgedBroadcastExpiriesElapsed.isEmpty()
                            ? Collections.emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(unacknowledgedBroadcastExpiriesElapsed));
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
        Set<String> currentUnacknowledgedBroadcastPackages(long nowElapsed) {
            if (access != Access.READY) return Collections.emptySet();
            if (result != Result.CONNECTED && result != Result.DISCONNECTED) return Collections.emptySet();
            if (measuredElapsed <= 0 || nowElapsed < measuredElapsed || unacknowledgedBroadcastExpiriesElapsed.isEmpty()) {
                return Collections.emptySet();
            }
            Set<String> active = null;
            for (Map.Entry<String, Long> entry : unacknowledgedBroadcastExpiriesElapsed.entrySet()) {
                Long expiry = entry.getValue();
                if (expiry != null && nowElapsed < expiry) {
                    if (active == null) active = new LinkedHashSet<>();
                    active.add(entry.getKey());
                }
            }
            return active == null ? Collections.emptySet() : Collections.unmodifiableSet(active);
        }
        Long unacknowledgedBroadcastExpiryElapsed(String packageName, long nowElapsed) {
            if (packageName == null || packageName.isEmpty() || access != Access.READY) return null;
            if (result != Result.CONNECTED && result != Result.DISCONNECTED) return null;
            if (measuredElapsed <= 0 || nowElapsed < measuredElapsed) return null;
            Long expiry = unacknowledgedBroadcastExpiriesElapsed.get(packageName);
            return expiry != null && nowElapsed < expiry ? expiry : null;
        }
    }
    static final class Ticket {
        final long generation;
        Ticket(long generation) { this.generation = generation; }
    }
    private static final class TrackedBroadcast {
        final String eventKey;
        final long expiryElapsed;

        TrackedBroadcast(String eventKey, long expiryElapsed) {
            this.eventKey = eventKey;
            this.expiryElapsed = expiryElapsed;
        }
    }

    private long generation;
    private Snapshot snapshot = new Snapshot(Access.NOT_GRANTED, Result.NOT_CHECKED, 0);
    private final Map<String, TrackedBroadcast> trackedBroadcasts = new LinkedHashMap<>();

    synchronized Snapshot access(Access access) {
        Access normalized = access == null ? Access.NOT_GRANTED : access;
        if (normalized != Access.READY) {
            trackedBroadcasts.clear();
        }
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
                verdict ? snapshot.stability : GmsConnectionState.Stability.NONE,
                verdict ? snapshot.unacknowledgedBroadcastExpiriesElapsed : Collections.emptyMap());
        return new Ticket(generation);
    }
    synchronized boolean finish(Ticket ticket, Result result, long time, long elapsed) {
        return finish(ticket, result, GmsConnectionState.Stability.NONE, Collections.emptyMap(), time, elapsed);
    }
    synchronized boolean finish(Ticket ticket, Result result, GmsConnectionState.Stability stability, long time, long elapsed) {
        return finish(ticket, result, stability, Collections.emptyMap(), time, elapsed);
    }
    synchronized boolean finish(
            Ticket ticket,
            Result result,
            GmsConnectionState.Stability stability,
            Map<String, GmsConnectionState.UnacknowledgedBroadcast> unacknowledgedBroadcasts,
            long time,
            long elapsed) {
        if (ticket == null || result == null || ticket.generation != generation || snapshot.access != Access.READY) return false;
        boolean verdict = result == Result.CONNECTED || result == Result.DISCONNECTED;
        Map<String, Long> expiries = verdict
                ? resolveBroadcastExpiriesLocked(unacknowledgedBroadcasts, elapsed)
                : Collections.emptyMap();
        snapshot = new Snapshot(Access.READY, result, time, elapsed,
                verdict ? stability : GmsConnectionState.Stability.NONE,
                expiries);
        return true;
    }

    private Map<String, Long> resolveBroadcastExpiriesLocked(
            Map<String, GmsConnectionState.UnacknowledgedBroadcast> broadcasts,
            long measuredElapsed) {
        if (broadcasts == null || broadcasts.isEmpty() || measuredElapsed <= 0L) {
            trackedBroadcasts.clear();
            return Collections.emptyMap();
        }
        Map<String, TrackedBroadcast> nextTracked = new LinkedHashMap<>();
        Map<String, Long> activeExpiries = new LinkedHashMap<>();
        for (Map.Entry<String, GmsConnectionState.UnacknowledgedBroadcast> entry : broadcasts.entrySet()) {
            String pkg = entry.getKey();
            GmsConnectionState.UnacknowledgedBroadcast ev = entry.getValue();
            if (pkg == null || pkg.isEmpty() || ev == null
                    || ev.ageMs() < 0L || ev.ageMs() >= GmsConnectionState.RECENT_UNACKED_BROADCAST_MAX_AGE_MS) {
                continue;
            }
            long remainingEventMs = GmsConnectionState.RECENT_UNACKED_BROADCAST_MAX_AGE_MS - ev.ageMs();
            long effectiveTtlMs = Math.min(remainingEventMs, Snapshot.APP_BROADCAST_EVIDENCE_TTL_MS);
            if (effectiveTtlMs <= 0L) continue;
            long computedExpiry = measuredElapsed > Long.MAX_VALUE - effectiveTtlMs
                    ? Long.MAX_VALUE
                    : measuredElapsed + effectiveTtlMs;

            TrackedBroadcast previous = trackedBroadcasts.get(pkg);
            long expiry;
            if (previous != null && previous.eventKey.equals(ev.eventKey())) {
                // Keep the original monotonic deadline for the same logged broadcast failure so
                // repeated reads never extend or revive an expired event.
                expiry = Math.min(previous.expiryElapsed, computedExpiry);
            } else {
                expiry = computedExpiry;
            }
            nextTracked.put(pkg, new TrackedBroadcast(ev.eventKey(), expiry));
            if (measuredElapsed < expiry) {
                activeExpiries.put(pkg, expiry);
            }
        }
        trackedBroadcasts.clear();
        trackedBroadcasts.putAll(nextTracked);
        return activeExpiries.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(activeExpiries);
    }
}

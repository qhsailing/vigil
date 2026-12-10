package com.vigil.app;

/** Pure mapping from 24-hour FCM disconnect telemetry to concise troubleshooting guidance. */
final class DisconnectGuidancePolicy {
    enum Kind {
        HIDDEN,
        CONNECTION_CLOSED,
        CONNECTION_RESET,
        CONNECT_FAILED,
        HEARTBEAT_TIMEOUT,
        CONNECTION_REFUSED,
        NETWORK_TIMEOUT,
        NETWORK_UNAVAILABLE,
        TLS_FAILED,
        DNS_FAILED,
        AUTH_FAILED,
        IO_INTERRUPTED,
        UNKNOWN_ERROR
    }

    private DisconnectGuidancePolicy() { }

    static Kind evaluate(GmsConnectionState.Stability stability) {
        if (stability == null || stability.maxLatencySec24h() == null) {
            return Kind.HIDDEN;
        }
        return evaluate(stability.totalDrops24h(), stability.dominantError24h());
    }

    static Kind evaluate(Integer totalDrops24h, String dominantError24h) {
        if (totalDrops24h == null || totalDrops24h <= 0 || dominantError24h == null) {
            return Kind.HIDDEN;
        }
        String trimmed = dominantError24h.trim();
        if (trimmed.isEmpty()) {
            return Kind.HIDDEN;
        }
        return fromReason(GmsConnectionState.classifyDisconnectReason(trimmed));
    }

    static Kind fromReason(GmsConnectionState.DisconnectReason reason) {
        if (reason == null) return Kind.UNKNOWN_ERROR;
        switch (reason) {
            case CONNECTION_CLOSED: return Kind.CONNECTION_CLOSED;
            case CONNECTION_RESET: return Kind.CONNECTION_RESET;
            case CONNECT_FAILED: return Kind.CONNECT_FAILED;
            case HEARTBEAT_TIMEOUT: return Kind.HEARTBEAT_TIMEOUT;
            case CONNECTION_REFUSED: return Kind.CONNECTION_REFUSED;
            case NETWORK_TIMEOUT: return Kind.NETWORK_TIMEOUT;
            case NETWORK_UNAVAILABLE: return Kind.NETWORK_UNAVAILABLE;
            case TLS_FAILED: return Kind.TLS_FAILED;
            case DNS_FAILED: return Kind.DNS_FAILED;
            case AUTH_FAILED: return Kind.AUTH_FAILED;
            case IO_INTERRUPTED: return Kind.IO_INTERRUPTED;
            default: return Kind.UNKNOWN_ERROR;
        }
    }
}

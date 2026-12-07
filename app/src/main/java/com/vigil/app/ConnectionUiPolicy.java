package com.vigil.app;

/** Pure UI state rules for Connection tab refresh outcomes and reconnect button visibility. */
final class ConnectionUiPolicy {
    private ConnectionUiPolicy() { }

    static boolean isManualRefreshSuccessful(
            NetworkProbe.State probeState,
            EnhancedStatus.Access enhancedAccess,
            EnhancedStatus.Result enhancedResult,
            Boolean gmsAvailable) {
        boolean probeDefinitive = probeState == NetworkProbe.State.REACHABLE
                || probeState == NetworkProbe.State.OFFLINE
                || probeState == NetworkProbe.State.UNREACHABLE;
        if (!probeDefinitive) {
            return false;
        }
        if (Boolean.TRUE.equals(gmsAvailable)
                && enhancedAccess == EnhancedStatus.Access.READY
                && (enhancedResult == EnhancedStatus.Result.TIMEOUT
                        || enhancedResult == EnhancedStatus.Result.READ_FAILED)) {
            return false;
        }
        return true;
    }

    static boolean shouldShowReconnectAction(
            EnhancedStatus.Snapshot status,
            long nowElapsed,
            boolean resumed,
            boolean previousVisible) {
        if (status == null || status.access != EnhancedStatus.Access.READY) {
            return true;
        }
        EnhancedStatus.Result current = status.currentResult(nowElapsed);
        if (current == EnhancedStatus.Result.CONNECTED) {
            return false;
        }
        if (current == EnhancedStatus.Result.CHECKING
                || (!resumed && current == EnhancedStatus.Result.NOT_CHECKED)) {
            return previousVisible;
        }
        return true;
    }
}

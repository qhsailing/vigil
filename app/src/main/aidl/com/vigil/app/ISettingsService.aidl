package com.vigil.app;
// Fixed queries, an explicit grant to this application only, and optional GMS freeze-guard append. No arbitrary commands/targets.
interface ISettingsService {
    String readWhitelist(int userId) = 0;
    // Transaction 1 retired with the obsolete socket query; keep remaining IDs stable.
    int runtimeBitness() = 2;
    String gcmConnectionState(int userId) = 3;
    void grantDiagnosticAccess() = 4;
    int ensureGmsUnrestricted() = 5;
    void destroy() = 16777114;
}

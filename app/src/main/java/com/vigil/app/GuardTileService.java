package com.vigil.app;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.Context;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.SystemClock;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Fresh GMS verdict while visible; an unknown state remains an accessible diagnostics entry. */
public final class GuardTileService extends TileService {
    private static volatile long lastOnClickTileElapsedMs = -1L;

    static boolean wasTileClickRecordedRecently() {
        long last = lastOnClickTileElapsedMs;
        long now = SystemClock.elapsedRealtime();
        return last > 0L && now >= last && now - last < 3_000L;
    }

    private boolean listening;
    private final Object connectionSurface = new Object();
    private final Runnable listener = this::render;
    @Override public void onTileAdded() {
        super.onTileAdded();
        DiagnosticPreferences.setQuickSettingsTileAdded(this, true);
        AnalyticsRuntime.recordTileAction(this, "system_tile_added", "na", null);
    }
    @Override public void onTileRemoved() {
        super.onTileRemoved();
        DiagnosticPreferences.setQuickSettingsTileAdded(this, false);
        AnalyticsRuntime.recordTileAction(this, "system_tile_removed", "na", null);
    }
    @Override public void onStartListening() {
        super.onStartListening(); listening = true;
        // Existing tiles may start listening without a new onTileAdded callback after upgrade.
        if (!DiagnosticPreferences.isQuickSettingsTileAdded(this)) {
            DiagnosticPreferences.setQuickSettingsTileAdded(this, true);
        }
        android.util.Log.i("FCMGuardTile", "Visible; diagnostics-only; no authorization required; pid=" + android.os.Process.myPid());
        PushRuntime.add(listener);
        GmsFreezeGuard.addListener(listener);
        // Publish the click PendingIntent before starting any diagnostic work.
        render();
        startDiagnostics(this, connectionSurface);
    }
    static void startDiagnostics(Context context, Object surface) {
        PushRuntime.start(context);
        EnhancedRuntime.startRefreshing(context, surface);
    }
    @Override public void onStopListening() {
        // Do not leave a cached lit verdict in SystemUI while this service cannot observe changes.
        if (getQsTile() != null) {
            applyState(this, getQsTile(), new EnhancedStatus.Snapshot(EnhancedStatus.Access.READY,
                    EnhancedStatus.Result.STALE, 0), SystemClock.elapsedRealtime(), false);
            getQsTile().updateTile();
        }
        listening = false;
        EnhancedRuntime.stopRefreshing(connectionSurface);
        GmsFreezeGuard.removeListener(listener);
        PushRuntime.remove(listener);
        super.onStopListening();
    }
    @Override public void onDestroy() {
        listening = false;
        EnhancedRuntime.stopRefreshing(connectionSurface);
        GmsFreezeGuard.removeListener(listener);
        PushRuntime.remove(listener);
        super.onDestroy();
    }
    @Override public void onClick() {
        super.onClick();
        boolean locked = isLocked();
        String tileState = currentTileFcmState();
        lastOnClickTileElapsedMs = SystemClock.elapsedRealtime();
        AnalyticsRuntime.recordTileAction(this, "tile_click", tileState, locked);
        if (locked) unlockAndRun(this::recover); else recover();
    }
    private String currentTileFcmState() {
        EnhancedStatus.Result current = EnhancedRuntime.snapshot(this).currentResult(SystemClock.elapsedRealtime());
        return current == EnhancedStatus.Result.CONNECTED ? "connected"
                : current == EnhancedStatus.Result.DISCONNECTED ? "disconnected"
                : "unknown";
    }
    private void recover() {
        Intent intent = recoveryIntent(currentTileFcmState());
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 428, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        else openLegacy(intent);
    }
    private Intent recoveryIntent(String tileState) {
        return new Intent(this, MainActivity.class).putExtra("open_diagnostics", true)
                .putExtra("request_recovery", true)
                .putExtra("from_qs_tile", true)
                .putExtra("tile_fcm_state", tileState)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    }
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    private void openLegacy(Intent intent) { startActivityAndCollapse(intent); }
    private void render() {
        if (!listening || getQsTile() == null) return;
        Tile tile = getQsTile();
        applyState(this, tile, EnhancedRuntime.snapshot(this), SystemClock.elapsedRealtime());
        if (Build.VERSION.SDK_INT >= 34) {
            tile.setActivityLaunchForClick(PendingIntent.getActivity(this, 428, recoveryIntent(currentTileFcmState()),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        }
        tile.updateTile();
    }
    static boolean shouldShowGmsUnrestrictedAlert(Context c) {
        return c != null
                && GmsFreezeGuard.isHyperOsDevice()
                && GmsFreezeGuard.isGmsAvailable(c)
                && Boolean.FALSE.equals(GmsFreezeGuard.readGmsListed(c));
    }

    static boolean shouldSurfaceUnrestrictedAlertOnTile(
            EnhancedStatus.Snapshot status, long now, boolean gmsUnrestrictedAlert) {
        if (!gmsUnrestrictedAlert || status == null) return false;
        EnhancedStatus.Result result = status.currentResult(now);
        return result == EnhancedStatus.Result.CONNECTED
                || result == EnhancedStatus.Result.DISCONNECTED;
    }

    static void applyState(Context c, Tile tile, EnhancedStatus.Snapshot status, long now) {
        applyState(c, tile, status, now, shouldShowGmsUnrestrictedAlert(c));
    }

    static void applyState(
            Context c, Tile tile, EnhancedStatus.Snapshot status, long now, boolean gmsUnrestrictedAlert) {
        EnhancedStatus.Result result = status.currentResult(now);
        boolean connected = result == EnhancedStatus.Result.CONNECTED;
        boolean disconnected = result == EnhancedStatus.Result.DISCONNECTED;
        boolean showGmsUnlisted = shouldSurfaceUnrestrictedAlertOnTile(status, now, gmsUnrestrictedAlert);
        tile.setState(connected ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        int label = connected ? R.string.tile_connected : disconnected ? R.string.tile_disconnected : R.string.tile_unknown;
        int description = connected ? R.string.gms_connected : disconnected ? R.string.gms_disconnected : R.string.tile_unknown_note;
        String baseDescription = c.getString(description);
        String effectiveDescription = showGmsUnlisted
                ? c.getString(R.string.watched_summary_join, baseDescription, c.getString(R.string.tile_gms_unlisted))
                : baseDescription;
        tile.setLabel(c.getString(label));
        tile.setIcon(Icon.createWithResource(c, connected ? R.drawable.ic_guard_tile :
                disconnected ? R.drawable.ic_connection_off : R.drawable.ic_connection_unknown));
        tile.setContentDescription(effectiveDescription);
        int subtitle = showGmsUnlisted ? R.string.tile_gms_unlisted :
                connected || disconnected ? R.string.tile_recent_check :
                result == EnhancedStatus.Result.CHECKING ? R.string.checking :
                status.access != EnhancedStatus.Access.READY ? R.string.tile_requires_access :
                result == EnhancedStatus.Result.STALE ? R.string.tile_stale : R.string.tile_unknown_note;
        tile.setSubtitle(c.getString(subtitle));
        tile.setStateDescription(effectiveDescription);
    }
}

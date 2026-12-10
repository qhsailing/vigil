package com.vigil.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.PowerManager;
import java.util.Objects;
import java.util.Set;

final class AppDiagnostics {
    final FcmAppScanner.AppEntry app;
    final int uid;
    final AutostartStatusReader.Status autostart;
    final Boolean inSystemList, notificationPermission, ignoresDoze, stopped, lockedInRecents;
    final boolean lockedFromDump;

    AppDiagnostics(Context c, FcmAppScanner.AppEntry app, Set<String> whitelist) {
        this(c, app, whitelist, null, false);
    }

    AppDiagnostics(Context c, FcmAppScanner.AppEntry app, Set<String> whitelist, Set<String> lockedApps) {
        this(c, app, whitelist, lockedApps, false);
    }

    AppDiagnostics(Context c, FcmAppScanner.AppEntry app, Set<String> whitelist, Set<String> lockedApps,
            boolean lockedFromDump) {
        this.app = app;
        inSystemList = whitelist == null ? null : whitelist.contains(app.packageName);
        lockedInRecents = lockedApps == null ? null : lockedApps.contains(app.packageName);
        this.lockedFromDump = lockedFromDump && lockedApps != null;
        Boolean permission = null, doze = null, stop = null;
        int uid = -1;
        PackageManager pm = c.getPackageManager();
        try {
            ApplicationInfo info = pm.getApplicationInfo(
                    app.packageName, PackageManager.ApplicationInfoFlags.of(0));
            uid = info.uid;
            stop = (info.flags & ApplicationInfo.FLAG_STOPPED) != 0;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) { }
        autostart = uid < 0 ? AutostartStatusReader.Status.UNKNOWN : AutostartStatusReader.check(c, app.packageName, uid);
        this.uid = uid;
        try {
            permission = pm.checkPermission(Manifest.permission.POST_NOTIFICATIONS,
                    app.packageName) == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException ignored) { }
        try {
            doze = c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(app.packageName);
        } catch (RuntimeException ignored) { }
        notificationPermission = permission; ignoresDoze = doze; stopped = stop;
    }

    AppDiagnostics(
            FcmAppScanner.AppEntry app,
            AutostartStatusReader.Status autostart,
            Boolean inSystemList,
            Boolean notificationPermission,
            Boolean ignoresDoze,
            Boolean stopped,
            Boolean lockedInRecents,
            boolean lockedFromDump) {
        this(app, -1, autostart, inSystemList, notificationPermission, ignoresDoze, stopped, lockedInRecents, lockedFromDump);
    }

    AppDiagnostics(
            FcmAppScanner.AppEntry app,
            int uid,
            AutostartStatusReader.Status autostart,
            Boolean inSystemList,
            Boolean notificationPermission,
            Boolean ignoresDoze,
            Boolean stopped,
            Boolean lockedInRecents,
            boolean lockedFromDump) {
        this.app = Objects.requireNonNull(app, "app");
        this.uid = uid;
        this.autostart = autostart == null ? AutostartStatusReader.Status.UNKNOWN : autostart;
        this.inSystemList = inSystemList;
        this.notificationPermission = notificationPermission;
        this.ignoresDoze = ignoresDoze;
        this.stopped = stopped;
        this.lockedInRecents = lockedInRecents;
        this.lockedFromDump = lockedFromDump && lockedInRecents != null;
    }

    private AppDiagnostics(AppDiagnostics source, Boolean lockedInRecents, boolean lockedFromDump) {
        this(source.app, source.uid, source.autostart, source.inSystemList, source.notificationPermission,
                source.ignoresDoze, source.stopped, lockedInRecents, lockedFromDump);
    }

    AppDiagnostics withoutPrivilegedLockedState() {
        return lockedFromDump ? new AppDiagnostics(this, null, false) : this;
    }

    boolean needsAttention() {
        return Boolean.FALSE.equals(notificationPermission) || Boolean.TRUE.equals(stopped) ||
                autostart == AutostartStatusReader.Status.DISABLED || autostart == AutostartStatusReader.Status.PARTIAL;
    }
}

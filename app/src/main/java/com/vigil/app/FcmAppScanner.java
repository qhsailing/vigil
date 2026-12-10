package com.vigil.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ChangedPackages;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * Best-effort detector for installed apps that declare standard FCM/GCM receive
 * components. It does not inspect traffic or accounts and runs only when requested.
 */
public final class FcmAppScanner {
    private static final String ACTION_FCM = "com.google.firebase.MESSAGING_EVENT";
    private static final String ACTION_GCM_RECEIVE = "com.google.android.c2dm.intent.RECEIVE";

    private FcmAppScanner() {}

    public static final class AppEntry {
        public final String packageName;
        public final String label;
        public final boolean declaresFcm;

        AppEntry(String packageName, String label) {
            this(packageName, label, true);
        }
        AppEntry(String packageName, String label, boolean declaresFcm) {
            this.packageName = packageName;
            this.label = label != null ? label : (packageName != null ? packageName : "");
            this.declaresFcm = declaresFcm;
        }
    }

    /** Include launchable apps without FCM declarations so users can inspect their chosen apps. */
    private static final AtomicLong REVISION = new AtomicLong();
    private static long cachedRevision = -1;
    private static int packageSequence;
    private static long cachedAt;
    private static String cachedLocale;
    private static List<AppEntry> cached;

    static void invalidate() {
        REVISION.incrementAndGet();
        AppIconCache.clear();
    }

    static void invalidateCatalogOnly() {
        REVISION.incrementAndGet();
    }

    /** Cache only component/label metadata. Per-app permissions and policy are read anew on resume. */
    public static synchronized List<AppEntry> scanAll(Context context) {
        long revision = REVISION.get();
        String locale = context.getResources().getConfiguration().getLocales().toLanguageTags();
        boolean readable = false;
        try {
            ChangedPackages changed = context.getPackageManager().getChangedPackages(packageSequence);
            if (changed == null && cached != null && cachedRevision == revision && locale.equals(cachedLocale) &&
                    SystemClock.elapsedRealtime() - cachedAt < 300000L) return cached;
            if (changed != null) packageSequence = changed.getSequenceNumber();
            readable = true;
        } catch (RuntimeException ignored) { }
        List<AppEntry> found = Collections.unmodifiableList(discoverAll(context));
        cached = readable ? found : null;
        cachedRevision = revision; cachedLocale = locale; cachedAt = SystemClock.elapsedRealtime();
        return found;
    }

    static final class ScanWithPruneResult {
        final List<AppEntry> apps;
        final Set<String> removedSelected;

        ScanWithPruneResult(List<AppEntry> apps, Set<String> removedSelected) {
            this.apps = apps;
            this.removedSelected = removedSelected;
        }
    }

    interface PackageExistenceCheck {
        boolean isInstalled(String packageName);
    }

    /**
     * Scans installed apps and prunes watched package names that are no longer installed/visible
     * to Vigil. Invalidates the cached catalog if a newly removed watched package was still cached,
     * and re-reads if another concurrent scan invalidated the catalog while this call was running.
     */
    static ScanWithPruneResult scanAllAndPruneSelected(Context context, BooleanSupplier shouldCommit) {
        long revBefore = REVISION.get();
        List<AppEntry> found = scanAll(context);
        if (shouldCommit != null && !shouldCommit.getAsBoolean()) {
            return new ScanWithPruneResult(found, Collections.emptySet());
        }
        Set<String> selected = DiagnosticPreferences.selected(context);
        Set<String> uninstalled = findUninstalledPackages(context, selected);
        if (uninstalled.isEmpty()) {
            if (REVISION.get() != revBefore) {
                found = scanAll(context);
            }
            return new ScanWithPruneResult(found, Collections.emptySet());
        }
        boolean cacheWasStale = containsAny(found, uninstalled);
        if (cacheWasStale || REVISION.get() != revBefore) {
            if (cacheWasStale) {
                invalidateCatalogOnly();
            }
            found = scanAll(context);
            for (AppEntry entry : found) {
                uninstalled.remove(entry.packageName);
            }
        }
        // Re-verify remaining candidates right before persisting to narrow any transient reinstall race.
        if (!uninstalled.isEmpty()) {
            uninstalled = findUninstalledPackages(context, uninstalled);
        }
        if (shouldCommit != null && !shouldCommit.getAsBoolean()) {
            return new ScanWithPruneResult(found, Collections.emptySet());
        }
        if (!uninstalled.isEmpty()) {
            DiagnosticPreferences.removeSelected(context, uninstalled);
        }
        return new ScanWithPruneResult(found, Collections.unmodifiableSet(uninstalled));
    }

    static Set<String> findUninstalledPackages(Context context, Collection<String> packages) {
        if (packages == null || packages.isEmpty()) return Collections.emptySet();
        PackageManager pm = context.getPackageManager();
        PackageManager.ApplicationInfoFlags flags = PackageManager.ApplicationInfoFlags.of(0);
        return findMissingPackages(packages, packageName -> isPackageInstalled(pm, flags, packageName));
    }

    static Set<String> findMissingPackages(Collection<String> packages, PackageExistenceCheck check) {
        if (packages == null || packages.isEmpty()) return Collections.emptySet();
        Set<String> missing = new LinkedHashSet<>();
        for (String packageName : packages) {
            if (packageName == null || packageName.isEmpty()) continue;
            if (!check.isInstalled(packageName)) {
                missing.add(packageName);
            }
        }
        return missing;
    }

    static boolean containsAny(List<AppEntry> entries, Set<String> packageNames) {
        if (entries == null || entries.isEmpty() || packageNames == null || packageNames.isEmpty()) {
            return false;
        }
        for (AppEntry entry : entries) {
            if (packageNames.contains(entry.packageName)) return true;
        }
        return false;
    }

    private static boolean isPackageInstalled(
            PackageManager pm, PackageManager.ApplicationInfoFlags flags, String packageName) {
        try {
            pm.getApplicationInfo(packageName, flags);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        } catch (RuntimeException e) {
            // Keep the watched entry if package state cannot be verified reliably.
            return true;
        }
    }

    private static List<AppEntry> discoverAll(Context context) {
        Map<String, AppEntry> result = discoverFcm(context);
        PackageManager pm = context.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        try {
            for (ResolveInfo resolve : pm.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0))) {
                ActivityInfo info = resolve.activityInfo;
                if (info == null || info.applicationInfo == null || result.containsKey(info.packageName) ||
                        info.packageName.equals(context.getPackageName()) || !info.applicationInfo.enabled) continue;
                try {
                    CharSequence label = pm.getApplicationLabel(info.applicationInfo);
                    String name = label == null ? info.packageName : label.toString().trim();
                    result.put(info.packageName, new AppEntry(info.packageName, name.isEmpty() ? info.packageName : name, false));
                } catch (RuntimeException ignored) { }

            }
        } catch (RuntimeException ignored) { }
        List<AppEntry> apps = new ArrayList<>(result.values());
        Collections.sort(apps, (a, b) -> {
            int byLabel = a.label.compareToIgnoreCase(b.label);
            if (byLabel != 0) return byLabel;
            // For equal labels, keep FCM entries first and launcher entries in discovery order.
            if (a.declaresFcm != b.declaresFcm) return a.declaresFcm ? -1 : 1;
            return a.declaresFcm ? compareFcmEntries(a, b) : 0;
        });
        return apps;
    }

    private static Map<String, AppEntry> discoverFcm(Context context) {
        PackageManager pm = context.getPackageManager();
        PackageManager.ResolveInfoFlags flags = PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL);

        Set<String> packages = new LinkedHashSet<>();

        try {
            List<ResolveInfo> services = pm.queryIntentServices(new Intent(ACTION_FCM), flags);
            if (services != null) {
                for (ResolveInfo resolveInfo : services) {
                    ServiceInfo info = resolveInfo.serviceInfo;
                    if (info != null && info.packageName != null) {
                        packages.add(info.packageName);
                    }
                }
            }
        } catch (RuntimeException ignored) {}

        // Legacy GCM / compatibility path still used by some apps and libraries.
        try {
            List<ResolveInfo> receivers = pm.queryBroadcastReceivers(
                    new Intent(ACTION_GCM_RECEIVE), flags);
            if (receivers != null) {
                for (ResolveInfo resolveInfo : receivers) {
                    ActivityInfo info = resolveInfo.activityInfo;
                    if (info != null && info.packageName != null) {
                        packages.add(info.packageName);
                    }
                }
            }
        } catch (RuntimeException ignored) {}

        Map<String, AppEntry> result = new LinkedHashMap<>();
        for (String packageName : packages) {
            if (packageName.equals(context.getPackageName()) ||
                    "com.google.android.gms".equals(packageName) ||
                    "com.android.vending".equals(packageName)) {
                continue;
            }

            try {
                ApplicationInfo appInfo = pm.getApplicationInfo(
                        packageName, PackageManager.ApplicationInfoFlags.of(0));
                if (!appInfo.enabled) continue;
                // Keep the list focused on user-facing apps that can actually be opened.
                if (pm.getLaunchIntentForPackage(packageName) == null) continue;
                CharSequence labelCs = pm.getApplicationLabel(appInfo);
                String label = labelCs == null ? packageName : labelCs.toString().trim();
                if (label.isEmpty()) label = packageName;
                result.put(packageName, new AppEntry(packageName, label));
            } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {}
        }
        return result;
    }

    private static int compareFcmEntries(AppEntry a, AppEntry b) {
        int byLabel = a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT));
        return byLabel != 0 ? byLabel : a.packageName.compareTo(b.packageName);
    }
}

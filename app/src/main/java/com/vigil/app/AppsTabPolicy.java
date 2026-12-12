package com.vigil.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Pure filtering, severity/watched sorting, counts, and empty-state rules for the Apps tab. */
final class AppsTabPolicy {
    enum EmptyKind {
        NONE,
        LOADING,
        NO_WATCHED_APPS,
        NO_APPS_FOUND,
        WATCHED_NO_ATTENTION,
        ALL_NO_ATTENTION
    }

    record Evaluation(
            List<AppDiagnostics> visibleRows,
            int scannedCount,
            int fcmCount,
            int watchedInCatalogCount,
            int watchedAttentionCount,
            int scopeTotalCount,
            int visibleEnabledCount,
            int visibleDisabledCount,
            int visiblePartialCount,
            int visibleUnknownCount,
            EmptyKind emptyKind) { }

    private AppsTabPolicy() { }

    static int severityPriority(AppDiagnostics a) {
        boolean stopped = Boolean.TRUE.equals(a.stopped);
        boolean notifDenied = Boolean.FALSE.equals(a.notificationPermission);
        int autoSeverity = a.autostart == AutostartStatusReader.Status.DISABLED ? 2
                : a.autostart == AutostartStatusReader.Status.PARTIAL ? 1 : 0;
        int issueCount = (stopped ? 1 : 0) + (notifDenied ? 1 : 0) + (autoSeverity > 0 ? 1 : 0);
        if (issueCount == 3) {
            return autoSeverity == 2 ? 0 : 1;
        }
        if (issueCount == 2) {
            if (stopped && notifDenied) return 2;
            if (stopped) return autoSeverity == 2 ? 3 : 4;
            return autoSeverity == 2 ? 5 : 6;
        }
        if (issueCount == 1) {
            if (stopped) return 7;
            if (notifDenied) return 8;
            return autoSeverity == 2 ? 9 : 10;
        }
        return a.autostart == AutostartStatusReader.Status.UNKNOWN ? 11 : 12;
    }

    static int compare(AppDiagnostics a, AppDiagnostics b, Set<String> chosen) {
        boolean aAttention = a.needsAttention();
        boolean bAttention = b.needsAttention();
        if (aAttention != bAttention) {
            return aAttention ? -1 : 1;
        }
        Set<String> watched = chosen == null ? Collections.emptySet() : chosen;
        boolean aWatched = watched.contains(a.app.packageName);
        boolean bWatched = watched.contains(b.app.packageName);
        if (aWatched != bWatched) {
            return aWatched ? -1 : 1;
        }
        int byPriority = Integer.compare(severityPriority(a), severityPriority(b));
        if (byPriority != 0) {
            return byPriority;
        }
        String aLabel = a.app.label != null ? a.app.label : "";
        String bLabel = b.app.label != null ? b.app.label : "";
        int byLabel = aLabel.compareToIgnoreCase(bLabel);
        if (byLabel != 0) {
            return byLabel;
        }
        return a.app.packageName.compareTo(b.app.packageName);
    }

    static Evaluation evaluate(
            List<AppDiagnostics> rawRows,
            Set<String> rawChosen,
            boolean showAll,
            boolean attentionOnly,
            boolean appsLoaded) {
        return evaluate(null, rawRows, rawChosen, showAll, attentionOnly, appsLoaded);
    }

    static Evaluation evaluate(
            List<FcmAppScanner.AppEntry> rawCatalog,
            List<AppDiagnostics> rawRows,
            Set<String> rawChosen,
            boolean showAll,
            boolean attentionOnly,
            boolean appsLoaded) {
        Set<String> chosen = rawChosen == null ? Collections.emptySet() : rawChosen;
        List<AppDiagnostics> source = rawRows == null ? Collections.emptyList() : rawRows;
        if (!appsLoaded && source.isEmpty()) {
            return new Evaluation(Collections.emptyList(), 0, 0, 0, 0, 0, 0, 0, 0, 0, EmptyKind.LOADING);
        }

        List<AppDiagnostics> visible = new ArrayList<>();
        Set<String> seenPackages = new HashSet<>();
        int scanned = 0;
        int fcm = 0;
        int watchedInCatalog = 0;
        int watchedAttention = 0;

        boolean hasExternalCatalog = rawCatalog != null;
        if (hasExternalCatalog) {
            Set<String> seenCatalog = new HashSet<>();
            for (FcmAppScanner.AppEntry entry : rawCatalog) {
                if (entry == null || entry.packageName == null) continue;
                if (!seenCatalog.add(entry.packageName)) continue;
                scanned++;
                if (entry.declaresFcm) fcm++;
                if (chosen.contains(entry.packageName)) watchedInCatalog++;
            }
        }

        for (AppDiagnostics row : source) {
            if (row == null || row.app == null || row.app.packageName == null) continue;
            if (!seenPackages.add(row.app.packageName)) continue;
            boolean isWatched = chosen.contains(row.app.packageName);
            boolean attention = row.needsAttention();
            if (!hasExternalCatalog) {
                scanned++;
                if (row.app.declaresFcm) fcm++;
                if (isWatched) watchedInCatalog++;
            }
            if (isWatched && attention) {
                watchedAttention++;
            }
            if ((showAll || isWatched) && (!attentionOnly || attention)) {
                visible.add(row);
            }
        }

        visible.sort((a, b) -> compare(a, b, chosen));

        int enabled = 0, disabled = 0, partial = 0, unknown = 0;
        for (AppDiagnostics row : visible) {
            switch (row.autostart) {
                case ENABLED: enabled++; break;
                case DISABLED: disabled++; break;
                case PARTIAL: partial++; break;
                default: unknown++; break;
            }
        }

        int scopeTotal = showAll ? scanned : watchedInCatalog;
        EmptyKind emptyKind;
        if (!visible.isEmpty()) {
            emptyKind = EmptyKind.NONE;
        } else if (!appsLoaded) {
            emptyKind = EmptyKind.LOADING;
        } else if (!showAll) {
            if (chosen.isEmpty()) {
                emptyKind = EmptyKind.NO_WATCHED_APPS;
            } else if (watchedInCatalog == 0) {
                emptyKind = EmptyKind.NO_APPS_FOUND;
            } else {
                emptyKind = EmptyKind.WATCHED_NO_ATTENTION;
            }
        } else {
            emptyKind = scanned == 0 ? EmptyKind.NO_APPS_FOUND : EmptyKind.ALL_NO_ATTENTION;
        }

        return new Evaluation(
                Collections.unmodifiableList(visible),
                scanned,
                fcm,
                watchedInCatalog,
                watchedAttention,
                scopeTotal,
                enabled,
                disabled,
                partial,
                unknown,
                emptyKind);
    }
}

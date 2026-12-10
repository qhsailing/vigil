package com.vigil.app;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class AppsTabPolicyTest {

    private static AppDiagnostics row(
            String pkg,
            String label,
            boolean declaresFcm,
            AutostartStatusReader.Status autostart,
            Boolean inSystemList,
            Boolean notif,
            Boolean ignoresDoze,
            Boolean stopped,
            Boolean locked) {
        return new AppDiagnostics(
                new FcmAppScanner.AppEntry(pkg, label, declaresFcm),
                autostart,
                inSystemList,
                notif,
                ignoresDoze,
                stopped,
                locked,
                false);
    }

    @Test
    public void severityPriorityCoversAllThirteenBucketsAndAlignsWithNeedsAttention() {
        List<AppDiagnostics> ordered = Arrays.asList(
                row("p0", "P0", true, AutostartStatusReader.Status.DISABLED, true, false, true, true, true),
                row("p1", "P1", true, AutostartStatusReader.Status.PARTIAL, true, false, true, true, true),
                row("p2", "P2", true, AutostartStatusReader.Status.ENABLED, true, false, true, true, true),
                row("p3", "P3", true, AutostartStatusReader.Status.DISABLED, true, true, true, true, true),
                row("p4", "P4", true, AutostartStatusReader.Status.PARTIAL, true, true, true, true, true),
                row("p5", "P5", true, AutostartStatusReader.Status.DISABLED, true, false, true, false, true),
                row("p6", "P6", true, AutostartStatusReader.Status.PARTIAL, true, false, true, false, true),
                row("p7", "P7", true, AutostartStatusReader.Status.ENABLED, true, true, true, true, true),
                row("p8", "P8", true, AutostartStatusReader.Status.ENABLED, true, false, true, false, true),
                row("p9", "P9", true, AutostartStatusReader.Status.DISABLED, true, true, true, false, true),
                row("p10", "P10", true, AutostartStatusReader.Status.PARTIAL, true, true, true, false, true),
                row("p11", "P11", true, AutostartStatusReader.Status.UNKNOWN, false, true, false, false, false),
                row("p12", "P12", true, AutostartStatusReader.Status.ENABLED, false, true, false, false, false)
        );
        for (int i = 0; i < ordered.size(); i++) {
            AppDiagnostics item = ordered.get(i);
            assertEquals("Unexpected priority for index " + i, i, AppsTabPolicy.severityPriority(item));
            assertEquals(i <= 10, item.needsAttention());
        }
        // UNKNOWN autostart with stopped + notifDenied also falls into bucket 2.
        AppDiagnostics twoIssueUnknown = row(
                "p2u", "P2U", false, AutostartStatusReader.Status.UNKNOWN, false, false, false, true, false);
        assertEquals(2, AppsTabPolicy.severityPriority(twoIssueUnknown));
    }

    @Test
    public void neutralSignalsNeverAlterSeverityPriority() {
        AutostartStatusReader.Status[] autostarts = AutostartStatusReader.Status.values();
        Boolean[] triState = { Boolean.TRUE, Boolean.FALSE, null };
        boolean[] fcmFlags = { true, false };

        for (AutostartStatusReader.Status autostart : autostarts) {
            for (Boolean notif : triState) {
                for (Boolean stopped : triState) {
                    int baseline = AppsTabPolicy.severityPriority(
                            row("pkg", "App", true, autostart, Boolean.TRUE, notif, Boolean.TRUE, stopped, Boolean.TRUE));
                    for (boolean fcm : fcmFlags) {
                        for (Boolean inList : triState) {
                            for (Boolean doze : triState) {
                                for (Boolean locked : triState) {
                                    int current = AppsTabPolicy.severityPriority(
                                            row("pkg", "App", fcm, autostart, inList, notif, doze, stopped, locked));
                                    assertEquals("Neutral signals must not shift severityPriority", baseline, current);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    public void evaluateHandlesOrthogonalFiltersWatchedOrderingTieBreakersCountsAndDeduplication() {
        AppDiagnostics watchedTriple = row(
                "com.example.wtriple", "Zeta", true, AutostartStatusReader.Status.DISABLED, true, false, true, true, true);
        AppDiagnostics watchedPartial = row(
                "com.example.wpartial", "Alpha", false, AutostartStatusReader.Status.PARTIAL, false, true, false, false, false);
        AppDiagnostics watchedHealthyUnknown = row(
                "com.example.wunknown", "Beta", true, AutostartStatusReader.Status.UNKNOWN, false, true, false, false, false);
        AppDiagnostics watchedHealthyEnabled = row(
                "com.example.wenabled", "Gamma", true, AutostartStatusReader.Status.ENABLED, false, true, false, false, false);
        AppDiagnostics unwatchedTriple = row(
                "com.example.utriple", "AAA", true, AutostartStatusReader.Status.DISABLED, false, false, false, true, false);
        AppDiagnostics unwatchedSameLabelB = row(
                "com.example.same.b", "Clone", true, AutostartStatusReader.Status.ENABLED, false, true, false, false, false);
        AppDiagnostics unwatchedSameLabelA = row(
                "com.example.same.a", "clone", false, AutostartStatusReader.Status.ENABLED, false, true, false, false, false);
        AppDiagnostics duplicateWatched = row(
                "com.example.wpartial", "Alpha Duplicate", true, AutostartStatusReader.Status.ENABLED, true, true, true, false, true);

        List<AppDiagnostics> catalog = Arrays.asList(
                unwatchedSameLabelB,
                watchedHealthyEnabled,
                unwatchedTriple,
                watchedPartial,
                unwatchedSameLabelA,
                watchedHealthyUnknown,
                watchedTriple,
                duplicateWatched);
        Set<String> chosen = new HashSet<>(Arrays.asList(
                "com.example.wtriple",
                "com.example.wpartial",
                "com.example.wunknown",
                "com.example.wenabled"));

        // 1) Watched + all (default)
        AppsTabPolicy.Evaluation watchedAll = AppsTabPolicy.evaluate(catalog, chosen, false, false, true);
        assertEquals(AppsTabPolicy.EmptyKind.NONE, watchedAll.emptyKind());
        assertEquals(7, watchedAll.scannedCount());
        assertEquals(5, watchedAll.fcmCount());
        assertEquals(4, watchedAll.watchedInCatalogCount());
        assertEquals(2, watchedAll.watchedAttentionCount());
        assertEquals(4, watchedAll.scopeTotalCount());
        assertEquals(Arrays.asList(
                        "com.example.wtriple",
                        "com.example.wpartial",
                        "com.example.wunknown",
                        "com.example.wenabled"),
                packagesOf(watchedAll.visibleRows()));
        assertEquals(1, watchedAll.visibleEnabledCount());
        assertEquals(1, watchedAll.visibleDisabledCount());
        assertEquals(1, watchedAll.visiblePartialCount());
        assertEquals(1, watchedAll.visibleUnknownCount());

        // 2) Watched + attentionOnly
        AppsTabPolicy.Evaluation watchedAttention = AppsTabPolicy.evaluate(catalog, chosen, false, true, true);
        assertEquals(AppsTabPolicy.EmptyKind.NONE, watchedAttention.emptyKind());
        assertEquals(4, watchedAttention.scopeTotalCount());
        assertEquals(2, watchedAttention.watchedAttentionCount());
        assertEquals(Arrays.asList("com.example.wtriple", "com.example.wpartial"),
                packagesOf(watchedAttention.visibleRows()));
        assertEquals(0, watchedAttention.visibleEnabledCount());
        assertEquals(1, watchedAttention.visibleDisabledCount());
        assertEquals(1, watchedAttention.visiblePartialCount());
        assertEquals(0, watchedAttention.visibleUnknownCount());

        // 3) All + attentionOnly (watched attention apps precede unwatched even with higher/equal severity)
        AppsTabPolicy.Evaluation allAttention = AppsTabPolicy.evaluate(catalog, chosen, true, true, true);
        assertEquals(AppsTabPolicy.EmptyKind.NONE, allAttention.emptyKind());
        assertEquals(7, allAttention.scopeTotalCount());
        assertEquals(Arrays.asList("com.example.wtriple", "com.example.wpartial", "com.example.utriple"),
                packagesOf(allAttention.visibleRows()));
        assertEquals(2, allAttention.visibleDisabledCount());
        assertEquals(1, allAttention.visiblePartialCount());

        // 4) All + unfiltered (attention group -> neutral group, watched first within each, packageName tie-breaker)
        AppsTabPolicy.Evaluation allUnfiltered = AppsTabPolicy.evaluate(catalog, chosen, true, false, true);
        assertEquals(Arrays.asList(
                        "com.example.wtriple",
                        "com.example.wpartial",
                        "com.example.utriple",
                        "com.example.wunknown",
                        "com.example.wenabled",
                        "com.example.same.a",
                        "com.example.same.b"),
                packagesOf(allUnfiltered.visibleRows()));
    }

    @Test
    public void evaluateClassifiesAllSixEmptyKindsAccurately() {
        AppDiagnostics healthyWatched = row(
                "com.example.ok", "Ok", true, AutostartStatusReader.Status.ENABLED, false, true, false, false, false);
        List<AppDiagnostics> healthyList = Collections.singletonList(healthyWatched);
        Set<String> watchedOk = Collections.singleton("com.example.ok");
        Set<String> watchedGhost = Collections.singleton("com.example.uninstalled");

        // LOADING before appsLoaded when rows empty
        assertEquals(AppsTabPolicy.EmptyKind.LOADING,
                AppsTabPolicy.evaluate(Collections.emptyList(), watchedOk, false, true, false).emptyKind());
        assertEquals(AppsTabPolicy.EmptyKind.LOADING,
                AppsTabPolicy.evaluate(Collections.emptyList(), Collections.emptySet(), true, true, false).emptyKind());

        // NO_WATCHED_APPS when !showAll and chosen empty (both attentionOnly false and true)
        assertEquals(AppsTabPolicy.EmptyKind.NO_WATCHED_APPS,
                AppsTabPolicy.evaluate(healthyList, Collections.emptySet(), false, false, true).emptyKind());
        assertEquals(AppsTabPolicy.EmptyKind.NO_WATCHED_APPS,
                AppsTabPolicy.evaluate(healthyList, Collections.emptySet(), false, true, true).emptyKind());

        // NO_APPS_FOUND when watched packages are absent from catalog, or when showAll has empty catalog
        assertEquals(AppsTabPolicy.EmptyKind.NO_APPS_FOUND,
                AppsTabPolicy.evaluate(healthyList, watchedGhost, false, true, true).emptyKind());
        assertEquals(AppsTabPolicy.EmptyKind.NO_APPS_FOUND,
                AppsTabPolicy.evaluate(Collections.emptyList(), Collections.emptySet(), true, false, true).emptyKind());
        assertEquals(AppsTabPolicy.EmptyKind.NO_APPS_FOUND,
                AppsTabPolicy.evaluate(Collections.emptyList(), Collections.emptySet(), true, true, true).emptyKind());

        // WATCHED_NO_ATTENTION when watched apps exist in catalog and none need attention
        assertEquals(AppsTabPolicy.EmptyKind.WATCHED_NO_ATTENTION,
                AppsTabPolicy.evaluate(healthyList, watchedOk, false, true, true).emptyKind());

        // ALL_NO_ATTENTION when showAll + attentionOnly and catalog is non-empty with zero issues
        assertEquals(AppsTabPolicy.EmptyKind.ALL_NO_ATTENTION,
                AppsTabPolicy.evaluate(healthyList, Collections.emptySet(), true, true, true).emptyKind());
    }

    @Test
    public void nullLabelsNormalizeSafelyDuringSorting() {
        AppDiagnostics a = row("com.example.b", null, true, AutostartStatusReader.Status.ENABLED, true, true, true, false, true);
        AppDiagnostics b = row("com.example.a", null, true, AutostartStatusReader.Status.ENABLED, true, true, true, false, true);
        assertEquals("com.example.b", a.app.label);
        assertEquals("com.example.a", b.app.label);
        AppsTabPolicy.Evaluation eval = AppsTabPolicy.evaluate(Arrays.asList(a, b), Collections.emptySet(), true, false, true);
        assertEquals(Arrays.asList("com.example.a", "com.example.b"), packagesOf(eval.visibleRows()));
    }

    private static List<String> packagesOf(List<AppDiagnostics> rows) {
        String[] result = new String[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            result[i] = rows.get(i).app.packageName;
        }
        return Arrays.asList(result);
    }
}

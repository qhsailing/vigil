package com.vigil.app;

import java.io.IOException;
import java.io.StringReader;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import org.junit.Test;
import static org.junit.Assert.*;

public class GreezerParserTest {
    private static final ZoneId UTC = ZoneOffset.UTC;
    private static final long DEC_7_2026_1800_UTC = epochMs(UTC, 2026, 12, 7, 18, 0, 0);

    private static long epochMs(ZoneId zone, int year, int month, int day, int hour, int minute, int second) {
        return LocalDateTime.of(year, month, day, hour, minute, second)
                .atZone(zone)
                .toInstant()
                .toEpochMilli();
    }

    @Test
    public void parsesRealHyperOsGreezerLogAndComputesMaxDurationAndNetFreeze() throws IOException {
        String dump = "GreezerService dump:\n"
                + "  fz_timeout=5000 (persist.sys.gz.fztimeout)\n"
                + "  LM timeout THAW uid = [10200, 10201]\n"
                + "  Frozen processes:\n"
                + "  2026-12-07 12:10:00.100000 - FZ uid = 10128 pid = 5100 reason = SCREEN_OFF\n"
                + "  2026-12-07 12:10:15.600000 - THAW uid = 10128 pid = 5100 reason = BINDER\n"
                + "  2026-12-07 12:46:25.981433 - FZ uid = 10128 pid = 5100 reason = NET_SOCKET\n"
                + "  2026-12-07 12:50:00.000000 - FZ uid = 10250 pid = 6200 reason = SCREEN_OFF\n"
                + "  2026-12-07 13:04:39.319020 - THAW uid = 10128 pid = 5100 reason = NET_SOCKET\n";

        GreezerParser.Report report = GreezerParser.parse(
                new StringReader(dump), 10128, DEC_7_2026_1800_UTC, UTC);
        assertNotNull(report);
        assertEquals(2, report.freezeCount());
        assertEquals(Long.valueOf(1_093_338L), report.maxFreezeDurationMs());
        assertTrue(report.netFreezeObserved());
    }

    @Test
    public void matchesExactUidBoundaryOnly() throws IOException {
        String dump = "GreezerService dump:\n"
                + "  2026-12-07 12:00:00.000 - FZ uid = 101280 pid = 100 reason = SCREEN_OFF\n"
                + "  2026-12-07 12:01:00.000 - THAW uid = 101280 pid = 100 reason = BINDER\n"
                + "  2026-12-07 12:02:00.000 - FZ uid = 1012 pid = 101 reason = SCREEN_OFF\n"
                + "  2026-12-07 12:03:00.000 - THAW uid = 1012 pid = 101 reason = BINDER\n";

        GreezerParser.Report report = GreezerParser.parse(
                new StringReader(dump), 10128, DEC_7_2026_1800_UTC, UTC);
        assertNotNull(report);
        assertEquals(0, report.freezeCount());
        assertNull(report.maxFreezeDurationMs());
        assertFalse(report.netFreezeObserved());
    }

    @Test
    public void handlesRingBufferBoundariesAndClockRollback() throws IOException {
        String dump = "Greezer history:\n"
                // Leading orphan THAW from evicted FZ must be ignored.
                + "  2026-12-07 09:00:00.000 - THAW uid = 10128 pid = 5100 reason = SCREEN_ON\n"
                // Two consecutive FZ entries followed by one THAW should pair from the earliest FZ (120s).
                + "  2026-12-07 10:00:00.000 - FZ uid = 10128 pid = 5100 reason = SCREEN_OFF\n"
                + "  2026-12-07 10:01:00.000 - FZ uid = 10128 pid = 5100 reason = NET_CHAIN\n"
                + "  2026-12-07 10:02:00.000 - THAW uid = 10128 pid = 5100 reason = BINDER\n"
                // Clock rollback must reset active start without recording a negative duration.
                + "  2026-12-07 11:00:00.000 - FZ uid = 10128 pid = 5100 reason = SCREEN_OFF\n"
                + "  2026-12-07 10:55:00.000 - THAW uid = 10128 pid = 5100 reason = BINDER\n"
                // Trailing unpaired FZ counts toward freezeCount without fabricating a duration.
                + "  2026-12-07 11:30:00.000 - FZ uid = 10128 pid = 5100 reason = SCREEN_OFF\n";

        GreezerParser.Report report = GreezerParser.parse(
                new StringReader(dump), 10128, DEC_7_2026_1800_UTC, UTC);
        assertNotNull(report);
        assertEquals(4, report.freezeCount());
        assertEquals(Long.valueOf(120_000L), report.maxFreezeDurationMs());
        assertTrue(report.netFreezeObserved());
    }

    @Test
    public void streamsLargeDumpWithOversizedUnrelatedLines() throws IOException {
        StringBuilder dump = new StringBuilder(600_000);
        dump.append("GreezerService dump:\n");
        char[] longPad = new char[20_000];
        Arrays.fill(longPad, 'x');
        dump.append("unrelated_blob=").append(longPad).append("\n");
        for (int i = 0; i < 6500; i++) {
            dump.append("  2026-12-07 08:00:00.000 - FZ uid = 10999 pid = 4000 reason = IDLE_PADDING_LINE_ENTRY_")
                    .append(i).append('\n');
        }
        assertTrue("Fixture should exceed 500 KB", dump.length() > 500_000);
        dump.append("  2026-12-07 14:00:00.000 - FZ uid = 10128 pid = 5100 reason = SCREEN_OFF\r\n");
        dump.append("  2026-12-07 14:05:30.250 - THAW uid = 10128 pid = 5100 reason = SCREEN_ON\r\n");

        GreezerParser.Report report = GreezerParser.parse(
                new StringReader(dump.toString()), 10128, DEC_7_2026_1800_UTC, UTC);
        assertNotNull(report);
        assertEquals(1, report.freezeCount());
        assertEquals(Long.valueOf(330_250L), report.maxFreezeDurationMs());
        assertFalse(report.netFreezeObserved());
    }

    @Test
    public void returnsZeroFreezesWhenGreezerPresentWithoutTargetEvents() throws IOException {
        String dump = "GreezerService dump:\n"
                + "  millet state: enabled\n"
                + "  2026-12-07 12:00:00.000 - FZ uid = 10234 pid = 888 reason = SCREEN_OFF\n";

        GreezerParser.Report report = GreezerParser.parse(
                new StringReader(dump), 10128, DEC_7_2026_1800_UTC, UTC);
        assertNotNull(report);
        assertEquals(0, report.freezeCount());
        assertNull(report.maxFreezeDurationMs());
        assertFalse(report.netFreezeObserved());
    }

    @Test
    public void returnsNullOnMissingServicePermissionDenialTimeoutOrEmpty() throws IOException {
        assertNull(GreezerParser.parse(new StringReader("Can't find service: greezer\n"), 10128, DEC_7_2026_1800_UTC, UTC));
        assertNull(GreezerParser.parse(new StringReader("Permission Denial: can't dump greezer\n"), 10128, DEC_7_2026_1800_UTC, UTC));
        assertNull(GreezerParser.parse(new StringReader("GreezerService dump:\n*** SERVICE 'greezer' DUMP TIMEOUT (3000ms) ***\n"), 10128, DEC_7_2026_1800_UTC, UTC));
        assertNull(GreezerParser.parse(new StringReader("   \n\n"), 10128, DEC_7_2026_1800_UTC, UTC));
        assertNull(GreezerParser.parse(new StringReader("Unexpected diagnostic message without markers\n"), 10128, DEC_7_2026_1800_UTC, UTC));
        assertNull(GreezerParser.parse(new StringReader("GreezerService dump:\n"), -1, DEC_7_2026_1800_UTC, UTC));
    }

    @Test
    public void handlesRollbackBetweenConsecutiveFreezesRolloverIsoTimestampAndPidArrays() throws IOException {
        String rollbackBetweenFz = "Greezer history:\n"
                + "  2026-12-07 11:00:00.000 - FZ uid = 10128 pid = 5100 reason = SCREEN_OFF\n"
                + "  2026-12-07 10:55:00.000 - FZ uid = 10128 pid = [5100, 5142] reason = NET_SOCKET\n"
                + "  2026-12-07 10:56:00.000 - THAW uid = 10128 pid = [5100, 5142] reason = BINDER\n";
        GreezerParser.Report rollbackReport = GreezerParser.parse(
                new StringReader(rollbackBetweenFz), 10128, DEC_7_2026_1800_UTC, UTC);
        assertNotNull(rollbackReport);
        assertEquals(2, rollbackReport.freezeCount());
        assertEquals(Long.valueOf(60_000L), rollbackReport.maxFreezeDurationMs());
        assertTrue(rollbackReport.netFreezeObserved());

        String midnightRollover = "GreezerService dump:\n"
                + "  2026-12-07T23:59:30.000 - FZ uid = 10128 pid = [5100] reason = SCREEN_OFF\n"
                + "  2026-12-08T00:01:15.000 - THAW uid = 10128 pid = [5100] reason = BINDER\n";
        GreezerParser.Report midnightReport = GreezerParser.parse(
                new StringReader(midnightRollover), 10128, epochMs(UTC, 2026, 12, 8, 6, 0, 0), UTC);
        assertNotNull(midnightReport);
        assertEquals(1, midnightReport.freezeCount());
        assertEquals(Long.valueOf(105_000L), midnightReport.maxFreezeDurationMs());
        assertFalse(midnightReport.netFreezeObserved());

        String yearRollover = "GreezerService dump:\n"
                + "  2026-12-31T23:58:00.000000 - FZ uid = 10128 pids = [5100, 5200] reason = SCREEN_OFF\n"
                + "  2027-01-01T00:02:00.000000 - THAW uid = 10128 pids = [5100, 5200] reason = SCREEN_ON\n";
        GreezerParser.Report yearReport = GreezerParser.parse(
                new StringReader(yearRollover), 10128, epochMs(UTC, 2027, 1, 1, 6, 0, 0), UTC);
        assertNotNull(yearReport);
        assertEquals(1, yearReport.freezeCount());
        assertEquals(Long.valueOf(240_000L), yearReport.maxFreezeDurationMs());
        assertFalse(yearReport.netFreezeObserved());
    }

    @Test
    public void filtersOutEventsOlderThan24HoursWhileKeepingRecognizedReport() throws IOException {
        long now = epochMs(UTC, 2026, 12, 8, 12, 0, 0);
        String dump = "  2026-12-05T10:00:00.000000 - FZ uid = 10128 pid = [5100] reason : sleep entry caller : 1 resCtrl:SENSOR|NET_SOCKET|NET_CHAIN\n"
                + "  2026-12-05T10:30:00.000000 - THAW uid = 10128 pid = [5100] reason : binder\n"
                + "  2026-12-07T11:50:00.000000 - FZ uid = 10128 pid = [5100] reason : sleep entry resCtrl:NET_SOCKET\n"
                + "  2026-12-07T11:59:59.999000 - THAW uid = 10128 pid = [5100] reason : binder\n";

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump), 10128, now, UTC);
        assertNotNull("Valid older greezer log should still return a zero-count report", report);
        assertEquals(0, report.freezeCount());
        assertNull(report.maxFreezeDurationMs());
        assertFalse(report.netFreezeObserved());
    }

    @Test
    public void clipsCrossBoundaryFreezeDurationTo24hWindowAndPropagatesNetFlag() throws IOException {
        long now = epochMs(UTC, 2026, 12, 8, 12, 0, 0);
        // Window starts at 2026-12-07T12:00:00Z. Freeze starts 3h earlier with NET_SOCKET|NET_CHAIN and thaws 45m inside window.
        String crossBoundary = "GreezerService dump:\n"
                + "  2026-12-07T09:00:00.000000 - FZ uid = 10128 pid = [ 5100 5142 ]  reason : sleep entry caller : 1 resCtrl:SENSOR|NET_SOCKET|NET_CHAIN|NET_WAKELOCK\n"
                + "  2026-12-07T12:45:00.000000 - THAW uid = 10128 pid = [ 5100 5142 ]  reason : binder\n";

        GreezerParser.Report report = GreezerParser.parse(new StringReader(crossBoundary), 10128, now, UTC);
        assertNotNull(report);
        assertEquals(1, report.freezeCount());
        assertEquals(Long.valueOf(45L * 60_000L), report.maxFreezeDurationMs());
        assertTrue(report.netFreezeObserved());

        // THAW exactly on the 24h left boundary has zero overlap inside the window and must not count.
        String exactBoundaryThaw = "GreezerService dump:\n"
                + "  2026-12-07T11:00:00.000000 - FZ uid = 10128 pid = [5100] resCtrl:NET_SOCKET\n"
                + "  2026-12-07T12:00:00.000000 - THAW uid = 10128 pid = [5100] reason : binder\n";
        GreezerParser.Report boundaryReport = GreezerParser.parse(new StringReader(exactBoundaryThaw), 10128, now, UTC);
        assertNotNull(boundaryReport);
        assertEquals(0, boundaryReport.freezeCount());
        assertNull(boundaryReport.maxFreezeDurationMs());
        assertFalse(boundaryReport.netFreezeObserved());

        // Pre-window FZ followed by an in-window FZ before THAW clamps total duration to windowStartMs.
        String preAndInWindowFz = "GreezerService dump:\n"
                + "  2026-12-07T11:30:00.000000 - FZ uid = 10128 pid = [5100] resCtrl:NET_CHAIN\n"
                + "  2026-12-07T12:10:00.000000 - FZ uid = 10128 pid = [5100] reason : sleep\n"
                + "  2026-12-07T12:20:00.000000 - THAW uid = 10128 pid = [5100] reason : binder\n";
        GreezerParser.Report mergedReport = GreezerParser.parse(new StringReader(preAndInWindowFz), 10128, now, UTC);
        assertNotNull(mergedReport);
        assertEquals(1, mergedReport.freezeCount());
        assertEquals(Long.valueOf(20L * 60_000L), mergedReport.maxFreezeDurationMs());
        assertTrue(mergedReport.netFreezeObserved());
    }

    @Test
    public void ignoresStalePreWindowOrphanOlderThan48HoursAndTrailingUnpairedPreWindowFz() throws IOException {
        long now = epochMs(UTC, 2026, 12, 8, 12, 0, 0);
        String staleOrphan = "GreezerService dump:\n"
                // 54 hours before now (> 48h preWindowFloorMs): must never pair with an in-window THAW.
                + "  2026-12-06T06:00:00.000000 - FZ uid = 10128 pid = [5100] resCtrl:NET_SOCKET\n"
                + "  2026-12-07T14:00:00.000000 - THAW uid = 10128 pid = [5100] reason : binder\n";
        GreezerParser.Report orphanReport = GreezerParser.parse(new StringReader(staleOrphan), 10128, now, UTC);
        assertNotNull(orphanReport);
        assertEquals(0, orphanReport.freezeCount());
        assertNull(orphanReport.maxFreezeDurationMs());
        assertFalse(orphanReport.netFreezeObserved());

        String unpairedPreWindow = "GreezerService dump:\n"
                // 26 hours before now with no subsequent THAW: must not fabricate a count or duration.
                + "  2026-12-07T10:00:00.000000 - FZ uid = 10128 pid = [5100] resCtrl:NET_SOCKET\n";
        GreezerParser.Report unpairedReport = GreezerParser.parse(new StringReader(unpairedPreWindow), 10128, now, UTC);
        assertNotNull(unpairedReport);
        assertEquals(0, unpairedReport.freezeCount());
        assertNull(unpairedReport.maxFreezeDurationMs());
        assertFalse(unpairedReport.netFreezeObserved());
    }

    @Test
    public void interpretsTimestampsInLocalNonUtcTimezoneAndHandlesDstTransitions() throws IOException {
        // Asia/Shanghai (+08:00): local 2026-12-07 13:59:59 is outside the 24h window ending 2026-12-08 14:00:00+08:00,
        // while 14:00:00 is right on the inclusive left boundary.
        ZoneId shanghai = ZoneId.of("Asia/Shanghai");
        long shanghaiNow = epochMs(shanghai, 2026, 12, 8, 14, 0, 0);
        String shanghaiDump = "GreezerService dump:\n"
                + "  2026-12-07T13:50:00.000000 - FZ uid = 10128 pid = [5100] resCtrl:NET_SOCKET\n"
                + "  2026-12-07T13:59:59.000000 - THAW uid = 10128 pid = [5100] reason : binder\n"
                + "  2026-12-07T14:00:00.000000 - FZ uid = 10128 pid = [5100] reason : sleep\n"
                + "  2026-12-07T14:05:00.000000 - THAW uid = 10128 pid = [5100] reason : binder\n";
        GreezerParser.Report shanghaiReport = GreezerParser.parse(
                new StringReader(shanghaiDump), 10128, shanghaiNow, shanghai);
        assertNotNull(shanghaiReport);
        assertEquals(1, shanghaiReport.freezeCount());
        assertEquals(Long.valueOf(300_000L), shanghaiReport.maxFreezeDurationMs());
        assertFalse(shanghaiReport.netFreezeObserved());

        // America/New_York spring-forward gap (2026-03-08 02:00 jumps to 03:00):
        // 01:50 EST to 03:10 EDT is 20 real minutes, and an in-gap timestamp 02:30 must not throw.
        ZoneId newYork = ZoneId.of("America/New_York");
        long springNow = epochMs(newYork, 2026, 3, 8, 12, 0, 0);
        String springGapDump = "GreezerService dump:\n"
                + "  2026-03-08T01:50:00.000000 - FZ uid = 10128 pid = [5100] reason : sleep\n"
                + "  2026-03-08T03:10:00.000000 - THAW uid = 10128 pid = [5100] reason : binder\n"
                + "  2026-03-08T02:30:00.000000 - FZ uid = 10128 pid = [5100] reason : sleep\n"
                + "  2026-03-08T03:35:00.000000 - THAW uid = 10128 pid = [5100] reason : binder\n";
        GreezerParser.Report springReport = GreezerParser.parse(
                new StringReader(springGapDump), 10128, springNow, newYork);
        assertNotNull(springReport);
        assertEquals(2, springReport.freezeCount());
        assertEquals(Long.valueOf(20L * 60_000L), springReport.maxFreezeDurationMs());

        // America/New_York fall-back overlap (2026-11-01 01:00-01:59 repeats):
        // apparent backward timestamp jump must stay safe and never yield a negative duration.
        long fallNow = epochMs(newYork, 2026, 11, 1, 12, 0, 0);
        String fallOverlapDump = "GreezerService dump:\n"
                + "  2026-11-01T01:50:00.000000 - FZ uid = 10128 pid = [5100] reason : sleep\n"
                + "  2026-11-01T01:10:00.000000 - THAW uid = 10128 pid = [5100] reason : binder\n";
        GreezerParser.Report fallReport = GreezerParser.parse(
                new StringReader(fallOverlapDump), 10128, fallNow, newYork);
        assertNotNull(fallReport);
        assertEquals(1, fallReport.freezeCount());
        assertNull(fallReport.maxFreezeDurationMs());
    }

    @Test
    public void handlesFutureSkewToleranceMalformedTimestampsAndUntimestampedFallback() throws IOException {
        long now = epochMs(UTC, 2026, 12, 8, 12, 0, 0);
        String skewAndMalformed = "GreezerService dump:\n"
                // +4 minutes ahead is within +5m tolerance -> counted.
                + "  2026-12-08T12:03:00.000 - FZ uid = 10128 pid = [5100] reason : sleep\n"
                + "  2026-12-08T12:04:00.000 - THAW uid = 10128 pid = [5100] reason : binder\n"
                // +10 minutes ahead exceeds tolerance -> ignored completely.
                + "  2026-12-08T12:10:00.000 - FZ uid = 10128 pid = [5100] resCtrl:NET_SOCKET\n"
                // Malformed calendar date -> ignored, must not fall back to untimestamped counting.
                + "  2026-02-30T12:00:00.000 - FZ uid = 10128 pid = [5100] resCtrl:NET_CHAIN\n"
                // Untimestamped line after timestamped events for same UID -> ignored.
                + "  FZ uid = 10128 pid = [5100] resCtrl:NET_SOCKET\n";
        GreezerParser.Report skewReport = GreezerParser.parse(
                new StringReader(skewAndMalformed), 10128, now, UTC);
        assertNotNull(skewReport);
        assertEquals(1, skewReport.freezeCount());
        assertEquals(Long.valueOf(60_000L), skewReport.maxFreezeDurationMs());
        assertFalse(skewReport.netFreezeObserved());

        // Untimestamped snapshot line BEFORE stale timestamped history must be discarded once timestamps appear.
        String untimestampedBeforeTimestamped = "GreezerService dump:\n"
                + "  FZ uid = 10128 pid = [5100] resCtrl:NET_SOCKET\n"
                + "  2026-12-06T10:00:00.000 - FZ uid = 10128 pid = [5100] reason : old\n"
                + "  2026-12-06T10:05:00.000 - THAW uid = 10128 pid = [5100] reason : old\n";
        GreezerParser.Report discardPreReport = GreezerParser.parse(
                new StringReader(untimestampedBeforeTimestamped), 10128, now, UTC);
        assertNotNull(discardPreReport);
        assertEquals(0, discardPreReport.freezeCount());
        assertNull(discardPreReport.maxFreezeDurationMs());
        assertFalse(discardPreReport.netFreezeObserved());

        // Cross-left-boundary rollback FZ carrying NET_SOCKET after an in-window FZ propagates net flag on in-window THAW
        // and ignores zero-duration exact-boundary THAW.
        String rollbackCrossBoundaryNet = "GreezerService dump:\n"
                + "  2026-12-07T12:01:00.000 - FZ uid = 10128 pid = [5100] reason : sleep\n"
                + "  2026-12-07T11:55:00.000 - FZ uid = 10128 pid = [5100] resCtrl:NET_SOCKET\n"
                + "  2026-12-07T12:05:00.000 - THAW uid = 10128 pid = [5100] reason : binder\n";
        GreezerParser.Report rollbackNetReport = GreezerParser.parse(
                new StringReader(rollbackCrossBoundaryNet), 10128, now, UTC);
        assertNotNull(rollbackNetReport);
        assertEquals(1, rollbackNetReport.freezeCount());
        assertEquals(Long.valueOf(5L * 60_000L), rollbackNetReport.maxFreezeDurationMs());
        assertTrue(rollbackNetReport.netFreezeObserved());

        String rollbackExactBoundaryThaw = "GreezerService dump:\n"
                + "  2026-12-07T12:01:00.000 - FZ uid = 10128 pid = [5100] reason : sleep\n"
                + "  2026-12-07T11:55:00.000 - FZ uid = 10128 pid = [5100] resCtrl:NET_SOCKET\n"
                + "  2026-12-07T12:00:00.000 - THAW uid = 10128 pid = [5100] reason : binder\n";
        GreezerParser.Report boundaryZeroReport = GreezerParser.parse(
                new StringReader(rollbackExactBoundaryThaw), 10128, now, UTC);
        assertNotNull(boundaryZeroReport);
        assertEquals(1, boundaryZeroReport.freezeCount());
        assertNull(boundaryZeroReport.maxFreezeDurationMs());
        assertFalse(boundaryZeroReport.netFreezeObserved());

        // Legacy/snapshot dump with no timestamps at all still falls back cleanly.
        String untimestampedOnly = "GreezerService dump:\n"
                + "  FZ uid = 10128 pid = [5100] resCtrl:NET_CHAIN\n"
                + "  THAW uid = 10128 pid = [5100] reason : binder\n";
        GreezerParser.Report fallbackReport = GreezerParser.parse(
                new StringReader(untimestampedOnly), 10128, now, UTC);
        assertNotNull(fallbackReport);
        assertEquals(1, fallbackReport.freezeCount());
        assertNull(fallbackReport.maxFreezeDurationMs());
        assertTrue(fallbackReport.netFreezeObserved());
    }

    @Test
    public void defaultTwoArgOverloadUsesCurrentLocalClock() throws IOException {
        ZoneId local = ZoneId.systemDefault();
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS");
        ZonedDateTime now = ZonedDateTime.now(local).withNano(0);
        ZonedDateTime fzTime = now.minusMinutes(10);
        ZonedDateTime thawTime = now.minusMinutes(5);
        ZonedDateTime staleTime = now.minusHours(30);
        String dump = "GreezerService dump:\n"
                + "  " + fmt.format(staleTime) + " - FZ uid = 10128 pid = [5100] reason : old\n"
                + "  " + fmt.format(staleTime.plusMinutes(2)) + " - THAW uid = 10128 pid = [5100] reason : old\n"
                + "  " + fmt.format(fzTime) + " - FZ uid = 10128 pid = [5100] resCtrl:NET_SOCKET\n"
                + "  " + fmt.format(thawTime) + " - THAW uid = 10128 pid = [5100] reason : binder\n";

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump), 10128);
        assertNotNull(report);
        assertEquals(1, report.freezeCount());
        if (fzTime.getOffset().equals(thawTime.getOffset())) {
            assertEquals(Long.valueOf(300_000L), report.maxFreezeDurationMs());
        }
        assertTrue(report.netFreezeObserved());
    }

    @Test
    public void clockAndZoneConsistencyRejectsDriftZoneChangeAndOverflow() {
        ZoneId shanghai = ZoneId.of("Asia/Shanghai");
        ZoneId tokyo = ZoneId.of("Asia/Tokyo");
        assertTrue(SystemPushDiagnostics.isClockAndZoneConsistent(
                10_000L, 1_700_000_000_000L, shanghai,
                15_000L, 1_700_000_006_500L, shanghai));
        assertFalse(SystemPushDiagnostics.isClockAndZoneConsistent(
                10_000L, 1_700_000_000_000L, shanghai,
                15_000L, 1_700_000_008_000L, shanghai));
        assertFalse(SystemPushDiagnostics.isClockAndZoneConsistent(
                10_000L, 1_700_000_000_000L, shanghai,
                15_000L, 1_700_000_005_000L, tokyo));
        assertFalse(SystemPushDiagnostics.isClockAndZoneConsistent(
                10_000L, 1_700_000_000_000L, shanghai,
                9_000L, 1_700_000_000_000L, shanghai));
        assertFalse(SystemPushDiagnostics.isClockAndZoneConsistent(
                0L, Long.MIN_VALUE, shanghai,
                1_000L, Long.MAX_VALUE, shanghai));
    }

    @Test
    public void extractsCurrentlyFrozenUidsFromFrozenProcessesHeaderAndRegularFzThawHistory() throws IOException {
        long now = Instant.parse("2026-12-10T04:00:00Z").toEpochMilli();
        String dump = "Settings:\n"
                + "  enable=true (persist.sys.powmillet.enable)\n"
                + "Frozen processes:[15303, 14810, 5100, 6200, 7300]\n"
                + "Greezer History :\n"
                + "  2026-12-08T10:00:00.000000 - FZ uid = 10320 pid = [ 15303 14810 ]  reason : screen_off caller : 1 resCtrl:SENSOR|NET_SOCKET\n"
                + "  2026-12-10T02:00:00.000000 - FZ uid = 10329 pid = [5100, 5142] reason : screen_off caller : 1\n"
                + "  2026-12-10T02:05:00.000000 - FZ uid = 10352 pid = 6200 reason : from system caller : 1\n"
                + "  2026-12-10T02:10:00.000000 - FZ uid = 10098 pid = [ 7300 ] reason : tobg caller : 1\n"
                + "  2026-12-10T02:15:00.000000 - THAW uid = 10098 pid = [ 7300 ] reason : activity_start caller : 1\n"
                + "  2026-12-10T02:20:00.000000 - FZ uid = 10423 pid = [ 8888 ] reason : tobg caller : 1\n";

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump), 10128, now, UTC);
        assertNotNull(report);
        assertEquals(0, report.freezeCount());
        assertEquals(new HashSet<>(Arrays.asList(10320, 10329, 10352)), report.currentlyFrozenUids());
        assertTrue(report.isUidCurrentlyFrozen(10320));
        assertTrue(report.isUidCurrentlyFrozen(10329));
        assertTrue(report.isUidCurrentlyFrozen(10352));
        assertFalse(report.isUidCurrentlyFrozen(10098));
        assertFalse(report.isUidCurrentlyFrozen(10423));
        assertFalse(report.isUidCurrentlyFrozen(-1));
    }

    @Test
    public void tracksClosedLmFreezeVictimsWhileIgnoringUnclosedTransientLaunchModeWindow() throws IOException {
        long now = Instant.parse("2026-12-10T04:00:00Z").toEpochMilli();
        String dump = "Settings:\n"
                + "  enable=true\n"
                + "Frozen processes:[27618, 28034, 30001, 31001]\n"
                + "Greezer History :\n"
                + "  2026-12-10T03:00:00.000000 - FZ uid = 10183 pid = [ 27618 28034 ] reason : tobg caller : 1\n"
                + "  2026-12-10T03:01:00.000000 - THAW uid = 10183 pid = [ 27618 28034 ] reason : binder caller : 1000\n"
                + "  2026-12-10T03:02:00.000000 - FZ uid = 10329 pid = [ 30001 ] reason : tobg caller : 1\n"
                + "  2026-12-10T03:03:00.000000 - THAW uid = 10329 pid = [ 30001 ] reason : broadcast caller : 1000\n"
                + "  2026-12-10T03:04:00.000000 - FZ uid = 10457 pid = [ 31001 ] reason : screen_off caller : 1\n"
                + "  2026-12-10T03:05:00.000000 - LM FZ [10494] uid = [ 10183 10329 ]\n"
                + "  2026-12-10T03:05:03.000000 - LM timeout THAW uid = [ 10329 ]\n"
                + "  2026-12-10T03:59:59.000000 - LM FZ [10494] uid = [ 10329 10457 ]\n";

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump), 10128, now, UTC);
        assertNotNull(report);
        assertEquals(new HashSet<>(Arrays.asList(10183, 10457)), report.currentlyFrozenUids());
        assertTrue(report.isUidCurrentlyFrozen(10183));
        assertTrue(report.isUidCurrentlyFrozen(10457));
        assertFalse(report.isUidCurrentlyFrozen(10329));
    }

    @Test
    public void clearsPidOwnershipOnDiedUidAndHandlesPidReuseAcrossUidsAndPartialMultiProcessThaw() throws IOException {
        long now = Instant.parse("2026-12-10T04:00:00Z").toEpochMilli();
        String dump = "Settings:\n"
                + "  enable=true\n"
                + "Frozen processes:[16454, 22001, 33001, 33002]\n"
                + "Greezer History :\n"
                + "  2026-12-10T01:00:00.000000 - FZ uid = 10274 pid = [ 16454 ] reason : tobg caller : 1\n"
                + "  2026-12-10T01:10:00.000000 - Died uid = 10274\n"
                + "  2026-12-10T01:20:00.000000 - FZ uid = 10400 pid = [ 22001 ] reason : tobg caller : 1\n"
                + "  2026-12-10T01:30:00.000000 - FZ uid = 10401 pid = [ 22001 ] reason : new process caller : 1\n"
                + "  2026-12-10T01:40:00.000000 - FZ uid = 10500 pid = [ 33001 33002 ] reason : tobg caller : 1\n"
                + "  2026-12-10T01:45:00.000000 - THAW uid = 10500 pid = [ 33001 ] reason : binder caller : 1000\n";

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump), 10128, now, UTC);
        assertNotNull(report);
        assertEquals(new HashSet<>(Arrays.asList(10401, 10500)), report.currentlyFrozenUids());
        assertFalse(report.isUidCurrentlyFrozen(10274));
        assertFalse(report.isUidCurrentlyFrozen(10400));
        assertTrue(report.isUidCurrentlyFrozen(10401));
        assertTrue(report.isUidCurrentlyFrozen(10500));
    }

    @Test
    public void returnsEmptyCurrentlyFrozenUidsWhenHeaderMissingEmptyOrUnmapped() throws IOException {
        long now = Instant.parse("2026-12-10T04:00:00Z").toEpochMilli();
        String missingHeader = "Greezer History :\n"
                + "  2026-12-10T03:00:00.000000 - FZ uid = 10320 pid = [ 5100 ] reason : tobg caller : 1\n";
        GreezerParser.Report missing = GreezerParser.parse(new StringReader(missingHeader), 10128, now, UTC);
        assertNotNull(missing);
        assertTrue(missing.currentlyFrozenUids().isEmpty());

        String emptyHeader = "Frozen processes:[]\n"
                + "Greezer History :\n"
                + "  2026-12-10T03:00:00.000000 - FZ uid = 10320 pid = [ 5100 ] reason : tobg caller : 1\n";
        GreezerParser.Report empty = GreezerParser.parse(new StringReader(emptyHeader), 10128, now, UTC);
        assertNotNull(empty);
        assertTrue(empty.currentlyFrozenUids().isEmpty());

        String unmappedHeader = "Frozen processes:[99999]\n"
                + "Greezer History :\n"
                + "  2026-12-10T03:00:00.000000 - FZ uid = 10320 pid = [ 5100 ] reason : tobg caller : 1\n";
        GreezerParser.Report unmapped = GreezerParser.parse(new StringReader(unmappedHeader), 10128, now, UTC);
        assertNotNull(unmapped);
        assertTrue(unmapped.currentlyFrozenUids().isEmpty());
    }

    @Test
    public void reportRecordEqualityIncludesCurrentlyFrozenUidsAndBackwardCompatConstructorDefaultsEmpty() {
        GreezerParser.Report legacy = new GreezerParser.Report(2, 60_000L, true);
        assertTrue(legacy.currentlyFrozenUids().isEmpty());
        GreezerParser.Report withFrozen = new GreezerParser.Report(
                2, 60_000L, true, Collections.singleton(10320));
        assertNotEquals(legacy, withFrozen);
        assertTrue(withFrozen.isUidCurrentlyFrozen(10320));
        assertFalse(legacy.isUidCurrentlyFrozen(10320));
    }

    @Test
    public void reasonContainingLmDoesNotBypassRegularFzOrThawEventParsing() throws IOException {
        long now = Instant.parse("2026-12-10T04:00:00Z").toEpochMilli();
        String dump = "Settings:\n"
                + "  enable=true\n"
                + "Frozen processes:[5100, 6200]\n"
                + "Greezer History :\n"
                + "  2026-12-10T03:00:00.000000 - FZ uid = 10312 pid = [ 5100 ] reason : tobg caller : 1\n"
                + "  2026-12-10T03:01:00.000000 - THAW uid = 10312 pid = [ 5100 ] reason : LM finish caller : 1000\n"
                + "  2026-12-10T03:02:00.000000 - FZ uid = 10350 pid = [ 6200 ] reason : LM screen_off caller : 1\n";

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump), 10128, now, UTC);
        assertNotNull(report);
        assertFalse(report.isUidCurrentlyFrozen(10312));
        assertTrue(report.isUidCurrentlyFrozen(10350));

        // Tab-delimited LM FZ / LM THAW lines must match the same prefilter as space-delimited lines.
        String tabLmDump = "Settings:\n"
                + "  enable=true\n"
                + "Frozen processes:[27618, 30001]\n"
                + "Greezer History :\n"
                + "  2026-12-10T03:00:00.000000 - FZ uid = 10183 pid = [ 27618 ] reason : tobg caller : 1\n"
                + "  2026-12-10T03:01:00.000000 - THAW uid = 10183 pid = [ 27618 ] reason : binder caller : 1000\n"
                + "  2026-12-10T03:02:00.000000 - FZ uid = 10329 pid = [ 30001 ] reason : tobg caller : 1\n"
                + "  2026-12-10T03:03:00.000000 - THAW uid = 10329 pid = [ 30001 ] reason : binder caller : 1000\n"
                + "  2026-12-10T03:05:00.000000 - LM\tFZ\t[10494]\tuid = [ 10183 10329 ]\n"
                + "  2026-12-10T03:05:03.000000 - LM\ttimeout\tTHAW\tuid = [ 10329 ]\n";
        GreezerParser.Report tabReport = GreezerParser.parse(new StringReader(tabLmDump), 10128, now, UTC);
        assertNotNull(tabReport);
        assertTrue(tabReport.isUidCurrentlyFrozen(10183));
        assertFalse(tabReport.isUidCurrentlyFrozen(10329));
    }

    @Test
    public void dropsCurrentlyFrozenAttributionWhenTruncatedEventLineCouldCorruptPidWhilePreservingGmsHistory()
            throws IOException {
        long now = Instant.parse("2026-12-10T04:00:00Z").toEpochMilli();
        // Construct a line that overflows MAX_LINE_CHARS right inside "pid = 12345" -> "pid = 1234".
        String prefix = "  2026-12-10T03:10:00.000000 - FZ uid = 10999 ";
        String suffix = " pid = 12345 reason : overflow";
        int padLen = GreezerParser.MAX_LINE_CHARS - prefix.length() - " pid = 1234".length();
        StringBuilder padded = new StringBuilder(prefix);
        for (int i = 0; i < padLen; i++) padded.append('x');
        padded.append(suffix);

        String dump = "Settings:\n"
                + "  enable=true\n"
                + "Frozen processes:[1234, 7777]\n"
                + "Greezer History :\n"
                + "  2026-12-10T03:00:00.000000 - FZ uid = 10128 pid = [ 7777 ] resCtrl:NET_SOCKET\n"
                + "  2026-12-10T03:05:00.000000 - THAW uid = 10128 pid = [ 7777 ] reason : binder\n"
                + padded + "\n";

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump), 10128, now, UTC);
        assertNotNull(report);
        assertTrue("Truncated event line must clear current frozen UID attribution",
                report.currentlyFrozenUids().isEmpty());
        assertEquals("Independent GMS 24h freeze count must remain intact", 1, report.freezeCount());
        assertEquals(Long.valueOf(5L * 60_000L), report.maxFreezeDurationMs());
        assertTrue(report.netFreezeObserved());

        // Truncated Frozen processes header also clears current frozen UID attribution safely.
        StringBuilder hugeHeader = new StringBuilder("Frozen processes:[");
        for (int i = 1; i <= 900; i++) {
            if (i > 1) hugeHeader.append(", ");
            hugeHeader.append(10000 + i);
        }
        hugeHeader.append("]\n");
        String truncatedHeaderDump = hugeHeader
                + "Greezer History :\n"
                + "  2026-12-10T03:00:00.000000 - FZ uid = 10128 pid = [ 10001 ] reason : sleep\n"
                + "  2026-12-10T03:01:00.000000 - THAW uid = 10128 pid = [ 10001 ] reason : binder\n";
        GreezerParser.Report headerTrunc = GreezerParser.parse(
                new StringReader(truncatedHeaderDump), 10128, now, UTC);
        assertNotNull(headerTrunc);
        assertTrue(headerTrunc.currentlyFrozenUids().isEmpty());
        assertEquals(1, headerTrunc.freezeCount());
    }

    @Test
    public void parseMultiUidTracksMultipleTargetUidsInSinglePass() throws IOException {
        long now = Instant.parse("2026-12-10T04:00:00Z").toEpochMilli();
        String dump = "Settings:\n"
                + "  enable=true\n"
                + "Frozen processes:[5100]\n"
                + "Greezer History :\n"
                + "  2026-12-10T02:00:00.000000 - FZ uid = 10228 pid = [ 4000 ] resCtrl:NET_SOCKET\n"
                + "  2026-12-10T02:05:00.000000 - THAW uid = 10228 pid = [ 4000 ] reason : binder\n"
                + "  2026-12-10T03:00:00.000000 - FZ uid = 10294 pid = [ 5100 ] reason : tobg\n"
                + "  2026-12-10T03:10:00.000000 - THAW uid = 10294 pid = [ 5100 ] reason : broadcast\n"
                + "  2026-12-10T03:20:00.000000 - FZ uid = 10294 pid = [ 5100 ] resCtrl:NET_CHAIN\n";

        GreezerParser.MultiUidReport multi = GreezerParser.parseMultiUid(
                new StringReader(dump),
                new HashSet<>(Arrays.asList(10228, 10294, 10183)),
                now,
                UTC);
        assertNotNull(multi);
        assertEquals(1, multi.statsForUid(10228).freezeCount());
        assertEquals(Long.valueOf(300_000L), multi.statsForUid(10228).maxFreezeDurationMs());
        assertTrue(multi.statsForUid(10228).netFreezeObserved());
        assertFalse(multi.isUidCurrentlyFrozen(10228));

        assertEquals(2, multi.statsForUid(10294).freezeCount());
        assertEquals(Long.valueOf(600_000L), multi.statsForUid(10294).maxFreezeDurationMs());
        assertTrue(multi.statsForUid(10294).netFreezeObserved());
        assertTrue(multi.isUidCurrentlyFrozen(10294));

        assertEquals(0, multi.statsForUid(10183).freezeCount());
        assertFalse(multi.isUidCurrentlyFrozen(10183));
    }
}

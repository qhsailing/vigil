package com.vigil.app;

import java.io.IOException;
import java.io.StringReader;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class GreezerParserTest {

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

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump), 10128);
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

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump), 10128);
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

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump), 10128);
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

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump.toString()), 10128);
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

        GreezerParser.Report report = GreezerParser.parse(new StringReader(dump), 10128);
        assertNotNull(report);
        assertEquals(0, report.freezeCount());
        assertNull(report.maxFreezeDurationMs());
        assertFalse(report.netFreezeObserved());
    }

    @Test
    public void returnsNullOnMissingServicePermissionDenialTimeoutOrEmpty() throws IOException {
        assertNull(GreezerParser.parse(new StringReader("Can't find service: greezer\n"), 10128));
        assertNull(GreezerParser.parse(new StringReader("Permission Denial: can't dump greezer\n"), 10128));
        assertNull(GreezerParser.parse(new StringReader("GreezerService dump:\n*** SERVICE 'greezer' DUMP TIMEOUT (3000ms) ***\n"), 10128));
        assertNull(GreezerParser.parse(new StringReader("   \n\n"), 10128));
        assertNull(GreezerParser.parse(new StringReader("Unexpected diagnostic message without markers\n"), 10128));
        assertNull(GreezerParser.parse(new StringReader("GreezerService dump:\n"), -1));
    }

    @Test
    public void handlesRollbackBetweenConsecutiveFreezesRolloverIsoTimestampAndPidArrays() throws IOException {
        String rollbackBetweenFz = "Greezer history:\n"
                + "  2026-12-07 11:00:00.000 - FZ uid = 10128 pid = 5100 reason = SCREEN_OFF\n"
                + "  2026-12-07 10:55:00.000 - FZ uid = 10128 pid = [5100, 5142] reason = NET_SOCKET\n"
                + "  2026-12-07 10:56:00.000 - THAW uid = 10128 pid = [5100, 5142] reason = BINDER\n";
        GreezerParser.Report rollbackReport = GreezerParser.parse(new StringReader(rollbackBetweenFz), 10128);
        assertNotNull(rollbackReport);
        assertEquals(2, rollbackReport.freezeCount());
        assertEquals(Long.valueOf(60_000L), rollbackReport.maxFreezeDurationMs());
        assertTrue(rollbackReport.netFreezeObserved());

        String midnightAndYearRollover = "GreezerService dump:\n"
                + "  2026-12-07T23:59:30.000 - FZ uid = 10128 pid = [5100] reason = SCREEN_OFF\n"
                + "  2026-12-08T00:01:15.000 - THAW uid = 10128 pid = [5100] reason = BINDER\n"
                + "  2026-12-31T23:58:00.000000 - FZ uid = 10128 pids = [5100, 5200] reason = SCREEN_OFF\n"
                + "  2027-01-01T00:02:00.000000 - THAW uid = 10128 pids = [5100, 5200] reason = SCREEN_ON\n";
        GreezerParser.Report rolloverReport = GreezerParser.parse(new StringReader(midnightAndYearRollover), 10128);
        assertNotNull(rolloverReport);
        assertEquals(2, rolloverReport.freezeCount());
        assertEquals(Long.valueOf(240_000L), rolloverReport.maxFreezeDurationMs());
        assertFalse(rolloverReport.netFreezeObserved());
    }
}

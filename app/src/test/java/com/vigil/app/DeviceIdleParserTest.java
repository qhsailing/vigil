package com.vigil.app;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import org.junit.Test;
import static org.junit.Assert.*;

public class DeviceIdleParserTest {

    @Test
    public void parsesHyperOsShortenedDeepDozeConstants() throws IOException {
        String dump = "  Settings:\n"
                + "    light_after_inactive_to=+3m0s0ms\n"
                + "    inactive_to=+15s0ms\n"
                + "    sensing_to=+15s0ms\n"
                + "    locating_to=+5s0ms\n"
                + "    location_accuracy=20.0m\n"
                + "    motion_inactive_to=+10m0s0ms\n"
                + "    idle_after_inactive_to=+15s0ms\n"
                + "  Whitelist (except idle) system apps:\n"
                + "    com.google.android.gms\n";

        DeviceIdleParser.DeepDozeInfo info = DeviceIdleParser.parse(new StringReader(dump));
        assertNotNull(info);
        assertEquals(15_000L, info.inactiveToMs());
        assertEquals(15_000L, info.sensingToMs());
        assertEquals(5_000L, info.locatingToMs());
        assertEquals(15_000L, info.idleAfterInactiveToMs());
        assertEquals(50_000L, info.entryDelayMs());
        assertTrue(info.isAggressive());
    }

    @Test
    public void parsesAospStandardConstantsAndChecksFiveMinuteBoundary() throws IOException {
        String aosp = "  Settings:\n"
                + "    inactive_to=+30m0s0ms\n"
                + "    sensing_to=+4m0s0ms\n"
                + "    locating_to=+30s0ms\n"
                + "    idle_after_inactive_to=+30m0s0ms\n"
                + "  Idling history:\n"
                + "    normal: -10m\n";

        DeviceIdleParser.DeepDozeInfo info = DeviceIdleParser.parse(new StringReader(aosp));
        assertNotNull(info);
        assertEquals(3_870_000L, info.entryDelayMs());
        assertFalse(info.isAggressive());

        DeviceIdleParser.DeepDozeInfo justUnder = new DeviceIdleParser.DeepDozeInfo(
                100_000L, 100_000L, 50_000L, 49_999L);
        assertEquals(299_999L, justUnder.entryDelayMs());
        assertTrue(justUnder.isAggressive());

        DeviceIdleParser.DeepDozeInfo exactBoundary = new DeviceIdleParser.DeepDozeInfo(
                100_000L, 100_000L, 50_000L, 50_000L);
        assertEquals(300_000L, exactBoundary.entryDelayMs());
        assertFalse(exactBoundary.isAggressive());
    }

    @Test
    public void stopsReadingImmediatelyAtSettingsBoundary() throws IOException {
        final String[] lines = {
                "  Settings:\n",
                "    inactive_to=+15s0ms\n",
                "    sensing_to=+15s0ms\n",
                "    locating_to=+5s0ms\n",
                "    idle_after_inactive_to=+15s0ms\n",
                "  Idling history:\n",
                "    POISON_LINE_MUST_NOT_BE_READ\n"
        };
        Reader guardedReader = new Reader() {
            private int idx;

            @Override
            public int read(char[] cbuf, int off, int len) throws IOException {
                if (idx >= lines.length) return -1;
                if (idx == lines.length - 1) {
                    throw new IOException("Parser read past Idling history boundary");
                }
                String line = lines[idx++];
                int n = Math.min(len, line.length());
                line.getChars(0, n, cbuf, off);
                return n;
            }

            @Override
            public void close() { }
        };

        DeviceIdleParser.DeepDozeInfo info = DeviceIdleParser.parse(guardedReader);
        assertNotNull(info);
        assertEquals(50_000L, info.entryDelayMs());
    }

    @Test
    public void parsesDurationFormatsAndRejectsInvalidOrDuplicateSettings() throws IOException {
        assertEquals(Long.valueOf(0L), DeviceIdleParser.parseDurationMillis("0"));
        assertEquals(Long.valueOf(0L), DeviceIdleParser.parseDurationMillis("+0"));
        assertEquals(Long.valueOf(500L), DeviceIdleParser.parseDurationMillis("+500ms"));
        assertEquals(Long.valueOf(3_600_000L), DeviceIdleParser.parseDurationMillis("+1h0m0s0ms"));
        assertEquals(Long.valueOf(93_784_500L), DeviceIdleParser.parseDurationMillis("+1d2h3m4s500ms"));

        assertNull(DeviceIdleParser.parseDurationMillis(null));
        assertNull(DeviceIdleParser.parseDurationMillis(""));
        assertNull(DeviceIdleParser.parseDurationMillis("+"));
        assertNull(DeviceIdleParser.parseDurationMillis("-15s0ms"));
        assertNull(DeviceIdleParser.parseDurationMillis("+15x"));
        assertNull(DeviceIdleParser.parseDurationMillis("+999999999999999d"));

        String duplicateKey = "  Settings:\n"
                + "    inactive_to=+15s0ms\n"
                + "    inactive_to=+15s0ms\n"
                + "    sensing_to=+15s0ms\n"
                + "    locating_to=+5s0ms\n"
                + "    idle_after_inactive_to=+15s0ms\n";
        assertNull(DeviceIdleParser.parse(new StringReader(duplicateKey)));

        String missingKey = "  Settings:\n"
                + "    inactive_to=+15s0ms\n"
                + "    sensing_to=+15s0ms\n"
                + "    idle_after_inactive_to=+15s0ms\n";
        assertNull(DeviceIdleParser.parse(new StringReader(missingKey)));
    }

    @Test
    public void returnsNullOnErrorsOrMissingSettingsBlock() throws IOException {
        assertNull(DeviceIdleParser.parse(new StringReader("Permission Denial: can't dump deviceidle\n")));
        assertNull(DeviceIdleParser.parse(new StringReader("*** SERVICE 'deviceidle' DUMP TIMEOUT (3000ms) ***\n")));
        assertNull(DeviceIdleParser.parse(new StringReader("Can't find service: deviceidle\n")));
        assertNull(DeviceIdleParser.parse(new StringReader("  mState=ACTIVE\n  mLightState=ACTIVE\n")));
        assertNull(DeviceIdleParser.parse(new StringReader("")));
    }

    @Test
    public void parseWithBoundaryDistinguishesExplicitSectionEndFromEof() throws IOException {
        String withBoundary = "  Settings:\n"
                + "    inactive_to=+15s0ms\n"
                + "    sensing_to=+15s0ms\n"
                + "    locating_to=+5s0ms\n"
                + "    idle_after_inactive_to=+15s0ms\n"
                + "  Idling history:\n"
                + "    normal: -10m\n";
        DeviceIdleParser.ParseOutcome bounded = DeviceIdleParser.parseWithBoundary(new StringReader(withBoundary));
        assertNotNull(bounded);
        assertNotNull(bounded.info());
        assertEquals(50_000L, bounded.info().entryDelayMs());
        assertTrue(bounded.stoppedAtBoundary());

        String eofWithoutBoundary = "  Settings:\n"
                + "    inactive_to=+15s0ms\n"
                + "    sensing_to=+15s0ms\n"
                + "    locating_to=+5s0ms\n"
                + "    idle_after_inactive_to=+15s0ms\n";
        DeviceIdleParser.ParseOutcome eof = DeviceIdleParser.parseWithBoundary(new StringReader(eofWithoutBoundary));
        assertNotNull(eof);
        assertNotNull(eof.info());
        assertEquals(50_000L, eof.info().entryDelayMs());
        assertFalse(eof.stoppedAtBoundary());
    }
}

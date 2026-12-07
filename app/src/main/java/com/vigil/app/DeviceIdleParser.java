package com.vigil.app;

import java.io.IOException;
import java.io.Reader;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dependency-free early-stopping parser for the {@code Settings:} block of {@code dumpsys deviceidle}.
 * Stops reading as soon as {@code Settings:} ends (e.g. at {@code Idling history:} or {@code Whitelist}).
 */
final class DeviceIdleParser {
    static final int MAX_LINE_CHARS = 4096;
    static final int MAX_LINES = 2000;

    private static final Pattern DURATION = Pattern.compile(
            "^\\+?(?:(\\d+)d)?(?:(\\d+)h)?(?:(\\d+)m(?!s))?(?:(\\d+)s)?(?:(\\d+)ms)?$");

    record DeepDozeInfo(
            long inactiveToMs,
            long sensingToMs,
            long locatingToMs,
            long idleAfterInactiveToMs) {
        static final long AGGRESSIVE_THRESHOLD_MS = 5L * 60_000L;

        long entryDelayMs() {
            return inactiveToMs + sensingToMs + locatingToMs + idleAfterInactiveToMs;
        }

        boolean isAggressive() {
            return entryDelayMs() < AGGRESSIVE_THRESHOLD_MS;
        }
    }

    record ParseOutcome(DeepDozeInfo info, boolean stoppedAtBoundary) { }

    private DeviceIdleParser() { }

    static DeepDozeInfo parse(Reader reader) throws IOException {
        ParseOutcome outcome = parseWithBoundary(reader);
        return outcome == null ? null : outcome.info();
    }

    static ParseOutcome parseWithBoundary(Reader reader) throws IOException {
        if (reader == null) return null;
        LineReader lines = new LineReader(reader);
        boolean inSettings = false;
        boolean stoppedAtBoundary = false;
        int settingsIndent = -1;
        Long inactiveTo = null;
        Long sensingTo = null;
        Long locatingTo = null;
        Long idleAfterInactiveTo = null;
        int lineCount = 0;

        String line;
        while ((line = lines.readLine()) != null) {
            lineCount++;
            if (lineCount > MAX_LINES) return null;
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;

            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (isErrorLine(lower)) return null;

            int indent = leadingIndent(line);
            if (!inSettings) {
                if ("Settings:".equals(trimmed)) {
                    inSettings = true;
                    settingsIndent = indent;
                }
                continue;
            }

            if (trimmed.startsWith("Idling history")
                    || trimmed.startsWith("Whitelist")
                    || trimmed.endsWith(":")
                    || (indent <= settingsIndent && !trimmed.contains("="))) {
                stoppedAtBoundary = true;
                break;
            }

            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            String key = trimmed.substring(0, eq).trim();
            String value = trimmed.substring(eq + 1).trim();
            switch (key) {
                case "inactive_to":
                    if (inactiveTo != null) return null;
                    inactiveTo = parseDurationMillis(value);
                    if (inactiveTo == null) return null;
                    break;
                case "sensing_to":
                    if (sensingTo != null) return null;
                    sensingTo = parseDurationMillis(value);
                    if (sensingTo == null) return null;
                    break;
                case "locating_to":
                    if (locatingTo != null) return null;
                    locatingTo = parseDurationMillis(value);
                    if (locatingTo == null) return null;
                    break;
                case "idle_after_inactive_to":
                    if (idleAfterInactiveTo != null) return null;
                    idleAfterInactiveTo = parseDurationMillis(value);
                    if (idleAfterInactiveTo == null) return null;
                    break;
                default:
                    break;
            }
        }

        if (inactiveTo == null || sensingTo == null || locatingTo == null || idleAfterInactiveTo == null) {
            return null;
        }
        try {
            long total = Math.addExact(inactiveTo, sensingTo);
            total = Math.addExact(total, locatingTo);
            Math.addExact(total, idleAfterInactiveTo);
        } catch (ArithmeticException overflow) {
            return null;
        }
        return new ParseOutcome(
                new DeepDozeInfo(inactiveTo, sensingTo, locatingTo, idleAfterInactiveTo),
                stoppedAtBoundary);
    }

    static Long parseDurationMillis(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        if ("0".equals(s) || "+0".equals(s)) return 0L;
        Matcher m = DURATION.matcher(s);
        if (!m.matches()) return null;
        String days = m.group(1);
        String hours = m.group(2);
        String minutes = m.group(3);
        String seconds = m.group(4);
        String millis = m.group(5);
        if (days == null && hours == null && minutes == null && seconds == null && millis == null) {
            return null;
        }
        try {
            long total = 0L;
            if (days != null) total = Math.addExact(total, Math.multiplyExact(Long.parseLong(days), 86_400_000L));
            if (hours != null) total = Math.addExact(total, Math.multiplyExact(Long.parseLong(hours), 3_600_000L));
            if (minutes != null) total = Math.addExact(total, Math.multiplyExact(Long.parseLong(minutes), 60_000L));
            if (seconds != null) total = Math.addExact(total, Math.multiplyExact(Long.parseLong(seconds), 1_000L));
            if (millis != null) total = Math.addExact(total, Long.parseLong(millis));
            return total;
        } catch (NumberFormatException | ArithmeticException invalid) {
            return null;
        }
    }

    private static boolean isErrorLine(String lower) {
        return lower.contains("can't find service")
                || lower.contains("no services match")
                || lower.contains("permission denial")
                || lower.contains("permission denied")
                || lower.contains("securityexception")
                || lower.contains("dump timeout")
                || lower.contains("timed out")
                || lower.contains("failure while dumping");
    }

    private static int leadingIndent(String line) {
        int i = 0;
        int len = line.length();
        while (i < len && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        return i;
    }

    private static final class LineReader {
        private final Reader reader;
        private final char[] buf = new char[1024];
        private int pos;
        private int len;
        private boolean eof;

        LineReader(Reader reader) {
            this.reader = reader;
        }

        String readLine() throws IOException {
            if (eof && pos >= len) return null;
            StringBuilder out = new StringBuilder(128);
            boolean overflow = false;
            boolean sawAny = false;
            while (true) {
                if (pos >= len) {
                    int n = reader.read(buf, 0, buf.length);
                    if (n < 0) {
                        eof = true;
                        return sawAny ? out.toString() : null;
                    }
                    pos = 0;
                    len = n;
                    if (n == 0) continue;
                }
                while (pos < len) {
                    char ch = buf[pos++];
                    sawAny = true;
                    if (ch == '\n') {
                        int outLen = out.length();
                        if (outLen > 0 && out.charAt(outLen - 1) == '\r') {
                            out.setLength(outLen - 1);
                        }
                        return out.toString();
                    }
                    if (!overflow) {
                        if (out.length() < MAX_LINE_CHARS) {
                            out.append(ch);
                        } else {
                            overflow = true;
                        }
                    }
                }
            }
        }
    }
}

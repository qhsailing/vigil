package com.vigil.app;

import java.io.IOException;
import java.io.Reader;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dependency-free streaming parser for HyperOS {@code dumpsys greezer} output.
 * Extracts rolling 24-hour freeze counts, longest paired FZ->THAW duration clamped to the
 * 24-hour window, socket/chain network freezes for a target UID, and currently frozen UIDs
 * mapped strictly from the authoritative {@code Frozen processes:[...]} header without buffering
 * the full dump in memory.
 */
final class GreezerParser {
    static final int MAX_LINE_CHARS = 4096;
    static final int MAX_LINES = 200_000;
    static final int MAX_FROZEN_HEADER_PIDS = 4096;
    static final long WINDOW_24H_MS = 24L * 60L * 60L * 1000L;
    static final long FUTURE_SKEW_TOLERANCE_MS = 5L * 60_000L;

    private static final Pattern FROZEN_PROCESSES_LINE = Pattern.compile(
            "^[ \\t]*Frozen processes[ \\t]*:[ \\t]*\\[([^\\]]*)\\][ \\t]*$");
    private static final Pattern EVENT_LINE = Pattern.compile(
            "^[ \\t]*(?:(\\d{4})-(\\d{2})-(\\d{2})[T ](\\d{2}):(\\d{2}):(\\d{2})(?:\\.(\\d{1,9}))?[ \\t]+-[ \\t]+)?(FZ|THAW)[ \\t]+uid[ \\t]*=[ \\t]*(\\d+)\\b(.*)$");
    private static final Pattern DIED_LINE = Pattern.compile(
            "^[ \\t]*(?:\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?[ \\t]+-[ \\t]+)?Died[ \\t]+uid[ \\t]*=[ \\t]*(\\d+)\\b.*$");
    private static final Pattern LM_FZ_LINE = Pattern.compile(
            "^[ \\t]*(?:\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?[ \\t]+-[ \\t]+)?LM[ \\t]+FZ[ \\t]+\\[\\d+\\][ \\t]+uid[ \\t]*=[ \\t]*\\[([^\\]]*)\\][ \\t]*$");
    private static final Pattern LM_THAW_LINE = Pattern.compile(
            "^[ \\t]*(?:\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?[ \\t]+-[ \\t]+)?LM[ \\t]+(?:timeout|finish)[ \\t]+THAW[ \\t]+uid[ \\t]*=[ \\t]*\\[([^\\]]*)\\][ \\t]*$");
    private static final Pattern PID_FIELD = Pattern.compile(
            "\\bpids?[ \\t]*=[ \\t]*(?:\\[([^\\]]*)\\]|(\\d+))");

    record Report(
            int freezeCount,
            Long maxFreezeDurationMs,
            boolean netFreezeObserved,
            Set<Integer> currentlyFrozenUids) {
        Report {
            currentlyFrozenUids = currentlyFrozenUids == null || currentlyFrozenUids.isEmpty()
                    ? Collections.emptySet()
                    : Collections.unmodifiableSet(new HashSet<>(currentlyFrozenUids));
        }

        Report(int freezeCount, Long maxFreezeDurationMs, boolean netFreezeObserved) {
            this(freezeCount, maxFreezeDurationMs, netFreezeObserved, Collections.emptySet());
        }

        boolean isUidCurrentlyFrozen(int uid) {
            return uid >= 0 && currentlyFrozenUids.contains(uid);
        }
    }

    private GreezerParser() { }

    static Report parse(Reader reader, int gmsUid) throws IOException {
        return parse(reader, gmsUid, System.currentTimeMillis(), ZoneId.systemDefault());
    }

    static Report parse(Reader reader, int gmsUid, long nowEpochMs, ZoneId zone) throws IOException {
        if (reader == null || gmsUid < 0) return null;
        ZoneId effectiveZone = zone != null ? zone : ZoneId.systemDefault();
        String uidStr = Integer.toString(gmsUid);
        Scanner scanner = new Scanner(gmsUid, uidStr, nowEpochMs, effectiveZone);

        char[] chunk = new char[4096];
        StringBuilder lineBuf = new StringBuilder(256);
        boolean overflow = false;
        boolean pendingCr = false;
        int count;
        while ((count = reader.read(chunk)) != -1) {
            for (int i = 0; i < count; i++) {
                char ch = chunk[i];
                if (ch == '\n') {
                    pendingCr = false;
                    if (!scanner.onLine(lineBuf.toString(), overflow)) return null;
                    lineBuf.setLength(0);
                    overflow = false;
                    continue;
                }
                if (pendingCr) {
                    pendingCr = false;
                    if (!overflow && lineBuf.length() < MAX_LINE_CHARS) {
                        lineBuf.append('\r');
                    } else {
                        overflow = true;
                    }
                }
                if (ch == '\r') {
                    pendingCr = true;
                } else if (!overflow) {
                    if (lineBuf.length() < MAX_LINE_CHARS) {
                        lineBuf.append(ch);
                    } else {
                        overflow = true;
                    }
                }
            }
        }
        if (lineBuf.length() > 0 || overflow) {
            if (!scanner.onLine(lineBuf.toString(), overflow)) return null;
        }
        return scanner.finish();
    }

    private static final class Scanner {
        private final int gmsUid;
        private final String uidStr;
        private final ZoneId zone;
        private final long windowStartMs;
        private final long upperBoundMs;
        private final long preWindowFloorMs;
        private int totalLines;
        private int nonEmptyLines;
        private boolean recognizedGreezer;
        private boolean seenTimestampedForUid;
        private int untimestampedFreezeCount;
        private boolean untimestampedNetFreeze;
        private int freezeCount;
        private Long activeStartMs;
        private boolean activeCountedInWindow;
        private boolean activePreWindowNet;
        private Long maxFreezeDurationMs;
        private boolean netFreezeObserved;
        private boolean seenFrozenHeader;
        private boolean frozenHeaderOverflow;
        private final Set<Integer> headerFrozenPids = new HashSet<>();
        private final Map<Integer, Integer> pidOwner = new HashMap<>();
        private final Map<Integer, Set<Integer>> uidPids = new HashMap<>();
        private final Set<Integer> historyFrozenPids = new HashSet<>();
        private final Map<Integer, Set<Integer>> activeLmPidsByUid = new HashMap<>();

        Scanner(int gmsUid, String uidStr, long nowEpochMs, ZoneId zone) {
            this.gmsUid = gmsUid;
            this.uidStr = uidStr;
            this.zone = zone;
            this.windowStartMs = nowEpochMs <= Long.MIN_VALUE + WINDOW_24H_MS
                    ? Long.MIN_VALUE
                    : nowEpochMs - WINDOW_24H_MS;
            this.upperBoundMs = nowEpochMs >= Long.MAX_VALUE - FUTURE_SKEW_TOLERANCE_MS
                    ? Long.MAX_VALUE
                    : nowEpochMs + FUTURE_SKEW_TOLERANCE_MS;
            this.preWindowFloorMs = windowStartMs <= Long.MIN_VALUE + WINDOW_24H_MS
                    ? Long.MIN_VALUE
                    : windowStartMs - WINDOW_24H_MS;
        }

        private static boolean containsLmToken(String line) {
            return line.contains("LM ") || line.contains("LM\t");
        }

        private void invalidateCurrentFreezeTracking() {
            frozenHeaderOverflow = true;
            headerFrozenPids.clear();
            pidOwner.clear();
            uidPids.clear();
            historyFrozenPids.clear();
            activeLmPidsByUid.clear();
        }

        boolean onLine(String line, boolean truncated) {
            totalLines++;
            if (totalLines > MAX_LINES) return false;
            String trimmed = line.trim();
            if (trimmed.isEmpty()) return true;
            nonEmptyLines++;

            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (isErrorLine(lower)) return false;

            if (!recognizedGreezer && isGreezerMarker(lower)) {
                recognizedGreezer = true;
            }

            if (line.contains("Frozen processes")) {
                if (truncated) {
                    recognizedGreezer = true;
                    seenFrozenHeader = true;
                    invalidateCurrentFreezeTracking();
                    return true;
                }
                Matcher headerMatcher = FROZEN_PROCESSES_LINE.matcher(line);
                if (headerMatcher.matches()) {
                    recognizedGreezer = true;
                    seenFrozenHeader = true;
                    frozenHeaderOverflow = false;
                    headerFrozenPids.clear();
                    pidOwner.clear();
                    uidPids.clear();
                    historyFrozenPids.clear();
                    activeLmPidsByUid.clear();
                    if (!parsePositiveIntsInto(headerMatcher.group(1), headerFrozenPids, MAX_FROZEN_HEADER_PIDS)) {
                        invalidateCurrentFreezeTracking();
                    }
                    return true;
                }
            }

            if (truncated) {
                if (seenFrozenHeader
                        && !frozenHeaderOverflow
                        && !headerFrozenPids.isEmpty()
                        && (line.contains("FZ")
                                || line.contains("THAW")
                                || line.contains("Died")
                                || containsLmToken(line))) {
                    invalidateCurrentFreezeTracking();
                }
            }

            Matcher matchedEventForLine = null;
            boolean eventMatcherAttempted = false;
            if (!truncated && seenFrozenHeader && !frozenHeaderOverflow && !headerFrozenPids.isEmpty()) {
                if (line.contains("FZ") || line.contains("THAW")) {
                    boolean handledLm = false;
                    if (containsLmToken(line)) {
                        Matcher lmFz = LM_FZ_LINE.matcher(line);
                        if (lmFz.matches()) {
                            trackLmFreeze(lmFz.group(1));
                            handledLm = true;
                        } else {
                            Matcher lmThaw = LM_THAW_LINE.matcher(line);
                            if (lmThaw.matches()) {
                                trackLmThaw(lmThaw.group(1));
                                handledLm = true;
                            }
                        }
                    }
                    if (!handledLm) {
                        eventMatcherAttempted = true;
                        Matcher ev = EVENT_LINE.matcher(line);
                        if (ev.matches()) {
                            matchedEventForLine = ev;
                            trackPidEvent(ev.group(8), ev.group(9), ev.group(10));
                        }
                    }
                } else if (line.contains("Died")) {
                    Matcher died = DIED_LINE.matcher(line);
                    if (died.matches()) {
                        trackDiedUid(died.group(1));
                    }
                }
            }

            if (!line.contains(uidStr)) return true;
            if (!line.contains("FZ") && !line.contains("THAW")) return true;

            Matcher matcher;
            if (eventMatcherAttempted) {
                matcher = matchedEventForLine;
                if (matcher == null) return true;
            } else {
                matcher = EVENT_LINE.matcher(line);
                if (!matcher.matches()) return true;
            }
            Long parsedUid = parseNonNegativeLong(matcher.group(9));
            if (parsedUid == null || parsedUid != gmsUid) return true;
            String rest = matcher.group(10);
            if (truncated && (rest == null || rest.isEmpty())) return true;

            recognizedGreezer = true;
            String event = matcher.group(8);
            boolean hasNet = "FZ".equals(event)
                    && rest != null
                    && (rest.contains("NET_SOCKET") || rest.contains("NET_CHAIN"));
            boolean hasTimestamp = matcher.group(1) != null;

            if (!hasTimestamp) {
                if (!seenTimestampedForUid && "FZ".equals(event)) {
                    untimestampedFreezeCount++;
                    if (hasNet) untimestampedNetFreeze = true;
                }
                return true;
            }

            Long tsMs = parseTimestampMillis(matcher, zone);
            if (tsMs == null) {
                return true;
            }
            seenTimestampedForUid = true;

            if (tsMs > upperBoundMs) {
                return true;
            }

            if (tsMs < windowStartMs) {
                if ("FZ".equals(event)) {
                    if (tsMs >= preWindowFloorMs) {
                        if (activeStartMs == null) {
                            activeStartMs = tsMs;
                            activeCountedInWindow = false;
                            activePreWindowNet = hasNet;
                        } else {
                            if (tsMs < activeStartMs) {
                                activeStartMs = tsMs;
                            }
                            if (hasNet) {
                                activePreWindowNet = true;
                            }
                        }
                    }
                } else if ("THAW".equals(event)) {
                    clearActiveState();
                }
                return true;
            }

            // Event falls within [windowStartMs, upperBoundMs].
            if ("FZ".equals(event)) {
                freezeCount++;
                if (hasNet || activePreWindowNet) {
                    netFreezeObserved = true;
                }
                activeCountedInWindow = true;
                activePreWindowNet = false;
                if (activeStartMs == null || tsMs < activeStartMs) {
                    activeStartMs = tsMs;
                }
            } else if ("THAW".equals(event)) {
                if (activeStartMs != null) {
                    if (!activeCountedInWindow) {
                        if (tsMs > windowStartMs) {
                            freezeCount++;
                            if (activePreWindowNet) {
                                netFreezeObserved = true;
                            }
                            long effectiveStart = Math.max(activeStartMs, windowStartMs);
                            recordDuration(tsMs - effectiveStart);
                        }
                    } else if (tsMs >= activeStartMs && tsMs > windowStartMs) {
                        if (activePreWindowNet) {
                            netFreezeObserved = true;
                        }
                        long effectiveStart = Math.max(activeStartMs, windowStartMs);
                        recordDuration(tsMs - effectiveStart);
                    }
                    clearActiveState();
                }
            }
            return true;
        }

        private void clearActiveState() {
            activeStartMs = null;
            activeCountedInWindow = false;
            activePreWindowNet = false;
        }

        private void recordDuration(long duration) {
            if (maxFreezeDurationMs == null || duration > maxFreezeDurationMs) {
                maxFreezeDurationMs = duration;
            }
        }

        private void trackLmFreeze(String uidList) {
            if (uidList == null || uidList.isEmpty() || uidPids.isEmpty()) return;
            forEachNonNegativeInt(uidList, uid -> {
                Set<Integer> pids = uidPids.get(uid);
                if (pids != null && !pids.isEmpty()) {
                    activeLmPidsByUid.computeIfAbsent(uid, k -> new HashSet<>()).addAll(pids);
                }
            });
        }

        private void trackLmThaw(String uidList) {
            if (activeLmPidsByUid.isEmpty() && uidPids.isEmpty()) return;
            Set<Integer> thawedUids = new HashSet<>();
            if (uidList != null && !uidList.isEmpty()) {
                forEachNonNegativeInt(uidList, uid -> {
                    if (uidPids.containsKey(uid) || activeLmPidsByUid.containsKey(uid)) {
                        thawedUids.add(uid);
                    }
                });
            }
            for (Integer u : thawedUids) {
                Set<Integer> pids = uidPids.get(u);
                if (pids != null) {
                    historyFrozenPids.removeAll(pids);
                }
            }
            for (Map.Entry<Integer, Set<Integer>> entry : activeLmPidsByUid.entrySet()) {
                Integer u = entry.getKey();
                if (thawedUids.contains(u)) continue;
                for (Integer pid : entry.getValue()) {
                    if (u.equals(pidOwner.get(pid))) {
                        historyFrozenPids.add(pid);
                    }
                }
            }
            activeLmPidsByUid.clear();
        }

        private void trackPidEvent(String event, String rawUid, String rest) {
            Long parsedUid = parseNonNegativeLong(rawUid);
            if (parsedUid == null || parsedUid > Integer.MAX_VALUE || rest == null) return;
            int uid = parsedUid.intValue();
            Matcher pidMatcher = PID_FIELD.matcher(rest);
            if (!pidMatcher.find()) return;
            String pidTokens = pidMatcher.group(1) != null ? pidMatcher.group(1) : pidMatcher.group(2);
            if (pidTokens == null || pidTokens.isEmpty()) return;
            boolean isFreeze = "FZ".equals(event);
            forEachNonNegativeInt(pidTokens, pid -> {
                if (pid <= 0 || !headerFrozenPids.contains(pid)) return;
                Integer oldUid = pidOwner.put(pid, uid);
                if (oldUid != null && oldUid != uid) {
                    Set<Integer> oldSet = uidPids.get(oldUid);
                    if (oldSet != null) {
                        oldSet.remove(pid);
                        if (oldSet.isEmpty()) uidPids.remove(oldUid);
                    }
                    Set<Integer> oldLmSet = activeLmPidsByUid.get(oldUid);
                    if (oldLmSet != null) {
                        oldLmSet.remove(pid);
                        if (oldLmSet.isEmpty()) activeLmPidsByUid.remove(oldUid);
                    }
                }
                uidPids.computeIfAbsent(uid, k -> new HashSet<>()).add(pid);
                if (isFreeze) {
                    historyFrozenPids.add(pid);
                } else {
                    historyFrozenPids.remove(pid);
                    Set<Integer> lmSet = activeLmPidsByUid.get(uid);
                    if (lmSet != null) {
                        lmSet.remove(pid);
                        if (lmSet.isEmpty()) activeLmPidsByUid.remove(uid);
                    }
                }
            });
        }

        private void trackDiedUid(String rawUid) {
            Long parsedUid = parseNonNegativeLong(rawUid);
            if (parsedUid == null || parsedUid > Integer.MAX_VALUE) return;
            int uid = parsedUid.intValue();
            Set<Integer> owned = uidPids.remove(uid);
            if (owned != null) {
                for (Integer pid : owned) {
                    pidOwner.remove(pid);
                    historyFrozenPids.remove(pid);
                }
            }
            activeLmPidsByUid.remove(uid);
        }

        private Set<Integer> buildCurrentlyFrozenUids() {
            if (!seenFrozenHeader || frozenHeaderOverflow || headerFrozenPids.isEmpty() || historyFrozenPids.isEmpty()) {
                return Collections.emptySet();
            }
            Set<Integer> result = new HashSet<>();
            for (Integer pid : headerFrozenPids) {
                if (historyFrozenPids.contains(pid)) {
                    Integer owner = pidOwner.get(pid);
                    if (owner != null && owner >= 0) {
                        result.add(owner);
                    }
                }
            }
            return result;
        }

        Report finish() {
            if (nonEmptyLines == 0 || !recognizedGreezer) return null;
            Set<Integer> frozenUids = buildCurrentlyFrozenUids();
            if (!seenTimestampedForUid) {
                return new Report(untimestampedFreezeCount, null, untimestampedNetFreeze, frozenUids);
            }
            return new Report(freezeCount, maxFreezeDurationMs, netFreezeObserved, frozenUids);
        }

        private static boolean parsePositiveIntsInto(String raw, Set<Integer> out, int maxEntries) {
            if (raw == null || raw.isEmpty()) return true;
            int len = raw.length();
            int i = 0;
            while (i < len) {
                while (i < len && !Character.isDigit(raw.charAt(i))) i++;
                if (i >= len) break;
                int start = i;
                while (i < len && Character.isDigit(raw.charAt(i))) i++;
                Long parsed = parseNonNegativeLong(raw.substring(start, i));
                if (parsed != null && parsed > 0L && parsed <= Integer.MAX_VALUE) {
                    if (!out.contains(parsed.intValue()) && out.size() >= maxEntries) {
                        return false;
                    }
                    out.add(parsed.intValue());
                }
            }
            return true;
        }

        private static void forEachNonNegativeInt(String raw, java.util.function.IntConsumer consumer) {
            if (raw == null || raw.isEmpty()) return;
            int len = raw.length();
            int i = 0;
            while (i < len) {
                while (i < len && !Character.isDigit(raw.charAt(i))) i++;
                if (i >= len) break;
                int start = i;
                while (i < len && Character.isDigit(raw.charAt(i))) i++;
                Long parsed = parseNonNegativeLong(raw.substring(start, i));
                if (parsed != null && parsed <= Integer.MAX_VALUE) {
                    consumer.accept(parsed.intValue());
                }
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

        private static boolean isGreezerMarker(String lower) {
            return lower.contains("greezer")
                    || lower.contains("frozen processes")
                    || lower.contains("millet")
                    || lower.contains("fz_timeout")
                    || lower.contains(" - fz ")
                    || lower.contains(" - thaw ")
                    || lower.contains("fz uid")
                    || lower.contains("thaw uid");
        }

        private static Long parseTimestampMillis(Matcher m, ZoneId zone) {
            String yearStr = m.group(1);
            if (yearStr == null) return null;
            try {
                int year = Integer.parseInt(yearStr);
                int month = Integer.parseInt(m.group(2));
                int day = Integer.parseInt(m.group(3));
                int hour = Integer.parseInt(m.group(4));
                int minute = Integer.parseInt(m.group(5));
                int second = Integer.parseInt(m.group(6));
                int millis = parseFractionMillis(m.group(7));
                long epochSec = LocalDateTime.of(year, month, day, hour, minute, second)
                        .atZone(zone)
                        .toEpochSecond();
                return Math.addExact(Math.multiplyExact(epochSec, 1000L), millis);
            } catch (NumberFormatException | DateTimeException | ArithmeticException invalid) {
                return null;
            }
        }

        private static int parseFractionMillis(String fraction) {
            if (fraction == null || fraction.isEmpty()) return 0;
            int len = fraction.length();
            int d0 = fraction.charAt(0) - '0';
            int d1 = len > 1 ? fraction.charAt(1) - '0' : 0;
            int d2 = len > 2 ? fraction.charAt(2) - '0' : 0;
            return d0 * 100 + d1 * 10 + d2;
        }

        private static Long parseNonNegativeLong(String raw) {
            if (raw == null || raw.isEmpty()) return null;
            try {
                long value = Long.parseLong(raw);
                return value >= 0L ? value : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }
}

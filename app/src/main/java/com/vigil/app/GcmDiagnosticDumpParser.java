package com.vigil.app;

import java.io.IOException;
import java.io.Reader;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dependency-free parser for {@code dumpsys activity --user <uId> service
 * com.google.android.gms/.gcm.GcmService} telemetry used by diagnostic log export.
 * Accepts only strictly allowlisted enums, numbers, durations, and watched package names;
 * returns {@code null} on command failure/permission denial/timeout/service-not-found so
 * {@link BoundedDumpProcess} propagates exact failure statuses rather than false {@code ok}.
 */
final class GcmDiagnosticDumpParser {
    static final int MAX_DUMP_CHARS = 512 * 1024;
    static final int MAX_RECENT_EVENTS = 25;
    static final int MAX_WATCHED_BROADCASTS = 20;
    static final int MAX_OUTAGE_INCIDENTS = 10;
    static final int MAX_HOURLY_ROWS = 28;

    private static final Pattern SERVICE_HEADER = Pattern.compile(
            "^SERVICE com\\.google\\.android\\.gms/(?:\\.|com\\.google\\.android\\.gms\\.)gcm\\.GcmService [0-9a-f]+ pid=([1-9][0-9]*) user=([0-9]+)\\s*$");
    private static final Pattern DEVICE_ID_LINE = Pattern.compile("(?i)^\\s*DeviceID\\b.*$");
    private static final Pattern ENDPOINT_LINE = Pattern.compile("^\\s*connected=([^\\r\\n]+)$");
    private static final Pattern STREAM_STATS_LINE = Pattern.compile(
            "^\\s*streamId=[^,]+,connects=(\\d+),failedLogins=(\\d+),lastConnectionDurationS=(\\d+)\\s*$");
    private static final Pattern HEARTBEAT_LINE = Pattern.compile(
            "^\\s*Heartbeat:\\s*(alarm\\(\\d{1,3}:\\d{2}(?::\\d{2})?(?:\\s+initial:\\s*\\d+(?:ms|s|m))?\\)|OFF|NONE)\\s*$");
    private static final Pattern LAST_PING_LINE = Pattern.compile("^\\s*Last ping:\\s*(-?\\d+)\\s*$");
    private static final Pattern ADAPTIVE_HB_LINE = Pattern.compile(
            "^\\s*Adaptive Heartbeat type\\s+([01]):\\s*(true|false)\\s*$");
    private static final Pattern HB_ALGO_LINE = Pattern.compile("^\\s*HB algorithm:\\s*(.+)$");
    private static final Pattern HB_INTERVAL = Pattern.compile("heartbeat_interval:\\s*(\\d+)");
    private static final Pattern HB_RANGE = Pattern.compile("interval_range:\\s*\\[(\\d+),\\s*(\\d+)\\]");
    private static final Pattern HB_GOOD = Pattern.compile("good_heartbeat_count:\\s*(\\d+)");
    private static final Pattern HB_BAD = Pattern.compile("bad_heartbeat_count:\\s*(\\d+)");
    private static final Pattern HB_PHASE = Pattern.compile("phase:\\s*(-?\\d+)");
    private static final Pattern LAST_CONN_GOOD_HB = Pattern.compile(
            "^\\s*Seen good heartbeat in last connection\\?\\s*(true|false)\\s*$");
    private static final Pattern RECONNECT_ALARM = Pattern.compile(
            "^\\s*Reconnect Scheduler Alarm:\\s*(ON|OFF|NONE|\\d{1,3}:\\d{2}(?::\\d{2})?|PT[0-9.]+[HMS]+)\\s*$");
    private static final Pattern GLOBAL_BACKOFF = Pattern.compile(
            "^\\s*Global backoff:\\s*(PT[0-9.]+[HMS]+|0|none|NONE)\\s*$");
    private static final Pattern FALLBACK_MODE = Pattern.compile(
            "^\\s*Fallback mode:\\s*([A-Z0-9_]{1,40})\\s*$");
    private static final Set<String> ALLOWED_FALLBACK_MODES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "FALLBACK_NONE", "FALLBACK_HTTP", "FALLBACK_POLL", "FALLBACK_TCP", "FALLBACK_443",
            "NONE", "OFF", "ON", "ENABLED", "DISABLED"
    )));
    private static final Set<String> ALLOWED_INCIDENT_STATUSES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "OPEN", "CLOSED", "ACTIVE", "RESOLVED", "ONGOING", "RECOVERED",
            "DISCONNECTED", "CONNECTED", "TIMEOUT", "UNKNOWN"
    )));
    private static final Set<String> ALLOWED_GCM_ERROR_CODES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "IO_FIN", "IO_EOF", "EOF", "STREAM_CLOSED", "SOCKET_CLOSED",
            "IO_RESET", "IO_RST", "CONNECTION_RESET", "CONN_RESET", "ECONNRESET", "BROKEN_PIPE", "EPIPE",
            "IO_CONNECTING", "IO_CONNECT", "CONNECT_FAILED", "CONNECTION_FAILED",
            "HEARTBEAT_ACK_TIMEOUT", "HEARTBEAT_TIMEOUT", "PING_TIMEOUT",
            "CONNECTION_REFUSED_REMOTELY", "CONNECTION_REFUSED", "CONN_REFUSED", "ECONNREFUSED",
            "SOCKET_TIMEOUT", "READ_TIMEOUT", "WRITE_TIMEOUT", "CONNECT_TIMEOUT", "IO_TIMEOUT",
            "TIMEOUT", "READ_TIMED_OUT", "TIMED_OUT",
            "NETWORK_LOST", "NO_NETWORK", "NETWORK_UNAVAILABLE", "NETWORK_DISCONNECTED",
            "NO_ROUTE", "ENETUNREACH", "EHOSTUNREACH",
            "IO_EXCEPTION", "IO_ERROR", "IO_READ", "IO_WRITE",
            "SSL_HANDSHAKE", "SSL_HANDSHAKE_FAILED", "SSL_ERROR", "TLS_FAILED", "TLS_HANDSHAKE",
            "CERT_ERROR", "DNS_FAILED", "UNKNOWN_HOST", "UNRESOLVED_HOST",
            "AUTH_FAILED", "LOGIN_FAILED", "AUTHENTICATION_FAILED", "UNAUTHENTICATED",
            "SERVER_CLOSE", "SERVER_ERROR", "PROTOCOL_ERROR", "POLICY_BLOCKED", "POWER_SAVE", "DOZE",
            "PROXY_ERROR", "CANCELLED", "ABORTED", "INTERNAL_ERROR", "UNKNOWN_ERROR", "UNKNOWN"
    )));
    private static final Pattern NUMERIC_GCM_ERROR = Pattern.compile("^(?:CLOSE_)?ERR_\\d{1,3}$");
    private static final Pattern RESTRICTED_NET = Pattern.compile(
            "^\\s*Supports restricted networks:\\s*(true|false)\\s*$");
    private static final Pattern NET_STATUS_LINE = Pattern.compile(
            "^\\s*(Active|Preferred|In-use by client):\\s*GcmNetwork\\{(\\d+)\\s+((?:WiFi|Cell|Ethernet|VPN|Unknown)\\(\\d+\\))\\}\\s*$");
    private static final Pattern CLIENT_QUEUE_LINE = Pattern.compile(
            "^\\s*([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)(?::(\\d+))?\\s+(v[0-9]{1,16})\\s*$");
    private static final Pattern AFFINITY_LINE = Pattern.compile(
            "^\\s*([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)(?::(\\d+))?\\s+([0-9]{1,3}(?:\\.[0-9]{1,4})?)\\s*$");
    private static final Pattern BROADCAST_EVENT_LINE = Pattern.compile(
            "^\\s*((?:\\d{4}-)?\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(?:net=-?\\d+:\\s+)?"
                    + "(Successful broadcast to|No response to broadcast from|Failed to broadcast to stopped app)"
                    + "\\s+([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)(?::(\\d+))?(?:\\s+(\\([^\\r\\n]*\\)))?\\s*$");
    private static final Pattern CLOSE_EVENT_LINE = Pattern.compile(
            "^\\s*((?:\\d{4}-)?\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+net=(-?\\d+):\\s*Close\\s+err:(\\d+)\\s+time:(\\d+)\\b.*$");
    private static final Pattern LOGIN_EVENT_LINE = Pattern.compile(
            "^\\s*((?:\\d{4}-)?\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+net=(-?\\d+):\\s*Sent LoginRequest;\\s*HB interval sent:\\s*(\\d+).*$");
    private static final Pattern SIMPLE_CONN_EVENT_LINE = Pattern.compile(
            "^\\s*((?:\\d{4}-)?\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+net=(-?\\d+):\\s*(Connected|Disconnected|Sent Client HB|Received Client HB Ack|Failed to connect|SSL handshake failed|Handshake failed|Connection closed|Heartbeat timeout)\\b.*$");
    private static final Pattern PRIORITY_HINT = Pattern.compile("(?i)\\b(HIGH|NORMAL)\\b");
    private static final Pattern DURATION_HINT = Pattern.compile("\\b(\\d+(?:ms|s))\\b");
    private static final Pattern HOUR_CELL = Pattern.compile("^(?:\\d{4}-)?\\d{2}-\\d{2}[ \\t]+\\d{2}:\\d{2}$");
    private static final Pattern TABLE_SEPARATOR = Pattern.compile("^[|+=-][ \\t|+=-]*$");
    private static final Pattern SAFE_LATENCY_CELL = Pattern.compile("^(-|none|n/a|\\d+(?:ms|s|m|h))$", Pattern.CASE_INSENSITIVE);
    private static final Pattern INCIDENT_LINE = Pattern.compile(
            "^\\s*(?:#?(\\d+)[.)]?\\s+)?((?:\\d{4}-)?\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:\\s*UTC)?)\\s*[|,]?\\s*(.+)$");
    private static final Pattern INCIDENT_DURATION = Pattern.compile("(?i)(?:duration|dur)\\s*[:=]\\s*(\\d+(?:ms|s|m|h))");
    private static final Pattern INCIDENT_STATUS = Pattern.compile("(?i)status\\s*[:=]\\s*([A-Z0-9_-]{1,24})");
    private static final Pattern INCIDENT_FAILURE = Pattern.compile(
            "(?i)(?:root[_ ]?failure|error|reason|cause)\\s*[:=]\\s*([A-Z0-9_]{1,48})");

    record HourlyRow(
            String hourUtc,
            int conns,
            int drops,
            String primaryError,
            Integer hiPri,
            Integer delay,
            String maxLat,
            Integer hbGt2s) { }

    record IncidentRow(
            int index,
            String timestampUtc,
            String duration,
            String status,
            String rootFailure) { }

    record BroadcastCounts(int ok, int unacked, int stopped) {
        static final BroadcastCounts ZERO = new BroadcastCounts(0, 0, 0);
    }

    record WatchedBroadcastEvent(
            String timestamp,
            String packageName,
            String outcome,
            String priority,
            String duration) { }

    record ClientQueueEntry(String versionTag, String affinityScore) { }

    record Report(
            GmsConnectionState.QueryResult baseVerdict,
            String sanitizedEndpoint,
            Integer connectsCount,
            Integer failedLogins,
            Integer lastConnDurationSec,
            String heartbeatLine,
            Integer lastPing,
            Boolean adaptiveHb0,
            Boolean adaptiveHb1,
            Long hbIntervalMs,
            Long hbMinMs,
            Long hbMaxMs,
            Integer goodHbCount,
            Integer badHbCount,
            Integer hbPhase,
            Boolean seenGoodHbLastConn,
            String reconnectAlarm,
            String globalBackoff,
            String fallbackMode,
            Boolean supportsRestrictedNet,
            String activeNet,
            String preferredNet,
            String inUseNet,
            int clientQueueTotal,
            Map<String, ClientQueueEntry> watchedClientQueue,
            List<HourlyRow> hourlyRows,
            List<IncidentRow> incidents,
            List<String> recentConnectionEvents,
            int shortIdleCloseCount,
            List<WatchedBroadcastEvent> watchedBroadcasts,
            Map<String, BroadcastCounts> watchedBroadcastCounts,
            BroadcastCounts unwatchedBroadcastCounts,
            boolean truncatedInput) { }

    private GcmDiagnosticDumpParser() { }

    static Report parse(
            Reader reader,
            int userId,
            Set<String> watchedPackages,
            long nowWallMs,
            ZoneId zone) throws IOException {
        if (reader == null || userId < 0) return null;
        StringBuilder raw = new StringBuilder(16384);
        char[] buf = new char[4096];
        boolean truncatedInput = false;
        int n;
        while ((n = reader.read(buf)) != -1) {
            int remaining = MAX_DUMP_CHARS - raw.length();
            if (remaining <= 0) {
                truncatedInput = true;
                break;
            }
            if (n > remaining) {
                raw.append(buf, 0, remaining);
                truncatedInput = true;
                break;
            }
            raw.append(buf, 0, n);
        }
        if (raw.length() == 0) return null;
        String dump = raw.toString();
        String[] lines = dump.split("\\r?\\n", -1);
        // Check anchored command/dumpsys errors across the ENTIRE 512KB dump (including >256KB tail).
        for (String line : lines) {
            if (BoundedDumpProcess.scanErrorLine(line) != null) {
                return null;
            }
        }

        Set<String> watched = watchedPackages == null ? Collections.emptySet() : watchedPackages;
        String verdictInput = dump.length() <= 262144 ? dump : buildCompactVerdictSlice(lines, userId);
        GmsConnectionState.QueryResult baseVerdict = verdictInput == null
                ? null
                : GmsConnectionState.parseDetailed(verdictInput, userId, nowWallMs, zone);

        // Propagate real command/service failures as null so BoundedDumpProcess reports the exact failure status.
        if (baseVerdict == null) return null;
        EnhancedStatus.Result r = baseVerdict.result();
        if (r == EnhancedStatus.Result.SYSTEM_RESTRICTED
                || r == EnhancedStatus.Result.SERVICE_UNAVAILABLE
                || r == EnhancedStatus.Result.TIMEOUT
                || r == EnhancedStatus.Result.COMMAND_UNSUPPORTED
                || r == EnhancedStatus.Result.NO_DATA
                || r == EnhancedStatus.Result.READ_FAILED) {
            return null;
        }

        int matchedServiceStart = -1;
        int matchedServiceEnd = lines.length;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.startsWith("SERVICE ")) {
                if (matchedServiceStart >= 0) {
                    matchedServiceEnd = i;
                    break;
                }
                Matcher sm = SERVICE_HEADER.matcher(line);
                if (sm.matches() && Integer.toString(userId).equals(sm.group(2))) {
                    matchedServiceStart = i + 1;
                }
            }
        }
        if (matchedServiceStart < 0) {
            return null;
        }

        String sanitizedEndpoint = "none";
        Integer connectsCount = null;
        Integer failedLogins = null;
        Integer lastConnDurationSec = null;
        String heartbeatLine = null;
        Integer lastPing = null;
        Boolean adaptiveHb0 = null;
        Boolean adaptiveHb1 = null;
        Long hbIntervalMs = null;
        Long hbMinMs = null;
        Long hbMaxMs = null;
        Integer goodHbCount = null;
        Integer badHbCount = null;
        Integer hbPhase = null;
        Boolean seenGoodHbLastConn = null;
        String reconnectAlarm = null;
        String globalBackoff = null;
        String fallbackMode = null;
        Boolean supportsRestrictedNet = null;
        String activeNet = null;
        String preferredNet = null;
        String inUseNet = null;

        int clientQueueTotal = 0;
        Map<String, String> watchedQueueVersions = new LinkedHashMap<>();
        Map<String, String> watchedAffinity = new LinkedHashMap<>();
        Deque<String> recentEvents = new ArrayDeque<>(MAX_RECENT_EVENTS + 1);
        List<Integer> recentCloseDurationsSec = new ArrayList<>();
        Deque<WatchedBroadcastEvent> watchedBroadcasts = new ArrayDeque<>(MAX_WATCHED_BROADCASTS + 1);
        Map<String, int[]> watchedCountsMut = new LinkedHashMap<>();
        int unwatchedOk = 0;
        int unwatchedUnacked = 0;
        int unwatchedStopped = 0;

        enum Section {
            CLIENT,
            CLIENT_QUEUE,
            AFFINITY,
            ENHANCED_DIAG,
            OUTAGES,
            OTHER
        }
        Section section = Section.CLIENT;
        List<HourlyRow> hourlyRows = new ArrayList<>();
        List<IncidentRow> incidents = new ArrayList<>();
        boolean inHourlyTable = false;
        int colConns = -1, colDrops = -1, colMaxLat = -1, colErr = -1, colHiPri = -1, colDelay = -1, colHbGt2s = -1;
        int headerColCount = -1;

        for (int i = matchedServiceStart; i < matchedServiceEnd; i++) {
            String line = lines[i];
            if (DEVICE_ID_LINE.matcher(line).matches()) {
                continue;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                if (inHourlyTable && !hourlyRows.isEmpty()) {
                    inHourlyTable = false;
                }
                continue;
            }

            if (trimmed.startsWith("Apps supporting client queue:")) {
                section = Section.CLIENT_QUEUE;
                inHourlyTable = false;
                continue;
            }
            if (trimmed.startsWith("Affinity Scores:")) {
                section = Section.AFFINITY;
                inHourlyTable = false;
                continue;
            }
            if (trimmed.startsWith("High priority quota usage:") || trimmed.startsWith("Queued messages:")) {
                section = Section.OTHER;
                inHourlyTable = false;
                continue;
            }
            String strippedBanner = stripBannerDecoration(trimmed);
            if (strippedBanner.startsWith("Enhanced GcmService Diagnostics")) {
                section = Section.ENHANCED_DIAG;
                inHourlyTable = false;
                continue;
            }
            String lowerBanner = strippedBanner.toLowerCase(Locale.ROOT);
            if (section == Section.ENHANCED_DIAG
                    && (lowerBanner.contains("outage") || lowerBanner.contains("incident"))) {
                section = Section.OUTAGES;
                inHourlyTable = false;
                continue;
            }

            if (section == Section.CLIENT) {
                Matcher ep = ENDPOINT_LINE.matcher(line);
                if (ep.matches()) {
                    sanitizedEndpoint = DiagnosticLogRedactor.sanitizeEndpoint(ep.group(1));
                    continue;
                }
                Matcher st = STREAM_STATS_LINE.matcher(line);
                if (st.matches()) {
                    connectsCount = parseIntOrNull(st.group(1));
                    failedLogins = parseIntOrNull(st.group(2));
                    lastConnDurationSec = parseIntOrNull(st.group(3));
                    continue;
                }
                Matcher hb = HEARTBEAT_LINE.matcher(line);
                if (hb.matches()) {
                    heartbeatLine = hb.group(1).trim();
                    continue;
                }
                Matcher lp = LAST_PING_LINE.matcher(line);
                if (lp.matches()) {
                    lastPing = parseIntOrNull(lp.group(1));
                    continue;
                }
                Matcher ahb = ADAPTIVE_HB_LINE.matcher(line);
                if (ahb.matches()) {
                    if ("0".equals(ahb.group(1))) adaptiveHb0 = Boolean.parseBoolean(ahb.group(2));
                    else adaptiveHb1 = Boolean.parseBoolean(ahb.group(2));
                    continue;
                }
                Matcher algo = HB_ALGO_LINE.matcher(line);
                if (algo.matches()) {
                    String body = algo.group(1);
                    Long iv = extractLong(HB_INTERVAL, body);
                    if (iv != null) hbIntervalMs = iv;
                    Matcher rm = HB_RANGE.matcher(body);
                    if (rm.find()) {
                        hbMinMs = parseLongOrNull(rm.group(1));
                        hbMaxMs = parseLongOrNull(rm.group(2));
                    }
                    Integer good = extractInt(HB_GOOD, body);
                    if (good != null) goodHbCount = good;
                    Integer bad = extractInt(HB_BAD, body);
                    if (bad != null) badHbCount = bad;
                    Integer ph = extractInt(HB_PHASE, body);
                    if (ph != null) hbPhase = ph;
                    continue;
                }
                Matcher goodLast = LAST_CONN_GOOD_HB.matcher(line);
                if (goodLast.matches()) {
                    seenGoodHbLastConn = Boolean.parseBoolean(goodLast.group(1));
                    continue;
                }
                Matcher ra = RECONNECT_ALARM.matcher(line);
                if (ra.matches()) {
                    reconnectAlarm = ra.group(1).trim();
                    continue;
                }
                Matcher gb = GLOBAL_BACKOFF.matcher(line);
                if (gb.matches()) {
                    globalBackoff = gb.group(1).trim();
                    continue;
                }
                Matcher fm = FALLBACK_MODE.matcher(line);
                if (fm.matches()) {
                    String candidate = fm.group(1).trim();
                    if (ALLOWED_FALLBACK_MODES.contains(candidate)) {
                        fallbackMode = candidate;
                    }
                    continue;
                }
                Matcher rn = RESTRICTED_NET.matcher(line);
                if (rn.matches()) {
                    supportsRestrictedNet = Boolean.parseBoolean(rn.group(1));
                    continue;
                }
                Matcher ns = NET_STATUS_LINE.matcher(line);
                if (ns.matches()) {
                    String formatted = ns.group(3).trim() + "#" + ns.group(2);
                    switch (ns.group(1)) {
                        case "Active":
                            activeNet = formatted;
                            break;
                        case "Preferred":
                            preferredNet = formatted;
                            break;
                        case "In-use by client":
                            inUseNet = formatted;
                            break;
                        default:
                            break;
                    }
                    continue;
                }

                if (line.contains("broadcast")) {
                    Matcher bm = BROADCAST_EVENT_LINE.matcher(line);
                    if (bm.matches()) {
                        String uSuffix = bm.group(4);
                        if (uSuffix != null && !Integer.toString(userId).equals(uSuffix)) {
                            continue;
                        }
                        String ts = bm.group(1).replaceAll("\\s+", " ");
                        String action = bm.group(2);
                        String pkg = bm.group(3);
                        String details = bm.group(5);
                        String outcome = "Successful broadcast to".equals(action)
                                ? "SUCCESS"
                                : ("No response to broadcast from".equals(action) ? "NO_RESPONSE" : "STOPPED_APP");
                        if (watched.contains(pkg)) {
                            int[] c = watchedCountsMut.computeIfAbsent(pkg, k -> new int[3]);
                            if ("SUCCESS".equals(outcome)) c[0]++;
                            else if ("NO_RESPONSE".equals(outcome)) c[1]++;
                            else c[2]++;
                            String prio = extractDetail(PRIORITY_HINT, details);
                            String dur = extractDetail(DURATION_HINT, details);
                            pushBounded(watchedBroadcasts,
                                    new WatchedBroadcastEvent(ts, pkg, outcome, prio, dur),
                                    MAX_WATCHED_BROADCASTS);
                        } else {
                            if ("SUCCESS".equals(outcome)) unwatchedOk++;
                            else if ("NO_RESPONSE".equals(outcome)) unwatchedUnacked++;
                            else unwatchedStopped++;
                        }
                        continue;
                    }
                }

                Matcher cm = CLOSE_EVENT_LINE.matcher(line);
                if (cm.matches()) {
                    String ts = cm.group(1).replaceAll("\\s+", " ");
                    String net = cm.group(2);
                    String err = cm.group(3);
                    String dur = cm.group(4);
                    Integer durSec = parseIntOrNull(dur);
                    if (durSec != null) {
                        recentCloseDurationsSec.add(durSec);
                    }
                    pushBounded(recentEvents, ts + " net=" + net + " Close err:" + err + " time:" + dur,
                            MAX_RECENT_EVENTS);
                    continue;
                }
                Matcher lm = LOGIN_EVENT_LINE.matcher(line);
                if (lm.matches()) {
                    String ts = lm.group(1).replaceAll("\\s+", " ");
                    pushBounded(recentEvents,
                            ts + " net=" + lm.group(2) + " Sent LoginRequest (hb_ms=" + lm.group(3) + ")",
                            MAX_RECENT_EVENTS);
                    continue;
                }
                Matcher sm = SIMPLE_CONN_EVENT_LINE.matcher(line);
                if (sm.matches()) {
                    String ts = sm.group(1).replaceAll("\\s+", " ");
                    pushBounded(recentEvents, ts + " net=" + sm.group(2) + " " + sm.group(3),
                            MAX_RECENT_EVENTS);
                }
            } else if (section == Section.CLIENT_QUEUE) {
                Matcher qm = CLIENT_QUEUE_LINE.matcher(line);
                if (qm.matches()) {
                    String uSuffix = qm.group(2);
                    if (uSuffix != null && !Integer.toString(userId).equals(uSuffix)) {
                        continue;
                    }
                    clientQueueTotal++;
                    String pkg = qm.group(1);
                    if (watched.contains(pkg)) {
                        watchedQueueVersions.put(pkg, qm.group(3));
                    }
                }
            } else if (section == Section.AFFINITY) {
                Matcher am = AFFINITY_LINE.matcher(line);
                if (am.matches()) {
                    String uSuffix = am.group(2);
                    if (uSuffix != null && !Integer.toString(userId).equals(uSuffix)) {
                        continue;
                    }
                    String pkg = am.group(1);
                    if (watched.contains(pkg)) {
                        watchedAffinity.put(pkg, am.group(3));
                    }
                }
            } else if (section == Section.ENHANCED_DIAG) {
                if (TABLE_SEPARATOR.matcher(trimmed).matches()) {
                    if (inHourlyTable && !hourlyRows.isEmpty()) {
                        inHourlyTable = false;
                    }
                    continue;
                }
                if (trimmed.contains("|")) {
                    String[] parts = line.split("\\|", -1);
                    String first = parts[0].trim();
                    if (!inHourlyTable && isHourHeader(first)) {
                        headerColCount = parts.length;
                        colConns = colDrops = colMaxLat = colErr = colHiPri = colDelay = colHbGt2s = -1;
                        for (int c = 1; c < parts.length; c++) {
                            String h = parts[c].trim();
                            if ("Conns".equals(h)) colConns = c;
                            else if ("Drops".equals(h)) colDrops = c;
                            else if ("MaxLat".equals(h)) colMaxLat = c;
                            else if ("Primary Error".equals(h)) colErr = c;
                            else if ("HiPri".equals(h)) colHiPri = c;
                            else if ("Delay".equals(h) || "Delayed".equals(h)) colDelay = c;
                            else if ("HB>2s".equals(h) || "HB > 2s".equals(h)) colHbGt2s = c;
                        }
                        inHourlyTable = colDrops >= 0 && colMaxLat >= 0;
                        continue;
                    }
                    if (inHourlyTable && parts.length == headerColCount
                            && HOUR_CELL.matcher(first).matches()
                            && hourlyRows.size() < MAX_HOURLY_ROWS) {
                        Integer drops = parseIntOrNull(parts[colDrops].trim());
                        Integer conns = colConns >= 0 ? parseIntOrNull(parts[colConns].trim()) : 0;
                        if (drops != null) {
                            String err = colErr >= 0 ? strictErrorCell(parts[colErr].trim()) : "-";
                            String maxLat = strictLatencyCell(parts[colMaxLat].trim());
                            Integer hiPri = colHiPri >= 0 ? parseIntOrNull(parts[colHiPri].trim()) : null;
                            Integer delay = colDelay >= 0 ? parseIntOrNull(parts[colDelay].trim()) : null;
                            Integer hbGt2s = colHbGt2s >= 0 ? parseIntOrNull(parts[colHbGt2s].trim()) : null;
                            hourlyRows.add(new HourlyRow(
                                    first.replaceAll("\\s+", " "),
                                    conns != null ? conns : 0,
                                    drops,
                                    err,
                                    hiPri,
                                    delay,
                                    maxLat,
                                    hbGt2s));
                        }
                    }
                }
            } else if (section == Section.OUTAGES) {
                if (incidents.size() >= MAX_OUTAGE_INCIDENTS) continue;
                if (TABLE_SEPARATOR.matcher(trimmed).matches()) continue;
                Matcher im = INCIDENT_LINE.matcher(line);
                if (im.matches()) {
                    String rest = im.group(3);
                    String dur = extractDetail(INCIDENT_DURATION, rest);
                    String status = extractDetail(INCIDENT_STATUS, rest);
                    String fail = extractDetail(INCIDENT_FAILURE, rest);
                    if (dur != null || status != null || fail != null) {
                        Integer idx = parseIntOrNull(im.group(1));
                        incidents.add(new IncidentRow(
                                idx != null ? idx : incidents.size() + 1,
                                im.group(2).trim(),
                                dur != null ? dur : "unknown",
                                sanitizeIncidentStatus(status),
                                sanitizeGcmErrorCode(fail, "unknown")));
                    }
                }
            }
        }

        int shortIdleCloseCount = 0;
        if (hbIntervalMs != null && hbIntervalMs > 60_000L) {
            long hbSec = hbIntervalMs / 1000L;
            long threshold = Math.max(60L, hbSec - 30L);
            for (Integer durSec : recentCloseDurationsSec) {
                if (durSec != null && durSec >= 120 && durSec < threshold) {
                    shortIdleCloseCount++;
                }
            }
        }

        Map<String, ClientQueueEntry> watchedQueue = new LinkedHashMap<>();
        for (String pkg : watched) {
            String ver = watchedQueueVersions.get(pkg);
            String aff = watchedAffinity.get(pkg);
            if (ver != null || aff != null) {
                watchedQueue.put(pkg, new ClientQueueEntry(ver, aff));
            }
        }

        Map<String, BroadcastCounts> watchedCounts = new LinkedHashMap<>();
        for (Map.Entry<String, int[]> e : watchedCountsMut.entrySet()) {
            int[] c = e.getValue();
            watchedCounts.put(e.getKey(), new BroadcastCounts(c[0], c[1], c[2]));
        }

        return new Report(
                baseVerdict,
                sanitizedEndpoint,
                connectsCount,
                failedLogins,
                lastConnDurationSec,
                heartbeatLine,
                lastPing,
                adaptiveHb0,
                adaptiveHb1,
                hbIntervalMs,
                hbMinMs,
                hbMaxMs,
                goodHbCount,
                badHbCount,
                hbPhase,
                seenGoodHbLastConn,
                reconnectAlarm,
                globalBackoff,
                fallbackMode,
                supportsRestrictedNet,
                activeNet,
                preferredNet,
                inUseNet,
                clientQueueTotal,
                Collections.unmodifiableMap(watchedQueue),
                Collections.unmodifiableList(hourlyRows),
                Collections.unmodifiableList(incidents),
                Collections.unmodifiableList(new ArrayList<>(recentEvents)),
                shortIdleCloseCount,
                Collections.unmodifiableList(new ArrayList<>(watchedBroadcasts)),
                Collections.unmodifiableMap(watchedCounts),
                new BroadcastCounts(unwatchedOk, unwatchedUnacked, unwatchedStopped),
                truncatedInput);
    }

    private static <T> void pushBounded(Deque<T> deque, T item, int max) {
        if (deque.size() >= max) {
            deque.removeFirst();
        }
        deque.addLast(item);
    }

    private static boolean isHourHeader(String first) {
        String norm = first.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
        return "hour".equals(norm) || "hour (utc)".equals(norm);
    }

    private static String strictErrorCell(String raw) {
        return sanitizeGcmErrorCode(raw, "-");
    }

    /**
     * Strict closed-allowlist sanitizer shared by hourly rows, incidents, stability_24h, and
     * quick flags so arbitrary strings from dumpsys can never leak into exported reports.
     */
    static String sanitizeGcmErrorCode(String raw, String emptyFallback) {
        if (raw == null) return emptyFallback;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "-".equals(trimmed)
                || "none".equalsIgnoreCase(trimmed) || "n/a".equalsIgnoreCase(trimmed)) {
            return emptyFallback;
        }
        String norm = trimmed.toUpperCase(Locale.ROOT).replace('-', '_');
        if (ALLOWED_GCM_ERROR_CODES.contains(norm) || NUMERIC_GCM_ERROR.matcher(norm).matches()) {
            return norm;
        }
        GmsConnectionState.DisconnectReason classified = GmsConnectionState.classifyDisconnectReason(norm);
        return classified != null ? classified.name() : "unknown";
    }

    private static String sanitizeIncidentStatus(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "unknown";
        String norm = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        return ALLOWED_INCIDENT_STATUSES.contains(norm) ? norm : "unknown";
    }

    /**
     * Builds a <=256 KiB slice containing the matched SERVICE header, Client section, and Enhanced
     * GcmService Diagnostics section (omitting large Client Queue / Affinity bloat) so dumps up to
     * 512 KiB retain full verdict + 24h stability parsing via {@link GmsConnectionState#parseDetailed}.
     */
    private static String buildCompactVerdictSlice(String[] lines, int userId) {
        int start = -1;
        int end = lines.length;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].startsWith("SERVICE ")) {
                if (start >= 0) {
                    end = i;
                    break;
                }
                Matcher sm = SERVICE_HEADER.matcher(lines[i]);
                if (sm.matches() && Integer.toString(userId).equals(sm.group(2))) {
                    start = i;
                }
            }
        }
        if (start < 0) return null;

        StringBuilder out = new StringBuilder(Math.min(262144, lines.length * 48));
        boolean skippingBloat = false;
        for (int i = start; i < end; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("Apps supporting client queue:")
                    || trimmed.startsWith("Affinity Scores:")
                    || trimmed.startsWith("High priority quota usage:")
                    || trimmed.startsWith("Queued messages:")) {
                skippingBloat = true;
                continue;
            }
            if (skippingBloat && stripBannerDecoration(trimmed).startsWith("Enhanced GcmService Diagnostics")) {
                skippingBloat = false;
            }
            if (skippingBloat) continue;
            if (out.length() + line.length() + 1 > 262144) {
                break;
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    private static String strictLatencyCell(String raw) {
        if (raw == null || raw.isEmpty()) return "-";
        return SAFE_LATENCY_CELL.matcher(raw).matches() ? raw : "unknown";
    }

    private static String stripBannerDecoration(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && (s.charAt(start) == '=' || s.charAt(start) == '-'
                || s.charAt(start) == ' ' || s.charAt(start) == '\t')) {
            start++;
        }
        while (end > start && (s.charAt(end - 1) == '=' || s.charAt(end - 1) == '-'
                || s.charAt(end - 1) == ' ' || s.charAt(end - 1) == '\t')) {
            end--;
        }
        return start >= end ? "" : s.substring(start, end);
    }

    private static String extractDetail(Pattern p, String text) {
        if (text == null || text.isEmpty()) return null;
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static Integer extractInt(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? parseIntOrNull(m.group(1)) : null;
    }

    private static Long extractLong(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? parseLongOrNull(m.group(1)) : null;
    }

    private static Integer parseIntOrNull(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Long parseLongOrNull(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}

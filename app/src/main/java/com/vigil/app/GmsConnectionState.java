package com.vigil.app;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only current fields from one GMS service in the requested profile can give a verdict. */
final class GmsConnectionState {
    private static final int MAX_DIAGNOSTICS_HEADER_LOOKAHEAD = 20;
    private static final Pattern SERVICE_HEADER = Pattern.compile("(?m)^SERVICE ");
    private static final Pattern SERVICE = Pattern.compile(
            "(?m)^SERVICE com\\.google\\.android\\.gms/(?:\\.|com\\.google\\.android\\.gms\\.)gcm\\.GcmService [0-9a-f]+ pid=([1-9][0-9]*) user=([0-9]+)\\s*$");
    private static final Pattern ENDPOINT = Pattern.compile("(?m)^\\s*connected=([^\\r\\n]+)$");
    private static final Pattern MANAGER = Pattern.compile(
            "(?m)^\\s*ReconnectManager (?:ON|OFF) (Connected|Disconnected|Connecting)\\s*$");
    private static final Pattern CLIENT = Pattern.compile("(?m)^\\s*Is client connected:\\s*(true|false)\\s*$");
    private static final Pattern CONNECT_TIME_LINE = Pattern.compile("(?m)^[ \\t]*connectTime=([^\\r\\n]*)$");
    private static final Pattern ACTIVE_CONNECT_TIME = Pattern.compile("^([0-9]{1,5}:[0-9]{2}(?::[0-9]{2})?)/00:00$");
    private static final Pattern TABLE_SEPARATOR = Pattern.compile("^[|+=-][ \\t|+=-]*$");
    private static final Pattern HOUR_CELL = Pattern.compile("^(?:\\d{4}-)?\\d{2}-\\d{2}[ \\t]+\\d{2}:\\d{2}$");
    private static final Pattern HOUR_ROW_PREFIX = Pattern.compile("^\\s*(?:\\d{4}-)?\\d{2}-\\d{2}[ \\t]+\\d{2}:\\d{2}\\b");
    private static final Pattern TIMESTAMPED_LOG_LINE = Pattern.compile("^(?:\\d{4}-)?\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}\\b.*");
    private static final Pattern LATENCY_SECONDS = Pattern.compile("^(\\d+)s$");
    private static final Pattern LATENCY_MILLIS = Pattern.compile("^(\\d+)ms$");
    private static final Pattern ERROR_CODE = Pattern.compile("^[A-Za-z0-9_.:/-]{1,64}$");
    static final long RECENT_UNACKED_BROADCAST_MAX_AGE_MS = 10L * 60_000L;
    static final long BROADCAST_FUTURE_SKEW_TOLERANCE_MS = 60_000L;
    private static final Pattern BROADCAST_EVENT_LINE = Pattern.compile(
            "^[ \\t]*(?:(\\d{4})-)?(\\d{2})-(\\d{2})[ \\t]+(\\d{2}):(\\d{2}):(\\d{2})\\.(\\d{3})[ \\t]+(?:net=-?\\d+:[ \\t]+)?"
                    + "(Successful broadcast to|No response to broadcast from|Failed to broadcast to stopped app)"
                    + "[ \\t]+([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)(?::(\\d+))?(?:[ \\t]+(\\([^\\r\\n]*\\)))?[ \\t]*$");
    private static final int MAX_UNACKNOWLEDGED_BROADCAST_PACKAGES = 1024;
    private static final int MAX_TRACKED_BROADCAST_PACKAGES = 4096;

    enum DisconnectReason {
        CONNECTION_CLOSED,
        CONNECTION_RESET,
        CONNECT_FAILED,
        HEARTBEAT_TIMEOUT,
        CONNECTION_REFUSED,
        NETWORK_TIMEOUT,
        NETWORK_UNAVAILABLE,
        TLS_FAILED,
        DNS_FAILED,
        AUTH_FAILED,
        IO_INTERRUPTED
    }

    static DisconnectReason classifyDisconnectReason(String rawError) {
        if (rawError == null) return null;
        String norm = rawError.trim().toUpperCase(Locale.ROOT).replace('-', '_').replaceAll("\\s+", "_");
        if (norm.isEmpty()) return null;
        if (norm.startsWith("ERR_") && norm.length() > 4) {
            norm = norm.substring(4);
        }
        switch (norm) {
            case "IO_FIN":
            case "IO_EOF":
            case "EOF":
            case "STREAM_CLOSED":
            case "SOCKET_CLOSED":
                return DisconnectReason.CONNECTION_CLOSED;
            case "IO_RESET":
            case "CONNECTION_RESET":
            case "CONN_RESET":
            case "ECONNRESET":
            case "BROKEN_PIPE":
            case "EPIPE":
                return DisconnectReason.CONNECTION_RESET;
            case "IO_CONNECTING":
            case "IO_CONNECT":
            case "CONNECT_FAILED":
            case "CONNECTION_FAILED":
                return DisconnectReason.CONNECT_FAILED;
            case "HEARTBEAT_ACK_TIMEOUT":
            case "HEARTBEAT_TIMEOUT":
            case "PING_TIMEOUT":
                return DisconnectReason.HEARTBEAT_TIMEOUT;
            case "CONNECTION_REFUSED_REMOTELY":
            case "CONNECTION_REFUSED":
            case "CONN_REFUSED":
            case "ECONNREFUSED":
                return DisconnectReason.CONNECTION_REFUSED;
            case "SOCKET_TIMEOUT":
            case "READ_TIMEOUT":
            case "WRITE_TIMEOUT":
            case "CONNECT_TIMEOUT":
            case "IO_TIMEOUT":
            case "TIMEOUT":
            case "READ_TIMED_OUT":
            case "TIMED_OUT":
                return DisconnectReason.NETWORK_TIMEOUT;
            case "NETWORK_LOST":
            case "NO_NETWORK":
            case "NETWORK_UNAVAILABLE":
            case "NETWORK_DISCONNECTED":
            case "NO_ROUTE":
            case "ENETUNREACH":
            case "EHOSTUNREACH":
                return DisconnectReason.NETWORK_UNAVAILABLE;
            case "IO_EXCEPTION":
            case "IO_ERROR":
            case "IO_READ":
            case "IO_WRITE":
                return DisconnectReason.IO_INTERRUPTED;
            default:
                break;
        }
        if (norm.contains("HEARTBEAT") && norm.contains("TIMEOUT")) return DisconnectReason.HEARTBEAT_TIMEOUT;
        if (norm.startsWith("SSL_") || norm.startsWith("TLS_") || norm.contains("HANDSHAKE") || norm.startsWith("CERT_")) {
            return DisconnectReason.TLS_FAILED;
        }
        if (norm.startsWith("DNS_") || norm.contains("UNKNOWN_HOST") || norm.contains("UNRESOLVED_HOST")) {
            return DisconnectReason.DNS_FAILED;
        }
        if (norm.startsWith("AUTH_") || norm.startsWith("LOGIN_") || norm.startsWith("AUTHENTICATION_")
                || "UNAUTHENTICATED".equals(norm)) {
            return DisconnectReason.AUTH_FAILED;
        }
        return null;
    }

    record Stability(
            String sessionUptime,
            Integer totalDrops24h,
            Integer maxLatencySec24h,
            String dominantError24h) {
        static final Stability NONE = new Stability(null, null, null, null);

        boolean hasAny() {
            return sessionUptime != null || totalDrops24h != null;
        }
    }

    record UnacknowledgedBroadcast(long ageMs, String eventKey) {
        UnacknowledgedBroadcast {
            eventKey = eventKey == null ? "" : eventKey;
        }
    }

    record QueryResult(
            EnhancedStatus.Result result,
            Stability stability,
            Map<String, UnacknowledgedBroadcast> unacknowledgedBroadcasts) {
        QueryResult {
            result = result == null ? EnhancedStatus.Result.READ_FAILED : result;
            stability = stability == null ? Stability.NONE : stability;
            if (unacknowledgedBroadcasts == null || unacknowledgedBroadcasts.isEmpty()) {
                unacknowledgedBroadcasts = Collections.emptyMap();
            } else {
                Map<String, UnacknowledgedBroadcast> copy = new LinkedHashMap<>();
                for (Map.Entry<String, UnacknowledgedBroadcast> entry : unacknowledgedBroadcasts.entrySet()) {
                    String pkg = entry.getKey();
                    UnacknowledgedBroadcast ev = entry.getValue();
                    if (pkg != null && !pkg.isEmpty() && ev != null
                            && ev.ageMs() >= 0L && ev.ageMs() < RECENT_UNACKED_BROADCAST_MAX_AGE_MS) {
                        copy.put(pkg, ev);
                    }
                }
                unacknowledgedBroadcasts = copy.isEmpty()
                        ? Collections.emptyMap()
                        : Collections.unmodifiableMap(copy);
            }
        }

        QueryResult(EnhancedStatus.Result result, Stability stability) {
            this(result, stability, Collections.emptyMap());
        }

        QueryResult(
                EnhancedStatus.Result result,
                Stability stability,
                Set<String> unacknowledgedBroadcastPackages) {
            this(result, stability, zeroAgeBroadcastMap(unacknowledgedBroadcastPackages));
        }

        Set<String> unacknowledgedBroadcastPackages() {
            return unacknowledgedBroadcasts.isEmpty()
                    ? Collections.emptySet()
                    : Collections.unmodifiableSet(unacknowledgedBroadcasts.keySet());
        }

        Map<String, Long> unacknowledgedBroadcastAgesMs() {
            if (unacknowledgedBroadcasts.isEmpty()) return Collections.emptyMap();
            Map<String, Long> ages = new LinkedHashMap<>();
            for (Map.Entry<String, UnacknowledgedBroadcast> entry : unacknowledgedBroadcasts.entrySet()) {
                ages.put(entry.getKey(), entry.getValue().ageMs());
            }
            return Collections.unmodifiableMap(ages);
        }

        private static Map<String, UnacknowledgedBroadcast> zeroAgeBroadcastMap(Set<String> packages) {
            if (packages == null || packages.isEmpty()) return Collections.emptyMap();
            Map<String, UnacknowledgedBroadcast> map = new LinkedHashMap<>();
            for (String pkg : packages) {
                if (pkg != null && !pkg.isEmpty()) {
                    map.put(pkg, new UnacknowledgedBroadcast(0L, "synthetic:" + pkg));
                }
            }
            return map;
        }
    }

    static EnhancedStatus.Result parse(String dump, int userId) {
        return parseDetailed(dump, userId).result();
    }

    static QueryResult parseDetailed(String dump, int userId) {
        return parseDetailed(dump, userId, System.currentTimeMillis(), ZoneId.systemDefault());
    }

    static QueryResult parseDetailed(String dump, int userId, long nowWallMs, ZoneId zone) {
        if (dump == null || dump.length() > 262144) return new QueryResult(EnhancedStatus.Result.NO_DATA, Stability.NONE);
        EnhancedStatus.Result failure = detectCommandFailure(dump);
        if (failure != null) return new QueryResult(failure, Stability.NONE);
        Matcher headers = SERVICE_HEADER.matcher(dump);
        if (!headers.find() || headers.find()) return new QueryResult(EnhancedStatus.Result.FORMAT_UNSUPPORTED, Stability.NONE);
        Matcher service = SERVICE.matcher(dump);
        if (!service.find()) return new QueryResult(EnhancedStatus.Result.FORMAT_UNSUPPORTED, Stability.NONE);
        if (!Integer.toString(userId).equals(service.group(2)))
            return new QueryResult(EnhancedStatus.Result.FORMAT_UNSUPPORTED, Stability.NONE);
        int start = service.end();
        String serviceBody = dump.substring(start);
        // Another service/profile must never supply the state for this application.
        if (service.find() || SERVICE_HEADER.matcher(serviceBody).find())
            return new QueryResult(EnhancedStatus.Result.FORMAT_UNSUPPORTED, Stability.NONE);
        String current = serviceBody;
        int end = current.indexOf("Apps supporting client queue:");
        int diagStart = findEnhancedDiagnosticsHeadingOffset(current);
        if (diagStart >= 0 && (end < 0 || diagStart < end)) {
            end = diagStart;
        }
        if (end >= 0) current = current.substring(0, end);
        if (!current.matches("(?s)^\\s*Client:.*"))
            return new QueryResult(EnhancedStatus.Result.FORMAT_UNSUPPORTED, Stability.NONE);

        EnhancedStatus.Result verdict = parseCurrentVerdict(current);
        if (verdict != EnhancedStatus.Result.CONNECTED && verdict != EnhancedStatus.Result.DISCONNECTED) {
            return new QueryResult(verdict, Stability.NONE);
        }

        // Optional stability telemetry must never alter or downgrade a valid live verdict.
        String sessionUptime = verdict == EnhancedStatus.Result.CONNECTED ? parseSessionUptime(current) : null;
        TableSummary summary = parseEnhancedDiagnosticsTable(serviceBody);
        Stability stability = summary == null
                ? (sessionUptime == null ? Stability.NONE : new Stability(sessionUptime, null, null, null))
                : new Stability(sessionUptime, summary.totalDrops, summary.maxLatencySec, summary.dominantError);
        Map<String, UnacknowledgedBroadcast> unacknowledged =
                parseUnacknowledgedBroadcasts(current, userId, nowWallMs, zone);
        return new QueryResult(verdict, stability, unacknowledged);
    }

    private static final class BroadcastOutcome {
        final long eventWallMs;
        final boolean unacknowledged;
        final String eventKey;

        BroadcastOutcome(long eventWallMs, boolean unacknowledged, String eventKey) {
            this.eventWallMs = eventWallMs;
            this.unacknowledged = unacknowledged;
            this.eventKey = eventKey;
        }
    }

    static Map<String, UnacknowledgedBroadcast> parseUnacknowledgedBroadcasts(
            String currentSection, int userId, long nowWallMs, ZoneId zone) {
        if (currentSection == null || currentSection.isEmpty() || userId < 0) {
            return Collections.emptyMap();
        }
        ZoneId effectiveZone = zone != null ? zone : ZoneId.systemDefault();
        int nowYear = Instant.ofEpochMilli(nowWallMs).atZone(effectiveZone).getYear();
        long upperBoundMs = nowWallMs >= Long.MAX_VALUE - BROADCAST_FUTURE_SKEW_TOLERANCE_MS
                ? Long.MAX_VALUE
                : nowWallMs + BROADCAST_FUTURE_SKEW_TOLERANCE_MS;
        Map<String, BroadcastOutcome> latestByPkg = new LinkedHashMap<>();
        String[] lines = currentSection.split("\\r?\\n", -1);
        for (String line : lines) {
            if (!line.contains("broadcast")) continue;
            Matcher matcher = BROADCAST_EVENT_LINE.matcher(line);
            if (!matcher.matches()) continue;
            String action = matcher.group(8);
            String pkg = matcher.group(9);
            if (!LockedAppsParser.isValidPackageId(pkg)) continue;
            String userSuffix = matcher.group(10);
            if (userSuffix != null) {
                Long eventUser = parseNonNegativeLong(userSuffix);
                if (eventUser == null || eventUser != userId) continue;
            }
            Long eventWallMs = parseBroadcastEventTimestamp(matcher, nowWallMs, nowYear, effectiveZone);
            if (eventWallMs == null || eventWallMs > upperBoundMs) continue;
            boolean isUnacked = "No response to broadcast from".equals(action);
            String details = matcher.group(11);
            String eventKey = details != null ? (eventWallMs + "|" + details) : Long.toString(eventWallMs);
            BroadcastOutcome existing = latestByPkg.get(pkg);
            if (existing == null) {
                if (latestByPkg.size() >= MAX_TRACKED_BROADCAST_PACKAGES) continue;
                latestByPkg.put(pkg, new BroadcastOutcome(eventWallMs, isUnacked, eventKey));
            } else if (eventWallMs >= existing.eventWallMs) {
                latestByPkg.put(pkg, new BroadcastOutcome(eventWallMs, isUnacked, eventKey));
            }
        }
        if (latestByPkg.isEmpty()) return Collections.emptyMap();
        Map<String, UnacknowledgedBroadcast> unacked = new LinkedHashMap<>();
        for (Map.Entry<String, BroadcastOutcome> entry : latestByPkg.entrySet()) {
            BroadcastOutcome outcome = entry.getValue();
            if (!outcome.unacknowledged) continue;
            long ageMs = outcome.eventWallMs >= nowWallMs ? 0L : nowWallMs - outcome.eventWallMs;
            if (ageMs < RECENT_UNACKED_BROADCAST_MAX_AGE_MS) {
                unacked.put(entry.getKey(), new UnacknowledgedBroadcast(ageMs, outcome.eventKey));
                if (unacked.size() >= MAX_UNACKNOWLEDGED_BROADCAST_PACKAGES) break;
            }
        }
        return unacked.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(unacked);
    }

    private static Long parseBroadcastEventTimestamp(
            Matcher matcher, long nowWallMs, int nowYear, ZoneId zone) {
        try {
            String rawYear = matcher.group(1);
            int month = Integer.parseInt(matcher.group(2));
            int day = Integer.parseInt(matcher.group(3));
            int hour = Integer.parseInt(matcher.group(4));
            int minute = Integer.parseInt(matcher.group(5));
            int second = Integer.parseInt(matcher.group(6));
            int millis = Integer.parseInt(matcher.group(7));
            int nanos = millis * 1_000_000;
            if (rawYear != null) {
                int year = Integer.parseInt(rawYear);
                return LocalDateTime.of(year, month, day, hour, minute, second, nanos)
                        .atZone(zone)
                        .toInstant()
                        .toEpochMilli();
            }
            Long bestEpochMs = null;
            long bestDistance = Long.MAX_VALUE;
            int[] candidateYears = { nowYear, nowYear - 1, nowYear + 1 };
            for (int year : candidateYears) {
                try {
                    ZonedDateTime candidate = LocalDateTime.of(
                            year, month, day, hour, minute, second, nanos).atZone(zone);
                    long epochMs = candidate.toInstant().toEpochMilli();
                    long distance = Math.abs(epochMs - nowWallMs);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        bestEpochMs = epochMs;
                    }
                } catch (DateTimeException ignored) { }
            }
            return bestEpochMs;
        } catch (NumberFormatException | DateTimeException ignored) {
            return null;
        }
    }

    private static EnhancedStatus.Result parseCurrentVerdict(String current) {
        Matcher client = CLIENT.matcher(current);
        if (client.find()) {
            boolean live = Boolean.parseBoolean(client.group(1));
            if (client.find()) return EnhancedStatus.Result.FORMAT_UNSUPPORTED;
            Matcher oldState = MANAGER.matcher(current);
            if (oldState.find()) {
                if (live != "Connected".equals(oldState.group(1)) || oldState.find())
                    return EnhancedStatus.Result.FORMAT_UNSUPPORTED;
            }
            Matcher peer = ENDPOINT.matcher(current);
            String address = peer.find() ? peer.group(1).trim() : null;
            if (peer.find()) return EnhancedStatus.Result.FORMAT_UNSUPPORTED;
            // GMS 26.11: this current-client flag changes with the actual Diagnostics server state.
            if (live && isServer(address)) return EnhancedStatus.Result.CONNECTED;
            if (!live && (address == null || isEmpty(address))) return EnhancedStatus.Result.DISCONNECTED;
            return EnhancedStatus.Result.FORMAT_UNSUPPORTED;
        }
        Matcher endpoint = ENDPOINT.matcher(current), manager = MANAGER.matcher(current);
        if (!endpoint.find() || !manager.find()) return EnhancedStatus.Result.FORMAT_UNSUPPORTED;
        String peer = endpoint.group(1).trim(), state = manager.group(1);
        if (endpoint.find() || manager.find()) return EnhancedStatus.Result.FORMAT_UNSUPPORTED;
        if (isServer(peer) && "Connected".equals(state)) return EnhancedStatus.Result.CONNECTED;
        if (isEmpty(peer) && ("Disconnected".equals(state) || "Connecting".equals(state)))
            return EnhancedStatus.Result.DISCONNECTED;
        return EnhancedStatus.Result.FORMAT_UNSUPPORTED;
    }

    private static String parseSessionUptime(String current) {
        Matcher line = CONNECT_TIME_LINE.matcher(current);
        if (!line.find()) return null;
        String raw = line.group(1).trim();
        if (line.find()) return null; // Reject duplicate connectTime lines.
        Matcher active = ACTIVE_CONNECT_TIME.matcher(raw);
        return active.matches() ? active.group(1) : null;
    }

    private static final class TableSummary {
        final int totalDrops;
        final int maxLatencySec;
        final String dominantError;

        TableSummary(int totalDrops, int maxLatencySec, String dominantError) {
            this.totalDrops = totalDrops;
            this.maxLatencySec = maxLatencySec;
            this.dominantError = dominantError;
        }
    }

    private static final class ErrorAccumulator {
        long dropsWeight;
        int lastRowIndex;
    }

    private static TableSummary parseEnhancedDiagnosticsTable(String serviceBody) {
        String[] lines = serviceBody.split("\\r?\\n", -1);
        int headingIndex = -1;
        for (int i = 0; i < lines.length; i++) {
            if (isEnhancedDiagnosticsHeading(lines[i])) {
                headingIndex = i;
                break;
            }
        }
        if (headingIndex < 0) return null;

        int headerIndex = -1;
        int lookaheadLimit = Math.min(lines.length - 1, headingIndex + MAX_DIAGNOSTICS_HEADER_LOOKAHEAD);
        for (int i = headingIndex + 1; i <= lookaheadLimit; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty()) continue;
            if (TABLE_SEPARATOR.matcher(trimmed).matches()) continue;
            if (trimmed.startsWith("Apps supporting client queue:")) break;
            if (isSectionBannerLine(trimmed)) {
                if (is24HourActivitySubheading(trimmed)) continue;
                break;
            }
            if (trimmed.contains("|")) {
                String[] parts = lines[i].split("\\|", -1);
                String firstCell = parts[0].trim();
                if (isHourTableHeaderCell(firstCell)) {
                    headerIndex = i;
                    break;
                }
                if (HOUR_CELL.matcher(firstCell).matches()
                        || HOUR_ROW_PREFIX.matcher(lines[i]).find()
                        || (firstCell.isEmpty() && parts.length > 1 && HOUR_CELL.matcher(parts[1].trim()).matches())) {
                    return null;
                }
                return null;
            }
            if (HOUR_ROW_PREFIX.matcher(lines[i]).find()) {
                return null;
            }
            if (isAllowedDiagnosticsMetadataLine(trimmed)) {
                continue;
            }
            break;
        }
        if (headerIndex < 0) return null;

        String[] headerParts = lines[headerIndex].split("\\|", -1);
        if (headerParts.length < 3 || !isHourTableHeaderCell(headerParts[0].trim())) return null;

        int dropsIdx = -1;
        int maxLatIdx = -1;
        int errorIdx = -1;
        for (int col = 1; col < headerParts.length; col++) {
            String name = headerParts[col].trim();
            if ("Drops".equals(name)) {
                if (dropsIdx >= 0) return null;
                dropsIdx = col;
            } else if ("MaxLat".equals(name)) {
                if (maxLatIdx >= 0) return null;
                maxLatIdx = col;
            } else if ("Primary Error".equals(name)) {
                if (errorIdx >= 0) return null;
                errorIdx = col;
            }
        }
        if (dropsIdx < 0 || maxLatIdx < 0) return null;

        long totalDrops = 0L;
        int maxLatencySec = 0;
        int rowCount = 0;
        Set<String> seenHours = new HashSet<>();
        Map<String, ErrorAccumulator> errorWeights = new LinkedHashMap<>();

        for (int i = headerIndex + 1; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty()) {
                if (rowCount > 0) break;
                continue;
            }
            if (TABLE_SEPARATOR.matcher(trimmed).matches()) {
                if (rowCount > 0) break;
                continue;
            }
            if (!trimmed.contains("|")) {
                if (HOUR_ROW_PREFIX.matcher(lines[i]).find()) {
                    return null;
                }
                if (rowCount > 0) break;
                return null;
            }

            String[] parts = lines[i].split("\\|", -1);
            if (parts.length != headerParts.length) return null;

            String hourCell = parts[0].trim();
            if (!HOUR_CELL.matcher(hourCell).matches()) return null;
            if (!seenHours.add(hourCell.replaceAll("[ \\t]+", " "))) return null;

            Long drops = parseNonNegativeLong(parts[dropsIdx].trim());
            if (drops == null) return null;

            Integer latSec = parseLatencySeconds(parts[maxLatIdx].trim());
            if (latSec == null) return null;

            totalDrops = saturatingAdd(totalDrops, drops);
            if (latSec > maxLatencySec) maxLatencySec = latSec;

            if (errorIdx >= 0 && drops > 0L) {
                String err = parts[errorIdx].trim();
                if (!isPlaceholderError(err) && ERROR_CODE.matcher(err).matches()) {
                    ErrorAccumulator acc = errorWeights.get(err);
                    if (acc == null) {
                        acc = new ErrorAccumulator();
                        errorWeights.put(err, acc);
                    }
                    acc.dropsWeight = saturatingAdd(acc.dropsWeight, drops);
                    acc.lastRowIndex = rowCount;
                }
            }
            rowCount++;
        }

        if (rowCount == 0) return null;

        String dominantError = null;
        if (totalDrops > 0L) {
            long bestWeight = -1L;
            int bestLastRow = -1;
            for (Map.Entry<String, ErrorAccumulator> entry : errorWeights.entrySet()) {
                ErrorAccumulator acc = entry.getValue();
                if (acc.dropsWeight > bestWeight
                        || (acc.dropsWeight == bestWeight && acc.lastRowIndex > bestLastRow)) {
                    bestWeight = acc.dropsWeight;
                    bestLastRow = acc.lastRowIndex;
                    dominantError = entry.getKey();
                }
            }
        }
        int clampedDrops = (int) Math.min(Integer.MAX_VALUE, totalDrops);
        return new TableSummary(clampedDrops, maxLatencySec, dominantError);
    }

    private static EnhancedStatus.Result detectCommandFailure(String dump) {
        if (!SERVICE_HEADER.matcher(dump).find()) {
            EnhancedStatus.Result cmdFailure = CommandOutput.failure(dump);
            if (cmdFailure != null) return cmdFailure;
            if (dump.contains("No services match:") || dump.contains("pid=(not running)"))
                return EnhancedStatus.Result.SERVICE_UNAVAILABLE;
            String lowerDump = dump.toLowerCase(Locale.ROOT);
            if (dump.contains("DUMP TIMEOUT") || lowerDump.contains("timed out"))
                return EnhancedStatus.Result.TIMEOUT;
            if (dump.contains("Failure while dumping") || dump.contains("RemoteException"))
                return EnhancedStatus.Result.READ_FAILED;
            return null;
        }
        boolean seenServiceHeader = false;
        String[] lines = dump.split("\\r?\\n", -1);
        for (String rawLine : lines) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) continue;
            if (!seenServiceHeader) {
                if (rawLine.startsWith("SERVICE ")) {
                    seenServiceHeader = true;
                    if (rawLine.contains("pid=(not running)")) {
                        return EnhancedStatus.Result.SERVICE_UNAVAILABLE;
                    }
                    continue;
                }
                EnhancedStatus.Result preFailure = CommandOutput.failure(trimmed);
                if (preFailure != null) return preFailure;
            }
            if (trimmed.contains("***") && trimmed.contains("DUMP TIMEOUT")) {
                return EnhancedStatus.Result.TIMEOUT;
            }
            if (trimmed.contains("|") || TIMESTAMPED_LOG_LINE.matcher(trimmed).matches()) {
                continue;
            }
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.startsWith("permission denial")
                    || lower.startsWith("permission denied")
                    || lower.startsWith("securityexception")
                    || lower.startsWith("java.lang.securityexception")
                    || lower.startsWith("operation not permitted")) {
                return EnhancedStatus.Result.SYSTEM_RESTRICTED;
            }
            if (lower.startsWith("no services match:")
                    || (rawLine.startsWith("SERVICE ") && lower.contains("pid=(not running)"))) {
                return EnhancedStatus.Result.SERVICE_UNAVAILABLE;
            }
            if (trimmed.contains("DUMP TIMEOUT")
                    || lower.startsWith("timed out")
                    || lower.startsWith("dump timed out")
                    || lower.startsWith("service dump timed out")) {
                return EnhancedStatus.Result.TIMEOUT;
            }
            if (lower.startsWith("failure while dumping")
                    || lower.startsWith("error dumping service")
                    || lower.startsWith("remoteexception")
                    || lower.startsWith("android.os.remoteexception")
                    || lower.startsWith("deadobjectexception")
                    || lower.startsWith("android.os.deadobjectexception")) {
                return EnhancedStatus.Result.READ_FAILED;
            }
        }
        return null;
    }

    private static int findEnhancedDiagnosticsHeadingOffset(String text) {
        int lineStart = 0;
        int len = text.length();
        while (lineStart <= len) {
            int nl = text.indexOf('\n', lineStart);
            int lineEnd = nl >= 0 ? nl : len;
            int trimCr = (lineEnd > lineStart && text.charAt(lineEnd - 1) == '\r') ? lineEnd - 1 : lineEnd;
            if (isEnhancedDiagnosticsHeading(text.substring(lineStart, trimCr))) {
                return lineStart;
            }
            if (nl < 0) break;
            lineStart = nl + 1;
        }
        return -1;
    }

    private static boolean isEnhancedDiagnosticsHeading(String line) {
        String core = stripBannerDecoration(line.trim());
        return !core.isEmpty() && core.startsWith("Enhanced GcmService Diagnostics");
    }

    private static boolean isSectionBannerLine(String trimmed) {
        return trimmed.startsWith("---") || trimmed.endsWith("---")
                || trimmed.startsWith("===") || trimmed.endsWith("===");
    }

    private static boolean isHourTableHeaderCell(String firstCell) {
        String normalized = firstCell.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
        return normalized.equals("hour") || normalized.equals("hour (utc)");
    }

    private static boolean is24HourActivitySubheading(String trimmed) {
        if (trimmed.contains("|")) return false;
        String core = stripBannerDecoration(trimmed);
        if (core.isEmpty()) return false;
        String normalized = core.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return normalized.equals("24-hour hourly activity & anomaly summary")
                || normalized.equals("24-hour hourly activity summary")
                || normalized.equals("24-hour hourly activity");
    }

    private static boolean isAllowedDiagnosticsMetadataLine(String trimmed) {
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return lower.startsWith("diagnostics uptime:");
    }

    private static String stripBannerDecoration(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && (s.charAt(start) == '=' || s.charAt(start) == '-' || s.charAt(start) == ' ' || s.charAt(start) == '\t')) {
            start++;
        }
        while (end > start && (s.charAt(end - 1) == '=' || s.charAt(end - 1) == '-' || s.charAt(end - 1) == ' ' || s.charAt(end - 1) == '\t')) {
            end--;
        }
        return start >= end ? "" : s.substring(start, end);
    }

    private static Long parseNonNegativeLong(String raw) {
        if (raw.isEmpty()) return null;
        try {
            long value = Long.parseLong(raw);
            return value >= 0L ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer parseLatencySeconds(String raw) {
        if (raw.isEmpty() || "-".equals(raw)) return 0;
        String lower = raw.toLowerCase(Locale.ROOT);
        if ("none".equals(lower) || "n/a".equals(lower)) return 0;
        Matcher sec = LATENCY_SECONDS.matcher(raw);
        if (sec.matches()) {
            Long parsed = parseNonNegativeLong(sec.group(1));
            return parsed == null ? null : (int) Math.min(Integer.MAX_VALUE, parsed);
        }
        Matcher ms = LATENCY_MILLIS.matcher(raw);
        if (ms.matches()) {
            Long parsed = parseNonNegativeLong(ms.group(1));
            return parsed == null ? null : (int) Math.min(Integer.MAX_VALUE, parsed / 1000L);
        }
        return null;
    }

    private static boolean isPlaceholderError(String err) {
        if (err.isEmpty() || "-".equals(err)) return true;
        String lower = err.toLowerCase(Locale.ROOT);
        return "none".equals(lower) || "n/a".equals(lower) || "null".equals(lower);
    }

    private static long saturatingAdd(long a, long b) {
        if (Long.MAX_VALUE - a < b) return Long.MAX_VALUE;
        return a + b;
    }

    private static boolean isServer(String peer) {
        return peer != null && peer.matches("(?:mtalk|alt[1-8]-mtalk)\\.google\\.com/[^,\\s]+,port=(?:5228|5229|5230|443)");
    }
    private static boolean isEmpty(String peer) { return "null".equals(peer) || "false".equals(peer) || "none".equals(peer); }
}

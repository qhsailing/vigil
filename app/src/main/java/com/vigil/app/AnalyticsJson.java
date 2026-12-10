package com.vigil.app;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Dependency-free RFC 8259 JSON encoder with structural privacy guards for PostHog /batch/
 * ingestion and human-readable sample payload rendering.
 */
final class AnalyticsJson {
    static final int MAX_KEY_LENGTH = 64;
    static final int MAX_STRING_VALUE_LENGTH = 128;
    static final String KEY_PACKAGE_NAME = "package_name";
    static final String EVENT_WATCHED_APP_SIGNAL = "watched_app_signal";

    private static final DateTimeFormatter UTC_DAY_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'00:00:00'Z'", Locale.ROOT)
                    .withZone(ZoneOffset.UTC);

    record EventRecord(
            String event,
            String distinctId,
            String eventUuid,
            String isoTimestampUtc,
            Map<String, Object> properties,
            boolean unlinked,
            long enqueuedElapsedMs,
            int attempts) {
        EventRecord {
            properties = properties == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
        }

        EventRecord withIncrementedAttempts() {
            return new EventRecord(
                    event,
                    distinctId,
                    eventUuid,
                    isoTimestampUtc,
                    properties,
                    unlinked,
                    enqueuedElapsedMs,
                    attempts + 1);
        }
    }

    private AnalyticsJson() { }

    static String formatIsoUtcSeconds(long epochMillis) {
        return Instant.ofEpochMilli(epochMillis).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    /** Coarsens timestamp to UTC calendar day midnight so unlinked signals cannot be second-correlated. */
    static String formatIsoUtcDay(long epochMillis) {
        return UTC_DAY_FORMATTER.format(Instant.ofEpochMilli(epochMillis));
    }

    /**
     * Builds a sanitized property map enforcing structural privacy invariants:
     * 1) Always sets "$process_person_profile": false and "$ip": "0.0.0.0".
     * 2) Only allows controlled String (<= 128 chars, no control chars), Boolean, Integer, and Long.
     * 3) Blocks any package-name property unless explicitly opted in for an unlinked signal.
     */
    static Map<String, Object> sanitizeProperties(Map<String, Object> rawProps, boolean allowPackageName) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("$process_person_profile", Boolean.FALSE);
        out.put("$ip", "0.0.0.0");
        if (rawProps == null) {
            return Collections.unmodifiableMap(out);
        }
        for (Map.Entry<String, Object> entry : rawProps.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (!isValidKey(key) || value == null) continue;
            if ("$process_person_profile".equals(key) || "$ip".equals(key)) continue;
            String lowerKey = key.toLowerCase(Locale.ROOT);
            if (lowerKey.contains("package")) {
                if (!allowPackageName || !KEY_PACKAGE_NAME.equals(key) || !(value instanceof String)) {
                    continue;
                }
                String cleanPkg = AnalyticsConfig.sanitizePackageName((String) value);
                if (cleanPkg != null) {
                    out.put(KEY_PACKAGE_NAME, cleanPkg);
                }
                continue;
            }
            if (value instanceof Boolean || value instanceof Integer || value instanceof Long) {
                out.put(key, value);
            } else if (value instanceof String) {
                String text = ((String) value).trim();
                if (!text.isEmpty()
                        && text.length() <= MAX_STRING_VALUE_LENGTH
                        && !containsControlChars(text)) {
                    out.put(key, text);
                }
            }
        }
        return Collections.unmodifiableMap(out);
    }

    /**
     * Encodes a PostHog /batch/ payload while enforcing batch isolation at serialization time:
     * - Unlinked signals must only be encoded as a single-element batch of `watched_app_signal`.
     * - Regular events must never carry `package_name` or `watched_app_signal`.
     */
    static String encodeBatchPayload(String apiKey, List<EventRecord> batch) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"api_key\":");
        appendJsonString(sb, apiKey == null ? "" : apiKey);
        sb.append(",\"historical_migration\":false,\"batch\":[");
        if (batch != null) {
            boolean multiItemBatch = batch.size() > 1;
            boolean first = true;
            for (EventRecord record : batch) {
                if (!isSerializableRecord(record, multiItemBatch)) {
                    continue;
                }
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"event\":");
                appendJsonString(sb, record.event());
                sb.append(",\"distinct_id\":");
                appendJsonString(sb, record.distinctId());
                if (record.eventUuid() != null && !record.eventUuid().isEmpty()) {
                    sb.append(",\"uuid\":");
                    appendJsonString(sb, record.eventUuid());
                }
                sb.append(",\"timestamp\":");
                appendJsonString(sb, record.isoTimestampUtc() != null
                        ? record.isoTimestampUtc()
                        : (record.unlinked()
                                ? formatIsoUtcDay(System.currentTimeMillis())
                                : formatIsoUtcSeconds(System.currentTimeMillis())));
                sb.append(",\"properties\":");
                appendJsonObject(sb, record.properties());
                sb.append('}');
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    private static boolean isSerializableRecord(EventRecord record, boolean multiItemBatch) {
        if (record == null || !isValidKey(record.event()) || record.distinctId() == null) {
            return false;
        }
        if (record.unlinked()) {
            if (multiItemBatch || !EVENT_WATCHED_APP_SIGNAL.equals(record.event())) {
                return false;
            }
            Object pkg = record.properties().get(KEY_PACKAGE_NAME);
            return pkg instanceof String && AnalyticsConfig.sanitizePackageName((String) pkg) != null;
        }
        if (EVENT_WATCHED_APP_SIGNAL.equals(record.event())) {
            return false;
        }
        for (String key : record.properties().keySet()) {
            if (key != null && key.toLowerCase(Locale.ROOT).contains("package")) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) return true;
        }
        return false;
    }

    private static boolean isValidKey(String key) {
        if (key == null || key.isEmpty() || key.length() > MAX_KEY_LENGTH) return false;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_' || c == '$';
            if (!allowed) return false;
        }
        return true;
    }

    private static void appendJsonObject(StringBuilder sb, Map<String, Object> map) {
        sb.append('{');
        if (map != null && !map.isEmpty()) {
            boolean first = true;
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                appendJsonString(sb, entry.getKey());
                sb.append(':');
                appendJsonValue(sb, entry.getValue());
            }
        }
        sb.append('}');
    }

    private static void appendJsonValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Boolean) {
            sb.append(((Boolean) value) ? "true" : "false");
        } else if (value instanceof Integer || value instanceof Long) {
            sb.append(value.toString());
        } else {
            appendJsonString(sb, value.toString());
        }
    }

    static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        if (value != null) {
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '"': sb.append("\\\""); break;
                    case '\\': sb.append("\\\\"); break;
                    case '\b': sb.append("\\b"); break;
                    case '\f': sb.append("\\f"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    case '\t': sb.append("\\t"); break;
                    default:
                        if (c < 0x20 || c == '\u2028' || c == '\u2029') {
                            sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                        } else {
                            sb.append(c);
                        }
                        break;
                }
            }
        }
        sb.append('"');
    }
}

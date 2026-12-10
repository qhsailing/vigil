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
                appendJsonObject(sb, record.properties(), -1);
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

    /** Exact pretty-printed sample of a real regular `diagnostic_snapshot` payload (no package names). */
    static String buildPrettyRegularSampleJson(
            String appVersionName,
            int appVersionCode,
            String channel,
            int sdkInt,
            String romFamily,
            boolean grantReady,
            String watchedBucket) {
        String safeVersion = (appVersionName == null || appVersionName.isEmpty()) ? "1.4.1" : appVersionName;
        String safeChannel = (channel == null || channel.isEmpty()) ? "stable" : channel;
        String safeRom = (romFamily == null || romFamily.isEmpty()) ? "other" : romFamily;
        String safeWatched = (watchedBucket == null || watchedBucket.isEmpty()) ? "1_3" : watchedBucket;
        boolean hyperOs = safeRom.startsWith("hyperos_") || "miui".equals(safeRom);

        Map<String, Object> regularProps = new LinkedHashMap<>();
        regularProps.put("$lib", "vigil-android");
        regularProps.put("$lib_version", safeVersion);
        regularProps.put("app_version_code", appVersionCode);
        regularProps.put("channel", safeChannel);
        regularProps.put("android_api", sdkInt);
        regularProps.put("rom_family", safeRom);
        regularProps.put("grant_ready", grantReady);
        regularProps.put("fcm_status", grantReady ? "connected" : "ungranted");
        regularProps.put("network_state", "reachable");
        regularProps.put("gms_available", "true");
        regularProps.put("auto_sync", "true");
        regularProps.put("gms_doze_exempt", "true");
        regularProps.put("gms_unrestricted_state", hyperOs ? "listed" : "not_applicable");
        regularProps.put("env_badge", grantReady ? "healthy" : "incomplete");
        regularProps.put("drops_24h_bucket", grantReady ? "0" : "unavailable");
        regularProps.put("max_delay_24h_bucket", grantReady ? "1_60s" : "unavailable");
        regularProps.put("dominant_disconnect_reason", "none");
        regularProps.put("freezes_24h_bucket", grantReady ? "0" : "unavailable");
        regularProps.put("freeze_net_suspended", grantReady ? "false" : "unavailable");
        regularProps.put("deep_doze_state", grantReady ? "normal" : "unavailable");
        regularProps.put("watched_apps_bucket", safeWatched);
        regularProps.put("watched_attention_bucket", "0");
        Map<String, Object> sanitizedRegular = sanitizeProperties(regularProps, false);

        StringBuilder sb = new StringBuilder(640);
        sb.append("{\n");
        sb.append("  \"event\": \"diagnostic_snapshot\",\n");
        sb.append("  \"distinct_id\": \"00000000-0000-4000-8000-000000000000\",\n");
        sb.append("  \"uuid\": \"22222222-2222-4222-8222-222222222222\",\n");
        sb.append("  \"timestamp\": \"2026-01-01T12:00:00Z\",\n");
        sb.append("  \"properties\": ");
        appendJsonObject(sb, sanitizedRegular, 2);
        sb.append("\n}");
        return sb.toString();
    }

    /** Exact pretty-printed sample of an unlinked `watched_app_signal` payload (day-level UTC timestamp). */
    static String buildPrettyUnlinkedSampleJson(String romFamily) {
        String safeRom = (romFamily == null || romFamily.isEmpty()) ? "other" : romFamily;

        Map<String, Object> unlinkedProps = new LinkedHashMap<>();
        unlinkedProps.put("$lib", "vigil-android");
        unlinkedProps.put("rom_family", safeRom);
        unlinkedProps.put("trigger", "daily_sample");
        unlinkedProps.put(KEY_PACKAGE_NAME, "org.example.messenger");
        unlinkedProps.put("declares_fcm", Boolean.TRUE);
        unlinkedProps.put("autostart", "enabled");
        unlinkedProps.put("notifications", "allowed");
        unlinkedProps.put("hyperos_unrestricted", "false");
        unlinkedProps.put("doze_exempt", "false");
        unlinkedProps.put("recents_locked", "unknown");
        unlinkedProps.put("force_stopped", "false");
        unlinkedProps.put("recent_unacked_fcm", "false");
        unlinkedProps.put("currently_frozen", "false");
        Map<String, Object> sanitizedUnlinked = sanitizeProperties(unlinkedProps, true);

        StringBuilder sb = new StringBuilder(512);
        sb.append("{\n");
        sb.append("  \"event\": \"watched_app_signal\",\n");
        sb.append("  \"distinct_id\": \"11111111-1111-4111-8111-111111111111\",\n");
        sb.append("  \"uuid\": \"33333333-3333-4333-8333-333333333333\",\n");
        sb.append("  \"timestamp\": \"2026-01-01T00:00:00Z\",\n");
        sb.append("  \"properties\": ");
        appendJsonObject(sb, sanitizedUnlinked, 2);
        sb.append("\n}");
        return sb.toString();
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

    private static void appendJsonObject(StringBuilder sb, Map<String, Object> map, int prettyBaseIndent) {
        sb.append('{');
        if (map != null && !map.isEmpty()) {
            boolean first = true;
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                if (prettyBaseIndent >= 0) {
                    sb.append('\n');
                    appendSpaces(sb, prettyBaseIndent + 2);
                }
                appendJsonString(sb, entry.getKey());
                sb.append(prettyBaseIndent >= 0 ? ": " : ":");
                appendJsonValue(sb, entry.getValue());
            }
            if (prettyBaseIndent >= 0) {
                sb.append('\n');
                appendSpaces(sb, prettyBaseIndent);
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

    private static void appendSpaces(StringBuilder sb, int count) {
        for (int i = 0; i < count; i++) sb.append(' ');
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

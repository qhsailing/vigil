package com.vigil.app;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Dependency-free RFC 8259 JSON encoder with structural privacy guards for PostHog /batch/
 * ingestion and human-readable sample payload rendering.
 */
final class AnalyticsJson {
    static final int MAX_KEY_LENGTH = 64;
    static final int MAX_STRING_VALUE_LENGTH = 128;
    static final String KEY_PACKAGE_NAME = "package_name";
    static final String EVENT_WATCHED_APP_SIGNAL = "watched_app_signal";
    private static final Pattern UTC_DAY_MIDNIGHT_PATTERN =
            Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T00:00:00Z$");
    static final Set<String> REGULAR_ALLOWED_EVENTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "app_open",
            "grant_flow_start",
            "grant_flow_result",
            "grant_degraded",
            "diagnostic_snapshot",
            "disconnect_guidance_view",
            "gms_unrestricted_action",
            "tab_view",
            "app_filter_action",
            "app_unwatch",
            "tile_action",
            "reconnect_click",
            "settings_shortcut_click",
            "about_action",
            "update_check_result",
            "update_install_start",
            "update_install_result"
    )));
    static final Set<String> REGULAR_ALLOWED_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "$process_person_profile",
            "$ip",
            "$lib",
            "$lib_version",
            "action",
            "android_api",
            "app_version_code",
            "attention_only",
            "auto_prompt",
            "auto_sync",
            "can_install_packages",
            "channel",
            "dark_active",
            "declares_fcm",
            "deep_doze_state",
            "degrade_kind",
            "device_model",
            "disconnect_guidance",
            "dominant_disconnect_reason",
            "drops_24h_bucket",
            "entry",
            "env_badge",
            "fcm_status",
            "fcm_status_before",
            "freeze_net_suspended",
            "freezes_24h_bucket",
            "from_fallback",
            "gms_available",
            "gms_doze_exempt",
            "gms_unrestricted_state",
            "grant_ready",
            "guidance_kind",
            "has_dump",
            "has_query",
            "has_usage_perm",
            "in_app_downloadable",
            "is_retry",
            "is_watched",
            "keyguard_locked",
            "locale",
            "max_delay_24h_bucket",
            "method",
            "needs_attention",
            "network_online",
            "network_state",
            "outcome",
            "permission_prompted",
            "picker_mode",
            "query_has_dot",
            "query_len_bucket",
            "rate_limited",
            "remaining_watched_bucket",
            "restricted_fix_only",
            "restricted_settings_denied",
            "result_bucket",
            "rom_family",
            "rom_region",
            "rom_version",
            "scope",
            "shizuku_state",
            "source",
            "stage",
            "status",
            "succeeded",
            "surface",
            "tab",
            "target",
            "target_version",
            "theme_mode",
            "tile_added",
            "tile_fcm_state",
            "trigger",
            "usage_appop_allowed",
            "used_fallback",
            "was_preexisting_watch",
            "watched_apps_bucket",
            "watched_attention_bucket"
    )));
    static final Set<String> UNLINKED_ALLOWED_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "$process_person_profile",
            "$ip",
            "$lib",
            "rom_family",
            "trigger",
            KEY_PACKAGE_NAME,
            "declares_fcm",
            "autostart",
            "notifications",
            "hyperos_unrestricted",
            "doze_exempt",
            "recents_locked",
            "force_stopped",
            "recent_unacked_fcm",
            "currently_frozen"
    )));
    private static final Set<String> UNLINKED_TRIGGERS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "watch_added", "daily_sample")));
    private static final Set<String> UNLINKED_AUTOSTART = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "enabled", "partial", "disabled", "unknown")));
    private static final Set<String> UNLINKED_NOTIFICATIONS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "allowed", "denied", "unknown")));
    private static final Set<String> UNLINKED_TRISTATE = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "true", "false", "unknown")));
    static final Set<String> UNLINKED_FORBIDDEN_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "device_model",
            "rom_version",
            "rom_region",
            "android_api",
            "locale",
            "theme_mode",
            "app_version_code",
            "channel",
            "$lib_version",
            "install_id"
    )));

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
            int attempts,
            boolean urgent) {
        EventRecord {
            properties = properties == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
        }

        EventRecord(
                String event,
                String distinctId,
                String eventUuid,
                String isoTimestampUtc,
                Map<String, Object> properties,
                boolean unlinked,
                long enqueuedElapsedMs,
                int attempts) {
            this(event, distinctId, eventUuid, isoTimestampUtc, properties, unlinked,
                    enqueuedElapsedMs, attempts, false);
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
                    attempts + 1,
                    urgent);
        }

        static EventRecord createRegular(
                String eventName,
                String distinctId,
                Map<String, Object> rawProps,
                long nowEpochMs,
                long nowElapsedMs,
                boolean urgent) {
            return new EventRecord(
                    eventName,
                    distinctId,
                    AnalyticsPreferences.generateRandomUuidV4(),
                    formatIsoUtcSeconds(nowEpochMs),
                    sanitizeProperties(rawProps, false),
                    false,
                    nowElapsedMs,
                    0,
                    urgent);
        }

        static EventRecord createUnlinkedWatchedSignal(
                Map<String, Object> rawProps, long nowEpochMs, long nowElapsedMs) {
            return new EventRecord(
                    EVENT_WATCHED_APP_SIGNAL,
                    AnalyticsPreferences.generateRandomUuidV4(),
                    AnalyticsPreferences.generateRandomUuidV4(),
                    formatIsoUtcDay(nowEpochMs),
                    sanitizeProperties(rawProps, true),
                    true,
                    nowElapsedMs,
                    0,
                    false);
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
            if (allowPackageName) {
                if (!UNLINKED_ALLOWED_KEYS.contains(key)) {
                    continue;
                }
                Object normalized = normalizeUnlinkedProperty(key, value);
                if (normalized != null) {
                    out.put(key, normalized);
                }
                continue;
            }
            if (!REGULAR_ALLOWED_KEYS.contains(key)) {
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
        if (record == null || !isValidKey(record.event()) || record.distinctId() == null
                || record.distinctId().trim().isEmpty() || containsControlChars(record.distinctId())) {
            return false;
        }
        Map<String, Object> props = record.properties();
        if (!Boolean.FALSE.equals(props.get("$process_person_profile"))
                || !"0.0.0.0".equals(props.get("$ip"))) {
            return false;
        }
        for (Map.Entry<String, Object> entry : props.entrySet()) {
            if (!isValidKey(entry.getKey()) || !isValidPropertyValue(entry.getValue())) {
                return false;
            }
        }
        if (record.unlinked()) {
            if (multiItemBatch || !EVENT_WATCHED_APP_SIGNAL.equals(record.event())) {
                return false;
            }
            if (!AnalyticsPreferences.isValidUuidV4(record.distinctId())
                    || !isValidUtcDayMidnight(record.isoTimestampUtc())) {
                return false;
            }
            for (Map.Entry<String, Object> entry : props.entrySet()) {
                String key = entry.getKey();
                if (!UNLINKED_ALLOWED_KEYS.contains(key)) {
                    return false;
                }
                if (!"$process_person_profile".equals(key) && !"$ip".equals(key)
                        && !isValidUnlinkedPropertyValue(key, entry.getValue())) {
                    return false;
                }
            }
            Object pkg = props.get(KEY_PACKAGE_NAME);
            return pkg instanceof String && AnalyticsConfig.sanitizePackageName((String) pkg) != null;
        }
        if (!REGULAR_ALLOWED_EVENTS.contains(record.event())) {
            return false;
        }
        for (String key : props.keySet()) {
            if (!REGULAR_ALLOWED_KEYS.contains(key)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidUtcDayMidnight(String isoTimestamp) {
        if (isoTimestamp == null || !UTC_DAY_MIDNIGHT_PATTERN.matcher(isoTimestamp).matches()) {
            return false;
        }
        try {
            LocalDate.parse(isoTimestamp.substring(0, 10), DateTimeFormatter.ISO_LOCAL_DATE);
            return true;
        } catch (DateTimeParseException ignored) {
            return false;
        }
    }

    private static Object normalizeUnlinkedProperty(String key, Object value) {
        if (KEY_PACKAGE_NAME.equals(key)) {
            return value instanceof String ? AnalyticsConfig.sanitizePackageName((String) value) : null;
        }
        if ("declares_fcm".equals(key)) {
            return value instanceof Boolean ? value : null;
        }
        if (!(value instanceof String)) {
            return null;
        }
        String text = ((String) value).trim();
        return isValidUnlinkedPropertyValue(key, text) ? text : null;
    }

    private static boolean isValidUnlinkedPropertyValue(String key, Object value) {
        if (KEY_PACKAGE_NAME.equals(key)) {
            return value instanceof String
                    && AnalyticsConfig.sanitizePackageName((String) value) != null;
        }
        if ("declares_fcm".equals(key)) {
            return value instanceof Boolean;
        }
        if (!(value instanceof String)) {
            return false;
        }
        String text = (String) value;
        switch (key) {
            case "$lib":
                return "vigil-android".equals(text);
            case "rom_family":
                return AnalyticsConfig.isValidRomFamily(text);
            case "trigger":
                return UNLINKED_TRIGGERS.contains(text);
            case "autostart":
                return UNLINKED_AUTOSTART.contains(text);
            case "notifications":
                return UNLINKED_NOTIFICATIONS.contains(text);
            case "hyperos_unrestricted":
            case "doze_exempt":
            case "recents_locked":
            case "force_stopped":
            case "recent_unacked_fcm":
            case "currently_frozen":
                return UNLINKED_TRISTATE.contains(text);
            default:
                return false;
        }
    }

    private static boolean isValidPropertyValue(Object value) {
        if (value instanceof Boolean || value instanceof Integer || value instanceof Long) {
            return true;
        }
        if (value instanceof String) {
            String text = (String) value;
            return !text.isEmpty()
                    && text.length() <= MAX_STRING_VALUE_LENGTH
                    && !containsControlChars(text);
        }
        return false;
    }

    private static boolean containsControlChars(String value) {
        for (int i = 0; i < value.length(); ) {
            int cp = value.codePointAt(i);
            if (Character.isISOControl(cp)) return true;
            i += Character.charCount(cp);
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

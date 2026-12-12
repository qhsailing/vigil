package com.vigil.app;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure configuration validation, device/ROM normalizers, and value bucketers for analytics. */
final class AnalyticsConfig {
    static final int MAX_API_KEY_LENGTH = 128;
    static final int MIN_API_KEY_LENGTH = 8;
    static final String PUBLIC_POSTHOG_KEY_PREFIX = "phc_";
    static final int MAX_PACKAGE_NAME_LENGTH = 128;
    static final int MAX_VERSION_TAG_LENGTH = 32;
    static final int MAX_DEVICE_MODEL_LENGTH = 64;
    static final int MAX_ROM_VERSION_LENGTH = 64;
    private static final Pattern VALID_PACKAGE_NAME =
            Pattern.compile("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+$");
    private static final Pattern VALID_VERSION_TAG =
            Pattern.compile("^[A-Za-z0-9._-]{1,32}$");
    private static final Pattern SEVEN_CHAR_ROM_CODE =
            Pattern.compile("^[A-Z][A-Z0-9]{2}([A-Z]{2})([A-Z]{2})$");
    private static final Pattern FIRST_VERSION_SEGMENT =
            Pattern.compile("^(?:(?:OS|V)?\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMERIC_VERSION_SEGMENT =
            Pattern.compile("^\\d+$");
    private static final Pattern ENG_BUILD_MARKER =
            Pattern.compile("(?i)(?:^|[^A-Za-z0-9])eng\\.[A-Za-z0-9._-]+");
    private static final Pattern VALID_ROM_FAMILY =
            Pattern.compile("^(?:hyperos_[1-9]|hyperos_other|miui|other)$");
    private static final Set<String> KNOWN_XIAOMI_ROM_REGIONS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "CN", "MI", "EU", "IN", "TW", "RU", "ID", "TR", "JP", "KR",
                    "LM", "MX", "CL", "ZA", "TH", "PH", "HK", "SG", "MY", "VN")));
    private static final Set<String> KNOWN_XIAOMI_CARRIER_TAILS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList(
                    "VF", "OR", "TI", "HG", "TE", "SF", "BO",
                    "KS", "KD", "SB", "DC",
                    "KT", "SL", "LG",
                    "TC", "EN", "TF", "AT", "BY", "NR", "TS")));

    private AnalyticsConfig() { }

    /** Validates and normalizes an HTTPS PostHog /batch/ endpoint; returns null on invalid input. */
    static String normalizeBatchEndpoint(String rawUrl) {
        if (rawUrl == null) return null;
        for (int i = 0; i < rawUrl.length(); i++) {
            char c = rawUrl.charAt(i);
            if (c < 0x20 || c == 0x7F) return null;
        }
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty()) return null;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x20 || c == 0x7F) return null;
        }
        if (!trimmed.regionMatches(true, 0, "https://", 0, "https://".length())) {
            return null;
        }
        final URL parsed;
        final URI uri;
        try {
            parsed = new URL(trimmed);
            uri = parsed.toURI();
        } catch (MalformedURLException | URISyntaxException e) {
            return null;
        }
        if (!"https".equalsIgnoreCase(parsed.getProtocol())) return null;
        String host = parsed.getHost();
        if (host == null || host.isEmpty()) return null;
        if (parsed.getUserInfo() != null || parsed.getQuery() != null || parsed.getRef() != null) {
            return null;
        }
        int port = parsed.getPort();
        if (port != -1 && port != 443) return null;

        String rawPath = uri.getRawPath();
        String normalizedPath;
        if (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath)) {
            normalizedPath = "/batch/";
        } else if ("/batch".equals(rawPath)) {
            normalizedPath = "/batch/";
        } else {
            normalizedPath = rawPath;
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        return "https://" + normalizedHost + normalizedPath;
    }

    /** Accepts only public PostHog project write tokens (phc_...), rejecting private phx_ keys. */
    static String sanitizeApiKey(String rawKey) {
        if (rawKey == null) return null;
        for (int i = 0; i < rawKey.length(); i++) {
            char c = rawKey.charAt(i);
            if (c < 0x20 || c == 0x7F) return null;
        }
        String trimmed = rawKey.trim();
        if (trimmed.length() < MIN_API_KEY_LENGTH
                || trimmed.length() > MAX_API_KEY_LENGTH
                || !trimmed.startsWith(PUBLIC_POSTHOG_KEY_PREFIX)) {
            return null;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x21 || c > 0x7E) return null;
        }
        return trimmed;
    }

    static String sanitizeVersionTag(String rawVersionTag) {
        if (rawVersionTag == null) return null;
        String trimmed = rawVersionTag.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_VERSION_TAG_LENGTH) return null;
        return VALID_VERSION_TAG.matcher(trimmed).matches() ? trimmed : null;
    }

    static String sanitizePackageName(String rawPackageName) {
        if (rawPackageName == null) return null;
        String trimmed = rawPackageName.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_PACKAGE_NAME_LENGTH) return null;
        return VALID_PACKAGE_NAME.matcher(trimmed).matches() ? trimmed : null;
    }

    static boolean isConfigured(String rawEndpoint, String rawApiKey) {
        return normalizeBatchEndpoint(rawEndpoint) != null && sanitizeApiKey(rawApiKey) != null;
    }

    static boolean isConfigured() {
        return isConfigured(BuildConfig.ANALYTICS_ENDPOINT, BuildConfig.ANALYTICS_API_KEY);
    }

    static String resolveChannel(String buildChannel, String versionName, boolean isDebug) {
        if (isDebug) return "debug";
        if ("preview".equals(buildChannel)
                || "prerelease".equals(buildChannel)
                || "stable".equals(buildChannel)) {
            return buildChannel;
        }
        return (versionName != null && versionName.contains("-")) ? "prerelease" : "stable";
    }

    /** Strips device codenames (e.g. 2.0.105.0.VNACNXM -> hyperos_2) into a coarse ROM bucket. */
    static String classifyRomFamily(HyperOsVersion.Info info) {
        if (info == null || info.label == null) return "other";
        String label = info.label.trim().toLowerCase(Locale.ROOT);
        if ("miui".equals(label)) return "miui";
        if (!"hyperos".equals(label)) return "other";
        String ver = info.version == null ? "" : info.version.trim();
        if (ver.isEmpty()) return "hyperos_other";
        if (ver.regionMatches(true, 0, "V816", 0, 4)) {
            return "hyperos_1";
        }
        String clean = ver;
        if (clean.length() > 2 && clean.regionMatches(true, 0, "OS", 0, 2)) {
            clean = clean.substring(2);
        }
        if (!clean.isEmpty()) {
            char first = clean.charAt(0);
            if (first >= '1' && first <= '9') {
                if (clean.length() == 1 || clean.charAt(1) == '.') {
                    return "hyperos_" + first;
                }
            }
        }
        return "hyperos_other";
    }

    static boolean isValidRomFamily(String value) {
        return value != null && VALID_ROM_FAMILY.matcher(value).matches();
    }

    /** Normalizes locale to zh-CN / zh-TW / en / other without leaking private subtags. */
    static String classifyLocale(Locale locale) {
        if (locale == null) return "other";
        String lang = locale.getLanguage();
        if (lang == null || lang.isEmpty()) return "other";
        String lowerLang = lang.toLowerCase(Locale.ROOT);
        if ("en".equals(lowerLang)) return "en";
        if ("zh".equals(lowerLang)) {
            String script = locale.getScript();
            if ("Hant".equalsIgnoreCase(script)) return "zh-TW";
            if ("Hans".equalsIgnoreCase(script)) return "zh-CN";
            String country = locale.getCountry();
            if ("TW".equalsIgnoreCase(country)
                    || "HK".equalsIgnoreCase(country)
                    || "MO".equalsIgnoreCase(country)) {
                return "zh-TW";
            }
            return "zh-CN";
        }
        return "other";
    }

    static String triState(Boolean value) {
        return value == null ? "unknown" : (value ? "true" : "false");
    }

    /** Buckets 24h disconnect or freeze counts: unavailable | 0 | 1_2 | 3_5 | 6_15 | 16_plus. */
    static String bucketCount24h(Integer count) {
        if (count == null || count < 0) return "unavailable";
        if (count == 0) return "0";
        if (count <= 2) return "1_2";
        if (count <= 5) return "3_5";
        if (count <= 15) return "6_15";
        return "16_plus";
    }

    /** Buckets 24h max push delay in seconds: unavailable | 0s | 1_60s | 1_5m | 5_30m | 30m_plus. */
    static String bucketLatencySec24h(Integer maxLatencySec) {
        if (maxLatencySec == null || maxLatencySec < 0) return "unavailable";
        if (maxLatencySec == 0) return "0s";
        if (maxLatencySec <= 60) return "1_60s";
        if (maxLatencySec <= 300) return "1_5m";
        if (maxLatencySec <= 1800) return "5_30m";
        return "30m_plus";
    }

    /** Buckets watched app count: 0 | 1_3 | 4_8 | 9_15 | 16_plus. */
    static String bucketWatchedCount(int count) {
        if (count <= 0) return "0";
        if (count <= 3) return "1_3";
        if (count <= 8) return "4_8";
        if (count <= 15) return "9_15";
        return "16_plus";
    }

    /** Buckets watched apps needing attention: unknown (when negative) | 0 | 1 | 2_3 | 4_plus. */
    static String bucketAttentionCount(int count) {
        if (count < 0) return "unknown";
        if (count == 0) return "0";
        if (count == 1) return "1";
        if (count <= 3) return "2_3";
        return "4_plus";
    }

    /** Classifies deep-doze threshold: unavailable | shortened_under_1m | shortened_1_5m | normal. */
    static String classifyDeepDoze(boolean grantReady, DeviceIdleParser.DeepDozeInfo info) {
        if (!grantReady || info == null) return "unavailable";
        long delayMs = info.entryDelayMs();
        if (delayMs < 60_000L) return "shortened_under_1m";
        if (info.isAggressive()) return "shortened_1_5m";
        return "normal";
    }

    /** Maps raw GMS error strings to controlled enum names, "other", or "none" (never raw text). */
    static String classifyDisconnectReason(Integer totalDrops24h, String rawDominantError) {
        if (totalDrops24h == null || totalDrops24h <= 0) return "none";
        if (rawDominantError == null || rawDominantError.trim().isEmpty()) return "none";
        GmsConnectionState.DisconnectReason reason =
                GmsConnectionState.classifyDisconnectReason(rawDominantError);
        return reason == null ? "other" : reason.name().toLowerCase(Locale.ROOT);
    }

    /** Normalizes Build.MODEL to a bounded single-line string, falling back to "unknown". */
    static String sanitizeDeviceModel(String rawModel) {
        String clean = sanitizeCompactText(rawModel, MAX_DEVICE_MODEL_LENGTH);
        if (clean == null || "unknown".equalsIgnoreCase(clean)) {
            return "unknown";
        }
        return clean;
    }

    /**
     * Resolves the full ROM version / build identifier for regular events, prioritizing multi-segment
     * HyperOS/MIUI build strings, folding local eng.* builds to "eng", and bounding to 64 chars.
     */
    static String resolveRomVersion(
            HyperOsVersion.Info info,
            String buildIncremental,
            String buildDisplay) {
        if (info != null) {
            String infoVer = sanitizeRomVersionValue(info.version);
            if (infoVer != null && hasMultiSegmentBuild(infoVer)) {
                return infoVer;
            }
            String buildStripped = sanitizeRomVersionValue(HyperOsVersion.stripOsPrefix(buildIncremental));
            if (buildStripped != null) {
                return buildStripped;
            }
            if (infoVer != null) {
                return infoVer;
            }
            String display = sanitizeRomVersionValue(buildDisplay);
            return display != null ? display : "unknown";
        }
        String incremental = sanitizeRomVersionValue(buildIncremental);
        if (incremental != null) {
            return incremental;
        }
        String display = sanitizeRomVersionValue(buildDisplay);
        return display != null ? display : "unknown";
    }

    /**
     * Resolves the Xiaomi HyperOS/MIUI ROM firmware region code ("cn", "mi", "eu", etc.).
     * Uses only firmware build identifiers (7-letter ROM code and ro.miui.build.region), never
     * user-selected country properties such as ro.miui.region. Non-Xiaomi/AOSP devices return "na".
     */
    static String resolveRomRegion(
            HyperOsVersion.Info info,
            String resolvedRomVersion,
            String miOsIncremental,
            String buildIncremental,
            String miuiBuildRegion,
            String manufacturer,
            String brand) {
        boolean isXiaomiContext = info != null || HyperOsVersion.isXiaomiDeviceBrand(manufacturer, brand);
        if (!isXiaomiContext) {
            return "na";
        }
        String fromCode = extractXiaomiRomCodeRegion(resolvedRomVersion);
        if (fromCode == null) fromCode = extractXiaomiRomCodeRegion(miOsIncremental);
        if (fromCode == null) fromCode = extractXiaomiRomCodeRegion(buildIncremental);
        if (fromCode != null) {
            return fromCode;
        }
        String fromBuildRegion = normalizeRegionProperty(miuiBuildRegion);
        if (fromBuildRegion != null) {
            return fromBuildRegion;
        }
        if (info != null) {
            if (hasDevBuildMarker(resolvedRomVersion)
                    || hasDevBuildMarker(miOsIncremental)
                    || hasDevBuildMarker(buildIncremental)) {
                return "dev";
            }
            return "unknown";
        }
        return "na";
    }

    private static String collapseControlAndWhitespace(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        StringBuilder sb = new StringBuilder(raw.length());
        boolean pendingSpace = false;
        int len = raw.length();
        for (int i = 0; i < len; ) {
            int cp = raw.codePointAt(i);
            int charCount = Character.charCount(cp);
            if (Character.isISOControl(cp) || Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                if (sb.length() > 0) {
                    pendingSpace = true;
                }
            } else {
                if (pendingSpace) {
                    sb.append(' ');
                    pendingSpace = false;
                }
                sb.appendCodePoint(cp);
            }
            i += charCount;
        }
        String trimmed = sb.toString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncateUtf16Boundary(String text, int maxUtf16Len) {
        if (text == null || maxUtf16Len <= 0) return null;
        if (text.length() <= maxUtf16Len) return text;
        int end = maxUtf16Len;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        String truncated = text.substring(0, end).trim();
        return truncated.isEmpty() ? null : truncated;
    }

    private static String sanitizeCompactText(String raw, int maxLen) {
        String collapsed = collapseControlAndWhitespace(raw);
        if (collapsed == null) return null;
        return truncateUtf16Boundary(collapsed, maxLen);
    }

    private static String sanitizeRomVersionValue(String raw) {
        String collapsed = collapseControlAndWhitespace(raw);
        if (collapsed == null || "unknown".equalsIgnoreCase(collapsed)) {
            return null;
        }
        if (ENG_BUILD_MARKER.matcher(collapsed).find()) {
            return "eng";
        }
        return truncateUtf16Boundary(collapsed, MAX_ROM_VERSION_LENGTH);
    }

    private static boolean hasMultiSegmentBuild(String value) {
        int dots = 0;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) == '.') {
                dots++;
                if (dots >= 2) return true;
            }
        }
        return false;
    }

    private static String extractXiaomiRomCodeRegion(String candidate) {
        if (candidate == null) return null;
        String trimmed = candidate.trim();
        if (trimmed.isEmpty()) return null;
        String[] tokens = trimmed.split("\\.");
        if (tokens.length < 4) return null;
        int versionPrefixCount = 0;
        for (int i = 0; i < tokens.length; i++) {
            String tok = tokens[i].trim();
            if (tok.isEmpty()) return null;
            if (versionPrefixCount >= 3 && tok.length() == 7) {
                String upper = tok.toUpperCase(Locale.ROOT);
                Matcher m = SEVEN_CHAR_ROM_CODE.matcher(upper);
                if (m.matches()) {
                    String region = m.group(1);
                    String tail = m.group(2);
                    if (KNOWN_XIAOMI_ROM_REGIONS.contains(region)
                            && ("XM".equals(tail) || "DM".equals(tail)
                                    || KNOWN_XIAOMI_CARRIER_TAILS.contains(tail))) {
                        return region.toLowerCase(Locale.ROOT);
                    }
                }
            }
            boolean validPrefix = (i == 0)
                    ? FIRST_VERSION_SEGMENT.matcher(tok).matches()
                    : NUMERIC_VERSION_SEGMENT.matcher(tok).matches();
            if (validPrefix) {
                versionPrefixCount++;
            } else {
                // Xiaomi 7-letter firmware codes immediately follow the numeric version prefix.
                break;
            }
        }
        return null;
    }

    private static String normalizeRegionProperty(String raw) {
        String clean = sanitizeCompactText(raw, 16);
        if (clean == null) return null;
        String lower = clean.toLowerCase(Locale.ROOT);
        if ("eea".equals(lower)) return "eu";
        if ("global".equals(lower)) return "mi";
        String upper = clean.toUpperCase(Locale.ROOT);
        if (KNOWN_XIAOMI_ROM_REGIONS.contains(upper)) {
            return lower;
        }
        return null;
    }

    private static boolean hasDevBuildMarker(String candidate) {
        if (candidate == null) return false;
        String[] tokens = candidate.trim().split("\\.");
        for (String rawTok : tokens) {
            String tok = rawTok.trim();
            if ("DEV".equalsIgnoreCase(tok)
                    || "BETA".equalsIgnoreCase(tok)
                    || "PRE".equalsIgnoreCase(tok)) {
                return true;
            }
        }
        return false;
    }

    /** Maps DisconnectGuidancePolicy.Kind to a controlled lowercase enum string. */
    static String classifyDisconnectGuidance(DisconnectGuidancePolicy.Kind kind) {
        return kind == null ? "hidden" : kind.name().toLowerCase(Locale.ROOT);
    }

    /** Buckets trimmed search query codePoint length without capturing raw query text. */
    static String bucketSearchQueryLength(int codePointLength) {
        if (codePointLength <= 0) return "0";
        if (codePointLength == 1) return "1";
        if (codePointLength <= 3) return "2_3";
        if (codePointLength <= 8) return "4_8";
        return "9_plus";
    }

    /** Buckets filtered/searched app list count: 0 | 1_5 | 6_20 | 21_plus. */
    static String bucketSearchResultCount(int count) {
        if (count <= 0) return "0";
        if (count <= 5) return "1_5";
        if (count <= 20) return "6_20";
        return "21_plus";
    }

    static String classifyAutostart(AutostartStatusReader.Status status) {
        if (status == null) return "unknown";
        switch (status) {
            case ENABLED: return "enabled";
            case PARTIAL: return "partial";
            case DISABLED: return "disabled";
            case UNKNOWN:
            default:
                return "unknown";
        }
    }

    static String classifyNotifications(Boolean granted) {
        if (granted == null) return "unknown";
        return granted ? "allowed" : "denied";
    }
}

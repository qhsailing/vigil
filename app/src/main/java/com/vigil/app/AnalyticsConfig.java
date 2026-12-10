package com.vigil.app;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.Locale;
import java.util.regex.Pattern;

/** Pure configuration validation, coarse privacy classifiers, and value bucketers for analytics. */
final class AnalyticsConfig {
    static final int MAX_API_KEY_LENGTH = 128;
    static final int MIN_API_KEY_LENGTH = 8;
    static final String PUBLIC_POSTHOG_KEY_PREFIX = "phc_";
    static final int MAX_PACKAGE_NAME_LENGTH = 128;
    static final int MAX_VERSION_TAG_LENGTH = 32;
    private static final Pattern VALID_PACKAGE_NAME =
            Pattern.compile("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+$");
    private static final Pattern VALID_VERSION_TAG =
            Pattern.compile("^[A-Za-z0-9._-]{1,32}$");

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

    /** Buckets watched apps needing attention: 0 | 1 | 2_3 | 4_plus. */
    static String bucketAttentionCount(int count) {
        if (count <= 0) return "0";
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

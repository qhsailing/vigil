package com.vigil.app;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java, zero-DNS, two-layer privacy redactor for Vigil diagnostic logs.
 * Layer 1 helpers sanitize individual parsed fields; Layer 2 ({@link #redactReport(String)})
 * runs a defensive global pass across the formatted output before display, copy, or share.
 */
final class DiagnosticLogRedactor {
    static final int MAX_REPORT_CHARS = 48 * 1024;

    // Matches ASCII and Unicode local parts & domains with '@' or percent-encoded '%40',
    // preserving key=value prefixes and Gmail '_~_' channel delimiters.
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "(?:(?<!~)_|(?!_~_)(?!~_)[^\\s@/:;,'\"<>\\[\\]()=_])(?:(?!_~_)(?!~_)[^\\s@/:;,'\"<>\\[\\]()=])*(?:@|%40)[\\p{L}\\p{N}-]+(?:\\.[\\p{L}\\p{N}-]+)*\\.[\\p{L}]{2,}");
    private static final Pattern LABELED_SENSITIVE_ID_PATTERN = Pattern.compile(
            "(?i)\\b(?:device[_ -]?id|android[_ -]?id|gsf[_ -]?id|subscriber[_ -]?id|imsi|iccid)\\s*[:=]\\s*\\S+");
    private static final Pattern LONG_NUMERIC_ID_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_.-])\\d{14,22}(?![A-Za-z0-9_.-])");
    private static final Pattern LABELED_SSID_PATTERN = Pattern.compile(
            "(?i)\\b(?:ssid|bssid)\\s*[:=]\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s,;\\]}]+)");
    private static final Pattern MAC_PATTERN = Pattern.compile(
            "(?<![0-9A-Fa-f:-])(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}(?![0-9A-Fa-f:-])");
    private static final Pattern IPV4_TOKEN_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_.-])(\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3})(?![A-Za-z0-9_-]|\\.[A-Za-z0-9])");
    // Includes dots so mixed IPv4-mapped IPv6 literals (e.g. ::ffff:142.250.199.188) are matched atomically,
    // and allows adjacent ':' delimiters (e.g. "peer:2404:..." or "2404:...:word").
    private static final Pattern IPV6_CANDIDATE_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_-])([0-9A-Fa-f:.]{3,52}(?:%[A-Za-z0-9_.-]{1,32})?)(?![A-Za-z0-9_-])");
    private static final Pattern TIME_HMS_PATTERN = Pattern.compile(
            "^\\d{1,2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?$");
    private static final Pattern ENDPOINT_PATTERN = Pattern.compile(
            "^([A-Za-z0-9.-]*)/([^,\\s]+)(?:,port=(\\d+))?$");
    private static final Pattern SAFE_MTALK_HOST = Pattern.compile(
            "^(?:mtalk|alt[1-8]-mtalk)\\.google\\.com$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAFE_VERSION_PREFIX = Pattern.compile(
            "(?i)(?:HyperOS\\s+|MIUI\\s+|vigil_version:\\s*|version=|\\bv|\\bOS)$");
    private static final Pattern SAFE_ZONE_ID = Pattern.compile("^[A-Za-z0-9_.-]{1,32}$");
    private static final Pattern DECIMAL_DIGITS = Pattern.compile("^\\d{1,3}$");

    private static final Set<String> KNOWN_PUBLIC_DOT_HOSTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "dns.google",
            "dns.google.com",
            "one.one.one.one",
            "1dot1dot1dot1.cloudflare-dns.com",
            "dns.alidns.com",
            "dot.pub",
            "dns.pub",
            "dns.quad9.net",
            "dns9.quad9.net",
            "dns.adguard.com",
            "dns.adguard-dns.com",
            "dns.nextdns.io"
    )));

    private static final Set<String> MI_MOVER_PACKAGES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "com.miui.huanji",
            "com.xiaomi.midrop",
            "com.miui.backup",
            "com.miui.cloudbackup"
    )));

    private static final Set<String> ANDROID_RESTORE_PACKAGES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "com.google.android.apps.restore",
            "com.android.backupconfirm",
            "com.google.android.backuptransport"
    )));

    private static final Set<String> PACKAGE_INSTALLER_PACKAGES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.miui.packageinstaller",
            "com.android.shell",
            "com.android.systemui"
    )));

    private static final Set<String> KNOWN_THIRD_PARTY_STORES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "org.fdroid.fdroid",
            "com.aurora.store",
            "com.coolapk.market",
            "com.github.android"
    )));

    enum IpCategory {
        FAKEIP_198_18("fakeip_198_18"),
        CGNAT_100_64("cgnat_100_64"),
        PRIVATE_V4("private_v4"),
        LOOPBACK("loopback"),
        LINK_LOCAL("link_local"),
        DOCUMENTATION_V4("doc_v4"),
        IPV4_PUBLIC("ipv4_public"),
        ULA_V6("ula_v6"),
        IPV6_PUBLIC("ipv6_public"),
        INVALID("invalid_ip");

        final String label;

        IpCategory(String label) {
            this.label = label;
        }

        String tag() {
            return "<" + label + ">";
        }
    }

    private DiagnosticLogRedactor() { }

    /**
     * Pure lexical IPv4/IPv6 classifier. Never performs DNS resolution.
     * Validates optional CIDR prefix length (0..32 for IPv4, 0..128 for IPv6) and IPv6 zone IDs.
     */
    static IpCategory classifyIpLiteral(String rawIp) {
        if (rawIp == null) return IpCategory.INVALID;
        String s = rawIp.trim();
        if (s.isEmpty()) return IpCategory.INVALID;
        if (s.startsWith("/")) {
            s = s.substring(1);
        }
        String prefixPart = null;
        int slash = s.indexOf('/');
        if (slash >= 0) {
            if (s.indexOf('/', slash + 1) >= 0) return IpCategory.INVALID;
            prefixPart = s.substring(slash + 1);
            s = s.substring(0, slash);
        }
        boolean bracketed = false;
        if (s.startsWith("[") && s.endsWith("]") && s.length() > 2) {
            bracketed = true;
            s = s.substring(1, s.length() - 1);
        }
        String zonePart = null;
        int zone = s.indexOf('%');
        if (zone >= 0) {
            if (s.indexOf('%', zone + 1) >= 0) return IpCategory.INVALID;
            zonePart = s.substring(zone + 1);
            s = s.substring(0, zone);
        }
        if (s.isEmpty()) return IpCategory.INVALID;

        int[] v4 = parseIpv4Bytes(s);
        if (v4 != null) {
            if (bracketed || zonePart != null) return IpCategory.INVALID;
            if (prefixPart != null && !isValidPrefixLen(prefixPart, 32)) return IpCategory.INVALID;
            return classifyIpv4(v4);
        }
        int[] v6 = parseIpv6Groups(s);
        if (v6 != null) {
            if (zonePart != null && !SAFE_ZONE_ID.matcher(zonePart).matches()) return IpCategory.INVALID;
            if (prefixPart != null && !isValidPrefixLen(prefixPart, 128)) return IpCategory.INVALID;
            return classifyIpv6(v6);
        }
        return IpCategory.INVALID;
    }

    private static boolean isValidPrefixLen(String raw, int maxBits) {
        if (raw == null || !DECIMAL_DIGITS.matcher(raw).matches()) return false;
        try {
            int bits = Integer.parseInt(raw);
            return bits >= 0 && bits <= maxBits;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static IpCategory classifyIpv4(int[] b) {
        int o0 = b[0];
        int o1 = b[1];
        int o2 = b[2];
        if (o0 == 198 && (o1 == 18 || o1 == 19)) {
            return IpCategory.FAKEIP_198_18;
        }
        if (o0 == 100 && o1 >= 64 && o1 <= 127) {
            return IpCategory.CGNAT_100_64;
        }
        if (o0 == 10 || (o0 == 172 && o1 >= 16 && o1 <= 31) || (o0 == 192 && o1 == 168)) {
            return IpCategory.PRIVATE_V4;
        }
        if (o0 == 127) {
            return IpCategory.LOOPBACK;
        }
        if (o0 == 169 && o1 == 254) {
            return IpCategory.LINK_LOCAL;
        }
        if ((o0 == 192 && o1 == 0 && o2 == 2)
                || (o0 == 198 && o1 == 51 && o2 == 100)
                || (o0 == 203 && o1 == 0 && o2 == 113)) {
            return IpCategory.DOCUMENTATION_V4;
        }
        return IpCategory.IPV4_PUBLIC;
    }

    private static IpCategory classifyIpv6(int[] g) {
        boolean allZeroPrefix = g[0] == 0 && g[1] == 0 && g[2] == 0 && g[3] == 0 && g[4] == 0;
        if (allZeroPrefix && g[5] == 0 && g[6] == 0 && g[7] == 1) {
            return IpCategory.LOOPBACK;
        }
        if (allZeroPrefix && g[5] == 0xffff) {
            int[] mappedV4 = {
                    (g[6] >> 8) & 0xff,
                    g[6] & 0xff,
                    (g[7] >> 8) & 0xff,
                    g[7] & 0xff
            };
            return classifyIpv4(mappedV4);
        }
        int first = g[0];
        if ((first & 0xffc0) == 0xfe80) {
            return IpCategory.LINK_LOCAL;
        }
        // RFC 4193 ULA (fc00::/7) and deprecated site-local (fec0::/10, used by Android emulator DNS).
        if ((first & 0xfe00) == 0xfc00 || (first & 0xffc0) == 0xfec0) {
            return IpCategory.ULA_V6;
        }
        return IpCategory.IPV6_PUBLIC;
    }

    private static int[] parseIpv4Bytes(String s) {
        int len = s.length();
        if (len < 7 || len > 15) return null;
        int[] out = new int[4];
        int part = 0;
        int val = 0;
        int digits = 0;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                val = val * 10 + (c - '0');
                digits++;
                if (digits > 3 || val > 255) return null;
            } else if (c == '.') {
                if (digits == 0 || part >= 3) return null;
                out[part++] = val;
                val = 0;
                digits = 0;
            } else {
                return null;
            }
        }
        if (digits == 0 || part != 3) return null;
        out[3] = val;
        return out;
    }

    private static int[] parseIpv6Groups(String s) {
        if (s.indexOf(':') < 0 || s.length() < 2 || s.length() > 45) return null;
        if (s.contains(":::")) return null;
        String work = s;
        int lastColon = work.lastIndexOf(':');
        if (work.indexOf('.') >= 0) {
            if (lastColon < 0) return null;
            int[] tailV4 = parseIpv4Bytes(work.substring(lastColon + 1));
            if (tailV4 == null) return null;
            int hi = (tailV4[0] << 8) | tailV4[1];
            int lo = (tailV4[2] << 8) | tailV4[3];
            work = work.substring(0, lastColon + 1)
                    + Integer.toHexString(hi) + ":" + Integer.toHexString(lo);
        }

        int doubleColon = work.indexOf("::");
        if (doubleColon >= 0 && work.indexOf("::", doubleColon + 2) >= 0) {
            return null;
        }
        int[] groups = new int[8];
        if (doubleColon < 0) {
            String[] parts = work.split(":", -1);
            if (parts.length != 8) return null;
            for (int i = 0; i < 8; i++) {
                Integer v = parseHexGroup(parts[i]);
                if (v == null) return null;
                groups[i] = v;
            }
            return groups;
        }

        String leftStr = work.substring(0, doubleColon);
        String rightStr = work.substring(doubleColon + 2);
        String[] left = leftStr.isEmpty() ? new String[0] : leftStr.split(":", -1);
        String[] right = rightStr.isEmpty() ? new String[0] : rightStr.split(":", -1);
        if (left.length + right.length >= 8) return null;
        for (int i = 0; i < left.length; i++) {
            Integer v = parseHexGroup(left[i]);
            if (v == null) return null;
            groups[i] = v;
        }
        int rightStart = 8 - right.length;
        for (int i = 0; i < right.length; i++) {
            Integer v = parseHexGroup(right[i]);
            if (v == null) return null;
            groups[rightStart + i] = v;
        }
        return groups;
    }

    private static Integer parseHexGroup(String token) {
        if (token == null || token.isEmpty() || token.length() > 4) return null;
        int val = 0;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            int digit;
            if (c >= '0' && c <= '9') digit = c - '0';
            else if (c >= 'a' && c <= 'f') digit = 10 + (c - 'a');
            else if (c >= 'A' && c <= 'F') digit = 10 + (c - 'A');
            else return null;
            val = (val << 4) | digit;
        }
        return val;
    }

    static String sanitizeEndpoint(String rawConnected) {
        if (rawConnected == null) return "none";
        String trimmed = rawConnected.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)
                || "false".equalsIgnoreCase(trimmed) || "none".equalsIgnoreCase(trimmed)) {
            return "none";
        }
        Matcher m = ENDPOINT_PATTERN.matcher(trimmed);
        if (!m.matches()) {
            return "<redacted_endpoint>";
        }
        String rawHost = m.group(1);
        String rawIp = m.group(2);
        String port = m.group(3);
        String host = (rawHost != null && SAFE_MTALK_HOST.matcher(rawHost).matches())
                ? rawHost.toLowerCase(Locale.ROOT)
                : "<host>";
        IpCategory category = classifyIpLiteral(rawIp);
        String ipTag = category == IpCategory.INVALID ? "<redacted_ip>" : category.tag();
        return port != null ? (host + " (" + ipTag + "):" + port) : (host + " (" + ipTag + ")");
    }

    static String sanitizePrivateDnsHost(String rawHost) {
        if (rawHost == null) return "none";
        String trimmed = rawHost.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) return "none";
        if (KNOWN_PUBLIC_DOT_HOSTS.contains(trimmed)) {
            return trimmed;
        }
        return "<custom_dot_host>";
    }

    /** Classifies an installer package strictly into an opaque category without emitting installer package names. */
    static String classifyInstallSource(String rawInstallerPackage) {
        if (rawInstallerPackage == null) return "UNKNOWN";
        String pkg = rawInstallerPackage.trim();
        if (pkg.isEmpty()) return "UNKNOWN";
        if ("com.android.vending".equals(pkg)) return "PLAY_STORE";
        if ("com.xiaomi.market".equals(pkg)) return "MI_GETAPPS";
        if (MI_MOVER_PACKAGES.contains(pkg)) return "MI_MOVER_MIGRATION";
        if (ANDROID_RESTORE_PACKAGES.contains(pkg)) return "ANDROID_RESTORE";
        if (PACKAGE_INSTALLER_PACKAGES.contains(pkg)) return "PACKAGE_INSTALLER";
        if (KNOWN_THIRD_PARTY_STORES.contains(pkg)) return "THIRD_PARTY_STORE";
        return "THIRD_PARTY_INSTALLER";
    }

    static boolean isMigrationInstallSource(String rawInstallerPackage) {
        if (rawInstallerPackage == null) return false;
        String pkg = rawInstallerPackage.trim();
        return MI_MOVER_PACKAGES.contains(pkg) || ANDROID_RESTORE_PACKAGES.contains(pkg);
    }

    static String sanitizeSingleLine(String raw, int maxLen) {
        if (raw == null) return "";
        String cleaned = stripControlChars(raw).replace('\n', ' ').replace('\r', ' ').trim();
        if (maxLen > 0 && cleaned.length() > maxLen) {
            return cleaned.substring(0, maxLen) + "...";
        }
        return cleaned;
    }

    /** Defensive global Layer-2 redaction pass over the complete formatted diagnostic report. */
    static String redactReport(String rawReport) {
        if (rawReport == null || rawReport.isEmpty()) return "";
        String s = normalizeControlCharsPreserveNewlines(rawReport);
        s = LABELED_SENSITIVE_ID_PATTERN.matcher(s).replaceAll("<redacted_id>");
        s = LABELED_SSID_PATTERN.matcher(s).replaceAll("<redacted_ssid>");
        s = redactEmails(s);
        s = MAC_PATTERN.matcher(s).replaceAll("<redacted_mac>");
        s = LONG_NUMERIC_ID_PATTERN.matcher(s).replaceAll("<redacted_id>");
        // Run IPv6 before IPv4 so mixed IPv4-mapped IPv6 literals (::ffff:1.2.3.4) are redacted atomically.
        s = redactLooseIpv6(s);
        s = redactLooseIpv4(s);
        if (s.length() > MAX_REPORT_CHARS) {
            String suffix = "\n... [truncated at 48KB limit; trailing sections omitted]\n";
            int keep = Math.max(0, MAX_REPORT_CHARS - suffix.length());
            s = s.substring(0, keep) + suffix;
        }
        return s;
    }

    private static String redactEmails(String input) {
        return EMAIL_PATTERN.matcher(input).replaceAll("<email>");
    }

    private static String redactLooseIpv4(String input) {
        Matcher m = IPV4_TOKEN_PATTERN.matcher(input);
        StringBuffer sb = new StringBuffer(input.length());
        while (m.find()) {
            String token = m.group(1);
            int start = m.start(1);
            int end = m.end(1);
            if (isVersionLikeIpv4Context(input, start, end)) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
                continue;
            }
            IpCategory category = classifyIpLiteral(token);
            String replacement = category == IpCategory.INVALID ? token : category.tag();
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean isVersionLikeIpv4Context(String text, int start, int end) {
        // Four-part ROM/app version followed by build code segment (e.g. 2.0.105.0.VNACNXM),
        // NOT a sentence-ending period (e.g. "142.250.199.188.").
        if (end + 1 < text.length() && text.charAt(end) == '.'
                && Character.isLetterOrDigit(text.charAt(end + 1))) {
            return true;
        }
        int prefixStart = Math.max(0, start - 20);
        String prefix = text.substring(prefixStart, start);
        return SAFE_VERSION_PREFIX.matcher(prefix).find();
    }

    private static String redactLooseIpv6(String input) {
        Matcher m = IPV6_CANDIDATE_PATTERN.matcher(input);
        StringBuffer sb = new StringBuffer(input.length());
        while (m.find()) {
            String token = m.group(1);
            int colons = countChar(token, ':');
            if (colons < 2 || TIME_HMS_PATTERN.matcher(token).matches()) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
                continue;
            }
            // Strip trailing sentence punctuation ('.') or a single trailing ':' delimiter
            // (preserving valid '::' compressed suffixes like 2404:6800::).
            String core = token;
            String trailing = "";
            while (!core.isEmpty()) {
                if (core.endsWith(".")) {
                    trailing = "." + trailing;
                    core = core.substring(0, core.length() - 1);
                } else if (core.endsWith(":")) {
                    if (core.endsWith("::") && classifyIpLiteral(core) != IpCategory.INVALID) {
                        break;
                    }
                    trailing = ":" + trailing;
                    core = core.substring(0, core.length() - 1);
                } else {
                    break;
                }
            }
            boolean looksV6Shape = core.contains("::") || countChar(core, ':') >= 3;
            if (!looksV6Shape) {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
                continue;
            }
            IpCategory category = classifyIpLiteral(core);
            String replacement;
            if (category != IpCategory.INVALID) {
                replacement = category.tag() + trailing;
            } else {
                // Handle unbracketed IPv6:port or ::ffff:a.b.c.d:port tokens atomically.
                int lastColon = core.lastIndexOf(':');
                String portCandidate = lastColon > 0 ? core.substring(lastColon + 1) : "";
                if (portCandidate.matches("\\d{1,5}")) {
                    String hostCandidate = core.substring(0, lastColon);
                    IpCategory hostCat = classifyIpLiteral(hostCandidate);
                    replacement = hostCat != IpCategory.INVALID
                            ? (hostCat.tag() + ":" + portCandidate + trailing)
                            : token;
                } else {
                    replacement = token;
                }
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static int countChar(String s, char target) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == target) count++;
        }
        return count;
    }

    private static String stripControlChars(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x20 && c != 0x7f) {
                out.append(c);
            } else if (c == '\t' || c == '\n' || c == '\r') {
                out.append(' ');
            }
        }
        return out.toString();
    }

    private static String normalizeControlCharsPreserveNewlines(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r') {
                if (i + 1 < s.length() && s.charAt(i + 1) == '\n') {
                    continue;
                }
                out.append('\n');
            } else if (c == '\n' || c == '\t' || (c >= 0x20 && c != 0x7f)) {
                out.append(c);
            }
        }
        return out.toString();
    }
}

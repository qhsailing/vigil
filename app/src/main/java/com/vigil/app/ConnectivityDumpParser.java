package com.vigil.app;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dependency-free early-stopping parser for {@code dumpsys connectivity}.
 * Reads {@code Active default network} and {@code Current Networks}, stopping as soon as the
 * next top-level section begins, while dropping SSID, BSSID, MAC, APN extras, and unwatched
 * requestor package names.
 */
final class ConnectivityDumpParser {
    static final int MAX_LINE_CHARS = 16384;
    static final int MAX_LINES = 20_000;
    static final int MAX_NETWORKS = 32;

    private static final Pattern ACTIVE_DEFAULT = Pattern.compile("^Active default network:\\s*(\\d+)\\s*$");
    private static final Pattern NETWORK_ID = Pattern.compile("NetworkAgentInfo\\{network\\{(\\d+)\\}");
    private static final Pattern NI_STATE = Pattern.compile(
            "ni\\{[^}]*\\b(CONNECTED|CONNECTING|DISCONNECTED|DISCONNECTING|SUSPENDED|UNKNOWN)\\b");
    private static final Pattern INTERFACE_NAME = Pattern.compile("InterfaceName:\\s*([A-Za-z0-9_.:-]+)");
    private static final Pattern LINK_ADDRESSES = Pattern.compile("LinkAddresses:\\s*\\[([^\\]]*)\\]");
    private static final Pattern DNS_ADDRESSES = Pattern.compile("DnsAddresses:\\s*\\[([^\\]]*)\\]");
    private static final Pattern MTU = Pattern.compile("\\bMTU:\\s*(\\d+)");
    private static final Pattern ROUTES = Pattern.compile("Routes:\\s*\\[([^\\]]*)\\]");
    private static final Pattern TRANSPORTS = Pattern.compile("Transports:\\s*([A-Z0-9_|]+)");
    private static final Pattern CAPABILITIES = Pattern.compile("Capabilities:\\s*([A-Z0-9_&]+)");
    private static final Pattern OWNER_UID = Pattern.compile("OwnerUid:\\s*(-?\\d+)");
    private static final Pattern UNDERLYING_NETS = Pattern.compile("UnderlyingNetworks:\\s*\\[([^\\]]*)\\]");
    private static final Pattern UIDS_BLOCK = Pattern.compile("Uids:\\s*<?\\{([^}]*)\\}>?");
    private static final Pattern SINGLE_UID = Pattern.compile("(?<![A-Za-z0-9_])Uid:\\s*(\\d+)\\b");
    private static final Pattern UID_RANGE_TOKEN = Pattern.compile("(\\d+)(?:-(\\d+))?");
    private static final Pattern INTEGER_TOKEN = Pattern.compile("\\b(\\d+)\\b");

    record UidRange(int startUid, int endUid) {
        boolean contains(int uid) {
            return uid >= startUid && uid <= endUid;
        }
    }

    record NetworkSummary(
            int netId,
            List<String> transports,
            String state,
            boolean validated,
            boolean metered,
            boolean primary,
            boolean captivePortal,
            boolean suspended,
            String iface,
            Integer mtu,
            Set<DiagnosticLogRedactor.IpCategory> addrTypes,
            Set<DiagnosticLogRedactor.IpCategory> dnsTypes,
            boolean defaultIpv4Route,
            boolean defaultIpv6Route,
            Integer ownerUid,
            List<Integer> underlyingNetIds,
            List<UidRange> vpnUidRanges) {

        boolean isVpn() {
            return transports != null && transports.contains("VPN");
        }

        /** Returns true/false if VPN UID ranges were parsed, or null if not a VPN or ranges absent. */
        Boolean coversUid(int uid) {
            if (!isVpn() || uid < 0 || vpnUidRanges == null || vpnUidRanges.isEmpty()) {
                return null;
            }
            for (UidRange range : vpnUidRanges) {
                if (range.contains(uid)) return Boolean.TRUE;
            }
            return Boolean.FALSE;
        }

        /**
         * Returns {@code Boolean.TRUE} if this VPN belongs to or routes traffic for {@code userId},
         * {@code Boolean.FALSE} if it demonstrably belongs to another user, or {@code null} when
         * neither {@code OwnerUid} nor UID ranges are available to attribute it.
         */
        Boolean appliesToUser(int userId) {
            if (!isVpn() || userId < 0) return Boolean.FALSE;
            if (ownerUid != null && ownerUid >= 0) {
                if ((ownerUid / 100000) == userId) {
                    return Boolean.TRUE;
                }
                if (vpnUidRanges == null || vpnUidRanges.isEmpty()) {
                    return Boolean.FALSE;
                }
            }
            if (vpnUidRanges != null && !vpnUidRanges.isEmpty()) {
                int userMin = userId * 100000;
                int userMax = userMin + 99999;
                for (UidRange r : vpnUidRanges) {
                    if (r.startUid() <= userMax && r.endUid() >= userMin) {
                        return Boolean.TRUE;
                    }
                }
                return Boolean.FALSE;
            }
            return null;
        }
    }

    record Report(Integer activeDefaultNetId, List<NetworkSummary> networks) { }

    record ParseOutcome(Report report, boolean stoppedAtBoundary) { }

    private ConnectivityDumpParser() { }

    static Report parse(Reader reader) throws IOException {
        ParseOutcome outcome = parseWithBoundary(reader);
        return outcome == null ? null : outcome.report();
    }

    static ParseOutcome parseWithBoundary(Reader reader) throws IOException {
        if (reader == null) return null;
        BoundedLineReader lines = new BoundedLineReader(reader, MAX_LINE_CHARS);
        Integer activeDefaultNetId = null;
        List<NetworkSummary> networks = new ArrayList<>();
        boolean inCurrentNetworks = false;
        boolean stoppedAtBoundary = false;
        boolean sawRecognizedContent = false;
        int lineCount = 0;

        String line;
        while ((line = lines.readLine()) != null) {
            lineCount++;
            if (lineCount > MAX_LINES) break;
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;

            if (BoundedDumpProcess.scanErrorLine(line) != null) return null;

            Matcher def = ACTIVE_DEFAULT.matcher(trimmed);
            if (def.matches()) {
                activeDefaultNetId = parseIntOrNull(def.group(1));
                sawRecognizedContent = true;
                continue;
            }
            if ("Current Networks:".equals(trimmed)) {
                inCurrentNetworks = true;
                sawRecognizedContent = true;
                continue;
            }
            if (!inCurrentNetworks) {
                if (trimmed.startsWith("NetworkProviders for:")) {
                    sawRecognizedContent = true;
                }
                continue;
            }

            // A top-level (zero-indent) heading ends "Current Networks:".
            if (leadingIndent(line) == 0) {
                stoppedAtBoundary = true;
                break;
            }

            if (trimmed.startsWith("NetworkAgentInfo{") && networks.size() < MAX_NETWORKS) {
                NetworkSummary summary = parseNetworkAgentLine(trimmed);
                if (summary != null) {
                    networks.add(summary);
                }
            }
        }

        if (!sawRecognizedContent && networks.isEmpty()) {
            return null;
        }
        return new ParseOutcome(
                new Report(activeDefaultNetId, Collections.unmodifiableList(networks)),
                stoppedAtBoundary);
    }

    private static NetworkSummary parseNetworkAgentLine(String line) {
        Matcher idm = NETWORK_ID.matcher(line);
        if (!idm.find()) return null;
        Integer netId = parseIntOrNull(idm.group(1));
        if (netId == null) return null;

        String state = "UNKNOWN";
        Matcher sm = NI_STATE.matcher(line);
        if (sm.find()) {
            state = sm.group(1);
        }

        boolean primary = line.contains("TRANSPORT_PRIMARY");
        String iface = null;
        Matcher im = INTERFACE_NAME.matcher(line);
        if (im.find()) {
            iface = im.group(1);
        }

        Integer mtu = null;
        Matcher mm = MTU.matcher(line);
        if (mm.find()) {
            mtu = parseIntOrNull(mm.group(1));
        }

        Set<DiagnosticLogRedactor.IpCategory> addrTypes = new LinkedHashSet<>();
        Matcher lm = LINK_ADDRESSES.matcher(line);
        if (lm.find()) {
            classifyCsvIps(lm.group(1), addrTypes);
        }

        Set<DiagnosticLogRedactor.IpCategory> dnsTypes = new LinkedHashSet<>();
        Matcher dm = DNS_ADDRESSES.matcher(line);
        if (dm.find()) {
            classifyCsvIps(dm.group(1), dnsTypes);
        }

        boolean defaultIpv4Route = false;
        boolean defaultIpv6Route = false;
        Matcher rm = ROUTES.matcher(line);
        if (rm.find()) {
            String routes = rm.group(1);
            defaultIpv4Route = routes.contains("0.0.0.0/0 ->");
            defaultIpv6Route = routes.contains("::/0 ->");
        }

        List<String> transports = new ArrayList<>();
        Matcher tm = TRANSPORTS.matcher(line);
        if (tm.find()) {
            for (String t : tm.group(1).split("\\|")) {
                if (!t.isEmpty()) transports.add(t);
            }
        }

        Set<String> caps = new LinkedHashSet<>();
        Matcher cm = CAPABILITIES.matcher(line);
        if (cm.find()) {
            for (String c : cm.group(1).split("&")) {
                if (!c.isEmpty()) caps.add(c);
            }
        }
        boolean validated = caps.contains("VALIDATED") || line.contains("IS_VALIDATED");
        boolean metered = !caps.contains("NOT_METERED") && !line.contains("IS_UNMETERED");
        boolean captivePortal = caps.contains("CAPTIVE_PORTAL");
        boolean suspended = "SUSPENDED".equals(state)
                || (!caps.contains("NOT_SUSPENDED") && caps.contains("SUSPENDED"));

        Integer ownerUid = null;
        Matcher om = OWNER_UID.matcher(line);
        if (om.find()) {
            Integer parsed = parseIntOrNull(om.group(1));
            if (parsed != null && parsed >= 0) {
                ownerUid = parsed;
            }
        }

        List<Integer> underlying = new ArrayList<>();
        Matcher um = UNDERLYING_NETS.matcher(line);
        if (um.find()) {
            Matcher num = INTEGER_TOKEN.matcher(um.group(1));
            while (num.find()) {
                Integer u = parseIntOrNull(num.group(1));
                if (u != null) underlying.add(u);
            }
        }

        List<UidRange> vpnRanges = new ArrayList<>();
        if (transports.contains("VPN")) {
            Matcher uidsMatcher = UIDS_BLOCK.matcher(line);
            if (uidsMatcher.find()) {
                Matcher rangeMatcher = UID_RANGE_TOKEN.matcher(uidsMatcher.group(1));
                while (rangeMatcher.find()) {
                    Integer start = parseIntOrNull(rangeMatcher.group(1));
                    Integer end = rangeMatcher.group(2) != null
                            ? parseIntOrNull(rangeMatcher.group(2))
                            : start;
                    if (start != null && end != null && start <= end) {
                        vpnRanges.add(new UidRange(start, end));
                    }
                }
            } else {
                // Android formats single-UID per-app VPNs as "Uid: <uid>" rather than "Uids: <{...}>".
                Matcher singleUidMatcher = SINGLE_UID.matcher(line);
                if (singleUidMatcher.find()) {
                    Integer singleUid = parseIntOrNull(singleUidMatcher.group(1));
                    if (singleUid != null && singleUid >= 0) {
                        vpnRanges.add(new UidRange(singleUid, singleUid));
                    }
                }
            }
        }

        return new NetworkSummary(
                netId,
                Collections.unmodifiableList(transports),
                state,
                validated,
                metered,
                primary,
                captivePortal,
                suspended,
                iface,
                mtu,
                Collections.unmodifiableSet(addrTypes),
                Collections.unmodifiableSet(dnsTypes),
                defaultIpv4Route,
                defaultIpv6Route,
                ownerUid,
                Collections.unmodifiableList(underlying),
                Collections.unmodifiableList(vpnRanges));
    }

    private static void classifyCsvIps(String rawList, Set<DiagnosticLogRedactor.IpCategory> out) {
        if (rawList == null || rawList.trim().isEmpty()) return;
        for (String token : rawList.split("[,\\s]+")) {
            if (token.isEmpty()) continue;
            DiagnosticLogRedactor.IpCategory cat = DiagnosticLogRedactor.classifyIpLiteral(token);
            if (cat != DiagnosticLogRedactor.IpCategory.INVALID) {
                out.add(cat);
            }
        }
    }

    private static int leadingIndent(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        return i;
    }

    private static Integer parseIntOrNull(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static final class BoundedLineReader {
        record LineResult(String text, boolean truncated) { }

        private final Reader reader;
        private final int maxLineChars;
        private final char[] buf = new char[2048];
        private int pos;
        private int len;
        private boolean eof;

        BoundedLineReader(Reader reader, int maxLineChars) {
            this.reader = reader;
            this.maxLineChars = maxLineChars;
        }

        String readLine() throws IOException {
            LineResult res = readLineResult();
            return res == null ? null : res.text();
        }

        LineResult readLineResult() throws IOException {
            if (eof && pos >= len) return null;
            StringBuilder out = new StringBuilder(128);
            boolean overflow = false;
            boolean sawAny = false;
            while (true) {
                if (pos >= len) {
                    int n = reader.read(buf, 0, buf.length);
                    if (n < 0) {
                        eof = true;
                        return sawAny ? new LineResult(out.toString(), overflow) : null;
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
                        return new LineResult(out.toString(), overflow);
                    }
                    if (!overflow) {
                        if (out.length() < maxLineChars) {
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

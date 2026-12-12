package com.vigil.app;

import java.io.IOException;
import java.io.Reader;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dependency-free streaming parser for {@code dumpsys netpolicy}.
 * Extracts global background/power network restrictions and per-UID policy/effective block status
 * for target UIDs (GMS, GSF, watched apps) while skipping carrier subscriber IDs and stats history.
 */
final class NetPolicyDumpParser {
    static final int MAX_LINE_CHARS = 4096;
    static final int MAX_LINES = 50_000;

    private static final Pattern UID_POLICY_LINE = Pattern.compile(
            "^UID=(\\d+)\\s+policy=(\\d+)\\s*(?:\\(([^)]*)\\))?.*$");
    private static final Pattern ALLOWLIST_UID_LINE = Pattern.compile("^UID=(\\d+)(?::\\s*(true|false))?\\s*$");
    private static final Pattern UID_STATUS_PREFIX = Pattern.compile("^UID=(\\d+)\\s+(.*)$");
    private static final Pattern STATE_BLOCK = Pattern.compile("\\bstate=\\{([^}]*)\\}");
    private static final Pattern BLOCKED_STATE_BLOCK = Pattern.compile("\\bblocked_state=\\{([^}]*)\\}");
    private static final Pattern METERED_IFACES = Pattern.compile("^Metered ifaces:\\s*\\{([^}]*)\\}\\s*$");
    private static final Pattern PROC_STATE = Pattern.compile("\\bprocState=([^,\\s}]+)");
    private static final Pattern BLOCKED_REASONS = Pattern.compile("\\bblocked=([^,\\s}]+)");
    private static final Pattern EFFECTIVE_BLOCK = Pattern.compile("\\beffective=([^,\\s}]+)");

    record UidPolicyInfo(
            int uid,
            int policyFlags,
            String policyLabel,
            boolean powerSaveAllowlist,
            boolean powerSaveExceptIdleAllowlist,
            boolean restrictBgAllowlist,
            String procState,
            String blockedReasons,
            String effectiveBlock) { }

    record Report(
            Boolean restrictBackground,
            Boolean restrictPower,
            Boolean deviceIdle,
            Boolean restrictedNetworkingMode,
            Boolean lowPowerStandbyMode,
            Set<String> meteredIfaces,
            Map<Integer, UidPolicyInfo> uidPolicies) { }

    record ParseOutcome(Report report, boolean stoppedAtBoundary) { }

    private static final class MutableUid {
        final int uid;
        int policyFlags;
        String policyLabel = "NONE";
        boolean powerSaveAllowlist;
        boolean powerSaveExceptIdleAllowlist;
        boolean defaultRestrictBgAllowlist;
        boolean defaultRestrictBgRevoked;
        boolean explicitRestrictBgAllowlist;
        String procState;
        String blockedReasons;
        String effectiveBlock;

        MutableUid(int uid) {
            this.uid = uid;
        }

        UidPolicyInfo freeze() {
            boolean effectiveRestrictBg = explicitRestrictBgAllowlist
                    || (defaultRestrictBgAllowlist && !defaultRestrictBgRevoked);
            return new UidPolicyInfo(
                    uid,
                    policyFlags,
                    policyLabel,
                    powerSaveAllowlist,
                    powerSaveExceptIdleAllowlist,
                    effectiveRestrictBg,
                    procState,
                    blockedReasons,
                    effectiveBlock);
        }
    }

    private NetPolicyDumpParser() { }

    static Report parse(Reader reader, Set<Integer> targetUids) throws IOException {
        ParseOutcome outcome = parseWithBoundary(reader, targetUids);
        return outcome == null ? null : outcome.report();
    }

    static ParseOutcome parseWithBoundary(Reader reader, Set<Integer> targetUids) throws IOException {
        if (reader == null) return null;
        ConnectivityDumpParser.BoundedLineReader lines =
                new ConnectivityDumpParser.BoundedLineReader(reader, MAX_LINE_CHARS);
        Set<Integer> targets = targetUids == null ? Collections.emptySet() : targetUids;
        // Android power-save whitelist sections use appId (uid % 100000); build reverse lookup.
        Map<Integer, Set<Integer>> appIdToTargetUids = new HashMap<>();
        for (Integer uid : targets) {
            if (uid != null && uid >= 0) {
                appIdToTargetUids.computeIfAbsent(uid % 100000, k -> new LinkedHashSet<>()).add(uid);
            }
        }

        Boolean restrictBackground = null;
        Boolean restrictPower = null;
        Boolean deviceIdle = null;
        Boolean restrictedNetworkingMode = null;
        Boolean lowPowerStandbyMode = null;
        Set<String> meteredIfaces = new LinkedHashSet<>();
        Map<Integer, MutableUid> uidMap = new LinkedHashMap<>();

        enum Section {
            HEADER,
            SKIP,
            UID_POLICIES,
            POWER_SAVE_EXCEPT_IDLE,
            POWER_SAVE_WHITELIST,
            DEFAULT_RESTRICT_BG_ALLOWLIST,
            DEFAULT_RESTRICT_BG_REVOKED,
            RESTRICT_BG_ALLOWLIST,
            UID_STATUS
        }
        Section section = Section.HEADER;
        boolean sawRecognizedContent = false;
        boolean stoppedAtBoundary = false;

        int lineCount = 0;
        String line;
        while ((line = lines.readLine()) != null) {
            lineCount++;
            if (lineCount > MAX_LINES) break;
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (BoundedDumpProcess.scanErrorLine(line) != null) return null;

            if (trimmed.startsWith("Stats:") || trimmed.startsWith("MultipathPolicyTracker:")) {
                stoppedAtBoundary = true;
                break;
            }

            if (trimmed.startsWith("System ready:")) {
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Restrict background:")) {
                restrictBackground = parseBoolAfterColon(trimmed);
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Restrict power:")) {
                restrictPower = parseBoolAfterColon(trimmed);
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Device idle:")) {
                deviceIdle = parseBoolAfterColon(trimmed);
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Restricted networking mode:")) {
                restrictedNetworkingMode = parseBoolAfterColon(trimmed);
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Low Power Standby mode:")) {
                lowPowerStandbyMode = parseBoolAfterColon(trimmed);
                sawRecognizedContent = true;
                continue;
            }
            Matcher mf = METERED_IFACES.matcher(trimmed);
            if (mf.matches()) {
                sawRecognizedContent = true;
                for (String token : mf.group(1).split("[,\\s]+")) {
                    if (token.matches("[A-Za-z0-9_.:-]+")) {
                        meteredIfaces.add(token);
                    }
                }
                continue;
            }

            if (leadingIndent(line) == 0 && trimmed.endsWith(":")) {
                if ("Policy for UIDs:".equals(trimmed)) {
                    section = Section.UID_POLICIES;
                } else if ("Power save whitelist (except idle) app ids:".equals(trimmed)
                        || "Power save allowlist (except idle) app ids:".equals(trimmed)) {
                    section = Section.POWER_SAVE_EXCEPT_IDLE;
                } else if ("Power save whitelist app ids:".equals(trimmed)
                        || "Power save allowlist app ids:".equals(trimmed)) {
                    section = Section.POWER_SAVE_WHITELIST;
                } else if ("Default restrict background whitelist revoked by users:".equals(trimmed)
                        || "Default restrict background allowlist revoked by users:".equals(trimmed)) {
                    section = Section.DEFAULT_RESTRICT_BG_REVOKED;
                } else if ("Default restrict background whitelist:".equals(trimmed)
                        || "Default restrict background allowlist:".equals(trimmed)
                        || "Default restrict background whitelist (restrict background):".equals(trimmed)
                        || "Default restrict background allowlist (restrict background):".equals(trimmed)) {
                    section = Section.DEFAULT_RESTRICT_BG_ALLOWLIST;
                } else if ("Restrict background whitelist:".equals(trimmed)
                        || "Restrict background allowlist:".equals(trimmed)
                        || "Restrict background whitelist (restrict background):".equals(trimmed)
                        || "Restrict background allowlist (restrict background):".equals(trimmed)) {
                    section = Section.RESTRICT_BG_ALLOWLIST;
                } else if ("Status for all known UIDs:".equals(trimmed)) {
                    section = Section.UID_STATUS;
                } else {
                    section = Section.SKIP;
                }
                continue;
            }

            if (section == Section.UID_POLICIES) {
                Matcher m = UID_POLICY_LINE.matcher(trimmed);
                if (m.matches()) {
                    Integer uid = parseIntOrNull(m.group(1));
                    Integer flags = parseIntOrNull(m.group(2));
                    if (uid != null && flags != null && targets.contains(uid)) {
                        MutableUid info = uidMap.computeIfAbsent(uid, MutableUid::new);
                        info.policyFlags = flags;
                        String label = m.group(3);
                        info.policyLabel = (label != null && !label.trim().isEmpty())
                                ? DiagnosticLogRedactor.sanitizeSingleLine(label, 64)
                                : (flags == 0 ? "NONE" : Integer.toString(flags));
                    }
                }
            } else if (section == Section.POWER_SAVE_EXCEPT_IDLE || section == Section.POWER_SAVE_WHITELIST) {
                Matcher m = ALLOWLIST_UID_LINE.matcher(trimmed);
                if (m.matches()) {
                    Integer id = parseIntOrNull(m.group(1));
                    boolean allowed = m.group(2) == null || "true".equals(m.group(2));
                    if (id != null && allowed) {
                        Set<Integer> matchedUids = targets.contains(id)
                                ? Collections.singleton(id)
                                : appIdToTargetUids.get(id);
                        if (matchedUids != null) {
                            for (Integer targetUid : matchedUids) {
                                MutableUid info = uidMap.computeIfAbsent(targetUid, MutableUid::new);
                                if (section == Section.POWER_SAVE_EXCEPT_IDLE) {
                                    info.powerSaveExceptIdleAllowlist = true;
                                } else {
                                    info.powerSaveAllowlist = true;
                                }
                            }
                        }
                    }
                }
            } else if (section == Section.DEFAULT_RESTRICT_BG_ALLOWLIST) {
                Matcher m = ALLOWLIST_UID_LINE.matcher(trimmed);
                if (m.matches()) {
                    Integer id = parseIntOrNull(m.group(1));
                    boolean allowed = m.group(2) == null || "true".equals(m.group(2));
                    if (id != null && allowed) {
                        Set<Integer> matchedUids = targets.contains(id)
                                ? Collections.singleton(id)
                                : appIdToTargetUids.get(id);
                        if (matchedUids != null) {
                            for (Integer targetUid : matchedUids) {
                                uidMap.computeIfAbsent(targetUid, MutableUid::new).defaultRestrictBgAllowlist = true;
                            }
                        }
                    }
                }
            } else if (section == Section.DEFAULT_RESTRICT_BG_REVOKED) {
                Matcher m = ALLOWLIST_UID_LINE.matcher(trimmed);
                if (m.matches()) {
                    Integer uid = parseIntOrNull(m.group(1));
                    boolean revoked = m.group(2) == null || "true".equals(m.group(2));
                    if (uid != null && revoked && targets.contains(uid)) {
                        uidMap.computeIfAbsent(uid, MutableUid::new).defaultRestrictBgRevoked = true;
                    }
                }
            } else if (section == Section.RESTRICT_BG_ALLOWLIST) {
                Matcher m = ALLOWLIST_UID_LINE.matcher(trimmed);
                if (m.matches()) {
                    Integer uid = parseIntOrNull(m.group(1));
                    boolean allowed = m.group(2) == null || "true".equals(m.group(2));
                    if (uid != null && allowed && targets.contains(uid)) {
                        uidMap.computeIfAbsent(uid, MutableUid::new).explicitRestrictBgAllowlist = true;
                    }
                }
            } else if (section == Section.UID_STATUS) {
                Matcher m = UID_STATUS_PREFIX.matcher(trimmed);
                if (m.matches()) {
                    Integer uid = parseIntOrNull(m.group(1));
                    if (uid != null && targets.contains(uid)) {
                        String rest = m.group(2);
                        Matcher sb = STATE_BLOCK.matcher(rest);
                        Matcher bb = BLOCKED_STATE_BLOCK.matcher(rest);
                        boolean matchedState = sb.find();
                        boolean matchedBlocked = bb.find();
                        if (matchedState || matchedBlocked) {
                            MutableUid info = uidMap.computeIfAbsent(uid, MutableUid::new);
                            if (matchedState) {
                                info.procState = extractGroup1(PROC_STATE, sb.group(1));
                            }
                            if (matchedBlocked) {
                                info.blockedReasons = extractGroup1(BLOCKED_REASONS, bb.group(1));
                                info.effectiveBlock = extractGroup1(EFFECTIVE_BLOCK, bb.group(1));
                            }
                        }
                    }
                }
            }
        }

        if (!sawRecognizedContent) return null;

        Map<Integer, UidPolicyInfo> frozen = new LinkedHashMap<>();
        for (Map.Entry<Integer, MutableUid> e : uidMap.entrySet()) {
            frozen.put(e.getKey(), e.getValue().freeze());
        }
        return new ParseOutcome(
                new Report(
                        restrictBackground,
                        restrictPower,
                        deviceIdle,
                        restrictedNetworkingMode,
                        lowPowerStandbyMode,
                        Collections.unmodifiableSet(meteredIfaces),
                        Collections.unmodifiableMap(frozen)),
                stoppedAtBoundary);
    }

    private static String extractGroup1(Pattern p, String text) {
        if (text == null) return null;
        Matcher m = p.matcher(text);
        return m.find() ? DiagnosticLogRedactor.sanitizeSingleLine(m.group(1), 64) : null;
    }

    private static Boolean parseBoolAfterColon(String line) {
        int idx = line.indexOf(':');
        if (idx < 0) return null;
        String v = line.substring(idx + 1).trim().toLowerCase(Locale.ROOT);
        if ("true".equals(v)) return Boolean.TRUE;
        if ("false".equals(v)) return Boolean.FALSE;
        return null;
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
}

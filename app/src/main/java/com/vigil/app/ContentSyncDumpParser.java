package com.vigil.app;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dependency-free early-stopping parser for {@code dumpsys content}.
 * Maps account names strictly to opaque local indices ({@code acct#1}, {@code acct#2}, ...),
 * drops user profile nicknames, resolves authority-to-package mappings from {@code Sync adapters},
 * and retains only sync rows relevant to watched apps (plus key Google mail/calendar authorities
 * when the owning package is watched). Stops immediately at {@code Observer tree:}.
 */
final class ContentSyncDumpParser {
    static final int MAX_LINE_CHARS = 4096;
    static final int MAX_LINES = 20_000;

    private static final Pattern AUTO_SYNC_ENTRY = Pattern.compile("\\bu(\\d+)=(true|false)\\b");
    private static final Pattern ACCOUNT_HEADER = Pattern.compile(
            "^Account\\s+(.+?)\\s+u(\\d+)\\s+(\\S+)(?:\\s+\\([^)]*\\))?\\s*$");
    private static final Pattern SYNC_ADAPTER_USER = Pattern.compile("^Sync adapters for UserInfo\\{(\\d+):.*$");
    private static final Pattern SYNC_ADAPTER_INFO = Pattern.compile(
            "SyncAdapterType\\s*\\{name=([^,\\s}]+),\\s*type=([^,\\s}]+),[^}]*packageName=([A-Za-z0-9_.]+)\\}");
    private static final Pattern TABLE_DIVIDER = Pattern.compile("^[=-]{5,}$");
    private static final Pattern LAST_SYNC_DATE = Pattern.compile(
            "(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}(?::\\d{2})?|\\d{2}-\\d{2}\\s+\\d{2}:\\d{2})");
    // Matches AOSP SyncManager backoff/delay tokens:
    // - continuation or inline "B: <time/duration>" (backoff) and "D: <time/duration>" (delay)
    // - "backoff=<val>" / "backoff: <val>" / "in <N>[smhd]"
    private static final Pattern AOSP_BACKOFF_CELL = Pattern.compile(
            "(?:^|\\s)B:\\s*(\\+?\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}(?::\\d{2})?|\\+?\\d+(?:[dhms]\\d*)+|\\d{1,2}:\\d{2}(?::\\d{2})?|none)");
    private static final Pattern AOSP_DELAY_CELL = Pattern.compile(
            "(?:^|\\s)D:\\s*(\\+?\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}(?::\\d{2})?|\\+?\\d+(?:[dhms]\\d*)+|\\d{1,2}:\\d{2}(?::\\d{2})?|none)");
    private static final Pattern BACKOFF_HINT = Pattern.compile(
            "(?i)\\b(?:backoff\\s*[:=]\\s*([A-Za-z0-9_:+.-]{1,32})|(in\\s+\\d+(?:ms|s|m|h|d)))\\b");

    private static final Map<String, String> WELL_KNOWN_AUTHORITY_PACKAGES;
    static {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("gmail-ls", "com.google.android.gm");
        map.put("com.google.android.gm.email.provider", "com.google.android.gm");
        map.put("com.google.android.gm.tasks.provider", "com.google.android.gm");
        map.put("com.android.calendar", "com.google.android.calendar");
        map.put("com.google.android.calendar.tasks", "com.google.android.calendar");
        map.put("com.google.android.keep", "com.google.android.keep");
        map.put("com.google.android.apps.docs", "com.google.android.apps.docs");
        WELL_KNOWN_AUTHORITY_PACKAGES = Collections.unmodifiableMap(map);
    }

    record SyncAuthorityRow(
            String accountRef,
            String accountType,
            String authority,
            String packageName,
            String syncable,
            Boolean enabled,
            Integer totalCount,
            Integer failCount,
            String lastSync,
            String backoff) { }

    record Report(
            Boolean dataConnected,
            Boolean batterySaver,
            String bgNetRestriction,
            Boolean userAutoSync,
            Boolean storageLow,
            Boolean clockValid,
            Integer activeSyncs,
            Integer pendingSyncs,
            int googleAccountCount,
            List<SyncAuthorityRow> watchedAuthorities) { }

    record ParseOutcome(Report report, boolean stoppedAtBoundary) { }

    private record RawSyncRow(
            String accountRef,
            String accountType,
            String authority,
            String syncable,
            Boolean enabled,
            Integer totalCount,
            Integer failCount,
            String lastSync,
            String backoff) { }

    private ContentSyncDumpParser() { }

    static Report parse(Reader reader, int userId, Set<String> watchedPackages) throws IOException {
        ParseOutcome outcome = parseWithBoundary(reader, userId, watchedPackages);
        return outcome == null ? null : outcome.report();
    }

    static ParseOutcome parseWithBoundary(Reader reader, int userId, Set<String> watchedPackages) throws IOException {
        if (reader == null || userId < 0) return null;
        ConnectivityDumpParser.BoundedLineReader lines =
                new ConnectivityDumpParser.BoundedLineReader(reader, MAX_LINE_CHARS);
        Set<String> watched = watchedPackages == null ? Collections.emptySet() : watchedPackages;

        Boolean dataConnected = null;
        Boolean batterySaver = null;
        String bgNetRestriction = null;
        Boolean userAutoSync = null;
        Boolean storageLow = null;
        Boolean clockValid = null;
        Integer activeSyncs = null;
        Integer pendingSyncs = null;
        int googleAccountCount = 0;

        boolean sawRecognizedContent = false;
        boolean stoppedAtBoundary = false;
        boolean inSyncStatus = false;
        boolean inSyncAdaptersForUser = false;
        int accountSeq = 0;
        String currentAcctRef = null;
        String currentAcctType = null;
        boolean currentAcctMatchesUser = false;
        int lastRowIdx = -1;

        List<RawSyncRow> rawRows = new ArrayList<>();
        // Key: authority + "|" + accountType -> owning packageName
        Map<String, String> adapterPackages = new LinkedHashMap<>();

        int lineCount = 0;
        String line;
        while ((line = lines.readLine()) != null) {
            lineCount++;
            if (lineCount > MAX_LINES) break;
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            if (BoundedDumpProcess.scanErrorLine(line) != null) return null;

            if (trimmed.startsWith("Observer tree:") || trimmed.startsWith("Cached content:")) {
                stoppedAtBoundary = true;
                break;
            }

            if (trimmed.startsWith("Data connected:")) {
                dataConnected = parseBooleanAfterColon(trimmed);
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Battery saver:")) {
                batterySaver = parseBooleanAfterColon(trimmed);
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Background network restriction:")) {
                bgNetRestriction = DiagnosticLogRedactor.sanitizeSingleLine(valueAfterColon(trimmed), 48);
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Auto sync:")) {
                Matcher m = AUTO_SYNC_ENTRY.matcher(trimmed);
                while (m.find()) {
                    if (Integer.toString(userId).equals(m.group(1))) {
                        userAutoSync = Boolean.parseBoolean(m.group(2));
                    }
                }
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Storage low:")) {
                storageLow = parseBooleanAfterColon(trimmed);
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Clock valid:")) {
                clockValid = parseBooleanAfterColon(trimmed);
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Active Syncs:")) {
                activeSyncs = parseIntOrNull(valueAfterColon(trimmed));
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Pending Syncs:")) {
                pendingSyncs = parseIntOrNull(valueAfterColon(trimmed));
                sawRecognizedContent = true;
                continue;
            }

            if ("Sync Status".equals(trimmed)) {
                inSyncStatus = true;
                inSyncAdaptersForUser = false;
                lastRowIdx = -1;
                sawRecognizedContent = true;
                continue;
            }
            if (trimmed.startsWith("Per Adapter History")
                    || trimmed.startsWith("SyncManager Config:")
                    || trimmed.startsWith("Recent Sync History")) {
                inSyncStatus = false;
                inSyncAdaptersForUser = false;
                lastRowIdx = -1;
                continue;
            }
            Matcher adapterUser = SYNC_ADAPTER_USER.matcher(trimmed);
            if (adapterUser.matches()) {
                inSyncStatus = false;
                lastRowIdx = -1;
                inSyncAdaptersForUser = Integer.toString(userId).equals(adapterUser.group(1));
                sawRecognizedContent = true;
                continue;
            }

            if (inSyncStatus) {
                if (trimmed.startsWith("Account ")) {
                    // Always clear prior account context before parsing any new Account heading
                    // so locked/malformed headings can never bleed rows into a previous account.
                    currentAcctMatchesUser = false;
                    currentAcctRef = null;
                    currentAcctType = null;
                    lastRowIdx = -1;
                    Matcher am = ACCOUNT_HEADER.matcher(trimmed);
                    if (am.matches()) {
                        String acctUser = am.group(2);
                        String acctType = am.group(3);
                        if (Integer.toString(userId).equals(acctUser)) {
                            currentAcctMatchesUser = true;
                            accountSeq++;
                            currentAcctRef = "acct#" + accountSeq;
                            currentAcctType = acctType;
                            if ("com.google".equals(acctType)) {
                                googleAccountCount++;
                            }
                        }
                    }
                    continue;
                }
                if (!currentAcctMatchesUser || currentAcctRef == null) continue;
                if (TABLE_DIVIDER.matcher(trimmed).matches() || trimmed.startsWith("Authority")) {
                    lastRowIdx = -1;
                    continue;
                }
                RawSyncRow parsed = parseSyncStatusRow(currentAcctRef, currentAcctType, trimmed);
                if (parsed != null) {
                    rawRows.add(parsed);
                    lastRowIdx = rawRows.size() - 1;
                } else if (lastRowIdx >= 0) {
                    // AOSP prints Today/Week/Last continuation rows under the same authority carrying
                    // D: (delay) and B: (backoff) values; merge them back into the owning row.
                    String contBackoff = extractBackoffOrDelay(trimmed);
                    if (!"none".equals(contBackoff)) {
                        RawSyncRow prev = rawRows.get(lastRowIdx);
                        String merged = mergeBackoff(prev.backoff(), contBackoff);
                        rawRows.set(lastRowIdx, new RawSyncRow(
                                prev.accountRef(), prev.accountType(), prev.authority(),
                                prev.syncable(), prev.enabled(), prev.totalCount(),
                                prev.failCount(), prev.lastSync(), merged));
                    }
                }
            } else if (inSyncAdaptersForUser) {
                Matcher sm = SYNC_ADAPTER_INFO.matcher(trimmed);
                if (sm.find()) {
                    String auth = sm.group(1);
                    String type = sm.group(2);
                    String pkg = sm.group(3);
                    adapterPackages.put(auth + "|" + type, pkg);
                    adapterPackages.putIfAbsent(auth, pkg);
                }
            }
        }

        if (!sawRecognizedContent) {
            return null;
        }

        List<SyncAuthorityRow> watchedRows = new ArrayList<>();
        for (RawSyncRow raw : rawRows) {
            String ownerPkg = adapterPackages.get(raw.authority() + "|" + raw.accountType());
            if (ownerPkg == null) {
                ownerPkg = adapterPackages.get(raw.authority());
            }
            if (ownerPkg == null) {
                ownerPkg = WELL_KNOWN_AUTHORITY_PACKAGES.get(raw.authority());
            }
            if (ownerPkg != null && watched.contains(ownerPkg)) {
                watchedRows.add(new SyncAuthorityRow(
                        raw.accountRef(),
                        raw.accountType(),
                        raw.authority(),
                        ownerPkg,
                        raw.syncable(),
                        raw.enabled(),
                        raw.totalCount(),
                        raw.failCount(),
                        raw.lastSync(),
                        raw.backoff()));
            }
        }

        return new ParseOutcome(
                new Report(
                        dataConnected,
                        batterySaver,
                        bgNetRestriction,
                        userAutoSync,
                        storageLow,
                        clockValid,
                        activeSyncs,
                        pendingSyncs,
                        googleAccountCount,
                        Collections.unmodifiableList(watchedRows)),
                stoppedAtBoundary);
    }

    /**
     * Parses a table row under {@code Authority Syncable Enabled Stats Loc Poll Per Feed User Othr Tot Fail Can Time Last Sync Backoff}.
     */
    private static RawSyncRow parseSyncStatusRow(String acctRef, String acctType, String trimmed) {
        String[] tokens = trimmed.split("\\s+");
        if (tokens.length < 3) return null;
        String authority = tokens[0];
        if (!authority.matches("[A-Za-z0-9._-]+")) return null;
        String syncable = tokens[1];
        if (!syncable.matches("-?\\d+|true|false")) return null;
        String enabledRaw = tokens[2].toLowerCase(Locale.ROOT);
        if (!"true".equals(enabledRaw) && !"false".equals(enabledRaw)) return null;
        Boolean enabled = Boolean.parseBoolean(enabledRaw);

        // Extract optional Tot / Fail counts if standard column layout is present.
        // Standard columns: 0=Auth, 1=Syncable, 2=Enabled, 3=Stats(optional or numeric), ...
        // When Stats is blank/hyphen or "Total": columns shift slightly across Android versions.
        // Detect numeric run of [Loc, Poll, Per, Feed, User, Othr, Tot, Fail, Can].
        Integer totalCount = null;
        Integer failCount = null;
        int numRunStart = findNumericStatsRun(tokens, 3);
        if (numRunStart >= 0 && numRunStart + 8 < tokens.length) {
            totalCount = parseIntOrNull(tokens[numRunStart + 6]);
            failCount = parseIntOrNull(tokens[numRunStart + 7]);
        }

        String lastSync = "none";
        Matcher lm = LAST_SYNC_DATE.matcher(trimmed);
        if (lm.find()) {
            lastSync = lm.group(1).replaceAll("\\s+", " ");
        } else if (trimmed.contains("READY") || trimmed.contains("PENDING") || trimmed.contains("ACTIVE")) {
            lastSync = "pending";
        }

        String backoff = extractBackoffOrDelay(trimmed);
        return new RawSyncRow(acctRef, acctType, authority, syncable, enabled, totalCount, failCount, lastSync, backoff);
    }

    private static String extractBackoffOrDelay(String line) {
        if (line == null || line.isEmpty()) return "none";
        String backoffVal = null;
        Matcher bm = AOSP_BACKOFF_CELL.matcher(line);
        if (bm.find()) {
            String raw = bm.group(1).trim().replaceAll("\\s+", " ");
            if (!isNoBackoffToken(raw)) {
                backoffVal = "B:" + DiagnosticLogRedactor.sanitizeSingleLine(raw, 32);
            }
        }
        String delayVal = null;
        Matcher dm = AOSP_DELAY_CELL.matcher(line);
        if (dm.find()) {
            String raw = dm.group(1).trim().replaceAll("\\s+", " ");
            if (!isNoBackoffToken(raw)) {
                delayVal = "D:" + DiagnosticLogRedactor.sanitizeSingleLine(raw, 32);
            }
        }
        if (backoffVal != null && delayVal != null) {
            return backoffVal + "," + delayVal;
        }
        if (backoffVal != null) return backoffVal;
        if (delayVal != null) return delayVal;

        Matcher hm = BACKOFF_HINT.matcher(line);
        if (hm.find()) {
            String explicitVal = hm.group(1);
            if (explicitVal != null) {
                if (isNoBackoffToken(explicitVal)) return "none";
                return "backoff=" + DiagnosticLogRedactor.sanitizeSingleLine(explicitVal, 32);
            }
            String inVal = hm.group(2);
            if (inVal != null) {
                return DiagnosticLogRedactor.sanitizeSingleLine(inVal.replaceAll("\\s+", " "), 32);
            }
        }
        return "none";
    }

    private static boolean isNoBackoffToken(String raw) {
        if (raw == null) return true;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.isEmpty() || "none".equals(lower) || "null".equals(lower)
                || "false".equals(lower) || "0".equals(lower) || "0s".equals(lower) || "-".equals(lower);
    }

    private static String mergeBackoff(String existing, String added) {
        if (added == null || "none".equals(added)) return existing == null ? "none" : existing;
        if (existing == null || "none".equals(existing)) return added;
        if (existing.contains(added)) return existing;
        return DiagnosticLogRedactor.sanitizeSingleLine(existing + "," + added, 48);
    }

    private static int findNumericStatsRun(String[] tokens, int from) {
        for (int i = from; i <= tokens.length - 9; i++) {
            boolean allInt = true;
            for (int j = 0; j < 9; j++) {
                if (!tokens[i + j].matches("\\d+")) {
                    allInt = false;
                    break;
                }
            }
            if (allInt) return i;
        }
        return -1;
    }

    private static String valueAfterColon(String line) {
        int idx = line.indexOf(':');
        return idx >= 0 ? line.substring(idx + 1).trim() : "";
    }

    private static Boolean parseBooleanAfterColon(String line) {
        String v = valueAfterColon(line).toLowerCase(Locale.ROOT);
        if ("true".equals(v)) return Boolean.TRUE;
        if ("false".equals(v)) return Boolean.FALSE;
        return null;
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

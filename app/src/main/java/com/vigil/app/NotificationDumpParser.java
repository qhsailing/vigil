package com.vigil.app;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dependency-free streaming parser for {@code dumpsys notification}.
 * Strictly skips {@code Notification List:}, {@code Snoozed notifications:}, and stops at
 * {@code Zen Log:} so notification titles, message bodies, and sender names are never parsed.
 * Never exports app-controlled channel IDs, channel names, or group IDs — emits only opaque
 * per-report indices ({@code grp#1}, {@code ch#1}, ...), allowlisted enum values, importance,
 * sound category, and DND/group flags. Tracks unclosed multi-line channel/group records so
 * injected newlines inside channel or group names cannot switch sections, requires both
 * {@code mParent=} and {@code mConversationId=} markers on complete single-line channel records,
 * and computes {@code totalBlockedGroups} across the full group set before capping details.
 */
final class NotificationDumpParser {
    static final int MAX_LINE_CHARS = 8192;
    static final int MAX_LINES = 200_000;
    static final int MAX_CHANNELS_PER_APP = 24;

    private static final Pattern APP_SETTINGS_LINE = Pattern.compile(
            "^AppSettings:\\s*([A-Za-z0-9_.]+)\\s*\\((\\d+)\\)(.*)$");
    private static final Pattern APP_IMPORTANCE = Pattern.compile("\\bimportance=([A-Za-z0-9_-]+)");
    private static final Pattern CHANNEL_GROUP_ID = Pattern.compile("mId='([^']*)'");
    private static final Pattern CHANNEL_GROUP_BLOCKED = Pattern.compile("mBlocked=(true|false)");
    private static final Pattern CH_IMPORTANCE = Pattern.compile("mImportance=(-?\\d+)");
    private static final Pattern CH_BYPASS_DND = Pattern.compile("mBypassDnd=(true|false)");
    private static final Pattern CH_SOUND = Pattern.compile("mSound=([^,}]*)");
    private static final Pattern CH_DELETED = Pattern.compile("mDeleted=(true|false)");
    private static final Pattern CH_GROUP = Pattern.compile("mGroup='([^']*)'");
    private static final Pattern CH_PARENT = Pattern.compile("mParent=([^,}]*)");
    private static final Pattern CH_CONVERSATION_ID = Pattern.compile("mConversationId=([^,}]*)");
    private static final Pattern ZEN_MODE_LINE = Pattern.compile("^mZenMode=([A-Z0-9_]+)\\b.*$");
    private static final Pattern INTERRUPTION_FILTER_LINE = Pattern.compile("^mInterruptionFilter=(\\d+)\\b.*$");
    private static final Pattern ZEN_ACTIVE_RULE = Pattern.compile(
            "ZenRule\\[[^\\]]*\\bstate=STATE_TRUE\\b[^\\]]*\\bpkg=([A-Za-z0-9_.]+)");
    private static final Pattern ZEN_ACTIVE_RULE_ENABLED = Pattern.compile(
            "ZenRule\\[[^\\]]*\\benabled=TRUE\\b[^\\]]*\\bstate=STATE_TRUE\\b[^\\]]*\\bpkg=([A-Za-z0-9_.]+)");

    private static final Set<String> ALLOWED_APP_IMPORTANCES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "NONE", "MIN", "LOW", "DEFAULT", "HIGH", "MAX", "UNSPECIFIED", "BANNED",
            "-1000", "0", "1", "2", "3", "4", "5"
    )));

    private static final Set<String> ALLOWED_ZEN_MODES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "ZEN_MODE_OFF",
            "ZEN_MODE_IMPORTANT_INTERRUPTIONS",
            "ZEN_MODE_NO_INTERRUPTIONS",
            "ZEN_MODE_ALARMS"
    )));

    private static final Set<String> ALLOWED_SYSTEM_ZEN_OWNERS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "android",
            "com.android.systemui",
            "com.google.android.apps.wellbeing",
            "com.miui.securitycenter"
    )));

    enum SoundKind {
        SILENT,
        SYSTEM_DEFAULT,
        APP_RESOURCE,
        CUSTOM_URI,
        UNKNOWN
    }

    record ChannelGroupInfo(String groupRef, boolean blocked) { }

    record ChannelInfo(
            String channelRef,
            int importance,
            SoundKind sound,
            boolean bypassDnd,
            boolean groupBlocked) {
        boolean isMuted() {
            return groupBlocked || importance <= 1;
        }
    }

    record AppNotificationInfo(
            String packageName,
            int uid,
            String appImportance,
            List<ChannelGroupInfo> groups,
            int totalGroups,
            int totalBlockedGroups,
            List<ChannelInfo> channels,
            int totalStandardChannels,
            int mutedStandardChannels,
            int conversationChannelsTotal,
            int conversationChannelsMuted,
            int deletedChannelsCount,
            int skippedIncompleteChannels) { }

    record Report(
            Integer interruptionFilter,
            String zenMode,
            int activeRuleCount,
            List<String> activeRuleOwners,
            Map<String, AppNotificationInfo> watchedApps) { }

    record ParseOutcome(Report report, boolean stoppedAtBoundary) { }

    private record RawChannelRecord(
            int importance,
            SoundKind sound,
            boolean bypassDnd,
            String rawGroupId,
            boolean conversation) { }

    private static final class MutableAppInfo {
        final String packageName;
        final int uid;
        final String appImportance;
        final Map<String, Boolean> rawGroupBlocked = new LinkedHashMap<>();
        final List<RawChannelRecord> rawChannels = new ArrayList<>();
        int deletedChannelsCount;
        int skippedIncompleteChannels;

        MutableAppInfo(String packageName, int uid, String appImportance) {
            this.packageName = packageName;
            this.uid = uid;
            this.appImportance = appImportance;
        }

        AppNotificationInfo freeze() {
            List<ChannelGroupInfo> groups = new ArrayList<>();
            int totalGroups = rawGroupBlocked.size();
            int totalBlockedGroups = 0;
            int grpSeq = 0;
            for (Map.Entry<String, Boolean> g : rawGroupBlocked.entrySet()) {
                grpSeq++;
                boolean blocked = Boolean.TRUE.equals(g.getValue());
                if (blocked) {
                    totalBlockedGroups++;
                }
                if (groups.size() < MAX_CHANNELS_PER_APP) {
                    groups.add(new ChannelGroupInfo("grp#" + grpSeq, blocked));
                }
            }

            List<ChannelInfo> mutedChannels = new ArrayList<>();
            List<ChannelInfo> activeChannels = new ArrayList<>();
            int totalStandard = 0;
            int mutedStandard = 0;
            int convTotal = 0;
            int convMuted = 0;
            int chSeq = 0;

            // Resolve group blocking AFTER all groups for this app have been collected
            // (Android 15 dumps NotificationChannel entries before NotificationChannelGroup entries).
            for (RawChannelRecord raw : rawChannels) {
                boolean groupBlocked = raw.rawGroupId() != null
                        && !"null".equals(raw.rawGroupId())
                        && Boolean.TRUE.equals(rawGroupBlocked.get(raw.rawGroupId()));
                if (raw.conversation()) {
                    convTotal++;
                    if (groupBlocked || raw.importance() <= 1) {
                        convMuted++;
                    }
                    continue;
                }
                chSeq++;
                totalStandard++;
                ChannelInfo info = new ChannelInfo(
                        "ch#" + chSeq,
                        raw.importance(),
                        raw.sound(),
                        raw.bypassDnd(),
                        groupBlocked);
                if (info.isMuted()) {
                    mutedStandard++;
                    mutedChannels.add(info);
                } else {
                    activeChannels.add(info);
                }
            }

            List<ChannelInfo> combined = new ArrayList<>(Math.min(MAX_CHANNELS_PER_APP,
                    mutedChannels.size() + activeChannels.size()));
            for (ChannelInfo ch : mutedChannels) {
                if (combined.size() >= MAX_CHANNELS_PER_APP) break;
                combined.add(ch);
            }
            for (ChannelInfo ch : activeChannels) {
                if (combined.size() >= MAX_CHANNELS_PER_APP) break;
                combined.add(ch);
            }
            return new AppNotificationInfo(
                    packageName,
                    uid,
                    appImportance,
                    Collections.unmodifiableList(groups),
                    totalGroups,
                    totalBlockedGroups,
                    Collections.unmodifiableList(combined),
                    totalStandard,
                    mutedStandard,
                    convTotal,
                    convMuted,
                    deletedChannelsCount,
                    skippedIncompleteChannels);
        }
    }

    private NotificationDumpParser() { }

    static Report parse(Reader reader, int userId, Set<String> watchedPackages) throws IOException {
        ParseOutcome outcome = parseWithBoundary(reader, userId, watchedPackages);
        return outcome == null ? null : outcome.report();
    }

    static ParseOutcome parseWithBoundary(Reader reader, int userId, Set<String> watchedPackages) throws IOException {
        if (reader == null || userId < 0) return null;
        ConnectivityDumpParser.BoundedLineReader lines =
                new ConnectivityDumpParser.BoundedLineReader(reader, MAX_LINE_CHARS);
        Set<String> watched = watchedPackages == null ? Collections.emptySet() : watchedPackages;

        enum Section {
            SKIP,
            PACKAGE_PREFS,
            ZEN_MODE
        }
        Section section = Section.SKIP;
        boolean sawRecognizedContent = false;
        boolean stoppedAtBoundary = false;
        boolean inUnclosedRecord = false;
        int packagePrefsIndent = -1;

        MutableAppInfo currentApp = null;
        Map<String, MutableAppInfo> watchedAppsMut = new LinkedHashMap<>();
        Integer interruptionFilter = null;
        String zenMode = null;
        Set<String> activeRuleOwners = new LinkedHashSet<>();
        int activeRuleCount = 0;

        int lineCount = 0;
        ConnectivityDumpParser.BoundedLineReader.LineResult lineRes;
        while ((lineRes = lines.readLineResult()) != null) {
            lineCount++;
            if (lineCount > MAX_LINES) break;
            String rawLine = lineRes.text();
            if (BoundedDumpProcess.scanErrorLine(rawLine) != null) return null;
            int indent = leadingIndent(rawLine);
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty()) continue;

            // While inside a multi-line NotificationChannel{ / NotificationChannelGroup{ caused by
            // embedded newlines in app-controlled strings, ignore continuation lines until '}' closes it.
            if (inUnclosedRecord) {
                if (!lineRes.truncated() && trimmed.endsWith("}")) {
                    inUnclosedRecord = false;
                }
                continue;
            }

            if (indent == 0 && trimmed.startsWith("Current Notification Manager state:")) {
                sawRecognizedContent = true;
                continue;
            }
            if (indent <= 4 && "PackagePreferences:".equals(trimmed)) {
                section = Section.PACKAGE_PREFS;
                packagePrefsIndent = indent;
                currentApp = null;
                sawRecognizedContent = true;
                continue;
            }
            if (indent <= 4 && "Zen Mode:".equals(trimmed)) {
                section = Section.ZEN_MODE;
                currentApp = null;
                sawRecognizedContent = true;
                continue;
            }
            if (indent <= 4 && "Zen Log:".equals(trimmed)) {
                stoppedAtBoundary = true;
                break;
            }
            if (indent <= 4 && (trimmed.startsWith("Notification List:")
                    || trimmed.startsWith("Snoozed notifications:")
                    || trimmed.startsWith("Notification listeners:")
                    || trimmed.startsWith("NotificationListenerStats:")
                    || trimmed.startsWith("Notification assistant services:")
                    || trimmed.startsWith("Condition providers:"))) {
                section = Section.SKIP;
                currentApp = null;
                continue;
            }

            if (section == Section.PACKAGE_PREFS) {
                if (trimmed.startsWith("AppSettings:")) {
                    currentApp = null;
                    if (lineRes.truncated() || indent <= packagePrefsIndent) continue;
                    Matcher am = APP_SETTINGS_LINE.matcher(trimmed);
                    if (am.matches()) {
                        String pkg = am.group(1);
                        Integer uid = parseIntOrNull(am.group(2));
                        if (uid != null && (uid / 100000) == userId && watched.contains(pkg)) {
                            Matcher impM = APP_IMPORTANCE.matcher(am.group(3));
                            final String imp = impM.find() ? normalizeAppImportance(impM.group(1)) : "DEFAULT";
                            currentApp = watchedAppsMut.computeIfAbsent(
                                    pkg, k -> new MutableAppInfo(pkg, uid, imp));
                        }
                    }
                    continue;
                }
                // Even for unwatched apps, track unclosed channel/group records so embedded newlines
                // inside unwatched app channel names cannot inject fake Zen Mode / AppSettings lines.
                if (trimmed.startsWith("NotificationChannelGroup{")) {
                    if (lineRes.truncated() || !trimmed.endsWith("}")) {
                        if (!lineRes.truncated() && !trimmed.endsWith("}")) {
                            inUnclosedRecord = true;
                        }
                        continue;
                    }
                    if (currentApp == null) continue;
                    String rawId = extractGroup1(CHANNEL_GROUP_ID, trimmed);
                    boolean blocked = "true".equals(extractGroup1(CHANNEL_GROUP_BLOCKED, trimmed));
                    if (rawId != null) {
                        currentApp.rawGroupBlocked.put(rawId, blocked);
                    }
                    continue;
                }

                if (trimmed.startsWith("NotificationChannel{")) {
                    if (lineRes.truncated() || !trimmed.endsWith("}")) {
                        if (currentApp != null) {
                            currentApp.skippedIncompleteChannels++;
                        }
                        if (!lineRes.truncated() && !trimmed.endsWith("}")) {
                            inUnclosedRecord = true;
                        }
                        continue;
                    }
                    if (currentApp == null) continue;
                    if ("true".equals(extractGroup1(CH_DELETED, trimmed))) {
                        currentApp.deletedChannelsCount++;
                        continue;
                    }
                    // Require BOTH mParent= and mConversationId= markers so truncated/partial lines
                    // that clipped mConversationId can never be misclassified as standard channels.
                    boolean hasBothConvMarkers = trimmed.contains("mParent=")
                            && trimmed.contains("mConversationId=");
                    if (!hasBothConvMarkers) {
                        currentApp.skippedIncompleteChannels++;
                        continue;
                    }
                    Integer imp = parseIntOrNull(extractGroup1(CH_IMPORTANCE, trimmed));
                    int importance = imp != null ? imp : 3;
                    String rawGroup = extractGroup1(CH_GROUP, trimmed);
                    boolean isConversation = isNonNullField(extractGroup1(CH_CONVERSATION_ID, trimmed))
                            || isNonNullField(extractGroup1(CH_PARENT, trimmed));
                    boolean bypassDnd = "true".equals(extractGroup1(CH_BYPASS_DND, trimmed));
                    SoundKind sound = classifySound(extractGroup1(CH_SOUND, trimmed));
                    currentApp.rawChannels.add(new RawChannelRecord(
                            importance, sound, bypassDnd, rawGroup, isConversation));
                }
            } else if (section == Section.ZEN_MODE) {
                Matcher zm = ZEN_MODE_LINE.matcher(trimmed);
                if (zm.matches()) {
                    String candidate = zm.group(1);
                    if (ALLOWED_ZEN_MODES.contains(candidate)) {
                        zenMode = candidate;
                    }
                    continue;
                }
                Matcher im = INTERRUPTION_FILTER_LINE.matcher(trimmed);
                if (im.matches()) {
                    Integer parsedFilter = parseIntOrNull(im.group(1));
                    if (parsedFilter != null && parsedFilter >= 0 && parsedFilter <= 4) {
                        interruptionFilter = parsedFilter;
                    }
                    continue;
                }
                if (trimmed.contains("ZenRule[") && trimmed.contains("STATE_TRUE")) {
                    Matcher rm = ZEN_ACTIVE_RULE_ENABLED.matcher(trimmed);
                    boolean matchedAny = false;
                    while (rm.find()) {
                        matchedAny = true;
                        activeRuleCount++;
                        String owner = rm.group(1);
                        if (watched.contains(owner) || ALLOWED_SYSTEM_ZEN_OWNERS.contains(owner)) {
                            activeRuleOwners.add(owner);
                        }
                    }
                    if (!matchedAny) {
                        Matcher fallback = ZEN_ACTIVE_RULE.matcher(trimmed);
                        while (fallback.find()) {
                            activeRuleCount++;
                            String owner = fallback.group(1);
                            if (watched.contains(owner) || ALLOWED_SYSTEM_ZEN_OWNERS.contains(owner)) {
                                activeRuleOwners.add(owner);
                            }
                        }
                    }
                }
            }
        }

        if (!sawRecognizedContent) return null;

        Map<String, AppNotificationInfo> apps = new LinkedHashMap<>();
        for (Map.Entry<String, MutableAppInfo> entry : watchedAppsMut.entrySet()) {
            apps.put(entry.getKey(), entry.getValue().freeze());
        }

        return new ParseOutcome(
                new Report(
                        interruptionFilter,
                        zenMode,
                        activeRuleCount,
                        Collections.unmodifiableList(new ArrayList<>(activeRuleOwners)),
                        Collections.unmodifiableMap(apps)),
                stoppedAtBoundary);
    }

    private static String normalizeAppImportance(String raw) {
        if (raw == null) return "UNKNOWN";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return ALLOWED_APP_IMPORTANCES.contains(upper) ? upper : "UNKNOWN";
    }

    private static int leadingIndent(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        return i;
    }

    private static boolean isNonNullField(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.startsWith("'") && s.endsWith("'") && s.length() >= 2) {
            s = s.substring(1, s.length() - 1).trim();
        }
        return !s.isEmpty() && !"null".equalsIgnoreCase(s);
    }

    private static SoundKind classifySound(String rawSound) {
        if (rawSound == null) return SoundKind.UNKNOWN;
        String s = rawSound.trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return SoundKind.SILENT;
        if (s.startsWith("content://settings/system/")) return SoundKind.SYSTEM_DEFAULT;
        if (s.startsWith("android.resource://")) return SoundKind.APP_RESOURCE;
        return SoundKind.CUSTOM_URI;
    }

    private static String extractGroup1(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : null;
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

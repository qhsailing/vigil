package com.vigil.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.util.Collections;
import org.junit.Test;

public class NotificationDumpParserTest {

    @Test
    public void emitsOpaqueRefsOnlyDropsNamesAndIdsAndStopsAtZenLog() throws IOException {
        StringBuilder dump = new StringBuilder();
        dump.append("Current Notification Manager state:\n")
                .append("  Notification List:\n")
                .append("    NotificationRecord(0x1: pkg=com.google.android.gm user=UserHandle{0})\n")
                .append("      tickerText=\"验证码 884210\"\n")
                .append("      android.title=String (银行通知)\n")
                .append("PackagePreferences:\n")
                .append("      AppSettings: com.secret.dating (10999) importance=DEFAULT\n")
                .append("        NotificationChannel{mId='secret_ch', mName=Matches, mImportance=4, mDeleted=false, mParent=null, mConversationId=null}\n")
                .append("      AppSettings: com.google.android.gm (10183) importance=DEFAULT userSet=false\n")
                .append("        NotificationChannelGroup{mId='^ncg_~_alice@gmail.com', mName=alice@gmail.com, mBlocked=false}\n")
                .append("        NotificationChannel{mId='^nc_~_alice@gmail.com_~_^i', mName=Mail, mImportance=3, mBypassDnd=false, mSound=content://settings/system/notification_sound, mDeleted=false, mGroup='^ncg_~_alice@gmail.com', mParent=null, mConversationId=null}\n")
                .append("        NotificationChannel{mId='conv_1', mName=张三私聊, mImportance=4, mBypassDnd=false, mSound=null, mDeleted=false, mGroup='null', mParent='messages', mConversationId='wxid_123'}\n")
                .append("        NotificationChannel{mId='deleted_ch', mName=Old, mImportance=0, mDeleted=true, mParent=null, mConversationId=null}\n");
        for (int i = 0; i < 26; i++) {
            dump.append("        NotificationChannel{mId='active_").append(i)
                    .append("', mName=Active").append(i)
                    .append(", mImportance=3, mBypassDnd=false, mSound=content://settings/system/notification_sound, mDeleted=false, mGroup='null', mParent=null, mConversationId=null}\n");
        }
        dump.append("        NotificationChannel{mId='muted_last', mName=MutedOne, mImportance=0, mBypassDnd=false, mSound=null, mDeleted=false, mGroup='null', mParent=null, mConversationId=null}\n")
                .append("  Zen Mode:\n")
                .append("    mInterruptionFilter=2\n")
                .append("    mZenMode=ZEN_MODE_IMPORTANT_INTERRUPTIONS\n")
                .append("    automaticRules={id=ZenRule[id=sleep,enabled=TRUE,state=STATE_TRUE,pkg=com.google.android.apps.wellbeing]}\n")
                .append("  Zen Log:\n")
                .append("    Interception Events: should never be read\n");

        NotificationDumpParser.ParseOutcome outcome = NotificationDumpParser.parseWithBoundary(
                new StringReader(dump.toString()), 0, Collections.singleton("com.google.android.gm"));
        assertNotNull(outcome);
        assertTrue(outcome.stoppedAtBoundary());
        NotificationDumpParser.Report r = outcome.report();
        assertEquals(Integer.valueOf(2), r.interruptionFilter());
        assertEquals("ZEN_MODE_IMPORTANT_INTERRUPTIONS", r.zenMode());
        assertEquals(1, r.activeRuleCount());
        assertEquals(1, r.watchedApps().size());
        assertFalse(r.watchedApps().containsKey("com.secret.dating"));

        NotificationDumpParser.AppNotificationInfo gm = r.watchedApps().get("com.google.android.gm");
        assertNotNull(gm);
        assertEquals(1, gm.groups().size());
        assertEquals("grp#1", gm.groups().get(0).groupRef());
        assertFalse(gm.groups().get(0).blocked());
        assertEquals(28, gm.totalStandardChannels());
        assertEquals(1, gm.mutedStandardChannels());
        assertEquals(1, gm.conversationChannelsTotal());
        assertEquals(0, gm.conversationChannelsMuted());
        assertEquals(1, gm.deletedChannelsCount());
        assertEquals(0, gm.skippedIncompleteChannels());
        assertEquals(NotificationDumpParser.MAX_CHANNELS_PER_APP, gm.channels().size());
        assertEquals("Muted channel must be prioritized first when capped",
                0, gm.channels().get(0).importance());
        assertEquals("ch#28", gm.channels().get(0).channelRef());

        // Zero raw channel IDs, channel names, group IDs, or notification content may exist in the report.
        String serialized = r.toString();
        assertFalse(serialized.contains("884210"));
        assertFalse(serialized.contains("银行通知"));
        assertFalse(serialized.contains("张三私聊"));
        assertFalse(serialized.contains("wxid_123"));
        assertFalse(serialized.contains("alice@gmail.com"));
        assertFalse(serialized.contains("com.secret.dating"));
        assertFalse(serialized.contains("muted_last"));
        assertFalse(serialized.contains("MutedOne"));
        assertFalse(serialized.contains("active_0"));
        assertFalse(serialized.contains("Active0"));
        assertFalse(serialized.contains("^nc_"));
        assertFalse(serialized.contains("^ncg_"));
    }

    @Test
    public void resolvesAndroid15ChannelsBeforeGroupsAndSkipsTruncatedChannelLines() throws IOException {
        StringBuilder oversizedLine = new StringBuilder();
        oversizedLine.append("        NotificationChannel{mId='conv_huge', mName=SecretPerson, mImportance=4, mDescription='");
        for (int i = 0; i < NotificationDumpParser.MAX_LINE_CHARS + 200; i++) {
            oversizedLine.append('x');
        }
        oversizedLine.append("', mDeleted=false, mParent='chats', mConversationId='dm_secret'}\n");

        String dump = "Current Notification Manager state:\n"
                + "PackagePreferences:\n"
                + "      AppSettings: org.telegram.messenger (10294) importance=DEFAULT\n"
                // Android 15 dumps channels BEFORE channel groups.
                + "        NotificationChannel{mId='grp_ch', mName=GroupUpdates, mImportance=4, mBypassDnd=false, mSound=content://settings/system/notification_sound, mDeleted=false, mGroup='acct_group_25', mParent=null, mConversationId=null}\n"
                + "        NotificationChannel{mId='conv_in_blocked_grp', mName=Alice, mImportance=4, mBypassDnd=false, mSound=null, mDeleted=false, mGroup='acct_group_25', mParent='chats', mConversationId='uid_42'}\n"
                // Missing mConversationId even when mParent=null is present must be treated as incomplete!
                + "        NotificationChannel{mId='clipped_before_conv', mName=DM, mImportance=4, mDeleted=false, mParent=null}\n"
                + oversizedLine
                + "        NotificationChannel{mId='incomplete_no_tail', mName=Weird, mImportance=3, mDeleted=false}\n"
                // Embedded newline in channel name trying to spoof Zen Mode and leak arbitrary text:
                + "        NotificationChannel{mId='evil', mName=Hello\n"
                + "  Zen Mode:\n"
                + "    mZenMode=SECRET_LEAK_MODE\n"
                + "    mInterruptionFilter=99\n"
                + "        , mImportance=3, mDeleted=false, mParent=null, mConversationId=null}\n";

        StringBuilder fullDump = new StringBuilder(dump);
        for (int g = 1; g <= 24; g++) {
            fullDump.append("        NotificationChannelGroup{mId='acct_group_").append(g)
                    .append("', mName=Grp").append(g).append(", mBlocked=false}\n");
        }
        // 25th group (past MAX_CHANNELS_PER_APP=24 display cap) is blocked!
        fullDump.append("        NotificationChannelGroup{mId='acct_group_25', mName=Work, mBlocked=true}\n")
                .append("      AppSettings: com.google.android.gm (10183) importance=CRAFTED_LEAK\n")
                .append("  Zen Mode:\n")
                .append("    mZenMode=ZEN_MODE_OFF\n")
                .append("    automaticRules={id=ZenRule[id=custom,enabled=TRUE,state=STATE_TRUE,pkg=com.secret.unwatched]}\n")
                .append("  Zen Log:\n");

        java.util.Set<String> watched = new java.util.HashSet<>(
                java.util.Arrays.asList("org.telegram.messenger", "com.google.android.gm"));
        NotificationDumpParser.ParseOutcome outcome = NotificationDumpParser.parseWithBoundary(
                new StringReader(fullDump.toString()), 0, watched);
        assertNotNull(outcome);
        assertEquals("ZEN_MODE_OFF", outcome.report().zenMode());
        assertEquals("Unwatched ZenRule owner must not leak",
                0, outcome.report().activeRuleOwners().size());

        NotificationDumpParser.AppNotificationInfo gm = outcome.report().watchedApps().get("com.google.android.gm");
        assertNotNull(gm);
        assertEquals("Arbitrary appImportance must normalize to UNKNOWN", "UNKNOWN", gm.appImportance());

        NotificationDumpParser.AppNotificationInfo tg = outcome.report().watchedApps().get("org.telegram.messenger");
        assertNotNull(tg);
        assertEquals(25, tg.totalGroups());
        assertEquals("25th blocked group beyond 24-item display cap must still count in totalBlockedGroups",
                1, tg.totalBlockedGroups());
        assertEquals(NotificationDumpParser.MAX_CHANNELS_PER_APP, tg.groups().size());
        assertEquals(1, tg.totalStandardChannels());
        assertEquals(1, tg.mutedStandardChannels());
        assertTrue("Channel belonging to 25th blocked group must be marked groupBlocked",
                tg.channels().get(0).groupBlocked());
        assertTrue(tg.channels().get(0).isMuted());
        assertEquals(1, tg.conversationChannelsTotal());
        assertEquals("Conversation channel in blocked group must count as muted", 1, tg.conversationChannelsMuted());
        assertEquals("Clipped mConversationId, >8KB line, missing-marker line, and multi-line record must all be skipped",
                4, tg.skippedIncompleteChannels());
        String serialized = outcome.report().toString();
        assertFalse(serialized.contains("SecretPerson"));
        assertFalse(serialized.contains("acct_group_25"));
        assertFalse(serialized.contains("SECRET_LEAK_MODE"));
        assertFalse(serialized.contains("CRAFTED_LEAK"));
        assertFalse(serialized.contains("com.secret.unwatched"));
    }
}

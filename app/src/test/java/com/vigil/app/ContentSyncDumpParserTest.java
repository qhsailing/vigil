package com.vigil.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.util.Collections;
import org.junit.Test;

public class ContentSyncDumpParserTest {

    @Test
    public void mapsAccountNamesToOpaqueIdsFiltersWatchedAuthoritiesAndStopsAtObserverTree() throws IOException {
        String dump = "Data connected: true\n"
                + "Battery saver: false\n"
                + "Background network restriction:  disabled\n"
                + "Auto sync: u0=true \n"
                + "Storage low: false\n"
                + "Clock valid: false\n"
                + "Active Syncs: 0\n"
                + "Pending Syncs: 1\n"
                + "Sync Status\n"
                + "Account alice.secret@gmail.com u0 com.google\n"
                + "=======================================================================\n"
                + "Authority  Syncable  Enabled  Stats  Loc  Poll  Per  Feed  User  Othr  Tot  Fail  Can  Time  Last Sync  Backoff\n"
                + "-----------------------------------------------------------------------\n"
                + "gmail-ls   1         false    Total  0    0     0    10    2     0     12   2     0    5s    2026-12-12 14:20  backoff=none\n"
                + "com.secret.unwatched.auth 1 true Total 0 0 0 1 0 0 1 0 0 1s 2026-12-12 14:00\n"
                + "Account bob.work@gmail.com u11 com.google (locked)\n"
                + "=======================================================================\n"
                + "gmail-ls   1         false    Total  0    0     0    99    0     0     99   9     0    9s    2026-12-12 14:50\n"
                + "Account malformed header without user\n"
                + "=======================================================================\n"
                + "gmail-ls   1         false    Total  0    0     0    88    0     0     88   8     0    8s    2026-12-12 14:55\n"
                + "Account Alice Real Name u0 com.google (locked)\n"
                + "=======================================================================\n"
                + "gmail-ls   1         true     Total  0    0     0    5     0     0     5    0     0    2s    2026-12-12 15:00\n"
                + "                              Today  0    0     0    2     0     0     2    1     0    1s    D: 60s\n"
                + "                              Week   0    0     0    5     0     0     5    1     0    2s    B: +5m0s\n"
                + "Sync adapters for UserInfo{0:张三真名:4c13}:\n"
                + "  ServiceInfo: SyncAdapterType {name=gmail-ls, type=com.google, userVisible=true, packageName=com.google.android.gm}, uid 10183\n"
                + "  ServiceInfo: SyncAdapterType {name=com.secret.unwatched.auth, type=com.google, userVisible=true, packageName=com.secret.unwatched}, uid 10999\n"
                + "Observer tree:\n"
                + "  secret observer line\n";

        ContentSyncDumpParser.ParseOutcome outcome = ContentSyncDumpParser.parseWithBoundary(
                new StringReader(dump), 0, Collections.singleton("com.google.android.gm"));
        assertNotNull(outcome);
        assertTrue(outcome.stoppedAtBoundary());
        ContentSyncDumpParser.Report r = outcome.report();
        assertEquals(Boolean.FALSE, r.clockValid());
        assertEquals(Boolean.TRUE, r.userAutoSync());
        assertEquals("Only u0 accounts (including locked u0) should count; u11 & malformed must not bleed",
                2, r.googleAccountCount());
        assertEquals(2, r.watchedAuthorities().size());

        ContentSyncDumpParser.SyncAuthorityRow first = r.watchedAuthorities().get(0);
        assertEquals("acct#1", first.accountRef());
        assertEquals("gmail-ls", first.authority());
        assertEquals("com.google.android.gm", first.packageName());
        assertEquals(Boolean.FALSE, first.enabled());
        assertEquals(Integer.valueOf(12), first.totalCount());
        assertEquals(Integer.valueOf(2), first.failCount());
        assertEquals("2026-12-12 14:20", first.lastSync());
        assertEquals("Explicit backoff=none must normalize to none", "none", first.backoff());

        ContentSyncDumpParser.SyncAuthorityRow second = r.watchedAuthorities().get(1);
        assertEquals("acct#2", second.accountRef());
        assertEquals(Boolean.TRUE, second.enabled());
        assertEquals("AOSP continuation D: and B: rows must merge onto owning authority",
                "D:60s,B:+5m0s", second.backoff());

        String text = r.toString();
        assertFalse(text.contains("alice.secret@gmail.com"));
        assertFalse(text.contains("bob.work@gmail.com"));
        assertFalse(text.contains("Alice Real Name"));
        assertFalse(text.contains("张三真名"));
        assertFalse(text.contains("com.secret.unwatched"));
    }
}

package com.vigil.app;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class GmsGuardAdbHelperTest {

    private static final class RecordingStore implements GmsGuardAdbHelper.WhitelistStore {
        private final List<String> reads;
        private int readIndex;
        final List<String> writes = new ArrayList<>();
        final List<Integer> readUsers = new ArrayList<>();
        final List<Integer> writeUsers = new ArrayList<>();
        private RuntimeException failOnReadNumber;
        private int failTargetRead = -1;

        RecordingStore(String... reads) {
            this.reads = new ArrayList<>(Arrays.asList(reads));
        }

        RecordingStore failRead(int oneBasedReadIndex, RuntimeException error) {
            this.failTargetRead = oneBasedReadIndex;
            this.failOnReadNumber = error;
            return this;
        }

        @Override public String readRaw(int userId) {
            readUsers.add(userId);
            int current = ++readIndex;
            if (current == failTargetRead) {
                throw failOnReadNumber;
            }
            if (current - 1 >= reads.size()) {
                throw new AssertionError("Unexpected extra read #" + current);
            }
            return reads.get(current - 1);
        }

        @Override public void writeRaw(int userId, String value) {
            writeUsers.add(userId);
            writes.add(value);
        }
    }

    @Test public void helperClassConstantMatchesActualClassName() {
        assertEquals(GmsGuardAdbHelper.class.getName(), GmsGuardAdbHelper.HELPER_CLASS);
    }

    @Test public void rejectsNonPrivilegedUidsBeforeInvokingRunner() {
        AtomicInteger calls = new AtomicInteger();
        for (int uid : new int[]{-1, 1000, 10234, 99910234}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int code = GmsGuardAdbHelper.execute(
                    uid,
                    new String[]{"0"},
                    userId -> {
                        calls.incrementAndGet();
                        return GmsFreezeGuard.HELPER_RESULT_APPLIED;
                    },
                    new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));
            assertEquals("UID " + uid + " must be rejected", 1, code);
            assertEquals("", out.toString(StandardCharsets.UTF_8));
            assertTrue(err.toString(StandardCharsets.UTF_8).contains("VIGIL_GMS_GUARD_ERROR"));
        }
        assertEquals(0, calls.get());
    }

    @Test public void acceptsShellAndRootUidsAndValidatesArgumentsStrictly() {
        for (int uid : new int[]{0, GmsGuardAdbHelper.SHELL_UID}) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int code = GmsGuardAdbHelper.execute(
                    uid,
                    new String[]{"999"},
                    userId -> {
                        assertEquals(999, userId);
                        return GmsFreezeGuard.HELPER_RESULT_APPLIED;
                    },
                    new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));
            assertEquals(0, code);
            assertTrue(out.toString(StandardCharsets.UTF_8).startsWith(GmsGuardAdbHelper.SUCCESS_PREFIX));
            assertEquals("", err.toString(StandardCharsets.UTF_8));
        }
        String[][] badArgs = new String[][]{
                null,
                new String[]{},
                new String[]{"0", "1"},
                new String[]{null},
                new String[]{""},
                new String[]{"-1"},
                new String[]{"+0"},
                new String[]{" 0"},
                new String[]{"0 "},
                new String[]{"abc"},
                new String[]{"21475"},
                new String[]{"999999"}
        };
        for (String[] args : badArgs) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int code = GmsGuardAdbHelper.execute(
                    GmsGuardAdbHelper.SHELL_UID,
                    args,
                    userId -> {
                        fail("Invalid args must not reach runner");
                        return -1;
                    },
                    new PrintStream(out, true, StandardCharsets.UTF_8),
                    new PrintStream(err, true, StandardCharsets.UTF_8));
            assertEquals(1, code);
            assertEquals("", out.toString(StandardCharsets.UTF_8));
            assertTrue(err.toString(StandardCharsets.UTF_8).contains("VIGIL_GMS_GUARD_ERROR"));
        }
    }

    @Test public void preservesVerbatimNonStandardEntriesAndOrderWhenAppending() {
        String initial = "android,com.acme.one:0,@keep,com.acme.two";
        String expected = initial + "," + SystemPushPolicy.GMS_PACKAGE;
        RecordingStore store = new RecordingStore(initial, initial, expected);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = GmsGuardAdbHelper.execute(
                GmsGuardAdbHelper.SHELL_UID,
                new String[]{"0"},
                userId -> GmsGuardAdbHelper.ensureUnrestricted(userId, store),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertEquals(0, code);
        assertEquals(List.of(expected), store.writes);
        assertEquals(List.of(0, 0, 0), store.readUsers);
        assertEquals(List.of(0), store.writeUsers);
        assertTrue(out.toString(StandardCharsets.UTF_8).contains(GmsGuardAdbHelper.SUCCESS_PREFIX));
        assertEquals("", err.toString(StandardCharsets.UTF_8));
    }

    @Test public void preservesSpacedSeparatorsTrailingCommaAndHandlesEmptyExistingKey() {
        String spaced = "com.acme.one, com.acme.two, ";
        String expectedSpaced = "com.acme.one, com.acme.two, " + SystemPushPolicy.GMS_PACKAGE + ",";
        RecordingStore spacedStore = new RecordingStore(spaced, spaced, expectedSpaced);
        assertEquals(GmsFreezeGuard.HELPER_RESULT_APPLIED,
                GmsGuardAdbHelper.ensureUnrestricted(0, spacedStore));
        assertEquals(List.of(expectedSpaced), spacedStore.writes);

        RecordingStore emptyStore = new RecordingStore("", "", SystemPushPolicy.GMS_PACKAGE);
        assertEquals(GmsFreezeGuard.HELPER_RESULT_APPLIED,
                GmsGuardAdbHelper.ensureUnrestricted(10, emptyStore));
        assertEquals(List.of(SystemPushPolicy.GMS_PACKAGE), emptyStore.writes);
    }

    @Test public void alreadyListedIsZeroWriteNoOpPreservingOriginalPosition() {
        String existing = "android," + SystemPushPolicy.GMS_PACKAGE + ",com.acme.one:0,@keep";
        RecordingStore store = new RecordingStore(existing);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = GmsGuardAdbHelper.execute(
                GmsGuardAdbHelper.SHELL_UID,
                new String[]{"0"},
                userId -> GmsGuardAdbHelper.ensureUnrestricted(userId, store),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertEquals(0, code);
        assertTrue("Already-listed entry must not trigger any write", store.writes.isEmpty());
        assertEquals(1, store.readUsers.size());
        assertTrue(out.toString(StandardCharsets.UTF_8).contains(GmsGuardAdbHelper.SUCCESS_PREFIX));
        assertEquals("", err.toString(StandardCharsets.UTF_8));
    }

    @Test public void abortsWithoutWritingOnMissingKeyReadFailureConcurrentChangeOrInvalidPayload() {
        // 1. Key absent (null)
        RecordingStore missingStore = new RecordingStore((String) null);
        assertFailsWithoutWrite(missingStore);

        // 2. First read fails
        RecordingStore firstReadFail = new RecordingStore().failRead(1, new IllegalStateException("READ_FAILED"));
        assertFailsWithoutWrite(firstReadFail);

        // 3. Second read (pre-write re-read) returns null
        RecordingStore secondReadNull = new RecordingStore("com.acme.one", null);
        assertFailsWithoutWrite(secondReadNull);

        // 4. Second read (pre-write re-read) fails
        RecordingStore secondReadFail = new RecordingStore("com.acme.one")
                .failRead(2, new IllegalStateException("READ_FAILED"));
        assertFailsWithoutWrite(secondReadFail);

        // 5. Concurrent modification between reads
        RecordingStore concurrentChange = new RecordingStore("com.acme.one", "com.acme.one,com.acme.two");
        assertFailsWithoutWrite(concurrentChange);

        // 6. Control characters in stored value
        RecordingStore controlChars = new RecordingStore("com.acme.one\r\ncom.acme.two");
        assertFailsWithoutWrite(controlChars);

        // 7. Oversized payload (>32KB)
        StringBuilder oversized = new StringBuilder();
        while (oversized.length() <= PackageList.MAX_LIST_BYTES) {
            if (oversized.length() > 0) oversized.append(',');
            oversized.append("com.acme.pkg");
        }
        RecordingStore oversizedStore = new RecordingStore(oversized.toString());
        assertFailsWithoutWrite(oversizedStore);
    }

    @Test public void failsWhenPostWriteVerificationDetectsLostEntriesOrMissingGms() {
        // GMS missing after write
        RecordingStore missingGms = new RecordingStore("com.acme.one", "com.acme.one", "com.acme.one");
        assertFailsWithError(missingGms);

        // Existing entry dropped after write
        RecordingStore droppedEntry = new RecordingStore(
                "android,com.acme.one:0",
                "android,com.acme.one:0",
                SystemPushPolicy.GMS_PACKAGE);
        assertFailsWithError(droppedEntry);
    }

    @Test public void documentsBestEffortNonAtomicWindowStrictlyBetweenRereadAndPut() {
        // Pre-write re-read catches concurrent edits occurring before writeRaw(), aborting with zero writes.
        RecordingStore beforePutRace = new RecordingStore("com.acme.one", "com.acme.one,com.acme.added");
        assertFailsWithoutWrite(beforePutRace);

        // Because Android Settings.System exposes no atomic CAS append API, a concurrent edit
        // occurring strictly after the pre-write re-read and before settings put is overwritten
        // by put(); post-write verification can only confirm initial entries and GMS remain present.
        String initial = "com.acme.one";
        String written = initial + "," + SystemPushPolicy.GMS_PACKAGE;
        final String[] backingStore = {initial};
        final int[] reads = {0};
        GmsGuardAdbHelper.WhitelistStore nonAtomicStore = new GmsGuardAdbHelper.WhitelistStore() {
            @Override public String readRaw(int userId) {
                int n = ++reads[0];
                String value = backingStore[0];
                if (n == 2) {
                    // Simulate PowerKeeper adding another app strictly between re-read #2 and put().
                    backingStore[0] = "com.acme.one,com.acme.concurrent";
                }
                return value;
            }

            @Override public void writeRaw(int userId, String value) {
                backingStore[0] = value;
            }
        };
        assertEquals(GmsFreezeGuard.HELPER_RESULT_APPLIED,
                GmsGuardAdbHelper.ensureUnrestricted(0, nonAtomicStore));
        assertEquals(written, backingStore[0]);
    }

    private static void assertFailsWithoutWrite(RecordingStore store) {
        assertFailsWithError(store);
        assertTrue("Must not write when pre-write checks fail", store.writes.isEmpty());
    }

    private static void assertFailsWithError(RecordingStore store) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = GmsGuardAdbHelper.execute(
                GmsGuardAdbHelper.SHELL_UID,
                new String[]{"0"},
                userId -> GmsGuardAdbHelper.ensureUnrestricted(userId, store),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        assertEquals(1, code);
        assertEquals("", out.toString(StandardCharsets.UTF_8));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("VIGIL_GMS_GUARD_ERROR"));
    }
}

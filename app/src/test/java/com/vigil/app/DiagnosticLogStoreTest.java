package com.vigil.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class DiagnosticLogStoreTest {
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    @After
    public void tearDown() {
        DiagnosticLogStore.beforeCommitHookForTest = null;
        DiagnosticLogStore.clearShareGraceForTest();
    }

    @Test
    public void atomicLeaseHandoffAndShareGraceProtectActiveFilesUntilExpiry() throws IOException {
        File dir = tempFolder.newFolder("logs");
        long t0 = Instant.parse("2026-12-12T10:00:00Z").toEpochMilli();

        File strayTmp = new File(dir, "vigil-diagnostic-log-20261212-090000-abcdef.txt.tmp");
        assertTrue(strayTmp.createNewFile());
        File expired = new File(dir, "vigil-diagnostic-log-20261212-080000-111111.txt");
        assertTrue(expired.createNewFile());
        assertTrue(expired.setLastModified(t0 - DiagnosticLogStore.STALE_LOG_MAX_AGE_MS - 10_000L));
        File futureRollback = new File(dir, "vigil-diagnostic-log-20261212-120000-222222.txt");
        assertTrue(futureRollback.createNewFile());
        assertTrue(futureRollback.setLastModified(t0 + DiagnosticLogStore.CLOCK_ROLLBACK_TOLERANCE_MS + 10_000L));
        File unexpected = new File(dir, "random.txt");
        assertTrue(unexpected.createNewFile());

        // Atomic lease handoff: f1 is born leased with zero unprotected gap.
        File f1 = DiagnosticLogStore.writeLogToDirWithLease(dir, "log-1", t0, ZoneOffset.UTC, null);
        assertNotNull(f1);
        try {
            File f2 = DiagnosticLogStore.writeLogToDir(dir, "log-2", t0 + 1_000L, ZoneOffset.UTC);
            File f3 = DiagnosticLogStore.writeLogToDir(dir, "log-3", t0 + 2_000L, ZoneOffset.UTC);
            File f4 = DiagnosticLogStore.writeLogToDir(dir, "log-4", t0 + 3_000L, ZoneOffset.UTC);
            File f4SameSecond = DiagnosticLogStore.writeLogToDir(dir, "log-4b", t0 + 3_000L, ZoneOffset.UTC);

            assertTrue(DiagnosticLogStore.VALID_LOG_FILENAME.matcher(f1.getName()).matches());
            assertTrue(DiagnosticLogStore.VALID_LOG_FILENAME.matcher(f4.getName()).matches());
            assertTrue(DiagnosticLogStore.VALID_LOG_FILENAME.matcher(f4SameSecond.getName()).matches());
            assertNotEquals("Same-second writes must never reuse filename", f4.getName(), f4SameSecond.getName());
            assertEquals("log-4b", new String(Files.readAllBytes(f4SameSecond.toPath()), StandardCharsets.UTF_8));

            assertFalse("Temp file must be deleted", strayTmp.exists());
            assertFalse("Expired log file must be deleted", expired.exists());
            assertFalse("Future-skewed file must be deleted", futureRollback.exists());
            assertFalse("Unexpected filename must be deleted", unexpected.exists());

            // Leased oldest file f1 survives overflow pruning while unleased f2 is pruned.
            assertTrue("Atomically leased file must not be pruned by overflow cleanup", f1.exists());
            assertFalse("Unleased older file f2 should be pruned once >3 retained", f2.exists());
            assertTrue(f3.exists());
            assertTrue(f4.exists());
            assertTrue(f4SameSecond.exists());

            // Mark f1 as shared, then release UI display lease (simulating host destroy after share).
            DiagnosticLogStore.markShared(f1, t0 + 4_000L);
        } finally {
            DiagnosticLogStore.releaseLease(f1);
        }

        // Within share grace window, cleanup must still preserve f1 for external share receiver.
        DiagnosticLogStore.cleanupStaleLogs(dir, t0 + 60_000L);
        assertTrue("Shared file must remain readable during bounded share grace period", f1.exists());

        // After share grace expires, cleanup prunes oldest f1 back to MAX_RETAINED_LOG_FILES.
        DiagnosticLogStore.cleanupStaleLogs(dir, t0 + 4_000L + DiagnosticLogStore.SHARE_GRACE_MS + 1_000L);
        List<File> remaining = DiagnosticLogStore.listLogFilesForTest(dir);
        assertEquals("At most MAX_RETAINED_LOG_FILES should remain after share grace expiry",
                DiagnosticLogStore.MAX_RETAINED_LOG_FILES, remaining.size());
        assertFalse("Oldest file must be pruned after share grace expires", f1.exists());
    }

    @Test
    public void cancelBeforeAndAfterCommitLeavesZeroArtifactsAndConcurrentWritesStayUnique() throws Exception {
        File dir = tempFolder.newFolder("logs-cancel-and-concurrent");
        long t0 = Instant.parse("2026-12-12T10:00:00Z").toEpochMilli();

        // 1. Cancel before write starts.
        BoundedDumpProcess.CancelSignal cancelledBefore = new BoundedDumpProcess.CancelSignal();
        cancelledBefore.cancel();
        assertNull(DiagnosticLogStore.writeLogToDirWithLease(dir, "pre-cancel", t0, ZoneOffset.UTC, cancelledBefore));
        assertTrue(DiagnosticLogStore.listLogFilesForTest(dir).isEmpty());

        // 2. Cancel deterministically AFTER temp file is written and RIGHT BEFORE renameTo commit.
        BoundedDumpProcess.CancelSignal cancelAtCommit = new BoundedDumpProcess.CancelSignal();
        DiagnosticLogStore.beforeCommitHookForTest = cancelAtCommit::cancel;
        try {
            File out = DiagnosticLogStore.writeLogToDirWithLease(dir, "mid-cancel", t0, ZoneOffset.UTC, cancelAtCommit);
            assertNull("Cancel right before renameTo must abort commit", out);
            assertTrue("Zero .txt or .tmp artifacts may remain after pre-rename cancel",
                    DiagnosticLogStore.listLogFilesForTest(dir).isEmpty());
        } finally {
            DiagnosticLogStore.beforeCommitHookForTest = null;
        }

        // 3. Cancel AFTER commit before UI presentation: releaseLeaseAndDelete immediately removes the .txt.
        File abandoned = DiagnosticLogStore.writeLogToDirWithLease(dir, "post-commit-cancel", t0, ZoneOffset.UTC, null);
        assertNotNull(abandoned);
        assertTrue(abandoned.exists());
        DiagnosticLogStore.releaseLeaseAndDelete(abandoned);
        assertFalse("Abandoned unshown log file must be deleted immediately", abandoned.exists());
        assertTrue(DiagnosticLogStore.listLogFilesForTest(dir).isEmpty());

        // 4. Concurrent writes allocate unique names cleanly under STORE_LOCK.
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<File>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                final int idx = i;
                tasks.add(() -> DiagnosticLogStore.writeLogToDir(dir, "concurrent-" + idx, t0, ZoneOffset.UTC));
            }
            List<Future<File>> futures = pool.invokeAll(tasks);
            Set<String> names = new HashSet<>();
            for (Future<File> f : futures) {
                File out = f.get();
                assertNotNull(out);
                assertTrue(DiagnosticLogStore.VALID_LOG_FILENAME.matcher(out.getName()).matches());
                assertTrue("Each concurrent write must allocate a unique filename", names.add(out.getName()));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void downloadFilenameUsesRequestedZoneAndMatchesPattern() {
        long t0 = Instant.parse("2026-12-12T14:15:30Z").toEpochMilli();
        String utcName = DiagnosticLogStore.buildDownloadFilename(t0, ZoneOffset.UTC);
        assertEquals("vigil-log-20261212-141530.txt", utcName);
        assertTrue(DiagnosticLogStore.VALID_DOWNLOAD_FILENAME.matcher(utcName).matches());

        String plus8Name = DiagnosticLogStore.buildDownloadFilename(t0, ZoneOffset.ofHours(8));
        assertEquals("vigil-log-20261212-221530.txt", plus8Name);
        assertTrue(DiagnosticLogStore.VALID_DOWNLOAD_FILENAME.matcher(plus8Name).matches());

        String defaultZoneName = DiagnosticLogStore.buildDownloadFilename(t0, null);
        assertTrue(DiagnosticLogStore.VALID_DOWNLOAD_FILENAME.matcher(defaultZoneName).matches());
    }
}

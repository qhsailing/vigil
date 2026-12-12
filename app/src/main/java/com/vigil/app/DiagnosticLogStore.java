package com.vigil.app;

import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.system.ErrnoException;
import android.system.OsConstants;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Concurrency-safe, atomic cache storage and FileProvider share helper for exported diagnostic logs.
 * Uses unique never-reused filenames, a single publish/cleanup lock, atomic lease handoff on commit,
 * immediate deletion of cancelled/unshown artifacts, bounded retention grace windows for dispatched
 * share URIs, and canonical path validation prior to URI generation.
 */
final class DiagnosticLogStore {
    static final String LOGS_SUBDIR = "logs";
    static final long STALE_LOG_MAX_AGE_MS = 3_600_000L;
    static final long CLOCK_ROLLBACK_TOLERANCE_MS = 60_000L;
    static final long SHARE_GRACE_MS = 10L * 60_000L;
    static final int MAX_RETAINED_LOG_FILES = 3;

    private static final DateTimeFormatter FILENAME_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT);
    static final Pattern VALID_LOG_FILENAME =
            Pattern.compile("^vigil-diagnostic-log-\\d{8}-\\d{6}-[0-9a-f]{6}\\.txt$");
    static final Pattern VALID_DOWNLOAD_FILENAME =
            Pattern.compile("^vigil-log-\\d{8}-\\d{6}\\.txt$");

    record SavedDownload(Uri uri, String displayName) { }

    private static final Object STORE_LOCK = new Object();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, Integer> ACTIVE_LEASES = new HashMap<>();
    private static final Map<String, Long> SHARE_GRACE_DEADLINES = new HashMap<>();

    /** Optional test hook invoked after temp write and right before atomic commit lock; null in production. */
    static volatile Runnable beforeCommitHookForTest;

    private DiagnosticLogStore() { }

    static File logsDir(Context context) {
        return new File(context.getCacheDir(), LOGS_SUBDIR);
    }

    static void acquireLease(File file) {
        if (file == null) return;
        String name = file.getName();
        if (!VALID_LOG_FILENAME.matcher(name).matches()) return;
        synchronized (STORE_LOCK) {
            ACTIVE_LEASES.put(name, ACTIVE_LEASES.getOrDefault(name, 0) + 1);
        }
    }

    static void releaseLease(File file) {
        if (file == null) return;
        String name = file.getName();
        synchronized (STORE_LOCK) {
            decrementLeaseLocked(name);
        }
    }

    /**
     * Releases a display lease and deletes the file immediately when it was cancelled/abandoned
     * before being shown (provided no other active lease or active share grace window covers it).
     */
    static void releaseLeaseAndDelete(File file) {
        if (file == null) return;
        String name = file.getName();
        synchronized (STORE_LOCK) {
            decrementLeaseLocked(name);
            long now = System.currentTimeMillis();
            if (!ACTIVE_LEASES.containsKey(name) && !isWithinShareGraceLocked(name, now)) {
                file.delete();
            }
        }
    }

    /**
     * Grants a bounded retention grace window so a dispatched external share target can still read
     * the FileProvider URI even if the host Activity is destroyed and cache cleanup runs.
     */
    static void markShared(File file, long nowMs) {
        if (file == null) return;
        String name = file.getName();
        if (!VALID_LOG_FILENAME.matcher(name).matches()) return;
        long deadline = nowMs + SHARE_GRACE_MS;
        synchronized (STORE_LOCK) {
            Long existing = SHARE_GRACE_DEADLINES.get(name);
            if (existing == null || deadline > existing) {
                SHARE_GRACE_DEADLINES.put(name, deadline);
            }
        }
    }

    /** Atomically commits a log file and hands off 1 active display lease to the caller under STORE_LOCK. */
    static File writeLogWithLease(
            Context context,
            String logText,
            long nowMs,
            ZoneId zone,
            BoundedDumpProcess.CancelSignal cancelSignal) throws IOException {
        return writeLogToDirInternal(logsDir(context), logText, nowMs, zone, cancelSignal, true);
    }

    static File writeLogToDir(File dir, String logText, long nowMs, ZoneId zone) throws IOException {
        return writeLogToDirInternal(dir, logText, nowMs, zone, null, false);
    }

    static File writeLogToDir(
            File dir,
            String logText,
            long nowMs,
            ZoneId zone,
            BoundedDumpProcess.CancelSignal cancelSignal) throws IOException {
        return writeLogToDirInternal(dir, logText, nowMs, zone, cancelSignal, false);
    }

    static File writeLogToDirWithLease(
            File dir,
            String logText,
            long nowMs,
            ZoneId zone,
            BoundedDumpProcess.CancelSignal cancelSignal) throws IOException {
        return writeLogToDirInternal(dir, logText, nowMs, zone, cancelSignal, true);
    }

    private static File writeLogToDirInternal(
            File dir,
            String logText,
            long nowMs,
            ZoneId zone,
            BoundedDumpProcess.CancelSignal cancelSignal,
            boolean retainCallerLease) throws IOException {
        if (dir == null) throw new IOException("Logs directory is null");
        if (cancelSignal != null && cancelSignal.isCancelled()) {
            return null;
        }
        ZoneId effectiveZone = zone != null ? zone : ZoneId.systemDefault();
        String ts = FILENAME_TIME_FORMAT.format(Instant.ofEpochMilli(nowMs).atZone(effectiveZone));

        File target;
        File temp;
        synchronized (STORE_LOCK) {
            if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
                throw new IOException("Unable to create logs directory");
            }
            target = allocateUniqueTargetLocked(dir, ts);
            temp = new File(dir, target.getName() + "." + randomHex6() + ".tmp");
            ACTIVE_LEASES.put(temp.getName(), ACTIVE_LEASES.getOrDefault(temp.getName(), 0) + 1);
            ACTIVE_LEASES.put(target.getName(), ACTIVE_LEASES.getOrDefault(target.getName(), 0) + 1);
        }

        boolean callerOwnsTargetLease = false;
        try {
            byte[] bytes = (logText == null ? "" : logText).getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream fos = new FileOutputStream(temp)) {
                fos.write(bytes);
                fos.flush();
                fos.getFD().sync();
            }
            Runnable hook = beforeCommitHookForTest;
            if (hook != null) {
                hook.run();
            }
            synchronized (STORE_LOCK) {
                if (cancelSignal != null && cancelSignal.isCancelled()) {
                    temp.delete();
                    return null;
                }
                if (target.exists() || !temp.renameTo(target)) {
                    temp.delete();
                    throw new IOException("Unable to commit log file");
                }
                target.setLastModified(nowMs);
                // Hand off the active lease atomically before cleanup so no concurrent cleanup can
                // ever run in a zero-lease gap between publish and UI presentation.
                if (retainCallerLease) {
                    callerOwnsTargetLease = true;
                }
                cleanupStaleLogsLocked(dir, nowMs);
                return target;
            }
        } catch (IOException e) {
            temp.delete();
            throw e;
        } finally {
            synchronized (STORE_LOCK) {
                decrementLeaseLocked(temp.getName());
                if (!callerOwnsTargetLease) {
                    decrementLeaseLocked(target.getName());
                }
            }
        }
    }

    private static File allocateUniqueTargetLocked(File dir, String ts) throws IOException {
        for (int attempt = 0; attempt < 32; attempt++) {
            String candidateName = "vigil-diagnostic-log-" + ts + "-" + randomHex6() + ".txt";
            File candidate = new File(dir, candidateName);
            if (!candidate.exists()
                    && !ACTIVE_LEASES.containsKey(candidateName)
                    && !SHARE_GRACE_DEADLINES.containsKey(candidateName)) {
                return candidate;
            }
        }
        throw new IOException("Unable to allocate unique log filename");
    }

    private static String randomHex6() {
        int val = RANDOM.nextInt(0x1_000_000);
        return String.format(Locale.ROOT, "%06x", val);
    }

    private static void decrementLeaseLocked(String name) {
        Integer count = ACTIVE_LEASES.get(name);
        if (count == null || count <= 1) {
            ACTIVE_LEASES.remove(name);
        } else {
            ACTIVE_LEASES.put(name, count - 1);
        }
    }

    private static boolean isWithinShareGraceLocked(String name, long nowMs) {
        Long deadline = SHARE_GRACE_DEADLINES.get(name);
        if (deadline == null) return false;
        if (deadline <= nowMs || deadline - nowMs > SHARE_GRACE_MS + CLOCK_ROLLBACK_TOLERANCE_MS) {
            SHARE_GRACE_DEADLINES.remove(name);
            return false;
        }
        return true;
    }

    static void cleanupStaleLogs(File logsDir, long nowMs) {
        synchronized (STORE_LOCK) {
            cleanupStaleLogsLocked(logsDir, nowMs);
        }
    }

    private static void cleanupStaleLogsLocked(File logsDir, long nowMs) {
        Iterator<Map.Entry<String, Long>> it = SHARE_GRACE_DEADLINES.entrySet().iterator();
        while (it.hasNext()) {
            long deadline = it.next().getValue();
            if (deadline <= nowMs || deadline - nowMs > SHARE_GRACE_MS + CLOCK_ROLLBACK_TOLERANCE_MS) {
                it.remove();
            }
        }
        if (logsDir == null || !logsDir.isDirectory()) return;
        File[] children = logsDir.listFiles();
        if (children == null || children.length == 0) return;

        List<File> retained = new ArrayList<>();
        for (File file : children) {
            if (file == null || !file.isFile()) continue;
            String name = file.getName();
            boolean protectedFile = ACTIVE_LEASES.containsKey(name) || isWithinShareGraceLocked(name, nowMs);
            if (protectedFile) {
                if (VALID_LOG_FILENAME.matcher(name).matches()) {
                    retained.add(file);
                }
                continue;
            }
            if (name.endsWith(".tmp") || !VALID_LOG_FILENAME.matcher(name).matches()) {
                file.delete();
                continue;
            }
            long ageMs = nowMs - file.lastModified();
            if (ageMs >= STALE_LOG_MAX_AGE_MS || ageMs < -CLOCK_ROLLBACK_TOLERANCE_MS) {
                file.delete();
                continue;
            }
            retained.add(file);
        }

        if (retained.size() > MAX_RETAINED_LOG_FILES) {
            retained.sort(Comparator.comparingLong(File::lastModified).reversed()
                    .thenComparing(File::getName, Comparator.reverseOrder()));
            for (int i = MAX_RETAINED_LOG_FILES; i < retained.size(); i++) {
                File f = retained.get(i);
                String name = f.getName();
                if (!ACTIVE_LEASES.containsKey(name) && !isWithinShareGraceLocked(name, nowMs)) {
                    f.delete();
                }
            }
        }
    }

    static void cleanupStaleLogsIfPresentAsync(Context context) {
        if (context == null) return;
        File dir = logsDir(context);
        if (!dir.isDirectory()) return;
        Thread t = new Thread(() -> cleanupStaleLogs(dir, System.currentTimeMillis()), "vigil-log-cleanup");
        t.setDaemon(true);
        t.start();
    }

    static Uri uriForFile(Context context, File logFile) throws IOException {
        if (context == null || logFile == null) {
            throw new IllegalArgumentException("Log file is null");
        }
        String name = logFile.getName();
        if (!VALID_LOG_FILENAME.matcher(name).matches()) {
            throw new SecurityException("Invalid diagnostic log filename");
        }
        File canonicalDir = logsDir(context).getCanonicalFile();
        File canonicalFile = logFile.getCanonicalFile();
        File parent = canonicalFile.getParentFile();
        if (parent == null || !parent.equals(canonicalDir)) {
            throw new SecurityException("Log file is outside cache/logs");
        }
        return FileProvider.getUriForFile(
                context, context.getPackageName() + UpdateInstaller.FILE_PROVIDER_SUFFIX, canonicalFile);
    }

    static Intent createShareIntent(Context context, File logFile, String chooserTitle) throws IOException {
        Uri uri = uriForFile(context, logFile);
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, logFile.getName())
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri(logFile.getName(), uri));
        Intent chooser = Intent.createChooser(send, chooserTitle);
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        chooser.setClipData(ClipData.newRawUri(logFile.getName(), uri));
        return chooser;
    }

    static String buildDownloadFilename(long nowMs, ZoneId zone) {
        ZoneId effectiveZone = zone != null ? zone : ZoneId.systemDefault();
        String ts = FILENAME_TIME_FORMAT.format(Instant.ofEpochMilli(nowMs).atZone(effectiveZone));
        return "vigil-log-" + ts + ".txt";
    }

    /**
     * Saves the redacted diagnostic log directly into the public Downloads collection via
     * {@link MediaStore.Downloads} (no storage permission required on API 33+). Publishes
     * atomically via {@code IS_PENDING} and deletes any unfinished row on failure.
     */
    static SavedDownload saveLogToDownloads(
            Context context, String logText, long nowMs, ZoneId zone) throws IOException {
        if (context == null) {
            throw new IOException("Context is null");
        }
        if (logText == null || logText.isEmpty()) {
            throw new IOException("Diagnostic log is empty");
        }
        Context appContext = context.getApplicationContext();
        ContentResolver resolver = (appContext != null ? appContext : context).getContentResolver();
        if (resolver == null) {
            throw new IOException("ContentResolver is null");
        }

        String requestedName = buildDownloadFilename(nowMs, zone);
        Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, requestedName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri uri;
        try {
            uri = resolver.insert(collection, values);
        } catch (RuntimeException e) {
            throw new IOException("MediaStore insert failed", e);
        }
        if (uri == null) {
            throw new IOException("MediaStore insert returned null");
        }

        boolean published = false;
        try {
            byte[] bytes = logText.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = resolver.openOutputStream(uri, "wt")) {
                if (os == null) {
                    throw new IOException("MediaStore openOutputStream returned null");
                }
                os.write(bytes);
                os.flush();
                if (os instanceof FileOutputStream fos) {
                    try {
                        fos.getFD().sync();
                    } catch (IOException e) {
                        if (!isUnsupportedSyncError(e)) {
                            throw e;
                        }
                    }
                }
            }
            ContentValues publish = new ContentValues();
            publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
            int updated = resolver.update(uri, publish, null, null);
            if (updated <= 0) {
                throw new IOException("MediaStore failed to publish download");
            }
            published = true;
            String actualName = queryDisplayName(resolver, uri);
            return new SavedDownload(uri, actualName);
        } catch (RuntimeException e) {
            throw new IOException("MediaStore write failed", e);
        } finally {
            if (!published) {
                try {
                    resolver.delete(uri, null, null);
                } catch (RuntimeException ignored) { }
            }
        }
    }

    static boolean isUnsupportedSyncError(IOException e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof ErrnoException errnoEx) {
                int err = errnoEx.errno;
                return err == OsConstants.EINVAL
                        || err == OsConstants.EOPNOTSUPP
                        || err == OsConstants.ENOSYS;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private static String queryDisplayName(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(
                uri, new String[] { MediaStore.MediaColumns.DISPLAY_NAME }, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = cursor.getString(idx);
                    if (name != null) {
                        String trimmed = name.trim();
                        if (!trimmed.isEmpty()) {
                            return trimmed;
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) { }
        return null;
    }

    static List<File> listLogFilesForTest(File logsDir) {
        if (logsDir == null || !logsDir.isDirectory()) return Collections.emptyList();
        File[] files = logsDir.listFiles();
        if (files == null) return Collections.emptyList();
        return Arrays.asList(files);
    }

    static void clearShareGraceForTest() {
        synchronized (STORE_LOCK) {
            SHARE_GRACE_DEADLINES.clear();
        }
    }
}

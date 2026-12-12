package com.vigil.app;

import android.os.SystemClock;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Safe, bounded, cancelable streaming runner for read-only {@code /system/bin/dumpsys} queries.
 * Scans complete lines across the entire bounded stream for anchored command/service errors
 * (preventing false positives from indented payload text like channel names and catching mid-stream
 * timeouts), distinguishes exact EOF from byte-cap truncation, and prioritizes detected errors
 * over partial output.
 */
final class BoundedDumpProcess {
    static final long DEFAULT_TIMEOUT_MS = 3_500L;
    private static final int LINE_SCAN_MAX_BYTES = 256;

    // Anchored at column 0 (no leading whitespace) so indented payload text (such as app-controlled
    // NotificationChannel names containing "permission denied") can never trigger false errors.
    private static final Pattern SERVICE_NOT_RUNNING_LINE = Pattern.compile(
            "^SERVICE\\s+\\S+\\s+[0-9a-f]+\\s+pid=\\(not running\\).*");
    private static final Pattern DUMP_TIMEOUT_BANNER = Pattern.compile(
            "^(?:\\*{3}\\s*(?:service\\s+'[^']+'\\s+)?(?:dump\\s+timeout|timed\\s+out)|dump\\s+timeout|service\\s+dump\\s+timed\\s+out)\\b.*");

    interface StreamConsumer<T> {
        ParsedOutput<T> consume(Reader reader) throws IOException;
    }

    record ParsedOutput<T>(T value, boolean stoppedAtBoundary) { }

    static final class CancelSignal {
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final Set<Process> activeProcesses = Collections.newSetFromMap(new ConcurrentHashMap<>());

        boolean isCancelled() {
            return cancelled.get();
        }

        void cancel() {
            if (cancelled.compareAndSet(false, true)) {
                for (Process p : activeProcesses) {
                    destroyQuietly(p);
                }
                activeProcesses.clear();
            }
        }

        void register(Process p) {
            if (p == null) return;
            activeProcesses.add(p);
            if (cancelled.get()) {
                activeProcesses.remove(p);
                destroyQuietly(p);
            }
        }

        void unregister(Process p) {
            if (p != null) {
                activeProcesses.remove(p);
            }
        }
    }

    private BoundedDumpProcess() { }

    static <T> DiagnosticLogFormatter.SourceResult<T> run(
            String threadName,
            int maxBytes,
            long timeoutMs,
            CancelSignal cancelSignal,
            StreamConsumer<T> consumer,
            String... command) {
        long startMs = SystemClock.elapsedRealtime();
        if (cancelSignal != null && cancelSignal.isCancelled()) {
            return DiagnosticLogFormatter.SourceResult.of(
                    DiagnosticLogFormatter.SourceStatus.CANCELLED, null, 0L);
        }
        Process process = null;
        Thread readerThread = null;
        CountDownLatch readerDone = new CountDownLatch(1);
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (cancelSignal != null) {
                cancelSignal.register(process);
                if (cancelSignal.isCancelled()) {
                    return DiagnosticLogFormatter.SourceResult.of(
                            DiagnosticLogFormatter.SourceStatus.CANCELLED, null,
                            SystemClock.elapsedRealtime() - startMs);
                }
            }

            final Process activeProcess = process;
            final InputStream rawStream = process.getInputStream();
            final SniffingBoundedInputStream boundedStream =
                    new SniffingBoundedInputStream(rawStream, maxBytes, cancelSignal);
            final AtomicReference<ParsedOutput<T>> parsedRef = new AtomicReference<>();
            final AtomicBoolean ioFailed = new AtomicBoolean();

            readerThread = new Thread(() -> {
                try (Reader reader = new InputStreamReader(boundedStream, StandardCharsets.UTF_8)) {
                    ParsedOutput<T> out = consumer.consume(reader);
                    parsedRef.set(out);
                    if (out != null && out.stoppedAtBoundary()) {
                        destroyQuietly(activeProcess);
                    }
                } catch (IOException | RuntimeException ignored) {
                    ioFailed.set(true);
                } finally {
                    boundedStream.flushPendingErrorLine();
                    readerDone.countDown();
                }
            }, threadName);
            readerThread.setDaemon(true);
            readerThread.start();

            long effectiveTimeout = timeoutMs > 0L ? timeoutMs : DEFAULT_TIMEOUT_MS;
            long deadline = startMs + effectiveTimeout;
            boolean timedOut = false;
            Integer exitCode = null;
            while (true) {
                if (cancelSignal != null && cancelSignal.isCancelled()) {
                    destroyQuietly(process);
                    readerThread.interrupt();
                    readerDone.await(300, TimeUnit.MILLISECONDS);
                    return DiagnosticLogFormatter.SourceResult.of(
                            DiagnosticLogFormatter.SourceStatus.CANCELLED, null,
                            SystemClock.elapsedRealtime() - startMs);
                }
                ParsedOutput<T> early = parsedRef.get();
                if (early != null && early.stoppedAtBoundary() && readerDone.getCount() == 0) {
                    destroyQuietly(process);
                    break;
                }
                if (boundedStream.isTruncated() && readerDone.getCount() == 0) {
                    destroyQuietly(process);
                    break;
                }
                try {
                    exitCode = process.exitValue();
                    break;
                } catch (IllegalThreadStateException stillRunning) {
                    if (SystemClock.elapsedRealtime() >= deadline) {
                        timedOut = true;
                        destroyQuietly(process);
                        break;
                    }
                    Thread.sleep(20);
                }
            }

            if (!readerDone.await(timedOut ? 300 : 1000, TimeUnit.MILLISECONDS)) {
                readerThread.interrupt();
                timedOut = true;
            }
            long elapsed = SystemClock.elapsedRealtime() - startMs;
            return finalizeOutcome(
                    parsedRef.get(),
                    boundedStream.detectedError(),
                    boundedStream.isTruncated(),
                    ioFailed.get(),
                    timedOut,
                    exitCode,
                    cancelSignal != null && cancelSignal.isCancelled(),
                    elapsed);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroyQuietly(process);
            if (readerThread != null) {
                readerThread.interrupt();
                try {
                    readerDone.await(200, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            return DiagnosticLogFormatter.SourceResult.of(
                    DiagnosticLogFormatter.SourceStatus.CANCELLED, null,
                    SystemClock.elapsedRealtime() - startMs);
        } catch (IOException | RuntimeException ignored) {
            return DiagnosticLogFormatter.SourceResult.of(
                    DiagnosticLogFormatter.SourceStatus.UNAVAILABLE, null,
                    SystemClock.elapsedRealtime() - startMs);
        } finally {
            if (cancelSignal != null) {
                cancelSignal.unregister(process);
            }
            destroyQuietly(process);
        }
    }

    /** Pure outcome decision helper (JVM-testable without spawning OS processes). */
    static <T> DiagnosticLogFormatter.SourceResult<T> finalizeOutcome(
            ParsedOutput<T> out,
            DiagnosticLogFormatter.SourceStatus detectedError,
            boolean streamTruncated,
            boolean ioFailed,
            boolean timedOut,
            Integer exitCode,
            boolean cancelled,
            long elapsedMs) {
        if (cancelled) {
            return DiagnosticLogFormatter.SourceResult.of(
                    DiagnosticLogFormatter.SourceStatus.CANCELLED, null, elapsedMs);
        }
        if (timedOut) {
            return DiagnosticLogFormatter.SourceResult.of(
                    DiagnosticLogFormatter.SourceStatus.TIMEOUT, null, elapsedMs);
        }
        // Always inspect anchored command/dumpsys error lines BEFORE accepting partial output
        // (AOSP dumpsys can print DUMP TIMEOUT or Permission Denial and still exit 0).
        if (detectedError != null) {
            return DiagnosticLogFormatter.SourceResult.of(detectedError, null, elapsedMs);
        }
        boolean stoppedEarly = out != null && out.stoppedAtBoundary();
        if (streamTruncated && !stoppedEarly) {
            return DiagnosticLogFormatter.SourceResult.of(
                    DiagnosticLogFormatter.SourceStatus.TRUNCATED, null, elapsedMs);
        }
        if (out != null && out.value() != null && (stoppedEarly || !ioFailed)) {
            if (exitCode == null || exitCode == 0 || stoppedEarly) {
                return DiagnosticLogFormatter.SourceResult.of(
                        DiagnosticLogFormatter.SourceStatus.OK, out.value(), elapsedMs);
            }
        }
        return DiagnosticLogFormatter.SourceResult.of(
                DiagnosticLogFormatter.SourceStatus.UNAVAILABLE, null, elapsedMs);
    }

    /**
     * Checks a single raw line (preserving leading whitespace) against anchored AOSP dumpsys
     * error line formats. Indented body lines (e.g. channel names containing "permission denied")
     * never match.
     */
    static DiagnosticLogFormatter.SourceStatus scanErrorLine(String rawLine) {
        if (rawLine == null || rawLine.isEmpty()) return null;
        // Strip trailing CR/LF only; preserve leading whitespace to require column-0 error lines.
        int end = rawLine.length();
        while (end > 0 && (rawLine.charAt(end - 1) == '\r' || rawLine.charAt(end - 1) == '\n')) {
            end--;
        }
        if (end == 0) return null;
        char first = rawLine.charAt(0);
        if (first == ' ' || first == '\t') {
            return null;
        }
        String line = end == rawLine.length() ? rawLine : rawLine.substring(0, end);
        if (SERVICE_NOT_RUNNING_LINE.matcher(line).matches()) {
            return DiagnosticLogFormatter.SourceStatus.SERVICE_NOT_FOUND;
        }
        String lower = line.toLowerCase(Locale.ROOT);
        if (lower.startsWith("permission denial:")
                || lower.startsWith("permission denied")
                || lower.startsWith("securityexception:")
                || lower.startsWith("java.lang.securityexception:")
                || lower.startsWith("operation not permitted")) {
            return DiagnosticLogFormatter.SourceStatus.PERMISSION_DENIED;
        }
        if (lower.startsWith("can't find service:")
                || lower.startsWith("no services match:")) {
            return DiagnosticLogFormatter.SourceStatus.SERVICE_NOT_FOUND;
        }
        if (DUMP_TIMEOUT_BANNER.matcher(lower).matches()) {
            return DiagnosticLogFormatter.SourceStatus.TIMEOUT;
        }
        if (lower.startsWith("failure while dumping")
                || lower.startsWith("error dumping service")) {
            return DiagnosticLogFormatter.SourceStatus.UNAVAILABLE;
        }
        return null;
    }

    private static void destroyQuietly(Process p) {
        if (p == null) return;
        try {
            p.destroyForcibly();
        } catch (RuntimeException ignored) {
            try {
                p.destroy();
            } catch (RuntimeException ignored2) { }
        }
    }

    static final class SniffingBoundedInputStream extends FilterInputStream {
        private final int maxBytes;
        private final CancelSignal cancelSignal;
        private int totalRead;
        private volatile boolean truncated;
        private volatile DiagnosticLogFormatter.SourceStatus detectedError;
        private final byte[] lineBuf = new byte[LINE_SCAN_MAX_BYTES];
        private int lineLen;
        private boolean lineOverflowed;

        SniffingBoundedInputStream(InputStream in, int maxBytes, CancelSignal cancelSignal) {
            super(in);
            this.maxBytes = Math.max(1024, maxBytes);
            this.cancelSignal = cancelSignal;
        }

        boolean isTruncated() {
            return truncated;
        }

        DiagnosticLogFormatter.SourceStatus detectedError() {
            return detectedError;
        }

        void flushPendingErrorLine() {
            if (lineLen > 0) {
                evaluateCurrentLine();
                lineLen = 0;
                lineOverflowed = false;
            }
        }

        private void feedByte(byte val) {
            if (val == '\n') {
                evaluateCurrentLine();
                lineLen = 0;
                lineOverflowed = false;
                return;
            }
            if (val == '\r') return;
            if (!lineOverflowed) {
                if (lineLen < lineBuf.length) {
                    lineBuf[lineLen++] = val;
                } else {
                    lineOverflowed = true;
                }
            }
        }

        private void evaluateCurrentLine() {
            if (detectedError != null || lineLen == 0) return;
            String line = new String(lineBuf, 0, lineLen, StandardCharsets.UTF_8);
            DiagnosticLogFormatter.SourceStatus status = scanErrorLine(line);
            if (status != null) {
                detectedError = status;
            }
        }

        @Override
        public int read() throws IOException {
            if (cancelSignal != null && cancelSignal.isCancelled()) return -1;
            if (totalRead >= maxBytes) {
                flushPendingErrorLine();
                int extra = in.read();
                if (extra >= 0) {
                    truncated = true;
                }
                return -1;
            }
            int b = in.read();
            if (b >= 0) {
                totalRead++;
                feedByte((byte) b);
            } else {
                flushPendingErrorLine();
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (cancelSignal != null && cancelSignal.isCancelled()) return -1;
            if (totalRead >= maxBytes) {
                flushPendingErrorLine();
                int extra = in.read();
                if (extra >= 0) {
                    truncated = true;
                }
                return -1;
            }
            int allowed = Math.min(len, maxBytes - totalRead);
            int n = in.read(b, off, allowed);
            if (n > 0) {
                totalRead += n;
                for (int i = 0; i < n; i++) {
                    feedByte(b[off + i]);
                }
            } else if (n == -1) {
                flushPendingErrorLine();
            }
            return n;
        }
    }
}

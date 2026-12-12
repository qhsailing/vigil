package com.vigil.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class BoundedDumpProcessTest {

    @Test
    public void explicitFailureMarkersOverridePartialOutputEvenOnZeroExitCode() {
        BoundedDumpProcess.ParsedOutput<String> partial = new BoundedDumpProcess.ParsedOutput<>("partial", false);

        DiagnosticLogFormatter.SourceResult<String> timeout = BoundedDumpProcess.finalizeOutcome(
                partial,
                DiagnosticLogFormatter.SourceStatus.TIMEOUT,
                false, false, false, 0, false, 3001L);
        assertEquals(DiagnosticLogFormatter.SourceStatus.TIMEOUT, timeout.status());
        assertNull(timeout.data());

        DiagnosticLogFormatter.SourceResult<String> denied = BoundedDumpProcess.finalizeOutcome(
                partial,
                DiagnosticLogFormatter.SourceStatus.PERMISSION_DENIED,
                false, false, false, 0, false, 15L);
        assertEquals(DiagnosticLogFormatter.SourceStatus.PERMISSION_DENIED, denied.status());
        assertNull(denied.data());

        DiagnosticLogFormatter.SourceResult<String> missing = BoundedDumpProcess.finalizeOutcome(
                partial,
                DiagnosticLogFormatter.SourceStatus.SERVICE_NOT_FOUND,
                false, false, false, 0, false, 10L);
        assertEquals(DiagnosticLogFormatter.SourceStatus.SERVICE_NOT_FOUND, missing.status());
        assertNull(missing.data());
    }

    @Test
    public void ignoresIndentedBodyTextAndCatchesMidStreamAnchoredErrors() throws IOException {
        // Channel name containing "permission denied" must NEVER trigger PERMISSION_DENIED.
        String harmlessBody = "Current Notification Manager state:\n"
                + "  PackagePreferences:\n"
                + "    AppSettings: com.example.app (10123) importance=DEFAULT\n"
                + "      NotificationChannel{mId='c1', mName=Permission denied alert, mImportance=3, mDeleted=false, mParent=null, mConversationId=null}\n"
                + "      NotificationChannel{mId='c2', mName=DUMP TIMEOUT reminder, mImportance=3, mDeleted=false, mParent=null, mConversationId=null}\n";
        byte[] bodyBytes = harmlessBody.getBytes(StandardCharsets.UTF_8);
        try (BoundedDumpProcess.SniffingBoundedInputStream sBody =
                     new BoundedDumpProcess.SniffingBoundedInputStream(new ByteArrayInputStream(bodyBytes), 8192, null)) {
            byte[] buf = new byte[256];
            while (sBody.read(buf, 0, buf.length) != -1) { }
            assertNull("Indented body text containing error words must not trigger failure", sBody.detectedError());
        }

        // Mid-stream column-0 DUMP TIMEOUT well outside first/last 2KB must still be caught!
        StringBuilder midErr = new StringBuilder(22_000);
        for (int i = 0; i < 400; i++) {
            midErr.append("  filler line before error ").append(i).append('\n');
        }
        midErr.append("*** SERVICE 'connectivity' DUMP TIMEOUT (3000ms) EXPIRED ***\n");
        for (int i = 0; i < 400; i++) {
            midErr.append("  filler line after error ").append(i).append('\n');
        }
        byte[] midBytes = midErr.toString().getBytes(StandardCharsets.UTF_8);
        try (BoundedDumpProcess.SniffingBoundedInputStream sMid =
                     new BoundedDumpProcess.SniffingBoundedInputStream(new ByteArrayInputStream(midBytes), 65536, null)) {
            byte[] buf = new byte[512];
            while (sMid.read(buf, 0, buf.length) != -1) { }
            assertEquals("Mid-stream anchored timeout must be detected",
                    DiagnosticLogFormatter.SourceStatus.TIMEOUT, sMid.detectedError());
        }

        assertEquals(DiagnosticLogFormatter.SourceStatus.PERMISSION_DENIED,
                BoundedDumpProcess.scanErrorLine("Permission Denial: can't dump notification from pid=1234"));
        assertEquals(DiagnosticLogFormatter.SourceStatus.SERVICE_NOT_FOUND,
                BoundedDumpProcess.scanErrorLine("Can't find service: greezer"));
        assertNull(BoundedDumpProcess.scanErrorLine("  Permission Denial: indented payload"));
    }

    @Test
    public void distinguishesTrueTruncationFromExactEofAndAllowsStoppedAtBoundary() throws IOException {
        byte[] exact = new byte[1024];
        for (int i = 0; i < exact.length; i++) exact[i] = 'a';
        try (BoundedDumpProcess.SniffingBoundedInputStream sExact =
                     new BoundedDumpProcess.SniffingBoundedInputStream(new ByteArrayInputStream(exact), 1024, null)) {
            byte[] buf = new byte[512];
            int total = 0;
            int n;
            while ((n = sExact.read(buf, 0, buf.length)) != -1) {
                total += n;
            }
            assertEquals(1024, total);
            assertFalse("Exact EOF at maxBytes must not be marked truncated", sExact.isTruncated());
        }

        byte[] over = new byte[1025];
        for (int i = 0; i < over.length; i++) over[i] = 'b';
        try (BoundedDumpProcess.SniffingBoundedInputStream sOver =
                     new BoundedDumpProcess.SniffingBoundedInputStream(new ByteArrayInputStream(over), 1024, null)) {
            byte[] buf = new byte[512];
            int total = 0;
            int n;
            while ((n = sOver.read(buf, 0, buf.length)) != -1) {
                total += n;
            }
            assertEquals(1024, total);
            assertTrue("Data past maxBytes must be marked truncated", sOver.isTruncated());
        }

        // finalizeOutcome returns TRUNCATED when truncated without boundary, but OK when stoppedAtBoundary=true.
        DiagnosticLogFormatter.SourceResult<String> truncatedRes = BoundedDumpProcess.finalizeOutcome(
                new BoundedDumpProcess.ParsedOutput<>("partial", false),
                null, true, false, false, 0, false, 80L);
        assertEquals(DiagnosticLogFormatter.SourceStatus.TRUNCATED, truncatedRes.status());
        assertNull(truncatedRes.data());

        DiagnosticLogFormatter.SourceResult<String> boundaryRes = BoundedDumpProcess.finalizeOutcome(
                new BoundedDumpProcess.ParsedOutput<>("complete-before-boundary", true),
                null, true, false, false, 143, false, 50L);
        assertEquals(DiagnosticLogFormatter.SourceStatus.OK, boundaryRes.status());
        assertEquals("complete-before-boundary", boundaryRes.data());
    }
}

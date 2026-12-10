package com.vigil.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.SSLSocketFactory;
import org.junit.Test;
import static org.junit.Assert.*;

public class AnalyticsUnitTest {

    @Test
    public void endpointNormalizationAndPublicTokenGate() {
        assertEquals("https://eu.i.posthog.com/batch/",
                AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com"));
        assertEquals("https://eu.i.posthog.com/batch/",
                AnalyticsConfig.normalizeBatchEndpoint("https://EU.I.POSTHOG.COM/"));
        assertEquals("https://eu.i.posthog.com/batch/",
                AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com/batch"));
        assertEquals("https://t.example.com/v1/batch",
                AnalyticsConfig.normalizeBatchEndpoint("https://t.example.com:443/v1/batch"));

        assertNull(AnalyticsConfig.normalizeBatchEndpoint(null));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint(""));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("http://eu.i.posthog.com/batch/"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com:8443/batch/"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://user@eu.i.posthog.com/batch/"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com/batch/?a=1"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com/batch/#frag"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com/batch/\n"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com/batch/\r"));

        // Only public phc_ write tokens are accepted; private phx_ keys and short/malformed tokens are rejected.
        assertEquals("phc_validKey_123", AnalyticsConfig.sanitizeApiKey("  phc_validKey_123 "));
        assertNull(AnalyticsConfig.sanitizeApiKey(""));
        assertNull(AnalyticsConfig.sanitizeApiKey("phc_123"));
        assertNull(AnalyticsConfig.sanitizeApiKey("phx_personal_secret_token"));
        assertNull(AnalyticsConfig.sanitizeApiKey("arbitrary_non_phc_key"));
        assertNull(AnalyticsConfig.sanitizeApiKey("phc_bad space"));
        assertNull(AnalyticsConfig.sanitizeApiKey("phc_bad\nline"));
        assertNull(AnalyticsConfig.sanitizeApiKey("phc_" + "a".repeat(AnalyticsConfig.MAX_API_KEY_LENGTH)));

        assertTrue(AnalyticsConfig.isConfigured("https://eu.i.posthog.com", "phc_abc12345"));
        assertFalse(AnalyticsConfig.isConfigured("http://eu.i.posthog.com", "phc_abc12345"));
        assertFalse(AnalyticsConfig.isConfigured("https://eu.i.posthog.com", "phx_secret12345"));
        assertFalse(AnalyticsConfig.isConfigured("https://eu.i.posthog.com", ""));

        assertEquals("v1.5.0-rc.1", AnalyticsConfig.sanitizeVersionTag("v1.5.0-rc.1"));
        assertNull(AnalyticsConfig.sanitizeVersionTag("v1.5.0 bad tag"));
        assertNull(AnalyticsConfig.sanitizeVersionTag("v1.5.0\ninjected"));

        assertEquals("debug", AnalyticsConfig.resolveChannel("stable", "1.4.1", true));
        assertEquals("preview", AnalyticsConfig.resolveChannel("preview", "1.4.1", false));
        assertEquals("prerelease", AnalyticsConfig.resolveChannel("", "1.5.0-rc.1", false));
        assertEquals("connected", AnalyticsRuntime.sanitizeTileFcmState("CONNECTED"));
        assertEquals("disconnected", AnalyticsRuntime.sanitizeTileFcmState("disconnected"));
        assertEquals("unknown", AnalyticsRuntime.sanitizeTileFcmState("unknown"));
        assertEquals("na", AnalyticsRuntime.sanitizeTileFcmState("na"));
        assertEquals("unknown", AnalyticsRuntime.sanitizeTileFcmState("arbitrary_external_text"));
        assertEquals("unknown", AnalyticsRuntime.sanitizeTileFcmState(null));
    }

    @Test
    public void romLocaleAndPackageSanitizersStripDeviceIdentifiers() {
        assertEquals("hyperos_2",
                AnalyticsConfig.classifyRomFamily(new HyperOsVersion.Info("HyperOS", "2.0.105.0.VNACNXM")));
        assertEquals("hyperos_4",
                AnalyticsConfig.classifyRomFamily(new HyperOsVersion.Info("HyperOS", "OS4.0.1.0.WNACNXM")));
        assertEquals("hyperos_1",
                AnalyticsConfig.classifyRomFamily(new HyperOsVersion.Info("HyperOS", "V816.0.5.0.UMNMIXM")));
        assertEquals("hyperos_other",
                AnalyticsConfig.classifyRomFamily(new HyperOsVersion.Info("HyperOS", "unknown")));
        assertEquals("miui",
                AnalyticsConfig.classifyRomFamily(new HyperOsVersion.Info("MIUI", "V14.0.9.0")));
        assertEquals("other", AnalyticsConfig.classifyRomFamily(null));

        assertEquals("zh-CN", AnalyticsConfig.classifyLocale(Locale.SIMPLIFIED_CHINESE));
        assertEquals("zh-TW", AnalyticsConfig.classifyLocale(Locale.TRADITIONAL_CHINESE));
        assertEquals("zh-TW", AnalyticsConfig.classifyLocale(Locale.forLanguageTag("zh-HK")));
        assertEquals("zh-CN", AnalyticsConfig.classifyLocale(Locale.forLanguageTag("zh-Hans-SG")));
        assertEquals("en", AnalyticsConfig.classifyLocale(Locale.US));
        assertEquals("other", AnalyticsConfig.classifyLocale(Locale.JAPANESE));

        assertEquals("org.telegram.messenger",
                AnalyticsConfig.sanitizePackageName("org.telegram.messenger"));
        assertNull(AnalyticsConfig.sanitizePackageName("notapackage"));
        assertNull(AnalyticsConfig.sanitizePackageName("com.bad/pkg"));
        assertNull(AnalyticsConfig.sanitizePackageName("com.bad pkg"));
    }

    @Test
    public void bucketingAndDisconnectReasonPrivacy() {
        assertEquals("unavailable", AnalyticsConfig.bucketCount24h(null));
        assertEquals("0", AnalyticsConfig.bucketCount24h(0));
        assertEquals("1_2", AnalyticsConfig.bucketCount24h(2));
        assertEquals("3_5", AnalyticsConfig.bucketCount24h(5));
        assertEquals("6_15", AnalyticsConfig.bucketCount24h(15));
        assertEquals("16_plus", AnalyticsConfig.bucketCount24h(16));

        assertEquals("unavailable", AnalyticsConfig.bucketLatencySec24h(null));
        assertEquals("0s", AnalyticsConfig.bucketLatencySec24h(0));
        assertEquals("1_60s", AnalyticsConfig.bucketLatencySec24h(60));
        assertEquals("1_5m", AnalyticsConfig.bucketLatencySec24h(300));
        assertEquals("5_30m", AnalyticsConfig.bucketLatencySec24h(1800));
        assertEquals("30m_plus", AnalyticsConfig.bucketLatencySec24h(1801));

        assertEquals("0", AnalyticsConfig.bucketWatchedCount(0));
        assertEquals("1_3", AnalyticsConfig.bucketWatchedCount(3));
        assertEquals("4_8", AnalyticsConfig.bucketWatchedCount(8));
        assertEquals("9_15", AnalyticsConfig.bucketWatchedCount(15));
        assertEquals("16_plus", AnalyticsConfig.bucketWatchedCount(16));

        assertEquals("0", AnalyticsConfig.bucketAttentionCount(0));
        assertEquals("1", AnalyticsConfig.bucketAttentionCount(1));
        assertEquals("2_3", AnalyticsConfig.bucketAttentionCount(3));
        assertEquals("4_plus", AnalyticsConfig.bucketAttentionCount(4));

        assertEquals("unavailable", AnalyticsConfig.classifyDeepDoze(false,
                new DeviceIdleParser.DeepDozeInfo(30_000L, 0L, 0L, 0L)));
        assertEquals("shortened_under_1m", AnalyticsConfig.classifyDeepDoze(true,
                new DeviceIdleParser.DeepDozeInfo(50_000L, 0L, 0L, 0L)));
        assertEquals("shortened_1_5m", AnalyticsConfig.classifyDeepDoze(true,
                new DeviceIdleParser.DeepDozeInfo(120_000L, 0L, 0L, 0L)));
        assertEquals("normal", AnalyticsConfig.classifyDeepDoze(true,
                new DeviceIdleParser.DeepDozeInfo(1_800_000L, 0L, 0L, 0L)));

        assertEquals("none", AnalyticsConfig.classifyDisconnectReason(0, "IO_FIN"));
        assertEquals("connection_closed", AnalyticsConfig.classifyDisconnectReason(2, "IO_FIN"));
        assertEquals("other", AnalyticsConfig.classifyDisconnectReason(2, "RAW_SECRET_HOSTNAME_FAILURE"));
    }

    @Test
    public void jsonSerializerEnforcesPrivacyIsolationDayTimestampsAndSamples() {
        assertEquals("2026-01-01T00:00:00Z", AnalyticsJson.formatIsoUtcDay(1767276789000L));

        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("$process_person_profile", Boolean.TRUE);
        raw.put("$ip", "1.2.3.4");
        raw.put("package_name", "org.telegram.messenger");
        raw.put("long_dump", "x".repeat(AnalyticsJson.MAX_STRING_VALUE_LENGTH + 1));
        raw.put("control_chars", "bad\nvalue");
        raw.put("tab", "connection");
        raw.put("quoted", "a\"b\\c");

        Map<String, Object> regular = AnalyticsJson.sanitizeProperties(raw, false);
        assertEquals(Boolean.FALSE, regular.get("$process_person_profile"));
        assertEquals("0.0.0.0", regular.get("$ip"));
        assertFalse("Regular events must drop package_name", regular.containsKey("package_name"));
        assertFalse("Overlong strings must be dropped", regular.containsKey("long_dump"));
        assertFalse("Control characters must be dropped", regular.containsKey("control_chars"));
        assertEquals("connection", regular.get("tab"));

        Map<String, Object> unlinked = AnalyticsJson.sanitizeProperties(raw, true);
        assertEquals("org.telegram.messenger", unlinked.get("package_name"));
        assertEquals(Boolean.FALSE, unlinked.get("$process_person_profile"));
        assertEquals("0.0.0.0", unlinked.get("$ip"));

        AnalyticsJson.EventRecord regRec = new AnalyticsJson.EventRecord(
                "tab_view", "uuid-1", "evt-uuid-1", "2026-01-01T00:00:00Z", regular, false, 1L, 0);
        AnalyticsJson.EventRecord unlinkedRec = new AnalyticsJson.EventRecord(
                "watched_app_signal", "uuid-2", "evt-uuid-2", "2026-01-01T00:00:00Z", unlinked, true, 1L, 0);

        // Serializer must refuse to mix unlinked signals into a multi-event batch.
        String mixedBatch = AnalyticsJson.encodeBatchPayload("phc_key_1234", Arrays.asList(regRec, unlinkedRec));
        assertTrue(mixedBatch.contains("\"uuid\":\"evt-uuid-1\""));
        assertTrue(mixedBatch.contains("a\\\"b\\\\c"));
        assertFalse(mixedBatch.contains("watched_app_signal"));
        assertFalse(mixedBatch.contains("org.telegram.messenger"));

        // Single-element unlinked batch encodes cleanly.
        String singleUnlinked = AnalyticsJson.encodeBatchPayload("phc_key_1234", Collections.singletonList(unlinkedRec));
        assertTrue(singleUnlinked.contains("\"event\":\"watched_app_signal\""));
        assertTrue(singleUnlinked.contains("\"uuid\":\"evt-uuid-2\""));
        assertTrue(singleUnlinked.contains("org.telegram.messenger"));
    }

    @Test
    public void transportOverridesUserAgentDisablesRedirectsAndClassifiesHttpCodes() throws Exception {
        FakeHttpURLConnection okConn = new FakeHttpURLConnection(new URL("https://eu.i.posthog.com/batch/"), 200);
        AnalyticsTransport okTransport = new AnalyticsTransport(url -> okConn);
        AnalyticsTransport.SendOutcome ok = okTransport.sendBatch(
                "https://eu.i.posthog.com/batch/", "{\"batch\":[]}", "1.4.1");
        assertEquals(AnalyticsTransport.SendOutcome.SUCCESS, ok);
        assertEquals("POST", okConn.getRequestMethod());
        assertFalse(okConn.getInstanceFollowRedirects());
        assertEquals("Vigil/1.4.1", okConn.headers.get("User-Agent"));
        assertFalse(okConn.headers.get("User-Agent").contains("Dalvik"));
        assertTrue(okConn.disconnected);
        assertEquals("{\"batch\":[]}", okConn.writtenBody());

        assertEquals(AnalyticsTransport.SendOutcome.PERMANENT_FAILURE,
                new AnalyticsTransport(url -> new FakeHttpURLConnection(url, 302))
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));
        assertEquals(AnalyticsTransport.SendOutcome.PERMANENT_FAILURE,
                new AnalyticsTransport(url -> new FakeHttpURLConnection(url, 400))
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));
        assertEquals(AnalyticsTransport.SendOutcome.PERMANENT_FAILURE,
                new AnalyticsTransport(url -> new FakeHttpURLConnection(url, 401))
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));
        assertEquals(AnalyticsTransport.SendOutcome.TRANSIENT_FAILURE,
                new AnalyticsTransport(url -> new FakeHttpURLConnection(url, 429))
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));
        assertEquals(AnalyticsTransport.SendOutcome.TRANSIENT_FAILURE,
                new AnalyticsTransport(url -> new FakeHttpURLConnection(url, 503))
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));
        assertEquals(AnalyticsTransport.SendOutcome.TRANSIENT_FAILURE,
                new AnalyticsTransport(url -> { throw new IOException("timeout"); })
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));

        // Cancelling before connection registration must abort without writing any request bytes.
        AnalyticsTransport.CancelHandle preCancelHandle = new AnalyticsTransport.CancelHandle();
        FakeHttpURLConnection abortedConn = new FakeHttpURLConnection(
                new URL("https://eu.i.posthog.com/batch/"), 200);
        AnalyticsTransport preCancelTransport = new AnalyticsTransport(url -> {
            preCancelHandle.cancel();
            return abortedConn;
        });
        assertEquals(AnalyticsTransport.SendOutcome.ABORTED_BEFORE_WRITE,
                preCancelTransport.sendBatch(
                        "https://eu.i.posthog.com/batch/", "{\"batch\":[1]}", "1.4.1",
                        preCancelHandle, () -> true));
        assertTrue("Cancelled connection must be disconnected", abortedConn.disconnected);
        assertEquals("Aborted request must write 0 bytes", "", abortedConn.writtenBody());

        // Cancelling AFTER payload bytes were written returns ABORTED_AFTER_WRITE so runtime keeps stagger.
        AnalyticsTransport.CancelHandle postWriteHandle = new AnalyticsTransport.CancelHandle();
        FakeHttpURLConnection postWriteConn = new FakeHttpURLConnection(
                new URL("https://eu.i.posthog.com/batch/"), 200) {
            @Override public int getResponseCode() {
                postWriteHandle.cancel();
                throw new RuntimeException("socket closed");
            }
        };
        assertEquals(AnalyticsTransport.SendOutcome.ABORTED_AFTER_WRITE,
                new AnalyticsTransport(url -> postWriteConn).sendBatch(
                        "https://eu.i.posthog.com/batch/", "{\"batch\":[1]}", "1.4.1",
                        postWriteHandle, () -> true));
        assertEquals("{\"batch\":[1]}", postWriteConn.writtenBody());

        // CancellableSSLSocketFactory must block socket creation once cancelled and close tracked sockets on cancel.
        AnalyticsTransport.CancelHandle socketHandle = new AnalyticsTransport.CancelHandle();
        final Socket trackedSocket = new Socket();
        SSLSocketFactory stubFactory = new SSLSocketFactory() {
            @Override public String[] getDefaultCipherSuites() { return new String[0]; }
            @Override public String[] getSupportedCipherSuites() { return new String[0]; }
            @Override public Socket createSocket(Socket s, String host, int port, boolean autoClose) { return trackedSocket; }
            @Override public Socket createSocket(String host, int port) { return trackedSocket; }
            @Override public Socket createSocket(String host, int port, InetAddress localHost, int localPort) { return trackedSocket; }
            @Override public Socket createSocket(InetAddress host, int port) { return trackedSocket; }
            @Override public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) { return trackedSocket; }
        };
        AnalyticsTransport.CancellableSSLSocketFactory cancellableFactory =
                new AnalyticsTransport.CancellableSSLSocketFactory(stubFactory, socketHandle, () -> true);
        assertSame(trackedSocket, cancellableFactory.createSocket("eu.i.posthog.com", 443));
        assertFalse(trackedSocket.isClosed());
        socketHandle.cancel();
        assertTrue("CancelHandle.cancel() must close active tracked socket", trackedSocket.isClosed());
        try {
            cancellableFactory.createSocket("eu.i.posthog.com", 443);
            fail("Cancelled SSLSocketFactory must refuse new sockets");
        } catch (IOException expected) {
            assertEquals("aborted", expected.getMessage());
        }
    }

    private static class FakeHttpURLConnection extends HttpURLConnection {
        final int statusCode;
        final Map<String, String> headers = new LinkedHashMap<>();
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        boolean disconnected;

        FakeHttpURLConnection(URL u, int statusCode) {
            super(u);
            this.statusCode = statusCode;
        }

        @Override public void connect() { }
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }

        @Override public void setRequestProperty(String key, String value) {
            headers.put(key, value);
        }

        @Override public OutputStream getOutputStream() {
            return output;
        }

        @Override public int getResponseCode() {
            return statusCode;
        }

        @Override public InputStream getInputStream() {
            return new ByteArrayInputStream("{\"status\":1}".getBytes(StandardCharsets.UTF_8));
        }

        @Override public InputStream getErrorStream() {
            return new ByteArrayInputStream("error".getBytes(StandardCharsets.UTF_8));
        }

        String writtenBody() {
            return output.toString(StandardCharsets.UTF_8);
        }
    }
}

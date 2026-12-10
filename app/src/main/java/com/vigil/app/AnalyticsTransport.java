package com.vigil.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Dependency-free HTTP POST transport for PostHog /batch/ payloads.
 * Explicitly overrides Android's default Dalvik User-Agent so device models and build IDs
 * are never leaked on the wire, disables redirects, supports pre-registration and in-flight
 * cancellation on opt-out/backgrounding, and bounds connect/read timeouts at 4.5s each.
 */
final class AnalyticsTransport {
    static final int CONNECT_TIMEOUT_MS = 4_500;
    static final int READ_TIMEOUT_MS = 4_500;
    static final int MAX_PAYLOAD_BYTES = 65_536;

    enum SendOutcome {
        SUCCESS,
        PERMANENT_FAILURE,
        TRANSIENT_FAILURE,
        ABORTED
    }

    interface ConnectionFactory {
        HttpURLConnection open(URL url) throws IOException;
    }

    /** Per-request cancellation handle that takes effect even before the connection is registered. */
    static final class CancelHandle {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicReference<HttpURLConnection> connectionRef = new AtomicReference<>();

        boolean isCancelled() {
            return cancelled.get();
        }

        void register(HttpURLConnection connection) {
            connectionRef.set(connection);
            if (cancelled.get() && connection != null) {
                disconnectQuietly(connection);
            }
        }

        void clear(HttpURLConnection connection) {
            connectionRef.compareAndSet(connection, null);
        }

        void cancel() {
            cancelled.set(true);
            HttpURLConnection current = connectionRef.getAndSet(null);
            if (current != null) {
                disconnectQuietly(current);
            }
        }

        private static void disconnectQuietly(HttpURLConnection connection) {
            try {
                connection.disconnect();
            } catch (RuntimeException ignored) { }
        }
    }

    private final ConnectionFactory connections;

    AnalyticsTransport() {
        this(url -> (HttpURLConnection) url.openConnection());
    }

    AnalyticsTransport(ConnectionFactory connections) {
        this.connections = connections;
    }

    static String buildMinimalUserAgent(String appVersion) {
        String clean = appVersion == null ? "" : appVersion.trim();
        StringBuilder sb = new StringBuilder("Vigil/");
        boolean added = false;
        for (int i = 0; i < clean.length() && i < 32; i++) {
            char c = clean.charAt(i);
            if ((c >= '0' && c <= '9')
                    || (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || c == '.' || c == '-' || c == '_') {
                sb.append(c);
                added = true;
            }
        }
        if (!added) {
            sb.append('0');
        }
        return sb.toString();
    }

    static SendOutcome classifyHttpStatus(int statusCode) {
        if (statusCode >= 200 && statusCode <= 299) {
            return SendOutcome.SUCCESS;
        }
        if (statusCode == 408 || statusCode == 429 || (statusCode >= 500 && statusCode <= 599)) {
            return SendOutcome.TRANSIENT_FAILURE;
        }
        return SendOutcome.PERMANENT_FAILURE;
    }

    SendOutcome sendBatch(String normalizedEndpoint, String payloadJson, String appVersion) {
        return sendBatch(normalizedEndpoint, payloadJson, appVersion, new CancelHandle(), () -> true);
    }

    SendOutcome sendBatch(
            String normalizedEndpoint,
            String payloadJson,
            String appVersion,
            CancelHandle cancelHandle,
            BooleanSupplier stillAllowed) {
        if (normalizedEndpoint == null || payloadJson == null || payloadJson.isEmpty()) {
            return SendOutcome.PERMANENT_FAILURE;
        }
        byte[] bodyBytes = payloadJson.getBytes(StandardCharsets.UTF_8);
        if (bodyBytes.length == 0 || bodyBytes.length > MAX_PAYLOAD_BYTES) {
            return SendOutcome.PERMANENT_FAILURE;
        }
        CancelHandle handle = cancelHandle != null ? cancelHandle : new CancelHandle();
        BooleanSupplier gate = stillAllowed != null ? stillAllowed : () -> true;
        if (handle.isCancelled() || !gate.getAsBoolean()) {
            return SendOutcome.ABORTED;
        }
        HttpURLConnection connection = null;
        try {
            connection = connections.open(new URL(normalizedEndpoint));
            handle.register(connection);
            if (handle.isCancelled() || !gate.getAsBoolean()) {
                return SendOutcome.ABORTED;
            }
            connection.setRequestMethod("POST");
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setDoOutput(true);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Connection", "close");
            connection.setRequestProperty("User-Agent", buildMinimalUserAgent(appVersion));
            connection.setFixedLengthStreamingMode(bodyBytes.length);

            if (handle.isCancelled() || !gate.getAsBoolean()) {
                return SendOutcome.ABORTED;
            }
            try (OutputStream out = connection.getOutputStream()) {
                if (handle.isCancelled() || !gate.getAsBoolean()) {
                    return SendOutcome.ABORTED;
                }
                out.write(bodyBytes);
            }
            if (handle.isCancelled() || !gate.getAsBoolean()) {
                return SendOutcome.ABORTED;
            }
            int code = connection.getResponseCode();
            closeQuietly(code >= 400 ? connection.getErrorStream() : connection.getInputStream());
            return classifyHttpStatus(code);
        } catch (IOException | RuntimeException ignored) {
            return handle.isCancelled() ? SendOutcome.ABORTED : SendOutcome.TRANSIENT_FAILURE;
        } finally {
            handle.clear(connection);
            if (connection != null) {
                try {
                    connection.disconnect();
                } catch (RuntimeException ignored) { }
            }
        }
    }

    private static void closeQuietly(InputStream stream) {
        if (stream == null) return;
        try {
            stream.close();
        } catch (IOException ignored) { }
    }
}

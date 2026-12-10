package com.vigil.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

/**
 * Dependency-free HTTP POST transport for PostHog /batch/ payloads.
 * Explicitly overrides Android's default Dalvik User-Agent so HTTP headers never expose device
 * models or build IDs on the wire (preserving cross-queue isolation for unlinked signals), disables
 * redirects, supports pre-registration, socket-level, and in-flight cancellation on backgrounding,
 * and bounds connect/read timeouts at 4.5s each.
 */
final class AnalyticsTransport {
    static final int CONNECT_TIMEOUT_MS = 4_500;
    static final int READ_TIMEOUT_MS = 4_500;
    static final int MAX_PAYLOAD_BYTES = 65_536;

    enum SendOutcome {
        SUCCESS,
        PERMANENT_FAILURE,
        TRANSIENT_FAILURE,
        ABORTED_BEFORE_WRITE,
        ABORTED_AFTER_WRITE
    }

    interface ConnectionFactory {
        HttpURLConnection open(URL url) throws IOException;
    }

    /** Per-request cancellation handle covering connection setup, TLS sockets, and in-flight I/O. */
    static final class CancelHandle {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicReference<HttpURLConnection> connectionRef = new AtomicReference<>();
        private final AtomicReference<Socket> socketRef = new AtomicReference<>();

        boolean isCancelled() {
            return cancelled.get();
        }

        void register(HttpURLConnection connection) {
            connectionRef.set(connection);
            if (cancelled.get() && connection != null) {
                disconnectQuietly(connection);
            }
        }

        void registerSocket(Socket socket) throws IOException {
            if (socket == null) return;
            Socket previous = socketRef.getAndSet(socket);
            if (previous != null && previous != socket) {
                closeSocketQuietly(previous);
            }
            if (cancelled.get()) {
                socketRef.compareAndSet(socket, null);
                closeSocketQuietly(socket);
                throw new IOException("aborted");
            }
        }

        void clear(HttpURLConnection connection) {
            connectionRef.compareAndSet(connection, null);
            socketRef.set(null);
        }

        void cancel() {
            cancelled.set(true);
            HttpURLConnection current = connectionRef.getAndSet(null);
            if (current != null) {
                disconnectQuietly(current);
            }
            Socket socket = socketRef.getAndSet(null);
            if (socket != null) {
                closeSocketQuietly(socket);
            }
        }

        private static void disconnectQuietly(HttpURLConnection connection) {
            try {
                connection.disconnect();
            } catch (RuntimeException ignored) { }
        }

        static void closeSocketQuietly(Socket socket) {
            if (socket == null) return;
            try {
                socket.close();
            } catch (IOException | RuntimeException ignored) { }
        }
    }

    /**
     * Wraps the platform SSLSocketFactory so TLS handshake initialization aborts immediately when
     * cancelled (even if HttpURLConnection.disconnect() ran before internal engine initialization).
     */
    static final class CancellableSSLSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final CancelHandle handle;
        private final BooleanSupplier gate;

        private interface SocketSupplier {
            Socket create() throws IOException;
        }

        CancellableSSLSocketFactory(
                SSLSocketFactory delegate, CancelHandle handle, BooleanSupplier gate) {
            this.delegate = delegate;
            this.handle = handle;
            this.gate = gate;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            if (handle.isCancelled() || !gate.getAsBoolean()) {
                if (autoClose) CancelHandle.closeSocketQuietly(s);
                throw new IOException("aborted");
            }
            return track(() -> delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return track(() -> delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort)
                throws IOException {
            return track(() -> delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return track(() -> delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return track(() -> delegate.createSocket(address, port, localAddress, localPort));
        }

        @Override
        public Socket createSocket() throws IOException {
            return track(delegate::createSocket);
        }

        private Socket track(SocketSupplier supplier) throws IOException {
            if (handle.isCancelled() || !gate.getAsBoolean()) {
                throw new IOException("aborted");
            }
            Socket socket = supplier.create();
            if (handle.isCancelled() || !gate.getAsBoolean()) {
                CancelHandle.closeSocketQuietly(socket);
                throw new IOException("aborted");
            }
            handle.registerSocket(socket);
            return socket;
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
            return SendOutcome.ABORTED_BEFORE_WRITE;
        }
        HttpURLConnection connection = null;
        boolean bodyWriteStarted = false;
        try {
            connection = connections.open(new URL(normalizedEndpoint));
            handle.register(connection);
            if (handle.isCancelled() || !gate.getAsBoolean()) {
                return SendOutcome.ABORTED_BEFORE_WRITE;
            }
            if (connection instanceof HttpsURLConnection) {
                HttpsURLConnection https = (HttpsURLConnection) connection;
                SSLSocketFactory baseFactory = https.getSSLSocketFactory();
                if (baseFactory == null) {
                    baseFactory = HttpsURLConnection.getDefaultSSLSocketFactory();
                }
                if (baseFactory != null) {
                    https.setSSLSocketFactory(new CancellableSSLSocketFactory(baseFactory, handle, gate));
                }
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
                return SendOutcome.ABORTED_BEFORE_WRITE;
            }
            try (OutputStream out = connection.getOutputStream()) {
                if (handle.isCancelled() || !gate.getAsBoolean()) {
                    return SendOutcome.ABORTED_BEFORE_WRITE;
                }
                bodyWriteStarted = true;
                out.write(bodyBytes);
            }
            if (handle.isCancelled() || !gate.getAsBoolean()) {
                return SendOutcome.ABORTED_AFTER_WRITE;
            }
            int code = connection.getResponseCode();
            closeQuietly(code >= 400 ? connection.getErrorStream() : connection.getInputStream());
            return classifyHttpStatus(code);
        } catch (IOException | RuntimeException ignored) {
            if (handle.isCancelled()) {
                return bodyWriteStarted
                        ? SendOutcome.ABORTED_AFTER_WRITE
                        : SendOutcome.ABORTED_BEFORE_WRITE;
            }
            return SendOutcome.TRANSIENT_FAILURE;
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

package com.dyahn.flipcover;

import android.util.Base64;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.concurrent.ThreadLocalRandom;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Minimal zero-dependency RFC 6455 TLS WebSocket client for Gemini Live API.
 * Handles both text (0x1) and UTF-8 binary (0x2) frames, fragmentation, and ping/pong.
 */
public final class SimpleWebSocket {
    private static final String TAG = "SimpleWebSocket";

    public interface Listener {
        void onOpen();
        void onMessage(String text);
        void onClosed(int code, String reason);
        void onError(String message);
    }

    private final String url;
    private final Listener listener;
    private final SecureRandom rng = new SecureRandom();
    private final Object writeLock = new Object();

    private volatile boolean open = false;
    private volatile boolean closed = false;
    private SSLSocket socket;
    private OutputStream out;

    public SimpleWebSocket(String url, Listener listener) {
        this.url = url;
        this.listener = listener;
    }

    public void connect() {
        new Thread(this::runLoop, "FlipCharm-WS").start();
    }

    public boolean isOpen() {
        return open && !closed;
    }

    private void runLoop() {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            int port = uri.getPort() > 0 ? uri.getPort() : 443;
            String path = uri.getRawPath();
            if (path == null || path.isEmpty()) path = "/";
            if (uri.getRawQuery() != null && !uri.getRawQuery().isEmpty()) {
                path = path + "?" + uri.getRawQuery();
            }

            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            socket = (SSLSocket) factory.createSocket(host, port);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(0);
            socket.startHandshake();

            out = socket.getOutputStream();
            InputStream in = new BufferedInputStream(socket.getInputStream(), 65536);

            byte[] keyBytes = new byte[16];
            rng.nextBytes(keyBytes);
            String wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);

            String req = "GET " + path + " HTTP/1.1\r\n"
                    + "Host: " + host + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n\r\n";

            synchronized (writeLock) {
                out.write(req.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }

            String statusLine = readHeaderLine(in);
            if (statusLine == null || !statusLine.contains("101")) {
                listener.onError("HTTP Handshake failed: " + statusLine);
                closeQuietly();
                return;
            }
            // Drain remaining HTTP headers
            while (true) {
                String line = readHeaderLine(in);
                if (line == null || line.isEmpty()) break;
            }

            open = true;
            listener.onOpen();

            ByteArrayOutputStream fragBuf = new ByteArrayOutputStream();
            int fragOpcode = 0;

            while (!closed) {
                int b0 = in.read();
                if (b0 < 0) break;
                int b1 = in.read();
                if (b1 < 0) break;

                boolean fin = (b0 & 0x80) != 0;
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long payloadLen = b1 & 0x7F;

                if (payloadLen == 126) {
                    int h = in.read();
                    int l = in.read();
                    if (h < 0 || l < 0) break;
                    payloadLen = ((h & 0xFF) << 8) | (l & 0xFF);
                } else if (payloadLen == 127) {
                    payloadLen = 0;
                    for (int i = 0; i < 8; i++) {
                        int v = in.read();
                        if (v < 0) {
                            payloadLen = -1;
                            break;
                        }
                        payloadLen = (payloadLen << 8) | (v & 0xFF);
                    }
                    if (payloadLen < 0) break;
                }

                byte[] maskKey = null;
                if (masked) {
                    maskKey = readExact(in, 4);
                    if (maskKey == null) break;
                }

                if (payloadLen > 16 * 1024 * 1024) {
                    listener.onError("Frame too large: " + payloadLen);
                    break;
                }

                byte[] payload = readExact(in, (int) payloadLen);
                if (payload == null) break;

                if (masked && maskKey != null) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= maskKey[i & 3];
                    }
                }

                if (opcode == 0x8) {
                    int closeCode = 1000;
                    String reason = "";
                    if (payload.length >= 2) {
                        closeCode = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
                        if (payload.length > 2) {
                            reason = new String(payload, 2, payload.length - 2, StandardCharsets.UTF_8);
                        }
                    }
                    closed = true;
                    open = false;
                    listener.onClosed(closeCode, reason);
                    closeQuietly();
                    return;
                } else if (opcode == 0x9) {
                    sendFrame(0xA, payload);
                } else if (opcode == 0xA) {
                    // Pong ignored
                } else if (opcode == 0x1 || opcode == 0x2) {
                    if (fin) {
                        listener.onMessage(new String(payload, StandardCharsets.UTF_8));
                    } else {
                        fragBuf.reset();
                        fragBuf.write(payload);
                        fragOpcode = opcode;
                    }
                } else if (opcode == 0x0) {
                    if (fragOpcode != 0) {
                        fragBuf.write(payload);
                        if (fin) {
                            byte[] full = fragBuf.toByteArray();
                            fragBuf.reset();
                            fragOpcode = 0;
                            listener.onMessage(new String(full, StandardCharsets.UTF_8));
                        }
                    }
                }
            }

            if (!closed) {
                closed = true;
                open = false;
                listener.onClosed(1006, "Connection ended");
            }
        } catch (Exception e) {
            if (!closed) {
                Log.e(TAG, "WebSocket error", e);
                closed = true;
                open = false;
                listener.onError(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
        } finally {
            closeQuietly();
        }
    }

    public void sendText(String text) {
        if (!open || closed) return;
        sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
    }

    private void sendFrame(int opcode, byte[] payload) {
        if (closed || out == null) return;
        try {
            int len = payload.length;
            int headerLen = 2 + (len < 126 ? 0 : (len < 65536 ? 2 : 8)) + 4;
            byte[] frame = new byte[headerLen + len];
            int pos = 0;
            frame[pos++] = (byte) (0x80 | (opcode & 0x0F));
            if (len < 126) {
                frame[pos++] = (byte) (0x80 | len);
            } else if (len < 65536) {
                frame[pos++] = (byte) (0x80 | 126);
                frame[pos++] = (byte) ((len >> 8) & 0xFF);
                frame[pos++] = (byte) (len & 0xFF);
            } else {
                frame[pos++] = (byte) (0x80 | 127);
                for (int i = 7; i >= 0; i--) {
                    frame[pos++] = (byte) (((long) len >> (8 * i)) & 0xFF);
                }
            }
            int maskInt = ThreadLocalRandom.current().nextInt();
            byte m0 = (byte) (maskInt >>> 24);
            byte m1 = (byte) (maskInt >>> 16);
            byte m2 = (byte) (maskInt >>> 8);
            byte m3 = (byte) maskInt;
            frame[pos++] = m0;
            frame[pos++] = m1;
            frame[pos++] = m2;
            frame[pos++] = m3;

            int i = 0;
            for (; i + 3 < len; i += 4) {
                frame[pos++] = (byte) (payload[i] ^ m0);
                frame[pos++] = (byte) (payload[i + 1] ^ m1);
                frame[pos++] = (byte) (payload[i + 2] ^ m2);
                frame[pos++] = (byte) (payload[i + 3] ^ m3);
            }
            if (i < len) frame[pos++] = (byte) (payload[i++] ^ m0);
            if (i < len) frame[pos++] = (byte) (payload[i++] ^ m1);
            if (i < len) frame[pos++] = (byte) (payload[i++] ^ m2);

            synchronized (writeLock) {
                if (!closed && out != null) {
                    out.write(frame);
                    out.flush();
                }
            }
        } catch (Exception e) {
            if (!closed) {
                Log.e(TAG, "sendFrame failed", e);
                closed = true;
                open = false;
                closeQuietly();
                listener.onError("Send failed: " + e.getMessage());
            }
        }
    }

    public void close() {
        if (closed) return;
        closed = true;
        open = false;
        final SSLSocket sockToClose = socket;
        new Thread(() -> {
            try {
                if (sockToClose != null && !sockToClose.isClosed()) {
                    sockToClose.close();
                }
            } catch (Exception ignored) {}
        }, "FlipCharm-WSClose").start();
    }

    private void closeQuietly() {
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
    }

    private static String readHeaderLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int prev = -1;
        while (true) {
            int c = in.read();
            if (c < 0) return buf.size() == 0 ? null : buf.toString("UTF-8");
            if (c == '\n') {
                byte[] arr = buf.toByteArray();
                int len = arr.length;
                if (len > 0 && arr[len - 1] == '\r') len--;
                return new String(arr, 0, len, StandardCharsets.UTF_8);
            }
            buf.write(c);
            prev = c;
        }
    }

    private static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] data = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(data, off, len - off);
            if (n < 0) return null;
            off += n;
        }
        return data;
    }
}

package com.ekartauto.helper;

import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Lightweight pure-Java RFC-6455 TLS WebSocket client for Gemini Live BidiGenerateContent.
 * Zero external library dependencies (compiles directly against Android SDK).
 */
public class GeminiLiveClient {
    public interface Listener {
        void onOpen();
        void onMessage(String jsonText);
        void onClosed(int code, String reason);
        void onError(String error);
    }

    private final String host;
    private final int port;
    private final String pathAndQuery;
    private final Listener listener;
    private final Object sendLock = new Object();
    private final SecureRandom random = new SecureRandom();

    private SSLSocket socket;
    private InputStream in;
    private OutputStream out;
    private Thread readThread;
    private volatile boolean open = false;
    private volatile boolean closing = false;

    public GeminiLiveClient(String host, int port, String pathAndQuery, Listener listener) {
        this.host = host;
        this.port = port;
        this.pathAndQuery = pathAndQuery;
        this.listener = listener;
    }

    public boolean isOpen() {
        return open && !closing;
    }

    public void connectAsync() {
        new Thread(() -> {
            try {
                SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                socket = (SSLSocket) factory.createSocket();
                socket.connect(new InetSocketAddress(host, port), 8000);
                socket.setTcpNoDelay(true);
                socket.startHandshake();

                in = new BufferedInputStream(socket.getInputStream(), 32768);
                out = socket.getOutputStream();

                byte[] keyBytes = new byte[16];
                random.nextBytes(keyBytes);
                String wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);

                String req = "GET " + pathAndQuery + " HTTP/1.1\r\n"
                        + "Host: " + host + "\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                        + "Sec-WebSocket-Version: 13\r\n"
                        + "User-Agent: EkartFastHelper/2.29\r\n\r\n";

                out.write(req.getBytes(StandardCharsets.US_ASCII));
                out.flush();

                String statusLine = readHeaderLine(in);
                if (statusLine == null || !statusLine.contains("101")) {
                    throw new IOException("WebSocket handshake failed: " + statusLine);
                }
                while (true) {
                    String line = readHeaderLine(in);
                    if (line == null || line.isEmpty()) break;
                }

                open = true;
                if (listener != null) listener.onOpen();
                readLoop();
            } catch (Exception e) {
                if (!closing && listener != null) {
                    listener.onError(e.getClass().getSimpleName() + ": " + e.getMessage());
                }
                closeInternal(1006, "Error");
            }
        }, "GeminiLiveWS").start();
    }

    public boolean sendText(String text) {
        if (!open || closing || text == null) return false;
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        return sendFrame(0x01, payload);
    }

    public void close() {
        closing = true;
        if (open) {
            try {
                sendFrame(0x08, new byte[]{0x03, (byte) 0xE8}); // 1000 normal closure
            } catch (Exception ignored) {}
        }
        closeInternal(1000, "Client closed");
    }

    private boolean sendFrame(int opcode, byte[] payload) {
        synchronized (sendLock) {
            if (out == null || closing) return false;
            try {
                int len = payload.length;
                ByteArrayOutputStream hdr = new ByteArrayOutputStream(14);
                hdr.write(0x80 | (opcode & 0x0F));
                if (len <= 125) {
                    hdr.write(0x80 | len);
                } else if (len <= 65535) {
                    hdr.write(0x80 | 126);
                    hdr.write((len >> 8) & 0xFF);
                    hdr.write(len & 0xFF);
                } else {
                    hdr.write(0x80 | 127);
                    long l = len;
                    for (int s = 56; s >= 0; s -= 8) {
                        hdr.write((int) ((l >> s) & 0xFF));
                    }
                }
                byte[] mask = new byte[4];
                random.nextBytes(mask);
                hdr.write(mask);

                out.write(hdr.toByteArray());
                byte[] masked = new byte[len];
                for (int i = 0; i < len; i++) {
                    masked[i] = (byte) (payload[i] ^ mask[i & 3]);
                }
                out.write(masked);
                out.flush();
                return true;
            } catch (Exception e) {
                if (!closing && listener != null) {
                    listener.onError("Send failed: " + e.getMessage());
                }
                closeInternal(1006, "Send error");
                return false;
            }
        }
    }

    private void readLoop() throws IOException {
        ByteArrayOutputStream fragBuf = new ByteArrayOutputStream();
        int fragOpcode = -1;

        while (!closing) {
            int b0 = in.read();
            if (b0 < 0) break;
            int b1 = in.read();
            if (b1 < 0) break;

            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;

            if (len == 126) {
                int hi = readByteOrThrow(in);
                int lo = readByteOrThrow(in);
                len = (hi << 8) | lo;
            } else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) {
                    len = (len << 8) | readByteOrThrow(in);
                }
            }
            if (len < 0 || len > 16 * 1024 * 1024) {
                throw new IOException("Invalid frame length: " + len);
            }

            byte[] mask = null;
            if (masked) {
                mask = new byte[4];
                readFully(in, mask, 4);
            }

            byte[] data = new byte[(int) len];
            if (len > 0) {
                readFully(in, data, (int) len);
                if (mask != null) {
                    for (int i = 0; i < data.length; i++) {
                        data[i] = (byte) (data[i] ^ mask[i & 3]);
                    }
                }
            }

            if (opcode == 0x08) {
                int code = 1000;
                String reason = "";
                if (data.length >= 2) {
                    code = ((data[0] & 0xFF) << 8) | (data[1] & 0xFF);
                    if (data.length > 2) {
                        reason = new String(data, 2, data.length - 2, StandardCharsets.UTF_8);
                    }
                }
                closeInternal(code, reason);
                return;
            } else if (opcode == 0x09) {
                sendFrame(0x0A, data); // Pong
            } else if (opcode == 0x0A) {
                // Pong ignored
            } else if (opcode == 0x01 || opcode == 0x02 || opcode == 0x00) {
                if (opcode != 0x00) {
                    fragBuf.reset();
                    fragOpcode = opcode;
                }
                fragBuf.write(data);
                if (fin && fragOpcode != -1) {
                    String msg = new String(fragBuf.toByteArray(), StandardCharsets.UTF_8);
                    fragBuf.reset();
                    fragOpcode = -1;
                    if (listener != null) listener.onMessage(msg);
                }
            }
        }
        if (!closing) {
            closeInternal(1006, "Stream ended");
        }
    }

    private void closeInternal(int code, String reason) {
        boolean wasOpen = open;
        open = false;
        closing = true;
        if (socket != null) {
            try { socket.close(); } catch (Exception ignored) {}
            socket = null;
        }
        if (wasOpen && listener != null) {
            listener.onClosed(code, reason);
        }
    }

    private static String readHeaderLine(InputStream in) throws IOException {
        ByteArrayOutputStream sb = new ByteArrayOutputStream();
        int prev = -1;
        while (true) {
            int b = in.read();
            if (b < 0) return sb.size() == 0 ? null : new String(sb.toByteArray(), StandardCharsets.US_ASCII);
            if (b == '\n') {
                byte[] arr = sb.toByteArray();
                int end = (prev == '\r' && arr.length > 0) ? arr.length - 1 : arr.length;
                return new String(arr, 0, end, StandardCharsets.US_ASCII);
            }
            sb.write(b);
            prev = b;
        }
    }

    private static int readByteOrThrow(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException("Unexpected EOF");
        return b;
    }

    private static void readFully(InputStream in, byte[] dst, int len) throws IOException {
        int off = 0;
        while (off < len) {
            int n = in.read(dst, off, len - off);
            if (n < 0) throw new EOFException("Unexpected EOF");
            off += n;
        }
    }
}

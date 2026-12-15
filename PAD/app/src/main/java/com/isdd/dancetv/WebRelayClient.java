package com.isdd.dancetv;

import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.util.Locale;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 电视端 → 云端 wss 中继客户端（网页体感跨网通道）。
 *
 * 电视在内网 NAT 后，公网手机连不进来，所以电视主动外连：
 *   wss://relay.invalid/wmrelay
 *   连上发 register(role=tv, code=6位配对码)，保持长连接。
 * 手机浏览器扫二维码打开 https://relay.invalid/wm/?code=配对码，
 *   经同一中继 join 后，手机的体感/按键帧被中继原样转发到电视；
 *   本类解析后喂给 MotionServer.FrameCb——与原生 8898 链路完全共用判定。
 *
 * 证书：内置 relay.invalid 叶证书公钥(SPKI)做 pin，Android 6 老电视缺新根也能连。
 */
public final class WebRelayClient {
    private static final String TAG = "WebRelayClient";
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    /** relay.invalid 叶证书 SPKI(PublicKey DER) 的 base64。证书续期只要公钥不变就有效。 */
    private static final String PIN_PUB_B64 =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE2JB1aDh/kIlLqHNGP49oY0Y2vRECCuTdWmNxHuOSYSBETo6K+i5L0fK5NWmGu/7gfrVdKVPZlceET2Kbfp6qRA==";

    public interface Listener {
        /** 配对码生成/变化时回调，UI 据此显示二维码。 */
        void onCode(String code);
        /** 连接状态：connected=是否已连中继；phone=是否有手机接入配对。 */
        void onStatus(boolean connected, boolean phone, String detail);
    }

    private final MotionServer.FrameCb cb;
    private final Listener listener;
    private volatile boolean running = false;
    private Thread worker;
    private volatile Socket socket;
    private volatile boolean registered;
    private OutputStream out;
    private final Object writeLock = new Object();
    private volatile String code;
    private volatile boolean phoneOnline = false;
    private volatile long lastFrameAt = 0;

    public WebRelayClient(MotionServer.FrameCb cb, Listener listener) {
        this.cb = cb;
        this.listener = listener;
        // 6 位配对码
        this.code = String.format(Locale.ROOT, "%06d", (int) (Math.random() * 1000000));
    }

    public String getCode() { return code; }
    public boolean isPhoneOnline() { return phoneOnline; }
    public boolean isConnected() { return running && registered; }
    /** 换一个配对码并断线重连（旧码立即失效）。 */
    public void regenerateCode() {
        registered = false;
        code = String.format(Locale.ROOT, "%06d", (int) (Math.random() * 1000000));
        if (listener != null) listener.onCode(code);
        closeSocket();
    }

    public void start() {
        if (running) return;
        running = true;
        if (listener != null) listener.onCode(code);
        worker = new Thread(this::loop, "webrelay-client");
        worker.setDaemon(true);
        worker.start();
    }

    public void stop() {
        running = false;
        closeSocket();
        if (worker != null) { worker.interrupt(); worker = null; }
        phoneOnline = false;
        if (listener != null) listener.onStatus(false, false, "已关闭");
    }

    private void loop() {
        long delay = 2000L;
        while (running) {
            try {
                java.net.URI endpoint = java.net.URI.create(Online.relay);
                String HOST = endpoint.getHost();
                int PORT = endpoint.getPort() < 0 ? 443 : endpoint.getPort();
                String PATH = endpoint.getRawPath().isEmpty() ? "/" : endpoint.getRawPath();
                String authority = endpoint.getRawAuthority();
                boolean preset = Online.relay.equals(BuildConfig.PRESET_RELAY);
                SSLSocketFactory f = preset ? pinnedFactory() : null;
                SSLSocket s = f != null
                        ? (SSLSocket) f.createSocket(HOST, PORT)
                        : (SSLSocket) SSLSocketFactory.getDefault().createSocket(HOST, PORT);
                socket = s;
                if (!running) { s.close(); return; }
                s.setSoTimeout(15000);
                s.setTcpNoDelay(true);
                s.startHandshake();
                if (f == null && !javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier().verify(HOST, s.getSession()))
                    throw new IOException("中继证书与域名不匹配");
                out = s.getOutputStream();
                InputStream in = s.getInputStream();
                // WebSocket 升级握手
                byte[] nonce = new byte[16];
                new java.security.SecureRandom().nextBytes(nonce);
                String key = Base64.encodeToString(nonce, Base64.NO_WRAP);
                String req = "GET " + PATH + " HTTP/1.1\r\n"
                        + "Host: " + authority + "\r\n"
                        + "Upgrade: websocket\r\n"
                        + "Connection: Upgrade\r\n"
                        + "Sec-WebSocket-Key: " + key + "\r\n"
                        + "Sec-WebSocket-Version: 13\r\n"
                        + "Origin: https://" + authority + "\r\n\r\n";
                out.write(req.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                // 读 101 响应头
                BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.ISO_8859_1));
                String line, status = "";
                while ((line = r.readLine()) != null && !line.isEmpty()) {
                    if (line.startsWith("HTTP/")) status = line;
                }
                if (!status.contains("101")) throw new IOException("ws handshake: " + status);

                // 注册 TV
                JSONObject reg = new JSONObject();
                reg.put("t", "register"); reg.put("role", "tv"); reg.put("code", code);
                s.setSoTimeout(65000);
                sendText(reg.toString());
                phoneOnline = false;
                


                // 读帧循环
                while (running) {
                    byte[] payload = readFrame(in, out);
                    if (payload == null) break;
                    String text = new String(payload, StandardCharsets.UTF_8);
                    if (!text.isEmpty()) onMessage(text);
                    if (registered) delay = 2000L;
                }
            } catch (Exception e) {
                Log.w(TAG, "loop: " + e.getMessage());
            } finally {
                registered = false;
                closeSocket();
                phoneOnline = false;
                if (listener != null) listener.onStatus(false, false, "中继已断开");
            }
            if (!running) break;
            try { Thread.sleep(delay); delay = Math.min(60000L,delay*2); } catch (InterruptedException ie) { break; }
        }
    }

    /** 解析中继转发的帧：控制帧本地处理，业务帧喂给 FrameCb。 */
    private void onMessage(String text) {
        try {
            JSONObject o = new JSONObject(text);
            String t = o.optString("t");
            if ("peer".equals(t)) {
                phoneOnline = o.optBoolean("online", false);
                if (listener != null) listener.onStatus(isConnected(), phoneOnline,
                        phoneOnline ? "手机已接入，可开始体感" : "手机断开，等待重连");
                return;
            }
            if ("registered".equals(t)) {
                registered = true;
                phoneOnline = o.optInt("phones",0)>0;
                if (listener != null) listener.onStatus(true,phoneOnline,"已连接中继");
                return;
            }
            if ("joined".equals(t)) return; // 回执，忽略
            if ("ping".equals(t) && cb == null) return;
            lastFrameAt = SystemClock.elapsedRealtime();
            if (cb == null) return;

            if ("hello".equals(t)) {
                cb.onClient("网页体感 · " + o.optString("app", "?") + " v" + o.optString("ver", "?"));
                cb.onHello();
            } else if ("ping".equals(t)) {
                long c = o.optLong("c");
                JSONObject pong = new JSONObject();
                pong.put("t", "pong"); pong.put("c", c);
                pong.put("s", lastFrameAt); pong.put("s2", SystemClock.elapsedRealtime());
                sendText(pong.toString());
            } else if ("reqcards".equals(t)) {
                cb.onReqCards();
            } else if ("sel".equals(t)) {
                cb.onSelect(o.optString("src", "PHONE"), o.optInt("coach", 0), o.optInt("pid", 0),
                        o.optString("name", ""), o.optInt("color", 0), o.optString("avatar", ""),
                        o.optString("cardId", ""));
            } else if ("k".equals(t)) {
                cb.onKey(o.optString("src", "PHONE"), o.optInt("pid", 0), o.optInt("kc", 0), o.optInt("a", 1));
            } else if ("m".equals(t)) {
                long ts = o.optLong("ts", SystemClock.elapsedRealtime());
                cb.onFrame(o.optString("src", "PHONE"), 0, o.optInt("pid", 0), ts,
                        (float) o.optDouble("gx", 0), (float) o.optDouble("gy", 0), (float) o.optDouble("gz", 0),
                        (float) o.optDouble("ax", 0), (float) o.optDouble("ay", 0), (float) o.optDouble("az", 0));
            } else if ("hr".equals(t)) {
                int bpm = o.optInt("bpm", 0);
                if (bpm > 0) cb.onHeartRate(bpm, o.optInt("pid", 0));
            } else if ("cardsync".equals(t)) {
                String cards = o.optString("cards", "");
                if (!cards.isEmpty()) cb.onCardsSync(cards);
            } else if ("carddel".equals(t)) {
                String id = o.optString("id", "");
                if (!id.isEmpty()) cb.onCardDel(id);
            } else if ("bind".equals(t)) {
                cb.onBind(o.optString("key", ""), o.optInt("pid", 0), o.optString("cardId", ""),
                        o.optString("name", ""), o.optInt("color", 0), o.optString("avatar", ""));
            } else if ("pads".equals(t)) {
                cb.onPads(o.optString("list", "[]"));
            }
        } catch (Exception ignored) {}
    }

    /** 电视主动推帧给手机（经中继转发）。 */
    public void push(JSONObject o) {
        if (o == null) return;
        sendText(o.toString());
    }

    public void pushCards(String cardsJson) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "cardspush"); o.put("cards", cardsJson == null ? "" : cardsJson);
            push(o);
        } catch (Exception ignored) {}
    }

    private void sendText(String text) {
        synchronized (writeLock) {
            if (out == null) return;
            try { sendFrame(out, 0x1, text.getBytes(StandardCharsets.UTF_8)); }
            catch (Exception ignored) {}
        }
    }

    private void closeSocket() {
        synchronized (writeLock) {
            if (out != null) { try { out.close(); } catch (Exception ignored) {} out = null; }
            if (socket != null) { try { socket.close(); } catch (Exception ignored) {} socket = null; }
        }
    }

    // ===== SPKI pin：只信任 relay.invalid 这张叶证书公钥 =====
    private static SSLSocketFactory pinnedFactory() {
        try {
            byte[] der = Base64.decode(PIN_PUB_B64, Base64.DEFAULT);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            ECPublicKey pinKey = (ECPublicKey) java.security.KeyFactory.getInstance("EC")
                    .generatePublic(new java.security.spec.X509EncodedKeySpec(der));
            final ECPublicKey finalPin = pinKey;
            TrustManager[] tms = new TrustManager[]{new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType)
                        throws java.security.cert.CertificateException {
                    if (chain == null || chain.length == 0) throw new java.security.cert.CertificateException("empty chain");
                    // 校验叶证书公钥是否等于 pin（链里任一张匹配也可，兼容中间证书轮换）
                    for (X509Certificate c : chain) {
                        try {
                            if (c.getPublicKey().equals(finalPin)) return;
                        } catch (Exception ignored) {}
                    }
                    throw new java.security.cert.CertificateException("pubkey pin mismatch");
                }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }};
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tms, new java.security.SecureRandom());
            return ctx.getSocketFactory();
        } catch (Throwable t) {
            Log.w(TAG, "pinFactory: " + t.getMessage());
            return null; // 回退系统默认
        }
    }

    // ===== WebSocket 帧编解码（与 JdBandServer 同源，客户端发帧带 mask） =====
    private byte[] readFrame(InputStream in, OutputStream out) throws IOException {
        int b0 = in.read(); if (b0 < 0) return null;
        int b1 = in.read(); if (b1 < 0) return null;
        int opcode = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        long len = b1 & 0x7F;
        if (len == 126) len = ((long) in.read() << 8) | in.read();
        else if (len == 127) { len = 0; for (int i = 0; i < 8; i++) len = (len << 8) | in.read(); }
        if (len < 0 || len > 4 * 1024 * 1024) return null;
        byte[] mask = null;
        if (masked) { mask = new byte[4]; readFully(in, mask); }
        byte[] payload = new byte[(int) len];
        readFully(in, payload);
        if (mask != null) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
        if (opcode == 0x8) return null;
        if (opcode == 0x9) { sendFrame(out, 0xA, payload); return new byte[0]; } // ping→pong
        if (opcode == 0xA) return new byte[0];
        return payload;
    }

    private void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new IOException("eof");
            off += n;
        }
    }

    private void sendFrame(OutputStream out, int opcode, byte[] payload) throws IOException {
        int n = payload.length;
        out.write(0x80 | opcode); // FIN + opcode
        byte[] mask = new byte[4];
        new java.security.SecureRandom().nextBytes(mask);
        if (n < 126) out.write(0x80 | n);
        else if (n < 65536) { out.write(0x80 | 126); out.write(n >> 8); out.write(n & 0xFF); }
        else { out.write(0x80 | 127); for (int i = 7; i >= 0; i--) out.write((n >>> (8 * i)) & 0xFF); }
        out.write(mask);
        for (int i = 0; i < n; i++) out.write(payload[i] ^ mask[i & 3]);
        out.flush();
    }
}

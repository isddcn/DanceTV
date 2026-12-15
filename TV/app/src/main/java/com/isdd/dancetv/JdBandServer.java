package com.isdd.dancetv;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509KeyManager;

/**
 * 小米手环（第三方舞力全开控制器 App）体感接入服务端。
 *
 * 原理：小米 App 扫码得到 jd.ubicdn.com/mp?ip=&port= 后：
 *   1) PinnedTls.observe(host, port) 以"信任任意证书"连上游戏端，现场读取证书 SHA-256 指纹；
 *   2) PinnedTls.client(host, 指纹) 用该指纹 pin 住正式连接；
 *   3) 连 wss://host:port/xiaomi，走 JD 协议握手，之后发 JD_PhoneScoringData.accelData。
 * 所以游戏端只需提供一个自签 TLS 证书的 WebSocket 服务即可，不需要拿到任何私钥。
 *
 * 帧格式（反编译确认）：
 *   - 手机发过来：{"root":{"__class":...}}  —— 带 root 包装（GameProtocol.send 包装）
 *   - 我们发过去：{"__class":...}            —— 裸帧（GameProtocol.receive 直接 getString("__class")）
 */
public final class JdBandServer {
    public static final int PORT = 8080;
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    /** 手环 jerk（相邻采样加速度差，单位 G）→ 等效角速度倍率，用于复用 onGameFrame 的 SHAKE_ON 门控。 */
    private static final float JERK_SCALE = 3.2f;

    public interface Callback {
        void onBandConnected(int bandId);
        void onBandDisconnected(int bandId);
        /** mags：本次帧内每次采样的挥动强度（已乘倍率，直接当角速度模长喂 onGameFrame）。 */
        void onBandAccel(int bandId, float[] mags);
        void onBandKey(int bandId, String identifier);
    }

    private final Context ctx;
    private final Callback cb;
    private final AtomicInteger bandIds = new AtomicInteger(0);
    private volatile boolean running;
    private SSLServerSocket server;
    private Thread acceptThread;
    private final List<SSLSocket> clients = new ArrayList<>();

    public JdBandServer(Context ctx, Callback cb) {
        this.ctx = ctx.getApplicationContext();
        this.cb = cb;
    }

    public boolean isRunning() { return running; }

    public synchronized void start() {
        if (running) return;
        try {
            SSLContext ssl = buildSslContext();
            SSLServerSocketFactory f = ssl.getServerSocketFactory();
            server = (SSLServerSocket) f.createServerSocket(PORT, 50, null);
            server.setReuseAddress(true);
            running = true;
            acceptThread = new Thread(this::acceptLoop, "jdband-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
        } catch (Exception e) {
            running = false;
            throw new IllegalStateException("JdBandServer start failed: " + e, e);
        }
    }

    public synchronized void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        server = null;
        synchronized (clients) {
            for (SSLSocket s : clients) { try { s.close(); } catch (Exception ignored) {} }
            clients.clear();
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final SSLSocket s = (SSLSocket) server.accept();
                s.setSoTimeout(8000);
                synchronized (clients) { clients.add(s); }
                Thread t = new Thread(() -> handle(s), "jdband-client");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (!running) break;
            }
        }
    }

    /** 每个连接的状态：加速度 jerk 需要跨帧记住上一次采样。 */
    private static final class ConnState {
        double px, py, pz;
        boolean hasPrev;
    }

    private void handle(SSLSocket s) {
        final int bandId = bandIds.getAndIncrement();
        try {
            s.startHandshake();
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line, key = null;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty()) break;
                String low = line.toLowerCase(Locale.ROOT);
                if (low.startsWith("sec-websocket-key:")) {
                    key = line.substring(line.indexOf(':') + 1).trim();
                }
            }
            if (key == null) return; // observe() 探测连接：只握手取证书，不发 HTTP 升级，直接关

            String accept;
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-1");
                byte[] hash = md.digest((key + GUID).getBytes(StandardCharsets.US_ASCII));
                accept = Base64.encodeToString(hash, Base64.NO_WRAP);
            } catch (Exception e) {
                return;
            }
            OutputStream out = s.getOutputStream();
            String resp = "HTTP/1.1 101 Switching Protocols\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            s.setSoTimeout(0); // WebSocket 长连接，读超时关掉
            cb.onBandConnected(bandId);

            InputStream in = s.getInputStream();
            ConnState st = new ConnState();
            while (running) {
                byte[] payload = readFrame(in, out);
                if (payload == null) break;
                String text = new String(payload, StandardCharsets.UTF_8);
                onMessage(text, bandId, out, st);
            }
        } catch (Exception ignored) {
        } finally {
            cb.onBandDisconnected(bandId);
            synchronized (clients) { clients.remove(s); }
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    /** 读一帧 WebSocket：兼容带 mask 的客户端帧，自动回 pong、处理 close。返回 null 表示连接结束。 */
    private byte[] readFrame(InputStream in, OutputStream out) throws IOException {
        int b0 = in.read();
        if (b0 < 0) return null;
        int b1 = in.read();
        if (b1 < 0) return null;
        int opcode = b0 & 0x0F;
        boolean masked = (b1 & 0x80) != 0;
        long len = b1 & 0x7F;
        if (len == 126) {
            len = ((long) in.read() << 8) | in.read();
        } else if (len == 127) {
            len = 0;
            for (int i = 0; i < 8; i++) len = (len << 8) | in.read();
        }
        if (len < 0 || len > 4 * 1024 * 1024) return null;
        byte[] mask = null;
        if (masked) {
            mask = new byte[4];
            readFully(in, mask);
        }
        byte[] payload = new byte[(int) len];
        readFully(in, payload);
        if (mask != null) {
            for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
        }
        if (opcode == 0x8) return null; // close
        if (opcode == 0x9) { sendFrame(out, 0xA, payload); return new byte[0]; } // ping → pong
        if (opcode == 0xA) return new byte[0]; // pong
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
        out.write(0x80 | opcode);
        if (n < 126) {
            out.write(n);
        } else if (n < 65536) {
            out.write(126); out.write(n >> 8); out.write(n & 0xFF);
        } else {
            out.write(127);
            for (int i = 7; i >= 0; i--) out.write((n >>> (8 * i)) & 0xFF);
        }
        out.write(payload);
        out.flush();
    }

    private void sendText(OutputStream out, String text) throws IOException {
        sendFrame(out, 0x1, text.getBytes(StandardCharsets.UTF_8));
    }

    private void onMessage(String text, int bandId, OutputStream out, ConnState st) {
        try {
            JSONObject root = new JSONObject(text);
            JSONObject msg = root.optJSONObject("root");
            if (msg == null) msg = root;
            String cls = msg.optString("__class", "");

            if ("JD_PhoneDataCmdHandshakeHello".equals(cls)) {
                // 握手：连续下发四帧。phoneID 用 bandId 区分多个手环。
                sendText(out, "{\"__class\":\"JD_PhoneDataCmdHandshakeContinue\"}");
                sendText(out, "{\"__class\":\"JD_PhoneDataCmdSync\",\"phoneID\":" + bandId + "}");
                sendText(out, "{\"__class\":\"JD_PhoneDataCmdSyncEnd\",\"phoneID\":" + bandId + "}");
                sendText(out, "{\"__class\":\"JD_EnableAccelValuesSending_ConsoleCommandData\"}");
            } else if ("JD_PhoneScoringData".equals(cls)) {
                JSONArray arr = msg.optJSONArray("accelData");
                if (arr == null || arr.length() == 0) return;
                ArrayList<Float> mags = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONArray triple = arr.optJSONArray(i);
                    if (triple == null || triple.length() < 3) continue;
                    double x = triple.optDouble(0, 0), y = triple.optDouble(1, 0), z = triple.optDouble(2, 0);
                    if (st.hasPrev) {
                        double dx = x - st.px, dy = y - st.py, dz = z - st.pz;
                        mags.add((float) (Math.sqrt(dx * dx + dy * dy + dz * dz) * JERK_SCALE));
                    }
                    st.px = x; st.py = y; st.pz = z; st.hasPrev = true;
                }
                if (!mags.isEmpty()) {
                    float[] outMag = new float[mags.size()];
                    for (int i = 0; i < mags.size(); i++) outMag[i] = mags.get(i);
                    cb.onBandAccel(bandId, outMag);
                }
            } else if ("JD_Custom_PhoneCommandData".equals(cls)) {
                cb.onBandKey(bandId, msg.optString("identifier", ""));
            } else if ("JD_Pause_PhoneCommandData".equals(cls)) {
                cb.onBandKey(bandId, "PAUSE");
            }
        } catch (Exception ignored) {
            // 单帧坏 JSON 不应打断整个连接
        }
    }

    private SSLContext buildSslContext() throws Exception {
        PrivateKey priv = KeyFactory.getInstance("RSA").generatePrivate(
                new PKCS8EncodedKeySpec(Base64.decode(readAsset("jd_band_key.b64"), Base64.DEFAULT)));
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate cert = (X509Certificate) cf.generateCertificate(
                new ByteArrayInputStream(Base64.decode(readAsset("jd_band_cert.b64"), Base64.DEFAULT)));
        X509KeyManager km = new X509KeyManager() {
            @Override public String[] getClientAliases(String keyType, Principal[] issuers) { return null; }
            @Override public String chooseClientAlias(String[] keyType, Principal[] issuers, java.net.Socket socket) { return null; }
            @Override public String[] getServerAliases(String keyType, Principal[] issuers) { return new String[]{"jd"}; }
            @Override public String chooseServerAlias(String keyType, Principal[] issuers, java.net.Socket socket) { return "jd"; }
            @Override public X509Certificate[] getCertificateChain(String alias) { return new X509Certificate[]{cert}; }
            @Override public PrivateKey getPrivateKey(String alias) { return priv; }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(new KeyManager[]{km}, null, new SecureRandom());
        return ctx;
    }

    private String readAsset(String name) throws IOException {
        InputStream in = ctx.getAssets().open(name);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return new String(bo.toByteArray(), StandardCharsets.UTF_8).trim();
    }
}

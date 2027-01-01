package com.isdd.dancetv;

import android.content.Context;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 网页体感服务：手机浏览器扫码打开本页面，走 WebSocket 推帧，接入与原生体感端完全相同的回调。
 *
 * 端口 8899：
 *   GET /            → 返回 assets/webmotion.html（体感控制页）
 *   GET /ws (Upgrade) → WebSocket：接收 hello/ping/m/sel/k/hr/reqcards 等帧，
 *                        解析后调用 {@link MotionServer.FrameCb}——与 8898 原生链路共用同一实例。
 *
 * 这样网页体感天然复用已定稿的判定/名牌/绑卡/时钟对齐逻辑，TV 端判定代码零改动。
 * WebSocket 帧编解码与 {@link JdBandServer} 同源（都是手写 RFC6455，无第三方依赖）。
 */
public final class WebMotionServer {
    private static final String TAG = "WebMotionServer";
    public static final int PORT = 8899;
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private final Context ctx;
    private final MotionServer.FrameCb cb;
    private volatile boolean running = false;
    private ServerSocket server;
    private Thread acceptThread;
    private final List<Socket> clients = new ArrayList<>();
    private byte[] pageBytes;

    public WebMotionServer(Context c, MotionServer.FrameCb cb) {
        this.ctx = c.getApplicationContext();
        this.cb = cb;
    }

    public boolean isRunning() { return running && server != null && !server.isClosed(); }
    public boolean hasClient() { synchronized (clients) { return !clients.isEmpty(); } }

    public synchronized void start() {
        if (running) return;
        pageBytes = loadPage();
        Thread t = new Thread(() -> {
            try {
                server = new ServerSocket(PORT);
                server.setReuseAddress(true);
                running = true;
                Log.i(TAG, "listening on " + PORT);
                while (running) {
                    try {
                        final Socket s = server.accept();
                        synchronized (clients) { clients.add(s); }
                        Thread ct = new Thread(() -> handle(s), "webmotion-client");
                        ct.setDaemon(true);
                        ct.start();
                    } catch (Exception e) { if (!running) break; }
                }
            } catch (Exception e) {
                Log.w(TAG, "listen: " + e.getMessage());
                running = false;
            }
        }, "webmotion-accept");
        t.setDaemon(true);
        t.start();
    }

    public synchronized void stop() {
        running = false;
        if (server != null) { try { server.close(); } catch (Exception ignored) {} server = null; }
        synchronized (clients) {
            for (Socket s : clients) { try { s.close(); } catch (Exception ignored) {} }
            clients.clear();
        }
        if (acceptThread != null) { acceptThread.interrupt(); acceptThread = null; }
    }

    private byte[] loadPage() {
        try {
            InputStream is = ctx.getAssets().open("webmotion.html");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            is.close();
            return bos.toByteArray();
        } catch (Exception e) {
            Log.w(TAG, "loadPage: " + e.getMessage());
            return "<html><body style='font-family:sans-serif;padding:24px'>体感页面加载失败，请重装 APK。</body></html>"
                    .getBytes(StandardCharsets.UTF_8);
        }
    }

    private void handle(Socket s) {
        try {
            s.setTcpNoDelay(true);
            s.setSoTimeout(10000);
            InputStream in = s.getInputStream();
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.ISO_8859_1));
            // 请求首行
            String req = r.readLine();
            if (req == null) { s.close(); return; }
            String[] parts = req.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String target = parts.length > 1 ? parts[1] : "/";
            // headers
            boolean upgrade = false;
            String key = null;
            String hdr;
            while ((hdr = r.readLine()) != null && !hdr.isEmpty()) {
                String low = hdr.toLowerCase(Locale.ROOT);
                if (low.startsWith("upgrade:")) upgrade = low.contains("websocket");
                else if (low.startsWith("sec-websocket-key:")) key = hdr.substring(hdr.indexOf(':') + 1).trim();
            }
            OutputStream out = s.getOutputStream();
            if (upgrade && key != null) {
                doWebSocket(s, in, out, key);
            } else if ("GET".equals(method) && ("/".equals(target) || target.startsWith("/index"))) {
                byte[] page = pageBytes != null ? pageBytes : loadPage();
                String head = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
                        + "Content-Length: " + page.length + "\r\nCache-Control: no-store\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(head.getBytes(StandardCharsets.US_ASCII));
                out.write(page);
                out.flush();
            } else {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }
        } catch (Exception ignored) {
        } finally {
            synchronized (clients) { clients.remove(s); }
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private void doWebSocket(Socket s, InputStream in, OutputStream out, String key) throws IOException {
        String accept;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] hash = md.digest((key + GUID).getBytes(StandardCharsets.US_ASCII));
            accept = Base64.encodeToString(hash, Base64.NO_WRAP);
        } catch (Exception e) {
            return;
        }
        String resp = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        s.setSoTimeout(0);
        if (cb != null) cb.onClient("网页体感已连接");

        while (running) {
            byte[] payload = readFrame(in, out);
            if (payload == null) break;
            String text = new String(payload, StandardCharsets.UTF_8);
            if (text.isEmpty()) continue;
            onMessage(text, out);
        }
    }

    /** 解析一帧 JSON，映射到与 MotionServer 相同的 FrameCb。 */
    private void onMessage(String text, OutputStream out) {
        try {
            JSONObject o = new JSONObject(text);
            String t = o.optString("t");
            if ("hello".equals(t)) {
                if (cb != null) { cb.onClient("网页体感 · " + o.optString("app", "?") + " v" + o.optString("ver", "?")); cb.onHello(); }
            } else if ("ping".equals(t)) {
                long c = o.optLong("c");
                long s1 = SystemClock.elapsedRealtime();
                long s2 = SystemClock.elapsedRealtime();
                JSONObject pong = new JSONObject();
                pong.put("t", "pong"); pong.put("c", c); pong.put("s", s1); pong.put("s2", s2);
                sendText(out, pong.toString());
            } else if ("reqcards".equals(t)) {
                if (cb != null) cb.onReqCards();
            } else if ("sel".equals(t)) {
                String src = o.optString("src", "PHONE");
                int coach = o.optInt("coach", 0);
                int pid = o.optInt("pid", 0);
                String name = o.optString("name", "");
                int color = o.optInt("color", 0);
                String avatar = o.optString("avatar", "");
                String cardId = o.optString("cardId", "");
                if (cb != null) cb.onSelect(src, coach, pid, name, color, avatar, cardId);
            } else if ("k".equals(t)) {
                String src = o.optString("src", "PHONE");
                int pid = o.optInt("pid", 0);
                int kc = o.optInt("kc", 0);
                int action = o.optInt("a", 1);
                if (cb != null) cb.onKey(src, pid, kc, action);
            } else if ("m".equals(t)) {
                String src = o.optString("src", "PHONE");
                int pid = o.optInt("pid", 0);
                long ts = o.optLong("ts", SystemClock.elapsedRealtime());
                float gx = (float) o.optDouble("gx", 0), gy = (float) o.optDouble("gy", 0), gz = (float) o.optDouble("gz", 0);
                float ax = (float) o.optDouble("ax", 0), ay = (float) o.optDouble("ay", 0), az = (float) o.optDouble("az", 0);
                if (cb != null) cb.onFrame(src, 0, pid, ts, gx, gy, gz, ax, ay, az);
            } else if ("hr".equals(t)) {
                int bpm = o.optInt("bpm", 0);
                int pid = o.optInt("pid", 0);
                if (cb != null && bpm > 0) cb.onHeartRate(bpm, pid);
            } else if ("cardsync".equals(t)) {
                String cards = o.optString("cards", "");
                if (cb != null && !cards.isEmpty()) cb.onCardsSync(cards);
            } else if ("carddel".equals(t)) {
                String id = o.optString("id", "");
                if (cb != null && !id.isEmpty()) cb.onCardDel(id);
            } else if ("bind".equals(t)) {
                String key = o.optString("key", "");
                int pid = o.optInt("pid", 0);
                String cardId = o.optString("cardId", "");
                String name = o.optString("name", "");
                int color = o.optInt("color", 0);
                String avatar = o.optString("avatar", "");
                if (cb != null) cb.onBind(key, pid, cardId, name, color, avatar);
            } else if ("pads".equals(t)) {
                if (cb != null) cb.onPads(o.optString("list", "[]"));
            }
        } catch (Exception ignored) {}
    }

    /** 把卡库/正在播放/UI 状态等服务端帧推给所有网页客户端（与原生 MotionServer.broadcast 对应）。 */
    public void push(JSONObject o) {
        final String text = o == null ? "" : o.toString();
        if (text.isEmpty()) return;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "webmotion-push"); t.setDaemon(true); return t;
        });
        try {
            pool.execute(() -> {
                synchronized (clients) {
                    for (Socket s : clients) {
                        try { sendText(s.getOutputStream(), text); } catch (Exception ignored) {}
                    }
                }
            });
        } finally {
            pool.shutdown();
        }
    }

    public void pushCards(String cardsJson) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "cardspush");
            o.put("cards", cardsJson == null ? "" : cardsJson);
            push(o);
        } catch (Exception ignored) {}
    }

    // ===== WebSocket 帧编解码（与 JdBandServer 同源） =====

    private byte[] readFrame(InputStream in, OutputStream out) throws IOException {
        int b0 = in.read();
        if (b0 < 0) return null;
        int b1 = in.read();
        if (b1 < 0) return null;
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
        if (opcode == 0x9) { sendFrame(out, 0xA, payload); return new byte[0]; }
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

    private void sendText(OutputStream out, String text) throws IOException {
        sendFrame(out, 0x1, text.getBytes(StandardCharsets.UTF_8));
    }

    private void sendFrame(OutputStream out, int opcode, byte[] payload) throws IOException {
        int n = payload.length;
        out.write(0x80 | opcode);
        if (n < 126) out.write(n);
        else if (n < 65536) { out.write(126); out.write(n >> 8); out.write(n & 0xFF); }
        else { out.write(127); for (int i = 7; i >= 0; i--) out.write((n >>> (8 * i)) & 0xFF); }
        out.write(payload);
        out.flush();
    }
}

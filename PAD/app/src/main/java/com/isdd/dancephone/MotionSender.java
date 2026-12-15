package com.isdd.dancephone;

import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * 手机 -> 电视的体感推流客户端。
 * TCP 长连接，每行一个 JSON 帧。内置 ping-pong 时钟对齐，发出的帧 ts 已换算到电视时钟基准。
 */
public final class MotionSender {
    private static final String TAG = "MotionSender";
    public static final int DEFAULT_PORT = 8898;

    public interface Listener {
        void onConnected();
        void onDisconnected(String reason);
        void onClock(long offsetMs, long rttMs);
        /** 电视推来的「正在播放」：title/artist/version 为空表示停止播放；coverB64 为 2:1 JPEG base64（可为空）。 */
        void onNowPlaying(String title, String artist, String version, String coverB64);
    }

    private final String host;
    private final int port;
    private final Listener listener;
    private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(512);

    private volatile boolean running = false;
    private volatile long clockOffsetMs = 0;   // 电视时钟 - 手机时钟
    private volatile long lastRttMs = -1;
    // 已选角色快照：连接建立/重连后自动补发，避免选角早于连接时丢帧。
    // key = src + ":" + pid（PHONE 固定 pid=0；PAD 用 deviceId）
    private final java.util.LinkedHashMap<String, int[]> selections = new java.util.LinkedHashMap<>();
    private Socket socket;
    private BufferedWriter writer;
    private Thread worker;

    public MotionSender(String host, Listener listener) {
        this(host, DEFAULT_PORT, listener);
    }

    public MotionSender(String host, int port, Listener listener) {
        this.host = host;
        this.port = port;
        this.listener = listener;
    }

    public void start() {
        if (running) return;
        running = true;
        worker = new Thread(this::loop, "motion-sender");
        worker.start();
    }

    public void stop() {
        running = false;
        closeSocket();
        if (worker != null) { worker.interrupt(); worker = null; }
        queue.clear();
    }

    public boolean isConnected() {
        return running && socket != null && socket.isConnected() && !socket.isClosed();
    }

    public long getOffsetMs() { return clockOffsetMs; }
    public long getRttMs() { return lastRttMs; }

    private void loop() {
        while (running) {
            try {
                Socket s = new Socket();
                s.connect(new InetSocketAddress(host, port), 4000);
                s.setTcpNoDelay(true);
                socket = s;
                writer = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), "UTF-8"));
                BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
                Log.i(TAG, "connected " + host + ":" + port);
                if (listener != null) listener.onConnected();
                queue.clear();
                sendHello();
                sendAllSelections();

                // 读线程：只处理电视回的 pong，做时钟对齐
                Thread rt = new Thread(() -> readLoop(reader), "motion-reader");
                rt.setDaemon(true);
                rt.start();

                // 写循环：把队列里的帧写出去，周期性 ping
                long lastPing = 0;
                while (running && !s.isClosed()) {
                    String line = queue.poll();
                    if (line == null) {
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastPing > 2000) { sendPing(); lastPing = now; }
                        try { Thread.sleep(5); } catch (InterruptedException ie) { break; }
                        continue;
                    }
                    writer.write(line);
                    writer.newLine();
                    writer.flush();
                }
            } catch (Exception e) {
                Log.w(TAG, "loop: " + e.getMessage());
            } finally {
                closeSocket();
            }
            if (listener != null) listener.onDisconnected("连接中断，2 秒后重连");
            try { Thread.sleep(2000); } catch (InterruptedException ie) { break; }
        }
    }

    private void readLoop(BufferedReader reader) {
        try {
            String line;
            while (running && (line = reader.readLine()) != null) {
                try {
                    JSONObject o = new JSONObject(line);
                    if ("pong".equals(o.optString("t"))) {
                        long c = o.optLong("c");
                        long s1 = o.optLong("s");
                        long s2 = o.optLong("s2");
                        long t3 = SystemClock.elapsedRealtime();
                        long off = ((s1 - c) + (s2 - t3)) / 2;
                        long rtt = (t3 - c) - (s2 - s1);
                        clockOffsetMs = off;
                        lastRttMs = rtt;
                        if (listener != null) listener.onClock(off, rtt);
                    } else if ("np".equals(o.optString("t"))) {
                        String title = o.optString("title", "");
                        String artist = o.optString("artist", "");
                        String version = o.optString("version", "");
                        String cover = o.optString("cover", "");
                        if (listener != null) listener.onNowPlaying(title, artist, version, cover);
                    }
                } catch (Exception ignored) {}
            }
        } catch (IOException ignored) {}
    }

    private void closeSocket() {
        if (writer != null) { try { writer.close(); } catch (Exception ignored) {} writer = null; }
        if (socket != null) { try { socket.close(); } catch (Exception ignored) {} socket = null; }
    }

    private void offer(JSONObject o) {
        if (!isConnected()) return;
        if (queue.size() > 400) queue.poll();
        queue.offer(o.toString());
    }

    private void sendHello() {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "hello");
            o.put("app", "DancePhone");
            o.put("ver", "0.1001");
            queue.offer(o.toString());
        } catch (Exception ignored) {}
    }

    private void sendPing() {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "ping");
            o.put("c", SystemClock.elapsedRealtime());
            queue.offer(o.toString());
        } catch (Exception ignored) {}
    }

    /** 选角/改选/取消一帧。coach: 0/1；取消传 -1。src: PHONE/PAD；pid: 手柄 deviceId。 */
    public void sendSelect(String src, int coach, int pid) {
        String key = src + ":" + pid;
        if (coach < 0) selections.remove(key);
        else selections.put(key, new int[]{coach});
        JSONObject o = new JSONObject();
        try {
            o.put("t", "sel");
            o.put("src", src);
            o.put("coach", coach);
            o.put("pid", pid);
            o.put("name", "");
        } catch (Exception ignored) { return; }
        offer(o);
    }

    /** 连接建立后把所有已选角色补发给电视。 */
    private void sendAllSelections() {
        synchronized (selections) {
            for (java.util.Map.Entry<String, int[]> e : selections.entrySet()) {
                String[] parts = e.getKey().split(":");
                sendSelect(parts[0], e.getValue()[0], Integer.parseInt(parts[1]));
            }
        }
    }

    /**
     * 透传手柄/手机原始按键给电视。电视端做按键绑定学习、把手柄当遥控器用。
     * src: PHONE/PAD；pid: 手柄 deviceId（手机固定 0）；kc: Android keycode。
     * action 传入 Android 原生值（ACTION_DOWN=0 / ACTION_UP=1），这里转成电视端约定：a=1 按下 / 0 抬起。
     */
    public void sendKey(String src, int pid, int kc, int action) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "k");
            o.put("src", src);
            o.put("pid", pid);
            o.put("kc", kc);
            o.put("a", action == android.view.KeyEvent.ACTION_DOWN ? 1 : 0);
            offer(o);
        } catch (Exception ignored) {}
    }

    /**
     * 陀螺仪数据透传。手机不决定角色（coach 由电视选角后按 src+pid 分配），这里只发来源与原始数值。
     * tsPhone: 手机采样时刻(elapsedRealtime)；gyro rad/s；accel m/s²
     */
    public void sendFrame(String src, int padId, long tsPhone,
                          float gx, float gy, float gz, float ax, float ay, float az) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "m");
            o.put("src", src);
            o.put("pid", padId);
            o.put("ts", tsPhone + clockOffsetMs);
            o.put("gx", gx); o.put("gy", gy); o.put("gz", gz);
            o.put("ax", ax); o.put("ay", ay); o.put("az", az);
            offer(o);
        } catch (Exception ignored) {}
    }
}

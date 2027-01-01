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
        /** 电视换玩家档案后回传：手机更新该手柄的本地绑定，避免下次按键把旧卡同步回去。 */
        void onBindBack(String key, int pid, String cardId);
        /** 电视下发卡库（电视是主库）：手机照此覆盖本地卡库并显示。 */
        void onCardsFromTv(String cardsJson);
        /** 电视进选角页主动请求手柄名单：手机应立即强制重发，兜底名单帧丢失导致名牌不显示。 */
        default void onRequestPads() {}
        default void onCameraPhase(int phase, int token) {}
        default void onCameraAvailable(boolean available) {}
        /** 电视当前 UI 状态：遥控页据此显示功能键当前功能、隐藏无效键。
         *  ★房间2.0：roomSong=房间歌曲页，roomHost=房主——玩家隐藏确认键。 */
        default void onUiState(int page, int sortMode, boolean desc, boolean sportOn, boolean pkReady, boolean fav,
                               boolean multiGroup, boolean roomSong, boolean roomHost, boolean roomSel) {}
    }

    private final String host;
    private final int port;
    private final Listener listener;
    private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(512);

    private volatile boolean running = false;
    private volatile long clockOffsetMs = 0;   // 电视时钟 - 手机时钟
    private volatile long lastRttMs = -1;
    private volatile long lastCameraAck;
    // 已选角色快照：连接建立/重连后自动补发，避免选角早于连接时丢帧。
    // key = src + ":" + pid（PHONE 固定 pid=0；PAD 用 deviceId），value = {coach, cardId, name, color, avatar}
    private final java.util.LinkedHashMap<String, JSONObject> selections = new java.util.LinkedHashMap<>();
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
    public boolean hasRecentCameraAck() { return lastCameraAck > 0 && SystemClock.elapsedRealtime() - lastCameraAck < 2500; }
    /** 当前连接目标 IP（玩家档案页据此校验是否连到了首页填的地址）。 */
    public String getHost() { return host; }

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
                queue.clear();
                sendHello();
                sendAllSelections();
                // 连接真正就绪后再回调：此时 offer() 入队的帧不会再被 queue.clear() 冲掉。
                // 手机端在 onConnected 里补发卡库，电视卡库才能与手机 cardId 对齐。
                if (listener != null) listener.onConnected();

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
                        // Embedded game and controller share the same elapsedRealtime epoch.
                        if ("127.0.0.1".equals(host)) off=0;
                        clockOffsetMs = off;
                        lastRttMs = rtt;
                        if (listener != null) listener.onClock(off, rtt);
                    } else if ("camera_phase".equals(o.optString("t"))) {
                        if (listener != null) { listener.onCameraPhase(o.optInt("phase"), o.optInt("token")); listener.onCameraAvailable(o.optBoolean("available",false)); }
                    } else if ("camera_ack".equals(o.optString("t"))) {
                        lastCameraAck = SystemClock.elapsedRealtime();
                    } else if ("np".equals(o.optString("t"))) {
                        String title = o.optString("title", "");
                        String artist = o.optString("artist", "");
                        String version = o.optString("version", "");
                        String cover = o.optString("cover", "");
                        if (listener != null) listener.onNowPlaying(title, artist, version, cover);
                    } else if ("bindback".equals(o.optString("t"))) {
                        String key = o.optString("key", "");
                        int pid = o.optInt("pid", 0);
                        String cardId = o.optString("cardId", "");
                        if (listener != null) listener.onBindBack(key, pid, cardId);
                    } else if ("cardspush".equals(o.optString("t"))) {
                        String cards = o.optString("cards", "");
                        if (listener != null) listener.onCardsFromTv(cards);
                    } else if ("reqpads".equals(o.optString("t"))) {
                        // TV 进选角页主动拉取名单：立即强制重发，兜底启动竞态/半开导致的漏发。
                        if (listener != null) listener.onRequestPads();
                    } else if ("ui".equals(o.optString("t"))) {
                        if (listener != null) listener.onUiState(o.optInt("page", 0),
                                o.optInt("sort", 0), o.optInt("desc", 0) == 1,
                                o.optInt("sport", 0) == 1, o.optInt("pk", 0) == 1,
                                o.optInt("fav", 0) == 1, o.optInt("multi", 0) == 1,
                                o.optInt("roomSong", 0) == 1, o.optInt("roomHost", 0) == 1,
                                o.optInt("roomSel", 0) == 1);
                    }
                } catch (Exception ignored) {}
            }
        } catch (IOException ignored) {}
        finally {
            // 读线程结束说明对端已关闭（TV 重启/网络中断）。必须主动关 socket，
            // 否则写循环停在半开连接上不抛错、永远不重连 → 名单/体感帧一直发不出去。
            closeSocket();
        }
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

    /** 选角/改选/取消一帧。coach: 0/1；取消传 -1。src: PHONE/PAD；pid: 手柄 deviceId。
     *  卡档案 cardId/name/color/avatar 一并带给电视，电视按指定玩家档案绑定（可空=按接入顺序）。 */
    public void sendSelect(String src, int coach, int pid,
                           String cardId, String name, int color, String avatar) {
        String key = src + ":" + pid;
        if (coach < 0) {
            synchronized (selections) { selections.remove(key); }
        } else {
            JSONObject snap = new JSONObject();
            try {
                snap.put("coach", coach);
                snap.put("cardId", cardId == null ? "" : cardId);
                snap.put("name", name == null ? "" : name);
                snap.put("color", color);
                snap.put("avatar", avatar == null ? "" : avatar);
            } catch (Exception ignored) {}
            synchronized (selections) { selections.put(key, snap); }
        }
        JSONObject o = new JSONObject();
        try {
            o.put("t", "sel");
            o.put("src", src);
            o.put("coach", coach);
            o.put("pid", pid);
            o.put("cardId", cardId == null ? "" : cardId);
            o.put("name", name == null ? "" : name);
            o.put("color", color);
            o.put("avatar", avatar == null ? "" : avatar);
        } catch (Exception ignored) { return; }
        offer(o);
    }

    public void sendSelect(String src, int coach, int pid) {
        sendSelect(src, coach, pid, "", "", 0, "");
    }

    /** 连接建立后把所有已选角色补发给电视（带卡档案）。 */
    private void sendAllSelections() {
        synchronized (selections) {
            for (java.util.Map.Entry<String, JSONObject> e : selections.entrySet()) {
                String[] parts = e.getKey().split(":");
                JSONObject s = e.getValue();
                sendSelect(parts[0], s.optInt("coach", 0), Integer.parseInt(parts[1]),
                        s.optString("cardId", ""), s.optString("name", ""),
                        s.optInt("color", 0), s.optString("avatar", ""));
            }
        }
    }

    /** 同步整份玩家档案库给电视（电视是主库，电视端按 id/名字合并，保留历史战绩）。 */
    public void sendCards(String cardsJson) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "cardsync");
            o.put("cards", cardsJson == null ? "" : cardsJson);
            offer(o);
        } catch (Exception ignored) {}
    }

    /** 主动请求电视下发卡库：电视收到回 cardspush，手机据此检测差异弹窗。连接后/点同步按钮时调用。 */
    public void sendReqCards() {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "reqcards");
            offer(o);
        } catch (Exception ignored) {}
    }

    /** 显式删除一张玩家档案：电视端只删这一张，不用整份卡库覆盖。 */
    public void sendCardDel(String cardId) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "carddel");
            o.put("id", cardId == null ? "" : cardId);
            offer(o);
        } catch (Exception ignored) {}
    }

    /** 透传心率广播（手机 BLE 采集，电视用于运动记录算平均/最高心率）。
     *  ★多人：带 pid，电视端据此把心率归到对应玩家名牌下。 */
    public void sendHeartRate(int bpm, int pid) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "hr");
            o.put("bpm", bpm);
            o.put("pid", pid);
            offer(o);
        } catch (Exception ignored) {}
    }

    /** 上报当前已连接的手柄名单（每台一个 JSON：pid/key/cardId/name/color/avatar）。
     *  电视据此在选角页给每台手柄预建一名玩家、各贴一张名牌（未认领，按确认才认领舞者）。 */
    public void sendPads(org.json.JSONArray pads) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "pads");
            o.put("list", pads == null ? new org.json.JSONArray() : pads);
            offer(o);
        } catch (Exception ignored) {}
    }

    /** 同步「手柄唯一键→玩家档案id」绑定到电视。 */
    public void sendBind(String padKey, int deviceId, String cardId,
                         String name, int color, String avatar) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "bind");
            o.put("key", padKey == null ? "" : padKey);
            o.put("pid", deviceId);
            o.put("cardId", cardId == null ? "" : cardId);
            o.put("name", name == null ? "" : name);
            o.put("color", color);
            o.put("avatar", avatar == null ? "" : avatar);
            offer(o);
        } catch (Exception ignored) {}
    }

    /** 手柄按键透传前，通知电视这台设备认领的卡（按 pid），让电视绑卡不落空。 */
    public void sendPadCard(String padKey, int deviceId, String cardId,
                            String name, int color, String avatar) {
        sendBind(padKey, deviceId, cardId, name, color, avatar);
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

    public void sendCameraReady(int token) {
        try { offer(new JSONObject().put("t", "camera_ready").put("token", token)); }
        catch (Exception ignored) {}
    }

    public void sendCameraRequest(int pid) {
        try { offer(new JSONObject().put("t","camera_request").put("pid",pid)); } catch(Exception ignored) {}
    }
    public void sendCameraRecalibrate(int pid,int token){
        try{offer(new JSONObject().put("t","camera_recalibrate").put("pid",pid).put("token",token));}
        catch(Exception ignored){}
    }

    public void sendCameraCancel(int token) {
        try { offer(new JSONObject().put("t","camera_cancel").put("token",token)); } catch(Exception ignored) {}
    }
    public void sendCameraProgress(int token,int progress,String status) {
        try { offer(new JSONObject().put("t","camera_progress").put("token",token).put("progress",progress).put("status",status)); } catch(Exception ignored) {}
    }

    public void sendPose(long tsPhone, float[][] points, float[][] world) {
        sendPose(tsPhone,points,world,"CAMERA",-1,-1,0,1f);
    }
    public void sendPose(long tsPhone, float[][] points, float[][] world,String source,int pid,int token,int state,float aspect) {
        if (!isConnected() || points == null || points.length != 33 || world == null || world.length != 33 || queue.size() > 8) return;
        try {
            org.json.JSONArray landmarks = new org.json.JSONArray();
            for (float[] point : points) {
                landmarks.put(new org.json.JSONArray().put(point[0]).put(point[1]).put(point[2]));
            }
            JSONObject frame = new JSONObject();
            frame.put("t", "camera");
            frame.put("src",source);
            frame.put("pid",pid);frame.put("token",token);frame.put("state",state);frame.put("aspect",aspect);
            frame.put("ts", tsPhone + clockOffsetMs);
            frame.put("points", landmarks);
            org.json.JSONArray coordinates = new org.json.JSONArray();
            for (float[] point : world) coordinates.put(new org.json.JSONArray().put(point[0]).put(point[1]).put(point[2]).put(point[3]));
            frame.put("world", coordinates);
            offer(frame);
        } catch (Exception ignored) {}
    }
}

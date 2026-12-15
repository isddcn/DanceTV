package com.isdd.dancetv;

import android.graphics.Bitmap;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 电视端体感收帧服务：TCP 监听 8898，接收手机控制器(DancePhone)推来的 MotionFrame。
 * 每行一个 JSON：hello / ping / m。ping 回 pong 供手机做时钟对齐。
 * 收到的 m 帧经 onFrame 回调按 coachId 分发给判定逻辑。
 */
public final class MotionServer {
    private static final String TAG = "MotionServer";
    public static final int PORT = 8898;
    /** 自定义「换玩家档案」虚拟键：手机端映射里配置，TV 端 onRemoteKey 直接处理，不注入原生按键。与手机 PhonePrefs.KEY_SWITCH_CHAR 一致。 */
    public static final int KEY_SWITCH_CHAR = 1000;  // 功能键1
    public static final int KEY_FUNC2 = 1001;        // 功能键2：选曲=下一分组，选角=运动模式
    public static final int KEY_FUNC3 = 1002;        // 功能键3：选曲=反向排序/刷新随机，选角=快速开PK
    /** ★手机体感端物理音量键映射：调 PAD 媒体音量。与手机 PhonePrefs.KEY_VOLUME_UP/DOWN 一致。 */
    public static final int KEY_VOLUME_UP = 1005;
    public static final int KEY_VOLUME_DOWN = 1006;

    public interface FrameCb {
        /** src: PHONE/PAD；coach: 0/1；padId：手柄 id；tsTv：换算到电视时钟的采样时刻(ms)；
         *  gx/gy/gz rad/s；ax/ay/az m/s² */
        void onFrame(String src, int coach, int padId, long tsTv,
                     float gx, float gy, float gz, float ax, float ay, float az);
        void onClient(String info);
        void onHello();
        /** PAD版本机请求下发卡库：default 空实现，TV版MainActivity已覆盖。 */
        default void onReqCards() {}
        /** PAD版本机 BLE 心率广播（bpm）：default 空实现，TV版MainActivity已覆盖。 */
        default void onHeartRate(int bpm) {}
        /** ★多人：带 pid 的心率帧，按 pid 把心率归到对应玩家。默认委托旧接口兼容单机。 */
        default void onHeartRate(int bpm, int pid) { onHeartRate(bpm); }
        /** 手机/手柄选中角色：src=PHONE/PAD，coach=角色位，pid=手柄deviceId，
         *  name=玩家名(可空)，color=玩家色卡ARGB(0=用主题色)，avatar=头像名(可空)，
         *  cardId=手机端玩家档案id(可空，为空则按接入顺序自动绑卡)。 */
        void onSelect(String src, int coach, int pid, String name, int color, String avatar, String cardId);
        /** 手机透传的原始按键：src=PHONE/PAD，pid=手柄deviceId，kc=Android keycode，action=1按下/0抬起 */
        void onKey(String src, int pid, int kc, int action);
        /** 手机端玩家档案库编辑同步（JSON 数组字符串），电视端按 id 合并，不整份覆盖。 */
        void onCardsSync(String cardsJson);
        /** 手机端显式删除一张玩家档案（只删这一张，电视保留其余卡战绩）。 */
        void onCardDel(String cardId);
        /** 手柄→玩家档案绑定同步：key=设备唯一键，pid=deviceId，cardId/name/color/avatar=卡档案。 */
        void onBind(String key, int pid, String cardId, String name, int color, String avatar);
        /** 手机上报的已连接手柄名单（JSON 数组字符串，每项 pid/key/cardId/name/color/avatar）。
         *  电视据此在选角页给每台手柄预建一名玩家名牌：有几个手柄就有几张名牌。 */
        void onPads(String padsJson);
    }

    private final FrameCb cb;

    /* ===== 进程内直连：投屏二合一 App 里手柄/体感与游戏同进程，无需 TCP 回環自己发给自己 ===== */
    private static volatile FrameCb sLocalCb;

    /** 手柄→玩家档案绑定档案（手机控制台写入，游戏端绑卡时读取；同一进程内共享）。 */
    public static final class PadBind {
        public final String cardId, name, avatar;
        public final int color;
        public PadBind(String cardId, String name, int color, String avatar) {
            this.cardId = cardId; this.name = name; this.color = color; this.avatar = avatar;
        }
    }
    private static final java.util.Map<Integer, PadBind> sPadBinds =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 游戏内按“换玩家档案”热键临时改绑的设备：手机端配置不再覆盖（本次运行有效）。 */
    private static final java.util.Set<Integer> sPadBindOverride =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<Integer, Boolean>());
    public static void setPadBind(int deviceId, PadBind b) {
        if (b == null) sPadBinds.remove(deviceId); else sPadBinds.put(deviceId, b);
    }
    public static PadBind getPadBind(int deviceId) { return sPadBinds.get(deviceId); }
    public static void setPadBindOverride(int deviceId, boolean on) {
        if (on) sPadBindOverride.add(deviceId); else sPadBindOverride.remove(deviceId);
    }
    public static boolean isPadBindOverridden(int deviceId) { return sPadBindOverride.contains(deviceId); }
    public static void clearPadBindOverrides() { sPadBindOverride.clear(); }
    public static void clearPadBinds() { sPadBinds.clear(); sPadBindOverride.clear(); }

    public interface NowPlayingCb { void onNowPlaying(String title, String artist, String version, String coverB64); }
    private static volatile NowPlayingCb sLocalNp;

    /** 游戏创建 MotionServer 时自动注册本地回调，MainActivity 无需改动。 */
    public static boolean hasLocal() { return sLocalCb != null; }
    public static void setNowPlayingCb(NowPlayingCb cb) { sLocalNp = cb; }

    /** 手机端直连注入：action 用电视端约定 1=按下 0=抬起。 */
    public static void injectKey(String src, int pid, int kc, int action) {
        FrameCb c = sLocalCb;
        if (c != null) c.onKey(src, pid, kc, action);
    }
    public static void injectSelect(String src, int coach, int pid) {
        injectSelect(src, coach, pid, "");
    }
    public static void injectSelect(String src, int coach, int pid, String cardId) {
        FrameCb c = sLocalCb;
        if (c != null) c.onSelect(src, coach, pid, "", 0, "", cardId == null ? "" : cardId);
    }
    public static void injectFrame(String src, int padId, long ts,
                                   float gx, float gy, float gz, float ax, float ay, float az) {
        FrameCb c = sLocalCb;
        if (c != null) c.onFrame(src, 0, padId, ts, gx, gy, gz, ax, ay, az);
    }

    private volatile boolean running = false;
    private ServerSocket server;
    private Thread acceptThread;
    private final List<Socket> clients = new ArrayList<>();
    // 每个连接的写端，用于电视主动推帧给手机（如正在播放的歌曲信息）。
    private final Map<Socket, BufferedWriter> writers = new HashMap<>();
    // 最近一次「正在播放」帧，手机重连/刚连上时立即补推一次。
    private volatile JSONObject lastNowPlaying = null;

    public MotionServer(FrameCb cb) { this.cb = cb; sLocalCb = cb; }

    public boolean isRunning() { return running && server != null && !server.isClosed(); }

    /** 当前是否有手机/手柄连接（用于判断能否游玩；无连接时全曲随机只能视听模式）。 */
    public boolean hasClient() {
        synchronized (clients) { return !clients.isEmpty() || sLocalCb != null; }
    }

    public void start() {
        if (running) return;
        running = true;
        acceptThread = new Thread(() -> {
            try {
                server = new ServerSocket(PORT);
                Log.i(TAG, "listening on " + PORT);
                while (running) {
                    final Socket s = server.accept();
                    synchronized (clients) { clients.add(s); }
                    Thread t = new Thread(() -> handle(s), "motion-client");
                    t.setDaemon(true);
                    t.start();
                }
            } catch (Exception e) {
                Log.w(TAG, "accept: " + e.getMessage());
            } finally {
                running = false;
            }
        }, "motion-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public void stop() {
        running = false;
        if (server != null) { try { server.close(); } catch (Exception ignored) {} server = null; }
        synchronized (clients) {
            for (Socket s : clients) { try { s.close(); } catch (Exception ignored) {} }
            clients.clear();
            writers.clear();
        }
        lastNowPlaying = null;
        if (acceptThread != null) { acceptThread.interrupt(); acceptThread = null; }
        if (sLocalCb == cb) sLocalCb = null;
    }

    /** 单线程写池：主动推帧必须离开主线程，否则主线程写 socket 抛异常被 writeFrame 吞掉，
     *  帧永远发不出去——这正是 PAD 端 ui 帧推不动的根因（TV 版早有此池，PAD 版被简化丢了）。 */
    private final java.util.concurrent.ExecutorService pushExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "motion-push"); t.setDaemon(true); return t;
            });

    /** 统一广播入口：后台线程写 socket，单线程保证帧顺序不交错。 */
    private void broadcast(JSONObject o) {
        pushExecutor.execute(() -> {
            synchronized (clients) {
                for (BufferedWriter w : writers.values()) writeFrame(w, o);
            }
        });
    }

    private void handle(Socket s) {
        try {
            s.setTcpNoDelay(true);
            BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(s.getOutputStream(), "UTF-8"));
            synchronized (clients) { writers.put(s, writer); }
            // 手机刚连上：立即补推当前状态。有正在播放的歌推歌，否则推空帧让手机屏保显示 logo，
            // 避免手机进程未重启时 SharedPreferences/静态缓存里残留上一次会话的歌曲。
            JSONObject np = lastNowPlaying;
            if (np == null) {
                np = new JSONObject();
                np.put("t", "np");
                np.put("title", ""); np.put("artist", ""); np.put("version", ""); np.put("cover", "");
            }
            writeFrame(writer, np);
            String line;
            while (running && (line = reader.readLine()) != null) {
                try {
                    JSONObject o = new JSONObject(line);
                    String t = o.optString("t");
                    if ("hello".equals(t)) {
                        String info = "手机已连接 · " + o.optString("app", "?") + " v" + o.optString("ver", "?");
                        if (cb != null) cb.onClient(info);
                        if (cb != null) cb.onHello();
                    } else if ("reqcards".equals(t)) {
                        // 手机点「同步玩家数据」主动请求下发卡库：回 cardspush，手机据此比对差异弹三选一。
                        // ★PAD 从 TV 复制 MotionServer 时漏了这一句，导致点同步无响应、手机不弹窗（12-12 修复）。
                        if (cb != null) cb.onReqCards();
                    } else if ("ping".equals(t)) {
                        long c = o.optLong("c");
                        long s1 = SystemClock.elapsedRealtime();
                        long s2 = SystemClock.elapsedRealtime();
                        JSONObject pong = new JSONObject();
                        pong.put("t", "pong");
                        pong.put("c", c); pong.put("s", s1); pong.put("s2", s2);
                        writer.write(pong.toString()); writer.newLine(); writer.flush();
                        // 手机每2秒 ping 一次，趁机补推正在播放信息：即使准备页那次推送因
                        // 封面异步/崩溃丢失，只要还在播，手机2秒内一定能拿到，屏保不再全黑。
                        JSONObject np2 = lastNowPlaying;
                        if (np2 != null) writeFrame(writer, np2);
                    } else if ("sel".equals(t)) {
                        String src = o.optString("src", "PHONE");
                        int coach = o.optInt("coach", 0);
                        int pid = o.optInt("pid", 0);
                        String name = o.optString("name", "");
                        int color = o.optInt("color", 0);
                        String avatar = o.optString("avatar", "");
                        String cardId = o.optString("cardId", "");
                        if (cb != null) cb.onSelect(src, coach, pid, name, color, avatar, cardId);
                    } else if ("cardsync".equals(t)) {
                        String cards = o.optString("cards", "");
                        if (cb != null && !cards.isEmpty()) cb.onCardsSync(cards);
                    } else if ("carddel".equals(t)) {
                        String cardId = o.optString("id", "");
                        if (cb != null && !cardId.isEmpty()) cb.onCardDel(cardId);
                    } else if ("bind".equals(t)) {
                        String key = o.optString("key", "");
                        int pid = o.optInt("pid", 0);
                        String cardId = o.optString("cardId", "");
                        String name = o.optString("name", "");
                        int color = o.optInt("color", 0);
                        String avatar = o.optString("avatar", "");
                        if (cb != null) cb.onBind(key, pid, cardId, name, color, avatar);
                    } else if ("pads".equals(t)) {
                        String list = o.optString("list", "[]");
                        if (cb != null) cb.onPads(list);
                    } else if ("hr".equals(t)) {
                        int bpm = o.optInt("bpm", 0);
                        int pid = o.optInt("pid", 0); // ★多人：心率归属玩家
                        if (cb != null && bpm > 0) cb.onHeartRate(bpm, pid);
                    } else if ("k".equals(t)) {
                        String src = o.optString("src", "PHONE");
                        int pid = o.optInt("pid", 0);
                        int kc = o.optInt("kc", 0);
                        int action = o.optInt("a", 1);
                        if (cb != null) cb.onKey(src, pid, kc, action);
                    } else if ("m".equals(t)) {
                        String src = o.optString("src", "PHONE");
                        int coach = o.optInt("coach", 0);
                        int pid = o.optInt("pid", 0);
                        long ts = o.optLong("ts", SystemClock.elapsedRealtime());
                        float gx = (float) o.optDouble("gx", 0), gy = (float) o.optDouble("gy", 0), gz = (float) o.optDouble("gz", 0);
                        float ax = (float) o.optDouble("ax", 0), ay = (float) o.optDouble("ay", 0), az = (float) o.optDouble("az", 0);
                        if (cb != null) cb.onFrame(src, coach, pid, ts, gx, gy, gz, ax, ay, az);
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {
        } finally {
            synchronized (clients) { clients.remove(s); writers.remove(s); }
            try { s.close(); } catch (Exception ignored) {}
            if (cb != null) cb.onClient("手机断开，等待重连…");
        }
    }

    private static void writeFrame(BufferedWriter writer, JSONObject o) {
        if (writer == null) return;
        try {
            writer.write(o.toString()); writer.newLine(); writer.flush();
        } catch (Exception ignored) {}
    }

    /** 电视换玩家档案成功后回传手机：手机更新本地 padBind，避免下次按键把旧卡同步回来。
     *  key=手柄唯一键(descriptor)，pid=deviceId，cardId/name/color/avatar=新卡档案。 */
    public void pushBindBack(String key, int pid, String cardId, String name, int color, String avatar) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "bindback");
            o.put("key", key == null ? "" : key);
            o.put("pid", pid);
            o.put("cardId", cardId == null ? "" : cardId);
            o.put("name", name == null ? "" : name);
            o.put("color", color);
            o.put("avatar", avatar == null ? "" : avatar);
            broadcast(o);
        } catch (Exception e) {
            Log.w(TAG, "pushBindBack: " + e.getMessage());
        }
    }

    /** 电视主动请求手机重发手柄名单：进选角页时拉一次，兜底启动竞态/半开导致的名单帧漏发。 */
    public void requestPads() {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "reqpads");
            broadcast(o);
            Log.i(TAG, "requestPads sent to " + writers.size() + " client(s)");
        } catch (Exception e) {
            Log.w(TAG, "requestPads: " + e.getMessage());
        }
    }

    /** 电视把本地玩家档案库下发给手机（卡库以电视为主库）。手机连上或卡库变动时调用。 */
    public void pushCards(String cardsJson) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "cardspush");
            o.put("cards", cardsJson == null ? "" : cardsJson);
            broadcast(o);
        } catch (Exception e) {
            Log.w(TAG, "pushCards: " + e.getMessage());
        }
    }

    /**
     * 电视主动推「正在播放」给所有已连接手机。封面压缩成 2:1 的 JPEG 缩略图再 base64，
     * 避免帧过大。title/artist/version 为空字符串表示清空（返回歌曲列表时调用）。
     */
    public void pushNowPlaying(String title, String artist, String version, Bitmap cover) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "np");
            o.put("title", title == null ? "" : title);
            o.put("artist", artist == null ? "" : artist);
            o.put("version", version == null ? "" : version);
            String coverB64 = "";
            if (cover != null && title != null && !title.isEmpty()) {
                // 统一缩到 400×200（2:1），JPEG 质量 72，手机屏保只显示这么大。
                Bitmap scaled = Bitmap.createScaledBitmap(cover, 400, 200, true);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                scaled.compress(Bitmap.CompressFormat.JPEG, 72, bos);
                coverB64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
                if (scaled != cover) scaled.recycle();
            }
            o.put("cover", coverB64);
            lastNowPlaying = o;
            broadcast(o);
            // 投屏二合一：同进程的手机控制台也要收到正在播放信息，用于屏保/锁屏显示。
            NowPlayingCb npCb = sLocalNp;
            if (npCb != null) npCb.onNowPlaying(title == null ? "" : title,
                    artist == null ? "" : artist, version == null ? "" : version, coverB64);
        } catch (Exception e) {
            Log.w(TAG, "pushNowPlaying: " + e.getMessage());
        }
    }

    /** 电视把当前 UI 状态推给手机：遥控页据此显示功能键当前功能、隐藏无效键。
     *  page: 0=其它 1=歌曲页 2=收藏页 3=选角页；另带排序/反向/运动/PK 等。 */
    public void pushUiState(int page, int sortMode, boolean desc, boolean sportOn, boolean pkReady, boolean fav,
                            boolean multiGroup) {
        pushUiState(page, sortMode, desc, sportOn, pkReady, fav, multiGroup, false, false);
    }

    /** ★房间2.0：roomSong=是否房间歌曲页，roomHost=是否房主——手机遥控页据此显示/隐藏确认键。 */
    public void pushUiState(int page, int sortMode, boolean desc, boolean sportOn, boolean pkReady, boolean fav,
                            boolean multiGroup, boolean roomSong, boolean roomHost) {
        pushUiState(page, sortMode, desc, sportOn, pkReady, fav, multiGroup, roomSong, roomHost, false);
    }

    /** ★房间2.0：roomSel=房间选角页——手机遥控页据此隐藏运动/PK 等房间内无效功能键。 */
    public void pushUiState(int page, int sortMode, boolean desc, boolean sportOn, boolean pkReady, boolean fav,
                            boolean multiGroup, boolean roomSong, boolean roomHost, boolean roomSel) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", "ui");
            o.put("page", page);
            o.put("sort", sortMode);
            o.put("desc", desc ? 1 : 0);
            o.put("sport", sportOn ? 1 : 0);
            o.put("pk", pkReady ? 1 : 0);
            o.put("fav", fav ? 1 : 0);
            o.put("multi", multiGroup ? 1 : 0);
            o.put("roomSong", roomSong ? 1 : 0);
            o.put("roomHost", roomHost ? 1 : 0);
            o.put("roomSel", roomSel ? 1 : 0);
            broadcast(o);
        } catch (Exception ignored) {}
    }
}

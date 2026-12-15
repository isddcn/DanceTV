package com.isdd.dancetv;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 房间玩法 2.0 客户端核心（TV/PAD 共用）。
 * 职责：信令收发、房态轮询、心跳、对时、消息分发。
 * ★歌曲文件不走这里，走 RoomFileShare（TV↔TV P2P）。
 * 所有网络操作在后台单线程；回调切回主线程（Handler）。
 */
public final class RoomClient {
    public interface Callback {
        void onState(JSONObject room);                       // 房态更新（成员/阶段/交集/开跳时刻）
        void onMessage(JSONObject msg);                      // 一条中继消息（含 seq/type/data/from_pid）
        void onError(String msg, String code);
        void onConnected(JSONObject room, String token);     // 建房/进房成功
        void onDisconnected(String reason);                  // 被解散/掉线/退房
    }

    public static final String PHASE_IDLE = "idle";
    public static final String PHASE_WAITING = "waiting";
    public static final String PHASE_SELECTING = "selecting";
    public static final String PHASE_COUNTDOWN = "countdown";
    public static final String PHASE_PLAYING = "playing";
    public static final String PHASE_RESULT = "result";

    private final Callback cb;
    private final Handler main = new Handler(Looper.getMainLooper());
    // ★12-12 21:26 修复线程池饿死：loop 是 while(running) 无限循环，绝不能和主动操作共用单线程池。
    //  旧版只有 net=SingleThreadExecutor，attach() 把 loop 丢进去永久独占，导致 selectSongChecked/ready/
    //  beginGame/leave 等全部 net.execute 排队饿死（表现为房主点歌没反应没提示、玩家OK不上传）。
    //  拆成两个独立单线程池：loopPool 专跑轮询循环，net 专跑主动一次性操作。
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final ExecutorService loopPool = Executors.newSingleThreadExecutor();
    private volatile boolean running = false;
    private volatile boolean dissolved = false;  // ★23:58：后端真解散标记（防 ensureAlive 误复活）

    public String token = "";
    public String pid = "";
    public String roomId = "";
    public String roomCode = "";
    public JSONObject room;                 // 最新房态
    public boolean isHost = false;
    public long serverOffsetMs = 0;         // 服务器时间 - 本地时间（对时偏移）
    public long startAtMs = 0;              // 统一开跳时刻（本地时钟口径）

    private long lastSeq = 0;
    private long lastHeartbeatMs = 0;
    private String pubIp = "";
    private int pubPort = 0;

    public RoomClient(Callback cb) { this.cb = cb; }

    public boolean isInRoom() { return running && !roomId.isEmpty(); }

    /** 建房/进房成功后启动轮询循环。 */
    public void attach(String participantToken, JSONObject roomObj) {
        this.token = participantToken == null ? "" : participantToken;
        applyRoom(roomObj);
        running = true;
        dissolved = false; // ★23:58：新建房/进房清除解散标记
        // 对时：立即用 server_time_ms 估算偏移
        doSync();
        loopPool.execute(this::loop); // ★独立线程跑循环，绝不占用 net（主动操作池）
    }

    public void detach() {
        running = false;
        dissolved = true; // 主动退房：也不允许 ensureAlive 复活
        roomId = ""; token = ""; lastSeq = 0;
        room = null; isHost = false;
    }

    /** ★23:58 房间心跳保活：结算/回歌单阶段若后台轮询循环意外停止(token/roomId仍在)则重启，
     *  避免被后端 host_timeout/member_timeout 误判掉线→转移房主/解散(表现为"一局结束就自动退房")。
     *  仅当确实还在房内(token非空、roomId非空)时生效；真退房 detach 后 token 已清空，不会误复活。 */
    public synchronized void ensureAlive() {
        if (dissolved || running || token == null || token.isEmpty() || roomId == null || roomId.isEmpty()) return;
        running = true;
        lastHeartbeatMs = 0; // 立刻发一次心跳
        loopPool.execute(this::loop);
    }

    public void shutdown() {
        detach();
        net.shutdownNow();
        loopPool.shutdownNow();
    }

    /** 设置打洞地址（由 RoomFileShare 拿到本地监听端口后回填，随心跳上报）。 */
    public void setPubAddress(String ip, int port) { this.pubIp = ip; this.pubPort = port; }

    public void setPid(String p) { this.pid = p == null ? "" : p; }

    // ===== 主线程回调包装 =====
    private void cbState(JSONObject r) { main.post(() -> { if (cb != null) cb.onState(r); }); }
    private void cbMsg(JSONObject m) { main.post(() -> { if (cb != null) cb.onMessage(m); }); }
    private void cbErr(String m, String c) { main.post(() -> { if (cb != null) cb.onError(m, c); }); }
    private void cbConnected(JSONObject r, final String t) {
        main.post(() -> { if (cb != null) cb.onConnected(r, t); });
    }
    private void cbDisconnected(String r) { main.post(() -> { if (cb != null) cb.onDisconnected(r); }); }

    private void applyRoom(JSONObject obj) {
        if (obj == null) return;
        JSONObject r = obj.optJSONObject("room");
        if (r == null) r = obj;
        room = r;
        roomId = r.optString("room_id", roomId);
        roomCode = r.optString("room_code", roomCode);
        isHost = r.optBoolean("is_host", isHost);
        if (r.has("start_at_ms") && !r.isNull("start_at_ms")) {
            long sat = r.optLong("start_at_ms");
            startAtMs = sat > 0 ? sat - serverOffsetMs : 0;
        }
    }

    /** 从响应里读 server_time_ms 做简化对时：偏移 = 服务器时间 - (发前+收后)/2。 */
    private void doSync() {
        long t0 = System.currentTimeMillis();
        try {
            JSONObject o = ScoreApi.roomState(token);
            long t1 = System.currentTimeMillis();
            if (o != null && o.has("server_time_ms")) {
                long st = o.optLong("server_time_ms");
                serverOffsetMs = st - (t0 + t1) / 2;
                applyRoom(o);
            }
        } catch (Exception ignored) {}
    }

    /** 后台轮询：心跳 + 拉消息。 */
    private void loop() {
        while (running) {
            try {
                long now = System.currentTimeMillis();
                if (now - lastHeartbeatMs >= 3000L) {
                    JSONObject hb = ScoreApi.roomHeartbeat(token, pubIp, pubPort);
                    lastHeartbeatMs = now;
                    if (hb == null || hb.has("error")) {
                        if (hb != null && ("ROOM_DISSOLVED".equals(hb.optString("code"))
                                || "NOT_IN_ROOM".equals(hb.optString("code")))) {
                            running = false;
                            dissolved = true; // ★23:58：真解散标记，ensureAlive 不再复活心跳
                            cbDisconnected("房间已解散");
                            break;
                        }
                    } else {
                        applyRoom(hb);
                        cbState(room);
                    }
                }
                // 拉消息
                JSONObject mj = ScoreApi.roomMsgs(token, lastSeq, 200);
                if (mj != null && !mj.has("error")) {
                    JSONArray msgs = mj.optJSONArray("msgs");
                    if (msgs != null) {
                        for (int i = 0; i < msgs.length(); i++) {
                            JSONObject m = msgs.optJSONObject(i);
                            if (m == null) continue;
                            long seq = m.optLong("seq");
                            if (seq > lastSeq) lastSeq = seq;
                            dispatch(m);
                        }
                    }
                }
                Thread.sleep(400);
            } catch (InterruptedException e) {
                break;
            } catch (Throwable t) {
                try { Thread.sleep(800); } catch (InterruptedException ie) { break; }
            }
        }
    }

    /** 房间内消息分发：sys 消息改房态/连接状态，其余透传给 UI。 */
    private void dispatch(JSONObject m) {
        String type = m.optString("type", "");
        JSONObject data = m.optJSONObject("data");
        if (data == null) data = new JSONObject();
        if ("sys".equals(type)) {
            String kind = data.optString("kind", "");
            if ("room_dissolved".equals(kind)) {
                running = false;
                dissolved = true; // ★23:58：真解散标记，ensureAlive 不再复活心跳
                cbDisconnected("房间已解散");
                return;
            }
            if ("room_created".equals(kind) || "member_joined".equals(kind)
                    || "song_selected".equals(kind) || "game_begin".equals(kind)
                    || "member_ready".equals(kind) || "member_finished".equals(kind)
                    || "host_transfer".equals(kind) || "member_left".equals(kind)
                    || "songs_updated".equals(kind)) {
                // 触发一次房态刷新
                net.execute(this::refreshState);
            }
            if ("game_begin".equals(kind)) {
                long sat = data.optLong("start_at_ms", 0);
                long st = data.optLong("server_time_ms", 0);
                if (sat > 0 && st > 0) {
                    long off = st - System.currentTimeMillis();
                    startAtMs = sat - off;
                }
            }
        }
        cbMsg(m); // 所有消息都透传，UI 自行决定是否处理
    }

    public void refreshState() {
        net.execute(() -> {
            try {
                JSONObject o = ScoreApi.roomState(token);
                if (o != null && !o.has("error")) { applyRoom(o); cbState(room); }
            } catch (Exception ignored) {}
        });
    }

    // ===== 主动操作（均在后台线程，结果回调或忽略）=====

    public void createRoom(String nickname, String cardId, JSONArray songs, String pubIp, int pubPort) {
        net.execute(() -> {
            try {
                JSONObject o = ScoreApi.roomCreate(pid, nickname, cardId, songs, pubIp, pubPort);
                if (o == null || o.has("error")) {
                    cbErr(o == null ? "网络错误" : o.optString("error"), o == null ? "NETWORK" : o.optString("code"));
                    return;
                }
                String t = o.optString("participant_token");
                attach(t, o);
                cbConnected(o.optJSONObject("room"), t);
            } catch (Exception e) {
                cbErr("建房失败：" + e.getMessage(), "NETWORK");
            }
        });
    }

    public void joinRoom(String code, String nickname, String cardId, JSONArray songs, String pubIp, int pubPort) {
        net.execute(() -> {
            try {
                JSONObject o = ScoreApi.roomJoin(code, pid, nickname, cardId, songs, pubIp, pubPort);
                if (o == null || o.has("error")) {
                    String c = o == null ? "NETWORK" : o.optString("code");
                    String em = o == null ? "网络错误" : o.optString("error");
                    cbErr(friendlyError(c), c);
                    return;
                }
                String t = o.optString("participant_token");
                attach(t, o);
                cbConnected(o.optJSONObject("room"), t);
            } catch (Exception e) {
                cbErr("进房失败：" + e.getMessage(), "NETWORK");
            }
        });
    }

    public static String friendlyError(String code) {
        if ("ROOM_NOT_FOUND".equals(code)) return "房号不存在";
        if ("ROOM_FULL".equals(code)) return "房间已满";
        if ("ROOM_IN_GAME".equals(code)) return "房间已开局";
        if ("ALREADY_JOINED".equals(code)) return "玩家已经加入";
        if ("ROOM_DISSOLVED".equals(code)) return "房间已解散";
        if ("ROOM_DISABLED".equals(code)) return "房间模式未开放";
        if ("INVALID_API_KEY".equals(code)) return "密钥无效";
        if ("INVALID_TOKEN".equals(code)) return "凭证无效";
        return "操作失败";
    }

    public void selectSong(String songId) {
        net.execute(() -> { try { ScoreApi.roomSelectSong(token, songId); } catch (Exception ignored) {} });
    }
    /** ★12-12 21:16：房主选歌——同步检查后端返回，成功才回调进选角页；失败给可见提示。
     *  旧 selectSong 是 fire-and-forget，后端以 SONG_NOT_SHARED/NOT_HOST 拒绝时本地照样进选角页，
     *  造成「房主进了、玩家全程 waiting」的假象。 */
    public void selectSongChecked(String songId, Runnable onOk) {
        final String tk = token;
        net.execute(() -> {
            try {
                org.json.JSONObject o = ScoreApi.roomSelectSong(tk, songId);
                android.util.Log.d("RoomSync", "selectSongChecked sid=" + songId + " resp=" + (o == null ? "null" : o.toString()));
                boolean ok = o != null && !o.has("error") && o.optBoolean("ok", false);
                if (ok) {
                    if (onOk != null) main.post(onOk);
                } else {
                    String err = o == null ? "网络错误" : o.optString("error", "选歌失败");
                    String code = o == null ? "" : o.optString("code", "");
                    final String msg = "选歌失败：" + (code.isEmpty() ? err : friendlyError(code));
                    main.post(() -> cb.onError(msg, code));
                }
            } catch (Exception e) {
                android.util.Log.d("RoomSync", "selectSongChecked EX sid=" + songId + " e=" + e.getMessage());
                main.post(() -> cb.onError("选歌失败：网络错误", "NETWORK"));
            }
        });
    }
    public void beginGame() {
        net.execute(() -> { try { ScoreApi.roomBegin(token); } catch (Exception ignored) {} });
    }
    public void ready() { ready(-1); }
    /** ★1.0008：认领角色后上报 ready=1 + 真实 coach 位置。 */
    public void ready(int coach) {
        net.execute(() -> { try { ScoreApi.roomReady(token, coach); } catch (Exception ignored) {} });
    }
    /** ★房间选角：取消 OK → 上报 ready=0。 */
    public void unready() {
        net.execute(() -> { try { ScoreApi.roomUnready(token); } catch (Exception ignored) {} });
    }
    public void leave() {
        net.execute(() -> { try { ScoreApi.roomLeave(token); } catch (Exception ignored) {} detach(); });
    }

    /** 上报 1 秒名次数据。 */
    public void reportScore(int score, JSONObject extra) {
        final String tk = token;
        net.execute(() -> {
            // ★23:38 房间1秒1次分数上报：后端错误一律静默，不弹Toast打扰对局玩家
            //  （房间可扣分，分数升降正常；旧的"不能低于已上报分"提示无意义）。
            try { ScoreApi.roomScore(tk, score, extra); }
            catch (Exception ignored) {}
        });
    }

    public void finish(int score, String grade, boolean offline) {
        net.execute(() -> {
            try { ScoreApi.roomFinish(token, score, grade, offline); } catch (Exception ignored) {}
        });
    }

    public void sendMsg(String type, JSONObject data) {
        net.execute(() -> {
            try { ScoreApi.roomMsg(token, type, data); } catch (Exception ignored) {}
        });
    }

    /** 更新自己的曲库清单（收到分发歌曲落库后调用）。 */
    public void updateSongs(JSONArray songs) {
        net.execute(() -> {
            try { ScoreApi.roomSongs(token, songs); } catch (Exception ignored) {}
        });
    }

    /** 取全员歌曲交集（房间选歌唯一数据源）。 */
    public JSONArray intersection() {
        if (room == null) return new JSONArray();
        return room.optJSONArray("intersection");
    }

    public JSONArray members() {
        if (room == null) return new JSONArray();
        return room.optJSONArray("members");
    }
}

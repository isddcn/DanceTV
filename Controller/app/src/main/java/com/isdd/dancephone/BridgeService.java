package com.isdd.dancephone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * 桥接前台服务：在后台/锁屏下持续采集手机或手柄 IMU，并通过 TCP 透传给电视。
 * 手机端不做选角、不做按键映射——只转发陀螺仪原始数据与手柄按键原始 keycode。
 */
public final class BridgeService extends Service implements SensorHub.ImuCb, MotionSender.Listener {

    public static final String ACTION_START = "start";
    public static final String ACTION_STOP = "stop";
    public static final String EXTRA_IP = "ip";
    public static final String EXTRA_MODE = "mode";       // "PHONE" 或 "PAD"
    public static final String EXTRA_FORCE_SAVER = "force_saver"; // 常亮歌曲屏保：屏幕强制不锁
    private static final int NOTIF_ID = 1001;
    private static final String CHANNEL = "bridge";

    private static volatile BridgeService instance;

    private SensorHub hub;
    private MotionSender sender;
    // 心率采集已移到 HeartRateManager 单例（首页即可启动，不随桥服务停止而断开）
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;      // 锁住 WiFi，防锁屏后 WiFi 休眠导致 TCP 断开
    private String mode = "PHONE";

    // 锁屏后系统可能挂起传感器监听，解锁/周期性重新注册让陀螺仪数据恢复。
    // 用独立线程而非 Handler.postDelayed：Doze 下主线程定时器会被冻结，独立线程配合
    // PARTIAL_WAKE_LOCK（+电池优化白名单）才能持续检测。
    private final Handler ui = new Handler();
    private volatile boolean selfHealRunning = false;
    private Thread selfHealThread;

    /** 重新注册 IMU 监听（屏幕点亮 或 检测不到数据时调用）。 */
    private void reRegisterPadSensors() {
        if (hub == null || "CAMERA".equals(mode)) return;
        try {
            hub.restartAll(!"PAD".equals(mode));
            imuWatchAt = SystemClock.elapsedRealtime(); // 重置观察起点，避免刚注册就反复触发
        } catch (Exception ignored) {}
    }

    private volatile long frameCount = 0;
    private volatile long lastImuAt = 0;            // 最近一次收到 IMU 帧的时刻，用于卡住自愈
    private volatile long imuWatchAt = 0;           // 开始监听 IMU 的时刻：从未收到帧时以此为参照触发自愈
    private volatile long keyCount = 0;
    private volatile String lastKey = "-";
    // 最近一次手柄按键透传时刻。Activity 据此判断「熄屏下用户其实在操作」，
    // 避免返回键点亮屏幕的瞬间误进暗色屏保。
    private static volatile long lastRelayKeyAt = 0;
    public static long lastRelayKeyAt() { return lastRelayKeyAt; }
    private volatile long clockOffsetMs = 0, rttMs = -1;
    private boolean sensorWarning;
    private volatile String gyroMag = "-";              // 最近一帧角速度模长（任意来源）
    private volatile String padGyroAxes = "-";          // 最近一帧手柄三轴角速度
    private volatile long padFrameCount = 0;            // 手柄 IMU 帧数（不依赖电视连接）
    /** 每台手柄最近出数时刻（key=稳定硬件 pid），B 页手柄列表显示精简体感状态用。 */
    private static final java.util.HashMap<Integer, Long> PAD_IMU_AT = new java.util.HashMap<>();
    /** 每台手柄最近三轴角速度字符串（key=稳定硬件 pid），B 页列表/详情按手柄分别显示实时角速度。 */
    private static final java.util.HashMap<Integer, String> PAD_GYRO_AXES = new java.util.HashMap<>();
    /** 每台手柄最近角速度模长（key=稳定硬件 pid），列表精简显示用。 */
    private static final java.util.HashMap<Integer, String> PAD_GYRO_MAG = new java.util.HashMap<>();
    private volatile long phoneFrameCount = 0;          // 手机 IMU 帧数
    private volatile String connState = "未连接";

    // 电视推来的「正在播放」信息，供 MainActivity 的常亮暗色屏保显示。
    public static final class NowPlaying {
        public final String title, artist, version, coverB64;
        NowPlaying(String t, String a, String v, String c) { title = t; artist = a; version = v; coverB64 = c; }
    }
    private static volatile NowPlaying nowPlaying = null;
    // ★23:20：最近一次"正在播放/对局"的时刻——房间对局期间及刚结束不弹档案差异卡
    private static volatile long lastPlayingAtMs = 0;
    /** 是否处于房间对局窗口（对局中或刚结束90秒内）——档案差异卡在此窗口静默合并。 */
    public static boolean inRoomGameWindow() {
        if (uiRoomSong || uiRoomSel) return true;                       // 房间歌曲页/选角页
        return System.currentTimeMillis() - lastPlayingAtMs < 90000L;   // 起歌后90秒内(覆盖对局+结算)
    }
    private static volatile nowPlayingCb npCb = null;
    public interface nowPlayingCb { void onNowPlaying(NowPlaying np); }
    public static void setNowPlayingCb(nowPlayingCb cb) { npCb = cb; }
    public static NowPlaying getNowPlaying() { return nowPlaying; }

    @Override public void onCreate() {
        super.onCreate();
        instance = this;
        hub = new SensorHub(this, this);
        startForeground(NOTIF_ID, buildNotification("桥接服务已启动"));
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            // PARTIAL_WAKE_LOCK：只保 CPU，允许屏幕熄灭。熄屏后 Activity 收不到输入，
            // 由 PadA11yService（无障碍服务）全局监听手柄按键继续透传，实现真正熄屏操作。
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dancephone:bridge");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
        }
        // WiFi 锁：PARTIAL_WAKE_LOCK 只保 CPU、不保 WiFi。锁屏后 WiFi 休眠会掐断 TCP，
        // 用 WifiLock 保持 WiFi 活跃，连接就不会断（这是"锁屏后断开"的主因）。
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            int lockType = Build.VERSION.SDK_INT >= 29
                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(lockType, "dancephone:bridge-wifi");
            wifiLock.setReferenceCounted(false);
            wifiLock.acquire();
        }
        // 关键修复：屏幕点亮时【不再】强制重注册传感器。
        // 手柄“返回”键是系统 wake key，按它会亮屏；亮屏过渡瞬间枚举手柄往往为空，
        // 旧逻辑此时 stopAllPads 会把正在出数的陀螺仪监听清掉且装不回 → 数据断、要解锁才恢复。
        // 传感器恢复统一交给下面的自愈线程：只在连续多秒真的收不到帧时才重注册，平时绝不打扰。
        startSelfHeal();
    }

    /**
     * 按「常亮歌曲屏保」开关切换屏幕 WakeLock。
     * true：SCREEN_BRIGHT_WAKE_LOCK（CPU + 屏幕常亮，手机不锁屏，可直接看到当前歌曲页）；
     * false：PARTIAL_WAKE_LOCK（只保 CPU，允许熄屏，靠无障碍服务熄屏透传按键）。
     * 无论哪种，都保留 WiFi 锁，TCP 不会断。
     */
    private void applyScreenWakeLock(boolean keepScreenOn) {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm == null) return;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        int level = keepScreenOn
                ? (PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP)
                : PowerManager.PARTIAL_WAKE_LOCK;
        wakeLock = pm.newWakeLock(level, "dancephone:bridge");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();
    }

    /** 独立线程周期性检测：连续收不到 IMU 帧就重新注册传感器（自愈锁屏挂起）。 */
    private void startSelfHeal() {
        if (selfHealRunning) return;
        selfHealRunning = true;
        selfHealThread = new Thread(() -> {
            while (selfHealRunning) {
                try { Thread.sleep(4000); } catch (InterruptedException e) { break; }
                if (hub == null || sender == null || "CAMERA".equals(mode)) continue;
                // 两种卡住都要自愈：
                //  ① 曾经出过数但现在停了（锁屏挂起）——以 lastImuAt 为准；
                //  ② 从未出过数（注册时就被系统挂起）——以 imuWatchAt 为准。
                // 旧的 lastImuAt>0 门控会漏掉②，导致必须关开服务才恢复，正是用户遇到的现象。
                long now = SystemClock.elapsedRealtime();
                if ("PAD".equals(mode)) {
                    // 逐台手柄检测：只看全局 lastImuAt 会被"其它手柄一直在出数"掩盖，
                    // 某台手柄（如 PS4 独立 IMU 未就绪）停摆时永远不会自愈，只能关开 B 模式恢复。
                    // 这里按手柄分别记录出数时刻 PAD_IMU_AT，谁停了就只重启谁，不打扰正常手柄。
                    for (SensorHub.Pad p : hub.listPads()) {
                        int hpid = PhonePrefs.hwPid(this, p.id);
                        Long t;
                        synchronized (PAD_IMU_AT) { t = PAD_IMU_AT.get(hpid); }
                        long ref = (t != null && t > 0) ? t : imuWatchAt;
                        if (ref > 0 && now - ref > 2500) {
                            final int did = p.id;
                            ui.post(() -> { hub.restartPad(did); imuWatchAt = SystemClock.elapsedRealtime(); });
                        }
                    }
                    // 手柄热插拔检测：名单变化才发帧（reportPadRoster 内部去重），让电视的名牌数跟着手柄数走。
                    reportPadRoster();
                } else {
                    long ref = lastImuAt > 0 ? lastImuAt : imuWatchAt;
                    if (ref > 0 && now - ref > 2500) ui.post(this::reRegisterPadSensors);
                }
            }
        }, "bridge-selfheal");
        selfHealThread.setDaemon(true);
        selfHealThread.start();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_STICKY;
        String action = intent.getStringExtra("action");
        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String ip = intent.getStringExtra(EXTRA_IP);
        mode = intent.getStringExtra(EXTRA_MODE);
        // 用户定稿(12-02 22:43)：桥梁服务【只认手机APP首页保存的 IP】。
        // 曾在此硬编码旧电视 192.0.2.1 兜底：服务被系统重启(START_STICKY)或 intent 丢 IP 时
        // 会连回旧电视（那台只有 isdd），导致点同步永远只拉到一张卡。彻底删掉该默认值。
        String homeIp = homeIp(this);
        // intent 里的 IP 只有在与首页一致时才用；否则一律以首页为准，
        // 防止旧启动残留的 IP 把桥接偷偷连回旧电视。
        if (homeIp == null || homeIp.isEmpty()) {
            // 首页还没填 IP：停掉可能存在的旧连接，避免连到任何错误设备。
            if (sender != null) { sender.stop(); sender = null; }
            updateNotif("未设置电视IP · 请在首页填写");
            connState = "未连接 · 未设置电视IP";
            return START_STICKY;
        }
        ip = homeIp;
        // 常亮歌曲屏保：把 PARTIAL（可熄屏）升级为 SCREEN_BRIGHT（屏幕常亮不锁）；
        // 关闭时确保回到 PARTIAL。两台手柄熄屏操作仍由无障碍服务负责，不受影响。
        applyScreenWakeLock(intent.getBooleanExtra(EXTRA_FORCE_SAVER, true));

        if (sender != null) sender.stop();
        sender = new MotionSender(ip, this);
        sender.start();

        hub.stopPhone();
        hub.stopAllPads();
        lastImuAt = 0;
        if ("PAD".equals(mode)) {
            int n = 0;
            for (SensorHub.Pad p : hub.listPads()) if (hub.startPad(p.id)) n++;
            imuWatchAt = SystemClock.elapsedRealtime();
            updateNotif("手柄中转 · " + n + " 个手柄");
            // 启动即上报一次手柄名单（连接可能晚于启动；连上后 onConnected 还会再报一次）。
            ui.postDelayed(this::reportPadRoster, 300);
        } else if("LOCAL_DATA".equals(mode)) {
            updateNotif("玩家档案 · 本机");
        } else if("CAMERA".equals(mode)) {
            updateNotif("摄像头十键体感 · 等待连接");
            ui.postDelayed(this::reportPadRoster,300);
        } else {
            if (hub.startPhone()) sensorWarning = false;
            else if (!sensorWarning) {
                sensorWarning = true;
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                    android.widget.Toast.makeText(this, "手机缺少陀螺仪或启动失败。仍可遥控，安卓 12 及以上可连接体感手柄。",
                        android.widget.Toast.LENGTH_LONG).show());
            }
            imuWatchAt = SystemClock.elapsedRealtime();
            updateNotif("手机体感 · 等待连接");
        }
        return START_STICKY;
    }

    private Notification buildNotification(String text) {
        Intent it = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, it,
                Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_IMMUTABLE : 0);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "舞动TV桥接", NotificationManager.IMPORTANCE_LOW);
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
            return new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.app_icon)
                    .setContentTitle("舞动TV 控制器")
                    .setContentText(text)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();
        } else {
            return new Notification.Builder(this)
                    .setSmallIcon(R.drawable.app_icon)
                    .setContentTitle("舞动TV 控制器")
                    .setContentText(text)
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();
        }
    }

    private void updateNotif(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification(text));
    }

    @Override public void onImu(String src, int padId, long ts,
                                float gx, float gy, float gz, float ax, float ay, float az) {
        // 先记录时间/角速度，再判断 sender：即使还没连上电视，也要知道传感器在正常出数，
        // 否则自愈线程误判「从未出数」而反复重注册。
        lastImuAt = SystemClock.elapsedRealtime();
        double mag = Math.sqrt(gx * gx + gy * gy + gz * gz);
        gyroMag = String.format("%.2f", mag);
        // 手柄/手机分开计数与显示：不连电视时也能在状态页看到手柄三轴角速度在跳动。
        // 手柄来源：把会变的 deviceId 换成 descriptor 派生的稳定硬件 pid，
        // 与 key/bind 帧统一，电视端才能把同一手柄的体感和按键归到同一玩家。
        // 提前到 sender 判空前算好：不连电视时 B 页也要按手柄分别显示实时角速度。
        int outPid = "PAD".equals(src) ? PhonePrefs.hwPid(this, padId) : padId;
        if ("PAD".equals(src)) {
            padFrameCount++;
            padGyroAxes = String.format("X%+.2f  Y%+.2f  Z%+.2f", gx, gy, gz);
            synchronized (PAD_IMU_AT) { PAD_IMU_AT.put(outPid, lastImuAt); }
            synchronized (PAD_GYRO_AXES) { PAD_GYRO_AXES.put(outPid, padGyroAxes); }
            synchronized (PAD_GYRO_MAG) { PAD_GYRO_MAG.put(outPid, String.format("%.2f", mag)); }
        } else {
            phoneFrameCount++;
        }
        if (sender == null) return;
        if ("CAMERA".equals(mode) || ("PHONE".equals(src) && cameraPhase != 0)) return;
        long sampled = ts / 1_000_000L;
        if (sampled <= 0 || sampled > lastImuAt + 25 || lastImuAt - sampled > 5000) sampled = lastImuAt;
        sender.sendFrame(src, outPid, sampled, gx, gy, gz, ax, ay, az);
        frameCount++;
    }

    @Override public void onConnected() {
        connState = embeddedHost(this)&&!remoteTarget?"已接入本机":"已连接电视";
        updateNotif(mode + " · "+connState);
        // 卡库以电视为主库：连接建立后由电视下发 cardspush，手机收到后覆盖本地（见 onCardsFromTv）。
        // 这里不主动上报，避免用手机旧库覆盖电视主库。
        // 但手柄名单必须主动上报：电视靠它知道接了几个手柄、在选角页给每台手柄预建名牌。
        // 关键：每次连接（含 TV 重启后的重连）都强制清签名重发。启动阶段 300ms 那次名单
        // 可能在 socket 未就绪时被 offer() 丢弃却记下了签名，不清就会永久漏发 → TV 贴不出名牌。
        lastPadRosterSig = "";
        reportPadRoster();
        // 心率广播：首页启动时采集已在 HeartRateManager 里独立跑着，桥连上后补发当前 bpm，
        // 电视运动记录立即可显示，不必等下一帧（手机体感/蓝牙手柄两种模式通用）。
        HeartRateManager.get().resendIfAny();
        // 手机体感(pid=0)绑定的玩家档案重连后补发给电视：TV 重启/桥接重连都不丢绑定。
        syncPhoneBind(this, phoneBindCard(this));
        // ★主动请求电视下发卡库，兜底 TV 在 hello 那次 cardspush 因握手竞态丢失的问题。
        // 延后一点等 TV 的 hello 下发先到，避免两次下发重复弹窗（onCardsFromTv 已做幂等，但体验更稳）。
        ui.postDelayed(() -> {
            if (isConnectedToTv()) requestCards();
        }, 600);
        // 通知 UI（玩家档案页）连接已建立，刷新按钮状态。
        ui.post(() -> { if (connCbListener != null) connCbListener.onConnected(); });
    }

    private static final String PREF_BIND = "dancephone_bind";
    private static final String KEY_PHONE_CARD = "phone_card_id";

    /** 手机体感玩家(pid=0)绑定的玩家档案 id（空=按接入顺序自动分配）。 */
    public static String phoneBindCard(Context c) {
        return c.getSharedPreferences(PREF_BIND, Context.MODE_PRIVATE).getString(KEY_PHONE_CARD, "");
    }

    public static void setPhoneBindCard(Context c, String cardId) {
        c.getSharedPreferences(PREF_BIND, Context.MODE_PRIVATE).edit()
                .putString(KEY_PHONE_CARD, cardId == null ? "" : cardId).apply();
    }

    /** 把手机体感玩家(pid=0)绑定的卡档案同步给电视：电视端 phonePadBinds[0] 按 pid 绑卡。 */
    public static void syncPhoneBind(Context c, String cardId) {
        BridgeService s = instance;
        if (s == null || s.sender == null) return;
        String name = "", avatar = "";
        int color = 0;
        if (cardId != null && !cardId.isEmpty()) {
            org.json.JSONArray arr = PhonePrefs.loadCardsJson(c);
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o != null && cardId.equals(o.optString("id", ""))) {
                    name = o.optString("name", "");
                    avatar = o.optString("avatar", "");
                    color = o.optInt("color", 0);
                    break;
                }
            }
        }
        // ★多人：手机体感绑卡按本机稳定 pid，电视端 phonePadBinds[pid] 各自绑卡
        s.sender.sendBind("PHONE", PhonePrefs.phonePid(s), cardId == null ? "" : cardId, name, color, avatar);
    }

    /**
     * 上报当前已连接手柄名单给电视。每台手柄带稳定硬件 pid + 绑定玩家档案，
     * 电视据此在选角页「有几个玩家就贴几张名牌」。模式B(PAD)才需要；模式A无手柄不发。
     * 变更 detect：只在名单变化时发，避免每帧刷屏。
     */
    private String lastPadRosterSig = "";
    private void reportPadRoster() {
        if (sender == null || hub == null || !sender.isConnected()) return;  // 未连上不发：不能记签名，否则连上后去重会永久漏发
        try {
            // 模式A(手机体感)没有手柄中转：上报空名单，让电视清掉上一次模式B残留的 PAD 名牌。
            java.util.List<SensorHub.Pad> pads = "PAD".equals(mode) ? hub.listPads()
                    : new java.util.ArrayList<SensorHub.Pad>();
            org.json.JSONArray arr = new org.json.JSONArray();
            StringBuilder sig = new StringBuilder();
            sig.append("mode=").append(mode).append(';');
            org.json.JSONArray cards = PhonePrefs.loadCardsJson(this);
            for (SensorHub.Pad p : pads) {
                String key = PhonePrefs.padKey(p);
                // 硬性规则：接了几个手柄就贴几张名牌。未绑定按键的手柄同样要上报，电视才能贴名牌。
                // 「未绑定按键设置不生效」只作用于按键透传（relayKey 里 translate 返回 -1 直接丢弃），
                // 绝不能把它当成"不进名单"——那会让电视名牌数少于手柄数，名牌数量规则失效。
                int hpid = PhonePrefs.hwPid(this, p.id);
                String cardId = PhonePrefs.padBind(this, key);
                String name = "", avatar = "";
                int color = 0;
                for (int i = 0; i < cards.length(); i++) {
                    org.json.JSONObject c = cards.optJSONObject(i);
                    if (c != null && cardId.equals(c.optString("id", ""))) {
                        name = c.optString("name", "");
                        color = c.optInt("color", 0);
                        avatar = c.optString("avatar", "");
                        break;
                    }
                }
                org.json.JSONObject item = new org.json.JSONObject();
                item.put("pid", hpid);
                if(pads.size()==1 && cardId.isEmpty()) item.put("preferredCard",phoneBindCard(this));
                item.put("key", key);
                item.put("cardId", cardId == null ? "" : cardId);
                item.put("name", name);
                item.put("color", color);
                item.put("avatar", avatar);
                arr.put(item);
                sig.append(hpid).append(':').append(cardId).append('|');
            }
            String s = sig.toString();
            if (s.equals(lastPadRosterSig)) return;   // 名单没变，不重复发
            lastPadRosterSig = s;
            sender.sendPads(arr);
        } catch (Exception ignored) {}
    }

    @Override public void onDisconnected(String reason) {
        connState = "未连接 · " + reason;
        // ★断线立刻清掉 UI 状态：功能键在连接期间保持最后页面，断线才隐藏，避免闪一下就没
        uiPage = 0; uiRoomSong = false; uiRoomHost = false; uiRoomSel = false; uiStateAt = 0;
        cameraPhase=0; cameraToken=0; cameraAvailable=false;
        // 断线期间上报的名单被 offer() 丢弃；清掉签名，重连后 onConnected 一定重发。
        lastPadRosterSig = "";
    }

    @Override public void onClock(long offsetMs, long rttMs) {
        this.clockOffsetMs = offsetMs;
        this.rttMs = rttMs;
    }

    private static String pendingTvCards = null;   // 待用户决策的电视卡库

    @Override public void onCardsFromTv(String cardsJson) {
        // 用户定稿(12-12 17:38)：连上电视/PAD 或点同步收到对端卡库时，若两端档案不一致，
        //   弹三选一（同步新增=合并 / 只保留手机端 / 只保留大屏端）由用户决定，不再静默覆盖。
        //   用户做选择后两端即同步，下次无差异不再弹；空库忽略，防止误清空。
        try {
            if (embeddedHost(this)&&!remoteTarget) {
                // Both activities use the same preferences. Never restore a stale roster over local edits.
                ui.post(() -> { if(cardsCbListener!=null)cardsCbListener.onCardsFromTv(); });
                return;
            }
            org.json.JSONArray tvArr = new org.json.JSONArray(cardsJson);
            if (tvArr.length() == 0) return;   // 空库忽略，防止误清空
            org.json.JSONObject summary = PhonePrefs.diffSummary(this, tvArr);
            boolean hasDiff = summary.optBoolean("hasDiff", false);
            // ★23:20 定稿：房间对局期间/刚结算不弹档案差异卡——此时两端战绩写入时序差会误报不一致，
            //  用户实测跳完一局两边手机都收到同步卡。此窗口内静默以对端为准刷新，不打扰用户。
            if (hasDiff && inRoomGameWindow()) {
                PhonePrefs.saveCardsJson(this, tvArr);
                ui.post(() -> { if (cardsCbListener != null) cardsCbListener.onCardsFromTv(); });
                return;
            }
            if (hasDiff && askCb != null) {
                pendingTvCards = cardsJson;
                ui.post(() -> askCb.onAskSync(cardsJson, summary));
                return;
            }
            // 无差异：以对端为准刷新（内容一致，不打扰用户）
            PhonePrefs.saveCardsJson(this, tvArr);
            ui.post(() -> {
                if (cardsCbListener != null) cardsCbListener.onCardsFromTv();
            });
        } catch (Exception ignored) {}
    }

    /** UI 决策后应用同步策略：mode=merge/phone/tv/skip；decisions=同名判定 [{name,action,newName}]。 */
    public static void applySyncDecision(String mode, org.json.JSONArray decisions) {
        BridgeService s = instance;
        if (s == null) return;
        try {
            if ("skip".equals(mode) || pendingTvCards == null) return;
            org.json.JSONArray tvArr = new org.json.JSONArray(pendingTvCards);
            org.json.JSONArray merged = PhonePrefs.mergeCards(s, tvArr, mode, decisions);
            PhonePrefs.saveCardsJson(s, merged);
            pendingTvCards = null;
            BridgeService.syncCards(merged.toString());   // 推回电视，让当前电视拿到合并后的全量
            s.ui.post(() -> {
                if (cardsCbListener != null) cardsCbListener.onCardsFromTv();
            });
        } catch (Exception ignored) {}
    }

    /** 合并本地与 TV 的运动记录：按时间戳(ts, 行索引8)去重，本地全部保留 + TV 新记录并入，按 ts 降序，上限 500。 */
    private static org.json.JSONArray mergeWorkoutHistory(org.json.JSONArray local, org.json.JSONArray tv) {
        org.json.JSONArray out = new org.json.JSONArray();
        java.util.HashMap<Long, org.json.JSONArray> byTs = new java.util.LinkedHashMap<>();
        java.util.ArrayList<Long> order = new java.util.ArrayList<>();
        if (local != null) for (int i = 0; i < local.length(); i++) {
            try {
                org.json.JSONArray row = local.getJSONArray(i);
                long ts = row.optLong(8, 0);
                if (ts <= 0) continue;           // 旧格式无 ts 的忽略（手机累计只认带 ts 的新记录）
                byTs.put(ts, row); order.add(ts);
            } catch (Exception ignored) {}
        }
        if (tv != null) for (int i = 0; i < tv.length(); i++) {
            try {
                org.json.JSONArray row = tv.getJSONArray(i);
                long ts = row.optLong(8, 0);
                if (ts <= 0) continue;
                if (!byTs.containsKey(ts)) order.add(ts);
                byTs.put(ts, row);               // 同 ts 以 TV 为准（主库权威）
            } catch (Exception ignored) {}
        }
        java.util.Collections.sort(order, java.util.Collections.reverseOrder());
        for (long ts : order) out.put(byTs.get(ts));
        while (out.length() > 500) out.remove(out.length() - 1);
        return out;
    }

    public interface cardsFromTvCb { void onCardsFromTv(); }
    private static cardsFromTvCb cardsCbListener;
    public static void setCardsFromTvCb(cardsFromTvCb cb) { cardsCbListener = cb; }

    /** 桥连接状态回调：档案页等 UI 在连上电视后刷新（显示同步/新增按钮）。 */
    public interface bridgeConnCb { void onConnected(); }
    private static bridgeConnCb connCbListener;
    public static void setBridgeConnCb(bridgeConnCb cb) { connCbListener = cb; }

    /** 卡库差异询问：tvJson=电视卡库；summary={cardsLocal,cardsTv,recordsLocal,recordsTv}。 */
    public interface cardsSyncAskCb { void onAskSync(String tvJson, org.json.JSONObject summary); }
    private static cardsSyncAskCb askCb;
    public static void setCardsSyncAskCb(cardsSyncAskCb cb) { askCb = cb; }

    @Override public void onBindBack(String key, int pid, String cardId) {
        // 电视换卡成功：更新本地绑定，下次按键 sendBoundCard 就发新卡，不会把卡打回旧的。
        if (pid == PhonePrefs.phonePid(this) && ("PHONE".equals(key)||key==null||key.isEmpty())) setPhoneBindCard(this,cardId);
        else if (key != null && !key.isEmpty()) PhonePrefs.setPadBind(this, key, cardId == null ? "" : cardId);
        ui.post(() -> {
            if (bindBackListener != null) bindBackListener.onBindBack(key, pid, cardId);
        });
    }

    @Override public void onRequestPads() {
        // TV 进选角页主动拉取：强制清签名 + 重发，兜底启动竞态/半开导致的名单漏发。
        lastPadRosterSig = "";
        reportPadRoster();
        // 同时重发手机体感绑定卡，确保 TV 建名牌前绑定信息已到位。
        syncPhoneBind(this, phoneBindCard(this));
    }

    public interface bindBackCb { void onBindBack(String key, int pid, String cardId); }
    private static bindBackCb bindBackListener;
    public static void setBindBackCb(bindBackCb cb) { bindBackListener = cb; }

    // ===== 电视 UI 状态（遥控页功能键文字/显隐用）=====
    private static volatile int uiPage = 0;          // 0=其它 1=歌曲页 2=收藏页 3=选角页
    private static volatile int uiSort = 0;
    private static volatile boolean uiDesc = false, uiSport = false, uiPk = false, uiFav = false;
    private static volatile boolean uiMultiGroup = false;   // 歌曲页当前排序是否有多个分组（决定功能键2显示）
    // ★房间2.0：房间歌曲页/房主标志（遥控页据此隐藏玩家的确认键）
    private static volatile boolean uiRoomSong = false, uiRoomHost = false, uiRoomSel = false;
    private static volatile long uiStateAt = 0;
    private static volatile int cameraPhase=0,cameraToken=0;
    private static volatile boolean cameraAvailable;
    @Override public void onCameraPhase(int phase,int token) {cameraToken=token;cameraPhase=phase;}
    @Override public void onCameraAvailable(boolean available) {cameraAvailable=available;}
    public static int cameraPhase(){return cameraPhase;}
    public static int cameraToken(){return cameraToken;}
    public static boolean cameraAvailable(){return uiStateFresh()&&cameraAvailable&&cameraPhase==0&&isConnectedToTv();}
    static MotionSender cameraSender(){BridgeService service=instance;return service==null?null:service.sender;}
    private static uiStateCb uiStateListener;
    public interface uiStateCb { void onUiState(); }
    public static void setUiStateCb(uiStateCb cb) { uiStateListener = cb; }
    @Override public void onUiState(int page, int sortMode, boolean desc, boolean sportOn, boolean pkReady,
                                    boolean fav, boolean multiGroup, boolean roomSong, boolean roomHost, boolean roomSel) {
        uiPage = page; uiSort = sortMode; uiDesc = desc;
        uiSport = sportOn; uiPk = pkReady; uiFav = fav;
        uiMultiGroup = multiGroup;
        uiRoomSong = roomSong; uiRoomHost = roomHost; uiRoomSel = roomSel;
        uiStateAt = System.currentTimeMillis();
        ui.post(() -> { if (uiStateListener != null) uiStateListener.onUiState(); });
    }
    /** 当前 TV 是否处于可显示功能键的页面；超过 3 秒没收到状态视为未连接/不在遥控场景。 */
    public static boolean uiStateFresh() { return System.currentTimeMillis() - uiStateAt < 3000L; }
    public static int uiPage() { return uiPage; }
    public static int uiSort() { return uiSort; }
    public static boolean uiDesc() { return uiDesc; }
    public static boolean uiSport() { return uiSport; }
    public static boolean uiPk() { return uiPk; }
    public static boolean uiFav() { return uiFav; }
    public static boolean uiMultiGroup() { return uiMultiGroup; }
    public static boolean uiRoomSong() { return uiRoomSong; }
    public static boolean uiRoomHost() { return uiRoomHost; }
    public static boolean uiRoomSel() { return uiRoomSel; }

    @Override public void onNowPlaying(String title, String artist, String version, String coverB64) {
        NowPlaying np = new NowPlaying(title, artist, version, coverB64);
        // ★01:05 修复档案/分数不一致弹框复发：TV 每2秒ping补推「正在播放」，只要标题非空就持续续期对局窗口。
        //  旧逻辑只在np内容"变化"时记时，一局歌2-3分钟内容不变→90秒窗口中途过期→结算卡库同步误弹差异卡。
        if (title != null && !title.isEmpty()) lastPlayingAtMs = System.currentTimeMillis();
        // 电视每次 ping 都会补推 np（2秒一次），内容没变就不重复刷新 UI/解码封面。
        NowPlaying old = nowPlaying;
        if (old != null && eq(old.title, title) && eq(old.artist, artist)
                && eq(old.version, version) && old.coverB64 != null
                && old.coverB64.length() == (coverB64 == null ? 0 : coverB64.length())) {
            return;
        }
        nowPlaying = np;
        nowPlayingCb cb = npCb;
        if (cb != null) ui.post(() -> cb.onNowPlaying(np));
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    // ---------- 心率广播：入口在首页，采集交给 HeartRateManager 单例 ----------
    public interface hrCb { void onHeartRate(int bpm, String state); }

    /** 注册心率状态回调（映射到 HeartRateManager 单例）。 */
    public static void setHrCb(hrCb cb) {
        if (cb == null) { HeartRateManager.get().setCb(null); return; }
        HeartRateManager.get().setCb((bpm, state) -> cb.onHeartRate(bpm, state));
    }

    /** 最近一次心率（超过 5 秒视为失效返回 0）。 */
    public static int currentHrBpm() { return HeartRateManager.get().currentBpm(); }
    public static String hrStatusText() { return HeartRateManager.get().statusText(); }

    /** 开始扫描连接心率广播设备（首页即可调用，不依赖桥服务是否在跑）。 */
    public static void startHeartRate(Context c) { HeartRateManager.get().start(c); }

    /** 断开心率采集。 */
    public static void stopHeartRate() { HeartRateManager.get().stop(); }

    /** 桥在线时把心率透传电视（手机体感/蓝牙手柄两种模式通用）。
     *  ★多人：带本机稳定 pid，电视按 pid 把心率贴到对应玩家名牌下。 */
    public static void sendHeartRateToTv(int bpm) {
        BridgeService s = instance;
        if (s != null && s.sender != null) s.sender.sendHeartRate(bpm, PhonePrefs.phonePid(s));
    }

    /** 无障碍服务查询：当前是否处于「手柄中转」桥接模式。 */
    public static boolean isPadRelaying() {
        BridgeService s = instance;
        return s != null && "PAD".equals(s.mode) && s.sender != null;
    }

    /** 是否已连上电视（C页角色卡管理只在连上后可用）。 */
    public static boolean isConnectedToTv() {
        BridgeService s = instance;
        return s != null && s.sender != null && s.sender.isConnected();
    }

    /** 当前桥接实际连接的目标 IP；未连接返回空串。玩家档案页据此校验是否连到首页填的地址。 */
    public static String connectedIp() {
        BridgeService s = instance;
        return (s != null && s.sender != null) ? s.sender.getHost() : "";
    }

    /** 首页保存的 IP（桥梁服务的唯一连接目标）。 */
    private static volatile boolean remoteTarget;
    public static void setRemoteTarget(boolean external){remoteTarget=external;}
    static boolean embeddedHost(android.content.Context c){
        String id=c.getPackageName();
        return "com.isdd.dancepad".equals(id)||"com.isdd.dancepad.github".equals(id);
    }
    public static String homeIp(android.content.Context c) {
        if(embeddedHost(c)&&!remoteTarget)return "127.0.0.1";
        String ip = c.getSharedPreferences("dancephone", MODE_PRIVATE).getString("tv_ip", "");
        return ip == null ? "" : ip.trim();
    }

    /** 选角认领帧（带玩家档案）透传给电视。 */
    public static void relaySelect(String src, int coach, int pid,
                                   String cardId, String name, int color, String avatar) {
        BridgeService s = instance;
        if (s != null && s.sender != null)
            s.sender.sendSelect(src, coach, pid, cardId, name, color, avatar);
    }

    /** 整份玩家档案库同步给电视（电视端合并，保留已有战绩）。 */
    public static void syncCards(String cardsJson) {
        BridgeService s = instance;
        if (s != null && s.sender != null) s.sender.sendCards(cardsJson);
    }

    /** 主动请求电视下发卡库：电视回 cardspush，手机比对差异弹窗。点同步按钮/连上兜底时调用。 */
    public static void requestCards() {
        BridgeService s = instance;
        if (s != null && s.sender != null) s.sender.sendReqCards();
    }

    /** 显式删除一张玩家档案。 */
    public static void syncCardDel(String cardId) {
        BridgeService s = instance;
        if (s != null && s.sender != null) s.sender.sendCardDel(cardId);
    }

    /** 手柄→玩家档案绑定同步给电视。pid 用 descriptor 派生的稳定硬件 pid，与按键/体感帧一致。 */
    public static void syncPadBind(String padKey, int deviceId, String cardId,
                                   String name, int color, String avatar) {
        BridgeService s = instance;
        if (s != null && s.sender != null)
            s.sender.sendBind(padKey, PhonePrefs.hwPid(s, deviceId), cardId, name, color, avatar);
    }

    /** 按键去重：亮屏时 Activity 与无障碍服务会对同一物理键各透传一次，25ms 内相同键只发一次。 */
    private static final Object KEY_DEDUP = new Object();
    private static long dedupAt = 0;
    private static int dedupPid = -1, dedupKc = -1, dedupAction = -1;

    /** 由 Activity 或无障碍服务转发来的按键（手柄或手机虚拟键），透传给电视。
     *  PAD 来源先按该手柄的映射表把物理键翻译成电视导航键（换玩家档案=虚拟键1000）。 */
    public static void relayKey(String src, int pid, int kc, int action) {
        BridgeService current=instance;
        if(current!=null&&"CAMERA".equals(current.mode))return;
        long now = System.currentTimeMillis();
        synchronized (KEY_DEDUP) {
            if (now - dedupAt < 25 && pid == dedupPid && kc == dedupKc && action == dedupAction) return;
            dedupAt = now; dedupPid = pid; dedupKc = kc; dedupAction = action;
        }
        lastRelayKeyAt = now;  // 熄屏下按键也算「有操作」
        BridgeService s = instance;
        if (s != null && s.sender != null) {
            int outKc = kc;
            int outPid = pid;
            if ("PAD".equals(src)) {
                // 玩家身份用 descriptor 派生的稳定 pid：左右两个同型号手柄也能精确区分、重连不变。
                outPid = PhonePrefs.hwPid(s, pid);
                // 三个虚拟功能键(1000/1001/1002)：不查映射表，直接透传给电视由它决策。
                if (!PhonePrefs.isFuncKey(kc)) {
                    String key = PhonePrefs.padKey(pid, 0, 0);
                    int[][] map = PhonePrefs.hasAnyBinding(s, key)
                            ? PhonePrefs.mapForMulti(s, key)          // 用户绑过：以用户绑定为准
                            : PhonePrefs.defaultMapForPad(s, pid);    // 未绑定：用型号默认预设
                    outKc = PhonePrefs.translate(map, kc);
                    if (outKc < 0) return;   // 默认与自定义都没这个键：丢弃
                    // 每次按键前把这台手柄的绑定卡同步一次（覆盖设备重连 deviceId 变化）。
                    sendBoundCard(s, outPid, key);
                }
            }
            s.sender.sendKey(src, outPid, outKc, action);
            if (android.view.KeyEvent.ACTION_DOWN == action) {
                s.keyCount++;
                s.lastKey = keyName(outKc) + " (" + outKc + ")";
            }
        }
    }

    /** 把手柄绑定的卡档案推给电视（电视据此按指定卡认领角色）。pid 为已转换的稳定硬件 pid。 */
    private static void sendBoundCard(BridgeService s, int pid, String key) {
        String cardId = PhonePrefs.padBind(s, key);
        if (cardId.isEmpty()) { s.sender.sendBind(key, pid, "", "", 0, ""); return; }
        org.json.JSONArray arr = PhonePrefs.loadCardsJson(s);
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o != null && cardId.equals(o.optString("id", ""))) {
                s.sender.sendBind(key, pid, cardId, o.optString("name", ""),
                        o.optInt("color", 0), o.optString("avatar", ""));
                return;
            }
        }
    }

    private static String keyName(int kc) {
        String s = android.view.KeyEvent.keyCodeToString(kc);
        return s == null ? ("键" + kc) : s.replace("KEYCODE_", "");
    }

    public static String stats() {
        BridgeService s = instance;
        if (s == null) return "服务未运行";
        StringBuilder b = new StringBuilder();
        b.append("连接：").append(s.connState);
        b.append("\n模式：").append("PAD".equals(s.mode) ? "模式B · 手柄中转" : "模式A · 手机体感");
        if ("PAD".equals(s.mode)) {
            // 手柄体感独立显示：即使不连电视也能看到三轴角速度在跳动，方便离线测试手柄。
            b.append("\n手柄角速度：").append(s.padGyroAxes).append(" rad/s");
            b.append("\n手柄帧数：").append(s.padFrameCount)
                    .append(s.padFrameCount > 0 ? " （正在出数）" : " （暂无数据，请晃动已配对手柄）");
        }
        b.append("\n手机角速度：").append(s.gyroMag).append(" rad/s");
        b.append("\n转发帧数：").append(s.frameCount);
        b.append("\n按键：").append(s.keyCount).append(" · 最近 ").append(s.lastKey);
        b.append("\n时钟偏移：").append((s.clockOffsetMs / 1000.0)).append(" s");
        b.append("\nRTT：").append(s.rttMs < 0 ? "测量中" : s.rttMs + " ms");
        return b.toString();
    }

    /** 手机体感页精简实时状态：只显示连接状态 + 手机角速度（用户要求，其它调试信息删除）。 */
    public static String statsPhone() {
        BridgeService s = instance;
        int pid = (s != null) ? PhonePrefs.phonePid(s) : PhonePrefs.cachedPhonePid();
        int no = pid % 10000;
        String gyro = (s == null || s.gyroMag == null) ? "-" : s.gyroMag;
        // ★12-09 23:07：普通屏状态区也显示体感号，一行「已连接 · 体感号 NNNN · 角速度 X.XX rad/s」。
        // 多人时靠体感号区分是哪部手机（方屏 connOnlyStatus 已有，普通屏此前遗漏）。
        String conn = (s == null || !isConnectedToTv()) ? "未连接" : "已连接";
        return conn + " · 体感号 " + no + " · 角速度 " + gyro + " rad/s";
    }

    /** 某台手柄最近是否在出体感数据（B 页列表精简显示用）。 */
    public static boolean padGyroAlive(int hwPid) {
        Long t;
        synchronized (PAD_IMU_AT) { t = PAD_IMU_AT.get(hwPid); }
        return t != null && SystemClock.elapsedRealtime() - t < 1200L;
    }
    /** 某台手柄最近三轴角速度（B 页列表精简角速度 / 详情页实时数据用），无数据显示 "-"。 */
    public static String padGyroAxesOf(int hwPid) {
        String s;
        synchronized (PAD_GYRO_AXES) { s = PAD_GYRO_AXES.get(hwPid); }
        return s == null ? "-" : s;
    }
    /** 某台手柄最近角速度模长（B 页列表最精简显示用），无数据显示 "-"。 */
    public static String padGyroMagOf(int hwPid) {
        String s;
        synchronized (PAD_GYRO_MAG) { s = PAD_GYRO_MAG.get(hwPid); }
        return s == null ? "-" : s;
    }

    /** 手柄是否已绑定按键（未绑定则手柄设置不生效，不上报电视）。 */
    public static boolean padConfigured(String key) {
        BridgeService s = instance;
        return s != null && PhonePrefs.hasAnyBinding(s, key);
    }

    public static boolean running() { return instance != null; }

    @Override public void onDestroy() {
        // 心率采集在 HeartRateManager 单例里，不随桥服务销毁
        if (sender != null) { sender.stop(); sender = null; }
        if (hub != null) { hub.stopPhone(); hub.stopAllPads(); }
        selfHealRunning = false;
        if (selfHealThread != null) { selfHealThread.interrupt(); selfHealThread = null; }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        if (Build.VERSION.SDK_INT >= 26) stopForeground(STOP_FOREGROUND_REMOVE);
        instance = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}

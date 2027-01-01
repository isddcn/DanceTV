package com.isdd.dancetv;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.view.InputDevice;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 体感手柄控制：蓝牙扫描/配对、已连接手柄枚举、陀螺仪读取、按键学习映射、A/B/C/D 判定。
 * 只做数据与逻辑，不做界面；界面在 MainActivity。
 */
public final class MotionController {
    // ---------- 按键学习映射 ----------
    private static final String PREF = "motion_ctrl";
    static final int ACT_BACK = 0, ACT_OK = 1, ACT_UP = 2, ACT_DOWN = 3, ACT_LEFT = 4, ACT_RIGHT = 5;
    private static final String[] ACT_KEYS = {"back", "ok", "up", "down", "left", "right"};
    private static final String[] ACT_NAMES = {"返回键", "确认键", "方向键-上", "方向键-下", "方向键-左", "方向键-右"};
    private static final int[] ACT_TARGETS = {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT
    };

    private final SharedPreferences prefs;
    private final int[] mapped = new int[6];   // 物理键码，0=未设置
    private int learning = -1;                 // 正在学习的动作下标

    public MotionController(Context c) {
        prefs = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        for (int i = 0; i < 6; i++) mapped[i] = prefs.getInt(ACT_KEYS[i], 0);
    }

    public int actionCount() { return 6; }
    public String actionName(int i) { return ACT_NAMES[i]; }
    public int mappedKey(int i) { return mapped[i]; }
    public static String keyName(int kc) {
        if (kc == 0) return "未设置";
        String s = KeyEvent.keyCodeToString(kc);
        return s == null ? ("键码 " + kc) : s;
    }
    public boolean hasMapping() {
        for (int m : mapped) if (m != 0) return true;
        return false;
    }

    /** 把物理键翻译成导航键；无映射时原样返回。 */
    public int remap(int physical) {
        for (int i = 0; i < 6; i++) if (mapped[i] != 0 && mapped[i] == physical) return ACT_TARGETS[i];
        return physical;
    }

    public void startLearning(int action) { learning = action; }
    public boolean isLearning() { return learning >= 0; }
    public void cancelLearning() { learning = -1; }

    /** 学习模式下记录按下的键；返回键(遥控器)视为取消，不记录。 */
    public boolean learn(int physical) {
        if (learning < 0) return false;
        if (physical == KeyEvent.KEYCODE_BACK) { learning = -1; return false; } // 遥控器返回键=取消
        return learnAny(physical);
    }

    /**
     * 透传手柄键专用：任意 keycode 都能绑定（含 KEYCODE_BACK）。
     * 手柄上把某键映射到"返回"时必须允许，不能用 learn() 的取消语义。
     */
    public boolean learnAny(int physical) {
        if (learning < 0 || physical <= 0) return false;
        int a = learning;
        learning = -1;
        mapped[a] = physical;
        prefs.edit().putInt(ACT_KEYS[a], physical).apply();
        return true;
    }

    public void clearMapping(int action) {
        mapped[action] = 0;
        prefs.edit().remove(ACT_KEYS[action]).apply();
    }

    // ---------- 已配对手柄记录（MAC -> 名称） ----------
    public void rememberPaired(String mac, String name) {
        prefs.edit().putString("paired_" + mac.toUpperCase(Locale.US), name == null ? "" : name).apply();
    }
    public String pairedName(String mac) {
        return prefs.getString("paired_" + mac.toUpperCase(Locale.US), null);
    }

    // ---------- 蓝牙扫描 / 配对 ----------
    public interface BtCb {
        void onFound(String name, String mac, boolean bonded);
        void onDiscoveryFinished();
        void onBond(String mac, int state);
        void onError(String msg);
    }

    public boolean btAvailable() { return BluetoothAdapter.getDefaultAdapter() != null; }
    public boolean btEnabled() {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        return a != null && a.isEnabled();
    }

    private BroadcastReceiver scanReceiver;

    public boolean startScan(Context c, final BtCb cb) {
        final BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) { cb.onError("蓝牙未开启"); return false; }
        stopScan(c);
        // 先把已配对设备列出来（很多手柄配对后系统蓝牙页只显示 MAC）
        try {
            for (BluetoothDevice d : a.getBondedDevices()) {
                cb.onFound(deviceName(d), d.getAddress(), true);
            }
        } catch (SecurityException se) {
            cb.onError("无蓝牙权限：" + se.getMessage());
        }
        scanReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                String action = intent.getAction();
                if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (d != null && d.getAddress() != null)
                        cb.onFound(deviceName(d), d.getAddress(),
                                d.getBondState() == BluetoothDevice.BOND_BONDED);
                } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                    cb.onDiscoveryFinished();
                } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action)) {
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (d != null && d.getAddress() != null)
                        cb.onBond(d.getAddress(), d.getBondState());
                }
            }
        };
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        try {
            if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(scanReceiver, f, Context.RECEIVER_EXPORTED);
            else c.registerReceiver(scanReceiver, f);
        } catch (Exception e) {
            scanReceiver=null;
            cb.onError("注册蓝牙接收器失败：" + e.getMessage());
            return false;
        }
        try {
            if (a.startDiscovery()) return true;
            cb.onError("启动扫描失败");
        } catch (SecurityException denied) {
            cb.onError("未获得蓝牙扫描权限");
        }
        stopScan(c);
        return false;
    }

    public void stopDiscovery() {
        BluetoothAdapter a=BluetoothAdapter.getDefaultAdapter();
        if(a!=null)try{if(a.isDiscovering())a.cancelDiscovery();}catch(SecurityException ignored){}
    }

    public void stopScan(Context c) {
        stopDiscovery();
        if (scanReceiver != null) {
            try { c.unregisterReceiver(scanReceiver); } catch (Exception ignored) {}
            scanReceiver = null;
        }
    }

    private static String deviceName(BluetoothDevice d) {
        String n = null;
        try { n = d.getName(); } catch (SecurityException ignored) {}
        return (n == null || n.isEmpty()) ? "未知设备" : n;
    }

    public void pair(String mac, final BtCb cb) {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null) { cb.onError("蓝牙不可用"); return; }
        try {
            BluetoothDevice d = a.getRemoteDevice(mac);
            if (d.getBondState() == BluetoothDevice.BOND_BONDED) { cb.onBond(mac, BluetoothDevice.BOND_BONDED); return; }
            stopDiscovery();
            if (!d.createBond()) cb.onError("配对请求失败");
        } catch (SecurityException se) { cb.onError("无配对权限：" + se.getMessage()); }
        catch (Exception e) { cb.onError("配对失败：" + e.getMessage()); }
    }

    // ---------- 已连接手柄枚举（InputDevice） ----------
    public static final class Pad {
        public int id;
        public int sensorDeviceId;   // 真正带陀螺仪的设备 id（PS4 手柄是独立的 "Motion Sensors" 附属设备，与手柄 id 不同）
        public String name;
        public int vid, pid;
        public boolean hasGyro, hasAccel;

        public String label() {
            String gyro = hasGyro ? " · 陀螺仪可用" : (Build.VERSION.SDK_INT < 31 ? " · 需 Android 12+" : " · 无陀螺仪");
            return String.format(Locale.US, "%s  [%04X:%04X]%s", name == null ? "手柄" : name, vid, pid, gyro);
        }
    }

    public List<Pad> listPads() {
        List<Pad> out = new ArrayList<>();
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null) continue;
            int src = d.getSources();
            boolean gamepad = (src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                    || (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
            if (!gamepad) continue;
            Pad p = new Pad();
            p.id = id; p.name = d.getName(); p.vid = d.getVendorId(); p.pid = d.getProductId();
            // ★修复(12-07 14:05)：陀螺仪常挂在独立的 IMU 附属 InputDevice（PS4 "Wireless Controller Motion Sensors"）。
            // 直接对手柄本体 getSensorManager() 会漏掉，导致有陀螺仪也显示"无陀螺仪"、无体感。与体感端 SensorHub 对齐。
            InputDevice sensorDev = resolveSensorDevice(d);
            p.sensorDeviceId = sensorDev != null ? sensorDev.getId() : id;
            if (sensorDev != null && Build.VERSION.SDK_INT >= 31) {
                try {
                    SensorManager sm = sensorDev.getSensorManager();
                    if (sm != null) {
                        p.hasGyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null;
                        p.hasAccel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null;
                    }
                } catch (Exception ignored) {}
            }
            out.add(p);
        }
        return out;
    }

    /** 取设备蓝牙 MAC（唯一、跨重连不变），反射兼容各版本。 */
    static String btMac(InputDevice d) {
        if (d == null) return null;
        String[] methodNames = {"getBluetoothAddress", "getUniqueId"};
        for (String mn : methodNames) {
            try {
                java.lang.reflect.Method m = InputDevice.class.getMethod(mn);
                Object v = m.invoke(d);
                if (v instanceof String && !((String) v).isEmpty()) return ((String) v).toUpperCase();
            } catch (Exception ignored) {}
        }
        return null;
    }

    private static boolean deviceHasGyro(InputDevice d) {
        if (d == null || Build.VERSION.SDK_INT < 31) return false;
        try {
            SensorManager sm = d.getSensorManager();
            return sm != null && sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null;
        } catch (Exception e) { return false; }
    }

    /** 找到某手柄真正提供陀螺仪的 InputDevice（PS4/JoyCon 的 IMU 常是独立 SENSOR 设备）。 */
    private static InputDevice resolveSensorDevice(InputDevice gamepad) {
        if (gamepad == null) return null;
        String mac = btMac(gamepad);
        String gname = gamepad.getName() == null ? "" : gamepad.getName();
        // ① 独立 SENSOR 设备 + 同 MAC（精确配对，绝不串手柄）
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.getId() == gamepad.getId()) continue;
            int src = d.getSources();
            boolean sensorOnly = (src & InputDevice.SOURCE_SENSOR) == InputDevice.SOURCE_SENSOR
                    && (src & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK)) == 0;
            if (!sensorOnly) continue;
            if (mac != null && !mac.isEmpty() && mac.equals(btMac(d)) && deviceHasGyro(d)) return d;
        }
        // ② 名字兜底：手柄名 = IMU 名去掉 Motion Sensors/IMU 后缀
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.getId() == gamepad.getId()) continue;
            int src = d.getSources();
            boolean sensorOnly = (src & InputDevice.SOURCE_SENSOR) == InputDevice.SOURCE_SENSOR
                    && (src & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK)) == 0;
            if (!sensorOnly || !deviceHasGyro(d)) continue;
            String dn = d.getName() == null ? "" : d.getName();
            String base = dn.replace(" Motion Sensors", "").replace(" IMU", "").trim();
            if (!gname.isEmpty() && gname.equals(base)) return d;
        }
        // ③ 部分设备（三星实测）：陀螺仪直接挂在手柄 InputDevice 自身
        if (Build.VERSION.SDK_INT >= 31
                && (gamepad.getSources() & InputDevice.SOURCE_SENSOR) == InputDevice.SOURCE_SENSOR
                && deviceHasGyro(gamepad)) {
            return gamepad;
        }
        return null;
    }

    // ---------- 陀螺仪读取（多手柄并发，按 deviceId 独立 listener） ----------
    public interface GyroCb { void onGyro(float x, float y, float z); }

    private static final class GyroStream {
        SensorManager sm;
        SensorEventListener listener;
    }
    private final java.util.Map<Integer, GyroStream> gyroStreams = new java.util.HashMap<>();

    /** deviceId=手柄 id；内部自动解析它的 IMU 附属设备。可多次调用启动多个手柄，互不覆盖。 */
    interface MotionCb { void sample(float x,float y,float z,float ax,float ay,float az); }
    public boolean startGyro(int deviceId, final GyroCb cb) {
        return startMotion(deviceId,(x,y,z,ax,ay,az)->cb.onGyro(x,y,z));
    }
    boolean startMotion(int deviceId, final MotionCb cb) {
        if (Build.VERSION.SDK_INT < 31) return false;
        InputDevice d = InputDevice.getDevice(deviceId);
        if (d == null) return false;
        InputDevice sensorDev = resolveSensorDevice(d);
        if (sensorDev == null) sensorDev = d;
        SensorManager sm = sensorDev.getSensorManager();
        if (sm == null) return false;
        final Sensor gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        if (gyro == null) return false;
        stopGyro(deviceId);
        final Sensor accel=sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        SensorEventListener listener = new SensorEventListener() {
            float ax,ay,az; long stamp;
            @Override public void onSensorChanged(SensorEvent e) {
                if(e.values.length<3)return;
                if(e.sensor==accel){ax=e.values[0];ay=e.values[1];az=e.values[2];stamp=e.timestamp;return;}
                if(e.sensor==gyro){
                    boolean valid=Math.abs(e.timestamp-stamp)<100000000L&&stamp!=0;
                    cb.sample(e.values[0],e.values[1],e.values[2],valid?ax:0,valid?ay:0,valid?az:0);
                }
            }
            @Override public void onAccuracyChanged(Sensor s, int a) {}
        };
        GyroStream gs = new GyroStream(); gs.sm = sm; gs.listener = listener;
        gyroStreams.put(deviceId, gs);
        if(!sm.registerListener(listener,gyro,SensorManager.SENSOR_DELAY_GAME)){stopGyro(deviceId);return false;}
        if(accel!=null)sm.registerListener(listener,accel,SensorManager.SENSOR_DELAY_GAME);
        return true;
    }

    public void stopGyro(int deviceId) {
        GyroStream gs = gyroStreams.remove(deviceId);
        if (gs != null && gs.sm != null && gs.listener != null) {
            try { gs.sm.unregisterListener(gs.listener); } catch (Exception ignored) {}
        }
    }

    public void stopGyro() {
        for (Integer id : new ArrayList<>(gyroStreams.keySet())) stopGyro(id);
        gyroStreams.clear();
    }

    // ---------- 五档判定：完美/超级/不错/还行/失误（内部代号 A/B/C/D/X）----------
    /** deltaMs = |检测时刻 - 动作中心|；durationMs = 动作窗口时长。 */
    static final long GOLD_MS = 180;
    static long acceptMs(long duration) { return Math.min(500L, duration * 3 / 2); }
    public static String grade(long deltaMs, long durationMs) {
        long ad = Math.abs(deltaMs);
        // ★用户定稿(12-06 17:40 试验版)：收紧一档——完美A 0-30%、很棒B 30-60%、不错C 60-90%、还行D>90%。
        // 全局压一档，让小苹果这类歌落到五星黄(10000~10999)。此前 40/80/120 太松。
        if (ad <= Math.min(150L, durationMs * 30 / 100)) return "A";
        if (ad <= Math.min(260L, durationMs * 60 / 100)) return "B";
        if (ad <= Math.min(380L, durationMs * 90 / 100)) return "C";
        return "D";
    }
    /** 权重×10：完美A=10(1.0)、很棒B=8(0.8)、不错C=5(0.5)、还行D=0(不加分)、失误X/E=0、黄金G=20(双倍A)。 */
    public static int points(String g) {
        if ("Y".equals(g)) return 20; // 黄金动作 G：双倍A（2.0 权重）
        if ("A".equals(g)) return 10;
        if ("B".equals(g)) return 8;
        if ("C".equals(g)) return 5;
        if ("D".equals(g)) return 0;
        if ("X".equals(g) || "E".equals(g)) return 0; // 失误只丢失本次得分
        return 0;
    }
    /** 中文评级显示名。 */
    public static String label(String g) {
        if ("A".equals(g)) return "完美";
        if ("B".equals(g)) return "很棒";
        if ("C".equals(g)) return "不错";
        if ("D".equals(g)) return "还行";
        if ("X".equals(g)) return "失误";
        if ("Y".equals(g)) return "YEAH!";
        return g;
    }
}

package com.isdd.dancephone;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.view.InputDevice;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * 统一采集层：手机自身 IMU + 多个已连接手柄的 IMU。
 * 每个来源独立注册监听，回调时带上来源标识与数值，交给上层打上 coach 推流。
 */
public final class SensorHub {
    public static final String SRC_PHONE = "PHONE";
    public static final String SRC_PAD = "PAD";

    public interface ImuCb {
        void onImu(String src, int padId, long ts,
                   float gx, float gy, float gz, float ax, float ay, float az);
    }

    public static final class Pad {
        public int id;                 // 手柄(GAMEPAD/JOYSTICK)设备 id，用于按键
        public int sensorDeviceId;     // 真正带陀螺仪的设备 id（可能与手柄 id 不同）
        public String name;
        public int vid, pid;
        public boolean hasGyro, hasAccel;
        public String label() {
            String gyro = hasGyro ? "陀螺仪可用" : (Build.VERSION.SDK_INT < 31 ? "需 Android 12+" : "无陀螺仪");
            return (name == null ? "手柄" : name) + " [" + String.format("%04X:%04X", vid, pid) + "] " + gyro;
        }
    }

    private final Context ctx;
    private final ImuCb cb;
    private final SensorManager phoneSm;
    private SensorEventListener phoneListener;

    // 每个手柄一套 listener：用 deviceId 区分，支持同时多个
    private final List<PadStream> padStreams = new ArrayList<>();

    public SensorHub(Context ctx, ImuCb cb) {
        this.ctx = ctx;
        this.cb = cb;
        this.phoneSm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
    }

    /** 枚举已连接的手柄（只看 GAMEPAD/JOYSTICK 设备，避免把 IMU 附属设备当新手柄）。 */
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

    /** 取设备蓝牙 MAC（唯一、跨重连不变），用于把 IMU 附属设备配回它的手柄。
     *  用反射调用 getBluetoothAddress/getUniqueId：这些方法 API31 才公开，反射可兼容所有编译/运行版本。 */
    private static String btMac(InputDevice d) {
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

    /** 有陀螺仪的设备。 */
    private static boolean hasGyro(InputDevice d) {
        if (d == null || Build.VERSION.SDK_INT < 31) return false;
        try {
            SensorManager sm = d.getSensorManager();
            return sm != null && sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null;
        } catch (Exception e) { return false; }
    }

    /**
     * 找到某手柄真正提供陀螺仪的 InputDevice。
     * 关键：不同手机系统对 PS4 / JoyCon 的 IMU 暴露方式不一样：
     *   1) 有的系统保留独立 SENSOR-only 设备，如 "Wireless Controller Motion Sensors" / "... IMU"；
     *   2) 三星实测会把 IMU 附属事件合并进手柄 InputDevice 本身，Sources 同时含 GAMEPAD/JOYSTICK 和 SENSOR，
     *      dumpsys input 里能看到 GYROSCOPE 已挂在该手柄 InputDevice 上。
     * 所以顺序必须是：独立 SENSOR 设备优先（MAC 精确、名字兜底），再回退到手柄自身（仅当它自己带 SENSOR source）。
     * 不能再按 VID 对 PS4/JoyCon 一刀切 return null：上一版就是这样把三星上的三个手柄体感全弄没了。
     * 同时仍要避免把手机全局传感器当手柄体感：只有手柄 InputDevice 自身声明了 SENSOR source，才允许回退到它自己。
     */
    private static InputDevice resolveSensorDevice(InputDevice gamepad) {
        if (gamepad == null) return null;
        String mac = btMac(gamepad);
        String gname = gamepad.getName() == null ? "" : gamepad.getName();
        // ① 独立 SENSOR 设备：同 MAC 优先（精确，绝不串手柄）。
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.getId() == gamepad.getId()) continue;
            int src = d.getSources();
            boolean sensorOnly = (src & InputDevice.SOURCE_SENSOR) == InputDevice.SOURCE_SENSOR
                    && (src & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK)) == 0;
            if (!sensorOnly) continue;
            if (mac != null && !mac.isEmpty() && mac.equals(btMac(d)) && hasGyro(d)) return d;
        }
        // ② 名字兜底：MAC 反射拿不到时，用「手柄名 = IMU 名去掉 IMU/Motion Sensors 后缀」配对。
        //    PS4: "Wireless Controller" ↔ "Wireless Controller Motion Sensors"
        //    JoyCon: "Nintendo Switch Left Joy-Con" ↔ "Nintendo Switch Left Joy-Con IMU"
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null || d.getId() == gamepad.getId()) continue;
            int src = d.getSources();
            boolean sensorOnly = (src & InputDevice.SOURCE_SENSOR) == InputDevice.SOURCE_SENSOR
                    && (src & (InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK)) == 0;
            if (!sensorOnly || !hasGyro(d)) continue;
            String dn = d.getName() == null ? "" : d.getName();
            String base = dn.replace(" Motion Sensors", "").replace(" IMU", "").trim();
            if (!gname.isEmpty() && gname.equals(base)) return d;
        }
        // ③ 三星实测：陀螺仪挂在手柄 InputDevice 自身，Sources 含 SENSOR，getSensorManager() 可用。
        //    这是 PS4 / 两只 JoyCon 在三星上恢复体感的关键回退路径。
        if (Build.VERSION.SDK_INT >= 31
                && (gamepad.getSources() & InputDevice.SOURCE_SENSOR) == InputDevice.SOURCE_SENSOR
                && hasGyro(gamepad)) {
            return gamepad;
        }
        return null;
    }

    /** 启动手机自身陀螺仪+加速度计。
     *  ★兼容版：无陀螺仪的廉价机（如 K-Touch W619 只有加速度计）用加速度变化率
     *  积分出等效角速度填进 gx/gy/gz，电视端按角速度模长阈值判定挥手，摇手机照样能玩。 */
    public boolean startPhone() {
        if (phoneSm == null) return false;
        final Sensor gyro = phoneSm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        final Sensor accel = phoneSm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (gyro == null && accel == null) return false;
        stopPhone();
        phoneListener = new SensorEventListener() {
            float[] g = new float[3], a = new float[3];   // 真实值
            float[] ea = new float[3];                    // 上一帧加速度（算变化量用）
            float[] simG = new float[3];                  // 等效角速度（无陀螺仪时发给电视）
            long lastAccelTs = 0;
            boolean hasAccelPrev = false;
            @Override public void onSensorChanged(SensorEvent e) {
                if (gyro != null && e.sensor == gyro && e.values.length >= 3) {
                    g[0] = e.values[0]; g[1] = e.values[1]; g[2] = e.values[2];
                    // ★多人：手机体感身份用本机稳定唯一 pid（多部手机连同一电视时各算独立玩家）
                    emit(SRC_PHONE, PhonePrefs.phonePid(ctx), e.timestamp, g, a);
                } else if (e.sensor == accel && e.values.length >= 3) {
                    a[0] = e.values[0]; a[1] = e.values[1]; a[2] = e.values[2];
                    if (gyro == null) {
                        // 无陀螺仪：加速度变化率(da/dt)近似等效角速度。
                        // 摇动时加速度在 ±9.8 之间快速变化，除以间隔得到较大的等效角速度，
                        // 乘系数缩放到电视 SHAKE_ON(4.5 rad/s) 量级。静止时加速度恒定→等效角速度≈0。
                        long now = e.timestamp;
                        if (hasAccelPrev && now > lastAccelTs) {
                            // ★SensorEvent.timestamp 单位是纳秒。原来除以 1e6 得到的是毫秒(约10~20)，
                            // 导致下面 dt<0.5f 判断永远不成立、emit 从不执行——角速度恒为"-"、无体感判定。
                            // 必须除以 1e9 才是秒。
                            float dt = (now - lastAccelTs) / 1_000_000_000f; // 纳秒→秒
                            if (dt < 0.015f) return;
                            if (dt <= 0.08f) {
                                // 归一到 20ms 基准，对高频采样先合并，再用时间常数平滑。
                                float alpha = 1f - (float)Math.exp(-dt / 0.012f);
                                for (int i = 0; i < 3; i++) {
                                    float v = (a[i] - ea[i]) * 0.022f / dt;
                                    simG[i] += alpha * (v - simG[i]);
                                }
                                emit(SRC_PHONE, PhonePrefs.phonePid(ctx), now, simG, a);
                            } else java.util.Arrays.fill(simG, 0f);
                        }
                        ea[0] = a[0]; ea[1] = a[1]; ea[2] = a[2];
                        lastAccelTs = now;
                        hasAccelPrev = true;
                    }
                }
            }
            @Override public void onAccuracyChanged(Sensor s, int ac) {}
        };
        boolean ok = gyro != null && phoneSm.registerListener(phoneListener, gyro, SensorManager.SENSOR_DELAY_GAME);
        boolean hasAccel = accel != null && phoneSm.registerListener(phoneListener, accel, SensorManager.SENSOR_DELAY_GAME);
        if (!ok && (gyro != null || !hasAccel)) { stopPhone(); return false; }
        return true;
    }

    public void stopPhone() {
        if (phoneSm != null && phoneListener != null) {
            try { phoneSm.unregisterListener(phoneListener); } catch (Exception ignored) {}
        }
        phoneListener = null;
    }

    /** 启动某个手柄的 IMU（API31+）。可多次调用启动多个手柄。
     *  deviceId 是 GAMEPAD 设备 id；陀螺仪可能在同 MAC 的独立 IMU 设备上（PS4/JoyCon），
     *  此处按 MAC 找到真正的传感器设备再注册监听，回调仍用原手柄 id 上报，玩家身份不变。 */
    public boolean startPad(int deviceId) {
        if (Build.VERSION.SDK_INT < 31) return false;
        InputDevice gamepad = InputDevice.getDevice(deviceId);
        if (gamepad == null) return false;
        InputDevice sensorDev = resolveSensorDevice(gamepad);
        if (sensorDev == null) return false;
        PadStream existing = findPad(deviceId);
        if (existing != null) {
            // 已启动但传感器设备变了（如 PS4 独立 IMU 设备刚就绪、之前误注册到手机全局陀螺仪）：
            // 必须卸载重装到正确的设备，否则手柄晃动永远没数据、要关开 B 模式才恢复。
            if (existing.sensorDeviceId == sensorDev.getId()) return true;
            stopPad(deviceId);
        }
        SensorManager sm;
        try { sm = sensorDev.getSensorManager(); } catch (Exception e) { return false; }
        if (sm == null) return false;
        final Sensor gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        final Sensor accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (gyro == null) return false;
        PadStream ps = new PadStream(deviceId, sm);
        ps.sensorDeviceId = sensorDev.getId();
        ps.gyro = gyro; ps.accel = accel;
        ps.listener = new SensorEventListener() {
            float[] g = new float[3], a = new float[3];
            @Override public void onSensorChanged(SensorEvent e) {
                if (e.sensor == gyro && e.values.length >= 3) {
                    g[0] = e.values[0]; g[1] = e.values[1]; g[2] = e.values[2];
                    emit(SRC_PAD, deviceId, e.timestamp, g, a);
                } else if (accel != null && e.sensor == accel && e.values.length >= 3) {
                    a[0] = e.values[0]; a[1] = e.values[1]; a[2] = e.values[2];
                }
            }
            @Override public void onAccuracyChanged(Sensor s, int ac) {}
        };
        if (!sm.registerListener(ps.listener, gyro, SensorManager.SENSOR_DELAY_GAME)) return false;
        if (accel != null) sm.registerListener(ps.listener, accel, SensorManager.SENSOR_DELAY_GAME);
        padStreams.add(ps);
        return true;
    }

    public void stopPad(int deviceId) {
        PadStream ps = findPad(deviceId);
        if (ps == null) return;
        try { ps.sm.unregisterListener(ps.listener); } catch (Exception ignored) {}
        padStreams.remove(ps);
    }

    public void stopAllPads() {
        for (PadStream ps : padStreams) {
            try { ps.sm.unregisterListener(ps.listener); } catch (Exception ignored) {}
        }
        padStreams.clear();
    }

    /**
     * 强制重新注册所有 IMU 监听。锁屏后系统可能把 SensorEventListener 挂起，
     * 解锁后重新 registerListener 才能让陀螺仪数据恢复。
     * 返回 (是否手机陀螺仪, 成功重启的手柄数)。
     */
    public boolean[] restartAll(boolean phoneMode) {
        boolean phoneOk = false;
        if (phoneMode) {
            stopPhone();
            phoneOk = startPhone();
        } else {
            // 手柄：先枚举，只有拿到手柄才卸载旧监听再重装。
            // 关键：亮屏/锁屏过渡瞬间 listPads() 可能为空，若此时先 stopAllPads
            // 会把正在出数的陀螺仪清掉且装不回 → 数据断、要解锁才恢复（按返回键亮屏掉线根因）。
            List<Pad> pads = listPads();
            if (pads == null || pads.isEmpty()) return new boolean[]{false}; // 拿不到手柄就不动现有监听
            stopAllPads();
            for (Pad p : pads) if (startPad(p.id)) phoneOk = true;
        }
        return new boolean[]{phoneOk};
    }

    public boolean isPadRunning(int deviceId) { return findPad(deviceId) != null; }

    /** 只重启一台手柄的 IMU 监听（自愈用，不动其它正在出数的手柄）。 */
    public boolean restartPad(int deviceId) {
        stopPad(deviceId);
        return startPad(deviceId);
    }

    private PadStream findPad(int deviceId) {
        for (PadStream ps : padStreams) if (ps.id == deviceId) return ps;
        return null;
    }

    private void emit(String src, int padId, long ts, float[] g, float[] a) {
        if (cb != null) cb.onImu(src, padId, ts, g[0], g[1], g[2], a[0], a[1], a[2]);
    }

    public void release() {
        stopPhone();
        stopAllPads();
    }

    /**
     * 判断一个输入 source 是否来自手柄/外接输入设备。
     * 关键：手柄十字方向键的 source 通常是 SOURCE_DPAD（而非 SOURCE_GAMEPAD），
     * 只认 SOURCE_GAMEPAD 会把方向键当手机导航键放过，电视就收不到。
     */
    public static boolean isGamepadSource(int src) {
        int mask = InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK | InputDevice.SOURCE_DPAD;
        return (src & mask) != 0;
    }

    public static boolean isGamepadKey(KeyEvent e) {
        return e != null && isGamepadSource(e.getSource());
    }

    /**
     * 导航/手柄操作类按键。熄屏后无障碍服务拿不到 MotionEvent 轴事件，且 KeyEvent 的
     * source 经常丢失/变化，不能再靠 source 判定。只要 keycode 属于这些，就当作手柄
     * 操作透传给电视（仅限桥接模式下）。十字键通常会被系统转成 DPAD keycode。
     */
    public static boolean isNavKey(int kc) {
        switch (kc) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_DPAD_UP_LEFT:
            case KeyEvent.KEYCODE_DPAD_UP_RIGHT:
            case KeyEvent.KEYCODE_DPAD_DOWN_LEFT:
            case KeyEvent.KEYCODE_DPAD_DOWN_RIGHT:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_BUTTON_B:
            case KeyEvent.KEYCODE_BUTTON_X:
            case KeyEvent.KEYCODE_BUTTON_Y:
            case KeyEvent.KEYCODE_BUTTON_L1:
            case KeyEvent.KEYCODE_BUTTON_R1:
            case KeyEvent.KEYCODE_BUTTON_L2:
            case KeyEvent.KEYCODE_BUTTON_R2:
            case KeyEvent.KEYCODE_BUTTON_START:
            case KeyEvent.KEYCODE_BUTTON_SELECT:
            case KeyEvent.KEYCODE_BUTTON_THUMBL:
            case KeyEvent.KEYCODE_BUTTON_THUMBR:
            // 以下为更多标准 HID 手柄通用按键，覆盖 PS/Xbox/Switch/杂牌手柄：
            case KeyEvent.KEYCODE_BUTTON_C:
            case KeyEvent.KEYCODE_BUTTON_Z:
            case KeyEvent.KEYCODE_BUTTON_MODE:
            case KeyEvent.KEYCODE_BUTTON_1:
            case KeyEvent.KEYCODE_BUTTON_2:
            case KeyEvent.KEYCODE_BUTTON_3:
            case KeyEvent.KEYCODE_BUTTON_4:
            case KeyEvent.KEYCODE_BUTTON_5:
            case KeyEvent.KEYCODE_BUTTON_6:
            case KeyEvent.KEYCODE_BUTTON_7:
            case KeyEvent.KEYCODE_BUTTON_8:
            case KeyEvent.KEYCODE_BUTTON_9:
            case KeyEvent.KEYCODE_BUTTON_10:
            case KeyEvent.KEYCODE_BUTTON_11:
            case KeyEvent.KEYCODE_BUTTON_12:
            case KeyEvent.KEYCODE_BUTTON_13:
            case KeyEvent.KEYCODE_BUTTON_14:
            case KeyEvent.KEYCODE_BUTTON_15:
            case KeyEvent.KEYCODE_BUTTON_16:
                return true;
            default:
                return false;
        }
    }

    /** 手机系统功能键：这些键必须留给手机，绝不能透传/吞掉。 */
    public static boolean isSystemKey(int kc) {
        switch (kc) {
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_MUTE:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_SLEEP:
            case KeyEvent.KEYCODE_WAKEUP:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_RECENT_APPS:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_NOTIFICATION:
            case KeyEvent.KEYCODE_HEADSETHOOK:
            case KeyEvent.KEYCODE_CAMERA:
                return true;
            default:
                return false;
        }
    }

    private static final class PadStream {
        int id;
        int sensorDeviceId;   // 实际注册监听的传感器设备 id（PS4/JoyCon 独立 IMU 设备，可能 != id）
        SensorManager sm;
        Sensor gyro, accel;
        SensorEventListener listener;
        PadStream(int id, SensorManager sm) { this.id = id; this.sm = sm; }
    }
}

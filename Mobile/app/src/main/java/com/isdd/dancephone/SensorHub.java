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
        public int id;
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

    /** 枚举已连接的手柄 */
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
            if (Build.VERSION.SDK_INT >= 31) {
                try {
                    SensorManager sm = d.getSensorManager();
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

    /** 启动手机自身陀螺仪+加速度计 */
    public boolean startPhone() {
        if (phoneSm == null) return false;
        final Sensor gyro = phoneSm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        final Sensor accel = phoneSm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (gyro == null && accel == null) return false;
        stopPhone();
        phoneListener = new SensorEventListener() {
            float[] g = new float[3], a = new float[3];
            @Override public void onSensorChanged(SensorEvent e) {
                if (e.sensor == gyro && e.values.length >= 3) {
                    g[0] = e.values[0]; g[1] = e.values[1]; g[2] = e.values[2];
                    emit(SRC_PHONE, 0, e.timestamp, g, a);
                } else if (e.sensor == accel && e.values.length >= 3) {
                    a[0] = e.values[0]; a[1] = e.values[1]; a[2] = e.values[2];
                }
            }
            @Override public void onAccuracyChanged(Sensor s, int ac) {}
        };
        if (gyro != null) phoneSm.registerListener(phoneListener, gyro, SensorManager.SENSOR_DELAY_GAME);
        if (accel != null) phoneSm.registerListener(phoneListener, accel, SensorManager.SENSOR_DELAY_GAME);
        return gyro != null;
    }

    public void stopPhone() {
        if (phoneSm != null && phoneListener != null) {
            try { phoneSm.unregisterListener(phoneListener); } catch (Exception ignored) {}
        }
        phoneListener = null;
    }

    /** 启动某个手柄的 IMU（API31+）。可多次调用启动多个手柄。 */
    public boolean startPad(int deviceId) {
        if (Build.VERSION.SDK_INT < 31) return false;
        if (findPad(deviceId) != null) return true; // 已启动
        InputDevice d = InputDevice.getDevice(deviceId);
        if (d == null) return false;
        SensorManager sm;
        try { sm = d.getSensorManager(); } catch (Exception e) { return false; }
        if (sm == null) return false;
        final Sensor gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
        final Sensor accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (gyro == null) return false;
        PadStream ps = new PadStream(deviceId, sm);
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
        sm.registerListener(ps.listener, gyro, SensorManager.SENSOR_DELAY_GAME);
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

    /** 当前真正已启动陀螺仪采集的手柄 id（可能比 listPads 少：手柄刚连上还没注册成功）。 */
    public java.util.List<Integer> startedPadIds() {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        for (PadStream ps : padStreams) out.add(ps.id);
        return out;
    }

    /** 手机自身体感是否正在采集。 */
    public boolean phoneCapturing() { return phoneListener != null; }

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
        SensorManager sm;
        Sensor gyro, accel;
        SensorEventListener listener;
        PadStream(int id, SensorManager sm) { this.id = id; this.sm = sm; }
    }
}

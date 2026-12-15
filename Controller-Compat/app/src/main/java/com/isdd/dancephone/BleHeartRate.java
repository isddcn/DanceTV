package com.isdd.dancephone;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 小米手环「运动心率广播」接收器（标准 BLE Heart Rate Service）。
 * 前提：手环需在本机设置里开启「心率广播」（固件要新），无需连手机/无需配对。
 *   Service  UUID 0x180D, Characteristic UUID 0x2A37, CCCD 0x2902
 *   notify 数据: byte0=flags, bit0=1 则心率=uint16(byte1|byte2<<8)，否则=uint8(byte1)
 * 与经典蓝牙 SPP（体感那条被 mi_connect 占用的通道）完全独立。
 */
public final class BleHeartRate {
    private static final String TAG = "BleHeartRate";
    public static final UUID UUID_HRS = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    public static final UUID UUID_HRM = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    public static final UUID UUID_CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final long SCAN_TIMEOUT_MS = 20000L;

    public interface Callback {
        void onScanStarted();
        void onFound(String name, String addr);
        void onConnected(String name);
        void onHeartRate(int bpm);
        void onDisconnected(String reason);
        void onError(String msg);
    }

    private final Context ctx;
    private final Callback cb;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private volatile boolean scanning;
    private volatile boolean wantReconnect = false;  // 用户开启了心率广播=期望保持连接；主动停止时不重连
    private int reconnectFailCount = 0;              // 连续自动重连失败次数，超过后退回全量扫描
    private final List<Integer> rates = new ArrayList<>();

    private static final String PREF_HR = "hr_band_pref";
    private static final String KEY_LAST_ADDR = "last_addr";
    private static final String KEY_LAST_NAME = "last_name";

    /** 被动断开后自动重连上次设备：直连 MAC 最快；失败多次退回全量扫描。 */
    private final Runnable reconnectTask = () -> {
        if (!wantReconnect) return;
        String addr = lastAddr();
        if (addr == null || addr.isEmpty() || reconnectFailCount >= 3) { startScan(); return; }
        reconnectToLast(addr);
    };

    private String lastAddr() {
        return ctx.getSharedPreferences(PREF_HR, Context.MODE_PRIVATE).getString(KEY_LAST_ADDR, "");
    }
    private String lastName() {
        return ctx.getSharedPreferences(PREF_HR, Context.MODE_PRIVATE).getString(KEY_LAST_NAME, "");
    }
    private void saveLastDevice(BluetoothGatt g) {
        try {
            BluetoothDevice d = g.getDevice();
            String addr = d.getAddress();
            if (addr == null || addr.isEmpty()) return;
            String nm = d.getName();
            ctx.getSharedPreferences(PREF_HR, Context.MODE_PRIVATE).edit()
                    .putString(KEY_LAST_ADDR, addr)
                    .putString(KEY_LAST_NAME, nm == null ? "" : nm).apply();
        } catch (SecurityException ignored) {}
    }
    private void reconnectToLast(String addr) {
        if (!wantReconnect) return;
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter a = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) {
            ui.postDelayed(reconnectTask, 5000L); // 蓝牙未开，稍后再试
            return;
        }
        BluetoothDevice dev;
        try { dev = a.getRemoteDevice(addr); }
        catch (Exception e) { startScan(); return; }
        String nm = lastName();
        cb.onFound(nm.isEmpty() ? "上次心率设备" : nm, addr);
        reconnectFailCount++;
        connect(dev);
    }

    private final Runnable scanTimeout = new Runnable() {
        @Override public void run() {
            if (!scanning) return;
            stopScan();
            cb.onError("未发现心率手环（本次扫到 " + scanSeenCount + " 个蓝牙设备）。"
                    + "请确认手环已开启「心率广播」、手机蓝牙已打开、手环在 10 米内；"
                    + "若手环已被小米运动健康 App 连接，请先断开该连接");
        }
    };

    public BleHeartRate(Context ctx, Callback cb) {
        this.ctx = ctx.getApplicationContext();
        this.cb = cb;
    }

    public boolean isConnected() { return gatt != null; }
    /** 本次连接收到的全部心率值（平均/最大由此算）。 */
    public List<Integer> getRates() { return rates; }

    /** 当前系统是否支持 BLE 心率广播扫描（BluetoothLeScanner 需 API21+/Android 5.0+）。
     *  ★不支持时调用方应直接隐藏心率广播入口按钮，而不是显示一个点了只报错的按钮。 */
    public static boolean heartRateSupported() {
        return android.os.Build.VERSION.SDK_INT >= 21;
    }

    /** 需要运行时申请的权限（供 Activity 请求）。
     *  ★本 App targetSdk=28，系统一律按旧规则校验 BLE 扫描：任何系统版本都必须要 ACCESS_FINE_LOCATION，
     *  即便设备是 Android 12+ 且已授予 BLUETOOTH_SCAN，缺定位权限仍会 startScan 抛 SecurityException 扫不到。 */
    public static String[] requiredPermissions() {
        List<String> ps = new ArrayList<>();
        ps.add(Manifest.permission.ACCESS_FINE_LOCATION);
        if (Build.VERSION.SDK_INT >= 31) {
            ps.add(Manifest.permission.BLUETOOTH_SCAN);
            ps.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        return ps.toArray(new String[0]);
    }

    private boolean hasPermission() {
        // API23 以下权限安装时一次性授予，没有运行时权限概念
        if (android.os.Build.VERSION.SDK_INT < 23) return true;
        for (String p : requiredPermissions()) {
            if (ctx.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    public boolean startScan() {
        // BLE 扫描 API21 起才有（4.3/4.4 需 startLeScan 老接口）；本兼容版最低 4.0，
        // 低于 21 直接给提示，不调用高版本接口，避免 NoSuchMethodError 崩溃。
        if (android.os.Build.VERSION.SDK_INT < 21) {
            cb.onError("当前安卓版本过低，不支持心率蓝牙广播（需 Android 5.0 以上）");
            return false;
        }
        if (!hasPermission()) { cb.onError("缺少蓝牙/定位权限，请在系统设置里给舞动TV授权"); return false; }
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) { cb.onError("本设备没有蓝牙"); return false; }
        if (!adapter.isEnabled()) { cb.onError("请先打开手机蓝牙"); return false; }
        disconnect();
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { cb.onError("本设备不支持 BLE 扫描，无法接收心率广播"); return false; }
        scanning = true;
        rates.clear();
        scanSeenCount = 0;
        ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        try {
            // 不做硬件过滤，兼容广播包里不带 service UUID 的固件；在 onScanResult 里自行判断。
            scanner.startScan(null, settings, scanCb);
        } catch (SecurityException e) {
            scanning = false;
            cb.onError("蓝牙权限被拒绝，请在系统设置里授权");
            return false;
        }
        ui.postDelayed(scanTimeout, SCAN_TIMEOUT_MS);
        cb.onScanStarted();
        wantReconnect = true;   // 用户开启了心率广播：之后被动断开要自动重连
        reconnectFailCount = 0;
        return true;
    }

    public void stopScan() {
        ui.removeCallbacks(scanTimeout);
        if (scanning && scanner != null) {
            try { scanner.stopScan(scanCb); } catch (Exception ignored) {}
        }
        scanning = false;
    }

    private int scanSeenCount = 0;   // 本次扫描看到的 BLE 设备总数（诊断用）

    private final ScanCallback scanCb = new ScanCallback() {
        @Override public void onScanResult(int callbackType, ScanResult result) {
            if (!scanning) return;
            BluetoothDevice dev = result.getDevice();
            // Android 12+ 扫描回调里 dev.getName() 常返回 null（名字在扫描响应包里），
            // 必须从 ScanRecord 取名字，否则小米手环会被误判为非心率设备漏掉。
            String name = null;
            if (result.getScanRecord() != null) name = result.getScanRecord().getDeviceName();
            if (name == null || name.isEmpty()) {
                try { name = dev.getName(); } catch (SecurityException e) { name = null; }
            }
            String nm = name == null ? "" : name;
            boolean hrService = false;
            StringBuilder uuidDump = new StringBuilder();
            if (result.getScanRecord() != null) {
                List<android.os.ParcelUuid> svcs = result.getScanRecord().getServiceUuids();
                if (svcs != null) for (android.os.ParcelUuid p : svcs) {
                    if (p == null) continue;
                    if (uuidDump.length() > 0) uuidDump.append(",");
                    uuidDump.append(p.getUuid());
                    if (UUID_HRS.equals(p.getUuid())) hrService = true;
                }
            }
            scanSeenCount++;
            // 诊断日志：每个扫到的 BLE 设备都记下来，便于判断手环到底有没有在广播。
            Log.i(TAG, "BLE seen: name=" + nm + " addr=" + dev.getAddress()
                    + " rssi=" + result.getRssi() + " svc=[" + uuidDump + "]");
            String low = nm.toLowerCase(Locale.ROOT);
            // 放宽匹配：广播带 0x180D，或名字含小米/手环/band/smart 关键词都尝试连接。
            boolean miBand = low.contains("band") || low.contains("xiaomi") || low.contains("mi smart")
                    || low.contains("mi band") || low.contains("手环") || low.contains("smart band")
                    || low.contains("heart") || low.contains("hr");
            if (!hrService && !miBand) return; // 只关心心率设备 / 小米手环
            stopScan();
            cb.onFound(nm.isEmpty() ? "未知设备" : nm, dev.getAddress());
            connect(dev);
        }
        @Override public void onScanFailed(int errorCode) {
            scanning = false;
            cb.onError("蓝牙扫描失败（code=" + errorCode + "）");
        }
    };

    private void connect(BluetoothDevice dev) {
        disconnect();
        try { gatt = dev.connectGatt(ctx, false, gattCb); }
        catch (SecurityException e) { cb.onError("蓝牙连接权限被拒绝"); }
    }

    private final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @Override public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                Log.i(TAG, "GATT connected, discovering services");
                g.discoverServices();
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                String base = status == 0 ? "已断开" : "连接中断（status=" + status + "）";
                cb.onDisconnected(wantReconnect ? base + "，正在自动重连…" : base);
                try { g.close(); } catch (Exception ignored) {}
                gatt = null;
                if (wantReconnect) {
                    ui.removeCallbacks(reconnectTask);
                    ui.postDelayed(reconnectTask, 1500L); // 1.5 秒后自动重连上次设备
                }
            }
        }
        @Override public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) { cb.onError("发现服务失败（status=" + status + "）"); return; }
            BluetoothGattService hrs = g.getService(UUID_HRS);
            if (hrs == null) { cb.onError("设备没有心率服务（0x180D）"); return; }
            BluetoothGattCharacteristic hrm = hrs.getCharacteristic(UUID_HRM);
            if (hrm == null) { cb.onError("设备没有心率测量特征值（0x2A37）"); return; }
            if (!g.setCharacteristicNotification(hrm, true)) { cb.onError("订阅心率通知失败"); return; }
            BluetoothGattDescriptor d = hrm.getDescriptor(UUID_CCCD);
            if (d != null) {
                d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                g.writeDescriptor(d);
            } else {
                announceConnected(g);
            }
        }
        @Override public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (UUID_CCCD.equals(d.getUuid())) announceConnected(g);
        }
        @Override public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            if (!UUID_HRM.equals(ch.getUuid())) return;
            byte[] v = ch.getValue();
            if (v == null || v.length < 2) return;
            int flag = v[0] & 0xFF;
            int bpm;
            if ((flag & 0x01) != 0) {
                if (v.length < 3) return;
                bpm = (v[1] & 0xFF) | ((v[2] & 0xFF) << 8);
            } else {
                bpm = v[1] & 0xFF;
            }
            if (bpm < 30 || bpm > 240) return; // 过滤异常值
            final int hr = bpm;
            rates.add(hr);
            ui.post(() -> cb.onHeartRate(hr));
        }
    };

    private void announceConnected(BluetoothGatt g) {
        saveLastDevice(g);              // 记住上次设备，供断开后自动重连
        reconnectFailCount = 0;
        String name = "";
        try { name = g.getDevice().getName(); } catch (SecurityException ignored) {}
        cb.onConnected(name == null || name.isEmpty() ? "心率设备" : name);
    }

    public void disconnect() {
        stopScan();
        if (gatt != null) {
            try { gatt.disconnect(); gatt.close(); } catch (Exception ignored) {}
            gatt = null;
        }
    }

    /** 用户主动停止：关掉自动重连、清掉待执行任务，不再重连。 */
    public void stopForUser() {
        wantReconnect = false;
        ui.removeCallbacks(reconnectTask);
        disconnect();
    }
}

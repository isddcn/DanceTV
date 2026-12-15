package com.isdd.dancetv;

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
    private final List<Integer> rates = new ArrayList<>();

    private final Runnable scanTimeout = new Runnable() {
        @Override public void run() {
            if (!scanning) return;
            stopScan();
            cb.onError("未发现心率设备。请确认手环已开启「心率广播」、电视蓝牙已打开，且手环在 10 米内");
        }
    };

    public BleHeartRate(Context ctx, Callback cb) {
        this.ctx = ctx.getApplicationContext();
        this.cb = cb;
    }

    public boolean isConnected() { return gatt != null; }
    /** 本次连接收到的全部心率值（平均/最大由此算）。 */
    public List<Integer> getRates() { return rates; }

    /** 需要运行时申请的权限（供 Activity 请求）。 */
    public static String[] requiredPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private boolean hasPermission() {
        // 经典版：Android 6(API23) 以下是安装时授权，无需运行时申请；checkSelfPermission 是 API23。
        if (Build.VERSION.SDK_INT < 23) return true;
        for (String p : requiredPermissions()) {
            if (ctx.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    public boolean startScan() {
        if (!hasPermission()) { cb.onError("缺少蓝牙/定位权限，请在系统设置里给舞动TV授权"); return false; }
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) { cb.onError("本设备没有蓝牙"); return false; }
        if (!adapter.isEnabled()) { cb.onError("请先打开电视蓝牙"); return false; }
        disconnect();
        scanning = true;
        rates.clear();
        try {
            if (Build.VERSION.SDK_INT >= 21) {
                // Android 5.0+：BluetoothLeScanner（新接口）
                scanner = adapter.getBluetoothLeScanner();
                if (scanner == null) { scanning = false; cb.onError("本设备不支持 BLE 扫描，无法接收心率广播"); return false; }
                ScanSettings settings = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
                // 不做硬件过滤，兼容广播包里不带 service UUID 的固件；在 onScanResult 里自行判断。
                scanner.startScan(null, settings, scanCb);
            } else {
                // 经典版 4.3/4.4：老接口 startLeScan(API18)，用 LeScanCallback 接收。
                if (!adapter.startLeScan(leScanCb)) { scanning = false; cb.onError("启动 BLE 扫描失败（老接口）"); return false; }
            }
        } catch (SecurityException e) {
            scanning = false;
            cb.onError("蓝牙权限被拒绝，请在系统设置里授权");
            return false;
        }
        ui.postDelayed(scanTimeout, SCAN_TIMEOUT_MS);
        cb.onScanStarted();
        return true;
    }

    public void stopScan() {
        ui.removeCallbacks(scanTimeout);
        if (scanning) {
            if (Build.VERSION.SDK_INT >= 21 && scanner != null) {
                try { scanner.stopScan(scanCb); } catch (Exception ignored) {}
            } else if (Build.VERSION.SDK_INT < 21) {
                try { adapter.stopLeScan(leScanCb); } catch (Exception ignored) {}
            }
        }
        scanning = false;
    }

    /** 经典版：4.3/4.4 的老扫描回调。老接口只给原始广播字节，这里只按设备名判断（小米手环名字带 band/xiaomi/mi smart），
     *  心率 service UUID 判断做不到（数据格式不同），但连接后的 GATT 解析完全共用。 */
    private final BluetoothAdapter.LeScanCallback leScanCb = new BluetoothAdapter.LeScanCallback() {
        @Override public void onLeScan(BluetoothDevice device, int rssi, byte[] scanRecord) {
            if (!scanning || device == null) return;
            String name;
            try { name = device.getName(); } catch (SecurityException e) { name = null; }
            String low = name == null ? "" : name.toLowerCase(Locale.ROOT);
            if (!(low.contains("band") || low.contains("xiaomi") || low.contains("mi smart"))) return;
            stopScan();
            cb.onFound(name == null || name.isEmpty() ? "未知设备" : name, device.getAddress());
            connect(device);
        }
    };

    private final ScanCallback scanCb = new ScanCallback() {
        @Override public void onScanResult(int callbackType, ScanResult result) {
            if (!scanning) return;
            BluetoothDevice dev = result.getDevice();
            String name;
            try { name = dev.getName(); } catch (SecurityException e) { name = null; }
            String nm = name == null ? "" : name;
            boolean hrService = false;
            if (result.getScanRecord() != null) {
                List<android.os.ParcelUuid> svcs = result.getScanRecord().getServiceUuids();
                if (svcs != null) for (android.os.ParcelUuid p : svcs)
                    if (p != null && UUID_HRS.equals(p.getUuid())) { hrService = true; break; }
            }
            String low = nm.toLowerCase(Locale.ROOT);
            boolean miBand = low.contains("band") || low.contains("xiaomi") || low.contains("mi smart");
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
                cb.onDisconnected(status == 0 ? "已断开" : "连接中断（status=" + status + "）");
                try { g.close(); } catch (Exception ignored) {}
                gatt = null;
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
}

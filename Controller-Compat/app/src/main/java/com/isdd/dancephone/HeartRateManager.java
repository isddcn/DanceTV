package com.isdd.dancephone;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/**
 * 心率广播采集单例。
 *
 * 独立于 BridgeService 生命周期：可在首页直接启动，手机体感(A)/蓝牙手柄(B)两种模式都可用；
 * 采集到的 bpm 在桥服务在线时经 MotionSender 透传电视运动记录，离线只在本机显示。
 * 回首页/切模式不会中断采集（除非用户主动断开）。
 */
public final class HeartRateManager {
    private static final HeartRateManager I = new HeartRateManager();
    public static HeartRateManager get() { return I; }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private BleHeartRate heartRate;
    private volatile int bpm = 0;
    private volatile long at = 0;
    private volatile String state = "未连接";
    private volatile Cb cb;

    public interface Cb { void onHeartRate(int bpm, String state); }
    public void setCb(Cb c) { cb = c; }

    /** 最近一次心率（5 秒内有效）。 */
    public int currentBpm() {
        return bpm > 0 && System.currentTimeMillis() - at < 5000L ? bpm : 0;
    }

    public String statusText() {
        int b = currentBpm();
        return b > 0 ? ("心率 " + b + " bpm") : state;
    }

    /** 启动扫描连接（用 application context，不绑定 Activity/Service 生命周期）。 */
    public void start(Context c) {
        if (heartRate == null) {
            heartRate = new BleHeartRate(c.getApplicationContext(), new BleHeartRate.Callback() {
                @Override public void onScanStarted() { set("正在扫描手环…", 0); }
                @Override public void onFound(String n, String a) { set("发现 " + n + "，连接中…", 0); }
                @Override public void onConnected(String n) { set("已连接 " + n + "，等待数据", 0); }
                @Override public void onHeartRate(int v) {
                    bpm = v;
                    at = System.currentTimeMillis();
                    set("心率 " + v + " bpm", v);
                    BridgeService.sendHeartRateToTv(v); // 桥在线时透传电视
                }
                @Override public void onDisconnected(String r) { set("已断开：" + r, 0); }
                @Override public void onError(String msg) { set(msg, 0); }
            });
        }
        heartRate.startScan();
    }

    /** 主动断开并清空状态。 */
    public void stop() {
        if (heartRate != null) { heartRate.stopForUser(); heartRate = null; }
        bpm = 0;
        set("未连接", 0);
    }

    /** 桥连上电视时补发当前心率，避免电视侧要等下一帧。 */
    public void resendIfAny() {
        int b = currentBpm();
        if (b > 0) BridgeService.sendHeartRateToTv(b);
    }

    private void set(final String s, final int v) {
        state = s;
        ui.post(() -> {
            Cb c = cb;
            if (c != null) c.onHeartRate(v, s);
        });
    }
}

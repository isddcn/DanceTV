package com.isdd.dancephone;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * 无障碍服务：熄屏/锁屏下全局监听手柄按键并透传给电视。
 *
 * 屏幕亮时由 MainActivity.dispatchKeyEvent 处理（含摇杆/十字键的 MotionEvent 轴转键），
 * 屏幕熄灭时 Activity 收不到任何输入，改由本服务兜底 KeyEvent。
 * 两者用 isScreenOn() 互斥，绝不重复转发同一个按键。
 *
 * 需要在系统设置 → 无障碍 中手动开启；手机界面会检测并提示。
 */
public final class PadA11yService extends AccessibilityService {

    /** 服务是否已连接。Activity 据此让位，避免亮屏时重复透传同一按键。 */
    public static volatile boolean connected = false;

    @Override protected void onServiceConnected() {
        connected = true;
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) info = new AccessibilityServiceInfo();
        info.eventTypes = AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED; // 占位：核心靠按键过滤
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
        info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
        setServiceInfo(info);
    }

    @Override protected boolean onKeyEvent(KeyEvent e) {
        int kc = e.getKeyCode();
        // 手机系统键（音量/电源/HOME/最近任务等）必须放行，绝不能透传给电视或吞掉。
        if (SensorHub.isSystemKey(kc)) return super.onKeyEvent(e);

        // 映射学习：无障碍服务开启时会抢走所有手柄 KeyEvent，Activity 那侧根本收不到，
        // 所以学习捕获必须在这里也做一份（与 Activity 共用 LearnState）。
        // 学习态下按键用于绑定，不透传给电视。
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            LearnState.noteRaw("无障碍服务", kc, e.getSource(), e.getDeviceId());
            if (LearnState.active && LearnState.capture(this, kc)) return true;
        }
        if (!BridgeService.isPadRelaying()) return super.onKeyEvent(e);
        // 熄屏后拿不到 MotionEvent 轴事件，且 KeyEvent 的 source 常丢失/变化，
        // 不能只靠 isGamepadKey()。导航/手柄类按键码无条件透传，保证方向键在熄屏下可用。
        if (SensorHub.isNavKey(kc) || SensorHub.isGamepadKey(e)) {
            BridgeService.relayKey("PAD", e.getDeviceId(), kc, e.getAction());
            return true; // 消费：既不误操作手机，也不让按键落到锁屏界面
        }
        return super.onKeyEvent(e);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() { connected = false; }
    @Override public void onDestroy() { connected = false; super.onDestroy(); }
}

package com.isdd.dancephone;

import android.content.Context;
import android.view.KeyEvent;

/**
 * 全局按键学习状态：Activity 与无障碍服务共用同一份状态。
 * 无论无障碍服务是否开启，学习页按下的手柄键都能被捕获并绑定到当前手柄。
 *
 * 学习不限制按键来源(source)、不限制 deviceId —— 任何遵循 Android 标准输入规则的
 * 合规手柄（ABXY / 肩键 / 十字键 / 摇杆 / 数字键 1~16 / Mode 等）都能被映射。
 * 同时记录最近一次收到的原始按键，供映射页实时监视，方便判断"按键到底有没有进来"。
 */
public final class LearnState {
    private LearnState() {}

    public static volatile boolean active = false;   // 是否处于学习态
    public static volatile String targetKey = "";     // 当前学习绑定到哪台手柄的映射
    public static volatile int action = -1;           // 正在学习的动作下标
    public static volatile int lastBoundAction = -1;  // 最近一次成功绑定的动作下标（焦点回位用，不随 action 清零）
    public static volatile int revision = 0;          // 每次成功绑定 +1，供 UI 刷新
    public static volatile long lastActionAt = 0;     // 最近一次学习操作（进入学习/按键）的时间，用于 3 秒超时

    // 最近一次收到的原始按键
    public static volatile String lastRaw = "等待按键…（按一下手柄上的键）";
    public static volatile long lastRawAt = 0;

    public static void noteRaw(String from, int kc, int source, int deviceId) {
        String s = source == 0 ? "无" : Integer.toHexString(source);
        lastRaw = from + "：" + keyName(kc) + "(" + kc + ")\nsource=" + s + "  device=" + deviceId;
        lastRawAt = System.currentTimeMillis();
        if (active) lastActionAt = lastRawAt;   // 按键也算操作，重置 3 秒超时
    }

    public static String keyName(int kc) {
        if (kc == PhonePrefs.KEY_SWITCH_CHAR) return "功能键1";
        if (kc == PhonePrefs.KEY_FUNC2) return "功能键2";
        if (kc == PhonePrefs.KEY_FUNC3) return "功能键3";
        if (kc == PhonePrefs.KEY_STICK_UP) return "左摇杆上";
        if (kc == PhonePrefs.KEY_STICK_DOWN) return "左摇杆下";
        if (kc == PhonePrefs.KEY_STICK_LEFT) return "左摇杆左";
        if (kc == PhonePrefs.KEY_STICK_RIGHT) return "左摇杆右";
        if (kc == PhonePrefs.KEY_RSTICK_UP) return "右摇杆上";
        if (kc == PhonePrefs.KEY_RSTICK_DOWN) return "右摇杆下";
        if (kc == PhonePrefs.KEY_RSTICK_LEFT) return "右摇杆左";
        if (kc == PhonePrefs.KEY_RSTICK_RIGHT) return "右摇杆右";
        return gamepadKeyName(kc);
    }

    /** ★12-11 用户定稿：按键映射页全中文。BUTTON_A→按键A；R1/L1 等保持原样不翻译。 */
    public static String gamepadKeyName(int kc) {
        // 十字键
        if (kc == KeyEvent.KEYCODE_DPAD_UP) return "十字键上";
        if (kc == KeyEvent.KEYCODE_DPAD_DOWN) return "十字键下";
        if (kc == KeyEvent.KEYCODE_DPAD_LEFT) return "十字键左";
        if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) return "十字键右";
        // ★绑定值显示物理键位名，不用"确认键/返回键"这种语义名（否则"确认：确认键"重复废话）
        if (kc == KeyEvent.KEYCODE_DPAD_CENTER) return "十字键按下";
        if (kc == KeyEvent.KEYCODE_ENTER) return "按键ENTER";
        if (kc == KeyEvent.KEYCODE_BACK) return "按键BACK";
        // 面键 A/B/X/Y 等 → 按键X（中文）
        if (kc == KeyEvent.KEYCODE_BUTTON_A) return "按键A";
        if (kc == KeyEvent.KEYCODE_BUTTON_B) return "按键B";
        if (kc == KeyEvent.KEYCODE_BUTTON_X) return "按键X";
        if (kc == KeyEvent.KEYCODE_BUTTON_Y) return "按键Y";
        if (kc == KeyEvent.KEYCODE_BUTTON_C) return "按键C";
        if (kc == KeyEvent.KEYCODE_BUTTON_Z) return "按键Z";
        // ★12-11 用户定稿：这几个翻中文
        if (kc == KeyEvent.KEYCODE_BUTTON_START) return "开始键";
        if (kc == KeyEvent.KEYCODE_BUTTON_SELECT) return "选择键";
        if (kc == KeyEvent.KEYCODE_BUTTON_MODE) return "模式键";
        if (kc == KeyEvent.KEYCODE_BUTTON_THUMBL) return "左摇杆按下";
        if (kc == KeyEvent.KEYCODE_BUTTON_THUMBR) return "右摇杆按下";
        // R1/L1/R2/L2 等肩键：Android 名已是 R1 这种，去前缀原样保留，不翻译
        String s = KeyEvent.keyCodeToString(kc);
        if (s == null) return "键" + kc;
        String r = s.replace("KEYCODE_", "");
        if (r.startsWith("BUTTON_")) return r.substring(7); // BUTTON_R1 → R1
        return r;
    }

    /**
     * 把按键绑定到当前学习动作；不限 source / deviceId。只应由 ACTION_DOWN 调用。
     * 单键语义：一个动作只存一个键，按键即替换该动作原来的键；
     * 同一个物理键若已绑在别的动作，则从旧动作移除，转移到最后操作的这个动作。
     */
    public static boolean capture(Context c, int kc) {
        if (!active || action < 0 || targetKey == null || targetKey.isEmpty()) return false;
        if (SensorHub.isSystemKey(kc) || PhonePrefs.isFuncKey(kc)) return false;
        int[][] map = PhonePrefs.mapForMulti(c, targetKey);
        int act = action;
        // 该键若已绑在其它动作，先从旧动作移除（转移到最后操作的位置）
        for (int i = 0; i < map.length; i++) {
            if (i != act && PhonePrefs.hasKey(map[i], kc))
                map[i] = new int[0];
        }
        // 当前动作只保留这一个键（替换）
        map[act] = new int[]{kc};
        PhonePrefs.saveMapMulti(c, targetKey, map);
        lastBoundAction = act;   // ★焦点回位：记住刚绑定的动作，redraw 后聚焦回它
        lastRaw = "已绑定 " + PhonePrefs.ACT_NAMES[act] + " → " + keyName(kc);
        lastRawAt = System.currentTimeMillis();
        lastActionAt = lastRawAt;
        active = false;      // 绑定完成即退出学习态（3 秒超时是给"点了动作却没按键"的情况兜底）
        action = -1;
        revision++;
        return true;
    }

    public static void stop() { active = false; action = -1; }
}

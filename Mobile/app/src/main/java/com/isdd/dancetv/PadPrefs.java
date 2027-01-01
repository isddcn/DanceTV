package com.isdd.dancetv;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.InputDevice;

import org.json.JSONArray;

/**
 * PAD版本机蓝牙手柄偏好：按手柄稳定键(descriptor)分别保存「备注昵称 / 绑定玩家档案 / 按键映射」。
 * 与体感端 PhonePrefs 的手柄部分同构，但服务于本机直连（不走手机桥）。
 * deviceId 每次重连会变，descriptor 稳定，故用 descriptor 做 key。
 */
public final class PadPrefs {
    private PadPrefs() {}

    private static final String PREF_PADS = "dancepad_pads";
    private static final String PREF_MAP = "dancepad_keymap";

    // ===== 9 个动作（用户定稿列表）=====
    // 上/下/左/右/确认/返回/功能键1/功能键2/功能键3。
    // 十字键、左摇杆、右摇杆都是物理键，绑到这 9 个动作槽里；键名显示写准物理键名即可，
    // 动作槽本身不按物理键拆分。
    public static final String[] ACT_NAMES = {
            "上", "下", "左", "右", "确认", "返回", "功能键1", "功能键2", "功能键3"
    };
    public static final int KEY_SWITCH_CHAR = 1000;
    public static final int KEY_FUNC2 = 1001;
    public static final int KEY_FUNC3 = 1002;
    public static final int KEY_STICK_UP = 10001;
    public static final int KEY_STICK_DOWN = 10002;
    public static final int KEY_STICK_LEFT = 10003;
    public static final int KEY_STICK_RIGHT = 10004;
    public static final int KEY_RSTICK_UP = 10011;
    public static final int KEY_RSTICK_DOWN = 10012;
    public static final int KEY_RSTICK_LEFT = 10013;
    public static final int KEY_RSTICK_RIGHT = 10014;
    public static final int[] ACT_KEYS = {
            android.view.KeyEvent.KEYCODE_DPAD_UP,      // 0 上
            android.view.KeyEvent.KEYCODE_DPAD_DOWN,    // 1 下
            android.view.KeyEvent.KEYCODE_DPAD_LEFT,    // 2 左
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT,   // 3 右
            android.view.KeyEvent.KEYCODE_ENTER,        // 4 确认
            android.view.KeyEvent.KEYCODE_BACK,         // 5 返回
            KEY_SWITCH_CHAR,                            // 6 功能键1
            KEY_FUNC2,                                  // 7 功能键2
            KEY_FUNC3                                   // 8 功能键3
    };

    private static SharedPreferences pads(Context c) {
        return c.getSharedPreferences(PREF_PADS, Context.MODE_PRIVATE);
    }

    private static SharedPreferences keymaps(Context c) {
        return c.getSharedPreferences(PREF_MAP, Context.MODE_PRIVATE);
    }

    /** 手柄稳定键：优先 descriptor（跨重连不变），拿不到退回 vid:pid。 */
    public static String padKey(int deviceId, int vid, int pid) {
        try {
            InputDevice d = InputDevice.getDevice(deviceId);
            if (d != null) {
                String desc = d.getDescriptor();
                if (desc != null && !desc.isEmpty()) return "D:" + desc;
            }
        } catch (Exception ignored) {}
        return "V:" + String.format("%04X:%04X", vid, pid);
    }

    public static String padKey(MotionController.Pad p) { return padKey(p.id, p.vid, p.pid); }

    public static String shortKey(String key) {
        if (key == null) return "";
        return key.replace("D:", "").replace("V:", "");
    }

    public static void rememberPad(Context c, MotionController.Pad p) {
        if (p == null) return;
        String key = padKey(p);
        SharedPreferences.Editor ed = pads(c).edit();
        if (pads(c).getString("pad_name_" + key, "").isEmpty() && p.name != null && !p.name.isEmpty())
            ed.putString("pad_name_" + key, p.name);
        if (!pads(c).contains("pad_remark_" + key)) ed.putString("pad_remark_" + key, "");
        if (!pads(c).contains("pad_bind_" + key)) ed.putString("pad_bind_" + key, "");
        ed.apply();
    }

    public static String padRemark(Context c, String key) {
        String r = padRemarkRaw(c, key);
        if (!r.isEmpty()) return r;
        String n = pads(c).getString("pad_name_" + key, "");
        return n == null || n.isEmpty() ? "手柄" : n;
    }

    public static String padRemarkRaw(Context c, String key) {
        String r = pads(c).getString("pad_remark_" + key, "");
        return r == null ? "" : r;
    }

    public static String padDeviceName(Context c, String key) {
        String n = pads(c).getString("pad_name_" + key, "");
        return n == null ? "" : n;
    }

    public static void setPadRemark(Context c, String key, String remark) {
        pads(c).edit().putString("pad_remark_" + key, remark == null ? "" : remark).apply();
    }

    public static String padBind(Context c, String key) {
        String s = pads(c).getString("pad_bind_" + key, "");
        return s == null ? "" : s;
    }

    public static void setPadBind(Context c, String key, String cardId) {
        pads(c).edit().putString("pad_bind_" + key, cardId == null ? "" : cardId).apply();
    }

    public static void deletePad(Context c, String key) {
        pads(c).edit().remove("pad_name_" + key).remove("pad_remark_" + key)
                .remove("pad_bind_" + key).apply();
        keymaps(c).edit().remove("keymap2_" + key).apply();
    }

    /** 内部导航目标码：只可能是 translate 的输出、或学习时误存进去的目标键，绝不是手柄物理键。
     *  读取映射时过滤掉，避免旧脏数据显示成「确认：按键ENTER」「功能键2：功能键2」。
     *  DPAD 方向键(19~22)是合法物理十字键，不在过滤之列。 */
    public static boolean isInternalTargetKey(int kc) {
        return kc == KEY_SWITCH_CHAR || kc == KEY_FUNC2 || kc == KEY_FUNC3
                || kc == android.view.KeyEvent.KEYCODE_ENTER
                || kc == android.view.KeyEvent.KEYCODE_BACK;
    }

    /** 一个动作可绑定多个物理键，返回 int[动作数][键列表]。 */
    public static int[][] mapForMulti(Context c, String key) {
        int[][] out = new int[ACT_KEYS.length][];
        for (int i = 0; i < out.length; i++) out[i] = new int[0];
        String s = keymaps(c).getString("keymap2_" + key, "");
        if (s != null && !s.isEmpty()) {
            try {
                JSONArray outer = new JSONArray(s);
                for (int i = 0; i < Math.min(out.length, outer.length()); i++) {
                    JSONArray inner = outer.optJSONArray(i);
                    if (inner == null) continue;
                    java.util.List<Integer> valid = new java.util.ArrayList<>();
                    for (int j = 0; j < inner.length(); j++) {
                        int k = inner.optInt(j, -1);
                        if (k > 0 && !isInternalTargetKey(k)) valid.add(k);
                    }
                    int[] keys = new int[valid.size()];
                    for (int j = 0; j < valid.size(); j++) keys[j] = valid.get(j);
                    out[i] = keys;
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    public static boolean hasAnyBinding(Context c, String key) {
        int[][] m = mapForMulti(c, key);
        for (int[] a : m) if (a != null && a.length > 0) return true;
        return false;
    }

    public static void saveMapMulti(Context c, String key, int[][] map) {
        JSONArray outer = new JSONArray();
        for (int i = 0; i < ACT_KEYS.length; i++) {
            JSONArray inner = new JSONArray();
            if (i < map.length && map[i] != null)
                for (int v : map[i]) if (v >= 0) inner.put(v);
            outer.put(inner);
        }
        keymaps(c).edit().putString("keymap2_" + key, outer.toString()).apply();
    }

    public static void clearMap(Context c, String key) {
        saveMapMulti(c, key, new int[ACT_KEYS.length][0]);
    }

    public static boolean hasKey(int[] keys, int kc) {
        if (keys == null) return false;
        for (int k : keys) if (k == kc) return true;
        return false;
    }

    /** ★12-11 默认预设：手柄连上、用户未绑定任何键时按型号给一套默认映射；用户一旦绑定即以用户绑定为准。 */
    public static int[][] defaultMapForPad(Context c, String key) {
        int[][] def = new int[ACT_KEYS.length][];
        for (int i = 0; i < def.length; i++) def[i] = new int[0];
        String name = padDeviceName(c, key).toLowerCase(java.util.Locale.ROOT);
        if (name.isEmpty()) return def;
        android.view.KeyEvent K = null;
        int KL = android.view.KeyEvent.KEYCODE_DPAD_LEFT, KR = android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
        int KU = android.view.KeyEvent.KEYCODE_DPAD_UP, KD = android.view.KeyEvent.KEYCODE_DPAD_DOWN;
        int A = android.view.KeyEvent.KEYCODE_BUTTON_A, B = android.view.KeyEvent.KEYCODE_BUTTON_B;
        int L1 = android.view.KeyEvent.KEYCODE_BUTTON_L1, L2 = android.view.KeyEvent.KEYCODE_BUTTON_L2;
        int R1 = android.view.KeyEvent.KEYCODE_BUTTON_R1, R2 = android.view.KeyEvent.KEYCODE_BUTTON_R2;
        int SELECT = android.view.KeyEvent.KEYCODE_BUTTON_SELECT, START = android.view.KeyEvent.KEYCODE_BUTTON_START;
        boolean joycon = name.contains("joy-con") || name.contains("joycon");
        boolean left = name.contains("left") || name.contains("(l)");
        boolean right = name.contains("right") || name.contains("(r)");
        boolean pro = name.contains("pro controller");
        boolean ps = name.contains("wireless controller") || name.contains("dualshock") || name.contains("dualsense");
        // 默认方向：十字键 + 左摇杆 + 右摇杆 三套物理键都绑到「上/下/左/右」四个动作槽
        def[0] = new int[]{KU, KEY_STICK_UP, KEY_RSTICK_UP};
        def[1] = new int[]{KD, KEY_STICK_DOWN, KEY_RSTICK_DOWN};
        def[2] = new int[]{KL, KEY_STICK_LEFT, KEY_RSTICK_LEFT};
        def[3] = new int[]{KR, KEY_STICK_RIGHT, KEY_RSTICK_RIGHT};
        if (joycon && left) {
            // 摇杆负责方向；十字键右=确认、下=返回，从方向槽让出十字键右/下（保留摇杆方向）
            def[1] = new int[]{KEY_STICK_DOWN, KEY_RSTICK_DOWN};
            def[3] = new int[]{KEY_STICK_RIGHT, KEY_RSTICK_RIGHT};
            def[4] = new int[]{KR}; def[5] = new int[]{KD};
            def[6] = new int[]{L1}; def[7] = new int[]{L2}; def[8] = new int[]{SELECT};
        } else if (joycon && right) {
            def[4] = new int[]{B}; def[5] = new int[]{A};
            def[6] = new int[]{R1}; def[7] = new int[]{R2}; def[8] = new int[]{START};
        } else if (pro || ps) {
            def[4] = new int[]{B}; def[5] = new int[]{A};
            def[6] = new int[]{L1, R1}; def[7] = new int[]{L2, R2}; def[8] = new int[]{SELECT, START};
        }
        return def;
    }

    /** 有用户绑定，或有型号默认预设 —— 用于列表「未设置映射」提示。 */
    public static boolean hasDefaultOrBinding(Context c, String key) {
        if (hasAnyBinding(c, key)) return true;
        for (int[] a : defaultMapForPad(c, key)) if (a != null && a.length > 0) return true;
        return false;
    }

    /** 物理键 → 导航动作键；未绑定返回 -1（丢弃，不误触）。 */
    public static int translate(int[][] map, int kc) {
        for (int i = 0; i < map.length; i++)
            if (hasKey(map[i], kc)) return ACT_KEYS[i];
        return -1;
    }

    /** 单键语义：一个动作只保留一个键，同一物理键从旧动作移除后转移到当前动作。 */
    public static boolean capture(Context c, String key, int action, int kc) {
        if (action < 0 || action >= ACT_KEYS.length || kc <= 0) return false;
        int[][] map = mapForMulti(c, key);
        for (int i = 0; i < map.length; i++)
            if (i != action && hasKey(map[i], kc)) map[i] = new int[0];
        map[action] = new int[]{kc};
        saveMapMulti(c, key, map);
        return true;
    }

    public static String keyName(int kc) {
        if (kc == KEY_SWITCH_CHAR) return "功能键1";
        if (kc == KEY_FUNC2) return "功能键2";
        if (kc == KEY_FUNC3) return "功能键3";
        if (kc == KEY_STICK_UP) return "左摇杆上";
        if (kc == KEY_STICK_DOWN) return "左摇杆下";
        if (kc == KEY_STICK_LEFT) return "左摇杆左";
        if (kc == KEY_STICK_RIGHT) return "左摇杆右";
        if (kc == KEY_RSTICK_UP) return "右摇杆上";
        if (kc == KEY_RSTICK_DOWN) return "右摇杆下";
        if (kc == KEY_RSTICK_LEFT) return "右摇杆左";
        if (kc == KEY_RSTICK_RIGHT) return "右摇杆右";
        if (kc == android.view.KeyEvent.KEYCODE_DPAD_UP) return "十字键上";
        if (kc == android.view.KeyEvent.KEYCODE_DPAD_DOWN) return "十字键下";
        if (kc == android.view.KeyEvent.KEYCODE_DPAD_LEFT) return "十字键左";
        if (kc == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return "十字键右";
        // ★绑定值显示物理键位名，不用"确认键/返回键"语义名（否则"确认：确认键"重复废话）
        if (kc == android.view.KeyEvent.KEYCODE_DPAD_CENTER) return "十字键按下";
        if (kc == android.view.KeyEvent.KEYCODE_ENTER) return "按键ENTER";
        if (kc == android.view.KeyEvent.KEYCODE_BACK) return "按键BACK";
        if (kc == android.view.KeyEvent.KEYCODE_BUTTON_A) return "按键A";
        if (kc == android.view.KeyEvent.KEYCODE_BUTTON_B) return "按键B";
        if (kc == android.view.KeyEvent.KEYCODE_BUTTON_X) return "按键X";
        if (kc == android.view.KeyEvent.KEYCODE_BUTTON_Y) return "按键Y";
        if (kc == android.view.KeyEvent.KEYCODE_BUTTON_C) return "按键C";
        if (kc == android.view.KeyEvent.KEYCODE_BUTTON_Z) return "按键Z";
        // ★12-11 用户定稿：这几个翻中文
        if (kc == android.view.KeyEvent.KEYCODE_BUTTON_START) return "开始键";
        if (kc == android.view.KeyEvent.KEYCODE_BUTTON_SELECT) return "选择键";
        if (kc == android.view.KeyEvent.KEYCODE_BUTTON_MODE) return "模式键";
        if (kc == android.view.KeyEvent.KEYCODE_BUTTON_THUMBL) return "左摇杆按下";
        if (kc == android.view.KeyEvent.KEYCODE_BUTTON_THUMBR) return "右摇杆按下";
        String s = android.view.KeyEvent.keyCodeToString(kc);
        if (s == null) return "键" + kc;
        String r = s.replace("KEYCODE_", "");
        if (r.startsWith("BUTTON_")) return r.substring(7);   // BUTTON_R1 → R1、BUTTON_L2 → L2
        return r;
    }
}

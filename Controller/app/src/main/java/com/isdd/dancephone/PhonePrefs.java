package com.isdd.dancephone;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.InputDevice;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 手机端本地配置：玩家档案库（与电视端 playerCards/cards 同格式）+ 手柄备注/绑定。
 * 卡库以手机为准，连接电视后整份同步过去；手柄绑定按设备唯一键(descriptor)存，
 * 设备重连 deviceId 变了也能对上。
 */
public final class PhonePrefs {
    private static final String PREF_CARDS = "playerCards";
    private static final String KEY_CARDS = "cards";
    private static final String PREF_PADS = "dancephone_pads";
    private static final String PREF_MAP = "dancephone_keymap";

    // ===== 玩家档案（结构/字段与电视端 PlayerCard 完全一致）=====
    public static final class Card {
        public String id;
        public String name;
        public int color;
        public String avatar;
        public JSONArray history;
    }

    private static SharedPreferences cards(Context c) {
        return c.getSharedPreferences(PREF_CARDS, Context.MODE_PRIVATE);
    }

    public static JSONArray loadCardsJson(Context c) {
        try {
            String s = cards(c).getString(KEY_CARDS, "");
            if (s != null && !s.isEmpty()) return new JSONArray(s);
        } catch (Exception ignored) {}
        return new JSONArray();
    }

    public static void saveCardsJson(Context c, JSONArray arr) {
        cards(c).edit().putString(KEY_CARDS, arr.toString()).apply();
    }

    private static long cardIdSeq = 0;
    public static String newCardId() {
        return "c" + System.currentTimeMillis() + "_" + Long.toHexString(System.nanoTime())
                + "_" + Long.toHexString(cardIdSeq++);
    }

    // ===== 跨设备同步：墓碑 / 差异检测 / 同名消歧 / 按昵称合并 =====
    // 玩家身份以昵称(name)为准：同名=同一人（有歧义时弹窗确认），战绩按 ts 合并；id 仅作传输载体。
    private static final String KEY_TOMBSTONES = "tombstones";   // 已删昵称列表（JSON 数组）
    private static final String KEY_MERGED = "mergedNames";      // 已判定「同一人」的昵称

    public static JSONArray loadTombstones(Context c) {
        try {
            String s = cards(c).getString(KEY_TOMBSTONES, "[]");
            if (s != null && !s.isEmpty()) return new JSONArray(s);
        } catch (Exception ignored) {}
        return new JSONArray();
    }

    /** 删除玩家档案时记墓碑：按昵称记，防另一台电视的同名旧卡在握手时复活。 */
    public static void addTombstone(Context c, String name) {
        if (name == null || name.isEmpty()) return;
        try {
            JSONArray t = loadTombstones(c);
            if (t.toString().contains("\"" + name + "\"")) return;
            t.put(name);
            cards(c).edit().putString(KEY_TOMBSTONES, t.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static boolean isTombstoned(Context c, String name) {
        if (name == null || name.isEmpty()) return false;
        return loadTombstones(c).toString().contains("\"" + name + "\"");
    }

    public static JSONArray loadMergedNames(Context c) {
        try {
            String s = cards(c).getString(KEY_MERGED, "[]");
            if (s != null && !s.isEmpty()) return new JSONArray(s);
        } catch (Exception ignored) {}
        return new JSONArray();
    }

    public static void markMerged(Context c, String name) {
        if (name == null || name.isEmpty()) return;
        try {
            JSONArray a = loadMergedNames(c);
            if (a.toString().contains("\"" + name + "\"")) return;
            a.put(name);
            cards(c).edit().putString(KEY_MERGED, a.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static boolean isMerged(Context c, String name) {
        if (name == null || name.isEmpty()) return false;
        return loadMergedNames(c).toString().contains("\"" + name + "\"");
    }

    /** 卡库差异摘要：{cardsLocal, cardsTv, recordsLocal, recordsTv, hasDiff}。 */
    public static JSONObject diffSummary(Context c, JSONArray tvArr) {
        JSONObject r = new JSONObject();
        JSONArray local = loadCardsJson(c);
        try {
            int rl = countRecords(local), rt = countRecords(tvArr);
            r.put("cardsLocal", local.length());
            r.put("cardsTv", tvArr == null ? 0 : tvArr.length());
            r.put("recordsLocal", rl);
            r.put("recordsTv", rt);
            // ★01:38 根治档案卡反复误弹：战绩记录数(rl/rt)两端本就允许不同（各端独立累计，房间每局写入时序不同），
            //   绝不能作为「档案差异」。档案差异只认：档案增删(nameSet) 或 同名不同id(findAmbiguous)。
            //   去掉 rl != rt 后，跳完一局不再因战绩数短暂不等而弹三选一卡。
            r.put("hasDiff", findAmbiguous(c, tvArr).length() > 0
                    || !nameSet(local).equals(nameSet(tvArr)));
        } catch (Exception ignored) {}
        return r;
    }

    private static java.util.HashSet<String> nameSet(JSONArray arr) {
        java.util.HashSet<String> s = new java.util.HashSet<>();
        if (arr == null) return s;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) s.add(o.optString("name", ""));
        }
        return s;
    }

    /** 两端同名但 id 不同的卡（待用户消歧），排除墓碑与已判定合并的昵称。 */
    public static JSONArray findAmbiguous(Context c, JSONArray tvArr) {
        JSONArray out = new JSONArray();
        JSONArray local = loadCardsJson(c);
        if (tvArr == null) return out;
        try {
            for (int i = 0; i < local.length(); i++) {
                JSONObject L = local.optJSONObject(i);
                if (L == null) continue;
                String nm = L.optString("name", "");
                if (nm.isEmpty() || isTombstoned(c, nm) || isMerged(c, nm)) continue;
                JSONObject T = findByName(tvArr, nm);
                if (T == null) continue;
                String lid = L.optString("id", ""), tid = T.optString("id", "");
                if (lid.equals(tid)) continue;   // 同 id 不算歧义
                JSONObject pair = new JSONObject();
                pair.put("name", nm);
                pair.put("localId", lid);
                pair.put("tvId", tid);
                pair.put("localColor", L.optInt("color", 0));
                pair.put("tvColor", T.optInt("color", 0));
                out.put(pair);
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static JSONObject findByName(JSONArray arr, String name) {
        if (arr == null) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && name.equals(o.optString("name", ""))) return o;
        }
        return null;
    }

    private static int countRecords(JSONArray arr) {
        int n = 0;
        if (arr == null) return 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            JSONArray h = o.optJSONArray("history");
            if (h != null) n += h.length();
        }
        return n;
    }

    /** 合并策略（手机主库）：按昵称归并两端卡与战绩。
     *  mode: merge/phone/tv；decisions: [{name,action:"merge"|"rename",newName}] 同名判定。 */
    public static JSONArray mergeCards(Context c, JSONArray tvArr, String mode, JSONArray decisions) {
        JSONArray local = loadCardsJson(c);
        if ("tv".equals(mode)) {
            JSONArray out = new JSONArray();
            if (tvArr != null) for (int i = 0; i < tvArr.length(); i++) {
                JSONObject o = tvArr.optJSONObject(i);
                if (o != null && !isTombstoned(c, o.optString("name", ""))) out.put(o);
            }
            return out;
        }
        if ("phone".equals(mode)) {
            JSONArray out = new JSONArray();
            for (int i = 0; i < local.length(); i++) {
                JSONObject o = local.optJSONObject(i);
                if (o != null && !isTombstoned(c, o.optString("name", ""))) out.put(o);
            }
            return out;
        }
        java.util.LinkedHashMap<String, JSONObject> byName = new java.util.LinkedHashMap<>();
        for (int i = 0; i < local.length(); i++) {
            JSONObject o = local.optJSONObject(i);
            if (o == null) continue;
            String nm = o.optString("name", "");
            if (nm.isEmpty() || isTombstoned(c, nm)) continue;
            byName.put(nm, o);
        }
        if (decisions != null) for (int i = 0; i < decisions.length(); i++) {
            JSONObject d = decisions.optJSONObject(i);
            if (d == null) continue;
            String nm = d.optString("name", "");
            JSONObject tvCard = findByName(tvArr, nm);
            if (tvCard == null) continue;
            if ("rename".equals(d.optString("action", "merge"))) {
                String nn = d.optString("newName", nm + "·2");
                JSONObject renamed = new JSONObject();
                java.util.Iterator<String> it = tvCard.keys();
                while (it.hasNext()) { String k = it.next(); try { renamed.put(k, tvCard.opt(k)); } catch (Exception e2) {} }
                try { renamed.put("name", nn); } catch (Exception e2) {}
                byName.put(nn, renamed);
            } else {
                JSONObject base = byName.get(nm);
                if (base != null) {
                    try { base.put("history", mergeHistory(base.optJSONArray("history"), tvCard.optJSONArray("history"))); } catch (Exception e2) {}
                }
                markMerged(c, nm);
            }
        }
        if (tvArr != null) for (int i = 0; i < tvArr.length(); i++) {
            JSONObject tv = tvArr.optJSONObject(i);
            if (tv == null) continue;
            String nm = tv.optString("name", "");
            if (nm.isEmpty() || isTombstoned(c, nm)) continue;
            // 同名=同一人：手机已有这张卡时，把电视侧战绩并集进来，别丢记录；否则直接纳入电视卡。
            JSONObject base = byName.get(nm);
            if (base != null) {
                try { base.put("history", mergeHistory(base.optJSONArray("history"), tv.optJSONArray("history"))); } catch (Exception e2) {}
                continue;
            }
            boolean decided = false;
            if (decisions != null) for (int k = 0; k < decisions.length(); k++) {
                JSONObject d = decisions.optJSONObject(k);
                if (d != null && nm.equals(d.optString("name", ""))) { decided = true; break; }
            }
            if (!decided) byName.put(nm, tv);
        }
        JSONArray out = new JSONArray();
        for (JSONObject o : byName.values()) out.put(o);
        return out;
    }

    /** history 按 ts 去重并集：ts 在 row[8]；上限 500，按 ts 降序。 */
    private static JSONArray mergeHistory(JSONArray a, JSONArray b) {
        java.util.LinkedHashMap<Object, JSONArray> byTs = new java.util.LinkedHashMap<>();
        java.util.ArrayList<Object> order = new java.util.ArrayList<>();
        JSONArray[] srcs = {a, b};
        for (JSONArray src : srcs) {
            if (src == null) continue;
            for (int i = 0; i < src.length(); i++) {
                JSONArray row = src.optJSONArray(i);
                if (row == null) continue;
                Object key = row.length() > 8 ? row.opt(8) : (row.optString(0, "") + "|" + row.optString(1, "") + "|" + row.opt(2));
                if (key == null) continue;
                if (!byTs.containsKey(key)) order.add(key);
                byTs.put(key, row);
            }
        }
        java.util.Collections.sort(order, (x, y) -> {
            long lx = toLong(x), ly = toLong(y);
            if (lx > 0 && ly > 0) return Long.compare(ly, lx);
            return 0;
        });
        JSONArray out = new JSONArray();
        for (Object k : order) out.put(byTs.get(k));
        while (out.length() > 500) out.remove(out.length() - 1);
        return out;
    }

    private static long toLong(Object o) {
        try { if (o instanceof Number) return ((Number) o).longValue(); return Long.parseLong(String.valueOf(o)); }
        catch (Exception e) { return 0; }
    }

    /** 默认卡：首启生成，名字长短中文+英文混合，不再清一色两个字。 */
    public static JSONArray ensureDefaultCards(Context c) {
        JSONArray arr = loadCardsJson(c);
        if (arr.length() > 0) return arr;
        String[] names = {"isdd", "小葡萄", "阿波罗", "MOMO", "亮亮", "一颗星", "Kevin", "朵朵"};
        int[] colors = {
                0xFF4FC3F7, 0xFFFF6FB5, 0xFFFFA726, 0xFF38E07B,
                0xFFB388FF, 0xFFFF8A65, 0xFF26C6DA, 0xFFFFD54F
        };
        for (int i = 0; i < names.length; i++) {
            JSONObject o = new JSONObject();
            try {
                o.put("id", "c" + (1000 + i));
                o.put("name", names[i]);
                o.put("color", colors[i]);
                o.put("avatar", "");
                o.put("history", new JSONArray());
            } catch (Exception ignored) {}
            arr.put(o);
        }
        saveCardsJson(c, arr);
        return arr;
    }

    public static Card cardFrom(JSONObject o) {
        Card c = new Card();
        c.id = o.optString("id", "");
        c.name = o.optString("name", "玩家档案");
        c.color = o.optInt("color", 0);
        c.avatar = o.optString("avatar", "");
        c.history = o.optJSONArray("history");
        if (c.history == null) c.history = new JSONArray();
        return c;
    }

    public static String cardName(Context c, String cardId) {
        if (cardId == null || cardId.isEmpty()) return "按接入顺序";
        JSONArray arr = loadCardsJson(c);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && cardId.equals(o.optString("id", ""))) return o.optString("name", "玩家档案");
        }
        return "玩家档案";
    }

    // ===== 手柄唯一键：优先 descriptor，同型号不同手柄也能区分 =====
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

    public static String padKey(SensorHub.Pad p) { return padKey(p.id, p.vid, p.pid); }
    public static String shortKey(String key) {
        if (key == null) return "";
        return key.replace("D:", "").replace("V:", "");
    }

    // ===== 手机体感端稳定唯一 pid：多部手机连同一电视时各算一个独立玩家 =====
    // 首次安装随机生成一个大整数(1000000~9999999)持久化，重开不变、重装修变号（用户选"自动稳定号"）。
    // 与手柄 hwPid(101 起递增)错开数值段，避免 PHONE/PAD 混淆时撞号；0 保留给旧版兼容。
    private static final String PREF_IDENTITY = "dancephone_identity";
    private static final String KEY_PHONE_PID = "phone_pid";
    private static volatile int sPhonePid = 0;

    /** 只取静态缓存，不碰 Context：service 未起来时用它显示体感号，未初始化返回 0。 */
    public static int cachedPhonePid() { return sPhonePid; }

    public static synchronized int phonePid(Context c) {
        if (sPhonePid > 0) return sPhonePid;
        SharedPreferences sp = c.getSharedPreferences(PREF_IDENTITY, Context.MODE_PRIVATE);
        int pid = sp.getInt(KEY_PHONE_PID, 0);
        if (pid <= 0) {
            pid = 1000000 + new java.util.Random().nextInt(9000000);
            sp.edit().putInt(KEY_PHONE_PID, pid).apply();
        }
        sPhonePid = pid;
        return pid;
    }

    // ===== 硬件稳定 pid：用 descriptor 分配一个固定整数，代替会变的 deviceId 发给电视 =====
    // Android 无公开 API 从 InputDevice 取蓝牙 MAC；descriptor 是官方"稳定标识"，
    // 蓝牙手柄的 descriptor 通常基于其蓝牙地址生成，跨重连/重启不变，等价于 MAC 的精确区分能力。
    // 每个 descriptor 首次出现分配一个递增序号(101 起)并持久化，零碰撞、跨重连稳定。
    private static final String PREF_HW_PID = "dancephone_hwpid";
    private static final String KEY_NEXT = "next";
    private static final java.util.HashMap<String, Integer> HW_PID_CACHE = new java.util.HashMap<>();

    /** deviceId → 稳定 hwPid（供 BridgeService 发送层把玩家身份从 deviceId 换成硬件 pid）。
     *  synchronized + 内存缓存：多手柄/多线程首次分配也不会撞号，按键热路径免读盘。 */
    public static synchronized int hwPid(Context c, int deviceId) {
        String key = padKey(deviceId, 0, 0);   // "D:"+descriptor 或 "V:vid:pid"
        if (key.startsWith("V:")) key = "session:" + deviceId;  // 拿不到 descriptor：退回 deviceId，不比旧版差
        Integer mem = HW_PID_CACHE.get(key);
        if (mem != null) return mem;
        SharedPreferences sp = c.getSharedPreferences(PREF_HW_PID, Context.MODE_PRIVATE);
        int pid = sp.getInt("d_" + key, -1);
        if (pid <= 0) {
            pid = sp.getInt(KEY_NEXT, 101);
            sp.edit().putInt("d_" + key, pid).putInt(KEY_NEXT, pid + 1).apply();
        }
        // 为每台手机预留 200 个本地手柄编号，和手机本身的编号分段。
        pid = pid >= 101 && pid < 301 ? phonePid(c) * 200 + (pid - 101)
                : 10000000 + ((phonePid(c) + ":" + pid).hashCode() & 0x7fffffff) % 190000000;
        HW_PID_CACHE.put(key, pid);
        return pid;
    }

    private static SharedPreferences pads(Context c) {
        return c.getSharedPreferences(PREF_PADS, Context.MODE_PRIVATE);
    }

    public static void rememberPad(Context c, SensorHub.Pad p) {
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
    /** 用户真正设置过的备注（未设置为空串）。列表据此决定：无备注时显示设备名前 8 位 + ... */
    public static String padRemarkRaw(Context c, String key) {
        String r = pads(c).getString("pad_remark_" + key, "");
        return r == null ? "" : r;
    }
    /** 设备原始名称（系统上报的 HID 名字，如 Nintendo Switch Left Joy-Con）。 */
    public static String padDeviceName(Context c, String key) {
        String n = pads(c).getString("pad_name_" + key, "");
        return n == null ? "" : n;
    }

    public static void setPadRemark(Context c, String key, String remark) {
        pads(c).edit().putString("pad_remark_" + key, remark == null ? "" : remark).apply();
    }

    public static String padBind(Context c, String key) {
        return pads(c).getString("pad_bind_" + key, "");
    }

    public static void setPadBind(Context c, String key, String cardId) {
        pads(c).edit().putString("pad_bind_" + key, cardId == null ? "" : cardId).apply();
    }

    /** 已保存过的所有手柄键。 */
    public static java.util.Set<String> savedPadKeys(Context c) {
        java.util.HashSet<String> out = new java.util.HashSet<>();
        for (String k : pads(c).getAll().keySet())
            if (k.startsWith("pad_name_")) out.add(k.substring(9));
        return out;
    }

    /** 删除一个手柄的全部记录（备注/名字/绑定/映射）。 */
    public static void deletePad(Context c, String key) {
        pads(c).edit().remove("pad_name_" + key).remove("pad_remark_" + key)
                .remove("pad_bind_" + key).apply();
        keymaps(c).edit().remove("keymap_" + key).apply();
    }

    // ===== 分手柄按键映射：9 个动作（用户定稿列表）=====
    // 动作固定为：上/下/左/右/确认/返回/功能键1/功能键2/功能键3。
    // 十字键、左摇杆、右摇杆都是物理键，绑到这 9 个动作槽里；键名显示写准物理键名即可，
    // 动作槽本身不按物理键拆分。三套方向物理键码各自独立(19~22 / 10001~10004 / 10011~10014)，
    // 都翻译成同一个 DPAD 动作键，因此可同时绑到同一个「上」动作，互不覆盖。
    public static final String[] ACT_NAMES = {
            "上", "下", "左", "右", "确认", "返回", "功能键1", "功能键2", "功能键3"
    };
    public static final int KEY_SWITCH_CHAR = 1000; // 功能键1：与电视端 MotionServer.KEY_SWITCH_CHAR 一致
    public static final int KEY_FUNC2 = 1001;       // 功能键2：选曲=下一分组，选角=运动模式开关
    public static final int KEY_FUNC3 = 1002;       // 功能键3：选曲=反向排序/刷新随机，选角=快速开PK
    // ★手机体感端：物理音量键透传给电视/PAD 控制其媒体音量（TV/PAD 端 MotionServer 识别这两个键码）
    public static final int KEY_VOLUME_UP = 1005;
    public static final int KEY_VOLUME_DOWN = 1006;
    /** 三个虚拟功能键（手柄映射里不查映射表，直接透传给电视决策）。 */
    public static boolean isFuncKey(int kc) {
        return kc == KEY_SWITCH_CHAR || kc == KEY_FUNC2 || kc == KEY_FUNC3;
    }
    // ★三套独立物理方向键，绝不合并（用户铁律「什么键就是什么键」）：
    //   十字键=标准 DPAD(19~22)；左摇杆=10001~10004；右摇杆=10011~10014。
    //   三套各自独立跟踪、各自绑定，透传时按映射翻译成电视导航键。
    public static final int KEY_STICK_UP = 10001;
    public static final int KEY_STICK_DOWN = 10002;
    public static final int KEY_STICK_LEFT = 10003;
    public static final int KEY_STICK_RIGHT = 10004;
    public static final int KEY_RSTICK_UP = 10011;
    public static final int KEY_RSTICK_DOWN = 10012;
    public static final int KEY_RSTICK_LEFT = 10013;
    public static final int KEY_RSTICK_RIGHT = 10014;
    public static boolean isStickKey(int kc) {
        return kc == KEY_STICK_UP || kc == KEY_STICK_DOWN
                || kc == KEY_STICK_LEFT || kc == KEY_STICK_RIGHT
                || kc == KEY_RSTICK_UP || kc == KEY_RSTICK_DOWN
                || kc == KEY_RSTICK_LEFT || kc == KEY_RSTICK_RIGHT;
    }
    // 与 ACT_NAMES 一一对应：动作→发给电视的键码。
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
    public static final int[] DEFAULT_MAP = {-1, -1, -1, -1, -1, -1, -1, -1, -1};

    private static SharedPreferences keymaps(Context c) {
        return c.getSharedPreferences(PREF_MAP, Context.MODE_PRIVATE);
    }

    /**
     * 一个动作可绑定多个物理键：摇杆(轴转 DPAD)与方向键(KeyEvent)可同时归到「上」。
     * 返回 int[动作数][键列表]，每个动作列表可能为空。
     * 存储为 JSON 二维数组 keymap2_<key>；旧的单键格式 keymap_<key> 自动迁移。
     */
    public static int[][] mapForMulti(Context c, String key) {
        int[][] out = new int[ACT_KEYS.length][];
        for (int i = 0; i < out.length; i++) out[i] = new int[0];

        String s2 = keymaps(c).getString("keymap2_" + key, "");
        if (s2 != null && !s2.isEmpty()) {
            try {
                JSONArray outer = new JSONArray(s2);
                for (int i = 0; i < Math.min(out.length, outer.length()); i++) {
                    JSONArray inner = outer.optJSONArray(i);
                    if (inner == null) continue;
                    int[] keys = new int[inner.length()];
                    for (int j = 0; j < inner.length(); j++) keys[j] = inner.optInt(j, -1);
                    out[i] = keys;
                }
                return out;
            } catch (Exception ignored) {}
        }

        // 迁移：旧的单键映射（每动作一个键）+ 老全局配置。
        int[] legacy = mapFor(c, key);
        for (int i = 0; i < out.length && i < legacy.length; i++)
            if (legacy[i] >= 0) out[i] = new int[]{legacy[i]};
        return out;
    }

    /** 该手柄是否已绑定过至少一个按键（未绑定则手柄设置不生效、不上报电视名牌）。 */
    public static boolean hasAnyBinding(Context c, String key) {
        int[][] m = mapForMulti(c, key);
        for (int[] a : m) if (a != null && a.length > 0) return true;
        return false;
    }

    /** ★12-11 默认预设：手柄未绑定任何键时按型号给一套默认映射；用户一旦绑定即以用户绑定为准。
     *  方向槽填虚拟摇杆键(10001~10004/10011~10014)与标准十字键，translate 后都翻成电视 DPAD。 */
    public static int[][] defaultMapForPad(Context c, int deviceId) {
        int[][] def = new int[ACT_KEYS.length][];
        for (int i = 0; i < def.length; i++) def[i] = new int[0];
        String name = "";
        try {
            android.view.InputDevice d = android.view.InputDevice.getDevice(deviceId);
            if (d != null && d.getName() != null) name = d.getName().toLowerCase(java.util.Locale.ROOT);
        } catch (Exception ignored) {}
        if (name.isEmpty()) return def;
        int DL = android.view.KeyEvent.KEYCODE_DPAD_LEFT, DR = android.view.KeyEvent.KEYCODE_DPAD_RIGHT;
        int DU = android.view.KeyEvent.KEYCODE_DPAD_UP, DD = android.view.KeyEvent.KEYCODE_DPAD_DOWN;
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
        def[0] = new int[]{DU, KEY_STICK_UP, KEY_RSTICK_UP};
        def[1] = new int[]{DD, KEY_STICK_DOWN, KEY_RSTICK_DOWN};
        def[2] = new int[]{DL, KEY_STICK_LEFT, KEY_RSTICK_LEFT};
        def[3] = new int[]{DR, KEY_STICK_RIGHT, KEY_RSTICK_RIGHT};
        if (joycon && left) {
            // 摇杆负责方向；十字键右=确认、下=返回，从方向槽让出十字键右/下（保留摇杆方向）
            def[1] = new int[]{KEY_STICK_DOWN, KEY_RSTICK_DOWN};
            def[3] = new int[]{KEY_STICK_RIGHT, KEY_RSTICK_RIGHT};
            def[4] = new int[]{DR}; def[5] = new int[]{DD};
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

    /** 保存多键映射（JSON 二维数组）。 */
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

    /** 读某台手柄的旧单键映射（迁移用）；每个动作取第一个键。 */
    public static int[] mapFor(Context c, String key) {
        String s = keymaps(c).getString("keymap_" + key, "");
        if (s != null && !s.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(s);
                int[] m = DEFAULT_MAP.clone();
                for (int i = 0; i < Math.min(m.length, arr.length()); i++) m[i] = arr.optInt(i, DEFAULT_MAP[i]);
                if (m.length >= 7 && m[6] == -1) m[6] = DEFAULT_MAP[6];
                return m;
            } catch (Exception ignored) {}
        }
        int[] out = null;
        SharedPreferences old = c.getSharedPreferences("dancehost_keymap", Context.MODE_PRIVATE);
        for (int i = 0; i < ACT_KEYS.length; i++) {
            if (old.getInt("act_" + i, -999) != -999) {
                if (out == null) out = DEFAULT_MAP.clone();
                out[i] = old.getInt("act_" + i, DEFAULT_MAP[i]);
            }
        }
        return out != null ? out : DEFAULT_MAP.clone();
    }

    public static void saveMap(Context c, String key, int[] map) {
        JSONArray arr = new JSONArray();
        for (int v : map) arr.put(v);
        keymaps(c).edit().putString("keymap_" + key, arr.toString()).apply();
    }

    public static void clearMap(Context c, String key) {
        int[][] m = new int[ACT_KEYS.length][];
        for (int i = 0; i < m.length; i++) m[i] = new int[0];
        saveMapMulti(c, key, m);
    }

    /** 某 keycode 是否属于该动作（多键）。 */
    public static boolean hasKey(int[] keys, int kc) {
        if (keys == null) return false;
        for (int k : keys) if (k == kc) return true;
        return false;
    }

    /**
     * 按手柄映射把一个物理键翻译成电视导航键。
     * 找到绑定→用该动作的 ACT_KEYS；未绑定→返回 -1（表示丢弃，绝不能透传给电视）。
     * 用户硬性要求：没绑定的按键在电视上必须毫无反应，不能原样透传也不能兜底成方向键。
     */
    public static int translate(int[][] map, int kc) {
        for (int i = 0; i < map.length; i++)
            if (hasKey(map[i], kc)) return ACT_KEYS[i];
        return -1;   // 未绑定：丢弃
    }
}

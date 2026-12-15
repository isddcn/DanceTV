package com.isdd.dancetv;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.util.Log;
import android.view.Surface;
import android.view.TextureView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

/** 舞动TV 主题：配色 + 循环视频动画背景（H.264 硬解，模糊在转换阶段预处理好）。 */
public final class SkinTheme {
    private static final String TAG = "SkinTheme";

    public static final String PREF = "skin_theme";
    public static final String KEY_NAME = "name";

    public static String currentName(Context c) {
        // 经典版默认使用「classic」皮肤（轻量、无视频背景，适配老电视）；曲库无该目录时加载逻辑会回退 default。
        String n = c.getSharedPreferences(PREF, 0).getString(KEY_NAME, "classic");
        // 兼容旧版本误存的 "skindefault" / "skingif01" 等带 skin 前缀的名字
        if (n != null && n.startsWith("skin") && n.length() > 4) {
            n = n.substring(4);
            saveName(c, n);
        }
        return n == null || n.isEmpty() ? "classic" : n;
    }

    public static void saveName(Context c, String name) {
        c.getSharedPreferences(PREF, 0).edit().putString(KEY_NAME, name).apply();
    }

    private static final String KEY_LIST = "list";

    /** 保存已发现的主题列表，下次启动直接读记录（目录暂时不可用时也能显示）。 */
    public static void saveList(Context c, ArrayList<String> names) {
        try {
            JSONArray a = new JSONArray();
            for (String n : names) a.put(n);
            c.getSharedPreferences(PREF, 0).edit().putString(KEY_LIST, a.toString()).apply();
        } catch (Exception ignored) {}
    }

    /** 读取上次保存的主题列表记录。 */
    public static ArrayList<String> loadList(Context c) {
        ArrayList<String> out = new ArrayList<>();
        try {
            String s = c.getSharedPreferences(PREF, 0).getString(KEY_LIST, "");
            if (s == null || s.isEmpty()) return out;
            JSONArray a = new JSONArray(s);
            for (int i = 0; i < a.length(); i++) {
                String n = a.getString(i);
                if (n.startsWith("skin") && n.length() > 4) continue; // 丢弃旧错误记录
                out.add(n);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public String name = "classic";
    public String displayName = "经典 · 复古街机";
    public String bgFile = "bg.mp4";   // 循环视频背景（已模糊预处理），空字符串表示纯色背景
    public String bgmFile = "bgm.mp3";
    public ArrayList<String> loadingHints = new ArrayList<>(); // 选角页随机加载提示（skin.json 顶层 loadingHints）

    // ===== 首页统计末尾「相当于消耗了什么」：skin.json 顶层 kcalEquivalent =====
    /** 一种可换算食物。kcal=一份热量，unit=量词（1个煮鸡蛋 / 1根香蕉 / 1小碗米饭）。
     *  desc=自带克数/规格的完整描述（如「150克的鸡胸肉」「中份薯条(约110克)」），非空时显示优先用它。 */
    public static final class Food {
        public final String name, unit, desc;
        public final int kcal;
        public final boolean chain; // true=等价链食物(鸡蛋75/包子225/泡面450...)，优先用它合并显示
        public Food(String name, String unit, int kcal) {
            this(name, unit, kcal, kcal == 75 || (kcal > 0 && kcal % 75 == 0));
        }
        public Food(String name, String unit, int kcal, boolean chain) {
            this(name, unit, kcal, chain, "");
        }
        public Food(String name, String unit, int kcal, boolean chain, String desc) {
            this.name = name; this.unit = unit; this.kcal = kcal; this.chain = chain;
            this.desc = desc == null ? "" : desc;
        }
    }
    public ArrayList<Food> kcalFoods = defaultKcalFoods(); // 缺省表；主题写了 foods 就整体替换
    public int kcalNear = 12;                 // 单品近似阈值（±千卡）
    public String kcalPrefix = "相当于消耗了";
    public String kcalJoin = "加";            // 组合连接词：2个煮鸡蛋加1个肉包子

    // 游玩中未参赛玩家按键提示（skin.json 顶层 lateJoinHint），默认 0.5s 淡入 / 显示 3s / 0.5s 淡出
    public String lateJoinHintText = "本局结束后可加入";
    public long lateJoinHintFadeInMs = 500;
    public long lateJoinHintHoldMs = 3000;
    public long lateJoinHintFadeOutMs = 500;
    public float bpm = 128f;           // 主题 BGM 的速度：选曲卡片高亮脉冲跟着它跳
    public int blur = 18;              // 保留字段兼容旧配置；视频方案下模糊在转换阶段完成，APP 不再处理

    // 加载歌曲过渡效果时长（skin.json 的 transition 段，单位 ms）。默认 = 现有硬编码值。
    public long bgFadeOutMs = 1000;       // 加载页背景视频淡出成黑
    public long maskDelayMs = 1000;       // 游戏视频就绪后，黑遮罩延迟多久开始淡出
    public long maskFadeMs = 1000;        // 黑遮罩中间向两边淡出
    public long coverHoldMs = 0;          // 黑遮罩淡出后，封面文字停留时长
    public long coverFadeOutMs = 1000;    // 封面文字淡出

    // 启动界面：默认只显示圆角矩形 logo；是否叠加封面、显示时长由主题决定。
    public boolean showLaunchCover = false; // 主题配置 launch.cover=true 时启动界面显示满屏图
    public String launchFile = "splash.jpg"; // 满屏图文件名，位于当前主题目录 skin/<主题名>/ 下
    public long launchDurationMs = 2000;     // 满屏图显示时长（ms），默认 2 秒

    public int cBg = 0xff17162d;
    public int cSide = 0xff121127;
    public int cPanel = 0xff252348;
    public int cCard = 0xff252348;
    public int cAccent = 0xffc2185b;
    public int cText = 0xffffffff;
    public int cMuted = 0xffbdbdd5;
    public int cFocus = 0xff4267bf;
    public int cPressed = 0xff5b82e0;

    // ===== 皮肤可配置 UI 参数（skin.json 各段，缺省=原有硬编码值，保证旧主题外观不变）=====
    // 选角页底部按钮：尺寸 + 文字
    public int selBtnW = 140, selStartBtnW = 150, selBtnH = 52, selBtnTextSp = 14;
    public String selFavText = "加入收藏", selFavOnText = "取消收藏";
    public String selEnjoyText = "视听模式", selRandomText = "全曲随机";
    public String selStartText = "开始游戏", selStartEnjoyText = "开始欣赏";
    public String selStartGoText = "按[确认]键开跳", selStartWaitText = "请选择人物";
    // 全曲随机倒计时
    public int countdownSeconds = 15;
    public String countdownText = "秒后自动开始";
    public int countdownTextSp = 20;
    public int countdownTextColor = 0xffffffff;
    public int countdownBgColor = 0xcc000000;
    public long countdownRefreshMs = 250;
    // 进选角页中央加载提示
    public long hintFadeInMs = 500, hintFadeOutMs = 500, hintMinShowMs = 500;
    public int hintTextSp = 54;
    public int hintTextColor = 0xffffffff;
    // 背景光球（AmbientBgView）
    public int ambientGlowCount = 3;
    public long ambientAnimMs = 14000, ambientFrameMs = 45;
    public float ambientSpeed = 1.0f, ambientSpeedStep = 0.35f;
    public float ambientDriftX = 0.32f, ambientDriftY = 0.28f;
    public float ambientRadius = 0.42f, ambientRadiusWave = 0.10f;
    public int[] ambientGlowAlpha = {46, 34, 30};
    public ArrayList<Integer> ambientGlowColors = new ArrayList<>(); // 空=从 accent 派生
    // 封面（加载/准备/过场）：阴影、发光、文字色/文字阴影
    public int coverShadowColor = 0xff000000, coverShadowAlpha = 150;
    public int coverGlowColor = 0xff000000, coverGlowAlpha = 200;
    public int coverTextColor = -1;              // -1=跟随 colors.text
    public int coverTextShadowColor = 0xb3000000;
    public int coverTextSizeSp = 30;             // 封面主标题字号
    // 封面下方三行(标题/歌手/版本)文字：按有无游戏背景图分别配色。-1=自动(有背景图白字/无背景图按过渡色亮度)
    public int coverMetaHasBgTextColor = 0xffffffff;   // 有背景图：白字
    public int coverMetaHasBgShadowColor = 0x99000000; // 有背景图：深黑半透明阴影
    public int coverMetaNoBgTextColor = -1;            // 无背景图：-1=按 transition.blackColor 亮度自动
    public int coverMetaNoBgShadowColor = -1;          // 无背景图：-1=跟随 cover.textShadowColor
    // 过渡黑底 / 动作提示几何
    public int blackColor = 0xff000000;
    public float figureHeightRatio = 0.18f;     // 动作图高 = h × 该值 × 人物大小倍率
    public float lineYRatio = 0.945f;           // 判定线 Y = h × 该值

    public static SkinTheme parse(String themeName, InputStream in) {
        SkinTheme t = new SkinTheme();
        t.name = themeName == null || themeName.isEmpty() ? "default" : themeName;
        t.displayName = t.name;
        if (in == null) return t;
        try {
            JSONObject o = new JSONObject(new String(readAll(in), "UTF-8"));
            t.displayName = o.optString("name", t.name);
            t.bgFile = o.optString("bg", "bg.mp4");
            t.bgmFile = o.optString("bgm", "bgm.mp3");
            // 选角页加载提示：皮肤里写 "loadingHints": ["...", "..."]，每次随机取一条。
            JSONArray hints = o.optJSONArray("loadingHints");
            if (hints != null) {
                for (int i = 0; i < hints.length(); i++) {
                    String s = hints.optString(i, "");
                    if (!s.isEmpty()) t.loadingHints.add(s);
                }
            }
            // 首页统计末尾热量换算：skin.json 顶层 "kcalEquivalent": {"foods":[...],"nearKcal":12,...}
            // 规则：优先选最接近的单个食物（3个煮鸡蛋≈1个肉包子时直接显示1个肉包子）；
            //       没有合适单品时用加法组合（2个煮鸡蛋加1个肉包子）。
            JSONObject ke = o.optJSONObject("kcalEquivalent");
            if (ke != null) {
                t.kcalNear = posInt(ke, "nearKcal", t.kcalNear);
                t.kcalPrefix = str(ke, "prefix", t.kcalPrefix);
                t.kcalJoin = str(ke, "join", t.kcalJoin);
                JSONArray fa = ke.optJSONArray("foods");
                if (fa != null && fa.length() > 0) {
                    ArrayList<Food> fs = new ArrayList<>();
                    for (int i = 0; i < fa.length(); i++) {
                        JSONObject fo = fa.optJSONObject(i);
                        if (fo == null) continue;
                        String fn = fo.optString("name", "");
                        int fk = fo.optInt("kcal", 0);
                        String fu = fo.optString("unit", "个");
                        String fd = fo.optString("desc", "");
                        boolean fc = fo.optBoolean("chain", fk == 75 || (fk > 0 && fk % 75 == 0));
                        if (!fn.isEmpty() && fk > 0 && fk < 10000) fs.add(new Food(fn, fu, fk, fc, fd));
                    }
                    if (!fs.isEmpty()) t.kcalFoods = fs;
                }
            }
            t.sortFoods();
            // 未参赛玩家按键提示：skin.json 里 "lateJoinHint": {"text":"...","fadeInMs":500,"holdMs":3000,"fadeOutMs":500}
            JSONObject lh = o.optJSONObject("lateJoinHint");
            if (lh != null) {
                String ht = lh.optString("text", "");
                if (!ht.isEmpty()) t.lateJoinHintText = ht;
                t.lateJoinHintFadeInMs = dur(lh, "fadeInMs", t.lateJoinHintFadeInMs);
                t.lateJoinHintHoldMs = dur(lh, "holdMs", t.lateJoinHintHoldMs);
                t.lateJoinHintFadeOutMs = dur(lh, "fadeOutMs", t.lateJoinHintFadeOutMs);
            }
            // BPM：主题作者在 skin.json 里写 "bpm": 128，选曲高亮卡片按这个节拍脉冲。
            // 没写就按 128，允许 40~240，避免写错导致每帧都在拍点上。
            double bpm = o.optDouble("bpm", 128.0);
            t.bpm = (float) clamp(bpm < 40 || bpm > 240 ? 128.0 : bpm, 40.0, 240.0);
            t.blur = clamp(o.optInt("blur", 18), 1, 25);
            // 过渡时长：skin.json 里 "transition": {...}，缺省沿用现有默认值。允许 0，上限 10 秒。
            JSONObject tr = o.optJSONObject("transition");
            if (tr != null) {
                t.bgFadeOutMs = dur(tr, "bgFadeOutMs", t.bgFadeOutMs);
                t.maskDelayMs = dur(tr, "maskDelayMs", t.maskDelayMs);
                t.maskFadeMs = dur(tr, "maskFadeMs", t.maskFadeMs);
                t.coverHoldMs = dur(tr, "coverHoldMs", t.coverHoldMs);
                t.coverFadeOutMs = dur(tr, "coverFadeOutMs", t.coverFadeOutMs);
            }
            // 启动界面：skin.json 里 "launch": {"cover": true, "file": "splash.jpg", "durationMs": 2000}
            JSONObject launch = o.optJSONObject("launch");
            if (launch != null) {
                t.showLaunchCover = launch.optBoolean("cover", false);
                String lf = launch.optString("file", "");
                if (!lf.isEmpty()) t.launchFile = lf;
                t.launchDurationMs = dur(launch, "durationMs", t.launchDurationMs);
            }
            JSONObject c = o.optJSONObject("colors");
            if (c != null) {
                t.cBg = color(c, "bg", t.cBg);
                t.cSide = color(c, "side", t.cSide);
                t.cPanel = color(c, "panel", t.cPanel);
                t.cCard = color(c, "card", t.cCard);
                t.cAccent = color(c, "accent", t.cAccent);
                t.cText = color(c, "text", t.cText);
                t.cMuted = color(c, "muted", t.cMuted);
                t.cFocus = color(c, "focus", t.cFocus);
                t.cPressed = color(c, "pressed", t.cPressed);
            }
            // ===== 皮肤可配置 UI 参数 =====
            JSONObject sb = o.optJSONObject("selectBar");
            if (sb != null) {
                t.selBtnW = posInt(sb, "btnWidthDp", t.selBtnW);
                t.selStartBtnW = posInt(sb, "startBtnWidthDp", t.selStartBtnW);
                t.selBtnH = posInt(sb, "btnHeightDp", t.selBtnH);
                t.selBtnTextSp = posInt(sb, "textSizeSp", t.selBtnTextSp);
                t.selFavText = str(sb, "favText", t.selFavText);
                t.selFavOnText = str(sb, "favOnText", t.selFavOnText);
                t.selEnjoyText = str(sb, "enjoyText", t.selEnjoyText);
                t.selRandomText = str(sb, "randomText", t.selRandomText);
                t.selStartText = str(sb, "startText", t.selStartText);
                t.selStartEnjoyText = str(sb, "startEnjoyText", t.selStartEnjoyText);
                t.selStartGoText = str(sb, "startGoText", t.selStartGoText);
                t.selStartWaitText = str(sb, "startWaitText", t.selStartWaitText);
            }
            JSONObject cd = o.optJSONObject("countdown");
            if (cd != null) {
                t.countdownSeconds = posInt(cd, "seconds", t.countdownSeconds);
                t.countdownText = str(cd, "text", t.countdownText);
                t.countdownTextSp = posInt(cd, "textSizeSp", t.countdownTextSp);
                t.countdownTextColor = color(cd, "textColor", t.countdownTextColor);
                t.countdownBgColor = color(cd, "bgColor", t.countdownBgColor);
                t.countdownRefreshMs = dur(cd, "refreshMs", t.countdownRefreshMs);
            }
            JSONObject lh2 = o.optJSONObject("loadingHint");
            if (lh2 != null) {
                t.hintFadeInMs = dur(lh2, "fadeInMs", t.hintFadeInMs);
                t.hintFadeOutMs = dur(lh2, "fadeOutMs", t.hintFadeOutMs);
                t.hintMinShowMs = dur(lh2, "minShowMs", t.hintMinShowMs);
                t.hintTextSp = posInt(lh2, "textSizeSp", t.hintTextSp);
                t.hintTextColor = color(lh2, "textColor", t.hintTextColor);
            }
            JSONObject am = o.optJSONObject("ambient");
            if (am != null) {
                t.ambientGlowCount = clamp(am.optInt("glowCount", t.ambientGlowCount), 0, 8);
                long aanim = am.optLong("animDurationMs", t.ambientAnimMs);
                t.ambientAnimMs = aanim < 500 ? t.ambientAnimMs : aanim;
                t.ambientFrameMs = dur(am, "frameMs", t.ambientFrameMs);
                t.ambientSpeed = posFloat(am, "speed", t.ambientSpeed);
                t.ambientSpeedStep = posFloat(am, "speedStep", t.ambientSpeedStep);
                t.ambientDriftX = posFloat(am, "driftX", t.ambientDriftX);
                t.ambientDriftY = posFloat(am, "driftY", t.ambientDriftY);
                t.ambientRadius = posFloat(am, "radius", t.ambientRadius);
                t.ambientRadiusWave = posFloat(am, "radiusWave", t.ambientRadiusWave);
                JSONArray ga = am.optJSONArray("glowColors");
                if (ga != null) {
                    ArrayList<Integer> cls = new ArrayList<>();
                    for (int i = 0; i < ga.length(); i++) {
                        int col = colorString(ga.optString(i, ""));
                        if (col != 0) cls.add(col);
                    }
                    if (!cls.isEmpty()) t.ambientGlowColors = cls;
                }
                JSONArray al = am.optJSONArray("glowAlpha");
                if (al != null && al.length() >= 3) {
                    t.ambientGlowAlpha = new int[]{clamp(al.optInt(0, 46), 0, 255),
                            clamp(al.optInt(1, 34), 0, 255), clamp(al.optInt(2, 30), 0, 255)};
                }
            }
            JSONObject cv = o.optJSONObject("cover");
            if (cv != null) {
                t.coverShadowColor = color(cv, "shadowColor", t.coverShadowColor);
                t.coverShadowAlpha = clamp(cv.optInt("shadowAlpha", t.coverShadowAlpha), 0, 255);
                t.coverGlowColor = color(cv, "glowColor", t.coverGlowColor);
                t.coverGlowAlpha = clamp(cv.optInt("glowAlpha", t.coverGlowAlpha), 0, 255);
                int ctc = colorString(cv.optString("textColor", ""));
                if (ctc != 0) t.coverTextColor = ctc;
                t.coverTextShadowColor = color(cv, "textShadowColor", t.coverTextShadowColor);
                t.coverTextSizeSp = posInt(cv, "textSizeSp", t.coverTextSizeSp);
                // 封面下方三行文字：有/无背景图分别配置。-1 或空=自动。
                int mht = colorString(cv.optString("metaHasBgTextColor", ""));
                if (mht != 0) t.coverMetaHasBgTextColor = mht;
                int mhs = colorString(cv.optString("metaHasBgShadowColor", ""));
                if (mhs != 0) t.coverMetaHasBgShadowColor = mhs;
                String mnt = cv.optString("metaNoBgTextColor", "");
                if (!mnt.isEmpty()) t.coverMetaNoBgTextColor = colorString(mnt);
                String mns = cv.optString("metaNoBgShadowColor", "");
                if (!mns.isEmpty()) t.coverMetaNoBgShadowColor = colorString(mns);
            }
            JSONObject tr2 = o.optJSONObject("transition");
            if (tr2 != null && tr2.has("blackColor")) t.blackColor = color(tr2, "blackColor", t.blackColor);
            JSONObject fg = o.optJSONObject("figure");
            if (fg != null) {
                t.figureHeightRatio = posFloat(fg, "heightRatio", t.figureHeightRatio);
                t.lineYRatio = posFloat(fg, "lineYRatio", t.lineYRatio);
            }
            Log.i(TAG, "THEME loaded: " + t.name + " / " + t.displayName + " / bg=" + t.bgFile
                    + " / bgm=" + t.bgmFile + " / bpm=" + t.bpm);
        } catch (Exception e) {
            Log.w(TAG, "THEME parse failed: " + e);
        }
        return t;
    }

    private static ArrayList<Food> defaultKcalFoods() {
        ArrayList<Food> f = new ArrayList<>();
        // 用户定稿 18:48：一律用基础单位（1个煮鸡蛋/1盒牛奶/1根香蕉…），desc 留空即按「数量+单位+名称」显示。
        // 唯一例外：鸡胸肉「一块」大小差异大，必须标克数才直观，保留「150克的鸡胸肉」。
        f.add(new Food("方糖", "块", 20, false, ""));
        f.add(new Food("巧克力", "小块", 60, false, ""));
        f.add(new Food("煮鸡蛋", "个", 75, true, ""));
        f.add(new Food("全麦面包", "片", 80, false, ""));
        f.add(new Food("香蕉", "根", 90, false, ""));
        f.add(new Food("苹果", "个", 95, false, ""));
        f.add(new Food("米饭", "小碗", 116, false, ""));
        f.add(new Food("牛奶", "盒", 130, false, ""));
        f.add(new Food("红薯", "个", 130, false, ""));
        f.add(new Food("可乐", "罐", 140, false, ""));
        f.add(new Food("鸡胸肉", "块", 165, false, "一块150克的鸡胸肉"));
        f.add(new Food("坚果", "小把", 180, false, ""));
        f.add(new Food("肉包子", "个", 225, true, ""));
        f.add(new Food("炸鸡腿", "个", 290, false, ""));
        f.add(new Food("薯条", "份", 320, false, ""));
        f.add(new Food("泡面", "包", 470, true, ""));
        return f;
    }

    private void sortFoods() {
        Collections.sort(kcalFoods, (a, b) -> Integer.compare(a.kcal, b.kcal));
    }

    /** 消耗热量→食物文案：最多两种食物叠加（用户定稿 12-06 18:43，覆盖旧的多品 DP）。
     *  候选只枚举「1 种」与「2 种」组合；评分保持：等价链在 nearKcal 内优先 → 总份数少 → 误差小。
     *  这样 708 千卡不再是「巧克力加坚果加泡面」三种，而是退到最接近的两种。 */
    public String equivalentText(int kcal) {
        if (kcal <= 0 || kcalFoods == null || kcalFoods.isEmpty()) return "";
        int nf = kcalFoods.size();
        // 大数值：最大一种取整份 + 剩余最接近的另一种一份，最多两种，避免枚举爆炸。
        if (kcal > 2000) {
            ArrayList<String> big = new ArrayList<>();
            Food f1 = kcalFoods.get(nf - 1);          // 已按 kcal 升序
            int n1 = kcal / f1.kcal;
            if (n1 > 0) big.add(foodPart(f1, n1));
            int rem = kcal - n1 * f1.kcal;
            if (rem > 0) {
                Food f2 = null; int bd = Integer.MAX_VALUE;
                for (Food f : kcalFoods) {
                    if (f == f1) continue;
                    int d = Math.abs(f.kcal - rem);
                    if (d < bd) { bd = d; f2 = f; }
                }
                if (f2 != null) big.add(foodPart(f2, 1));
            }
            if (big.isEmpty()) big.add(foodPart(kcalFoods.get(0), 1));
            return kcalPrefix + joinParts(big);
        }

        final int tol = Math.max(kcalNear, 20);
        int bi = -1, biN = 0, bj = -1, bjN = 0;
        int bCnt = Integer.MAX_VALUE, bDiff = Integer.MAX_VALUE;
        boolean bPure = false;
        for (int i = 0; i < nf; i++) {
            Food fi = kcalFoods.get(i);
            // ① 单品（份数在最优整数附近 ±2）
            int guess = Math.max(1, Math.round((float) kcal / fi.kcal));
            for (int ni = Math.max(1, guess - 2); ni <= guess + 2; ni++) {
                int d = Math.abs(ni * fi.kcal - kcal);
                if (d > tol) continue;
                boolean pure = fi.chain && d <= kcalNear;
                int tier = pure ? 0 : 1;
                int btier = (bPure && bDiff <= kcalNear) ? 0 : 1;
                boolean better = bi < 0 || tier < btier
                        || (tier == btier && ni < bCnt)
                        || (tier == btier && ni == bCnt && d < bDiff);
                if (better) { bi = i; biN = ni; bj = -1; bjN = 0; bCnt = ni; bDiff = d; bPure = pure; }
            }
            // ② 两种组合 fi*ni + fj*nj（只枚举 i<j，保证不超过两种）
            for (int j = i + 1; j < nf; j++) {
                Food fj = kcalFoods.get(j);
                int maxNi = Math.max(1, kcal / fi.kcal);
                for (int ni = 1; ni <= maxNi; ni++) {
                    int rest = kcal - ni * fi.kcal;
                    if (rest <= 0) break;
                    int gj = Math.max(1, Math.round((float) rest / fj.kcal));
                    for (int nj = Math.max(1, gj - 1); nj <= gj + 1; nj++) {
                        int d = Math.abs(ni * fi.kcal + nj * fj.kcal - kcal);
                        if (d > tol) continue;
                        boolean pure = fi.chain && fj.chain && d <= kcalNear;
                        int tier = pure ? 0 : 1;
                        int btier = (bPure && bDiff <= kcalNear) ? 0 : 1;
                        int cnt = ni + nj;
                        boolean better = bi < 0 || tier < btier
                                || (tier == btier && cnt < bCnt)
                                || (tier == btier && cnt == bCnt && d < bDiff);
                        if (better) { bi = i; biN = ni; bj = j; bjN = nj; bCnt = cnt; bDiff = d; bPure = pure; }
                    }
                }
            }
        }
        if (bi < 0) {
            // 兜底：最接近的单个食物
            Food near = null; int bd = Integer.MAX_VALUE;
            for (Food f : kcalFoods) {
                int d = Math.abs(f.kcal - kcal);
                if (d < bd) { bd = d; near = f; }
            }
            return near == null ? "" : kcalPrefix + foodPart(near, 1);
        }
        ArrayList<String> parts = new ArrayList<>();
        parts.add(foodPart(kcalFoods.get(bi), biN));
        if (bj >= 0) parts.add(foodPart(kcalFoods.get(bj), bjN));
        return kcalPrefix + joinParts(parts);
    }

    /** 一份食物的显示文本：有 desc 用自带克数/规格（如「150克的鸡胸肉」），否则「1个煮鸡蛋」。 */
    private static String foodPart(Food f, int n) {
        if (!f.desc.isEmpty()) return (n > 1 ? n + "份" : "") + f.desc;
        return n + f.unit + f.name;
    }

    private String joinParts(ArrayList<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(kcalJoin);
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    private static long dur(JSONObject o, String key, long def) {
        long v = o.optLong(key, def);
        return v < 0 ? 0 : (v > 10000 ? 10000 : v);
    }

    private static String str(JSONObject o, String key, String def) {
        String s = o.optString(key, "");
        return s.isEmpty() ? def : s;
    }

    private static int posInt(JSONObject o, String key, int def) {
        int v = o.optInt(key, def);
        return v < 0 ? def : v;
    }

    private static float posFloat(JSONObject o, String key, float def) {
        double v = o.optDouble(key, def);
        return v < 0 ? def : (float) v;
    }

    /** 解析 #RRGGBB / #AARRGGBB 字符串；无效返回 0。 */
    private static int colorString(String s) {
        try {
            if (s.startsWith("#")) {
                if (s.length() == 7) return (int) (0xff000000L | Long.parseLong(s.substring(1), 16));
                if (s.length() == 9) return (int) Long.parseLong(s.substring(1), 16);
            }
        } catch (Exception ignored) {}
        return 0;
    }

    private static int clamp(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

    private static double clamp(double v, double lo, double hi) { return v < lo ? lo : (v > hi ? hi : v); }

    private static int color(JSONObject c, String key, int def) {
        String s = c.optString(key, "");
        try {
            if (s.startsWith("#")) {
                if (s.length() == 7) return (int) (0xff000000L | Long.parseLong(s.substring(1), 16));
                if (s.length() == 9) return (int) Long.parseLong(s.substring(1), 16);
            }
        } catch (Exception ignored) {}
        return def;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    /** 循环播放本地 bg.mp4 作为页面底层背景：硬解、拉伸铺满、静音。视频已模糊预处理，APP 零开销。 */
    public static final class VideoBgView extends TextureView implements TextureView.SurfaceTextureListener {
        private final File file;
        private MediaPlayer player;
        private boolean released;

        public VideoBgView(Context ctx, File f) {
            super(ctx);
            file = f;
            setOpaque(false);
            setSurfaceTextureListener(this);
        }

        @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
            if (released) return;
            try {
                player = new MediaPlayer();
                player.setDataSource(file.getAbsolutePath());
                player.setLooping(true);
                player.setVolume(0f, 0f); // 背景视频静音，BGM 由皮肤 bgm.mp3 单独负责
                player.setSurface(new Surface(st));
                player.setOnPreparedListener(mp -> {
                    try { mp.start(); } catch (Exception ignored) {}
                });
                player.prepareAsync();
                Log.i(TAG, "VIDEO BG prepared: " + file.getName() + " (" + file.length() + " bytes)");
            } catch (Exception e) {
                Log.w(TAG, "VIDEO BG failed: " + e);
            }
        }

        @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {}

        @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
            releasePlayer();
            return true;
        }

        @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}

        private void releasePlayer() {
            if (player != null) {
                try { player.stop(); } catch (Exception ignored) {}
                try { player.release(); } catch (Exception ignored) {}
                player = null;
            }
        }

        public void release() {
            released = true;
            releasePlayer();
        }
    }
}

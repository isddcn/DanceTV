package com.isdd.dancephone;

import com.isdd.dtv.controller.ControllerModeTile;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * 舞动TV控制器（纯桥）。
 * 手机只负责：蓝牙连手柄、采集陀螺仪、透传手柄按键给电视；不在手机上选玩家、不做按键映射。
 * 选角、按键绑定都在电视端完成；手柄像遥控器一样操作电视。
 */
public class MainActivity extends Activity {

    private static final String APP_VERSION = BuildConfig.VERSION_NAME;
    private static final String APP_BUILD_DATE = "2026-12-13 03:00";
    private static final String PREF = "dancephone";
    private static final String KEY_IP = "tv_ip";
    private static final String KEY_MODE = "last_mode";   // 记住上次模式，进主界面自动连接
    private static final String KEY_FORCE_SAVER = "force_saver"; // 强制常亮歌曲屏保，默认开启
    private static final String KEY_KEY_VIBRATE = "key_vibrate"; // ★12-09：手机模式遥控器按键振动，默认开启
    private static final String KEY_REMOTE_FULLSCREEN = "remote_fullscreen"; // ★12-09：手机模式遥控器全屏化，默认关闭

    // 美化配色：深色高级灰底 + 玫红强调（与电视主题一致）
    private static final int C_BG = 0xFF12121A;
    private static final int C_PANEL = 0xFF1E1E2B;
    private static final int C_PANEL2 = 0xFF272739;
    private static final int C_ACCENT = 0xFFC2185B;
    private static final int C_ACCENT2 = 0xFFE91E63;
    private static final int C_TEXT = 0xFFF2F2F7;
    private static final int C_MUTED = 0xFF9A9AAE;
    private static final int C_OK = 0xFF38E07B;
    private static final int C_WARN = 0xFFFFA726;
    private static final int C_BAD = 0xFFFF5A5A;
    // ★12-11 功能键配色（暗色底 #12121A 上搭配）：左上功能键1=黄 右上功能键2=绿 左下功能键3=蓝 右下返回=红
    private static final int C_FUNC1 = 0xFFFFC107;   // 黄（琥珀）
    private static final int C_FUNC2 = 0xFF66BB6A;   // 绿（暗底清晰的柔绿）
    private static final int C_FUNC3 = 0xFF42A5F5;   // 蓝
    private static final int C_BACK = 0xFFEF5350;    // 红

    private enum Mode { NONE, PHONE, PAD, CAMERA }
    private Mode mode = Mode.NONE;
    public static final String EXTRA_EMBEDDED_MODE = "dtv_embedded_controller_mode";
    private String embeddedMode;
    private enum Page { HOME, A, B, C }
    private Page page = Page.HOME;

    private LinearLayout root;
    private boolean fullRemoteKeys;   // ★12-09：遥控器全屏模式，影响按键行高与间距
    private TextView tvStats;
    private final android.os.Handler ui = new android.os.Handler();
    private final Runnable statsTick = new Runnable() {
        @Override public void run() {
            if (tvStats != null) tvStats.setText(BridgeService.statsPhone());
            ui.postDelayed(this, 400);
        }
    };

    // ---- OLED 防烧屏：界面长期常亮时做像素微移 + 背景轻微呼吸，避免静态像素老化 ----
    private int burnStep = 0;
    private static final int[] SHIFT_X = {0, 1, 2, 1, 0, -1, -2, -1};
    private static final int[] SHIFT_Y = {0, 0, 1, 1, 1, 1, 0, 0};
    private static final int[] BG_BREATH = {
            0xFF12121A, 0xFF14141D, 0xFF111119, 0xFF14141D,
            0xFF12121A, 0xFF13131C, 0xFF101018, 0xFF13131C
    };
    private final Runnable antiBurnTick = new Runnable() {
        @Override public void run() {
            if (mode != Mode.NONE && root != null) {
                int i = burnStep % SHIFT_X.length;
                root.setTranslationX(dp(SHIFT_X[i]));
                root.setTranslationY(dp(SHIFT_Y[i]));
                root.setBackgroundColor(BG_BREATH[i]);
                burnStep++;
            }
            ui.postDelayed(this, 55000); // 每分钟挪一次，8 步循环约 7 分钟回原点
        }
    };

    // ---------- 常亮暗色屏保（空闲时显示正在播放的歌曲，防烧屏） ----------
    private static final long IDLE_TO_SAVER_MS = 30_000;   // 无操作 30 秒进屏保
    private FrameLayout container;       // 根容器：控制界面 + 屏保层
    private FrameLayout saverLayer;      // 全屏暗色屏保
    private ImageView saverCover;        // 电视正在播放的歌曲封面
    private ImageView saverLogo;         // 电视不在跳舞时显示 APP logo
    private TextView saverTitle, saverArtist, saverVersion;
    private TextView saverHr;                    // 屏保实时心率（连接心率广播后显示）
    private TextView saverBattery;
    private final android.content.BroadcastReceiver batteryEvents=new android.content.BroadcastReceiver(){
        @Override public void onReceive(Context context, Intent intent){
            int level=intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL,-1);
            int scale=intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE,0);
            if(scale<=0||level<0||level>scale){saverBattery.setVisibility(View.GONE);return;}
            int percent=Math.round(level*100f/scale);
            saverBattery.setText(percent+"%");
            saverBattery.setTextColor(percent<=15?0xffff819a:0xffbad9ef);
            saverBattery.setVisibility(View.VISIBLE);
        }
    };
    @Override protected void onStart(){
        super.onStart();
        registerReceiver(batteryEvents,new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    }
    @Override protected void onStop(){
        unregisterReceiver(batteryEvents);
        super.onStop();
    }
    private boolean saverShown = false;
    private long lastInteractionAt = 0;
    private int saverStep = 0;
    private static final int[] SAVER_SHIFT_X = {0, 1, 2, 1, 0, -1, -2, -1};
    private static final int[] SAVER_SHIFT_Y = {0, 0, 1, 1, 1, 1, 0, 0};

    /** 屏幕是否点亮。屏保只在亮屏时空闲显示；熄屏状态不叠加暗色层。 */
    private boolean screenOn() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isScreenOn();
    }

    private final Runnable idleTick = new Runnable() {
        @Override public void run() {
            // 交互时间取「触摸/亮屏按键」与「熄屏下手柄透传按键」里较新的那个，
            // 避免熄屏期间手柄一直在操作、返回键点亮屏幕瞬间却被误判为空进而跳进屏保。
            long last = Math.max(lastInteractionAt, BridgeService.lastRelayKeyAt());
            // 强制常亮模式下屏幕永远亮着，screenOn() 恒为 true；空闲 30 秒仍回歌曲页，
            // 但触摸/手柄操作会重置计时，保证用户能操作手柄列表、按键映射等界面。
            if (mode != Mode.NONE && mode != Mode.CAMERA && !saverShown && screenOn()
                    && System.currentTimeMillis() - last >= IDLE_TO_SAVER_MS) {
                showSaver();
            }
            ui.postDelayed(this, 2000);
        }
    };
    private final Runnable saverDriftTick = new Runnable() {
        @Override public void run() {
            if (saverShown && saverContent != null) {
                int i = saverStep % SAVER_SHIFT_X.length;
                saverContent.setTranslationX(dp(SAVER_SHIFT_X[i]));
                saverContent.setTranslationY(dp(SAVER_SHIFT_Y[i]));
                saverStep++;
            }
            ui.postDelayed(this, 60000); // 每分钟挪 1~2px，8 步循环
        }
    };
    private LinearLayout saverContent;

    /** 屏保实时心率刷新：1 秒一次读心率广播值，未连接时隐藏。 */
    private final Runnable saverHrTick = new Runnable() {
        @Override public void run() {
            if (saverShown && saverHr != null) {
                int bpm = BridgeService.currentHrBpm();
                if (bpm > 0) {
                    saverHr.setText("♥  " + bpm + " bpm");
                    saverHr.setVisibility(View.VISIBLE);
                } else {
                    saverHr.setVisibility(View.GONE);
                }
            }
            ui.postDelayed(this, 1000);
        }
    };

    // ---------- 手机体感页：游戏加载歌曲后自动锁屏（滑动解锁，防误碰按键） ----------
    private FrameLayout gameLockLayer;      // 覆盖在操作界面之上的游戏锁屏层
    private boolean gameLockShown = false;
    private TextView lockHint;
    private View lockThumb;                 // 滑动解锁圆钮
    private int lockThumbMax = 0;           // 圆钮可滑动的最大像素
    private float lockDownX = 0;
    private String lastLockSong = null;     // 当前上锁的歌曲标识：切歌时重新上锁

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        String requested = getIntent().getStringExtra(EXTRA_EMBEDDED_MODE);
        if (BridgeService.embeddedHost(this) && ("PHONE".equals(requested) || "CAMERA".equals(requested)
                || "PAD".equals(requested) || "PROFILES".equals(requested) || "HEART".equals(requested)))
            embeddedMode = requested;
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);      // 内容少时铺满，内容多时正常上下拖动
        sv.setBackgroundColor(C_BG);   // 内容不满一屏时下半部分也是深色，避免露出系统白底
        sv.addView(root, new FrameLayout.LayoutParams(-1, -2)); // 高度 WRAP_CONTENT，超出一屏才能滚动
        container = new FrameLayout(this);
        container.setBackgroundColor(C_BG);
        container.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        buildSaverLayer();
        container.addView(saverLayer);
        buildGameLockLayer();
        container.addView(gameLockLayer);   // 游戏锁屏在最上层，盖住操作界面与屏保
        buildSyncChoiceLayer();
        container.addView(syncChoiceLayer); // 卡库同步三选一页，放最上层（连游戏锁屏时也能弹）
        setContentView(container);
        // 电视推来的正在播放信息 → 更新屏保/若已在屏保则立即刷新
        BridgeService.setNowPlayingCb(np -> ui.post(() -> {
            applyNowPlaying(np);
            applyGameLock(np);   // 手机体感页：加载歌曲后自动锁屏
        }));
        // 电视 UI 状态变化 → 立即刷新遥控页功能键文字/显隐（tick 兜底周期刷新）
        BridgeService.setUiStateCb(() -> updateFuncKeys());
        // 卡库差异询问：握手检测到两端数据不一致时弹四选一（全局注册，不依赖当前页面）
        BridgeService.setCardsSyncAskCb((tvJson, summary) ->
                ui.post(() -> showCardsSyncDialog(tvJson, summary)));
        applyNowPlaying(BridgeService.getNowPlaying()); // 无歌曲时显示 logo
        applyGameLock(BridgeService.getNowPlaying());
        if (embeddedMode != null) {
            BridgeService.setRemoteTarget(getIntent().getBooleanExtra("external_controller",false));
            if(BridgeService.homeIp(this).isEmpty()){finish();return;}

            if ("PROFILES".equals(embeddedMode)) {
                cardReturnPage=Page.HOME;
                cardScreen();
            } else if ("HEART".equals(embeddedMode)) {
                openHeartRate(Page.HOME);
            } else if ("CAMERA".equals(embeddedMode) && b!=null) {
                mode=Mode.CAMERA; // Android restores the child camera activity.
            } else connectMode(BridgeService.homeIp(this),embeddedMode);
            return;
        }
        // 进主界面自动恢复上次模式：上次用蓝牙手柄(B)就直接启动桥接并进模式B状态页，
        // 上次用手机体感(A)同理。上次是 NONE 或点了“停止”才停在首页让用户选。
        String last = getSharedPreferences(PREF, MODE_PRIVATE).getString(KEY_MODE, "NONE");
        String ip = getSharedPreferences(PREF, MODE_PRIVATE).getString(KEY_IP, "");
        // B 模式允许无 IP 自动恢复（离线本地测试手柄体感/按键）；A 模式仍需 IP。
        if ("PAD".equals(last)) {
            if (ip.isEmpty()) ip = "127.0.0.1";
            mode = Mode.PAD; startBridge(ip, "PAD"); padStatusScreen();
        } else if ("PHONE".equals(last) && !ip.isEmpty()) {
            mode = Mode.PHONE; startBridge(ip, "PHONE"); remoteScreen();
        } else {
            home();
        }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    /** 折叠屏外屏等接近 1:1 的方屏判定：宽高比落在 0.80~1.25 视为方屏，界面切紧凑布局。 */
    private boolean isSquareScreen() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        if (dm.heightPixels <= 0) return false;
        float ratio = (float) dm.widthPixels / (float) dm.heightPixels;
        return ratio >= 0.80f && ratio <= 1.25f;
    }

    /** 遥控键行高：方屏下略压缩，保证连接状态、遥控器与返回键一屏可见。 */
    private int keyRowHeight() { return fullRemoteKeys ? dp(84) : (isSquareScreen() ? dp(50) : dp(56)); } // ★12-09全屏加大

    // ★12-11 遥控页三个功能键：显示 TV 当前功能、无效隐藏。按钮引用供 tick 更新。
    private Button funcBtn1, funcBtn2, funcBtn3;
    private android.graphics.drawable.GradientDrawable funcGd1, funcGd2, funcGd3;
    private View okBtn;   // ★确认键（全程显示：成员要靠它进设置页；房间歌曲页按确认由 TV 端提示「只有房主可以选择歌曲」）
    private TextView fullBindNameView;   // ★12-11 全屏遥控标题：显示绑定的玩家卡昵称
    private final Runnable funcKeyTick = new Runnable() {
        @Override public void run() {
            updateFuncKeys();
            if (fullBindNameView != null && fullBindNameView.getParent() != null) {
                String bn = boundCardName();
                fullBindNameView.setText(bn.isEmpty() ? "未绑定人物卡" : bn);
            }
            ui.postDelayed(this, 700);
        }
    };
    private void startFuncKeyTick() { ui.removeCallbacks(funcKeyTick); ui.post(funcKeyTick); }

    /** 强制常亮歌曲屏保：默认开启。开启后屏幕常亮、直接显示当前歌曲页；关闭则恢复可熄屏操作。 */
    private boolean forceSaver() {
        return getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(KEY_FORCE_SAVER, true);
    }
    private void setForceSaver(boolean on) {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean(KEY_FORCE_SAVER, on).apply();
    }

    /** ★12-09：手机模式遥控器按键振动开关，默认开启。 */
    private boolean keyVibrate() {
        return getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(KEY_KEY_VIBRATE, true);
    }
    private void setKeyVibrate(boolean on) {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean(KEY_KEY_VIBRATE, on).apply();
    }
    /** 遥控器按键轻微振动：18ms，仅手机模式虚拟键调用；无振动器或开关关闭时静默跳过。 */
    private void tickVibrate() {
        if (!keyVibrate()) return;
        try {
            android.os.Vibrator vib = (android.os.Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vib == null || !vib.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(android.os.VibrationEffect.createOneShot(18, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vib.vibrate(18);
            }
        } catch (Throwable ignored) {}
    }

    /** 构建全屏暗色屏保：近黑背景 + 2:1 封面 + 歌名 + 歌手 + 底部游戏版本。 */
    private void buildSaverLayer() {
        saverLayer = new FrameLayout(this);
        saverLayer.setBackgroundColor(0xFF07070A);
        saverLayer.setVisibility(View.GONE);

        saverContent = new LinearLayout(this);
        saverContent.setOrientation(LinearLayout.VERTICAL);
        saverContent.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
        saverLayer.addView(saverContent, clp);

        // 封面 2:1，居中宽度取屏宽的 64%
        int cw = Math.round(getResources().getDisplayMetrics().widthPixels * 0.64f);
        int ch = cw / 2;
        // 电视不在跳舞时显示 APP logo（替代上一首歌残留），居中、等比缩放。
        int logoW = Math.round(getResources().getDisplayMetrics().widthPixels * 0.42f);
        saverLogo = new ImageView(this);
        saverLogo.setImageResource(R.drawable.app_icon);
        saverLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        saverLogo.setVisibility(View.GONE); // 收到空的 np（无歌曲）时才显示
        saverContent.addView(saverLogo, new LinearLayout.LayoutParams(logoW, logoW));

        saverCover = new ImageView(this);
        saverCover.setScaleType(ImageView.ScaleType.FIT_XY); // 推来的图已是 2:1，等比填满
        saverContent.addView(saverCover, new LinearLayout.LayoutParams(cw, ch));

        saverTitle = new TextView(this);
        saverTitle.setTextSize(20); saverTitle.setTextColor(0xFFEDEDF0);
        saverTitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(cw, -2);
        tp.topMargin = dp(18);
        saverContent.addView(saverTitle, tp);

        saverArtist = new TextView(this);
        saverArtist.setTextSize(14); saverArtist.setTextColor(0xFF9A9AA3);
        saverArtist.setGravity(Gravity.CENTER);
        saverContent.addView(saverArtist, new LinearLayout.LayoutParams(cw, -2));

        // ★实时心率：连接心率广播后显示，未连接隐藏。红心 + bpm，字号适中不抢封面。
        saverHr = new TextView(this);
        saverHr.setTextSize(22);
        saverHr.setTextColor(0xFFFF5A7A);
        saverHr.setGravity(Gravity.CENTER);
        saverHr.setTypeface(null, android.graphics.Typeface.BOLD);
        saverHr.setVisibility(View.GONE);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(cw, -2);
        hp.topMargin = dp(16);
        saverContent.addView(saverHr, hp);

        // 游戏版本放最下方
        saverVersion = new TextView(this);
        saverVersion.setTextSize(13); saverVersion.setTextColor(0xFF6E6E78);
        saverVersion.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(cw, -2);
        vp.topMargin = dp(40);
        saverContent.addView(saverVersion, vp);
        saverBattery=new TextView(this){
            final android.graphics.Paint edge=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(android.graphics.Canvas c){
                edge.setColor(getCurrentTextColor());
                edge.setStyle(android.graphics.Paint.Style.STROKE);
                edge.setStrokeWidth(dp(2));
                float end=getWidth()-dp(7),mid=getHeight()/2f;
                c.drawRoundRect(dp(2),dp(2),end,getHeight()-dp(2),dp(9),dp(9),edge);
                edge.setStyle(android.graphics.Paint.Style.FILL);
                c.drawRoundRect(end,mid-dp(7),getWidth(),mid+dp(7),dp(2),dp(2),edge);
                super.onDraw(c);
            }
        };
        saverBattery.setPadding(dp(13),dp(4),dp(18),dp(4));
        saverBattery.setTextSize(isSquareScreen()?20:32);
        saverBattery.setTypeface(null,android.graphics.Typeface.BOLD);
        saverBattery.setGravity(Gravity.CENTER);saverBattery.setVisibility(View.GONE);
        LinearLayout.LayoutParams batteryLp=new LinearLayout.LayoutParams(-2,-2);
        batteryLp.topMargin=dp(14);saverContent.addView(saverBattery,batteryLp);
        saverTitle.setMaxLines(2);saverArtist.setMaxLines(1);saverVersion.setMaxLines(1);
        for(TextView line:new TextView[]{saverTitle,saverArtist,saverVersion})
            line.setEllipsize(android.text.TextUtils.TruncateAt.END);
        saverContent.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            int height=0;
            for(int i=0;i<saverContent.getChildCount();i++){
                View child=saverContent.getChildAt(i);
                if(child.getVisibility()==View.GONE)continue;
                LinearLayout.LayoutParams lp=(LinearLayout.LayoutParams)child.getLayoutParams();
                height+=child.getMeasuredHeight()+lp.topMargin+lp.bottomMargin;
            }
            int free=b-t-v.getPaddingBottom()-dp(12);
            float fit=height>0&&free>0?Math.min(1f,free/(float)height):1f;
            v.setPivotY((b-t-v.getPaddingBottom())*.5f);
            v.setScaleX(fit);v.setScaleY(fit);
        });

        // 触摸任意处唤醒
        saverLayer.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) { wakeFromSaver(); return true; }
            return true;
        });
    }

    /** 手机体感页游戏锁屏：近黑底 + 2:1 封面 + 歌名歌手 + 底部「滑动解锁」滑条。 */
    private void buildGameLockLayer() {
        gameLockLayer = new FrameLayout(this);
        gameLockLayer.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        gameLockLayer.setVisibility(View.GONE);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        content.setPadding(0,0,0,dp(28));
        gameLockLayer.addView(content,new FrameLayout.LayoutParams(-1,-1));

        // 底部滑动解锁轨道：灰色圆角轨道 + 白色圆钮，从左侧滑到右侧解锁。
        final int trackW = Math.round(getResources().getDisplayMetrics().widthPixels * 0.62f);
        final int trackH = dp(60);
        final int thumbSz = dp(52);
        FrameLayout track = new FrameLayout(this);
        android.graphics.drawable.GradientDrawable tg = new android.graphics.drawable.GradientDrawable();
        tg.setColor(0xFF2A2A38); tg.setCornerRadius(trackH / 2f);
        tg.setStroke(dp(1), 0xFF4A4A5E);
        track.setBackground(tg);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(trackW, trackH);
        trLp.topMargin = dp(40);
        // 提示文字居中
        lockHint = new TextView(this);
        lockHint.setText("滑动解锁"); lockHint.setTextSize(15);
        lockHint.setTextColor(0xFFB9B9C4); lockHint.setGravity(Gravity.CENTER);
        track.addView(lockHint, new FrameLayout.LayoutParams(trackW, trackH, Gravity.CENTER));
        // 圆钮
        lockThumb = new View(this);
        android.graphics.drawable.GradientDrawable thd = new android.graphics.drawable.GradientDrawable();
        thd.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        thd.setColor(0xFFFFFFFF);
        lockThumb.setBackground(thd);
        FrameLayout.LayoutParams thLp = new FrameLayout.LayoutParams(thumbSz, thumbSz, Gravity.CENTER_VERTICAL);
        thLp.leftMargin = dp(4);
        track.addView(lockThumb, thLp);
        content.addView(track, trLp);

        lockThumbMax = trackW - thumbSz - dp(8);
        final float[] startX = {0};
        track.setOnTouchListener((v, e) -> {
            if (gameLockShown) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        startX[0] = e.getX(); return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = Math.max(0, Math.min(lockThumbMax, e.getX() - startX[0]));
                        lockThumb.setTranslationX(dx);
                        lockHint.setAlpha(1f - dx / (float) lockThumbMax * 0.8f);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float d = e.getX() - startX[0];
                        if (d >= lockThumbMax * 0.72f) hideGameLock();
                        else lockThumb.animate().translationX(0).setDuration(160).start();
                        lockHint.setAlpha(1f);
                        return true;
                }
            }
            return true; // 锁屏期间吃掉所有触摸，防误碰
        });
        // 覆盖层其它区域也吃掉触摸，必须走滑条解锁
        gameLockLayer.setOnTouchListener((v, e) -> true);
    }

    /** 收到电视正在播放信息：仅手机体感模式(PHONE)，有歌曲则自动锁屏，无歌曲则解锁。 */
    private void applyGameLock(BridgeService.NowPlaying np) {
        boolean hasSong = np != null && np.title != null && !np.title.isEmpty();
        if (mode != Mode.PHONE) { hideGameLock(); return; }
        if (!hasSong) { lastLockSong=null; hideGameLock(); return; }
        String key=np.title+"|"+np.artist+"|"+np.version;
        if(key.equals(lastLockSong))return;
        lastLockSong=key;
        showGameLock();
    }

    private void showGameLock() {
        if (gameLockShown) return;
        gameLockShown = true;
        saverContent.setPadding(0,0,0,dp(94));
        showSaver();
        lockThumb.setTranslationX(0);
        lockHint.setAlpha(1f);
        gameLockLayer.setVisibility(View.VISIBLE);
    }

    private void hideGameLock() {
        if (!gameLockShown) return;
        gameLockShown = false;
        saverContent.setPadding(0,0,0,0);
        gameLockLayer.setVisibility(View.GONE);
        noteInteraction(); // 解锁视为一次操作，重置屏保空闲计时
    }

    /** 用电视推来的数据刷新屏保内容；无歌曲（电视不在跳舞）时显示 APP logo，避免残留上一首。 */
    private void applyNowPlaying(BridgeService.NowPlaying np) {
        boolean hasSong = np != null && np.title != null && !np.title.isEmpty();
        saverLogo.setVisibility(hasSong ? View.GONE : View.VISIBLE);
        saverCover.setVisibility(hasSong ? View.VISIBLE : View.GONE);
        saverTitle.setVisibility(hasSong ? View.VISIBLE : View.GONE);
        saverArtist.setVisibility(hasSong ? View.VISIBLE : View.GONE);
        saverVersion.setVisibility(hasSong ? View.VISIBLE : View.GONE);
        if (!hasSong) {saverCover.setImageDrawable(null);return;}
        saverTitle.setText(np.title);
        saverArtist.setText(np.artist == null ? "" : np.artist);
        saverVersion.setText(np.version == null ? "" : np.version);
        Bitmap bmp = null;
        if (np.coverB64 != null && !np.coverB64.isEmpty()) {
            try {
                byte[] bytes = Base64.decode(np.coverB64, Base64.NO_WRAP);
                bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            } catch (Exception ignored) {}
        }
        saverCover.setImageBitmap(bmp);
        saverCover.setVisibility(bmp==null?View.GONE:View.VISIBLE);
        saverLogo.setVisibility(bmp==null?View.VISIBLE:View.GONE);
    }

    private void showSaver() {
        if (saverShown) return;
        saverShown = true;
        saverLayer.setVisibility(View.VISIBLE);
        saverStep = 0;
        ui.removeCallbacks(saverDriftTick); ui.post(saverDriftTick);
        ui.removeCallbacks(saverHrTick); ui.post(saverHrTick);   // 屏保实时心率
        dimForSaver(true);
        enterSaverFullscreen();
    }

    private void wakeFromSaver() {
        lastInteractionAt = System.currentTimeMillis();
        if (!saverShown) return;
        saverShown = false;
        saverLayer.setVisibility(View.GONE);
        ui.removeCallbacks(saverDriftTick);
        ui.removeCallbacks(saverHrTick);
        dimForSaver(false);
        exitSaverFullscreen();
    }

    /** 屏保期进入沉浸全屏：藏掉顶部状态栏/通知栏和导航栏，画面铺满，避免通知栏影响视觉。 */
    private void enterSaverFullscreen() {
        View v = getWindow().getDecorView();
        int flags = View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        v.setSystemUiVisibility(flags);
        // Android 9.0+ 用 DisplayCutout 让内容延伸到刘海/挖孔区域（如有）。
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams
                        .LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                getWindow().setAttributes(lp);
            } catch (Exception ignored) {}
        }
    }

    /** 唤醒时恢复状态栏/导航栏，正常操作界面。 */
    private void exitSaverFullscreen() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams
                        .LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
                getWindow().setAttributes(lp);
            } catch (Exception ignored) {}
        }
    }

    /** 屏保期进一步压暗到 12%（★12-09由20%下调省电），唤醒后回到桥接的 35%。 */
    private void dimForSaver(boolean on) {
        try {
            android.view.Window w = getWindow();
            android.view.WindowManager.LayoutParams lp = w.getAttributes();
            lp.screenBrightness = on ? 0.12f : 0.35f;
            w.setAttributes(lp);
        } catch (Exception ignored) {}
    }

    /** 有操作：唤醒屏保并重置空闲计时。 */
    private void noteInteraction() {
        lastInteractionAt = System.currentTimeMillis();
        if (saverShown && !gameLockShown) wakeFromSaver();
    }

    // ---------- 通用 UI（统一美化）----------
    /** 胶囊型玩家档案位图：底色=卡片色，白色粗描边，昵称居中（游戏贴玩家档案的样式）。首页展示与调色盘预览共用。 */
    private Bitmap capsuleBitmap(String name, int color, int wPx, int hPx) {
        Bitmap bmp = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(bmp);
        float r = hPx / 2f;
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setColor(color); p.setStyle(android.graphics.Paint.Style.FILL);
        c.drawRoundRect(new android.graphics.RectF(1, 1, wPx - 1, hPx - 1), r, r, p);
        p.setStyle(android.graphics.Paint.Style.STROKE); p.setColor(0xFFFFFFFF);
        p.setStrokeWidth(dp(3));
        c.drawRoundRect(new android.graphics.RectF(2, 2, wPx - 2, hPx - 2), r - 1, r - 1, p);
        p.setStyle(android.graphics.Paint.Style.FILL); p.setColor(0xFFFFFFFF);
        p.setTextAlign(android.graphics.Paint.Align.CENTER);
        p.setTypeface(android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD));
        String s = name == null ? "" : name;
        float ts = Math.min(hPx * 0.52f, dp(18));
        p.setTextSize(ts);
        while (p.measureText(s) > wPx - dp(20) && ts > dp(9)) { ts -= 1; p.setTextSize(ts); }
        android.graphics.Paint.FontMetrics fm = p.getFontMetrics();
        float y = hPx / 2f - (fm.ascent + fm.descent) / 2f;
        c.drawText(s, wPx / 2f, y, p);
        return bmp;
    }

    private TextView title(String s) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(22); t.setTextColor(C_TEXT);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(4), 0, dp(4));
        root.addView(t); return t;
    }
    private TextView subtitle(String s) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(12); t.setTextColor(C_MUTED);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, 0, 0, dp(14));
        root.addView(t); return t;
    }
    private TextView section(String s) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(13); t.setTextColor(C_ACCENT2);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setPadding(dp(4), dp(14), dp(4), dp(6));
        root.addView(t); return t;
    }
    private TextView label(String s) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(13); t.setTextColor(C_MUTED);
        t.setPadding(0, dp(6), 0, dp(4)); root.addView(t); return t;
    }
    private Button button(String s, View.OnClickListener l) {
        return button(s, l, false);
    }
    private Button button(String s, View.OnClickListener l, boolean primary) {
        Button btn = new Button(this);
        btn.setText(s); btn.setTextSize(15); btn.setAllCaps(false);
        btn.setTextColor(primary ? 0xFFFFFFFF : C_TEXT);
        btn.setTypeface(null, android.graphics.Typeface.BOLD);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(primary ? C_ACCENT : C_PANEL2);
        gd.setCornerRadius(dp(12));
        gd.setStroke(dp(1), primary ? C_ACCENT2 : 0xFF3A3A52);
        btn.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(50));
        lp.topMargin = dp(6); btn.setLayoutParams(lp); btn.setOnClickListener(l);
        root.addView(btn); return btn;
    }
    /** 运动参数输入框：与全局深色主题一致（浅字+深描边+数字键盘）。 */
    private EditText sportField(LinearLayout parent, String hint, int value) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setTextColor(C_TEXT);
        et.setHintTextColor(C_MUTED);
        et.setTextSize(15);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setPadding(0, dp(6), 0, dp(6));
        et.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF3A3A52));
        if (value > 0) et.setText(String.valueOf(value));
        parent.addView(et);
        return et;
    }
    /** 卡片容器：一组相关控件放进带圆角底色的区块。 */
    private LinearLayout card() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(C_PANEL);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(C_PANEL); gd.setCornerRadius(dp(14));
        gd.setStroke(dp(1), 0xFF2E2E42);
        box.setBackground(gd);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        box.setLayoutParams(lp);
        root.addView(box); return box;
    }
    /** 同 section()，但加进指定父容器（用于可整体隐藏的高级设置块）。 */
    private TextView sectionIn(LinearLayout parent, String s) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(13); t.setTextColor(C_ACCENT2);
        t.setTypeface(null, android.graphics.Typeface.BOLD);
        t.setPadding(dp(4), dp(14), dp(4), dp(6));
        parent.addView(t); return t;
    }
    /** 同 card()，但加进指定父容器。 */
    private LinearLayout cardIn(LinearLayout parent) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(C_PANEL);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(C_PANEL); gd.setCornerRadius(dp(14));
        gd.setStroke(dp(1), 0xFF2E2E42);
        box.setBackground(gd);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        box.setLayoutParams(lp);
        parent.addView(box); return box;
    }
    /** 在指定容器里加一个按钮（用于卡片内并排/分组）。 */
    private Button buttonIn(LinearLayout parent, String s, View.OnClickListener l, boolean primary) {
        Button btn = new Button(this);
        btn.setText(s); btn.setTextSize(14); btn.setAllCaps(false);
        btn.setTextColor(primary ? 0xFFFFFFFF : C_TEXT);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(primary ? C_ACCENT : C_PANEL2);
        gd.setCornerRadius(dp(10));
        gd.setStroke(dp(1), primary ? C_ACCENT2 : 0xFF3A3A52);
        btn.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(44));
        lp.topMargin = dp(5); btn.setLayoutParams(lp); btn.setOnClickListener(l);
        parent.addView(btn); return btn;
    }
    private void clear() {
        LearnState.active = false;   // 离开映射页即结束学习态
        ui.removeCallbacks(connOnlyTick);
        ui.removeCallbacks(padListTick);
        ui.removeCallbacks(padDetailGyroTick);
        ui.removeCallbacks(funcKeyTick);
        funcBtn1 = funcBtn2 = funcBtn3 = null;
        okBtn = null;
        fullBindNameView = null;
        tvConnOnly = null;
        padDetailGyroView = null;
        root.removeAllViews();
    }

    /** B 模式状态区：只显示是否已连接到电视（其余调试信息已移除）。 */
    private TextView tvConnOnly;
    private final Runnable connOnlyTick = new Runnable() {
        @Override public void run() {
            if (tvConnOnly == null || tvConnOnly.getParent() == null) return;
            boolean on = BridgeService.isConnectedToTv();
            // ★多人：显示本机体感号，方便多部手机区分各自身份
            int no = PhonePrefs.phonePid(MainActivity.this) % 10000;
            tvConnOnly.setText(on ? ("已连接电视 · 体感号 " + no) : ("未连接电视 · 体感号 " + no));
            tvConnOnly.setTextColor(on ? C_OK : C_BAD);
            ui.postDelayed(this, 500);
        }
    };
    private void connOnlyStatus() {
        LinearLayout box = card();
        labelIn(box, "实时状态");
        tvConnOnly = new TextView(this);
        tvConnOnly.setTextSize(isSquareScreen() ? 18 : 14);
        tvConnOnly.setTextColor(C_MUTED);
        box.addView(tvConnOnly);
        connOnlyTick.run();
    }

    /** B 页手柄列表每 2 秒刷新：让精简体感状态随出数变化。 */
    private final Runnable padListTick = new Runnable() {
        @Override public void run() {
            if (page == Page.B && padListBox != null && padListBox.getParent() != null) renderPadsOnly();
            ui.postDelayed(this, 2000);
        }
    };

    /** 顶部三页导航：A手机体感 / B蓝牙中转 / C玩家档案。当前页玫红高亮。 */
    private void navBar(Page active) {
        if(embeddedMode!=null)return;
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(C_PANEL);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(C_PANEL); gd.setCornerRadius(dp(12));
        nav.setBackground(gd);
        nav.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, isSquareScreen() ? dp(40) : dp(46));
        lp.bottomMargin = dp(10);
        nav.setLayoutParams(lp);
        root.addView(nav);
        // 顶部只显示模式名称，不再带 A/B/C 前缀
        String[] names = {"手机体感", "蓝牙中转", "玩家档案"};
        final Page[] targets = {Page.A, Page.B, Page.C};
        for (int i = 0; i < 3; i++) {
            final Page target = targets[i];
            TextView tab = new TextView(this);
            tab.setText(names[i]); tab.setTextSize(13);
            tab.setGravity(Gravity.CENTER);
            tab.setTextColor(active == target ? 0xFFFFFFFF : C_MUTED);
            tab.setTypeface(null, active == target
                    ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            android.graphics.drawable.GradientDrawable tg = new android.graphics.drawable.GradientDrawable();
            tg.setColor(active == target ? C_ACCENT : C_PANEL2);
            tg.setCornerRadius(dp(9));
            tab.setBackground(tg);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -1, 1f);
            tp.setMargins(dp(2), 0, dp(2), 0);
            tab.setLayoutParams(tp);
            tab.setPadding(0, dp(6), 0, dp(6));
            tab.setOnClickListener(v -> goPage(target));
            nav.addView(tab);
        }
    }

    /** 玩家档案页底部「返回」要回到的页面（进入 C 页前的来源，默认手机体感）。 */
    private Page cardReturnPage = Page.A;

    /** 页面切换统一入口。C页未连电视时也允许进入，但只显示"请连接游戏"提示。 */
    private void goPage(Page target) {
        switch (target) {
            case A: remoteScreen(); break;
            case B: padStatusScreen(); break;
            case C:
                // 记录来源：从哪个页进的玩家档案，底部「返回」就回哪个页。
                // cardScreen 内部重建走 this::cardScreen（不经 goPage），不会覆盖此值。
                if (page != Page.C) cardReturnPage = page;
                cardScreen(); break;
            default: home(); break;
        }
    }

    // ---------- 首页 ----------
    private void home() {
        if(embeddedMode!=null){finish();return;}
        stopBridge();
        mode = Mode.NONE;
        page = Page.HOME;
        // 回首页=用户主动停止：清除自动连接标记，下次启动停在首页让用户选。
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KEY_MODE, "NONE").apply();
        clear();
        title(embeddedMode == null ? "舞动TV控制器" : embeddedMode.equals("PHONE")
                ? "手机体感" : embeddedMode.equals("CAMERA") ? "摄像头体感" : "体感手柄接入");
        subtitle("选择模式后开始 · 需与电视同一局域网");

        LinearLayout box = card();
        labelIn(box, "电视 IP 地址");
        final EditText ip = new EditText(this);
        ip.setInputType(InputType.TYPE_CLASS_TEXT);
        ip.setText(getSharedPreferences(PREF, MODE_PRIVATE).getString(KEY_IP, ""));
        ip.setHint("电视/模拟器 IP，例如 172.20.10.3");
        ip.setTextSize(20);
        ip.setGravity(Gravity.CENTER);
        ip.setPadding(0, dp(6), 0, dp(6));
        ip.setTextColor(C_TEXT);
        ip.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF3A3A52));
        box.addView(ip);


        LinearLayout grid=new LinearLayout(this);grid.setOrientation(LinearLayout.VERTICAL);
        box.addView(grid,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout row1=tileRow(grid),row2=tileRow(grid),row3=tileRow(grid);
        addModeTile(row1,"手机体感",0xff315baa,0,v->connectHomeMode(ip,"PHONE"));
        addModeTile(row1,"摄像头体感",0xff7944bc,1,v->connectHomeMode(ip,"CAMERA"));
        boolean supportsMotionController=Build.VERSION.SDK_INT>=31;
        if(supportsMotionController){
            addModeTile(row2,"体感手柄接入",0xff168570,2,v->connectHomeMode(ip,"PAD"));
        }
        addModeTile(row2,"玩家档案",0xffb26b27,3,v->goPage(Page.C));
        homeHrBtn=addModeTile(supportsMotionController?row3:row2,"心率广播",0xffb12c63,4,v->openHeartRate(Page.HOME));
        homeHrBtn.caption(BridgeService.hrStatusText());
        addModeTile(row3,"退出应用",0xff50566e,5,v->{stopBridge();finish();android.os.Process.killProcess(android.os.Process.myPid());});
        // 强制常亮歌曲屏保开关（默认开启）：开启后屏幕不锁屏、直接显示当前歌曲页，带防烧屏微移。
        CheckBox forceSaverCb = new CheckBox(this);
        forceSaverCb.setText("常亮显示当前歌曲（防烧屏）");
        forceSaverCb.setTextSize(14);
        forceSaverCb.setTextColor(C_TEXT);
        forceSaverCb.setChecked(forceSaver());
        forceSaverCb.setButtonTintList(android.content.res.ColorStateList.valueOf(C_ACCENT2));
        forceSaverCb.setPadding(dp(2), dp(8), dp(2), dp(4));
        forceSaverCb.setOnCheckedChangeListener((v, on) -> {
            setForceSaver(on);
            toast(on ? "已开启常亮歌曲屏保，无需再开熄屏权限"
                    : "已关闭常亮，进模式 B 可设置熄屏操作");
        });
        box.addView(forceSaverCb);

        // 版本区：图标居中显示在版本编号上方；底部说明已按要求删除。
        ImageView appIcon = new ImageView(this);
        appIcon.setImageResource(R.drawable.app_icon);
        appIcon.setAdjustViewBounds(true);
        int iconSz = dp(72);
        LinearLayout iconRow = new LinearLayout(this);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setGravity(Gravity.CENTER_HORIZONTAL);
        iconRow.addView(appIcon, new LinearLayout.LayoutParams(iconSz, iconSz));
        // logo 与上方操作区留出呼吸空间，避免贴得太死
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(-1, -2);
        iconLp.topMargin = dp(30);
        root.addView(iconRow, iconLp);

        // 页面最下方显示当前版本（用户要求：只留版本编号）。
        TextView ver = new TextView(this);
        ver.setText("版本 " + APP_VERSION);
        ver.setTextSize(12); ver.setTextColor(C_MUTED);
        ver.setGravity(android.view.Gravity.CENTER);
        ver.setPadding(0, dp(8), 0, dp(4)); root.addView(ver);
        // ★锁屏提示：放在版本号下方，醒目暖红。
        TextView noLockTip = new TextView(this);
        noLockTip.setText("运行时请勿锁屏，否则会断开体感数据。");
        noLockTip.setTextSize(12); noLockTip.setTextColor(0xFFFF7043);
        noLockTip.setGravity(android.view.Gravity.CENTER);
        noLockTip.setPadding(0, 0, 0, dp(4)); root.addView(noLockTip);

    }

    private void connectHomeMode(EditText ip, String requested) {
        String address = ip.getText().toString().trim();
        boolean pad = "PAD".equals(requested);
        if (pad && Build.VERSION.SDK_INT < 31) return;
        if (address.isEmpty() && pad) {
            address = getSharedPreferences(PREF,MODE_PRIVATE).getString(KEY_IP,"127.0.0.1");
            if (address.isEmpty()) address = "127.0.0.1";
        }
        if (address.isEmpty()) {
            toast("请填电视 IP");
            return;
        }
        connectMode(address,requested);
    }

    private void connectMode(String address,String requested) {
        boolean pad="PAD".equals(requested);
        if(pad && Build.VERSION.SDK_INT<31){finish();return;}
        saveIp(address);
        if ("CAMERA".equals(requested)) {
            openCameraMode(address);
        } else {
            saveMode(requested);
            mode = pad ? Mode.PAD : Mode.PHONE;
            startBridge(address, requested);
            if (pad) padStatusScreen();
            else remoteScreen();
        }
    }

    private LinearLayout tileRow(LinearLayout parent){
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);parent.addView(row,lp);return row;
    }
    private ControllerModeTile addModeTile(LinearLayout row,String title,int color,int icon,View.OnClickListener click){
        ControllerModeTile tile=new ControllerModeTile(this,title,color,icon);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(106),1f);
        if(row.getChildCount()==0)lp.rightMargin=dp(4);else lp.leftMargin=dp(4);
        row.addView(tile,lp);tile.setOnClickListener(click);return tile;
    }
    /** 卡片内的说明文字。 */
    private TextView labelIn(LinearLayout parent, String s) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(12); t.setTextColor(C_MUTED);
        t.setPadding(0, 0, 0, dp(4));
        parent.addView(t); return t;
    }

    private void saveIp(String s) {
        if(embeddedMode!=null)return;
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KEY_IP, s).apply();
    }

    private void saveMode(String m) {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString(KEY_MODE, m).apply();
    }

    private float origBrightness = -1;

    private void startBridge(String ip, String m) {
        if(!"CAMERA".equals(m))dimScreenForBurnIn();
        // 恢复熄屏能力：不再强制常亮。
        // FLAG_SHOW_WHEN_LOCKED + FLAG_DISMISS_KEYGUARD：手柄返回键(BACK)是系统唤醒键，
        // 会点亮屏幕并弹锁屏；这两个标志让Activity窗口盖在锁屏之上、无密码锁屏直接解除，
        // 这样亮屏后手柄键不会被锁屏吃掉，不解锁也能继续操作电视。
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        // 常亮歌曲屏保开启时：屏幕强制不锁（FLAG_KEEP_SCREEN_ON），但进入模式默认直接显示
        // 手柄/遥控操作界面，不再一进来就盖一层近黑屏保（那样像锁屏、要触摸才唤醒）。
        // 歌曲屏保仍由空闲 30 秒自然触发；关闭常亮时保持原来的可熄屏操作。
        if (forceSaver()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        lastInteractionAt = System.currentTimeMillis();
        ui.removeCallbacks(idleTick); if(mode!=Mode.CAMERA)ui.post(idleTick);
        Intent it = new Intent(this, BridgeService.class);
        it.putExtra("action", BridgeService.ACTION_START);
        it.putExtra(BridgeService.EXTRA_IP, embeddedMode==null?ip:BridgeService.homeIp(this));
        it.putExtra(BridgeService.EXTRA_MODE, m);
        it.putExtra(BridgeService.EXTRA_FORCE_SAVER, mode!=Mode.CAMERA&&forceSaver());
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(it); else startService(it);
    }

    private void stopBridge() {
        hideGameLock();lastLockSong=null;
        restoreBrightness();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (saverShown) wakeFromSaver();
        ui.removeCallbacks(idleTick);
        Intent it = new Intent(this, BridgeService.class);
        it.putExtra("action", BridgeService.ACTION_STOP);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(it); else startService(it);
    }

    /** 桥接常亮期间压低屏幕亮度，减少 OLED 烧屏风险并省电。 */
    private void dimScreenForBurnIn() {
        try {
            android.view.Window w = getWindow();
            android.view.WindowManager.LayoutParams lp = w.getAttributes();
            if (origBrightness < 0) origBrightness = lp.screenBrightness;
            lp.screenBrightness = 0.35f;   // 35% 亮度
            w.setAttributes(lp);
        } catch (Exception ignored) {}
    }

    private void restoreBrightness() {
        try {
            if (origBrightness < 0) return;
            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.screenBrightness = origBrightness; // -1 恢复系统自动亮度
            getWindow().setAttributes(lp);
            origBrightness = -1;
        } catch (Exception ignored) {}
    }

    private void statusBlock() {
        LinearLayout box = card();
        labelIn(box, "实时状态");
        tvStats = new TextView(this);
        tvStats.setTextSize(15); tvStats.setTextColor(C_TEXT);
        tvStats.setText(BridgeService.statsPhone());
        box.addView(tvStats);
        ui.removeCallbacks(statsTick); ui.post(statsTick);
    }

    // ---------- 手机体感：晃动手机体感 + 屏幕虚拟遥控键 ----------
    /** ★12-09：手机模式遥控器全屏化开关，默认关闭。开启后只显示7个遥控键+全屏/振动开关，按键加大间距。 */
    private boolean remoteFullscreen() {
        return getSharedPreferences(PREF, MODE_PRIVATE).getBoolean(KEY_REMOTE_FULLSCREEN, false);
    }
    private void setRemoteFullscreen(boolean on) {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putBoolean(KEY_REMOTE_FULLSCREEN, on).apply();
    }

    /** 手机体感绑定的玩家档案昵称；未绑定返回空串。普通页与全屏页共用。 */
    private String boundCardName() {
        String boundId = BridgeService.phoneBindCard(this);
        if (boundId.isEmpty()) return "";
        JSONArray cards = PhonePrefs.loadCardsJson(this);
        for (int i = 0; i < cards.length(); i++) {
            JSONObject co = cards.optJSONObject(i);
            if (co != null && boundId.equals(co.optString("id", ""))) {
                return co.optString("name", "玩家档案");
            }
        }
        return "";
    }

    private void remoteScreen() {
        page = Page.A;
        clear();
        final boolean full = remoteFullscreen();
        fullRemoteKeys = full;   // 影响 keyRowHeight / keyCell 间距

        if (!full) {
            // 普通模式：完整页面（导航栏/状态/玩家档案/停止连接/心率广播）
            navBar(Page.A);
            title("手机体感");
            boolean square = isSquareScreen();
            if (square) {
                connOnlyStatus();
            } else {
                subtitle(embeddedMode==null?"晃动手机即体感，用下方遥控键操作电视选角":"用下方按键选角，握住本机跟随动作游玩");
                statusBlock();
            }
            section("玩家档案");
            LinearLayout bindBox = card();
            String boundId = BridgeService.phoneBindCard(this);
            String boundName = embeddedMode==null?"未绑定（电视按顺序分配）":"未绑定（按接入顺序分配）";
            if (!boundId.isEmpty()) {
                JSONArray cards = PhonePrefs.loadCardsJson(this);
                for (int i = 0; i < cards.length(); i++) {
                    JSONObject co = cards.optJSONObject(i);
                    if (co != null && boundId.equals(co.optString("id", ""))) {
                        boundName = co.optString("name", "玩家档案"); break;
                    }
                }
            }
            buttonIn(bindBox, "绑定玩家档案：" + boundName, v -> openPhoneBindDialog(), false);
            // 注意：card() 内部已把 bindBox 加进 root，这里不能再 addView —— 否则
            // "The specified child already has a parent" 闪退（0.1003.16 实测）。
        }

        // ★12-09 22:53：全屏下对齐——顶部占位容器；大屏(sw>=600dp，折叠屏展开/平板)在空区域居中显示品牌logo，
        // 小屏(折叠外屏方屏/普通手机)只显示按键、不显示logo。下对齐对两者都保留。
        final LinearLayout fullTopArea = full ? new LinearLayout(this) : null;
        final boolean bigScreen = getResources().getConfiguration().smallestScreenWidthDp >= 600;
        if (full) {
            fullTopArea.setOrientation(LinearLayout.VERTICAL);
            fullTopArea.setGravity(Gravity.CENTER);
            root.addView(fullTopArea, new LinearLayout.LayoutParams(-1, 0));
            if (bigScreen) {
                ImageView logo = new ImageView(this);
                logo.setImageResource(R.drawable.app_icon);
                logo.setAdjustViewBounds(true);
                logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
                int logoSize = dp(120);
                fullTopArea.addView(logo, new LinearLayout.LayoutParams(logoSize, logoSize));
            }
        }

        // ★12-09 22:45：开关对象先建好；全屏模式放到标题行右侧横向排列（文字精简为「全屏」「振动」），
        // 普通模式仍在按键卡片底部（保留原文字「全屏按键」「按键振动」）。
        CheckBox fullCb = new CheckBox(this);
        fullCb.setText(full ? "全屏" : "全屏按键");
        fullCb.setTextSize(full ? 13 : 14);
        fullCb.setTextColor(C_TEXT);
        fullCb.setChecked(full);
        fullCb.setButtonTintList(android.content.res.ColorStateList.valueOf(C_ACCENT2));
        fullCb.setPadding(dp(2), dp(6), dp(2), dp(2));
        fullCb.setOnCheckedChangeListener((v, on) -> {
            setRemoteFullscreen(on);
            ui.post(() -> remoteScreen());   // 重建页面切换布局
        });
        CheckBox vibCb = new CheckBox(this);
        vibCb.setText(full ? "振动" : "按键振动");
        vibCb.setTextSize(full ? 13 : 14);
        vibCb.setTextColor(C_TEXT);
        vibCb.setChecked(keyVibrate());
        vibCb.setButtonTintList(android.content.res.ColorStateList.valueOf(C_ACCENT2));
        vibCb.setPadding(dp(2), dp(6), dp(2), dp(2));
        vibCb.setOnCheckedChangeListener((v, on) -> { setKeyVibrate(on); tickVibrate(); });

        if (full) {
            // 标题行：左标题 + 右侧两个开关横向排列（对齐原截图右上角蓝色框位置）
            LinearLayout header = new LinearLayout(this);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
            hlp.topMargin = dp(14);
            header.setLayoutParams(hlp);
            // ★12-11：标题位改为显示手机体感绑定的玩家卡昵称（取代原「遥控按键（全屏）」）。
            TextView ht = new TextView(this);
            fullBindNameView = ht;
            String bindName = boundCardName();
            ht.setText(bindName.isEmpty() ? "未绑定人物卡" : bindName);
            ht.setTextSize(16); ht.setTextColor(C_ACCENT2);
            ht.setTypeface(null, android.graphics.Typeface.BOLD);
            ht.setPadding(dp(4), 0, dp(4), dp(6));
            ht.setSingleLine(true);
            ht.setEllipsize(android.text.TextUtils.TruncateAt.END);
            header.addView(ht, new LinearLayout.LayoutParams(0, -2, 1f));
            header.addView(fullCb, new LinearLayout.LayoutParams(-2, -2));
            header.addView(vibCb, new LinearLayout.LayoutParams(-2, -2));
            root.addView(header);
        } else {
            section("遥控器");
        }
        LinearLayout box = card();
        // ★12-11 3 列网格四角=彩色功能键：行1 功能键1(黄)-上-功能键2(绿) / 行2 左-确认-右 / 行3 功能键3(蓝)-下-返回(红)。
        View c1 = coloredKeyCell("功能键1", PhonePrefs.KEY_SWITCH_CHAR, C_FUNC1);
        funcBtn1 = (Button) c1; funcGd1 = (android.graphics.drawable.GradientDrawable) funcBtn1.getBackground();
        View c2 = coloredKeyCell("功能键2", PhonePrefs.KEY_FUNC2, C_FUNC2);
        funcBtn2 = (Button) c2; funcGd2 = (android.graphics.drawable.GradientDrawable) funcBtn2.getBackground();
        View c3 = coloredKeyCell("功能键3", PhonePrefs.KEY_FUNC3, C_FUNC3);
        funcBtn3 = (Button) c3; funcGd3 = (android.graphics.drawable.GradientDrawable) funcBtn3.getBackground();
        View backCell = coloredKeyCell("返回", KeyEvent.KEYCODE_BACK, C_BACK);
        box.addView(keyRow(
                c1,
                keyCell("上", KeyEvent.KEYCODE_DPAD_UP),
                c2));
        okBtn = keyCell("确认", KeyEvent.KEYCODE_DPAD_CENTER);
        box.addView(keyRow(
                keyCell("左", KeyEvent.KEYCODE_DPAD_LEFT),
                okBtn,
                keyCell("右", KeyEvent.KEYCODE_DPAD_RIGHT)));
        box.addView(keyRow(
                c3,
                keyCell("下", KeyEvent.KEYCODE_DPAD_DOWN),
                backCell));
        startFuncKeyTick();   // 定时根据 TV 状态刷新功能键文字/显隐

        // ★12-09：普通模式下两个开关仍放卡片底部；全屏模式已移到标题行右侧
        if (!full) {
            box.addView(fullCb);
            box.addView(vibCb);
        }

        if (!full) {
            // 停止连接：遥控器下方独立按钮（方屏下同时作为返回入口）
            button("停止连接", v -> home(), false);
            // 心率广播：手机 BLE 采集 → 经桥透传电视运动记录（首页也有入口，两种模式通用）
            button("心率广播：" + BridgeService.hrStatusText(), v -> openHeartRate(Page.A), false);
        }
        // ★全屏下对齐：布局完成后测量剩余高度，把按键区整体压到屏幕底部（logo 随占位区一起位于按键上方）
        if (full) {
            root.post(() -> {
                if (fullTopArea.getParent() == null) return;
                int total = container.getHeight() - root.getPaddingTop() - root.getPaddingBottom();
                int used = 0;
                for (int i = 0; i < root.getChildCount(); i++) {
                    View c = root.getChildAt(i);
                    if (c == fullTopArea) continue;
                    used += c.getMeasuredHeight();
                    android.view.ViewGroup.LayoutParams lp = c.getLayoutParams();
                    if (lp instanceof LinearLayout.LayoutParams) {
                        used += ((LinearLayout.LayoutParams) lp).topMargin + ((LinearLayout.LayoutParams) lp).bottomMargin;
                    }
                }
                int spare = Math.max(0, total - used);
                fullTopArea.setLayoutParams(new LinearLayout.LayoutParams(-1, spare));
            });
        }
    }

    /** 心率广播页：手机 BLE 扫描连接心率广播设备，实时显示 bpm，采集后经 8898 桥透传电视。 */
    private TextView hrStatusText;
    private ControllerModeTile homeHrBtn;                    // 首页心率按钮，回首页时刷新状态
    private Page hrReturnPage = Page.HOME;       // 心率页从哪进的返回哪
    private final Runnable hrTick = new Runnable() {
        @Override public void run() {
            String st = BridgeService.hrStatusText();
            if (hrStatusText != null && hrStatusText.getParent() != null) hrStatusText.setText(st);
            if (homeHrBtn != null && homeHrBtn.getParent() != null) homeHrBtn.caption(st);
            ui.postDelayed(this, 600);
        }
    };
    /** 打开心率页并记录来源页（首页/手机体感/蓝牙手柄均可进）。 */
    private void openHeartRate(Page from) {
        hrReturnPage = from;
        heartRateScreen();
    }
    private void heartRateScreen() {
        clear();
        navBar(hrReturnPage);
        title("心率广播");
        subtitle("手环开启「心率广播」后，手机扫描连接，心率实时同步电视");
        LinearLayout box = card();
        hrStatusText = new TextView(this);
        hrStatusText.setTextSize(isSquareScreen() ? 20 : 16);
        hrStatusText.setTextColor(C_ACCENT2);
        hrStatusText.setText(BridgeService.hrStatusText());
        box.addView(hrStatusText);
        label("手机体感、蓝牙手柄两种模式都可用；连上后切模式不停采，心率持续同步电视。");
        label("电视运动记录会用此心率估算消耗；未连接时按体重估算。");
        button("开始扫描连接手环", v -> requestHrPermissionsAndStart(), true);
        button("断开心率", v -> { BridgeService.stopHeartRate(); hrStatusText.setText(BridgeService.hrStatusText()); }, false);
        button("返回", v -> goPage(hrReturnPage), false);
        BridgeService.setHrCb((bpm, state) -> {
            if (hrStatusText != null && hrStatusText.getParent() != null) hrStatusText.setText(state);
        });
        ui.removeCallbacks(hrTick);
        hrTick.run();
    }

    private static final int REQ_HR = 9601;
    private void requestHrPermissionsAndStart() {
        String[] perms = BleHeartRate.requiredPermissions();
        boolean need = false;
        for (String p : perms)
            if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) need = true;
        if (need) { requestPermissions(perms, REQ_HR); return; }
        BridgeService.startHeartRate(this);
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == REQ_HR) {
            // 三项权限（定位 + 蓝牙扫描 + 蓝牙连接）必须全部授予；少一项旧 targetSdk 都扫不到 BLE。
            boolean ok = grants.length > 0;
            for (int g : grants) if (g != android.content.pm.PackageManager.PERMISSION_GRANTED) ok = false;
            if (ok) BridgeService.startHeartRate(this);
            else Toast.makeText(this, "需同时授予定位和蓝牙权限才能连接心率广播设备", Toast.LENGTH_LONG).show();
        }
    }

    /** 手机体感绑定玩家档案：从本地卡库单选，选中后同步给电视（pid=0），名牌即显示这张卡。 */
    private void openPhoneBindDialog() {
        JSONArray arr = PhonePrefs.loadCardsJson(this);
        final String[] ids = new String[arr.length() + 1];
        final String[] labels = new String[arr.length() + 1];
        String cur = BridgeService.phoneBindCard(this);
        ids[0] = ""; labels[0] = "不绑定（电视按顺序分配）";
        int checked = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            ids[i + 1] = o.optString("id", "");
            labels[i + 1] = o.optString("name", "玩家档案");
            if (!cur.isEmpty() && cur.equals(ids[i + 1])) checked = i + 1;
        }
        final int[] picked = {checked};
        new android.app.AlertDialog.Builder(this)
                .setTitle("手机体感绑定玩家档案")
                .setSingleChoiceItems(labels, checked, (d, w) -> picked[0] = w)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> {
                    String cardId = ids[picked[0]];
                    BridgeService.setPhoneBindCard(this, cardId);
                    BridgeService.syncPhoneBind(this, cardId);
                    remoteScreen(); // 刷新绑定卡显示
                }).show();
    }

    /** 3 格一行的遥控键容器。 */
    private LinearLayout keyRow(View a, View b, View c) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        int h = keyRowHeight();
        row.addView(a, new LinearLayout.LayoutParams(0, h, 1f));
        row.addView(b, new LinearLayout.LayoutParams(0, h, 1f));
        row.addView(c, new LinearLayout.LayoutParams(0, h, 1f));
        return row;
    }
    /** 占位空格。 */
    private View spacerCell() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, keyRowHeight(), 1f));
        return v;
    }
    /** 发按键的虚拟键格（撑满该格）。 */
    private View keyCell(String text, final int kc) {
        Button b = new Button(this);
        b.setText(text); b.setTextSize(15); b.setAllCaps(false);
        b.setTextColor(C_TEXT);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(C_PANEL2); gd.setCornerRadius(dp(12));
        gd.setStroke(dp(1), 0xFF3A3A52);
        b.setBackground(gd);
        b.setLayoutParams(new LinearLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) b.getLayoutParams();
        // ★12-11 按键增加一点点间距（原来贴合）；全屏模式更大
        int mgSide = fullRemoteKeys ? dp(10) : dp(5);
        int mgV = fullRemoteKeys ? dp(12) : dp(7);
        lp.setMargins(mgSide, mgV, mgSide, mgV);
        attachKeyTouch(b, gd, kc);
        return b;
    }
    /** ★12-11 彩色功能键：底色用主题色淡染、文字用亮色，按下加深。返回键红色。 */
    private View coloredKeyCell(String text, final int kc, final int color) {
        Button b = new Button(this);
        b.setText(text); b.setTextSize(13); b.setAllCaps(false);
        b.setTextColor(color);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        final android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(mixWithBg(color, 0.18f)); gd.setCornerRadius(dp(12));
        gd.setStroke(dp(2), color);
        b.setBackground(gd);
        b.setPadding(0,0,0,0);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setLayoutParams(new LinearLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) b.getLayoutParams();
        // ★12-11 按键增加一点点间距（原来贴合）
        int mgSide = fullRemoteKeys ? dp(10) : dp(5);
        int mgV = fullRemoteKeys ? dp(12) : dp(7);
        lp.setMargins(mgSide, mgV, mgSide, mgV);
        b.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                gd.setColor(mixWithBg(color, 0.42f)); b.setBackground(gd);
                tickVibrate();
                BridgeService.relayKey("PHONE", PhonePrefs.phonePid(this), kc, KeyEvent.ACTION_DOWN);
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                gd.setColor(mixWithBg(color, 0.18f)); b.setBackground(gd);
                BridgeService.relayKey("PHONE", PhonePrefs.phonePid(this), kc, KeyEvent.ACTION_UP);
            }
            return false;
        });
        return b;
    }
    /** 把彩色按 alpha 比例混到深色背景上，得到暗色主题下不刺眼的底色。 */
    private static int mixWithBg(int color, float ratio) {
        int a = (int) (255 * ratio);
        int r = (color >> 16) & 0xFF, g = (color >> 8) & 0xFF, bl = color & 0xFF;
        int br = (C_BG >> 16) & 0xFF, bg = (C_BG >> 8) & 0xFF, bb = C_BG & 0xFF;
        return 0xFF000000 | ((br + (r - br) * a / 255) << 16)
                | ((bg + (g - bg) * a / 255) << 8) | (bb + (bl - bb) * a / 255);
    }

    /** 根据电视推来的 UI 状态更新三个功能键文字与显隐；无状态/其它页隐藏。 */
    private void updateFuncKeys() {
        if (funcBtn1 == null || funcBtn2 == null || funcBtn3 == null) return;
        int page = BridgeService.uiPage();
        // ★功能键不再因 3 秒未收到 UI 帧就闪一下隐藏：只要桥接仍连着，沿用最后一次有效页面
        boolean fresh = BridgeService.isConnectedToTv() && (BridgeService.uiStateFresh() || BridgeService.uiPage() != 0);
        // ★12-12 20:12 定稿：确认键全程显示——成员要靠它进设置页。
        //  房间歌曲页成员按确认不会误选歌：TV 端（showSongs 的 OnItemClick）拦截并提示「只有房主可以选择歌曲」。
        if (okBtn != null) okBtn.setVisibility(View.VISIBLE);
        if (!fresh || page == 0) {
            funcBtn1.setVisibility(View.INVISIBLE);
            funcBtn2.setVisibility(View.INVISIBLE);
            funcBtn3.setVisibility(View.INVISIBLE);
            return;
        }
        if (page == 1) { // 歌曲页
            funcBtn1.setVisibility(View.VISIBLE); funcBtn1.setText("切换排序");
            funcBtn2.setVisibility(View.VISIBLE);
            funcBtn2.setText(BridgeService.uiMultiGroup() ? "下一分组" : "下一页");
            funcBtn3.setVisibility(View.VISIBLE);
            funcBtn3.setText(BridgeService.uiSort() == 4 ? "刷新随机"
                    : (BridgeService.uiDesc() ? "升序" : "降序"));
        } else if (page == 2) { // 收藏页
            funcBtn1.setVisibility(View.VISIBLE); funcBtn1.setText("收藏顺序");
            funcBtn2.setVisibility(View.INVISIBLE);
            funcBtn3.setVisibility(View.INVISIBLE);
        } else if (page == 3) { // 选角页
            funcBtn1.setVisibility(View.VISIBLE); funcBtn1.setText("切换名牌");
            // ★房间2.0铁律：房间选角页已隐藏运动/PK/试听/随机/开始键，手机端对应功能键也必须隐藏，
            //  且硬件按下无反应（电视端已屏蔽）。故房间内 funcBtn2(运动)/funcBtn3(PK) 一律隐藏。
            boolean roomSel = BridgeService.uiRoomSel();
            if (roomSel) {
                funcBtn2.setVisibility(View.INVISIBLE);
                funcBtn3.setVisibility(View.INVISIBLE);
            } else {
                funcBtn2.setVisibility(View.VISIBLE);
                funcBtn2.setText(BridgeService.uiSport() ? "关运动" : "开运动");
                if (BridgeService.uiPk()) { funcBtn3.setVisibility(View.VISIBLE); funcBtn3.setText("一键PK"); }
                else funcBtn3.setVisibility(View.INVISIBLE);
            }
        }
    }

    /** 自定义点击（停止连接）的格子，样式同虚拟键。 */
    private View actionCell(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text); b.setTextSize(15); b.setAllCaps(false);
        b.setTextColor(C_TEXT);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(C_PANEL2); gd.setCornerRadius(dp(12));
        gd.setStroke(dp(1), 0xFF3A3A52);
        b.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -1);
        lp.setMargins(dp(3), dp(4), dp(3), dp(4));
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        return b;
    }
    private void attachKeyTouch(final Button b, final android.graphics.drawable.GradientDrawable gd, final int kc) {
        b.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                gd.setColor(C_ACCENT); b.setBackground(gd);
                tickVibrate(); // ★12-09：手机模式遥控器按键轻微振动
                BridgeService.relayKey("PHONE", PhonePrefs.phonePid(this), kc, KeyEvent.ACTION_DOWN);
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                gd.setColor(C_PANEL2); b.setBackground(gd);
                BridgeService.relayKey("PHONE", PhonePrefs.phonePid(this), kc, KeyEvent.ACTION_UP);
            }
            return false;
        });
    }

    private void virtualKey(LinearLayout row, String text, final int kc) {
        virtualKey(row, text, kc, 0);
    }

    /** widthDp>0 时固定宽度（单行上下/返回键居中用），否则平分整行。 */
    private void virtualKey(LinearLayout row, String text, final int kc, int widthDp) {
        Button b = new Button(this);
        b.setText(text); b.setTextSize(15); b.setAllCaps(false);
        b.setTextColor(C_TEXT);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(C_PANEL2); gd.setCornerRadius(dp(12));
        gd.setStroke(dp(1), 0xFF3A3A52);
        b.setBackground(gd);
        LinearLayout.LayoutParams lp = widthDp > 0
                ? new LinearLayout.LayoutParams(dp(widthDp), dp(56))
                : new LinearLayout.LayoutParams(0, dp(56), 1f);
        lp.setMargins(dp(3), dp(4), dp(3), dp(4));
        b.setLayoutParams(lp);
        b.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                gd.setColor(C_ACCENT); b.setBackground(gd);
                BridgeService.relayKey("PHONE", PhonePrefs.phonePid(this), kc, KeyEvent.ACTION_DOWN);
            } else if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                gd.setColor(C_PANEL2); b.setBackground(gd);
                BridgeService.relayKey("PHONE", PhonePrefs.phonePid(this), kc, KeyEvent.ACTION_UP);
            }
            return false;
        });
        row.addView(b);
    }

    // ---------- 模式B：手柄中转 + 手柄管理 ----------
    private String tvIpB;
    private TextView a11yStatus;
    private LinearLayout advSection;    // 熄屏与后台块：常亮开启时隐藏
    private LinearLayout padListBox;

    private void padStatusScreen() {
        page = Page.B;
        clear();
        navBar(Page.B);
        title("蓝牙中转");
        subtitle("手柄连上后自动采集体感、透传按键；点手柄进入设置");

        // 实时状态：只显示是否已连接到电视
        connOnlyStatus();

        // 蓝牙手柄兼容性醒目提示（用户要求）：MIUI/HyperOS 对 Joy-Con 支持差，PS4 手柄正常。
        TextView compatTip = new TextView(this);
        compatTip.setText("提示：部分手机受系统蓝牙设计限制，可能无法连接 Joy-Con、无法同时连接多个手柄、" +
                "或连接后无法获取体感数据（已知小米手机连 Joy-Con 有此问题，PS4 手柄正常）。" +
                "请根据手机实际情况测试，体感异常时改用「手机体感」模式的手机自身陀螺仪。");
        compatTip.setTextSize(13);
        compatTip.setTextColor(0xFFFFCC80);   // 醒目琥珀色
        compatTip.setTypeface(null, android.graphics.Typeface.BOLD);
        compatTip.setBackgroundColor(0x33FF9800);
        compatTip.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams compatLp = new LinearLayout.LayoutParams(-1, -2);
        compatLp.topMargin = dp(14);   // 与上方实时状态拉开一点距离
        root.addView(compatTip, compatLp);

        button("打开系统蓝牙设置", v -> {
            try {
                startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
            } catch (android.content.ActivityNotFoundException unavailable) {
                toast("请在系统设置中打开蓝牙并连接手柄");
            }
        });
        button("刷新手柄列表", v -> {
            noteInteraction();
            renderPads();
        });

        // 电视换卡后回传 → 刷新手柄列表的绑定显示
        BridgeService.setBindBackCb((key, pid, cardId) -> {
            if (page == Page.B && padListBox != null && padListBox.getParent() != null) renderPads();
        });

        section("手柄列表");
        padListBox = card();
        renderPads();
        ui.removeCallbacks(padListTick); ui.post(padListTick);

        // 熄屏与后台：常亮屏保默认开启时屏幕不熄，手柄按键直接由本界面透传，完全用不到无障碍服务，
        // 所以这块（含红色"未开启"提示）在常亮开启时整体隐藏，避免误导玩家以为必须开权限。
        // 只有玩家主动关掉常亮、需要熄屏后继续操作时才显示。
        advSection = new LinearLayout(this);
        advSection.setOrientation(LinearLayout.VERTICAL);
        root.addView(advSection);
        sectionIn(advSection, "熄屏与后台（关闭常亮后才需要）");
        LinearLayout sysBox = cardIn(advSection);
        a11yStatus = new TextView(sysBox.getContext());
        a11yStatus.setTextSize(12);
        a11yStatus.setPadding(0, dp(2), 0, dp(4));
        sysBox.addView(a11yStatus);
        refreshA11yStatus();
        buttonIn(sysBox, "开启熄屏操作（无障碍设置）", v -> {
            try {
                Intent it = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(it);
            } catch (Exception e) { toast("无法打开无障碍设置，请到系统设置手动开启"); }
        }, false);

        a11yBatteryStatus = new TextView(this);
        a11yBatteryStatus.setTextSize(12);
        a11yBatteryStatus.setPadding(0, dp(8), 0, dp(4));
        sysBox.addView(a11yBatteryStatus);
        refreshBatteryStatus();
        buttonIn(sysBox, "关闭电池优化（防熄屏断连）", v -> requestIgnoreBattery(), false);
        advSection.setVisibility(forceSaver() ? View.GONE : View.VISIBLE);

        // 心率广播：蓝牙手柄模式同样可用（首页也有入口，采集独立不随模式切换中断）。
        button("心率广播：" + BridgeService.hrStatusText(), v -> openHeartRate(Page.B), false);
        // 手柄断连后无法识别数据（小米常见问题）：重启整个 APP 并直达蓝牙中转页。
        button("手柄无法连接点此重连", v -> restartAppToB(), false);
        button("停止连接", v -> home(), false);
    }

    /** 重启整个 APP 并直接进入蓝牙中转页（清掉残留的手柄/服务状态，解决断连后无法识别数据）。 */
    private void restartAppToB() {
        saveMode("PAD");   // onCreate 读到 PAD 会自动 startBridge 并进 padStatusScreen
        stopBridge();
        try {
            android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(Context.ALARM_SERVICE);
            Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
            int flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT;
            if (android.os.Build.VERSION.SDK_INT >= 31) flags |= android.app.PendingIntent.FLAG_IMMUTABLE;
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(this, 1001, launch, flags);
            if (am != null) am.set(android.app.AlarmManager.RTC, System.currentTimeMillis() + 400, pi);
        } catch (Exception ignored) {}
        finish();
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    private TextView a11yBatteryStatus;

    /** 是否已加入电池优化白名单。 */
    private boolean batteryIgnored() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) { return false; }
    }

    private void refreshBatteryStatus() {
        if (a11yBatteryStatus == null) return;
        if (batteryIgnored()) {
            a11yBatteryStatus.setText("电池优化：已忽略\n自动熄屏也能保持连接。");
            a11yBatteryStatus.setTextColor(C_OK);
        } else {
            a11yBatteryStatus.setText("电池优化：开启中\n自动熄屏会断连！请点下方按钮关闭。");
            a11yBatteryStatus.setTextColor(C_BAD);
        }
    }

    private void requestIgnoreBattery() {
        try {
            Intent it = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            it.setData(Uri.parse("package:" + getPackageName()));
            startActivity(it);
        } catch (Exception e) { toast("无法打开电池优化设置，请到系统设置手动关闭本APP的电池优化"); }
    }

    /** 检测本 App 无障碍服务是否已开启，界面给予明确指引。 */
    private void refreshA11yStatus() {
        if (a11yStatus == null) return;
        boolean on = false;
        try {
            String flat = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            String self = getPackageName() + "/" + PadA11yService.class.getName();
            on = flat != null && (flat.contains(self) || flat.toLowerCase().contains(
                    (getPackageName() + "/" + PadA11yService.class.getSimpleName()).toLowerCase()));
        } catch (Exception ignored) {}
        if (on) {
            a11yStatus.setText("熄屏操作：已开启\n屏幕熄灭后仍可用手柄操作电视。");
            a11yStatus.setTextColor(C_OK);
        } else {
            a11yStatus.setText("熄屏操作：未开启\n需锁屏后继续用手柄？在无障碍列表开启「舞动TV 手柄熄屏透传」。");
            a11yStatus.setTextColor(C_BAD);
        }
    }

    /** 当前检测到的手柄（用于映射学习等）。 */
    private List<SensorHub.Pad> currentPads() {
        return new SensorHub(this, (s, pid, ts, gx, gy, gz, ax, ay, az) -> {}).listPads();
    }

    /** 渲染 + 同步绑定（进入页面/手动刷新时调用）。 */
    private void renderPads() { renderPads(true); }

    /** 仅重绘列表（周期刷新体感状态用，不重复发绑定帧）。 */
    private void renderPadsOnly() { renderPads(false); }

    /** 渲染手柄列表：每台手柄一个按钮，名称=备注 / 精简体感状态 / 玩家档案；点击进入手柄设置页。 */
    private void renderPads(boolean doSyncBind) {
        if (padListBox == null) return;
        padListBox.removeAllViews();
        List<SensorHub.Pad> list = currentPads();
        if (list.isEmpty()) {
            TextView t = new TextView(this);
            t.setText("未检测到已连接手柄。请在系统蓝牙中配对并连接手柄，返回后自动刷新。");
            t.setTextSize(13); t.setTextColor(C_MUTED);
            padListBox.addView(t);
            return;
        }
        for (SensorHub.Pad p : list) {
            PhonePrefs.rememberPad(this, p);
            final SensorHub.Pad fp = p;
            final String key = PhonePrefs.padKey(p);
            // 备注名：用户设过就用备注；没设则取设备名前 8 位 + ...
            String remarkRaw = PhonePrefs.padRemarkRaw(this, key);
            String name;
            if (!remarkRaw.isEmpty()) name = remarkRaw;
            else {
                String dev = PhonePrefs.padDeviceName(this, key);
                if (dev.isEmpty()) dev = p.name == null ? "手柄" : p.name;
                name = (dev.length() > 8 ? dev.substring(0, 8) : dev) + "...";
            }
            // 简短实时体感：该手柄角速度模长；无数据显示 -
            int hwPid = PhonePrefs.hwPid(this, p.id);
            String gyro = BridgeService.padGyroMagOf(hwPid);
            // 绑定玩家档案昵称：未选卡则不显示
            String bindId = PhonePrefs.padBind(this, key);
            String bindName = (bindId == null || bindId.isEmpty()) ? "" : PhonePrefs.cardName(this, bindId);

            StringBuilder sb = new StringBuilder();
            sb.append(name).append('[').append(gyro).append(']');
            if (!bindName.isEmpty()) sb.append(' ').append(bindName);
            boolean configured = PhonePrefs.hasAnyBinding(this, key);
            String tip = "未设置映射";
            if (!configured) sb.append("  ").append(tip);   // 跟在右侧同一行，不换行
            String txt = sb.toString();

            android.widget.Button b = buttonIn(padListBox, txt, v -> {
                noteInteraction();
                padDetailScreen(key);
            }, false);
            b.setSingleLine(true);   // 强制单行，不换行
            // 未映射提示高亮（醒目琥珀色）：找到"未设置映射"这段单独上色。
            if (!configured) {
                int at = txt.indexOf(tip);
                if (at >= 0) {
                    android.text.SpannableString ss = new android.text.SpannableString(txt);
                    ss.setSpan(new android.text.style.ForegroundColorSpan(0xFFFFCC80),
                            at, at + tip.length(), android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ss.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                            at, at + tip.length(), android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    b.setText(ss);
                }
            }

            // 已绑定按键的手柄才把绑定卡档案同步给电视（未绑定则设置不生效）。
            if (doSyncBind && configured) syncPadBindToTv(fp, key);
        }
    }

    /** 详情页实时体感刷新：每 400ms 更新该手柄三轴角速度。 */
    private TextView padDetailGyroView;
    private String padDetailGyroKey;
    private final Runnable padDetailGyroTick = new Runnable() {
        @Override public void run() {
            if (padDetailGyroView == null || padDetailGyroView.getParent() == null) return;
            int hp = hwPidForPadKey(padDetailGyroKey);
            String axes = BridgeService.padGyroAxesOf(hp);
            boolean alive = BridgeService.padGyroAlive(hp);
            padDetailGyroView.setText("三轴角速度  " + axes + "  rad/s"
                    + (alive ? "" : "\n（暂无数据，请晃动该手柄）"));
            ui.postDelayed(this, 400);
        }
    };

    /** 由手柄 key 找到当前在线手柄的稳定硬件 pid（体感缓存按 pid 存）。 */
    private int hwPidForPadKey(String key) {
        for (SensorHub.Pad p : currentPads())
            if (PhonePrefs.padKey(p).equals(key)) return PhonePrefs.hwPid(this, p.id);
        return -1;
    }

    /** 手柄设置页：实时体感 / 已绑卡 / 修改备注 / 绑定玩家档案 / 按键映射 / 返回。 */
    private void padDetailScreen(final String key) {
        page = Page.B;
        clear();
        navBar(Page.B);
        String remark = PhonePrefs.padRemark(this, key);
        title("手柄设置");
        subtitle(remark + " · " + PhonePrefs.shortKey(key));

        // 未设置映射的手柄：高亮醒目提醒必须设置映射后才能使用（用户要求）
        if (!PhonePrefs.hasAnyBinding(this, key)) {
            TextView warn = new TextView(this);
            warn.setText("注意：此手柄尚未设置按键映射，不能用于控制游戏！请先在下方「按键映射」中设置至少一组按键后再使用。");
            warn.setTextSize(14);
            warn.setTextColor(0xFFFFCC80);
            warn.setTypeface(null, android.graphics.Typeface.BOLD);
            warn.setBackgroundColor(0x33FF9800);
            warn.setPadding(dp(10), dp(10), dp(10), dp(10));
            root.addView(warn, new LinearLayout.LayoutParams(-1, -2));
        }

        // 实时体感数据（三轴角速度）+ 已绑定玩家档案名称
        section("实时体感");
        LinearLayout gyroBox = card();
        padDetailGyroView = new TextView(this);
        padDetailGyroView.setTextSize(14);
        padDetailGyroView.setTextColor(C_TEXT);
        padDetailGyroView.setText("三轴角速度  -  rad/s");
        gyroBox.addView(padDetailGyroView);
        padDetailGyroKey = key;
        ui.removeCallbacks(padDetailGyroTick);
        padDetailGyroTick.run();

        String bindId = PhonePrefs.padBind(this, key);
        String bindName = (bindId == null || bindId.isEmpty()) ? "未绑定" : PhonePrefs.cardName(this, bindId);
        TextView cardLine = new TextView(this);
        cardLine.setText("已绑定玩家档案：" + bindName);
        cardLine.setTextSize(13);
        cardLine.setTextColor(C_ACCENT2);
        cardLine.setPadding(0, dp(8), 0, dp(2));
        gyroBox.addView(cardLine);

        section("设置");
        LinearLayout box = card();
        buttonIn(box, "修改备注", v -> editPadRemark(key), false);
        buttonIn(box, "绑定玩家档案", v -> editPadBind(key), false);
        buttonIn(box, "按键映射", v -> openKeyMap(key), false);
        button("返回", v -> padStatusScreen(), false);
    }

    /** 把某台手柄的绑定卡档案同步给电视。 */
    private void syncPadBindToTv(SensorHub.Pad p, String key) {
        String cardId = PhonePrefs.padBind(this, key);
        PhonePrefs.Card card = null;
        JSONArray arr = PhonePrefs.loadCardsJson(this);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && cardId.equals(o.optString("id", ""))) { card = PhonePrefs.cardFrom(o); break; }
        }
        BridgeService.syncPadBind(key, p.id, cardId,
                card == null ? "" : card.name,
                card == null ? 0 : card.color,
                card == null ? "" : card.avatar);
    }

    /** 改手柄备注昵称。 */
    private void editPadRemark(final String key) {
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(
                this, android.R.style.Theme_Material_Light_Dialog_Alert);
        b.setTitle("手柄备注昵称");
        final EditText et = new EditText(b.getContext());
        et.setText(PhonePrefs.padRemark(this, key));
        et.setHint("如 客厅手柄 / P1");
        et.setSingleLine(true);
        et.setTextColor(0xff181629);
        et.setHintTextColor(0xff545166);
        android.widget.FrameLayout field = new android.widget.FrameLayout(b.getContext());
        field.setPadding(dp(24), dp(8), dp(24), 0);
        field.addView(et, new android.widget.FrameLayout.LayoutParams(-1, -2));
        b.setView(field);
        b.setNegativeButton("取消", null);
        b.setPositiveButton("保存", (d, w) -> {
            PhonePrefs.setPadRemark(this, key, et.getText().toString().trim());
            if (page == Page.B && padListBox != null && padListBox.getParent() != null) renderPads();
            else padDetailScreen(key);
        });
        b.show();
    }

    /** 给手柄绑定玩家档案。 */
    private void editPadBind(final String key) {
        JSONArray arr = PhonePrefs.loadCardsJson(this);
        final String[] ids = new String[arr.length() + 1];
        final String[] labels = new String[arr.length() + 1];
        String cur = PhonePrefs.padBind(this, key);
        ids[0] = ""; labels[0] = "不绑定（按接入顺序）";
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            ids[i + 1] = o.optString("id", "");
            labels[i + 1] = o.optString("name", "玩家档案");
        }
        final int[] checked = {0};
        for (int i = 0; i < ids.length; i++) if (ids[i].equals(cur)) checked[0] = i;
        new android.app.AlertDialog.Builder(this)
                .setTitle("给手柄绑定玩家档案")
                .setSingleChoiceItems(labels, checked[0], (d, w) -> checked[0] = w)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (d, w) -> {
                    String cardId = ids[checked[0]];
                    PhonePrefs.setPadBind(this, key, cardId);
                    if (page == Page.B && padListBox != null && padListBox.getParent() != null) renderPads();
                    else padDetailScreen(key);
                    // 绑定只发 bind 帧（下方 sendBind），不要再推整份卡库，避免默认库覆盖电视主库。
                }).show();
    }

    /** 打开按键映射页（7 个动作学习）。 */
    private void openKeyMap(final String key) {
        clear();
        LearnState.active = true;    // 进入映射页即开启学习态（按键用于绑定）
        navBar(Page.B);
        title("按键映射");
        subtitle(PhonePrefs.padRemark(this, key) + " · 点动作后按键，3 秒无操作自动返回");
        section("实时按键监视");
        LinearLayout watchBox = card();
        keyWatchText = new TextView(this);
        keyWatchText.setTextSize(13);
        keyWatchText.setTextColor(C_ACCENT2);
        keyWatchText.setText(LearnState.lastRaw);
        watchBox.addView(keyWatchText);
        TextView watchHint = new TextView(this);
        watchHint.setTextSize(11); watchHint.setTextColor(C_MUTED);
        watchHint.setText("按任意手柄键，这里会显示按键名与 keycode。若按键无反应，先确认手柄已被系统识别为游戏手柄。");
        watchBox.addView(watchHint);
        ui.removeCallbacks(keyWatchTick);
        ui.post(keyWatchTick);

        section("动作绑定");
        LinearLayout box = card();
        LearnState.targetKey = key;
        LearnState.action = -1;
        final Runnable[] redraw = {null};
        redraw[0] = () -> {
            box.removeAllViews();
            int[][] map = PhonePrefs.mapForMulti(this, key);
            android.view.View focusTarget = null;
            for (int i = 0; i < PhonePrefs.ACT_NAMES.length; i++) {
                final int idx = i;
                String bound = map[i].length > 0 ? keyName(map[i][0]) : "未设置";
                String txt = (LearnState.action == i ? "正在学习【" : "")
                        + PhonePrefs.ACT_NAMES[i] + (LearnState.action == i ? "】请按键…" : "：" + bound);
                Button b = buttonIn(box, txt, v -> {
                    LearnState.targetKey = key;
                    LearnState.action = idx;
                    LearnState.active = true;
                    LearnState.lastActionAt = System.currentTimeMillis();
                    redraw[0].run();
                }, LearnState.action == i);
                // ★焦点停在刚绑定/正在学习的动作，不跳顶部（绑定完成时 action 已被清零，用 lastBoundAction）
                int focusIdx = LearnState.action >= 0 ? LearnState.action : LearnState.lastBoundAction;
                if (focusIdx == i) focusTarget = b;
            }
            final android.view.View ft = focusTarget;
            if (ft != null) ui.post(() -> {
                try { ft.setFocusableInTouchMode(true); } catch (Throwable ignored) {}
                ft.requestFocusFromTouch();
            });
        };
        redraw[0].run();
        // 统一的清除按钮：清除当前正在学习/选中的动作绑定，没选中则清除全部。
        buttonIn(box, "清除按键绑定", v -> {
            int[][] m2 = PhonePrefs.mapForMulti(this, key);
            int target = LearnState.action >= 0 ? LearnState.action : -1;
            if (target >= 0) {
                m2[target] = new int[0];
                PhonePrefs.saveMapMulti(this, key, m2);
                toast("已清除「" + PhonePrefs.ACT_NAMES[target] + "」绑定");
            } else {
                PhonePrefs.clearMap(this, key);
                toast("已清除全部绑定");
            }
            LearnState.action = -1; LearnState.active = false;
            redraw[0].run();
        }, false);
        final Runnable[] finalRedraw = redraw;
        keyMapSeenRev = LearnState.revision;   // 进入页面时同步，避免旧 revision 误触发 toast
        ui.removeCallbacks(keyMapRevTick);
        keyMapRevTick = () -> {
            if (page != Page.B || keyWatchText == null || keyWatchText.getParent() == null) return;
            if (LearnState.revision != keyMapSeenRev) {
                keyMapSeenRev = LearnState.revision;
                finalRedraw[0].run();
                toast("已绑定 " + LearnState.lastRaw.replace("\n", " "));
            }
            // 学习态 3 秒无操作（进入学习/按键都刷新 lastActionAt）自动退出。
            if (LearnState.active && LearnState.lastActionAt > 0
                    && System.currentTimeMillis() - LearnState.lastActionAt > 3000) {
                LearnState.active = false;
                LearnState.action = -1;
                finalRedraw[0].run();
            }
            ui.postDelayed(keyMapRevTick, 200);
        };
        ui.post(keyMapRevTick);
        button("返回", v -> padDetailScreen(key), false);
    }

    private TextView keyWatchText;
    private int keyMapSeenRev = 0;
    private final Runnable keyWatchTick = new Runnable() {
        @Override public void run() {
            if (keyWatchText != null && keyWatchText.getParent() != null) {
                keyWatchText.setText(LearnState.lastRaw);
                ui.postDelayed(this, 200);
            }
        }
    };
    private Runnable keyMapRevTick = () -> {};

    private static String keyName(int kc) { return LearnState.keyName(kc); }

    /** 把键按当前手柄映射翻译成电视导航键。 */
    private int mappedKey(int kc, int deviceId) {
        String key = PhonePrefs.padKey(deviceId, 0, 0);
        return PhonePrefs.translate(PhonePrefs.mapForMulti(this, key), kc);
    }

    // ---------- 模式C：玩家档案管理（需先连接电视）----------
    private static final int[] CARD_COLORS = {
            0xFF4FC3F7, 0xFFFF6FB5, 0xFFFFA726, 0xFF38E07B,
            0xFFB388FF, 0xFFFF8A65, 0xFF26C6DA, 0xFFFFD54F
    };

    private void cardScreen() {
        page = Page.C;
        clear();
        navBar(Page.C);
        // 用户定稿(12-02 22:43)：进玩家档案页【强制校验】桥接连的是不是首页填的 IP。
        // 关键：不能只看 isConnected()——服务被系统重启后可能连着旧电视(192.0.2.1)，
        // 那时"已连接"为真但连错设备，点同步只会拉到旧电视那一张 isdd。
        // 只要当前连接目标 != 首页 IP，就无条件用首页 IP 重连（哪怕当前显示已连接）。
        String homeIp = BridgeService.homeIp(this);
        if (homeIp == null) homeIp = "";
        homeIp = homeIp.trim();
        String connectedIp = BridgeService.connectedIp();
        if (!homeIp.isEmpty() && !homeIp.equals(connectedIp)) {
            String mode = embeddedMode==null ? getSharedPreferences(PREF, MODE_PRIVATE).getString(KEY_MODE, "PHONE") : "LOCAL_DATA";
            if (mode == null || mode.isEmpty()) mode = "PHONE";
            startBridge(homeIp, mode);
        }
        // 用户定稿(12-02 20:49)：未连接游戏也能查看玩家档案与运动数据（只读），只是不显示同步/新增按钮。
        boolean connected = BridgeService.isConnectedToTv();
        title("玩家档案");
        subtitle(connected ? "点头像查看记录、换色、删除、绑定B站" : "未连接游戏 · 可查看运动数据");
        // 电视为主库：收到电视下发的卡库就重建本页显示最新卡库。
        BridgeService.setCardsFromTvCb(() -> {
            if (page == Page.C) ui.post(this::cardScreen);
        });
        // 桥连上电视后重建本页：自动连接完成后显示同步/新增按钮。
        BridgeService.setBridgeConnCb(() -> {
            if (page == Page.C) ui.post(this::cardScreen);
        });
        JSONArray arr = embeddedMode==null ? PhonePrefs.ensureDefaultCards(this) : PhonePrefs.loadCardsJson(this);
        section("玩家档案 · 共 " + arr.length() + " 张（左右拖动 · 点击查看更改）");
        // 用户定稿(12-02 21:26)：人物卡横向排一行、可左右拖动，点头像进详情查看/更改。
        // 触摸端用 HorizontalScrollView 无焦点问题；每行固定宽头像格，卡片多了横向滚动。
        final android.widget.HorizontalScrollView hsv = new android.widget.HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setFillViewport(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(4), dp(4), dp(4));
        hsv.addView(row, new android.widget.HorizontalScrollView.LayoutParams(-2, -2));
        for (int i = 0; i < arr.length(); i++) {
            final JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            row.addView(avatarCell(o), new LinearLayout.LayoutParams(dp(92), -2));
        }
        root.addView(hsv, new LinearLayout.LayoutParams(-1, -2));
        // 用户定稿(12-02 22:43)：「从电视下载玩家档案」按钮【始终显示】。
        // 之前未连接时按钮被隐藏，用户根本找不到下载入口；现在无论连没连都在，
        // 点击时若未连到首页 IP 先用首页 IP 连上，连上后 onConnected 自动拉取电视全量卡库。
        if(embeddedMode==null)button("同步玩家数据", v -> {
            String hip = getSharedPreferences(PREF, MODE_PRIVATE).getString(KEY_IP, "");
            if (hip == null || hip.trim().isEmpty()) {
                android.widget.Toast.makeText(this, "请先在首页填写控制端IP", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            hip = hip.trim();
            android.widget.Toast.makeText(this, "同步中", android.widget.Toast.LENGTH_SHORT).show();
            if (BridgeService.isConnectedToTv() && hip.equals(BridgeService.connectedIp())) {
                // 已连到首页 IP：直接请求下发。
                BridgeService.requestCards();
            } else {
                // 没连 / 连错设备：用首页 IP 重连，onConnected 里会自动 requestCards。
                String m = embeddedMode==null ? getSharedPreferences(PREF, MODE_PRIVATE).getString(KEY_MODE, "PHONE") : "LOCAL_DATA";
                if (m == null || m.isEmpty()) m = "PHONE";
                startBridge(hip, m);
            }
        }, false);
        if (connected) {
            button("新增玩家档案", v -> showNewCardDialog(), true);
        }
        // 运动记录汇总：聚合所有玩家档案的 history，显示格式与电视首页一致。
        // 记录只能随角色卡一起删除，不提供单独清除入口。
        workoutSummaryBlock();
        // 用户定稿(12-02 22:46)：玩家档案页最下方增加「返回」按键，回到进入本页前的页面。
        button("返回", v -> goPage(cardReturnPage), false);
    }

    /** 新增玩家档案：强制填昵称+身高+体重+年龄+性别，填全才能创建（不再默认0）。 */
    private void showNewCardDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        form.setPadding(pad, dp(8), pad, dp(8));
        final EditText nameEt = new EditText(this);
        nameEt.setHint("昵称（如 亮亮）");
        nameEt.setSingleLine(true);
        form.addView(nameEt);
        final EditText hEt = new EditText(this);
        hEt.setHint("身高 cm（如 170）");
        hEt.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        form.addView(hEt);
        final EditText wEt = new EditText(this);
        wEt.setHint("体重 kg（如 60）");
        wEt.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        form.addView(wEt);
        final EditText aEt = new EditText(this);
        aEt.setHint("年龄（如 30）");
        aEt.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        form.addView(aEt);
        final int[] gender = {0};
        final Button genderBtn = new Button(this);
        genderBtn.setText("性别：未设置（点选男/女）");
        genderBtn.setOnClickListener(v -> {
            gender[0] = (gender[0] + 1) % 3;
            genderBtn.setText("性别：" + (gender[0] == 1 ? "男" : gender[0] == 2 ? "女" : "未设置（点选男/女）"));
        });
        form.addView(genderBtn);
        TextView tip = new TextView(this);
        tip.setText("五项必填，资料完整才能创建玩家档案。");
        tip.setTextSize(12); tip.setTextColor(C_MUTED);
        tip.setPadding(0, dp(6), 0, 0);
        form.addView(tip);
        new android.app.AlertDialog.Builder(this)
                .setTitle("新增玩家档案")
                .setView(form)
                .setPositiveButton("创建", (d, which) -> {
                    String name = nameEt.getText().toString().trim();
                    String hs = hEt.getText().toString().trim(), ws = wEt.getText().toString().trim();
                    String as = aEt.getText().toString().trim();
                    if (name.isEmpty() || hs.isEmpty() || ws.isEmpty() || as.isEmpty() || gender[0] == 0) {
                        android.widget.Toast.makeText(this, "请把昵称/身高/体重/年龄/性别填全", android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    int hgt, wt, age;
                    try {
                        hgt = Integer.parseInt(hs); wt = Math.round(Float.parseFloat(ws)); age = Integer.parseInt(as);
                    } catch (NumberFormatException e) {
                        android.widget.Toast.makeText(this, "身高/体重/年龄请填数字", android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (hgt < 80 || hgt > 230 || wt < 20 || wt > 200 || age < 3 || age > 120) {
                        android.widget.Toast.makeText(this, "数值超出合理范围（身高80~230 体重20~200 年龄3~120）", android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    JSONArray a = PhonePrefs.loadCardsJson(this);
                    JSONObject o = new JSONObject();
                    try {
                        o.put("id", PhonePrefs.newCardId());
                        o.put("name", name);
                        o.put("color", CARD_COLORS[a.length() % CARD_COLORS.length]);
                        o.put("avatar", "");
                        o.put("biliUid", "");
                        o.put("weightKg", wt);
                        o.put("heightCm", hgt);
                        o.put("age", age);
                        o.put("gender", gender[0]);
                        o.put("history", new JSONArray());
                    } catch (Exception ignored) {}
                    a.put(o);
                    PhonePrefs.saveCardsJson(this, a);
                    syncCardsToTv();
                    cardScreen();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 手机玩家档案界面的运动记录汇总：今日/昨日/本周/本月/累计五档统计 + 实时心率 + 最近10条，口径同电视首页。 */
    private void workoutSummaryBlock() {
        class Rec { long ts; long dur; int kcal; String name; String line; }
        JSONArray cards = PhonePrefs.loadCardsJson(this);
        java.util.ArrayList<Rec> recs = new java.util.ArrayList<>();
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault());
        for (int i = 0; i < cards.length(); i++) {
            JSONObject card = cards.optJSONObject(i);
            if (card == null) continue;
            String name = card.optString("name", "");
            JSONArray hist = card.optJSONArray("history");
            if (hist == null) continue;
            for (int j = 0; j < hist.length(); j++) {
                try {
                    JSONArray row = hist.getJSONArray(j);
                    Rec r = new Rec();
                    r.ts = row.optLong(8, 0); // 旧格式无 ts，不计入今日/7天，但仍进累计/列表
                    r.dur = row.optLong(3, 0);
                    r.kcal = row.optInt(4, 0);
                    r.name = name;
                    r.line = cardHistoryLine(row, sdf);
                    recs.add(r);
                } catch (Exception ignored) {}
            }
        }
        java.util.Collections.sort(recs, (a, b) -> Long.compare(b.ts, a.ts)); // 新→旧

        // ★五档统计口径与电视首页 workoutStatsHome 完全一致：今日/昨日/本周(周一~周日)/本月/累计
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0);
        cal.set(java.util.Calendar.SECOND, 0); cal.set(java.util.Calendar.MILLISECOND, 0);
        cal.setFirstDayOfWeek(java.util.Calendar.MONDAY);
        long dayStart = cal.getTimeInMillis();
        long yesterdayStart = dayStart - 24L * 3600 * 1000;
        int dow = cal.get(java.util.Calendar.DAY_OF_WEEK);
        int back = (dow == java.util.Calendar.SUNDAY) ? 6 : (dow - java.util.Calendar.MONDAY);
        long weekStart = dayStart - back * 24L * 3600 * 1000;
        java.util.Calendar mc = java.util.Calendar.getInstance();
        mc.set(java.util.Calendar.DAY_OF_MONTH, 1);
        mc.set(java.util.Calendar.HOUR_OF_DAY, 0); mc.set(java.util.Calendar.MINUTE, 0);
        mc.set(java.util.Calendar.SECOND, 0); mc.set(java.util.Calendar.MILLISECOND, 0);
        long monthStart = mc.getTimeInMillis();
        // 每组 {局数, 毫秒, 千卡}：今日0-2 昨日3-5 本周6-8 本月9-11 累计12-14
        long[] d = new long[15];
        for (Rec r : recs) {
            d[12]++; d[13] += r.dur; d[14] += r.kcal;                                  // 累计
            if (r.ts >= dayStart) { d[0]++; d[1] += r.dur; d[2] += r.kcal; }            // 今日
            if (r.ts >= yesterdayStart && r.ts < dayStart) { d[3]++; d[4] += r.dur; d[5] += r.kcal; } // 昨日
            if (r.ts >= weekStart) { d[6]++; d[7] += r.dur; d[8] += r.kcal; }           // 本周
            if (r.ts >= monthStart) { d[9]++; d[10] += r.dur; d[11] += r.kcal; }        // 本月
        }
        section("运动记录（共 " + recs.size() + " 条）");
        LinearLayout box = card();
        TextView stat = new TextView(this);
        stat.setText("今日：" + d[0] + " 次 · " + workoutDurationText(d[1]) + " · " + d[2] + " 千卡\n"
                + "昨日：" + d[3] + " 次 · " + workoutDurationText(d[4]) + " · " + d[5] + " 千卡\n"
                + "本周：" + d[6] + " 次 · " + workoutDurationText(d[7]) + " · " + d[8] + " 千卡\n"
                + "本月：" + d[9] + " 次 · " + workoutDurationText(d[10]) + " · " + d[11] + " 千卡\n"
                + "累计：" + d[12] + " 次 · " + workoutDurationText(d[13]) + " · " + d[14] + " 千卡");
        stat.setTextSize(13); stat.setTextColor(C_TEXT);
        box.addView(stat);
        TextView hr = new TextView(this);
        hr.setText("实时心率：" + (BridgeService.currentHrBpm() > 0
                ? BridgeService.currentHrBpm() + " bpm（心率广播）" : "未连接"));
        hr.setTextSize(13); hr.setTextColor(C_ACCENT2);
        box.addView(hr);
        for (int i = 0; i < Math.min(10, recs.size()); i++) {
            Rec r = recs.get(i);
            TextView t = new TextView(this);
            t.setText((r.name.isEmpty() ? "" : r.name + "  ") + r.line);
            t.setTextSize(11); t.setTextColor(C_MUTED);
            t.setPadding(0, dp(3), 0, dp(3));
            box.addView(t);
        }
        button("运动日历", v -> workoutCalendarScreen());
    }

    /** 手机端运动日历：按月排布，有记录的日期高亮可点，点进看当日心率/卡路里曲线（数据来自玩家档案 history 累计）。 */
    private java.util.Calendar workoutCalMonth = null;
    private void workoutCalendarScreen() {
        clear();
        navBar(Page.C);
        title("运动日历");
        if (workoutCalMonth == null) workoutCalMonth = java.util.Calendar.getInstance();

        // 聚合所有卡的 history，按 ymd 分组（手机累计全部历史）。
        final java.util.LinkedHashMap<String, java.util.ArrayList<JSONArray>> dayMap = new java.util.LinkedHashMap<>();
        java.text.SimpleDateFormat ymdSdf = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault());
        JSONArray cards = PhonePrefs.loadCardsJson(this);
        for (int i = 0; i < cards.length(); i++) {
            JSONObject card = cards.optJSONObject(i);
            if (card == null) continue;
            JSONArray hist = card.optJSONArray("history");
            if (hist == null) continue;
            for (int j = 0; j < hist.length(); j++) {
                try {
                    JSONArray row = hist.getJSONArray(j);
                    long ts = row.optLong(8, 0);
                    if (ts <= 0) continue;
                    String ymd = ymdSdf.format(new java.util.Date(ts));
                    if (!dayMap.containsKey(ymd)) dayMap.put(ymd, new java.util.ArrayList<>());
                    dayMap.get(ymd).add(row);
                } catch (Exception ignored) {}
            }
        }

        java.text.SimpleDateFormat ymSdf = new java.text.SimpleDateFormat("yyyy 年 MM 月", java.util.Locale.getDefault());
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        Button prev = new Button(this);
        prev.setText("‹ 上月"); prev.setTextSize(14); prev.setAllCaps(false); prev.setTextColor(C_TEXT);
        prev.setOnClickListener(v -> { workoutCalMonth.add(java.util.Calendar.MONTH, -1); workoutCalendarScreen(); });
        Button next = new Button(this);
        next.setText("下月 ›"); next.setTextSize(14); next.setAllCaps(false); next.setTextColor(C_TEXT);
        next.setOnClickListener(v -> { workoutCalMonth.add(java.util.Calendar.MONTH, 1); workoutCalendarScreen(); });
        TextView ym = new TextView(this);
        ym.setText(ymSdf.format(workoutCalMonth.getTime()));
        ym.setTextSize(16); ym.setTextColor(C_TEXT); ym.setGravity(Gravity.CENTER);
        bar.addView(prev, new LinearLayout.LayoutParams(dp(90), -1));
        bar.addView(ym, new LinearLayout.LayoutParams(0, -1, 1f));
        bar.addView(next, new LinearLayout.LayoutParams(dp(90), -1));
        root.addView(bar);

        String[] weeks = {"日", "一", "二", "三", "四", "五", "六"};
        LinearLayout weekRow = new LinearLayout(this);
        weekRow.setOrientation(LinearLayout.HORIZONTAL);
        for (String wk : weeks) {
            TextView t = new TextView(this); t.setText(wk); t.setTextSize(13);
            t.setTextColor(C_MUTED); t.setGravity(Gravity.CENTER);
            weekRow.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        root.addView(weekRow);

        final java.util.Calendar cal = (java.util.Calendar) workoutCalMonth.clone();
        cal.set(java.util.Calendar.DAY_OF_MONTH, 1);
        int firstDow = cal.get(java.util.Calendar.DAY_OF_WEEK) - 1;
        int daysInMonth = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH);
        final String[] cells = new String[42];
        for (int i = 0; i < 42; i++) {
            int d = i - firstDow + 1;
            cells[i] = (d >= 1 && d <= daysInMonth) ? String.valueOf(d) : "";
        }
        GridView grid = new GridView(this);
        grid.setNumColumns(7);
        grid.setVerticalSpacing(dp(4)); grid.setHorizontalSpacing(dp(4));
        grid.setGravity(Gravity.CENTER);
        grid.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return cells.length; }
            @Override public Object getItem(int p) { return cells[p]; }
            @Override public long getItemId(int p) { return p; }
            @Override public View getView(int p, View conv, ViewGroup parent) {
                TextView t = conv instanceof TextView ? (TextView) conv : new TextView(MainActivity.this);
                t.setGravity(Gravity.CENTER); t.setTextSize(15);
                t.setPadding(0, dp(10), 0, dp(10));
                String day = cells[p];
                String key = "";
                try {
                    int d = Integer.parseInt(day);
                    java.util.Calendar c2 = (java.util.Calendar) cal.clone();
                    c2.set(java.util.Calendar.DAY_OF_MONTH, d);
                    key = ymdSdf.format(c2.getTime());
                } catch (Exception ignored) {}
                t.setText(day);
                if (day.isEmpty()) { t.setTextColor(C_MUTED); }
                else if (dayMap.containsKey(key)) {
                    t.setTextColor(0xFFFFFFFF); t.setBackgroundColor(C_ACCENT2); // 有记录高亮
                    t.setTypeface(null, android.graphics.Typeface.BOLD);
                } else { t.setTextColor(C_TEXT); t.setBackgroundColor(0xFF2E2E42); }
                return t;
            }
        });
        grid.setOnItemClickListener((parent, v, p, id) -> {
            try {
                int d = Integer.parseInt(cells[p]);
                java.util.Calendar c2 = (java.util.Calendar) cal.clone();
                c2.set(java.util.Calendar.DAY_OF_MONTH, d);
                String key = ymdSdf.format(c2.getTime());
                if (dayMap.containsKey(key)) workoutCalendarDayScreen(key, dayMap.get(key));
                else Toast.makeText(this, "当日无运动记录", Toast.LENGTH_SHORT).show();
            } catch (Exception ignored) {}
        });
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1f));
        button("返回运动记录", v -> cardScreen());
    }

    /** 手机端某日详情：每首歌一个点（心率 + 单局千卡），无心率只显示千卡曲线。 */
    private void workoutCalendarDayScreen(String ymd, java.util.ArrayList<JSONArray> recs) {
        clear();
        navBar(Page.C);
        title(ymd + " 运动详情");
        // 每首歌一个点：横轴=歌曲序号(1,2,3...)，千卡=该首单局消耗(不累计)，心率=该首 avgHr（索引4=kcal,5=avgHr）
        java.util.ArrayList<JSONArray> sorted = new java.util.ArrayList<>(recs);
        java.util.Collections.sort(sorted, (a, b) -> Long.compare(a.optLong(8, 0), b.optLong(8, 0)));
        java.util.ArrayList<float[]> hrList = new java.util.ArrayList<>(), kcalList = new java.util.ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            JSONArray row = sorted.get(i);
            int idx = i + 1;                                   // 歌曲序号
            kcalList.add(new float[]{idx, row.optInt(4, 0)});  // 单局千卡，不累计
            int avg = row.optInt(5, 0);
            if (avg > 0) hrList.add(new float[]{idx, avg});    // 该首歌心率
        }
        float[][] hr = hrList.toArray(new float[hrList.size()][]);
        float[][] kcal = kcalList.toArray(new float[kcalList.size()][]);

        TrendChartView chart = new TrendChartView(this, hr, kcal, C_TEXT, C_MUTED, C_ACCENT2);
        root.addView(chart, new LinearLayout.LayoutParams(-1, dp(200)));

        int totalKcal = 0;
        for (JSONArray row : sorted) totalKcal += row.optInt(4, 0);
        TextView sum = new TextView(this);
        sum.setText("共 " + recs.size() + " 次 · " + totalKcal + " 千卡");
        sum.setTextSize(13); sum.setTextColor(C_MUTED);
        root.addView(sum);
        java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault());
        for (JSONArray row : sorted) {
            try {
                TextView t = new TextView(this);
                t.setText(cardHistoryLine(row, sdf));
                t.setTextSize(11); t.setTextColor(C_MUTED);
                t.setPadding(0, dp(2), 0, dp(2));
                root.addView(t);
            } catch (Exception ignored) {}
        }
        button("返回日历", v -> workoutCalendarScreen());
    }

    /** 每首歌曲线自绘：心率（红）+ 每首单局千卡（强调色）双 Y 轴、横轴为歌曲序号；无心率只画千卡。 */
    private static final class TrendChartView extends View {
        private final float[][] hr, kcal;
        private final int textColor, mutedColor, accentColor;
        private final int lineHr = 0xfff0524a, gridColor;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        TrendChartView(android.content.Context c, float[][] hr, float[][] kcal, int textColor, int mutedColor, int accentColor) {
            super(c);
            this.hr = hr; this.kcal = kcal;
            this.textColor = textColor; this.mutedColor = mutedColor; this.accentColor = accentColor;
            this.gridColor = (mutedColor & 0x00ffffff) | 0x33000000;
        }
        private static int dpx(android.content.Context c, int v) {
            return (int) (v * c.getResources().getDisplayMetrics().density);
        }
        private static void line(Canvas c, Paint p, float x1, float y1, float x2, float y2, int color, float width) {
            p.setColor(color); p.setStrokeWidth(width); p.setStyle(Paint.Style.STROKE);
            c.drawLine(x1, y1, x2, y2, p);
        }
        private static void series(Canvas c, Paint p, float[][] pts, long tMin, long tMax, float vMax,
                                   float left, float top, float right, float bottom, int color) {
            if (pts == null || pts.length == 0) return;
            float span = Math.max(1L, tMax - tMin);
            p.setStyle(Paint.Style.FILL); p.setColor(color);
            float px = 0, py = 0;
            for (int i = 0; i < pts.length; i++) {
                float x = left + (float) ((pts[i][0] - tMin) / (double) span) * (right - left);
                float y = bottom - Math.min(1f, pts[i][1] / vMax) * (bottom - top);
                if (i > 0) line(c, p, px, py, x, y, color, 3f);
                c.drawCircle(x, y, 4f, p);
                px = x; py = y;
            }
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            int w = getWidth(), h = getHeight();
            float left = dpx(getContext(), 40), right = w - dpx(getContext(), 10);
            float top = dpx(getContext(), 30), bottom = h - dpx(getContext(), 24);
            p.setAntiAlias(true); p.setStyle(Paint.Style.FILL);
            p.setTextSize(dpx(getContext(), 12)); p.setColor(textColor); p.setTextAlign(Paint.Align.LEFT);
            c.drawText("每首歌曲线", dpx(getContext(), 4), dpx(getContext(), 17), p);
            boolean hasHr = hr != null && hr.length > 0;
            float lx = right - dpx(getContext(), hasHr ? 138 : 70);
            if (hasHr) {
                line(c, p, lx, dpx(getContext(), 13), lx + dpx(getContext(), 15), dpx(getContext(), 13), lineHr, 3f);
                p.setColor(textColor); c.drawText("心率", lx + dpx(getContext(), 19), dpx(getContext(), 17), p);
                lx += dpx(getContext(), 70);
            }
            line(c, p, lx, dpx(getContext(), 13), lx + dpx(getContext(), 15), dpx(getContext(), 13), accentColor, 3f);
            p.setColor(textColor); c.drawText("千卡", lx + dpx(getContext(), 19), dpx(getContext(), 17), p);
            if (!hasHr && (kcal == null || kcal.length == 0)) {
                p.setColor(mutedColor); p.setTextAlign(Paint.Align.CENTER);
                c.drawText("当日暂无运动数据", w / 2f, (top + bottom) / 2f, p);
                return;
            }
            long tMin = Long.MAX_VALUE, tMax = Long.MIN_VALUE;
            float hrMax = 0, kcalMax = 0;
            if (hr != null) for (float[] pt : hr) { tMin = Math.min(tMin, (long) pt[0]); tMax = Math.max(tMax, (long) pt[0]); hrMax = Math.max(hrMax, pt[1]); }
            if (kcal != null) for (float[] pt : kcal) { tMin = Math.min(tMin, (long) pt[0]); tMax = Math.max(tMax, (long) pt[0]); kcalMax = Math.max(kcalMax, pt[1]); }
            if (tMin > tMax) { tMin = 1; tMax = 2; }
            if (tMax - tMin < 1) { tMin = Math.max(1, tMin - 1); tMax = tMax + 1; }
            hrMax = Math.max(100f, hrMax * 1.15f);
            kcalMax = Math.max(50f, kcalMax * 1.15f);
            for (int i = 0; i <= 3; i++) line(c, p, left, top + (bottom - top) * i / 3f, right, top + (bottom - top) * i / 3f, gridColor, 1f);
            p.setTextSize(dpx(getContext(), 10));
            if (hasHr) {
                p.setTextAlign(Paint.Align.RIGHT); p.setColor(lineHr);
                c.drawText(String.valueOf(Math.round(hrMax)), left - dpx(getContext(), 3), top + dpx(getContext(), 4), p);
                c.drawText("0", left - dpx(getContext(), 3), bottom, p);
            }
            p.setTextAlign(Paint.Align.LEFT); p.setColor(accentColor);
            c.drawText(String.valueOf(Math.round(kcalMax)), right + dpx(getContext(), 3), top + dpx(getContext(), 4), p);
            p.setColor(mutedColor); p.setTextAlign(Paint.Align.LEFT);
            c.drawText("第" + tMin + "首", left, h - dpx(getContext(), 6), p);
            p.setTextAlign(Paint.Align.RIGHT);
            c.drawText("第" + tMax + "首", right, h - dpx(getContext(), 6), p);
            series(c, p, kcal, tMin, tMax, kcalMax, left, top, right, bottom, accentColor);
            series(c, p, hr, tMin, tMax, hrMax, left, top, right, bottom, lineHr);
        }
    }

    /** 单个头像格：圆形头像（无则用色球+首字）+ 下方昵称，点开进详情。 */
    private View avatarCell(final JSONObject o) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(dp(2), dp(8), dp(2), dp(8));
        int color = o.optInt("color", CARD_COLORS[0]);
        String name = o.optString("name", "玩家档案");
        Bitmap bmp = BiliSync.decodeAvatar(o.optString("avatar", ""));
        int size = dp(62);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        ImageView av = new ImageView(this);
        av.setScaleType(ImageView.ScaleType.FIT_CENTER);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        gd.setColor(color);
        gd.setStroke(dp(2), 0x66FFFFFF);
        if (bmp != null) av.setImageBitmap(bmp);
        else av.setImageDrawable(gd);
        wrap.addView(av, new FrameLayout.LayoutParams(size, size));
        // 无头像时首字盖在色球中央
        if (bmp == null) {
            TextView initial = new TextView(this);
            initial.setText(name.isEmpty() ? "?" : name.substring(0, 1));
            initial.setTextColor(0xFFFFFFFF); initial.setTextSize(20);
            initial.setGravity(Gravity.CENTER);
            initial.setTypeface(null, android.graphics.Typeface.BOLD);
            wrap.addView(initial, new FrameLayout.LayoutParams(size, size));
        }
        cell.addView(wrap);
        TextView nm = new TextView(this);
        nm.setText(name.length() > 6 ? name.substring(0, 6) : name);
        nm.setTextSize(11); nm.setTextColor(name.length() > 6 ? C_TEXT : color);
        nm.setGravity(Gravity.CENTER);
        nm.setSingleLine(true);
        nm.setPadding(0, dp(3), 0, 0);
        cell.addView(nm, new LinearLayout.LayoutParams(-1, -2));
        // ★卡面直接显示身体参数摘要：身高cm / 体重kg / 年龄岁 / 性别；任一项未填(0)则显示"资料不全"提醒。
        TextView meta = new TextView(this);
        int w = o.optInt("weightKg", 0), hgt = o.optInt("heightCm", 0);
        int age = o.optInt("age", 0), gender = o.optInt("gender", 0);
        boolean complete = w > 0 && hgt > 0 && age > 0 && gender > 0;
        String metaText = complete
                ? (hgt + "cm · " + w + "kg · " + age + "岁 · " + (gender == 1 ? "男" : "女"))
                : "资料不全，点此补全";
        meta.setText(metaText);
        meta.setTextSize(9);
        meta.setTextColor(complete ? C_MUTED : 0xFFFF9800);
        meta.setGravity(Gravity.CENTER);
        meta.setSingleLine(true);
        meta.setPadding(0, dp(1), 0, 0);
        cell.addView(meta, new LinearLayout.LayoutParams(-1, -2));
        cell.setOnClickListener(v -> { noteInteraction(); cardDetail(o.optString("id", "")); });
        return cell;
    }

    /** 玩家档案详情：大头像 + B站绑定 + 改昵称 + 选色 + 最近10条记录 + 删除。按 cardId 定位，避免索引漂移。 */
    private void cardDetail(final String cardId) {
        final JSONArray arr = PhonePrefs.loadCardsJson(this);
        final JSONObject o = findCard(arr, cardId);
        if (o == null) { cardScreen(); return; }
        // 未连接游戏=只读：只展示资料+运动记录，不显示任何编辑/删除/同步入口。
        if (!BridgeService.isConnectedToTv()) { cardDetailReadOnly(o); return; }
        page = Page.C;
        clear();
        navBar(Page.C);
        title(o.optString("name", "玩家档案"));
        int color = o.optInt("color", CARD_COLORS[0]);
        Bitmap bmp = BiliSync.decodeAvatar(o.optString("avatar", ""));
        ImageView bigAv = new ImageView(this);
        bigAv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int bigSize = dp(96);
        FrameLayout avWrap = new FrameLayout(this);
        avWrap.setLayoutParams(new LinearLayout.LayoutParams(-1, bigSize));
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        gd.setColor(color); gd.setStroke(dp(2), 0x88FFFFFF);
        if (bmp != null) bigAv.setImageBitmap(bmp); else bigAv.setImageDrawable(gd);
        avWrap.addView(bigAv, new FrameLayout.LayoutParams(bigSize, bigSize, Gravity.CENTER));
        if (bmp == null) {
            String nm0 = o.optString("name", "");
            TextView ini = new TextView(this);
            ini.setText(nm0.isEmpty() ? "?" : nm0.substring(0, 1));
            ini.setTextColor(0xFFFFFFFF); ini.setTextSize(30);
            ini.setGravity(Gravity.CENTER); ini.setTypeface(null, android.graphics.Typeface.BOLD);
            avWrap.addView(ini, new FrameLayout.LayoutParams(bigSize, bigSize, Gravity.CENTER));
        }
        root.addView(avWrap);

        String uid = o.optString("biliUid", "");
        subtitle(uid.isEmpty() ? "未绑定B站 · UID—" : "B站UID " + uid);

        // ---- 基本信息：昵称 ----
        // ★定稿(12-06)：绑定B站UID的玩家，昵称必须用B站同步来的、不可自己改（解除绑定后才能改）。
        // 无UID（无头像）的玩家才允许自己改昵称。
        final boolean biliBound = !uid.isEmpty() && uid.matches("\\d+");
        section(biliBound ? "昵称（来自B站，不可修改）" : "昵称");
        LinearLayout nameBox = card();
        final EditText et = new EditText(this);
        et.setText(o.optString("name", "")); et.setTextColor(C_TEXT); et.setHint("玩家昵称");
        et.setEnabled(!biliBound);
        nameBox.addView(et);
        buttonIn(nameBox, biliBound ? "昵称来自B站" : "保存昵称", v -> {
            if (biliBound) { toast("已绑定B站，昵称请用B站同步；先解除绑定才能修改"); return; }
            String s = et.getText().toString().trim();
            if (s.isEmpty()) { toast("昵称不能为空"); return; }
            try { o.put("name", s); } catch (Exception ignored) {}
            PhonePrefs.saveCardsJson(this, arr); syncCardsToTv(); cardDetail(cardId);
        }, false);

        // ---- 运动参数：身高/体重/年龄/性别绑到玩家档案，卡路里按各卡体重分别估算 ----
        section("运动参数（用于卡路里测算）");
        LinearLayout sportBox = card();
        final EditText wEt = sportField(sportBox, "体重 kg（如 60）", o.optInt("weightKg", 0));
        final EditText hEt = sportField(sportBox, "身高 cm（如 170）", o.optInt("heightCm", 0));
        final EditText aEt = sportField(sportBox, "年龄（如 30）", o.optInt("age", 0));
        final int[] genderPick = {o.optInt("gender", 0)};
        final Button[] genderBtnRef = new Button[1];
        genderBtnRef[0] = buttonIn(sportBox, "性别：" + (genderPick[0] == 1 ? "男" : genderPick[0] == 2 ? "女" : "未设置"), v -> {
            genderPick[0] = (genderPick[0] + 1) % 3;
            genderBtnRef[0].setText("性别：" + (genderPick[0] == 1 ? "男" : genderPick[0] == 2 ? "女" : "未设置"));
        }, false);
        buttonIn(sportBox, "保存运动参数", v -> {
            try {
                String ws = wEt.getText().toString().trim();
                String hs = hEt.getText().toString().trim();
                String as = aEt.getText().toString().trim();
                o.put("weightKg", ws.isEmpty() ? 0 : Math.max(20, Math.min(200, Integer.parseInt(ws))));
                o.put("heightCm", hs.isEmpty() ? 0 : Math.max(80, Math.min(230, Integer.parseInt(hs))));
                o.put("age", as.isEmpty() ? 0 : Math.max(3, Math.min(120, Integer.parseInt(as))));
                o.put("gender", genderPick[0]);
                PhonePrefs.saveCardsJson(this, arr); syncCardsToTv(); cardDetail(cardId);
                toast("运动参数已保存到玩家档案并同步控制端");
            } catch (Exception ex) { toast("请输入数字"); }
        }, false);
        TextView sportTip = new TextView(this);
        sportTip.setText("每局按各自卡片的体重估算消耗；未填体重按 60kg 估算。参数仅在此处(手机)编辑，保存后自动同步控制端。");
        sportTip.setTextSize(12); sportTip.setTextColor(C_MUTED);
        sportBox.addView(sportTip);
        // card() 内部已 root.addView(box)，此处绝不能再 addView，否则二次挂父节点闪退。

        // ---- B站绑定 ----
        section("B站绑定（同步昵称+头像）");
        LinearLayout biliBox = card();
        final EditText uidEt = new EditText(this);
        uidEt.setText(uid); uidEt.setTextColor(C_TEXT);
        uidEt.setHint("输入B站数字UID"); uidEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        biliBox.addView(uidEt);
        buttonIn(biliBox, "从B站同步昵称和头像", v -> {
            final String input = uidEt.getText().toString().trim();
            if (!input.matches("\\d+")) { toast("请输入数字UID"); return; }
            toast("正在同步B站信息…");
            new Thread(() -> {
                try {
                    BiliSync.Card c = BiliSync.fetch(input);
                    String dataUri = null;
                    try { dataUri = BiliSync.faceToDataUri(c.face, 160); } catch (Exception ignored) {}
                    final String name = c.name, fUid = c.uid, avatar = dataUri;
                    ui.post(() -> {
                        JSONArray a2 = PhonePrefs.loadCardsJson(this);
                        JSONObject o2 = findCard(a2, cardId);
                        if (o2 != null) {
                            try {
                                o2.put("name", name); o2.put("biliUid", fUid);
                                if (avatar != null) o2.put("avatar", avatar);
                            } catch (Exception ignored) {}
                            PhonePrefs.saveCardsJson(this, a2); syncCardsToTv(); cardDetail(cardId);
                            toast("B站信息已同步" + (avatar == null ? "（头像下载失败）" : ""));
                        }
                    });
                } catch (Exception ex) {
                    ui.post(() -> toast("同步失败：" + ex.getMessage()));
                }
            }, "bili-sync").start();
        }, true);
        if (!uid.isEmpty()) buttonIn(biliBox, "解除B站绑定", v -> {
            try { o.put("biliUid", ""); } catch (Exception ignored) {}
            PhonePrefs.saveCardsJson(this, arr); syncCardsToTv(); cardDetail(cardId);
        }, false);

        // ---- 选择卡片颜色：实时胶囊预览 + 点击色盘自选（预设色已移入调色盘）----
        section("卡片颜色");
        final String cardName = o.optString("name", "玩家档案");
        final LinearLayout colorBox = card();
        colorBox.setGravity(Gravity.CENTER);
        // 实时预览：昵称居中、白色描边的胶囊卡（游戏贴玩家档案样式）
        final ImageView preview = new ImageView(this);
        preview.setImageBitmap(capsuleBitmap(cardName, color, dp(200), dp(64)));
        preview.setAdjustViewBounds(true);
        colorBox.addView(preview, new LinearLayout.LayoutParams(-2, dp(64)));
        // 点击色盘自选（预设色块已并入调色盘，页面不再单列一排）
        buttonIn(colorBox, "打开调色盘选色", v -> openColorPicker(cardName, color, new int[]{color}, picked -> {
            preview.setImageBitmap(capsuleBitmap(cardName, picked, dp(200), dp(64)));
            try { o.put("color", picked); } catch (Exception ignored) {}
            PhonePrefs.saveCardsJson(this, arr); syncCardsToTv();
        }), true);

        // ---- 运动记录（与电视首页同格式，只能随卡删除，不单独清除）----
        JSONArray hist = o.optJSONArray("history");
        section("运动记录（最近 " + (hist == null ? 0 : Math.min(hist.length(), 10)) + " 条）");
        LinearLayout histBox = card();
        if (hist != null && hist.length() > 0) {
            int show = Math.min(hist.length(), 10);
            java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault());
            for (int i = 0; i < show; i++) {
                try {
                    JSONArray row = hist.getJSONArray(i);
                    TextView t = new TextView(this);
                    t.setText(cardHistoryLine(row, sdf));
                    t.setTextSize(12); t.setTextColor(i == 0 ? C_ACCENT2 : C_TEXT);
                    t.setPadding(0, dp(4), 0, dp(4));
                    histBox.addView(t);
                } catch (Exception ignored) {}
            }
        } else {
            TextView t = new TextView(this);
            t.setText("暂无运动记录"); t.setTextSize(13); t.setTextColor(C_MUTED);
            histBox.addView(t);
        }

        // ---- 删除资料（运动记录随卡一起删除，输入昵称二次确认）----
        // 用户定稿(12-02 22:08)：两个删除入口——仅本地 / 本地与远程；即使只有一张卡也显示。
        //  仅本地：从手机移除并记墓碑防同步复活，电视端保留该档案。
        //  本地与远程：额外发 carddel 让电视端一并删除。
        final String delName = o.optString("name", "此玩家档案");
        if(embeddedMode==null)button("删除本地（保留控制端档案）", v ->
                confirmDeleteCard(cardId, delName, false), false);
        button(embeddedMode==null?"删除本地与控制端档案":"删除玩家档案", v ->
                confirmDeleteCard(cardId, delName, true), false);
        // 用户定稿(12-02 21:47)：返回按钮放到底部。
        button("返回玩家档案", v -> cardScreen(), false);
    }

    /** 删除玩家档案的输入昵称二次确认：昵称完全一致才真正删除，防止误触。 */
    private void confirmDeleteCard(String cardId, String delName, boolean alsoRemote) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setSingleLine(true);
        et.setHint("请输入昵称：" + delName);
        et.setTextSize(16);
        // ★12-09：系统弹窗为浅色白底，文字跟随系统默认色（深色）；不能用 C_TEXT(白色)否则白底白字看不清
        et.setBackgroundTintList(android.content.res.ColorStateList.valueOf(C_ACCENT2));
        String tip = (alsoRemote ? "将同时删除手机和控制端上的「" : "仅从手机移除「")
                + delName + "」及其全部运动记录，不可恢复。\n请输入昵称「" + delName + "」确认：";
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle(alsoRemote ? "删除本地与控制端玩家档案" : "删除本地玩家档案")
                .setMessage(tip)
                .setView(et)
                .setPositiveButton("确认删除", null)   // show 后接管，输错不关闭
                .setNegativeButton("取消", null)
                .setCancelable(true)
                .show();
        dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (delName.equals(et.getText().toString().trim())) {
                deleteCardLocal(cardId);
                if (alsoRemote) BridgeService.syncCardDel(cardId);
                dlg.dismiss();
            } else {
                et.setError("昵称不匹配，请输入「" + delName + "」");
            }
        });
    }

    /** 从手机本地移除一张玩家档案（记墓碑防同步复活），运动记录随卡一起删除。 */
    private void deleteCardLocal(String cardId) {
        JSONArray a2 = PhonePrefs.loadCardsJson(this);
        for (int i = 0; i < a2.length(); i++) {
            JSONObject t = a2.optJSONObject(i);
            if (t != null && cardId.equals(t.optString("id", ""))) {
                PhonePrefs.addTombstone(this, t.optString("name", "")); // 记墓碑，防握手复活
                a2.remove(i); break;
            }
        }
        PhonePrefs.saveCardsJson(this, a2);
        cardScreen();
    }

    /** 未连接游戏时的玩家档案详情：只读查看资料+运动记录，不含任何编辑/删除/同步入口。 */
    private void cardDetailReadOnly(JSONObject o) {
        page = Page.C;
        clear();
        navBar(Page.C);
        String name = o.optString("name", "玩家档案");
        title(name); // 用户定稿：不再显示「只读」，下方已有未连接提示
        subtitle("未连接游戏，可查看运动数据");
        int color = o.optInt("color", CARD_COLORS[0]);
        Bitmap bmp = BiliSync.decodeAvatar(o.optString("avatar", ""));
        ImageView bigAv = new ImageView(this);
        bigAv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int bigSize = dp(96);
        FrameLayout avWrap = new FrameLayout(this);
        avWrap.setLayoutParams(new LinearLayout.LayoutParams(-1, bigSize));
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        gd.setColor(color); gd.setStroke(dp(2), 0x88FFFFFF);
        if (bmp != null) bigAv.setImageBitmap(bmp); else bigAv.setImageDrawable(gd);
        avWrap.addView(bigAv, new FrameLayout.LayoutParams(bigSize, bigSize, Gravity.CENTER));
        if (bmp == null) {
            TextView ini = new TextView(this);
            ini.setText(name.isEmpty() ? "?" : name.substring(0, 1));
            ini.setTextColor(0xFFFFFFFF); ini.setTextSize(30);
            ini.setGravity(Gravity.CENTER); ini.setTypeface(null, android.graphics.Typeface.BOLD);
            avWrap.addView(ini, new FrameLayout.LayoutParams(bigSize, bigSize, Gravity.CENTER));
        }
        root.addView(avWrap);
        // 身体参数（只读文本）
        int h = o.optInt("heightCm", 0), kg = o.optInt("weightKg", 0), age = o.optInt("age", 0);
        int g = o.optInt("gender", 0);
        String prof = (h > 0 ? h + "cm" : "身高—") + " · " + (kg > 0 ? kg + "kg" : "体重—")
                + " · " + (age > 0 ? age + "岁" : "年龄—") + " · " + (g == 1 ? "男" : g == 2 ? "女" : "性别—");
        section("资料");
        LinearLayout pbox = card();
        TextView pt = new TextView(this);
        pt.setText(prof); pt.setTextSize(15); pt.setTextColor(C_TEXT);
        pbox.addView(pt);
        // 运动记录（只读）
        JSONArray hist = o.optJSONArray("history");
        section("运动记录（最近 " + (hist == null ? 0 : Math.min(hist.length(), 10)) + " 条）");
        LinearLayout histBox = card();
        if (hist != null && hist.length() > 0) {
            int show = Math.min(hist.length(), 10);
            java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault());
            for (int i = 0; i < show; i++) {
                try {
                    TextView t = new TextView(this);
                    t.setText(cardHistoryLine(hist.getJSONArray(i), sdf));
                    t.setTextSize(12); t.setTextColor(i == 0 ? C_ACCENT2 : C_TEXT);
                    t.setPadding(0, dp(4), 0, dp(4));
                    histBox.addView(t);
                } catch (Exception ignored) {}
            }
        } else {
            TextView t = new TextView(this);
            t.setText("暂无运动记录"); t.setTextSize(13); t.setTextColor(C_MUTED);
            histBox.addView(t);
        }
        // 用户定稿(12-02 21:47)：返回按钮放到底部。
        button("返回玩家档案", v -> cardScreen(), false);
    }

    /** 玩家档案运动记录单行文本，与电视首页运动记录同格式：时间 + 时长 + 千卡 + 分数 + 心率 + 歌名。
     *  兼容旧格式（仅 [歌名,时间字符串,分数]）。 */
    private static String cardHistoryLine(JSONArray row, java.text.SimpleDateFormat sdf) {
        String song = row.optString(0, "");
        int score = row.optInt(2, 0);
        long durMs = row.optLong(3, 0);
        int kcal = row.optInt(4, 0);
        int avgHr = row.optInt(5, 0);
        long ts = row.optLong(8, 0);
        String time = ts > 0 ? sdf.format(new java.util.Date(ts)) : row.optString(1, "");
        // 用户定稿(12-02 22:57)：运动记录每行删掉第二项时长（X分钟/X小时Y分），无意义。
        return time + "  " + kcal + " 千卡  " + score + " 分"
                + (avgHr > 0 ? "  心率" + avgHr : "") + (song.isEmpty() ? "" : "  " + song);
    }

    /** 毫秒转「X小时Y分」/「X分钟」，与电视首页一致。 */
    private static String workoutDurationText(long ms) {
        long min = ms / 60000L;
        if (min < 60) return min + " 分钟";
        return (min / 60) + " 小时 " + (min % 60) + " 分";
    }

    /** 按 cardId 找卡（不依赖索引，避免同步后顺序变化）。 */
    private static JSONObject findCard(JSONArray arr, String cardId) {
        if (cardId == null || arr == null) return null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && cardId.equals(o.optString("id", ""))) return o;
        }
        return null;
    }

    /** 颜色选择回调。 */
    private interface ColorPicked { void onPick(int color); }

    /**
     * 点击选色盘：上方一排排色块点击即选（用户要求的"点击选色"），下方 HSV 三滑块做自定义微调。
     * 点确定回传颜色；current[0] 随选色实时更新，供外部胶囊预览实时刷新。
     */
    private void openColorPicker(String titleText, int initial, final int[] current, final ColorPicked cb) {
        ScrollView host = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(8));
        host.addView(box, new ScrollView.LayoutParams(-1, -2));

        final ImageView preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        box.addView(preview, new LinearLayout.LayoutParams(-2, dp(64)));

        float[] hsv0 = new float[3];
        android.graphics.Color.colorToHSV(initial, hsv0);
        final android.widget.SeekBar sHue = new android.widget.SeekBar(this);
        final android.widget.SeekBar sSat = new android.widget.SeekBar(this);
        final android.widget.SeekBar sVal = new android.widget.SeekBar(this);
        sHue.setMax(360); sSat.setMax(100); sVal.setMax(100);
        sHue.setProgress(Math.round(hsv0[0]));
        sSat.setProgress(Math.round(hsv0[1] * 100));
        sVal.setProgress(Math.round(hsv0[2] * 100));

        final Runnable update = () -> {
            int c = android.graphics.Color.HSVToColor(new float[]{
                    sHue.getProgress(), sSat.getProgress() / 100f, sVal.getProgress() / 100f});
            current[0] = c;
            preview.setImageBitmap(capsuleBitmap(titleText, c, dp(220), dp(64)));
        };
        android.widget.SeekBar.OnSeekBarChangeListener l = new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(android.widget.SeekBar s) {}
            public void onStopTrackingTouch(android.widget.SeekBar s) {}
            public void onProgressChanged(android.widget.SeekBar s, int p, boolean fromUser) { update.run(); }
        };
        sHue.setOnSeekBarChangeListener(l); sSat.setOnSeekBarChangeListener(l); sVal.setOnSeekBarChangeListener(l);

        // ---- 点击选色：常用色板网格，点色块即选中并同步三滑块 ----
        android.widget.TextView gridLab = new android.widget.TextView(this);
        gridLab.setText("点击选色"); gridLab.setTextColor(C_ACCENT2); gridLab.setTextSize(13);
        gridLab.setTypeface(null, android.graphics.Typeface.BOLD);
        gridLab.setPadding(0, dp(8), 0, dp(6));
        box.addView(gridLab);

        final int[] palette = {
                0xFFF44336, 0xFFE91E63, 0xFF9C27B0, 0xFF673AB7, 0xFF3F51B5, 0xFF2196F3,
                0xFF03A9F4, 0xFF00BCD4, 0xFF009688, 0xFF4CAF50, 0xFF8BC34A, 0xFFCDDC39,
                0xFFFFEB3B, 0xFFFFC107, 0xFFFF9800, 0xFFFF5722, 0xFF795548, 0xFF607D8B,
                0xFFFFFFFF, 0xFFBDBDBD, 0xFF757575, 0xFF212121,
                0xFF4FC3F7, 0xFFFF6FB5, 0xFFFFA726, 0xFF38E07B, 0xFFB388FF, 0xFFFF8A65
        };
        final int cols = 6;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        box.addView(row, new LinearLayout.LayoutParams(-1, -2));
        for (int i = 0; i < palette.length; i++) {
            if (i > 0 && i % cols == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                box.addView(row, new LinearLayout.LayoutParams(-1, -2));
            }
            final int pc = palette[i];
            ImageView dot = new ImageView(this);
            android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
            gd.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            gd.setColor(pc); gd.setStroke(dp(1), 0x88FFFFFF);
            dot.setImageDrawable(gd);
            dot.setPadding(dp(2), dp(2), dp(2), dp(2));
            dot.setLayoutParams(new LinearLayout.LayoutParams(0, dp(40), 1f));
            dot.setOnClickListener(v -> {
                float[] hsv = new float[3];
                android.graphics.Color.colorToHSV(pc, hsv);
                sHue.setProgress(Math.round(hsv[0]));
                sSat.setProgress(Math.round(hsv[1] * 100));
                sVal.setProgress(Math.round(hsv[2] * 100));
                update.run();   // 点色块即实时预览
            });
            row.addView(dot);
        }

        // ---- 自定义微调 ----
        android.widget.TextView customLab = new android.widget.TextView(this);
        customLab.setText("自定义微调"); customLab.setTextColor(C_ACCENT2); customLab.setTextSize(13);
        customLab.setTypeface(null, android.graphics.Typeface.BOLD);
        customLab.setPadding(0, dp(10), 0, dp(2));
        box.addView(customLab);
        android.widget.TextView hLab = new android.widget.TextView(this);
        hLab.setText("色相 (Hue)"); hLab.setTextColor(C_TEXT); hLab.setTextSize(13);
        android.widget.TextView sLab = new android.widget.TextView(this);
        sLab.setText("饱和度 (Saturation)"); sLab.setTextColor(C_TEXT); sLab.setTextSize(13);
        android.widget.TextView vLab = new android.widget.TextView(this);
        vLab.setText("亮度 (Value)"); vLab.setTextColor(C_TEXT); vLab.setTextSize(13);
        box.addView(hLab); box.addView(sHue);
        box.addView(sLab); box.addView(sSat);
        box.addView(vLab); box.addView(sVal);
        update.run();

        new android.app.AlertDialog.Builder(this)
                .setTitle("调色盘 · " + titleText)
                .setView(host)
                .setPositiveButton("确定", (d, w) -> cb.onPick(current[0]))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 整份卡库同步到电视。 */
    private void syncCardsToTv() {
        BridgeService.syncCards(PhonePrefs.loadCardsJson(this).toString());
    }

    // ---------- 跨设备卡库同步：差异四选一 + 同名消歧 ----------
    /** 握手检测到两端卡库/战绩不一致时弹出：合并 / 手机为准 / 电视为准 / 本次不处理。 */
    // ---------- 卡库同步三选一：应用内自建覆盖页（非系统弹窗）----------
    private FrameLayout syncChoiceLayer;   // container 顶层覆盖页：半透明遮罩 + 居中卡片 + 三个选项
    private void buildSyncChoiceLayer() {
        syncChoiceLayer = new FrameLayout(this);
        syncChoiceLayer.setBackgroundColor(0xCC07070A);   // 半透明暗色遮罩
        syncChoiceLayer.setVisibility(View.GONE);
        syncChoiceLayer.setOnTouchListener((v, e) -> true); // 吃掉穿透触摸，必须选一项
        // 注意：不要在此 addView 到 container，放到 onCreate 里 build 后统一 add（顺序在最上层）。
    }
    /** 显示三选一同步页。cl/ct=两端卡数，rl/rt=两端记录数。 */
    private void showSyncChoicePage(final String tvJson, int cl, int ct, int rl, int rt) {
        try {
            hideSyncChoicePage();
            // 居中卡片
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setBackgroundColor(C_PANEL);
            android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
            gd.setColor(C_PANEL); gd.setCornerRadius(dp(18)); gd.setStroke(dp(1), 0xFF4A4A66);
            box.setBackground(gd);
            box.setPadding(dp(20), dp(18), dp(20), dp(18));
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    Math.round(getResources().getDisplayMetrics().widthPixels * 0.86f), -2, Gravity.CENTER);
            syncChoiceLayer.addView(box, blp);

            TextView title = new TextView(this);
            title.setText("玩家档案数据同步"); title.setTextSize(19);
            title.setTextColor(C_TEXT); title.setTypeface(null, android.graphics.Typeface.BOLD);
            title.setGravity(Gravity.CENTER);
            box.addView(title, new LinearLayout.LayoutParams(-1, -2));

            TextView info = new TextView(this);
            info.setText("两端档案不一致：\n手机 " + cl + " 张卡 / " + rl + " 条记录\n"
                    + "电视/PAD " + ct + " 张卡 / " + rt + " 条记录\n请选择处理方式：");
            info.setTextSize(14); info.setTextColor(C_MUTED);
            info.setGravity(Gravity.CENTER);
            info.setLineSpacing(0, 1.25f);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(-1, -2);
            ip.topMargin = dp(14); ip.bottomMargin = dp(8);
            box.addView(info, ip);

            // 三个选项按钮（复用深色卡片按钮样式，局部实现避免依赖 root）
            optionButton(box, "① 同步新增（合并两端）", v -> {
                hideSyncChoicePage(); resolveAmbiguousThen(tvJson, "merge");
            });
            optionButton(box, "② 只保留手机端（覆盖电视）", v -> {
                hideSyncChoicePage(); resolveAmbiguousThen(tvJson, "phone");
            });
            optionButton(box, "③ 只保留大屏端（覆盖手机）", v -> {
                hideSyncChoicePage(); BridgeService.applySyncDecision("tv", null);
            });
            syncChoiceLayer.setVisibility(View.VISIBLE);
            syncChoiceLayer.bringToFront();
        } catch (Exception ignored) {}
    }
    private void optionButton(LinearLayout parent, String text, View.OnClickListener l) {
        Button btn = new Button(this);
        btn.setText(text); btn.setTextSize(14); btn.setAllCaps(false);
        btn.setTextColor(C_TEXT); btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btn.setPadding(dp(16), 0, dp(12), 0);
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(C_PANEL2); gd.setCornerRadius(dp(12)); gd.setStroke(dp(1), 0xFF4A4A66);
        btn.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(52));
        lp.topMargin = dp(9);
        btn.setLayoutParams(lp); btn.setOnClickListener(l);
        parent.addView(btn);
    }
    private void hideSyncChoicePage() {
        if (syncChoiceLayer == null) return;
        syncChoiceLayer.setVisibility(View.GONE);
        syncChoiceLayer.removeAllViews();
    }
    private void showCardsSyncDialog(String tvJson, JSONObject summary) {
        try {
            int cl = summary.optInt("cardsLocal"), ct = summary.optInt("cardsTv");
            int rl = summary.optInt("recordsLocal"), rt = summary.optInt("recordsTv");
            // 用户定稿(12-12 18:26)：做成应用内自建页面（非系统弹窗），三个选项清楚可选。
            //   ★禁用原生 AlertDialog：部分机型 setItems 列表被挤出（只见"请选择"、下面空白），
            //     且系统弹窗无法用应用样式统一。改用 container 顶层覆盖页，必可见可点。
            showSyncChoicePage(tvJson, cl, ct, rl, rt);
        } catch (Exception ignored) {}
    }

    /** 合并/手机为准前，检测同名歧义并逐个让用户确认是不是同一人；无歧义则直接应用。 */
    private void resolveAmbiguousThen(String tvJson, String mode) {
        try {
            JSONArray tvArr = new JSONArray(tvJson);
            JSONArray ambiguous = PhonePrefs.findAmbiguous(this, tvArr);
            if (ambiguous.length() == 0) {
                BridgeService.applySyncDecision(mode, null);
                return;
            }
            askAmbiguousOne(tvArr, ambiguous, 0, new JSONArray(), mode);
        } catch (Exception ignored) {
            BridgeService.applySyncDecision(mode, null);
        }
    }

    /** 逐个询问同名卡；decisions 累积 [{name,action,newName}]。 */
    private void askAmbiguousOne(JSONArray tvArr, JSONArray ambiguous, int idx,
                                 JSONArray decisions, String mode) {
        if (idx >= ambiguous.length()) {
            BridgeService.applySyncDecision(mode, decisions);
            return;
        }
        try {
            JSONObject pair = ambiguous.getJSONObject(idx);
            String name = pair.optString("name", "");
            new android.app.AlertDialog.Builder(this)
                    .setTitle("同名玩家确认")
                    .setMessage("手机和电视都有一位「" + name + "」，是同一个玩家吗？\n\n"
                            + "选「同一人」合并两人战绩；选「不同人」需要给其中一张改名。")
                    .setPositiveButton("同一人", (d, w) -> {
                        try { decisions.put(new JSONObject().put("name", name).put("action", "merge")); } catch (Exception e) {}
                        askAmbiguousOne(tvArr, ambiguous, idx + 1, decisions, mode);
                    })
                    .setNegativeButton("不同人", (d, w) -> promptRename(tvArr, ambiguous, idx, decisions, mode, name))
                    .setCancelable(false)
                    .show();
        } catch (Exception e) {
            askAmbiguousOne(tvArr, ambiguous, idx + 1, decisions, mode);
        }
    }

    /** 判定为不同人：弹出输入框给电视那张改名，改名后名字不再冲突，下次自然不再询问。 */
    private void promptRename(final JSONArray tvArr, final JSONArray ambiguous, final int idx,
                              final JSONArray decisions, final String mode, String name) {
        final android.widget.EditText et = new android.widget.EditText(this);
        et.setHint("给电视端那张「" + name + "」起个新名字");
        et.setText(name + "·2");
        et.setSelection(et.getText().length());
        new android.app.AlertDialog.Builder(this)
                .setTitle("区分同名玩家")
                .setMessage("输入新名字后，电视端那张会改名，两人资料分开保存：")
                .setView(et)
                .setPositiveButton("确定", (d, w) -> {
                    String nn = et.getText().toString().trim();
                    if (nn.isEmpty()) nn = name + "·2";
                    try { decisions.put(new JSONObject().put("name", name).put("action", "rename").put("newName", nn)); } catch (Exception e) {}
                    askAmbiguousOne(tvArr, ambiguous, idx + 1, decisions, mode);
                })
                .setNegativeButton("取消", (d, w) -> askAmbiguousOne(tvArr, ambiguous, idx + 1, decisions, mode))
                .setCancelable(false)
                .show();
    }

    /**
     * 手柄按键全量拦截并透传给电视：手柄像遥控器操作电视，不操作手机。
     * 只拦手柄(SOURCE_GAMEPAD)来源的键，手机自身的键盘/触摸不受影响。
     */
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (mode != Mode.NONE && e.getAction() == KeyEvent.ACTION_DOWN) noteInteraction();
        int kc = e.getKeyCode();
        // 实时监视：任何按键都记下来（无障碍服务开启时由那边记录，这里只作亮屏补充）。
        if (e.getAction() == KeyEvent.ACTION_DOWN && !SensorHub.isSystemKey(kc)) {
            LearnState.noteRaw("Activity", kc, e.getSource(), e.getDeviceId());
        }
        // 映射学习：学习态下捕获任意非系统键，不看 source / deviceId。
        // 只要手柄遵循 Android 标准输入（会给 KeyEvent），ABXY / 肩键 / 数字键 / Mode 都能绑。
        if (e.getAction() == KeyEvent.ACTION_DOWN && LearnState.active
                && LearnState.capture(this, kc)) {
            return true;
        }
        // ★手机体感端：遥控器模式(PHONE)下把手机物理音量上下键透传给电视/PAD 控制其媒体音量，
        // 不再留给手机系统调自身音量。映射成专用键码 1005/1006，TV/PAD 端已识别并调 STREAM_MUSIC。
        if (mode == Mode.PHONE && !LearnState.active
                && (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            int outKc = kc == KeyEvent.KEYCODE_VOLUME_UP
                    ? PhonePrefs.KEY_VOLUME_UP : PhonePrefs.KEY_VOLUME_DOWN;
            BridgeService.relayKey("PHONE", PhonePrefs.phonePid(this), outKc, e.getAction());
            return true;   // 吞掉，不让手机系统调自身音量
        }
        if (mode == Mode.PAD && !LearnState.active) {
            boolean padKey = SensorHub.isNavKey(kc) || SensorHub.isGamepadKey(e);
            if (padKey && !SensorHub.isSystemKey(kc)) {
                // 翻译与去重统一由 BridgeService.relayKey 处理，Activity/无障碍两条路径一致。
                BridgeService.relayKey("PAD", e.getDeviceId(), kc, e.getAction());
                return true; // 吞掉，防止手柄键误操作手机
            }
        }
        return super.dispatchKeyEvent(e);
    }

    /**
     * 手柄方向是模拟量，走 MotionEvent 轴事件，不进 dispatchKeyEvent。
     * ★12-11 用户铁律「什么键就是什么键」：三套独立物理键位，绝不合并：
     *   十字键(HAT 轴)→标准 DPAD(19~22)；左摇杆(AXIS_X/Y)→10001~10004；右摇杆(AXIS_Z/RZ)→10011~10014。
     *   三套各自独立跟踪、各自绑定，互不替换。
     */
    private static final float AXIS_DEADZONE = 0.5f;
    // 每个手柄(deviceId)各自跟踪方向状态，三套分开。
    private final android.util.SparseIntArray lastHat = new android.util.SparseIntArray();     // deviceId → 十字键 bits
    private final android.util.SparseIntArray lastStick = new android.util.SparseIntArray();   // deviceId → 左摇杆 bits
    private final android.util.SparseIntArray lastRStick = new android.util.SparseIntArray();  // deviceId → 右摇杆 bits

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        // 很多手柄的 MotionEvent source 只报 SOURCE_DPAD / SOURCE_GAMEPAD，不带 JOYSTICK；
        // 旧版硬性要求 JOYSTICK 会整段丢掉方向轴 → 电视收不到上下左右。
        if (mode == Mode.PAD && SensorHub.isGamepadSource(e.getSource())) {
            int dev = e.getDeviceId();
            int src = e.getSource();

            // 十字键：AXIS_HAT_X / AXIS_HAT_Y → 标准 DPAD 键
            float hx = 0, hy = 0;
            try { hx = e.getAxisValue(MotionEvent.AXIS_HAT_X); hy = e.getAxisValue(MotionEvent.AXIS_HAT_Y); } catch (Exception ignored) {}
            emitDir(dev, new int[]{KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN},
                    dirBits(hx, hy), lastHat, "十字键", src);

            // 左摇杆：AXIS_X/Y → 独立虚拟键 10001~10004
            float sx = 0, sy = 0;
            try { sx = e.getAxisValue(MotionEvent.AXIS_X); sy = e.getAxisValue(MotionEvent.AXIS_Y); } catch (Exception ignored) {}
            emitDir(dev, new int[]{PhonePrefs.KEY_STICK_LEFT, PhonePrefs.KEY_STICK_RIGHT,
                    PhonePrefs.KEY_STICK_UP, PhonePrefs.KEY_STICK_DOWN},
                    dirBits(sx, sy), lastStick, "左摇杆", src);

            // 右摇杆：AXIS_Z/RZ → 独立虚拟键 10011~10014（不再当左摇杆兜底，两路并行）
            float rx = 0, ry = 0;
            try { rx = e.getAxisValue(MotionEvent.AXIS_Z); ry = e.getAxisValue(MotionEvent.AXIS_RZ); } catch (Exception ignored) {}
            emitDir(dev, new int[]{PhonePrefs.KEY_RSTICK_LEFT, PhonePrefs.KEY_RSTICK_RIGHT,
                    PhonePrefs.KEY_RSTICK_UP, PhonePrefs.KEY_RSTICK_DOWN},
                    dirBits(rx, ry), lastRStick, "右摇杆", src);

            return true; // 消费，避免触发手机导航
        }
        return super.dispatchGenericMotionEvent(e);
    }

    /** 把 x/y 轴值转成 4 方向位：左1 右2 上4 下8。 */
    private int[] dirBits(float x, float y) {
        int bits = 0;
        if (x <= -AXIS_DEADZONE) bits |= 1;
        if (x >= AXIS_DEADZONE) bits |= 2;
        if (y <= -AXIS_DEADZONE) bits |= 4;
        if (y >= AXIS_DEADZONE) bits |= 8;
        return new int[]{bits};
    }

    /** 对比该手柄方向位的变化：学习态→捕获绑定，非学习态→透传给电视。last 按 deviceId 隔离。 */
    private void emitDir(int dev, int[] kcs, int[] bitsArr, android.util.SparseIntArray last, String label, int src) {
        int bits = bitsArr[0];
        int prev = last.get(dev, 0);   // 该手柄上一次的方向位，与其他手柄互不影响
        int[] bs = {1, 2, 4, 8};
        for (int i = 0; i < 4; i++) {
            boolean nowOn = (bits & bs[i]) != 0;
            boolean wasOn = (prev & bs[i]) != 0;
            if (nowOn != wasOn) {
                if (nowOn && LearnState.active) {
                    LearnState.noteRaw(label, kcs[i], src, dev);
                    LearnState.capture(this, kcs[i]);
                } else if (!LearnState.active) {
                    BridgeService.relayKey("PAD", dev, kcs[i],
                            nowOn ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP);
                }
            }
        }
        last.put(dev, bits);
    }

    /** 任意触摸都算操作：唤醒屏保并重置空闲计时。 */
    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_DOWN && mode != Mode.NONE) noteInteraction();
        return super.dispatchTouchEvent(ev);
    }

    private void openCameraMode(String address){
        if(address.isEmpty())return;
        saveMode("NONE");
        mode=Mode.CAMERA;
        startBridge(address,"CAMERA");
        startActivityForResult(new Intent(this,CameraPoseActivity.class),601);
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode==601)home();

    }
    @Override protected void onResume() {
        super.onResume();
        refreshA11yStatus();
        if (page == Page.B && padListBox != null && padListBox.isAttachedToWindow()) renderPads();
        ui.removeCallbacks(statsTick); ui.post(statsTick);
        ui.removeCallbacks(antiBurnTick); ui.postDelayed(antiBurnTick, 55000);
        if (mode != Mode.NONE && mode!=Mode.CAMERA) {
            lastInteractionAt = System.currentTimeMillis();
            ui.removeCallbacks(idleTick); ui.post(idleTick);
        }
        // 屏保中按电源键熄屏再点亮，系统会重置沉浸状态；仍在屏保则重新全屏。
        if (saverShown) enterSaverFullscreen();
    }
    @Override protected void onPause() {
        super.onPause();
        ui.removeCallbacks(statsTick);
        ui.removeCallbacks(antiBurnTick);
        ui.removeCallbacks(idleTick);
    }
    @Override protected void onDestroy() {
        ui.removeCallbacks(statsTick); ui.removeCallbacks(antiBurnTick);
        ui.removeCallbacks(idleTick); ui.removeCallbacks(saverDriftTick); ui.removeCallbacks(saverHrTick);
        ui.removeCallbacks(hrTick);
        BridgeService.setNowPlayingCb(null);
        if (embeddedMode != null && isFinishing()) stopBridge();
        super.onDestroy();
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}

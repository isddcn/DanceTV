package com.isdd.dancephone;

import com.isdd.dtv.controller.PoseAvatarView;


import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.Region;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.view.TextureView;
import android.view.View;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.Landmark;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult;

import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 单人摄像头体感，按电视下发的游戏阶段启动和释放相机。 */
public final class CameraPoseActivity extends Activity {
    private static final int SIZE = 384;
    private static final long BATTERY_SHIFT_MS = 20_000L;
    private final Handler ui = new Handler();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private TextureView preview;
    private PoseAvatarView overlay;
    private static java.lang.ref.WeakReference<CameraPoseActivity> previewOwner;
    // Both displays are drawn on the same UI thread. Never feed preview data into scoring.
    public static PoseAvatarView previewFor(int session){
        CameraPoseActivity owner=previewOwner==null?null:previewOwner.get();
        return owner!=null && owner.active && session!=0 && owner.token==session ? owner.overlay:null;
    }
    private TextView status;
    private TextView batteryStatus;
    private boolean batteryRaised;
    private final Runnable shiftBattery = new Runnable() {
        @Override public void run() {
            batteryRaised=!batteryRaised;
            positionBattery(true);
            ui.postDelayed(this,BATTERY_SHIFT_MS);
        }
    };
    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            updateBatteryStatus(intent);
        }
    };
    private Camera camera;
    private volatile boolean mirroredPreview;
    private PoseLandmarker model;
    private volatile boolean ready, busy, active;
    private MotionSender sender;
    private volatile int phase, token;
    private long stableSince, lastReadySent;
    private volatile long standingSince;
    private volatile boolean standingPlayer;
    private long lastProgressSent;
    private boolean sawCameraPhase;
    private long openAt;
    private boolean permissionRequested, requestSent;
    private boolean helpOpen;
    private int recalibrationToken;
    private long recalibrationAt;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        openAt=SystemClock.elapsedRealtime();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackground(new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,new int[]{0xff15142c,0xff24203f,0xff131427}));
        status = new TextView(this);
        status.setTextColor(0xffffffff);
        status.setTextSize(26);
        status.setGravity(Gravity.CENTER);
        status.setPadding(20,20,20,20);
        status.setText("正在连接电视…");
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18),dp(14),dp(18),0);
        Button exit = styledButton("返回"); exit.setOnClickListener(v -> returnToPhone());
        header.addView(exit,new LinearLayout.LayoutParams(dp(75),dp(42)));
        TextView title = new TextView(this); title.setText("摄像头体感"); title.setTextColor(Color.WHITE); title.setTextSize(21); title.setGravity(Gravity.CENTER);
        header.addView(title,new LinearLayout.LayoutParams(0,dp(42),1));
        Button settings=styledButton("设置");header.addView(settings,new LinearLayout.LayoutParams(dp(75),dp(42)));settings.setOnClickListener(v->PoseAvatarView.showSettings(this,()->overlay.reloadSettings()));
        screen.addView(header);
        screen.addView(status);
        FrameLayout image = new FrameLayout(this);
        preview = new TextureView(this);
        image.addView(preview, new FrameLayout.LayoutParams(-1,-1));
        overlay = new PoseAvatarView(this);
        previewOwner=new java.lang.ref.WeakReference<>(this);
        image.addView(overlay, new FrameLayout.LayoutParams(-1,-1));
        Button help=styledButton("说明");
        FrameLayout.LayoutParams helpPosition=new FrameLayout.LayoutParams(dp(75),dp(42),Gravity.BOTTOM|Gravity.RIGHT);
        helpPosition.rightMargin=dp(18);helpPosition.bottomMargin=dp(16);
        image.addView(help,helpPosition);help.setOnClickListener(v->showHelp());
        Button calibrate=styledButton("重新校准");
        FrameLayout.LayoutParams calibrationPosition=new FrameLayout.LayoutParams(dp(85),dp(42),Gravity.BOTTOM|Gravity.LEFT);
        calibrationPosition.leftMargin=dp(18);calibrationPosition.bottomMargin=dp(16);
        image.addView(calibrate,calibrationPosition);
        calibrate.setOnClickListener(v->recalibrate());
        screen.addView(image, new LinearLayout.LayoutParams(-1,0,1));
        batteryStatus=new TextView(this);
        batteryStatus.setGravity(Gravity.CENTER);
        batteryStatus.setTextSize(60);
        batteryStatus.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD);
        batteryStatus.setTextColor(0xffb0cfe0);
        batteryStatus.setSingleLine(true);
        batteryStatus.setPadding(dp(18),dp(3),dp(27),dp(3));
        batteryStatus.setBackground(new BatteryOutline());
        batteryStatus.setVisibility(View.GONE);
        FrameLayout.LayoutParams batteryPosition=new FrameLayout.LayoutParams(-2,-2,
                Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        batteryPosition.bottomMargin=dp(18);
        image.addView(batteryStatus,batteryPosition);
        image.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->
                keepBatteryClearOfHelp(help,helpPosition));
        batteryStatus.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->
                keepBatteryClearOfHelp(help,helpPosition));
        setContentView(screen);
        if(!getSharedPreferences("camera_pointer_help",MODE_PRIVATE).getBoolean("seen",false))showHelp();
        sender=BridgeService.cameraSender();
        preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture s,int w,int h) { prepareCamera(); }
            public void onSurfaceTextureSizeChanged(SurfaceTexture s,int w,int h) {}
            public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { closeCamera(); return true; }
            public void onSurfaceTextureUpdated(SurfaceTexture s) {}
        });
        worker.execute(() -> {
            try {
                BaseOptions base = BaseOptions.builder().setModelAssetPath("pose_landmarker_lite.task").build();
                model = PoseLandmarker.createFromOptions(this, PoseLandmarker.PoseLandmarkerOptions.builder()
                        .setBaseOptions(base).setRunningMode(RunningMode.VIDEO).setNumPoses(2)
                        .setMinPoseDetectionConfidence(.5f).setMinPosePresenceConfidence(.5f).setMinTrackingConfidence(.5f)
                        .setOutputSegmentationMasks(false).build());
                ready = true;
                ui.post(this::prepareCamera);
            } catch (Exception | LinkageError e) {
                ui.post(() -> status.setText("模型加载失败：" + e.getMessage()));
            }
        });
    }

    private void setPhase(int next,int newToken) {
        if (next==phase && newToken==token) return;
        if(newToken!=token)recalibrationToken=0;
        if (newToken!=token || next==0) { stableSince=0; lastReadySent=0; standingSince=0; standingPlayer=false; }
        phase=next; token=newToken;
        if (next==0) {
            closeCamera(); overlay.clearPose();
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            status.setText(sawCameraPhase?"摄像头体感已中断，点「重新校准」重连":"正在连接大屏…");
        } else {
            sawCameraPhase=true;
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            status.setText(next==1?"请站到识别区域内，保持5秒":next==2?"游戏进行中":next==4?"暂停 · 使用体感手势":"使用体感手势操作电视");
            if (checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED) {
                if(!permissionRequested){permissionRequested=true; requestPermissions(new String[]{Manifest.permission.CAMERA},20);}
            } else openCamera();
        }
    }

    private void recalibrate(){
        sender=BridgeService.cameraSender();
        if(sender==null||!sender.isConnected()){status.setText("连接中断，请检查大屏连接后重试");return;}
        if(token==0){
            if(!BridgeService.cameraAvailable()){status.setText("请先让大屏返回首页或歌曲列表后重试");return;}
            sawCameraPhase=false;
            requestSent=false;
            openAt=SystemClock.elapsedRealtime();
            prepareCamera();
            return;
        }
        if(phase==1)return;
        recalibrationToken=token;
        recalibrationAt=SystemClock.elapsedRealtime();
        status.setText("正在请求重新校准…");
        sender.sendCameraRecalibrate(PhonePrefs.phonePid(this),token);
    }

    private void returnToPhone() {
        if(sender!=null)sender.sendCameraCancel(token);
        finish();
    }
    @Override public void onBackPressed(){returnToPhone();}

    private Button styledButton(String text){
        Button b=new Button(this);b.setText(text);b.setTextColor(Color.WHITE);b.setTextSize(15);b.setAllCaps(false);
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xff34304d);bg.setCornerRadius(dp(12));b.setBackground(bg);return b;
    }

    private void showHelp(){
        if(helpOpen)return;
        helpOpen=true;
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(20),dp(8),dp(20),dp(12));
        addHelpRow(box,"蓝色光球 · 右手","抬起右手，将蓝球靠近电视上的选项，自动吸附并停留2秒确认。",0xff00bfff);
        addHelpRow(box,"红色光球 · 左手","抬起左手时优先控制红球并隐藏蓝球；放下左手恢复右手控制。",0xffff3355);
        addHelpRow(box,"左手区域操作","将左手红球移动到屏幕红色圆环上的圆形按键。先将红球移动至屏幕中央打开圆环，在按键上停留2秒确认，上下持续滚动，左右执行一次。放下左手或离开区域即停止。",0xffc4a8ff);
        addHelpRow(box,"返回","右手指向页面上的返回或退出按键，停留2秒。",0xffffd477);
        addHelpRow(box,"游戏中","仅限单人。所有动作进入评分；离开画面自动暂停，暂停页可继续使用手势。",0xffc3cfe9);
        android.widget.ScrollView scroll=new android.widget.ScrollView(this);scroll.addView(box);
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this).setTitle("摄像头体感说明").setView(scroll)
                .setPositiveButton("知道了",null).create();
        dialog.setOnDismissListener(d->{helpOpen=false;getSharedPreferences("camera_pointer_help",MODE_PRIVATE).edit().putBoolean("seen",true).apply();prepareCamera();});
        dialog.show();
    }
    private void addHelpRow(LinearLayout box,String title,String message,int color){
        TextView h=new TextView(this);h.setText(title);h.setTextColor(color);h.setTextSize(18);h.setTypeface(null,android.graphics.Typeface.BOLD);box.addView(h);
        TextView body=new TextView(this);body.setText(message);body.setTextSize(15);body.setTextColor(0xff313245);body.setPadding(0,dp(4),0,dp(12));box.addView(body);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }


    private void updateBatteryStatus(Intent intent) {
        if (intent==null) return;
        int level=intent.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);
        int scale=intent.getIntExtra(BatteryManager.EXTRA_SCALE,0);
        if (level<0 || scale<=0) return;
        String percentage=Math.round(level*100f/scale)+"%";
        batteryStatus.setText(percentage);
        batteryStatus.setContentDescription("手机电量 "+percentage);
        batteryStatus.setVisibility(View.VISIBLE);
    }

    private void keepBatteryClearOfHelp(Button help,FrameLayout.LayoutParams position) {
        if (batteryStatus.getVisibility()!=View.VISIBLE) return;
        boolean overlapsHorizontally=batteryStatus.getRight()+dp(6)>help.getLeft();
        int margin=overlapsHorizontally ? batteryStatus.getHeight()+dp(32) : dp(16);
        if (position.bottomMargin==margin) return;
        position.bottomMargin=margin;
        help.setLayoutParams(position);
    }

    private void positionBattery(boolean animate) {
        float target=batteryRaised ? -dp(8) : 0f;
        batteryStatus.animate().cancel();
        if (animate) batteryStatus.animate().translationY(target).setDuration(650L).start();
        else batteryStatus.setTranslationY(target);
    }

    private final class BatteryOutline extends android.graphics.drawable.Drawable {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF outline=new android.graphics.RectF();

        BatteryOutline() { paint.setColor(0xffb0cfe0); }

        @Override public void draw(Canvas canvas) {
            android.graphics.Rect bounds=getBounds();
            float stroke=dp(3);
            float right=bounds.right-dp(9)-stroke/2f;
            outline.set(bounds.left+stroke/2f,bounds.top+stroke/2f,right,bounds.bottom-stroke/2f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            canvas.drawRoundRect(outline,dp(12),dp(12),paint);
            paint.setStyle(Paint.Style.FILL);
            float center=bounds.exactCenterY();
            outline.set(right,center-dp(10),bounds.right,center+dp(10));
            canvas.drawRoundRect(outline,dp(3),dp(3),paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    @Override protected void onStart() {
        super.onStart();
        Intent battery=registerReceiver(batteryReceiver,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        updateBatteryStatus(battery);
        ui.postDelayed(shiftBattery,BATTERY_SHIFT_MS);
    }

    @Override protected void onStop() {
        ui.removeCallbacks(shiftBattery);
        batteryStatus.animate().cancel();
        unregisterReceiver(batteryReceiver);
        super.onStop();
    }

    @Override protected void onResume() { super.onResume(); active = true; sender=BridgeService.cameraSender(); prepareCamera(); ui.post(tick); }
    @Override protected void onPause() { active = false; stableSince=0;lastReadySent=0;standingSince=0;standingPlayer=false; ui.removeCallbacks(tick); closeCamera(); overlay.clearPose(); super.onPause(); }
    @Override protected void onDestroy() {
        ready = false;
        worker.execute(() -> { if (model != null) model.close(); });
        worker.shutdown();
        super.onDestroy();
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants) {
        super.onRequestPermissionsResult(request,permissions,grants);
        if (request == 20 && grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) prepareCamera();
        else if (request == 20) status.setText("需要相机权限才能识别动作");
    }

    private void prepareCamera() {
        if(!active || !ready || !preview.isAvailable() || helpOpen || sender==null || !sender.isConnected())return;
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED){if(!permissionRequested){permissionRequested=true;requestPermissions(new String[]{Manifest.permission.CAMERA},20);}return;}
        openCamera();
        if(camera!=null && !requestSent && sender!=null && sender.isConnected() && BridgeService.cameraAvailable()){requestSent=true;openAt=SystemClock.elapsedRealtime();sender.sendCameraRequest(PhonePrefs.phonePid(this));}
    }
    private void openCamera() {
        if (!active || camera != null || !preview.isAvailable() || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            int chosen = 0;
            Camera.CameraInfo info = new Camera.CameraInfo();
            for (int i=0;i<Camera.getNumberOfCameras();i++) { Camera.getCameraInfo(i,info); if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) { chosen = i; break; } }
            Camera.getCameraInfo(chosen,info);
            mirroredPreview=info.facing==Camera.CameraInfo.CAMERA_FACING_FRONT;
            camera = Camera.open(chosen);
            int orientation = info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT ? (360-info.orientation)%360 : info.orientation;
            camera.setDisplayOrientation(orientation);
            camera.setPreviewTexture(preview.getSurfaceTexture());
            camera.startPreview();
        } catch (Exception e) { closeCamera(); status.setText("无法开启摄像头：" + e.getMessage()); }
    }
    private void closeCamera() {
        if (camera != null) { try { camera.stopPreview(); } catch (Exception ignored) {} camera.release(); camera=null; }
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            if (!active) return;
            sender=BridgeService.cameraSender();
            if(!BridgeService.isConnectedToTv()){closeCamera();status.setText(sawCameraPhase?"电视连接中断":"正在连接电视…");ui.postDelayed(this,150);return;}
            if(!requestSent&&!BridgeService.cameraAvailable()){status.setText("请将电视返回首页或歌曲列表");ui.postDelayed(this,150);return;}
            if(requestSent)setPhase(BridgeService.cameraPhase(),BridgeService.cameraToken());
            if(recalibrationToken!=0&&SystemClock.elapsedRealtime()-recalibrationAt>2500){
                recalibrationToken=0;
                status.setText("大屏未接受校准，请等歌曲加载结束后重试");
            }
            if(requestSent&&!sawCameraPhase&&SystemClock.elapsedRealtime()-openAt>6000){android.widget.Toast.makeText(CameraPoseActivity.this,"电视未接受摄像头模式，请返回首页重试",android.widget.Toast.LENGTH_LONG).show();returnToPhone();return;}
            if(isFinishing())return;
            if(!requestSent)prepareCamera();
            if (phase!=0 && ready && !busy && camera != null && preview.isAvailable()) {
                float ratio = preview.getWidth() / (float)Math.max(1,preview.getHeight());
                int captureWidth = ratio >= 1 ? SIZE : Math.max(1,Math.round(SIZE*ratio));
                int captureHeight = ratio >= 1 ? Math.max(1,Math.round(SIZE/ratio)) : SIZE;
                Bitmap image = preview.getBitmap(captureWidth,captureHeight);
                if (image != null) {
                    busy = true;
                    worker.execute(() -> infer(image));
                }
            }
            ui.postDelayed(this,phase==2?70:45);
        }
    };

    private void infer(Bitmap image) {
        long begin = SystemClock.elapsedRealtime();
        try {
            int captureToken=token;
            boolean mirrored=mirroredPreview;
            Bitmap modelImage=image;
            if(mirrored){android.graphics.Matrix transform=new android.graphics.Matrix();transform.setScale(-1f,1f);modelImage=Bitmap.createBitmap(image,0,0,image.getWidth(),image.getHeight(),transform,false);}
            MPImage mpImage = new BitmapImageBuilder(modelImage).build();
            PoseLandmarkerResult result;
            try { result=model.detectForVideo(mpImage,begin); } finally {mpImage.close();if(modelImage!=image)modelImage.recycle();}
            if (!active || phase==0 || captureToken!=token) return;
            float[][] points=new float[33][3], world=new float[33][4];
            int people=result.landmarks().size();
            if(people==1&&!result.worldLandmarks().isEmpty()) {
                java.util.List<NormalizedLandmark> normalized=result.landmarks().get(0);
                java.util.List<Landmark> spatial=result.worldLandmarks().get(0);
                for(int i=0;i<Math.min(33,Math.min(normalized.size(),spatial.size()));i++) {
                    NormalizedLandmark a=normalized.get(i); Landmark b=spatial.get(i);
                    points[i]=new float[]{a.y(),mirrored?1f-a.x():a.x(),a.visibility().orElse(0f)};
                    world[i]=new float[]{b.x(),b.y(),b.z(),b.visibility().orElse(points[i][2])};
                }
            }
            // PoseLandmarker can report a partially visible or seated person as a pose.
            // Do not send those unstable landmarks as an active dance player.
            boolean validStanding=people==1&&(standingPose(points)||(phase==2&&gameplayPresence(points)));
            if(validStanding){
                if(standingSince==0)standingSince=begin;
                if(begin-standingSince>=220)standingPlayer=true;
            }else{
                standingSince=0;
                standingPlayer=false;
            }
            final boolean playerPresent=standingPlayer&&validStanding;
            int poseState=helpOpen?3:people>1?2:playerPresent?1:0;
            if(!playerPresent){points=new float[33][3];world=new float[33][4];}
            if (active && sender != null) sender.sendPose(begin, points, world,"PHONE",PhonePrefs.phonePid(this),captureToken,poseState,image.getWidth()/(float)Math.max(1,image.getHeight()));
            final float[][] displayedPoints=points;
            final long elapsed=SystemClock.elapsedRealtime()-begin;
            ui.post(() -> {
                if (!active || phase==0 || captureToken!=token) return;
                if(playerPresent)overlay.updatePoints(displayedPoints);else overlay.clearPose();
                if(helpOpen){stableSince=0;return;}
                String connection = sender == null ? "" : sender.hasRecentCameraAck() ? " · 电视已收到动作" : sender.isConnected() ? " · 等待电视确认" : " · 正在连接电视";
                if(phase==1) {
                    String issue=people>1?"仅支持单人，请其他人离开画面":calibrationIssue(displayedPoints);
                    long now=SystemClock.elapsedRealtime();
                    if(issue!=null){stableSince=0;status.setText(issue);if(sender!=null&&now-lastProgressSent>=300){sender.sendCameraProgress(token,0,issue);lastProgressSent=now;}}
                    else {
                        if(stableSince==0)stableSince=now;
                        long progress=Math.min(5000,now-stableSince);
                        status.setText("校准中 · "+(progress/100)+"%"+connection);
                        if(sender!=null&&now-lastProgressSent>=300){sender.sendCameraProgress(token,(int)(progress/50),"保持站位");lastProgressSent=now;}
                        if(progress>=5000 && now-lastReadySent>=1000 && sender!=null && sender.isConnected()) {lastReadySent=now;sender.sendCameraReady(token);}
                    }
                } else status.setText(people>1?"仅支持单人，请其他人离开画面":!playerPresent?"玩家已离开":phase==2?"游戏进行中":phase==4?"暂停 · 使用体感手势":"使用体感手势操作电视");
            });
        } catch (Exception e) { ui.post(() -> status.setText("识别失败："+e.getMessage())); ready=false; }
        finally { image.recycle(); busy=false; }
    }

    private static boolean standingPose(float[][] p){
        int[] torso={11,12,23,24};
        for(int i:torso)if(!visiblePoint(p[i],.55f))return false;
        float shoulders=(p[11][0]+p[12][0])*.5f;
        float hips=(p[23][0]+p[24][0])*.5f;
        if(hips-shoulders<.055f)return false;
        float shoulderWidth=(float)Math.hypot(p[11][1]-p[12][1],p[11][0]-p[12][0]);
        if(shoulderWidth<.025f)return false;
        float foot=0;
        boolean haveLeg=false;
        for(int side=0;side<2;side++){
            int knee=25+side,ankle=27+side;
            if(visiblePoint(p[knee],.45f)&&visiblePoint(p[ankle],.45f)
                    &&p[ankle][0]>hips+.075f&&p[knee][0]>p[23+side][0]+.025f
                    &&p[ankle][0]>p[knee][0]+.020f){
                foot=Math.max(foot,p[ankle][0]);haveLeg=true;
            }
        }
        if(!haveLeg||foot-shoulders<.22f)return false;
        int usable=0;
        for(float[] point:p)if(visiblePoint(point,.45f))usable++;
        return usable>=12;
    }
    private static boolean gameplayPresence(float[][] points) {
        for (int side=0;side<2;side++) {
            float[] shoulder=points[11+side], hip=points[23+side];
            if (!visiblePoint(shoulder,.50f) || !visiblePoint(hip,.48f)
                    || hip[0]-shoulder[0]<.055f) continue;
            float[] knee=points[25+side], ankle=points[27+side], head=points[0];
            if ((visiblePoint(knee,.42f) && knee[0]>hip[0]+.02f)
                    || (visiblePoint(ankle,.42f) && ankle[0]>hip[0]+.06f)
                    || (visiblePoint(head,.50f) && head[0]<shoulder[0]-.02f)) return true;
        }
        return false;
    }

    private static boolean visiblePoint(float[] p,float confidence){
        return p[2]>=confidence&&Float.isFinite(p[0])&&Float.isFinite(p[1])
                &&p[0]>=-.03f&&p[0]<=1.03f&&p[1]>=-.03f&&p[1]<=1.03f;
    }
    private String calibrationIssue(float[][] p) {
        int[] required={0,11,12,23,24,25,26,27,28};
        for(int i:required) if(p[i][2]<.5f) return "请将全身置于画面中";
        for(int i:required) if(p[i][0]<.02f||p[i][0]>.98f||p[i][1]<.02f||p[i][1]>.98f) return "请后退一点，保持全身可见";
        float height=Math.max(p[27][0],p[28][0])-p[0][0];
        if(height>.88f)return "请后退一点";
        if(height<.38f)return "请靠近一点";
        if(Math.abs((p[23][1]+p[24][1])/2-.5f)>.25f)return "请站在画面中央";
        if(Math.abs(p[11][1]-p[12][1])<.06f)return "请正面面对摄像头";
        return null;
    }

}

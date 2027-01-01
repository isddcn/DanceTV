package com.isdd.dtv.controller;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;

import java.util.ArrayDeque;

/** Visualizes the existing pose result without changing the transmitted landmarks. */
public final class PoseAvatarView extends View {
    private static final String PREFS = "camera_avatar";
    private static final String[] SKINS = {"小金人", "流光彩虹", "微光点阵", "隐藏人物", "玫蓝能量", "金色星尘", "固定球阵", "小金人（跟随主题）"};
    private static final int GOLD = 0, RAINBOW = 1, GLOW = 2, HIDDEN = 3, ENERGY = 4, GOLD_DOTS = 5, FIXED = 6, TINTED_GOLD = 7;
    private static final int[] BODY_JOINTS = {0, 11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28};
    private static final int[] TORSO_JOINTS = {11,12,24,23};
    private static final int[] LIMB_JOINTS = {11,13,15,12,14,16,23,25,27,24,26,28};
    private static final long FADE_MS = 300, TRAIL_MS = 550;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path body = new Path(), head = new Path(), limb = new Path(), stroke = new Path(), silhouette = new Path();
    private final Bitmap[] sphereTextures=new Bitmap[120];
    private MicroParticle[] microParticles;
    private float microSpacing;
    private final RectF sphereRect=new RectF();
    private int textureSkin=-1;
    private final boolean demonstration;
    private long demoStart;
    private final int[] rainbowPalette=new int[120];
    private final float[] hsv={0,.82f,1f};
    private Shader backgroundShader;
    private boolean transparentBackground;
    private int previewBackgroundColor;
    private final RectF bounds = new RectF();
    private final ArrayDeque<TrailPoint> trail = new ArrayDeque<>();
    private final PointF[] joints = new PointF[33];
    private final PointF[] target = new PointF[33];
    private final PointF[] displayJoints=new PointF[33];
    private long lastRenderAt;
    private int skin;
    private boolean lightTrail, tracking, hasPose;
    private long lastValidAt;
    private float torsoLength;
    private PointF lastRightHand;
    private long lastTrailAt;

    public PoseAvatarView(Context context) { this(context,false); }
    PoseAvatarView(Context context,boolean demonstration) {
        super(context);
        this.demonstration=demonstration;
        for (int i = 0; i < joints.length; i++) {
            joints[i] = new PointF();
            target[i] = new PointF();
            displayJoints[i]=new PointF();
        }
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        skin = Math.max(GOLD, Math.min(TINTED_GOLD, prefs.getInt("skin", GOLD)));
        lightTrail = prefs.getBoolean("trail", false);
        if(demonstration){skin=GOLD;lightTrail=false;demoStart=SystemClock.elapsedRealtime();}
        for(int i=0;i<rainbowPalette.length;i++){hsv[0]=360f*i/rainbowPalette.length;rainbowPalette[i]=Color.HSVToColor(hsv);}
    }

    public static void showSettings(Context context){showSettings(context,null);}
    public static void showSettings(Context context,Runnable changed) {
        showSettings(context,changed,false);
    }

    public static void showSettings(Context context,Runnable changed,boolean animatedGold) {
        int lastStyle=animatedGold?TINTED_GOLD:FIXED;
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        float density=context.getResources().getDisplayMetrics().density;
        int inset=Math.round(12*density);
        LinearLayout content=new LinearLayout(context);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setPadding(inset,inset,inset,inset);

        android.widget.ScrollView optionsScroll=new android.widget.ScrollView(context);
        LinearLayout options=new LinearLayout(context);
        options.setOrientation(LinearLayout.VERTICAL);
        optionsScroll.addView(options,new android.widget.ScrollView.LayoutParams(-1,-2));
        int windowHeight=context.getResources().getDisplayMetrics().heightPixels;
        int height=Math.min(Math.round(360*density),Math.max(Math.round(140*density),windowHeight*56/100));
        content.addView(optionsScroll,new LinearLayout.LayoutParams(0,height,1.10f));

        android.widget.RadioGroup choices=new android.widget.RadioGroup(context);
        options.addView(choices,new LinearLayout.LayoutParams(-1,-2));
        for(int i=0;i<=lastStyle;i++){
            android.widget.RadioButton choice=new android.widget.RadioButton(context);
            choice.setId(i+1);
            choice.setText(SKINS[i]);
            choices.addView(choice);
        }
        int selected=Math.max(GOLD,Math.min(lastStyle,prefs.getInt("skin",GOLD)));
        choices.check(selected+1);

        PoseAvatarView preview=createSettingsPreview(context,selected);
        LinearLayout.LayoutParams previewParams=new LinearLayout.LayoutParams(0,height,1.35f);
        previewParams.leftMargin=inset;
        content.addView(preview,previewParams);
        choices.setOnCheckedChangeListener((group,id)->{
            preview.skin=Math.max(GOLD,Math.min(lastStyle,id-1));
            preview.invalidate();
        });

        CheckBox trail=new CheckBox(context);
        trail.setText("右手光带");
        trail.setChecked(prefs.getBoolean("trail",false));
        preview.lightTrail=trail.isChecked();
        trail.setOnCheckedChangeListener((v,checked)->{preview.lightTrail=checked;preview.resetTrail();preview.invalidate();});
        options.addView(trail);
        new AlertDialog.Builder(context).setTitle("体感人物设置").setView(content)
                .setNegativeButton("取消",null)
                .setPositiveButton("保存",(dialog,which)->{
                    prefs.edit().putInt("skin",choices.getCheckedRadioButtonId()-1)
                            .putBoolean("trail",trail.isChecked()).apply();
                    if(changed!=null)changed.run();
                }).show();
    }

    public static void initializePadStyle(Context context,boolean legacyFixedGrid){
        SharedPreferences prefs=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE);
        if(!prefs.contains("skin"))prefs.edit().putInt("skin",legacyFixedGrid?FIXED:TINTED_GOLD).apply();
    }

    public static String[] styleLabels(){return SKINS.clone();}

    public static boolean rightHandTrail(Context context){
        return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getBoolean("trail",false);
    }

    public static void saveStyle(Context context,int style,boolean trail){
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
                .putInt("skin",style).putBoolean("trail",trail).apply();
    }

    public static PoseAvatarView createSettingsPreview(Context context,int style){
        PoseAvatarView preview=new PoseAvatarView(context,true);
        preview.previewBackgroundColor=Color.HSVToColor(new float[]{
                java.util.concurrent.ThreadLocalRandom.current().nextInt(360),.34f,.38f});
        preview.updateSettingsPreview(style,rightHandTrail(context));
        return preview;
    }

    public void updateSettingsPreview(int style,boolean trail){
        skin=Math.max(GOLD,Math.min(TINTED_GOLD,style));
        lightTrail=trail;
        resetTrail();
        invalidate();
    }

    public static int selectedStyle(Context context){
        return Math.max(GOLD,Math.min(TINTED_GOLD,context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getInt("skin",GOLD)));
    }
    public static String selectedStyleLabel(Context context){return SKINS[selectedStyle(context)];}
    public boolean isGoldFigure(){return skin==GOLD||skin==TINTED_GOLD;}
    public boolean usesLyricTint(){return skin==TINTED_GOLD||skin==FIXED;}
    public boolean isFixedGrid(){return skin==FIXED;}
    private int hudTint;
    public void setHudTint(int color){hudTint=color;}
    private boolean gameHud;
    public void setGameHud(boolean enabled){gameHud=enabled;}
    public void mirrorPreview(PoseAvatarView source){
        if(source==null)return;
        if(!source.hasPose || source.torsoLength<=0){clearPose();return;}
        if(!hasPose || lastValidAt!=source.lastValidAt){
            torsoLength=getHeight()*.15f;
            float scale=torsoLength/source.torsoLength;
            for(int id:BODY_JOINTS){
                PointF v=source.joints[id];
                joints[id].set(getWidth()*.5f+(v.x-source.getWidth()*.5f)*scale,
                        getHeight()*.5f+(v.y-source.getHeight()*.5f)*scale);
            }

        }
        // Consume the target, not the last rendered frame of another display.
        if(!hasPose)lastRenderAt=0;
        tracking=source.tracking;hasPose=true;lastValidAt=source.lastValidAt;
    }
    public void useTransparentBackground(){transparentBackground=true;}

    public void reloadSettings(){SharedPreferences prefs=getContext().getSharedPreferences(PREFS,Context.MODE_PRIVATE);skin=Math.max(GOLD,Math.min(TINTED_GOLD,prefs.getInt("skin",GOLD)));lightTrail=prefs.getBoolean("trail",false);resetTrail();invalidate();}
    public void clearPose() {
        tracking = hasPose = false;
        torsoLength = 0;lastRenderAt=0;
        resetTrail();
        invalidate();
    }

    public void updatePoints(float[][] points) {
        long now = SystemClock.elapsedRealtime();
        if (getWidth() == 0 || getHeight() == 0) return;
        for (int id : BODY_JOINTS) {
            if (points[id][2] < .45f || !Float.isFinite(points[id][0]) || !Float.isFinite(points[id][1])) {
                loseTracking();
                return;
            }
            target[id].set(points[id][1] * getWidth(), points[id][0] * getHeight());
        }
        PointF shoulders = midpoint(target[11], target[12]);
        PointF hips = midpoint(target[23], target[24]);
        float measured = distance(shoulders, hips);
        if (measured < (transparentBackground?Math.min(dp(14),getHeight()*.075f):dp(14))) { loseTracking(); return; }
        boolean resumed = !tracking;
        if (torsoLength == 0) torsoLength = gameHud?getHeight()*.15f:Math.min(getHeight()*.19f,getWidth()*.275f);
        // Keep a calibrated figure size. Smooth angles and the position of the hip root.
        PointF axis = unit(hips, shoulders);
        PointF across = new PointF(-axis.y,axis.x);
        if(across.x*(target[11].x-target[12].x)+across.y*(target[11].y-target[12].y)<0)across.negate();
        PointF avatarHips=new PointF(getWidth()*.5f+(hips.x-getWidth()*.5f)*2f/3f,getHeight()*.5f+(hips.y-getHeight()*.5f)*2f/3f);
        PointF avatarShoulders = offset(avatarHips, axis, torsoLength);
        PointF leftShoulder = offset(avatarShoulders, across, torsoLength * .30f);
        PointF rightShoulder = offset(avatarShoulders, across, -torsoLength * .30f);
        PointF leftHip = offset(avatarHips, across, torsoLength * .20f);
        PointF rightHip = offset(avatarHips, across, -torsoLength * .20f);
        setJoint(11, leftShoulder, resumed); setJoint(12, rightShoulder, resumed);
        setJoint(23, leftHip, resumed); setJoint(24, rightHip, resumed);
        setJoint(0, offset(avatarShoulders, axis, torsoLength * .52f), resumed);
        chain(11, 13, 15, .66f, .66f, resumed);
        chain(12, 14, 16, .66f, .66f, resumed);
        chain(23, 25, 27, .79f, .79f, resumed);
        chain(24, 26, 28, .79f, .79f, resumed);

        if(resumed){for(int id:BODY_JOINTS)displayJoints[id].set(joints[id]);lastRenderAt=now;}
        tracking = hasPose = true;
        lastValidAt = now;
        if (resumed || !lightTrail) resetTrail();

        invalidate();
    }

    private void setJoint(int id, PointF value, boolean immediate) {
        PointF p = joints[id];
        float blend = immediate ? 1f : .65f;
        p.set(p.x + (value.x - p.x) * blend, p.y + (value.y - p.y) * blend);
    }

    private void chain(int root, int middle, int end, float upper, float lower, boolean immediate) {
        PointF a = unit(target[root], target[middle]);
        PointF b = unit(target[middle], target[end]);
        PointF previousA = unit(joints[root], joints[middle]);
        PointF previousB = unit(joints[middle], joints[end]);
        if (!immediate) {
            a = blendDirection(previousA, a);
            b = blendDirection(previousB, b);
        }
        joints[middle].set(offset(joints[root], a, torsoLength * upper));
        joints[end].set(offset(joints[middle], b, torsoLength * lower));
    }

    private static PointF blendDirection(PointF a, PointF b) {
        PointF mixed = new PointF(a.x * .35f + b.x * .65f, a.y * .35f + b.y * .65f);
        return unit(new PointF(), mixed);
    }

    private void loseTracking() {
        tracking = false;
        resetTrail();
        invalidate();
    }

    private void resetTrail() {
        trail.clear();
        lastRightHand = null;
        lastTrailAt = 0;
    }

    private void updateTrail(PointF hand, long now) {
        while (!trail.isEmpty() && now - trail.peekFirst().time > TRAIL_MS) trail.removeFirst();
        if (lastRightHand == null) {
            lastRightHand = new PointF(hand.x, hand.y);
            lastTrailAt = now;
            return;
        }
        float moved = distance(lastRightHand, hand);
        long elapsed = now - lastTrailAt;
        if (elapsed > 250 || moved > torsoLength * .9f) {
            trail.clear();
            lastRightHand.set(hand);
            lastTrailAt = now;
            return;
        }
        if (elapsed>=34 && moved > Math.max(dp(3), torsoLength * .045f)) {
            if (trail.isEmpty()) trail.add(new TrailPoint(lastRightHand, now));
            trail.add(new TrailPoint(hand, now));
            lastRightHand.set(hand);
            lastTrailAt = now;
            while (trail.size() > 20) trail.removeFirst();
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        microParticles=null;
        if(w>0&&h>0){
            int[] colors=previewBackgroundColor==0
                    ?new int[]{0xff111225,0xff19162c,0xff101122}
                    :new int[]{previewBackgroundColor,blendColor(previewBackgroundColor,0xff14141d,.52f),0xff14141d};
            backgroundShader=new LinearGradient(0,0,w,h,colors,null,Shader.TileMode.CLAMP);
        }
        clearPose();
    }

    @Override protected void onDraw(Canvas canvas) {
        if(demonstration&&getWidth()>0&&getHeight()>0)updatePoints(demoPose(SystemClock.elapsedRealtime()));
        paint.setStyle(Paint.Style.FILL);
        paint.setAlpha(255);
        paint.setShader(backgroundShader);
        if(!transparentBackground)canvas.drawRect(0, 0, getWidth(), getHeight(), paint);
        paint.setShader(null);
        long now = SystemClock.elapsedRealtime();
        long since = now - lastValidAt;
        float alpha = hasPose ? Math.max(0, 1 - Math.max(0, since - 180) / (float) FADE_MS) : 0;
        if (alpha > 0 && skin != HIDDEN) {
            interpolatePose(now);
            buildSilhouette();
            if(isGoldFigure())drawGold(canvas,alpha);
            else drawDotAvatar(canvas,alpha,now);
        }
        if (skin!=HIDDEN && lightTrail && tracking && since < 180) drawTrail(canvas, now);
        if (demonstration || alpha > 0 || !trail.isEmpty()) postInvalidateOnAnimation();
    }

    private float[][] demoPose(long now){
        float[][] result=new float[33][3];
        float t=(now-demoStart)/1000f;
        float size=Math.min(getHeight()*.22f,getWidth()*.25f);
        float x=getWidth()*.5f+size*.09f*(float)Math.sin(t);
        float hipY=getHeight()*.54f+size*.035f*(float)Math.sin(t*2);
        float shoulderY=hipY-size;
        putDemo(result,0,x,shoulderY-size*.52f);
        putDemo(result,11,x-size*.30f,shoulderY);putDemo(result,12,x+size*.30f,shoulderY);
        putDemo(result,23,x-size*.20f,hipY);putDemo(result,24,x+size*.20f,hipY);
        putDemo(result,13,x-size*.75f,shoulderY+size*.43f);
        putDemo(result,15,x-size*.19f,hipY-size*.04f);
        float angle=-.95f+.28f*(float)Math.sin(t*1.7);
        float dx=(float)Math.cos(angle)*size*.66f,dy=(float)Math.sin(angle)*size*.66f;
        putDemo(result,14,x+size*.30f+dx,shoulderY+dy);
        putDemo(result,16,x+size*.30f+dx*2,shoulderY+dy*2);
        float stride=size*.06f*(float)Math.sin(t*1.5);
        putDemo(result,25,x-size*.34f,hipY+size*.77f-stride);
        putDemo(result,26,x+size*.34f,hipY+size*.77f+stride);
        putDemo(result,27,x-size*.37f,hipY+size*1.55f-stride);
        putDemo(result,28,x+size*.37f,hipY+size*1.55f+stride);
        return result;
    }
    private void putDemo(float[][] pose,int index,float x,float y){
        pose[index][0]=y/getHeight();pose[index][1]=x/getWidth();pose[index][2]=1;
    }

    private void buildSilhouette() {
        body.reset();
        body.moveTo(displayJoints[11].x, displayJoints[11].y);
        body.lineTo(displayJoints[12].x, displayJoints[12].y);
        body.lineTo(displayJoints[24].x, displayJoints[24].y);
        body.lineTo(displayJoints[23].x, displayJoints[23].y);
        body.close();
        // The rounded trapezoid and all limb roots share a radius. The root
        // caps coincide with its rounded corners, eliminating protruding joints.
        float limbWidth=torsoLength*.26f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(limbWidth);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        stroke.reset();
        paint.getFillPath(body,stroke);
        body.op(stroke,Path.Op.UNION);
        paint.setStyle(Paint.Style.FILL);
        appendLimb(11,13,15,limbWidth);
        appendLimb(12,14,16,limbWidth);
        appendLimb(23,25,27,limbWidth);
        appendLimb(24,26,28,limbWidth);
        PointF shoulderCenter=midpoint(displayJoints[11],displayJoints[12]);
        PointF hipCenter=midpoint(displayJoints[23],displayJoints[24]);
        displayJoints[0].set(offset(shoulderCenter,unit(hipCenter,shoulderCenter),torsoLength*.52f));
        head.reset();
        head.addCircle(displayJoints[0].x,displayJoints[0].y,torsoLength*.27f,Path.Direction.CW);
        silhouette.set(body);
        silhouette.op(head, Path.Op.UNION);
        silhouette.computeBounds(bounds, true);
    }

    private void appendLimb(int root, int bend, int end, float width) {
        limb.reset();
        limb.moveTo(displayJoints[root].x, displayJoints[root].y);
        limb.lineTo(displayJoints[bend].x, displayJoints[bend].y);
        limb.lineTo(displayJoints[end].x, displayJoints[end].y);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        stroke.reset();
        paint.getFillPath(limb, stroke);
        body.op(stroke, Path.Op.UNION);
        paint.setStyle(Paint.Style.FILL);
    }

    private void interpolatePose(long now){
        float blend=lastRenderAt==0?1f:Math.min(1f,Math.max(.12f,(now-lastRenderAt)/48f));
        for(int id:BODY_JOINTS){
            PointF shown=displayJoints[id],next=joints[id];
            shown.set(shown.x+(next.x-shown.x)*blend,shown.y+(next.y-shown.y)*blend);
        }
        lastRenderAt=now;
    }

    private void drawGround(Canvas canvas,float alpha,int color){
        float footY=Math.max(displayJoints[27].y,displayJoints[28].y)+torsoLength*.14f;
        float footX=(displayJoints[27].x+displayJoints[28].x)/2;
        float radius=Math.max(dp(12),torsoLength*.85f);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new RadialGradient(footX,footY,radius,new int[]{(color&0xffffff)|0x56000000,(color&0xffffff)|0x1a000000,0},null,Shader.TileMode.CLAMP));
        paint.setAlpha((int)(255*alpha));canvas.save();canvas.scale(1,.20f,footX,footY);
        canvas.drawCircle(footX,footY,radius,paint);canvas.restore();paint.setShader(null);
    }

    private void drawGold(Canvas canvas,float alpha){
        boolean tinted=skin==TINTED_GOLD;
        int tint=tinted&&hudTint!=0?hudTint:tinted?rainbowPalette[(int)((SystemClock.elapsedRealtime()-demoStart)/24%rainbowPalette.length)]:0xffffa936;
        drawGround(canvas,alpha,tint);
        paint.setShader(null);paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(Math.max(dp(4),torsoLength*.075f));
        paint.setColor(tinted?tint:0xffeaa12d);paint.setAlpha((int)(30*alpha));canvas.drawPath(silhouette,paint);
        paint.setStrokeWidth(Math.max(dp(2.8f),torsoLength*.045f));
        paint.setColor(tinted?tint:0xffffb83a);paint.setAlpha((int)(65*alpha));canvas.drawPath(silhouette,paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(bounds.left,bounds.top,bounds.right,bounds.bottom,
                tinted?new int[]{blendColor(tint,Color.WHITE,.54f),tint,blendColor(tint,Color.BLACK,.22f),tint}
                        :new int[]{0xffffca59,0xffffaa2a,0xffed830b,0xffffb342},
                new float[]{0,.30f,.72f,1},Shader.TileMode.CLAMP));
        paint.setAlpha((int)(255*alpha));canvas.drawPath(body,paint);
        paint.setShader(new RadialGradient(displayJoints[0].x-torsoLength*.09f,displayJoints[0].y-torsoLength*.10f,
                torsoLength*.43f,tinted?new int[]{blendColor(tint,Color.WHITE,.55f),tint,blendColor(tint,Color.BLACK,.25f)}
                        :new int[]{0xffffd66b,0xffffa32a,0xffe98109},null,Shader.TileMode.CLAMP));
        canvas.drawPath(head,paint);
        paint.setShader(null);paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(dp(1.4f),torsoLength*.023f));
        paint.setColor(tinted?Color.WHITE:0xffffefb9);paint.setAlpha((int)(255*alpha));canvas.drawPath(silhouette,paint);
        paint.setStyle(Paint.Style.FILL);
    }

    private float capsuleDistance(float x,float y,PointF a,PointF b,float radius){
        float vx=b.x-a.x,vy=b.y-a.y;
        float len=vx*vx+vy*vy;
        float t=len<.001f?0:Math.max(0,Math.min(1,((x-a.x)*vx+(y-a.y)*vy)/len));
        return radius-(float)Math.hypot(x-a.x-t*vx,y-a.y-t*vy);
    }
    private float torsoDistance(float x,float y){

        boolean inside=false;
        float distance=Float.MAX_VALUE;
        for(int i=0,j=3;i<4;j=i++){
            PointF a=displayJoints[TORSO_JOINTS[j]],b=displayJoints[TORSO_JOINTS[i]];
            float d=-capsuleDistance(x,y,a,b,0);
            distance=Math.min(distance,d);
            if((a.y>y)!=(b.y>y)&&x<(b.x-a.x)*(y-a.y)/(b.y-a.y)+a.x)inside=!inside;
        }
        return (inside?distance:-distance)+torsoLength*.13f;
    }
    private float silhouetteDistance(float x,float y){
        float half=torsoLength*.13f;
        float d=torsoDistance(x,y);

        for(int i=0;i<LIMB_JOINTS.length;i+=3){
            PointF a=displayJoints[LIMB_JOINTS[i]],b=displayJoints[LIMB_JOINTS[i+1]],c=displayJoints[LIMB_JOINTS[i+2]];
            d=Math.max(d,capsuleDistance(x,y,a,b,half));
            d=Math.max(d,capsuleDistance(x,y,b,c,half));
        }
        return Math.max(d,torsoLength*.27f-(float)Math.hypot(x-displayJoints[0].x,y-displayJoints[0].y));
    }
    private void drawDotAvatar(Canvas canvas,float alpha,long now){
        if(textureSkin!=skin){java.util.Arrays.fill(sphereTextures,null);textureSkin=skin;}
        if(skin==GLOW){drawMicroParticles(canvas,alpha);return;}
        int step=Math.max(3,Math.round(getWidth()/(skin==FIXED?34f:51f)));
        int x0=Math.max(0,(int)(bounds.left-step)/step),y0=Math.max(0,(int)(bounds.top-step)/step);
        int x1=Math.min(getWidth()/step,(int)(bounds.right+step)/step+1);
        int y1=Math.min(getHeight()/step,(int)(bounds.bottom+step)/step+1);
        paint.setShader(null);paint.setStyle(Paint.Style.FILL);paint.setFilterBitmap(true);
        for(int y=y0;y<=y1;y++)for(int x=x0;x<=x1;x++){
            float cx=x*step+step*.5f,cy=y*step+step*.5f;
            float distance=silhouetteDistance(cx,cy);
            if(distance<=0)continue;
            float coverage=Math.min(1,distance/(step*1.35f));
            coverage=coverage*coverage*(3-2*coverage);
            int index=dotIndex(x,y,now);
            float pattern=((x+y)&1)==0?1f:.85f;
            float radius=step*(.07f+.35f*(float)Math.pow(coverage,.80))*pattern;
            float textureRadius=radius*1.38f;
            sphereRect.set(cx-textureRadius,cy-textureRadius,cx+textureRadius,cy+textureRadius);
            // Both size and opacity taper at the silhouette boundary.
            paint.setAlpha((int)(255*alpha*(.14f+.86f*coverage)));
            canvas.drawBitmap(sphereTexture(index),null,sphereRect,paint);
        }
    }
    private static final class MicroParticle {
        final float x,y,radius;
        final int color;
        MicroParticle(float x,float y,float radius,int color){
            this.x=x;this.y=y;this.radius=radius;this.color=color;
        }
    }

    private void prepareMicroParticles(){
        int width=getWidth(),height=getHeight();
        if(width<=0||height<=0)return;
        microSpacing=Math.max(dp(4),width/76f);
        float cell=microSpacing/(float)Math.sqrt(2);
        int columns=(int)Math.ceil(width/cell),rows=(int)Math.ceil(height/cell);
        MicroParticle[] cells=new MicroParticle[columns*rows];
        java.util.ArrayList<MicroParticle> accepted=new java.util.ArrayList<>();
        int wanted=Math.min(6000,Math.max(1,(int)(width*(double)height/(microSpacing*microSpacing)*.48)));
        java.util.Random random=new java.util.Random(0x445456L);
        float spacingSquared=microSpacing*microSpacing;
        // One stable random field for the full display, with a minimum separation
        // so that randomly sized particles do not form distracting clumps.
        for(int attempt=0;attempt<wanted*14&&accepted.size()<wanted;attempt++){
            float x=random.nextFloat()*width,y=random.nextFloat()*height;
            int col=(int)(x/cell),row=(int)(y/cell);
            if(cells[row*columns+col]!=null)continue;
            boolean clear=true;
            for(int j=Math.max(0,row-2);j<=Math.min(rows-1,row+2)&&clear;j++){
                for(int i=Math.max(0,col-2);i<=Math.min(columns-1,col+2);i++){
                    MicroParticle other=cells[j*columns+i];
                    if(other==null)continue;
                    float dx=x-other.x,dy=y-other.y;
                    if(dx*dx+dy*dy<spacingSquared){clear=false;break;}
                }
            }
            if(!clear)continue;
            float radius=microSpacing*(.07f+.25f*random.nextFloat());
            MicroParticle particle=new MicroParticle(x,y,radius,random.nextInt(120));
            cells[row*columns+col]=particle;
            accepted.add(particle);
        }
        microParticles=accepted.toArray(new MicroParticle[0]);
    }

    private void drawMicroParticles(Canvas canvas,float alpha){
        if(microParticles==null)prepareMicroParticles();
        if(microParticles==null)return;
        paint.setShader(null);paint.setStyle(Paint.Style.FILL);paint.setFilterBitmap(true);
        for(MicroParticle particle:microParticles){
            if(!bounds.contains(particle.x,particle.y))continue;
            float distance=silhouetteDistance(particle.x,particle.y);
            if(distance<=0)continue;
            float coverage=Math.min(1,distance/(microSpacing*.85f));
            coverage=coverage*coverage*(3-2*coverage);
            float radius=particle.radius*(.32f+.68f*coverage)*1.55f;
            sphereRect.set(particle.x-radius,particle.y-radius,particle.x+radius,particle.y+radius);
            paint.setAlpha((int)(255*alpha*coverage));
            canvas.drawBitmap(sphereTexture(particle.color),null,sphereRect,paint);
        }
    }

    private int dotIndex(int x,int y,long now){
        if(skin==ENERGY||skin==GOLD_DOTS){
            float t=.5f+.5f*(float)Math.sin(x*.10+y*.15-now/1150.0);
            return Math.min(119,(int)(t*119));
        }
        if(skin==FIXED)return (x+y)%2;
        return Math.floorMod((int)(now/50)+y*3+x*2,120);
    }
    private int dotColor(int index){
        float t=index/119f;
        if(skin==ENERGY)return Color.rgb(Math.round(65+190*t),Math.round(218-110*t),Math.round(255-74*t));
        if(skin==GOLD_DOTS)return Color.rgb(255,Math.round(191+45*t),Math.round(75+70*t));
        if(skin==FIXED)return index==0?0xffad91ff:0xff50e7ff;
        if(skin==GLOW)return Color.rgb(Math.round(169+53*t),Math.round(191+50*(1-t)),255);
        return blendColor(rainbowPalette[index],Color.WHITE,.23f);
    }
    private Bitmap sphereTexture(int index){
        if(sphereTextures[index]!=null)return sphereTextures[index];
        int color=dotColor(index);
        Bitmap bitmap=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(bitmap);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        int bright=blendColor(color,Color.WHITE,.45f);
        // A continuous luminance and alpha ramp, without an opaque hard disc.
        int[] colors={blendColor(bright,Color.WHITE,.65f),bright,color,
                (color&0xffffff)|0x60000000,(color&0xffffff)|0x18000000,color&0xffffff};
        float[] positions=skin==GLOW?new float[]{0,.18f,.32f,.54f,.78f,1}
                :new float[]{0,.26f,.50f,.73f,.91f,1};
        p.setShader(new RadialGradient(32,32,32,colors,positions,Shader.TileMode.CLAMP));
        c.drawCircle(32,32,32,p);
        if(skin!=GLOW){
            p.setShader(new RadialGradient(25,23,15,new int[]{0xbfffffff,0x26ffffff,0x00ffffff},
                    new float[]{0,.50f,1},Shader.TileMode.CLAMP));
            c.drawCircle(25,23,15,p);
        }
        sphereTextures[index]=bitmap;
        return bitmap;
    }
    private int blendColor(int a,int b,float t){
        return Color.rgb(Math.round(Color.red(a)+(Color.red(b)-Color.red(a))*t),
                Math.round(Color.green(a)+(Color.green(b)-Color.green(a))*t),
                Math.round(Color.blue(a)+(Color.blue(b)-Color.blue(a))*t));
    }

    private final Path ribbonSegment=new Path();
    private void drawTrail(Canvas canvas, long now) {
        PointF hand=displayJoints[16];
        updateTrail(hand,now);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        TrailPoint prior=null;
        int band=-1;float x=0,y=0;
        ribbonSegment.rewind();
        for(TrailPoint point:trail){
            if(prior==null)ribbonSegment.moveTo(point.x,point.y);
            else{
                int next=Math.min(2,(int)((now-prior.time)*3/TRAIL_MS));
                if(band>=0&&next!=band){
                    drawRibbon(canvas,band);
                    ribbonSegment.rewind();
                    ribbonSegment.moveTo(x,y);
                }
                band=next;
                x=(prior.x+point.x)*.5f;y=(prior.y+point.y)*.5f;
                ribbonSegment.quadTo(prior.x,prior.y,x,y);
            }
            prior=point;
        }
        if(prior!=null){
            ribbonSegment.quadTo(prior.x,prior.y,hand.x,hand.y);
            drawRibbon(canvas,Math.max(0,band));
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xffffb53a);
        paint.setAlpha(100);
        canvas.drawCircle(hand.x, hand.y, dp(8), paint);
        paint.setColor(0xfffff2b1);
        paint.setAlpha(255);
        canvas.drawCircle(hand.x, hand.y, dp(3.5f), paint);
    }

    private void drawRibbon(Canvas canvas,int band){
        float life=band==0?1f:band==1?.56f:.20f;
        paint.setStrokeWidth(dp(14*life+1));
        paint.setColor(0xffff9c24);
        paint.setAlpha((int)(120*life));
        canvas.drawPath(ribbonSegment,paint);
        paint.setStrokeWidth(dp(5*life+1));
        paint.setColor(0xfffff5ba);
        paint.setAlpha((int)(235*life));
        canvas.drawPath(ribbonSegment,paint);
    }

    private float dp(float value) { return value * (gameHud?getHeight()/460f:getResources().getDisplayMetrics().density); }
    private static float distance(PointF a, PointF b) { return (float)Math.hypot(b.x-a.x, b.y-a.y); }
    private static PointF midpoint(PointF a, PointF b) { return new PointF((a.x+b.x)/2, (a.y+b.y)/2); }
    private static PointF unit(PointF a, PointF b) {
        float length = distance(a,b);
        return length < .001f ? new PointF(0, -1) : new PointF((b.x-a.x)/length, (b.y-a.y)/length);
    }
    private static PointF offset(PointF p, PointF dir, float length) {
        return new PointF(p.x+dir.x*length, p.y+dir.y*length);
    }
    private static final class TrailPoint {
        final float x, y;
        final long time;
        TrailPoint(PointF p, long time) { x=p.x; y=p.y; this.time=time; }
    }
}

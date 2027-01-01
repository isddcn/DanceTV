package com.isdd.dtv.camera;

import android.view.KeyEvent;

/** Single-player menu gestures; all positions use the preview's normalized coordinates. */
public final class CameraMenuGestures {
    public interface Listener {
        void key(int code, int action);
        void progress(String text, int percent);
        default void reserved(){}
        default void state(String message){}
    }

    private static final int NONE = -1, RESERVED = 1003;
    private static final long COMBO_HOLD_MS = 3000, COMBO_WINDOW_MS = 150, FRAME_TIMEOUT_MS = 350;
    private final Listener listener;
    private final Hand left = new Hand(), right = new Hand();
    private int held = NONE, combo = NONE;
    private long comboSince, lastFrame, bothSince, heldSince, lastRepeat;
    private boolean comboLocked, requiresNeutral=true;
    private float centerX, centerY, scale,lastLx,lastLy,lastRx,lastRy;
    private long leftMotionAt,rightMotionAt;
    private boolean previousHands;

    public CameraMenuGestures(Listener listener) { this.listener = listener; }

    public void reset() {
        release();
        left.reset(); right.reset();
        combo = NONE; comboSince = bothSince = lastFrame = 0;
        comboLocked = false; requiresNeutral=true;
        scale = 0;previousHands=false;leftMotionAt=rightMotionAt=0;
        listener.progress("", 0);
    }

    public void expiry(long now) {
        if (lastFrame != 0 && now-lastFrame > FRAME_TIMEOUT_MS) reset();
    }

    public void update(float[][] p, long now) { update(p,now,1f); }
    public void update(float[][] p, long now,float aspect) {
        float verticalScale=1f/Math.max(.25f,Math.min(2f,aspect));
        if (lastFrame != 0 && now-lastFrame > FRAME_TIMEOUT_MS) reset();
        lastFrame = now;
        for (int joint : new int[]{0,11,12,13,14,15,16,23,24}) {
            if (p[joint][2] < .62f) { reset(); listener.state("关节点不清晰，请正面站立"); return; }
        }
        float width = (float)Math.hypot(p[11][1]-p[12][1],(p[11][0]-p[12][0])*verticalScale);
        if (width < .045f) { reset(); listener.state("距离太远，请靠近"); return; }
        float sx=(p[11][1]+p[12][1])/2, sy=(p[11][0]+p[12][0])/2;
        centerX = scale == 0 ? sx : centerX*.75f+sx*.25f;
        centerY = scale == 0 ? sy : centerY*.75f+sy*.25f;
        scale = scale == 0 ? width : scale*.75f+width*.25f;
        // The anatomical right shoulder determines which screen direction is the player's right.
        float rightSign = p[12][1] >= p[11][1] ? 1 : -1;
        float lx=(p[15][1]-centerX)*rightSign/scale, ly=(p[15][0]-centerY)*verticalScale/scale;
        float rx=(p[16][1]-centerX)*rightSign/scale, ry=(p[16][0]-centerY)*verticalScale/scale;
        if(requiresNeutral){if(ly>.85f&&ry>.85f)requiresNeutral=false;else{listener.state("请先自然放下双手");return;}}
        if(previousHands){
            if(Math.hypot(lx-lastLx,ly-lastLy)>.12f)leftMotionAt=now;
            if(Math.hypot(rx-lastRx,ry-lastRy)>.12f)rightMotionAt=now;
        }
        previousHands=true;lastLx=lx;lastLy=ly;lastRx=rx;lastRy=ry;
        float headY=(p[0][0]-centerY)*verticalScale/scale;
        boolean high=ly<headY-.12f && ry<headY-.12f;
        boolean crossed=lx>.12f && rx<-.12f && ly>-.15f && ry>-.15f && ly<1.1f && ry<1.1f
                && p[13][2]>=.62f && p[14][2]>=.62f
                && (p[13][1]-centerX)*rightSign < 0 && (p[14][1]-centerX)*rightSign > 0;
        int candidate=high?KeyEvent.KEYCODE_DPAD_CENTER:crossed?KeyEvent.KEYCODE_BACK:NONE;
        boolean bothMoving=leftMotionAt>0&&rightMotionAt>0&&now-leftMotionAt<=COMBO_WINDOW_MS&&now-rightMotionAt<=COMBO_WINDOW_MS;
        if (candidate != NONE) {
            release(); left.reset(); right.reset();
            if (comboLocked) return;
            if (combo != candidate) { combo=candidate; comboSince=now; }
            int progress=(int)Math.min(100,(now-comboSince)*100/COMBO_HOLD_MS);
            listener.progress(candidate==KeyEvent.KEYCODE_BACK?"双手交叉":"双手举高",progress);
            if(progress==100){comboLocked=true; pulse(candidate); listener.progress("",0);}
            return;
        }
        if (combo != NONE) { combo=NONE; comboSince=0; listener.progress("",0); }
        if (comboLocked) {
            if (ly>1.0f && ry>1.0f) { comboLocked=false; left.reset(); right.reset(); }
            return;
        }
        if (bothMoving) {
            if (bothSince==0) { bothSince=now;release();left.reset();right.reset(); }
            listener.state("双手动作识别中");
            return;
        }
        if(bothSince!=0){
            if(now-bothSince<COMBO_WINDOW_MS)return;
            bothSince=0;left.reset();right.reset();
        }
        int r=right.update(rx,ry,true,now);
        int l=left.update(lx,ly,false,now);
        if(r==NONE&&l==NONE){if(right.armed||left.armed)listener.state("手势已准备，请滑动手臂");else listener.state("单人已识别 · 抬手到准备区");}
        if (held!=NONE && (r!=held || l!=NONE)) release();
        if (l!=NONE) { if(l!=RESERVED)pulse(l);else listener.reserved(); }
        else if (r!=NONE && held==NONE) {
            held=r;heldSince=lastRepeat=now;
            listener.key(r,1);
        } else if(r==held&&held!=NONE&&now-heldSince>=500){
            long period=now-heldSince<1500?200:now-heldSince<3000?100:67;
            if(now-lastRepeat>=period){lastRepeat=now;listener.key(held,1);}
        }
    }

    private void pulse(int key) { listener.key(key,1);listener.key(key,0); }
    private void release() { if(held!=NONE){listener.key(held,0);held=NONE;} }

    private static final class Hand {
        float startX,startY;
        boolean armed,locked;
        int direction=NONE;
        long armedAt;
        public void reset(){armed=locked=false;direction=NONE;armedAt=0;}
        int update(float x,float y,boolean right,long now){
            float side=right?1:-1;
            boolean prepared=Math.abs(x-side*.72f)<.48f && y>-.2f && y<.8f;
            if (locked) {
                if(prepared){reset();armed=true;armedAt=now;startX=x;startY=y;return NONE;}
                if(right && direction!=NONE) {
                    float dx=x-startX,dy=y-startY;
                    boolean still=direction==KeyEvent.KEYCODE_DPAD_UP?dy<-.55f:
                            direction==KeyEvent.KEYCODE_DPAD_DOWN?dy>.55f:
                            direction==KeyEvent.KEYCODE_DPAD_RIGHT?dx>.55f:dx<-.55f;
                    if(still)return direction;
                    direction=NONE;
                }
                return NONE;
            }
            if(!armed){
                if(prepared){armed=true;startX=x;startY=y;armedAt=now;}
                return NONE;
            }
            if(prepared){startX=x;startY=y;armedAt=now;return NONE;}
            float dx=x-startX,dy=y-startY,ax=Math.abs(dx),ay=Math.abs(dy);
            if(now-armedAt>850 || y>1.9f){reset();return NONE;}
            if(Math.max(ax,ay)<.65f || Math.min(ax,ay)>.58f*Math.max(ax,ay))return NONE;
            if(dy>.65f && y>1.65f){reset();return NONE;}
            int key;
            if(right)key=ax>ay?(dx>0?KeyEvent.KEYCODE_DPAD_RIGHT:KeyEvent.KEYCODE_DPAD_LEFT)
                    :(dy>0?KeyEvent.KEYCODE_DPAD_DOWN:KeyEvent.KEYCODE_DPAD_UP);
            else key=ax>ay?(dx>0?1002:1001)
                    :(dy>0?RESERVED:1000);
            locked=true;direction=key;
            return key;
        }
    }
}

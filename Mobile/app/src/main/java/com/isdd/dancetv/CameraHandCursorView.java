package com.isdd.dancetv;

import android.content.Context;
import com.isdd.dtv.camera.CameraPointerGestures;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/** Two tiny cached glow textures. Tracking, trails and click feedback only draw on the TV UI. */
final class CameraHandCursorView extends View {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final RectF dest=new RectF();
    private final Path controlIcon=new Path();
    static final int LEFT_HAND_COLOR = 0xffff3355, RIGHT_HAND_COLOR = 0xff00bfff;
    private final Hand left = new Hand(LEFT_HAND_COLOR), right = new Hand(RIGHT_HAND_COLOR);
    private long clickAt;
    private int controlMask,activeRegion,dwellPercent,redPercent;
    private boolean ringOpen;
    private int controlAccent=0xffc2185b;
    private String leftLabel="",rightLabel="",upLabel="",downLabel="",backLabel="";
    void controls(int mask,int region,String l,String r,String u,String d,String back,int accent){
        controlAccent=accent|0xff000000;controlMask=mask;activeRegion=region;leftLabel=l;rightLabel=r;upLabel=u;downLabel=d;backLabel=back;invalidate();
    }
    void region(int value){activeRegion=value;invalidate();}
    void redRing(boolean visible,int progress){ringOpen=visible;redPercent=progress;invalidate();}
    void dwell(int value){dwellPercent=value;invalidate();}

    private float clickX,clickY;
    CameraHandCursorView(Context context){
        super(context);setClickable(false);setFocusable(false);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    void update(float lx,float ly,float rx,float ry,boolean lv,boolean rv){
        long now=SystemClock.elapsedRealtime();
        if(lv){
            right.disappear();
            dwellPercent=0;
            clickAt=0;
        }else if(rv){
            left.disappear();
        }
        left.update(lx,ly,lv,now);
        right.update(rx,ry,rv,now);
        invalidate();
    }
    void lost(){controlMask=activeRegion=dwellPercent=redPercent=0;ringOpen=false;long now=SystemClock.elapsedRealtime();left.hide(now);right.hide(now);invalidate();}
    float blueX(){return right.shownX;}
    float blueY(){return right.shownY;}
    void click(float x,float y){clickX=x;clickY=y;clickAt=SystemClock.elapsedRealtime();invalidate();}
    @Override protected void onDraw(Canvas c){
        long now=SystemClock.elapsedRealtime();
        float radius=Math.max(15,getHeight()*22f/1080f);
        if(left.visible&&ringOpen&&controlMask!=0)drawControls(c);
        boolean anim=draw(c,left,radius,now)|draw(c,right,radius,now);
        if(left.visible&&ringOpen&&redPercent>0)drawDwellRing(c,left,radius,redPercent,now,lighten(controlAccent,.75f));
        if(right.visible&&dwellPercent>0){
            float x=right.displayX(now)*getWidth(),y=right.displayY(now)*getHeight(),r=radius*1.65f;
            paint.setShader(null);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(Math.max(3,radius*.18f));
            paint.setColor(0x99777777);c.drawCircle(x,y,r,paint);
            paint.setColor(0xffb7f8ff);dest.set(x-r,y-r,x+r,y+r);
            c.drawArc(dest,-90,360f*dwellPercent/100,false,paint);paint.setStyle(Paint.Style.FILL);
        }
        if(clickAt!=0&&now-clickAt<300){
            float t=(now-clickAt)/300f;
            paint.setShader(null);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(Math.max(2,radius*.13f));
            paint.setColor(Color.WHITE);paint.setAlpha((int)(245*(1-t)));
            c.drawCircle(clickX*getWidth(),clickY*getHeight(),radius*(1.2f+1.9f*t),paint);
            paint.setStyle(Paint.Style.FILL);anim=true;
        }
        if(anim)postInvalidateOnAnimation();
    }
    private void drawDwellRing(Canvas c,Hand hand,float radius,int progress,long now,int color){
        float x=hand.displayX(now)*getWidth(),y=hand.displayY(now)*getHeight(),r=radius*1.65f;
        paint.setShader(null);paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(3,radius*.18f));
        paint.setColor(0x99777777);c.drawCircle(x,y,r,paint);
        paint.setColor(color);dest.set(x-r,y-r,x+r,y+r);
        c.drawArc(dest,-90,360f*progress/100,false,paint);paint.setStyle(Paint.Style.FILL);
    }
    private void drawControls(Canvas c){
        float width=getWidth(),height=getHeight();
        if(height<=0)return;
        float aspect=width/height;
        float ring=CameraPointerGestures.RING_RADIUS*height;
        float radius=CameraPointerGestures.BUTTON_RADIUS*height;
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2,height*.004f));
        paint.setColor((controlAccent&0x00ffffff)|0x99000000);
        c.drawCircle(width/2,height/2,ring,paint);
        paint.setStrokeWidth(Math.max(1,height*.0015f));
        paint.setColor((lighten(controlAccent,.55f)&0x00ffffff)|0x55000000);
        c.drawCircle(width/2,height/2,ring+height*.006f,paint);
        for(int region=1;region<=16;region*=2){
            if((controlMask&region)==0)continue;
            float x=CameraPointerGestures.centerX(region,aspect)*width;
            float y=CameraPointerGestures.centerY(region)*height;
            boolean active=region==activeRegion;
            paint.setStyle(Paint.Style.FILL);
            int fill=active?lighten(controlAccent,.24f):controlAccent;
            paint.setColor(fill);
            c.drawCircle(x,y,radius,paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(2,height*.003f));
            paint.setColor(active?lighten(controlAccent,.80f):lighten(controlAccent,.40f));
            c.drawCircle(x,y,radius,paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(legibleText(fill));
            paint.setTextAlign(Paint.Align.CENTER);
            drawControlIcon(c,region,x,y-radius*.19f,radius*.43f);
            String label=region==1?upLabel:region==2?downLabel:region==4?leftLabel:region==8?rightLabel:backLabel;
            paint.setTextSize(radius*.31f);
            float labelWidth=paint.measureText(label);
            if(labelWidth>radius*1.7f)paint.setTextSize(paint.getTextSize()*radius*1.7f/labelWidth);
            c.drawText(label,x,y+radius*.39f-(paint.ascent()+paint.descent())/2,paint);
        }
        paint.setTextAlign(Paint.Align.LEFT);
    }
    private void drawControlIcon(Canvas canvas,int region,float x,float y,float size){
        canvas.save();
        canvas.translate(x,y);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(2,size*.15f));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        controlIcon.reset();
        if(region==CameraPointerGestures.BACK){
            controlIcon.moveTo(size*.72f,-size*.58f);
            controlIcon.lineTo(size*.72f,-size*.13f);
            controlIcon.quadTo(size*.72f,size*.32f,size*.23f,size*.32f);
            controlIcon.lineTo(-size*.72f,size*.32f);
            controlIcon.moveTo(-size*.27f,-size*.10f);
            controlIcon.lineTo(-size*.72f,size*.32f);
            controlIcon.lineTo(-size*.27f,size*.74f);
        }else{
            float degrees=region==CameraPointerGestures.UP?-90:region==CameraPointerGestures.DOWN?90:
                    region==CameraPointerGestures.LEFT?180:0;
            canvas.rotate(degrees);
            controlIcon.moveTo(-size*.76f,0);
            controlIcon.lineTo(size*.76f,0);
            controlIcon.moveTo(size*.28f,-size*.46f);
            controlIcon.lineTo(size*.76f,0);
            controlIcon.lineTo(size*.28f,size*.46f);
        }
        canvas.drawPath(controlIcon,paint);
        canvas.restore();
        paint.setStyle(Paint.Style.FILL);
    }
    private static int lighten(int color,float amount){
        return Color.rgb(Math.round(Color.red(color)+(255-Color.red(color))*amount),
                Math.round(Color.green(color)+(255-Color.green(color))*amount),
                Math.round(Color.blue(color)+(255-Color.blue(color))*amount));
    }
    private static int legibleText(int color){
        float luminance=.299f*Color.red(color)+.587f*Color.green(color)+.114f*Color.blue(color);
        return luminance>150?Color.BLACK:Color.WHITE;
    }
    private boolean draw(Canvas c,Hand h,float radius,long now){
        long age=now-h.seen;
        float opacity=h.visible?1:Math.max(0,1-age/300f);
        if(h.seen==0||opacity<=0)return false;
        boolean moving=h.advance(now);
        float tail=Math.max(0,1-(now-h.trailAt)/45f);
        if(h.visible&&tail>0)drawDot(c,h.texture,h.trailX,h.trailY,radius*.60f,opacity*tail*.16f);
        drawDot(c,h.texture,h.displayX(now),h.displayY(now),radius,opacity);
        return !h.visible||moving||tail>0;
    }
    private void drawDot(Canvas c,Bitmap image,float x,float y,float radius,float a){
        float r=radius*1.68f,cx=x*getWidth(),cy=y*getHeight();
        dest.set(cx-r,cy-r,cx+r,cy+r);paint.setShader(null);paint.setAlpha((int)(255*a));
        c.drawBitmap(image,null,dest,paint);
    }
    private static final Bitmap START_ICON = new Hand(RIGHT_HAND_COLOR).texture;

    static CharSequence startLabel(String label) {
        android.text.SpannableString text = new android.text.SpannableString("\ufffc\u2009" + label);
        text.setSpan(new android.text.style.ReplacementSpan() {
            final Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);
            final android.graphics.RectF bounds = new android.graphics.RectF();
            public int getSize(Paint paint, CharSequence t, int start, int end, Paint.FontMetricsInt fm) {
                return Math.round(paint.getTextSize() * 1.6f);
            }
            public void draw(Canvas c, CharSequence t, int start, int end, float x,
                             int top, int y, int bottom, Paint paint) {
                float size = getSize(paint,t,start,end,null);
                float mid = y + (paint.ascent()+paint.descent()) * .5f;
                bounds.set(x,mid-size/2,x+size,mid+size/2);
                c.drawBitmap(START_ICON,null,bounds,filter);
            }
        }, 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }

    private static final class Hand {
        final Bitmap texture;
        float x,y,shownX,shownY,vx,vy,trailX,trailY;
        boolean visible;
        long seen,renderAt,trailAt;
        Hand(int color){
            texture=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888);
            Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new RadialGradient(32,32,32,new int[]{Color.WHITE,color,color,
                    (color&0x00ffffff)|0x26000000,0x00ffffff},new float[]{0,.28f,.56f,.78f,1},Shader.TileMode.CLAMP));
            new Canvas(texture).drawCircle(32,32,32,p);
        }
        float displayX(long now){return shownX;}
        float displayY(long now){return shownY;}
        void hide(long now){if(visible){visible=false;seen=now;vx=vy=0;trailAt=0;}}
        void disappear(){visible=false;seen=0;vx=vy=0;trailAt=0;}
        void update(float nx,float ny,boolean present,long now){
            if(!present){hide(now);return;}
            if(!visible){
                x=shownX=nx;y=shownY=ny;vx=vy=0;seen=renderAt=now;trailAt=0;visible=true;
                return;
            }
            // Keep render position and velocity continuous as new camera samples arrive.
            advance(now);
            x=nx;y=ny;seen=now;
        }
        boolean advance(long now){
            if(!visible||renderAt==0)return false;
            float dt=Math.max(0,Math.min(.05f,(now-renderAt)/1000f));
            renderAt=now;
            float dx=shownX-x,dy=shownY-y;
            if(Math.abs(dx)+Math.abs(dy)<.00035f && Math.abs(vx)+Math.abs(vy)<.008f){
                shownX=x;shownY=y;vx=vy=0;
                return false;
            }
            // Keep velocity continuous when a new camera sample changes the target.
            float damping=24f;
            float decay=(float)Math.exp(-damping*dt);
            float ax=vx+damping*dx,ay=vy+damping*dy;
            float oldX=shownX,oldY=shownY;
            shownX=Math.max(0f,Math.min(1f,x+(dx+ax*dt)*decay));
            shownY=Math.max(0f,Math.min(1f,y+(dy+ay*dt)*decay));
            vx=(vx-damping*ax*dt)*decay;
            vy=(vy-damping*ay*dt)*decay;
            if(Math.hypot(shownX-oldX,shownY-oldY)>.012f){trailX=oldX;trailY=oldY;trailAt=now;}
            return true;
        }
    }
}

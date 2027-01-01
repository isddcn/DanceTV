package com.isdd.dancetv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayDeque;

/** Live diagnostic panel uses the same TV-side recognizer as the game. */
final class CameraGestureTestView extends LinearLayout {
    private static final int[] KEYS={19,20,1000,1001,23,4};
    private static final String[] LABELS={"左手上滑","左手下滑","左手左滑 · 功能1","左手右滑 · 功能2","左手点击","双手交叉"};
    private final TextView[] tiles=new TextView[KEYS.length];
    private final TextView statistics,events;
    private final PosePreview preview;
    private final ArrayDeque<String> log=new ArrayDeque<>();
    private int held=-1,repeat,frames;
    private long fpsStart,latency;
    private float fps;
    private float confidence;
    private String status="等待体感端连接";

    CameraGestureTestView(Context context) {
        super(context);
        setOrientation(VERTICAL);
        statistics=label(16);
        addView(statistics,new LayoutParams(-1,-2));
        LinearLayout body=new LinearLayout(context);
        body.setOrientation(HORIZONTAL);
        preview=new PosePreview(context);
        body.addView(preview,new LayoutParams(0,-1,1));
        LinearLayout keys=new LinearLayout(context);
        keys.setOrientation(VERTICAL);
        for(int row=0;row<3;row++){
            LinearLayout pair=new LinearLayout(context);
            for(int col=0;col<2;col++){
                int i=row*2+col;
                TextView key=label(15);
                key.setGravity(android.view.Gravity.CENTER);
                key.setText(LABELS[i]);key.setBackgroundColor(0xff30294b);
                LayoutParams lp=new LayoutParams(0,-1,1);lp.setMargins(dp(4),dp(4),dp(4),dp(4));
                pair.addView(key,lp);
                tiles[i]=key;
            }
            keys.addView(pair,new LayoutParams(-1,0,1));
        }
        body.addView(keys,new LayoutParams(0,-1,2));
        addView(body,new LayoutParams(-1,0,1));
        events=label(13);events.setMaxLines(4);
        addView(events,new LayoutParams(-1,-2));
        refresh();
    }

    void pose(float[][] data,int state,long received,long sampled){
        latency=Math.max(0,received-sampled);
        preview.points=data;preview.invalidate();
        long now=SystemClock.elapsedRealtime();
        if(fpsStart==0)fpsStart=now;
        frames++;
        if(now-fpsStart>=1000){fps=frames*1000f/(now-fpsStart);frames=0;fpsStart=now;}
        float sum=0;for(float[] p:data)sum+=p[2];confidence=sum/data.length;
        status=state==2?"多人 · 已停止":state==1?"单人识别":"人体丢失";
        refresh();
    }

    void progress(String text,int percent){
        if(!text.isEmpty())status=text+" "+percent+"%";
        refresh();
    }

    void key(int key,int action){
        if(action==1){
            repeat=held==key?repeat+1:1;held=key;

        }else if(held==key)held=-1;
        for(int i=0;i<KEYS.length;i++)if(KEYS[i]==key){
            tiles[i].setBackgroundColor(action==1?0xff1c925d:0xff30294b);
            log.addLast(LABELS[i]+(action==1?" ↓":" ↑")+(repeat>1?"  ×"+repeat:""));
            while(log.size()>4)log.removeFirst();
            if(action==0){
                final TextView tile=tiles[i];
                tile.setBackgroundColor(0xff435b77);
                tile.postDelayed(()->{if(held!=key)tile.setBackgroundColor(0xff30294b);},350);
            }
            break;
        }
        refresh();
    }

    void clear(){
        held=-1;repeat=0;log.clear();preview.points=null;preview.invalidate();
        for(TextView tile:tiles)tile.setBackgroundColor(0xff30294b);
        refresh();
    }

    private void refresh(){
        statistics.setText(String.format(java.util.Locale.US,"%s   ·   %.1f FPS   ·   置信度 %.0f%%   ·   延迟 %d ms   ·   连发 %d    双手保持 3 秒",status,fps,confidence*100,latency,repeat));
        events.setText(android.text.TextUtils.join("  |  ",log));
    }
    private TextView label(int size){TextView t=new TextView(getContext());t.setTextColor(Color.WHITE);t.setTextSize(size);t.setPadding(dp(8),dp(5),dp(8),dp(5));return t;}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private static final class PosePreview extends View {
        float[][] points;
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        PosePreview(Context c){super(c);}
        @Override protected void onDraw(Canvas c){
            c.drawColor(0xff161a33);
            if(points==null)return;
            // Fixed preparation guides and visible landmark confidence are for diagnostics only.
            paint.setColor(0xff52627e);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(2);
            c.drawRect(getWidth()*.12f,getHeight()*.08f,getWidth()*.88f,getHeight()*.92f,paint);
            paint.setStyle(Paint.Style.FILL);
            for(float[] p:points)if(p[2]>=.5f){paint.setColor(p[2]>=.7f?0xfff7bf46:0xffef805a);c.drawCircle(p[1]*getWidth(),p[0]*getHeight(),5,paint);}
        }
    }
}

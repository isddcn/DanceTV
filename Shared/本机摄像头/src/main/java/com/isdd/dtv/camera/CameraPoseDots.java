package com.isdd.dtv.camera;

import android.graphics.Canvas;
import android.graphics.Paint;

/** Draws a fixed grid sampled against a rounded, neckless pose silhouette. */
public final class CameraPoseDots {
    private static final int COLS=17, ROWS=21;
    private static final int[][] LIMBS={{11,13},{13,15},{12,14},{14,16},{23,25},{25,27},{24,26},{26,28}};
    private final float[] intensity=new float[COLS*ROWS];
    private final float[] x=new float[33],y=new float[33];
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);

    public void update(float[][] points){
        java.util.Arrays.fill(intensity,0);
        if(points==null)return;
        float center=(points[23][1]+points[24][1])*.5f;
        float top=points[0][0]-.07f;
        float height=Math.max(.45f,Math.max(points[27][0],points[28][0])-top+.025f);
        for(int i=0;i<points.length;i++){
            x[i]=.5f+(points[i][1]-center)/height;
            y[i]=.12f+.82f*(points[i][0]-top)/height;
        }
        for(int row=0;row<ROWS;row++)for(int col=0;col<COLS;col++){
            float px=(col+.5f)/COLS,py=(row+.5f)/ROWS;
            float d=points[0][2]>.4f?(float)Math.hypot(px-x[0],py-y[0]+.035f)-.068f:1f;
            if(points[11][2]>.35f&&points[12][2]>.35f&&points[23][2]>.35f&&points[24][2]>.35f){
                float shoulders=(y[11]+y[12])*.5f, hips=(y[23]+y[24])*.5f;
                float f=Math.max(0,Math.min(1,(py-shoulders)/Math.max(.05f,hips-shoulders)));
                float left=Math.min(x[11],x[12])*(1-f)+Math.min(x[23],x[24])*f;
                float right=Math.max(x[11],x[12])*(1-f)+Math.max(x[23],x[24])*f;
                d=Math.min(d,Math.max(Math.max(left-px,px-right),Math.max(shoulders-py,py-hips))-.025f);
            }
            for(int l=0;l<LIMBS.length;l++){
                int a=LIMBS[l][0],b=LIMBS[l][1];
                if(points[a][2]<.34f||points[b][2]<.34f)continue;
                float dx=x[b]-x[a],dy=y[b]-y[a];
                float t=Math.max(0,Math.min(1,((px-x[a])*dx+(py-y[a])*dy)/Math.max(.0001f,dx*dx+dy*dy)));
                d=Math.min(d,(float)Math.hypot(px-x[a]-dx*t,py-y[a]-dy*t)-(l<4?.036f:.042f));
            }
            intensity[row*COLS+col]=Math.max(0,Math.min(1,(-d+.017f)/.052f));
        }
    }

    public void draw(Canvas canvas,float left,float top,float width,float height,int color){
        float cell=Math.min(width/COLS,height/ROWS);
        paint.setColor(color);
        for(int row=0;row<ROWS;row++)for(int col=0;col<COLS;col++){
            float value=intensity[row*COLS+col];
            if(value<.10f)continue;
            float x=left+(col+.5f)*width/COLS,y=top+(row+.5f)*height/ROWS;
            float radius=cell*(.14f+.23f*value);
            paint.setAlpha((int)(60*value));
            canvas.drawCircle(x,y,radius*1.45f,paint);
            paint.setAlpha((int)(225*value));
            canvas.drawCircle(x,y,radius,paint);
        }
    }
}

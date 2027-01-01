package com.isdd.dtv.camera;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.CornerPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;

/** A single rounded silhouette. The shoulder and hip seams are inside the union. */
public final class CameraPoseFigure {
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shapePaint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape=new Path(), part=new Path(), outline=new Path();
    private final float[] x=new float[33],y=new float[33];
    private int tint;
    private LinearGradient fill;

    public CameraPoseFigure(){
        shapePaint.setStrokeCap(Paint.Cap.ROUND);
        shapePaint.setStrokeJoin(Paint.Join.ROUND);
    }

    public void update(float[][] points){
        shape.reset();
        if(points==null||!visible(points,11,12,23,24))return;
        float center=(points[23][1]+points[24][1])*.5f;
        float span=Math.max(.12f,(points[23][0]+points[24][0]-points[11][0]-points[12][0])*.5f);
        float top=(points[11][0]+points[12][0])*.5f-span*.64f;
        for(int i=0;i<points.length;i++){
            x[i]=.5f+.29f*(points[i][1]-center)/span;
            y[i]=.14f+.26f*(points[i][0]-top)/span;
        }
        int left=x[11]<x[12]?11:12,right=23-left;
        int leftHip=left+12,rightHip=right+12;
        float topY=(y[left]+y[right])*.5f;
        float bottomY=(y[leftHip]+y[rightHip])*.5f;
        float topCenter=(x[left]+x[right])*.5f;
        float bottomCenter=(x[leftHip]+x[rightHip])*.5f;
        float shoulderWidth=Math.max(.095f,Math.abs(x[left]-x[right])*.5f+.022f);
        float hipWidth=Math.min(shoulderWidth*.81f,Math.max(.052f,Math.abs(x[leftHip]-x[rightHip])*.5f+.017f));

        part.reset();
        part.moveTo(topCenter-shoulderWidth,topY);
        part.lineTo(topCenter+shoulderWidth,topY);
        part.lineTo(bottomCenter+hipWidth,bottomY);
        part.lineTo(bottomCenter-hipWidth,bottomY);
        part.close();
        shapePaint.setStyle(Paint.Style.FILL);
        shapePaint.setPathEffect(new CornerPathEffect(.034f));
        shapePaint.getFillPath(part,shape);

        limb(points,left,left+2,left+4,topCenter-shoulderWidth*.74f,topY+.044f,.071f);
        limb(points,right,right+2,right+4,topCenter+shoulderWidth*.74f,topY+.044f,.071f);
        limb(points,leftHip,leftHip+2,leftHip+4,bottomCenter-hipWidth*.67f,bottomY-.048f,.081f);
        limb(points,rightHip,rightHip+2,rightHip+4,bottomCenter+hipWidth*.67f,bottomY-.048f,.081f);
        if(visible(points,0)){
            float headX=Math.max(topCenter-.11f,Math.min(topCenter+.11f,x[0]));
            // The gap above the shoulders stays open. There is no neck connector.
            shape.addCircle(headX,Math.min(topY-.074f,y[0]+.035f),.053f,Path.Direction.CW);
        }
    }

    private void limb(float[][] points,int source,int joint,int end,float startX,float startY,float width){
        if(!visible(points,joint,end))return;
        part.reset();
        part.moveTo(startX,startY);
        part.quadTo(x[source],y[source],x[joint],y[joint]);
        part.lineTo(x[end],y[end]);
        shapePaint.setStyle(Paint.Style.STROKE);
        shapePaint.setStrokeWidth(width);
        shapePaint.setPathEffect(null);
        shapePaint.getFillPath(part,outline);
        shape.op(outline,Path.Op.UNION);
    }

    private static boolean visible(float[][] points,int... indices){
        for(int i:indices)if(points[i][2]<.40f)return false;
        return true;
    }

    public void draw(Canvas canvas,float left,float top,float width,float height,int color){
        if(shape.isEmpty())return;
        if(fill==null||tint!=color){
            tint=color;
            int highlight=Color.rgb((Color.red(color)+255)/2,(Color.green(color)+255)/2,(Color.blue(color)+255)/2);
            fill=new LinearGradient(.15f,.2f,.9f,.9f,highlight,color,Shader.TileMode.CLAMP);
        }
        int restore=canvas.save();
        canvas.translate(left,top);
        canvas.scale(width,height);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(.021f);
        paint.setColor(color);
        paint.setAlpha(64);
        canvas.drawPath(shape,paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(fill);
        paint.setAlpha(238);
        canvas.drawPath(shape,paint);
        paint.setShader(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(.008f);
        paint.setColor(Color.WHITE);
        paint.setAlpha(174);
        canvas.drawPath(shape,paint);
        canvas.restoreToCount(restore);
    }
}

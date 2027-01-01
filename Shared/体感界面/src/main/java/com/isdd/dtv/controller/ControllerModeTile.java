package com.isdd.dtv.controller;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

public final class ControllerModeTile extends LinearLayout {
    final TextView caption;
    public ControllerModeTile(Context c,String name,int color,int icon){
        super(c);setOrientation(VERTICAL);setGravity(Gravity.CENTER);setClickable(true);setFocusable(true);
        GradientDrawable bg=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{color,darken(color)});
        bg.setCornerRadius(dp(16));bg.setStroke(dp(1),0x38ffffff);setBackground(bg);
        setPadding(dp(5),dp(10),dp(5),dp(10));
        addView(new Icon(c,icon),new LayoutParams(dp(38),dp(38)));
        TextView text=new TextView(c);text.setGravity(Gravity.CENTER);text.setTextColor(Color.WHITE);text.setTextSize(16);text.setText(name);text.setTypeface(null,android.graphics.Typeface.BOLD);
        LayoutParams lp=new LayoutParams(-1,-2);lp.topMargin=dp(6);addView(text,lp);
        caption=new TextView(c);caption.setGravity(Gravity.CENTER);caption.setTextSize(11);caption.setTextColor(0xddffffff);caption.setVisibility(GONE);addView(caption,new LayoutParams(-1,-2));
    }
    public void caption(String s){caption.setText(s);caption.setVisibility(s.isEmpty()?GONE:VISIBLE);}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private static int darken(int c){return Color.rgb((int)(Color.red(c)*.76),(int)(Color.green(c)*.76),(int)(Color.blue(c)*.76));}
    private static final class Icon extends View {
        final int type;final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Icon(Context c,int type){super(c);this.type=type;}
        protected void onDraw(Canvas c){
            c.save();c.scale(getWidth()/48f,getHeight()/48f);p.setColor(Color.WHITE);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2.8f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
            switch(type){
                case 0:c.drawRoundRect(12,3,36,45,5,5,p);c.drawLine(21,8,27,8,p);c.drawLine(20,40,28,40,p);break;
                case 1:c.drawRoundRect(4,14,44,39,5,5,p);c.drawCircle(24,26,8,p);c.drawLine(14,14,18,8,p);c.drawLine(18,8,30,8,p);c.drawLine(30,8,34,14,p);break;
                case 2:c.drawRoundRect(5,4,20,44,8,8,p);c.drawRoundRect(28,4,43,44,8,8,p);c.drawCircle(12.5f,15,4,p);c.drawCircle(35.5f,33,4,p);c.drawLine(9,28,16,28,p);c.drawLine(12.5f,24.5f,12.5f,31.5f,p);c.drawCircle(35.5f,13,3,p);break;
                case 3:c.drawCircle(24,15,9,p);c.drawRoundRect(8,28,40,44,8,8,p);break;
                case 4:Path h=new Path();h.moveTo(24,43);h.cubicTo(13,34,3,25,3,16);h.cubicTo(3,5,18,3,24,13);h.cubicTo(30,3,45,5,45,16);h.cubicTo(45,25,35,34,24,43);c.drawPath(h,p);c.drawLine(8,24,16,24,p);c.drawLine(16,24,21,16,p);c.drawLine(21,16,27,30,p);c.drawLine(27,30,32,24,p);c.drawLine(32,24,40,24,p);break;
                case 6:c.drawRoundRect(4,7,44,34,4,4,p);c.drawLine(24,34,24,42,p);c.drawLine(15,42,33,42,p);break;
                case 8:c.drawRoundRect(2,8,46,40,5,5,p);c.drawLine(13,24,34,24,p);c.drawLine(27,17,34,24,p);c.drawLine(27,31,34,24,p);break;
                case 7:c.drawCircle(24,24,8,p);c.drawCircle(24,24,17,p);for(int i=0;i<8;i++){c.rotate(45,24,24);c.drawLine(24,3,24,7,p);}break;
                case 5:c.drawArc(8,8,40,40,-48,276,false,p);c.drawLine(24,3,24,24,p);break;
            }
            c.restore();
        }
    }
}

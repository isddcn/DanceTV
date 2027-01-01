package com.isdd.dancetv;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.*;
import java.util.function.Function;

/** Portrait casting surface. The host owns the display, audio calibration and game clock. */
final class PhoneCastPanel extends LinearLayout {
    final TextView display,output,audio;
    static final String CAST_HINT="小米手机直连小米电视时，可能出现延迟增大或游戏卡顿。请先打开小米电视的投屏功能，选择「其他安卓手机或 Windows 笔记本投屏」，再用手机连接。";
    final Button start,boundary,calibrate,disconnect,back;
    final Button[] modes=new Button[3];
    private final Function<String,String> translate;
    PhoneCastPanel(Context context,boolean connected,Function<String,String> tr){
        super(context);translate=tr;
        setOrientation(VERTICAL);setBackgroundColor(0xff12121a);
        setPadding(px(18),px(20),px(18),px(14));
        TextView title=label(this,tr.apply("独立投屏"),25,0xffffffff);
        title.setTypeface(null,1);
        ScrollView scroll=new ScrollView(context);
        addView(scroll,new LayoutParams(-1,0,1));
        LinearLayout stack=new LinearLayout(context);
        stack.setOrientation(VERTICAL);scroll.addView(stack);
        LinearLayout card=new LinearLayout(context);
        card.setOrientation(VERTICAL);card.setGravity(Gravity.CENTER);
        card.setBackground(surface(0xff203650));card.setPadding(px(14),px(16),px(14),px(20));
        stack.addView(card,space());
        ImageView logo=new ImageView(context);logo.setImageResource(R.drawable.mobile_launcher);
        card.addView(logo,new LayoutParams(px(60),px(60)));
        display=label(card,"",16,0xffe2f7ff);display.setGravity(Gravity.CENTER);
        if(!connected){
            label(stack,tr.apply(CAST_HINT),16,0xffbfc6df);
            start=key(stack,"启动独立投屏",0xff167d70);
            boundary=calibrate=disconnect=null;output=audio=null;
        }else{
            start=null;
            label(stack,tr.apply("系统实际输出"),16,0xffbfc6df);
            LinearLayout group=new LinearLayout(context);
            stack.addView(group,space());
            for(int i=0;i<3;i++){
                Button b=button("",0xff33426c);
                LayoutParams lp=new LayoutParams(0,px(52),1);
                if(i>0)lp.leftMargin=px(8);
                group.addView(b,lp);modes[i]=b;
            }
            output=label(stack,"",14,0xffbfc6df);
            boundary=key(stack,"显示电视边框测试",0xff304764);
            audio=label(stack,"",16,0xff8ae5d7);
            calibrate=key(stack,"自动校准音画同步",0xff315baa);
            disconnect=key(stack,"退出独立投屏",0xff76324e);
        }
        back=key(this,"返回",0xff36354e);
    }
    private int px(int v){return Math.round(v*getResources().getDisplayMetrics().density);}
    private LayoutParams space(){LayoutParams lp=new LayoutParams(-1,-2);lp.topMargin=px(12);return lp;}
    private GradientDrawable surface(int color){
        GradientDrawable bg=new GradientDrawable();bg.setColor(color);bg.setCornerRadius(px(16));return bg;
    }
    private TextView label(LinearLayout box,String text,int sp,int color){
        TextView label=new TextView(getContext());label.setText(text);label.setTextColor(color);
        label.setTextSize(sp);label.setLineSpacing(px(3),1);box.addView(label,space());return label;
    }
    private Button button(String text,int color){
        Button b=new Button(getContext());b.setAllCaps(false);b.setText(translate.apply(text));
        b.setPadding(px(6),px(12),px(6),px(12));b.setTextSize(16);b.setMinHeight(px(54));
        b.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled},{}},new int[]{0x77ffffff,0xffffffff}));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44ffffff),surface(color),null));return b;
    }
    private Button key(LinearLayout box,String text,int color){
        Button b=button(text,color);box.addView(b,space());return b;
    }
}

package com.isdd.dancetv;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.TextView;
import android.widget.ImageView;
import android.widget.CheckBox;
import android.view.View;
import com.isdd.dancephone.BridgeService;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import com.isdd.dtv.controller.ControllerModeTile;

/** Portrait controls for the mobile edition. The game is hosted by the PAD activity on an external screen. */
public final class PhoneModeHomeActivity extends Activity {
    static final String EXTRA_LABELS = "mobile_home_labels";
    static final String EXTRA_ACTION = "mobile_home_action";
    static final String CAST = "cast", PROFILES = "profiles", HEART = "heart",
            SETTINGS = "settings", TABLET = "tablet";

    static final String[] SETTINGS_ACTIONS={"library","decoder","interface","online","logs","clear"};
    private boolean inSettings;
    private boolean other;
    private void targetSwitch(LinearLayout header) {
        android.widget.FrameLayout track=new android.widget.FrameLayout(this);
        header.addView(track,dp(104),dp(40));
        android.graphics.drawable.GradientDrawable base=new android.graphics.drawable.GradientDrawable();
        base.setCornerRadius(dp(20));base.setColor(0xff25283b);base.setStroke(dp(1),0xff40465e);
        track.setBackground(base);
        android.view.View thumb=new android.view.View(this);
        android.graphics.drawable.GradientDrawable active=new android.graphics.drawable.GradientDrawable();
        active.setColor(0xff396ede);active.setCornerRadius(dp(17));thumb.setBackground(active);
        android.widget.FrameLayout.LayoutParams pos=new android.widget.FrameLayout.LayoutParams(dp(49),dp(34));
        pos.setMargins(dp(3),dp(3),0,0);track.addView(thumb,pos);
        thumb.setTranslationX(other?dp(49):0);
        LinearLayout group=new LinearLayout(this);group.setGravity(Gravity.CENTER);
        track.addView(group,-1,-1);
        TextView[] tabs={new TextView(this),new TextView(this)};
        Runnable refresh=()->{
            refreshAddress();
            thumb.animate().translationX(other?dp(49):0).setDuration(175).start();
            for(int i=0;i<2;i++){
                boolean selected=other==(i==1);
                tabs[i].setSelected(selected);
                tabs[i].setTextColor(selected?0xffffffff:0xffb7bfd6);
            }
        };
        for(int i=0;i<2;i++){
            tabs[i].setText(i==0?"本机":"其他");tabs[i].setTextSize(14);
            tabs[i].setGravity(Gravity.CENTER);group.addView(tabs[i],dp(49),dp(40));
        }
        tabs[0].setOnClickListener(v->{other=false;refresh.run();});
        tabs[1].setOnClickListener(v->{
            android.widget.EditText ip=new android.widget.EditText(this);
            ip.setSingleLine();ip.setHint("设备 IP 地址");
            ip.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
            android.content.SharedPreferences prefs=getSharedPreferences("dancephone",MODE_PRIVATE);
            ip.setText(prefs.getString("tv_ip",""));ip.setSelection(ip.length());
            android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(this)
                .setTitle("连接其他设备 · 同一局域网").setView(ip).setNegativeButton("取消",null)
                .setPositiveButton("确定",null).show();
            dialog.setOnDismissListener(ignored->refresh.run());
            dialog.getButton(-1).setOnClickListener(ok->{
                String host=ip.getText().toString().trim();
                if(!android.util.Patterns.IP_ADDRESS.matcher(host).matches()||host.startsWith("127.")||host.contains(":")||host.equals("0.0.0.0")){
                    ip.setError("请输入设备的 IPv4 地址");return;
                }
                prefs.edit().putString("tv_ip",host).apply();other=true;refresh.run();dialog.dismiss();
            });
        });
        android.view.View.OnTouchListener drag=new android.view.View.OnTouchListener(){
            float origin,initial;
            boolean moved;
            public boolean onTouch(android.view.View v,android.view.MotionEvent e){
                float x=e.getRawX();
                switch(e.getActionMasked()){
                    case android.view.MotionEvent.ACTION_DOWN:
                        thumb.animate().cancel();origin=x;initial=thumb.getTranslationX();moved=false;return true;
                    case android.view.MotionEvent.ACTION_MOVE:
                        if(Math.abs(x-origin)>dp(4))moved=true;
                        if(moved)thumb.setTranslationX(Math.max(0,Math.min(dp(49),initial+x-origin)));
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                        if(!moved)v.performClick();
                        else if(thumb.getTranslationX()<dp(24))tabs[0].performClick();
                        else if(!other)tabs[1].performClick();
                        else refresh.run();
                        return true;
                    case android.view.MotionEvent.ACTION_CANCEL:refresh.run();return true;
                }
                return false;
            }
        };
        for(TextView tab:tabs)tab.setOnTouchListener(drag);
        refresh.run();
    }
    private android.view.View homeView;
    private void settings(){
        String[] names=getIntent().getStringArrayExtra("phone_settings");
        if(names==null||names.length!=SETTINGS_ACTIONS.length+2)return;
        inSettings=true;
        ScrollView sc=new ScrollView(this);
        sc.setBackgroundColor(0xff12121a);
        LinearLayout menu=new LinearLayout(this);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setPadding(dp(18),dp(20),dp(18),dp(20));
        sc.addView(menu);
        android.widget.TextView title=new android.widget.TextView(this);
        title.setText(names[0]);title.setTextSize(25);title.setTextColor(0xffffffff);
        title.setTypeface(null,android.graphics.Typeface.BOLD);
        menu.addView(title);
        for(int i=0;i<=SETTINGS_ACTIONS.length;i++){
            final int index=i;
            Button key=new Button(this);
            key.setText(names[i+1]);key.setTextColor(0xffffffff);key.setTextSize(17);
            key.setAllCaps(false);key.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            key.setPadding(dp(20),dp(14),dp(20),dp(14));
            android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(dp(16));bg.setColor(i==SETTINGS_ACTIONS.length?0xff315baa:0xff302d4b);
            key.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x44ffffff),bg,null));
            key.setOnClickListener(v->{if(index==SETTINGS_ACTIONS.length)onBackPressed();else choose(SETTINGS_ACTIONS[index]);});
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
            lp.topMargin=dp(12);menu.addView(key,lp);
        }
        setContentView(sc);
    }
    @Override public void onBackPressed(){
        if(inSettings){inSettings=false;setContentView(homeView);return;}
        if(getIntent().getBooleanExtra("cast_active",false)){choose(CAST);return;}
        super.onBackPressed();
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(0xff12121a);
        getWindow().setNavigationBarColor(0xff12121a);
        String[] labels = getIntent().getStringArrayExtra(EXTRA_LABELS);
        if (labels == null || labels.length != 8) {
            finish();
            return;
        }
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xff12121a);
        page.setPadding(dp(16), dp(14), dp(16), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(grid, new ScrollView.LayoutParams(-1, -2));
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout header=row(grid);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(6),dp(4),dp(6),dp(16));
        ImageView logo=new ImageView(this);
        logo.setImageResource(R.drawable.mobile_launcher);
        header.addView(logo,new LinearLayout.LayoutParams(dp(64),dp(64)));
        LinearLayout info=new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(dp(14),0,0,0);
        header.addView(info,new LinearLayout.LayoutParams(0,-2,1));
        other=savedInstanceState!=null && savedInstanceState.getBoolean("other");targetSwitch(header);
        TextView brand=new TextView(this);
        brand.setText(getApplicationInfo().loadLabel(getPackageManager()));
        brand.setTextSize(20);brand.setTextColor(0xffffffff);brand.setTypeface(null,1);
        info.addView(brand);
        address=new TextView(this);address.setTextSize(15);address.setTextColor(0xff7ae4ef);
        info.addView(address);
        TextView version=new TextView(this);
        version.setText(getIntent().getStringExtra("version_label")+"  "+BuildConfig.VERSION_NAME);
        version.setTextSize(13);version.setTextColor(0xffb5b7d0);info.addView(version);
        LinearLayout row = row(grid);
        tile(row, labels[0], 0xff315baa, 0, () -> openController("PHONE"));
        tile(row, labels[1], 0xff7944bc, 1, () -> openController("CAMERA"));
        row = row(grid);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            tile(row, labels[2], 0xff168570, 2, () -> openController("PAD"));
        }
        tile(row, labels[3], 0xff24647e, 6, () -> choose(CAST));
        row = row(grid);
        tile(row, labels[4], 0xffb26b27, 3, () -> openController("PROFILES"));
        heartTile=tile(row, labels[5], 0xffa92c60, 4, () -> openController("HEART"));

        row = row(grid);
        tile(row, labels[6], 0xff486184, 7, this::settings);
        tile(row, labels[7], 0xff985032, 8, () -> choose(TABLET));
        CheckBox saver=new CheckBox(this);
        saver.setText(getIntent().getStringExtra("saver_label"));
        saver.setTextSize(14);saver.setTextColor(0xffdedff1);
        android.content.SharedPreferences prefs=getSharedPreferences("dancephone",MODE_PRIVATE);
        saver.setChecked(prefs.getBoolean("force_saver",true));
        saver.setOnCheckedChangeListener((b,on)->prefs.edit().putBoolean("force_saver",on).apply());
        grid.addView(saver);
        Button exit=new Button(this);
        exit.setAllCaps(false);exit.setText(getIntent().getStringExtra("exit_label"));
        exit.setTextSize(16);exit.setTextColor(0xffffbacb);
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xff35212f);bg.setCornerRadius(dp(16));
        exit.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x33ffffff),bg,null));
        exit.setOnClickListener(v->choose("exit"));
        LinearLayout.LayoutParams bottom=new LinearLayout.LayoutParams(-1,dp(50));
        bottom.setMargins(dp(4),dp(6),dp(4),dp(4));
        grid.addView(exit,bottom);
        homeView=page;
        setContentView(page);
        if(getIntent().getBooleanExtra("open_settings",false))settings();
    }

    private TextView address;
    private void refreshAddress(){
        if(address==null)return;
        String ip=other ? getSharedPreferences("dancephone",MODE_PRIVATE).getString("tv_ip","")
                        : CrashLogServer.localIp(this);
        boolean connected=other && ip!=null && !ip.isEmpty() && BridgeService.isConnectedToTv()
                && ip.equals(BridgeService.connectedIp());
        String label=getIntent().getStringExtra(!other?"local_ip_label":connected?"connected_label":"offline_label");
        if(label==null)label=!other?"本机IP":connected?"已连接":"未连接";
        address.setTextColor(other?0xffffca62:0xff7ae4ef);
        address.setText(label+"  "+(ip==null||ip.isEmpty()?"—":ip));
    }
    private ControllerModeTile heartTile;
    private final Runnable updateHome=new Runnable(){
        public void run(){
            if(address==null||isFinishing())return;
            refreshAddress();
            heartTile.caption(BridgeService.hrStatusText());
            getWindow().getDecorView().postDelayed(this,5000);
        }
    };
    @Override protected void onSaveInstanceState(android.os.Bundle state){
        super.onSaveInstanceState(state);state.putBoolean("other",other);
    }
    @Override protected void onResume(){
        BridgeService.setRemoteTarget(false);
        super.onResume();
        if(homeView!=null){getWindow().getDecorView().removeCallbacks(updateHome);updateHome.run();}
    }
    @Override protected void onPause(){
        if(homeView!=null)getWindow().getDecorView().removeCallbacks(updateHome);
        super.onPause();
    }
    private LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        row.setBaselineAligned(false);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private LinearLayout.LayoutParams cell(int height) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, height, 1);
        lp.setMargins(dp(4), dp(5), dp(4), dp(5));
        return lp;
    }

    private ControllerModeTile tile(LinearLayout row, String label, int color, int icon, Runnable click) {
        ControllerModeTile tile = new ControllerModeTile(this, label, color, icon);
        tile.setOnClickListener(v -> click.run());
        row.addView(tile, cell(dp(106)));
        return tile;
    }

    private void openController(String mode) {
        if (!other && !mode.equals("PROFILES") && !mode.equals("HEART") && !getIntent().getBooleanExtra("cast_active",false)) {
            android.widget.Toast.makeText(this,getIntent().getStringExtra("cast_hint"),android.widget.Toast.LENGTH_SHORT).show();
            choose(CAST);
            return;
        }
        startActivityForResult(new Intent(this, com.isdd.dancephone.MainActivity.class)
                .putExtra("external_controller",other).putExtra(com.isdd.dancephone.MainActivity.EXTRA_EMBEDDED_MODE, mode), 45);
    }

    @Override protected void onDestroy(){
        if(isFinishing())finishActivity(45);
        super.onDestroy();
    }

    private void choose(String action) {
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_ACTION, action));
        finish();
    }

    private int dp(int amount) {
        return Math.round(amount * getResources().getDisplayMetrics().density);
    }
}

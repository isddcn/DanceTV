package com.isdd.dancetv;
import android.content.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.util.*;
import android.util.AtomicFile;

final class HomeFeed {
    private static final String WARNING="舞动TV为开源程序，包括所有的游戏相关文件，不可以有何盈利与收费行为！如果您的程序或文件通过收费取得，找购买平台举报并退款！";
    private final Context ctx;
    private final SharedPreferences prefs;
    private volatile JSONObject data=new JSONObject();
    private volatile boolean online,checked;
    private volatile Bitmap image,logo;
    private volatile boolean busy;
    private long last;
    private Runnable changed;
    private TextView ticker,description;
    private ImageView banner;
    HomeFeed(Context context){
        ctx=context.getApplicationContext();
        prefs=ctx.getSharedPreferences("home_feed_local",0);
        if(!BuildConfig.PUBLIC_EDITION)try{data=new JSONObject(prefs.getString("feed","{}"));}catch(Exception ignored){}
    }
    Bitmap logo(){return logo;}
    void syncLocalLibrary(File root){
        if(root==null||!online||logo==null||BuildConfig.PUBLIC_EDITION)return;
        try{
            String hash=data.optString("logo");
            if(!hash.matches("[0-9a-f]{64}"))return;
            File local=new File(root,"list/verlogo/dtv.png");
            if(!local.getCanonicalPath().startsWith(root.getCanonicalPath()+File.separator))return;
            AtomicFile dest=new AtomicFile(local);
            if(local.isFile()&&hash.equals(sha(dest.readFully())))return;
            byte[] bytes=new AtomicFile(new File(ctx.getFilesDir(),"list/verlogo/dtv.png")).readFully();
            if(!hash.equals(sha(bytes)))return;
            local.getParentFile().mkdirs();
            FileOutputStream out=dest.startWrite();
            try{out.write(bytes);dest.finishWrite(out);}catch(IOException e){dest.failWrite(out);throw e;}
        }catch(Exception ignored){/* 只读曲库仍使用应用本地副本 */ }
    }
    String hint(){
        JSONArray a=data.optJSONArray("loadingHints");
        return a==null||a.length()==0?"":a.optString(new Random().nextInt(a.length()),"");
    }
    private static String sha(byte[] b)throws Exception{
        StringBuilder s=new StringBuilder();
        for(byte x:java.security.MessageDigest.getInstance("SHA-256").digest(b))s.append(String.format(Locale.ROOT,"%02x",x&255));
        return s.toString();
    }
    private Bitmap asset(String kind,String hash)throws Exception{
        if(!hash.matches("[0-9a-f]{64}"))return null;
        File file=new File(ctx.getFilesDir(),kind.equals("logo")?"list/verlogo/dtv.png":"home/intro.img");
        AtomicFile a=new AtomicFile(file);
        byte[] bytes=null;
        try{bytes=a.readFully();}catch(IOException ignored){}
        boolean update=bytes==null||!hash.equals(sha(bytes));
        if(update){
            if(kind.equals("logo")){
                String path=data.optString("unknown_version_image_url");
                if(!path.matches("/[a-zA-Z0-9_/-]*/default[.]php[?]action=version_unknown_image&v=[A-Za-z0-9_-]+"))throw new IOException("默认图片路径无效");
                bytes=ScoreApi.siteImage(path);
            }else bytes=ScoreApi.homeAsset(kind,hash);
            if(bytes==null||bytes.length==0||bytes.length>2097152)throw new IOException("图片不可用");
            if(!hash.equals(sha(bytes)))throw new IOException("图片校验失败");
        }
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
        if(o.outWidth<=0||o.outHeight<=0||o.outWidth>2048||o.outHeight>2048)throw new IOException("图片尺寸无效");
        Bitmap bp=BitmapFactory.decodeByteArray(bytes,0,bytes.length);
        if(bp==null)throw new IOException("无法解码图片");
        if(update){
            file.getParentFile().mkdirs();
            FileOutputStream f=a.startWrite();
            try{f.write(bytes);a.finishWrite(f);}catch(IOException e){a.failWrite(f);throw e;}
        }
        return bp;
    }
    void refresh(Runnable callback){
        if(BuildConfig.PUBLIC_EDITION)return;
        changed=callback;
        long now=android.os.SystemClock.elapsedRealtime();
        if(busy||(last>0&&now-last<(online?300000:30000)))return;
        last=now;busy=true;
        new Thread(()->{
            try{

                JSONObject next=ScoreApi.homeFeed();
                next.getJSONArray("messages");next.getJSONArray("loadingHints");next.getString("logo");
                online=true;
                String old=data.optString("image");
                data=next;prefs.edit().putString("feed",next.toString()).apply();
                if(!old.equals(next.optString("image")))image=null;
                try{logo=asset("logo",next.getString("logo"));}catch(Exception ignored){}
                try{image=asset("image",next.optString("image"));}catch(Exception ignored){}
            }catch(Exception e){online=false;}
            finally{
                if(logo==null){
                    try{
                        byte[] saved=new AtomicFile(new File(ctx.getFilesDir(),"list/verlogo/dtv.png")).readFully();
                        logo=BitmapFactory.decodeByteArray(saved,0,saved.length);
                    }catch(Exception ignored){}
                }
                checked=true;busy=false;
                new android.os.Handler(android.os.Looper.getMainLooper()).post(()->{
                    if(changed!=null)changed.run();
                    render();
                });
            }
        },"home-feed").start();
    }
    void bind(TextView line,TextView intro,ImageView pic){
        if(ticker!=null){stopLine(ticker);ticker.removeCallbacks(poll);}
        schedule=null;ticker=line;description=intro;banner=pic;
        line.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(r-l!=or-ol)render();});
        line.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View v){render();v.postDelayed(poll,30000);}
            public void onViewDetachedFromWindow(View v){v.removeCallbacks(poll);stopLine(v);if(v==ticker){ticker=null;description=null;banner=null;}}
        });
        render();
    }
    private final Runnable poll=new Runnable(){public void run(){
        if(ticker==null||!ticker.isAttachedToWindow())return;
        try{
            android.net.ConnectivityManager cm=(android.net.ConnectivityManager)ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            android.net.NetworkInfo net=cm.getActiveNetworkInfo();
            if((net==null||!net.isConnected())&&online){online=false;last=0;render();}
        }catch(Exception ignored){}
        refresh(changed);ticker.postDelayed(this,30000);
    }};
    private final ArrayList<String> lines=new ArrayList<>();
    private final ArrayList<Integer> delays=new ArrayList<>();
    private static final long TICKER_FADE_MS=300L;
    private int pos;
    private String schedule;
    private final Runnable fadeOut=()->{
        final TextView line=ticker;
        if(line==null||!line.isAttachedToWindow())return;
        line.animate().alpha(0f).setDuration(TICKER_FADE_MS).withEndAction(()->{
            if(ticker==line&&line.isAttachedToWindow())queueNext(line);
        }).start();
    };
    private void queueNext(TextView v){v.removeCallbacks(step);v.post(step);}
    private final Runnable step=new Runnable(){public void run(){
        final TextView line=ticker;
        if(line==null||lines.isEmpty()||!line.isAttachedToWindow())return;
        final long holdMs=delays.get(pos)*1000L;
        line.setText(lines.get(pos));line.setAlpha(0f);
        pos=(pos+1)%lines.size();
        line.animate().alpha(1f).setDuration(TICKER_FADE_MS).withEndAction(()->{
            if(ticker==line&&line.isAttachedToWindow())line.postDelayed(fadeOut,holdMs);
        }).start();
    }};
    private void stopLine(View v){
        v.removeCallbacks(step);v.removeCallbacks(fadeOut);v.animate().cancel();
    }
    private void render(){
        if(ticker==null)return;
        boolean show=online&&!BuildConfig.PUBLIC_EDITION;
        String intro=BuildConfig.PUBLIC_EDITION?"":show?data.optString("intro"):checked?WARNING:"";
        boolean pic=show&&image!=null;
        banner.setImageBitmap(pic?image:null);banner.setVisibility(pic?View.VISIBLE:View.GONE);
        description.setText(intro);description.setVisibility(!pic&&!intro.isEmpty()?View.VISIBLE:View.GONE);

        JSONArray msgs=show?data.optJSONArray("messages"):null;
        int w=ticker.getWidth()-ticker.getPaddingLeft()-ticker.getPaddingRight()-4;
        if(!ticker.isAttachedToWindow())return;
        String key=w+"|"+String.valueOf(msgs);
        if(key.equals(schedule))return;
        schedule=key;
        stopLine(ticker);ticker.setText("");lines.clear();delays.clear();pos=0;
        if(msgs==null||w<=0)return;
        for(int i=0;i<msgs.length();i++){
            JSONObject msg=msgs.optJSONObject(i);if(msg==null)continue;
            String text=msg.optString("text").trim();
            int sec=msg.optInt("seconds");
            while(!text.isEmpty()){
                int n=ticker.getPaint().breakText(text,true,w,null);
                if(n<=0)break;
                if(Character.isHighSurrogate(text.charAt(n-1)))n--;
                if(n<=0)break;
                String line=text.substring(0,n);lines.add(line);
                delays.add(sec>0?Math.min(120,sec):Math.max(3,1+(line.codePointCount(0,line.length())+3)/4));
                text=text.substring(n).trim();
            }
        }
        ticker.post(step);
    }
}

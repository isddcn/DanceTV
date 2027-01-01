package com.isdd.dancetv;

import android.app.*;
import android.content.Context;
import android.graphics.*;
import android.hardware.camera2.*;
import android.media.*;
import android.os.*;
import android.util.Size;
import android.view.*;
import android.widget.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.function.*;

final class CastSyncPanel {
    private final Activity host;
    private final Dialog dialog;
    private final FrameLayout tv;
    private final TextView title, guide;
    private final TextureView preview; private Surface displaySurface;
    private Button start,swap,back;
    private final boolean contact,tablet;
    private final TextView status;
    private final CastLightProbe light=new CastLightProbe();
    private final int[] tiles=new int[25];
    private long started;
    private int progress;
    private volatile boolean firstImage;
    private volatile int contactPhase;
    boolean contactMode(){return contact;}
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final CameraManager manager;
    private final List<String> ids=new ArrayList<>();
    private final Function<String,String> tr;
    private final Runnable measure,cancel;
    private final Consumer<String> fail;
    private final Marker marker;
    private final CastPulseMatch pulses=new CastPulseMatch();
    private int selected,epoch,phase,ready;
    private boolean closed,front;
    private long deadline,lastLow;
    private HandlerThread thread;
    private Handler worker;
    private CameraDevice camera;
    private ImageReader reader;
    private int dp(int n){return Math.round(n*host.getResources().getDisplayMetrics().density);}
    private TextView label(Context c){
        TextView t=new TextView(c);t.setGravity(Gravity.CENTER);t.setTextColor(Color.WHITE);
        t.setTextSize(17);t.setPadding(dp(6),dp(4),dp(6),dp(4));return t;
    }
    private Button key(LinearLayout row,String text,int color,Runnable click){
        Button b=new Button(host);b.setText(tr.apply(text));b.setTextColor(Color.WHITE);b.setTextSize(15);
        b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
        b.setOnClickListener(v->click.run());row.addView(b,new LinearLayout.LayoutParams(0,-2,1));return b;
    }
    CastSyncPanel(Activity a, FrameLayout stage,boolean phone,Function<String,String> translate,Runnable run,Runnable abort,Consumer<String> error) throws Exception {
        host=a;tr=translate;measure=run;cancel=abort;fail=error;
        manager=a.getSystemService(CameraManager.class);
        int backCount=0; if(manager!=null)for(String id:manager.getCameraIdList()){
            Integer lens=manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
            if(lens!=null&&lens==CameraCharacteristics.LENS_FACING_BACK)ids.add(backCount++,id);else ids.add(id);
        }
        tablet=!phone;
        contact=!ids.isEmpty();
        if(contact)for(int i=0;i<ids.size();i++){
            if(Objects.equals(manager.getCameraCharacteristics(ids.get(i)).get(CameraCharacteristics.LENS_FACING),CameraCharacteristics.LENS_FACING_FRONT)){
                selected=i;break;
            }
        }
        dialog=new Dialog(a,android.R.style.Theme_Material_NoActionBar_Fullscreen);
        dialog.setOnCancelListener(d->cancel.run());
        LinearLayout page=new LinearLayout(a);page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xff12132b);page.setPadding(dp(16),dp(8),dp(16),dp(8));
        title=label(a);page.addView(title,new LinearLayout.LayoutParams(-1,-2));
        FrameLayout box=new FrameLayout(a);
        preview=new TextureView(a);
        status=label(a);status.setTextSize(24);
        if(contact)box.addView(status,new FrameLayout.LayoutParams(-1,-1));
        else box.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        View aim=new View(a){
            final Paint line=new Paint(1);
            protected void onDraw(Canvas c){
                float x=getWidth()/2f,y=getHeight()/2f,r=Math.min(x,y)*.42f;
                line.setStyle(Paint.Style.STROKE);line.setStrokeWidth(dp(2));line.setColor(0xff58efd7);
                c.drawRoundRect(x-r,y-r,x+r,y+r,dp(8),dp(8),line);
                c.drawCircle(x,y,dp(3),line);
            }
        };
        if(!contact&&!ids.isEmpty())box.addView(aim);
        page.addView(box,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout buttons=new LinearLayout(a);page.addView(buttons);
        back=key(buttons,"取消",0xff45466a,cancel);
        swap=key(buttons,"切换摄像头",0xff355fa4,()->{selected=(selected+1)%ids.size();open();});
        if(contact||ids.size()<2)swap.setVisibility(View.GONE);
        start=key(buttons,"确认开始",0xffbd1759,()->{
            start.setVisibility(View.GONE);swap.setVisibility(View.GONE);
            phase=1;deadline=SystemClock.elapsedRealtime()+5000;tick();
        });
        if(contact){
            start.setVisibility(View.GONE);
            back.setText(tr.apply("长按取消"));
            back.setOnClickListener(null);
            back.setOnLongClickListener(v->{cancel.run();return true;});
        }
        dialog.setContentView(page);
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        tv=new FrameLayout(stage.getContext());marker=new Marker(tv.getContext());
        tv.addView(marker,new FrameLayout.LayoutParams(-1,-1));
        guide=label(tv.getContext());guide.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,Math.max(24,stage.getHeight()*.042f));
        tv.addView(guide,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));
        stage.addView(tv,new FrameLayout.LayoutParams(-1,-1));
        dialog.show();
        if(ids.isEmpty())message("无摄像头，仅校准声音。确认后 5 秒开始，请保持外屏有声。");
        else if(contact){
            phase=2;contactPhase=2;open();
            marker.pulse(false);
            ui.postDelayed(()->{if(phase==2)fail.accept("未检测到亮度变化，请将镜头贴近校准区后重试");},60000);
        }else {
            start.setEnabled(false);
            preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener(){
                public void onSurfaceTextureAvailable(SurfaceTexture t,int w,int h){if(!closed)open();}
                public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h){}
                public void onSurfaceTextureUpdated(SurfaceTexture t){}
                public boolean onSurfaceTextureDestroyed(SurfaceTexture t){release();return true;}
            });
            if(preview.isAvailable())open();
        }
    }
    boolean visual(){return !ids.isEmpty();}
    int videoDelay(){return pulses.delay();}
    private void message(String s){title.setText(tr.apply(s));guide.setText(tr.apply(s));}
    private void tick(){
        if(closed||phase!=1)return;
        long left=deadline-SystemClock.elapsedRealtime();
        if(left>0){
            String msg=tr.apply(visual()?"请对准外屏中央":"请保持外屏有声")+"   "+((left+999)/1000);
            title.setText(msg);guide.setText(msg);ui.postDelayed(this::tick,Math.min(left,250));return;
        }
        if(!visual()){begin();return;}
        phase=2;ready=0;lastLow=0;marker.pulse(false);
        message("请对准外屏图案中心，识别后自动校准");
        ui.postDelayed(()->{if(phase==2)fail.accept("未识别到外屏图案，请对准屏幕中央重试");},30000);
    }
    private void begin(){
        phase=3;lastLow=0;message("正在校准，请保持设备稳定和环境安静");
        if(contact){
            contactPhase=3;
            started=SystemClock.elapsedRealtime();
            status.setText(tr.apply("正在测量，请保持不动"));
            updateProgress();
        }
        marker.set(false,false);measure.run();
    }
    private void updateProgress(){
        if(phase!=3||closed)return;
        progress=(int)Math.min(99,(SystemClock.elapsedRealtime()-started)/100);
        guide.setText(tr.apply("正在校准，请勿移动")+"   "+progress+"%");
        marker.invalidate();
        ui.postDelayed(this::updateProgress,200);
    }
    void audioStarted(long nano){
        ui.post(()->{
            if(closed||phase!=3||!visual())return;
            for(int ms:CastAudioCalibration.BEEP_MS){
                long at=SystemClock.uptimeMillis()+ms-(System.nanoTime()-nano)/1000000L;
                ui.postAtTime(()->marker.set(true,true),at);
                ui.postAtTime(()->marker.set(false,false),at+260);
            }
        });
    }
    private final class Marker extends View {
        final Paint ink=new Paint();
        boolean lit=true,record;
        Marker(Context c){super(c);}
        void set(boolean on,boolean log){lit=on;record=log;invalidate();}
        void pulse(boolean on){
            if(closed||phase!=2)return;
            set(on,false);ui.postDelayed(()->pulse(!on),400);
        }
        protected void onDraw(Canvas c){
            if(contact){
                c.drawColor(0xff101325);
                if(phase==4)return;
                float x=getWidth()/2f,y=getHeight()*.40f,u=Math.min(getHeight(),getWidth())/1000f;
                float r=92*u;
                ink.setAntiAlias(true);ink.setStyle(Paint.Style.STROKE);ink.setStrokeWidth(5*u);
                int accent=phase==2?0xffffae48:0xff43ecc0;
                ink.setColor(0xff67728a);
                float halfWidth=(tablet?228:90)*u;
                c.drawRoundRect(x-halfWidth,y-42*u,x+halfWidth,y+344*u,24*u,24*u,ink);
                c.drawLine(x-27*u,y+323*u,x+27*u,y+323*u,ink);
                ink.setColor(0xff353c54);ink.setStrokeWidth(9*u);
                c.drawCircle(x,y,r+15*u,ink);
                ink.setColor(accent);
                c.drawArc(x-r-15*u,y-r-15*u,x+r+15*u,y+r+15*u,-90,phase==2?360:progress*3.6f,false,ink);
                ink.setStyle(Paint.Style.FILL);ink.setColor(lit?0xffd5d5d5:0xff292929);
                c.drawCircle(x,y,r,ink);
                if(lit&&record){record=false;pulses.send(SystemClock.elapsedRealtime());}
                ink.setColor(accent);
                for(int i=0;i<4;i++){
                    int save=c.save();c.rotate(i*90,x,y);
                    c.drawRoundRect(x-3*u,y-r-47*u,x+3*u,y-r-24*u,3*u,3*u,ink);
                    c.restoreToCount(save);
                }
                ink.setTextAlign(Paint.Align.CENTER);ink.setTextSize(31*u);ink.setColor(Color.WHITE);
                c.drawText(tr.apply(phase==2?"镜头对准圆心，识别后自动开始":"请保持外屏有声，完成后取下设备"),x,getHeight()*.89f,ink);
                return;
            }
            c.drawColor(0xff565962);
            float x=getWidth()*.5f,y=getHeight()*.5f,r=Math.min(x,y)*.68f;
            if(lit){
                ink.setColor(Color.WHITE);c.drawRect(x-r,y-r,x+r,y+r,ink);
                ink.setColor(Color.BLACK);c.drawRect(x-r,y-r,x,y,ink);c.drawRect(x,y,x+r,y+r,ink);
                if(record){record=false;pulses.send(SystemClock.elapsedRealtime());}
            }
        }
    }
    private void problem(int id,String msg){ui.post(()->{if(!closed&&epoch==id)fail.accept(msg);});}
    @android.annotation.SuppressLint("MissingPermission")
    private void open(){
        if(!contact&&!preview.isAvailable())return;
        release();int id=epoch;
        start.setEnabled(false);
        try{
            String name=ids.get(selected);
            CameraCharacteristics info=manager.getCameraCharacteristics(name);
            front=Objects.equals(info.get(CameraCharacteristics.LENS_FACING),CameraCharacteristics.LENS_FACING_FRONT);
            message(front?"前置摄像头 · 确认后有 5 秒将设备正面对准外屏，请看外屏提示":"后置摄像头 · 确认后有 5 秒对准外屏中央，请保持外屏有声");
            if(contact){
                message(front?(tablet?"请将平板正面朝向外屏，前置镜头贴近圆心":"请将手机正面朝向外屏，前置镜头贴近圆心"):"请将后置镜头贴近外屏圆心");
                status.setText(tr.apply(front?"前置镜头 · 等待对准":"后置镜头 · 等待对准")+"\n\n"+tr.apply("轻贴即可，请勿按压屏幕"));
            }
            int degrees=host.getWindowManager().getDefaultDisplay().getRotation()*90;
            int rot=(info.get(CameraCharacteristics.SENSOR_ORIENTATION)+(front?degrees:360-degrees))%360;
            boolean realtime=Objects.equals(info.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE),CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME);
            Size[] sizes=info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(ImageFormat.YUV_420_888);
            Size size=Collections.min(Arrays.asList(sizes),Comparator.comparingInt(z->Math.abs(z.getWidth()-640)+Math.abs(z.getHeight()-480)));
            if(!contact){
            Size[] outputs=info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(SurfaceTexture.class);
            Size view=Collections.min(Arrays.asList(outputs),Comparator.comparingInt(z->Math.abs(z.getWidth()-size.getWidth())+Math.abs(z.getHeight()-size.getHeight())));
            SurfaceTexture texture=preview.getSurfaceTexture();
            texture.setDefaultBufferSize(view.getWidth(),view.getHeight());
            displaySurface=new Surface(texture);
            float pw=preview.getWidth(),ph=preview.getHeight();
            float vw=rot%180==0?view.getWidth():view.getHeight(),vh=rot%180==0?view.getHeight():view.getWidth();
            float fit=Math.min(pw/vw,ph/vh);
            Matrix matrix=new Matrix();
            matrix.setScale((front?-1:1)*view.getWidth()*fit/pw,view.getHeight()*fit/ph,pw/2,ph/2);
            matrix.postRotate(rot,pw/2,ph/2);
            preview.setTransform(matrix);
            }
            thread=new HandlerThread("cast-visual");thread.start();worker=new Handler(thread.getLooper());
            Handler handler=worker;
            ImageReader src=ImageReader.newInstance(size.getWidth(),size.getHeight(),ImageFormat.YUV_420_888,3);
            reader=src;
            src.setOnImageAvailableListener(r->{
                try(Image im=r.acquireLatestImage()){
                    if(im==null)return;
                    long stamp=im.getTimestamp()/1000000;
                    if(!realtime)stamp+=(SystemClock.elapsedRealtimeNanos()-System.nanoTime())/1000000;
                    long age=SystemClock.elapsedRealtime()-stamp;
                    if(age< -10||age>500){problem(id,"摄像头时间戳异常，请重新校准");return;}
                    sample(id,im,stamp,rot);
                }catch(IllegalStateException ignored){}
            },handler);
            manager.openCamera(name,new CameraDevice.StateCallback(){
                public void onOpened(CameraDevice cam){
                    if(closed||epoch!=id){cam.close();return;}
                    camera=cam;
                    try{
                        Surface out=src.getSurface();
                        CaptureRequest.Builder req=cam.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        req.addTarget(out);
                        if(!contact)req.addTarget(displaySurface);
                        android.util.Range<Integer>[] fps=info.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
                        if(fps!=null)for(android.util.Range<Integer> range:fps){
                            if(range.getLower()==30&&range.getUpper()==30){
                                req.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,range);break;
                            }
                        }
                        cam.createCaptureSession(contact?Collections.singletonList(out):Arrays.asList(out,displaySurface),new CameraCaptureSession.StateCallback(){
                            public void onConfigured(CameraCaptureSession session){
                                if(closed||epoch!=id){session.close();return;}
                                try{session.setRepeatingRequest(req.build(),null,handler);}
                                catch(Exception ex){problem(id,"摄像头启动失败");}
                            }
                            public void onConfigureFailed(CameraCaptureSession session){problem(id,"摄像头配置失败");}
                        },ui);
                    }catch(Exception ex){problem(id,"无法启动摄像头");}
                }
                public void onDisconnected(CameraDevice cam){cam.close();problem(id,"摄像头连接中断");}
                public void onError(CameraDevice cam,int e){cam.close();problem(id,"无法打开摄像头");}
            },ui);
            ui.postDelayed(()->{if(epoch==id&&!firstImage&&!start.isEnabled())problem(id,"摄像头未返回画面");},6000);
        }catch(Exception ex){problem(id,"摄像头不可用");}
    }
    private void sample(int id,Image im,long time,int rot){
        Image.Plane y=im.getPlanes()[0];ByteBuffer buf=y.getBuffer();
        int w=im.getWidth(),h=im.getHeight(),rs=y.getRowStride(),ps=y.getPixelStride();
        if(contact){
            for(int i=0;i<25;i++){
                int x=w*(2+2*(i%5))/12,y0=h*(2+2*(i/5))/12,sum=0;
                for(int a=-2;a<=2;a++)for(int b=-2;b<=2;b++)
                    sum+=buf.get((y0+a)*rs+(x+b)*ps)&255;
                tiles[i]=sum/25;
            }
            long edge=light.frame(time,tiles);
            if(!firstImage)ui.post(()->{if(id==epoch)firstImage=true;});
            if(edge>=0){
                if(contactPhase==3)pulses.receive(edge);
                else if(contactPhase==2&&light.locked())ui.post(()->{
                    if(!closed&&epoch==id&&phase==2)begin();
                });
            }
            return;
        }
        int[] q=new int[4];int step=Math.max(1,Math.min(w,h)/100);
        for(int i=0;i<4;i++)for(int a=3;a<=7;a++)for(int b=3;b<=7;b++)
            q[i]+=buf.get((h/2+((i&2)==0?-a:a)*step)*rs+(w/2+((i&1)==0?-b:b)*step)*ps)&255;
        int contrast=Math.abs(q[0]+q[3]-q[1]-q[2])/50;
        ui.post(()->{
            if(closed||epoch!=id)return;
            if(!start.isEnabled())start.setEnabled(true);
            if(phase<2||phase>3)return;
            if(contrast<24)lastLow=time;
            if(contrast>65&&lastLow>0){
                long edge=(lastLow+time)/2,gap=time-lastLow;lastLow=0;
                if(gap>150)return;
                if(phase==2){if(++ready>=2)begin();}
                else pulses.receive(edge);
            }
        });
    }
    private void release(){
        epoch++;if(camera!=null)camera.close();camera=null;
        if(reader!=null)reader.close();reader=null;
        if(displaySurface!=null)displaySurface.release();displaySurface=null;
        if(thread!=null)thread.quitSafely();thread=null;
    }
    void result(String text,boolean ok,Runnable finish){
        phase=4;contactPhase=0;ui.removeCallbacksAndMessages(null);release();
        if(contact){
            dialog.setOnCancelListener(d->finish.run());
            guide.setGravity(Gravity.CENTER);
            guide.setLayoutParams(new FrameLayout.LayoutParams(-1,-1));
            guide.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,Math.max(24,tv.getHeight()*.04f));
            String headline=tr.apply(ok?"校准完成":"校准未完成");
            guide.setText(headline+"\n\n"+text+"\n\n"+tr.apply("请取下设备，点击完成"));
            title.setText(headline);status.setText(text);
            back.setText(tr.apply("完成"));back.setOnLongClickListener(null);
            back.setOnClickListener(v->finish.run());marker.invalidate();return;
        }
        marker.set(false,false);title.setText(text);guide.setText(text);
        start.setVisibility(View.GONE);swap.setVisibility(View.GONE);
    }
    void close(){
        closed=true;phase=0;ui.removeCallbacksAndMessages(null);release();
        if(tv.getParent() instanceof ViewGroup)((ViewGroup)tv.getParent()).removeView(tv);
        dialog.dismiss();
    }
}

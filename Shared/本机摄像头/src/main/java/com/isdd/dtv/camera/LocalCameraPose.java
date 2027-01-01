package com.isdd.dtv.camera;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;

import android.hardware.camera2.*;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Size;

import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker;
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.List;

/** Front-camera pose source for the all-in-one hosts. Camera and inference run on one worker. */
public final class LocalCameraPose implements AutoCloseable {
    public interface Listener {
        void frame(float[][] points, int state, long sample, float aspect);
        default void spatialFrame(float[][] points,int state,long sample,float aspect,float[][] spatial){
            frame(points,state,sample,aspect);
        }
        void error();
    }

    private final Context context;
    private final HandlerThread thread = new HandlerThread("local-camera-pose");
    private final Handler worker;
    private final Listener listener;
    private final int displayDegrees;
    private volatile boolean closed;
    private volatile boolean playing;
    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader reader;
    private PoseLandmarker model;
    private int rotation;
    private long lastSample;
    private long standingSince;

    public LocalCameraPose(Context context, int displayDegrees, Listener listener) {
        this.context = context.getApplicationContext();
        this.displayDegrees = displayDegrees;
        this.listener = listener;
        thread.start();
        worker = new Handler(thread.getLooper());
        worker.post(this::open);
    }

    public void playing(boolean playing) { this.playing = playing; }

    @SuppressLint("MissingPermission")
    private void open() {
        try {
            CameraManager manager = (CameraManager)context.getSystemService(Context.CAMERA_SERVICE);
            String cameraId = null;
            for (String id : manager.getCameraIdList()) {
                CameraCharacteristics info = manager.getCameraCharacteristics(id);
                if (!Integer.valueOf(CameraCharacteristics.LENS_FACING_FRONT).equals(info.get(CameraCharacteristics.LENS_FACING))) continue;
                Size[] sizes = info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP).getOutputSizes(ImageFormat.YUV_420_888);
                Size size = sizes[0];
                for (Size candidate : sizes)
                    if (Math.abs(candidate.getWidth()-480) < Math.abs(size.getWidth()-480)) size=candidate;
                rotation = (info.get(CameraCharacteristics.SENSOR_ORIENTATION) + displayDegrees) % 360;
                reader = ImageReader.newInstance(size.getWidth(),size.getHeight(),ImageFormat.YUV_420_888,3);
                cameraId = id;
                break;
            }
            if (cameraId == null) throw new IllegalStateException("Front camera unavailable");
            model = PoseLandmarker.createFromOptions(context, PoseLandmarker.PoseLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("pose_landmarker_lite.task").build())
                    .setRunningMode(RunningMode.VIDEO).setNumPoses(2).build());
            if (closed) return;
            reader.setOnImageAvailableListener(this::readImage, worker);
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                public void onOpened(CameraDevice camera) {
                    if (closed) { camera.close(); return; }
                    device=camera;
                    startPreview();
                }
                public void onDisconnected(CameraDevice camera) { camera.close(); fail(); }
                public void onError(CameraDevice camera,int error) { camera.close(); fail(); }
            }, worker);
        } catch (Exception | LinkageError e) { fail(); }
    }

    private void startPreview() {
        try {
            CaptureRequest.Builder preview=device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            preview.addTarget(reader.getSurface());
            device.createCaptureSession(Collections.singletonList(reader.getSurface()),new CameraCaptureSession.StateCallback(){
                public void onConfigured(CameraCaptureSession capture){
                    if(closed){capture.close();return;}
                    session=capture;
                    try{session.setRepeatingRequest(preview.build(),null,worker);}
                    catch(CameraAccessException e){fail();}
                }
                public void onConfigureFailed(CameraCaptureSession capture){capture.close();fail();}
            },worker);
        }catch(Exception e){fail();}
    }

    private void readImage(ImageReader source) {
        if(closed)return;
        try(Image image=source.acquireLatestImage()){
            long sample=SystemClock.elapsedRealtime();
            if(image==null||sample-lastSample<45)return;
            lastSample=sample;
            Bitmap frame=toBitmap(image);
            try{
                MPImage input=new BitmapImageBuilder(frame).build();
                PoseLandmarkerResult result;
                try{result=model.detectForVideo(input,sample);}
                finally{input.close();}
                float[][] points=new float[33][3];
                int count=result.landmarks().size();
                if(count==1){
                    List<NormalizedLandmark> landmarks=result.landmarks().get(0);
                    for(int i=0;i<Math.min(landmarks.size(),points.length);i++){
                        NormalizedLandmark p=landmarks.get(i);
                        points[i]=new float[]{p.y(),1f-p.x(),p.visibility().orElse(0f)};
                    }
                }
                boolean valid=count==1&&(standingPose(points)||(playing&&gameplayPresence(points)));
                if(!valid)standingSince=0;
                else if(standingSince==0)standingSince=sample;
                int state=count>1?2:valid&&sample-standingSince>=220?1:0;
                float[][] spatial=null;
                if(state==1&&!result.worldLandmarks().isEmpty()&&result.worldLandmarks().get(0).size()==33){
                    spatial=new float[33][4];
                    for(int i=0;i<33;i++){
                        com.google.mediapipe.tasks.components.containers.Landmark w=result.worldLandmarks().get(0).get(i);
                        spatial[i][0]=w.x();spatial[i][1]=w.y();spatial[i][2]=w.z();
                        spatial[i][3]=w.visibility().orElse(points[i][2]);
                    }
                }
                if(!closed)listener.spatialFrame(points,state,sample,frame.getWidth()/(float)frame.getHeight(),spatial);
            }finally{frame.recycle();}
        }catch(Exception | LinkageError e){fail();}
    }

    private int[] framePixels;
    private Bitmap toBitmap(Image image) {
        int stride=Math.max(1,(Math.max(image.getWidth(),image.getHeight())+319)/320);
        int width=image.getWidth()/stride,height=image.getHeight()/stride;
        if(framePixels==null||framePixels.length!=width*height)framePixels=new int[width*height];
        int[] pixels=framePixels;
        int angle=rotation;
        Image.Plane[] planes=image.getPlanes();
        ByteBuffer y=planes[0].getBuffer(),u=planes[1].getBuffer(),v=planes[2].getBuffer();
        int ys=planes[0].getRowStride(),us=planes[1].getRowStride(),vs=planes[2].getRowStride();
        int yp=planes[0].getPixelStride(),up=planes[1].getPixelStride(),vp=planes[2].getPixelStride();
        for(int row=0;row<height;row++)for(int col=0;col<width;col++){
            int sx=col*stride,sy=row*stride;
            int luma=(y.get(sy*ys+sx*yp)&255)-16;
            int blue=(u.get((sy/2)*us+(sx/2)*up)&255)-128;
            int red=(v.get((sy/2)*vs+(sx/2)*vp)&255)-128;
            int index=angle==90?col*height+height-1-row:
                    angle==180?width*height-1-row*width-col:
                    angle==270?(width-1-col)*height+row:row*width+col;
            pixels[index]=0xff000000 | clamp((298*luma+409*red+128)>>8)<<16
                    | clamp((298*luma-100*blue-208*red+128)>>8)<<8 | clamp((298*luma+516*blue+128)>>8);
        }
        boolean swap=angle==90||angle==270;
        return Bitmap.createBitmap(pixels,swap?height:width,swap?width:height,Bitmap.Config.ARGB_8888);
    }

    private static int clamp(int value){return Math.max(0,Math.min(255,value));}

    private void fail(){
        if(closed)return;
        close();
        listener.error();
    }

    @Override public void close(){
        if(closed)return;
        closed=true;
        worker.post(()->{
            if(session!=null)session.close();
            if(device!=null)device.close();
            if(reader!=null)reader.close();
            if(model!=null)model.close();
            thread.quitSafely();
        });
    }
    private static boolean standingPose(float[][] p){
        int[] torso={11,12,23,24};
        for(int i:torso)if(!visiblePoint(p[i],.55f))return false;
        float shoulders=(p[11][0]+p[12][0])*.5f;
        float hips=(p[23][0]+p[24][0])*.5f;
        if(hips-shoulders<.055f)return false;
        float shoulderWidth=(float)Math.hypot(p[11][1]-p[12][1],p[11][0]-p[12][0]);
        if(shoulderWidth<.025f)return false;
        float foot=0;
        boolean haveLeg=false;
        for(int side=0;side<2;side++){
            int knee=25+side,ankle=27+side;
            if(visiblePoint(p[knee],.45f)&&visiblePoint(p[ankle],.45f)
                    &&p[ankle][0]>hips+.075f&&p[knee][0]>p[23+side][0]+.025f
                    &&p[ankle][0]>p[knee][0]+.020f){
                foot=Math.max(foot,p[ankle][0]);haveLeg=true;
            }
        }
        if(!haveLeg||foot-shoulders<.22f)return false;
        int usable=0;
        for(float[] point:p)if(visiblePoint(point,.45f))usable++;
        return usable>=12;
    }
    private static boolean gameplayPresence(float[][] points) {
        for (int side=0;side<2;side++) {
            float[] shoulder=points[11+side], hip=points[23+side];
            if (!visiblePoint(shoulder,.50f) || !visiblePoint(hip,.48f)
                    || hip[0]-shoulder[0]<.055f) continue;
            float[] knee=points[25+side], ankle=points[27+side], head=points[0];
            if ((visiblePoint(knee,.42f) && knee[0]>hip[0]+.02f)
                    || (visiblePoint(ankle,.42f) && ankle[0]>hip[0]+.06f)
                    || (visiblePoint(head,.50f) && head[0]<shoulder[0]-.02f)) return true;
        }
        return false;
    }

    private static boolean visiblePoint(float[] p,float confidence){
        return p[2]>=confidence&&Float.isFinite(p[0])&&Float.isFinite(p[1])
                &&p[0]>=-.03f&&p[0]<=1.03f&&p[1]>=-.03f&&p[1]<=1.03f;
    }
    public static String calibrationIssue(float[][] p) {
        int[] required={0,11,12,23,24,25,26,27,28};
        for(int i:required) if(p[i][2]<.5f) return "请将全身置于画面中";
        for(int i:required) if(p[i][0]<.02f||p[i][0]>.98f||p[i][1]<.02f||p[i][1]>.98f) return "请后退一点，保持全身可见";
        float height=Math.max(p[27][0],p[28][0])-p[0][0];
        if(height>.88f)return "请后退一点";
        if(height<.38f)return "请靠近一点";
        if(Math.abs((p[23][1]+p[24][1])/2-.5f)>.25f)return "请站在画面中央";
        if(Math.abs(p[11][1]-p[12][1])<.06f)return "请正面面对摄像头";
        return null;
    }

}

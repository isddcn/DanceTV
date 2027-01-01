package com.isdd.dtv.camera;

/** Independent arm tracking and bounded position controls. All timing uses a monotonic clock. */
public final class CameraPointerGestures {
    public static final long DWELL_MS=2000, EXPIRY_MS=350, ACTIVATE_MS=100, REPEAT_MS=300, FADE_MS=300;
    public static final float RING_RADIUS=.22f,BUTTON_RADIUS=.085f,RED_SNAP_MARGIN=.023f,RED_RELEASE_MARGIN=.035f,RING_ACTIVATE_RADIUS=.105f,RING_EXIT_RADIUS=.38f;
    public static final int UP=1,DOWN=2,LEFT=4,RIGHT=8,BACK=16;
    public interface Listener {
        void pointers(float lx,float ly,float rx,float ry,boolean leftVisible,boolean rightVisible);
        int controls();
        float controlsAspect();
        void region(int region);
        void redRing(boolean visible,int progress);
        void action(int region);
        void state(String message);
        void lost();
    }
    private final Listener listener;
    private final Arm left=new Arm(),right=new Arm();
    private float centerX,centerY,scale,torsoHeight;
    private long lastFrame,nextRepeat,redSince;
    private boolean ringOpen,redConsumed;
    private int region;
    public CameraPointerGestures(Listener listener){this.listener=listener;}
    public void reset(){
        lastFrame=nextRepeat=redSince=0; scale=0;region=0;ringOpen=redConsumed=false;left.reset();right.reset();
        listener.region(0);listener.redRing(false,0);listener.lost();
    }
    public void expiry(long now){if(lastFrame!=0&&now-lastFrame>EXPIRY_MS)reset();}
    public void update(float[][] p,long now,float aspect){
        expiry(now);
        if(!valid(p,11,.60f)||!valid(p,12,.60f)||!valid(p,23,.50f)||!valid(p,24,.50f)){reset();return;}
        lastFrame=now;
        float a=Math.max(.25f,Math.min(2f,aspect));
        float shoulder=(float)Math.hypot(p[11][1]-p[12][1],(p[11][0]-p[12][0])/a);
        if(shoulder<.045f){reset();return;}
        float sx=(p[11][1]+p[12][1])/2,sy=(p[11][0]+p[12][0])/2;
        centerX=scale==0?sx:centerX*.85f+sx*.15f;centerY=scale==0?sy:centerY*.78f+sy*.22f;
        float measuredTorso=Math.max(.06f,(p[23][0]+p[24][0])*.5f-sy);
        torsoHeight=scale==0?measuredTorso:torsoHeight*.78f+measuredTorso*.22f;
        scale=scale==0?shoulder:scale*.85f+shoulder*.15f;
        float sign=p[12][1]>=p[11][1]?1:-1;
        int controls=listener.controls();
        left.update(p,11,13,15,23,now,-sign,a);
        boolean leftOwnsControl=controls!=0&&(left.active||left.since!=0);
        if(leftOwnsControl)right.reset();
        else right.update(p,12,14,16,24,now,sign,a);
        boolean leftVisible=left.active&&controls!=0;
        float screenAspect=Math.max(.5f,listener.controlsAspect());
        float horizontal=(left.x-.5f)*screenAspect,vertical=left.y-.5f;
        float centerDistance=(float)Math.hypot(horizontal,vertical);
        if(!leftVisible||centerDistance>RING_EXIT_RADIUS)ringOpen=false;
        else if(centerDistance<=RING_ACTIVATE_RADIUS)ringOpen=true;
        int next=ringOpen?regionAt(left.x,left.y,controls,region,screenAspect):0;
        if(next!=region){
            region=next;
            redSince=now;
            redConsumed=false;
            nextRepeat=0;
            listener.region(region);
        }
        // A soft attraction preserves movement within a selected region.
        float redX=region==0?left.x:magneticCoordinate(left.x,centerX(region,screenAspect),.035f);
        float redY=region==0?left.y:magneticCoordinate(left.y,centerY(region),.050f);
        int progress=region==0||redConsumed?0:(int)Math.min(100,(now-redSince)*100/DWELL_MS);
        listener.pointers(redX,redY,right.x,right.y,leftVisible,!leftOwnsControl&&right.active);
        listener.redRing(ringOpen,progress);
        if(region!=0&&!redConsumed&&progress==100){
            redConsumed=true;
            nextRepeat=now+REPEAT_MS;
            listener.redRing(ringOpen,0);
            listener.action(region);
        }else if(redConsumed&&(region==UP||region==DOWN)&&now>=nextRepeat){
            nextRepeat=now+REPEAT_MS;
            listener.action(region);
        }
    }
    public static float magneticCoordinate(float raw,float center,float maxShift){
        float shift=(center-raw)*.38f;
        return raw+Math.max(-maxShift,Math.min(maxShift,shift));
    }
    public static float centerX(int region,float aspect){
        float offset=RING_RADIUS/Math.max(.5f,aspect);
        return .5f+(region==LEFT?-offset:region==RIGHT?offset:0);
    }
    public static float centerY(int region){
        return .5f+(region==UP?-RING_RADIUS:region==DOWN?RING_RADIUS:0);
    }
    public static int regionAt(float x,float y,int mask,int previous,float aspect){
        int nearest=0;
        float best=Float.MAX_VALUE;
        for(int r=1;r<=16;r*=2)if((mask&r)!=0){
            float dx=(x-centerX(r,aspect))*aspect,dy=y-centerY(r);
            float distance=dx*dx+dy*dy;
            if(distance<=BUTTON_RADIUS*BUTTON_RADIUS)return r;
            float radius=BUTTON_RADIUS+(r==previous?RED_RELEASE_MARGIN:RED_SNAP_MARGIN);
            if(distance<=radius*radius&&distance<best){best=distance;nearest=r;}
        }
        return nearest;
    }
    private static boolean valid(float[][] p,int i,float conf){
        return p!=null&&p.length>i&&p[i]!=null&&p[i].length>=3&&p[i][2]>=conf;
    }
    private final class Arm {
        boolean active;long since,lastUpdate;float x=.5f,y=.5f,rawX,rawY,velocity;
        void reset(){active=false;since=lastUpdate=0;velocity=0;}
        void update(float[][] p,int s,int e,int w,int h,long now,float side,float a){
            if(!valid(p,e,.55f)||!valid(p,w,.60f)){reset();return;}
            float torso=Math.max(.06f,p[h][0]-p[s][0]);
            float limit=p[h][0]-torso*(active?.06f:.20f);
            if(p[w][0]>=limit){reset();return;}
            if(!active){if(since==0)since=now;if(now-since<ACTIVATE_MS)return;}
            float nx=reach((p[w][1]-centerX)/scale-side*.35f,1.05f);
            float bottom=centerY+torsoHeight*.80f,top=centerY-torsoHeight*.60f;
            float ny=Math.max(.01f,Math.min(.99f,(p[w][0]-top)/Math.max(.08f,bottom-top)));
            if(!active||lastUpdate==0){
                x=rawX=nx;y=rawY=ny;velocity=0;
            }else{
                float dt=Math.max(.016f,Math.min(.22f,(now-lastUpdate)/1000f));
                float speed=(float)Math.hypot(nx-rawX,ny-rawY)/dt;
                velocity=velocity*.65f+Math.max(0,speed-.10f)*.35f;
                float displacement=(float)Math.hypot(nx-x,ny-y);
                // A smooth dead zone attenuates tremor without freezing slow intentional movement.
                float cutoff=1.35f+Math.min(13f,velocity*8f+displacement*12f);
                float weight=1f-(float)Math.exp(-2*Math.PI*cutoff*dt);
                float steadyWeight=Math.max(0,Math.min(1,(displacement-.0025f)/.011f));
                if(velocity>.18f)steadyWeight=Math.max(steadyWeight,.65f);
                x+=(nx-x)*weight*steadyWeight;y+=(ny-y)*weight*steadyWeight;
                rawX=nx;rawY=ny;
            }
            lastUpdate=now;active=true;
        }
    }
    private static float reach(float d,float range){float n=Math.max(-1,Math.min(1,d/range));return .5f+.49f*(.78f*n+.22f*n*n*n);}
}

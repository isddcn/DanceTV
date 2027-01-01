package com.isdd.dancetv;

import java.nio.*;
import java.util.*;
import java.io.IOException;

/** Experimental spatial pose / three-axis projection. Unsupported features never vote. */
final class ClipJudge {
    private static final int[] JOINT={-1,-1,0,0,11,13,15,19,12,14,16,20,23,25,27,31,24,26,28,32,-1,19,21,20,22};
    private float[] data,weights;
    private float low=1f, high=3.5f;
    private int[] descriptors,ids;
    private float boundary,normalizer;
    private int history;
    private boolean closesArms;
    private int raisedCrossSide=-1;
    // Strong signed horizontal constraints on BOTH arms, easing in phase two.
    private void readArmPattern(){
        double[] outward=new double[4],inward=new double[2],lift=new double[2];
        for(int i=0;i<ids.length;i++){
            int p=5*ids[i];
            if(descriptors[p]>1)continue;
            for(int side=0;side<2;side++){
                int sign=(armSide(descriptors[p+2])==side?1:0)-(armSide(descriptors[p+3])==side?1:0);
                if(descriptors[p]==1){
                    if(descriptors[p+1]==0)lift[side]+=sign*weights[i];
                    continue;
                }
                if(side==0)sign=-sign;
                if(descriptors[p+1]==0)inward[side]-=sign*weights[i];
                if(sign*weights[i]>0&&sign*data[i]>=.25f)
                    outward[2*descriptors[p+1]+side]+=Math.abs(weights[i]);
            }
        }
        // Only consider a cross-body sweep when phase one of the source
        // classifier favors both raising and crossing the same arm.
        for(int side=0;side<2;side++){
            if(inward[side]>.015*normalizer&&lift[side]>.015*normalizer
                    &&inward[side]>inward[1-side])raisedCrossSide=side;
        }
        closesArms=Math.min(outward[0],outward[1])>=.01*normalizer
                &&outward[2]<outward[0]&&outward[3]<outward[1];
    }
    private static int armSide(int j){
        if(j>=5&&j<=7||j==21||j==22)return 0;
        if(j>=9&&j<=11||j==23||j==24)return 1;
        return -1;
    }
    private static void check(boolean valid) {
        if(!valid) throw new IllegalArgumentException("invalid classifier");
    }
    private static float number(ByteBuffer b){
        float v=b.getFloat();check(Math.abs(v)<1e6f);return v;
    }
    static ClipJudge parse(byte[] bytes,boolean camera){
        ClipJudge m=new ClipJudge();
        ByteBuffer b=ByteBuffer.wrap(bytes);
        if(!camera){
            check(b.getInt()==1 && new String(bytes,136,15,java.nio.charset.StandardCharsets.US_ASCII).equals("Acc_Dev_Dir_NP\0"));
            int n=b.getInt(232);
            check(n>=15 && n<=2500 && n%5==0 && b.getInt(236)==2 && bytes.length==252+8*n);
            // Acc_Dev_Dir_NP: duration, distance thresholds, autocorrelation, direction.
            float low=b.getFloat(204),high=b.getFloat(208);
            if(low>=.4f && low<=1.4f)m.low=low;
            if(high>=1.5f && high<=6f)m.high=high;
            b.position(244);
            m.data=new float[n];m.weights=new float[n];
            for(int i=0;i<n;i++)m.data[i]=number(b);
            for(int i=0;i<n;i++){m.weights[i]=number(b);check(m.weights[i]>=0);}
            return m;
        }
        b.order(ByteOrder.LITTLE_ENDIAN);
        check(new String(bytes,0,23,java.nio.charset.StandardCharsets.US_ASCII).equals("GestureDetectorDurango\0") && b.getFloat(23)==1.4f);
        int rules=b.getInt(27),n=b.getInt(31);
        check(rules>0 && rules<=4096 && n>0 && n<=rules);
        m.descriptors=new int[n*5];b.position(35);
        int usable=0;
        for(int i=0;i<n;i++){
            int type=b.getInt(),p=i*5;
            check(type>=0 && type<=29 && b.getInt()==i);
            m.descriptors[p]=type;
            int phase=b.getInt();check(phase==0||phase==1);m.descriptors[p+1]=phase;
            int joints=(type==3||type==9||type==10)?3:(type<3||type>=18&&type<=20||type==29)?2:1;
            for(int j=0;j<joints;j++){
                int id=b.getInt();check(id>=0 && id<25);m.descriptors[p+2+j]=id;
            }
            if(type<=3)usable++;
        }
        check(usable>0 && b.remaining()==52+rules*12);
        float norm=number(b);m.boundary=number(b);
        m.normalizer=norm;
        m.history=b.getInt();
        check(m.history>0 && m.history<=64 && m.boundary>0 && m.boundary<1);
        b.position(b.position()+40);
        m.data=new float[rules];m.weights=new float[rules];m.ids=new int[rules];
        double total=0;
        for(int i=0;i<rules;i++){
            m.data[i]=number(b);m.weights[i]=number(b);total+=Math.abs(m.weights[i]);
            m.ids[i]=b.getInt();check(m.ids[i]>=0 && m.ids[i]<n);
        }
        check(norm>0 && Math.abs(total/norm-1)<.001);
        m.readArmPattern();
        return m;
    }

    // 25 XY pairs followed by 25 optional depths. No guessed far-side limb.
    static float[] skeleton(float[][] pose,float aspect){
        return skeleton(pose,aspect,null);
    }
    static float[] skeleton(float[][] pose,float aspect,float[][] world){
        if(world!=null&&world.length==33){
            float[] a=project(world,1,true);
            if(a!=null)return a;
        }
        return pose!=null&&pose.length==33&&aspect>0?project(pose,aspect,false):null;
    }
    private static float[] project(float[][] points,float aspect,boolean spatial){
        float[] a=new float[75];Arrays.fill(a,Float.NaN);
        for(int i=0;i<25;i++){
            int j=JOINT[i];if(j<0)continue;
            float[] v=points[j];int confidence=spatial?3:2;
            if(v==null||v.length<=confidence||!(v[confidence]>=.45f))continue;
            float x=spatial?-v[0]:v[1],y=spatial?-v[1]:-v[0]/aspect,z=spatial?v[2]:0;
            if(!(Math.abs(x)+Math.abs(y)+Math.abs(z)<8))continue;
            a[2*i]=x;a[2*i+1]=y;
            if(spatial)a[50+i]=z;
        }
        boolean left=!Float.isNaN(a[8]+a[24]),right=!Float.isNaN(a[16]+a[32]);
        if(!left&&!right)return null;
        for(int j=0;j<(spatial?3:2);j++){
            int base=j==2?50:j,step=j==2?1:2;
            int hip=base+step*12,shoulder=base+step*4;
            a[base]=left&&right?(a[hip]+a[hip+4*step])*.5f:a[left?hip:hip+4*step];
            a[base+20*step]=left&&right?(a[shoulder]+a[shoulder+4*step])*.5f:a[left?shoulder:shoulder+4*step];
            a[base+step]=(a[base]+a[base+20*step])*.5f;
        }
        double length=Math.hypot(a[0]-a[40],a[1]-a[41]);
        if(spatial)length=Math.hypot(length,a[50]-a[70]);
        if(!(length>(spatial?.15:.025)&&length<2))return null;
        float scale=(float)(.5/length);
        for(int i=0;i<a.length;i++)a[i]*=scale;
        return a;
    }

    // The 2D image, not the estimated 3D landmark, determines visibility.
    // A negative mask denotes an unsafe crop. Low confidence is handled separately.
    static long cropMask(float[][] image){
        if(image==null||image.length!=33)return -1;
        long mask=0;int out=0,torso=0;
        for(int j=11;j<=28;j++){
            if(j>=17&&j<=22)continue;
            float[] v=image[j];
            boolean core=j==11||j==12||j==23||j==24;
            if(v==null||v.length<3||!(v[0]>=0&&v[0]<=1&&v[1]>=0&&v[1]<=1)){
                if(core||++out>3)return -1;
                mask|=1L<<j;
            }else if(core&&v[2]>=.45f)torso++;
        }
        if(mask!=0&&torso<3)return -1;
        for(int id=1;id<JOINT.length;id++){
            int j=JOINT[id];if(j<0)continue;
            float[] v=image[j];
            if(v==null||v.length<2||!(v[0]>=0&&v[0]<=1&&v[1]>=0&&v[1]<=1))
                mask|=1L<<j;
        }
        return mask;
    }
    static float[] visible(float[] a,long mask){
        if(mask<0||a==null)return null;
        if(mask==0)return a;
        for(int id=1;id<JOINT.length;id++){
            int j=JOINT[id];if(j<0)continue;
            int parent=(j==19||j==21)?15:(j==20||j==22)?16:j==31?27:j==32?28:j;
            if((mask&((1L<<j)|(1L<<parent)))!=0)
                a[2*id]=a[2*id+1]=a[50+id]=Float.NaN;
        }
        return a;
    }

    // One bounded history per player and motion clip. Negative responses age
    // earlier hits without cancelling them. Never share evidence across clips.
    static final class PositiveHistory {
        final float[] ring;
        int next,positive;
        double total;
        PositiveHistory(int length){ring=new float[length];}
        float push(float vote){
            float expired=ring[next];
            if(expired>0)positive--;
            float value=Math.max(0,vote);
            if(value>0)positive++;
            total+=((double)value-expired);
            ring[next]=value;
            next=(next+1)%ring.length;
            return (float)total;
        }
    }

    private static float length(float[] a,int i,int j){
        float x=a[2*i]-a[2*j],y=a[2*i+1]-a[2*j+1],z=a[50+i]-a[50+j];
        return (float)Math.sqrt(x*x+y*y+(Float.isNaN(z)?0:z*z));
    }
    // One tracker per camera player. Never sort wrists by screen X.
    static final class WristTrack {
        private float[] prev;
        private long time;
        boolean corrected;
        private final long[] seenAt={Long.MIN_VALUE,Long.MIN_VALUE};
        void clear(){prev=null;corrected=false;Arrays.fill(seenAt,Long.MIN_VALUE);}
        private void bridgeWrist(float[] a,int side,long t){
            int wrist=6+side*4, elbow=wrist-1, shoulder=wrist-2;
            if(!Float.isNaN(a[2*wrist])){seenAt[side]=t;return;}
            if(prev==null || seenAt[side]==Long.MIN_VALUE || t<=time || t-seenAt[side]>120
                    || !(jump(a,elbow,prev,elbow)<.10f))return;
            float forearm=length(prev,elbow,wrist);
            if(!(forearm>.12f && forearm<.45f))return;
            // Only bridge a short dropout near the opposite wrist or a shoulder.
            if(!(length(prev,wrist,16-wrist)<.22f || length(prev,wrist,shoulder)<.24f
                    || length(prev,wrist,12-shoulder)<.24f))return;
            for(int axis=0;axis<3;axis++){
                int w=axis==2?50+wrist:2*wrist+axis, e=axis==2?w-1:w-2;
                a[w]=prev[w]+a[e]-prev[e];
            }
            corrected=true;
        }
        private static float jump(float[] now,int hand,float[] old,int prior){
            float x=(now[2*hand]-now[0])-(old[2*prior]-old[0]);
            float y=(now[2*hand+1]-now[1])-(old[2*prior+1]-old[1]);
            float z=(now[50+hand]-now[50])-(old[50+prior]-old[50]);
            return (float)Math.sqrt(x*x+y*y+z*z);
        }
        private static void swap(float[] a,int i,int j){
            float f=a[i];a[i]=a[j];a[j]=f;
        }
        private static void exchange(float[] a,int i,int j){
            swap(a,i*2,j*2);swap(a,i*2+1,j*2+1);swap(a,50+i,50+j);
        }
        void update(float[] a,long t){
            corrected=false;
            if(a==null||Float.isNaN(a[50])){clear();return;}
            if(prev!=null&&t>time&&t-time<=200){
                float left=length(prev,5,6),right=length(prev,9,10);
                float l=length(a,5,6),r=length(a,9,10),sl=length(a,5,10),sr=length(a,9,6);
                float direct=jump(a,6,prev,6)+jump(a,10,prev,10);
                float crossed=jump(a,10,prev,6)+jump(a,6,prev,10);
                // Both continuity and forearm length must support a reassignment.
                if(left>.12f&&left<.45f&&right>.12f&&right<.45f
                    &&Math.abs(sl-left)<.08f&&Math.abs(sr-right)<.08f
                    &&Math.abs(l-left)+Math.abs(r-right)>.20f
                    &&crossed+.16f<direct&&crossed<.32f){
                    exchange(a,6,10);exchange(a,7,11);exchange(a,21,23);exchange(a,22,24);
                    corrected=true;
                }
            }
            bridgeWrist(a,0,t);bridgeWrist(a,1,t);
            prev=a;time=t;
        }
    }

    // A bent knee alone is insufficient: require a planted lower leg and
    // a reduced vertical hip-to-ankle span relative to the visible leg length.
    static boolean bent(float[] a,int hip){
        float thigh=length(a,hip,hip+1),shin=length(a,hip+1,hip+2);
        float span=length(a,hip,hip+2);
        float drop=a[hip*2+1]-a[hip*2+5];
        return thigh>.18f&&shin>.18f&&drop>0&&drop<.89f*(thigh+shin)
            &&a[hip*2+3]-a[hip*2+5]>.4f*shin
            &&span*span<thigh*thigh+shin*shin+1.35f*thigh*shin;
    }
    private static boolean nearChest(float[] a){
        float dx=a[12]-a[20],dy=a[13]-a[21];
        float height=(a[13]+a[21])*.5f-a[41];
        float side=(a[12]+a[20])*.5f-a[40];
        return dx*dx+dy*dy<.30f*.30f && height>-.32f && height<.20f && Math.abs(side)<.32f;
    }
    private static boolean limb(int id){return id>=13&&id<=15||id>=17&&id<=19;}
    private static boolean arm(int id){return id>=5&&id<=7||id>=9&&id<=11||id>=21;}
    static final class Window {
        final ClipJudge model;
        final float[] sums;
        final int[] counts;
        int frames;
        float motion,peak;
        private int gentleFrames;
        long last=-1;
        final float[][] earlier;
        final long[] times;
        final float[] values;
        final PositiveHistory history;
        int stored,pairs,accepted,repairs,crossFrames,bentFrames,bentMatches;
        int leftMatches,rightMatches,chestFrames,chestMatches;
        float bendArmSum,usableWeight,depthWeightRatio;
        int openPairs,planarPairs,softBends,softMatches;
        float planarSum,softSum;
        private static boolean shallow(float[] a,int hip){
            if(bent(a,hip))return true;
            float thigh=length(a,hip,hip+1),shin=length(a,hip+1,hip+2);
            float span=length(a,hip,hip+2),drop=a[hip*2+1]-a[hip*2+5];
            return thigh>.18f&&shin>.18f&&drop>0&&drop<.965f*(thigh+shin)
                &&a[hip*2+3]-a[hip*2+5]>.42f*shin
                &&span*span<thigh*thigh+shin*shin+1.78f*thigh*shin;
        }
        private static boolean spread(float[] a){
            return Math.abs(a[12]-a[20])>.39f&&Math.abs(a[13]-a[21])<.45f;
        }
        private float highLeft=Float.NaN,highRight=Float.NaN;
        private float lowLeft=Float.NaN,lowRight=Float.NaN;
        float strongestDepth,strongestArm,strongestLeg;
        private boolean lowerMotion;
        private float baselineLeft=Float.NaN,baselineRight=Float.NaN;

        float bestResponse, bestVote=-1;
        Window(ClipJudge m){
            earlier=m.ids==null?null:new float[64][];
            times=m.ids==null?null:new long[64];
            values=m.ids==null?null:new float[m.descriptors.length/5];
            history=m.ids==null?null:new PositiveHistory(m.history);
            model=m;
            int size=m.ids==null?m.data.length/5*3:0;
            sums=new float[size];counts=new int[size];
        }
        void add(int i,float x){sums[i]+=x;counts[i]++;}
        float mean(int i){return counts[i]==0?Float.NaN:sums[i]/counts[i];}
        int spatialFrames,partialFrames,invalidFrames;
        final int[] visibleSide=new int[4];
        float coverage;
        String reason="few_frames";
        // Measure displacement relative to the same side's hip. Switching
        // between a visible hip and a two-hip midpoint must not count as motion.
        final float[] origin=new float[12];
        int seen;
        float threshold(){return model.boundary;}
        private final int[] timeline=new int[64*6];
        private int used;
        String trace(){
            StringBuilder data=new StringBuilder(" phaseTrace=");
            for(int i=0;i<used;i++)data.append(timeline[i]).append(i%6==5?';':',');
            return data.toString();
        }
        int clipped,rejected;
        void pose(float[] a,long offset,long half){pose(a,offset,half,0);}
        void pose(float[] a,long offset,long half,long crop){
            if(offset<=last || half<=0)return;
            last=offset;
            boolean second=offset>=half;
            if(crop<0){rejected++;a=null;}
            else if(crop!=0)clipped++;
            if(a==null){invalidFrames++;if(second)history.push(0);return;}
            if(reviewTransition){
                if(review==null)review=new PoseReview();
                review.add(a,offset,half,crop);
            }
            if(used<timeline.length){
                timeline[used++]=(int)offset;
                for(int i=0;i<5;i++){
                    float n=i==0?a[12]-a[20]:i==1?a[13]-a[41]:i==2?a[21]-a[41]:i==3?a[25]-a[29]:a[33]-a[37];
                    timeline[used++]=Float.isFinite(n)?Math.round(n*1000):-9999;
                }
            }
            if(!Float.isNaN(a[50]))spatialFrames++;
            if((a[12]-a[20])*(a[8]-a[16])<0)crossFrames++;
            if(nearChest(a))chestFrames++;
            if(shallow(a,12)||shallow(a,16))softBends++;
            if(bent(a,12)||bent(a,16))bentFrames++;
            float left=a[25]-a[29],right=a[33]-a[37];
            if(Float.isFinite(left)){
                highLeft=Float.isNaN(highLeft)?left:Math.max(highLeft,left);
                lowLeft=Float.isNaN(lowLeft)?left:Math.min(lowLeft,left);
            }
            if(Float.isFinite(right)){
                highRight=Float.isNaN(highRight)?right:Math.max(highRight,right);
                lowRight=Float.isNaN(lowRight)?right:Math.min(lowRight,right);
            }
            if(Float.isNaN(baselineLeft))baselineLeft=left;
            if(Float.isNaN(baselineRight))baselineRight=right;
            if(baselineLeft-left>.06f||baselineRight-right>.06f)lowerMotion=true;
            if(Float.isNaN(a[8]+a[16]+a[24]+a[32]))partialFrames++;
            for(int side=0;side<2;side++){
                int arm=8+side*8,leg=24+side*8;
                if(!Float.isNaN(a[arm]+a[arm+2]+a[arm+4]+a[leg]+a[leg+2]+a[leg+4]))
                    visibleSide[side+(second?2:0)]++;
            }

            for(int k=0;k<4;k++){
                int joint=6+4*k,hip=12+(k%2)*4;
                for(int axis=0;axis<3;axis++){
                    int index=k*3+axis,bit=1<<index;
                    float delta=axis==2?a[50+joint]-a[50+hip]:a[2*joint+axis]-a[2*hip+axis];
                    if(Float.isNaN(delta))continue;
                    if((seen&bit)==0){origin[index]=delta;seen|=bit;}
                    else motion=Math.max(motion,Math.abs(delta-origin[index]));
                }
            }
            frames++;
            // The phase spacing is an approximation. Pair actual samples by
            // song time, never by camera frame number or mean joint location.
            if(!second){
                if(stored==earlier.length){
                    for(int i=0;i<stored/2;i++){times[i]=times[2*i];earlier[i]=earlier[2*i];}
                    stored/=2;
                }
                times[stored]=offset;earlier[stored++]=a;
                return;
            }
            int nearest=-1;long distance=Long.MAX_VALUE;
            for(int i=0;i<stored;i++){
                long gap=Math.abs(times[i]-(offset-half));
                if(gap<distance){distance=gap;nearest=i;}
            }
            if(nearest<0||distance>Math.min(200,Math.max(80,half/3))){history.push(0);return;}
            compare(earlier[nearest],a);
            if(reviewTransition&&bestResponse<=model.boundary&&accepted>=1&&motion>=.10f)
                transitionEvidence(earlier[nearest],a);
        }
        float rawScore=Float.NaN,correlation=Float.NaN;
        String source="?";
        private double sx,sy,sz,power,steps;
        private float px,py,pz;
        private int closeSteps;
        float roughness=Float.NaN,beforeDevice=Float.NaN;
        private static float ramp(float value,float lo,float hi){
            return Math.max(0f,Math.min(1f,(value-lo)/(hi-lo)));
        }
        float distance=Float.NaN,baseScore=Float.NaN,energyRatio=Float.NaN;
        void acceleration(long time,double fraction,float x,float y,float z,double gyro){
            acceleration(time,fraction,x,y,z,gyro,"?");
        }
        void acceleration(long time,double fraction,float x,float y,float z,double gyro,String input){
            if(time<=last||!(Math.abs(x)+Math.abs(y)+Math.abs(z)<400)||x==0&&y==0&&z==0)return;
            if(frames==0)source=input;
            else if(!source.equals(input))return;
            // Adjacent acceleration changes relative to centered signal power.
            // Do not interpret packet gaps as violent motion.
            if(frames>0 && time-last<=45){
                double dx=x-px,dy=y-py,dz=z-pz;
                steps+=dx*dx+dy*dy+dz*dz;closeSteps++;
            }
            px=x;py=y;pz=z;sx+=x;sy+=y;sz+=z;power+=x*x+y*y+z*z;
            last=time;
            int n=sums.length/3,k=Math.min(n-1,Math.max(0,(int)(fraction*n)));
            add(k,x);add(k+n,y);add(k+2*n,z);
            peak=Math.max(peak,(float)gyro);frames++;
            if(gyro>=.18)gentleFrames++;
        }
        // Only the three sampled acceleration channels. Direction and deviation need independent calibration.
        float hand(){
            if(frames<3)return Float.NaN;
            // Low angular speed needs sustained motion and a change in measured acceleration.
            if(peak<.45f){
                if(gentleFrames<3)return 0;
                double span2=0;
                int bins=sums.length/3;
                for(int axis=0;axis<3;axis++){
                    double lo=Double.POSITIVE_INFINITY,hi=Double.NEGATIVE_INFINITY;
                    for(int i=axis*bins;i<(axis+1)*bins;i++)if(counts[i]>0){
                        double v=mean(i);lo=Math.min(lo,v);hi=Math.max(hi,v);
                    }
                    if(hi>lo)span2+=(hi-lo)*(hi-lo);
                }
                if(span2<.25)return 0;
            }
            double err=0;int used=0;
            for(int i=0;i<sums.length;i++)if(counts[i]>0 && model.weights[i]>0){
                double d=mean(i)-model.data[i];err+=d*d*model.weights[i];used++;
            }
            if(used<sums.length*.55)return Float.NaN;
            distance=(float)Math.sqrt(err/used);
            rawScore=(float)Math.max(0,Math.min(1,(1.65-distance)/1.2));
            float previous=gripMatch();beforeDevice=previous;
            if(!("PHONE".equals(source)||"PAD".equals(source)) || Float.isNaN(correlation))return previous;
            baseScore=Math.max(0f,Math.min(1f,(model.high-distance)/(model.high-model.low)));
            // Android still approximates motion energy and direction. Never boost a
            // stationary, clearly reversed or poorly sampled clip.
            if(correlation<=-.65f || energyRatio<.10f)return Math.min(previous,.20f);
            double variance=power-(sx*sx+sy*sy+sz*sz)/frames;
            if(frames>=16 && closeSteps>=.8*(frames-1) && variance>0)
                roughness=(float)(steps*frames/(variance*closeSteps));
            return deviceScore(previous,baseScore,correlation,energyRatio,roughness,"PHONE".equals(source));
        }

        static float deviceScore(float previous,float base,float corr,float energy,float noise,boolean phone){
            // Continuous direction penalty. Below the old threshold require
            // both a convincing distance match and dense, coherent input.
            float adjusted=phone?base+.09f:base*1.06f;
            float confidence=ramp(corr,-.16f,.18f);
            float evidence=ramp(base,.25f,.65f)*ramp(energy,.12f,.55f)*(1-ramp(energy,2f,3f));
            float continuity=Float.isNaN(noise)?0f:1-ramp(noise,.85f,1.5f);
            float reliability=1-(1-evidence*continuity)*(1-ramp(corr,.10f,.18f));
            float ceiling=.65f+.35f*ramp(corr,.32f,.44f);
            float candidate=Math.min(ceiling,adjusted)*confidence*reliability*ramp(base,.15f,.25f);
            // A smooth, close match can survive grip rotation, at most B.
            // Keep reversed, erratic and out-of-range samples outside this path.
            if (!Float.isNaN(noise)) {
                float smooth=1-ramp(noise,.30f,.62f);
                float strength=ramp(energy,.20f,.48f)*(1-ramp(energy,1.55f,2.05f));
                float direction=ramp(corr,-.49f,-.35f);
                float fit=ramp(base,.38f,.58f)*(.42f+.16f*ramp(base,.58f,.78f));
                candidate=Math.max(candidate,fit*smooth*strength*direction);
            }
            if(energy<.22f)candidate=Math.min(.4f,candidate);
            float result=Math.max(previous,candidate);
            // Smooth support across grades, with diminishing effect near a perfect match.
            if (!Float.isNaN(noise) && result>0 && result<1 && energy>=.22f) {
                float stable=1-ramp(noise,.45f,.90f);
                float amplitude=ramp(energy,.22f,.50f)*(1-ramp(energy,1.60f,2.25f));
                float aligned=ramp(corr,-.36f,.10f);
                float quality=ramp(base,.36f,.78f)*stable*amplitude*aligned;
                result+=.52f*quality*result*(1-result);
            }
            if(!Float.isNaN(noise) && noise>1.25f && corr<.5f){
                float weight=ramp(noise,1.25f,1.75f)*(1-ramp(corr,.25f,.5f));
                result-=weight*Math.max(0f,result-.20f);
            }
            return result;
        }

        // Remove a constant gravity/grip bias over the clip. Compare the whole
        // timed trajectory; allow one small rotation, never independent axis flips.
        private float gripMatch(){
            int n=sums.length/3,seen=0;
            double ax=0,ay=0,az=0,bx=0,by=0,bz=0;
            for(int k=0;k<n;k++)if(counts[k]>0){
                ax+=mean(k);ay+=mean(n+k);az+=mean(2*n+k);
                bx+=model.data[k];by+=model.data[n+k];bz+=model.data[2*n+k];seen++;
            }
            if(seen<3 || seen<n*.6)return rawScore;
            ax/=seen;ay/=seen;az/=seen;bx/=seen;by/=seen;bz/=seen;
            double aa=0,bb=0,dot=0,cx=0,cy=0,cz=0;
            for(int k=0;k<n;k++)if(counts[k]>0){
                double x=mean(k)-ax,y=mean(n+k)-ay,z=mean(2*n+k)-az;
                double u=model.data[k]-bx,v=model.data[k+n]-by,w=model.data[k+2*n]-bz;
                aa+=x*x+y*y+z*z;bb+=u*u+v*v+w*w;
                dot+=x*u+y*v+z*w;cx+=y*w-z*v;cy+=z*u-x*w;cz+=x*v-y*u;
            }
            if(aa<seen*.06)return 0;
            if(bb<seen*.12)return rawScore;
            double norm=Math.sqrt(aa*bb);
            energyRatio=(float)Math.sqrt(aa/bb);
            correlation=(float)(dot/norm);
            // Strongly reversed trajectories remain misses. Weak correlation
            // alone is not evidence against the weighted classifier.
            if(correlation<=-.65f)return Math.min(.20f,rawScore);
            if(correlation<=0)return rawScore;
            double cross=Math.sqrt(cx*cx+cy*cy+cz*cz);
            double angle=Math.min(Math.PI/6,Math.atan2(cross,dot));
            double aligned=(dot*Math.cos(angle)+cross*Math.sin(angle))/norm;
            double amplitude=Math.sqrt(Math.min(aa,bb)/Math.max(aa,bb));
            double shape=Math.max(0,(aligned-.28)/.72)*Math.min(1,amplitude/.60);
            // Do not upgrade weakly correlated or grossly mismatched movement.
            double limit=Math.min(1,Math.min(amplitude*3,correlation*2.5));
            if(correlation>=.60 && amplitude>=.22 && gentleFrames>=3)
                shape=Math.max(shape,Math.min(.65,(aligned-.28)/.72));
            return Math.max(rawScore,(float)Math.min(limit,shape));
        }
        private float feature(int p,float[] frame){
            int[] d=model.descriptors;
            int a=2*d[p+2],b=2*d[p+3];
            if(d[p]==0)return frame[a]-frame[b];
            if(d[p]==1)return frame[a+1]-frame[b+1];
            if(d[p]==2)return frame[50+d[p+2]]-frame[50+d[p+3]];
            if(d[p]!=3)return Float.NaN;
            int c=2*d[p+4];
            double x=frame[a]-frame[b],y=frame[a+1]-frame[b+1],u=frame[c]-frame[b],v=frame[c+1]-frame[b+1];
            double z=frame[50+d[p+2]]-frame[50+d[p+3]];
            double w=frame[50+d[p+4]]-frame[50+d[p+3]];
            if(Double.isNaN(z+w)){z=0;w=0;}
            double l=x*x+y*y+z*z,r=u*u+v*v+w*w;
            if(l<.0001||r<.0001)return Float.NaN;
            double cosine=(x*u+y*v+z*w)/Math.sqrt(l*r);
            return (float)Math.toDegrees(Math.acos(Math.max(-1,Math.min(1,cosine))));
        }
        private void compare(float[] first,float[] second){
            pairs++;
            for(int id=0;id<values.length;id++){
                int p=id*5;
                values[id]=feature(p,model.descriptors[p+1]==0?first:second);
            }
            double sum=0,norm=0,possible=0;int votes=0;
            double depth=0,depthWeight=0,upper=0,upperWeight=0,legs=0,legWeight=0;
            int arms=0,lower=0;
            double planar=0,planarWeight=0,flat=0,flatWeight=0;
            for(int i=0;i<model.ids.length;i++){
                int id=model.ids[i],p=id*5,t=model.descriptors[p];
                if(t>3||(t==2&&Float.isNaN((model.descriptors[p+1]==0?first:second)[50])))continue;
                float w=model.weights[i];possible+=Math.abs(w);
                float v=values[id];if(Float.isNaN(v))continue;
                float signed=v>=model.data[i]?w:-w;
                sum+=signed;norm+=Math.abs(w);votes++;
                if(t==2){depth+=signed;depthWeight+=Math.abs(w);}
                int a=model.descriptors[p+2],b=model.descriptors[p+3],c=t==3?model.descriptors[p+4]:0;
                if(t!=2){flat+=signed;flatWeight+=Math.abs(w);}
                if(limb(a)||limb(b)||limb(c)){
                    if(!arm(a)&&!arm(b)&&!arm(c)){legs+=signed;legWeight+=Math.abs(w);lower++;}
                }else if(arm(a)||arm(b)||arm(c)){
                    upper+=signed;upperWeight+=Math.abs(w);arms++;
                    if(t!=2){planar+=signed;planarWeight+=Math.abs(w);}
                }
            }
            float fraction=possible>0?(float)(norm/possible):0;
            boolean oneSide=votes>=100 && partialFrames*2>=frames && spatialFrames*2>=frames
                && ((visibleSide[0]>=2&&visibleSide[2]>=2)||(visibleSide[1]>=2&&visibleSide[3]>=2));
            if(norm<=0||fraction<(oneSide?.20f:.60f)){history.push(0);return;}
            accepted++;
            // Unsupported descriptors abstain; coverage is checked above.
            usableWeight=(float)(possible/model.normalizer);
            depthWeightRatio=(float)(depthWeight/model.normalizer);
            // One rule for every captured pair. Missing landmarks abstain;
            // the package supplies the thresholds and relative vote weights.
            float vote=(float)(sum/norm);
            boolean armMatch=arms>=15&&upperWeight>0&&upper/upperWeight>Math.max(.06,model.boundary);
            // When wrists occlude each other, compare the close/open transition
            // across both phases. Do not treat a held pose as a transition.
            boolean near=nearChest(first)||nearChest(second);
            boolean transition=(nearChest(first)&&spread(second))||(nearChest(second)&&spread(first));
            if(fraction>=.70f&&depth<0&&depthWeightRatio>=.20f&&near&&arms>=15){
                if(transition)openPairs++;
                if(flatWeight>0&&flat>0&&planarWeight>.025*model.normalizer&&planar>0){
                    planarPairs++;
                    planarSum+=(float)(planar/planarWeight);
                }
            }
            if(fraction>=.65f&&lower>=15&&arms>=15&&planarWeight>.03*model.normalizer
                    &&planar>.08*planarWeight&&(shallow(first,12)||shallow(second,12)
                    ||shallow(first,16)||shallow(second,16))){
                softMatches++;softSum+=(float)(planar/planarWeight);
            }
            // A monocular depth conflict can obscure a real chest crossing.
            if(fraction>=.70f&&armMatch&&depthWeightRatio>=.25f&&depth<0
                    &&(nearChest(first)||nearChest(second))&&sum-depth>0){
                chestMatches++;
                if(chestMatches>=2&&chestFrames>=2){
                    double visible=Math.max(.35*model.normalizer,possible-depthWeight);
                    float alternative=(float)((sum-depth+.15*depth)/visible);
                    vote=Math.max(vote,alternative);
                }
            }
            if(vote>bestVote){
                strongestDepth=(float)(depth/model.normalizer);
                strongestArm=upperWeight==0?0:(float)(upper/upperWeight);
                strongestLeg=legWeight==0?0:(float)(legs/legWeight);
                bestVote=vote;
            }
            // Bent-leg alternative: require movement and repeatable upper-body agreement.
            // A negative straight-leg vote must not veto a supported shallow bend.
            if(fraction>=.60f&&armMatch&&lower>=15&&legWeight>=.05*model.normalizer){
                boolean l=bent(first,12)||bent(second,12),r=bent(first,16)||bent(second,16);
                if(l)leftMatches++;
                if(r)rightMatches++;
                if(l||r){bendArmSum+=(float)(upper/upperWeight);bentMatches++;}
            }
            float response=history.push(vote);
            if(accepted==1||response>bestResponse){
                coverage=fraction;
                bestResponse=response;

            }
        }
        // Compare the actual change between two poses against the model's
        // phase-specific inequalities. Constant or missing features abstain.
        boolean reviewTransition;
        private int changingRules,positiveTransitions;
        private double changingWeight,directionVote;
        private void transitionEvidence(float[] start,float[] end){
            double weight=0,sum=0;
            int rules=0;
            int[] d=model.descriptors;
            for(int i=0;i<model.ids.length;i++){
                int p=5*model.ids[i],t=d[p];
                if(t>3||!(arm(d[p+2])||arm(d[p+3])||t==3&&arm(d[p+4])))continue;
                float x=feature(p,start),y=feature(p,end);
                if(!Float.isFinite(x+y)||Math.abs(x-y)<(t==3?6f:.04f)
                        ||(x>=model.data[i])==(y>=model.data[i]))continue;
                float w=model.weights[i];
                sum+=(d[p+1]==0)==(x>y)?w:-w;
                weight+=Math.abs(w);
                rules++;
            }
            if(rules<12||weight<=0)return;
            if(sum>.08*weight)positiveTransitions++;
            directionVote+=sum;
            changingWeight+=weight;
            changingRules+=rules;
        }
        // Retain references only in the central camera window. Recheck after
        // a miss, without fetching another frame or waiting on another clip.
        private PoseReview review;
        private static final class PoseReview{
            final float[][] frame=new float[64][];
            final long[] stamp=new long[64],mask=new long[64];
            int size;
            boolean armClipped;
            long half;
            void add(float[] a,long offset,long h,long crop){
                if(size==frame.length){
                    for(int i=0;i<size/2;i++){
                        frame[i]=frame[2*i];stamp[i]=stamp[2*i];mask[i]=mask[2*i];
                    }
                    size/=2;
                }
                armClipped|=(crop&((15L<<13)|(63L<<17)))!=0;
                half=h;frame[size]=a;stamp[size]=offset;mask[size++]=crop;
            }
            float returnArc(){
                float peak=-Float.MAX_VALUE,initial=0,drop=0,closure=0,span=0,peakL=0,peakR=0;
                int wide=0,after=0;
                boolean wrist=false;float startY=Float.NaN;int tracked=13;boolean descended=false;
                for(int i=0;i<size;i++){
                    float[] a=frame[i];
                    // Use the same joint pair throughout, never splice an
                    // extrapolated wrist onto a measured elbow trajectory.
                    float l=a[8]-a[10],r=a[18]-a[16];
                    if(!(l>.04f&&r>.04f))continue;
                    float y=(a[11]-a[9]+a[19]-a[17])*.5f;
                    if(!Float.isFinite(y))continue;
                    if(wide++==0)initial=y;
                    if(y>peak){
                        peak=y;span=l+r;after=0;drop=0;closure=0;peakL=l;peakR=r;
                        wrist=Float.isFinite(a[13]+a[21]);
                        tracked=Float.isFinite(a[13])?13:21;
                        startY=a[tracked]-a[tracked-4];descended=false;
                    }
                    if(!Float.isFinite(a[tracked]))startY=Float.NaN;
                    if(stamp[i]<half||peak-y<.025f||span-l-r<.035f)continue;
                    if(l>=peakL||r>=peakR)continue;
                    if(startY-(a[tracked]-a[tracked-4])>.12f)descended=true;
                    after++;drop=Math.max(drop,peak-y);closure=Math.max(closure,span-l-r);
                }
                if(wide<4||after<1||drop<.045f)return 0;
                // If already spread at entry, require both elbows closing and
                // one continuously visible wrist descending.
                if(!wrist&&peak-initial<.08f&&(!descended||after<2||drop<.08f||closure<.08f))return 0;
                return reviewScore(.5f*(ramp(drop,.045f,.18f)+ramp(closure,.035f,.22f)));
            }
            float sweep(int side){
                int shoulder=8+side*8,elbow=shoulder+2,hand=elbow+2;
                int dir=side==0?-1:1,across=0,extended=0;
                float start=Float.POSITIVE_INFINITY,end=0,reach=0;
                for(int i=0;i<size;i++){
                    float[] a=frame[i];
                    float x=dir*(a[hand]-a[shoulder]),ex=dir*(a[elbow]-a[shoulder]);
                    float y=a[hand+1]-a[shoulder+1];
                    if(!Float.isFinite(ex))continue;
                    if(stamp[i]>=half&&ex>.12f&&a[elbow+1]-a[shoulder+1]>-.28f)
                        reach=Math.max(reach,ex);
                    if(!Float.isFinite(x+y))continue;
                    if(stamp[i]<half&&x<0&&y>-.32f){
                        start=Math.min(start,x);across++;
                    }
                    if(stamp[i]>=half&&x>.12f&&ex>.07f&&y>-.42f){
                        end=Math.max(end,x);reach=Math.max(reach,ex);extended++;
                    }
                }
                if(across<2||extended<2||reach<.12f||end-start<.42f)return 0;
                return reviewScore(.5f*(ramp(end-start,.42f,.85f)+ramp(reach,.12f,.28f)));
            }
            Window reflected(ClipJudge m){
                Window w=new Window(m);
                for(int n=0;n<size;n++){
                    float[] src=frame[n],dst=new float[75];
                    for(int i=0;i<25;i++){
                        int j=i>=4&&i<20?4+((i-4)^4):i>=21?21+((i-21)^2):i;
                        dst[2*i]=-src[2*j];dst[2*i+1]=src[2*j+1];dst[50+i]=src[50+j];
                    }
                    w.pose(dst,stamp[n],half,mask[n]);
                }
                return w;
            }
        }
        // Same score range for every supported camera review. Evidence
        // gates run first, so missing or contradictory poses still score zero.
        private static float reviewScore(float quality){
            return .28f+.72f*Math.max(0f,Math.min(1f,quality));
        }
        float reviewMiss(){
            if(review==null||rejected>0||review.size<5||accepted<3||motion<.15f
                    ||accepted*4<pairs*3||spatialFrames*2<frames)return 0;
            if(model.closesArms){
                float arc=review.returnArc();
                if(arc>0){reason="return_arc";return arc;}
            }
            if(!review.armClipped)return 0;
            Window w=review.reflected(model);
            float match=w.camera();
            if(w.accepted<3||w.coverage<.60f)return 0;
            if(match==0&&model.raisedCrossSide>=0
                    &&(w.bestResponse>=.5f*w.threshold()&&w.strongestArm>0
                    ||softBends*2>=frames&&softBends>=3)){
                float sweep=review.sweep(1-model.raisedCrossSide);
                if(sweep>0){reason="visible_sweep";return sweep;}
            }
            if(w.bestResponse>w.threshold()&&w.strongestArm>0
                    ||"shallow_bend".equals(w.reason)&&w.strongestArm>.10f){
                reason="reflected_"+w.reason;
                return match;
            }
            return 0;
        }
        float partialMotion(){
            if(rejected!=0||motion<.15f||accepted<3||accepted*4<pairs*3
                    ||positiveTransitions<2||changingRules<60||changingWeight<=0)return 0;
            float support=(float)(directionVote/changingWeight);
            if(support<.20f)return 0;
            return reviewScore(ramp(support,.20f,.55f));
        }
        // Anticipated movement: keep at least 75% overlap with the original
        // interval. Require independent arm evidence inside the nominal clip.
        static long leadMs(long half){return Math.min(300,half/2);}
        float anticipatedCredit(Window lead){
            if(lead==null||accepted<3||motion<.15f||strongestArm<.05f
                    ||rejected>0||lead.rejected>0||lead.frames*4<frames*3
                    ||lead.accepted<3||lead.accepted*4<lead.pairs*3)return 0;
            float score=lead.camera();
            if(lead.coverage<.65f||lead.motion<.15f)return 0;
            return score;
        }
        float camera(){
            if(rejected>0&&rejected*3>=frames+invalidFrames){reason="excess_crop";return 0;}
            if(frames<3)return 0;
            if(pairs==0){reason="missing_phase";return 0;}
            if(motion<.035f){reason="stationary";return 0;}
            if(accepted==0){reason="low_visibility";return 0;}
            reason=coverage<.60f?"partial_votes":"votes";
            float result=bestResponse<=model.boundary?0:
                    Math.min(1f,.28f+3.5f*(bestResponse-model.boundary));
            boolean bend=(leftMatches>=2&&highLeft-lowLeft>.065f)
                    ||(rightMatches>=2&&highRight-lowRight>.065f);
            if(bend&&motion>=.10f&&bentFrames>=3&&bentMatches>=Math.max(2,(pairs+2)/3)){
                float arm=bendArmSum/bentMatches;
                float substitute=reviewScore(ramp(arm,.07f,.35f));
                if(bentMatches*2<pairs||!lowerMotion)substitute=reviewScore(ramp(arm,.07f,.45f));
                if(substitute>result){reason="partial_bend";result=substitute;}
            }
            // A brief dip may straddle the clip boundary. One strong paired
            // match needs two actual bent frames and an independent arm vote.
            if(motion>=.15f&&accepted>=2&&bentFrames>=2&&bentMatches>=1
                    &&bendArmSum/bentMatches>=.12f&&strongestArm>=.10f){
                float credit=reviewScore(ramp(bendArmSum/bentMatches,.12f,.38f));
                if(credit>result){result=credit;reason="brief_bend";}
            }
            boolean legChange=highLeft-lowLeft>.04f||highRight-lowRight>.04f;
            if(legChange&&softBends>=3&&softMatches>=2&&motion>=.15f){
                float credit=reviewScore(ramp(softSum/softMatches,.08f,.36f));
                if(credit>result){result=credit;reason="shallow_bend";}
            }
            if(chestFrames>=2&&motion>=.12f&&accepted>=3&&openPairs>=2
                    &&(planarPairs>=2||chestMatches>=2)){
                float quality=planarSum/Math.max(1,planarPairs);
                float credit=reviewScore(ramp(quality,.02f,.32f));
                if(credit>result){result=credit;reason="chest_transition";}
            }
            float credit=occlusionCredit(accepted,pairs,motion,usableWeight,chestFrames,openPairs,
                    strongestDepth,strongestArm,strongestLeg,bestVote,softBends,softMatches,lowerMotion);
            if(credit>result){
                reason=strongestDepth<-.08f&&openPairs>=2?"chest_depth_conflict":"upper_body_support";
                result=credit;
            }
            return result;
        }
        // Only recover modest credit when an observed transition conflicts with depth
        // or a leg vote. Never turn motion magnitude alone into a match.
        static float occlusionCredit(int valid,int pairs,float motion,float usable,int chest,int opened,
                float depth,float arm,float leg,float vote,int shallow,int matches,boolean lowered){
            if(valid<3||valid*4<pairs*3||motion<.15f||usable<.40f)return 0;
            if(chest>=3&&opened>=Math.max(2,(valid+1)/2)&&depth<-.08f
                    &&vote-depth>0&&arm>-.15f)
                return reviewScore(ramp(arm,.02f,.38f));
            if(leg>=-.04f||arm<.12f)return 0;
            if(lowered&&vote>-.03f&&arm>=.14f)
                return reviewScore(ramp(arm,.14f,.42f));
            if(shallow>=1&&matches>=1&&leg<-.20f&&arm>=.18f)
                return reviewScore(ramp(arm,.18f,.42f));
            return 0;
        }
        String diagnostic(){
            return " clipped="+clipped+" rejected="+rejected+" pairs="+pairs+" valid="+accepted+" strongest="+bestVote
                +" response="+bestResponse+" threshold="+model.boundary+" history="+model.history
                +" usable="+usableWeight+" depthWeight="+depthWeightRatio
                +" openPairs="+openPairs+" planarPairs="+planarPairs+" softBends="+softBends+" softMatches="+softMatches
                +" chestFrames="+chestFrames+" chestPairs="+chestMatches
                +" bendArm="+(bendArmSum/Math.max(1,bentMatches))
                +" crossed="+crossFrames+" reassigned="+repairs+" bent="+bentFrames
                +" lowered="+lowerMotion+" bendPairs="+bentMatches+" depthVote="+strongestDepth
                +" armRatio="+strongestArm+" legRatio="+strongestLeg;
        }
    }
    static String grade(float v,boolean gold){
        return v>=.7f?(gold?"Y":"A"):v>=.55f?"B":v>=.4f?"C":v>=.25f?"D":"X";
    }
}

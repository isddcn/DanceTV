package com.isdd.dancetv;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;

/** Time-aligned reference poses, extracted from the user's own song video. */
final class CameraPoseReference {
    private static final int[][] LIMBS={{11,13},{13,15},{12,14},{14,16},{23,25},{25,27},{24,26},{26,28}};
    private static final int[] MIRROR={2,3,0,1,6,7,4,5,8};
    private static final float[] WEIGHTS={1.5f,1.6f,1.5f,1.6f,1f,1f,1f,1f,.7f};
    private static final int FEATURES=9;
    private static final long MAX_REFERENCE_GAP=250;
    private final ArrayList<Frame>[] coaches;

    private static final class Frame {
        final long time; final float[] data;
        Frame(long time,float[] data){this.time=time;this.data=data;}
    }

    /** Reference JSON contains screen-relative unit limb directions and confidence. */
    @SuppressWarnings("unchecked")
    CameraPoseReference(byte[] raw,String expectedMap) throws Exception {
        JSONObject json=new JSONObject(new String(raw,java.nio.charset.StandardCharsets.UTF_8));
        if(json.optInt("format")!=1||!expectedMap.equalsIgnoreCase(json.optString("map")))throw new IllegalArgumentException("Invalid camera pose reference");
        JSONArray all=json.getJSONArray("coaches");
        if(all.length()<1||all.length()>6)throw new IllegalArgumentException("Invalid coach count");
        coaches=new ArrayList[all.length()];
        for(int coach=0;coach<coaches.length;coach++){
            coaches[coach]=new ArrayList<>();
            JSONArray rows=all.getJSONArray(coach);
            if(rows.length()>40000)throw new IllegalArgumentException("Too many pose samples");
            long previous=Long.MIN_VALUE;
            for(int i=0;i<rows.length();i++){
                JSONArray row=rows.getJSONArray(i);
                if(row.length()!=FEATURES*3+1)continue;
                long time=row.getLong(0);if(time<=previous)continue;
                float[] data=new float[FEATURES*3];
                for(int j=0;j<data.length;j++){
                    float v=(float)row.optDouble(j+1,0);
                    data[j]=Float.isNaN(v)||Float.isInfinite(v)?0:v;
                }
                // Empty or unusable samples must not suppress a valid .gesture.
                int usable=0,arms=0;
                for(int j=0;j<data.length;j+=3){
                    float norm=data[j]*data[j]+data[j+1]*data[j+1];
                    if(data[j+2]<.35f||norm<.5f||norm>1.5f){data[j+2]=0;continue;}
                    usable++;
                    if(j<12)arms|=j<6?1:2;
                }
                if(arms==0||usable<(arms==3?5:4))continue;
                coaches[coach].add(new Frame(time,data));previous=time;
            }
        }
    }

    boolean covers(int coach,long start,long end){
        if(coach<0||coach>=coaches.length)return false;
        ArrayList<Frame> rows=coaches[coach];
        int i=lowerBound(rows,start-MAX_REFERENCE_GAP);
        return i<rows.size()&&rows.get(i).time<=end+MAX_REFERENCE_GAP;
    }

    static float[] features(float[][] p,float aspect){
        float[] v=new float[FEATURES*3];
        long crop=ClipJudge.cropMask(p);
        if(crop<0)return v;
        float vertical=1/Math.max(.25f,Math.min(3f,aspect));
        for(int i=0;i<LIMBS.length;i++){
            if((crop&((1L<<LIMBS[i][0])|(1L<<LIMBS[i][1])))!=0)continue;
            float[] a=p[LIMBS[i][0]],b=p[LIMBS[i][1]];
            fill(v,i,b[1]-a[1],(b[0]-a[0])*vertical,Math.min(a[2],b[2]));
        }
        float x=(p[23][1]+p[24][1]-p[11][1]-p[12][1])*.5f;
        float y=(p[23][0]+p[24][0]-p[11][0]-p[12][0])*.5f*vertical;
        fill(v,8,x,y,Math.min(Math.min(p[11][2],p[12][2]),Math.min(p[23][2],p[24][2])));
        return v;
    }

    private static void fill(float[] out,int i,float x,float y,float confidence){
        float length=(float)Math.hypot(x,y);
        if(length<.006f||confidence<.35f||Float.isNaN(length)||Float.isInfinite(length))return;
        out[i*3]=x/length;out[i*3+1]=y/length;out[i*3+2]=confidence;
    }

    /** Returns -1 when the pose or reference is not sufficiently observable. */
    float evaluate(int coach,long at,float[] current,float[] previous,long previousAt,int slack){
        if(coach<0||coach>=coaches.length)return -1;
        ArrayList<Frame> rows=coaches[coach];if(rows.isEmpty())return -1;
        int center=lowerBound(rows,at-slack),limit=lowerBound(rows,at+slack);
        float best=-1;
        for(int index=Math.max(0,center-2);index<Math.min(rows.size(),limit+2);index++){
            Frame ref=rows.get(index);
            if(Math.abs(ref.time-at)>MAX_REFERENCE_GAP+slack)continue;
            float pose=poseScore(current,ref.data);
            if(pose<0)continue;
            float score=pose;
            long interval=at-previousAt;
            if(previous!=null&&interval>=45&&interval<=280){
                Frame before=nearest(rows,ref.time-interval);
                if(before!=null&&before.time<ref.time){
                    float movement=motionScore(previous,current,before.data,ref.data);
                    if(movement>=0){score=pose*.76f+movement*.24f;if(movement<.10f)score=Math.min(score,.32f);}
                }
            }
            // A modest timing tolerance, but distant poses have a small cost.
            score-=Math.max(0,Math.abs(ref.time-at)-slack)/4000f;
            best=Math.max(best,Math.max(0,score));
        }
        return best;
    }

    private static float poseScore(float[] player,float[] reference){
        float weighted=0,weights=0,armTotal=0,armWeight=0;
        float[] sideTotal=new float[2],sideWeight=new float[2];
        int valid=0;
        for(int i=0;i<FEATURES;i++){
            int a=MIRROR[i]*3,b=i*3;
            if(player[a+2]<.40f||reference[b+2]<.35f)continue;
            float dot=player[a]*reference[b]+player[a+1]*reference[b+1];
            // Cosine gives ordinary joint-angle differences a gradual penalty, while
            // strongly reversed limbs still contribute essentially no similarity.
            float similarity=Math.max(0,Math.min(1,(dot+.15f)/1.15f));
            float weight=WEIGHTS[i]*Math.min(player[a+2],reference[b+2]);
            weighted+=weight*similarity;weights+=weight;valid++;
            if(i<4){
                armTotal+=weight*similarity;armWeight+=weight;
                int side=i<2?0:1;sideTotal[side]+=weight*similarity;sideWeight[side]+=weight;
            }
        }
        boolean bothArms=sideWeight[0]>0 && sideWeight[1]>0;
        if(valid<(bothArms?5:4) || armWeight<=0 || weights<=0)return -1;
        float arms=armTotal/armWeight,body=weighted/weights;
        if(!bothArms)return Math.min(.86f,body*.65f+arms*.35f);
        float weakestArm=Math.min(sideTotal[0]/sideWeight[0],sideTotal[1]/sideWeight[1]);
        return Math.min(body*.65f+arms*.35f,.42f+.58f*weakestArm);
    }

    private static float motionScore(float[] oldPlayer,float[] player,float[] oldRef,float[] ref){
        float total=0,weight=0;
        for(int i=0;i<FEATURES;i++){
            int a=MIRROR[i]*3,b=i*3;
            if(Math.min(player[a+2],oldPlayer[a+2])<.4f||Math.min(ref[b+2],oldRef[b+2])<.35f)continue;
            float rx=ref[b]-oldRef[b],ry=ref[b+1]-oldRef[b+1];
            float referenceMotion=(float)Math.hypot(rx,ry);
            if(referenceMotion<.16f)continue; // static reference is evaluated by posture
            float px=player[a]-oldPlayer[a],py=player[a+1]-oldPlayer[a+1];
            float playerMotion=(float)Math.hypot(px,py);
            float agreement=0;
            if(playerMotion>=.06f){
                float dot=(px*rx+py*ry)/(playerMotion*referenceMotion);
                float ratio=Math.min(playerMotion/referenceMotion,referenceMotion/playerMotion);
                agreement=Math.max(0,dot)*(.55f+.45f*ratio);
            }
            float w=WEIGHTS[i]*referenceMotion;
            total+=agreement*w;weight+=w;
        }
        return weight<.25f?-1:total/weight;
    }

    private static Frame nearest(ArrayList<Frame> rows,long at){
        int i=lowerBound(rows,at);Frame a=i<rows.size()?rows.get(i):null,b=i>0?rows.get(i-1):null;
        Frame f=a==null?b:b==null?a:Math.abs(a.time-at)<Math.abs(b.time-at)?a:b;
        return f!=null&&Math.abs(f.time-at)<=MAX_REFERENCE_GAP?f:null;
    }
    private static int lowerBound(ArrayList<Frame> rows,long time){
        int low=0,high=rows.size();
        while(low<high){int mid=(low+high)>>>1;if(rows.get(mid).time<time)low=mid+1;else high=mid;}
        return low;
    }
}

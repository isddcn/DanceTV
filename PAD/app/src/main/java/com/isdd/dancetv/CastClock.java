package com.isdd.dancetv;

// Compare player positions only. The calibrated output latencies are constant within a round.
final class CastClock {
    private long next,last;
    private int lastVideo,lastAudio;
    private float applied,filtered;
    private int samples;
    boolean disabled;
    void reset(){last=next=0;applied=1;filtered=0;samples=0;disabled=false;}
    float update(long now,int video,int audio,int offset){
        if(disabled||now<next||audio<500||video<500)return Float.NaN;
        long dt=now-last;
        boolean jump=last!=0&&(dt>750||Math.abs(video-lastVideo-dt)>130||Math.abs(audio-lastAudio-dt)>130);
        last=now;lastVideo=video;lastAudio=audio;
        next=now+250;
        if(jump){
            samples=0;filtered=0;
            if(applied==1)return Float.NaN;
            return applied=1;
        }
        int error=video-offset-audio;
        if(Math.abs(error)>1500){samples=0;filtered=0;}
        else filtered=samples++==0?error:.6f*filtered+.4f*error;
        if(samples==1)return Float.NaN;
        float speed=Math.abs(filtered)<25?1:1+Math.max(-.03f,Math.min(.03f,filtered/3000f));
        if(speed==applied||speed!=1&&Math.abs(speed-applied)<.004f)return Float.NaN;
        return applied=speed;
    }
}

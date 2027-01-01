package com.isdd.dancetv;

/** Screen contact changes the whole field. Ignore isolated highlights and auto-exposure drift. */
final class CastLightProbe {
    private final int[] last=new int[25];
    private long previous,lastEdge;
    private int streak;
    boolean locked(){return streak>=3;}
    long frame(long time,int[] tiles){
        int rising=0;
        for(int i=0;i<last.length;i++){
            if(tiles[i]-last[i]>=28)rising++;
            last[i]=tiles[i];
        }
        long before=previous;previous=time;
        if(before==0||time<=before||time-before>130||rising<20||time-lastEdge<350)return -1;
        long edge=(before+time)/2;
        long interval=edge-lastEdge;
        streak=interval>=680&&interval<=920?streak+1:1;
        lastEdge=edge;
        return edge;
    }
}

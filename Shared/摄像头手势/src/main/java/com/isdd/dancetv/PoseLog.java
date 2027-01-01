package com.isdd.dancetv;

import java.io.*;
import java.nio.*;
import java.util.Arrays;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/** Local camera diagnostics. Little endian, DTP1 followed by fixed-size frames.
 * song ms, sample monotonic ms, receive age ms, aspect, then 33 x
 * (image y,x,confidence; world x,y,z,confidence). NaN means unavailable. */
final class PoseLog {
    static final int SIZE=24+33*7*4;
    private final Executor writer;
    private final AtomicInteger queued=new AtomicInteger();
    private ByteBuffer batch;
    private File file;
    private int dropped;
    private volatile int failures;
    PoseLog(Executor writer){this.writer=writer;}
    synchronized void start(File base,String id){
        stop();
        file=new File(new File(base,"judge_history"),id+".pose");
        dropped=0;
    }
    synchronized void add(long pos,long sample,long age,float aspect,float[][] image,float[][] world){
        if(file==null)return;
        if(batch==null){
            if(queued.get()>=4){dropped++;return;}
            batch=ByteBuffer.allocate(SIZE*16).order(ByteOrder.LITTLE_ENDIAN);
        }
        batch.putLong(pos).putLong(sample).putInt((int)age).putFloat(aspect);
        for(int i=0;i<33;i++){
            put(image,i,3);
            put(world,i,4);
        }
        if(!batch.hasRemaining())flush();
    }
    private void put(float[][] points,int i,int n){
        float[] row=points!=null&&i<points.length?points[i]:null;
        for(int j=0;j<n;j++)batch.putFloat(row!=null&&j<row.length?row[j]:Float.NaN);
    }
    synchronized void stop(){flush();file=null;}
    synchronized int dropped(){return dropped;}
    synchronized void flush(){
        if(batch==null)return;
        File target=file;
        ByteBuffer data=batch;
        batch=null;
        queued.incrementAndGet();
        writer.execute(()->{
            try{
                File dir=target.getParentFile();
                if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("pose directory");
                boolean first=target.length()==0;
                try(FileOutputStream out=new FileOutputStream(target,true)){
                    if(first)out.write(new byte[]{68,84,80,49});
                    out.write(data.array(),0,data.position());
                }
                if(first)rotate(dir,10);
            }catch(IOException|SecurityException ex){if(failures++==0)System.err.println("Pose log: "+ex);}
            finally{queued.decrementAndGet();}
        });
    }
    static void rotate(File dir,int keep){
        File[] entries=dir.listFiles((folder,name)->name.matches("[0-9]{13}_[0-9a-f-]{36}[.]pose"));
        if(entries==null||entries.length<=keep)return;
        Arrays.sort(entries);
        for(int i=0;i<entries.length-keep;i++)entries[i].delete();
    }
}

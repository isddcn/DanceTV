package com.isdd.dancetv;

import android.media.MediaDataSource;
import java.io.IOException;
import jcifs.SmbRandomAccess;
import jcifs.smb.SmbFile;

/** An independent seekable media view of a single uncompressed IPK entry. */
final class SmbMediaSource extends MediaDataSource {
    private static final java.util.concurrent.ExecutorService CLOSER =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(r,"dtv-smb-close"));
    private final java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
    private final SmbRandomAccess file;
    private final long base, size;
    private final byte[] readAhead = new byte[512 * 1024];
    private long windowStart = -1;
    private int windowLength;
    SmbMediaSource(SmbFile path,Ipk.Entry entry) throws IOException {
        if(entry.compressed)throw new IOException("Compressed media is not streamable");
        file=path.openRandomAccess("r");base=entry.offset;size=entry.stored;
    }
    SmbMediaSource(SmbFile path) throws IOException {
        file=path.openRandomAccess("r");base=0;size=file.length();
    }
    @Override public synchronized int readAt(long position,byte[] buffer,int offset,int requested) throws IOException {
        if(closed.get())return -1;
        if(position<0)throw new IOException("Invalid media offset");
        if(position>=size)return -1;
        int length=(int)Math.min((long)requested,size-position);
        if(length==0)return 0;
        if (windowStart < 0 || position < windowStart || position >= windowStart + windowLength) {
            file.seek(base + position);
            windowStart = position;
            windowLength = 0;
            int wanted = (int) Math.min(readAhead.length, size - position);
            while (windowLength < wanted) {
                int n = file.read(readAhead, windowLength, wanted - windowLength);
                if (n <= 0) break;
                windowLength += n;
            }
            if (windowLength == 0) return -1;
        }
        int start = (int) (position - windowStart);
        int count = Math.min(length, windowLength - start);
        System.arraycopy(readAhead, start, buffer, offset, count);
        return count;
    }
    @Override public long getSize(){return size;}
    // MediaPlayer.release can call back on the UI thread. Do not wait there for a read or send SMB CLOSE.
    @Override public void close() throws IOException {
        if(!closed.compareAndSet(false,true))return;
        if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()){
            closeFile();
            return;
        }
        CLOSER.execute(()->{
            try{closeFile();}
            catch(IOException|RuntimeException e){android.util.Log.w("SmbMediaSource","SMB close failed",e);}
        });
    }
    private synchronized void closeFile() throws IOException { file.close(); }
}

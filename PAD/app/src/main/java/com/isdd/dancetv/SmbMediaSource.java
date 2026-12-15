package com.isdd.dancetv;

import android.media.MediaDataSource;
import java.io.IOException;
import jcifs.SmbRandomAccess;
import jcifs.smb.SmbFile;

/** An independent seekable media view of a single uncompressed IPK entry. */
final class SmbMediaSource extends MediaDataSource {
    private final SmbRandomAccess file;
    private final long base, size;
    SmbMediaSource(SmbFile path,Ipk.Entry entry) throws IOException {
        if(entry.compressed)throw new IOException("Compressed media is not streamable");
        file=path.openRandomAccess("r");base=entry.offset;size=entry.stored;
    }
    SmbMediaSource(SmbFile path) throws IOException {
        file=path.openRandomAccess("r");base=0;size=file.length();
    }
    @Override public synchronized int readAt(long position,byte[] buffer,int offset,int requested) throws IOException {
        if(position<0)throw new IOException("Invalid media offset");
        if(position>=size)return -1;
        int length=(int)Math.min((long)requested,size-position);
        if(length==0)return 0;
        file.seek(base+position);
        return file.read(buffer,offset,length);
    }
    @Override public long getSize(){return size;}
    @Override public synchronized void close() throws IOException {file.close();}
}

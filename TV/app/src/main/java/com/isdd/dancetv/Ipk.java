package com.isdd.dancetv;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.InflaterInputStream;
import org.json.*;
import jcifs.SmbRandomAccess;
import jcifs.smb.SmbFile;

/** A bounded, read-only reader for UbiArt v5 archives. */
final class Ipk implements Closeable {
    static final class Entry {
        final String path; final long offset, stored, size; final boolean compressed;
        Entry(String path, long offset, long stored, long size, boolean compressed) {
            this.path=path; this.offset=offset; this.stored=stored; this.size=size; this.compressed=compressed;
        }
    }
    interface RandomReader extends Closeable {
        void seek(long p) throws IOException; long getFilePointer() throws IOException; long length() throws IOException;
        int read(byte[] b,int o,int n) throws IOException; void readFully(byte[] b) throws IOException;
        int readInt() throws IOException; long readLong() throws IOException;
    }
    private static final class LocalReader extends RandomAccessFile implements RandomReader { LocalReader(File file) throws IOException { super(file,"r"); } }
    private static final class WindowInput extends InputStream {
        final SmbRandomAccess r; final long size; final byte[] window=new byte[65536]; long pos=0,begin=-1;int have=0;
        WindowInput(SmbFile file) throws IOException {r=file.openRandomAccess("r");size=r.length();}
        void seek(long p) throws IOException {if(p<0||p>size)throw new IOException("Invalid offset");pos=p;}
        public int read() throws IOException {byte[] b=new byte[1];int n=read(b,0,1);return n<0?-1:b[0]&255;}
        public int read(byte[] b,int off,int len) throws IOException {if(len==0)return 0;if(pos>=size)return -1;int copied=0;while(len>0&&pos<size){if(begin<0||pos<begin||pos>=begin+have){begin=pos;r.seek(begin);have=r.read(window,0,(int)Math.min(window.length,size-begin));if(have<=0)throw new EOFException("SMB stream ended early");}int n=(int)Math.min(Math.min((long)len,begin+have-pos),size-pos);System.arraycopy(window,(int)(pos-begin),b,off,n);pos+=n;off+=n;len-=n;copied+=n;}return copied;}
        public void close() throws IOException{r.close();}
    }
    private static final class RemoteReader extends DataInputStream implements RandomReader {
        final WindowInput in; RemoteReader(SmbFile file) throws IOException {this(new WindowInput(file));} private RemoteReader(WindowInput source){super(source);in=source;}
        public void seek(long p)throws IOException{in.seek(p);} public long getFilePointer(){return in.pos;} public long length(){return in.size;}
    }
    private final RandomReader f;
    final List<Entry> entries = new ArrayList<>();
    private long u32() throws IOException { return ((long)f.readInt()) & 0xffffffffL; }
    private String str() throws IOException {
        long n=u32(); if(n>16384) throw new IOException("Invalid IPK name");
        byte[] bytes=new byte[(int)n]; f.readFully(bytes); return new String(bytes, StandardCharsets.UTF_8);
    }
    Ipk(File path) throws IOException { this(new LocalReader(path)); }
    Ipk(SmbFile path) throws IOException { this(new RemoteReader(path)); }
    Ipk(RandomReader reader) throws IOException {
        f=reader;
        try {
            if(u32()!=0x50ec12baL || u32()!=5) throw new IOException("Unsupported IPK format (requires version 5)");
            u32(); long base=u32(), count=u32();
            for(int i=0;i<7;i++) u32();
            if(count>100000 || base>f.length()) throw new IOException("Invalid IPK header");
            for(int i=0;i<count;i++) {
                u32(); long size=u32(), compressed=u32(); f.readLong(); long off=f.readLong();
                String name=str(), dir=str(); u32(); u32();
                long stored=compressed==0?size:compressed;
                if(off<0 || base>f.length() || off>f.length()-base || stored>f.length()-base-off) throw new IOException("Invalid entry range");
                entries.add(new Entry(dir+name,base+off,stored,size,compressed!=0));
            }
            if(f.getFilePointer()>base) throw new IOException("IPK index overlaps data");
        } catch(Exception e) { f.close(); if(e instanceof IOException) throw (IOException)e; throw new IOException(e); }
    }
    Entry find(String suffix) throws IOException {
        Entry result=null;
        for(Entry e:entries) if(e.path.toLowerCase(Locale.ROOT).endsWith(suffix.toLowerCase(Locale.ROOT))) {
            if(result!=null) throw new IOException("Multiple matches: "+suffix); result=e;
        }
        if(result==null) throw new IOException("Missing "+suffix); return result;
    }

    Entry find(String dir, String suffix) throws IOException {
        if (dir == null) return find(suffix);
        String prefix = dir.endsWith("/") ? dir : dir + "/";
        String tail = suffix.toLowerCase(Locale.ROOT);
        Entry result = null;
        for (Entry e : entries) {
            if (!e.path.startsWith(prefix)) continue;
            if (!e.path.substring(prefix.length()).toLowerCase(Locale.ROOT).endsWith(tail)) continue;
            if (result != null) throw new IOException("Multiple matches: " + prefix + suffix);
            result = e;
        }
        if (result == null) throw new IOException("Missing " + prefix + suffix);
        return result;
    }

    ArrayList<String> songDirs() {
        ArrayList<String> dirs = new ArrayList<>();
        for (Entry e : entries) {
            if (!e.path.toLowerCase(Locale.ROOT).endsWith("songdesc.tpl.ckd")) continue;
            int slash = e.path.lastIndexOf('/');
            if (slash < 0) continue;
            String dir = e.path.substring(0, slash + 1);
            if (!dirs.contains(dir)) dirs.add(dir);
        }
        Collections.sort(dirs);
        return dirs;
    }
    byte[] read(Entry e, int limit) throws IOException {
        if(e.size>limit || e.stored>limit) throw new IOException("Entry too large");
        f.seek(e.offset); byte[] raw=new byte[(int)e.stored]; f.readFully(raw);
        InputStream in=e.compressed?new InflaterInputStream(new ByteArrayInputStream(raw)):new ByteArrayInputStream(raw);
        ByteArrayOutputStream out=new ByteArrayOutputStream(); byte[] buf=new byte[8192]; int n,total=0;
        while((n=in.read(buf))!=-1) { total+=n; if(total>limit || total>e.size) throw new IOException("Invalid expanded size"); out.write(buf,0,n); }
        if(total!=e.size) throw new IOException("Truncated entry"); return out.toByteArray();
    }
    JSONObject json(String suffix) throws Exception { return new JSONObject(new String(read(find(suffix),4_000_000),StandardCharsets.UTF_8)); }
    public void close() throws IOException { f.close(); }
}

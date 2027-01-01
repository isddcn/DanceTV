package com.isdd.dancetv;

import android.media.MediaDataSource;
import android.util.Base64;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * WebDAV 数据源：用 HTTP Range 实现随机读取，供 IPK 解析(Ipk.RandomReader)与音视频播放(MediaDataSource)。
 * 兼容 alist / Nextcloud / 群晖等标准 WebDAV。若服务端忽略 Range，则一次性落地到私有缓存再随机读。
 */
final class WebDavSource {
    private WebDavSource() {}

    private static final int WINDOW = 4 * 1024 * 1024;   // 随机读窗口
    private static final int TIMEOUT = 20000;

    /** WebDAV 上列出的一个条目。 */
    static final class Entry {
        final String name;
        final String url;
        final boolean dir;
        final long size;
        final String changeTag;
        Entry(String name, String url, boolean dir, long size, String changeTag) {
            this.name = name; this.url = url; this.dir = dir; this.size = size; this.changeTag = changeTag;
        }
    }

    /** 一次连接的配置：根地址 + 账号 + 密码。 */
    static final class Config {
        final String base, user, pass;
        final java.io.File cacheDir;
        Config(String base, String user, String pass, java.io.File cacheDir) {
            this.base = normalizeBase(base);
            this.user = user == null ? "" : user;
            this.pass = pass == null ? "" : pass;
            this.cacheDir = cacheDir;
        }
        private static String normalizeBase(String s) {
            if (s == null) return "";
            s = s.trim();
            while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
            return s;
        }

        private String authHeader() {
            String cred = user + ":" + pass;
            return "Basic " + Base64.encodeToString(cred.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        }

        String baiduAgent = "";
        private final android.util.LruCache<String,okhttp3.HttpUrl> direct = new android.util.LruCache<>(32);
        private static boolean baidu(String h){
            return h.equals("baidupcs.com") || h.endsWith(".baidupcs.com") || h.equals("pan.baidu.com") || h.endsWith(".pan.baidu.com");
        }
        private okhttp3.Response get(String url,String range) throws IOException {
            okhttp3.HttpUrl root=okhttp3.HttpUrl.parse(base), origin=okhttp3.HttpUrl.parse(url);
            if(root==null||origin==null)throw new IOException("WebDAV 地址错误");
            for(int attempt=0;attempt<2;attempt++){
                okhttp3.HttpUrl target=attempt==0?direct.get(url):null;
                if(target==null)target=origin;
                try{
                    for(int hop=0;hop<8;hop++){
                        boolean same=root.host().equals(target.host())&&root.port()==target.port()&&root.scheme().equals(target.scheme());
                        String ua=!origin.equals(target)&&baidu(target.host())&&!baiduAgent.isEmpty()?baiduAgent:"DanceTV-WebDAV/1.0";
                        okhttp3.Request.Builder b=new okhttp3.Request.Builder().url(target).get().header("User-Agent",ua).header("Accept-Encoding","identity");
                        if(same)b.header("Authorization",authHeader());
                        if(range!=null)b.header("Range",range);
                        okhttp3.Response res=DAV.newCall(b.build()).execute();
                        if(res.isRedirect()){
                            String loc=res.header("Location");res.close();
                            okhttp3.HttpUrl next=loc==null?null:target.resolve(loc);
                            if(next==null)throw new IOException("WebDAV 无效跳转");
                            target=next;continue;
                        }
                        if(res.isSuccessful()&&!origin.equals(target))direct.put(url,target);
                        if(!res.isSuccessful()&&attempt==0&&(!origin.equals(target)||res.code()>=500)){res.close();break;}
                        return res;
                    }
                }catch(IOException e){if(attempt==1)throw e;}
                direct.remove(url);
            }
            throw new IOException("WebDAV 跳转次数过多");
        }

        /** 把 WebDAV 返回的 href 解析成可访问的绝对 URL。 */
        private okhttp3.HttpUrl directory(String dir) throws IOException {
            String u = dir == null || dir.isEmpty() ? base : dir;
            okhttp3.HttpUrl url = okhttp3.HttpUrl.parse(u);
            if (url == null) throw new IOException("WebDAV 目录地址无效");
            return url.encodedPath().endsWith("/") ? url : url.newBuilder().addPathSegment("").build();
        }

        private static final okhttp3.OkHttpClient DAV = new okhttp3.OkHttpClient.Builder()
                .connectTimeout(TIMEOUT, java.util.concurrent.TimeUnit.MILLISECONDS)
                .readTimeout(TIMEOUT, java.util.concurrent.TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .build();

        private okhttp3.Response propfind(String dirUrl) throws IOException {
            okhttp3.Request request = new okhttp3.Request.Builder().url(directory(dirUrl))
                    .header("Authorization", authHeader())
                    .header("User-Agent", "DanceTV-WebDAV/1.0")
                    .header("Depth", "1")
                    .method("PROPFIND", null).build();
            okhttp3.Response response = DAV.newCall(request).execute();
            int code = response.code();
            if (code == 207) return response;
            response.close();
            if (code == 401) throw new IOException("WebDAV 认证失败（401），请检查账号和密码");
            if (code >= 300 && code < 400)
                throw new IOException("WebDAV 目录发生重定向（" + code + "），请填写最终目录地址");
            throw new IOException("WebDAV PROPFIND 返回 " + code + "，预期 207");
        }

        List<Entry> list(String dirUrl) throws Exception {
            List<Entry> out = new ArrayList<>();
            okhttp3.HttpUrl current = directory(dirUrl);
            try (okhttp3.Response response = propfind(dirUrl)) {
                XmlPullParserFactory f = XmlPullParserFactory.newInstance();
                f.setNamespaceAware(true);
                XmlPullParser xp = f.newPullParser();
                InputStream in = response.body().byteStream();
                xp.setInput(in, "UTF-8");
                boolean inResp = false, isDir = false;
                String href = null, cur = null;
                long size = -1;
                String modified = "", etag = "";
                StringBuilder text = new StringBuilder();
                int ev;
                while ((ev = xp.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG) {
                        String ln = xp.getName();
                        cur = ln;
                        text.setLength(0);
                        if ("response".equals(ln)) { inResp = true; href = null; isDir = false; size = -1; modified = ""; etag = ""; }
                        else if (inResp && "collection".equals(ln)) isDir = true;
                    } else if (ev == XmlPullParser.TEXT) {
                        if (cur != null) text.append(xp.getText());
                    } else if (ev == XmlPullParser.END_TAG) {
                        String ln = xp.getName();
                        if (inResp && "href".equals(ln)) href = text.toString().trim();
                        else if (inResp && "getcontentlength".equals(ln)) {
                            try { size = Long.parseLong(text.toString().trim()); } catch (Exception ignored) {}
                        } else if (inResp && "getlastmodified".equals(ln)) modified = text.toString().trim();
                        else if (inResp && "getetag".equals(ln)) etag = text.toString().trim();
                        else if ("response".equals(ln)) {
                            if (href != null) {
                                okhttp3.HttpUrl target = current.resolve(href);
                                if (target == null) throw new IOException("WebDAV 返回无效路径");
                                if (isDir) target = directory(target.toString());
                                List<String> parts = target.pathSegments();
                                int last = parts.size() - 1;
                                if (last > 0 && parts.get(last).isEmpty()) last--;
                                String name = parts.get(last);
                                if (!name.isEmpty() && !current.encodedPath().equals(target.encodedPath()))
                                    out.add(new Entry(name, target.toString(), isDir, size, modified + "|" + etag));
                            }
                            inResp = false;
                        }
                        cur = null;
                        text.setLength(0);
                    }
                }
            }
            return out;
        }

        /** 读取根目录下相对路径的小文件字节（GET），用于 list/song_index.json、封面等。 */
        byte[] readSmall(String rel) throws IOException {
            String relPath = rel == null ? "" : rel;
            while (relPath.startsWith("/")) relPath = relPath.substring(1);
            String u = base + "/" + relPath;
            boolean index=relPath.equals("list/song_index.json");
            for(int attempt=0;;attempt++){
                try(okhttp3.Response res=get(u,null)){
                    if(index&&res.code()==404)return null;
                    if(res.code()!=200)throw new IOException("WebDAV GET "+relPath+" → "+res.code());
                    byte[] data=res.body().bytes();
                    if(index)try{
                        org.json.JSONObject obj=new org.json.JSONObject(new String(data,StandardCharsets.UTF_8));
                        if(obj.optInt("version")<1||obj.getJSONArray("songs").length()==0)throw new IOException("曲库索引无歌曲");
                    }catch(org.json.JSONException bad){throw new IOException("曲库索引不完整",bad);}
                    return data;
                }catch(IOException e){
                    if(!index||attempt>=1)throw e;
                    direct.remove(u);
                }
            }
        }

        /** 检查连通性（PROPFIND 根目录是否成功）。 */
        void test() throws IOException {
            try (okhttp3.Response ignored = propfind(base)) { /* 仅检查状态，扫描时再读取目录 */ }
        }
    }

    /** 带窗口缓存的 HTTP Range 随机读取流。 */
    static final class RandomAccess implements Closeable {
        final long size;
        private final Config cfg;
        private final String url;
        private final byte[] win;
        private long winStart = -1;
        private int winLen = 0;
        private File local;
        private java.io.RandomAccessFile raf;

        RandomAccess(Config cfg, String url) throws IOException { this(cfg, url, false); }

        RandomAccess(Config cfg, String url, boolean metadataOnly) throws IOException {
            this.cfg = cfg;
            this.url = url;
            win = new byte[metadataOnly ? 128 * 1024 : WINDOW];
            try(okhttp3.Response res=cfg.get(url,"bytes=0-"+(win.length-1))){
                if(res.code()==206){
                    String cr=res.header("Content-Range");
                    if(cr==null||!cr.startsWith("bytes 0-"))throw new IOException("无效的 WebDAV 文件长度");
                    try{size=Long.parseLong(cr.substring(cr.lastIndexOf('/')+1));}catch(NumberFormatException e){throw new IOException("无效文件长度",e);}
                    fill(res,0);
                }else if(res.code()==200){
                    if (metadataOnly) throw new IOException("WebDAV 不支持分段读取，无法快速识别该文件");
                    local=File.createTempFile("jdtv_webdav_",".bin",cfg.cacheDir);
                    try{
                        try(FileOutputStream fos=new FileOutputStream(local)){
                            InputStream in=res.body().byteStream();byte[] buf=new byte[65536];int n;
                            while((n=in.read(buf))!=-1)fos.write(buf,0,n);
                        }
                        size=local.length();
                        raf=new java.io.RandomAccessFile(local,"r");
                    }catch(IOException e){local.delete();throw e;}
                }else throw new IOException("WebDAV GET "+res.code());
            }
        }

        private void fill(okhttp3.Response res,long start)throws IOException{
            String cr=res.header("Content-Range");
            if(res.code()!=206||cr==null||!cr.startsWith("bytes "+start+"-")||!cr.endsWith("/"+size))throw new IOException("WebDAV 分段响应错误 "+res.code());
            winStart=-1;winLen=0;
            InputStream in=res.body().byteStream();
            while(winLen<win.length){
                int n=in.read(win,winLen,win.length-winLen);
                if(n<0)break;
                winLen+=n;
            }
            if(winLen==0)throw new EOFException("WebDAV 分段为空");
            winStart=start;
        }

        synchronized int readAt(long position, byte[] buffer, int offset, int requested) throws IOException {
            if (position < 0) throw new IOException("Invalid offset");
            if (position >= size) return -1;
            int want = (int) Math.min((long) requested, size - position);
            if (want <= 0) return 0;
            if (raf != null) {
                raf.seek(position);
                int got = raf.read(buffer, offset, want);
                return got < 0 ? -1 : got;
            }
            if (position < winStart || position >= winStart + winLen) {
                long start = position;
                long end = Math.min(size - 1, start + win.length - 1);
                try(okhttp3.Response res=cfg.get(url,"bytes="+start+"-"+end)){fill(res,start);}
            }
            int inWin = (int) (position - winStart);
            int avail = winLen - inWin;
            int n = Math.min(want, avail);
            if (n <= 0) throw new EOFException("WebDAV window ended early");
            System.arraycopy(win, inWin, buffer, offset, n);
            return n;
        }

        @Override public void close() throws IOException {
            if (raf != null) { try { raf.close(); } catch (Exception ignored) {} raf = null; }
            if (local != null) { try { local.delete(); } catch (Exception ignored) {} local = null; }
            winLen = 0; winStart = -1;
        }
    }

    /** IPK 随机读：实现 Ipk.RandomReader。 */
    static final class Reader implements Ipk.RandomReader {
        private final RandomAccess ra;
        private long pos;
        Reader(Config cfg, String url) throws IOException { this(cfg, url, false); }
        Reader(Config cfg, String url, boolean metadataOnly) throws IOException { ra = new RandomAccess(cfg, url, metadataOnly); }
        @Override public void seek(long p) { pos = p; }
        @Override public long getFilePointer() { return pos; }
        @Override public long length() { return ra.size; }
        @Override public int read(byte[] b, int o, int n) throws IOException {
            if (n == 0) return 0;
            int got = ra.readAt(pos, b, o, n);
            if (got > 0) pos += got;
            return got;
        }
        @Override public void readFully(byte[] b) throws IOException {
            int off = 0;
            while (off < b.length) {
                int n = read(b, off, b.length - off);
                if (n < 0) throw new EOFException("WebDAV 数据提前结束");
                off += n;
            }
        }
        @Override public int readInt() throws IOException {
            byte[] t = new byte[4]; readFully(t);
            return ((t[0] & 255) << 24) | ((t[1] & 255) << 16) | ((t[2] & 255) << 8) | (t[3] & 255);
        }
        @Override public long readLong() throws IOException {
            byte[] t = new byte[8]; readFully(t);
            long v = 0;
            for (byte b : t) v = (v << 8) | (b & 255L);
            return v;
        }
        @Override public void close() throws IOException { ra.close(); }
    }

    /** 音视频随机读：实现 MediaDataSource。 */
    static final class Media extends MediaDataSource {
        private final RandomAccess ra;
        private final long base, size;
        Media(Config cfg, String url) throws IOException {
            ra = new RandomAccess(cfg, url);
            base = 0; size = ra.size;
        }
        Media(Config cfg, String url, Ipk.Entry entry) throws IOException {
            if (entry.compressed) throw new IOException("Compressed media is not streamable");
            ra = new RandomAccess(cfg, url);
            base = entry.offset; size = entry.stored;
        }
        @Override public synchronized int readAt(long position, byte[] buffer, int offset, int requested) throws IOException {
            if (position < 0) throw new IOException("Invalid media offset");
            if (position >= size) return -1;
            int want = (int) Math.min((long) requested, size - position);
            if (want <= 0) return 0;
            return ra.readAt(base + position, buffer, offset, want);
        }
        @Override public long getSize() { return size; }
        @Override public synchronized void close() throws IOException { ra.close(); }
    }
}

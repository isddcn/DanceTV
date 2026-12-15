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

    private static final int WINDOW = 128 * 1024;   // 随机读窗口
    private static final int TIMEOUT = 20000;

    /** WebDAV 上列出的一个条目。 */
    static final class Entry {
        final String name;
        final String url;
        final boolean dir;
        final long size;
        Entry(String name, String url, boolean dir, long size) {
            this.name = name; this.url = url; this.dir = dir; this.size = size;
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

        private HttpURLConnection open(String url, String method) throws IOException {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(TIMEOUT);
            c.setReadTimeout(TIMEOUT);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("Authorization", authHeader());
            c.setRequestProperty("User-Agent", "DanceTV-WebDAV/1.0");
            return c;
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
                long size = 0;
                StringBuilder text = new StringBuilder();
                int ev;
                while ((ev = xp.next()) != XmlPullParser.END_DOCUMENT) {
                    if (ev == XmlPullParser.START_TAG) {
                        String ln = xp.getName();
                        cur = ln;
                        text.setLength(0);
                        if ("response".equals(ln)) { inResp = true; href = null; isDir = false; size = 0; }
                        else if (inResp && "collection".equals(ln)) isDir = true;
                    } else if (ev == XmlPullParser.TEXT) {
                        if (cur != null) text.append(xp.getText());
                    } else if (ev == XmlPullParser.END_TAG) {
                        String ln = xp.getName();
                        if (inResp && "href".equals(ln)) href = text.toString().trim();
                        else if (inResp && "getcontentlength".equals(ln)) {
                            try { size = Long.parseLong(text.toString().trim()); } catch (Exception ignored) {}
                        } else if ("response".equals(ln)) {
                            if (href != null) {
                                okhttp3.HttpUrl target = current.resolve(href);
                                if (target == null) throw new IOException("WebDAV 返回无效路径");
                                if (isDir) target = directory(target.toString());
                                List<String> parts = target.pathSegments();
                                int last = parts.size() - 1;
                                if (last > 0 && parts.get(last).isEmpty()) last--;
                                String name = parts.get(last);
                                if (!name.isEmpty() && !current.encodedPath().equals(target.encodedPath()))
                                    out.add(new Entry(name, target.toString(), isDir, size));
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
            HttpURLConnection c = open(u, "GET");
            try {
                int code = c.getResponseCode();
                if (code < 200 || code >= 300) throw new IOException("WebDAV GET " + relPath + " → " + code);
                InputStream in = c.getInputStream();
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                try { in.close(); } catch (Exception ignored) {}
                return bo.toByteArray();
            } finally {
                c.disconnect();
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
        private final byte[] win = new byte[WINDOW];
        private long winStart = -1;
        private int winLen = 0;
        private File local;
        private java.io.RandomAccessFile raf;

        RandomAccess(Config cfg, String url) throws IOException {
            this.cfg = cfg;
            this.url = url;
            HttpURLConnection c = cfg.open(url, "GET");
            c.setRequestProperty("Range", "bytes=0-0");
            int code = c.getResponseCode();
            if (code == 206) {
                String cr = c.getHeaderField("Content-Range"); // bytes 0-0/TOTAL
                long total = -1;
                if (cr != null) {
                    int slash = cr.lastIndexOf('/');
                    if (slash > 0) {
                        try { total = Long.parseLong(cr.substring(slash + 1).trim()); } catch (Exception ignored) {}
                    }
                }
                if (total < 0) {
                    long cl = c.getHeaderFieldLong("Content-Length", -1L);
                    // 单字节响应里 Content-Length=1，不能当总长
                    if (cl > 1) total = cl;
                }
                if (total < 0) {
                    c.disconnect();
                    throw new IOException("WebDAV 未返回文件总长度");
                }
                this.size = total;
                // 复用已取回的首字节填窗口
                byte[] first = new byte[16];
                int n = c.getInputStream().read(first);
                if (n > 0) { System.arraycopy(first, 0, win, 0, n); winStart = 0; winLen = n; }
                try { c.getInputStream().close(); } catch (Exception ignored) {}
                c.disconnect();
            } else if (code == 200) {
                // 服务端忽略 Range：整文件落地后随机读
                long total = c.getHeaderFieldLong("Content-Length", -1L);
                local = File.createTempFile("jdtv_webdav_", ".bin", cfg.cacheDir != null ? cfg.cacheDir : new File("/sdcard"));
                FileOutputStream fos = new FileOutputStream(local);
                InputStream in = c.getInputStream();
                byte[] buf = new byte[64 * 1024];
                long read = 0;
                int k;
                while ((k = in.read(buf)) > 0) { fos.write(buf, 0, k); read += k; }
                fos.close();
                try { in.close(); } catch (Exception ignored) {}
                c.disconnect();
                this.size = total > 0 ? total : read;
                raf = new java.io.RandomAccessFile(local, "r");
            } else {
                c.disconnect();
                throw new IOException("WebDAV GET " + code);
            }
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
                long end = Math.min(size - 1, start + WINDOW - 1);
                HttpURLConnection c = cfg.open(url, "GET");
                c.setRequestProperty("Range", "bytes=" + start + "-" + end);
                int code = c.getResponseCode();
                if (code != 206) {
                    c.disconnect();
                    throw new IOException("WebDAV Range 失败 " + code);
                }
                InputStream in = c.getInputStream();
                int off = 0;
                while (off < WINDOW) {
                    int n = in.read(win, off, WINDOW - off);
                    if (n <= 0) break;
                    off += n;
                }
                try { in.close(); } catch (Exception ignored) {}
                c.disconnect();
                winStart = start;
                winLen = off;
                if (off == 0) throw new IOException("WebDAV Range 返回空数据");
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
        Reader(Config cfg, String url) throws IOException { ra = new RandomAccess(cfg, url); }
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

package com.isdd.dancetv;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 房间歌曲 P2P 分发（TV↔TV 直连）。★歌字节流只走这里，绝不经过信令服务器。
 * 协议（极简、可靠、够用）：
 *   请求方连接持有方 IP:PORT → 发 "GET <文件名>\n"
 *   持有方回 "OK <字节数>\n" 然后原样发文件字节；找不到回 "ERR\n"。
 *   请求方收满字节 → 回调 onFile(文件名, bytes) 由 MainActivity 落库（adminUpload 已含建索引/封面）。
 * 每个 TV 持有一个 ServerSocket（端口随心跳上报给房间，别人据此来取）。
 * 熟人房不做电驴的激励/限流，只做可靠直传；打洞失败时请求方回退房主重取。
 */
public final class RoomFileShare {
    public interface Callback {
        /** 收到完整文件，请落库。返回 true 表示落库成功。 */
        boolean onFile(String fileName, byte[] data);
        void onProgress(String fileName, int percent);
        void onError(String fileName, String msg);
    }

    private static final int CONNECT_TIMEOUT = 8000;
    private static final int READ_TIMEOUT = 30000;
    private static final int BUF = 64 * 1024;

    private final Callback cb;
    private final File songsDir;             // 本地 songs 目录（供源）
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private ServerSocket server;
    private volatile boolean serving = false;
    private int port = 0;

    public RoomFileShare(Callback cb, File songsDir) {
        this.cb = cb;
        this.songsDir = songsDir;
    }

    /** 启动供源监听，返回监听端口（随心跳上报）。 */
    public int startServing() {
        if (serving) return port;
        try {
            server = new ServerSocket(0, 50);
            server.setReuseAddress(true);
            port = server.getLocalPort();
            serving = true;
            pool.execute(() -> {
                while (serving) {
                    try {
                        final Socket s = server.accept();
                        pool.execute(() -> serveOne(s));
                    } catch (Exception e) {
                        if (!serving) break;
                    }
                }
            });
            return port;
        } catch (Exception e) {
            return 0;
        }
    }

    public void stopServing() {
        serving = false;
        if (server != null) { try { server.close(); } catch (Exception ignored) {} server = null; }
        pool.shutdownNow();
    }

    public int getPort() { return port; }

    /** 供源：处理一个下载请求。 */
    private void serveOne(Socket s) {
        try {
            s.setSoTimeout(READ_TIMEOUT);
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = br.readLine();
            if (line == null) { s.close(); return; }
            String[] parts = line.split(" ", 2);
            if (parts.length < 2 || !"GET".equalsIgnoreCase(parts[0])) {
                s.getOutputStream().write("ERR\n".getBytes(StandardCharsets.UTF_8)); s.close(); return;
            }
            String name = parts[1].trim();
            // 防目录穿越：只允许简单文件名
            if (name.isEmpty() || name.contains("/") || name.contains("\\") || name.contains("..")) {
                s.getOutputStream().write("ERR\n".getBytes(StandardCharsets.UTF_8)); s.close(); return;
            }
            File f = new File(songsDir, name);
            if (!f.isFile()) {
                s.getOutputStream().write("ERR\n".getBytes(StandardCharsets.UTF_8)); s.close(); return;
            }
            long size = f.length();
            OutputStream os = s.getOutputStream();
            os.write(("OK " + size + "\n").getBytes(StandardCharsets.UTF_8));
            java.io.FileInputStream fis = new java.io.FileInputStream(f);
            byte[] buf = new byte[BUF];
            int n; long sent = 0;
            try {
                while ((n = fis.read(buf)) > 0) { os.write(buf, 0, n); sent += n; }
                os.flush();
            } finally { fis.close(); }
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    /** 请求下载一首歌（阻塞，调用方在子线程）。返回 true 表示拿到并落库成功。 */
    public boolean download(String ip, int port, final String fileName) {
        if (ip == null || ip.isEmpty() || port <= 0) {
            if (cb != null) cb.onError(fileName, "持有者地址无效");
            return false;
        }
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(ip, port), CONNECT_TIMEOUT);
            s.setSoTimeout(READ_TIMEOUT);
            OutputStream os = s.getOutputStream();
            os.write(("GET " + fileName + "\n").getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String head = br.readLine();
            if (head == null || !head.startsWith("OK")) {
                if (cb != null) cb.onError(fileName, "对方没有这首歌");
                return false;
            }
            long size;
            try { size = Long.parseLong(head.substring(3).trim()); }
            catch (Exception e) { if (cb != null) cb.onError(fileName, "响应无效"); return false; }
            if (size <= 0 || size > 2L * 1024 * 1024 * 1024) {
                if (cb != null) cb.onError(fileName, "文件大小异常");
                return false;
            }
            byte[] data = new byte[(int) size];
            DataInputStream dis = new DataInputStream(s.getInputStream());
            int off = 0, lastPct = -1;
            while (off < data.length) {
                int n = dis.read(data, off, data.length - off);
                if (n < 0) break;
                off += n;
                int pct = (int) (off * 100L / data.length);
                if (pct != lastPct && pct % 5 == 0 && cb != null) { cb.onProgress(fileName, pct); lastPct = pct; }
            }
            if (off != data.length) {
                if (cb != null) cb.onError(fileName, "传输出中断");
                return false;
            }
            if (cb != null) {
                boolean ok = cb.onFile(fileName, data);
                if (!ok) cb.onError(fileName, "落库失败");
                return ok;
            }
            return false;
        } catch (IOException e) {
            if (cb != null) cb.onError(fileName, "连接失败：" + e.getMessage());
            return false;
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    /** 异步下载。 */
    public void downloadAsync(final String ip, final int port, final String fileName) {
        pool.execute(() -> download(ip, port, fileName));
    }
}

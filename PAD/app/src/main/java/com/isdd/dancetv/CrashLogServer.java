package com.isdd.dancetv;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

/** 局域网轻量 HTTP 服务：手机扫码后查看崩溃日志并一键复制文本。 */
public final class CrashLogServer {
    private static final int PORT = 8899;
    private final Context app;
    private ServerSocket server;
    private Thread thread;

    public CrashLogServer(Context c) { this.app = c.getApplicationContext(); }

    public static String localIp(Context c) {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                Enumeration<InetAddress> ads = ni.getInetAddresses();
                while (ads.hasMoreElements()) {
                    InetAddress a = ads.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()
                            && !a.getHostAddress().startsWith("169.254")) return a.getHostAddress();
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    public synchronized void start() {
        if (thread != null && thread.isAlive()) return;
        try {
            server = new ServerSocket(PORT);
            server.setReuseAddress(true);
        } catch (Exception ex) { return; }
        thread = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    final Socket s = server.accept();
                    new Thread(() -> handle(s)).start();
                } catch (Exception ex) { break; }
            }
        }, "crashlog-http");
        thread.setDaemon(true);
        thread.start();
    }

    public synchronized void stop() {
        if (server != null) { try { server.close(); } catch (Exception ignored) {} server = null; }
        if (thread != null) { thread.interrupt(); thread = null; }
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(5000);
            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
            String req = br.readLine();
            if (req == null) { s.close(); return; }
            String path = req.split(" ")[1];
            // HTTP 请求头以空行结束；readLine() 读到空行返回 "" 而非 null，
            // 旧写法 while(readLine()!=null) 会一直等到 5 秒超时，手机端表现为"打不开"。
            String hdr;
            while ((hdr = br.readLine()) != null && !hdr.isEmpty()) { /* drain headers */ }
            if (path.startsWith("/download")) {
                sendDownload(s, parseName(path));
                return;
            }
            String body;
            if (path.startsWith("/log")) {
                body = detailPage(parseName(path));
            } else {
                body = listPage();
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            OutputStream os = s.getOutputStream();
            os.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=UTF-8\r\n"
                    + "Content-Length: " + bytes.length + "\r\nConnection: close\r\n\r\n").getBytes("ASCII"));
            os.write(bytes);
            os.flush();
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static String parseName(String path) {
        int q = path.indexOf("f=");
        if (q < 0) return "";
        String raw = path.substring(q + 2).split("&")[0];
        try { return URLDecoder.decode(raw, "UTF-8"); } catch (Exception e) { return raw; }
    }

    /** 以附件形式下载日志原文，手机浏览器会存成文件，便于对方转发。 */
    private void sendDownload(Socket s, String name) {
        try {
            File target = null;
            for (File f : CrashReporter.listCrashFiles(app)) {
                if (f.getName().equals(name)) { target = f; break; }
            }
            if (target == null) {
                byte[] b = "文件不存在".getBytes(StandardCharsets.UTF_8);
                OutputStream os = s.getOutputStream();
                os.write(("HTTP/1.1 404 Not Found\r\nContent-Type: text/plain; charset=UTF-8\r\n"
                        + "Content-Length: " + b.length + "\r\nConnection: close\r\n\r\n").getBytes("ASCII"));
                os.write(b); os.flush();
                return;
            }
            byte[] bytes = CrashReporter.readText(target).getBytes(StandardCharsets.UTF_8);
            String dn = "attachment; filename=\"" + (name.isEmpty() ? "jdtv_crash.txt" : name) + "\"";
            OutputStream os = s.getOutputStream();
            os.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=UTF-8\r\n"
                    + "Content-Disposition: " + dn + "\r\n"
                    + "Content-Length: " + bytes.length + "\r\nConnection: close\r\n\r\n").getBytes("ASCII"));
            os.write(bytes); os.flush();
        } catch (Exception ignored) {
        }
    }

    private String listPage() {
        StringBuilder b = new StringBuilder();
        head(b, "舞动TV 崩溃日志");
        b.append("<h2>崩溃日志列表</h2>");
        File[] files = CrashReporter.listCrashFiles(app);
        if (files.length == 0) {
            b.append("<p class='muted'>暂无崩溃日志</p>");
        } else {
            b.append("<ul>");
            for (File f : files) {
                String url = "/log?f=" + enc(f.getName());
                b.append("<li><a href='").append(url).append("'>").append(esc(f.getName()))
                        .append("</a> <span class='muted'>").append(f.length() / 1024 + 1).append(" KB</span>")
                        .append(" <a class='dl' href='/download?f=").append(enc(f.getName())).append("'>下载 ↓</a></li>");
            }
            b.append("</ul>");
        }
        tail(b);
        return b.toString();
    }

    private String detailPage(String name) {
        StringBuilder b = new StringBuilder();
        head(b, "崩溃详情");
        File target = null;
        for (File f : CrashReporter.listCrashFiles(app)) {
            if (f.getName().equals(name)) { target = f; break; }
        }
        b.append("<p><a href='/'>&larr; 返回列表</a></p>");
        if (target == null) {
            b.append("<p class='muted'>找不到日志文件</p>");
        } else {
            final String content = CrashReporter.readText(target);
            b.append("<h2>").append(esc(target.getName())).append("</h2>");
            b.append("<a class='dl' href='/download?f=").append(enc(target.getName()))
                    .append("'>下载日志文件 ↓</a> ");
            b.append("<button onclick='cp()'>复制全部文本</button>");
            b.append("<div id='msg' class='muted'></div>");
            b.append("<pre id='txt'>").append(esc(content)).append("</pre>");
            b.append("<script>function cp(){var t=document.getElementById('txt').innerText;"
                    + "if(navigator.clipboard){navigator.clipboard.writeText(t).then(function(){"
                    + "document.getElementById('msg').innerText='已复制，可粘贴发送';});}"
                    + "else{var a=document.createElement('textarea');a.value=t;document.body.appendChild(a);"
                    + "a.select();document.execCommand('copy');document.body.removeChild(a);"
                    + "document.getElementById('msg').innerText='已复制，可粘贴发送';}}</script>");
        }
        tail(b);
        return b.toString();
    }

    private static void head(StringBuilder b, String title) {
        b.append("<!DOCTYPE html><html lang='zh-CN'><head><meta charset='UTF-8'>")
                .append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
                .append("<title>").append(esc(title)).append("</title><style>")
                .append("body{font-family:-apple-system,system-ui,sans-serif;margin:0;padding:18px;")
                .append("background:#f5f5f5;color:#222;font-size:15px;}")
                .append("h2{font-size:18px;margin:8px 0 16px;}")
                .append("a{color:#185FA5;text-decoration:none;}")
                .append("ul{list-style:none;padding:0;}")
                .append("li{background:#fff;margin:8px 0;padding:14px;border-radius:8px;}")
                .append("button{background:#185FA5;color:#fff;border:0;padding:10px 16px;border-radius:6px;font-size:15px;}")
                .append("pre{white-space:pre-wrap;word-break:break-all;background:#fff;padding:14px;")
                .append("border-radius:8px;line-height:1.5;font-size:13px;}")
                .append(".muted{color:#888;font-size:13px;}")
                .append(".dl{display:inline-block;background:#0F6E56;color:#fff;padding:8px 12px;")
                .append("border-radius:6px;text-decoration:none;font-size:14px;}")
                .append("</style></head><body>");
    }

    private static void tail(StringBuilder b) { b.append("</body></html>"); }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String enc(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }
}

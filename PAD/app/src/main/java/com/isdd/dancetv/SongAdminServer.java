package com.isdd.dancetv;

import android.content.Context;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

/**
 * 0.1007 局域网歌曲管理后台：App 内启动 HTTP 服务(8897)，浏览器访问局域网 IP 即可
 * 查看全部歌曲（封面/信息/多条件筛选）、删除歌曲、上传 ipk。
 * 所有曲库读写通过 {@link Api} 回调交给 MainActivity，本类只负责 HTTP 传输与页面。
 */
public final class SongAdminServer {
    public static final int PORT = 8897;

    /** 曲库操作回调，由 MainActivity 实现。 */
    public interface Api {
        String listSongsJson();                          // 全部歌曲 JSON 数组（含 key/title/artist/version/difficulty/cover）
        String versionNamesJson();                       // 版本表 {id:name}
        byte[] coverBytes(String key);                   // 封面图字节
        byte[] verLogoBytes(String id);                  // 版本logo字节（id 空=默认logo）
        String songInfoJson(String key);                 // 单曲详情 JSON
        boolean deleteSong(String key);                  // 硬删除（文件直接删除，不可恢复）
        boolean uploadSong(String fileName, byte[] data);// 上传 ipk 并导入曲库
        String rootLabel();                              // 当前曲库来源描述
        /** ★1.0008 房间操作台数据桥：action=state/members/songs/chat_send/chat_pull/recommend/download/mystate，
         *  params 为简单键值（URL 查询串形式）。返回 JSON 字符串；非房间态返回 {"room":false}。 */
        String roomApi(String action, String params);
    }

    private final Context app;
    private final Api api;
    private ServerSocket server;
    private Thread thread;

    public SongAdminServer(Context c, Api api) {
        this.app = c.getApplicationContext();
        this.api = api;
    }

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
        }, "songadmin-http");
        thread.setDaemon(true);
        thread.start();
    }

    public synchronized void stop() {
        if (server != null) { try { server.close(); } catch (Exception ignored) {} server = null; }
        if (thread != null) { thread.interrupt(); thread = null; }
    }

    public boolean isRunning() { return thread != null && thread.isAlive(); }

    // ===== HTTP 处理 =====

    private void handle(Socket s) {
        try {
            s.setSoTimeout(30000);
            InputStream in = s.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.ISO_8859_1));
            String req = br.readLine();
            if (req == null) { s.close(); return; }
            String[] parts = req.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String target = parts.length > 1 ? parts[1] : "/";
            int q = target.indexOf('?');
            String path = q >= 0 ? target.substring(0, q) : target;
            String query = q >= 0 ? target.substring(q + 1) : "";

            int contentLen = 0;
            String contentType = "";
            String hdr;
            while ((hdr = br.readLine()) != null && !hdr.isEmpty()) {
                String low = hdr.toLowerCase(java.util.Locale.ROOT);
                if (low.startsWith("content-length:")) {
                    try { contentLen = Integer.parseInt(hdr.substring(hdr.indexOf(':') + 1).trim()); } catch (Exception ignored) {}
                } else if (low.startsWith("content-type:")) {
                    contentType = hdr.substring(hdr.indexOf(':') + 1).trim();
                }
            }

            byte[] body = new byte[0];
            if (contentLen > 0 && contentLen < 300 * 1024 * 1024) {
                // ★12-12 20:18 修复：header 用 BufferedReader 读会预读缓冲把 body 一起吞进 br，
                //  再从裸 in 读 contentLen 字节读不到（小 body 必空 → 聊天发送 text 丢失）。
                //  统一从 br 读字符再按 ISO_8859_1 还原字节，保证 body 不丢。
                body = readExactFromReader(br, contentLen);
            }

            if ("POST".equals(method) && "/api/delete".equals(path)) {
                String k = param(query, "k");
                if (k.isEmpty()) k = formField(body, "k");
                boolean ok = api.deleteSong(k);
                sendJson(s, "{\"ok\":" + ok + ",\"msg\":" + quote(ok ? "已永久删除文件（不可恢复）" : "删除失败") + "}");
                return;
            }
            if ("POST".equals(method) && "/api/upload".equals(path)) {
                UploadFile uf = parseMultipart(body, contentType);
                if (uf == null || uf.name.isEmpty() || uf.data.length == 0) {
                    sendJson(s, "{\"ok\":false,\"msg\":" + quote("未收到文件") + "}");
                    return;
                }
                boolean ok = api.uploadSong(uf.name, uf.data);
                sendJson(s, "{\"ok\":" + ok + ",\"msg\":" + quote(ok ? "导入成功：" + uf.name : "导入失败") + "}");
                return;
            }
            if ("/api/songs".equals(path)) { sendJsonRaw(s, api.listSongsJson()); return; }
            if ("/api/root".equals(path)) {
                sendJson(s, "{\"label\":" + quote(api.rootLabel()) + "}");
                return;
            }
            if ("/api/versions".equals(path)) { sendJsonRaw(s, api.versionNamesJson()); return; }
            if ("/cover".equals(path)) {
                byte[] img = api.coverBytes(param(query, "k"));
                if (img == null || img.length == 0) send404(s);
                else sendBinary(s, "image/jpeg", img);
                return;
            }
            if ("/verlogo".equals(path)) {
                byte[] img = api.verLogoBytes(param(query, "id"));
                if (img == null || img.length == 0) send404(s);
                else sendBinary(s, "image/png", img);
                return;
            }
            if ("/info".equals(path)) { sendJsonRaw(s, api.songInfoJson(param(query, "k"))); return; }
            // ★1.0008 房间操作台接口：手机扫自家电视的码后，房间态显示聊天/发歌/持有矩阵
            if (path.startsWith("/api/room/")) {
                String action = path.substring("/api/room/".length());
                // ★房间操作台：POST(JSON body) 的 text/key/id 必须传给 roomApi，否则聊天发送拿到空文本、
                //  消息不入 log → 聊天框永远空白。GET 用 query，POST 用 body（JSON 字符串， MainActivity 侧有 optString fallback）。
                String roomParams = query;
                if (body != null && body.length > 0) {
                    String bodyStr = new String(body, "UTF-8").trim();
                    if (!bodyStr.isEmpty()) roomParams = bodyStr;
                }
                String roomJson = api.roomApi(action, roomParams);
                sendJsonRaw(s, roomJson == null ? "{\"ok\":false}" : roomJson);
                return;
            }
            // 默认主页
            sendHtml(s, pageHtml());
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static byte[] readExact(InputStream in, int len) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int remain = len, n;
        while (remain > 0 && (n = in.read(buf, 0, Math.min(buf.length, remain))) > 0) {
            bo.write(buf, 0, n); remain -= n;
        }
        return bo.toByteArray();
    }

    /** ★从已缓冲 body 的 BufferedReader 读取指定字节数（header 与 body 同源，避免预读丢字节）。 */
    private static byte[] readExactFromReader(BufferedReader br, int len) throws Exception {
        char[] buf = new char[8192];
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int remain = len, n;
        while (remain > 0 && (n = br.read(buf, 0, Math.min(buf.length, remain))) > 0) {
            String chunk = new String(buf, 0, n);
            for (int i = 0; i < n; i++) bo.write(chunk.charAt(i) & 0xFF);
            remain -= n;
        }
        return bo.toByteArray();
    }

    private static String param(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String pair : query.split("&")) {
            int i = pair.indexOf('=');
            if (i < 0) continue;
            if (pair.substring(0, i).equals(key)) return decode(pair.substring(i + 1));
        }
        return "";
    }

    private static String formField(byte[] body, String key) {
        String s = new String(body, StandardCharsets.UTF_8);
        String token = "name=\"" + key + "\"";
        int p = s.indexOf(token);
        if (p < 0) return "";
        p = s.indexOf("\r\n\r\n", p);
        if (p < 0) return "";
        int start = p + 4;
        int end = s.indexOf("\r\n", start);
        if (end < 0) end = s.length();
        return decode(s.substring(start, end).trim());
    }

    private static String decode(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    private static final class UploadFile {
        String name = "";
        byte[] data = new byte[0];
    }

    /** 解析 multipart/form-data，取第一个带 filename 的文件字段。 */
    private static UploadFile parseMultipart(byte[] body, String contentType) {
        UploadFile uf = new UploadFile();
        try {
            int bi = contentType.toLowerCase(java.util.Locale.ROOT).indexOf("boundary=");
            if (bi < 0) return null;
            String boundary = contentType.substring(bi + 9).split(";")[0].trim();
            byte[] delim = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
            int start = indexOf(body, delim, 0);
            if (start < 0) return null;
            start += delim.length;
            while (start < body.length && body[start] == '-') start++; // 跳过 "--" 结尾
            int partEnd = indexOf(body, delim, start);
            if (partEnd < 0) partEnd = body.length;
            int headerEnd = indexOf(body, "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1), start);
            if (headerEnd < 0 || headerEnd >= partEnd) return null;
            String header = new String(body, start, headerEnd - start, StandardCharsets.ISO_8859_1);
            int fn = header.indexOf("filename=\"");
            if (fn < 0) return null;
            int fnEnd = header.indexOf('"', fn + 10);
            if (fnEnd < 0) return null;
            String rawName = header.substring(fn + 10, fnEnd);
            int slash = Math.max(rawName.lastIndexOf('\\'), rawName.lastIndexOf('/'));
            if (slash >= 0) rawName = rawName.substring(slash + 1);
            uf.name = decode(rawName);
            if (uf.name.isEmpty() || uf.name.equals(".ipk") && rawName.equals(".ipk")) return null;
            int dataStart = headerEnd + 4;
            int dataEnd = partEnd;
            if (dataEnd >= 2 && body[dataEnd - 2] == '\r' && body[dataEnd - 1] == '\n') dataEnd -= 2;
            uf.data = new byte[dataEnd - dataStart];
            System.arraycopy(body, dataStart, uf.data, 0, uf.data.length);
            return uf;
        } catch (Exception e) { return null; }
    }

    private static int indexOf(byte[] src, byte[] target, int from) {
        outer:
        for (int i = from; i <= src.length - target.length; i++) {
            for (int j = 0; j < target.length; j++) if (src[i + j] != target[j]) continue outer;
            return i;
        }
        return -1;
    }

    // ===== 响应工具 =====

    private static void sendJson(Socket s, String json) throws Exception { sendJsonRaw(s, json); }

    private static void sendJsonRaw(Socket s, String json) throws Exception {
        byte[] bytes = (json == null ? "[]" : json).getBytes(StandardCharsets.UTF_8);
        writeHead(s, "200 OK", "application/json; charset=UTF-8", bytes.length);
        s.getOutputStream().write(bytes);
        s.getOutputStream().flush();
    }

    private static void sendHtml(Socket s, String html) throws Exception {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        writeHead(s, "200 OK", "text/html; charset=UTF-8", bytes.length);
        s.getOutputStream().write(bytes);
        s.getOutputStream().flush();
    }

    private static void sendBinary(Socket s, String type, byte[] data) throws Exception {
        writeHead(s, "200 OK", type, data.length);
        s.getOutputStream().write(data);
        s.getOutputStream().flush();
    }

    private static void send404(Socket s) throws Exception {
        byte[] b = "not found".getBytes(StandardCharsets.UTF_8);
        writeHead(s, "404 Not Found", "text/plain; charset=UTF-8", b.length);
        s.getOutputStream().write(b);
        s.getOutputStream().flush();
    }

    private static void writeHead(Socket s, String status, String type, int len) throws Exception {
        OutputStream os = s.getOutputStream();
        os.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\n"
                + "Content-Length: " + len + "\r\nConnection: close\r\n"
                + "Cache-Control: no-store\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    }

    private static String quote(String s) {
        if (s == null) return "\"\"";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') b.append("\\\"");
            else if (c == '\\') b.append("\\\\");
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else b.append(c);
        }
        return b.append('"').toString();
    }

    // ===== 管理页面（内联 HTML/CSS/JS，无外部依赖） =====

    private String pageHtml() {
        StringBuilder b = new StringBuilder();
        b.append("<!DOCTYPE html><html lang='zh-CN'><head><meta charset='UTF-8'>");
        b.append("<meta name='viewport' content='width=device-width,initial-scale=1'>");
        b.append("<title>舞动TV · 歌曲管理</title><style>");
        b.append("*{box-sizing:border-box}body{font-family:-apple-system,system-ui,'Microsoft YaHei',sans-serif;margin:0;");
        b.append("background:#f4f5f7;color:#222;font-size:14px}header{position:sticky;top:0;z-index:10;background:#fff;");
        b.append("padding:14px 18px;box-shadow:0 1px 6px rgba(0,0,0,.08)}h1{font-size:19px;margin:0 0 4px}.sub{color:#888;font-size:12px}");
        b.append(".bar{display:flex;gap:8px;flex-wrap:wrap;margin-top:12px}input,select,button{font-size:14px;padding:8px 10px;");
        b.append("border:1px solid #ddd;border-radius:7px;background:#fff}input[type=search]{flex:1;min-width:160px}");
        b.append("button{cursor:pointer;background:#185FA5;color:#fff;border-color:#185FA5}button.ghost{background:#fff;color:#185FA5}");
        b.append("button.danger{background:#c0392b;border-color:#c0392b}.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(170px,1fr));");
        b.append("gap:12px;padding:16px}.card{background:#fff;border-radius:10px;overflow:hidden;box-shadow:0 1px 5px rgba(0,0,0,.08);cursor:pointer}");
        b.append(".card img{width:100%;aspect-ratio:2/1;object-fit:cover;background:#e9eaec;display:block}.card .meta{padding:9px}");
        b.append(".card .t{font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}.card .a{color:#888;font-size:12px;margin-top:3px}");
        b.append(".tags{margin-top:6px}.tag{display:inline-block;background:#eef3fa;color:#185FA5;border-radius:4px;padding:1px 6px;font-size:11px;margin-right:4px}");
        b.append(".frow{display:flex;align-items:center;gap:6px;flex-wrap:wrap;width:100%;margin-top:2px}.frow .lb{color:#888;font-size:12px;min-width:48px}");
        b.append(".chip{cursor:pointer;user-select:none;border:1px solid #ddd;border-radius:14px;padding:4px 11px;font-size:12px;background:#fff;color:#555;transition:all .12s}");
        b.append(".chip.on{background:#185FA5;border-color:#185FA5;color:#fff}.chip.s.on{background:#c0392b;border-color:#c0392b}");
        b.append("#mask{position:fixed;inset:0;background:rgba(0,0,0,.5);display:none;align-items:center;justify-content:center;z-index:20}");
        b.append("#dlg{background:#fff;border-radius:14px;padding:20px;width:min(560px,92vw);max-height:90vh;overflow:auto}");
        b.append("#dlg img{width:100%;aspect-ratio:2/1;object-fit:cover;border-radius:8px;background:#e9eaec}");
        b.append("#dlg .row{margin:8px 0}.dlgbtns{display:flex;gap:8px;justify-content:flex-end;margin-top:16px}");
        b.append("#toast{position:fixed;bottom:24px;left:50%;transform:translateX(-50%);background:#333;color:#fff;padding:10px 18px;");
        b.append("border-radius:8px;display:none;z-index:30}.empty{text-align:center;color:#999;padding:60px 0}");
        b.append("</style></head><body><header><h1>舞动TV · 歌曲管理后台</h1>");
        b.append("<div class='sub' id='root' style='display:flex;align-items:center;gap:8px;min-height:34px'>");
        b.append("<img id='vlogo' src='/verlogo' style='height:30px;max-width:80px;object-fit:contain'>");
        b.append("<span id='rootTxt'></span></div><div class='bar'>");
        b.append("<input type='search' id='q' placeholder='搜索歌名 / 歌手 / 文件名' oninput='render()'>");
        b.append("<select id='ver' onchange='render();setVerLogo()'><option value=''>全部版本</option></select>");
        // 难度/强度：游戏内命名，点击式可多选（chips）。data-v 为索引值 0~4。
        b.append("<div class='frow'><span class='lb'>难度</span>");
        String[] dn = {"乐", "易", "劲", "燃", "极"};
        for (int i = 0; i < dn.length; i++)
            b.append("<span class='chip' data-g='dif' data-v='" + i + "' onclick='toggleChip(this)'>" + dn[i] + "</span>");
        b.append("</div><div class='frow'><span class='lb'>强度</span>");
        String[] sn = {"舒缓", "轻松", "适中", "激烈", "极限"};
        for (int i = 0; i < sn.length; i++)
            b.append("<span class='chip s' data-g='sw' data-v='" + i + "' onclick='toggleChip(this)'>" + sn[i] + "</span>");
        b.append("</div>");
        b.append("<button class='ghost' onclick='document.getElementById(\"file\").click()'>上传 ipk（可多选）</button>");
        b.append("<span id='prog' style='color:#c0392b;font-weight:600'></span>");
        b.append("<input type='file' id='file' accept='.ipk,.jdtv' multiple style='display:none' onchange='upload()'>");
        b.append("</div></header><div class='grid' id='grid'></div>");
        b.append("<div id='mask' onclick='if(event.target===this)closeDlg()'><div id='dlg'></div></div>");
        b.append("<div id='toast'></div><script>");
        b.append("var songs=[],cur=null;");
        b.append("function esc(s){return (s==null?'':String(s)).replace(/[&<>\"']/g,function(c){return {'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;',\"'\":'&#39;'}[c]})}");
        b.append("function toast(m){var t=document.getElementById('toast');t.textContent=m;t.style.display='block';clearTimeout(t._t);t._t=setTimeout(function(){t.style.display='none'},2200)}");
        b.append("function load(){fetch('/api/songs').then(function(r){return r.json()}).then(function(d){songs=d||[];render()});");
        b.append("fetch('/api/root').then(function(r){return r.json()}).then(function(v){document.getElementById('rootTxt').textContent='当前曲库 '+((v&&v.label)||'')}).catch(function(){});");
        b.append("fetch('/api/versions').then(function(r){return r.json()}).then(function(v){var s=document.getElementById('ver');(v||[]).forEach(function(p){var o=document.createElement('option');o.value=p[0];o.text=p[1];s.appendChild(o)})});}");
        b.append("function setVerLogo(){var id=document.getElementById('ver').value;document.getElementById('vlogo').src='/verlogo?id='+encodeURIComponent(id)}");
        b.append("var DIFF=['乐','易','劲','燃','极'],SWEAT=['舒缓','轻松','适中','激烈','极限'];");
        b.append("function toggleChip(el){el.classList.toggle('on');render()}");
        b.append("function picked(g){var a=[];document.querySelectorAll('.chip.on[data-g='+g+']').forEach(function(e){a.push(e.dataset.v)});return a}");
        b.append("function render(){var q=document.getElementById('q').value.trim().toLowerCase();var ver=document.getElementById('ver').value;var dif=picked('dif'),sw=picked('sw');");
        b.append("var list=songs.filter(function(s){if(q&&(String(s.title||'')+String(s.artist||'')+String(s.file||'')).toLowerCase().indexOf(q)<0)return false;");
        b.append("if(ver&&String(s.version)!==ver)return false;");
        b.append("if(dif.length&&dif.indexOf(String(s.difficulty))<0)return false;");
        b.append("if(sw.length&&sw.indexOf(String(s.sweat))<0)return false;return true});");
        b.append("var g=document.getElementById('grid');if(!list.length){g.innerHTML='<div class=\"empty\">没有匹配的歌曲</div>';return}");
        b.append("g.innerHTML=list.map(function(s,i){var tags='<span class=\"tag\">'+esc(s.versionName||('版本'+s.version))+'</span>';");
        b.append("if(s.difficulty!==''&&s.difficulty!=null&&DIFF[+s.difficulty])tags+='<span class=\"tag\">'+DIFF[+s.difficulty]+'</span>';");
        b.append("if(s.sweat!==''&&s.sweat!=null&&SWEAT[+s.sweat])tags+='<span class=\"tag\">'+SWEAT[+s.sweat]+'</span>';");
        b.append("return '<div class=\"card\" onclick=\"detail('+i+')\"><img loading=\"lazy\" src=\"/cover?k='+encodeURIComponent(s.key)+'\"><div class=\"meta\"><div class=\"t\">'+esc(s.title||s.name)+'</div><div class=\"a\">'+esc(s.artist||'')+'</div><div class=\"tags\">'+tags+'</div></div></div>'}).join('');");
        b.append("window._list=list}");
        b.append("function detail(i){var s=window._list[i];if(!s)return;cur=s;fetch('/info?k='+encodeURIComponent(s.key)).then(function(r){return r.json()}).then(function(d){");
        b.append("var x=d||{};var df=(x.difficulty!==''&&x.difficulty!=null&&DIFF[+x.difficulty])?DIFF[+x.difficulty]:'';var sw=(x.sweat!==''&&x.sweat!=null&&SWEAT[+x.sweat])?SWEAT[+x.sweat]:'';var rows='';[['歌名',x.title],['歌手',x.artist],['版本',x.versionName],['难度',df],['强度',sw],['舞者',x.coach],['年份',x.year],['文件',x.file],['路径',x.path],['大小',x.size]].forEach(function(p){if(p[1]!=null&&p[1]!=='')rows+='<div class=\"row\"><b>'+p[0]+'：</b>'+esc(p[1])+'</div>'});");
        b.append("document.getElementById('dlg').innerHTML='<img src=\"/cover?k='+encodeURIComponent(s.key)+'\"><h2>'+esc(s.title||s.name)+'</h2>'+rows+'<div class=\"dlgbtns\"><button class=\"ghost\" onclick=\"closeDlg()\">关闭</button><button class=\"danger\" onclick=\"del()\">删除歌曲</button></div>';");
        b.append("document.getElementById('mask').style.display='flex'})}");
        b.append("function closeDlg(){document.getElementById('mask').style.display='none';cur=null}");
        b.append("function del(){if(!cur)return;if(!confirm('⚠️ 确定永久删除「'+(cur.title||cur.name)+'」？\\n\\n文件将直接从磁盘删除，不可恢复！'))return;");
        b.append("var k=cur.key;fetch('/api/delete',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'k='+encodeURIComponent(k)}).then(function(r){return r.json()}).then(function(d){toast(d.msg);closeDlg();if(d.ok)location.reload()})}");
        b.append("var uploading=false;function upload(){var f=document.getElementById('file');if(uploading||!f.files||!f.files.length)return;uploading=true;");
        b.append("var files=Array.prototype.slice.call(f.files),idx=0,okN=0,failN=0,pg=document.getElementById('prog');");
        b.append("function step(){if(idx>=files.length){pg.textContent='';uploading=false;f.value='';toast('导入完成：成功 '+okN+' 首，失败 '+failN+' 首');if(okN>0)setTimeout(function(){location.reload()},800);return}");
        b.append("var file=files[idx++];pg.textContent='正在导入 '+idx+'/'+files.length+'（'+file.name+'）';");
        b.append("var fd=new FormData();fd.append('file',file);fetch('/api/upload',{method:'POST',body:fd}).then(function(r){return r.json()}).then(function(d){if(d.ok)okN++;else failN++;step()}).catch(function(){failN++;step()})}step()}");
        b.append("load();</script></body></html>");
        return b.toString();
    }
}

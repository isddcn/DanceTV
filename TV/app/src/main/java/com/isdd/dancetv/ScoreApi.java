package com.isdd.dancetv;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 舞动TV成绩网站接入。
 *
 * ★集中配置：API 基础地址与密钥只在本文件顶部两行。将来 HTTP→HTTPS 只改 BASE_URL 一处，
 * 不要散落到其它文件；也不要关闭证书验证来绕过 HTTPS 错误。
 *
 * ★安全提示（按网站方要求）：下面 KEY 是「受控测试密钥」。正式发布前必须替换为服务端中转
 * （由可信服务端保管密钥并转发成绩），因为 APK 里的密钥可被提取。不要把正式密钥打包进公开发布的 APK。
 * 网站按直连客户端 IP 判地区，若改走中转，需另行配置可信代理与真实客户端 IP 传递。
 *
 * 底层沿用项目现有的原生 HttpURLConnection + org.json（参考 BiliSync），没有引入 OkHttp/Retrofit。
 * 所有方法都是同步阻塞，调用方必须在子线程执行。
 */
public final class ScoreApi {

    // ===== 集中配置（HTTP→HTTPS 只需改 BASE_URL）=====
    private static final int TIMEOUT_MS = 10000;
    private static final String BOUNDARY = "----jdtvScoreBoundary7d3a91";
    // ================================================
    // ★版本头：启动后由 MainActivity 注入；所有请求带上，后台自动活跃记录据此显示真实版本，
    //  避免 versions/cover/pk/room 等请求被记成“未上报”。
    private static volatile String sAppVersion = "";
    public static void setAppVersion(String v) { sAppVersion = (v == null ? "" : v); }
    private static void applyCommonHeaders(java.net.HttpURLConnection conn) {
        Online.authorize(conn);
        if (!sAppVersion.isEmpty()) conn.setRequestProperty("X-App-Version", sAppVersion);
    }

    private ScoreApi() {}
    // ★证书锁定(pinning)：内置 ISRG Root X2 根，让 Android 6.0 电视(系统库无此根)也能验证 api.invalid 的 Let's Encrypt 新链。
    //  仅对本站 API 连接生效；不影响 App 内其它 https(如 B站 api.bilibili.com)。
    private static final String PIN_ROOT_B64 =
            "MIIEcDCCAligAwIBAgIQbI8dxyfHEX97r4U6yYD5zTANBgkqhkiG9w0BAQsFADBPMQswCQYDVQQGEwJVUzEpMCcGA1UEChMgSW50"
            + "ZXJuZXQgU2VjdXJpdHkgUmVzZWFyY2ggR3JvdXAxFTATBgNVBAMTDElTUkcgUm9vdCBYMTAeFw0yNjA1MTMwMDAwMDBaFw0zMjA5"
            + "MDIyMzU5NTlaME8xCzAJBgNVBAYTAlVTMSkwJwYDVQQKEyBJbnRlcm5ldCBTZWN1cml0eSBSZXNlYXJjaCBHcm91cDEVMBMGA1UE"
            + "AxMMSVNSRyBSb290IFgyMHYwEAYHKoZIzj0CAQYFK4EEACIDYgAEzZvVn4CDCuwJSvMWSj5cz3es3mcFDR0HttwW+1qLFNvicWDE"
            + "ukWVEYmO6gbf9yoWHKS5xcUy4APgHoIYOIvXRdgKam7mAHf7AlF9ItgKbppbd9/w+kHsOdx1ymgHDB/qo4H1MIHyMA4GA1UdDwEB"
            + "/wQEAwIBBjAdBgNVHSUEFjAUBggrBgEFBQcDAQYIKwYBBQUHAwIwDwYDVR0TAQH/BAUwAwEB/zAdBgNVHQ4EFgQUfEKWrt5LSDv6"
            + "kviejM9ti6lyN5UwHwYDVR0jBBgwFoAUebRZ5nu25eQBc4AIiMgaWPbpm24wMgYIKwYBBQUHAQEEJjAkMCIGCCsGAQUFBzAChhZo"
            + "dHRwOi8veDEuaS5sZW5jci5vcmcvMBMGA1UdIAQMMAowCAYGZ4EMAQIBMCcGA1UdHwQgMB4wHKAaoBiGFmh0dHA6Ly94MS5jLmxl"
            + "bmNyLm9yZy8wDQYJKoZIhvcNAQELBQADggIBAD2/e9frmMxNpCV03qUHegg+MV2wz9644YoXdqtH8RyWYcBO7xfjjGEXdU1e/o0O"
            + "kEFiynUCOSIk/vLLo7ttz6CPAeNlWfC0XNkoGeWgK6jjXvozBaGuGH5n0UfoshMeWTuURqNN5G00sSXDTBrpp2+mgvdZQjb8K11T"
            + "YMA25QA+YHNfbIEL0BniAhKS2gsnJjSzrdZLI+EZ7SEyqdR2rkjd1KutLDU+n3TFyxjniZVGur4YlhMP3mY/dV95IruAkkjOZier"
            + "6hGBdEgZXXvaCz9u9iVEadsIE75pAGL8oHV5vxdARDiotRpul1IN/UZwzAbrfUFcw1HkAcYD/mlZfnQ2ieCF2MS7j3Vhv7JPDKp4"
            + "5fmykmzYNSrumRW0upFFKDBOoF7hsOb7oLyHS+Uft6jOUfOrogj8YUx38hKb2K20r42OgsSdDdxdeYWcMS3Sb6mwJeSZEYxJ2gaX"
            + "nDSPaKhhrNkYwljyVQyr4Nq+MEJytXNTnHqaAcrNwZlVpcJL1KBnMrMjP7eanvUwL3FYj3cF17jtboLt7gLoi4+2rWZFvn+w54jm"
            + "d/FIuhhZcEaU/wvU6BUNMtcVquVGHp7itQeDth5j+XL3j4WJ2SABwzUl6OeYdgpIt/ITZa+pTT0mQ/r5XyA4MEAiabn7XJjvCERl"
            + "F2dcn2wqJw+CreTkkQ2R";
    private static volatile javax.net.ssl.SSLSocketFactory sPinSslFactory = null;
    private static javax.net.ssl.SSLSocketFactory pinFactory() {
        if (sPinSslFactory != null) return sPinSslFactory;
        synchronized (ScoreApi.class) {
            if (sPinSslFactory != null) return sPinSslFactory;
            try {
                byte[] der = android.util.Base64.decode(PIN_ROOT_B64, android.util.Base64.DEFAULT);
                java.security.cert.CertificateFactory cf = java.security.cert.CertificateFactory.getInstance("X.509");
                java.security.cert.X509Certificate ca = (java.security.cert.X509Certificate) cf.generateCertificate(new java.io.ByteArrayInputStream(der));
                java.security.KeyStore ks = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
                ks.load(null, null);
                ks.setCertificateEntry("isrgRootX2", ca);
                javax.net.ssl.TrustManagerFactory tmf = javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
                tmf.init(ks);
                javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
                ctx.init(null, tmf.getTrustManagers(), new java.security.SecureRandom());
                sPinSslFactory = ctx.getSocketFactory();
            } catch (Throwable t) { sPinSslFactory = null; }
            return sPinSslFactory;
        }
    }
    /** 对本站 https 连接启用证书锁定；http 或非本站连接原样放行。 */
    private static void secureApiConn(java.net.HttpURLConnection conn) {
        try {
            if (conn instanceof javax.net.ssl.HttpsURLConnection && Online.presetHost(conn.getURL())) {
                javax.net.ssl.SSLSocketFactory f = pinFactory();
                if (f != null) ((javax.net.ssl.HttpsURLConnection) conn).setSSLSocketFactory(f);
            }
        } catch (Throwable ignored) {}
    }


    /** 提交结果：ok=是否成功；message=给用户的提示；httpCode=HTTP 状态码（网络失败为 -1）。
     *  duplicate=同编号同成绩重复提交（200，服务端未新增成绩）；code=服务端错误码（409/503 等）。 */
    public static final class Result {
        public final boolean ok;
        public final String message;
        public final int httpCode;
        public final boolean duplicate;
        public final String code;
        Result(boolean ok, String message, int httpCode) {
            this(ok, message, httpCode, false, "");
        }
        Result(boolean ok, String message, int httpCode, boolean duplicate, String code) {
            this.ok = ok; this.message = message; this.httpCode = httpCode;
            this.duplicate = duplicate; this.code = code == null ? "" : code;
        }
    }

    /** 旧版入口：不带 submission_id，仍可提交，但超时重试无法防重。 */
    public static Result submit(String songId, String playerId, int score,
                                String nickname, String biliUid, String avatarDataUri) {
        return submit(null, songId, playerId, score, nickname, biliUid, avatarDataUri);
    }

    /** 提交成绩（子线程调用）。★submission_id 由客户端每条成绩生成一次，重试必须原样带上。
     *  有头像沿用 multipart/form-data，无头像沿用表单 POST，新增字段 submission_id。
     *  @param avatarDataUri 头像 data:image/jpeg;base64,... 或皮肤相对路径；可空，空则不上传头像用网站默认。
     *  @param biliUid B站数字 UID 字符串；非正整数则忽略。 */
    public static Result submit(String submissionId, String songId, String playerId, int score,
                                String nickname, String biliUid, String avatarDataUri) {
        if (songId == null || songId.isEmpty()) return new Result(false, "缺少歌曲ID", -1);
        if (playerId == null || playerId.isEmpty()) return new Result(false, "缺少玩家ID", -1);

        byte[] avatarBytes = decodeAvatar(avatarDataUri);
        String avatarMime = imageMime(avatarDataUri);
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(Online.api() + "?action=submit").openConnection();
            secureApiConn(conn);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setDoOutput(true);
            applyCommonHeaders(conn);

            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("song_id", songId);
            fields.put("player_id", playerId);
            fields.put("score", String.valueOf(score));
            if (nickname != null && !nickname.isEmpty()) fields.put("nickname", nickname);
            String uid = positiveInteger(biliUid);
            if (uid != null) fields.put("bilibili_uid", uid);
            if (submissionId != null && !submissionId.isEmpty()) fields.put("submission_id", submissionId);

            if (avatarBytes != null) {
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + BOUNDARY);
                byte[] body = multipartBody(fields, avatarBytes, avatarMime);
                conn.setFixedLengthStreamingMode(body.length);
                OutputStream os = conn.getOutputStream();
                os.write(body);
                os.flush();
                os.close();
            } else {
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String> e : fields.entrySet()) {
                    if (sb.length() > 0) sb.append('&');
                    sb.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                      .append(URLEncoder.encode(e.getValue(), "UTF-8"));
                }
                OutputStream os = conn.getOutputStream();
                os.write(sb.toString().getBytes("UTF-8"));
                os.flush();
                os.close();
            }

            int code = conn.getResponseCode();
            String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            org.json.JSONObject jo = null;
            try { jo = new org.json.JSONObject(resp); } catch (Exception ignored) {}
            boolean bodyOk = jo != null && jo.optBoolean("ok", false);
            boolean dup = jo != null && jo.optBoolean("duplicate", false);
            String srvCode = jo != null ? jo.optString("code", "") : "";
            String msg = parseMessage(resp);
            // 首次保存 201；同编号同成绩再次提交 200 + ok=true + duplicate=true，均视为成功（不会新增成绩）。
            if (code == 201 || (code == 200 && bodyOk))
                return new Result(true, msg.isEmpty() ? (dup ? "成绩已存在" : "成绩已上传") : msg, code, dup, srvCode);
            if (code == 401) return new Result(false, "接口密钥无效", code, dup, srvCode);
            if (code == 400) return new Result(false, msg.isEmpty() ? "成绩参数不正确" : msg, code, dup, srvCode);
            if (code == 409) return new Result(false, msg.isEmpty() ? "成绩编号冲突" : msg, code, dup,
                    srvCode.isEmpty() ? "SUBMISSION_ID_CONFLICT" : srvCode);
            if (code == 503) return new Result(false, msg.isEmpty() ? "成绩库繁忙，稍后自动重试" : msg, code, dup,
                    srvCode.isEmpty() ? "DATABASE_BUSY" : srvCode);
            return new Result(false, msg.isEmpty() ? ("上传失败(" + code + ")") : msg, code, dup, srvCode);
        } catch (java.net.SocketTimeoutException e) {
            return new Result(false, "上传超时，请检查网络", -1);
        } catch (java.net.ConnectException e) {
            return new Result(false, "无法连接成绩网站", -1);
        } catch (Exception e) {
            return new Result(false, "上传失败：" + e.getMessage(), -1);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ===== 查询接口：先封装好，暂未接入 UI =====

    /** 获取网站全部歌曲资料：返回 songs 数组，每条含 id/title/artist/cover/version。 */
    public static JSONArray songs() throws Exception {
        if (BuildConfig.PUBLIC_EDITION) return new JSONArray();
        return getObject("action=songs").optJSONArray("songs");
    }

    /** 单曲排行榜：period=week/month/quarter/year/all/event:编号。 */
    public static JSONObject leaderboard(String songId, String period) throws Exception {
        return getObject("action=leaderboard&song=" + enc(songId) + "&period=" + enc(period));
    }

    /** 玩家总分榜。 */
    public static JSONObject players(String period) throws Exception {
        return getObject("action=players&period=" + enc(period));
    }

    /** 某玩家各歌曲历史最高分。 */
    public static JSONObject player(String playerId) throws Exception {
        return getObject("action=player&id=" + enc(playerId));
    }

    /** 活动与网站设置。 */
    static boolean relayEnabled() throws Exception {
        return getObjectWithKey("action=relay_status").getBoolean("relay_enabled");
    }

    public static JSONObject options() throws Exception {
        return getObjectWithKey("action=options"); // ★0.1007：X-API-Key，未知版本默认Logo也走此接口
    }

    /** ★通用后台口令提交：搜索框输入 code+口令+ok 时提取中间口令，POST 到 action=password_mode。
     *  body {"command":"<口令>"}，带 X-API-Key；如 isddpkmode 触发全局PK模式开关，服务器自动切换。
     *  返回 {"ok":true,"mode":"on"} 或 {"error":"口令错误"}。
     *  toggle 非幂等，请勿因超时自动重试；超时后先查 options 确认当前状态。 */
    public static JSONObject submitCodeCommand(String command) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("command", command == null ? "" : command);
        return postJson("action=password_mode", f, null);
    }

    /** ★启动统计：上报本次启动的客户端版本。IP/地区由服务器从连接来源自动识别（客户端传的 IP 不可信、后台不收）。
     *  服务器写入 app_activity 表（day/ip/region/app_version/last_seen），60 秒内同 IP 去重。
     *  子线程调用；失败静默，绝不影响启动。 */
    public static JSONObject appActivity(String appVersion) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("app_version", appVersion == null ? "" : appVersion);
        return postJson("action=app_activity", f, null);
    }

    /** 首页歌曲榜：period=week/month/all 等；先取周期内最近有提交的歌曲，再按各曲最高分排序。
     *  返回 entries[]，每条含 song(歌曲ID)/score/nickname/region/has_avatar/bilibili_uid/last_played。 */
    public static JSONObject home(String period) throws Exception {
        if (BuildConfig.PUBLIC_EDITION) return new JSONObject();
        return getObject("action=home&period=" + enc(period));
    }

    /** ★0.1007 版本表：返回 {"ok":true,"data":[{id,sort,name,image},...]}，带 X-API-Key。失败抛异常。 */
    public static JSONObject versions() throws Exception {
        if (BuildConfig.PUBLIC_EDITION) return new JSONObject();
        return getObjectWithKey("action=versions");
    }

    /** ★0.1007 版本图片：id=原始编号，返回 PNG/JPEG 字节（带 X-API-Key）；失败返回 null。 */
    public static byte[] versionImage(String id) {
        if (BuildConfig.PUBLIC_EDITION) return null;
        if (id == null || id.isEmpty()) return null;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(Online.api() + "?action=version_image&id=" + enc(id)).openConnection();
            secureApiConn(conn);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            applyCommonHeaders(conn);
            if (conn.getResponseCode() != 200) return null;
            return readBytes(conn.getInputStream());
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 公开PK列表：返回 server_time_ms 与 challenges[]（match_id/song_id/song/host/player_count/max_players/join_deadline）。 */
    public static JSONObject pkList() throws Exception {
        return getObjectWithKey("action=pk_list");
    }

    /** PK胜率榜：period=all/week/month/quarter/year，limit 1~100。
     *  返回 players[]，每条含 nickname/avatar_url/region/matches/wins/win_rate/total_score。 */
    public static JSONObject pkStats(String period, int limit) throws Exception {
        return getObjectWithKey("action=pk_stats&period=" + enc(period) + "&limit=" + limit);
    }

    /** PK历史：返回该玩家已完成的PK记录。 */
    public static JSONObject pkHistory(String playerId, int limit) throws Exception {
        return getObjectWithKey("action=pk_history&player_id=" + enc(playerId) + "&limit=" + limit);
    }

    // ===== PK 实时对战操作（POST）=====
    // ★所有方法同步阻塞，调用方必须在子线程。返回 JSONObject（成功）或抛异常；
    //  HTTP 4xx 的 {"error":...} 也解析进返回的 JSONObject，调用方用 has("error") 判断。

    /** 发起公开PK：mode=open。返回 participant_token + pk（含 match_id/status/song/players）。
     *  房主提前开始、加入、准备、上报分数都依赖返回里的 match_id 与 participant_token。 */
    public static JSONObject pkCreateOpen(String playerId, String nickname, String songId,
                                          String biliUid, String avatarDataUri) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("mode", "open");
        f.put("player_id", playerId);
        f.put("nickname", nickname == null ? "" : nickname);
        f.put("song_id", songId);
        String uid = positiveInteger(biliUid);
        if (uid != null) f.put("bilibili_uid", uid);
        return postWithAvatar("action=pk_create", f, avatarDataUri, null);
    }

    /** 加入公开PK。返回 participant_token + pk。 */
    public static JSONObject pkJoin(String matchId, String playerId, String nickname,
                                    String biliUid, String avatarDataUri) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("match_id", matchId);
        f.put("player_id", playerId);
        f.put("nickname", nickname == null ? "" : nickname);
        String uid = positiveInteger(biliUid);
        if (uid != null) f.put("bilibili_uid", uid);
        return postWithAvatar("action=pk_join", f, avatarDataUri, null);
    }

    /** 查询PK状态：GET，需要本人 X-PK-Token。状态自动推进以服务器为准。 */
    public static JSONObject pkState(String matchId, String pkToken) throws Exception {
        return getObjectWithToken("action=pk_state&match_id=" + enc(matchId), pkToken);
    }

    /** 房主提前开始（至少2人+已选歌）。需要 X-PK-Token。 */
    public static JSONObject pkStart(String matchId, String pkToken) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("match_id", matchId);
        return postJson("action=pk_start", f, pkToken);
    }

    /** 准备完成：本地歌曲加载完成后调用。需要 X-PK-Token。 */
    public static JSONObject pkReady(String matchId, String pkToken) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("match_id", matchId);
        return postJson("action=pk_ready", f, pkToken);
    }

    /** 每10秒上报真实当前分数（0~999999999，不能低于已上报分）。返回 pk.players 可刷新对手分。
     *  需要 X-PK-Token。 */
    public static JSONObject pkScore(String matchId, int score, String pkToken) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("match_id", matchId);
        f.put("score", String.valueOf(Math.max(0, score)));
        return postJson("action=pk_score", f, pkToken);
    }

    /** 上传最终分数（歌曲结束立即调用，不写普通榜单、不重复 submit）。需要 X-PK-Token。
     *  返回 pk.results（名次）或 pk（视服务端），统一由调用方兼容解析。 */
    public static JSONObject pkFinish(String matchId, int score, String pkToken) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("match_id", matchId);
        f.put("score", String.valueOf(Math.max(0, score)));
        return postJson("action=pk_finish", f, pkToken);
    }

    /** 退出PK（房主退出会取消）。需要 X-PK-Token。 */
    public static JSONObject pkLeave(String matchId, String pkToken) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("match_id", matchId);
        return postJson("action=pk_leave", f, pkToken);
    }

    /** PK结果（已完成后查询全部参与者最终分/名次）。GET，只需 X-API-Key。 */
    public static JSONObject pkResult(String matchId) throws Exception {
        return getObjectWithKey("action=pk_result&match_id=" + enc(matchId));
    }

    // ===== 房间玩法 2.0 信令接口（action=room2_*，服务器只做信令/房态/中继）=====
    // ★所有方法同步阻塞，调用方必须在子线程。歌曲字节流不走这里，走 TV↔TV P2P。

    private static JSONObject roomPost(String action, Map<String, String> f, String roomToken) throws Exception {
        org.json.JSONObject jo = new org.json.JSONObject();
        if (f != null) for (Map.Entry<String, String> e : f.entrySet()) jo.put(e.getKey(), e.getValue());
        return roomPostBody(action, jo, roomToken);
    }

    /** ★12-12 20:40：room2_msg 的 data 必须是 JSON 对象（后端 is_array 判断），不能用 roomPost 的字符串化。 */
    private static JSONObject roomPostBody(String action, org.json.JSONObject jo, String roomToken) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(Online.api() + "?action=" + action).openConnection();
            secureApiConn(conn);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setDoOutput(true);
            applyCommonHeaders(conn);
            if (roomToken != null && !roomToken.isEmpty()) conn.setRequestProperty("X-Room-Token", roomToken);
            byte[] body = jo.toString().getBytes("UTF-8");
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setFixedLengthStreamingMode(body.length);
            OutputStream os = conn.getOutputStream();
            os.write(body); os.flush(); os.close();
            int code = conn.getResponseCode();
            String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            return new JSONObject(resp);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static JSONObject roomGet(String query, String roomToken) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(Online.api() + "?" + query).openConnection();
            secureApiConn(conn);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            applyCommonHeaders(conn);
            if (roomToken != null && !roomToken.isEmpty()) conn.setRequestProperty("X-Room-Token", roomToken);
            int code = conn.getResponseCode();
            String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            return new JSONObject(resp);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 建房：返回 participant_token + room（含 6 位 room_code）。songs 为本地歌曲 ID 数组。 */
    public static JSONObject roomCreate(String pid, String nickname, String cardId,
                                        org.json.JSONArray songs, String pubIp, int pubPort) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("pid", pid); f.put("nickname", nickname); f.put("card_id", cardId == null ? "" : cardId);
        f.put("songs", songs == null ? "[]" : songs.toString());
        f.put("pub_ip", pubIp == null ? "" : pubIp); f.put("pub_port", String.valueOf(pubPort));
        return roomPost("room2_create", f, null);
    }

    /** 进房：code 为 R+6位房号 或纯 6 位。 */
    public static JSONObject roomJoin(String code, String pid, String nickname, String cardId,
                                      org.json.JSONArray songs, String pubIp, int pubPort) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("code", code); f.put("pid", pid); f.put("nickname", nickname);
        f.put("card_id", cardId == null ? "" : cardId);
        f.put("songs", songs == null ? "[]" : songs.toString());
        f.put("pub_ip", pubIp == null ? "" : pubIp); f.put("pub_port", String.valueOf(pubPort));
        return roomPost("room2_join", f, null);
    }

    public static JSONObject roomState(String roomToken) throws Exception {
        return roomGet("action=room2_state", roomToken);
    }
    public static JSONObject roomHeartbeat(String roomToken, String pubIp, int pubPort) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("pub_ip", pubIp == null ? "" : pubIp); f.put("pub_port", String.valueOf(pubPort));
        return roomPost("room2_heartbeat", f, roomToken);
    }
    public static JSONObject roomSongs(String roomToken, org.json.JSONArray songs) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("songs", songs == null ? "[]" : songs.toString());
        return roomPost("room2_songs", f, roomToken);
    }
    public static JSONObject roomSelectSong(String roomToken, String songId) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>(); f.put("song_id", songId);
        return roomPost("room2_select_song", f, roomToken);
    }
    public static JSONObject roomBegin(String roomToken) throws Exception {
        return roomPost("room2_begin", null, roomToken);
    }
    public static JSONObject roomReady(String roomToken) throws Exception {
        return roomPost("room2_ready", null, roomToken);
    }
    /** ★1.0008 房间选角：ready=1 并上报认领的人物卡位置 coach（-1=未认领）。 */
    public static JSONObject roomReady(String roomToken, int coach) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("ready", "1");
        f.put("coach", String.valueOf(coach));
        return roomPost("room2_ready", f, roomToken);
    }
    /** ★房间选角再次按 OK＝取消认领：ready=0（后端 room2_ready 支持 0/1）。 */
    public static JSONObject roomUnready(String roomToken) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("ready", "0");
        return roomPost("room2_ready", f, roomToken);
    }
    /** 1 秒 1 次上报名次数据；extra可含 combo/judges/hr/拍号评级数组等结构化小数据。 */
    public static JSONObject roomScore(String roomToken, int score, JSONObject extra) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("score", String.valueOf(Math.max(0, score)));
        f.put("data", extra == null ? "{}" : extra.toString());
        return roomPost("room2_score", f, roomToken);
    }
    public static JSONObject roomFinish(String roomToken, int score, String grade, boolean offline) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("score", String.valueOf(Math.max(0, score))); f.put("grade", grade == null ? "" : grade);
        f.put("offline", offline ? "1" : "0");
        return roomPost("room2_finish", f, roomToken);
    }
    public static JSONObject roomResult(String roomToken, String roundId) throws Exception {
        LinkedHashMap<String, String> f = new LinkedHashMap<>(); f.put("round_id", roundId);
        return roomPost("room2_result", f, roomToken);
    }
    /** 通用小数据中继：type=chat/signal/beat/sync。 */
    public static JSONObject roomMsg(String roomToken, String type, JSONObject data) throws Exception {
        // ★12-12 20:40 修复聊天各显示各的：后端 room2_msg 要求 data 为 JSON 对象(is_array)，
        //  原来用 roomPost 把 data.toString() 当字符串发出→后端 is_array 失败→广播全部被拒→各端只剩本地自己那条。
        org.json.JSONObject jo = new org.json.JSONObject();
        jo.put("type", type); jo.put("data", data == null ? new org.json.JSONObject() : data);
        return roomPostBody("room2_msg", jo, roomToken);
    }
    /** 按序号拉消息（since 之后），max_seq 用于判断是否还有更多。 */
    public static JSONObject roomMsgs(String roomToken, long since, int limit) throws Exception {
        return roomGet("action=room2_msgs&since=" + since + "&limit=" + limit, roomToken);
    }
    public static JSONObject roomLeave(String roomToken) throws Exception {
        return roomPost("room2_leave", null, roomToken);
    }

    /** JSON POST（无头像上传），带 X-API-Key，可选 X-PK-Token。 */
    private static JSONObject postJson(String action, Map<String, String> fields, String pkToken) throws Exception {
        return postWithAvatar(action, fields, null, pkToken);
    }

    /** POST 统一实现：有头像走 multipart，否则 application/json；带 X-API-Key，可选 X-PK-Token。 */
    private static JSONObject postWithAvatar(String action, Map<String, String> fields,
                                             String avatarDataUri, String pkToken) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(Online.api() + "?" + action).openConnection();
            secureApiConn(conn);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setDoOutput(true);
            applyCommonHeaders(conn);
            if (pkToken != null && !pkToken.isEmpty()) conn.setRequestProperty("X-PK-Token", pkToken);

            byte[] avatar = decodeAvatar(avatarDataUri);
            byte[] body;
            if (avatar != null) {
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + BOUNDARY);
                body = multipartBody(fields, avatar, imageMime(avatarDataUri));
            } else {
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                org.json.JSONObject jo = new org.json.JSONObject();
                for (Map.Entry<String, String> e : fields.entrySet()) jo.put(e.getKey(), e.getValue());
                body = jo.toString().getBytes("UTF-8");
            }
            conn.setFixedLengthStreamingMode(body.length);
            OutputStream os = conn.getOutputStream();
            os.write(body); os.flush(); os.close();

            int code = conn.getResponseCode();
            String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            return new JSONObject(resp); // 4xx 的 {"error":...} 也返回，由调用方判断
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** GET 带 X-PK-Token（pk_state）。 */
    private static JSONObject getObjectWithToken(String query, String pkToken) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(Online.api() + "?" + query).openConnection();
            secureApiConn(conn);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            applyCommonHeaders(conn);
            if (pkToken != null && !pkToken.isEmpty()) conn.setRequestProperty("X-PK-Token", pkToken);
            int code = conn.getResponseCode();
            String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            return new JSONObject(resp);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 站点图片（PK关闭封面等）：path 可为 options 返回的站点根路径相对地址(以 / 开头)
     *  或完整 http(s) URL。相对地址自动与本站协议+主机+端口拼成完整地址，不写死图片在 APK。 */
    public static byte[] siteImage(String path) {
        if (BuildConfig.PUBLIC_EDITION && (path == null || !path.contains("action=avatar&"))) return null;
        if (path == null || path.isEmpty()) return null;
        HttpURLConnection conn = null;
        try {
            String url;
            if (path.startsWith("http://") || path.startsWith("https://")) {
                url = path;
            } else {
                String root = new URL(new URL(Online.api()), "/").toString().replaceAll("/$", "");
                url = root + (path.startsWith("/") ? "" : "/") + path;
            }
            conn = (HttpURLConnection) new URL(url).openConnection();
            secureApiConn(conn);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            applyCommonHeaders(conn); // ★0.1007：站点图片(cover_url/版本图/头像)需鉴权
            if (conn.getResponseCode() != 200) return null;
            return readBytes(conn.getInputStream());
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 网站歌曲封面：cover 文件名来自 songs() 的 cover 字段，路径 /jdtv/covers/<file>。
     *  供首页歌曲榜在本地曲库无封面时兜底。返回 null 表示没有/下载失败。 */
    public static byte[] cover(String coverFile) {
        if (BuildConfig.PUBLIC_EDITION) return null;
        if (coverFile == null || coverFile.isEmpty()) return null;
        HttpURLConnection conn = null;
        try {
            String root = new URL(new URL(Online.api()), "/").toString().replaceAll("/$", "");
            String url = root + "/jdtv/covers/" + coverFile;
            conn = (HttpURLConnection) new URL(url).openConnection();
            secureApiConn(conn);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            applyCommonHeaders(conn); // ★0.1007：站点图片(cover_url/版本图/头像)需鉴权
            if (conn.getResponseCode() != 200) return null;
            return readBytes(conn.getInputStream());
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 玩家头像：无头像可能 404，返回 null 由调用方显示默认头像。 */
    public static byte[] avatar(String playerId) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(Online.api() + "?action=avatar&id=" + enc(playerId)).openConnection();
            secureApiConn(conn);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            if (conn.getResponseCode() != 200) return null;
            return readBytes(conn.getInputStream());
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** ★PK查询专用GET：服务端要求所有PK接口带 X-API-Key（列表/统计/历史/结果都需鉴权）。 */
    private static JSONObject getObjectWithKey(String query) throws Exception {
        return getObjectWithToken(query, null);
    }

    private static JSONObject getObject(String query) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(Online.api() + "?" + query).openConnection();
            secureApiConn(conn);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            int code = conn.getResponseCode();
            String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            JSONObject o = new JSONObject(resp);
            if (code >= 400 && !o.has("ok")) throw new Exception(parseMessage(resp));
            return o;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // ===== 内部工具 =====

    /** data:image base64 → JPEG/PNG/WebP 字节；皮肤相对路径等无字节内容时返回 null（不上传头像）。 */
    private static byte[] decodeAvatar(String uri) {
        if (uri == null || !uri.startsWith("data:image")) return null;
        try {
            int comma = uri.indexOf(',');
            if (comma < 0) return null;
            byte[] bytes = Base64.decode(uri.substring(comma + 1), Base64.NO_WRAP);
            if (bytes.length == 0 || bytes.length > 2 * 1024 * 1024) return null; // 网站限制 2MB
            return bytes;
        } catch (Exception e) {
            return null;
        }
    }

    private static String imageMime(String uri) {
        if (uri == null || !uri.startsWith("data:image")) return "image/jpeg";
        int semi = uri.indexOf(';');
        if (semi > 5) return uri.substring(5, semi); // 去掉 "data:" 前缀
        return "image/jpeg";
    }

    /** 只接受正整数 UID，否则返回 null（网站要求 bilibili_uid 为正整数）。 */
    private static String positiveInteger(String s) {
        if (s == null || !s.matches("\\d+")) return null;
        try {
            long v = Long.parseLong(s);
            return v > 0 ? String.valueOf(v) : null;
        } catch (Exception e) {
            return null;
        }
    }


    /** ★0.1007 未知版本上报：POST {id,name}；返回 {"ok":true,"enabled":false/true}。id 必须非空字符串，name 可空。 */
    public static JSONObject versionReport(String id, String name) throws Exception {
        if (BuildConfig.PUBLIC_EDITION) return new JSONObject();
        if (id == null || id.isEmpty()) return null;
        java.util.LinkedHashMap<String, String> f = new java.util.LinkedHashMap<>();
        f.put("id", id);
        if (name != null && !name.isEmpty()) f.put("name", name);
        return postJson("action=version_report", f, null);
    }

    /** ★0.1007 未知歌曲上报：multipart，字段 song_id/title/artist/version + cover 文件(JPG/PNG/WebP,<=2MB)。
     *  返回 {"ok":true,"enabled":false/true}；重复上报不覆盖后台资料。失败抛异常，调用方静默处理。 */
    public static JSONObject songReport(String songId, String title, String artist,
                                        String version, byte[] cover, String mime) throws Exception {
        if (BuildConfig.PUBLIC_EDITION) return new JSONObject();
        if (songId == null || songId.isEmpty()) return null;
        java.util.LinkedHashMap<String, String> f = new java.util.LinkedHashMap<>();
        f.put("song_id", songId);
        if (title != null && !title.isEmpty()) f.put("title", title);
        if (artist != null && !artist.isEmpty()) f.put("artist", artist);
        if (version != null && !version.isEmpty()) f.put("version", version);
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(Online.api() + "?action=song_report").openConnection();
            secureApiConn(conn);
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setDoOutput(true);
            applyCommonHeaders(conn);
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + BOUNDARY);
            byte[] body = multipartFileBody(f, "cover", "cover", cover, mime);
            conn.setFixedLengthStreamingMode(body.length);
            OutputStream os = conn.getOutputStream();
            os.write(body); os.flush(); os.close();
            int code = conn.getResponseCode();
            String resp = readAll(code >= 400 ? conn.getErrorStream() : conn.getInputStream());
            return new JSONObject(resp);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** multipart：文本字段 + 一个指定字段名/文件名的文件部分。 */
    private static byte[] multipartFileBody(Map<String, String> fields, String fileField,
                                            String fileName, byte[] fileBytes, String mime) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        for (Map.Entry<String, String> e : fields.entrySet()) {
            bos.write(("--" + BOUNDARY + "\r\n").getBytes("UTF-8"));
            bos.write(("Content-Disposition: form-data; name=\"" + e.getKey() + "\"\r\n\r\n").getBytes("UTF-8"));
            bos.write(e.getValue().getBytes("UTF-8"));
            bos.write("\r\n".getBytes("UTF-8"));
        }
        bos.write(("--" + BOUNDARY + "\r\n").getBytes("UTF-8"));
        bos.write(("Content-Disposition: form-data; name=\"" + fileField + "\"; filename=\"" + fileName + "\"\r\n").getBytes("UTF-8"));
        bos.write(("Content-Type: " + (mime == null ? "application/octet-stream" : mime) + "\r\n\r\n").getBytes("UTF-8"));
        if (fileBytes != null) bos.write(fileBytes);
        bos.write("\r\n".getBytes("UTF-8"));
        bos.write(("--" + BOUNDARY + "--\r\n").getBytes("UTF-8"));
        return bos.toByteArray();
    }

    private static byte[] multipartBody(Map<String, String> fields, byte[] avatar, String mime) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        for (Map.Entry<String, String> e : fields.entrySet()) {
            bos.write(("--" + BOUNDARY + "\r\n").getBytes("UTF-8"));
            bos.write(("Content-Disposition: form-data; name=\"" + e.getKey() + "\"\r\n\r\n").getBytes("UTF-8"));
            bos.write(e.getValue().getBytes("UTF-8"));
            bos.write("\r\n".getBytes("UTF-8"));
        }
        bos.write(("--" + BOUNDARY + "\r\n").getBytes("UTF-8"));
        bos.write(("Content-Disposition: form-data; name=\"avatar\"; filename=\"avatar\"\r\n").getBytes("UTF-8"));
        bos.write(("Content-Type: " + mime + "\r\n\r\n").getBytes("UTF-8"));
        bos.write(avatar);
        bos.write("\r\n".getBytes("UTF-8"));
        bos.write(("--" + BOUNDARY + "--\r\n").getBytes("UTF-8"));
        return bos.toByteArray();
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s == null ? "" : s, "UTF-8");
    }

    private static String parseMessage(String resp) {
        try {
            JSONObject o = new JSONObject(resp);
            return o.optString("message", o.optString("error", ""));
        } catch (Exception e) {
            return "";
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        return new String(readBytes(in), "UTF-8");
    }

    private static byte[] readBytes(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        try { in.close(); } catch (Exception ignored) {}
        return bos.toByteArray();
    }
}

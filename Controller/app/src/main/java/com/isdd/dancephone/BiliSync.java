package com.isdd.dancephone;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.BitmapShader;
import android.graphics.Shader;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * B站用户信息同步：按 uid 取昵称+头像URL，头像下载后压成 data URI 存进玩家档案，
 * 随卡库下发电视（电视局域网无法访问 B站 CDN，故必须用 base64 内嵌）。
 * 所有方法都是同步阻塞，调用方必须在子线程执行。
 */
public final class BiliSync {
    public static final class Card {
        public String uid = "";
        public String name = "";
        public String face = "";
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), "UTF-8");
    }

    /** 拉取 B站用户卡片（昵称 + 头像URL）。子线程调用。 */
    public static Card fetch(String uid) throws Exception {
        uid = uid == null ? "" : uid.trim();
        if (!uid.matches("\\d+")) throw new Exception("UID 只能是数字");
        HttpURLConnection conn = (HttpURLConnection) new URL(
                "https://api.bilibili.com/x/web-interface/card?mid=" + uid).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
        conn.setRequestProperty("Referer", "https://www.bilibili.com/");
        try {
            if (conn.getResponseCode() != 200) throw new Exception("网络错误 " + conn.getResponseCode());
            JSONObject o = new JSONObject(readAll(conn.getInputStream()));
            if (o.optInt("code") != 0) throw new Exception(o.optString("message", "接口错误"));
            JSONObject card = o.getJSONObject("data").getJSONObject("card");
            Card c = new Card();
            c.uid = card.optString("mid", uid);
            c.name = card.optString("name", "");
            c.face = card.optString("face", "");
            if (c.name.isEmpty()) throw new Exception("未取到昵称");
            return c;
        } finally {
            conn.disconnect();
        }
    }

    /** 下载头像 URL，居中裁成正方形小图（不预裁圆），返回 data:image/jpeg;base64,... 。
     *  注意：以前在这里裁圆后存 JPEG，圆外透明像素会被 JPEG 填成黑色，导致两端显示黑角。
     *  现在存方形原图，圆形化交给显示端 decodeAvatar / 电视端 avatarBitmap 处理，圆外透明。 */
    public static String faceToDataUri(String url, int px) throws Exception {
        if (url == null || url.isEmpty()) throw new Exception("头像地址为空");
        if (url.startsWith("//")) url = "https:" + url;
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
        conn.setRequestProperty("Referer", "https://www.bilibili.com/");
        try {
            if (conn.getResponseCode() != 200) throw new Exception("头像下载失败");
            byte[] bytes = readBytes(conn.getInputStream());
            Bitmap src = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (src == null) throw new Exception("头像解码失败");
            Bitmap square = squareCrop(src, px);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            square.compress(Bitmap.CompressFormat.JPEG, 82, bos);
            src.recycle();
            if (square != src) square.recycle();
            return "data:image/jpeg;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
        } finally {
            conn.disconnect();
        }
    }

    /** 居中裁成正方形并缩放到 px×px（方形 JPEG，不含透明区，避免黑角）。 */
    private static Bitmap squareCrop(Bitmap src, int px) {
        int side = Math.min(src.getWidth(), src.getHeight());
        int x = (src.getWidth() - side) / 2;
        int y = (src.getHeight() - side) / 2;
        Bitmap cropped = Bitmap.createBitmap(src, x, y, side, side);
        Bitmap out = Bitmap.createScaledBitmap(cropped, px, px, true);
        if (out != cropped) cropped.recycle();
        return out;
    }

    private static byte[] readBytes(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    /** 居中裁成透明正圆（圆外像素 alpha=0，露出底色球，不再有黑角）。
     *  既用于新存的方形头像，也用于兼容旧数据（旧圆图 JPEG 的黑角会被裁掉）。 */
    private static Bitmap round(Bitmap src, int px) {
        Bitmap out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        out.eraseColor(0x00000000); // 显式清空为全透明
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        BitmapShader shader = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        p.setShader(shader);
        float scale = Math.max(px / (float) src.getWidth(), px / (float) src.getHeight());
        Matrix m = new Matrix();
        m.setScale(scale, scale);
        m.postTranslate((px - src.getWidth() * scale) / 2f, (px - src.getHeight() * scale) / 2f);
        shader.setLocalMatrix(m);
        // 半径略缩 0.5px，避免抗锯齿边缘残留旧图的黑色像素
        c.drawCircle(px / 2f, px / 2f, px / 2f - 0.5f, p);
        return out;
    }

    /** 把 data URI 头像解成透明正圆 Bitmap（手机端网格/详情用）。失败返回 null。 */
    public static Bitmap decodeAvatar(String avatar) {
        if (avatar == null || !avatar.startsWith("data:image")) return null;
        try {
            int comma = avatar.indexOf(',');
            if (comma < 0) return null;
            byte[] bytes = Base64.decode(avatar.substring(comma + 1), Base64.DEFAULT);
            Bitmap src = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (src == null) return null;
            int px = Math.min(src.getWidth(), src.getHeight());
            Bitmap circle = round(src, px);
            src.recycle();
            return circle;
        } catch (Exception e) {
            return null;
        }
    }
}

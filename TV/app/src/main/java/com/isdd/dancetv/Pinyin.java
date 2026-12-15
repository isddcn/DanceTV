package com.isdd.dancetv;

import java.io.UnsupportedEncodingException;

/**
 * 轻量拼音首字母工具：GB2312 一级汉字（3755 个）本身按拼音排序，
 * 用每个字母段的起始汉字作边界，二分查找即可得到首字母，无需第三方库。
 * 非中文字符原样大写返回（英文歌名、数字按键直接用首字符）。
 */
final class Pinyin {
    // 每个拼音首字母段在 GB2312 中的第一个汉字（缺 i/u/v，与拼音规则一致）
    private static final char[] BOUNDARY =
            "啊八擦搭蛾发噶哈击喀垃妈拿哦啪期然撒塌挖昔压匝".toCharArray();
    // 注意：拼音没有 I / U / V 声母，边界字共 23 个，字母表必须一一对应
    private static final char[] LETTER =
            "ABCDEFGHJKLMNOPQRSTWXYZ".toCharArray();
    private static final int[] CODES = new int[BOUNDARY.length];
    // 曲库里少量繁体/日文汉字不在 GB2312 一级字库，先折算成简体再取首字母。
    private static final char[] TRAD_FROM = "園恵淨見賛達長隊麗".toCharArray();
    private static final char[] TRAD_TO   = "园惠净见赞达长队丽".toCharArray();

    static {
        for (int i = 0; i < BOUNDARY.length; i++) {
            CODES[i] = areaCode(BOUNDARY[i]);
        }
    }

    /** 返回汉字/字符的拼音首字母（大写）；无法识别返回 0。 */
    static char initial(char c) {
        if (c >= 'a' && c <= 'z') return (char) (c - 32);
        if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) return c;
        for (int i = 0; i < TRAD_FROM.length; i++) {
            if (c == TRAD_FROM[i]) { c = TRAD_TO[i]; break; }
        }
        int code = areaCode(c);
        if (code < CODES[0]) return 0;
        int lo = 0, hi = CODES.length - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (CODES[mid] <= code) { ans = mid; lo = mid + 1; }
            else hi = mid - 1;
        }
        return ans < 0 ? 0 : LETTER[ans];
    }

    /** 取首字母串：英文每词取首字母，中文每字取拼音首字母，数字保留。 */
    static String initials(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder();
        boolean wordStart = true;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == '_' || c == '-' || c == '\''
                    || c == '(' || c == ')' || c == '/' || c == '&') {
                wordStart = true;
                continue;
            }
            if (c >= 'A' && c <= 'Z') {
                if (wordStart) out.append(c);
                wordStart = false;
            } else if (c >= 'a' && c <= 'z') {
                if (wordStart) out.append((char) (c - 32));
                wordStart = false;
            } else if (c >= '0' && c <= '9') {
                out.append(c);
                wordStart = false;
            } else {
                char init = initial(c); // 汉字 → 拼音首字母
                if (init >= 'A' && init <= 'Z') out.append(init);
                wordStart = false;
            }
        }
        return out.toString();
    }

    private static int areaCode(char c) {
        try {
            byte[] b = String.valueOf(c).getBytes("GB2312");
            if (b.length < 2) return -1;
            return ((b[0] & 0xFF) - 0xA0) * 100 + ((b[1] & 0xFF) - 0xA0);
        } catch (UnsupportedEncodingException e) {
            return -1;
        }
    }
}

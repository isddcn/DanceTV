package com.isdd.dancetv;

import java.util.Arrays;

/**
 * 轻量 QR 码生成器（自包含，无第三方依赖）。
 * 仅支持 byte 模式 + LOW 纠错级别，足够编码一个局域网 URL。
 * 移植自 Nayuki QR Code generator 核心算法（MIT）。
 */
public final class QrEncoder {
    // 每个版本：LOW 级别的每块纠错码字数 / 纠错块数（索引=版本号，0 占位）
    private static final int[] ECC_PER_BLOCK = {
            -1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18,
            20, 24, 26, 30, 22, 24, 28, 30, 28, 28,
            28, 28, 30, 30, 26, 28, 30, 30, 30, 30,
            30, 30, 30, 30, 30, 30, 30, 30, 30, 30};
    private static final int[] NUM_BLOCKS = {
            -1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4,
            4, 4, 4, 4, 6, 6, 6, 6, 7, 8,
            8, 9, 9, 10, 12, 12, 12, 13, 14, 15,
            16, 17, 18, 19, 19, 20, 21, 22, 24, 25};

    private final int version;
    private final int size;
    private final boolean[][] modules;
    private final boolean[][] function;

    private QrEncoder(int ver) {
        this.version = ver;
        this.size = ver * 4 + 17;
        this.modules = new boolean[size][size];
        this.function = new boolean[size][size];
    }

    public int size() { return size; }
    public boolean get(int x, int y) { return modules[y][x]; }

    public static QrEncoder encode(String text) {
        byte[] bytes;
        try { bytes = text.getBytes("UTF-8"); }
        catch (Exception ex) { bytes = text.getBytes(); }
        int ver = 1;
        for (; ver <= 40; ver++) {
            int cap = (getNumRawDataModules(ver) / 8) - ECC_PER_BLOCK[ver] * NUM_BLOCKS[ver];
            int countBits = ver <= 9 ? 8 : 16;
            if (4 + countBits + bytes.length * 8 <= cap * 8) break;
        }
        if (ver > 40) throw new IllegalArgumentException("内容太长");
        QrEncoder qr = new QrEncoder(ver);
        int[] data = qr.makeCodewords(bytes);
        int[] all = qr.addEccAndInterleave(data);
        qr.drawFunctionPatterns();
        qr.drawCodewords(all);
        // 选最优掩码
        int bestMask = 0, bestPenalty = Integer.MAX_VALUE;
        for (int m = 0; m < 8; m++) {
            qr.applyMask(m);
            qr.drawFormatBits(m);
            int p = qr.penaltyScore();
            if (p < bestPenalty) { bestPenalty = p; bestMask = m; }
            qr.applyMask(m); // 撤销
        }
        qr.applyMask(bestMask);
        qr.drawFormatBits(bestMask);
        return qr;
    }

    private int[] makeCodewords(byte[] bytes) {
        int cap = (getNumRawDataModules(version) / 8) - ECC_PER_BLOCK[version] * NUM_BLOCKS[version];
        boolean[] bits = new boolean[cap * 8];
        int[] pos = {0};
        appendBits(bits, pos, 0x4, 4);            // byte mode
        appendBits(bits, pos, bytes.length, version <= 9 ? 8 : 16);
        for (byte b : bytes) appendBits(bits, pos, b & 0xFF, 8);
        appendBits(bits, pos, 0, Math.min(4, cap * 8 - pos[0]));
        while (pos[0] % 8 != 0) appendBits(bits, pos, 0, 1);
        int[] cc = new int[cap];
        for (int i = 0; i < cap; i++) {
            int v = 0;
            for (int j = 0; j < 8; j++) v = (v << 1) | (bits[i * 8 + j] ? 1 : 0);
            cc[i] = v;
        }
        for (int i = 0; pos[0] < cap * 8; i++) appendBits(bits, pos, i % 2 == 0 ? 0xEC : 0x11, 8);
        // 重新打包（pad 之后）
        for (int i = 0; i < cap; i++) {
            int v = 0;
            for (int j = 0; j < 8; j++) v = (v << 1) | (bits[i * 8 + j] ? 1 : 0);
            cc[i] = v;
        }
        return cc;
    }

    private static void appendBits(boolean[] bits, int[] pos, int val, int len) {
        for (int i = len - 1; i >= 0; i--) {
            bits[pos[0]++] = ((val >>> i) & 1) != 0;
        }
    }

    // 逐字移植自 Nayuki QR Code generator（MIT）的 addEccAndInterleave。
    // 之前自写的分块/交织在单块等长时会丢掉 ECC 首字节，导致手机严格解码器扫不出来。
    private int[] addEccAndInterleave(int[] data) {
        int numBlocks = NUM_BLOCKS[version];
        int eccLen = ECC_PER_BLOCK[version];
        int rawCodewords = getNumRawDataModules(version) / 8;
        int numShortBlocks = numBlocks - rawCodewords % numBlocks;
        int shortBlockLen = rawCodewords / numBlocks;
        int[][] blocks = new int[numBlocks][];
        int[] rsDiv = rsDivisor(eccLen);
        for (int i = 0, k = 0; i < numBlocks; i++) {
            int datLen = shortBlockLen - eccLen + (i < numShortBlocks ? 0 : 1);
            int[] dat = Arrays.copyOfRange(data, k, k + datLen);
            k += dat.length;
            int[] block = Arrays.copyOf(dat, shortBlockLen + 1);   // 短块末尾留 1 字节 padding 占位
            int[] ecc = rsRemainder(dat, rsDiv);
            System.arraycopy(ecc, 0, block, block.length - eccLen, ecc.length);
            blocks[i] = block;
        }
        int[] result = new int[rawCodewords];
        for (int i = 0, k = 0; i < blocks[0].length; i++) {
            for (int j = 0; j < blocks.length; j++) {
                // 跳过短块末尾的 padding 占位字节
                if (i != shortBlockLen - eccLen || j >= numShortBlocks) {
                    result[k] = blocks[j][i];
                    k++;
                }
            }
        }
        return result;
    }

    private static int[] rsDivisor(int degree) {
        int[] result = new int[degree];
        result[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = 0; j < result.length; j++) {
                result[j] = gfMul(result[j], root);
                if (j + 1 < result.length) result[j] ^= result[j + 1];
            }
            root = gfMul(root, 0x02);
        }
        return result;
    }

    private static int[] rsRemainder(int[] data, int[] divisor) {
        int[] result = new int[divisor.length];
        for (int b : data) {
            int factor = b ^ result[0];
            System.arraycopy(result, 1, result, 0, result.length - 1);
            result[result.length - 1] = 0;
            for (int i = 0; i < result.length; i++) result[i] ^= gfMul(divisor[i], factor);
        }
        return result;
    }

    private static int gfMul(int x, int y) {
        int z = 0;
        for (int i = 7; i >= 0; i--) {
            z = (z << 1) ^ ((z >>> 7) * 0x11D);
            z ^= ((y >>> i) & 1) * x;
        }
        return z;
    }

    private void setFunction(int x, int y, boolean v) {
        // 定位图案在角落会向外扩 4 格，越界的格子直接丢弃（标准做法）
        if (x < 0 || x >= size || y < 0 || y >= size) return;
        modules[y][x] = v;
        function[y][x] = true;
    }

    private void drawFunctionPatterns() {
        for (int i = 0; i < size; i++) {
            setFunction(6, i, i % 2 == 0);
            setFunction(i, 6, i % 2 == 0);
        }
        drawFinder(3, 3);
        drawFinder(size - 4, 3);
        drawFinder(3, size - 4);
        int[] align = alignmentPositions();
        for (int i = 0; i < align.length; i++) {
            for (int j = 0; j < align.length; j++) {
                boolean corner = (i == 0 && j == 0) || (i == 0 && j == align.length - 1)
                        || (i == align.length - 1 && j == 0);
                if (!corner) drawAlignment(align[i], align[j]);
            }
        }
        drawFormatBits(0);
        if (version >= 7) drawVersionBits();
    }

    private int[] alignmentPositions() {
        if (version == 1) return new int[0];  // 版本1没有对齐图案
        int num = version / 7 + 2;
        int step = version == 32 ? 26 : (version * 4 + num * 2 + 1) / (num * 2 - 2);
        int[] result = new int[num];
        result[0] = 6;
        for (int i = num - 1, pos = size - 7; i >= 1; i--, pos -= step) result[i] = pos;
        return result;
    }

    private void drawFinder(int x, int y) {
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                setFunction(x + dx, y + dy, dist != 2 && dist != 4);
            }
        }
    }

    private void drawAlignment(int x, int y) {
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                setFunction(x + dx, y + dy, Math.max(Math.abs(dx), Math.abs(dy)) != 1);
            }
        }
    }

    private void drawFormatBits(int mask) {
        int data = 1 << 3 | mask; // LOW 的 formatBits = 1
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;
        for (int i = 0; i <= 5; i++) setFunction(8, i, getBit(bits, i));
        setFunction(8, 7, getBit(bits, 6));
        setFunction(8, 8, getBit(bits, 7));
        setFunction(7, 8, getBit(bits, 8));
        for (int i = 9; i < 15; i++) setFunction(14 - i, 8, getBit(bits, i));
        for (int i = 0; i < 8; i++) setFunction(size - 1 - i, 8, getBit(bits, i));
        for (int i = 8; i < 15; i++) setFunction(8, size - 15 + i, getBit(bits, i));
        setFunction(8, size - 8, true);
    }

    private void drawVersionBits() {
        int rem = version;
        for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >>> 11) * 0x1F25);
        int bits = version << 12 | rem;
        for (int i = 0; i < 18; i++) {
            boolean v = getBit(bits, i);
            setFunction(size - 11 + i % 3, i / 3, v);
            setFunction(i / 3, size - 11 + i % 3, v);
        }
    }

    private static boolean getBit(int x, int i) { return ((x >>> i) & 1) != 0; }

    private void drawCodewords(int[] data) {
        int i = 0;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++) {
                for (int j = 0; j < 2; j++) {
                    int x = right - j;
                    boolean upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!function[y][x] && i < data.length * 8) {
                        modules[y][x] = getBit(data[i >>> 3], 7 - (i & 7));
                        i++;
                    }
                }
            }
        }
    }

    private void applyMask(int mask) {
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (function[y][x]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = (x + y) % 2 == 0; break;
                    case 1: invert = y % 2 == 0; break;
                    case 2: invert = x % 3 == 0; break;
                    case 3: invert = (x + y) % 3 == 0; break;
                    case 4: invert = (x / 3 + y / 2) % 2 == 0; break;
                    case 5: invert = x * y % 2 + x * y % 3 == 0; break;
                    case 6: invert = (x * y % 2 + x * y % 3) % 2 == 0; break;
                    default: invert = ((x + y) % 2 + x * y % 3) % 2 == 0; break;
                }
                if (invert) modules[y][x] = !modules[y][x];
            }
        }
    }

    private int penaltyScore() {
        int result = 0;
        int n = size;
        // 规则1：连续同色
        for (int y = 0; y < n; y++) {
            boolean runColor = false; int runLen = 0;
            for (int x = 0; x < n; x++) {
                if (modules[y][x] == runColor) {
                    runLen++;
                    if (runLen == 5) result += 3;
                    else if (runLen > 5) result++;
                } else { runColor = modules[y][x]; runLen = 1; }
            }
        }
        for (int x = 0; x < n; x++) {
            boolean runColor = false; int runLen = 0;
            for (int y = 0; y < n; y++) {
                if (modules[y][x] == runColor) {
                    runLen++;
                    if (runLen == 5) result += 3;
                    else if (runLen > 5) result++;
                } else { runColor = modules[y][x]; runLen = 1; }
            }
        }
        // 规则2：2x2 同色块
        for (int y = 0; y < n - 1; y++) {
            for (int x = 0; x < n - 1; x++) {
                boolean c = modules[y][x];
                if (c == modules[y][x + 1] && c == modules[y + 1][x] && c == modules[y + 1][x + 1]) result += 3;
            }
        }
        // 规则3：finder-like 图案
        for (int y = 0; y < n; y++) {
            int bits = 0;
            for (int x = 0; x < n; x++) {
                bits = (bits << 1) | (modules[y][x] ? 1 : 0);
                if (x >= 10 && (bits == 0x5D0 || bits == 0x05D)) result += 40;
            }
        }
        for (int x = 0; x < n; x++) {
            int bits = 0;
            for (int y = 0; y < n; y++) {
                bits = (bits << 1) | (modules[y][x] ? 1 : 0);
                if (y >= 10 && (bits == 0x5D0 || bits == 0x05D)) result += 40;
            }
        }
        // 规则4：黑白比例
        int dark = 0;
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) if (modules[y][x]) dark++;
        int total = n * n;
        int k = (Math.abs(dark * 20 - total * 10) + total - 1) / total - 1;
        result += k * 10;
        return result;
    }

    private static int getNumRawDataModules(int ver) {
        int result = (16 * ver + 128) * ver + 64;
        if (ver >= 2) {
            int numAlign = ver / 7 + 2;
            result -= (25 * numAlign - 10) * numAlign - 55;
            if (ver >= 7) result -= 36;
        }
        return result;
    }
}

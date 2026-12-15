package com.isdd.dancetv;

import android.media.MediaDataSource;

import java.io.IOException;

/** Wraps UbiArt RAKI/PCM intro audio as an in-memory WAV stream. */
final class IntroAudio {
    private IntroAudio() {}

    static MediaDataSource wav(byte[] raki) throws IOException {
        int data = find(raki, "data");
        if (data < 0) throw new IOException("RAKI data chunk not found");
        int size = le32(raki, data + 8);
        if (size <= 0 || data + 28 + size > raki.length) throw new IOException("Invalid RAKI data size");
        int format = le16(raki, data + 12);
        int channels = le16(raki, data + 14);
        int sampleRate = le32(raki, data + 16);
        int bits = le16(raki, data + 26);
        if (format != 1 || sampleRate <= 0 || channels <= 0 || bits != 16) {
            throw new IOException("Unsupported RAKI PCM");
        }
        int byteRate = sampleRate * channels * 2;
        byte[] wav = new byte[44 + size];
        copy("RIFF".getBytes("US-ASCII"), wav, 0);
        le32(wav, 4, 36 + size);
        copy("WAVE".getBytes("US-ASCII"), wav, 8);
        copy("fmt ".getBytes("US-ASCII"), wav, 12);
        le32(wav, 16, 16);
        le16(wav, 20, 1);
        le16(wav, 22, channels);
        le32(wav, 24, sampleRate);
        le32(wav, 28, byteRate);
        le16(wav, 32, channels * 2);
        le16(wav, 34, 16);
        copy("data".getBytes("US-ASCII"), wav, 36);
        le32(wav, 40, size);
        System.arraycopy(raki, data + 28, wav, 44, size);
        return new ByteArraySource(wav);
    }

    private static final class ByteArraySource extends MediaDataSource {
        private final byte[] data;
        private int pos;
        ByteArraySource(byte[] data) { this.data = data; }
        public synchronized int readAt(long position, byte[] buffer, int offset, int size) throws IOException {
            if (position < 0) throw new IOException("Invalid offset");
            if (position >= data.length) return -1;
            int n = (int) Math.min(size, data.length - position);
            System.arraycopy(data, (int) position, buffer, offset, n);
            return n;
        }
        public long getSize() { return data.length; }
        public void close() {}
    }

    private static int find(byte[] b, String text) {
        byte[] t = text.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i <= b.length - t.length; i++) {
            for (int j = 0; j < t.length; j++) if (b[i + j] != t[j]) continue outer;
            return i;
        }
        return -1;
    }

    private static void le16(byte[] b, int p, int v) {
        b[p] = (byte) v; b[p + 1] = (byte) (v >>> 8);
    }

    private static void le32(byte[] b, int p, int v) {
        b[p] = (byte) v; b[p + 1] = (byte) (v >>> 8);
        b[p + 2] = (byte) (v >>> 16); b[p + 3] = (byte) (v >>> 24);
    }

    private static int le16(byte[] b, int p) {
        return (b[p] & 255) | ((b[p + 1] & 255) << 8);
    }

    private static int le32(byte[] b, int p) {
        return (b[p] & 255) | ((b[p + 1] & 255) << 8)
                | ((b[p + 2] & 255) << 16) | ((b[p + 3] & 255) << 24);
    }

    private static void copy(byte[] src, byte[] dst, int p) {
        System.arraycopy(src, 0, dst, p, src.length);
    }
}

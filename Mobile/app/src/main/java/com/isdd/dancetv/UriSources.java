package com.isdd.dancetv;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.MediaDataSource;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.EOFException;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/** Random access over a SAF document. Nothing is copied into device storage. */
final class UriSources {
    private UriSources() {}

    private static final class Descriptor {
        final AssetFileDescriptor afd;
        final ParcelFileDescriptor pfd;
        final long start, length;
        Descriptor(AssetFileDescriptor afd, long start, long length) {
            this.afd = afd;
            this.pfd = afd.getParcelFileDescriptor();
            this.start = start;
            this.length = length;
        }
        FileInputStream stream() { return new FileInputStream(pfd.getFileDescriptor()); }
    }

    private static Descriptor open(Context ctx, Uri uri) throws IOException {
        ContentResolver resolver = ctx.getContentResolver();
        AssetFileDescriptor afd = resolver.openAssetFileDescriptor(uri, "r");
        if (afd == null) throw new IOException("Cannot open document");
        long start = afd.getStartOffset();
        long length = afd.getLength();
        if (length == AssetFileDescriptor.UNKNOWN_LENGTH) {
            length = afd.getParcelFileDescriptor().getStatSize() - start;
        }
        if (length <= 0) {
            afd.close();
            throw new IOException("This source does not support random access; use a local file or SMB share");
        }
        return new Descriptor(afd, start, length);
    }

    static final class Reader implements Ipk.RandomReader {
        private final Descriptor d;
        private final FileInputStream in;
        private final FileChannel channel;
        private long pos;

        Reader(Context ctx, Uri uri) throws IOException {
            d = open(ctx, uri);
            in = d.stream();
            channel = in.getChannel();
        }

        public void seek(long p) { pos = p; }
        public long getFilePointer() { return pos; }
        public long length() { return d.length; }

        public int read(byte[] b, int off, int n) throws IOException {
            if (n == 0) return 0;
            if (pos >= d.length) return -1;
            int want = (int) Math.min((long) n, d.length - pos);
            int got = channel.read(ByteBuffer.wrap(b, off, want), d.start + pos);
            if (got < 0) return -1;
            pos += got;
            return got;
        }

        public void readFully(byte[] b) throws IOException {
            int off = 0;
            while (off < b.length) {
                int n = read(b, off, b.length - off);
                if (n < 0) throw new EOFException("Unexpected end of document");
                off += n;
            }
        }

        public int readInt() throws IOException {
            byte[] t = new byte[4];
            readFully(t);
            return ((t[0] & 255) << 24) | ((t[1] & 255) << 16) | ((t[2] & 255) << 8) | (t[3] & 255);
        }

        public long readLong() throws IOException {
            byte[] t = new byte[8];
            readFully(t);
            long v = 0;
            for (byte b : t) v = (v << 8) | (b & 255L);
            return v;
        }

        public void close() throws IOException {
            try { channel.close(); } catch (Exception ignored) {}
            try { in.close(); } catch (Exception ignored) {}
            d.afd.close();
        }
    }

    /** A seekable media view of one uncompressed IPK entry, read straight from the document. */
    static final class Media extends MediaDataSource {
        private final Descriptor d;
        private final FileInputStream in;
        private final FileChannel channel;
        private final long base, size;

        Media(Context ctx, Uri uri) throws IOException {
            d = open(ctx, uri);
            in = d.stream();
            channel = in.getChannel();
            base = 0;
            size = d.length;
        }

        Media(Context ctx, Uri uri, Ipk.Entry entry) throws IOException {
            if (entry.compressed) throw new IOException("Compressed media is not streamable");
            d = open(ctx, uri);
            in = d.stream();
            channel = in.getChannel();
            base = entry.offset;
            size = entry.stored;
        }

        @Override public synchronized int readAt(long position, byte[] buffer, int offset, int requested) throws IOException {
            if (position < 0) throw new IOException("Invalid media offset");
            if (position >= size) return -1;
            int length = (int) Math.min((long) requested, size - position);
            if (length == 0) return 0;
            int got = channel.read(ByteBuffer.wrap(buffer, offset, length), d.start + base + position);
            return got < 0 ? -1 : got;
        }

        @Override public long getSize() { return size; }

        @Override public synchronized void close() throws IOException {
            try { channel.close(); } catch (Exception ignored) {}
            try { in.close(); } catch (Exception ignored) {}
            d.afd.close();
        }
    }
}

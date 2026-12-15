package com.isdd.dancetv;

import android.media.MediaDataSource;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/**
 * MediaDataSource over a plain local file (or one uncompressed entry inside an IPK).
 * Brand-independent: uses only java.io, no SAF / DocumentsUI required.
 */
final class FileMediaSource extends MediaDataSource {
    private final RandomAccessFile raf;
    private final FileChannel channel;
    private final long base, size;

    /** Whole file. */
    FileMediaSource(File file) throws IOException {
        raf = new RandomAccessFile(file, "r");
        channel = raf.getChannel();
        base = 0;
        size = raf.length();
    }

    /** One uncompressed IPK entry window. */
    FileMediaSource(File file, Ipk.Entry entry) throws IOException {
        if (entry.compressed) throw new IOException("Compressed media is not streamable");
        raf = new RandomAccessFile(file, "r");
        channel = raf.getChannel();
        base = entry.offset;
        size = entry.stored;
        long total = raf.length();
        if (base < 0 || size < 0 || base > total || size > total - base)
            throw new IOException("Invalid media entry range");
    }

    @Override
    public synchronized int readAt(long position, byte[] buffer, int offset, int requested) throws IOException {
        if (position < 0) throw new IOException("Invalid media offset");
        if (position >= size) return -1;
        int length = (int) Math.min((long) requested, size - position);
        if (length == 0) return 0;
        int got = channel.read(ByteBuffer.wrap(buffer, offset, length), base + position);
        return got < 0 ? -1 : got;
    }

    @Override
    public long getSize() { return size; }

    @Override
    public synchronized void close() throws IOException {
        try { channel.close(); } catch (Exception ignored) {}
        raf.close();
    }
}

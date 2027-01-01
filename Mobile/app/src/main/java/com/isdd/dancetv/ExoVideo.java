package com.isdd.dancetv;

import android.media.MediaDataSource;
import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;

import java.io.IOException;

/**
 * ExoPlayer DataSource adapter around the app's seekable MediaDataSource.
 *
 * The underlying MediaDataSource stays open for the whole playback and is
 * released by MainActivity, because ExoPlayer opens/closes this adapter many
 * times (format sniffing, seeking). Closing the SMB/SAF handle on every
 * close() would make subsequent reads fail.
 */
final class ExoVideo {
    private ExoVideo() {}

    static final class Adapter extends BaseDataSource {
        private final MediaDataSource source;
        private final Uri uri;
        private long position;

        Adapter(MediaDataSource source) {
            super(false);
            this.source = source;
            this.uri = Uri.parse("dancetv://video");
        }

        @Override public long open(DataSpec spec) throws IOException {
            transferStarted(spec);
            position = spec.position;
            long size = source.getSize();
            long available = size - position;
            if (available < 0) available = 0;
            return spec.length == C.LENGTH_UNSET
                    ? available : Math.min(spec.length, available);
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            int n = source.readAt(position, buffer, offset, length);
            if (n > 0) {
                position += n;
                bytesTransferred(n);
            }
            return n;
        }

        @Override public void close() {
            // Do NOT close the underlying MediaDataSource here: ExoPlayer
            // reopens the adapter repeatedly, and the SMB/SAF handle must
            // survive until MainActivity.stopPlayback() releases it.
            transferEnded();
        }

        @Override public Uri getUri() { return uri; }
    }
}

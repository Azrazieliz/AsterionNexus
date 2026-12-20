package com.asterion.nexus;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.Files;
import java.util.function.LongConsumer;

/** Owns the encoder and muxer for a single verified silent E04 export.
 * Call on the private staging thread. Neither source nor output authority
 * comes from this transport. */
final class NexusE04RetainedAvc {
    private static final long EOS_IDLE_MS = 30_000;

    private NexusE04RetainedAvc() {}

    static long trailerReserve(long frameCount) {
        // Lists, offsets and timing runs can each have an entry per picture.
        return Math.addExact(64L << 10, Math.multiplyExact(frameCount, 48));
    }

    static void encode(NexusE04RetainedPictures source, File target, long maximumBytes, int bitRate,
                       Integer matte, LongConsumer room, Runnable check) throws IOException {
        long trailer = trailerReserve(source.frameCount);
        require(maximumBytes > trailer && bitRate > 0, "Insufficient admitted E04 MP4 output capacity");
        check.run();
        room.accept(trailer);
        require(target.isAbsolute() && target.equals(target.getCanonicalFile()),
                "The E04 export needs a fresh private staging file");
        // O_EXCL opens a new inode without ever truncating a prior output.
        StageFile stage = new StageFile(target);
        try {
            try (StageFile stream = stage;
                 Encoder avc = new Encoder();
                 Mux mux = new Mux(new MediaMuxer(stream.fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4))) {
                MediaFormat input = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,
                        source.width, source.height);
                input.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                input.setInteger(MediaFormat.KEY_BIT_RATE, bitRate);
                // The encoder uses this only for allocation/rate control.
                // All picture times still enter via eglPresentationTimeANDROID.
                input.setInteger(MediaFormat.KEY_FRAME_RATE, source.fps);
                input.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
                input.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
                avc.codec.configure(input, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);

                try (NexusE04RetainedSurface pixels = NexusE04RetainedSurface.open(source, avc.codec, matte, check)) {
                    avc.start();
                    Drain drain = new Drain(avc.codec, mux.platform, source, maximumBytes - trailer,
                            trailer, room, check);
                    // Drain before every surface submission so queued encoder
                    // output does not back up the recordable surface.
                    while (true) {
                        while (drain.step(0)) require(!drain.ended, "AVC ended before all E04 pictures");
                        if (!pixels.queueNext()) break;
                    }
                    pixels.end();
                    long deadline = SystemClock.elapsedRealtime() + EOS_IDLE_MS;
                    while (!drain.ended) {
                        check.run();
                        if (drain.step(10_000)) deadline = SystemClock.elapsedRealtime() + EOS_IDLE_MS;
                        else require(SystemClock.elapsedRealtime() < deadline,
                                "The phone's encoder stopped responding while finishing E04");
                    }
                    require(drain.track != null, "The encoder returned no E04 video track");
                    check.run();
                    room.accept(trailer);
                    drain.track.finish();
                    mux.platform.stop();
                }
                check.run();
                stream.sync();
            }
            require(target.length() > 0 && target.length() <= maximumBytes, "E04 output exceeds its admitted extent");
            NexusE04RetainedCodec.verifyVideo(target, source, check);
            check.run();
        } catch (IOException | RuntimeException | Error failure) {
            try { Files.deleteIfExists(target.toPath()); }
            catch (IOException | RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static final class Drain {
        private final MediaCodec encoder;
        private final MediaMuxer mux;
        private final NexusE04RetainedPictures source;
        private final long maximumPayload, trailer;
        private final LongConsumer room;
        private final Runnable check;
        private final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        private NexusE04RetainedCodec.VideoTrack track;
        private long payload;
        private boolean ended;

        Drain(MediaCodec encoder, MediaMuxer mux, NexusE04RetainedPictures source, long maximumPayload,
              long trailer, LongConsumer room, Runnable check) {
            this.encoder = encoder;
            this.mux = mux;
            this.source = source;
            this.maximumPayload = maximumPayload;
            this.trailer = trailer;
            this.room = room;
            this.check = check;
        }

        @SuppressWarnings("deprecation")
        boolean step(long waitUs) throws IOException {
            check.run();
            int buffer = encoder.dequeueOutputBuffer(info, waitUs);
            if (buffer == MediaCodec.INFO_TRY_AGAIN_LATER) return false;
            if (buffer == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED) return true;
            if (buffer == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                require(track == null, "AVC changed the format after beginning E04");
                MediaFormat format = encoder.getOutputFormat();
                require(MediaFormat.MIMETYPE_VIDEO_AVC.equals(format.getString(MediaFormat.KEY_MIME))
                        && format.getInteger(MediaFormat.KEY_WIDTH) == source.width
                        && format.getInteger(MediaFormat.KEY_HEIGHT) == source.height,
                        "AVC changed the exact E04 canvas");
                int ordinal = mux.addTrack(format);
                mux.start();
                track = new NexusE04RetainedCodec.VideoTrack(mux, ordinal, source);
                return true;
            }
            require(buffer >= 0, "The AVC encoder returned an unsupported output event");
            try {
                require(info.size >= 0 && info.offset >= 0, "Invalid AVC output extent");
                boolean configuration = (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                ended = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                if (info.size > 0 && !configuration) {
                    require(info.size <= maximumPayload - payload, "E04 video exceeds the admitted output bytes");
                    room.accept(trailer + info.size);
                    payload += info.size;
                }
                if (track != null) track.write(info.size > 0 && !configuration
                        ? encoder.getOutputBuffer(buffer) : null, info);
                else require(!ended && (configuration || info.size == 0),
                        "AVC returned an E04 picture without a declared format");
            } finally { encoder.releaseOutputBuffer(buffer, false); }
            return ended || info.size > 0;
        }
    }

    private static final class StageFile implements AutoCloseable {
        private final FileDescriptor fd;
        StageFile(File target) throws IOException {
            try {
                fd = Os.open(target.getPath(), OsConstants.O_RDWR | OsConstants.O_CREAT
                        | OsConstants.O_EXCL | OsConstants.O_NOFOLLOW | OsConstants.O_CLOEXEC, 0600);
            } catch (ErrnoException failure) {
                throw new IOException("The private E04 export stage could not be opened", failure);
            }
        }
        void sync() throws IOException {
            try { Os.fsync(fd); }
            catch (ErrnoException failure) { throw new IOException("Could not save the verified E04 stage", failure); }
        }
        @Override public void close() throws IOException {
            try { Os.close(fd); }
            catch (ErrnoException failure) { throw new IOException("Could not close the E04 output", failure); }
        }
    }

    private static final class Encoder implements AutoCloseable {
        private final MediaCodec codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        private boolean started;
        Encoder() throws IOException {}
        void start() { codec.start(); started = true; }
        @Override public void close() {
            try { if (started) codec.stop(); } finally { codec.release(); }
        }
    }

    private static final class Mux implements AutoCloseable {
        private final MediaMuxer platform;
        Mux(MediaMuxer platform) { this.platform = platform; }
        @Override public void close() { platform.release(); }
    }

    private static void require(boolean valid, String message) throws IOException {
        if (!valid) throw new IOException(message);
    }
}

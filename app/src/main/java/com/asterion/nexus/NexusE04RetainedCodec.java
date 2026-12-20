package com.asterion.nexus;

import android.media.MediaCodec;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Transports the exact pictures of an already retained animation through Android AVC.
 * The caller owns the codecs, muxer, custody and publication. */
final class NexusE04RetainedCodec {
    private NexusE04RetainedCodec() {}

    static final class VideoTrack {
        private final MediaMuxer muxer;
        private final int track;
        private final NexusE04RetainedPictures source;
        private long ordinal;
        private final MediaCodec.BufferInfo sample = new MediaCodec.BufferInfo();
        private boolean ended, failed, finished;

        VideoTrack(MediaMuxer muxer, int track, NexusE04RetainedPictures source) {
            if (track < 0) throw new IllegalArgumentException("Invalid AVC track");
            this.muxer = muxer;
            this.track = track;
            this.source = source;
        }

        /** Call before releasing each output buffer. This track requires
         * one complete AVC sample per authored picture, in authored order. */
        void write(ByteBuffer buffer, MediaCodec.BufferInfo info) throws IOException {
            require(!ended && !failed && !finished, "The E04 video track is already closed");
            try {
                require(info.offset >= 0 && info.size >= 0, "Invalid E04 encoder packet");
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    require((info.flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) == 0
                            && buffer != null && info.offset <= buffer.capacity() - info.size,
                            "AVC must return one complete E04 picture per packet");
                    long pts = source.at(ordinal);
                    int flags = info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME;
                    require(info.presentationTimeUs == pts
                            && (ordinal != 0 || flags != 0),
                            "AVC dropped, retimed or reordered an E04 picture");
                    ByteBuffer packet = buffer.duplicate();
                    packet.clear();
                    packet.limit(info.offset + info.size).position(info.offset);
                    sample.set(0, info.size, pts, flags);
                    muxer.writeSampleData(track, packet.slice(), sample);
                    ordinal++;
                }
                ended = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            } catch (IOException | RuntimeException error) {
                failed = true;
                throw error;
            }
        }

        /** The MP4 terminal marker distinguishes the authored last hold from
         * an extrapolated copy of the preceding frame period. */
        void finish() throws IOException {
            require(ended && !failed && !finished && ordinal == source.frameCount,
                    "The AVC output did not retain the complete E04 timeline");
            finished = true;
            sample.set(0, 0, source.durationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            muxer.writeSampleData(track, ByteBuffer.allocateDirect(0), sample);
        }
    }

    /** Reopen the result and verify exact sample inventory, frame clock and authored end. */
    static void verifyVideo(File mp4, NexusE04RetainedPictures source, Runnable check) throws IOException {
        verifyVideo(mp4, source, false, check);
    }

    static void verifyVideo(File mp4, NexusE04RetainedPictures source, boolean sound, Runnable check) throws IOException {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(mp4.getAbsolutePath());
            require(extractor.getTrackCount() == (sound ? 2 : 1),
                    "E04 output does not contain its exact requested tracks");
            int video = -1;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("video/")) continue;
                require(video < 0 && MediaFormat.MIMETYPE_VIDEO_AVC.equals(mime)
                        && format.getInteger(MediaFormat.KEY_WIDTH) == source.width
                        && format.getInteger(MediaFormat.KEY_HEIGHT) == source.height
                        && format.containsKey(MediaFormat.KEY_DURATION)
                        && onClock(format.getLong(MediaFormat.KEY_DURATION), source.durationUs),
                        "The encoded E04 picture size or authored end changed");
                if(sound)require(new MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format)!=null,
                        "This phone did not admit the encoded AVC format");
                video = i;
            }
            require(video >= 0, "The encoded E04 video track is missing");
            extractor.selectTrack(video);
            long last = -1;
            for(long ordinal=0; ordinal<source.frameCount; ordinal++) {
                check.run();
                long actual = extractor.getSampleTime();
                require(extractor.getSampleTrackIndex() == video && actual > last
                        && onClock(actual, source.at(ordinal)),
                        "The saved MP4 lost an E04 picture or changed its authored start");
                last = actual;
                extractor.advance();
            }
            require(extractor.getSampleTrackIndex() < 0, "The saved MP4 contains extra E04 pictures");
            source.verifyUnchanged();
        } finally {
            extractor.release();
        }
    }

    private static boolean onClock(long actual, long expected) {
        // Allow one 90 kHz tick and one microsecond of track-clock rounding.
        return actual >= 0 && expected >= 0 && Math.abs(actual - expected) <= 12;
    }

    private static void require(boolean valid, String message) throws IOException {
        if (!valid) throw new IOException(message);
    }
}

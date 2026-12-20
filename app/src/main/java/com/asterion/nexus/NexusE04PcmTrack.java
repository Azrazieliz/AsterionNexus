package com.asterion.nexus;

import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.LongConsumer;

/** Lossless QuickTime stereo transport for the exact native E04 mix.
 * Android's extractor recognizes sowt (little-endian signed PCM). No AAC
 * priming, guessed edit list, or synthesized silence enters the export. */
final class NexusE04PcmTrack {
    private static final long UINT = 0xffff_ffffL;
    private static final int FRAME_BYTES = 4;
    private static final int BUFFER_BYTES = 64 * 1024;
    private static final long MICROS = 1_000_000;
    private static final int MDAT = 0x6d646174;

    private NexusE04PcmTrack() {}

    static final class Mix {
        final long dataOffset, pcmFrames, authoredEndUs;
        final int rate;
        private final byte[] sha256;

        private Mix(long dataOffset, long pcmFrames, long authoredEndUs, int rate, byte[] sha256) {
            this.dataOffset = dataOffset;
            this.pcmFrames = pcmFrames;
            this.authoredEndUs = authoredEndUs;
            this.rate = rate;
            this.sha256 = sha256;
        }

        /** The parent moov owns the movie timescale and chooses an unused
         * track ID. Keep the authored presentation end in that clock, and
         * keep all exact native samples in the separate native PCM media clock. */
        byte[] track(long id, long movieTimescale) throws IOException {
            require(id > 0 && id <= UINT && movieTimescale > 0 && movieTimescale <= UINT,
                    "Invalid E04 movie timescale or audio track identifier");
            long movieTicks = BigInteger.valueOf(authoredEndUs).multiply(BigInteger.valueOf(movieTimescale))
                    .add(BigInteger.valueOf(MICROS / 2)).divide(BigInteger.valueOf(MICROS)).longValueExact();
            require(movieTicks > 0, "Movie clock cannot represent the authored E04 sound end");
            byte[] identity = words(0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000);
            byte[] tkhd = full("tkhd", 1, 7, data(out -> {
                out.writeLong(0); out.writeLong(0);
                out.writeInt((int) id); out.writeInt(0); out.writeLong(movieTicks);
                out.writeLong(0); out.writeShort(0); out.writeShort(0);
                out.writeShort(0x0100); out.writeShort(0);
                out.write(identity); out.writeLong(0);
            }));
            byte[] mdhd = full("mdhd", 1, 0, data(out -> {
                out.writeLong(0); out.writeLong(0);
                out.writeInt(rate); out.writeLong(pcmFrames);
                out.writeShort(0x55c4); out.writeShort(0); // und
            }));
            byte[] hdlr = full("hdlr", 0, 0, data(out -> {
                out.writeBytes("mhlrsoun"); out.write(new byte[12]);
                byte[] name = "Stereo PCM".getBytes(StandardCharsets.US_ASCII);
                out.writeByte(name.length); out.write(name);
            }));
            byte[] description = box("sowt", data(out -> {
                out.write(new byte[6]); out.writeShort(1); // local data reference
                out.writeShort(0); out.writeShort(0); out.writeInt(0);
                out.writeShort(2); out.writeShort(16);
                out.writeShort(0); out.writeShort(0);
                out.writeInt(rate << 16);
            }));
            byte[] stsd = full("stsd", 0, 0, words(1), description);
            byte[] stts = full("stts", 0, 0, words(1, (int) pcmFrames, 1));
            byte[] stsc = full("stsc", 0, 0, words(1, 1, (int) pcmFrames, 1));
            byte[] stsz = full("stsz", 0, 0, words(FRAME_BYTES, (int) pcmFrames));
            byte[] co64 = full("co64", 0, 0, data(out -> {
                out.writeInt(1); out.writeLong(dataOffset);
            }));
            byte[] stbl = box("stbl", stsd, stts, stsc, stsz, co64);
            byte[] smhd = full("smhd", 0, 0, words(0));
            byte[] dinf = box("dinf", full("dref", 0, 0, words(1), full("url ", 0, 1)));
            return box("trak", tkhd, box("mdia", mdhd, hdlr, box("minf", smhd, dinf, stbl)));
        }
    }

    /** Appends only to an owned private output. A second mdat leaves every
     * existing AVC sample offset unchanged. No new moov is published here. */
    static Mix append(RandomAccessFile output, NexusE04RetainedPcm source, long maximumFileBytes,
                      LongConsumer room, Runnable check) throws IOException {
        require(source.pcmFrames > 0 && source.pcmFrames <= UINT,
                "This E04 result has no exact stereo PCM track");
        long start = output.length();
        long bytes = Math.multiplyExact(source.pcmFrames, FRAME_BYTES);
        long extent = Math.addExact(16, bytes);
        require(maximumFileBytes >= extent && start <= maximumFileBytes - extent && output.getFilePointer() == start,
                "The E04 soundtrack cannot fit in the admitted append extent");
        check.run();
        room.accept(extent);
        long offset = start + 16;
        try {
            output.writeInt(1);
            output.writeInt(MDAT);
            output.writeLong(extent);
            byte[] data = new byte[BUFFER_BYTES];
            MessageDigest hash = sha();
            long frame = 0;
            while (frame < source.pcmFrames) {
                check.run();
                int count = (int) Math.min(data.length / FRAME_BYTES, source.pcmFrames - frame);
                source.readPcm(frame, count, data, 0);
                room.accept(count * (long) FRAME_BYTES);
                output.write(data, 0, count * FRAME_BYTES);
                hash.update(data, 0, count * FRAME_BYTES);
                frame += count;
            }
            byte[] expect = hash.digest();
            long end = start + extent;
            require(output.getFilePointer() == end && output.length() == end,
                    "E04 soundtrack append extent changed");
            output.seek(offset);
            for (long left = bytes; left > 0;) {
                check.run();
                int count = (int) Math.min(left, data.length);
                output.readFully(data, 0, count);
                hash.update(data, 0, count);
                left -= count;
            }
            require(MessageDigest.isEqual(expect, hash.digest()), "The appended E04 PCM differs from the original");
            source.verifyPcm(expect);
            check.run();
            return new Mix(offset, source.pcmFrames, source.durationUs, source.pcmRate, expect);
        } catch (IOException | RuntimeException | Error cause) {
            // The caller holds the private stage, so the rollback cannot
            // truncate a concurrent publication or any pre-existing bytes.
            try { output.setLength(start); output.seek(start); }
            catch (IOException | RuntimeException rollback) { cause.addSuppressed(rollback); }
            throw cause;
        }
    }

    /** Verify the platform-extracted soundtrack, not just its advertised
     * sample count. Sample clock error is at most the truncation of one
     * microsecond; its final fractional frame is the native one, not AAC. */
    static void verifyStereo(File stagedMovie, NexusE04RetainedPcm source, Mix mix,
                             int maximumPacketBytes, Runnable check) throws IOException {
        require(source.pcmRate == mix.rate && mix.pcmFrames == source.pcmFrames
                && mix.authoredEndUs == source.durationUs && maximumPacketBytes >= FRAME_BYTES,
                "The soundtrack inspection does not match the admitted E04 result");
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(stagedMovie.getAbsolutePath());
            int audio = -1;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("audio/")) continue;
                require(audio < 0 && MediaFormat.MIMETYPE_AUDIO_RAW.equals(mime)
                        && format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 2
                        && format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == mix.rate
                        && (!format.containsKey(MediaFormat.KEY_PCM_ENCODING)
                        || format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
                        && format.containsKey(MediaFormat.KEY_DURATION)
                        && durationMatches(format.getLong(MediaFormat.KEY_DURATION), mix.authoredEndUs, mix.pcmFrames, mix.rate),
                        "The phone did not recognize the exact E04 stereo PCM track");
                audio = i;
            }
            require(audio >= 0 && AudioTrack.getMinBufferSize(mix.rate,AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT)>0, "The E04 soundtrack did not reopen at its exact rate on this phone");
            extractor.selectTrack(audio);
            ByteBuffer packet = ByteBuffer.allocateDirect(Math.min(maximumPacketBytes, BUFFER_BYTES));
            byte[] expected = new byte[BUFFER_BYTES];
            byte[] observed = new byte[BUFFER_BYTES];
            MessageDigest hash = sha();
            long frames = 0;
            while (extractor.getSampleTrackIndex() >= 0) {
                check.run();
                long n = extractor.getSampleSize();
                long pts = extractor.getSampleTime();
                require(extractor.getSampleTrackIndex() == audio && n > 0 && n <= maximumPacketBytes
                        && n % FRAME_BYTES == 0 && n / FRAME_BYTES <= mix.pcmFrames - frames
                        && pts >= 0 && Math.abs(pts - frames * MICROS / mix.rate) <= 1,
                        "The E04 soundtrack sample extent or clock changed");
                if (n > packet.capacity()) packet = ByteBuffer.allocateDirect((int) n);
                packet.clear();
                require(extractor.readSampleData(packet, 0) == n, "The E04 sound packet changed during readback");
                packet.position(0).limit((int) n);
                while (packet.hasRemaining()) {
                    int count = Math.min(packet.remaining(), expected.length);
                    packet.get(observed, 0, count);
                    source.readPcm(frames, count / FRAME_BYTES, expected, 0);
                    require(equalBytes(observed, expected, count), "The E04 stereo bytes changed");
                    hash.update(observed, 0, count);
                    frames += count / FRAME_BYTES;
                }
                extractor.advance();
            }
            byte[] extracted=hash.digest();
            require(frames == mix.pcmFrames && MessageDigest.isEqual(extracted, mix.sha256),
                    "The saved E04 soundtrack is truncated or different");
            source.verifyPcm(extracted);
        } finally { extractor.release(); }
    }

    private static boolean equalBytes(byte[] a, byte[] b, int count) {
        int difference = 0;
        for (int i = 0; i < count; i++) difference |= a[i] ^ b[i];
        return difference == 0;
    }

    private static boolean durationMatches(long observedUs, long authoredUs, long frames,int rate) {
        return observedUs >= 0 && (Math.abs(observedUs - authoredUs) <= 1
                || Math.abs(observedUs - frames * MICROS / rate) <= 1);
    }

    private interface Write { void to(DataOutputStream out) throws IOException; }
    private static byte[] data(Write write) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(data)) { write.to(out); }
        return data.toByteArray();
    }
    private static byte[] words(int... values) throws IOException {
        return data(out -> { for (int value : values) out.writeInt(value); });
    }
    private static byte[] box(String name, byte[]... parts) throws IOException {
        int bytes = 8;
        for (byte[] part : parts) bytes = Math.addExact(bytes, part.length);
        int size = bytes;
        return data(out -> {
            out.writeInt(size); out.writeBytes(name);
            for (byte[] part : parts) out.write(part);
        });
    }
    private static byte[] full(String name, int version, int flags, byte[]... parts) throws IOException {
        byte[][] payload = new byte[parts.length + 1][];
        payload[0] = words(version << 24 | flags);
        System.arraycopy(parts, 0, payload, 1, parts.length);
        return box(name, payload);
    }
    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static void require(boolean valid, String message) throws IOException {
        if (!valid) throw new IOException(message);
    }
}

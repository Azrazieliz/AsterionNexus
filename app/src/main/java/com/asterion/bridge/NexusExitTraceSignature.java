package com.asterion.bridge;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Bounded extractor for the Android 12+ tombstone. Only known library
 * basenames and relative code offsets leave the device; no text or paths.
 * Schema: https://android.googlesource.com/platform/system/core/+/a6e1ac8efec06f24916d829bb60b0c81758ef64d/debuggerd/proto/tombstone.proto
 */
final class NexusExitTraceSignature {
    static final int MAX_BYTES = 64 * 1024;
    private static final Set<String> LIBRARIES = new HashSet<>(Arrays.asList("libasterion_store.so",
        "libasterion_accel.so", "libnexus_first_files.so", "libnexus_sentencepiece.so",
        "libonnxruntime.so", "libonnxruntime4j_jni.so", "libQnnHtp.so", "libQnnHtpPrepare.so",
        "libQnnHtpV81.so", "libQnnHtpV81CalculatorStub.so", "libQnnHtpV81Skel.so",
        "libQnnHtpV81Stub.so", "libQnnSystem.so"));

    private NexusExitTraceSignature() {}

    static List<String> read(InputStream input) throws IOException {
        byte[] bytes = new byte[MAX_BYTES];
        int used = 0;
        while (used < bytes.length) {
            int read = input.read(bytes, used, bytes.length - used);
            if (read <= 0) break;
            used += read;
        }
        try {
            Proto record = new Proto(bytes, 0, used);
            long crashingTid = -1;
            List<Proto> entries = new ArrayList<>();
            while (record.more()) {
                int tag = record.tag();
                if (tag == 48) crashingTid = record.varint();       // Tombstone.tid
                else if (tag == 130) entries.add(record.message()); // Tombstone.threads
                else record.skip(tag);
                // debuggerd writes tid before thread map and appends bulky
                // dumps afterwards. Once the crashing thread is found no
                // rest-of-tombstone inspection is necessary.
                if (crashingTid > 0) {
                    for (Proto entry : entries) {
                        List<String> frames = framesFor(entry, crashingTid);
                        if (frames != null) return frames;
                    }
                    entries.clear();
                }
            }
        } catch (EOFException invalidOrOutsideCap) {
            // Complete scoped frames may not be available within the budget.
        }
        return Collections.emptyList();
    }

    private static List<String> framesFor(Proto entry, long crashingTid) throws EOFException {
        long tid = -1;
        Proto thread = null;
        while (entry.more()) {
            int tag = entry.tag();
            if (tag == 8) tid = entry.varint();
            else if (tag == 18) thread = entry.message();
            else entry.skip(tag);
        }
        if (tid != crashingTid) return null;
        if (thread == null) throw new EOFException();
        int threadId = -1;
        List<String> frames = new ArrayList<>(3);
        while (thread.more()) {
            int tag = thread.tag();
            if (tag == 8) threadId = (int) thread.varint();
            else if (tag == 34 && frames.size() < 3) {
                String frame = codeFrame(thread.message());
                if (frame != null && !frames.contains(frame)) frames.add(frame);
            } else thread.skip(tag);
        }
        return threadId == crashingTid ? frames : Collections.emptyList();
    }

    private static String codeFrame(Proto frame) throws EOFException {
        long relativePc = 0; // protobuf omits default zero
        String library = "";
        while (frame.more()) {
            int tag = frame.tag();
            if (tag == 8) relativePc = frame.varint();
            else if (tag == 50) {
                Proto path = frame.message();
                if (path.end - path.at <= 512) {
                    String full = new String(path.bytes, path.at, path.end - path.at, StandardCharsets.UTF_8);
                    library = full.substring(Math.max(full.lastIndexOf('/'), full.lastIndexOf('!')) + 1);
                }
            } else frame.skip(tag);
        }
        return LIBRARIES.contains(library) ? library + "+0x" + Long.toHexString(relativePc) : null;
    }

    private static final class Proto {
        final byte[] bytes;
        int at;
        final int end;
        Proto(byte[] bytes, int at, int end) { this.bytes = bytes; this.at = at; this.end = end; }
        boolean more() { return at < end; }
        int tag() throws EOFException {
            long tag = varint();
            if (tag < 8 || tag > Integer.MAX_VALUE) throw new EOFException();
            return (int) tag;
        }
        long varint() throws EOFException {
            long value = 0;
            for (int i = 0; i < 10 && at < end; i++) {
                int b = bytes[at++] & 255;
                if (i == 9 && b > 1) throw new EOFException();
                value |= (long)(b & 127) << (7 * i);
                if (b < 128) return value;
            }
            throw new EOFException();
        }
        void shift(long size) throws EOFException {
            if (size < 0 || size > end - at) throw new EOFException();
            at += (int)size;
        }
        Proto message() throws EOFException {
            long size = varint();
            int start = at;
            shift(size);
            return new Proto(bytes, start, at);
        }
        void skip(int tag) throws EOFException {
            switch (tag & 7) {
                case 0: varint(); break;
                case 1: shift(8); break;
                case 2: shift(varint()); break;
                case 5: shift(4); break;
                default: throw new EOFException();
            }
        }
    }
}

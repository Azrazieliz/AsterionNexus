package com.asterion.bridge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

public final class NexusExitTraceSignatureTest {
    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.write(part, 0, part.length);
        return out.toByteArray();
    }
    private static byte[] varint(long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while ((value & ~127L) != 0) { out.write(128 | (int)(value & 127)); value >>>= 7; }
        out.write((int)value);
        return out.toByteArray();
    }
    private static byte[] value(int field, long value) { return concat(varint(field * 8L), varint(value)); }
    private static byte[] message(int field, byte[]... data) {
        byte[] content = concat(data);
        return concat(varint(field * 8L + 2), varint(content.length), content);
    }
    private static byte[] text(int field, String value) {
        return message(field, value.getBytes(StandardCharsets.UTF_8));
    }
    private static byte[] frame(long pc, String lib) { return message(4, value(1, pc),
        value(2, 0x11111111L), text(4, "private symbol text"), text(6, "/data/very-private/original.apk!/" + lib)); }
    private static byte[] thread(int mapId, int realId, byte[]... frames) {
        return message(16, value(1, mapId), message(2, value(1, realId), text(2, "private name"), concat(frames)));
    }

    @Test public void extractsOnlyAllowedRelativeOffsetsFromCrashingThread() throws Exception {
        byte[] data = concat(value(6, 8), text(14, "private data"),
            thread(1, 1, frame(0x10, "libasterion_store.so")),
            thread(8, 8, frame(0x39, "libasterion_store.so"), frame(0x39, "libasterion_store.so"),
                frame(0x90, "libunrelated.so"), frame(0x55, "libonnxruntime.so"),
                frame(0x11, "libnexus_first_files.so"), frame(0xff, "libasterion_accel.so")));
        assertEquals(Arrays.asList("libasterion_store.so+0x39", "libonnxruntime.so+0x55",
            "libnexus_first_files.so+0x11"), NexusExitTraceSignature.read(new ByteArrayInputStream(data)));
    }
    @Test public void acceptsWireOrderButRequiresMatchingThreadIdentity() throws Exception {
        byte[] data = concat(thread(7, 7, frame(0, "libasterion_accel.so")), value(6, 7));
        assertEquals(Collections.singletonList("libasterion_accel.so+0x0"),
            NexusExitTraceSignature.read(new ByteArrayInputStream(data)));
        assertTrue(NexusExitTraceSignature.read(new ByteArrayInputStream(
            concat(value(6, 7), thread(7, 8, frame(90, "libasterion_accel.so"))))).isEmpty());
    }
    @Test public void rejectsTruncatedAndOutsideBudgetRecords() throws Exception {
        assertTrue(NexusExitTraceSignature.read(new ByteArrayInputStream(new byte[]{48, 7, (byte)130, 1, 100})).isEmpty());
        byte[] data = concat(value(6, 7), message(21, new byte[NexusExitTraceSignature.MAX_BYTES]),
            thread(7, 7, frame(50, "libasterion_store.so")));
        assertTrue(NexusExitTraceSignature.read(new ByteArrayInputStream(data)).isEmpty());
    }
}

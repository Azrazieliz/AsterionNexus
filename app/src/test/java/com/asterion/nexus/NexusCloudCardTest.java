package com.asterion.nexus;

import com.openlocal.office.core.KoikatsuCards;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public final class NexusCloudCardTest {
    private final byte[] marker = "KoiKatuChara".getBytes(StandardCharsets.US_ASCII);

    private byte[] png(byte[] suffix) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.write(new byte[]{(byte)137, 80, 78, 71, 13, 10, 26, 10});
            out.writeInt(131072);
            out.writeBytes("IDAT");
            out.write(marker);
            out.write(new byte[131072 - marker.length]);
            out.writeInt(0);
            out.writeInt(0);
            out.writeBytes("IEND");
            out.writeInt(0xae426082);
            out.write(suffix);
        }
        return bytes.toByteArray();
    }

    private boolean inspect(byte[] bytes, AtomicInteger transferred) throws Exception {
        return KoikatsuCards.isCharacterCard(bytes.length, (start, count) -> {
            transferred.addAndGet(count);
            return Arrays.copyOfRange(bytes, (int)start, (int)start + count);
        });
    }

    @Test public void ordinaryPngNeedsOnlyItsEndChunk() throws Exception {
        AtomicInteger transferred = new AtomicInteger();
        assertFalse(inspect(png(new byte[0]), transferred));
        assertEquals(12, transferred.get());
    }

    @Test public void cardTrailerIsReadWithoutTransferringPixels() throws Exception {
        AtomicInteger transferred = new AtomicInteger();
        assertTrue(inspect(png(marker), transferred));
        assertTrue(transferred.get() < 40 * 1024);
        assertFalse(inspect(png(new byte[24]), new AtomicInteger()));
    }

    @Test public void markerAcrossTrailerBufferKeepsAbsoluteOffset() throws Exception {
        byte[] second = "KoikatsuChara".getBytes(StandardCharsets.US_ASCII);
        byte[] tail = new byte[8190 + second.length];
        System.arraycopy(second, 0, tail, 8190, second.length);
        byte[] card = png(tail);
        KoikatsuCards.Evidence evidence = KoikatsuCards.inspect(card.length,
            (start, count) -> Arrays.copyOfRange(card, (int)start, (int)start + count));
        assertNotNull(evidence);
        assertEquals("KoikatsuChara", evidence.marker);
        assertEquals(card.length - tail.length, evidence.pngBytes);
        assertEquals(evidence.pngBytes + 8190L, evidence.markerOffset);
    }

    @Test public void damagedPngBoundaryCannotBeDeclaredArtworkOrCard() throws Exception {
        byte[] card = png(marker);
        card[card.length - marker.length - 1] ^= 1;
        assertThrows(java.io.IOException.class, () -> inspect(card, new AtomicInteger()));
    }

    @Test public void uninspectedTrailerIsNotANegative() throws Exception {
        byte[] card = png(new byte[256 * 1024 + 1]);
        assertThrows(java.io.IOException.class, () -> inspect(card, new AtomicInteger()));
    }

    @Test public void partialResponseLeavesTypeUnresolved() {
        assertThrows(EOFException.class, () -> KoikatsuCards.isCharacterCard(128,
            (start, count) -> new byte[count - 1]));
    }
}

package com.asterion.nexus;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.zip.CRC32;
import org.junit.Test;

/** Only linked-header integrity, not a decoder/module qualification. */
public final class NexusSevenZipHeaderTest {
    private static byte[] sample(){
        byte[] linked={1,0};
        var bytes=ByteBuffer.allocate(32+linked.length).order(ByteOrder.LITTLE_ENDIAN);
        bytes.put(new byte[]{0x37,0x7a,(byte)0xbc,(byte)0xaf,0x27,0x1c,0,4});
        bytes.putInt(0).putLong(0).putLong(linked.length);
        CRC32 crc=new CRC32();crc.update(linked);
        bytes.putInt((int)crc.getValue());
        bytes.put(linked);
        crc.reset();crc.update(bytes.array(),12,20);
        bytes.putInt(8,(int)crc.getValue());
        return bytes.array();
    }
    @Test public void validatesExactLinkedExtentAndCrc()throws Exception{
        File source=File.createTempFile("nexus-seven-header",".part");
        try{
            byte[] bytes=sample();
            assertTrue(NexusSevenZipHeader.marked(bytes,bytes.length));
            Files.write(source.toPath(),bytes);
            NexusSevenZipHeader.verify(source,()->false);
            bytes[32]^=1;
            Files.write(source.toPath(),bytes);
            try{NexusSevenZipHeader.verify(source,()->false);fail("Changed linked header accepted");}
            catch(IOException refused){assertTrue(refused.getMessage().contains("checksum"));}
        }finally{source.delete();}
    }
    @Test(expected=InterruptedIOException.class) public void honorsStoppedRead()throws Exception{
        File source=File.createTempFile("nexus-seven-stop",".part");
        try{NexusSevenZipHeader.verify(source,()->true);}finally{source.delete();}
    }
}

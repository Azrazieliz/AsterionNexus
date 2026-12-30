package com.asterion.nexus;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;

/** Shared 7z signature/header integrity before a member decoder is opened.
 * This proves the original extent and linked header CRC, not member data. */
public final class NexusSevenZipHeader {
    private NexusSevenZipHeader() {}
    public static boolean marked(byte[] data,int count){
        return count>=6&&data.length>=6&&data[0]==0x37&&data[1]==0x7a&&
            data[2]==(byte)0xbc&&data[3]==(byte)0xaf&&data[4]==0x27&&data[5]==0x1c;
    }
    private static long little(byte[] header,int offset,int count){
        long value=0L;
        for(int i=0;i<count;i++)value|=((long)header[offset+i]&255L)<<(8*i);
        return value;
    }
    private static void require(boolean valid,String message)throws IOException{
        if(!valid)throw new IOException(message);
    }
    private static void active(BooleanSupplier cancelled)throws IOException{
        if(Thread.currentThread().isInterrupted()||cancelled.getAsBoolean())
            throw new InterruptedIOException("7z verification cancelled");
    }
    /** Verify the exact same linked-header CRC over a selected seekable
     * original; only the 32-byte signature and actual header range need
     * reading, not the packed content before it. */
    static void verify(com.github.junrar.io.SeekableReadOnlyByteChannel source,long length,
            BooleanSupplier cancelled)throws IOException{
        active(cancelled);source.setPosition(0);
        require(length>=32,"Incomplete 7z signature header");
        byte[] header=new byte[32];require(source.readFully(header,header.length)==header.length,"Incomplete 7z signature header");
        require(marked(header,header.length)&&header[6]==0,"Unsupported 7z signature version");
        CRC32 crc=new CRC32();crc.update(header,12,20);
        require(crc.getValue()==little(header,8,4),"7z start header checksum mismatch");
        long offset=little(header,12,8),remaining=little(header,20,8),available=length-32;
        require(offset>=0&&remaining>=0&&offset<=available&&remaining<=available-offset,"Incomplete 7z linked header");
        source.setPosition(32+offset);crc.reset();
        byte[] buffer=new byte[(int)Math.min(65_536L,Math.max(1L,remaining))];
        while(remaining>0){
            active(cancelled);
            int n=(int)Math.min(remaining,(long)buffer.length);
            require(source.readFully(buffer,n)==n,"Incomplete 7z linked header");
            crc.update(buffer,0,n);remaining-=n;
        }
        active(cancelled);
        require(crc.getValue()==little(header,28,4),"7z linked header checksum mismatch");
        source.setPosition(0);
    }
    public static void verify(File source,BooleanSupplier cancelled)throws IOException{
        active(cancelled);
        try(RandomAccessFile file=new RandomAccessFile(source,"r")){
            long length=file.length();
            require(length>=32,"Incomplete 7z signature header");
            byte[] header=new byte[32];file.readFully(header);
            require(marked(header,header.length)&&header[6]==0,"Unsupported 7z signature version");
            CRC32 crc=new CRC32();crc.update(header,12,20);
            require(crc.getValue()==little(header,8,4),"7z start header checksum mismatch");
            long offset=little(header,12,8),remaining=little(header,20,8),available=length-32;
            require(offset>=0&&remaining>=0&&offset<=available&&remaining<=available-offset,"Incomplete 7z linked header");
            file.seek(32+offset);crc.reset();
            byte[] buffer=new byte[(int)Math.min(65_536L,Math.max(1L,remaining))];
            while(remaining>0){
                active(cancelled);
                int n=(int)Math.min(remaining,(long)buffer.length);file.readFully(buffer,0,n);
                crc.update(buffer,0,n);remaining-=n;
            }
            active(cancelled);
            require(file.length()==length&&crc.getValue()==little(header,28,4),"7z linked header checksum mismatch");
        }
    }
}

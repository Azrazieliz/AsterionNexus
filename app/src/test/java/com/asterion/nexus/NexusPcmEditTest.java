package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.*;
import java.nio.file.Files;

/** Integer codec test vectors only; no music or playable production assets. */
public class NexusPcmEditTest {
    private static byte[] header(int data,int channels,int bits,boolean junk){
        int extra=junk?12:0,align=channels*(bits/8);
        ByteBuffer b=ByteBuffer.allocate(44+extra).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'R','I','F','F'}).putInt(36+extra+data+(data&1));
        b.put(new byte[]{'W','A','V','E'});
        if(junk)b.put(new byte[]{'J','U','N','K'}).putInt(3).putInt(0);
        b.put(new byte[]{'f','m','t',' '}).putInt(16).putShort((short)1);
        b.putShort((short)channels).putInt(48000).putInt(48000*align);
        b.putShort((short)align).putShort((short)bits);
        b.put(new byte[]{'d','a','t','a'}).putInt(data);
        return b.array();
    }
    private static File vector(byte[] payload,int channels,int bits,boolean junk)throws Exception{
        File file=Files.createTempFile("pcm-test-vector",".bin").toFile();
        try(OutputStream out=new FileOutputStream(file)){
            out.write(header(payload.length,channels,bits,junk));out.write(payload);
            if((payload.length&1)!=0)out.write(0);
        }
        return file;
    }
    private static byte[] payload(byte[] output){return java.util.Arrays.copyOfRange(output,44,output.length);}
    @Test public void exactStereoRangeWithMetadata()throws Exception{
        byte[] raw={1,0,2,0,3,0,4,0,5,0,6,0};
        File file=vector(raw,2,16,true);
        try(RandomAccessFile f=new RandomAccessFile(file,"r")){
            NexusPcmEdit.Format format=NexusPcmEdit.inspect(f);
            assertEquals(56,format.offset);assertEquals(3,format.frames);
            ByteArrayOutputStream o=new ByteArrayOutputStream();
            NexusPcmEdit.Result r=NexusPcmEdit.edit(f,format,new NexusPcmEdit.Plan(1,3,-1,0),o,()->{});
            assertArrayEquals(new byte[]{3,0,4,0,5,0,6,0},payload(o.toByteArray()));
            assertEquals(2,r.frames);assertEquals(52,r.bytes);assertEquals(0,r.clipped);
        }finally{file.delete();}
    }
    @Test public void channelExportAndPacked24BitPadding()throws Exception{
        File file=vector(new byte[]{1,2,3,4,5,6},2,24,false);
        try(RandomAccessFile f=new RandomAccessFile(file,"r")){
            NexusPcmEdit.Format format=NexusPcmEdit.inspect(f);
            ByteArrayOutputStream o=new ByteArrayOutputStream();
            NexusPcmEdit.Result r=NexusPcmEdit.edit(f,format,new NexusPcmEdit.Plan(0,1,1,0),o,()->{});
            assertArrayEquals(new byte[]{4,5,6,0},payload(o.toByteArray()));assertEquals(48,r.bytes);
            File out=Files.createTempFile("pcm-readback",".bin").toFile();
            try{Files.write(out.toPath(),o.toByteArray());
                try(RandomAccessFile check=new RandomAccessFile(out,"r")){
                    NexusPcmEdit.Format g=NexusPcmEdit.inspect(check);
                    assertEquals(1,g.channels);assertEquals(1,g.frames);assertEquals(24,g.bits);
                }
            }finally{out.delete();}
        }finally{file.delete();}
    }
    @Test public void gainClipsPreciselyAndSilenceRemainsSilence()throws Exception{
        File file=vector(new byte[]{-1,127,0,-128,0,0},1,16,false);
        try(RandomAccessFile f=new RandomAccessFile(file,"r")){
            NexusPcmEdit.Format format=NexusPcmEdit.inspect(f);
            ByteArrayOutputStream o=new ByteArrayOutputStream();
            NexusPcmEdit.Result r=NexusPcmEdit.edit(f,format,new NexusPcmEdit.Plan(0,3,-1,6),o,()->{});
            assertArrayEquals(new byte[]{-1,127,0,-128,0,0},payload(o.toByteArray()));
            assertEquals(2,r.clipped);assertEquals(1.0,r.peak,0.0);
        }finally{file.delete();}
    }
    @Test public void closedLoopPreservesClockInteriorAndStereoGain()throws Exception{
        // Nonmusical positive/negative step fixtures, not copied audio.
        ByteBuffer original=ByteBuffer.allocate(128*2*3).order(ByteOrder.LITTLE_ENDIAN);
        for(int k=0;k<128;k++){
            int left=k<64?2000000:-1000000,right=k<64?-4000000:2000000;
            for(int v:new int[]{left,right}){original.put((byte)v);original.put((byte)(v>>8));original.put((byte)(v>>16));}
        }
        byte[] raw=original.array();File file=vector(raw,2,24,false);
        try(RandomAccessFile f=new RandomAccessFile(file,"r")){
            NexusPcmEdit.Format format=NexusPcmEdit.inspect(f);
            ByteArrayOutputStream o=new ByteArrayOutputStream();
            NexusPcmEdit.Result r=NexusPcmEdit.edit(f,format,new NexusPcmEdit.Plan(0,128,-1,0,16),o,()->{});
            byte[] made=payload(o.toByteArray());
            assertEquals(128,r.frames);assertEquals(raw.length,made.length);assertEquals(0,r.clipped);
            assertArrayEquals(java.util.Arrays.copyOfRange(made,0,6),java.util.Arrays.copyOfRange(made,127*6,128*6));
            assertArrayEquals(java.util.Arrays.copyOfRange(raw,15*6,113*6),java.util.Arrays.copyOfRange(made,15*6,113*6));
            // Each channel has its own endpoint anchor, but shares exact blend weights.
            for(int k=0;k<128;k++){
                int a=k*6;int l=(made[a]&255)|((made[a+1]&255)<<8)|(made[a+2]<<16);
                int z=(made[a+3]&255)|((made[a+4]&255)<<8)|(made[a+5]<<16);
                assertTrue(Math.abs(z+2*l)<=2);
            }
            assertArrayEquals(raw,payload(Files.readAllBytes(file.toPath())));
        }finally{file.delete();}
    }
    @Test public void loopBoundsAreDerivedFromExactSelectedInterval()throws Exception{
        File file=vector(new byte[16],1,16,false);
        try(RandomAccessFile f=new RandomAccessFile(file,"r")){
            NexusPcmEdit.Format format=NexusPcmEdit.inspect(f);
            assertEquals(60,NexusPcmEdit.outputBytes(format,new NexusPcmEdit.Plan(0,8,-1,0,4)));
            for(long invalid:new long[]{-1,1,5,Long.MAX_VALUE}){
                try{NexusPcmEdit.outputBytes(format,new NexusPcmEdit.Plan(0,8,-1,0,invalid));fail();}
                catch(IOException expected){}
            }
        }finally{file.delete();}
    }
    @Test public void invalidRangeDoesNotWriteHeaderAndCancellationStops()throws Exception{
        File file=vector(new byte[]{1,0,2,0},1,16,false);
        try(RandomAccessFile f=new RandomAccessFile(file,"r")){
            NexusPcmEdit.Format format=NexusPcmEdit.inspect(f);
            ByteArrayOutputStream o=new ByteArrayOutputStream();
            try{NexusPcmEdit.edit(f,format,new NexusPcmEdit.Plan(0,3,-1,0),o,()->{});fail();}
            catch(IOException expected){assertEquals(0,o.size());}
            try{NexusPcmEdit.edit(f,format,new NexusPcmEdit.Plan(0,2,-1,0),o,()->{throw new InterruptedIOException();});fail();}
            catch(InterruptedIOException expected){assertEquals(0,o.size());}
        }finally{file.delete();}
    }
    @Test public void rejectsTruncatedAndMisalignedRecording()throws Exception{
        File file=vector(new byte[]{1,0,2,0},2,16,false);
        try(RandomAccessFile f=new RandomAccessFile(file,"rw")){
            f.setLength(f.length()-1);
            try{NexusPcmEdit.inspect(f);fail();}catch(IOException expected){}
        }finally{file.delete();}
        file=vector(new byte[]{0,0},2,16,false);
        try(RandomAccessFile f=new RandomAccessFile(file,"r")){
            try{NexusPcmEdit.inspect(f);fail();}catch(IOException expected){}
        }finally{file.delete();}
    }
}

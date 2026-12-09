package com.asterion.nexus;

import android.content.Context;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.CRC32;
import java.util.Arrays;

/** Synthetic, self-contained real RAR5 store-mode fixtures. No owner data,
 * provider session, or external network is needed for this test. */
public class NexusRar5DecodeTest {
    private static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    public static void verify(Context context)throws Exception{
        actualNativeDecoderExtractsKnownBytesAndZeroByteEntry(context);
        corruptedMemberAndMissingEndCannotBeAccepted(context);
    }
    private static void vint(ByteArrayOutputStream out,long n){
        do{int b=(int)(n&127);n>>>=7;out.write(b|(n==0?0:128));}while(n!=0);
    }
    private static void le32(ByteArrayOutputStream out,long n){
        for(int i=0;i<4;i++)out.write((int)(n>>>(8*i))&255);
    }
    private static long crc(byte[] data){
        CRC32 c=new CRC32();c.update(data);return c.getValue();
    }
    private static void block(ByteArrayOutputStream out,byte[] header,byte[] data)throws Exception{
        ByteArrayOutputStream sizeAndHeader=new ByteArrayOutputStream();
        vint(sizeAndHeader,header.length);sizeAndHeader.write(header);
        byte[] raw=sizeAndHeader.toByteArray();le32(out,crc(raw));out.write(raw);out.write(data);
    }
    private static void file(ByteArrayOutputStream out,String name,byte[] data,boolean corrupt)throws Exception{
        ByteArrayOutputStream header=new ByteArrayOutputStream();
        vint(header,2);vint(header,data.length>0?2:0);
        if(data.length>0)vint(header,data.length);
        vint(header,4);vint(header,data.length);vint(header,32);
        le32(header,crc(data)+(corrupt?1:0));
        vint(header,0);vint(header,0);
        byte[] utf=name.getBytes(StandardCharsets.UTF_8);vint(header,utf.length);header.write(utf);
        block(out,header.toByteArray(),data);
    }
    private static byte[] archive(boolean corrupt,boolean end)throws Exception{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        out.write(new byte[]{0x52,0x61,0x72,0x21,0x1a,0x07,0x01,0});
        block(out,new byte[]{1,0,0},new byte[0]);
        file(out,"chapter/page.png",new byte[]{1,2,3,4,5},corrupt);
        file(out,"chapter/empty.txt",new byte[0],false);
        if(end)block(out,new byte[]{5,0,0},new byte[0]);
        return out.toByteArray();
    }
    private static void actualNativeDecoderExtractsKnownBytesAndZeroByteEntry(Context context)throws Exception{
        File base=Files.createTempDirectory(context.getCacheDir().toPath(),"rar5-fixture").toFile();
        File source=new File(base,"fixture.rar");Files.write(source.toPath(),archive(false,true));
        try(NexusArchiveSession session=NexusArchiveSession.open(source,()->false)){
            check("rar5".equals(session.plan.format),"RAR5 plan format");
            check(session.plan.files.size()==2&&session.plan.bytes==5L,"RAR5 plan extent");
            check(session.plan.directories.contains("chapter"),"RAR5 nested directory");
            for(NexusArchiveSession.Member member:session.plan.files){
                NexusArchiveSession.Verified proof=session.stageOne(member,base,()->false);
                try{check(Arrays.equals(member.length==0?new byte[0]:new byte[]{1,2,3,4,5},Files.readAllBytes(proof.file.toPath())),"RAR5 original bytes differ");}
                finally{proof.file.delete();}
            }
        }finally{source.delete();base.delete();}
    }
    private static void corruptedMemberAndMissingEndCannotBeAccepted(Context context)throws Exception{
        File base=Files.createTempDirectory(context.getCacheDir().toPath(),"rar5-corrupt").toFile();
        File source=new File(base,"fixture.rar");
        try{
            Files.write(source.toPath(),archive(false,false));
            try(NexusArchiveSession ignored=NexusArchiveSession.open(source,()->false)){
                throw new AssertionError("Incomplete RAR5 accepted");
            }catch(IOException expected){}
            Files.write(source.toPath(),archive(true,true));
            try(NexusArchiveSession session=NexusArchiveSession.open(source,()->false)){
                NexusArchiveSession.Verified proof=session.stageOne(session.plan.files.get(0),base,()->false);
                proof.file.delete();throw new AssertionError("Corrupt RAR5 member accepted");
            }catch(IOException expected){}
        }finally{source.delete();base.delete();}
    }
}

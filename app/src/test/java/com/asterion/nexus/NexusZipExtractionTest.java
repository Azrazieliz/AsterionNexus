package com.asterion.nexus;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import static org.junit.Assert.*;

public final class NexusZipExtractionTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();
    private File zip(String... names)throws Exception{
        File file=temp.newFile();
        try(ZipOutputStream out=new ZipOutputStream(new FileOutputStream(file))){
            for(String name:names){
                ZipEntry entry=new ZipEntry(name);
                out.putNextEntry(entry);
                if(!name.endsWith("/"))out.write(("payload:"+name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return file;
    }
    private void rejected(File file)throws Exception{
        try{NexusZipExtraction.inspect(file);fail("Unsafe ZIP accepted");}
        catch(IOException expected){}
    }
    @Test public void extractsRealBytesWithoutMaterializingArchivePaths()throws Exception{
        File source=zip("book/","book/page1.txt","book/page2.txt","cover.txt");
        NexusZipExtraction.Plan plan=NexusZipExtraction.inspect(source);
        assertEquals(3,plan.files.size());
        File stage=temp.newFolder();
        List<NexusZipExtraction.Verified> files=NexusZipExtraction.stage(source,stage,plan);
        assertEquals(3,files.size());
        assertEquals("book/page1.txt",files.get(0).entry.path);
        assertEquals("payload:book/page1.txt",new String(java.nio.file.Files.readAllBytes(files.get(0).file.toPath()),java.nio.charset.StandardCharsets.UTF_8));
        for(NexusZipExtraction.Verified file:files){
            assertEquals(stage,file.file.getParentFile());
            assertTrue(NexusOriginalStore.matches(file.file,file.entry.length,file.sha256));
        }
        assertFalse(new File(stage,"book").exists());
    }
    @Test public void rejectsTraversalAndCollisions()throws Exception{
        rejected(zip("../escape.txt"));
        rejected(zip("C:/escape.txt"));
        rejected(zip("a\\escape.txt"));
        rejected(zip("a.txt","A.TXT"));
        rejected(zip("a","a/b.txt"));
        rejected(zip("a/b.txt","a"));
    }
    @Test public void rejectsTruncatedDirectory()throws Exception{
        File source=zip("page.txt");
        try(RandomAccessFile r=new RandomAccessFile(source,"rw")){r.setLength(r.length()-10);}
        rejected(source);
    }
    @Test public void rejectsUnixSymlink()throws Exception{
        File source=zip("link");
        try(RandomAccessFile r=new RandomAccessFile(source,"rw")){
            r.seek(r.length()-22+16);
            long central=0;for(int i=0;i<4;i++)central|=(long)r.readUnsignedByte()<<(8*i);
            r.seek(central+5);r.write(3);
            r.seek(central+38);r.write(new byte[]{0,0,(byte)0xff,(byte)0xa1});
        }
        rejected(source);
    }
    @Test public void crcFailureDoesNotLeavePartialOutput()throws Exception{
        File source=temp.newFile();byte[] payload="actual bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        CRC32 crc=new CRC32();crc.update(payload);
        try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(source))){
            ZipEntry entry=new ZipEntry("page.txt");entry.setMethod(ZipEntry.STORED);
            entry.setSize(payload.length);entry.setCompressedSize(payload.length);entry.setCrc(crc.getValue());
            z.putNextEntry(entry);z.write(payload);z.closeEntry();
        }
        NexusZipExtraction.Plan plan=NexusZipExtraction.inspect(source);
        try(RandomAccessFile r=new RandomAccessFile(source,"rw")){
            r.seek(26);int name=r.readUnsignedByte()|(r.readUnsignedByte()<<8);
            int extra=r.readUnsignedByte()|(r.readUnsignedByte()<<8);
            r.seek(30+name+extra);r.write('X');
        }
        File stage=temp.newFolder();
        try{NexusZipExtraction.stage(source,stage,plan);fail("Corrupt bytes accepted");}
        catch(IOException expected){assertEquals(0,stage.list().length);}
    }
    @Test public void cancellationLeavesNoStagingBytes()throws Exception{
        File source=zip("page.txt");File stage=temp.newFolder();
        try{NexusZipExtraction.stage(source,stage,NexusZipExtraction.inspect(source),()->true);fail("Cancelled work accepted");}
        catch(InterruptedIOException expected){assertEquals(0,stage.list().length);}
    }
    @Test public void rejectsExcessiveExpansion()throws Exception{
        File source=temp.newFile();
        try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(source))){
            z.putNextEntry(new ZipEntry("large.txt"));
            byte[] zero=new byte[65536];for(int i=0;i<64;i++)z.write(zero);z.closeEntry();
        }
        rejected(source);
    }

    private static void le(DataOutputStream out,long n,int bytes)throws IOException{
        for(int i=0;i<bytes;i++)out.write((int)(n>>>(i*8))&255);
    }
    /** A real single-member stored ZIP64 with local and central extended
     * lengths and offset, not a file renamed to a ZIP64 extension. */
    private File zip64(boolean brokenLocator,boolean wrongLocal)throws Exception{
        File file=temp.newFile();
        byte[] name="folder/page.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] body="ZIP64 original".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        CRC32 crc=new CRC32();crc.update(body);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(bytes)){
            le(out,0x04034b50L,4);le(out,45,2);le(out,0x800,2);le(out,0,2);le(out,0,4);
            le(out,crc.getValue(),4);le(out,0xffffffffL,4);le(out,0xffffffffL,4);
            le(out,name.length,2);le(out,20,2);
            out.write(wrongLocal?"folder/evil.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8):name);
            le(out,1,2);le(out,16,2);le(out,body.length,8);le(out,body.length,8);out.write(body);
            long central=bytes.size();
            le(out,0x02014b50L,4);le(out,0x032d,2);le(out,45,2);le(out,0x800,2);le(out,0,2);le(out,0,4);
            le(out,crc.getValue(),4);le(out,0xffffffffL,4);le(out,0xffffffffL,4);
            le(out,name.length,2);le(out,28,2);le(out,0,2);le(out,0,2);le(out,0,2);le(out,0100644L<<16,4);
            le(out,0xffffffffL,4);out.write(name);
            le(out,1,2);le(out,24,2);le(out,body.length,8);le(out,body.length,8);le(out,0,8);
            long end=bytes.size(),extent=end-central;
            le(out,0x06064b50L,4);le(out,44,8);le(out,45,2);le(out,45,2);le(out,0,4);le(out,0,4);
            le(out,1,8);le(out,1,8);le(out,extent,8);le(out,central,8);
            le(out,0x07064b50L,4);le(out,0,4);le(out,end+(brokenLocator?1:0),8);le(out,1,4);
            le(out,0x06054b50L,4);le(out,0,2);le(out,0,2);le(out,65535,2);le(out,65535,2);
            le(out,0xffffffffL,4);le(out,0xffffffffL,4);le(out,0,2);
        }
        java.nio.file.Files.write(file.toPath(),bytes.toByteArray());return file;
    }
    @Test public void opensAndStreamsActualZip64Metadata()throws Exception{
        File source=zip64(false,false);File stage=temp.newFolder();
        try(NexusZipExtraction.Session session=NexusZipExtraction.open(source,()->false)){
            assertEquals(1,session.plan.files.size());assertEquals(List.of("folder"),session.plan.directories);
            NexusZipExtraction.Verified member=session.stageOne(session.plan.files.get(0),stage,()->false);
            assertEquals("folder/page.txt",member.entry.path);
            assertEquals("ZIP64 original",new String(java.nio.file.Files.readAllBytes(member.file.toPath()),java.nio.charset.StandardCharsets.UTF_8));
        }
        rejected(zip64(true,false));rejected(zip64(false,true));
    }
    @Test public void retainsActualUnicodeSpellingButKeepsHistoricalRegistryIdentity()throws Exception{
        String raw="Cafe\u0301/page.txt";
        NexusZipExtraction.Plan plan=NexusZipExtraction.inspect(zip(raw));
        assertEquals(raw,plan.files.get(0).originalPath);
        assertEquals("Caf\u00e9/page.txt",plan.files.get(0).path);
        assertEquals(List.of("Cafe\u0301"),plan.directories);
    }
    @Test public void retainsEmptyFilesAndDirectoriesForFolderExtraction()throws Exception{
        File source=temp.newFile();
        try(ZipOutputStream z=new ZipOutputStream(new FileOutputStream(source))){
            z.putNextEntry(new ZipEntry("empty-dir/"));z.closeEntry();
            z.putNextEntry(new ZipEntry("empty.txt"));z.closeEntry();
        }
        NexusZipExtraction.Plan plan=NexusZipExtraction.inspect(source);
        assertEquals(List.of("empty-dir"),plan.directories);
        assertEquals(1,plan.files.size());assertEquals(0,plan.bytes);
        List<NexusZipExtraction.Verified> verified=NexusZipExtraction.stage(source,temp.newFolder(),plan);
        assertEquals(0,verified.get(0).file.length());
        assertTrue(NexusZipExtraction.matches(verified.get(0).file,0,verified.get(0).sha256));
    }
    @Test public void rejectsImplicitCaseCollisionAndLocalNameChange()throws Exception{
        rejected(zip("Book/page1.txt","book/page2.txt"));
        rejected(zip("Cafe\u0301/page1.txt","Caf\u00e9/page2.txt"));
        File source=zip("page.txt");
        try(RandomAccessFile r=new RandomAccessFile(source,"rw")){r.seek(30);r.write('X');}
        rejected(source);
    }
}

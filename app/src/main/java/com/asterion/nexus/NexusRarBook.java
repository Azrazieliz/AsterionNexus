package com.asterion.nexus;

import android.content.Context;
import android.net.Uri;
import com.github.junrar.Archive;
import com.github.junrar.ArchiveOptions;
import com.github.junrar.io.SeekableReadOnlyByteChannel;
import com.github.junrar.rarfile.FileHeader;
import com.github.junrar.rarfile.HostSystem;
import com.github.junrar.volume.FileVolume;
import com.github.junrar.volume.Volume;
import com.openlocal.office.core.BookArchive;
import com.openlocal.office.core.FgTeraboxClient;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;
import java.io.*;
import java.util.*;
import java.util.zip.CRC32;
import java.text.Normalizer;

/** Page-addressable, private RAR4 reading. No archive member name is used as
 * a physical path. Reject multipart, solid, redirected and encrypted sources
 * rather than run unbounded decompression or silently omit pages. */
public final class NexusRarBook implements Closeable {
    private static final long MAX_ARCHIVE=1024L*1024*1024,MAX_EXPANDED=2L*1024*1024*1024;
    private static final int MAX_PAGE=32*1024*1024,MAX_ENTRIES=10000;
    private final Archive archive;
    private final NexusNativeRar nativeRar;
    private final List<Page> pages=new ArrayList<>();
    private boolean closed;
    private static final class Page{
        final FileHeader header;final NexusNativeRar.Entry nativeEntry;final String name,mime;
        Page(FileHeader header,String name,String mime){this.header=header;this.nativeEntry=null;this.name=name;this.mime=mime;}
        Page(NexusNativeRar.Entry entry,String mime){this.header=null;this.nativeEntry=entry;this.name=entry.path;this.mime=mime;}
    }
    private static void require(boolean valid,String message)throws IOException{
        if(!valid)throw new IOException(message);
    }
    public static boolean supported(String mime){
        return "application/vnd.comicbook-rar".equalsIgnoreCase(mime)
            ||"application/x-cbr".equalsIgnoreCase(mime);
    }
    static String safeName(String name)throws IOException{
        require(name!=null&&!name.isEmpty()&&name.length()<=1024,"Invalid archive name");
        String path=Normalizer.normalize(name.replace('\\','/'),Normalizer.Form.NFC);
        if(path.endsWith("/"))path=path.substring(0,path.length()-1);
        require(!path.startsWith("/")&&!path.contains(":"),"Unsafe archive path");
        String[] parts=path.split("/",-1);
        require(parts.length<=32,"Archive nesting limit exceeded");
        for(String part:parts){
            require(!part.isEmpty()&&!part.equals(".")&&!part.equals("..")&&part.length()<=255,"Unsafe archive path component");
            for(int i=0;i<part.length();i++)require(!Character.isISOControl(part.charAt(i)),"Invalid archive path character");
        }
        return path;
    }
    static String imageMime(String name){
        for(String segment:name.split("/"))if(segment.startsWith(".")||segment.equalsIgnoreCase("__MACOSX"))return null;
        String n=name.toLowerCase(Locale.ROOT);
        if(n.endsWith(".jpg")||n.endsWith(".jpeg"))return "image/jpeg";
        if(n.endsWith(".png"))return "image/png";
        if(n.endsWith(".webp"))return "image/webp";
        if(n.endsWith(".gif"))return "image/gif";
        if(n.endsWith(".bmp"))return "image/bmp";
        if(n.endsWith(".avif"))return "image/avif";
        return null;
    }
    private static int unsignedByte(SeekableReadOnlyByteChannel r)throws IOException{
        int value=r.read();
        if(value<0)throw new EOFException("Truncated RAR header");
        return value;
    }
    private static int u16(SeekableReadOnlyByteChannel r)throws IOException{
        return unsignedByte(r)|(unsignedByte(r)<<8);
    }
    private static long u32(SeekableReadOnlyByteChannel r)throws IOException{
        return (long)u16(r)|((long)u16(r)<<16);
    }
    /** Bound every physical header before Junrar allocates its header list.
     * This adapter intentionally admits ordinary RAR4, not SFX/RAR5/recovery
     * extensions. Large-header and multipart archives require a separate path. */
    static void preflight(File source)throws IOException{
        require(source.isFile()&&source.length()>7&&source.length()<=MAX_ARCHIVE,"RAR source unavailable or exceeds 1 GiB");
        SeekableReadOnlyByteChannel channel=new FileVolume(null,source).getChannel();
        try{preflight(channel,source.length());}finally{channel.close();}
    }
    private static void preflight(SeekableReadOnlyByteChannel file,long length)throws IOException{
        preflight(file,length,false,()->false);
    }
    private static void preflight(SeekableReadOnlyByteChannel file,long length,boolean extraction,
                                  java.util.function.BooleanSupplier cancelled)throws IOException{
        preflight(file,length,extraction,false,cancelled);
    }
    static boolean nativeRar4Eligible(SeekableReadOnlyByteChannel file,long length,boolean extraction,
                                      java.util.function.BooleanSupplier cancelled)throws IOException{
        file.setPosition(0);
        return preflight(file,length,extraction,true,cancelled);
    }
    static boolean nativeRar4Eligible(File source,java.util.function.BooleanSupplier cancelled)throws IOException{
        SeekableReadOnlyByteChannel channel=new FileVolume(null,source).getChannel();
        // Junrar's channel has close(), but does not implement AutoCloseable.
        // Preserve try-with-resources suppression of secondary close errors.
        try(Closeable release=channel::close){
            return nativeRar4Eligible(channel,source.length(),true,cancelled);
        }
    }
    private static boolean preflight(SeekableReadOnlyByteChannel file,long length,boolean extraction,
                                  boolean allowSolid,java.util.function.BooleanSupplier cancelled)throws IOException{
            require(length>7&&(extraction||length<=MAX_ARCHIVE),"RAR source unavailable or exceeds reader staging budget");
            byte[] marker={0x52,0x61,0x72,0x21,0x1a,0x07,0x00};
            for(byte b:marker)require(file.read()==(b&255),"Unsupported RAR generation; RAR4 required");
            long position=7,metadataBytes=0;int headers=0;boolean main=false,end=false,needsNative=false;
            while(position<length){
                if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("RAR opening cancelled");
                require(++headers<=(extraction?250000:MAX_ENTRIES)+2&&length-position>=7,"RAR header count or bounds invalid");
                file.setPosition(position);int expectedCrc=u16(file);
                int type=unsignedByte(file),flags=u16(file),size=u16(file);
                require(size>=7&&size<=length-position,"RAR header length invalid");
                metadataBytes+=size;
                require(metadataBytes<=120L*1024*1024,"RAR metadata budget exceeded");
                file.setPosition(position+2);
                byte[] header=new byte[size-2];
                require(file.readFully(header,header.length)==header.length,"Truncated RAR header");
                CRC32 headerCrc=new CRC32();headerCrc.update(header);
                require((headerCrc.getValue()&65535)==expectedCrc,"RAR header CRC mismatch");
                file.setPosition(position+7);
                if(!main){
                    require(type==0x73&&size>=13&&(flags&(allowSolid?0x81:0x89))==0&&(flags&0x8000)==0,"Unsupported main RAR header");
                    needsNative|=(flags&0x08)!=0;main=true;
                }else if(type==0x74){
                    require(size>=32&&(flags&0x8000)!=0&&(flags&(allowSolid?0x0007:0x0017))==0&&
                        (extraction||allowSolid||(flags&0x0100)==0),"Unsupported file RAR header");
                    needsNative|=(flags&0x0010)!=0||(!extraction&&(flags&0x0100)!=0);
                    if((flags&0x0100)!=0)require(size>=40,"Truncated large RAR file header");
                }else if(type==0x7b){
                    require((flags&0x8001)==0,"Unsupported end header or missing volume");
                    end=true;
                }else throw new IOException("Unsupported RAR extension header");
                long packed=0;
                if((flags&0x8000)!=0){
                    require(size>=11,"Missing RAR packed size");packed=u32(file);
                    if(type==0x74&&(flags&0x0100)!=0){
                        file.setPosition(position+32);long high=u32(file);
                        require(high<=0x7fffffffL,"RAR packed extent exceeds signed file size");packed|=high<<32;
                    }
                }
                require(packed<=length-position-size,"RAR member exceeds source bounds");
                position+=size+packed;
                if(end){require(position==length,"Trailing data after RAR end");break;}
            }
            require(main&&end,"RAR archive is incomplete");
            return needsNative;
    }

    private static ArchiveOptions archiveOptions(){
        return ArchiveOptions.builder().maxDictionarySize(32L*1024*1024).build();
    }
    private static Archive localArchive(File source)throws Exception{
        preflight(source);
        return new Archive(source,archiveOptions());
    }
    static Archive extractionArchive(File source,java.util.function.BooleanSupplier cancelled)throws Exception{
        require(source.isFile()&&source.length()>7,"RAR original unavailable");
        SeekableReadOnlyByteChannel channel=new FileVolume(null,source).getChannel();
        try{preflight(channel,source.length(),true,cancelled);}finally{channel.close();}
        return new Archive(source,archiveOptions());
    }
    private static final class Decoder {
        final Archive legacy;final NexusNativeRar nativeRar;
        Decoder(Archive archive,NexusNativeRar nativeRar){legacy=archive;this.nativeRar=nativeRar;}
    }
    private static Decoder decoder(SeekableReadOnlyByteChannel channel,long size)throws Exception{
        try{
            require(size>7&&size<=MAX_ARCHIVE,"RAR original exceeds reader budget");
            int generation=NexusNativeRar.generation(channel,size);
            if(generation==5)return new Decoder(null,new NexusNativeRar(channel,size,5,MAX_ENTRIES,MAX_EXPANDED,()->false));
            try{
                preflight(channel,size);channel.setPosition(0);
            }catch(IOException legacyRejected){
                if(Thread.currentThread().isInterrupted()||!nativeRar4Eligible(channel,size,false,()->false))throw legacyRejected;
                channel.setPosition(0);
                return new Decoder(null,new NexusNativeRar(channel,size,4,MAX_ENTRIES,MAX_EXPANDED,()->false));
            }
            Archive legacy=new Archive((archive,previous)->previous!=null?null:new Volume(){
                @Override public SeekableReadOnlyByteChannel getChannel(){return channel;}
                @Override public long getLength(){return size;}
                @Override public Archive getArchive(){return archive;}
            },archiveOptions());
            return new Decoder(legacy,null);
        }catch(Exception|LinkageError failure){try{channel.close();}catch(IOException close){failure.addSuppressed(close);}throw failure;}
    }
    private static Decoder localDecoder(File source)throws Exception{
        require(source.isFile(),"RAR original unavailable");
        return decoder(new FileVolume(null,source).getChannel(),source.length());
    }
    public NexusRarBook(File source)throws Exception{this(localDecoder(source));}

    public static NexusRarBook scopedCloud(Context context,Uri source)throws Exception{
        return scopedCloud(context,source,Long.MAX_VALUE);
    }
    public static NexusRarBook scopedCloudCover(Context context,Uri source)throws Exception{
        return scopedCloud(context,source,24L*1024*1024);
    }
    private static NexusRarBook scopedCloud(Context context,Uri source,long budget)throws Exception{
        FgTeraboxDocumentsProvider.ScopedFile file=FgTeraboxDocumentsProvider.scopedFile(source);
        FgTeraboxClient client=FgTeraboxClient.forScope(context,file.scope);
        CloudChannel channel=new CloudChannel(client,file,budget,FgTeraboxDocumentsProvider.revisionForUri(source));
        return new NexusRarBook(decoder(channel,file.size));
    }

    /** Read a granted seekable Android document without a library import. */
    public static NexusRarBook scopedDocument(Context context,Uri source)throws Exception{
        if(!"content".equals(source.getScheme()))throw new IOException("A granted document URI is required");
        android.os.ParcelFileDescriptor fd=context.getContentResolver().openFileDescriptor(source,"r");
        if(fd==null)throw new IOException("Document unavailable");
        DescriptorChannel channel=new DescriptorChannel(fd);
        try{return new NexusRarBook(decoder(channel,channel.size()));}
        catch(Exception failure){try{channel.close();}catch(IOException close){failure.addSuppressed(close);}throw failure;}
    }
    private static final class DescriptorChannel implements SeekableReadOnlyByteChannel{
        private final android.os.ParcelFileDescriptor.AutoCloseInputStream input;
        private final java.nio.channels.FileChannel channel;
        DescriptorChannel(android.os.ParcelFileDescriptor fd){
            input=new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd);channel=input.getChannel();
        }
        long size()throws IOException{return channel.size();}
        @Override public long getPosition()throws IOException{return channel.position();}
        @Override public void setPosition(long pos)throws IOException{
            if(pos<0||pos>size())throw new IOException("RAR seek outside document");
            channel.position(pos);
        }
        @Override public int read()throws IOException{
            byte[] one=new byte[1];return read(one,0,1)<0?-1:one[0]&255;
        }
        @Override public int read(byte[] out,int offset,int length)throws IOException{
            if(offset<0||length<0||offset>out.length-length)throw new IndexOutOfBoundsException();
            if(length==0)return 0;
            java.nio.ByteBuffer target=java.nio.ByteBuffer.wrap(out,offset,length);
            int total=0;
            while(target.hasRemaining()){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("RAR read cancelled");
                int n=channel.read(target);
                if(n<0)break;
                if(n==0)throw new IOException("Incomplete RAR read");
                total+=n;
            }
            return total==0?-1:total;
        }
        @Override public int readFully(byte[] out,int length)throws IOException{
            return read(out,0,length)==length?length:-1;
        }
        @Override public void close()throws IOException{input.close();}
    }
    /** Exact selected range-backed archive directory access. The caller
     * qualifies the source before opening and again after reading metadata.
     * No full local original is created simply to inspect member names. */
    static SeekableReadOnlyByteChannel inspectionChannel(FgTeraboxClient client,
            FgTeraboxDocumentsProvider.ScopedFile file,
            com.openlocal.office.core.FgCloudRevision.Selection revision,
            java.util.function.BooleanSupplier stop){
        return new CloudChannel(client,file,Long.MAX_VALUE,revision,stop);
    }

    /** Legacy RAR4 still uses the established Junrar decoder and complete
     * preflight, now against selected ranges rather than a staged File. */
    static Archive rangeExtractionArchive(SeekableReadOnlyByteChannel channel,long size,
            java.util.function.BooleanSupplier stop)throws Exception{
        preflight(channel,size,true,stop);channel.setPosition(0);
        return new Archive((archive,previous)->previous!=null?null:new Volume(){
            @Override public SeekableReadOnlyByteChannel getChannel(){return channel;}
            @Override public long getLength(){return size;}
            @Override public Archive getArchive(){return archive;}
        },archiveOptions());
    }

    private static final class CloudChannel implements SeekableReadOnlyByteChannel {
        private static final int BLOCK=256*1024;
        private final FgTeraboxClient client;
        private final FgTeraboxDocumentsProvider.ScopedFile file;
        private final Map<Long,byte[]> blocks=new LinkedHashMap<Long,byte[]>(8,0.75f,true){
            @Override protected boolean removeEldestEntry(Map.Entry<Long,byte[]> eldest){return size()>8;}
        };
        private long position,received;
        private final long budget;
        private final com.openlocal.office.core.FgCloudRevision.Selection revision;
        private final java.util.function.BooleanSupplier stop;
        private boolean closed;

        private CloudChannel(FgTeraboxClient client,FgTeraboxDocumentsProvider.ScopedFile file,long budget,
                com.openlocal.office.core.FgCloudRevision.Selection revision){
            this(client,file,budget,revision,()->false);
        }
        private CloudChannel(FgTeraboxClient client,FgTeraboxDocumentsProvider.ScopedFile file,long budget,
                com.openlocal.office.core.FgCloudRevision.Selection revision,java.util.function.BooleanSupplier stop){
            this.client=client;
            this.file=file;this.budget=budget;this.revision=revision;this.stop=stop;
        }
        private byte[] block(long offset)throws IOException{
            if(closed||stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("RAR read cancelled");
            client.requireScope(file.scope);
            byte[] cached=blocks.get(offset);
            if(cached!=null)return cached;
            int expected=(int)Math.min(BLOCK,file.size-offset);
            if(expected<=0||expected>budget-received)throw new IOException("Selective RAR read budget exceeded");
            try{
                byte[] bytes=client.readRange(file.path,offset,expected,file.size,revision);
                received+=bytes.length;
                if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Archive read cancelled");
                client.requireScope(file.scope);
                if(bytes.length!=expected)throw new EOFException("Incomplete RAR byte range");
                blocks.put(offset,bytes);
                return bytes;
            }catch(IOException failure){throw failure;}
            catch(Exception failure){throw new IOException("Could not read the cloud archive",failure);}
        }
        @Override public long getPosition(){return position;}
        @Override public void setPosition(long pos)throws IOException{
            if(pos<0||pos>file.size)throw new IOException("RAR seek outside original");
            position=pos;
        }
        @Override public int read()throws IOException{
            if(position==file.size)return -1;
            long start=position/BLOCK*BLOCK;
            int value=block(start)[(int)(position-start)]&255;
            position++;
            return value;
        }
        @Override public int read(byte[] output,int offset,int length)throws IOException{
            if(offset<0||length<0||offset>output.length-length)throw new IndexOutOfBoundsException();
            if(length==0)return 0;
            if(position==file.size)return -1;
            int total=(int)Math.min(length,file.size-position),written=0;
            while(written<total){
                long start=position/BLOCK*BLOCK;
                byte[] bytes=block(start);
                int index=(int)(position-start);
                int count=Math.min(bytes.length-index,total-written);
                System.arraycopy(bytes,index,output,offset+written,count);
                written+=count;position+=count;
            }
            return written;
        }
        @Override public int readFully(byte[] output,int length)throws IOException{return read(output,0,length)==length?length:-1;}
        @Override public void close(){closed=true;blocks.clear();}
    }

    private NexusRarBook(Decoder opened)throws Exception{
        archive=opened.legacy;nativeRar=opened.nativeRar;
        if(nativeRar!=null){
            try{
                for(NexusNativeRar.Entry entry:nativeRar.entries){
                    String mime=imageMime(entry.path);
                    if(mime!=null){
                        require(entry.size>0&&entry.size<=MAX_PAGE,"Comic page exceeds limits");
                        pages.add(new Page(entry,mime));
                    }
                }
                require(!pages.isEmpty(),"RAR contains no supported comic pages");
                pages.sort((a,b)->BookArchive.compareNatural(a.name,b.name));
                return;
            }catch(Exception e){try{nativeRar.close();}catch(IOException close){e.addSuppressed(close);}throw e;}
        }
        try{
            require(archive.getMainHeader()!=null&&!archive.getMainHeader().isMultiVolume()
                &&!archive.getMainHeader().isSolid()&&!archive.isPasswordProtected(),"Encrypted, multipart or solid RAR unsupported");
            List<FileHeader> headers=archive.getFileHeaders();
            require(!headers.isEmpty()&&headers.size()<=MAX_ENTRIES,"RAR entry count unsupported");
            Set<String> names=new HashSet<>();
            long expanded=0;
            for(FileHeader h:headers){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("RAR opening cancelled");
                String name=safeName(h.getFileName());
                require(names.add(name.toLowerCase(Locale.ROOT)),"Duplicate archive member");
                require(!h.isEncrypted()&&!h.isSplitBefore()&&!h.isSplitAfter()&&!h.isSolid()
                    &&h.getRedirection()==null,"Unsupported archive member");
                if(h.getHostOS()==HostSystem.unix){
                    int kind=h.getFileAttr()&0170000;
                    require(kind==0||kind==0100000||kind==0040000,"Special archive member unsupported");
                }
                if(h.isDirectory())continue;
                long bytes=h.getFullUnpackSize(),packed=h.getFullPackSize();
                require(bytes>=0&&bytes<=MAX_EXPANDED-expanded&&packed>=0,"RAR expanded size unsupported");
                expanded+=bytes;
                String mime=imageMime(name);
                if(mime!=null){
                    require(bytes>0&&bytes<=MAX_PAGE&&bytes<=Math.max(1024L*1024,Math.min(packed,MAX_ARCHIVE)*200),"Comic page exceeds limits");
                    pages.add(new Page(h,name,mime));
                }
            }
            require(!pages.isEmpty(),"RAR contains no supported comic pages");
            pages.sort((a,b)->BookArchive.compareNatural(a.name,b.name));
        }catch(Exception e){try{archive.close();}catch(Exception ignored){}throw e;}
    }
    public int count(){return pages.size();}
    public String mime(int index){return pages.get(index).mime;}
    public String name(int index){return pages.get(index).name;}
    public int coverIndex(){
        for(int i=0;i<pages.size();i++){
            String base=pages.get(i).name.substring(pages.get(i).name.lastIndexOf('/')+1)
                .toLowerCase(Locale.ROOT);
            String stem=base.substring(0,base.lastIndexOf('.'));
            if(stem.equals("cover")||stem.startsWith("cover-")||stem.startsWith("cover_")||stem.startsWith("cover "))return i;
        }
        return 0;
    }
    public synchronized byte[] page(int index)throws Exception{
        require(!closed&&index>=0&&index<pages.size(),"Comic page unavailable");
        Page page=pages.get(index);long expected=page.nativeEntry!=null?page.nativeEntry.size:page.header.getFullUnpackSize();
        ByteArrayOutputStream bytes=new ByteArrayOutputStream((int)Math.min(expected,65536));
        CRC32 crc=new CRC32();
        OutputStream bounded=new OutputStream(){
            @Override public void write(int b)throws IOException{
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Page read cancelled");
                require(bytes.size()<expected,"RAR expanded beyond declared page length");
                bytes.write(b);crc.update(b);
            }
            @Override public void write(byte[] b,int offset,int size)throws IOException{
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Page read cancelled");
                require(size>=0&&size<=expected-bytes.size(),"RAR expanded beyond declared page length");
                bytes.write(b,offset,size);crc.update(b,offset,size);
            }
        };
        if(nativeRar!=null)nativeRar.read(page.nativeEntry,bounded,()->false);
        else archive.extractFile(page.header,bounded);
        require(bytes.size()==expected&&(nativeRar!=null||crc.getValue()==Integer.toUnsignedLong(page.header.getFileCRC())),"Comic page CRC or length mismatch");
        return bytes.toByteArray();
    }
    @Override public synchronized void close()throws IOException{
        if(!closed){closed=true;if(nativeRar!=null)nativeRar.close();else archive.close();}
    }
}

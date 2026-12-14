package com.asterion.nexus;

import com.github.junrar.io.SeekableReadOnlyByteChannel;
import me.zhanghai.android.libarchive.Archive;
import me.zhanghai.android.libarchive.ArchiveEntry;
import me.zhanghai.android.libarchive.ArchiveException;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Actual libarchive RAR and 7z decoder, over the same bounded seekable source used
 * by the existing RAR4 reader. No archive path is passed to the OS as an
 * extraction destination; no native extraction-to-directory API is used.
 * Archive CRC validation is performed by libarchive while decoding data.
 * Independent member SHA-256 is generated and retained by the existing
 * extraction transaction. The native entry API does not expose a stored CRC. */
final class NexusNativeRar implements Closeable {
    static final long NATIVE_CHECKSUM=-1L;
    static final class Entry {
        final int ordinal;
        final String path;
        final long size;
        final boolean directory;
        Entry(int ordinal,String path,long size,boolean directory){
            this.ordinal=ordinal;this.path=path;this.size=size;this.directory=directory;
        }
    }
    private final SeekableReadOnlyByteChannel channel;
    private final long length;
    private final int version;
    private final long expansionLimit;
    private final BooleanSupplier stop;
    private final Set<Entry> admitted=Collections.newSetFromMap(new IdentityHashMap<>());
    final List<Entry> entries;
    final List<String> directories;
    final long expanded;
    private boolean closed;
    private static void require(boolean valid,String message)throws IOException{if(!valid)throw new IOException(message);}
    private static void active(BooleanSupplier stop)throws IOException{
        if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("RAR decoding cancelled");
    }
    static int generation(SeekableReadOnlyByteChannel source,long length)throws IOException{
        source.setPosition(0);
        byte[] sig=new byte[8];
        int n=(int)Math.min(sig.length,length);
        try{
            require(n>=7&&source.readFully(sig,n)==n,"Truncated RAR signature");
            return generation(sig,n);
        }finally{source.setPosition(0);}
    }
    static int generation(byte[] sig,int count)throws IOException{
        require(count>=7&&sig[0]==0x52&&sig[1]==0x61&&sig[2]==0x72&&sig[3]==0x21&&sig[4]==0x1a&&sig[5]==0x07,"Invalid RAR signature");
        if(sig[6]==0)return 4;
        if(sig[6]==1&&count>=8&&sig[7]==0)return 5;
        throw new IOException("Unknown RAR signature");
    }
    static long expandedLimit(long sourceBytes,long callerLimit){
        long ratio=sourceBytes>Long.MAX_VALUE/200?Long.MAX_VALUE:sourceBytes*200;
        return Math.min(callerLimit,Math.max(1024L*1024,ratio));
    }
    private final class Handle implements Closeable {
        final long pointer;
        final byte[] input=new byte[64*1024];
        final ByteBuffer direct=ByteBuffer.allocateDirect(input.length);
        final BooleanSupplier cancelled;
        Handle(BooleanSupplier cancelled)throws IOException{
            this.cancelled=cancelled;
            active(cancelled);channel.setPosition(0);
            long a;
            try{a=Archive.readNew();}
            catch(LinkageError failure){throw new IOException("Native RAR decoder is unavailable",failure);}
            try{
                Archive.readSupportFilterNone(a);
                if(version==7)Archive.readSupportFormat7zip(a);
                else if(version==5)Archive.readSupportFormatRar5(a);
                else Archive.readSupportFormatRar(a);
                Archive.readSetCallbackData(a,channel);
                Archive.<SeekableReadOnlyByteChannel>readSetReadCallback(a,(archive,source)->{
                    try{
                        active(cancelled);
                        long remaining=length-source.getPosition();
                        if(remaining==0)return null;
                        require(remaining>0,"Archive seek outside source");
                        int n=source.read(input,0,(int)Math.min(input.length,remaining));
                        require(n>0&&n<=remaining,"Truncated archive source");
                        direct.clear();direct.put(input,0,n);direct.flip();return direct;
                    }catch(IOException e){throw new ArchiveException(Archive.ERRNO_FATAL,"RAR source read failed",e);}
                });
                Archive.<SeekableReadOnlyByteChannel>readSetSkipCallback(a,(archive,source,count)->{
                    try{
                        active(cancelled);long position=source.getPosition();
                        require(count>=0&&position>=0&&position<=length,"Invalid RAR skip");
                        long skip=Math.min(count,length-position);
                        source.setPosition(position+skip);return skip;
                    }catch(IOException e){throw new ArchiveException(Archive.ERRNO_FATAL,"RAR source skip failed",e);}
                });
                Archive.<SeekableReadOnlyByteChannel>readSetSeekCallback(a,(archive,source,offset,whence)->{
                    try{
                        active(cancelled);
                        long origin=whence==0?0:whence==1?source.getPosition():whence==2?length:-1;
                        require(origin>=0,"Invalid RAR seek");
                        long target=Math.addExact(origin,offset);
                        require(target>=0&&target<=length,"RAR seek outside original");
                        source.setPosition(target);return target;
                    }catch(IOException|ArithmeticException e){throw new ArchiveException(Archive.ERRNO_FATAL,"RAR source seek failed",e);}
                });
                Archive.readOpen1(a);
                pointer=a;
            }catch(IOException|RuntimeException|LinkageError failure){
                try{Archive.free(a);}catch(IOException close){failure.addSuppressed(close);}
                if(failure instanceof LinkageError)throw new IOException("Native RAR decoder is unavailable",failure);
                throw failure;
            }
        }
        long next()throws IOException{
            active(cancelled);
            long value=Archive.readNextHeader(pointer);
            int kind=Archive.format(pointer)&Archive.FORMAT_BASE_MASK;
            int expected=version==7?Archive.FORMAT_7ZIP:version==5?Archive.FORMAT_RAR_V5:Archive.FORMAT_RAR;
            require(kind==expected,"Unexpected archive decoder format");
            require(Archive.readHasEncryptedEntries(pointer)<=0,"Encrypted archive requires a compatible authenticated decoder");
            return value;
        }
        @Override public void close()throws IOException{Archive.free(pointer);}
    }
    private static Entry entry(long handle,int ordinal)throws IOException{
        require(!ArchiveEntry.isEncrypted(handle),"Encrypted archive member");
        int kind=ArchiveEntry.filetype(handle);
        require(kind==ArchiveEntry.AE_IFREG||kind==ArchiveEntry.AE_IFDIR,"RAR special or linked member unsupported");
        require(!ArchiveEntry.hardlinkIsSet(handle)&&ArchiveEntry.symlink(handle)==null,"RAR redirected member unsupported");
        String raw=ArchiveEntry.pathnameUtf8(handle);
        if(raw==null){
            byte[] name=ArchiveEntry.pathname(handle);
            require(name!=null,"Missing RAR member path");
            raw=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(name)).toString();
        }
        boolean folder=kind==ArchiveEntry.AE_IFDIR;
        String path=NexusZipExtraction.safePath(raw.replace('\\','/'),folder);
        require(ArchiveEntry.sizeIsSet(handle)||folder,"RAR member extent unavailable");
        long size=ArchiveEntry.size(handle);
        require(size>=0&&(!folder||size==0),"Invalid RAR member extent");
        return new Entry(ordinal,path,size,folder);
    }
    private static long vint(InputStream input,int maxBytes,java.util.zip.CRC32 crc)throws IOException{
        long n=0;
        for(int i=0;i<maxBytes;i++){
            int b=input.read();require(b>=0,"Truncated RAR5 variable integer");
            if(crc!=null)crc.update(b);
            require(i<9,"RAR5 integer exceeds signed extent");
            n|=(long)(b&127)<<(7*i);
            if((b&128)==0)return n;
        }
        throw new IOException("RAR5 variable integer is too long");
    }
    /** Validate physical block boundaries and header checksums independently
     * of the native decoder's interpretation. Never credit a partial volume
     * or truncated archive simply because the decoder reports EOF.
     * Format reference: https://www.rarlab.com/technote.htm */
    static int preflight5(SeekableReadOnlyByteChannel source,long length,int maxEntries,BooleanSupplier stop)throws IOException{
        require(generation(source,length)==5,"RAR5 signature required");
        InputStream input=new InputStream(){
            @Override public int read()throws IOException{return source.read();}
            @Override public int read(byte[] b,int off,int len)throws IOException{return source.read(b,off,len);}
        };
        long position=8,metadata=0;
        int blocks=0,files=0;
        boolean main=false;
        while(position<length){
            active(stop);
            require(++blocks<=maxEntries*4L+2&&length-position>=7,"RAR5 block extent exceeded");
            source.setPosition(position);
            long expected=0;
            for(int j=0;j<4;j++){
                int b=input.read();require(b>=0,"Truncated RAR5 header CRC");expected|=(long)b<<(8*j);
            }
            java.util.zip.CRC32 crc=new java.util.zip.CRC32();
            long headerSize=vint(input,3,crc);
            long start=source.getPosition();
            require(headerSize>=2&&headerSize<=length-start&&headerSize<=2L*1024*1024,"Invalid RAR5 header size");
            metadata+=headerSize;require(metadata<=120L*1024*1024,"RAR5 metadata budget exceeded");
            byte[] header=new byte[(int)headerSize];
            require(source.readFully(header,header.length)==header.length,"Truncated RAR5 header");
            crc.update(header);require(crc.getValue()==expected,"RAR5 header CRC mismatch");
            ByteArrayInputStream fields=new ByteArrayInputStream(header);
            long type=vint(fields,9,null),flags=vint(fields,9,null);
            require((flags&0x18)==0,"Multipart RAR5 requires every volume");
            long extra=(flags&1)!=0?vint(fields,9,null):0;
            long packed=(flags&2)!=0?vint(fields,9,null):0;
            require(extra<=fields.available()&&packed<=length-start-headerSize,"RAR5 block exceeds original");
            require(type!=4,"Encrypted RAR5 headers require a compatible authenticated decoder");
            int body=fields.available()-(int)extra;
            byte[] prefix=new byte[body];
            require(fields.read(prefix,0,body)==body,"Truncated RAR5 fields");
            ByteArrayInputStream specific=new ByteArrayInputStream(prefix);
            if(!main){
                require(type==1&&packed==0,"RAR5 main header missing");
                long archiveFlags=vint(specific,9,null);
                require((archiveFlags&3)==0,"Multipart RAR5 requires every volume");
                main=true;
            }else if(type==2){
                require(++files<=maxEntries,"RAR5 file count exceeded");
                long fileFlags=vint(specific,9,null);
                require((fileFlags&8)==0,"RAR5 member extent is unknown");
            }else if(type==5){
                require(packed==0&&(vint(specific,9,null)&1)==0,"RAR5 is missing the next volume");
                source.setPosition(0);
                return files;
            }else{
                require(type==3||(type>5&&(flags&4)!=0),"Unexpected RAR5 block type");
            }
            position=start+headerSize+packed;
        }
        throw new EOFException("RAR5 end header missing");
    }

    NexusNativeRar(SeekableReadOnlyByteChannel channel,long length,int version,int maxEntries,
                   long maxExpanded,BooleanSupplier stop)throws IOException{
        this.channel=channel;this.length=length;this.version=version;this.stop=stop;
        expansionLimit=expandedLimit(length,maxExpanded);
        require(version==4||version==5||version==7,"Unsupported native archive generation");
        ArrayList<Entry> found=new ArrayList<>();
        Set<String> explicit=new HashSet<>(),leaves=new HashSet<>();
        Map<String,String> dirs=new LinkedHashMap<>();
        long total=0;int ordinal=0;
        try{
            int expectedEntries=version==5?preflight5(channel,length,maxEntries,stop):-1;
            try(Handle h=new Handle(stop)){
            for(long raw;(raw=h.next())!=0;){
                active(stop);require(++ordinal<=maxEntries,"RAR entry count exceeded");
                Entry member=entry(raw,ordinal);
                String path=member.path,key=NexusZipExtraction.collisionKey(path);
                require(explicit.add(key),"Duplicate or colliding RAR member");
                for(int slash=path.indexOf('/');slash>=0;slash=path.indexOf('/',slash+1)){
                    String parent=path.substring(0,slash);
                    require(!leaves.contains(NexusZipExtraction.collisionKey(parent)),"RAR file/directory collision");
                    NexusZipExtraction.recordDirectory(dirs,parent);
                }
                if(member.directory){
                    require(!leaves.contains(key),"RAR file/directory collision");
                    NexusZipExtraction.recordDirectory(dirs,path);
                }else{
                    require(!dirs.containsKey(key),"RAR file/directory collision");leaves.add(key);
                    require(member.size<=expansionLimit-total,"RAR expanded extent exceeded");
                    total+=member.size;found.add(member);
                }
                // On solid archives the decoder consumes required preceding
                // compressed data. It cannot treat a truncated volume as EOF.
                Archive.readDataSkip(h.pointer);
            }
            require(ordinal>0,"RAR contains no members");
            require(expectedEntries<0||expectedEntries==ordinal,"Native decoder did not enumerate every RAR5 member");
            }
        }catch(IOException|RuntimeException|LinkageError failure){
            try{channel.close();}catch(IOException close){failure.addSuppressed(close);}
            if(failure instanceof LinkageError)throw new IOException("Native RAR decoder is unavailable",failure);
            throw failure;
        }
        entries=Collections.unmodifiableList(found);
        directories=Collections.unmodifiableList(new ArrayList<>(dirs.values()));
        expanded=total;admitted.addAll(entries);
    }
    /** Reopen the same seekable source and decode the exact indexed member.
     * Solid compression requires earlier blocks, not another guessed file. */
    synchronized void read(Entry selected,OutputStream output,BooleanSupplier cancelled)throws IOException{
        require(!closed&&admitted.contains(selected),"RAR member not admitted");
        BooleanSupplier halt=()->stop.getAsBoolean()||cancelled.getAsBoolean();
        try(Handle h=new Handle(halt)){
            for(int ordinal=1;;ordinal++){
                long raw=h.next();require(raw!=0,"Selected RAR member missing");
                Entry current=entry(raw,ordinal);
                if(ordinal!=selected.ordinal){Archive.readDataSkip(h.pointer);continue;}
                require(!current.directory&&current.path.equals(selected.path)&&current.size==selected.size,
                    "Selected RAR member changed");
                ByteBuffer buffer=ByteBuffer.allocate(128*1024);
                long received=0;
                for(;;){
                    active(halt);buffer.clear();Archive.readData(h.pointer,buffer);
                    int n=buffer.position();if(n==0)break;
                    require(n>0&&n<=selected.size-received,"RAR member exceeds declared extent");
                    output.write(buffer.array(),0,n);received+=n;
                }
                require(received==selected.size,"Incomplete RAR member");
                // A CRC/decompression error is surfaced by the native read,
                // never accepted on the strength of the expected length.
                active(halt);return;
            }
        }
    }
    @Override public synchronized void close()throws IOException{
        if(!closed){closed=true;channel.close();}
    }
}

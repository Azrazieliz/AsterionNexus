package com.openlocal.office.core;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/**
 * Random-access ZIP/ZIP64 index on a SAF file descriptor.
 * No /proc/self/fd reopening, no full-file copy, no whole-archive byte array.
 * Reads ONLY EOCD + central directory before opening an image; works with a
 * 5GiB seekable file supplied by native TeraBox or local Android storage.
 */
public final class SeekableZip implements Closeable {
    private static final int LOCAL_SIG=0x04034b50, CENTRAL_SIG=0x02014b50;
    private static final int EOCD_SIG=0x06054b50, ZIP64_LOC_SIG=0x07064b50;
    private static final int ZIP64_END_SIG=0x06064b50;
    private final java.io.FileDescriptor fd;
    private final long length;
    private final int maximumEntries;
    private final long maximumDirectoryBytes;
    private final String exactMember;
    private volatile boolean closed=false;
    private final LinkedHashMap<String,Record> records=new LinkedHashMap<>();
    private final ArrayList<ZipEntry> order=new ArrayList<>();
    private static final Charset CP437=Charset.forName("IBM437");

    private static final class Record {
        String name;
        long localOffset,packed,unpacked;
        int flags,method;
        ZipEntry entry;
    }
    public SeekableZip(ParcelFileDescriptor handle) throws IOException {
        this(handle,250000,120L*1024*1024);
    }
    /** A preview can use a substantially smaller index budget than an
     * explicitly opened reader. Both use the same validated ZIP64 parser. */
    public SeekableZip(ParcelFileDescriptor handle,int maximumEntries,long maximumDirectoryBytes) throws IOException {
        this(handle,maximumEntries,maximumDirectoryBytes,null);
    }
    /** A declared package member needs no in-memory catalogue of unrelated
     * entries. Scan the actual directory in bounded windows, validating the
     * complete directory and refusing duplicate selected members. */
    public static SeekableZip exactMember(ParcelFileDescriptor handle,String name)throws IOException{
        if(name==null||name.isEmpty())throw new IOException("Missing exact archive member");
        return new SeekableZip(handle,1,1,name);
    }
    private SeekableZip(ParcelFileDescriptor handle,int maximumEntries,long maximumDirectoryBytes,String exactMember)throws IOException{
        if(maximumEntries<1||maximumEntries>250000||maximumDirectoryBytes<1||
           maximumDirectoryBytes>120L*1024*1024)throw new IOException("Invalid ZIP index budget");
        this.maximumEntries=maximumEntries;
        this.maximumDirectoryBytes=maximumDirectoryBytes;
        this.exactMember=exactMember;
        fd=handle.getFileDescriptor();
        try {length=Os.lseek(fd,0L,OsConstants.SEEK_END);}
        catch(ErrnoException e){throw new IOException("This cloud provider offers a streaming-only document",e);}
        if(length<22)throw new IOException("Archive header is incomplete");
        buildIndex();
    }
    public long size(){return length;}
    public Enumeration<? extends ZipEntry> entries(){return Collections.enumeration(order);}
    public ZipEntry getEntry(String name){Record r=records.get(name);return r==null?null:r.entry;}
    public synchronized InputStream getInputStream(ZipEntry entry) throws IOException {
        return member(entry,false);
    }
    /** Word projections and the full editable package must address the same
     * named member, even when a document has contradictory ZIP headers. */
    public synchronized InputStream officeMember(ZipEntry entry)throws IOException{
        return member(entry,true);
    }
    private InputStream member(ZipEntry entry,boolean office) throws IOException {
        if(closed)throw new IOException("Archive was replaced; open the selected book again");
        if(entry==null)throw new FileNotFoundException("Archive entry not found");
        Record r=records.get(entry.getName());
        if(r==null)throw new FileNotFoundException(entry.getName());
        if((r.flags&1)!=0)throw new IOException("Encrypted archive entry is unsupported");
        if(r.method!=0&&r.method!=8)throw new IOException("Unsupported ZIP compression: "+r.method);
        if(r.packed<0||r.unpacked<0)throw new IOException("Invalid entry length");
        // Each WebView image owns a duplicate OS descriptor. Closing the book
        // while an image is still decoding cannot interrupt pread64.
        // The duplicate is independently released by the returned stream.
        final java.io.FileDescriptor memberFd;
        try{memberFd=Os.dup(fd);}
        catch(ErrnoException issue){throw new IOException("Cannot retain archive member",issue);}
        try{
            byte[] h=readFrom(memberFd,r.localOffset,30);
            if(u32(h,0)!=LOCAL_SIG)throw new IOException("ZIP local header mismatch");
            if(office){
                byte[] name=readFrom(memberFd,r.localOffset+30,u16(h,26));
                Charset charset=(r.flags&0x800)!=0?StandardCharsets.UTF_8:CP437;
                if(r.flags!=u16(h,6)||r.method!=u16(h,8)||
                    !Arrays.equals(r.name.getBytes(charset),name)||
                    ((r.flags&8)==0&&(r.entry.getCrc()!=u32(h,14)||
                      (u32(h,18)!=0xffffffffL&&r.packed!=u32(h,18))||
                      (u32(h,22)!=0xffffffffL&&r.unpacked!=u32(h,22)))))
                    throw new IOException("Word local header differs from directory");
            }
            long data=r.localOffset+30+u16(h,26)+u16(h,28);
            if(data<0||r.packed>length-data)throw new IOException("ZIP member is incomplete");
            InputStream packed=new RangeStream(memberFd,data,r.packed);
            if(r.method==0)return packed;
            // The caller supplies raw DEFLATE, so it also owns the
            // inflater. Do not retain native buffers for thousands of pages
            // until the VM eventually finalizes each stream.
            final Inflater decoder=new Inflater(true);
            return new InflaterInputStream(packed,decoder,64*1024){
                private boolean released;
                @Override public synchronized void close() throws IOException{
                    if(released)return;
                    released=true;
                    try{super.close();}finally{decoder.end();}
                }
            };
        }catch(IOException|RuntimeException failure){
            try{Os.close(memberFd);}catch(ErrnoException ignored){}
            throw failure;
        }
    }
    private byte[] read(long off,int n) throws IOException {
        return readFrom(fd,off,n);
    }
    private byte[] readFrom(java.io.FileDescriptor source,long off,int n) throws IOException {
        if(off<0||n<0||off>length||n>length-off)throw new EOFException("ZIP exceeds available bytes");
        byte[] b=new byte[n];
        fill(source,off,b,n);
        return b;
    }
    private static void checkInterrupted() throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Opening this archive was cancelled");
    }
    private static void fill(java.io.FileDescriptor source,long off,byte[] b,int n) throws IOException{
        int total=0;
        while(total<n){
            checkInterrupted();
            final int got;
            try{got=Os.pread(source,b,total,n-total,off+total);}
            catch(ErrnoException e){throw new IOException("Cannot seek inside this document provider",e);}
            if(got<=0)throw new EOFException("ZIP entry was truncated");
            total+=got;
        }
    }

    /** Fetch adjacent ranges, not a byte array the size of the central
     * directory or a provider round trip per field. Neither read nor skip
     * owns the descriptor. Handles fields split over window boundaries. */
    private final class Directory {
        final long start;
        final long size;
        final byte[] window;
        long pos,base,limit;
        Directory(long start,long size,long budget){
            this.start=start;
            this.size=size;
            long target=Math.max(64L*1024,Math.min(1024L*1024,budget/32));
            window=new byte[(int)Math.min(size,target)];
        }
        void requireBytes(int count) throws IOException{
            if(count<0||count>size-pos)throw new EOFException("ZIP index member exceeds directory");
        }
        void skip(int count) throws IOException{
            requireBytes(count);
            pos+=count;
        }
        void take(byte[] out) throws IOException{
            requireBytes(out.length);
            int copied=0;
            while(copied<out.length){
                if(pos>=limit){
                    base=pos;
                    limit=base+Math.min(window.length,size-base);
                    fill(fd,start+base,window,(int)(limit-base));
                }
                int n=(int)Math.min(limit-pos,out.length-copied);
                System.arraycopy(window,(int)(pos-base),out,copied,n);
                pos+=n;
                copied+=n;
            }
        }
    }

    private static int u16(byte[] b,int at){
        return (b[at]&255)|((b[at+1]&255)<<8);
    }
    private static long u32(byte[] b,int at){
        return (b[at]&255L)|((b[at+1]&255L)<<8)|((b[at+2]&255L)<<16)|((b[at+3]&255L)<<24);
    }
    private static long u64(byte[] b,int at) throws IOException {
        long low=u32(b,at),high=u32(b,at+4);
        if(high>0x7fffffffL)throw new IOException("ZIP64 value is larger than supported");
        return (high<<32)|low;
    }
    private void buildIndex() throws IOException {
        int tailSize=(int)Math.min(length,22+65535);
        long tailStart=length-tailSize;
        byte[] tail=read(tailStart,tailSize);
        int end=-1;
        // EOCD ZIP comment length must agree with the physical end.
        for(int i=tailSize-22;i>=0;i--){
            if(u32(tail,i)==EOCD_SIG&&i+22+u16(tail,i+20)==tailSize){end=i;break;}
        }
        if(end<0)throw new IOException("ZIP central directory not found; cloud download may be incomplete");
        if(exactMember!=null&&(u16(tail,end+4)!=0||u16(tail,end+6)!=0||u16(tail,end+8)!=u16(tail,end+10)))
            throw new IOException("Incomplete multipart archive directory");
        long entries=u16(tail,end+10),dirSize=u32(tail,end+12),dirOffset=u32(tail,end+16);
        if(entries==65535||dirSize==0xffffffffL||dirOffset==0xffffffffL){
            long locOffset=tailStart+end-20;
            byte[] locator=read(locOffset,20);
            if(u32(locator,0)!=ZIP64_LOC_SIG)throw new IOException("Missing ZIP64 locator");
            byte[] zip64=read(u64(locator,8),56);
            if(u32(zip64,0)!=ZIP64_END_SIG)throw new IOException("Missing ZIP64 directory");
            if(exactMember!=null&&(u32(zip64,16)!=0||u32(zip64,20)!=0||u64(zip64,24)!=u64(zip64,32)))
                throw new IOException("Incomplete multipart ZIP64 directory");
            entries=u64(zip64,32);dirSize=u64(zip64,40);dirOffset=u64(zip64,48);
        }
        if(exactMember==null&&(entries>maximumEntries||dirSize>maximumDirectoryBytes))
            throw new IOException("Archive index exceeds supported safety limits");
        if(dirOffset<0||dirSize<0||dirOffset>length||dirSize>length-dirOffset)
            throw new IOException("Archive central directory is incomplete");
        if(entries>dirSize/46)throw new IOException("Truncated ZIP central header");
        // Account for the retained records, member map, decoded names and
        // Reader ordering lists. Leave at least half the current headroom
        // free for parsing the spine, page decoding and other active work.
        Runtime vm=Runtime.getRuntime();
        long budget=Math.max(0L,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))/2;
        long retained=exactMember==null?entries*448L:448L;
        String lowMemory="Not enough memory to index this book. Close other pages and reopen it.";
        if(retained+256L*1024>budget)throw new IOException(lowMemory);
        Directory directory=new Directory(dirOffset,dirSize,budget);
        retained+=directory.window.length;
        byte[] header=new byte[46];
        for(long i=0;i<entries;i++){
            checkInterrupted();
            directory.take(header);
            if(u32(header,0)!=CENTRAL_SIG)throw new IOException("Damaged ZIP central directory");
            int flags=u16(header,8),method=u16(header,10);
            long packed=u32(header,20),unpacked=u32(header,24),local=u32(header,42);
            int nameLength=u16(header,28),extraLength=u16(header,30),commentLength=u16(header,32);
            directory.requireBytes(nameLength+extraLength+commentLength);
            if(nameLength==0)throw new IOException("Empty ZIP member name");
            if(exactMember==null)retained+=2L*nameLength;
            if(retained+2L*nameLength>budget)throw new IOException(lowMemory);
            byte[] nameBytes=new byte[nameLength];
            directory.take(nameBytes);
            String name=new String(nameBytes,(flags&0x800)!=0?StandardCharsets.UTF_8:CP437);
            if(name.indexOf('\0')>=0||name.contains("\\")||name.startsWith("/")||
               name.equals("..")||name.startsWith("../")||name.contains("/../"))
                throw new IOException("Invalid archive path");
            if(packed==0xffffffffL||unpacked==0xffffffffL||local==0xffffffffL){
                byte[] extras=new byte[extraLength];
                directory.take(extras);
                int cursor=0; boolean resolved=false;
                while(cursor+4<=extras.length){
                    int id=u16(extras,cursor),size=u16(extras,cursor+2);
                    cursor+=4;
                    if(cursor+size>extras.length)throw new IOException("Broken ZIP extra field");
                    if(id==1){
                        int t=cursor,stop=cursor+size;
                        if(unpacked==0xffffffffL){if(t+8>stop)throw new IOException("ZIP64 size missing");unpacked=u64(extras,t);t+=8;}
                        if(packed==0xffffffffL){if(t+8>stop)throw new IOException("ZIP64 size missing");packed=u64(extras,t);t+=8;}
                        if(local==0xffffffffL){if(t+8>stop)throw new IOException("ZIP64 offset missing");local=u64(extras,t);}
                        resolved=true;break;
                    }
                    cursor+=size;
                }
                if(!resolved)throw new IOException("Missing ZIP64 member metadata");
            }else directory.skip(extraLength);
            directory.skip(commentLength);
            if(local<0||local>=length||packed<0||unpacked<0)
                throw new IOException("Invalid ZIP member offsets");
            if(method==ZipEntry.STORED&&packed!=unpacked&&(flags&1)==0)
                throw new IOException("Stored ZIP member lengths do not agree");
            if(exactMember!=null&&!exactMember.equals(name))continue;
            if(records.containsKey(name)){
                if(name.endsWith("/"))continue;
                throw new IOException("This archive has two files with the same path");
            }
            Record r=new Record();r.name=name;r.flags=flags;r.method=method;
            r.packed=packed;r.unpacked=unpacked;r.localOffset=local;
            r.entry=new ZipEntry(name);
            // Range consumers compare this entry to the fully inspected
            // original. A synthetic -1 CRC rejected every retained EPUB
            // chapter even when its bytes were unchanged.
            r.entry.setCrc(u32(header,16));
            if(method==ZipEntry.STORED||method==ZipEntry.DEFLATED)r.entry.setMethod(method);
            r.entry.setSize(unpacked);
            r.entry.setCompressedSize(packed);
            records.put(name,r);order.add(r.entry);
        }
        if(exactMember!=null&&directory.pos!=dirSize){
            // ZIP can finish its central directory with a digital signature.
            // Any other leftover directory bytes are uncertain, not absence.
            byte[] signature=new byte[6];
            directory.take(signature);
            if(u32(signature,0)!=0x05054b50L)throw new IOException("Unexpected ZIP central-directory remainder");
            directory.skip(u16(signature,4));
            if(directory.pos!=dirSize)throw new IOException("Incomplete ZIP central-directory scan");
        }
        if(exactMember==null&&records.isEmpty())throw new IOException("Archive has no files");
    }
    @Override public synchronized void close() throws IOException{closed=true; /* SAF descriptor belongs to caller */}
    private final class RangeStream extends InputStream {
        private final java.io.FileDescriptor memberFd;
        private boolean memberClosed=false;
        private long offset,remaining;
        RangeStream(java.io.FileDescriptor input,long start,long bytes){
            memberFd=input;offset=start;remaining=bytes;
        }
        @Override public synchronized void close() throws IOException {
            if(memberClosed)return;
            memberClosed=true;
            try{Os.close(memberFd);}catch(ErrnoException issue){
                throw new IOException("Could not release archive member",issue);
            }
        }
        @Override public int read() throws IOException {
            byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;
        }
        @Override public int read(byte[] buffer,int start,int len) throws IOException {
            if(memberClosed)throw new IOException("ZIP image stream is closed");
            checkInterrupted();
            if(len==0)return 0;
            if(remaining<=0)return -1;
            int n=(int)Math.min(len,remaining);
            int received=0;
            try{received=Os.pread(memberFd,buffer,start,n,offset);}
            catch(ErrnoException e){throw new IOException("Cloud file was disconnected",e);}
            if(received<=0)throw new EOFException("Incomplete ZIP member from cloud provider");
            offset+=received;remaining-=received;return received;
        }
        @Override public long skip(long amount){long n=Math.max(0,Math.min(remaining,amount));remaining-=n;offset+=n;return n;}
    }
}

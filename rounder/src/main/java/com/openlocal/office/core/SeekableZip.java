package com.openlocal.office.core;

import android.os.ParcelFileDescriptor;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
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
    private long directoryBoundary;
    private final long maximumEntries;
    private final long maximumDirectoryBytes;
    private final String exactMember;
    private final boolean measuredDirectory;
    private volatile boolean closed=false;
    private final LinkedHashMap<String,Record> records=new LinkedHashMap<>();
    private final ArrayList<ZipEntry> order=new ArrayList<>();
    private final SQLiteDatabase disk;
    private final File diskFile;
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
        this(handle,maximumEntries,maximumDirectoryBytes,null,false,null);
    }
    /** A declared package member needs no in-memory catalogue of unrelated
     * entries. Scan the actual directory in bounded windows, validating the
     * complete directory and refusing duplicate selected members. */
    public static SeekableZip exactMember(ParcelFileDescriptor handle,String name)throws IOException{
        if(name==null||name.isEmpty())throw new IOException("Missing exact archive member");
        return new SeekableZip(handle,1,1,name,true,null);
    }
    /** Full directory metadata for a model package, without extracting any
     * unrelated model, texture, document or other member. Admission uses
     * actual current heap for retained names/records and bounded windows. */
    public static SeekableZip modelPackage(ParcelFileDescriptor handle)throws IOException{
        return new SeekableZip(handle,1,1,null,true,null);
    }
    /** Ordinary archive reading uses a leased private metadata-only index. */
    public SeekableZip(ParcelFileDescriptor handle,File privateDirectoryIndex)throws IOException{
        this(handle,Long.MAX_VALUE,Long.MAX_VALUE,null,true,Objects.requireNonNull(privateDirectoryIndex));
    }
    private SeekableZip(ParcelFileDescriptor handle,long maximumEntries,long maximumDirectoryBytes,String exactMember,boolean measuredDirectory,File index)throws IOException{
        if(maximumEntries<1||maximumDirectoryBytes<1||
            !measuredDirectory&&(maximumEntries>250000||maximumDirectoryBytes>120L*1024*1024)||index!=null&&exactMember!=null)
            throw new IOException("Invalid ZIP index budget");
        this.maximumEntries=maximumEntries;this.maximumDirectoryBytes=maximumDirectoryBytes;
        this.exactMember=exactMember;this.measuredDirectory=measuredDirectory;
        fd=handle.getFileDescriptor();
        try{length=Os.lseek(fd,0L,OsConstants.SEEK_END);}
        catch(ErrnoException e){throw new IOException("This cloud provider offers a streaming-only document",e);}
        if(length<22)throw new IOException("Archive header is incomplete");
        diskFile=index;
        SQLiteDatabase opened=null;
        if(index!=null){
            try{
                requireDiskSpace(index);opened=SQLiteDatabase.openOrCreateDatabase(index,null);
                opened.execSQL("PRAGMA temp_store=FILE");opened.execSQL("PRAGMA cache_size=-4096");
                opened.execSQL("CREATE TABLE entry(id INTEGER PRIMARY KEY,name TEXT UNIQUE NOT NULL,local_off INTEGER UNIQUE NOT NULL,packed INTEGER NOT NULL,"+
                    "unpacked INTEGER NOT NULL,flags INTEGER NOT NULL,method INTEGER NOT NULL,crc INTEGER NOT NULL,"+
                    "directory INTEGER NOT NULL,image INTEGER NOT NULL,relevant INTEGER NOT NULL,sortkey BLOB NOT NULL,folded TEXT NOT NULL)");
            }catch(RuntimeException failure){if(opened!=null)opened.close();throw new IOException("Cannot open private ZIP directory index",failure);}
        }
        disk=opened;
        try{
            buildIndex();
            if(disk!=null){
                requireDiskSpace(diskFile);checkInterrupted();
                disk.execSQL("CREATE TABLE file_order(pos INTEGER PRIMARY KEY,entry INTEGER NOT NULL)");
                disk.execSQL("CREATE TABLE image_order(pos INTEGER PRIMARY KEY,entry INTEGER NOT NULL)");
                disk.execSQL("INSERT INTO file_order(entry) SELECT id FROM entry WHERE directory=0 ORDER BY sortkey,id");
                checkInterrupted();requireDiskSpace(diskFile);
                disk.execSQL("INSERT INTO image_order(entry) SELECT id FROM entry WHERE image=1 ORDER BY sortkey,id");
                checkInterrupted();
            }
        }catch(IOException|RuntimeException|OutOfMemoryError failure){if(disk!=null)disk.close();throw failure;}
    }
    private static void requireDiskSpace(File index)throws IOException{
        long free=index.getParentFile().getUsableSpace();
        if(free<=Math.max(64L*1024*1024,free/20))throw new IOException("Not enough temporary phone space for ZIP directory");
    }
    public long size(){return length;}
    public Enumeration<? extends ZipEntry> entries(){
        if(disk!=null)throw new IllegalStateException("Use the bounded archive directory pages");
        return Collections.enumeration(order);
    }
    private static Record diskRecord(Cursor c){
        Record r=new Record();r.name=c.getString(0);r.localOffset=c.getLong(1);r.packed=c.getLong(2);r.unpacked=c.getLong(3);
        r.flags=c.getInt(4);r.method=c.getInt(5);r.entry=new ZipEntry(r.name);
        r.entry.setCrc(c.getLong(6));r.entry.setSize(r.unpacked);r.entry.setCompressedSize(r.packed);
        if(r.method==ZipEntry.STORED||r.method==ZipEntry.DEFLATED)r.entry.setMethod(r.method);return r;
    }
    private Record findRecord(String name){
        if(disk==null)return records.get(name);
        try(Cursor row=disk.rawQuery("SELECT name,local_off,packed,unpacked,flags,method,crc FROM entry WHERE name=?",new String[]{name})){
            return row.moveToFirst()?diskRecord(row):null;
        }
    }
    public synchronized ZipEntry getEntry(String name){
        if(closed)return null;Record r=findRecord(name);return r==null?null:r.entry;
    }
    private long count(String table)throws IOException{
        if(disk==null||closed)throw new IOException("Archive directory unavailable");
        try(Cursor row=disk.rawQuery("SELECT count(*) FROM "+table,null)){if(!row.moveToFirst())throw new IOException("Archive directory unavailable");return row.getLong(0);}
    }
    public boolean diskBacked(){return disk!=null;}
    /** OOXML parts are local, case-unambiguous package paths. Validate from
     * the admitted disk ledger rather than allocating all member names. */
    public synchronized void validateOfficeParts()throws IOException{
        if(disk==null||closed)throw new IOException("Private package directory unavailable");
        try(Cursor row=disk.rawQuery("SELECT 1 FROM entry GROUP BY folded HAVING count(*)>1 LIMIT 1",null)){
            if(row.moveToFirst())throw new IOException("Duplicate or case-colliding workbook part");
        }
        try(Cursor row=disk.rawQuery("SELECT 1 FROM entry WHERE instr('/'||name||'/','/./')>0 OR "+
                "instr('/'||name||'/','/../')>0 LIMIT 1",null)){
            if(row.moveToFirst())throw new IOException("Unsafe workbook part");
        }
    }
    public synchronized long fileCount()throws IOException{return count("file_order");}
    public synchronized long imageCount()throws IOException{return count("image_order");}
    public synchronized long relevantCount()throws IOException{
        if(disk==null||closed)throw new IOException("Archive directory unavailable");
        try(Cursor row=disk.rawQuery("SELECT count(*) FROM entry WHERE relevant=1",null)){row.moveToFirst();return row.getLong(0);}
    }
    /** Natural numeric order for ASCII decimal filename sequences; stable
     * original directory order breaks case-insensitive ties. Other Unicode
     * characters retain their case-folded lexical order. Indexed ordinal
     * ranges avoid increasingly expensive OFFSET scans. */
    public synchronized List<ZipEntry> filePage(long start,int limit)throws IOException{
        return page("file_order",start,limit);
    }
    private static String fold(String name){return java.text.Normalizer.normalize(name,java.text.Normalizer.Form.NFC).toLowerCase(Locale.ROOT);}
    public record PathHit(long ordinal,String path,long bytes){}
    /** Search the actual local directory index, keyset paged by natural
     * file ordinal; no member contents or external service are consulted. */
    public synchronized List<PathHit> findFiles(String query,long after,int limit,android.os.CancellationSignal signal)throws IOException{
        if(disk==null||closed||query==null||query.indexOf(0)>=0||after<0||limit<1||limit>256)
            throw new IOException("Invalid ZIP path search");
        List<PathHit> hits=new ArrayList<>(limit);
        try(Cursor row=disk.rawQuery("SELECT p.pos,e.name,e.unpacked FROM file_order p JOIN entry e ON e.id=p.entry "+
            "WHERE p.pos>? AND instr(e.folded,?)>0 ORDER BY p.pos LIMIT ?",
            new String[]{Long.toString(after),fold(query),Integer.toString(limit)},signal)){
            while(row.moveToNext()){if(signal!=null)signal.throwIfCanceled();hits.add(new PathHit(row.getLong(0),row.getString(1),row.getLong(2)));}
        }
        return hits;
    }
    /** Actual immediate children, including implicit/empty folders. A
     * lexical keyset bounds the returned roster rather than walking every
     * member through Java. File ordinals remain the admitted natural index. */
    public record DirectoryHit(String name,boolean folder,long ordinal,long bytes){}
    public synchronized List<DirectoryHit> directoryPage(String prefix,String after,int limit)throws IOException{
        if(disk==null||closed||prefix==null||after==null||prefix.indexOf(0)>=0||after.indexOf(0)>=0||
            (!prefix.isEmpty()&&!prefix.endsWith("/"))||limit<1||limit>256)throw new IOException("Invalid ZIP directory page");
        disk.execSQL("CREATE INDEX IF NOT EXISTS file_order_entry ON file_order(entry)");
        String upper=prefix.isEmpty()?"":prefix.substring(0,prefix.length()-1)+"0";
        String range=prefix.isEmpty()?"e.name<>''":"e.name>=? AND e.name<? AND e.name<>?";
        ArrayList<String> args=new ArrayList<>();args.add(prefix);
        if(!prefix.isEmpty()){args.add(prefix);args.add(upper);args.add(prefix);}
        args.add(after);args.add(Integer.toString(limit));
        String sql="WITH candidates AS (SELECT substr(e.name,length(?)+1) rest,e.id,e.directory,e.unpacked "+
            "FROM entry e WHERE "+range+"), child AS (SELECT CASE WHEN instr(rest,'/')>0 THEN substr(rest,1,instr(rest,'/')) ELSE rest END name,"+
            "CASE WHEN instr(rest,'/')>0 OR directory=1 THEN 1 ELSE 0 END folder,id,unpacked FROM candidates) "+
            "SELECT name,max(folder),max(CASE WHEN folder=0 THEN f.pos ELSE 0 END),max(CASE WHEN folder=0 THEN unpacked ELSE 0 END) "+
            "FROM child LEFT JOIN file_order f ON f.entry=child.id WHERE name>? GROUP BY name ORDER BY name LIMIT ?";
        ArrayList<DirectoryHit> result=new ArrayList<>(limit);
        try(Cursor row=disk.rawQuery(sql,args.toArray(new String[0]))){
            while(row.moveToNext())result.add(new DirectoryHit(row.getString(0),row.getInt(1)!=0,row.getLong(2),row.getLong(3)));
        }
        return result;
    }
    public synchronized ZipEntry imageAt(long index)throws IOException{
        List<ZipEntry> rows=page("image_order",index,1);
        if(rows.size()!=1)throw new IOException("Image member unavailable");return rows.get(0);
    }
    public record CoverCandidate(long ordinal,ZipEntry member){}
    /** Actual reader natural ordering, with named covers queried first.
     * The page is only a working window; there is no candidate count/size
     * ceiling and no in-memory list of the archive's image roster. */
    public synchronized List<CoverCandidate> coverCandidates(long after,int limit,boolean named)throws IOException{
        if(disk==null||closed||after<0||limit<1||limit>256)throw new IOException("Invalid archive preview directory page");
        List<CoverCandidate> result=new ArrayList<>(limit);
        try(Cursor c=disk.rawQuery("SELECT e.name,e.local_off,e.packed,e.unpacked,e.flags,e.method,e.crc,p.pos FROM image_order p "+
            "JOIN entry e ON e.id=p.entry WHERE p.pos>? AND (instr(e.folded,'cover')>0)=? "+
            "AND (e.folded LIKE '%.jpg' OR e.folded LIKE '%.jpeg' OR e.folded LIKE '%.png' OR e.folded LIKE '%.webp' OR "+
            "e.folded LIKE '%.gif' OR e.folded LIKE '%.avif' OR e.folded LIKE '%.bmp') ORDER BY p.pos LIMIT ?",
            new String[]{Long.toString(after),named?"1":"0",Integer.toString(limit)})){
            while(c.moveToNext())result.add(new CoverCandidate(c.getLong(7),diskRecord(c).entry));
        }
        return result;
    }
    private List<ZipEntry> page(String table,long start,int limit)throws IOException{
        if(disk==null||closed||start<0||limit<1||limit>256)throw new IOException("Invalid archive page");
        List<ZipEntry> result=new ArrayList<>(limit);
        long end=Math.addExact(start,limit);
        try(Cursor c=disk.rawQuery("SELECT e.name,e.local_off,e.packed,e.unpacked,e.flags,e.method,e.crc FROM "+table+
            " p JOIN entry e ON e.id=p.entry WHERE p.pos>? AND p.pos<=? ORDER BY p.pos",
            new String[]{Long.toString(start),Long.toString(end)})){
            while(c.moveToNext())result.add(diskRecord(c).entry);
        }
        return result;
    }
    public synchronized InputStream getInputStream(ZipEntry entry) throws IOException {
        return member(entry,false);
    }
    /** Word projections and the full editable package must address the same
     * named member, even when a document has contradictory ZIP headers. */
    public synchronized InputStream officeMember(ZipEntry entry)throws IOException{
        return member(entry,true);
    }
    /** Exact selected member stream. Local metadata and the complete
     * uncompressed byte count/CRC are checked; a caller certifying decoded
     * pixels must finish this stream (a bounds-only probe need not). */
    public synchronized InputStream verifiedMember(ZipEntry entry)throws IOException{
        if(entry==null||entry.isDirectory()||entry.getSize()<0||entry.getCrc()<0)throw new IOException("ZIP member has no exact extent");
        // Resolve actual directory metadata, not caller-provided extent.
        Record r=findRecord(entry.getName());
        if(r==null||r.entry.isDirectory()||r.unpacked!=entry.getSize()||r.entry.getCrc()!=entry.getCrc())
            throw new IOException("ZIP member changed");
        long length=r.unpacked,expected=r.entry.getCrc();
        return new FilterInputStream(member(r.entry,true)){
            long received;final CRC32 crc=new CRC32();boolean finished;
            private void end()throws IOException{
                if(!finished){
                    if(received!=length||crc.getValue()!=expected)throw new IOException("ZIP member extent or checksum changed");
                    finished=true;
                }
            }
            @Override public int read()throws IOException{
                if(finished)return -1;int value=in.read();
                if(value<0)end();else{if(received>=length)throw new IOException("ZIP member expanded beyond its declared extent");received++;crc.update(value);}
                return value;
            }
            @Override public int read(byte[] b,int off,int n)throws IOException{
                if(n==0)return 0;if(finished)return -1;int read=in.read(b,off,n);
                if(read<0)end();else{
                    if(read==0||read>length-received)throw new IOException("Incomplete ZIP member or declared extent exceeded");
                    received+=read;crc.update(b,off,read);
                }
                return read;
            }
            @Override public long skip(long n)throws IOException{
                long remain=Math.max(0,n);byte[] buffer=new byte[(int)Math.min(65536,Math.max(1,remain))];
                while(remain>0){int read=read(buffer,0,(int)Math.min(remain,buffer.length));if(read<0)break;remain-=read;}
                return Math.max(0,n)-remain;
            }
            @Override public boolean markSupported(){return false;}
            @Override public void mark(int n){}
            @Override public void reset()throws IOException{throw new IOException("Verified ZIP stream cannot reset");}
        };
    }
    /** Reconcile the ZIP64 local size fields against the independently
     * indexed central record. A sentinel is a requirement for a real ZIP64
     * extra, not permission to ignore an omitted or contradictory extent.
     * The caller skips this check only for a legitimate streaming data
     * descriptor: its local sizes/CRC are intentionally not authoritative. */
    private static void requireLocalSizes(byte[] header,byte[] extras,Record r)throws IOException{
        long packed=u32(header,18),unpacked=u32(header,22);
        boolean packed64=packed==0xffffffffL,unpacked64=unpacked==0xffffffffL;
        if(packed64||unpacked64){
            boolean found=false;
            for(int at=0;at<extras.length;){
                if(extras.length-at<4)throw new IOException("Truncated local ZIP extra");
                int id=u16(extras,at),bytes=u16(extras,at+2);at+=4;
                if(bytes>extras.length-at)throw new IOException("Invalid local ZIP extra extent");
                if(id==1){
                    if(found)throw new IOException("Duplicate local ZIP64 extent");
                    found=true;
                    // Unlike the central-directory ZIP64 extra, a local
                    // header's size extra contains BOTH 64-bit lengths in
                    // order even when only one ordinary size is a sentinel.
                    if(bytes<16)throw new IOException("Missing local ZIP64 lengths");
                    long localUnpacked=u64(extras,at),localPacked=u64(extras,at+8);
                    if(!unpacked64&&unpacked!=localUnpacked||!packed64&&packed!=localPacked)
                        throw new IOException("Contradictory ordinary and ZIP64 local lengths");
                    unpacked=localUnpacked;packed=localPacked;
                }
                at+=bytes;
            }
            if(!found)throw new IOException("Missing local ZIP64 extra");
        }
        if(packed!=r.packed||unpacked!=r.unpacked||u32(header,14)!=r.entry.getCrc())
            throw new IOException("ZIP local CRC or extent differs from directory");
    }
    private InputStream member(ZipEntry entry,boolean office) throws IOException {
        if(closed)throw new IOException("Archive was replaced; open the selected book again");
        if(entry==null)throw new FileNotFoundException("Archive entry not found");
        Record r=findRecord(entry.getName());
        if(r==null)throw new FileNotFoundException(entry.getName());
        if((r.flags&1)!=0||disk!=null&&(r.flags&0x2061)!=0)throw new IOException("Encrypted or patched archive entry is unsupported");
        if(r.method!=0&&r.method!=8)throw new IOException("Unsupported ZIP compression: "+r.method);
        if(r.packed<0||r.unpacked<0)throw new IOException("Invalid entry length");
        // Each WebView image owns a duplicate OS descriptor. Closing the book
        // while an image is still decoding cannot interrupt pread64.
        // The duplicate is independently released by the returned stream.
        final java.io.FileDescriptor memberFd;
        try{memberFd=Os.dup(fd);}
        catch(ErrnoException issue){throw new IOException("Cannot retain archive member",issue);}
        try{
            // Even a single exact-member/model-package index has a measured
            // central boundary. Local header/extra/payload must not read or
            // certify bytes from that directory (or ZIP64 trailer).
            long boundary=(measuredDirectory||office)?directoryBoundary:length;
            if(r.localOffset<0||r.localOffset>boundary||boundary-r.localOffset<30)
                throw new IOException("ZIP local header is outside member data");
            byte[] h=readFrom(memberFd,r.localOffset,30);
            if(u32(h,0)!=LOCAL_SIG)throw new IOException("ZIP local header mismatch");
            int nameBytes=u16(h,26),extraBytes=u16(h,28);
            long metadata=r.localOffset+30;
            if((long)nameBytes+extraBytes>boundary-metadata)
                throw new IOException("ZIP local member metadata exceeds directory boundary");
            long data=metadata+nameBytes+extraBytes;
            if(r.packed>boundary-data)throw new IOException("ZIP member is incomplete");
            if(office){
                byte[] name=readFrom(memberFd,metadata,nameBytes);
                Charset charset=(r.flags&0x800)!=0?StandardCharsets.UTF_8:CP437;
                if(r.flags!=u16(h,6)||r.method!=u16(h,8)||
                    !Arrays.equals(r.name.getBytes(charset),name))
                    throw new IOException("ZIP local header differs from directory");
                if((r.flags&8)==0){
                    boolean wide=u32(h,18)==0xffffffffL||u32(h,22)==0xffffffffL;
                    requireLocalSizes(h,wide?readFrom(memberFd,metadata+nameBytes,extraBytes):new byte[0],r);
                }
            }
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
        if(measuredDirectory&&(u16(tail,end+4)!=0||u16(tail,end+6)!=0||u16(tail,end+8)!=u16(tail,end+10)))
            throw new IOException("Incomplete multipart archive directory");
        long entries=u16(tail,end+10),dirSize=u32(tail,end+12),dirOffset=u32(tail,end+16);
        long centralEnd=tailStart+end;
        if(disk!=null&&(u16(tail,end+4)!=0||u16(tail,end+6)!=0||u16(tail,end+8)!=entries))
            throw new IOException("Multi-disk ZIP is unsupported");
        if(entries==65535||dirSize==0xffffffffL||dirOffset==0xffffffffL){
            long locOffset=tailStart+end-20;
            byte[] locator=read(locOffset,20);
            if(u32(locator,0)!=ZIP64_LOC_SIG)throw new IOException("Missing ZIP64 locator");
            long zip64Offset=u64(locator,8);byte[] zip64=read(zip64Offset,56);
            if(u32(zip64,0)!=ZIP64_END_SIG)throw new IOException("Missing ZIP64 directory");
            if(measuredDirectory&&(u32(locator,4)!=0||u32(locator,16)!=1||u32(zip64,16)!=0||u32(zip64,20)!=0||
                u64(zip64,24)!=u64(zip64,32)||zip64Offset>locOffset||locOffset-zip64Offset<56||
                u64(zip64,4)!=locOffset-zip64Offset-12))
                throw new IOException("Invalid or multi-disk ZIP64 directory");
            centralEnd=zip64Offset;
            entries=u64(zip64,32);dirSize=u64(zip64,40);dirOffset=u64(zip64,48);
        }
        if(!measuredDirectory&&(entries>maximumEntries||dirSize>maximumDirectoryBytes))
            throw new IOException("Archive index exceeds supported safety limits");
        if(dirOffset<0||dirSize<0||dirOffset>length||dirSize>length-dirOffset)
            throw new IOException("Archive central directory is incomplete");
        if(entries>dirSize/46)throw new IOException("Truncated ZIP central header");
        if(measuredDirectory&&(dirOffset>centralEnd||dirSize!=centralEnd-dirOffset))
            throw new IOException("ZIP central directory extent disagrees with end record");
        directoryBoundary=dirOffset;
        // Account for the retained records, member map, decoded names and
        // Reader ordering lists. Leave at least half the current headroom
        // free for parsing the spine, page decoding and other active work.
        Runtime vm=Runtime.getRuntime();
        long heapBudget=Math.max(0L,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))/2;
        long budget=disk==null?heapBudget:Math.min(heapBudget,32L*1024*1024);
        if(disk==null&&exactMember==null&&entries>budget/448L)throw new IOException("Archive directory exceeds currently available memory");
        long retained=disk!=null?0:exactMember==null?entries*448L:448L;
        String lowMemory="Not enough memory to index this book. Close other pages and reopen it.";
        if(retained+256L*1024>budget)throw new IOException(lowMemory);
        Directory directory=new Directory(dirOffset,dirSize,budget);
        retained+=directory.window.length;
        byte[] header=new byte[46];
        SQLiteStatement insert=disk==null?null:disk.compileStatement("INSERT OR IGNORE INTO entry(id,name,local_off,packed,unpacked,flags,method,crc,directory,image,relevant,sortkey,folded) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)");
        boolean transaction=false;long inserted=0;
        try{
        if(disk!=null){disk.beginTransactionNonExclusive();transaction=true;}
        for(long i=0;i<entries;i++){
            checkInterrupted();
            directory.take(header);
            if(u32(header,0)!=CENTRAL_SIG)throw new IOException("Damaged ZIP central directory");
            int flags=u16(header,8),method=u16(header,10);
            long packed=u32(header,20),unpacked=u32(header,24),local=u32(header,42);
            long memberDisk=u16(header,34);
            int nameLength=u16(header,28),extraLength=u16(header,30),commentLength=u16(header,32);
            directory.requireBytes(nameLength+extraLength+commentLength);
            if(nameLength==0)throw new IOException("Empty ZIP member name");
            if(disk==null&&exactMember==null)retained=Math.addExact(retained,2L*nameLength);
            if(retained+2L*nameLength>budget)throw new IOException(lowMemory);
            byte[] nameBytes=new byte[nameLength];
            directory.take(nameBytes);
            Charset nameEncoding=(flags&0x800)!=0?StandardCharsets.UTF_8:CP437;
            String name;
            if(!measuredDirectory)name=new String(nameBytes,nameEncoding);
            else try{name=nameEncoding.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(nameBytes)).toString();}
            catch(java.nio.charset.CharacterCodingException failure){throw new IOException("Malformed ZIP member name",failure);}
            if(name.indexOf('\0')>=0||name.contains("\\")||name.startsWith("/")||
               name.equals("..")||name.startsWith("../")||name.contains("/../"))
                throw new IOException("Invalid archive path");
            if(packed==0xffffffffL||unpacked==0xffffffffL||local==0xffffffffL||measuredDirectory&&memberDisk==65535){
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
                        if(local==0xffffffffL){if(t+8>stop)throw new IOException("ZIP64 offset missing");local=u64(extras,t);t+=8;}
                        if(measuredDirectory&&memberDisk==65535){if(t+4>stop)throw new IOException("ZIP64 member disk missing");memberDisk=u32(extras,t);}
                        resolved=true;break;
                    }
                    cursor+=size;
                }
                if(!resolved)throw new IOException("Missing ZIP64 member metadata");
            }else directory.skip(extraLength);
            directory.skip(commentLength);
            if(local<0||local>=length||packed<0||unpacked<0||measuredDirectory&&(memberDisk!=0||local>=dirOffset))
                throw new IOException("Invalid or multi-disk ZIP member offsets");
            if(method==ZipEntry.STORED&&packed!=unpacked&&(flags&1)==0)
                throw new IOException("Stored ZIP member lengths do not agree");
            if(exactMember!=null&&!exactMember.equals(name))continue;
            if(disk==null&&records.containsKey(name)){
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
            if(disk==null){records.put(name,r);order.add(r.entry);}
            else{
                boolean folder=r.entry.isDirectory();
                insert.bindLong(1,i+1);insert.bindString(2,name);insert.bindLong(3,local);insert.bindLong(4,packed);
                insert.bindLong(5,unpacked);insert.bindLong(6,flags);insert.bindLong(7,method);insert.bindLong(8,r.entry.getCrc());
                insert.bindLong(9,folder?1:0);insert.bindLong(10,!folder&&readableImage(name)?1:0);
                String base=name.substring(name.lastIndexOf('/')+1);
                boolean relevant=!folder&&!base.startsWith(".")&&!name.startsWith("__MACOSX/")&&!base.equalsIgnoreCase("Thumbs.db");
                insert.bindLong(11,relevant?1:0);insert.bindBlob(12,naturalKey(name));
                insert.bindString(13,fold(name));
                long id=insert.executeInsert();if(id<0&&!folder)throw new IOException("Duplicate or aliased ZIP member");
                if(id>=0)inserted++;
                if((i&511)==511){disk.setTransactionSuccessful();disk.endTransaction();transaction=false;requireDiskSpace(diskFile);disk.beginTransactionNonExclusive();transaction=true;}
            }
        }
        if(measuredDirectory&&directory.pos!=directory.size){
            // ZIP permits one digital-signature record after all central
            // entries. It is not a member and is not interpreted as trust.
            byte[] signature=new byte[6];directory.take(signature);
            if(u32(signature,0)!=0x05054b50L)throw new IOException("Unexpected ZIP central-directory data");
            directory.skip(u16(signature,4));
            if(directory.pos!=directory.size)throw new IOException("ZIP central-directory extent changed");
        }
        if(disk==null&&exactMember==null&&records.isEmpty()||disk!=null&&inserted==0&&entries!=0)throw new IOException("Archive has no files");
        if(disk!=null){disk.setTransactionSuccessful();disk.endTransaction();transaction=false;}
        }finally{if(transaction)disk.endTransaction();if(insert!=null)insert.close();}
    }
    private static boolean readableImage(String path){
        String lower=path.toLowerCase(Locale.ROOT);
        if(!(lower.endsWith(".jpg")||lower.endsWith(".jpeg")||lower.endsWith(".png")||lower.endsWith(".gif")||
            lower.endsWith(".webp")||lower.endsWith(".avif")||lower.endsWith(".svg")||lower.endsWith(".bmp")))return false;
        for(String segment:path.split("/"))if(segment.startsWith(".")||segment.equalsIgnoreCase("__MACOSX")||segment.equalsIgnoreCase("Thumbs.db"))return false;
        return true;
    }
    private static byte[] naturalKey(String name)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream(Math.min(name.length()*2,65536));
        DataOutputStream out=new DataOutputStream(bytes);
        for(int i=0;i<name.length();){
            char c=name.charAt(i);
            if(c>='0'&&c<='9'){
                int stop=i;while(stop<name.length()&&name.charAt(stop)>='0'&&name.charAt(stop)<='9')stop++;
                int start=i;while(start<stop&&name.charAt(start)=='0')start++;
                out.writeChar('0');out.writeInt(stop-start);
                for(int at=start;at<stop;at++)out.writeByte(name.charAt(at));
                out.writeInt(stop-i);i=stop;
            }else{out.writeChar(Character.toLowerCase(c));i++;}
        }
        out.flush();return bytes.toByteArray();
    }
    @Override public synchronized void close() throws IOException{if(closed)return;closed=true;if(disk!=null)disk.close(); /* SAF descriptor belongs to caller */}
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

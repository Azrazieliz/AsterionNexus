package com.asterion.nexus;

import java.io.*;
import java.util.*;
import java.util.zip.*;
import java.security.*;
import java.text.Normalizer;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.function.BooleanSupplier;

/** One bounded metadata index and a streaming, byte-verified extraction
 * session for ordinary ZIP and single-disk ZIP64. A member name is never a
 * private filesystem path. Data budgets depend on the actual available
 * staging capacity; the central-directory budget protects metadata memory.
 * No encrypted, special, overlapping or ambiguous member is admitted. */
public final class NexusZipExtraction {
    private NexusZipExtraction(){}
    // Preserve public constants for existing callers. File lengths are
    // supported as signed 64-bit quantities; free space is checked at staging.
    public static final long MAX_ARCHIVE=Long.MAX_VALUE;
    public static final long MAX_TOTAL=Long.MAX_VALUE;
    public static final long MAX_ENTRY=Long.MAX_VALUE;
    private static final long RESERVE=32L*1024*1024;
    private static final int MAX_ENTRIES=250000;
    private static final long MAX_DIRECTORY=120L*1024*1024;
    private static final long U32MAX=0xffffffffL;
    private static final Charset LEGACY=Charset.forName("IBM437");

    public static final class Entry {
        // path preserves the historical normalized registry identity.
        // originalPath retains the exact archive spelling for folder output.
        public final String path,originalPath;
        public final long length;
        public final long crc;
        private final ZipEntry zip;
        Entry(String originalPath,ZipEntry zip){
            this.originalPath=originalPath;this.path=Normalizer.normalize(originalPath,Normalizer.Form.NFC);
            this.zip=zip;length=zip.getSize();crc=zip.getCrc();
        }
    }
    public static final class Plan {
        public final List<Entry> files;
        public final List<String> directories;
        public final long bytes;
        Plan(List<Entry> files,long bytes){this(files,Collections.emptyList(),bytes);}
        Plan(List<Entry> files,List<String> dirs,long bytes){
            this.files=Collections.unmodifiableList(new ArrayList<>(files));
            this.directories=Collections.unmodifiableList(new ArrayList<>(dirs));this.bytes=bytes;
        }
    }
    public static final class Verified {
        public final Entry entry;
        public final File file;
        public final String sha256;
        Verified(Entry entry,File file,String sha){this.entry=entry;this.file=file;this.sha256=sha;}
    }
    private static void require(boolean valid,String message)throws IOException{
        if(!valid)throw new IOException(message);
    }
    private static void interrupt(BooleanSupplier cancelled)throws InterruptedIOException{
        if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Extraction cancelled");
    }
    private static int u16(byte[] b,int at){return (b[at]&255)|((b[at+1]&255)<<8);}
    private static long u32(byte[] b,int at){return (long)u16(b,at)|((long)u16(b,at+2)<<16);}
    private static long u64(byte[] b,int at)throws IOException{
        require(at>=0&&at<=b.length-8,"Truncated ZIP64 value");
        long high=u32(b,at+4);require(high<=0x7fffffffL,"ZIP64 exceeds signed file extent");
        return u32(b,at)|(high<<32);
    }
    private static byte[] read(RandomAccessFile r,long at,int n,long boundary)throws IOException{
        require(at>=0&&n>=0&&at<=boundary&&n<=boundary-at,"ZIP record exceeds its containing region");
        byte[] bytes=new byte[n];r.seek(at);r.readFully(bytes);return bytes;
    }
    private static String decode(byte[] name,Charset charset)throws CharacterCodingException{
        return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(name)).toString();
    }
    private static boolean utf8(byte[] name){
        try{decode(name,StandardCharsets.UTF_8);return true;}catch(CharacterCodingException e){return false;}
    }
    private static final class Central {
        final byte[] name;
        final int flags,method;
        final long length,packed,crc,local;
        final int kind;
        Central(byte[] n,int f,int m,long len,long packed,long crc,long local,int kind){
            name=n;flags=f;method=m;length=len;this.packed=packed;this.crc=crc;this.local=local;this.kind=kind;
        }
    }
    private static final class Directory {
        final List<Central> members;
        final Charset charset;
        Directory(List<Central> m,Charset c){members=m;charset=c;}
    }
    /** The ZIP64 extra stores only fields with sentinel values, in the
     * defined order. An unrelated extra is not a size or disk declaration. */
    private static long[] resolveExtra(byte[] extra,long length,long packed,long local,long disk)throws IOException{
        boolean size64=length==U32MAX,packed64=packed==U32MAX,local64=local==U32MAX,disk64=disk==65535;
        boolean found=false;int at=0;
        while(at<extra.length){
            require(extra.length-at>=4,"Truncated ZIP extra header");
            int id=u16(extra,at),size=u16(extra,at+2);at+=4;
            require(size<=extra.length-at,"ZIP extra exceeds member metadata");
            if(id==1){
                require(!found,"Duplicate ZIP64 extra");found=true;
                int p=at,end=at+size;
                if(size64){require(end-p>=8,"ZIP64 expanded extent missing");length=u64(extra,p);p+=8;}
                if(packed64){require(end-p>=8,"ZIP64 compressed extent missing");packed=u64(extra,p);p+=8;}
                if(local64){require(end-p>=8,"ZIP64 local offset missing");local=u64(extra,p);p+=8;}
                if(disk64){require(end-p>=4,"ZIP64 member disk missing");disk=u32(extra,p);}
            }
            at+=size;
        }
        require(found||!(size64||packed64||local64||disk64),"Required ZIP64 metadata missing");
        return new long[]{length,packed,local,disk};
    }
    private static long descriptor(RandomAccessFile r,long at,long end,Central c,boolean zip64)throws IOException{
        // Bit 3 permits a trailing descriptor, with an optional signature.
        // Match actual CRC and extents; a CRC equal to the signature is not
        // by itself sufficient to choose the signed form.
        int max=(int)Math.min(24,end-at);
        byte[] b=read(r,at,max,end);
        long chosen=-1;
        for(int p:new int[]{0,4}){
            if(p==4&&(b.length<4||u32(b,0)!=0x08074b50L))continue;
            for(boolean wide:new boolean[]{false,true}){
                if(!wide&&(zip64||c.packed>U32MAX||c.length>U32MAX))continue;
                int n=p+(wide?20:12);if(b.length<n)continue;
                if(u32(b,p)!=c.crc)continue;
                long packed,length;
                if(wide){
                    try{packed=u64(b,p+4);length=u64(b,p+12);}
                    catch(IOException overflow){continue;}
                }else{packed=u32(b,p+4);length=u32(b,p+8);}
                if(packed==c.packed&&length==c.length){
                    if(chosen>=0&&chosen!=at+n)throw new IOException("Ambiguous ZIP data descriptor");
                    chosen=at+n;
                }
            }
        }
        require(chosen>=0,"ZIP data descriptor differs from the central directory");return chosen;
    }
    private static long localEnd(RandomAccessFile r,Central c,long directory)throws IOException{
        byte[] h=read(r,c.local,30,directory);
        require(u32(h,0)==0x04034b50L&&u16(h,6)==c.flags&&u16(h,8)==c.method,"ZIP local header conflicts with central directory");
        int names=u16(h,26),extras=u16(h,28);
        require(names==c.name.length,"ZIP local name extent changed");
        long nameAt=c.local+30;
        require(Arrays.equals(c.name,read(r,nameAt,names,directory)),"ZIP local name differs from directory");
        byte[] extra=read(r,nameAt+names,extras,directory);
        long rawPacked=u32(h,18),rawLength=u32(h,22),crc=u32(h,14);
        boolean wide=rawPacked==U32MAX||rawLength==U32MAX;
        long[] sizes=resolveExtra(extra,rawLength,rawPacked,0,0);
        boolean trailing=(c.flags&8)!=0;
        if(!trailing)require(crc==c.crc&&sizes[0]==c.length&&sizes[1]==c.packed,"ZIP local extent or CRC differs");
        else require((crc==0||crc==c.crc)&&(sizes[0]==0||sizes[0]==c.length)&&
            (sizes[1]==0||sizes[1]==c.packed),"ZIP streaming header conflicts with central directory");
        long data=nameAt+names+extras;
        require(data<=directory&&c.packed<=directory-data,"ZIP member payload crosses central directory");
        long end=data+c.packed;
        return trailing?descriptor(r,end,directory,c,wide):end;
    }
    @FunctionalInterface private interface CentralSink{void accept(Central record,long ordinal)throws IOException;}
    private record Scan(long count,long offset,Charset charset){}
    private static Scan scanDirectory(File archive,BooleanSupplier cancelled,boolean memory,CentralSink sink)throws IOException{
        require(archive.isFile()&&archive.length()>=22,"ZIP source is incomplete or missing");
        try(RandomAccessFile r=new RandomAccessFile(archive,"r")){
            long length=r.length();int tailBytes=(int)Math.min(length,65557L);
            long tailStart=length-tailBytes;
            byte[] tail=read(r,tailStart,tailBytes,length);int e=-1;
            for(int i=tail.length-22;i>=0;i--){
                if(u32(tail,i)==0x06054b50L&&i+22+u16(tail,i+20)==tail.length){e=i;break;}
            }
            require(e>=0,"ZIP central directory missing");interrupt(cancelled);
            long end=tailStart+e;
            require(u16(tail,e+4)==0&&u16(tail,e+6)==0,"Multi-disk ZIP unsupported");
            long count=u16(tail,e+10),diskCount=u16(tail,e+8),size=u32(tail,e+12),offset=u32(tail,e+16);
            long directoryEnd=end;
            boolean sentinel=count==65535||diskCount==65535||size==U32MAX||offset==U32MAX;
            boolean hasLocator=end>=20&&u32(read(r,end-20,20,end),0)==0x07064b50L;
            if(sentinel||hasLocator){
                require(hasLocator,"ZIP64 locator missing");
                byte[] loc=read(r,end-20,20,end);
                require(u32(loc,4)==0&&u32(loc,16)==1,"Multi-disk ZIP64 unsupported");
                long z=u64(loc,8);byte[] record=read(r,z,56,end-20);
                require(u32(record,0)==0x06064b50L,"ZIP64 end record missing");
                long extent=u64(record,4);
                require(extent>=44&&z<=end-32&&extent==end-32-z,"ZIP64 end-record bounds invalid");
                require(u32(record,16)==0&&u32(record,20)==0,"Multi-disk ZIP64 directory unsupported");
                long fullDisk=u64(record,24),fullCount=u64(record,32),fullSize=u64(record,40),fullOffset=u64(record,48);
                require(fullDisk==fullCount&&(count==65535||count==fullCount)&&
                    (diskCount==65535||diskCount==fullDisk)&&(size==U32MAX||size==fullSize)&&
                    (offset==U32MAX||offset==fullOffset),"ZIP and ZIP64 directory records disagree");
                count=fullCount;diskCount=fullDisk;size=fullSize;offset=fullOffset;directoryEnd=z;
            }
            require(count==diskCount&&count>0&&(!memory||count<=MAX_ENTRIES&&size<=MAX_DIRECTORY),
                "ZIP directory exceeds the supported metadata budget");
            require(offset>=0&&offset<=directoryEnd&&size==directoryEnd-offset&&count<=size/46L,
                "ZIP central directory bounds invalid");
            long at=offset;boolean legacy=false;
            for(long i=0;i<count;i++){
                interrupt(cancelled);
                byte[] h=read(r,at,46,directoryEnd);
                require(u32(h,0)==0x02014b50L,"Invalid central directory header");
                int creator=u16(h,4),flags=u16(h,8),method=u16(h,10);
                require((flags&0x2061)==0,"Encrypted or patched ZIP unsupported");
                require(method==ZipEntry.STORED||method==ZipEntry.DEFLATED,"Unsupported ZIP compression");
                int name=u16(h,28),extra=u16(h,30),comment=u16(h,32);
                require(name>0&&name<=4096,"ZIP member name exceeds supported metadata extent");
                long metadata=at+46;require((long)name+extra+comment<=directoryEnd-metadata,"Invalid ZIP member metadata");
                byte[] raw=read(r,metadata,name,directoryEnd);
                if(!utf8(raw)){require((flags&0x800)==0,"Malformed UTF-8 ZIP name");legacy=true;}
                long[] values=resolveExtra(read(r,metadata+name,extra,directoryEnd),u32(h,24),u32(h,20),u32(h,42),u16(h,34));
                require(values[3]==0&&values[2]<offset,"Multi-disk or misplaced ZIP member");
                require(method!=ZipEntry.STORED||values[0]==values[1],"Stored member extents disagree");
                int kind=0;
                if((creator>>>8)==3||(creator>>>8)==19){
                    kind=(int)((u32(h,38)>>>16)&0170000);
                    require(kind==0||kind==0100000||kind==0040000,"ZIP contains a symbolic link or special file");
                }
                sink.accept(new Central(raw,flags,method,values[0],values[1],u32(h,16),values[2],kind),i);
                at=metadata+name+extra+comment;
            }
            require(at==directoryEnd,"Unexpected central directory data");
            return new Scan(count,offset,legacy?LEGACY:StandardCharsets.UTF_8);
        }
    }
    private static Directory checkDirectory(File archive,BooleanSupplier cancelled)throws IOException{
        List<Central> rows=new ArrayList<>();
        Scan scan=scanDirectory(archive,cancelled,true,(record,ordinal)->rows.add(record));
        try(RandomAccessFile r=new RandomAccessFile(archive,"r")){
            List<Central> order=new ArrayList<>(rows);order.sort(Comparator.comparingLong(c->c.local));
            long priorEnd=0;
            for(Central c:order){
                interrupt(cancelled);require(c.local>=priorEnd,"Overlapping ZIP member records");
                priorEnd=localEnd(r,c,scan.offset());
            }
        }
        return new Directory(rows,scan.charset());
    }
    static String safePath(String raw,boolean directory)throws IOException{
        require(raw!=null&&!raw.isEmpty()&&raw.length()<=1024,"Invalid ZIP member name");
        String path=raw;
        if(directory&&path.endsWith("/"))path=path.substring(0,path.length()-1);
        require(!path.startsWith("/")&&!path.contains("\\")&&!path.contains(":"),"Unsafe ZIP member path");
        String[] parts=path.split("/",-1);
        require(parts.length<=32,"ZIP nesting depth exceeded");
        for(String p:parts){
            require(!p.isEmpty()&&!p.equals(".")&&!p.equals("..")&&p.length()<=255
                &&!p.endsWith(".")&&!p.endsWith(" "),"Unsafe ZIP path component");
            for(int i=0;i<p.length();i++)require(!Character.isISOControl(p.charAt(i)),"Invalid ZIP member character");
        }
        return path;
    }
    static String collisionKey(String path){return Normalizer.normalize(path,Normalizer.Form.NFC).toLowerCase(Locale.ROOT);}
    static void recordDirectory(Map<String,String> dirs,String path)throws IOException{
        String key=collisionKey(path);
        String existing=dirs.putIfAbsent(key,path);
        require(existing==null||existing.equals(path),"Case-colliding ZIP directories");
    }
    private static Plan plan(ZipFile zip,Directory directory,BooleanSupplier cancelled)throws IOException{
        List<Entry> files=new ArrayList<>();
        Set<String> explicit=new HashSet<>(),leaves=new HashSet<>();
        Map<String,String> dirs=new LinkedHashMap<>();
        long total=0;int seen=0;
        Enumeration<? extends ZipEntry> entries=zip.entries();
        while(entries.hasMoreElements()){
            interrupt(cancelled);
            require(seen<directory.members.size(),"ZIP entry count mismatch");
            Central raw=directory.members.get(seen++);
            ZipEntry member=entries.nextElement();
            String decoded=decode(raw.name,(raw.flags&0x800)!=0?StandardCharsets.UTF_8:directory.charset);
            require(decoded.equals(member.getName())&&member.getSize()==raw.length&&
                member.getCompressedSize()==raw.packed&&member.getCrc()==raw.crc&&member.getMethod()==raw.method,
                "ZIP decoder disagrees with validated central directory");
            String path=safePath(decoded,member.isDirectory());
            String key=collisionKey(path);
            require(explicit.add(key),"Duplicate or case-colliding ZIP member");
            for(int slash=path.indexOf('/');slash>=0;slash=path.indexOf('/',slash+1)){
                String parent=path.substring(0,slash);
                require(!leaves.contains(collisionKey(parent)),"ZIP file/directory collision");
                recordDirectory(dirs,parent);
            }
            if(member.isDirectory()){
                require(!leaves.contains(key)&&raw.length==0&&raw.crc==0&&raw.kind!=0100000,"Invalid ZIP directory member");
                recordDirectory(dirs,path);continue;
            }
            require(raw.kind!=0040000&&!dirs.containsKey(key),"ZIP file/directory collision");leaves.add(key);
            long n=raw.length,packed=raw.packed;
            // Keep the established decompression-bomb policy without
            // overflowing on legitimate ZIP64 compressed extents.
            long ratio=packed>Long.MAX_VALUE/200L?Long.MAX_VALUE:packed*200L;
            require(n>=0&&n<=Math.max(1024L*1024,ratio),"ZIP expansion ratio exceeded");
            require(n<=Long.MAX_VALUE-total,"ZIP expanded extent overflow");
            total+=n;files.add(new Entry(path,member));
        }
        require(seen==directory.members.size()&&(!files.isEmpty()||!dirs.isEmpty()),"ZIP has no extractable members");
        return new Plan(files,new ArrayList<>(dirs.values()),total);
    }
    public static final class Session implements Closeable {
        public final Plan plan;
        private final ZipFile zip;
        private final Map<String,Entry> members=new HashMap<>();
        private Session(File source,BooleanSupplier cancelled)throws IOException{
            Directory directory=checkDirectory(source,cancelled);
            zip=new ZipFile(source,directory.charset);
            try{
                plan=plan(zip,directory,cancelled);
                for(Entry entry:plan.files)members.put(entry.zip.getName(),entry);
            }catch(IOException|RuntimeException e){zip.close();throw e;}
        }
        @Override public void close()throws IOException{zip.close();}
        private Entry current(Entry expected)throws IOException{
            Entry actual=members.get(expected.zip.getName());
            require(actual!=null&&actual.originalPath.equals(expected.originalPath)&&actual.path.equals(expected.path)&&actual.length==expected.length&&
                actual.crc==expected.crc&&actual.zip.getCompressedSize()==expected.zip.getCompressedSize()&&
                actual.zip.getMethod()==expected.zip.getMethod(),"ZIP changed after preview");
            return actual;
        }
        /** One exact member, with its own cancellation and storage check.
         * All members of one recovery job reuse this open ZIP index. */
        public Verified stageOne(Entry expected,File staging,BooleanSupplier cancelled)throws IOException{
            require(staging.isDirectory(),"Member staging directory unavailable");
            interrupt(cancelled);
            Entry entry=current(expected);
            require(entry.length<=Math.max(0,staging.getUsableSpace()-RESERVE),"Insufficient extraction space");
            File output=File.createTempFile("entry-",".part",staging);
            try{
                CRC32 crc=new CRC32();MessageDigest hash;
                try{hash=MessageDigest.getInstance("SHA-256");}
                catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
                long total=0;
                try(InputStream input=zip.getInputStream(entry.zip);FileOutputStream out=new FileOutputStream(output)){
                    byte[] buf=new byte[65536];
                    for(int n;(n=input.read(buf))!=-1;){
                        interrupt(cancelled);if(n==0)continue;
                        require(n<=entry.length-total,"ZIP member exceeds declared length");
                        out.write(buf,0,n);crc.update(buf,0,n);hash.update(buf,0,n);total+=n;
                    }
                    out.flush();out.getFD().sync();
                }
                require(total==entry.length&&crc.getValue()==entry.crc,"ZIP member CRC or length mismatch");
                StringBuilder sha=new StringBuilder(64);
                for(byte b:hash.digest())sha.append(String.format(Locale.ROOT,"%02x",b&255));
                require(matches(output,total,sha.toString()),"Staged member readback failed");
                return new Verified(entry,output,sha.toString());
            }catch(IOException|RuntimeException e){output.delete();throw e;}
        }
    }
    /** Exact disk-backed extraction roster used by the explicit production
     * operations. The older byte/list compatibility API remains available
     * to bounded callers; this one never materializes the central directory,
     * collision sets, member roster or ZIP decoder index in Java/native heap. */
    public record PagedEntry(int ordinal,String path,String originalPath,long length,long crc,long packed,int method,long data){}
    public record PagedVerified(PagedEntry entry,File file,String sha256){}
    public static final class Roster implements Closeable{
        private final NexusSpreadsheetStream.Scratch scratch;
        private final android.database.sqlite.SQLiteDatabase db;
        private int refs=1,files,dirs;private long bytes;
        private Roster(android.content.Context c)throws IOException{
            scratch=new NexusSpreadsheetStream.Scratch(c,"zip-extraction-rosters");
            android.database.sqlite.SQLiteDatabase opened=null;
            try{
                opened=android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(new File(scratch.directory,"roster.sqlite"),null);
                opened.execSQL("PRAGMA temp_store=FILE");opened.execSQL("PRAGMA cache_size=-4096");
                opened.execSQL("CREATE TABLE raw(seq INTEGER PRIMARY KEY,name BLOB NOT NULL,flags INTEGER NOT NULL,method INTEGER NOT NULL,"+
                    "bytes INTEGER NOT NULL,packed INTEGER NOT NULL,crc INTEGER NOT NULL,local_off INTEGER UNIQUE NOT NULL,kind INTEGER NOT NULL,data_off INTEGER)");
                opened.execSQL("CREATE TABLE node(k TEXT PRIMARY KEY,path TEXT NOT NULL,folder INTEGER NOT NULL,explicit INTEGER NOT NULL,"+
                    "depth INTEGER NOT NULL,parent TEXT NOT NULL,leaf TEXT NOT NULL)");
                opened.execSQL("CREATE INDEX node_parent ON node(parent,leaf)");
                opened.execSQL("CREATE UNIQUE INDEX node_path ON node(path)");
                opened.execSQL("CREATE TABLE file_order(ord INTEGER PRIMARY KEY,seq INTEGER UNIQUE NOT NULL,path TEXT UNIQUE NOT NULL,original TEXT UNIQUE NOT NULL)");
                opened.execSQL("CREATE TABLE directory_order(ord INTEGER PRIMARY KEY,path TEXT UNIQUE NOT NULL)");
            }catch(RuntimeException failure){if(opened!=null)opened.close();scratch.close();throw new IOException("Cannot create private ZIP extraction roster",failure);}
            db=opened;
        }
        public synchronized Closeable retain()throws IOException{
            require(refs>0,"Archive member roster closed");refs++;
            return new Closeable(){boolean released;public void close()throws IOException{if(!released){released=true;Roster.this.close();}}};
        }
        @Override public synchronized void close()throws IOException{
            if(refs<1)return;if(--refs==0)try{db.close();}finally{scratch.close();}
        }
        private void space()throws IOException{NexusSpreadsheetStream.available(scratch.directory);}
        private static Central central(android.database.Cursor row,int first){
            return new Central(row.getBlob(first),row.getInt(first+1),row.getInt(first+2),row.getLong(first+3),
                row.getLong(first+4),row.getLong(first+5),row.getLong(first+6),row.getInt(first+7));
        }
        private void build(File source,BooleanSupplier stop)throws IOException{
            android.database.sqlite.SQLiteStatement insert=db.compileStatement("INSERT INTO raw(seq,name,flags,method,bytes,packed,crc,local_off,kind) VALUES(?,?,?,?,?,?,?,?,?)");
            Scan scan;boolean[] transaction={false};
            try{
                db.beginTransactionNonExclusive();transaction[0]=true;
                scan=scanDirectory(source,stop,false,(record,ordinal)->{
                    insert.bindLong(1,ordinal);insert.bindBlob(2,record.name);insert.bindLong(3,record.flags);insert.bindLong(4,record.method);
                    insert.bindLong(5,record.length);insert.bindLong(6,record.packed);insert.bindLong(7,record.crc);insert.bindLong(8,record.local);insert.bindLong(9,record.kind);
                    insert.executeInsert();if((ordinal&511)==511){db.setTransactionSuccessful();db.endTransaction();transaction[0]=false;space();db.beginTransactionNonExclusive();transaction[0]=true;}
                });
                db.setTransactionSuccessful();db.endTransaction();transaction[0]=false;
            }catch(android.database.sqlite.SQLiteException failure){throw new IOException("Invalid duplicate ZIP member or unavailable roster workspace",failure);}
            finally{if(transaction[0])db.endTransaction();insert.close();}
            // Full local-header/data-descriptor validation in offset order
            // rejects aliases/overlap before any destination action.
            try(RandomAccessFile original=new RandomAccessFile(source,"r")){
                db.beginTransactionNonExclusive();
                try(android.database.Cursor row=db.rawQuery("SELECT seq,name,flags,method,bytes,packed,crc,local_off,kind FROM raw ORDER BY local_off",null)){
                    long priorEnd=0,seen=0;
                    while(row.moveToNext()){
                        interrupt(stop);Central record=central(row,1);
                        require(record.local>=priorEnd,"Overlapping ZIP member records");
                        priorEnd=localEnd(original,record,scan.offset());
                        byte[] header=read(original,record.local,30,scan.offset());
                        long data=record.local+30L+u16(header,26)+u16(header,28);
                        db.execSQL("UPDATE raw SET data_off=? WHERE seq=?",new Object[]{data,row.getLong(0)});
                        if((++seen&511)==0)space();
                    }
                    require(seen==scan.count(),"ZIP roster count changed");db.setTransactionSuccessful();
                }finally{db.endTransaction();}
            }
            db.beginTransactionNonExclusive();
            try(android.database.Cursor row=db.rawQuery("SELECT seq,name,flags,method,bytes,packed,crc,local_off,kind FROM raw ORDER BY seq",null)){
                long seen=0,total=0;
                while(row.moveToNext()){
                    interrupt(stop);Central raw=central(row,1);
                    String decoded=decode(raw.name,(raw.flags&0x800)!=0?StandardCharsets.UTF_8:scan.charset());
                    boolean folder=decoded.endsWith("/");
                    String path=safePath(decoded,folder);
                    for(int slash=path.indexOf('/');slash>=0;slash=path.indexOf('/',slash+1))node(path.substring(0,slash),true,false);
                    if(folder){
                        require(raw.length==0&&raw.crc==0&&raw.kind!=0100000,"Invalid ZIP directory member");node(path,true,true);
                    }else{
                        require(raw.kind!=0040000,"ZIP file/directory collision");node(path,false,true);
                        long ratio=raw.packed>Long.MAX_VALUE/200L?Long.MAX_VALUE:raw.packed*200L;
                        require(raw.length>=0&&raw.length<=Math.max(1024L*1024,ratio),"ZIP expansion ratio exceeded");
                        require(raw.length<=Long.MAX_VALUE-total,"ZIP expanded extent overflow");total+=raw.length;
                        if(files==Integer.MAX_VALUE)throw new IOException("Archive exceeds the extraction ordinal address space");
                        db.execSQL("INSERT INTO file_order(ord,seq,path,original) VALUES(?,?,?,?)",
                            new Object[]{files++,row.getLong(0),Normalizer.normalize(path,Normalizer.Form.NFC),path});
                    }
                    if((++seen&511)==0)space();
                }
                require(seen==scan.count(),"ZIP member roster changed");bytes=total;
                db.execSQL("INSERT INTO directory_order(ord,path) SELECT NULL,path FROM node WHERE folder=1 ORDER BY depth,path");
                try(android.database.Cursor count=db.rawQuery("SELECT count(*) FROM directory_order",null)){
                    count.moveToFirst();dirs=Math.toIntExact(count.getLong(0));
                }
                require(files>0||dirs>0,"ZIP has no extractable members");space();db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }
        private void node(String path,boolean folder,boolean explicit)throws IOException{
            String key=collisionKey(path);
            try(android.database.Cursor existing=db.rawQuery("SELECT path,folder,explicit FROM node WHERE k=?",new String[]{key})){
                if(existing.moveToFirst()){
                    require(folder&&existing.getInt(1)==1&&existing.getString(0).equals(path),"Duplicate or colliding ZIP file/directory");
                    if(explicit){require(existing.getInt(2)==0,"Duplicate explicit ZIP member");db.execSQL("UPDATE node SET explicit=1 WHERE k=?",new Object[]{key});}
                    return;
                }
            }
            int slash=path.lastIndexOf('/');String parent=slash<0?"":path.substring(0,slash),leaf=slash<0?path:path.substring(slash+1);
            int depth=0;for(int i=0;i<path.length();i++)if(path.charAt(i)=='/')depth++;
            db.execSQL("INSERT INTO node(k,path,folder,explicit,depth,parent,leaf) VALUES(?,?,?,?,?,?,?)",
                new Object[]{key,path,folder?1:0,explicit?1:0,depth,parent,collisionKey(leaf)});
        }
        public int fileCount(){return files;}public int directoryCount(){return dirs;}public long bytes(){return bytes;}
        private static PagedEntry entry(android.database.Cursor c){
            return new PagedEntry(c.getInt(0),c.getString(1),c.getString(2),c.getLong(3),c.getLong(4),c.getLong(5),c.getInt(6),c.getLong(7));
        }
        private static final String FILE="SELECT f.ord,f.path,f.original,r.bytes,r.crc,r.packed,r.method,r.data_off FROM file_order f JOIN raw r ON r.seq=f.seq ";
        public synchronized PagedEntry file(int ordinal){
            if(ordinal<0||ordinal>=files)throw new IndexOutOfBoundsException();
            try(android.database.Cursor row=db.rawQuery(FILE+"WHERE f.ord=?",new String[]{Integer.toString(ordinal)})){
                if(!row.moveToFirst())throw new IllegalStateException("Missing archive member");return entry(row);
            }
        }
        public synchronized PagedEntry find(String path){
            try(android.database.Cursor row=db.rawQuery(FILE+"WHERE f.original=?",new String[]{path})){return row.moveToFirst()?entry(row):null;}
        }
        public synchronized String directory(int ordinal){
            if(ordinal<0||ordinal>=dirs)throw new IndexOutOfBoundsException();
            try(android.database.Cursor row=db.rawQuery("SELECT path FROM directory_order WHERE ord=?",new String[]{Integer.toString(ordinal+1)})){
                if(!row.moveToFirst())throw new IllegalStateException("Missing archive directory");return row.getString(0);
            }
        }
        public record Row(int position,String path,boolean folder,long length,long crc){}
        /** Return the existing inspection order (folders then central file
         * order) by keyset position. Search is against the same normalized
         * collision/identity key; do not loop through one SQL query per row. */
        public synchronized List<Row> page(int start,int filter,String needle,int limit){
            int total=Math.addExact(files,dirs);
            if(start<0||start>total||filter<0||filter>2||limit<1||limit>256)throw new IllegalArgumentException("Invalid archive page");
            ArrayList<Row> result=new ArrayList<>(limit);
            if(filter!=1&&start<dirs){
                try(android.database.Cursor row=db.rawQuery("SELECT d.ord-1,d.path FROM directory_order d JOIN node n ON n.path=d.path "+
                    "WHERE d.ord>? AND instr(n.k,?)>0 ORDER BY d.ord LIMIT ?",
                    new String[]{Integer.toString(start),needle,Integer.toString(limit)})){
                    while(row.moveToNext())result.add(new Row(row.getInt(0),row.getString(1),true,0,0));
                }
            }
            if(filter!=2&&result.size()<limit){
                try(android.database.Cursor row=db.rawQuery("SELECT f.ord,f.original,r.bytes,r.crc FROM file_order f JOIN raw r ON r.seq=f.seq "+
                    "JOIN node n ON n.path=f.original WHERE f.ord>=? AND instr(n.k,?)>0 ORDER BY f.ord LIMIT ?",
                    new String[]{Integer.toString(Math.max(0,start-dirs)),needle,Integer.toString(limit-result.size())})){
                    while(row.moveToNext())result.add(new Row(Math.addExact(dirs,row.getInt(0)),row.getString(1),false,row.getLong(2),row.getLong(3)));
                }
            }
            return result;
        }
        public synchronized boolean allNonempty(){
            if(files==0)return false;
            try(android.database.Cursor row=db.rawQuery("SELECT 1 FROM file_order f JOIN raw r ON r.seq=f.seq WHERE r.bytes=0 LIMIT 1",null)){
                return !row.moveToFirst();
            }
        }
        public synchronized boolean contains(String path,boolean folder){
            try(android.database.Cursor row=db.rawQuery("SELECT path,folder FROM node WHERE k=?",new String[]{collisionKey(path)})){
                return row.moveToFirst()&&row.getString(0).equals(path)&&(row.getInt(1)!=0)==folder;
            }
        }
        public synchronized int childCount(String parent){
            try(android.database.Cursor row=db.rawQuery("SELECT count(*) FROM node WHERE parent=?",new String[]{parent})){
                row.moveToFirst();return row.getInt(0);
            }
        }
        public synchronized boolean childName(String parent,String folded){
            try(android.database.Cursor row=db.rawQuery("SELECT 1 FROM node WHERE parent=? AND leaf=? LIMIT 1",new String[]{parent,folded})){
                return row.moveToFirst();
            }
        }
    }
    public static final class PagedSession implements Closeable{
        public final Roster roster;private final RandomAccessFile source;private boolean closed;
        private PagedSession(android.content.Context c,File archive,BooleanSupplier stop)throws IOException{
            Roster plan=new Roster(c);RandomAccessFile file=null;
            try{plan.build(archive,stop);file=new RandomAccessFile(archive,"r");}
            catch(IOException|RuntimeException|OutOfMemoryError failure){if(file!=null)file.close();plan.close();throw failure;}
            roster=plan;source=file;
        }
        private InputStream packed(PagedEntry member)throws IOException{
            return new InputStream(){
                long left=member.packed(),offset=member.data();
                @Override public int read(byte[] b,int off,int n)throws IOException{
                    if(n==0)return 0;if(left==0)return -1;
                    int wanted=(int)Math.min(left,n);
                    int got=source.getChannel().read(ByteBuffer.wrap(b,off,wanted),offset);
                    if(got<=0)throw new EOFException("Incomplete compressed ZIP member");
                    left-=got;offset+=got;return got;
                }
                @Override public int read()throws IOException{byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;}
            };
        }
        /** One exact checked decompression stream, usable for a hash-only
         * source proof or the later physical registration read. No output
         * existence/readback is inferred from the source-only proof. */
        private final class MemberStream extends FilterInputStream{
            private final PagedEntry member;private final Inflater inflater;private final BooleanSupplier stop;
            private final CRC32 crc=new CRC32();private final MessageDigest hash;
            private final String expected;private long bytes;private String proof;private boolean released;
            MemberStream(PagedEntry member,InputStream input,Inflater inflater,String expected,BooleanSupplier stop)throws IOException{
                super(input);this.member=member;this.inflater=inflater;this.expected=expected;this.stop=stop;
                try{hash=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
            }
            private void end()throws IOException{
                if(proof!=null)return;
                require(bytes==member.length()&&crc.getValue()==member.crc(),"ZIP member CRC or length mismatch");
                if(inflater!=null)require(inflater.finished()&&inflater.getBytesRead()==member.packed(),"ZIP compressed member extent differs");
                StringBuilder hex=new StringBuilder(64);for(byte b:hash.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
                String actual=hex.toString();require(expected==null||expected.equals(actual),"ZIP member differs from sealed source proof");proof=actual;
            }
            @Override public int read(byte[] b,int off,int n)throws IOException{
                if(n==0)return 0;interrupt(stop);if(proof!=null)return -1;
                int got=in.read(b,off,n);if(got<0){end();return -1;}
                require(got>0&&got<=member.length()-bytes,"ZIP member exceeds declared length");
                bytes+=got;crc.update(b,off,got);hash.update(b,off,got);return got;
            }
            @Override public int read()throws IOException{byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;}
            @Override public long skip(long n)throws IOException{
                long remain=Math.max(0,n);byte[] b=new byte[(int)Math.min(65536,Math.max(1,remain))];
                while(remain>0){int got=read(b,0,(int)Math.min(remain,b.length));if(got<0)break;remain-=got;}return Math.max(0,n)-remain;
            }
            @Override public boolean markSupported(){return false;}
            @Override public void mark(int n){}
            @Override public void reset()throws IOException{throw new IOException("Verified member cannot reset");}
            String proof()throws IOException{require(proof!=null,"Incomplete ZIP source proof");return proof;}
            @Override public void close()throws IOException{
                if(released)return;released=true;try{super.close();}finally{if(inflater!=null)inflater.end();}
            }
        }
        private synchronized MemberStream checked(PagedEntry expected,String sha,BooleanSupplier stop)throws IOException{
            require(!closed,"Archive source closed");PagedEntry member=roster.file(expected.ordinal());
            require(member.equals(expected),"ZIP member roster changed");interrupt(stop);
            if(sha!=null)require(sha.matches("[0-9a-f]{64}"),"Invalid sealed member proof");
            InputStream raw=packed(member);Inflater inflater=member.method()==ZipEntry.DEFLATED?new Inflater(true):null;
            try{return new MemberStream(member,inflater==null?raw:new InflaterInputStream(raw,inflater,65536),inflater,sha,stop);}
            catch(IOException|RuntimeException failure){if(inflater!=null)inflater.end();raw.close();throw failure;}
        }
        /** Hash the complete exact source member without allocating a file. */
        public String proveOne(PagedEntry entry,BooleanSupplier stop)throws IOException{
            try(MemberStream input=checked(entry,null,stop)){
                byte[] buffer=new byte[65536];while(input.read(buffer)!=-1)interrupt(stop);return input.proof();
            }
        }
        /** Physical intake must consume through EOF before accepting this
         * sealed member. CRC, compressed extent and SHA all rechecked. */
        public InputStream openProven(PagedEntry entry,String expectedSha,BooleanSupplier stop)throws IOException{
            require(expectedSha!=null,"Missing sealed member proof");return checked(entry,expectedSha,stop);
        }
        /** Copy only the validated packed extent; this is not a source hash
         * or output certificate. EPUB assembly must first obtain proveOne's
         * decoded SHA and independently reopen the written member against it.
         * Keep immutable nontranslated media compression without reencoding. */
        void copyPackedForReadback(PagedEntry expected,OutputStream output,BooleanSupplier stop)throws IOException{
            synchronized(this){
                require(!closed,"Archive source closed");
                require(roster.file(expected.ordinal()).equals(expected),"ZIP member roster changed");
            }
            try(InputStream input=packed(expected)){
                byte[] block=new byte[65536];long copied=0;
                while(true){interrupt(stop);int n=input.read(block);if(n<0)break;
                    require(n>0&&n<=expected.packed()-copied,"ZIP packed source extent changed");
                    output.write(block,0,n);copied+=n;
                }
                require(copied==expected.packed(),"Incomplete ZIP packed source extent");
            }
        }
        public PagedVerified stageOne(PagedEntry expected,File staging,BooleanSupplier stop)throws IOException{
            require(staging.isDirectory(),"Member staging directory unavailable");
            PagedEntry entry=roster.file(expected.ordinal());require(entry.equals(expected),"ZIP member roster changed");
            interrupt(stop);require(entry.length()<=Math.max(0,staging.getUsableSpace()-RESERVE),"Insufficient extraction space");
            File output=File.createTempFile("entry-",".part",staging);
            try{
                String sha;try(MemberStream input=checked(entry,null,stop);FileOutputStream out=new FileOutputStream(output)){
                    byte[] buffer=new byte[65536];
                    for(int n;(n=input.read(buffer))!=-1;)out.write(buffer,0,n);
                    out.flush();out.getFD().sync();sha=input.proof();
                }
                require(matches(output,entry.length(),sha),"Staged ZIP member readback failed");
                return new PagedVerified(entry,output,sha);
            }catch(IOException|RuntimeException failure){output.delete();throw failure;}
        }
        @Override public synchronized void close()throws IOException{if(closed)return;closed=true;try{source.close();}finally{roster.close();}}
    }
    public static PagedSession openPaged(android.content.Context c,File source,BooleanSupplier stop)throws IOException{
        return new PagedSession(c,source,stop);
    }
    /** The existing original registry accepts only nonempty files. Empty
     * archive members are still real files and are checked here for use by
     * direct folder extraction, not silently discarded or ingested as media. */
    static boolean matches(File file,long length,String sha)throws IOException{
        if(length!=0)return NexusOriginalStore.matches(file,length,sha);
        return java.nio.file.Files.isRegularFile(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS)&&file.length()==0&&
            sha.equals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }
    public static Session open(File source,BooleanSupplier cancelled)throws IOException{return new Session(source,cancelled);}
    public static Plan inspect(File source)throws IOException{
        try(Session session=open(source,()->false)){return session.plan;}
    }
    public static List<Verified> stage(File source,File staging,Plan plan)throws IOException{
        return stage(source,staging,plan,()->false);
    }
    public static List<Verified> stage(File source,File staging,Plan plan,BooleanSupplier cancelled)throws IOException{
        require(staging.isDirectory()&&staging.list()!=null&&staging.list().length==0,"Staging must be empty");
        require(plan.bytes<=Math.max(0,staging.getUsableSpace()-RESERVE),"Insufficient extraction space");
        List<Verified> result=new ArrayList<>();
        try(Session session=open(source,cancelled)){
            for(Entry entry:plan.files)result.add(session.stageOne(entry,staging,cancelled));
            return Collections.unmodifiableList(result);
        }catch(IOException|RuntimeException e){
            for(Verified f:result)f.file.delete();
            throw e;
        }
    }
}

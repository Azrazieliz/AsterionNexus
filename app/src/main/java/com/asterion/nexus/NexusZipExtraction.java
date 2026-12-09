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
    private static Directory checkDirectory(File archive,BooleanSupplier cancelled)throws IOException{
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
            require(count==diskCount&&count>0&&count<=MAX_ENTRIES&&size<=MAX_DIRECTORY,
                "ZIP directory exceeds the supported metadata budget");
            require(offset>=0&&offset<=directoryEnd&&size==directoryEnd-offset&&size>=46L*count,
                "ZIP central directory bounds invalid");
            List<Central> rows=new ArrayList<>((int)count);
            long at=offset;boolean legacy=false;
            for(int i=0;i<count;i++){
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
                rows.add(new Central(raw,flags,method,values[0],values[1],u32(h,16),values[2],kind));
                at=metadata+name+extra+comment;
            }
            require(at==directoryEnd,"Unexpected central directory data");
            // Reject local-header aliases and overlapping member payloads.
            List<Central> order=new ArrayList<>(rows);order.sort(Comparator.comparingLong(c->c.local));
            long priorEnd=0;
            for(Central c:order){
                interrupt(cancelled);
                require(c.local>=priorEnd,"Overlapping ZIP member records");
                priorEnd=localEnd(r,c,offset);
            }
            return new Directory(rows,legacy?LEGACY:StandardCharsets.UTF_8);
        }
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

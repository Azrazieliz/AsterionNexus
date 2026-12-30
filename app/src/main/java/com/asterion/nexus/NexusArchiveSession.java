package com.asterion.nexus;

import com.github.junrar.Archive;
import com.github.junrar.rarfile.FileHeader;
import com.github.junrar.rarfile.HostSystem;
import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.zip.CRC32;
import java.security.*;
import java.text.Normalizer;

/** Shared actual archive-member session for both extraction destinations.
 * The existing ZIP and RAR4 decoders never receive an archive path as an
 * extraction destination; all member bytes are staged and verified. */
public final class NexusArchiveSession implements Closeable {
    public static final class Member {
        public final String path,originalPath;
        public final long length,crc;
        private final Object token;
        Member(String name,long bytes,long crc,Object token){
            this.originalPath=name;path=Normalizer.normalize(name,Normalizer.Form.NFC);
            length=bytes;this.crc=crc;this.token=token;
        }
    }
    public static final class Plan {
        public final String format;
        public final List<Member> files;
        public final List<String> directories;
        public final long bytes;
        public final boolean paged;
        private final NexusZipExtraction.Roster roster;
        Plan(String format,List<Member> files,List<String> dirs,long bytes){
            this.format=format;this.files=Collections.unmodifiableList(new ArrayList<>(files));
            directories=Collections.unmodifiableList(new ArrayList<>(dirs));this.bytes=bytes;this.paged=false;roster=null;
        }
        Plan(NexusZipExtraction.Roster roster){
            this.roster=roster;format="zip";bytes=roster.bytes();paged=true;
            files=Collections.unmodifiableList(new AbstractList<Member>(){
                @Override public int size(){return roster.fileCount();}
                @Override public Member get(int index){return member(roster.file(index));}
            });
            directories=Collections.unmodifiableList(new AbstractList<String>(){
                @Override public int size(){return roster.directoryCount();}
                @Override public String get(int index){return roster.directory(index);}
                @Override public boolean contains(Object path){return path instanceof String&&roster.contains((String)path,true);}
            });
        }
        private static Member member(NexusZipExtraction.PagedEntry entry){
            return new Member(entry.originalPath(),entry.length(),entry.crc(),entry);
        }
        /** Explicit caller ownership for inspection/registration after the
         * source session closes. No source bytes are retained by this lease. */
        public Closeable retain()throws IOException{return roster==null?()->{}:roster.retain();}
        public Member find(String path,long bytes,long crc)throws IOException{
            if(roster!=null){
                NexusZipExtraction.PagedEntry entry=roster.find(path);
                require(entry!=null&&entry.length()==bytes&&entry.crc()==crc,"Selected archive member changed");return member(entry);
            }
            Member found=null;for(Member entry:files)if(entry.originalPath.equals(path)&&entry.length==bytes&&entry.crc==crc){
                require(found==null,"Ambiguous selected archive member");found=entry;
            }
            require(found!=null,"Selected archive member unavailable");return found;
        }
        public boolean allNonempty(){return roster!=null?roster.allNonempty():!files.isEmpty()&&files.stream().allMatch(entry->entry.length>0);}
        List<NexusZipExtraction.Roster.Row> inspectionPage(int start,int filter,String needle,int limit){
            if(roster==null)throw new IllegalStateException("No paged archive roster");return roster.page(start,filter,needle,limit);
        }
        public boolean containsPath(String path,boolean folder){
            return roster!=null?roster.contains(path,folder):folder?directories.contains(path):files.stream().anyMatch(e->e.originalPath.equals(path));
        }
        public int childCount(String parent){return roster!=null?roster.childCount(parent):Math.toIntExact(directories.stream().filter(p->parent(p).equals(parent)).count()+
            files.stream().filter(p->parent(p.originalPath).equals(parent)).count());}
        public boolean childName(String parent,String folded){return roster!=null?roster.childName(parent,folded):
            directories.stream().anyMatch(p->parent(p).equals(parent)&&NexusZipExtraction.collisionKey(leaf(p)).equals(folded))||
            files.stream().anyMatch(p->parent(p.originalPath).equals(parent)&&NexusZipExtraction.collisionKey(leaf(p.originalPath)).equals(folded));}
        private static String parent(String path){int slash=path.lastIndexOf('/');return slash<0?"":path.substring(0,slash);}
        private static String leaf(String path){return path.substring(path.lastIndexOf('/')+1);}
    }
    public static final class Verified {
        public final Member entry;public final File file;public final String sha256;
        Verified(Member member,File file,String sha){entry=member;this.file=file;sha256=sha;}
    }
    private final NexusZipExtraction.Session zip;
    private final NexusZipExtraction.PagedSession pagedZip;
    private final Archive rar;
    private final NexusNativeRar nativeRar;
    public final Plan plan;
    private final Set<Member> admitted=Collections.newSetFromMap(new IdentityHashMap<Member,Boolean>());
    private static final long RESERVE=32L*1024*1024;
    private NexusArchiveSession(NexusZipExtraction.Session zip,Archive rar,Plan plan){
        this(zip,rar,null,plan);
    }
    private NexusArchiveSession(NexusZipExtraction.Session zip,Archive rar,NexusNativeRar nativeRar,Plan plan){
        this.zip=zip;this.pagedZip=null;this.rar=rar;this.nativeRar=nativeRar;this.plan=plan;admitted.addAll(plan.files);
    }
    private NexusArchiveSession(NexusZipExtraction.PagedSession paged){
        zip=null;pagedZip=paged;rar=null;nativeRar=null;plan=new Plan(paged.roster);
    }
    private static void require(boolean valid,String message)throws IOException{if(!valid)throw new IOException(message);}
    private static void check(BooleanSupplier stop)throws IOException{
        if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Archive extraction cancelled");
    }
    private static boolean rarMarker(byte[] b,int n){
        return n>=7&&b[0]==0x52&&b[1]==0x61&&b[2]==0x72&&b[3]==0x21&&b[4]==0x1a&&b[5]==0x07;
    }
    /** Explicit ZIP actions use the scalable validated roster. RAR and 7z
     * retain their exact established decoders and scope. */
    public static NexusArchiveSession openPaged(android.content.Context c,File source,BooleanSupplier stop)throws Exception{
        check(stop);byte[] marker=new byte[8];int n=(int)Math.min(source.length(),marker.length);
        try(DataInputStream input=new DataInputStream(new FileInputStream(source))){input.readFully(marker,0,n);}
        if(NexusSevenZipHeader.marked(marker,n)||rarMarker(marker,n))return open(source,stop);
        return new NexusArchiveSession(NexusZipExtraction.openPaged(c,source,stop));
    }
    public static NexusArchiveSession open(File source,BooleanSupplier stop)throws Exception{
        check(stop);byte[] marker=new byte[8];int n=(int)Math.min(source.length(),marker.length);
        try(DataInputStream input=new DataInputStream(new FileInputStream(source))){input.readFully(marker,0,n);}
        if(NexusSevenZipHeader.marked(marker,n)){
            NexusSevenZipHeader.verify(source,stop);
            return openNative(source,7,stop);
        }
        if(rarMarker(marker,n)){
            int generation=NexusNativeRar.generation(marker,n);
            if(generation==5)return openNative(source,generation,stop);
            // Preserve the established RAR4 decoder and its historical CRC
            // receipts. Only a source rejected by that decoder uses native RAR4.
            Archive archive=null;
            try{
                archive=NexusRarBook.extractionArchive(source,stop);
                return new NexusArchiveSession(null,archive,rarPlan(archive,stop));
            }catch(Exception e){
                if(archive!=null)try{archive.close();}catch(Exception close){e.addSuppressed(close);}
                check(stop);
                try{
                    if(!NexusRarBook.nativeRar4Eligible(source,stop))throw e;
                }catch(IOException invalid){if(invalid!=e)invalid.addSuppressed(e);throw invalid;}
                try{return openNative(source,generation,stop);}
                catch(Exception nativeFailure){nativeFailure.addSuppressed(e);throw nativeFailure;}
            }
        }
        NexusZipExtraction.Session zip=NexusZipExtraction.open(source,stop);
        try{
            List<Member> members=new ArrayList<>(zip.plan.files.size());
            for(NexusZipExtraction.Entry entry:zip.plan.files){
                check(stop);members.add(new Member(entry.originalPath,entry.length,entry.crc,entry));
            }
            return new NexusArchiveSession(zip,null,new Plan("zip",members,zip.plan.directories,zip.plan.bytes));
        }catch(Exception e){try{zip.close();}catch(Exception close){e.addSuppressed(close);}throw e;}
    }
    /** Metadata-only inventory for an independently pinned seekable source.
     * A range channel is never used for file extraction here. The exact
     * RAR/7z envelope is checked and the native/legacy roster enumerated
     * completely; the caller revalidates the selected provider revision. */
    static Plan inspectRanges(com.github.junrar.io.SeekableReadOnlyByteChannel channel,long length,BooleanSupplier stop)throws Exception{
        try(Closeable release=channel::close){
            check(stop);channel.setPosition(0);
            byte[] marker=new byte[8];int n=(int)Math.min(length,marker.length);
            require(n>=6&&channel.readFully(marker,n)==n,"Incomplete archive signature");
            channel.setPosition(0);
            if(NexusSevenZipHeader.marked(marker,n)){
                NexusSevenZipHeader.verify(channel,length,stop);
                try(NexusArchiveSession nativeSession=openNative(channel,length,7,stop)){return nativeSession.plan;}
            }
            require(rarMarker(marker,n),"Unsupported archive signature");
            int generation=NexusNativeRar.generation(marker,n);
            if(generation==4){
                // Validate physical RAR4 headers before either decoder.
                // The native route is needed for solid archives; ordinary
                // RAR4 keeps the already proven Junrar path.
                boolean requiresNative=NexusRarBook.nativeRar4Eligible(channel,length,true,stop);
                channel.setPosition(0);
                if(!requiresNative){
                    try(Archive archive=NexusRarBook.rangeExtractionArchive(channel,length,stop)){return rarPlan(archive,stop);}
                }
            }
            try(NexusArchiveSession nativeSession=openNative(channel,length,generation,stop)){return nativeSession.plan;}
        }
    }

    private static NexusArchiveSession openNative(File source,int generation,BooleanSupplier stop)throws Exception{
        var channel=new com.github.junrar.volume.FileVolume(null,source).getChannel();
        return openNative(channel,source.length(),generation,stop);
    }
    private static NexusArchiveSession openNative(com.github.junrar.io.SeekableReadOnlyByteChannel channel,
            long length,int generation,BooleanSupplier stop)throws Exception{
        NexusNativeRar decoder=new NexusNativeRar(channel,length,generation,250000,Long.MAX_VALUE,stop);
        try{
            List<Member> entries=new ArrayList<>(decoder.entries.size());
            for(NexusNativeRar.Entry entry:decoder.entries){
                check(stop);entries.add(new Member(entry.path,entry.size,NexusNativeRar.NATIVE_CHECKSUM,entry));
            }
            return new NexusArchiveSession(null,null,decoder,new Plan(generation==7?"7z":generation==5?"rar5":"rar4-native",entries,decoder.directories,decoder.expanded));
        }catch(Exception failure){decoder.close();throw failure;}
    }
    private static Plan rarPlan(Archive archive,BooleanSupplier stop)throws Exception{
        require(archive.getMainHeader()!=null&&!archive.getMainHeader().isMultiVolume()&&
            !archive.getMainHeader().isSolid()&&!archive.isPasswordProtected(),"Encrypted, multipart or solid RAR unsupported");
        List<FileHeader> headers=archive.getFileHeaders();
        require(!headers.isEmpty()&&headers.size()<=250000,"RAR metadata extent unsupported");
        List<Member> files=new ArrayList<>();Set<String> explicit=new HashSet<>(),leaves=new HashSet<>();
        Map<String,String> dirs=new LinkedHashMap<>();long total=0;
        for(FileHeader h:headers){
            check(stop);
            require(!h.isEncrypted()&&!h.isSplitBefore()&&!h.isSplitAfter()&&!h.isSolid()&&h.getRedirection()==null,
                "Encrypted, split, solid or redirected RAR member unsupported");
            String raw=h.getFileName();require(raw!=null,"Missing RAR member name");
            String name=NexusZipExtraction.safePath(raw.replace('\\','/'),h.isDirectory());
            String key=NexusZipExtraction.collisionKey(name);
            require(explicit.add(key),"Duplicate or colliding RAR member");
            int kind=h.getHostOS()==HostSystem.unix?h.getFileAttr()&0170000:0;
            require(kind==0||kind==0100000||kind==0040000,"Special RAR member unsupported");
            for(int slash=name.indexOf('/');slash>=0;slash=name.indexOf('/',slash+1)){
                String parent=name.substring(0,slash);
                require(!leaves.contains(NexusZipExtraction.collisionKey(parent)),"RAR file/directory collision");
                NexusZipExtraction.recordDirectory(dirs,parent);
            }
            long bytes=h.getFullUnpackSize(),packed=h.getFullPackSize();
            long crc=Integer.toUnsignedLong(h.getFileCRC());
            if(h.isDirectory()){
                require(kind!=0100000&&bytes==0&&packed==0&&!leaves.contains(key),"Invalid RAR directory member");
                NexusZipExtraction.recordDirectory(dirs,name);continue;
            }
            require(kind!=0040000&&!dirs.containsKey(key),"RAR file/directory collision");leaves.add(key);
            require(bytes>=0&&packed>=0&&bytes<=Long.MAX_VALUE-total,"RAR expanded extent overflow");
            long ratio=packed>Long.MAX_VALUE/200L?Long.MAX_VALUE:packed*200L;
            require(bytes<=Math.max(1024L*1024,ratio),"RAR expansion ratio exceeded");
            total+=bytes;files.add(new Member(name,bytes,crc,h));
        }
        require(!files.isEmpty()||!dirs.isEmpty(),"RAR contains no extractable members");
        return new Plan("rar4",files,new ArrayList<>(dirs.values()),total);
    }
    /** Exact source-only proof, available on the admitted paged ZIP route.
     * This is not a staged file receipt or publication. */
    public String proveOne(Member entry,BooleanSupplier stop)throws IOException{
        require(pagedZip!=null&&entry.token instanceof NexusZipExtraction.PagedEntry,"Member has no paged ZIP source proof path");
        return pagedZip.proveOne((NexusZipExtraction.PagedEntry)entry.token,stop);
    }
    public InputStream openProven(Member entry,String expectedSha,BooleanSupplier stop)throws IOException{
        require(pagedZip!=null&&entry.token instanceof NexusZipExtraction.PagedEntry,"Member has no sealed ZIP source path");
        return pagedZip.openProven((NexusZipExtraction.PagedEntry)entry.token,expectedSha,stop);
    }
    public Verified stageOne(Member entry,File staging,BooleanSupplier stop)throws Exception{
        check(stop);
        if(pagedZip!=null){
            require(entry.token instanceof NexusZipExtraction.PagedEntry,"Archive member is not admitted by this ZIP session");
            NexusZipExtraction.PagedVerified value=pagedZip.stageOne((NexusZipExtraction.PagedEntry)entry.token,staging,stop);
            return new Verified(entry,value.file(),value.sha256());
        }
        require(admitted.contains(entry),"Archive member is not admitted by this session");
        if(zip!=null){
            NexusZipExtraction.Verified value=zip.stageOne((NexusZipExtraction.Entry)entry.token,staging,stop);
            return new Verified(entry,value.file,value.sha256);
        }
        require(staging.isDirectory()&&entry.length<=Math.max(0,staging.getUsableSpace()-RESERVE),"Insufficient extraction space");
        File target=File.createTempFile("entry-",".part",staging);
        try{
            CRC32 crc=new CRC32();MessageDigest hash=MessageDigest.getInstance("SHA-256");final long[] received={0};
            try(FileOutputStream file=new FileOutputStream(target)){
                OutputStream bounded=new OutputStream(){
                    @Override public void write(int b)throws IOException{
                        check(stop);require(received[0]<entry.length,"Archive member exceeds declared extent");
                        file.write(b);crc.update(b);hash.update((byte)b);received[0]++;
                    }
                    @Override public void write(byte[] b,int offset,int size)throws IOException{
                        check(stop);require(size>=0&&size<=entry.length-received[0],"Archive member exceeds declared extent");
                        file.write(b,offset,size);crc.update(b,offset,size);hash.update(b,offset,size);received[0]+=size;
                    }
                };
                if(nativeRar!=null)nativeRar.read((NexusNativeRar.Entry)entry.token,bounded,stop);
                else rar.extractFile((FileHeader)entry.token,bounded);
                check(stop);file.flush();file.getFD().sync();
            }
            require(received[0]==entry.length&&(nativeRar!=null||crc.getValue()==entry.crc),"Archive member CRC or length mismatch");
            StringBuilder sha=new StringBuilder(64);
            for(byte b:hash.digest())sha.append(String.format(Locale.ROOT,"%02x",b&255));
            require(NexusZipExtraction.matches(target,entry.length,sha.toString()),"Archive staged member readback failed");
            return new Verified(entry,target,sha.toString());
        }catch(Exception e){target.delete();throw e;}
    }
    @Override public void close()throws IOException{if(pagedZip!=null)pagedZip.close();if(zip!=null)zip.close();if(rar!=null)rar.close();if(nativeRar!=null)nativeRar.close();}
}

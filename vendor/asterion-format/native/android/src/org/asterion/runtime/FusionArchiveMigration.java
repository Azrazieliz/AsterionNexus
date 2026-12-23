package org.asterion.runtime;

import android.os.Build;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import java.io.File;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Iterator;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.json.JSONArray;
import org.json.JSONObject;

/** Trusted Android input adapter for the owner's exact local Fusion archive.
 * It admits source bytes only. No schema guessing, canonical mapping,
 * activation, network transfer or replacement of the original archive. */
public final class FusionArchiveMigration {
    private static final int BUFFER=64*1024;
    private static final long DEFAULT_ZIP_INDEX_BYTES=32L*1024*1024;
    private FusionArchiveMigration(){}

    private static JSONObject invoke(NativePackage runtime,String operation,String expected,JSONObject source,JSONObject fields)throws IOException{
        try{
            JSONObject request=fields==null?new JSONObject():NexusCorpusClient.copy(fields);
            request.put("method","nativeCanonicalMigrate").put("operation",operation);
            if(expected!=null)request.put("expected",expected);
            if(source!=null)request.put("source",source);
            return new JSONObject(runtime.request(request.toString()));
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: native K07 migration operation",e);}
    }
    public static JSONObject status(NativePackage runtime)throws IOException{
        return invoke(runtime,"status",null,null,null);
    }
    public static JSONObject begin(NativePackage runtime,String expected,JSONObject source,JSONObject header)throws IOException{
        try{return invoke(runtime,"begin",expected,source,new JSONObject().put("header",header));}
        catch(org.json.JSONException e){throw new IOException("E_SCHEMA: owner-pinned migration header",e);}
    }
    public static JSONObject projectionPage(NativePackage runtime,String expected,JSONObject source,long ordinal,String exactPageJson)throws IOException{
        try{
            NexusCorpusClient.require(ordinal>=0&&exactPageJson!=null,"E_SCHEMA: exact owner projection page");
            return invoke(runtime,"page",expected,source,new JSONObject().put("ordinal",ordinal).put("pageJson",exactPageJson)
                .put("sha256",NexusCorpusClient.sha256Text(exactPageJson)));
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: original projection page",e);}
    }
    public static JSONObject verify(NativePackage runtime,String expected,JSONObject source,int pageSize)throws IOException{
        try{return invoke(runtime,"verify",expected,source,new JSONObject().put("pageSize",pageSize));}
        catch(org.json.JSONException e){throw new IOException("E_SCHEMA: bounded verification page",e);}
    }
    /** Verify the independent reconciliation before the host freezes any
     * writers. The proof and pinned evidence can only enter via the trusted
     * opening options; this request itself grants no authority. */
    public static JSONObject verifyInstalledReview(NativePackage runtime,String expected,JSONObject source)throws IOException{
        return invoke(runtime,"verify-installed-review",expected,source,null);
    }
    public static JSONObject verifyRecoveryReview(NativePackage runtime,String expected,JSONObject source)throws IOException{
        return invoke(runtime,"verify-recovery-review",expected,source,null);
    }
    public static JSONObject activate(NativePackage runtime,String expected,JSONObject source,String freezeReceipt)throws IOException{
        try{return invoke(runtime,"activate",expected,source,new JSONObject().put("freezeReceipt",freezeReceipt));}
        catch(org.json.JSONException e){throw new IOException("E_SCHEMA: actual legacy writer freeze receipt",e);}
    }
    public static JSONObject abort(NativePackage runtime,String expected,JSONObject source)throws IOException{
        return invoke(runtime,"abort",expected,source,null);
    }
    public static JSONObject rollback(NativePackage runtime,String expected,JSONObject source)throws IOException{
        return invoke(runtime,"rollback",expected,source,null);
    }
    /** Recovery is never implied by opening a file. The native session
     * independently enforces the exact owner grant and signed current head. */
    public static JSONObject recover(NativePackage runtime,String operation,String expected,JSONObject source,String recoveryReceipt,
            String reconciliationReceipt)throws IOException{
        try{
            NexusCorpusClient.require("pause-native".equals(operation)||"resume-native".equals(operation)||"reactivate".equals(operation),
                "E_PERMISSION: typed native recovery operation");
            return invoke(runtime,operation,expected,source,new JSONObject().put("recoveryReceipt",recoveryReceipt)
                .put("reconciliationReceipt",reconciliationReceipt==null?JSONObject.NULL:reconciliationReceipt));
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_SCHEMA: native recovery receipt",e);}
    }

    private static void check(CancellationSignal signal)throws IOException{
        NexusCorpusClient.require(!Thread.currentThread().isInterrupted(),"E_CANCELLED: original Fusion archive");
        if(signal!=null)signal.throwIfCanceled();
    }

    /** The checked bytes and the ZIP index must resolve to the same open
     * file, even if the filename is replaced between hash and enumeration. */
    static final class ArchivePin implements java.io.Closeable {
        private final ParcelFileDescriptor fd;
        private final StructStat source;
        ArchivePin(File archive,long maximumBytes)throws Exception{
            // Regular files ignore O_NONBLOCK. A retargeted FIFO cannot
            // stall admission before we reject its descriptor type.
            FileDescriptor candidate=Os.open(archive.getPath(),
                OsConstants.O_RDONLY|OsConstants.O_CLOEXEC|OsConstants.O_NONBLOCK,0);
            try{
                source=Os.fstat(candidate);
                NexusCorpusClient.require(OsConstants.S_ISREG(source.st_mode)&&source.st_size>0&&source.st_size<=maximumBytes,
                    "E_RESOURCE: authorized archive must be a bounded regular file");
                fd=ParcelFileDescriptor.dup(candidate);
            }finally{Os.close(candidate);}
        }
        void requireStable()throws IOException{
            try{
                StructStat now=Os.fstat(fd.getFileDescriptor());
                boolean same=now.st_dev==source.st_dev&&now.st_ino==source.st_ino&&now.st_size==source.st_size&&
                    now.st_mode==source.st_mode&&now.st_mtime==source.st_mtime&&now.st_ctime==source.st_ctime;
                if(same&&Build.VERSION.SDK_INT>=27){
                    same=now.st_mtim.tv_nsec==source.st_mtim.tv_nsec&&now.st_ctim.tv_nsec==source.st_ctim.tv_nsec;
                }
                NexusCorpusClient.require(same,"E_STALE: original Fusion archive changed while retained");
            }catch(ErrnoException error){throw new IOException("E_UNAVAILABLE: pinned Fusion archive descriptor",error);}
        }
        String digest(CancellationSignal signal)throws Exception{
            requireStable();MessageDigest sha=MessageDigest.getInstance("SHA-256");
            byte[] block=new byte[BUFFER];long read=0;
            while(read<source.st_size){
                check(signal);
                int n=Os.pread(fd.getFileDescriptor(),block,0,(int)Math.min(block.length,source.st_size-read),read);
                NexusCorpusClient.require(n>0,"E_STALE: truncated pinned Fusion archive");
                read+=n;sha.update(block,0,n);
            }
            requireStable();
            StringBuilder out=new StringBuilder(64);
            for(byte b:sha.digest())out.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
            return out.toString();
        }
        private static long zipValue(byte[] bytes,int index,int width)throws IOException{
            long result=0;
            for(int i=width-1;i>=0;i--)result=(result<<8)|(bytes[index+i]&255L);
            NexusCorpusClient.require(result>=0,"E_RESOURCE: ZIP index value exceeds supported file extent");
            return result;
        }
        private byte[] readAt(long start,int length,CancellationSignal signal)throws IOException{
            NexusCorpusClient.require(start>=0&&length>=0&&length<=source.st_size-start,
                "E_INTEGRITY: original ZIP directory outside pinned descriptor");
            byte[] data=new byte[length];
            try{
                for(int at=0;at<length;){
                    check(signal);
                    int n=Os.pread(fd.getFileDescriptor(),data,at,length-at,start+at);
                    NexusCorpusClient.require(n>0,"E_STALE: truncated original ZIP index");
                    at+=n;
                }
                return data;
            }catch(ErrnoException error){throw new IOException("E_UNAVAILABLE: pinned ZIP index",error);}
        }
        private void admitIndex(long maximum,CancellationSignal signal)throws IOException{
            NexusCorpusClient.require(maximum>=128*1024&&source.st_size>=22,"E_RESOURCE: bounded ZIP index workspace");
            // Maximum ordinary end record plus its 16-bit comment. Inspect
            // only small pinned ranges before ZipFile can allocate an index.
            int length=(int)Math.min(source.st_size,65535+22);long base=source.st_size-length;
            byte[] tail=readAt(base,length,signal);int end=-1;
            for(int i=length-22;i>=0;i--){
                if((i&4095)==0)check(signal);
                if(zipValue(tail,i,4)==0x06054b50L&&i+22+zipValue(tail,i+20,2)==length){
                    NexusCorpusClient.require(end<0,"E_INTEGRITY: ambiguous original ZIP end record");end=i;
                }
            }
            NexusCorpusClient.require(end>=0,"E_INTEGRITY: original ZIP end record not found");
            long endAt=base+end,entries=zipValue(tail,end+10,2),dirBytes=zipValue(tail,end+12,4),dirOffset=zipValue(tail,end+16,4);
            NexusCorpusClient.require(zipValue(tail,end+4,2)==0&&zipValue(tail,end+6,2)==0&&
                entries==zipValue(tail,end+8,2),"E_UNSUPPORTED: multi-disk Fusion ZIP");
            byte[] locator=endAt>=20?readAt(endAt-20,20,signal):null;
            if(locator!=null&&zipValue(locator,0,4)==0x07064b50L){
                    NexusCorpusClient.require(zipValue(locator,4,4)==0&&zipValue(locator,16,4)==1,
                        "E_UNSUPPORTED: multi-disk ZIP64 Fusion archive");
                    long zip64=zipValue(locator,8,8);
                    NexusCorpusClient.require(zip64<=endAt-20-56,"E_INTEGRITY: bound ZIP64 end record");
                    byte[] extended=readAt(zip64,56,signal);long record=zipValue(extended,4,8);
                    NexusCorpusClient.require(zipValue(extended,0,4)==0x06064b50L&&record>=44&&record<=endAt-20-zip64-12&&
                        zipValue(extended,16,4)==0&&zipValue(extended,20,4)==0&&zipValue(extended,24,8)==zipValue(extended,32,8),
                        "E_INTEGRITY: original single-disk ZIP64 extent");
                    long actualEntries=zipValue(extended,32,8),actualBytes=zipValue(extended,40,8),actualOffset=zipValue(extended,48,8);
                    NexusCorpusClient.require((entries==65535||entries==actualEntries)&&
                        (dirBytes==0xffffffffL||dirBytes==actualBytes)&&(dirOffset==0xffffffffL||dirOffset==actualOffset),
                        "E_INTEGRITY: contradictory ordinary and ZIP64 directory bounds");
                    entries=actualEntries;dirBytes=actualBytes;dirOffset=actualOffset;endAt=zip64;
            }else NexusCorpusClient.require(dirBytes!=0xffffffffL&&dirOffset!=0xffffffffL,"E_INTEGRITY: original ZIP64 locator absent");
            NexusCorpusClient.require(entries<=100000&&dirOffset<=endAt&&dirBytes<=endAt-dirOffset&&entries<=dirBytes/46,
                "E_INTEGRITY: original ZIP directory extent or member count");
            // Bound plausible directory rows by physical central bytes, not
            // just the untrusted claimed count (Java builds its own index).
            long maximumRows=dirBytes/46;
            NexusCorpusClient.require(dirBytes<=(maximum-128*1024)/4&&maximumRows<=(maximum-128*1024-dirBytes*4)/320,
                "E_RESOURCE: original ZIP central-directory working set");
            requireStable();
        }
        ZipFile index()throws IOException{return index(DEFAULT_ZIP_INDEX_BYTES,null);}
        ZipFile index(long maximumIndexBytes,CancellationSignal signal)throws IOException{
            requireStable();admitIndex(maximumIndexBytes,signal);
            // The Linux descriptor locator stays private and the open pin
            // outlives ZipFile and all member streams.
            ZipFile result=new ZipFile("/proc/self/fd/"+fd.getFd());
            try{requireStable();return result;}
            catch(IOException stale){try{result.close();}catch(IOException close){stale.addSuppressed(close);}throw stale;}
        }
        @Override public void close()throws IOException{fd.close();}
    }

    private static boolean admittedName(String name){
        if(name.isEmpty()||name.length()>1024||name.indexOf('\\')>=0||name.indexOf('\0')>=0)return false;
        for(String part:name.split("/",-1))if(part.isEmpty()||".".equals(part)||"..".equals(part))return false;
        return true;
    }

    /** Retain a bounded slice of the exact archive's declared raw members.
     * Exact layout/projection and later corrections remain separate signed
     * inputs. A failure changes neither active canonical authority nor the
     * historic signed archive. Retry the same member after reading status. */
    public static JSONObject retainMembers(NativePackage runtime,File authorizedArchive,JSONObject source,JSONObject exactMembers,
            String expectedRevision,String after,int maximumMembers,long maximumArchiveBytes,CancellationSignal signal)throws IOException{
        return retainMembers(runtime,authorizedArchive,source,exactMembers,expectedRevision,after,maximumMembers,
            maximumArchiveBytes,DEFAULT_ZIP_INDEX_BYTES,signal);
    }
    /** The trusted host may supply its actual admitted central-directory
     * scratch independently of the permitted archive file extent. */
    public static JSONObject retainMembers(NativePackage runtime,File authorizedArchive,JSONObject source,JSONObject exactMembers,
            String expectedRevision,String after,int maximumMembers,long maximumArchiveBytes,long maximumZipIndexBytes,
            CancellationSignal signal)throws IOException{
        NexusCorpusClient.require(runtime!=null&&maximumMembers>0&&maximumMembers<=16,
            "E_RESOURCE: bounded Fusion member receipt page");
        try(VerifiedArchive archive=openVerifiedArchive(authorizedArchive,source,exactMembers,
                maximumArchiveBytes,maximumZipIndexBytes,signal)){
            return archive.retainMembers(runtime,expectedRevision,after,maximumMembers);
        }
    }

    /** One live, process-local descriptor for one foreground continuation.
     * Each signed K07 session can reopen independently. Nothing serializable
     * stands in for re-admission when the process, grant or descriptor ends. */
    public static final class VerifiedArchive implements java.io.Closeable {
        private final ArchivePin pin;
        private final ZipFile zip;
        private final JSONObject source;
        private final ArrayList<String> order;
        private final java.util.HashMap<String,Long> sizes;
        private final CancellationSignal signal;
        private boolean closed;
        private VerifiedArchive(ArchivePin pin,ZipFile zip,JSONObject source,ArrayList<String> order,
                java.util.HashMap<String,Long> sizes,CancellationSignal signal){
            this.pin=pin;this.zip=zip;this.source=source;this.order=order;this.sizes=sizes;this.signal=signal;
        }
        void requireCurrent()throws IOException{
            NexusCorpusClient.require(!closed,"E_STALE: original archive session closed");
            check(signal);pin.requireStable();
        }
        public synchronized JSONObject retainMembers(NativePackage runtime,String expectedRevision,String after,
                int maximumMembers)throws IOException{
            try{
                requireCurrent();
                NexusCorpusClient.require(runtime!=null&&maximumMembers>0&&maximumMembers<=16,
                    "E_RESOURCE: bounded Fusion member receipt page");
                int index=after==null?0:Collections.binarySearch(order,after)+1;
                NexusCorpusClient.require(after==null||index>0,"E_SCOPE: archive continuation is not in this exact index");
                String head=expectedRevision;JSONArray receipts=new JSONArray();
                for(int n=0;index<order.size()&&n<maximumMembers;n++,index++){
                    requireCurrent();
                    String name=order.get(index);ZipEntry entry=zip.getEntry(name);long bytes=sizes.get(name);
                    NexusCorpusClient.require(entry!=null&&entry.getSize()==bytes,
                        "E_INTEGRITY: original JSON member differs from the exact declared extent");
                    JSONObject result=streamMember(runtime,pin,zip,entry,source,head,bytes,signal);
                    head=result.getString("revision");receipts.put(result);
                    if("reopen-required".equals(result.optString("sessionState"))){index++;break;}
                }
                requireCurrent();
                return new JSONObject().put("revision",head).put("receipts",receipts).put("complete",index==order.size())
                    .put("after",index==0?JSONObject.NULL:order.get(index-1)).put("authorityActivated",false);
            }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_PENDING: original member stage remains resumable",e);}
        }
        @Override public synchronized void close()throws IOException{
            if(closed)return;
            closed=true;
            try{zip.close();}finally{pin.close();}
        }
    }

    public static VerifiedArchive openVerifiedArchive(File authorizedArchive,JSONObject source,JSONObject exactMembers,
            long maximumArchiveBytes,long maximumZipIndexBytes,CancellationSignal signal)throws IOException{
        ArchivePin pin=null;ZipFile zip=null;
        try{
            check(signal);
            NexusCorpusClient.require(authorizedArchive!=null&&source!=null&&exactMembers!=null&&exactMembers.length()>0&&
                exactMembers.length()<=100000&&maximumArchiveBytes>0&&maximumZipIndexBytes>=128*1024,
                "E_RESOURCE: bounded Fusion archive verification");
            JSONObject frozen=NexusCorpusClient.copy(source);
            String expected=frozen.getString("archiveSha256");NexusCorpusClient.digest(expected);
            pin=new ArchivePin(authorizedArchive,maximumArchiveBytes);
            NexusCorpusClient.require(expected.equals(pin.digest(signal)),
                "E_INTEGRITY: original archive differs from the owner's pinned SHA-256");
            zip=pin.index(maximumZipIndexBytes,signal);
            ArrayList<String> order=new ArrayList<>();
            java.util.HashMap<String,Long> sizes=new java.util.HashMap<>();
            for(Iterator<String> keys=exactMembers.keys();keys.hasNext();){
                check(signal);
                String name=keys.next();NexusCorpusClient.require(admittedName(name),"E_SCHEMA: relative original archive member");
                JSONObject declaration=exactMembers.getJSONObject(name);
                if(!"original-zip".equals(declaration.optString("container","original-zip")))continue;
                ZipEntry entry=zip.getEntry(name);
                long bytes=declaration.getLong("bytes");
                NexusCorpusClient.require(entry!=null&&!entry.isDirectory()&&bytes>0&&entry.getSize()==bytes,
                    "E_STALE: pinned archive member absent or extent changed");
                order.add(name);sizes.put(name,bytes);
            }
            NexusCorpusClient.require(!order.isEmpty(),"E_INCOMPLETE: original ZIP member inventory");
            Collections.sort(order);
            HashSet<String> seen=new HashSet<>();Enumeration<? extends ZipEntry> entries=zip.entries();
            int scanned=0;
            while(entries.hasMoreElements()){
                check(signal);
                NexusCorpusClient.require(++scanned<=100000,"E_RESOURCE: archive entry inventory");
                ZipEntry entry=entries.nextElement();
                String raw=entry.getName();
                String name=entry.isDirectory()?raw.substring(0,raw.length()-1):raw;
                NexusCorpusClient.require(admittedName(name)&&seen.add(name),"E_INTEGRITY: ambiguous archive member name");
                // Non-JSON attachments stay in the original archive. No
                // inferred metadata or import as taxonomy.
                if(!entry.isDirectory()&&name.toLowerCase(java.util.Locale.ROOT).endsWith(".json"))
                    NexusCorpusClient.require(sizes.containsKey(name),
                        "E_INCOMPLETE: original JSON member not in the owner-pinned ZIP inventory");
            }
            NexusCorpusClient.require(seen.containsAll(order),"E_STALE: pinned archive member inventory changed");
            check(signal);pin.requireStable();
            return new VerifiedArchive(pin,zip,frozen,order,sizes,signal);
        }catch(Exception|Error failure){
            if(zip!=null)try{zip.close();}catch(IOException close){failure.addSuppressed(close);}
            if(pin!=null)try{pin.close();}catch(IOException close){failure.addSuppressed(close);}
            if(failure instanceof Error)throw (Error)failure;
            if(failure instanceof IOException)throw (IOException)failure;
            throw new IOException("E_PENDING: exact original archive stage remains resumable",failure);
        }
    }

    /** Separate owner-authorized correction or retained legacy evidence file.
     * Its exact SHA-256 and length are pinned by the same signed native
     * manifest; it is not misrepresented as a member of the original ZIP. */
    public static JSONObject retainCorrection(NativePackage runtime,File authorizedJson,JSONObject source,JSONObject exactMembers,
            String member,String expectedRevision,CancellationSignal signal)throws IOException{
        try{
            check(signal);NexusCorpusClient.require(runtime!=null&&authorizedJson!=null&&admittedName(member),"E_PERMISSION: exact authorized correction file");
            JSONObject pin=exactMembers.getJSONObject(member);
            NexusCorpusClient.require("correction-file".equals(pin.getString("container"))&&!"original".equals(pin.getString("role"))&&
                authorizedJson.isFile()&&authorizedJson.length()==pin.getLong("bytes"),"E_INTEGRITY: correction file differs from its pinned source");
            try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(authorizedJson,ParcelFileDescriptor.MODE_READ_ONLY)){
                if(signal!=null)signal.setOnCancelListener(runtime::cancel);
                try{
                    check(signal);
                    return new JSONObject(runtime.request(new JSONObject().put("method","nativeCanonicalMigrate").put("operation","retain-member")
                        .put("expected",expectedRevision).put("source",source).put("member",member).put("memberFd",fd.getFd()).toString()));
                }finally{if(signal!=null)signal.setOnCancelListener(null);}
            }
        }catch(IOException e){throw e;}catch(Exception e){throw new IOException("E_PENDING: exact correction evidence retention",e);}
    }

    private static JSONObject streamMember(NativePackage runtime,ArchivePin pin,ZipFile archive,ZipEntry entry,JSONObject source,String expected,
            long extent,CancellationSignal signal)throws Exception{
        ParcelFileDescriptor[] ends=ParcelFileDescriptor.createReliablePipe();
        AtomicReference<Exception> producerFailure=new AtomicReference<>();
        Thread producer=new Thread(()->{
            try(InputStream input=archive.getInputStream(entry)){
                OutputStream output=new ParcelFileDescriptor.AutoCloseOutputStream(ends[1]);
                byte[] block=new byte[BUFFER];long total=0;int size;
                while((size=input.read(block))!=-1){
                    check(signal);NexusCorpusClient.require(size>0&&total<=extent-size,"E_INTEGRITY: source member changed its admitted extent");
                    total+=size;
                    if(total==extent){
                        // Do not hand off the final bytes (and thus allow
                        // publication) until both source EOF and the
                        // original verified archive identity are confirmed.
                        NexusCorpusClient.require(input.read()==-1,"E_INTEGRITY: overlong original source member");
                        check(signal);pin.requireStable();
                        output.write(block,0,size);
                        break;
                    }
                    output.write(block,0,size);
                }
                NexusCorpusClient.require(total==extent,"E_INTEGRITY: truncated source member");output.close();
            }catch(Exception failure){
                producerFailure.set(failure);
                try{ends[1].closeWithError("Original Fusion archive member read failed");}catch(IOException ignored){}
            }
        },"asterion-fusion-json");
        try(ParcelFileDescriptor read=ends[0]){
            check(signal);producer.start();
            if(signal!=null)signal.setOnCancelListener(runtime::cancel);
            JSONObject query=new JSONObject().put("method","nativeCanonicalMigrate").put("operation","retain-member")
                .put("expected",expected).put("source",source).put("member",entry.getName()).put("memberFd",read.getFd());
            JSONObject result=new JSONObject(runtime.request(query.toString()));
            Exception failure=producerFailure.get();if(failure!=null)throw failure;
            return result;
        }finally{
            if(signal!=null)signal.setOnCancelListener(null);
            if(producer.isAlive())producer.interrupt();
            try{ends[1].close();}catch(IOException ignored){}
            producer.join(1000);
        }
    }
}

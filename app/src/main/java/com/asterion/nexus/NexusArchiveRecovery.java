package com.asterion.nexus;

import android.content.Context;
import android.util.AtomicFile;
import com.openlocal.office.core.FgTeraboxClient;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/** Durable member staging bound to the exact selected archive. Reopening an
 * extraction reuses only complete SHA-256-proven member bytes or their exact
 * registered location. Provider/publication recovery is independent. */
final class NexusArchiveRecovery {
    private NexusArchiveRecovery(){}
    private static void require(boolean valid,String message)throws IOException{
        if(!valid)throw new IOException(message);
    }
    private static void check(AtomicBoolean stop)throws InterruptedIOException{
        if(stop.get()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Extraction cancelled");
    }
    private static void write(AtomicFile file,JSONObject value)throws IOException{
        FileOutputStream out=null;
        try{
            out=file.startWrite();out.write(value.toString().getBytes(StandardCharsets.UTF_8));file.finishWrite(out);
        }catch(IOException|RuntimeException e){if(out!=null)file.failWrite(out);throw e;}
    }
    private static JSONObject read(AtomicFile file)throws IOException,JSONException{
        try{return new JSONObject(new String(file.readFully(),StandardCharsets.UTF_8));}
        catch(FileNotFoundException missing){
            if(file.getBaseFile().exists()||new File(file.getBaseFile().getPath()+".bak").exists())throw missing;
            return null;
        }
    }
    static String memberIdentity(String archive,String path){
        if(!archive.matches("[0-9a-f]{64}")||path.isBlank())throw new IllegalArgumentException("Invalid member identity");
        return "nexus-zip-extraction-v1:"+archive+":"+path;
    }
    private static String memberIdentity(String archive,String path,String format){
        String legacy=memberIdentity(archive,path);
        if("zip".equals(format))return legacy;
        if(!Set.of("rar4","rar5","rar4-native","7z").contains(format))throw new IllegalArgumentException("Unsupported archive member format");
        return "nexus-"+format+"-extraction-v1:"+archive+":"+path;
    }
    private static File memberFile(File stage,int i)throws IOException{
        File f=new File(stage,"member-"+i+".bin");
        require(f.getCanonicalFile().equals(f)&&!Files.isSymbolicLink(f.toPath()),"Unsafe private member stage");
        return f;
    }
    private static boolean verified(File f,long bytes,String sha)throws IOException{
        return sha.matches("[0-9a-f]{64}")&&f.isFile()&&NexusOriginalStore.matches(f,bytes,sha);
    }
    private static boolean existing(NexusRegistry registry,Context app,NexusRegistry.Item item,
            String sha,long bytes,AtomicBoolean stop)throws IOException{
        if(item==null)return false;
        require(item.sha256.equals(sha)&&item.length==bytes,"Previously registered member differs from archive proof");
        check(stop);
        try(NexusCloudRetention.ProcessingFile file=NexusCloudRetention.processingFile(app,item,stop::get)){
            return verified(file.getFile(),bytes,sha);
        }catch(Exception unavailable){
            check(stop);
            if(registry.localPresent(item))throw new IOException("Registered member integrity could not be established",unavailable);
            return false;
        }
    }
    static int run(Context app,NexusRegistry.Item original,AtomicBoolean stop,IntConsumer progress)throws Exception{
        require(original.sha256.matches("[0-9a-f]{64}")&&original.length>0,"Archive identity unavailable");
        File root=new File(app.getFilesDir(),"nexus-extractions").getCanonicalFile();
        require(root.isDirectory()||root.mkdirs()||root.isDirectory(),"Extraction directory unavailable");
        String job="nexus-zip-extraction-v1:"+original.sha256;
        File stage=new File(root,original.sha256+".members");
        require(stage.getCanonicalFile().equals(stage)&&(stage.isDirectory()||stage.mkdirs()||stage.isDirectory()),"Member stage unavailable");
        AtomicFile receipt=new AtomicFile(new File(root,original.sha256+".json"));
        try(RandomAccessFile lock=new RandomAccessFile(new File(root,original.sha256+".lock"),"rw");
            java.nio.channels.FileLock lease=lock.getChannel().lock()){
            // Only a dead lease holder can have left these uncommitted
            // decompression files. Committed member files are never reaped.
            // The stage may contain millions of individually verified
            // members. Enumerate only uncommitted scratch directories, never
            // allocate a File[] for the authoritative retained staging set.
            try(DirectoryStream<Path> leftovers=Files.newDirectoryStream(stage.toPath(),"scratch-*")){
                for(Path scratch:leftovers){
                    check(stop);if(!Files.isDirectory(scratch,LinkOption.NOFOLLOW_LINKS))continue;
                    try(DirectoryStream<Path> children=Files.newDirectoryStream(scratch,"entry-*.part")){
                        for(Path child:children)if(Files.isRegularFile(child,LinkOption.NOFOLLOW_LINKS))Files.deleteIfExists(child);
                    }
                    try{Files.delete(scratch);}catch(DirectoryNotEmptyException retained){/* Never remove unfamiliar retained files. */}
                }
            }
            return runLocked(app,original,stop,progress,job,root,stage,receipt);
        }
    }
    private static AtomicFile rowFile(File stage,int ordinal)throws IOException{
        File rows=new File(stage,"receipts");
        require(rows.getCanonicalFile().equals(rows)&&(rows.isDirectory()||rows.mkdirs()||rows.isDirectory()),"Member receipt directory unavailable");
        File target=new File(rows,ordinal+".json");
        require(target.getCanonicalFile().equals(target)&&!Files.isSymbolicLink(target.toPath()),"Unsafe private receipt");
        return new AtomicFile(target);
    }
    private static void requireRow(JSONObject row,NexusRegistry.Item original,NexusArchiveSession.Member member,int i)throws IOException,JSONException{
        require(original.sha256.equals(row.getString("archive_sha256"))&&row.getInt("ordinal")==i&&
            member.path.equals(row.getString("path"))&&member.length==row.getLong("bytes")&&
            member.crc==row.getLong("crc"),"Retained member receipt does not match exact archive directory");
        String sha=row.optString("sha256","");
        require(sha.isEmpty()||sha.matches("[0-9a-f]{64}"),"Invalid retained member proof");
    }
    private static final long SPACE_RESERVE=64L*1024*1024;
    private static long spendable(File stage){return Math.max(0,stage.getUsableSpace()-SPACE_RESERVE);}
    private static final class Registration{long bytes;int registered,queued;int reclaim;}
    private static void digestText(MessageDigest hash,String value){
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);hash.update(ByteBuffer.allocate(4).putInt(bytes.length).array());hash.update(bytes);
    }
    private static void digestLong(MessageDigest hash,long value){hash.update(ByteBuffer.allocate(8).putLong(value).array());}
    /** A complete deterministic roster seal binds every exact ordinal/member
     * source SHA to the selected archive authority. It is not a staged-byte
     * receipt or a publication assertion. */
    private static String seal(NexusRegistry.Item original,NexusArchiveSession.Plan plan,File stage,AtomicBoolean stop)throws Exception{
        MessageDigest hash;
        try{hash=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        digestText(hash,"nexus-zip-source-roster/1");digestText(hash,original.sha256);digestLong(hash,original.length);
        digestLong(hash,original.locationId);digestText(hash,original.sourceKind);digestText(hash,original.accountKey);
        digestText(hash,plan.format);digestLong(hash,plan.files.size());
        for(int i=0;i<plan.files.size();i++){
            check(stop);NexusArchiveSession.Member member=plan.files.get(i);JSONObject row=read(rowFile(stage,i));
            require(row!=null,"Missing source roster proof");requireRow(row,original,member,i);
            String sha=row.optString("sha256");require(sha.matches("[0-9a-f]{64}"),"Incomplete source roster proof");
            digestLong(hash,i);digestText(hash,member.path);digestText(hash,member.originalPath);
            digestLong(hash,member.length);digestLong(hash,member.crc);digestText(hash,sha);
        }
        StringBuilder text=new StringBuilder(64);for(byte b:hash.digest())text.append(String.format(Locale.ROOT,"%02x",b&255));return text.toString();
    }
    private static void sourceCurrent(Context app,NexusRegistry registry,NexusRegistry.Item original,AtomicBoolean stop,boolean verify)throws IOException{
        check(stop);NexusRegistry.Item current=registry.findLocation(original.locationId,original.sha256);
        require(current!=null&&current.length==original.length&&current.sourceKind.equals(original.sourceKind)&&
            current.accountKey.equals(original.accountKey),"Selected archive source authority changed");
        if("cloud-verified".equals(current.sourceKind))FgTeraboxClient.forScope(app,current.accountKey).requireScope(current.accountKey);
        if(verify)NexusCloudRetention.requireProcessingSource(app,current);
    }
    /** Reclaim only already verified private derived staging if actual
     * storage pressure requires it, while the exact sealed archive is held.
     * Normally recovered staged members are reused without decompression. */
    private static void makeRoom(File stage,NexusRegistry.Item original,NexusArchiveSession.Plan plan,int index,
                                  Registration state,AtomicBoolean stop)throws Exception{
        long need=plan.files.get(index).length;
        while(need>spendable(stage)&&state.reclaim<plan.files.size()){
            check(stop);int at=state.reclaim++;
            File target=memberFile(stage,at);if(!target.isFile())continue;
            JSONObject row=read(rowFile(stage,at));require(row!=null,"Missing sealed private stage receipt");
            NexusArchiveSession.Member member=plan.files.get(at);requireRow(row,original,member,at);
            require(row.optString("sha256").matches("[0-9a-f]{64}"),"Missing sealed private stage proof");
            // This is a private derived member in this exact job, not an
            // independently retained original. Its sealed source remains
            // available for exact re-read. No destination files are removed.
            require(target.delete(),"Could not release redundant verified member staging");
        }
        require(need<=spendable(stage),"Insufficient temporary storage for one archive member; resume after verified publication frees space");
    }
    private static void registerMembers(Context app,NexusRegistry registry,NexusRegistry.Item original,NexusArchiveSession.Plan plan,
            NexusArchiveSession liveZip,File stage,AtomicFile receipt,JSONObject journal,String job,String runToken,
            AtomicBoolean stop,IntConsumer progress,Registration state)throws Exception{
        boolean roster=liveZip!=null;
        if(roster){
            String sealed=journal.getString("roster_sha256");
            require(sealed.equals(seal(original,plan,stage,stop)),"Source roster seal changed before registration");
            sourceCurrent(app,registry,original,stop,true);
        }else{
            registry.job(job,"BYTES_COMPLETE",plan.bytes,null);registry.job(job,"VERIFIED",plan.bytes,null);
        }
        journal.put("state","REGISTERING");write(receipt,journal);
        for(int i=0;i<plan.files.size();i++){
            check(stop);if(roster)sourceCurrent(app,registry,original,stop,false);
            AtomicFile record=rowFile(stage,i);JSONObject row=read(record);
            NexusArchiveSession.Member expected=plan.files.get(i);
            require(row!=null,"Missing retained member receipt");requireRow(row,original,expected,i);
            String path=row.getString("path"),sha=row.getString("sha256");long extent=row.getLong("bytes");
            String identity=memberIdentity(original.sha256,path,plan.format);
            NexusRegistry.Item item=null;
            if(runToken.equals(row.optString("recovered_run"))){
                NexusRegistry.Item current=registry.findSourceIdentity("nexus-extraction","device",identity);
                require(current!=null&&current.locationId==row.getLong("recovered_location")&&current.sha256.equals(sha)&&current.length==extent,
                    "Previously verified member identity changed before registration");item=current;
            }
            File member=memberFile(stage,i);
            if(item==null){
                String name=path.substring(path.lastIndexOf('/')+1);
                boolean staged=verified(member,extent,sha);
                if(roster){
                    if(extent>spendable(stage)){makeRoom(stage,original,plan,i,state,stop);staged=member.isFile()&&verified(member,extent,sha);}
                    // Direct physical intake from the still-held source:
                    // original store consumes EOF, rechecks expected SHA,
                    // atomically installs and performs full readback before
                    // registration. This avoids a second private copy.
                    try(InputStream input=staged?new FileInputStream(member):liveZip.openProven(expected,sha,stop::get)){
                        item=registry.ingestForPublication(input,name,FgTeraboxClient.mime(name),
                            "nexus-extraction","device",identity,extent,sha);
                    }
                }else{
                    require(staged,"Retained member bytes changed before registration");
                    try(InputStream input=new FileInputStream(member)){
                        item=registry.ingestForPublication(input,name,FgTeraboxClient.mime(name),
                            "nexus-extraction","device",identity,extent,sha);
                    }
                }
                require(item.sha256.equals(sha)&&item.length==extent&&registry.verifyOriginal(item),"Registered member readback failed");
            }
            registry.linkDerivative(item.sha256,original.sha256,"extracted_from",identity);
            row.put("registered",true).put("location",item.locationId);write(record,row);
            state.registered++;state.bytes=Math.addExact(state.bytes,extent);
            boolean queued=NexusCloudPublication.INSTANCE.enqueueIfConnected(app,item);
            row.put("publication_queued",queued);write(record,row);if(queued)state.queued++;
            journal.put("registered",state.registered).put("publication_queued",state.queued);
            if(state.registered%64==0){
                write(receipt,journal);
                if(roster)registry.job(job,"RECEIVING",state.bytes,null);
            }
            if(member.isFile())member.delete();progress.accept(state.registered);
        }
        if(roster)sourceCurrent(app,registry,original,stop,true);
    }
    private static int runLocked(Context app,NexusRegistry.Item original,AtomicBoolean stop,IntConsumer progress,
            String job,File root,File stage,AtomicFile receipt)throws Exception{
        NexusRegistry registry=new NexusRegistry(app);
        JSONObject journal=null;Registration registration=new Registration();Closeable planLease=null;
        String runToken=UUID.randomUUID().toString();
        try{
            check(stop);
            JSONObject previous=read(receipt);
            if(previous!=null){
                require(original.sha256.equals(previous.optString("archive_sha256"))&&
                    previous.optLong("archive_bytes",-1)==original.length,"Receipt does not match selected archive");
                int version=previous.optInt("version");
                require(version>=1&&version<=3,"Unknown extraction receipt version");
                if(version<3){
                    AtomicFile legacy=new AtomicFile(new File(root,original.sha256+".legacy-v"+version+".json"));
                    if(read(legacy)==null)write(legacy,previous);
                }
            }
            NexusArchiveSession.Plan plan;
            try(NexusCloudRetention.ProcessingFile input=NexusCloudRetention.processingFile(app,original,stop::get)){
                File archive=input.getFile();
                require(NexusOriginalStore.matches(archive,original.length,original.sha256),"Archive changed before extraction");
                try(NexusArchiveSession session=NexusArchiveSession.openPaged(app,archive,stop::get)){
                plan=session.plan;planLease=plan.retain();
                if(!"zip".equals(plan.format))job="nexus-"+plan.format+"-extraction-v1:"+original.sha256;
                registry.job(job,"QUEUED",0,null);
                require(plan.allNonempty(),
                    "This archive contains empty files; extract to an authorized folder to preserve them exactly");
                JSONArray old=previous!=null&&previous.optInt("version")<3?previous.optJSONArray("members"):null;
                if(previous!=null){
                    require(previous.optInt("member_count")==plan.files.size()&&
                        previous.optString("format","zip").equals(plan.format),"Archive member count or format differs");
                    if(previous.optInt("version")<3)require(old!=null&&(old.length()==0||old.length()==plan.files.size()),
                        "Incomplete archive member manifest");
                }
                // Validate legacy rows first, then migrate individually. A
                // crash before the small v3 root is committed leaves the old
                // complete manifest available and migration idempotent.
                if(old!=null&&old.length()>0)for(int i=0;i<plan.files.size();i++){
                    check(stop);
                    NexusArchiveSession.Member member=plan.files.get(i);
                    JSONObject before=old.getJSONObject(i);
                    require(member.path.equals(before.getString("path"))&&member.length==before.getLong("bytes")&&
                        (!before.has("crc")||member.crc==before.getLong("crc")),"Retained member does not match archive directory");
                    String sha=before.optString("sha256","");
                    require(sha.isEmpty()||sha.matches("[0-9a-f]{64}"),"Invalid retained member proof");
                }
                long additional=0;
                for(int i=0;i<plan.files.size();i++){
                    check(stop);
                    NexusArchiveSession.Member member=plan.files.get(i);
                    AtomicFile record=rowFile(stage,i);
                    JSONObject row=read(record);
                    if(row==null){
                        row=new JSONObject().put("archive_sha256",original.sha256).put("ordinal",i)
                            .put("path",member.path).put("bytes",member.length).put("crc",member.crc);
                        if(old!=null&&old.length()>0){
                            JSONObject before=old.getJSONObject(i);
                            String sha=before.optString("sha256","");
                            if(!sha.isEmpty())row.put("sha256",sha);
                            if(before.has("registered"))row.put("registered",before.getBoolean("registered"));
                            if(before.has("location"))row.put("location",before.getLong("location"));
                            if(before.has("publication_queued"))row.put("publication_queued",before.getBoolean("publication_queued"));
                        }
                        write(record,row);
                    }else{
                        requireRow(row,original,member,i);
                        if(old!=null&&old.length()>0){
                            String sha=old.getJSONObject(i).optString("sha256","");
                            require(sha.isEmpty()||sha.equals(row.optString("sha256","")),"Legacy member proof differs from migrated row");
                        }
                    }
                    if(plan.paged){
                        File target=memberFile(stage,i);String known=row.optString("sha256","");
                        boolean already=known.matches("[0-9a-f]{64}")&&target.isFile()&&target.length()==member.length;
                        if(!already&&!known.isEmpty()){
                            NexusRegistry.Item item=registry.findSourceIdentity("nexus-extraction","device",memberIdentity(original.sha256,member.path,plan.format));
                            already=item!=null&&item.sha256.equals(known)&&item.length==member.length;
                        }
                        if(!already)additional=Math.addExact(additional,member.length);
                    }
                }
                boolean low=plan.paged&&(additional>spendable(stage)||previous!=null&&"source-roster".equals(previous.optString("verification_mode")));
                boolean previousSealed=low&&previous!=null&&previous.optString("roster_sha256").matches("[0-9a-f]{64}")&&
                    previous.optLong("roster_source_location",-1)==original.locationId&&
                    original.sourceKind.equals(previous.optString("roster_source_kind"))&&original.accountKey.equals(previous.optString("roster_source_account"));
                String priorSeal=previousSealed?previous.getString("roster_sha256"):null;
                if(previousSealed)require(priorSeal.equals(seal(original,plan,stage,stop)),"Retained source roster seal differs");
                journal=new JSONObject().put("version",3).put("archive_sha256",original.sha256)
                    .put("archive_name",original.displayName).put("archive_bytes",original.length)
                    .put("state","VERIFYING").put("format",plan.format).put("member_count",plan.files.size()).put("expanded_bytes",plan.bytes);
                journal.put("verification_mode",low?"source-roster":"staged");
                if(previousSealed)journal.put("roster_sha256",priorSeal).put("roster_source_location",original.locationId)
                    .put("roster_source_kind",original.sourceKind).put("roster_source_account",original.accountKey);
                write(receipt,journal);registry.job(job,"RECEIVING",0,null);
                for(int i=0;i<plan.files.size();i++){
                    check(stop);
                    NexusArchiveSession.Member member=plan.files.get(i);
                    AtomicFile record=rowFile(stage,i);
                    JSONObject row=read(record);
                    require(row!=null,"Missing retained member receipt");requireRow(row,original,member,i);
                    File target=memberFile(stage,i);
                    String sha=row.optString("sha256","");
                    if(!sha.isEmpty()){
                        NexusRegistry.Item item=registry.findSourceIdentity("nexus-extraction","device",
                            memberIdentity(original.sha256,member.path,plan.format));
                        if(existing(registry,app,item,sha,member.length,stop)){
                            // Bind the already verified retained identity to
                            // this run's receipt, not a whole-archive heap list.
                            row.put("recovered_run",runToken).put("recovered_location",item.locationId);write(record,row);continue;
                        }
                        if(verified(target,member.length,sha))continue;
                    }
                    // All unregistered or missing members must be verified
                    // before any new member is handed to the registry. Only
                    // choose source-roster mode under actual storage pressure
                    // (or resume its previously established contract).
                    if(plan.paged&&!low&&member.length>spendable(stage)){
                        low=true;journal.put("verification_mode","source-roster");write(receipt,journal);
                    }
                    if(low){
                        String proved=previousSealed&&!sha.isEmpty()?sha:session.proveOne(member,stop::get);
                        require(sha.isEmpty()||sha.equals(proved),"ZIP source member no longer matches retained proof");
                        row.put("sha256",proved).put("source_proof",true);write(record,row);
                        // No staged output is claimed. Preserve other valid
                        // staged members until actual registration pressure.
                        if(target.exists())require(target.delete(),"Invalid private member stage could not be replaced");
                        continue;
                    }
                    File scratch=Files.createTempDirectory(stage.toPath(),"scratch-").toFile();
                    try{
                        NexusArchiveSession.Verified value=session.stageOne(member,scratch,stop::get);
                        require(sha.isEmpty()||sha.equals(value.sha256),"Archive member no longer matches retained proof");
                        if(target.exists())require(target.delete(),"Invalid private stage could not be replaced");
                        Files.move(value.file.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
                        require(verified(target,member.length,value.sha256),"Committed member stage failed readback");
                        row.put("sha256",value.sha256);write(record,row);
                    }finally{
                        File[] files=scratch.listFiles();
                        if(files!=null)for(File f:files)if(f.isFile())f.delete();
                        scratch.delete();
                    }
                }
                require(NexusOriginalStore.matches(archive,original.length,original.sha256),"Archive changed during extraction");
                if(low){
                    String sealed=seal(original,plan,stage,stop);
                    journal.put("state","SOURCE_ROSTER_VERIFIED").put("roster_sha256",sealed)
                        .put("roster_source_location",original.locationId).put("roster_source_kind",original.sourceKind)
                        .put("roster_source_account",original.accountKey);write(receipt,journal);
                    // The entire source roster is now proven. Keep the
                    // exact original/session open for the second physical
                    // pass and register only matching member streams.
                    registerMembers(app,registry,original,plan,session,stage,receipt,journal,job,runToken,stop,progress,registration);
                    require(NexusOriginalStore.matches(archive,original.length,original.sha256),"Archive changed during registration");
                }
                }
            }
            if(!"source-roster".equals(journal.optString("verification_mode")))
                registerMembers(app,registry,original,plan,null,stage,receipt,journal,job,runToken,stop,progress,registration);
            journal.put("state","INDEXED").put("registered",registration.registered).put("publication_queued",registration.queued);write(receipt,journal);
            registry.job(job,"INDEXED",registration.bytes,null);
            return registration.registered;
        }catch(Exception failure){
            if(journal!=null)try{
                boolean stopped=stop.get()||failure instanceof InterruptedIOException||Thread.currentThread().isInterrupted();
                journal.put("state",stopped?"INTERRUPTED":"INCOMPLETE").put("registered",registration.registered)
                    .put("error",failure.getClass().getSimpleName());write(receipt,journal);
            }catch(Exception retained){failure.addSuppressed(retained);}
            try{registry.job(job,"FAILED",registration.bytes,failure.getClass().getSimpleName());}
            catch(Exception retained){failure.addSuppressed(retained);}
            throw failure;
        }finally{if(planLease!=null)planLease.close();}
    }
}

package com.asterion.nexus;

import android.content.Context;
import android.util.AtomicFile;
import com.openlocal.office.core.FgTeraboxClient;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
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
    private static int runLocked(Context app,NexusRegistry.Item original,AtomicBoolean stop,IntConsumer progress,
            String job,File root,File stage,AtomicFile receipt)throws Exception{
        NexusRegistry registry=new NexusRegistry(app);
        JSONObject journal=null;long bytes=0;int registered=0;Closeable planLease=null;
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
                }
                journal=new JSONObject().put("version",3).put("archive_sha256",original.sha256)
                    .put("archive_name",original.displayName).put("archive_bytes",original.length)
                    .put("state","VERIFYING").put("format",plan.format).put("member_count",plan.files.size()).put("expanded_bytes",plan.bytes);
                write(receipt,journal);
                registry.job(job,"RECEIVING",0,null);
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
                    // before any new member is handed to the registry.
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
                }
                require(NexusOriginalStore.matches(archive,original.length,original.sha256),"Archive changed during extraction");
            }
            registry.job(job,"BYTES_COMPLETE",plan.bytes,null);
            registry.job(job,"VERIFIED",plan.bytes,null);
            journal.put("state","REGISTERING");write(receipt,journal);
            int queuedCount=0;
            for(int i=0;i<plan.files.size();i++){
                check(stop);
                AtomicFile record=rowFile(stage,i);
                JSONObject row=read(record);
                require(row!=null,"Missing retained member receipt");requireRow(row,original,plan.files.get(i),i);
                String path=row.getString("path"),sha=row.getString("sha256");
                long extent=row.getLong("bytes");
                String identity=memberIdentity(original.sha256,path,plan.format);
                NexusRegistry.Item item=null;
                if(runToken.equals(row.optString("recovered_run"))){
                    NexusRegistry.Item current=registry.findSourceIdentity("nexus-extraction","device",identity);
                    require(current!=null&&current.locationId==row.getLong("recovered_location")&&current.sha256.equals(sha)&&current.length==extent,
                        "Previously verified member identity changed before registration");
                    item=current;
                }
                File member=memberFile(stage,i);
                if(item==null){
                    require(verified(member,extent,sha),"Retained member bytes changed before registration");
                    String name=path.substring(path.lastIndexOf('/')+1);
                    try(InputStream in=new FileInputStream(member)){
                        item=registry.ingestForPublication(in,name,FgTeraboxClient.mime(name),
                            "nexus-extraction","device",identity,extent,sha);
                    }
                    require(item.sha256.equals(sha)&&item.length==extent&&registry.verifyOriginal(item),"Registered member readback failed");
                }
                registry.linkDerivative(item.sha256,original.sha256,"extracted_from",identity);
                row.put("registered",true).put("location",item.locationId);write(record,row);
                registered++;bytes=Math.addExact(bytes,extent);
                // The queue retains previously assigned account obligations.
                boolean queued=NexusCloudPublication.INSTANCE.enqueueIfConnected(app,item);
                row.put("publication_queued",queued);write(record,row);
                if(queued)queuedCount++;
                // Keep the summary small and separate from authoritative
                // per-member receipts. Recovery does not trust aggregate totals.
                journal.put("registered",registered).put("publication_queued",queuedCount);
                if(registered%64==0)write(receipt,journal);
                if(member.isFile())member.delete();
                progress.accept(registered);
            }
            journal.put("state","INDEXED").put("registered",registered).put("publication_queued",queuedCount);write(receipt,journal);
            registry.job(job,"INDEXED",bytes,null);
            return registered;
        }catch(Exception failure){
            if(journal!=null)try{
                boolean stopped=stop.get()||failure instanceof InterruptedIOException||Thread.currentThread().isInterrupted();
                journal.put("state",stopped?"INTERRUPTED":"INCOMPLETE").put("registered",registered)
                    .put("error",failure.getClass().getSimpleName());write(receipt,journal);
            }catch(Exception retained){failure.addSuppressed(retained);}
            try{registry.job(job,"FAILED",bytes,failure.getClass().getSimpleName());}
            catch(Exception retained){failure.addSuppressed(retained);}
            throw failure;
        }finally{if(planLease!=null)planLease.close();}
    }
}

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
            File[] leftovers=stage.listFiles();
            if(leftovers!=null)for(File scratch:leftovers){
                if(!scratch.getName().startsWith("scratch-")||!Files.isDirectory(scratch.toPath(),LinkOption.NOFOLLOW_LINKS))continue;
                File[] children=scratch.listFiles();
                if(children!=null)for(File child:children)
                    if(child.getName().startsWith("entry-")&&child.getName().endsWith(".part")&&
                        Files.isRegularFile(child.toPath(),LinkOption.NOFOLLOW_LINKS))child.delete();
                scratch.delete();
            }
            return runLocked(app,original,stop,progress,job,root,stage,receipt);
        }
    }
    private static int runLocked(Context app,NexusRegistry.Item original,AtomicBoolean stop,IntConsumer progress,
            String job,File root,File stage,AtomicFile receipt)throws Exception{
        NexusRegistry registry=new NexusRegistry(app);
        JSONObject journal=null;long bytes=0;int registered=0;
        try{
            check(stop);
            JSONObject previous=read(receipt);
            if(previous!=null){
                require(original.sha256.equals(previous.optString("archive_sha256"))&&
                    previous.optLong("archive_bytes",-1)==original.length,"Receipt does not match selected archive");
                require(previous.optInt("version")==1||previous.optInt("version")==2,"Unknown extraction receipt version");
                if(previous.optInt("version")==1){
                    AtomicFile legacy=new AtomicFile(new File(root,original.sha256+".legacy-v1.json"));
                    if(read(legacy)==null)write(legacy,previous);
                }
            }
            JSONArray entries=new JSONArray();
            ArrayList<NexusRegistry.Item> recovered=new ArrayList<>();
            registry.job(job,"QUEUED",0,null);
            NexusZipExtraction.Plan plan;
            try(NexusCloudRetention.ProcessingFile input=NexusCloudRetention.processingFile(app,original,stop::get)){
                File archive=input.getFile();
                require(NexusOriginalStore.matches(archive,original.length,original.sha256),"Archive changed before extraction");
                try(NexusZipExtraction.Session session=NexusZipExtraction.open(archive,stop::get)){
                plan=session.plan;
                require(!plan.files.isEmpty()&&plan.files.stream().allMatch(member->member.length>0),
                    "This archive contains empty files; extract to an authorized folder to preserve them exactly");
                JSONArray old=previous==null?new JSONArray():previous.optJSONArray("members");
                require(old!=null,"Missing extraction member journal");
                if(previous!=null)require(previous.optInt("member_count")==plan.files.size(),"Archive member count differs");
                require(old.length()==0||old.length()==plan.files.size(),"Incomplete archive member manifest");
                for(int i=0;i<plan.files.size();i++){
                    NexusZipExtraction.Entry member=plan.files.get(i);
                    JSONObject row=new JSONObject().put("path",member.path).put("bytes",member.length).put("crc",member.crc);
                    if(old.length()>0){
                        JSONObject before=old.getJSONObject(i);
                        require(member.path.equals(before.getString("path"))&&member.length==before.getLong("bytes")&&
                            (!before.has("crc")||member.crc==before.getLong("crc")),"Retained member does not match archive directory");
                        String sha=before.optString("sha256","");
                        if(!sha.isEmpty()){
                            require(sha.matches("[0-9a-f]{64}"),"Invalid retained member proof");
                            row.put("sha256",sha);
                        }
                    }
                    entries.put(row);recovered.add(null);
                }
                journal=new JSONObject().put("version",2).put("archive_sha256",original.sha256)
                    .put("archive_name",original.displayName).put("archive_bytes",original.length)
                    .put("state","VERIFYING").put("member_count",entries.length()).put("members",entries);
                write(receipt,journal);
                registry.job(job,"RECEIVING",0,null);
                for(int i=0;i<plan.files.size();i++){
                    check(stop);
                    NexusZipExtraction.Entry member=plan.files.get(i);
                    JSONObject row=entries.getJSONObject(i);
                    File target=memberFile(stage,i);
                    String sha=row.optString("sha256","");
                    if(!sha.isEmpty()){
                        NexusRegistry.Item item=registry.findSourceIdentity("nexus-extraction","device",
                            memberIdentity(original.sha256,member.path));
                        if(existing(registry,app,item,sha,member.length,stop)){
                            recovered.set(i,item);continue;
                        }
                        if(verified(target,member.length,sha))continue;
                    }
                    // All unregistered or missing members must be verified
                    // before any new member is handed to the registry.
                    File scratch=Files.createTempDirectory(stage.toPath(),"scratch-").toFile();
                    try{
                        NexusZipExtraction.Verified value=session.stageOne(member,scratch,stop::get);
                        require(sha.isEmpty()||sha.equals(value.sha256),"Archive member no longer matches retained proof");
                        if(target.exists())require(target.delete(),"Invalid private stage could not be replaced");
                        Files.move(value.file.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
                        require(verified(target,member.length,value.sha256),"Committed member stage failed readback");
                        row.put("sha256",value.sha256);write(receipt,journal);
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
            for(int i=0;i<entries.length();i++){
                check(stop);
                JSONObject row=entries.getJSONObject(i);
                String path=row.getString("path"),sha=row.getString("sha256");
                long extent=row.getLong("bytes");
                String identity=memberIdentity(original.sha256,path);
                NexusRegistry.Item item=recovered.get(i);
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
                row.put("registered",true).put("location",item.locationId);
                registered++;bytes=Math.addExact(bytes,extent);
                journal.put("registered",registered);write(receipt,journal);
                // The queue retains previously assigned account obligations.
                boolean queued=NexusCloudPublication.INSTANCE.enqueueIfConnected(app,item);
                row.put("publication_queued",queued);write(receipt,journal);
                if(member.isFile())member.delete();
                progress.accept(registered);
            }
            journal.put("state","INDEXED");write(receipt,journal);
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
        }
    }
}

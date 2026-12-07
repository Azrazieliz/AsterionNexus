package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import android.widget.*;
import com.openlocal.office.core.FgTeraboxClient;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Contextual archive action. Uses the existing verified-content registry and
 * job ledger; all paths in the receipt are metadata, never destination paths. */
public final class NexusArchiveOperation {
    private static final ExecutorService WORK=Executors.newSingleThreadExecutor();
    private NexusArchiveOperation(){}
    public static boolean available(Context context,Uri uri){
        return uri!=null&&(context.getPackageName()+".library").equals(uri.getAuthority())
            &&uri.getPathSegments().size()==2&&"original".equals(uri.getPathSegments().get(0));
    }
    public static boolean extractable(Context context,Uri uri){
        return available(context,uri)||uri!=null&&FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority());
    }
    private static NexusRegistry.Item source(Context app,Uri uri,String name,String mime,AtomicBoolean cancelled)throws IOException{
        if(FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())){
            NexusRegistry registry=new NexusRegistry(app);
            String known=NexusCloudIdentity.INSTANCE.known(app,uri);
            NexusRegistry.Item item=known==null?null:registry.find(known);
            if(item!=null)return item;
            return NexusCloudIdentity.INSTANCE.verify(app,uri,name,mime,
                ()->cancelled.get()||Thread.currentThread().isInterrupted(),(done,total)->kotlin.Unit.INSTANCE);
        }
        if(!available(app,uri))throw new IOException("Verified archive unavailable");
        NexusRegistry.Item item=new NexusRegistry(app).find(uri.getLastPathSegment());
        if(item==null)throw new IOException("Verified archive unavailable");
        return item;
    }
    private static void write(AtomicFile file,JSONObject value)throws IOException{
        FileOutputStream out=null;
        try{
            out=file.startWrite();
            out.write(value.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        }catch(IOException|RuntimeException e){
            if(out!=null)file.failWrite(out);
            throw e;
        }
    }
    private static void notify(Activity activity,String title,String message){
        activity.runOnUiThread(()->{
            if(!activity.isFinishing()&&!activity.isDestroyed())
                new AlertDialog.Builder(activity).setTitle(title).setMessage(message)
                    .setPositiveButton("Close",null).show();
        });
    }
    public static void show(Activity activity,Uri uri,String name,String mime){
        Context app=activity.getApplicationContext();
        if(!extractable(app,uri)){notify(activity,"Extract archive","Open a verified archive first.");return;}
        AtomicBoolean cancelled=new AtomicBoolean();
        AlertDialog loading=new AlertDialog.Builder(activity).setTitle("Extract archive")
            .setMessage("Reading the selected original to list its contents")
            .setNegativeButton("Cancel",(dialog,which)->cancelled.set(true)).create();
        loading.setOnCancelListener(dialog->cancelled.set(true));
        loading.show();
        WORK.execute(()->{
            try{
                NexusRegistry.Item original=source(app,uri,name,mime,cancelled);
                NexusZipExtraction.Plan plan;
                try(NexusCloudRetention.ProcessingFile input=NexusCloudRetention.processingFile(app,original,
                        cancelled::get)){
                    plan=NexusZipExtraction.inspect(input.getFile());
                }
                StringBuilder summary=new StringBuilder()
                    .append(plan.files.size()).append(" files · ")
                    .append(android.text.format.Formatter.formatFileSize(app,plan.bytes)).append(" expanded\n\n");
                for(int i=0;i<Math.min(plan.files.size(),30);i++)
                    summary.append(plan.files.get(i).path).append('\n');
                if(plan.files.size()>30)summary.append("… ").append(plan.files.size()-30).append(" more\n");
                summary.append("\nVerified files will be queued for TeraBox. The original archive is retained.");
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()||cancelled.get())return;
                    loading.dismiss();
                    new AlertDialog.Builder(activity).setTitle("Extract verified files")
                        .setMessage(summary.toString()).setNegativeButton("Cancel",null)
                        .setPositiveButton("Extract",(dialog,which)->begin(activity,original)).show();
                });
            }catch(Exception e){
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()||cancelled.get())return;
                    loading.dismiss();
                    notify(activity,"Archive unavailable",String.valueOf(e.getMessage()));
                });
            }
        });
    }
    private static void begin(Activity activity,NexusRegistry.Item original){
        Context app=activity.getApplicationContext();
        AtomicBoolean cancelled=new AtomicBoolean();
        AlertDialog progress=new AlertDialog.Builder(activity).setTitle("Extracting files")
            .setMessage("Verifying all member bytes before registration")
            .setNegativeButton("Cancel",(d,w)->cancelled.set(true)).create();
        progress.setOnCancelListener(d->cancelled.set(true));
        progress.show();
        WORK.execute(()->{
            String job="nexus-zip-extraction-v1:"+original.sha256;
            NexusRegistry registry=new NexusRegistry(app);
            File stage=null;int registered=0;long bytes=0;
            AtomicFile receipt=null;JSONObject journal=new JSONObject();
            try{
                registry.job(job,"QUEUED",0,null);
                NexusZipExtraction.Plan plan;
                List<NexusZipExtraction.Verified> files;
                JSONArray entries=new JSONArray();
                try(NexusCloudRetention.ProcessingFile input=NexusCloudRetention.processingFile(app,original,cancelled::get)){
                    File archive=input.getFile();
                    plan=NexusZipExtraction.inspect(archive);
                    if(cancelled.get())throw new InterruptedIOException("Extraction cancelled");
                    File root=new File(app.getFilesDir(),"nexus-extractions");
                    if(!root.isDirectory()&&!root.mkdirs())throw new IOException("Receipt directory unavailable");
                    receipt=new AtomicFile(new File(root,original.sha256+".json"));
                    journal.put("version",1).put("archive_sha256",original.sha256)
                        .put("archive_name",original.displayName).put("archive_bytes",original.length)
                        .put("state","VERIFYING").put("member_count",plan.files.size()).put("members",entries);
                    write(receipt,journal);
                    stage=Files.createTempDirectory(app.getCacheDir().toPath(),"nexus-extract-").toFile();
                    registry.job(job,"RECEIVING",0,null);
                    files=NexusZipExtraction.stage(archive,stage,plan,cancelled::get);
                    if(!NexusOriginalStore.matches(archive,original.length,original.sha256))
                        throw new IOException("Archive source changed during extraction");
                }
                registry.job(job,"BYTES_COMPLETE",plan.bytes,null);
                registry.job(job,"VERIFIED",plan.bytes,null);
                for(NexusZipExtraction.Verified file:files){
                    entries.put(new JSONObject().put("path",file.entry.path)
                        .put("sha256",file.sha256).put("bytes",file.entry.length));
                }
                journal.put("state","REGISTERING");write(receipt,journal);
                for(NexusZipExtraction.Verified file:files){
                    if(cancelled.get())throw new InterruptedIOException("Extraction cancelled");
                    String name=file.entry.path.substring(file.entry.path.lastIndexOf('/')+1);
                    String type=FgTeraboxClient.mime(name);
                    NexusRegistry.Item result;
                    try(InputStream input=new FileInputStream(file.file)){
                        result=registry.ingestForPublication(input,name,type,"nexus-extraction","device",
                            job+":"+file.entry.path,file.entry.length,file.sha256);
                    }
                    if(!NexusOriginalStore.matches(registry.original(result),result.length,result.sha256))
                        throw new IOException("Registered member readback failed");
                    registry.linkDerivative(result.sha256,original.sha256,"extracted_from",job+":"+file.entry.path);
                    registered++;bytes+=result.length;
                    JSONObject member=entries.getJSONObject(registered-1);
                    member.put("registered",true);
                    // Keep each verified member recoverable even if extraction is interrupted.
                    journal.put("registered",registered);write(receipt,journal);
                    boolean queued=NexusCloudPublication.INSTANCE.enqueueIfConnected(app,result);
                    member.put("publication_queued",queued);
                    write(receipt,journal);
                    final int completed=registered;
                    activity.runOnUiThread(()->{
                        if(progress.isShowing())progress.setMessage(completed+" / "+files.size()+" files verified and registered");
                    });
                    file.file.delete();
                }
                journal.put("state","INDEXED");write(receipt,journal);
                registry.job(job,"INDEXED",bytes,null);
                // The normal recovery scheduler handles retained members whose
                // publication destination was unavailable during registration.
                final int count=registered;
                activity.runOnUiThread(()->{if(progress.isShowing())progress.dismiss();});
                notify(activity,"Extraction complete",count+" files verified. Check activity for TeraBox publication.");
            }catch(Exception error){
                boolean stopped=cancelled.get()||error instanceof InterruptedIOException||Thread.currentThread().isInterrupted();
                try{registry.job(job,"FAILED",bytes,stopped?"ExtractionInterrupted":error.getClass().getSimpleName());}catch(Exception ignored){}
                if(receipt!=null)try{
                    journal.put("state",stopped?"INTERRUPTED":"INCOMPLETE").put("registered",registered)
                        .put("error",error.getClass().getSimpleName());write(receipt,journal);
                }catch(Exception ignored){}
                activity.runOnUiThread(()->{if(progress.isShowing())progress.dismiss();});
                notify(activity,"Extraction incomplete",registered+" files registered during this attempt. Retry is safe. "+error.getMessage());
            }finally{
                if(stage!=null){File[] files=stage.listFiles();if(files!=null)for(File f:files)f.delete();stage.delete();}
            }
        });
    }
}

package com.asterion.nexus;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.net.Uri;
import android.widget.*;
import com.openlocal.office.core.FgTeraboxClient;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;
import java.io.*;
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
    public static boolean supported(String mime,String name){
        String type=mime==null?"":mime.toLowerCase(java.util.Locale.ROOT);
        String filename=name==null?"":name.toLowerCase(java.util.Locale.ROOT);
        return java.util.Set.of("application/zip","application/x-zip-compressed","application/vnd.comicbook+zip",
            "application/x-cbz","application/vnd.rar","application/x-rar-compressed","application/x-rar",
            "application/vnd.comicbook-rar","application/x-cbr","application/x-7z-compressed").contains(type)||
            filename.endsWith(".zip")||filename.endsWith(".cbz")||filename.endsWith(".rar")||filename.endsWith(".cbr")||filename.endsWith(".7z");
    }
    public static boolean extractable(Context context,Uri uri){
        return available(context,uri)||uri!=null&&(FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())||
            NexusArchiveSource.deviceGrant(context,uri));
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
                NexusArchiveSource.Selection selection;
                NexusArchiveSession.Plan plan;
                try(NexusArchiveSource.Lease input=NexusArchiveSource.open(app,uri,name,mime,cancelled);
                    NexusArchiveSession session=NexusArchiveSession.open(input.getFile(),cancelled::get)){
                    selection=input.getSelection();plan=session.plan;
                }
                StringBuilder summary=new StringBuilder()
                    .append(plan.files.size()).append(" files · ").append(plan.directories.size()).append(" folders · ")
                    .append(android.text.format.Formatter.formatFileSize(app,plan.bytes)).append(" expanded\n\n");
                for(int i=0;i<Math.min(plan.files.size(),30);i++)
                    summary.append(plan.files.get(i).originalPath).append('\n');
                if(plan.files.size()>30)summary.append("… ").append(plan.files.size()-30).append(" more\n");
                summary.append("\nExtract to a connected folder to preserve paths and empty members. The original archive is retained.");
                boolean flatAllowed=selection.getRegistered()!=null&&!plan.files.isEmpty()&&
                    plan.files.stream().allMatch(member->member.length>0);
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()||cancelled.get())return;
                    loading.dismiss();
                    AlertDialog.Builder choice=new AlertDialog.Builder(activity).setTitle("Extract archive")
                        .setMessage(summary.toString()).setNegativeButton("Cancel",null)
                        .setPositiveButton("Extract to folder",(dialog,which)->NexusArchiveFolderExtraction.choose(activity,selection));
                    if(flatAllowed)choice.setNeutralButton("Add files to Library",(dialog,which)->
                        new AlertDialog.Builder(activity).setTitle("Add individual files?")
                            .setMessage("Individual nonempty files are registered and queued for TeraBox. This does not create the archive's folder layout. Use Extract to folder to preserve it.")
                            .setNegativeButton("Cancel",null).setPositiveButton("Add",(d,w)->begin(activity,selection.getRegistered())).show());
                    choice.show();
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
            try{
                int count=NexusArchiveRecovery.run(app,original,cancelled,completed->
                    activity.runOnUiThread(()->{
                        if(progress.isShowing())progress.setMessage(completed+" members verified and registered");
                    }));
                activity.runOnUiThread(()->{if(progress.isShowing())progress.dismiss();});
                notify(activity,"Extraction complete",count+" files verified. Check activity for TeraBox publication.");
            }catch(Exception error){
                activity.runOnUiThread(()->{if(progress.isShowing())progress.dismiss();});
                notify(activity,"Extraction incomplete","Verified member proofs and registered originals are retained. Reopen this exact archive to resume. "+error.getMessage());
            }
        });
    }
}

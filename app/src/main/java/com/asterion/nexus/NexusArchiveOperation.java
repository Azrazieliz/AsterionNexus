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
            Closeable retained=null;
            try{
                NexusArchiveSource.Selection selection;
                NexusArchiveSession.Plan plan;
                try(NexusArchiveSource.Lease input=NexusArchiveSource.open(app,uri,name,mime,cancelled);
                    NexusArchiveSession session=NexusArchiveSession.openPaged(app,input.getFile(),cancelled::get)){
                    selection=input.getSelection();plan=session.plan;retained=plan.retain();
                }
                boolean flatAllowed=selection.getRegistered()!=null&&plan.allNonempty();
                Closeable lease=retained;
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()||cancelled.get()){close(lease);return;}
                    loading.dismiss();
                    Runnable flat=flatAllowed?()->new AlertDialog.Builder(activity).setTitle("Add individual files?")
                        .setMessage("Individual nonempty files are registered and queued for TeraBox. This does not create the archive's folder layout. Use Extract to folder to preserve it.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Add",(d,w)->begin(activity,selection.getRegistered())).show():null;
                    try{NexusArchiveInspection.show(activity,plan,WORK,
                        ()->NexusArchiveFolderExtraction.choose(activity,selection),flat,
                        member->NexusArchiveFolderExtraction.chooseMember(activity,selection,member),()->close(lease));}
                    catch(RuntimeException failure){close(lease);notify(activity,"Archive unavailable",String.valueOf(failure.getMessage()));}
                });
            }catch(Exception e){
                close(retained);
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()||cancelled.get())return;
                    loading.dismiss();
                    notify(activity,"Archive unavailable",String.valueOf(e.getMessage()));
                });
            }
        });
    }
    /** Select one exact member for cloud extraction. Never offers local
     * save, flattened registration or mutation of the archive itself. */
    public static void selectCloudMember(Activity activity,Uri uri,String name,String mime){
        Context app=activity.getApplicationContext();
        AtomicBoolean cancelled=new AtomicBoolean();
        AlertDialog loading=new AlertDialog.Builder(activity).setTitle("Select archive member")
            .setMessage("Reading the selected original")
            .setNegativeButton("Cancel",(dialog,which)->cancelled.set(true)).create();
        loading.setOnCancelListener(dialog->cancelled.set(true));loading.show();
        WORK.execute(()->{
            Closeable retained=null;
            try{
                NexusArchiveSource.Selection selection;
                NexusArchiveSession.Plan plan;
                try(NexusArchiveSource.Lease input=NexusArchiveSource.open(app,uri,name,mime,cancelled);
                    NexusArchiveSession session=NexusArchiveSession.openPaged(app,input.getFile(),cancelled::get)){
                    input.verifyCurrent(cancelled);selection=input.getSelection();plan=session.plan;retained=plan.retain();
                }
                Closeable lease=retained;
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()||cancelled.get()){close(lease);return;}
                    loading.dismiss();
                    NexusArchiveInspection.show(activity,plan,WORK,null,null,
                        member->NexusArchiveFolderExtraction.chooseCloudMember(activity,selection,member),()->close(lease));
                });
            }catch(Exception failure){
                close(retained);
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()||cancelled.get())return;
                    loading.dismiss();notify(activity,"Archive unavailable",String.valueOf(failure.getMessage()));
                });
            }
        });
    }
    /** Native Gallery opening for ordinary RAR/7z/archive inventory. This
     * only retains the admitted directory metadata; the exact temporary
     * original is released after scanning, and there is no extraction,
     * installation, publication or member registration action. */
    static void inspectOnly(Activity activity,Uri uri,String name,String mime,AtomicBoolean cancelled,Runnable interaction){
        Context app=activity.getApplicationContext();
        AlertDialog loading=new AlertDialog.Builder(activity).setTitle(name)
            .setMessage("Reading archive contents…")
            .setNegativeButton("Cancel",(d,w)->{cancelled.set(true);activity.finish();}).create();
        loading.setOnCancelListener(d->{cancelled.set(true);activity.finish();});loading.show();
        WORK.execute(()->{
            Closeable retained=null;
            try{
                NexusArchiveSession.Plan plan=NexusArchiveInspectionSource.cloudDirectory(app,uri,cancelled);
                if(plan!=null){
                    retained=plan.retain();
                }else{
                    // Local/non-seekable sources retain compatibility with
                    // the established exact private temporary source lease.
                    try(NexusArchiveSource.Lease input=NexusArchiveSource.open(app,uri,name,mime,cancelled);
                        NexusArchiveSession session=NexusArchiveSession.openPaged(app,input.getFile(),cancelled::get)){
                        input.verifyCurrent(cancelled);
                        plan=session.plan;retained=plan.retain();
                    }
                }
                final NexusArchiveSession.Plan directory=plan;
                Closeable lease=retained;
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()||cancelled.get()){close(lease);return;}
                    loading.dismiss();
                    try{NexusArchiveInspection.readOnly(activity,name,directory,WORK,
                        ()->NexusFileDetails.showRating(activity,uri,mime,name),()->{close(lease);activity.finish();},interaction);}
                    catch(RuntimeException failure){close(lease);finishArchiveError(activity,name,failure);}
                });
            }catch(Exception failure){
                close(retained);
                activity.runOnUiThread(()->{
                    if(activity.isFinishing()||activity.isDestroyed()||cancelled.get())return;
                    loading.dismiss();finishArchiveError(activity,name,failure);
                });
            }
        });
    }
    private static void finishArchiveError(Activity activity,String title,Exception failure){
        new AlertDialog.Builder(activity).setTitle(title).setMessage("Archive could not be opened: "+failure.getMessage())
            .setPositiveButton("Close",(d,w)->activity.finish()).setOnCancelListener(d->activity.finish()).show();
    }
    private static void close(Closeable lease){if(lease!=null)try{lease.close();}catch(IOException ignored){}}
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

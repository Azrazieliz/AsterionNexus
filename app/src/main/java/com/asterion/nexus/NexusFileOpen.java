package com.asterion.nexus;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import com.openlocal.office.core.FgTeraboxClient;
import java.util.ArrayList;
import java.util.List;

/** One content-oriented viewer router, regardless of original source. */
public final class NexusFileOpen {
    public record PlaybackItem(Uri uri, String mime, String name, String identity) {}
    private NexusFileOpen(){}
    public static void open(Activity activity,Uri uri,String mime,String title){
        openAt(activity,uri,mime,title,-1L);
    }
    static String normalizedMime(String mime){
        if(mime==null)return null;
        String value=mime.split(";",2)[0].trim().toLowerCase(java.util.Locale.ROOT);
        return value.matches("(?:[a-z0-9.+-]+|[*])/(?:[a-z0-9.+-]+|[*])")?value:null;
    }
    static String resolveMime(String mime,String title){
        String requested=normalizedMime(mime);
        String inferred=normalizedMime(FgTeraboxClient.mime(title==null?"":title));
        boolean concrete=inferred!=null&&!inferred.contains("*")&&!inferred.equals("application/octet-stream");
        String resolved=requested;
        if(requested==null||requested.equals("*/*")||requested.equals("application/octet-stream")){
            resolved=concrete?inferred:"application/octet-stream";
        }else if(requested.endsWith("/*")&&concrete&&inferred.startsWith(requested.substring(0,requested.length()-1))){
            resolved=inferred;
        }else if("image/x-ugoira".equals(inferred)&&zipReader(requested)){
            // The retained package is an animated work, not a generic
            // archive; its actual timing and nested original are verified
            // by the native viewer before playback.
            resolved=inferred;
        }else if(zipReader(requested)&&concrete&&java.util.Set.of(
                "application/epub+zip","application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet","application/vnd.openxmlformats-officedocument.presentationml.presentation",
                "application/vnd.oasis.opendocument.text","application/vnd.oasis.opendocument.spreadsheet",
                "application/vnd.oasis.opendocument.presentation","application/x-sdocx").contains(inferred)){
            // SAF/cloud MIME often identifies only the ZIP container. A
            // supported packaged document gets its native parser instead
            // of a generic comic/archive listing. The parser independently
            // verifies its required members; a filename cannot certify it.
            resolved=inferred;
        }else if("text/csv".equals(inferred)&&("text/plain".equals(requested)||"application/vnd.ms-excel".equals(requested))){
            resolved=inferred;
        }
        // Provider MIME is often generic for Android game packages and
        // split/install bundles. They are read-only ZIP containers here,
        // never implicit install or execution requests.
        String packageType=gamePackageType(title);
        if(packageType!=null&&("application/octet-stream".equals(resolved)||zipReader(resolved)||resolved==null))
            resolved=packageType;
        return NexusRegistry.canonicalComicMime(title,resolved);
    }
    /** Completed transfers are selected originals, never web links or an
     * unrestricted OS viewer request. Resolve actual content-provider
     * metadata off the UI thread through the shared native file entry.
     * Legacy file URIs remain same-process and use the explicit router. */
    public static void openSaved(Activity activity,Uri uri,String mime,String title){
        if(uri==null)throw new IllegalArgumentException("Saved original missing");
        String scheme=uri.getScheme();
        if("content".equals(scheme)){
            Intent nativeEntry=new Intent(activity,NexusIncomingFileActivity.class)
                .setAction(Intent.ACTION_VIEW).setDataAndType(uri,normalizedMime(mime))
                .putExtra("nexus_fallback_title",title)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(nativeEntry);
        }else if("file".equals(scheme)){
            java.io.File file=new java.io.File(java.util.Objects.requireNonNull(uri.getPath()));
            if(!file.isFile())throw new IllegalArgumentException("Saved original no longer available");
            if(!openNative(activity,uri,mime,title==null?file.getName():title,-1L))
                android.widget.Toast.makeText(activity,"Native viewer unavailable for this format",android.widget.Toast.LENGTH_LONG).show();
        }else throw new IllegalArgumentException("Expected a saved original, not a website or remote link");
    }
    /** A Library content URI may end with a digest instead of a filename.
     * Recognize the same comic types on initial, indexed and history opens. */
    private static String gamePackageType(String title){
        String n=title==null?"":title.toLowerCase(java.util.Locale.ROOT);
        if(n.endsWith(".apk"))return "application/vnd.android.package-archive";
        if(n.endsWith(".apks"))return "application/x-apks";
        if(n.endsWith(".xapk"))return "application/x-xapk";
        if(n.endsWith(".aab"))return "application/x-android-app-bundle";
        if(n.endsWith(".jar"))return "application/java-archive";
        return null;
    }
    static boolean gamePackage(String mime,String name){
        return gamePackageType(name)!=null||java.util.Set.of(
            "application/vnd.android.package-archive","application/x-apks","application/x-xapk",
            "application/x-android-app-bundle","application/java-archive","application/x-java-archive"
        ).contains(mime==null?"":mime);
    }
    static boolean zipReader(String mime){
        return "application/zip".equals(mime)||"application/x-zip-compressed".equals(mime)||
            "application/vnd.comicbook+zip".equals(mime)||"application/x-cbz".equals(mime)||gamePackage(mime,null);
    }
    private static Class<? extends Activity> nativeHandler(String resolved,String title){
        if(NexusAsterionPackage.supports(title,resolved))return NexusAsterionPackageActivity.class;
        if(NexusOfflineHtmlActivity.supports(resolved,title))return NexusOfflineHtmlActivity.class;
        if(NexusStructuredFileActivity.supports(resolved,title))return NexusStructuredFileActivity.class;
        if(NexusGltfActivity.supports(resolved,title))return NexusGltfActivity.class;
        if(NexusMesh.supported(resolved,title))return NexusMeshActivity.class;
        if("image/png".equals(resolved))return NexusCardOpenActivity.class;
        if(resolved.startsWith("image/"))return NexusImageViewerActivity.class;
        if(resolved.startsWith("video/")||resolved.startsWith("audio/"))return NexusRounderPlaybackActivity.class;
        if(resolved.equals("application/pdf")||resolved.equals("application/epub+zip")||
            zipReader(resolved)||resolved.equals("text/plain")||NexusRarBook.supported(resolved)||
            resolved.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document")||
            NexusSpreadsheet.supported(resolved,title)||NexusOfficeDocuments.readable(resolved,title))
            return NexusReaderActivity.class;
        if(NexusArchiveOperation.supported(resolved,title))return NexusArchiveViewerActivity.class;
        return null;
    }
    /** Incoming ACTION_VIEW closes its receipt Activity after dispatch.
     * Stage a detached queue before returning from the background metadata read,
     * not via a callback that would outlive that Activity. */
    static Intent prepareDetachedSelection(Activity owner,Uri uri,String resolved,String title)throws Exception{
        if(nativeHandler(resolved,title)!=NexusRounderPlaybackActivity.class)return null;
        PlaybackItem selected=new PlaybackItem(uri,resolved,title,uri.toString());
        if(NexusQueueParcel.inline(selected))return null;
        String token=NexusPlaybackQueueStore.writeSnapshot(owner.getApplicationContext(),List.of(selected),0,null);
        return new Intent(owner,NexusRounderPlaybackActivity.class)
            .putExtra("queue_anchor_witness",NexusQueueParcel.witness(selected))
            .putExtra("playback_queue_token",token);
    }

    /** Incoming ACTION_VIEW never delegates back to an external implicit
     * intent. Unsupported content is rejected without a routing loop. */
    public static final String REVIEW_INSPECTION="nexus_review_inspection";
    public static boolean reviewInspection(Activity activity){
        return activity!=null&&activity.getIntent()!=null&&activity.getIntent().getBooleanExtra(REVIEW_INSPECTION,false);
    }
    /** Optional calibration and operational Review are inspections. Use the
     * exact same native decoders without treating their ordinary gestures as
     * voluntary consumption or replacing a background music session. */
    public static boolean openForReview(Activity activity,Uri uri,String mime,String title,long positionMs){
        return openNative(activity,uri,mime,title,positionMs,true);
    }
    public static boolean openNative(Activity activity,Uri uri,String mime,String title,long positionMs){
        return openNative(activity,uri,mime,title,positionMs,reviewInspection(activity));
    }
    private static boolean openNative(Activity activity,Uri uri,String mime,String title,long positionMs,boolean inspection){
        if(uri==null)throw new IllegalArgumentException("File location missing");
        String resolved=resolveMime(mime,title);
        if(!inspection&&"application/vnd.android.package-archive".equals(resolved)){
            NexusGameInstall.offerSelected(activity,uri,title==null?"Game":title);
            return true;
        }
        Class<? extends Activity> handler=nativeHandler(resolved,title);
        if(handler==null)return false;
        if(handler==NexusRounderPlaybackActivity.class&&"content".equals(uri.getScheme())){
            PlaybackItem item=new PlaybackItem(uri,resolved,title==null?"Media":title,uri.toString());
            if(!NexusQueueParcel.inline(item)){
                openPlaybackQueue(activity,List.of(item),0,positionMs,null,()->true,null,inspection);
                return true;
            }
        }
        Intent intent=new Intent(activity,handler).setDataAndType(uri,resolved);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.putExtra("title",title).putExtra(REVIEW_INSPECTION,inspection);
        if(positionMs>=0)intent.putExtra("nexus_position_ms",positionMs);
        activity.startActivity(intent);
        return true;
    }
    /** Member viewers never dispatch packages, install, edit or modify the
     * outer archive. All access stays within private read-only native routes. */
    static Class<? extends Activity> archiveMemberHandler(String mime,String name){
        String resolved=resolveMime(mime,name);
        Class<? extends Activity> handler=nativeHandler(resolved,name);
        if(handler==NexusCardOpenActivity.class)return NexusImageViewerActivity.class;
        if(handler==NexusImageViewerActivity.class||handler==NexusRounderPlaybackActivity.class)return handler;
        if(handler==NexusOfflineHtmlActivity.class||handler==NexusStructuredFileActivity.class)return handler;
        if(handler==NexusReaderActivity.class&&!gamePackage(resolved,name)&&!zipReader(resolved)&&!NexusRarBook.supported(resolved))
            return handler;
        return null;
    }
    static boolean openArchiveMember(Activity owner,Uri uri,String mime,String name){
        if(!NexusArchiveMemberProvider.owns(owner,uri))return false;
        Class<? extends Activity> handler=archiveMemberHandler(mime,name);
        if(handler==null)return false;
        owner.startActivity(new Intent(owner,handler).setDataAndType(uri,resolveMime(mime,name)).putExtra("title",name)
            .putExtra(REVIEW_INSPECTION,reviewInspection(owner)));
        return true;
    }
    public static void openAt(Activity activity,Uri uri,String mime,String title,long positionMs){
        if(openNative(activity,uri,mime,title,positionMs))return;
        String resolved=resolveMime(mime,title);
        android.widget.Toast.makeText(activity,"Native viewer unavailable for this format",android.widget.Toast.LENGTH_SHORT).show();
        NexusFileDetails.show(activity,uri,resolved,title);
    }

    /** Open the exact selected private text-index row. The reader resolves
     * the match again on its worker and never submits the phrase online. */
    public static void openIndexedMatch(Activity activity,NexusRegistry.Item selected,NexusBookIndex.Hit hit,String query){
        if(selected==null||hit==null||!selected.sha256.equals(hit.sha256)||selected.locationId<=0||
                (hit.location>0 && hit.location!=selected.locationId)||hit.chapter<0||
                query==null||query.isBlank()||query.length()>NexusPlainBoundary.LIMIT||
                !NexusBookIndex.privateTextSupported(selected.mime,selected.displayName))throw new IllegalArgumentException("Invalid indexed reading selection");
        Intent intent=new Intent(activity,NexusReaderActivity.class)
            .setDataAndType(NexusLibraryProvider.uriForItem(activity,selected),selected.mime)
            .putExtra("title",selected.displayName).putExtra("chapter",hit.chapter)
            .putExtra("reader_selected_identity",selected.sha256).putExtra("nexus_private_text_query",query)
            .putExtra("nexus_private_boundary",hit.boundary)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        activity.startActivity(intent);
    }
    /** Resume only the selected source revision, not an old path's page. */
    public static void resumeReading(Activity activity,NexusRegistry.Continuation entry){
        if(entry==null||entry.position()<0||entry.position()>Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid reading continuation");
        Class<? extends Activity> selected=nativeHandler(resolveMime(entry.mime(),entry.name()),entry.name());
        if(selected!=NexusOfflineHtmlActivity.class&&selected!=NexusStructuredFileActivity.class)selected=NexusReaderActivity.class;
        Intent intent=new Intent(activity,selected).setDataAndType(entry.uri(),entry.mime())
            .putExtra("title",entry.name()).putExtra("chapter",(int)entry.position())
            .putExtra("reader_selected_identity",entry.identity())
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        activity.startActivity(intent);
    }
    /** Preserve the loaded selection without putting an unbounded queue in Binder. */
    public static void openPlaybackQueue(Activity activity, List<PlaybackItem> files, int index, long positionMs) {
        openPlaybackQueue(activity,files,index,positionMs,null);
    }
    public static void openPlaybackQueue(Activity activity,List<PlaybackItem> files,int index,long positionMs,
                                         NexusCloudPlaybackCursor continuation) {
        openPlaybackQueue(activity,files,index,positionMs,continuation,()->true);
    }
    private static final java.util.WeakHashMap<Activity,Object> opening=new java.util.WeakHashMap<>();
    /** Directory windows stream an already-authorized queue to the same
     * private store. Never substitute the player's first row if it was lost. */
    static void openDeviceSnapshot(Activity activity,PlaybackItem selected,String token,long positionMs){
        if(activity.isFinishing()||activity.isDestroyed())return;
        if(activity instanceof androidx.lifecycle.LifecycleOwner owner
                && !owner.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))return;
        if(token==null||token.isBlank())throw new IllegalArgumentException("Missing device playback queue");
        synchronized(opening){opening.remove(activity);}
        activity.startActivity(new Intent(activity,NexusRounderPlaybackActivity.class)
            .putExtra("nexus_position_ms",positionMs)
            .putExtra("queue_anchor_witness",NexusQueueParcel.witness(selected))
            .putExtra("playback_queue_token",token));
    }
    /** A verified history lookup already selected the exact saved row.
     * Carry only its token/witness and position. Recreating that entire
     * catalogue in a Java List would defeat the paged queue representation. */
    static void openHistorySnapshot(Activity activity,NexusPlaybackQueueStore.Snapshot queue,PlaybackItem selected,long positionMs,
                                    java.util.function.BooleanSupplier stillCurrent,java.util.function.Consumer<Boolean> dispatched){
        if(queue==null||queue.token()==null||queue.index()<0||queue.index()>=queue.items().size()
            ||!NexusPlaybackQueueStore.valid(selected)){
            if(dispatched!=null)dispatched.accept(false);return;
        }
        int index=queue.index();
        PlaybackItem prior=queue.items().get(index);
        // The history reader verified the same exact location. Preserve the
        // original's current admitted identity/title/MIME when a legacy row
        // contains weaker metadata. Stream just this corrected immutable
        // roster on the background writer; never copy it into heap.
        if(!prior.uri().equals(selected.uri())){if(dispatched!=null)dispatched.accept(false);return;}
        Object request=new Object();
        synchronized(opening){opening.put(activity,request);}
        java.util.function.Consumer<String> dispatch=token->{
            boolean launched=false;
            try{
                synchronized(opening){
                    if(opening.get(activity)!=request)return;
                    opening.remove(activity);
                }
                if(token==null||activity.isFinishing()||activity.isDestroyed()||!stillCurrent.getAsBoolean())return;
                if(activity instanceof androidx.lifecycle.LifecycleOwner owner&&
                    !owner.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))return;
                activity.startActivity(new Intent(activity,NexusRounderPlaybackActivity.class)
                    .putExtra("nexus_position_ms",positionMs)
                    .putExtra("queue_anchor_witness",NexusQueueParcel.witness(selected))
                    .putExtra("playback_queue_token",token)
                    .putExtra("playback_queue_anchor_index",index));
                launched=true;
            }finally{if(dispatched!=null)dispatched.accept(launched);}
        };
        if(prior.equals(selected)){dispatch.accept(queue.token());return;}
        List<PlaybackItem> corrected=new java.util.AbstractList<>(){
            @Override public int size(){return queue.items().size();}
            @Override public PlaybackItem get(int n){return n==index?selected:queue.items().get(n);}
        };
        NexusPlaybackQueueStore.persist(activity.getApplicationContext(),corrected,index,queue.continuation(),dispatch);
    }
    static void openPlaybackQueue(Activity activity,List<PlaybackItem> files,int index,long positionMs,
                                  NexusCloudPlaybackCursor continuation,java.util.function.BooleanSupplier stillCurrent) {
        openPlaybackQueue(activity,files,index,positionMs,continuation,stillCurrent,null);
    }
    /** The caller can keep progress/cancellation live until persistence and
     * actual player dispatch, not just until this request is enqueued. */
    static void openPlaybackQueue(Activity activity,List<PlaybackItem> files,int index,long positionMs,
                                  NexusCloudPlaybackCursor continuation,java.util.function.BooleanSupplier stillCurrent,
                                  java.util.function.Consumer<Boolean> dispatched) {
        openPlaybackQueue(activity,files,index,positionMs,continuation,stillCurrent,dispatched,reviewInspection(activity));
    }
    private static void openPlaybackQueue(Activity activity,List<PlaybackItem> files,int index,long positionMs,
                                  NexusCloudPlaybackCursor continuation,java.util.function.BooleanSupplier stillCurrent,
                                  java.util.function.Consumer<Boolean> dispatched,boolean inspection) {
        if (index < 0 || index >= files.size()) throw new IllegalArgumentException("Playback selection missing");
        NexusQueueParcel.Window window=NexusQueueParcel.around(files,index);
        PlaybackItem chosen=files.get(index);
        Intent intent=new Intent(activity,NexusRounderPlaybackActivity.class)
            .putExtra("nexus_position_ms",positionMs).putExtra(REVIEW_INSPECTION,inspection);
        if(window.detached()){
            // Large SAF document IDs cannot safely travel inside an Intent,
            // even if there is just one row. This private Activity can resolve
            // a token only with a matching exact selected-item witness.
            intent.putExtra("queue_anchor_witness",NexusQueueParcel.witness(chosen));
        }else{
            intent.setDataAndType(chosen.uri(),chosen.mime())
                .putExtra("title",chosen.name())
                .putExtra("playback_selected_identity",chosen.identity());
            if(window.size()>1){
                ArrayList<Uri> uris=new ArrayList<>();
                ArrayList<String> names=new ArrayList<>(),types=new ArrayList<>(),identities=new ArrayList<>();
                for(PlaybackItem item:files.subList(window.first(),window.after())){
                    uris.add(item.uri());names.add(item.name());types.add(item.mime());identities.add(item.identity());
                }
                intent.putExtra("playback_queue_index",index-window.first())
                    .putParcelableArrayListExtra("playback_uris",uris)
                    .putStringArrayListExtra("playback_mimes",types)
                    .putStringArrayListExtra("playback_names",names)
                    .putStringArrayListExtra("playback_ids",identities);
            }
        }
        List<PlaybackItem> snapshot=List.copyOf(files);
        Object request=new Object();
        synchronized(opening){opening.put(activity,request);}
        NexusPlaybackQueueStore.persist(activity.getApplicationContext(),snapshot,index,continuation,token->{
            boolean launched=false;
            try{
                synchronized(opening){
                    if(opening.get(activity)!=request)return;
                    opening.remove(activity);
                }
                if(activity.isFinishing()||activity.isDestroyed()||!stillCurrent.getAsBoolean())return;
                if(activity instanceof androidx.lifecycle.LifecycleOwner owner
                        && !owner.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))return;
                if(token!=null)intent.putExtra("playback_queue_token",token);
                else if(window.detached()){
                    if(dispatched==null)android.widget.Toast.makeText(activity,"Could not retain the selected media location. Check available storage and retry.",
                        android.widget.Toast.LENGTH_LONG).show();
                    return;
                }else if(snapshot.size()>Math.max(window.size(),1)||continuation!=null)android.widget.Toast.makeText(activity,
                    "Only the nearby playback queue could be opened. Reopen the folder for all items.",
                    android.widget.Toast.LENGTH_LONG).show();
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try{activity.startActivity(intent);launched=true;}
                catch(RuntimeException unavailable){
                    if(dispatched==null)android.widget.Toast.makeText(activity,"The player could not open this selection. Reopen the source and retry.",
                        android.widget.Toast.LENGTH_LONG).show();
                }
            }finally{if(dispatched!=null)dispatched.accept(launched);}
        });
    }
}

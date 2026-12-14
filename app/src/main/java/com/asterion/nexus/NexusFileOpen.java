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
        }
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
    private static Class<? extends Activity> nativeHandler(String resolved,String title){
        if(NexusAsterionPackage.supports(title,resolved))return NexusAsterionPackageActivity.class;
        if(NexusGltfActivity.supports(resolved,title))return NexusGltfActivity.class;
        if(NexusMesh.supported(resolved,title))return NexusMeshActivity.class;
        if(resolved.startsWith("image/"))return NexusImageViewerActivity.class;
        if(resolved.startsWith("video/")||resolved.startsWith("audio/"))return NexusRounderPlaybackActivity.class;
        if(resolved.equals("application/pdf")||resolved.equals("application/epub+zip")||
            resolved.equals("application/zip")||resolved.equals("text/plain")||
            resolved.equals("application/vnd.comicbook+zip")||NexusRarBook.supported(resolved)||
            resolved.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document")||
            NexusSpreadsheet.supported(resolved,title)||NexusOfficeDocuments.readable(resolved,title))
            return NexusReaderActivity.class;
        return null;
    }
    /** Incoming ACTION_VIEW never delegates back to an external implicit
     * intent. Unsupported content is rejected without a routing loop. */
    public static boolean openNative(Activity activity,Uri uri,String mime,String title,long positionMs){
        if(uri==null)throw new IllegalArgumentException("File location missing");
        String resolved=resolveMime(mime,title);
        Class<? extends Activity> handler=nativeHandler(resolved,title);
        if(handler==null)return false;
        Intent intent=new Intent(activity,handler).setDataAndType(uri,resolved);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.putExtra("title",title);
        if(positionMs>=0)intent.putExtra("nexus_position_ms",positionMs);
        activity.startActivity(intent);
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
                !NexusBookIndex.supported(selected.mime))throw new IllegalArgumentException("Invalid indexed reading selection");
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
        Intent intent=new Intent(activity,NexusReaderActivity.class).setDataAndType(entry.uri(),entry.mime())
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
        if (index < 0 || index >= files.size()) throw new IllegalArgumentException("Playback selection missing");
        int start = Math.max(0, index - 24);
        int end = Math.min(files.size(), index + 25);
        ArrayList<Uri> uris = new ArrayList<>();
        ArrayList<String> names = new ArrayList<>();
        ArrayList<String> types = new ArrayList<>();
        ArrayList<String> identities = new ArrayList<>();
        for (PlaybackItem item : files.subList(start, end)) {
            uris.add(item.uri());
            names.add(item.name());
            types.add(item.mime());
            identities.add(item.identity());
        }
        PlaybackItem chosen = files.get(index);
        Intent intent = new Intent(activity, NexusRounderPlaybackActivity.class)
            .setDataAndType(chosen.uri(), chosen.mime())
            .putExtra("title", chosen.name())
            .putExtra("playback_selected_identity", chosen.identity())
            .putExtra("nexus_position_ms", positionMs)
            .putExtra("playback_queue_index", index - start)
            .putParcelableArrayListExtra("playback_uris", uris)
            .putStringArrayListExtra("playback_mimes", types)
            .putStringArrayListExtra("playback_names", names)
            .putStringArrayListExtra("playback_ids", identities);
        List<PlaybackItem> snapshot=List.copyOf(files);
        NexusPlaybackQueueStore.persist(activity.getApplicationContext(),snapshot,index,continuation,token->{
            if(activity.isFinishing()||activity.isDestroyed())return;
            if(token!=null)intent.putExtra("playback_queue_token",token);
            else if(snapshot.size()>49||continuation!=null)android.widget.Toast.makeText(activity,
                "Folder queue could not be retained; reopen the folder to continue",
                android.widget.Toast.LENGTH_LONG).show();
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
        });
    }
}

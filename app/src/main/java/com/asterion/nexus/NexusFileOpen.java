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
    public static final String ASTERION_MIME="application/vnd.asterion.package";
    private NexusFileOpen(){}
    public static boolean supportsAsterion(String mime,String name){
        if(ASTERION_MIME.equalsIgnoreCase(mime))return true;
        String lower=name==null?"":name.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".asterion")||lower.endsWith(".astk")||
            lower.endsWith(".asta")||lower.endsWith(".astmodel");
    }
    public static void open(Activity activity,Uri uri,String mime,String title){
        openAt(activity,uri,mime,title,0L);
    }
    public static void openAt(Activity activity,Uri uri,String mime,String title,long positionMs){
        if(uri==null)throw new IllegalArgumentException("File location missing");
        String resolved=mime==null||mime.isBlank()||mime.equals("application/octet-stream")?
            FgTeraboxClient.mime(title==null?"":title):mime;
        resolved=NexusRegistry.canonicalComicMime(title,resolved);
        Intent intent;
        if(supportsAsterion(resolved,title)){
            intent=new Intent(activity,NexusAsterionActivity.class);
            resolved=ASTERION_MIME;
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }else if(NexusGltfActivity.supports(resolved,title)){
            intent=new Intent(activity,NexusGltfActivity.class);
        }else if(NexusMesh.supported(resolved,title)){
            intent=new Intent(activity,NexusMeshActivity.class);
        }else if(resolved.startsWith("image/")){
            intent=new Intent(activity,NexusImageViewerActivity.class);
        }else if(resolved.startsWith("video/")||resolved.startsWith("audio/")){
            intent=new Intent(activity,NexusRounderPlaybackActivity.class);
        }else if(resolved.equals("application/pdf")||resolved.equals("application/epub+zip")||
            resolved.equals("application/zip")||resolved.equals("text/plain")||
            resolved.equals("application/vnd.comicbook+zip")||NexusRarBook.supported(resolved)||
            resolved.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document")||
            NexusSpreadsheet.supported(resolved,title)||NexusOfficeDocuments.readable(resolved,title)){
            intent=new Intent(activity,NexusReaderActivity.class);
        }else{
            final Intent external=new Intent(Intent.ACTION_VIEW).setDataAndType(uri,resolved);
            external.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try{activity.startActivity(external);}
            catch(android.content.ActivityNotFoundException unavailable){
                android.widget.Toast.makeText(activity,"No compatible viewer installed",android.widget.Toast.LENGTH_SHORT).show();
                NexusFileDetails.show(activity,uri,resolved,title);
            }
            return;
        }
        intent.setDataAndType(uri,resolved);
        intent.putExtra("title",title);
        if(positionMs>0)intent.putExtra("nexus_position_ms",positionMs);
        activity.startActivity(intent);
    }

    /** Carry only the already loaded neighbours around the opened original. */
    public static void openPlaybackQueue(Activity activity, List<PlaybackItem> files, int index, long positionMs) {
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
            .putExtra("nexus_position_ms", positionMs)
            .putExtra("playback_queue_index", index - start)
            .putParcelableArrayListExtra("playback_uris", uris)
            .putStringArrayListExtra("playback_mimes", types)
            .putStringArrayListExtra("playback_names", names)
            .putStringArrayListExtra("playback_ids", identities);
        activity.startActivity(intent);
    }
}

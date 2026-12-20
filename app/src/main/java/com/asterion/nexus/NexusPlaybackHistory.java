package com.asterion.nexus;

import android.content.Context;
import android.net.Uri;
import com.openlocal.office.core.FgCloudRevision;
import com.openlocal.office.core.FgTeraboxClient;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;
import java.io.IOException;
import org.json.JSONObject;

/** Exact source-bound playback history. Provider/SQLite work is performed
 * by the playback activity's serial I/O executor, never its UI thread.
 * Unbound legacy URI-only offsets are retained but are not replayed. */
public final class NexusPlaybackHistory {
    public record Binding(String kind,String identity) {
        boolean sessionOnly(){return "generated-audio".equals(kind);}
    }
    record Info(Uri uri,String mime,String title) {}
    record Opened(Binding binding,long position,Uri playbackUri,String deviceTracks) {
        /** File actions follow the admitted stream. A historical path-only
         * queue entry must not rebind Info to whatever now occupies it. */
        Info info(NexusFileOpen.PlaybackItem queued){
            if(FgTeraboxDocumentsProvider.AUTHORITY.equals(playbackUri.getAuthority())&&
                    (binding==null||!"cloud".equals(binding.kind())))return null;
            return new Info(playbackUri,queued.mime(),queued.name());
        }
    }
    private NexusPlaybackHistory(){}
    static String retainedSha(Context context,Uri uri){
        if(!(context.getPackageName()+".library").equals(uri.getAuthority())||
            uri.getPathSegments().size()!=2||!"original".equals(uri.getPathSegments().get(0)))return null;
        String key=uri.getLastPathSegment();
        return key!=null&&key.matches("[0-9a-f]{64}")?key:null;
    }
    static String cloudIdentity(String scope,String objectId,long size,long seconds){
        long modified=FgCloudRevision.fromProviderSeconds(seconds);
        if(scope==null||scope.isBlank()||scope.indexOf(':')>=0||objectId==null||
            objectId.isBlank()||objectId.indexOf(':')>=0||size<=0||modified<=0)return null;
        return scope+":"+objectId+":"+size+":"+modified;
    }
    static boolean sameCloudRevision(String selected,String current){
        if(selected==null||current==null)return false;
        String[] a=selected.split(":",-1),b=current.split(":",-1);
        if(a.length!=4||b.length!=4||!a[0].equals(b[0])||!a[1].equals(b[1])||!a[2].equals(b[2]))return false;
        try{
            long x=FgCloudRevision.canonicalMillis(Long.parseLong(a[3]));
            long y=FgCloudRevision.canonicalMillis(Long.parseLong(b[3]));
            return x>0&&x==y;
        }catch(NumberFormatException e){return false;}
    }
    static Binding bind(Context context,NexusFileOpen.PlaybackItem item,String restoredRevision) throws Exception {
        Uri uri=item.uri();
        String selected=item.identity();
        String sha=retainedSha(context,uri);
        Binding binding=null;
        if(sha!=null)binding=new Binding("local",sha);
        else if(FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())){
            var file=FgTeraboxDocumentsProvider.scopedFile(uri);
            var client=FgTeraboxClient.forScope(context,file.scope);
            client.requireScope(file.scope);
            JSONObject metadata=client.fileDetails(file.path);
            client.requireScope(file.scope);
            FgCloudRevision.Selection revision=FgTeraboxDocumentsProvider.revisionForUri(uri);
            if(revision!=null)revision.requireDetails(metadata);
            if(!file.path.equals(metadata.optString("path"))||metadata.optInt("isdir",0)!=0||
                metadata.optLong("size",-1L)!=file.size)
                throw new IOException("The original changed. Open the current file from Library.");
            String actual=cloudIdentity(file.scope,metadata.optString("fs_id"),file.size,metadata.optLong("server_mtime",0L));
            if(!uri.toString().equals(selected)&&!sameCloudRevision(selected,actual))
                throw new IOException("The selected cloud revision changed. Open the current file from Library.");
            if(actual!=null)binding=new Binding("cloud",actual);
        }else{
            NexusDeviceRevision revision=NexusDeviceRevision.read(context,uri);
            if(selected.startsWith("device-revision:")&&(revision==null||!selected.equals(revision.identity())))
                throw new IOException("The document changed or its permission was revoked.");
            if(revision!=null)binding=new Binding("device",revision.identity());
        }
        if(restoredRevision!=null&&(binding==null||
            !(binding.kind().equals("cloud")?sameCloudRevision(restoredRevision,binding.identity()):restoredRevision.equals(binding.identity()))))
            throw new IOException("The original changed since this playback session.");
        return binding;
    }
    /** Selection from the qualified document, not a claim of live access.
     * FgTeraboxMediaDataSource checks the same suffix against fresh provider
     * metadata on each range open (including retries and seeks) before any byte.
     * Readers and editors keep their separate live bind() verification. */
    static Binding selectedCloud(String scope,String path,long size,FgCloudRevision.Selection revision,
                                 String uri,String selected,String restored) throws IOException {
        if(revision==null||!revision.path.equals(path)||revision.size!=size||size<=0||
           scope==null||scope.isBlank()||scope.indexOf(':')>=0)
            throw new IOException("Invalid selected cloud original.");
        String identity=scope+":"+revision.objectId+":"+size+":"+revision.modified;
        if((!uri.equals(selected)&&!sameCloudRevision(selected,identity))||
            (restored!=null&&!sameCloudRevision(restored,identity)))
            throw new IOException("The selected cloud revision changed. Open the current file from Library.");
        return new Binding("cloud",identity);
    }
    /** Keep the history key separate from the exact read capability. Old
     * scoped URIs lacked a revision; promote them only after a live bind,
     * then check the resulting descriptor against that same observation. */
    static Uri boundCloudUri(Uri requested,Binding observed)throws IOException{
        if(observed==null||!"cloud".equals(observed.kind())||observed.identity()==null)
            throw new IOException("This cloud original has no revision. Refresh its folder and reopen it.");
        var file=FgTeraboxDocumentsProvider.scopedFile(requested);
        Uri bound=requested;
        var revision=FgTeraboxDocumentsProvider.revisionForUri(requested);
        if(revision==null){
            String[] fields=observed.identity().split(":",-1);
            if(fields.length!=4)throw new IOException("Could not verify the selected revision.");
            try{
                bound=FgTeraboxDocumentsProvider.uriForAccountVersion(file.scope,file.path,file.size,
                    fields[1],Long.parseLong(fields[3]));
            }catch(IllegalArgumentException invalid){throw new IOException("Invalid cloud revision.",invalid);}
            revision=FgTeraboxDocumentsProvider.revisionForUri(bound);
        }
        selectedCloud(file.scope,file.path,file.size,revision,bound.toString(),observed.identity(),observed.identity());
        return bound;
    }

    static String deviceTracks(String selected,Binding binding,NexusDeviceRevision.Grant before,
                               NexusDeviceRevision.Grant after){
        if(before==null||!before.equals(after)||before.since()<=0L||
            before.digest()==null||!before.digest().matches("[a-f0-9]{64}")||
            binding==null||!"device".equals(binding.kind())||
            selected==null||!selected.matches("device-revision:[a-f0-9]{64}")||
            !selected.equals(binding.identity()))return null;
        return NexusOriginalStore.sourceKey("device-track-choice/1:"+before.digest()+":"+before.since()+":"+selected);
    }

    static Opened resolve(Context context,NexusFileOpen.PlaybackItem item,String restoredRevision) throws Exception {
        Uri uri=item.uri();String selected=item.identity();
        Uri playbackUri=uri;
        Binding binding;
        if(item.mime().startsWith("audio/")&&NexusGeneratedAudioPlayback.isSource(context,uri)){
            var exact=NexusGeneratedAudioPlayback.resolve(context,uri,restoredRevision);
            return new Opened(new Binding("generated-audio",exact.getIdentity()),0L,exact.getUri(),null);
        }
        // Bracket the existing live provider observation and resume lookup
        // with the same persisted read grant. No metadata work on the UI.
        NexusDeviceRevision.Grant grant=selected!=null&&selected.startsWith("device-revision:")?
            NexusDeviceRevision.trackGrant(context,uri):null;
        if(FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())){
            var file=FgTeraboxDocumentsProvider.scopedFile(uri);
            var version=FgTeraboxDocumentsProvider.revisionForUri(uri);
            if(version!=null){
                FgTeraboxClient.forScope(context,file.scope).requireScope(file.scope);
                binding=selectedCloud(file.scope,file.path,file.size,version,uri.toString(),selected,restoredRevision);
            }else{
                // Legacy queue entries contain only a path and size. Once
                // resolved, promote the actual stream (not the history key)
                // to the verified revision so a seek cannot switch objects.
                binding=bind(context,item,restoredRevision);
                if(binding!=null)playbackUri=boundCloudUri(uri,binding);
            }
        }else binding=bind(context,item,restoredRevision);
        NexusRegistry registry=new NexusRegistry(context);
        long position=0L;
        if(binding!=null){
            try{
                position=switch(binding.kind()){
                    case "local"->registry.playbackPosition(binding.identity());
                    case "cloud"->registry.cloudPlaybackPosition(uri,binding.identity());
                    case "device"->registry.devicePosition(uri,binding.identity(),true);
                    default->-1L;
                };
                // A previously qualified queue may store provider seconds;
                // accept that exact historical identity only after validation.
                if(position<0&&binding.kind().equals("cloud")&&sameCloudRevision(selected,binding.identity()))
                    position=registry.cloudPlaybackPosition(uri,selected);
            }catch(RuntimeException unavailable){position=0L;}
        }
        String tracks=grant==null?null:deviceTracks(selected,binding,grant,NexusDeviceRevision.trackGrant(context,uri));
        return new Opened(binding,Math.max(0L,position),playbackUri,tracks);
    }
    static void save(Context context,NexusFileOpen.PlaybackItem item,Binding binding,long offset,long duration){
        if(binding==null||binding.sessionOnly())return;
        NexusRegistry registry=new NexusRegistry(context);
        switch(binding.kind()){
            case "local"->registry.notePlaybackProgress(binding.identity(),offset,duration,item.uri());
            case "cloud"->registry.noteCloudProgress(item.uri(),item.mime(),item.name(),binding.identity(),true,offset,duration);
            case "device"->registry.noteDeviceProgress(item.uri(),item.mime(),item.name(),binding.identity(),true,offset,duration);
            default->throw new IllegalArgumentException("Invalid playback source");
        }
    }
}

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
    public record Binding(String kind,String identity,String observedChecksum,Uri resolvedCloudUri) {
        public Binding(String kind,String identity){this(kind,identity,null,null);}
        public Binding(String kind,String identity,String observedChecksum){this(kind,identity,observedChecksum,null);}
        boolean sessionOnly(){return "generated-audio".equals(kind)||"archive-member".equals(kind);}
    }
    record Info(Uri uri,String mime,String title) {}
    record Opened(Binding binding,long position,Uri playbackUri,String deviceTracks) {
        /** File actions follow the admitted stream. A historical path-only
         * queue entry must not rebind Info to whatever now occupies it. */
        Info info(NexusFileOpen.PlaybackItem queued){
            if(binding!=null&&"archive-member".equals(binding.kind()))return null;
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
        String priorReadIdentity=null;
        if(sha!=null)binding=new Binding("local",sha);
        else if(FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())){
            Uri resolved=FgTeraboxDocumentsProvider.currentExactReadUri(context,uri);
            var prior=FgTeraboxDocumentsProvider.revisionForUri(uri);
            var file=FgTeraboxDocumentsProvider.scopedFile(resolved);
            var client=FgTeraboxClient.forScope(context,file.scope);
            client.requireScope(file.scope);
            JSONObject metadata=client.selectedFileMetadata(file.path);
            client.requireScope(file.scope);
            FgCloudRevision.Selection revision=FgTeraboxDocumentsProvider.revisionForUri(resolved);
            binding=cloudObservation(file.scope,file.path,file.size,revision,metadata);
            if(!resolved.equals(uri)&&prior!=null&&prior.md5!=null)
                priorReadIdentity=selectedCloudIdentity(file.scope,prior.path,prior.size,prior);
            if(!uri.toString().equals(selected)&&!sameCloudRevision(selected,binding==null?null:binding.identity())&&
                !sameCloudRevision(selected,priorReadIdentity))
                throw new IOException("The selected cloud revision changed. Open the current file from Library.");
            if(binding!=null&&revision!=null)binding=new Binding(binding.kind(),binding.identity(),binding.observedChecksum(),
                FgTeraboxDocumentsProvider.uriForAccountSelection(file.scope,revision.withObservedChecksum(binding.observedChecksum())));
        }else{
            NexusDeviceRevision revision=NexusDeviceRevision.read(context,uri);
            if(selected.startsWith("device-revision:")&&(revision==null||!selected.equals(revision.identity())))
                throw new IOException("The document changed or its permission was revoked.");
            if(revision!=null)binding=new Binding("device",revision.identity());
        }
        if(restoredRevision!=null&&(binding==null||
            !(binding.kind().equals("cloud")?(sameCloudRevision(restoredRevision,binding.identity())||sameCloudRevision(restoredRevision,priorReadIdentity)):restoredRevision.equals(binding.identity()))))
            throw new IOException("The original changed since this playback session.");
        return binding;
    }
    static Binding cloudObservation(String scope,String path,long size,FgCloudRevision.Selection selected,
                                    JSONObject metadata)throws IOException{
        if(selected!=null)selected.requireDetails(metadata);
        if(!path.equals(metadata.optString("path"))||FgCloudRevision.number(metadata,"isdir",0L)!=0L||
            FgCloudRevision.number(metadata,"size",-1L)!=size)
            throw new IOException("The original changed. Open the current file from Library.");
        long id=FgCloudRevision.number(metadata,"fs_id",-1L);
        String identity=cloudIdentity(scope,id>0?Long.toString(id):null,size,
            FgCloudRevision.number(metadata,"server_mtime",0L));
        if(identity==null)return null;
        Object md5=metadata.opt("md5");
        return new Binding("cloud",identity,FgCloudRevision.checksum(md5 instanceof String text?text:null));
    }

    /** Selection from the qualified document, not a claim of live access.
     * FgTeraboxMediaDataSource checks the same suffix against fresh provider
     * metadata on each range open (including retries and seeks) before any byte.
     * Readers and editors keep their separate live bind() verification. */
    static Binding selectedCloud(String scope,String path,long size,FgCloudRevision.Selection revision,
                                 String uri,String selected,String restored) throws IOException {
        String identity=selectedCloudIdentity(scope,path,size,revision);
        if((!uri.equals(selected)&&!sameCloudRevision(selected,identity))||
            (restored!=null&&!sameCloudRevision(restored,identity)))
            throw new IOException("The selected cloud revision changed. Open the current file from Library.");
        return new Binding("cloud",identity);
    }
    private static String selectedCloudIdentity(String scope,String path,long size,FgCloudRevision.Selection revision)
            throws IOException {
        if(revision==null||!revision.path.equals(path)||revision.size!=size||size<=0||
           scope==null||scope.isBlank()||scope.indexOf(':')>=0)
            throw new IOException("Invalid selected cloud original.");
        return scope+":"+revision.objectId+":"+size+":"+revision.modified;
    }

    /** Keep the history key separate from the exact read capability. Old
     * scoped URIs lacked a revision; use only the already verified live
     * observation, including its checksum when provided by the service. */
    static FgCloudRevision.Selection cloudReadSelection(String scope,String path,long size,
            FgCloudRevision.Selection revision,Binding observed)throws IOException{
        if(observed==null||!"cloud".equals(observed.kind())||observed.identity()==null)
            throw new IOException("This cloud original has no revision. Refresh its folder and reopen it.");
        try{
            if(revision==null){
                String[] fields=observed.identity().split(":",-1);
                if(fields.length!=4)throw new IOException("Could not verify the selected revision.");
                revision=new FgCloudRevision.Selection(path,Long.parseLong(fields[1]),size,Long.parseLong(fields[3]));
            }
            if(!sameCloudRevision(observed.identity(),selectedCloudIdentity(scope,path,size,revision)))
                throw new IOException("The selected cloud revision changed. Open the current file from Library.");
            return revision.withObservedChecksum(observed.observedChecksum());
        }catch(IllegalArgumentException invalid){throw new IOException("Invalid cloud revision.",invalid);}
    }

    static Uri boundCloudUri(Uri requested,Binding observed)throws IOException{
        if(observed!=null&&observed.resolvedCloudUri()!=null)return observed.resolvedCloudUri();
        var file=FgTeraboxDocumentsProvider.scopedFile(requested);
        var prior=FgTeraboxDocumentsProvider.revisionForUri(requested);
        var selected=cloudReadSelection(file.scope,file.path,file.size,prior,observed);
        return prior==selected?requested:FgTeraboxDocumentsProvider.uriForAccountSelection(file.scope,selected);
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

    static boolean archiveMember(Context context,Uri uri){
        return uri!=null&&(context.getPackageName()+".nexus-archive-member").equals(uri.getAuthority());
    }
    static Opened resolve(Context context,NexusFileOpen.PlaybackItem item,String restoredRevision) throws Exception {
        Uri uri=item.uri();String selected=item.identity();
        Uri playbackUri=uri;
        Binding binding;
        if(archiveMember(context,uri)){
            if(restoredRevision!=null&&!restoredRevision.equals(uri.toString()))throw new IOException("Archive member changed.");
            // Its temporary provider validates and streams the exact member; it
            // is neither an indexed original nor an independently rated file.
            return new Opened(new Binding("archive-member",uri.toString()),0L,uri,null);
        }
        if(item.mime().startsWith("audio/")&&NexusGeneratedAudioPlayback.isSource(context,uri)){
            var exact=NexusGeneratedAudioPlayback.resolve(context,uri,restoredRevision);
            return new Opened(new Binding("generated-audio",exact.getIdentity()),0L,exact.getUri(),null);
        }
        // Bracket the existing live provider observation and resume lookup
        // with the same persisted read grant. No metadata work on the UI.
        NexusDeviceRevision.Grant grant=selected!=null&&selected.startsWith("device-revision:")?
            NexusDeviceRevision.trackGrant(context,uri):null;
        if(FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())){
            Uri current=FgTeraboxDocumentsProvider.currentExactReadUri(context,uri);
            var file=FgTeraboxDocumentsProvider.scopedFile(current);
            var version=FgTeraboxDocumentsProvider.revisionForUri(current);
            if(version!=null&&current.equals(uri)){
                FgTeraboxClient.forScope(context,file.scope).requireScope(file.scope);
                binding=selectedCloud(file.scope,file.path,file.size,version,uri.toString(),selected,restoredRevision);
            }else{
                // A changed locator requires a fresh exact metadata fence.
                // Legacy path-only entries are likewise promoted once.
                binding=bind(context,item,restoredRevision);
                playbackUri=boundCloudUri(uri,binding);
            }
        }else binding=bind(context,item,restoredRevision);
        NexusRegistry registry=new NexusRegistry(context);
        long position=0L;
        if(binding!=null){
            try{
                position=switch(binding.kind()){
                    case "local"->registry.playbackPosition(binding.identity());
                    case "cloud"->registry.cloudPlaybackPosition(playbackUri,binding.identity());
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
            case "cloud"->registry.noteCloudProgress(binding.resolvedCloudUri()==null?item.uri():binding.resolvedCloudUri(),item.mime(),item.name(),binding.identity(),true,offset,duration);
            case "device"->registry.noteDeviceProgress(item.uri(),item.mime(),item.name(),binding.identity(),true,offset,duration);
            default->throw new IllegalArgumentException("Invalid playback source");
        }
    }
}

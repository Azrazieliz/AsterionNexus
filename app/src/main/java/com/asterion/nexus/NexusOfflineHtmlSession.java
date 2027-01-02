package com.asterion.nexus;

import android.content.Context;
import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import com.openlocal.office.core.FgCloudRevision;
import com.openlocal.office.core.FgTeraboxClient;
import com.openlocal.office.core.FgTeraboxDocumentsProvider;
import com.openlocal.office.core.SeekableZip;
import java.io.*;
import java.net.URI;
import java.security.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.zip.ZipEntry;

/** Private, read-only mounted web document. Every cache entry is a complete,
 * extent-checked scratch file, never a permanent Library original. The
 * browser cannot address native files/URIs; it may request literal paths
 * through this single project-specific resolver and no other account. */
final class NexusOfflineHtmlSession implements Closeable {
    interface Source {
        String identity();
        long length();
        String sha();
        default String md5(){return null;}
        default String historyIdentity(){return sha();}
        default Uri historyUri(){return null;}
        InputStream open()throws Exception;
        void check()throws IOException;
        default ParcelFileDescriptor descriptor()throws IOException{return null;}
        default String cloudScope(){return null;}
        default String cloudPath(){return null;}
    }
    private record Resource(InputStream input,long length,String checksum,String mime,String charset){}
    record Asset(File file,String mime,String charset){}
    private final Context app;
    private final Source source;
    private final Uri sourceUri;
    final String name,identity,registeredSha;
    volatile String host;
    private final NexusSpreadsheetStream.Scratch scratch;
    private final Map<String,Asset> cached=new ConcurrentHashMap<>();
    private final Map<String,java.util.concurrent.CompletableFuture<Asset>> loading=new ConcurrentHashMap<>();
    private final Set<String> missing=ConcurrentHashMap.newKeySet();
    private final Map<NexusOfflineHtmlMimeArchive.Part,Asset> projectedParts=new ConcurrentHashMap<>();
    private final Map<NexusOfflineHtmlMimeArchive.Part,CompletableFuture<Asset>> projectingParts=new ConcurrentHashMap<>();
    private final Set<NexusOfflineHtmlMimeArchive.Part> projectionFailed=ConcurrentHashMap.newKeySet();
    private final Set<NexusOfflineHtmlMimeArchive.Part> unmatchedAbsolute=ConcurrentHashMap.newKeySet();
    private final Map<String,FgCloudRevision.Selection> mediaVersions=new ConcurrentHashMap<>();
    private final Map<String,List<MediaPart>> mediaParts=new ConcurrentHashMap<>();
    private record MediaPart(long start,long end,File file){}
    record MediaResponse(String mime,long total,NexusOfflineHtmlPolicy.Range range,InputStream data){}
    static final class RangeFailure extends IOException {
        final long total;
        RangeFailure(long total,IOException cause){super("Unsatisfiable resource range",cause);this.total=total;}
    }
    private final Set<InputStream> opened=ConcurrentHashMap.newKeySet();
    private final Object mountLock=new Object();
    private volatile boolean closed;
    private volatile String mainPath,cloudRoot;
    private volatile LocalTree tree;
    private volatile File fileRoot;
    private volatile NexusOfflineHtmlMimeArchive mimeArchive;
    private SeekableZip zip;
    private NexusSpreadsheetStream.SelectedArchive zipOriginal;
    private Asset main;
    private NexusOfflineHtmlSession(Context app,Uri selected,String name,Source source)throws IOException{
        this.app=app.getApplicationContext();this.sourceUri=selected;this.name=name;this.source=source;
        registeredSha=source.sha();identity=source.identity();
        host="nexus-html-"+UUID.randomUUID().toString()+".invalid";
        scratch=new NexusSpreadsheetStream.Scratch(this.app,"offline-html-sessions");
    }
    static NexusOfflineHtmlSession open(Context context,Uri selected,String mime,String displayName,
            long ordinal,String memberPath,String witness,String expectedIdentity)throws Exception{
        if(selected==null)throw new IOException("No saved document selected");
        Source source=select(context,selected);
        if(expectedIdentity!=null&&!expectedIdentity.equals(selected.toString())&&!expectedIdentity.equals(source.identity())
            &&!expectedIdentity.equals(source.historyIdentity())&&!NexusPlaybackHistory.sameCloudRevision(expectedIdentity,source.historyIdentity()))throw new IOException("Selected document revision changed");
        String actualName=displayName;
        if(actualName==null||actualName.isBlank())actualName=sourceName(context,selected);
        if(actualName==null||actualName.isBlank())actualName="document.html";
        if(ordinal>0)actualName=memberPath;
        NexusOfflineHtmlSession mounted=new NexusOfflineHtmlSession(context,selected,actualName,source);
        boolean success=false;
        try{
            if(ordinal>0)mounted.mountZip(ordinal,memberPath,witness);
            else mounted.mountFile(mime,actualName);
            source.check();
            success=true;return mounted;
        }finally{if(!success)mounted.close();}
    }
    private static String sourceName(Context app,Uri uri){
        if("file".equals(uri.getScheme()))return uri.getLastPathSegment();
        try(Cursor row=app.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(row!=null&&row.moveToFirst()&&!row.isNull(0))return row.getString(0);
        }catch(RuntimeException ignored){}
        return uri.getLastPathSegment();
    }
    private static String leaf(String path){return path.substring(path.lastIndexOf('/')+1);}
    private String checkedMainName(String path)throws IOException{return NexusOfflineHtmlPolicy.literal(leaf(path));}
    private void mountFile(String mime,String name)throws Exception{
        mainPath=checkedMainName(name);
        String declared=NexusOfflineHtmlPolicy.type(mime);
        boolean mhtml=NexusOfflineHtmlPolicy.mhtml(name)||"application/x-mimearchive".equals(declared)||"application/x-mhtml".equals(declared);
        if(mhtml){
            // Preserve a selected registered original's SHA while parsing
            // the complete envelope, not just its admitted MIME parts.
            try(InputStream original=source.open()){
                File raw=store(original,source.length(),source.sha(),source.md5());
                source.check();
                try(InputStream in=new FileInputStream(raw)){
                    mimeArchive=NexusOfflineHtmlMimeArchive.parse(in,bytes->store(bytes,-1L,null,null));
                }finally{raw.delete();}
            }
            mainPath=mimeArchive.entryPath();
            var root=mimeArchive.entry();
            main=new Asset(root.file(),root.mime(),root.charset());return;
        }
        String type=NexusOfflineHtmlPolicy.type(mime);
        if(!NexusOfflineHtmlPolicy.html(type))type=NexusOfflineHtmlPolicy.mime(name);
        if(!NexusOfflineHtmlPolicy.html(type))throw new IOException("Selected original is not an HTML document");
        try(InputStream in=source.open()){
            main=new Asset(store(in,source.length(),source.sha(),source.md5()),type,null);
        }
        source.check();cached.put(mainPath,main);
    }
    private void mountZip(long ordinal,String memberPath,String witness)throws Exception{
        String path=NexusOfflineHtmlPolicy.literal(memberPath);
        if(!NexusOfflineHtmlPolicy.supports(null,path))throw new IOException("No HTML member selected");
        zipOriginal=NexusSpreadsheetStream.seekableArchive(scratch,source.descriptor(),source.length(),()->{
            try{return source.open();}catch(Exception failure){throw io(failure);}
        });
        zip=new SeekableZip(zipOriginal.descriptor(),new File(scratch.directory,"directory.sqlite"));
        if(zipOriginal.expected()>=0&&zip.size()!=zipOriginal.expected())throw new IOException("Selected archive changed");
        List<ZipEntry> rows=zip.filePage(ordinal-1,1);
        if(rows.size()!=1)throw new IOException("Selected archive member unavailable");
        ZipEntry entry=rows.get(0);
        if(!path.equals(entry.getName())||!Objects.equals(witness,NexusArchiveMemberProvider.witness(ordinal,entry)))
            throw new IOException("Selected archive member changed");
        if(NexusOfflineHtmlPolicy.mhtml(path)){
            try(InputStream in=zip.verifiedMember(entry)){
                File raw=store(in,entry.getSize(),null,null);
                try(InputStream envelope=new FileInputStream(raw)){
                    mimeArchive=NexusOfflineHtmlMimeArchive.parse(envelope,bytes->store(bytes,-1L,null,null));
                }finally{raw.delete();}
            }
            mainPath=mimeArchive.entryPath();
            var root=mimeArchive.entry();
            main=new Asset(root.file(),root.mime(),root.charset());
        }else{
            mainPath=path;
            try(InputStream in=zip.verifiedMember(entry)){
                main=new Asset(store(in,entry.getSize(),null,null),NexusOfflineHtmlPolicy.mime(path),null);
            }
            cached.put(mainPath,main);
        }
    }
    String entryUrl()throws IOException{
        var archive=mimeArchive;
        return archive==null?NexusOfflineHtmlPolicy.localUrl(host,mainPath):archive.entryUrl(host);
    }
    String key(){return NexusOriginalStore.sourceKey(identity+"\n"+name);}
    String historyIdentity(){return source.historyIdentity();}
    Uri historyUri(){return source.historyUri()==null?sourceUri:source.historyUri();}
    boolean savedMimeArchive(){return mimeArchive!=null;}
    boolean projectMounted(){return zip!=null||mimeArchive!=null||cloudRoot!=null||tree!=null||fileRoot!=null;}
    String cloudPath(){return source.cloudPath();}
    List<String> cloudRoots(){
        String path=source.cloudPath();if(path==null||mimeArchive!=null||zip!=null)return List.of();
        ArrayList<String> roots=new ArrayList<>();
        for(int slash=path.lastIndexOf('/');slash>=0;){
            if(slash==0)break; // A document is not a grant to the entire TeraBox account.
            String parent=path.substring(0,slash);roots.add(parent);slash=parent.lastIndexOf('/');
        }
        return roots;
    }
    /** Widen only through explicit native selection. Never use an authored
     * request parameter to authorize a cloud path or a parent directory. */
    void selectCloudRoot(String chosen)throws IOException{
        synchronized(mountLock){
            active();source.check();
            if(!cloudRoots().contains(chosen))throw new IOException("Project directory is outside the selected original");
            String path=source.cloudPath(),relative=path.substring("/".equals(chosen)?1:chosen.length()+1);
            mainPath=NexusOfflineHtmlPolicy.literal(relative);
            cloudRoot=chosen;tree=null;fileRoot=null;
            rotateOrigin();
        }
    }
    boolean fileProjectPossible(){return "file".equals(sourceUri.getScheme())&&mimeArchive==null&&zip==null;}
    List<String> fileRoots()throws IOException{
        if(!fileProjectPossible())return List.of();
        File selected=new File(Objects.requireNonNull(sourceUri.getPath())).getCanonicalFile();
        // Internal app stores are never exposed to an active document.
        File data=app.getDataDir().getCanonicalFile();
        if(beneath(data,selected))return List.of();
        ArrayList<String> roots=new ArrayList<>();
        for(File p=selected.getParentFile();p!=null&&p.getParentFile()!=null;p=p.getParentFile()){
            String path=p.getCanonicalPath();
            if(path.equals("/storage")||path.equals("/sdcard")||path.equals("/data")||path.equals("/mnt"))break;
            roots.add(path);
            // Do not suggest Android's root/storage mount as a project.
            if(path.matches("/storage/(?:emulated/[0-9]+|[^/]+)"))break;
        }
        return roots;
    }
    void selectFileRoot(String chosen)throws IOException{
        synchronized(mountLock){
            active();source.check();
            if(!fileRoots().contains(chosen))throw new IOException("Project directory is outside the selected original");
            File selected=new File(Objects.requireNonNull(sourceUri.getPath())).getCanonicalFile();
            File root=new File(chosen).getCanonicalFile();
            if(!beneath(root,selected))throw new IOException("Local project directory changed");
            mainPath=NexusOfflineHtmlPolicy.literal(selected.getPath().substring(root.getPath().length()+1));
            fileRoot=root;cloudRoot=null;tree=null;
            rotateOrigin();
        }
    }
    boolean treePossible(){
        return mimeArchive==null&&zip==null&&"content".equals(sourceUri.getScheme())
            &&!FgTeraboxDocumentsProvider.AUTHORITY.equals(sourceUri.getAuthority())
            &&DocumentsContract.isDocumentUri(app,sourceUri);
    }
    void selectTree(Uri root)throws IOException{
        synchronized(mountLock){
            active();source.check();if(!treePossible())throw new IOException("Selected source has no document-tree identity");
            LocalTree local=LocalTree.open(app,root,sourceUri);
            local.checkGrant();tree=local;cloudRoot=null;fileRoot=null;
            mainPath=local.mainPath;
            rotateOrigin();
        }
    }
    private void rotateOrigin(){
        cached.clear();cached.put(mainPath,main);missing.clear();mediaVersions.clear();mediaParts.clear();
        // The previous renderer cannot acquire wider project access through
        // its old synthetic origin, even during asynchronous reload.
        host="nexus-html-"+UUID.randomUUID().toString()+".invalid";
    }
    private static boolean beneath(File root,File child){
        String base=root.getPath();return child.getPath().startsWith(base+File.separator);
    }
    private static final class LocalTree{
        final Context context;final Uri tree;final String rootId,mainPath;
        LocalTree(Context context,Uri tree,String rootId,String mainPath){this.context=context;this.tree=tree;this.rootId=rootId;this.mainPath=mainPath;}
        static LocalTree open(Context app,Uri tree,Uri selected)throws IOException{
            try{
                if(tree==null||!DocumentsContract.isTreeUri(tree)||!Objects.equals(tree.getAuthority(),selected.getAuthority()))
                    throw new IOException("Choose a directory that contains this document");
                String root=DocumentsContract.getTreeDocumentId(tree),id=DocumentsContract.getDocumentId(selected);
                Uri within=DocumentsContract.buildDocumentUriUsingTree(tree,id);
                var actual=DocumentsContract.findDocumentPath(app.getContentResolver(),within);
                List<String> lineage=actual==null?List.of():actual.getPath();
                if(lineage.isEmpty()||!root.equals(lineage.get(0))||!id.equals(lineage.get(lineage.size()-1))||lineage.size()<2)
                    throw new IOException("The chosen folder does not contain this selected document");
                StringBuilder path=new StringBuilder();LocalTree reader=new LocalTree(app,tree,root,"");
                String previous=root;
                for(int i=1;i<lineage.size();i++){
                    String childId=lineage.get(i);String childName=reader.name(childId);
                    if(!childId.equals(reader.child(previous,childName).id))throw new IOException("Ambiguous document tree");
                    if(i>1)path.append('/');path.append(childName);previous=childId;
                }
                return new LocalTree(app,tree,root,NexusOfflineHtmlPolicy.literal(path.toString()));
            }catch(RuntimeException invalid){throw new IOException("Cannot verify this project folder",invalid);}
        }
        void checkGrant()throws IOException{
            if(context.checkUriPermission(tree,android.os.Process.myPid(),android.os.Process.myUid(),android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                !=android.content.pm.PackageManager.PERMISSION_GRANTED)throw new IOException("Project directory permission was revoked");
        }
        private record Node(String id,String mime,long size,long modified){}
        private String name(String document)throws IOException{
            Uri uri=DocumentsContract.buildDocumentUriUsingTree(tree,document);
            try(Cursor c=context.getContentResolver().query(uri,new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){
                if(c!=null&&c.moveToFirst()&&!c.isNull(0))return c.getString(0);
            }
            throw new IOException("Selected document tree changed");
        }
        private Node child(String parent,String name)throws IOException{
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,parent);
            String[] columns={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED};
            Node result=null;
            try(Cursor row=context.getContentResolver().query(children,columns,null,null,null)){
                if(row==null)throw new IOException("Project folder unavailable");
                while(row.moveToNext()){
                    NexusSpreadsheetStream.active();
                    if(name.equals(row.getString(1))){
                        if(result!=null)throw new IOException("Ambiguous resource name in project");
                        result=new Node(row.getString(0),row.getString(2),row.isNull(3)?-1:row.getLong(3),row.isNull(4)?-1:row.getLong(4));
                    }
                }
            }
            if(result==null)throw new FileNotFoundException("Missing project resource");
            return result;
        }
        Resource resource(String path,String type)throws IOException{
            String id=rootId;String[] parts=path.split("/");Node last=null;
            for(int i=0;i<parts.length;i++){
                last=child(id,parts[i]);id=last.id;
                if((i<parts.length-1)!=DocumentsContract.Document.MIME_TYPE_DIR.equals(last.mime))
                    throw new IOException("Project directory structure changed");
            }
            if(last==null)throw new IOException("Missing project resource");
            Uri uri=DocumentsContract.buildDocumentUriUsingTree(tree,last.id);
            InputStream raw=context.getContentResolver().openInputStream(uri);
            if(raw==null)throw new IOException("Project resource unavailable");
            // If provided, check revision metadata at EOF; no source mutation.
            Node selected=last;
            InputStream checked=new FilterInputStream(raw){
                private boolean ended;
                private void verify()throws IOException{
                    if(ended)return;ended=true;
                    try(Cursor c=context.getContentResolver().query(uri,new String[]{DocumentsContract.Document.COLUMN_SIZE,
                            DocumentsContract.Document.COLUMN_LAST_MODIFIED},null,null,null)){
                        if(c==null||!c.moveToFirst()||selected.size>=0&&(c.isNull(0)||c.getLong(0)!=selected.size)
                            ||selected.modified>0&&(c.isNull(1)||c.getLong(1)!=selected.modified))
                            throw new IOException("Project source changed while reading");
                    }
                }
                @Override public int read()throws IOException{int n=super.read();if(n<0)verify();return n;}
                @Override public int read(byte[] b,int o,int l)throws IOException{int n=super.read(b,o,l);if(n<0)verify();return n;}
            };
            return new Resource(checked,last.size,null,type,null);
        }
    }
    private void active()throws IOException{
        NexusSpreadsheetStream.active();if(closed)throw new IOException("Saved webpage closed");
        String scope=source.cloudScope();
        if(scope!=null&&!FgTeraboxClient.retainedScopeActive(app,scope))throw new IOException("Selected TeraBox account is no longer authorized");
        LocalTree project=tree;if(project!=null)project.checkGrant();
    }
    Set<String> origins(){return mimeArchive==null?Set.of():mimeArchive.renderingOrigins(host);}
    Set<String> virtualBases(){return mimeArchive==null?Set.of():mimeArchive.virtualOrigins(host);}
    List<String> dynamicAliasScripts(){return mimeArchive==null?List.of():NexusOfflineHtmlPolicy.archiveAliasScripts(mimeArchive.dynamicAliases(host));}
    boolean owns(URI requested){
        var archive=mimeArchive;
        return archive==null?NexusOfflineHtmlPolicy.own(requested,host):archive.owns(requested,host);
    }
    String permitCorsOrigin(String requested){
        if(requested==null)return null;
        try{
            URI uri=NexusOfflineHtmlPolicy.uri(requested);
            if(!owns(uri)||uri.getRawQuery()!=null||uri.getRawFragment()!=null||
                uri.getRawPath()!=null&&!uri.getRawPath().isEmpty())return null;
            return "https://"+uri.getHost();
        }catch(IOException invalid){return null;}
    }
    String savedLocation(URI requested){
        if(!owns(requested))return null;
        if(mimeArchive!=null)return mimeArchive.savedLocation(requested,host);
        return requested.getRawPath()+(requested.getRawQuery()==null?"":"?"+requested.getRawQuery())+
            (requested.getRawFragment()==null?"":"#"+requested.getRawFragment());
    }
    URI restoredLocation(String saved)throws IOException{
        if(mimeArchive!=null)return mimeArchive.restoredLocation(saved,host);
        if(!saved.startsWith("/")||saved.startsWith("//"))throw new IOException("Invalid saved webpage location");
        URI target=NexusOfflineHtmlPolicy.uri("https://"+host+saved);
        if(!owns(target)||navigation(target)==null)throw new IOException("Saved webpage unavailable");
        return target;
    }
    int missingCount(){return missing.size();}
    boolean projectionUnavailable(){return !projectionFailed.isEmpty();}
    boolean unmatchedAbsolute(){return !unmatchedAbsolute.isEmpty();}
    void unresolved(URI requested){
        // Count only requests from an admitted mounted namespace. Never
        // display raw external URLs, credentials or one warning per tracker.
        if(owns(requested)){
            if(mimeArchive!=null)missing.add(NexusOriginalStore.sourceKey(requested.toASCIIString()));
            else try{missing.add(NexusOfflineHtmlPolicy.relative(requested,host));}catch(IOException ignored){}
        }
    }
    private NexusOfflineHtmlMimeArchive.Part archivedPart(NexusOfflineHtmlMimeArchive archive,URI requested)throws IOException{
        var part=archive.resolve(requested,host);
        if(part==null||!NexusOfflineHtmlPolicy.safeMime(part.mime()))throw new FileNotFoundException("Saved resource missing");
        return part;
    }
    /** Passive comprehension always reads the exact decoded MIME part,
     * not the display projection which substitutes local archive aliases. */
    Asset passiveAsset(URI requested)throws IOException{
        active();NexusOfflineHtmlMimeArchive archive=mimeArchive;
        if(archive==null)return asset(requested);
        var part=archivedPart(archive,requested);return new Asset(part.file(),part.mime(),part.charset());
    }
    private Asset projectedAsset(NexusOfflineHtmlMimeArchive archive,NexusOfflineHtmlMimeArchive.Part part)throws IOException{
        Asset original=new Asset(part.file(),part.mime(),part.charset());
        if(!NexusOfflineHtmlArchiveProjection.supported(part.mime()))return original;
        Asset ready=projectedParts.get(part);if(ready!=null)return ready;
        CompletableFuture<Asset> future=new CompletableFuture<>(),prior=projectingParts.putIfAbsent(part,future);
        if(prior!=null)try{
            ready=prior.get();active();return ready;
        }catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new InterruptedIOException("Saved webpage projection cancelled");}
        catch(java.util.concurrent.ExecutionException failed){Throwable cause=failed.getCause();throw cause instanceof IOException e?e:new IOException("Saved webpage projection failed",cause);}
        File target=new File(scratch.directory,"display-"+UUID.randomUUID());boolean retained=false;
        try{
            active();NexusSpreadsheetStream.available(scratch.directory);
            var outcome=NexusOfflineHtmlArchiveProjection.render(part,archive,host,target,()->{
                active();NexusSpreadsheetStream.available(scratch.directory);
            });
            active();
            if(outcome.unresolvedAbsolute())unmatchedAbsolute.add(part);else unmatchedAbsolute.remove(part);
            ready=outcome.changed()?new Asset(target,part.mime(),outcome.charset()):original;
            retained=outcome.changed();
            projectedParts.put(part,ready);projectionFailed.remove(part);future.complete(ready);return ready;
        }catch(IOException unavailable){
            // Preserve ordinary original rendering on a decoder or scratch
            // failure without opening any absolute file URI. A visible
            // limitation explains unprojected saved links.
            try{active();}catch(IOException stopped){future.completeExceptionally(stopped);throw stopped;}
            projectionFailed.add(part);projectedParts.put(part,original);future.complete(original);return original;
        }catch(RuntimeException failure){future.completeExceptionally(failure);throw new IOException("Saved webpage projection failed",failure);}
        catch(Error failure){future.completeExceptionally(failure);throw failure;}
        finally{projectingParts.remove(part,future);if(!retained)target.delete();}
    }
    Asset asset(URI requested)throws IOException{
        active();
        NexusOfflineHtmlMimeArchive archive=mimeArchive;
        if(archive!=null)return projectedAsset(archive,archivedPart(archive,requested));
        String path=NexusOfflineHtmlPolicy.relative(requested,host);
        Asset ready=cached.get(path);
        if(ready!=null)return ready;
        // A short mount lock snapshots authority only. Distinct resource
        // downloads may overlap; repeated requests for one exact resource
        // share the same verification and temporary copy.
        final Mount mount;
        final String key,type;
        final java.util.concurrent.CompletableFuture<Asset> future=new java.util.concurrent.CompletableFuture<>();
        java.util.concurrent.CompletableFuture<Asset> existing;
        synchronized(mountLock){
            active();if(!NexusOfflineHtmlPolicy.own(requested,host))throw new IOException("Project scope changed");
            ready=cached.get(path);if(ready!=null)return ready;
            mount=new Mount(host,cloudRoot,tree,fileRoot,zip);key=mount.origin+"\n"+path;
            type=NexusOfflineHtmlPolicy.projectMime(path,mount.cloudRoot!=null||mount.tree!=null||mount.fileRoot!=null||mount.zip!=null);
            if(type==null)throw new FileNotFoundException("Unsupported local web resource");
            existing=loading.putIfAbsent(key,future);
        }
        if(existing!=null){
            try{ready=existing.get();active();if(!mount.origin.equals(host))throw new IOException("Project scope changed");return ready;}
            catch(InterruptedException cancelled){Thread.currentThread().interrupt();throw new InterruptedIOException("Saved webpage opening cancelled");}
            catch(java.util.concurrent.ExecutionException failed){Throwable cause=failed.getCause();throw cause instanceof IOException e?e:new IOException("Local project resource unavailable",cause);}
        }
        File staged=null;
        try{
            Resource resource=resource(mount,path,type);
            try(InputStream in=resource.input()){
                staged=store(in,resource.length(),null,resource.checksum());
                if("image/svg+xml".equals(type)&&"svgz".equals(NexusOfflineHtmlPolicy.extension(path))){
                    // The exact compressed original is verified first. A
                    // private display derivative is decoded through the same
                    // resource-aware streaming store, including gzip trailer
                    // validation and cleanup, never sent as mislabeled XML.
                    File compressed=staged;
                    try(InputStream decoded=NexusOfflineHtmlPolicy.svgz(new FileInputStream(compressed))){
                        staged=store(decoded,-1,null,null);
                    }finally{if(!compressed.equals(staged))compressed.delete();}
                }
                active();if(mount.zip!=null)source.check();
                synchronized(mountLock){
                    active();if(!mount.origin.equals(host))throw new IOException("Project scope changed");
                    ready=new Asset(staged,resource.mime(),resource.charset());
                    cached.put(path,ready);missing.remove(path);staged=null;
                }
                future.complete(ready);return ready;
            }
        }catch(Exception invalid){
            if(mount.origin.equals(host))missing.add(path);IOException failure=io(invalid);future.completeExceptionally(failure);throw failure;
        }catch(Error failure){future.completeExceptionally(failure);throw failure;}
        finally{loading.remove(key,future);if(staged!=null)staged.delete();}
    }
    private record Mount(String origin,String cloudRoot,LocalTree tree,File fileRoot,SeekableZip zip){}
    String navigation(URI requested)throws IOException{
        active();
        if(mimeArchive!=null)return mimeArchive.localNavigation(requested,host);
        String path=NexusOfflineHtmlPolicy.relative(requested,host);
        if(!path.equals(mainPath)&&!NexusOfflineHtmlPolicy.html(NexusOfflineHtmlPolicy.mime(path)))return null;
        return requested.toASCIIString();
    }
    /** Media in an authorized cloud project starts delivering immediately
     * from the same revision-pinned range transport as Gallery. A completed
     * range is retained only inside this scratch lease and can be replayed
     * without a network request. A partial response is never promoted as a
     * complete media resource. */
    MediaResponse cloudMedia(URI requested,String rangeHeader,boolean head)throws IOException {
        String project=cloudRoot;
        if(project==null||mimeArchive!=null||zip!=null||!NexusOfflineHtmlPolicy.own(requested,host))return null;
        final String origin=host,path=NexusOfflineHtmlPolicy.relative(requested,origin),type=NexusOfflineHtmlPolicy.mime(path);
        if(type==null||!type.startsWith("audio/")&&!type.startsWith("video/"))return null;
        active();if(cached.containsKey(path))return null;
        String scope=source.cloudScope(),full=("/".equals(project)?"":project)+"/"+path;
        FgCloudRevision.Selection revision=mediaVersions.get(path);
        try{
            if(revision==null){
                synchronized(mountLock){
                    active();if(!origin.equals(host))throw new IOException("Project scope changed");
                    revision=mediaVersions.get(path);
                    if(revision==null){
                        FgTeraboxClient cloud=FgTeraboxClient.forScope(app,scope);
                        revision=revision(full,cloud.selectedFileMetadata(full));mediaVersions.put(path,revision);
                    }
                }
            }
            final FgCloudRevision.Selection expected=revision;
            NexusOfflineHtmlPolicy.Range range;
            try{range=NexusOfflineHtmlPolicy.range(rangeHeader,expected.size);}
            catch(IOException invalid){throw new RangeFailure(expected.size,invalid);}
            long first=range==null?0:range.start(),last=range==null?expected.size-1:range.end();
            if(head||expected.size==0)return new MediaResponse(type,expected.size,range,new ByteArrayInputStream(new byte[0]));
            InputStream streaming=spanMedia(path,origin,type,scope,full,expected,first,last);
            return new MediaResponse(type,expected.size,range,streaming);
        }catch(Exception unavailable){throw io(unavailable);}
    }
    private InputStream spanMedia(String path,String origin,String type,String scope,String full,
            FgCloudRevision.Selection expected,long first,long last)throws IOException {
        final MessageDigest verification=first==0&&last==expected.size-1?digest(expected.md5,"MD5"):null;
        InputStream response=new InputStream(){
            long cursor=first,until=-1;
            InputStream current;volatile boolean done;
            private void openNext()throws IOException {
                active();if(done||!origin.equals(host))throw new IOException("Saved resource no longer active");
                if(current!=null){current.close();current=null;}
                Asset complete=cached.get(path);
                if(complete!=null){
                    until=last;current=assetStream(complete,new NexusOfflineHtmlPolicy.Range(cursor,last));return;
                }
                List<MediaPart> candidates=new ArrayList<>();
                List<NexusOfflineHtmlPolicy.Range> intervals=new ArrayList<>();
                for(MediaPart part:mediaParts.getOrDefault(path,List.of())){
                    if(part.file.isFile()&&part.file.length()==part.end-part.start+1){
                        candidates.add(part);intervals.add(new NexusOfflineHtmlPolicy.Range(part.start,part.end));
                    }
                }
                NexusOfflineHtmlPolicy.Slice slice=NexusOfflineHtmlPolicy.nextSlice(cursor,last,intervals);
                until=slice.end();
                if(slice.retained()>=0){
                    MediaPart part=candidates.get(slice.retained());
                    current=assetStream(new Asset(part.file,type,null),
                        new NexusOfflineHtmlPolicy.Range(cursor-part.start,until-part.start));
                }else current=mediaInterval(path,origin,type,scope,full,expected,cursor,until);
            }
            @Override public int read(byte[] b,int off,int len)throws IOException{
                Objects.checkFromIndexSize(off,len,b.length);if(len==0)return 0;if(done||cursor>last)return -1;
                try{
                    if(current==null||cursor>until)openNext();
                    active();if(!origin.equals(host))throw new IOException("Project scope changed");
                    int n=current.read(b,off,(int)Math.min(len,until-cursor+1));
                    if(n<=0)throw new EOFException("Incomplete saved media interval");
                    if(verification!=null)verification.update(b,off,n);cursor+=n;
                    if(cursor>until){current.close();current=null;}
                    if(cursor>last&&verification!=null&&!expected.md5.equalsIgnoreCase(hex(verification.digest()))){
                        if(origin.equals(host)){cached.remove(path);mediaParts.remove(path);}
                        throw new IOException("Cloud media checksum changed across retained ranges");
                    }
                    return n;
                }catch(IOException unavailable){
                    if(origin.equals(host))missing.add(path);
                    if(current!=null)try{current.close();}catch(IOException ignored){}finally{current=null;}
                    throw unavailable;
                }
            }
            @Override public int read()throws IOException{byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;}
            @Override public void close()throws IOException{if(!done){done=true;opened.remove(this);if(current!=null){current.close();current=null;}}}
        };
        opened.add(response);
        if(closed){response.close();throw new IOException("Saved webpage closed");}
        return response;
    }
    private InputStream mediaInterval(String path,String origin,String type,String scope,String full,
            FgCloudRevision.Selection expected,long first,long last)throws IOException{
        try{
            long count=last-first+1;
            // Keep the existing disk reserve. A huge video may still
            // stream without retaining a full private temporary copy.
            long free=scratch.directory.getUsableSpace();
            final boolean canCache=count<=free-Math.max(64L<<20,free/20);
            final boolean fullFile=first==0&&last==expected.size-1;
            final MessageDigest checksum=fullFile?digest(expected.md5,"MD5"):null;
            FgTeraboxClient cloud=FgTeraboxClient.forScope(app,scope);
            InputStream raw=fullFile?cloud.openCompleteVerificationStream(full,expected):
                cloud.openRangeStream(full,first,expected.size,expected);
            if(!origin.equals(host)||closed){raw.close();throw new IOException("Project scope changed");}
            final File temporary=canCache?new File(scratch.directory,"media-"+UUID.randomUUID()):null;
            InputStream streaming=new InputStream(){
                FileOutputStream out;
                long remaining=count,received;
                volatile boolean done;boolean committed,failed;
                {
                    if(temporary!=null)try{out=new FileOutputStream(temporary);}
                    catch(IOException unavailable){temporary.delete();}
                }
                private void check()throws IOException{
                    active();if(!origin.equals(host)||done)throw new IOException("Saved resource no longer active");
                }
                private void discard(){
                    if(out!=null){try{out.close();}catch(IOException ignored){}out=null;}
                    if(temporary!=null&&!committed)temporary.delete();
                }
                private void retain(long through,boolean complete){
                    if(out==null)return;
                    try{
                        out.getFD().sync();out.close();out=null;
                        synchronized(mountLock){
                            if(!origin.equals(host)||closed){temporary.delete();return;}
                            if(complete)cached.putIfAbsent(path,new Asset(temporary,type,null));
                            else mediaParts.compute(path,(key,parts)->{
                                ArrayList<MediaPart> next=new ArrayList<>(parts==null?List.of():parts);
                                next.add(new MediaPart(first,through,temporary));return List.copyOf(next);
                            });
                            committed=true;missing.remove(path);
                        }
                    }catch(IOException cacheFailure){discard();} // optional cache failure must not stop playback
                }
                private void capture(byte[] bytes,int off,int n)throws IOException{
                    if(checksum!=null)checksum.update(bytes,off,n);
                    if(out!=null)try{
                        out.write(bytes,off,n);
                        if((received>>>20)!=((received+n)>>>20))NexusSpreadsheetStream.available(scratch.directory);
                    }catch(IOException noSpace){discard();}
                    received+=n;remaining-=n;
                    if(remaining==0){
                        if(fullFile&&raw.read()!=-1)throw new IOException("Cloud media extent changed");
                        if(checksum!=null&&!expected.md5.equalsIgnoreCase(hex(checksum.digest())))throw new IOException("Cloud media checksum changed");
                        retain(last,fullFile);
                    }
                }
                @Override public int read(byte[] b,int o,int l)throws IOException{
                    Objects.checkFromIndexSize(o,l,b.length);
                    if(l==0)return 0;if(done||remaining==0)return -1;check();
                    try{
                        int n=raw.read(b,o,(int)Math.min(l,remaining));if(n<=0)throw new EOFException("Incomplete media range");
                        capture(b,o,n);return n;
                    }catch(IOException unavailable){failed=true;throw unavailable;}
                }
                @Override public int read()throws IOException{byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;}
                @Override public void close()throws IOException{
                    if(done)return;done=true;opened.remove(this);
                    try{raw.close();}finally{
                        // A seek/cancel retains only the prefix actually
                        // received from this pinned revision, never an
                        // interval that failed during transport.
                        if(!failed&&!closed&&received>0&&origin.equals(host))retain(first+received-1,false);
                        discard();
                    }
                }
            };
            opened.add(streaming);
            if(closed){streaming.close();throw new IOException("Saved webpage closed");}
            return streaming;
        }catch(Exception unavailable){throw io(unavailable);}
    }
    private Resource resource(Mount mount,String path,String type)throws Exception{
        // All project roots were chosen by the native UI, not by HTML.
        if(mount.zip!=null){
            source.check();ZipEntry entry=mount.zip.getEntry(path);
            if(entry==null||entry.isDirectory())throw new FileNotFoundException("Archive resource unavailable");
            return new Resource(mount.zip.verifiedMember(entry),entry.getSize(),null,type,null);
        }
        if(mount.cloudRoot!=null){
            String full=("/".equals(mount.cloudRoot)?"":mount.cloudRoot)+"/"+path;
            var client=FgTeraboxClient.forScope(app,source.cloudScope());client.requireScope(source.cloudScope());
            var detail=client.selectedFileMetadata(full);FgCloudRevision.Selection revision=revision(full,detail);
            return new Resource(revision.size==0?new ByteArrayInputStream(new byte[0]):client.openCompleteVerificationStream(full,revision),
                revision.size,revision.md5,type,null);
        }
        if(mount.tree!=null)return mount.tree.resource(path,type);
        if(mount.fileRoot!=null){
            File actual=new File(mount.fileRoot,path).getCanonicalFile();
            if(!beneath(mount.fileRoot,actual)||!actual.isFile())throw new FileNotFoundException("Project file unavailable");
            long len=actual.length(),modified=actual.lastModified();
            InputStream input=new FilterInputStream(new FileInputStream(actual)){
                private void verify()throws IOException{
                    if(!actual.isFile()||actual.length()!=len||actual.lastModified()!=modified)
                        throw new IOException("Local project resource changed while reading");
                }
                @Override public int read()throws IOException{int n=super.read();if(n<0)verify();return n;}
                @Override public int read(byte[] b,int o,int l)throws IOException{int n=super.read(b,o,l);if(n<0)verify();return n;}
            };
            return new Resource(input,len,null,type,null);
        }
        throw new FileNotFoundException("No associated project folder was authorized");
    }
    InputStream assetStream(Asset asset,NexusOfflineHtmlPolicy.Range selected)throws IOException{
        active();RandomAccessFile file=new RandomAccessFile(asset.file(),"r");
        long length=file.length();long start=selected==null?0:selected.start(),end=selected==null?length:selected.end()+1;
        if(start<0||start>end||end>length){file.close();throw new IOException("Saved resource range changed");}
        file.seek(start);
        InputStream response=new InputStream(){
            long remaining=end-start;volatile boolean done;
            @Override public int read()throws IOException{
                active();if(done||remaining==0)return -1;int n=file.read();
                if(n<0)throw new EOFException("Saved resource changed");remaining--;return n;
            }
            @Override public int read(byte[] b,int o,int l)throws IOException{
                active();if(l==0)return 0;if(done||remaining==0)return -1;
                int n=file.read(b,o,(int)Math.min(l,remaining));if(n<=0)throw new EOFException("Saved resource changed");remaining-=n;return n;
            }
            @Override public void close()throws IOException{
                if(!done){done=true;opened.remove(this);file.close();}
            }
        };
        opened.add(response);
        if(closed){response.close();throw new IOException("Saved webpage closed");}
        return response;
    }
    Asset mainAsset(){return main;}
    InputStream passiveStream()throws IOException{return assetStream(main,null);}
    void verifyOpen()throws IOException{active();}
    void retryMissing(){
        missing.clear();for(var part:projectionFailed)projectedParts.remove(part);projectionFailed.clear();
    }
    String projectChoice(){
        if(cloudRoot!=null)return "cloud:"+cloudRoot;
        if(fileRoot!=null)return "file:"+fileRoot.getPath();
        LocalTree selected=tree;
        if(selected!=null){
            // A transient tree grant is useful for this open session only.
            // Reopening never silently grants or broadens its authority.
            try{for(var grant:app.getContentResolver().getPersistedUriPermissions())
                if(grant.isReadPermission()&&grant.getUri().equals(selected.tree))return "tree:"+selected.tree;
            }catch(RuntimeException unavailable){/* keep transient session only */}
        }
        return null;
    }
    private File store(InputStream in,long expected,String sha,String md5)throws IOException{
        active();NexusSpreadsheetStream.available(scratch.directory);
        long free=scratch.directory.getUsableSpace();
        if(expected>=0&&expected>free-Math.max(64L<<20,free/20))throw new IOException("Not enough temporary phone space for this project resource");
        File target=new File(scratch.directory,"part-"+UUID.randomUUID());long count=0,checked=0;boolean success=false;
        MessageDigest shaDigest=digest(sha,"SHA-256"),md5Digest=digest(md5,"MD5");
        opened.add(in);
        try(FileOutputStream out=new FileOutputStream(target)){
            byte[] buffer=new byte[128*1024];
            for(int n;(n=in.read(buffer))!=-1;){
                active();if(n<=0)throw new EOFException("Incomplete project resource");
                count=Math.addExact(count,n);if(expected>=0&&count>expected)throw new IOException("Project resource extent changed");
                out.write(buffer,0,n);if(shaDigest!=null)shaDigest.update(buffer,0,n);if(md5Digest!=null)md5Digest.update(buffer,0,n);
                if(count-checked>=1L<<20){NexusSpreadsheetStream.available(scratch.directory);checked=count;}
            }
            if(expected>=0&&count!=expected)throw new EOFException("Project resource truncated");
            if(shaDigest!=null&&!sha.equals(hex(shaDigest.digest()))||md5Digest!=null&&!md5.equalsIgnoreCase(hex(md5Digest.digest())))
                throw new IOException("Project resource checksum changed");
            active();out.getFD().sync();success=true;return target;
        }finally{opened.remove(in);if(!success)target.delete();}
    }
    private static MessageDigest digest(String expected,String algorithm)throws IOException{
        if(expected==null)return null;
        try{return MessageDigest.getInstance(algorithm);}catch(NoSuchAlgorithmException unavailable){throw new IOException("Cannot verify resource checksum",unavailable);}
    }
    private static String hex(byte[] digest){
        StringBuilder text=new StringBuilder();for(byte b:digest){text.append(Character.forDigit((b>>>4)&15,16));text.append(Character.forDigit(b&15,16));}return text.toString();
    }
    private static IOException io(Exception issue){return issue instanceof IOException x?x:new IOException("Local project resource unavailable",issue);}
    private static FgCloudRevision.Selection revision(String path,org.json.JSONObject details)throws IOException{
        if(details==null||!path.equals(details.optString("path"))||FgCloudRevision.number(details,"isdir",-1)!=0)
            throw new IOException("Selected resource unavailable");
        long id=FgCloudRevision.number(details,"fs_id",-1),size=FgCloudRevision.number(details,"size",-1),
            modified=FgCloudRevision.number(details,"server_mtime",-1);
        if(id<=0||size<0||modified<=0)throw new IOException("Missing selected resource revision");
        return new FgCloudRevision.Selection(path,id,size,modified,FgCloudRevision.checksum(details.optString("md5")));
    }
    private static Source select(Context context,Uri uri)throws Exception{
        Context app=context.getApplicationContext();ContentResolver resolver=app.getContentResolver();
        if(FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())){
            var scoped=FgTeraboxDocumentsProvider.scopedFile(uri);
            var client=FgTeraboxClient.forScope(app,scoped.scope);
            FgCloudRevision.Selection observed=FgTeraboxDocumentsProvider.revisionForUri(uri);
            if(observed==null){
                observed=revision(scoped.path,client.selectedFileMetadata(scoped.path));
                if(observed.size!=scoped.size)throw new IOException("Selected cloud document extent changed");
            }
            FgCloudRevision.Selection selected=observed;
            return new Source(){
                public String identity(){return "cloud-html:"+scoped.scope+":"+selected.path+":"+selected.suffix();}
                public long length(){return selected.size;}
                public String sha(){return null;}
                public String md5(){return selected.md5;}
                public String historyIdentity(){return scoped.scope+":"+selected.objectId+":"+selected.size+":"+selected.modified;}
                public Uri historyUri(){return FgTeraboxDocumentsProvider.uriForAccountSelection(scoped.scope,selected);}
                public String cloudScope(){return scoped.scope;}
                public String cloudPath(){return scoped.path;}
                public InputStream open()throws Exception{
                    FgTeraboxClient live=FgTeraboxClient.forScope(app,scoped.scope);
                    if(selected.size==0){selected.requireDetails(live.selectedFileMetadata(selected.path));return new ByteArrayInputStream(new byte[0]);}
                    return live.openCompleteVerificationStream(selected.path,selected);
                }
                public void check()throws IOException{
                    if(!FgTeraboxClient.retainedScopeActive(app,scoped.scope))throw new IOException("Selected cloud account unavailable");
                }
                public ParcelFileDescriptor descriptor()throws IOException{
                    Uri exact=FgTeraboxDocumentsProvider.uriForAccountSelection(scoped.scope,selected);
                    try{return resolver.openFileDescriptor(exact,"r");}catch(FileNotFoundException unavailable){return null;}
                }
            };
        }
        if((app.getPackageName()+".library").equals(uri.getAuthority())){
            NexusRegistry.Item item=NexusLibraryProvider.selectedOriginal(app,uri);
            NexusRegistry.RemoteLocation remote=NexusLibraryProvider.localOnly(app,uri)?null:NexusCloudRetention.plainReaderCloudSource(app,item);
            return new Source(){
                public String identity(){return item.registeredSelectionKey();}
                public long length(){return item.length;}
                public String sha(){return item.sha256;}
                public String cloudScope(){return remote==null?null:remote.account;}
                public String cloudPath(){return remote==null?null:remote.path;}
                public InputStream open()throws IOException{
                    InputStream in=resolver.openInputStream(uri);if(in==null)throw new FileNotFoundException("Registered original unavailable");return in;
                }
                public void check()throws IOException{
                    try{var current=NexusLibraryProvider.selectedOriginal(app,uri);
                        if(!item.registeredSelectionKey().equals(current.registeredSelectionKey()))throw new IOException("Registered original changed");
                    }catch(RuntimeException invalid){throw new IOException("Registered original unavailable",invalid);}
                }
                public ParcelFileDescriptor descriptor()throws IOException{try{return resolver.openFileDescriptor(uri,"r");}catch(FileNotFoundException unavailable){return null;}}
            };
        }
        if("file".equals(uri.getScheme())){
            File file=new File(Objects.requireNonNull(uri.getPath())).getCanonicalFile();
            if(!file.isFile())throw new IOException("Selected local file unavailable");
            long size=file.length(),modified=file.lastModified();
            return new Source(){
                public String identity(){return "file-html:"+file.getPath()+":"+size+":"+modified;}
                public long length(){return size;}
                public String sha(){return null;}
                public InputStream open()throws IOException{check();return new FileInputStream(file);}
                public void check()throws IOException{if(!file.isFile()||size!=file.length()||modified!=file.lastModified())throw new IOException("Selected local file changed");}
                public ParcelFileDescriptor descriptor()throws IOException{check();return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY);}
            };
        }
        if(!"content".equals(uri.getScheme()))throw new IOException("Only saved local or TeraBox originals may be rendered offline");
        NexusDeviceRevision retained=NexusDeviceRevision.read(app,uri);
        long observed=-1;
        try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.SIZE},null,null,null)){
            if(c!=null&&c.moveToFirst()&&!c.isNull(0))observed=c.getLong(0);
        }catch(RuntimeException ignored){}
        final long size=retained==null?observed:retained.size();
        String identity=retained==null?"session-html:"+UUID.randomUUID():retained.identity();
        return new Source(){
            public String identity(){return identity;}
            public long length(){return size;}
            public String sha(){return null;}
            public String historyIdentity(){return retained==null?null:retained.identity();}
            public InputStream open()throws IOException{
                check();InputStream in=resolver.openInputStream(uri);if(in==null)throw new IOException("Selected original unavailable");return in;
            }
            public void check()throws IOException{
                if(retained!=null&&!retained.equals(NexusDeviceRevision.read(app,uri)))throw new IOException("Selected document permission or revision changed");
            }
            public ParcelFileDescriptor descriptor()throws IOException{try{return resolver.openFileDescriptor(uri,"r");}catch(FileNotFoundException unavailable){return null;}}
        };
    }
    @Override public void close()throws IOException{
        if(closed)return;closed=true;
        for(InputStream in:opened)try{in.close();}catch(IOException ignored){}
        opened.clear();
        synchronized(mountLock){
            cached.clear();projectedParts.clear();projectionFailed.clear();unmatchedAbsolute.clear();
            try{if(zip!=null)zip.close();}finally{try{if(zipOriginal!=null)zipOriginal.descriptor().close();}finally{scratch.close();}}
        }
    }
}

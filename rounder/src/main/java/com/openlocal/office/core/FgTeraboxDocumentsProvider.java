package com.openlocal.office.core;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import android.net.Uri;
import java.io.IOException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import android.content.ContentResolver;
import java.util.Locale;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Android Storage Access Framework gateway for Asterion apps.
 * The user chooses TeraBox in the system file picker and grants individual
 * documents or folders. The ndus session stays in this app's private Keystore;
 * consumers receive ordinary content:// URIs, never login material or CDN URLs.
 *
 * Reads are HTTP byte ranges, not file downloads to local storage.
 */
public final class FgTeraboxDocumentsProvider extends DocumentsProvider {
    public static final String AUTHORITY = "com.asterion.nexus.terabox.documents";
    private static final String ROOT = "asterion-terabox";
    private static final String ROOT_DOC = "tb:/";
    private static final String[] ROOT_COLUMNS = {
        DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_DOCUMENT_ID,
        DocumentsContract.Root.COLUMN_TITLE, DocumentsContract.Root.COLUMN_SUMMARY,
        DocumentsContract.Root.COLUMN_FLAGS, DocumentsContract.Root.COLUMN_ICON
    };
    private static final String[] DOC_COLUMNS = {
        DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_FLAGS
    };
    private FgTeraboxClient client;
    // Avoid serialising all readers behind one long Cloud read without
    // creating an unbounded thread or a full archive cache per descriptor.
    private final Handler[] rangeWorkers=new Handler[3];
    private final int[] assigned=new int[rangeWorkers.length];
    private final FgIndexedWindows indexedWindows=new FgIndexedWindows(
        Math.min(24L*1024*1024,Runtime.getRuntime().maxMemory()/32));
    private final class WorkerSlot {
        private final int index;
        private boolean released;
        WorkerSlot(){
            synchronized(assigned){
                int least=0;
                for(int i=1;i<assigned.length;i++)if(assigned[i]<assigned[least])least=i;
                assigned[least]++;
                index=least;
            }
        }
        Handler handler(){return rangeWorkers[index];}
        void release(){
            synchronized(assigned){
                if(!released){assigned[index]--;released=true;}
            }
        }
    }
    private final ExecutorService listingWorker=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"asterion-saf-list");
        t.setDaemon(true);
        return t;
    });
    private final Object foldersLock=new Object();
    // Keep only recently browsed picker groups; a 300K-file library must not
    // retain every discovered SAF cursor and metadata row on the Java heap.
    private final Map<String,ArrayList<JSONObject>> folderRows=
        new LinkedHashMap<String,ArrayList<JSONObject>>(32,0.75f,true){
            @Override protected boolean removeEldestEntry(Map.Entry<String,ArrayList<JSONObject>> eldest){
                if(size()<=24)return false;
                listed.remove(eldest.getKey());
                folderHasNext.remove(eldest.getKey());
                retryAfter.remove(eldest.getKey());
                return true;
            }
        };
    private final Map<String,JSONObject> knownItems=
        new LinkedHashMap<String,JSONObject>(5120,0.75f,true){
            @Override protected boolean removeEldestEntry(Map.Entry<String,JSONObject> eldest){
                return size()>6000;
            }
        };
    private final Set<String> folderHasNext=new HashSet<>();
    private final Set<String> listingInProgress=new HashSet<>();
    private final Set<String> listed=new HashSet<>();
    private final Map<String,FgSafFolderGroup.Retry> retryAfter=new HashMap<>();
    // Android Files uses non-paged cursors; expose bounded continuation folders
    // instead of silently truncating after one group.
    private static final int SAF_PAGES_PER_GROUP=4;
    // Custom queryArgs understood by AsterionCore, not by the system picker.
    public static final String PAGE_OFFSET="asterion.page.offset";
    public static final String PAGE_LIMIT="asterion.page.limit";
    private static final int INDEX_PAGE_SIZE=100;
    private static final long METADATA_FRESH_MS=15*60*1000L;
    private final ExecutorService pageWorkers=new java.util.concurrent.ThreadPoolExecutor(
        4,4,0L,java.util.concurrent.TimeUnit.MILLISECONDS,
        new java.util.concurrent.ArrayBlockingQueue<>(64),r->{
        Thread thread=new Thread(r,"asterion-metadata-page");
        thread.setDaemon(true);return thread;
    });
    private final Set<String> pageFlights=ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicInteger deferredPages=
        new java.util.concurrent.atomic.AtomicInteger();
    private final Map<String,Long> failedPages=java.util.Collections.synchronizedMap(
        new LinkedHashMap<String,Long>(128,0.75f,true){
            @Override protected boolean removeEldestEntry(Map.Entry<String,Long> eldest){return size()>256;}
        });


    public static Uri uriFor(String path) {
        if (path == null || !path.startsWith("/")) throw new IllegalArgumentException("Invalid cloud path");
        return DocumentsContract.buildDocumentUri(AUTHORITY, "tb:" + path);
    }
    // Private fast opening: the library already received this file's size
    // during listing. Pass it to the provider via a harmless document-ID hint
    // to avoid a redundant synchronous network lookup on openDocument().
    // The signed CDN URL and the ndus credential are NOT encoded in the URI.
    public static Uri uriFor(String path,long size){
        if(path==null||!path.startsWith("/")||size<0)return uriFor(path);
        String encoded=android.util.Base64.encodeToString(
            path.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|
            android.util.Base64.NO_PADDING);
        return DocumentsContract.buildDocumentUri(AUTHORITY,"tb2:"+encoded+"."+size);
    }
    /** Scoped file IDs never reinterpret a same-named path in another account. */
    public static Uri uriForAccount(String scope,String path,long size){
        if(size<0)throw new IllegalArgumentException("Invalid file length");
        return DocumentsContract.buildDocumentUri(AUTHORITY,scopedId(scope,path,size));
    }
    /** A listing already provides fs_id, size and mtime. Carry those exact
     * observations into the ordinary reader/player without hashing or ingest. */
    public static Uri uriForAccountVersion(String scope,String path,long size,String objectId,long modified){
        return uriForAccountVersion(scope,path,size,objectId,modified,null);
    }
    public static Uri uriForAccountVersion(String scope,String path,long size,String objectId,long modified,String checksum){
        if(size<0)throw new IllegalArgumentException("Invalid file length");
        long id;
        try{id=Long.parseLong(objectId);}catch(Exception unknown){id=0;}
        if(id<=0||modified<=0)return uriForAccount(scope,path,size);
        return uriForAccountSelection(scope,new FgCloudRevision.Selection(path,id,size,modified,checksum));
    }
    /** Carry the retained checksum as well as the object revision into a
     * deferred reader. The private document ID never contains a CDN link. */
    public static Uri uriForAccountSelection(String scope,FgCloudRevision.Selection revision){
        String unversioned=scopedId(scope,revision.path,revision.size);
        return DocumentsContract.buildDocumentUri(AUTHORITY,withExtent(unversioned,revision.suffix()));
    }
    private static String withExtent(String documentId,String extent){
        return documentId.substring(0,documentId.lastIndexOf('.')+1)+extent;
    }
    public static FgCloudRevision.Selection revisionForUri(Uri uri)throws IOException{
        if(uri==null||!AUTHORITY.equals(uri.getAuthority()))throw new IOException("Not a TeraBox document");
        String id=DocumentsContract.getDocumentId(uri);
        if(FgIndexedDocument.isExact(id))throw new IOException("Indexed files require an exact descriptor");
        return revisionForDocument(id,path(id));
    }
    /** Read-only relocation of a checksum-qualified scoped original. Never
     * use for deletion, moving, replacing, or other path-scoped operations.
     * Local catalogue lookup is optional; the new selection is freshly
     * verified by the actual open, not authorized by the index itself. */
    public static Uri currentExactReadUri(Context context,Uri selected)throws IOException{
        if(selected==null||!AUTHORITY.equals(selected.getAuthority()))return selected;
        String id=DocumentsContract.getDocumentId(selected);
        if(!id.startsWith("tb3:"))return selected;
        FgCloudRevision.Selection prior=revisionForUri(selected);
        if(prior==null||prior.md5==null)return selected;
        String scope=scopeOf(id);
        if(!FgTeraboxClient.retainedScopeActive(context,scope))throw new IOException("Selected cloud account unavailable");
        FgCloudRevision.Selection current=FgTeraboxSearchIndex.currentExactReadLocation(context,scope,prior);
        return current==prior?selected:uriForAccountSelection(scope,current);
    }
    private static FgCloudRevision.Selection revisionForDocument(String id,String path)throws IOException{
        if(!id.startsWith("tb3:"))return null;
        try{return FgSafPackageSelection.openRevision(path,id.substring(id.lastIndexOf('.')+1));}
        catch(IllegalArgumentException ex){throw new IOException("Invalid cloud revision",ex);}
    }
    public static Uri folderUriForAccount(String scope,String path){
        return DocumentsContract.buildDocumentUri(AUTHORITY,scopedId(scope,path,-1L));
    }
    private static String scopedId(String scope,String path,long size){
        if(scope==null||!scope.matches("[0-9a-f-]{36}")||path==null||!path.startsWith("/")||size< -1)
            throw new IllegalArgumentException("Invalid scoped document");
        String encoded=android.util.Base64.encodeToString(path.getBytes(StandardCharsets.UTF_8),
            android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|android.util.Base64.NO_PADDING);
        return "tb3:"+scope+":"+encoded+"."+size;
    }
    private static String scopeOf(String documentId)throws IOException{
        if(documentId==null)return null;
        if(FgIndexedDocument.isExact(documentId))return FgIndexedDocument.parse(documentId).scope;
        int start=documentId.startsWith("tb3:")?4:documentId.startsWith("tbmore3:")?8:-1;
        if(start<0)return null;
        int split=documentId.indexOf(':',start);
        if(split<0)throw new IOException("Invalid scoped document");
        return documentId.substring(start,split);
    }
    public static final class ScopedFile {
        public final String scope,path;
        public final long size;
        ScopedFile(String scope,String path,long size){this.scope=scope;this.path=path;this.size=size;}
    }
    public static ScopedFile scopedFile(Uri uri)throws IOException{
        if(uri==null||!AUTHORITY.equals(uri.getAuthority()))throw new IOException("Not a TeraBox document");
        String id=DocumentsContract.getDocumentId(uri);
        if(!id.startsWith("tb3:"))throw new IOException("An explicitly scoped file is required");
        String scope=scopeOf(id);
        long size=sizeHint(uri);
        if(scope==null||!scope.matches("[0-9a-f-]{36}")||size<0)throw new IOException("Missing scoped file identity");
        return new ScopedFile(scope,path(id),size);
    }
    public static FgTeraboxClient clientForUri(Context context,Uri uri)throws IOException{
        String id=DocumentsContract.getDocumentId(uri);
        if(FgIndexedDocument.isExact(id))throw new IOException("Indexed files require an exact descriptor");
        String scope=scopeOf(id);
        return scope==null?legacyClient(context,id):FgTeraboxClient.forScope(context,scope);
    }
    private static boolean indexedTree(String folder){
        return folder.equals(FgIndexedDocument.ROOT)||folder.startsWith(FgIndexedDocument.ROOT+"/");
    }
    private static synchronized FgTeraboxClient legacyClient(Context context,String documentId)throws IOException{
        android.content.SharedPreferences prefs=context.getSharedPreferences("nexus_legacy_cloud_grants",Context.MODE_PRIVATE);
        String pinned=prefs.getString("scope",null);
        // Neither the file nor its legacy tree/folder checks can manufacture a KK account binding.
        if(pinned==null&&indexedTree(path(documentId)))throw new IOException("Existing legacy grant required");
        FgTeraboxClient primary=new FgTeraboxClient(context);
        String current=primary.metadataScope();primary.requireScope(current);
        if(pinned==null){if(!prefs.edit().putString("scope",current).commit())throw new IOException("Cannot bind legacy cloud grants");pinned=current;}
        primary.requireScope(pinned);
        return FgTeraboxClient.forScope(context,pinned);
    }
    private FgTeraboxClient clientForDocument(String documentId)throws IOException{
        String scope=scopeOf(documentId);
        return scope==null?legacyClient(getContext(),documentId):FgTeraboxClient.forScope(getContext(),scope);
    }
    private static boolean isContinuation(String documentId){
        return documentId!=null&&(documentId.startsWith("tbmore:")||documentId.startsWith("tbmore3:"));
    }
    private static int firstPage(String documentId)throws IOException{
        if(!isContinuation(documentId))return 1;
        try{
            int start=documentId.startsWith("tbmore3:")?documentId.indexOf(':',8)+1:7;
            int stop=documentId.indexOf(':',start);
            int page=Integer.parseInt(documentId.substring(start,stop));
            if(page<2||page>100000||((page-1)%SAF_PAGES_PER_GROUP)!=0)
                throw new IOException("Invalid continuation page");
            return page;
        }catch(IndexOutOfBoundsException|NumberFormatException error){
            throw new IOException("Invalid continuation identifier",error);
        }
    }
    private static String continuationId(String path,int page,String scope){
        String encoded=android.util.Base64.encodeToString(
            path.getBytes(StandardCharsets.UTF_8),
            android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|
            android.util.Base64.NO_PADDING);
        return scope==null?"tbmore:"+page+":"+encoded:"tbmore3:"+scope+":"+page+":"+encoded;
    }
    private static String path(String docId) throws IOException {
        if(docId==null)throw new IOException("Missing TeraBox document ID");
        if(FgIndexedDocument.isExact(docId))return FgIndexedDocument.parse(docId).path;
        String p;
        if(isContinuation(docId)){
            firstPage(docId);
            int start=docId.startsWith("tbmore3:")?docId.indexOf(':',8)+1:7;
            int split=docId.indexOf(':',start);
            try{
                p=new String(android.util.Base64.decode(docId.substring(split+1),
                    android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP),
                    StandardCharsets.UTF_8);
            }catch(IllegalArgumentException ex){
                throw new IOException("Invalid continuation folder",ex);
            }
        }else if(docId.startsWith("tb2:")||docId.startsWith("tb3:")){
            int start=docId.startsWith("tb3:")?docId.indexOf(':',4)+1:4;
            if(start<4)throw new IOException("Malformed scoped document");
            int split=docId.lastIndexOf('.');
            if(split<=4)throw new IOException("Malformed TeraBox document ID");
            try{
                p=new String(android.util.Base64.decode(docId.substring(start,split),
                    android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP),
                    java.nio.charset.StandardCharsets.UTF_8);
                String extent=docId.substring(split+1);
                if(docId.startsWith("tb2:")&&extent.indexOf('~')>=0)throw new IOException("Unscoped revision");
                long size=FgSafPackageSelection.length(extent,docId.startsWith("tb3:"));
                if(size<0&&!(docId.startsWith("tb3:")&&size==-1))throw new IOException("Invalid cloud size");
            }catch(IllegalArgumentException ex){
                throw new IOException("Malformed cloud document ID",ex);
            }
        }else if(docId.startsWith("tb:/"))p=docId.substring(3);
        else throw new IOException("Invalid cloud document ID");
        if(!p.startsWith("/")||p.contains("/../")||p.endsWith("/..")||
           p.contains("\n")||p.contains("\r"))throw new IOException("Unsafe cloud path");
        return p;
    }
    public static String cloudPath(Uri uri)throws IOException{
        if(uri==null||!AUTHORITY.equals(uri.getAuthority()))
            throw new IOException("Not an Asterion TeraBox document");
        String id=DocumentsContract.getDocumentId(uri);
        if(FgIndexedDocument.isExact(id))throw new IOException("Indexed files require an exact descriptor");
        return path(id);
    }
    public static long sizeHint(Uri uri){
        if(uri==null||!AUTHORITY.equals(uri.getAuthority()))return -1;
        try{return hintedLength(DocumentsContract.getDocumentId(uri));}
        catch(Exception ignored){return -1;}
    }
    private static long hintedLength(String docId){
        if(FgIndexedDocument.isExact(docId)){
            try{return FgIndexedDocument.parse(docId).size;}catch(IOException malformed){return -1;}
        }
        if(docId==null||!(docId.startsWith("tb2:")||docId.startsWith("tb3:")))return -1;
        try{return FgSafPackageSelection.length(docId.substring(docId.lastIndexOf('.')+1),docId.startsWith("tb3:"));}
        catch(Exception ignored){return -1;}
    }
    /** Nexus already prepares complete Library previews in its background
     * journal. The isolated SAF provider must not bypass that journal or
     * reopen cloud bytes merely because Android requested a tile. A local
     * cached preview remains accessible for the same retained owner even
     * when the original transport session requires renewal. */
    private AssetFileDescriptor retainedThumbnail(String documentId,String cloud,CancellationSignal signal)throws Exception{
        String scope=scopeOf(documentId);
        // Preserve previously bound historical grants, but thumbnail lookup
        // cannot establish a new account binding merely from a path.
        if(scope==null)scope=getContext().getSharedPreferences("nexus_legacy_cloud_grants",Context.MODE_PRIVATE)
            .getString("scope",null);
        if(scope==null||!FgTeraboxClient.retainedScopeActive(getContext(),scope))
            throw new IOException("Retained preview owner unavailable");
        if(signal!=null)signal.throwIfCanceled();
        FgCloudRevision.Selection selected=revisionForDocument(documentId,cloud);
        long size=selected==null?hintedLength(documentId):selected.size,modified=selected==null?0L:selected.modified;
        String id=selected==null?"":Long.toString(selected.objectId),md5=selected==null?null:selected.md5;
        if(selected==null){
            FgTeraboxSearchIndex.PreviewMetadata indexed=FgTeraboxSearchIndex.cachedPreviewMetadata(getContext(),scope,cloud,size);
            if(indexed==null)throw new IOException("Indexed preview revision unavailable");
            size=indexed.size;modified=indexed.modified;id=indexed.objectId;md5=indexed.checksum;
        }
        if(md5==null&&!FgTextPagePreview.supported(cloud)){
            FgTeraboxSearchIndex.PreviewMetadata current=FgTeraboxSearchIndex.cachedPreviewMetadata(getContext(),scope,cloud,size);
            if(current!=null&&current.modified==modified&&current.objectId.equals(id)&&current.size==size)md5=current.checksum;
        }
        if(FgTextPagePreview.supported(cloud)){
            FgTeraboxSearchIndex.PreviewMetadata current=FgTeraboxSearchIndex.cachedPreviewMetadata(getContext(),scope,cloud,size);
            boolean matching=current!=null&&current.modified==modified&&current.objectId.equals(id);
            md5=FgTextPagePreview.retainedChecksum(md5,current==null?null:current.checksum,matching);
            if(md5==null)throw new IOException("Document preview revision unavailable");
        }
        if(size<0||modified<=0||id.isEmpty()||"0".equals(id))throw new IOException("Exact preview revision unavailable");
        String kind=renderedModelThumbnail(cloud)?"filament-rest-preview-v1":geometryThumbnail(cloud)?"native-mesh-geometry-v1":FgEmbeddedPackagePreview.supported(cloud)?FgEmbeddedPackagePreview.CACHE_KIND:FgTextPagePreview.supported(cloud)?FgTextPagePreview.KIND:
            FgRounderSources.classify(cloud).equals("audio")?"audio-cover":
            FgRounderSources.classify(cloud).equals("video")?"visible":
            FgRounderSources.classify(cloud).matches("book|comic|pdf")?"book-cover":"original-still";
        String prepared=FgDerivedPreviewCache.cloudPreparedIdentity(scope,cloud,id,size,modified,kind,md5);
        String legacy=FgDerivedPreviewCache.cloudIdentity(scope,cloud,id,size,modified,kind);
        String linked=renderedModelThumbnail(cloud)?FgModelPreviewDependencies.cached(getContext(),scope,cloud,id,size,modified,md5):null;
        InputStream source=linked==null?null:FgDerivedPreviewCache.openCached(getContext(),linked);
        if(source==null)source=FgDerivedPreviewCache.openCached(getContext(),prepared);
        if(source==null&&md5==null&&!FgTextPagePreview.supported(cloud)&&!legacy.equals(prepared))source=FgDerivedPreviewCache.openCached(getContext(),legacy);
        if(source==null&&FgTextPagePreview.supported(cloud))source=FgDerivedPreviewCache.openCached(getContext(),FgDerivedPreviewCache.cloudPreparedIdentity(scope,cloud,id,size,modified,FgTextPagePreview.KIND,md5));
        if(source==null&&kind.equals("audio-cover")&&md5!=null)source=FgDerivedPreviewCache.openCached(getContext(),
            FgDerivedPreviewCache.cloudPreparedIdentity(scope,cloud,id,size,modified,FgAudioSignalPreview.KIND,md5));
        if(source==null&&md5!=null&&cloud.toLowerCase(java.util.Locale.ROOT).endsWith(".glb"))
            source=FgDerivedPreviewCache.openCached(getContext(),FgDerivedPreviewCache.cloudPreparedIdentity(
                scope,cloud,id,size,modified,"static-glb-geometry-v1",md5));
        if(source==null&&md5!=null&&cloud.toLowerCase(java.util.Locale.ROOT).endsWith(".obj"))
            source=FgDerivedPreviewCache.openCached(getContext(),FgDerivedPreviewCache.cloudPreparedIdentity(
                scope,cloud,id,size,modified,"native-mesh-geometry-v1",md5));
        if(source==null)throw new IOException("Persistent preview not prepared yet");
        try(InputStream retained=source){
            if(!(retained instanceof FileInputStream))throw new IOException("Preview is not file backed");
            ParcelFileDescriptor fd=ParcelFileDescriptor.dup(((FileInputStream)retained).getFD());
            try{
                if(signal!=null)signal.throwIfCanceled();
                if(linked!=null&&!linked.equals(FgModelPreviewDependencies.cached(getContext(),scope,cloud,id,size,modified,md5)))throw new IOException("Linked preview dependency changed");
                if(!FgTeraboxClient.retainedScopeActive(getContext(),scope))throw new IOException("Retained preview owner changed");
                return new AssetFileDescriptor(fd,0,AssetFileDescriptor.UNKNOWN_LENGTH);
            }catch(Exception changed){fd.close();throw changed;}
        }
    }

    private static boolean renderedModelThumbnail(String name){
        String lower=name.toLowerCase(java.util.Locale.ROOT);
        return lower.matches(".*\\.(glb|gltf|pmx|pmd|obj)(\\.zip)?$");
    }
    private static boolean geometryThumbnail(String name){
        String lower=name.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".obj")||lower.endsWith(".stl");
    }
    private boolean supportsThumbnail(String name){
        if(FgTeraboxClient.image(name))return true;
        if(!getContext().getPackageName().startsWith("com.asterion.nexus"))return false;
        String lower=name.toLowerCase(java.util.Locale.ROOT);
        return renderedModelThumbnail(name)||geometryThumbnail(name)||FgEmbeddedPackagePreview.supported(name)||FgTextPagePreview.supported(name)||FgRounderSources.classify(name).matches("audio|video|pdf")||
            lower.endsWith(".epub")||lower.endsWith(".cbz")||lower.endsWith(".cbr");
    }

    /** Standard Android SAF thumbnail API. AsterionCore can request a
     * small cached preview without streaming an entire remote original.
     * This returns a duplicate FD of Rounder's persistent thumbnail cache.
     */
    @Override public AssetFileDescriptor openDocumentThumbnail(
            String documentId,android.graphics.Point sizeHint,CancellationSignal signal)
            throws java.io.FileNotFoundException {
        try{
            if(FgIndexedDocument.isExact(documentId))throw new IOException("Indexed originals have no path-only preview");
            if(isContinuation(documentId))
                throw new IOException("Pagination folders have no preview");
            String cloud=path(documentId);
            if(!supportsThumbnail(cloud))
                throw new IOException("No supported cloud thumbnail format");
            if(getContext().getPackageName().startsWith("com.asterion.nexus"))
                return retainedThumbnail(documentId,cloud,signal);
            FgTeraboxClient selected=clientForDocument(documentId);
            String selectedScope=selected.metadataScope();
            selected.requireScope(selectedScope);
            if(signal!=null)signal.throwIfCanceled();
            long length=hintedLength(documentId);
            JSONObject known;
            synchronized(foldersLock){known=knownItems.get(selected.metadataScope()+"|"+cloud);}
            long modified=known==null?0L:known.optLong("server_mtime",0L);
            String objectId=known==null?"":known.optString("fs_id");
            if("0".equals(objectId))objectId="";
            FgCloudRevision.Selection revision=revisionForDocument(documentId,cloud);
            if(revision!=null){modified=revision.modified;objectId=Long.toString(revision.objectId);}
            FgTeraboxSearchIndex.PreviewMetadata indexed=(revision==null&&(modified<=0||objectId.isEmpty()))?
                FgTeraboxSearchIndex.cachedPreviewMetadata(getContext(),selected,cloud,length):null;
            if(indexed!=null&&(modified<=0||modified==indexed.modified)){
                if(modified<=0)modified=indexed.modified;
                if(objectId.isEmpty())objectId=indexed.objectId;
                if(length<0)length=indexed.size;
            }
            // Offscreen 720px warmup keeps its cheap server-only policy. A
            // visible HD request shares Nexus/Rounder's bounded source preview.
            boolean detailed=sizeHint!=null&&Math.max(sizeHint.x,sizeHint.y)>=1080;
            try(java.io.InputStream source=new FgRounderOriginalPreviews(getContext(),selected)
                    .openPreview(cloud,length,modified,objectId,indexed==null?null:indexed.parent,indexed==null?-1:indexed.page,detailed)){
                if(!(source instanceof java.io.FileInputStream))
                    throw new IOException("Thumbnail was not file backed");
                ParcelFileDescriptor fd=ParcelFileDescriptor.dup(
                    ((java.io.FileInputStream)source).getFD());
                try{
                    if(signal!=null)signal.throwIfCanceled();
                    selected.requireScope(selectedScope);
                    return new AssetFileDescriptor(fd,0,AssetFileDescriptor.UNKNOWN_LENGTH);
                }catch(Exception stale){fd.close();throw stale;}
            }
        }catch(Exception error){throw unavailable(error);}
    }
    @Override public boolean onCreate() {
        client = new FgTeraboxClient(getContext());
        for(int i=0;i<rangeWorkers.length;i++){
            HandlerThread worker=new HandlerThread("asterion-terabox-range-"+i);
            worker.start();
            rangeWorkers[i]=new Handler(worker.getLooper());
        }
        return true;
    }
    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor result = new MatrixCursor(projection == null ? ROOT_COLUMNS : projection);
        for(FgTeraboxClient.Account account:FgTeraboxClient.accounts(getContext())){
            MatrixCursor.RowBuilder row=result.newRow();
            add(row,result,DocumentsContract.Root.COLUMN_ROOT_ID,ROOT+":"+account.scope);
            add(row,result,DocumentsContract.Root.COLUMN_DOCUMENT_ID,scopedId(account.scope,"/",-1));
            add(row,result,DocumentsContract.Root.COLUMN_TITLE,"TeraBox · "+account.label);
            add(row,result,DocumentsContract.Root.COLUMN_SUMMARY,"Cloud files");
            add(row,result,DocumentsContract.Root.COLUMN_FLAGS,DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD);
            add(row,result,DocumentsContract.Root.COLUMN_ICON,android.R.drawable.ic_menu_gallery);
        }
        return result;
    }
    private static void add(MatrixCursor.RowBuilder row, MatrixCursor cursor, String column, Object value) {
        if (cursor.getColumnIndex(column) >= 0) row.add(column, value);
    }
    private void addDocument(MatrixCursor rows,JSONObject item,String cloudPath){addDocument(rows,item,cloudPath,null);}
    private void addDocument(MatrixCursor rows, JSONObject item, String cloudPath,String scope) {
        MatrixCursor.RowBuilder row = rows.newRow();
        boolean dir = item.optInt("isdir", 0) != 0 || "/".equals(cloudPath);
        String name = item.optString("server_filename", "");
        if (name.isEmpty()) name = "/".equals(cloudPath) ? "TeraBox" : cloudPath.substring(cloudPath.lastIndexOf('/') + 1);
        long fileSize=FgCloudRevision.number(item,"size",-1L);
        String docId="tb:"+cloudPath;
        if(!dir&&fileSize>=0L){
            String encoded=android.util.Base64.encodeToString(
                cloudPath.getBytes(StandardCharsets.UTF_8),
                android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|
                android.util.Base64.NO_PADDING);
            docId="tb2:"+encoded+"."+fileSize;
        }
        if(scope!=null){
            docId=scopedId(scope,cloudPath,dir?-1:Math.max(0,fileSize));
            if(!dir)docId=withExtent(docId,FgSafPackageSelection.listedExtent(cloudPath,name,fileSize,item));
        }
        add(row, rows, DocumentsContract.Document.COLUMN_DOCUMENT_ID, docId);
        add(row, rows, DocumentsContract.Document.COLUMN_DISPLAY_NAME, name);
        add(row, rows, DocumentsContract.Document.COLUMN_MIME_TYPE,
            dir ? DocumentsContract.Document.MIME_TYPE_DIR : FgTeraboxClient.mime(name));
        if (!dir) add(row, rows, DocumentsContract.Document.COLUMN_SIZE, fileSize);
        if(!dir&&rows.getColumnIndex("md5")>=0&&cloudPath.startsWith(FgIndexedDocument.ROOT+"/")){
            String digest=item.optString("md5","").toLowerCase(Locale.ROOT);
            if(digest.matches("[0-9a-f]{32}"))add(row,rows,"md5",digest);
        }
        add(row, rows, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            item.optLong("server_mtime", 0) * 1000L);
        add(row, rows, DocumentsContract.Document.COLUMN_FLAGS,
            !dir&&supportsThumbnail(name)?
                DocumentsContract.Document.FLAG_SUPPORTS_THUMBNAIL:0);
    }
    private void addContinuation(MatrixCursor rows,String folder,int page,String scope){
        MatrixCursor.RowBuilder row=rows.newRow();
        add(row,rows,DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            continuationId(folder,page,scope));
        add(row,rows,DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            "More files · "+((page-1)*FgTeraboxClient.pageSize()+1)+" onward");
        add(row,rows,DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.MIME_TYPE_DIR);
        add(row,rows,DocumentsContract.Document.COLUMN_FLAGS,0);
    }
    @Override public Cursor queryDocument(String documentId, String[] projection)
            throws java.io.FileNotFoundException {
        MatrixCursor rows = new MatrixCursor(projection == null ? DOC_COLUMNS : projection);
        try {
            clientForDocument(documentId);
            String p = path(documentId);
            if(isContinuation(documentId)){
                clientForDocument(documentId);
                addContinuation(rows,p,firstPage(documentId),scopeOf(documentId));
                return rows;
            }
            if(scopeOf(documentId)!=null||FgIndexedDocument.isExact(documentId)){
                clientForDocument(documentId);
                MatrixCursor.RowBuilder row=rows.newRow();
                add(row,rows,DocumentsContract.Document.COLUMN_DOCUMENT_ID,documentId);
                boolean dir=hintedLength(documentId)<0;
                add(row,rows,DocumentsContract.Document.COLUMN_DISPLAY_NAME,"/".equals(p)?"TeraBox":p.substring(p.lastIndexOf('/')+1));
                add(row,rows,DocumentsContract.Document.COLUMN_MIME_TYPE,dir?DocumentsContract.Document.MIME_TYPE_DIR:FgTeraboxClient.mime(p));
                if(!dir)add(row,rows,DocumentsContract.Document.COLUMN_SIZE,hintedLength(documentId));
                add(row,rows,DocumentsContract.Document.COLUMN_FLAGS,!dir&&!FgIndexedDocument.isExact(documentId)&&supportsThumbnail(p)?DocumentsContract.Document.FLAG_SUPPORTS_THUMBNAIL:0);
                return rows;
            }
            if ("/".equals(p)) {
                addDocument(rows,new JSONObject().put("isdir",1)
                    .put("server_filename","TeraBox"),"/");
            } else {
                JSONObject item;
                synchronized(foldersLock) { item=knownItems.get(client.metadataScope()+"|"+p); }
                if(item==null){
                    // Never synchronously perform a network lookup from the
                    // system picker or startup Binder transaction.
                    item=new JSONObject().put("server_filename",
                        p.substring(p.lastIndexOf('/')+1)).put("path",p);
                }
                if(hintedLength(documentId)>=0){
                    // Preserve the original stored metadata fields, only patch
                    // the length hint for this intra-app document URI.
                    item=new JSONObject(item.toString());
                    item.put("size",hintedLength(documentId));
                }
                addDocument(rows,item,p);
            }
            return rows;
        }catch(Exception ex){throw unavailable(ex);}
    }
    /**
     * AsterionCore streams directory metadata 100 at a time through the
     * Android SAF permission it already owns. No image pixels are fetched.
     * Standard Android picker queries continue to use the legacy method.
     */
    @Override public Cursor queryChildDocuments(String documentId,String[] projection,Bundle args)
            throws java.io.FileNotFoundException {
        if(args==null||!args.containsKey(PAGE_OFFSET))
            return queryChildDocuments(documentId,projection,(String)null);
        MatrixCursor rows=new MatrixCursor(projection==null?DOC_COLUMNS:projection);
        try{
            if(FgIndexedDocument.isExact(documentId))throw new IOException("Indexed file is not a folder");
            final String folder=path(documentId);
            final boolean exactPage=args.getBoolean("asterion.page.require_fresh",false)&&indexedTree(folder);
            if(exactPage&&!documentId.equals(scopeOf(documentId)==null?"tb:"+folder:scopedId(scopeOf(documentId),folder,-1)))
                throw new IOException("Invalid indexed folder");
            final FgTeraboxClient selected=clientForDocument(documentId);
            final String scope=selected.metadataScope();
            selected.requireScope(scope);
            // Old page snapshots omitted digests and can wrap an older browsing cache.
            final String prefix=exactPage?"kk-v1-":"";
            final int offset=args.getInt(PAGE_OFFSET,-1);
            final int limit=args.getInt(PAGE_LIMIT,INDEX_PAGE_SIZE);
            // 400 rows fit comfortably in an Android Binder cursor, so
            // AsterionCore can consume four metadata pages per IPC query.
            if(offset<0||offset%INDEX_PAGE_SIZE!=0||
               (limit!=INDEX_PAGE_SIZE&&limit!=4*INDEX_PAGE_SIZE)||
               offset/INDEX_PAGE_SIZE>=100000)
                throw new IOException("Invalid paged directory query");
            final int firstPage=offset/INDEX_PAGE_SIZE+1;
            boolean ready=true;
            boolean terminal=false;
            for(int i=0;i<limit/INDEX_PAGE_SIZE;i++){
                int page=firstPage+i;
                String key=prefix+pageKey(scope,folder,page);
                File cache=pageFile(key);
                long stamp=cache.lastModified();
                JSONArray cached=readMetadataPage(cache);
                boolean stale=exactPage?!FgIndexedDocument.fresh(stamp,System.currentTimeMillis(),METADATA_FRESH_MS):
                    cache.isFile()&&System.currentTimeMillis()-cache.lastModified()>METADATA_FRESH_MS;
                if(cached==null||stale)queuePage(selected,scope,documentId,folder,page,key,cache,exactPage);
                if(cached==null||(stale&&exactPage)){ready=false;continue;}
                if(exactPage&&cached.length()>INDEX_PAGE_SIZE)throw new IOException("Invalid indexed page");
                for(int j=0;j<cached.length();j++){
                    JSONObject item=cached.optJSONObject(j);
                    if(exactPage&&(item==null||!indexChild(folder,item.optString("path",""))))
                        throw new IOException("Invalid cached child path");
                    if(item==null)continue;
                    String cloudPath=item.optString("path","");
                    if(cloudPath.startsWith("/"))addDocument(rows,item,cloudPath,scopeOf(documentId));
                }
                if(cached.length()<INDEX_PAGE_SIZE){terminal=true;break;}
            }
            if(!terminal && (!exactPage||ready) && firstPage+limit/INDEX_PAGE_SIZE<99998){
                for(int lookahead=0;lookahead<2;lookahead++){
                    int next=firstPage+limit/INDEX_PAGE_SIZE+lookahead;
                    String key=prefix+pageKey(scope,folder,next),name=key;
                    File file=pageFile(name);
                    if(!file.isFile()||
                       System.currentTimeMillis()-file.lastModified()>METADATA_FRESH_MS)
                        queuePage(selected,scope,documentId,folder,next,key,file,exactPage);
                }
            }
            Bundle result=new Bundle();
            if(exactPage){
                selected.requireScope(scope);
                result.putBoolean("asterion.page.fresh",ready);
                if(!ready)rows=new MatrixCursor(projection==null?DOC_COLUMNS:projection);
            }
            result.putBoolean(DocumentsContract.EXTRA_LOADING,!ready);
            result.putBoolean("asterion.page.ready",ready);
            result.putInt("asterion.page.number",firstPage);
            result.putInt("asterion.page.size",limit);
            rows.setExtras(result);
            rows.setNotificationUri(getContext().getContentResolver(),
                DocumentsContract.buildChildDocumentsUri(AUTHORITY,documentId));
            return rows;
        }catch(Exception e){throw unavailable(e);}
    }
    private static boolean indexChild(String folder,String child){
        String prefix=folder.equals("/")?"/":folder+"/";
        if(!child.startsWith(prefix))return false;
        String name=child.substring(prefix.length());
        return !name.isEmpty()&&!name.equals(".")&&!name.equals("..")&&name.indexOf('/')<0&&
            name.indexOf('\\')<0&&name.indexOf(0)<0&&name.indexOf('\r')<0&&name.indexOf('\n')<0;
    }
    private String pageKey(String scope,String folder,int page)throws Exception{
        if(scope==null||scope.isEmpty())throw new IOException("No TeraBox session scope");
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(
            (scope+"|"+folder+"|"+page).getBytes(StandardCharsets.UTF_8));
        StringBuilder b=new StringBuilder();
        for(byte n:digest)b.append(String.format(Locale.ROOT,"%02x",n&255));
        return b.toString();
    }
    private File pageFile(String key)throws IOException{
        File dir=new File(getContext().getFilesDir(),"terabox-metadata-v1");
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Cannot create private metadata index");
        return new File(dir,key+".json");
    }
    private JSONArray readMetadataPage(File cache){
        if(!cache.isFile()||cache.length()>256*1024)return null;
        try{
            byte[] bytes=new byte[(int)cache.length()];
            try(java.io.FileInputStream input=new java.io.FileInputStream(cache)){
                int pos=0;
                while(pos<bytes.length){
                    int got=input.read(bytes,pos,bytes.length-pos);
                    if(got<0)throw new IOException("Incomplete metadata page");
                    pos+=got;
                }
            }
            return new JSONArray(new String(bytes,StandardCharsets.UTF_8));
        }catch(Exception e){
            cache.delete();
            return null;
        }
    }
    private void queuePage(FgTeraboxClient selected,String scope,String documentId,String folder,int page,String key,File file,boolean exactPage)throws IOException{
        long now=android.os.SystemClock.elapsedRealtime();
        if(now<failedPages.getOrDefault(key,0L)||!pageFlights.add(key))return;
        try{pageWorkers.execute(()->{
            try{
                // Never restamp a stale browsing snapshot as a fresh KK index page.
                selected.requireScope(scope);
                JSONArray cloud=exactPage?selected.listPage(folder,page):selected.listPageCached(folder,page);
                selected.requireScope(scope);
                if(exactPage&&cloud.length()>INDEX_PAGE_SIZE)throw new IOException("Invalid indexed page");
                JSONArray minimal=new JSONArray();
                for(int i=0;i<cloud.length();i++){
                    JSONObject item=cloud.optJSONObject(i);
                    if(exactPage&&(item==null||!indexChild(folder,item.optString("path",""))))
                        throw new IOException("Invalid indexed child path");
                    if(item==null)continue;
                    String full=item.optString("path","");
                    if(!full.startsWith("/"))continue;
                    JSONObject kept=new JSONObject();
                    kept.put("path",full);
                    kept.put("server_filename",item.optString("server_filename",""));
                    kept.put("isdir",item.optInt("isdir",0));
                    kept.put("size",item.optLong("size",-1L));
                    kept.put("server_mtime",item.optLong("server_mtime",0L));
                    if(exactPage)kept.put("md5",item.optString("md5",""));
                    minimal.put(kept);
                }
                // Write metadata only (no thumbnails/original bytes), atomically.
                byte[] bytes=minimal.toString().getBytes(StandardCharsets.UTF_8);
                if(bytes.length>256*1024)throw new IOException("Metadata page exceeded size limit");
                File temp=File.createTempFile(key,".part",file.getParentFile());
                try{
                    try(FileOutputStream stream=new FileOutputStream(temp)){
                        stream.write(bytes);stream.getFD().sync();
                    }
                    selected.requireScope(scope);
                    android.system.Os.rename(temp.getAbsolutePath(),file.getAbsolutePath());
                }finally{if(temp.exists())temp.delete();}
                failedPages.remove(key);
            }catch(Exception ex){
                failedPages.put(key,android.os.SystemClock.elapsedRealtime()+5000L);
                android.util.Log.w("FG_TERA_PROVIDER",
                    "Metadata page temporarily unavailable "+ex.getClass().getSimpleName());
            }finally{
                pageFlights.remove(key);
                try{getContext().getContentResolver().notifyChange(
                    DocumentsContract.buildChildDocumentsUri(AUTHORITY,documentId),null);
                }catch(Exception ignored){}
            }
        });}catch(java.util.concurrent.RejectedExecutionException saturated){
            // Other page completions concern different folders. Notify this
            // cursor as capacity frees, rather than wedging it in "loading".
            pageFlights.remove(key);
            if(deferredPages.incrementAndGet()>32){
                deferredPages.decrementAndGet();
                throw new IOException("TeraBox is busy; retry the folder after current reads");
            }
            long again=now+1500L;
            failedPages.put(key,again);
            if(!rangeWorkers[0].postDelayed(()->{
                deferredPages.decrementAndGet();
                if(!failedPages.remove(key,again))return;
                try{
                    selected.requireScope(scope);
                    getContext().getContentResolver().notifyChange(
                        DocumentsContract.buildChildDocumentsUri(AUTHORITY,documentId),null);
                }catch(Exception ignored){}
            },1500L)){
                deferredPages.decrementAndGet();
                failedPages.remove(key,again);
                throw new IOException("TeraBox metadata unavailable; reopen the folder");
            }
            return;
        }
        // Fetch the next two pages concurrently, but only on the foreground
        // consumer's request; avoid 100K unbounded queued tasks.
        if(page==1||page%4==0) android.util.Log.d("FG_TERA_PROVIDER","Paged metadata fetch active");
    }
    @Override public Cursor queryChildDocuments(String parentDocumentId,String[] projection,String sortOrder)
            throws java.io.FileNotFoundException {
        MatrixCursor rows=new MatrixCursor(projection==null?DOC_COLUMNS:projection);
        try{
            if(FgIndexedDocument.isExact(parentDocumentId))throw new IOException("Indexed file is not a folder");
            FgTeraboxClient selected=clientForDocument(parentDocumentId);
            String scope=selected.metadataScope();selected.requireScope(scope);
            String folder=path(parentDocumentId);
            int page=firstPage(parentDocumentId);
            String group=scope+"|"+folder+"#"+page;
            ArrayList<JSONObject> snapshot;
            boolean loading;
            boolean failed;
            boolean hasNext;
            synchronized(foldersLock){
                ArrayList<JSONObject> existing=folderRows.computeIfAbsent(group,k->new ArrayList<>());
                snapshot=new ArrayList<>(existing);
                boolean incomplete=!listed.contains(group);
                hasNext=folderHasNext.contains(group);
                FgSafFolderGroup.Retry retry=retryAfter.get(group);
                if(incomplete&&(retry==null||android.os.SystemClock.elapsedRealtime()>=retry.notBefore)&&
                    listingInProgress.add(group))
                    listingWorker.execute(()->fetchChildren(selected,scope,folder,page,parentDocumentId,group));
                loading=incomplete&&(listingInProgress.contains(group)||retry==null||retry.automatic);
                failed=incomplete&&!loading&&retry!=null;
            }
            for(JSONObject item:snapshot){
                String p=item.optString("path","");
                if(p.startsWith("/"))addDocument(rows,item,p,scopeOf(parentDocumentId));
            }
            // SAF cursors cannot contain 300K rows. The next group appears
            // as a real, navigable folder once the current group completes.
            if(hasNext)addContinuation(rows,folder,page+SAF_PAGES_PER_GROUP,scopeOf(parentDocumentId));
            Bundle extras=new Bundle();
            extras.putBoolean(DocumentsContract.EXTRA_LOADING,loading);
            if(failed)extras.putString(DocumentsContract.EXTRA_ERROR,"TeraBox folder incomplete. Reopen this folder to retry.");
            rows.setExtras(extras);
            rows.setNotificationUri(getContext().getContentResolver(),
                DocumentsContract.buildChildDocumentsUri(AUTHORITY,parentDocumentId));
            return rows;
        }catch(Exception ex){throw unavailable(ex);}
    }
    private void notifyPicker(Uri uri){
        try{getContext().getContentResolver().notifyChange(uri,null);}
        catch(RuntimeException ignored){}
    }

    // Only the same active account may notify a delayed picker observer.
    // The observer re-queries its existing URI and grant; the timer never
    // fetches provider data or enrolls a new account by itself.
    private void pickerRetryWake(String group,String scope,Uri uri,FgSafFolderGroup.Retry retry){
        if(retry==null||!retry.automatic)return;
        long delay=Math.max(0L,retry.notBefore-android.os.SystemClock.elapsedRealtime());
        if(!rangeWorkers[0].postDelayed(()->{
            synchronized(foldersLock){if(retryAfter.get(group)!=retry)return;}
            if(FgTeraboxClient.scopeActive(getContext(),scope))notifyPicker(uri);
        },delay)){
            synchronized(foldersLock){
                if(retryAfter.get(group)==retry)retryAfter.put(group,
                    new FgSafFolderGroup.Retry(retry.notBefore,retry.attempts,false));
            }
        }
    }

    /** Only replace with a coherent window from this one attempt. */
    private boolean publishPickerGroup(String group,String scope,FgSafFolderGroup attempt,boolean complete){
        ArrayList<JSONObject> existing=folderRows.get(group);
        if(existing==null)return false; // Evicted while loading.
        ArrayList<JSONObject> rows=attempt.visible(existing.size(),complete);
        if(rows==null)return false;
        folderRows.put(group,rows);
        for(JSONObject row:rows)knownItems.put(scope+"|"+row.optString("path"),row);
        return true;
    }

    private void fetchChildren(FgTeraboxClient selected,String scope,String folder,int firstPage,String documentId,String group){
        final Uri uri=DocumentsContract.buildChildDocumentsUri(AUTHORITY,documentId);
        final FgSafFolderGroup attempt=new FgSafFolderGroup(folder,FgTeraboxClient.pageSize());
        boolean continuation=false;
        FgSafFolderGroup.Retry retry=null;
        try{
            for(int page=firstPage;page<firstPage+SAF_PAGES_PER_GROUP;page++){
                selected.requireScope(scope);
                JSONArray batch=selected.listPageCached(folder,page);
                attempt.append(batch);
                selected.requireScope(scope);
                boolean published;
                synchronized(foldersLock){published=publishPickerGroup(group,scope,attempt,false);}
                if(published)notifyPicker(uri);
                if(batch.length()<FgTeraboxClient.pageSize())break;
                if(page==firstPage+SAF_PAGES_PER_GROUP-1)continuation=true;
            }
            selected.requireScope(scope);
            synchronized(foldersLock){
                if(publishPickerGroup(group,scope,attempt,true)){
                    listed.add(group);
                    if(continuation)folderHasNext.add(group);
                    else folderHasNext.remove(group);
                    retryAfter.remove(group);
                }
            }
        }catch(Exception ex){
            synchronized(foldersLock){
                if(folderRows.containsKey(group)){
                    retry=FgSafFolderGroup.after(ex,retryAfter.get(group),
                        android.os.SystemClock.elapsedRealtime(),System.currentTimeMillis());
                    retryAfter.put(group,retry);
                }
            }
            android.util.Log.w("FG_TERA_PROVIDER","Cloud listing deferred: "+ex.getClass().getSimpleName());
        }finally{
            synchronized(foldersLock){listingInProgress.remove(group);}
            pickerRetryWake(group,scope,uri,retry);
            notifyPicker(uri);
        }
    }
    static boolean sameDocumentAccount(String parentDocumentId,String documentId)throws IOException{
        return java.util.Objects.equals(scopeOf(parentDocumentId),scopeOf(documentId));
    }
    @Override public boolean isChildDocument(String parentDocumentId, String documentId) {
        try {
            if(FgIndexedDocument.isExact(parentDocumentId))return false;
            if(FgIndexedDocument.isExact(documentId)){
                if(!FgIndexedDocument.parse(documentId).matchesTree(parentDocumentId))return false;
                clientForDocument(documentId);
                return true; // Android still enforces the caller's existing tree grant.
            }
            if(!sameDocumentAccount(parentDocumentId,documentId))return false;
            String parent = path(parentDocumentId), child = path(documentId);
            boolean descendant=isContinuation(documentId)?
                parent.equals(child)&&firstPage(documentId)>firstPage(parentDocumentId):
                child.startsWith(parent.equals("/") ? "/" : parent + "/") && !child.equals(parent);
            if(!descendant)return false;
            clientForDocument(documentId);clientForDocument(parentDocumentId);
            return true;
        } catch (IOException ignored) { return false; }
    }
    @Override public String getDocumentType(String documentId) throws java.io.FileNotFoundException {
        try{
            String p=path(documentId);
            if(scopeOf(documentId)!=null||FgIndexedDocument.isExact(documentId)){clientForDocument(documentId);return hintedLength(documentId)<0?DocumentsContract.Document.MIME_TYPE_DIR:FgTeraboxClient.mime(p);}
            if("/".equals(p)||isContinuation(documentId))
                return DocumentsContract.Document.MIME_TYPE_DIR;
            JSONObject item;
            synchronized(foldersLock){item=knownItems.get(client.metadataScope()+"|"+p);}
            if(item!=null && item.optInt("isdir",0)!=0)
                return DocumentsContract.Document.MIME_TYPE_DIR;
            return FgTeraboxClient.mime(p);
        }catch(Exception ex){throw unavailable(ex);}
    }
    @Override public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws java.io.FileNotFoundException {
        if (!"r".equals(mode)) throw new java.io.FileNotFoundException("Cloud provider is read-only");
        try {
            if(isContinuation(documentId))throw new IOException("Cannot open a pagination folder as a file");
            final String priorPath=path(documentId);
            // Fail closed on a newly selected package without an observed
            // revision, before obtaining any byte route or provider client.
            final FgCloudRevision.Selection requestedRevision=revisionForDocument(documentId,priorPath);
            final FgTeraboxClient selected=clientForDocument(documentId);
            final String openedScope=scopeOf(documentId)!=null?scopeOf(documentId):selected.metadataScope();
            selected.requireScope(openedScope);
            final FgCloudRevision.Selection revision=FgTeraboxSearchIndex.currentExactReadLocation(getContext(),openedScope,requestedRevision);
            final String cloudPath=revision==null?priorPath:revision.path;
            if(revision!=requestedRevision){
                if(signal!=null)signal.throwIfCanceled();
                revision.requireDetails(selected.selectedFileMetadata(cloudPath));
                selected.requireScope(openedScope);
            }
            long size=hintedLength(documentId);
            if(scopeOf(documentId)!=null&&size<0)throw new IOException("Cannot open a cloud folder");
            if(size<0){
                JSONObject details=selected.fileDetails(cloudPath);
                if(details.optInt("isdir",0)!=0)throw new IOException("Cannot open a cloud folder");
                size=details.optLong("size",-1);
            }
            if(size<0)throw new IOException("TeraBox did not supply a valid file length");
            final long fileSize=size;
            final FgActiveOriginalUse.Lease activeUse=FgActiveOriginalUse.read(getContext(),openedScope,cloudPath,revision==null?0L:revision.objectId);
            boolean handedOff=false;
            try{
            if(revision!=null&&FgSafPackageSelection.packageName(cloudPath)){
                // The client is shared per account: do not inherit an older
                // cached link on a fresh package open at the same path.
                selected.preparePackageDocument(revision,signal);
                selected.requireScope(openedScope);
            }
            final FgTeraboxClient.IndexedRange indexed=FgIndexedDocument.isExact(documentId)?
                selected.new IndexedRange(FgIndexedDocument.parse(documentId),openedScope,indexedWindows,signal):null;
            final int stride=cloudPath.toLowerCase(Locale.ROOT).matches(".*\\.(zip|cbz|epub)$")?
                2*1024*1024:512*1024;
            StorageManager storage = (StorageManager)getContext().getSystemService(Context.STORAGE_SERVICE);
            final WorkerSlot slot=new WorkerSlot();
            boolean opened=false;
            try{
                ParcelFileDescriptor descriptor=storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,
                    new ProxyFileDescriptorCallback() {
                        private long blockOffset = -1;
                        private byte[] block;
                        private FgTeraboxClient reader=selected;
                        private FgTeraboxClient.IndexedRange range=indexed;
                        @Override public long onGetSize() { return fileSize; }
                        private boolean refreshReader()throws Exception{
                            try{reader.requireScope(openedScope);return false;}
                            catch(IOException stale){
                                // A superseded lease may be replaced only for
                                // the exact selected object, never a path/
                                // extent-only document. Same account identity
                                // remains the authoritative retained scope.
                                if(range==null&&(revision==null||revision.md5==null))throw stale;
                                if(signal!=null)signal.throwIfCanceled();
                                FgTeraboxClient renewed=FgTeraboxClient.forScope(getContext(),openedScope);
                                if(renewed==reader)throw stale;
                                renewed.requireScope(openedScope);
                                if(revision!=null)revision.requireDetails(renewed.selectedFileMetadata(cloudPath));
                                if(range!=null){
                                    FgTeraboxClient.IndexedRange next=range.renewExact(renewed);
                                    range.close();range=next;
                                }
                                reader=renewed;block=null;blockOffset=-1;
                                return true;
                            }
                        }
                        private int readExact(long offset,int request,byte[] data)throws Exception{
                            refreshReader();
                            if(signal!=null&&signal.isCanceled())throw new IOException("Read cancelled");
                            if(offset<0||request<0||request>data.length)throw new IOException("Invalid file read");
                            if(request==0||offset>=fileSize)return 0;
                            int remaining=(int)Math.min(request,fileSize-offset);
                            int done=0;
                            while(done<remaining){
                                long position=offset+done;
                                if(signal!=null&&signal.isCanceled())throw new IOException("Read cancelled");
                                if(range!=null){
                                    done+=range.copy(position,stride,data,done,remaining-done);
                                    continue;
                                }
                                if(block==null||position<blockOffset||position>=blockOffset+block.length){
                                    int fetch=(int)Math.min(stride,fileSize-position);
                                    byte[] verified=reader.readDocumentRange(cloudPath,position,fetch,fileSize,revision,signal);
                                    if(signal!=null&&signal.isCanceled())throw new IOException("Read cancelled");
                                    // The bytes become visible only after a
                                    // current exact lease confirms the read.
                                    reader.requireScope(openedScope);
                                    block=verified;blockOffset=position;
                                    if(block.length==0)throw new IOException("Unexpected end of cloud file");
                                }
                                int index=(int)(position-blockOffset);
                                int count=Math.min(remaining-done,block.length-index);
                                System.arraycopy(block,index,data,done,count);done+=count;
                            }
                            reader.requireScope(openedScope);
                            return done;
                        }
                        @Override public synchronized int onRead(long offset,int request,byte[] data)
                                throws android.system.ErrnoException {
                            try{
                                try{return readExact(offset,request,data);}
                                catch(Exception first){
                                    // If same-owner renewal raced an in-flight
                                    // read, discard all old range blocks and
                                    // retry this exact offset once. A mere
                                    // network failure or rate limit is not a
                                    // renewal and retains the original error.
                                    boolean renewed;
                                    try{renewed=refreshReader();}
                                    catch(Exception notRenewed){if(first!=notRenewed)first.addSuppressed(notRenewed);throw first;}
                                    if(!renewed)throw first;
                                    return readExact(offset,request,data);
                                }
                            }catch(Exception ex){
                                android.util.Log.w("FG_TERA_PROVIDER","Range read unavailable: "+ex.getClass().getSimpleName());
                                throw new android.system.ErrnoException("TeraBox read",FgCloudTransportFault.errno(ex));
                            }
                        }
                        @Override public synchronized void onRelease(){
                            block=null;
                            try{if(range!=null)range.close();}
                            finally{try{slot.release();}finally{activeUse.close();}}
                        }
                    },slot.handler());
                opened=true;handedOff=true;
                return descriptor;
            }finally{
                if(!opened){
                    if(indexed!=null)indexed.close();
                    slot.release();
                }
            }
            }finally{if(!handedOff)activeUse.close();}
        } catch (Exception ex) { throw unavailable(ex); }
    }
    private static java.io.FileNotFoundException unavailable(Exception exception) {
        java.io.FileNotFoundException error = new java.io.FileNotFoundException(
            "TeraBox document unavailable: " + exception.getMessage());
        error.initCause(exception);
        return error;
    }
}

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
    private HandlerThread workerThread;
    private final Handler[] rangeWorkers=new Handler[3];
    private final int[] assignedRanges=new int[rangeWorkers.length];
    private final Object rangeWorkerLock=new Object();

    private final class RangeWorkerReservation {
        final int index;
        private final java.util.concurrent.atomic.AtomicBoolean returned=
            new java.util.concurrent.atomic.AtomicBoolean();
        RangeWorkerReservation(int index){this.index=index;}
        Handler handler(){return rangeWorkers[index];}
        void release(){
            if(!returned.compareAndSet(false,true))return;
            synchronized(rangeWorkerLock){assignedRanges[index]--;}
        }
    }

    private RangeWorkerReservation reserveRangeWorker(){
        synchronized(rangeWorkerLock){
            int least=0;
            for(int i=1;i<rangeWorkers.length;i++)
                if(assignedRanges[i]<assignedRanges[least])least=i;
            assignedRanges[least]++;
            return new RangeWorkerReservation(least);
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
    private final Map<String,Long> retryAfter=new HashMap<>();
    // Android Files uses non-paged cursors; expose bounded continuation folders
    // instead of silently truncating after 450 entries.
    private static final int SAF_PAGES_PER_GROUP=4;
    private static final int SAF_MAX_VISIBLE=SAF_PAGES_PER_GROUP*100;
    // Custom queryArgs understood by AsterionCore, not by the system picker.
    public static final String PAGE_OFFSET="asterion.page.offset";
    public static final String PAGE_LIMIT="asterion.page.limit";
    public static final String PAGE_REQUIRE_FRESH="asterion.page.require_fresh";
    private static final int INDEX_PAGE_SIZE=100;
    private static final long METADATA_FRESH_MS=15*60*1000L;
    private final ExecutorService pageWorkers=new java.util.concurrent.ThreadPoolExecutor(4,4,0L,
        java.util.concurrent.TimeUnit.MILLISECONDS,new java.util.concurrent.ArrayBlockingQueue<>(64),r->{
            Thread thread=new Thread(r,"asterion-metadata-page");
            thread.setDaemon(true);return thread;
        });
    private final Set<String> pageFlights=ConcurrentHashMap.newKeySet();
    private final Map<String,Long> failedPages=new ConcurrentHashMap<>();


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
    // Optional consumer-only snapshot ID. Browser cursors still emit the
    // old tb/tb2 IDs, so existing SAF grants and pickers remain compatible.
    private static final java.util.regex.Pattern EXACT_ID=java.util.regex.Pattern.compile(
        "tb4:(?:([0-9a-f-]{36}):)?([A-Za-z0-9_-]+)\\.([0-9]+)\\.([0-9a-f]{32})");
    private static boolean isExactId(String id){return id!=null&&id.startsWith("tb4:");}
    private static final class ExactId {
        final String path,md5;
        final long size;
        ExactId(String path,long size,String md5){this.path=path;this.size=size;this.md5=md5;}
    }
    private static ExactId exactId(String id)throws IOException {
        if(id.length()>8192)throw new IOException("Indexed TeraBox document ID too large");
        java.util.regex.Matcher m=EXACT_ID.matcher(id);
        if(!m.matches())throw new IOException("Malformed indexed TeraBox document ID");
        try{
            int flags=android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|android.util.Base64.NO_PADDING;
            byte[] raw=android.util.Base64.decode(m.group(2),flags);
            if(!android.util.Base64.encodeToString(raw,flags).equals(m.group(2)))
                throw new IOException("Noncanonical indexed TeraBox path");
            String decoded=StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(raw)).toString();
            if(!decoded.startsWith("/")||decoded.length()<2||decoded.endsWith("/")||
                decoded.indexOf('\\')>=0||decoded.indexOf('\r')>=0||
                decoded.indexOf('\n')>=0||decoded.indexOf(0)>=0)
                throw new IOException("Unsafe indexed TeraBox path");
            for(String part:decoded.substring(1).split("/",-1))
                if(part.isEmpty()||part.equals(".")||part.equals(".."))
                    throw new IOException("Unsafe indexed TeraBox path");
            long length=Long.parseLong(m.group(3));
            if(!Long.toString(length).equals(m.group(3)))
                throw new IOException("Noncanonical indexed TeraBox length");
            return new ExactId(decoded,length,m.group(4));
        }catch(IllegalArgumentException ex){
            throw new IOException("Malformed indexed TeraBox document ID",ex);
        }
    }
    private static String scopeOf(String documentId)throws IOException{
        if(documentId==null)return null;
        if(isExactId(documentId)){
            java.util.regex.Matcher m=EXACT_ID.matcher(documentId);
            if(documentId.length()>8192||!m.matches())throw new IOException("Invalid exact scoped document");
            return m.group(1);
        }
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
        if(scope==null||!scope.matches("[0-9a-f-]{36}")||size<=0)throw new IOException("Missing scoped file identity");
        return new ScopedFile(scope,path(id),size);
    }
    public static FgTeraboxClient clientForUri(Context context,Uri uri)throws IOException{
        String scope=scopeOf(DocumentsContract.getDocumentId(uri));
        return scope==null?legacyClient(context):FgTeraboxClient.forScope(context,scope);
    }
    private static synchronized FgTeraboxClient legacyClient(Context context)throws IOException{
        FgTeraboxClient primary=new FgTeraboxClient(context);
        String current=primary.metadataScope();primary.requireScope(current);
        android.content.SharedPreferences prefs=context.getSharedPreferences("nexus_legacy_cloud_grants",Context.MODE_PRIVATE);
        String pinned=prefs.getString("scope",null);
        if(pinned==null){if(!prefs.edit().putString("scope",current).commit())throw new IOException("Cannot bind legacy cloud grants");pinned=current;}
        primary.requireScope(pinned);
        return FgTeraboxClient.forScope(context,pinned);
    }
    private FgTeraboxClient clientForDocument(String documentId)throws IOException{
        String scope=scopeOf(documentId);
        return scope==null?legacyClient(getContext()):FgTeraboxClient.forScope(getContext(),scope);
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
        String p;
        if(isExactId(docId))return exactId(docId).path;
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
                long size=Long.parseLong(docId.substring(split+1));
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
        return path(DocumentsContract.getDocumentId(uri));
    }
    public static long sizeHint(Uri uri){
        if(uri==null||!AUTHORITY.equals(uri.getAuthority()))return -1;
        try{return hintedLength(DocumentsContract.getDocumentId(uri));}
        catch(Exception ignored){return -1;}
    }
    private static long hintedLength(String docId){
        if(isExactId(docId))try{return exactId(docId).size;}catch(IOException invalid){return -1;}
        if(docId==null||!(docId.startsWith("tb2:")||docId.startsWith("tb3:")))return -1;
        try{return Long.parseLong(docId.substring(docId.lastIndexOf('.')+1));}
        catch(Exception ignored){return -1;}
    }
    /** Standard Android SAF thumbnail API. AsterionCore can request a
     * small cached preview without streaming an entire remote original.
     * This returns a duplicate FD of Rounder's persistent thumbnail cache.
     */
    @Override public AssetFileDescriptor openDocumentThumbnail(
            String documentId,android.graphics.Point sizeHint,CancellationSignal signal)
            throws java.io.FileNotFoundException {
        try{
            if(isContinuation(documentId))
                throw new IOException("Pagination folders have no preview");
            String cloud=path(documentId);
            if(!FgTeraboxClient.image(cloud))
                throw new IOException("Not an image with a cloud thumbnail");
            FgTeraboxClient selected=clientForDocument(documentId);
            long length=hintedLength(documentId);
            JSONObject known;
            synchronized(foldersLock){known=knownItems.get(selected.metadataScope()+"|"+cloud);}
            long modified=known==null?0L:known.optLong("server_mtime",0L);
            String objectId=known==null?"":known.optString("fs_id");
            if("0".equals(objectId))objectId="";
            FgTeraboxSearchIndex.PreviewMetadata indexed=(modified<=0||objectId.isEmpty())?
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
                return new AssetFileDescriptor(fd,0,AssetFileDescriptor.UNKNOWN_LENGTH);
            }
        }catch(Exception error){throw unavailable(error);}
    }
    @Override public boolean onCreate() {
        client = new FgTeraboxClient(getContext());
        workerThread = new HandlerThread("asterion-terabox-range");
        workerThread.start();
        for(int i=0;i<rangeWorkers.length;i++){
            HandlerThread lane=new HandlerThread("nexus-kk-range-"+i);
            lane.start(); rangeWorkers[i]=new Handler(lane.getLooper());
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
        long fileSize=item.optLong("size",-1L);
        String docId="tb:"+cloudPath;
        if(!dir&&fileSize>=0L){
            String encoded=android.util.Base64.encodeToString(
                cloudPath.getBytes(StandardCharsets.UTF_8),
                android.util.Base64.URL_SAFE|android.util.Base64.NO_WRAP|
                android.util.Base64.NO_PADDING);
            docId="tb2:"+encoded+"."+fileSize;
        }
        if(scope!=null)docId=scopedId(scope,cloudPath,dir?-1:Math.max(0,fileSize));
        add(row, rows, DocumentsContract.Document.COLUMN_DOCUMENT_ID, docId);
        add(row, rows, DocumentsContract.Document.COLUMN_DISPLAY_NAME, name);
        add(row, rows, DocumentsContract.Document.COLUMN_MIME_TYPE,
            dir ? DocumentsContract.Document.MIME_TYPE_DIR : FgTeraboxClient.mime(name));
        if(!dir){
            add(row, rows, DocumentsContract.Document.COLUMN_SIZE, item.optLong("size", -1));
            add(row,rows,"md5",item.optString("md5",""));
        }
        add(row, rows, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            item.optLong("server_mtime", 0) * 1000L);
        add(row, rows, DocumentsContract.Document.COLUMN_FLAGS,
            !dir&&FgTeraboxClient.image(name)?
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
            if(scopeOf(documentId)!=null){
                clientForDocument(documentId);
                MatrixCursor.RowBuilder row=rows.newRow();
                add(row,rows,DocumentsContract.Document.COLUMN_DOCUMENT_ID,documentId);
                boolean dir=hintedLength(documentId)<0;
                add(row,rows,DocumentsContract.Document.COLUMN_DISPLAY_NAME,"/".equals(p)?"TeraBox":p.substring(p.lastIndexOf('/')+1));
                add(row,rows,DocumentsContract.Document.COLUMN_MIME_TYPE,dir?DocumentsContract.Document.MIME_TYPE_DIR:FgTeraboxClient.mime(p));
                if(!dir)add(row,rows,DocumentsContract.Document.COLUMN_SIZE,hintedLength(documentId));
                add(row,rows,DocumentsContract.Document.COLUMN_FLAGS,!dir&&FgTeraboxClient.image(p)?DocumentsContract.Document.FLAG_SUPPORTS_THUMBNAIL:0);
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
        final MatrixCursor rows=new MatrixCursor(projection==null?DOC_COLUMNS:projection);
        try{
            final FgTeraboxClient selected=clientForDocument(documentId);
            final String scope=selected.metadataScope();
            selected.requireScope(scope);
            final String folder=path(documentId);
            final int offset=args.getInt(PAGE_OFFSET,-1);
            final int limit=args.getInt(PAGE_LIMIT,INDEX_PAGE_SIZE);
            // 400 rows fit comfortably in an Android Binder cursor, so
            // AsterionCore can consume four metadata pages per IPC query.
            if(offset<0||offset%INDEX_PAGE_SIZE!=0||
               (limit!=INDEX_PAGE_SIZE&&limit!=4*INDEX_PAGE_SIZE)||
               offset/INDEX_PAGE_SIZE>=100000)
                throw new IOException("Invalid paged directory query");
            final int firstPage=offset/INDEX_PAGE_SIZE+1;
            boolean ready=true,fresh=true;
            boolean requireFresh=args.getBoolean(PAGE_REQUIRE_FRESH,false);
            boolean terminal=false;
            for(int i=0;i<limit/INDEX_PAGE_SIZE;i++){
                int page=firstPage+i;
                String key=pageKey(scope,folder,page);
                File cache=pageFile(key);
                JSONArray cached=readMetadataPage(cache);
                long now=System.currentTimeMillis();
                boolean stale=cache.isFile()&&(now<cache.lastModified()||now-cache.lastModified()>METADATA_FRESH_MS);
                if(cached==null||stale){queuePage(selected,scope,documentId,folder,page,key,cache);fresh=false;}
                if(cached==null||(stale&&requireFresh)){ready=false;continue;}
                for(int j=0;j<cached.length();j++){
                    JSONObject item=cached.optJSONObject(j);
                    if(item==null)throw new IOException("Malformed cached metadata page");
                    String cloudPath=item.optString("path","");
                    if(!indexChild(folder,cloudPath))throw new IOException("Invalid cached child path");
                    addDocument(rows,item,cloudPath,scopeOf(documentId));
                }
                if(cached.length()<INDEX_PAGE_SIZE){terminal=true;break;}
            }
            if(!terminal && ready && firstPage+limit/INDEX_PAGE_SIZE<99998){
                for(int lookahead=0;lookahead<2;lookahead++){
                    int next=firstPage+limit/INDEX_PAGE_SIZE+lookahead;
                    String key=pageKey(scope,folder,next),name=key;
                    File file=pageFile(name);
                    if(!file.isFile()||
                       System.currentTimeMillis()-file.lastModified()>METADATA_FRESH_MS)
                        queuePage(selected,scope,documentId,folder,next,key,file);
                }
            }
            selected.requireRangeScope(scope);
            Bundle result=new Bundle();
            result.putBoolean("asterion.page.fresh",fresh&&ready);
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
        File dir=new File(getContext().getFilesDir(),"terabox-metadata-v2");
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
    private void queuePage(FgTeraboxClient selected,String scope,String documentId,String folder,int page,String key,File file){
        long now=android.os.SystemClock.elapsedRealtime();
        if(now<failedPages.getOrDefault(key,0L)||!pageFlights.add(key))return;
        try{pageWorkers.execute(()->{
            try{
                // A stale paged snapshot cannot be marked fresh via another local cache.
                selected.requireRangeScope(scope);
                JSONArray cloud=selected.listPage(folder,page);
                selected.noteFreshRangeMetadata(scope,cloud);
                selected.requireRangeScope(scope);
                JSONArray minimal=new JSONArray();
                for(int i=0;i<cloud.length();i++){
                    JSONObject item=cloud.optJSONObject(i);
                    if(item==null)throw new IOException("Malformed provider page");
                    String full=item.optString("path","");
                    if(!indexChild(folder,full))throw new IOException("Invalid provider child path");
                    JSONObject kept=new JSONObject();
                    kept.put("path",full);
                    kept.put("server_filename",item.optString("server_filename",""));
                    kept.put("isdir",item.optInt("isdir",0));
                    kept.put("size",item.optLong("size",-1L));
                    kept.put("server_mtime",item.optLong("server_mtime",0L));
                    kept.put("md5",item.optString("md5",""));
                    minimal.put(kept);
                }
                // Write metadata only (no thumbnails/original bytes), atomically.
                File temp=new File(file.getParentFile(),key+".part");
                byte[] bytes=minimal.toString().getBytes(StandardCharsets.UTF_8);
                if(bytes.length>256*1024)throw new IOException("Metadata page exceeded size limit");
                try(FileOutputStream stream=new FileOutputStream(temp)){
                    stream.write(bytes);stream.getFD().sync();
                }
                try{android.system.Os.rename(temp.getAbsolutePath(),file.getAbsolutePath());}
                finally{if(temp.exists())temp.delete();}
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
        });}catch(java.util.concurrent.RejectedExecutionException busy){pageFlights.remove(key);}
        // Fetch the next two pages concurrently, but only on the foreground
        // consumer's request; avoid 100K unbounded queued tasks.
        if(page==1||page%4==0) android.util.Log.d("FG_TERA_PROVIDER","Paged metadata fetch active");
    }
    @Override public Cursor queryChildDocuments(String parentDocumentId,String[] projection,String sortOrder)
            throws java.io.FileNotFoundException {
        MatrixCursor rows=new MatrixCursor(projection==null?DOC_COLUMNS:projection);
        try{
            FgTeraboxClient selected=clientForDocument(parentDocumentId);
            String scope=selected.metadataScope();selected.requireScope(scope);
            String folder=path(parentDocumentId);
            int page=firstPage(parentDocumentId);
            String group=scope+"|"+folder+"#"+page;
            ArrayList<JSONObject> snapshot;
            boolean loading;
            boolean hasNext;
            synchronized(foldersLock){
                ArrayList<JSONObject> existing=folderRows.get(group);
                snapshot=existing==null?new ArrayList<>():new ArrayList<>(existing);
                loading=!listed.contains(group);
                hasNext=folderHasNext.contains(group);
                long retry=retryAfter.getOrDefault(group,0L);
                if(loading && android.os.SystemClock.elapsedRealtime()>=retry &&
                   listingInProgress.add(group))
                    listingWorker.execute(()->fetchChildren(selected,scope,folder,page,parentDocumentId,group));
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
            rows.setExtras(extras);
            rows.setNotificationUri(getContext().getContentResolver(),
                DocumentsContract.buildChildDocumentsUri(AUTHORITY,parentDocumentId));
            return rows;
        }catch(Exception ex){throw unavailable(ex);}
    }
    private void fetchChildren(FgTeraboxClient selected,String scope,String folder,int firstPage,String documentId,String group){
        final Uri uri=DocumentsContract.buildChildDocumentsUri(AUTHORITY,documentId);
        boolean success=false;
        boolean continuation=false;
        try{
            // Four 100-item metadata pages per group, asynchronously
            // notifying the Android picker after every successful page.
            for(int page=firstPage;page<firstPage+SAF_PAGES_PER_GROUP;page++){
                selected.requireScope(scope);
                JSONArray batch=selected.listPageCached(folder,page);
                selected.requireScope(scope);
                synchronized(foldersLock){
                    ArrayList<JSONObject> rows=folderRows.computeIfAbsent(group,k->new ArrayList<>());
                    for(int i=0;i<batch.length() && rows.size()<SAF_MAX_VISIBLE;i++){
                        JSONObject item=batch.optJSONObject(i);
                        if(item==null)continue;
                        String p=item.optString("path","");
                        if(!p.startsWith("/"))continue;
                        rows.add(item);
                        knownItems.put(scope+"|"+p,item);
                    }
                }
                getContext().getContentResolver().notifyChange(uri,null);
                if(batch.length()<FgTeraboxClient.pageSize())break;
                if(page==firstPage+SAF_PAGES_PER_GROUP-1)continuation=true;
            }
            success=true;
        }catch(Exception ex){
            android.util.Log.w("FG_TERA_PROVIDER","Cloud listing deferred: "+ex.getClass().getSimpleName());
        }finally{
            synchronized(foldersLock){
                listingInProgress.remove(group);
                if(success){
                    listed.add(group);
                    if(continuation)folderHasNext.add(group);
                    else folderHasNext.remove(group);
                    retryAfter.remove(group);
                }else{
                    listed.remove(group);
                    retryAfter.put(group,
                        android.os.SystemClock.elapsedRealtime()+5000L);
                }
            }
            getContext().getContentResolver().notifyChange(uri,null);
        }
    }
    @Override public boolean isChildDocument(String parentDocumentId, String documentId) {
        try {
            if(!java.util.Objects.equals(scopeOf(parentDocumentId),scopeOf(documentId)))return false;
            clientForDocument(parentDocumentId);clientForDocument(documentId);
            String parent = path(parentDocumentId), child = path(documentId);
            if(isContinuation(documentId))
                return parent.equals(child)&&firstPage(documentId)>firstPage(parentDocumentId);
            return child.startsWith(parent.equals("/") ? "/" : parent + "/") && !child.equals(parent);
        } catch (IOException ignored) { return false; }
    }
    @Override public String getDocumentType(String documentId) throws java.io.FileNotFoundException {
        try{
            String p=path(documentId);
            if(scopeOf(documentId)!=null){clientForDocument(documentId);return hintedLength(documentId)<0?DocumentsContract.Document.MIME_TYPE_DIR:FgTeraboxClient.mime(p);}
            if("/".equals(p)||isContinuation(documentId))
                return DocumentsContract.Document.MIME_TYPE_DIR;
            JSONObject item;
            synchronized(foldersLock){item=knownItems.get(client.metadataScope()+"|"+p);}
            if(item!=null && item.optInt("isdir",0)!=0)
                return DocumentsContract.Document.MIME_TYPE_DIR;
            return FgTeraboxClient.mime(p);
        }catch(Exception ex){throw unavailable(ex);}
    }
    // Temporary payload windows are shared by active consumers of the
    // same account and revision only. Nothing here is written to storage.
    private static final long RANGE_MEMORY_LIMIT=24L*1024*1024;
    private static final int RANGE_WINDOW_LIMIT=64;
    private final Object rangeLock=new Object();
    private final Map<String,ActiveRange> activeRangeIdentities=new HashMap<>();
    private static final class ActiveRange {
        final String identity;
        final FgTeraboxClient.PinnedFile file;
        int refs=1;
        ActiveRange(String identity,FgTeraboxClient.PinnedFile file){this.identity=identity;this.file=file;}
    }
    private final LinkedHashMap<String,RangeWindow> rangeWindows=
        new LinkedHashMap<>(24,0.75f,true);
    private final ArrayList<RangeFlight> rangeFlights=new ArrayList<>();
    private long rangeBytes;
    private static final class RangeWindow {
        final String identity;
        final long start;
        final byte[] bytes;
        RangeWindow(String identity,long start,byte[] bytes){
            this.identity=identity;this.start=start;this.bytes=bytes;
        }
        boolean contains(long position){return position>=start&&position-start<bytes.length;}
        long end(){return start+bytes.length;}
    }
    private static final class RangeFlight {
        final String identity;
        final long start,end;
        final java.util.concurrent.FutureTask<RangeWindow> work;
        RangeFlight(String identity,long start,int length,FgTeraboxClient.PinnedFile file){
            this.identity=identity;this.start=start;this.end=start+length;
            work=new java.util.concurrent.FutureTask<>(()->{
                byte[] bytes=file.read(start,length);
                if(bytes.length<=0||bytes.length>length)throw new IOException("Incomplete TeraBox range");
                return new RangeWindow(identity,start,bytes);
            });
        }
    }
    private static String rangeKey(String identity,long start){return identity+"\n"+start;}
    private ActiveRange retain(FgTeraboxClient selected,String scope,FgTeraboxClient.PinnedFile file)throws IOException{
        // If filemeta provided no certified revision, never share bytes
        // with another opened descriptor (including same path and size).
        String identity=scope+"\n"+file.path+"\n"+file.size+"\n"+
            (file.revision.isEmpty()?"descriptor:"+java.util.UUID.randomUUID():file.revision);
        synchronized(rangeLock){
            selected.requireRangeScope(scope);
            ActiveRange active=activeRangeIdentities.get(identity);
            if(active!=null){active.refs++;return active;}
            active=new ActiveRange(identity,file);
            activeRangeIdentities.put(identity,active);
            return active;
        }
    }
    private void release(String identity){
        if(identity==null)return;
        synchronized(rangeLock){
            ActiveRange active=activeRangeIdentities.get(identity);
            if(active==null)return;
            if(--active.refs>0)return;
            activeRangeIdentities.remove(identity);
            java.util.Iterator<RangeWindow> rows=rangeWindows.values().iterator();
            while(rows.hasNext()){
                RangeWindow row=rows.next();
                if(identity.equals(row.identity)){rangeBytes-=row.bytes.length;rows.remove();}
            }
        }
    }
    private void rememberRange(RangeWindow window){
        if(!activeRangeIdentities.containsKey(window.identity))
            return;
        RangeWindow prior=rangeWindows.put(rangeKey(window.identity,window.start),window);
        rangeBytes+=window.bytes.length-(prior==null?0:prior.bytes.length);
        java.util.Iterator<RangeWindow> rows=rangeWindows.values().iterator();
        while((rangeBytes>RANGE_MEMORY_LIMIT||rangeWindows.size()>RANGE_WINDOW_LIMIT)&&rows.hasNext()){
            RangeWindow old=rows.next();rangeBytes-=old.bytes.length;rows.remove();
        }
    }
    private RangeWindow window(FgTeraboxClient selected,FgTeraboxClient.PinnedFile file,String identity,long offset,int count)throws Exception{
        for(;;){
            selected.requireRangeScope(file.scope);
            RangeFlight flight=null;
            boolean owner=false;
            synchronized(rangeLock){
                String recent=null;
                for(Map.Entry<String,RangeWindow> entry:rangeWindows.entrySet()){
                    RangeWindow cached=entry.getValue();
                    if(identity.equals(cached.identity)&&cached.contains(offset))
                        recent=entry.getKey();
                }
                if(recent!=null)return rangeWindows.get(recent);
                for(RangeFlight existing:rangeFlights)
                    if(identity.equals(existing.identity)&&offset>=existing.start&&offset<existing.end){
                        flight=existing;break;
                    }
                if(flight==null){
                    flight=new RangeFlight(identity,offset,count,file);
                    rangeFlights.add(flight);owner=true;
                }
            }
            try{
                if(owner)flight.work.run();
                RangeWindow ready=flight.work.get();
                selected.requireRangeScope(file.scope);
                if(owner)synchronized(rangeLock){rememberRange(ready);}
                if(ready.contains(offset))return ready;
                // CDN may legitimately return less than the requested window;
                // a follower beyond that response asks for its own suffix.
                synchronized(rangeLock){rangeFlights.remove(flight);}
            }catch(java.util.concurrent.ExecutionException failure){
                Throwable cause=failure.getCause();
                if(cause instanceof Exception)throw (Exception)cause;
                if(cause instanceof Error)throw (Error)cause;
                throw new IOException("TeraBox range failed",cause);
            }catch(InterruptedException stopped){
                Thread.currentThread().interrupt();throw stopped;
            }finally{
                if(owner)synchronized(rangeLock){rangeFlights.remove(flight);}
            }
        }
    }

    private ParcelFileDescriptor openExactGameDocument(String documentId,CancellationSignal signal)
            throws java.io.FileNotFoundException {
        try {
            final ExactId exact=exactId(documentId);
            final String cloudPath=exact.path;
            if(!cloudPath.startsWith("/Apps/Koikatsu/"))throw new IOException("Not a KK game document");
            final FgTeraboxClient selected=clientForDocument(documentId);
            final String scope=selected.metadataScope();
            selected.requireRangeScope(scope);
            final long fileSize=exact.size;
            if(fileSize<=0)throw new IOException("Invalid indexed game document length");
            final String lowerPath=cloudPath.toLowerCase(java.util.Locale.ROOT);
            final boolean archive=lowerPath.endsWith(".zip")||lowerPath.endsWith(".zipmod")||
                lowerPath.endsWith(".cbz")||lowerPath.endsWith(".epub");
            final boolean kkCard=lowerPath.startsWith("/apps/koikatsu/koikatsu cards/")&&
                lowerPath.endsWith(".png");
            StorageManager storage=(StorageManager)getContext().getSystemService(Context.STORAGE_SERVICE);
            // A slow unrelated photo/video or document must not occupy
            // the same handler as the original game's transition ranges.
            // Both lanes stay small and every descriptor releases its slot.
            final RangeWorkerReservation worker=reserveRangeWorker();
            try {
            return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,
                new ProxyFileDescriptorCallback() {
                    private long lastWindowEnd=-1;
                    private int lastWindowBytes;
                    private FgTeraboxClient.PinnedFile file;
                    private String identity;
                    private boolean released;
                    @Override public long onGetSize() { return fileSize; }
                    @Override public synchronized int onRead(long offset,int request,byte[] data)
                            throws android.system.ErrnoException {
                        try {
                            if(released||(signal!=null&&signal.isCanceled()))throw new IOException("Read cancelled");
                            selected.requireRangeScope(scope);
                            if(offset<0||request<0)throw new IOException("Invalid cloud range");
                            if(request==0||offset>=fileSize)return 0;
                            if(file==null){
                                FgTeraboxClient.PinnedFile pinned=selected.pinRangeFile(
                                    cloudPath,scope,fileSize,exact.md5);
                                ActiveRange active=retain(selected,scope,pinned);
                                identity=active.identity;file=active.file;
                            }
                            int remaining=(int)Math.min(request,fileSize-offset);
                            int done=0;
                            while(done<remaining){
                                if(signal!=null&&signal.isCanceled())throw new IOException("Read cancelled");
                                long position=offset+done;
                                boolean sequential=position==lastWindowEnd;
                                int initial=archive?1024*1024:512*1024;
                                int window=archive&&sequential?
                                    Math.min(8*1024*1024,Math.max(initial,lastWindowBytes*2)):initial;
                                if(kkCard&&sequential)
                                    window=Math.min(2*1024*1024,Math.max(initial,lastWindowBytes*2));
                                int fetch=(int)Math.min((long)window,fileSize-position);
                                RangeWindow shared=window(selected,file,identity,position,fetch);
                                lastWindowEnd=shared.end();lastWindowBytes=shared.bytes.length;
                                int index=(int)(position-shared.start);
                                int copy=Math.min(remaining-done,shared.bytes.length-index);
                                System.arraycopy(shared.bytes,index,data,done,copy);
                                done+=copy;
                            }
                            if(signal!=null&&signal.isCanceled())throw new IOException("Read cancelled");
                            selected.requireRangeScope(scope);
                            return done;
                        }catch(Exception ex){
                            if(signal!=null&&signal.isCanceled())
                                throw new android.system.ErrnoException("TeraBox read",android.system.OsConstants.EINTR);
                            android.util.Log.w("FG_TERA_PROVIDER","Range read unavailable: "+ex.getClass().getSimpleName());
                            throw new android.system.ErrnoException("TeraBox read",android.system.OsConstants.EIO);
                        }
                    }
                    @Override public synchronized void onRelease(){
                        if(released)return;
                        released=true;
                        try{release(identity);}
                        finally{identity=null;file=null;worker.release();}
                    }
                },worker.handler());
            }catch(Exception failure){
                worker.release();throw failure;
            }
        }catch(Exception ex){throw unavailable(ex);}
    }

    @Override public ParcelFileDescriptor openDocument(String documentId, String mode, CancellationSignal signal)
            throws java.io.FileNotFoundException {
        if (!"r".equals(mode)) throw new java.io.FileNotFoundException("Cloud provider is read-only");
        if(isExactId(documentId))return openExactGameDocument(documentId,signal);
        try {
            if(isContinuation(documentId))throw new IOException("Cannot open a pagination folder as a file");
            String cloudPath = path(documentId);
            final FgTeraboxClient selected=clientForDocument(documentId);
            final String openedScope=scopeOf(documentId)!=null?scopeOf(documentId):selected.metadataScope();
            selected.requireScope(openedScope);
            long size=hintedLength(documentId);
            if(scopeOf(documentId)!=null&&size<0)throw new IOException("Cannot open a cloud folder");
            if(size<0){
                JSONObject details=selected.fileDetails(cloudPath);
                if(details.optInt("isdir",0)!=0)throw new IOException("Cannot open a cloud folder");
                size=details.optLong("size",-1);
            }
            if(size<0)throw new IOException("TeraBox did not supply a valid file length");
            final long fileSize=size;
            StorageManager storage = (StorageManager)getContext().getSystemService(Context.STORAGE_SERVICE);
            return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,
                new ProxyFileDescriptorCallback() {
                    private long blockOffset = -1;
                    private byte[] block;
                    @Override public long onGetSize() { return fileSize; }
                    @Override public synchronized int onRead(long offset, int request, byte[] data)
                            throws android.system.ErrnoException {
                        try {
                            selected.requireScope(openedScope);
                            if (signal != null && signal.isCanceled()) throw new IOException("Read cancelled");
                            if (request == 0 || offset >= fileSize) return 0;
                            if (offset < 0) throw new IOException("Negative file offset");
                            int remaining = (int)Math.min(request, fileSize - offset);
                            int done = 0;
                            while (done < remaining) {
                                long position = offset + done;
                                if (block == null || position < blockOffset ||
                                    position >= blockOffset + block.length) {
                                    blockOffset = position;
                                    // Larger image entries in ZIP64 may need many sequential
                                    // byte ranges. Cache a bounded 2 MiB cloud block
                                    // in memory only; do not write page data to disk.
                                    long blockSize=cloudPath.toLowerCase(java.util.Locale.ROOT)
                                        .matches(".*\\.(zip|cbz|epub)$")?2L*1024*1024:512L*1024;
                                    int fetch = (int)Math.min(blockSize, fileSize - position);
                                    block = selected.readRange(cloudPath, position, fetch);
                                    selected.requireScope(openedScope);
                                    if (block.length == 0) throw new IOException("Unexpected end of cloud file");
                                }
                                int index = (int)(position - blockOffset);
                                int count = Math.min(remaining - done, block.length - index);
                                System.arraycopy(block, index, data, done, count);
                                done += count;
                            }
                            selected.requireScope(openedScope);
                            return done;
                        } catch (Exception ex) {
                            android.util.Log.w("FG_TERA_PROVIDER", "Range read unavailable: " + ex.getClass().getSimpleName());
                            throw new android.system.ErrnoException("TeraBox read", android.system.OsConstants.EIO);
                        }
                    }
                    @Override public void onRelease() { block = null; }
                }, new Handler(workerThread.getLooper()));
        } catch (Exception ex) { throw unavailable(ex); }
    }
    private static java.io.FileNotFoundException unavailable(Exception exception) {
        java.io.FileNotFoundException error = new java.io.FileNotFoundException(
            "TeraBox document unavailable: " + exception.getMessage());
        error.initCause(exception);
        return error;
    }
}

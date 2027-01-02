package com.openlocal.office.core;

import android.content.Context;
import android.net.Uri;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.system.Os;
import android.system.OsConstants;
import android.os.ParcelFileDescriptor;
import android.webkit.WebResourceResponse;
import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.*;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/** Read-only, seekable ZIP/EPUB reader that never loads an entire book into memory.
 * A 5+ GiB EPUB can be opened if the document provider gives a seekable descriptor,
 * or if the device has space for a temporary disk-backed copy.
 * Zip entries are read on demand; no file-wide 80 MiB gate.
 */
public final class BookArchive implements Closeable {
    private final Context context;
    private final Uri uri;
    private final ParcelFileDescriptor descriptor;
    private final File temporary;
    private final SeekableZip zip;
    private final ParcelFileDescriptor tempDescriptor;
    private final String token;
    private final EpubMetadataLease metadataLease;
    private final EpubPackageIndex packageIndex;
    private final long files,imageMembers,relevantMembers;
    private final LinkedHashMap<Integer,EpubPackageIndex.Chapter> chapterCache=
        new LinkedHashMap<>(32,0.75f,true);
    private long cachedTitleUnits;
    /** Preferred bounded authored-section size, not a document/file ceiling. */
    public static final int PREFERRED_CHAPTER_SECTION_BYTES=6*1024*1024;
    /** Compatibility parsers that return a complete DOM/string use actual
     * live Java working memory rather than a fixed chapter/metadata cap.
     * Large chapter production and reading use chapterStream instead. */
    public static int domReadBudget(){
        Runtime runtime=Runtime.getRuntime();
        long free=Math.max(0L,runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory()));
        return (int)Math.min(Integer.MAX_VALUE-8L,Math.max(0L,free/12L));
    }

    public BookArchive(Context ctx,Uri source,boolean epub) throws Exception {
        this(ctx,source,epub,null);
    }
    public BookArchive(Context ctx,Uri source,boolean epub,
                       RemoteBookSpool.PreviewListener preview) throws Exception {
        this(ctx,source,epub,preview,null);
    }

    @FunctionalInterface
    public interface DescriptorSource {
        ParcelFileDescriptor open() throws IOException;
    }

    /** Internal readers may retain the source's typed I/O error instead of
     * re-opening through a public ContentProvider that redacts it. The URI
     * still identifies the same source for size queries and pipe spooling. */
    public BookArchive(Context ctx,Uri source,boolean epub,
                       RemoteBookSpool.PreviewListener preview,DescriptorSource descriptorSource) throws Exception {
        context=ctx.getApplicationContext();
        uri=source;
        token=UUID.randomUUID().toString();
        ParcelFileDescriptor handle=null;
        File temp=null;
        SeekableZip opened=null;
        ParcelFileDescriptor spoolHandle=null;
        EpubMetadataLease lease=null;EpubPackageIndex catalog=null;
        try {
            lease=new EpubMetadataLease(context);
            long providerStart=android.os.SystemClock.elapsedRealtime();
            handle=descriptorSource==null?context.getContentResolver().openFileDescriptor(uri,"r"):
                descriptorSource.open();
            android.util.Log.i("FG_PERF","SAF_OPEN_ms="+
                (android.os.SystemClock.elapsedRealtime()-providerStart)+
                " authority="+uri.getAuthority());
            if(handle==null)throw new IOException("Cannot read this document provider");
            android.util.Log.i("FG_PERF","SIZE_QUERY_BEGIN");
            long sizeStart=android.os.SystemClock.elapsedRealtime();
            long hinted=FgTeraboxDocumentsProvider.AUTHORITY.equals(uri.getAuthority())?
                FgTeraboxDocumentsProvider.sizeHint(uri):-1L;
            long advertised=hinted>=0?hinted:providerLength();
            android.util.Log.i("FG_PERF","SIZE_QUERY_ms="+
                (android.os.SystemClock.elapsedRealtime()-sizeStart));
            long physical=handle.getStatSize();
            android.util.Log.i("FG_PERF","FD_STAT_DONE");
            // A cloud provider can publish the intended size while still
            // downloading the file. Do not treat its partial local payload as
            // a valid permanent source or blindly copy it again.
            if(advertised>0&&physical>=0&&physical<advertised){
                throw new IOException("The cloud document is incomplete ("+
                    physical+" / "+advertised+" bytes). Retry when the source is fully accessible.");
            }
            try {
                // Read ZIP central directory directly from the SAF descriptor.
                // Unlike ZipFile("/proc/self/fd/NN"), this does not reopen
                // provider-owned FDs and does not download/copy them a second time.
                long indexStart=android.os.SystemClock.elapsedRealtime();
                android.util.Log.i("FG_PERF","ZIP_INDEX_BEGIN");
                opened=new SeekableZip(handle,new File(lease.directory,"directory.sqlite"));
                android.util.Log.i("FG_PERF","ZIP_INDEX_ms="+
                    (android.os.SystemClock.elapsedRealtime()-indexStart));
            } catch(IOException indexError) {
                boolean seekable;
                try{Os.lseek(handle.getFileDescriptor(),0L,OsConstants.SEEK_CUR);seekable=true;}
                catch(Exception notSeekable){seekable=false;}
                if(seekable||indexError instanceof InterruptedIOException)throw indexError;
                // A pipe-only cloud source requires a disk copy for ZIP random
                // access. Share one completed copy across readers and prevent
                // concurrent downloads of the same cloud book.
                File completed=RemoteBookSpool.obtain(context,uri,advertised,preview);
                temp=completed; // removed on close, never retained as a book cache
                spoolHandle=ParcelFileDescriptor.open(completed,
                    ParcelFileDescriptor.MODE_READ_ONLY);
                opened=new SeekableZip(spoolHandle,new File(lease.directory,"directory.sqlite"));
            }
            zip=opened;
            descriptor=handle;
            temporary=temp;
            tempDescriptor=spoolHandle;
            metadataLease=lease;
            files=zip.fileCount();imageMembers=zip.imageCount();relevantMembers=zip.relevantCount();
            if(epub)catalog=EpubPackageIndex.open(zip,new File(lease.directory,"package.sqlite"));
            packageIndex=catalog;
        }catch(Exception|OutOfMemoryError failure){
            if(catalog!=null)try{catalog.close();}catch(Exception ignored){}
            if(opened!=null)try{opened.close();}catch(IOException ignored){}
            if(handle!=null)try{handle.close();}catch(IOException ignored){}
            if(spoolHandle!=null)try{spoolHandle.close();}catch(IOException ignored){}
            if(temp!=null)temp.delete();
            if(lease!=null)try{lease.close();}catch(IOException ignored){}
            throw failure;
        }
    }
    private long providerLength(){
        try(Cursor cursor=context.getContentResolver().query(uri,
            new String[]{OpenableColumns.SIZE},null,null,null)){
            if(cursor!=null&&cursor.moveToFirst()&&!cursor.isNull(0))
                return cursor.getLong(0);
        }catch(Exception ignored){}
        return -1L;
    }
    public String token(){return token;}
    public String title(){return packageIndex==null?"":packageIndex.title();}
    public String author(){return packageIndex==null?"":packageIndex.author();}
    public int chapterCount(){return packageIndex==null?0:packageIndex.count();}
    public int imageCount(){return Math.toIntExact(imageMembers);}
    private synchronized EpubPackageIndex.Chapter chapterAt(int index){
        if(packageIndex==null||index<0||index>=chapterCount())return null;
        EpubPackageIndex.Chapter found=chapterCache.get(index);if(found!=null)return found;
        found=packageIndex.chapter(index);
        if(found!=null){
            long units=(long)found.path().length()+found.title().length()+32;
            // Small reusable metadata cache, not a document/title ceiling.
            long budget=256L*1024;
            if(units<=budget){
                while(!chapterCache.isEmpty()&&cachedTitleUnits+units>budget){
                    var it=chapterCache.entrySet().iterator();var old=it.next().getValue();
                    cachedTitleUnits-=old.path().length()+old.title().length()+32L;it.remove();
                }
                chapterCache.put(index,found);cachedTitleUnits+=units;
            }
        }
        return found;
    }
    /** Declared package cover or first actually indexed raster member. */
    public String preferredCover(){
        String declared=packageIndex==null?null:packageIndex.cover();
        if(declared!=null&&zip.getEntry(declared)!=null&&isRaster(declared))return declared;
        for(long i=0;i<imageMembers;i++)try{
            String name=zip.imageAt(i).getName();if(isRaster(name))return name;
        }catch(IOException unavailable){return null;}
        return null;
    }
    private static boolean isRaster(String path){
        return isImage(path)&&!path.toLowerCase(Locale.ROOT).endsWith(".svg");
    }
    public boolean comicLike(){return imageMembers>=2&&relevantMembers>=2&&imageMembers>=Math.ceil(relevantMembers*0.8d);}
    public static int compareNatural(String left,String right){
        int a=0,b=0;
        while(a<left.length()&&b<right.length()){
            char ac=left.charAt(a),bc=right.charAt(b);
            if(Character.isDigit(ac)&&Character.isDigit(bc)){
                int ae=a,be=b;
                while(ae<left.length()&&Character.isDigit(left.charAt(ae)))ae++;
                while(be<right.length()&&Character.isDigit(right.charAt(be)))be++;
                int as=a;while(as<ae&&left.charAt(as)=='0')as++;
                int bs=b;while(bs<be&&right.charAt(bs)=='0')bs++;
                int al=ae-as,bl=be-bs;
                if(al!=bl)return Integer.compare(al,bl);
                for(int k=0;k<al;k++){
                    int cmp=Character.compare(left.charAt(as+k),right.charAt(bs+k));
                    if(cmp!=0)return cmp;
                }
                if(ae-a!=be-b)return Integer.compare(ae-a,be-b);
                a=ae;b=be;
            }else{
                int cmp=Character.compare(Character.toLowerCase(ac),Character.toLowerCase(bc));
                if(cmp!=0)return cmp;
                a++;b++;
            }
        }
        return Integer.compare(left.length()-a,right.length()-b);
    }
    public String imageName(int index){
        try{return zip.imageAt(index).getName();}catch(IOException e){throw new IllegalStateException("Image member unavailable",e);}
    }
    public String assetUrl(String name){return "https://fg-assets.invalid/book/"+token+"/"+encodePath(name);}
    public JSONObject metadata() throws Exception {
        JSONObject object=new JSONObject();
        object.put("type","epub");
        object.put("format","epub");
        object.put("title",title());
        object.put("author",author());
        object.put("declaredLanguages",new JSONArray(packageIndex==null?List.of():packageIndex.languages()));
        object.put("chapters",chapterCount());
        object.put("token",token);
        return object;
    }
    public JSONArray contents() throws Exception {
        JSONArray list=new JSONArray();
        for(int i=0;i<chapterCount();i++){
            list.put(new JSONObject().put("index",i).put("title",chapterTitle(i)));
        }
        return list;
    }
    public JSONObject chapter(int index) throws Exception {
        EpubPackageIndex.Chapter c=chapterAt(index);
        if(c==null)throw new IOException("Chapter index out of range");
        byte[] data=readSmall(c.path(),domReadBudget());
        return new JSONObject()
            .put("index",index).put("title",c.title())
            .put("base",assetUrl(c.path())).put("fixed_layout",c.fixed())
            .put("html",new String(data,StandardCharsets.UTF_8));
    }
    /** Open the actual spine member without allocating its decoded body.
     * SeekableZip owns the declared expansion/CRC validation. Consumers
     * must read through EOF, and close the returned independent descriptor. */
    public InputStream chapterStream(int index) throws IOException {
        EpubPackageIndex.Chapter chapter=chapterAt(index);
        if(chapter==null)throw new IOException("Chapter index out of range");
        ZipEntry entry=zip.getEntry(chapter.path());
        if(entry==null||entry.isDirectory())throw new IOException("Missing chapter member");
        return zip.verifiedMember(entry);
    }
    /** Exact package-owned metadata and navigation files, separately from
     * the reading spine. This is not arbitrary archive-file authority. */
    public int readingMetadataCount(){return packageIndex==null?0:packageIndex.readingMetadata().size();}
    public String readingMetadataKind(int index)throws IOException{
        if(packageIndex==null||index<0||index>=readingMetadataCount())throw new IOException("Reading metadata index out of range");
        return packageIndex.readingMetadata().get(index).kind();
    }
    public InputStream readingMetadataStream(int index)throws IOException{
        if(packageIndex==null||index<0||index>=readingMetadataCount())throw new IOException("Reading metadata index out of range");
        ZipEntry entry=zip.getEntry(packageIndex.readingMetadata().get(index).path());
        if(entry==null||entry.isDirectory())throw new IOException("Missing declared reading metadata");
        return zip.verifiedMember(entry);
    }
    public long chapterBytes(int index) throws IOException {
        EpubPackageIndex.Chapter chapter=chapterAt(index);
        if(chapter==null)throw new IOException("Chapter index out of range");
        ZipEntry entry=zip.getEntry(chapter.path());
        if(entry==null||entry.getSize()<0)throw new IOException("Missing chapter extent");
        return entry.getSize();
    }
    public boolean chapterFixedLayout(int index){
        EpubPackageIndex.Chapter chapter=chapterAt(index);return chapter!=null&&chapter.fixed();
    }
    /** Exact member identity, not a TOC label or a positional guess. */
    public String chapterMember(int index){
        EpubPackageIndex.Chapter chapter=chapterAt(index);return chapter==null?null:chapter.path();
    }
    public String chapterTitle(int index){
        EpubPackageIndex.Chapter chapter=chapterAt(index);return chapter==null?"":chapter.title();
    }
    /** Bounded display title; the full declared title remains available
     * to the exact private text index and translation verification. */
    public synchronized String chapterDisplayTitle(int index){
        EpubPackageIndex.Chapter cached=chapterCache.get(index);
        if(cached!=null){
            String title=cached.title();if(title.length()<=320)return title;
            int end=Character.isHighSurrogate(title.charAt(319))?319:320;return title.substring(0,end)+"…";
        }
        return packageIndex==null?"":packageIndex.displayTitle(index);
    }
    public record ContentsRow(int position,String title){}
    public List<ContentsRow> contentsPage(String query,int after,int limit,android.os.CancellationSignal signal){
        if(packageIndex==null)return List.of();
        ArrayList<ContentsRow> result=new ArrayList<>();
        for(var row:packageIndex.titles(query,after,limit,signal))result.add(new ContentsRow(row.ordinal(),row.title()));
        return result;
    }
    /** Navigation labels may themselves be "Chapter N". Do not infer
     * their origin from the spelling of a Reader fallback. */
    public boolean chapterHasDeclaredTitle(int index){
        EpubPackageIndex.Chapter chapter=chapterAt(index);return chapter!=null&&chapter.declared();
    }
    public int chapterIndexForAsset(String requestedPath){
        if(requestedPath==null)return -1;
        String prefix="/book/"+token+"/";
        if(!requestedPath.startsWith(prefix))return -1;
        String path=decodePath(requestedPath.substring(prefix.length()));
        return packageIndex==null?-1:packageIndex.indexOf(path);
    }
    public JSONArray images() throws Exception {
        JSONArray list=new JSONArray();
        for(int i=0;i<imageCount();i++) {
            String entry=imageName(i);
            list.put(new JSONObject().put("index",i).put("name",entry)
                .put("preview",true).put("streamed",true));
        }
        return list;
    }
    public JSONArray fileList() throws Exception {
        JSONArray list=new JSONArray();
        for(long start=0;start<files;start+=100L){
            for(ZipEntry entry:zip.filePage(start,100)){
                String name=entry.getName();
                list.put(new JSONObject().put("name",name).put("size",entry.getSize())
                    .put("streamed",isImage(name)).put("preview",isImage(name)||isText(name)));
            }
        }
        return list;
    }
    private static boolean isText(String name){
        String n=name.toLowerCase(Locale.ROOT);
        return n.endsWith(".txt")||n.endsWith(".md")||n.endsWith(".json")||
            n.endsWith(".xml")||n.endsWith(".csv")||n.endsWith(".html")||
            n.endsWith(".xhtml")||n.endsWith(".yaml");
    }
    public String entryBase64(String name) throws Exception {
        if(!isText(name)&&!isImage(name))return "";
        byte[] raw=readSmall(name,isImage(name)?12*1024*1024:4*1024*1024);
        return android.util.Base64.encodeToString(raw,android.util.Base64.NO_WRAP);
    }
    public String urlForEntry(String name) {
        if(!isImage(name)||zip.getEntry(name)==null)return "";
        return assetUrl(name);
    }
    public WebResourceResponse response(String requestedPath) throws IOException {
        // The URL contains an unguessable session token and a path that is
        // compared against actual ZipFile entries. Never fetch outside the EPUB.
        String prefix="/book/"+token+"/";
        if(requestedPath==null||!requestedPath.startsWith(prefix))return null;
        String path=decodePath(requestedPath.substring(prefix.length()));
        if(path.startsWith("/")||path.contains("\\")||path.contains("\0")||
           path.contains("../")||path.equals(".."))return null;
        ZipEntry entry=zip.getEntry(path);
        if(entry==null||entry.isDirectory())return null;
        String type=isImage(path)?mime(path):packageIndex==null?null:packageIndex.passiveMime(path);
        if(type==null)return null;
        if(entry.getSize()<0)throw new IOException("Book resource has no exact extent");
        // Resource length is not a permanent archive-member ceiling. An
        // unusually large inline raster is decoded at a bounded display
        // resolution rather than asking WebView to materialize it all.
        if(isImage(path)&&entry.getSize()>inlineImageBudget()){
            if(isRaster(path))return sampled(entry);
            throw new IOException("Not enough working memory for inline vector image");
        }
        return new WebResourceResponse(type,type.equals("text/css")?"UTF-8":null,zip.verifiedMember(entry));
    }
    /** Native sampled JPEG after an archive image fails to decode in WebView.
     * Bounded output and bounded pixel count prevent bitmap heap exhaustion.
     * Original archive and full-resolution member remain unchanged.
     */
    public WebResourceResponse responseSampled(String requestedPath) throws IOException{
        String prefix="/book-fallback/"+token+"/";
        if(requestedPath==null||!requestedPath.startsWith(prefix))return null;
        String path=decodePath(requestedPath.substring(prefix.length()));
        if(path.startsWith("/")||path.contains("../")||path.contains("\\")||
           path.indexOf('\0')>=0)return null;
        ZipEntry entry=zip.getEntry(path);
        if(entry==null||entry.isDirectory()||!isRaster(path)||entry.getSize()<1)return null;
        return sampled(entry);
    }
    private static long memoryHeadroom(){
        Runtime runtime=Runtime.getRuntime();return Math.max(0L,runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory()));
    }
    private static long inlineImageBudget(){return Math.max(1L,memoryHeadroom()/4);}
    private WebResourceResponse sampled(ZipEntry entry)throws IOException{
        android.graphics.Bitmap decoded=null;
        try{
            android.graphics.BitmapFactory.Options opts=new android.graphics.BitmapFactory.Options();opts.inJustDecodeBounds=true;
            try(InputStream input=zip.verifiedMember(entry)){android.graphics.BitmapFactory.decodeStream(input,null,opts);}
            if(opts.outWidth<=0||opts.outHeight<=0)throw new IOException("Archive image decoder returned no bounds");
            long pixels=Math.max(1L,Math.min(10_000_000L,memoryHeadroom()/12));
            int sample=1;
            while(opts.outWidth/sample>4096||opts.outHeight/sample>4096||
                (long)Math.max(1,opts.outWidth/sample)*Math.max(1,opts.outHeight/sample)>pixels){
                if(sample>Integer.MAX_VALUE/2)throw new IOException("Not enough memory to display archive image");
                sample*=2;
            }
            opts.inJustDecodeBounds=false;opts.inSampleSize=sample;opts.inPreferredConfig=android.graphics.Bitmap.Config.ARGB_8888;
            try(InputStream input=zip.verifiedMember(entry)){
                decoded=android.graphics.BitmapFactory.decodeStream(input,null,opts);
                if(decoded==null)throw new IOException("Archive image decoder returned no pixels");
                // Complete CRC/extent verification before returning decoded
                // pixels; BitmapFactory may otherwise stop before ZIP EOF.
                byte[] tail=new byte[65536];while(input.read(tail)!=-1)EpubMetadataLease.active();
            }
            ByteArrayOutputStream image=new ByteArrayOutputStream(256*1024);
            boolean alpha=decoded.hasAlpha();
            if(!decoded.compress(alpha?android.graphics.Bitmap.CompressFormat.PNG:android.graphics.Bitmap.CompressFormat.JPEG,86,image))
                throw new IOException("Archive sampled image conversion failed");
            return new WebResourceResponse(alpha?"image/png":"image/jpeg",null,new ByteArrayInputStream(image.toByteArray()));
        }catch(OutOfMemoryError unavailable){throw new IOException("Not enough working memory for archive image",unavailable);}
        finally{if(decoded!=null)decoded.recycle();}
    }
    /** Only the requested image is decompressed. Used by native bookshelf covers. */
    public InputStream coverStream(String name) throws IOException {
        if(name==null||!isImage(name))throw new IOException("Not a cover image");
        ZipEntry entry=zip.getEntry(name);
        if(entry==null||entry.isDirectory()||entry.getSize()<1)
            throw new IOException("Cover is missing");
        return zip.verifiedMember(entry);
    }
    public String archiveEntry(int index) throws Exception {
        if(index<0||index>=imageMembers)throw new IOException("Image index invalid");
        return assetUrl(zip.imageAt(index).getName());
    }
    private ZipEntry boundImage(int index)throws IOException{
        if(index<0||index>=imageMembers)throw new IOException("Image index invalid");
        ZipEntry entry=zip.imageAt(index);
        if(entry==null||entry.isDirectory()||entry.getSize()<=0||entry.getCrc()<0)
            throw new IOException("Image member does not have a bounded length and checksum");
        return entry;
    }
    /** Uncompressed bytes of this exact indexed image, not the whole archive. */
    public long archiveImageLength(int index)throws IOException{
        return boundImage(index).getSize();
    }
    public InputStream archiveImageForDetail(int index)throws IOException{
        return zip.verifiedMember(boundImage(index));
    }
    /** ZIP metadata and Finder sidecar images must never become comic pages. */
    private static boolean isReadablePage(String name){
        if(!isImage(name))return false;
        for(String segment:name.replace('\\','/').split("/")){
            if(segment.startsWith(".")||segment.equalsIgnoreCase("__MACOSX")||
               segment.equalsIgnoreCase("Thumbs.db"))return false;
        }
        return true;
    }
    private static boolean isImage(String name){
        String lower=name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jpg")||lower.endsWith(".jpeg")||lower.endsWith(".png")||
            lower.endsWith(".gif")||lower.endsWith(".webp")||lower.endsWith(".avif")||
            lower.endsWith(".svg")||lower.endsWith(".bmp");
    }
    private static String mime(String name){
        String n=name.toLowerCase(Locale.ROOT);
        if(n.endsWith(".png"))return "image/png";
        if(n.endsWith(".gif"))return "image/gif";
        if(n.endsWith(".webp"))return "image/webp";
        if(n.endsWith(".avif"))return "image/avif";
        if(n.endsWith(".svg"))return "image/svg+xml";
        if(n.endsWith(".bmp"))return "image/bmp";
        return "image/jpeg";
    }
    private static String encodePath(String path){
        // Encode each segment without allowing an external URL. URL encoding
        // encodes spaces as +; replace with %20 for URLs.
        StringBuilder out=new StringBuilder();
        for(String part:path.split("/",-1)){
            if(out.length()>0)out.append('/');
            try{out.append(java.net.URLEncoder.encode(part,"UTF-8").replace("+","%20"));}
            catch(Exception e){throw new IllegalArgumentException(e);}
        }
        return out.toString();
    }
    private static String decodePath(String path){
        try{return java.net.URLDecoder.decode(path,"UTF-8");}
        catch(Exception e){return "";}
    }
    private byte[] readSmall(String path,int max) throws IOException{
        return readSmall(zip,path,max);
    }
    private static byte[] readSmall(SeekableZip zip,String path,int max) throws IOException{
        ZipEntry e=zip.getEntry(path);
        if(e==null)throw new IOException("Book resource not found: "+path);
        if(e.getSize()>max)throw new IOException("A chapter is too large for one render section");
        try(InputStream stream=zip.verifiedMember(e)){
            ByteArrayOutputStream output=new ByteArrayOutputStream();
            byte[] buffer=new byte[32768];int n;
            while((n=stream.read(buffer))!=-1){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Book read cancelled");
                if(output.size()+n>max)throw new IOException("Book chapter exceeds bounded render buffer");
                output.write(buffer,0,n);
            }
            return output.toByteArray();
        }
    }
    /** The Android platform XML parser does not consistently implement
     * Apache/Xerces setFeature URIs. EPUB2 packages may also declare a harmless
     * external OPF DTD. Strip the external declaration rather than causing
     * ParserConfigurationException or allowing network/entity resolution.
     * Reject internal entity subsets and DTD entity declarations explicitly.
     */
    private static org.w3c.dom.Document document(byte[] bytes) throws Exception {
        String xml=new String(bytes,StandardCharsets.UTF_8);
        if(java.util.regex.Pattern.compile("(?is)<!\\s*ENTITY\\b|<!\\s*DOCTYPE[^>]*\\[")
            .matcher(xml).find())throw new IOException("EPUB XML contains unsupported entity declarations");
        xml=xml.replaceAll("(?is)<!\\s*DOCTYPE\\s+[^>]*>","");
        DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setExpandEntityReferences(false);
        javax.xml.parsers.DocumentBuilder parser=f.newDocumentBuilder();
        parser.setEntityResolver((publicId,systemId)->
            new org.xml.sax.InputSource(new java.io.StringReader("")));
        return parser.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }
    private static Element element(Node node){return node instanceof Element?(Element)node:null;}
    private static String field(Element e,String attr){return e==null?"":e.getAttribute(attr);}
    private static String contents(Element root,String name){
        NodeList nodes=root.getElementsByTagNameNS("*",name);
        return nodes.getLength()>0?nodes.item(0).getTextContent().trim():"";
    }
    private static String folder(String name){
        int i=name.lastIndexOf('/');return i<0?"":name.substring(0,i+1);
    }
    private static String normalPath(String from,String href){
        try {
            String hrefPath=href.split("[?#]",2)[0];
            String combined=folder(from)+java.net.URLDecoder.decode(hrefPath,"UTF-8");
            Deque<String> segments=new ArrayDeque<>();
            for(String section:combined.split("/")){
                if(section.isEmpty()||section.equals("."))continue;
                if(section.equals("..")){
                    if(segments.isEmpty())return "";
                    segments.removeLast();
                }else segments.addLast(section);
            }
            return String.join("/",segments);
        }catch(Exception e){return "";}
    }
    /** Read only container.xml and OPF to find the declared cover. This
     * does not open the spine, chapter navigation, or a full-book spool. */
    static String manifestCover(SeekableZip zip) throws IOException {
        try{
            org.w3c.dom.Document container=document(readSmall(zip,"META-INF/container.xml",domReadBudget()));
            NodeList roots=container.getElementsByTagNameNS("*","rootfile");
            if(roots.getLength()==0)return null;
            String opf=field(element(roots.item(0)),"full-path");
            if(opf.isBlank())return null;
            org.w3c.dom.Document packageDoc=document(readSmall(zip,opf,domReadBudget()));
            return manifestCover(packageDoc,opf,name->zip.getEntry(name)!=null);
        }catch(InterruptedIOException interrupted){throw interrupted;}
        catch(Exception malformed){return null;}
    }
    static String manifestCover(org.w3c.dom.Document packageDoc,String opf,java.util.function.Predicate<String> exists){
        Map<String,String> byId=new LinkedHashMap<>();
        NodeList manifest=packageDoc.getElementsByTagNameNS("*","item");
        for(int i=0;i<manifest.getLength();i++){
            Element item=element(manifest.item(i));
            String id=field(item,"id"),href=field(item,"href");
            if(id.isBlank()||href.isBlank())continue;
            String name=normalPath(opf,href);
            if(name.isBlank()||!isRaster(name)||!exists.test(name))continue;
            byId.put(id,name);
            if(Arrays.asList(field(item,"properties").split("\\s+")).contains("cover-image"))return name;
        }
        NodeList meta=packageDoc.getElementsByTagNameNS("*","meta");
        for(int i=0;i<meta.getLength();i++){
            Element item=element(meta.item(i));
            if("cover".equalsIgnoreCase(field(item,"name"))){
                String image=byId.get(field(item,"content"));
                if(image!=null)return image;
            }
        }
        return null;
    }
    @Override public synchronized void close() throws IOException {
        chapterCache.clear();cachedTitleUnits=0;
        try{if(packageIndex!=null)packageIndex.close();}
        finally{try{zip.close();}finally{try{descriptor.close();}
            finally{try{if(tempDescriptor!=null)tempDescriptor.close();}
                finally{try{if(temporary!=null)temporary.delete();}finally{metadataLease.close();}}}}}
    }
}

package com.openlocal.office.core;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.util.*;
import java.util.zip.ZipEntry;

/** The verified OPF spine is authoritative. Container/manifest/spine/NAV
 * are parsed incrementally from exact ZIP members into private metadata
 * rows; resources and navigation labels never become executable content.
 * No document-wide XML DOM, member count, or fixed metadata byte ceiling. */
final class EpubPackageIndex implements Closeable {
    private static final String DC="http://purl.org/dc/elements/1.1/";
    private static final String EPUB="http://www.idpf.org/2007/ops";
    private static final Set<String> PASSIVE=Set.of("text/css","font/ttf","font/otf","font/woff","font/woff2",
        "application/font-woff","application/font-sfnt","application/vnd.ms-opentype","application/x-font-ttf","application/x-font-opentype");
    private final SeekableZip zip;private final SQLiteDatabase db;private final File workspace;
    private String title="",author="",cover,navPath,ncxPath,tocId,coverId,packagePath;
    private boolean fixed,coverDeclared;
    private int count;private long manifestOrd,spineOrd,navOrd,writes;
    record Chapter(String path,String title,boolean fixed,boolean declared){}
    record TitleRow(int ordinal,String title){}
    record ReadingMetadata(String path,String kind){}
    private record Manifest(String path,String media,String properties,String fallback){}
    private EpubPackageIndex(SeekableZip zip,File file)throws IOException{
        this.zip=zip;workspace=file.getParentFile();
        EpubMetadataLease.available(workspace);
        SQLiteDatabase opened=null;
        try{
            opened=SQLiteDatabase.openOrCreateDatabase(file,null);
            opened.execSQL("PRAGMA temp_store=FILE");opened.execSQL("PRAGMA cache_size=-4096");
            opened.execSQL("CREATE TABLE manifest(id TEXT PRIMARY KEY,seq INTEGER NOT NULL,path TEXT NOT NULL,media TEXT NOT NULL,properties TEXT NOT NULL,fallback TEXT NOT NULL)");
            opened.execSQL("CREATE INDEX manifest_path ON manifest(path)");
            opened.execSQL("CREATE TABLE spine(pos INTEGER PRIMARY KEY,idref TEXT NOT NULL,properties TEXT NOT NULL)");
            opened.execSQL("CREATE TABLE labels(path TEXT PRIMARY KEY,title TEXT NOT NULL,folded TEXT NOT NULL,seq INTEGER NOT NULL)");
            opened.execSQL("CREATE TABLE chapters(pos INTEGER PRIMARY KEY,path TEXT NOT NULL,title TEXT NOT NULL,lookup TEXT NOT NULL,fixed INTEGER NOT NULL,declared INTEGER NOT NULL)");
            opened.execSQL("CREATE INDEX chapters_path ON chapters(path,pos)");
            opened.execSQL("CREATE TABLE languages(value TEXT PRIMARY KEY)");
        }catch(RuntimeException failure){if(opened!=null)opened.close();throw new IOException("Cannot create private EPUB package index",failure);}
        db=opened;
    }
    static EpubPackageIndex open(SeekableZip zip,File file)throws Exception{return open(zip,file,true);}
    /** Preview requires the verified package manifest and real cover, but
     * does not need to fetch optional navigation labels or resolve every
     * unrelated spine member unless it actually needs a first text page. */
    static EpubPackageIndex openPreview(SeekableZip zip,File file)throws Exception{return open(zip,file,false);}
    private static EpubPackageIndex open(SeekableZip zip,File file,boolean reader)throws Exception{
        EpubPackageIndex index=new EpubPackageIndex(zip,file);boolean ok=false;
        try{index.parse(reader);ok=true;return index;}finally{if(!ok)index.close();}
    }
    void previewSpine()throws IOException{if(count==0)buildSpine();}
    synchronized String chapterPath(int index){
        if(index<0||index>=count)return null;
        try(Cursor row=db.rawQuery("SELECT path FROM chapters WHERE pos=?",new String[]{Integer.toString(index)})){
            return row.moveToFirst()?row.getString(0):null;
        }
    }
    String title(){return title;}String author(){return author;}String cover(){return cover;}
    List<ReadingMetadata> readingMetadata(){
        // Only package-owned reading metadata, not arbitrary extra archive
        // members or remote URLs. These exact paths were discovered from the
        // verified package and declared navigation inventory.
        ArrayList<ReadingMetadata> result=new ArrayList<>(3);
        if(packagePath!=null)result.add(new ReadingMetadata(packagePath,"opf"));
        if(navPath!=null&&!navPath.equals(packagePath))result.add(new ReadingMetadata(navPath,"xhtml"));
        if(ncxPath!=null&&!ncxPath.equals(navPath)&&!ncxPath.equals(packagePath))result.add(new ReadingMetadata(ncxPath,"ncx"));
        return List.copyOf(result);
    }
    boolean coverDeclared(){return coverDeclared;}
    int count(){return count;}
    synchronized List<String> languages(){
        ArrayList<String> result=new ArrayList<>();
        try(Cursor row=db.rawQuery("SELECT value FROM languages ORDER BY rowid",null)){while(row.moveToNext())result.add(row.getString(0));}
        return result;
    }
    synchronized Chapter chapter(int index){
        if(index<0||index>=count)return null;
        try(Cursor c=db.rawQuery("SELECT path,substr(title,1,8192),length(title),fixed,declared FROM chapters WHERE pos=?",new String[]{Integer.toString(index)})){
            if(!c.moveToFirst())return null;
            String path=c.getString(0),part=c.getString(1);long units=c.getLong(2);boolean fixed=c.getInt(3)!=0,declared=c.getInt(4)!=0;
            if(units<=8192)return new Chapter(path,part,fixed,declared);
            // Android CursorWindow need not materialize an unusually long
            // authored label in one row. Recover actual code-point slices.
            StringBuilder title=new StringBuilder(part);
            for(long at=8192;at<units;at+=8192){
                EpubMetadataLease.active();
                try(Cursor tail=db.rawQuery("SELECT substr(title,?,8192) FROM chapters WHERE pos=?",
                    new String[]{Long.toString(at+1),Integer.toString(index)})){
                    if(!tail.moveToFirst())throw new IOException("EPUB chapter title changed");append(title,tail.getString(0));
                }
            }
            return new Chapter(path,title.toString(),fixed,declared);
        }catch(IOException unavailable){throw new java.io.UncheckedIOException(unavailable);}
    }
    synchronized String displayTitle(int index){
        try(Cursor row=db.rawQuery("SELECT substr(title,1,321),length(title)>321 FROM chapters WHERE pos=?",new String[]{Integer.toString(index)})){
            return row.moveToFirst()?row.getString(0)+(row.getInt(1)!=0?"…":""):"";
        }
    }
    /** Bounded contents search preserves the established filename-search
     * semantics (literal or all distinct words), ordered by true spine. */
    synchronized List<TitleRow> titles(String query,int after,int limit,android.os.CancellationSignal signal){
        if(after< -1||limit<1||limit>256)throw new IllegalArgumentException("Invalid EPUB contents page");
        String term=FgFilenameSearch.needle(query);
        ArrayList<String> args=new ArrayList<>();args.add(Integer.toString(after));
        String filter=term.isEmpty()?"":" AND "+FgFilenameSearch.matchFolded("lookup",term,args);
        args.add(Integer.toString(limit));ArrayList<TitleRow> rows=new ArrayList<>(limit);
        try(Cursor c=db.rawQuery("SELECT pos,substr(title,1,321),length(title)>321 FROM chapters WHERE pos>?"+filter+
            " ORDER BY pos LIMIT ?",args.toArray(new String[0]),signal)){
            while(c.moveToNext()){if(signal!=null)signal.throwIfCanceled();rows.add(new TitleRow(c.getInt(0),c.getString(1)+(c.getInt(2)!=0?"…":"")));}
        }
        return rows;
    }
    synchronized int indexOf(String path){
        try(Cursor c=db.rawQuery("SELECT pos FROM chapters WHERE path=? ORDER BY pos LIMIT 1",new String[]{path})){return c.moveToFirst()?c.getInt(0):-1;}
    }
    synchronized String passiveMime(String path){
        try(Cursor c=db.rawQuery("SELECT media FROM manifest WHERE path=? ORDER BY seq",new String[]{path})){
            while(c.moveToNext()){String media=c.getString(0);if(PASSIVE.contains(media))return media;}return null;
        }
    }
    private void write()throws IOException{
        EpubMetadataLease.active();if((++writes&511)==0)EpubMetadataLease.available(workspace);
    }
    private static String attr(XmlPullParser p,String key){String v=p.getAttributeValue(null,key);return v==null?"":v;}
    private static boolean token(String tokens,String term){return Arrays.asList(tokens.trim().split("\\s+")).contains(term);}
    private static String resolve(String from,String href)throws IOException{
        String raw=href.split("[?#]",2)[0];if(raw.isBlank())return from;
        // URI path escapes do not use form URL encoding: literal '+' stays '+'.
        String decoded=Uri.decode(raw);
        if(decoded.startsWith("/")||decoded.contains("\\")||decoded.indexOf(0)>=0||
            decoded.matches("(?s)^[A-Za-z][A-Za-z0-9+.-]*:.*"))return "";
        String base=from.lastIndexOf('/')<0?"":from.substring(0,from.lastIndexOf('/')+1);
        Deque<String> parts=new ArrayDeque<>();
        for(String part:(base+decoded).split("/",-1)){
            if(part.isEmpty()||part.equals("."))continue;
            if(part.equals("..")){if(parts.isEmpty())return "";parts.removeLast();}else parts.addLast(part);
        }
        return String.join("/",parts);
    }
    private static boolean readable(Manifest m){
        if(m==null||m.path().isBlank())return false;
        String path=m.path().toLowerCase(Locale.ROOT);
        return (m.media().equals("application/xhtml+xml")||m.media().equals("text/html")||path.endsWith(".xhtml")||path.endsWith(".html")||path.endsWith(".htm"));
    }
    private static boolean raster(String path){
        String lower=path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png")||lower.endsWith(".jpg")||lower.endsWith(".jpeg")||lower.endsWith(".webp")||
            lower.endsWith(".gif")||lower.endsWith(".avif")||lower.endsWith(".bmp");
    }
    @FunctionalInterface private interface Event { void visit(XmlPullParser parser,int event)throws Exception; }
    private void xml(String path,Event callback)throws Exception{
        ZipEntry entry=zip.getEntry(path);
        if(entry==null||entry.isDirectory())throw new IOException("Missing EPUB package resource: "+path);
        try(InputStream input=zip.verifiedMember(entry)){
            XmlPullParser parser=Xml.newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
            parser.setInput(input,null);
            for(int event=parser.getEventType();event!=XmlPullParser.END_DOCUMENT;event=parser.nextToken()){
                EpubMetadataLease.active();
                // EPUB2 can declare an external DTD, but it is never resolved.
                // Internal subsets/entity declarations are explicitly unsupported.
                if(event==XmlPullParser.DOCDECL){
                    String declaration=parser.getText();
                    if(declaration==null||declaration.contains("[")||declaration.toUpperCase(Locale.ROOT).contains("ENTITY"))
                        throw new IOException("EPUB XML contains unsupported entity declarations");
                }else if(event==XmlPullParser.ENTITY_REF&&parser.getText()==null)
                    throw new IOException("EPUB XML contains an unresolved entity");
                else callback.visit(parser,event);
            }
            byte[] tail=new byte[65536];while(input.read(tail)!=-1)EpubMetadataLease.active();
        }
    }
    private static boolean text(int event){return event==XmlPullParser.TEXT||event==XmlPullParser.CDSECT||
        event==XmlPullParser.ENTITY_REF||event==XmlPullParser.IGNORABLE_WHITESPACE;}
    /** A single individual label must fit a real String/Android cursor.
     * The number/total size of labels is disk-bounded, never a fixed title cap. */
    private static void append(StringBuilder out,String part)throws IOException{
        if(part==null)return;
        Runtime vm=Runtime.getRuntime();long free=Math.max(0,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()));
        long length=(long)out.length()+part.length();
        if(length>Integer.MAX_VALUE-8L||length*6>free)throw new IOException("EPUB metadata field exceeds available working memory");
        out.append(part);
    }
    private void parse(boolean reader)throws Exception{
        String[] opf={null};
        xml("META-INF/container.xml",(p,event)->{
            if(event==XmlPullParser.START_TAG&&"rootfile".equals(p.getName())&&opf[0]==null){
                String path=resolve("",attr(p,"full-path"));if(!path.isBlank())opf[0]=path;
            }
        });
        if(opf[0]==null)throw new IOException("EPUB is missing its package description");
        packagePath=opf[0];
        db.beginTransactionNonExclusive();
        try{
            xml(opf[0],new Event(){
                int metadata=-1,manifest=-1,spine=-1,capture=-1;String captureKind;StringBuilder value;
                boolean packageRoot;
                @Override public void visit(XmlPullParser p,int event)throws Exception{
                    int depth=p.getDepth();String name=p.getName();
                    if(event==XmlPullParser.START_TAG){
                        if(depth==1){if(!"package".equals(name))throw new IOException("Invalid EPUB package root");packageRoot=true;}
                        if(depth==2&&"metadata".equals(name))metadata=depth;
                        else if(depth==2&&"manifest".equals(name))manifest=depth;
                        else if(depth==2&&"spine".equals(name)){spine=depth;tocId=attr(p,"toc");}
                        else if(metadata>0&&depth==metadata+1){
                            if("meta".equals(name)&&"cover".equalsIgnoreCase(attr(p,"name")))coverId=attr(p,"content");
                            if(reader&&(("title".equals(name)&&title.isEmpty())||("creator".equals(name)&&author.isEmpty())||
                                ("language".equals(name)&&DC.equals(p.getNamespace())))||
                                ("meta".equals(name)&&"rendition:layout".equals(attr(p,"property")))){
                                capture=depth;captureKind=name;value=new StringBuilder();
                            }
                        }else if(manifest>0&&depth==manifest+1&&"item".equals(name)){
                            String id=attr(p,"id"),href=attr(p,"href");
                            if(id.isBlank()||href.isBlank())throw new IOException("Invalid EPUB manifest item");
                            String path=resolve(opf[0],href),media=attr(p,"media-type").trim().toLowerCase(Locale.ROOT),
                                properties=attr(p,"properties"),fallback=attr(p,"fallback");
                            // Keep unresolved/external declarations explicitly; a
                            // spine referencing them cannot fabricate a chapter.
                            write();db.execSQL("INSERT INTO manifest(id,seq,path,media,properties,fallback) VALUES(?,?,?,?,?,?)",
                                new Object[]{id,manifestOrd++,path,media,properties,fallback});
                            if(!path.isBlank()&&token(properties,"nav")){if(navPath!=null&&!navPath.equals(path))throw new IOException("Multiple EPUB navigation documents");navPath=path;}
                            if(!path.isBlank()&&media.equals("application/x-dtbncx+xml")&&ncxPath==null)ncxPath=path;
                        }else if(spine>0&&depth==spine+1&&"itemref".equals(name)){
                            String id=attr(p,"idref");if(id.isBlank())throw new IOException("Invalid EPUB spine item");
                            write();db.execSQL("INSERT INTO spine(pos,idref,properties) VALUES(?,?,?)",
                                new Object[]{spineOrd++,id,attr(p,"properties")});
                        }
                    }else if(text(event)&&capture>0)append(value,p.getText());
                    else if(event==XmlPullParser.END_TAG){
                        if(depth==capture){
                            String found=value.toString().trim();
                            if("title".equals(captureKind))title=found;
                            else if("creator".equals(captureKind))author=found;
                            else if("language".equals(captureKind)&&!found.isEmpty())db.execSQL("INSERT OR IGNORE INTO languages(value) VALUES(?)",new Object[]{found});
                            else if("meta".equals(captureKind)&&found.equals("pre-paginated"))fixed=true;
                            capture=-1;value=null;
                        }
                        if(depth==metadata)metadata=-1;if(depth==manifest)manifest=-1;if(depth==spine)spine=-1;
                    }
                }
            });
            if(spineOrd<1||manifestOrd<1)throw new IOException("EPUB package lacks a manifest or spine");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        if(tocId!=null&&!tocId.isBlank()){Manifest toc=manifest(tocId);if(toc!=null&&toc.media().equals("application/x-dtbncx+xml"))ncxPath=toc.path();}
        covers();
        if(reader){
            if(navPath!=null)navigation(navPath,false);
            if(ncxPath!=null&&!ncxPath.isBlank()&&labelCount()==0)navigation(ncxPath,true);
            buildSpine();
        }
    }
    private Manifest manifest(String id){
        try(Cursor row=db.rawQuery("SELECT path,media,properties,fallback FROM manifest WHERE id=?",new String[]{id})){
            return row.moveToFirst()?new Manifest(row.getString(0),row.getString(1),row.getString(2),row.getString(3)):null;
        }
    }
    private void covers()throws IOException{
        try(Cursor row=db.rawQuery("SELECT path,properties FROM manifest ORDER BY seq",null)){
            while(row.moveToNext()){
                EpubMetadataLease.active();String path=row.getString(0);
                if(token(row.getString(1),"cover-image")){
                    coverDeclared=true;
                    if(raster(path)&&zip.getEntry(path)!=null){cover=path;return;}
                }
            }
        }
        if(coverId!=null&&!coverId.isBlank()){
            coverDeclared=true;
            Manifest m=manifest(coverId);if(m!=null&&raster(m.path())&&zip.getEntry(m.path())!=null)cover=m.path();
        }
    }
    private long labelCount(){try(Cursor c=db.rawQuery("SELECT count(*) FROM labels",null)){c.moveToFirst();return c.getLong(0);}}
    private void label(String path,String value,long order)throws IOException{
        if(path.isBlank()||value.isBlank())return;
        String title=value.trim();write();
        db.execSQL("INSERT INTO labels(path,title,folded,seq) VALUES(?,?,?,?) ON CONFLICT(path) DO UPDATE SET "+
            "title=excluded.title,folded=excluded.folded,seq=excluded.seq WHERE excluded.seq<labels.seq",
            new Object[]{path,title,FgFilenameSearch.needle(title),order});
    }
    private void navigation(String path,boolean ncx)throws Exception{
        db.beginTransactionNonExclusive();
        try{
            if(ncx)parseNcx(path);else parseNav(path);
            db.setTransactionSuccessful();
        }catch(InterruptedIOException interrupted){throw interrupted;}
        catch(android.database.sqlite.SQLiteException storage){throw storage;}
        catch(Exception malformed){
            // Invalid optional navigation does not erase the actual spine.
            // No partial/corrupt labels are promoted.
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("EPUB navigation cancelled");
            if(malformed instanceof IOException&&malformed.getMessage()!=null&&malformed.getMessage().contains("temporary phone space"))throw malformed;
        }finally{db.endTransaction();}
    }
    private void parseNav(String path)throws Exception{
        xml(path,new Event(){
            int toc=-1,anchor=-1;String target;StringBuilder label;long ordinal;
            @Override public void visit(XmlPullParser p,int event)throws Exception{
                int depth=p.getDepth();String name=p.getName();
                if(event==XmlPullParser.START_TAG){
                    String type=p.getAttributeValue(EPUB,"type");
                    if("nav".equals(name)&&(type!=null&&token(type,"toc")||token(attr(p,"role"),"doc-toc")))toc=depth;
                    if(toc>0&&"a".equals(name)&&anchor<0){anchor=depth;target=resolve(path,attr(p,"href"));label=new StringBuilder();ordinal=navOrd++;}
                }else if(text(event)&&anchor>0)append(label,p.getText());
                else if(event==XmlPullParser.END_TAG){
                    if(depth==anchor){label(target,label.toString(),ordinal);anchor=-1;}
                    if(depth==toc)toc=-1;
                }
            }
        });
    }
    private static final class Point{
        final int depth;final long order;String target="",value="";int label=-1,text=-1;StringBuilder pending;
        Point(int depth,long order){this.depth=depth;this.order=order;}
    }
    private void parseNcx(String path)throws Exception{
        ArrayDeque<Point> points=new ArrayDeque<>();
        xml(path,(p,event)->{
            int depth=p.getDepth();String name=p.getName();
            if(event==XmlPullParser.START_TAG&&"navPoint".equals(name)){points.push(new Point(depth,navOrd++));return;}
            if(points.isEmpty())return;Point point=points.peek();
            if(event==XmlPullParser.START_TAG){
                if(depth==point.depth+1&&"content".equals(name))point.target=resolve(path,attr(p,"src"));
                if(depth==point.depth+1&&"navLabel".equals(name))point.label=depth;
                if(point.label>0&&point.text<0&&"text".equals(name)){point.text=depth;point.pending=new StringBuilder();}
            }else if(text(event)&&point.text>0)append(point.pending,p.getText());
            else if(event==XmlPullParser.END_TAG){
                if(depth==point.text){if(point.value.isEmpty())point.value=point.pending.toString();point.text=-1;}
                if(depth==point.label)point.label=-1;
                if(depth==point.depth){label(point.target,point.value,point.order);points.pop();}
            }
        });
    }
    private void buildSpine()throws IOException{
        // Resolve one declared idref at a time; even a huge spine never
        // materializes in a Java list. Fallback chains must reach an actual
        // supported local member rather than silently dropping a section.
        db.beginTransactionNonExclusive();
        try(Cursor row=db.rawQuery("SELECT pos,idref,properties FROM spine ORDER BY pos",null)){
            while(row.moveToNext()){
                write();String id=row.getString(1),properties=row.getString(2);
                Set<String> seen=new HashSet<>();Manifest m;
                do{
                    if(id.isBlank()||!seen.add(id))throw new IOException("Unresolved or cyclic EPUB spine resource");
                    m=manifest(id);
                    if(m==null)throw new IOException("EPUB spine refers to a missing manifest ID");
                    if(readable(m)&&zip.getEntry(m.path())!=null)break;
                    id=m.fallback();
                }while(true);
                if(count==Integer.MAX_VALUE)throw new IOException("EPUB chapter count exceeds reader address space");
                boolean localFixed=token(properties,"rendition:layout-pre-paginated")||fixed&&!token(properties,"rendition:layout-reflowable");
                String fallback="Chapter "+(count+1),prefix=(count+1)+" · ";
                db.execSQL("INSERT INTO chapters(pos,path,title,lookup,fixed,declared) "+
                    "VALUES(?,?,COALESCE((SELECT title FROM labels WHERE path=?),?),"+
                    "?||COALESCE((SELECT folded FROM labels WHERE path=?),?),?,EXISTS(SELECT 1 FROM labels WHERE path=?))",
                    new Object[]{count,m.path(),m.path(),fallback,FgFilenameSearch.fold(prefix),m.path(),FgFilenameSearch.needle(fallback),
                        localFixed?1:0,m.path()});count++;
            }
            if(count<1)throw new IOException("EPUB contains no readable spine chapters");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    @Override public synchronized void close(){db.close();}
}

package com.asterion.nexus;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.os.ParcelFileDescriptor;
import android.util.LruCache;
import com.openlocal.office.core.SeekableXml;
import com.openlocal.office.core.SeekableZip;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.nio.charset.*;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.*;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;

/** A bounded working projection of the selected original. No workbook-sized
 * Java array/DOM, no cell-population limit and no permanent local original.
 * Every XML member used by the projection is streamed to its full CRC and
 * length; CSV is parsed strictly through EOF. Cells/pages live on private
 * temporary SQLite storage, not in Java collections. */
public final class NexusSpreadsheetStream implements NexusSpreadsheetReading {
    private static final int ROW_BLOCK=24,COL_BLOCK=12;
    private static final long XLSX_ROWS=1_048_576L,XLSX_COLS=16_384L;
    private static final String REL="http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String STRICT_REL="http://purl.oclc.org/ooxml/officeDocument/relationships";
    private final File directory;
    private final Scratch scratch;
    private final SQLiteDatabase db;
    private SQLiteStatement cells,blocks,strings,sheets,pages;
    private boolean closed,transaction;
    private long writes;
    private int count,sheetCount;
    private final LruCache<Long,String> sharedCache=new LruCache<Long,String>(512*1024){
        @Override protected int sizeOf(Long key,String value){return 48+2*value.length();}
    };
    private NexusSpreadsheetStream(Context c)throws IOException{
        scratch=new Scratch(c,"spreadsheet-sessions");directory=scratch.directory;SQLiteDatabase opened=null;
        try{
            available(directory);opened=SQLiteDatabase.openOrCreateDatabase(new File(directory,"projection.sqlite"),null);
            opened.execSQL("PRAGMA temp_store=FILE");opened.execSQL("PRAGMA cache_size=-4096");
            opened.execSQL("CREATE TABLE sheet(s INTEGER PRIMARY KEY,name TEXT NOT NULL)");
            opened.execSQL("CREATE TABLE cell(s INTEGER,r INTEGER,c INTEGER,txt TEXT NOT NULL,f TEXT NOT NULL,PRIMARY KEY(s,r,c)) WITHOUT ROWID");
            opened.execSQL("CREATE TABLE block(s INTEGER,rb INTEGER,cb INTEGER,chars INTEGER NOT NULL,PRIMARY KEY(s,rb,cb)) WITHOUT ROWID");
            opened.execSQL("CREATE TABLE shared(i INTEGER PRIMARY KEY,txt TEXT NOT NULL)");
            opened.execSQL("CREATE TABLE page(id INTEGER PRIMARY KEY,s INTEGER,r0 INTEGER,r1 INTEGER,c0 INTEGER,c1 INTEGER)");
            cells=opened.compileStatement("INSERT INTO cell(s,r,c,txt,f) VALUES(?,?,?,?,?)");
            blocks=opened.compileStatement("INSERT INTO block(s,rb,cb,chars) VALUES(?,?,?,?) ON CONFLICT(s,rb,cb) DO UPDATE SET chars=chars+excluded.chars");
            strings=opened.compileStatement("INSERT INTO shared(i,txt) VALUES(?,?)");
            sheets=opened.compileStatement("INSERT INTO sheet(s,name) VALUES(?,?)");
            pages=opened.compileStatement("INSERT INTO page(s,r0,r1,c0,c1) VALUES(?,?,?,?,?)");
        }catch(Exception e){if(opened!=null)opened.close();scratch.close();throw new IOException("Could not open private spreadsheet storage",e);}
        db=opened;
    }
    /** Shared private reader scratch lease; the caller owns only the
     * temporary projection, never a permanent original or Library pin. */
    static final class Scratch implements Closeable {
        final File directory;private final File leaseFile;private final RandomAccessFile lease;private final FileLock lock;
        Scratch(Context c,String family)throws IOException{
            File base=new File(c.getCacheDir(),family).getCanonicalFile();if(!base.isDirectory()&&!base.mkdirs())throw new IOException("Cannot create a private reader workspace");
            sweep(base);String label="sheet-"+UUID.randomUUID();directory=new File(base,label);leaseFile=new File(base,label+".hold");
            RandomAccessFile handle=null;FileLock held=null;
            try{
                if(!leaseFile.createNewFile())throw new IOException("Cannot enroll reader lease");handle=new RandomAccessFile(leaseFile,"rw");held=handle.getChannel().lock();
                // No directory is visible to recovery until its exclusive lease exists.
                if(!directory.mkdir())throw new IOException("Cannot create reader session");available(directory);
            }catch(IOException|RuntimeException e){if(held!=null)held.release();if(handle!=null)handle.close();discard(directory);leaseFile.delete();throw e;}
            lease=handle;lock=held;
        }
        @Override public void close()throws IOException{
            try{discard(directory);if(!directory.exists())leaseFile.delete();}finally{try{lock.release();}finally{lease.close();}}
        }
    }
    /** Reclaim only unlocked interrupted scratch leases, not live readers. */
    static void recoverScratch(Context context,String family){
        sweep(new File(context.getCacheDir(),family));
    }
    private static void sweep(File base){
        File[] entries=base.listFiles();if(entries==null)return;
        for(File d:entries){if(!d.getName().matches("sheet-[0-9a-f-]{36}")||!Files.isDirectory(d.toPath(),LinkOption.NOFOLLOW_LINKS))continue;
            File f=new File(base,d.getName()+".hold");if(!Files.isRegularFile(f.toPath(),LinkOption.NOFOLLOW_LINKS))continue;
            try(RandomAccessFile h=new RandomAccessFile(f,"rw")){
                try(FileLock held=h.getChannel().tryLock()){if(held!=null){discard(d);if(!d.exists())f.delete();}}
            }catch(OverlappingFileLockException|IOException ignored){}
        }
    }
    private static void discard(File d){
        File[] files=d.listFiles();if(files!=null)for(File f:files){if(Files.isRegularFile(f.toPath(),LinkOption.NOFOLLOW_LINKS))f.delete();}
        d.delete();
    }
    static void active()throws InterruptedIOException{if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Reader cancelled");}
    static void available(File directory)throws IOException{
        active();long free=directory.getUsableSpace();long reserve=Math.max(64L<<20,free/20);
        if(free<=reserve)throw new IOException("Not enough temporary phone space to inspect this document; close other work and retry");
    }
    private void begin(){db.beginTransaction();transaction=true;}
    private void flush()throws IOException{
        active();if(++writes%512!=0)return;db.setTransactionSuccessful();db.endTransaction();transaction=false;available(directory);begin();
    }
    private int sheet(String name)throws IOException {
        active();int n=Math.addExact(sheetCount,1);sheets.bindLong(1,n);sheets.bindString(2,name);sheets.executeInsert();sheetCount=n;flush();return n;
    }
    private void put(int sheet,long row,long col,String value,String formula)throws IOException {
        active();if(row<1||col<1)throw new IOException("Invalid spreadsheet coordinate");
        cells.bindLong(1,sheet);cells.bindLong(2,row);cells.bindLong(3,col);cells.bindString(4,value);cells.bindString(5,formula);cells.executeInsert();
        blocks.bindLong(1,sheet);blocks.bindLong(2,(row-1)/ROW_BLOCK);blocks.bindLong(3,(col-1)/COL_BLOCK);blocks.bindLong(4,value.length()+(long)formula.length());blocks.executeInsert();flush();
    }
    private String shared(long i)throws IOException{
        String hit=sharedCache.get(i);if(hit!=null)return hit;
        try(Cursor c=db.rawQuery("SELECT txt FROM shared WHERE i=?",new String[]{Long.toString(i)})){
            if(!c.moveToFirst())throw new IOException("Invalid shared string index");String text=c.getString(0);sharedCache.put(i,text);return text;
        }
    }
    public interface StreamSource { InputStream open() throws IOException; }
    /** Prefer the exact seekable original. A provider with a genuinely
     * streaming-only descriptor can use a temporary, checked spool that is
     * removed immediately after projection; never an offline Library copy. */
    public static NexusSpreadsheetStream workbook(Context c,ParcelFileDescriptor descriptor,long expected,StreamSource fallback)throws Exception{
        NexusSpreadsheetStream result;
        try{result=new NexusSpreadsheetStream(c);}catch(Exception e){if(descriptor!=null)descriptor.close();throw e;}
        boolean ok=false;
        try{withZip(result.scratch,descriptor,expected,fallback,zip->{result.begin();result.load(zip);result.finish();});ok=true;return result;}
        finally{if(!ok)result.close();}
    }
    interface ZipConsumer{void read(SeekableZip zip)throws Exception;}
    record SelectedArchive(ParcelFileDescriptor descriptor,long expected,File temporary){}
    static SelectedArchive seekableArchive(Scratch scratch,ParcelFileDescriptor descriptor,long expected,StreamSource fallback)throws IOException{
        ParcelFileDescriptor selected=descriptor;
        if(selected!=null){try{android.system.Os.lseek(selected.getFileDescriptor(),0,android.system.OsConstants.SEEK_END);}
            catch(android.system.ErrnoException nonseekable){selected.close();selected=null;}}
        if(selected!=null)return new SelectedArchive(selected,expected,null);
        File temporary=new File(scratch.directory,"source.archive");long received=0;
        boolean ok=false;
        try{
            try(InputStream input=fallback.open();FileOutputStream output=new FileOutputStream(temporary)){
                if(input==null)throw new FileNotFoundException("Selected document unavailable");byte[] bytes=new byte[65536];long checked=0;
                for(int n;(n=input.read(bytes))!=-1;){active();if(n<=0)throw new EOFException("Incomplete archive stream");
                    received=Math.addExact(received,n);if(expected>=0&&received>expected)throw new IOException("Selected document extent changed");
                    if(received-checked>=(1L<<20)){available(scratch.directory);checked=received;}output.write(bytes,0,n);}
                if(expected>=0&&received!=expected)throw new EOFException("Document stream truncated");output.getFD().sync();
            }
            selected=ParcelFileDescriptor.open(temporary,ParcelFileDescriptor.MODE_READ_ONLY);ok=true;return new SelectedArchive(selected,received,temporary);
        }finally{if(!ok)temporary.delete();}
    }
    static void withZip(Scratch scratch,ParcelFileDescriptor descriptor,long expected,StreamSource fallback,ZipConsumer consumer)throws Exception{
        SelectedArchive selected=seekableArchive(scratch,descriptor,expected,fallback);
        try(ParcelFileDescriptor original=selected.descriptor();SeekableZip zip=new SeekableZip(original)){
            if(selected.expected()>=0&&zip.size()!=selected.expected())throw new EOFException("Selected document extent changed");consumer.read(zip);
        }finally{if(selected.temporary()!=null&&!selected.temporary().delete())throw new IOException("Could not release temporary original");}
    }
    /** Takes ownership of the selected stream. Strict decoding and byte
     * census complete before a page can be shown as an original. */
    public static NexusSpreadsheetStream csv(Context c,InputStream input,long expected)throws Exception{
        if(input==null)throw new FileNotFoundException("Selected CSV unavailable");
        try(InputStream original=input){
            NexusSpreadsheetStream result=new NexusSpreadsheetStream(c);boolean ok=false;
            try{result.begin();result.csvRows(original,expected);result.finish();ok=true;return result;}finally{if(!ok)result.close();}
        }
    }
    /** Actual file-backed BIFF spreadsheet through the same coordinate
     * journal as XLSX/CSV. The staged selected original is removed as soon
     * as the complete grid projection has been verified. */
    public static NexusSpreadsheetStream xls(Context c,StreamSource source,long expected,String sha,String md5)throws Exception{
        NexusSpreadsheetStream result=new NexusSpreadsheetStream(c);boolean ok=false;
        File original=new File(result.directory,"source.xls");
        try{
            try{
                java.security.MessageDigest sha256=sha==null?null:java.security.MessageDigest.getInstance("SHA-256");
                java.security.MessageDigest md=md5==null?null:java.security.MessageDigest.getInstance("MD5");
                long received=0L,checked=0L;
                try(InputStream input=source.open();FileOutputStream output=new FileOutputStream(original)){
                    if(input==null)throw new FileNotFoundException("Selected legacy worksheet unavailable");
                    byte[] data=new byte[65536];
                    for(int n;(n=input.read(data))!=-1;){active();if(n<=0)throw new EOFException("Incomplete legacy worksheet stream");
                        received=Math.addExact(received,n);
                        if(expected>=0&&received>expected)throw new IOException("Selected legacy worksheet extent changed");
                        if(received-checked>=(1L<<20)){available(result.directory);checked=received;}
                        if(sha256!=null)sha256.update(data,0,n);if(md!=null)md.update(data,0,n);output.write(data,0,n);
                    }
                    if(received<=0||(expected>=0&&received!=expected))throw new EOFException("Selected legacy worksheet extent changed");
                    if(sha256!=null&&!digestHex(sha256.digest()).equalsIgnoreCase(sha)||md!=null&&!digestHex(md.digest()).equalsIgnoreCase(md5))
                        throw new IOException("Selected legacy worksheet checksum changed");
                    output.getFD().sync();
                }
                result.projectLegacy(original);
            }finally{if(original.exists()&&!original.delete())throw new IOException("Could not release temporary legacy worksheet original");}
            ok=true;return result;
        }finally{if(!ok)result.close();}
    }
    /** The caller already holds and independently verifies an exact local
     * processing file; avoid staging that original again for internal index. */
    static NexusSpreadsheetStream xlsFile(Context c,File original)throws Exception{
        NexusSpreadsheetStream result=new NexusSpreadsheetStream(c);boolean ok=false;
        try{result.projectLegacy(original);ok=true;return result;}finally{if(!ok)result.close();}
    }
    private static String digestHex(byte[] bytes){
        StringBuilder text=new StringBuilder(bytes.length*2);
        for(byte b:bytes){int v=b&255;text.append(Character.forDigit(v>>>4,16)).append(Character.forDigit(v&15,16));}
        return text.toString();
    }
    private void projectLegacy(File original)throws Exception{
        begin();com.openlocal.office.core.LegacyOfficeReader.projectSpreadsheet(original,new com.openlocal.office.core.LegacyOfficeReader.SpreadsheetSink(){
            private int current;
            @Override public void sheet(String name)throws IOException{current=NexusSpreadsheetStream.this.sheet(name);}
            @Override public void cell(int row,int column,String value,String formula)throws IOException{
                if(current<1)throw new IOException("Legacy worksheet cell precedes its sheet");
                put(current,row,column,value,formula);
            }
        });finish();
    }
    private void finish()throws IOException{
        active();if(sheetCount==0)throw new IOException("No supported worksheet");
        db.execSQL("INSERT OR IGNORE INTO block SELECT s,0,0,0 FROM sheet WHERE NOT EXISTS(SELECT 1 FROM block WHERE block.s=sheet.s)");
        // Store occupied bounds once, then split only unusually text-heavy
        // blocks into smaller display windows. This is pagination, not a
        // cap on cell count, original size or total content.
        db.execSQL("CREATE TABLE bounds AS SELECT s,MAX(r) AS lastrow,MAX(c) AS lastcol FROM cell GROUP BY s");
        db.execSQL("CREATE UNIQUE INDEX bounds_sheet ON bounds(s)");
        Runtime vm=Runtime.getRuntime();long free=Math.max(0,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()));
        long pageChars=Math.max(1,Math.min(512L*1024,free/24));
        try(Cursor c=db.rawQuery("SELECT b.s,b.rb,b.cb,b.chars,COALESCE(bounds.lastrow,1),COALESCE(bounds.lastcol,1) FROM block b LEFT JOIN bounds ON bounds.s=b.s ORDER BY b.s,b.rb,b.cb",null)){
            while(c.moveToNext()){
                active();long r=Math.addExact(Math.multiplyExact(c.getLong(1),ROW_BLOCK),1),col=Math.addExact(Math.multiplyExact(c.getLong(2),COL_BLOCK),1);
                addPage(c.getInt(0),r,Math.min(c.getLong(4),Math.addExact(r,ROW_BLOCK-1)),col,
                    Math.min(c.getLong(5),Math.addExact(col,COL_BLOCK-1)),c.getLong(3),pageChars);
            }
        }
        db.execSQL("CREATE INDEX page_coordinate ON page(s,r0,c0)");
        try(Cursor c=db.rawQuery("SELECT COUNT(*) FROM page",null)){c.moveToFirst();long n=c.getLong(0);if(n<1||n>Integer.MAX_VALUE)throw new IOException("Spreadsheet page count exceeds this reader's address space");count=(int)n;}
        db.setTransactionSuccessful();db.endTransaction();transaction=false;sharedCache.evictAll();available(directory);
    }
    private long chars(int sheet,long r0,long r1,long c0,long c1)throws IOException{
        active();try(Cursor c=db.rawQuery("SELECT COALESCE(SUM(length(txt)+length(f)),0) FROM cell WHERE s=? AND r BETWEEN ? AND ? AND c BETWEEN ? AND ?",
            new String[]{Integer.toString(sheet),Long.toString(r0),Long.toString(r1),Long.toString(c0),Long.toString(c1)})){
            if(!c.moveToFirst())throw new IOException("Cannot measure spreadsheet page");return c.getLong(0);
        }
    }
    private void addPage(int sheet,long r0,long r1,long c0,long c1,long chars,long target)throws IOException{
        active();if(chars>target&&(r1>r0||c1>c0)){
            if(r1-r0>=c1-c0&&r1>r0){long mid=r0+(r1-r0)/2;addPage(sheet,r0,mid,c0,c1,chars(sheet,r0,mid,c0,c1),target);addPage(sheet,mid+1,r1,c0,c1,chars(sheet,mid+1,r1,c0,c1),target);}
            else{long mid=c0+(c1-c0)/2;addPage(sheet,r0,r1,c0,mid,chars(sheet,r0,r1,c0,mid),target);addPage(sheet,r0,r1,mid+1,c1,chars(sheet,r0,r1,mid+1,c1),target);}return;
        }
        if(chars>target){Runtime vm=Runtime.getRuntime();long free=Math.max(0,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()));if(chars>free/16)throw new IOException("A single spreadsheet cell exceeds available reader memory");}
        pages.bindLong(1,sheet);pages.bindLong(2,r0);pages.bindLong(3,r1);pages.bindLong(4,c0);pages.bindLong(5,c1);pages.executeInsert();
        if(++writes%512==0)available(directory);
    }
    private static String attr(XmlPullParser p,String key){return p.getAttributeValue(null,key);}
    private static long integer(String raw,long fallback,long max)throws IOException{
        if(raw==null)return fallback;try{long n=Long.parseLong(raw);if(n<0||n>max)throw new NumberFormatException();return n;}
        catch(NumberFormatException e){throw new IOException("Invalid workbook index",e);}
    }
    private static long[] coordinate(String raw)throws IOException{
        if(!raw.matches("[A-Z]{1,3}[1-9][0-9]{0,6}"))throw new IOException("Invalid workbook coordinate");
        int i=0;long col=0;while(i<raw.length()&&raw.charAt(i)>='A'&&raw.charAt(i)<='Z')col=col*26+raw.charAt(i++)-'A'+1;
        long row=integer(raw.substring(i),-1,XLSX_ROWS);if(col>XLSX_COLS||row<1)throw new IOException("Workbook coordinate exceeds XLSX limits");return new long[]{row,col};
    }
    private static final class Census extends FilterInputStream{
        long size;final long limit;final CRC32 crc=new CRC32();Census(InputStream in,long limit){super(in);this.limit=limit;}
        private void consumed(long n)throws IOException{size=Math.addExact(size,n);if(limit>=0&&size>limit)throw new IOException("Selected document exceeds its declared extent");}
        @Override public int read()throws IOException{active();int n=in.read();if(n>=0){consumed(1);crc.update(n);}return n;}
        @Override public int read(byte[] b,int off,int len)throws IOException{active();int n=in.read(b,off,len);if(n>0){consumed(n);crc.update(b,off,n);}return n;}
        @Override public long skip(long n)throws IOException{if(n<=0)return 0;byte[] b=new byte[(int)Math.min(n,32768L)];long skipped=0;while(skipped<n){int got=read(b,0,(int)Math.min(b.length,n-skipped));if(got<=0)break;skipped+=got;}return skipped;}
    }
    interface Token{void visit(XmlPullParser parser,int event)throws Exception;}
    static void parse(SeekableZip zip,String path,Token token)throws Exception{
        SeekableXml.parse(zip,path,()->Thread.currentThread().isInterrupted(),token::visit);
    }
    private static String sheetPath(String target)throws IOException{
        if(target==null)throw new IOException("Missing worksheet target");String path=target.startsWith("/")?target.substring(1):"xl/"+target;
        if(!path.startsWith("xl/")||!path.endsWith(".xml")||path.contains("\\")||path.contains("%")||path.contains("?")||path.contains("#"))throw new IOException("Unsupported worksheet target");
        for(String part:path.split("/",-1))if(part.isEmpty()||part.equals(".")||part.equals(".."))throw new IOException("Unsafe worksheet target");return path;
    }
    static boolean text(int event){return SeekableXml.text(event);}
    private static void append(StringBuilder out,String value,long max)throws IOException{
        if(value==null)return;if(out.length()+ (long)value.length()>max)throw new IOException("Cell exceeds its format or available working memory");out.append(value);
    }
    private void load(SeekableZip zip)throws Exception{load(zip,null);}
    private void load(SeekableZip zip,String selected)throws Exception{
        if(zip.diskBacked())zip.validateOfficeParts();
        else{
            Set<String> names=new HashSet<>();Enumeration<? extends ZipEntry> parts=zip.entries();
            while(parts.hasMoreElements()){
                active();ZipEntry part=parts.nextElement();String name=part.getName();
                if(!names.add(name.toLowerCase(Locale.ROOT)))throw new IOException("Duplicate workbook part");
                for(String piece:name.split("/"))if(piece.equals(".")||piece.equals(".."))throw new IOException("Unsafe workbook part");
            }
        }
        Map<String,String> relationships=new HashMap<>();Set<String> ids=new HashSet<>();
        parse(zip,"xl/_rels/workbook.xml.rels",(p,event)->{
            if(event!=XmlPullParser.START_TAG||!p.getName().equals("Relationship"))return;
            String id=attr(p,"Id"),type=attr(p,"Type");if(id==null||id.isEmpty()||!ids.add(id)||type==null)throw new IOException("Invalid workbook relationship");
            if(!type.endsWith("/worksheet"))return;if("External".equalsIgnoreCase(attr(p,"TargetMode")))throw new IOException("External worksheet prohibited");
            relationships.put(id,sheetPath(attr(p,"Target")));
        });
        List<String[]> ordered=new ArrayList<>();Set<String> used=new HashSet<>();
        parse(zip,"xl/workbook.xml",(p,event)->{
            if(event!=XmlPullParser.START_TAG||!p.getName().equals("sheet"))return;
            String id=p.getAttributeValue(REL,"id");if(id==null)id=p.getAttributeValue(STRICT_REL,"id");String name=attr(p,"name");
            if(name==null||id==null||!ids.contains(id))throw new IOException("Unresolved worksheet");String path=relationships.get(id);if(path==null)return;
            if(!used.add(path))throw new IOException("Repeated worksheet target");String state=attr(p,"state");
            if(selected==null||selected.equals(name))ordered.add(new String[]{name+("hidden".equals(state)||"veryHidden".equals(state)?" (hidden)":""),path});
        });
        if(selected!=null&&ordered.size()!=1)throw new IOException("Expected exactly one Characters worksheet");
        if(zip.getEntry("xl/sharedStrings.xml")!=null)parse(zip,"xl/sharedStrings.xml",new Token(){
            StringBuilder value;int phonetic;boolean inText;long index;
            public void visit(XmlPullParser p,int event)throws Exception{
                String tag=p.getName();if(event==XmlPullParser.START_TAG){if("si".equals(tag)){value=new StringBuilder();phonetic=0;}
                    else if("rPh".equals(tag))phonetic++;else if("t".equals(tag)&&value!=null&&phonetic==0)inText=true;}
                else if(text(event)&&inText&&value!=null)append(value,p.getText(),32767);
                else if(event==XmlPullParser.END_TAG){if("t".equals(tag))inText=false;else if("rPh".equals(tag))phonetic--;
                    else if("si".equals(tag)){if(value==null)throw new IOException("Invalid shared string");strings.bindLong(1,index++);strings.bindString(2,value.toString());strings.executeInsert();flush();value=null;}}
            }
        });
        for(String[] entry:ordered){int sheet=sheet(entry[0]);parse(zip,entry[1],new Token(){
            long row,col,previousRow;boolean data,inCell,inValue,inFormula,inText;int phonetic;
            String type;StringBuilder val,formula;
            public void visit(XmlPullParser p,int event)throws Exception{
                String tag=p.getName();if(event==XmlPullParser.START_TAG){
                    if("sheetData".equals(tag))data=true;else if(data&&"row".equals(tag)){row=integer(attr(p,"r"),row+1,XLSX_ROWS);if(row<=previousRow)throw new IOException("Invalid worksheet row order");previousRow=row;col=0;}
                    else if(data&&"c".equals(tag)){if(inCell||row<1)throw new IOException("Invalid cell nesting");String ref=attr(p,"r");long next=col+1;
                        if(ref!=null){long[] pos=coordinate(ref);if(pos[0]!=row||pos[1]<next)throw new IOException("Invalid worksheet cell order");next=pos[1];}
                        if(next>XLSX_COLS)throw new IOException("Workbook column exceeds format");col=next;type=attr(p,"t");val=new StringBuilder();formula=new StringBuilder();inCell=true;phonetic=0;}
                    else if(inCell){if("v".equals(tag))inValue=true;else if("f".equals(tag)){
                        if(selected!=null)throw new IOException("Character worksheet contains formulas");
                        inFormula=true;
                    }else if("rPh".equals(tag))phonetic++;
                        else if("t".equals(tag)&&"inlineStr".equals(type)&&phonetic==0)inText=true;}
                }else if(text(event)&&inCell){if(inFormula)append(formula,p.getText(),8192);else if(inValue||inText)append(val,p.getText(),32767);}
                else if(event==XmlPullParser.END_TAG){if("sheetData".equals(tag))data=false;if(!inCell)return;
                    if("v".equals(tag))inValue=false;else if("f".equals(tag))inFormula=false;else if("t".equals(tag))inText=false;else if("rPh".equals(tag))phonetic--;
                    else if("c".equals(tag)){String value=val.toString();if("s".equals(type))value=shared(integer(value,-1,Long.MAX_VALUE));
                        else if("b".equals(type)){if(!value.equals("0")&&!value.equals("1"))throw new IOException("Invalid boolean cell");value=value.equals("1")?"TRUE":"FALSE";}
                        if(!value.isEmpty()||formula.length()!=0)put(sheet,row,col,value,formula.toString());inCell=false;inValue=false;inFormula=false;inText=false;}
                }
            }
        });}
    }
    /** The actual owner-selected predecessor Character workbook importer.
     * Only the canonical Characters sheet is projected, using the same
     * exact ZIP member/CRC and OOXML cell parser as ordinary large workbooks.
     * A checkpoint may contain one nested workbook; unrelated members are
     * never decompressed or retained. The importer sees a lazy row list,
     * not the former whole-workbook arrays or fixed 200,000-cell cap. */
    public static CharacterRows characterWorkbook(Context c,android.net.Uri uri)throws Exception{
        NexusSpreadsheetStream result=new NexusSpreadsheetStream(c);boolean ok=false;
        try{
            NexusDeviceRevision revision=NexusDeviceRevision.read(c,uri);
            long expected=revision==null?-1L:revision.size();
            if(expected<0)try(Cursor row=c.getContentResolver().query(uri,
                    new String[]{android.provider.OpenableColumns.SIZE},null,null,null)){
                if(row!=null&&row.moveToFirst()&&!row.isNull(0))expected=row.getLong(0);
            }
            ParcelFileDescriptor descriptor;
            try{descriptor=c.getContentResolver().openFileDescriptor(uri,"r");}
            catch(FileNotFoundException streaming){descriptor=null;}
            SelectedArchive original=seekableArchive(result.scratch,descriptor,expected,()->c.getContentResolver().openInputStream(uri));
            try(ParcelFileDescriptor handle=original.descriptor();
                SeekableZip zip=new SeekableZip(handle,new File(result.directory,"selected-directory.sqlite"))){
                if(original.expected()>=0&&zip.size()!=original.expected())throw new EOFException("Selected knowledge source extent changed");
                result.begin();
                if(zip.getEntry("xl/workbook.xml")!=null)result.load(zip,"Characters");
                else{
                    ZipEntry workbook=null;long files=zip.fileCount();
                    for(long at=0;at<files;at+=100L){
                        active();for(ZipEntry entry:zip.filePage(at,100))
                            if(entry.getName().toLowerCase(Locale.ROOT).endsWith(".xlsx")){
                                if(workbook!=null)throw new IOException("Select a checkpoint with one canonical workbook");
                                workbook=entry;
                            }
                    }
                    if(workbook==null)throw new IOException("No character workbook in the selected file");
                    File nested=new File(result.directory,"selected-workbook.xlsx");
                    try{
                        long bytes=0,checked=0;
                        try(InputStream input=zip.verifiedMember(workbook);FileOutputStream output=new FileOutputStream(nested)){
                            byte[] buffer=new byte[65536];
                            for(int n;(n=input.read(buffer))!=-1;){
                                active();if(n<=0)throw new EOFException("Incomplete selected workbook");
                                bytes=Math.addExact(bytes,n);if(bytes-checked>=(1L<<20)){available(result.directory);checked=bytes;}
                                output.write(buffer,0,n);
                            }
                            if(bytes!=workbook.getSize())throw new EOFException("Selected workbook extent changed");
                            output.getFD().sync();
                        }
                        try(ParcelFileDescriptor inner=ParcelFileDescriptor.open(nested,ParcelFileDescriptor.MODE_READ_ONLY);
                            SeekableZip selectedZip=new SeekableZip(inner,new File(result.directory,"workbook-directory.sqlite"))){
                            result.load(selectedZip,"Characters");
                        }
                    }finally{if(nested.exists()&&!nested.delete())throw new IOException("Could not release selected temporary workbook");}
                }
            }finally{if(original.temporary()!=null&&!original.temporary().delete())throw new IOException("Could not release selected temporary source");}
            active();
            if(revision!=null&&!revision.equals(NexusDeviceRevision.read(c,uri)))throw new IOException("Selected Character workbook changed");
            int rows=result.finishCharacterRows();CharacterRows selected=new CharacterRows(result,rows);ok=true;return selected;
        }finally{if(!ok)result.close();}
    }
    private int finishCharacterRows()throws IOException{
        active();if(sheetCount!=1)throw new IOException("Expected exactly one Characters worksheet");
        db.execSQL("CREATE TABLE character_rows(ord INTEGER PRIMARY KEY,r INTEGER UNIQUE NOT NULL,last_col INTEGER NOT NULL)");
        db.execSQL("INSERT INTO character_rows(r,last_col) SELECT r,MAX(c) FROM cell WHERE s=1 GROUP BY r ORDER BY r");
        int rows;try(Cursor count=db.rawQuery("SELECT COUNT(*) FROM character_rows",null)){count.moveToFirst();rows=count.getInt(0);}
        if(rows<1)throw new IOException("No character rows in workbook");
        db.setTransactionSuccessful();db.endTransaction();transaction=false;sharedCache.evictAll();available(directory);return rows;
    }
    public static final class CharacterRows extends AbstractList<List<String>> implements Closeable {
        private final NexusSpreadsheetStream projection;private final int rows;
        CharacterRows(NexusSpreadsheetStream projection,int rows){this.projection=projection;this.rows=rows;}
        @Override public int size(){return rows;}
        @Override public List<String> get(int index){
            if(index<0||index>=rows)throw new IndexOutOfBoundsException();
            synchronized(projection){
                if(projection.closed)throw new IllegalStateException("Character worksheet closed");
                try{
                    active();long row;int columns;
                    try(Cursor entry=projection.db.rawQuery("SELECT r,last_col FROM character_rows WHERE ord=?",new String[]{Integer.toString(index+1)})){
                        if(!entry.moveToFirst())throw new IOException("Character worksheet row missing");
                        row=entry.getLong(0);columns=entry.getInt(1);
                    }
                    List<String> values=new ArrayList<>(Collections.nCopies(columns,""));long textChars=0;
                    try(Cursor cells=projection.db.rawQuery("SELECT c,txt,f FROM cell WHERE s=1 AND r=? ORDER BY c",new String[]{Long.toString(row)})){
                        while(cells.moveToNext()){
                            active();if(!cells.getString(2).isEmpty())throw new IOException("Character worksheet contains formulas");
                            String text=cells.getString(1);textChars=Math.addExact(textChars,text.length());
                            Runtime vm=Runtime.getRuntime();long free=Math.max(0,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()));
                            if(textChars*4>free)throw new IOException("Character worksheet row exceeds current working memory");
                            values.set(cells.getInt(0)-1,text);
                        }
                    }
                    return values;
                }catch(IOException unavailable){throw new java.io.UncheckedIOException(unavailable);}
            }
        }
        @Override public void close()throws IOException{projection.close();}
    }
    private void csvRows(InputStream original,long expected)throws Exception{
        Census census=new Census(original,expected);PushbackInputStream input=new PushbackInputStream(census,3);byte[] first=input.readNBytes(3);int offset=0;Charset charset=StandardCharsets.UTF_8;
        if(first.length>=3&&(first[0]&255)==239&&(first[1]&255)==187&&(first[2]&255)==191)offset=3;
        else if(first.length>=2&&(first[0]&255)==255&&(first[1]&255)==254){charset=StandardCharsets.UTF_16LE;offset=2;}
        else if(first.length>=2&&(first[0]&255)==254&&(first[1]&255)==255){charset=StandardCharsets.UTF_16BE;offset=2;}
        input.unread(first,offset,first.length-offset);int sheet=sheet("CSV");long row=1,col=1;
        try(PushbackReader reader=new PushbackReader(new BufferedReader(new InputStreamReader(input,charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))),1)){
            StringBuilder field=new StringBuilder();boolean quoted=false,closedQuote=false,started=false,hadFields=false;long chars=0;
            for(int v;(v=reader.read())!=-1;){if((++chars&4095)==0)active();char ch=(char)v;
                if(quoted){if(ch=='"'){int next=reader.read();if(next=='"')field.append('"');else{if(next!=-1)reader.unread(next);quoted=false;closedQuote=true;}}else field.append(ch);}
                else if(ch==','||ch=='\r'||ch=='\n'){
                    put(sheet,row,col,field.toString(),"");field.setLength(0);started=false;closedQuote=false;hadFields=true;
                    if(ch==',')col=Math.addExact(col,1);else{if(ch=='\r'){int next=reader.read();if(next!=-1&&next!='\n')reader.unread(next);}row=Math.addExact(row,1);col=1;hadFields=false;}
                }else if(closedQuote)throw new IOException("Unexpected text after CSV quoted field");
                else if(ch=='"'){if(started||field.length()!=0)throw new IOException("Quote inside unquoted CSV field");quoted=true;started=true;}
                else{field.append(ch);started=true;}
                if((field.length()&4095)==0){Runtime vm=Runtime.getRuntime();long free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory());if(field.length()*4L>free/4)throw new IOException("A single CSV field exceeds available reader memory");}
            }
            if(quoted)throw new IOException("CSV quoted field is not closed");if(started||closedQuote||hadFields)put(sheet,row,col,field.toString(),"");
        }
        if(expected>=0&&census.size!=expected)throw new EOFException("Selected CSV length changed");
    }
    public synchronized int count(){return count;}
    private NexusSpreadsheetGrid.Page page(int index)throws IOException{
        if(closed||index<0||index>=count)throw new IOException("Spreadsheet page unavailable");
        try(Cursor c=db.rawQuery("SELECT p.s,sheet.name,p.r0,p.r1,p.c0,p.c1 FROM page p JOIN sheet ON sheet.s=p.s WHERE p.id=?",new String[]{Integer.toString(index+1)})){
            if(!c.moveToFirst())throw new IOException("Spreadsheet page missing");
            return new NexusSpreadsheetGrid.Page(c.getInt(0),c.getString(1),c.getLong(2),c.getLong(4),c.getLong(3),c.getLong(5));
        }
    }
    private List<NexusSpreadsheetGrid.Cell> window(NexusSpreadsheetGrid.Page p)throws IOException{
        ArrayList<NexusSpreadsheetGrid.Cell> result=new ArrayList<>();
        try(Cursor cur=db.rawQuery("SELECT r,c,txt,f FROM cell WHERE s=? AND r BETWEEN ? AND ? AND c BETWEEN ? AND ? ORDER BY r,c",
            new String[]{Integer.toString(p.sheet()),Long.toString(p.firstRow()),Long.toString(p.lastRow()),Long.toString(p.firstCol()),Long.toString(p.lastCol())})){
            while(cur.moveToNext()){
                active();String formula=cur.getString(3);
                result.add(new NexusSpreadsheetGrid.Cell(cur.getLong(0),cur.getLong(1),cur.getString(2),formula.isEmpty()?"":"="+formula));
            }
        }
        return result;
    }
    /** The ordinary visible grid already has a verified decoded source.
     * Analyse that bounded page directly, without flattening its rendered
     * labels, repeated formula presentation, or navigation HTML. */
    synchronized void documentEvidence(int index,java.util.function.Consumer<NexusDocumentComprehensionCore.Evidence> consume,
                                       android.os.CancellationSignal stop)throws IOException{
        stop.throwIfCanceled();active();NexusSpreadsheetGrid.Page selected=page(index);
        long firstStoredRow=Long.MAX_VALUE;
        try(Cursor row=db.rawQuery("SELECT min(r) FROM cell WHERE s=? AND (txt<>'' OR f<>'')",new String[]{Integer.toString(selected.sheet())})){
            if(row.moveToFirst()&&!row.isNull(0))firstStoredRow=row.getLong(0);
        }
        stop.throwIfCanceled();List<NexusSpreadsheetGrid.Cell> fields=window(selected);
        NexusSpreadsheetDocumentProjection.Context metadata=documentContext(selected,firstStoredRow,stop);
        NexusSpreadsheetDocumentProjection.scan(index,selected,fields,firstStoredRow,metadata,evidence->{stop.throwIfCanceled();consume.accept(evidence);});
        stop.throwIfCanceled();active();
    }
    /** Read only column headers / row labels absent from the currently
     * admitted viewport. Every auxiliary source cell uses its real sheet,
     * coordinate and normal source page lookup, so citations remain valid
     * when current view pagination differs from the original index. */
    private NexusSpreadsheetDocumentProjection.Context documentContext(NexusSpreadsheetGrid.Page selected,long headerRow,
                                                                 android.os.CancellationSignal stop)throws IOException{
        Map<Long,NexusDocumentComprehensionCore.Anchor> headers=new HashMap<>(),labels=new HashMap<>();
        Runtime vm=Runtime.getRuntime();long free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory());
        long[] remaining={Math.max(0L,free/16)};boolean[] complete={true};
        if(headerRow!=Long.MAX_VALUE&&(headerRow<selected.firstRow()||headerRow>selected.lastRow()))
            contextualCells(selected,headerRow,true,headers,remaining,complete,stop);
        if(selected.firstCol()>1)contextualCells(selected,headerRow,false,labels,remaining,complete,stop);
        return new NexusSpreadsheetDocumentProjection.Context(headers,labels,complete[0]);
    }
    private void contextualCells(NexusSpreadsheetGrid.Page selected,long headerRow,boolean headers,
                                 Map<Long,NexusDocumentComprehensionCore.Anchor> target,long[] remaining,boolean[] complete,
                                 android.os.CancellationSignal stop)throws IOException{
        // Read extent metadata first, then the whole admitted cell in bounded
        // native SQL windows. A long header never has to fit a CursorWindow,
        // and a partial prefix is not an authoritative metric witness.
        String sql="SELECT r,c,length(txt) FROM cell WHERE s=? AND txt<>'' AND "+
            (headers?"r=? AND c BETWEEN ? AND ? ORDER BY c":"c=1 AND r BETWEEN ? AND ? ORDER BY r");
        String sheet=Integer.toString(selected.sheet());
        String[] args=headers?new String[]{sheet,Long.toString(headerRow),Long.toString(selected.firstCol()),Long.toString(selected.lastCol())}:
            new String[]{sheet,Long.toString(selected.firstRow()),Long.toString(selected.lastRow())};
        try(Cursor row=db.rawQuery(sql,args,stop)){
            while(row.moveToNext()){
                stop.throwIfCanceled();active();long r=row.getLong(0),c=row.getLong(1),points=row.getLong(2);
                if(!headers&&r==headerRow)continue;
                if(points<1||points>Integer.MAX_VALUE||points>Math.max(0L,(remaining[0]-768)/4)){complete[0]=false;continue;}
                StringBuilder literal=new StringBuilder();
                for(long from=1;from<=points;){stop.throwIfCanceled();int length=(int)Math.min(INDEX_POINTS,points-from+1);
                    literal.append(indexedField(selected.sheet(),r,c,"value",from,length));from=Math.addExact(from,length);}
                String value=literal.toString();long cost=768L+2L*value.length();
                if(value.codePointCount(0,value.length())!=points)throw new IOException("Worksheet context extent changed");
                if(value.isBlank()||headers&&!value.codePoints().anyMatch(Character::isLetter))continue;
                if(cost>remaining[0]){complete[0]=false;continue;}
                NexusSpreadsheetTextIndex.Cell cell=new NexusSpreadsheetTextIndex.Cell(selected.sheet(),selected.name(),r,c,"value",0,1,
                    Math.toIntExact(points),NexusOriginalStore.sourceKey(value));
                int page=pageForLocation(cell);
                target.put(headers?c:r,new NexusDocumentComprehensionCore.Anchor(page,cell.label(),value,0,points,"native_text"));
                remaining[0]-=cost;
            }
        }
    }
    /** Each stored cell field contributes exact Unicode chunks. A short
     * cell is read once, unusually long cells use bounded SQL substrings;
     * neither cell count nor total text is capped. */
    interface IndexCell {void accept(int chapter,NexusSpreadsheetTextIndex.Cell cell,String text)throws Exception;}
    private static final int INDEX_POINTS=16384;
    private String indexedField(int sheet,long row,long column,String field,long start,int points)throws IOException{
        String sqlField=switch(field){case "value"->"txt";case "formula"->"f";default->throw new IOException("Unknown indexed spreadsheet field");};
        try(Cursor c=db.rawQuery("SELECT substr("+sqlField+",?,?) FROM cell WHERE s=? AND r=? AND c=?",
            new String[]{Long.toString(start),Integer.toString(points),Integer.toString(sheet),Long.toString(row),Long.toString(column)})){
            if(!c.moveToFirst()||c.isNull(0))throw new IOException("Indexed cell field missing");
            String raw=c.getString(0);
            if(raw.codePointCount(0,raw.length())!=points)throw new IOException("Indexed cell range changed");
            return field.equals("formula")&&start==1L?"="+raw:raw;
        }
    }
    synchronized int indexCells(IndexCell target)throws Exception{
        if(closed)throw new IOException("Spreadsheet projection closed");
        int chapter=0;
        String sql="SELECT cell.s,sheet.name,r,c,length(txt),length(f),"+
            "CASE WHEN length(txt)<="+INDEX_POINTS+" THEN txt END,CASE WHEN length(f)<="+INDEX_POINTS+" THEN f END,"+
            "instr(txt,char(0)),instr(f,char(0)) FROM cell JOIN sheet ON sheet.s=cell.s WHERE txt<>'' OR f<>'' ORDER BY cell.s,r,c";
        try(Cursor c=db.rawQuery(sql,null)){
            while(c.moveToNext()){
                active();
                if(c.getLong(8)!=0||c.getLong(9)!=0)throw new IOException("Spreadsheet contains embedded NUL text; no incomplete search index issued");
                int sheet=c.getInt(0);String name=c.getString(1);long row=c.getLong(2),column=c.getLong(3);
                for(int kind=0;kind<2;kind++){
                    long length=c.getLong(4+kind);if(length==0)continue;
                    String field=kind==0?"value":"formula";int part=0;
                    for(long start=1;start<=length;){
                        active();int points=(int)Math.min(INDEX_POINTS,length-start+1L);
                        String body;
                        if(length<=INDEX_POINTS){
                            String text=c.getString(6+kind);
                            if(text==null||text.codePointCount(0,text.length())!=points)throw new IOException("Spreadsheet text extent changed");
                            body=kind==1?"="+text:text;
                        }else body=indexedField(sheet,row,column,field,start,points);
                        if(body.length()>NexusBookIndex.PLAIN_PAGE+1)throw new IOException("Spreadsheet text chunk outside reader address");
                        NexusSpreadsheetTextIndex.Cell receipt=new NexusSpreadsheetTextIndex.Cell(sheet,name,row,column,field,part,start,points,
                            NexusOriginalStore.sourceKey(body));
                        target.accept(chapter,receipt,body);
                        chapter=Math.addExact(chapter,1);part=Math.addExact(part,1);start=Math.addExact(start,(long)points);
                    }
                }
            }
        }
        if(chapter==0){
            try(Cursor c=db.rawQuery("SELECT s,name FROM sheet ORDER BY s LIMIT 1",null)){
                if(!c.moveToFirst())throw new IOException("Spreadsheet has no sheet");
                target.accept(0,new NexusSpreadsheetTextIndex.Cell(c.getInt(0),c.getString(1),1,1,"empty",0,1,0,NexusOriginalStore.sourceKey("")),"");
                chapter=1;
            }
        }
        return chapter;
    }
    private void verifyCell(NexusSpreadsheetTextIndex.Cell cell)throws IOException{
        active();
        try(Cursor s=db.rawQuery("SELECT name FROM sheet WHERE s=?",new String[]{Integer.toString(cell.sheet())})){
            if(!s.moveToFirst()||!cell.sheetName().equals(s.getString(0)))throw new IOException("Indexed worksheet changed");
        }
        if(cell.field().equals("empty"))throw new IOException("An empty spreadsheet has no text match");
        String actual=indexedField(cell.sheet(),cell.row(),cell.column(),cell.field(),cell.start(),cell.points());
        if(!NexusOriginalStore.sourceKey(actual).equals(cell.digest()))throw new IOException("Actual spreadsheet cell text differs from private index");
    }
    synchronized int pageForCitation(NexusSpreadsheetTextIndex.Match match,NexusDocumentComprehension.Citation citation)throws IOException{
        if(closed)throw new IOException("Spreadsheet is closed");active();
        NexusSpreadsheetTextIndex.cited(match,citation.title(),citation.source(),citation.startCodePoint(),citation.endCodePoint());
        NexusSpreadsheetTextIndex.Cell cell=match.first();
        String actual=indexedField(cell.sheet(),cell.row(),cell.column(),cell.field(),cell.start(),cell.points());
        NexusSpreadsheetTextIndex.verifyCitedText(match,actual,citation.source(),citation.startCodePoint(),citation.endCodePoint());
        return pageFor(match);
    }
    synchronized int pageFor(NexusSpreadsheetTextIndex.Match match)throws IOException{
        if(closed)throw new IOException("Spreadsheet is closed");
        NexusSpreadsheetTextIndex.Cell cell=match.first();
        verifyCell(cell);
        if(match.continuation()!=null)verifyCell(match.continuation());
        return pageForLocation(cell);
    }
    private int pageForLocation(NexusSpreadsheetTextIndex.Cell cell)throws IOException{
        long rowBase=(cell.row()-1)/ROW_BLOCK*ROW_BLOCK+1L,colBase=(cell.column()-1)/COL_BLOCK*COL_BLOCK+1L;
        // Pages split according to the current available working memory.
        // Locate the verified cell inside today's actual occupied block,
        // rather than replaying a historical temporary viewport ordinal.
        try(Cursor p=db.rawQuery("SELECT id FROM page WHERE s=? AND r0 BETWEEN ? AND ? AND r1>=? AND c0 BETWEEN ? AND ? AND c1>=?",
            new String[]{Integer.toString(cell.sheet()),Long.toString(rowBase),Long.toString(cell.row()),Long.toString(cell.row()),
                Long.toString(colBase),Long.toString(cell.column()),Long.toString(cell.column())})){
            if(!p.moveToFirst())throw new IOException("Indexed spreadsheet cell is not displayed");
            long id=p.getLong(0);
            if(id<1||id>count||p.moveToNext())throw new IOException("Ambiguous spreadsheet coordinate");
            return (int)id-1;
        }
    }
    synchronized String html(int index,NexusSpreadsheetTextIndex.Cell focus)throws IOException{
        return NexusSpreadsheetGrid.html(page(index),this::window,focus);
    }
    @Override public synchronized java.util.List<NexusSpreadsheetReading.SheetTab> sheetTabs()throws IOException{
        if(closed)throw new IOException("Spreadsheet is closed");
        java.util.ArrayList<NexusSpreadsheetReading.SheetTab> tabs=new java.util.ArrayList<>();
        try(Cursor row=db.rawQuery("SELECT min(page.id)-1,sheet.name FROM page JOIN sheet ON page.s=sheet.s GROUP BY sheet.s ORDER BY min(page.id)",null)){
            while(row.moveToNext())tabs.add(new NexusSpreadsheetReading.SheetTab(row.getInt(0),row.getString(1)));
        }
        return tabs;
    }
    @Override public synchronized String label(int index){try{return NexusSpreadsheetGrid.label(page(index));}catch(IOException e){return "Worksheet";}}
    @Override public synchronized String html(int index)throws IOException{return NexusSpreadsheetGrid.html(page(index),this::window);}
    @Override public synchronized android.graphics.Bitmap firstPreview()throws IOException{
        if(closed)throw new IOException("Spreadsheet is closed");
        // Sparse workbooks may begin with empty sheets or their first
        // authored cell may lie outside the top-left display crop. Anchor
        // at the first stored readable cell, keeping real sheet/coordinates.
        try(Cursor row=db.rawQuery("SELECT c.s,sheet.name,c.r,c.c,bounds.lastrow,bounds.lastcol FROM cell c JOIN sheet ON sheet.s=c.s JOIN bounds ON bounds.s=c.s "+
            "WHERE length(trim(c.txt,char(9)||char(10)||char(13)||' '))>0 OR length(c.f)>0 ORDER BY c.s,c.r,c.c LIMIT 1",null)){
            if(row.moveToFirst())return NexusSpreadsheetGrid.firstPreview(new NexusSpreadsheetGrid.Page(row.getInt(0),row.getString(1),
                row.getLong(2),row.getLong(3),row.getLong(4),row.getLong(5)),this::window);
        }
        return NexusSpreadsheetGrid.firstPreview(page(0),this::window,true);
    }
    @Override public synchronized void close()throws IOException{
        if(closed)return;closed=true;sharedCache.evictAll();try{if(transaction){db.endTransaction();transaction=false;}cells.close();blocks.close();strings.close();sheets.close();pages.close();db.close();}
        finally{scratch.close();}
    }
}

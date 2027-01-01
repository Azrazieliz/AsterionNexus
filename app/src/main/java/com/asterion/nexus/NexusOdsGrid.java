package com.asterion.nexus;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.ParcelFileDescriptor;
import com.openlocal.office.core.SeekableZip;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.util.*;
import java.util.zip.ZipEntry;

/** Sparse, read-only OpenDocument spreadsheet. Repetitions are source
 * ranges, not fabricated copies or an eagerly expanded cell array. The
 * package directory and full content.xml member are verified before any
 * page is exposed. Formula strings and cached values are never executed. */
final class NexusOdsGrid implements NexusSpreadsheetReading {
    private static final String OFFICE="urn:oasis:names:tc:opendocument:xmlns:office:1.0";
    private static final String TABLE="urn:oasis:names:tc:opendocument:xmlns:table:1.0";
    private static final String TEXT="urn:oasis:names:tc:opendocument:xmlns:text:1.0";
    private static final String MIME="application/vnd.oasis.opendocument.spreadsheet";
    private final NexusSpreadsheetStream.Scratch scratch;
    private final SQLiteDatabase db;
    private boolean closed,transaction;
    private int sheets,count;
    private long writes,pages,bands;
    /** Unsupported layout is distinguished from failed source integrity;
     * the original passive text projection may still be opened explicitly. */
    static final class UnsupportedLayout extends IOException {
        UnsupportedLayout(String message){super(message);}
    }

    private NexusOdsGrid(Context c)throws IOException{
        scratch=new NexusSpreadsheetStream.Scratch(c,"ods-grid-sessions");
        SQLiteDatabase opened=null;
        try{
            opened=SQLiteDatabase.openOrCreateDatabase(new File(scratch.directory,"grid.sqlite"),null);
            opened.execSQL("PRAGMA temp_store=FILE");opened.execSQL("PRAGMA cache_size=-4096");
            opened.execSQL("CREATE TABLE sheet(s INTEGER PRIMARY KEY,name TEXT NOT NULL,lastrow INTEGER NOT NULL,lastcol INTEGER NOT NULL,maxchars INTEGER NOT NULL)");
            opened.execSQL("CREATE TABLE run(s INTEGER NOT NULL,r0 INTEGER NOT NULL,r1 INTEGER NOT NULL,c0 INTEGER NOT NULL,c1 INTEGER NOT NULL,txt TEXT NOT NULL,f TEXT NOT NULL,PRIMARY KEY(s,r0,c0)) WITHOUT ROWID");
            opened.execSQL("CREATE INDEX run_end ON run(s,r1,r0)");
            opened.execSQL("CREATE TABLE event(at INTEGER NOT NULL,c0 INTEGER NOT NULL,c1 INTEGER NOT NULL,n INTEGER NOT NULL,PRIMARY KEY(at,c0,c1)) WITHOUT ROWID");
            opened.execSQL("CREATE TABLE active(c0 INTEGER NOT NULL,c1 INTEGER NOT NULL,n INTEGER NOT NULL,PRIMARY KEY(c0,c1)) WITHOUT ROWID");
            opened.execSQL("CREATE TABLE band(id INTEGER PRIMARY KEY,page0 INTEGER NOT NULL UNIQUE,page1 INTEGER NOT NULL,s INTEGER NOT NULL,rb INTEGER NOT NULL,cols INTEGER NOT NULL,rs INTEGER NOT NULL,cs INTEGER NOT NULL)");
            opened.execSQL("CREATE TABLE segment(band INTEGER NOT NULL,ord0 INTEGER NOT NULL,ord1 INTEGER NOT NULL,cb INTEGER NOT NULL,PRIMARY KEY(band,ord0)) WITHOUT ROWID");
        }catch(Exception e){if(opened!=null)opened.close();scratch.close();throw new IOException("Cannot create OpenDocument worksheet workspace",e);}
        db=opened;
    }
    public static NexusOdsGrid open(Context c,ParcelFileDescriptor descriptor,long expected,
            NexusSpreadsheetStream.StreamSource fallback)throws Exception{
        NexusOdsGrid result;
        try{result=new NexusOdsGrid(c);}catch(Exception e){if(descriptor!=null)descriptor.close();throw e;}
        boolean ok=false;
        try{
            NexusSpreadsheetStream.SelectedArchive archive=NexusSpreadsheetStream.seekableArchive(result.scratch,descriptor,expected,fallback);
            try(ParcelFileDescriptor original=archive.descriptor();
                SeekableZip zip=new SeekableZip(original,new File(result.scratch.directory,"directory.sqlite"))){
                if(archive.expected()>=0&&zip.size()!=archive.expected())throw new EOFException("Selected ODS extent changed");
                zip.validateOfficeParts();
                ZipEntry mimetype=zip.getEntry("mimetype");
                if(mimetype!=null){
                    byte[] wanted=MIME.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                    if(mimetype.getSize()!=wanted.length)throw new IOException("Selected document is not an ODS package");
                    try(InputStream input=zip.verifiedMember(mimetype)){
                        if(!Arrays.equals(input.readNBytes(wanted.length),wanted)||input.read()!=-1)
                            throw new IOException("Selected ODS package type differs");
                    }
                }
                result.begin();result.parse(zip);result.finish();
            }finally{
                if(archive.temporary()!=null&&!archive.temporary().delete())
                    throw new IOException("Could not release temporary ODS original");
            }
            ok=true;return result;
        }finally{if(!ok)result.close();}
    }
    private static void active()throws InterruptedIOException{NexusSpreadsheetStream.active();}
    private void begin(){db.beginTransaction();transaction=true;}
    private void settle(){db.setTransactionSuccessful();db.endTransaction();transaction=false;}
    private void flush()throws IOException{
        active();if(++writes%512!=0)return;settle();NexusSpreadsheetStream.available(scratch.directory);begin();
    }
    private int sheet(String name)throws IOException{
        if(name==null||name.isEmpty())throw new IOException("ODS sheet name is absent");
        int selected=Math.addExact(sheets,1);
        db.execSQL("INSERT INTO sheet VALUES(?,?,1,1,0)",new Object[]{selected,name});
        sheets=selected;flush();return selected;
    }
    private static long repeat(String value)throws IOException{
        if(value==null)return 1L;
        try{long n=Long.parseLong(value);if(n<1)throw new NumberFormatException();return n;}
        catch(NumberFormatException e){throw new IOException("Invalid ODF repetition",e);}
    }
    private static long through(long first,long size)throws IOException{
        try{return Math.addExact(first,size-1);}
        catch(ArithmeticException e){throw new IOException("ODS coordinate exceeds reader address space",e);}
    }
    private static long after(long last)throws IOException{
        try{return Math.addExact(last,1);}
        catch(ArithmeticException e){throw new IOException("ODS coordinate exceeds reader address space",e);}
    }
    private static long freeHeap(){
        Runtime vm=Runtime.getRuntime();return Math.max(0L,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()));
    }
    private static void append(StringBuilder text,String value)throws IOException{
        if(value==null)return;
        if((text.length()+(long)value.length())*16L>freeHeap())
            throw new IOException("One ODS cell exceeds current reader working memory");
        text.append(value);
    }
    private static void blanks(StringBuilder text,long count)throws IOException{
        if(count>Integer.MAX_VALUE-text.length()||(text.length()+count)>freeHeap()/16L)
            throw new IOException("One ODS cell exceeds current reader working memory");
        String block=" ".repeat(4096);while(count>0){active();int n=(int)Math.min(count,block.length());text.append(block,0,n);count-=n;}
    }
    private static String value(XmlPullParser p)throws IOException{
        String type=p.getAttributeValue(OFFICE,"value-type");
        if(type==null||type.equals("void"))return "";
        String attr=switch(type){
            case "string"->"string-value";
            case "float","percentage","currency"->"value";
            case "boolean"->"boolean-value";
            case "date"->"date-value";
            case "time"->"time-value";
            default->null;
        };
        if(attr==null)throw new UnsupportedLayout("Unsupported ODS stored value type: "+type);
        String v=p.getAttributeValue(OFFICE,attr);
        if(v==null&&!"string".equals(type))throw new IOException("ODS stored value is absent");
        return v==null?"":v;
    }
    private void put(int s,long r0,long r1,long c0,long c1,String text,String formula)throws IOException{
        long chars=text.length()+(long)formula.length();
        if(chars==0)return;
        if(chars>freeHeap()/16L)throw new IOException("One ODS cell exceeds current reader working memory");
        db.execSQL("INSERT INTO run VALUES(?,?,?,?,?,?,?)",new Object[]{s,r0,r1,c0,c1,text,formula});
        db.execSQL("UPDATE sheet SET lastrow=max(lastrow,?),lastcol=max(lastcol,?),maxchars=max(maxchars,?) WHERE s=?",
            new Object[]{r1,c1,chars,s});flush();
    }
    private void parse(SeekableZip zip)throws Exception{
        NexusSpreadsheetStream.parse(zip,"content.xml",new NexusSpreadsheetStream.Token(){
            int body=-1,spreadsheet=-1,table=-1,row=-1,cell=-1,paragraph=-1,ignored=-1,selected;
            boolean found;long nextRow=1,nextCol=1,rowEnd,colEnd;
            StringBuilder display;String cached,formula;boolean priorParagraph;
            @Override public void visit(XmlPullParser p,int event)throws Exception{
                String ns=p.getNamespace(),name=p.getName();int depth=p.getDepth();
                if(event==XmlPullParser.START_TAG){
                    if(ignored>=0)return;
                    if(OFFICE.equals(ns)&&"body".equals(name)&&depth==2){body=depth;return;}
                    if(body>0&&depth==body+1&&OFFICE.equals(ns)&&"spreadsheet".equals(name)){
                        if(found)throw new IOException("Repeated ODS spreadsheet body");
                        found=true;spreadsheet=depth;return;
                    }
                    if(spreadsheet<0)return;
                    if(TABLE.equals(ns)&&"table".equals(name)){
                        if(table>=0)throw new UnsupportedLayout("Nested ODS table requires its passive source projection");
                        if(depth!=spreadsheet+1)throw new UnsupportedLayout("Nested ODS table wrapper");
                        table=depth;selected=sheet(p.getAttributeValue(TABLE,"name"));nextRow=1;return;
                    }
                    if(table<0)return;
                    if(cell>=0){
                        // Notes, shapes and tracked-edit metadata are not the
                        // actual cached cell body. The private text index is
                        // retained independently of this coordinate view.
                        if(OFFICE.equals(ns)&&("annotation".equals(name)||"event-listeners".equals(name))){ignored=depth;return;}
                        if(TABLE.equals(ns)&&Set.of("table-row","table-cell","covered-table-cell").contains(name))
                            throw new UnsupportedLayout("Nested source structure in ODS cell");
                        if(TEXT.equals(ns)){
                            if("p".equals(name)||"h".equals(name)){
                                if(paragraph>=0)throw new UnsupportedLayout("Nested ODS text paragraph");
                                if(priorParagraph)append(display,"\n");priorParagraph=true;paragraph=depth;
                            }else if(paragraph>=0&&"s".equals(name))blanks(display,repeat(p.getAttributeValue(TEXT,"c")));
                            else if(paragraph>=0&&"tab".equals(name))append(display,"\t");
                            else if(paragraph>=0&&"line-break".equals(name))append(display,"\n");
                        }
                        return;
                    }
                    if(TABLE.equals(ns)&&"table-row".equals(name)){
                        if(row>=0)throw new IOException("Nested ODS row");
                        row=depth;rowEnd=through(nextRow,repeat(p.getAttributeValue(TABLE,"number-rows-repeated")));
                        nextCol=1;return;
                    }
                    if(TABLE.equals(ns)&&Set.of("table-cell","covered-table-cell").contains(name)){
                        if(row<0||depth!=row+1)throw new IOException("ODS cell outside its row");
                        cell=depth;colEnd=through(nextCol,repeat(p.getAttributeValue(TABLE,"number-columns-repeated")));
                        display=new StringBuilder();cached=value(p);formula=p.getAttributeValue(TABLE,"formula");
                        if(formula==null)formula="";priorParagraph=false;paragraph=-1;
                    }
                }else if(NexusSpreadsheetStream.text(event)){
                    if(ignored<0&&cell>=0&&paragraph>=0)append(display,p.getText());
                }else if(event==XmlPullParser.END_TAG){
                    if(ignored>=0){if(depth==ignored)ignored=-1;return;}
                    if(cell>=0&&depth==cell){
                        if(paragraph>=0)throw new IOException("Incomplete ODS cell paragraph");
                        String literal=display.toString();
                        if(literal.isEmpty())literal=cached;
                        else if(!cached.isEmpty()&&!cached.equals(literal)){
                            append(display,"\nStored: ");append(display,cached);literal=display.toString();
                        }
                        put(selected,nextRow,rowEnd,nextCol,colEnd,literal,formula);
                        nextCol=after(colEnd);cell=-1;display=null;cached=null;formula=null;
                    }else if(paragraph>=0&&depth==paragraph)paragraph=-1;
                    else if(row>=0&&depth==row){if(cell>=0)throw new IOException("Incomplete ODS row");nextRow=after(rowEnd);row=-1;}
                    else if(table>=0&&depth==table){if(row>=0||cell>=0)throw new IOException("Incomplete ODS table");table=-1;}
                    else if(spreadsheet>=0&&depth==spreadsheet){if(table>=0)throw new IOException("Incomplete ODS worksheet");spreadsheet=-1;}
                    else if(body>=0&&depth==body)body=-1;
                }
            }
        });
        if(sheets==0)throw new IOException("Selected ODS has no worksheets");
    }
    private void finish()throws IOException{
        // Each source run contributes a rectangle of occupied page blocks.
        // A disk-backed sweep unions those rectangles into row-major
        // bands with separately indexed column-interval ordinals. Repeated
        // cells, long blank gaps and repeated rows never materialize pages.
        try(Cursor sheet=db.rawQuery("SELECT s,lastrow,lastcol,maxchars FROM sheet ORDER BY s",null)){
            while(sheet.moveToNext()){
                active();int s=sheet.getInt(0);long max=sheet.getLong(3);
                // Stable source-relative pages across reopening; this affects only
                // viewport dimensions, never admitted row or cell populations.
                long target=64L*1024;
                if(max>freeHeap()/16L)throw new IOException("One ODS cell exceeds current reader working memory");
                long slots=Math.max(1L,Math.min(288L,target/Math.max(1L,max)));
                long cs=Math.min(12L,slots),rs=Math.min(24L,slots/cs);
                db.execSQL("DELETE FROM event");db.execSQL("DELETE FROM active");
                try(Cursor runs=db.rawQuery("SELECT r0,r1,c0,c1 FROM run WHERE s=? ORDER BY r0,c0",new String[]{Integer.toString(s)})){
                    while(runs.moveToNext()){
                        active();long a=(runs.getLong(0)-1)/rs,z=(runs.getLong(1)-1)/rs;
                        long c0=(runs.getLong(2)-1)/cs,c1=(runs.getLong(3)-1)/cs;
                        event(a,c0,c1,1);event(after(z),c0,c1,-1);flush();
                    }
                }
                long old=pages,at=-1;
                try(Cursor events=db.rawQuery("SELECT at,c0,c1,n FROM event WHERE n<>0 ORDER BY at,c0,c1",null)){
                    while(events.moveToNext()){
                        active();long next=events.getLong(0);
                        if(at>=0&&next>at)emit(s,at,next,rs,cs);
                        at=next;
                        db.execSQL("INSERT INTO active VALUES(?,?,?) ON CONFLICT(c0,c1) DO UPDATE SET n=n+excluded.n",
                            new Object[]{events.getLong(1),events.getLong(2),events.getLong(3)});
                        try(Cursor current=db.rawQuery("SELECT n FROM active WHERE c0=? AND c1=?",
                            new String[]{Long.toString(events.getLong(1)),Long.toString(events.getLong(2))})){
                            if(!current.moveToFirst()||current.getLong(0)<0)throw new IOException("ODS page range census differs");
                            if(current.getLong(0)==0)db.execSQL("DELETE FROM active WHERE c0=? AND c1=?",
                                new Object[]{events.getLong(1),events.getLong(2)});
                        }
                        flush();
                    }
                }
                try(Cursor remaining=db.rawQuery("SELECT 1 FROM active LIMIT 1",null)){
                    if(remaining.moveToFirst())throw new IOException("Unclosed ODS page range");
                }
                if(old==pages){ // preserve an empty worksheet as an empty grid
                    db.execSQL("INSERT INTO active VALUES(0,0,1)");emit(s,0,1,rs,cs);db.execSQL("DELETE FROM active");
                }
            }
        }
        if(pages<1||pages>Integer.MAX_VALUE)throw new IOException("ODS exceeds the reader page address space");
        count=(int)pages;settle();NexusSpreadsheetStream.available(scratch.directory);
    }
    private void event(long at,long c0,long c1,long n){
        db.execSQL("INSERT INTO event VALUES(?,?,?,?) ON CONFLICT(at,c0,c1) DO UPDATE SET n=n+excluded.n",
            new Object[]{at,c0,c1,n});
    }
    private long segment(long band,long ordinal,long c0,long c1)throws IOException{
        long end;
        try{end=Math.addExact(ordinal,Math.addExact(Math.subtractExact(c1,c0),1L));}
        catch(ArithmeticException e){throw new IOException("ODS exceeds reader column address space",e);}
        db.execSQL("INSERT INTO segment VALUES(?,?,?,?)",new Object[]{band,ordinal,end,c0});
        if(++writes%512==0)NexusSpreadsheetStream.available(scratch.directory);return end;
    }
    private void emit(int sheet,long from,long until,long rs,long cs)throws IOException{
        long b=Math.addExact(bands,1L),cols=0,lo=-1,hi=-1;
        try(Cursor active=db.rawQuery("SELECT c0,c1 FROM active WHERE n>0 ORDER BY c0,c1",null)){
            while(active.moveToNext()){
                NexusSpreadsheetStream.active();long a=active.getLong(0),z=active.getLong(1);
                if(lo<0){lo=a;hi=z;}
                else if(a<=hi||a-hi==1L)hi=Math.max(hi,z);
                else{cols=segment(b,cols,lo,hi);lo=a;hi=z;}
            }
        }
        if(lo<0)return;
        cols=segment(b,cols,lo,hi);
        long end;
        try{end=Math.addExact(pages,Math.multiplyExact(until-from,cols));}
        catch(ArithmeticException e){throw new IOException("ODS exceeds reader page address space",e);}
        if(end>Integer.MAX_VALUE)throw new IOException("ODS exceeds reader page address space");
        db.execSQL("INSERT INTO band VALUES(?,?,?,?,?,?,?,?)",new Object[]{b,pages,end,sheet,from,cols,rs,cs});
        bands=b;pages=end;
    }
    private NexusSpreadsheetGrid.Page page(int index)throws IOException{
        if(closed||index<0||index>=count)throw new IOException("ODS page unavailable");
        try(Cursor b=db.rawQuery("SELECT band.id,band.page0,band.page1,band.s,band.rb,band.cols,band.rs,band.cs,sheet.name,sheet.lastrow,sheet.lastcol FROM band JOIN sheet ON sheet.s=band.s WHERE page0<=? ORDER BY page0 DESC LIMIT 1",new String[]{Integer.toString(index)})){
            if(!b.moveToFirst()||index>=b.getLong(2))throw new IOException("ODS page band missing");
            long offset=index-b.getLong(1),columns=b.getLong(5),ordinal=offset%columns;
            try(Cursor segment=db.rawQuery("SELECT ord0,ord1,cb FROM segment WHERE band=? AND ord0<=? ORDER BY ord0 DESC LIMIT 1",
                new String[]{Long.toString(b.getLong(0)),Long.toString(ordinal)})){
                if(!segment.moveToFirst()||ordinal>=segment.getLong(1))throw new IOException("ODS page column missing");
                long rb=Math.addExact(b.getLong(4),offset/columns),cb=Math.addExact(segment.getLong(2),ordinal-segment.getLong(0));
                long r0=Math.addExact(Math.multiplyExact(rb,b.getLong(6)),1L),c0=Math.addExact(Math.multiplyExact(cb,b.getLong(7)),1L);
                long r1=r0+Math.min(b.getLong(9)-r0,b.getLong(6)-1L),c1=c0+Math.min(b.getLong(10)-c0,b.getLong(7)-1L);
                if(r1<r0||c1<c0)throw new IOException("ODS page lies outside the stored grid");
                return new NexusSpreadsheetGrid.Page(b.getInt(3),b.getString(8),r0,c0,r1,c1);
            }
        }
    }
    private List<NexusSpreadsheetGrid.Cell> window(NexusSpreadsheetGrid.Page p)throws IOException{
        int rows=Math.toIntExact(p.lastRow()-p.firstRow()+1),cols=Math.toIntExact(p.lastCol()-p.firstCol()+1);
        NexusSpreadsheetGrid.Cell[] cells=new NexusSpreadsheetGrid.Cell[Math.multiplyExact(rows,cols)];
        try(Cursor r=db.rawQuery("SELECT r0,r1,c0,c1,txt,f FROM run WHERE s=? AND r1>=? AND r0<=? AND c1>=? AND c0<=? ORDER BY r0,c0",
            new String[]{Integer.toString(p.sheet()),Long.toString(p.firstRow()),Long.toString(p.lastRow()),Long.toString(p.firstCol()),Long.toString(p.lastCol())})){
            while(r.moveToNext()){
                active();long r0=Math.max(r.getLong(0),p.firstRow()),r1=Math.min(r.getLong(1),p.lastRow());
                long c0=Math.max(r.getLong(2),p.firstCol()),c1=Math.min(r.getLong(3),p.lastCol());
                String text=r.getString(4),formula=r.getString(5);
                if((text.length()+(long)formula.length())>freeHeap()/16L)
                    throw new IOException("One ODS cell exceeds current reader working memory");
                for(long row=r0;row<=r1;row++){
                    for(long col=c0;col<=c1;col++){
                        int i=Math.toIntExact((row-p.firstRow())*cols+col-p.firstCol());
                        if(cells[i]!=null)throw new IOException("Overlapping repeated ODS cell coordinates");
                        cells[i]=new NexusSpreadsheetGrid.Cell(row,col,text,formula);
                        if(col==c1)break;
                    }
                    if(row==r1)break;
                }
            }
        }
        ArrayList<NexusSpreadsheetGrid.Cell> result=new ArrayList<>();
        for(NexusSpreadsheetGrid.Cell c:cells)if(c!=null)result.add(c);
        return result;
    }
    @Override public synchronized int count(){return count;}
    @Override public synchronized java.util.List<NexusSpreadsheetReading.SheetTab> sheetTabs()throws IOException{
        if(closed)throw new IOException("Spreadsheet is closed");
        java.util.ArrayList<NexusSpreadsheetReading.SheetTab> tabs=new java.util.ArrayList<>();
        try(Cursor row=db.rawQuery("SELECT min(band.page0),sheet.name FROM band JOIN sheet ON band.s=sheet.s GROUP BY sheet.s ORDER BY min(band.page0)",null)){
            while(row.moveToNext())tabs.add(new NexusSpreadsheetReading.SheetTab(row.getInt(0),row.getString(1)));
        }
        return tabs;
    }
    @Override public synchronized String label(int index){try{return NexusSpreadsheetGrid.label(page(index));}catch(IOException e){return "Worksheet";}}
    @Override public synchronized String html(int index)throws IOException{return NexusSpreadsheetGrid.html(page(index),this::window);}
    @Override public synchronized android.graphics.Bitmap firstPreview()throws IOException{
        if(closed)throw new IOException("Spreadsheet is closed");
        try(Cursor row=db.rawQuery("SELECT r.s,sheet.name,r.r0,r.c0,sheet.lastrow,sheet.lastcol FROM run r JOIN sheet ON sheet.s=r.s "+
            "WHERE length(trim(r.txt,char(9)||char(10)||char(13)||' '))>0 OR length(r.f)>0 ORDER BY r.s,r.r0,r.c0 LIMIT 1",null)){
            if(row.moveToFirst())return NexusSpreadsheetGrid.firstPreview(new NexusSpreadsheetGrid.Page(row.getInt(0),row.getString(1),
                row.getLong(2),row.getLong(3),row.getLong(4),row.getLong(5)),this::window);
        }
        return NexusSpreadsheetGrid.firstPreview(page(0),this::window,true);
    }
    @Override public synchronized void close()throws IOException{
        if(closed)return;closed=true;
        try{if(transaction){db.endTransaction();transaction=false;}db.close();}finally{scratch.close();}
    }
}

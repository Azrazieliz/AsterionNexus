package com.asterion.nexus;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

/** Contextual, read-only Gallery analysis. The direct provider belongs to
 * the open viewer and its revision gate. The index provider accepts only the
 * exact selected original and verified text projection; no global filename
 * search, web request, preference feedback, or original mutation occurs. */
public final class NexusDocumentComprehension {
    private NexusDocumentComprehension(){}
    public record Citation(int section,String title,String source,long startCodePoint,long endCodePoint,String coverage){}
    public record Result(String text,List<Citation> citations,String coverage,String method){}
    public interface SectionProvider {
        int count() throws Exception;
        String title(int section) throws Exception;
        String text(int section) throws Exception;
        default String coverage(int section)throws Exception{return "native_text";}
        /** Implement this for large logical chapters. Default is for already
         * bounded visual pages; no maximum document or section count. */
        default void read(int section,Consumer<String> target)throws Exception{
            String value=Objects.requireNonNull(text(section));for(int start=0;start<value.length();){int end=(int)Math.min((long)value.length(),start+8192L);
                if(end<value.length()&&Character.isHighSurrogate(value.charAt(end-1)))end--;target.accept(value.substring(start,end));start=end;}
        }
        default boolean structuredEvidence(int first,int last,Consumer<NexusDocumentComprehensionCore.Evidence> target,CancellationSignal stop)throws Exception{return false;}
        default boolean passageAddresses(){return true;}
        default void verify()throws Exception{}
    }
    private static long grant(){Runtime rt=Runtime.getRuntime();long free=rt.maxMemory()-(rt.totalMemory()-rt.freeMemory());return Math.max(16384L,Math.min(free/12,rt.maxMemory()/24));}
    private static NexusDocumentMeasureLedger.Factory measureLedger(Context context){
        if(context==null)return null;Context app=context.getApplicationContext();
        return (memory,cancellation)->{
            // Borrow the existing private scratch lease. The ledger unlinks
            // its files before writing any exact identity or decimal value;
            // no document-derived row survives an interrupted process.
            NexusSpreadsheetStream.Scratch lease=new NexusSpreadsheetStream.Scratch(app,"document-measure-sessions");
            return NexusDocumentMeasureLedger.open(lease.directory,()->NexusPhoneBudget.INSTANCE.spendable(lease.directory),memory,cancellation,lease);
        };
    }
    private static int[] range(int count,int first,int last)throws IOException{
        if(count<1)throw new IOException("No readable sections are available in this original.");
        if(first==-1&&last==-1)return new int[]{0,count-1};
        if(first<0||last<first||last>=count)throw new IOException("The selected section is not in this exact document projection.");return new int[]{first,last};
    }
    private static void scan(SectionProvider source,int first,int last,Consumer<NexusDocumentComprehensionCore.Evidence> receive,CancellationSignal signal)throws Exception{
        source.verify();if(source.structuredEvidence(first,last,receive,signal)){source.verify();signal.throwIfCanceled();return;}
        for(int i=first;i<=last;i++){
            signal.throwIfCanceled();String title=Objects.requireNonNull(source.title(i)),qualification=Objects.requireNonNull(source.coverage(i));
            // Even readable sections containing no text count toward scope.
            receive.accept(new NexusDocumentComprehensionCore.Evidence(new NexusDocumentComprehensionCore.Anchor(i,title,"",0,0,qualification),null));
            NexusDocumentComprehensionCore.Sentences parser=new NexusDocumentComprehensionCore.Sentences(i,title,qualification,receive);
            source.read(i,chunk->{signal.throwIfCanceled();parser.accept(chunk);});parser.finish();
        }source.verify();signal.throwIfCanceled();
    }
    private static Result result(NexusDocumentComprehensionCore.Output value,int count,int first,int last){
        List<Citation> refs=value.citations().stream().map(a->new Citation(a.section(),a.title(),a.source(),a.startCodePoint(),a.endCodePoint(),a.coverage())).toList();
        String scope=first==0&&last==count-1?"Entire selected text projection":"Sections "+(first+1)+"–"+(last+1)+" of "+count;
        String coverage=scope+" · "+value.sections()+" scanned · "+value.units()+" readable units"+
            (value.uncoveredSections()>0?" · "+value.uncoveredSections()+" OCR / incomplete text sections":"")+
            ". Diagrams, captions and graphics are covered only where their faithful text is in this projection.";
        return new Result(value.text(),refs,coverage,value.method());
    }
    public static Result analyze(SectionProvider source,int firstSection,int lastSection,String question,String priorQuestion,String detail,CancellationSignal cancellation)throws Exception{
        return analyze(null,source,firstSection,lastSection,question,priorQuestion,detail,cancellation);
    }
    public static Result analyze(Context app,SectionProvider source,int firstSection,int lastSection,String question,String priorQuestion,String detail,CancellationSignal cancellation)throws Exception{
        Objects.requireNonNull(source);Objects.requireNonNull(cancellation);cancellation.throwIfCanceled();source.verify();int count=source.count();int[] bounds=range(count,firstSection,lastSection);
        long analysisGrant=grant();NexusDocumentComprehensionCore.ProgressiveContext ranking=app==null?null:(q,selected,projection)->NexusDocumentComprehensionNative.progressive(app.getApplicationContext(),q,selected,projection,cancellation,Math.max(8192L,analysisGrant/3));
        return result(NexusDocumentComprehensionCore.analyzeProgressively(receive->scan(source,bounds[0],bounds[1],receive,cancellation),question,priorQuestion,
            NexusDocumentComprehensionCore.Detail.parse(detail),analysisGrant,ranking,cancellation::throwIfCanceled,measureLedger(app)),count,bounds[0],bounds[1]);
    }
    private record BookStamp(long stamp,int total,String state,String profile){}
    private record Section(String title,String coverage,long codePoints,long utf16){}
    /** Work is compared against the immutable selected location, not the
     * first Library copy with this SHA, and against each current index row. */
    private static final class Indexed implements SectionProvider,AutoCloseable {
        final Context app;final NexusRegistry.Item item;final CancellationSignal signal;final NexusBookIndex.DB helper;final SQLiteDatabase db;
        final BookStamp snapshot;final String profile;
        Indexed(Context context,NexusRegistry.Item item,CancellationSignal cancellation)throws IOException{
            app=context.getApplicationContext();this.item=item;signal=cancellation;profile=NexusDocumentTextIndex.profile(item.mime,item.displayName);
            helper=new NexusBookIndex.DB(app);db=helper.getReadableDatabase();
            try{verifyLocation();snapshot=stamp();}catch(IOException|RuntimeException failure){helper.close();throw failure;}
        }
        void verifyLocation()throws IOException{
            signal.throwIfCanceled();NexusRegistry.Item current=new NexusRegistry(app).findLocation(item.locationId,item.sha256);
            if(current==null||!current.registeredSelectionKey().equals(item.registeredSelectionKey()))throw new IOException("The selected original changed. Reopen it before analysis.");
        }
        BookStamp stamp()throws IOException{
            // A legacy digest not tied to this exact selected location does
            // not authorize reading another copy's derived text.
            try(Cursor c=db.rawQuery("SELECT updated,chapter_count,state,next_chapter,mime FROM books WHERE sha=? AND source_location=?",new String[]{item.sha256,Long.toString(item.locationId)},signal)){
                if(!c.moveToFirst())throw new IOException("The selected document's private reading index is not ready.");
                String state=c.getString(2);int total=c.getInt(1);
                if(total<1||c.getInt(3)!=total||!Set.of("complete","partial").contains(state)||!item.mime.equalsIgnoreCase(c.getString(4)))
                    throw new IOException("Private text preparation is not finished. Reopen Summarise or Ask after its reading index is ready.");
                if(profile!=null){NexusDocumentTextIndex.Binding b=NexusDocumentTextIndex.binding(db,item.sha256);
                    if(!NexusDocumentTextIndex.same(b,item,profile)||!b.ready()||!b.issued()||b.total()!=total)throw new IOException("The selected document projection is not completely prepared.");}
                return new BookStamp(c.getLong(0),total,state,profile);
            }
        }
        @Override public void verify()throws IOException{verifyLocation();if(!stamp().equals(snapshot))throw new IOException("The document index changed while reading. Retry on the current edition.");}
        @Override public int count(){return snapshot.total();}
        Section section(int page)throws IOException{
            if(page<0||page>=snapshot.total())throw new IOException("Section outside selected source");
            String sql="SELECT c.title,c.source_method,c.coverage,length(t.body),c.characters,instr(t.body,char(0)) FROM books b JOIN chapters c ON c.sha=b.sha JOIN book_text t ON t.docid=c.rowid WHERE b.sha=? AND b.source_location=? AND b.updated=? AND c.chapter=?";
            try(Cursor c=db.rawQuery(sql,args(page),signal)){
                if(!c.moveToFirst()||c.isNull(3)||c.getLong(3)<0||c.getLong(4)<0||c.getLong(5)!=0)throw new IOException("Text coverage is missing or cannot be read faithfully at section "+(page+1));
                if(profile!=null&&!NexusDocumentTextIndex.METHOD.equals(c.getString(1)))throw new IOException("Section is not from the selected native projection");
                String coverage=c.getString(2);if(coverage==null||coverage.isBlank())coverage="unconfirmed_text";
                return new Section(c.getString(0),coverage,c.getLong(3),c.getLong(4));
            }
        }
        String[] args(int page){return new String[]{item.sha256,Long.toString(item.locationId),Long.toString(snapshot.stamp()),Integer.toString(page)};}
        @Override public String title(int page)throws IOException{return section(page).title();}
        @Override public String coverage(int page)throws IOException{return section(page).coverage();}
        @Override public String text(int page)throws IOException{StringBuilder out=new StringBuilder();read(page,out::append);return out.toString();}
        @Override public void read(int page,Consumer<String> target)throws IOException{
            Section info=section(page);long from=1,chars=0;
            while(from<=info.codePoints()){
                signal.throwIfCanceled();int size=(int)Math.min(8192L,info.codePoints()-from+1);
                String sql="SELECT substr(t.body,?,?) FROM books b JOIN chapters c ON c.sha=b.sha JOIN book_text t ON t.docid=c.rowid WHERE b.sha=? AND b.source_location=? AND b.updated=? AND c.chapter=?";
                String[] base=args(page);try(Cursor c=db.rawQuery(sql,new String[]{Long.toString(from),Integer.toString(size),base[0],base[1],base[2],base[3]},signal)){
                    if(!c.moveToFirst()||c.isNull(0))throw new IOException("Selected document text changed");String chunk=c.getString(0);
                    if(chunk.codePointCount(0,chunk.length())!=size)throw new IOException("Inconsistent private text span");chars=Math.addExact(chars,chunk.length());target.accept(chunk);
                }from+=size;
            }
            if(chars!=info.utf16())throw new IOException("Complete section text coverage could not be established");
        }
        boolean grid(){return NexusSpreadsheetTextIndex.grid(profile);}
        /** Grid cells retain exact row/column identity from the accepted
         * spreadsheet index. A cached value is never a computed formula.
         * Infer a working metric from first nonempty row (not a header fact).
         * Group values only under that column, never by arbitrary cell order. */
        void scanGrid(int first,int last,Consumer<NexusDocumentComprehensionCore.Evidence> target)throws IOException{
            final Map<Long,NexusDocumentComprehensionCore.Anchor> headers=new HashMap<>();int sheet=-1;long headerRow=-1,lastRow=-1;String rowLabel="";NexusDocumentComprehensionCore.Anchor rowWitness=null;
            final long memory=grant()/8;long retained=0;boolean headersComplete=true,rowLabelComplete=true;int passed=first;
            // Single indexed sequential traversal. Only selected fields plus
            // header cells and row labels needed to understand those fields
            // are read; no per-cell full FTS or directory rescans.
            String sql="SELECT g.chapter,g.sheet,g.sheet_name,g.r,g.c,g.field,g.part,g.start_cp,g.points,g.body_sha,c.characters,t.body,c.coverage,"+
                "EXISTS(SELECT 1 FROM native_grid_locations nx WHERE nx.sha=g.sha AND nx.chapter=g.chapter+1 AND nx.sheet=g.sheet AND nx.r=g.r AND nx.c=g.c AND nx.field=g.field) "+
                "FROM native_grid_locations g JOIN chapters c ON c.sha=g.sha AND c.chapter=g.chapter JOIN book_text t ON t.docid=c.rowid JOIN books b ON b.sha=g.sha "+
                "WHERE g.sha=? AND b.source_location=? AND b.updated=? AND c.source_method=? AND g.chapter<=? AND (g.chapter>=? OR "+
                "g.r=(SELECT min(h.r) FROM native_grid_locations h WHERE h.sha=g.sha AND h.sheet=g.sheet)) ORDER BY g.chapter";
            // SQLite may otherwise repeat the correlated header lookup per
            // input cell. Materialize one header row identity per sheet.
            sql="WITH heads AS (SELECT sheet,min(r) AS first_row FROM native_grid_locations WHERE sha=? GROUP BY sheet) "+
                sql.replace("g.r=(SELECT min(h.r) FROM native_grid_locations h WHERE h.sha=g.sha AND h.sheet=g.sheet)","g.r=(SELECT first_row FROM heads WHERE heads.sheet=g.sheet)");
            String[] args={item.sha256,item.sha256,Long.toString(item.locationId),Long.toString(snapshot.stamp()),NexusDocumentTextIndex.METHOD,Integer.toString(last),Integer.toString(first)};
            try(Cursor c=db.rawQuery(sql,args,signal)){
                while(c.moveToNext()){
                    signal.throwIfCanceled();int i=c.getInt(0),table=c.getInt(1);String tableName=c.getString(2);long row=c.getLong(3),column=c.getLong(4);String field=c.getString(5);int part=c.getInt(6);String literal=c.getString(11);
                    long cellStart=c.getLong(7),cellPoints=c.getLong(8);
                    if(literal==null||literal.length()!=c.getLong(10)||cellStart<1||cellPoints<0||!Set.of("value","formula","empty").contains(field)||NexusSpreadsheetTextIndex.displayedPoints(field,cellStart,cellPoints)!=literal.codePointCount(0,literal.length())||!NexusOriginalStore.sourceKey(literal).equals(c.getString(9)))throw new IOException("Indexed spreadsheet cell changed");
                    long cellOffset=NexusSpreadsheetTextIndex.displayedStart(field,cellStart),cellEnd=Math.addExact(cellOffset,NexusSpreadsheetTextIndex.displayedPoints(field,cellStart,cellPoints));
                    if(table!=sheet){sheet=table;headers.clear();retained=0;headerRow=-1;lastRow=-1;headersComplete=true;}
                    if(row!=lastRow){lastRow=row;rowLabel="";rowWitness=null;rowLabelComplete=true;}
                    boolean value=field.equals("value");boolean multipart=part!=0||c.getInt(13)!=0;
                    String title=tableName+" · "+NexusSpreadsheetGrid.column(column)+row;if(field.equals("formula"))title+=" · stored formula";
                    String coverage=c.getString(12);if(coverage==null||coverage.isBlank())coverage="unconfirmed_grid_text";
                    NexusDocumentComprehensionCore.Anchor anchor=new NexusDocumentComprehensionCore.Anchor(i,title,literal,cellOffset,cellEnd,coverage);
                    if(value&&part==0&&headerRow<0)headerRow=row;
                    if(value&&part==0&&row==headerRow){
                        long size=128L+literal.length()*2L;if(size>memory-retained){headersComplete=false;headers.clear();}
                        else if(headersComplete&&!multipart&&literal.codePoints().anyMatch(Character::isLetter)&&coverage.equals("native_text")){headers.put(column,anchor);retained+=size;}
                    }else if(value&&column==1){if(part==0&&!multipart){rowLabel=literal.strip();rowWitness=anchor;}else rowLabelComplete=false;}
                    if(i<first)continue;
                    if(i!=passed++)throw new IOException("Missing selected spreadsheet field");
                    NexusDocumentComprehensionCore.Anchor headerWitness=headersComplete&&row!=headerRow&&!multipart?headers.get(column):null;
                    String header=headerWitness==null?"":headerWitness.source().strip();
                    // Keep the true column witness on a recorded aggregate;
                    // the reducer's explicit source row role excludes it from detail arithmetic.
                    String symbol=header.matches("(?i).*\\(USD\\).*")?"USD":header.matches("(?i).*\\(EUR\\).*")?"EUR":header.matches("(?i).*\\(GBP\\).*")?"GBP":header.contains("%")?"%":"";
                    if(!headersComplete||!rowLabelComplete)anchor=new NexusDocumentComprehensionCore.Anchor(i,title,literal,cellOffset,cellEnd,"unconfirmed_grid_headers");
                    else if(multipart&&value)anchor=new NexusDocumentComprehensionCore.Anchor(i,title,literal,cellOffset,cellEnd,"unconfirmed_grid_text");
                    target.accept(new NexusDocumentComprehensionCore.Evidence(anchor,new NexusDocumentComprehensionCore.Cell(tableName,row,column,field,header,rowLabel,symbol,headerWitness,rowWitness)));
                }
            }
            if(passed!=last+1)throw new IOException("Selected spreadsheet coverage incomplete");verify();
        }
        @Override public void close(){helper.close();}
    }
    public static Result analyze(Context context,NexusRegistry.Item item,int firstSection,int lastSection,String question,String priorQuestion,String detail,CancellationSignal cancellation)throws Exception{
        Objects.requireNonNull(item);Objects.requireNonNull(cancellation);if(!NexusBookIndex.privateTextSupported(item.mime,item.displayName))throw new IOException("No private document projection is available for this format. Open its direct readable viewer.");
        Indexed source;
        try{source=new Indexed(context,item,cancellation);}catch(IOException unprepared){
            cancellation.throwIfCanceled();NexusBookIndex index=new NexusBookIndex(context);index.enqueue(item);throw unprepared;
        }
        try(source){
            if(!source.grid())return analyze(context,source,firstSection,lastSection,question,priorQuestion,detail,cancellation);
            int[] range=range(source.count(),firstSection,lastSection);long analysisGrant=grant();NexusDocumentComprehensionCore.ProgressiveContext ranking=(q,selected,projection)->NexusDocumentComprehensionNative.progressive(context.getApplicationContext(),q,selected,projection,cancellation,Math.max(8192L,analysisGrant/3));
            return result(NexusDocumentComprehensionCore.analyzeProgressively(receiver->source.scanGrid(range[0],range[1],receiver),question,priorQuestion,
                NexusDocumentComprehensionCore.Detail.parse(detail),analysisGrant,ranking,cancellation::throwIfCanceled,measureLedger(context)),source.count(),range[0],range[1]);
        }
    }
}

package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import java.util.Objects;

/** Search section ordinals belong to exact stored cell fields, never to
 * memory-dependent grid viewport ordinals. Each chunk retains its own
 * coordinates, Unicode range and body witness. No formula is executed. */
final class NexusSpreadsheetTextIndex {
    static final String XLSX="native_projection_v1:grid_xlsx",CSV="native_projection_v1:grid_csv",XLS="native_projection_v1:grid_xls";
    private NexusSpreadsheetTextIndex(){}
    static boolean grid(String profile){return XLSX.equals(profile)||CSV.equals(profile)||XLS.equals(profile);}
    static void install(SQLiteDatabase db){
        db.execSQL("CREATE TABLE IF NOT EXISTS native_grid_locations(sha TEXT NOT NULL,chapter INTEGER NOT NULL,sheet INTEGER NOT NULL,"+
            "sheet_name TEXT NOT NULL,r INTEGER NOT NULL,c INTEGER NOT NULL,field TEXT NOT NULL,part INTEGER NOT NULL,"+
            "start_cp INTEGER NOT NULL,points INTEGER NOT NULL,body_sha TEXT NOT NULL,PRIMARY KEY(sha,chapter)) WITHOUT ROWID");
        db.execSQL("CREATE TRIGGER IF NOT EXISTS native_grid_removed AFTER DELETE ON books BEGIN DELETE FROM native_grid_locations WHERE sha=old.sha; END");
    }
    record Cell(int sheet,String sheetName,long row,long column,String field,int part,long start,int points,String digest){
        Cell{
            if(sheet<1||sheetName==null||row<1||column<1||!java.util.Set.of("value","formula","empty").contains(field)
                ||part<0||start<1||points<0||!digest.matches("[0-9a-f]{64}")||("empty".equals(field)&&(points!=0||part!=0)))
                throw new IllegalArgumentException("Invalid spreadsheet cell index witness");
        }
        boolean sameField(Cell other){return other!=null&&sheet==other.sheet&&sheetName.equals(other.sheetName)&&row==other.row&&column==other.column&&field.equals(other.field);}
        String label(){return sheetName+" · "+NexusSpreadsheetGrid.column(column)+row;}
        long displayStart(){return displayedStart(field,start);}
        long displayPoints(){return displayedPoints(field,start,points);}
    }
    record Match(Cell first,Cell continuation){
        Match{
            Objects.requireNonNull(first);
            if(continuation!=null&&(!first.sameField(continuation)||Math.addExact(first.part,1)!=continuation.part||
                Math.addExact(first.start,(long)first.points)!=continuation.start))
                throw new IllegalArgumentException("Spreadsheet search crossed unrelated fields");
        }
    }
    // Formula index coordinates count the actual stored raw formula. The
    // first projected part also presents the literal leading '=' exactly
    // once; subsequent parts therefore start one displayed scalar later.
    static long displayedStart(String field,long start){return field.equals("formula")&&start>1?start:start-1;}
    static long displayedPoints(String field,long start,long points){return Math.addExact(points,field.equals("formula")&&start==1?1:0);}
    /** Rebind a document-analysis citation to the exact cell field address.
     * An ordinal alone is never authority after an index reconstruction. */
    static Match cited(Match current,String title,String source,long startCodePoint,long endCodePoint)throws IOException{
        Cell first=current.first();String expectedTitle=first.label()+(first.field().equals("formula")?" · stored formula":"");
        long start=first.displayStart(),end=Math.addExact(start,first.displayPoints());
        if(current.continuation()!=null||first.field().equals("empty")||!expectedTitle.equals(title)||source==null||
            startCodePoint<start||endCodePoint<startCodePoint||endCodePoint>end||source.codePointCount(0,source.length())!=endCodePoint-startCodePoint)
            throw new IOException("Cited spreadsheet address no longer matches the original index");
        if(startCodePoint==start&&endCodePoint==end&&!first.digest().equals(NexusOriginalStore.sourceKey(source)))throw new IOException("Cited spreadsheet field changed");
        return current;
    }
    /** A partial machine-observed paragraph may cite only some of a cell's
     * displayed part. Read its exact source from the current spreadsheet,
     * not the possibly changed private index or a synthetic formula. */
    static void verifyCitedText(Match current,String actual,String source,long startCodePoint,long endCodePoint)throws IOException{
        Cell first=current.first();long start=first.displayStart(),points=first.displayPoints();
        if(actual==null||source==null||actual.codePointCount(0,actual.length())!=points||!NexusOriginalStore.sourceKey(actual).equals(first.digest())||
            startCodePoint<start||endCodePoint<startCodePoint||endCodePoint>Math.addExact(start,points))throw new IOException("Cited spreadsheet field changed");
        int from=actual.offsetByCodePoints(0,Math.toIntExact(startCodePoint-start));
        int to=actual.offsetByCodePoints(0,Math.toIntExact(endCodePoint-start));
        if(!actual.substring(from,to).equals(source))throw new IOException("Exact cited spreadsheet passage changed");
    }
    static void stage(SQLiteDatabase db,String sha,int chapter,Cell cell,String body){
        if(!db.inTransaction()||!NexusOriginalStore.sourceKey(body).equals(cell.digest()))throw new IllegalStateException("Unbound spreadsheet text");
        db.execSQL("INSERT INTO native_grid_locations(sha,chapter,sheet,sheet_name,r,c,field,part,start_cp,points,body_sha) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            new Object[]{sha,chapter,cell.sheet(),cell.sheetName(),cell.row(),cell.column(),cell.field(),cell.part(),cell.start(),cell.points(),cell.digest()});
    }
    static boolean complete(SQLiteDatabase db,String sha,int total){
        try(Cursor row=db.rawQuery("SELECT count(*),min(chapter),max(chapter) FROM native_grid_locations WHERE sha=?",new String[]{sha})){
            return row.moveToFirst()&&row.getLong(0)==total&&(total==0||row.getInt(1)==0&&row.getInt(2)==total-1);
        }
    }
    private static Cell cell(SQLiteDatabase db,String sha,int chapter)throws IOException{
        try(Cursor row=db.rawQuery("SELECT g.sheet,g.sheet_name,g.r,g.c,g.field,g.part,g.start_cp,g.points,g.body_sha,c.characters,t.body "+
            "FROM native_grid_locations g JOIN chapters c ON c.sha=g.sha AND c.chapter=g.chapter "+
            "JOIN book_text t ON t.docid=c.rowid WHERE g.sha=? AND g.chapter=? AND c.source_method='native_projection_v1'",
            new String[]{sha,Integer.toString(chapter)})){
            if(!row.moveToFirst())throw new IOException("Indexed spreadsheet cell unavailable");
            String body=row.getString(10),digest=row.getString(8);
            if(body==null||body.length()!=row.getInt(9)||!NexusOriginalStore.sourceKey(body).equals(digest))
                throw new IOException("Indexed spreadsheet cell text changed");
            return new Cell(row.getInt(0),row.getString(1),row.getLong(2),row.getLong(3),row.getString(4),row.getInt(5),
                row.getLong(6),row.getInt(7),digest);
        }
    }
    static Match match(SQLiteDatabase db,NexusRegistry.Item item,int chapter,boolean crosses)throws IOException{
        String profile=NexusDocumentTextIndex.profile(item.mime,item.displayName);
        if(!grid(profile)||chapter<0)throw new IOException("Not a spreadsheet text selection");
        NexusDocumentTextIndex.Binding binding=NexusDocumentTextIndex.binding(db,item.sha256);
        if(!NexusDocumentTextIndex.same(binding,item,profile)||!binding.ready()||chapter>=binding.total()||
            (crosses&&chapter>=binding.total()-1))throw new IOException("Spreadsheet text index belongs to a different original");
        Cell first=cell(db,item.sha256,chapter);
        return new Match(first,crosses?cell(db,item.sha256,chapter+1):null);
    }
}

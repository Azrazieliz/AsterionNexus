package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteCursor;
import java.io.*;
import java.util.*;
import java.nio.charset.*;
import java.util.function.BooleanSupplier;
import static com.asterion.nexus.NexusStructuredProjection.*;

/** Inspect an explicitly selected SQLite snapshot. No SQL or extension
 * supplied by the file is executed; views/virtual tables remain schema facts.
 * The only copy is a private seekable temporary file owned by the reader. */
final class NexusStructuredDatabase {
    private NexusStructuredDatabase(){}
    private static final Position LOGICAL=new Position(-1,-1,-1);
    private static String quote(String n){return "\""+n.replace("\"","\"\"")+"\"";}
    private static String path(String table){return "/"+table.replace("~","~0").replace("/","~1");}
    private static void active(BooleanSupplier stop)throws IOException{
        if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Database inspection cancelled");
    }
    static void inspect(InputStream source,File original,Sink out,BooleanSupplier stop)throws Exception{
        long n=0;
        try(FileOutputStream file=new FileOutputStream(original)){
            byte[] header=source.readNBytes(16);
            if(!java.util.Arrays.equals(header,"SQLite format 3\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
                throw new IOException("Selected database is not SQLite format 3");
            file.write(header);n=header.length;
            byte[] buffer=new byte[65536];
            for(int read;(read=source.read(buffer))>=0;){
                active(stop);
                if(read==0)throw new EOFException("Incomplete database read");
                file.write(buffer,0,read);n+=read;
                if((n&0xfffff)<read)NexusSpreadsheetStream.available(original.getParentFile());
            }
            file.getFD().sync();
        }
        try(SQLiteDatabase db=SQLiteDatabase.openDatabase(original.getAbsolutePath(),null,
                SQLiteDatabase.OPEN_READONLY|SQLiteDatabase.NO_LOCALIZED_COLLATORS)){
            // Disable trusted schema features when this SQLite version
            // supports the pragma; no user SQL or extension is authorized.
            try{db.execSQL("PRAGMA trusted_schema=OFF");}catch(android.database.sqlite.SQLiteException ignored){}
            Charset encoding=StandardCharsets.UTF_8;
            try(Cursor enc=db.rawQuery("PRAGMA encoding",null)){
                if(enc.moveToFirst())encoding=Charset.forName(enc.getString(0));
            }
            // Restrict inspection to ordinary stored tables. The schema SQL is
            // displayed verbatim, not executed or replayed in another database.
            emit(out,"","Snapshot",Kind.NOTICE,"Read-only selected SQLite snapshot; separate journal/WAL files are not implicitly imported.",LOGICAL);
            try(Cursor schema=db.rawQuery("SELECT type,name,tbl_name,sql FROM sqlite_master ORDER BY rowid",null)){
                while(schema.moveToNext()){
                    active(stop);
                    String type=schema.getString(0),table=schema.getString(1),owner=schema.getString(2),sql=schema.getString(3);
                    String root=path(table);
                    emit(out,root,table,Kind.OBJECT,type,LOGICAL);
                    emit(out,root+"/schema/type","Type",Kind.STRING,type,LOGICAL);
                    emit(out,root+"/schema/owner","Table",owner==null?Kind.NULL:Kind.STRING,owner==null?"null":owner,LOGICAL);
                    emit(out,root+"/schema/sql","Definition",sql==null?Kind.NULL:Kind.SCHEMA,sql==null?"null":sql,LOGICAL);
                    if(!"table".equals(type)||sql==null||sql.stripLeading().toUpperCase(Locale.ROOT).startsWith("CREATE VIRTUAL")){
                        emit(out,root,"Schema only",Kind.NOTICE,"No view, trigger, index or virtual table is executed.",LOGICAL);continue;
                    }
                    final TableColumns columns;
                    try{columns=tableColumns(db,table);}
                    catch(android.database.sqlite.SQLiteException unavailable){emit(out,root,"Unreadable rows",Kind.NOTICE,"Exact stored-column inventory is unavailable; the original schema remains accessible.",LOGICAL);continue;}
                    // A virtual generated column is an expression in the
                    // selected untrusted schema, not a stored source value.
                    // Its exact definition remains in /schema/sql; never run
                    // it merely to display the database. Stored generated
                    // columns retain their actual persisted bytes.
                    for(String name:columns.virtual())emit(out,root+"/schema/virtual/"+path(name).substring(1),name,Kind.NOTICE,"Computed expression, not a stored cell; see exact schema definition.",LOGICAL);
                    if(columns.stored().isEmpty())continue;
                    try{
                        if(inspectRowid(db,table,root,encoding,out,stop,columns)||inspectWithoutRowid(db,table,root,encoding,out,stop,columns))continue;
                    }catch(android.database.sqlite.SQLiteException failure){
                        emit(out,root,"Unreadable rows",Kind.NOTICE,"Some rows could not be inspected with the selected SQLite reader: "+failure.getClass().getSimpleName(),LOGICAL);
                        continue;
                    }
                    // Unsupported custom collations or unusual very wide
                    // tables retain the read-only cursor fallback, with
                    // explicit unreadable row reporting rather than hidden
                    // data removal. Ordinary WITHOUT ROWID tables use the
                    // exact primary-key projection above.
                    try(Cursor rows=db.rawQuery("SELECT "+String.join(",",columns.stored().stream().map(NexusStructuredDatabase::quote).collect(java.util.stream.Collectors.toList()))+" FROM "+quote(table),null)){
                        long row=0;
                        String[] cols=rows.getColumnNames();
                        while(rows.moveToNext()){
                            active(stop);
                            String record=root+"/rows/"+row;
                            emit(out,record,"Row "+(++row),Kind.ROW,"",LOGICAL);
                            for(int c=0;c<cols.length;c++){
                                active(stop);
                                String name=cols[c],location=record+"/"+c;
                                switch(rows.getType(c)){
                                    case Cursor.FIELD_TYPE_NULL -> emit(out,location,name,Kind.NULL,"null",LOGICAL);
                                    case Cursor.FIELD_TYPE_INTEGER -> emit(out,location,name,Kind.NUMBER,Long.toString(rows.getLong(c)),LOGICAL);
                                    case Cursor.FIELD_TYPE_FLOAT -> {
                                        double value=rows.getDouble(c);
                                        emit(out,location,name,Kind.NUMBER,Double.toString(value),LOGICAL);
                                        emit(out,location+"/binary64",name+" (IEEE 754)",Kind.BINARY,Long.toUnsignedString(Double.doubleToRawLongBits(value),16),LOGICAL);
                                    }
                                    case Cursor.FIELD_TYPE_STRING -> emit(out,location,name,Kind.STRING,rows.getString(c),LOGICAL);
                                    case Cursor.FIELD_TYPE_BLOB -> {
                                        byte[] blob=rows.getBlob(c);int part=1;
                                        if(blob.length==0)out.accept(new Fact(location,name,Kind.BINARY,"",LOGICAL,1,true));
                                        for(int at=0;at<blob.length;){
                                            active(stop);int end=Math.min(blob.length,at+CHUNK/2);
                                            StringBuilder hex=new StringBuilder((end-at)*2);
                                            for(int i=at;i<end;i++){int b=blob[i]&255;hex.append(Character.forDigit(b>>>4,16)).append(Character.forDigit(b&15,16));}
                                            out.accept(new Fact(location,name,Kind.BINARY,hex.toString(),LOGICAL,part++,end==blob.length));at=end;
                                        }
                                    }
                                    default -> throw new IOException("Unknown SQLite cell type at "+location);
                                }
                            }
                        }
                    }catch(android.database.sqlite.SQLiteException failure){
                        // A damaged/oversized cell is not grounds for losing
                        // other tables. This table is marked incomplete.
                        emit(out,root,"Unreadable rows",Kind.NOTICE,"Some rows could not be inspected with the read-only SQLite cursor: "+failure.getClass().getSimpleName(),LOGICAL);
                    }
                }
            }
        }
        // Keep only the projection, not a local database original.
        if(!original.delete()&&original.exists())throw new IOException("Could not release temporary database snapshot");
    }
    private record TableColumns(List<String> stored,List<String> virtual,List<String> all){}
    private static TableColumns tableColumns(SQLiteDatabase db,String table){
        List<String> stored=new ArrayList<>(),virtual=new ArrayList<>(),all=new ArrayList<>();
        try(Cursor c=db.rawQuery("PRAGMA table_xinfo("+quote(table)+")",null)){
            int name=c.getColumnIndex("name"),hidden=c.getColumnIndex("hidden");
            if(name<0||hidden<0)throw new android.database.sqlite.SQLiteException("Exact stored-column inventory unavailable");
            while(c.moveToNext()){
                String column=c.getString(name);if(column==null)throw new android.database.sqlite.SQLiteException("Unnamed database column");
                all.add(column);int type=c.getInt(hidden);
                if(type==0||type==3)stored.add(column);else virtual.add(column);
            }
        }
        return new TableColumns(List.copyOf(stored),List.copyOf(virtual),List.copyOf(all));
    }
    /** Typical SQLite tables expose a stable rowid. Retrieve storage
     * classes and byte lengths first; large cells are incrementally read by
     * exact rowid and offset rather than overflowing a CursorWindow. */
    private static boolean inspectRowid(SQLiteDatabase db,String table,String root,Charset encoding,Sink out,BooleanSupplier stop,TableColumns columns)throws IOException{
        List<String> names=columns.stored();
        if(names.isEmpty())return false;
        String id=null;
        for(String candidate:List.of("rowid","_rowid_","oid")){
            if(columns.all().stream().anyMatch(x->x.equalsIgnoreCase(candidate)))continue;
            try(Cursor probe=db.rawQuery("SELECT "+candidate+" FROM "+quote(table)+" LIMIT 0",null)){
                probe.getColumnNames();id=candidate;break;
            }catch(android.database.sqlite.SQLiteException unavailable){}
        }
        if(id==null)return false;
        // SQLite's result-column limit is a per-statement limit, not a
        // limit on source table width. Keep the dense cursor fast path and
        // inspect wider rows in bounded, exact-key column windows.
        if(names.size()>600)return inspectWideRowid(db,table,root,encoding,out,stop,names,id);
        int cellWindow=Math.max(128,524288/names.size());
        StringBuilder query=new StringBuilder("SELECT ").append(id);
        for(String name:names){
            String col=quote(name),type="typeof("+col+")",bytes="length(CAST("+col+" AS BLOB))";
            query.append(',').append(type).append(',').append(bytes)
                .append(",CASE WHEN ").append(type).append(" IN ('integer','real','null') THEN ").append(col)
                .append(" WHEN ").append(bytes).append("<=").append(cellWindow).append(" THEN CAST(").append(col).append(" AS BLOB) ELSE NULL END");
        }
        query.append(" FROM ").append(quote(table));
        try(Cursor rows=db.rawQuery(query.toString(),null)){
            long row=0;
            while(rows.moveToNext()){
                active(stop);long rowid=rows.getLong(0);String record=root+"/rowid/"+rowid;
                emit(out,record,"Row "+(++row),Kind.ROW,"rowid "+rowid,LOGICAL);
                for(int c=0;c<names.size();c++){
                    active(stop);
                    int base=1+c*3;String type=rows.getString(base),name=names.get(c),location=record+"/"+c;
                    long size=rows.getLong(base+1);
                    switch(type){
                        case "null" -> emit(out,location,name,Kind.NULL,"null",LOGICAL);
                        case "integer" -> emit(out,location,name,Kind.NUMBER,Long.toString(rows.getLong(base+2)),LOGICAL);
                        case "real" -> {
                            double value=rows.getDouble(base+2);
                            emit(out,location,name,Kind.NUMBER,Double.toString(value),LOGICAL);
                            emit(out,location+"/binary64",name+" (IEEE 754)",Kind.BINARY,Long.toUnsignedString(Double.doubleToRawLongBits(value),16),LOGICAL);
                        }
                        case "text","blob" -> {
                            String column=quote(name),rowAlias=id;
                            java.util.function.Supplier<InputStream> input=size<=cellWindow?
                                ()->new ByteArrayInputStream(rows.getBlob(base+2)):
                                ()->new CellBytes(db,table,column,rowAlias,rowid,size,stop);
                            if(type.equals("blob"))try(InputStream bytes=input.get()){hex(out,location,name,bytes,stop);}
                            else{
                                try(InputStream bytes=input.get();Reader reader=new InputStreamReader(bytes,encoding.newDecoder()
                                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))){
                                    text(out,location,name,reader,stop);
                                }catch(CharacterCodingException invalid){
                                    emit(out,location,name,Kind.NOTICE,"Invalid stored text encoding; exact storage bytes follow.",LOGICAL);
                                    try(InputStream bytes=input.get()){hex(out,location+"/storage-bytes",name,bytes,stop);}
                                }
                            }
                        }
                        default -> throw new IOException("Unknown SQLite storage class at "+location);
                    }
                }
            }
        }
        return true;
    }
    /** SQLite's WITHOUT ROWID b-tree stores rows directly by its declared
     * primary key. Use a single bounded metadata/short-cell cursor and fetch
     * oversized cells through that actual composite typed key. A key that
     * itself exceeds the current cursor window still has an exact ordinal
     * in this immutable selected snapshot; only that exceptional large cell
     * needs a key-ordered ordinal replay. No table is copied or modified. */
    private static boolean inspectWithoutRowid(SQLiteDatabase db,String table,String root,Charset encoding,Sink out,BooleanSupplier stop,TableColumns columns)throws IOException {
        boolean exact=false;
        try(Cursor c=db.rawQuery("PRAGMA table_list",null)){
            int schema=c.getColumnIndex("schema"),name=c.getColumnIndex("name"),wr=c.getColumnIndex("wr");
            if(schema<0||name<0||wr<0)return false;
            while(c.moveToNext())if("main".equals(c.getString(schema))&&table.equals(c.getString(name))){exact=c.getInt(wr)==1;break;}
        }catch(android.database.sqlite.SQLiteException unavailable){return false;}
        if(!exact)return false;
        TreeMap<Integer,String> keys=new TreeMap<>();
        try(Cursor c=db.rawQuery("PRAGMA table_xinfo("+quote(table)+")",null)){
            int order=c.getColumnIndex("pk"),name=c.getColumnIndex("name");
            if(order<0||name<0)return false;
            while(c.moveToNext()){int n=c.getInt(order);if(n>0)keys.put(n,c.getString(name));}
        }
        if(keys.isEmpty())return false;
        List<String> names=columns.stored();
        if(names.isEmpty()||!names.containsAll(keys.values()))return false;
        int cellWindow=Math.max(128,524288/names.size());
        // A PRIMARY KEY term may override its column's default collation
        // and direction. Use its actual index roster both for equality and
        // ordered fallback; default collation could otherwise join distinct
        // case-sensitive primary keys or choose the wrong ordinal.
        String index=null;
        try(Cursor c=db.rawQuery("PRAGMA index_list("+quote(table)+")",null)){
            int origin=c.getColumnIndex("origin"),name=c.getColumnIndex("name");
            if(origin<0||name<0)return false;
            while(c.moveToNext())if("pk".equals(c.getString(origin))){index=c.getString(name);break;}
        }
        if(index==null)return false;
        TreeMap<Integer,String> expressions=new TreeMap<>(),directions=new TreeMap<>();
        try(Cursor c=db.rawQuery("PRAGMA index_xinfo("+quote(index)+")",null)){
            int seq=c.getColumnIndex("seqno"),name=c.getColumnIndex("name"),coll=c.getColumnIndex("coll"),desc=c.getColumnIndex("desc"),key=c.getColumnIndex("key");
            if(seq<0||name<0||coll<0||desc<0||key<0)return false;
            while(c.moveToNext())if(c.getInt(key)==1){
                int n=c.getInt(seq)+1;String column=c.getString(name),collation=c.getString(coll);
                if(column==null||!column.equals(keys.get(n))||collation==null)return false;
                String expression=quote(column)+" COLLATE "+quote(collation);
                expressions.put(n,expression);directions.put(n,expression+(c.getInt(desc)==1?" DESC":" ASC"));
            }
        }
        if(!expressions.keySet().equals(keys.keySet()))return false;
        String order=String.join(",",directions.values());
        String where=String.join(" AND ",expressions.values().stream().map(n->n+"=?").collect(java.util.stream.Collectors.toList()));
        int[] keyColumns=keys.values().stream().mapToInt(names::indexOf).toArray();
        if(names.size()>600)return inspectWidePrimary(db,table,root,encoding,out,stop,names,new ArrayList<>(keys.values()),where,order);
        StringBuilder query=new StringBuilder("SELECT ");
        for(int i=0;i<names.size();i++){
            if(i>0)query.append(',');String col=quote(names.get(i)),type="typeof("+col+")",bytes="length(CAST("+col+" AS BLOB))";
            query.append(type).append(',').append(bytes).append(",CASE WHEN ").append(type).append(" IN ('integer','real','null') THEN ").append(col)
                .append(" WHEN ").append(bytes).append("<=").append(cellWindow).append(" THEN CAST(").append(col).append(" AS BLOB) ELSE NULL END");
        }
        query.append(" FROM ").append(quote(table)).append(" ORDER BY ").append(order);
        try(Cursor rows=db.rawQuery(query.toString(),null)){
            long row=0;
            while(rows.moveToNext()){
                active(stop);long ordinal=row++;String record=root+"/pk-row/"+ordinal;
                emit(out,record,"Row "+row,Kind.ROW,"Primary-key order; original key values follow",LOGICAL);
                Object[] identity=new Object[keyColumns.length];boolean bindable=true;
                for(int k=0;k<keyColumns.length;k++){
                    int base=keyColumns[k]*3;String type=rows.getString(base);long size=rows.getLong(base+1);
                    switch(type){
                        case "integer" -> identity[k]=rows.getLong(base+2);
                        case "real" -> identity[k]=rows.getDouble(base+2);
                        case "blob","text" -> {
                            if(size>cellWindow){bindable=false;break;}
                            byte[] raw=rows.getBlob(base+2);if(raw==null){bindable=false;break;}
                            if(type.equals("blob"))identity[k]=raw;
                            else try{identity[k]=encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                                    .decode(java.nio.ByteBuffer.wrap(raw)).toString();}
                                catch(CharacterCodingException invalid){bindable=false;}
                        }
                        default -> bindable=false;
                    }
                }
                final Object[] locator=bindable?identity:null;
                for(int c=0;c<names.size();c++){
                    active(stop);int base=c*3;String type=rows.getString(base),name=names.get(c),location=record+"/"+c;
                    long size=rows.getLong(base+1);
                    switch(type){
                        case "null" -> emit(out,location,name,Kind.NULL,"null",LOGICAL);
                        case "integer" -> emit(out,location,name,Kind.NUMBER,Long.toString(rows.getLong(base+2)),LOGICAL);
                        case "real" -> {
                            double value=rows.getDouble(base+2);emit(out,location,name,Kind.NUMBER,Double.toString(value),LOGICAL);
                            emit(out,location+"/binary64",name+" (IEEE 754)",Kind.BINARY,Long.toUnsignedString(Double.doubleToRawLongBits(value),16),LOGICAL);
                        }
                        case "text","blob" -> {
                            String col=quote(name);
                            java.util.function.Supplier<InputStream> input=size<=cellWindow?
                                ()->new ByteArrayInputStream(rows.getBlob(base+2)):
                                ()->new CompositeCellBytes(db,table,col,where,order,locator,ordinal,size,stop);
                            if(type.equals("blob"))try(InputStream bytes=input.get()){hex(out,location,name,bytes,stop);}
                            else{
                                try(InputStream bytes=input.get();Reader reader=new InputStreamReader(bytes,encoding.newDecoder()
                                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))){text(out,location,name,reader,stop);}
                                catch(CharacterCodingException invalid){
                                    emit(out,location,name,Kind.NOTICE,"Invalid stored text encoding; exact storage bytes follow.",LOGICAL);
                                    try(InputStream bytes=input.get()){hex(out,location+"/storage-bytes",name,bytes,stop);}
                                }
                            }
                        }
                        default -> throw new IOException("Unknown SQLite storage class at "+location);
                    }
                }
            }
        }
        return true;
    }
    /** Bound result columns and materialized small-cell bytes; each
     * ordinary wide row has one exact rowid, so the common large table
     * path uses indexed lookups rather than repeated full-table offsets. */
    private static boolean inspectWideRowid(SQLiteDatabase db,String table,String root,Charset encoding,Sink out,BooleanSupplier stop,List<String> names,String id)throws IOException {
        try(Cursor ids=db.rawQuery("SELECT "+id+" FROM "+quote(table)+" ORDER BY "+id,null)){
            long row=0;while(ids.moveToNext()){
                active(stop);long key=ids.getLong(0);String record=root+"/rowid/"+key;
                emit(out,record,"Row "+(++row),Kind.ROW,"rowid "+key,LOGICAL);
                wideRow(db,table,record,encoding,out,stop,names,id+"=?",id,new Object[]{key},row-1);
            }
        }
        return true;
    }
    private static boolean inspectWidePrimary(SQLiteDatabase db,String table,String root,Charset encoding,Sink out,BooleanSupplier stop,List<String> names,List<String> keys,String where,String order)throws IOException{
        // Large composite keys up to the real statement expression envelope
        // remain exact typed lookup keys. An exceptional key wider than that
        // still has a stable ordinal in the immutable WITHOUT ROWID b-tree.
        boolean keyProjection=keys.size()<=600;int keyWindow=Math.max(128,524288/keys.size());
        String projection=keyProjection?cellProjection(keys,keyWindow):"1";
        try(Cursor rows=db.rawQuery("SELECT "+projection+" FROM "+quote(table)+" ORDER BY "+order,null)){
            long row=0;while(rows.moveToNext()){
                active(stop);long ordinal=row++;Object[] locator=keyProjection?new Object[keys.size()]:null;
                if(locator!=null)for(int k=0;k<keys.size();k++){
                    int base=k*3;String type=rows.getString(base);long size=rows.getLong(base+1);
                    if(type.equals("integer"))locator[k]=rows.getLong(base+2);
                    else if(type.equals("real"))locator[k]=rows.getDouble(base+2);
                    else if((type.equals("blob")||type.equals("text"))&&size<=keyWindow){
                        byte[] raw=rows.getBlob(base+2);if(raw==null){locator=null;break;}
                        if(type.equals("blob"))locator[k]=raw;
                        else try{locator[k]=encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(raw)).toString();}
                        catch(CharacterCodingException invalid){locator=null;break;}
                    }else{locator=null;break;}
                }
                String record=root+"/pk-row/"+ordinal;
                emit(out,record,"Row "+row,Kind.ROW,"Primary-key order; original key values follow",LOGICAL);
                wideRow(db,table,record,encoding,out,stop,names,where,order,locator,ordinal);
            }
        }
        return true;
    }
    private static String cellProjection(List<String> names,int cellWindow){
        StringBuilder query=new StringBuilder();
        for(String name:names){
            if(query.length()>0)query.append(',');String col=quote(name),type="typeof("+col+")",bytes="length(CAST("+col+" AS BLOB))";
            query.append(type).append(',').append(bytes).append(",CASE WHEN ").append(type).append(" IN ('integer','real','null') THEN ").append(col)
                .append(" WHEN ").append(bytes).append("<=").append(cellWindow).append(" THEN CAST(").append(col).append(" AS BLOB) ELSE NULL END");
        }
        return query.toString();
    }
    private static void wideRow(SQLiteDatabase db,String table,String record,Charset encoding,Sink out,BooleanSupplier stop,List<String> names,String where,String order,Object[] locator,long ordinal)throws IOException{
        // Preferred projection size, not a table-column ceiling. Each
        // query fits the actual Android SQLite result-column and small-cell
        // CursorWindow envelope, with large cells streamed independently.
        final int group=256;
        for(int start=0;start<names.size();start+=group){
            active(stop);List<String> columns=names.subList(start,Math.min(names.size(),start+group));int cellWindow=Math.max(128,524288/columns.size());
            String suffix=locator==null?" ORDER BY "+order+" LIMIT 1 OFFSET ?":" WHERE "+where;
            Object[] args=locator==null?new Object[]{ordinal}:locator;
            try(Cursor cells=typedQuery(db,"SELECT "+cellProjection(columns,cellWindow)+" FROM "+quote(table)+suffix,args)){
                if(!cells.moveToFirst())throw new EOFException("Exact stored wide row disappeared");
                for(int c=0;c<columns.size();c++){
                    active(stop);int base=c*3;String name=columns.get(c),location=record+"/"+(start+c),type=cells.getString(base);long size=cells.getLong(base+1);
                    switch(type){
                        case "null" -> emit(out,location,name,Kind.NULL,"null",LOGICAL);
                        case "integer" -> emit(out,location,name,Kind.NUMBER,Long.toString(cells.getLong(base+2)),LOGICAL);
                        case "real" -> {double value=cells.getDouble(base+2);emit(out,location,name,Kind.NUMBER,Double.toString(value),LOGICAL);emit(out,location+"/binary64",name+" (IEEE 754)",Kind.BINARY,Long.toUnsignedString(Double.doubleToRawLongBits(value),16),LOGICAL);}
                        case "text","blob" -> {
                            String col=quote(name);java.util.function.Supplier<InputStream> input=size<=cellWindow?
                                ()->new ByteArrayInputStream(cells.getBlob(base+2)):
                                ()->new CompositeCellBytes(db,table,col,where,order,locator,ordinal,size,stop);
                            if(type.equals("blob"))try(InputStream bytes=input.get()){hex(out,location,name,bytes,stop);}
                            else try(InputStream bytes=input.get();Reader reader=new InputStreamReader(bytes,encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))){text(out,location,name,reader,stop);}
                            catch(CharacterCodingException invalid){emit(out,location,name,Kind.NOTICE,"Invalid stored text encoding; exact storage bytes follow.",LOGICAL);try(InputStream bytes=input.get()){hex(out,location+"/storage-bytes",name,bytes,stop);}}
                        }
                        default -> throw new IOException("Unknown SQLite storage class at "+location);
                    }
                }
                if(cells.moveToNext())throw new IOException("Ambiguous exact stored wide row");
            }
        }
    }
    /** Android's string-only rawQuery arguments would coerce numeric and
     * blob primary keys. Bind the actual SQLite storage classes in the
     * private, read-only snapshot instead. All SQL is host-authored. */
    private static Cursor typedQuery(SQLiteDatabase db,String sql,Object[] args){
        return db.rawQueryWithFactory((database,driver,editTable,query)->{
            for(int i=0;i<args.length;i++){
                Object value=args[i];int index=i+1;
                if(value instanceof Long n)query.bindLong(index,n);
                else if(value instanceof Double n)query.bindDouble(index,n);
                else if(value instanceof byte[] bytes)query.bindBlob(index,bytes);
                else if(value instanceof String literal)query.bindString(index,literal);
                else throw new IllegalArgumentException("Unsupported exact SQLite key storage class");
            }
            return new SQLiteCursor(driver,editTable,query);
        },sql,null,null);
    }
    private static final class CompositeCellBytes extends InputStream {
        final SQLiteDatabase db;final String query;final Object[] key;final long ordinal,size;final BooleanSupplier stop;
        long delivered;byte[] chunk=new byte[0];int at;
        CompositeCellBytes(SQLiteDatabase db,String table,String col,String where,String order,Object[] key,long ordinal,long size,BooleanSupplier stop){
            this.db=db;this.key=key;this.ordinal=ordinal;this.size=size;this.stop=stop;
            query="SELECT substr(CAST("+col+" AS BLOB),?,?) FROM "+quote(table)+(key==null?" ORDER BY "+order+" LIMIT 1 OFFSET ?":" WHERE "+where);
        }
        private boolean ready()throws IOException{
            active(stop);if(at<chunk.length)return true;if(delivered==size)return false;
            Object[] args=new Object[2+(key==null?1:key.length)];args[0]=delivered+1;args[1]=Math.min(32768,size-delivered);
            if(key==null)args[2]=ordinal;else System.arraycopy(key,0,args,2,key.length);
            try(Cursor c=typedQuery(db,query,args)){
                if(!c.moveToFirst())throw new EOFException("Exact primary-key row disappeared");
                chunk=c.getBlob(0);at=0;
                if(chunk==null||chunk.length!=Math.min(32768,size-delivered)||c.moveToNext())throw new EOFException("Incomplete or ambiguous primary-key cell");
                return true;
            }
        }
        @Override public int read()throws IOException{if(!ready())return -1;delivered++;return chunk[at++]&255;}
        @Override public int read(byte[] b,int off,int len)throws IOException{if(len==0)return 0;if(!ready())return -1;int n=Math.min(len,chunk.length-at);System.arraycopy(chunk,at,b,off,n);at+=n;delivered+=n;return n;}
    }
    private static final class CellBytes extends InputStream {
        final SQLiteDatabase db;
        final String query,row;
        final long size;
        final BooleanSupplier stop;
        long delivered;
        byte[] chunk=new byte[0];int at;
        CellBytes(SQLiteDatabase db,String table,String col,String alias,long rowid,long size,BooleanSupplier stop){
            this.db=db;this.row=Long.toString(rowid);this.size=size;this.stop=stop;
            query="SELECT substr(CAST("+col+" AS BLOB),?,?) FROM "+quote(table)+" WHERE "+alias+"=?";
        }
        private boolean ready()throws IOException{
            active(stop);
            if(at<chunk.length)return true;
            if(delivered==size)return false;
            try(Cursor c=db.rawQuery(query,new String[]{Long.toString(delivered+1),Long.toString(Math.min(32768,size-delivered)),row})){
                if(!c.moveToFirst())throw new EOFException("SQLite row disappeared during inspection");
                chunk=c.getBlob(0);at=0;
                if(chunk==null||chunk.length!=Math.min(32768,size-delivered))throw new EOFException("Incomplete SQLite cell");
                return true;
            }
        }
        @Override public int read()throws IOException{if(!ready())return -1;delivered++;return chunk[at++]&255;}
        @Override public int read(byte[] b,int off,int len)throws IOException{
            if(len==0)return 0;if(!ready())return -1;int n=Math.min(len,chunk.length-at);
            System.arraycopy(chunk,at,b,off,n);at+=n;delivered+=n;return n;
        }
    }
    private static void hex(Sink out,String path,String label,InputStream input,BooleanSupplier stop)throws IOException {
        byte[] b=new byte[CHUNK/2];int part=1;
        int n=input.readNBytes(b,0,b.length);
        if(n==0){out.accept(new Fact(path,label,Kind.BINARY,"",LOGICAL,1,true));return;}
        while(n>0){
            active(stop);StringBuilder value=new StringBuilder(n*2);
            for(int i=0;i<n;i++){int v=b[i]&255;value.append(Character.forDigit(v>>>4,16)).append(Character.forDigit(v&15,16));}
            n=input.readNBytes(b,0,b.length);
            out.accept(new Fact(path,label,Kind.BINARY,value.toString(),LOGICAL,part++,n==0));
        }
    }
    /** Bound every emitted part to a complete Unicode sequence even when
     * the decoder splits a supplementary character at its buffer boundary. */
    static int readTextChunk(Reader reader,char[] chars,BooleanSupplier stop)throws IOException{
        if(chars.length<2)throw new IllegalArgumentException("Unicode stream buffer");
        int n;do{active(stop);n=reader.read(chars,0,chars.length-1);}while(n==0);
        if(n>0&&Character.isHighSurrogate(chars[n-1])){
            int tail=reader.read();if(tail<0||!Character.isLowSurrogate((char)tail))throw new CharacterCodingException();
            chars[n++]=(char)tail;
        }
        return n;
    }
    private static void text(Sink out,String path,String label,Reader reader,BooleanSupplier stop)throws IOException{
        char[] chars=new char[CHUNK+1];int part=1,n=readTextChunk(reader,chars,stop);
        if(n<0){out.accept(new Fact(path,label,Kind.STRING,"",LOGICAL,1,true));return;}
        while(n>0){
            active(stop);String value=new String(chars,0,n);
            n=readTextChunk(reader,chars,stop);
            out.accept(new Fact(path,label,Kind.STRING,value,LOGICAL,part++,n<0));
        }
    }
    static void emit(Sink out,String path,String label,Kind kind,String text,Position p)throws IOException{
        if(text==null)text="";
        int part=1;
        if(text.isEmpty()){out.accept(new Fact(path,label,kind,"",p,part,true));return;}
        for(int at=0;at<text.length();){
            int end=Math.min(text.length(),at+CHUNK);
            if(end<text.length()&&Character.isHighSurrogate(text.charAt(end-1)))end++;
            out.accept(new Fact(path,label,kind,text.substring(at,end),p,part++,end==text.length()));at=end;
        }
    }
}

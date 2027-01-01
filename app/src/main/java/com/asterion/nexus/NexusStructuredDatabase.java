package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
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
                    try{
                        if(inspectRowid(db,table,root,encoding,out,stop))continue;
                    }catch(android.database.sqlite.SQLiteException failure){
                        emit(out,root,"Unreadable rows",Kind.NOTICE,"Some rows could not be inspected with the selected SQLite reader: "+failure.getClass().getSimpleName(),LOGICAL);
                        continue;
                    }
                    // WITHOUT ROWID or unusual very wide tables retain the
                    // ordinary cursor fallback, with explicit unreadable
                    // row reporting rather than hidden data removal.
                    try(Cursor rows=db.rawQuery("SELECT * FROM "+quote(table),null)){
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
    /** Typical SQLite tables expose a stable rowid. Retrieve storage
     * classes and byte lengths first; large cells are incrementally read by
     * exact rowid and offset rather than overflowing a CursorWindow. */
    private static boolean inspectRowid(SQLiteDatabase db,String table,String root,Charset encoding,Sink out,BooleanSupplier stop)throws IOException{
        ArrayList<String> names=new ArrayList<>();
        try(Cursor c=db.rawQuery("SELECT * FROM "+quote(table)+" LIMIT 0",null)){
            Collections.addAll(names,c.getColumnNames());
        }
        // Three SQL expressions per column; unusual widths use the original
        // read-only cursor rather than creating an invalid SQL statement.
        if(names.isEmpty()||names.size()>600)return false;
        String id=null;
        for(String candidate:List.of("rowid","_rowid_","oid")){
            if(names.stream().anyMatch(x->x.equalsIgnoreCase(candidate)))continue;
            try(Cursor probe=db.rawQuery("SELECT "+candidate+" FROM "+quote(table)+" LIMIT 0",null)){
                probe.getColumnNames();id=candidate;break;
            }catch(android.database.sqlite.SQLiteException unavailable){}
        }
        if(id==null)return false;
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
    private static void text(Sink out,String path,String label,Reader reader,BooleanSupplier stop)throws IOException{
        char[] chars=new char[CHUNK];int part=1,n=reader.read(chars);
        if(n<=0){out.accept(new Fact(path,label,Kind.STRING,"",LOGICAL,1,true));return;}
        while(n>0){
            active(stop);String value=new String(chars,0,n);
            n=reader.read(chars);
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

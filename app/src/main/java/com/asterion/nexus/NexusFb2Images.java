package com.asterion.nexus;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.webkit.WebResourceResponse;
import java.io.*;
import java.util.function.LongSupplier;

/** Temporary exact embedded raster assets for one verified FictionBook
 * source. IDs never become filesystem paths or URLs. The index is private,
 * disk-backed and never substitutes another book's image. */
final class NexusFb2Images implements NexusFictionBookText.Assets,Closeable {
    private final File directory;
    private final SQLiteDatabase db;
    private final LongSupplier position;
    private long ordinal,assetOrdinal,current;
    private String mime;
    private File file;
    private OutputStream sink;
    private Quartet decoder;
    private boolean sealed,closed,transaction;
    NexusFb2Images(File directory,LongSupplier position)throws IOException{
        this.directory=directory;this.position=position;
        db=SQLiteDatabase.openOrCreateDatabase(new File(directory,"fb2-assets.sqlite"),null);
        boolean ok=false;
        try{
            db.execSQL("CREATE TABLE refs(ordinal INTEGER PRIMARY KEY,id TEXT NOT NULL,offset INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX refs_offset ON refs(offset,ordinal)");
            db.execSQL("CREATE TABLE assets(id TEXT PRIMARY KEY,ordinal INTEGER NOT NULL UNIQUE,mime TEXT NOT NULL,bytes INTEGER NOT NULL DEFAULT 0)");
            db.beginTransactionNonExclusive();transaction=true;ok=true;
        }finally{if(!ok)db.close();}
    }
    @Override public void reference(String href)throws IOException{
        if(href==null||href.length()<2||href.charAt(0)!='#'||href.indexOf('#',1)>=0||href.indexOf('\0')>=0)
            throw new IOException("FictionBook image is not an embedded fragment");
        long at=position.getAsLong();if(at<0)throw new IOException("Invalid image position");
        ordinal=Math.incrementExact(ordinal);if((ordinal&511L)==0L)NexusSpreadsheetStream.available(directory);
        db.execSQL("INSERT INTO refs(ordinal,id,offset) VALUES(?,?,?)",new Object[]{ordinal,href.substring(1),at});
    }
    private static boolean raster(String mime){return java.util.Set.of("image/jpeg","image/png","image/gif","image/webp","image/bmp").contains(mime);}
    @Override public void start(String id,String type)throws IOException{
        if(current!=0||id==null||id.isBlank()||id.indexOf('#')>=0||id.indexOf('\0')>=0||type==null||type.isBlank())
            throw new IOException("Invalid FictionBook binary identity");
        current=Math.incrementExact(assetOrdinal);assetOrdinal=current;if((assetOrdinal&511L)==0L)NexusSpreadsheetStream.available(directory);
        mime=type.toLowerCase(java.util.Locale.ROOT);
        try{db.execSQL("INSERT INTO assets(id,ordinal,mime) VALUES(?,?,?)",new Object[]{id,current,mime});}
        catch(android.database.sqlite.SQLiteConstraintException duplicate){throw new IOException("Duplicate FictionBook binary identity",duplicate);}
        if(raster(mime)){
            NexusSpreadsheetStream.available(directory);file=assetFile(current);
            sink=new BufferedOutputStream(new FileOutputStream(file),65536);
            decoder=new Quartet(sink,()->NexusSpreadsheetStream.available(directory));
        }else decoder=new Quartet(new OutputStream(){@Override public void write(int ignored){}},()->{});
    }
    @Override public void binary(char[] chars,int start,int length)throws IOException{
        if(decoder==null)throw new IOException("Unbound FictionBook binary");
        decoder.write(chars,start,length);
    }
    @Override public void finish()throws IOException{
        if(current==0||decoder==null)throw new IOException("Unbound FictionBook binary");
        long bytes=decoder.finish();
        if(sink!=null){
            sink.close();sink=null;
            if(file.length()!=bytes||!signature(file,mime))throw new IOException("FictionBook raster bytes do not match their declared format");
            android.graphics.BitmapFactory.Options facts=new android.graphics.BitmapFactory.Options();
            facts.inJustDecodeBounds=true;android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath(),facts);
            if(facts.outWidth<=0||facts.outHeight<=0)throw new IOException("FictionBook raster dimensions unavailable");
            db.execSQL("UPDATE assets SET bytes=? WHERE ordinal=?",new Object[]{bytes,current});
        }
        current=0;mime=null;file=null;decoder=null;
    }
    @Override public boolean hasReferences(){return ordinal>0;}
    void seal()throws IOException{
        if(current!=0)throw new IOException("Incomplete FictionBook binary");
        try(Cursor c=db.rawQuery("SELECT 1 FROM refs r LEFT JOIN assets a ON a.id=r.id WHERE a.ordinal IS NULL OR a.bytes<=0 LIMIT 1",null)){
            if(c.moveToFirst())throw new IOException("FictionBook image missing or unsupported embedded format");
        }
        db.setTransactionSuccessful();db.endTransaction();transaction=false;sealed=true;
    }
    /** Exact ordinal/fragment binding for a private reading-edition
     * projection. A second parser must consume every source occurrence in
     * order; duplicate uses of one raster remain distinct occurrences. */
    static final class ProjectionAsset {
        final File file;final String mime;final long ordinal,bytes;
        ProjectionAsset(File file,String mime,long ordinal,long bytes){this.file=file;this.mime=mime;this.ordinal=ordinal;this.bytes=bytes;}
    }
    synchronized long referenceCount(){if(!sealed||closed)throw new IllegalStateException("Unsealed FictionBook assets");return ordinal;}
    synchronized ProjectionAsset projectionAsset(long occurrence,String href)throws IOException{
        if(!sealed||closed||occurrence<=0||href==null||!href.startsWith("#"))
            throw new IOException("FictionBook projection image unavailable");
        try(Cursor row=db.rawQuery("SELECT a.ordinal,a.mime,a.bytes,r.id FROM refs r JOIN assets a ON a.id=r.id WHERE r.ordinal=?",
                new String[]{Long.toString(occurrence)})){
            if(!row.moveToFirst()||!href.substring(1).equals(row.getString(3)))
                throw new IOException("FictionBook image occurrence order changed");
            File actual=assetFile(row.getLong(0));long bytes=row.getLong(2);
            if(bytes<=0||!actual.isFile()||actual.length()!=bytes)throw new IOException("FictionBook raster changed");
            return new ProjectionAsset(actual,row.getString(1),row.getLong(0),bytes);
        }
    }
    private File assetFile(long index){return new File(directory,"fb2-raster-"+index);}
    private static boolean signature(File file,String mime)throws IOException{
        byte[] b;try(InputStream input=new FileInputStream(file)){b=input.readNBytes(12);}
        if(b.length<12)return false;
        return switch(mime){
            case "image/jpeg"->(b[0]&255)==255&&(b[1]&255)==216&&(b[2]&255)==255;
            case "image/png"->java.util.Arrays.equals(java.util.Arrays.copyOf(b,8),new byte[]{(byte)137,80,78,71,13,10,26,10});
            case "image/gif"->ascii(b,0,"GIF87a")||ascii(b,0,"GIF89a");
            case "image/webp"->ascii(b,0,"RIFF")&&ascii(b,8,"WEBP");
            case "image/bmp"->ascii(b,0,"BM");
            default->false;
        };
    }
    private static boolean ascii(byte[] bytes,int start,String value){
        for(int i=0;i<value.length();i++)if(bytes[start+i]!=(byte)value.charAt(i))return false;return true;
    }
    /** Preserve the existing text and exact cross-page highlight offsets.
     * Multiple embedded occurrences may share the same character position. */
    synchronized String markup(String text,long first,long end,boolean finalPage,int generation,int[] mark)throws IOException{
        if(!sealed||closed||end-first!=text.length())throw new IOException("FictionBook image projection unavailable");
        StringBuilder html=new StringBuilder(text.length()+1024);int at=0;
        long admitted=Math.max(0L,Runtime.getRuntime().maxMemory()-(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory()));
        try(Cursor rows=db.rawQuery("SELECT ordinal,offset FROM refs WHERE offset>=? AND (offset<? OR (?='1' AND offset=CAST(? AS INTEGER))) ORDER BY offset,ordinal",
                new String[]{Long.toString(first),Long.toString(end),finalPage?"1":"0",Long.toString(end)})){
            while(rows.moveToNext()){
                NexusSpreadsheetStream.active();
                int offset=Math.toIntExact(rows.getLong(1)-first);long ref=rows.getLong(0);
                // Retain whole Unicode code points if SAX emitted a split
                // surrogate pair around a formatting boundary.
                if(offset>0&&offset<text.length()&&Character.isLowSurrogate(text.charAt(offset))&&Character.isHighSurrogate(text.charAt(offset-1)))offset--;
                if(offset<at||offset>text.length())throw new IOException("Invalid FictionBook image position");
                appendText(html,text,at,offset,mark);at=offset;
                html.append("<img class='fb2-image' src='https://fg-assets.invalid/fb2/").append(generation).append('/').append(ref).append("' alt=''>");
                if((long)html.length()*12L>admitted)throw new IOException("FictionBook page exceeds available working memory");
            }
        }
        appendText(html,text,at,text.length(),mark);return html.toString();
    }
    private static void appendText(StringBuilder out,String text,int a,int b,int[] mark){
        if(a==b)return;int left=mark==null?b:Math.max(a,Math.min(b,mark[0])),right=mark==null?b:Math.max(left,Math.min(b,mark[1]));
        escape(out,text,a,left);
        if(left<right){out.append("<mark style='background:#fde178;color:#191722'>");escape(out,text,left,right);out.append("</mark>");}
        escape(out,text,right,b);
    }
    private static void escape(StringBuilder out,String text,int a,int b){
        for(int i=a;i<b;i++){switch(text.charAt(i)){case '&'->out.append("&amp;");case '<'->out.append("&lt;");case '>'->out.append("&gt;");default->out.append(text.charAt(i));}}
    }
    synchronized WebResourceResponse response(long reference,long first,long end,boolean finalPage)throws IOException{
        if(!sealed||closed||reference<1)return null;
        try(Cursor row=db.rawQuery("SELECT a.ordinal,a.mime,a.bytes,r.offset FROM refs r JOIN assets a ON a.id=r.id WHERE r.ordinal=?",
                new String[]{Long.toString(reference)})){
            if(!row.moveToFirst())return null;
            long offset=row.getLong(3);if(offset<first||offset>end||offset==end&&!finalPage)return null;
            File actual=assetFile(row.getLong(0));long bytes=row.getLong(2);
            if(!actual.isFile()||actual.length()!=bytes||bytes<=0)return null;
            return new WebResourceResponse(row.getString(1),null,new FileInputStream(actual));
        }
    }
    @Override public synchronized void close()throws IOException{
        if(closed)return;closed=true;
        try{if(sink!=null)sink.close();}finally{try{if(transaction){db.endTransaction();transaction=false;}}finally{db.close();}}
    }
    interface Check{void active()throws IOException;}
    /** Incremental strict XML base64, independent from SAX token boundaries;
     * validates pad bits, rejects trailing values, and never builds a binary
     * sized String or byte array. */
    static final class Quartet{
        private final OutputStream out;private final Check check;
        private int n,value,padding;private boolean ended;private long bytes,checked;
        Quartet(OutputStream out,Check check){this.out=out;this.check=check;}
        void write(char[] chars,int start,int count)throws IOException{
            for(int i=start,end=Math.addExact(start,count);i<end;i++){
                char c=chars[i];if(c==' '||c=='\t'||c=='\r'||c=='\n')continue;
                if(ended)throw new IOException("Trailing FictionBook base64 data");
                int digit=c>='A'&&c<='Z'?c-'A':c>='a'&&c<='z'?c-'a'+26:c>='0'&&c<='9'?c-'0'+52:c=='+'?62:c=='/'?63:-1;
                if(c=='='){if(n<2)throw new IOException("Invalid FictionBook base64 padding");padding++;digit=0;}
                else if(digit<0||padding!=0)throw new IOException("Invalid FictionBook base64 character");
                value=(value<<6)|digit;n++;
                if(n==4){
                    if(padding>2||padding==2&&(value&65535)!=0||padding==1&&(value&255)!=0)
                        throw new IOException("Noncanonical FictionBook base64 padding");
                    out.write(value>>>16);if(padding<2)out.write(value>>>8);if(padding==0)out.write(value);
                    bytes=Math.addExact(bytes,3-padding);ended=padding>0;n=0;value=0;padding=0;
                    if(bytes-checked>=1L<<20){check.active();checked=bytes;}
                }
            }
        }
        long finish()throws IOException{
            if(n!=0)throw new IOException("Incomplete FictionBook base64 quartet");out.flush();return bytes;
        }
    }
}

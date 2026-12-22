package com.openlocal.office.core;

import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import java.io.FilterInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.util.Iterator;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Read one directory response without retaining a second encoded copy and
 * the complete response String alongside the parsed provider rows. */
final class FgDirectoryJson {
    private static final int MAX_NESTING=64;

    private FgDirectoryJson(){}

    static JSONObject read(InputStream input,int bytes,int pageSize)throws IOException{
        if(bytes<1||pageSize<1)throw new IllegalArgumentException("Invalid directory response bounds");
        try(JsonReader reader=new JsonReader(new InputStreamReader(new Limited(input,bytes),StandardCharsets.UTF_8))){
            JSONObject result=new JSONObject();
            reader.beginObject();
            while(reader.hasNext()){
                String key=reader.nextName();
                if("errno".equals(key)){
                    if(result.has(key))throw new IOException("Ambiguous directory response");
                    result.put(key,value(reader,0));
                }else if("list".equals(key)){
                    if(result.has(key))throw new IOException("Ambiguous directory response");
                    if(reader.peek()!=JsonToken.BEGIN_ARRAY){
                        reader.skipValue();
                        result.put(key,JSONObject.NULL);
                        continue;
                    }
                    result.put(key,rows(reader,pageSize));
                }else reader.skipValue();
            }
            reader.endObject();
            if(reader.peek()!=JsonToken.END_DOCUMENT)throw new IOException("Unexpected data after directory response");
            return result;
        }catch(JSONException|IllegalStateException bad){
            throw new IOException("Invalid TeraBox directory response");
        }
    }

    static final class CachedPage {
        final JSONArray rows;
        final int bytes;
        CachedPage(JSONArray rows,int bytes){this.rows=rows;this.bytes=bytes;}
    }

    /** Existing gzip payloads are ordinary JSON arrays, not a new disk format. */
    static CachedPage readCached(InputStream input,int bytes,int pageSize)throws IOException{
        Limited limited=new Limited(input,bytes);
        try(JsonReader reader=new JsonReader(new InputStreamReader(limited,StandardCharsets.UTF_8))){
            JSONArray result=rows(reader,pageSize);
            if(reader.peek()!=JsonToken.END_DOCUMENT)throw new IOException("Unexpected data after cached directory page");
            return new CachedPage(result,bytes-limited.remaining);
        }catch(JSONException|IllegalStateException bad){
            throw new IOException("Invalid cached TeraBox directory page",bad);
        }
    }

    private static JSONArray rows(JsonReader reader,int pageSize)throws IOException,JSONException{
        JSONArray rows=new JSONArray();
        reader.beginArray();
        while(reader.hasNext()){
            if(rows.length()>=pageSize)throw new IOException("TeraBox returned too many directory entries");
            rows.put(value(reader,0));
        }
        reader.endArray();
        return rows;
    }

    static final class CachePageTooLarge extends IOException {
        private static final long serialVersionUID=1L;
        CachePageTooLarge(){super("Directory cache page exceeds its storage budget");}
    }

    /** Write directly to gzip, counting UTF-8 bytes before compression. Does
     * not own the stream: the caller finishes gzip and syncs before publishing. */
    static int writeCached(JSONArray rows,OutputStream output,int bytes)throws IOException{
        CacheOutput limited=new CacheOutput(output,bytes);
        JsonWriter writer=new JsonWriter(new OutputStreamWriter(limited,StandardCharsets.UTF_8));
        try{
            writeValue(writer,rows,0);
            writer.flush();
            return bytes-limited.remaining;
        }catch(JSONException|IllegalStateException|IllegalArgumentException bad){
            throw new IOException("Invalid TeraBox directory cache value",bad);
        }
    }

    private static void writeValue(JsonWriter writer,Object value,int depth)throws IOException,JSONException{
        checkCancelled();
        if(depth>MAX_NESTING+1)throw new IOException("TeraBox directory metadata is too deeply nested");
        if(value==null||value==JSONObject.NULL){writer.nullValue();return;}
        if(value instanceof JSONObject){
            JSONObject object=(JSONObject)value;
            writer.beginObject();
            for(Iterator<?> keys=object.keys();keys.hasNext();){
                String key=(String)keys.next();
                writer.name(key);
                writeValue(writer,object.get(key),depth+1);
            }
            writer.endObject();
        }else if(value instanceof JSONArray){
            JSONArray array=(JSONArray)value;
            writer.beginArray();
            for(int i=0;i<array.length();i++)writeValue(writer,array.get(i),depth+1);
            writer.endArray();
        }else if(value instanceof String)writer.value((String)value);
        else if(value instanceof Number)writer.value((Number)value);
        else if(value instanceof Boolean)writer.value(((Boolean)value).booleanValue());
        else throw new IOException("Invalid TeraBox directory cache value");
    }

    private static final class CacheOutput extends FilterOutputStream {
        private int remaining;
        CacheOutput(OutputStream output,int limit){super(output);remaining=limit;}
        private void consume(int count)throws IOException{
            checkCancelled();
            if(count>remaining)throw new CachePageTooLarge();
            remaining-=count;
        }
        @Override public void write(int value)throws IOException{
            consume(1);out.write(value);
        }
        @Override public void write(byte[] buffer,int offset,int size)throws IOException{
            consume(size);out.write(buffer,offset,size);
        }
    }

    private static Object value(JsonReader reader,int depth)throws IOException,JSONException{
        checkCancelled();
        if(depth>MAX_NESTING)throw new IOException("TeraBox directory metadata is too deeply nested");
        switch(reader.peek()){
            case BEGIN_OBJECT:
                JSONObject object=new JSONObject();
                reader.beginObject();
                while(reader.hasNext())object.put(reader.nextName(),value(reader,depth+1));
                reader.endObject();
                return object;
            case BEGIN_ARRAY:
                JSONArray array=new JSONArray();
                reader.beginArray();
                while(reader.hasNext())array.put(value(reader,depth+1));
                reader.endArray();
                return array;
            case BOOLEAN:return reader.nextBoolean();
            case NUMBER:return new JSONTokener(reader.nextString()).nextValue();
            case STRING:return reader.nextString();
            case NULL:reader.nextNull();return JSONObject.NULL;
            default:throw new IOException("Invalid TeraBox directory value");
        }
    }

    private static void checkCancelled()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Metadata request cancelled");
    }

    private static final class Limited extends FilterInputStream {
        private int remaining;
        Limited(InputStream input,int limit){super(input);remaining=limit;}
        private void consume(int count)throws IOException{
            if(count>remaining)throw new IOException("Cloud response exceeds metadata limit");
            if(count>0)remaining-=count;
        }
        @Override public int read()throws IOException{
            checkCancelled();
            int value=in.read();
            if(value!=-1)consume(1);
            return value;
        }
        @Override public int read(byte[] b,int offset,int size)throws IOException{
            checkCancelled();
            // Read at most one byte past the budget to distinguish EOF from a
            // truncated response, without accepting or allocating its tail.
            int count=in.read(b,offset,(int)Math.min(size,(long)remaining+1));
            consume(count);
            return count;
        }
    }
}

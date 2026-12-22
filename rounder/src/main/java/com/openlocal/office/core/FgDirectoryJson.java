package com.openlocal.office.core;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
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
                    JSONArray rows=new JSONArray();
                    reader.beginArray();
                    while(reader.hasNext()){
                        if(rows.length()>=pageSize)throw new IOException("TeraBox returned too many directory entries");
                        rows.put(value(reader,0));
                    }
                    reader.endArray();
                    result.put(key,rows);
                }else reader.skipValue();
            }
            reader.endObject();
            if(reader.peek()!=JsonToken.END_DOCUMENT)throw new IOException("Unexpected data after directory response");
            return result;
        }catch(JSONException|IllegalStateException bad){
            throw new IOException("Invalid TeraBox directory response");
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

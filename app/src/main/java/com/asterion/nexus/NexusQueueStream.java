package com.asterion.nexus;

import android.net.Uri;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.JsonWriter;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Stream the existing private v1/v2 snapshots one item at a time.
 * Do not allocate list + JSON tree + complete String + complete byte[]. */
final class NexusQueueStream {
    private static void active()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Playback queue interrupted");
    }
    private static void require(boolean ok)throws IOException{
        if(!ok)throw new IOException("Invalid or oversized playback snapshot");
    }
    static long write(OutputStream output,long budget,List<NexusFileOpen.PlaybackItem> items,
                      int anchor,NexusCloudPlaybackCursor continuation)throws Exception{
        require(anchor>=0&&anchor<items.size());
        final class Meter extends FilterOutputStream{
            long bytes;
            Meter(OutputStream out){super(out);}
            private void reserve(int n)throws IOException{
                active();require(n<=budget-bytes);bytes+=n;
            }
            @Override public void write(int b)throws IOException{reserve(1);out.write(b);}
            @Override public void write(byte[] b,int begin,int n)throws IOException{reserve(n);out.write(b,begin,n);}
        }
        Meter meter=new Meter(output);
        JsonWriter writer=new JsonWriter(new BufferedWriter(new OutputStreamWriter(meter,StandardCharsets.UTF_8.newEncoder())));
        writer.beginObject().name("version").value(2).name("index").value(anchor).name("items").beginArray();
        for(NexusFileOpen.PlaybackItem item:items){
            active();require(NexusPlaybackQueueStore.valid(item));
            writer.beginObject().name("uri").value(item.uri().toString()).name("mime").value(item.mime())
                .name("name").value(item.name()).name("identity").value(item.identity()).endObject();
        }
        writer.endArray();
        if(continuation!=null)writer.name("continuation").value(continuation.encode());
        writer.endObject();writer.flush();active();
        return meter.bytes;
    }
    private static String string(JsonReader input)throws IOException{
        require(input.peek()==JsonToken.STRING);
        return input.nextString();
    }
    private static NexusFileOpen.PlaybackItem item(JsonReader input)throws IOException{
        String uri=null,name=null,type=null,identity=null;
        input.beginObject();
        while(input.hasNext()){
            switch(input.nextName()){
                case "uri"->{require(uri==null);uri=string(input);}
                case "name"->{require(name==null);name=string(input);}
                case "mime"->{require(type==null);type=string(input);}
                case "identity"->{require(identity==null);identity=string(input);}
                default->throw new IOException("Unsupported playback row");
            }
        }
        input.endObject();
        require(uri!=null);
        NexusFileOpen.PlaybackItem result=new NexusFileOpen.PlaybackItem(Uri.parse(uri),type,name,identity);
        require(NexusPlaybackQueueStore.valid(result));
        return result;
    }
    static NexusPlaybackQueueStore.Snapshot read(InputStream source,long headroom)throws Exception{
        long remaining=headroom/2;
        JsonReader input=new JsonReader(new BufferedReader(new InputStreamReader(source,StandardCharsets.UTF_8.newDecoder())));
        input.setLenient(false);
        int version=-1,anchor=-1;
        String cursor=null;
        HashSet<String> seen=new HashSet<>();
        ArrayList<NexusFileOpen.PlaybackItem> rows=new ArrayList<>();
        input.beginObject();
        while(input.hasNext()){
            String field=input.nextName();
            require(seen.add(field));
            switch(field){
                case "version"->version=input.nextInt();
                case "index"->anchor=input.nextInt();
                case "continuation"->cursor=string(input);
                case "items"->{
                    input.beginArray();
                    while(input.hasNext()){
                        active();
                        NexusFileOpen.PlaybackItem item=item(input);
                        remaining-=NexusQueueParcel.estimate(item)*2;
                        require(remaining>=0);
                        rows.add(item);
                    }
                    input.endArray();
                }
                default->throw new IOException("Unsupported playback snapshot");
            }
        }
        input.endObject();
        require(input.peek()==JsonToken.END_DOCUMENT&&(version==1||version==2)&&anchor>=0&&anchor<rows.size());
        require(cursor==null||version==2);
        return new NexusPlaybackQueueStore.Snapshot(List.copyOf(rows),anchor,
            cursor==null?null:NexusCloudPlaybackCursor.decode(cursor));
    }
    private NexusQueueStream(){}
}

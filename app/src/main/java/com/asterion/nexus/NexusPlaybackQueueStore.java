package com.asterion.nexus;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Bounded, private metadata snapshot for process recreation; stores no originals. */
final class NexusPlaybackQueueStore {
    private static final long MAX_BYTES=16L*1024*1024;
    private static final long RETENTION_MS=14L*24*60*60*1000;
    private static final long TOTAL_BYTES=64L*1024*1024;
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    record Snapshot(List<NexusFileOpen.PlaybackItem> items,int index,NexusCloudPlaybackCursor continuation){}
    private static File directory(Context context){return new File(context.getCacheDir(),"nexus-playback-queues");}
    static void persist(Context context,List<NexusFileOpen.PlaybackItem> items,int index,Consumer<String> complete){
        persist(context,items,index,null,complete);
    }
    static void persist(Context context,List<NexusFileOpen.PlaybackItem> items,int index,
                        NexusCloudPlaybackCursor continuation,Consumer<String> complete){
        Context app=context.getApplicationContext();
        IO.execute(()->{
            String token=null;
            try{token=writeSnapshot(app,items,index,continuation);}catch(Exception unavailable){}
            final String result=token;
            new Handler(Looper.getMainLooper()).post(()->complete.accept(result));
        });
    }
    private static boolean valid(NexusFileOpen.PlaybackItem item){
        return item.uri()!=null&&item.mime()!=null&&item.name()!=null&&item.identity()!=null
            &&!item.identity().isBlank()&&"content".equals(item.uri().getScheme())
            &&(item.mime().startsWith("video/")||item.mime().startsWith("audio/"));
    }
    static synchronized String writeSnapshot(Context context,List<NexusFileOpen.PlaybackItem> items,int index,
                                             NexusCloudPlaybackCursor continuation)throws Exception{
        if(index<0||index>=items.size())throw new IOException("Invalid queue");
        File dir=directory(context);
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Queue directory unavailable");
        long cutoff=System.currentTimeMillis()-RETENTION_MS;
        File[] old=dir.listFiles();
        if(old!=null)for(File file:old)if(file.isFile()&&file.lastModified()<cutoff)file.delete();
        JSONArray rows=new JSONArray();
        for(NexusFileOpen.PlaybackItem item:items){
            if(!valid(item))throw new IOException("Invalid queue item");
            rows.put(new JSONObject().put("uri",item.uri().toString()).put("mime",item.mime())
                .put("name",item.name()).put("identity",item.identity()));
        }
        JSONObject snapshot=new JSONObject().put("version",2).put("index",index).put("items",rows);
        if(continuation!=null)snapshot.put("continuation",continuation.encode());
        byte[] bytes=snapshot.toString().getBytes(StandardCharsets.UTF_8);
        if(bytes.length>MAX_BYTES)throw new IOException("Queue snapshot exceeds cache limit");
        File[] retained=dir.listFiles(file->file.isFile()&&file.getName().endsWith(".json"));
        if(retained!=null){
            java.util.Arrays.sort(retained,java.util.Comparator.comparingLong(File::lastModified));
            long total=0L;
            for(File file:retained)total+=file.length();
            for(File file:retained){
                if(total+bytes.length<=TOTAL_BYTES)break;
                long length=file.length();if(file.delete())total-=length;
            }
            if(total+bytes.length>TOTAL_BYTES)throw new IOException("Queue cache capacity unavailable");
        }
        String token=UUID.randomUUID().toString();
        AtomicFile target=new AtomicFile(new File(dir,token+".json"));
        FileOutputStream out=null;
        try{out=target.startWrite();out.write(bytes);target.finishWrite(out);return token;}
        catch(Exception failure){if(out!=null)target.failWrite(out);throw failure;}
    }
    static Snapshot read(Context context,String token,NexusFileOpen.PlaybackItem selected){
        if(token==null||!token.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))return null;
        File file=new File(directory(context),token+".json");
        if(!file.isFile()||file.length()<=0||file.length()>MAX_BYTES)return null;
        try{
            byte[] raw=new AtomicFile(file).readFully();
            if(raw.length>MAX_BYTES)return null;
            JSONObject root=new JSONObject(new String(raw,StandardCharsets.UTF_8));
            int version=root.getInt("version");
            if(version!=1&&version!=2)return null;
            JSONArray rows=root.getJSONArray("items");
            int index=root.getInt("index");
            if(index<0||index>=rows.length())return null;
            ArrayList<NexusFileOpen.PlaybackItem> items=new ArrayList<>(rows.length());
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                NexusFileOpen.PlaybackItem item=new NexusFileOpen.PlaybackItem(Uri.parse(row.getString("uri")),
                    row.getString("mime"),row.getString("name"),row.getString("identity"));
                if(!valid(item))return null;
                items.add(item);
            }
            if(!selected.uri().equals(items.get(index).uri())||!selected.identity().equals(items.get(index).identity()))return null;
            file.setLastModified(System.currentTimeMillis());
            NexusCloudPlaybackCursor cursor=version==2&&root.has("continuation")?
                NexusCloudPlaybackCursor.decode(root.getString("continuation")):null;
            return new Snapshot(List.copyOf(items),index,cursor);
        }catch(Exception unavailable){return null;}
    }
}

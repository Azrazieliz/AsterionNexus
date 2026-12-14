package com.asterion.nexus;

import android.content.Context;
import android.content.SharedPreferences;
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
    private static final int MAX_HISTORY=256;
    private static final String HISTORY_PREFERENCES="nexus-playback-queue-history";
    private static File directory(Context context){return new File(context.getNoBackupFilesDir(),"nexus-playback-queues");}
    private static File previousDirectory(Context context){return new File(context.getCacheDir(),"nexus-playback-queues");}
    private static SharedPreferences history(Context c){return c.getSharedPreferences(HISTORY_PREFERENCES,Context.MODE_PRIVATE);}
    private static String historyKey(NexusFileOpen.PlaybackItem item,NexusPlaybackHistory.Binding binding){
        // A provider URI includes the exact account and path; a device URI
        // includes its grant; only an immutable registered SHA may omit its
        // location alias. No URI or account name is a preference key.
        String address="local".equals(binding.kind())?"":item.uri().toString();
        return NexusOriginalStore.sourceKey(binding.kind()+"\n"+binding.identity()+"\n"+address);
    }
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
    /** Called only after saving a verified playback checkpoint for this item.
     * Ordering and paging were already determined by the source folder.
     * An explicit later one-file playback is not a request to discard an
     * existing retained folder queue for the same exact original. */
    static synchronized void rememberHistory(Context context,String token,int index,
        NexusFileOpen.PlaybackItem selected,NexusPlaybackHistory.Binding binding){
        if(token==null||index<0||binding==null||!valid(selected))return;
        SharedPreferences store=history(context);
        String key=historyKey(selected,binding);
        String pin=token+":"+index+":";
        Object current=store.getAll().get(key);
        if(current instanceof String&&((String)current).startsWith(pin))return;
        long now=System.currentTimeMillis();
        var all=store.getAll();
        SharedPreferences.Editor edit=store.edit();
        var surviving=new ArrayList<String>();
        for(var row:all.entrySet()){
            if(row.getKey().equals(key))continue;
            if(recordedAt(row.getValue())<now-RETENTION_MS)edit.remove(row.getKey());
            else surviving.add(row.getKey());
        }
        surviving.sort(java.util.Comparator.comparingLong(id->recordedAt(all.get(id))));
        for(int i=0;i<=surviving.size()-MAX_HISTORY;i++)edit.remove(surviving.get(i));
        edit.putString(key,pin+now).apply();
    }
    private static long recordedAt(Object raw){
        if(!(raw instanceof String))return -1L;
        String[] parts=((String)raw).split(":",-1);
        if(parts.length!=3)return -1L;
        try{return Long.parseLong(parts[2]);}catch(NumberFormatException e){return -1L;}
    }
    record HistoryOpen(Snapshot snapshot,boolean previousQueueUnavailable){}
    static HistoryOpen resume(Context context,NexusFileOpen.PlaybackItem selected,NexusPlaybackHistory.Binding binding){
        if(binding==null||!valid(selected))return new HistoryOpen(null,false);
        Object raw=history(context).getAll().get(historyKey(selected,binding));
        if(raw==null)return new HistoryOpen(null,false);
        if(recordedAt(raw)<System.currentTimeMillis()-RETENTION_MS)return new HistoryOpen(null,true);
        String[] parts=((String)raw).split(":",-1);
        try{
            int index=Integer.parseInt(parts[1]);
            Snapshot snapshot=read(context,parts[0],selected,binding,index);
            return new HistoryOpen(snapshot,snapshot==null);
        }catch(NumberFormatException invalid){return new HistoryOpen(null,true);}
    }
    static Snapshot read(Context context,String token,NexusFileOpen.PlaybackItem selected){
        return read(context,token,selected,null,-1);
    }
    private static Snapshot read(Context context,String token,NexusFileOpen.PlaybackItem selected,
                                 NexusPlaybackHistory.Binding binding,int desired){
        if(token==null||!token.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))return null;
        File file=new File(directory(context),token+".json");
        if(!file.isFile())file=new File(previousDirectory(context),token+".json");
        Runtime heap=Runtime.getRuntime();
        long headroom=heap.maxMemory()-(heap.totalMemory()-heap.freeMemory());
        // Multiple Java strings, JSON nodes and immutable queue entries overlap.
        // A bounded Intent anchor remains available if memory cannot admit the full snapshot.
        long budget=Math.min(MAX_BYTES,Math.max(0L,headroom)/24L);
        if(!file.isFile()||file.length()<=0||file.length()>budget)return null;
        try{
            byte[] raw=new AtomicFile(file).readFully();
            if(raw.length>budget)return null;
            JSONObject root=new JSONObject(new String(raw,StandardCharsets.UTF_8));
            int version=root.getInt("version");
            if(version!=1&&version!=2)return null;
            JSONArray rows=root.getJSONArray("items");
            int index=binding==null?root.getInt("index"):desired;
            if(index<0||index>=rows.length())return null;
            ArrayList<NexusFileOpen.PlaybackItem> items=new ArrayList<>(rows.length());
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i);
                NexusFileOpen.PlaybackItem item=new NexusFileOpen.PlaybackItem(Uri.parse(row.getString("uri")),
                    row.getString("mime"),row.getString("name"),row.getString("identity"));
                if(!valid(item))return null;
                items.add(item);
            }
            NexusFileOpen.PlaybackItem anchor=items.get(index);
            if(binding==null){
                if(!selected.uri().equals(anchor.uri())||!selected.identity().equals(anchor.identity()))return null;
            }else if(!matchesHistory(context,selected,anchor,binding))return null;
            file.setLastModified(System.currentTimeMillis());
            NexusCloudPlaybackCursor cursor=version==2&&root.has("continuation")?
                NexusCloudPlaybackCursor.decode(root.getString("continuation")):null;
            return new Snapshot(List.copyOf(items),index,cursor);
        }catch(Exception unavailable){return null;}
    }
    static boolean matchesHistory(Context context,NexusFileOpen.PlaybackItem selected,
        NexusFileOpen.PlaybackItem anchor,NexusPlaybackHistory.Binding binding){
        if(!valid(anchor)||!valid(selected))return false;
        if("local".equals(binding.kind())){
            return selected.uri().equals(anchor.uri())
                || ((context.getPackageName()+".library").equals(anchor.uri().getAuthority())
                    && binding.identity().equals(anchor.uri().getLastPathSegment()));
        }
        if(!selected.uri().equals(anchor.uri()))return false;
        if(anchor.uri().toString().equals(anchor.identity()))return true;
        return "cloud".equals(binding.kind())?NexusPlaybackHistory.sameCloudRevision(anchor.identity(),binding.identity()):
            binding.identity().equals(anchor.identity());
    }
}

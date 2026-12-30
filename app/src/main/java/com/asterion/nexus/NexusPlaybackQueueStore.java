package com.asterion.nexus;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import java.io.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Bounded, private metadata snapshot for process recreation; stores no originals. */
final class NexusPlaybackQueueStore {
    private static final long RETENTION_MS=14L*24*60*60*1000;
    private static final long TOTAL_BYTES=64L*1024*1024;
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    record Snapshot(List<NexusFileOpen.PlaybackItem> items,int index,NexusCloudPlaybackCursor continuation,String token){
        Snapshot(List<NexusFileOpen.PlaybackItem> items,int index,NexusCloudPlaybackCursor continuation){this(items,index,continuation,null);}
    }
    private static final int MAX_HISTORY=256;
    private static final String HISTORY_PREFERENCES="nexus-playback-queue-history";
    private static File directory(Context context){return new File(context.getNoBackupFilesDir(),"nexus-playback-queues");}
    private static File previousDirectory(Context context){return new File(context.getCacheDir(),"nexus-playback-queues");}
    private static SharedPreferences history(Context c){return c.getSharedPreferences(HISTORY_PREFERENCES,Context.MODE_PRIVATE);}
    private static String historyKey(NexusFileOpen.PlaybackItem item,NexusPlaybackHistory.Binding binding){
        // A queue records the surrounding folder, not merely playable bytes.
        // Equal content at another location must not inherit these neighbours.
        return NexusOriginalStore.sourceKey(binding.kind()+"\n"+binding.identity()+"\n"+item.uri());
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
    static boolean valid(NexusFileOpen.PlaybackItem item){
        return item.uri()!=null&&item.mime()!=null&&item.name()!=null&&item.identity()!=null
            &&!item.identity().isBlank()&&"content".equals(item.uri().getScheme())
            &&(item.mime().startsWith("video/")||item.mime().startsWith("audio/"));
    }
    static String writeSnapshot(Context context,List<NexusFileOpen.PlaybackItem> items,int index,
                                NexusCloudPlaybackCursor continuation)throws Exception{
        // New queues are transactional, append-only metadata ledgers.
        // The former fixed 64 MiB quota applies only to legacy JSON reads,
        // never to a new complete folder or an independent continuation.
        return NexusPlaybackQueueLedger.write(context,items,index,continuation);
    }
    static Snapshot current(Context c,String token)throws Exception{
        return NexusPlaybackQueueLedger.read(c,token);
    }
    static Snapshot extend(Context c,String token,int count,NexusCloudPlaybackCursor cursor,
                           NexusCloudPlaybackCursor.Page page)throws Exception{
        return NexusPlaybackQueueLedger.append(c,token,count,cursor,page);
    }
    /** Called only after saving a verified playback checkpoint for this item.
     * Ordering and paging were already determined by the source folder.
     * An explicit later one-file playback is not a request to discard an
     * existing retained folder queue for the same exact original. */
    static synchronized void rememberHistory(Context context,String token,int index,
        NexusFileOpen.PlaybackItem selected,NexusPlaybackHistory.Binding binding){
        if(token==null||index<0||binding==null||!valid(selected))return;
        NexusPlaybackQueueLedger.touch(context,token);
        SharedPreferences store=history(context);
        String key=historyKey(selected,binding);
        String pin=token+":"+index+":";
        Object current=store.getAll().get(key);
        long now=System.currentTimeMillis();
        // A genuinely ongoing history item keeps its existing queue
        // metadata alive; the earlier unchanged-pin shortcut expired it
        // even while real playback continued.
        if(current instanceof String&&((String)current).startsWith(pin)&&recordedAt(current)>now-24L*60L*60L*1000L)return;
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
        var records=history(context).getAll();
        Object raw=records.get(historyKey(selected,binding));
        if(raw==null&&"local".equals(binding.kind())){
            // The previous key did not contain the location. The snapshot
            // still did; only an exact URI match can reuse those neighbours.
            raw=records.get(NexusOriginalStore.sourceKey("local\n"+binding.identity()+"\n"));
        }
        if(raw==null)return new HistoryOpen(null,false);
        if(recordedAt(raw)<System.currentTimeMillis()-RETENTION_MS)return new HistoryOpen(null,true);
        String[] parts=((String)raw).split(":",-1);
        try{
            int index=Integer.parseInt(parts[1]);
            Snapshot snapshot=read(context,parts[0],selected,binding,index,null);
            return new HistoryOpen(snapshot,snapshot==null);
        }catch(NumberFormatException invalid){return new HistoryOpen(null,true);}
    }
    static Snapshot read(Context context,String token,NexusFileOpen.PlaybackItem selected){
        return read(context,token,selected,null,-1,null);
    }
    static Snapshot readByWitness(Context context,String token,String expected){
        return readByWitness(context,token,expected,-1);
    }
    static Snapshot readByWitness(Context context,String token,String expected,int desired){
        if(expected==null||!expected.matches("[0-9a-f]{64}"))return null;
        return read(context,token,null,null,desired,expected);
    }
    private static Snapshot read(Context context,String token,NexusFileOpen.PlaybackItem selected,
                                 NexusPlaybackHistory.Binding binding,int desired,String witness){
        if(token==null||!token.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))return null;
        if(NexusPlaybackQueueLedger.exists(context,token)){
            try{
                Snapshot inventory=NexusPlaybackQueueLedger.read(context,token);
                return checked(context,inventory,selected,binding,desired,witness);
            }catch(Exception unavailable){return null;}
        }
        File file=new File(directory(context),token+".json");
        if(!file.isFile())file=new File(previousDirectory(context),token+".json");
        Runtime heap=Runtime.getRuntime();
        long headroom=heap.maxMemory()-(heap.totalMemory()-heap.freeMemory());
        long budget=Math.min(TOTAL_BYTES,Math.max(0L,headroom)/6L);
        if(!file.isFile()||file.length()<=0||file.length()>budget)return null;
        try(FileInputStream input=new AtomicFile(file).openRead()){
            if(input.getChannel().size()>budget)return null;
            Snapshot snapshot=NexusQueueStream.read(input,headroom);
            Snapshot checked=checked(context,new Snapshot(snapshot.items(),snapshot.index(),snapshot.continuation(),token),
                selected,binding,desired,witness);
            if(checked!=null)file.setLastModified(System.currentTimeMillis());
            return checked;
        }catch(Exception unavailable){return null;}
    }
    private static Snapshot checked(Context context,Snapshot snapshot,NexusFileOpen.PlaybackItem selected,
                                    NexusPlaybackHistory.Binding binding,int desired,String witness){
        int index=desired>=0?desired:snapshot.index();
        List<NexusFileOpen.PlaybackItem> items=snapshot.items();
        if(index<0||index>=items.size())return null;
        NexusFileOpen.PlaybackItem anchor=items.get(index);
        if(witness!=null){
            if(!witness.equals(NexusQueueParcel.witness(anchor)))return null;
        }else if(binding==null){
            if(selected==null||!selected.uri().equals(anchor.uri())||!selected.identity().equals(anchor.identity()))return null;
        }else if(!matchesHistory(context,selected,anchor,binding))return null;
        return new Snapshot(items,index,snapshot.continuation(),snapshot.token());
    }
    static boolean matchesHistory(Context context,NexusFileOpen.PlaybackItem selected,
        NexusFileOpen.PlaybackItem anchor,NexusPlaybackHistory.Binding binding){
        if(!valid(anchor)||!valid(selected))return false;
        if("local".equals(binding.kind())){
            return selected.uri().equals(anchor.uri())
                && binding.identity().equals(NexusPlaybackHistory.retainedSha(context,anchor.uri()));
        }
        if(!selected.uri().equals(anchor.uri()))return false;
        if(anchor.uri().toString().equals(anchor.identity()))return true;
        return "cloud".equals(binding.kind())?NexusPlaybackHistory.sameCloudRevision(anchor.identity(),binding.identity()):
            binding.identity().equals(anchor.identity());
    }
}

package com.asterion.nexus;

import java.util.List;
import java.util.function.IntToLongFunction;

/** A fallback near the selected item, not a limit on the actual playlist.
 * The conservative wire estimate includes UTF-16, URI parcel overhead and
 * the duplicate selected fields. Never count rows alone as an IPC budget. */
final class NexusQueueParcel {
    private static final long ENVELOPE=48L*1024;
    private static final long BASE=4096;
    record Window(int first,int after,boolean detached){
        int size(){return after-first;}
    }
    static long estimate(String uri,String name,String mime,String identity){
        return 224L+2L*((long)uri.length()+name.length()+mime.length()+identity.length());
    }
    static long estimate(NexusFileOpen.PlaybackItem item){
        return estimate(item.uri().toString(),item.name(),item.mime(),item.identity());
    }
    static boolean inline(NexusFileOpen.PlaybackItem item){
        return estimate(item)<=ENVELOPE-BASE;
    }
    static String witness(NexusFileOpen.PlaybackItem item){
        return witness(item.uri().toString(),item.name(),item.mime(),item.identity());
    }
    static String witness(String uri,String title,String type,String key){
        StringBuilder b=new StringBuilder("nexus-queue-anchor-v1:");
        for(String field:new String[]{uri,title,type,key})b.append(field.length()).append(':').append(field);
        return NexusOriginalStore.sourceKey(b.toString());
    }
    static Window around(List<NexusFileOpen.PlaybackItem> items,int index){
        return around(items.size(),index,i->estimate(items.get(i)));
    }
    static Window around(int count,int at,IntToLongFunction bytes){
        if(at<0||at>=count)throw new IllegalArgumentException("Missing queue item");
        long selected=bytes.applyAsLong(at);
        if(selected>ENVELOPE-BASE)return new Window(at,at,true);
        long room=ENVELOPE-BASE-selected;
        if(room<selected)return new Window(at,at,false);
        room-=selected;
        int first=at,after=at+1;
        boolean left=true,right=true;
        while((left||right)&&after-first<49){
            if(first==0)left=false;
            if(after==count)right=false;
            if(left){
                long next=bytes.applyAsLong(first-1);
                if(next<=room){room-=next;first--;}else left=false;
            }
            if(right&&after-first<49){
                long next=bytes.applyAsLong(after);
                if(next<=room){room-=next;after++;}else right=false;
            }
        }
        return new Window(first,after,false);
    }
    private NexusQueueParcel(){}
}

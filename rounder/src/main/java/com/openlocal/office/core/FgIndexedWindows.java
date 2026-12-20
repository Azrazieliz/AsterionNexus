package com.openlocal.office.core;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Memory-only pool for active tb4 descriptors. Every lease first resolves its own
 * provider metadata. A URL, a path-only SAF descriptor or a selector alone may
 * never join an existing window. Never holds the pool monitor across network I/O.
 */
final class FgIndexedWindows {
    interface Range { byte[] fetch(long offset,int length) throws Exception; }
    interface Access { void check() throws IOException; }
    private static final int MAX_WINDOWS=64;
    private final long budget;
    private final Object lock=new Object();
    private final Map<String,Snapshot> active=new HashMap<>();
    private final LinkedHashMap<String,Window> windows=new LinkedHashMap<>(16,0.75f,true);
    private final Map<String,Snapshot> pending=new HashMap<>();
    private long retained;

    FgIndexedWindows(long budget){this.budget=Math.max(0L,budget);}

    private static final class Snapshot {
        final String identity;
        final long size;
        int users;
        boolean invalid;
        String strongTag,origin;
        Snapshot(String identity,long size){this.identity=identity;this.size=size;}
    }
    private static final class Window {
        final Snapshot owner;
        final byte[] bytes;
        Window(Snapshot owner,byte[] bytes){this.owner=owner;this.bytes=bytes;}
    }
    Lease join(FgIndexedDocument document)throws IOException{
        return join(document,null);
    }
    /** An open descriptor may outlive a same-account renewal. Its old
     * validators, in-flight reads and invalidation must not poison a fresh
     * reader for that exact revision. This fence lives in RAM only. */
    Lease join(FgIndexedDocument document,String permit)throws IOException{
        if(permit!=null&&!permit.matches("[0-9a-f]{64}"))throw new IOException("Invalid reader generation");
        String identity=document.boundRevision()+(permit==null?"":"\n"+permit);
        synchronized(lock){
            Snapshot snapshot=active.get(identity);
            if(snapshot==null){
                snapshot=new Snapshot(identity,document.size);
                active.put(identity,snapshot);
            }
            if(snapshot.invalid)throw new IOException("Indexed revision expired; close and reopen it");
            snapshot.users++;
            return new Lease(snapshot);
        }
    }
    private void evict(Snapshot subject){
        Iterator<Window> it=windows.values().iterator();
        while(it.hasNext()){
            if(subject==null&&retained<=budget&&windows.size()<=MAX_WINDOWS)return;
            Window entry=it.next();
            if(subject==null||entry.owner==subject){
                retained-=entry.bytes.length;
                it.remove();
            }
        }
    }
    final class Lease implements AutoCloseable {
        private final Snapshot snapshot;
        private boolean closed;
        private Lease(Snapshot snapshot){this.snapshot=snapshot;}
        private void checkLocked()throws IOException{
            if(closed||snapshot.invalid)throw new IOException("Indexed revision unavailable; reopen the file");
        }
        void invalidate(){
            synchronized(lock){
                if(closed||snapshot.invalid)return;
                snapshot.invalid=true;
                // Old descriptors remain invalid. A newly authorized,
                // independently resolved descriptor for the same exact
                // revision must not wait for stale handles to be released.
                active.remove(snapshot.identity,snapshot);
                evict(snapshot);
                lock.notifyAll();
            }
        }
        String condition(String origin)throws IOException{
            synchronized(lock){
                checkLocked();
                return origin.equals(snapshot.origin)?snapshot.strongTag:null;
            }
        }
        // A validator is never copied to a new redirect host. If a strong one
        // has been observed it must also match on a freshly issued CDN link.
        void acceptValidator(String origin,String raw)throws IOException{
            String tag=raw==null||raw.length()>512?"":raw.trim();
            boolean strong=tag.matches("\"[!#-~]*\"");
            synchronized(lock){
                checkLocked();
                if(snapshot.strongTag!=null&&(!strong||!snapshot.strongTag.equals(tag))){
                    invalidate();
                    throw new IOException("Indexed response revision changed");
                }
                if(strong){snapshot.strongTag=tag;snapshot.origin=origin;}
            }
        }
        int copy(long position,int stride,byte[] destination,int start,int count,
                 Access access,Range source)throws Exception{
            if(position<0||position>=snapshot.size||stride<1||stride>2*1024*1024||
                count<=0||start<0||start>destination.length-count)
                throw new IOException("Invalid indexed read");
            long base=position-position%stride;
            int length=(int)Math.min(stride,snapshot.size-base);
            int inside=(int)(position-base);
            int bytes=Math.min(count,length-inside);
            String key=snapshot.identity+"\n"+base+"\n"+length;
            while(true){
                access.check();
                synchronized(lock){
                    checkLocked();
                    Window hit=windows.get(key);
                    if(hit!=null&&hit.owner==snapshot){
                        System.arraycopy(hit.bytes,inside,destination,start,bytes);
                        return bytes;
                    }
                    if(pending.get(key)!=snapshot){
                        pending.put(key,snapshot);
                        break;
                    }
                    try{lock.wait(150);}
                    catch(InterruptedException cancelled){
                        Thread.currentThread().interrupt();
                        throw new InterruptedIOException("Indexed read interrupted");
                    }
                }
            }
            try{
                access.check();
                byte[] fresh=source.fetch(base,length);
                access.check();
                if(fresh==null||fresh.length!=length)throw new IOException("Incomplete indexed response");
                synchronized(lock){
                    checkLocked();
                    if(length<=budget){
                        windows.put(key,new Window(snapshot,fresh));
                        retained+=length;
                        evict(null);
                    }
                    System.arraycopy(fresh,inside,destination,start,bytes);
                    return bytes;
                }
            }finally{
                synchronized(lock){
                    if(pending.get(key)==snapshot)pending.remove(key);
                    lock.notifyAll();
                }
            }
        }
        @Override public void close(){
            synchronized(lock){
                if(closed)return;
                closed=true;
                if(--snapshot.users==0){
                    active.remove(snapshot.identity,snapshot);
                    evict(snapshot);
                }
                lock.notifyAll();
            }
        }
    }
}

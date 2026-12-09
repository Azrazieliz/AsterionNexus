package com.asterion.nexus;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.io.InterruptedIOException;
import java.util.HashMap;
import java.util.Map;

/** One reentrant JVM + OS lock for intake, publication obligations and release.
 * The OS releases it on process death; no stale PID or expiring lease admits
 * two writers. Reentrancy lets the registry enforce the rule for every caller.
 */
public final class NexusPublicationLock {
    private NexusPublicationLock() {}
    public interface Action<T> { T run() throws IOException; }
    private static final Map<String,Object> monitors=new HashMap<>();
    private static final ThreadLocal<Map<String,Integer>> held=
            ThreadLocal.withInitial(HashMap::new);

    private static final ReentrantLock[] lanes=new ReentrantLock[256];
    static {for(int i=0;i<lanes.length;i++)lanes[i]=new ReentrantLock(true);}
    /** A publication owns its account/folder through remote inspection,
     * staging, move and final byte readback. A fixed number of lanes bounds
     * lock state even for very large libraries. Separate folders/accounts
     * may progress concurrently. Cancellation while waiting is observable. */
    public static <T> T withFolderLock(File appFiles,String account,String folder,
            BooleanSupplier stop,Action<T> action)throws IOException{
        if(account==null||account.isBlank()||folder==null||!folder.startsWith("/"))
            throw new IllegalArgumentException("Invalid publication destination");
        String canonical=folder.length()>1?folder.replaceAll("/+$",""):folder;
        int lane=Math.floorMod((account+"\n"+canonical).hashCode(),lanes.length);
        ReentrantLock local=lanes[lane];
        try{
            while(!local.tryLock(200,TimeUnit.MILLISECONDS))active(stop);
            try{
                active(stop);
                File directory=new File(appFiles,"nexus-publication-lanes");
                if(!directory.isDirectory()&&!directory.mkdirs()&&!directory.isDirectory())
                    throw new IOException("Publication locks unavailable");
                try(RandomAccessFile file=new RandomAccessFile(new File(directory,"lane-"+lane+".lock"),"rw")){
                    FileLock lease=null;
                    while(lease==null){
                        active(stop);
                        try{lease=file.getChannel().tryLock();}
                        catch(OverlappingFileLockException ignored){}
                        if(lease==null)Thread.sleep(200);
                    }
                    try(FileLock acquired=lease){active(stop);return action.run();}
                }
            }finally{local.unlock();}
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Publication cancelled");
        }
    }
    private static void active(BooleanSupplier stop)throws IOException{
        if(stop.getAsBoolean()||Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Publication cancelled");
    }

    public static <T> T withLock(File appFiles,Action<T> action)throws IOException {
        String path=new File(appFiles,"nexus-artwork-ingress.lock").getCanonicalPath();
        final Object monitor;
        synchronized(monitors){monitor=monitors.computeIfAbsent(path,key->new Object());}
        synchronized(monitor){
            Map<String,Integer> depth=held.get();
            if(depth.containsKey(path))return action.run();
            try(RandomAccessFile file=new RandomAccessFile(path,"rw");
                FileLock ignored=file.getChannel().lock()){
                depth.put(path,1);
                try{return action.run();}
                finally{depth.remove(path);if(depth.isEmpty())held.remove();}
            }
        }
    }
}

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
        return withFolderLocks(appFiles,account,java.util.Collections.singletonList(folder),stop,action);
    }
    public static <T> T withFolderLocks(File appFiles,String account,java.util.List<String> folders,
            BooleanSupplier stop,Action<T> action)throws IOException{
        if(account==null||folders==null)throw new IllegalArgumentException("Invalid publication destination");
        return withScopedFolderLocks(appFiles,java.util.Collections.singletonMap(account,folders),stop,action);
    }
    /** Acquire all involved account/folder lanes in one stable order. */
    public static <T> T withScopedFolderLocks(File appFiles,Map<String,java.util.List<String>> folders,
            BooleanSupplier stop,Action<T> action)throws IOException{
        if(folders==null||folders.isEmpty())throw new IllegalArgumentException("Invalid publication destinations");
        java.util.TreeSet<Integer> ordered=new java.util.TreeSet<>();
        for(Map.Entry<String,java.util.List<String>> entry:folders.entrySet()){
            String account=entry.getKey();
            if(account==null||account.isBlank()||entry.getValue()==null||entry.getValue().isEmpty())
                throw new IllegalArgumentException("Invalid publication destination");
            for(String folder:entry.getValue()){
                if(folder==null||!folder.startsWith("/"))
                    throw new IllegalArgumentException("Invalid publication destination");
                String canonical=folder.length()>1?folder.replaceAll("/+$",""):folder;
                ordered.add(Math.floorMod((account+"\n"+canonical).hashCode(),lanes.length));
            }
        }
        // Acquire every involved source/destination lane in a stable order.
        // Organization, publication, recovery and rollback cannot interleave
        // changes to the same folder inside the application.
        return acquireLane(appFiles,new java.util.ArrayList<>(ordered),0,stop,action);
    }
    private static <T> T acquireLane(File appFiles,java.util.List<Integer> ordered,int index,
            BooleanSupplier stop,Action<T> action)throws IOException{
        if(index==ordered.size()){active(stop);return action.run();}
        int lane=ordered.get(index);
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
                    try(FileLock acquired=lease){active(stop);return acquireLane(appFiles,ordered,index+1,stop,action);}
                }
            }finally{local.unlock();}
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Publication cancelled");
        }
    }
    /** Exact final object coordination, independent of other files in the
     * same folder. No global publication lock across multipart transfers. */
    public static <T> T withObjectLock(File appFiles,String account,String object,
            BooleanSupplier stop,Action<T> action)throws IOException{
        if(account==null||account.isBlank()||object==null||object.isBlank())
            throw new IllegalArgumentException("Invalid publication object");
        final byte[] digest;
        try{digest=java.security.MessageDigest.getInstance("SHA-256")
                .digest((account+"\n"+object).getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        StringBuilder key=new StringBuilder();for(byte b:digest)key.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        File directory=new File(appFiles,"nexus-publication-objects/"+key.substring(0,2));
        if(!directory.isDirectory()&&!directory.mkdirs()&&!directory.isDirectory())throw new IOException("Publication object locks unavailable");
        try(RandomAccessFile file=new RandomAccessFile(new File(directory,key+".lock"),"rw")){
            FileLock lease=null;
            while(lease==null){
                active(stop);
                try{lease=file.getChannel().tryLock();}
                catch(OverlappingFileLockException ignored){}
                if(lease==null)try{Thread.sleep(100);}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException("Publication cancelled");}
            }
            try(FileLock acquired=lease){active(stop);return action.run();}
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

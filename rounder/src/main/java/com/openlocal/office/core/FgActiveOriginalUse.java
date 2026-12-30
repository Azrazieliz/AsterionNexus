package com.openlocal.office.core;

import android.content.Context;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Same-UID active-use leases shared across the actual app and isolated SAF
 * processes. Two fixed byte ranges (object identity and path fallback) are
 * acquired atomically in order. No per-file inode or durable originals are
 * allocated. OS closes process-death locks; local refcounts let multiple
 * readers coexist without releasing another reader's POSIX lock. An
 * automatic removal holds an exclusive lease through actual dispatch. */
public final class FgActiveOriginalUse {
    private FgActiveOriginalUse(){}
    private static final Object monitor=new Object();
    private static final Map<String,ChannelState> channels=new HashMap<>();
    private static final class ChannelState{
        final RandomAccessFile file;final FileChannel channel;
        final Map<Long,Held> held=new HashMap<>();
        ChannelState(File path)throws IOException{file=new RandomAccessFile(path,"rw");channel=file.getChannel();}
    }
    private static final class Held{
        final FileLock lock;final boolean shared;int users=1;
        Held(FileLock lock,boolean shared){this.lock=lock;this.shared=shared;}
    }
    private static long offset(String text){
        try{return ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)))
            .getLong()&0x7ffffffffffffffEL;}
        catch(Exception impossible){throw new IllegalStateException(impossible);}
    }
    private static long[] offsets(String scope,String path,long id){
        if(scope==null||scope.isEmpty()||path==null||!path.startsWith("/"))throw new IllegalArgumentException("Exact source scope required");
        long location=offset("path\0"+scope+"\0"+path);
        if(id<=0)return new long[]{location};
        long object=offset("object\0"+scope+"\0"+id);
        if(object==location)return new long[]{location};
        long[] values={location,object};Arrays.sort(values);return values;
    }
    private static void release(ChannelState state,long value){
        Held held=state.held.get(value);if(held==null)return;
        if(--held.users!=0)return;
        state.held.remove(value);
        try{held.lock.release();}catch(IOException ignored){}
    }
    public static final class Lease implements Closeable{
        private final ChannelState state;private final long[] values;private boolean closed;
        private Lease(ChannelState state,long[] values){this.state=state;this.values=values;}
        @Override public void close(){synchronized(monitor){
            if(closed)return;closed=true;
            for(int i=values.length-1;i>=0;i--)release(state,values[i]);
        }}
    }
    private static Lease acquire(Context context,String scope,String path,long id,boolean shared)throws IOException{
        long[] keys=offsets(scope,path,id);
        File lockFile=new File(context.getNoBackupFilesDir(),"fg-active-original-use.lock");
        String canonical=lockFile.getCanonicalPath();
        synchronized(monitor){
            ChannelState state=channels.get(canonical);
            if(state==null){state=new ChannelState(lockFile);channels.put(canonical,state);}
            int acquired=0;
            try{
                for(long key:keys){
                    Held old=state.held.get(key);
                    if(old!=null){
                        if(!shared||!old.shared)return null;
                        old.users++;
                    }else{
                        FileLock lock;
                        try{lock=state.channel.tryLock(key,1L,shared);}
                        catch(OverlappingFileLockException busy){return null;}
                        if(lock==null)return null;
                        state.held.put(key,new Held(lock,shared));
                    }
                    acquired++;
                }
                return new Lease(state,keys);
            }finally{if(acquired!=keys.length)for(int i=acquired-1;i>=0;i--)release(state,keys[i]);}
        }
    }
    public static Lease read(Context context,String scope,String path,long id)throws IOException{
        Lease lease=acquire(context,scope,path,id,true);
        if(lease==null)throw new IOException("Original is completing an automatic removal; reopen it");
        return lease;
    }
    public static Lease tryDelete(Context context,String scope,String path,long id)throws IOException{
        if(id<=0)throw new IllegalArgumentException("Exact original object required");
        return acquire(context,scope,path,id,false);
    }
}

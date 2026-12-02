package com.openlocal.office.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import java.io.*;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Shared private derived-image cache. Its only inputs are decoded bitmaps, not
 * source streams, so neither an original file nor an acquisition obligation can
 * become an entry. Identity and revision are part of the key; callers must
 * authorize their source before and after cache access.
 */
public final class FgDerivedPreviewCache {
    private static final int SHARDS=32, MAX_ENCODED=8*1024*1024;
    private static final long TEMPORARY_MS=5*60*1000L;
    private static final ReentrantLock[] locks=new ReentrantLock[SHARDS];
    private static final Semaphore decoders=new Semaphore(2,true);
    private static final AtomicLong memoryHits=new AtomicLong(), diskHits=new AtomicLong(),
        misses=new AtomicLong(), writes=new AtomicLong(), corrupt=new AtomicLong(),
        encodedBytes=new AtomicLong(), evictions=new AtomicLong();
    private static final class Memory {
        final Bitmap image; final long expires;
        Memory(Bitmap image,long expires){this.image=image;this.expires=expires;}
    }
    private static final LruCache<String,Memory> memory=new LruCache<String,Memory>(40*1024*1024){
        @Override protected int sizeOf(String key,Memory value){return Math.max(1,value.image.getAllocationByteCount());}
    };
    static {for(int i=0;i<SHARDS;i++)locks[i]=new ReentrantLock(true);}
    private FgDerivedPreviewCache(){}
    public interface Generator { Produced generate() throws Exception; }
    public static final class Produced {
        public final Bitmap bitmap; public final boolean durable;
        public Produced(Bitmap bitmap,boolean durable){this.bitmap=bitmap;this.durable=durable;}
    }
    private static final class Entry {
        final File file; final long expires;
        Entry(File file,long expires){this.file=file;this.expires=expires;}
    }
    public static String identity(String... parts){
        StringBuilder out=new StringBuilder("derived-1440-v2:");
        for(String part:parts){String p=part==null?"":part;out.append(p.length()).append(':').append(p);}
        return out.toString();
    }
    public static String cloudIdentity(String scope,String path,String objectId,long size,long modified,String kind){
        return identity("cloud",scope,path,objectId,Long.toString(size),Long.toString(modified),kind);
    }
    private static String hex(byte[] bytes){
        StringBuilder out=new StringBuilder(bytes.length*2);
        for(byte b:bytes)out.append(String.format(Locale.ROOT,"%02x",b&255));
        return out.toString();
    }
    private static String key(String identity)throws Exception{
        return hex(MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8)));
    }
    private static String checksum(File file)throws Exception{
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(InputStream input=new FileInputStream(file)){
            byte[] block=new byte[32768];int n;long count=0;
            while((n=input.read(block))!=-1){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview cancelled");
                count+=n;if(count>MAX_ENCODED)throw new IOException("Derived preview too large");
                digest.update(block,0,n);
            }
        }
        return hex(digest.digest());
    }
    private static File root(Context context){return new File(context.getNoBackupFilesDir(),"nexus-derived-previews-v2");}
    private static int shard(String key){return Integer.parseInt(key.substring(0,2),16)%SHARDS;}
    private static File directory(Context context,int shard){return new File(root(context),Integer.toString(shard));}
    private static long budget(Context context){
        int mib=context.getSharedPreferences("nexus_preview_cache",Context.MODE_PRIVATE).getInt("capacity_mib",512);
        return (long)Math.max(256,Math.min(2048,mib))*1024L*1024L/SHARDS;
    }
    private static boolean current(long expires){return expires==0||expires>System.currentTimeMillis();}
    private static Entry find(File directory,String key)throws Exception{
        File[] entries=directory.listFiles((d,n)->n.startsWith(key+".")&&n.endsWith(".preview"));
        if(entries==null)return null;
        Arrays.sort(entries,Comparator.comparingLong(File::lastModified).reversed());
        for(File file:entries){
            try{
                String[] parts=file.getName().split("\\.");
                if(parts.length!=4)throw new IOException("Bad derived cache record");
                long expires=Long.parseLong(parts[1]);
                if(!current(expires)){file.delete();continue;}
                if(file.length()<32||file.length()>MAX_ENCODED||!parts[2].equals(checksum(file)))
                    throw new IOException("Derived preview checksum mismatch");
                BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
                BitmapFactory.decodeFile(file.getAbsolutePath(),bounds);
                if(bounds.outWidth<=0||bounds.outHeight<=0||Math.max(bounds.outWidth,bounds.outHeight)>1440||
                    (long)bounds.outWidth*bounds.outHeight>1800000L)throw new IOException("Invalid derived dimensions");
                file.setLastModified(System.currentTimeMillis());
                return new Entry(file,expires);
            }catch(InterruptedIOException interrupted){throw interrupted;}
            catch(Exception invalid){corrupt.incrementAndGet();file.delete();}
        }
        return null;
    }
    private static void prune(Context context,File directory,File keep){
        File[] files=directory.listFiles((d,n)->n.endsWith(".preview")||n.endsWith(".part"));
        if(files==null)return;
        Arrays.sort(files,Comparator.comparingLong(File::lastModified).reversed());
        long used=keep.length();int count=1;
        for(File f:files){
            if(f.equals(keep))continue;
            if(f.getName().endsWith(".part")){
                // This entire shard is locked. No other writer owns this partial.
                f.delete();continue;
            }
            if(count>=1200||used+f.length()>budget(context)){
                if(f.delete())evictions.incrementAndGet();
            }else{used+=f.length();count++;}
        }
    }
    private static Bitmap bounded(Bitmap bitmap){
        int w=bitmap.getWidth(),h=bitmap.getHeight();
        double ratio=Math.min(1.0,Math.min(1440.0/Math.max(w,h),Math.sqrt(1800000.0/((double)w*h)));
        if(ratio>=1)return bitmap;
        Bitmap scaled=Bitmap.createScaledBitmap(bitmap,Math.max(1,(int)Math.floor(w*ratio)),Math.max(1,(int)Math.floor(h*ratio)),true);
        if(scaled!=bitmap)bitmap.recycle();
        return scaled;
    }
    private static Entry resolve(Context context,String key,Generator generator)throws Exception{
        int shard=shard(key);File directory=directory(context,shard);
        locks[shard].lockInterruptibly();
        try{
            if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Derived cache unavailable");
            try(RandomAccessFile owner=new RandomAccessFile(new File(directory,"cache.lock"),"rw");
                FileLock ignored=owner.getChannel().lock()){
                Entry existing=find(directory,key);
                if(existing!=null){diskHits.incrementAndGet();return existing;}
                misses.incrementAndGet();
                decoders.acquire();
                Bitmap bitmap=null;File partial=null;
                try{
                    Produced produced=generator.generate();
                    if(produced==null||produced.bitmap==null)throw new IOException("No attributable preview");
                    bitmap=bounded(produced.bitmap);
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview cancelled");
                    partial=File.createTempFile(key+".",".part",directory);
                    try(FileOutputStream output=new FileOutputStream(partial)){
                        // Re-encode derived pixels, retaining transparency and color.
                        if(!bitmap.compress(bitmap.hasAlpha()?Bitmap.CompressFormat.PNG:Bitmap.CompressFormat.JPEG,94,output))
                            throw new IOException("Derived preview encoding failed");
                        output.getFD().sync();
                    }
                    if(partial.length()<32||partial.length()>MAX_ENCODED)throw new IOException("Derived preview size invalid");
                    long expires=produced.durable?0:System.currentTimeMillis()+TEMPORARY_MS;
                    File target=new File(directory,key+"."+expires+"."+checksum(partial)+".preview");
                    if(!partial.renameTo(target))throw new IOException("Derived preview atomic commit failed");
                    writes.incrementAndGet();encodedBytes.addAndGet(target.length());
                    prune(context,directory,target);
                    return new Entry(target,expires);
                }finally{
                    if(bitmap!=null)bitmap.recycle();
                    if(partial!=null&&partial.exists())partial.delete();
                    decoders.release();
                }
            }
        }finally{locks[shard].unlock();}
    }
    public static Bitmap load(Context context,String identity,Generator generator)throws Exception{
        String key=key(identity),memoryKey=root(context).getAbsolutePath()+":"+key;
        Memory hit=memory.get(memoryKey);
        if(hit!=null&&current(hit.expires)&&!hit.image.isRecycled()){memoryHits.incrementAndGet();return hit.image;}
        // The returned file is opened under the shard lock by open(). Reuse
        // the same lock here so eviction cannot race with decoding.
        int shard=shard(key);locks[shard].lockInterruptibly();
        try{
            hit=memory.get(memoryKey);
            if(hit!=null&&current(hit.expires)&&!hit.image.isRecycled()){memoryHits.incrementAndGet();return hit.image;}
            Entry entry=resolve(context,key,generator);
            Bitmap image=BitmapFactory.decodeFile(entry.file.getAbsolutePath());
            if(image==null){
                // Another Android process may have evicted the file after
                // resolve returned. Retry once using the same scoped identity.
                entry=resolve(context,key,generator);
                image=BitmapFactory.decodeFile(entry.file.getAbsolutePath());
            }
            if(image==null)throw new IOException("Derived preview could not be decoded");
            memory.put(memoryKey,new Memory(image,entry.expires));
            return image;
        }finally{locks[shard].unlock();}
    }
    public static InputStream open(Context context,String identity,Generator generator)throws Exception{
        String key=key(identity);int shard=shard(key);locks[shard].lockInterruptibly();
        try{
            Entry entry=resolve(context,key,generator);
            try{return new FileInputStream(entry.file);}
            catch(FileNotFoundException evicted){return new FileInputStream(resolve(context,key,generator).file);}
        }finally{locks[shard].unlock();}
    }
    /** Drop decoded pixels, not disk entries. Used by memory-pressure handling
     * and acceptance tests to exercise restart-equivalent cold memory reads. */
    public static void clearMemory(){memory.evictAll();}
    public static org.json.JSONObject statistics(){
        org.json.JSONObject result=new org.json.JSONObject();
        try{result.put("memory_hits",memoryHits.get()).put("disk_hits",diskHits.get())
            .put("misses",misses.get()).put("writes",writes.get()).put("corrupt",corrupt.get())
            .put("encoded_bytes_written",encodedBytes.get()).put("evictions",evictions.get());}
        catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
        return result;
    }
}

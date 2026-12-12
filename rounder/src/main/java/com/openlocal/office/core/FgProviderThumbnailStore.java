package com.openlocal.office.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import java.io.*;
import java.nio.channels.FileLock;
import java.util.concurrent.locks.ReentrantLock;

/** Raw provider thumbnails have their own bounded decoder lane because the
 * derived preview cache may already own a generator permit. Do not recurse
 * into that cache. Persist verified, revision-addressed WebP pixels without
 * an age or quota eviction policy. Unversioned representations are temporary. */
final class FgProviderThumbnailStore {
    private static final long RESERVE=128L*1024*1024,MAX=16L*1024*1024;
    private static final ReentrantLock[] locks=new ReentrantLock[64];
    private static final java.util.concurrent.Semaphore decoders=new java.util.concurrent.Semaphore(2,true);
    static{for(int i=0;i<locks.length;i++)locks[i]=new ReentrantLock(true);}
    private FgProviderThumbnailStore(){}

    /** Positive evidence of an unusable poster, before a decoder ever sees it.
     * Transport, auth, storage and cancellation failures must remain distinct. */
    static final class Rejected extends IOException {
        Rejected(String message){super(message);}
    }
    static void requireRepresentation(String type,long length)throws Rejected{
        String mime=type==null?"":type.toLowerCase(java.util.Locale.ROOT);
        if(mime.contains("text/html")||mime.contains("application/json"))
            throw new Rejected("Thumbnail response was not image media");
        requireLength(length);
    }
    static void requireLength(long length)throws Rejected{
        if(length==0)throw new Rejected("Empty server thumbnail");
        if(length>MAX)throw new Rejected("Server thumbnail too large");
    }
    static void requireDownloaded(File raw)throws Rejected{
        if(!valid(raw,false))throw new Rejected("Server thumbnail payload invalid");
    }
    interface Fetch {void receive(File destination)throws Exception;}
    interface Work<T>{T run(File bucket)throws Exception;}

    private static <T> T locked(Context context,String key,Work<T> work)throws Exception{
        File root=new File(context.getNoBackupFilesDir(),"terabox-provider-webp-v1");
        File bucket=new File(root,key.substring(0,2)+"/"+key.substring(2,4));
        int stripe=Integer.parseInt(key.substring(0,2),16)%locks.length;
        ReentrantLock local=locks[stripe];local.lockInterruptibly();
        try{
            if(!bucket.isDirectory()&&!bucket.mkdirs()&&!bucket.isDirectory())
                throw new IOException("Private provider cache unavailable");
            try(RandomAccessFile owner=new RandomAccessFile(new File(root,"stripe-"+stripe+".lock"),"rw");
                FileLock ignored=owner.getChannel().lock()){
                return work.run(bucket);
            }
        }finally{local.unlock();}
    }
    private static boolean valid(File file,boolean webp){
        if(!file.isFile()||file.length()<=32||file.length()>MAX)return false;
        BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeFile(file.getAbsolutePath(),bounds);
        return bounds.outWidth>0&&bounds.outHeight>0&&bounds.outWidth<=20000&&bounds.outHeight<=20000&&
            (!webp||("image/webp".equals(bounds.outMimeType)&&Math.max(bounds.outWidth,bounds.outHeight)<=1440&&
            (long)bounds.outWidth*bounds.outHeight<=1800000L));
    }
    private static void capacity(File dir)throws IOException{
        if(dir.getUsableSpace()<RESERVE+2*MAX)throw new FgDerivedPreviewCache.StoragePressure();
    }
    private static File encode(File raw,File bucket,String key)throws Exception{
        capacity(bucket);
        decoders.acquire();
        try{
            Bitmap bitmap=FgRounderOriginalPreviews.decodePreviewSource(ImageDecoder.createSource(raw));
            try{
                File stage=File.createTempFile(key+".",".part",bucket);
                boolean keep=false;
                try{
                    try(FileOutputStream output=new FileOutputStream(stage)){
                        // This intermediate representation is decoded by
                        // the final shared preview encoder. Do not incur a
                        // second lossy generation before that final encode.
                        Bitmap.CompressFormat format=android.os.Build.VERSION.SDK_INT>=30?
                            Bitmap.CompressFormat.WEBP_LOSSLESS:Bitmap.CompressFormat.WEBP;
                        if(!bitmap.compress(format,100,output))
                            throw new IOException("Provider WebP encoding failed");
                        output.getFD().sync();
                    }
                    if(!valid(stage,true))throw new IOException("Provider WebP verification failed");
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview cancelled");
                    keep=true;return stage;
                }finally{if(!keep)stage.delete();}
            }finally{bitmap.recycle();}
        }finally{decoders.release();}
    }
    static InputStream open(Context context,String key,String oldKey,boolean durable,Fetch fetch)throws Exception{
        return locked(context,key,bucket->{
            File target=new File(bucket,key+".webp");
            if(durable&&valid(target,true))return new FileInputStream(target);
            if(durable&&!new File(bucket,key+".reject-legacy").exists()){
                File v4=new File(context.getFilesDir(),"terabox-thumbnails-v4");
                File v3=new File(context.getCacheDir(),"terabox-thumbnails-v3");
                for(File old:new File[]{new File(new File(v4,oldKey.substring(0,2)),oldKey+".jpg"),
                    new File(v4,oldKey+".jpg"),new File(v3,oldKey+".jpg")}){
                    if(!valid(old,false))continue;
                    File stage=null;
                    try{
                        stage=encode(old,bucket,key);
                        if(!stage.renameTo(target))throw new IOException("Provider preview migration failed");
                        if(!valid(target,true))throw new IOException("Migrated preview invalid");
                        // The replacement is now complete and local. Reclaim
                        // only the exact old cache file, not any other entry.
                        old.delete();
                        return new FileInputStream(target);
                    }catch(InterruptedIOException interrupted){throw interrupted;}
                    catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw interrupted;}
                    catch(FgDerivedPreviewCache.StoragePressure pressure){
                        // No network fetch required merely to display the
                        // existing preview while storage is full.
                        return new FileInputStream(old);
                    }catch(Exception invalid){/* A bad legacy payload is not published. */}
                    finally{if(stage!=null)stage.delete();}
                }
            }
            capacity(bucket);
            File raw=File.createTempFile(key+".",".part",bucket);
            File stage=null;
            try{
                fetch.receive(raw);
                requireDownloaded(raw);
                stage=encode(raw,bucket,key);
                if(durable){
                    if(!stage.renameTo(target)||!valid(target,true))
                        throw new IOException("Cannot commit provider WebP");
                    return new FileInputStream(target);
                }
                // POSIX open descriptor remains valid after unlink. There
                // is no permanent identity for an unversioned representation.
                FileInputStream stream=new FileInputStream(stage);
                if(!stage.delete()){stream.close();throw new IOException("Temporary preview cleanup failed");}
                return stream;
            }finally{raw.delete();if(stage!=null)stage.delete();}
        });
    }
    static void invalidate(Context context,String key)throws Exception{
        locked(context,key,bucket->{
            File target=new File(bucket,key+".webp");
            // Do not immediately resurrect the rejected representation
            // from its pre-WebP migration alias on the next attempt.
            File marker=new File(bucket,key+".reject-legacy");
            if(!marker.exists()){
                try(FileOutputStream out=new FileOutputStream(marker)){out.write(1);out.getFD().sync();}
            }
            if(target.exists()&&!target.delete())throw new IOException("Invalid preview could not be removed");
            return null;
        });
    }
}

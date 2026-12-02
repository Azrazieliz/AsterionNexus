package com.openlocal.office.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.BitmapFactory;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Private, account-scoped previews generated from authenticated ORIGINAL TeraBox
 * file bytes. Original bytes exist only in bounded, locked temporary decode slots.
 * Only a visible thumbnail triggers a bounded read. GIFs are handled separately
 * as image/gif streams so Android WebView can display their animation.
 */
public final class FgRounderOriginalPreviews {
    private static final int MAX_ENCODED_BYTES=16*1024*1024;
    public static final long MAX_ORIGINAL_PREVIEW_BYTES=64L*1024*1024;
    private static final long CACHE_LIFETIME_MS=24L*60*60*1000;
    private static final Semaphore DECODERS=new Semaphore(2,true);
    private static final AtomicInteger WRITES=new AtomicInteger();
    private final Context context;
    private final FgTeraboxClient cloud;

    public FgRounderOriginalPreviews(Context context,FgTeraboxClient cloud){
        this.context=context.getApplicationContext();
        this.cloud=cloud;
    }

    private static String digest(String input)throws Exception{
        byte[] hash=MessageDigest.getInstance("SHA-256").digest(
            input.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder result=new StringBuilder(hash.length*2);
        for(byte b:hash)result.append(String.format(Locale.ROOT,"%02x",b&255));
        return result.toString();
    }
    private File cache(String path,long size,long modified)throws Exception{
        String identity=cloud.metadataScope()+":"+path;
        String key=digest((size<0?identity:identity+":"+size+":"+modified)+":hq-v4");
        File shard=new File(new File(context.getFilesDir(),"rounder-original-preview-v1"),
            key.substring(0,2));
        if(!shard.isDirectory()&&!shard.mkdirs())
            throw new IOException("Private original-preview cache unavailable");
        return new File(shard,key+".jpg");
    }
    private static boolean validJpeg(File file){
        if(!file.isFile()||file.length()<100||System.currentTimeMillis()-file.lastModified()>CACHE_LIFETIME_MS)return false;
        try(FileInputStream in=new FileInputStream(file)){
            return in.read()==0xff&&in.read()==0xd8&&in.read()==0xff;
        }catch(Exception ignored){return false;}
    }
    private static void prune(File shard){
        File[] files=shard.listFiles((d,name)->name.endsWith(".jpg"));
        if(files==null)return;
        Arrays.sort(files,Comparator.comparingLong(File::lastModified).reversed());
        long used=0;
        // 256 shards x 2 MiB ~= 512 MiB maximum private derived-thumbnail budget.
        for(int i=0;i<files.length;i++){
            used+=files[i].length();
            if(i>=600||used>2L*1024*1024)files[i].delete();
        }
    }
    /** A slot stays locked until its viewer and all native tile reads have finished. */
    public static final class OriginalSourceLease implements java.io.Closeable{
        private final File file;
        private final FileLock lock;
        private final java.io.RandomAccessFile owner;
        private boolean closed;
        private OriginalSourceLease(File file,FileLock lock,java.io.RandomAccessFile owner){
            this.file=file;this.lock=lock;this.owner=owner;
        }
        public synchronized ImageDecoder.Source source()throws IOException{
            if(closed)throw new IOException("Original source is closed");
            return ImageDecoder.createSource(file);
        }
        @Override public synchronized void close()throws IOException{
            if(closed)return;
            closed=true;
            boolean removed=!file.exists()||file.delete();
            try{lock.release();}finally{owner.close();}
            if(!removed)android.util.Log.w("NexusPreview","Original staging cleanup pending: "+file.getName());
        }
    }

    /** Two cross-process slots bound viewer fallback and preview staging TOGETHER
     * to two originals / 128 MiB. The lock protects cleanup, publication of the
     * complete source, and every later zoom read. Unknown lengths obey the cap. */
    public static OriginalSourceLease stageOriginal(Context context,InputStream input,long expectedSize)throws IOException{
        if(expectedSize>MAX_ORIGINAL_PREVIEW_BYTES)throw new IOException("Original exceeds 64 MiB temporary decoder budget; ranged source unavailable");
        File directory=new File(context.getCacheDir(),"nexus-preview-source-v1");
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Original staging unavailable");
        long deadline=android.os.SystemClock.elapsedRealtime()+12000L;
        while(true){
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
            for(int slot=0;slot<2;slot++){
                java.io.RandomAccessFile owner=new java.io.RandomAccessFile(new File(directory,"slot-"+slot+".lock"),"rw");
                FileLock lock=null;File staged=null;boolean transferred=false;
                try{
                    try{lock=owner.getChannel().tryLock();}catch(OverlappingFileLockException busy){continue;}
                    if(lock==null)continue;
                    staged=new File(directory,"slot-"+slot+".part");
                    if(staged.exists()&&!staged.delete())throw new IOException("Previous original staging cleanup failed");
                    byte[] buffer=new byte[64*1024];
                    long received=0;
                    try(FileOutputStream output=new FileOutputStream(staged)){
                        while(true){
                            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
                            int n=input.read(buffer,0,(int)Math.min(buffer.length,MAX_ORIGINAL_PREVIEW_BYTES-received+1));
                            if(n<0)break;
                            if(n==0)continue;
                            if(n>MAX_ORIGINAL_PREVIEW_BYTES-received||expectedSize>=0&&n>expectedSize-received)
                                throw new IOException("Original temporary byte budget or length exceeded");
                            if(directory.getUsableSpace()<8L*1024*1024+n)throw new IOException("Insufficient temporary original space");
                            output.write(buffer,0,n);received+=n;
                        }
                    }
                    if(received==0||expectedSize>=0&&received!=expectedSize)
                        throw new IOException("Incomplete original source");
                    OriginalSourceLease lease=new OriginalSourceLease(staged,lock,owner);
                    transferred=true;
                    return lease;
                }finally{
                    if(!transferred){
                        if(staged!=null&&staged.exists()&&!staged.delete())
                            android.util.Log.w("NexusPreview","Original staging cleanup pending for slot "+slot);
                        try{if(lock!=null)lock.release();}finally{owner.close();}
                    }
                }
            }
            if(android.os.SystemClock.elapsedRealtime()>=deadline)throw new IOException("Original decoder busy; close another viewer and retry");
            try{Thread.sleep(25L);}catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new java.io.InterruptedIOException();}
        }
    }
    public static Bitmap decodeOriginalPreview(Context context,InputStream input,long expectedSize)throws IOException{
        try(OriginalSourceLease lease=stageOriginal(context,input,expectedSize)){
            return decodePreviewSource(lease.source());
        }
    }
    /** Shared bounded decoder for original-derived, server and reader previews.
     * Exact target sizing avoids power-of-two under-resolution and RGB565 banding. */
    public static Bitmap decodePreview(InputStream input)throws IOException{
        ByteArrayOutputStream output=new ByteArrayOutputStream(64*1024);
        byte[] block=new byte[32*1024];
        int remaining=MAX_ENCODED_BYTES,n;
        while(remaining>0&&(n=input.read(block,0,Math.min(block.length,remaining)))!=-1){
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
            if(n==0)continue;
            output.write(block,0,n);
            remaining-=n;
        }
        if(remaining==0&&input.read()!=-1)throw new IOException("Preview exceeds encoded byte budget");
        return decodeBounded(output.toByteArray());
    }
    private static Bitmap decodeBounded(byte[] encoded)throws IOException{
        if(encoded.length==0)throw new IOException("Empty preview");
        return decodePreviewSource(ImageDecoder.createSource(ByteBuffer.wrap(encoded)));
    }
    public static Bitmap decodePreviewSource(ImageDecoder.Source inputSource)throws IOException{
        return ImageDecoder.decodeBitmap(inputSource,
            (decoder,info,source)->{
                int width=info.getSize().getWidth(),height=info.getSize().getHeight();
                if(width<1||height<1||width>100000||height>100000)
                    throw new IllegalArgumentException("Invalid preview dimensions");
                double ratio=Math.min(1.0,Math.min(1440.0/Math.max(width,height),
                    Math.sqrt(1800000.0/((double)width*height))));
                if(ratio<1.0)decoder.setTargetSize(Math.max(1,(int)Math.floor(width*ratio)),
                    Math.max(1,(int)Math.floor(height*ratio)));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
    }
    /** A JPEG for a still-image library card, generated from the ORIGINAL. */
    public InputStream openStill(String path)throws Exception{
        return openStill(path,-1L,0L);
    }

    public InputStream openStill(String path,long size,long modified)throws Exception{
        if(path==null||!path.startsWith("/")||
           !FgTeraboxClient.image(path)||path.toLowerCase(Locale.ROOT).endsWith(".gif"))
            throw new IOException("Not a still-image path");
        String openedScope=cloud.metadataScope();cloud.requireScope(openedScope);
        File cached=cache(path,size,modified);
        if(validJpeg(cached)){
            return new FileInputStream(cached);
        }
        DECODERS.acquire();
        try{
            if(validJpeg(cached))return new FileInputStream(cached);
            cloud.requireScope(openedScope);
            Bitmap result;
            try(InputStream source=cloud.openRangeStream(path,0)){
                result=decodeOriginalPreview(context,source,size);
            }
            try{cloud.requireScope(openedScope);}catch(Exception changed){result.recycle();throw changed;}
            File temp=new File(cached.getParentFile(),
                cached.getName()+"."+java.util.UUID.randomUUID()+".part");
            try{
                try(FileOutputStream out=new FileOutputStream(temp)){
                    if(!result.compress(Bitmap.CompressFormat.JPEG,90,out))
                        throw new IOException("Original preview encoding failed");
                }
                if(!temp.renameTo(cached)){
                    if(!validJpeg(cached))
                        throw new IOException("Could not commit original preview");
                }
            }finally{
                result.recycle();
                temp.delete();
            }
            if(!validJpeg(cached))throw new IOException("Encoded preview invalid");
            WRITES.incrementAndGet();prune(cached.getParentFile());
            return new FileInputStream(cached);
        }finally{
            DECODERS.release();
        }
    }

    /** Shared visible-preview path for Nexus, Rounder and Fusion. Cached source
     * detail wins; a small server image is never upscaled into a detailed preview. */
    public InputStream openPreview(String path,long size,long modified,String parent,int page,boolean allowOriginal)throws Exception{
        String openedScope=cloud.metadataScope();cloud.requireScope(openedScope);
        boolean still=FgTeraboxClient.image(path)&&!path.toLowerCase(Locale.ROOT).endsWith(".gif");
        if(still){
            File cached=cache(path,size,modified);
            if(validJpeg(cached))return new FileInputStream(cached);
        }
        boolean sufficient=false;
        try(InputStream source=cloud.openThumbnail(path,parent,page)){
            BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeStream(source,null,bounds);
            sufficient=Math.max(bounds.outWidth,bounds.outHeight)>=1440;
        }catch(Exception unavailable){if(!still||!allowOriginal)throw unavailable;}
        if(still&&allowOriginal&&!sufficient&&(size<0||size<=MAX_ORIGINAL_PREVIEW_BYTES)){
            try{return openStill(path,size,modified);}
            catch(java.io.InterruptedIOException cancelled){throw cancelled;}
            catch(InterruptedException cancelled){Thread.currentThread().interrupt();throw cancelled;}
            catch(Exception unavailable){cloud.requireScope(openedScope);}
        }
        cloud.requireScope(openedScope);
        return cloud.openThumbnail(path,parent,page);
    }
}

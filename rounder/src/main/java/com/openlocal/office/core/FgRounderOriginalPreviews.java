package com.openlocal.office.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import java.nio.ByteBuffer;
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
 * file bytes. Never uses the TeraBox thumbnail endpoint or stores originals.
 * Only a visible thumbnail triggers a bounded read. GIFs are handled separately
 * as image/gif streams so Android WebView can display their animation.
 */
public final class FgRounderOriginalPreviews {
    private static final int MAX_ENCODED_BYTES=16*1024*1024;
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
        String key=digest((size<0?identity:identity+":"+size+":"+modified)+":hq-v3");
        File shard=new File(new File(context.getFilesDir(),"rounder-original-preview-v1"),
            key.substring(0,2));
        if(!shard.isDirectory()&&!shard.mkdirs())
            throw new IOException("Private original-preview cache unavailable");
        return new File(shard,key+".jpg");
    }
    private static boolean validJpeg(File file){
        if(!file.isFile()||file.length()<100)return false;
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
    /** Read at most 16 MiB of the original; never retain source image bytes. */
    private byte[] firstBytes(String path)throws Exception{
        try(InputStream input=cloud.openRangeStream(path,0)){
            ByteArrayOutputStream output=new ByteArrayOutputStream(64*1024);
            byte[] block=new byte[32*1024];
            int remaining=MAX_ENCODED_BYTES,n;
            while(remaining>0&&(n=input.read(block,0,Math.min(block.length,remaining)))!=-1){
                if(n==0)continue;
                output.write(block,0,n);
                remaining-=n;
            }
            return output.toByteArray();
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
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(encoded)),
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
        File cached=cache(path,size,modified);
        if(validJpeg(cached)){
            cached.setLastModified(System.currentTimeMillis());
            return new FileInputStream(cached);
        }
        DECODERS.acquire();
        try{
            if(validJpeg(cached))return new FileInputStream(cached);
            byte[] encoded=firstBytes(path);
            Bitmap result=decodeBounded(encoded);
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
}

package com.openlocal.office.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaDataSource;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;

/** Lazy, private preview frames for real local and TeraBox videos. Never downloads whole movies. */
public final class FgRounderVideoPreviews {
    private static final int FRAME_WIDTH=1440, FRAME_HEIGHT=1440;
    private static final AtomicInteger writes=new AtomicInteger();
    private FgRounderVideoPreviews(){}

    public static boolean isVideo(String name){
        return name!=null&&FgTeraboxClient.mime(name).startsWith("video/");
    }
    public static Bitmap frame(MediaMetadataRetriever retriever){
        int width=0,height=0,rotation=0;
        try{
            width=Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            height=Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            String value=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            if(value!=null)rotation=Integer.parseInt(value);
        }catch(RuntimeException ignored){}
        if(rotation==90||rotation==270){int swap=width;width=height;height=swap;}
        int targetWidth=FRAME_WIDTH,targetHeight=FRAME_HEIGHT;
        if(width>0&&height>0){
            double ratio=Math.min(1.0,Math.min(1440.0/Math.max(width,height),Math.sqrt(1800000.0/((double)width*height))));
            targetWidth=Math.max(1,(int)Math.floor(width*ratio));targetHeight=Math.max(1,(int)Math.floor(height*ratio));
        }
        long durationUs=0L;
        try{
            long milliseconds=Long.parseLong(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            if(milliseconds>0&&milliseconds<=Long.MAX_VALUE/1000L)durationUs=milliseconds*1000L;
        }catch(RuntimeException ignored){}
        // Opening titles and fades are common. Prefer a frame from within
        // the actual video; never certify an all-black decode as a poster.
        long[] times=durationUs>0?
            new long[]{(long)(durationUs*.15), (long)(durationUs*.40),
                (long)(durationUs*.65), (long)(durationUs*.85), -1L}:
            new long[]{500000L, 2000000L, 5000000L, -1L};
        Bitmap best=null;
        double bestScore=-1;
        try{
            for(long time:times){
                if(Thread.currentThread().isInterrupted())break;
                Bitmap candidate=null;
                try{
                    candidate=retriever.getScaledFrameAtTime(time,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,targetWidth,targetHeight);
                    double score=quality(candidate);
                    if(score>=0&&score>bestScore){
                        if(best!=null)best.recycle();
                        best=candidate;candidate=null;bestScore=score;
                    }
                    // Sufficient visible content: don't incur extra source
                    // seeks just to marginally improve a valid poster.
                    if(bestScore>=30.0)break;
                }catch(RuntimeException unavailable){
                    // The next bounded candidate may be readable even if
                    // the decoder cannot seek to this sync frame.
                }finally{if(candidate!=null)candidate.recycle();}
            }
            Bitmap result=best;best=null;
            return result;
        }finally{if(best!=null)best.recycle();}
    }

    /** Inspect at most 1024 pixels. Do not retain, modify or recycle the input. */
    public static boolean usableFrame(Bitmap bitmap){return quality(bitmap)>=0.0;}
    private static double quality(Bitmap bitmap){
        if(bitmap==null||bitmap.isRecycled())return -1;
        Bitmap small=null,readable=null;
        try{
            small=Bitmap.createScaledBitmap(bitmap,32,32,true);
            readable=small.getConfig()==Bitmap.Config.HARDWARE?small.copy(Bitmap.Config.ARGB_8888,false):small;
            if(readable==null)return -1;
            int[] pixels=new int[1024];
            readable.getPixels(pixels,0,32,0,0,32,32);
            return FgVideoFrameQuality.score(pixels);
        }catch(RuntimeException invalid){return -1;}
        finally{
            if(readable!=null&&readable!=small&&readable!=bitmap)readable.recycle();
            if(small!=null&&small!=bitmap)small.recycle();
        }
    }
    public static InputStream local(Context context,Uri uri,long size,long modified)throws Exception{
        if(uri==null)throw new IOException("No original video URI");
        return FgDerivedPreviewCache.open(context,FgDerivedPreviewCache.identity("local-video-quality-v2",uri.toString(),Long.toString(size),Long.toString(modified)),()->{
            MediaMetadataRetriever retriever=new MediaMetadataRetriever();
            try{
                retriever.setDataSource(context,uri);
                return new FgDerivedPreviewCache.Produced(frame(retriever),modified>0);
            }finally{retriever.release();}
        });
    }
    static Bitmap cloudFrame(FgTeraboxClient provider,String path,long size)throws Exception{
        if(size<=0)throw new IOException("Video size unavailable");
        String scope=provider.metadataScope();provider.requireScope(scope);
        MediaMetadataRetriever retriever=new MediaMetadataRetriever();
        try(RangedVideo source=new RangedVideo(provider,path,size)){
            retriever.setDataSource(source);
            Bitmap result=frame(retriever);
            try{
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Video preview cancelled");
                provider.requireScope(scope);
            }catch(Exception changed){if(result!=null)result.recycle();throw changed;}
            return result;
        }finally{retriever.release();}
    }
    public static InputStream cloud(Context context,FgTeraboxClient provider,String path)throws Exception{
        if(!isVideo(path)||path==null||!path.startsWith("/"))throw new IOException("Invalid remote video preview path");
        String scope=provider.metadataScope();provider.requireScope(scope);
        JSONObject details=provider.fileDetails(path);
        return new FgRounderOriginalPreviews(context,provider).openPreview(path,details.optLong("size",-1L),
            details.optLong("server_mtime",0L),details.optString("fs_id"),null,-1,true);
    }
    /** Bounded random access lets Android retrieve MP4 headers and keyframes only. */
    private static final class RangedVideo extends MediaDataSource{
        private static final int WINDOW=256*1024, MAX_TOTAL=16*1024*1024;
        private final FgTeraboxClient client;
        private final String path;
        private final long length;
        private final String scope;
        private final Thread owner=Thread.currentThread();
        private long start=-1,total=0;
        private byte[] window=new byte[0];
        private boolean closed=false;
        RangedVideo(FgTeraboxClient client,String path,long size){
            this.client=client;this.path=path;this.length=size;this.scope=client.metadataScope();
        }
        @Override public synchronized int readAt(long position,byte[] destination,
                int offset,int count)throws IOException{
            if(closed||owner.isInterrupted()||Thread.currentThread().isInterrupted())
                throw new java.io.InterruptedIOException("Video frame source closed or cancelled");
            client.requireScope(scope);
            if(position<0||offset<0||count<0||offset>destination.length-count)
                throw new IOException("Invalid video frame range");
            if(position>=length)return -1;
            if(count==0)return 0;
            if(position<start||position>=start+window.length){
                int request=(int)Math.min(WINDOW,length-position);
                if(total+request>MAX_TOTAL)throw new IOException("Video frame byte budget exceeded");
                try{window=client.readRange(path,position,request);}
                catch(Exception failure){throw new IOException("Video range not available",failure);}
                client.requireScope(scope);
                if(window.length!=request)throw new IOException("Incomplete video preview byte range");
                start=position;
                total+=window.length;
            }
            int inside=(int)(position-start);
            int n=Math.min(count,window.length-inside);
            if(n<=0)return -1;
            System.arraycopy(window,inside,destination,offset,n);
            return n;
        }
        @Override public long getSize(){return length;}
        @Override public synchronized void close(){closed=true;window=new byte[0];}
    }
}

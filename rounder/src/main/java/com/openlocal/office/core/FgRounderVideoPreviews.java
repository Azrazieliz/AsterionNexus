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
        return frame(retriever,ignored->{});
    }
    public static Bitmap frame(MediaMetadataRetriever retriever,java.util.function.LongConsumer measured){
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
            // A long GOP may expose only the black opening keyframe even
            // when the requested interior time contains a real picture.
            // Decode an actual interior frame before declaring it unavailable.
            if(best==null&&durationUs>0){
                for(double fraction:new double[]{.4,.15,.65}){
                    if(Thread.currentThread().isInterrupted())break;
                    Bitmap candidate=null;
                    try{
                        candidate=retriever.getScaledFrameAtTime((long)(durationUs*fraction),
                            MediaMetadataRetriever.OPTION_CLOSEST,targetWidth,targetHeight);
                        if(usableFrame(candidate)){best=candidate;candidate=null;break;}
                    }catch(RuntimeException unavailable){}
                    finally{if(candidate!=null)candidate.recycle();}
                }
            }
            if(best!=null&&durationUs>0)measured.accept(durationUs/1000L);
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
        InputStream result=FgDerivedPreviewCache.openValidated(context,FgDerivedPreviewCache.identity("local-video-quality-v2",uri.toString(),Long.toString(size),Long.toString(modified)),()->{
            MediaMetadataRetriever retriever=new MediaMetadataRetriever();
            try{
                retriever.setDataSource(context,uri);
                return new FgDerivedPreviewCache.Produced(frame(retriever),modified>0);
            }finally{retriever.release();}
        },false,FgRounderVideoPreviews::usableFrame);
        if(result==null)throw new IOException("No usable video poster");
        return result;
    }
    static Bitmap cloudFrame(FgTeraboxClient provider,String path,long size)throws Exception{
        var pin=FgCloudPreviewRevision.observe(provider,provider.metadataScope(),path,"",size,0);
        Bitmap frame=cloudFrame(provider,path,pin.observedSize(),pin.selection());
        try{pin.verify(provider);return frame;}
        catch(Exception changed){if(frame!=null)frame.recycle();throw changed;}
    }
    static Bitmap cloudFrame(FgTeraboxClient provider,String path,long size,
                             FgCloudRevision.Selection selected)throws Exception{
        return cloudFrame(provider,path,size,selected,ignored->{});
    }
    static Bitmap cloudFrame(FgTeraboxClient provider,String path,long size,
                             FgCloudRevision.Selection selected,java.util.function.LongConsumer measured)throws Exception{
        if(size<=0)throw new IOException("Video size unavailable");
        String scope=provider.metadataScope();provider.requireScope(scope);
        MediaMetadataRetriever retriever=new MediaMetadataRetriever();
        try(RangedVideo source=new RangedVideo(provider,path,size,selected)){
            retriever.setDataSource(source);
            Bitmap result=frame(retriever,measured);
            try{
                if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Video preview cancelled");
                provider.requireScope(scope);
            }catch(Exception changed){if(result!=null)result.recycle();throw changed;}
            return result;
        }finally{retriever.release();}
    }
    /** Embedded artwork from the actual selected audio object. Random
     * access reads only what the platform metadata decoder needs. */
    static Bitmap cloudEmbeddedArt(FgTeraboxClient provider,String path,long size,FgCloudRevision.Selection selected)throws Exception{
        if(size<=0)throw new IOException("Audio extent unavailable");
        String scope=provider.metadataScope();provider.requireScope(scope);
        MediaMetadataRetriever retriever=new MediaMetadataRetriever();
        try(RangedVideo source=new RangedVideo(provider,path,size,selected)){
            retriever.setDataSource(source);
            byte[] art=retriever.getEmbeddedPicture();
            source.requireHealthy();
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException("Audio cover cancelled");
            if(art==null){provider.requireScope(scope);return null;}
            Bitmap result=FgRounderOriginalPreviews.decodePreviewSource(android.graphics.ImageDecoder.createSource(java.nio.ByteBuffer.wrap(art)));
            try{provider.requireScope(scope);return result;}
            catch(Exception changed){result.recycle();throw changed;}
        }finally{retriever.release();}
    }
    /** Structural absence and actual coarse signal on one pinned range
     * source. Decoder-suppressed read errors never become successful pixels. */
    static Bitmap cloudAudioSignal(Context context,FgTeraboxClient provider,FgCloudRevision.Selection selected)throws Exception{
        if(selected==null||selected.size<=0||selected.md5==null)throw new IOException("Exact audio content revision required");
        String scope=provider.metadataScope();provider.requireScope(scope);
        try(RangedVideo source=new RangedVideo(provider,selected.path,selected.size,selected)){
            FgOggPreviewCheckpoint progress=new FgOggPreviewCheckpoint(context.getNoBackupFilesDir(),scope,
                selected.path,selected.objectId,selected.size,selected.modified,selected.md5);
            FgMp3PreviewCheckpoint mp3Progress=new FgMp3PreviewCheckpoint(context.getNoBackupFilesDir(),scope,
                selected.path,selected.objectId,selected.size,selected.modified,selected.md5);
            Bitmap image=FgAudioSignalPreview.render(source,progress,mp3Progress);
            try{source.requireHealthy();provider.requireScope(scope);return image;}
            catch(Exception e){if(image!=null)image.recycle();throw e;}
        }
    }
    public static InputStream cloud(Context context,FgTeraboxClient provider,String path)throws Exception{
        if(!isVideo(path)||path==null||!path.startsWith("/"))throw new IOException("Invalid remote video preview path");
        String scope=provider.metadataScope();provider.requireScope(scope);
        JSONObject details=provider.fileDetails(path);
        return new FgRounderOriginalPreviews(context,provider).openPreview(path,details.optLong("size",-1L),
            details.optLong("server_mtime",0L),details.optString("fs_id"),null,-1,true);
    }
    /** The same bounded random-access transport for native audio/video
     * container metadata, without acquiring or retaining the whole original. */
    public static MediaDataSource originalMetadataSource(FgTeraboxClient provider,FgCloudRevision.Selection selected,
            java.util.function.BooleanSupplier stopped)throws Exception{
        if(selected==null||selected.size<=0||selected.md5==null)throw new IOException("Exact media revision required");
        String scope=provider.metadataScope();provider.requireScope(scope);
        if(stopped.getAsBoolean())throw new java.io.InterruptedIOException("Metadata inspection paused");
        return new RangedVideo(provider,selected.path,selected.size,selected,stopped);
    }
    /** Bounded random access lets Android retrieve MP4 headers and keyframes only. */
    private static final class RangedVideo extends MediaDataSource{
        private static final int WINDOW=256*1024;
        // Reuse aligned windows across metadata and frame seeks. This is a
        // working-memory budget, not an arbitrary limit on bytes a valid
        // video decoder may request to produce its poster.
        private static final int WINDOWS=(16*1024*1024)/WINDOW;
        private final FgTeraboxClient client;
        private final String path;
        private final long length;
        private final String scope;
        private final Thread owner=Thread.currentThread();
        private final java.util.LinkedHashMap<Long,byte[]> windows=
            new java.util.LinkedHashMap<Long,byte[]>(16,.75f,true);
        private boolean closed=false;
        private IOException readFailure;
        synchronized void requireHealthy()throws IOException{if(readFailure!=null)throw readFailure;}
        private final FgCloudRevision.Selection selected;
        private final java.util.function.BooleanSupplier stopped;
        RangedVideo(FgTeraboxClient client,String path,long size,FgCloudRevision.Selection selected){
            this(client,path,size,selected,()->false);
        }
        RangedVideo(FgTeraboxClient client,String path,long size,FgCloudRevision.Selection selected,java.util.function.BooleanSupplier stopped){
            this.selected=selected;this.stopped=stopped;
            this.client=client;this.path=path;this.length=size;this.scope=client.metadataScope();
        }
        @Override public synchronized int readAt(long position,byte[] destination,
                int offset,int count)throws IOException{
            try{return readSelected(position,destination,offset,count);}
            catch(IOException failure){if(readFailure==null)readFailure=failure;throw failure;}
            catch(RuntimeException failure){
                IOException wrapped=new IOException("Selected media range failed",failure);
                if(readFailure==null)readFailure=wrapped;throw wrapped;
            }
        }
        private int readSelected(long position,byte[] destination,int offset,int count)throws IOException{
            if(closed||owner.isInterrupted()||Thread.currentThread().isInterrupted()||stopped.getAsBoolean())
                throw new java.io.InterruptedIOException("Video frame source closed or cancelled");
            client.requireScope(scope);
            if(position<0||offset<0||count<0||offset>destination.length-count)
                throw new IOException("Invalid video frame range");
            if(position>=length)return -1;
            if(count==0)return 0;
            long start=position-position%WINDOW;
            byte[] window=windows.get(start);
            if(window==null){
                int request=(int)Math.min(WINDOW,length-start);
                try{window=client.readRange(path,start,request,length,selected);}
                catch(java.io.InterruptedIOException cancelled){throw cancelled;}
                catch(Exception failure){if(failure instanceof IOException)throw (IOException)failure;throw new IOException("Video range not available",failure);}
                client.requireScope(scope);
                if(window.length!=request)throw new IOException("Incomplete video preview byte range");
                windows.put(start,window);
                while(windows.size()>WINDOWS)windows.remove(windows.keySet().iterator().next());
            }
            int inside=(int)(position-start);
            int n=Math.min(count,window.length-inside);
            if(n<=0)return -1;
            System.arraycopy(window,inside,destination,offset,n);
            return n;
        }
        @Override public long getSize(){return length;}
        @Override public synchronized void close(){closed=true;windows.clear();}
    }
}

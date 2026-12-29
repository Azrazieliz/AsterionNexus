package org.asterion.runtime;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** Platform codec adapter for an already authenticated, private immutable
 * native original. No URI, network, audio decoding, external AI or content
 * selection. Output contains actual compressed-track presentation positions
 * and only the selected real decoded RGBA texels. */
public final class NativeVideoDecode {
    private NativeVideoDecode(){}
    private static native boolean cancelled0();
    private static native long beginObservation0();
    private static native void cancelObservation0(long token);
    private static native void endObservation0(long token);
    private static native String observeOriginal0(long token,String path,String sha,String mime,String request,String limits)throws IOException;

    /** Read actual selected private Library bytes through the very same
     * authenticated native image/video observation path as E04 training. */
    public static JSONObject observeOriginal(File source,String sha,String mime,JSONObject request,JSONObject limits,android.os.CancellationSignal signal)throws Exception{
        long token=beginObservation0();if(token<=0)throw new IOException("E_RESOURCE: native original observation");
        signal.setOnCancelListener(()->cancelObservation0(token));
        try{
            signal.throwIfCanceled();
            String result=observeOriginal0(token,source.getCanonicalPath(),sha,mime,request.toString(),limits.toString());
            signal.throwIfCanceled();return new JSONObject(result);
        }finally{signal.setOnCancelListener(null);endObservation0(token);}
    }
    private static void check() throws IOException { if(cancelled0()) throw new IOException("E_CANCELLED: original video decode"); }
    private static int positive(JSONObject q,String key)throws Exception{
        long n=q.getLong(key);if(n<=0||n>Integer.MAX_VALUE)throw new IOException("E_RESOURCE: "+key);return (int)n;
    }
    private static int get(MediaFormat f,String k,int fallback){return f.containsKey(k)?f.getInteger(k):fallback;}
    private static void require(boolean valid,String message)throws IOException{if(!valid)throw new IOException(message);}
    private static int sample(ByteBuffer data,int rowStride,int pixelStride,int x,int y)throws IOException{
        long offset=(long)y*rowStride+(long)x*pixelStride+data.position();
        require(offset>=data.position()&&offset<data.limit(),"E_INTEGRITY: decoded YUV plane extent");
        return data.get((int)offset)&255;
    }
    private static int byteValue(double x){return (int)Math.round(Math.max(0,Math.min(255,x)));}
    /** Crop, rotate actual display coordinates, and convert the decoder's
     * reported SDR YUV planes respecting row/pixel stride and color range. */
    private static void rgba(Image image,MediaFormat format,int rotation,int width,int height,int y0,int x0,
                             int rows,int columns,boolean overview,byte[] out,int base)throws Exception{
        require(image!=null&&image.getFormat()==ImageFormat.YUV_420_888,"E_CAPABILITY: platform codec must expose actual YUV420 image planes");
        Image.Plane[] p=image.getPlanes();require(p.length==3,"E_INTEGRITY: decoded YUV plane count");
        ByteBuffer[] planes={p[0].getBuffer(),p[1].getBuffer(),p[2].getBuffer()};int[] stride={p[0].getRowStride(),p[1].getRowStride(),p[2].getRowStride()};int[] pixel={p[0].getPixelStride(),p[1].getPixelStride(),p[2].getPixelStride()};
        Rect crop=image.getCropRect();int rw=crop.width(),rh=crop.height();
        require((rotation%180==0?rw:rh)==width&&(rotation%180==0?rh:rw)==height,"E_INTEGRITY: decoded display dimensions changed");
        int standard=get(format,MediaFormat.KEY_COLOR_STANDARD,0);
        int range=get(format,MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED);
        int transfer=get(format,MediaFormat.KEY_COLOR_TRANSFER,0);
        require(transfer!=MediaFormat.COLOR_TRANSFER_ST2084&&transfer!=MediaFormat.COLOR_TRANSFER_HLG,"E_CAPABILITY: HDR source needs its exact tone mapping");
        double kr,kb;
        if(standard==MediaFormat.COLOR_STANDARD_BT2020){kr=.2627;kb=.0593;}
        else if(standard==MediaFormat.COLOR_STANDARD_BT709||(standard==0&&width>=1280)){kr=.2126;kb=.0722;}
        else {kr=.299;kb=.114;}
        double kg=1-kr-kb;
        for(int y=0;y<rows;y++){check();for(int x=0;x<columns;x++){
            int xx=overview?(int)Math.min(width-1,((2L*x+1)*width)/(2L*columns)):x+x0, yy=overview?(int)Math.min(height-1,((2L*y+1)*height)/(2L*rows)):y+y0,rx,ry;
            switch(rotation){case 90:rx=yy;ry=rh-1-xx;break;case 180:rx=rw-1-xx;ry=rh-1-yy;break;case 270:rx=rw-1-yy;ry=xx;break;default:rx=xx;ry=yy;}
            rx+=crop.left;ry+=crop.top;
            int yv=sample(planes[0],stride[0],pixel[0],rx,ry),uv=sample(planes[1],stride[1],pixel[1],rx/2,ry/2),vv=sample(planes[2],stride[2],pixel[2],rx/2,ry/2);
            boolean full=range==MediaFormat.COLOR_RANGE_FULL;
            double l=full?yv:(yv-16)*255.0/219.0,u=(uv-128)*(full?1.0:255.0/224.0),v=(vv-128)*(full?1.0:255.0/224.0);
            int i=base+(y*columns+x)*4;
            out[i]=(byte)byteValue(l+2*(1-kr)*v);out[i+1]=(byte)byteValue(l-2*kb*(1-kb)/kg*u-2*kr*(1-kr)/kg*v);out[i+2]=(byte)byteValue(l+2*(1-kb)*u);out[i+3]=(byte)255;
        }}
    }
    /** The native caller owns the source path and memory grant. The method is
     * called only from the synchronous native codec adapter and has no path
     * from an executable's untrusted input. */
    static byte[] decode(String path,String encoded,long maximumMemory)throws Exception{
        JSONObject q=new JSONObject(encoded);boolean window="window".equals(q.getString("mode"));
        require(window||"describe".equals(q.getString("mode")),"E_TYPE: ordinary source video window");
        int maximumFrames=positive(q,"maximumFrames"),maximumFramePixels=positive(q,"maximumFramePixels");
        long maximumPixels=q.getLong("maximumPixels");
        int maximumMetadata=positive(q,"maximumMetadataBytes"),maximumSample=positive(q,"maximumEncodedFrameBytes");
        long workLimit=q.getLong("platformWorkLimit"),work=0;
        int clockCapacity=(int)Math.min(maximumFrames,Math.min(maximumMetadata/24,maximumMemory/96));
        require(clockCapacity>0,"E_RESOURCE: actual platform presentation clock workspace");
        MediaExtractor extractor=new MediaExtractor();
        MediaCodec codec=null;
        try{
            // The native frame-study spool is an authenticated anonymous
            // file; open the exact descriptor in this process and hand it
            // to MediaExtractor instead of asking the media service to resolve
            // /proc/self/fd relative to whichever process implements it.
            if(path.startsWith("/proc/self/fd/")){
                try(FileInputStream source=new FileInputStream(path)){extractor.setDataSource(source.getFD());}
            }else extractor.setDataSource(path);
            int track=-1;MediaFormat format=null;
            for(int i=0;i<extractor.getTrackCount();i++){
                MediaFormat f=extractor.getTrackFormat(i);String mime=f.getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("video/")&&(q.isNull("track")||!q.has("track")||q.getInt("track")==i)){
                    track=i;format=f;break;
                }
            }
            require(track>=0&&format!=null,"E_CAPABILITY: platform original video track unavailable");
            require(format.containsKey(MediaFormat.KEY_DURATION),"E_CLOCK: original video track lacks a measured duration");
            final String mime=format.getString(MediaFormat.KEY_MIME);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            String decoderName=new MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format);
            require(decoderName!=null,"E_CAPABILITY: no installed decoder supports this actual original video format");
            long durationUs=format.getLong(MediaFormat.KEY_DURATION);require(durationUs>0,"E_CLOCK: actual source duration");
            int rotation=(get(format,MediaFormat.KEY_ROTATION,0)%360+360)%360;
            require(rotation%90==0,"E_CAPABILITY: actual video orientation is not a quarter turn");
            int rawW=format.getInteger(MediaFormat.KEY_WIDTH),rawH=format.getInteger(MediaFormat.KEY_HEIGHT);
            int cropW=get(format,"crop-right",rawW-1)-get(format,"crop-left",0)+1;
            int cropH=get(format,"crop-bottom",rawH-1)-get(format,"crop-top",0)+1;
            require(cropW>0&&cropH>0&&rawW>0&&rawH>0&&(long)rawW*rawH<=maximumFramePixels,"E_RESOURCE: actual decoded frame extent");
            int width=rotation%180==0?cropW:cropH,height=rotation%180==0?cropH:cropW;
            extractor.selectTrack(track);
            long[] times=new long[Math.min(clockCapacity,4096)];int frames=0;
            while(extractor.getSampleTrackIndex()>=0){
                check();work=Math.addExact(work,128);require(work<=workLimit,"E_RESOURCE: actual platform clock work");long time=extractor.getSampleTime();require(time>=0,"E_CLOCK: negative source presentation position");
                require(frames<clockCapacity,"E_RESOURCE: actual platform presentation clock extent");
                if(frames==times.length)times=Arrays.copyOf(times,Math.min(clockCapacity,Math.multiplyExact(times.length,2)));
                times[frames++]=time;extractor.advance();
            }
            require(frames>0&&(long)width*height<=maximumPixels/frames,"E_RESOURCE: actual complete video extent");
            Arrays.sort(times,0,frames);
            for(int i=1;i<frames;i++)require(times[i]>times[i-1],"E_CLOCK: non-distinct original display timestamps");
            long end=Math.addExact(times[0],durationUs);
            require(end>times[frames-1],"E_CLOCK: actual final picture duration unavailable");
            boolean overview="whole-canvas".equals(q.optString("spatialProjection"));
            int first=0,rows=0,columns=0,take=0,x=0,y=0;
            if(window){
                JSONArray origin=q.getJSONArray("origin"),extent=q.getJSONArray("conditioningExtent");
                require(origin.getInt(0)==0&&extent.getInt(0)==4,"E_SHAPE: actual RGBA source window");
                first=origin.getInt(1);y=origin.getInt(2);x=origin.getInt(3);
                require(first>=0&&first<frames&&x>=0&&x<width&&y>=0&&y<height,"E_SCOPE: original video window");
                take=Math.min(frames-first,extent.getInt(1));rows=Math.min(height-y,extent.getInt(2));columns=Math.min(width-x,extent.getInt(3));
                if(overview){
                    require(x==0&&y==0,"E_SCOPE: whole-canvas platform projection");int ow=extent.getInt(3),oh=extent.getInt(2);
                    if((long)width*oh>=(long)height*ow){columns=ow;rows=Math.max(1,(int)((long)height*ow/width));}
                    else{rows=oh;columns=Math.max(1,(int)((long)width*oh/height));}
                }
                require(take>0&&rows>0&&columns>0,"E_SHAPE: actual original window extent");
            }
            long pixels=(long)rows*columns*take*4;
            require(pixels<=Integer.MAX_VALUE&&pixels*4+(long)rawW*rawH*16+(long)frames*64<=maximumMemory,"E_RESOURCE: platform decoded video working set");
            byte[] rgba=new byte[(int)pixels];
            if(window){
                extractor.seekTo(times[first],MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                codec=MediaCodec.createByCodecName(decoderName);codec.configure(format,null,null,0);codec.start();
                boolean inputDone=false;boolean[] found=new boolean[take];int retained=0;MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
                long lastProgress=android.os.SystemClock.elapsedRealtime();
                while(retained<take){
                    check();boolean progress=false;
                    if(!inputDone){
                        int slot=codec.dequeueInputBuffer(10000);
                        if(slot>=0){
                            ByteBuffer buf=codec.getInputBuffer(slot);require(buf!=null,"E_MEDIA: codec input buffer");buf.clear();
                            long packet=extractor.getSampleSize();
                            if(packet<0){codec.queueInputBuffer(slot,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true;}
                            else{
                                require(packet<=maximumSample&&packet<=buf.capacity(),"E_RESOURCE: encoded source sample extent");
                                work=Math.addExact(work,packet+128);require(work<=workLimit,"E_RESOURCE: actual encoded packet work");
                                int n=extractor.readSampleData(buf,0);require(n==packet,"E_INTEGRITY: exact source packet read");
                                codec.queueInputBuffer(slot,0,n,extractor.getSampleTime(),0);extractor.advance();
                            }
                            progress=true;
                        }
                    }
                    int output=codec.dequeueOutputBuffer(info,10000);
                    if(output>=0){
                        try{
                            if((info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0&&info.size>0){
                                work=Math.addExact(work,Math.multiplyExact((long)rawW*rawH,32L));require(work<=workLimit,"E_RESOURCE: actual decoded frame work");
                                int index=Arrays.binarySearch(times,0,frames,info.presentationTimeUs);
                                require(index>=0,"E_CLOCK: decoded frame timestamp not in original display clock");
                                if(index>=first&&index<first+take){
                                    require(!found[index-first],"E_CLOCK: duplicate selected original frame");
                                    try(Image image=codec.getOutputImage(output)){
                                        rgba(image,codec.getOutputFormat(output),rotation,width,height,y,x,rows,columns,overview,rgba,(index-first)*rows*columns*4);
                                    }
                                    found[index-first]=true;retained++;
                                }
                            }
                            if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0&&retained<take)throw new IOException("E_CLOCK: decoder ended before all selected pictures");
                        }finally{codec.releaseOutputBuffer(output,false);}
                        progress=true;
                    }else if(output==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)progress=true;
                    if(progress)lastProgress=android.os.SystemClock.elapsedRealtime();
                    else require(android.os.SystemClock.elapsedRealtime()-lastProgress<30000,"E_MEDIA: platform decoder stalled");
                }
            }
            // Stable machine-only binary output: exact track and clock, then
            // tightly packed actual display RGBA for the selected window.
            ByteArrayOutputStream bytes=new ByteArrayOutputStream(Math.toIntExact(80L+8L*frames+pixels+mime.length()));
            try(DataOutputStream out=new DataOutputStream(bytes)){
                out.writeInt(0x41563431);out.writeInt(width);out.writeInt(height);out.writeInt(track);out.writeInt(rotation);out.writeInt(frames);out.writeLong(end);out.writeLong(work);
                out.writeUTF(mime);for(int i=0;i<frames;i++)out.writeLong(times[i]);
                out.writeInt(first);out.writeInt(take);out.writeInt(rows);out.writeInt(columns);out.write(rgba);
            }
            return bytes.toByteArray();
        }finally{
            if(codec!=null){try{codec.stop();}catch(Exception ignored){}codec.release();}
            extractor.release();
        }
    }
}

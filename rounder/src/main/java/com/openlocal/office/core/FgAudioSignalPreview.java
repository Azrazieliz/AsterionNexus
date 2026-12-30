package com.openlocal.office.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaDataSource;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Original-derived, coarse opening RMS visualization, not cover art, audio,
 * notes, pitch, reconstruction or a fictitious waveform. Only positively
 * cover-free supported containers qualify. No original or PCM is retained. */
public final class FgAudioSignalPreview {
    public static final String KIND="audio-opening-signal-v1";
    private static final int BINS=24, SECONDS=6;
    private FgAudioSignalPreview(){}
    private static void active()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Audio signal preview stopped");
    }
    private static byte[] read(MediaDataSource source,long at,int count)throws IOException{
        if(at<0||count<0||at>source.getSize()-count)throw new IOException("Audio metadata extent changed");
        byte[] data=new byte[count];int done=0;
        while(done<count){active();int n=source.readAt(at+done,data,done,count-done);
            if(n<=0||n>count-done)throw new IOException("Incomplete audio metadata");done+=n;}
        return data;
    }
    private static String ascii(byte[] b,int first,int count){return new String(b,first,count,StandardCharsets.US_ASCII);}
    private static long u32(byte[] b,int at){
        return (b[at]&255L)|((b[at+1]&255L)<<8)|((b[at+2]&255L)<<16)|((b[at+3]&255L)<<24);
    }
    private static int u16(byte[] b,int at){return (b[at]&255)|((b[at+1]&255)<<8);}
    private static final class Wav{
        long first,bytes;int rate,channels,width,tag,align;
    }
    /** Only conventional RIFF PCM/float with an exhaustive safe chunk roster.
     * An ID3, unknown/private chunk, RF64 or malformed extent is not proof
     * of absent artwork. Audio data is skipped by extent, not fetched. */
    private static Wav wave(MediaDataSource source)throws IOException{
        byte[] head=read(source,0,12);
        if(!ascii(head,0,4).equals("RIFF")||!ascii(head,8,4).equals("WAVE")||u32(head,4)+8L!=source.getSize())return null;
        Wav result=new Wav();boolean fmt=false,data=false;
        long at=12;
        while(at<source.getSize()){
            byte[] h=read(source,at,8);String kind=ascii(h,0,4);long n=u32(h,4),first=at+8;
            if(n>source.getSize()-first)return null;
            switch(kind){
                case "fmt ":
                    if(fmt||n!=16&&n!=18)return null;
                    byte[] f=read(source,first,(int)n);result.tag=u16(f,0);result.channels=u16(f,2);
                    long rate=u32(f,4),byteRate=u32(f,8);result.align=u16(f,12);int bits=u16(f,14);
                    if(rate<=0||rate>Integer.MAX_VALUE||result.channels<=0||bits%8!=0||
                        !(result.tag==1&&(bits==8||bits==16||bits==24||bits==32)||result.tag==3&&bits==32)||
                        result.align!=(long)result.channels*(bits/8)||byteRate!=rate*result.align||
                        n==18&&u16(f,16)!=0)return null;
                    result.rate=(int)rate;result.width=bits/8;fmt=true;break;
                case "data":
                    if(data||n<=0)return null;result.first=first;result.bytes=n;data=true;break;
                case "fact": if(n!=4)return null;break;
                case "JUNK": case "PAD ": break;
                case "LIST":
                    if(n<4||!ascii(read(source,first,4),0,4).equals("INFO"))return null;
                    if(!info(source,first+4,first+n))return null;break;
                default:return null;
            }
            at=first+n+(n&1);if(at>source.getSize())return null;
        }
        return at==source.getSize()&&fmt&&data&&result.bytes%result.align==0?result:null;
    }
    private static boolean info(MediaDataSource source,long at,long until)throws IOException{
        while(at<until){
            if(until-at<8)return false;
            byte[] b=read(source,at,8);String type=ascii(b,0,4);long count=u32(b,4);
            // Existing standardized textual RIFF INFO fields only.
            if(!type.matches("I(ARL|ART|CMS|CMT|COP|CRD|ENG|GNR|KEY|MED|NAM|PLT|PRD|SBJ|SFT|RCD|RTH|SRC|SFX|TCH|TRK|URL)"))return false;
            at+=8;if(count>until-at)return false;at+=count+(count&1);if(at>until)return false;
        }
        return at==until;
    }
    /** Native FLAC metadata, all blocks enumerated. Picture blocks, cover
     * keys in Vorbis comments or unsupported application blocks defer. */
    private static boolean flac(MediaDataSource source)throws IOException{
        if(!ascii(read(source,0,4),0,4).equals("fLaC"))return false;
        long at=4;boolean first=true,last=false;
        while(!last){
            byte[] h=read(source,at,4);int type=h[0]&127;
            last=(h[0]&128)!=0;int n=((h[1]&255)<<16)|((h[2]&255)<<8)|(h[3]&255);
            at+=4;if(n>source.getSize()-at)return false;
            if(first&&(type!=0||n!=34)||!first&&type==0)return false;
            if(type==4){if(!comments(source,at,n))return false;}
            else if(type!=0&&type!=1&&type!=3&&type!=5)return false;
            at+=n;first=false;
        }
        return at<source.getSize();
    }
    private static boolean comments(MediaDataSource source,long at,int extent)throws IOException{
        long end=at+extent;
        if(end-at<8)return false;
        long vendor=u32(read(source,at,4),0);at+=4;if(vendor>end-at-4)return false;at+=vendor;
        long count=u32(read(source,at,4),0);at+=4;if(count>(end-at)/4)return false;
        for(long i=0;i<count;i++){
            if(end-at<4)return false;long bytes=u32(read(source,at,4),0);at+=4;
            if(bytes<=0||bytes>end-at)return false;
            // Field names are printable ASCII before '='; inspect this
            // short name without retaining a possibly huge comment value.
            byte[] prefix=read(source,at,(int)Math.min(256,bytes));int equal=-1;
            for(int j=0;j<prefix.length;j++){if(prefix[j]=='='){equal=j;break;}if(prefix[j]<32||prefix[j]>126)return false;}
            if(equal<=0)return false;String key=ascii(prefix,0,equal).toUpperCase(Locale.ROOT);
            if(key.contains("COVER")||key.contains("PICTURE")||key.contains("ARTWORK"))return false;
            at+=bytes;
        }
        return at==end;
    }
    private static final class Signal{
        final int rate,channels;final long target;
        final double[] power=new double[BINS];final long[] samples=new long[BINS];
        long frames;
        Signal(int rate,int channels)throws IOException{
            if(rate<=0||channels<=0)throw new IOException("Invalid audio clock");
            this.rate=rate;this.channels=channels;target=(long)rate*SECONDS;
        }
        void consume(ByteBuffer data,int encoding)throws IOException{
            int width=encoding==AudioFormat.ENCODING_PCM_8BIT?1:encoding==AudioFormat.ENCODING_PCM_16BIT?2:
                encoding==AudioFormat.ENCODING_PCM_24BIT_PACKED?3:
                encoding==AudioFormat.ENCODING_PCM_32BIT||encoding==AudioFormat.ENCODING_PCM_FLOAT?4:0;
            if(width==0||data.remaining()%Math.multiplyExact(width,channels)!=0)throw new IOException("Unsupported decoded audio layout");
            data.order(ByteOrder.LITTLE_ENDIAN);
            while(data.hasRemaining()&&frames<target){
                if((frames&4095)==0)active();
                double sum=0;
                for(int ch=0;ch<channels;ch++){
                    double v;
                    if(width==1)v=((data.get()&255)-128)/128.0;
                    else if(width==2)v=data.getShort()/32768.0;
                    else if(width==3)v=((data.get()&255)|((data.get()&255)<<8)|(data.get()<<16))/8388608.0;
                    else if(encoding==AudioFormat.ENCODING_PCM_FLOAT)v=data.getFloat();
                    else v=data.getInt()/2147483648.0;
                    if(!Double.isFinite(v)||v < -1.0||v > 1.0)throw new IOException("Unsupported sample amplitude");
                    sum+=v*v;
                }
                int bin=(int)(frames*BINS/target);power[bin]+=sum/channels;samples[bin]++;frames++;
            }
        }
        Bitmap image()throws IOException{
            active();if(frames<=0)throw new IOException("No decoded audio samples");
            Bitmap bitmap=Bitmap.createBitmap(1000,650,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);canvas.drawColor(Color.rgb(30,37,46));
            Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);p.setColor(Color.rgb(178,190,206));p.setTextSize(43);
            canvas.drawText("Opening audio signal",55,78,p);p.setTextSize(26);
            canvas.drawText(String.format(Locale.ROOT,"Measured %.2f s · coarse RMS",frames/(double)rate),55,126,p);
            p.setColor(Color.rgb(65,79,97));p.setStrokeWidth(3);canvas.drawLine(55,350,945,350,p);
            p.setColor(Color.rgb(127,174,212));p.setStrokeWidth(18);p.setStrokeCap(Paint.Cap.ROUND);
            int used=(int)((frames-1)*BINS/target)+1;
            for(int i=0;i<used;i++){
                if(samples[i]<=0)continue;
                double rms=Math.sqrt(power[i]/samples[i]);
                float x=55+(i+.5f)*890/used,dy=(float)(210*rms);
                canvas.drawLine(x,350-dy,x,350+dy,p);
            }
            p.setStrokeWidth(1);p.setTextSize(24);p.setColor(Color.rgb(178,190,206));
            canvas.drawText("Actual measured source amplitude · not cover art",55,600,p);
            return bitmap;
        }
    }
    private static Signal decodeWave(MediaDataSource source,Wav wave)throws IOException{
        Signal signal=new Signal(wave.rate,wave.channels);
        int encoding=wave.tag==3?AudioFormat.ENCODING_PCM_FLOAT:wave.width==1?AudioFormat.ENCODING_PCM_8BIT:
            wave.width==2?AudioFormat.ENCODING_PCM_16BIT:wave.width==3?AudioFormat.ENCODING_PCM_24BIT_PACKED:AudioFormat.ENCODING_PCM_32BIT;
        long count=Math.min(wave.bytes/wave.align,signal.target),done=0;
        while(done<count){
            int frames=(int)Math.min(count-done,Math.max(1,65536/wave.align));
            byte[] data=read(source,wave.first+done*wave.align,Math.multiplyExact(frames,wave.align));
            signal.consume(ByteBuffer.wrap(data),encoding);done+=frames;
        }
        return signal;
    }
    private static Signal decodeAudio(MediaDataSource source,java.util.Set<String> codecs)throws Exception{
        MediaExtractor extractor=new MediaExtractor();MediaCodec decoder=null;
        try{
            // The outer verifier owns the range source. Some platform
            // extractors close their MediaDataSource on release.
            extractor.setDataSource(new MediaDataSource(){
                @Override public int readAt(long p,byte[] b,int o,int n)throws IOException{return source.readAt(p,b,o,n);}
                @Override public long getSize()throws IOException{return source.getSize();}
                @Override public void close(){}
            });
            if(extractor.getTrackCount()!=1)throw new IOException("Unsupported audio track roster");
            MediaFormat format=extractor.getTrackFormat(0);String mime=format.getString(MediaFormat.KEY_MIME);
            if(mime==null||!codecs.contains(mime))throw new IOException("Unsupported native audio decoder route");
            extractor.selectTrack(0);decoder=MediaCodec.createDecoderByType(mime);decoder.configure(format,null,null,0);decoder.start();
            long declared=format.containsKey(MediaFormat.KEY_DURATION)?format.getLong(MediaFormat.KEY_DURATION):-1L;
            Signal signal=null;int encoding=0;boolean inputDone=false,outputDone=false;
            Long first=null;long progress=SystemClock.elapsedRealtime();MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            while(!outputDone&&(signal==null||signal.frames<signal.target)){
                active();if(SystemClock.elapsedRealtime()-progress>15000)throw new IOException("Audio decoder made no progress");
                if(!inputDone){
                    int slot=decoder.dequeueInputBuffer(1000);
                    if(slot>=0){
                        ByteBuffer input=decoder.getInputBuffer(slot);if(input==null)throw new IOException("Audio decoder input unavailable");input.clear();
                        long pts=extractor.getSampleTime();
                        if(pts<0){decoder.queueInputBuffer(slot,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputDone=true;}
                        else{
                            if(extractor.getSampleTrackIndex()!=0||(extractor.getSampleFlags()&(MediaExtractor.SAMPLE_FLAG_ENCRYPTED|MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME))!=0)
                                throw new IOException("Unsupported audio packet");
                            int count=extractor.readSampleData(input,0);if(count<=0||count>input.capacity())throw new IOException("Incomplete audio packet");
                            decoder.queueInputBuffer(slot,0,count,pts,0);extractor.advance();
                        }
                        progress=SystemClock.elapsedRealtime();
                    }
                }
                int slot=decoder.dequeueOutputBuffer(info,1000);
                if(slot==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED||slot>=0&&signal==null){
                    MediaFormat f=decoder.getOutputFormat();
                    int rate=f.getInteger(MediaFormat.KEY_SAMPLE_RATE),channels=f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    int e=f.containsKey(MediaFormat.KEY_PCM_ENCODING)?f.getInteger(MediaFormat.KEY_PCM_ENCODING):AudioFormat.ENCODING_PCM_16BIT;
                    if(signal==null){signal=new Signal(rate,channels);encoding=e;}
                    else if(signal.rate!=rate||signal.channels!=channels||encoding!=e)throw new IOException("Audio layout changed");
                    progress=SystemClock.elapsedRealtime();
                }
                if(slot>=0){
                    try{
                        if(info.size>0&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                            if(signal==null)throw new IOException("No decoded audio layout");
                            if(first==null)first=info.presentationTimeUs;
                            long expected=signal.frames*1_000_000L/signal.rate;
                            if(Math.abs(info.presentationTimeUs-first-expected)>Math.max(2L,3_000_000L/signal.rate))
                                throw new IOException("Discontinuous opening audio clock");
                            ByteBuffer data=decoder.getOutputBuffer(slot);
                            if(data==null||info.offset<0||info.size<0||(long)info.offset+info.size>data.capacity())
                                throw new IOException("Incomplete audio decoder output");
                            data=data.duplicate();data.position(info.offset);data.limit(info.offset+info.size);signal.consume(data,encoding);
                        }
                        outputDone=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                    }finally{decoder.releaseOutputBuffer(slot,false);}
                    progress=SystemClock.elapsedRealtime();
                }
            }
            if(signal==null||signal.frames<=0||signal.frames<signal.target&&(!inputDone||!outputDone||
                declared<=0||Math.abs(signal.frames*1_000_000L/signal.rate-declared)>Math.max(50_000L,3_000_000L/signal.rate)))
                throw new IOException("Incomplete opening audio measurement");
            return signal;
        }finally{try{if(decoder!=null)decoder.release();}finally{extractor.release();}}
    }
    public static Bitmap render(MediaDataSource source)throws Exception{return render(source,null,null);}
    static Bitmap render(MediaDataSource source,FgCoverFreeOgg.Progress progress,FgCoverFreeMp3.Progress mp3Progress)throws Exception{
        active();if(source.getSize()<12)return null;
        byte[] magic=read(source,0,4);
        Signal signal;
        if(ascii(magic,0,4).equals("RIFF")){
            Wav w=wave(source);if(w==null)return null;signal=decodeWave(source,w);
        }else if(ascii(magic,0,4).equals("fLaC")){
            if(!flac(source))return null;signal=decodeAudio(source,java.util.Set.of("audio/flac"));
        }else if(ascii(magic,0,4).equals("OggS")){
            FgCoverFreeOgg.Roster roster=FgCoverFreeOgg.inspect(source);
            if(roster==null)return null;
            signal=decodeAudio(source,java.util.Set.of(roster.mime()));
            if(signal.rate!=roster.rate||signal.channels!=roster.channels||!roster.complete(source,progress))return null;
        }else if(ascii(magic,0,3).equals("ID3")||(magic[0]&255)==255&&(magic[1]&224)==224){
            FgCoverFreeMp3.Roster roster=FgCoverFreeMp3.inspect(source);
            if(roster==null)return null;
            signal=decodeAudio(source,java.util.Set.of("audio/mpeg"));
            if(signal.rate!=roster.rate||signal.channels!=roster.channels||!roster.complete(source,mp3Progress))return null;
        }else if(ascii(read(source,0,8),4,4).equals("ftyp")){
            if(!FgCoverFreeIsoAudio.absent(source))return null;
            signal=decodeAudio(source,java.util.Set.of("audio/mp4a-latm","audio/alac","audio/opus","audio/flac","audio/ac3","audio/eac3","audio/raw"));
        }else return null;
        active();return signal.image();
    }
    /** Same exact selected local/Registry descriptor, no temporary original. */
    public static Bitmap local(Context c,Uri uri,long expected)throws Exception{
        ParcelFileDescriptor fd=c.getContentResolver().openFileDescriptor(uri,"r");
        if(fd==null)throw new IOException("Audio source unavailable");
        java.io.FileInputStream input=new ParcelFileDescriptor.AutoCloseInputStream(fd);
        class LocalSource extends MediaDataSource{
            private final FileChannel channel=input.getChannel();
            private IOException failure;
            @Override public synchronized int readAt(long pos,byte[] b,int off,int len)throws IOException{
                try{
                    active();if(len==0)return 0;
                    if(pos<0||off<0||len<0||off>b.length-len)throw new IOException("Invalid audio source range");
                    if(pos>=expected)return -1;
                    int n=channel.read(ByteBuffer.wrap(b,off,(int)Math.min(len,expected-pos)),pos);
                    if(n<=0)throw new IOException("Incomplete audio source range");
                    return n;
                }catch(IOException e){if(failure==null)failure=e;throw e;}
            }
            synchronized void requireHealthy()throws IOException{if(failure!=null)throw failure;}
            @Override public long getSize()throws IOException{return channel.size();}
            @Override public void close()throws IOException{input.close();}
        }
        try(LocalSource source=new LocalSource()){
            if(expected<=0||source.getSize()!=expected)throw new IOException("Audio source extent changed");
            Bitmap image=render(source);
            try{source.requireHealthy();if(source.getSize()!=expected)throw new IOException("Audio source changed");return image;}
            catch(Exception e){if(image!=null)image.recycle();throw e;}
        }
    }
}

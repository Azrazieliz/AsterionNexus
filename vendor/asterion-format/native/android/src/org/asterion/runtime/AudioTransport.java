package org.asterion.runtime;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

/** Streams verified PCM windows. The device playback head supplies the synchronized visual clock. */
final class AudioTransport implements AutoCloseable {
    private final NativePackage file;
    private final JSONObject pinned;
    private final WaveformOrigin waveOrigin;
    private AudioTrack output;
    private ForeignMemory.Lease outputMemory,pendingMemory,loopMemory;
    private int rate, channels;
    private long length, origin, submitted, playbackEpoch, previousHead;
    private long rangeStart,rangeEnd;
    private short[] pendingSamples;
    private short[] loopSamples;
    private String sourceObject,sourceRevision,sourceResource;
    private long pendingStart,firstSubmittedSourceFrame=-1;
    private int pendingOffset;
    private boolean checked;
    private boolean finished,waveObserved;
    /** Already verified PCM bin; this augments the existing exact source pin, not its rights. */
    static final class WaveformOrigin{
        final String namespace,revision,object,resource;
        final int sampleRate,bin;
        final long first,end;
        WaveformOrigin(JSONObject handle,String resource,JSONObject measuredBin,int rate)throws Exception{
            namespace=handle.getString("namespace");revision=handle.getString("revision");object=handle.getString("object");
            this.resource=resource;sampleRate=rate;bin=measuredBin.getInt("index");
            first=measuredBin.getLong("startFrame");end=measuredBin.getLong("endFrame");
            if(resource==null||resource.isEmpty()||rate<=0||bin<0||first<0||end<=first)
                throw new IOException("E_INTEGRITY: invalid verified waveform origin");
        }
    }
    AudioTransport(NativePackage file) { this(file,null); }
    AudioTransport(NativePackage file,JSONObject pinned) { this(file,pinned,null); }
    AudioTransport(NativePackage file,JSONObject pinned,WaveformOrigin waveOrigin) { this.file=file;this.pinned=pinned;this.waveOrigin=waveOrigin; }
    private String window(long start,int frames) throws Exception {
        if(pinned==null)return file.request("{\"method\":\"audio\",\"start\":"+start+",\"frames\":"+frames+"}");
        JSONObject request=new JSONObject().put("method","audio").put("object",pinned.getString("object"))
            .put("namespace",pinned.getString("namespace")).put("revision",pinned.getString("revision"))
            .put("expected",pinned.getString("revision")).put("start",start).put("frames",frames);
        for(String k:new String[]{"outputView","hostView"})if(pinned.has(k))request.put(k,pinned.get(k));
        String raw=file.request(request.toString());JSONObject packet=new JSONObject(raw);
        if(!pinned.getString("object").equals(packet.getString("object"))||!pinned.getString("revision").equals(packet.getString("revision")))
            throw new IOException("E_INTEGRITY: retained audio source identity changed");
        return raw;
    }
    private short[] decode(JSONObject packet,long start,int frames)throws Exception{
        if(packet.getInt("sampleRate")!=rate||packet.getInt("channels")!=channels||packet.getLong("lengthFrames")!=length||
            packet.getLong("start")!=start||packet.getInt("frames")!=frames||!sourceObject.equals(packet.getString("object"))||!sourceRevision.equals(packet.getString("revision"))||!sourceResource.equals(packet.getString("resource")))
            throw new IOException("E_INTEGRITY: exact native audio window changed");
        JSONArray values=packet.getJSONArray("samples");if(values.length()!=Math.multiplyExact(frames,channels))throw new IOException("E_INTEGRITY: native audio window extent");
        short[] result=new short[values.length()];for(int i=0;i<result.length;i++){int sample=values.getInt(i);if(sample<Short.MIN_VALUE||sample>Short.MAX_VALUE)throw new IOException("E_INTEGRITY: PCM transport sample range");result[i]=(short)sample;}return result;
    }
    private static long pcmBytes(int frames,int channels){
        return Math.addExact(4096,Math.multiplyExact(Math.multiplyExact((long)frames,channels),2));
    }
    private short[] readWindow(long start,int frames)throws Exception{
        long samples=Math.multiplyExact((long)frames,channels);
        // Array references, boxed numeric tokens, UTF-16 wire and parser
        // scratch can coexist with the retained short[] granted by the caller.
        long workspace=Math.addExact(64L<<10,Math.multiplyExact(samples,96));
        try(ForeignMemory.Lease parse=ForeignMemory.reserve(workspace)){
            String encoded=window(start,frames);
            if(encoded.length()>Math.addExact(16384,Math.multiplyExact(samples,8)))
                throw new IOException("E_INTEGRITY: native PCM packet exceeds its bounded envelope");
            return decode(new JSONObject(encoded),start,frames);
        }
    }
    private void poolLoop(int frames)throws Exception{
        ForeignMemory.Lease reservation=ForeignMemory.reserve(pcmBytes(frames,channels));
        try{loopSamples=readWindow(rangeStart,frames);loopMemory=reservation;reservation=null;}
        finally{if(reservation!=null)reservation.close();}
    }
    private void poolPending(long start,int frames)throws Exception{
        ForeignMemory.Lease reservation=ForeignMemory.reserve(pcmBytes(frames,channels));
        try {
            if(loopSamples!=null){
                short[] working=new short[Math.multiplyExact(frames,channels)];long frame=start-rangeStart;
                for(int at=0;at<frames;at++){
                    int offset=Math.toIntExact((frame+at)%(rangeEnd-rangeStart))*channels;
                    System.arraycopy(loopSamples,offset,working,at*channels,channels);
                }
                pendingSamples=working;
            }else pendingSamples=readWindow(start,frames);
            pendingMemory=reservation;reservation=null;pendingOffset=0;pendingStart=start;
        } finally {if(reservation!=null)reservation.close();}
    }
    private void releasePending(){
        pendingSamples=null;pendingOffset=0;
        if(pendingMemory!=null){pendingMemory.close();pendingMemory=null;}
    }
    int advance(int tick,boolean playing) throws Exception {return advance(tick,playing,true);}
    boolean finished(){return finished;}
    /** Read on the owning media worker; these are actual device counters,
     * not a perceptual, acoustic-loopback or audible-quality judgment. */
    JSONObject observation() throws Exception {
        JSONObject value=new JSONObject().put("scope","actual Android AudioTrack submission/playback counters")
            .put("active",output!=null).put("finished",finished).put("audibleQualityObserved",false);
        if(output!=null){
            long head=Integer.toUnsignedLong(output.getPlaybackHeadPosition());
            long epoch=playbackEpoch+(head<previousHead?(1L<<32):0);
            value.put("sampleRate",rate).put("channels",channels).put("lengthFrames",length)
                .put("originFrame",origin).put("submittedFrames",submitted-origin).put("playbackHeadFrames",epoch+head)
                .put("rangeStartFrame",rangeStart).put("rangeEndFrame",rangeEnd)
                .put("playState",output.getPlayState()).put("underrunCount",output.getUnderrunCount());
        }
        return value;
    }
    JSONObject waveformPlaybackObservation() throws Exception{
        if(waveOrigin==null||waveObserved||output==null||firstSubmittedSourceFrame<0)return null;
        JSONObject actual=observation();
        if(actual.getLong("playbackHeadFrames")<=0)return null;
        if(firstSubmittedSourceFrame!=waveOrigin.first||origin!=waveOrigin.first)
            throw new IOException("E_INTEGRITY: retained audio did not start at the selected PCM frame");
        waveObserved=true;
        return actual.put("schema","asterion.retained-waveform-seek/1")
            .put("namespace",waveOrigin.namespace).put("revision",sourceRevision).put("object",sourceObject).put("resource",sourceResource)
            .put("bin",waveOrigin.bin).put("selectedStartFrame",waveOrigin.first).put("selectedEndFrame",waveOrigin.end)
            .put("firstSubmittedSourceFrame",firstSubmittedSourceFrame);
    }
    int advance(int tick,boolean playing,boolean loop) throws Exception {return advance(tick,playing,loop,(long)tick*50);}
    int advance(int tick,boolean playing,boolean loop,long timeMs) throws Exception {
        return advance(tick,playing,loop,timeMs,null);
    }
    private long position(long frame,boolean loop){return loop?rangeStart+Math.floorMod(frame-rangeStart,rangeEnd-rangeStart):frame;}
    int advance(int tick,boolean playing,boolean loop,long timeMs,JSONObject range) throws Exception {
        if(!playing){close();return tick;}
        if(!checked)try(ForeignMemory.Lease metadata=ForeignMemory.reserve(128L<<10)){
            checked=true;
            String descriptor=window(0,0);
            if(descriptor.length()>16384)throw new IOException("E_INTEGRITY: bounded native PCM metadata");
            if(!"null".equals(descriptor)){
                JSONObject m=new JSONObject(descriptor);
                rate=m.getInt("sampleRate");channels=m.getInt("channels");length=m.getLong("lengthFrames");
                sourceObject=m.getString("object");sourceRevision=m.getString("revision");sourceResource=m.getString("resource");
                if(waveOrigin!=null&&(pinned==null||!waveOrigin.namespace.equals(pinned.getString("namespace"))||
                    !waveOrigin.object.equals(sourceObject)||!waveOrigin.revision.equals(sourceRevision)||
                    !waveOrigin.resource.equals(sourceResource)||waveOrigin.sampleRate!=rate||waveOrigin.end>length||range!=null))
                    throw new IOException("E_STALE: verified waveform origin differs from the actual retained PCM source");
                if(length<=0||rate<=0||channels<1||channels>8)throw new IOException("E_CAPABILITY: Android conventional PCM playback");
                rangeStart=0;rangeEnd=length;
                if(range!=null&&m.getString("object").equals(range.optString("object"))){
                    if(range.getInt("sampleRate")!=rate||!m.getString("revision").equals(range.getString("revision")))throw new IOException("E_STALE: exact phrase loop source clock");
                    rangeStart=range.getLong("startFrame");rangeEnd=range.getLong("endFrame");
                    if(rangeStart<0||rangeStart>=rangeEnd||rangeEnd>length)throw new IOException("E_RANGE: actual phrase loop interval");
                }
                // A short exact phrase repeats from one verified bounded
                // PCM window. Requerying a one-sample loop once per UI frame
                // would otherwise create gaps unrelated to the source.
                if(loop&&rangeEnd-rangeStart<=32768)poolLoop(Math.toIntExact(rangeEnd-rangeStart));
                int[] masks={0x4,0x3,0x7,0x33,0x37,0x3f,0x70f,0x63f};
                int mask=m.getInt("channelMask");
                if(mask!=masks[channels-1])throw new IOException("E_INTEGRITY: unsupported or ambiguous speaker layout");
                // Android positional speaker bits are WAVE bits shifted by two.
                // Do not reduce a multichannel source to stereo on rejection.
                int layout=channels==1?AudioFormat.CHANNEL_OUT_MONO:mask<<2;
                int minimum=AudioTrack.getMinBufferSize(rate,layout,AudioFormat.ENCODING_PCM_16BIT);
                if(minimum<=0)throw new IOException("E_CAPABILITY: device does not support the declared "+channels+"-channel PCM layout");
                AudioFormat format=new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(layout).build();
                AudioAttributes attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
                int request=Math.max(minimum,Math.multiplyExact(rate,channels)/2);
                long workspace=Math.addExact(64L<<10,Math.multiplyExact((long)request,2));
                outputMemory=ForeignMemory.reserve(workspace);
                output=new AudioTrack(attributes,format,request,AudioTrack.MODE_STREAM,AudioManager.AUDIO_SESSION_ID_GENERATE);
                if(output.getState()!=AudioTrack.STATE_INITIALIZED)throw new IOException("E_CAPABILITY: audio device");
                long actual=pcmBytes(output.getBufferCapacityInFrames(),channels);
                if(actual>workspace)throw new IOException("E_RESOURCE_EXHAUSTED: Android audio track exceeds its admitted client capacity");
                long requested=waveOrigin==null?Math.multiplyExact(timeMs,rate)/1000:waveOrigin.first;
                // A phrase request names an exact first sample; converting
                // it through milliseconds may round immediately before it.
                origin=requested<rangeStart||requested>=rangeEnd?rangeStart:requested;submitted=origin;output.play();
            }
        } catch(Exception failure){close();throw failure;}
        if(output==null)return tick;
        long head=Integer.toUnsignedLong(output.getPlaybackHeadPosition());
        if(head<previousHead)playbackEpoch+=1L<<32;
        previousHead=head;
        long played=origin+playbackEpoch+head;
        if(!loop&&played>=rangeEnd){finished=true;output.pause();return (int)(rangeEnd*20/rate);}
        for(int pump=0;pump<4&&submitted-played<rate/6;pump++){
        if(pendingSamples==null){
            long start=position(submitted,loop);
            if(start>=rangeEnd)return (int)(position(played,loop)*20/rate);
            int n=(int)Math.min(32768,Math.max(1,rate/5));
            if(loopSamples==null)n=(int)Math.min(n,rangeEnd-start);
            poolPending(start,n);
        }
        if(pendingSamples!=null){
            int accepted=output.write(pendingSamples,pendingOffset,pendingSamples.length-pendingOffset,AudioTrack.WRITE_NON_BLOCKING);
            if(accepted<0)throw new IOException("E_MEDIA: AudioTrack write "+accepted);
            if(accepted==0)break;
            int completeBefore=pendingOffset/channels;
            pendingOffset+=accepted;
            int complete=pendingOffset/channels-completeBefore;
            if(complete>0&&firstSubmittedSourceFrame<0)firstSubmittedSourceFrame=pendingStart+completeBefore;
            submitted+=complete;
            if(pendingOffset==pendingSamples.length)releasePending();
        }
        }
        return (int)(position(played,loop)*20/rate);
    }
    @Override public void close(){
        checked=false;finished=false;releasePending();
        loopSamples=null;if(loopMemory!=null){loopMemory.close();loopMemory=null;}
        playbackEpoch=0;previousHead=0;firstSubmittedSourceFrame=-1;waveObserved=false;
        try{if(output!=null)output.release();}
        finally{output=null;if(outputMemory!=null){outputMemory.close();outputMemory=null;}}
    }
}

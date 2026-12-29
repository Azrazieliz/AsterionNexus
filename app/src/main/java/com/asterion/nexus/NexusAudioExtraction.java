package com.asterion.nexus;

import android.content.Context;
import android.media.*;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Native lossless selected-track extraction, with exact packet, decoder
 * configuration and durable output custody. No recode or codec relabel. */
public final class NexusAudioExtraction {
    private NexusAudioExtraction(){}
    private record Profile(String codec,String label,String extension,String mime,int container,boolean interval){}
    private static Profile profile(String codec){
        if(codec==null)return null;
        return switch(codec){
            case "audio/mp4a-latm" -> new Profile(codec,"AAC","m4a","audio/mp4",MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,true);
            case "audio/opus" -> new Profile(codec,"Opus","ogg","audio/ogg",MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,false);
            case "audio/vorbis" -> new Profile(codec,"Vorbis","webm","audio/webm",MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM,false);
            case "audio/3gpp" -> new Profile(codec,"AMR-NB","mp4","audio/mp4",MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,false);
            case "audio/amr-wb" -> new Profile(codec,"AMR-WB","mp4","audio/mp4",MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,false);
            default -> null;
        };
    }
    public static final class Track {
        public final int index;
        public final String description;
        public final boolean intervalSupported;
        Track(int index,String description,boolean intervalSupported){this.index=index;this.description=description;this.intervalSupported=intervalSupported;}
    }
    private static void require(boolean value,String reason)throws IOException{if(!value)throw new IOException(reason);}
    private static void active()throws InterruptedIOException{if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Extraction cancelled");}
    private static MediaExtractor open(File file)throws IOException{
        MediaExtractor ex=new MediaExtractor();
        try{ex.setDataSource(file.getAbsolutePath());return ex;}
        catch(Exception e){ex.release();throw new IOException("Unable to parse media",e);}
    }
    private static boolean configured(MediaFormat f,Profile p){
        if(!f.containsKey(MediaFormat.KEY_SAMPLE_RATE)||f.getInteger(MediaFormat.KEY_SAMPLE_RATE)<=0||
            !f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)||f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)<=0)return false;
        String[] csd=switch(p.codec){case "audio/mp4a-latm"->new String[]{"csd-0"};case "audio/opus"->new String[]{"csd-0","csd-1","csd-2"};
            case "audio/vorbis"->new String[]{"csd-0","csd-1"};default->new String[0];};
        for(String key:csd){ByteBuffer data=f.getByteBuffer(key);if(data==null||!data.hasRemaining())return false;}
        return true;
    }
    private static boolean intervalSupported(MediaFormat f,Profile p){
        // Arbitrary lossless clipping of codecs with pre-roll or nonzero
        // priming/padding needs a different exact edit-clock contract.
        if(!p.interval)return false;
        for(String key:new String[]{"encoder-delay","encoder-padding"})if(f.containsKey(key)&&f.getInteger(key)!=0)return false;
        return true;
    }
    public static List<Track> tracks(Context context,NexusRegistry.Item item)throws IOException{
        try(NexusCloudRetention.ProcessingFile input=NexusCloudRetention.processingFile(context,item,Thread.currentThread()::isInterrupted)){
            ArrayList<Track> result=new ArrayList<>();MediaExtractor ex=open(input.getFile());
            try{for(int i=0;i<ex.getTrackCount();i++){
                active();MediaFormat f=ex.getTrackFormat(i);Profile p=profile(f.getString(MediaFormat.KEY_MIME));if(p==null||!configured(f,p))continue;
                String lang=f.getString("language");
                result.add(new Track(i,"Track "+(i+1)+" · "+p.label+(lang==null?"":" · "+lang)+" · "+f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)+
                    " channels · "+f.getInteger(MediaFormat.KEY_SAMPLE_RATE)+" Hz",intervalSupported(f,p)));
            }}finally{ex.release();}return result;
        }
    }
    private static final class Evidence{
        long count,last=Long.MIN_VALUE,first;
        final MessageDigest hash;
        final ByteBuffer header=ByteBuffer.allocate(16);
        Evidence()throws Exception{hash=MessageDigest.getInstance("SHA-256");}
        void add(ByteBuffer sample,int size,long time,int flags)throws IOException{
            require(count==0||time>last,"Nonmonotonic selected audio timeline");
            if(count==0)first=time;
            header.clear();header.putInt(size).putLong(Math.subtractExact(time,first)).putInt(flags);hash.update(header.array());
            ByteBuffer data=sample.duplicate();data.position(0);data.limit(size);hash.update(data);
            last=time;count++;
        }
    }
    /** Actual packet growth plus outstanding native sample-table overhead;
     * the input may be a huge video, so do not allocate against its entire
     * size. The final verified stage is moved rather than duplicated. */
    private static final class AudioBudget {
        final File output;long payload,packets,window,until;
        AudioBudget(File output){this.output=output;}
        void packet(long bytes)throws IOException{
            payload=Math.addExact(payload,bytes);packets=Math.addExact(packets,1L);
            long debit=Math.addExact(bytes,64L),now=android.os.SystemClock.elapsedRealtime();
            if(debit<=window&&now<until){window-=debit;return;}
            refresh(bytes,now);
        }
        void refresh(long incoming,long now)throws IOException{
            long buffered=Math.max(incoming,Math.max(0L,payload-output.length()));
            long pending=Math.addExact(Math.addExact(buffered,Math.multiplyExact(packets,64L)),1L<<20);
            long room=NexusPhoneBudget.INSTANCE.spendable(output.getParentFile());
            require(pending<=room,"Audio extraction needs more temporary workspace above the phone reserve");
            window=Math.min(4L<<20,room-pending);until=now+1000L;
        }
    }
    private static Evidence transfer(MediaExtractor ex,int index,MediaMuxer muxer,int target,long startUs,long endUs,boolean whole,AudioBudget budget)throws Exception{
        ex.selectTrack(index);Evidence evidence=new Evidence();ByteBuffer data=ByteBuffer.allocateDirect(65536);
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        while(ex.getSampleTrackIndex()>=0){
            active();long time=ex.getSampleTime();
            if(!whole&&time>=endUs)break;
            if(!whole&&time<startUs){if(!ex.advance())break;continue;}
            long size=ex.getSampleSize();
            require(size>0&&size<=Integer.MAX_VALUE,"Unsupported audio packet extent");
            int flags=ex.getSampleFlags();require((flags&(MediaExtractor.SAMPLE_FLAG_ENCRYPTED|MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME))==0,"Encrypted or partial audio packet");
            if(data.capacity()<size){Runtime vm=Runtime.getRuntime();long free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory());
                require(size<=free/4,"Insufficient current workspace for this complete audio packet");data=ByteBuffer.allocateDirect((int)size);}
            data.clear();int read=ex.readSampleData(data,0);require(read==size,"Audio packet truncated");
            // Every packet flag and relative presentation time is compared.
            // Whole extraction does not silently skip negative priming PTS.
            evidence.add(data,read,time,flags);
            if(muxer!=null){if(budget!=null)budget.packet(read);info.set(0,read,Math.subtractExact(time,evidence.first),(flags&MediaExtractor.SAMPLE_FLAG_SYNC)!=0?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);
                data.position(0);data.limit(read);muxer.writeSampleData(target,data,info);}
            if(!ex.advance())break;
        }
        require(evidence.count>0,"Audio track is empty");if(budget!=null)budget.refresh(0L,android.os.SystemClock.elapsedRealtime());return evidence;
    }
    private static boolean sameCodec(MediaFormat a,MediaFormat b,Profile p){
        if(!Objects.equals(a.getString(MediaFormat.KEY_MIME),b.getString(MediaFormat.KEY_MIME))||!configured(a,p)||!configured(b,p))return false;
        for(String k:new String[]{"sample-rate","channel-count"})if(a.getInteger(k)!=b.getInteger(k))return false;
        // Missing optional redundant decoder hints are not a codec change.
        // Nonzero priming/padding, however, changes audible extent and is
        // never ignored. A default mono/stereo mask is unambiguous.
        for(String k:new String[]{"encoder-delay","encoder-padding"}){
            int left=a.containsKey(k)?a.getInteger(k):0,right=b.containsKey(k)?b.getInteger(k):0;if(left!=right)return false;
        }
        for(String k:new String[]{"aac-profile","pcm-encoding"})if(a.containsKey(k)&&b.containsKey(k)&&a.getInteger(k)!=b.getInteger(k))return false;
        if(a.containsKey("channel-mask")||b.containsKey("channel-mask")){
            int count=a.getInteger("channel-count"),fallback=count==1?AudioFormat.CHANNEL_OUT_MONO:count==2?AudioFormat.CHANNEL_OUT_STEREO:-1;
            int left=a.containsKey("channel-mask")?a.getInteger("channel-mask"):fallback,right=b.containsKey("channel-mask")?b.getInteger("channel-mask"):fallback;
            if(left!=right||left<0)return false;
        }
        Set<String> keys=new HashSet<>(a.getKeys());keys.addAll(b.getKeys());
        for(String key:keys)if(key.startsWith("csd-")){
            ByteBuffer left=a.getByteBuffer(key),right=b.getByteBuffer(key);
            if(left==null||right==null||!left.duplicate().equals(right.duplicate()))return false;
        }
        return true;
    }
    private static void write(File file,JSONObject value)throws Exception{
        AtomicFile receipt=new AtomicFile(file);FileOutputStream stream=null;
        try{stream=receipt.startWrite();stream.write(value.toString().getBytes(StandardCharsets.UTF_8));receipt.finishWrite(stream);}
        catch(Exception e){if(stream!=null)receipt.failWrite(stream);throw e;}
    }
    private static NexusRegistry.Item source(Context context,NexusRegistry registry,NexusRegistry.Item requested)throws IOException{
        NexusRegistry.Item item=registry.findLocation(requested.locationId,requested.sha256);
        require(item!=null&&item.length==requested.length&&item.sourceKind.equals(requested.sourceKind)&&item.accountKey.equals(requested.accountKey),"Selected audio original changed");
        NexusCloudRetention.requireProcessingSource(context,item);return item;
    }
    private static void binding(JSONObject row,NexusRegistry.Item item,int track,long start,long end,String identity)throws Exception{
        require(row.getInt("version")==2&&identity.equals(row.getString("identity"))&&item.sha256.equals(row.getString("source_sha256"))&&
            item.length==row.getLong("sourceBytes")&&item.locationId==row.getLong("sourceLocation")&&item.sourceKind.equals(row.getString("sourceKind"))&&
            item.accountKey.equals(row.getString("sourceAccount"))&&track==row.getInt("track")&&start==row.getLong("requestedStartUs")&&end==row.getLong("requestedEndUs"),
            "Audio extraction receipt belongs to a different selected original or interval");
    }
    private static File candidate(Context context,String identity,Profile p)throws IOException{
        return NexusOriginalStore.audioCandidate(new File(context.getFilesDir(),"nexus-library"),identity,p.extension);
    }
    private static NexusRegistry.Item register(Context context,NexusRegistry registry,NexusRegistry.Item item,String identity,Profile p,
            JSONObject journal,File receipt,int track,boolean whole)throws Exception{
        require("exact-audio-packets-config-clock/2".equals(journal.getString("verification")),"No exact selected audio proof");
        NexusMediaOutputProof.Proof proof=NexusMediaOutputProof.read(journal);
        NexusRegistry.Item result=registry.findSourceIdentity("nexus-derivative","device",identity);
        if(result==null||!result.sha256.equals(proof.sha256())||result.length!=proof.bytes()||!registry.retainedOutput(result)){
            File stage=candidate(context,identity,p);
            if(stage.isFile())NexusMediaOutputProof.requireExact(stage,proof,Thread.currentThread()::isInterrupted);
            else require(registry.hasMovedVideo(proof),"Verified audio workspace unavailable; recover the exact prepared original");
            active();registry.job(identity,"VERIFIED",proof.bytes(),null);
            result=registry.adoptAudio(identity,p.extension,NexusDerivativePolicy.name(item.displayName,whole?"audio track "+(track+1):"audio interval",p.extension),p.mime,proof,Thread.currentThread()::isInterrupted);
        }
        require(result.sha256.equals(proof.sha256())&&result.length==proof.bytes()&&registry.retainedOutput(result),"Registered audio did not match verified original");
        registry.linkDerivative(result.sha256,item.sha256,"derived_from",identity);
        journal.put("state","INDEXED").put("output_location",result.locationId);write(receipt,journal);registry.job(identity,"INDEXED",result.length,null);
        File stage=candidate(context,identity,p);if(stage.isFile())stage.delete();return result;
    }
    public static synchronized NexusRegistry.Item extract(Context context,NexusRegistry.Item item,int track)throws Exception{return extractRange(context,item,track,0,Long.MAX_VALUE);}
    public static synchronized NexusRegistry.Item extractRange(Context context,NexusRegistry.Item requested,int track,long startUs,long endUs)throws Exception{
        require(startUs>=0&&endUs>startUs&&track>=0,"Choose a nonempty audio interval");
        boolean whole=startUs==0&&endUs==Long.MAX_VALUE;NexusRegistry registry=new NexusRegistry(context);
        NexusRegistry.Item item=source(context,registry,requested);
        String identity="nexus-audio-extraction-v2:"+item.sha256+":"+item.locationId+":"+track+":"+startUs+":"+endUs;
        File root=new File(context.getFilesDir(),"nexus-media-receipts").getCanonicalFile();require(root.isDirectory()||root.mkdirs()||root.isDirectory(),"Receipt storage unavailable");
        File receipt=new File(root,NexusOriginalStore.sourceKey(identity)+".json");
        JSONObject prior=null;try{prior=new JSONObject(new String(new AtomicFile(receipt).readFully(),StandardCharsets.UTF_8));}catch(FileNotFoundException absent){}
        if(prior!=null){binding(prior,item,track,startUs,endUs,identity);String state=prior.optString("state");
            if(state.equals("INDEXED")||state.equals("VERIFIED")){
                Profile p=profile(prior.getString("codec"));require(p!=null&&p.extension.equals(prior.getString("extension")),"Retained audio codec changed");
                return register(context,registry,item,identity,p,prior,receipt,track,whole);
            }
        }
        JSONObject journal=new JSONObject().put("version",2).put("identity",identity).put("source_sha256",item.sha256).put("sourceBytes",item.length)
            .put("sourceLocation",item.locationId).put("sourceKind",item.sourceKind).put("sourceAccount",item.accountKey)
            .put("track",track).put("requestedStartUs",startUs).put("requestedEndUs",endUs).put("state","PROCESSING");
        File output=null;boolean prepared=false;registry.job(identity,"QUEUED",0,null);
        try(NexusCloudRetention.ProcessingFile original=NexusCloudRetention.processingFile(context,item,Thread.currentThread()::isInterrupted)){
            File source=original.getFile();MediaExtractor ex=open(source);MediaFormat format;Profile p;Evidence expected;
            try{
                require(track<ex.getTrackCount(),"Selected track missing");format=ex.getTrackFormat(track);p=profile(format.getString(MediaFormat.KEY_MIME));
                require(p!=null&&configured(format,p),"No native lossless container for the selected audio codec");
                require(whole||intervalSupported(format,p),"This codec requires an exact pre-roll/priming edit; use whole-track extraction");
                journal.put("codec",p.codec).put("extension",p.extension).put("originalLanguage",format.getString("language"));write(receipt,journal);
                output=candidate(context,identity,p);if(output.exists())require(output.delete(),"Previous incomplete audio stage could not be released");
                registry.job(identity,"RECEIVING",0,null);MediaMuxer muxer=new MediaMuxer(output.getAbsolutePath(),p.container);
                try{int target=muxer.addTrack(format);muxer.start();expected=transfer(ex,track,muxer,target,startUs,endUs,whole,new AudioBudget(output));muxer.stop();}
                finally{muxer.release();}
            }finally{ex.release();}
            try(RandomAccessFile file=new RandomAccessFile(output,"rw")){file.getFD().sync();}registry.job(identity,"BYTES_COMPLETE",output.length(),null);
            MediaExtractor verify=open(output);
            try{
                require(verify.getTrackCount()==1&&sameCodec(format,verify.getTrackFormat(0),p),"Output codec configuration or priming changed");
                MediaFormat actualFormat=verify.getTrackFormat(0);
                if(whole)require(format.containsKey("durationUs")&&actualFormat.containsKey("durationUs")&&format.getLong("durationUs")==actualFormat.getLong("durationUs"),"Whole audio playback extent changed");
                Evidence actual=transfer(verify,0,null,-1,0,Long.MAX_VALUE,true,null);
                require(expected.count==actual.count&&MessageDigest.isEqual(expected.hash.digest(),actual.hash.digest()),"Audio packet or relative timestamp readback mismatch");
            }finally{verify.release();}
            active();require(NexusOriginalStore.matches(source,item.length,item.sha256),"Source changed during extraction");
            NexusMediaOutputProof.Proof proof=NexusMediaOutputProof.capture(output,Thread.currentThread()::isInterrupted);
            NexusMediaOutputProof.bind(journal,proof);journal.put("state","VERIFIED").put("packets",expected.count)
                .put("firstOriginalPacketUs",expected.first).put("lastOriginalPacketUs",expected.last).put("verification","exact-audio-packets-config-clock/2");
            write(receipt,journal);prepared=true;active();return register(context,registry,item,identity,p,journal,receipt,track,whole);
        }catch(Exception e){
            try{registry.job(identity,prepared?"VERIFIED":"FAILED",prepared?journal.optLong("output_bytes",0):0,e.getClass().getSimpleName());
                journal.put("state",prepared?"VERIFIED":"FAILED").put("error",e.getClass().getSimpleName());write(receipt,journal);}catch(Exception retained){e.addSuppressed(retained);}throw e;
        }finally{if(output!=null&&!prepared)output.delete();}
    }
}

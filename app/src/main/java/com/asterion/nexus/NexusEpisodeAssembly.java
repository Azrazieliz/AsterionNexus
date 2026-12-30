package com.asterion.nexus;

import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaMetadataRetriever;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaCodec;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.LongConsumer;

/** Lossless, conservative native MP4 assembly. Never removes unreviewed content. */
public final class NexusEpisodeAssembly {
    private static final String[] KEYS={"mime","width","height","sample-rate","channel-count",
        "profile","level","rotation-degrees","color-standard","color-range","color-transfer",
        "pixel-aspect-ratio-width","pixel-aspect-ratio-height","aac-profile"};
    private NexusEpisodeAssembly(){}
    public interface ProgressListener {
        // For checking_bytes/staging_bytes the value is bytes; other
        // stages report sample time in microseconds (or zero when unknown).
        void report(String stage, int episode, int total, long value);
    }
    /** A decoded repeat check receives the already validated exact packet
     * witnesses. It may add cuts only while preserving those witnesses. */
    public interface DecodedRepeatCheck { boolean select(JSONArray exactProofs) throws Exception; }
    /** Input preflight incompatibility or a verified decoded cut requiring
     * re-encoding, not an integrity, storage or output validation error. */
    public static final class TranscodingRequiredException extends IOException {
        TranscodingRequiredException(String message,Throwable cause){super(message,cause);}
    }

    private static final class RemuxIncompatible extends IOException {
        RemuxIncompatible(String message){super(message);}
    }
    private static void requireRemux(boolean value,String reason)throws RemuxIncompatible{
        if(!value)throw new RemuxIncompatible(reason);
    }
    private static void preserveOrCancel(Exception uncertain)throws InterruptedIOException{
        if(uncertain instanceof InterruptedIOException){
            InterruptedIOException stopped=(InterruptedIOException)uncertain;
            if(Thread.currentThread().isInterrupted()||stopped.getMessage()!=null&&
                stopped.getMessage().toLowerCase(java.util.Locale.ROOT).contains("cancel"))throw stopped;
        }
        if(uncertain instanceof InterruptedException||Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Assembly interrupted");
    }
    private static void checkpoint()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Assembly interrupted");
    }
    private static void require(boolean value,String reason)throws IOException{
        if(!value)throw new IOException(reason);
    }
    private static ByteBuffer sampleBuffer(ByteBuffer previous,long size)throws IOException{
        require(size>0&&size<=Integer.MAX_VALUE,"Packet exceeds native sample address space");
        if(previous.capacity()>=size)return previous;
        Runtime vm=Runtime.getRuntime();long free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory());
        require(size<=free/4L,"Insufficient current workspace for one complete video packet");
        try{return ByteBuffer.allocateDirect(Math.toIntExact(size));}
        catch(OutOfMemoryError unavailable){throw new IOException("Native packet workspace is temporarily unavailable",unavailable);}
    }
    private static boolean reorderedCodec(MediaFormat f){
        // MediaMuxer's MP4 B-frame route is available from API 25; this
        // application starts at API 30. Submission remains in extractor
        // (decode) order with original presentation clocks, never sorted.
        String mime=f.getString(MediaFormat.KEY_MIME);
        return android.os.Build.VERSION.SDK_INT>=25&&("video/avc".equals(mime)||"video/hevc".equals(mime));
    }
    private static MediaExtractor open(File file)throws IOException{
        MediaExtractor extractor=new MediaExtractor();
        try{extractor.setDataSource(file.getAbsolutePath());return extractor;}
        catch(Exception e){extractor.release();throw new IOException("Cannot inspect media",e);}
    }
    private static int kind(MediaFormat format)throws IOException{
        String mime=format.getString(MediaFormat.KEY_MIME);
        // Android MP4 muxing supports HEVC as well as AVC; identical
        // codec configuration and full independent packet readback are
        // still mandatory. Mixed AVC/HEVC cannot use this route.
        if("video/avc".equals(mime)||"video/hevc".equals(mime))return 0;
        if("audio/mp4a-latm".equals(mime))return 1;
        throw new RemuxIncompatible("Unsupported exact-packet track "+mime+"; no source tracks will be discarded");
    }
    private static String signature(MediaFormat f){
        StringBuilder b=new StringBuilder();
        for(String key:KEYS)if(f.containsKey(key)){
            b.append(key).append('=');
            if("mime".equals(key))b.append(f.getString(key));else b.append(f.getInteger(key));
            b.append(';');
        }
        for(int i=0;i<8;i++){
            ByteBuffer data=f.getByteBuffer("csd-"+i);
            if(data!=null){
                ByteBuffer copy=data.duplicate();byte[] bytes=new byte[copy.remaining()];copy.get(bytes);
                b.append(i).append(':').append(android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)).append(';');
            }
        }
        return b.toString();
    }
    private record AdditionalAudio(int track,String language,MediaFormat format){}
    private static final class Layout {
        final MediaFormat[] formats=new MediaFormat[2];
        final int[] tracks=new int[]{-1,-1};
        final List<AdditionalAudio> additional=new ArrayList<>();
        final Set<Integer> exportedText=new TreeSet<>();
        int count;
        List<String> additionalLanguages(){ArrayList<String> values=new ArrayList<>();for(AdditionalAudio a:additional)values.add(a.language());return values;}
    }
    private static Layout layout(MediaExtractor extractor)throws IOException{return layout(extractor,Collections.emptySet());}
    private static Layout layout(MediaExtractor extractor,Set<Integer> exported)throws IOException{
        Layout l=new Layout();ArrayList<AdditionalAudio> audio=new ArrayList<>();
        for(int i=0;i<extractor.getTrackCount();i++){
            MediaFormat f=extractor.getTrackFormat(i);
            if(exported.contains(i)){
                requireRemux(NexusEpisodeSubtitleAssembly.plainTimedText(f.getString(MediaFormat.KEY_MIME)),
                    "Exported timed-text source identity changed");
                l.exportedText.add(i);continue;
            }
            int k=kind(f);
            if(k==0){
                requireRemux(l.tracks[0]<0,"Multiple video tracks require explicit remapping");
                l.tracks[0]=i;l.formats[0]=f;
            }else audio.add(new AdditionalAudio(i,NexusEpisodeLanguage.declared(f.getString(MediaFormat.KEY_LANGUAGE)),f));
            l.count++;
        }
        if(audio.size()>1){
            // Distinct declared languages make correspondence independent of
            // source track index. Never guess between two same-language dubs,
            // commentary, unidentified streams or a changing track roster.
            HashSet<String> unique=new HashSet<>();
            for(AdditionalAudio track:audio)requireRemux(track.language()!=null&&unique.add(track.language()),
                "Alternate audio tracks require distinct declared languages");
            audio.sort(Comparator.comparing(AdditionalAudio::language));
        }
        if(!audio.isEmpty()){
            l.tracks[1]=audio.get(0).track();l.formats[1]=audio.get(0).format();
            if(audio.size()>1)l.additional.addAll(audio.subList(1,audio.size()));
        }
        require(l.exportedText.equals(exported),"Exported timed-text source roster changed");
        require(l.tracks[0]>=0,"Video track missing");return l;
    }
    /** Analysis can inspect the selected main A/V pair even when the original
     * has other tracks or needs transcoding. It is not a remux admission. */
    private static Layout analysisLayout(MediaExtractor extractor,int video,int audio)throws IOException{
        Layout l=new Layout();
        require(video>=0&&video<extractor.getTrackCount()&&audio>=-1&&audio<extractor.getTrackCount()&&video!=audio,
            "Selected episode track unavailable");
        for(int k=0;k<2;k++){
            int track=k==0?video:audio;
            if(track<0)continue;
            MediaFormat f=extractor.getTrackFormat(track);
            String mime=f.getString(MediaFormat.KEY_MIME);
            require(mime!=null&&mime.startsWith(k==0?"video/":"audio/"),"Selected episode track differs");
            l.formats[k]=f;l.tracks[k]=track;l.count++;
        }
        return l;
    }
    private static void compatible(Layout expected,Layout actual)throws IOException{
        requireRemux(expected.count==actual.count&&expected.additional.size()==actual.additional.size(),"Track counts differ");
        for(int k=0;k<2;k++){
            requireRemux((expected.tracks[k]>=0)==(actual.tracks[k]>=0),"Track types differ");
            if(expected.tracks[k]>=0)requireRemux(signature(expected.formats[k]).equals(signature(actual.formats[k])),
                "Codec configuration differs; transcoding is required");
        }
        if(!expected.additional.isEmpty()){
            requireRemux(Objects.equals(NexusEpisodeLanguage.declared(expected.formats[1].getString(MediaFormat.KEY_LANGUAGE)),
                NexusEpisodeLanguage.declared(actual.formats[1].getString(MediaFormat.KEY_LANGUAGE))),"Main audio language differs");
            for(int i=0;i<expected.additional.size();i++){
                AdditionalAudio a=expected.additional.get(i),b=actual.additional.get(i);
                requireRemux(a.language().equals(b.language())&&signature(a.format()).equals(signature(b.format())),
                    "Alternate language track configuration differs");
            }
        }
    }
    /** Complete per-packet PTS/flags witness, disk-backed rather than a
     * heap table. The output readback independently compares each ordinal,
     * while Evidence verifies every original compressed payload byte. */
    private static final class PacketTiming implements Closeable {
        final File[] files=new File[2];
        final DataOutputStream[] writes=new DataOutputStream[2];
        final DataInputStream[] reads=new DataInputStream[2];
        final long[] counts={0L,0L},compared={0L,0L},maximum={0L,0L};
        PacketTiming(File directory,String projectId)throws IOException{
            try{for(int k=0;k<2;k++){
                files[k]=File.createTempFile(projectId+".episode-clock-", ".tmp",directory);
                writes[k]=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(files[k])));
            }}catch(IOException failure){try{close();}catch(IOException suppressed){failure.addSuppressed(suppressed);}throw failure;}
        }
        void record(int k,long pts,boolean sync)throws IOException{
            writes[k].writeLong(pts);writes[k].writeBoolean(sync);counts[k]++;
        }
        void rewind()throws IOException{
            for(int k=0;k<2;k++){
                writes[k].close();writes[k]=null;
                require(files[k].length()==Math.multiplyExact(counts[k],9L),"Incomplete source timing witness");
                reads[k]=new DataInputStream(new BufferedInputStream(new FileInputStream(files[k])));
            }
        }
        void compare(int k,long pts,boolean sync)throws IOException{
            require(compared[k]<counts[k],"Reopened output has an unexpected packet");
            long expected=reads[k].readLong();boolean flag=reads[k].readBoolean();
            long difference=Math.abs(Math.subtractExact(pts,expected));
            require(difference<=1000L&&(k!=0||flag==sync),"Reopened output interior packet timestamp or keyframe differs");
            compared[k]++;maximum[k]=Math.max(maximum[k],difference);
        }
        JSONObject complete()throws Exception{
            for(int k=0;k<2;k++)require(compared[k]==counts[k]&&reads[k].read()==-1,"Reopened output did not preserve all packet clocks");
            return new JSONObject().put("method","all-packet-pts-and-video-sync/1")
                .put("video_packets",counts[0]).put("audio_packets",counts[1])
                .put("video_max_pts_delta_us",maximum[0]).put("audio_max_pts_delta_us",maximum[1]);
        }
        @Override public void close()throws IOException{
            IOException error=null;
            for(int k=0;k<2;k++){
                try{if(writes[k]!=null)writes[k].close();}catch(IOException e){error=e;}
                try{if(reads[k]!=null)reads[k].close();}catch(IOException e){if(error==null)error=e;else error.addSuppressed(e);}
                if(files[k]!=null&&files[k].exists()&&!files[k].delete()){
                    IOException e=new IOException("Cannot release temporary packet timing witness");
                    if(error==null)error=e;else error.addSuppressed(e);
                }
            }
            if(error!=null)throw error;
        }
    }
    private static final class Evidence {
        final MessageDigest[] hashes;
        final long[] counts={0,0};
        final NexusEpisodePacketClock clock;
        final NexusEpisodePacketReserve reserve;
        PacketTiming timing;
        NexusEpisodeExtraAudio auxiliary;
        long[] auxiliaryCountOnly;
        boolean timingReadback;
        long payload,reorderedVideoPackets;
        private final byte[] sizeBytes=new byte[4];
        Evidence()throws Exception{this(null);}
        Evidence(Evidence expected)throws Exception{this(expected,null);}
        Evidence(Evidence expected,NexusEpisodePacketReserve reserve)throws Exception{
            this.reserve=reserve;
            clock=expected==null?new NexusEpisodePacketClock():new NexusEpisodePacketClock(expected.clock);
            hashes=new MessageDigest[]{MessageDigest.getInstance("SHA-256"),MessageDigest.getInstance("SHA-256")};
        }
        void add(int k,ByteBuffer sample,int size,long pts,boolean sync,boolean first)throws IOException{
            if(reserve!=null)reserve.packet(size,pts,counts[k]);
            payload=Math.addExact(payload,size);
            clock.observe(k,counts[k],pts,sync,first);
            if(timing!=null){if(timingReadback)timing.compare(k,pts,sync);else timing.record(k,pts,sync);}
            sizeBytes[0]=(byte)(size>>>24);sizeBytes[1]=(byte)(size>>>16);
            sizeBytes[2]=(byte)(size>>>8);sizeBytes[3]=(byte)size;
            hashes[k].update(sizeBytes);
            ByteBuffer copy=sample.duplicate();copy.position(0);copy.limit(size);
            hashes[k].update(copy);counts[k]++;
        }
        void verify(Evidence actual)throws IOException{
            actual.clock.requireComplete();
            for(int k=0;k<2;k++)require(counts[k]==actual.counts[k]&&
                MessageDigest.isEqual(hashes[k].digest(),actual.hashes[k].digest()),"Output sample readback differs from sources");
        }
    }
    private static long transfer(MediaExtractor extractor,Layout l,MediaMuxer muxer,int[] output,long offset,
                                 Evidence evidence)throws Exception{
        return transfer(extractor,l,muxer,output,offset,evidence,0,Long.MAX_VALUE);
    }
    private static long transfer(MediaExtractor extractor,Layout l,MediaMuxer muxer,int[] output,long offset,
                                 Evidence evidence,long keepFrom,long keepUntil)throws Exception{
        return transfer(extractor,l,muxer,output,offset,evidence,keepFrom,keepUntil,null,false);
    }
    private static long transfer(MediaExtractor extractor,Layout l,MediaMuxer muxer,int[] output,long offset,
                                 Evidence evidence,long keepFrom,long keepUntil,LongConsumer progress,
                                 boolean allowReorderedVideo)throws Exception{
        for(int k=0;k<2;k++)if(l.tracks[k]>=0)extractor.selectTrack(l.tracks[k]);
        int extras=l.additional.size();
        require(extras==0||evidence.auxiliary!=null||evidence.auxiliaryCountOnly!=null&&evidence.auxiliaryCountOnly.length==extras,"Missing auxiliary audio witness");
        Map<Integer,Integer> extraIndex=new HashMap<>();
        long[] extraFirst=new long[extras],extraLast=new long[extras],extraDelta=new long[extras];
        long[] extraKeptFirst=new long[extras],extraKeptLast=new long[extras],extraKeptDelta=new long[extras];
        Arrays.fill(extraFirst,-1L);Arrays.fill(extraLast,-1L);
        Arrays.fill(extraKeptFirst,-1L);Arrays.fill(extraKeptLast,-1L);
        for(int k=0;k<extras;k++){
            int track=l.additional.get(k).track();
            extraIndex.put(track,k);extractor.selectTrack(track);
        }
        require(extractor.getSampleTrackIndex()>=0,"Empty media");
        // MP4 edit lists may expose AAC priming with a negative presentation
        // timestamp. The sample index determines presence; normalize the timeline.
        long start=extractor.getSampleTime();
        long[] last={-1,-1},delta={0,0},first={-1,-1},keptFirst={-1,-1},keptLast={-1,-1},keptDelta={0,0};
        long[] high={-1,-1},previousHigh={-1,-1};
        boolean reordered=false;
        boolean full=keepFrom==0&&keepUntil==Long.MAX_VALUE;
        ByteBuffer data=ByteBuffer.allocateDirect(1024*1024);
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        long reportAt=0L;
        while(extractor.getSampleTrackIndex()>=0){
            checkpoint();
            int index=extractor.getSampleTrackIndex(),k=index==l.tracks[0]?0:1;
            long time=Math.subtractExact(extractor.getSampleTime(),start);
            if(progress!=null && time>=reportAt){
                progress.accept(time);
                reportAt=time+2_000_000L;
            }
            long size=extractor.getSampleSize();
            require(size>0&&size<=Integer.MAX_VALUE,"Packet exceeds native sample address space");
            int flags=extractor.getSampleFlags();
            require((flags&(MediaExtractor.SAMPLE_FLAG_ENCRYPTED|MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME))==0,
                "Encrypted or partial samples require a different assembly engine");
            requireRemux(time>=0,"Negative presentation outside the admitted source timeline");
            Integer auxiliaryIndex=extraIndex.get(index);
            if(auxiliaryIndex!=null){
                int a=auxiliaryIndex;
                requireRemux(time>extraLast[a],"Auxiliary audio requires monotonically presented samples");
                if(extraFirst[a]<0)extraFirst[a]=time;
                if(extraLast[a]>=0)extraDelta[a]=time-extraLast[a];
                extraLast[a]=time;
                if(time>=keepFrom&&time<keepUntil){
                    if(extraKeptFirst[a]<0)extraKeptFirst[a]=time;
                    if(extraKeptLast[a]>=0)extraKeptDelta[a]=time-extraKeptLast[a];
                    extraKeptLast[a]=time;
                    data=sampleBuffer(data,size);data.clear();int read=extractor.readSampleData(data,0);require(read==size,"Auxiliary audio sample truncated");
                    long pts=Math.addExact(offset,time-keepFrom);
                    boolean sync=(flags&MediaExtractor.SAMPLE_FLAG_SYNC)!=0;
                    evidence.payload=Math.addExact(evidence.payload,size);
                    if(evidence.auxiliary!=null){
                        if(evidence.reserve!=null)evidence.reserve.packet(size,pts,evidence.auxiliary.count(a));
                        evidence.auxiliary.sample(a,data,read,pts,sync);
                        if(muxer!=null){
                            info.set(0,read,pts,sync?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);
                            data.position(0);data.limit(read);muxer.writeSampleData(evidence.auxiliary.output[a],data,info);
                        }
                    }else evidence.auxiliaryCountOnly[a]++;
                }
                extractor.advance();continue;
            }
            if(time<=last[k]){
                requireRemux(k==0&&full&&allowReorderedVideo&&reorderedCodec(l.formats[0])&&time<last[k]&&time>=first[k],
                    "Unproved reordered timestamps or edit range require transcoding");
                reordered=true;evidence.reorderedVideoPackets=Math.addExact(evidence.reorderedVideoPackets,1L);
            }
            if(first[k]<0){
                first[k]=time;
                if(k==0)requireRemux((flags&MediaExtractor.SAMPLE_FLAG_SYNC)!=0,"Episode must start on a video keyframe");
            }
            if(last[k]>=0)delta[k]=time-last[k];
            if(time>high[k]){previousHigh[k]=high[k];high[k]=time;}
            else if(time<high[k]&&time>previousHigh[k])previousHigh[k]=time;
            last[k]=time;
            if(time>=keepFrom&&time<keepUntil){
                boolean firstKept=keptFirst[k]<0;
                if(firstKept){
                    keptFirst[k]=time;
                    if(k==0)require((flags&MediaExtractor.SAMPLE_FLAG_SYNC)!=0,"Cut is not a video random-access point");
                }
                if(keptLast[k]>=0)keptDelta[k]=time-keptLast[k];
                keptLast[k]=time;
                data=sampleBuffer(data,size);
                data.clear();int read=extractor.readSampleData(data,0);require(read==size,"Sample truncated");
                long pts=Math.addExact(offset,time-keepFrom);
                boolean sync=(flags&MediaExtractor.SAMPLE_FLAG_SYNC)!=0;
                evidence.add(k,data,read,pts,sync,firstKept);
                if(muxer!=null){
                    info.set(0,read,pts,sync?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);
                    data.position(0);data.limit(read);muxer.writeSampleData(output[k],data,info);
                }
            }
            extractor.advance();
        }
        evidence.clock.endSpan();
        long end=0;
        long[] trackEnd={0L,0L};
        for(int k=0;k<2;k++)if(l.tracks[k]>=0){
            require(first[k]>=0&&previousHigh[k]>=0,"Insufficient track samples");
            // The final packet in decode order is not necessarily the
            // latest displayed sample. Preserve the actual presentation
            // maximum and terminal cadence separately for B-frame video.
            long terminal=k==0&&reordered?high[k]-previousHigh[k]:delta[k];
            requireRemux(terminal>0,"Unproved terminal sample duration");
            trackEnd[k]=Math.addExact(high[k],terminal);
            boolean hasDuration=l.formats[k].containsKey(MediaFormat.KEY_DURATION);
            long declared=hasDuration?l.formats[k].getLong(MediaFormat.KEY_DURATION):trackEnd[k];
            // A full reordered route has no inferred trim/extension. A
            // declared positive duration must agree with the observed
            // terminal presentation; ambiguous edit lists stay held.
            requireRemux((k!=0||!reordered||hasDuration&&declared>0)&&
                Math.abs(Math.subtractExact(declared,trackEnd[k]))<=(k==0&&reordered?1000L:500000L),
                "Unusual edit list or terminal presentation requires transcoding");
            end=Math.max(end,Math.max(declared,trackEnd[k]));
        }
        if(l.tracks[1]>=0)requireRemux(Math.abs(Math.subtractExact(trackEnd[0],trackEnd[1]))<=500000L,
            "Track durations differ excessively");
        for(int a=0;a<extras;a++){
            requireRemux(extraFirst[a]>=0&&extraDelta[a]>0,"Incomplete auxiliary audio track");
            long terminal=Math.addExact(extraLast[a],extraDelta[a]);
            MediaFormat f=l.additional.get(a).format();
            long declared=f.containsKey(MediaFormat.KEY_DURATION)?f.getLong(MediaFormat.KEY_DURATION):terminal;
            requireRemux(Math.abs(declared-terminal)<=500000L&&Math.abs(terminal-trackEnd[0])<=500000L,
                "Alternative audio extends outside the independently verified episode clock");
            end=Math.max(end,Math.max(terminal,declared));
        }
        if(full)return end;
        long retainedEnd=0;
        for(int k=0;k<2;k++)if(l.tracks[k]>=0){
            require(keptFirst[k]>=0&&keptDelta[k]>0,"No usable samples after repeated edge cut");
            require(keptFirst[k]-keepFrom<=100000,"Repeated edge cut would desynchronize the tracks");
            long measured=keptLast[k]+keptDelta[k];
            retainedEnd=Math.max(retainedEnd,measured);
            if(keepUntil!=Long.MAX_VALUE)require(Math.abs(measured-keepUntil)<=100000,"Repeated edge boundary is not aligned");
        }
        if(l.tracks[1]>=0)require(Math.abs((keptLast[0]+keptDelta[0])-(keptLast[1]+keptDelta[1]))<=100000,
            "Repeated edge cut would change A/V synchronization");
        for(int a=0;a<extras;a++){
            require(extraKeptFirst[a]>=0&&extraKeptDelta[a]>0,"No usable auxiliary audio after cut");
            require(extraKeptFirst[a]-keepFrom<=100000L,"Auxiliary audio start would desynchronize");
            long measured=Math.addExact(extraKeptLast[a],extraKeptDelta[a]);
            require(Math.abs(measured-(keptLast[0]+keptDelta[0]))<=100000L&&
                (keepUntil==Long.MAX_VALUE||Math.abs(measured-keepUntil)<=100000L),"Auxiliary audio end would desynchronize");
            retainedEnd=Math.max(retainedEnd,measured);
        }
        return Math.max(retainedEnd,Math.min(end,keepUntil))-keepFrom;
    }

    /** Collect only sync points that could participate in an allowed edge
     * cut. Interior samples are still checked by the actual remux/readback. */
    private static boolean collectSyncWindow(File file,int track,long origin,long first,long until,
            boolean seek,TreeSet<Long> points)throws Exception{
        MediaExtractor video=open(file);
        try{
            video.selectTrack(track);
            if(seek)video.seekTo(Math.max(0L,Math.addExact(origin,first)),MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            long previous=Long.MIN_VALUE;
            while(video.getSampleTrackIndex()>=0){
                checkpoint();
                long time=video.getSampleTime()-origin;
                if(time<previous)return false;
                previous=time;
                if(time>until)break;
                if(time>=first&&(video.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC)!=0){
                    points.add(time);
                    if(points.size()>20000)return false;
                }
                video.advance();
            }
            return true;
        }finally{video.release();}
    }

    private static boolean hashEdgeWindow(File file,int track,int kind,long origin,long from,long until,
            boolean seek,List<Long> boundaries,MessageDigest[][] hash,long[][] count)throws Exception{
        MediaExtractor ex=open(file);
        try{
            ex.selectTrack(track);
            if(seek){
                ex.seekTo(Math.max(0L,Math.addExact(origin,from)),MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                // Seeking must reach a sample at or before the first hashed
                // boundary; otherwise omitted leading packets cannot be ruled out.
                if(ex.getSampleTrackIndex()<0||ex.getSampleTime()-origin>from)return false;
            }
            int n=boundaries.size()-1,i=0;
            long previous=Long.MIN_VALUE;
            ByteBuffer sample=ByteBuffer.allocateDirect(1024*1024),meta=ByteBuffer.allocate(16);
            while(ex.getSampleTrackIndex()>=0){
                checkpoint();
                long time=ex.getSampleTime()-origin;
                if(time<0||time<=previous)return false;
                previous=time;
                if(time>=until)break;
                if(time>=from){
                    while(i+1<n&&time>=boundaries.get(i+1))i++;
                    MessageDigest digest=hash[kind][i];
                    if(digest!=null&&time>=boundaries.get(i)&&time<boundaries.get(i+1)){
                        long size=ex.getSampleSize();
                        int flags=ex.getSampleFlags();
                        if(size<=0||size>Integer.MAX_VALUE||
                            (flags&(MediaExtractor.SAMPLE_FLAG_ENCRYPTED|MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME))!=0)return false;
                        sample=sampleBuffer(sample,size);
                        sample.clear();int read=ex.readSampleData(sample,0);
                        if(read!=size)return false;
                        meta.clear();meta.putLong(time-boundaries.get(i)).putInt(read).putInt(flags);
                        digest.update(meta.array());sample.position(0);sample.limit(read);digest.update(sample);
                        count[kind][i]++;
                    }
                }
                ex.advance();
            }
            return true;
        }finally{ex.release();}
    }

    private static NexusRepeatedEdges.Episode scanEdges(File file,Layout l)throws Exception{
        checkpoint();
        long duration=0;
        for(MediaFormat format:l.formats)if(format!=null&&format.containsKey(MediaFormat.KEY_DURATION))
            duration=Math.max(duration,format.getLong(MediaFormat.KEY_DURATION));
        for(AdditionalAudio track:l.additional)if(track.format().containsKey(MediaFormat.KEY_DURATION))
            duration=Math.max(duration,track.format().getLong(MediaFormat.KEY_DURATION));
        NexusRepeatedEdges.Episode uncertain=new NexusRepeatedEdges.Episode(Math.max(1,duration),Collections.emptyList());
        long edge=Math.min(NexusRepeatedEdges.MAX,duration/4);
        if(duration<=0||edge<NexusRepeatedEdges.MIN||l.tracks[1]<0)return uncertain;
        long origin;
        MediaExtractor both=open(file);
        try{
            for(int track:l.tracks)if(track>=0)both.selectTrack(track);
            for(AdditionalAudio track:l.additional)both.selectTrack(track.track());
            if(both.getSampleTrackIndex()<0)return uncertain;
            origin=both.getSampleTime();
        }finally{both.release();}
        long tail=duration-edge;
        TreeSet<Long> points=new TreeSet<>();
        if(!collectSyncWindow(file,l.tracks[0],origin,0,edge,false,points)||
           !collectSyncWindow(file,l.tracks[0],origin,tail,duration-1L,true,points))return uncertain;
        if(points.isEmpty())return uncertain;
        points.add(duration);
        ArrayList<Long> boundaries=new ArrayList<>(points);
        int n=boundaries.size()-1;
        int mappedTracks=2+l.additional.size();
        NexusEpisodeResources.rows(Math.multiplyExact(mappedTracks,n),128L,"Complete all-language repeat observations");
        MessageDigest[][] hash=new MessageDigest[mappedTracks][n];
        long[][] count=new long[mappedTracks][n];
        long prefixEnd=0,suffixStart=duration;
        for(int i=0;i<n;i++){
            boolean prefix=boundaries.get(i+1)<=edge,suffix=boundaries.get(i)>=tail;
            if(!prefix&&!suffix)continue; // one unproved interior gap
            if(prefix)prefixEnd=Math.max(prefixEnd,boundaries.get(i+1));
            if(suffix)suffixStart=Math.min(suffixStart,boundaries.get(i));
            for(int k=0;k<mappedTracks;k++)hash[k][i]=MessageDigest.getInstance("SHA-256");
        }
        for(int k=0;k<mappedTracks;k++){
            int track=k<2?l.tracks[k]:l.additional.get(k-2).track();
            if(prefixEnd>0&&!hashEdgeWindow(file,track,k,origin,0,prefixEnd,false,boundaries,hash,count))return uncertain;
            if(suffixStart<duration&&!hashEdgeWindow(file,track,k,origin,suffixStart,duration,true,boundaries,hash,count))return uncertain;
        }
        ArrayList<NexusRepeatedEdges.Span> spans=new ArrayList<>();
        for(int i=0;i<n;i++){
            checkpoint();
            String fingerprint=null;
            boolean complete=true;
            for(int k=0;k<mappedTracks;k++)if(hash[k][i]==null||count[k][i]<=0){complete=false;break;}
            if(complete){
                MessageDigest digest=MessageDigest.getInstance("SHA-256");
                // All real language tracks must carry the same relative
                // packet timestamps, flags, lengths and compressed payload.
                for(MediaFormat format:l.formats)digest.update(signature(format).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                for(AdditionalAudio extra:l.additional){
                    digest.update(extra.language().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    digest.update(signature(extra.format()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                for(int k=0;k<mappedTracks;k++)digest.update(hash[k][i].digest());
                fingerprint=android.util.Base64.encodeToString(digest.digest(),android.util.Base64.NO_WRAP);
            }
            spans.add(new NexusRepeatedEdges.Span(boundaries.get(i),boundaries.get(i+1),fingerprint));
        }
        return new NexusRepeatedEdges.Episode(duration,spans);
    }
    /** Conservative repeated-edge suggestions for the transcoding editor.
     * Unsupported tracks, uncertain fingerprints and questionable cuts retain the complete episode.
     */
    public static List<long[]> transcodePlan(Context context,List<String> ids,List<Long> durations)throws Exception{
        require(ids.size()==durations.size()&&ids.size()>=2&&new HashSet<>(ids).size()==ids.size(),"Invalid episode selection");
        NexusRegistry registry=new NexusRegistry(context);
        ArrayList<NexusRepeatedEdges.Episode> edges=new ArrayList<>();
        ArrayList<File> files=new ArrayList<>();
        for(int i=0;i<ids.size();i++){
            checkpoint();
            NexusRegistry.Item item=registry.find(ids.get(i));
            require(item!=null,"Episode unavailable");
            File file=NexusVideoInputs.file(context,item);files.add(file);
            NexusRepeatedEdges.Episode ep=new NexusRepeatedEdges.Episode(durations.get(i)*1000,Collections.emptyList());
            try{
                MediaExtractor ex=open(file);Layout l;
                try{l=layout(ex);}finally{ex.release();}
                ep=scanEdges(file,l);
            }catch(Exception uncertain){preserveOrCancel(uncertain);}
            edges.add(ep);
        }
        List<NexusRepeatedEdges.Cut> cuts=NexusRepeatedEdges.plan(edges);
        ArrayList<long[]> result=new ArrayList<>();
        for(int i=0;i<ids.size();i++){
            long duration=durations.get(i),start=0,end=duration;
            NexusRepeatedEdges.Cut cut=cuts.get(i);
            long until=cut.end==edges.get(i).duration?Long.MAX_VALUE:cut.end;
            if(cut.start!=0||until!=Long.MAX_VALUE){
                try{
                    MediaExtractor check=open(files.get(i));
                    try{transfer(check,layout(check),null,null,0,new Evidence(),cut.start,until);}
                    finally{check.release();}
                    long proposedStart=cut.start/1000;
                    long proposedEnd=until==Long.MAX_VALUE?duration:Math.min(duration,(until+999)/1000);
                    if(proposedStart>=0&&proposedStart<proposedEnd){start=proposedStart;end=proposedEnd;}
                }catch(Exception uncertain){preserveOrCancel(uncertain);}
            }
            result.add(new long[]{start,end});
        }
        return result;
    }
    /** Validate each retained range with the existing packet and A/V
     * boundary checks. Separate scans read only the retained packet bytes;
     * at most three ordered ranges per original are admitted. */
    private static long transferTimeline(File file,Layout expected,MediaMuxer muxer,int[] tracks,long offset,
            Evidence evidence,List<NexusRepeatedEdges.Cut> ranges,long duration,LongConsumer progress,JSONArray intervals,
            Set<Integer> exportedText)throws Exception{
        long result=offset;
        require(!ranges.isEmpty()&&ranges.size()<=3,"Invalid exact assembly timeline");
        long previous=-1;
        for(NexusRepeatedEdges.Cut range:ranges){
            checkpoint();
            require(range.start>=0&&range.start>=previous&&range.end>range.start&&range.end<=duration,"Invalid retained source interval");
            MediaExtractor ex=open(file);
            try{
                Layout l=layout(ex,exportedText);compatible(expected,l);
                long until=range.end==duration?Long.MAX_VALUE:range.end;
                long before=result;
                result=Math.addExact(result,transfer(ex,l,muxer,tracks,result,evidence,range.start,until,progress,
                    ranges.size()==1&&range.start==0&&until==Long.MAX_VALUE));
                if(intervals!=null)intervals.getJSONObject(ranges.indexOf(range))
                    .put("output_from_us",before).put("output_until_us",result);
            }finally{ex.release();}
            previous=range.end;
        }
        return result;
    }
    private static boolean unchanged(List<NexusRepeatedEdges.Cut> ranges,long duration){
        return ranges.size()==1&&ranges.get(0).start==0&&ranges.get(0).end==duration;
    }
    private static long estimatePackets(Layout layout,long duration)throws IOException{
        double fps=0;
        try{
            Number rate=layout.formats[0].getNumber(MediaFormat.KEY_FRAME_RATE);
            if(rate!=null)fps=rate.doubleValue();
        }catch(RuntimeException ignored){/* no reliable frame-rate hint */}
        MediaFormat audio=layout.formats[1];
        int samples=audio!=null&&audio.containsKey(MediaFormat.KEY_SAMPLE_RATE)?
            audio.getInteger(MediaFormat.KEY_SAMPLE_RATE):0;
        long packets=NexusEpisodePacketReserve.forecast(duration,fps,samples,audio!=null);
        for(AdditionalAudio extra:layout.additional){
            int rate=extra.format().containsKey(MediaFormat.KEY_SAMPLE_RATE)?extra.format().getInteger(MediaFormat.KEY_SAMPLE_RATE):48000;
            packets=Math.addExact(packets,(long)Math.ceil(duration*(double)rate/512_000_000.0)+4L);
        }
        return packets;
    }

    /** MP4 movie headers can wrap independently of the extractor's track
     * clocks. Check both, plus representative actual AVC decodes, before a
     * fresh verified receipt. This does not certify editorial quality. */
    private static void playbackCheck(File file,long durationUs,boolean reordered)throws IOException{
        NexusEpisodePacketReserve.clock(durationUs);
        MediaMetadataRetriever viewer=new MediaMetadataRetriever();
        try{
            checkpoint();
            viewer.setDataSource(file.getAbsolutePath());
            String header=viewer.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if(reordered)require(header!=null,"Reordered assembly has no independent movie playback clock");
            if(header!=null){
                long ms=Long.parseLong(header);
                require(ms>0&&ms<=Integer.MAX_VALUE&&Math.abs(ms-durationUs/1000L)<=(reordered?1L:1000L),
                    "The assembled movie header does not match the verified packet clock");
            }
            for(long time:new long[]{0L,durationUs/2L,Math.max(0L,durationUs-250000L)}){
                checkpoint();
                android.graphics.Bitmap frame=viewer.getScaledFrameAtTime(time,
                    MediaMetadataRetriever.OPTION_CLOSEST,320,180);
                require(frame!=null,"The assembled picture could not be decoded");
                frame.recycle();
            }
        }finally{viewer.release();}
    }
    /** Automatic transcode planning reuses the already admitted source files.
     * All proposed intervals must pass the selected main A/V boundary checks.
     * An unsupported boundary preserves the entire affected episode. No
     * perceptual/semantic classifier is claimed by this exact-packet path. */
    public static List<List<long[]>> transcodeTimelinesForSources(List<NexusVideoExport.Source> sources,
            List<Integer> mainAudio,ProgressListener progress)throws Exception{
        return exactPlanForSources(sources,mainAudio,progress).bounds;
    }
    static final class ExactPlan {
        final List<List<long[]>> bounds;
        final JSONArray proofs;
        ExactPlan(List<List<long[]>> bounds,JSONArray proofs){this.bounds=bounds;this.proofs=proofs;}
    }
    private record EdgeTrackProof(long packets,String sha256){}
    private static long sourceOrigin(File input,Layout l)throws Exception{
        MediaExtractor ex=open(input);
        try{
            for(int track:l.tracks)if(track>=0)ex.selectTrack(track);
            for(AdditionalAudio a:l.additional)ex.selectTrack(a.track());
            require(ex.getSampleTrackIndex()>=0,"Empty repeat source");return ex.getSampleTime();
        }finally{ex.release();}
    }
    private static EdgeTrackProof repeatTrack(File input,int track,long origin,NexusRepeatedEdges.Cut range)throws Exception{
        List<Long> bounds=List.of(range.start,range.end);
        MessageDigest[][] hash={{MessageDigest.getInstance("SHA-256")}};long[][] count={{0L}};
        require(hashEdgeWindow(input,track,0,origin,range.start,range.end,range.start>0L,bounds,hash,count)&&count[0][0]>0,
            "Incomplete auxiliary repeat witness");
        StringBuilder text=new StringBuilder();for(byte b:hash[0][0].digest())text.append(String.format(Locale.ROOT,"%02x",b&255));
        return new EdgeTrackProof(count[0][0],text.toString());
    }
    private static List<JSONArray> verifyAuxiliaryRepeats(NexusRepeatedEdges.Plan plan,List<File> inputs,List<Layout> layouts)throws Exception{
        List<JSONArray> receipts=new ArrayList<>();
        Map<Integer,Long> origins=new HashMap<>();
        for(NexusRepeatedEdges.Removal removal:plan.removals){
            checkpoint();
            Layout source=layouts.get(removal.source),witness=layouts.get(removal.witness);
            long fromOrigin=origins.containsKey(removal.source)?origins.get(removal.source):sourceOrigin(inputs.get(removal.source),source);
            long witnessOrigin=origins.containsKey(removal.witness)?origins.get(removal.witness):sourceOrigin(inputs.get(removal.witness),witness);
            origins.put(removal.source,fromOrigin);origins.put(removal.witness,witnessOrigin);
            JSONArray tracks=new JSONArray();
            for(int k=0;k<source.additional.size();k++){
                AdditionalAudio a=source.additional.get(k),b=witness.additional.get(k);
                require(a.language().equals(b.language())&&signature(a.format()).equals(signature(b.format())),"Auxiliary repeat track mapping changed");
                EdgeTrackProof removed=repeatTrack(inputs.get(removal.source),a.track(),fromOrigin,removal.removed);
                EdgeTrackProof retained=repeatTrack(inputs.get(removal.witness),b.track(),witnessOrigin,removal.retained);
                require(removed.equals(retained),"Auxiliary audio repeat differs from retained copy");
                tracks.put(new JSONObject().put("language",a.language()).put("source_track",a.track())
                    .put("retained_track",b.track()).put("packets",removed.packets()).put("packet_clock_sha256",removed.sha256()));
            }
            receipts.add(tracks);
        }
        return receipts;
    }
    private static JSONArray exactProofs(NexusRepeatedEdges.Plan plan,List<String> ids,List<Integer> mainAudio)throws Exception{
        JSONArray result=new JSONArray();
        for(NexusRepeatedEdges.Removal r:plan.removals)result.put(new JSONObject()
            .put("method","exact-av-repeat-v2").put("decision","VERIFIED_REPEAT")
            .put("source_sha",ids.get(r.source)).put("source_start_us",r.removed.start).put("source_end_us",r.removed.end)
            .put("retained_source_sha",ids.get(r.witness)).put("retained_start_us",r.retained.start).put("retained_end_us",r.retained.end)
            .put("source_audio_track",mainAudio.get(r.source)).put("retained_audio_track",mainAudio.get(r.witness)));
        return result;
    }
    static ExactPlan exactPlanForSources(List<NexusVideoExport.Source> sources,
            List<Integer> mainAudio,ProgressListener progress)throws Exception{
        require(sources.size()>=2&&sources.size()==mainAudio.size(),"Invalid episode selection");
        ArrayList<NexusRepeatedEdges.Episode> edges=new ArrayList<>();
        for(int i=0;i<sources.size();i++){
            checkpoint();
            NexusVideoExport.Source source=sources.get(i);
            long duration=Math.multiplyExact(source.getDuration(),1000L);
            NexusRepeatedEdges.Episode ep=new NexusRepeatedEdges.Episode(duration,Collections.emptyList());
            progress.report("edge_scan",i+1,sources.size(),0);
            try{
                MediaExtractor ex=open(source.getFile());
                Layout l;
                try{l=analysisLayout(ex,source.getVideoTrack(),mainAudio.get(i));}finally{ex.release();}
                ep=scanEdges(source.getFile(),l);
            }catch(Exception uncertain){preserveOrCancel(uncertain);}
            edges.add(ep);
        }
        NexusRepeatedEdges.Plan exact=NexusRepeatedEdges.planWithWitnesses(edges);
        List<List<NexusRepeatedEdges.Cut>> timelines=exact.kept;
        ArrayList<List<long[]>> result=new ArrayList<>();
        boolean verifiedPlan=true;
        for(int i=0;i<sources.size();i++){
            checkpoint();
            NexusVideoExport.Source source=sources.get(i);
            long duration=source.getDuration(),edgeDuration=edges.get(i).duration;
            List<long[]> selected=Collections.singletonList(new long[]{0,duration});
            List<NexusRepeatedEdges.Cut> ranges=timelines.get(i);
            if(!unchanged(ranges,edgeDuration)){
                progress.report("boundaries",i+1,sources.size(),0);
                try{
                    ArrayList<long[]> verified=new ArrayList<>();
                    long previous=-1,total=0;
                    for(NexusRepeatedEdges.Cut range:ranges){
                        long until=range.end==edgeDuration?Long.MAX_VALUE:range.end;
                        MediaExtractor ex=open(source.getFile());
                        try{transfer(ex,analysisLayout(ex,source.getVideoTrack(),mainAudio.get(i)),null,null,0,new Evidence(),range.start,until);}
                        finally{ex.release();}
                        // Round outwards: preserve any fractional-ms footage.
                        long start=range.start/1000;
                        long end=until==Long.MAX_VALUE?duration:Math.min(duration,Math.addExact(until,999L)/1000);
                        require(start>=0&&start>=previous&&start<end&&end<=duration,"Uncertain millisecond cut boundary");
                        verified.add(new long[]{start,end});previous=end;total+=end-start;
                    }
                    require(total>=duration/2,"Retained episode coverage is insufficient");
                    selected=verified;
                }catch(Exception uncertain){preserveOrCancel(uncertain);verifiedPlan=false;}
            }
            result.add(selected);
        }
        // A combined plan may not use exact proofs if any boundary failed.
        // Keep all original intervals rather than persist partial evidence.
        if(!verifiedPlan){
            result.clear();
            for(NexusVideoExport.Source source:sources)
                result.add(Collections.singletonList(new long[]{0,source.getDuration()}));
            return new ExactPlan(result,new JSONArray());
        }
        ArrayList<String> ids=new ArrayList<>();
        for(NexusVideoExport.Source source:sources)ids.add(source.getItem().sha256);
        return new ExactPlan(result,exactProofs(exact,ids,mainAudio));
    }
    /** Compatibility entry point for older one-range callers. Never hide
     * an internal gap in a single bounding interval as a successful cut. */
    public static List<long[]> transcodePlanForSources(List<NexusVideoExport.Source> sources,
            List<Integer> mainAudio,ProgressListener progress)throws Exception{
        List<List<long[]>> timelines=transcodeTimelinesForSources(sources,mainAudio,progress);
        ArrayList<long[]> result=new ArrayList<>();
        for(int i=0;i<sources.size();i++){
            List<long[]> ranges=timelines.get(i);
            result.add(ranges.size()==1?ranges.get(0):new long[]{0,sources.get(i).getDuration()});
        }
        return result;
    }

    private static void journal(File file,JSONObject project)throws Exception{
        AtomicFile atomic=new AtomicFile(file);FileOutputStream stream=atomic.startWrite();
        try{stream.write(project.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8));atomic.finishWrite(stream);}
        catch(Exception e){atomic.failWrite(stream);throw e;}
    }
    // Historic receipts without exact locations retain their original
    // identity. New explicitly selected sources cannot borrow those receipts.
    static String identity(String title,List<String> ids,JSONArray pins){
        String base="assembly-v2:"+title+":"+String.join(",",ids);
        if(pins==null||pins.length()==0)return base;
        return base+":locations:"+NexusOriginalStore.sourceKey(NexusCorpusProtocol.INSTANCE.canonical(pins));
    }
    private static JSONArray sourcePins(Context app,NexusRegistry registry,List<String> ids,Map<String,Long> locations)throws Exception{
        JSONArray pins=new JSONArray();if(locations.isEmpty())return pins;
        for(String sha:ids){
            checkpoint();
            NexusRegistry.Item item=NexusVideoInputs.selected(app,sha,locations.get(sha));
            NexusRegistry.RemoteLocation remote=registry.exactVerifiedCloudLocation(item);
            require(!"cloud-verified".equals(item.sourceKind)||remote!=null,
                "The selected episode location no longer has exact provider evidence");
            pins.put(NexusVideoExport.locationPin(item,remote));
        }
        return pins;
    }
    private static void recheckSources(Context app,NexusRegistry registry,List<String> ids,Map<String,Long> locations,JSONArray pins)throws Exception{
        JSONArray live=sourcePins(app,registry,ids,locations);
        require(NexusCorpusProtocol.INSTANCE.canonical(live).equals(NexusCorpusProtocol.INSTANCE.canonical(pins)),
            "An authorized episode location or its object revision changed");
    }
    private static void requireProject(JSONObject project,String id,String name,List<String> ids,boolean complete)throws Exception{
        require(id.equals(project.getString("project_id"))&&name.equals(project.getString("title"))&&
            "exact_repeated_edges_only".equals(project.getString("policy")),"Assembly receipt belongs to another request");
        JSONArray rows=project.getJSONArray("sources");
        require(rows.length()<=ids.size()&&(!complete||rows.length()==ids.size()),"Assembly source extent differs");
        for(int i=0;i<rows.length();i++)
            require(ids.get(i).equals(rows.getJSONObject(i).getString("sha256")),"Assembly source order differs");
    }
    private static NexusRegistry.Item registerPrepared(NexusRegistry registry,String identity,String name,
            List<String> ids,File output,File manifest,JSONObject project)throws Exception{
        NexusMediaOutputProof.Proof proof=NexusMediaOutputProof.read(project);
        require("exact-packet-equality/1".equals(project.getString("validation"))&&project.getLong("duration_us")>0,
            "No completed exact-packet validation receipt");
        NexusRegistry.Item retained=registry.findSourceIdentity("nexus-assembly","device",identity);
        if(output.isFile())NexusMediaOutputProof.requireExact(output,proof,()->Thread.currentThread().isInterrupted());
        else require(registry.hasMovedVideo(proof)||(retained!=null&&retained.sha256.equals(proof.sha256())&&
            retained.length==proof.bytes()&&registry.retainedOutput(retained)),"Restore the verified assembly before registering it");
        checkpoint();
        registry.job(identity,"VERIFIED",proof.bytes(),null);
        NexusRegistry.Item item=registry.findSourceIdentity("nexus-assembly","device",identity);
        if(item==null||!item.sha256.equals(proof.sha256())||item.length!=proof.bytes()||!registry.retainedOutput(item)){
            require(NexusPhoneBudget.INSTANCE.spendable(output.getParentFile())>=1048576L,
                "Verified output retained. Free space above the reserve for Library registration");
            item=registry.adoptVideo(identity,false,name.replaceFirst("(?i)\\.mp4$","")+".mp4",proof,
                ()->Thread.currentThread().isInterrupted());
        }
        require(item.sha256.equals(proof.sha256())&&item.length==proof.bytes()&&registry.retainedOutput(item),
            "Registered assembly does not match verified output");
        for(String sha:ids)registry.linkDerivative(item.sha256,sha,"assembled_from","exact-packet-assembly");
        project.put("state","INDEXED");journal(manifest,project);
        registry.job(identity,"INDEXED",item.length,null);
        return item;
    }
    public static synchronized NexusRegistry.Item assemble(Context context,String title,List<String> ids)throws Exception{
        return assemble(context,title,ids,(stage,episode,total,time)->{});
    }
    public static synchronized NexusRegistry.Item assemble(Context context,String title,List<String> ids,
            ProgressListener progress)throws Exception{
        return assemble(context,title,ids,progress,null);
    }
    public static synchronized NexusRegistry.Item assemble(Context context,String title,List<String> ids,
            ProgressListener progress,DecodedRepeatCheck decoded)throws Exception{
        return assemble(context,title,ids,progress,Collections.emptyMap(),decoded);
    }
    public static synchronized NexusRegistry.Item assemble(Context context,String title,List<String> ids,
            ProgressListener progress,Map<String,Long> locations,DecodedRepeatCheck decoded)throws Exception{
        return assemble(context,title,ids,progress,locations,Collections.emptyMap(),decoded);
    }
    public static synchronized NexusRegistry.Item assemble(Context context,String title,List<String> ids,
            ProgressListener progress,Map<String,Long> locations,Map<String,? extends Set<Integer>> exportedText,DecodedRepeatCheck decoded)throws Exception{
        require(ids.containsAll(exportedText.keySet()),"Timed-text admission outside selected episodes");
        require(locations.isEmpty()||locations.keySet().equals(new HashSet<>(ids))&&
            locations.values().stream().allMatch(value->value!=null&&value>0),"Incomplete selected episode locations");
        String name=title.trim();
        require(!name.isEmpty()&&name.length()<=150&&!name.contains("/")&&!name.contains("\\")&&!name.matches(".*[\\p{Cntrl}].*"),"Invalid series title");
        require(ids.size()>=2&&new HashSet<>(ids).size()==ids.size(),"Select at least two distinct episodes in order");
        NexusEpisodeResources.rows(ids.size(),4096L,"Complete assembly source/receipt roster");
        checkpoint();
        progress.report("preparing",0,ids.size(),0);
        Context app=context.getApplicationContext();NexusRegistry registry=new NexusRegistry(app);
        File projects=new File(app.getFilesDir(),"nexus-assemblies").getCanonicalFile();
        require(projects.isDirectory()||projects.mkdirs(),"Assembly storage unavailable");
        final JSONArray pins=sourcePins(app,registry,ids,locations);
        String identity=identity(name,ids,pins);
        String projectId=NexusOriginalStore.sourceKey(identity);
        // The serialized assembly owns only its derived timing witnesses.
        // Recover abandoned temporary files from an interrupted same project.
        File[] abandoned=projects.listFiles((dir,file)->file.startsWith(projectId+".episode-clock-")&&file.endsWith(".tmp"));
        if(abandoned!=null)for(File stale:abandoned)require(stale.delete(),"Previous temporary timing witness could not be cleared");
        File manifest=new File(projects,projectId+".json");
        File preparedFile=new File(projects,projectId+".complete.mp4");
        JSONObject previous=null;
        try(FileInputStream retained=new AtomicFile(manifest).openRead()){
            previous=new JSONObject(new String(NexusEpisodeResources.readReceipt(retained,"Assembly journal"),java.nio.charset.StandardCharsets.UTF_8));
        }catch(FileNotFoundException missing){/* new assembly */}
        if(previous!=null){
            String state=previous.optString("state");
            requireProject(previous,projectId,name,ids,"INDEXED".equals(state)||"VERIFIED".equals(state));
            if(!locations.isEmpty())require(NexusCorpusProtocol.INSTANCE.canonical(previous.getJSONArray("source_locations"))
                .equals(NexusCorpusProtocol.INSTANCE.canonical(pins)),"The retained assembly belongs to other source locations");
            if("INDEXED".equals(state)||"VERIFIED".equals(state))recheckSources(app,registry,ids,locations,pins);
            if("INDEXED".equals(state)){
                NexusRegistry.Item existing=registry.findSourceIdentity("nexus-assembly","device",identity);
                if(existing!=null&&existing.sha256.equals(previous.optString("output_sha256"))&&
                    (!previous.has("output_bytes")||existing.length==previous.getLong("output_bytes"))){
                    try{NexusCloudRetention.requireProcessingSource(app,existing);return existing;}
                    catch(Exception unavailable){preserveOrCancel(unavailable);}
                }
            }
            if(("VERIFIED".equals(state)||"INDEXED".equals(state))&&
                "complete-sha256/1".equals(previous.optString("output_proof"))&&
                (preparedFile.isFile()||registry.hasMovedVideo(NexusMediaOutputProof.read(previous)))){
                progress.report("saving",ids.size(),ids.size(),0);
                NexusRegistry.Item restored=registerPrepared(registry,identity,name,ids,preparedFile,manifest,previous);
                preparedFile.delete();return restored;
            }
        }
        if(preparedFile.exists())require(preparedFile.delete(),"Incomplete assembly staging could not be cleared");
        JSONArray sources=new JSONArray();ArrayList<File> inputs=new ArrayList<>();
        long bytes=0;
        JSONObject project=new JSONObject().put("project_id",projectId).put("title",name)
            .put("policy","exact_repeated_edges_only").put("state","QUEUED").put("sources",sources);
        if(!locations.isEmpty())project.put("source_locations",pins);
        journal(manifest,project);registry.job(identity,"QUEUED",0,null);
        File output=null;MediaMuxer muxer=null;PacketTiming timing=null;NexusEpisodeExtraAudio auxiliary=null;boolean started=false,prepared=false;
        NexusVideoInputs.begin(app);
        try{
            Layout expected=null;
            ArrayList<Layout> sourceLayouts=new ArrayList<>();
            Set<String> declaredAudio=new HashSet<>();
            ArrayList<NexusRepeatedEdges.Episode> episodeEdges=new ArrayList<>();
            for(int index=0;index<ids.size();index++){
                checkpoint();
                progress.report("checking",index+1,ids.size(),0);
                String sha=ids.get(index);
                NexusRegistry.Item item=NexusVideoInputs.selected(app,sha,locations.getOrDefault(sha,0L));
                final int episode=index+1;
                // file() already verifies complete SHA-256 on disk; a second
                // consecutive read of the same source adds latency, not proof.
                File original=NexusVideoInputs.file(app,item,(stage,read)->progress.report(stage,episode,ids.size(),read));
                bytes=Math.addExact(bytes,item.length);inputs.add(original);
                MediaExtractor extractor=open(original);
                Layout sourceLayout;
                try{
                    Set<Integer> textTracks=exportedText.containsKey(sha)?exportedText.get(sha):Collections.emptySet();
                    sourceLayout=layout(extractor,textTracks);
                    if(expected==null)expected=sourceLayout;
                    else compatible(expected,sourceLayout);
                }catch(RemuxIncompatible mismatch){
                    throw new TranscodingRequiredException(mismatch.getMessage(),mismatch);
                }finally{extractor.release();}
                sourceLayouts.add(sourceLayout);
                String language=sourceLayout.tracks[1]<0?null:NexusEpisodeLanguage.declared(
                    sourceLayout.formats[1].getString(MediaFormat.KEY_LANGUAGE));
                if(language!=null)declaredAudio.add(language);
                if(declaredAudio.size()>1)throw new TranscodingRequiredException(
                    "Main audio declarations differ; review track selection",null);
                checkpoint();
                JSONObject sourceRow=new JSONObject().put("sha256",sha).put("name",item.displayName).put("bytes",item.length)
                    .put("audio_track",sourceLayout.tracks[1]).put("audio_language",language==null?"und":language);
                if(!sourceLayout.additional.isEmpty()){
                    JSONArray alternate=new JSONArray();
                    for(AdditionalAudio audio:sourceLayout.additional)alternate.put(new JSONObject().put("track",audio.track()).put("language",audio.language()));
                    sourceRow.put("additional_audio",alternate);
                }
                if(!sourceLayout.exportedText.isEmpty())sourceRow.put("exported_text_tracks",new JSONArray(sourceLayout.exportedText));
                sources.put(sourceRow);
            }
            // Only scan repeated edges after every selected input has passed
            // the format check. A mismatched final clip no longer wastes the
            // preceding episodes' boundary scans.
            for(int i=0;i<inputs.size();i++){
                checkpoint();
                progress.report("edge_scan",i+1,ids.size(),0);
                try{
                    NexusRepeatedEdges.Episode observed=scanEdges(inputs.get(i),sourceLayouts.get(i));
                    NexusEpisodeResources.rows(observed.spans.size(),256L,"Optional repeated-edge observations");
                    episodeEdges.add(observed);
                }
                catch(Exception uncertain){
                    preserveOrCancel(uncertain);
                    episodeEdges.add(new NexusRepeatedEdges.Episode(1,Collections.emptyList()));
                }
            }
            NexusRepeatedEdges.Plan exact=NexusRepeatedEdges.planWithWitnesses(episodeEdges);
            List<List<NexusRepeatedEdges.Cut>> timelines=exact.kept;
            // Reject the entire automatic cut plan if any boundary does not
            // preserve source A/V synchronization. Full assembly remains available.
            boolean cutsVerified=true;
            long[] keptBytes=new long[ids.size()],keptPackets=new long[ids.size()],keptDuration=new long[ids.size()];
            for(int i=0;i<inputs.size();i++){
                checkpoint();
                long duration=episodeEdges.get(i).duration;
                List<NexusRepeatedEdges.Cut> ranges=timelines.get(i);
                if(unchanged(ranges,duration))continue;
                progress.report("boundaries",i+1,ids.size(),0);
                try{
                    // This pass already walks each retained interval. Count
                    // its samples rather than budgeting removed material.
                    Evidence kept=new Evidence();
                    if(!expected.additional.isEmpty())kept.auxiliaryCountOnly=new long[expected.additional.size()];
                    keptDuration[i]=transferTimeline(inputs.get(i),expected,null,null,0,kept,ranges,duration,null,null,sourceLayouts.get(i).exportedText);
                    keptBytes[i]=kept.payload;
                    keptPackets[i]=Math.addExact(kept.counts[0],kept.counts[1]);
                    if(kept.auxiliaryCountOnly!=null)for(long count:kept.auxiliaryCountOnly)keptPackets[i]=Math.addExact(keptPackets[i],count);
                }
                catch(Exception uncertain){preserveOrCancel(uncertain);cutsVerified=false;break;}
            }
            List<JSONArray> auxiliaryRepeats=Collections.emptyList();
            if(cutsVerified&&!expected.additional.isEmpty()){
                try{auxiliaryRepeats=verifyAuxiliaryRepeats(exact,inputs,sourceLayouts);}
                catch(Exception uncertain){preserveOrCancel(uncertain);cutsVerified=false;}
            }
            if(!cutsVerified){
                timelines=new ArrayList<>();
                for(NexusRepeatedEdges.Episode ep:episodeEdges)
                    timelines.add(Collections.singletonList(new NexusRepeatedEdges.Cut(0,ep.duration)));
                project.put("cut_plan_status","unproven_boundaries_preserved");
            }else project.put("cut_plan_status","validated_sample_boundaries");
            ArrayList<Integer> mainAudio=new ArrayList<>();
            for(Layout sourceLayout:sourceLayouts)mainAudio.add(sourceLayout.tracks[1]);
            JSONArray proofs=cutsVerified?exactProofs(exact,ids,mainAudio):new JSONArray();
            if(!expected.additional.isEmpty()&&cutsVerified){
                require(auxiliaryRepeats.size()==proofs.length(),"Incomplete alternate audio repeat proof");
                for(int i=0;i<proofs.length();i++)proofs.getJSONObject(i).put("additional_audio_witness",auxiliaryRepeats.get(i));
            }
            if(expected.additional.isEmpty()&&exportedText.isEmpty()&&decoded!=null&&decoded.select(proofs))
                throw new TranscodingRequiredException("Verified decoded A/V repeats require the retained transcode plan",null);
            project.put("exact_repeat_proofs",proofs);
            project.put("timeline_policy","exact-av-multiple-retained-intervals/1");
            // Persist every actual keep interval before opening the muxer.
            for(int i=0;i<ids.size();i++){
                List<NexusRepeatedEdges.Cut> ranges=timelines.get(i);
                long duration=episodeEdges.get(i).duration;
                JSONArray intervals=new JSONArray();
                for(NexusRepeatedEdges.Cut range:ranges)intervals.put(new JSONObject()
                    .put("from_us",range.start).put("until_us",range.end==duration?JSONObject.NULL:range.end));
                sources.getJSONObject(i).put("source_keep_ranges_us",intervals).put("source_duration_us",duration)
                    .put("cut_evidence",unchanged(ranges,duration)?"no_proven_repeated_edge":"exact_audio_video_packet_match_with_retained_witness");
            }
            journal(manifest,project);
            long planned=0L,packets=0L;
            for(int i=0;i<ids.size();i++){
                long duration=episodeEdges.get(i).duration;
                if(cutsVerified&&keptPackets[i]>0L){
                    bytes=Math.addExact(Math.subtractExact(bytes,sources.getJSONObject(i).getLong("bytes")),keptBytes[i]);
                    packets=Math.addExact(packets,keptPackets[i]);
                    planned=Math.addExact(planned,keptDuration[i]);
                }else{
                    packets=Math.addExact(packets,estimatePackets(sourceLayouts.get(i),duration));
                    planned=Math.addExact(planned,duration);
                }
                NexusEpisodePacketReserve.clock(planned);
            }
            long receipt=Math.max(1L<<20,4L*project.toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8).length+
                2048L*ids.size());
            NexusEpisodePacketReserve budget=new NexusEpisodePacketReserve(
                ()->NexusPhoneBudget.INSTANCE.spendable(projects),preparedFile::length,
                android.os.SystemClock::elapsedRealtime,receipt);
            budget.preflight(bytes,packets);
            recheckSources(app,registry,ids,locations,pins);
            output=preparedFile;
            muxer=new MediaMuxer(output.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int[] tracks={-1,-1};
            for(int k=0;k<2;k++)if(expected.tracks[k]>=0)tracks[k]=muxer.addTrack(expected.formats[k]);
            if(!expected.additional.isEmpty()){
                int[] outputs=new int[expected.additional.size()];
                for(int k=0;k<outputs.length;k++)outputs[k]=muxer.addTrack(expected.additional.get(k).format());
                auxiliary=new NexusEpisodeExtraAudio(projects,projectId,expected.additionalLanguages(),outputs);
            }
            if(expected.formats[0].containsKey(MediaFormat.KEY_ROTATION))
                muxer.setOrientationHint(expected.formats[0].getInteger(MediaFormat.KEY_ROTATION));
            muxer.start();started=true;
            timing=new PacketTiming(projects,projectId);
            Evidence evidence=new Evidence(null,budget);evidence.timing=timing;evidence.auxiliary=auxiliary;long offset=0;
            registry.job(identity,"RECEIVING",0,null);
            project.put("state","ASSEMBLING");journal(manifest,project);
            for(int i=0;i<inputs.size();i++){
                checkpoint();
                final int episode=i+1;
                progress.report("assembling",episode,ids.size(),0);
                try{
                    sources.getJSONObject(i).put("start_us",offset);
                    List<NexusRepeatedEdges.Cut> ranges=timelines.get(i);
                    long duration=episodeEdges.get(i).duration;
                    if(ranges.size()==1){
                        NexusRepeatedEdges.Cut range=ranges.get(0);
                        sources.getJSONObject(i).put("source_keep_from_us",range.start)
                            .put("source_keep_until_us",range.end==duration?JSONObject.NULL:range.end);
                    }
                    long before=offset,reorderBefore=evidence.reorderedVideoPackets;
                    long videoBefore=evidence.counts[0],audioBefore=evidence.counts[1];
                    long[] additionalBefore=auxiliary==null?new long[0]:new long[expected.additional.size()];
                    for(int k=0;k<additionalBefore.length;k++)additionalBefore[k]=auxiliary.count(k);
                    offset=transferTimeline(inputs.get(i),expected,muxer,tracks,offset,evidence,ranges,duration,
                        time->progress.report("assembling",episode,ids.size(),time),
                        sources.getJSONObject(i).getJSONArray("source_keep_ranges_us"),sourceLayouts.get(i).exportedText);
                    JSONObject row=sources.getJSONObject(i);
                    row.put("end_us",offset).put("video_packet_count",evidence.counts[0]-videoBefore)
                        .put("audio_packet_count",evidence.counts[1]-audioBefore)
                        .put("reordered_video_packets",evidence.reorderedVideoPackets-reorderBefore);
                    if(unchanged(ranges,duration))row.put("full_source_span_us",Math.subtractExact(offset,before));
                    if(auxiliary!=null){
                        JSONArray extraRows=row.getJSONArray("additional_audio");
                        for(int k=0;k<additionalBefore.length;k++)extraRows.getJSONObject(k).put("packets",auxiliary.count(k)-additionalBefore[k]);
                        if(unchanged(ranges,duration))row.put("source_duration_us",Math.subtractExact(offset,before));
                    }

                }catch(RemuxIncompatible mismatch){
                    // The partially muxed output is discarded in finally.
                    // Only input packet/layout incompatibility is eligible
                    // for the existing verified transcode route.
                    throw new TranscodingRequiredException(mismatch.getMessage(),mismatch);
                }
            }
            checkpoint();
            budget.finish(offset);
            muxer.stop();started=false;muxer.release();muxer=null;
            registry.job(identity,"BYTES_COMPLETE",output.length(),null);
            progress.report("verifying",ids.size(),ids.size(),0);
            timing.rewind();
            if(auxiliary!=null)auxiliary.rewind();
            MediaExtractor check=open(output);
            try{
                Layout l=layout(check);compatible(expected,l);
                Evidence actual=new Evidence(evidence);actual.timing=timing;actual.timingReadback=true;actual.auxiliary=auxiliary;
                long duration=transfer(check,l,null,null,0,actual,0,Long.MAX_VALUE,
                    time->progress.report("verifying",ids.size(),ids.size(),time),evidence.reorderedVideoPackets>0L);
                evidence.verify(actual);
                require(evidence.reorderedVideoPackets==actual.reorderedVideoPackets&&
                    Math.abs(Math.subtractExact(duration,offset))<=(evidence.reorderedVideoPackets>0?1000L:1000000L),
                    "Output duration or reordered presentation verification failed");
            }finally{check.release();}
            project.put("packet_clock_validation",timing.complete())
                .put("reordered_video_packets",evidence.reorderedVideoPackets);
            timing.close();timing=null;
            if(auxiliary!=null){
                project.put("additional_audio_validation",auxiliary.complete());
                auxiliary.close();auxiliary=null;
            }
            playbackCheck(output,offset,evidence.reorderedVideoPackets>0L);
            if(evidence.reorderedVideoPackets>0){
                for(int i=0;i<sources.length();i++){
                    JSONObject source=sources.getJSONObject(i);
                    if(source.has("full_source_span_us"))source.put("source_duration_us",source.getLong("full_source_span_us"));
                }
                // Exact payload/PTS ordinal readback proves the usable
                // result. Source retirement additionally needs the actual
                // unedited raw-container decode/composition clock, rather
                // than assuming presentation timestamps establish DTS.
                JSONObject rawClock=null;
                try{rawClock=NexusEpisodeBmffClock.verify(inputs,sources,output,offset);}
                catch(Exception unavailable){preserveOrCancel(unavailable);}
                if(rawClock!=null)project.put("reordered_decode_clock",rawClock);
                project.put("reordered_decode_clock_status",rawClock==null?"unqualified":"exact-complete-unedited");
                project.put("reordered_full_packet_readback","extractor-ordinal-payload-pts-sync/1");
            }
            // The input bytes were independently admitted and are checked
            // again after the packet transfer before recording a recoverable
            // complete output. Recovery does not repeat the expensive remux.
            for(int i=0;i<inputs.size();i++){
                checkpoint();
                require(NexusOriginalStore.matches(inputs.get(i),sources.getJSONObject(i).getLong("bytes"),ids.get(i)),
                    "Assembly source changed during packet transfer");
            }
            NexusMediaOutputProof.Proof proof=NexusMediaOutputProof.capture(output,()->Thread.currentThread().isInterrupted());
            NexusMediaOutputProof.bind(project,proof);
            project.put("state","VERIFIED").put("duration_us",offset).put("validation","exact-packet-equality/1")
                .put("join_validation","exact-av-boundary-pts/1");
            journal(manifest,project);prepared=true;
            checkpoint();
            progress.report("saving",ids.size(),ids.size(),0);
            recheckSources(app,registry,ids,locations,pins);
            checkpoint();
            NexusRegistry.Item result=registerPrepared(registry,identity,name,ids,output,manifest,project);
            prepared=false;return result;
        }catch(Exception e){
            boolean cancelled=Thread.currentThread().isInterrupted()||e instanceof InterruptedIOException||e instanceof InterruptedException;
            project.put("state",prepared?"VERIFIED":cancelled?"INTERRUPTED":e instanceof TranscodingRequiredException?"TRANSCODE_REQUIRED":"FAILED")
                .put("error",e.getMessage()==null?e.getClass().getSimpleName():e.getMessage());
            try{journal(manifest,project);registry.job(identity,prepared?"VERIFIED":"FAILED",prepared?project.optLong("output_bytes",0L):0,
                cancelled?"AssemblyInterrupted":e.getClass().getSimpleName());}
            catch(Exception journalFailure){e.addSuppressed(journalFailure);}
            throw e;
        }finally{
            if(muxer!=null){if(started)try{muxer.stop();}catch(Exception ignored){}try{muxer.release();}catch(Exception ignored){}}
            if(timing!=null)try{timing.close();}catch(IOException ignored){}
            if(auxiliary!=null)try{auxiliary.close();}catch(IOException ignored){}
            if(output!=null&&!prepared)output.delete();
            NexusVideoInputs.end(app);
        }
    }
}

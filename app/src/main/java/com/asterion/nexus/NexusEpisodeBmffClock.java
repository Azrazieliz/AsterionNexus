package com.asterion.nexus;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;

/** Independent raw ISO-BMFF sample-clock comparison for a narrow, complete
 * uncut remux. MediaExtractor exposes presentation times, not decode-time
 * durations. For reordered video retirement we must also establish every
 * sample's actual stts and signed/unsigned ctts entry in decode order.
 * Unsupported containers/edit lists are not a clock certificate. */
final class NexusEpisodeBmffClock {
    static final String METHOD="complete-unedited-bmff-decode-composition-clock/1";
    private NexusEpisodeBmffClock(){}
    private record Box(String type,long data,long end){long size(){return end-data;}}
    private record Sample(long delta,long composition){}
    private static void active()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Raw episode clock comparison cancelled");
    }
    private static void require(boolean ok,String reason)throws IOException{
        if(!ok)throw new IOException(reason);
    }
    private static long uint(RandomAccessFile f)throws IOException{return Integer.toUnsignedLong(f.readInt());}
    private static Box box(RandomAccessFile f,long at,long end)throws IOException{
        active();require(at>=0&&end-at>=8&&end<=f.length(),"Incomplete movie box");
        f.seek(at);long length=uint(f);byte[] kind=new byte[4];f.readFully(kind);int header=8;
        if(length==1){require(end-at>=16,"Incomplete large movie box");length=f.readLong();header=16;}
        else if(length==0)length=end-at;
        require(length>=header&&length<=end-at,"Invalid movie box extent");
        return new Box(new String(kind,java.nio.charset.StandardCharsets.ISO_8859_1),at+header,at+length);
    }
    private interface Visitor{void visit(Box b)throws Exception;}
    private static void children(RandomAccessFile f,long start,long end,Visitor consumer)throws Exception{
        for(long at=start;at<end;){Box next=box(f,at,end);consumer.visit(next);at=next.end;}
    }
    /** Read only required box identities. No untrusted box roster is
     * materialized; repeated structural definitions fail closed. */
    private static Map<String,Box> selected(RandomAccessFile f,long from,long until,Set<String> names,Set<String> forbidden)throws Exception{
        Map<String,Box> result=new HashMap<>();
        children(f,from,until,b->{
            require(!forbidden.contains(b.type),"Unresolved edited or fragmented movie clock");
            if(names.contains(b.type))require(result.put(b.type,b)==null,"Repeated movie clock box");
        });return result;
    }
    private static Box must(Map<String,Box> fields,String name)throws IOException{
        Box result=fields.get(name);require(result!=null,"Required raw movie clock is absent");return result;
    }
    private static long gcd(long a,long b){a=Math.abs(a);while(b!=0){long r=a%b;a=b;b=r;}return a;}
    private static boolean equal(long a,long as,long b,long bs){
        long x=gcd(a,as),y=gcd(b,bs);
        return a/x==b/y&&as/x==bs/y;
    }
    private static void number(MessageDigest d,long v,byte[] scratch){
        for(int i=7;i>=0;i--){scratch[i]=(byte)v;v>>>=8;}d.update(scratch);
    }
    private static void ratio(MessageDigest d,long value,long scale,byte[] scratch){
        long factor=gcd(value,scale);number(d,value/factor,scratch);number(d,scale/factor,scratch);
    }
    /** Compact run-length tables are walked in native sample decode order;
     * memory is constant even when a movie has millions of samples. */
    private static final class Runs {
        final RandomAccessFile file;final Box box;final boolean composition,signed;
        long entries,consumedEntries,remaining,amount;
        Runs(RandomAccessFile file,Box box,boolean composition)throws IOException{
            this.file=file;this.box=box;this.composition=composition;
            if(box==null){require(composition,"Missing decode-time table");signed=false;return;}
            require(box.size()>=8,"Truncated sample-clock table");
            file.seek(box.data);int full=file.readInt();int version=full>>>24;
            require((full&0x00ffffff)==0&&(!composition?version==0:version==0||version==1),"Unknown sample-clock table version");
            signed=composition&&version==1;entries=uint(file);
            require(entries>0&&box.size()==Math.addExact(8L,Math.multiplyExact(entries,8L)),"Sample-clock table extent differs");
        }
        long next()throws IOException{
            if(box==null)return 0;
            if(remaining==0){
                require(consumedEntries<entries,"Sample-clock runs ended early");
                file.seek(Math.addExact(box.data+8L,Math.multiplyExact(consumedEntries++,8L)));
                remaining=uint(file);amount=signed?file.readInt():uint(file);
                require(remaining>0&&(composition||amount>0),"Invalid sample-clock run");
            }
            remaining--;return amount;
        }
        void complete()throws IOException{
            if(box!=null)require(remaining==0&&consumedEntries==entries,"Sample-clock runs include hidden samples");
        }
    }
    private static final class Track {
        final long scale,duration,samples;final Runs decode,composition;
        long visited,dts,minimum=Long.MAX_VALUE,maximumEnd=Long.MIN_VALUE;
        Track(RandomAccessFile file,Box media)throws Exception{
            Map<String,Box> header=selected(file,media.data,media.end,Set.of("mdhd","minf","hdlr"),Set.of());
            Box mdhd=must(header,"mdhd");require(mdhd.size()>=4,"Missing media clock");
            file.seek(mdhd.data);int version=file.readInt()>>>24;
            require(version==0&&mdhd.size()==24||version==1&&mdhd.size()==36,"Unknown media timebase");
            file.seek(mdhd.data+(version==0?12:20));scale=uint(file);duration=version==0?uint(file):file.readLong();
            require(scale>0&&duration>0,"Unknown media duration");
            Box minf=must(header,"minf");
            Box stbl=must(selected(file,minf.data,minf.end,Set.of("stbl"),Set.of()),"stbl");
            Map<String,Box> timing=selected(file,stbl.data,stbl.end,Set.of("stts","ctts","stsz","stsd"),Set.of("stz2"));
            Box stsd=must(timing,"stsd");require(stsd.size()>=8,"Missing track sample description");
            file.seek(stsd.data+4);require(uint(file)==1L,"Unresolved multiple sample descriptions");
            Box stsz=must(timing,"stsz");require(stsz.size()>=12,"Missing sample census");
            file.seek(stsz.data);require(file.readInt()==0,"Unknown sample-size table version");
            long fixed=uint(file);samples=uint(file);
            require(samples>0&&stsz.size()==12L+(fixed==0?Math.multiplyExact(samples,4L):0L),"Sample census extent differs");
            decode=new Runs(file,must(timing,"stts"),false);composition=new Runs(file,timing.get("ctts"),true);
        }
        Sample next()throws IOException{
            active();require(visited<samples,"Unexpected extra raw movie sample");
            long dt=decode.next(),offset=composition.next();
            long pts=Math.addExact(dts,offset),end=Math.addExact(pts,dt);
            require(pts>=0&&end<=duration,"Raw presentation falls outside the unedited media clock");
            minimum=Math.min(minimum,pts);maximumEnd=Math.max(maximumEnd,end);dts=Math.addExact(dts,dt);visited++;
            return new Sample(dt,offset);
        }
        void complete()throws IOException{
            require(visited==samples&&dts==duration&&minimum==0&&maximumEnd==duration,"Incomplete unedited decode/presentation clock");
            decode.complete();composition.complete();
        }
        boolean span(long us){return equal(duration,scale,us,1_000_000L);}
    }
    private static final class Movie implements Closeable {
        final RandomAccessFile file;Track video,audio;
        Movie(File source)throws Exception{this(source,-1,-1);}
        Movie(File source,int videoId,int audioId)throws Exception{
            file=new RandomAccessFile(source,"r");boolean ok=false;
            try{
                Map<String,Box> top=selected(file,0,file.length(),Set.of("ftyp","moov"),Set.of("moof","mfra"));
                must(top,"ftyp");Box moov=must(top,"moov");
                children(file,moov.data,moov.end,trak->{
                    require(!"mvex".equals(trak.type),"Fragmented source movie clock is unresolved");
                    if(!"trak".equals(trak.type))return;
                    Box tkhd=must(selected(file,trak.data,trak.end,Set.of("tkhd"),Set.of()),"tkhd");
                    file.seek(tkhd.data);int version=file.readUnsignedByte();
                    require(version==0||version==1,"Unknown track header version");
                    require(tkhd.size()>=(version==0?16:24),"Truncated track identity");
                    file.seek(tkhd.data+(version==0?12:20));int id=file.readInt();
                    require(id>0,"Invalid raw track identity");
                    if(videoId>0&&id!=videoId&&id!=audioId)return;
                    Box media=must(selected(file,trak.data,trak.end,Set.of("mdia"),Set.of("edts")),"mdia");
                    Box handler=must(selected(file,media.data,media.end,Set.of("hdlr"),Set.of()),"hdlr");
                    require(handler.size()>=12,"Missing media handler");file.seek(handler.data+8);byte[] kind=new byte[4];file.readFully(kind);
                    String type=new String(kind,java.nio.charset.StandardCharsets.ISO_8859_1);
                    if(type.equals("vide")){require((videoId<0||id==videoId)&&video==null,"Multiple video clocks unresolved");video=new Track(file,media);}
                    else if(type.equals("soun")){require((videoId<0||id==audioId)&&audio==null,"Multiple audio clocks unresolved");audio=new Track(file,media);}
                    else throw new IOException("Unresolved extra source clock");
                });
                require(video!=null,"No video clock");ok=true;
            }finally{if(!ok)file.close();}
        }
        @Override public void close()throws IOException{file.close();}
    }

    private static String compare(Track source,Track output,long expected,long duration)throws Exception{
        require(source.samples==expected&&source.span(duration)&&source.samples<=output.samples-output.visited,
            "Source raw clock disagrees with extractor census or complete span");
        MessageDigest digest=MessageDigest.getInstance("SHA-256");byte[] bytes=new byte[8];
        digest.update("nexus-bmff-sample-clock/1".getBytes(java.nio.charset.StandardCharsets.US_ASCII));number(digest,source.samples,bytes);
        for(long i=0;i<source.samples;i++){
            Sample a=source.next(),b=output.next();
            require(equal(a.delta,source.scale,b.delta,output.scale)&&equal(a.composition,source.scale,b.composition,output.scale),
                "Reopened movie raw decode/composition clock differs");
            ratio(digest,a.delta,source.scale,bytes);ratio(digest,a.composition,source.scale,bytes);
        }
        source.complete();StringBuilder hex=new StringBuilder(64);
        for(byte b:digest.digest()){int n=b&255;hex.append(Character.forDigit(n>>>4,16)).append(Character.forDigit(n&15,16));}
        return hex.toString();
    }

    /** Call only after ordinary exact output byte/packet readback, before
     * binding the final immutable output proof. The private journal records
     * source SHA/extent separately and all sources are rehashed afterwards. */
    static JSONObject verify(List<File> inputs,JSONArray rows,File output,long duration)throws Exception{
        require(inputs.size()==rows.length()&&inputs.size()>=2,"Incomplete raw movie source roster");
        JSONArray result=new JSONArray();long until=0L,totalVideo=0L,totalAudio=0L;
        try(Movie joined=new Movie(output)){
            require(joined.video.span(duration)&&(joined.audio==null||joined.audio.span(duration)),"Joined raw media duration differs");
            for(int i=0;i<inputs.size();i++){
                active();JSONObject row=rows.getJSONObject(i);JSONArray kept=row.getJSONArray("source_keep_ranges_us");
                long start=row.getLong("start_us"),end=row.getLong("end_us"),span=Math.subtractExact(end,start);
                require(kept.length()==1&&kept.getJSONObject(0).getLong("from_us")==0L&&kept.getJSONObject(0).isNull("until_us")&&
                    start==until&&span>0&&span==row.getLong("full_source_span_us"),"Only complete uncut source movies admit this clock proof");
                require(joined.video.span(duration),"Joined video duration differs");
                long vc=row.getLong("video_packet_count"),ac=row.getLong("audio_packet_count");
                int videoId=row.optInt("video_track_id",-1),audioId=row.optInt("audio_track_id",-1);
                // Only ignore unrelated raw tracks after both selected IDs
                // have independently been observed by the actual extractor.
                boolean mapped=videoId>0&&(ac==0||audioId>0);
                try(Movie original=new Movie(inputs.get(i),mapped?videoId:-1,mapped?audioId:-1)){
                    require(vc>0&&ac>=0&&(original.audio==null)==(ac==0)&&(joined.audio==null)==(original.audio==null),
                        "Raw movie tracks differ");
                    String video=compare(original.video,joined.video,vc,span);
                    String audio=ac==0?null:compare(original.audio,joined.audio,ac,span);
                    result.put(new JSONObject().put("sha",row.getString("sha256")).put("bytes",row.getLong("bytes"))
                        .put("fromUs",start).put("untilUs",end).put("videoPackets",vc).put("audioPackets",ac)
                        .put("videoClock",video).put("audioClock",audio==null?JSONObject.NULL:audio));
                }
                totalVideo=Math.addExact(totalVideo,vc);totalAudio=Math.addExact(totalAudio,ac);until=end;
            }
            require(until==duration&&totalVideo==joined.video.samples&&
                (joined.audio==null?totalAudio==0:totalAudio==joined.audio.samples),"Joined raw movie census differs");
            joined.video.complete();if(joined.audio!=null)joined.audio.complete();
        }
        return new JSONObject().put("method",METHOD).put("durationUs",duration).put("videoPackets",totalVideo)
            .put("audioPackets",totalAudio).put("sources",result);
    }

    /** Revalidate the exact journal roster at retirement admission. This
     * raw clock receipt alone is never a deletion certificate: full
     * independently decoded content and verified cloud publication are
     * additionally required for reordered sources. */
    static boolean certified(JSONObject journal){
        try{
            if(!"extractor-ordinal-payload-pts-sync/1".equals(journal.getString("reordered_full_packet_readback")))return false;
            JSONObject raw=journal.getJSONObject("reordered_decode_clock");
            if(!METHOD.equals(raw.getString("method"))||raw.getLong("durationUs")!=journal.getLong("duration_us"))return false;
            JSONArray a=journal.getJSONArray("sources"),b=raw.getJSONArray("sources");
            if(a.length()!=b.length()||a.length()<2)return false;
            long video=0,audio=0,clock=0,reordered=0;
            for(int i=0;i<a.length();i++){
                JSONObject source=a.getJSONObject(i),row=b.getJSONObject(i);
                if(!source.getString("sha256").equals(row.getString("sha"))||source.getLong("bytes")!=row.getLong("bytes")||
                    source.getLong("start_us")!=clock||row.getLong("fromUs")!=clock||
                    source.getLong("end_us")!=row.getLong("untilUs")||row.getLong("untilUs")<=clock||
                    source.getLong("video_packet_count")!=row.getLong("videoPackets")||source.getLong("audio_packet_count")!=row.getLong("audioPackets")||
                    !row.getString("videoClock").matches("[a-f0-9]{64}"))return false;
                long v=row.getLong("videoPackets"),s=row.getLong("audioPackets"),r=source.getLong("reordered_video_packets");
                JSONArray kept=source.getJSONArray("source_keep_ranges_us");
                if(v<=0||s<0||r<0||r>=v||kept.length()!=1||
                    kept.getJSONObject(0).getLong("from_us")!=0||!kept.getJSONObject(0).isNull("until_us")||
                    source.getLong("full_source_span_us")!=row.getLong("untilUs")-clock||
                    (!row.isNull("audioClock"))!=(s>0)||s>0&&!row.getString("audioClock").matches("[a-f0-9]{64}"))return false;
                video=Math.addExact(video,v);audio=Math.addExact(audio,s);reordered=Math.addExact(reordered,r);clock=row.getLong("untilUs");
            }
            JSONObject packet=journal.getJSONObject("packet_clock_validation");
            return "all-packet-pts-and-video-sync/1".equals(packet.getString("method"))&&
                video==packet.getLong("video_packets")&&audio==packet.getLong("audio_packets")&&
                reordered>0&&reordered==journal.getLong("reordered_video_packets")&&
                video==raw.getLong("videoPackets")&&audio==raw.getLong("audioPackets")&&clock==raw.getLong("durationUs");
        }catch(Exception invalid){return false;}
    }
}

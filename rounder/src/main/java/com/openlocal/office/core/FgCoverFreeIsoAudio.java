package com.openlocal.office.core;

import android.media.MediaDataSource;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/** Positive conventional, self-contained single-audio-track ISO-BMFF
 * metadata observation. Never interprets missing decoder output as no cover.
 * Unknown box families, image/item metadata, cover and custom artwork
 * declarations defer; mdat is skipped by its exact checked extent. */
final class FgCoverFreeIsoAudio {
    private FgCoverFreeIsoAudio(){}
    private static final class Unknown extends IOException{
        Unknown(){super("Unsupported cover-free ISO audio structure");}
    }
    private static void require(boolean condition)throws Unknown{if(!condition)throw new Unknown();}
    private static void active()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Audio metadata inspection stopped");
    }
    private static byte[] read(MediaDataSource source,long at,int count)throws IOException{
        require(at>=0&&count>=0&&at<=source.getSize()-count);
        byte[] b=new byte[count];int done=0;
        while(done<count){active();int n=source.readAt(at+done,b,done,count-done);
            if(n<=0||n>count-done)throw new IOException("Incomplete ISO audio metadata");
            done+=n;}
        return b;
    }
    private static long u32(byte[] b,int at){
        return (b[at]&255L)<<24|(b[at+1]&255L)<<16|(b[at+2]&255L)<<8|(b[at+3]&255L);
    }
    private static long u64(byte[] b,int at)throws Unknown{
        long top=u32(b,at),low=u32(b,at+4);require(top<=0x7fffffffL);return top<<32|low;
    }
    private static int u16(byte[] b,int at){return (b[at]&255)<<8|(b[at+1]&255);}
    private static String four(byte[] b,int at){return new String(b,at,4,StandardCharsets.ISO_8859_1);}
    private static final class Box{
        final String type;final long data,end;
        Box(String type,long data,long end){this.type=type;this.data=data;this.end=end;}
        long bytes(){return end-data;}
    }
    private static Box box(MediaDataSource source,long at,long until)throws IOException{
        active();require(at>=0&&until>=at&&until-at>=8);
        byte[] h=read(source,at,8);long size=u32(h,0);String type=four(h,4);int header=8;
        if(size==1){require(until-at>=16);size=u64(read(source,at+8,8),0);header=16;}
        if(size==0){require(type.equals("mdat")||padding(type));size=until-at;}
        require(size>=header&&size<=until-at);
        return new Box(type,at+header,at+size);
    }
    private static boolean padding(String t){return t.equals("free")||t.equals("skip")||t.equals("wide");}
    private static void single(Set<String> seen,String type)throws Unknown{require(seen.add(type));}
    private static final Set<String> BRANDS=Set.of("M4A ","M4B ","isom","iso2","iso4","iso5","iso6","mp41","mp42","qt  ","dash","cmfc");
    private static final Set<String> TEXT=Set.of("©nam","©ART","©alb","©gen","©day","©too","©wrt","©cmt","©grp","©lyr","©cpy","©enc","©des","©mak","©mod",
        "aART","soal","soar","sonm","soco","sosn","soaa","desc","ldes","purd","purl","egid","catg","keyw","ownr","apID","cprt","©url");
    private static final Set<String> NUMERIC=Set.of("trkn","disk","tmpo","cpil","pgap","stik","rtng","gnre","pcst","cnID","atID","plID","geID","akID","sfID","tvsn","tves");
    private static final Set<String> AUDIO_ENTRIES=Set.of("mp4a","alac","Opus","fLaC","sowt","twos","lpcm","ac-3","ec-3");
    private static final Set<String> AUDIO_CONFIG=Set.of("esds","alac","dOps","dfLa","chan","btrt","dac3","dec3","pcmC");
    private static final Set<String> SAMPLE_TABLES=Set.of("stts","ctts","stss","stsc","stsz","stz2","stco","co64","sdtp","sbgp","sgpd","subs","stps","stsh","cslg");
    static boolean absent(MediaDataSource source)throws IOException{
        try{
            long at=0,end=source.getSize();boolean ftyp=false,moov=false,mdat=false;
            while(at<end){
                Box b=box(source,at,end);at=b.end;
                if(b.type.equals("ftyp")){
                    require(!ftyp&&b.bytes()>=8&&(b.bytes()-8)%4==0);ftyp=true;
                    String major=four(read(source,b.data,4),0);boolean accepted=BRANDS.contains(major);
                    for(long p=b.data+8;p<b.end&&!accepted;p+=4)accepted=BRANDS.contains(four(read(source,p,4),0));
                    require(accepted);
                }else if(b.type.equals("moov")){
                    require(!moov);moov=true;movie(source,b);
                }else if(b.type.equals("mdat")){require(b.bytes()>0);mdat=true;}
                else require(padding(b.type));
            }
            return at==end&&ftyp&&moov&&mdat;
        }catch(Unknown unsupported){return false;}
    }
    private static void movie(MediaDataSource s,Box parent)throws IOException{
        Set<String> seen=new HashSet<>();
        for(long p=parent.data;p<parent.end;){
            Box b=box(s,p,parent.end);p=b.end;
            if(padding(b.type))continue;
            single(seen,b.type);
            switch(b.type){
                case "mvhd":require(b.bytes()>=4);break;
                case "trak":track(s,b);break;
                case "udta":user(s,b);break;
                case "meta":meta(s,b);break;
                case "iods":require(b.bytes()>=4);break;
                default:throw new Unknown();
            }
        }
        require(seen.containsAll(Set.of("mvhd","trak")));
    }
    private static void track(MediaDataSource s,Box parent)throws IOException{
        Set<String> seen=new HashSet<>();
        for(long p=parent.data;p<parent.end;){
            Box b=box(s,p,parent.end);p=b.end;
            if(padding(b.type))continue;
            single(seen,b.type);
            switch(b.type){
                case "tkhd":require(b.bytes()>=4);break;
                case "mdia":media(s,b);break;
                case "edts":
                    Box edit=box(s,b.data,b.end);require(edit.type.equals("elst")&&edit.end==b.end&&edit.bytes()>=8);break;
                case "udta":user(s,b);break;
                case "meta":meta(s,b);break;
                default:throw new Unknown();
            }
        }
        require(seen.containsAll(Set.of("tkhd","mdia")));
    }
    private static void media(MediaDataSource s,Box parent)throws IOException{
        Set<String> seen=new HashSet<>();
        for(long p=parent.data;p<parent.end;){
            Box b=box(s,p,parent.end);p=b.end;
            if(padding(b.type))continue;single(seen,b.type);
            switch(b.type){
                case "mdhd":require(b.bytes()>=4);break;
                case "hdlr":require(b.bytes()>=24&&four(read(s,b.data+8,4),0).equals("soun"));break;
                case "minf":mediaInfo(s,b);break;
                case "elng":require(b.bytes()>=4);break;
                default:throw new Unknown();
            }
        }
        require(seen.containsAll(Set.of("mdhd","hdlr","minf")));
    }
    private static void mediaInfo(MediaDataSource s,Box parent)throws IOException{
        Set<String> seen=new HashSet<>();
        for(long p=parent.data;p<parent.end;){
            Box b=box(s,p,parent.end);p=b.end;
            if(padding(b.type))continue;single(seen,b.type);
            switch(b.type){
                case "smhd":require(b.bytes()>=8);break;
                case "dinf":dataInfo(s,b);break;
                case "stbl":samples(s,b);break;
                default:throw new Unknown();
            }
        }
        require(seen.containsAll(Set.of("smhd","dinf","stbl")));
    }
    private static void dataInfo(MediaDataSource s,Box p)throws IOException{
        Box dref=box(s,p.data,p.end);
        require(dref.type.equals("dref")&&dref.end==p.end&&dref.bytes()>=16);
        byte[] h=read(s,dref.data,8);require(u32(h,0)==0&&u32(h,4)==1);
        Box url=box(s,dref.data+8,dref.end);
        require(url.type.equals("url ")&&url.end==dref.end&&url.bytes()==4&&u32(read(s,url.data,4),0)==1);
    }
    private static void samples(MediaDataSource s,Box parent)throws IOException{
        Set<String> seen=new HashSet<>();
        for(long p=parent.data;p<parent.end;){
            Box b=box(s,p,parent.end);p=b.end;
            if(padding(b.type))continue;single(seen,b.type);
            if(b.type.equals("stsd"))sampleDescription(s,b);
            else require(SAMPLE_TABLES.contains(b.type)&&b.bytes()>=4);
        }
        require(seen.containsAll(Set.of("stsd","stts","stsc"))&&seen.contains("stsz")!=seen.contains("stz2")&&
            seen.contains("stco")!=seen.contains("co64"));
    }
    private static void sampleDescription(MediaDataSource s,Box p)throws IOException{
        require(p.bytes()>=8);byte[] fields=read(s,p.data,8);
        require(u32(fields,0)==0&&u32(fields,4)==1);
        Box entry=box(s,p.data+8,p.end);
        require(entry.end==p.end&&AUDIO_ENTRIES.contains(entry.type)&&entry.bytes()>=28);
        byte[] audio=read(s,entry.data,28);
        require(u16(audio,6)==1&&u16(audio,8)==0&&u16(audio,16)>0);
        for(long at=entry.data+28;at<entry.end;){
            Box config=box(s,at,entry.end);at=config.end;
            require(padding(config.type)||AUDIO_CONFIG.contains(config.type)&&config.bytes()>0);
        }
    }
    private static void user(MediaDataSource s,Box parent)throws IOException{
        for(long p=parent.data;p<parent.end;){
            Box b=box(s,p,parent.end);p=b.end;
            if(padding(b.type))continue;
            if(b.type.equals("meta"))meta(s,b);
            else require(TEXT.contains(b.type)||b.type.equals("chpl"));
        }
    }
    private static void meta(MediaDataSource s,Box parent)throws IOException{
        require(parent.bytes()>=4&&u32(read(s,parent.data,4),0)==0);
        Set<String> seen=new HashSet<>();
        for(long p=parent.data+4;p<parent.end;){
            Box b=box(s,p,parent.end);p=b.end;
            if(padding(b.type))continue;single(seen,b.type);
            if(b.type.equals("hdlr"))require(b.bytes()>=24&&four(read(s,b.data+8,4),0).equals("mdir"));
            else if(b.type.equals("ilst"))items(s,b);
            else throw new Unknown(); // no item-location, image, mdta or unverified metadata key schema
        }
        require(seen.containsAll(Set.of("hdlr","ilst")));
    }
    private static void items(MediaDataSource s,Box parent)throws IOException{
        for(long p=parent.data;p<parent.end;){
            Box item=box(s,p,parent.end);p=item.end;
            if(padding(item.type))continue;
            if(item.type.equals("----")){freeform(s,item);continue;}
            require(TEXT.contains(item.type)||NUMERIC.contains(item.type)); // covr is never accepted
            boolean got=false;
            for(long at=item.data;at<item.end;){
                Box data=box(s,at,item.end);at=data.end;
                require(data.type.equals("data"));datum(s,data,NUMERIC.contains(item.type));got=true;
            }
            require(got);
        }
    }
    private static void datum(MediaDataSource s,Box data,boolean numeric)throws IOException{
        require(data.bytes()>=8);long kind=u32(read(s,data.data,4),0);
        if(numeric)require(kind==0&&data.bytes()<=32||kind==1||kind==2||
            (kind==21||kind==22||kind==23||kind==24)&&data.bytes()<=16);
        else require(kind==1||kind==2); // actual UTF-8/16 textual data, never JPEG/PNG or untyped binary
    }
    private static String fullText(MediaDataSource s,Box b)throws IOException{
        require(b.bytes()>=4&&b.bytes()<=128&&u32(read(s,b.data,4),0)==0);
        return new String(read(s,b.data+4,(int)b.bytes()-4),StandardCharsets.UTF_8);
    }
    private static void freeform(MediaDataSource s,Box parent)throws IOException{
        String mean=null,name=null;boolean got=false;
        for(long at=parent.data;at<parent.end;){
            Box b=box(s,at,parent.end);at=b.end;
            switch(b.type){
                case "mean":require(mean==null);mean=fullText(s,b);break;
                case "name":require(name==null);name=fullText(s,b);break;
                case "data":datum(s,b,false);got=true;break;
                default:throw new Unknown();
            }
        }
        require(got&&"com.apple.iTunes".equals(mean)&&name!=null&&Set.of("iTunSMPB","iTunNORM").contains(name));
    }
}

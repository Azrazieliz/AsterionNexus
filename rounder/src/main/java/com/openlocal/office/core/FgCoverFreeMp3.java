package com.openlocal.office.core;

import android.media.MediaDataSource;
import android.os.SystemClock;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/** Positive cover absence for conventional single-stream MPEG Layer III.
 * Inspect all supported tag frames and trailer labels, then enumerate the
 * entire byte-exact audio frame roster. No guessed proof from a null cover,
 * magic bytes alone, missing metadata or a partial/chained audio source. */
final class FgCoverFreeMp3 {
    private FgCoverFreeMp3(){}
    private static final class Unknown extends IOException{
        Unknown(){super("Unsupported cover-free MP3 structure");}
    }
    private static void require(boolean good)throws Unknown{if(!good)throw new Unknown();}
    private static void active()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("MP3 metadata inspection stopped");
    }
    private static byte[] read(MediaDataSource source,long at,int count)throws IOException{
        require(at>=0&&count>=0&&at<=source.getSize()-count);
        byte[] b=new byte[count];int n=0;
        while(n<count){active();int k=source.readAt(at+n,b,n,count-n);
            if(k<=0||k>count-n)throw new IOException("Incomplete MP3 metadata range");n+=k;}
        return b;
    }
    private static String ascii(byte[] b,int at,int n){return new String(b,at,n,StandardCharsets.US_ASCII);}
    private static int u(byte b){return b&255;}
    private static long be32(byte[] b,int at){return (long)u(b[at])<<24|(long)u(b[at+1])<<16|(long)u(b[at+2])<<8|u(b[at+3]);}
    private static long le32(byte[] b,int at){return (long)u(b[at+3])<<24|(long)u(b[at+2])<<16|(long)u(b[at+1])<<8|u(b[at]);}
    private static long safe32(byte[] b,int at)throws Unknown{
        for(int i=0;i<4;i++)require(u(b[at+i])<128);
        return (long)u(b[at])<<21|(long)u(b[at+1])<<14|(long)u(b[at+2])<<7|u(b[at+3]);
    }
    private static boolean zero(byte[] b,int at,int n){
        for(int i=at;i<at+n;i++)if(b[i]!=0)return false;return true;
    }
    private static void padding(MediaDataSource s,long first,long end)throws IOException{
        for(long at=first;at<end;){
            int n=(int)Math.min(65536,end-at);require(zero(read(s,at,n),0,n));at+=n;
        }
    }
    private static boolean artworkKey(String raw){
        String key=raw.toUpperCase(Locale.ROOT);
        if(Set.of("ALBUMARTIST","ALBUMARTISTS","ALBUM ARTIST","ALBUM ARTISTS").contains(key))return false;
        return key.contains("COVER")||key.contains("PICTURE")||key.contains("ARTWORK")||key.contains("ALBUMART")||key.contains("ALBUM ART");
    }
    private static final Set<String> TEXT_CONTROL=Set.of("REPLAYGAIN_TRACK_GAIN","REPLAYGAIN_TRACK_PEAK","REPLAYGAIN_ALBUM_GAIN","REPLAYGAIN_ALBUM_PEAK",
        "REPLAYGAIN_REFERENCE_LOUDNESS","MUSICBRAINZ TRACK ID","MUSICBRAINZ ALBUM ID","MUSICBRAINZ ARTIST ID","MUSICBRAINZ ALBUM ARTIST ID",
        "MUSICBRAINZ RELEASE GROUP ID","MUSICBRAINZ RELEASE TRACK ID","MUSICBRAINZ WORK ID","MUSICBRAINZ RELEASE STATUS",
        "MUSICBRAINZ RELEASE TYPE","MUSICBRAINZ RELEASE COUNTRY","ACOUSTID ID","BARCODE","CATALOGNUMBER","DISCOGS_RELEASE_ID",
        "DISCOGS_ARTIST_ID","TOTALDISCS","TOTALTRACKS","ALBUMARTIST","SCRIPT","LANGUAGE","MEDIA","ENCODER","ENCODING SETTINGS","ORIGINALDATE",
        "ISRC","ARTISTS","ALBUM ARTISTS","LABEL","RATING","BPM","BAND","MIXARTIST");
    private static final Set<String> SAFE_FRAMES=Set.of("COMM","COM","USLT","ULT","SYLT","SLT","UFID","UFI","PCNT","CNT","POPM","POP",
        "RVA2","RVAD","RVA","EQU2","EQUA","EQU","RGAD","MCDI","MCI","MLLT","MLL","ETCO","ETC","ASPI","RBUF","BUF","OWNE","USER","IPLS","IPL");
    private static boolean textDescription(MediaDataSource s,long first,long size,int major)throws IOException{
        if(size<=1)return false;
        int encoding=u(read(s,first,1)[0]);if(encoding>3||major<4&&encoding>1)return false;
        Charset charset=encoding==0?StandardCharsets.ISO_8859_1:encoding==1?StandardCharsets.UTF_16:
            encoding==2?StandardCharsets.UTF_16BE:StandardCharsets.UTF_8;
        // No unknown user-defined metadata schema is admitted. Long names
        // cannot equal any known safe field; read only the longest eligible
        // encoded name plus its terminator, not a large arbitrary value.
        int maxChars=TEXT_CONTROL.stream().mapToInt(String::length).max().orElse(0);
        int unit=encoding==1||encoding==2?2:1;
        int bound=(maxChars+2)*unit+2;
        byte[] b=read(s,first+1,(int)Math.min(size-1,bound));
        int end=-1;
        for(int i=0;i+unit<=b.length;i+=unit)if(zero(b,i,unit)){end=i;break;}
        if(end<=0)return false;
        try{
            String desc=charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b,0,end)).toString().toUpperCase(Locale.ROOT);
            return TEXT_CONTROL.contains(desc)&&!artworkKey(desc);
        }catch(java.nio.charset.CharacterCodingException invalid){return false;}
    }
    private static boolean frame(MediaDataSource s,String id,long first,long bytes,int major)throws IOException{
        if(id.equals("APIC")||id.equals("PIC")||id.equals("GEOB")||id.equals("GEO"))return false;
        if(id.equals("TXXX")||id.equals("TXX"))return textDescription(s,first,bytes,major);
        // Custom URLs, nested chapter/user/private/encrypted containers are
        // deliberately unresolved; their child image tags cannot be skipped.
        if(id.equals("WXXX")||id.equals("WXX"))return false;
        if(id.charAt(0)=='T'){
            if(bytes<=0)return false;
            int encoding=u(read(s,first,1)[0]);return encoding<=3&&(major==4||encoding<=1);
        }
        if(id.charAt(0)=='W')return bytes>0;
        return SAFE_FRAMES.contains(id)&&bytes>0;
    }
    private static long id3(MediaDataSource s,long at,long limit)throws IOException{
        byte[] h=read(s,at,10);require(ascii(h,0,3).equals("ID3"));
        int major=u(h[3]),minor=u(h[4]),flags=u(h[5]);
        // Only ordinary tag headers. Extended headers, unsynchronization,
        // experimental modes and optional footer layouts remain unresolved.
        require(major>=2&&major<=4&&minor==0&&flags==0);
        long length=safe32(h,6),body=at+10;
        require(body<=limit&&length<=limit-body);
        long end=body+length;
        for(long p=body;p<end;){
            int header=major==2?6:10,idBytes=major==2?3:4;
            if(end-p<header){padding(s,p,end);break;}
            byte[] f=read(s,p,header);
            if(zero(f,0,idBytes)){padding(s,p,end);break;}
            String id=ascii(f,0,idBytes);require(id.matches(major==2?"[A-Z0-9]{3}":"[A-Z0-9]{4}"));
            long bytes=major==2?(long)u(f[3])<<16|(long)u(f[4])<<8|u(f[5]):
                major==3?be32(f,4):safe32(f,4);
            if(major!=2){
                int status=u(f[8]),mode=u(f[9]);
                require(mode==0&&(status&~(major==3?0xe0:0x70))==0);
            }
            p+=header;require(bytes>0&&bytes<=end-p&&frame(s,id,p,bytes,major));p+=bytes;
        }
        return end;
    }
    private static long ape(MediaDataSource s,long end)throws IOException{
        byte[] f=read(s,end-32,32);require(ascii(f,0,8).equals("APETAGEX"));
        long version=le32(f,8),size=le32(f,12),items=le32(f,16),flags=le32(f,20);
        require(version==2000&&size>=32&&size<=end&&items<=(size-32)/10&&
            (flags&0x7fffffffL)==0&&zero(f,24,8));
        long start=end-size,p=start,until=end-32;
        for(long item=0;item<items;item++){
            require(until-p>=10);byte[] fields=read(s,p,8);p+=8;
            long bytes=le32(fields,0),mode=le32(fields,4);
            require((mode&~1L)==0); // textual APE item only, never binary/linked cover
            int n=(int)Math.min(256,until-p);byte[] label=read(s,p,n);int zero=-1;
            for(int i=0;i<n;i++){if(label[i]==0){zero=i;break;}require(label[i]>=32&&label[i]<=126);}
            require(zero>=2&&zero<=255&&!artworkKey(ascii(label,0,zero)));
            p+=zero+1;require(bytes<=until-p);p+=bytes;
        }
        require(p==until);
        if((flags&0x80000000L)!=0){
            require(start>=32);byte[] h=read(s,start-32,32);
            require(ascii(h,0,8).equals("APETAGEX")&&le32(h,8)==version&&le32(h,12)==size&&
                le32(h,16)==items&&le32(h,20)==(flags|0x20000000L)&&zero(h,24,8));
            start-=32;
        }
        return start;
    }
    private static long trailer(MediaDataSource s,long end)throws IOException{
        boolean id3v1=false,ape=false;
        while(true){
            if(end>=128&&ascii(read(s,end-128,3),0,3).equals("TAG")){
                require(!id3v1);id3v1=true;end-=128;
                if(end>=227&&ascii(read(s,end-227,4),0,4).equals("TAG+"))end-=227;
            }else if(end>=32&&ascii(read(s,end-32,8),0,8).equals("APETAGEX")){
                require(!ape);ape=true;end=ape(s,end);
            }else return end;
        }
    }
    private static final int[] V1={0,32,40,48,56,64,80,96,112,128,160,192,224,256,320,0};
    private static final int[] V2={0,8,16,24,32,40,48,56,64,80,96,112,128,144,160,0};
    private static final int[] RATES={44100,48000,32000};
    private static final class Header{
        final int version,rate,channels,bytes;
        Header(int version,int rate,int channels,int bytes){this.version=version;this.rate=rate;this.channels=channels;this.bytes=bytes;}
    }
    private static Header header(MediaDataSource s,long at,long end)throws IOException{
        require(end-at>=4);long b=be32(read(s,at,4),0);
        int version=(int)(b>>19)&3,layer=(int)(b>>17)&3,bitrate=(int)(b>>12)&15,sample=(int)(b>>10)&3;
        require((b&0xffe00000L)==0xffe00000L&&version!=1&&layer==1&&bitrate!=0&&bitrate!=15&&sample<3&&(b&3)!=2);
        boolean mono=((b>>6)&3)==3;
        int rate=RATES[sample]/(version==3?1:version==2?2:4),channels=mono?1:2;
        int length=(version==3?144000*V1[bitrate]:72000*V2[bitrate])/rate+(int)((b>>9)&1);
        int minimum=4+(((b>>16)&1)==0?2:0)+(version==3?(mono?17:32):(mono?9:17));
        require(length>=minimum&&length<=end-at);
        return new Header(version,rate,channels,length);
    }
    interface Progress{
        long load(Roster roster,long size)throws IOException;
        void save(Roster roster,long size,long next)throws IOException;
        void forget()throws IOException;
    }
    static final class Roster{
        final long first,end;final int rate,channels,version;
        Roster(long first,long end,Header h){this.first=first;this.end=end;rate=h.rate;channels=h.channels;version=h.version;}
        static final int ANCHOR_BYTES=28;
        byte[] anchor(){return ByteBuffer.allocate(ANCHOR_BYTES).putLong(first).putLong(end)
            .putInt(rate).putInt(channels).putInt(version).array();}
        boolean validPosition(long size,long next){return first>=0&&first<end&&end<=size&&next>=first&&next<=end;}
        /** MPEG payload is not fetched to infer a picture. Each frame header
         * identifies its actual packet extent; the range source can reuse
         * already decoded opening windows. Interior/extra tags, gaps and
         * inconsistent clocks make the complete absence proof unavailable. */
        boolean complete(MediaDataSource source)throws IOException{return complete(source,null);}
        boolean complete(MediaDataSource source,Progress proof)throws IOException{
            long size=source.getSize(),at=first;
            if(proof!=null){
                long saved=proof.load(this,size);
                if(validPosition(size,saved))at=saved;
            }
            long lastOffset=at,lastTime=SystemClock.elapsedRealtime();
            try{
                while(at<end){
                    Header h=header(source,at,end);
                    require(h.rate==rate&&h.channels==channels&&h.version==version);
                    // Advance only after the entire header and the bounded
                    // frame extent were positively admitted for this clock.
                    at+=h.bytes;
                    long now=SystemClock.elapsedRealtime();
                    if(proof!=null&&(at-lastOffset>=8L*1024*1024||now-lastTime>=10000L)){
                        proof.save(this,size,at);lastOffset=at;lastTime=now;
                    }
                }
                require(at==end);
                if(proof!=null)proof.save(this,size,at);
                return true;
            }catch(Unknown unsupported){
                if(proof!=null)proof.forget();
                return false;
            }catch(IOException failure){
                // A cancelled/failed range may not advance the checkpoint.
                // Save the last complete frame boundary, not its partial read.
                if(proof!=null&&at>lastOffset)
                    try{proof.save(this,size,at);}catch(IOException e){failure.addSuppressed(e);}
                throw failure;
            }
        }
    }
    static Roster inspect(MediaDataSource source)throws IOException{
        try{
            long first=0,end=trailer(source,source.getSize());
            // ID3v2 tags may precede the stream more than once, but an
            // interior tag will fail the complete audio frame roster.
            while(end-first>=10&&ascii(read(source,first,3),0,3).equals("ID3"))first=id3(source,first,end);
            require(end-first>=4);
            return new Roster(first,end,header(source,first,end));
        }catch(Unknown unsupported){return null;}
    }
}

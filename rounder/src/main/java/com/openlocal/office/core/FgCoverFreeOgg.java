package com.openlocal.office.core;

import android.media.MediaDataSource;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Positive single-stream Ogg/Vorbis or Ogg/Opus cover absence. Actual
 * metadata packets are streamed and every physical page's CRC, serial,
 * sequence, granule, packet continuation and EOS are checked. Chained or
 * unsupported bitstreams remain unresolved. No packet samples are retained. */
final class FgCoverFreeOgg {
    private FgCoverFreeOgg(){}
    private static final class Unknown extends IOException{
        Unknown(){super("Unsupported cover-free Ogg structure");}
    }
    private static void require(boolean good)throws Unknown{if(!good)throw new Unknown();}
    private static void active()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Ogg metadata inspection stopped");
    }
    private static int u(byte b){return b&255;}
    private static long le32(byte[] b,int at){return (long)u(b[at+3])<<24|(long)u(b[at+2])<<16|(long)u(b[at+1])<<8|u(b[at]);}
    private static long le64(byte[] b,int at){return le32(b,at+4)<<32|le32(b,at);}
    private static int le16(byte[] b,int at){return u(b[at])|u(b[at+1])<<8;}
    private static String ascii(byte[] b,int at,int n){return new String(b,at,n,StandardCharsets.US_ASCII);}
    private static byte[] read(MediaDataSource source,long at,int count)throws IOException{
        require(at>=0&&count>=0&&at<=source.getSize()-count);
        byte[] b=new byte[count];int n=0;
        while(n<count){active();int k=source.readAt(at+n,b,n,count-n);
            if(k<=0||k>count-n)throw new IOException("Incomplete Ogg source range");n+=k;}
        return b;
    }
    private static final int[] CRC=new int[256];
    static{
        for(int i=0;i<256;i++){
            int value=i<<24;
            for(int n=0;n<8;n++)value=(value<<1)^((value&0x80000000)!=0?0x04c11db7:0);
            CRC[i]=value;
        }
    }
    private static int crc(int sum,byte[] b){
        for(byte value:b)sum=(sum<<8)^CRC[((sum>>>24)^u(value))&255];
        return sum;
    }
    private static final class Page{
        final long next,serial,sequence,granule;final int flags;final byte[] laces,body;
        Page(long next,long serial,long sequence,long granule,int flags,byte[] laces,byte[] body){
            this.next=next;this.serial=serial;this.sequence=sequence;this.granule=granule;this.flags=flags;this.laces=laces;this.body=body;
        }
    }
    private static Page page(MediaDataSource source,long offset)throws IOException{
        byte[] h=read(source,offset,27);
        require(ascii(h,0,4).equals("OggS")&&h[4]==0&&(u(h[5])&~7)==0);
        int count=u(h[26]);require(count>0);
        byte[] laces=read(source,offset+27,count);int bodyBytes=0;
        for(byte lace:laces)bodyBytes+=u(lace);
        byte[] body=read(source,offset+27+count,bodyBytes);
        long expected=le32(h,22);Arrays.fill(h,22,26,(byte)0);
        require(Integer.toUnsignedLong(crc(crc(crc(0,h),laces),body))==expected);
        return new Page(offset+27+count+bodyBytes,le32(h,14),le32(h,18),le64(h,6),u(h[5]),laces,body);
    }
    /** Only exact complete-page boundaries are checkpointable. */
    static final class State{
        static final int BYTES=42;
        long offset,serial,nextSequence,granule=-1,packets;
        boolean continued,eos;
        State(){}
        State(State other){offset=other.offset;serial=other.serial;nextSequence=other.nextSequence;granule=other.granule;
            packets=other.packets;continued=other.continued;eos=other.eos;}
        byte[] encode(){return ByteBuffer.allocate(BYTES).putLong(offset).putLong(serial).putLong(nextSequence)
            .putLong(granule).putLong(packets).put((byte)(continued?1:0)).put((byte)(eos?1:0)).array();}
        static State decode(byte[] bytes)throws IOException{
            require(bytes.length==BYTES);ByteBuffer b=ByteBuffer.wrap(bytes);State s=new State();
            s.offset=b.getLong();s.serial=b.getLong();s.nextSequence=b.getLong();s.granule=b.getLong();s.packets=b.getLong();
            int continued=b.get()&255,eos=b.get()&255;
            require(s.offset>0&&s.serial>=0&&s.serial<=0xffffffffL&&s.nextSequence>=0&&s.nextSequence<=0xffffffffL&&
                s.granule>=0&&s.packets>0&&continued<=1&&eos<=1&&!(continued==1&&eos==1));
            s.continued=continued==1;s.eos=eos==1;return s;
        }
        boolean extendsHeader(State header,long size){
            if(offset<header.offset||offset>size||serial!=header.serial||packets<header.packets||granule<header.granule||
                eos!=(offset==size)||header.eos&&!eos)return false;
            return offset!=header.offset||Arrays.equals(encode(),header.encode());
        }
        void advance(Page p)throws IOException{
            boolean initial=offset==0,bos=(p.flags&2)!=0,more=(p.flags&1)!=0,last=(p.flags&4)!=0;
            require(!eos&&bos==initial&&more==continued&&p.sequence==(initial?0:nextSequence)&&
                (initial||p.serial==serial)&&p.next>offset);
            long completed=0;
            for(byte x:p.laces)if(u(x)<255)completed++;
            boolean nextContinued=u(p.laces[p.laces.length-1])==255;
            require(p.granule>=-1&&(completed==0?p.granule==-1:p.granule>=0)&&
                (p.granule<0||p.granule>=granule)&&(!last||!nextContinued&&completed>0));
            if(initial)require(completed==1&&!nextContinued&&!last&&p.granule==0);
            serial=p.serial;nextSequence=(p.sequence+1)&0xffffffffL;offset=p.next;
            if(p.granule>=0)granule=p.granule;
            packets=Math.addExact(packets,completed);continued=nextContinued;eos=last;
        }
    }
    interface Progress{
        State load(State header,long size)throws IOException;
        void save(State header,State current)throws IOException;
        void forget()throws IOException;
    }
    /** Incremental strict UTF-8 checker for metadata values, without
     * materializing potentially large vendor/comment text. */
    private static final class Utf8{
        int need,code,min;
        void put(int b)throws Unknown{
            if(need==0){
                if(b<=0x7f)return;
                if(b>=0xc2&&b<=0xdf){need=1;code=b&31;min=0x80;}
                else if(b>=0xe0&&b<=0xef){need=2;code=b&15;min=0x800;}
                else if(b>=0xf0&&b<=0xf4){need=3;code=b&7;min=0x10000;}
                else throw new Unknown();
            }else{
                require((b&0xc0)==0x80);code=code<<6|b&63;
                if(--need==0)require(code>=min&&code<=0x10ffff&&(code<0xd800||code>0xdfff));
            }
        }
        void finish()throws Unknown{require(need==0);}
    }
    private static final class Comments{
        private static final String[] ART={"COVER","PICTURE","ARTWORK"};
        final boolean opus;final byte[] prefix;
        int prefixAt,mode=0,integerBytes=0;long integer,remain,fields;
        boolean delimiter;long keyBytes;
        final StringBuilder keyTail=new StringBuilder(),keyPrefix=new StringBuilder();
        Utf8 utf=new Utf8();
        Comments(boolean opus){
            this.opus=opus;prefix=opus?"OpusTags".getBytes(StandardCharsets.US_ASCII):new byte[]{3,'v','o','r','b','i','s'};
        }
        private void key(int b)throws Unknown{
            require(b>=32&&b<=125&&b!='=');
            char c=(char)(b>='a'&&b<='z'?b-32:b);
            if(keyPrefix.length()<32)keyPrefix.append(c);
            if(keyTail.length()==7)keyTail.deleteCharAt(0);keyTail.append(c);
            for(String art:ART)require(!keyTail.toString().endsWith(art));
            keyBytes++;
        }
        private boolean completeKey()throws Unknown{
            require(keyBytes>0);
            String k=keyPrefix.toString();
            if(k.startsWith("ALBUMART")&&!k.startsWith("ALBUMARTIST")||
                k.startsWith("ALBUM ART")&&!k.startsWith("ALBUM ARTIST"))throw new Unknown();
            return true;
        }
        void put(int b)throws Unknown{
            if(prefixAt<prefix.length){require(b==u(prefix[prefixAt++]));return;}
            if(mode==0||mode==2||mode==3){
                integer|=(long)b<<(8*integerBytes++);
                if(integerBytes<4)return;
                long value=integer;integer=0;integerBytes=0;
                if(mode==0){remain=value;utf=new Utf8();mode=remain==0?2:1;}
                else if(mode==2){fields=value;mode=fields==0?5:3;}
                else{
                    require(value>1);remain=value;delimiter=false;keyBytes=0;keyTail.setLength(0);keyPrefix.setLength(0);utf=new Utf8();mode=4;
                }
                return;
            }
            if(mode==1){
                utf.put(b);if(--remain==0){utf.finish();mode=2;}return;
            }
            if(mode==4){
                if(!delimiter&&b=='='){delimiter=completeKey();}
                else if(!delimiter)key(b);else utf.put(b);
                if(--remain==0){require(delimiter);utf.finish();fields--;mode=fields==0?5:3;}
                return;
            }
            if(mode==5){
                if(opus){require(b==0);return;} // no unknown OpusTags attached binary payload
                require(b==1);mode=6;return;
            }
            throw new Unknown(); // Vorbis framing already complete
        }
        void finish()throws Unknown{
            require(prefixAt==prefix.length&&integerBytes==0&&fields==0&&(opus?mode==5:mode==6));
        }
    }
    private static final class Headers{
        int packet,rate,channels;boolean opus,done;
        long packetBytes;final ByteArrayOutputStream first=new ByteArrayOutputStream();
        Comments comments;
        static final byte[] SETUP={5,'v','o','r','b','i','s'};
        void feed(byte[] bytes,int at,int size)throws IOException{
            if(done)return;
            for(int i=0;i<size;i++){
                if((i&4095)==0)active();int b=u(bytes[at+i]);
                if(packet==0){require(first.size()<276);first.write(b);}
                else if(packet==1)comments.put(b);
                else if(packet==2&&packetBytes<SETUP.length)require(b==u(SETUP[(int)packetBytes]));
                packetBytes++;
            }
        }
        void end()throws IOException{
            if(done)return;
            if(packet==0){
                byte[] b=first.toByteArray();
                if(b.length>=19&&ascii(b,0,8).equals("OpusHead")){
                    opus=true;require(u(b[8])==1);channels=u(b[9]);rate=48000;
                    require(channels>0);
                    int family=u(b[18]);
                    if(family==0)require(b.length==19&&channels<=2);
                    else{
                        require(family==1&&b.length==21+channels&&channels<=8);
                        int streams=u(b[19]),coupled=u(b[20]);require(streams>0&&coupled<=streams&&streams+coupled==channels);
                        for(int i=0;i<channels;i++)require(u(b[21+i])<streams+coupled||u(b[21+i])==255);
                    }
                }else{
                    require(b.length==30&&u(b[0])==1&&ascii(b,1,6).equals("vorbis")&&le32(b,7)==0);
                    channels=u(b[11]);long r=le32(b,12);require(channels>0&&r>0&&r<=Integer.MAX_VALUE);rate=(int)r;
                    int low=u(b[28])&15,high=u(b[28])>>>4;
                    require(low>=6&&high>=low&&high<=13&&u(b[29])==1);
                }
                comments=new Comments(opus);
            }else if(packet==1){comments.finish();if(opus)done=true;}
            else if(packet==2){require(!opus&&packetBytes>SETUP.length);done=true;}
            else throw new Unknown();
            packet++;packetBytes=0;
        }
    }
    static final class Roster{
        final State header;final int rate,channels,headerPackets;final boolean opus;
        Roster(State header,Headers h){this.header=new State(header);rate=h.rate;channels=h.channels;headerPackets=h.packet;opus=h.opus;}
        String mime(){return opus?"audio/opus":"audio/vorbis";}
        boolean complete(MediaDataSource source,Progress proof)throws IOException{
            long size=source.getSize();State current=new State(header);
            if(proof!=null){
                State saved=proof.load(header,size);
                if(saved!=null&&saved.extendsHeader(header,size))current=saved;
            }
            long lastOffset=current.offset,lastTime=SystemClock.elapsedRealtime();
            try{
                while(current.offset<size){
                    active();Page p=page(source,current.offset);
                    State next=new State(current);next.advance(p);current=next;
                    require(!current.eos||current.offset==size);
                    long now=SystemClock.elapsedRealtime();
                    if(proof!=null&&(current.offset-lastOffset>=8L*1024*1024||now-lastTime>=10000)){
                        proof.save(header,current);lastOffset=current.offset;lastTime=now;
                    }
                }
                require(current.offset==size&&current.eos&&!current.continued&&current.packets>headerPackets);
                if(proof!=null)proof.save(header,current);
                return true;
            }catch(Unknown unsupported){
                if(proof!=null)proof.forget();
                return false;
            }catch(IOException failure){
                if(proof!=null&&current.offset>lastOffset)
                    try{proof.save(header,current);}catch(IOException e){failure.addSuppressed(e);}
                throw failure;
            }
        }
    }
    static Roster inspect(MediaDataSource source)throws IOException{
        try{
            State current=new State();Headers headers=new Headers();
            while(!headers.done){
                Page p=page(source,current.offset);State next=new State(current);next.advance(p);
                int at=0;
                for(byte lace:p.laces){
                    int n=u(lace);headers.feed(p.body,at,n);at+=n;
                    if(n<255)headers.end();
                    if(headers.done)break;
                }
                current=next;require(!current.eos||headers.done);
            }
            require(current.offset<=source.getSize()&&headers.rate>0&&headers.channels>0);
            return new Roster(current,headers);
        }catch(Unknown unsupported){return null;}
    }
}

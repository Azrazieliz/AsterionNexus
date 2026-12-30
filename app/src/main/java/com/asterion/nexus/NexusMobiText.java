package com.asterion.nexus;

import java.io.*;
import java.nio.charset.*;
import java.util.Arrays;

/** Clear legacy Mobipocket/PalmDB text records. No encrypted record is
 * admitted and no key or DRM operation exists. KF8 skeleton/fragment flows
 * and HUFF/CDIC require different decoders and are not treated as legacy
 * prose. Format reference: Calibre's public format_docs/pdb/mobi.txt and
 * format_docs/compression/palmdoc.txt (independently implemented here). */
final class NexusMobiText extends InputStream {
    static final class Unsupported extends IOException{Unsupported(String message){super(message);}}
    private final InputStream source;
    private final long expected,declared;
    private final long[] offsets;
    private final int compression,records,maximum,flags;
    private final Charset charset;
    private final boolean html;
    private long position,produced;
    private int record=1,cursor;
    private byte[] decoded=new byte[0],overlap=new byte[0];
    private boolean textDone,originalDone;
    NexusMobiText(InputStream original,long expected)throws IOException{
        source=original;this.expected=expected;
        byte[] pdb=readExactly(78);
        boolean palm=ascii(pdb,60,"TEXTREAD");
        if(!palm&&!ascii(pdb,60,"BOOKMOBI"))throw new IOException("Not a supported PalmDB book");
        if(u32(pdb,72)!=0)throw new Unsupported("Chained PalmDB record directories unsupported");
        int count=u16(pdb,76);if(count<2)throw new IOException("Missing MOBI text records");
        offsets=new long[count];
        long minimum=78L+8L*count;
        for(int i=0;i<count;i++){
            byte[] row=readExactly(8);long offset=u32(row,0);
            if(offset<minimum||i>0&&offset<=offsets[i-1]||expected>=0&&offset>=expected)
                throw new IOException("Invalid PalmDB record directory");
            offsets[i]=offset;
        }
        advance(offsets[0]);
        long headerExtent=offsets[1]-offsets[0];
        if(headerExtent<16)throw new IOException("Short MOBI header");
        byte[] header=readExactly((int)Math.min(headerExtent,244L));
        compression=u16(header,0);declared=u32(header,4);records=u16(header,8);maximum=u16(header,10);
        // Reject before accessing a single text record. No decryption or
        // alternate extraction route is attempted for protected material.
        if(u16(header,12)!=0)throw new Unsupported("Encrypted MOBI is not supported");
        if(compression!=1&&compression!=2)throw new Unsupported("MOBI compression requires an unsupported decoder");
        if(records<1||records>=offsets.length||maximum<1||declared<1||declared>(long)records*maximum)
            throw new IOException("Invalid declared MOBI text extent");
        if(palm){
            charset=Charset.forName("windows-1252");flags=0;html=false;
        }else{
            if(header.length<108||!ascii(header,16,"MOBI"))throw new IOException("Missing legacy MOBI header");
            long size=u32(header,20);
            if(size<92||size>headerExtent-16)throw new IOException("Invalid MOBI header extent");
            long version=u32(header,104),writer=u32(header,36);
            if(version<1||version>7||writer<version)throw new Unsupported("KF8 or unsupported MOBI layout");
            long kind=u32(header,24);if(kind!=2&&kind!=3&&kind!=517&&kind!=518)throw new Unsupported("Unsupported MOBI document subtype");
            long page=u32(header,28);
            charset=page==65001?StandardCharsets.UTF_8:page==1252?Charset.forName("windows-1252"):null;
            if(charset==null)throw new Unsupported("Unsupported declared MOBI text encoding");
            flags=size>=228?u16(header,242):0;
            // Contradictory positive DRM-entry count with an explicit
            // metadata offset is not accepted as a clear book.
            if(size>=160&&header.length>=176&&u32(header,168)!=0&&u32(header,168)!=0xffffffffL&&u32(header,172)>0)
                throw new Unsupported("Protected MOBI metadata is not supported");
            html=kind!=3&&kind!=517;
        }
        advance(offsets[1]);
    }
    Charset charset(){return charset;}
    boolean html(){return html;}
    private static boolean ascii(byte[] b,int at,String s){
        if(at<0||at+s.length()>b.length)return false;
        for(int i=0;i<s.length();i++)if(b[at+i]!=(byte)s.charAt(i))return false;return true;
    }
    private static int u16(byte[] b,int at){return ((b[at]&255)<<8)|(b[at+1]&255);}
    private static long u32(byte[] b,int at){return ((long)u16(b,at)<<16)|u16(b,at+2);}
    private static void active()throws IOException{if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("MOBI reading cancelled");}
    private byte[] readExactly(int count)throws IOException{
        active();byte[] bytes=new byte[count];int at=0;
        while(at<count){int n=source.read(bytes,at,count-at);if(n<=0)throw new EOFException("Incomplete MOBI record");at+=n;position=Math.addExact(position,n);}
        return bytes;
    }
    private void advance(long target)throws IOException{
        if(target<position)throw new IOException("MOBI record order reversed");
        byte[] block=new byte[65536];
        while(position<target){active();int n=source.read(block,0,(int)Math.min(block.length,target-position));
            if(n<=0)throw new EOFException("Incomplete MOBI record extent");position=Math.addExact(position,n);}
    }
    private static long recordMemory(){
        Runtime r=Runtime.getRuntime();return Math.max(0L,(r.maxMemory()-(r.totalMemory()-r.freeMemory()))/4L);
    }
    private byte[] recordBytes(int i)throws IOException{
        if(position!=offsets[i])throw new IOException("Incorrect MOBI record offset");
        long end=i+1<offsets.length?offsets[i+1]:expected;
        if(end>=0){
            long size=end-position;if(size<1||size>Integer.MAX_VALUE||size>recordMemory())throw new IOException("MOBI text record exceeds available working memory");
            return readExactly((int)size);
        }
        ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[65536];
        for(int n;(n=source.read(b))!=-1;){active();if(n<=0)throw new IOException("Incomplete final MOBI text record");
            if((long)out.size()+n>Math.min((long)Integer.MAX_VALUE,recordMemory()))throw new IOException("MOBI text record exceeds available working memory");
            out.write(b,0,n);position=Math.addExact(position,n);}
        return out.toByteArray();
    }
    /** The backward integer occupies the end of each declared suffix.
     * The UTF-8 overlap is omitted here and checked against the following
     * normal record, not added twice to the continuous byte stream. */
    static int contentEnd(byte[] record,int flags)throws IOException{
        int end=record.length;
        for(int bit=1;bit<16;bit++)if((flags&(1<<bit))!=0){
            long size=0;int shift=0,used=0;boolean terminated=false;
            while(used<5&&end-used>0){
                int val=record[end-1-used]&255;size|=(long)(val&127)<<shift;used++;shift+=7;
                if((val&128)!=0){terminated=true;break;}
            }
            if(!terminated||size<used||size>end)throw new IOException("Invalid MOBI trailing record data");
            end-=Math.toIntExact(size);
        }
        return end;
    }
    static byte[] decompress(byte[] data,int end,int maximum)throws IOException{
        byte[] result=new byte[maximum];int n=0;
        for(int at=0;at<end;){
            int c=data[at++]&255;
            if(c>=1&&c<=8){
                if(c>end-at||c>maximum-n)throw new IOException("Invalid PalmDOC literal run");
                System.arraycopy(data,at,result,n,c);at+=c;n+=c;
            }else if(c>=128&&c<=191){
                if(at>=end)throw new IOException("Incomplete PalmDOC back-reference");
                int pair=((c&63)<<8)|(data[at++]&255),distance=pair>>>3,length=(pair&7)+3;
                if(distance<1||distance>n||length>maximum-n)throw new IOException("Invalid PalmDOC back-reference");
                for(int j=0;j<length;j++){result[n]=result[n-distance];n++;}
            }else if(c>=192){
                if(maximum-n<2)throw new IOException("PalmDOC output exceeds declared record size");
                result[n++]=32;result[n++]=(byte)(c^128);
            }else{
                if(n>=maximum)throw new IOException("PalmDOC output exceeds declared record size");
                result[n++]=(byte)c;
            }
        }
        return Arrays.copyOf(result,n);
    }
    private boolean fill()throws IOException{
        if(textDone)return false;
        if(record>records){
            if(produced!=declared||overlap.length!=0)throw new IOException("MOBI text length or terminal overlap differs");
            textDone=true;return false;
        }
        active();byte[] raw=recordBytes(record++);int end=contentEnd(raw,flags);
        byte[] nextOverlap=new byte[0];
        if((flags&1)!=0){
            if(end<1)throw new IOException("Missing MOBI overlap length");
            int count=raw[end-1]&3;
            if(count>=end)throw new IOException("Invalid MOBI overlap");
            nextOverlap=Arrays.copyOfRange(raw,end-1-count,end-1);end-=1+count;
        }
        if(compression==1){
            if(end>maximum)throw new IOException("MOBI record exceeds declared text unit");
            decoded=Arrays.copyOf(raw,end);
        }else decoded=decompress(raw,end,maximum);
        if(decoded.length<overlap.length)throw new IOException("MOBI overlap exceeds next text record");
        for(int i=0;i<overlap.length;i++)if(decoded[i]!=overlap[i])throw new IOException("MOBI overlap does not match the next record");
        overlap=nextOverlap;cursor=0;produced=Math.addExact(produced,decoded.length);
        if(produced>declared)throw new IOException("MOBI records exceed declared text length");
        return true;
    }
    @Override public int read()throws IOException{
        while(cursor>=decoded.length)if(!fill())return -1;
        return decoded[cursor++]&255;
    }
    @Override public int read(byte[] bytes,int off,int len)throws IOException{
        if(off<0||len<0||off>bytes.length-len)throw new IndexOutOfBoundsException();if(len==0)return 0;
        while(cursor>=decoded.length)if(!fill())return -1;
        int count=Math.min(len,decoded.length-cursor);System.arraycopy(decoded,cursor,bytes,off,count);cursor+=count;return count;
    }
    /** A successful decoded text EOF is not a successful source read. Drain
     * all non-text records and require the exact directory to be contained
     * within the actual original before caller seals its SHA/MD5. */
    void completeOriginal()throws IOException{
        if(originalDone)return;
        if(read()!=-1)throw new IOException("MOBI reading projection stopped before decoded EOF");
        byte[] block=new byte[65536];
        for(int n;(n=source.read(block))!=-1;){active();if(n==0)throw new IOException("Incomplete MOBI source");
            position=Math.addExact(position,n);if(expected>=0&&position>expected)throw new IOException("MOBI original exceeds expected extent");}
        if(offsets[offsets.length-1]>=position||expected>=0&&position!=expected)
            throw new IOException("MOBI original directory or extent changed");
        originalDone=true;
    }
    @Override public void close(){} // source belongs to the enclosing exact verification lease
}

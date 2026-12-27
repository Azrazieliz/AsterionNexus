package com.asterion.nexus;

import java.io.*;
import java.util.Objects;

/** Frame-exact, streaming edits of existing integer PCM recordings.
 * No external inference, resampling, source write or inferred stems. */
public final class NexusPcmEdit {
    private NexusPcmEdit(){}
    public interface Check { void run() throws IOException; }
    public static final class Format {
        public final long offset, frames;
        public final int rate, channels, bits, align;
        Format(long offset,long size,int rate,int channels,int bits,int align){
            this.offset=offset;this.frames=size/align;this.rate=rate;
            this.channels=channels;this.bits=bits;this.align=align;
        }
    }
    public static final class Plan {
        public final long first,end;
        public final int channel; // -1 retains the source channel layout
        public final double gainDb;
        public final long loopBlendFrames; // 0 preserves the original linear edit
        public Plan(long first,long end,int channel,double gainDb){
            this(first,end,channel,gainDb,0);
        }
        public Plan(long first,long end,int channel,double gainDb,long loopBlendFrames){
            this.first=first;this.end=end;this.channel=channel;this.gainDb=gainDb;this.loopBlendFrames=loopBlendFrames;
        }
    }
    public static final class Result {
        public final long frames,bytes,clipped;
        public final double peak;
        Result(long frames,long bytes,long clipped,double peak){
            this.frames=frames;this.bytes=bytes;this.clipped=clipped;this.peak=peak;
        }
    }
    private static void require(boolean valid,String why)throws IOException{
        if(!valid)throw new IOException(why);
    }
    private static long u32(RandomAccessFile f)throws IOException{
        return Integer.toUnsignedLong(Integer.reverseBytes(f.readInt()));
    }
    private static int u16(RandomAccessFile f)throws IOException{
        return Short.toUnsignedInt(Short.reverseBytes(f.readShort()));
    }
    private static String tag(RandomAccessFile f)throws IOException{
        byte[] b=new byte[4];f.readFully(b);return new String(b,java.nio.charset.StandardCharsets.US_ASCII);
    }
    public static Format inspect(RandomAccessFile f)throws IOException{
        f.seek(0);
        require("RIFF".equals(tag(f)),"Choose a RIFF PCM WAV recording");
        long boundary=8+u32(f);
        require(boundary==f.length()&&boundary>=44&&"WAVE".equals(tag(f)),"Invalid WAV extent");
        int rate=0,channels=0,bits=0,align=0;
        long offset=-1,size=-1;
        boolean fmt=false;
        while(f.getFilePointer()<boundary){
            require(boundary-f.getFilePointer()>=8,"Truncated WAV chunk");
            String id=tag(f);long n=u32(f),start=f.getFilePointer();
            long next=start+n+(n&1);
            require(next<=boundary,"Truncated WAV chunk data");
            if(id.equals("fmt ")){
                require(!fmt&&n>=16,"Invalid PCM format");
                int kind=u16(f);channels=u16(f);long hz=u32(f),byteRate=u32(f);
                align=u16(f);bits=u16(f);
                require(kind==1&&channels>0&&hz>0&&hz<=Integer.MAX_VALUE&&
                    (bits==16||bits==24||bits==32)&&align==channels*(bits/8)&&
                    byteRate==hz*align,"Unsupported PCM layout; choose integer 16-, 24- or 32-bit WAV");
                rate=(int)hz;fmt=true;
            }else if(id.equals("data")){
                require(offset<0,"Multiple WAV data chunks are not a single continuous recording");
                offset=start;size=n;
            }
            f.seek(next);
        }
        require(fmt&&offset>=0&&size>0&&size%align==0,"Missing or incomplete PCM frames");
        return new Format(offset,size,rate,channels,bits,align);
    }
    private static int channels(Format f,Plan p)throws IOException{
        require(p.first>=0&&p.end>p.first&&p.end<=f.frames&&p.channel>=-1&&p.channel<f.channels&&
            Double.isFinite(p.gainDb),"Choose a valid recording interval, channel and level");
        require(p.loopBlendFrames==0||(p.loopBlendFrames>=2&&p.loopBlendFrames<=(p.end-p.first)/2),
            "Choose at least two boundary-blend frames per side, within half the loop duration");
        require(Double.isFinite(Math.pow(10,p.gainDb/20)),"Level is outside the numerical range");
        return p.channel==-1?f.channels:1;
    }
    public static long outputBytes(Format f,Plan p)throws IOException{
        int count=channels(f,p);
        long n=(p.end-p.first)*count*(f.bits/8);
        require(n>0&&n+(n&1)<=0xffffffffL-36,"Selected interval exceeds standard WAV container capacity");
        return 44+n+(n&1);
    }
    private static void le32(DataOutputStream out,long n)throws IOException{out.writeInt(Integer.reverseBytes((int)n));}
    private static void le16(DataOutputStream out,int n)throws IOException{out.writeShort(Short.reverseBytes((short)n));}
    private static void header(DataOutputStream out,Format f,int channels,long n)throws IOException{
        int align=channels*(f.bits/8);
        out.writeBytes("RIFF");le32(out,36+n+(n&1));out.writeBytes("WAVEfmt ");le32(out,16);
        le16(out,1);le16(out,channels);le32(out,f.rate);le32(out,(long)f.rate*align);
        le16(out,align);le16(out,f.bits);out.writeBytes("data");le32(out,n);
    }
    private static long sample(byte[] b,int at,int stride){
        long v=0;for(int i=0;i<stride;i++)v|=(long)(b[at+i]&255)<<(8*i);
        long sign=1L<<(stride*8-1);return (v^sign)-sign;
    }
    public static Result edit(RandomAccessFile in,Format f,Plan p,OutputStream dest,Check check)throws IOException{
        Objects.requireNonNull(check);check.run();
        int channels=channels(f,p),stride=f.bits/8;
        long bytes=outputBytes(f,p),n=(p.end-p.first)*channels*stride;
        DataOutputStream out=new DataOutputStream(dest);
        header(out,f,channels,n);
        // A closed loop must retain its exact sample count (tempo, bars,
        // game synchronization). Establish one per-channel common boundary
        // on actual selected endpoint PCM; the same raised-cosine window
        // in every channel preserves spatial orientation. Interior samples
        // are untouched; no source frames are replayed or time-shifted.
        double[] anchor=null;
        if(p.loopBlendFrames>0){
            byte[] first=new byte[f.align],last=new byte[f.align];
            in.seek(f.offset+p.first*f.align);in.readFully(first);
            in.seek(f.offset+(p.end-1)*f.align);in.readFully(last);
            anchor=new double[channels];
            for(int c=0;c<channels;c++){
                int at=(p.channel<0?c:p.channel)*stride;
                anchor[c]=0.5*(sample(first,at,stride)+sample(last,at,stride));
            }
        }
        in.seek(f.offset+p.first*f.align);
        int blockFrames=Math.max(1,65536/f.align);
        byte[] source=new byte[blockFrames*f.align],target=new byte[blockFrames*channels*stride];
        long remaining=p.end-p.first,clipped=0,peak=0,limit=1L<<(f.bits-1);
        double gain=Math.pow(10,p.gainDb/20);
        while(remaining>0){
            check.run();
            int frames=(int)Math.min(remaining,blockFrames);
            in.readFully(source,0,frames*f.align);
            int next=0;
            for(int i=0;i<frames;i++)for(int c=0;c<channels;c++){
                int at=i*f.align+(p.channel<0?c:p.channel)*stride;
                long value=sample(source,at,stride);
                double sampleValue=value;
                if(anchor!=null){
                    long frame=(p.end-p.first)-remaining+i;
                    long distance=Math.min(frame,(p.end-p.first-1)-frame);
                    if(distance<p.loopBlendFrames){
                        double phase=(double)distance/(p.loopBlendFrames-1);
                        // Convex bounded blend, zero slope at both endpoints.
                        double originalWeight=0.5-0.5*Math.cos(Math.PI*phase);
                        sampleValue=anchor[c]+originalWeight*(value-anchor[c]);
                    }
                }
                double scaled=sampleValue*gain;
                long rounded=Math.round(scaled);
                if(rounded>=limit||rounded< -limit)clipped++;
                long edited=Math.max(-limit,Math.min(limit-1,rounded));
                peak=Math.max(peak,Math.abs(edited));
                for(int j=0;j<stride;j++)target[next++]=(byte)(edited>>(8*j));
            }
            out.write(target,0,next);remaining-=frames;
        }
        if((n&1)!=0)out.write(0);
        out.flush();check.run();
        return new Result(p.end-p.first,bytes,clipped,peak/(double)limit);
    }
}

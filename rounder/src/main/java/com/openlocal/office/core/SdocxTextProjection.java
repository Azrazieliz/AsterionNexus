package com.openlocal.office.core;

import java.io.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;

/** Read-only projection of the SAME primary kind-7 SDOCX text-flow frame
 * supported by SdocxSession. The note/manifest SHA linkage, payload digest,
 * ZIP local headers, member sizes and CRCs are all verified before returning.
 * Unlike the editing session, no attachment, note body or original package
 * is materialized in memory. This cannot edit or certify embedded objects. */
public final class SdocxTextProjection {
    private SdocxTextProjection(){}
    @FunctionalInterface public interface TextSink { void write(String text)throws IOException; }

    public static void read(SeekableZip zip,TextSink sink)throws Exception{
        for(Enumeration<? extends ZipEntry> entries=zip.entries();entries.hasMoreElements();){
            active();ZipPackage.validateName(entries.nextElement().getName());
        }
        byte[] manifest=manifest(zip);
        ZipEntry note=zip.getEntry("note.note");
        if(note==null||note.isDirectory()||note.getSize()<64)throw new IOException("Invalid SDOCX note header");
        long payload=note.getSize()-32;
        try(InputStream raw=zip.officeMember(note);
            CheckedInputStream checked=new CheckedInputStream(new BufferedInputStream(raw,64*1024),new CRC32())){
            Cursor in=new Cursor(checked,payload);
            parse(in,sink);
            in.skipTo(payload);
            byte[] calculated=in.digest.digest(),stored=new byte[32];
            readFully(checked,stored,0,stored.length);
            if(checked.read()!=-1||checked.getChecksum().getValue()!=note.getCrc())
                throw new IOException("SDOCX note size or CRC differs from the original directory");
            if(!MessageDigest.isEqual(stored,calculated))throw new IOException("SDOCX note checksum is invalid");
            if(!MessageDigest.isEqual(stored,manifest))throw new IOException("SDOCX manifest does not reference the current note checksum");
        }
    }
    private static byte[] manifest(SeekableZip zip)throws IOException{
        ZipEntry entry=zip.getEntry("pageIdInfo.dat");
        if(entry==null||entry.isDirectory()||entry.getSize()<34)throw new IOException("Invalid SDOCX manifest");
        byte[] hash=new byte[32],buffer=new byte[65536];
        try(InputStream raw=zip.officeMember(entry);
            CheckedInputStream member=new CheckedInputStream(new BufferedInputStream(raw,64*1024),new CRC32())){
            readFully(member,hash,0,hash.length);long remaining=entry.getSize()-hash.length;
            while(remaining>0){
                int n=(int)Math.min(remaining,buffer.length);readFully(member,buffer,0,n);remaining-=n;
            }
            if(member.read()!=-1||member.getChecksum().getValue()!=entry.getCrc())
                throw new IOException("SDOCX manifest size or CRC differs from the original directory");
        }
        return hash;
    }
    private static void active()throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("SDOCX reading cancelled");
    }
    private static void readFully(InputStream in,byte[] buf,int off,int n)throws IOException{
        while(n>0){active();int received=in.read(buf,off,n);if(received<=0)throw new EOFException("Truncated SDOCX binary record");off+=received;n-=received;}
    }
    private static long end(long start,long length,long bound)throws IOException{
        if(start<0||length<0||start>bound||length>bound-start)throw new IOException("Invalid SDOCX record extent");
        return start+length;
    }
    /** The digest is accumulated once over exactly the payload, never over
     * the 32-byte trailer. Skip is actual bounded read, not a seek that
     * bypasses validation. All offsets are long and checked against grammar. */
    private static final class Cursor{
        final InputStream stream;final MessageDigest digest;
        final long payload;long at;
        final byte[] scratch=new byte[65536],word=new byte[4];
        Cursor(InputStream stream,long payload)throws NoSuchAlgorithmException{
            this.stream=stream;this.payload=payload;digest=MessageDigest.getInstance("SHA-256");
        }
        void read(byte[] out,int n,long bound)throws IOException{
            end(at,n,Math.min(payload,bound));readFully(stream,out,0,n);digest.update(out,0,n);at+=n;
        }
        int u8(long bound)throws IOException{read(word,1,bound);return word[0]&255;}
        int u16(long bound)throws IOException{read(word,2,bound);return (word[0]&255)|((word[1]&255)<<8);}
        long u32(long bound)throws IOException{
            read(word,4,bound);return (word[0]&255L)|((word[1]&255L)<<8)|((word[2]&255L)<<16)|((word[3]&255L)<<24);
        }
        void skipTo(long destination)throws IOException{
            if(destination<at||destination>payload)throw new IOException("Invalid SDOCX skip extent");
            while(at<destination)read(scratch,(int)Math.min(destination-at,scratch.length),destination);
        }
        void skip(long count,long bound)throws IOException{skipTo(end(at,count,Math.min(payload,bound)));}
        void mask(long bound)throws IOException{int count=u8(bound);skip(count,bound);}
        void utf16U16(long bound)throws IOException{int units=u16(bound);if(units!=0xffff)skip((long)units*2,bound);}
    }
    private static void parse(Cursor in,TextSink sink)throws IOException{
        long p=in.payload;
        long flex=in.u32(p);in.mask(p);in.mask(p);in.skip(4,p);in.utf16U16(p);
        in.skip(4+8+8+4*5,p);
        long title=in.u32(p);in.skip(title,p);
        long bodySize=in.u32(p),bodyEnd=end(in.at,bodySize,p);
        if(flex<bodyEnd||flex>p)throw new IOException("Invalid SDOCX note offsets");
        boolean found=false;
        while(in.at<bodyEnd){
            long start=in.at,size=in.u32(bodyEnd);
            if(size<12)throw new IOException("Invalid SDOCX frame size");
            long frameEnd=end(start,size,bodyEnd);
            int kind=(short)in.u16(frameEnd);
            long flexible=in.u32(frameEnd);
            in.mask(frameEnd);
            int fieldCount=in.u8(frameEnd);boolean empty=true;
            for(int i=0;i<fieldCount;i++)if(in.u8(frameEnd)!=0)empty=false;
            long fixed=flexible==0&&empty?size:flexible;
            if(fixed<in.at-start||fixed>size)throw new IOException("Invalid SDOCX frame offset");
            if(kind==7){
                in.skipTo(end(start,fixed,frameEnd));textFrame(in,frameEnd,sink);found=true;break;
            }
            in.skipTo(frameEnd);
        }
        if(!found)throw new IOException("SDOCX note body has no text frame");
        // Preserve the established first primary text-frame semantics.
        // Other body frames and attachments are not interpreted as text.
        in.skipTo(bodyEnd);
    }
    private static void textFrame(Cursor in,long frameEnd,TextSink sink)throws IOException{
        long commonSize=in.u32(frameEnd),commonEnd=end(in.at,commonSize,frameEnd);
        long textUnits=in.u32(commonEnd),textBytes=Math.multiplyExact(textUnits,2L);
        long textEnd=end(in.at,textBytes,commonEnd);
        byte[] bytes=new byte[16384];char[] chars=new char[bytes.length/2];
        while(in.at<textEnd){
            int n=(int)Math.min(bytes.length,textEnd-in.at);
            in.read(bytes,n,textEnd);
            for(int i=0;i<n/2;i++)chars[i]=(char)((bytes[2*i]&255)|((bytes[2*i+1]&255)<<8));
            // Preserve exact code units across chunk boundaries; the common
            // reader uses surrogate-aware page intervals after verification.
            sink.write(new String(chars,0,n/2));
        }
        ranges(in,commonEnd,16,"style span");
        ranges(in,commonEnd,12,"paragraph");
        in.skip(17,commonEnd); // margins and gravity
        if(commonEnd-in.at>=2){
            int sections=in.u16(commonEnd);in.skip(Math.multiplyExact((long)sections,8L),commonEnd);
        }
        // Uninterpreted suffix/embedded-object metadata remains covered by
        // the note digest. Never execute, expose, rewrite or invent it.
        in.skipTo(commonEnd);in.skipTo(frameEnd);
    }
    private static void ranges(Cursor in,long bound,int minimum,String kind)throws IOException{
        long count=in.u32(bound);
        if(count>(bound-in.at)/(minimum+2L))throw new IOException("Invalid SDOCX "+kind+" count");
        for(long i=0;i<count;i++){
            int length=in.u16(bound);if(length<minimum)throw new IOException("Invalid SDOCX "+kind);
            in.skip(length,bound);
        }
    }
}

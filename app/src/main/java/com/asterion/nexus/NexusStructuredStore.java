package com.asterion.nexus;

import java.io.*;
import java.util.*;

/** A bounded-on-heap scratch projection. Each page is directly addressable
 * on disk; raw decoded source and fact entries are disposed with the lease.
 * No global index, original pin or cross-document cache is established. */
final class NexusStructuredStore implements Closeable {
    static final int FACTS=36, RAW=8192, LINE_STEP=256;
    private final RandomAccessFile data,index,raw,lineIndex;
    private final File directory;
    private final NexusStructuredProjection.LayoutStudy layoutStudy=new NexusStructuredProjection.LayoutStudy(Math.max(4096L,Runtime.getRuntime().freeMemory()/64));
    private long layoutFactCount=-1;
    private NexusStructuredProjection.Format layoutFormat;
    private NexusStructuredProjection.Interpretation layout;
    private long facts,chars,lines=1,lastCheck,bytesSinceCheck,notices;
    private boolean lastCR,closed;
    NexusStructuredStore(File directory)throws IOException{
        this.directory=directory;
        RandomAccessFile d=null,i=null,r=null,l=null;
        try{
            d=new RandomAccessFile(new File(directory,"facts.bin"),"rw");
            i=new RandomAccessFile(new File(directory,"pages.bin"),"rw");
            r=new RandomAccessFile(new File(directory,"source-text.bin"),"rw");
            l=new RandomAccessFile(new File(directory,"source-lines.bin"),"rw");
            l.writeLong(0L);
        }catch(IOException failure){for(RandomAccessFile f:new RandomAccessFile[]{d,i,r,l})if(f!=null)try{f.close();}catch(IOException ignored){}throw failure;}
        data=d;index=i;raw=r;lineIndex=l;
    }
    private void check(long added)throws IOException{
        if(closed||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Structured reader closed");
        bytesSinceCheck+=added;
        if(bytesSinceCheck>=1024*1024||lastCheck==0){
            bytesSinceCheck=0;lastCheck=System.nanoTime();
            long free=directory.getUsableSpace();
            if(free<=Math.max(64L<<20,free/20))throw new IOException("Insufficient private reader scratch space");
        }
    }
    // UTF-16 code units preserve even unusual escaped Unicode values. No
    // writeUTF 64-KiB hidden limit and no numeric conversion.
    private static void string(RandomAccessFile file,String value)throws IOException{
        file.writeInt(value.length());
        byte[] buffer=new byte[Math.min(Math.max(2,value.length()*2L>32768?32768:value.length()*2),32768)];
        for(int p=0;p<value.length();){
            int n=Math.min(value.length()-p,buffer.length/2);
            for(int i=0;i<n;i++){char c=value.charAt(p+i);buffer[2*i]=(byte)(c>>>8);buffer[2*i+1]=(byte)c;}
            file.write(buffer,0,n*2);p+=n;
        }
    }
    private static String string(RandomAccessFile file)throws IOException{
        int len=file.readInt();if(len<0||2L*len>file.length()-file.getFilePointer())throw new EOFException("Invalid projection field");
        char[] chars=new char[len];byte[] b=new byte[Math.min(32768,Math.max(2,len*2L>32768?32768:len*2))];
        for(int p=0;p<len;){int n=Math.min(len-p,b.length/2);file.readFully(b,0,n*2);
            for(int i=0;i<n;i++)chars[p+i]=(char)((b[2*i]&255)<<8|(b[2*i+1]&255));p+=n;}
        return new String(chars);
    }
    synchronized void append(NexusStructuredProjection.Fact fact)throws IOException{
        check(80+2L*(fact.path().length()+fact.label().length()+fact.value().length()));
        data.seek(data.length());
        if(facts%FACTS==0){index.seek(index.length());index.writeLong(data.getFilePointer());}
        string(data,fact.path());string(data,fact.label());data.writeByte(fact.kind().ordinal());string(data,fact.value());
        data.writeLong(fact.source().offset());data.writeLong(fact.source().line());data.writeLong(fact.source().column());
        data.writeInt(fact.part());data.writeBoolean(fact.last());facts++;layoutStudy.observe(fact);if(fact.kind()==NexusStructuredProjection.Kind.NOTICE)notices++;
    }
    synchronized NexusStructuredProjection.Interpretation interpretation(NexusStructuredProjection.Format format){
        if(layoutFactCount!=facts||layoutFormat!=format){layout=layoutStudy.result(format);layoutFactCount=facts;layoutFormat=format;}
        return layout;
    }
    synchronized long factCount(){return facts;}
    synchronized long notices(){return notices;}
    synchronized long rawCount(){return chars;}
    synchronized long pages(){return (facts+FACTS-1)/FACTS;}
    synchronized List<NexusStructuredProjection.Fact> page(long page)throws IOException{
        check(0);
        if(page<0||page>=pages())return List.of();
        index.seek(page*8);data.seek(index.readLong());
        int count=(int)Math.min(FACTS,facts-page*FACTS);
        ArrayList<NexusStructuredProjection.Fact> result=new ArrayList<>(count);
        for(int i=0;i<count;i++){
            String path=string(data),label=string(data);
            int kind=data.readUnsignedByte();
            if(kind>=NexusStructuredProjection.Kind.values().length)throw new IOException("Invalid projection kind");
            String value=string(data);
            NexusStructuredProjection.Position p=new NexusStructuredProjection.Position(data.readLong(),data.readLong(),data.readLong());
            result.add(new NexusStructuredProjection.Fact(path,label,NexusStructuredProjection.Kind.values()[kind],value,p,data.readInt(),data.readBoolean()));
        }
        return result;
    }
    synchronized void raw(char[] input,int start,int length)throws IOException{
        check(length*2L);
        raw.seek(chars*2);
        byte[] buffer=new byte[Math.min(65536,Math.max(2,length*2))];
        for(int p=0;p<length;){
            int n=Math.min(length-p,buffer.length/2);
            for(int i=0;i<n;i++){
                char c=input[start+p+i];long absolute=chars+p+i;
                // Record sparse line starts, resolving CR/LF via the next
                // code unit rather than normalizing the source.
                if(lastCR&&c!='\n')lineStart(absolute);
                if(c=='\n')lineStart(absolute+1);
                lastCR=c=='\r';
                buffer[2*i]=(byte)(c>>>8);buffer[2*i+1]=(byte)c;
            }
            raw.write(buffer,0,n*2);p+=n;
        }
        chars+=length;
    }
    private void lineStart(long offset)throws IOException{
        lines++;
        if((lines-1)%LINE_STEP==0){lineIndex.seek(lineIndex.length());lineIndex.writeLong(offset);}
    }
    synchronized long lineOffset(long requested)throws IOException{
        if(requested<=1)return 0;
        long block=Math.min((requested-1)/LINE_STEP,lineIndex.length()/8-1);
        lineIndex.seek(block*8);long offset=lineIndex.readLong(),line=block*LINE_STEP+1;
        raw.seek(offset*2);boolean cr=false;
        while(offset<chars&&line<requested){
            char c=raw.readChar();
            if(cr&&c!='\n'){line++;if(line>=requested)return offset;}
            if(c=='\n'){line++;if(line>=requested)return offset+1;}
            cr=c=='\r';offset++;
        }
        return offset;
    }
    synchronized String rawPage(long offset)throws IOException{
        check(0);if(offset<0||offset>=chars)return "";
        raw.seek(offset*2);
        int n=(int)Math.min(RAW,chars-offset);
        byte[] bytes=new byte[n*2];raw.readFully(bytes);
        char[] c=new char[n];
        for(int i=0;i<n;i++)c[i]=(char)((bytes[i*2]&255)<<8|(bytes[i*2+1]&255));
        // Avoid leaving a supplementary character split across forward
        // display chunks. Raw offsets still denote original UTF-16 units.
        if(offset+n<chars&&n>0&&Character.isHighSurrogate(c[n-1]))return new String(c)+raw.readChar();
        return new String(c);
    }
    /** Nominal boundaries are stable in both directions. Move a boundary
     * only past a decoded surrogate pair, so adjacent windows share the
     * same boundary without duplicating or dropping the supplementary
     * character. A previous window may be shorter at source position zero. */
    record RawWindow(long start,long end,String text){}
    private long unicodeBoundary(long offset)throws IOException{
        if(offset<=0||offset>=chars)return offset;
        raw.seek((offset-1)*2);
        char before=raw.readChar(),after=raw.readChar();
        return Character.isHighSurrogate(before)&&Character.isLowSurrogate(after)?offset+1:offset;
    }
    synchronized long rawAnchor(long offset)throws IOException{
        check(0);
        if(offset<0||offset>chars)throw new IOException("Invalid source text anchor");
        // An explicitly selected source code unit inside a supplementary
        // character opens the complete character rather than skipping it.
        return unicodeBoundary(offset)>offset?offset-1:offset;
    }
    synchronized RawWindow rawWindow(long nominalStart,long nominalEnd,boolean finished)throws IOException{
        check(0);
        if(nominalStart<0||nominalEnd<nominalStart||nominalEnd-nominalStart>RAW)
            throw new IOException("Invalid source text window");
        long start=unicodeBoundary(Math.min(nominalStart,chars));
        long end=unicodeBoundary(Math.min(nominalEnd,chars));
        if(!finished&&end==chars&&end>start){
            raw.seek((end-1)*2);
            if(Character.isHighSurrogate(raw.readChar()))end--;
        }
        if(end<start)end=start;
        raw.seek(start*2);
        int n=(int)(end-start);
        byte[] bytes=new byte[n*2];raw.readFully(bytes);
        char[] result=new char[n];
        for(int i=0;i<n;i++)result[i]=(char)((bytes[i*2]&255)<<8|(bytes[i*2+1]&255));
        return new RawWindow(start,end,new String(result));
    }
    /** Capture exactly the characters supplied to the parser, including
     * malformed syntax. Decoder failure is distinct from a parser failure. */
    Reader capture(Reader source){
        return new FilterReader(source){
            @Override public int read(char[] chars,int off,int len)throws IOException{
                int n=super.read(chars,off,len);if(n>0)raw(chars,off,n);return n;
            }
            @Override public int read()throws IOException{
                int c=super.read();if(c>=0)raw(new char[]{(char)c},0,1);return c;
            }
        };
    }
    @Override public synchronized void close()throws IOException{
        if(closed)return;closed=true;IOException error=null;
        for(RandomAccessFile f:new RandomAccessFile[]{data,index,raw,lineIndex})try{f.close();}catch(IOException failure){error=failure;}
        if(error!=null)throw error;
    }
}

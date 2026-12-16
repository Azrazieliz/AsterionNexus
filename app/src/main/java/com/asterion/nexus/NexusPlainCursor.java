package com.asterion.nexus;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.Reader;
import java.io.EOFException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.atomic.AtomicBoolean;

/** UTF-8 bytes actually emitted by the text index, never a buffered
 * decoder's file position. The Reader uses fixed UTF-16 boundaries,
 * carrying a split surrogate pair forward to the following section. */
record NexusPlainCursor(int pages,long bytes,long units) {
    private static final int PAGE=NexusBookIndex.PLAIN_PAGE;
    static final NexusPlainCursor START=new NexusPlainCursor(0,0,0);

    static final class Mismatch extends IOException {
        Mismatch(){super("Text index no longer matches the original");}
    }

    private void validate(long length)throws Mismatch{
        if(length<=0||pages<0||bytes<0||bytes>length||units<0||units>bytes||
            pages==0&&(bytes!=0||units!=0))throw new Mismatch();
        if(pages==0)return;
        long boundary=(long)pages*PAGE;
        // All nonterminal pages end exactly at the nominal boundary
        // except when the next character needs two UTF-16 units.
        if(units<=boundary-PAGE||units>boundary||bytes<length&&units<boundary-1)
            throw new Mismatch();
    }
    NexusPlainCursor advance(String body,long length)throws Mismatch{
        validate(length);
        if(pages==Integer.MAX_VALUE||body.isEmpty()||body.length()>PAGE+1||
            Character.isLowSurrogate(body.charAt(0))||Character.isHighSurrogate(body.charAt(body.length()-1)))
            throw new Mismatch();
        var after=new NexusPlainCursor(pages+1,Math.addExact(bytes,body.getBytes(StandardCharsets.UTF_8).length),
            Math.addExact(units,body.length()));
        after.validate(length);
        return after;
    }
    void requireEnd(long length)throws Mismatch{
        validate(length);
        if(bytes!=length||pages<1)throw new Mismatch();
    }

    // Detect a cursor from another source, altered boundaries, or a stale
    // previous body before skipping any bytes. This is a local recovery
    // check, not a substitute for the original's own integrity verification.
    byte[] stamp(String sha,long location,long length,String previous)throws Mismatch{
        validate(length);
        if(location<=0||pages==0||previous.isEmpty()||previous.length()>PAGE+1)throw new Mismatch();
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            digest.update(sha.getBytes(StandardCharsets.US_ASCII));
            digest.update(ByteBuffer.allocate(Long.BYTES*4+Integer.BYTES)
                .putLong(location).putLong(length).putInt(pages).putLong(bytes).putLong(units).array());
            return digest.digest(previous.getBytes(StandardCharsets.UTF_8));
        }catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    static void active(AtomicBoolean stop)throws InterruptedIOException{
        if(stop.get()||Thread.currentThread().isInterrupted())throw new InterruptedIOException("Text index stopped");
    }
    /** Verify the exact UTF-8 seam on the newly opened descriptor. A
     * seekable provider skips the prefix. A sequential stream only drains
     * bounded chunks, checking for cancellation, truncation and no progress. */
    void resume(InputStream input,String previous,AtomicBoolean stop)throws IOException{
        byte[] expected=previous.getBytes(StandardCharsets.UTF_8);
        long skip=bytes-expected.length;
        if(skip<0||expected.length==0)throw new Mismatch();
        byte[] buffer=new byte[Math.min(PAGE,expected.length)];
        while(skip>0){
            active(stop);
            long portion=input instanceof java.io.FileInputStream?skip:Math.min(skip,64L*PAGE);
            long n=input.skip(portion);
            if(n<0||n>portion)throw new Mismatch();
            if(n==0){
                n=input.read(buffer,0,(int)Math.min(buffer.length,skip));
                if(n<0)throw new EOFException("Missing text prefix");
                if(n<=0||n>skip)throw new Mismatch();
            }
            skip-=n;
        }
        for(int p=0;p<expected.length;){
            active(stop);
            int n=input.read(buffer,0,Math.min(buffer.length,expected.length-p));
            if(n<0)throw new EOFException("Missing previous text section");
            if(n<=0||n>expected.length-p)throw new Mismatch();
            for(int j=0;j<n;j++)if(buffer[j]!=expected[p++])throw new Mismatch();
        }
    }
    char carry(Reader reader,long length)throws IOException{
        validate(length);
        if(bytes==length||units==(long)pages*PAGE)return 0;
        int high=reader.read();
        if(high<0)throw new EOFException("Missing next text section");
        if(!Character.isHighSurrogate((char)high))throw new Mismatch();
        return (char)high;
    }
}

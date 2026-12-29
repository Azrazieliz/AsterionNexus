package com.asterion.nexus;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Check bounds while reading, not after BufferedReader has materialized an
 * arbitrarily long line. CRLF, CR and LF remain independent line endings. */
final class NexusMeshLines implements AutoCloseable {
    private final InputStreamReader text;
    private final char[] block=new char[8192];
    private int start,end;
    private boolean afterCR;
    NexusMeshLines(InputStream input){
        text=new InputStreamReader(input,StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
    }
    String readLine() throws IOException {
        StringBuilder value=new StringBuilder();
        // Source line, builder, split tokens, reference array, and parsed
        // face integers coexist. Leave a substantial fraction of measured
        // heap available for those lexer allocations and the retained mesh.
        long characters=Math.min(Integer.MAX_VALUE-16L,NexusMesh.previewBudget()/96L);
        if(characters<1)throw new IOException("Model text workspace is not available");
        for(;;){
            if(start==end){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Model opening cancelled");
                end=text.read(block);start=0;
                if(end<0){end=0;return value.length()==0?null:value.toString();}
                if(end==0)throw new IOException("Incomplete model text");
            }
            char next=block[start++];
            if(afterCR){afterCR=false;if(next=='\n')continue;}
            if(next=='\n'||next=='\r'){afterCR=next=='\r';return value.toString();}
            if(value.length()>=characters)throw new IOException("Model text exceeds currently available parsing workspace");
            value.append(next);
        }
    }
    @Override public void close() throws IOException {text.close();}
}

package com.asterion.nexus;

import java.io.*;

/** Resource admission for complete ordered metadata. A fixed row count
 * is not a workflow limit. A renderer with resident lists must account
 * for the actual selection/receipt; a file-backed manifest is streamed
 * instead of being restricted by Android's parcel size. */
final class NexusEpisodeResources {
    private NexusEpisodeResources(){}
    static long freeHeap(){
        Runtime vm=Runtime.getRuntime();
        return Math.max(0L,vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()));
    }
    static void requireHeap(long needed,String operation){
        if(needed<0||needed>freeHeap()/3L)
            throw new IllegalArgumentException(operation+" exceeds current phone working memory; close other work and retry");
    }
    static void rows(int count,long bytesPerRow,String operation){
        if(count<0||bytesPerRow<0)throw new IllegalArgumentException("Invalid ordered metadata extent");
        requireHeap(Math.multiplyExact((long)count,bytesPerRow),operation);
    }

    /** JSON journals remain a resident JSONObject in these existing
     * consumers. Admit their measured extent, not the historical 1/4 MiB
     * preview limits. Verify actual EOF and the immutable read extent. */
    static byte[] readReceipt(FileInputStream input,String operation)throws IOException{
        long size=input.getChannel().size();
        if(size<=0||size>Integer.MAX_VALUE)throw new IOException("Invalid "+operation+" address space");
        try{requireHeap(Math.multiplyExact(size,12L),operation);}
        catch(ArithmeticException|IllegalArgumentException e){throw new IOException(e.getMessage(),e);}
        byte[] bytes=new byte[(int)size];
        DataInputStream read=new DataInputStream(input);
        int at=0;
        while(at<bytes.length){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException(operation+" read cancelled");
            int n=read.read(bytes,at,Math.min(bytes.length-at,65536));
            if(n<=0)throw new EOFException("Incomplete "+operation);at+=n;
        }
        if(read.read()!=-1||input.getChannel().size()!=size)throw new IOException(operation+" extent changed");
        return bytes;
    }
}

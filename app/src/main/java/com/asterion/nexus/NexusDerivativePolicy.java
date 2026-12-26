package com.asterion.nexus;

import java.util.Locale;

/** Shared pure policy for image resize and representative video frame output. */
public final class NexusDerivativePolicy {
    private NexusDerivativePolicy(){}
    public static final class Size{
        public final int width,height;
        Size(int w,int h){width=w;height=h;}
    }
    public static Size fit(int width,int height,int maxSide){
        if(width<=0||height<=0||maxSide<=0)
            throw new IllegalArgumentException("Invalid media dimensions");
        double scale=Math.min(1.0,maxSide/(double)Math.max(width,height));
        return new Size(Math.max(1,(int)Math.floor(width*scale)),
            Math.max(1,(int)Math.floor(height*scale)));
    }
    public static long requiredWorkingBytes(int width,int height){
        if(width<=0||height<=0)throw new IllegalArgumentException("Invalid media dimensions");
        long bitmap=Math.multiplyExact(Math.multiplyExact((long)width,height),4L);
        if(bitmap>Integer.MAX_VALUE)throw new IllegalArgumentException("This decoded bitmap exceeds the platform's addressable buffer. Use a smaller region or tiled export.");
        return Math.multiplyExact(bitmap,3L);
    }
    public static void admitWorkingMemory(int width,int height,long maximumHeap,long usedHeap){
        long available=Math.max(0L,maximumHeap-Math.max(0L,usedHeap)-(24L<<20));
        long required=requiredWorkingBytes(width,height);
        if(required>available)throw new IllegalArgumentException("Requested resolution requires "+required+" working bytes; "+available+" available. No smaller image was substituted.");
    }
    public static String identity(String sha,String operation,int maxSide,String format,int quality,long timestampUs){
        if(sha==null||!sha.matches("[0-9a-f]{64}")||!java.util.Set.of("resize","poster","audio").contains(operation)
            ||!java.util.Set.of("png","jpg","webp","m4a").contains(format)
            ||maxSide<=0||quality<1||quality>100||timestampUs<0)
            throw new IllegalArgumentException("Invalid derivative specification");
        return ("audio".equals(operation)?"nexus-derivative-v1:":"nexus-derivative-v2:")+sha+":"+operation+":"+maxSide+":"+format+":"+quality+":"+timestampUs;
    }
    public static String name(String original,String operation,String format){
        String base=original==null?"Media":original.replaceAll("[\\p{Cntrl}/\\\\]+"," ").trim();
        int dot=base.lastIndexOf('.');
        if(dot>0)base=base.substring(0,dot);
        if(base.isBlank())base="Media";
        return base.substring(0,Math.min(180,base.length()))+" - "+operation.toLowerCase(Locale.ROOT)+"."+format;
    }
}

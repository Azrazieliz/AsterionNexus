package com.asterion.nexus;

import java.math.BigDecimal;

/** Shared pure elapsed-time and source-to-mix sample clock. No DSP or media
 * bytes; a test can independently check the Android clock against Rust. */
public final class NexusSampleClock {
    private static final long MICROS=1_000_000L;
    private NexusSampleClock(){}
    public static long parseDuration(String seconds){
        long value=new BigDecimal(seconds.trim()).movePointRight(6).longValueExact();
        if(value<=0)throw new IllegalArgumentException("Duration must be positive.");
        return value;
    }
    public static long[] elapsedEnds(int rate,int count,long micros){
        if(rate<=0||count<1||micros<=0)
            throw new IllegalArgumentException("Enter a positive duration for each section.");
        long last=Math.addExact(Math.multiplyExact(Math.multiplyExact(micros,count),rate),500_000L)/MICROS;
        if(last>0xffffffffL||last<count)throw new IllegalArgumentException("The section clock exceeds the WAV representation.");
        Runtime vm=Runtime.getRuntime();
        long bytes=Math.multiplyExact((long)count+1,Long.BYTES);
        if(bytes>(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))/4)throw new IllegalStateException("Insufficient live memory for section clock.");
        long[] ends=new long[Math.addExact(count,1)];
        for(int i=1;i<=count;i++){
            ends[i]=Math.addExact(Math.multiplyExact(Math.multiplyExact(micros,i),rate),500_000L)/MICROS;
            if(ends[i]<=ends[i-1])throw new IllegalArgumentException("A section must contain at least one sample frame.");
        }
        return ends;
    }
    /** Exact rounded absolute musical clock. A musical meter or tempo has
     * no arbitrary practical-range limit; nonempty sample intervals, actual
     * representation extent and device resources govern admission instead. */
    public static long musicalFrame(long completedBars,int rate,int bpm,int beats){
        if(completedBars<0||rate<=0||bpm<=0||beats<=0)throw new IllegalArgumentException("Check the positive musical clock.");
        long ticks=Math.multiplyExact(Math.multiplyExact(completedBars,(long)beats),60L);
        return Math.addExact(Math.multiplyExact(ticks,rate),bpm/2L)/bpm;
    }
    public static void requireClockMemory(int count){
        if(count<1)throw new IllegalArgumentException("A section clock requires a positive count.");
        Runtime vm=Runtime.getRuntime();long bytes=Math.multiplyExact((long)count,Long.BYTES);
        if(bytes>(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))/4)throw new IllegalStateException("Insufficient live memory for section clock.");
    }
    public static long startFrame(long micros,int rate){
        if(micros<0||rate<=0)throw new IllegalArgumentException("Check the track start time.");
        return Math.addExact(Math.multiplyExact(micros,rate),MICROS-1)/MICROS;
    }
    public static long durationFrames(long sourceFrames,int sourceRate,int targetRate){
        if(sourceFrames<=0||sourceRate<=0||targetRate<sourceRate)
            throw new IllegalArgumentException("Invalid source or target sample clock.");
        return Math.addExact(Math.multiplyExact(sourceFrames,targetRate),sourceRate-1L)/sourceRate;
    }
}

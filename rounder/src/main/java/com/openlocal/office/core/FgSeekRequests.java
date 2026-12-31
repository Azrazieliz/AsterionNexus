package com.openlocal.office.core;

/** Main-thread latest-destination intent. An ordinary seek burst is one
 * destination, while a confirmed decoder position remains independent. */
final class FgSeekRequests {
    private long queued=-1L;
    static long clamp(long requested,long duration){
        return Math.max(0L,duration>0L?Math.min(requested,Math.max(0L,duration-1L)):requested);
    }
    void offer(long requested,long duration){queued=clamp(requested,duration);}
    boolean pending(){return queued>=0;}
    long targetOr(long fallback){return pending()?queued:fallback;}
    long consume(){long target=queued;queued=-1L;return target;}
    void clear(){queued=-1L;}
}

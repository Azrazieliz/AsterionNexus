package com.asterion.nexus;

import java.io.IOException;
import java.util.function.LongSupplier;

/** Storage accounting for the existing lossless AVC/HEVC and AAC remux. The
 * packet window is a polling interval, not a file or sample-size limit.
 * The caller still verifies muxed tracks, packet clocks and readback. */
final class NexusEpisodePacketReserve {
    private static final long TIMING_WITNESS_BYTES=9L;
    private static final long PLAYER_US=Integer.MAX_VALUE*1000L;
    private final LongSupplier available,extent,elapsed;
    private final long receipt;
    private long payload,packets,window,until;

    NexusEpisodePacketReserve(LongSupplier available,LongSupplier extent,LongSupplier elapsed,long receipt){
        if(receipt<0)throw new IllegalArgumentException();
        this.available=available;this.extent=extent;this.elapsed=elapsed;this.receipt=receipt;
    }

    static void clock(long us)throws IOException{
        if(us<0||us>PLAYER_US)throw new IOException("The assembled video exceeds the phone's playback clock. Export it in parts.");
    }
    /** Uncut episodes have not been walked in full at planning time. The
     * rate hint avoids adding another read of every original. During the
     * actual remux the rolling guard charges the exact packet inventory. */
    static long forecast(long durationUs,double videoRate,int audioRate,boolean audio)throws IOException{
        clock(durationUs);
        double fps=Double.isFinite(videoRate)&&videoRate>0?videoRate:60.0;
        double frames=Math.ceil(durationUs*fps/1_000_000.0);
        if(!Double.isFinite(frames)||frames>Integer.MAX_VALUE)
            throw new IOException("Video rate exceeds the phone's sample index.");
        long sounds=audio?(long)Math.ceil(durationUs*(audioRate>0?(double)audioRate:48000.0)/512_000_000.0)+4L:0L;
        if(sounds>Integer.MAX_VALUE)throw new IOException("Audio rate exceeds the phone's sample index.");
        return (long)frames+1L+sounds;
    }
    static long required(long payload,long packets,long receipt){
        if(payload<0||packets<0||receipt<0)throw new IllegalArgumentException();
        // Reserve sample table and full per-packet clock witness. Their
        // actual files still reduce measured remaining free space.
        long index=Math.addExact(NexusTrackMapping.INDEX_PREFIX,
            Math.multiplyExact(packets,Math.addExact(NexusTrackMapping.PACKET_INDEX_BYTES,TIMING_WITNESS_BYTES)));
        return Math.addExact(Math.addExact(payload,index),receipt);
    }
    private static void room(long need,long available)throws IOException{
        if(need>available)throw new IOException("Packet assembly needs "+((need-1L)/(1L<<20)+1L)+
            " MiB for this step. "+(Math.max(0L,available)>>20)+" MiB free above the phone reserve.");
    }
    void preflight(long bytes,long estimatedPackets)throws IOException{
        room(required(bytes,estimatedPackets,receipt),available.getAsLong());
    }
    private void refresh(long now,long incoming)throws IOException{
        // The muxer can buffer samples before writes become visible. Keep
        // those bytes and all pending final sample tables protected.
        long buffered=Math.max(incoming,payload-extent.getAsLong());
        long need=required(buffered,packets,receipt);
        long spendable=available.getAsLong();
        room(need,spendable);
        window=Math.min(4L<<20,spendable-need);
        until=now+1000L;
    }
    void packet(long bytes,long pts,long trackIndex)throws IOException{
        clock(pts);
        if(bytes<=0||trackIndex<0||trackIndex>=Integer.MAX_VALUE)
            throw new IOException("Packet exceeds the phone's sample index.");
        long debit=Math.addExact(bytes,Math.addExact(NexusTrackMapping.PACKET_INDEX_BYTES,TIMING_WITNESS_BYTES));
        payload=Math.addExact(payload,bytes);
        packets=Math.addExact(packets,1L);
        long now=elapsed.getAsLong();
        if(debit>window||now>=until)refresh(now,bytes);else window-=debit;
    }
    void finish(long durationUs)throws IOException{
        clock(durationUs);
        refresh(elapsed.getAsLong(),0L);
    }
}

package com.asterion.nexus;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Exact packet hashes do not cover presentation times. Keep only first
 * and last packet ordinals per retained span and compare those clocks on
 * the existing readback pass, including video random-access flags. */
final class NexusEpisodePacketClock {
    private record Mark(long packet, long pts, boolean sync) {}
    private final List<List<Mark>> edges = List.of(new ArrayList<>(),new ArrayList<>());
    private final int[] position = new int[2];
    private final NexusEpisodePacketClock target;
    NexusEpisodePacketClock() { target=null; }
    NexusEpisodePacketClock(NexusEpisodePacketClock target) { this.target=target; }

    void observe(int track,long packet,long pts,boolean sync,boolean first) throws IOException {
        if(pts<0 || packet<0)throw new IOException("Invalid assembly sample clock");
        if(target==null) {
            if(first)edges.get(track).add(new Mark(packet,pts,sync));
            // Reuse primitive tail storage on the packet hot path.
            lastPacket[track]=packet;lastTime[track]=pts;lastSync[track]=sync;
            return;
        }
        List<Mark> expected=target.edges.get(track);
        if(position[track]>=expected.size())return;
        Mark next=expected.get(position[track]);
        if(packet<next.packet)return;
        // A millisecond of track-timescale rounding is not a dropped frame.
        if(packet!=next.packet || Math.abs(pts-next.pts)>1000 || track==0 && sync!=next.sync)
            throw new IOException("Reopened episode boundary timestamp or keyframe differs");
        position[track]++;
    }
    private final long[] lastPacket={-1,-1},lastTime={-1,-1};
    private final boolean[] lastSync=new boolean[2];

    void endSpan() {
        if(target!=null)return;
        for(int k=0;k<2;k++) {
            List<Mark> marks=edges.get(k);
            if(!marks.isEmpty() && lastPacket[k]>marks.get(marks.size()-1).packet)
                marks.add(new Mark(lastPacket[k],lastTime[k],lastSync[k]));
        }
    }

    void requireComplete() throws IOException {
        if(target==null)throw new IOException("Missing packet boundary reference");
        for(int k=0;k<2;k++)if(position[k]!=target.edges.get(k).size())
            throw new IOException("Output did not reach all retained episode boundaries");
    }
}

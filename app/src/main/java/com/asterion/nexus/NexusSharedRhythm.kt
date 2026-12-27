package com.asterion.nexus

/** Match only independently authored musical layers whose exact tempo is
 * already equal, never infer a tempo from an elapsed effect or rewrite an
 * owner-selected placement. */
internal object NexusSharedRhythm{
    data class Track(val startUs:Long,val bpm:Int?){
        init{require(startUs>=0&&(bpm==null||bpm in 30..300))}
    }
    fun origins(tracks:List<Track>,rate:Int,enabled:Boolean):List<Long?>{
        require(rate>0)
        if(!enabled)return tracks.map{null}
        val compatible=tracks.indices.filter{tracks[it].bpm!=null}
            .groupBy{tracks[it].bpm}.filterValues{it.size>=2}.values.flatten().toSet()
        return tracks.mapIndexed{i,track->if(i in compatible)NexusSampleClock.startFrame(track.startUs,rate)else null}
    }
}

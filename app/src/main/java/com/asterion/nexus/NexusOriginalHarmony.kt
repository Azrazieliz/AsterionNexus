package com.asterion.nexus

import kotlin.math.*

/** Lower vocal countervoice for a selected, already original authored score.
 * This is an independent generic voice-leading solver, not a protected-work
 * transcription or a learned musical quality claim. E06 renders its distinct
 * pitch controls through its acquired singing path; no waveform is reused. */
internal object NexusOriginalHarmony{
    const val LEGACY_POLICY="nexus.original-singing-countervoice/1"
    const val POLICY="nexus.original-singing-countervoice/2"
    data class Note(val hz:Double,val samples:Long)
    private val intervals=intArrayOf(3,4,5,7,8,9,12)
    private val major=setOf(0,2,4,5,7,9,11)
    private val minor=setOf(0,2,3,5,7,8,10)
    private fun pc(note:Int)=Math.floorMod(note,12)
    private fun pitch(hz:Double)=69.0+12.0*log2(hz/440.0)
    private fun frequency(note:Double)=440.0*2.0.pow((note-69.0)/12.0)
    fun lower(notes:List<Note>,check:()->Unit={}):List<Double>{
        require(notes.isNotEmpty()&&notes.all{it.hz.isFinite()&&it.hz>0&&it.samples>0})
        val lead=notes.map{pitch(it.hz)}
        val weights=DoubleArray(12)
        for(i in notes.indices){if(i%1024==0)check();weights[pc(lead[i].roundToInt())]+=notes[i].samples.toDouble()}
        // The original supplied score, not a source recording or known song,
        // supplies a soft diatonic hypothesis. Chromatic scores retain their
        // own pitch choices instead of being forced into a guessed key.
        val possible=(0..11).flatMap{root->listOf(major,minor).map{scale->scale.map{pc(it+root)}.toSet()}}
        val key=possible.maxBy{scale->scale.sumOf{weights[it]}}.takeIf{scale->scale.sumOf{weights[it]}>=weights.sum()*0.82}
        val count=intervals.size
        val back=Array(notes.size){IntArray(count){-1}}
        var previous=DoubleArray(count)
        fun local(i:Int,k:Int):Double{
            val interval=intervals[k]
            val candidate=lead[i]-interval
            if(frequency(candidate)<1.0)return Double.POSITIVE_INFINITY
            val consonance=when(interval){3,4,8,9->0.0;7->0.45;5->0.8;else->1.1}
            return consonance+if(key!=null&&pc(candidate.roundToInt()) !in key)1.5 else 0.0
        }
        for(k in 0 until count)previous[k]=local(0,k)
        for(i in 1 until notes.size){
            if(i%128==0)check()
            val next=DoubleArray(count){Double.POSITIVE_INFINITY}
            val melodyMotion=lead[i]-lead[i-1]
            for(k in 0 until count){
                val value=lead[i]-intervals[k]
                val localCost=local(i,k)
                for(j in 0 until count){
                    val motion=value-(lead[i-1]-intervals[j])
                    val sameDirection=abs(melodyMotion)>0.1&&abs(motion)>0.1&&melodyMotion*motion>0
                    val perfect=(intervals[k]==7||intervals[k]==12)&&(intervals[j]==7||intervals[j]==12)
                    // Prefer a smooth independent lower voice; strongly
                    // discourage exposed parallel perfect intervals and a
                    // mere fixed-interval copy of every moving lead note.
                    val edge=0.13*abs(motion)+0.08*max(0.0,abs(motion)-5.0).pow(2)+
                        (if(sameDirection&&perfect)2.0 else 0.0)+(if(sameDirection&&j==k)0.45 else 0.0)
                    val cost=previous[j]+edge+localCost
                    if(cost<next[k]){next[k]=cost;back[i][k]=j}
                }
            }
            previous=next
        }
        require(previous.any{it.isFinite()}){"No lower pitch fits the selected original score clock."}
        val result=DoubleArray(notes.size)
        var state=previous.indices.minBy{previous[it]}
        for(i in notes.indices.reversed()){
            result[i]=frequency(lead[i]-intervals[state]);if(i>0)state=back[i][state]
        }
        return result.toList()
    }
}

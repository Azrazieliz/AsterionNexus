package com.asterion.nexus

/**
 * A return of the acquired acoustic gesture, not a reused recording, melody,
 * score or a claim of music-theory competence. Exact textual repetitions
 * retain their previous source. For an automatically authored direction,
 * two different sections may nevertheless share a transition role while
 * differing in overall level or timbral/stereo colour.
 */
internal object NexusSoundOriginalReturn {
    const val POLICY="asterion.sound-original-varied-acoustic-return/1"
    private val dynamics=setOf("rising dynamics","falling dynamics","steady dynamics")
    private val accents=setOf("frequent level rises","occasional level rises")
    private data class Gesture(val dynamic:String,val accent:String)
    private fun gesture(goal:String):Gesture? {
        val fields=goal.split(", ")
        if(fields.firstOrNull()!="Sound"||fields.size<3||fields[2] !in dynamics)return null
        val accent=fields.filter{it in accents}.singleOrNull()?:return null
        return Gesture(fields[2],accent)
    }
    fun sources(goals:List<String>,ends:LongArray,exact:List<Int>,macro:Long):List<Int>{
        require(goals.size==ends.size&&exact.size==goals.size&&macro>0)
        fun extent(i:Int)=ends[i]-(if(i==0)0L else ends[i-1])
        val shapes=goals.map(::gesture)
        // The finite acquired gesture vocabulary is small. Keep only the
        // earliest two distinct lexical goals for each gesture; one is
        // necessarily different from any current goal if a variant exists.
        val first=HashMap<Gesture,MutableList<Int>>()
        val latest=HashMap<Gesture,Int>()
        return exact.mapIndexed { i, original ->
            val target=shapes[i]
            var source=original
            if(original<0&&target!=null&&extent(i)>=macro){
                val contrast=latest.entries.filter{it.key!=target}.maxOfOrNull{it.value}?:-1
                source=first[target]?.firstOrNull{earlier->
                    goals[earlier]!=goals[i]&&earlier<contrast
                }?:original
            }
            if(target!=null){
                latest[target]=i
                if(extent(i)>=macro){
                    val candidates=first.getOrPut(target){mutableListOf()}
                    if(candidates.size<2&&candidates.none{goals[it]==goals[i]})candidates.add(i)
                }
            }
            source
        }
    }
}

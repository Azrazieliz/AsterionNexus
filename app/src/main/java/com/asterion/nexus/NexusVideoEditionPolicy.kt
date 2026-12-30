package com.asterion.nexus

/** Selection applies only within a publisher-attested alternate encoding
 * group. Neither matching titles nor similar dimensions prove equivalence. */
internal object NexusVideoEditionPolicy {
    enum class Edition { UNCENSORED, CENSORED, UNKNOWN }
    data class Rendition(val width:Int?,val height:Int?,val bitrate:Long?,val edition:Edition) {
        val shortEdge: Int? get()=if(width!=null&&height!=null)minOf(width,height) else height
        val pixels:Long get()=if(width!=null&&height!=null)width.toLong()*height else 0
    }

    fun declaration(raw:String?):Edition = when(raw?.trim()?.lowercase(java.util.Locale.ROOT)){
        "uncensored","unmasked"->Edition.UNCENSORED
        "censored","masked"->Edition.CENSORED
        else->Edition.UNKNOWN
    }

    fun choose(alternates:List<Rendition>):Int? {
        val order=compareBy<Int>{alternates[it].shortEdge?:0}
            .thenBy{alternates[it].pixels}.thenBy{alternates[it].bitrate?:0L}.thenBy{-it}
        fun best(edition:Edition)=alternates.indices.filter{alternates[it].edition==edition}.maxWithOrNull(order)
        val uncensored=best(Edition.UNCENSORED)
        val censored=best(Edition.CENSORED)
        if(uncensored!=null){
            val u=alternates[uncensored].shortEdge
            val v=censored?.let{alternates[it].shortEdge}
            return if(u!=null&&u<720&&v!=null&&v>u)censored else uncensored
        }
        // Unspecified edition does not assert either censorship state.
        return alternates.indices.maxWithOrNull(order)
    }

    /** Standalone short works qualify via actual completeness, not duration.
     * An explicitly incomplete piece remains excluded even when playable. */
    fun workKind(raw:String?):String= when(val value=raw?.substringAfterLast('/')?.lowercase(java.util.Locale.ROOT)){
        "excerpt","clip","sample","preview","trailer"->value
        "original","full","complete","standalone","release","episode","short","short-film","complete-short","standalone-short"->"original"
        else->"unknown"
    }
}

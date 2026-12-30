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

    /** Publisher IDs must be globally scoped stable work URIs rather than
     * unrelated sites' coincident local numeric identifiers. Still only a
     * comparison candidate: actual full decoded equivalence is required. */
    fun globalWorkIdentity(raw:String):String?{
        val value=runCatching{java.net.URI(raw.trim()).normalize()}.getOrNull()?:return null
        if(value.scheme!="https"||value.host.isNullOrBlank()||value.rawUserInfo!=null||
            value.rawQuery!=null||value.rawFragment!=null||value.rawPath.isNullOrBlank()||value.rawPath=="/")return null
        return "https://"+value.host.lowercase(java.util.Locale.ROOT)+(if(value.port in setOf(-1,443))"" else ":"+value.port)+value.rawPath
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

    /** Actual publisher membership and primary extent provide a route
     * independent of genre labels and human-authored "complete" markers. */
    fun observedPrimary(completeInventory:Boolean,primaryCount:Int,authoritativeMembership:Boolean,
                        durationSeconds:Double?,exactExtent:Boolean,role:String?):Boolean =
        completeInventory&&primaryCount==1&&authoritativeMembership&&exactExtent&&
            durationSeconds!=null&&durationSeconds.isFinite()&&durationSeconds>0&&
            workKind(role) !in setOf("excerpt","clip","sample","preview","trailer")

    fun durationMatches(expectedSeconds:Double,actualMillis:Long):Boolean{
        if(expectedSeconds<=0||!expectedSeconds.isFinite()||actualMillis<=0)return false
        // Allow coarse publisher rounding; very short productions receive
        // proportionately tighter tolerance instead of a fixed two seconds.
        val tolerance=minOf(500.0,maxOf(20.0,expectedSeconds*50.0))
        return kotlin.math.abs(expectedSeconds*1000.0-actualMillis)<=tolerance
    }

    /** Standalone short works qualify via actual completeness, not duration.
     * An explicitly incomplete piece remains excluded even when playable. */
    fun workKind(raw:String?):String= when(val value=raw?.substringAfterLast('/')?.lowercase(java.util.Locale.ROOT)){
        "excerpt","clip","sample","preview","trailer"->value
        "original","full","complete","standalone","release","episode","short","short-film","complete-short","standalone-short"->"original"
        else->"unknown"
    }
}

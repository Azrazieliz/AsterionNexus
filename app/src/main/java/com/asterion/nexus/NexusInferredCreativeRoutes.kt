package com.asterion.nexus

/** An acquired producer and optional acquired Writing ideator are distinct
 * execution dependencies. The inferred direction remains evidence, not an
 * owner-authored script. A route candidate is not proof of output quality or
 * even of a feasible native plan for this particular objective. */
internal object NexusInferredCreativeRoutes {
    data class Pairing(val producer:String,val ideation:String)
    /** Visual specialists can formulate their own production direction.
     * E05 retains the optional verbal/vocal route first when available, then
     * independent acoustic development. E06 and E07 are not falsely given a
     * semantic-language-independent path when their actual operations need
     * one. No guessed unavailable edition appears here. */
    fun ordered(profile:String,producer:String,writing:String?,specialistSupported:Boolean):List<Pairing> {
        require(producer.isNotBlank()&&(writing==null||writing.isNotBlank()))
        val direct=if(specialistSupported)Pairing(producer,"")else null
        val written=writing?.let{Pairing(producer,it)}
        return (if(profile=="E05")listOfNotNull(written,direct)else listOfNotNull(direct,written)).distinct()
    }
    fun admissible(routes:List<Pairing>,rejected:(Pairing)->Boolean,required:Pairing?=null):List<Pairing> =
        routes.filter{(required==null||it==required)&&!rejected(it)}
}

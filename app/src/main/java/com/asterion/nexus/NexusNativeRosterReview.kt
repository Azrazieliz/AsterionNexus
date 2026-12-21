package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Metadata readback for the explicit start confirmation. Native evidence
 * isolation, teaching authority and independent scoring remain mandatory. */
internal object NexusNativeRosterReview {
    data class Review(val grantPin:String,val pin:String,val construction:Long,val development:Long,val sealed:Long){
        fun summary()=JSONObject().put("construction",construction).put("development",development).put("sealed",sealed)
        fun requireSame(current:Review){
            require(this==current){"The reviewed source populations changed. Review the saved setup again."}
        }
    }

    fun projection(grantPin:String,admissions:List<NexusCorpusPartition.Admission>):Review {
        val p=NexusCorpusProtocol
        val roles=setOf("construction","development","sealed")
        require(p.sha.matches(grantPin)&&admissions.map{it.role}.toSet()==roles&&
            admissions.all{it.count>0L}&&admissions.groupBy{it.role to it.name}.values.all{it.size==1})
        // Two approved recipes can bind the same admitted bank. Avoid
        // counting its locations twice; different banks are not deduped by
        // guessed content identity or promoted to whole-Library coverage.
        fun count(role:String)=admissions.filter{it.role==role}
            .distinctBy{listOf(it.inventory,it.snapshot,it.revision,it.digest)}
            .fold(0L){total,a->Math.addExact(total,a.count)}
        val values=admissions.sortedWith(compareBy({it.role},{it.name})).map{it.json()}
        val pin=p.digest(JSONObject().put("schema","nexus-reviewed-native-roster/1")
            .put("grant",grantPin).put("admissions",JSONArray(values)))
        return Review(grantPin,pin,count("construction"),count("development"),count("sealed"))
    }
}

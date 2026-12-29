package com.asterion.nexus

import org.json.JSONObject
import java.util.UUID

/** Narrow cross-app preference protocol, separate from raw Library grants.
 * No caller-supplied path, query language, media bytes or arbitrary execution.
 * The signed companion remains responsible for confirming the real owner's
 * intent, including quoted/hypothetical statements, before posting a change. */
internal object NexusPreferencePeerContract {
    const val SCHEMA="asterion.control.preference/1"
    const val SNAPSHOT="asterion.control.preference.v1.snapshot"
    const val EVIDENCE="asterion.control.preference.v1.evidence"
    const val STATEMENT="asterion.control.preference.v1.statement"
    const val RETRACT="asterion.control.preference.v1.retract"
    const val CALIBRATION="asterion.control.preference.v1.calibration"
    const val CALIBRATION_RECEIPT="asterion.control.preference.v1.calibration_receipt"
    const val OBJECTIVE_QUERY="asterion.control.preference.v1.objective_query"
    const val OBJECTIVE_MUTATE="asterion.control.preference.v1.objective_mutate"
    const val MAINTENANCE_QUERY="asterion.control.preference.v1.maintenance_query"
    const val IMPROVEMENT_QUERY="asterion.control.preference.v1.improvement_query"
    const val COMPARISON="asterion.control.preference.v1.comparison"
    val operations=setOf(SNAPSHOT,EVIDENCE,STATEMENT,RETRACT,CALIBRATION,CALIBRATION_RECEIPT,OBJECTIVE_QUERY,OBJECTIVE_MUTATE,MAINTENANCE_QUERY,IMPROVEMENT_QUERY,COMPARISON)
    private const val REQUEST_BYTES=32*1024
    const val RESPONSE_BYTES=96*1024
    private fun keys(row:JSONObject)=row.keys().asSequence().toSet()
    private fun expect(row:JSONObject,required:Set<String>,optional:Set<String> = emptySet()){
        require(keys(row).containsAll(required)&&keys(row).all{it in required||it in optional})
    }
    private fun text(row:JSONObject,k:String,max:Int):String{
        val v=row.get(k);require(v is String&&v.isNotBlank()&&v.length<=max&&v.none{it.code<32});return v
    }
    private fun integer(row:JSONObject,k:String,min:Long,max:Long):Long{
        val v=row.get(k);require(v is Int||v is Long);return (v as Number).toLong().also{require(it in min..max)}
    }
    private fun context(row:JSONObject):Map<String,String>{
        if(!row.has("context"))return emptyMap()
        val o=row.getJSONObject("context");require(o.length()<=16)
        return keys(o).associateWith{key->require(key.isNotBlank()&&key.length<=80&&key.none{it.code<32});text(o,key,512)}
    }
    data class Scope(val domain:String,val context:Map<String,String>,val offset:Int,val limit:Int)
    data class EvidenceRequest(val scope:Scope,val ids:List<String>?)
    data class Statement(val eventId:String,val scope:Scope,val role:String,val key:String,val value:String,val score:Int,val observedAt:Long,val expected:Long)
    data class Retraction(val eventId:String,val expected:Long)
    data class Comparison(val eventId:String,val scope:Scope,val preferred:String,val other:String,val observedAt:Long,val expected:Long)
    data class ImprovementQuery(val profile:String,val offset:Int,val limit:Int)
    data class Receipt(val candidateId:String,val scope:Scope,val disposition:String,val revision:Long)
    fun parse(raw:String):JSONObject{
        require(raw.toByteArray(Charsets.UTF_8).size in 1..REQUEST_BYTES)
        return JSONObject(raw).also{require(it.getString("schema")==SCHEMA)}
    }
    private fun scope(row:JSONObject,paged:Boolean):Scope=Scope(text(row,"domain",100),context(row),
        if(paged&&row.has("offset"))integer(row,"offset",0,(Int.MAX_VALUE-100).toLong()).toInt() else 0,
        if(paged&&row.has("limit"))integer(row,"limit",1,50).toInt() else 20)
    fun read(row:JSONObject):Scope{
        expect(row,setOf("schema","domain"),setOf("context","offset","limit"));return scope(row,true)
    }
    fun evidence(row:JSONObject):EvidenceRequest{
        if(!row.has("evidenceIds"))return EvidenceRequest(read(row),null)
        expect(row,setOf("schema","domain","evidenceIds"),setOf("context"))
        val ids=row.getJSONArray("evidenceIds");require(ids.length() in 1..50)
        val exact=(0 until ids.length()).map{i->
            val id=ids.get(i);require(id is String&&id.isNotBlank()&&id.length<=256&&id.none{it.code<32});id
        }
        require(exact.distinct().size==exact.size)
        return EvidenceRequest(scope(row,false),exact)
    }
    private fun id(row:JSONObject):String=text(row,"eventId",36).also{require(UUID.fromString(it).toString()==it)}
    private fun owner(row:JSONObject){require(row.get("ownerConfirmed")==true)}
    fun statement(row:JSONObject,now:Long):Statement{
        expect(row,setOf("schema","domain","eventId","ownerConfirmed","facet","score","observedAt","expectedRevision"),setOf("context"))
        owner(row);val f=row.getJSONObject("facet");expect(f,setOf("role","key","value"))
        return Statement(id(row),scope(row,false),text(f,"role",100),text(f,"key",150),text(f,"value",512),
            integer(row,"score",0,100).toInt(),integer(row,"observedAt",1,Math.addExact(now,300_000)),integer(row,"expectedRevision",0,Long.MAX_VALUE))
    }
    fun retract(row:JSONObject):Retraction{
        expect(row,setOf("schema","eventId","ownerConfirmed","expectedRevision"));owner(row)
        return Retraction(id(row),integer(row,"expectedRevision",0,Long.MAX_VALUE))
    }
    fun comparison(row:JSONObject,now:Long):Comparison{
        expect(row,setOf("schema","domain","eventId","ownerConfirmed","preferredEventId","otherEventId","observedAt","expectedRevision"),setOf("context"))
        owner(row)
        val first=text(row,"preferredEventId",256);val second=text(row,"otherEventId",256);require(first!=second)
        return Comparison(id(row),scope(row,false),first,second,integer(row,"observedAt",1,Math.addExact(now,300_000)),integer(row,"expectedRevision",0,Long.MAX_VALUE))
    }
    fun improvement(row:JSONObject):ImprovementQuery{
        expect(row,setOf("schema","profile"),setOf("offset","limit"))
        val profile=text(row,"profile",3).also{require(it.matches(Regex("E0[1-9]")))}
        return ImprovementQuery(profile,if(row.has("offset"))integer(row,"offset",0,(Int.MAX_VALUE-50).toLong()).toInt()else 0,
            if(row.has("limit"))integer(row,"limit",1,50).toInt()else 20)
    }
    fun receipt(row:JSONObject):Receipt{
        expect(row,setOf("schema","candidateId","domain","disposition","revision"),setOf("context"))
        val id=text(row,"candidateId",200)
        val result=text(row,"disposition",20).also{require(it in setOf("presented","dismissed","skipped"))}
        return Receipt(id,scope(row,false),result,integer(row,"revision",0,Long.MAX_VALUE))
    }
}

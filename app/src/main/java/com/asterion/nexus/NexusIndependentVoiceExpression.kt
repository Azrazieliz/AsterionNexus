package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ln

/** Independent Voice can develop a new nonverbal expressive sequence from
 * its acquired, source-bound event vocabulary. It never treats a phone label
 * as a semantic sentence or claims acquired wording. Every admitted phrase
 * is sent through the real native acoustic producer. */
internal object NexusIndependentVoiceExpression {
    const val SCHEMA="nexus.original-acquired-expression/2"
    private val p=NexusCorpusProtocol
    data class History(val phones:List<Int>,val finished:Boolean)
    fun phones(value:JSONObject):List<Int>{
        if(value.getString("schema")=="nexus.original-acquired-expression/1")return listOf(value.getInt("phone"))
        require(value.getString("schema")==SCHEMA)
        val rows=value.getJSONArray("phones")
        return (0 until rows.length()).map(rows::getInt).also{require(it.size>1&&it.all{number->number>0})}
    }
    fun script(inventory:NexusVoiceInventory.Snapshot,ids:List<Int>):String{
        require(ids.isNotEmpty())
        val roster=inventory.phones.filter{it.event!=null}.associateBy{it.id}
        return ids.joinToString("\n"){id->
            val phone=checkNotNull(roster[id]){"No acquired native expression for this phone"}
            NexusVoiceScore.line(inventory,checkNotNull(phone.event).label,listOf(NexusVoiceScore.Pick(phone,null,null)),false)
        }.also(NexusVoiceScript::admit)
    }
    /** Explore unfinished vocabulary first, then an untried transition from
     * an actually completed earlier sequence. Keep all previously tried
     * exact sequences, count measured source duration relationships, and
     * avoid repeatedly publishing the same single-event performance. There
     * is no fixed length or iteration quota; the real WAV/resource contract
     * remains the final admission boundary. */
    fun select(inventory:NexusVoiceInventory.Snapshot,history:List<History>,seed:String,check:()->Unit={}):List<Int>?{
        val events=inventory.phones.filter{phone->
            check();phone.event!=null&&runCatching{
                NexusVoiceScore.line(inventory,checkNotNull(phone.event).label,listOf(NexusVoiceScore.Pick(phone,null,null)),false)
            }.isSuccess
        }.associateBy{it.id}
        if(events.isEmpty())return null
        val used=hashSetOf<List<Int>>()
        val transitions=hashMapOf<Pair<Int,Int>,Long>()
        val counts=hashMapOf<Int,Long>()
        for(prior in history){
            check();if(prior.phones.isEmpty()||prior.phones.any{it !in events})continue
            if(!used.add(prior.phones))continue
            for(id in prior.phones)counts[id]=Math.addExact(counts[id]?:0L,1L)
            for(i in 1 until prior.phones.size){
                val edge=prior.phones[i-1] to prior.phones[i]
                transitions[edge]=Math.addExact(transitions[edge]?:0L,1L)
            }
        }
        val single=events.keys.filter{listOf(it) !in used}.minByOrNull{p.digest("$seed/$it")}
        if(single!=null)return listOf(single)
        // Repeating the only acquired event is not a new composition.
        if(events.size<2)return null
        var length=Int.MAX_VALUE
        var best:List<Int>?=null
        var bestEdge=Long.MAX_VALUE
        var bestCount=Long.MAX_VALUE
        var bestDuration=Double.POSITIVE_INFINITY
        var bestSeed=""
        for(prior in history){
            check()
            if(!prior.finished||prior.phones.isEmpty()||prior.phones.any{it !in events}||prior.phones.size>length)continue
            val last=prior.phones.last()
            val a=checkNotNull(events[last]?.event)
            for((id,phone)in events){
                check();if(id==last)continue
                val candidate=prior.phones+id
                if(candidate in used)continue
                val b=checkNotNull(phone.event)
                val edge=transitions[last to id]?:0L
                val count=counts[id]?:0L
                val duration=abs(ln((a.end-a.start).toDouble()/(b.end-b.start).toDouble()))
                val tie=p.digest(seed+"/"+candidate.joinToString(","))
                val better=prior.phones.size<length||edge<bestEdge||
                    edge==bestEdge&&(count<bestCount||count==bestCount&&(duration<bestDuration||duration==bestDuration&&tie<bestSeed))
                if(better){length=prior.phones.size;best=candidate;bestEdge=edge;bestCount=count;bestDuration=duration;bestSeed=tie}
            }
        }
        return best
    }
    /** The actual native timing, not a label or requested phonetic ID,
     * proves that the selected acquired event really reached this phrase. */
    fun verifyPhrase(row:JSONObject,id:Int){
        val timing=row.getJSONObject("timeline")
        val end=timing.getInt("end")
        val segments=timing.getJSONArray("segments")
        require(end>0&&segments.length()==1)
        val segment=segments.getJSONObject(0)
        require(segment.getInt("phone")==id&&segment.getInt("start")==0&&segment.getInt("end")==end)
    }
    fun verifyRetained(row:JSONObject,ids:List<Int>){
        require(p.canonical(row.getJSONArray("originalExpressionPhones"))==p.canonical(JSONArray(ids)))
        val timeline=row.getJSONObject("phraseTimeline")
        require(row.getString("originalExpressionTimelineDigest")==p.digest(timeline))
    }
}

package com.asterion.nexus

import java.math.BigInteger
import org.json.JSONArray
import org.json.JSONObject

/** Independent exact arithmetic for a held authored Artist era's source
 * support. No score, audio, singer identity, or producer quality is inferred.
 * Both the scalar extent and every source-bearing witness must agree with the
 * actual signed instrument declarations used by the operation. */
internal object NexusCreatorArtistExtent {
    private val p=NexusCorpusProtocol
    @ConsistentCopyVisibility internal data class Rational private constructor(val n:BigInteger,val d:BigInteger):Comparable<Rational>{
        override fun compareTo(other:Rational)=(n*other.d).compareTo(other.n*d)
        operator fun plus(other:Rational)=of(n*other.d+other.n*d,d*other.d)
        companion object{
            fun of(n:BigInteger,d:BigInteger):Rational{
                require(n.signum()>=0&&d.signum()>0)
                val g=n.gcd(d);return Rational(n/g,d/g)
            }
            fun integer(v:Any?)=BigInteger(v.toString())
            fun read(v:Any?):Rational=when(v){
                is JSONObject->of(integer(v.get("numerator")),integer(v.get("denominator")))
                is JSONArray->of(integer(v.get(0)),integer(v.get(1)))
                is Number->{
                    // Match exact binary64 authored seconds, rather than
                    // converting through decimal rounded milliseconds.
                    val x=v.toDouble();require(x.isFinite()&&x>=0.0)
                    if(x==0.0)of(BigInteger.ZERO,BigInteger.ONE)else{
                        val bits=x.toRawBits()
                        val e=((bits ushr 52) and 2047L).toInt()
                        val significand=(bits and ((1L shl 52)-1L)) or if(e==0)0L else (1L shl 52)
                        val shift=(if(e==0)1 else e)-1023-52
                        val n=BigInteger.valueOf(significand)
                        if(shift>=0)of(n.shiftLeft(shift),BigInteger.ONE)else of(n,BigInteger.ONE.shiftLeft(-shift))
                    }
                }
                else->error("Unsupported authored duration")
            }
        }
    }
    private fun rows(v:Any?):List<Pair<String,JSONObject>> = when(v){
        is JSONObject->v.keys().asSequence().sorted().map{it to v.getJSONObject(it)}.toList()
        is JSONArray->(0 until v.length()).map{v.getJSONObject(it).let{row->row.getString("id") to row}}
        else->emptyList()
    }
    private fun hasEvidence(v:Any?)=when(v){
        null,JSONObject.NULL->false
        is JSONObject->v.length()>0
        is JSONArray->v.length()>0
        is String->v.isNotBlank()
        else->false
    }
    private data class Component(val instrument:String,val articulation:String?,val bound:JSONObject?,
        val tail:Rational?,val delay:Rational?,val evidence:Any?)
    private fun components(era:JSONObject):Pair<Rational,List<Component>>?=runCatching{
        val instruments=rows(era.getJSONObject("arrangement").get("instruments"))
        if(instruments.isEmpty())return null
        var max=Rational.of(BigInteger.ZERO,BigInteger.ONE)
        val expected=mutableListOf<Component>()
        for((id,instrument) in instruments){
            val models=rows(instrument.opt("articulationModels"))
            if(models.isNotEmpty()){
                for((name,model) in models){
                    val tail=Rational.read(model.get("tailSeconds"))
                    val channels=model.getJSONArray("channels")
                    if(channels.length()==0||!hasEvidence(model.opt("evidence")))return null
                    val delay=(0 until channels.length()).maxOf{Rational.read(channels.getJSONObject(it).get("delaySeconds"))}
                    max=maxOf(max,tail+delay)
                    expected+=Component(id,name,null,tail,delay,model.get("evidence"))
                }
            }else{
                val boundary=instrument.optJSONObject("sourceBoundary")?:return null
                if(boundary.optString("operation")!="artist.articulate"||!hasEvidence(boundary.opt("evidence")))return null
                val extent=Rational.read(boundary.get("renderTailSeconds"));max=maxOf(max,extent)
                expected+=Component(id,null,boundary,null,null,null)
            }
        }
        if(expected.map{it.instrument to it.articulation}.toSet().size!=expected.size)return null
        max to expected
    }.getOrNull()
    fun applicable(era:JSONObject)=components(era)!=null
    fun compare(era:JSONObject,result:JSONObject):Boolean=runCatching{
        val (extent,expected)=components(era)?:return false
        if(result.optString("scope")!="owned-era-source-support-upper-bound"||Rational.read(result.get("renderTailSeconds"))!=extent)return false
        val rows=result.getJSONArray("evidence")
        if(rows.length()!=expected.size)return false
        val actual=(0 until rows.length()).map{rows.getJSONObject(it)}
        expected.all{item->
            val row=actual.singleOrNull{row->row.optString("instrument")==item.instrument&&
                row.optString("articulation").takeIf{it.isNotBlank()}==item.articulation}?:return false
            if(item.bound!=null)row.optJSONObject("sourceBoundary")?.let{p.same(it,item.bound)}==true
            else Rational.read(row.get("tail"))==item.tail&&Rational.read(row.get("channelDelay"))==item.delay&&
                p.canonical(row.get("evidence"))==p.canonical(item.evidence)
        }
    }.getOrDefault(false)
}

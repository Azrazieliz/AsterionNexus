package com.asterion.nexus

import org.json.JSONObject
import kotlin.math.abs

/** Independently check the native score-dynamics receipt. A candidate may
 * make a comparable relative contrast more accurate, never erase evidence. */
internal object NexusVoiceScoreDynamics{
    const val POLICY="asterion.voice-relative-score-dynamics-readback/1"
    private val p=NexusCorpusProtocol
    private data class Row(val delta:Double,val error:Double)
    private fun rows(fit:JSONObject):Map<Pair<Int,Int>,Row>{
        require(fit.getString("policy")==POLICY&&p.sha.matches(fit.getString("targetDigest"))&&p.sha.matches(fit.getString("wavSha256"))&&
            !fit.getBoolean("claimsAbsoluteDynamics")&&!fit.getBoolean("claimsRegister")&&!fit.getBoolean("claimsEffort")&&!fit.getBoolean("claimsMusicalQuality"))
        val seen=LinkedHashMap<Pair<Int,Int>,Row>()
        val items=fit.getJSONArray("observed");require(fit.getInt("requestedComparisons")>=items.length())
        for(i in 0 until items.length()){
            val v=items.getJSONObject(i);val pair=v.getJSONArray("segments");require(pair.length()==2)
            val a=pair.getInt(0);val z=pair.getInt(1);require(a>=0&&z>a)
            val d=v.getDouble("requestedDelta");val relative=v.getDouble("relativeRms");val db=v.getDouble("measuredDbDifference")
            require(d.isFinite()&&d in -1.0..1.0&&abs(d)>1e-6&&relative.isFinite()&&relative in -1.0..1.0&&db.isFinite())
            val expected=if(abs(relative)<=1e-4)0.5 else if((relative>0)==(d>0))0.0 else 1.0
            require(v.getDouble("rankError")==expected&&seen.put(a to z,Row(d,expected))==null)
        }
        require(seen.isEmpty()==fit.isNull("error"))
        if(seen.isNotEmpty())require(abs(fit.getDouble("error")-seen.values.map{it.error}.average())<1e-9)
        return seen
    }
    fun verify(fit:JSONObject,wav:String){rows(fit);require(fit.getString("wavSha256")==wav)}
    fun compare(a:JSONObject,z:JSONObject?):Pair<Boolean,Boolean>{
        val x=rows(a);if(z==null)return (a.getInt("requestedComparisons")==0&&x.isEmpty()) to false
        val y=rows(z)
        if(a.get("targetDigest")!=z.get("targetDigest")||a.getInt("requestedComparisons")!=z.getInt("requestedComparisons"))return false to false
        var improved=false
        for((key,old) in x){
            val next=y[key]?:return false to false
            if(next.delta!=old.delta||next.error>old.error)return false to false
            improved=improved||next.error<old.error
        }
        return true to improved
    }
}

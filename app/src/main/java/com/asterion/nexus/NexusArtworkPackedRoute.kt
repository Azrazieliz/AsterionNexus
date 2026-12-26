package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** A single existing packed-detail candidate, with a stable route across
 * every overlapping full-resolution window. No extra production passes or
 * semantic claims are invented from the specialist IDs. */
internal object NexusArtworkPackedRoute {
    private val p=NexusCorpusProtocol
    private val id=Regex("[A-Za-z0-9._-]{1,128}")
    private fun ids(rows:JSONArray):Set<String>{
        val all=(0 until rows.length()).map(rows::getString)
        require(all.all{id.matches(it)}&&all.distinct().size==all.size)
        return all.toSet()
    }
    class Selection private constructor(private val roster:Set<String>,val active:Set<String>,val rawSha:String,val packingPhase:Int){
        private var calls=0L
        fun wire()=JSONArray(active.sorted())
        fun plan()=JSONObject().put("schema","nexus.artwork-packed-specialist-plan/1").put("sourceRasterSha256",rawSha)
            .put("declared",JSONArray(roster.sorted())).put("requested",wire()).put("packingPhase",packingPhase)
        fun observe(receipt:JSONObject){
            require(receipt.getString("schema")=="asterion.explicit-specialist-route/1"&&receipt.get("competenceVerified")==false&&
                ids(receipt.getJSONArray("declared"))==roster&&ids(receipt.getJSONArray("active"))==active)
            val total=receipt.getLong("totalParameterElements");val used=receipt.getLong("activeParameterElements")
            val nodes=receipt.getLong("totalNodes");val activeNodes=receipt.getLong("activeNodes")
            require(used in 0..total&&receipt.getLong("omittedParameterElements")==total-used&&activeNodes in 0..nodes&&receipt.getLong("omittedNodes")==nodes-activeNodes)
            calls=Math.addExact(calls,1L)
        }
        fun receipt(candidateSha:String,windows:Long):JSONObject{
            require(p.sha.matches(candidateSha)&&windows>0&&calls in 0..windows)
            return JSONObject().put("schema","nexus.artwork-packed-specialist-materialization/1").put("sourceRasterSha256",rawSha)
                .put("candidateRasterSha256",candidateSha).put("requested",wire()).put("actualNativeReceipts",calls)
                .put("windows",windows).put("allWindowsObserved",calls==windows).put("competenceVerified",false)
        }
        /** Cached windows cannot claim fresh native observations. Only an
         * exact independently signed prior complete candidate can recover
         * the full observed route. */
        fun recover(previous:JSONObject?,candidateSha:String,windows:Long):JSONObject{
            val observed=receipt(candidateSha,windows)
            if(observed.getBoolean("allWindowsObserved")||previous==null)return observed
            if(previous.optString("schema")!="nexus.artwork-packed-specialist-materialization/1"||previous.optString("sourceRasterSha256")!=rawSha||
                previous.optString("candidateRasterSha256")!=candidateSha||previous.optLong("windows")!=windows||
                previous.optLong("actualNativeReceipts")!=windows||!previous.optBoolean("allWindowsObserved")||previous.opt("competenceVerified")!=false||
                previous.optJSONArray("requested")?.let(::ids)!=active)return observed
            return p.copy(previous)
        }
        companion object{
            fun from(catalog:JSONObject?,rawSha:String,retained:JSONObject?=null):Selection?{
                if(catalog==null)return null
                require(p.sha.matches(rawSha)&&catalog.getString("schema")=="asterion.artwork-packed-specialist-catalog/1"&&catalog.get("competenceVerified")==false)
                val roster=ids(catalog.getJSONArray("declared"));if(roster.isEmpty())return null
                val total=catalog.getLong("totalParameterElements");val base=catalog.getLong("baseParameterElements");val bytes=catalog.getLong("availableWorkingBytes")
                require(base in 0..total&&bytes>=0)
                // Prefer the complete acquired head if it is plausibly
                // resident, otherwise page one deterministic branch without
                // requiring every stored specialist. Actual runtime resource
                // admission remains authoritative, not this preference.
                val active=if(retained!=null){
                    require(retained.getString("schema")=="nexus.artwork-packed-specialist-plan/1"&&retained.getString("sourceRasterSha256")==rawSha&&ids(retained.getJSONArray("declared"))==roster)
                    ids(retained.getJSONArray("requested")).also{require(roster.containsAll(it))}
                }else if(total<=bytes/4)roster else setOf(roster.sorted()[rawSha.take(15).toLong(16).rem(roster.size).toInt()])
                val grid=catalog.getJSONArray("grid");require(grid.length()==2)
                val baseFactors=catalog.getJSONArray("baseFactors");val specialistFactors=catalog.getJSONObject("specialistFactors")
                require(baseFactors.length()>0&&specialistFactors.keys().asSequence().toSet()==roster)
                val limit=minOf(grid.getInt(0),grid.getInt(1))
                val factors=(0 until baseFactors.length()).map{baseFactors.getInt(it)}+active.map{specialistFactors.getInt(it)}
                require(factors.all{it>=2})
                val computedPhase=NexusArtworkPackedGrid.phase(factors,limit)
                // A source already rendered by the earlier route protocol
                // keeps its historical unaligned window plan on recovery.
                val packingPhase=retained?.optInt("packingPhase",1)?:computedPhase
                require(packingPhase==1||packingPhase==computedPhase)
                return Selection(roster,active,rawSha,packingPhase)
            }
        }
    }
}

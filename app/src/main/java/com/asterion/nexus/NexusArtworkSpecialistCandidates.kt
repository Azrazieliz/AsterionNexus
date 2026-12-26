package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/**
 * Explore acquired optional flow specialists inside existing candidate slots.
 * This is deterministic inference experimentation, not a learned router.
 * The actual phase comparator retains the observed result; an intended
 * route, an unmaterialized analytic proposal, and a technical tie are not
 * evidence of specialist competence.
 */
internal object NexusArtworkSpecialistCandidates {
    private const val SCHEMA="asterion.explicit-specialist-route/1"
    private val id=Regex("[A-Za-z0-9._-]{1,128}")
    private val digest=Regex("[0-9a-f]{64}")
    private fun ids(rows:JSONArray):Set<String>{
        val values=(0 until rows.length()).map{rows.getString(it)}
        require(values.all{id.matches(it)}&&values.toSet().size==values.size)
        return values.toSet()
    }
    private fun checked(value:Set<String>):Set<String>{
        require(value.all{id.matches(it)})
        return value.toSet()
    }
    private fun wire(value:Set<String>?)=value?.let{JSONArray(it.sorted())}?:JSONObject.NULL

    /** Roster is the native inspect intersection of the immutable signed
     * source/no-source flow programs. The owner can still request an explicit
     * route exactly as before. No roster or one-candidate legacy runs require
     * any new behavior; only actual extra existing slots explore alternatives.
     */
    class Plan(
        signedRoster:Set<String>,
        private val count:Int,
        private val phase:Int,
        explicit:Set<String>?,
        previous:Winner?
    ){
        val roster=checked(signedRoster)
        private val explicit=explicit?.let(::checked)
        private val incumbent=previous?.active?.takeIf{roster.containsAll(it)}?:roster
        private val ordered=roster.sorted()
        init{require(count>0&&phase>=0)}
        fun active(attempt:Int):Set<String>?{
            require(attempt in 0 until count)
            explicit?.let{return it}
            if(roster.isEmpty())return null
            // Preserve a fresh one-candidate default exactly. In an existing
            // run, preserve the actually selected predecessor route.
            if(count==1&&incumbent==roster)return null
            if(attempt==0)return incumbent
            val needsFull=incumbent!=roster
            if(needsFull&&attempt==1)return roster
            // Toggle one actual branch relative to the incumbent. Starting
            // index varies by phase. No branch names or supposed semantic
            // specialty are inferred, no candidate count is increased.
            val k=attempt-(if(needsFull)2 else 1)
            val index=((phase.toLong()+k.toLong())%ordered.size.toLong()).toInt()
            val branch=ordered[index]
            return if(branch in incumbent)incumbent-branch else incumbent+branch
        }
        fun candidate(attempt:Int,seed:String)=Candidate(roster,active(attempt),seed)
    }

    /** Evidence accumulator: one canonical active route across actual flow
     * calls, including both per-window and shared-lattice velocity calls.
     * A no-flow analytic or already-supplied original never calls observe.
     */
    class Candidate internal constructor(private val roster:Set<String>,val requested:Set<String>?,private val seed:String){
        init{require(digest.matches(seed))}
        private var realized:Set<String>?=null
        private var calls=0L
        fun observe(receipt:JSONObject){
            val expected=checkNotNull(requested){"An implicit legacy route is not a measured specialist alternative"}
            require(receipt.getString("schema")==SCHEMA)
            val declared=ids(receipt.getJSONArray("declared"))
            val active=ids(receipt.getJSONArray("active"))
            require(declared.containsAll(roster)&&declared.containsAll(expected)&&active==expected)
            val total=receipt.getLong("totalParameterElements")
            val used=receipt.getLong("activeParameterElements")
            val omitted=receipt.getLong("omittedParameterElements")
            require(total>=0&&used in 0..total&&omitted==total-used)
            val totalNodes=receipt.getLong("totalNodes")
            val activeNodes=receipt.getLong("activeNodes")
            require(totalNodes>=0&&activeNodes in 0..total&&receipt.getLong("omittedNodes")==totalNodes-activeNodes)
            require(receipt.opt("competenceVerified")==false)
            check(realized==null||realized==active)
            realized=active;calls=Math.addExact(calls,1L)
        }
        fun materialize(rasterSha256:String):Winner{
            require(digest.matches(rasterSha256))
            return Winner(seed,rasterSha256,realized,calls)
        }
        fun receipt()=JSONObject().put("schema","nexus.artwork-specialist-candidate/1")
            .put("requested",wire(requested)).put("realized",wire(realized)).put("actualNativeFlowReceipts",calls)
            .put("competenceVerified",false)
    }

    class Winner internal constructor(val seed:String,val rasterSha256:String,val active:Set<String>?,val actualNativeFlowReceipts:Long){
        init{require(digest.matches(seed)&&digest.matches(rasterSha256)&&actualNativeFlowReceipts>=0&&
            ((active!=null)==(actualNativeFlowReceipts>0))&&(active==null||active.all{id.matches(it)}))}
        fun receipt()=JSONObject().put("schema","nexus.artwork-specialist-winner/1")
            .put("seed",seed).put("rasterSha256",rasterSha256).put("active",wire(active))
            .put("actualNativeFlowReceipts",actualNativeFlowReceipts).put("competenceVerified",false)
    }

    /** Bind only the winner that the existing materialized raster comparator
     * actually selected. Retaining an incumbent cannot claim a proposed
     * route's evidence. The seed/hash pair must be the reopened selected raster.
     * Callers supply the real parent and measured candidate from the same
     * phase; no ranking criterion is introduced here.
     */
    fun retained(parent:Winner?,candidate:Winner?,selectedCandidate:Boolean,actualSeed:String,actualRasterSha256:String):Winner?{
        val winner=if(selectedCandidate)checkNotNull(candidate)else parent
        if(winner==null){require(digest.matches(actualSeed)&&digest.matches(actualRasterSha256));return null}
        require(winner.seed==actualSeed&&winner.rasterSha256==actualRasterSha256)
        return winner
    }
}

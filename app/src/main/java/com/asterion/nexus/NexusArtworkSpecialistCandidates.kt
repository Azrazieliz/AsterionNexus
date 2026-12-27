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

    data class Catalog(val roster:Set<String>,val preferFull:Boolean,val hierarchy:Set<String> = emptySet()){
        companion object{
            /** The exact signed plan outlives fluctuating memory and process
             * restarts. A current native inspection must still prove the
             * same source's actual topology; only the resource observation
             * may differ from the original admitted route preference. */
            fun retained(live:JSONObject?,prior:JSONObject?):JSONObject?{
                if(prior==null)return live
                require(live!=null)
                val old=native(prior);val now=native(live)
                require(old.roster==now.roster)
                for(name in listOf("flow","flow-source")){
                    val a=prior.getJSONObject("heads").getJSONObject(name)
                    val b=live.getJSONObject("heads").getJSONObject(name)
                    for(key in listOf("totalParameterElements","baseParameterElements"))require(a.getLong(key)==b.getLong(key))
                }
                // A historical work plan may predate group exploration.
                // Never silently add it to a resumed candidate. When its
                // exact hierarchy is recorded, verify actual topology/cost
                // but retain the original observed resource preference.
                prior.optJSONObject("hierarchy")?.let{a->
                    val b=live.optJSONObject("hierarchy")
                    if(b!=null)require(a.getString("schema")==b.getString("schema")&&ids(a.getJSONArray("identities"))==ids(b.getJSONArray("identities"))&&
                        NexusCorpusProtocol.canonical(a.getJSONObject("heads"))==NexusCorpusProtocol.canonical(b.getJSONObject("heads")))
                    else require(live.optString("hierarchyStatus")=="inspection-resource-deferred"&&
                        ids(a.getJSONArray("identities"))==ids(live.getJSONArray("hierarchyIdentities")))
                }
                return prior
            }
            fun native(spec:JSONObject?):Catalog{
                if(spec==null)return Catalog(emptySet(),true)
                require(spec.getString("schema")=="asterion.artwork-specialist-catalog/1"&&spec.get("competenceVerified")==false)
                val roster=ids(spec.getJSONArray("shared"))
                val heads=spec.getJSONObject("heads")
                val working=spec.getLong("availableWorkingBytes")
                require(working>=0)
                val fits=listOf("flow","flow-source").all{name->
                    val head=heads.getJSONObject(name)
                    val total=head.getLong("totalParameterElements");val base=head.getLong("baseParameterElements")
                    require(base in 0..total)
                    // A resident-route preference, not an admission ceiling:
                    // explicit and paged routes remain available at any size.
                    total<=working/4
                }
                val hierarchy=spec.optJSONObject("hierarchy")?.let{group->
                    require(group.getString("schema")=="asterion.artwork-acquired-scene-hierarchy-route/1"&&group.get("measuredDeviceExecution")==false&&group.get("competenceVerified")==false)
                    val actual=ids(group.getJSONArray("identities"))
                    require(actual.size in 2..3&&roster.containsAll(actual)&&setOf("artwork-scene-grid","artwork-coarse-velocity","artwork-fine-velocity").containsAll(actual))
                    val storage=group.getLong("scratchStorageGrantBytes");val writes=group.getLong("scratchWriteGrantBytes")
                    require(storage>=0&&writes>=0)
                    var eligible=true
                    for(name in listOf("flow","flow-source")){
                        val head=heads.getJSONObject(name);val cost=group.getJSONObject("heads").getJSONObject(name)
                        val active=cost.getLong("activeParameterElements");val base=head.getLong("baseParameterElements")
                        require(active in base..head.getLong("totalParameterElements")&&cost.getLong("activeNodes")>0)
                        val baseCost=cost.getJSONObject("baseResources");val combined=cost.getJSONObject("composedResources")
                        for(value in listOf(baseCost,combined)){
                            require(value.getLong("residentBytes")>0&&value.getLong("recordPeakBytes")>0&&value.getLong("oneFieldWriteBytes")>0&&value.get("includesAllContextPages")==false)
                        }
                        val extraWeights=Math.multiplyExact(active-base,4L)
                        // Shape-only actual liveness can select a compact
                        // hierarchy even when the full acquired bank cannot
                        // reside. Paged preference compares the real host
                        // grant and leaves the storage fraction reserved by
                        // the native cache. Per-page/runtime grants remain
                        // independently authoritative; no quality claim.
                        val resident=combined.getLong("residentBytes")<=working
                        val paged=storage>0&&writes>0&&combined.getLong("recordPeakBytes")<=storage-storage/4&&
                            extraWeights<=storage/4&&combined.getLong("oneFieldWriteBytes")<=writes
                        eligible=eligible&&(resident||paged)
                    }
                    actual.takeIf{eligible}
                }.orEmpty()
                return Catalog(roster,fits,hierarchy)
            }
        }
    }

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
        previous:Winner?,
        private val preferFull:Boolean=true,
        hierarchy:Set<String> = emptySet()
    ){
        val roster=checked(signedRoster)
        private val explicit=explicit?.let(::checked)
        private val prior=previous?.active?.takeIf{roster.containsAll(it)}
        private val incumbent=prior?:roster
        private val ordered=roster.sorted()
        private val hierarchy=checked(hierarchy)
        init{require(count>0&&phase>=0&&roster.containsAll(this.hierarchy)&&(this.hierarchy.isEmpty()||this.hierarchy.size>=2))}
        fun active(attempt:Int):Set<String>?{
            require(attempt in 0 until count)
            explicit?.let{return it}
            if(roster.isEmpty())return null
            if(hierarchy.isNotEmpty()&&!preferFull){
                // A verified topology group of actual scene/coarse/fine
                // specialists is a coherent execution alternative rather
                // than three unrelated names. Keep the actual incumbent
                // and, where eligible, run their combined route without
                // the unrelated nonresident bank. The baseline remains an
                // independent candidate. No extra candidate is generated.
                val first=prior?:hierarchy
                if(attempt==0)return first
                if(attempt==1)return if(first==hierarchy)emptySet()else hierarchy
                if(attempt==2&&first.isNotEmpty()&&first!=hierarchy)return emptySet()
                val independent=(roster-hierarchy).sorted()
                if(independent.isNotEmpty())return setOf(independent[((phase.toLong()+attempt-2)%independent.size).toInt()])
                val orderedHierarchy=hierarchy.sorted()
                return hierarchy-orderedHierarchy[((phase.toLong()+attempt-2)%orderedHierarchy.size).toInt()]
            }
            if(hierarchy.isNotEmpty()&&preferFull&&hierarchy!=roster&&count>1){
                if(attempt==0)return incumbent
                if(attempt==1)return if(incumbent==hierarchy)roster else hierarchy
                if(attempt==2&&incumbent!=hierarchy&&incumbent!=roster)return roster
                val orderedHierarchy=hierarchy.sorted()
                return hierarchy-orderedHierarchy[((phase.toLong()+attempt-2)%orderedHierarchy.size).toInt()]
            }
            if(!preferFull){
                // Full bank execution is a poor ordinary default when it
                // cannot reside within the measured device envelope. Use one
                // exact component at a time in existing candidate slots,
                // retaining an observed incumbent when possible. A later
                // explicit request may select any combination or full bank.
                if(attempt==0)return prior?.takeIf{it.size<roster.size}?:setOf(ordered[phase%ordered.size])
                if(attempt==1)return emptySet()
                return setOf(ordered[((phase.toLong()+attempt-1)%ordered.size).toInt()])
            }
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
            require(totalNodes>=0&&activeNodes in 0..totalNodes&&receipt.getLong("omittedNodes")==totalNodes-activeNodes)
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
        companion object{
            fun reopen(value:JSONObject):Winner{
                require(value.getString("schema")=="nexus.artwork-specialist-winner/1"&&value.get("competenceVerified")==false)
                return Winner(value.getString("seed"),value.getString("rasterSha256"),
                    value.optJSONArray("active")?.let(::ids),value.getLong("actualNativeFlowReceipts"))
            }
        }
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

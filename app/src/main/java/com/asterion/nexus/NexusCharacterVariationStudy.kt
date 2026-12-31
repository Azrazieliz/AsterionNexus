package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import com.ailm.android.runtime.NexusCharacterNeeds
import org.json.JSONArray
import org.json.JSONObject

/** Separate independent labels from ordinary inferred identity. An exact
 * E08 consumed K01 and then owner-confirmed original can be a withheld
 * positive; two other confirmed views can teach variation; independently
 * confirmed distinct canonical Characters from the same series test against
 * broadening false matches. Nothing is named a new canonical form. */
internal object NexusCharacterVariationStudy {
    private val p=NexusCorpusProtocol
    const val TEACHING="teaching-positive"
    const val POSITIVE="heldout-positive"
    const val NEGATIVE="heldout-negative"
    data class Selection(val originals:List<Uri>,val proof:JSONArray)
    /** Both initially studied and richly constructed Characters may own
     * the exact three sparse appearance operations. The native Character
     * extension writer preserves their entire other signed profile. Its
     * existing dependency-free constraint is not silently bypassed. */
    fun eligible(row:JSONObject):Boolean{
        if(!row.optBoolean("visual")||!NexusKnowledgeCapabilities.current(row))return false
        val exports=row.getJSONObject("signedCapabilities").getJSONArray("exports").let{a->(0 until a.length()).map(a::getString).toSet()}
        val dependencies=row.getJSONObject("signedCapabilities").optJSONArray("signedDependencies")?:return false
        return exports.containsAll(setOf("character.appearance","character.compare","character.observations"))&&dependencies.length()==0
    }

    sealed interface Progress {
        data object More:Progress
        data class Complete(val selection:Selection?,val waitingAlternatives:Boolean=false):Progress
    }

    /** Source windows are scheduling boundaries, not content ceilings.
     * Persist exact candidate IDs and their original/receipt witnesses while
     * scanning confirmed evidence; restart the affected search on mismatch.
     * No raw media, arbitrary label or new canonical identity is persisted. */
    fun advance(needs:NexusCharacterNeeds,need:NexusCharacterNeeds.Need,retained:JSONObject,history:JSONArray,signal:CancellationSignal,
                original:(NexusCharacterNeeds.Source)->Uri?):Progress{
        val basis=p.digest(JSONObject().put("namespace",retained.getString("namespace"))
            .put("revision",retained.getString("revision")).put("sha",retained.getString("sha256"))
            .put("history",p.digest(p.canonical(history))))
        val state=needs.variationProgress(need,basis)?:JSONObject().put("event",need.event)
            .put("positiveAfter",0).put("negativeAfter",0).put("selected",JSONArray())
        val prior=(0 until history.length()).map(history::getJSONObject)
        val oldRoots=prior.map{it.optString("sha")}.toHashSet()
        val previousViews=prior.groupBy{it.optInt("width") to it.optInt("height")}
        val sourceRoots=retained.optJSONArray("sourceOriginals")?.let{a->(0 until a.length()).map(a::getString).toSet()}.orEmpty()
        val selected=linkedMapOf<Uri,Pair<NexusCharacterNeeds.Source,String>>()
        fun independent(s:NexusCharacterNeeds.Source):Boolean=s.confirmed&&p.sha.matches(s.sha)&&p.sha.matches(s.proof)&&
            s.sha !in sourceRoots&&s.sha !in oldRoots&&
            previousViews[s.width to s.height].orEmpty().none{needs.sameView(s,it.optString("fingerprint"),it.optInt("width"),it.optInt("height"))}&&
            selected.values.none{(old,_)->old.sha==s.sha||needs.sameView(s,old.fingerprint,old.width,old.height)}
        fun witnessed(s:NexusCharacterNeeds.Source)=needs.observeDownstream(s,retained.getString("namespace"),retained.getString("revision"),retained.getString("sha256"))
        fun safeRole(s:NexusCharacterNeeds.Source,role:String):Boolean{
            val same=s.character==need.character&&s.series==need.series
            return when(role){
                TEACHING->same
                POSITIVE->same&&witnessed(s)
                NEGATIVE->s.series==need.series&&s.character.substringBefore('-')!=need.character.substringBefore('-')
                else->false
            }
        }
        fun save(afterPositive:Int=state.optInt("positiveAfter"),afterNegative:Int=state.optInt("negativeAfter"),
                 event:Long=state.optLong("event")):Progress.More{
            val choices=JSONArray(selected.values.map{(s,role)->JSONObject().put("image",s.image).put("sha",s.sha)
                .put("proof",s.proof).put("role",role)})
            needs.saveVariationProgress(need,basis,JSONObject().put("event",event).put("positiveAfter",afterPositive)
                .put("negativeAfter",afterNegative).put("selected",choices))
            return Progress.More
        }
        val choices=state.getJSONArray("selected")
        for(i in 0 until choices.length()){
            signal.throwIfCanceled()
            val old=choices.getJSONObject(i);val s=needs.current(old.getInt("image"),signal)
            val role=old.getString("role")
            val uri=s?.let(original)
            if(s==null||uri==null||s.sha!=old.getString("sha")||s.proof!=old.getString("proof")||!independent(s)||!safeRole(s,role)){
                // A correction changed one exact witness; reselect from the
                // beginning under current labels, not the superseded roster.
                selected.clear();return save(0,0,need.event)
            }
            selected[uri]=s to role
        }
        fun count(role:String)=selected.values.count{it.second==role}
        fun exhausted():Progress{
            // A relevant source event can add a previously scanned historic
            // image. Complete this pass first, then reconsider earlier rows
            // while retaining every still-valid independent selected witness.
            return if(state.optLong("event")!=need.event)save(0,0,need.event) else Progress.Complete(null)
        }
        if(count(POSITIVE)==0||count(TEACHING)<2){
            signal.throwIfCanceled()
            val batch=needs.confirmedSources(need,state.optInt("positiveAfter"),32,signal)
            for(s in batch){
                if(!independent(s))continue
                val uri=original(s)?:continue
                if(count(POSITIVE)==0&&witnessed(s))selected[uri]=s to POSITIVE
                else if(count(TEACHING)<2)selected[uri]=s to TEACHING
                if(count(POSITIVE)>0&&count(TEACHING)>=2)break
            }
            if(count(POSITIVE)==0||count(TEACHING)<2){
                if(batch.size<32)return exhausted()
                return save(afterPositive=batch.last().image)
            }
            // Commit the completed positive phase before the independent
            // negative scan; an interruption does not re-search it.
            return save(afterPositive=batch.lastOrNull()?.image?:state.optInt("positiveAfter"))
        }
        val alternatives=selected.values.filter{it.second==NEGATIVE}.map{it.first.character.substringBefore('-')}.toMutableSet()
        if(alternatives.size<2){
            signal.throwIfCanceled()
            val batch=needs.confirmedAlternativeSources(need,state.optInt("negativeAfter"),32,signal)
            for(s in batch){
                val family=s.character.substringBefore('-')
                if(family in alternatives||!independent(s))continue
                val uri=original(s)?:continue
                selected[uri]=s to NEGATIVE;alternatives.add(family)
                if(alternatives.size>=2)break
            }
            if(alternatives.size<2){
                if(batch.size<32){
                    if(state.optLong("event")!=need.event)return save(0,0,need.event)
                    // Preserve verified teaching and held-out positive
                    // evidence while awaiting a distinct Character control.
                    // A future same-series confirmed source wakes this task.
                    save(afterNegative=0,event=need.event)
                    return Progress.Complete(null,waitingAlternatives=true)
                }
                return save(afterNegative=batch.last().image)
            }
            return save(afterNegative=batch.lastOrNull()?.image?:state.optInt("negativeAfter"))
        }
        // Every selected source above was just rechecked. Before enqueuing a
        // new acquisition, independently verified historical labels must
        // also remain true under the latest owner correction.
        for(row in prior.filter{it.optString("studyOutcome")=="evolved"&&it.has("characterStudyRole")}){
            signal.throwIfCanceled()
            val current=needs.current(row.getInt("image"),signal)?:return Progress.Complete(null)
            if(!current.confirmed||current.sha!=row.optString("sha")||current.proof!=row.optString("receiptProof")||
                current.character!=row.optString("character")||current.series!=row.optString("series"))return Progress.Complete(null)
        }
        val ordered=selected.entries.sortedWith(compareBy({if(it.value.second==TEACHING)0 else if(it.value.second==POSITIVE)1 else 2},{it.value.first.image}))
        val proof=JSONArray(ordered.map{entry->val (s,role)=entry.value;JSONObject().put("image",s.image).put("sha",s.sha).put("character",s.character).put("series",s.series)
            .put("fingerprint",s.fingerprint).put("width",s.width).put("height",s.height).put("characterStudyRole",role)
            .put("ownerConfirmed",true).put("receiptProof",s.proof).apply{if(role==POSITIVE)put("downstreamK01",JSONObject().put("namespace",retained.getString("namespace"))
                .put("revision",retained.getString("revision")).put("sha256",retained.getString("sha256")))}})
        return Progress.Complete(Selection(ordered.map{it.key},proof))
    }
}

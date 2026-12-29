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

    fun select(needs:NexusCharacterNeeds,need:NexusCharacterNeeds.Need,retained:JSONObject,history:JSONArray,signal:CancellationSignal,
               original:(NexusCharacterNeeds.Source)->Uri?):Selection?{
        val prior=(0 until history.length()).map(history::getJSONObject)
        // Historic held-out labels must remain true under the owner's latest correction.
        for(row in prior.filter{it.optString("studyOutcome")=="evolved"&&it.has("characterStudyRole")}){
            val current=needs.current(row.getInt("image"),signal)?:return null
            if(!current.confirmed||current.sha!=row.optString("sha")||current.proof!=row.optString("receiptProof")||
                current.character!=row.optString("character")||current.series!=row.optString("series"))return null
        }
        val sourceRoots=retained.optJSONArray("sourceOriginals")?.let{a->(0 until a.length()).map(a::getString).toSet()}.orEmpty()
        val selected=linkedMapOf<Uri,Pair<NexusCharacterNeeds.Source,String>>()
        fun independent(s:NexusCharacterNeeds.Source):Boolean=s.confirmed&&p.sha.matches(s.sha)&&p.sha.matches(s.proof)&&s.sha !in sourceRoots&&
            prior.none{it.optString("sha")==s.sha||needs.sameView(s,it.optString("fingerprint"),it.optInt("width"),it.optInt("height"))}&&
            selected.values.none{(old,_)->old.sha==s.sha||needs.sameView(s,old.fingerprint,old.width,old.height)}
        var after=0;var held=false;var teaching=0
        // The withheld positive is separately identified by the actual E08
        // receiver with this exact K01 pin before the owner confirms it.
        // Choose roles before fitting; do not promote a training exemplar.
        while(!held||teaching<2){
            signal.throwIfCanceled();val batch=needs.confirmedSources(need,after,32,signal);if(batch.isEmpty())return null
            for(s in batch){if(!independent(s))continue;val uri=original(s)?:continue
                if(!held&&needs.observeDownstream(s,retained.getString("namespace"),retained.getString("revision"),retained.getString("sha256"))){
                    selected[uri]=s to POSITIVE;held=true
                }else if(teaching<2){selected[uri]=s to TEACHING;teaching++}
                if(held&&teaching>=2)break
            }
            after=batch.last().image
        }
        val alternatives=mutableSetOf<String>();after=0
        while(alternatives.size<2){
            signal.throwIfCanceled();val batch=needs.confirmedAlternativeSources(need,after,32,signal);if(batch.isEmpty())return null
            for(s in batch){val family=s.character.substringBefore('-');if(family in alternatives||!independent(s))continue
                val uri=original(s)?:continue;selected[uri]=s to NEGATIVE;alternatives.add(family);if(alternatives.size>=2)break}
            after=batch.last().image
        }
        val ordered=selected.entries.sortedWith(compareBy({if(it.value.second==TEACHING)0 else if(it.value.second==POSITIVE)1 else 2},{it.value.first.image}))
        val proof=JSONArray(ordered.map{entry->val (s,role)=entry.value;JSONObject().put("image",s.image).put("sha",s.sha).put("character",s.character).put("series",s.series)
            .put("fingerprint",s.fingerprint).put("width",s.width).put("height",s.height).put("characterStudyRole",role)
            .put("ownerConfirmed",true).put("receiptProof",s.proof).apply{if(role==POSITIVE)put("downstreamK01",JSONObject().put("namespace",retained.getString("namespace"))
                .put("revision",retained.getString("revision")).put("sha256",retained.getString("sha256")))}})
        return Selection(ordered.map{it.key},proof)
    }
}

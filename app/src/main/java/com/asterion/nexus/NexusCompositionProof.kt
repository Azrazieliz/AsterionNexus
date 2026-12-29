package com.asterion.nexus

import org.json.JSONObject

/** Verify exact source-derived relation participation in the selected
 * ordinary native Artwork pass. No artistic or identity acceptance. */
internal object NexusCompositionProof {
    private val p=NexusCorpusProtocol
    /** A real selected identity/geometry pass must have registered the
     * source-derived relation, not simply carried Theme metadata. */
    fun consumed(record:JSONObject,proof:JSONObject):Boolean{
        val construction=record.optJSONObject("artworkConstruction")?:return false
        val authority=construction.optJSONObject("themeAuthority")?:return false
        val theme=proof.getJSONObject("theme")
        if(authority.optString("version")!=proof.getString("version")||theme.keys().asSequence().any{authority.opt(it)!=theme.get(it)})return false
        val relations=construction.optJSONObject("themeRasterSource")?.optJSONArray("relations")?:return false
        val laws=proof.getJSONArray("laws")
        val ids=(0 until relations.length()).map(relations::getJSONObject).filter{row->
            row.optString("sourceEvidence")=="conditionally-supported-independent-original-layout"&&
            (0 until laws.length()).map(laws::getJSONObject).any{law->
                listOf("from","to","kind").all{law.getString(it)==row.optString(it)}&&law.getDouble("minimum")==row.optDouble("minimum")
            }
        }.map{it.getString("id")}.toSet()
        if(ids.isEmpty())return false
        val phases=record.optJSONArray("artworkPhases")?:return false
        return (0 until phases.length()).map(phases::getJSONObject).any{phase->
            val winner=phase.optString("winnerSeed")
            val candidates=phase.optJSONArray("candidates")?:return@any false
            if(phase.optString("selection")!="candidate")return@any false
            (0 until candidates.length()).map(candidates::getJSONObject).filter{it.optString("seed")==winner}.any candidate@{candidate->
                val observed=candidate.optJSONObject("globalParentField")?.optJSONObject("actualSceneRegistration")?:return@candidate false
                if(observed.optString("state")!="registered"||observed.optJSONObject("source")?.let{p.same(it,authority)}!=true)return@candidate false
                val geometry=observed.optJSONArray("actualGeometry")?:return@candidate false
                (0 until geometry.length()).map(geometry::getJSONObject).any{entry->
                    entry.optString("key").startsWith("relation/theme/")&&entry.optString("key").removePrefix("relation/theme/") in ids&&
                        entry.optDouble("before").let{it.isFinite()&&it>=0.0}&&entry.optDouble("after").let{it.isFinite()&&it>=0.0}&&
                        entry.optDouble("after")<=entry.optDouble("before")
                }
            }
        }
    }
}

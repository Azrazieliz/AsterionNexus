package com.asterion.nexus

import org.json.JSONObject

/** Called only after the actual retained output has been verified against its
 * exact immutable take and producer. A declared reference alone is insufficient:
 * the ordinary native sequence path must have emitted its measured key plate. */
internal object NexusExactAnimationReference {
    fun consumed(source:E04Original,take:E04Take,record:JSONObject):Boolean {
        if(take.shots.flatMap{it.originalKeys}.map{it.original}.distinct()!=listOf(source))return false
        val evidence=record.getJSONArray("shotEvidence")
        return evidence.length()==take.shots.size&&take.shots.withIndex().all{(i,shot)->
            val row=evidence.getJSONObject(i)
            val keys=row.optJSONArray("originalKeys")
            row.getString("id")==shot.id&&(keys?.length()?:0)==shot.originalKeys.size&&
                shot.originalKeys.withIndex().all{(j,key)->
                    val observed=checkNotNull(keys).getJSONObject(j)
                    observed.getInt("frame")==key.frame&&observed.getString("source")==source.sha&&
                        NexusCorpusProtocol.sha.matches(observed.getString("plate"))
                }
        }
    }
}

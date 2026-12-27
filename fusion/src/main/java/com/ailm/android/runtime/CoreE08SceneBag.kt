package com.ailm.android.runtime

import org.json.JSONArray
import org.json.JSONObject

/** Complete, verified subject groups are a scene evidence set, not labels
 * for any individual Character. Never invent a missing group, duplicate
 * a region, or promote an ambiguous partial partition to a complete set. */
object CoreE08SceneBag {
    fun from(features:JSONObject,requireLearning:Boolean=true):JSONArray? {
        if(requireLearning&&!features.optBoolean("learningAllowed"))return null
        val groups=features.optJSONArray("subjects")?:return null
        val count=features.optInt("groupCount",-1)
        if(count<=0||groups.length()!=count)return null
        val output=JSONArray()
        val indices=hashSetOf<Int>();val regions=hashSetOf<Int>();val identities=hashSetOf<String>()
        var dimension=0
        for(i in 0 until count){
            val row=groups.optJSONObject(i)?:return null
            val index=row.optInt("subjectIndex",-1)
            val identity=row.optString("subject")
            if(index !in 0 until count||!indices.add(index)||identity.isBlank()||!identities.add(identity))return null
            val support=row.optJSONArray("regions")?.takeIf{it.length()>0}?:return null
            for(j in 0 until support.length()){
                val n=support.opt(j) as? Number?:return null
                val value=n.toInt()
                if(value<0||n.toDouble()!=value.toDouble()||!regions.add(value))return null
            }
            val embedding=row.optJSONArray("embedding")?.takeIf{it.length()>0}?:return null
            if(dimension==0)dimension=embedding.length()
            if(embedding.length()!=dimension)return null
            var nonzero=false
            for(j in 0 until dimension){
                val x=(embedding.opt(j) as? Number)?.toDouble()?:return null
                if(!x.isFinite())return null
                nonzero=nonzero||x!=0.0
            }
            if(!nonzero)return null
            output.put(embedding)
        }
        return output
    }
}

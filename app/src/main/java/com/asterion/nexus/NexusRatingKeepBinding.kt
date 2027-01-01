package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating
import org.json.JSONObject

/** The former pre-SHA exact cloud Keep uses a different key from the verified
 * SHA projection. Preserve only the identical signed owner decision and
 * exact cloud revision; a newer rating or another alias cannot inherit it. */
internal object NexusRatingKeepBinding {
    data class Proof(val key:String,val witness:String)
    fun cloudKey(account:String,id:Long,bytes:Long,modified:Long,md5:String):String? =
        if(account.isNotBlank()&&id>0&&bytes>0&&modified>0&&md5.matches(Regex("[0-9a-f]{32}")))
            "$account:$id:$bytes:$modified:$md5" else null
    fun manual(key:String,score:Int,observedAt:Long):Proof{
        require(key.isNotBlank()&&PersonalRating.isScore(score))
        return Proof(key,NexusCorpusProtocol.digest(JSONObject().put("key",key).put("score",score).put("manualAt",observedAt)))
    }
    fun explicit(sha:String?,account:String?,id:Long,bytes:Long,modified:Long,md5:String?,score:Int,observedAt:Long):List<Proof>{
        if(!PersonalRating.isScore(score)||observedAt<0)return emptyList()
        val keys=buildList{
            if(sha?.matches(Regex("[0-9a-f]{64}"))==true)add("sha:"+sha)
            if(account!=null&&md5!=null)cloudKey(account,id,bytes,modified,md5)?.let(::add)
        }.distinct()
        return keys.map{manual(it,score,observedAt)}
    }
}

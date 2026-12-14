package com.asterion.nexus

import org.json.JSONObject

/** Operational receipt only; the signed K07 runtime remains the sole
 * authority for migration membership, counts, and verification. */
internal object NexusMigrationFrontier {
    private val digest=Regex("[0-9a-f]{64}")
    fun order(members:JSONObject):List<String> = members.keys().asSequence().filter{
        members.getJSONObject(it).optString("container","original-zip")=="original-zip"
    }.sorted().toList()

    fun sourceMatches(status:JSONObject,source:JSONObject):Boolean {
        val pending=status.optJSONObject("pending")?:return false
        val pinned=pending.optJSONObject("source")?:return false
        return NexusCorpusProtocol.canonical(pinned)==NexusCorpusProtocol.canonical(source)
    }

    /** A bounded signed history response may be incomplete. Never use an
     * unrelated revision or an unproven merge as a continuation. */
    fun ancestor(history:JSONObject,head:String,prior:String):Boolean {
        if(head==prior)return true
        val rows=history.optJSONArray("revisions")?:return false
        val byRevision=HashMap<String,JSONObject>()
        for(i in 0 until rows.length()){
            val row=rows.optJSONObject(i)?:return false
            val rev=row.optString("revision")
            if(!digest.matches(rev)||byRevision.put(rev,row)!=null)return false
        }
        val visited=HashSet<String>()
        var rev=head
        while(visited.add(rev)){
            if(rev==prior)return true
            val parents=byRevision[rev]?.optJSONArray("parents")?:return false
            if(parents.length()!=1)return false
            rev=parents.optString(0)
            if(!digest.matches(rev))return false
        }
        return false
    }

    fun usable(receipt:JSONObject?,namespace:String,baseline:String,sourceDigest:String,
               order:List<String>,nativeCount:Long,head:String,history:(String)->Boolean):JSONObject?{
        if(receipt==null||receipt.optString("namespace")!=namespace||receipt.optString("baseline")!=baseline||
            receipt.optString("sourceDigest")!=sourceDigest)return null
        val revision=receipt.optString("revision")
        if(!digest.matches(revision)||nativeCount<0)return null
        val after=receipt.optString("after")
        val prefix=order.binarySearch(after)+1
        if(prefix<=0||prefix.toLong()>nativeCount||receipt.optBoolean("complete")!=(prefix==order.size))return null
        if(revision!=head&&!history(revision))return null
        return receipt
    }

    fun retentionStep(previous:JSONObject,next:JSONObject,source:JSONObject,expectedHead:String){
        require(sourceMatches(previous,source)&&sourceMatches(next,source)&&
            previous.isNull("nativeMigration")&&next.isNull("nativeMigration")&&
            previous.getString("namespace")==next.getString("namespace")&&
            digest.matches(expectedHead)&&next.getString("revision")==expectedHead){"Signed source stage or revision changed"}
        val old=previous.getJSONObject("pending");val actual=next.getJSONObject("pending")
        require(old.getString("phase")=="receiving"&&actual.getString("phase")=="receiving"&&
            old.getLong("nextOrdinal")==0L&&actual.getLong("nextOrdinal")==0L&&
            actual.getLong("legacySourceCount")>=old.getLong("legacySourceCount")&&
            actual.getLong("legacyRawRowCount")>=old.getLong("legacyRawRowCount")){"Native retention regressed"}
    }
    fun canVerify(value:JSONObject,source:JSONObject,memberCount:Long):Boolean{
        val p=value.optJSONObject("pending")?:return false
        return value.isNull("nativeMigration")&&sourceMatches(value,source)&&memberCount>0&&
            p.optString("phase") in setOf("receiving","verifying")&&
            p.optLong("legacySourceCount",-1)==memberCount&&
            p.optLong("nextOrdinal",-1)==source.getLong("entryCount")&&
            p.optLong("legacyRawRowCount",-1)>=0&&p.optLong("legacyRawRowCount",-1)==p.optLong("legacyConsumedRowCount",-2)
    }
    fun verificationStep(previous:JSONObject,next:JSONObject,source:JSONObject,memberCount:Long,expectedHead:String){
        require(canVerify(previous,source,memberCount)&&sourceMatches(next,source)&&next.isNull("nativeMigration")&&
            previous.getString("namespace")==next.getString("namespace")&&digest.matches(expectedHead)&&
            next.getString("revision")==expectedHead){"Signed verification source or revision changed"}
        val old=previous.getJSONObject("pending");val actual=next.getJSONObject("pending")
        for(key in listOf("nextOrdinal","legacySourceCount","legacyRawRowCount","legacyConsumedRowCount"))
            require(old.getLong(key)==actual.getLong(key)){"Verified source population changed"}
        val phase=actual.getString("phase")
        require(phase in setOf("verifying","ready")&&actual.getLong("verified")>=old.getLong("verified")&&
            (actual.getLong("verified")>old.getLong("verified")||phase=="ready")&&
            next.getString("revision")!=previous.getString("revision")){"Native verification did not advance"}
    }
    fun bind(result:JSONObject,namespace:String,baseline:String,sourceDigest:String,order:List<String>,
             after:String?,maximum:Int):JSONObject {
        require(digest.matches(result.getString("revision"))&&!result.getBoolean("authorityActivated"))
        val receipts=result.getJSONArray("receipts")
        val start=if(after==null)0 else order.binarySearch(after)+1
        require(after==null||start>0)
        require(receipts.length() in 1..maximum&&start+receipts.length()<=order.size)
        val end=start+receipts.length()
        require(result.getString("after")==order[end-1]&&result.getBoolean("complete")== (end==order.size))
        return JSONObject().put("revision",result.getString("revision")).put("after",result.getString("after"))
            .put("complete",result.getBoolean("complete")).put("namespace",namespace).put("baseline",baseline)
            .put("sourceDigest",sourceDigest)
    }
}

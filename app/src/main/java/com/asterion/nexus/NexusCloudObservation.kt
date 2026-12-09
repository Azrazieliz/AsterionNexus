package com.asterion.nexus

import org.json.JSONObject

/** A provider checksum is evidence of transport identity, not a substitute
 * for SHA-256 or for the captured source revision. */
internal object NexusCloudObservation {
    private val P=NexusCorpusProtocol
    fun checksum(details:JSONObject)=details.optString("md5").lowercase(java.util.Locale.ROOT)
        .takeIf{it.matches(Regex("^[0-9a-f]{32}$"))}.orEmpty()
    /** Reuse already verified bytes only after matching the actual captured
     * source identity and provider checksum. Ordinary metadata without a
     * checksum remains readable but never qualifies for retained-byte reuse. */
    fun retainedByteIdentity(entry:NexusCorpusInventory.Entry,details:JSONObject,sha:String?):String?{
        requireExact(entry,details,false)
        if(sha==null||!P.sha.matches(sha)||entry.bytes<=0||entry.md5.isEmpty())return null
        requireExact(entry,details,true)
        return sha
    }
    fun requireExact(entry:NexusCorpusInventory.Entry,details:JSONObject,verification:Boolean){
        val checksum=checksum(details)
        val modified=details.optLong("server_mtime",-1)
        P.require(details.optString("path")==entry.path&&details.optInt("isdir",0)==0&&
            details.optLong("fs_id",-1)==entry.fsId&&details.optLong("size",-1)==entry.bytes&&
            (if(verification)entry.md5.isNotEmpty()&&entry.md5==checksum else entry.md5.isEmpty()||entry.md5==checksum)&&
            (entry.modified<=0||modified==entry.modified),"STALE","Cloud source changed since retained observation")
    }
}

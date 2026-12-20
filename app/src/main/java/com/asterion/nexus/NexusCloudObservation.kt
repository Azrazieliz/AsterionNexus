package com.asterion.nexus

import com.openlocal.office.core.FgCloudRevision
import org.json.JSONObject

/** A provider checksum is evidence of transport identity, not a substitute
 * for SHA-256 or for the captured source revision. */
internal object NexusCloudObservation {
    private val P=NexusCorpusProtocol
    fun checksum(details:JSONObject)=FgCloudRevision.checksum(details.opt("md5") as? String).orEmpty()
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
        val modified=FgCloudRevision.number(details,"server_mtime",-1L)
        P.require(details.opt("path")==entry.path&&FgCloudRevision.number(details,"isdir",-1L)==0L&&
            entry.fsId>0&&entry.bytes>=0&&FgCloudRevision.number(details,"fs_id",-1L)==entry.fsId&&
            FgCloudRevision.number(details,"size",-1L)==entry.bytes&&
            (if(verification)entry.md5.isNotEmpty()&&entry.md5==checksum else entry.md5.isEmpty()||entry.md5==checksum)&&
            (entry.modified<=0||modified==entry.modified),"STALE","Cloud source changed since retained observation")
    }

    /** Metadata may still be inspected without an observed clock, but cannot
     * grant a path-only byte read. An authorized open pins the actual clock
     * and any checksum already observed, even for an older metadata token. */
    fun pin(entry:NexusCorpusInventory.Entry,details:JSONObject,verification:Boolean):FgCloudRevision.Selection?{
        requireExact(entry,details,verification)
        val modified=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(details,"server_mtime",-1L))
        if(modified<=0)return null
        return FgCloudRevision.Selection(entry.path,entry.fsId,entry.bytes,modified,
            checksum(details).takeIf{it.isNotEmpty()})
    }
}

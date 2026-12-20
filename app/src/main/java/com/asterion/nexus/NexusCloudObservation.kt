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

    /** Older signed snapshots retained the byte digest and exact provider
     * identity, not a provider modification time. Hold the first clock
     * observed on descriptor open; never replace it during a byte read. */
    fun retainedRevision(path:String,fsId:Long,bytes:Long,md5:String,details:JSONObject,
                         pinned:FgCloudRevision.Selection?=null):FgCloudRevision.Selection?{
        P.require(details.opt("path")==path&&FgCloudRevision.number(details,"isdir",-1L)==0L&&
            fsId>0&&FgCloudRevision.number(details,"fs_id",-1L)==fsId&&bytes>0&&
            FgCloudRevision.number(details,"size",-1L)==bytes&&md5.isNotEmpty()&&
            checksum(details)==md5,"STALE","Verified cloud original changed")
        val milliseconds=FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(details,"server_mtime",-1L))
        if(pinned!=null){
            P.require(pinned.path==path&&pinned.objectId==fsId&&pinned.size==bytes&&pinned.md5==md5&&
                pinned.modified==milliseconds,"STALE","Cloud original changed during snapshot read")
            return pinned
        }
        // No clock has been invented. The caller can still reuse retained
        // digest-verified bytes, but cannot open a remote byte range.
        if(milliseconds<=0)return null
        return FgCloudRevision.Selection(path,fsId,bytes,milliseconds,md5)
    }

    /** Don't publish a cached block until its exact selection and original
     * grant have survived both sides of the bounded provider read. */
    fun readRetainedRange(revision:FgCloudRevision.Selection,offset:Long,count:Int,
                          check:(FgCloudRevision.Selection)->Unit,
                          read:(String,Long,Int,Long,FgCloudRevision.Selection)->ByteArray):ByteArray{
        check(revision)
        val bytes=read(revision.path,offset,count,revision.size,revision)
        P.require(bytes.size==count,"INTEGRITY","Cloud original range incomplete")
        check(revision)
        return bytes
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

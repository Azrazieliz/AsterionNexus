package com.asterion.nexus

import com.openlocal.office.core.FgCloudRevision
import org.json.JSONObject
import com.asterion.nexus.NexusDownloadV11Contract.Receipt

/** Acknowledgment and observed location absence are independent facts.
 * Once absence is durably observed, local cleanup can be retried but the
 * provider delete must never be attempted again for that request. */
internal object NexusDownloadV11RetirementRecovery {
    enum class Cause(val code:String,val terminal:String){
        ACKNOWLEDGED("provider-acknowledged","retired"),
        UNAVAILABLE("location-unavailable-cause-unverified","unavailable-unacknowledged")
    }
    data class Resolution(val cause:Cause,val path:String,val observedAt:Long)
    enum class Step { INSPECT_EXACT_OLD, CONFIRM_REQUEST_ABSENCE, LOCAL_ONLY, TERMINAL, WAIT }
    fun step(state:String):Step=when(state){
        "published"->Step.INSPECT_EXACT_OLD
        "delete-requested","delete-accepted"->Step.CONFIRM_REQUEST_ABSENCE
        "absence-proved"->Step.LOCAL_ONLY
        "held","retired","unavailable-unacknowledged"->Step.TERMINAL
        else->Step.WAIT
    }
    fun terminal(state:String)=step(state)==Step.TERMINAL
    fun cause(code:String)=Cause.entries.single{it.code==code}
    /** Record the actual target before asking the service to delete it. */
    fun request(j:JSONObject,old:Receipt,pin:FgCloudRevision.Selection){
        require(pin.objectId==old.remoteId&&pin.size==old.bytes&&pin.md5.equals(old.checksum,true))
        j.put("requestPath",pin.path).put("requestObject",pin.objectId).put("requestBytes",pin.size)
            .put("requestModified",pin.modified).put("requestChecksum",old.checksum).put("state","delete-requested")
    }
    /** Older journals did not record the actual post-organization path.
     * Their original path is usable only if the exact retained location
     * has not since changed. */
    fun requestPath(j:JSONObject,old:Receipt,retainedPath:String?):String?{
        val path=j.optString("requestPath")
        if(path.isBlank())return old.path.takeIf{it==retainedPath}
        require(path.startsWith('/')&&j.getLong("requestObject")==old.remoteId&&j.getLong("requestBytes")==old.bytes&&
            j.getString("requestChecksum").equals(old.checksum,true)&&j.getLong("requestModified")>0)
        return path
    }
    /** Retrying an unacknowledged request while the original is positively
     * present is allowed only with its original durable selected revision.
     * A provider-acknowledged request is never reissued. */
    fun mayRetryPresent(j:JSONObject,pin:FgCloudRevision.Selection):Boolean=
        j.optString("state")=="delete-requested"&&j.optString("requestPath")==pin.path&&j.optLong("requestObject")==pin.objectId&&
            j.optLong("requestBytes")==pin.size&&j.optLong("requestModified")==pin.modified&&j.optString("requestChecksum").equals(pin.md5,true)
    fun observeAbsence(j:JSONObject,path:String,observedAt:Long):Resolution{
        require(step(j.getString("state"))==Step.CONFIRM_REQUEST_ABSENCE&&path.startsWith('/')&&observedAt>0)
        val result=Resolution(if(j.getString("state")=="delete-accepted")Cause.ACKNOWLEDGED else Cause.UNAVAILABLE,path,observedAt)
        record(j,result);return result
    }
    /** A committed exact old->new CAS is independently sufficient to
     * resume its Registry cleanup, even if the source catalogue moved on.
     * Legacy commits lack an outcome row; the durable journal is the only
     * acknowledgment evidence. Never invent a historical target path. */
    fun recoverCommitted(j:JSONObject,old:Receipt,retainedPath:String?,committed:Resolution?,now:Long):Resolution{
        val existing=resolution(j)
        if(existing!=null&&committed!=null)require(existing==committed)
        val result=committed?:existing?:Resolution(
            if(j.optString("state")=="delete-accepted")Cause.ACKNOWLEDGED else Cause.UNAVAILABLE,
            requestPath(j,old,retainedPath).orEmpty(),now)
        if(committed==null&&existing==null)j.put("legacyCommittedRecovered",true)
        record(j,result);return result
    }
    fun record(j:JSONObject,result:Resolution){
        require((result.path.isEmpty()||result.path.startsWith('/'))&&result.observedAt>0)
        val old=resolution(j)
        if(old!=null)require(old==result){"Retirement outcome may not be rewritten"}
        j.put("absenceOutcome",result.cause.code).put("absencePath",result.path).put("absenceObservedAt",result.observedAt).put("state","absence-proved")
    }
    fun resolution(j:JSONObject):Resolution?=if(!j.has("absenceOutcome"))null else
        Resolution(cause(j.getString("absenceOutcome")),j.getString("absencePath"),j.getLong("absenceObservedAt")).also{
            require((it.path.isEmpty()||it.path.startsWith('/'))&&it.observedAt>0)}
}

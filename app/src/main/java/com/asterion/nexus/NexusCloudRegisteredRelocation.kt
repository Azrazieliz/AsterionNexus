package com.asterion.nexus

import android.content.Context
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgPermanentStorage
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.InterruptedIOException

/** Only the exact registered provider object can recover its path after an
 * external rename/move. Never use another equal-hash object, never infer a
 * negative preference or deletion from absence, and never renew a SHA proof
 * just because metadata has been independently observed. */
internal object NexusCloudRegisteredRelocation {
    private fun candidate(c:Context,old:NexusRegistry.RemoteLocation)=
        FgTeraboxSearchIndex.currentExactObjectLocation(c,old.account,old.fsId,old.length,old.md5)
            ?.takeIf{it.path!=old.path}
    fun hasObservedAlternative(c:Context,old:NexusRegistry.RemoteLocation)=
        FgTeraboxSearchIndex.hasObservedRelocationCandidate(c,old.account,old.path,old.fsId,old.length,old.md5)
    private fun active(c:Context,old:NexusRegistry.RemoteLocation):Boolean{
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Cloud read interrupted")
        val owner=FgPermanentStorage.current(c)?:return false
        return !owner.paused&&!owner.expired&&owner.browser==old.account
    }
    private fun same(a:FgCloudRevision.Selection,b:FgCloudRevision.Selection)=
        a.path==b.path&&a.objectId==b.objectId&&a.size==b.size&&a.md5==b.md5&&a.modified==b.modified
    private fun sameWork(a:NexusRegistry.RemoteLocation,b:NexusRegistry.RemoteLocation)=
        a.account==b.account&&a.fsId==b.fsId&&a.sha256==b.sha256&&a.length==b.length&&a.md5==b.md5
    /** When an exact selected new path is already known, do not consider
     * another path. The caller's live metadata need not be a complete SHA
     * readback: that proof was retained on the original unique provider ID.
     * Current provider details and current local candidate are independently
     * fenced again before making the local metadata-only compare-and-set. */
    fun recovered(c:Context,registry:NexusRegistry,old:NexusRegistry.RemoteLocation,
                  selectedPath:String?=null):NexusRegistry.RemoteLocation {
        if(!active(c,old))return old
        val hint=candidate(c,old)?:return old
        if(selectedPath!=null&&hint.path!=selectedPath||!registry.hasVerifiedCloudLocation(old))return old
        if(NexusCloudTreeOrganization.conflicts(c,old.account,listOf(old.path,hint.path)))return old
        val client=FgTeraboxClient.forScope(c,old.account)
        client.requireScope(old.account)
        val live=client.selectedFileMetadata(hint.path)
        // A stale index hint must not invalidate a genuinely readable
        // original at the retained address.
        try{hint.requireDetails(live)}catch(_:java.io.IOException){return old}
        client.requireScope(old.account)
        if(!active(c,old)||candidate(c,old)?.let{same(it,hint)}!=true||
            NexusCloudTreeOrganization.conflicts(c,old.account,listOf(old.path,hint.path)))return old
        registry.rebindVerifiedRemotePath(old,hint.path)
        val current=registry.remote(old.account,old.fsId)?:return old
        return if(current.path==hint.path&&sameWork(current,old)&&registry.hasVerifiedCloudLocation(current))current else old
    }
}

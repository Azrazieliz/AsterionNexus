package com.asterion.nexus

import android.content.Context

/** Contained pixels are evidence of a geometric relation, not evidence that
 * two compositions are the same publication member. Names, classifications,
 * and subject sets may help discover candidates but never authorize cleanup. */
internal object NexusCropPublicationAuthority {
    // Bind both exact verified objects to the same source, module, work identity,
    // edition and independently recorded logical member. A stale receipt for
    // either provider id cannot authorize deleting its current replacement.
    internal const val EXACT_MEMBER = """SELECT 1 FROM objects a JOIN bindings b ON b.object_id=a.id
        JOIN works w ON w.id=b.work_id JOIN works w2 ON w2.source_id=w.source_id AND w2.module=w.module
            AND w2.identity=w.identity AND w2.edition=w.edition
        JOIN bindings b2 ON b2.work_id=w2.id AND b2.member_id=b.member_id
        JOIN objects z ON z.id=b2.object_id AND z.account=a.account
        WHERE a.account=? AND a.remote_id=? AND a.bytes=? AND lower(a.checksum)=? AND a.sha=?
            AND z.remote_id=? AND z.bytes=? AND lower(z.checksum)=? AND z.sha=?
            AND a.valid=1 AND z.valid=1 AND a.verified_at>0 AND z.verified_at>0
            AND b.verified_at>0 AND b2.verified_at>0 AND a.remote_id<>z.remote_id AND a.sha<>z.sha
            AND length(w.identity)>0 AND length(w.edition)>0 AND length(b.member_id)>0 LIMIT 1"""

    fun proved(c:Context,a:NexusCloudOperations.Remote,aSha:String,z:NexusCloudOperations.Remote,zSha:String):Boolean{
        if(a.account!=z.account||a.fsId==z.fsId||aSha==zSha)return false
        return NexusDownloadV11Store(c).use{store->
            store.readableDatabase.rawQuery(EXACT_MEMBER,arrayOf(a.account,a.fsId.toString(),a.bytes.toString(),a.md5,aSha,
                z.fsId.toString(),z.bytes.toString(),z.md5,zSha)).use{it.moveToFirst()}
        }
    }
}

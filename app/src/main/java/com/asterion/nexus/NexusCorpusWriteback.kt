package com.asterion.nexus

import android.content.Context
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.NexusCorpusCanonicalTags
import org.json.JSONObject

/** Historical receipt lookup only. No new Fusion writes are exposed. */
internal object NexusCorpusWriteback{
    private val P=NexusCorpusProtocol
    private fun validate(c:Context,body:JSONObject){
        P.require(body.getString("canonicalAuthority")==P.AUTHORITY&&
            body.getString("authorityEpoch")==NexusCorpusConsent.epoch(c),"STALE","Canonical authority changed")
    }
    private fun key(body:JSONObject):String{
        val key=P.text(body,"idempotencyKey",256)
        P.require(key.matches(Regex("^[A-Za-z0-9._:-]{1,256}$")),"SCHEMA","Invalid canonical idempotency key")
        return key
    }
    private fun owner(p:NexusPartnerBridge.Partner)=P.digest(p.pkg+":"+p.signer)
    private fun helper(c:Context):LocalDatabase{
        P.require(c.getDatabasePath("ailm_android.sqlite").isFile,"UNAVAILABLE","Existing Fusion authority unavailable")
        return LocalDatabase(c)
    }
    fun status(c:Context,p:NexusPartnerBridge.Partner,b:JSONObject):JSONObject{
        validate(c,b);val key=key(b)
        val digest=P.text(b,"mutationDigest",64)
        P.require(P.sha.matches(digest),"SCHEMA","Exact mutation digest required")
        // Read a prior receipt for this same certificate even if the
        // write grant has expired; never execute from a status request.
        NexusPartnerBridge.requireCorpusApproval(c,p)
        return helper(c).use{h->NexusCorpusCanonicalTags(h).status(NexusCorpusConsent.epoch(c),owner(p),key,digest)}
    }
}

package com.asterion.nexus

import org.json.JSONObject

/** Reuse is allowed across asset directories only for exact, publisher-
 * declared path-independent resources with verified prior original bytes.
 * Relative-path package members, cards and geometry documents still follow
 * their ordinary specialist construction and readback. */
internal object NexusDownloadV11SharedResource {
    data class Proof(val sha:String,val bytes:Long,val identity:String,val version:String,val compatibility:String?)
    // Publisher object ordering is not a compatibility difference. Preserve
    // array order, all keys and typed values, and never conflate malformed
    // declarations with an intentionally absent compatibility description.
    private fun validCompatibility(o:JSONObject)=!o.has("compatibility")||o.opt("compatibility") is JSONObject
    private fun compatibility(o:JSONObject)=o.optJSONObject("compatibility")?.let(NexusCorpusProtocol::canonical)
    private fun sameCompatibility(o:JSONObject,p:Proof)=validCompatibility(o)&&compatibility(o)==p.compatibility
    private fun independent(o:JSONObject)=o.opt("requiredRelativePath")==false
    fun proof(work:NexusDownloadV11Contract.Work,member:NexusDownloadV11Contract.Member):Proof? {
        if(work.module!="3D Assets"||!work.completeInventory)return null
        // A geometry document's actual relative URIs are authoritative,
        // even if another publisher flag calls a companion path-independent.
        // Leave those packages intact until their external resource resolver
        // can prove the shared object is usable at the actual requested path.
        if(work.members.any{it.name.substringAfterLast('.').lowercase() in setOf("gltf","glb")})return null
        val dependencies=JSONObject(work.metadata).optJSONArray("resolvedDependencies")
        if(dependencies!=null&&(0 until dependencies.length()).any{
            dependencies.optJSONObject(it)?.let{d->d.optString("scope")!="base"&&d.optString("memberId")==member.id&&
                (!d.has("requiredRelativePath")||d.optBoolean("requiredRelativePath",true))}==true
        })return null
        val facts=JSONObject(member.metadata)
        if(!independent(facts)||!validCompatibility(facts)||
            facts.optBoolean("publisherRelativePathInvalid")||
            facts.optString("assetKind")=="koikatsu-card"||
            member.name.substringAfterLast('.').lowercase() in setOf("gltf","glb"))return null
        val hash=member.sha256?.lowercase()?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}?:return null
        val bytes=member.bytes?.takeIf{it>0}?:return null
        val identity=facts.optString("resourceIdentity").takeIf{it.isNotBlank()}?:return null
        val version=facts.optString("version").takeIf{it.isNotBlank()}?:return null
        return Proof(hash,bytes,identity,version,compatibility(facts))
    }

    /** Must still verify the returned remote receipt under the current
     * account before attaching it to a new membership. */
    fun candidates(store:NexusDownloadV11Store,account:String,proof:Proof):List<NexusDownloadV11Store.Published>{
        val retained=store.lookupReceipts(proof.sha,proof.bytes).filter{it.account==account}
        if(retained.isEmpty())return emptyList()
        val out=mutableListOf<NexusDownloadV11Store.Published>()
        for(receipt in retained){
            val sql="""SELECT b.member_id,b.metadata FROM bindings b JOIN objects o ON o.id=b.object_id
                JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
                JOIN works w ON w.id=m.work_id WHERE o.account=? AND o.remote_id=? AND o.valid=1 AND o.sha=? AND o.bytes=?
                AND b.verified_at>0 AND m.active=1 AND m.removed=0 AND w.removed=0 AND w.module='3D Assets'"""
            store.readableDatabase.rawQuery(sql,arrayOf(account,receipt.remoteId.toString(),proof.sha,proof.bytes.toString())).use{rows->
                while(rows.moveToNext()){
                    val metadata=runCatching{JSONObject(rows.getString(1))}.getOrNull()?:continue
                    val resource=metadata.optJSONObject("verifiedResource")?:continue
                    if(!matches(resource,proof))continue
                    out.add(NexusDownloadV11Store.Published(listOf(rows.getString(0)),receipt,metadata.toString()))
                    break
                }
            }
        }
        return out
    }

    private fun matches(resource:JSONObject,p:Proof)=independent(resource)&&
        resource.optString("identity")==p.identity&&resource.optString("version")==p.version&&
        resource.optString("sha256")==p.sha&&resource.opt("bytes").let{(it is Long||it is Int)&&(it as Number).toLong()==p.bytes}&&
        sameCompatibility(resource,p)

    /** Preserve independent typed historical readback, but bind to the new
     * requested resource member and its source declaration. No new file. */
    fun attach(work:NexusDownloadV11Contract.Work,member:NexusDownloadV11Contract.Member,
               retained:NexusDownloadV11Store.Published):NexusDownloadV11Store.Published{
        val proof=checkNotNull(proof(work,member))
        require(retained.receipt.sha256.equals(proof.sha,true)&&retained.receipt.bytes==proof.bytes)
        val facts=JSONObject(retained.metadata)
        val resource=facts.getJSONObject("verifiedResource")
        require(matches(resource,proof))
        val metadata=JSONObject(work.metadata).put("member",JSONObject(member.metadata)).put("relativePath",member.relativePath)
            .put("verifiedResource",JSONObject(resource.toString()).put("memberId",member.id).put("relativePath",member.relativePath))
            .put("sharedResourceFrom",JSONObject().put("remoteId",retained.receipt.remoteId).put("memberIds",org.json.JSONArray(retained.memberIds)))
            .put("installationVerified",false).put("renderingVerified",false)
        return NexusDownloadV11Store.Published(listOf(member.id),retained.receipt,metadata.toString())
    }
}

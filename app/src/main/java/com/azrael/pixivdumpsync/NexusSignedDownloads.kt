package com.azrael.pixivdumpsync

import android.app.DownloadManager
import android.content.Context
import org.json.JSONObject
import com.asterion.nexus.NexusControlDownloadAuthority
import com.asterion.nexus.NexusDownloadV11Runtime
import com.asterion.nexus.NexusDownloadV11Store
import com.asterion.nexus.NexusCorpusProtocol
import com.openlocal.office.core.FgPermanentStorage

/** Signed Control one-offs enter the ordinary native Download agents. Previous legacy receipts are queried/cancelled only; no new legacy engine is started. */
internal object NexusSignedDownloads {
    const val ACTION = "download.enqueue"
    private const val CONTROL = "com.asterion.control"
    private val browserId = Regex("browser-[a-f0-9-]{36}")
    private val lock = Any()

    private fun result(id: String, ok: Boolean, status: String, reason: String? = null) =
        JSONObject().put("request_id", id).put("ok", ok).put("status", status).apply {
            reason?.let { put("reason", it) }
        }

    private fun approved(context:Context,uid:Int):AsterionPeerTrust.Peer? =
        AsterionPeerTrust.verifiedCaller(context,uid)?.takeIf{it.pkg==CONTROL&&it.approved}

    private fun receipts(context:Context)=context.getSharedPreferences("nexus_control_downloader_receipts_v1",Context.MODE_PRIVATE)
    private fun pendingKey(id:String)="native-pending:$id"
    private fun pending(context:Context,id:String):JSONObject?=receipts(context).getString(pendingKey(id),null)?.let{JSONObject(it)}
    private fun hold(context:Context,id:String,urlHash:String,module:String?,reason:String,recoverable:JSONObject?=null,signer:String?=null):JSONObject{
        val row=JSONObject().put("urlSha256",urlHash).put("module",module?:JSONObject.NULL).put("reason",reason)
        if(recoverable!=null&&signer!=null){row.put("recoverable",recoverable).put("signer",signer)}
        check(receipts(context).edit().putString(pendingKey(id),row.toString()).commit())
        return result(id,true,"awaiting_approval",reason)
    }

    @JvmStatic fun submit(context:Context,uid:Int,id:String,raw:String):JSONObject=synchronized(lock){
        val policy=NexusControlDownloadAuthority
        if(!browserId.matches(id)||raw.length>4096)return@synchronized result(id,false,"rejected","invalid_browser_download_request")
        val peer=approved(context,uid)?:return@synchronized result(id,false,"rejected","nexus_download_peer_approval_required")
        val payload=runCatching{JSONObject(raw)}.getOrNull()?:return@synchronized result(id,false,"rejected","invalid_download_payload")
        if(payload.keys().asSequence().toSet() !in setOf(setOf("url"),setOf("url","module"))||payload.opt("url") !is String||
            (payload.has("module")&&payload.opt("module") !is String))return@synchronized result(id,false,"rejected","invalid_download_payload")
        val url=payload.getString("url")
        if(url.length>3500||!url.startsWith("https://")||!SearchRanking.validUrl(url))return@synchronized result(id,false,"rejected","verified_https_original_required")
        val urlHash=NexusCorpusProtocol.digest(url)
        val selectedModule=payload.optString("module").takeIf{payload.has("module")}
        val legacy=receipts(context).getString(id,null)
        if(legacy!=null){
            if(legacy!=AsterionDownloadIPC.identifier(url,"ASSETS",CONTROL))return@synchronized result(id,false,"rejected","request_id_collision")
            return@synchronized report(context,id,legacy)
        }
        val oldPending=pending(context,id)
        if(oldPending!=null&&(oldPending.getString("urlSha256")!=urlHash||oldPending.has("module")&&oldPending.optString("module", "").takeIf{it.isNotBlank()&&it!="null"}!=selectedModule))return@synchronized result(id,false,"rejected","request_id_collision")
        if(oldPending?.optString("reason")=="cancelled")return@synchronized result(id,true,"cancelled")
        val nativeId=policy.id(id)
        try{
            NexusDownloadV11Store(context).use{store->
                val existing=store.controlRequest(nativeId)
                if(existing!=null){
                    val original=policy.facts(existing)
                    if(original.getString("urlSha256")!=urlHash||original.getString("signer")!=peer.digest||
                        (payload.has("module")&&payload.getString("module")!=existing.module))
                        return@synchronized result(id,false,"rejected","request_id_collision")
                    if(existing.enabled)runCatching{NexusDownloadV11Runtime.kick(context)}
                    return@synchronized nativeReport(context,id,store,existing)
                }
                // A credential-bearing URL is not silently persisted in the
                // native catalogue or replayed without the owner reviewing
                // its exact original through Nexus's existing ingress.
                if(!policy.publicExact(url))return@synchronized hold(context,id,urlHash,selectedModule,"public_exact_url_required_review_in_nexus")
                val module=if(payload.has("module"))payload.getString("module") else policy.infer(url)
                if(module==null)return@synchronized hold(context,id,urlHash,selectedModule,"receiving_module_required")
                if(module=="Torrents")return@synchronized hold(context,id,urlHash,selectedModule,"receiving_member_selection_required")
                if(module !in store.modules())return@synchronized hold(context,id,urlHash,selectedModule,"receiving_module_unavailable")
                val owner=FgPermanentStorage.current(context)?:return@synchronized hold(context,id,urlHash,selectedModule,"verified_permanent_account_required",payload,peer.digest)
                val requested=policy.objective(id,url,module,peer.digest,owner.browser)
                val admitted=store.registerControlRequest(requested)
                receipts(context).edit().remove(pendingKey(id)).apply()
                // The durable objective, not a process-local enqueue result,
                // is the authority. Ordinary persistent wake recovers a
                // killed or interrupted call without a second request.
                runCatching{NexusDownloadV11Runtime.kick(context)}
                return@synchronized nativeReport(context,id,store,admitted)
            }
        }catch(_:Exception){return@synchronized result(id,false,"outcome_unknown","query_existing_native_download_receipt")}
    }

    @JvmStatic fun operation(context:Context,uid:Int,id:String,cancel:Boolean):JSONObject?=synchronized(lock){
        if(!browserId.matches(id))return@synchronized null
        val policy=NexusControlDownloadAuthority
        val peer=approved(context,uid)
        val legacy=receipts(context).getString(id,null)
        if(legacy!=null){
            if(peer==null)return@synchronized result(id,false,"rejected","nexus_download_peer_approval_required")
            // Legacy receipts remain independently recoverable even when a
            // native catalogue migration is currently unavailable.
            val cancelled=cancel&&AsterionDownloadWorker.cancelQueued(context,legacy,CONTROL)
            return@synchronized report(context,id,legacy).apply{if(cancel&&!cancelled&&optString("status")!="cancelled")put("reason","legacy_engine_already_running_or_terminal")}
        }
        NexusDownloadV11Store(context).use{store->
            val native=store.controlRequest(policy.id(id))
            if(native!=null){
                if(peer==null||policy.facts(native).getString("signer")!=peer.digest)return@synchronized result(id,false,"rejected","nexus_download_peer_approval_required")
                if(cancel&&store.status(policy.workId(native.id)).state!="complete"&&store.stopControlRequest(native.id))policy.note(context,native.id,"cancelled")
                if(!cancel&&native.enabled)runCatching{NexusDownloadV11Runtime.kick(context)}
                return@synchronized nativeReport(context,id,store,checkNotNull(store.controlRequest(native.id)))
            }
        }
        val previous=pending(context,id)
        if(previous!=null){
            if(peer==null)return@synchronized result(id,false,"rejected","nexus_download_peer_approval_required")
            if(cancel){
                // Retire any stored public intent; keep the exact ID/hash tombstone.
                previous.remove("recoverable");previous.remove("signer")
                if(!receipts(context).edit().putString(pendingKey(id),previous.put("reason","cancelled").toString()).commit())
                    return@synchronized result(id,false,"outcome_unknown","cancel_state_not_persisted")
                return@synchronized result(id,true,"cancelled")
            }
            val reason=previous.getString("reason")
            // A previously admitted public one-off held only because the owner
            // had no verified permanent account can continue from its exact
            // durable request; no new browser send or invented destination.
            if(reason=="verified_permanent_account_required"&&previous.optString("signer")==peer.digest&&
                FgPermanentStorage.current(context)!=null){
                previous.optJSONObject("recoverable")?.let{return@synchronized submit(context,uid,id,it.toString())}
            }
            return@synchronized if(reason=="cancelled")result(id,true,"cancelled") else result(id,true,"awaiting_approval",reason)
        }
        null
    }

    internal fun revokeNative(c:Context)=synchronized(lock){
        val policy=NexusControlDownloadAuthority
        NexusDownloadV11Store(c).use{store->store.controlRequests().filter{it.enabled}.forEach{request->
            if(store.stopControlRequest(request.id))policy.note(c,request.id,"cancelled")
        }}
        val retained=receipts(c);val editor=retained.edit()
        for((key,value) in retained.all){if(!key.startsWith("native-pending:")||value !is String)continue
            val row=runCatching{JSONObject(value)}.getOrNull()?:continue
            row.remove("recoverable");row.remove("signer");row.put("reason","cancelled");editor.putString(key,row.toString())
        }
        check(editor.commit()){"Control pending revocation could not be persisted"}
    }
    @JvmStatic fun receivingModules(c:Context):org.json.JSONArray=NexusDownloadV11Store(c).use{org.json.JSONArray(it.modules().filter{module->module!="Torrents"})}
    @JvmStatic fun nativeEvidence(c:Context):JSONObject=NexusDownloadV11Store(c).use{it.controlBridgeEvidence()}
    private fun nativeReport(c:Context,id:String,store:NexusDownloadV11Store,request:NexusDownloadV11Store.Objective):JSONObject{
        val policy=NexusControlDownloadAuthority;val state=store.status(policy.workId(request.id));val note=policy.note(c,request.id)
        val publication=store.controlPublication(request)
        val status=when{
            publication!=null->"completed"
            state.state=="complete"&&state.inventoryComplete->"outcome_unknown"
            !request.enabled&&note in setOf("cancelled","original_removed")->"cancelled"
            !request.enabled->"awaiting_approval"
            !policy.current(c,request)->"needs_auth"
            state.state=="in-progress"->"running"
            else->"queued"
        }
        val reason=when{
            status=="awaiting_approval"->note?.takeIf{it in setOf("selection_required","exact_original_unresolved")}?:"native_request_stopped_outcome_unconfirmed"
            status=="cancelled"&&note=="original_removed"->note
            status=="needs_auth"->"permanent_account_or_peer_authority_unavailable"
            status in setOf("queued","running")&&!com.asterion.nexus.NexusControlRouteObservation.status(c).optBoolean("control_owner_verified")->"waiting_for_authenticated_control_route"
            status=="queued"&&state.state=="unknown"->"resolving_exact_original"
            status=="queued"&&state.error!=null->"native_retry_pending"
            else->null
        }
        return result(id,status!="outcome_unknown",status,reason).put("engine_receipt",policy.workId(request.id)).put("architecture","native-download-v11")
            .put("receiving_module",request.module).put("bytes_received",state.stagedBytes).put("members_total",publication?.getLong("members")?:state.total.toLong()).put("members_verified",publication?.getLong("members")?:state.verified.toLong())
            .apply{if(publication!=null)put("publication",publication)}
    }

    private fun report(context: Context, id: String, hash: String): JSONObject {
        val receipt = InterAppDownloadDb(context).use { it.receipt(hash, CONTROL) }
            ?: return result(id, false, "outcome_unknown", "downloader_request_not_observed")
        val status = when (receipt.state) {
            "PENDING", "RETRY" -> "queued"
            "WAITING_APPROVAL" -> "awaiting_approval"
            "QUEUED" -> "running"
            "COMPLETED" -> "completed"
            "CANCELLED" -> "cancelled"
            "NEEDS_AUTH" -> "needs_auth"
            "ERROR" -> "failed"
            else -> "outcome_unknown"
        }
        val answer = result(id, status !in setOf("failed", "outcome_unknown"), status)
            .put("engine_receipt", hash).put("retry_attempts", receipt.attempts)
        if (receipt.downloadId > 0) {
            val manager = context.getSystemService(DownloadManager::class.java)
            runCatching {
                manager?.query(DownloadManager.Query().setFilterById(receipt.downloadId))?.use { row ->
                    if (row.moveToFirst()) {
                        val received = row.getLong(row.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        val total = row.getLong(row.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                        if (received >= 0) answer.put("bytes_received", received)
                        if (total >= 0) answer.put("total_bytes", total)
                    }
                }
            }
        }
        return answer
    }
}

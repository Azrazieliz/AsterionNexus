package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import android.os.Process
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.*

/** Uses the existing Asterion v1 Binder contract. No generic remote command,
 * arbitrary intent, credential export or separate Control transport. */
object NexusPartnerBridge {
    private const val PREF="nexus_partner_consent_v1"
    private const val MAX_REPLY=8192
    private const val MAX_LEASE_MS=10*60*1000L
    private val pool=ThreadPoolExecutor(1,2,30,TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(4),ThreadPoolExecutor.AbortPolicy())
    data class Partner(val pkg:String,val label:String,val signer:String,val approved:Boolean)
    data class Action(val name:String,val intent:String,val media:List<String>,val maxBytes:Long,val assetContract:Boolean)
    private val leaseStates=setOf("SUBMITTED","RUNNING","UNKNOWN","ACCEPTED")
    private val reconcileStates=leaseStates+"REPORTED"
    private val inFlight=ConcurrentHashMap.newKeySet<String>()
    data class Output(val key:String,val sha:String,val locationId:Long,val length:Long,val mime:String)
    data class Operation(val id:String,val pkg:String,val signer:String,val action:String,val sha:String,
                         val mime:String,val expires:Long,val status:String,val message:String,
                         val locationId:Long=0,val account:String="",val sourceKind:String="",val length:Long=0,
                         val manifest:String="",val outputs:List<Output> = emptyList(),val intent:String="")
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,0)
    private fun authority(pkg:String)=pkg+".asterion.bridge"
    private fun signer(c:Context,pkg:String):String{
        val info=c.packageManager.getPackageInfo(pkg,PackageManager.GET_SIGNING_CERTIFICATES)
        val signatures=info.signingInfo?.apkContentsSigners?:error("Signing certificate unavailable")
        check(signatures.size==1){"Unexpected signing certificate count"}
        return MessageDigest.getInstance("SHA-256").digest(signatures.single().toByteArray())
            .joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    private fun requireProvider(c:Context,pkg:String):String{
        require(pkg.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")))
        check(pkg!=c.packageName){"Cannot call own bridge"}
        val info=c.packageManager.resolveContentProvider(authority(pkg),0)?:error("Partner provider unavailable")
        check(info.packageName==pkg&&info.exported){"Unexpected provider identity"}
        return signer(c,pkg)
    }
    // Donor identities, not a label or Asterion-wide prefix match. Keep
    // independent apps (notably KK and Control) on their signed contracts.
    private val integrated=setOf("com.asterion.art","com.asterion.art.reconstruction",
        "com.ailm.android","com.azrael.pixivdumpsync","com.openlocal.office","com.asterion.rounder")
    internal fun externalTarget(pkg:String)=pkg !in integrated

    // Do not erase an old approval or require the donor APK to remain
    // installed in order to revoke it. This list cannot authorize a send.
    internal fun previousApprovals(c:Context):List<Partner> = integrated.mapNotNull{pkg->
        prefs(c).getString("allow:"+pkg,null)?.takeIf{it.isNotBlank()}?.let{Partner(pkg,"Previous approval",it,true)}
    }
    fun discover(c:Context):List<Partner>{
        val launch=Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return c.packageManager.queryIntentActivities(launch,0).mapNotNull{entry->
            val pkg=entry.activityInfo.packageName
            if(pkg==c.packageName||!externalTarget(pkg))return@mapNotNull null
            val sig=runCatching{requireProvider(c,pkg)}.getOrNull()?:return@mapNotNull null
            Partner(pkg,entry.loadLabel(c.packageManager).toString().take(100),sig,prefs(c).getString("allow:"+pkg,"")==sig)
        }.distinctBy{it.pkg}.sortedBy{it.label}.take(100)
    }
    /** Called only by foreground local confirmation UI. Not a bridge action. */
    @Synchronized fun approve(c:Context,p:Partner,allowed:Boolean){
        require(!allowed||externalTarget(p.pkg)){"This workflow is integrated in Nexus"}
        val sig=if(allowed)requireProvider(c,p.pkg).also{check(it==p.signer){"Partner signer changed"}} else ""
        check(prefs(c).edit().putString("allow:"+p.pkg,sig).commit()){"Approval not saved"}
        if(!allowed){
            NexusCorpusConsent.revokePartner(c,p.pkg)
            allReceipts(c).filter{it.pkg==p.pkg&&it.status in reconcileStates}.forEach{
                persist(c,it.copy(status="REVOKED",message="Local approval revoked"))
                revoke(c,it)
            }
        }
    }
    private fun approved(c:Context,pkg:String,expected:String){
        check(expected==requireProvider(c,pkg)&&prefs(c).getString("allow:"+pkg,"")==expected){"Local approval unavailable or signer changed"}
    }
    /** A separate collection authorization still has to be present. Reuse
     * the owner's actual installed-certificate approval, never payload identity. */
    /** The embedded runtime is this application, not an installed partner.
     * Each actual collection still requires an independent owner grant. */
    internal fun embeddedOwner(c:Context):Partner =
        Partner(c.packageName,"Embedded Asterion",signer(c,c.packageName),true)
    internal fun requireCorpusApproval(c:Context,p:Partner){
        check(p.approved)
        if(p.pkg==c.packageName){
            check(p.signer==signer(c,c.packageName)){"Embedded host certificate changed"}
        }else approved(c,p.pkg,p.signer)
    }
    internal fun corpusCaller(c:Context,uid:Int):Partner{
        check(uid==android.os.Process.myUid()){"Corpus access belongs to the embedded Nexus runtime"}
        return embeddedOwner(c)
    }
    private fun call(c:Context,pkg:String,sig:String,method:String,args:Bundle,seconds:Long):JSONObject{
        approved(c,pkg,sig)
        val future=pool.submit<Bundle?>{
            approved(c,pkg,sig)
            val reply=c.contentResolver.call(Uri.parse("content://"+authority(pkg)),method,null,args)
            approved(c,pkg,sig);reply
        }
        try{
            val bundle=future.get(seconds,TimeUnit.SECONDS)?:error("Partner returned no reply")
            val raw=bundle.getString("result_json","")
            check(raw.isNotEmpty()&&raw.length<=MAX_REPLY){"Invalid partner response"}
            return JSONObject(raw)
        }catch(e:Exception){future.cancel(true);pool.purge();throw e}
    }
    fun capabilities(c:Context,p:Partner):List<Action>{
        val pack=call(c,p.pkg,p.signer,"asterion.v1.capabilities",Bundle().apply{putInt("protocol_version",1)},4)
        if(pack.has("ok")&&!pack.optBoolean("ok")){
            if(pack.optString("reason") in setOf("access_denied","caller_denied","authorization_required"))
                throw SecurityException("The partner app has not authorized this request")
            error("The partner app could not provide capabilities")
        }
        require(pack.optInt("pack_version",0) in 1..1000){"Unsupported capability pack"}
        val actions=pack.optJSONArray("actions")?:error("Missing partner actions")
        require(actions.length()<=80)
        return buildList{
            for(i in 0 until actions.length()){
                val row=actions.optJSONObject(i)?:continue
                val name=row.optString("name");val intent=row.optString("intent")
                if(!name.matches(Regex("[a-z][a-z0-9_.-]{0,79}"))||!intent.matches(Regex("[a-z][a-z0-9_.-]{0,79}")))continue
                val types=row.optJSONArray("media_types")
                val media=if(types==null||types.length()>40)emptyList() else (0 until types.length()).map{types.optString(it)}
                    .filter{it.matches(Regex("[a-z0-9.+-]+/([a-z0-9.+-]+|\\*)"))}
                val limit=row.optLong("max_bytes",0).coerceIn(0,128L*1024*1024*1024)
                val contract=row.optString("contract_version")=="asterion.asset-action.v1"&&
                    row.optBoolean("read_only_uri_grant")&&intent in setOf("asset.import","asset.reference","character.render")&&media.isNotEmpty()&&limit>0
                add(Action(name,intent,media,limit,contract))
            }
        }.distinctBy{it.name}
    }
    fun supports(action:Action,item:NexusRegistry.Item):Boolean=action.assetContract&&item.length<=action.maxBytes&&
        action.media.any{it==item.mime||(it.endsWith("/*")&&item.mime.startsWith(it.substringBefore('/')+"/"))}
    private fun directory(c:Context)=File(c.filesDir,"nexus-partner-receipts").apply{
        check(isDirectory||mkdirs()||isDirectory)
    }
    private fun receipt(c:Context,id:String):AtomicFile{
        require(id.matches(Regex("[0-9a-f-]{36}")))
        return AtomicFile(File(directory(c),id+".json"))
    }
    private fun persist(c:Context,op:Operation):Operation{
        val outputs=JSONArray()
        op.outputs.forEach{outputs.put(JSONObject().put("key",it.key).put("sha",it.sha)
            .put("location",it.locationId).put("length",it.length).put("mime",it.mime))}
        val j=JSONObject().put("version",2).put("id",op.id).put("package",op.pkg).put("signer",op.signer)
            .put("action",op.action).put("sha",op.sha).put("mime",op.mime).put("expires",op.expires)
            .put("status",op.status).put("message",op.message.take(200)).put("location",op.locationId)
            .put("account",op.account).put("source_kind",op.sourceKind).put("length",op.length)
            .put("manifest",op.manifest).put("outputs",outputs).put("intent",op.intent)
        val f=receipt(c,op.id);val out=f.startWrite()
        try{out.write(j.toString().toByteArray(Charsets.UTF_8));f.finishWrite(out)}
        catch(e:Exception){f.failWrite(out);throw e}
        return op
    }
    private fun load(c:Context,id:String):Operation{
        val bytes=receipt(c,id).readFully()
        require(bytes.size<=32768)
        val j=JSONObject(String(bytes,Charsets.UTF_8))
        check(j.getInt("version") in 1..2&&j.getString("id")==id)
        val outputs=j.optJSONArray("outputs")?:JSONArray()
        require(outputs.length()<=32)
        return Operation(id,j.getString("package"),j.getString("signer"),j.getString("action"),j.getString("sha"),
            j.getString("mime"),j.getLong("expires"),j.getString("status"),j.optString("message"),
            j.optLong("location"),j.optString("account"),j.optString("source_kind"),j.optLong("length"),
            j.optString("manifest"),(0 until outputs.length()).map{i->
                val o=outputs.getJSONObject(i)
                Output(o.getString("key"),o.getString("sha"),o.getLong("location"),o.getLong("length"),o.getString("mime"))
            },j.optString("intent"))
    }
    private fun allReceipts(c:Context):Sequence<Operation> =
        directory(c).listFiles().orEmpty().asSequence().filter{it.name.matches(Regex("[0-9a-f-]{36}\\.json"))}
            .sortedByDescending{it.lastModified()}.mapNotNull{runCatching{load(c,it.nameWithoutExtension)}.getOrNull()}
    fun history(c:Context,limit:Int=80):List<Operation>{
        require(limit in 1..200)
        return allReceipts(c).take(limit).toList()
    }
    /** A companion's verified character-render receipt is distinct from an
     * ordinary import/reference output. Reopen only an exact card binding,
     * a single actual GLB and an independently reverified output. Legacy
     * receipts lacking the typed render intent are never adopted. */
    internal fun renderedCard(c:Context,item:NexusRegistry.Item):NexusCardRenderCache.Model?{
        return allReceipts(c).filter{op->
            op.status=="VERIFIED"&&op.intent=="character.render"&&op.manifest.isNotBlank()&&
                op.sha==item.sha256&&op.length==item.length&&op.locationId==item.locationId&&op.account==item.accountKey&&
                op.outputs.size==1&&op.outputs.single().mime=="model/gltf-binary"&&op.outputs.single().locationId==0L
        }.mapNotNull{op->runCatching{
            approved(c,op.pkg,op.signer)
            val out=op.outputs.single()
            NexusCardRenderCache.verified(c,op.id,out.sha,out.length)
        }.getOrNull()}.firstOrNull()
    }

    fun grantUri(c:Context,id:String):Uri=Uri.parse("content://"+c.packageName+".library/grant/"+id)
    /** Provider validates the lease on every new query/open, even if Android
     * still holds a stale URI grant after an app crash or reboot. */
    private fun exactItem(c:Context,op:Operation):NexusRegistry.Item{
        // V1 receipts were content-only grants. Never silently migrate their
        // authority to an arbitrary row sharing the same SHA.
        check(op.locationId>0&&op.length>0){"Legacy grant lacks a selected location; authorize again"}
        val item=NexusRegistry(c).findLocation(op.locationId,op.sha)?:error("Selected original no longer registered")
        check(item.accountKey==op.account&&item.sourceKind==op.sourceKind&&item.length==op.length&&item.mime==op.mime){"Selected source changed"}
        return item
    }
    @JvmStatic @Synchronized fun grantedItem(c:Context,id:String,uid:Int):NexusRegistry.Item{
        val op=load(c,id)
        check(System.currentTimeMillis()<op.expires&&op.status in leaseStates){"Asset grant expired or closed"}
        approved(c,op.pkg,op.signer)
        val packages=c.packageManager.getPackagesForUid(uid).orEmpty()
        check(packages.size==1&&packages.single()==op.pkg){"Asset grant caller mismatch"}
        return exactItem(c,op)
    }
    @JvmStatic fun grantedSha(c:Context,id:String,uid:Int):String=grantedItem(c,id,uid).sha256
    private fun revoke(c:Context,op:Operation){
        runCatching{c.revokeUriPermission(op.pkg,grantUri(c,op.id),Intent.FLAG_GRANT_READ_URI_PERMISSION)}
    }
    @Synchronized private fun finish(c:Context,op:Operation,status:String,message:String):Operation{
        val current=load(c,op.id)
        if(current.status=="REVOKED"||current.status !in reconcileStates)return current
        if(prefs(c).getString("allow:"+op.pkg,"")!=op.signer){
            val closed=persist(c,current.copy(status="REVOKED",message="Local approval revoked"))
            revoke(c,closed);return closed
        }
        // Keep committed readback receipts even when later output retrieval fails.
        val safeStatus=if(current.manifest.isNotEmpty()&&status in leaseStates)"REPORTED" else status
        val next=persist(c,current.copy(status=safeStatus,message=message))
        if(safeStatus !in leaseStates)revoke(c,next)
        return next
    }
    @Synchronized private fun saveManifest(c:Context,id:String,manifest:String,output:Output?=null):Operation{
        val op=load(c,id)
        check(op.status in reconcileStates&&prefs(c).getString("allow:"+op.pkg,"")==op.signer){"Operation authorization ended"}
        check(op.manifest.isEmpty()||op.manifest==manifest){"Partner changed its verified result"}
        val outputs=if(output==null)op.outputs else op.outputs.filterNot{it.key==output.key}+output
        val saved=persist(c,op.copy(manifest=manifest,outputs=outputs,status="REPORTED",
            message="Partner result recorded; independent readback incomplete"))
        revoke(c,saved)
        return saved
    }
    private fun digest(value:String)=MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
    private data class ReturnRef(val uri:Uri,val sha:String,val mime:String,val length:Long,val key:String)
    private fun result(c:Context,op:Operation,reply:JSONObject):Operation{
        val payload=reply.optJSONObject("result")?:reply
        val typed=payload.optString("contract_version")=="asterion.asset-result.v1"&&
            payload.optString("request_id")==op.id&&payload.optString("trace_id")==op.id&&
            payload.optString("source_application")==op.pkg
        val status=reply.optString("status","")
        // A transport acknowledgement must be bound to this exact operation.
        // Never let an unbound reply close a durable grant or confirm a result.
        if(!typed){
            if(reply.optString("request_id")!=op.id||
                (reply.has("trace_id")&&reply.optString("trace_id")!=op.id))
                return finish(c,op,"UNKNOWN","No matching operation receipt; do not replay")
            if(status in setOf("accepted","running","cancel_requested"))
                return finish(c,op,if(status=="accepted")"ACCEPTED" else "RUNNING","Partner acknowledged request")
            if(status in setOf("failed","rejected","unsupported","cancelled","permission_denied"))
                return finish(c,op,"FAILED","Partner reported "+status)
            return finish(c,op,"UNKNOWN","No matching typed asset receipt; do not replay")
        }
        val state=payload.optString("state")
        if(state in setOf("RECEIVED","RUNNING"))return finish(c,op,"RUNNING","Typed partner receipt: "+state)
        if(state in setOf("FAILED","UNSUPPORTED","PERMISSION_DENIED","CANCELLED"))
            return finish(c,op,"FAILED","Typed partner receipt: "+state)
        if(state!="VERIFIED")return finish(c,op,"UNKNOWN","Partner outcome unresolved: "+state.take(80))
        val refs=payload.optJSONArray("output_asset_refs")
        val receipts=payload.optJSONArray("output_receipt_ids")
        if(refs==null||refs.length()==0||receipts==null||receipts.length()==0)
            return finish(c,op,"REPORTED","Partner reported verification; no independently readable output")
        require(refs.length()<=32&&receipts.length()<=64){"Partner output receipt exceeds limits"}
        val ids=(0 until receipts.length()).map{receipts.getString(it)}
        require(ids.all{it.isNotBlank()&&it.length<=256}&&ids.distinct().size==ids.size){"Invalid output receipt identifiers"}
        val returned=(0 until refs.length()).map{i->
            val ref=refs.getJSONObject(i)
            val sha=ref.getString("content_sha256")
            val location=ref.getString("location_ref")
            val uri=Uri.parse(location)
            require(location.length<=2048&&sha.matches(Regex("[a-f0-9]{64}"))&&uri.scheme=="content"&&
                !uri.authority.isNullOrBlank()&&uri.userInfo==null&&uri.fragment==null&&
                c.packageManager.resolveContentProvider(uri.authority!!,0)?.packageName==op.pkg){"Output is not scoped to the approved partner"}
            val mime=ref.optString("media_kind")
            require(mime.isEmpty()||mime.matches(Regex("[a-z0-9.+-]+/[a-z0-9.+-]+"))){"Invalid returned media kind"}
            val length=ref.optLong("byte_length",-1)
            require(length==-1L||length in 1..128L*1024*1024*1024){"Invalid returned output length"}
            ReturnRef(uri,sha,mime,length,digest(location+"\n"+sha))
        }.sortedBy{it.key}
        require(returned.map{it.uri.toString()}.distinct().size==returned.size){"Duplicate output URI"}
        if(op.intent=="character.render"){
            require(returned.size==1&&returned.single().mime=="model/gltf-binary"){
                "Character renderer must return one self-contained GLB with the complete character"
            }
        }
        val identity=JSONArray()
        returned.forEach{identity.put(JSONArray().put(it.key).put(it.sha).put(it.mime).put(it.length))}
        val manifest=digest(JSONArray().put(identity).put(JSONArray(ids.sorted())).toString())
        var current=saveManifest(c,op.id,manifest)
        val registry=NexusRegistry(c)
        fun checkApproval(){
            check(prefs(c).getString("allow:"+op.pkg,"")==op.signer){"Local approval revoked"}
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Output readback interrupted")
        }
        if(op.intent=="character.render"){
            // This branch must never ingest the derived GLB as a second
            // original. The ephemeral exact result belongs only to the
            // current character viewer, even if the operation is retried.
            checkApproval();approved(c,op.pkg,op.signer)
            val ref=returned.single()
            val retained=current.outputs.singleOrNull()?.takeIf{it.sha==ref.sha&&it.locationId==0L}
            val model=retained?.let{NexusCardRenderCache.verified(c,op.id,it.sha,it.length)}?:run{
                check(c.checkUriPermission(ref.uri,Process.myPid(),Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)==PackageManager.PERMISSION_GRANTED){"Partner model read grant unavailable"}
                val length=c.contentResolver.openFileDescriptor(ref.uri,"r")?.use{it.statSize}?:-1L
                require(length>0&&(ref.length<0||length==ref.length)){"Partner model extent unavailable or changed"}
                require(c.contentResolver.getType(ref.uri)=="model/gltf-binary"){"Partner model type changed"}
                val input=c.contentResolver.openInputStream(ref.uri)?:error("Partner model unavailable")
                input.use{NexusCardRenderCache.stage(c,op.id,ref.sha,length,it,::checkApproval)}
            }
            checkApproval();approved(c,op.pkg,op.signer)
            current=saveManifest(c,op.id,manifest,Output(ref.key,model.sha,0,model.length,"model/gltf-binary"))
            return finish(c,current,"VERIFIED","Independent SHA-256 verified temporary character model")
        }
        for(ref in returned){
            checkApproval();approved(c,op.pkg,op.signer)
            val origin=op.id+":"+ref.key
            val previous=registry.findSourceIdentity("nexus-partner",op.pkg,origin)
            val saved=if(previous!=null&&previous.sha256==ref.sha&&
                (ref.length<0||previous.length==ref.length)&&(ref.mime.isEmpty()||previous.mime==ref.mime)&&
                registry.verifyOriginal(previous))previous else{
                // Require a grant for this exact returned URI, not a publicly
                // exported directory or an arbitrary path supplied in JSON.
                check(c.checkUriPermission(ref.uri,Process.myPid(),Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)==PackageManager.PERMISSION_GRANTED){"Partner output read grant unavailable"}
                val length=c.contentResolver.openFileDescriptor(ref.uri,"r")?.use{it.statSize}?:-1L
                require(length in 1..128L*1024*1024*1024&&(ref.length<0||length==ref.length)){"Partner output length unavailable or changed"}
                val mime=c.contentResolver.getType(ref.uri)?:error("Partner output MIME unavailable")
                require(mime.matches(Regex("[a-z0-9.+-]+/[a-z0-9.+-]+"))&&(ref.mime.isEmpty()||mime==ref.mime)){"Partner output type changed"}
                val title=c.contentResolver.query(ref.uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{cursor->
                    if(cursor.moveToFirst())cursor.getString(0) else null
                }?.takeIf{it.isNotBlank()}?.take(256)?:"Partner output "+ref.sha.take(12)
                val input=c.contentResolver.openInputStream(ref.uri)?:error("Partner output unavailable")
                object:FilterInputStream(input){
                    override fun read():Int{checkApproval();return super.read()}
                    override fun read(b:ByteArray,off:Int,len:Int):Int{checkApproval();return super.read(b,off,len)}
                }.use{stream->
                    // A specialist return is retained as a private local asset.
                    // Cloud publication is a separate owner-selected operation.
                    registry.ingest(stream,title,mime,"nexus-partner",op.pkg,origin,length,ref.sha)
                }
            }
            checkApproval();approved(c,op.pkg,op.signer)
            check(saved.sha256==ref.sha&&registry.verifyOriginal(saved)){"Partner output readback failed"}
            registry.linkDerivative(saved.sha256,op.sha,"derived_from",origin)
            current=saveManifest(c,op.id,manifest,Output(ref.key,saved.sha256,saved.locationId,saved.length,saved.mime))
        }
        check(current.outputs.map{it.key}.toSet()==returned.map{it.key}.toSet()){"Output receipt incomplete"}
        return finish(c,current,"VERIFIED","Independent SHA-256 verified for "+returned.size+" output(s)")
    }
    /** Hand over one selected verified original through an explicitly
     * advertised asset contract and a signer-bound read lease. */
    fun send(c:Context,partner:Partner,selected:Action,item:NexusRegistry.Item):Operation{
        require(externalTarget(partner.pkg)){"This workflow is integrated in Nexus"}
        approved(c,partner.pkg,partner.signer)
        val action=capabilities(c,partner).singleOrNull{
            it.name==selected.name&&it.intent==selected.intent&&
                it.media.toSet()==selected.media.toSet()&&it.maxBytes==selected.maxBytes&&
                it.assetContract==selected.assetContract&&supports(it,item)
        }?:error("Partner capability changed; select it again")
        val verified=NexusRegistry(c).findLocation(item.locationId,item.sha256)?:error("Selected source unavailable")
        check(verified.accountKey==item.accountKey&&verified.sourceKind==item.sourceKind&&verified.length==item.length&&verified.mime==item.mime){"Selected source changed"}
        if(verified.sourceKind=="cloud-verified")NexusCloudRetention.requireProcessingSource(c,verified)
        else check(NexusRegistry(c).verifyOriginal(verified)){"Selected local original unavailable; restore it first"}
        val id=UUID.randomUUID().toString()
        val expires=System.currentTimeMillis()+MAX_LEASE_MS
        val uri=grantUri(c,id)
        val op=synchronized(this){
            approved(c,partner.pkg,partner.signer)
            val recorded=persist(c,Operation(id,partner.pkg,partner.signer,action.name,item.sha256,item.mime,expires,"SUBMITTED","",
                item.locationId,item.accountKey,item.sourceKind,item.length,intent=action.intent))
            inFlight.add(id)
            recorded
        }
        try{
            synchronized(this){
                approved(c,partner.pkg,partner.signer)
                check(load(c,id).status in leaseStates){"Asset authorization ended"}
                c.grantUriPermission(partner.pkg,uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val payload=JSONObject().put("contract_version","asterion.asset-action.v1")
                .put("request_id",id).put("caller",c.packageName+":"+signer(c,c.packageName))
                .put("target_capability",action.name).put("owner_approval_scope",id)
                .put("expires_at",Instant.ofEpochMilli(expires).toString()).put("idempotency_key",id)
                .put("asset_refs",JSONArray().put(JSONObject().put("nexus_id",item.sha256)
                    .put("content_sha256",item.sha256).put("source_kind","NEXUS")
                    .put("location_ref",uri.toString()).put("media_kind",item.mime)))
                .put("parameters",JSONObject().put("byte_length",item.length)).put("trace_id",id)
            check(payload.toString().length<=4096)
            val args=Bundle().apply{
                putInt("protocol_version",1);putString("request_id",id);putString("action",action.name)
                putString("payload_json",payload.toString())
            }
            return result(c,op,call(c,partner.pkg,partner.signer,"asterion.v1.invoke",args,7))
        }catch(e:Exception){
            val current=load(c,id)
            return finish(c,op,if(current.manifest.isNotEmpty())"REPORTED" else "UNKNOWN",
                if(current.manifest.isNotEmpty())"Output readback incomplete: "+(e.message?:"unavailable")
                else "Dispatch or result uncertain; no automatic replay")
        }finally{inFlight.remove(id)}
    }
    fun poll(c:Context,id:String,cancel:Boolean=false):Operation{
        val op=synchronized(this){
            val current=load(c,id)
            if(current.status !in reconcileStates||!inFlight.add(id))return current
            if(System.currentTimeMillis()>=current.expires||current.status !in leaseStates)revoke(c,current)
            current
        }
        val args=Bundle().apply{putInt("protocol_version",1);putString("request_id",op.id)}
        return try{
            result(c,op,call(c,op.pkg,op.signer,if(cancel)"asterion.v1.cancel" else "asterion.v1.status",args,6))
        }catch(e:Exception){
            val current=load(c,id)
            finish(c,op,if(current.manifest.isNotEmpty())"REPORTED" else "UNKNOWN",
                if(current.manifest.isNotEmpty())"Output readback incomplete: "+(e.message?:"unavailable")
                else "Partner did not confirm operation state")
        }finally{inFlight.remove(id)}
    }
    @Synchronized fun expire(c:Context){
        for(op in allReceipts(c))if(System.currentTimeMillis()>=op.expires||op.status !in leaseStates||op.locationId<=0)revoke(c,op)
    }
}

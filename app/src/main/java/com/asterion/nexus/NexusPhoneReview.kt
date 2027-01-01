package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.util.AtomicFile
import android.util.Base64
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.Signature

/** Operator grants are distinct from evaluator proofs. A learning journal
 * never receives an evaluator path, a reference, a key or a signing port. */
internal object NexusPhoneReview {
    private const val MIB=1048576L
    private val store=NexusIntegratedExecutables
    private val p=NexusCorpusProtocol
    private val keys=NexusExecutableKeys
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"independent-review").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun issuer(key:String):String{
        // Key material comes from a fresh device Ed25519 key. Encode its
        // domain-separated random identity with the native UUIDv4 layout.
        val id=p.digest("nexus-independent-writing/1/$key")
        return id.take(8)+"-"+id.substring(8,12)+"-4"+id.substring(13,16)+"-"+
            "89ab"[id[16].digitToInt(16) and 3]+id.substring(17,20)+"-"+id.substring(20,32)
    }
    fun enroll(c:Context,profile:String="E07"):String{
        checkNotNull(store.scopedCapability(profile))
        val key=keys.evaluatorKey(c)
        store.evaluator(c,profile,issuer(key),key)
        return issuer(key)
    }
    private fun enrolled(c:Context,profile:String="E07"):String{
        val key=keys.evaluatorKey(c)
        val trust=checkNotNull(store.evaluatorTrust(c,profile)){"Enroll the independent evaluator first"}
        val accepted=trust.getJSONObject("trustedKeys").getJSONArray(issuer(key))
        val revoked=trust.getJSONArray("revokedKeys")
        require((0 until accepted.length()).any{accepted.getString(it)==key}&&
            (0 until revoked.length()).none{revoked.getString(it)==key}){"Evaluator unavailable or revoked"}
        return key
    }
    private fun originals(text:String):JSONArray{
        NexusReviewIntake.admit(text)
        val rows=JSONArray()
        val families=mutableSetOf<String>()
        val labels=mutableSetOf<Int>()
        for(line in text.lineSequence().filter{it.isNotBlank()}){
            val fields=line.split('\t').map{java.text.Normalizer.normalize(it.trim(),java.text.Normalizer.Form.NFC)}
            require(fields.size==5&&fields.all{it.isNotBlank()}&&p.utf8(fields[0]).size<=254){
                "Use five tab-separated fields. Family names may use up to 254 UTF-8 bytes"
            }
            families.add(fields[0].lowercase().replace(Regex("\\s+")," "))
            val label=listOf("entailed","contradicted","unknown").indexOf(fields[4].lowercase())
            require(label>=0){"Label each relation entailed, contradicted or unknown"}
            labels.add(label)
            rows.put(JSONObject().put("family",fields[0]).put("target",label).put("case",JSONObject()
                .put("brief",fields[1]).put("argument",fields[2]).put("statement",fields[3])))
        }
        require(families.size>=12&&labels.size==3){"Include at least 12 independent families and all three labels"}
        return rows
    }
    private fun JSONArray.strings()=(0 until length()).map{getString(it)}
    private fun JSONArray.rows()=(0 until length()).map{getJSONObject(it)}
    private data class History(val excluded:JSONArray,val holds:Map<String,List<String>>)
    private fun history(c:Context,pin:NexusPrivateReviewSource.Binding,base:NexusPrivateReviewSource.Binding,
                        signal:CancellationSignal,edition:Boolean):History{
        val evidence=store.evidence(c,pin)
        require(evidence.getString("baselineSha256")==base.sha&&base.namespace==pin.namespace&&base.profile==pin.profile)
        val journal=evidence.getJSONObject("journal")
        val predecessor=store.evidence(c,base)
        val prior=checkNotNull(store.learningEvidence(predecessor))
        require(prior.getString("checkpointSha256")==journal.getString("parentCheckpoint"))
        NexusCreatorTraining.verifyTrial(c,journal,pin.profile,signal,independent=true)
        val excluded=sortedSetOf<String>()
        val holds=mutableMapOf<String,List<String>>()
        fun insert(a:JSONArray){excluded.addAll(a.strings())}
        fun protect(text:String){
            excluded.add(p.digest(text))
            excluded.add(p.digest(text.trim().lowercase().replace(Regex("\\s+")," ")))
            if(pin.profile=="E07"&&!edition)return // retain the exact v1 exclusion fingerprint
            val nfc=java.text.Normalizer.normalize(text,java.text.Normalizer.Form.NFC)
            excluded.add(p.digest(nfc.trim().replace(Regex("\\s+")," ").lowercase()))
        }
        val visual=pin.profile=="E01"||pin.profile=="E02"
        if(visual){
            val before=predecessor.getJSONObject("imageEvidence")
            val after=evidence.getJSONObject("imageEvidence")
            require(before.getBoolean("knownHistory")&&after.getBoolean("knownHistory")&&
                before.getString("checkpoint")==after.getString("parent")&&
                before.getString("checkpoint")==prior.getString("checkpointSha256")&&
                after.getString("checkpoint")==journal.getString("checkpointSha256")&&
                (if(NexusJointActivation.direct(pin.profile,prior)&&NexusJointActivation.direct(pin.profile,journal))
                    before.getString("resolver").isEmpty()&&after.getString("resolver").isEmpty()
                 else !NexusJointActivation.direct(pin.profile,prior)&&!NexusJointActivation.direct(pin.profile,journal)&&
                    (if(edition)p.sha.matches(prior.getString("resolverCheckpoint"))&&p.sha.matches(journal.getString("resolverCheckpoint"))
                     else after.getString("resolver")==before.getString("resolver")))&&
                after.getJSONArray("roots").strings().containsAll(before.getJSONArray("roots").strings())){
                "Complete image history and an unchanged or jointly reviewed interpreter are required"
            }
            fun lineage(row:JSONObject)=listOf("source","identity","work").map{row.getString(it)}+
                row.getJSONArray("lineage").strings()
            for((record,auth) in listOf(before to prior,after to journal)){
                val raw=record.getString("scope")
                require(p.digest(raw)==record.getString("approval")&&record.getString("approval")==auth.getString("approvalBinding"))
                val scope=JSONObject(raw)
                require(scope.getString("profile")==pin.profile)
                insert(record.getJSONArray("roots"));insert(record.getJSONArray("resolverRoots"))
                insert(record.getJSONArray("previousSources"))
                protect(record.getString("brief"))
                record.getJSONArray("previousBriefs").strings().forEach(::protect)
                for(row in scope.getJSONArray("selection").rows()){
                    excluded.add(row.getString("sha256"));excluded.addAll(lineage(row))
                }
                if(record===after)for(row in scope.getJSONArray("heldOut").rows()){
                    require(p.sha.matches(row.getString("rightsReceipt")))
                    require(holds.put(row.getString("sha256"),lineage(row))==null)
                }
            }
        }else{
            require(journal.getBoolean("lineageComplete"))
            insert(journal.getJSONArray("acquiredRoots"))
            val earlier=prior.getJSONArray("acquiredRoots")
            require(excluded.isNotEmpty()&&earlier.strings().all{it in excluded})
            val direct=NexusJointActivation.direct(pin.profile,journal)
            if(pin.profile!="E07")require(direct==NexusJointActivation.direct(pin.profile,prior)){
                "Direct and interpreted editions require separate like-for-like evaluation."
            }
            if(pin.profile!="E07"&&!direct){
                val resolver=journal.getString("resolverCheckpoint")
                require(p.sha.matches(resolver)&&p.sha.matches(prior.getString("resolverCheckpoint"))&&
                    (resolver==prior.getString("resolverCheckpoint")||edition&&NexusJointActivation.changesAllowed(pin.profile))){
                    "Interpreter changed. This pair needs a joint comparison, not a local operation certificate."
                }
            }
        }
        val suite=if(visual)store.imageReview(c,pin.profile)else store.probeReview(c,pin.profile)
        for(spec in listOfNotNull(suite,store.comparison(c,pin)?.optJSONObject("frozenCases"))){
            spec.optJSONArray("used")?.let(::insert)
            for(row in spec.getJSONArray("cases").rows()){
                for(name in listOf("brief","argument","statement")){
                    val text=row.opt(name) as? String?:continue
                    protect(text)
                }
                if(pin.profile=="E07") continue
                if(row.has("sceneBrief"))protect(row.getString("sceneBrief"))
                for(name in listOf("source","sha256"))if(row.has(name)){
                    val original=row.getString(name)
                    excluded.add(original);holds[original]?.let{excluded.addAll(it)}
                }
                if(row.has("rgba"))excluded.add(p.digest(row.getString("rgba")))
            }
        }
        // Never reinterpret a previously opened development image or another
        // member of its committed source/identity/work as a fresh holdout.
        for((sha,roots) in holds)if(sha in excluded)excluded.addAll(roots)
        require(excluded.isNotEmpty())
        return History(JSONArray(excluded.toList()),holds)
    }
    private fun protectCases(profile:String,rows:JSONArray,history:History,bind:Boolean){
        if(profile=="E07")return
        val excluded=history.excluded.strings().toSet()
        val byCondition=mutableMapOf<String,MutableSet<String>>()
        val relational=mutableSetOf<String>()
        val used=mutableMapOf<String,String>()
        for(row in rows.rows()){
            val case=row.getJSONObject("case")
            val family=row.getString("family").lowercase().replace(Regex("\\s+")," ")
            for(name in listOf("source","media"))if(row.has(name)){
                val sha=row.getString(name)
                require(p.sha.matches(sha)&&sha !in excluded){"A selected reference overlaps learning or earlier comparisons"}
            }
            if(profile=="E06"&&row.has("contrast")){
                val pair=row.getJSONObject("contrast")
                val foil=pair.getString("text")
                val keys=listOf(pair.getString("source"),pair.getJSONObject("wave").getString("pcm"),p.digest(foil),
                    p.digest(foil.trim().lowercase().replace(Regex("\\s+")," ")))
                require(keys.all{p.sha.matches(it)&&it !in excluded}){"Contrasting recording overlaps exposed material."}
                pair.optJSONObject("phrasePlan")?.let{plan->
                    for(text in listOf(case.getString("brief"),foil))for(part in NexusVoiceReview.phrases(text,plan.getInt("wordBreak"))){
                        val tag=p.digest(part.lowercase().replace(Regex("\\s+")," "))
                        require(tag !in excluded&&p.digest(part) !in excluded){"A phrase overlaps exposed material."}
                        require(used.put(tag,family)?.let{it==family}!=false){"Keep related phrases in one family."}
                    }
                }
            }
            if(profile=="E01"||profile=="E02"){
                fun seal(sha:String,field:String){
                    require(p.sha.matches(sha)&&sha !in excluded){"A selected image overlaps learning or earlier comparisons"}
                    val lineage=checkNotNull(history.holds[sha]){
                        "Choose only previously unopened references from this candidate’s approved image holdout roster"
                    }
                    require(lineage.none{it in excluded}){"An image family overlaps learning or development"}
                    for(k in lineage)require(used.put(k,family)?.let{it==family}!=false){"Keep related images in the same family"}
                    if(bind)row.put(field,JSONArray(lineage))
                    else require(row.getJSONArray(field).strings()==lineage){"The approved holdout lineage changed"}
                }
                seal(row.getString("source"),"lineage")
                row.optJSONObject("canvas")?.let{plan->
                    if(plan.has("rect"))seal(plan.getString("original"),"editLineage")
                }
            }
            val condition=when(profile){
                "E01","E02"->row.optJSONObject("canvas")?.let{plan->
                    NexusVisualReview.condition(plan).also{require(row.getString("target")==it)}
                }?:"independent-family"
                "E04"->if(row.has("direction")){
                    val label=NexusAnimationReview.condition(row.getJSONObject("direction"))
                    require(label==row.getString("target")&&row.getLong("apngBytes")>0)
                    label
                }else if(row.optJSONObject("target")?.has("path")==true)"tracked-sequence" else "independent-family"
                "E08"->when {
                    row.has("original")->{
                        val original=row.getJSONObject("original")
                        require(original.getString("sha256")==row.getString("source")&&original.getLong("size")>0)
                        row.getJSONObject("target").getString("condition").also{require(it in NexusIdentificationReview.all)}
                    }
                    row.optJSONObject("target")?.optBoolean("absent")==true->"absent-object"
                    row.optJSONObject("target")?.has("mask")==true->"foreground-mask"
                    else->"independent-family"
                }
                "E05"->if(row.has("schedule")){
                    val plan=NexusSoundReview.plan(case.getString("argument"),row.getString("schedule"))
                    require(plan.condition==row.getString("target")&&(plan.frames==null||plan.frames*4==row.getLong("pcmBytes")))
                    plan.condition
                }else "independent-family"
                "E06"->NexusVoiceReview.condition(row)
                "E09"->if(row.has("study")){
                    require(case.getString("argument")=="K03"&&row.getString("target")=="K03"&&
                        row.getJSONObject("study").getLong("sourceBytes")>0)
                    row.getString("condition").also{require(it in NexusCreatorReview.conditions)}
                }else case.getString("argument")
                else->"independent-family"
            }
            byCondition.getOrPut(condition){linkedSetOf()}.add(family)
            if(profile=="E09"&&!row.has("study")&&row.getJSONArray("target").rows().any{it.has("related")})relational.add(condition)
        }
        if(profile in setOf("E01","E02")&&rows.getJSONObject(0).has("canvas"))require(byCondition.keys==NexusVisualReview.conditions){
            "Include complete frame creation and protected edits"
        }
        if(profile=="E04"&&rows.getJSONObject(0).has("direction"))require(
            byCondition.keys==NexusAnimationReview.conditions||byCondition.keys==NexusAnimationReview.conditions+NexusAnimationReview.BRACKET){
            "Include direct windows, moving shots and multi-shot cuts"
        }
        if(profile=="E05"&&rows.getJSONObject(0).has("schedule"))require(byCondition.keys==NexusSoundReview.conditions||
                byCondition.keys==NexusSoundReview.extended){
            "Include windows, developments and reprises. For expanded Sound include both forms with search, bar memory, and both together."
        }
        if(profile=="E08"&&rows.getJSONObject(0).has("original"))require(byCondition.keys==NexusIdentificationReview.conditions||
            byCondition.keys==NexusIdentificationReview.extended||byCondition.keys==NexusIdentificationReview.spatial){
            "Use all three spatial conditions alone, or known, unknown and group originals. Mixed groups and empty scenes must be reviewed together."
        }
        if(profile=="E06")require(if(rows.getJSONObject(0).has("target"))byCondition.keys==NexusVoiceReview.conditions||
            byCondition.keys==NexusVoiceReview.extended else byCondition.keys==setOf("speech","singing"))
        if(profile=="E09"&&rows.getJSONObject(0).has("study")){
            require(byCondition.keys==NexusCreatorReview.conditions){"Include both retained and unfamiliar composition studies."}
            NexusCreatorReview.protect(rows,excluded)
        }else if(profile=="E09")require(relational==byCondition.keys){"Include a relational assertion for each chosen Knowledge kind"}
        require(byCondition.isNotEmpty()&&byCondition.values.all{it.size>=12}){"Use at least 12 independent families per condition"}
    }
    private fun job(c:Context,sha:String):AtomicFile{
        require(p.sha.matches(sha))
        return AtomicFile(File(root(c),"$sha.grant"))
    }
    // A draft is not an alternative source of sealed cases. Only the
    // current unsubmitted pair or a ledger-confirmed unused withdrawal can
    // be edited. The lease serializes recovery against observation.
    private fun preparation(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):NexusReviewDraftVault.Owner{
        require(pin.kind=="integrated"&&store.retained(c,pin).candidate)
        val existing=load(job(c,pin.sha))
        require(existing==null||existing.getString("phase")=="withdrawn"&&p.sha.matches(existing.getString("withdrawal"))){
            "A review already exists. Withdraw an unused reservation first. Retired cases cannot be edited."
        }
        val base=checkNotNull(store.current(c,pin.profile,signal)).binding
        require(base.namespace==pin.namespace&&base.sha!=pin.sha&&store.evidence(c,pin).getString("baselineSha256")==base.sha){
            "This trial no longer belongs to the current baseline."
        }
        return NexusReviewDraftVault.Owner(root(c),pin,base,issuer(enrolled(c,pin.profile)))
    }
    fun protectDraft(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,snapshot:NexusReviewDraftVault.Saved)=
        store.learningLease(c,pin.profile){preparation(c,pin,signal).save(snapshot,signal)}
    fun openDraft(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal)=
        store.learningLease(c,pin.profile){preparation(c,pin,signal).load(signal)}
    fun discardDraft(c:Context,pin:NexusPrivateReviewSource.Binding)=store.learningLease(c,pin.profile){
        require(pin.kind=="integrated")
        NexusReviewDraftVault.erase(root(c),pin.sha)
    }
    internal fun resumable(c:Context,pin:NexusPrivateReviewSource.Binding):Boolean=store.learningLease(c,pin.profile){
        val state=load(job(c,pin.sha))?:return@learningLease false
        if(state.getString("phase")=="withdrawn")return@learningLease false
        val matches=if(state.has("sealedRequest"))state.getString("reviewProfile")==pin.profile&&
            state.getJSONObject("sealedRequest").getString("candidate")==pin.sha
            else state.getJSONObject("request").getString("profile")==pin.profile&&
                state.getJSONObject("request").getJSONObject("target").getString("candidateSha256")==pin.sha
        state.getString("schema")=="nexus.phone-qualification/1"&&matches&&
            !state.optBoolean("reservedOnly")&&state.getString("phase") !in setOf("routed","restored","withdrawn")&&
            (state.getString("phase")=="delivered"||state.getInt("remaining")>0||
                NexusCreatorReviewRecovery.eligible(state,pin.profile))
    }
    internal fun save(file:AtomicFile,body:JSONObject,maximumBytes:Int=8 shl 20){
        val bytes=NexusSymbolicRequest.signed(body,maximumBytes)
        val out=file.startWrite()
        try{
            out.write(Base64.encode(keys.sign(bytes),Base64.NO_WRAP));out.write(10);out.write(bytes)
            file.finishWrite(out)
        }catch(e:Throwable){file.failWrite(out);throw e}
        val dir=android.system.Os.open(checkNotNull(file.baseFile.parent),android.system.OsConstants.O_RDONLY,0)
        try{android.system.Os.fsync(dir)}finally{android.system.Os.close(dir)}
    }
    internal fun load(file:AtomicFile,maximumBytes:Long=9*MIB,checkCapacity:Boolean=false):JSONObject?{
        if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return null
        val bytes=file.openRead().use{
            val size=it.channel.size()
            require(size in 1..maximumBytes&&size<=Int.MAX_VALUE)
            if(checkCapacity)NexusJournalWire.admit(size.toInt(),maximumBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),8)
            it.readBytes()
        }
        val split=bytes.indexOf(10.toByte())
        require(split in 1..256)
        val proof=Base64.decode(bytes.copyOfRange(0,split),Base64.NO_WRAP)
        require(Signature.getInstance("SHA256withECDSA").run{
            initVerify(keys.operator());update(bytes,split+1,bytes.size-split-1);verify(proof)
        }){"Campaign authorization changed"}
        return JSONObject(String(bytes,split+1,bytes.size-split-1,Charsets.UTF_8))
    }
    /** Local laboratory progress is not a Files/JNI frame. Preserve its
     * existing exact signed JSON format, but stream to private staging and
     * admit reopening by current resident memory rather than 8/9 MiB.
     * A failed attempt leaves the previous atomic signed row readable. */
    internal fun saveLocal(file:AtomicFile,body:JSONObject){
        val parent=checkNotNull(file.baseFile.parentFile)
        require(parent.isDirectory)
        val stage=File.createTempFile(".local-study-",".pending",parent)
        try{
            java.io.RandomAccessFile(stage,"rw").use{payload->
                // Android's Linux filesystem retains the opened descriptor
                // after unlink. Process death cannot strand a second large
                // working copy (the AtomicFile remains the only named row).
                check(stage.delete()){"Cannot unlink private study staging"}
                val writer=object:java.io.OutputStream(){
                    override fun write(value:Int)=payload.write(value)
                    override fun write(data:ByteArray,offset:Int,length:Int)=payload.write(data,offset,length)
                }
                NexusSymbolicRequest.stream(body,writer)
                payload.fd.sync()
                val extent=payload.length()
                require(extent>0L)
                if(parent.usableSpace<Math.addExact(extent,257L))
                    throw java.io.IOException("Not enough private staging space to commit the study state")
                val reader=object:java.io.InputStream(){
                    override fun read():Int=payload.read()
                    override fun read(data:ByteArray,offset:Int,length:Int)=payload.read(data,offset,length)
                }
                payload.seek(0L)
                val signature=keys.sign(reader)
                payload.seek(0L)
                val out=file.startWrite()
                try{
                    out.write(Base64.encode(signature,Base64.NO_WRAP));out.write(10)
                    check(reader.copyTo(out,64 shl 10)==extent){"Local study journal changed before commit"}
                    file.finishWrite(out)
                }catch(failure:Throwable){file.failWrite(out);throw failure}
                val dir=android.system.Os.open(parent.path,android.system.OsConstants.O_RDONLY,0)
                try{android.system.Os.fsync(dir)}finally{android.system.Os.close(dir)}
            }
        }finally{stage.delete()}
    }

    internal fun loadLocal(file:AtomicFile):JSONObject?{
        if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return null
        return file.openRead().use{input->
            val extent=input.channel.size()
            require(extent>0L&&extent<=Int.MAX_VALUE)
            // JSON decoding currently materializes one control row. This is
            // a live-memory check, not a permanent source-size threshold.
            if(!NexusJournalWire.admitLocal(extent,8))throw NexusResidentBudget.MemoryPressure()
            val bytes=input.readBytes()
            require(bytes.size.toLong()==extent)
            val split=bytes.indexOf(10.toByte())
            require(split in 1..256)
            val proof=Base64.decode(bytes.copyOfRange(0,split),Base64.NO_WRAP)
            require(Signature.getInstance("SHA256withECDSA").run{
                initVerify(keys.retainedOperator());update(bytes,split+1,bytes.size-split-1);verify(proof)
            }){"Campaign authorization changed"}
            val decoder=Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            JSONObject(decoder.decode(java.nio.ByteBuffer.wrap(bytes,split+1,bytes.size-split-1)).toString())
        }
    }
    private fun loadGrant(file:AtomicFile,signal:CancellationSignal?=null):JSONObject?=
        load(file)?.let{state->
            // An authenticated, unused withdrawal needs no reconstruction.
            if(state.getString("phase")=="withdrawn"){
                if(state.has("sealedRequest"))NexusReviewEnvelope.release(file,state)
                state
            }else NexusReviewEnvelope.reopen(file,state,signal)
        }
    private fun saveGrant(file:AtomicFile,state:JSONObject,initial:CancellationSignal?=null,onFrozen:()->Unit={}){
        val control=NexusReviewEnvelope.checkpoint(file,state)
        save(file,control)
        if(control.has("sealedRequest")){
            val signed=checkNotNull(load(file))
            check(p.same(signed,control)){"Review progress could not be saved. Reopen this exact trial."}
            if(signed.getString("phase")=="withdrawn")NexusReviewEnvelope.release(file,signed)
            else if(initial!=null){
                onFrozen()
                NexusReviewEnvelope.publish(file,signed,initial)
            }
        }
    }
    /** Commit the signed address before publishing the locator. The same
     * address is retried across a kill, never a new approval or new evidence.
     * Both callers already hold the exact trial's learning lease. */
    private fun dispatch(c:Context,pin:NexusPrivateReviewSource.Binding,file:AtomicFile,state:JSONObject,prior:String?){
        val address=NexusReviewDispatch.prepare(state,pin.profile,pin.sha,prior,System.currentTimeMillis())
        saveGrant(file,state)
        try{NexusReviewWorker.enqueue(c,pin,address)}
        catch(e:Exception){throw IllegalStateException("Sealed work is saved. Reopen Nexus to restore its charging schedule.",e)}
        state.remove("dispatchPending")
        saveGrant(file,state)
    }

    /** Signed outer journal only. A stale worker may settle an interrupted
     * enqueue, but the successor itself must present the new exact address
     * and pass the full producer, history and authority checks under lease. */
    internal fun rejoinQueue(c:Context,pin:NexusPrivateReviewSource.Binding,worker:String?):Boolean=
        store.learningLease(c,pin.profile){
            require(pin.kind=="integrated")
            val file=job(c,pin.sha)
            val state=load(file)?:return@learningLease false
            val now=System.currentTimeMillis()
            val pending=NexusReviewDispatch.pending(state,pin.profile,pin.sha,now)
            if(pending!=null){
                if(pending!=worker)try{NexusReviewWorker.enqueue(c,pin,pending)}
                catch(e:Exception){throw IllegalStateException("The sealed schedule is still pending.",e)}
                state.remove("dispatchPending")
                save(file,state)
                check(p.same(state,checkNotNull(load(file)))){"Reopen Nexus to recheck the charging schedule."}
            }
            if(worker==null||state.optString("background")!=worker||
                state.optString("phase") in setOf("withdrawn","routed","restored"))return@learningLease false
            require(NexusReviewDispatch.authorized(state,pin.profile,pin.sha,worker,now)){
                "Background approval expired. Resume manually."
            }
            require(state.getString("phase")=="delivered"||state.getInt("remaining")>0||
                NexusCreatorReviewRecovery.eligible(state,pin.profile)){
                "No authorized calls remain. Inspect the sealed review."
            }
            true
        }

    private fun observe(c:Context,state:JSONObject,signal:CancellationSignal,action:String?=null,value:Any?=null):JSONObject{
        val request=NexusReviewEnvelope.step(state)
        if(action!=null){
            require(action in setOf("reviewControl","productionReplay","historicalReplay")&&!request.has(action))
            request.put(action,checkNotNull(value))
        }
        return try{keys.observe(c,request,signal)}finally{if(action!=null)request.remove(action)}
    }
    private fun grant(c:Context,pin:NexusPrivateReviewSource.Binding,base:NexusPrivateReviewSource.Binding,
                      text:String,key:String,history:History,files:List<Uri>,signal:CancellationSignal,memory:Long,whole:Boolean,
                      chosen:Map<String,String>?,productionMonitor:Boolean,matchedMonitor:Boolean):JSONObject{
        val source=store.retained(c,pin)
        val old=store.retained(c,base)
        require(source.candidate&&p.same(source.admission.trust,old.admission.trust))
        val priorRecord=store.qualification(c,base)
        val prior=priorRecord?.getJSONObject("verification")?.getString("certificateDigest")
        val q=p.copy(source.admission.trust)
        require(!q.getJSONObject("trustedKeys").has(issuer(key)))
        q.getJSONObject("trustedKeys").put(issuer(key),JSONArray().put(key))
        val target=JSONObject().put("namespace",pin.namespace).put("candidate",pin.revision).put("baseline",base.revision)
            .put("candidateSha256",pin.sha).put("baselineSha256",base.sha)
            .put("candidateFile",store.file(c,pin).path).put("baselineFile",store.file(c,base).path)
        val arms=if(whole){
            val pair=NexusJointActivation.experiment(c,pin,base,signal)
            q.put("edition",pair).put("productionMatrix",NexusProductionMatrix.MODE)
            if(p.same(pair.getJSONObject("baseline").getJSONObject("dependencies"),pair.getJSONObject("candidate").getJSONObject("dependencies")))2 else 4
        }else 2
        NexusReviewIntake.admit(text,signal,memory,arms,creatorStudies=whole&&pin.profile=="E09")
        val writing=whole&&pin.profile=="E07"
        // At most one private draft exists at a time. Bound by the actual
        // number of sections, native per-section workspace and disk headroom;
        // never demand the full nominal edition or signed output ceiling.
        val textLimit=if(writing)minOf(NexusCreatorSpans.STORAGE_LIMIT,
            ((NexusPhoneBudget.spendable(root(c))-48*MIB)/2).coerceAtLeast(0),
            Math.multiplyExact(memory/24,text.lineSequence().maxOf{it.split('\t',limit=5).getOrNull(3).orEmpty().count{c->c=='/'}.toLong()+2}),
            NexusNativeTaskOptions.positiveInteger(old.admission.resources,"output_bytes"),
            NexusNativeTaskOptions.positiveInteger(source.admission.resources,"output_bytes"))else 0L
        val inputMaximum=if(whole&&pin.profile=="E08")minOf(NexusIdentificationEvidence.maximum(c,pin,signal),
            NexusIdentificationEvidence.maximum(c,base,signal))else null
        val composition=if(whole&&pin.profile=="E09")q.getJSONObject("edition").getJSONObject("composition")else null
        val voice=if(whole&&pin.profile=="E06"){
            val before=NexusVoiceReview.inspect(c,base,signal)
            val after=NexusVoiceReview.inspect(c,pin,signal)
            require(before.getInt("sampleRate")==after.getInt("sampleRate")){"Both vocal editions must share a signed reference clock"}
            before to after
        }else null
        val rows=if(composition!=null)NexusSealedCases.compositions(c,pin,text,files,signal,chosen)
            else if(writing)NexusWritingReview.originals(text,textLimit)
            else if(pin.profile=="E07")originals(text) else NexusSealedCases.originals(c,pin.profile,text,files,signal,whole,chosen,inputMaximum,voice?.first?.getInt("sampleRate"))
        if(writing&&priorRecord!=null&&NexusMeasuredProduction.approvedEarlierWriting(
                priorRecord.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract"))){
            require(rows.rows().any{it.getJSONObject("writing").has("earlierSection")}){
                "Keep the approved recall comparison. Add fresh independent cases with an earlier passage."
            }
        }
        if(composition!=null&&priorRecord!=null&&NexusCreatorReview.complete(
                priorRecord.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract"))){
            require(rows.rows().all{it.has(NexusCreatorReview.PACKET)}){
                "Keep all seven proposal checks on every new study. Earlier checks cannot be reused."
            }
        }
        if(writing&&priorRecord!=null&&NexusMeasuredProduction.carriedWriting(
                priorRecord.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract"))){
            require(rows.rows().any{it.getJSONObject("writing").has("carryDigests")}){
                "Keep the previously reviewed consequence condition. Add fresh cases that carry a revision through the conclusion."
            }
        }
        if(whole&&pin.profile=="E03"&&priorRecord!=null&&NexusGeometryReview.requiresMaterial(
                priorRecord.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract"))){
            require(rows.rows().all{it.getJSONObject("target").optString("materialViews")==NexusGeometryReview.OBSERVATION}){
                "Keep the approved material comparisons. Choose Geometry + material for each independent rig."
            }
        }
        if(whole&&pin.profile=="E04"&&priorRecord!=null&&NexusMeasuredProduction.drawnInterval(
                priorRecord.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract"))){
            require(rows.rows().any{it.getJSONObject("direction").has("boundaryInputs")}){
                "Keep the previously reviewed drawing interval. Add new, independently authorized drawing cases."
            }
        }
        if(inputMaximum!=null&&priorRecord!=null&&NexusMeasuredProduction.spatialIdentification(
                priorRecord.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract"))){
            require(rows.rows().all{it.getJSONObject("target").getString("condition") in NexusIdentificationReview.spatial}){
                "Keep the roster-free scope of this approval. A Character comparison is a separate review."
            }
        }
        if(inputMaximum!=null&&priorRecord!=null&&NexusMeasuredProduction.openSetRoster(
                priorRecord.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract"))){
            require(rows.rows().any{it.getJSONObject("target").getString("condition")==NexusIdentificationReview.empty}){
                "Keep the approved empty-scene and mixed-group checks. Add fresh independent originals for each."
            }
        }
        if(whole&&pin.profile=="E05"&&priorRecord!=null&&NexusSoundReview.fullArrangement(
                priorRecord.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract"))){
            require(rows.rows().any{it.getString("target") in NexusSoundReview.additional}){
                "Keep the approved form search and bar memory. Supply fresh independent cases for each arrangement mode."
            }
        }
        val pairs=voice!=null&&rows.rows().any{it.getJSONObject("contrast").has("phrasePlan")}
        if(voice!=null&&priorRecord!=null&&NexusVoiceReview.phraseSequence(
                priorRecord.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract"))){
            require(pairs){"Keep the independently reviewed joined and paused phrases. Choose fresh recordings."}
        }
        if(voice!=null)NexusVoiceReview.verify(rows,voice.first,voice.second)
        if(inputMaximum!=null)NexusIdentificationReview.verify(rows,q.getJSONObject("edition"))
        protectCases(pin.profile,rows,history,true)
        val pages=rows.rows().count{it.has("media")}
        val pcmBytes=rows.rows().fold(0L){total,row->Math.addExact(total,
            Math.addExact(row.optLong("pcmBytes",0L),row.optJSONObject("contrast")?.getLong("pcmBytes")?:0L))}
        val apngBytes=rows.rows().fold(0L){total,row->
            val bracket=row.optJSONObject("direction")?.has("boundaryInputs")==true
            Math.addExact(total,Math.multiplyExact(if(bracket)2L else 1L,row.optLong("apngBytes",0L)))
        }
        val geometry=if(whole&&pin.profile=="E03")NexusGeometryReview.allowance(rows,memory)else null
        val animation=if(whole&&pin.profile=="E04")NexusAnimationReview.allowance(c,base,pin,rows,signal,
            minOf(NexusNativeTaskOptions.positiveInteger(old.admission.resources,"output_bytes"),
                NexusNativeTaskOptions.positiveInteger(source.admission.resources,"output_bytes")),
            ((NexusPhoneBudget.spendable(root(c))-48*MIB)/2).coerceAtLeast(0L)) else null
        // One new signed composition is retained per arm. Do not allocate
        // file-size memory or borrow a later arm's storage. The same E01
        // reads the complete target for absence, the rival and the new K03.
        var issued=0L
        var compositionReads=0L
        val canvas=if(composition!=null){
            val consumer=NexusCreatorReview.consumer(c,composition)
            val rival=composition.getJSONObject("competing").getLong("bytes")
            val budget=NexusVisualReview.allowance(c,consumer,consumer,rows,signal,memory)
            val slots=Math.multiplyExact(arms.toLong(),rows.length().toLong())
            val free=NexusPhoneBudget.spendable(root(c))-48*MIB-NexusVisualReview.scratch(rows)
            issued=minOf(free/slots,NexusNativeTaskOptions.positiveInteger(old.admission.resources,"output_bytes"),
                NexusNativeTaskOptions.positiveInteger(source.admission.resources,"output_bytes"))
            require(issued>0){"Free space is required for the actual private K03 files and canvas scratch."}
            val controls=Math.multiplyExact(Math.addExact(consumer.bytes,rival),Math.multiplyExact(12L,budget.passes))
            val retained=Math.multiplyExact(issued,Math.addExact(slots,4L))
            compositionReads=Math.addExact(controls,retained)
            for(row in rows.rows()){
                val study=row.getJSONObject("study").put("maximumBytes",issued)
                val bytes=Math.addExact(study.getLong("sourceBytes"),Math.multiplyExact(2*MIB,study.getJSONArray("pages").length().toLong()))
                compositionReads=Math.addExact(compositionReads,Math.multiplyExact(bytes,4L))
            }
            val additional=if(rows.getJSONObject(0).has(NexusCreatorReview.PACKET))
                Math.multiplyExact(NexusCreatorReview.kinds.size.toLong(),2L)else 0L
            NexusVisualReview.Allowance(Math.addExact(Math.multiplyExact(budget.passes,6L),additional),
                Math.multiplyExact(budget.reads,6L))
        }else if(whole&&pin.profile in setOf("E01","E02"))NexusVisualReview.allowance(c,base,pin,rows,signal,memory) else null
        val units=if(writing)NexusWritingReview.passes(rows)else canvas?.passes?:animation?.passes?:if(whole&&pin.profile=="E05")maxOf(NexusSoundReview.allowance(c,pin,rows,signal),
            NexusSoundReview.allowance(c,base,rows,signal)) else if(pairs)2L else 1L
        val fileReads=Math.multiplyExact(Math.addExact(pin.bytes,base.bytes),Math.multiplyExact(6L,units))
        val originals=if(inputMaximum==null)0L else rows.rows().fold(0L){sum,row->Math.addExact(sum,row.getJSONObject("original").getLong("size"))}
        val mediaReads=Math.addExact(Math.addExact(Math.multiplyExact(4L,originals),geometry?.bytes?:0L),
            Math.addExact(Math.multiplyExact(if(voice==null)2L else if(pairs)5L else 3L,pcmBytes),Math.addExact(Math.multiplyExact(8L,apngBytes),animation?.readback?:0L)))
        val reads=Math.addExact(Math.addExact(128*MIB+pages*2*MIB,mediaReads),Math.addExact(fileReads,Math.addExact(compositionReads,canvas?.reads?:textLimit)))
        val work=Math.addExact(Math.addExact(Math.multiplyExact(16_000_000_000L,units),Math.multiplyExact(reads,32L)),Math.multiplyExact(8192L,pcmBytes))
        val limits=JSONObject().put("work",Math.addExact(work,animation?.observationWork?:geometry?.work?:0L)).put("read_bytes",reads).put("memory_bytes",memory)
            .put("output_bytes",Math.addExact(issued,Math.multiplyExact(16*MIB,units))).put("depth",128).put("branches",Math.multiplyExact(100000L,units))
        q.put("target",target).put("producerTrust",source.admission.trust).put("budget",limits)
            .put("profile",pin.profile).put("operation","phoneReview").put("independentCustody",true)
            .put("evaluatorNamespace",issuer(key)).put("ledger",File(root(c),"ledger").path)
            .put("cases",rows).put("excluded",history.excluded).put("predecessor",prior?:JSONObject.NULL)
            .put("executionAuthorized",true).put("evaluationGrant",true)
        q.put("generation",p.digest(java.util.UUID.randomUUID().toString()))
        require(!matchedMonitor||productionMonitor)
        if(productionMonitor){
            require(whole)
            q.put("productionMonitor",if(matchedMonitor)NexusProductionHistory.MATCHED else NexusProductionHistory.GRANT)
        }
        require(rows.length().toLong()*arms*65536<=memory/2){"Increase the memory allowance or reduce the case list"}
        return JSONObject().put("schema","nexus.phone-qualification/1").put("request",q)
            .put("remaining",rows.length()*arms+8).put("phase","approved")
    }
    private fun qualified(c:Context,pin:NexusPrivateReviewSource.Binding,state:JSONObject,signal:CancellationSignal,
                          preserved:NexusPrivateReviewSource.Binding?=null):JSONObject{
        val q=state.getJSONObject("request")
        // Only production can supply its just-resolved unrestricted
        // predecessor. Initial installation still requires the current head.
        val base=preserved?:checkNotNull(store.current(c,pin.profile,signal)).binding
        require(base.namespace==pin.namespace&&base.profile==pin.profile)
        val attested=checkNotNull(store.qualification(c,pin))
        val cert=attested.getJSONObject("certificate")
        val key=enrolled(c,pin.profile)
        require(state.getString("phase") in setOf("delivered","routed")&&state.getBoolean("routeIfQualified")&&
            q.getString("profile")==pin.profile&&q.getString("evaluatorNamespace")==issuer(key)&&q.getJSONObject("target").getString("baselineSha256")==base.sha&&
            q.getJSONObject("target").getString("candidateSha256")==pin.sha&&
            p.same(q.getJSONObject("producerTrust"),store.retained(c,pin).admission.trust)&&
            p.same(q.getJSONObject("producerTrust"),store.retained(c,base).admission.trust))
        val prior=store.qualification(c,base)?.getJSONObject("certificate")
        val verified=NexusCompetenceQualification.verify(c,pin,cert,signal,prior)
        val scope=verified.getJSONArray("scope")
        require(verified.getString("activation")=="scoped_components"&&scope.length()==1&&scope.getString(0)==store.scopedCapability(pin.profile)&&
            verified.getString("issuer")==issuer(key)&&verified.getString("baseline")==base.revision&&
            verified.getString("baselineSha256")==base.sha&&verified.getString("reviewDigest")==state.getString("reviewDigest")&&
            verified.getJSONObject("dependenciesBefore").length()==0&&verified.getJSONObject("dependenciesAfter").length()==0&&
            cert.getJSONObject("body").getString("allocation")==state.getString("allocation")&&
            p.same(verified,attested.getJSONObject("verification")))
        return verified
    }
    private fun approvedHistory(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject?{
        val state=loadGrant(job(c,pin.sha))?:return null
        if(state.optBoolean("historyStopped")||state.optString("phase")!="delivered"||!state.optBoolean("eligible"))return null
        val q=state.getJSONObject("request")
        if(q.optString("productionMonitor") !in setOf(NexusProductionHistory.GRANT,NexusProductionHistory.MATCHED))return null
        require(q.has("edition")&&q.getString("profile")==pin.profile&&q.getJSONObject("target").getString("candidateSha256")==pin.sha)
        return state
    }
    internal fun monitoredProduction(c:Context,profile:String)=store.learningLease(c,profile){
        val pin=store.current(c,profile,CancellationSignal())?.binding?:return@learningLease null
        pin.takeIf{approvedHistory(c,pin)!=null}
    }
    internal fun stopProductionHistory(c:Context,pin:NexusPrivateReviewSource.Binding)=store.learningLease(c,pin.profile){
        val state=checkNotNull(approvedHistory(c,pin))
        saveGrant(job(c,pin.sha),state.put("historyStopped",true))
    }

    /** Called only inside an already authorized workload monitor, with the
     * learning lease and phone capacity held. It cannot schedule that work. */
    internal fun productionHistory(c:Context,pin:NexusPrivateReviewSource.Binding,report:JSONObject,previous:JSONObject?,
                                   signal:CancellationSignal):JSONObject?{
        val state=approvedHistory(c,pin)?:return null
        val q=state.getJSONObject("request")
        val base=store.retainedBinding(c,pin.profile,report.getString("baseline"))
        val trusted=issuer(enrolled(c,pin.profile))
        val allocation=state.getString("allocation")
        require(q.getString("evaluatorNamespace")==trusted&&q.getJSONObject("target").getString("baselineSha256")==base.sha&&
            q.getJSONObject("edition").getString("suite")==report.getString("specification")&&
            p.same(q.getJSONObject("producerTrust"),store.retained(c,pin).admission.trust)&&
            p.same(q.getJSONObject("producerTrust"),store.retained(c,base).admission.trust))
        val qualification=report.getJSONObject("qualification")
        val cert=qualification.getJSONObject("certificate")
        require(cert.getJSONObject("body").getString("allocation")==allocation)
        val prior=if(cert.getJSONObject("body").getJSONObject("contract").isNull("predecessorProfile"))null
            else checkNotNull(store.qualification(c,base)).getJSONObject("certificate")
        val verified=NexusCompetenceQualification.requireActivation(c,pin,report,store.evidence(c,base),store.evidence(c,pin),signal,prior)
        require(verified.getString("issuer")==trusted&&verified.getString("reviewDigest")==state.getString("reviewDigest")&&
            verified.getString("candidateSha256")==pin.sha&&verified.getString("baselineSha256")==base.sha)
        val rows=q.getJSONArray("cases")
        val arms=if(q.getString("productionMonitor")==NexusProductionHistory.MATCHED){
            val matrix=verified.getJSONObject("productionMatrix")
            val changed=!p.same(verified.getJSONObject("dependenciesBefore"),verified.getJSONObject("dependenciesAfter"))
            require(q.getString("productionMatrix")==NexusProductionMatrix.MODE&&matrix.getString("allocation")==allocation&&
                matrix.get("protected")==true)
            NexusProductionMatrix.verify(matrix,verified.getString("contractDigest"),changed,rows.length())
            if(changed)4 else 2
        }else 1
        val check=NexusProductionHistory.request(previous,pin.sha,allocation,verified.getString("certificateDigest"),rows.length(),arms)
            ?:return p.copy(checkNotNull(previous)).put("exhausted",true)
        val scratch=when(pin.profile){
            "E07"->rows.getJSONObject(0).getLong("textBytes")
            "E04"->NexusAnimationReview.scratch(rows)
            else->NexusVisualReview.scratch(rows)
        }
        NexusNativeHost.initialize(c)
        var prefix:JSONObject?=null
        for(arm in 0 until arms){
            NexusPhoneBudget.ready(c,signal)
            available(c,q.getJSONObject("budget").getLong("memory_bytes"))
            require(NexusPhoneBudget.spendable(root(c))>=Math.addExact(48*MIB,scratch)){"Make room for the approved private production check."}
            val step=if(arms==1)check else NexusProductionHistory.step(check,arms,arm,prefix)
            val reply=observe(c,state,signal,"productionReplay",step)
            require(issuer(enrolled(c,pin.profile))==trusted&&
                p.same(q.getJSONObject("producerTrust"),store.retained(c,pin).admission.trust)&&
                p.same(q.getJSONObject("producerTrust"),store.retained(c,base).admission.trust))
            prefix=NexusProductionHistory.verify(step,reply)
        }
        return checkNotNull(prefix)
    }

    private fun activate(c:Context,pin:NexusPrivateReviewSource.Binding,state:JSONObject,signal:CancellationSignal):String{
        if(!state.optBoolean("eligible")||!state.getBoolean("routeIfQualified")){
            if(state.has("background")){
                NexusReviewDispatch.revoke(state)
                saveGrant(job(c,pin.sha),state)
            }
            return state.getString("result")
        }
        val verified=qualified(c,pin,state,signal)
        val capability=checkNotNull(store.scopedCapability(pin.profile))
        store.installScoped(c,pin,capability,verified,state.getString("allocation"),signal)
        state.put("phase","routed").put("result","Active for "+capability+". Other operations are unchanged.")
        NexusReviewDispatch.revoke(state)
        saveGrant(job(c,pin.sha),state)
        return state.getString("result")
    }
    private fun available(c:Context,memory:Long){
        val info=android.app.ActivityManager.MemoryInfo()
        checkNotNull(c.getSystemService(android.app.ActivityManager::class.java)).getMemoryInfo(info)
        require(memory>=MIB&&!info.lowMemory&&memory<=(info.availMem-info.threshold).coerceAtLeast(0L)/2){
            "Not enough working memory for the approved review. Resume after freeing memory."
        }
    }
    fun restore(c:Context,profile:String="E07")=store.learningLease(c,profile){
        val capability=checkNotNull(store.scopedCapability(profile))
        val route=checkNotNull(store.scopedRoute(c,profile,capability))
        store.stopScoped(c,profile,capability,route,"owner restored baseline")
        val message="Restored the original "+capability+" operation."
        val file=job(c,route.getString("candidate"))
        loadGrant(file)?.let{state->
            if(state.optString("allocation")==route.getString("allocation")){
                saveGrant(file,state.put("phase","restored").put("result",message))
            }
        }
        message
    }
    /** The caller supplies only an ordinary production request. The retired
     * historical input remains in its signed grant, never in the preview.
     * Each user action permits one historical replay, not a new experiment. */
    private fun <T> routed(c:Context,profile:String,signal:CancellationSignal,condition:String?,
                           invoke:(NexusPrivateReviewSource.Binding,String)->T):T=store.learningLease(c,profile){
        NexusPhoneBudget.exclusive(c,signal){
            val capability=checkNotNull(store.scopedCapability(profile))
            val route=store.scopedRoute(c,profile,capability)
            // A measured whole-file comparison did not certify generic
            // scoped fallback invocations on that newer package either.
            val base=store.generalUse(c,checkNotNull(store.current(c,profile,signal)),signal).binding
            var selected=base
            var note="Original "+profile+" edition"
            if(route!=null){
                val pin=store.retainedBinding(c,profile,route.getString("candidate"))
                val file=job(c,pin.sha)
                val state=checkNotNull(loadGrant(file,signal))
                require(route.getString("baseline")==base.sha)
                val certificate=qualified(c,pin,state,signal,base)
                require(certificate.getString("certificateDigest")==route.getString("certificate")&&
                    route.getString("allocation")==state.getString("allocation"))
                val covered=certificate.getJSONObject("capabilities").getJSONObject(capability).getJSONArray("conditions")
                if(condition!=null&&condition !in covered.strings()){
                    note="Outside the qualified conditions · original edition"
                }else{
                    val q=state.getJSONObject("request")
                    val index=state.optInt("nextHistorical",0)
                    val check=JSONObject().put("allocation",route.getString("allocation")).put("index",index)
                        .put("certificate",route.getString("certificate"))
                    require(NexusPhoneBudget.spendable(root(c))>=48*MIB)
                    available(c,q.getJSONObject("budget").getLong("memory_bytes"))
                    val replay=observe(c,state,signal,"historicalReplay",check)
                    require(replay.getString("schema")=="asterion.retired-replay/1"&&replay.getInt("index")==index&&
                        replay.getString("allocation")==route.getString("allocation")&&!replay.getBoolean("published"))
                    state.put("lastReplay",replay.getString("receipt")).put("nextHistorical",(index+1)%q.getJSONArray("cases").length())
                    if(replay.getBoolean("matched")){
                        selected=pin
                        note="Qualified "+capability+" · historical replay matched"
                        state.put("phase","routed")
                    }else{
                        store.stopScoped(c,profile,capability,route,replay.getString("receipt"))
                        note="Historical output changed · original "+profile+" edition restored"
                        state.put("phase","restored").put("result",note)
                    }
                    saveGrant(file,state)
                }
            }
            NexusPhoneBudget.ready(c,signal)
            val result=invoke(selected,note)
            signal.throwIfCanceled()
            if(selected!=base){
                enrolled(c,profile)
                require(p.same(checkNotNull(route),checkNotNull(store.scopedRoute(c,profile,capability))))
            }
            result
        }
    }
    /** One explicit Library search is one routed action. Complete the existing
     * independent replay once, then keep one admitted native reader through all
     * candidate windows. No evidence, evaluator records or model handle escapes. */
    internal fun rankDescriptions(c:Context,query:String,signal:CancellationSignal,
                                  visit:((String)->Double)->Unit):String {
        val missing="Qualify and activate E07 semantic entailment first, or choose another artwork search mode."
        val expected=checkNotNull(store.entailmentRoute(c)){missing}
        return routed(c,"E07",signal,"independent-family"){selected,_->
            // A regressed replay can restore a baseline. Do not rank with
            // that baseline or quietly swap editions within this request.
            check(selected.sha==expected.getString("candidate") &&
                p.same(expected,checkNotNull(store.entailmentRoute(c)){missing})){missing}
            NexusVisualKnowledge.read(c,selected,signal){native->
                visit { description ->
                    NexusPhoneBudget.ready(c,signal)
                    require(description.isNotBlank() && query.isNotBlank())
                    val input=JSONObject().put("brief",description)
                        .put("argument","Check the artwork description.").put("statement",query)
                    val result=JSONObject(native.request(JSONObject().put("method","nativeRoutedEntailment")
                        .put("expected",selected.revision).put("case",input).toString()))
                    signal.throwIfCanceled()
                    require(result.getString("revision")==selected.revision)
                    val raw=result.getJSONArray("logits")
                    require(raw.length()==3)
                    descriptionMargin(DoubleArray(3){raw.getDouble(it)})
                }
            }
            "E07 · "+selected.revision.take(12)
        }
    }

    /** Relative support over contradiction and unknown, not a probability
     * of visual resemblance and not a quality certificate. */
    internal fun descriptionMargin(logits:DoubleArray):Double {
        require(logits.size==3 && logits.all { it.isFinite() })
        return (logits[0]-maxOf(logits[1],logits[2])).also { require(it.isFinite()) }
    }

    fun decide(c:Context,input:JSONObject,signal:CancellationSignal):String=routed(c,"E07",signal,null){selected,note->
        val result=NexusVisualKnowledge.read(c,selected,signal){native->
            JSONObject(native.request(JSONObject().put("method","nativeRoutedEntailment").put("expected",selected.revision)
                .put("case",input).toString()))
        }
        require(result.getString("revision")==selected.revision)
        note+" · "+selected.revision.take(12)+"\n"+result.getString("label")
    }
    fun produce(c:Context,profile:String,input:JSONObject,image:Uri?,signal:CancellationSignal,project:String?=null):String{
        require(profile!="E07")
        val condition=when(profile){
            "E06"->if(input.getJSONArray("notes").length()==0)"speech" else "singing"
            "E09"->input.getString("argument")
            else->"independent-family"
        }
        return routed(c,profile,signal,condition){selected,note->
            val route=store.scopedRoute(c,profile,checkNotNull(store.scopedCapability(profile)))
                ?.takeIf{it.getString("candidate")==selected.sha}
            val provenance=JSONObject().put("schema","nexus.fixed-production/1").put("producer",selected.sha)
                .put("revision",selected.revision).put("condition",condition).put("zeroSeed",true)
                .put("operation",store.scopedCapability(profile)).put("instructionDigest",p.digest(input))
            if(route!=null)provenance.put("certificate",route.getString("certificate")).put("allocation",route.getString("allocation"))
                .put("baseline",route.getString("baseline"))
            val request=JSONObject().put("method","nativeScopedProduction").put("profile",profile)
                .put("expected",selected.revision).put("case",input)
            if(profile=="E08"){
                val view=NexusVisualKnowledge.projection(c,checkNotNull(image),signal)
                request.put("image",NexusProductionComparison.localizationTensor(view))
                provenance.put("source",view.getString("sha256"))
            }
            NexusVisualKnowledge.read(c,selected,signal){native->
                val output=JSONObject(native.request(request.toString()))
                signal.throwIfCanceled()
                if(route!=null){
                    enrolled(c,profile)
                    require(p.same(route,checkNotNull(store.scopedRoute(c,profile,checkNotNull(store.scopedCapability(profile))))))
                }
                if(profile=="E08"){
                    require(output.getString("revision")==selected.revision&&!output.getBoolean("canonicalWrite")&&
                        !output.getBoolean("qualityAccepted")&&p.sha.matches(output.getString("outputDigest")))
                    provenance.put("outputDigest",output.getString("outputDigest"))
                    NexusIntegratedResults.retainMask(c,selected,output.getJSONObject("maskLogits"),provenance,signal,project)
                }else{
                    require(output.getString("sourceRevision")==selected.revision&&p.sha.matches(output.getString("operationDigest")))
                    require((output.optJSONArray("artifacts")?.length()?:0)>0||
                        profile=="E09"&&(output.optJSONArray("objects")?.length()?:0)>0){"The producer returned no retainable output"}
                    // E09 delivers a proposal record only. Knowledge signing
                    // and K07 decisions remain in their normal owner flows.
                    NexusIntegratedResults.retain(c,selected,native,output.put("scopedProduction",provenance).toString(),signal,NexusIntegratedResults.Delivery(selected,project))
                }
            }
            note+" · "+selected.revision.take(12)+"\nSaved in Results."
        }
    }

    fun preview(c:Context,profile:String,input:JSONObject,image:Uri?,signal:CancellationSignal):JSONObject{
        require(profile!="E07")
        val condition=when(profile){
            "E06"->if(input.getJSONArray("notes").length()==0)"speech" else "singing"
            "E09"->input.getString("argument")
            else->"independent-family"
        }
        return routed(c,profile,signal,condition){selected,note->
            val request=JSONObject().put("method","nativeProductionProbe").put("profile",profile)
                .put("expected",selected.revision).put("seed",JSONArray(List(32){0}))
                .put("routedPreview",true).put("case",input)
            if(profile=="E08")request.put("image",NexusSealedCases.localizationInput(c,checkNotNull(image),signal))
            val result=NexusVisualKnowledge.read(c,selected,signal){native->JSONObject(native.request(request.toString()))}
            require(result.getString("revision")==selected.revision&&p.sha.matches(result.getString("outputDigest"))&&
                !result.getBoolean("canonicalWrite")&&!result.getBoolean("qualityAccepted"))
            result.getJSONObject("preview").put("route",note+" · "+selected.revision.take(12))
        }
    }

    /** A local "approved" phase can be stale after a process death. Never
     * replace a grant on the strength of the app journal alone. */
    fun control(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,action:String):String=
        store.learningLease(c,pin.profile){
            require(action in setOf("withdraw","status","extend","pause"))
            val file=job(c,pin.sha)
            if(action=="pause"){
                // Revocation must still work during heat or memory pressure
                // and while a different tool owns the global phone budget.
                val state=load(file)?:return@learningLease "No review has been submitted."
                NexusReviewDispatch.revoke(state)
                save(file,state)
                check(p.same(state,checkNotNull(load(file)))){"Could not save the pause. Try again."}
                return@learningLease "Background continuation paused. The signed ledger is preserved."
            }
            NexusPhoneBudget.exclusive(c,signal){
                val state=loadGrant(file,signal)?:return@exclusive "No review has been submitted."
                val phase=state.getString("phase")
                if(phase in setOf("routed","restored","delivered","withdrawn"))return@exclusive state.getString("result")
                val q=state.getJSONObject("request")
                require(q.getString("profile")==pin.profile&&q.getJSONObject("target").getString("candidateSha256")==pin.sha&&
                    q.getString("evaluatorNamespace")==issuer(enrolled(c,pin.profile)))
                NexusNativeHost.initialize(c)
                val reply=observe(c,state,signal,"reviewControl",if(action=="withdraw")"withdraw" else "status")
                val id=reply.getString("allocation")
                require(reply.getString("schema")=="asterion.phone-review/1"&&p.sha.matches(id)&&
                    (!state.has("allocation")||state.getString("allocation")==id))
                val actual=reply.getString("phase")
                if(actual=="withdrawn"||action=="withdraw"&&actual=="unallocated"){
                    require(actual!="unallocated"||phase=="approved"&&!state.has("allocation")){"Reservation history is missing"}
                    val message=if(state.optBoolean("reservedOnly"))"Unused request withdrawn. Reopen the private draft to correct labels and reattach the exact originals." else "Unused request withdrawn. You can now submit corrected cases."
                    NexusReviewDispatch.revoke(state)
                    saveGrant(file,state.put("phase","withdrawn").put("result",message).put("withdrawal",id))
                    return@exclusive message
                }
                if(action=="extend"){
                    require(state.getInt("remaining")==0){"The approved allowance still has steps remaining"}
                    // Approving more steps does not authorize running them unattended.
                    NexusReviewDispatch.revoke(state)
                    saveGrant(file,state.put("remaining",8).put("extensions",Math.addExact(state.optInt("extensions"),1)))
                }
                val prefix=if(action=="withdraw")"Evidence is locked. Resume this review. " else ""
                val queue=when{
                    !state.has("background")->""
                    !NexusReviewDispatch.authorized(state,pin.profile,pin.sha,state.getString("background"),System.currentTimeMillis())->
                        " · Charging approval expired. Resume manually."
                    state.optBoolean("dispatchPending")->" · Reopen Nexus to restore the charging schedule."
                    else->" · "+NexusReviewWorker.status(c,pin.sha,state.getString("background"))
                }
                prefix+actual+" · "+reply.getInt("finishedArms")+" / "+reply.getInt("arms")+" arms · "+state.getInt("remaining")+" steps left"+queue
            }
        }

    private fun deliverOutcome(c:Context,pin:NexusPrivateReviewSource.Binding,base:NexusPrivateReviewSource.Binding,
                               key:String,file:AtomicFile,state:JSONObject,result:JSONObject,
                               signal:CancellationSignal):String{
        val q=state.getJSONObject("request")
        require(result.getJSONObject("diagnosis").getJSONObject("body").getJSONObject("review")
            .getJSONObject("body").getString("allocation")==state.getString("allocation"))
        require(enrolled(c,pin.profile)==key&&p.same(q.getJSONObject("producerTrust"),store.retained(c,pin).admission.trust)&&
            p.same(q.getJSONObject("producerTrust"),store.retained(c,base).admission.trust))
        val review=NexusCompetenceQualification.accept(c,pin,result,signal)
        val capability=checkNotNull(store.scopedCapability(pin.profile))
        val status=if(review.qualification==null)"Diagnosis retained. "+(if(q.has("edition"))"The production edition" else capability)+" remains unqualified."
            else if(q.has("edition"))"Signed review for these conditions retained. Activation still requires the approved workload comparison."
            else "Qualified for "+capability+" only. No whole-edition change."
        state.put("phase","delivered").put("eligible",review.qualification!=null).put("result",status)
            .put("reviewDigest",result.getString("reviewDigest"))
        saveGrant(file,state)
        return activate(c,pin,state,signal)
    }

    private fun retainedCreatorDelivery(c:Context,pin:NexusPrivateReviewSource.Binding,base:NexusPrivateReviewSource.Binding,
                                        key:String,file:AtomicFile,state:JSONObject,signal:CancellationSignal):String?{
        if(pin.profile!="E09"||pin==base||!NexusCreatorReviewRecovery.canRejoin(state))return null
        val stored=store.retainedCreatorOutcome(c,pin)?:return null
        val result=NexusCreatorReviewRecovery.retainedReply(state,stored,File(root(c),"ledger").path)?:return null
        val q=state.getJSONObject("request")
        val target=q.getJSONObject("target")
        require(q.getString("evaluatorNamespace")==issuer(key)&&base.namespace==pin.namespace&&
            target.getString("namespace")==pin.namespace&&target.getString("baseline")==base.revision&&
            target.getString("baselineSha256")==base.sha&&target.getString("candidate")==pin.revision&&
            target.getString("candidateSha256")==pin.sha)
        signal.throwIfCanceled()
        require(p.same(q.getJSONObject("edition"),NexusJointActivation.experiment(c,pin,base,signal))){
            "The reviewed Creator workload or Knowledge changed."
        }
        // Reuse the same native verifier and atomic attachment path. The
        // attachment is idempotent; only the signed delivery cursor advances.
        return deliverOutcome(c,pin,base,key,file,state,result,signal)
    }

    /** Called before a campaign can promote an already delivered trial.
     * This cannot run a review arm, start a reservation, or grant monitoring. */
    internal fun rejoinRetainedCreatorDelivery(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal){
        if(pin.profile!="E09")return
        store.learningLease(c,pin.profile){
            val file=job(c,pin.sha)
            val signed=load(file)?:return@learningLease
            if(!NexusCreatorReviewRecovery.canRejoin(signed))return@learningLease
            NexusPhoneBudget.exclusive(c,signal){
                val state=NexusReviewEnvelope.reopen(file,signed,signal)
                val base=store.current(c,pin.profile,signal)?.binding?:return@exclusive
                if(base!=pin)retainedCreatorDelivery(c,pin,base,enrolled(c,pin.profile),file,state,signal)
            }
        }
    }

    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,text:String?,signal:CancellationSignal,routeIfQualified:Boolean,
            progress:(String)->Unit):String=runWithReferences(c,pin,text,signal,routeIfQualified,emptyList(),256L,false,progress=progress)
    internal fun runWithReferences(c:Context,pin:NexusPrivateReviewSource.Binding,text:String?,signal:CancellationSignal,
            routeIfQualified:Boolean,files:List<Uri>,memoryMiB:Long,whole:Boolean,queue:Boolean=false,worker:String?=null,
            chosen:Map<String,String>?=null,onFrozen:()->Unit={},productionMonitor:Boolean=false,matchedMonitor:Boolean=false,
            reservation:NexusReviewDraftVault.Saved?=null,startReserved:Boolean=false,progress:(String)->Unit):String=store.learningLease(c,pin.profile){
        NexusPhoneBudget.exclusive(c,signal){
            val capability=checkNotNull(store.scopedCapability(pin.profile))
            require(pin.kind=="integrated")
            val file=job(c,pin.sha)
            val previous=loadGrant(file,signal)?.takeUnless{it.getString("phase")=="withdrawn"}
            if(reservation!=null){
                require(previous==null&&!queue&&worker==null&&!startReserved&&reservation.edition==whole){
                    "Resolve any existing review before reserving a new independent set."
                }
                val selected=reservation.cases.flatMap{it.sources.values}
                require(NexusReviewIntake.matches(reservation.cases,text,signal)&&selected.map{it.uri}==files&&
                    selected.associate{it.name to it.sha}==chosen&&selected.none{it.uri==Uri.EMPTY}){
                    "The independent labels or references changed. Check the complete draft."
                }
            }
            if(previous?.optBoolean("reservedOnly")==true)require(worker==null&&startReserved&&text==null){
                "Cases are reserved only. Start the sealed review explicitly or withdraw it for correction."
            }
            fun authorized(){
                if(worker==null)return
                val grant=checkNotNull(previous)
                require(NexusReviewDispatch.authorized(grant,pin.profile,pin.sha,worker,System.currentTimeMillis())){
                    "Charging approval expired or was paused. Resume manually."
                }
                signal.throwIfCanceled()
            }
            authorized()
            if(previous?.optString("phase")=="delivered")return@exclusive activate(c,pin,previous,signal)
            if(previous?.optString("phase") in setOf("routed","restored"))return@exclusive checkNotNull(previous).getString("result")
            require(previous==null||text==null){"A review is already frozen. Resume that exact review instead."}
            val key=enrolled(c,pin.profile)
            val current=checkNotNull(store.current(c,pin.profile,signal))
            val base=current.binding
            if(previous!=null&&pin.profile=="E09"){
                retainedCreatorDelivery(c,pin,base,key,file,previous,signal)?.let{return@exclusive it}
            }
            if(previous==null&&!whole&&routeIfQualified)require(store.generalUse(c,current,signal).binding==base){
                "Keep the active fixed operation and review the measured production conditions instead. A different unrestricted predecessor cannot be substituted."
            }
            val history=history(c,pin,base,signal,previous?.getJSONObject("request")?.has("edition")?:whole)
            val state=previous?:kotlin.run{
                val memory=Math.multiplyExact(memoryMiB,MIB)
                available(c,memory)
                grant(c,pin,base,checkNotNull(text){"No outstanding authorization"},key,history,files,signal,memory,whole,chosen,productionMonitor,matchedMonitor)
                    .put("routeIfQualified",routeIfQualified&&!whole).also{grant->
                        if(reservation!=null){
                            // Crash before the journal write: this remains an
                            // ordinary draft. After it: only authoritative
                            // withdrawal can make the draft editable again.
                            NexusReviewDraftVault.Owner(root(c),pin,base,issuer(key)).save(reservation,signal)
                            grant.put("reservedOnly",true)
                        }
                        NexusReviewEnvelope.freeze(file,grant,signal)
                        saveGrant(file,grant,signal,onFrozen)
                    }
            }
            val q=state.getJSONObject("request")
            if(q.has("edition"))require(p.same(q.getJSONObject("edition"),NexusJointActivation.experiment(c,pin,base,signal))){
                "The approved Knowledge, interpreter or prospective suite changed"
            }
            if(pin.profile=="E08"&&q.has("edition"))NexusIdentificationReview.verify(q.getJSONArray("cases"),q.getJSONObject("edition"))
            protectCases(pin.profile,q.getJSONArray("cases"),history,false)
            require(state.getString("schema")=="nexus.phone-qualification/1"&&q.getString("profile")==pin.profile&&q.getString("evaluatorNamespace")==issuer(key)&&
                q.getJSONObject("target").getString("baselineSha256")==base.sha&&q.getJSONObject("target").getString("candidateSha256")==pin.sha&&
                q.getJSONArray("excluded").let{held->
                    held.length()==history.excluded.length()&&(0 until held.length()).all{held.getString(it)==history.excluded.getString(it)}
                }){"The producer, acquired roots or development history changed"}
            // A crash after saving the grant but before key deletion can
            // only resume this exact job. Destroy the editable preparation
            // before any step capable of exposing evidence or starting work.
            if(reservation==null){
                NexusReviewDraftVault.erase(root(c),pin.sha)
                if(state.optBoolean("reservedOnly")){
                    require(startReserved&&worker==null)
                    signal.throwIfCanceled()
                    state.remove("reservedOnly")
                    saveGrant(file,state)
                }
            }
            if(queue&&state.getInt("remaining")>0){
                require(worker==null)
                signal.throwIfCanceled()
                dispatch(c,pin,file,state,null)
                return@exclusive "Queued on power. Check sealed progress or pause background work here."
            }
            if(worker==null&&state.has("background")){
                NexusReviewDispatch.revoke(state)
                saveGrant(file,state)
            }
            val until=android.os.SystemClock.elapsedRealtime()+180000L
            NexusNativeHost.initialize(c)
            fun deliver(result:JSONObject):String=deliverOutcome(c,pin,base,key,file,state,result,signal)
            // The final JNI reply can be lost after the evaluator signed
            // its release. Zero allowance still forbids another observation;
            // this protected host operation can only read that exact outcome.
            if(NexusCreatorReviewRecovery.eligible(state,pin.profile)){
                authorized()
                val request=NexusCreatorReviewRecovery.request(state,pin.profile,File(root(c),"ledger").path)
                if(request!=null){
                    available(c,q.getJSONObject("budget").getLong("memory_bytes"))
                    val retained=NexusFirstFiles.reviewLocal(request.toString(),signal)
                    if(NexusCreatorReviewRecovery.deliverable(state,retained))return@exclusive deliver(retained)
                }
            }
            while(state.getInt("remaining")>0){
                authorized()
                if(worker!=null&&android.os.SystemClock.elapsedRealtime()>=until){
                    dispatch(c,pin,file,state,worker)
                    return@exclusive NexusReviewWorker.MORE
                }
                NexusPhoneBudget.ready(c,signal)
                require(enrolled(c,pin.profile)==key&&p.same(q.getJSONObject("producerTrust"),store.retained(c,pin).admission.trust)&&
                    p.same(q.getJSONObject("producerTrust"),store.retained(c,base).admission.trust))
                available(c,q.getJSONObject("budget").getLong("memory_bytes"))
                val scratch=if(pin.profile=="E07"&&q.has("edition"))q.getJSONArray("cases").getJSONObject(0).getLong("textBytes")
                    else if(pin.profile=="E04"&&q.has("edition"))NexusAnimationReview.scratch(q.getJSONArray("cases"))
                    else NexusVisualReview.scratch(q.getJSONArray("cases"))
                val issuance=if(pin.profile=="E09"&&q.has("edition"))q.getJSONArray("cases").getJSONObject(0)
                    .getJSONObject("study").getLong("maximumBytes")else 0L
                check(NexusPhoneBudget.spendable(root(c))>=Math.addExact(48*MIB+scratch,issuance)){"Preserve space for private review scratch and the next ledger transaction"}
                state.put("remaining",state.getInt("remaining")-1)
                saveGrant(file,state)
                if(reservation!=null){
                    require(state.getBoolean("reservedOnly")&&state.getString("phase")=="approved")
                    val reply=observe(c,state,signal,"reviewControl","reserve")
                    val id=reply.getString("allocation")
                    require(reply.getString("schema")=="asterion.phone-review/1"&&p.sha.matches(id)&&
                        reply.getString("phase")=="reserved"&&reply.getInt("finishedArms")==0)
                    saveGrant(file,state.put("allocation",id).put("phase","reserved"))
                    return@exclusive "Reserved. No trial output has been produced. Start this sealed review, or withdraw it and reopen the private draft to correct an entry."
                }
                val result=observe(c,state,signal)
                if(result.getString("schema")=="asterion.independent-outcome/1")return@exclusive deliver(result)
                require(result.getString("schema")=="asterion.phone-review/1")
                val id=result.getString("allocation")
                require(!state.has("allocation")||state.getString("allocation")==id)
                state.put("allocation",id).put("phase",result.getString("phase"))
                saveGrant(file,state)
                progress(result.getString("phase")+" · "+result.getInt("finishedArms")+" / "+result.getInt("arms"))
            }
            error("Evaluation authorization exhausted. No further work started.")
        }
    }
}

@Composable
internal fun NexusPhoneReviewUi(pin:NexusPrivateReviewSource.Binding,refresh:suspend ()->Unit){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val profile=pin.profile
    val capability=checkNotNull(NexusIntegratedExecutables.scopedCapability(profile))
    var background by remember(pin.sha){mutableStateOf(false)}
    val draft=rememberNexusReviewDraft(pin)
    val whole=draft.edition
    val batch=remember(draft.cases){draft.submission()}
    val media=profile in setOf("E01","E02","E05","E06","E08")||whole&&profile in setOf("E03","E04","E09")
    var route by remember(pin.sha){mutableStateOf(false)}
    var monitorProduction by remember(pin.sha,whole){mutableStateOf(false)}
    var matchControls by remember(pin.sha,whole,monitorProduction){mutableStateOf(false)}
    var bulkText by remember(pin.sha){mutableStateOf("")}
    var bulkFiles by remember(pin.sha){mutableStateOf(emptyList<Uri>())}
    var memory by remember(pin.sha){mutableStateOf("256")}
    var message by remember(pin.sha){mutableStateOf("")}
    var active by remember(pin.sha){mutableStateOf<CancellationSignal?>(null)}
    DisposableEffect(pin.sha){onDispose{active?.cancel()}}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){files->
        if(files.isNotEmpty())bulkFiles=files
    }
    val sheet=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&active==null){
            val signal=CancellationSignal()
            active=signal
            scope.launch{
                try{
                    bulkText=withContext(Dispatchers.IO){
                        checkNotNull(c.contentResolver.openInputStream(uri)).use{input->
                            NexusReviewIntake.read(input,signal)
                        }
                    }
                }catch(e:Exception){message=e.message?:"Could not read the selected list"}
                finally{active=null}
            }
        }
    }
    val bulkInput=if(draft.bulk)bulkText else null
    val hasInput=if(bulkInput!=null)remember(bulkInput){bulkInput.isNotBlank()}else batch.cases.isNotEmpty()
    val references=if(draft.bulk)bulkFiles else batch.files
    val canSwitch=active==null&&!draft.changing&&!hasInput&&references.isEmpty()
    fun clearDraft(){bulkText="";bulkFiles=emptyList();draft.wipe()}
    var confirmDiscard by remember(pin.sha){mutableStateOf(false)}
    fun prepare(action:String){
        val signal=CancellationSignal()
        active=signal
        val snapshot=NexusReviewDraftVault.Saved(draft.edition,draft.cases)
        scope.launch{
            try{
                when(action){
                    "save"->{
                        withContext(Dispatchers.IO){NexusPhoneReview.protectDraft(c,pin,signal,snapshot)}
                        message="Encrypted draft saved on this phone. Any later edits must be saved again."
                    }
                    "open"->{
                        val restored=withContext(Dispatchers.IO){NexusPhoneReview.openDraft(c,pin,signal)}
                        signal.throwIfCanceled()
                        draft.open(restored)
                        message="Opened "+restored.cases.size+" cases. Check the labels and reattach original files before freezing."
                    }
                    "erase"->{
                        withContext(Dispatchers.IO){NexusPhoneReview.discardDraft(c,pin)}
                        message="Saved draft removed. Any open edits are still in memory."
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(_:java.io.FileNotFoundException){message="No private draft is saved for this trial."}
            catch(e:Exception){message=if(signal.isCanceled)"Stopped." else e.message?:"The protected draft is unavailable."}
            finally{active=null}
        }
    }
    fun launch(enroll:Boolean,resume:Boolean=false,control:String?=null,reserve:Boolean=false){
        val signal=CancellationSignal()
        active=signal
        val enqueue=background
        val edition=whole
        val allowRoute=route&&!edition
        val checkAfterActivation=!resume&&edition&&monitorProduction
        val replayControls=checkAfterActivation&&matchControls
        val snapshot=if(reserve)NexusReviewDraftVault.Saved(edition,draft.cases)else null
        val files=if(resume)emptyList()else references
        val chosen=if(resume||draft.bulk)null else batch.digests
        val grant=if(resume)256L else memory.toLongOrNull()?:0L
        scope.launch{
            try{
                message=withContext(Dispatchers.IO){
                    if(control!=null){
                        if(control=="pause")NexusReviewWorker.pause(c,pin,signal)
                        else NexusPhoneReview.control(c,pin,signal,control)
                    }
                    else if(enroll)"Independent evaluator "+NexusPhoneReview.enroll(c,profile)
                    else{
                        val input=if(resume)null else bulkInput?:NexusReviewIntake.materialize(batch.cases,signal)
                        val result=NexusPhoneReview.runWithReferences(c,pin,input,signal,allowRoute,files,grant,edition,queue=enqueue,chosen=chosen,productionMonitor=checkAfterActivation,
                            matchedMonitor=replayControls,reservation=snapshot,startReserved=resume,onFrozen={android.os.Handler(android.os.Looper.getMainLooper()).post{clearDraft()}}){update->
                            scope.launch{if(active===signal)message=update}
                        }
                        val continuation=if(enqueue||reserve)null else NexusImprovementCampaign.delivered(c,pin,signal)
                        listOfNotNull(result,continuation).joinToString("\n")
                    }
                }
                if(!enroll&&control==null){if(!resume)clearDraft();refresh()}
            }catch(e:Exception){message=if(signal.isCanceled)"Stopped. Resume the same observation ledger." else e.message?:"Review unavailable"}
            finally{active=null}
        }
    }
    Text("Independent qualification · "+capability,style=MaterialTheme.typography.titleMedium)
    Text("Enroll a separate device signing key. Keep all related works in one family. Only fresh independent references may be used here.")
    OutlinedButton(enabled=active==null,onClick={launch(true)}){Text("Enroll on this phone")}
    if(NexusJointActivation.changesAllowed(profile)){
        Text(if(whole)"Production conditions" else "Single capability · "+capability)
        Switch(checked=whole,onCheckedChange={draft.reset();draft.edition=it},enabled=canSwitch)
        Text("Review the listed production conditions and their frozen Knowledge. This is not a judgment on unrelated uses or artistic quality. Requires a production workload approved before learning. A changed interpreter or Knowledge set runs four combinations. Each resolver must produce the expected fields from the request alone. Only the original workload authorization can permit activation.")
    }
    if(canSwitch)TextButton(onClick={draft.reset();draft.expanded=false;draft.bulk=!draft.bulk}){
        Text(if(draft.bulk)"Use guided case entry" else "Import an existing case sheet instead")
    }
    if(draft.bulk)Text("Paste or choose one tab-separated row per case. "+
        if(whole&&profile=="E07")NexusWritingReview.guide+" "+NexusWritingConsequences.GUIDE+" "+NexusWritingContinuity.GUIDE
        else if(profile=="E07")"Family ⇥ premise ⇥ plan ⇥ statement ⇥ entailed / contradicted / unknown. Include all labels."
        else if(whole&&profile in setOf("E01","E02"))NexusVisualReview.guide
        else if(whole&&profile=="E03")NexusGeometryReview.guide
        else if(whole&&profile=="E09")NexusCreatorReview.guide
        else if(whole&&profile=="E08")NexusIdentificationReview.guide
        else if(whole&&profile=="E04")NexusAnimationReview.guide
        else if(whole&&profile=="E05")NexusSoundReview.guide
        else if(whole&&profile=="E06")NexusVoiceReview.guide
        else NexusSealedCases.guide(profile))
    Text(when(profile){
        "E01","E02"->if(whole)"Use 12 independent families each for creation and protected edits, opaque frames of at least one megapixel. Both BEFORE and AFTER must come from the untouched holdout roster. New reviews measure the signed grid and full progressive raster, then reopen each full-size PNG and verify every decoded channel. No scene markup, repair or artistic acceptance."
            else "Choose unused references committed in the approved image holdout roster. Checks the 32 × 32 projection and native-resolution contrast, directional edges and chroma throughout the finished PNG."
        "E03"->if(whole)NexusGeometryReview.directions else "Measures mesh proportions, with topology, winding and skinning guards."
        "E04"->if(whole)"Select complete independent APNGs matching the signed frame size, one play at the requested fps. Reviews every frame’s appearance and trajectory, including camera changes. Optional Between drawings cases share the two drawing prompts, not their interiors. Not identity, contacts or inferred depth."
            else "Use total travel or start with ‘path ’ and supply a cumulative x y offset after each transition, separated by /. Use fractions of the frame from the first position. Each format needs 12 independent families. This measures screen motion."
        "E05"->if(whole)"Compares delivered audio, pitch-class movement, accents and recurrence at seed 0. Start with windows, developments and reprises. For search and bar memory add all six extended modes, with 12 or more independent families in each. Not subjective musical approval." else "Compares independent stereo recordings. No arrangement or subjective musical approval."
        "E06"->if(whole)NexusVoiceReview.directions else "Include both speech and singing. Acoustic checks do not certify words or speaker identity."
        "E07"->if(whole)"Use long reports (at least 1,024 non-repeated prose characters) and protected revisions. Request standalone A < B lines between successive events, with first < last in the conclusion. A revision inserts an event between the chosen pair and keeps an exact clause. Separate controls still need entailed, contradicted and unknown. This checks controlled chronology, not unrestricted literary or semantic quality."
            else "Requires no loss of a correct answer and compares half Brier loss."
        "E08"->if(whole)"Use original images and 12 or more independent families per condition. With no approved roster, use only Spatial: one subject, groups and empty frames. Label every cell from the top left, using 0 for background and a distinct symbol per subject. With a roster, cover each Character alone, unfamiliar subjects and groups. Optionally add both empty frames and groups with each Character among unknowns. Whole-frame comparisons do not establish identity."
            else "Enter a normalized box, ‘absent’ for a negative image, or a grid such as ‘mask 000/011/0?1’. Label background 0, foreground 1 and uncertain areas ?. Each format needs 12 independent families. These checks cover localization only."
        "E09"->if(whole)"Use wholly independent studies with at least three opaque originals each. For familiar layouts use new examples; also include unfamiliar layouts. Use a separate Illustration target of at least one megapixel with distinct areas of contrast. The same Illustration edition reopens all three PNGs. Each new private K03 must beat both alternatives (no composition and the frozen rival) on fidelity and spatial organization, without worse edge placement, direction or contrast hierarchy. Not artistic approval or a Library release."
            else "Include a relational assertion for each chosen Knowledge kind. Checks proposals, not downstream Knowledge behavior."
        else->error("Unavailable qualification")
    })
    if(whole&&profile=="E06"){
        var voiceClock by remember(pin.sha){mutableStateOf("")}
        TextButton(enabled=active==null,onClick={
            val signal=CancellationSignal()
            active=signal
            scope.launch{
                try{
                    voiceClock=withContext(Dispatchers.IO){
                        val info=NexusVoiceReview.inspect(c,pin,signal)
                        val inventory=info.getJSONArray("inventory")
                        "Stereo PCM16 at "+info.getInt("sampleRate")+" Hz · candidate phone inventory · "+
                            (0 until inventory.length()).joinToString(" · "){i->
                                val entry=inventory.getJSONObject(i)
                                entry.getString("language")+" "+entry.getInt("id")+" "+entry.getString("symbol")
                            }
                    }
                }catch(e:CancellationException){throw e}
                catch(e:Exception){message=e.message?:"Could not read the signed vocal clock"}
                finally{active=null}
            }
        }){Text("Show signed sample clock and phone IDs")}
        if(voiceClock.isNotBlank())Text(voiceClock)
        Text("This reads the inventory only. The earlier edition must agree on every reviewed sound and sample rate.")
    }
    if(!draft.bulk){
        NexusReviewCaseBuilder(profile,draft,active==null)
        Text("Optional private draft · encrypted labels, filenames and fingerprints on this phone only. No permission to reopen files is kept. Starting evaluation retires this editable copy.")
        if(draft.cases.isEmpty()){
            OutlinedButton(enabled=active==null&&!draft.changing,onClick={prepare("open")}){Text("Open saved private draft")}
        }else{
            OutlinedButton(enabled=active==null&&!draft.changing,onClick={prepare("save")}){Text("Save or replace private draft")}
        }
        TextButton(enabled=active==null&&!draft.changing,onClick={confirmDiscard=true}){Text("Remove saved draft")}
        if(confirmDiscard)AlertDialog(onDismissRequest={confirmDiscard=false},
            title={Text("Remove this saved draft?")},
            text={Text("Only the encrypted preparation for this trial is removed. Open edits, original files and the signed review ledger are unchanged.")},
            confirmButton={TextButton(onClick={confirmDiscard=false;prepare("erase")}){Text("Remove")}},
            dismissButton={TextButton(onClick={confirmDiscard=false}){Text("Keep")}})
    }else{
    OutlinedButton(enabled=active==null,onClick={sheet.launch(arrayOf("text/*","application/octet-stream"))}){
        Text("Choose case list")
    }
    // A loaded file can span many screens. Do not lay out every character
    // in a single editable Compose paragraph on every keystroke.
    if(bulkText.length>16384){
        Text("Long private list loaded · "+bulkText.length+" characters. Choose a revised list to replace it.")
        TextButton(enabled=active==null,onClick={bulkText=""}){Text("Clear case list")}
    }else OutlinedTextField(bulkText,{if(it.length<=NexusReviewIntake.window())bulkText=it
        else message="Not enough available memory for that list."},enabled=active==null,maxLines=6,label={Text("Independent originals")})
    if(media)OutlinedButton(enabled=active==null,onClick={
        picker.launch(if(profile=="E03")arrayOf("model/gltf-binary","application/octet-stream")else if(profile=="E04")arrayOf("image/*","application/octet-stream")else if(profile=="E05"||profile=="E06")arrayOf("audio/*","application/octet-stream")else arrayOf("image/*"))
    }){Text("Choose matching references · "+references.size+" selected")}
    if(bulkFiles.isNotEmpty())TextButton(enabled=active==null,onClick={bulkFiles=emptyList()}){Text("Clear file selection")}
    }
    val projection by produceState<String?>(null,bulkInput,batch.cases,whole,profile){
        value=null
        if(hasInput)try{
            value=withContext(Dispatchers.Default){
                val lines=bulkInput?.lineSequence()?:batch.cases.asSequence().map{it.row}
                NexusReviewIntake.coverage(lines,profile,whole)
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){value="Check the private case list before freezing."}
    }
    Text("At least 12 independent families per condition. This is an intake minimum, not a pass. Complete pairs, all preservation guards and ≥0.01 confidence-adjusted gain are required. Family error budget 5%.")
    projection?.let{Text(it)}
    OutlinedTextField(memory,{if(it.length<=7&&it.all(Char::isDigit))memory=it},enabled=active==null,
        label={Text("Memory limit per step · MiB")})
    if(whole&&profile=="E03")Text("Geometry adds one read of all held GLBs per step, plus 512 work units per GLB byte and 65,536 per cell of the largest square review grid. Material comparisons add 4,096 per cell across the held grids plus one output grid at the largest size. No resolution is reduced to fit.")
    Text("By approving I confirm these references are permitted for independent review and separate from learning and development. Freeze now, before either arm runs. Cases retire before observation. Two runs per row (four for a changed interpreter or Knowledge set) plus eight ledger or recovery steps. Per step: 16 MiB output, reads up to six times both files plus 128 MiB and 2 MiB per media row plus twice the sealed PCM bytes (three times for paired vocal references, five times for two-phrase Voice with up to twelve reads of both editions), 16 billion work units plus 32 per authorized read byte and 8192 per PCM byte.")
    if(whole){
        Text("Also check production history after activation")
        Switch(checked=monitorProduction,onCheckedChange={monitorProduction=it},enabled=active==null)
        Text("Each separately authorized workload replay can compare the accepted edition with one retired production case, in order, at most once per case. The original step limits apply. No fresh qualification, training, new Knowledge or background permission. A measured regression can restore the previous edition. Stop these checks in the comparison panel.")
        if(monitorProduction){
            Text("Repeat the original controls too")
            Switch(checked=matchControls,onCheckedChange={matchControls=it},enabled=active==null)
            Text(if(matchControls)"Each replay uses two steps for that case, or four if dependencies changed. Every arm runs at most once. A changed or unavailable control blocks the private verdict. The ordinary regression checks still apply."
                else "One step for the accepted edition only. Earlier producers and mixed combinations will not run.")
        }
    }
    if(whole)Text("When dependencies change, all four combinations run. Each condition gives every independent family equal weight. Only the complete pair can qualify. A loss against either isolated change blocks it.")
    if(whole&&profile=="E09"){
        Text("Composition runs one complete study, private signing and three full Illustration passes per arm. File and work allowances scale with the signed window count, originals and controls. Retained file space is shared across all arms and bounded by both production grants and free storage after scratch and reserves.")
        Text("For Creator succession, add seven proposal checks to every study. Each arm runs a fresh request and proposal for each kind, K01 through K07. A failed value, relationship or tree check blocks the successor regardless of its Illustration score. Only K03 is issued privately. No Knowledge is published.")
    }
    if(whole&&profile=="E07")Text("Writing scales those limits by the longest complete plan, including every carried section. Carried revisions need 12 more independent families and at least two later sections each. Adding recall needs all three previous groups plus 12 different recall families. " +NexusWritingContinuity.GUIDE+" "+NexusWritingConsequences.FORMAT+" Give only the format to Writing, not the held answers. All sections must fit the signed context and private storage allowance.")
    if(whole&&profile in setOf("E01","E02"))Text("Canvas limits scale by the frame area and signed window count. Reserve private space for the original raster pair and streamed refinement.")
    if(whole&&profile=="E04")Text("For the silent Animation review, allow eight reads of each sealed APNG and another eight only for Between drawings. Directed shots use one private temporary APNG, bounded by both editions and available storage, with up to eight reads of the largest such file. The reviewer reopens every delivered picture and checks the clock before accepting a comparison. Only Between drawings discloses the first and last drawings to both producers, never the interior frames. Include 12 or more additional independent families if you use it. File reads, work base, branch and internal output allowances scale by the longest shot plan’s generation and projection passes. Motion work is also metered per actual pixel and pyramid level. The memory limit stays fixed.")
    if(whole&&profile=="E05")Text("Sound allowances scale by the longest sequence on either edition. Whole-form search reserves up to four paths per choice. Bar memory reserves two passes per aligned span and the preceding bar must fit the unchanged memory allowance.")
    if(!whole){
        Text("Use a qualified result only for "+capability+". Leave off to retain the trial for inspection.")
        Switch(checked=route,onCheckedChange={route=it},enabled=active==null)
    }
    Switch(checked=background,onCheckedChange={background=it},enabled=active==null)
    Text("Continue this exact sealed review while charging for up to seven days. Reopening Nexus can restore an interrupted handoff without extending that time. Android may defer work. Existing campaign comparison and monitoring permissions still apply. No new learning or evidence is authorized.")
    if(!draft.bulk&&draft.changing)Text("Save or cancel the current entry before freezing the complete set.")
    val ready=active==null&&!draft.changing&&(draft.bulk||draft.missing.isEmpty())&&hasInput&&(!media||references.isNotEmpty())&&(memory.toLongOrNull()?:0)>0
    if(!draft.bulk&&!background&&draft.cases.isNotEmpty()){
        Text("Reserve without running: save or replace the encrypted draft, verify and freeze the cases, then stop before either trial runs. One statistical attempt is spent even if you withdraw. Only you can start a reserved review.")
        OutlinedButton(enabled=ready,onClick={launch(false,reserve=true)}){Text("Reserve only · keep draft for correction")}
    }
    Button(enabled=ready,onClick={launch(false)}){Text(if(background)"Freeze and queue review" else "Freeze and evaluate this pair")}
    if(active==null){
        TextButton(onClick={launch(false,true)}){Text(if(background)"Start or resume sealed review while charging" else "Start reserved or resume sealed review")}
        TextButton(onClick={launch(false,control="pause")}){Text("Pause background work")}
        TextButton(onClick={launch(false,control="status")}){Text("Check sealed progress")}
        TextButton(onClick={launch(false,control="withdraw")}){Text("Withdraw unused review for correction")}
        Text("After an unused withdrawal, open the saved private draft to correct cases. Starting the review erases that draft. Retired evidence stays locked. If interruptions exhausted the allowance, approve eight more steps under the same limits.")
        TextButton(onClick={launch(false,control="extend")}){Text("Approve eight recovery steps")}
    }
    else TextButton(onClick={active?.cancel()}){Text("Stop review")}
    if(message.isNotEmpty())Text(message)
}

@Composable
internal fun NexusEntailmentUi(){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var premise by remember{mutableStateOf("")}
    var plan by remember{mutableStateOf("")}
    var statement by remember{mutableStateOf("")}
    var status by remember{mutableStateOf("")}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    var routed by remember{mutableStateOf(false)}
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    LaunchedEffect(status){routed=withContext(Dispatchers.IO){NexusIntegratedExecutables.entailmentRoute(c)!=null}}
    fun run(restore:Boolean){
        val signal=CancellationSignal()
        active=signal
        val input=JSONObject().put("brief",premise).put("argument",plan).put("statement",statement)
        scope.launch{
            try{status=withContext(Dispatchers.IO){
                if(restore)NexusPhoneReview.restore(c) else NexusPhoneReview.decide(c,input,signal)
            }}catch(e:Exception){status=if(signal.isCanceled)"Stopped" else e.message?:"Entailment unavailable"}
            finally{active=null}
        }
    }
    Text("Check a statement",style=MaterialTheme.typography.titleMedium)
    OutlinedTextField(premise,{premise=it},label={Text("Premise")})
    OutlinedTextField(plan,{plan=it},label={Text("Plan")})
    OutlinedTextField(statement,{statement=it},label={Text("Statement")})
    if(routed){
        Text("Includes one independent replay under the original per-step allowance. A changed output restores the original edition.")
        TextButton(enabled=active==null,onClick={run(true)}){Text("Restore original entailment")}
    }
    Button(enabled=active==null&&listOf(premise,plan,statement).all{it.isNotBlank()},onClick={run(false)}){
        Text(if(routed)"Replay and check" else "Check statement")
    }
    if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
    if(status.isNotBlank())Text(status)
}

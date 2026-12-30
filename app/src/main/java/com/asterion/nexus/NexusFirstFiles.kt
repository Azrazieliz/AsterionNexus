package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** No source package, imported Creator or caller-selected path is required.
 * The existing neutral writer stages ONE signed private candidate. Existing
 * bytes are never reused without a complete exact read-only verification. */
internal object NexusFirstFiles {
    private val p=NexusCorpusProtocol
    private external fun begin0():Long
    private external fun close0(ticket:Long)
    private external fun stage0(request:ByteArray,ticket:Long):ByteArray
    private external fun construct0(request:ByteArray):ByteArray
    /** App-owned serialization uses the same native writer, without the
     * historical external first-edition issuance form. No learned plan may
     * supply this envelope's paths, key descriptor or resource grant. */
    private external fun review0(request:ByteArray,ticket:Long):ByteArray
    internal fun constructIntegrated(request:String,s:CancellationSignal)=invokeHost(request,s,false)
    internal fun reviewLocal(request:String,s:CancellationSignal)=invokeHost(request,s,true)
    private fun invokeHost(request:String,s:CancellationSignal,review:Boolean):JSONObject{
        val raw=if(review)p.utf8(request).also{require(it.size in 1..8*1024*1024)}
            else NexusJournalWire.stageWire(request)
        s.throwIfCanceled()
        System.loadLibrary("asterion_store")
        System.loadLibrary("nexus_first_files")
        val ticket=begin0()
        check(ticket>0){"Interruptible staging is unavailable in this runtime"}
        try {
            s.setOnCancelListener { close0(ticket) }
            s.throwIfCanceled()
            val receipt=if(review)review0(raw,ticket)else stage0(raw,ticket)
            s.throwIfCanceled()
            return if(review)NexusIntegratedControl.localReview(receipt,s) else JSONObject(receipt.toString(Charsets.UTF_8))
        } catch(e:IOException) {
            s.throwIfCanceled()
            throw e
        } finally {
            s.setOnCancelListener(null)
            close0(ticket)
        }
    }
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-first-files").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun record(c:Context,key:String):AtomicFile{
        require(p.sha.matches(key))
        return AtomicFile(File(root(c),key+".json"))
    }
    private fun file(c:Context,key:String):File{
        require(p.sha.matches(key))
        return File(root(c),key+".asterion").also{require(it.canonicalFile==it)}
    }
    internal fun receipt(c:Context,key:String):JSONObject{
        val raw=record(c,key).openRead().use{input->
            require(input.channel.size() in 1..1024L*1024)
            input.readBytes().toString(Charsets.UTF_8)
        }
        return JSONObject(raw).also{row->
            require(row.getString("schema")=="nexus.first-file-receipt/1"&&row.getString("key")==key&&
                p.digest(row.getString("namespace"))==key&&row.getString("profile") in NexusFirstPlan.profiles&&
                p.sha.matches(row.getString("revision"))&&p.sha.matches(row.getString("sha256"))&&
                p.sha.matches(row.getString("manifestChunk"))&&row.getLong("bytes")>0&&row.get("published")==false&&
                row.get("qualityAccepted")==false)
        }
    }
    fun entries(c:Context):List<JSONObject> = root(c).listFiles().orEmpty().asSequence()
        .filter{it.name.endsWith(".asterion")&&p.sha.matches(it.nameWithoutExtension)}
        .sortedByDescending{it.lastModified()}.map{f->
            val key=f.nameWithoutExtension
            try{receipt(c,key).also{require(it.getLong("bytes")==f.length()&&f.canonicalFile==f)}}
            catch(_:Exception){JSONObject().put("key",key).put("incomplete",true)}
        }.toList()

    /** Locator only. The independent receiver must rehash under its own
     * resource cap and authorize the exact bytes against its own manifest. */
    fun baseline(c:Context,profile:String,namespace:String,revision:String,sha256:String,maximumBytes:Long):File?{
        val key=p.digest(namespace)
        val f=file(c,key)
        if(!f.exists())return null
        val r=receipt(c,key)
        require(f.isFile&&f.length() in 1..maximumBytes&&f.length()==r.getLong("bytes")&&r.getString("profile")==profile&&
            r.getString("namespace")==namespace&&r.getString("revision")==revision&&r.getString("sha256")==sha256){
            "This local first edition does not match the independent baseline selection"
        }
        return f
    }
    fun binding(row:JSONObject)=NexusPrivateReviewSource.Binding("first",row.getString("key"),row.getString("namespace"),
        row.getString("profile"),row.getString("revision"),row.getString("sha256"),row.getLong("bytes"))
    fun readPlan(c:Context,grant:Uri,plan:Uri,s:CancellationSignal):NexusFirstPlan.Plan{
        distinct(c,listOf(grant,plan))
        return NexusFirstPlan.parse(NexusNativeMigration.readText(c,grant,s,128*1024),
            NexusNativeMigration.readText(c,plan,s,NexusJournalWire.selectedPlanLimit()))
    }
    private fun distinct(c:Context,inputs:List<Uri>){
        val ids=inputs.map{NexusNativeOutputGrant.identity(c,it)}
        require(ids.indices.none{i->(0 until i).any{j->NexusNativeOutputGrant.overlaps(ids[i],ids[j])}}){
            "Choose different documents for authority, lowering, source bytes and signing capability"
        }
    }
    private fun binding(plan:NexusFirstPlan.Plan)=JSONObject().put("planSha256",plan.planSha)
        .put("operatorSpkiPin",plan.operator).put("epoch",plan.epoch).put("publicTrustSha256",p.digest(plan.admission.trust))
        .put("sourceBytes",plan.sourceBytes).put("profileObject",plan.objectId)
        .put("previous",plan.previous?:JSONObject.NULL)
        .put("seedObservationSha256",plan.payload.opt("seedObservationSha256")?:JSONObject.NULL)
        .put("checkerPin",plan.checker?.let{p.digest(it)}?:JSONObject.NULL)
        .apply{plan.genesisSha256?.let{put("genesisSha256",it)}}
    /**
     * Native Genesis has a verified contiguous, immutable journal pack. Use
     * the admitted Files single-source reader instead of reopening the same
     * pack for every chunk. Manual SAF source descriptors stay unchanged.
     */
    internal fun sourceTransport(rows:JSONArray,source:File,extent:Long,genesis:Boolean):JSONObject{
        if(genesis){
            require(source.isAbsolute&&extent in 1..NexusCreatorSpans.STORAGE_LIMIT)
            return JSONObject().put("chunks",rows).put("sourcePack",JSONObject().put("path",source.path).put("bytes",extent))
        }
        val chunks=JSONArray()
        for(i in 0 until rows.length())chunks.put(p.copy(rows.getJSONObject(i)).put("path",source.path))
        return JSONObject().put("chunks",chunks)
    }

    internal fun envelope(plan:NexusFirstPlan.Plan,source:File,key:File,stage:File,target:File):String{
        val q=plan.payload
        val transport=sourceTransport(q.getJSONArray("chunks"),source,plan.sourceBytes,plan.genesisSha256!=null)
        val request=p.copy(plan.admission.trust)
            .put("construct",true).put("edit",true).put("namespace",plan.namespace).put("profile",plan.profile)
            .put("authorityEpoch",plan.epoch).put("maximumCandidateBytes",plan.maximum)
            .put("budget",NexusNativeTaskOptions.sessionBudget(plan.admission))
            .put("path",target.path).put("stagingPath",stage.path).put("signingKeyFile",key.path)
        for(name in transport.keys())request.put(name,transport.get(name))
        // Preserve signed numeric literals, including floats and full-width
        // integer program constants; org.json may coerce them on round-trip.
        val fields=Json.parseToJsonElement(request.toString()).jsonObject.toMutableMap()
        for(name in listOf("records","exports","ownedRoots","evidenceRoots","dependencies"))fields[name]=plan.original.getValue(name)
        fields["discovery"]=JsonObject(plan.original.getValue("discovery").jsonObject+
            ("nexusFirstFile" to Json.parseToJsonElement(binding(plan).toString())))
        return JsonObject(fields).toString()
    }
    private fun commit(c:Context,plan:NexusFirstPlan.Plan,stage:File,target:File,selected:File,signer:Uri,s:CancellationSignal,
                       consumePair:(()->Unit)?=null):JSONObject{
        require(plan.maximum<=stage.parentFile!!.usableSpace/2){"Insufficient separately granted private storage"}
        NexusNativeHost.initialize(c)
        try{
            System.loadLibrary("asterion_store")
            System.loadLibrary("nexus_first_files")
            require(selected.length()==plan.sourceBytes){"Select the complete original signed chunk pack"}
            return NexusNativeMigration.pinned(c,signer,s,32){key->
                require(key.length()==32L){"Exact Ed25519 package signing capability required"}
                val wire=NexusJournalWire.stageWire(envelope(plan,selected,key,stage,target))
                s.throwIfCanceled()
                // Only file descriptors cross this boundary, never key
                // material. Cancellation after native entry is observed
                // at the next safe boundary; a committed file survives.
                // Only a new paired edition consumes its distinct one-use
                // authorization, after key descriptor and JNI admission.
                consumePair?.invoke()
                JSONObject(construct0(wire).toString(Charsets.UTF_8))
            }
        }catch(e:LinkageError){throw IOException("This build lacks the admitted first-file runtime",e)}
    }
    private fun inspect(c:Context,plan:NexusFirstPlan.Plan,stage:File,native:JSONObject?,s:CancellationSignal):JSONObject{
        require(stage.isFile&&stage.canonicalFile==stage&&stage.length() in 144..plan.maximum)
        val size=stage.length()
        val trust=plan.admission.trust
        val options=p.copy(trust).put("budget",NexusNativeTaskOptions.sessionBudget(plan.admission))
            .put("edit",false).put("compute",false)
        val library=NexusNativeHost.workspaceLibrary(c)
        // A crash can leave the create-only commit without a saved native
        // receipt. Recover the observed hash and signed head, never a guessed
        // budget, and run the same independent preserved-file checks.
        val sha=native?.getString("candidateSha256")?:run{
            val digest=MessageDigest.getInstance("SHA-256")
            stage.inputStream().use{input->
                val buffer=ByteArray(128*1024);var left=size
                while(left>0){
                    s.throwIfCanceled()
                    val count=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                    require(count>0);digest.update(buffer,0,count);left-=count
                }
                require(input.read()==-1)
            }
            p.hex(digest.digest())
        }
        val revision=native?.getString("revision")?:NativePackage.openEmbedded(stage,options.toString(),library).use{
            JSONObject(it.request("{\"method\":\"capabilities\"}")).getString("revision")
        }
        require(p.sha.matches(sha)&&p.sha.matches(revision))
        options.put("revision",revision).put("preservedBaselineSha256",sha)
        s.throwIfCanceled()
        val row=NativePackage.openEmbedded(stage,options.toString(),library).use{runtime->
            val result=NexusFirstRevision.verify(stage,runtime,plan.profile,plan.namespace,revision,sha,plan.maximum)
            val inspection=JSONObject(runtime.request("{\"method\":\"inspect\"}"))
            require(inspection.getString("revision")==revision&&p.same(inspection.getJSONObject("discovery")
                .getJSONObject("nexusFirstFile"),binding(plan))){"The retained first edition belongs to another exact lowering or owner"}
            s.throwIfCanceled()
            if(plan.profile=="E05"&&plan.genesisSha256!=null){
                NexusGenesisSoundEvidence.reopen(plan.payload,revision,result.getString("manifestChunk")){request->
                    s.throwIfCanceled()
                    runtime.request(request)
                }
                s.throwIfCanceled()
            }
            if(plan.profile=="E07"&&plan.genesisSha256!=null){
                NexusGenesisWritingEvidence.reopen(plan.payload,revision,result.getString("manifestChunk")){request->
                    s.throwIfCanceled()
                    runtime.request(request)
                }
                s.throwIfCanceled()
            }
            require(JSONObject(runtime.request("{\"method\":\"derivativeValidate\"}")).getString("state")=="structurally-admissible")
            result
        }
        val manifest=row.getString("manifestChunk")
        require(stage.length()==size)
        if(native!=null)require(native.getString("candidateFile")==stage.path&&native.getString("state")=="private_unpublished_candidate"&&
            native.get("published")==false&&native.get("nativeProfileValid")==true&&native.get("closureVerified")==true&&
            native.get("empiricalReleaseVerified")==false&&native.getString("profile")==plan.profile&&
            native.getString("namespace")==plan.namespace&&native.getString("object")==plan.objectId&&
            native.getString("manifestChunk")==manifest&&native.getString("revision")==revision&&
            native.getString("candidateSha256")==sha&&native.getLong("candidateBytes")==size)
        return JSONObject().put("schema","nexus.first-file-receipt/1").put("key",p.digest(plan.namespace))
            .put("profile",plan.profile).put("namespace",plan.namespace).put("revision",revision).put("manifestChunk",manifest)
            .put("sha256",sha).put("bytes",size).put("closureDigest",row.getString("closureDigest"))
            .put("binding",binding(plan)).put("operations",plan.operations)
            .put("seedObservation",plan.proof?:JSONObject.NULL).put("preCreator",plan.checker?:JSONObject.NULL)
            .put("trust",trust).put("opening",p.copy(trust).put("resources",p.copy(plan.admission.resources))
                .put("maximumStoreBytes",plan.admission.maximumStoreBytes))
            .put("nativeReceiptObserved",native!=null).put("budget",native?.optJSONObject("budget")?:JSONObject.NULL)
            .put("published",false).put("qualityAccepted",false)
    }
    fun recovering(c:Context,plan:NexusFirstPlan.Plan):Boolean{
        val id=p.digest(plan.namespace)
        require(!record(c,id).baseFile.exists()){"This first edition is already preserved. Open its receipt instead."}
        return file(c,id).isFile
    }
    fun create(c:Context,plan:NexusFirstPlan.Plan,grant:Uri,lowering:Uri,source:Uri?,signer:Uri?,s:CancellationSignal):JSONObject{
        distinct(c,listOfNotNull(grant,lowering,source,signer))
        require(plan.authoritySha==p.digest(NexusNativeMigration.readText(c,grant,s,128*1024))&&
            plan.planSha==p.digest(NexusNativeMigration.readText(c,lowering,s,NexusJournalWire.selectedPlanLimit()))){
            "The reviewed authority or lowering changed. Select and review both again."
        }
        require(plan.genesisSha256==null)
        return issue(c,plan,s,null){stage,target->
            NexusNativeMigration.pinned(c,checkNotNull(source),s,plan.sourceBytes){selected->
                commit(c,plan,stage,target,selected,checkNotNull(signer),s)
            }
        }.also{if(plan.profile in setOf("E08","K07"))NexusCoreRecognitionReadiness.request(c,changed=true)}
    }

    /** Caller holds the exact full-job lease, has already verified the signed
     * request, plan, native registry, ordered chain and chunk digests. */
    internal fun genesisStage(c:Context,plan:NexusFirstPlan.Plan):String{
        require(p.sha.matches(checkNotNull(plan.genesisSha256)))
        val id=p.digest(plan.namespace)
        val stage=file(c,id)
        val record=record(c,id).baseFile
        if(record.exists()||File(record.path+".bak").exists()){
            require(stage.isFile&&p.same(receipt(c,id).getJSONObject("binding"),binding(plan))){
                "This namespace belongs to a different first edition"
            }
            return "reopen"
        }
        return if(stage.exists())"recover" else "new"
    }

    internal fun genesis(c:Context,plan:NexusFirstPlan.Plan,pack:File,signer:Uri?,action:String,s:CancellationSignal,
                         livePair:(()->Unit)?=null,consumePair:(()->Unit)?=null):JSONObject{
        require((livePair!=null)==(plan.profile=="E05")&&(consumePair!=null)==(plan.profile=="E05"&&action=="new"))
        if(plan.profile=="E05")require(action!="resume"&&plan.genesisSha256!=null)
        require(action in setOf("new","resume","recover","reopen")&&
            ((signer!=null)==(action=="new"||action=="resume")))
        return issue(c,plan,s,if(action=="resume")"new" else action,livePair){stage,target->
            require(pack.canonicalFile==pack&&pack.isFile)
            commit(c,plan,stage,target,pack,checkNotNull(signer),s,consumePair)
        }.also{if(plan.profile in setOf("E08","K07"))NexusCoreRecognitionReadiness.request(c,changed=true)}
    }

    private fun issue(c:Context,plan:NexusFirstPlan.Plan,s:CancellationSignal,action:String?,livePair:(()->Unit)?=null,
                      construct:(File,File)->JSONObject):JSONObject{
        val id=p.digest(plan.namespace)
        val stage=file(c,id)
        val target=File(root(c),id+".unpublished")
        return RandomAccessFile(File(root(c),id+".lock"),"rw").use{handle->
            val lock=handle.channel.tryLock()?:throw IOException("This first edition is already in progress")
            lock.use{
                require(!target.exists())
                val ledger=record(c,id)
                if(action==null)require(!ledger.baseFile.exists()&&!File(ledger.baseFile.path+".bak").exists()){
                    "A first edition already exists for this namespace. Open its receipt instead."
                }else require(action==genesisStage(c,plan)){"First edition changed. Review the current receipt."}
                NexusFirstOrder.verify(c,plan,s)
                s.throwIfCanceled()
                livePair?.invoke()
                if(action=="reopen"){
                    val saved=receipt(c,id)
                    val actual=inspect(c,plan,stage,null,s)
                    for(field in listOf("key","namespace","profile","revision","manifestChunk","closureDigest",
                        "sha256","bytes","operations","binding","trust","seedObservation","preCreator"))
                        require(p.canonical(saved.get(field))==p.canonical(actual.get(field))){"First edition readback differs: "+field}
                    livePair?.invoke()
                    return saved
                }
                val native=if(stage.exists())null else construct(stage,target)
                if(native!=null)require(native.getString("targetPath")==target.path)
                check(stage.setReadOnly())
                val result=inspect(c,plan,stage,native,s)
                livePair?.invoke()
                val stream=ledger.startWrite()
                try{stream.write(p.utf8(result.toString()));ledger.finishWrite(stream)}
                catch(t:Throwable){ledger.failWrite(stream);throw t}
                receipt(c,id).also{require(p.same(it,result))}
            }
        }
    }
}

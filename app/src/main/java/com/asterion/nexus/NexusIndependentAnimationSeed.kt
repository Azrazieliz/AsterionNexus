package com.asterion.nexus

import android.app.ActivityManager
import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/** A genuine independently signed E04 source-only graph and original video
 * preparation closure. Never exposed as an already acquired producer. */
internal object NexusIndependentAnimationSeed {
    private val p=NexusCorpusProtocol
    private const val MIB=1024L*1024L
    data class Edition(val namespace:String,val revision:String,val sha:String,val file:File,
                       val admission:NexusNativeTaskOptions.Admission,val profile:JSONObject,val enrollmentSuccessor:JSONObject?=null)
    private fun record(c:Context):AtomicFile{
        val folder=File(c.noBackupFilesDir.canonicalFile,"nexus-independent-animation-training")
        check(folder.canonicalFile==folder&&(folder.isDirectory||folder.mkdirs()||folder.isDirectory))
        return AtomicFile(File(folder,"source.json"))
    }
    private fun read(f:AtomicFile):JSONObject?=try{f.openRead().use{
        require(it.channel.size() in 1..65536);JSONObject(it.readBytes().toString(Charsets.UTF_8))
    }}catch(e:FileNotFoundException){if(f.baseFile.exists())throw e else null}
    private fun active(c:Context)=NexusNativeAcquisitionJobs.records(c).any{
        it.optString("targetDerivative")=="E04"&&it.optString("state") in setOf("queued","running","waiting","paused","blocked")
    }
    /** Only the exact eligible V1 direct source can acquire authored GLB
     * motion through a signed successor; historical legacy remains unchanged. */
    @Synchronized fun supportsSpatialOriginals(c:Context):Boolean{
        val row=read(record(c));val tier=row?.optString("spatialSourceTier","legacy")
        return if(tier==null)!NexusIntegratedExecutables.hasRetainedState(c,"E04")&&NexusIntegratedExecutables.acquisition(c,"E04")==null
            else tier.endsWith("-spatial-rotation-v2")||tier.endsWith("-spatial-travel-v3")||tier.endsWith("-appearance-memory-v1")&&!active(c)
    }
    @Synchronized fun currentSourceRevision(c:Context):String?=read(record(c))?.optString("revision")?.takeIf{p.sha.matches(it)}
    @Synchronized fun spatialCoursePending(c:Context,priorRevision:String?):Boolean{
        val row=read(record(c))?:return false
        val tier=row.optString("spatialSourceTier")
        return (tier.endsWith("-appearance-memory-v1")||tier.endsWith("-spatial-rotation-v2")&&canAdvanceRotation(c,row))&&!active(c)||
            priorRevision!=null&&row.optJSONObject("enrollmentSuccessor")?.optString("parentRevision")==priorRevision
    }
    private fun canAdvanceRotation(c:Context,row:JSONObject):Boolean{
        if(row.optJSONObject("enrollmentSuccessor")==null)return true
        // Never strand an older learned V1 journal by replacing its only
        // direct signed V2 successor before V2 actually inherits its bank.
        return NexusNativeAcquisitionJobs.records(c).any{it.optString("targetDerivative")=="E04"&&it.optString("state")=="boundary"&&
            it.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optJSONObject("binding")?.optString("sourceRevision")==row.optString("revision")}
    }
    private fun write(f:AtomicFile,value:JSONObject){
        val out=f.startWrite();try{out.write(p.utf8(value.toString()));f.finishWrite(out)}
        catch(e:Throwable){f.failWrite(out);throw e}
    }
    private fun admission(c:Context,namespace:String,key:String):JSONObject{
        val state=ActivityManager.MemoryInfo()
        requireNotNull(c.getSystemService(ActivityManager::class.java)).getMemoryInfo(state)
        val memory=state.totalMem/4
        require(memory>=256*MIB){"The actual Animation source needs memory to initialize its full native topology"}
        val store=NexusPhoneBudget.spendable(c.filesDir)
        NexusCreatorSpans.range(store) // native topology and actual storage admit the complete seed
        val resources=NexusNativeTaskOptions.defaultResources().put("memory_bytes",memory).put("output_bytes",minOf(store,memory))
            .put("read_bytes",Math.multiplyExact(store,4)).put("work",Math.multiplyExact(store,256))
        return JSONObject().put("trustedKeys",JSONObject().put(namespace,JSONArray().put(key))).put("resources",resources)
            .put("maximumStoreBytes",store).put("maximumScratchStorageBytes",store).put("maximumScratchWriteBytes",store)
    }
    @Synchronized fun open(c:Context,signal:CancellationSignal):Edition{
        NexusNativeHost.initialize(c);signal.throwIfCanceled()
        val f=record(c)
        val row=read(f)?:run{
            val namespace=UUID.randomUUID().toString();val key=NexusExecutableKeys.publicKey(c)
            val access=admission(c,namespace,key)
            val resources=access.getJSONObject("resources")
            val previous=NexusIntegratedExecutables.hasRetainedState(c,"E04")||NexusIntegratedExecutables.acquisition(c,"E04")!=null
            // A learned predecessor is not permission to switch its base
            // shape. Recovery of an older missing source uses the legacy
            // shape; exact numerical parent compatibility is still checked
            // by the native acquisition transaction.
            val tier=if(previous)"legacy" else NexusSpatialSeedTier.choose("E04",minOf(NexusResidentBudget.unclaimed(c),resources.getLong("memory_bytes")),
                access.getLong("maximumStoreBytes")).key
            JSONObject().put("schema","nexus.independent-animation-training-source/1")
                .put("namespace",namespace).put("publicKey",key).put("authorityEpoch",System.currentTimeMillis())
                .put("spatialSourceTier",tier).put("admission",access).apply{if(!previous)put("progressiveCorpusEnrollment","asterion.progressive-corpus-enrollment/1")}.also{write(f,it)}
        }
        require(row.getString("schema")=="nexus.independent-animation-training-source/1"&&
            row.getString("publicKey")==NexusExecutableKeys.retainedPublicKey(c))
        val namespace=row.getString("namespace")
        val tier=row.optString("spatialSourceTier","legacy")
        val trust=NexusNativeTaskOptions.parse(row.getJSONObject("admission").toString())
        val dir=File(c.filesDir,"asterion-documents").canonicalFile.also{check(it.isDirectory||it.mkdirs()||it.isDirectory)}
        val stage=File(dir,"animation-seed-"+p.digest(namespace)+".stage").canonicalFile
        val target=File(dir,"animation-seed-"+p.digest(namespace)+".unused").canonicalFile
        val file=if(row.has("revision")){
            NexusNativeMigration.retainedBaseline(c,"E04",namespace,row.getString("revision"),trust,signal)
                ?:error("The exact previously initialized Animation training source is unavailable. Its retained state was preserved.")
        }else{
            if(!stage.isFile){
                val limit=minOf(trust.maximumStoreBytes,NexusPhoneBudget.spendable(dir)).also{NexusCreatorSpans.range(it)}
                val budget=NexusNativeTaskOptions.sessionBudget(trust)
                    .put("memory_bytes",minOf(NexusResidentBudget.unclaimed(c),trust.resources.getLong("memory_bytes")))
                    .put("output_bytes",limit)
                require(budget.getLong("memory_bytes")>=128*MIB)
                val request=p.copy(trust.trust).put("construct",true).put("edit",true)
                    .put("namespace",namespace).put("profile","E04").put("authorityEpoch",row.getLong("authorityEpoch"))
                    .put("maximumCandidateBytes",limit).put("budget",budget).put("path",target.path).put("stagingPath",stage.path)
                    .put("standaloneAnimationTrainingSeed",true).put("spatialSourceTier",tier)
                    .apply{if(row.has("progressiveCorpusEnrollment"))put("progressiveCorpusEnrollment",row.getString("progressiveCorpusEnrollment"))}
                NexusExecutableKeys.withSigner(c){signer->
                    val actual=NexusFirstFiles.constructIntegrated(request.put("signingKeyFile",signer.path).toString(),signal)
                    require(actual.getBoolean("nativeProfileValid")&&actual.getBoolean("closureVerified")&&!actual.getBoolean("published")&&
                        actual.getString("namespace")==namespace&&actual.getString("profile")=="E04")
                }
            }
            val inspected=inspect(c,stage,namespace,trust,tier,signal)
            require(inspected.third.has("baseArchitectureLimits")==row.has("progressiveCorpusEnrollment"))
            val committed=NexusNativeMigration.commitAnimationSeed(c,stage,namespace,inspected.first,trust,signal)
            row.put("revision",inspected.first).put("sha",inspected.second);write(f,row)
            committed
        }
        val checked=inspect(c,file,namespace,trust,tier,signal)
        require(checked.first==row.getString("revision")&&checked.second==row.getString("sha")&&
            checked.third.has("baseArchitectureLimits")==row.has("progressiveCorpusEnrollment"))
        // Only retire the separate stage after reopening the exact durable
        // working source and saving its signed identity.
        if(stage.isFile&&android.system.Os.stat(stage.path).st_ino==android.system.Os.stat(file.path).st_ino)
            stage.delete()
        val old=Edition(namespace,checked.first,checked.second,file,NexusNativeTaskOptions.refreshAutomaticStorage(c,trust),checked.third,row.optJSONObject("enrollmentSuccessor"))
        val successor=when{tier.endsWith("-appearance-memory-v1")->tier.replace("-appearance-memory-v1","-spatial-travel-v3");
            tier.endsWith("-spatial-rotation-v2")&&canAdvanceRotation(c,row)->tier.replace("-spatial-rotation-v2","-spatial-travel-v3");else->null}
        if(successor!=null&&!active(c))return advanceEnrollment(c,f,row,old,successor,signal)
        return old
    }
    private fun advanceEnrollment(c:Context,index:AtomicFile,row:JSONObject,old:Edition,tier:String,signal:CancellationSignal):Edition{
        val dir=checkNotNull(old.file.parentFile);val stem="animation-enrollment-"+p.digest(old.namespace+":"+old.revision)
        val stage=File(dir,stem+".stage").canonicalFile;val unused=File(dir,stem+".unused").canonicalFile
        require(stage.parentFile==dir&&unused.parentFile==dir)
        val pending=row.optJSONObject("pendingEnrollment")?:run{
            if(stage.exists())require(stage.isFile&&stage.delete())
            val limit=minOf(old.admission.maximumStoreBytes,NexusPhoneBudget.spendable(dir)).also{NexusCreatorSpans.range(it)}
            val budget=NexusNativeTaskOptions.sessionBudget(old.admission)
                .put("memory_bytes",minOf(NexusResidentBudget.unclaimed(c),old.admission.resources.getLong("memory_bytes"))).put("output_bytes",limit)
            val request=p.copy(old.admission.trust).put("construct",true).put("edit",true)
                .put("standaloneSpatialEnrollmentSuccessor",true).put("namespace",old.namespace).put("profile","E04")
                .put("baseFile",old.file.path).put("expectedRevision",old.revision).put("path",unused.path).put("stagingPath",stage.path)
                .put("maximumCandidateBytes",limit).put("budget",budget)
            val actual=NexusExecutableKeys.withSigner(c){signer->NexusFirstFiles.constructIntegrated(request.put("signingKeyFile",signer.path).toString(),signal)}
            require(actual.getBoolean("nativeProfileValid")&&actual.getBoolean("closureVerified")&&!actual.getBoolean("published")&&
                actual.getString("namespace")==old.namespace&&actual.getString("profile")=="E04"&&actual.getString("candidateFile")==stage.path&&actual.getLong("candidateBytes")==stage.length())
            val receipt=actual.getJSONObject("spatialEnrollmentSuccessor")
            JSONObject().put("schema","nexus.verified-spatial-source-enrollment/1").put("namespace",old.namespace)
                .put("parentRevision",old.revision).put("parentSha",old.sha).put("successorRevision",actual.getString("revision"))
                .put("successorSha",actual.getString("candidateSha256")).put("nativeReceipt",receipt).also{row.put("pendingEnrollment",it);write(index,row)}
        }
        val next=pending.getString("successorRevision");val sha=pending.getString("successorSha")
        require(matchesEnrollment(pending,old.namespace,old.revision,old.sha,next,sha))
        val actual=pending.getJSONObject("nativeReceipt").getJSONObject("enrollment")
        require(actual.getString("oldTier")==old.profile.getJSONObject("sourceTier").getString("id")&&actual.getString("newTier")==tier)
        val target=File(dir,NexusNativeMigration.exactWorkingName("E04",next)).canonicalFile
        require(target.parentFile==dir&&target!=old.file&&target!=stage)
        val candidate=if(target.isFile)target else stage
        val opened=inspect(c,candidate,old.namespace,old.admission,tier,signal)
        require(opened.first==next&&opened.second==sha)
        val previous=p.copy(old.profile);val successor=p.copy(opened.third)
        previous.remove("sourceTier");successor.remove("sourceTier")
        val profile=successor.getJSONObject("animationProfile");val priorProfile=previous.getJSONObject("animationProfile")
        val fromV1=!priorProfile.has("nativeSpatialMotion")
        val expectedFamily=priorProfile.getString("id")+(if(fromV1)"-spatial-rotation-v2"else "")+"-spatial-travel-v3"
        require(profile.getString("id")==expectedFamily&&profile.getString("nativeSpatialTranslation")=="actual-authored-local-metric-translation/3"&&
            profile.getString("nativeSpatialMotion")=="actual-authored-local-quaternion-motion/2")
        profile.put("id",priorProfile.getString("id"));profile.remove("nativeSpatialTranslation");if(fromV1)profile.remove("nativeSpatialMotion")
        val policy=successor.getJSONObject("animationSourcePolicy")
        require(policy.getString("nativeSpatialTranslation")=="actual-authored-local-metric-translation/3"&&
            policy.getString("nativeSpatialMotion")=="actual-authored-local-quaternion-motion/2")
        policy.remove("nativeSpatialTranslation");if(fromV1)policy.remove("nativeSpatialMotion")
        require(p.same(previous,successor))
        if(!target.exists())android.system.Os.link(stage.path,target.path)
        val reopened=inspect(c,target,old.namespace,old.admission,tier,signal)
        require(reopened.first==next&&reopened.second==sha)
        row.put("revision",next).put("sha",sha).put("spatialSourceTier",tier).put("enrollmentSuccessor",pending)
        row.remove("pendingEnrollment");write(index,row);if(stage.isFile)stage.delete()
        return Edition(old.namespace,next,sha,target,NexusNativeTaskOptions.refreshAutomaticStorage(c,old.admission),reopened.third,pending)
    }
    internal fun matchesEnrollment(bridge:JSONObject,namespace:String,priorRevision:String,priorSha:String,nextRevision:String,nextSha:String):Boolean{
        val r=bridge.optJSONObject("nativeReceipt")?:return false
        return bridge.optString("schema")=="nexus.verified-spatial-source-enrollment/1"&&bridge.optString("namespace")==namespace&&
            bridge.optString("parentRevision")==priorRevision&&bridge.optString("parentSha")==priorSha&&bridge.optString("successorRevision")==nextRevision&&
            bridge.optString("successorSha")==nextSha&&p.sha.matches(priorSha)&&p.sha.matches(nextSha)&&r.optString("schema")=="asterion.verified-spatial-source-enrollment/1"&&
            r.optString("profile")=="E04"&&r.optString("namespace")==namespace&&r.optString("parentRevision")==priorRevision&&r.optString("successorRevision")==nextRevision&&
            r.optBoolean("actualSourceTopologyUnchanged")&&!r.optBoolean("checkpointTransferred",true)
    }
    private fun inspect(c:Context,file:File,namespace:String,trust:NexusNativeTaskOptions.Admission,tier:String,signal:CancellationSignal):Triple<String,String,JSONObject>{
        NexusCorpusClient.embedded(c).use{client->
            NativePackage.openEmbedded(file,trust.trust.toString(),client).use{native->
                signal.setOnCancelListener(native::cancel)
                try{
                    val caps=JSONObject(native.request("{\"method\":\"capabilities\"}"))
                    require(caps.getString("profile")=="E04"&&caps.getString("namespace")==namespace&&caps.getString("authority")=="Authorized")
                    val revision=caps.getString("revision")
                    val closure=JSONObject(native.request("{\"method\":\"verifyClosure\",\"semanticTables\":true}"))
                    val manifest=closure.getJSONObject("report").getString("signedManifestChunk")
                    require(closure.getBoolean("complete")&&closure.getJSONObject("report").getLong("physicalBytes")==file.length())
                    fun query(op:String)=JSONObject().put("method","nativeQuery").put("namespace",namespace).put("revision",revision).put("operation",op)
                    val exports=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",manifest).toString())).getJSONObject("exports")
                    val root=exports.getJSONObject("asterion.profile").getString("object")
                    val values=JSONObject(native.request(query("get").put("kind","objects").put("id",root).put("limit",1).toString())).getJSONArray("records")
                    require(values.length()==1&&values.getJSONObject(0).getString("id")==root)
                    val data=values.getJSONObject(0).getJSONObject("payload").getJSONObject("data")
                    require(data.getString("ownedModelState")=="untrained-source"&&data.getJSONObject("standaloneAnimationSeed").getString("profile")=="E04")
                    val marker=data.getJSONObject("standaloneAnimationSeed")
                    NexusSpatialSeedTier.verify("E04",tier,marker)
                    val sources=data.getJSONObject("animationCorpusTrainingProfiles")
                    require(sources.length()==1)
                    val operation=sources.keys().next()
                    val profile=JSONObject(sources.getJSONObject(operation).toString())
                    require(profile.has("baseArchitectureLimits")==marker.has("progressiveEnrollment"))
                    if(marker.has("progressiveEnrollment"))require(marker.getString("progressiveEnrollment")=="asterion.progressive-corpus-enrollment/1")
                    marker.optJSONObject("sourceTier")?.let{profile.put("sourceTier",it)}
                    val acquisition=NexusStandaloneSeedProgram.resolve("E04",namespace,data,exports){kind,id->
                        val opened=JSONObject(native.request(query("get").put("kind",kind).put("id",id).put("limit",1).toString())).getJSONArray("records")
                        require(opened.length()==1);opened.getJSONObject(0)
                    }
                    val admitted=acquisition.getJSONObject("architectureProviders").getJSONArray("E04")
                    require((0 until admitted.length()).any{admitted.getString(it)==operation})
                    profile.put("architecture",operation).put("architectureLimits",acquisition.getJSONObject("architectureLimits"))
                        .put("optimizer",acquisition.getJSONObject("policy").getJSONObject("optimizer"))
                        .put("exportPolicy",exports.getJSONObject("asterion.profile").getJSONObject("policy"))
                    require(exports.has(operation)&&exports.has(profile.getString("preparation"))&&
                        exports.has("asterion.acquire.architecture")&&!profile.getBoolean("acquisitionPerformed"))
                    val hash=java.security.MessageDigest.getInstance("SHA-256")
                    file.inputStream().use{input->
                        val block=ByteArray(65536)
                        while(true){signal.throwIfCanceled();val bytes=input.read(block);if(bytes<0)break;hash.update(block,0,bytes)}
                    }
                    return Triple(revision,p.hex(hash.digest()),profile)
                }finally{signal.setOnCancelListener(null)}
            }
        }
    }
}

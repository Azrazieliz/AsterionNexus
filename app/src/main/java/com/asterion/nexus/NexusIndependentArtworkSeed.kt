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

/** An independently owned private source, never an installed generator.
 * Only the actual native optimizer can produce a learned image edition.
 * The owner's explicit Train click authorizes this one-time initialization. */
internal object NexusIndependentArtworkSeed {
    private val p=NexusCorpusProtocol
    private const val MIB=1024L*1024L
    data class Edition(val profile:String,val namespace:String,val revision:String,val sha:String,
                       val admission:NexusNativeTaskOptions.Admission,val publicKey:String,val file:File,
                       val source:NexusArtworkTrainingSetup.Source,val enrollmentSuccessor:JSONObject?=null)
    private fun record(c:Context,profile:String):AtomicFile {
        require(profile in setOf("E01","E02"))
        val folder=File(c.noBackupFilesDir.canonicalFile,"nexus-independent-image-training").also{check(it.isDirectory||it.mkdirs()||it.isDirectory)}
        return AtomicFile(File(folder,profile+".json"))
    }
    private fun read(f:AtomicFile):JSONObject?=try{f.openRead().use{
        require(it.channel.size() in 1..65536);JSONObject(it.readBytes().toString(Charsets.UTF_8))
    }}catch(e:FileNotFoundException){if(f.baseFile.exists())throw e else null}
    private fun write(f:AtomicFile,value:JSONObject){
        val out=f.startWrite();try{out.write(p.utf8(value.toString()));f.finishWrite(out)}
        catch(e:Throwable){f.failWrite(out);throw e}
    }
    private fun initialAdmission(c:Context,namespace:String,public:String):JSONObject{
        val memory=ActivityManager.MemoryInfo()
        requireNotNull(c.getSystemService(ActivityManager::class.java)).getMemoryInfo(memory)
        // The native runtime continually enforces live resident memory. This
        // standing grant is tied to actual device capacity, not a demo grid.
        val total=memory.totalMem/4
        require(total>=256*MIB)
        val store=NexusPhoneBudget.spendable(c.filesDir)
        NexusCreatorSpans.range(store) // native topology and actual storage admit the complete seed
        val resources=NexusNativeTaskOptions.defaultResources()
            .put("memory_bytes",total).put("output_bytes",minOf(store,total))
            .put("read_bytes",Math.multiplyExact(store,4))
            .put("work",Math.multiplyExact(store,256))
        return JSONObject().put("trustedKeys",JSONObject().put(namespace,JSONArray().put(public)))
            .put("resources",resources).put("maximumStoreBytes",store)
            .put("maximumScratchStorageBytes",store).put("maximumScratchWriteBytes",store)
    }
    @Synchronized fun open(c:Context,profile:String,signal:CancellationSignal,prior:NexusArtworkTrainingSetup.Prior?=null):Edition{
        require(profile in setOf("E01","E02"))
        val f=record(c,profile)
        NexusNativeHost.initialize(c);signal.throwIfCanceled()
        val row=read(f)?:run{
            val namespace=UUID.randomUUID().toString()
            val key=NexusExecutableKeys.publicKey(c)
            val initial=initialAdmission(c,namespace,key)
            val resources=initial.getJSONObject("resources")
            val tier=NexusImageSeedTiers.select(profile,resources.getLong("memory_bytes"),initial.getLong("maximumStoreBytes"),resources.getLong("work"))
            JSONObject().put("schema","nexus.independent-image-training-source/1").put("profile",profile)
                .put("namespace",namespace).put("publicKey",key).put("authorityEpoch",System.currentTimeMillis())
                .put("imageSeedTier",tier).put("admission",initial).also{write(f,it)}
        }
        require(row.getString("schema")=="nexus.independent-image-training-source/1"&&row.getString("profile")==profile&&
            row.getString("publicKey")==NexusExecutableKeys.retainedPublicKey(c))
        val namespace=row.getString("namespace");val key=row.getString("publicKey")
        // A retained revision or unfinished historical source must never
        // change its directly chosen base just because a newer tier exists.
        val tier=row.optString("imageSeedTier","historic");require(tier in setOf("historic","wide","deep","frontier","studio"))
        val admission=NexusNativeTaskOptions.parse(row.getJSONObject("admission").toString())
        val dir=File(c.filesDir,"asterion-documents").canonicalFile.also{check(it.isDirectory||it.mkdirs()||it.isDirectory)}
        val file=if(row.has("revision")){
            NexusNativeMigration.retainedBaseline(c,profile,namespace,row.getString("revision"),admission,signal)
                ?:error("The exact previously initialized training source is unavailable. Its learned checkpoints were preserved.")
        }else{
            // A crash after signing but before updating the index may leave a
            // complete seed stage. Reopen it instead of minting a new identity.
            val stage=File(dir,"image-seed-"+p.digest(namespace)+".stage").canonicalFile
            val target=File(dir,"image-seed-"+p.digest(namespace)+".unused").canonicalFile
            val available=NexusResidentBudget.unclaimed(c)
            val limit=minOf(admission.maximumStoreBytes,NexusPhoneBudget.spendable(dir)).also{NexusCreatorSpans.range(it)}
            val epoch=row.getLong("authorityEpoch")
            if(!stage.isFile){
                val budget=NexusNativeTaskOptions.sessionBudget(admission)
                    .put("memory_bytes",minOf(available,admission.resources.getLong("memory_bytes")))
                    .put("output_bytes",limit)
                require(budget.getLong("memory_bytes")>=64*MIB)
                val request=p.copy(admission.trust).put("construct",true).put("edit",true)
                    .put("namespace",namespace).put("profile",profile).put("authorityEpoch",epoch)
                    .put("maximumCandidateBytes",limit).put("budget",budget)
                    .put("path",target.path).put("stagingPath",stage.path).put("standaloneImageTrainingSeed",true)
                    .also{if(tier!="historic")it.put("imageSeedTier",tier)}
                NexusExecutableKeys.withSigner(c){signer->
                    val actual=NexusFirstFiles.constructIntegrated(request.put("signingKeyFile",signer.path).toString(),signal)
                    require(actual.getBoolean("nativeProfileValid")&&actual.getBoolean("closureVerified")&&!actual.getBoolean("published")&&
                        actual.getString("namespace")==namespace&&actual.getString("profile")==profile)
                }
            }
            val observed=inspect(c,stage,profile,namespace,admission,signal,tier)
            val revision=observed.first
            val committed=NexusNativeMigration.commitImageSeed(c,stage,profile,namespace,revision,admission,signal)
            row.put("revision",revision).put("sha",observed.second);write(f,row)
            committed
        }
        val checked=inspect(c,file,profile,namespace,admission,signal,tier)
        require(checked.first==row.getString("revision")&&checked.second==row.getString("sha"))
        val current=NexusNativeTaskOptions.refreshAutomaticStorage(c,admission)
        val previous=Edition(profile,namespace,checked.first,checked.second,current,key,file,checked.third,row.optJSONObject("enrollmentSuccessor"))
        if(prior==null)return previous
        require(prior.namespace==namespace)
        if(prior.revision==previous.revision){
            require(prior.creator==previous.sha)
            if(previous.enrollmentSuccessor==null&&(row.has("pendingEnrollment")||NexusImageEnrollmentSuccessor.useful(previous.source,current)))
                return advanceEnrollment(c,f,row,previous,signal,tier)
            return previous
        }
        // A crash after adopting the source but before scheduling the next
        // numerical job must resume the same lineage, not reset its weights.
        val bridge=checkNotNull(previous.enrollmentSuccessor){"Earlier learned source is not the verified direct enrollment parent"}
        require(NexusImageEnrollmentSuccessor.matches(bridge,profile,namespace,prior.revision,prior.creator,previous.revision,previous.sha))
        val old=NexusNativeMigration.retainedBaseline(c,profile,namespace,prior.revision,admission,signal)
            ?:error("The retained original image source is unavailable")
        val reopened=inspect(c,old,profile,namespace,admission,signal,tier)
        require(reopened.first==prior.revision&&reopened.second==prior.creator)
        require(NexusImageEnrollmentSuccessor.sameSource(reopened.third,previous.source)&&
            p.same(bridge.getJSONObject("nativeReceipt").getJSONObject("enrollment").getJSONObject("oldLimits"),reopened.third.enrollmentLimits))
        return previous
    }
    private fun advanceEnrollment(c:Context,index:AtomicFile,row:JSONObject,old:Edition,signal:CancellationSignal,tier:String):Edition{
        val dir=old.file.parentFile!!
        val stem="image-enrollment-"+p.digest(old.namespace+":"+old.revision)
        val stage=File(dir,stem+".stage").canonicalFile
        val unused=File(dir,stem+".unused").canonicalFile
        require(stage.parentFile==dir&&stage.name==stem+".stage"&&unused.parentFile==dir&&unused.name==stem+".unused")
        val pending=row.optJSONObject("pendingEnrollment")?:run{
            // No learned file is ever deleted here. An unrecorded staging
            // result cannot prove it reached native independent validation.
            if(stage.exists())require(stage.isFile&&stage.delete())
            val limit=minOf(old.admission.maximumStoreBytes,NexusPhoneBudget.spendable(dir)).also{NexusCreatorSpans.range(it)}
            val budget=NexusNativeTaskOptions.sessionBudget(old.admission)
                .put("memory_bytes",minOf(NexusResidentBudget.unclaimed(c),old.admission.resources.getLong("memory_bytes")))
                .put("output_bytes",limit)
            require(budget.getLong("memory_bytes")>=64*MIB)
            val request=p.copy(old.admission.trust).put("construct",true).put("edit",true)
                .put("standaloneImageEnrollmentSuccessor",true).put("namespace",old.namespace).put("profile",old.profile)
                .put("baseFile",old.file.path).put("expectedRevision",old.revision)
                .put("path",unused.path).put("stagingPath",stage.path).put("maximumCandidateBytes",limit).put("budget",budget)
            val actual=NexusExecutableKeys.withSigner(c){signer->
                NexusFirstFiles.constructIntegrated(request.put("signingKeyFile",signer.path).toString(),signal)
            }
            require(actual.getBoolean("nativeProfileValid")&&actual.getBoolean("closureVerified")&&!actual.getBoolean("published")&&
                actual.getString("namespace")==old.namespace&&actual.getString("profile")==old.profile&&
                actual.getString("candidateFile")==stage.path&&actual.getLong("candidateBytes")==stage.length())
            val binding=NexusImageEnrollmentSuccessor.binding(old.profile,old.namespace,old.revision,old.sha,
                actual.getString("revision"),actual.getString("candidateSha256"),actual.getJSONObject("imageEnrollmentSuccessor"),old.source.enrollmentLimits)
            row.put("pendingEnrollment",binding);write(index,row);binding
        }
        val revision=pending.getString("successorRevision");val sha=pending.getString("successorSha")
        require(NexusImageEnrollmentSuccessor.matches(pending,old.profile,old.namespace,old.revision,old.sha,revision,sha)&&
            p.same(pending.getJSONObject("nativeReceipt").getJSONObject("enrollment").getJSONObject("oldLimits"),old.source.enrollmentLimits))
        val target=File(dir,NexusNativeMigration.exactWorkingName(old.profile,revision)).canonicalFile
        require(target.parentFile==dir&&target!=old.file&&target!=stage)
        val candidate=if(target.isFile)target else stage
        val reopened=inspect(c,candidate,old.profile,old.namespace,old.admission,signal,tier)
        require(reopened.first==revision&&reopened.second==sha&&NexusImageEnrollmentSuccessor.sameSource(old.source,reopened.third))
        // Keep the staging hard link until the atomic source index commits.
        // The old exact signed .asterion file and all prior job bytes remain.
        if(!target.exists())android.system.Os.link(stage.path,target.path)
        require(target.isFile&&target.canonicalFile==target)
        val retained=inspect(c,target,old.profile,old.namespace,old.admission,signal,tier)
        require(retained.first==revision&&retained.second==sha)
        row.put("revision",revision).put("sha",sha).put("enrollmentSuccessor",pending);row.remove("pendingEnrollment");write(index,row)
        if(stage.isFile)stage.delete()
        return Edition(old.profile,old.namespace,revision,sha,NexusNativeTaskOptions.refreshAutomaticStorage(c,old.admission),old.publicKey,target,retained.third,pending)
    }
    private fun inspect(c:Context,file:File,profile:String,namespace:String,admission:NexusNativeTaskOptions.Admission,signal:CancellationSignal,tier:String):Triple<String,String,NexusArtworkTrainingSetup.Source>{
        NexusCorpusClient.embedded(c).use{client->
            NativePackage.openEmbedded(file,admission.trust.toString(),client).use{native->
                signal.setOnCancelListener(native::cancel)
                try{
                    val caps=JSONObject(native.request("{\"method\":\"capabilities\"}"))
                    require(caps.getString("profile")==profile&&caps.getString("namespace")==namespace&&caps.getString("authority")=="Authorized")
                    val revision=caps.getString("revision")
                    val closure=JSONObject(native.request("{\"method\":\"verifyClosure\",\"semanticTables\":true}"))
                    val manifest=closure.getJSONObject("report").getString("signedManifestChunk")
                    require(closure.getBoolean("complete")&&closure.getJSONObject("report").getLong("physicalBytes")==file.length())
                    fun query(op:String)=JSONObject().put("method","nativeQuery").put("namespace",namespace).put("revision",revision).put("operation",op)
                    val m=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",manifest).toString()))
                    val exports=m.getJSONObject("exports")
                    fun payload(id:String):JSONObject{
                        val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("limit",1).toString())).getJSONArray("records")
                        require(result.length()==1&&result.getJSONObject(0).getString("id")==id)
                        return result.getJSONObject(0).getJSONObject("payload")
                    }
                    val data=payload(exports.getJSONObject("asterion.profile").getString("object")).getJSONObject("data")
                    val marker=data.getJSONObject("standaloneImageSeed")
                    require(data.getString("ownedModelState")=="untrained-source"&&marker.getString("profile")==profile&&marker.optString("tier","historic")==tier)
                    if(tier!="historic")require(marker.getJSONObject("sourceCapacity").getString("tier")==tier&&
                        !marker.getJSONObject("sourceCapacity").getBoolean("numericalAllocation"))
                    val program=NexusStandaloneSeedProgram.resolve(profile,namespace,data,exports){kind,id->
                        val opened=JSONObject(native.request(query("get").put("kind",kind).put("id",id).put("limit",1).toString())).getJSONArray("records")
                        require(opened.length()==1);opened.getJSONObject(0)
                    }
                    val source=NexusArtworkTrainingSetup.source(data,exports,profile,program)
                    val hash=java.security.MessageDigest.getInstance("SHA-256")
                    file.inputStream().use{input->
                        val block=ByteArray(65536)
                        while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break;hash.update(block,0,n)}
                    }
                    val sha=p.hex(hash.digest())
                    return Triple(revision,sha,source)
                }finally{signal.setOnCancelListener(null)}
            }
        }
    }
}

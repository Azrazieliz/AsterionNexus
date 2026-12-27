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

/** A genuine independently signed E05 source-only graph and original audio
 * preparation closure. Never exposed as an already acquired producer. */
internal object NexusIndependentSoundSeed {
    private val p=NexusCorpusProtocol
    private const val MIB=1024L*1024L
    data class Edition(val namespace:String,val revision:String,val sha:String,val file:File,
                       val admission:NexusNativeTaskOptions.Admission,val profile:JSONObject)
    private fun record(c:Context):AtomicFile{
        val folder=File(c.noBackupFilesDir.canonicalFile,"nexus-independent-sound-training")
        check(folder.canonicalFile==folder&&(folder.isDirectory||folder.mkdirs()||folder.isDirectory))
        return AtomicFile(File(folder,"source.json"))
    }
    private fun read(f:AtomicFile):JSONObject?=try{f.openRead().use{
        require(it.channel.size() in 1..65536);JSONObject(it.readBytes().toString(Charsets.UTF_8))
    }}catch(e:FileNotFoundException){if(f.baseFile.exists())throw e else null}
    private fun write(f:AtomicFile,value:JSONObject){
        val out=f.startWrite();try{out.write(p.utf8(value.toString()));f.finishWrite(out)}
        catch(e:Throwable){f.failWrite(out);throw e}
    }
    private fun admission(c:Context,namespace:String,key:String):JSONObject{
        val state=ActivityManager.MemoryInfo()
        requireNotNull(c.getSystemService(ActivityManager::class.java)).getMemoryInfo(state)
        val memory=state.totalMem/4
        require(memory>=256*MIB){"The actual Sound source needs memory to initialize its full native topology"}
        val store=NexusPhoneBudget.spendable(c.filesDir)
        NexusCreatorSpans.range(store) // native topology and actual storage admit the complete seed
        val resources=NexusNativeTaskOptions.defaultResources().put("memory_bytes",memory).put("output_bytes",minOf(store,memory))
            .put("read_bytes",Math.multiplyExact(store,4)).put("work",Math.multiplyExact(store,256))
        return JSONObject().put("trustedKeys",JSONObject().put(namespace,JSONArray().put(key))).put("resources",resources)
            .put("maximumStoreBytes",store).put("maximumScratchStorageBytes",store).put("maximumScratchWriteBytes",store)
    }
    /** Pick a direct candidate only for a newly initialized source. Existing
     * source rows keep their exact graph and learning origin. Checkpoint and
     * possible rollback copies are separate from active memory; native
     * runtime grants still decide actual feasible computation. */
    internal fun directTier(storage:Long,memory:Long):String?=when{
        storage>=40L*9_087_993_602L&&memory>=2048L*MIB -> "nexus.sound.orchestral.v10"
        storage>=40L*2_187_258_626L&&memory>=768L*MIB -> "nexus.sound.symphonic.v10"
        storage>=40L*767_780_610L&&memory>=512L*MIB -> "nexus.sound.concert.v10"
        else -> "nexus.sound.studio.v10"
    }
    /** Advisory scheduling hint only. Signed native source admission
     * still reopens and verifies this exact source on every actual course. */
    internal fun declaredTier(c:Context):String?=read(record(c))?.optString("capacityEdition")?.takeIf{it.isNotEmpty()}
    @Synchronized fun open(c:Context,signal:CancellationSignal):Edition{
        NexusNativeHost.initialize(c);signal.throwIfCanceled()
        val f=record(c)
        val row=read(f)?:run{
            val namespace=UUID.randomUUID().toString();val key=NexusExecutableKeys.publicKey(c)
            val grant=admission(c,namespace,key)
            val previous=NexusIntegratedExecutables.hasRetainedState(c,"E05")||NexusIntegratedExecutables.acquisition(c,"E05")!=null
            JSONObject().put("schema","nexus.independent-sound-training-source/1")
                .put("namespace",namespace).put("publicKey",key).put("authorityEpoch",System.currentTimeMillis())
                .put("admission",grant).apply{
                    if(!previous){
                        put("progressiveCorpusEnrollment","asterion.progressive-corpus-enrollment/1")
                        directTier(grant.getLong("maximumStoreBytes"),minOf(NexusResidentBudget.unclaimed(c),grant.getJSONObject("resources").getLong("memory_bytes")))?.let{put("capacityEdition",it)}
                    }
                }.also{write(f,it)}
        }
        require(row.getString("schema")=="nexus.independent-sound-training-source/1"&&
            row.getString("publicKey")==NexusExecutableKeys.retainedPublicKey(c))
        val namespace=row.getString("namespace")
        val trust=NexusNativeTaskOptions.parse(row.getJSONObject("admission").toString())
        val dir=File(c.filesDir,"asterion-documents").canonicalFile.also{check(it.isDirectory||it.mkdirs()||it.isDirectory)}
        val stage=File(dir,"sound-seed-"+p.digest(namespace)+".stage").canonicalFile
        val target=File(dir,"sound-seed-"+p.digest(namespace)+".unused").canonicalFile
        val file=if(row.has("revision")){
            NexusNativeMigration.retainedBaseline(c,"E05",namespace,row.getString("revision"),trust,signal)
                ?:error("The exact previously initialized Sound training source is unavailable. Its retained state was preserved.")
        }else{
            if(!stage.isFile){
                val limit=minOf(trust.maximumStoreBytes,NexusPhoneBudget.spendable(dir)).also{NexusCreatorSpans.range(it)}
                val budget=NexusNativeTaskOptions.sessionBudget(trust)
                    .put("memory_bytes",minOf(NexusResidentBudget.unclaimed(c),trust.resources.getLong("memory_bytes")))
                    .put("output_bytes",limit)
                require(budget.getLong("memory_bytes")>=128*MIB)
                val request=p.copy(trust.trust).put("construct",true).put("edit",true)
                    .put("namespace",namespace).put("profile","E05").put("authorityEpoch",row.getLong("authorityEpoch"))
                    .put("maximumCandidateBytes",limit).put("budget",budget).put("path",target.path).put("stagingPath",stage.path)
                    .put("standaloneSoundTrainingSeed",true).apply{if(row.has("capacityEdition"))put("soundCapacityEdition",row.getString("capacityEdition"))
                        if(row.has("progressiveCorpusEnrollment"))put("progressiveCorpusEnrollment",row.getString("progressiveCorpusEnrollment"))}
                NexusExecutableKeys.withSigner(c){signer->
                    val actual=NexusFirstFiles.constructIntegrated(request.put("signingKeyFile",signer.path).toString(),signal)
                    require(actual.getBoolean("nativeProfileValid")&&actual.getBoolean("closureVerified")&&!actual.getBoolean("published")&&
                        actual.getString("namespace")==namespace&&actual.getString("profile")=="E05")
                }
            }
            val inspected=inspect(c,stage,namespace,trust,signal,row.optString("capacityEdition").takeIf{it.isNotEmpty()})
            require(inspected.third.has("baseArchitectureLimits")==row.has("progressiveCorpusEnrollment"))
            val committed=NexusNativeMigration.commitSoundSeed(c,stage,namespace,inspected.first,trust,signal)
            row.put("revision",inspected.first).put("sha",inspected.second);write(f,row)
            committed
        }
        val checked=inspect(c,file,namespace,trust,signal,row.optString("capacityEdition").takeIf{it.isNotEmpty()})
        require(checked.first==row.getString("revision")&&checked.second==row.getString("sha")&&
            checked.third.has("baseArchitectureLimits")==row.has("progressiveCorpusEnrollment"))
        // Only retire the separate stage after reopening the exact durable
        // working source and saving its signed identity.
        if(stage.isFile&&android.system.Os.stat(stage.path).st_ino==android.system.Os.stat(file.path).st_ino)
            stage.delete()
        return Edition(namespace,checked.first,checked.second,file,NexusNativeTaskOptions.refreshAutomaticStorage(c,trust),checked.third)
    }
    private fun inspect(c:Context,file:File,namespace:String,trust:NexusNativeTaskOptions.Admission,signal:CancellationSignal,tier:String?):Triple<String,String,JSONObject>{
        NexusCorpusClient.embedded(c).use{client->
            NativePackage.openEmbedded(file,trust.trust.toString(),client).use{native->
                signal.setOnCancelListener(native::cancel)
                try{
                    val caps=JSONObject(native.request("{\"method\":\"capabilities\"}"))
                    require(caps.getString("profile")=="E05"&&caps.getString("namespace")==namespace&&caps.getString("authority")=="Authorized")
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
                    val marker=data.getJSONObject("standaloneSoundSeed")
                    require(data.getString("ownedModelState")=="untrained-source"&&marker.getString("profile")=="E05")
                    require(marker.optString("capacityEdition").takeIf{it.isNotEmpty()}==tier){"The actual signed Sound capacity edition differs from its retained initialization."}
                    val sources=data.getJSONObject("soundCorpusTrainingProfiles")
                    require(sources.length()==1)
                    val operation=sources.keys().next()
                    val profile=JSONObject(sources.getJSONObject(operation).toString())
                    require(profile.has("baseArchitectureLimits")==marker.has("progressiveEnrollment"))
                    if(marker.has("progressiveEnrollment"))require(marker.getString("progressiveEnrollment")=="asterion.progressive-corpus-enrollment/1")
                    val acquisition=NexusStandaloneSeedProgram.resolve("E05",namespace,data,exports){kind,id->
                        val opened=JSONObject(native.request(query("get").put("kind",kind).put("id",id).put("limit",1).toString())).getJSONArray("records")
                        require(opened.length()==1);opened.getJSONObject(0)
                    }
                    val admitted=acquisition.getJSONObject("architectureProviders").getJSONArray("E05")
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

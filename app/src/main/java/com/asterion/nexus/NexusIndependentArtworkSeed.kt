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
                       val source:NexusArtworkTrainingSetup.Source)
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
    @Synchronized fun open(c:Context,profile:String,signal:CancellationSignal):Edition{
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
        val tier=row.optString("imageSeedTier","historic");require(tier in setOf("historic","wide","deep"))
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
        return Edition(profile,namespace,checked.first,checked.second,NexusNativeTaskOptions.refreshAutomaticStorage(c,admission),key,file,checked.third)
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

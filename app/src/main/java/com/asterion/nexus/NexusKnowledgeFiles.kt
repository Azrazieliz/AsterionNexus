package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import android.util.AtomicFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** Materialization of E09's actual computational output through the existing
 * neutral writer. No profile, mechanism, evidence or missing byte is invented.
 * Incomplete learned constructions stay incomplete; native structural validity
 * and empirical quality acceptance remain separate facts. */
internal object NexusKnowledgeFiles {
    private val p=NexusCorpusProtocol
    private const val MAX=256L shl 20
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-knowledge").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun folder(c:Context,namespace:String):File{
        require(p.uuid.matches(namespace))
        return File(root(c),p.digest(namespace)).also{require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    }
    private fun read(file:File)=AtomicFile(file).openRead().use{
        require(it.channel.size() in 1..1024L*1024)
        JSONObject(it.readBytes().toString(Charsets.UTF_8))
    }
    private fun save(file:File,row:JSONObject){
        val atomic=AtomicFile(file);val bytes=p.utf8(row.toString());require(bytes.size<=1024*1024)
        val out=atomic.startWrite()
        try{out.write(bytes);atomic.finishWrite(out)}catch(failure:Throwable){atomic.failWrite(out);throw failure}
        val fd=android.system.Os.open(checkNotNull(file.parentFile).path,android.system.OsConstants.O_RDONLY,0)
        try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
    }
    fun metadata(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject{
        require(pin.kind=="knowledge"&&pin.profile.matches(Regex("K0[1-7]"))&&pin.key==pin.sha)
        val row=read(File(folder(c,pin.namespace),pin.sha+".json"))
        require(row.getString("schema")=="nexus.operational-knowledge/1"&&binding(row)==pin)
        return row
    }
    fun binding(row:JSONObject)=NexusPrivateReviewSource.Binding("knowledge",row.getString("sha256"),
        row.getString("namespace"),row.getString("profile"),row.getString("revision"),row.getString("sha256"),row.getLong("bytes"))
    fun file(c:Context,pin:NexusPrivateReviewSource.Binding):File{
        metadata(c,pin)
        return File(folder(c,pin.namespace),pin.sha+".asterion").also{require(it.canonicalFile==it&&it.isFile&&it.length()==pin.bytes)}
    }
    fun admission(c:Context,pin:NexusPrivateReviewSource.Binding)=
        NexusNativeTaskOptions.parse(metadata(c,pin).getJSONObject("opening").toString())
    fun entries(c:Context):List<JSONObject> = root(c).listFiles().orEmpty().filter{it.isDirectory&&it.canonicalFile==it&&p.sha.matches(it.name)}.mapNotNull{dir->
        runCatching{read(File(dir,"head.json"))}.getOrNull()
    }
    /** Each retained file owns its immutable row. Only the selection pointer
     * is mutable. Unselected successors survive cancellation and restart. */
    fun history(c:Context):List<JSONObject> = root(c).listFiles().orEmpty().filter{
        it.isDirectory&&it.canonicalFile==it&&p.sha.matches(it.name)
    }.flatMap{dir->
        val active=runCatching{binding(read(File(dir,"head.json")))}.getOrNull()
        dir.listFiles().orEmpty().filter{it.extension=="json"&&p.sha.matches(it.nameWithoutExtension)&&it.canonicalFile==it}.mapNotNull{entry->
            runCatching{
                val pin=binding(read(entry))
                require(p.digest(pin.namespace)==dir.name&&pin.sha==entry.nameWithoutExtension)
                metadata(c,pin).put("selected",active==pin).put("activeSha",active?.sha?:"")
            }.getOrNull()
        }
    }.sortedWith(compareBy<JSONObject>{it.getString("namespace")}.thenByDescending{it.getBoolean("selected")}.thenByDescending{it.optLong("created")})

    fun select(c:Context,requested:JSONObject,expected:String,signal:CancellationSignal){
        val pin=binding(requested)
        val dir=folder(c,pin.namespace)
        RandomAccessFile(File(dir,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge is being revised")).use{
                val head=File(dir,"head.json")
                val active=if(head.exists()||File(head.path+".bak").exists())binding(read(head))else null
                require((active?.sha?:"")==expected){"The selected revision changed. Refresh before switching."}
                val row=metadata(c,pin)
                require(active==null||active.profile==pin.profile)
                if(row.optBoolean("visual"))NexusVisualKnowledge.resolve(c,listOf(row),signal)
                NexusVisualKnowledge.read(c,pin,signal){native->
                    val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
                    val report=closure.getJSONObject("report")
                    require(closure.getBoolean("complete")&&report.getString("signedManifestChunk")==row.getString("manifestChunk")&&
                        report.getString("namespace")==pin.namespace&&report.getString("revision")==pin.revision&&
                        report.getString("profile")==pin.profile&&report.getLong("ignoredTailBytes")==0L&&
                        report.getLong("physicalBytes")==pin.bytes&&report.getLong("committedBytes")==pin.bytes)
                    require(JSONObject(native.request("""{"method":"derivativeValidate"}""")).getString("state")=="structurally-admissible")
                    if(row.optBoolean("visual"))NexusVisualKnowledge.checkOperation(native,pin.profile)
                }
                signal.throwIfCanceled()
                save(head,row)
            }
        }
    }
    fun opening(c:Context,row:JSONObject):Intent{
        val pin=binding(row);metadata(c,pin)
        return Intent(c,NexusNativeAsterionActivity::class.java).setData(NexusPrivateReviewSource.uri(c,pin))
            .putExtra("title",NexusInitialBaselines.profiles.getValue(pin.profile)+" Knowledge")
    }
    fun export(c:Context,row:JSONObject,destination:android.net.Uri){
        val pin=binding(row);val source=file(c,pin)
        fun read(input:java.io.InputStream,out:java.io.OutputStream?=null){
            val hash=java.security.MessageDigest.getInstance("SHA-256");val block=ByteArray(65536);var bytes=0L
            input.use{stream->while(true){val n=stream.read(block);if(n<0)break
                bytes+=n;require(bytes<=pin.bytes);hash.update(block,0,n);out?.write(block,0,n)}}
            require(bytes==pin.bytes&&p.hex(hash.digest())==pin.sha){"Knowledge export differs from the retained native revision"}
        }
        // Verify before writing, then verify the destination's actual bytes.
        read(source.inputStream())
        checkNotNull(c.contentResolver.openOutputStream(destination,"wt")).use{out->read(source.inputStream(),out)}
        read(checkNotNull(c.contentResolver.openInputStream(destination)))
    }
    /** Producer results contain handles. Read the actual retained semantic
     * object through the pinned native session, never a UI projection. */
    fun retain(c:Context,producer:NexusPrivateReviewSource.Binding,native:NativePackage,raw:String){
        try{retainChecked(c,producer,native,raw)}
        catch(failure:Exception){throw java.io.IOException("Knowledge construction remains incomplete: "+failure.message,failure)}
    }
    private fun retainChecked(c:Context,producer:NexusPrivateReviewSource.Binding,native:NativePackage,raw:String){
        require(producer.profile=="E09"&&producer.kind=="integrated")
        require(p.utf8(raw).size<=8*1024*1024)
        val output=JSONObject(raw);val objects=output.optJSONArray("objects")?:return
        require(objects.length()<=256)
        for(i in 0 until objects.length()){
            val handle=objects.getJSONObject(i)
            val query=JSONObject().put("method","nativeQuery").put("operation","get").put("kind","objects")
                .put("id",handle.getString("object")).put("namespace",handle.getString("namespace"))
                .put("revision",handle.getString("revision")).put("limit",1)
            for(flag in listOf("hostView","outputView"))if(handle.has(flag))query.put(flag,handle.get(flag))
            val reply=native.request(query.toString())
            val literal=Json.parseToJsonElement(reply).jsonObject["records"] as? kotlinx.serialization.json.JsonArray?:continue
            val payload=literal.singleOrNull()?.jsonObject?.get("payload")?.jsonObject?:continue
            val value=payload["proposedKnowledge"] as? JsonObject?:continue
            val candidate=value["nativeCandidate"] as? JsonObject?:value
            // Partial symbolic plans are never converted to descriptive files.
            if(!candidate.containsKey("records")||!candidate.containsKey("exports"))continue
            materialize(c,producer,candidate,raw)
        }
    }
    fun resolve(c:Context,namespace:String,sha:String):JSONObject{
        require(p.sha.matches(sha))
        val row=read(File(folder(c,namespace),"$sha.json"))
        require(row.getString("namespace")==namespace&&row.getString("sha256")==sha)
        return metadata(c,binding(row))
    }
    fun materialize(c:Context,producer:NexusPrivateReviewSource.Binding,literal:JsonObject,receipt:String,
                    signal:CancellationSignal=CancellationSignal(),parents:JSONArray?=null):JSONObject{
        val candidate=JSONObject(literal.toString())
        val namespace=candidate.getString("namespace");val profile=candidate.getString("derivative")
        require(p.uuid.matches(namespace)&&namespace!=producer.namespace&&profile.matches(Regex("K0[1-6]")))
        val records=candidate.getJSONObject("records")
        require(records.keys().asSequence().toSet()==setOf("objects","assertions","relations","mechanisms"))
        val extension=parents!=null&&profile=="K01"
        val actual=if(extension){
            require(candidate.getJSONObject("exports").keys().asSequence().toSet()==setOf("character.appearance","character.compare","character.observations"))
            JSONObject()
        }else{
            val profileId=candidate.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            records.getJSONObject("objects").getJSONObject(profileId).also{
                require(it.getString("type")=="asterion:profile"&&it.getJSONObject("payload").getJSONObject("operations").length()>0)
            }
        }
        val directory=folder(c,namespace)
        RandomAccessFile(File(directory,"write.lock"),"rw").use{handle->(handle.channel.tryLock()?:error("Knowledge revision already in progress")).use{
            val head=File(directory,"head.json")
            val old=if(head.exists()||File(head.path+".bak").exists())read(head)else null
            val expected=candidate.optString("expectedRevision").takeIf{it.isNotBlank()&&it!="null"}
            require((old==null&&expected==null)||(old!=null&&expected==old.getString("revision"))) {
                "Knowledge changed; reconstruct against its exact current revision"
            }
            require(old==null||old.getString("profile")==profile)
            val public=NexusExecutableKeys.publicKey(c)
            val opening=JSONObject().put("trustedKeys",JSONObject().put(namespace,JSONArray().put(public)))
                .put("resources",NexusNativeTaskOptions.defaultResources()).put("maximumStoreBytes",MAX)
            val admission=NexusNativeTaskOptions.parse(opening.toString())
            val stage=File(directory,"candidate-"+java.util.UUID.randomUUID()+".asterion")
            signal.throwIfCanceled()
            try{
                require(directory.usableSpace>MAX*2){"Insufficient space for safe Knowledge construction"}
                val permitted=setOf("records","exports","chunks","ownedRoots","evidenceRoots","dependencies")
                val request=opening.apply{
                    remove("resources");remove("maximumStoreBytes")
                    put("construct",true);put("edit",true);put("namespace",namespace);put("profile",profile)
                    put("authorityEpoch",System.currentTimeMillis());put("maximumCandidateBytes",MAX)
                    put("budget",NexusNativeTaskOptions.sessionBudget(admission));put("stagingPath",stage.path)
                    put("path",File(directory,"operative-target.asterion").path)
                    put("discovery",JSONObject().put("knowledgeProducer",JSONObject().put("namespace",producer.namespace)
                        .put("revision",producer.revision).put("sha256",producer.sha).put("resultSha256",p.digest(receipt))))
                }
                if(extension){
                    require(old!=null&&old.has("title"))
                    request.remove("discovery")
                    request.put("characterObservation",true)
                }
                if(old!=null)request.put("baseFile",file(c,binding(old)).path).put("expectedRevision",expected)
                // Generated Knowledge can supply bytes, never host files or keys.
                val chunks=candidate.getJSONArray("chunks");require(chunks.length()<=100000)
                var extent=0L
                for(i in 0 until chunks.length()){
                    val chunk=chunks.getJSONObject(i)
                    require(!chunk.has("path")&&!chunk.has("offset")&&!chunk.has("sourcePack"))
                    val bytes=chunk.getJSONArray("bytes");extent+=bytes.length();require(extent<=MAX)
                    require(chunk.getInt("kind") in 1..7&&p.sha.matches(chunk.getString("expectedDigest"))&&
                        p.sha.matches(chunk.getString("expectedSha256")))
                }
                val deps=candidate.getJSONArray("dependencies")
                if(parents==null)require(deps.length()==0){"Unresolved native dependencies"}
                else NexusVisualKnowledge.checkPins(deps,parents)
                val base=Json.parseToJsonElement(request.toString()).jsonObject.toMutableMap()
                for(field in permitted)base[field]=literal.getValue(field)
                return NexusExecutableKeys.withSigner(c){signer->
                    val frame=Json.parseToJsonElement(JSONObject().put("signingKeyFile",signer.path).toString()).jsonObject
                    val result=NexusFirstFiles.constructIntegrated(JsonObject(base+frame).toString(),signal)
                    require(result.getString("profile")==profile&&result.getString("namespace")==namespace&&
                        result.getBoolean("nativeProfileValid")&&result.getBoolean("closureVerified")&&!result.getBoolean("published"))
                    val sha=result.getString("candidateSha256");require(p.sha.matches(sha))
                    val target=File(directory,sha+".asterion")
                    if(!target.exists())require(stage.renameTo(target))
                    val options=JSONObject(admission.trust.toString()).put("revision",result.getString("revision"))
                        .put("preservedBaselineSha256",sha).put("compute",parents!=null).put("edit",false)
                    NexusNativeTaskOptions.applyOpeningGrant(options,admission)
                    val manifest=NativePackage.openEmbedded(target,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{reopened->
                        require(JSONObject(reopened.request("{\"method\":\"derivativeValidate\"}")).getString("state")=="structurally-admissible")
                        val closure=JSONObject(reopened.request("{\"method\":\"verifyClosure\",\"semanticTables\":true}"))
                        require(closure.getBoolean("complete"))
                        if(parents!=null)NexusVisualKnowledge.checkOperation(reopened,profile)
                        val report=closure.getJSONObject("report")
                        require(report.getString("namespace")==namespace&&report.getString("profile")==profile&&
                            report.getString("revision")==result.getString("revision")&&report.getLong("ignoredTailBytes")==0L&&
                            report.getLong("physicalBytes")==target.length()&&report.getLong("committedBytes")==target.length())
                        report.getString("signedManifestChunk").also{require(p.sha.matches(it))}
                    }
                    val row=JSONObject().put("schema","nexus.operational-knowledge/1").put("namespace",namespace).put("profile",profile)
                        .put("revision",result.getString("revision")).put("sha256",sha).put("bytes",target.length())
                        .put("opening",JSONObject(admission.trust.toString()).put("resources",admission.resources).put("maximumStoreBytes",MAX))
                        .put("producer",producer.namespace).put("producerRevision",producer.revision)
                        .put("qualityAccepted",false).put("previousRevision",expected?:JSONObject.NULL)
                    row.put("manifestChunk",manifest).put("producerSha256",producer.sha)
                    if(extension){
                        val source=checkNotNull(old)
                        row.put("title",source.getString("title")).put("vocalEvidence",source.optBoolean("vocalEvidence"))
                            .put("visual",true).put("comparison",candidate.getJSONObject("comparison"))
                    }else if(profile=="K01"){
                        val payload=actual.getJSONObject("payload")
                        val name=payload.optJSONObject("data")?.optJSONObject("character")?.optJSONObject("identity")?.optString("canonicalForm")
                        if(!name.isNullOrBlank())row.put("title",name).put("vocalEvidence",
                            (payload.optJSONObject("content")?.optJSONArray("character.voice.samples")?.length()?:0)>=2&&deps.length()==0)
                    }
                    if(parents!=null&&!extension){
                        val study=actual.getJSONObject("payload").getJSONObject("data").getJSONObject("visualStudy")
                        if(profile=="K05")row.put("artist",study.getJSONArray("originals").getJSONObject(1).getString("attribution"))
                        row.put("visual",true).put("title",study.getString("instruction")).put("comparison",study.getJSONObject("evaluation"))
                    }
                    signal.throwIfCanceled()
                    row.put("created",System.currentTimeMillis()).put("previousSha",old?.getString("sha256")?:"")
                    row.put("pins",JSONArray().apply{
                        for(i in 0 until deps.length()){
                            val dep=deps.getJSONObject(i)
                            put(JSONObject().put("namespace",dep.getString("namespace")).put("revision",dep.getString("revision"))
                                .put("profile",dep.getJSONObject("policy").getString("profile")).put("sha256",dep.getJSONObject("policy").getString("sha256")))
                        }
                    })
                    save(File(directory,sha+".json"),row)
                    if(old==null)save(head,row)
                    row.put("selected",old==null)
                    row
                }
            }finally{stage.delete()}
        }}
    }
}

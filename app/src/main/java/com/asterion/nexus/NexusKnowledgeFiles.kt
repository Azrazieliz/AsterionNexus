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
        NexusPrivateReviewSource.validate(pin)
        require(pin.kind=="knowledge"&&pin.profile.matches(Regex("K0[1-7]"))&&pin.key==pin.sha)
        val row=read(File(folder(c,pin.namespace),pin.sha+".json"))
        require(row.getString("schema")=="nexus.operational-knowledge/1"&&binding(row)==pin)
        require(!row.optBoolean("workingK07")){"Canonical K07 belongs to the authority review"}
        return row
    }
    fun binding(row:JSONObject)=NexusPrivateReviewSource.Binding("knowledge",row.getString("sha256"),
        row.getString("namespace"),row.getString("profile"),row.getString("revision"),row.getString("sha256"),row.getLong("bytes"))
    private fun extent(c:Context,pin:NexusPrivateReviewSource.Binding):File =
        File(folder(c,pin.namespace),pin.sha+".asterion").also{require(it.canonicalFile==it&&it.isFile&&it.length()==pin.bytes)}
    fun file(c:Context,pin:NexusPrivateReviewSource.Binding):File{
        metadata(c,pin)
        return extent(c,pin)
    }
    fun admission(c:Context,pin:NexusPrivateReviewSource.Binding)=
        NexusNativeTaskOptions.parse(metadata(c,pin).getJSONObject("opening").toString())
    /** A head is a locator, not a second source of producer, project,
     * dependency or admission metadata. Read the immutable row every time. */
    private fun selected(c:Context,dir:File):JSONObject? {
        val head=File(dir,"head.json")
        val backup=File(head.path+".bak")
        require(head.canonicalFile==head&&backup.canonicalFile==backup)
        if(!head.exists()&&!backup.exists())return null
        val pin=binding(read(head))
        require(p.digest(pin.namespace)==dir.name)
        return metadata(c,pin)
    }

    /** Only explicit choices in the study form must still be selected.
     * Inherited dependencies are historical pins and may be off the head. */
    fun requireStudySelection(c:Context,row:JSONObject):NexusPrivateReviewSource.Binding{
        val pin=binding(row)
        NexusPrivateReviewSource.validate(pin)
        val current=selected(c,folder(c,pin.namespace))
        require(current!=null&&binding(current)==pin&&current.opt("manifestChunk")==row.opt("manifestChunk")&&
            current.opt("project")==row.opt("project")){
            "Knowledge selection changed. Refresh the list and review your choices."
        }
        return pin
    }

    fun entries(c:Context,signal:CancellationSignal=CancellationSignal(),unavailable:()->Unit={}):List<JSONObject> =
        root(c).listFiles().orEmpty().filter{it.isDirectory&&it.canonicalFile==it&&p.sha.matches(it.name)}.mapNotNull{dir->
            signal.throwIfCanceled()
            try { selected(c,dir)?.also { extent(c,binding(it)) } }
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(stop:java.io.InterruptedIOException){throw stop}
            catch(_:Exception){unavailable();null}
        }
    /** Each retained file owns its immutable row. Only the selection pointer
     * is mutable. Unselected successors survive cancellation and restart. */
    fun history(c:Context):List<JSONObject> = root(c).listFiles().orEmpty().filter{
        it.isDirectory&&it.canonicalFile==it&&p.sha.matches(it.name)
    }.flatMap{dir->
        val active=runCatching{selected(c,dir)?.let(::binding)}.getOrNull()
        dir.listFiles().orEmpty().filter{it.extension=="json"&&p.sha.matches(it.nameWithoutExtension)&&it.canonicalFile==it}.mapNotNull{entry->
            runCatching{
                val pin=binding(read(entry))
                require(p.digest(pin.namespace)==dir.name&&pin.sha==entry.nameWithoutExtension)
                metadata(c,pin).put("selected",active==pin).put("activeSha",active?.sha?:"")
            }.getOrNull()
        }
    }.sortedWith(compareBy<JSONObject>{it.getString("namespace")}.thenByDescending{it.getBoolean("selected")}.thenByDescending{it.optLong("created")})

    /** Resolve the current selection separately from an immutable locator.
     * A damaged head cannot be presented as an empty or available selection. */
    internal fun reviewRow(c:Context,ref:NexusResultIndex.Ref):JSONObject{
        require(ref.knowledge)
        val row=resolve(c,ref.id,ref.sha)
        require(NexusResultIndex.knowledge(row)==ref)
        val pin=binding(row)
        extent(c,pin)
        row.remove("opening") // UI holds no runtime admission data.
        row.remove("selectionUnavailable")
        // A broken selection cannot hide an intact historical receipt.
        // Never translate failure to an empty head or grant a restore.
        val active=try {
            selected(c,folder(c,ref.id))?.let(::binding)?.also {
                require(it.namespace==pin.namespace&&it.profile==pin.profile)
            }
        } catch(stop:java.io.InterruptedIOException) { throw stop }
        catch(cancel:android.os.OperationCanceledException) { throw cancel }
        catch(_:Exception) {
            row.remove("activeSha")
            return row.put("selectionUnavailable",true).put("selected",false)
        }
        return row.put("selected",active==pin).put("activeSha",active?.sha?:"")
    }

    internal fun visitReceipts(c:Context,visit:(String,()->JSONObject)->Unit){
        java.nio.file.Files.newDirectoryStream(root(c).toPath()).use{dirs->
            for(path in dirs){
                val dir=path.toFile()
                if(!dir.isDirectory||dir.canonicalFile!=dir||!p.sha.matches(dir.name))continue
                java.nio.file.Files.newDirectoryStream(path,"*.json").use{receipts->
                    for(file in receipts){
                        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                        val entry=file.toFile()
                        if(!p.sha.matches(entry.nameWithoutExtension)||entry.canonicalFile!=entry)continue
                        visit(dir.name+"/"+entry.nameWithoutExtension){
                            val pin=binding(read(entry))
                            require(p.digest(pin.namespace)==dir.name&&pin.sha==entry.nameWithoutExtension)
                            metadata(c,pin)
                        }
                    }
                }
            }
        }
    }
    fun select(c:Context,requested:JSONObject,expected:String,signal:CancellationSignal){
        require(!requested.optBoolean("selectionUnavailable")){"Refresh the selected revision before switching."}
        require(!requested.optBoolean("workingK07")){"A working K07 cannot be switched as retained Knowledge"}
        val pin=binding(requested)
        val dir=folder(c,pin.namespace)
        RandomAccessFile(File(dir,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge is being revised")).use{
                val head=File(dir,"head.json")
                val active=selected(c,dir)?.let(::binding)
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
        val pin=binding(row)
        require(pin.profile!="K07"){"K07 is a machine-only reference"}
        val exact=metadata(c,pin)
        require(exact.opt("project")==row.opt("project")&&exact.opt("manifestChunk")==row.opt("manifestChunk"))
        extent(c,pin)
        return Intent(c,NexusNativeAsterionActivity::class.java).setData(NexusPrivateReviewSource.uri(c,pin))
            .putExtra("title",NexusInitialBaselines.profiles.getValue(pin.profile)+" Knowledge")
    }
    fun export(c:Context,row:JSONObject,destination:android.net.Uri,signal:CancellationSignal=CancellationSignal(),
               progress:(String)->Unit={}){
        val pin=binding(row)
        NexusNativeOutputGrant.export(c,file(c,pin),pin.bytes,pin.sha,destination,signal,progress)
    }
    /** Producer results contain handles. Read the actual retained semantic
     * object through the pinned native session, never a UI projection. */
    fun retain(c:Context,producer:NexusPrivateReviewSource.Binding,native:NativePackage,raw:String,signal:CancellationSignal,
               delivery:NexusIntegratedResults.Delivery){
        try{retainChecked(c,producer,native,raw,signal,delivery)}
        catch(failure:Exception){throw java.io.IOException("Knowledge construction remains incomplete: "+failure.message,failure)}
    }
    private fun retainChecked(c:Context,producer:NexusPrivateReviewSource.Binding,native:NativePackage,raw:String,signal:CancellationSignal,
                              delivery:NexusIntegratedResults.Delivery){
        require(producer.profile=="E09"&&producer.kind=="integrated")
        require(p.utf8(raw).size<=8*1024*1024)
        val output=JSONObject(raw);val objects=output.optJSONArray("objects")?:return
        require(objects.length()<=256)
        for(i in 0 until objects.length()){
            signal.throwIfCanceled()
            val handle=objects.getJSONObject(i)
            val query=JSONObject().put("method","nativeQuery").put("operation","get").put("kind","objects")
                .put("id",handle.getString("object")).put("namespace",handle.getString("namespace"))
                .put("revision",handle.getString("revision")).put("limit",1)
            for(flag in listOf("hostView","outputView"))if(handle.has(flag))query.put(flag,handle.get(flag))
            val reply=native.request(query.toString())
            val literal=Json.parseToJsonElement(reply).jsonObject["records"] as? kotlinx.serialization.json.JsonArray?:continue
            val record=literal.singleOrNull()?.jsonObject?:continue
            require(record["id"]==kotlinx.serialization.json.JsonPrimitive(handle.getString("object")))
            val payload=record["payload"]?.jsonObject?:continue
            val value=payload["proposedKnowledge"] as? JsonObject?:continue
            val candidate=value["nativeCandidate"] as? JsonObject?:value
            // Partial symbolic plans are never converted to descriptive files.
            if(!candidate.containsKey("records")||!candidate.containsKey("exports"))continue
            materialize(c,producer,candidate,raw,signal,delivery=delivery,
                proposal=ProposalSpan(i,p.digest(record.toString())))
        }
    }
    fun resolve(c:Context,namespace:String,sha:String):JSONObject{
        require(p.sha.matches(sha))
        val row=read(File(folder(c,namespace),"$sha.json"))
        require(row.getString("namespace")==namespace&&row.getString("sha256")==sha)
        return metadata(c,binding(row))
    }
    /** Exact first editions remain readable in history but are not implicit
     * production fallbacks once this namespace has an operational selection.
     * A stale or damaged head must not revive obsolete instructions. */
    fun hasOperationalSelection(c:Context,namespace:String):Boolean{
        require(p.uuid.matches(namespace))
        val directory=File(root(c),p.digest(namespace))
        require(directory.canonicalFile==directory)
        return File(directory,"head.json").exists()||File(directory,"head.json.bak").exists()
    }

    /** The caller already rejoined the completed independent native Creator
     * job under its lock. Keep a distinct immutable copy and switch only the
     * exact predecessor whose measured output improved. */
    internal fun adoptReviewedTask(c:Context,source:File,grant:NexusNativeTaskOptions.Admission,
                                   producer:String,producerRevision:String,job:String,profile:String,namespace:String,
                                   oldRevision:String,oldSha:String,oldBytes:Long,revision:String,sha:String,bytes:Long,
                                   proof:NexusCreatorAdoption.Proof,signal:CancellationSignal,requireCurrent:()->Unit):JSONObject {
        require(profile.matches(Regex("K0[1-6]")) && p.uuid.matches(namespace) && p.sha.matches(revision) &&
            p.sha.matches(sha) && p.sha.matches(oldRevision) && p.sha.matches(oldSha) && oldRevision!=revision &&
            oldSha!=sha && bytes in 1..grant.maximumStoreBytes && oldBytes>0L &&
            source.canonicalFile==source && source.isFile && source.length()==bytes)
        val directory=folder(c,namespace)
        return RandomAccessFile(File(directory,"write.lock"),"rw").use{handle->
            (handle.channel.tryLock()?:error("Knowledge is being revised")).use{
                val head=File(directory,"head.json")
                val active=checkNotNull(selected(c,directory)){"Select the original reviewed Knowledge before applying its successor."}
                val pin=binding(active)
                val evidence=JSONObject().put("schema","nexus.creator-adoption/1").put("job",job)
                    .put("comparisonSha256",proof.comparisonSha256).put("referenceCases",proof.referenceCases)
                    .put("predecessorRevision",oldRevision).put("predecessorSha256",oldSha)
                    .put("testedConsumer",proof.consumer.sha).put("testedConsumerRevision",proof.consumer.revision)
                val current=pin==NexusPrivateReviewSource.Binding("knowledge",sha,namespace,profile,revision,sha,bytes)
                if(current)require(p.same(active.getJSONObject("independentReview"),evidence))
                else require(pin==NexusPrivateReviewSource.Binding("knowledge",oldSha,namespace,profile,oldRevision,oldSha,oldBytes)){
                    "The selected Knowledge changed. This review cannot replace another revision."
                }
                requireCurrent()
                signal.throwIfCanceled()
                val target=File(directory,sha+".asterion")
                val rowFile=File(directory,sha+".json")
                require(target.canonicalFile==target&&rowFile.canonicalFile==rowFile)
                val stage=if(target.exists())null else File.createTempFile("reviewed-", ".pending", directory)
                val material=stage?:target
                try {
                    if(stage!=null){
                        require(NexusPhoneBudget.spendable(directory)>=bytes+4L*1024L*1024L){
                            "Free space for a private immutable copy of the exact reviewed revision."
                        }
                        source.inputStream().buffered().use{input->
                            stage.outputStream().use{out->
                                val block=ByteArray(128*1024)
                                var total=0L
                                while(total<bytes){
                                    signal.throwIfCanceled()
                                    val n=input.read(block,0,minOf(bytes-total,block.size.toLong()).toInt())
                                    require(n>0){"The producer file ended early."}
                                    out.write(block,0,n);total+=n
                                }
                                require(input.read()==-1 && source.length()==bytes){"The producer file extent changed."}
                                out.fd.sync()
                            }
                        }
                    }
                    require(material.isFile&&material.length()==bytes)
                    val opening=knowledgeOpening(grant,grant.trust,bytes)
                    val admission=NexusNativeTaskOptions.parse(opening.toString())
                    val options=p.copy(admission.trust).put("compute",false).put("edit",false)
                        .put("revision",revision).put("preservedBaselineSha256",sha)
                    NexusNativeTaskOptions.applyOpeningGrant(options,admission)
                    NexusNativeHost.initialize(c)
                    NexusResidentBudget.requireOpening(c,options)
                    val (manifest,title)=NativePackage(material,options.toString()).use{native->
                        signal.setOnCancelListener(native::cancel)
                        try{
                            signal.throwIfCanceled()
                            val caps=JSONObject(native.request("""{"method":"capabilities"}"""))
                            require(caps.get("authority")=="Authorized"&&caps.get("namespace")==namespace&&caps.get("profile")==profile&&
                                caps.get("revision")==revision&&caps.get("preservedBaselineSha256")==sha&&caps.get("compute")==false&&caps.get("edit")==false)
                            val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
                            val report=closure.getJSONObject("report")
                            require(closure.get("complete")==true&&report.get("namespace")==namespace&&report.get("revision")==revision&&
                                report.get("profile")==profile&&report.getLong("ignoredTailBytes")==0L&&
                                report.getLong("physicalBytes")==bytes&&report.getLong("committedBytes")==bytes)
                            require(JSONObject(native.request("""{"method":"derivativeValidate"}""")).get("state")=="structurally-admissible")
                            val manifest=report.getString("signedManifestChunk")
                            require(p.sha.matches(manifest))
                            fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
                                .put("namespace",namespace).put("revision",revision)
                            val meta=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",manifest).toString()))
                            require(meta.get("complete")==true&&meta.get("profile")==profile&&meta.getJSONArray("dependencies").length()==0){
                                "This local use route needs self-contained task Knowledge."
                            }
                            val id=meta.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                            val records=JSONObject(native.request(query("get").put("kind","objects").put("id",id).put("limit",1).toString()))
                                .getJSONArray("records")
                            val record=records.getJSONObject(0)
                            require(records.length()==1&&record.get("id")==id&&record.get("type")=="asterion:profile")
                            val data=record.getJSONObject("payload").getJSONObject("data")
                            val task=data.getJSONObject("knowledgeRun")
                            val tool=task.getString("tool")
                            require(task.get("schema")=="asterion.knowledge-run/1"&&tool in
                                setOf("E01","E02","E03","E05","E06","E07","E08")&&tool==proof.consumer.profile){
                                "This exact file does not describe an ordinary supported Knowledge task."
                            }
                            val candidatePin=NexusPrivateReviewSource.Binding("knowledge",sha,namespace,profile,revision,sha,bytes)
                            if(tool!="E08")require(!data.has("originals")||data.getJSONArray("originals").length()==0)
                            // Prove the existing ordinary route can consume
                            // the signed task, without executing or fabricating it.
                            when(tool){
                                "E01","E02"->require(NexusSignedCanvas.task(task,tool,candidatePin)!=null)
                                "E03"->require(NexusSignedGeometry.task(task,tool,candidatePin)!=null)
                                "E05"->require(NexusSignedSound.task(task,tool,candidatePin)!=null)
                                "E06"->require(NexusSignedVoice.task(task,tool,candidatePin)?.producer?.let{wanted->
                                    wanted.namespace==proof.consumer.namespace&&wanted.revision==proof.consumer.revision&&
                                        wanted.sha==proof.consumer.sha&&wanted.bytes==proof.consumer.bytes
                                }==true){"The voice task names a different producer than the independent review."}
                                "E07"->require(NexusSignedWriting.task(task,tool,candidatePin)!=null)
                                "E08"->{
                                    require(profile=="K01")
                                    val exact=JSONObject(native.request(JSONObject().put("method","nativeIdentificationEvidence")
                                        .put("mode","signed-task").put("expected",revision).toString()))
                                    require(exact.get("schema")=="asterion.signed-e08-input/1"&&exact.get("namespace")==namespace&&
                                        exact.get("revision")==revision&&exact.getLong("bytes")>0L&&p.sha.matches(exact.getString("sha256")))
                                }
                                else->error("Unsupported ordinary Knowledge task")
                            }
                            manifest to (task.opt("title") as? String).orEmpty().take(100)
                        }finally{signal.setOnCancelListener(null)}
                    }
                    val adopted=if(rowFile.exists()||File(rowFile.path+".bak").exists()){
                        read(rowFile).also{
                            require(binding(it)==NexusPrivateReviewSource.Binding("knowledge",sha,namespace,profile,revision,sha,bytes)&&
                                it.get("manifestChunk")==manifest && p.same(it.getJSONObject("independentReview"),evidence))
                        }
                    }else JSONObject().put("schema","nexus.operational-knowledge/1").put("namespace",namespace).put("profile",profile)
                        .put("revision",revision).put("sha256",sha).put("bytes",bytes).put("opening",opening).put("manifestChunk",manifest)
                        .put("producer",producer).put("producerRevision",producerRevision).put("project",active.optString("project"))
                        .put("previousRevision",oldRevision).put("previousSha",oldSha).put("pins",JSONArray())
                        .put("independentReview",evidence).put("qualityAccepted",false)
                        .put("created",System.currentTimeMillis()).put("title",title)
                    signal.throwIfCanceled()
                    requireCurrent()
                    require(proof.consumer.matches(NexusControlAssetWork.general(c,proof.consumer.profile))){
                        "The reviewed consuming Executable is no longer the current approved edition."
                    }
                    if(stage!=null){
                        require(stage.setReadOnly())
                        java.nio.file.Files.createLink(target.toPath(),stage.toPath())
                    }
                    save(rowFile,adopted)
                    NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(adopted))}
                    if(!current)save(head,adopted)
                    require(binding(checkNotNull(selected(c,directory)))==binding(adopted))
                    adopted
                }finally{stage?.delete()}
            }
        }
    }

    // The writer uses the producer's approved stage budget. A new Knowledge
    // file gets only its own namespace/key and ordinary operating ceilings;
    // a large output allowance must not silently expand its scratch, compute
    // or signing authority. Readback scales with the file, never past E09.
    private fun knowledgeOpening(creator:NexusNativeTaskOptions.Admission,trust:JSONObject,size:Long):JSONObject{
        val limits=NexusNativeTaskOptions.defaultResources()
        val standard=limits.getLong("output_bytes")
        val reads=Math.multiplyExact(size,4L)
        limits.put("read_bytes",maxOf(limits.getLong("read_bytes"),reads))
        // Whole byte preservation, signed closure, semantic traversal and
        // readback are charged separately. Derive this from actual retained
        // bytes only; never convert an output ceiling into extra work.
        limits.put("work",maxOf(limits.getLong("work"),Math.addExact(Math.multiplyExact(reads,2L),100_000_000L)))
        for(field in limits.keys().asSequence().toList()){
            limits.put(field,minOf(limits.getLong(field),creator.resources.getLong(field)))
        }
        // The preserved reader charges a read and one work unit for each
        // physical byte, in addition to the signed opening and closure.
        // Leave those independent limits in force; never convert a large
        // output grant into extra computational work.
        require(size<limits.getLong("work")&&size<limits.getLong("read_bytes")){
            "The Knowledge revision exceeds the separate signed-readback work or read allowance"
        }
        return p.copy(trust).put("resources",limits).put("maximumStoreBytes",maxOf(1L shl 20,size))
            .put("maximumScratchStorageBytes",minOf(standard,creator.maximumScratchStorageBytes))
            .put("maximumScratchWriteBytes",minOf(standard,creator.maximumScratchWriteBytes))
    }
    data class ProposalSpan(val ordinal:Int,val digest:String)
    fun materialize(c:Context,producer:NexusPrivateReviewSource.Binding,literal:JsonObject,receipt:String,
                    signal:CancellationSignal=CancellationSignal(),parents:JSONArray?=null,
                    delivery:NexusIntegratedResults.Delivery=NexusIntegratedResults.Delivery(producer),
                    proposal:ProposalSpan?=null,artist:NexusArtistOriginals?=null,
                    studyBase:NexusPrivateReviewSource.Binding?=null):JSONObject{
        require(studyBase==null||parents!=null)
        if(proposal!=null)require(parents==null&&proposal.ordinal in 0 until 256&&p.sha.matches(proposal.digest))
        require(producer.kind=="integrated"&&producer.profile=="E09")
        val candidate=JSONObject(literal.toString())
        val namespace=candidate.getString("namespace");val profile=candidate.getString("derivative")
        require(p.uuid.matches(namespace)&&namespace!=producer.namespace&&profile.matches(Regex("K0[1-6]")))
        val route=delivery.reviewedStudy
        if(route!=null){
            require(route.pin==producer&&profile=="K03"&&parents?.length()==0&&proposal==null&&
                !candidate.has("expectedRevision")&&candidate.getJSONArray("dependencies").length()==0)
            route.check(c)
        }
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
            val old=selected(c,directory)
            val expected=candidate.optString("expectedRevision").takeIf{it.isNotBlank()&&it!="null"}
            require((old==null&&expected==null)||(old!=null&&expected==old.getString("revision"))) {
                "Knowledge changed; reconstruct against its exact current revision"
            }
            require(old==null||old.getString("profile")==profile)
            // A study may spend considerable time on originals. Under the
            // namespace writer lock compare its exact file again, not just
            // the revision string, before using that file as a signing base.
            if(parents!=null)require(old?.let(::binding)==studyBase){
                "The selected Knowledge file changed during the study. Refresh and review it before retrying."
            }
            NexusPhoneBudget.ready(c,signal)
            val creator=NexusIntegratedExecutables.retained(c,producer).admission
            val remaining=delivery.remaining(c,producer)
            // The native writer stages and hard-links one private inode.
            // Existing editions are already reflected in usable space. Leave
            // room for the immutable metadata and atomic selection update.
            val maximum=minOf(remaining,NexusPhoneBudget.spendable(directory)-(4L shl 20))
            require(maximum>0){"Not enough approved output or free space for this Knowledge revision"}
            val budget=NexusNativeTaskOptions.sessionBudget(creator).put("output_bytes",remaining)
            val trust=JSONObject().put("trustedKeys",JSONObject().put(namespace,JSONArray().put(NexusExecutableKeys.publicKey(c))))
            val stage=File(directory,"candidate-"+java.util.UUID.randomUUID()+".asterion")
            try{
                val permitted=setOf("records","exports","chunks","ownedRoots","evidenceRoots","dependencies")
                val request=p.copy(trust).apply{
                    put("construct",true);put("edit",true);put("namespace",namespace);put("profile",profile)
                    put("authorityEpoch",System.currentTimeMillis());put("maximumCandidateBytes",maximum)
                    put("budget",NexusNativeTaskOptions.checkedSessionBudget(budget,creator));put("stagingPath",stage.path)
                    put("path",File(directory,"operative-target.asterion").path)
                    val discovery=JSONObject().put("knowledgeProducer",JSONObject().put("namespace",producer.namespace)
                        .put("revision",producer.revision).put("sha256",producer.sha).put("resultSha256",p.digest(receipt)))
                    route?.mark(discovery)
                    put("discovery",discovery)
                }
                if(extension){
                    require(old!=null&&old.has("title"))
                    request.remove("discovery")
                    request.put("characterObservation",true)
                }
                if(old!=null)request.put("baseFile",file(c,binding(old)).path).put("expectedRevision",expected)
                // Generated Knowledge can supply bytes, never host files or keys.
                // The separate host-only Artist capability admits contiguous
                // exact ranges from the approved WAVs. No path from an E09
                // response or a prior edition is ever passed to the writer.
                val supplied=if(artist!=null){
                    require(profile=="K05"&&parents!=null&&parents.length()==0&&proposal==null)
                    val study=actual.getJSONObject("payload").getJSONObject("data").getJSONObject("visualStudy")
                    artist.bind(producer,candidate,study,maximum,signal)
                }else{
                    val chunks=candidate.getJSONArray("chunks");require(chunks.length()<=100000)
                    var extent=0L
                    for(i in 0 until chunks.length()){
                        val chunk=chunks.getJSONObject(i)
                        require(!chunk.has("path")&&!chunk.has("offset")&&!chunk.has("sourcePack")&&!chunk.has("artistOriginal"))
                        val length=if(chunk.has("motionHex")){
                            require(profile=="K06"&&parents!=null&&parents.length()==0&&proposal==null)
                            NexusMotionCapacity.checkInline(chunk,maximum-extent,signal)
                        }else chunk.getJSONArray("bytes").length().toLong()
                        extent=Math.addExact(extent,length)
                        require(extent<=maximum)
                        require(chunk.getInt("kind") in 1..7&&p.sha.matches(chunk.getString("expectedDigest"))&&
                            p.sha.matches(chunk.getString("expectedSha256")))
                    }
                    null
                }
                val deps=candidate.getJSONArray("dependencies")
                if(parents==null)require(deps.length()==0){"Unresolved native dependencies"}
                else NexusVisualKnowledge.checkPins(deps,parents)
                val base=Json.parseToJsonElement(request.toString()).jsonObject.toMutableMap()
                for(field in permitted)base[field]=literal.getValue(field)
                if(supplied!=null)base["chunks"]=Json.parseToJsonElement(supplied.toString())
                NexusResidentBudget.requireOpening(c,request)
                return NexusExecutableKeys.withSigner(c){signer->
                    val frame=Json.parseToJsonElement(JSONObject().put("signingKeyFile",signer.path).toString()).jsonObject
                    val result=NexusFirstFiles.constructIntegrated(JsonObject(base+frame).toString(),signal)
                    require(result.getString("profile")==profile&&result.getString("namespace")==namespace&&
                        result.getBoolean("nativeProfileValid")&&result.getBoolean("closureVerified")&&!result.getBoolean("published"))
                    val sha=result.getString("candidateSha256");require(p.sha.matches(sha))
                    val bytes=p.integer(result,"candidateBytes",1,maximum)
                    require(result.getString("candidateFile")==stage.path&&stage.canonicalFile==stage&&stage.isFile&&stage.length()==bytes)
                    val target=File(directory,sha+".asterion")
                    val checked=if(target.exists())target else stage
                    require(checked.canonicalFile==checked&&checked.isFile&&checked.length()==bytes)
                    val opening=knowledgeOpening(creator,trust,bytes)
                    val admission=NexusNativeTaskOptions.parse(opening.toString())
                    val options=p.copy(admission.trust).put("revision",result.getString("revision"))
                        .put("preservedBaselineSha256",sha).put("compute",parents!=null).put("edit",false)
                    NexusNativeTaskOptions.applyOpeningGrant(options,admission)
                    NexusResidentBudget.requireOpening(c,options)
                    signal.throwIfCanceled()
                    val manifest=NativePackage.openEmbedded(checked,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{reopened->
                        signal.setOnCancelListener(reopened::cancel)
                        try{
                            signal.throwIfCanceled()
                            val caps=JSONObject(reopened.request("""{"method":"capabilities"}"""))
                            require(caps.getString("preservedBaselineSha256")==sha)
                            require(JSONObject(reopened.request("""{"method":"derivativeValidate"}""")).getString("state")=="structurally-admissible")
                            val closure=JSONObject(reopened.request("""{"method":"verifyClosure","semanticTables":true}"""))
                            require(closure.getBoolean("complete"))
                            if(parents!=null)NexusVisualKnowledge.checkOperation(reopened,profile)
                            val report=closure.getJSONObject("report")
                            require(report.getString("namespace")==namespace&&report.getString("profile")==profile&&
                                report.getString("revision")==result.getString("revision")&&report.getLong("ignoredTailBytes")==0L&&
                                report.getLong("physicalBytes")==bytes&&report.getLong("committedBytes")==bytes)
                            report.getString("signedManifestChunk").also{require(p.sha.matches(it)&&it==result.getString("manifestChunk"))}
                        }finally{signal.setOnCancelListener(null)}
                    }
                    val row=JSONObject().put("schema","nexus.operational-knowledge/1").put("namespace",namespace).put("profile",profile)
                        .put("revision",result.getString("revision")).put("sha256",sha).put("bytes",bytes)
                        .put("opening",opening)
                        .put("producer",producer.namespace).put("producerRevision",producer.revision)
                        .put("project",delivery.project.orEmpty())
                        .put("qualityAccepted",false).put("previousRevision",expected?:JSONObject.NULL)
                    row.put("manifestChunk",manifest).put("producerSha256",producer.sha)
                    if(route!=null){
                        route.mark(row)
                        row.put("resultSha256",p.digest(receipt))
                    }
                    if(proposal!=null)row.put("proposalId",delivery.outputId).put("proposalOrdinal",proposal.ordinal)
                        .put("proposalSha256",proposal.digest).put("resultSha256",p.digest(receipt))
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
                            .put("artistPairs",study.getJSONArray("originals").length()/2)
                        row.put("visual",true).put("title",study.getString("instruction")).put("comparison",study.getJSONObject("evaluation"))
                    }
                    // Listings, history, dependency pins and selection all
                    // reopen the same immutable signed record. Avoid saving
                    // full comparison graphs twice more as control records.
                    val comparison=if(parents!=null)row.getJSONObject("comparison") else null
                    if(comparison!=null){
                        row.remove("comparison")
                        val graph=comparison.optJSONObject("relations")
                        row.put("writingRelations",NexusVisualKnowledge.writingRelations(graph))
                            .put("writtenCount",graph?.optJSONArray("originals")?.length()?:0)
                        if(profile=="K06"){
                            val motion=comparison.getJSONObject("motion")
                            row.put("clockHz",motion.getInt("clockHz")).put("motionFrames",motion.getJSONArray("phase").length())
                                .put("motionRegions",motion.optInt("regionMask",65535))
                                .put("motionCycle",motion.optJSONObject("cycle")?.optBoolean("allDriversPeriodic")==true)
                        }
                        if(profile=="K02")comparison.optJSONObject("proportions")?.let{shape->
                            row.put("meshPairs",shape.getInt("pairCount"))
                                .put("meshSelector",shape.getInt("selectorOrdinal"))
                        }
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
                    signal.throwIfCanceled()
                    require(NexusPhoneBudget.spendable(directory)>=(4L shl 20)){"Free space for the retained Knowledge receipts"}
                    if(route!=null)route.check(c)
                    else if(parents!=null)NexusIntegratedExecutables.creatorStudyPin(c,producer)
                    delivery.charge(c,producer,bytes)
                    // The native preserved reader checked the SHA, signed
                    // manifest, exact namespace, closure and file extent. Do
                    // not expose a new file under its stable name before that.
                    if(checked==stage)java.nio.file.Files.createLink(target.toPath(),stage.toPath())
                    save(File(directory,sha+".json"),row)
                    NexusResultIndex.published(c){listOf(NexusResultIndex.knowledge(row))}
                    if(old==null)save(head,row)
                    row.put("selected",old==null)
                    if(comparison!=null)row.put("comparison",comparison)
                    row
                }
            }finally{stage.delete()}
        }}
    }
}

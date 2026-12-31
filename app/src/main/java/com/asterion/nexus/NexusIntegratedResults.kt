package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** Durable user content, separate from Knowledge and internal learned state.
 * Copies only actual native output bytes after checking their captured local
 * retention right. No generation is repeated to reconstruct a lost result. */
internal object NexusIntegratedResults {
    private val p=NexusCorpusProtocol
    // The historical cap remains authoritative for legacy unmetered receipts.
    private const val MAX=256L shl 20
    data class Saved(val id:String,val profile:String,val name:String,val mime:String,val file:String,
                     val bytes:Long,val sha:String,val created:Long,
                     val project:String?=null,val namespace:String="",val revision:String="",val producer:String=""){
        val locator:String get()=id+"/"+file
        fun writingReaderBinding():NexusGeneratedWritingBinding{
            require(profile=="E07"&&mime=="text/plain"&&file.endsWith(".txt"))
            return NexusGeneratedWritingBinding(locator,producer,revision,sha,bytes)
        }
    }
    private fun root(c:Context)=File(c.filesDir.canonicalFile,"nexus-generated-content").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun sync(directory:File){
        val fd=Os.open(directory.path,OsConstants.O_RDONLY,0)
        try{Os.fsync(fd)}finally{Os.close(fd)}
    }
    // New direct results are metered against the exact producer's grant, never
    // the candidate staging limit or the amount of storage a device has.
    private const val METADATA=8L shl 20
    // Reserve the receipt allowance and the same filesystem overhead used
    // when an exact staged stream is adopted, rather than a second full copy.
    internal const val PUBLICATION_RESERVE=METADATA+65536L
    private fun grant(c:Context,pin:NexusPrivateReviewSource.Binding):Long {
        val resources=NexusIntegratedExecutables.retained(c,pin).admission.resources
        return minOf(NexusCreatorSpans.STORAGE_LIMIT,NexusNativeTaskOptions.positiveInteger(resources,"output_bytes"))
    }
    /** A studio movie is assembled from individually metered native windows.
     * Its durable byte budget is the exact owner's retained storage grant,
     * not the smaller per-invocation numerical reply allowance. */
    internal fun animationGrant(c:Context,pin:NexusPrivateReviewSource.Binding,take:E04Take):Long=
        if(take.studioBrief==null)grant(c,pin) else minOf(NexusCreatorSpans.STORAGE_LIMIT,
            NexusIntegratedExecutables.retained(c,pin).admission.maximumStoreBytes)

    /** One native callback can retain several E09 files AND the raw
     * production observation. These outputs share one ceiling even if a
     * later object fails and the observer falls back to retaining the raw
     * result. Never take the producer or numerical allowance from its JSON. */
    class Delivery(private val owner:NexusPrivateReviewSource.Binding,val project:String?=null,
                   val reviewedStudy:NexusMeasuredProduction.Route?=null,
                   val signedIdentification:NexusSignedIdentification.Task?=null,
                   val checkSignedIdentification:()->Unit={},val commitSignedIdentification:((()->Unit)->Unit)?=null,
                   val outputId:String=UUID.randomUUID().toString(),val ordinaryGeneration:JSONObject?=null){
        init{require((signedIdentification==null)==(commitSignedIdentification==null)&&p.uuid.matches(outputId))}
        // Assigned before Knowledge publication; not a claim that either publication succeeded.
        var knowledgeBytes=0L
            private set
        private var ceiling=Long.MAX_VALUE
        private val chargedProposals=HashMap<String,Long>()
        fun remaining(c:Context,pin:NexusPrivateReviewSource.Binding,durableReferences:Boolean=false):Long{
            require(pin==owner&&pin.kind=="integrated")
            require(!durableReferences||pin.profile=="E09"&&reviewedStudy==null&&signedIdentification==null)
            val limit=if(durableReferences)minOf(NexusCreatorSpans.STORAGE_LIMIT,
                NexusIntegratedExecutables.retained(c,pin).admission.maximumStoreBytes) else grant(c,pin)
            ceiling=minOf(ceiling,limit)
            require(knowledgeBytes<=ceiling)
            return ceiling-knowledgeBytes
        }
        fun charge(c:Context,pin:NexusPrivateReviewSource.Binding,bytes:Long,durableReferences:Boolean=false,proposalKey:String?=null){
            require(pin==owner&&pin.profile=="E09"&&bytes>0)
            proposalKey?.let{key->
                require(p.sha.matches(key)&&!durableReferences)
                chargedProposals[key]?.let{already->require(already==bytes);return}
            }
            require(bytes<=remaining(c,pin,durableReferences))
            knowledgeBytes=Math.addExact(knowledgeBytes,bytes)
            proposalKey?.let{chargedProposals[it]=bytes}
        }
    }
    /** Exact, unchanging native checkpoint identity. Never deduplicate by
     * request arguments or media content: two intentional runs are distinct. */
    fun existingOrdinary(c:Context,pin:NexusPrivateReviewSource.Binding,delivery:Delivery,signal:CancellationSignal):Boolean{
        val generation=delivery.ordinaryGeneration?:return false
        val id=delivery.outputId
        val published=File(root(c),id)
        val pending=File(root(c),"pending-$id")
        fun checkReceipt(directory:File){
            val file=File(directory,"receipt.json")
            require(file.canonicalFile==file&&file.isFile&&NexusJournalWire.admitLocal(file.length()))
            val row=JSONObject(file.readText())
            require(row.getString("id")==id&&row.getString("namespace")==pin.namespace&&
                row.getString("revision")==pin.revision&&row.getString("executableSha256")==pin.sha&&
                row.getString("project")==delivery.project.orEmpty()&&p.same(row.getJSONObject("ordinaryGeneration"),generation)){
                "The retained ordinary result belongs to a different generation"
            }
        }
        if(!published.exists()&&File(pending,"receipt.json").exists()){
            checkReceipt(pending)
            recover(c,id,signal)
            require(published.isDirectory){"The sealed ordinary result could not be recovered"}
        }
        if(!published.exists())return false
        checkReceipt(published)
        val rows=receiptRows(published)
        for(item in rows){signal.throwIfCanceled();verify(File(published,item.file),item,signal)}
        // A crash between directory publication and indexing is repaired
        // without minting another result ID or recopying native content.
        NexusResultIndex.published(c){rows.map(NexusResultIndex::media)}
        return true
    }
    private fun room(dir:File,bytes:Long){
        require(bytes>=0&&bytes<=NexusPhoneBudget.spendable(dir)-METADATA){
            "Not enough private space for the result, receipt and recovery reserve"
        }
    }
    // Only a sealed transaction can survive interrupted publication. A receipt
    // must not be visible to startup recovery while it is still being written.
    private fun publish(c:Context,dir:File,id:String,bytes:ByteArray,beforeRename:()->Unit={}){
        require(NexusPhoneBudget.spendable(dir)>=bytes.size.toLong()){"Free space for the exact result receipt"}
        val pending=File(dir,"receipt.pending")
        pending.outputStream().use{it.write(bytes);it.fd.sync()}
        check(pending.renameTo(File(dir,"receipt.json")))
        sync(dir)
        beforeRename()
        NexusKnowledgeObservationQueue.prepare(c,id,bytes)
        val published=File(root(c),id)
        check(dir.renameTo(published))
        sync(root(c))
        NexusResultIndex.published(c){receiptRows(published).map(NexusResultIndex::media)}
        // A producer receipt is an observation, not an accepted quality
        // witness. Only an explicitly enrolled file-owned learning law may
        // use it. The producer's publication must never wait for evolution.
        runCatching{NexusKnowledgeObservationQueue.enqueue(c,id,bytes)}
    }
    fun retain(c:Context,pin:NexusPrivateReviewSource.Binding,native:NativePackage,raw:String,
               signal:CancellationSignal=CancellationSignal(),delivery:Delivery=Delivery(pin),
               observedGeometry:((JSONObject,File,JSONObject)->Unit)?=null){
        try{retainChecked(c,pin,native,raw,signal,delivery,observedGeometry=observedGeometry)}catch(failure:IOException){throw failure}
        catch(failure:NexusIntegratedExecutables.OrdinaryEditionChanged){throw failure}
        catch(failure:Exception){throw IOException("The output was generated, but could not be retained: "+failure.message,failure)}
    }
    /** Return only the materialized GLB for this exact signed native call. */
    fun retainMeasuredGeometry(c:Context,pin:NexusPrivateReviewSource.Binding,native:NativePackage,output:JSONObject,
                               signal:CancellationSignal,delivery:Delivery):Saved{
        require(pin.kind=="integrated"&&pin.profile=="E03")
        val proof=NexusGeometryRetained.proof(output,pin.namespace,pin.revision,pin.sha)
        val raw=output.toString()
        retainChecked(c,pin,native,raw,signal,delivery,proof)
        val directory=File(root(c),delivery.outputId)
        val saved=receiptRows(directory).single()
        proof.checkSaved(saved,delivery.outputId,delivery.project)
        val receipt=File(directory,"receipt.json")
        val retained=JSONObject(receipt.readText())
        require(NexusGeometryRetained.proof(retained.getJSONObject("nativeResult"),pin.namespace,pin.revision,pin.sha)==proof)
        val (item,file)=resolve(c,uri(c,saved))
        require(item==saved)
        verify(file,saved,signal)
        signal.throwIfCanceled()
        return saved
    }

    private fun retainChecked(c:Context,pin:NexusPrivateReviewSource.Binding,native:NativePackage,raw:String,signal:CancellationSignal,
                              delivery:Delivery,geometry:NexusGeometryRetained.Proof?=null,
                              observedGeometry:((JSONObject,File,JSONObject)->Unit)?=null){
        signal.throwIfCanceled()
        require(pin.kind=="integrated"&&pin.profile in NexusIntegratedExecutables.profiles&&
            NexusJournalWire.admitLocal(NexusJournalWire.utf8Extent(raw,signal::throwIfCanceled)))
        val output=JSONObject(raw)
        val id=delivery.outputId
        val maximum=delivery.remaining(c,pin)
        val primary=if(pin.profile=="E08")NexusIdentificationRetained.primary(output,pin.namespace,pin.revision)else null
        val creator=if(pin.profile=="E09")NexusCreatorRetained.primary(output,pin.namespace,pin.revision)else null
        if(primary!=null)require(output.getJSONArray("artifacts").length()==0)
        if(existingOrdinary(c,pin,delivery,signal))return
        val directory=File(root(c),"pending-$id")
        val generation=delivery.ordinaryGeneration
        if(generation==null)check(directory.mkdir())
        else{
            val marker=File(directory,"ordinary-generation.json")
            if(directory.mkdir()||directory.canonicalFile==directory&&directory.isDirectory&&directory.list()?.isEmpty()==true){
                val atomic=android.util.AtomicFile(marker)
                val file=atomic.startWrite()
                try{file.write(p.utf8(generation.toString()));atomic.finishWrite(file)}
                catch(e:Throwable){atomic.failWrite(file);throw e}
                sync(directory)
            }else require(directory.canonicalFile==directory&&marker.canonicalFile==marker&&marker.isFile&&
                marker.readText()==generation.toString()){"Interrupted ordinary output has a different identity"}
        }
        val files=JSONArray()
        val created=System.currentTimeMillis()
        var left=maximum
        // The native reply is presently a JNI string. Admit the actual
        // resident descriptor and charge every retained file/span row
        // against current heap headroom, not a result-count quota.
        val metadataRoom=NexusJournalWire.residentLimit(8).toLong()
        var metadataHeld=0L
        fun accountMetadata(row:JSONObject){
            metadataHeld=Math.addExact(metadataHeld,Math.addExact(NexusJournalWire.utf8Extent(row.toString()),256L))
            require(metadataHeld<=metadataRoom){"Insufficient working memory for the exact result index"}
        }
        fun save(name:String,mime:String,expected:String?,extent:Long?,privateFilename:String?=null,write:((ByteArray)->Unit)->Unit):JSONObject{
            signal.throwIfCanceled()
            if(extent!=null){
                require(extent in 1..left){"The edition's output allowance cannot retain this result"}
            }
            require(privateFilename==null||pin.profile=="E03"&&privateFilename=="geometry-state.json")
            val filename=privateFilename?:("output-"+files.length()+when(mime){
                "image/png"->".png";"image/apng"->".apng";"audio/wav","audio/x-wav"->".wav";"audio/flac","audio/x-flac"->".flac"
                "model/gltf-binary"->".glb";"text/plain"->".txt";else->".json"
            })
            val file=File(directory,filename)
            if(generation!=null&&expected!=null&&extent!=null&&file.exists()&&file.canonicalFile==file&&
                file.length()==extent&&runCatching{verify(file,Saved(id,pin.profile,name,mime,filename,extent,expected,created),signal)}.isSuccess){
                left-=extent
                return JSONObject().put("name",name).put("mime",mime).put("file",filename)
                    .put("bytes",extent).put("sha256",expected).also{if(privateFilename==null){accountMetadata(it);files.put(it)}}
            }
            signal.throwIfCanceled()
            require(file.canonicalFile==file)
            if(file.exists())require(file.delete())
            if(extent!=null)room(directory,extent)
            val hash=MessageDigest.getInstance("SHA-256")
            var written=0L
            file.outputStream().use{out->
                var checkedAt=0L
                write { bytes->
                    signal.throwIfCanceled()
                    require(bytes.size.toLong()<=left){"The edition's output allowance cannot retain this result"}
                    // Unknown-length semantic records are checked individually.
                    // For a known stream periodically re-price the entire tail.
                    if(extent==null||written-checkedAt>=4L*1024*1024){
                        room(directory,extent?.minus(written)?:bytes.size.toLong())
                        checkedAt=written
                    }
                    out.write(bytes);hash.update(bytes);left-=bytes.size;written+=bytes.size
                }
                out.fd.sync()
            }
            val digest=p.hex(hash.digest())
            require(written>0&&file.length()==written&&(extent==null||extent==written)&&(expected==null||expected==digest)){
                "Generated result bytes differ from the native receipt"
            }
            return JSONObject().put("name",name).put("mime",mime).put("file",filename)
                .put("bytes",written).put("sha256",digest).also{if(privateFilename==null){accountMetadata(it);files.put(it)}}
        }
        var geometryState:JSONObject?=null
        try{
            val artifacts=output.optJSONArray("artifacts")
            for(i in 0 until (artifacts?.length()?:0)){
                val artifact=checkNotNull(artifacts).getJSONObject(i)
                val owner=artifact.getString("namespace");val revision=artifact.getString("revision")
                val resource=artifact.getString("resource");val sha=artifact.getString("sha256")
                val size=artifact.getLong("size")
                require(p.sha.matches(sha)&&p.sha.matches(revision))
                fun request(method:String)=JSONObject().put("method",method).put("namespace",owner)
                    .put("revision",revision).put("expected",revision).apply{
                        for(field in listOf("hostView","outputView"))if(artifact.has(field))put(field,artifact.get(field))
                    }
                save(artifact.optString("filename","Generated output"),artifact.getString("mime"),sha,size){emit->
                    var start=0L
                    while(start<size){
                        signal.throwIfCanceled()
                        val end=start+minOf(32768L,size-start)
                        val packet=JSONObject(native.request(request("nativeResourceRead").put("id",resource)
                            .put("retention","local").put("start",start).put("end",end).toString()))
                        require(packet.getString("resource")==resource&&packet.getString("sha256")==sha&&
                            packet.getString("namespace")==owner&&packet.getString("revision")==revision&&
                            packet.getLong("start")==start&&packet.getLong("end")==end)
                        val bytes=packet.getJSONArray("bytes");require(bytes.length().toLong()==end-start)
                        val data=ByteArray(bytes.length()){index->bytes.getInt(index).also{require(it in 0..255)}.toByte()}
                        emit(data);start=end
                    }
                }
            }
            if(pin.profile=="E07"){
                val values=output.optJSONArray("values")
                for(i in 0 until (values?.length()?:0)){
                    val text=values?.getJSONObject(i)?.optJSONObject("value")?.opt("text") as? String?:continue
                    if(text.isEmpty())continue
                    val bytes=p.utf8(text)
                    save("Writing candidate "+(i+1),"text/plain",p.digest(text),bytes.size.toLong()){emit->emit(bytes)}
                }
            }
            if(files.length()==0&&pin.profile in setOf("E08","E09")&&
                (output.optJSONArray("objects")?.length()?:0)>0){
                val handles=output.getJSONArray("objects")
                // One pinned semantic record at a time; no DOM for the whole
                // result. Preserve exact native number literals and the same
                // exported schema. Offsets refer to UTF-8 bytes, not chars.
                val spans=JSONArray()
                var observedOriginal:String?=null
                val meta=JsonObject(mapOf("schema" to JsonPrimitive("nexus.retained-semantic-output/1"),
                    "profile" to JsonPrimitive(pin.profile),"sourceNamespace" to JsonPrimitive(pin.namespace),
                    "sourceRevision" to JsonPrimitive(pin.revision),"knowledgeFile" to JsonPrimitive(false),
                    "qualityAccepted" to JsonPrimitive(false)))
                save(when{
                    creator!=null->"Reviewed File Creator proposal"
                    pin.profile=="E09"->"Native Knowledge construction"
                    else->"Identification observations"
                },
                    "application/json",null,null){emit->
                    val prefix=p.utf8(meta.toString().dropLast(1)+",\"records\":[")
                    emit(prefix)
                    var offset=prefix.size.toLong()
                    for(i in 0 until handles.length()){
                        signal.throwIfCanceled()
                        val handle=handles.getJSONObject(i)
                        val query=JSONObject().put("method","nativeQuery").put("operation","get").put("kind","objects")
                            .put("id",handle.getString("object")).put("namespace",handle.getString("namespace"))
                            .put("revision",handle.getString("revision")).put("limit",1)
                        for(flag in listOf("hostView","outputView"))if(handle.has(flag))query.put(flag,handle.get(flag))
                        val response=native.request(query.toString())
                        require(NexusJournalWire.admitLocal(NexusJournalWire.utf8Extent(response,signal::throwIfCanceled))){"Insufficient memory for this exact native observation"}
                        val rows=Json.parseToJsonElement(response).jsonObject["records"] as? JsonArray
                            ?:error("Native output records unavailable")
                        val actual=rows.singleOrNull()?:error("Native output has no exact semantic record")
                        require(actual.jsonObject["id"]==JsonPrimitive(handle.getString("object")))
                        if(creator!=null){
                            val obj=actual.jsonObject
                            val body=obj.getValue("payload").jsonObject
                            val binding=JsonObject(obj.filterKeys{it=="id"||it=="type"}+
                                ("payload" to JsonObject(body.filterKeys{it in NexusCreatorRetained.payloadFields})))
                            NexusCreatorRetained.record(creator,i,JSONObject(binding.toString()))
                        }else if(i==primary?.page){
                            // Check the binding without building a second in-memory DOM of the tensors.
                            val obj=actual.jsonObject
                            val body=obj.getValue("payload").jsonObject
                            val fields=setOf("schema","source_revision","observationRole","canonical_write","empiricalAcceptance","source")
                            val binding=JsonObject(obj.filterKeys{it=="id"||it=="type"}+
                                ("payload" to JsonObject(body.filterKeys{it in fields})))
                            observedOriginal=NexusIdentificationRetained.source(primary,JSONObject(binding.toString())).getString("sha256")
                        }else if(primary==null&&pin.profile=="E08"&&handles.length()==1&&
                            actual.jsonObject["type"]==JsonPrimitive(NexusIdentificationRetained.TYPE)){
                            val body=actual.jsonObject["payload"] as? JsonObject
                            val source=body?.get("source") as? JsonObject
                            if(body!=null&&body["schema"]==JsonPrimitive("asterion.initial-recognition-observation/1")&&
                                body["source_revision"]==JsonPrimitive(pin.revision)&&
                                body["observationRole"]==JsonPrimitive("native-observation")&&body["canonical_write"]==JsonPrimitive(false)){
                                observedOriginal=(source?.get("sha256") as? JsonPrimitive)?.content?.takeIf{p.sha.matches(it)}
                            }
                        }
                        val bytes=p.utf8(actual.toString())
                        require(NexusJournalWire.admitLocal(bytes.size.toLong())){"Insufficient memory for this exact native observation"}
                        if(i!=0){emit(p.utf8(","));offset++}
                        emit(bytes)
                        val span=JSONObject().put("offset",offset).put("bytes",bytes.size)
                            .put("sha256",p.hex(MessageDigest.getInstance("SHA-256").digest(bytes)))
                        accountMetadata(span);spans.put(span)
                        offset+=bytes.size
                    }
                    emit(p.utf8("]}"))
                }.put("recordSpans",spans).apply{observedOriginal?.let{put("observedInputSha256",it)}}
            }
            if(geometry!=null){
                require(files.length()==1)
                val model=files.getJSONObject(0)
                require(model.get("file")==NexusGeometryRetained.FILE&&model.get("mime")==NexusGeometryRetained.MIME&&
                    model.getLong("bytes")==geometry.bytes&&model.get("sha256")==geometry.sha)
                NexusGeometryRetained.checkGlb(File(directory,NexusGeometryRetained.FILE),geometry.bytes,signal::throwIfCanceled)
                output.put("editableGlbReadback",NexusGeometryRetained.observeEditable(File(directory,NexusGeometryRetained.FILE).canonicalFile,geometry.bytes,geometry.sha,signal::throwIfCanceled))
            }
            if(pin.profile=="E03"&&output.has("geometryStudio")){
                observedGeometry?.let{observe->
                    require(files.length()==1)
                    val exact=files.getJSONObject(0)
                    val artifact=output.getJSONArray("artifacts").getJSONObject(0)
                    require(exact.getString("sha256")==artifact.getString("sha256")&&exact.getLong("bytes")==artifact.getLong("size"))
                    val file=File(directory,exact.getString("file"))
                    NexusGeometryRetained.checkGlb(file,exact.getLong("bytes"),signal::throwIfCanceled)
                    observe(output,file,exact)
                }

                // A portable GLB is not the native editable construction.
                // Keep every real generated record inside the same atomic
                // result transaction; the private sidecar is never a user
                // facing file or a substitute for the conventional model.
                val handles=output.getJSONArray("objects")
                require(handles.length()>0)
                val seen=mutableSetOf<String>()
                geometryState=save("Native Geometry state","application/json",null,null,"geometry-state.json"){emit->
                    val head=JSONObject().put("schema","nexus.geometry-retained-native-state/1")
                        .put("producer",pin.sha).put("namespace",pin.namespace).put("revision",pin.revision)
                    emit(p.utf8(head.toString().dropLast(1)+",\"records\":["))
                    for(i in 0 until handles.length()){
                        signal.throwIfCanceled()
                        val handle=handles.getJSONObject(i)
                        require(handle.getString("namespace")==pin.namespace&&handle.getString("revision")==pin.revision)
                        val objectId=handle.getString("object")
                        require(seen.add(objectId))
                        val query=JSONObject().put("method","nativeQuery").put("operation","get").put("kind","objects")
                            .put("namespace",pin.namespace).put("revision",pin.revision).put("id",objectId).put("limit",1)
                        for(flag in listOf("hostView","outputView"))if(handle.has(flag))query.put(flag,handle.get(flag))
                        val response=native.request(query.toString())
                        val rows=Json.parseToJsonElement(response).jsonObject.getValue("records").jsonArray
                        val record=rows.single().jsonObject
                        require(record.getValue("id")==JsonPrimitive(objectId))
                        if(i>0)emit(p.utf8(","))
                        emit(p.utf8(record.toString()))
                    }
                    emit(p.utf8("]}"))
                }
            }
            if(files.length()==0){if(generation!=null)directory.deleteRecursively();return}
            val receipt=JSONObject().put("schema","nexus.generated-content/1").put("id",id).put("profile",pin.profile)
                .put("namespace",pin.namespace).put("revision",pin.revision).put("executableSha256",pin.sha)
                .put("project",delivery.project.orEmpty()).put("created",created).put("files",files).put("nativeResult",output)
                .put("retention",JSONObject().put("schema","nexus.edition-output/1")
                    .put("maximum",maximum).put("written",maximum-left).put("knowledgeBytes",delivery.knowledgeBytes))
                .put("qualityAccepted",false).put("knowledgeFile",false)
            generation?.let{receipt.put("ordinaryGeneration",it)}
            if(geometryState!=null)receipt.put("geometryNativeState",geometryState)
            if(pin.profile=="E09")receipt.put("resultSha256",NexusJournalWire.utf8Digest(raw,signal::throwIfCanceled))
            delivery.signedIdentification?.let{task->
                require(pin.profile=="E08"&&primary!=null&&primary.sha==task.original.sha&&
                    pin.sha==task.receiverSha&&delivery.project.orEmpty()==task.project)
                task.checkTime()
                receipt.put("signedIdentification",task.receipt())
            }
            val receiptWire=receipt.toString()
            require(NexusJournalWire.admitLocal(NexusJournalWire.utf8Extent(receiptWire,signal::throwIfCanceled)))
            val bytes=p.utf8(receiptWire)
            signal.throwIfCanceled()
            if(delivery.signedIdentification!=null){
                delivery.checkSignedIdentification()
                checkNotNull(delivery.commitSignedIdentification).invoke{publish(c,directory,id,bytes)}
            }else{
                publish(c,directory,id,bytes){if(pin.profile in setOf("E05","E06"))NexusSoundLibrary.markPending(c,receipt)}
                if(pin.profile in setOf("E05","E06"))for(saved in receiptRows(File(root(c),id))){
                    if(NexusSoundLibrary.audioMime(saved.mime)!=null)runCatching{NexusSoundLibrary.enqueue(c,saved)}
                }
            }
        }finally{if(generation==null&&directory.exists()&&!File(directory,"receipt.json").exists())directory.deleteRecursively()}
    }
    /** Open the verified result once for a review, then read one bounded
     * object per page. Always verify its digest and original object ID.
     * Legacy documents have no index and were capped at one metadata window. */
    class ObservationPages internal constructor(private val source:File,private val size:Long,
                                               private val spans:JSONArray?,private val handles:JSONArray?,
                                               private val owner:Saved?=null,private val resultSha:String?=null,
                                               internal val identification:NexusIdentificationRetained.Primary?=null,
                                               internal val creator:NexusCreatorRetained.Proof?=null){
        val count=spans?.length()?:1
        val firstPage get()=identification?.page?:creator?.page?:0
        data class Verified(val records:JSONArray,val origin:String?)
        fun read(page:Int,signal:CancellationSignal)=verified(page,signal).records
        fun verifiedCreator(page:Int,signal:CancellationSignal):Verified =
            verifiedCreator(page,signal::throwIfCanceled)
        internal fun verifiedCreator(page:Int,check:()->Unit):Verified =
            NexusCreatorRetained.readReview(checkNotNull(creator),count,page){verified(it,check)}
                .also{check()}
        fun verified(page:Int,signal:CancellationSignal):Verified=verified(page,signal::throwIfCanceled)
        private fun verified(page:Int,check:()->Unit):Verified {
            check()
            require(page in 0 until count&&source.length()==size)
            if(spans==null){
                require(NexusJournalWire.admitLocal(size))
                return Verified(JSONObject(source.readText()).getJSONArray("records"),null).also{check()}
            }
            val span=spans.getJSONObject(page)
            val n=p.integer(span,"bytes",1,size).also{require(NexusJournalWire.admitLocal(it))}
            val start=p.integer(span,"offset",1,size-n)
            val bytes=ByteArray(n.toInt())
            java.io.RandomAccessFile(source,"r").use{file->
                file.seek(start)
                var offset=0
                while(offset<bytes.size){
                    check()
                    val step=minOf(65536,bytes.size-offset)
                    file.readFully(bytes,offset,step)
                    offset+=step
                }
            }
            check()
            require(p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))==span.getString("sha256"))
            val record=JSONObject(bytes.toString(Charsets.UTF_8))
            require(record.getString("id")==checkNotNull(handles).getJSONObject(page).getString("object"))
            if(page==identification?.page)NexusIdentificationRetained.source(identification,record)
            creator?.let{NexusCreatorRetained.record(it,page,record)}
            val origin=if(creator!=null||owner==null||resultSha==null)null else
                NexusProposal.origin(owner,page,span.getString("sha256"),resultSha)
            return Verified(JSONArray().put(record),origin)
        }
    }
    /** Lookup hint for the derivative index. It names nothing beyond an
     * exact private result and never substitutes for checking the native row. */
    internal fun observedInput(c:Context,saved:Saved):String?{
        if(saved.profile!="E08"||saved.mime!="application/json")return null
        val(actual,source)=resolve(c,uri(c,saved));require(actual==saved)
        val receipt=File(source.parentFile,"receipt.json")
        require(receipt.isFile&&receipt.canonicalFile==receipt&&NexusJournalWire.admitLocal(receipt.length()))
        val row=JSONObject(receipt.readText())
        require(row.getString("id")==saved.id&&row.getString("revision")==saved.revision&&
            row.getString("executableSha256")==saved.producer)
        val refs=row.getJSONArray("files")
        val index=(0 until refs.length()).map(refs::getJSONObject).single{it.getString("file")==saved.file}
        require(index.getString("sha256")==saved.sha&&index.getLong("bytes")==saved.bytes)
        val observed=row.optJSONObject("nativeResult")
        // Historical evidence-route editions already included their exact
        // source digest; recover a locator without rewriting their receipt.
        val legacy=observed?.takeIf{it.optJSONObject("evidenceRoute")!=null}?.opt("sourceSha256") as? String
        return ((index.opt("observedInputSha256") as? String)?:legacy)?.takeIf{p.sha.matches(it)}
    }

    fun observations(c:Context,saved:Saved,signal:CancellationSignal):ObservationPages {
        require(saved.profile in setOf("E08","E09")&&saved.mime=="application/json")
        val (current,source)=resolve(c,uri(c,saved))
        require(current==saved)
        verify(source,saved,signal)
        val meta=File(source.parentFile,"receipt.json")
        require(meta.isFile&&meta.canonicalFile==meta&&NexusJournalWire.admitLocal(meta.length()))
        val receipt=JSONObject(meta.readText())
        val files=receipt.getJSONArray("files")
        val file=(0 until files.length()).map(files::getJSONObject).single{it.getString("file")==saved.file}
        require(file.getString("sha256")==saved.sha&&file.getLong("bytes")==saved.bytes)
        val spans=file.optJSONArray("recordSpans")
        val native=receipt.getJSONObject("nativeResult")
        val handles=native.optJSONArray("objects")
        if(spans!=null)require(spans.length()>0&&spans.length()==handles?.length())
        val primary=if(saved.profile=="E08")NexusIdentificationRetained.primary(native,saved.namespace,saved.revision)else null
        require(primary==null||spans!=null&&primary.page in 0 until spans.length())
        val creator=if(saved.profile=="E09")NexusCreatorRetained.primary(native,saved.namespace,saved.revision)else null
        require(creator==null||spans?.length()==2)
        return ObservationPages(source,saved.bytes,spans,handles,saved,(receipt.optJSONObject("ordinaryGeneration")?.optString("digest")?:receipt.opt("resultSha256") as? String),primary,creator)
    }

    /** Return the one durable native observation from this exact invocation. */
    fun savedIdentification(c:Context,pin:NexusPrivateReviewSource.Binding,delivery:Delivery,original:JSONObject,
                            signal:CancellationSignal):Saved{
        require(pin.profile=="E08"&&pin.kind=="integrated")
        val item=receiptRows(File(root(c),delivery.outputId)).single()
        require(item.id==delivery.outputId&&item.profile=="E08"&&item.mime=="application/json"&&item.file=="output-0.json"&&
            item.namespace==pin.namespace&&item.revision==pin.revision&&item.producer==pin.sha&&item.project.orEmpty()==delivery.project.orEmpty())
        delivery.signedIdentification?.let{task->
            val receipt=File(File(root(c),delivery.outputId),"receipt.json")
            require(receipt.isFile&&NexusJournalWire.admitLocal(receipt.length()))
            require(p.same(JSONObject(receipt.readText()).getJSONObject("signedIdentification"),task.receipt()))
        }
        val pages=observations(c,item,signal)
        val primary=checkNotNull(pages.identification)
        val source=NexusIdentificationRetained.source(primary,pages.verified(primary.page,signal).records.getJSONObject(0))
        for(field in listOf("namespace","revision","object","sha256","size","mime"))
            require(NexusReviewStatements.same(source.get(field),original.get(field)))
        signal.throwIfCanceled()
        return item
    }
    /** Return the exact local unissued proposal produced by this invocation. */
    fun savedCreatorProposal(c:Context,pin:NexusPrivateReviewSource.Binding,delivery:Delivery,
                             expected:NexusCreatorRetained.Proof,signal:CancellationSignal):Saved{
        require(pin.profile=="E09"&&pin.kind=="integrated")
        val item=receiptRows(File(root(c),delivery.outputId)).single()
        require(item.id==delivery.outputId&&item.profile=="E09"&&item.mime=="application/json"&&item.file=="output-0.json"&&
            item.namespace==pin.namespace&&item.revision==pin.revision&&item.producer==pin.sha&&item.project.orEmpty()==delivery.project.orEmpty())
        val pages=observations(c,item,signal)
        require(pages.creator==expected&&pages.firstPage==expected.page)
        for(page in 0 until pages.count)pages.verified(page,signal)
        signal.throwIfCanceled()
        return item
    }

    fun retainMask(c:Context,pin:NexusPrivateReviewSource.Binding,mask:JSONObject,provenance:JSONObject,signal:CancellationSignal,project:String?=null){
        require(pin.profile=="E08")
        val tmp=File.createTempFile("foreground-", ".pending", c.cacheDir)
        try{
            val observation=JSONObject().put("type","foreground-localization").put("maskLogits",mask)
                .put("classification",JSONObject.NULL).put("canonicalWrite",false).put("provenance",provenance)
            val bytes=p.utf8(JSONObject().put("schema","nexus.retained-semantic-output/1")
                .put("records",JSONArray().put(observation)).toString())
            require(NexusJournalWire.admitLocal(bytes.size.toLong())&&bytes.size.toLong()<=grant(c,pin))
            tmp.writeBytes(bytes)
            retainStream(c,pin,tmp,p.copy(provenance).put("executable",pin.sha),"json","application/json","Foreground mask · no identification",signal,project=project)
        }finally{tmp.delete()}
    }
    private fun canvasId(pin:NexusPrivateReviewSource.Binding,record:JSONObject):String {
        val work=record.getString("canvasWork")
        val bytes=record.getString("encodedSha256")
        require(pin.kind=="integrated"&&pin.profile in setOf("E01","E02")&&
            record.get("schema")=="nexus.progressive-canvas/6"&&record.getString("revision")==pin.revision&&
            record.getString("executable")==pin.sha&&p.sha.matches(work)&&p.sha.matches(bytes))
        return UUID.nameUUIDFromBytes(p.utf8("${pin.profile}/canvas/${pin.sha}/$work/$bytes")).toString()
    }
    private fun canvasTitle(record:JSONObject)="Canvas ${record.getInt("width")} × ${record.getInt("height")}"
    fun retainCanvas(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,record:JSONObject,signal:CancellationSignal?=null,project:String?=null){
        require(pin.kind=="integrated"&&pin.profile in setOf("E01","E02"))
        val id=if(record.has("canvasWork"))canvasId(pin,record)else UUID.randomUUID().toString()
        retainStream(c,pin,source,record,"png","image/png",canvasTitle(record),signal,id,project)
    }
    private fun canvasCapture(c:Context,pin:NexusPrivateReviewSource.Binding,record:JSONObject,extent:Long,
                              project:String?):Pair<Saved,File>{
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath(pin.profile).appendPath(canvasId(pin,record)).appendPath("output-0.png").build()
        return resolve(c,uri).also{(saved,_)->
            require(saved.sha==record.getString("encodedSha256")&&saved.bytes==extent&&
                saved.namespace==pin.namespace&&saved.producer==pin.sha&&saved.revision==pin.revision&&
                saved.project==project.orEmpty()&&saved.mime=="image/png"){"The produced image receipt changed"}
        }
    }

    /** Return the one PNG just published, not the most recent image in its
     * project. retainCanvas has already checked the complete byte digest. */
    fun retainProgressiveCanvas(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,
                                record:JSONObject,signal:CancellationSignal,project:String?):Saved{
        canvasId(pin,record)
        require(record.optString("productionProject")==project.orEmpty())
        signal.throwIfCanceled()
        val extent=source.length()
        retainCanvas(c,pin,source,record,signal,project)
        val saved=canvasCapture(c,pin,record,extent,project).first
        if(record.has("artworkPlan")||record.optBoolean("artworkCorrection"))runCatching{NexusArtworkLibrary.enqueue(c,saved)}
        return saved
    }

    fun recoverCanvasCapture(c:Context,pin:NexusPrivateReviewSource.Binding,record:JSONObject,extent:Long,
                             canReassemble:Boolean,signal:CancellationSignal,project:String?):Boolean=
        recoverCanvasResult(c,pin,record,extent,canReassemble,signal,project)!=null

    /** Recover only the exact private PNG and receipt. No new visual
     * operation, scene observation or automatic publishing is inferred. */
    fun recoverCanvasResult(c:Context,pin:NexusPrivateReviewSource.Binding,record:JSONObject,extent:Long,
                            canReassemble:Boolean,signal:CancellationSignal,project:String?):Saved?{
        val id=canvasId(pin,record)
        require(extent in 1..streamLimit(pin.profile,"image/png",record)&&
            record.optString("productionProject")==project.orEmpty())
        NexusIntegratedExecutables.retained(c,pin)
        val stage=File(root(c),"pending-$id")
        if(File(stage,"receipt.json").isFile)recover(c,id,signal)
        signal.throwIfCanceled()
        val directory=File(root(c),id)
        val sha=record.getString("encodedSha256")
        if(directory.exists()){
            val meta=File(directory,"receipt.json")
            require(meta.canonicalFile==meta&&meta.isFile&&NexusJournalWire.admitLocal(meta.length()))
            val receipt=JSONObject(meta.readText())
            require(p.same(receipt.getJSONObject("nativeResult"),record))
            val expected=readFiles(receipt,id).single()
            val (saved,file)=canvasCapture(c,pin,record,extent,project)
            require(saved==expected)
            verify(file,saved,signal)
            return saved
        }
        if(!stage.exists())return null
        require(stage.canonicalFile==stage&&stage.isDirectory&&
            stage.list()?.all{it=="output-0.png"||it=="receipt.pending"}==true)
        val target=File(stage,"output-0.png")
        if(target.isFile&&target.length()==extent){
            require(target.canonicalFile==target)
            val saved=Saved(id,pin.profile,canvasTitle(record),"image/png",target.name,extent,sha,0)
            verify(target,saved,signal)
            signal.throwIfCanceled()
            publishStreamReceipt(c,pin,stage,id,target,record,saved.name,saved.mime,sha,project)
            return canvasCapture(c,pin,record,extent,project).first
        }
        require(canReassemble){"The staged Canvas PNG is incomplete. Its window journal was kept."}
        // Only a never-published, incomplete fallback copy can be retired.
        // A mismatching full-sized file above is retained for inspection.
        require(!target.exists()||target.canonicalFile==target&&target.isFile&&target.length()<extent&&target.delete())
        val pending=File(stage,"receipt.pending")
        require(!pending.exists()||pending.canonicalFile==pending&&pending.isFile&&pending.delete())
        require(stage.delete())
        return null
    }
    private fun streamLimit(profile:String,mime:String,record:JSONObject):Long{
        if(profile in setOf("E01","E02")&&mime=="image/png"&&record.optString("schema")=="nexus.progressive-canvas/6"&&record.has("maximumPngBytes")){
            val expected=NexusCanvasCapacity.encoded(record.getInt("width"),record.getInt("height"))
            return p.integer(record,"maximumPngBytes",expected,expected)
        }
        if(profile=="E02"&&mime=="image/png"&&record.optString("schema")=="nexus.stereo-projection/2"&&record.has("maximumPngBytes")){
            val expected=NexusCanvasCapacity.encoded(record.getInt("width"),record.getInt("height"))
            return p.integer(record,"maximumPngBytes",1,expected)
        }
        if(profile=="E03"&&mime=="model/gltf-binary"&&record.optString("schema")=="nexus.rectified-surface/2"&&record.has("maximumGlbBytes")){
            return p.integer(record,"maximumGlbBytes",1,0xffff_ffffL)
        }
        if(profile=="E04"&&mime=="image/apng"&&record.optString("schema")==NexusAnimationTakes.SCHEMA){
            val layout=record.getJSONObject("layout")
            val codec=NexusAnimationFrames(layout.getInt("width"),layout.getInt("height"),record.getInt("frames"),record.getInt("fps"))
            return p.integer(record,"maximumApngBytes",1,minOf(codec.limit,NexusCreatorSpans.STORAGE_LIMIT))
        }
        if(profile=="E07"&&mime=="text/plain"&&record.optString("schema")==NexusWritingSequence.SCHEMA)
            return p.integer(record,"maximumTextBytes",1,NexusCreatorSpans.STORAGE_LIMIT)
        val wave=(profile=="E05"&&record.optString("schema")=="nexus.sound-arrangement/3")||
            (profile=="E06"&&record.optString("schema") in setOf("nexus.vocal-phrases/1",NexusVoiceDialoguePlan.POLICY))
        if(wave&&mime=="audio/wav"&&record.has("maximumWaveBytes"))
            return p.integer(record,"maximumWaveBytes",1L shl 20,1L shl 32)
        return MAX
    }
    private fun audioId(pin:NexusPrivateReviewSource.Binding,record:JSONObject):String{
        val work=record.getString("audioWork")
        val bytes=record.getString("waveSha256")
        val schema=when(pin.profile){"E05"->"nexus.sound-arrangement/3";"E06"->"nexus.vocal-phrases/1";else->error("Not retained native audio")}
        require(pin.kind=="integrated"&&record.getString("schema")==schema&&record.getString("revision")==pin.revision&&
            record.getString("executable")==pin.sha&&p.sha.matches(work)&&p.sha.matches(bytes))
        return UUID.nameUUIDFromBytes(p.utf8("${pin.profile}/audio/${pin.sha}/$work/$bytes")).toString()
    }
    /** A result locator for this exact completed job. Never switch to the
     * newest Sound result or rely on a filename for project authority. */
    internal fun savedAudio(c:Context,pin:NexusPrivateReviewSource.Binding,record:JSONObject,
                            extent:Long,project:String?):Saved{
        val id=audioId(pin,record)
        val directory=File(root(c),id)
        val saved=receiptRows(directory).single()
        require(saved.profile==pin.profile&&saved.namespace==pin.namespace&&saved.revision==pin.revision&&
            saved.producer==pin.sha&&saved.project==project.orEmpty()&&saved.mime=="audio/wav"&&
            saved.file=="output-0.wav"&&saved.bytes==extent&&saved.sha==record.getString("waveSha256"))
        val actual=resolve(c,uri(c,saved))
        require(actual.first==saved)
        if(pin.profile in setOf("E05","E06")&&!record.has("measuredProduction"))runCatching{NexusSoundLibrary.enqueue(c,saved)}
        return saved
    }
    private fun audioTitle(profile:String,record:JSONObject)=when{
        profile!="E05"->"Voice · ${NexusVoiceTimeline.count(record)} phrases"
        record.optString("clock")=="elapsed-sample/1"->"Sound · ${record.getLong("frames").toDouble()/record.getInt("sampleRate")} s"
        else->"Arrangement · ${record.getInt("bars")} bars"
    }

    fun recoverAudioCapture(c:Context,pin:NexusPrivateReviewSource.Binding,record:JSONObject,extent:Long,
                             sourceAvailable:Boolean,signal:CancellationSignal,project:String?,
                             beforePublish:()->Unit={}):Boolean{
        val id=audioId(pin,record)
        if(pin.profile=="E05")NexusSoundRetake.bound(record,pin.sha,pin.revision,project)
        require(extent in 1..streamLimit(pin.profile,"audio/wav",record)&&record.optString("productionProject")==project.orEmpty())
        NexusIntegratedExecutables.retained(c,pin)
        val stage=File(root(c),"pending-$id")
        if(File(stage,"receipt.json").isFile)recover(c,id,signal,beforePublish)
        signal.throwIfCanceled()
        val directory=File(root(c),id)
        val sha=record.getString("waveSha256")
        if(directory.exists()){
            val receipt=File(directory,"receipt.json")
            require(receipt.canonicalFile==receipt&&receipt.isFile&&NexusJournalWire.admitLocal(receipt.length()))
            val row=JSONObject(receipt.readText())
            require(p.same(row.getJSONObject("nativeResult"),record))
            val file=readFiles(row,id).single()
            require(file.file=="output-0.wav"&&file.bytes==extent&&file.sha==sha&&file.namespace==pin.namespace&&
                file.revision==pin.revision&&file.producer==pin.sha&&file.project==project.orEmpty())
            verify(resolve(c,uri(c,file)).second,file,signal)
            return true
        }
        if(!stage.exists())return false
        require(stage.canonicalFile==stage&&stage.isDirectory&&stage.list()?.all{
            it=="output-0.wav"||it=="receipt.pending"
        }==true)
        val wav=File(stage,"output-0.wav")
        if(wav.isFile&&wav.length()==extent){
            require(wav.canonicalFile==wav)
            val file=Saved(id,pin.profile,audioTitle(pin.profile,record),"audio/wav",wav.name,extent,sha,0)
            verify(wav,file,signal)
            signal.throwIfCanceled()
            beforePublish();signal.throwIfCanceled()
            publishStreamReceipt(c,pin,stage,id,wav,record,file.name,file.mime,sha,project)
            return true
        }
        require(sourceAvailable){"The unfinished WAV copy cannot reopen without its exact original."}
        require(!wav.exists()||wav.canonicalFile==wav&&wav.isFile&&wav.length()<extent&&wav.delete())
        val receipt=File(stage,"receipt.pending")
        require(!receipt.exists()||receipt.canonicalFile==receipt&&receipt.isFile&&receipt.delete())
        require(stage.delete())
        return false
    }
    fun retainSound(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,record:JSONObject,signal:CancellationSignal?=null,project:String?=null,
                    beforePublish:()->Unit={}){
        require(pin.kind=="integrated"&&pin.profile=="E05")
        val id=if(record.has("audioWork"))audioId(pin,record)else UUID.randomUUID().toString()
        retainStream(c,pin,source,record,"wav","audio/wav",audioTitle("E05",record),signal,id,project,beforePublish=beforePublish)
    }
    fun retainPhrases(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,record:JSONObject,signal:CancellationSignal,project:String?=null,
                    beforePublish:()->Unit={}){
        require(pin.kind=="integrated"&&pin.profile=="E06"&&record.getString("schema")=="nexus.vocal-phrases/1")
        val id=if(record.has("audioWork"))audioId(pin,record)else UUID.randomUUID().toString()
        retainStream(c,pin,source,record,"wav","audio/wav",audioTitle("E06",record),signal,id,project,beforePublish=beforePublish)
    }
    /** Dialogue is an actual ordered native multi-speaker PCM product, not
     * a fabricated single-speaker phrase timeline or a general mix. */
    fun retainDialogue(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,record:JSONObject,signal:CancellationSignal,
                       project:String?,beforePublish:()->Unit):Saved{
        require(pin.profile=="E06"&&pin.kind=="integrated"&&record.getString("schema")==NexusVoiceDialoguePlan.POLICY&&
            record.getString("revision")==pin.revision&&record.getString("executable")==pin.sha)
        record.optJSONObject("originalScene")?.let{NexusOriginalSceneDialogue.verified(record,it)}
        record.optJSONObject("originalDuet")?.let{NexusOriginalDuet.verified(record,it)}
        val work=record.getString("dialogueWork");val hash=record.getString("waveSha256")
        require(p.sha.matches(work)&&p.sha.matches(hash))
        val id=UUID.nameUUIDFromBytes(p.utf8("E06/dialogue/${pin.sha}/$work/$hash")).toString()
        val directory=File(root(c),id)
        if(!directory.isDirectory&&File(root(c),"pending-$id/receipt.json").isFile)recover(c,id,signal)
        if(!directory.isDirectory)retainStream(c,pin,source,record,"wav","audio/wav","Dialogue · "+record.getInt("speakers")+" speakers",
            signal,id,project,beforePublish=beforePublish)
        val saved=receiptRows(directory).single()
        require(saved.sha==hash&&saved.bytes==NexusSoundWaveContainer.alignedBytes(record.getLong("frames"),record.getInt("channels"))&&
            (!source.exists()||source.length()==saved.bytes)&&saved.producer==pin.sha&&saved.project==project.orEmpty())
        val retained=File(directory,"receipt.json")
        val exact=JSONObject(retained.readText()).getJSONObject("nativeResult")
        require(p.same(p.copy(exact).apply{remove("maximumWaveBytes")},p.copy(record).apply{remove("maximumWaveBytes")}))
        verify(File(directory,saved.file),saved,signal)
        runCatching{NexusSoundLibrary.enqueue(c,saved)}
        return saved
    }
    private fun surfaceOwner(c:Context,pin:NexusPrivateReviewSource.Binding,work:NexusSurfacePublication.Work){
        require(pin.kind=="integrated"&&pin.profile=="E03"&&p.uuid.matches(work.id)&&
            work.namespace==pin.namespace&&work.revision==pin.revision&&work.producer==pin.sha)
        NexusIntegratedExecutables.retained(c,pin)
    }

    private fun surfaceReceipt(directory:File,work:NexusSurfacePublication.Work,maximum:Long):Saved{
        val meta=File(directory,"receipt.json")
        require(directory.canonicalFile==directory&&meta.canonicalFile==meta&&meta.isFile&&NexusJournalWire.admitLocal(meta.length()))
        val row=JSONObject(meta.readText())
        NexusSurfacePublication.receipt(work,row,maximum)
        return readFiles(row,work.id).single()
    }

    /** The stereo observation journal owns this operation's lock. Only a
     * sealed receipt can recover an interrupted publish; a loose GLB can't. */
    fun recoverSurface(c:Context,pin:NexusPrivateReviewSource.Binding,work:NexusSurfacePublication.Work,
                       maximum:Long,signal:CancellationSignal):Saved?{
        signal.throwIfCanceled()
        surfaceOwner(c,pin,work)
        val base=root(c)
        val pending=File(base,"pending-${work.id}")
        val result=File(base,work.id)
        if(!result.exists()&&File(pending,"receipt.json").exists()){
            surfaceReceipt(pending,work,maximum)
            recover(c,work.id,signal)
            require(result.isDirectory){"The completed surface could not be recovered. The original stage was kept."}
        }
        if(!result.exists())return null
        val expected=surfaceReceipt(result,work,maximum)
        val (saved,file)=resolve(c,uri(c,expected))
        require(saved==expected)
        verify(file,saved,signal)
        signal.throwIfCanceled()
        return saved
    }

    fun retainSurface(c:Context,pin:NexusPrivateReviewSource.Binding,work:NexusSurfacePublication.Work,
                      source:File,sourceSha:String,record:JSONObject,maximum:Long,signal:CancellationSignal):Saved{
        surfaceOwner(c,pin,work)
        val limit=NexusSurfacePublication.record(work,record)
        val base=File(c.noBackupFilesDir.canonicalFile,"nexus-stereo/${work.digest}")
        require(p.sha.matches(sourceSha)&&base.canonicalFile==base&&source.parentFile==base&&
            source.canonicalFile==source&&source.name=="surface.glb"&&source.isFile&&
            source.length() in 28..minOf(limit,maximum))
        recoverSurface(c,pin,work,maximum,signal)?.let{return it}
        val pending=File(root(c),"pending-${work.id}")
        if(pending.exists()){
            // A stopped copy has no completed proof. Retire only known,
            // private scratch names after a new exact GLB is ready.
            require(pending.canonicalFile==pending&&pending.isDirectory)
            val pieces=checkNotNull(pending.listFiles())
            require(pieces.all{it.canonicalFile==it&&it.isFile&&it.name in setOf(NexusSurfacePublication.FILE,"receipt.pending")})
            signal.throwIfCanceled()
            require(pieces.all{it.delete()}&&pending.delete()){"Could not retire the incomplete private surface copy."}
        }
        retainStream(c,pin,source,record,"glb",NexusSurfacePublication.MIME,
            "Stereo surface · "+record.getInt("triangles")+" triangles",signal,work.id,work.project,expectedStreamSha=sourceSha)
        return checkNotNull(recoverSurface(c,pin,work,maximum,signal)){"The retained surface receipt could not be reopened."}
    }
    /** Direct immutable lookup. Do not enumerate unrelated results (or expose
     * their private native records) when resolving a project revision. */
    fun sequence(c:Context,pin:NexusPrivateReviewSource.Binding,plan:String):NexusAnimationResult {
        val base=NexusAnimationTakes.base(c,pin)
        val take=NexusAnimationTakes.read(base,plan)
        val id=UUID.nameUUIDFromBytes(p.utf8("E04/"+pin.sha+"/"+plan)).toString()
        val marker=File(base,"published/"+plan)
        require(marker.canonicalFile==marker&&marker.length()==36L&&marker.readText()==id){"Generate or resume the exact revision first"}
        return readSequenceCapture(c,pin,take,plan,id)
    }
    /** Rejoin an exact finished picture receipt if only the final Director
     * locator was lost. No native renderer or automatic publication runs. */
    fun recoverSequenceCapture(c:Context,pin:NexusPrivateReviewSource.Binding,plan:String,
                               signal:CancellationSignal,beforePublish:()->Unit={}):NexusAnimationResult?{
        val base=NexusAnimationTakes.base(c,pin)
        val take=NexusAnimationTakes.read(base,plan)
        val id=UUID.nameUUIDFromBytes(p.utf8("E04/"+pin.sha+"/"+plan)).toString()
        val pending=File(root(c),"pending-$id")
        if(File(pending,"receipt.json").exists())recover(c,id,signal,beforePublish)
        signal.throwIfCanceled()
        if(!File(root(c),id).exists())return null
        return readSequenceCapture(c,pin,take,plan,id).also{verify(it.file,it.saved,signal)}
    }
    /** A process can die before receipt.json exists. Resume only from
     * the authenticated E04 handoff, never from a loose output by name.
     * The owner has re-entered this exact take under the phone lease. */
    fun resumeSequenceCapture(c:Context,pin:NexusPrivateReviewSource.Binding,take:E04Take,
                              seal:NexusAnimationPublication.Seal,signal:CancellationSignal,
                              authorize:(NexusAnimationResult)->Unit,beforePublish:()->Unit={}):String{
        val record=seal.record
        val plan=record.getString("plan")
        val extent=seal.extent
        val sha=record.getString("encodedApngSha256")
        val ceiling=animationGrant(c,pin,take)
        val id=UUID.nameUUIDFromBytes(p.utf8("E04/"+pin.sha+"/"+plan)).toString()
        val base=NexusAnimationTakes.base(c,pin)
        val work=File(base,"work/$plan.apng")
        val stage=File(root(c),"pending-$id")
        val output=File(stage,"output-0.apng")
        val waiting=File(stage,"receipt.pending")
        require(p.sha.matches(plan)&&p.sha.matches(sha)&&plan==p.digest(take.json())&&
            record.getString("executable")==pin.sha&&record.getString("revision")==pin.revision&&
            record.getLong("maximumApngBytes")<=ceiling&&extent in 1..streamLimit("E04","image/apng",record)&&
            !File(root(c),id).exists()&&stage.canonicalFile==stage&&work.canonicalFile==work)
        if(take.cues.isNotEmpty())require(record.getJSONObject("movie").getLong("bytes") in 1..(ceiling-extent))
        if(stage.exists()){
            require(stage.isDirectory&&stage.list()?.all{it=="output-0.apng"||it=="receipt.pending"}==true)
            require(!waiting.exists()||waiting.canonicalFile==waiting&&waiting.isFile&&Os.stat(waiting.path).st_nlink.toLong()==1L)
            require(!output.exists()||output.canonicalFile==output&&output.isFile&&output.length()<=extent)
        }
        val staged=output.isFile&&output.length()==extent
        val source=if(staged)output else work
        require(source.isFile&&source.length()==extent){"The complete Animation picture could not be reopened."}
        val saved=Saved(id,"E04",take.name,"image/apng",output.name,extent,sha,0,
            take.project,pin.namespace,pin.revision,pin.sha)
        verify(source,saved,signal)
        val result=NexusAnimationResult(take,saved,source,record)
        var next=0L
        result.codec.readback(source,result.digest){
            signal.throwIfCanceled()
            val now=android.os.SystemClock.elapsedRealtime()
            if(now>=next){NexusPhoneBudget.ready(c,signal);next=now+750L}
        }
        val anchor=record.getString("identityReference")
        require(p.sha.matches(anchor))
        val identity=File(base,"anchors/"+anchor)
        require(identity.canonicalFile==identity&&identity.isFile&&identity.length()==(record.optJSONObject("nativeLayout")?.let{Math.multiplyExact(Math.multiplyExact(it.getInt("width"),it.getInt("height")),4)}?:result.codec.stride).toLong()&&
            NexusAnimationSequence.sha(identity.readBytes())==identity.name){"The saved Animation appearance changed."}
        authorize(result)
        signal.throwIfCanceled()
        if(staged){
            beforePublish();signal.throwIfCanceled()
            publishStreamReceipt(c,pin,stage,id,output,record,take.name,saved.mime,sha,take.project)
        }else{
            // Only a private partial copy may be retired, and only after
            // verifying the full original and current release authority.
            if(stage.exists()){
                require(!output.exists()||output.length()<extent&&Os.stat(output.path).st_nlink.toLong()==1L&&output.delete())
                require(!waiting.exists()||waiting.delete())
                require(stage.delete())
            }
            require(retainSequence(c,pin,work,take.name,record,signal,beforePublish=beforePublish)==id)
        }
        return id
    }
    private fun readSequenceCapture(c:Context,pin:NexusPrivateReviewSource.Binding,take:E04Take,
                                    plan:String,id:String):NexusAnimationResult{
        val directory=File(root(c),id)
        val meta=File(directory,"receipt.json")
        require(meta.isFile&&meta.canonicalFile==meta&&NexusJournalWire.admitLocal(meta.length()))
        val row=JSONObject(meta.readText())
        require(row.getString("schema")=="nexus.generated-content/1"&&row.getString("id")==id&&
            row.getString("profile")=="E04"&&row.getString("namespace")==pin.namespace&&
            row.getString("revision")==pin.revision&&row.getString("executableSha256")==pin.sha)
        val record=row.getJSONObject("nativeResult")
        require(record.getString("schema")==NexusAnimationTakes.SCHEMA&&record.getString("plan")==plan&&
            record.getString("executable")==pin.sha&&record.getString("revision")==pin.revision&&
            record.getString("project")==take.project&&record.getString("sequence")==take.sequence&&
            record.getInt("frames")==take.check()&&record.getInt("fps")==take.fps&&record.get("exactTiming")==true)
        NexusSignedE04Contract.publication(take,record)
        val saved=readFiles(row,id).single()
        require(saved.project==take.project)
        require(saved.mime=="image/apng"&&saved.file=="output-0.apng"&&p.sha.matches(saved.sha)&&
            saved.bytes in 1..streamLimit("E04",saved.mime,record))
        if(record.has("encodedApngSha256"))require(record.getString("encodedApngSha256")==saved.sha)
        val file=File(directory,saved.file)
        require(file.canonicalFile==file&&file.isFile&&file.length()==saved.bytes)
        return NexusAnimationResult(take,saved,file,record)
    }
    fun retainSequence(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,title:String,
                       record:JSONObject,signal:CancellationSignal,beforePublish:()->Unit={}):String{
        require(pin.kind=="integrated"&&pin.profile=="E04"&&record.getString("schema")==NexusAnimationTakes.SCHEMA)
        require(record.getString("revision")==pin.revision&&record.getString("executable")==pin.sha)
        val plan=record.getString("plan")
        require(p.sha.matches(plan))
        val take=NexusAnimationTakes.read(NexusAnimationTakes.base(c,pin),plan)
        require(record.getLong("maximumApngBytes")<=animationGrant(c,pin,take))
        return retainOrderedStream(c,pin,source,title,record,signal,"apng","image/apng",beforePublish)
    }
    fun retainWriting(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,record:JSONObject,signal:CancellationSignal):String{
        require(pin.kind=="integrated"&&pin.profile=="E07"&&record.getString("schema")==NexusWritingSequence.SCHEMA)
        require(record.getString("revision")==pin.revision&&record.getString("executable")==pin.sha&&
            p.sha.matches(record.getString("plan"))&&record.getLong("maximumTextBytes")<=grant(c,pin))
        val count=record.getJSONArray("sections").length()
        return retainOrderedStream(c,pin,source,"Document · $count sections",record,signal,"txt","text/plain")
    }
    internal fun savedSignedWriting(c:Context,pin:NexusPrivateReviewSource.Binding,record:JSONObject,
                                    signal:CancellationSignal):Saved{
        require(pin.profile=="E07"&&record.getJSONObject("signedTask").get("schema")=="nexus.retained-signed-task/1")
        val plan=record.getString("plan")
        val sha=record.getString("literalSha256")
        require(p.sha.matches(plan)&&p.sha.matches(sha))
        val id=UUID.nameUUIDFromBytes(p.utf8("E07/"+pin.sha+"/"+plan)).toString()
        val stub=Saved(id,"E07","","text/plain","output-0.txt",1,sha,0L)
        val (item,file)=resolve(c,uri(c,stub))
        require(item.sha==sha&&item.project.orEmpty()==record.getString("project")&&item.namespace==pin.namespace&&
            item.revision==pin.revision&&item.producer==pin.sha)
        NexusAnimationWriting.index(record,item)
        verify(file,item,signal)
        return item
    }
    /** Reopen a visible ordered document from its existing signed assembly,
     * without loading the native producer or relying on per-section scratch. */
    fun reopenWritingCapture(c:Context,pin:NexusPrivateReviewSource.Binding,scope:JSONObject,signal:CancellationSignal,
                             sealed:(JSONObject,Long)->Boolean):JSONObject?{
        val plan=scope.getString("plan")
        val project=scope.getString("project")
        require(pin.kind=="integrated"&&pin.profile=="E07"&&scope.getString("schema")==NexusWritingSequence.SCHEMA&&
            scope.getString("revision")==pin.revision&&scope.getString("executable")==pin.sha&&p.sha.matches(plan)&&
            scope.getLong("maximumTextBytes")<=grant(c,pin))
        signal.throwIfCanceled()
        val id=UUID.nameUUIDFromBytes(p.utf8(pin.profile+"/"+pin.sha+"/"+plan)).toString()
        val directory=File(root(c),id)
        require(directory.canonicalFile==directory)
        if(!directory.exists())return null
        val meta=File(directory,"receipt.json")
        require(directory.isDirectory&&meta.canonicalFile==meta&&meta.isFile&&NexusJournalWire.admitLocal(meta.length()))
        val receipt=JSONObject(meta.readText())
        val result=receipt.getJSONObject("nativeResult")
        val artifact=readFiles(receipt,id).single()
        require(artifact.profile=="E07"&&artifact.mime=="text/plain"&&artifact.file=="output-0.txt"&&
            artifact.namespace==pin.namespace&&artifact.revision==pin.revision&&artifact.producer==pin.sha&&
            artifact.project.orEmpty()==project&&artifact.bytes in 1..streamLimit("E07","text/plain",result))
        NexusWritingRetainedCapture.matchScope(scope,result)
        if(!sealed(result,artifact.bytes))return null
        NexusAnimationWriting.index(result,artifact)
        val (resolved,file)=resolve(c,uri(c,artifact))
        require(resolved==artifact)
        verify(file,artifact,signal)
        return result
    }

    /** A signed assembly handoff can finish an interrupted publish without
     * rebuilding or duplicating the document. The caller has already opened
     * the exact section plan and established the current producer authority. */
    fun recoverWritingCapture(c:Context,pin:NexusPrivateReviewSource.Binding,record:JSONObject,
                              extent:Long,signal:CancellationSignal):Boolean{
        require(pin.kind=="integrated"&&pin.profile=="E07"&&record.getString("schema")==NexusWritingSequence.SCHEMA&&
            record.getString("revision")==pin.revision&&record.getString("executable")==pin.sha&&
            p.sha.matches(record.getString("plan"))&&p.sha.matches(record.getString("literalSha256"))&&
            record.getLong("maximumTextBytes")<=grant(c,pin)&&extent in 1..streamLimit("E07","text/plain",record))
        val id=UUID.nameUUIDFromBytes(p.utf8(pin.profile+"/"+pin.sha+"/"+record.getString("plan"))).toString()
        val stage=File(root(c),"pending-$id")
        if(File(stage,"receipt.json").exists())recover(c,id,signal)
        signal.throwIfCanceled()
        val directory=File(root(c),id)
        val title="Document · "+record.getJSONArray("sections").length()+" sections"
        val sha=record.getString("literalSha256")
        if(directory.exists()){
            val meta=File(directory,"receipt.json")
            require(meta.canonicalFile==meta&&meta.isFile&&NexusJournalWire.admitLocal(meta.length()))
            val receipt=JSONObject(meta.readText())
            require(p.same(receipt.getJSONObject("nativeResult"),record))
            val artifact=readFiles(receipt,id).single()
            require(artifact.namespace==pin.namespace&&artifact.producer==pin.sha&&artifact.revision==pin.revision&&
                artifact.sha==sha&&artifact.bytes==extent&&artifact.file=="output-0.txt")
            verify(resolve(c,uri(c,artifact)).second,artifact,signal)
            return true
        }
        val staged=NexusWritingRetainedCapture.fullPayload(stage,extent,sha,signal::throwIfCanceled){
            require(Os.lstat(it.path).st_nlink.toLong()==1L)
        }?:return false
        signal.throwIfCanceled()
        publishStreamReceipt(c,pin,stage,id,staged,record,title,"text/plain",sha,record.getString("project"))
        return true
    }
    private fun publishStreamReceipt(c:Context,pin:NexusPrivateReviewSource.Binding,dir:File,id:String,target:File,
                                     record:JSONObject,title:String,mime:String,sha:String,project:String?){
        val asset=JSONObject().put("name",title).put("mime",mime).put("file",target.name)
            .put("bytes",target.length()).put("sha256",sha)
        val receipt=JSONObject().put("schema","nexus.generated-content/1").put("id",id).put("profile",pin.profile)
            .put("namespace",pin.namespace).put("revision",pin.revision).put("executableSha256",pin.sha)
            .put("project",project.orEmpty()).put("created",System.currentTimeMillis()).put("files",JSONArray().put(asset))
            .put("nativeResult",record).put("qualityAccepted",false).put("knowledgeFile",false)
        val bytes=p.utf8(receipt.toString())
        if(pin.profile in setOf("E05","E06"))require(NexusJournalWire.admitLocal(bytes.size.toLong()))
        else require(NexusJournalWire.admitLocal(bytes.size.toLong()))
        publish(c,dir,id,bytes){if(pin.profile in setOf("E05","E06"))NexusSoundLibrary.markPending(c,receipt)
            if(pin.profile=="E07")NexusWritingLibrary.markPending(c,receipt)}
    }

    private fun retainOrderedStream(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,title:String,record:JSONObject,
                                    signal:CancellationSignal,suffix:String,mime:String,beforePublish:()->Unit={}):String{
        val id=UUID.nameUUIDFromBytes(p.utf8(pin.profile+"/"+pin.sha+"/"+record.getString("plan"))).toString()
        // The owner of this deterministic ID is serialized by the phone
        // reservation. Recover a sealed result, or park only its unsealed
        // private copy. Never replace a visible result or another producer.
        val stage=File(root(c),"pending-"+id)
        if(stage.exists()){
            require(stage.canonicalFile==stage&&stage.isDirectory)
            if(File(stage,"receipt.json").exists())recover(c,id,signal,beforePublish)
            else require(stage.renameTo(File(root(c),"unfinished-"+UUID.randomUUID())))
        }
        val directory=File(root(c),id)
        if(directory.exists()){
            val meta=File(directory,"receipt.json")
            require(meta.canonicalFile==meta&&meta.isFile&&NexusJournalWire.admitLocal(meta.length()))
            val receipt=JSONObject(meta.readText())
            val previous=receipt.getJSONObject("nativeResult")
            val comparable=if(pin.profile=="E04"&&!previous.has("encodedApngSha256"))p.copy(record).apply{remove("encodedApngSha256")}else record
            require(receipt.getString("id")==id&&receipt.getString("namespace")==pin.namespace&&
                receipt.getString("executableSha256")==pin.sha&&p.same(previous,comparable))
            val item=readFiles(receipt,id).single{it.profile==pin.profile&&it.mime==mime}
            if(pin.profile=="E04"&&record.has("encodedApngSha256"))require(item.sha==record.getString("encodedApngSha256"))
            if(pin.profile=="E07")require(item.sha==record.getString("literalSha256"))
            verify(resolve(c,uri(c,item)).second,item,signal)
        }else retainStream(c,pin,source,record,suffix,mime,title,signal,id,project=record.getString("project"),beforePublish=beforePublish)
        return id
    }
    private fun retainStream(c:Context,pin:NexusPrivateReviewSource.Binding,source:File,record:JSONObject,
                             suffix:String,mime:String,title:String,signal:CancellationSignal?=null,
                             id:String=UUID.randomUUID().toString(),project:String?=null,expectedStreamSha:String?=null,
                             beforePublish:()->Unit={}){
        require(record.getString("revision")==pin.revision&&record.getString("executable")==pin.sha)
        if(expectedStreamSha!=null)require(pin.profile=="E03"&&mime==NexusSurfacePublication.MIME&&
            p.sha.matches(expectedStreamSha)&&record.has("surfaceWork"))
        NexusIntegratedExecutables.retained(c,pin)
        require(p.uuid.matches(id))
        val dir=File(root(c),"pending-$id")
        require(dir.mkdir())
        try{
            val target=File(dir,"output-0.$suffix")
            val digest=MessageDigest.getInstance("SHA-256")
            val maximum=streamLimit(pin.profile,mime,record)
            val extent=source.length()
            require(extent in 1..maximum)
            val isWriting=pin.profile=="E07"&&record.optString("schema")==NexusWritingSequence.SCHEMA
            val isCanvas=pin.profile in setOf("E01","E02")&&mime=="image/png"&&
                record.optString("schema")=="nexus.progressive-canvas/6"&&record.has("encodedSha256")
            val stereo=if(pin.profile=="E02"&&mime=="image/png"&&record.optString("schema")=="nexus.stereo-projection/2"){
                val proof=record.getJSONObject("progressivePng")
                val sha=proof.getString("encodedSha256")
                NexusCanvasPngProof.verify(proof,record.getInt("width"),record.getInt("height"),
                    record.getString("rgbaSha256"),sha,extent)
                sha
            }else null
            val isAudio=pin.profile in setOf("E05","E06")&&mime=="audio/wav"&&record.has("audioWork")
            val isDialogue=pin.profile=="E06"&&mime=="audio/wav"&&record.optString("schema")==NexusVoiceDialoguePlan.POLICY
            val isAnimation=pin.profile=="E04"&&mime=="image/apng"&&record.optString("schema")==NexusAnimationTakes.SCHEMA&&
                record.optString("encodedApngSha256").let{p.sha.matches(it)}
            val adopted=if(isWriting||isCanvas){
                val base=if(isWriting)
                    File(c.noBackupFilesDir.canonicalFile,"writing-"+p.digest(pin.sha+"/"+record.getString("project")))
                else {
                    val work=record.getString("canvasWork")
                    require(p.sha.matches(work)&&p.sha.matches(record.getString("encodedSha256")))
                    File(c.noBackupFilesDir.canonicalFile,"nexus-canvas/$work")
                }
                val exactName=if(isWriting)source.name.startsWith("document-")&&source.name.endsWith(".tmp")
                    else source.name=="output.png"
                require(base.canonicalFile==base&&source.parentFile==base&&source.canonicalFile==source&&source.isFile&&
                    exactName&&!target.exists()){"Only the exact private staged output can be moved into Library"}
                signal?.throwIfCanceled()
                room(dir,65536L)
                val old=Os.stat(source.path)
                try{
                    java.nio.file.Files.move(source.toPath(),target.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                    val actual=Os.stat(target.path)
                    require(actual.st_dev==old.st_dev&&actual.st_ino==old.st_ino&&actual.st_size==extent)
                    sync(base)
                    true
                }catch(_:java.nio.file.AtomicMoveNotSupportedException){
                    require(source.isFile&&!target.exists())
                    false
                }
            }else if(isAudio||isAnimation||isDialogue){
                val base:File
                val name:String
                if(isAudio){
                    audioId(pin,record)
                    val expected=NexusAudioPublication.stage(c,pin,record,project)
                    base=checkNotNull(expected.parentFile)
                    name=expected.name
                }else if(isDialogue){
                    val work=record.getString("dialogueWork");require(p.sha.matches(work))
                    base=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-dialogue/$work")
                    name="dialogue.wav"
                }else{
                    val plan=record.getString("plan");require(p.sha.matches(plan))
                    base=File(c.noBackupFilesDir.canonicalFile,"nexus-animation/"+pin.sha+"/work")
                    name=plan+".apng"
                }
                require(base.canonicalFile==base&&source.parentFile==base&&source.canonicalFile==source&&source.isFile&&source.name==name)
                signal?.throwIfCanceled()
                room(dir,65536L)
                val original=Os.stat(source.path)
                val linked=try{
                    java.nio.file.Files.createLink(target.toPath(),source.toPath())
                    true
                }catch(_:UnsupportedOperationException){false}
                catch(_:IOException){false}
                if(linked){
                    val actual=Os.stat(target.path)
                    require(actual.st_dev==original.st_dev&&actual.st_ino==original.st_ino&&actual.st_size==extent)
                }else require(source.isFile&&!target.exists())
                linked
            }else false
            if(adopted){
                // Verify the same inode after adoption. On any failure the
                // checked producer evidence remains available for recovery.
                target.inputStream().use{input->
                    val buf=ByteArray(131072)
                    var checked=0L
                    while(checked<extent){
                        signal?.throwIfCanceled()
                        val n=input.read(buf,0,minOf(buf.size.toLong(),extent-checked).toInt())
                        require(n>0)
                        digest.update(buf,0,n)
                        checked+=n
                    }
                    require(input.read()==-1)
                }
            }else{
                room(dir,extent)
                target.outputStream().use{out->
                    source.inputStream().use{input->
                        val buf=ByteArray(131072)
                        var copied=0L
                        while(true){
                            signal?.throwIfCanceled()
                            val n=input.read(buf)
                            if(n<0)break
                            if(copied%(4L shl 20)<n)room(dir,extent-copied)
                            copied+=n
                            require(copied<=extent)
                            digest.update(buf,0,n);out.write(buf,0,n)
                        }
                    }
                    out.fd.sync()
                }
            }
            val sha=p.hex(digest.digest())
            require(target.length()==extent&&(adopted||source.length()==extent))
            if(isWriting)require(sha==record.getString("literalSha256")){"A Writing section changed during retention"}
            if(isCanvas)require(sha==record.getString("encodedSha256")){"The completed PNG changed during retention"}
            if(stereo!=null)require(sha==stereo){"The calibrated view changed after its pixels were measured."}
            if(pin.profile=="E06"&&record.optString("schema")==NexusVoiceDialoguePlan.POLICY)require(sha==record.getString("waveSha256")){"The exact dialogue PCM changed during retention"}
            if(isAudio)require(sha==record.getString("waveSha256")){"The exact completed WAV changed during retention"}
            if(isAnimation)require(sha==record.getString("encodedApngSha256")){"The exact completed APNG changed during retention"}
            if(expectedStreamSha!=null)require(sha==expectedStreamSha){"The exact completed GLB changed during retention"}
            signal?.throwIfCanceled()
            beforePublish();signal?.throwIfCanceled()
            publishStreamReceipt(c,pin,dir,id,target,record,title,mime,sha,project)
        }finally{if(dir.exists()&&!File(dir,"receipt.json").exists())dir.deleteRecursively()}
    }
    /** Receipt bytes are the sole authority for project membership and
     * producer identity. Never adopt the currently selected project at read
     * time or infer it from untrusted operator output. Legacy files without
     * an attribution stay explicitly unassigned. */
    private fun readFiles(row:JSONObject,id:String):List<Saved>{
        require(p.uuid.matches(id)&&row.getString("schema")=="nexus.generated-content/1"&&row.getString("id")==id)
        val profile=row.getString("profile")
        val namespace=row.getString("namespace")
        val revision=row.getString("revision")
        val producer=row.getString("executableSha256")
        require(profile in NexusIntegratedExecutables.profiles&&namespace.isNotBlank()&&p.sha.matches(revision)&&p.sha.matches(producer))
        val created=row.getLong("created")
        val project=if(row.has("project"))row.getString("project") else if(profile=="E04"){
            // Older director releases used a deterministic producer/plan
            // identity. Never take the project of an arbitrary E04 response.
            val native=row.optJSONObject("nativeResult")
            val plan=native?.optString("plan").orEmpty()
            if(native!=null&&native.optString("schema")==NexusAnimationTakes.SCHEMA&&
                p.sha.matches(plan)&&UUID.nameUUIDFromBytes(p.utf8("E04/"+producer+"/"+plan)).toString()==id)
                native.getString("project") else null
        }else null
        val files=row.getJSONArray("files")
        require(files.length()>0)
        val seen=hashSetOf<String>()
        return (0 until files.length()).map{index->
            val f=files.getJSONObject(index)
            val file=f.getString("file")
            val bytes=f.getLong("bytes")
            val sha=f.getString("sha256")
            require(file.matches(Regex("output-[0-9]+[.](png|apng|wav|flac|glb|txt|json)"))&&
                seen.add(file)&&bytes>0&&p.sha.matches(sha))
            Saved(id,profile,f.getString("name"),f.getString("mime"),file,bytes,sha,created,
                project,namespace,revision,producer)
        }
    }
    internal fun receiptRows(directory:File):List<Saved>{
        val receipt=File(directory,"receipt.json")
        require(directory.canonicalFile==directory&&directory.isDirectory&&receipt.canonicalFile==receipt&&
            receipt.isFile&&NexusJournalWire.admitLocal(receipt.length()))
        // Observe the actual immutable receipt, not a second pathname open
        // after checking its extent. This also prevents a changed receipt
        // from qualifying a descriptor with an older metadata snapshot.
        val raw=Os.open(receipt.path,OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or
            OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC,0)
        val fd=try{android.os.ParcelFileDescriptor.dup(raw)}finally{Os.close(raw)}
        val body=fd.use{held->
            val before=NexusPrivateFileStamp(Os.fstat(held.fileDescriptor))
            require(OsConstants.S_ISREG(before.mode)&&before.bytes>0&&
                NexusJournalWire.admitLocal(before.bytes)&&
                before==NexusPrivateFileStamp(Os.lstat(receipt.path))){"Retained generated receipt changed"}
            val bytes=ByteArray(Math.toIntExact(before.bytes))
            android.os.ParcelFileDescriptor.AutoCloseInputStream(android.os.ParcelFileDescriptor.dup(held.fileDescriptor)).use{input->
                java.io.DataInputStream(input).readFully(bytes)
                require(input.read()==-1){"Retained generated receipt extent changed"}
            }
            require(before==NexusPrivateFileStamp(Os.fstat(held.fileDescriptor))&&
                before==NexusPrivateFileStamp(Os.lstat(receipt.path))){"Retained generated receipt changed"}
            bytes
        }
        return readFiles(JSONObject(body.toString(Charsets.UTF_8)),directory.name)
    }
    internal fun observationReceipt(c:Context,id:String):ByteArray?{
        require(p.uuid.matches(id))
        val dir=File(root(c),id);val receipt=File(dir,"receipt.json")
        if(dir.canonicalFile!=dir||receipt.canonicalFile!=receipt||!receipt.isFile||
            !NexusJournalWire.admitLocal(receipt.length()))return null
        return receipt.readBytes()
    }
    internal fun evolutionReceipt(c:Context,id:String,sha:String,signal:CancellationSignal):JSONObject{
        require(p.uuid.matches(id)&&p.sha.matches(sha))
        val directory=File(root(c),id);val receipt=File(directory,"receipt.json")
        require(directory.canonicalFile==directory&&receipt.canonicalFile==receipt&&receipt.isFile&&NexusJournalWire.admitLocal(receipt.length()))
        val raw=receipt.readBytes()
        require(p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))==sha){"Production observation changed"}
        val row=JSONObject(raw.toString(Charsets.UTF_8));require(row.getString("id")==id)
        for(saved in readFiles(row,id)){
            signal.throwIfCanceled()
            verify(File(directory,saved.file),saved,signal)
        }
        // Verify the exact producer edition is still an authorized retained
        // source, not a local string claiming to have run a model.
        val producer=NexusIntegratedExecutables.retainedBinding(c,row.getString("profile"),row.getString("executableSha256"))
        require(producer.namespace==row.getString("namespace")&&producer.revision==row.getString("revision"))
        return row
    }
    internal fun visitReceipts(c:Context,visit:(File)->Unit){
        java.nio.file.Files.newDirectoryStream(root(c).toPath()).use{dirs->
            for(path in dirs){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                val dir=path.toFile()
                if(p.uuid.matches(dir.name))visit(dir)
            }
        }
    }
    fun recover(c:Context)=recover(c,null)
    private fun recover(c:Context,only:String?,signal:CancellationSignal?=null,beforePublish:()->Unit={}){
        val base=root(c)
        fun candidate(directory:File){
            val id=directory.name.removePrefix("pending-")
            signal?.throwIfCanceled()
            if(!p.uuid.matches(id)||directory.canonicalFile!=directory||!directory.isDirectory)return
            runCatching{
                val receipt=File(directory,"receipt.json")
                require(receipt.isFile&&receipt.canonicalFile==receipt&&NexusJournalWire.admitLocal(receipt.length()))
                val row=JSONObject(receipt.readText())
                require(row.getString("schema")=="nexus.generated-content/1"&&row.getString("id")==id&&
                    row.getString("profile") in NexusIntegratedExecutables.profiles)
                val files=row.getJSONArray("files");require(files.length()>0)
                val native=row.optJSONObject("nativeResult")
                if(row.getString("profile")=="E03"&&native?.has("surfaceWork")==true){
                    val pin=NexusIntegratedExecutables.retainedBinding(c,"E03",row.getString("executableSha256"))
                    val work=NexusSurfacePublication.workFromCompleted(pin.namespace,pin.revision,pin.sha,row.getString("project"),native)
                    require(work.id==id)
                    NexusSurfacePublication.receipt(work,row,0xffff_ffffL)
                }
                val retained=if(row.has("retention"))row.getJSONObject("retention")else null
                val maximum=if(retained!=null){
                    require(retained.getString("schema")=="nexus.edition-output/1")
                    val pin=NexusIntegratedExecutables.retainedBinding(c,row.getString("profile"),row.getString("executableSha256"))
                    require(pin.namespace==row.getString("namespace")&&pin.revision==row.getString("revision"))
                    val approved=grant(c,pin)
                    val knowledge=if(retained.has("knowledgeBytes"))p.integer(retained,"knowledgeBytes",0,approved)else 0L
                    require(knowledge==0L||pin.profile=="E09")
                    p.integer(retained,"maximum",1,approved-knowledge)
                }else if(files.length()==1)streamLimit(row.getString("profile"),files.getJSONObject(0).getString("mime"),
                    row.optJSONObject("nativeResult")?:JSONObject())else MAX
                var left=maximum
                for(i in 0 until files.length()){
                    val f=files.getJSONObject(i);val name=f.getString("file")
                    require(name.matches(Regex("output-[0-9]+\\.(png|apng|wav|flac|glb|txt|json)")))
                    val item=Saved(id,row.getString("profile"),f.getString("name"),f.getString("mime"),name,
                        f.getLong("bytes"),f.getString("sha256"),row.getLong("created"))
                    require(item.bytes in 1..left);left-=item.bytes
                    val original=File(directory,name);require(original.canonicalFile==original)
                    verify(original,item,signal)
                }
                row.optJSONObject("geometryNativeState")?.let{state->
                    require(row.getString("profile")=="E03"&&native?.has("geometryStudio")==true)
                    val exact=verifyGeometryState(directory,row,state,signal)
                    require(exact.bytes in 1..left);left-=exact.bytes
                }
                signal?.throwIfCanceled()
                if(retained!=null)require(p.integer(retained,"written",1,maximum)==maximum-left)
                sync(directory)
                beforePublish();signal?.throwIfCanceled()
                if(row.optString("profile") in setOf("E05","E06"))NexusSoundLibrary.markPending(c,row)
                if(row.optString("profile")=="E07")NexusWritingLibrary.markPending(c,row)
                val target=File(base,id)
                NexusKnowledgeObservationQueue.prepare(c,id,receipt.readBytes())
                require(!target.exists()&&directory.renameTo(target));sync(base)
                NexusResultIndex.published(c){receiptRows(target).map(NexusResultIndex::media)}
                runCatching{NexusKnowledgeObservationQueue.enqueue(c,id,File(target,"receipt.json").readBytes())}
            }.onFailure{failure->
                if(failure is android.os.OperationCanceledException)throw failure
            }
        }
        if(only!=null){
            require(p.uuid.matches(only))
            candidate(File(base,"pending-$only"))
        }else java.nio.file.Files.newDirectoryStream(base.toPath(),"pending-*").use{rows->
            for(row in rows){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                candidate(row.toFile())
            }
        }
    }
    /** Reopen this job's own committed model before attempting any new
     * numerical work. A sealed pending receipt is never discarded. The
     * caller holds the exact durable job lock before cleaning an unfinished
     * private staging directory. */
    internal fun recoverGeometry(c:Context,id:String,signal:CancellationSignal):Saved?{
        require(p.uuid.matches(id));signal.throwIfCanceled()
        val base=root(c);val destination=File(base,id);val pending=File(base,"pending-$id")
        require(destination.canonicalFile==destination&&pending.canonicalFile==pending)
        if(!destination.exists()&&pending.exists()){
            if(File(pending,"receipt.json").exists()){
                recover(c,id,signal)
                require(destination.isDirectory){"The retained Geometry receipt needs recovery; no model was regenerated"}
            }else{
                require(pending.isDirectory&&pending.deleteRecursively()){"Incomplete Geometry staging could not be recovered"}
            }
        }
        if(!destination.exists())return null
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath("E03").appendPath(id).appendPath(NexusGeometryRetained.FILE).build()
        return resolve(c,uri).let{(saved,file)->verify(file,saved,signal);geometryState(c,saved,signal);saved}
    }
    fun uri(c:Context,saved:Saved)=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
        .appendPath(saved.profile).appendPath(saved.id).appendPath(saved.file).build()
    fun metadata(c:Context,uri:Uri):Saved{
        require(uri.scheme=="content"&&uri.authority==c.packageName+".generated-content"&&uri.pathSegments.size==3)
        val (profile,id,name)=uri.pathSegments
        require(p.uuid.matches(id)&&name.matches(Regex("output-[0-9]+\\.(png|apng|wav|flac|glb|txt|json)")))
        val directory=File(root(c),id)
        val saved=receiptRows(directory).single{it.profile==profile&&it.file==name}
        require(NexusIntegratedResults.uri(c,saved)==uri){"Expected the exact generated-content locator"}
        return saved
    }
    /** A local pathname is not a byte-acquisition lease. Existing native
     * consumers still require it; descriptor consumers use the separately
     * verified acquisition below instead. Metadata may outlive local bytes. */
    internal fun expectedLocalPath(c:Context,saved:Saved):File{
        require(metadata(c,uri(c,saved))==saved){"The generated content receipt changed"}
        // The immutable receipt has validated its directory. Do not follow
        // the last path component: lstat must distinguish a missing output
        // from a broken symlink or any other invalid local master.
        return File(File(root(c),saved.id),saved.file)
    }
    internal fun localFile(c:Context,saved:Saved):File{
        expectedLocalPath(c,saved)
        return selectedLocalFile(c,saved)
    }
    private fun selectedLocalFile(c:Context,saved:Saved):File{
        val file=File(File(root(c),saved.id),saved.file)
        require(file.canonicalFile==file&&file.isFile&&file.length()==saved.bytes)
        return file
    }
    fun resolve(c:Context,uri:Uri):Pair<Saved,File>{
        val saved=metadata(c,uri)
        return saved to selectedLocalFile(c,saved)
    }
    private fun verifyGeometryState(directory:File,receipt:JSONObject,state:JSONObject,signal:CancellationSignal?):Saved{
        require(state.getString("file")=="geometry-state.json"&&state.getString("mime")=="application/json")
        val item=Saved(receipt.getString("id"),"E03",state.getString("name"),state.getString("mime"),
            state.getString("file"),state.getLong("bytes"),state.getString("sha256"),receipt.getLong("created"))
        val file=File(directory,item.file)
        require(file.canonicalFile==file&&file.isFile&&item.bytes>0&&p.sha.matches(item.sha))
        verify(file,item,signal)
        return item
    }
    internal fun geometryState(c:Context,saved:Saved,signal:CancellationSignal):File{
        require(saved.profile=="E03")
        val (exact,file)=resolve(c,uri(c,saved))
        require(exact==saved)
        val receipt=JSONObject(File(file.parentFile,"receipt.json").readText())
        val state=verifyGeometryState(file.parentFile,receipt,receipt.getJSONObject("geometryNativeState"),signal)
        return File(file.parentFile,state.file)
    }
    fun verify(file:File,saved:Saved,signal:CancellationSignal?=null){
        val hash=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val block=ByteArray(65536);var count:Int;var bytes=0L
            while(input.read(block).also{count=it}>=0){signal?.throwIfCanceled();hash.update(block,0,count);bytes+=count}
            require(bytes==saved.bytes&&p.hex(hash.digest())==saved.sha){"Retained generated content changed"}
        }
    }
}

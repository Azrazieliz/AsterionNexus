package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.graphics.BitmapFactory
import com.asterion.art.creation.DurableWorkspace
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Authenticated native K02 task result -> actual retained raster -> unnamed
 * authored K01. Source constraints alone can never create a Character. */
internal object NexusMethodologyCharacterRetention {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.methodology-character-raster/1"
    private fun pending(c:Context)=File(c.noBackupFilesDir.canonicalFile,"methodology-character-pending").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun marker(c:Context,work:String)=File(pending(c),work).also{require(p.uuid.matches(work)&&it.canonicalFile==it)}
    @Synchronized fun recover(c:Context,signal:CancellationSignal){
        java.nio.file.Files.newDirectoryStream(pending(c).toPath()).use{entries->
            for(entry in entries){
                signal.throwIfCanceled()
                val work=entry.fileName.toString()
                if(!p.uuid.matches(work))continue
                try{
                    if(receipt(c,work,signal)==null)continue
                    NexusOriginalCharacterDesign.offer(c,work,true)
                    val mark=marker(c,work);require(mark.delete()||!mark.exists())
                }catch(e:Exception){signal.throwIfCanceled()}
            }
        }
    }

    fun eligible(method:NexusPrivateReviewSource.Binding)=method.profile=="K02"&&method.kind=="knowledge"

    /** The signed file, not its name, bundled namespace or caller-supplied
     * result, supplies the retention authority. This supports a later
     * compatible independently authored K02 without a host title table. */
    internal fun originalBoardPolicy(output:JSONObject?):Boolean{
        val retention=output?.optJSONObject("retention")?:return false
        return output.optString("kind")=="integrated-character-board"&&
            output.optInt("boardsPerIndividual",0)==1&&retention.optString("profile")=="K01"&&
            retention.optString("classification")=="Original"
    }
    internal fun boardClassification(output:JSONObject?):String?{
        val value=output?:return null
        val retention=value.optJSONObject("retention")?:return null
        if(value.optString("kind").isBlank()||value.optInt("boardsPerIndividual")!=1)return null
        val profile=retention.optString("profile")
        return retention.optString("classification").takeIf{
            (profile=="K01"&&it in setOf("Original","Derivative"))||(profile=="Gallery"&&it=="VisualAsset")
        }
    }
    private fun signedOutput(c:Context,method:NexusPrivateReviewSource.Binding,native:NativePackage):JSONObject?{
        if(!eligible(method))return null
        val row=NexusKnowledgeFiles.metadata(c,method)
        val manifest=row.getString("manifestChunk")
        fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
            .put("namespace",method.namespace).put("revision",method.revision)
        val metadata=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",manifest).toString()))
        require(metadata.getBoolean("complete")&&metadata.getString("namespace")==method.namespace&&
            metadata.getString("revision")==method.revision&&metadata.getString("profile")=="K02"&&metadata.getString("manifestChunk")==manifest)
        val root=metadata.getJSONObject("exports").optJSONObject("asterion.profile")?.getString("object")?:return null
        val result=JSONObject(native.request(query("get").put("kind","objects").put("id",root)
            .put("pointer","/payload/data/methodology/taskContext/output").put("limit",1).toString()))
        val records=result.getJSONArray("records")
        require(result.getBoolean("complete")&&records.length()==1&&records.getJSONObject(0).getString("id")==root)
        val record=records.getJSONObject(0)
        val declaration=record.optJSONObject("value")
        return declaration?.takeIf{record.getBoolean("present")&&boardClassification(it)!=null}
    }
    internal fun supported(c:Context,method:NexusPrivateReviewSource.Binding,native:NativePackage):Boolean=
        signedOutput(c,method,native)!=null

    private fun producer(c:Context,namespace:String,revision:String):NexusPrivateReviewSource.Binding{
        for(profile in listOf("E01","E02")){
            var offset=0
            do{
                val (items,more)=NexusIntegratedExecutables.portableRevisions(c,profile,offset,32)
                items.singleOrNull{it.namespace==namespace&&it.revision==revision}?.let{return it}
                offset=Math.addExact(offset,32)
            }while(more)
        }
        error("The exact authorized artwork producer revision is unavailable.")
    }

    @Synchronized fun accept(c:Context,method:NexusPrivateReviewSource.Binding,project:String?,native:NativePackage,raw:String,signal:CancellationSignal):Boolean{
        val policy=signedOutput(c,method,native)?:return false
        val classification=checkNotNull(boardClassification(policy))
        val legacyOriginal=originalBoardPolicy(policy)
        // This is invoked only on the native-owned result of a completed
        // derivativeTask result call. Its nested production handles carry
        // native receipt and retention proof, not owner-supplied JSON.
        val result=JSONObject(raw)
        val candidates=result.getJSONArray("methodologyCandidates")
        val outputs=result.getJSONArray("outputs")
        require(candidates.length()>0){"The completed methodology task contains no actual individuals."}
        val checkpoint=result.getJSONObject("taskCheckpoint")
        require(result.getString("namespace")==method.namespace&&result.getString("revision")==method.revision&&
            result.getString("state")=="constructed-native-population"&&candidates.length()==outputs.length())
        val workspace=DurableWorkspace(File(c.filesDir,"art-reconstruction-v1"))
        val task=checkpoint.getString("task")
        val runKey=p.digest(JSONObject().put("method",method.sha).put("task",task).put("checkpoint",checkpoint.getString("checkpoint")))
        val actualProject=project?.takeIf{it.isNotBlank()}?.also{require(workspace.projects().any{row->row.id==it})}
            ?:run{
                val title=if(legacyOriginal)"Original Character creation · "+runKey
                    else "Methodology result · "+runKey
                workspace.projects().singleOrNull{it.name==title}?.id?:workspace.createProject(title).id
            }
        require(p.uuid.matches(actualProject))
        var failure:Exception?=null
        for(i in 0 until candidates.length()){
            signal.throwIfCanceled()
            try{
                val candidate=candidates.getJSONObject(i)
                val index=candidate.getInt("index")
                require(candidate.getString("task")==task&&candidate.getString("checkpoint")==checkpoint.getString("checkpoint")&&
                    candidate.getLong("stage")==checkpoint.getLong("stage")&&candidate.getString("namespace")==method.namespace&&
                    candidate.getString("revision")==method.revision&&candidate.getString("state")=="retained-native-candidate")
                val actual=(0 until outputs.length()).map{outputs.getJSONObject(it)}.single{it.getInt("index")==index}.getJSONObject("production")
                val owner=candidate.getJSONObject("producer")
                val pin=producer(c,owner.getString("namespace"),owner.getString("revision"))
                require(actual.getString("namespace")==pin.namespace&&actual.getString("revision")==pin.revision&&actual.has("invocation"))
                val artifacts=actual.getJSONArray("artifacts")
                val images=(0 until artifacts.length()).map{artifacts.getJSONObject(it)}.filter{it.optString("mime")=="image/png"}
                // A design is one actual image board per individual. Never
                // select an arbitrary image from a multi-output construction.
                require(images.size==1){"The individual does not expose one actual PNG board."}
                val artifact=images.single()
                require(artifact.getString("namespace")==pin.namespace&&artifact.getString("revision")==pin.revision&&
                    p.sha.matches(artifact.getString("sha256"))&&artifact.getLong("size")>0L)
                val intent=JSONObject().put("schema",SCHEMA).put("methodology",method.namespace).put("methodologyRevision",method.revision)
                    .put("methodologySha",method.sha).put("selection",candidate).put("checkpoint",checkpoint)
                    .put("producer",pin.sha).put("producerNamespace",pin.namespace).put("producerRevision",pin.revision)
                    .put("artifact",artifact).put("nativeInvocation",actual.get("invocation")).put("project",actualProject)
                    .put("independentlyVerifiedThreeView",false).put("independentlyVerifiedIdentity",false)
                if(!legacyOriginal){
                    // The native verified population carries the actual
                    // method-owned construction and source observations.
                    // Never infer a parent from a display name or preview.
                    val population=result.getJSONArray("population")
                    val member=(0 until population.length()).map{population.getJSONObject(it)}.single{it.getInt("index")==index}
                    val construction=member.getJSONObject("native")
                    require(p.same(construction.getJSONObject("output"),policy))
                    intent.put("outputPolicy",p.copy(policy))
                        .put("sourceEvidence",p.copy(construction.optJSONObject("sourceEvidence")?:JSONObject()))
                }
                val generation=p.copy(intent).put("digest",p.digest(intent))
                val work=UUID.nameUUIDFromBytes(p.utf8(generation.getString("digest"))).toString()
                val delivery=NexusIntegratedResults.Delivery(pin,actualProject,outputId=work,ordinaryGeneration=generation)
                val output=JSONObject().put("artifacts",JSONArray().put(artifact)).put("namespace",pin.namespace)
                    .put("revision",pin.revision).put("methodologyCharacterIntent",intent)
                NexusMethodologyCharacterReplay.planned(c,method,project,task,index,work,intent)
                val derivesOne=classification=="Derivative"&&NexusMethodologyDerivative.primary(intent)!=null
                val issuesCharacter=classification=="Original"||derivesOne
                val mark=if(issuesCharacter)marker(c,work).also{require(it.exists()||it.createNewFile())}else null
                NexusIntegratedResults.retain(c,pin,native,output.toString(),signal,delivery)
                checkNotNull(retained(c,work,signal))
                if(issuesCharacter){
                    checkNotNull(receipt(c,work,signal))
                    NexusOriginalCharacterDesign.offer(c,work,true)
                    checkNotNull(mark).let{require(it.delete()||!it.exists())}
                }
            }catch(e:Exception){signal.throwIfCanceled();failure=e}
        }
        failure?.let{throw it}
        NexusMethodologyCharacterReplay.settled(c,method,project,task,candidates.length())
        return true
    }

    /** Reopen exact committed raster and receipt on the existing durable
     * Original K01 worker; a private identity locator is not a name. */
    private data class Retained(val saved:NexusIntegratedResults.Saved,val intent:JSONObject,val receiptSha:String)
    private fun retained(c:Context,work:String,signal:CancellationSignal):Retained?{
        if(!p.uuid.matches(work))return null
        val resolutions=listOf("E01","E02").mapNotNull{profile->
            val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
                .appendPath(profile).appendPath(work).appendPath("output-0.png").build()
            runCatching{NexusIntegratedResults.resolve(c,uri)}.getOrNull()
        }.distinct()
        val resolved=resolutions.singleOrNull()?:return null
        val (saved,file)=resolved
        val receiptFile=File(file.parentFile,"receipt.json")
        require(receiptFile.canonicalFile==receiptFile&&NexusJournalWire.admitLocal(receiptFile.length()))
        val receiptSha=p.hex(MessageDigest.getInstance("SHA-256").digest(receiptFile.readBytes()))
        val committed=NexusIntegratedResults.evolutionReceipt(c,work,receiptSha,signal)
        val intent=committed.optJSONObject("nativeResult")?.optJSONObject("methodologyCharacterIntent")?:return null
        require(intent.getString("schema")==SCHEMA&&intent.getString("producer")==saved.producer&&
            intent.getString("producerNamespace")==saved.namespace&&intent.getString("producerRevision")==saved.revision&&
            intent.getJSONObject("artifact").getString("sha256")==saved.sha&&
            intent.getJSONObject("artifact").getLong("size")==saved.bytes&&saved.mime=="image/png")
        val generation=committed.getJSONObject("ordinaryGeneration")
        require(generation.getString("digest")==p.digest(intent)&&work==UUID.nameUUIDFromBytes(p.utf8(generation.getString("digest"))).toString())
        val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.path,options)
        require(options.outWidth>0&&options.outHeight>0&&options.outMimeType=="image/png")
        // Reopening first reads a small actual decoded sample, not just PNG
        // framing. Direct Reference Creator will independently decode original.
        val scale=BitmapFactory.Options().apply{inSampleSize=highestSample(options.outWidth,options.outHeight)}
        val sample=checkNotNull(BitmapFactory.decodeFile(file.path,scale))
        try{require(sample.width>0&&sample.height>0)}finally{sample.recycle()}
        return Retained(saved,intent,receiptSha)
    }
    fun receipt(c:Context,work:String,signal:CancellationSignal):JSONObject?{
        val verified=retained(c,work,signal)?:return null
        val saved=verified.saved;val intent=verified.intent;val receiptSha=verified.receiptSha
        val policy=intent.optJSONObject("outputPolicy")
        val classification=if(policy==null)"Original" else boardClassification(policy)?:return null
        if(classification=="VisualAsset")return null
        if(classification=="Derivative")return NexusMethodologyDerivative.proof(work,saved,intent,receiptSha)
        val project=intent.getString("project")
        val identity="Unnamed original "+work
        val scope="authored-original-methodology-character"
        return JSONObject().put("schema","nexus.original-character-design/1").put("work",work)
            .put("project",project).put("identity",identity).put("scope",scope)
            .put("identityKey",p.digest(JSONObject().put("project",project).put("identity",identity).put("scope",scope)))
            .put("originKind","explicit-methodology-character-creation").put("originWork",work)
            .put("originIntentSha",p.digest(intent)).put("designRole","primary").put("unnamedOriginal",true)
            .put("designInstruction","Preserve the actual independently authored unnamed character design from the retained image. No name or fictional biography is assigned.")
            .put("profile",saved.profile).put("producer",saved.producer).put("producerRevision",saved.revision)
            .put("outputId",saved.id).put("outputFile",saved.file).put("outputSha",saved.sha)
            .put("outputBytes",saved.bytes).put("outputMime",saved.mime).put("nativeReceiptSha",receiptSha)
            .put("methodologyOrigin",intent).put("ownerAccepted",false).put("independentIdentityAccepted",false)
            .put("independentThreeViewAccepted",false)
    }
    private fun highestSample(width:Int,height:Int):Int{
        var n=1
        while(maxOf(width,height)/n>512)n*=2
        return n
    }
}

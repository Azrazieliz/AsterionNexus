package com.asterion.nexus

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.security.MessageDigest

/** Actual learned geometry can be exercised before publication. This trial
 * uses the same native producer and selected Knowledge as ordinary Create,
 * streams the actual GLB, independently reopens it and retains private proof.
 * Nothing here installs the candidate or claims independent artistic quality. */
internal object NexusGeometryPrivateTrial {
    private val p=NexusCorpusProtocol
    data class Result(val job:String,val id:String,val pin:NexusPrivateReviewSource.Binding,val file:File,val receipt:JSONObject)
    fun latest(c:Context):String?=NexusNativeAcquisitionJobs.records(c).firstOrNull{row->
        row.optString("targetDerivative")=="E03"&&row.optString("state")=="boundary"&&row.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optBoolean("signedCandidateReopened")==true
    }?.getString("id")
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-geometry-trials").also{check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))}
    private fun dir(c:Context,id:String)=File(root(c),id).also{require(p.sha.matches(id)&&it.canonicalFile==it)}
    private fun hash(file:File,signal:CancellationSignal):String{
        require(file.isFile&&file.canonicalFile==file);val size=file.length();val digest=MessageDigest.getInstance("SHA-256");var total=0L
        file.inputStream().buffered().use{input->val bytes=ByteArray(128*1024);while(true){signal.throwIfCanceled();val n=input.read(bytes);if(n<0)break;require(n>0&&n<=size-total);digest.update(bytes,0,n);total+=n}}
        require(total==size&&file.length()==size);return p.hex(digest.digest())
    }
    private fun open(c:Context,job:String,signal:CancellationSignal)=NexusArtworkPrivateReview.open(c,job,signal).also{require(it.pin.profile=="E03")}
    fun reopen(c:Context,job:String,id:String,signal:CancellationSignal):Result{
        val opening=open(c,job,signal);val dir=dir(c,id);require(dir.isDirectory)
        val receipt=checkNotNull(NexusPhoneReview.load(AtomicFile(File(dir,"trial.signed"))))
        require(receipt.getString("schema")=="nexus.geometry-private-trial/1"&&receipt.getString("job")==job&&receipt.getString("id")==id&&
            receipt.getString("candidate")==opening.pin.sha&&receipt.getString("revision")==opening.pin.revision&&receipt.getString("grant")==opening.targetGrantPin&&
            p.digest(receipt.getJSONObject("identity"))==id&&!receipt.getBoolean("published")&&!receipt.getBoolean("qualityVerified"))
        val file=File(dir,"output.glb");require(file.length()==receipt.getLong("bytes")&&hash(file,signal)==receipt.getString("sha256"))
        NexusGeometryRetained.checkGlb(file,file.length(),signal::throwIfCanceled)
        return Result(job,id,opening.pin,file,receipt)
    }
    fun run(c:Context,job:String,project:String?,selectedRows:List<JSONObject>,seed:String,signal:CancellationSignal,progress:(String)->Unit):Result{
        val opening=open(c,job,signal);val pin=opening.pin
        val rows=NexusGeometryProduction.selected(c,selectedRows,project)
        val knowledge=JSONArray(rows.map{JSONObject().put("namespace",it.getString("namespace")).put("revision",it.getString("revision")).put("profile",it.getString("profile"))})
        val identity=JSONObject().put("job",job).put("candidate",pin.sha).put("revision",pin.revision).put("grant",opening.targetGrantPin).put("project",project.orEmpty()).put("knowledge",knowledge).put("seed",seed)
        return execute(c,opening,identity,signal,progress){
            progress("Resolving the selected Knowledge for this learned Geometry file")
            val prepared=NexusArtworkKnowledge.prepare(c,rows,seed,NexusArtworkPlan(),signal,"E03")
            Direction(rows.joinToString(" · "){it.optString("title").ifBlank{it.getString("profile")}},prepared.construction,prepared.evidence)
        }
    }
    private data class Direction(val literal:String,val construction:JSONObject?,val evidence:JSONArray)
    /** Only an already completed numerical run can use an independent held-out
     * reference. Its literal names direct inference; its geometry is never
     * passed into the candidate or its optimizer. The measured comparison is
     * descriptive and cannot publish the candidate. */
    fun runHeldout(c:Context,job:String,sourceProof:JSONObject,description:String,signal:CancellationSignal,progress:(String)->Unit):Result{
        val opening=open(c,job,signal);val pin=opening.pin
        require(sourceProof.getString("partition")=="sealed"&&p.sha.matches(sourceProof.getString("originalSha256"))&&description.isNotBlank())
        val identity=JSONObject().put("job",job).put("candidate",pin.sha).put("revision",pin.revision).put("grant",opening.targetGrantPin)
            .put("project","").put("knowledge",JSONArray()).put("heldout",sourceProof).put("directionDigest",p.digest(description))
            .put("seed",p.digest(pin.sha+sourceProof.getString("originalSha256")))
        return execute(c,opening,identity,signal,progress){Direction(description,null,JSONArray())}
    }
    /** A development exercise may select the next corrective mechanism.
     * Same exact source/direction/seed across incumbent and candidate; no
     * sealed source or reference geometry enters either producer. */
    fun runDevelopment(c:Context,job:String,sourceProof:JSONObject,description:String,signal:CancellationSignal,progress:(String)->Unit):Result{
        val opening=open(c,job,signal);val pin=opening.pin
        require(sourceProof.getString("partition")=="development"&&p.sha.matches(sourceProof.getString("originalSha256"))&&
            sourceProof.getString("directionDigest")==p.digest(description)&&description.isNotBlank())
        val seed=p.digest("geometry-development/1/"+sourceProof.getString("originalSha256")+"/"+sourceProof.getString("directionDigest"))
        val identity=JSONObject().put("job",job).put("candidate",pin.sha).put("revision",pin.revision).put("grant",opening.targetGrantPin)
            .put("project","").put("knowledge",JSONArray()).put("development",sourceProof).put("directionDigest",p.digest(description)).put("seed",seed)
        return execute(c,opening,identity,signal,progress){Direction(description,null,JSONArray())}
    }
    private fun execute(c:Context,opening:NexusArtworkPrivateReview.Opening,identity:JSONObject,signal:CancellationSignal,
        progress:(String)->Unit,prepare:()->Direction):Result{
        val job=opening.job;val pin=opening.pin;val seed=identity.getString("seed")
        val id=p.digest(identity);val dest=dir(c,id);if(dest.isDirectory)return reopen(c,job,id,signal)
        val stage=File(root(c),"pending-$id");require(stage.canonicalFile==stage)
        RandomAccessFile(File(root(c),"$id.lock"),"rw").use{lock->(lock.channel.tryLock()?:error("Geometry review already active")).use{
            if(dest.isDirectory)return reopen(c,job,id,signal)
            if(stage.isDirectory){
                require(stage.listFiles().orEmpty().all{it.name in setOf("output.glb","trial.signed","trial.signed.bak","trial.signed.new")})
                val retained=NexusPhoneReview.load(AtomicFile(File(stage,"trial.signed")))
                val prior=File(stage,"output.glb")
                if(retained!=null){
                    require(retained.getString("id")==id&&p.same(retained.getJSONObject("identity"),identity)&&retained.getString("candidate")==pin.sha&&
                        !retained.getBoolean("published")&&!retained.getBoolean("qualityVerified")&&prior.length()==retained.getLong("bytes")&&hash(prior,signal)==retained.getString("sha256"))
                    NexusGeometryRetained.checkGlb(prior,prior.length(),signal::throwIfCanceled);check(stage.renameTo(dest));return reopen(c,job,id,signal)
                }
                // No signed completion exists. Only this abandoned private
                // attempt's files may be retired before retrying the same seed.
                for(f in stage.listFiles().orEmpty()){require(f.canonicalFile==f&&f.isFile);check(f.delete())};check(stage.delete())
            }
            check(stage.mkdir());val model=File(stage,"output.glb");var committed=false
            try{
                val prepared=prepare()
                val receipt=NexusArtworkPrivateReview.read(c,opening,signal){native->
                    val edition=NexusGeometryProduction.edition(native,pin,NexusGeometryProduction.constructionNodes(prepared.construction))
                    val inputs=p.copy(edition.defaults).put("instruction",prepared.literal).put("nativeConstruction",prepared.construction?:JSONObject.NULL).put("revision",pin.revision).put("seed",p.digest(seed)).put("deterministic",false).put("surfaceTexture","auto")
                    progress("Building an actual model with the learned Geometry candidate")
                    val response=JSONObject(native.request(JSONObject().put("method","derivativeInvoke").put("namespace",pin.namespace).put("revision",pin.revision).put("operation",edition.operation).put("creative",true).put("inputs",inputs).toString()))
                    val binding=response.getJSONObject("inputBinding");require(binding.getString("namespace")==pin.namespace&&binding.getString("revision")==pin.revision)
                    val artifacts=response.getJSONArray("artifacts");require(artifacts.length()==1)
                    val artifact=artifacts.getJSONObject(0);val sha=artifact.getString("sha256");val bytes=artifact.getLong("size")
                    require(artifact.getString("namespace")==pin.namespace&&artifact.getString("revision")==pin.revision&&artifact.getString("mime")==NexusGeometryRetained.MIME&&p.sha.matches(sha)&&bytes in 1..opening.admission.maximumStoreBytes)
                    require(bytes<=NexusPhoneBudget.spendable(stage)){"Free space for the actual private Geometry review"}
                    val resource=artifact.getString("resource");val digest=MessageDigest.getInstance("SHA-256")
                    model.outputStream().use{out->var start=0L;while(start<bytes){signal.throwIfCanceled();val end=start+minOf(32768L,bytes-start)
                        val request=JSONObject().put("method","nativeResourceRead").put("namespace",pin.namespace).put("revision",pin.revision).put("expected",pin.revision).put("id",resource).put("retention","local").put("start",start).put("end",end)
                        for(field in listOf("hostView","outputView"))if(artifact.has(field))request.put(field,artifact.get(field))
                        val packet=JSONObject(native.request(request.toString()));require(packet.getString("resource")==resource&&packet.getString("sha256")==sha&&packet.getString("namespace")==pin.namespace&&packet.getString("revision")==pin.revision&&packet.getLong("start")==start&&packet.getLong("end")==end)
                        val data=packet.getJSONArray("bytes");require(data.length().toLong()==end-start);val block=ByteArray(data.length()){i->data.getInt(i).also{require(it in 0..255)}.toByte()}
                        digest.update(block);out.write(block);start=end
                    };out.fd.sync()}
                    require(model.length()==bytes&&p.hex(digest.digest())==sha)
                    JSONObject().put("schema","nexus.geometry-private-trial/1").put("job",job).put("id",id).put("identity",identity).put("candidate",pin.sha).put("revision",pin.revision).put("grant",opening.targetGrantPin)
                        .put("operation",edition.operation).put("inputDigest",binding.getString("inputsDigest")).put("constructionDigest",p.digest(prepared.construction?.let(p::canonical)?:"null")).put("knowledgeEvidence",prepared.evidence).put("sha256",sha).put("bytes",bytes)
                        .put("published",false).put("qualityVerified",false).put("artisticAcceptance","unreviewed")
                }
                signal.throwIfCanceled();progress("Reopening actual GLB with the independent interchange reader")
                NexusGeometryRetained.checkGlb(model,model.length(),signal::throwIfCanceled)
                require(hash(model,signal)==receipt.getString("sha256"))
                val shapeRequested=listOf("heldout","development").any{field->identity.optJSONObject(field)
                    ?.optJSONObject("observation")?.has("worldShapeEvidence")==true}
                val observation=RandomAccessFile(model,"r").use{file->NexusGeometryTrialObservation.inspect(file.channel.map(FileChannel.MapMode.READ_ONLY,0,file.length()),signal::throwIfCanceled,opening.admission.maximumStoreBytes,opening.admission.resources.getLong("memory_bytes")/8,shapeReadback=shapeRequested)}
                receipt.put("observation",observation)
                identity.optJSONObject("heldout")?.let{reference->
                    val actual=reference.getJSONObject("observation");val comparison=JSONObject()
                    for(k in listOf("vertices","triangles","measuredTriangles","zeroAreaTriangles","localSurfaceArea","uvPrimitives","riggedPrimitives","materialPrimitives","embeddedImages")){
                        comparison.put(k,JSONObject().put("reference",actual.get(k)).put("generated",observation.get(k)))
                    }
                    NexusGeometryShapeReadback.compare(actual.optJSONObject("worldShapeEvidence"),observation.optJSONObject("worldShapeEvidence"))
                        ?.let{comparison.put("shapeFidelity",it)}
                    receipt.put("heldoutComparison",comparison).put("heldoutGeometryFedToProducer",false).put("heldoutTraining",false)
                }
                identity.optJSONObject("development")?.let{reference->
                    val comparison=JSONObject().put("schema","nexus.geometry-development-comparison/1")
                        .put("sourceSha256",reference.getString("originalSha256")).put("sourceObservationDigest",p.digest(reference.getJSONObject("observation")))
                        .put("candidateSha256",receipt.getString("sha256")).put("candidateObservationDigest",p.digest(observation))
                        .put("seed",identity.getString("seed")).put("developmentOnly",true).put("sourceGeometryFedToProducer",false)
                    val sourceShape=reference.getJSONObject("observation").optJSONObject("worldShapeEvidence")
                    val candidateShape=observation.optJSONObject("worldShapeEvidence")
                    if(sourceShape!=null)comparison.put("sourceWorldShapeObserved",true).put("candidateWorldShapeObserved",candidateShape!=null)
                    NexusGeometryShapeReadback.compare(sourceShape,candidateShape)?.let{comparison.put("shapeFidelity",it)}
                    receipt.put("developmentComparison",comparison)
                }
                NexusArtworkPrivateReview.requireSame(c,opening,signal);NexusPhoneReview.save(AtomicFile(File(stage,"trial.signed")),receipt)
                signal.throwIfCanceled();check(stage.renameTo(dest));committed=true
                val fd=android.system.Os.open(root(c).path,android.system.OsConstants.O_RDONLY,0);try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
                return reopen(c,job,id,signal)
            }finally{if(!committed){for(f in stage.listFiles().orEmpty()){if(f.canonicalFile==f&&f.isFile)f.delete()};stage.delete()}}
        }}
    }
    fun uri(c:Context,r:Result)=Uri.Builder().scheme("content").authority(c.packageName+".geometry-private-review").appendPath(r.job).appendPath(r.id).appendPath("model.glb").build()
}

class NexusGeometryPrivateTrialProvider:ContentProvider(){
    override fun onCreate()=true
    private fun actual(uri:Uri,signal:CancellationSignal):File{
        require(Binder.getCallingUid()==Process.myUid());val c=checkNotNull(context)
        require(uri.authority==c.packageName+".geometry-private-review"&&uri.pathSegments.size==3&&uri.lastPathSegment=="model.glb")
        return NexusGeometryPrivateTrial.reopen(c,uri.pathSegments[0],uri.pathSegments[1],signal).file
    }
    override fun getType(uri:Uri):String{require(Binder.getCallingUid()==Process.myUid());return NexusGeometryRetained.MIME}
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        val file=actual(uri,CancellationSignal());val cols=projection?.map{it}?.toTypedArray()?:arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(cols).apply{addRow(cols.map{when(it){OpenableColumns.DISPLAY_NAME->"Private Geometry review.glb";OpenableColumns.SIZE->file.length();else->null}})}
    }
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor=openFile(uri,mode,null)
    override fun openFile(uri:Uri,mode:String,signal:CancellationSignal?):ParcelFileDescriptor{
        if(mode!="r")throw FileNotFoundException("Private Geometry review is read-only")
        return ParcelFileDescriptor.open(actual(uri,signal?:CancellationSignal()),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}

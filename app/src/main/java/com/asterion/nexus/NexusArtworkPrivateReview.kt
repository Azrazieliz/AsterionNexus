package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating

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
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/** A learned candidate can undergo the exact ordinary Artwork renderer in
 * a private review arm. It cannot enter ordinary production, teach itself,
 * register a Library original, or assert independent artistic acceptance. */
internal object NexusArtworkPrivateReview {
    private val p=NexusCorpusProtocol
    data class Opening(val job:String,val pin:NexusPrivateReviewSource.Binding,val admission:NexusNativeTaskOptions.Admission,
                       val targetGrantPin:String)
    data class Result(val work:String,val pin:NexusPrivateReviewSource.Binding,val receipt:JSONObject,val output:File,val raw:File)
    fun open(c:Context,job:String,signal:CancellationSignal):Opening{
        require(p.sha.matches(job))
        val row=checkNotNull(NexusNativeAcquisitionJobs.read(c,job)){"The learned Artwork review job is unavailable"}
        require(row.optString("targetDerivative") in setOf("E01","E02","E03","E04","E05")&&row.optString("state")=="boundary")
        val receipt=row.getJSONObject("receipt").getJSONObject("privateCandidate")
        require(receipt.getString("protocol")=="nexus-private-acquired-candidate/1"&&receipt.getBoolean("signedCandidateReopened")&&
            !receipt.getBoolean("published")&&!receipt.getBoolean("accepted")&&receipt.getString("profile")==row.getString("targetDerivative"))
        val grant=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
        val selected=NexusLibraryPreparedTraining.Materialization.read(row.getJSONObject("materialization"))
        val target=selected.publicGrant(c,grant,signal)
        val binding=receipt.getJSONObject("binding")
        require(p.digest(binding)==receipt.getString("id")&&binding.getString("targetTrustDigest")==p.digest(target.trust)&&
            binding.getString("targetNamespace")==target.namespace&&receipt.getString("namespace")==target.namespace&&
            receipt.getLong("bytes")<=target.maximumBytes)
        val pin=NexusPrivateReviewSource.Binding("candidate",receipt.getString("id"),target.namespace,row.getString("targetDerivative"),receipt.getString("revision"),receipt.getString("sha256"),receipt.getLong("bytes"))
        // Explicit review reuses the owner's finite resource envelope, not
        // the source Creator's trust identities or acceleration certificates.
        val admission=grant.trust.copy(trust=target.trust,maximumStoreBytes=minOf(grant.trust.maximumStoreBytes,target.maximumBytes),accelerationQualifications=null)
        require(pin.bytes<=admission.maximumStoreBytes)
        signal.throwIfCanceled();return Opening(job,pin,admission,selected.grantPin)
    }
    fun requireSame(c:Context,opening:Opening,signal:CancellationSignal){
        val observed=open(c,opening.job,signal)
        require(observed.pin==opening.pin&&observed.targetGrantPin==opening.targetGrantPin&&p.same(observed.admission.trust,opening.admission.trust)&&
            p.same(observed.admission.resources,opening.admission.resources)&&observed.admission.maximumStoreBytes==opening.admission.maximumStoreBytes&&
            observed.admission.maximumScratchStorageBytes==opening.admission.maximumScratchStorageBytes&&
            observed.admission.maximumScratchWriteBytes==opening.admission.maximumScratchWriteBytes){"The private Artwork review candidate changed"}
    }
    private fun digest(file:File,signal:CancellationSignal):String{
        require(file.isFile&&file.canonicalFile==file&&file.length()>0)
        val sha=MessageDigest.getInstance("SHA-256");val extent=file.length();var total=0L
        file.inputStream().buffered().use{input->val bytes=ByteArray(128*1024)
            while(true){signal.throwIfCanceled();val n=input.read(bytes);if(n<0)break
                require(n>0&&n<=extent-total);sha.update(bytes,0,n);total+=n}}
        require(total==extent&&file.length()==extent)
        return p.hex(sha.digest())
    }
    fun <T> read(c:Context,opening:Opening,signal:CancellationSignal,block:(NativePackage)->T):T{
        requireSame(c,opening,signal);NexusNativeHost.initialize(c)
        val pin=opening.pin;val target=NexusPrivateReviewSource.file(c,pin)
        require(target.length()==pin.bytes&&digest(target,signal)==pin.sha){"The private learned file changed"}
        val options=p.copy(opening.admission.trust).put("compute",true).put("edit",false)
            .put("revision",pin.revision).put("preservedBaselineSha256",pin.sha)
        NexusNativeHost.configureTrustedCompute(c,options,opening.admission);NexusResidentBudget.requireOpening(c,options)
        return NativePackage.openEmbedded(target,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
                val actual=JSONObject(native.request("{\"method\":\"capabilities\"}"))
                require(actual.getString("authority")=="Authorized"&&actual.getString("profile")==pin.profile&&actual.getString("namespace")==pin.namespace&&
                    actual.getString("revision")==pin.revision&&actual.getBoolean("compute")&&!actual.getBoolean("edit"))
                signal.throwIfCanceled();block(native)
            }finally{signal.setOnCancelListener(null)}
        }
    }
    private fun directory(c:Context,work:String):File{
        require(p.sha.matches(work));return File(c.noBackupFilesDir.canonicalFile,"nexus-canvas/$work").also{require(it.canonicalFile==it&&it.isDirectory)}
    }
    fun result(c:Context,opening:Opening,work:String,signal:CancellationSignal):Result{
        requireSame(c,opening,signal);val dir=directory(c,work)
        val seal=checkNotNull(NexusPhoneReview.load(AtomicFile(File(dir,"canvas-publication.signed")))){"The private Artwork review has not finished"}
        val record=seal.getJSONObject("record")
        require(seal.getString("schema")=="nexus.canvas-publication/1"&&seal.getString("work")==work&&record.getString("canvasWork")==work&&
            record.getString("privateArtworkReviewJob")==opening.job&&record.getString("privateArtworkReviewGrant")==opening.targetGrantPin&&
            record.getString("executable")==opening.pin.sha&&record.getString("revision")==opening.pin.revision&&record.getString("artisticAcceptance")=="unreviewed")
        val output=File(dir,"output.png");val rawProof=record.optJSONObject("artworkRawWinner")
        val raw=if(rawProof==null)output else File(dir,"artwork-raw-winner.png")
        require(output.length()==seal.getLong("bytes")&&digest(output,signal)==record.getString("encodedSha256"))
        if(rawProof!=null)require(raw.length()==rawProof.getLong("bytes")&&digest(raw,signal)==rawProof.getString("sha256"))
        signal.throwIfCanceled();return Result(work,opening.pin,record,output,raw)
    }
    fun ownerRating(c:Context,result:Result):Int?{
        val row=NexusPhoneReview.load(AtomicFile(File(directory(c,result.work),"owner-artistic-review.signed")))?:return null
        // Old unsigned-scale subjective feedback is obsolete, not a
        // new rating at the same numerical value. Preserve historical
        // records until the user deliberately saves the signed-scale choice.
        if(row.optString("schema")=="nexus.private-artwork-owner-review/1")return null
        require(row.getString("schema")=="nexus.private-artwork-owner-review/2"&&row.getString("work")==result.work&&
            row.getString("candidate")==result.pin.sha&&row.getString("artwork")==result.receipt.getString("encodedSha256")&&
            row.get("independentAcceptance") == false)
        return if(row.isNull("score"))null else row.getInt("score").also{require(PersonalRating.isScore(it))}
    }
    fun saveOwnerRating(c:Context,job:String,shown:Result,score:Int,signal:CancellationSignal){
        require(PersonalRating.isInput(score))
        val actual=result(c,open(c,job,signal),shown.work,signal)
        require(actual.pin==shown.pin&&p.same(actual.receipt,shown.receipt))
        // Explicit owner feedback is recorded on the exact visual result;
        // it cannot replace the independent signed product qualification.
        val row=JSONObject().put("schema","nexus.private-artwork-owner-review/2").put("work",actual.work)
            .put("candidate",actual.pin.sha).put("artwork",actual.receipt.getString("encodedSha256")).put("score",if(PersonalRating.isScore(score))score else JSONObject.NULL)
            .put("independentAcceptance",false).put("updated",System.currentTimeMillis())
        NexusPhoneReview.save(AtomicFile(File(directory(c,actual.work),"owner-artistic-review.signed")),row)
        require(ownerRating(c,actual)==score.takeIf(PersonalRating::isScore))
    }
    fun uri(c:Context,job:String,result:Result,raw:Boolean=false):Uri=Uri.Builder().scheme("content").authority(c.packageName+".artwork-private-review")
        .appendPath(job).appendPath(result.work).appendPath(if(raw)"raw.png" else "artwork.png").build()
    fun reopenUri(c:Context,uri:Uri,signal:CancellationSignal):Pair<Result,File>{
        require(uri.scheme=="content"&&uri.authority==c.packageName+".artwork-private-review"&&uri.pathSegments.size==3)
        val(j,w,name)=uri.pathSegments;val result=result(c,open(c,j,signal),w,signal)
        return result to when(name){"raw.png"->{require(result.receipt.has("artworkRawWinner")){"No historical intermediate exists"};result.raw};"artwork.png"->result.output;else->error("Unknown private review output")}
    }
}

/** Same-app, read-only exact PNGs. Never grants an ordinary Library address. */
class NexusArtworkPrivateReviewProvider:ContentProvider(){
    override fun onCreate()=true
    private fun actual(uri:Uri,signal:CancellationSignal):File{
        require(Binder.getCallingUid()==Process.myUid());return NexusArtworkPrivateReview.reopenUri(checkNotNull(context),uri,signal).second
    }
    override fun getType(uri:Uri):String{require(Binder.getCallingUid()==Process.myUid());return "image/png"}
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        val file=actual(uri,CancellationSignal());val cols=projection?.map{it}?.toTypedArray()?:arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(cols).apply{addRow(cols.map{when(it){OpenableColumns.DISPLAY_NAME->"Private Artwork review.png";OpenableColumns.SIZE->file.length();else->null}})}
    }
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor=openFile(uri,mode,null)
    override fun openFile(uri:Uri,mode:String,signal:CancellationSignal?):ParcelFileDescriptor{
        if(mode!="r")throw FileNotFoundException("Private Artwork review is read-only")
        return ParcelFileDescriptor.open(actual(uri,signal?:CancellationSignal()),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}

/** Full original-resolution review with the existing zoomable image surface.
 * Do not route an unaccepted trial to the ordinary viewer's Library actions. */
class NexusArtworkPrivateReviewImageActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val uri=intent.data?.takeIf{it.authority==packageName+".artwork-private-review"}?:run{finish();return}
        val item=NexusGalleryItem(uri.toString(),uri,"image/png",if(uri.lastPathSegment=="raw.png")"Private raw winner" else "Private final Artwork")
        configureNexusViewerWindow(window)
        setContent{NexusSkin{
            var chrome by rememberSaveable{mutableStateOf(true)}
            Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()){
                NexusImageSurface(item,Modifier.fillMaxSize(),onTap={chrome=!chrome})
                if(chrome)Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth(),color=NexusVisual.panel){
                    Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){
                        TextButton(onClick={finish()}){Text("Back")}
                        Text(item.title,Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }}
    }
}

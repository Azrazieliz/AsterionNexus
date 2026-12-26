package com.asterion.nexus

import android.content.Context
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.*
import org.asterion.runtime.NexusCorpusClient
import org.asterion.runtime.NativeVideoDecode
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import kotlin.math.abs

/** Automatically exercise a genuinely acquired private E04 edition against
 * an independently retained original. Future reference frames never enter
 * the generator. This is measured production evidence, not release approval. */
internal object NexusAnimationHeldoutTrial {
    private val p=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-animation-heldout-trial").also{check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    private fun dir(c:Context,id:String)=File(root(c),id).also{require(p.sha.matches(id));check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    private fun trialDir(c:Context,id:String,partition:String):File {
        require(partition=="sealed"||partition=="development")
        val parent=dir(c,id);if(partition=="sealed")return parent
        return File(parent,"development").also{check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))}
    }
    private fun receipt(c:Context,id:String,partition:String)=AtomicFile(File(trialDir(c,id,partition),"receipt.signed"))
    fun status(c:Context,id:String,partition:String="sealed")=NexusPhoneReview.load(receipt(c,id,partition))
    private fun save(c:Context,id:String,state:String,message:String,proof:JSONObject?=null,partition:String="sealed"){
        val row=JSONObject().put("schema","nexus.animation-heldout-trial/1").put("job",id).put("partition",partition).put("state",state).put("message",message.take(500)).put("updated",System.currentTimeMillis())
        proof?.let{row.put("observation",it)};NexusPhoneReview.save(receipt(c,id,partition),row)
    }
    fun enqueue(c:Context,id:String,retry:Boolean=false){
        val row=NexusNativeAcquisitionJobs.read(c,id)?:return
        if(row.optString("targetDerivative")!="E04"||row.optString("state")!="boundary"||
            row.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optBoolean("signedCandidateReopened")!=true)return
        val prior=status(c,id)?.optString("state")
        val development=status(c,id,"development")?.optString("state")
        if((prior=="complete"||prior=="blocked"&&!retry)&&(development=="complete"||development=="blocked"&&!retry))return
        val work=OneTimeWorkRequestBuilder<NexusAnimationHeldoutTrialWorker>().setInputData(workDataOf("job" to id))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e04-heldout-$id",ExistingWorkPolicy.KEEP,work)
    }
    private data class Reference(val proof:JSONObject,val clocks:JSONArray,val rgba:List<ByteArray>,val support:IntArray)
    private data class Matched(val id:String,val prior:JSONObject,val seed:String,val reference:Reference)
    /** A direct numerical predecessor only; both its signed retained output
     * and sampled source are independently reopened before comparison. */
    private fun matched(c:Context,g:NexusNativeAcquisition.Grant,w:Int,h:Int,frames:Int,signal:CancellationSignal,partition:String):Matched?{
        val parent=g.request.optJSONObject("incrementalParent")?:return null
        val parentRow=NexusNativeAcquisitionJobs.records(c).firstOrNull{row->
            val b=row.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optJSONObject("binding")
            row.optString("targetDerivative")=="E04"&&b!=null&&b.optString("job")==parent.getString("job")&&b.optString("requestDigest")==parent.getString("requestDigest")
        }?:return null
        val priorId=parentRow.getString("id");val prior=status(c,priorId,partition)?.takeIf{it.optString("state")=="complete"}?.getJSONObject("observation")?:return null
        if(prior.getInt("width")!=w||prior.getInt("height")!=h||prior.getInt("frames")!=frames||prior.getInt("generatedFps")!=24)return null
        val src=prior.getJSONObject("source");val binding=g.evaluationBindings.getJSONObject(partition).getJSONObject("animation")
        if(src.getString("selectionDigest")!=binding.getString("selectionDigest"))return null
        val priorGrant=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,parentRow,signal)
        val previousBinding=priorGrant.evaluationBindings.getJSONObject(partition).getJSONObject("animation")
        if(previousBinding.getString("selectionDigest")!=binding.getString("selectionDigest")||previousBinding.getLong("selectionCount")!=binding.getLong("selectionCount"))return null
        val record=checkNotNull(NexusNativePreparation.read(c,binding.getString("jobId")));NexusNativePreparation.requireLiveConnection(c,record,true)
        NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            val inventory=binding.getString("inventoryId");val snapshot=binding.getString("snapshotId")
            val observed=store.requireObservedAdmission(client,inventory,snapshot)
            require(observed.getString("digest")==binding.getString("selectionDigest")&&observed.getString("revision")==binding.getString("snapshotRevision")&&observed.getLong("count")==binding.getLong("selectionCount")&&observed.getJSONObject("artworkPartition").getString("role")==partition)
            val asset=store.selectedAssets(inventory,snapshot,src.getLong("ordinal"),1).getJSONObject(0)
            require(asset.getString("originalSha256")==src.getString("originalSha256")&&asset.getLong("originalBytes")==src.getLong("originalBytes"))
        }}
        val rgba=verifiedReference(c,priorId,signal,partition)?:return null
        require(NexusAnimationSequence.sha(rgba.first())==src.getString("openingSha256"))
        val canvas=src.getJSONArray("observedCanvas");val proof=p.copy(src).put("inventory",binding.getString("inventoryId")).put("snapshot",binding.getString("snapshotId"))
            .put("retainedSampleFrom",priorId).put("originalTransferRepeated",false)
        val seed=prior.optString("trialSeed").takeIf(p.sha::matches)?:p.digest(priorId+if(partition=="sealed")"/heldout-animation" else "/development-animation")
        return Matched(priorId,prior,seed,Reference(proof,src.getJSONArray("positions"),rgba,intArrayOf(canvas.getInt(0),canvas.getInt(1))))
    }
    private fun reference(c:Context,g:NexusNativeAcquisition.Grant,w:Int,h:Int,frames:Int,signal:CancellationSignal,partition:String):Reference{
        val binding=g.evaluationBindings.getJSONObject(partition).getJSONObject("animation")
        val inventory=binding.getString("inventoryId");val snapshot=binding.getString("snapshotId")
        val record=checkNotNull(NexusNativePreparation.read(c,binding.getString("jobId")));NexusNativePreparation.requireLiveConnection(c,record,true)
        return NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use storeScope@{store->
            val observed=store.requireObservedAdmission(client,inventory,snapshot)
            require(observed.getString("digest")==binding.getString("selectionDigest")&&observed.getString("revision")==binding.getString("snapshotRevision")&&observed.getLong("count")==binding.getLong("selectionCount")&&observed.getJSONObject("artworkPartition").getString("role")==partition)
            val count=binding.getLong("selectionCount");require(count>0)
            val ordinal=p.digest(g.job+binding.getString("selectionDigest")).take(15).toLong(16)%count
            val asset=store.selectedAssets(inventory,snapshot,ordinal,1).getJSONObject(0)
            val sha=asset.getString("originalSha256");val size=asset.getLong("originalBytes");val mime=asset.getString("mime")
            require(size>0&&p.sha.matches(sha)&&size<=NexusPhoneBudget.spendable(c.cacheDir))
            var lease=store.snapshot(snapshot);if(lease.getLong("expiresAtEpochMs")<=System.currentTimeMillis()+30_000){lease=client.renew(lease);store.retain(lease)}
            val tmp=File.createTempFile("e04-heldout-",".original",c.cacheDir).canonicalFile
            try{
                client.original(lease,asset,"library_read",signal).use{original->
                    val digest=MessageDigest.getInstance("SHA-256");var bytes=0L
                    FileInputStream("/proc/self/fd/"+original.descriptor()).use{input->tmp.outputStream().use{output->
                        val block=ByteArray(128*1024);while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break;require(n>0&&n<=size-bytes);digest.update(block,0,n);output.write(block,0,n);bytes+=n};output.fd.sync()}}
                    require(bytes==size&&p.hex(digest.digest())==sha);original.checkLive()
                }
                val budget=NexusNativeTaskOptions.sessionBudget(g.trust)
                val query=JSONObject().put("mode","describe").put("maximumSourceBytes",size).put("maximumFrames",200000)
                    .put("maximumPixels",1L shl 40).put("maximumFramePixels",1 shl 26).put("maximumMetadataBytes",64L shl 20).put("maximumEncodedFrameBytes",64L shl 20)
                val description=NativeVideoDecode.observeOriginal(tmp,sha,mime,query,budget,signal)
                require(description.getString("sourceSha256")==sha)
                val source=description.getJSONObject("native");val actual=source.getInt("frameCount")
                require(actual>=2){"The sealed original does not contain two observed moving-image presentation frames"}
                val length=minOf(actual,frames)
                val first=(p.digest(sha+g.job).take(15).toLong(16)%(actual-length+1)).toInt()
                query.put("mode","window").put("track",source.getJSONObject("source").opt("track")?:JSONObject.NULL).put("origin",JSONArray(listOf(0,first,0,0)))
                    .put("conditioningExtent",JSONArray(listOf(4,frames,h,w))).put("clockWindowOnly",true).put("spatialProjection","whole-canvas")
                    .put("observedWindowSource",JSONObject().put("sourceSha256",sha).put("frameCount",actual).put("frameClockDigest",source.getString("frameClockDigest")))
                val window=NativeVideoDecode.observeOriginal(tmp,sha,mime,query,budget,signal)
                require(window.getString("sourceSha256")==sha&&window.getJSONObject("native").getString("frameClockDigest")==source.getString("frameClockDigest"))
                val valid=window.getJSONObject("native").getJSONObject("conditioning").getJSONArray("validExtent")
                require(valid.getInt(0)==4&&valid.getInt(1)==length)
                val support=intArrayOf(valid.getInt(3),valid.getInt(2))
                val raster=window.getJSONObject("frames");require(raster.getJSONArray("shape").toString()=="[1,4,$frames,$h,$w]")
                val a=raster.getJSONArray("values");val area=w*h
                require(a.length()==4*frames*area)
                val data=List(length){t->ByteArray(area*4){i->
                    val v=a.getDouble((i%4*frames+t)*area+i/4);require(v.isFinite()&&v in -1.0..1.0);Math.round((v+1)*127.5).toByte()
                }}
                val clock=window.getJSONArray("positions");require(clock.length()==length)
                val proof=JSONObject().put("partition",partition).put("inventory",inventory).put("snapshot",snapshot).put("selectionDigest",binding.getString("selectionDigest"))
                    .put("ordinal",ordinal).put("originalSha256",sha).put("originalBytes",size).put("firstFrame",first).put("observedFrames",length)
                    .put("sourceFrameClockDigest",source.getString("frameClockDigest")).put("positions",clock).put("durations",window.getJSONArray("durations"))
                    .put("observedCanvas",JSONArray(support.toList())).put("openingSha256",NexusAnimationSequence.sha(data.first())).put("futureSuppliedToGenerator",false)
                Reference(proof,clock,data,support)
            }finally{tmp.delete()}
        }}
    }
    /** Observed elementary visual dynamics over the common actual support.
     * These scores do not pretend to measure style or semantic quality. */
    internal fun compare(reference:List<ByteArray>,generated:List<ByteArray>,w:Int,h:Int,support:IntArray):JSONObject{
        val length=minOf(reference.size,generated.size);require(length>=2&&support.size==2&&support[0] in 1..w&&support[1] in 1..h)
        var opening=0.0;var sourceChange=0.0;var actualChange=0.0;var temporalMismatch=0.0
        val n=support[0].toLong()*support[1]*3
        fun sample(a:ByteArray,i:Int)=a[i].toInt() and 255
        for(t in 0 until length){require(reference[t].size==w*h*4&&generated[t].size==w*h*4)
            for(y in 0 until support[1])for(x in 0 until support[0])for(c in 0..2){val i=(y*w+x)*4+c
                if(t==0)opening+=abs(sample(reference[t],i)-sample(generated[t],i))/255.0
                else{val a=(sample(reference[t],i)-sample(reference[t-1],i))/255.0;val z=(sample(generated[t],i)-sample(generated[t-1],i))/255.0
                    sourceChange+=abs(a);actualChange+=abs(z);temporalMismatch+=abs(a-z)}
            }}
        return JSONObject().put("openingMeanAbsoluteError",opening/n).put("referenceMeanTemporalChange",sourceChange/(n*(length-1)))
            .put("generatedMeanTemporalChange",actualChange/(n*(length-1))).put("temporalDifferenceMismatch",temporalMismatch/(n*(length-1)))
            .put("comparedPresentationSamples",length).put("actualGeneratedMotionObserved",actualChange>0).put("artisticAcceptance",false)
    }
    private fun seconds(row:JSONObject):Double{
        val numerator=row.getLong("numerator");val denominator=row.getLong("denominator")
        require(numerator>=0&&denominator>0);return numerator.toDouble()/denominator
    }
    internal fun referenceFrame(clock:JSONArray,elapsed:Double):Int{
        require(clock.length()>0&&elapsed>=0&&elapsed.isFinite());val origin=seconds(clock.getJSONObject(0));var last=0
        for(i in 1 until clock.length()){if(seconds(clock.getJSONObject(i))-origin>elapsed)break;last=i};return last
    }
    private fun referenceDuration(proof:JSONObject):Double{
        val positions=proof.getJSONArray("positions");val durations=proof.getJSONArray("durations")
        return seconds(positions.getJSONObject(positions.length()-1))-seconds(positions.getJSONObject(0))+seconds(durations.getJSONObject(durations.length()-1))
    }
    fun run(c:Context,id:String,signal:CancellationSignal){
        // An unavailable sealed source must not prevent independent
        // development feedback, nor can development failure hide the sealed trial.
        var failure:Exception?=null
        for(partition in listOf("development","sealed"))try{runTrial(c,id,signal,partition)}
        catch(e:android.os.OperationCanceledException){throw e}catch(e:Exception){if(failure==null)failure=e}
        failure?.let{throw it}
    }
    private fun runTrial(c:Context,id:String,signal:CancellationSignal,partition:String){
        if(status(c,id,partition)?.optString("state")=="complete")return
        try{
            save(c,id,"running","Reopening the genuinely learned Animation candidate",partition=partition)
            val opening=NexusArtworkPrivateReview.open(c,id,signal);require(opening.pin.profile=="E04")
            val layout=NexusArtworkPrivateReview.read(c,opening,signal){native->
                JSONObject(native.request(JSONObject().put("method","nativeAnimationSequence").put("mode","inspect").put("expected",opening.pin.revision).toString()))
            }
            val w=layout.getInt("width");val h=layout.getInt("height");val frames=layout.getInt("frames")
            val row=checkNotNull(NexusNativeAcquisitionJobs.read(c,id));val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
            save(c,id,"running","Measuring a real independent video or GIF",partition=partition)
            val match=matched(c,g,w,h,frames,signal,partition)
            val reference=match?.reference?:reference(c,g,w,h,frames,signal,partition)
            val trialSeed=match?.seed?:p.digest(id+if(partition=="sealed")"/heldout-animation" else "/development-animation")
            save(c,id,"running","Animating only the independently retained opening image",partition=partition)
            val native=NexusArtworkPrivateReview.read(c,opening,signal){engine->
                val q=JSONObject().put("method","nativeAnimationSequence").put("mode","generate").put("expected",opening.pin.revision)
                    .put("instruction","Animate the action in the original illustration.").put("seed",trialSeed)
                    .put("anchor",p.hex(reference.rgba.first())).put("knowledge",JSONArray())
                JSONObject(engine.request(q.toString()))
            }
            require(native.getBoolean("sourceConditioned")&&native.getInt("splice")==0&&native.getInt("width")==w&&native.getInt("height")==h)
            val stride=Math.multiplyExact(Math.multiplyExact(w,h),4);val actual=NexusAnimationSequence.unpack(native.getString("orderedRgba"),stride*frames)
            require(NexusAnimationSequence.sha(actual)==native.getString("sha256"))
            val generated=List(frames){i->actual.copyOfRange(i*stride,(i+1)*stride)}
            // The producer clock is fixed independently of future reference
            // frames. Never retime the generated movie to hide onset/end or
            // cadence error. Compare real holds only on common elapsed time.
            val fps=24;val actualDuration=referenceDuration(reference.proof);val generatedDuration=frames.toDouble()/fps
            val common=(0 until frames).takeWhile{i->i.toDouble()/fps<actualDuration}
            val clockMetrics=if(common.size>=2)compare(common.map{i->reference.rgba[referenceFrame(reference.clocks,i.toDouble()/fps)]},generated.take(common.size),w,h,reference.support)else JSONObject().put("inconclusive",true)
            clockMetrics.put("referenceDurationSeconds",actualDuration).put("generatedDurationSeconds",generatedDuration)
                .put("durationDifferenceSeconds",generatedDuration-actualDuration).put("commonPresentationSamples",common.size).put("retimed",false)
            val metrics=compare(reference.rgba,generated,w,h,reference.support).put("clockAligned",clockMetrics)
            val observedFrames=common.map{i->reference.rgba[referenceFrame(reference.clocks,i.toDouble()/fps)]}
            if(common.size>=2){
                val current=NexusAnimationMatchedObservation.metrics(observedFrames,generated.take(common.size),w,h,reference.support)
                metrics.put("visibleClockAligned",current)
                match?.let{previous->
                    val priorCodec=NexusAnimationFrames(w,h,frames,fps)
                    val expected=NexusAnimationSequence.unpack(previous.prior.getString("orderedRgbaSha256"),32)
                    val oldFile=verifiedOutput(c,previous.id,signal,partition)
                    val old=priorCodec.open(oldFile,expected).use{reader->
                        buildList{repeat(frames){i->signal.throwIfCanceled();val frame=reader.next();if(i<common.size)add(frame)}}.also{reader.finish()}
                    }
                    val before=NexusAnimationMatchedObservation.metrics(observedFrames,old,w,h,reference.support)
                    metrics.put("matchedPredecessor",NexusAnimationMatchedObservation.compare(before,current)
                        .put("predecessorJob",previous.id).put("predecessorCandidate",previous.prior.getString("candidate"))
                        .put("sameOpeningSeedSourceClockAndCanvas",true).put("referenceSampleSha256",previous.prior.getString("referenceRgbaSha256")))
                }
            }
            // Retain the actual sampled original separately from the result.
            // Playback can compare the same source clock without inventing
            // an ideal future frame or repeatedly downloading the original.
            val referenceFile=File(trialDir(c,id,partition),"reference.rgba")
            val referenceBytes=ByteArray(Math.multiplyExact(stride,reference.rgba.size));reference.rgba.forEachIndexed{i,frame->frame.copyInto(referenceBytes,i*stride)}
            if(referenceFile.exists())require(referenceFile.canonicalFile==referenceFile&&referenceFile.isFile&&NexusAnimationSequence.sha(referenceFile.readBytes())==NexusAnimationSequence.sha(referenceBytes))
            else if(match!=null){
                // Immutable sampled source on the same private filesystem;
                // no duplicate physical allocation when hardlinks work.
                val retained=File(trialDir(c,match.id,partition),"reference.rgba")
                try{android.system.Os.link(retained.path,referenceFile.path)}catch(_:android.system.ErrnoException){NexusAnimationTakes.write(referenceFile,referenceBytes)}
                require(referenceFile.canonicalFile==referenceFile&&referenceFile.length()==referenceBytes.size.toLong())
            }else NexusAnimationTakes.write(referenceFile,referenceBytes)
            val output=File(trialDir(c,id,partition),"trial.apng");val codec=NexusAnimationFrames(w,h,frames,fps)
            if(output.exists())output.delete()
            val ordered=codec.write(output){writer->generated.forEach{signal.throwIfCanceled();writer.frame(it)}}
            codec.readback(output,ordered){signal.throwIfCanceled()}
            val encoded=MessageDigest.getInstance("SHA-256");output.inputStream().use{input->val bytes=ByteArray(131072);while(true){signal.throwIfCanceled();val n=input.read(bytes);if(n<0)break;encoded.update(bytes,0,n)}}
            val proof=JSONObject().put("candidate",opening.pin.sha).put("revision",opening.pin.revision).put("source",reference.proof)
                .put("metrics",metrics).put("width",w).put("height",h).put("frames",frames).put("orderedRgbaSha256",p.hex(ordered)).put("outputSha256",p.hex(encoded.digest())).put("outputBytes",output.length()).put("generatedFps",fps).put("referenceClockRetained",true)
                .put("referenceRgbaSha256",NexusAnimationSequence.sha(referenceBytes)).put("referenceRgbaBytes",referenceBytes.size)
                .put("trialSeed",trialSeed).put("qualityAccepted",false).put("published",false)
            save(c,id,"complete","Private independently sourced Animation trial retained",proof,partition)
        }catch(e:android.os.OperationCanceledException){throw e}
        catch(e:Exception){save(c,id,if(NexusGeometryHeldoutTrial.retryable(e))"waiting"else"blocked",e.message?:"Animation observation unavailable",partition=partition);throw e}
    }
    fun verifiedReference(c:Context,id:String,signal:CancellationSignal,partition:String="sealed"):List<ByteArray>?{
        val row=checkNotNull(status(c,id,partition));require(row.getString("state")=="complete");val proof=row.getJSONObject("observation")
        if(!proof.has("referenceRgbaSha256"))return null
        val source=proof.getJSONObject("source");require(source.getString("partition")==partition);val count=source.getInt("observedFrames");val stride=Math.multiplyExact(Math.multiplyExact(proof.getInt("width"),proof.getInt("height")),4)
        val size=Math.multiplyExact(stride,count);val file=File(trialDir(c,id,partition),"reference.rgba")
        require(file.canonicalFile==file&&file.isFile&&file.length()==size.toLong()&&proof.getInt("referenceRgbaBytes")==size)
        signal.throwIfCanceled();val bytes=file.readBytes();require(NexusAnimationSequence.sha(bytes)==proof.getString("referenceRgbaSha256"));signal.throwIfCanceled()
        return List(count){i->bytes.copyOfRange(i*stride,(i+1)*stride)}
    }
    fun verifiedOutput(c:Context,id:String,signal:CancellationSignal,partition:String="sealed"):File{
        val row=checkNotNull(status(c,id,partition));require(row.getString("state")=="complete")
        val proof=row.getJSONObject("observation");val f=File(trialDir(c,id,partition),"trial.apng")
        require(f.canonicalFile==f&&f.length()==proof.getLong("outputBytes")&&!proof.getBoolean("qualityAccepted"))
        val hash=MessageDigest.getInstance("SHA-256")
        f.inputStream().use{input->val buf=ByteArray(131072);while(true){signal.throwIfCanceled();val n=input.read(buf);if(n<0)break;hash.update(buf,0,n)}}
        require(p.hex(hash.digest())==proof.getString("outputSha256"));return f
    }
}
class NexusAnimationHeldoutTrialWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val id=inputData.getString("job")?:return Result.failure()
        return try{
            val c=applicationContext;val channel="nexus-animation-qualification"
            val manager=c.getSystemService(NotificationManager::class.java);manager.createNotificationChannel(NotificationChannel(channel,"Animation review",NotificationManager.IMPORTANCE_LOW))
            val note=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Asterion Animation").setContentText("Testing the learned motion").setOngoing(true).build()
            setForegroundAsync(ForegroundInfo(maxOf(1,id.take(7).toInt(16)),note,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get()
            NexusAnimationHeldoutTrial.run(c,id,signal);Result.success()}
        catch(e:android.os.OperationCanceledException){Result.retry()}catch(e:Exception){if(NexusGeometryHeldoutTrial.retryable(e))Result.retry()else Result.failure()}
    }
}


/** Ordinary Train can show the privately retained real candidate output
 * without forcing a technical journal review or claiming empirical release. */
@Composable internal fun NexusAnimationHeldoutPanel(enabled:Boolean){
    val app=LocalContext.current.applicationContext;val scope=rememberCoroutineScope()
    var job by remember{mutableStateOf<String?>(null)};var row by remember{mutableStateOf<JSONObject?>(null)}
    var picture by remember{mutableStateOf<Bitmap?>(null)};var actualPicture by remember{mutableStateOf<Bitmap?>(null)};var playing by remember{mutableStateOf(false)}
    var tick by remember{mutableIntStateOf(0)};var message by remember{mutableStateOf("")}
    LaunchedEffect(Unit){
        while(true){
            val current=withContext(Dispatchers.IO){NexusNativeAcquisitionJobs.records(app).firstOrNull{r->r.optString("targetDerivative")=="E04"&&
                r.optString("state")=="boundary"&&r.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optBoolean("signedCandidateReopened")==true}?.getString("id")}
            if(current!=job){job=current;picture=null;actualPicture=null;playing=false;tick++}
            row=withContext(Dispatchers.IO){current?.let{runCatching{NexusAnimationHeldoutTrial.status(app,it)}.getOrNull()}}
            delay(1800)
        }
    }
    val id=job?:return;val result=row
    val signal=remember(id,tick){CancellationSignal()};DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(id,tick,enabled){
        if(!playing||!enabled){playing=false;return@LaunchedEffect}
        try{
            val proof=checkNotNull(result).getJSONObject("observation")
            val file=withContext(Dispatchers.IO){NexusAnimationHeldoutTrial.verifiedOutput(app,id,signal)}
            val codec=NexusAnimationFrames(proof.getInt("width"),proof.getInt("height"),proof.getInt("frames"),proof.getInt("generatedFps"))
            val expected=NexusAnimationSequence.unpack(proof.getString("orderedRgbaSha256"),32)
            val reference=withContext(Dispatchers.IO){NexusAnimationHeldoutTrial.verifiedReference(app,id,signal)}
            val clock=proof.getJSONObject("source").getJSONArray("positions")
            fun bitmap(data:ByteArray):Bitmap{
                val pixels=IntArray(data.size/4){i->val at=i*4;((data[at+3].toInt() and 255) shl 24) or ((data[at].toInt() and 255) shl 16) or ((data[at+1].toInt() and 255) shl 8) or (data[at+2].toInt() and 255)}
                return Bitmap.createBitmap(pixels,codec.w,codec.h,Bitmap.Config.ARGB_8888)
            }
            withContext(Dispatchers.Default){codec.open(file,expected).use{reader->
                repeat(codec.count){i->ensureActive();signal.throwIfCanceled()
                    val frame=bitmap(reader.next());val source=reference?.let{bitmap(it[NexusAnimationHeldoutTrial.referenceFrame(clock,i.toDouble()/codec.fps)])}
                    withContext(Dispatchers.Main){picture=frame;actualPicture=source}
                    delay((1000.0/codec.fps).toLong().coerceAtLeast(1))
                };reader.finish()
            }}
        }catch(e:CancellationException){throw e}catch(e:Exception){message=e.message?:"The private trial could not be played"}finally{playing=false}
    }
    OutlinedCard(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp)){
            Text("Independent Animation trial",style=MaterialTheme.typography.titleMedium)
            Text(result?.optString("message")?:"Waiting for a verified private trial")
            if(result?.optString("state")=="complete"){
                val metrics=result.getJSONObject("observation").getJSONObject("metrics")
                Text("Observed animation motion: "+if(metrics.optBoolean("actualGeneratedMotionObserved"))"Yes" else "Not demonstrated")
                Text("Artistic quality and release approval remain separate.",style=MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    actualPicture?.let{frame->Column(Modifier.weight(1f)){Text("Original");Image(frame.asImageBitmap(),"Actual held-out original frame",modifier=Modifier.fillMaxWidth().aspectRatio(frame.width.toFloat()/frame.height))}}
                    picture?.let{frame->Column(Modifier.weight(1f)){Text("Generated");Image(frame.asImageBitmap(),"Private generated trial frame",modifier=Modifier.fillMaxWidth().aspectRatio(frame.width.toFloat()/frame.height))}}
                }
                TextButton(enabled=enabled,onClick={playing=!playing;tick++}){Text(if(playing)"Stop" else "Play private trial")}
            }else if(result?.optString("state")=="blocked")TextButton(enabled=enabled,onClick={scope.launch{withContext(Dispatchers.IO){NexusAnimationHeldoutTrial.enqueue(app,id,true)}}}){Text("Continue same trial")}
            if(message.isNotEmpty())Text(message)
        }
    }
}

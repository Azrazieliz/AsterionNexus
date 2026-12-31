package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Optional K02 procedure for the actual E05/E06 task. A selected Methodology
 * remains distinct from Artist/Character identity and the ordinary score.
 * Unsupported semantic actions stay pending. Never attribute independent
 * sound quality or intelligibility to the procedure planner. */
internal object NexusAudioMethodology {
    private val p=NexusCorpusProtocol
    const val POLICY="nexus.audio-methodology-execution/1"

    fun accepts(row:JSONObject,project:String)=row.optString("profile")=="K02"&&
        row.optBoolean("sourceProcedureAvailable")&&NexusKnowledgeCapabilities.current(row)&&
        row.optString("project").let{it.isBlank()||it==project}

    fun choices(c:Context,project:String,signal:CancellationSignal=CancellationSignal())=
        NexusKnowledgeFiles.entries(c,signal).filter{accepts(it,project)}

    fun identity(c:Context,row:JSONObject,project:String):JSONObject {
        require(accepts(row,project))
        NexusKnowledgeFiles.requireStudySelection(c,row)
        return JSONObject().apply{
            put("policy",POLICY)
            for(key in listOf("profile","namespace","revision","sha256","manifestChunk","writtenSourceSha256"))
                put(key,row.get(key))
        }
    }

    class Execution(private val authority:JSONObject,private val tracker:NexusMethodologyProduction.VisualExecution,
                    private val receiver:NexusPrivateReviewSource.Binding,private val native:NativePackage,
                    private val signal:CancellationSignal){
        private fun plan(args:JSONObject):JSONObject{
            signal.throwIfCanceled()
            return JSONObject(native.request(args.put("method","nativeMethodologyTask").put("expected",receiver.revision).toString()))
        }
        /** Initial pure bound operations are part of the authored work, not
         * the short-lived NativePackage. Recover exact successful results
         * after process death. Remaining deferred operations are rechecked
         * under current resources. Render observations are deliberately not
         * reused here: the new clock and final PCM must still be inspected. */
        fun boundSteps(c:Context,basis:String){
            if(!tracker.hasBoundOperations())return
            require(p.sha.matches(basis))
            val root=File(c.noBackupFilesDir.canonicalFile,"audio-methodology-progress")
            require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
            val identity=JSONObject().put("basis",basis).put("receiver",receiver.sha)
                .put("receiverRevision",receiver.revision).put("procedure",tracker.checkpoint().getString("sourceDigest"))
            val key=p.digest(identity)
            val file=AtomicFile(File(root,"$key.signed"))
            val lockFile=File(root,"$key.lock")
            require(lockFile.canonicalFile==lockFile)
            RandomAccessFile(lockFile,"rw").use{lock->
                (lock.channel.tryLock()?:error("Methodology progress in use")).use{
                    signal.throwIfCanceled()
                    NexusPhoneReview.loadLocal(file)?.let{previous->
                        require(p.same(previous.getJSONObject("identity"),identity))
                        tracker.restore(previous.getJSONObject("checkpoint"))
                    }
                    val prior=tracker.checkpoint()
                    tracker.runBindings(::plan)
                    val current=tracker.checkpoint()
                    if(!p.same(prior,current)||!file.baseFile.isFile)
                        NexusPhoneReview.saveLocal(file,JSONObject().put("identity",identity).put("checkpoint",current))
                }
            }
        }
        // A small explicit vocabulary for actual audio actions; no fuzzy
        // similarity or arbitrary free-form step treated as executable.
        private fun supported(step:String):Set<String> = when(step){
            "plan-sound-clock"->setOf(step,"plan sound clock","plan audio clock")
            "plan-voice-clock"->setOf(step,"plan voice clock","plan phrase clock")
            "render-sound"->setOf(step,"render sound","render-audio","render audio")
            "render-voice"->setOf(step,"render voice","render-audio","render audio")
            "measure-audio"->setOf(step,"measure audio","measure PCM","measure pcm")
            "verify-wave"->setOf(step,"verify wave","verify WAV","verify wav")
            else->setOf(step)
        }
        private fun ready(step:String):String?{
            val rows=tracker.guidance().getJSONArray("procedures")
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val ready=row.getJSONArray("readyUnderKnownFacts")
                if(row.getJSONArray("cycleOrDependentSteps").length()!=0||
                    (row.optJSONArray("reportedCompletionConflicts")?.length()?:0)!=0)continue
                for(j in 0 until ready.length()){
                    val exact=ready.getString(j)
                    if(exact in supported(step)&&!tracker.hasBinding(row.getJSONArray("procedureSourceSpan"),exact))return exact
                }
            }
            return null
        }
        fun observe(step:String,evidence:JSONObject,facts:JSONObject) {
            tracker.advanceObserved(ready(step)?:step,p.copy(evidence).put("observedAudioOperation",step),facts,::plan)
        }
        fun finish(file:File,waveSha:String,frames:Long,rate:Int,channels:Int):JSONObject {
            require(p.sha.matches(waveSha)&&file.isFile&&frames>0&&rate>0&&channels>0)
            observe(if(receiver.profile=="E05")"render-sound" else "render-voice",
                JSONObject().put("waveSha256",waveSha).put("frames",frames),
                JSONObject().put("waveAvailable",true).put("frames",frames).put("sampleRate",rate)
                    .put("channels",channels).put("durationSeconds",frames.toDouble()/rate))
            // Actual requested operations execute in readiness order. Never
            // complete a review of sound by its render receipt alone.
            while(true){
                signal.throwIfCanceled()
                val before=tracker.completedCount()
                when{
                    ready("measure-audio")!=null->{
                        val sample=NexusResultSamples.fullWave(file,1,signal::throwIfCanceled)
                        require(sample.framesPerChannel==frames&&sample.wave.rate==rate&&sample.wave.channels==channels)
                        val facts=JSONObject().put("peakAmplitude",sample.wave.peaks.single().toDouble())
                            .put("rmsAmplitude",sample.rms.single().toDouble())
                            .put("fullScaleSamples",sample.fullScaleSamples).put("measuredAudio",true)
                        observe("measure-audio",p.copy(facts).put("waveSha256",waveSha),facts)
                    }
                    ready("verify-wave")!=null->{
                        val fmt=RandomAccessFile(file,"r").use(NexusPcmEdit::inspect)
                        require(fmt.frames==frames&&fmt.rate==rate&&fmt.channels==channels&&fmt.bits==24)
                        val digest=MessageDigest.getInstance("SHA-256")
                        file.inputStream().buffered().use{input->
                            val bytes=ByteArray(128*1024)
                            while(true){signal.throwIfCanceled();val n=input.read(bytes);if(n<0)break;if(n>0)digest.update(bytes,0,n)}
                        }
                        require(p.hex(digest.digest())==waveSha)
                        observe("verify-wave",JSONObject().put("waveSha256",waveSha).put("bytes",file.length()),
                            JSONObject().put("waveVerified",true).put("pcmBits",fmt.bits))
                    }
                    else->break
                }
                // A later authored observation may require another actual
                // measurement or verification, after an intervening bound
                // step. Do not globally suppress it just because the first
                // physical operation already ran. Stop on no graph progress.
                if(tracker.completedCount()<=before)break
            }
            return JSONObject().put("schema",POLICY).put("authority",authority)
                .put("waveSha256",waveSha).put("procedureExecution",tracker.receipt())
                .put("independentlyAccepted",false)
        }
    }

    fun prepare(c:Context,row:JSONObject,authority:JSONObject,receiver:NexusPrivateReviewSource.Binding,
                native:NativePackage,facts:JSONObject,signal:CancellationSignal):Execution{
        require(receiver.profile in setOf("E05","E06"))
        val source=NexusWritingMethodologyCooperation.source(c,row,signal)
        val authored=source.getJSONObject("writtenPolicy").getString("source")
        val digest=authority.getString("writtenSourceSha256")
        val intent=source.getJSONObject("authoredProcedureIntent")
        require(p.digest(authored)==digest&&intent.getString("sourceRoot")==digest&&
            intent.getString("schema")=="asterion.creator-authored-procedure-synthesis/3")
        require(listOf("profile","namespace","revision","sha256","manifestChunk").all{source.get(it)==authority.get(it)})
        val input=JSONObject().put("facts",p.copy(facts).put("executable",receiver.profile).put("phase","production"))
            .put("completed",JSONArray())
        val plan=NexusVisualKnowledge.read(c,NexusKnowledgeFiles.binding(row),signal){method->
            val result=JSONObject(method.request(JSONObject().put("method","nativeInvoke")
                .put("operation",NexusMethodologyProduction.OPERATION).put("inputs",input).toString()))
            require(result.getString("namespace")==authority.getString("namespace")&&result.getString("revision")==authority.getString("revision"))
            result.getJSONObject("result")
        }
        signal.setOnCancelListener(native::cancel)
        signal.throwIfCanceled()
        val context=NexusMethodologyProduction.context(plan,authority,input,digest)
        val wire=JSONObject().put("source",authored).put("intent",intent).put("authority",authority).put("input",input).put("procedureAlternatives",source.optJSONArray("procedureAlternatives")?:JSONArray())
        return Execution(authority,NexusMethodologyProduction.VisualExecution(wire,context),receiver,native,signal)
    }

    fun verify(record:JSONObject,authority:JSONObject){
        require(p.same(record.getJSONObject("audioMethodology"),authority))
        val receipt=record.getJSONObject("audioMethodologyExecution")
        require(receipt.getString("schema")==POLICY&&p.same(receipt.getJSONObject("authority"),authority)&&
            receipt.getString("waveSha256")==record.getString("waveSha256")&&!receipt.getBoolean("independentlyAccepted"))
    }
}

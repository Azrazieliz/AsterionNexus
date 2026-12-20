package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject

/** Both the reviewer and Studio open the same signed original-file slot.
 * Do not send a filename, thumbnail, expected identity or canonical target. */
internal object NexusIdentificationEvidence {
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    fun layout(native:NativePackage,pin:NexusPrivateReviewSource.Binding):JSONObject {
        require(pin.profile=="E08"&&pin.kind=="integrated")
        val request=JSONObject().put("method","nativeIdentificationEvidence").put("expected",pin.revision).put("mode","inspect")
        return JSONObject(native.request(request.toString())).also{
            require(it.getString("schema")=="asterion.identification-route/1"&&it.getString("operation")=="produce/identification"&&
                it.getString("namespace")==pin.namespace&&it.getString("revision")==pin.revision&&!it.getBoolean("canonicalWrite")&&
                it.getLong("maximumBytes")>0&&it.getLong("maximumBrief")>0)
        }
    }
    fun maximum(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal)=
        NexusVisualKnowledge.read(c,pin,signal){layout(it,pin).getLong("maximumBytes")}

    fun <T> capture(c:Context,uri:Uri,dir:File,maximum:Long,signal:CancellationSignal,block:(File,JSONObject)->T):T {
        require(maximum>0&&dir.isDirectory&&dir.canonicalFile==dir)
        val file=File.createTempFile("observed-",".pending",dir)
        try {
            val copied=FileOutputStream(file).use{out->
                val snapshot=requireNotNull(c.contentResolver.openInputStream(uri)){"Cannot open the selected original"}.use{input->
                    NexusIdentificationOriginal.copy(input,out,maximum,signal::throwIfCanceled){count,block->
                        if(count%(4L shl 20)<block){
                            require(NexusPhoneBudget.spendable(dir)>=minOf(4L shl 20,maximum-count)){"Preserve room for the original"}
                        }
                    }
                }
                signal.throwIfCanceled()
                out.fd.sync()
                snapshot
            }
            val count=copied.size
            val shape=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeFile(file.path,shape)
            require(count>0&&shape.outWidth>0&&shape.outHeight>0&&shape.outMimeType in setOf("image/png","image/jpeg","image/webp")){
                "Select a complete PNG, JPEG or WebP original"
            }
            signal.throwIfCanceled()
            val observation=JSONObject().put("sha256",p.hex(copied.digest)).put("size",count).put("mime",shape.outMimeType)
                .put("height",shape.outHeight).put("width",shape.outWidth)
            return block(file,observation)
        } finally { file.delete() }
    }

    data class SavedObservation(val output:NexusIntegratedResults.Saved,val message:String)

    data class CoreObservation(val producerSha:String,val sourceSha:String,val taskSha:String,
                               val observation:SavedObservation,val receiptSha:String)

    fun verifyCoreProducer(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,current:()->Unit):Long{
        signal.throwIfCanceled();current()
        require(NexusControlAssetWork.general(c,"E08")==pin){"The approved general Identification edition changed."}
        val maximumBytes=NexusVisualKnowledge.read(c,pin,signal){native->layout(native,pin).getLong("maximumBytes")}
        signal.throwIfCanceled();current()
        require(NexusControlAssetWork.general(c,"E08")==pin){"The approved general Identification edition changed."}
        return maximumBytes
    }

    /** Core supplies only the original it has already resolved and scoped.
     * An independently opened K01 must name those bytes and the instruction.
     * The native result is evidence, not a Core tag or aesthetic prediction. */
    fun observeExact(c:Context,pin:NexusPrivateReviewSource.Binding,originalFile:File,
                     original:NexusCoreAnalysisContract.Original,signal:CancellationSignal,current:()->Unit):CoreObservation?{
        fun stillCurrent(){
            signal.throwIfCanceled();current()
            require(NexusControlAssetWork.general(c,"E08")==pin){"The approved general Identification edition changed."}
        }
        stillCurrent()
        val signed=NexusSignedIdentification.exactTask(NexusSignedIdentification.options(c,"",signal),original.sha,original.bytes)
            ?:return null
        stillCurrent()
        require(originalFile.absoluteFile==originalFile.canonicalFile&&originalFile.isFile&&originalFile.length()==original.bytes){
            "Core's exact original is no longer available."
        }
        val maximum=maximum(c,pin,signal)
        require(original.bytes in 1..maximum){"The original exceeds the signed Identification input limit."}
        NexusSignedIdentification.verifyOriginal(c,"",signed,signal,::stillCurrent)
        stillCurrent()
        val saved=observeWith(c,pin,"",signed.brief,null,signal,signed,::stillCurrent){max,consume->
            require(original.bytes in 1..max && originalFile.length()==original.bytes)
            val snapshot=originalFile.inputStream().buffered().use{input->
                NexusIdentificationOriginal.copy(input,object:OutputStream(){
                    override fun write(value:Int)=Unit
                    override fun write(bytes:ByteArray,offset:Int,count:Int)=Unit
                },original.bytes,signal::throwIfCanceled){_,_->}
            }
            stillCurrent()
            require(snapshot.size==original.bytes&&p.hex(snapshot.digest)==original.sha&&originalFile.length()==original.bytes){
                "The stage no longer contains Core’s exact original."
            }
            val shape=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeFile(originalFile.path,shape)
            require(shape.outWidth>0&&shape.outHeight>0&&shape.outMimeType==original.mime){
                "Core's staged original is not the signed native image input."
            }
            consume(originalFile,JSONObject().put("sha256",original.sha).put("size",original.bytes).put("mime",original.mime)
                .put("height",shape.outHeight).put("width",shape.outWidth))
        }
        stillCurrent()
        val output=saved.output
        val proof=JSONObject().put("schema","nexus.core-e08-observation/1").put("producer",pin.sha)
            .put("revision",pin.revision).put("signedTask",signed.pin.sha).put("sourceSha256",original.sha)
            .put("size",original.bytes).put("mime",original.mime).put("retained",output.locator)
            .put("outputSha256",output.sha).put("identity","deferred-review")
        return CoreObservation(pin.sha,original.sha,signed.pin.sha,saved,p.digest(proof))
    }

    fun observe(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,uri:Uri,brief:String,
                permit:String?,signal:CancellationSignal,signed:NexusSignedIdentification.Task?=null):SavedObservation=
        observeWith(c,pin,project,brief,permit,signal,signed){max,consume->
            capture(c,uri,c.cacheDir.canonicalFile,max,signal,consume)
        }

    private fun observeWith(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,brief:String,
                            permit:String?,signal:CancellationSignal,signed:NexusSignedIdentification.Task?,
                            scopedCurrent:()->Unit={},acquire:(Long,(File,JSONObject)->SavedObservation)->SavedObservation)
        :SavedObservation=NexusPhoneBudget.exclusive(c,signal){
        val route=NexusMeasuredProduction.current(c,pin,permit)
        val pins=store.productionKnowledge(c,pin)
        val rules=if(pins!=null&&pins.length()>0)NexusJointActivation.production(c,pin,pins,signal) else JSONArray()
        fun current(){
            scopedCurrent()
            NexusPhoneBudget.ready(c,signal)
            if (signed!=null) {
                check(permit==null && brief==signed.brief)
                NexusSignedIdentification.requireSelected(c,signed.pin,project)
            }
            route?.check(c)
            require(p.same(pins?:JSONObject(),store.productionKnowledge(c,pin)?:JSONObject())){
                "Character references changed. Reopen Identification."
            }
        }
        current()
        if(route!=null){
            if(route.spatialOnly)require((pins==null||pins.length()==0)&&rules.length()==0){
                "This independent review covers spatial evidence without comparison Characters."
            }else require(rules.length()>=2){"Reopen the reviewed Character roster."}
        }
        NexusVisualKnowledge.read(c,pin,signal){native->
            val contract=layout(native,pin)
            require(brief.isNotBlank()&&p.utf8(brief).size<=contract.getLong("maximumBrief")){"Shorten the observation brief."}
            val max=contract.getLong("maximumBytes")
            acquire(max){file,row->
                require(signed==null || (row.getString("sha256")==signed.sha && row.getLong("size")==signed.size)) {
                    "The staged original does not match the signed task."
                }
                // Keep the measured route's opaque-image admission without reopening
                // the provider or substituting the review projection for native input.
                if(route!=null)NexusProductionComparison.localizationTensor(
                    NexusVisualKnowledge.stagedIdentificationProjection(c,file,row,signal))
                val input=JSONObject().put("method","nativeImport").put("path",file.path).put("mime",row.getString("mime"))
                    .put("filename","original").put("maximumBytes",max).put("purpose","host-selected production input")
                    .put("expectedBytes",row.getLong("size")).put("expectedSha256",row.getString("sha256"))
                current()
                val original=JSONObject(native.request(input.toString()))
                require(original.getString("state")=="observed_input"&&original.getString("sha256")==row.getString("sha256")&&
                    original.getLong("size")==row.getLong("size")&&original.getString("mime")==row.getString("mime"))
                val request=JSONObject().put("method","nativeIdentificationEvidence").put("mode","observe")
                    .put("expected",pin.revision).put("brief",brief).put("knowledge",rules).put("original",original)
                current()
                val result=JSONObject(native.request(request.toString()))
                require(p.same(result.getJSONObject("evidenceRoute"),contract)&&result.getString("sourceSha256")==row.getString("sha256")&&
                    !result.getBoolean("qualityAccepted")&&!result.getBoolean("canonicalWrite"))
                if(route?.spatialOnly==true)require(result.getJSONArray("appearanceSupport").length()==0){
                    "Unexpected Character comparison on a spatial-only route."
                }
                route?.mark(result)
                if(signed!=null)result.put("signedTask",JSONObject().put("namespace",signed.pin.namespace)
                    .put("revision",signed.pin.revision).put("sha256",signed.pin.sha).put("instructionSha256",p.digest(signed.brief)))
                current()
                val delivery=NexusIntegratedResults.Delivery(pin,project)
                NexusIntegratedResults.retain(c,pin,native,result.toString(),signal,delivery)
                val saved=NexusIntegratedResults.savedIdentification(c,pin,delivery,original,signal)
                val support=result.getJSONArray("appearanceSupport").length()
                val message=when {
                    rules.length()==0->"Spatial evidence saved. No approved Character roster was compared."
                    support==0->"Spatial evidence saved. No appearance fell within the observed variations."
                    else->"Evidence saved. $support of "+rules.length()+" references fit the observed appearance. Identity remains undecided."
                }
                SavedObservation(saved,message)
            }
        }
    }
}

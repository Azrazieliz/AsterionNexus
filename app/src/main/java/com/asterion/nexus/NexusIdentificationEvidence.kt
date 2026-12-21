package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import java.io.File
import java.io.FileOutputStream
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

    fun observe(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,uri:Uri,brief:String,
                permit:String?,signal:CancellationSignal,signed:NexusSignedIdentification.Task?=null,
                commitSigned:((()->Unit)->Unit)?=null,checkSigned:()->Unit={}):SavedObservation=NexusPhoneBudget.exclusive(c,signal){
        require((signed==null)==(commitSigned==null))
        if(signed!=null)require(permit==null&&signed.receiverSha==pin.sha&&signed.project==project&&signed.brief==brief)
        val route=NexusMeasuredProduction.current(c,pin,permit)
        val pins=if(signed==null)store.productionKnowledge(c,pin)else null
        val rules=if(pins!=null&&pins.length()>0)NexusJointActivation.production(c,pin,pins,signal) else JSONArray()
        fun current(){
            NexusPhoneBudget.ready(c,signal)
            route?.check(c)
            if(signed==null)require(p.same(pins?:JSONObject(),store.productionKnowledge(c,pin)?:JSONObject())){
                "Character references changed. Reopen Identification."
            }else{
                signed.checkTime()
                checkSigned()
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
            capture(c,uri,c.cacheDir.canonicalFile,max,signal){file,row->
                if(signed!=null)require(row.get("sha256")==signed.original.sha&&
                    row.getLong("size")==signed.original.bytes&&row.get("mime")==signed.original.mime){
                    "The complete image differs from the signed Identification task."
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
                current()
                val delivery=NexusIntegratedResults.Delivery(pin,project,signedIdentification=signed,
                    checkSignedIdentification=::current,commitSignedIdentification=commitSigned)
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

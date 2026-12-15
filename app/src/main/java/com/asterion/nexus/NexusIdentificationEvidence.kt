package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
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
        val digest=MessageDigest.getInstance("SHA-256")
        var count=0L
        try {
            FileOutputStream(file).use{out->
                requireNotNull(c.contentResolver.openInputStream(uri)){"Cannot open the selected original"}.use{input->
                    val buffer=ByteArray(65536)
                    while(true){
                        signal.throwIfCanceled()
                        val n=input.read(buffer)
                        if(n<0)break
                        require(n>0&&n<=maximum-count){"This edition accepts at most $maximum original bytes. No thumbnail was substituted."}
                        if(count%(4L shl 20)<buffer.size){
                            require(NexusPhoneBudget.spendable(dir)>=minOf(4L shl 20,maximum-count)){"Preserve room for the original"}
                        }
                        out.write(buffer,0,n)
                        digest.update(buffer,0,n)
                        count+=n
                    }
                }
                out.fd.sync()
            }
            val shape=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeFile(file.path,shape)
            require(count>0&&shape.outWidth>0&&shape.outHeight>0&&shape.outMimeType in setOf("image/png","image/jpeg","image/webp")){
                "Select a complete PNG, JPEG or WebP original"
            }
            signal.throwIfCanceled()
            val observation=JSONObject().put("sha256",p.hex(digest.digest())).put("size",count).put("mime",shape.outMimeType)
                .put("height",shape.outHeight).put("width",shape.outWidth)
            return block(file,observation)
        } finally { file.delete() }
    }

    fun observe(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,uri:Uri,brief:String,
                permit:String?,signal:CancellationSignal):String=NexusPhoneBudget.exclusive(c,signal){
        val route=NexusMeasuredProduction.current(c,pin,permit)
        val pins=store.productionKnowledge(c,pin)
        val rules=if(pins!=null&&pins.length()>0)NexusJointActivation.production(c,pin,pins,signal) else JSONArray()
        fun current(){
            NexusPhoneBudget.ready(c,signal)
            route?.check(c)
            require(p.same(pins?:JSONObject(),store.productionKnowledge(c,pin)?:JSONObject())){
                "Character references changed. Reopen Identification."
            }
        }
        current()
        val reviewedOriginal=if(route==null)null else{
            if(route.spatialOnly)require((pins==null||pins.length()==0)&&rules.length()==0){
                "This independent review covers spatial evidence without comparison Characters."
            }else require(rules.length()>=2){"Reopen the reviewed Character roster."}
            val view=NexusVisualKnowledge.projection(c,uri,signal)
            NexusProductionComparison.localizationTensor(view)
            view.getString("sha256")
        }
        NexusVisualKnowledge.read(c,pin,signal){native->
            val contract=layout(native,pin)
            require(brief.isNotBlank()&&p.utf8(brief).size<=contract.getLong("maximumBrief")){"Shorten the observation brief."}
            val max=contract.getLong("maximumBytes")
            capture(c,uri,c.cacheDir.canonicalFile,max,signal){file,row->
                require(reviewedOriginal==null||reviewedOriginal==row.getString("sha256")){"The selected original changed. Pick it again."}
                val input=JSONObject().put("method","nativeImport").put("path",file.path).put("mime",row.getString("mime"))
                    .put("filename","original").put("maximumBytes",max).put("purpose","host-selected production input")
                    .put("expectedBytes",row.getLong("size")).put("expectedSha256",row.getString("sha256"))
                current()
                val original=JSONObject(native.request(input.toString()))
                require(original.getString("state")=="observed_input"&&original.getString("sha256")==row.getString("sha256"))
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
                NexusIntegratedResults.retain(c,pin,native,result.toString(),signal,NexusIntegratedResults.Delivery(pin,project))
                val support=result.getJSONArray("appearanceSupport").length()
                when {
                    rules.length()==0->"Spatial evidence saved. No approved Character roster was compared."
                    support==0->"Spatial evidence saved. No appearance fell within the observed variations."
                    else->"Evidence saved. $support of "+rules.length()+" references fit the observed appearance. Identity remains undecided."
                }
            }
        }
    }
}

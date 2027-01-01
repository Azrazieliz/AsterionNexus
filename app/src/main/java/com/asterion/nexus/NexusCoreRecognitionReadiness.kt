package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.Log
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.StandaloneRuntime
import java.util.concurrent.atomic.AtomicBoolean

/** First ordinary Automation preparation, not a model selector or training
 * entry point. Recover only actual previously admitted signed E08 packages
 * and the existing signed K07 read authority. A missing package or ambiguous
 * retained candidate cannot manufacture trust or recognition competence. */
internal object NexusCoreRecognitionReadiness {
    private val running=AtomicBoolean(false)
    private data class Attempt(val key:String,val retryAt:Long,val state:String)
    @Volatile private var last:Attempt?=null
    private fun key(c:Context):String{
        val pin=runCatching{NexusIntegratedExecutables.coreRecognitionPin(c)}.getOrNull()
        return listOf(pin?.sha.orEmpty(),pin?.revision.orEmpty(),
            NexusPhoneBudget.generation("E08").toString(),NexusPhoneBudget.generation("K07").toString()).joinToString(":")
    }
    fun signedProductionKnownAbsent(c:Context,pin:NexusPrivateReviewSource.Binding):Boolean{
        val prefs=c.getSharedPreferences("nexus-native-recognition-readiness",Context.MODE_PRIVATE)
        return prefs.getString("signedPin",null)==pin.sha+":"+pin.revision&&prefs.getBoolean("signedContinuationAbsent",false)
    }
    fun request(c:Context,changed:Boolean=false){
        val app=c.applicationContext
        if(changed)last=null
        val controls=com.ailm.android.runtime.NexusAutomationPolicy
        if(!controls.enabled(app,com.ailm.android.runtime.NexusAutomationPolicy.Feature.RECOGNITION)&&
            !controls.enabled(app,com.ailm.android.runtime.NexusAutomationPolicy.Feature.JUNK))return
        if(!running.compareAndSet(false,true))return
        kotlin.concurrent.thread(name="nexus-native-recognition-readiness",isDaemon=true){
            // Do not block application startup or catalogue scans on the
            // profile lock even to inspect the candidate fingerprint.
            val initialKey=key(app)
            val now=SystemClock.elapsedRealtime()
            if(last?.let{it.key==initialKey&&it.retryAt>now}==true){
                running.set(false)
                return@thread
            }
            val signal=CancellationSignal()
            var status="waiting-signed-recognition"
            var signedPin:String?=null
            var absent=false
            try{
                val chosen=NexusIntegratedExecutables.coreRecognitionPin(app)
                if(chosen==null){
                    if(NexusRawOrdinaryE08Motifs.semanticSelection(app)!=null){
                        status=if(NexusRawOrdinaryE08Motifs.semanticModelsAvailable(app))
                            "ordinary held-qualified semantic candidates ready"
                        else "ordinary unqualified appearance proposals ready; semantic learning continues"
                        StandaloneRuntime.ownerArtworkAnalysisChoiceChanged();return@thread
                    }
                    status=if(NexusIntegratedExecutables.hasIndexedGeneralSource(app,"E08"))
                        "several retained E08 editions or unusable exact authority" else "no authorized signed E08 edition retained"
                    return@thread
                }
                signedPin=chosen.sha+":"+chosen.revision
                val reopened=NexusIntegratedExecutables.reopenSavedGeneralEdition(app,"E08",signal)
                    ?:error("Exact previously authorized E08 edition could not be reopened")
                check(!reopened.candidate&&reopened.binding==chosen)
                val engine=NexusCoreRecognitionNative(app)
                // The exact regular production opener independently checks
                // the K07 signed cooperation and current E08 grant. Initial
                // observation-only editions do not masquerade as production.
                if(!engine.hasAcquiredContinuation(signal)){
                    absent=true
                    status="authorized E08 observation edition retained; qualified Identification continuation absent"
                    app.getSharedPreferences("nexus-native-recognition-readiness",Context.MODE_PRIVATE).edit()
                        .putString("signedPin",signedPin).putBoolean("signedContinuationAbsent",true).commit()
                    if(NexusRawOrdinaryE08Motifs.semanticSelection(app)!=null){
                        status=if(NexusRawOrdinaryE08Motifs.semanticModelsAvailable(app))
                            "ordinary held-qualified semantic candidates ready"
                        else "ordinary unqualified appearance proposals ready; semantic learning continues"
                        StandaloneRuntime.ownerArtworkAnalysisChoiceChanged()
                    }
                    return@thread
                }
                app.getSharedPreferences("nexus-native-recognition-readiness",Context.MODE_PRIVATE).edit()
                    .putString("signedPin",signedPin).putBoolean("signedContinuationAbsent",false).commit()
                val selected=engine.selection() as? CoreOwnerArtworkAnalysis.Selection.Selected
                    ?:error("Exact E08 recognition selection unavailable")
                val proofKey=key(app)
                val maximum=engine.verify(selected.ref,signal,signal::throwIfCanceled)
                check(maximum>0&&key(app)==proofKey){"Native recognition authority changed during preparation"}
                status="ready"
                StandaloneRuntime.ownerArtworkRecognitionKnowledgeChanged()
            }catch(failure:Exception){
                status="signed E08/K07 preparation deferred: "+failure.message.orEmpty().take(180)
                Log.w("NexusAutomation","Native recognition readiness pending",failure)
            }catch(failure:LinkageError){
                status="native E08 runtime unavailable"
                Log.w("NexusAutomation","Native recognition runtime pending",failure)
            }finally{
                val finalKey=key(app)
                // Only recovery diagnostics, no user model selection or labels.
                app.getSharedPreferences("nexus-native-recognition-readiness",Context.MODE_PRIVATE).edit()
                    .putString("state",status).putLong("observedAt",System.currentTimeMillis())
                    .apply{if(signedPin!=null&&(absent||status=="ready"))putString("signedPin",signedPin).putBoolean("signedContinuationAbsent",absent)}
                    .apply()
                last=Attempt(finalKey,if(status=="ready")Long.MAX_VALUE else
                    SystemClock.elapsedRealtime()+5L*60_000L,status)
                running.set(false)
            }
        }
    }
}

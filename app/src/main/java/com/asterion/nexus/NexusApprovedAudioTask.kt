package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.atomic.AtomicInteger

/** The normal Run owns just the selected task. It cannot enroll Knowledge,
 * improvise a missing score or use a reviewed mode. It can reopen only the
 * separately signed Knowledge authorized for this exact task. */
internal object NexusApprovedAudioTask {
    private val p=NexusCorpusProtocol
    private fun clock()=System.currentTimeMillis()/1000L
    private fun receiver(pin:NexusPrivateReviewSource.Binding)=
        NexusAudioTaskContract.Receiver(pin.profile,pin.namespace,pin.revision,pin.sha)
    private fun currentReceiver(c:Context,pin:NexusPrivateReviewSource.Binding):String{
        require(NexusControlAssetWork.general(c,pin.profile)==pin){"Reopen the exact current audio edition."}
        val setup=NexusIntegratedExecutables.retained(c,pin).also{require(!it.candidate)}.admission
        return p.digest(JSONObject().put("trust",setup.trust).put("resources",setup.resources)
            .put("maximumStoreBytes",setup.maximumStoreBytes))
    }
    private fun observe(native:NativePackage,pin:NexusPrivateReviewSource.Binding,project:String,
                        stage:NexusSignedCarrierStage,signal:CancellationSignal):NexusAudioTaskContract.Verified{
        signal.throwIfCanceled()
        val descriptor=stage.descriptor()
        val q=JSONObject().put("method","nexusSignedTask").put("expected",pin.revision).put("project",project)
            .put("carrier",descriptor)
        val r=JSONObject(native.request(q.toString()))
        signal.throwIfCanceled()
        return NexusAudioTaskContract.read(r,NexusAudioTaskContract.Source.read(p.copy(descriptor).apply{remove("path")}),
            receiver(pin),project,clock())
    }
    private fun voiceRow(c:Context,source:NexusAudioTaskContract.Source,project:String):JSONObject{
        val store=NexusKnowledgeFiles
        val row=store.resolve(c,source.namespace,source.sha)
        val pin=store.requireStudySelection(c,row)
        val exact=NexusAudioTaskContract.Source(pin.profile,pin.namespace,pin.revision,pin.sha,pin.bytes,row.getString("manifestChunk"))
        require(exact==source&&row.optString("project").let{it.isEmpty()||it==project}&&NexusVisualKnowledge.accepts(row,"E06")){
            "The exact approved K01 vocal evidence is no longer selected or available."
        }
        return row
    }

    private fun artistRow(c:Context,source:NexusAudioTaskContract.Source,project:String):JSONObject{
        val store=NexusKnowledgeFiles
        val row=store.resolve(c,source.namespace,source.sha)
        val pin=store.requireStudySelection(c,row)
        val exact=NexusAudioTaskContract.Source(pin.profile,pin.namespace,pin.revision,pin.sha,pin.bytes,row.getString("manifestChunk"))
        require(exact==source&&row.optString("project").let{it.isEmpty()||it==project}&&NexusVisualKnowledge.accepts(row,"E05")){
            "The exact approved K05 Artist condition is no longer available."
        }
        return row
    }

    /** Only one coroutine may own the snapshot. Disposal revokes the UI
     * request immediately but leaves the file alive until the reader exits. */
    class Ready internal constructor(private val stage:NexusSignedCarrierStage, private val pin:NexusPrivateReviewSource.Binding,
                                     private val selected:NexusAudioTaskContract.Verified,private val opening:String):Closeable{
        private val state=AtomicInteger(0)
        fun summary():String=when(val plan=selected.plan){
            is NexusAudioTaskContract.Plan.Sound->"${plan.score.size} score sections · ${plan.bpm} BPM · ${plan.beats} beats · ${plan.bars} bars per section"+
                if(selected.artist!=null)" · Artist condition" else ""
            is NexusAudioTaskContract.Plan.Voice->"${plan.phrases.size} vocal phrases · ${plan.pauseMs} ms between phrases"
        }+" · "+selected.fingerprint.take(10)

        override fun close(){
            while(true)when(val value=state.get()){
                0->if(state.compareAndSet(value,3)){stage.close();return}
                1->if(state.compareAndSet(value,2))return
                else->return
            }
        }
        private inline fun <T> useStage(work:()->T):T{
            check(state.compareAndSet(0,1)){"This audio task is no longer selected."}
            try{return work()}finally{
                if(!state.compareAndSet(1,0)&&state.compareAndSet(2,3))stage.close()
            }
        }

        fun run(c:Context,signal:CancellationSignal,report:(String)->Unit):NexusIntegratedResults.Saved=useStage{
            NexusPhoneBudget.exclusive(c,signal){
                val authority=RunAuthority(pin,selected,opening,stage){state.get()==1}
                authority.current(c,pin,selected.project,signal)
                NexusVisualKnowledge.read(c,pin,signal){authority.verifyNative(it,signal)}
                val saved=when(val plan=selected.plan){
                    is NexusAudioTaskContract.Plan.Sound->NexusArrangement.run(c,pin,plan.instruction,plan.score,plan.bpm,plan.beats,
                        plan.bars,plan.seed,authority.artist(c,signal),signal,project=selected.project,approvedTask=authority,progress=report)
                    is NexusAudioTaskContract.Plan.Voice->NexusVoicePhrases.produce(c,pin,plan.script,plan.seed,plan.pauseMs,
                        authority.voice(c,signal),false,signal,project=selected.project,literalText=true,approvedTask=authority,progress=report)
                }
                val (actual,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved))
                require(actual==saved&&actual.profile==pin.profile&&actual.revision==pin.revision&&actual.namespace==pin.namespace&&
                    actual.producer==pin.sha&&actual.project.orEmpty()==selected.project&&actual.mime=="audio/wav")
                NexusIntegratedResults.verify(file,actual,signal)
                actual
            }
        }
    }

    class RunAuthority internal constructor(private val pin:NexusPrivateReviewSource.Binding,
        private val selected:NexusAudioTaskContract.Verified,private val opening:String,
        private val stage:NexusSignedCarrierStage,private val held:()->Boolean){
        fun witness()=selected.witness()
        fun current(c:Context,actual:NexusPrivateReviewSource.Binding,project:String?,signal:CancellationSignal){
            signal.throwIfCanceled()
            require(held()&&actual==pin&&project.orEmpty()==selected.project)
            stage.requireCurrent(c)
            selected.current(clock())
            require(currentReceiver(c,actual)==opening){"The audio task approval policy changed. Choose the Knowledge again."}
            selected.voice?.let{voiceRow(c,it,selected.project)}
            selected.artist?.let{artistRow(c,it,selected.project)}
            signal.throwIfCanceled()
        }
        fun verifyNative(native:NativePackage,signal:CancellationSignal){
            require(held())
            require(observe(native,pin,selected.project,stage,signal)==selected){"The exact signed audio task changed."}
        }
        fun artist(c:Context,signal:CancellationSignal):JSONObject?{
            current(c,pin,selected.project,signal)
            return selected.artist?.let{artistRow(c,it,selected.project)}
        }
        fun sound(brief:String,lines:List<String>,bpm:Int,beats:Int,bars:Int,seed:String){
            require(selected.plan==NexusAudioTaskContract.Plan.Sound(brief,lines,bpm,beats,bars,seed))
        }
        fun soundCondition(conditions:JSONArray){
            val exact=selected.artist
            if(exact==null){require(conditions.length()==0);return}
            require(conditions.length()==1){"The approved Sound task uses one independent Artist condition."}
            val condition=conditions.getJSONObject(0)
            require(condition.getString("profile")==exact.profile&&condition.getString("namespace")==exact.namespace&&
                condition.getString("revision")==exact.revision&&condition.getString("sha256")==exact.sha&&
                condition.getString("manifestChunk")==exact.manifest&&condition.getJSONObject("model").getString("kind")=="ArtistContrast"){
                "The Artist operation did not come from the exact approved Knowledge revision."
            }
        }
        fun voice(c:Context,signal:CancellationSignal):JSONObject{
            current(c,pin,selected.project,signal)
            return voiceRow(c,checkNotNull(selected.voice),selected.project)
        }
        fun requiredVocalSource()=checkNotNull(selected.voice).json()
        fun voice(script:String,gapMs:Int,seed:String,inputs:JSONArray){
            val exact=selected.plan as? NexusAudioTaskContract.Plan.Voice ?: error("No approved Voice task.")
            require(exact.script==script&&exact.pauseMs==gapMs&&exact.seed==seed&&inputs.length()==1)
            val applied=inputs.getJSONObject(0)
            val evidence=checkNotNull(selected.voice)
            require(applied.getString("profile")==evidence.profile&&applied.getString("namespace")==evidence.namespace&&
                applied.getString("revision")==evidence.revision&&applied.getString("sha256")==evidence.sha&&
                applied.getString("manifestChunk")==evidence.manifest&&!applied.getBoolean("canonicalOutput")&&
                applied.getJSONArray("evidence").length()>=2){"The native voice evidence changed."}
        }
    }

    fun carrierProfile(executable:String):String=when(executable){"E05"->"K05";"E06"->"K01";else->error("Unsupported audio tool.")}

    fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,uri:Uri,signal:CancellationSignal):Ready=
        prepare(c,pin,project,signal){profile->NexusSignedCarrierStage.stage(c,uri,pin,profile,signal)}

    fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,choice:NexusSignedCarrierStage.RetainedChoice,
                signal:CancellationSignal):Ready=prepare(c,pin,project,signal){profile->
        NexusSignedCarrierStage.fromRetained(c,choice,pin,project,setOf(profile),signal)
    }

    private fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,signal:CancellationSignal,
                        open:(String)->NexusSignedCarrierStage):Ready{
        val opening=currentReceiver(c,pin)
        val carrier=open(carrierProfile(pin.profile))
        try{
            carrier.requireCurrent(c)
            require(currentReceiver(c,pin)==opening)
            val selected=NexusVisualKnowledge.read(c,pin,signal){observe(it,pin,project,carrier,signal)}
            selected.voice?.let{voiceRow(c,it,project)}
            signal.throwIfCanceled()
            return Ready(carrier,pin,selected,opening)
        }catch(e:Throwable){
            try{carrier.close()}catch(cleanup:Throwable){e.addSuppressed(cleanup)}
            throw e
        }
    }
}

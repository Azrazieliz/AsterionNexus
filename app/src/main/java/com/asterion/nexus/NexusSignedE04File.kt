package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.atomic.AtomicInteger

/** Direct ordinary Knowledge ingress. It is not the independent retained
 * Control-plan ledger and cannot construct a manual Director approval. */
internal object NexusSignedE04File {
    private val p=NexusCorpusProtocol
    private fun clock()=System.currentTimeMillis()/1000
    private fun exact(c:Context,pin:NexusPrivateReviewSource.Binding):String{
        require(pin.profile=="E04"&&NexusControlAssetWork.general(c,"E04")==pin){"Reopen the exact current Animation edition."}
        val setup=NexusIntegratedExecutables.retained(c,pin).also{require(!it.candidate)}.admission
        return p.digest(JSONObject().put("trust",setup.trust).put("resources",setup.resources)
            .put("maximumStoreBytes",setup.maximumStoreBytes))
    }
    private fun observe(native:NativePackage,pin:NexusPrivateReviewSource.Binding,project:String,
                        stage:NexusSignedCarrierStage,s:CancellationSignal):NexusSignedE04Contract.Accepted{
        s.throwIfCanceled()
        val descriptor=stage.descriptor()
        val q=JSONObject().put("method","nexusSignedTask").put("expected",pin.revision).put("project",project).put("carrier",descriptor)
        val reply=JSONObject(native.request(q.toString()))
        s.throwIfCanceled()
        val receiver=JSONObject().put("profile","E04").put("namespace",pin.namespace).put("revision",pin.revision).put("sha256",pin.sha)
        return NexusSignedE04Contract.read(reply,descriptor,receiver,project,clock())
    }

    private fun row(c:Context,source:JSONObject,project:String):JSONObject{
        val store=NexusKnowledgeFiles
        val row=store.resolve(c,source.getString("namespace"),source.getString("sha256"))
        val pin=store.requireStudySelection(c,row)
        val selected=JSONObject().put("profile",pin.profile).put("namespace",pin.namespace).put("revision",pin.revision)
            .put("sha256",pin.sha).put("bytes",pin.bytes).put("manifestChunk",row.getString("manifestChunk"))
        require(p.same(selected,source)&&NexusVisualKnowledge.accepts(row,"E04")&&
            row.optString("project").let{it.isEmpty()||it==project}){"An exact approved Animation Knowledge revision is no longer selected."}
        store.file(c,pin)
        return row
    }

    /** The task names retained product results, not filenames, another
     * project's drafts, arbitrary URIs or a broader cloud-source grant. */
    private fun assets(c:Context,take:E04Take,s:CancellationSignal,read:Boolean=true){
        val checks=mutableSetOf<Triple<String,String,String>>()
        fun retained(profile:String,id:String,name:String,mime:String,bytes:Long,sha:String,namespace:String,
                     revision:String,producer:String){
            s.throwIfCanceled()
            val stub=NexusIntegratedResults.Saved(id,profile,"",mime,name,bytes,sha,0L)
            val (item,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,stub))
            require(item.profile==profile&&item.id==id&&item.file==name&&item.project.orEmpty()==take.project&&
                item.mime==mime&&item.bytes==bytes&&item.sha==sha&&item.namespace==namespace&&item.revision==revision&&
                item.producer==producer){"The exact approved Animation asset is unavailable in this project."}
            if(read&&checks.add(Triple(profile,id,name)))NexusIntegratedResults.verify(file,item,s)
        }
        fun art(a:E04Artwork)=retained(a.profile,a.result,a.file,"image/png",a.bytes,a.sha,a.namespace,a.revision,a.producer)
        take.reference?.let(::art)
        for(shot in take.shots){
            shot.keyIn?.let(::art);shot.keyOut?.let(::art)
            shot.drawings.forEach{art(it.art)}
            shot.layers.forEach{art(it.art)}
            shot.surface?.let{retained("E03",it.result,it.file,"model/gltf-binary",it.size,it.sha,it.namespace,it.revision,it.producer)}
            shot.writing?.let{retained("E07",it.result,it.file,"text/plain",it.bytes,it.sha,it.namespace,it.revision,it.producer)}
        }
        take.cues.map{it.sound}.distinct().forEach{
            retained(it.profile,it.result,it.file,"audio/wav",it.bytes,it.sha,it.namespace,it.revision,it.producer)
        }
    }

    class Ready internal constructor(private val stage:NexusSignedCarrierStage,private val pin:NexusPrivateReviewSource.Binding,
                                     private val selected:NexusSignedE04Contract.Accepted,private val opening:String):Closeable{
        private val state=AtomicInteger(0)
        private val plan=selected.take()
        val summary:String get()=plan.name+" · "+plan.shots.size+" shots · "+plan.fps+" fps · "+
            if(plan.cues.isNotEmpty())"with signed sound" else "signed silent cut"
        override fun close(){
            while(true)when(val value=state.get()){
                0->if(state.compareAndSet(value,3)){stage.close();return}
                1->if(state.compareAndSet(value,2))return
                else->return
            }
        }
        fun run(c:Context,s:CancellationSignal,report:(String)->Unit):String{
            check(state.compareAndSet(0,1))
            try{
                val authority=Authority(pin,selected,opening,stage){state.get()==1}
                authority.current(c,pin,plan,s)
                NexusVisualKnowledge.read(c,pin,s){authority.verify(it,s)}
                assets(c,plan,s)
                val result=NexusAnimationSequence.run(c,pin,plan,s,approvedTask=authority,report=report)
                require(result==p.digest(plan.json()))
                return result
            }finally{if(!state.compareAndSet(1,0)&&state.compareAndSet(2,3))stage.close()}
        }
    }

    class Authority internal constructor(private val pin:NexusPrivateReviewSource.Binding,
        private val selected:NexusSignedE04Contract.Accepted,private val opening:String,
        private val stage:NexusSignedCarrierStage,private val held:()->Boolean){
        private val approved=selected.take()
        fun receipt()=selected.evidence()
        fun current(c:Context,actual:NexusPrivateReviewSource.Binding,take:E04Take,s:CancellationSignal){
            s.throwIfCanceled()
            require(held()&&actual==pin&&take==approved)
            stage.requireCurrent(c)
            selected.current(clock())
            require(exact(c,pin)==opening){"The Animation task approval policy changed. Choose the Knowledge again."}
            s.throwIfCanceled()
        }
        fun knowledge(c:Context):List<JSONObject> = selected.sourcePins().map{row(c,it,approved.project)}
        fun checkAssets(c:Context,s:CancellationSignal)=assets(c,approved,s,read=false)
        fun closure(actual:JSONArray)=selected.closure(List(actual.length()){actual.getJSONObject(it)})
        fun verify(native:NativePackage,s:CancellationSignal){
            require(held()&&observe(native,pin,approved.project,stage,s)==selected){"The exact signed Animation task changed."}
        }
    }

    fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,uri:Uri,s:CancellationSignal):Ready=
        prepare(c,pin,project,s){NexusSignedCarrierStage.stage(c,uri,pin,NexusSignedE04Contract.profiles,s)}

    fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,choice:NexusSignedCarrierStage.RetainedChoice,
                s:CancellationSignal):Ready=prepare(c,pin,project,s){
        NexusSignedCarrierStage.fromRetained(c,choice,pin,project,NexusSignedE04Contract.profiles,s)
    }

    private fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,s:CancellationSignal,
                        open:()->NexusSignedCarrierStage):Ready{
        val opening=exact(c,pin)
        val stage=open()
        try{
            stage.requireCurrent(c)
            require(exact(c,pin)==opening)
            val selected=NexusVisualKnowledge.read(c,pin,s){observe(it,pin,project,stage,s)}
            for(expected in selected.sourcePins())row(c,expected,project)
            s.throwIfCanceled()
            return Ready(stage,pin,selected,opening)
        }catch(e:Throwable){
            try{stage.close()}catch(cleanup:Throwable){e.addSuppressed(cleanup)}
            throw e
        }
    }
}

package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** The ordinary local learner owns this first source-bound course. Frozen
 * actual text and the signed numerical journal survive interruptions; a
 * source-granted or previously acquired Writer is never superseded by it. */
internal object NexusInitialWritingCourse {
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables

    fun sourceScheduled(c:Context):Boolean{
        val exact=NexusLibraryNativeTraining.exactSource("",NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))?:return false
        return NexusWritingTraining.automatic(c,exact.account)||
            NexusWritingTraining.status(c,exact.account)?.pending==true
    }
    private fun source(c:Context)=c.assets.open(NexusNeutralWritingSource.ASSET).use{NexusNeutralWritingSource.read(it.readBytes())}

    fun freeze(c:Context,signal:CancellationSignal):JSONObject{
        val course=source(c)
        require(store.acquisition(c,"E07")==null&&store.preparationHead(c,"E07")==null)
        val refs=NexusPrivateWritingOriginals.saveDerivedLesson(c,course.texts,signal).map{it.uri}
        val maximum=NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir)
        // The neutral course itself is small. Storage admission is still
        // physical and exact; this initial journal never changes its graph
        // or budget on resume.
        val selection=NexusCreatorWriting.inspectNeutral(c,refs,course,signal,maximum)
        return JSONObject().put("schema","nexus.initial-writing-course/1")
            .put("sourceSha256",NexusNeutralWritingSource.SHA)
            .put("selection",selection.continuation())
    }

    private fun selection(c:Context,frozen:JSONObject,course:NexusNeutralWritingSource.Course,signal:CancellationSignal):NexusCreatorWriting.Selection{
        require(frozen.getString("schema")=="nexus.initial-writing-course/1"&&
            frozen.getString("sourceSha256")==NexusNeutralWritingSource.SHA)
        val selected=NexusCreatorWriting.restore(c,frozen.getJSONObject("selection"),signal)
        require(selected.boundaries==NexusNeutralWritingSource.BOUNDARY&&selected.libraryTeacher==null&&
            selected.originals.all{NexusPrivateWritingOriginals.owns(c,it)}&&
            selected.hashes==course.texts.map(p::digest))
        return selected
    }

    fun authority(c:Context,frozen:JSONObject,signal:CancellationSignal):Boolean{
        signal.throwIfCanceled()
        val job=frozen.getJSONObject("selection").getString("job")
        val existing=store.acquisition(c,"E07")
        return (existing==null||existing.getString("job")==job)&&
            (!sourceScheduled(c)||existing?.getString("job")==job)
    }

    fun learn(c:Context,frozen:JSONObject,signal:CancellationSignal,current:()->Unit,
              progress:(String)->Unit):JSONObject {
        val course=source(c)
        val selected=selection(c,frozen,course,signal)
        fun check(){
            current()
            require(authority(c,frozen,signal)){"Another approved Writer source has precedence over this first neutral course."}
        }
        check()
        return NexusCreatorWriting.run(c,selected,signal,neutralAuthority=::check,progress=progress)
    }

    /** Exercise the actual authenticated signed Writer, not the source
     * request or a simulated prediction. The held labels never enter the
     * native invocation. Store observations against the exact checkpoint
     * and file revision; later source editions require their own tests. */
    fun observe(c:Context,frozen:JSONObject,learned:JSONObject,signal:CancellationSignal,current:()->Unit):JSONObject?{
        val course=source(c)
        val selected=selection(c,frozen,course,signal)
        require(learned.getString("job")==selected.job&&learned.getBoolean("complete")&&
            learned.getString("approvalBinding")==selected.binding)
        current()
        val target=store.acquisition(c,"E07")?:return null
        if(target.getString("job")!=selected.job||target.getString("checkpointSha256")!=learned.getString("checkpointSha256"))return null
        val active=store.current(c,"E07",signal)?.binding?:return null
        val journal=store.operationalJournal(c,"E07")?:return null
        if(journal.getString("checkpointSha256")!=learned.getString("checkpointSha256"))return null
        val report=NexusPhoneBudget.exclusive(c,signal){
            NexusVisualKnowledge.read(c,active,signal){native->
                NexusNeutralWritingSource.evaluate(course,active.revision,{
                    current()
                    require(store.current(c,"E07",signal)?.binding==active)
                }){input->
                    JSONObject(native.request(JSONObject().put("method","nativeRoutedEntailment")
                        .put("expected",active.revision).put("case",input).toString()))
                }
            }
        }
        return report.put("checkpointSha256",learned.getString("checkpointSha256")).put("fileSha256",active.sha)
    }
}

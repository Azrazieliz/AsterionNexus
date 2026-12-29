package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import com.ailm.android.runtime.CoreNativePersonalEvidence
import com.ailm.android.runtime.StandaloneRuntime
import org.json.JSONObject

/**
 * Reuse the native Analysis graph's *already acquired* whole-original
 * numerical features for personal generalisation. This receipt is observed
 * content, never evidence of personal appreciation. No E01 training or
 * new image read is needed, including on an independently selected E08.
 */
internal object NexusE08PersonalBridge {
    private val digest=Regex("[0-9a-f]{64}")
    private fun export(c:Context,row:CoreNativePersonalEvidence.Source,stop:()->Boolean):Boolean{
        if(stop())return false
        if(!digest.matches(row.sha)||!digest.matches(row.edition)||!digest.matches(row.proof))return true
        val original=JSONObject(row.evidence)
        if(NexusCorpusProtocol.digest(original)!=row.proof||original.optString("schema")!="nexus.core-native-recognition/1"||
            original.optJSONObject("original")?.optString("sha256")!=row.sha||
            (original.optJSONObject("original")?.optLong("size")?:0L)<=0L)return true
        val witness=original.optJSONObject("checkpoint")?:return true
        if(witness.opt("recoveredActualBytes")!=true||witness.opt("newExecution")!=false||
            witness.optString("task")!=original.optString("task")||witness.optString("checkpoint").isBlank())return true
        val features=row.recovered?.let(::JSONObject)?:original.optJSONObject("learnedFeatures")?:return true
        val vector=features.optJSONArray("image")?:return true
        if(features.opt("learningAllowed")!=true||vector.length()==0)return true
        val values=(0 until vector.length()).map{vector.getDouble(it)}
        if(values.any{!it.isFinite()})return true
        // Honor the same lesson/held-out boundary as ordinary E08 capture.
        val signal=CancellationSignal()
        if(stop())return false
        NexusVisualLessonVault.enforceBoundaries(c,setOf(row.sha),emptySet(),signal)
        NexusCreatorPersonalVault.enforceBoundaries(c,setOf(row.sha),emptySet(),signal)
        if(stop())return false
        val descriptors=NexusDownloadV11Store(c).use{it.workContextsForDigest(row.sha)}
        val selected=descriptors.groupBy{it.module}.entries.singleOrNull()
        val domain=selected?.key?.takeIf{it=="Artworks"||it=="Cosplays"}?:"Artworks"
        val cohort=selected?.value.orEmpty().mapNotNull{it.cohort}.distinct().singleOrNull()?: "visual:unlocalized"
        val receipt=NexusCorpusProtocol.digest(JSONObject().put("schema","nexus.personal.native-e08/1")
            .put("proof",row.proof).put("edition",row.edition).put("authority",row.authority)
            .put("source",row.sha).put("embedding",vector))
        val space="E08.whole-original.project/1/"+values.size
        val work=NexusPersonalUnderstanding.Work(domain,"sha:"+row.sha,cohort)
        val representation=NexusPersonalUnderstanding.Representation(space,row.edition,row.sha,values,receipt)
        // Each outbox generation is replayable, even across a crash between
        // authority commit and Core acknowledgement.
        val event="native-e08:"+NexusCorpusProtocol.digest(receipt+":"+row.observedAt+":"+row.generation)
        NexusPersonalUnderstanding.recordRepresentation(c,work,representation,event,row.observedAt)
        return true
    }
    fun advance(c:Context,stop:()->Boolean):Boolean =
        StandaloneRuntime.personalNativeSlice(c,stop){row->export(c,row,stop)}
}

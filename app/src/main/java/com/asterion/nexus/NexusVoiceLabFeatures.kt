package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

/** Reusable actual PCM features and native delivery diagnostics. Never cache
 * source audio or model output authority. Enrollment still rechecks the
 * exact original receipt, producing edition and byte hash. */
internal object NexusVoiceLabFeatures{
    private const val SCHEMA="nexus.voice-lab-verified-features/1"
    private val p=NexusCorpusProtocol
    fun binding(sha:String,bytes:Long,test:JSONObject):String=p.digest(JSONObject().put("schema",SCHEMA)
        .put("sha256",sha).put("bytes",bytes).put("test",test))
    fun observe(c:Context,saved:NexusIntegratedResults.Saved,receiptSha:String,file:File,s:CancellationSignal):JSONObject{
        require(saved.profile=="E06"&&p.sha.matches(receiptSha)&&p.sha.matches(saved.sha)&&file.canonicalFile==file&&file.isFile&&file.length()==saved.bytes)
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-lab-features")
        require(root.canonicalFile==root&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        val key=p.digest(JSONObject().put("receipt",receiptSha).put("file",saved.file).put("sha256",saved.sha)
            .put("bytes",saved.bytes).put("producer",saved.producer))
        val path=File(root,key+".signed");require(path.canonicalFile==path)
        val cache=AtomicFile(path)
        fun validate(row:JSONObject):JSONObject{
            require(row.getString("schema")==SCHEMA&&row.getString("key")==key&&row.getString("testBinding")==binding(saved.sha,saved.bytes,row.getJSONObject("test"))&&
                row.getJSONObject("delivery").getString("policy")==NexusVoiceLabFeedback.POLICY)
            return row
        }
        NexusPhoneReview.load(cache)?.let{return validate(it)}
        val verified=NexusIntegratedResults.evolutionReceipt(c,saved.id,receiptSha,s)
        require(verified.getString("profile")=="E06")
        val evidence=NexusVoiceLabFeedback.Accumulator()
        val native=verified.optJSONObject("nativeResult")
        if(native?.optString("schema")=="nexus.vocal-phrases/1"){
            require(native.getString("waveSha256")==saved.sha)
            val timeline=NexusVoiceTimeline.open(c,native,s::throwIfCanceled)
            for(i in 0 until timeline.size){s.throwIfCanceled();evidence.observe(timeline.row(i))}
        }
        val test=NexusVoiceLabDataset.measure(file,s)
        val row=validate(JSONObject().put("schema",SCHEMA).put("key",key).put("test",test)
            .put("testBinding",binding(saved.sha,saved.bytes,test)).put("delivery",evidence.result()))
        s.throwIfCanceled();NexusPhoneReview.save(cache,row);return row
    }
}

package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Personal understanding of recordings from exact, already available
 * Library originals. This never fetches a recording, retains PCM, a score,
 * melody, voiceprint, lyrics or ordered sample features. Aggregate whole-file
 * observations are factual descriptors; not ratings or musical acceptance. */
internal object NexusPersonalAcousticPreference {
    const val SPACE="nexus.acoustic-aggregate/2"
    private val p=NexusCorpusProtocol
    private fun digest(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    val REVISION=digest("nexus.acoustic-aggregate/2:whole-recording-energy-dynamics-crossing-recurrence-coarse-spectrum-texture-onset-variability-channel-spread")
    private fun work(sha:String)=NexusPersonalUnderstanding.Work("Audio","sha:$sha","unknown:acoustic-original-work")
    private fun unratedAllowed(c:Context,sha:String):Boolean{
        val source=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha)?:return false
        return source.domain.equals("Audio",true)&&NexusPreferenceEvidence.studyAllowed(c,source,SPACE,REVISION)
    }
    /** Called only after the existing source lease has already verified the
     * exact owner Library bytes. No new access rights, and no inferred vote.
     * Receipt retains the digest of aggregate facts rather than source data. */
    internal fun retain(c:Context,sha:String,bytes:Long,observation:JSONObject,sourceReceipt:String,allowUnrated:Boolean=false,texture:List<Double>?=null):Boolean {
        require(p.sha.matches(sha)&&bytes>0&&sourceReceipt.isNotBlank())
        // Preserve the actual descriptive observation independently of
        // whether this receiver has any personal preference evidence.
        texture?.takeIf{it.size==15}?.let{observed->
            try{NexusOrdinaryAcousticObservation.retainMeasured(c,sha,bytes,observation,sourceReceipt,observed)}
            catch(_:Exception){/* ordinary descriptive bank may be unavailable; existing preference route remains independent */}
        }
        val w=work(sha)
        if(NexusPersonalUnderstanding.hasRepresentation(c,w,SPACE,REVISION))return true
        if(NexusPersonalUnderstanding.ownerRating(c,w)==null&&(!allowUnrated||
                !unratedAllowed(c,sha)))return false
        val aggregate=texture?.takeIf{it.size==15&&it.all{v->v.isFinite()&&v in 0.0..1.0}}?:return false
        val values=NexusPersonalAcousticSummary.summarize(observation)+aggregate
        val receipt=p.digest(JSONObject().put("schema","nexus.acoustic-preference-observation/1")
            .put("sourceSha256",sha).put("bytes",bytes).put("sourceReceipt",sourceReceipt)
            .put("sampleRate",observation.getInt("sampleRate")).put("frames",observation.getLong("frames"))
            .put("summaryDigest",p.digest(org.json.JSONArray(values).toString())).put("revision",REVISION))
        NexusPersonalUnderstanding.recordRepresentation(c,w,NexusPersonalUnderstanding.Representation(SPACE,REVISION,sha,values,receipt),
            "acoustic-observation:"+sha+":"+REVISION+":"+receipt,System.currentTimeMillis())
        return true
    }
    /** Existing local registry original only. Cloud-only entries are left
     * unknown here until an independently authorized ordinary read supplies
     * an observation. Never hydrate, download, or permanently retain audio. */
    fun observeLocal(c:Context,sha:String,signal:CancellationSignal):Boolean=observeExisting(c,sha,signal,false)
    fun observeUnratedLocal(c:Context,sha:String,signal:CancellationSignal):Boolean=observeExisting(c,sha,signal,true)
    private fun observeExisting(c:Context,sha:String,signal:CancellationSignal,allowUnrated:Boolean):Boolean {
        if(!p.sha.matches(sha))return false
        val w=work(sha)
        if(NexusPersonalUnderstanding.hasRepresentation(c,w,SPACE,REVISION))return true
        if(NexusPersonalUnderstanding.ownerRating(c,w)==null&&(!allowUnrated||
                !unratedAllowed(c,sha)))return false
        val registry=NexusRegistry(c);val item=registry.find(sha)?:return false
        if(!item.mime.startsWith("audio/")||!registry.localPresent(item))return false
        val original=registry.original(item)
        if(!NexusOriginalStore.matches(original,item.length,sha){signal.throwIfCanceled()})return false
        var temporary:File?=null
        return try{
            val pcm=if(runCatching{RandomAccessFile(original,"r").use{NexusPcmEdit.inspect(it)}}.isSuccess)original else {
                if(NexusPhoneBudget.spendable(c.cacheDir)<=44L)return false
                File.createTempFile("preference-acoustic-",".wav",c.cacheDir).also{
                    temporary=it
                    NexusAnimationOriginalAudio.convertExistingToWav(original,it,signal,acoustic=true)
                }
            }
            var texture:List<Double>?=null
            val observation=NexusDirectReferenceCreator.acoustic(pcm,signal,retainOpeningSamples=false,personalTexture={texture=it})
            val current=registry.find(sha)
            require(current!=null&&current.length==item.length&&registry.localPresent(current)&&
                NexusOriginalStore.matches(original,item.length,sha){signal.throwIfCanceled()})
            val receipt=p.digest(JSONObject().put("source","verified-local-library-original")
                .put("sha256",sha).put("bytes",item.length).put("decoder","existing-private-pcm-read"))
            retain(c,sha,item.length,observation,receipt,allowUnrated,texture)
        }catch(e:OperationCanceledException){throw e}
        catch(e:Exception){signal.throwIfCanceled();false}
        finally{temporary?.delete()}
    }
}

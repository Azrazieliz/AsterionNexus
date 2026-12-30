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
    // The independently measured texture is its own representation family;
    // absent recurrence/interval statistics can never be padded as zero.
    const val TEXTURE_SPACE="nexus.acoustic-texture/1"
    private val p=NexusCorpusProtocol
    private fun digest(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    val REVISION=digest("nexus.acoustic-aggregate/2:whole-recording-energy-dynamics-crossing-recurrence-coarse-spectrum-texture-onset-variability-channel-spread")
    val TEXTURE_REVISION=digest("shared-coarse-acoustic-texture/1:15 normalized commutative spectrum flux active onset and channel descriptors")
    private fun work(sha:String)=NexusPersonalUnderstanding.Work("Audio","sha:$sha","unknown:acoustic-original-work")
    private fun admitted(c:Context,sha:String,space:String,revision:String,allowUnrated:Boolean):Boolean{
        val source=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)?:return false
        return source.domain.equals("Audio",true)&&(NexusPersonalUnderstanding.ownerRating(c,work(sha))!=null||
            allowUnrated&&NexusPreferenceEvidence.studyAllowed(c,source,space,revision))
    }
    internal fun needsStudy(c:Context,sha:String):Boolean{
        val w=work(sha)
        // Do not repeatedly request an unavailable optional recurrence family
        // once a complete compatible texture has actually been measured.
        if(NexusPersonalUnderstanding.hasRepresentation(c,w,TEXTURE_SPACE,TEXTURE_REVISION))return false
        return admitted(c,sha,TEXTURE_SPACE,TEXTURE_REVISION,true)||
            !NexusPersonalUnderstanding.hasRepresentation(c,w,SPACE,REVISION)&&admitted(c,sha,SPACE,REVISION,true)
    }
    private fun record(c:Context,sha:String,space:String,revision:String,values:List<Double>,receipt:String,allowUnrated:Boolean):Boolean{
        if(!admitted(c,sha,space,revision,allowUnrated))return false
        val w=work(sha)
        if(NexusPersonalUnderstanding.hasRepresentation(c,w,space,revision))return true
        require(values.all{it.isFinite()&&it in 0.0..1.0}&&p.sha.matches(receipt))
        NexusPersonalUnderstanding.recordRepresentation(c,w,NexusPersonalUnderstanding.Representation(space,revision,sha,values,receipt),
            "acoustic-observation:$sha:$revision:$receipt",System.currentTimeMillis())
        return true
    }
    /** Reuse the ordinary independent factual bank under current exact
     * Library custody and genuine owner evidence admission. No original is
     * decoded simply because a previously measured recording is now rated. */
    internal fun reuseMeasured(c:Context,sha:String,bytes:Long,allowUnrated:Boolean):Boolean{
        if(!admitted(c,sha,TEXTURE_SPACE,TEXTURE_REVISION,allowUnrated)&&!admitted(c,sha,SPACE,REVISION,allowUnrated))return false
        val row=NexusOrdinaryAcousticObservation.retained(c,sha,bytes)?:return false
        require(row.getString("originalSha256")==sha&&row.getLong("originalBytes")==bytes&&
            !row.getBoolean("ownerAppreciationInferred"))
        val authority=row.getJSONObject("authority")
        require(authority.optBoolean("completeSourceMeasured")||authority.optBoolean("continuousDecodedClock")&&
            authority.optBoolean("inputAndOutputEos")&&authority.optBoolean("declaredDurationAgreement"))
        val measured=row.getJSONArray("texture");require(measured.length()==15)
        val texture=List(15){measured.getDouble(it)}
        val root=p.digest(row)
        val textureReceipt=p.digest(JSONObject().put("schema","nexus.acoustic-preference-reuse/1").put("sourceSha256",sha)
            .put("bytes",bytes).put("ordinaryDescriptor",root).put("space",TEXTURE_SPACE).put("revision",TEXTURE_REVISION))
        var used=record(c,sha,TEXTURE_SPACE,TEXTURE_REVISION,texture,textureReceipt,allowUnrated)
        // Earlier ordinary rows kept only ten summary components. That is
        // useful texture evidence, not an invented complete aggregate.
        authority.optJSONArray("aggregate")?.takeIf{it.length()==15}?.let{aggregate->
            val full=List(15){aggregate.getDouble(it)}+texture
            val fullReceipt=p.digest(JSONObject().put("schema","nexus.acoustic-preference-reuse/1").put("sourceSha256",sha)
                .put("bytes",bytes).put("ordinaryDescriptor",root).put("space",SPACE).put("revision",REVISION))
            used=record(c,sha,SPACE,REVISION,full,fullReceipt,allowUnrated)||used
        }
        return used
    }
    /** Called only after the existing source lease has already verified the
     * exact owner Library bytes. No new access rights, and no inferred vote. */
    internal fun retain(c:Context,sha:String,bytes:Long,observation:JSONObject,sourceReceipt:String,allowUnrated:Boolean=false,texture:List<Double>?=null):Boolean {
        require(p.sha.matches(sha)&&bytes>0&&sourceReceipt.isNotBlank())
        val measured=texture?.takeIf{it.size==15&&it.all{v->v.isFinite()&&v in 0.0..1.0}}?:return false
        try{NexusOrdinaryAcousticObservation.retainMeasured(c,sha,bytes,observation,sourceReceipt,measured)}
        catch(_:Exception){/* independent preference route still owns the actual measured evidence */}
        val textureReceipt=p.digest(JSONObject().put("schema","nexus.acoustic-texture-observation/1")
            .put("sourceSha256",sha).put("bytes",bytes).put("sourceReceipt",sourceReceipt)
            .put("textureDigest",p.digest(org.json.JSONArray(measured).toString())).put("revision",TEXTURE_REVISION))
        val textureUsed=record(c,sha,TEXTURE_SPACE,TEXTURE_REVISION,measured,textureReceipt,allowUnrated)
        if(!admitted(c,sha,SPACE,REVISION,allowUnrated))return textureUsed
        if(NexusPersonalUnderstanding.hasRepresentation(c,work(sha),SPACE,REVISION))return true
        val values=NexusPersonalAcousticSummary.summarize(observation)+measured
        val receipt=p.digest(JSONObject().put("schema","nexus.acoustic-preference-observation/1")
            .put("sourceSha256",sha).put("bytes",bytes).put("sourceReceipt",sourceReceipt)
            .put("sampleRate",observation.getInt("sampleRate")).put("frames",observation.getLong("frames"))
            .put("summaryDigest",p.digest(org.json.JSONArray(values).toString())).put("revision",REVISION))
        return record(c,sha,SPACE,REVISION,values,receipt,allowUnrated)||textureUsed
    }
    /** Reuse exact already observed cloud or local acoustic facts. Only an
     * available verified local original may be newly decoded here; no fetch
     * or permanent audio retention. */
    fun observeLocal(c:Context,sha:String,signal:CancellationSignal):Boolean=observeExisting(c,sha,signal,false)
    fun observeUnratedLocal(c:Context,sha:String,signal:CancellationSignal):Boolean=observeExisting(c,sha,signal,true)
    private fun observeExisting(c:Context,sha:String,signal:CancellationSignal,allowUnrated:Boolean):Boolean {
        if(!p.sha.matches(sha))return false
        if(!admitted(c,sha,SPACE,REVISION,allowUnrated)&&!admitted(c,sha,TEXTURE_SPACE,TEXTURE_REVISION,allowUnrated))return false
        val registry=NexusRegistry(c);val item=registry.find(sha)?:return false
        if(!item.mime.startsWith("audio/"))return false
        signal.throwIfCanceled()
        // A complete texture is a valid independent representation. Do not
        // read the whole source a second time merely to fill a different
        // representation family that has never measured its recurrence.
        if(reuseMeasured(c,sha,item.length,allowUnrated))return true
        if(NexusPersonalUnderstanding.hasRepresentation(c,work(sha),TEXTURE_SPACE,TEXTURE_REVISION))return true
        if(!registry.localPresent(item))return false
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

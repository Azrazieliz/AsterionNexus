package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** Development, not independent evidence. The learned file is opened under
 * a temporary read-only roster bound to this exact workload and revision.
 * No path or sample is placed in the trial request, seed or learner input. */
internal object NexusDevelopmentAudio{
    const val FIELD="developmentSignal"
    const val SCHEMA="nexus.development-wave/1"
    private val p=NexusCorpusProtocol
    private val audio=setOf("E05","E06")

    fun clock(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal)=when(pin.profile){
        "E05"->16000
        "E06"->NexusVoiceReview.inspect(c,pin,signal).getInt("sampleRate")
        else->error("Only a Sound or Voice comparison has a WAV reference")
    }
    fun maximum(resources:JSONObject):Long{
        // First verify the complete immutable RIFF (including metadata)
        // and hash its signal. Then read the exact signal during comparison.
        // Production and measurement also spend the shared native budget.
        val reads=NexusNativeTaskOptions.positiveInteger(resources,"read_bytes")
        val work=NexusNativeTaskOptions.positiveInteger(resources,"work")
        return minOf(0xffffffffL+8L,reads/2,work/16)
    }

    fun validate(profile:String,row:JSONObject):JSONObject{
        val data=row.getJSONObject(FIELD)
        require(profile in audio&&data.keys().asSequence().toSet()==setOf("schema","source","bytes","sampleRate","frames")&&
            data.getString("schema")==SCHEMA&&data.getString("source")==row.getString("source")&&p.sha.matches(row.getString("source")))
        val bytes=p.integer(data,"bytes",44,0xffffffffL+8L)
        p.integer(data,"frames",128,(bytes-44)/4)
        val rate=p.integer(data,"sampleRate",8000,48000)
        require(profile!="E05"||rate==16000L)
        return data
    }

    fun opening(pin:NexusPrivateReviewSource.Binding,suite:JSONObject,resources:JSONObject):JSONObject?{
        if(pin.profile !in audio)return null
        val cases=suite.getJSONArray("cases")
        val sources=JSONObject()
        val seen=hashSetOf<String>()
        for(i in 0 until cases.length()){
            val row=cases.getJSONObject(i)
            if(!row.has(FIELD))continue // historical fixed observations stay byte-for-byte the same
            val data=validate(pin.profile,row)
            val id=row.getString("caseId")
            require(id==NexusPairedDecision.caseId(row)&&!sources.has(id)&&seen.add(data.getString("source")))
            require(data.getLong("bytes")<=maximum(resources)){"The recording exceeds this edition's authorized read or work allowance."}
            sources.put(id,data)
        }
        if(sources.length()==0)return null
        require(pin.kind=="integrated"&&pin.key==pin.sha&&suite.getBoolean("automatic")&&
            suite.getString("policy")==NexusPairedDecision.policy&&suite.getString("observationPolicy")==NexusPairedDecision.structure)
        return JSONObject().put("schema",SCHEMA).put("expected",pin.revision).put("producer",pin.sha)
            .put("namespace",pin.namespace).put("profile",pin.profile).put("cases",sources)
    }
    fun verify(profile:String,row:JSONObject,observation:JSONObject){
        val data=validate(profile,row)
        val receipt=observation.getJSONObject("details")
        for(key in listOf("schema","source"))require(data.getString(key)==receipt.getString(key))
        for(key in listOf("sampleRate","bytes","frames"))require(data.getLong(key)==receipt.getLong(key))
        val delivered=receipt.getLong("exportedSamples")
        require(delivered>=128&&row.getString("caseId")==receipt.getString("case")&&
            observation.getJSONObject("errors").getLong("durationSamples")==kotlin.math.abs(delivered-data.getLong("frames"))){
            "The measured WAV does not match the frozen comparison."
        }
        if(profile=="E05")require(receipt.getLong("recurrencePairs")>=0)
        if(receipt.has("comparisonProjection")){
            require(profile=="E06"&&receipt.getString("comparisonProjection")=="voice-reference-clock-observation/1")
            val native=p.integer(receipt,"renderedRate",8000,48000)
            val actual=p.integer(receipt,"renderedFrames",128,0xffffffffL)
            val channels=p.integer(receipt,"renderedChannels",1,2)
            val reference=data.getLong("sampleRate")
            require((native==reference||native==48000L)&&native%reference==0L&&(native!=reference||channels==1L))
            val factor=native/reference
            require(delivered==(actual+factor-1)/factor){"The projected observation does not match the delivered physical clock."}
        }
    }
}

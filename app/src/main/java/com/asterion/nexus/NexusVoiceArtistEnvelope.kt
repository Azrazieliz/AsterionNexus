package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln

/** Only the actual selected generated phrase contributes, and the final
 * PCM verifier separately rejoins its sample hash without another decode. */
internal object NexusVoiceArtistEnvelope{
    const val POLICY="asterion.voice-artist-envelope-readback/1"
    const val SUMMARY="nexus.voice-artist-envelope-summary/1"
    private val p=NexusCorpusProtocol
    fun verify(row:JSONObject,source:JSONObject,knowledge:JSONArray):JSONObject?{
        val proof=row.optJSONObject("artistVoiceEnvelopeObservation")?:return null
        require(knowledge.length()==1&&source.getString("profile")=="K05"&&p.same(source,proof.getJSONObject("source")))
        val model=knowledge.getJSONObject(0).getJSONObject("model")
        require(model.getString("periodicLaw")=="asterion.knowledge-vocal-periodic-envelope/1")
        val target=model.getJSONArray("periodicTarget")
        require(target.length()==4)
        val expected=(0 until 4).filter{!target.isNull(it)}
        val axes=proof.getJSONArray("axes")
        val bands=proof.getInt("supportedBands")
        require(proof.getString("policy")==POLICY&&proof.getString("wavSha256")==row.getString("wavSha256")&&
            proof.getLong("frames")==row.getJSONObject("timeline").getLong("end")&&proof.getInt("channels")==row.getInt("channels")&&
            proof.getInt("sampleRate")==row.getInt("sampleRate")&&listOf("pcmSha256","modelDigest","wavSha256").all{p.sha.matches(proof.getString(it))}&&
            !proof.getBoolean("sourceAudioReused")&&!proof.getBoolean("claimsIdentity")&&!proof.getBoolean("productionQualityAccepted")&&
            !proof.getBoolean("causalUtilityEstablished")&&bands in 2..4&&axes.length()==bands&&expected.size==bands&&
            kotlin.math.abs(proof.getDouble("sourceStabilityToleranceLogAmplitude")-ln(2.0))<1e-12)
        var within=0
        for(i in expected.indices){
            val axis=axes.getJSONObject(i);val error=axis.getDouble("absoluteLogAmplitudeError")
            require(axis.getInt("band")==expected[i]&&error.isFinite()&&error>=0.0)
            if(error<=proof.getDouble("sourceStabilityToleranceLogAmplitude"))within++
        }
        require(proof.getInt("withinSourceStabilityTolerance")==within&&proof.getInt("outsideSourceStabilityTolerance")==bands-within&&
            proof.getBoolean("verifiedPositiveUse")== (within==bands)&&proof.getBoolean("diagnosticFailure")== (within<bands))
        return proof
    }
    class Summary(private val source:JSONObject,private val knowledge:JSONArray){
        private var model:String?=null
        private var phrases=0L;private var matched=0L;private var failed=0L;private var observedFrames=0L
        private var supported=0L;private var within=0L;private var through=0L
        private var witness=""
        fun append(row:JSONObject){
            val proof=verify(row,source,knowledge)?:return
            val actual=proof.getString("modelDigest");require(model==null||model==actual);model=actual
            phrases=Math.addExact(phrases,1);if(proof.getBoolean("verifiedPositiveUse"))matched++ else failed++
            observedFrames=Math.addExact(observedFrames,proof.getLong("frames"))
            supported=Math.addExact(supported,proof.getLong("supportedBands"));within=Math.addExact(within,proof.getLong("withinSourceStabilityTolerance"))
            val end=Math.addExact(row.getLong("startFrame"),proof.getLong("frames"));require(end>through);through=end
            witness=p.digest("$witness/${p.digest(proof)}/${row.getString("pcmDigest")}")
        }
        fun finish(wave:String,timeline:JSONObject):JSONObject?{
            if(phrases==0L)return null
            require(p.sha.matches(wave)&&p.sha.matches(witness)&&p.sha.matches(timeline.getString("indexSha256")))
            return JSONObject().put("schema",SUMMARY).put("source",source).put("modelDigest",model)
                .put("waveSha256",wave).put("timelineIndexSha256",timeline.getString("indexSha256"))
                .put("timelineChain",timeline.getString("chain")).put("phraseProofChain",witness)
                .put("observedPhrases",phrases).put("matchedPhrases",matched).put("diagnosticPhrases",failed)
                .put("observedFrames",observedFrames).put("lastMeasuredThrough",through)
                .put("supportedBands",supported).put("withinSourceStabilityTolerance",within)
                .put("sourceAudioReused",false).put("claimsIdentity",false).put("productionQualityAccepted",false)
                .put("causalUtilityEstablished",false)
        }
    }
}

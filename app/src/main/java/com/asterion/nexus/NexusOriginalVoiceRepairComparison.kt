package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Same held-out authored phrase, not two different Artist-specific
 * envelope targets. Only common delivered PCM/actual native articulation
 * improvements can qualify a corrective K05 over its incumbent. */
internal object NexusOriginalVoiceRepairComparison {
    const val SCHEMA="nexus.original-voice-corrective-comparison/1"
    private val p=NexusCorpusProtocol
    data class Phrase(val pause:Int,val frames:Int,val nonzero:Long,val clipped:Long,val articulation:JSONObject?)
    internal fun compare(before:List<Phrase>,after:List<Phrase>,candidateBaselineQualified:Boolean):JSONObject{
        val defects=mutableListOf<String>();var silentRestored=0;var clippedImproved=0;var articulatedImprovement=0
        if(!candidateBaselineQualified)defects.add("candidate-native-paired-use-not-qualified")
        if(before.size!=after.size||before.isEmpty())defects.add("phrase-roster-changed")
        else for(i in before.indices){
            val a=before[i];val b=after[i]
            if(a.pause!=b.pause||a.frames!=b.frames){defects.add("unmatched-phrase-clock/$i");continue}
            if(a.nonzero>0L&&b.nonzero==0L)defects.add("new-silent-phrase/$i")
            if(b.clipped>a.clipped)defects.add("clipping-regression/$i")
            if(a.nonzero==0L&&b.nonzero>0L)silentRestored++
            if(a.clipped>b.clipped&&b.nonzero>0L)clippedImproved++
            val x=a.articulation?:continue
            val z=b.articulation
            val policy="asterion.voice-acoustic-articulation-readback/1"
            val comparable=z!=null&&x.optString("policy")==policy&&z.optString("policy")==policy&&
                listOf("targetDigest","observer","validAcousticFrames","targetPhones","frameStride").all{x.has(it)&&x.opt(it)==z.opt(it)}&&
                x.opt("claimsIndependentIntelligibility")==false&&z.opt("claimsIndependentIntelligibility")==false&&
                x.opt("claimsIdentity")==false&&z.opt("claimsIdentity")==false
            if(!comparable){defects.add("unmatched-articulation/$i");continue}
            checkNotNull(z)
            val ae=x.getLong("phoneEditDistance");val ze=z.getLong("phoneEditDistance")
            val al=x.getDouble("ctcNll");val zl=z.getDouble("ctcNll")
            require(ae>=0&&ze>=0&&al.isFinite()&&zl.isFinite()&&al>=0&&zl>=0)
            if(ze>ae||zl>al+1e-6)defects.add("observed-articulation-regression/$i")
            else if(ze<ae||zl+1e-6<al)articulatedImprovement++
        }
        val gain=silentRestored>0||clippedImproved>0||articulatedImprovement>0
        if(!gain)defects.add("no-common-measured-delivery-gain")
        return JSONObject().put("schema",SCHEMA).put("selected",defects.isEmpty()).put("failures",JSONArray(defects))
            .put("restoredSilentPhrases",silentRestored).put("improvedClippedPhrases",clippedImproved)
            .put("improvedActualArticulationPhrases",articulatedImprovement)
            .put("baselineAndCandidatePhraseCount",before.size.takeIf{it==after.size}?:JSONObject.NULL)
            .put("commonMeasuredGain",gain).put("actualRegression",defects.any{it.startsWith("new-silent-phrase/")||
                it.startsWith("clipping-regression/")||it.startsWith("observed-articulation-regression/")}).put("independentQualityAccepted",false).put("independentIdentityAccepted",false)
    }
    /** The new teaching cohort excludes every held-out literal and exact
     * observed recording, remains on the same native E06 route, and must
     * supply at least one source genuinely outside the incumbent cohort. */
    fun sourceAllowed(source:JSONObject,currentLiteral:String,excludedLiterals:Set<String>,excludedAudio:Set<String>,route:String):Boolean{
        val literal=source.optString("literalSha256");val audio=source.optJSONObject("source")?.optString("sha").orEmpty()
        return p.sha.matches(literal)&&p.sha.matches(audio)&&literal!=currentLiteral&&literal !in excludedLiterals&&
            audio !in excludedAudio&&source.optString("route")==route
    }
    fun newSource(candidate:JSONObject,incumbent:List<JSONObject>):Boolean=
        incumbent.none{prior->prior.getString("work")==candidate.getString("work")||
            prior.getString("literalSha256")==candidate.getString("literalSha256")||
            prior.getJSONObject("source").getString("sha")==candidate.getJSONObject("source").getString("sha")}

    fun lineage(incumbent:JSONObject,trigger:JSONObject,attempt:String):JSONObject{
        val pair=trigger.getJSONObject("pairedOriginalVoice")
        require(p.sha.matches(attempt)&&pair.optString("schema")==NexusCreatorPairedVoiceUseCore.SCHEMA&&
            !pair.getBoolean("selected")&&(pair.getBoolean("diagnosticFailure")||pair.optBoolean("sameOutputBytes")&&pair.optBoolean("baselinePcmMeasured")))
        return JSONObject().put("schema","nexus.original-voice-corrective-lineage/1").put("namespace",incumbent.getString("namespace"))
            .put("revision",incumbent.getString("revision")).put("sha256",incumbent.getString("sha256"))
            .put("manifest",incumbent.getString("manifestChunk")).put("triggerOutput",trigger.getString("outputSha256"))
            .put("triggerEvidence",p.digest(trigger)).put("triggerLiteral",pair.getString("literalSha256"))
            .put("attempt",attempt).put("independentQualityAccepted",false)
    }
    fun validLineage(value:JSONObject):Boolean=value.optString("schema")=="nexus.original-voice-corrective-lineage/1"&&
        p.uuid.matches(value.optString("namespace"))&&listOf("revision","sha256","manifest","triggerOutput","triggerEvidence","triggerLiteral","attempt")
            .all{p.sha.matches(value.optString(it))}&&value.opt("independentQualityAccepted")==false
}

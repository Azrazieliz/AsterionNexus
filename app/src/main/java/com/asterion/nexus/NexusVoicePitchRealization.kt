package com.asterion.nexus

import org.json.JSONObject

internal object NexusVoicePitchRealization{
    const val POLICY="asterion.voice-acquired-pitch-realization/1"
    const val SCORE_POLICY="asterion.voice-own-wave-score-pitch/1"
    fun scored(line:JSONObject)=line.optJSONArray("notes")?.length()?.let{it>0}==true
    fun verifyScore(row:JSONObject,frames:Int,channels:Int){
        val proof=row.getJSONObject("scorePitchRealization")
        require(proof.getString("policy")==SCORE_POLICY&&proof.getString("stage")=="own-pitch-synchronous-before-knowledge"&&
            proof.getBoolean("sourceOwnDecodedWave")&&proof.getBoolean("preservesExactClock")&&
            !proof.getBoolean("claimsIdentity")&&!proof.getBoolean("claimsIntelligibility"))
        if(proof.getBoolean("applied")){
            val a=proof.getDouble("baselineMeanAbsoluteCents")
            val z=proof.getDouble("candidateMeanAbsoluteCents")
            val n=proof.getInt("observedNotes")
            require(a.isFinite()&&z.isFinite()&&z>=0.0&&z<a&&proof.getInt("frames")==frames&&proof.getInt("channels")==channels&&
                n>0&&proof.getInt("changedVoicedNotes") in 1..n&&
                proof.getDouble("worstPeriodicityRegression") in 0.0..0.08&&
                proof.getDouble("worstRelativePhoneLevelChange") in 0.0..0.15&&
                proof.getDouble("worstRelativeContourSemitones") in 0.0..2.0&&proof.getDouble("worstPeakGrowth")==0.0)
        }else require(proof.getString("reason").isNotBlank())
    }
    fun verify(row:JSONObject,frames:Int,channels:Int){
        val proof=row.getJSONObject("pitchRealization")
        require(proof.getString("policy")==POLICY&&proof.getString("stage")=="own-pitch-synchronous-before-knowledge"&&
            proof.getBoolean("sourceOwnDecodedWave")&&proof.getBoolean("preservesExactClock")&&
            !proof.getBoolean("claimsIdentity")&&!proof.getBoolean("claimsIntelligibility"))
        if(proof.getBoolean("applied")){
            val a=proof.getDouble("baselineError");val z=proof.getDouble("candidateError")
            require(a.isFinite()&&z.isFinite()&&z>=0.0&&z<a&&proof.getInt("frames")==frames&&proof.getInt("channels")==channels&&
                proof.getInt("changedVoicedPhones")>0&&proof.getInt("observedSlots")>=3&&
                proof.getDouble("worstCenterSemitones") in 0.0..0.75&&proof.getDouble("worstPeriodicityRegression") in 0.0..0.08&&
                proof.getDouble("worstRelativePhoneLevelChange") in 0.0..0.15)
        }else require(proof.getString("reason").isNotBlank())
    }
}

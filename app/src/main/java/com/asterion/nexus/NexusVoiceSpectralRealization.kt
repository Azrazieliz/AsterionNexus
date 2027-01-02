package com.asterion.nexus

import org.json.JSONObject

/** Native own-wave correction is optional and independently measured before
 * selected Knowledge transfer. It never certifies voice identity or speech. */
internal object NexusVoiceSpectralRealization{
    const val POLICY="asterion.voice-acquired-spectral-realization/1"
    const val RESIDUAL_POLICY="asterion.voice-own-wave-spectral-residual/1"
    fun verify(row:JSONObject,frames:Int,channels:Int,requireResidual:Boolean=false){
        val proof=row.getJSONObject("spectralRealization")
        require(proof.getString("policy")==POLICY&&proof.getString("stage")=="own-decoded-before-knowledge"&&
            proof.getBoolean("sourceOwnDecodedWave")&&proof.getBoolean("preservesExactClock")&&
            !proof.getBoolean("claimsIdentity")&&!proof.getBoolean("claimsIntelligibility"))
        if(proof.getBoolean("applied")){
            val a=proof.getDouble("baselineError");val z=proof.getDouble("candidateError")
            require(a.isFinite()&&z.isFinite()&&z>=0.0&&z<a&&proof.getInt("frames")==frames&&proof.getInt("channels")==channels&&
                proof.getInt("observedSlots")>0&&proof.getDouble("worstPhoneSpectralRegression") in 0.0..0.015&&
                proof.getDouble("worstRelativePhoneLevelChange") in 0.0..0.15)
        }else require(proof.getString("reason").isNotBlank())
        require(!requireResidual||proof.has("residualPolicy")){"The signed native Voice did not return its optional residual correction receipt."}
        if(proof.has("residualPolicy")){
            require(proof.getString("residualPolicy")==RESIDUAL_POLICY&&proof.getString("residualReason").isNotBlank())
            if(proof.getBoolean("residualApplied")){
                val incumbent=proof.getDouble("residualIncumbentError")
                require(proof.getBoolean("applied")&&incumbent.isFinite()&&incumbent>proof.getDouble("candidateError")&&incumbent<proof.getDouble("baselineError"))
            }else require(!proof.has("residualIncumbentError"))
        }
    }
}

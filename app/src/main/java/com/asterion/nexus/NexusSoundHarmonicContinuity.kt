package com.asterion.nexus

import org.json.JSONObject

/** Optional native alternative is evaluated on exact quantized interior
 * samples that remain unchanged by the subsequent boundary bridge. */
internal object NexusSoundHarmonicContinuity{
    const val POLICY="asterion.sound-acquired-harmonic-continuity/1"
    private val p=NexusCorpusProtocol
    fun verify(row:JSONObject,position:Long,frames:Int,sha:String,prefix:Int):Boolean{
        require(row.getString("policy")==POLICY&&row.getBoolean("sourceOwnGeneratedPrefix")&&
            row.getBoolean("sameLearnedContextAndClock")&&row.getBoolean("comparedQuantizedInterior")&&
            !row.getBoolean("rawAudioReused")&&!row.getBoolean("independentMusicalQualityAccepted")&&
            row.getLong("observedThrough")==position&&position>=prefix&&row.getInt("precedingFrames")==prefix&&
            row.getString("pcmSha256")==sha&&p.sha.matches(sha))
        val offset=row.getLong("deliveryOffset");val count=row.getLong("comparedFrames")
        require(offset>=0L&&count>0L&&Math.addExact(offset,count)<=frames.toLong())
        val before=row.getDouble("baselineDistance");val after=row.getDouble("candidateDistance")
        val level=row.getDouble("relativeLevelChange");val focus=row.getDouble("concentrationChange");val dynamics=row.getDouble("relativeEnvelopeChange")
        val priorCoverage=row.getDouble("baselineHarmonicCoverage");val candidateCoverage=row.getDouble("candidateHarmonicCoverage")
        require(before in 0.0..1.000000001&&after in 0.0..1.000000001&&level.isFinite()&&level>=0.0&&
            focus in 0.0..1.000000001&&dynamics in 0.0..1.000000001&&priorCoverage in 0.5..1.0&&candidateCoverage in 0.5..1.0)
        val selected=before>0.30&&before-after>0.08&&level<=0.20&&focus<=0.12&&dynamics<=0.18&&candidateCoverage+1e-9>=priorCoverage&&row.getBoolean("focusGoalNonregressive")
        require(row.getBoolean("selectedAlternative")==selected)
        return selected
    }
}

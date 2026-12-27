package com.asterion.nexus

import org.json.JSONObject

/** Verify the acquired spectral-role selection against the exact delivered
 * PCM aperture. No source identity or listening-quality claim is introduced. */
internal object NexusSoundTimbreRetake {
    const val POLICY="asterion.sound-acquired-timbre-retake/1"
    private val vocabulary=setOf("low-band energy","mid-band energy","high-band energy","balanced-band energy",
        "concentrated partial energy","diffuse spectral energy")
    private fun terms(row:JSONObject,key:String):Set<String>{
        val a=row.getJSONArray(key)
        return (0 until a.length()).map(a::getString).toSet().also{require(it.size==a.length()&&vocabulary.containsAll(it))}
    }
    fun verify(row:JSONObject,position:Long,frames:Int,sha:String):Boolean{
        require(row.getString("policy")==POLICY&&row.getLong("observedThrough")==position&&
            row.getString("pcmSha256")==sha&&NexusCorpusProtocol.sha.matches(sha)&&
            row.getBoolean("sameLearnedContextAndClock")&&!row.getBoolean("rawAudioReused")&&
            row.getBoolean("comparedQuantizedInterior")&&!row.getBoolean("claimsInstrumentIdentity")&&
            !row.getBoolean("independentMusicalQualityAccepted"))
        val offset=row.getLong("deliveryOffset")
        val count=row.getLong("comparedFrames")
        require(offset>=0&&count>0&&Math.addExact(offset,count)<=frames.toLong())
        val want=terms(row,"wanted");val base=terms(row,"baselineObserved");val next=terms(row,"candidateObserved")
        require(want.isNotEmpty()&&base.isNotEmpty()&&next.isNotEmpty())
        val old=want.intersect(base);val new=want.intersect(next);val preserve=new.containsAll(old)
        require(row.getInt("baselineMatched")==old.size&&row.getInt("candidateMatched")==new.size&&
            row.getBoolean("everyMatchedAxisPreserved")==preserve&&old.size<want.size)
        val level=row.getDouble("relativeLevelChange");val dynamics=row.getDouble("relativeEnvelopeChange");val width=row.getDouble("stereoWidthChange")
        require(level.isFinite()&&level>=0&&dynamics in 0.0..1.000000001&&width in 0.0..1.000000001)
        val selected=new.size>old.size&&preserve&&row.getBoolean("harmonicGoalNonregressive")&&
            level<=0.20&&dynamics<=0.18&&width<=0.15
        require(row.getBoolean("selectedAlternative")==selected)
        return selected
    }
}

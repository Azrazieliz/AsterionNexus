package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.Signature
import kotlin.math.*

/** A conservative, prospective decision about a specified workload. Bands
 * are engineering deadbands, not estimates of population confidence. */
internal object NexusPairedDecision {
    const val policy="nexus.paired-preservation/2"
    const val structure="nexus.production-structure/1"
    fun structural(profile:String)=profile in setOf("E03","E05","E06")
    private val p=NexusCorpusProtocol
    private data class Limit(val gain:Double,val noise:Double,val veto:Double=Double.POSITIVE_INFINITY)
    private fun limits(profile:String):Map<String,Limit>{
        val exact=Limit(1.0,0.0,0.0)
        val guard=Limit(Double.POSITIVE_INFINITY,0.008)
        val box=Limit(0.025,0.005)
        return when(profile){
            "E03"->mapOf("width" to box,"height" to box,"depth" to box,
                "duplicateFaces" to exact,"unusedVertices" to exact,"degenerateFaces" to exact,
                "unboundVertices" to exact,"nonManifoldEdges" to exact,"windingConflicts" to exact,
                "weightDefect" to Limit(0.001,0.00001,0.001),"jointDiscontinuity" to guard,"worstTriangleDistortion" to guard)
            "E04"->mapOf("horizontalTravel" to box,"verticalTravel" to box,
                "relativeMotionJitter" to guard,"velocityVariation" to guard,"motionResidual" to Limit(0.015,0.002),
                "untrackedRegions" to exact,"ambiguousBlocks" to Limit(Double.POSITIVE_INFINITY,0.0))
            "E05","E06"->mapOf("durationSamples" to Limit(if(profile=="E05")160.0 else 80.0,8.0),
                "energyContour" to Limit(0.012,0.002),"scaleBands" to Limit(0.012,0.002),
                "periodicity" to Limit(0.025,0.004),"dcOffset" to Limit(Double.POSITIVE_INFINITY,0.002,0.05),
                "pitchContour" to Limit(0.10,0.02),"articulationEnvelope" to Limit(0.06,0.01),
                "jumpExcess" to guard,"recurrence" to Limit(0.012,0.002))
            "E07"->mapOf("competingLabelsAtOrAboveTruth" to exact,"squaredProbabilityError" to Limit(0.03,0.004),
                "negativeLogLikelihood" to Limit(0.04,0.006))
            "E08"->mapOf("interiorMiss" to box,"exteriorLeakage" to box,
                "boxBrier" to Limit(0.015,0.002),"softOverlapLoss" to box)
            "E09"->mapOf("unreachableNodes" to exact,"duplicateKeys" to exact,"missingPaths" to exact,
                "contradictedValues" to exact,"failedRelations" to exact)
            else->error("Unsupported comparison")
        }
    }
    fun streams(profile:String)=if(profile in setOf("E07","E08"))1 else 3
    fun seed(id:String,stream:Int)=p.digest("$policy/$id/$stream")
    private fun JSONArray.rows()=(0 until length()).map{getJSONObject(it)}
    fun caseId(row:JSONObject)=p.digest(p.copy(row).apply{
        // Targets, purpose and reference WAVs cannot influence the seed.
        remove("caseId");remove("truth");remove("purpose");remove("source");remove(NexusDevelopmentAudio.FIELD)
    })
    fun adjudicate(profile:String,spec:JSONObject,report:JSONObject):JSONObject{
        val cases=spec.getJSONArray("cases").rows()
        val measured=report.getJSONArray("measurements").rows()
        val axes=limits(profile).toMutableMap()
        if(spec.has("observationPolicy")){
            require(structural(profile)&&spec.getString("observationPolicy")==structure)
            // Additional guards cannot by themselves produce a release win.
            if(profile=="E03"){
                val validLink=Limit(Double.POSITIVE_INFINITY,0.0,0.0)
                axes["disconnectedVertexLinks"]=validLink
                axes["branchedVertexLinks"]=validLink
            }else{
                axes[if(profile=="E06")"vocalBandPath" else "octavePooledPath"]=Limit(Double.POSITIVE_INFINITY,0.008)
                axes["relativeTimingDrift"]=Limit(Double.POSITIVE_INFINITY,0.005)
                axes["spectralRecurrence"]=Limit(Double.POSITIVE_INFINITY,0.008)
            }
        }
        val repeats=streams(profile)
        require(cases.size>=3&&cases.size<=Int.MAX_VALUE/repeats&&cases.map{it.getString("caseId")}.distinct().size==cases.size)
        require(measured.size==cases.size*repeats)
        val adverse=JSONArray();val gains=JSONArray();val veto=JSONArray()
        val qualified=mutableSetOf<String>()
        val corrective=NexusVoiceCorrectiveComparison.admit(profile,report)
        val correctiveWins=corrective?.required?.associateWith{mutableSetOf<String>()}.orEmpty()
        val trace=JSONArray()
        for((i,case) in cases.withIndex()){
            val id=case.getString("caseId");val purpose=case.getString("purpose")
            require(caseId(case)==id)
            val streamed=case.has(NexusDevelopmentAudio.FIELD)
            val controls=if(!streamed)axes else axes.toMutableMap().apply{
                require(spec.getString("observationPolicy")==structure)
                val rate=NexusDevelopmentAudio.validate(profile,case).getInt("sampleRate")
                val protect=Limit(Double.POSITIVE_INFINITY,0.0)
                for(key in listOf("sectionDynamics","sectionRecurrence","levelError","worstSection","clippedFraction"))put(key,protect)
                if(profile=="E06"){
                    // Same 10 ms and 1 ms bands as the old 8 kHz controls.
                    put("durationSamples",Limit(rate/100.0,rate/1000.0))
                    put("unresolvedNotes",Limit(Double.POSITIVE_INFINITY,0.0,0.0))
                    put("noteCents",protect)
                }else for(key in listOf("pitchClassPath","onsetPath","thematicRecurrence"))put(key,protect)
            }
            val group=measured.subList(i*repeats,(i+1)*repeats)
            for((j,row) in group.withIndex()){
                require(row.getString("case")==id&&row.getString("purpose")==purpose&&row.getString("seed")==seed(id,j))
                for(side in listOf("before","after")){
                    val observation=row.getJSONObject(side)
                    if(streamed)NexusDevelopmentAudio.verify(profile,case,observation)
                    require(observation.getString("revision")==report.getString(side+"Revision")&&
                        !observation.getBoolean("canonicalWrite")&&!observation.getBoolean("qualityAccepted")&&
                        p.sha.matches(observation.getString("outputDigest"))&&observation.getJSONObject("errors").keys().asSequence().toSet()==controls.keys)
                }
                require(row.getJSONObject("before").getString("scope")==row.getJSONObject("after").getString("scope"))
            }
            val strong=mutableSetOf<String>()
            val lowerByAxis=linkedMapOf<String,Double>()
            for((key,limit) in controls){
                val differences=group.map{row->
                    fun value(side:String)=row.getJSONObject(side).getJSONObject("errors").getDouble(key).also{require(it.isFinite()&&it>=0)}
                    val old=value("before");val new=value("after")
                    val d=old-new
                    fun evidence()=JSONObject().put("case",id).put("field",key).put("seed",row.getString("seed"))
                        .put("before",old).put("after",new).put("tolerance",limit.noise)
                    if(new>limit.veto)veto.put(evidence())
                    if(d< -limit.noise)adverse.put(evidence())
                    d
                }
                val floor=differences.minOrNull()!!
                val spread=differences.maxOrNull()!!-floor
                val lower=floor-spread*0.5
                if(corrective!=null)lowerByAxis[key]=lower
                trace.put(JSONObject().put("case",id).put("axis",key).put("worst",floor).put("range",spread)
                    .put("tolerance",limit.noise).put("required",if(limit.gain.isFinite())limit.gain else JSONObject.NULL))
                if(lower>=limit.gain){
                    strong.add(key)
                    gains.put(JSONObject().put("case",id).put("field",key).put("lower",lower))
                }
            }
            val meaningful=when(profile){
                "E03"->strong.any{it in setOf("width","height","depth","degenerateFaces","nonManifoldEdges","unboundVertices","windingConflicts")}
                "E04"->strong.any{it.endsWith("Travel")}
                "E05"->strong.any{it in setOf("energyContour","recurrence")}&&strong.any{it in setOf("scaleBands","periodicity","pitchContour")}
                "E06"->strong.any{it in setOf("pitchContour","periodicity")}&&strong.any{it in setOf("articulationEnvelope","energyContour")}
                "E07"->"competingLabelsAtOrAboveTruth" in strong||strong.containsAll(listOf("squaredProbabilityError","negativeLogLikelihood"))
                "E08"->"softOverlapLoss" in strong&&"boxBrier" in strong
                else->"failedRelations" in strong||"contradictedValues" in strong||"missingPaths" in strong
            }
            if(purpose=="novel"){
                if(corrective==null){if(meaningful)qualified.add(id)}
                else{
                    val wins=NexusVoiceCorrectiveComparison.improved(corrective,case,lowerByAxis)
                    for(won in wins)correctiveWins.getValue(won).add(id)
                    if(wins.isNotEmpty())qualified.add(id)
                }
            }
        }
        val coverage=listOf("novel","preserve","difficult").all{purpose->cases.count{it.getString("purpose")==purpose}>=2}&&
            when(profile){
                "E07"->cases.map{it.getInt("truth")}.toSet()==setOf(0,1,2)
                "E06"->cases.any{it.getJSONArray("notes").length()>0}&&cases.any{it.getJSONArray("notes").length()==0}
                "E09"->cases.any{it.getJSONArray("truth").rows().any{f->f.has("related")}}
                else->true
            }
        val corrected=corrective==null||correctiveWins.values.all{it.size>=2}
        val writerRefresh=profile=="E07"&&report.has(NexusWriterControllerRefresh.FIELD)
        val documentGain=if(writerRefresh)NexusWriterControllerRefresh.documentGain(report)else null
        val preservation=if(writerRefresh)measured.all{row->
            p.same(row.getJSONObject("before").getJSONObject("errors"),row.getJSONObject("after").getJSONObject("errors"))
        }else true
        val result=when{
            adverse.length()>0->"regression"
            veto.length()>0||!coverage||!corrected||(!writerRefresh&&qualified.size<2)||(writerRefresh&&(!preservation||documentGain==null))||!NexusCompetenceQualification.covers(report)||
                spec.optString("policy")!=policy||!spec.optBoolean("activate")->"inconclusive"
            else->"beneficial"
        }
        return JSONObject().put("decision",result).put("coverage",coverage).put("regressions",adverse)
            .put("critical",veto).put("gains",gains).put("novelWins",qualified.size).put("intervals",trace).apply{
                if(writerRefresh)put("writerControllerDocumentGain",documentGain?:JSONObject.NULL).put("unchangedEntailmentErrors",preservation)
                if(corrective!=null){put("correctiveCoverage",corrected).put("correctiveNovelWins",JSONObject(correctiveWins.mapValues{(_,cases)->JSONArray(cases.sorted())}))
                    if(corrective.unresolved.isNotEmpty())put("correctiveUnaddressed",JSONArray(corrective.unresolved.sorted()))
                }
            }
    }
    private fun payload(report:JSONObject)=p.utf8(policy+"/"+NexusComparisonRecord.digest(report,detached=true))
    fun seal(report:JSONObject){report.put("proof",p.hex(NexusExecutableKeys.sign(payload(report))))}
    fun verify(report:JSONObject){
        val signature=report.getString("proof")
        require(signature.length in 128..160&&signature.length%2==0)
        require(Signature.getInstance("SHA256withECDSA").run{
            initVerify(NexusExecutableKeys.operator());update(payload(report))
            verify(signature.chunked(2).map{it.toInt(16).toByte()}.toByteArray())
        })
    }
}

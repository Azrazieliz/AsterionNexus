package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** An exact signed style owns its intended same-style original roster.
 * This subordinate measured operator owns only held-supported coarse detail
 * residuals. It never becomes a competing creative/style identity. */
internal object NexusSubordinateStyleLaw {
    const val SCHEMA="nexus.subordinate-style-detail/1"
    private val p=NexusCorpusProtocol
    fun namespace(authority:JSONObject):String=UUID.nameUUIDFromBytes(p.utf8("subordinate-style/"+p.digest(authority))).toString()
    fun proof(authority:JSONObject,fit:List<JSONObject>,held:JSONObject):JSONObject{
        require(authority.getString("profile")=="K04"&&p.uuid.matches(authority.getString("namespace"))&&
            listOf("revision","sha256","manifestChunk").all{p.sha.matches(authority.getString(it))})
        val sources=fit+held
        val row=JSONObject().put("schema",SCHEMA).put("authority",authority).put("fit",JSONArray(fit)).put("held",held)
            .put("scope","native-coarse-residual-detail-only").put("independentQualityAccepted",false)
        require(fit.size>=2&&sources.map{it.getString("originalSha256")}.distinct().size==sources.size)
        require(sources.map{it.getString("subjectNamespace")}.distinct().size==sources.size&&
            sources.map{it.getString("subjectIdentity")}.distinct().size==sources.size)
        require(sources.all{p.sha.matches(it.getString("receiptSha256"))&&p.sha.matches(it.getString("originalSha256"))&&
            p.uuid.matches(it.getString("subjectNamespace"))&&it.getString("subjectIdentity").isNotBlank()})
        return row
    }
    fun roots(row:JSONObject):List<JSONObject> = (0 until row.getJSONArray("fit").length()).map(row.getJSONArray("fit")::getJSONObject)+row.getJSONObject("held")
    fun distinctSubject(proof:JSONObject,namespace:String,identity:String)=roots(proof).none{
        it.getString("subjectNamespace")==namespace||it.getString("subjectIdentity")==identity
    }
    private fun supported(report:JSONObject?):Boolean{
        if(report==null)return false
        val directions=report.optJSONArray("directions")?:return false
        return report.optInt("distinct")>=3&&report.optInt("active")>0&&(0 until directions.length()).any{i->
            val row=directions.getJSONObject(i);val before=row.optDouble("unmodifiedMse");val after=row.optDouble("selectedMse")
            row.optString("decision")=="updated"&&row.optInt("fitWorks")>=2&&before.isFinite()&&after.isFinite()&&before>after&&after>=0
        }
    }
    /** The native full-original bank reserves the final source before fit.
     * Refuse a changed holdout, near-duplicate collapse or palette-only study. */
    fun fit(report:JSONObject,source:JSONObject):JSONObject?{
        val survey=report.optJSONObject("survey")?:return null
        val rows=roots(source)
        if(survey.optInt("originals")!=rows.size||survey.optInt("independentGroups")!=rows.size||survey.optInt("selectionIndex")!=rows.lastIndex||
            (survey.optJSONArray("nearDuplicates")?.length()?:-1)!=0)return null
        val luminance=supported(survey.optJSONObject("lift"))
        val chroma=survey.optJSONObject("chromaLift")
        val color=supported(chroma?.optJSONObject("redGreen"))||supported(chroma?.optJSONObject("blueGreen"))
        if(!luminance&&!color)return null
        return JSONObject().put("luminanceDetail",luminance).put("chromaticDetail",color).put("lawReportSha256",p.digest(survey))
            .put("independentQualityAccepted",false).put("sourcePixelsReplayed",false)
    }
    /** Independently measure the actual final original's residual
     * compatibility with the frozen source law. No new parameter update and
     * no inference that the law caused artistic improvement. */
    fun residualAgreement(rule:JSONObject,survey:JSONObject):JSONObject?{
        val field=rule.getJSONObject("structure").getJSONObject("field")
        val evidence=JSONArray()
        fun evaluate(name:String,predictor:JSONObject?,moments:JSONArray?){
            if(predictor==null||moments==null)return
            val filters=predictor.getJSONArray("filters");require(filters.length()==4&&moments.length()==4)
            for(axis in 0..3){
                val kernel=filters.optJSONArray(axis)?:continue
                val raw=moments.getJSONArray(axis);require(raw.length()==28&&kernel.length()==6)
                val values=DoubleArray(6){kernel.getDouble(it).also{v->require(v.isFinite())}}
                val matrix=Array(7){DoubleArray(7)};var at=0
                for(i in 0..6)for(j in i..6){val v=raw.getDouble(at++);require(v.isFinite());matrix[i][j]=v;matrix[j][i]=v}
                val baseline=matrix[6][6];if(baseline<=1e-10)continue
                var residual=baseline
                for(i in 0..5){residual-=2*values[i]*matrix[i][6];for(j in 0..5)residual+=values[i]*values[j]*matrix[i][j]}
                require(residual.isFinite()&&residual>=-1e-10)
                evidence.put(JSONObject().put("axis",axis).put("channel",name).put("unmodifiedMse",baseline)
                    .put("frozenLawMse",residual.coerceAtLeast(0.0)).put("agreement",residual<baseline))
            }
        }
        evaluate("luminance",field.optJSONObject("lift"),survey.optJSONArray("lift"))
        val chroma=field.optJSONObject("chroma_lift")?.getJSONArray("opponents")
        val observed=survey.optJSONArray("chromaLift")
        if(chroma!=null&&observed!=null)for(i in 0..1)evaluate(if(i==0)"red-green" else "blue-green",chroma.optJSONObject(i),observed.optJSONArray(i))
        if(evidence.length()==0)return null
        return JSONObject().put("channels",evidence).put("lawAgreement",(0 until evidence.length()).all{evidence.getJSONObject(it).getBoolean("agreement")})
            .put("causalUtilityEstablished",false).put("independentQualityAccepted",false)
    }
    fun applied(record:JSONObject,proof:JSONObject,subordinate:JSONObject):JSONObject?{
        val attachment=record.optJSONObject("artworkSubordinateStyleDetail")?:return null
        if(!p.same(attachment.getJSONObject("authority"),proof.getJSONObject("authority"))||
            !p.same(attachment.getJSONObject("subordinate"),subordinate)||attachment.optString("scope")!="native-coarse-residual-detail-only")return null
        val construction=record.getJSONObject("artworkConstruction")
        val characters=construction.getJSONArray("characters")
        val subject=characters.optJSONObject(0)?:return null
        if(characters.length()!=1||subject.optString("id")!=attachment.getString("subjectIdentity")||
            !distinctSubject(proof,attachment.getString("subjectNamespace"),subject.getString("id")))return null
        val final=record.getJSONObject("artworkFullRaster").getString("rgbaSha256")
        val actual=record.optJSONArray("artworkFinalK01ObservedAppearance")?:return null
        val subjectObservation=(0 until actual.length()).map(actual::getJSONObject).singleOrNull{
            it.optString("identity")==subject.getString("id")&&it.optJSONObject("knowledge")?.optString("namespace")==attachment.getString("subjectNamespace")&&
                it.optInt("stableChannels")>0&&it.optDouble("support")>0&&it.optString("rasterSha256")==final
        }?:return null
        val phases=record.getJSONArray("artworkPhases")
        var observed=0L;var changed=0L
        for(i in 0 until phases.length()){
            val phase=phases.getJSONObject(i)
            val selected=if(phase.optString("state")=="constructed")phase.optJSONObject("construction")?.takeIf{it.optString("rasterSha256")==phase.optString("rasterSha256")}
            else if(phase.optString("selection")=="candidate")phase.optJSONArray("candidates")?.let{candidates->(0 until candidates.length()).map(candidates::getJSONObject).singleOrNull{
                it.optString("seed")==phase.optString("winnerSeed")&&it.optString("rasterSha256")==phase.optString("winnerRasterSha256")
            }}else null
            if(selected==null)continue
            val detail=selected.optJSONObject("matchedStyleDetail")?:continue
            if(detail.optString("schema")!="asterion.k04-coarse-matched-detail/1")continue
            val count=detail.optLong("actualObservedSamplesThisRun",-1);val changedCount=detail.optLong("actualChangedSamplesThisRun",-1)
            val color=detail.optJSONObject("chromatic")
            val cCount=color?.optLong("actualObservedSamplesThisRun",0)?:0
            val cChanged=color?.optLong("actualChangedSamplesThisRun",0)?:0
            if(count<0||changedCount !in 0L..count||cCount<0||cChanged !in 0L..cCount)return null
            observed=Math.addExact(observed,Math.addExact(count,cCount));changed=Math.addExact(changed,Math.addExact(changedCount,cChanged))
        }
        if(changed==0L)return null
        return JSONObject().put("schema","nexus.subordinate-style-actual-detail-use/1").put("authority",proof.getJSONObject("authority"))
            .put("subordinate",subordinate).put("subject",attachment.getString("subjectNamespace")).put("subjectObservationSha256",p.digest(subjectObservation)).put("observedSamples",observed)
            .put("changedSamples",changed).put("sourcePixelsReplayed",false).put("independentQualityAccepted",false)
    }
}

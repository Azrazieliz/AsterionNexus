package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Reuse the independent native full-original K04 raster surveys collected by
 * the ordinary measured-domain worker. This verifies the actual enrolled contour
 * law against its separately held control, not a producer score, artistic style
 * identity or causal attribution. The held control is never optimizer material. */
internal object NexusCreatorStyleUseCore {
    const val SCHEMA="nexus.creator-downstream-style-use/1"
    private const val WITNESS="asterion.k04-production-raster-witness/1"
    private const val UNIT="normalized-luma-code-gradient-energy"
    private const val METRIC="cell-luma-gradient-energy"
    private val p=NexusCorpusProtocol
    private data class Survey(val width:Long,val height:Long,val edge:Long,val coverage:String,val values:List<Double>)
    private fun survey(v:JSONObject,sha:String):Survey? {
        if(v.optString("schema")!="asterion.raster-survey/1"||v.optString("sha256")!=sha)return null
        val w=v.optLong("width");val h=v.optLong("height");val e=v.optLong("edge")
        val coverage=v.optString("coverageDigest")
        if(w<4||h<4||e<=0||!p.sha.matches(coverage))return null
        val covered=runCatching{Math.multiplyExact(w,h)}.getOrNull()?:return null
        val windows=runCatching{Math.multiplyExact(1+(w-1)/e,1+(h-1)/e)}.getOrNull()?:return null
        if(v.optLong("covered")!=covered||v.optLong("windows")!=windows)return null
        val cells=v.optJSONArray("cells")?:return null
        if(cells.length()!=16)return null
        val values=ArrayList<Double>()
        repeat(cells.length()){i->
            val row=cells.optJSONArray(i)?:return null
            if(row.length()!=14||row.optDouble(0) !in Double.MIN_VALUE..1.0)return null
            val g=(10..13).map{row.optDouble(it)}
            if(g.any{it !in 0.0..2.0})return null
            val n=g.sum();if(n>2.0+1e-12)return null
            values+=n.coerceAtMost(2.0)
        }
        return Survey(w,h,e,coverage,values)
    }
    fun hasEnrollment(descriptor:JSONObject):Boolean=enrollment(descriptor).isNotEmpty()
    private fun enrollment(descriptor:JSONObject):Map<String,JSONObject>{
        val fields=descriptor.optJSONObject("fields")?:return emptyMap()
        return fields.keys().asSequence().mapNotNull{field->
            val rule=fields.getJSONObject(field).optJSONObject("measurementLearning")?:return@mapNotNull null
            val policy=rule.optJSONObject("productionWitness")?:return@mapNotNull null
            if(rule.optString("kind")!="style-contour"||rule.optString("units")!=UNIT||
                policy.optString("schema")!=WITNESS||policy.optString("metric")!=METRIC||
                policy.optString("controlRole")!="independent-held-out")null else field to policy
        }.toMap()
    }
    fun compare(descriptor:JSONObject,receipt:JSONObject,receiptSha:String,witnesses:JSONArray):List<JSONObject>{
        if(receipt.optString("schema")!="nexus.generated-content/1"||receipt.optString("profile") !in setOf("E01","E02")||
            !p.sha.matches(receiptSha))return emptyList()
        val enrolled=enrollment(descriptor)
        if(enrolled.isEmpty())return emptyList()
        val files=receipt.optJSONArray("files")?:return emptyList()
        val outputs=(0 until files.length()).mapNotNull{i->
            files.optJSONObject(i)?.takeIf{it.optString("mime")=="image/png"}?.optString("sha256")?.takeIf(p.sha::matches)
        }.toSet()
        val byOutput=linkedMapOf<String,MutableMap<String,JSONObject>>()
        val conflicted=mutableSetOf<String>()
        repeat(witnesses.length()){i->
            val row=witnesses.optJSONObject(i)?:return@repeat
            if(row.optString("schema")!=WITNESS||row.optString("receiptSha256")!=receiptSha)return@repeat
            val field=row.optString("field");val law=enrolled[field]?:return@repeat
            val source=law.optString("controlSha256");val threshold=law.optDouble("maximumAbsoluteDifference")
            val roots=law.optJSONArray("teachingRoots")?:return@repeat
            val teaching=(0 until roots.length()).map{roots.optString(it)}.toSet()
            if(!p.sha.matches(source)||source in teaching||teaching.isEmpty()||!teaching.all(p.sha::matches)||threshold !in 0.0..2.0)return@repeat
            val out=row.optJSONObject("output")?:return@repeat
            val output=out.optString("sha256")
            if(output !in outputs||output==source||output in teaching)return@repeat
            val control=row.optJSONObject("control")?:return@repeat
            val a=survey(out,output)?:return@repeat
            val z=survey(control,source)?:return@repeat
            if(a.width!=z.width||a.height!=z.height||a.edge!=z.edge||a.coverage==z.coverage)return@repeat
            val worst=a.values.zip(z.values).maxOf{(x,y)->abs(x-y)}
            val bound=JSONObject().put("field",field).put("metric",METRIC).put("unit",UNIT)
                .put("controlSha256",source).put("controlCoverage",z.coverage).put("outputCoverage",a.coverage)
                .put("sourceWitnessSha256",p.digest(row)).put("lawSha256",p.digest(law))
                .put("maximumObservedDifference",worst).put("enrolledMaximumDifference",threshold)
                .put("withinAuthoredTolerance",worst<=threshold)
            val group=byOutput.getOrPut(output){linkedMapOf()}
            val prior=group.putIfAbsent(field,bound)
            if(prior!=null&&!p.same(prior,bound))conflicted+=output
        }
        return byOutput.mapNotNull{(output,rows)->
            if(output in conflicted)return@mapNotNull null
            val failure=rows.values.any{!it.getBoolean("withinAuthoredTolerance")}
            JSONObject().put("schema",SCHEMA).put("outputSha256",output)
                .put("verifiedPositiveUse",!failure&&rows.keys==enrolled.keys)
                .put("diagnosticFailure",failure).put("measuredFields",JSONArray(rows.toSortedMap().values.toList()))
                .put("enrolledFields",enrolled.size).put("unresolvedFields",enrolled.size-rows.size)
                .put("productionQualityAccepted",false).put("causalUtilityEstablished",false)
        }
    }
}

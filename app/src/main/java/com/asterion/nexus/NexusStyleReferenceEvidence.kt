package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Compact native learned-context evidence from actual independently
 * preserved original surveys. It is not a style identity claim, target
 * palette, acceptance criterion or image transfer operation. */
internal object NexusStyleReferenceEvidence {
    private val p=NexusCorpusProtocol
    fun context(report:JSONObject?,authority:JSONObject):JSONObject?{
        if(report==null||report.optString("schema") !in setOf("asterion.creator-style-reference-synthesis/2","asterion.creator-style-reference-synthesis/3","asterion.creator-style-reference-synthesis/4")||
            report.optString("state")!="measured-conditional-style-source-statistics"||
            !report.optBoolean("fitOriginalGroupsDisjoint")||report.optBoolean("heldoutIncludedInFit",true)||
            report.optBoolean("independentStyleIdentityEstablished",true)||report.optBoolean("canonicalTruth",true))return null
        val roots=report.getJSONArray("fitSources");val held=report.getString("heldoutRoot")
        if(!p.sha.matches(held)||roots.length()<2)return null
        val actual=linkedSetOf<String>()
        for(i in 0 until roots.length()){
            val row=roots.getJSONObject(i);val root=row.getString("sourceRoot")
            if(!p.sha.matches(root)||root==held||!p.sha.matches(row.getString("surveyDigest"))||!actual.add(root))return null
        }
        val features=report.getJSONArray("features");val observed=JSONArray();val names=mutableSetOf<String>()
        val bounds=mapOf("luminanceMean" to (0.0..1.0),"withinCellLuminanceDeviation" to (0.0..1.0),
            "redMinusGreen" to (-1.0..1.0),"blueMinusGreen" to (-1.0..1.0),"localLuminanceMeanDeviation" to (0.0..1.0))
        for(i in 0 until features.length()){
            val row=features.getJSONObject(i);val name=row.getString("metric")
            // Original pixel gradients depend on source scale. They are not
            // silently transferred into a different output's stroke width.
            val scale=bounds[name]?:continue
            if(row.optBoolean("sameOriginalScaleRequired",true)||!names.add(name))continue
            val range=row.getJSONArray("fitRange");val median=row.getDouble("fitMedian")
            if(range.length()!=2||median !in scale||range.getDouble(0) !in scale||range.getDouble(1) !in scale||
                median<range.getDouble(0)||median>range.getDouble(1))continue
            val measurement=JSONObject().put("metric",name).put("fitMedian",median).put("fitRange",range)
            if(row.optBoolean("heldComparable")){
                val heldValue=row.optDouble("heldMeasured",Double.NaN)
                if(heldValue in scale){measurement.put("heldMeasured",heldValue)
                    .put("heldOutsideFitRange",maxOf(range.getDouble(0)-heldValue,heldValue-range.getDouble(1),0.0))}
            }
            observed.put(measurement)
        }
        if(observed.length()==0)return null
        val result=JSONObject().put("authority",authority).put("fitOriginals",JSONArray(actual.toList())).put("withheldOriginal",held)
            .put("conditionalOriginalAppearanceStatistics",observed)
            .put("scope","Original opaque-raster source statistics; scene-dependent variation, not universal Style or required rendering values")
            .put("identityEstablished",false).put("qualityAccepted",false)
        val structure=report.optJSONObject("directionalStructure")
        if(report.optString("schema") in setOf("asterion.creator-style-reference-synthesis/3","asterion.creator-style-reference-synthesis/4")&&structure!=null&&
            structure.optBoolean("localTensorRotationInvariant")&&!structure.optBoolean("absoluteStrokeDirectionInferred",true)&&
            !structure.optBoolean("universalStyleLawEstablished",true)&&structure.optString("heldoutRoot")==held){
            val fit=structure.getJSONArray("fitRoots")
            val fitted=(0 until fit.length()).map(fit::getString)
            if(fitted.distinct().size==fitted.size&&fitted.size>=2&&fitted.all{it in actual}){
                val rows=structure.getJSONArray("measurements")
                val descriptors=JSONArray()
                for(i in 0 until rows.length()){
                    val row=rows.getJSONObject(i)
                    val metric=row.getString("metric")
                    if(metric !in setOf("localDirectionalCoherence","crossCellDirectionConcentration")||row.optBoolean("directionCopied",true))continue
                    val range=row.getJSONArray("fitRange");val median=row.getDouble("fitMedian")
                    if(range.length()!=2||range.getDouble(0) !in 0.0..1.0||range.getDouble(1) !in 0.0..1.0||
                        median !in range.getDouble(0)..range.getDouble(1))continue
                    val descriptor=JSONObject().put("metric",metric).put("fitMedian",median).put("fitRange",range)
                    val heldValue=row.optDouble("heldMeasured",Double.NaN)
                    if(row.optBoolean("heldComparable")&&heldValue in 0.0..1.0)descriptor.put("heldMeasured",heldValue)
                    descriptors.put(descriptor)
                }
                if(descriptors.length()>0)result.put("directionalSourceStructure",JSONObject().put("fitOriginals",JSONArray(fitted))
                    .put("withheldOriginal",held).put("descriptors",descriptors)
                    .put("scope","Conditional rotation-invariant local luminance tensor coherence; no fixed stroke direction or width"))
            }
        }
        if(report.optString("schema")=="asterion.creator-style-reference-synthesis/4"){
            val regional=report.optJSONObject("regionalAppearanceRelations")
            if(regional!=null&&regional.optString("schema")=="asterion.style-regional-appearance-relations/1"&&
                regional.optString("heldoutRoot")==held&&regional.optBoolean("fitPredictionsExcludeHoldout")&&
                !regional.optBoolean("universalStyleLawEstablished",true)){
                val projected=JSONArray()
                val surveyByRoot=(0 until roots.length()).associate{ roots.getJSONObject(it).let{r->r.getString("sourceRoot") to r.getString("surveyDigest")} }
                val heldSurvey=report.optJSONObject("heldoutSource")?.optString("surveyDigest")
                val records=regional.optJSONArray("relations")?:JSONArray()
                for(i in 0 until records.length()){
                    val row=records.getJSONObject(i)
                    val label=row.optString("regionLabel");val role=row.optString("rolePath")
                    if(label.isBlank()||role.isBlank()||row.optBoolean("samePhysicalRegionEstablished",true)||row.optBoolean("absolutePaletteCopied",true))continue
                    val witnesses=row.optJSONArray("fitSourceWitnesses")?:continue
                    val fitted=linkedSetOf<String>()
                    fun valid(w:JSONObject,expectedSurvey:String?):Boolean=
                        expectedSurvey!=null&&p.sha.matches(expectedSurvey)&&w.optString("surveyDigest")==expectedSurvey&&
                        p.sha.matches(w.optString("acquiredOutputSha256"))&&w.optLong("acquiredWindow",-1)>=0&&
                        w.optLong("insidePixels",0)>0&&w.optLong("outsidePixels",0)>0&&w.optBoolean("boundaryCellsExcluded")&&
                        w.optJSONArray("values")?.length()==4
                    val fitRows=(0 until witnesses.length()).map(witnesses::getJSONObject)
                    if(fitRows.size<2||fitRows.any{w->val root=w.optString("sourceRoot");root !in actual||!fitted.add(root)||!valid(w,surveyByRoot[root])})continue
                    val heldRow=row.optJSONObject("heldSourceWitness")?.takeIf{it.optString("sourceRoot")==held&&valid(it,heldSurvey)}
                    val measurements=JSONArray()
                    val metricNames=listOf("relativeLuminance","relativeLocalContrast","relativeRedGreen","relativeBlueGreen")
                    metricNames.forEachIndexed{index,name->
                        val scale=if(index<2)1.0 else 2.0
                        val values=fitRows.map{it.getJSONArray("values").optDouble(index,Double.NaN)}.sorted()
                        if(values.any{it !in -scale..scale})return@forEachIndexed
                        val median=(values[(values.size-1)/2]+values[values.size/2])*0.5
                        val descriptor=JSONObject().put("metric",name).put("fitMedian",median)
                            .put("fitRange",JSONArray(listOf(values.first(),values.last())))
                        heldRow?.getJSONArray("values")?.optDouble(index,Double.NaN)?.takeIf{it in -scale..scale}?.let{v->
                            descriptor.put("heldMeasured",v).put("heldAbsoluteResidual",kotlin.math.abs(v-median))
                                .put("heldDirectionAgrees",if(values.first()>0)v>0 else if(values.last()<0)v<0 else false)}
                        measurements.put(descriptor)
                    }
                    if(measurements.length()>0)projected.put(JSONObject().put("acquiredRegionLabel",label).put("acquiredRolePath",role)
                        .put("fitOriginals",JSONArray(fitted.toList())).put("withheldOriginal",held).put("conditionalRelativeAppearance",measurements))
                }
                if(projected.length()>0)result.put("roleConditionedRelativeAppearance",projected)
            }
        }
        val pair=report.optJSONObject("pairedRoleAppearance")
        if(pair?.optString("schema")=="asterion.creator-style-paired-role-appearance/1"&&pair.optString("heldoutRoot")==held&&
            pair.optBoolean("fitPredictionsExcludeHoldout")&&!pair.optBoolean("canonicalTruth",true)&&!pair.optBoolean("universalStyleLawEstablished",true)){
            val surveys=(0 until roots.length()).associate{roots.getJSONObject(it).let{r->r.getString("sourceRoot") to r.getString("surveyDigest")}}
            val heldSurvey=report.optJSONObject("heldoutSource")?.optString("surveyDigest")
            fun delta(w:JSONObject,root:String,survey:String?):List<Double>?{
                if(survey==null||!p.sha.matches(survey)||w.optString("sourceRoot")!=root||w.optString("surveyDigest")!=survey||!w.optBoolean("disjointOriginalPixels"))return null
                fun inside(x:JSONObject):Pair<List<Long>,List<Double>>?{
                    if(x.optString("sourceRoot")!=root||x.optString("surveyDigest")!=survey||!p.sha.matches(x.optString("acquiredOutputSha256"))||
                        x.optLong("acquiredWindow",-1)<0||x.optLong("insidePixels",0)<=0||!x.optBoolean("boundaryCellsExcluded"))return null
                    val box=x.optJSONArray("originalAperture")?.takeIf{it.length()==4}?:return null
                    val a=(0..3).map{box.optLong(it,-1)}
                    if(a.any{it<0}||a[2]<=a[0]||a[3]<=a[1])return null
                    val values=x.optJSONArray("insideValues")?.takeIf{it.length()==4}?:return null
                    val v=(0..3).map{values.optDouble(it,Double.NaN)}
                    if(v.indices.any{v[it] !in (if(it<2)0.0..1.0 else -1.0..1.0)})return null
                    return a to v
                }
                val a=inside(w.optJSONObject("left")?:return null)?:return null
                val z=inside(w.optJSONObject("right")?:return null)?:return null
                if(!(a.first[2]<=z.first[0]||z.first[2]<=a.first[0]||a.first[3]<=z.first[1]||z.first[3]<=a.first[1]))return null
                val d=(0..3).map{a.second[it]-z.second[it]}
                val retained=w.optJSONArray("relativeValues")?.takeIf{it.length()==4}?:return null
                if(d.indices.any{!(kotlin.math.abs(d[it]-retained.optDouble(it,Double.NaN))<=1e-12)})return null
                return d
            }
            val projected=JSONArray();val rows=pair.optJSONArray("relations")?:JSONArray()
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val a=row.optJSONObject("leftRole")?:continue;val z=row.optJSONObject("rightRole")?:continue
                fun role(r:JSONObject)=r.optString("rolePath").startsWith("/")&&r.optString("regionLabel").isNotBlank()
                if(!role(a)||!role(z)||(a.optString("rolePath")==z.optString("rolePath")&&a.optString("regionLabel")==z.optString("regionLabel"))||
                    row.optBoolean("samePhysicalRegionEstablished",true)||row.optBoolean("absolutePaletteCopied",true))continue
                val ws=row.optJSONArray("fitSourceWitnesses")?:continue;val fitted=linkedSetOf<String>();val values=mutableListOf<List<Double>>()
                for(j in 0 until ws.length()){val w=ws.getJSONObject(j);val root=w.optString("sourceRoot");if(root !in actual||!fitted.add(root))break
                    values.add(delta(w,root,surveys[root])?:break)}
                if(values.size!=ws.length()||values.size<2)continue
                val withheld=delta(row.optJSONObject("heldSourceWitness")?:continue,held,heldSurvey)?:continue
                val metrics=JSONArray()
                listOf("relativeLuminance","relativeLocalContrast","relativeRedGreen","relativeBlueGreen").forEachIndexed{j,name->
                    val sorted=values.map{it[j]}.sorted();val lo=sorted.first();val hi=sorted.last()
                    if((lo>0||hi<0)&&withheld[j] in lo..hi)metrics.put(JSONObject().put("metric",name).put("fitRange",JSONArray(listOf(lo,hi)))
                        .put("fitMedian",(sorted[(sorted.size-1)/2]+sorted[sorted.size/2])*0.5).put("heldMeasured",withheld[j]).put("heldDirectionAgrees",true))
                }
                if(metrics.length()>0)projected.put(JSONObject().put("leftRole",a).put("rightRole",z).put("fitOriginals",JSONArray(fitted.toList()))
                    .put("withheldOriginal",held).put("conditionalRelativeAppearance",metrics))
            }
            if(projected.length()>0)result.put("pairedRoleRelativeAppearance",projected)
        }
        return result
    }
}

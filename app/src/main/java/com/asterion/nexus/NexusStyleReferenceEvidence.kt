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
        return result
    }
}

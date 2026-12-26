package com.asterion.nexus

import org.json.JSONObject

/** Re-read evidence already measured during actual Artwork production.
 * Producer publication binds the encoded original to the final raw raster;
 * the independent authored K03 scene is checked separately by its exact
 * signed version. This is measured relative scene adherence, never an
 * empirical optical calibration or artistic/user quality label. */
internal object NexusCreatorArtworkUseCore {
    const val SCHEMA="nexus.creator-downstream-artwork-use/1"
    private val p=NexusCorpusProtocol
    fun publication(record:JSONObject,actual:JSONObject,output:String,bytes:Long):Boolean{
        val raw=record.optJSONObject("artworkFullRaster")?.optString("rgbaSha256")?:return false
        val proof=record.optJSONObject("progressivePng")?:return false
        return record.optString("schema")=="nexus.progressive-canvas/6"&&record.optString("artisticAcceptance")=="unreviewed"&&
            p.sha.matches(raw)&&p.sha.matches(output)&&record.optString("encodedSha256")==output&&
            actual.optString("schema")=="nexus.canvas-publication/1"&&actual.optString("work")==record.optString("canvasWork")&&
            actual.optLong("bytes")==bytes&&actual.optJSONObject("record")?.let{p.same(it,record)}==true&&
            proof.optString("schema")=="nexus.canvas-png-roundtrip/1"&&proof.optString("rgbaSha256")==raw&&
            proof.optString("encodedSha256")==output&&proof.optLong("bytes")==bytes&&
            proof.optInt("width")==record.optInt("width")&&proof.optInt("height")==record.optInt("height")&&
            record.optInt("width")>0&&record.optInt("height")>0
    }
    private fun valid(v:JSONObject,authority:JSONObject,record:JSONObject,raster:String):Boolean{
        if(v.optString("schema")!=NexusArtworkPhysicalReference.FEEDBACK||
            !p.same(v.optJSONObject("source")?:return false,authority)||
            v.optString("producerRevision")!=record.optString("revision")||v.optString("artworkHead")!=record.optString("artworkHead")||
            v.optString("candidateRasterSha256")!=raster||!p.sha.matches(raster)||v.optString("artisticAcceptance")!="unreviewed"||
            v.optBoolean("observedMaterialIdentity",true)||v.optLong("actualCommonProjectionCells")<=0||v.optInt("excludedAuthoredSubjects",-1)<0)return false
        if(listOf("candidateProjectionSha256","physicalProjectionSha256","physicalReceiptSha256","sourceFeatureKey","supportSha256").any{!p.sha.matches(v.optString(it))})return false
        val rows=v.optJSONArray("levels")?:return false
        if(rows.length()==0)return false
        var prev=0
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);val scale=row.optInt("scale")
            if(scale<=prev||(scale and (scale-1))!=0||row.optLong("channels")<=0||row.optLong("observedBlocks")<2||row.optLong("observedLinks",-1)<0||
                row.optDouble("cellResidual").let{!it.isFinite()||it<0.0}||
                !row.isNull("relationResidual")&&row.optDouble("relationResidual").let{!it.isFinite()||it<0.0})return false
            prev=scale
        }
        return true
    }
    fun physical(record:JSONObject,authority:JSONObject,actualScene:JSONObject):JSONObject?{
        val final=record.optJSONObject("artworkFinalPhysicalObservedAppearance")?:return null
        val raw=record.getJSONObject("artworkFullRaster").getString("rgbaSha256")
        if(authority.optString("profile")!="K03"||authority.optString("physicalSourceSha256")!=p.digest(actualScene)||
            actualScene.optString("schema")!=NexusArtworkPhysicalReference.SOURCE||
            !valid(final,authority,record,raw))return null
        val phases=record.optJSONArray("artworkPhases")?:return null
        val candidates=mutableListOf<Pair<String,JSONObject>>()
        var referenceVerified=false
        fun reference(view:JSONObject){
            if(view.optString("schema")!=NexusArtworkPhysicalReference.VIEW||
                view.optString("physicalSourceSha256")!=authority.getString("physicalSourceSha256")||
                view.optString("physicalReceiptSha256")!=final.getString("physicalReceiptSha256")||
                view.optString("projectionSha256")!=final.getString("physicalProjectionSha256"))return
            val wire=view.optString("physicalReceiptWire")
            if(p.digest(wire)!=view.getString("physicalReceiptSha256"))return
            val proof=JSONObject(wire)
            if(proof.optString("schema")==NexusArtworkPhysicalReference.RECEIPT&&
                p.same(proof.optJSONObject("source")?:return,authority)&&proof.optString("producerRevision")==record.getString("revision")&&
                proof.optString("artworkHead")==record.getString("artworkHead")&&proof.optBoolean("samplingComplete")&&
                proof.optString("geometry")=="actual-authored-triangles"&&proof.optString("projectionSha256")==view.getString("projectionSha256")&&
                proof.optString("empiricalAcceptance")=="pending"&&proof.optString("artisticAcceptance")=="unreviewed")referenceVerified=true
        }
        fun candidate(row:JSONObject,raster:String){
            row.optJSONObject("authoredPhysicalField")?.let(::reference)
            row.optJSONObject("physicalObservedAppearance")?.let{candidates+=raster to it}
        }
        for(i in 0 until phases.length()){
            val phase=phases.getJSONObject(i)
            val rows=phase.getJSONArray("candidates")
            for(j in 0 until rows.length()){
                val row=rows.getJSONObject(j);candidate(row,row.getString("rasterSha256"))
            }
            phase.optJSONObject("winnerPhysicalObservedAppearance")?.let{candidates+=phase.getString("winnerRasterSha256") to it}
        }
        for(key in listOf("artworkEnhancement","artworkTextureCodec","artworkPackedTextureDetail")){
            val row=record.optJSONObject(key)?:continue
            val raster=row.optJSONObject("fullRaster")?.optString("rgbaSha256")
            if(raster!=null)candidate(row,raster)
            row.optJSONObject("anchored")?.let{a->a.optJSONObject("fullRaster")?.optString("rgbaSha256")?.let{candidate(a,it)}}
        }
        if(!referenceVerified)return null
        val seen=hashSetOf<String>();var gains=0;var regressions=0;var ties=0;var unresolved=0
        val evidence=org.json.JSONArray()
        for((raster,observation)in candidates){
            if(raster==raw||!valid(observation,authority,record,raster)||
                observation.getString("physicalReceiptSha256")!=final.getString("physicalReceiptSha256")||
                observation.getString("physicalProjectionSha256")!=final.getString("physicalProjectionSha256"))continue
            val compare=NexusArtworkPhysicalReference.compareFeedback(final,observation)
            if(compare==null){unresolved++;continue}
            if(!seen.add(raster))continue
            val state=when(compare){-1->{gains++;"final-improves"};1->{regressions++;"final-regresses"};0->{ties++;"equal"};else->{unresolved++;"unresolved"}}
            evidence.put(JSONObject().put("alternativeRasterSha256",raster).put("observationSha256",p.digest(observation)).put("state",state))
        }
        if(gains==0&&regressions==0&&ties==0)return null
        return JSONObject().put("schema",SCHEMA).put("scope","relative-native-artwork-authored-scene-adherence")
            .put("finalRasterSha256",raw).put("sceneVersion",authority.getString("version"))
            .put("physicalSourceSha256",authority.getString("physicalSourceSha256")).put("physicalReceiptSha256",final.getString("physicalReceiptSha256"))
            .put("finalEvidenceSha256",p.digest(final)).put("comparisons",evidence)
            .put("comparableGains",gains).put("comparableRegressions",regressions).put("comparableTies",ties).put("unresolved",unresolved)
            .put("verifiedPositiveUse",gains>0&&regressions==0).put("diagnosticFailure",regressions>0)
            .put("independentAuthoredSourceVerified",true).put("empiricalMaterialIdentityEstablished",false)
            .put("productionQualityAccepted",false).put("causalUtilityEstablished",false)
    }
}

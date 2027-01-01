package com.asterion.nexus

import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject

/** Operational evidence from the actual retained Knowledge, not a rating
 * or a self-asserted truth label. These are deliberately scoped checks;
 * absent observations are not failures and no production output is issued. */
internal object NexusCreatorDomainTrials {
    private val p=NexusCorpusProtocol
    private fun entries(value:Any?):List<Pair<String,JSONObject>> = when(value){
        is JSONObject->value.keys().asSequence().sorted().mapNotNull{key->value.optJSONObject(key)?.let{key to it}}.toList()
        is JSONArray-> (0 until value.length()).mapNotNull{index->value.optJSONObject(index)?.let{row->
            row.optString("id").takeIf{it.isNotBlank()}?.let{it to row}}}
        else->emptyList()
    }
    /** Exact source values actually used by each independent trial. A
     * lowered file may contain operative support absent from the model's
     * proposal, so bind these source roots before attributing the operation. */
    fun sourceProjection(profile:String,data:JSONObject):JSONObject{
        val out=JSONObject()
        when(profile){
            "K01"->data.optJSONObject("character")?.optJSONObject("voice")?.optJSONObject("availability")?.let{
                out.put("character.voice.status",p.digest(it))
            }
            "K02"->data.optJSONObject("methodology")?.optJSONObject("writtenPolicy")?.let{
                out.put("methodology.evaluate-written",p.digest(it))
            }
            "K03"->data.optJSONObject("theme")?.let{theme->
                val version=theme.optString("defaultVersion")
                if(version.isNotBlank()&&entries(theme.opt("versions")).any{it.first==version})
                    out.put("theme.resolve",p.digest(JSONObject().put("defaultVersion",version).put("versions",theme.get("versions"))))
            }
            "K04"->data.optJSONObject("style")?.let{style->
                val studies=entries(style.opt("studies")).filter{(_,study)->
                    study.optJSONObject("native")!=null&&study.opt("protectedFeatures") is JSONArray}
                if(studies.isNotEmpty())out.put("style.apply",p.digest(JSONObject().put("studies",
                    JSONArray(studies.map{(id,study)->JSONObject().put("id",id).put("study",study)}))))
            }
            "K05"->data.optJSONObject("artist")?.let{artist->
                val sources=entries(artist.opt("eras")).filter{NexusCreatorArtistExtent.applicable(it.second)}
                if(sources.isNotEmpty())out.put("artist.source-extent",p.digest(JSONObject().put("eras",
                    JSONObject().apply{sources.forEach{(id,era)->put(id,era)}})))
            }
            "K06"->data.optJSONObject("motion")?.let{motion->
                val drivers=entries(motion.opt("drivers"))
                if(drivers.any{(_,driver)->NexusCreatorMotionQualification.probes(driver).isNotEmpty()})
                    out.put("motion.evaluate",p.digest(JSONObject().put("drivers",motion.get("drivers"))))
            }
        }
        return out
    }
    fun matchesTestedSource(profile:String,proposal:JSONObject,test:JSONObject):Boolean{
        val known=test.optJSONObject("testedOperationSource")?:return false
        val data=proposal.optJSONObject("data")?:return false
        val projected=sourceProjection(profile,data)
        if(known.length()==0)return false
        val expected=mutableSetOf<String>()
        val domain=test.optJSONObject("domainOperationTests")?.optJSONArray("tests")
        if(domain!=null)for(i in 0 until domain.length()){
            val row=domain.getJSONObject(i)
            if(row.optBoolean("passed"))expected+=row.getString("operation")
        }
        val written=test.optJSONObject("writtenTrials")
        if((written?.optInt("total")?:0)>0&&written?.optInt("matched")==written?.optInt("total"))
            expected+="methodology.evaluate-written"
        return expected.isNotEmpty()&&expected.all{key->known.has(key)&&projected.has(key)&&known.getString(key)==projected.getString(key)}
    }

    fun evaluate(profile:String,data:JSONObject,exports:JSONObject,checkpoint:()->Unit,
                 invoke:(String,JSONObject)->JSONObject):JSONObject{
        val rows=JSONArray()
        fun test(operation:String,kind:String,measure:()->Boolean){
            if(!exports.has(operation))return
            checkpoint()
            val passed=try{measure()}catch(stop:OperationCanceledException){throw stop}
                catch(_:Exception){checkpoint();false}
            rows.put(JSONObject().put("operation",operation).put("scope",kind).put("passed",passed))
        }
        when(profile){
            "K01"->data.optJSONObject("character")?.optJSONObject("voice")?.optJSONObject("availability")?.let{expected->
                test("character.voice.status","exact retained vocal-availability readback"){
                    p.same(invoke("character.voice.status",JSONObject()).getJSONObject("availability"),expected)
                }
            }
            "K03"->data.optJSONObject("theme")?.let{theme->
                val version=theme.optString("defaultVersion")
                val versions=entries(theme.opt("versions"))
                if(version.isNotBlank()&&versions.any{it.first==version}){
                    // The default version cannot certify its siblings. Reuse
                    // the actual native resolver once per authored version.
                    for((id,_) in versions)test("theme.resolve","actual retained Theme version resolution: $id"){
                        val out=invoke("theme.resolve",JSONObject().put("version",id))
                        out.getString("version")==id&&out.optJSONObject("content")!=null&&out.optJSONObject("systems")!=null
                    }
                }
            }
            "K04"->data.optJSONObject("style")?.let{style->
                // Only an actual retained prepared numeric native study may
                // be evaluated here. No fabricated illustration or reference.
                val studies=entries(style.opt("studies")).filter{(_,study)->
                    study.optJSONObject("native")!=null&&study.opt("protectedFeatures") is JSONArray}
                for((id,study) in studies){
                    val protected=study.getJSONArray("protectedFeatures")
                    test("style.apply","actual retained style study and protected-feature roundtrip: $id"){
                        val args=JSONObject().put("native",study.getJSONObject("native")).put("protectedFeatures",protected)
                            .put("seed",study.opt("seed")?:JSONObject.NULL)
                        val out=invoke("style.apply",args)
                        !out.getBoolean("receiverModified")&&out.optJSONObject("native")!=null&&
                            p.canonical(out.getJSONArray("protectedFeatures"))==p.canonical(protected)
                    }
                }
            }
            "K05"->data.optJSONObject("artist")?.let{artist->
                entries(artist.opt("eras")).filter{NexusCreatorArtistExtent.applicable(it.second)}.forEach{(era,source)->
                    test("artist.source-extent","independent exact rational extent and actual source provenance: $era"){
                        val out=invoke("artist.source-extent",JSONObject().put("era",era))
                        NexusCreatorArtistExtent.compare(source,out)
                    }
                }
            }
            "K06"->data.optJSONObject("motion")?.let{motion->
                // Group shared clocks before invocation. Keep only the
                // current full evaluator reply, not N copies of N drivers.
                val clocks=linkedMapOf<Double,MutableList<Pair<String,JSONObject>>>()
                for((id,driver) in entries(motion.opt("drivers")))for(time in NexusCreatorMotionQualification.probes(driver))
                    clocks.getOrPut(time){mutableListOf()}.add(id to driver)
                if(clocks.isNotEmpty())test("motion.evaluate","independent interior values and physical derivatives across actual authored cycles"){
                    clocks.all{(time,drivers)->
                        checkpoint()
                        val out=invoke("motion.evaluate",JSONObject().put("time",time))
                        drivers.all{(id,driver)->NexusCreatorMotionQualification.compare(driver,id,time,out)}
                    }
                }
            }
        }
        val passed=(0 until rows.length()).count{rows.getJSONObject(it).getBoolean("passed")}
        return JSONObject().put("schema","nexus.creator-domain-operation-observation/1")
            .put("profile",profile).put("tests",rows).put("passed",passed).put("total",rows.length())
            .put("scope",if(rows.length()==0)"no retained applicable operation case" else "actual retained operational sanity check")
            .put("semanticAssertionTruthVerified",false).put("productionQualityAccepted",false)
    }
}

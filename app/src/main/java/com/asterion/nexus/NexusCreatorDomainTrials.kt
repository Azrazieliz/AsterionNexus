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
    private fun ratio(value:Any?):Double?=when(value){
        is Number->value.toDouble().takeIf{it.isFinite()}
        is JSONObject->(value.opt("numerator") as? Number)?.toDouble()?.let{a->
            (value.opt("denominator") as? Number)?.toDouble()?.takeIf{it>0&&it.isFinite()}?.let{(a/it).takeIf(Double::isFinite)}}
        is JSONArray->if(value.length()==2)(value.opt(0) as? Number)?.toDouble()?.let{a->
            (value.opt(1) as? Number)?.toDouble()?.takeIf{it>0&&it.isFinite()}?.let{(a/it).takeIf(Double::isFinite)}}else null
        else->null
    }
    private fun equalVector(a:JSONArray?,b:JSONArray?):Boolean{
        if(a==null||b==null||a.length()==0||a.length()!=b.length())return false
        return (0 until a.length()).all{i->
            val x=(a.opt(i) as? Number)?.toDouble()?:return@all false
            val y=(b.opt(i) as? Number)?.toDouble()?:return@all false
            x.isFinite()&&y.isFinite()&&kotlin.math.abs(x-y)<=1e-9*maxOf(1.0,kotlin.math.abs(x),kotlin.math.abs(y))
        }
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
                if(version.isNotBlank()&&entries(theme.opt("versions")).any{it.first==version})
                    test("theme.resolve","actual retained Theme version resolution"){
                        val out=invoke("theme.resolve",JSONObject().put("version",version))
                        out.getString("version")==version&&out.optJSONObject("content")!=null&&out.optJSONObject("systems")!=null
                    }
            }
            "K04"->data.optJSONObject("style")?.let{style->
                // Only an actual retained prepared numeric native study may
                // be evaluated here. No fabricated illustration or reference.
                val entry=entries(style.opt("studies")).firstOrNull{(_,study)->
                    study.optJSONObject("native")!=null&&study.opt("protectedFeatures") is JSONArray}
                if(entry!=null){
                    val study=entry.second
                    val protected=study.getJSONArray("protectedFeatures")
                    test("style.apply","actual retained style study and protected-feature roundtrip"){
                        val args=JSONObject().put("native",study.getJSONObject("native")).put("protectedFeatures",protected)
                            .put("seed",study.opt("seed")?:JSONObject.NULL)
                        val out=invoke("style.apply",args)
                        !out.getBoolean("receiverModified")&&out.optJSONObject("native")!=null&&
                            p.canonical(out.getJSONArray("protectedFeatures"))==p.canonical(protected)
                    }
                }
            }
            "K05"->data.optJSONObject("artist")?.let{artist->
                entries(artist.opt("eras")).firstOrNull()?.let{(era,_)->
                    test("artist.source-extent","actual retained era source-support computation"){
                        val out=invoke("artist.source-extent",JSONObject().put("era",era))
                        val tail=ratio(out.opt("renderTailSeconds"))
                        tail!=null&&tail>=0&&out.optString("scope")=="owned-era-source-support-upper-bound"&&
                            out.optJSONArray("evidence")!=null
                    }
                }
            }
            "K06"->data.optJSONObject("motion")?.let{motion->
                val chosen=entries(motion.opt("drivers")).firstOrNull{(_,driver)->
                    driver.optString("basis") in setOf("harmonic","periodic-cubic")&&
                        (ratio(driver.opt("period"))?:0.0)>0}
                if(chosen!=null){
                    val (id,driver)=chosen;val period=checkNotNull(ratio(driver.opt("period")))
                    test("motion.evaluate","numeric closure of the actual retained periodic field"){
                        fun field(time:Double):JSONObject?{
                            val out=invoke("motion.evaluate",JSONObject().put("time",time))
                            if(out.getBoolean("receiverModified"))return null
                            val fields=out.getJSONArray("drivers")
                            return (0 until fields.length()).map(fields::getJSONObject).singleOrNull{it.optString("id")==id}
                        }
                        val a=field(0.0);val b=field(period)
                        a!=null&&b!=null&&equalVector(a.optJSONArray("value"),b.optJSONArray("value"))&&
                            equalVector(a.optJSONArray("derivative"),b.optJSONArray("derivative"))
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

package com.asterion.nexus

import kotlin.math.exp
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/** Read actual NCHW logits in one retained observation, not a synthetic
 * region or a decision threshold. The preview grid alone is resampled. */
internal object NexusIdentificationStudy {
    data class Plane(val width:Int,val height:Int,val sourceWidth:Int,val sourceHeight:Int,
                     val index:Int,val count:Int,val colors:IntArray){
        val description get()="Response ${index+1} of $count · $sourceWidth × $sourceHeight · not an identity"
    }

    fun plane(body:JSONObject,index:Int,cancel:()->Unit={}):Plane? {
        val grid=body.optJSONObject("maskLogits")?:body.optJSONObject("observations")
            ?.optJSONObject("mask_logits")?:return null
        val shape=grid.getJSONArray("shape")
        val values=grid.getJSONArray("values")
        fun dim(i:Int):Int {
            val n=shape.get(i) as Number
            require(n.toInt()>0&&n.toInt().toDouble()==n.toDouble())
            return n.toInt()
        }
        require(shape.length()==4&&dim(0)==1)
        val n=dim(1);val h=dim(2);val w=dim(3)
        val area=h.toLong()*w
        require(index in 0 until n&&area<=values.length()&&area*n==values.length().toLong())
        val scale=maxOf(w,h,256)/256.0
        val width=maxOf(1,(w/scale).toInt());val height=maxOf(1,(h/scale).toInt())
        val colors=IntArray(width*height)
        val base=area.toInt()*index
        for(y in 0 until height){
            cancel()
            val sy=((2L*y+1)*h/(2L*height)).toInt()
            for(x in 0 until width){
                val sx=((2L*x+1)*w/(2L*width)).toInt()
                val score=(values.get(base+sy*w+sx) as Number).toDouble()
                require(score.isFinite())
                val tone=(255.0/(1.0+exp(-score))).roundToInt()
                colors[y*width+x]=0xff000000.toInt() or (tone*0x010101)
            }
        }
        return Plane(width,height,w,h,index,n,colors)
    }

    private fun observationExtent(values:JSONArray?):List<Int>? {
        if(values?.length()!=4)return null
        return (0 until 4).map { i ->
            val n=values.opt(i) as? Number ?: return null
            val v=n.toInt()
            if(v<1||v.toDouble()!=n.toDouble())return null
            v
        }.takeIf{it.first()==1}
    }

    /** Explain only evidence this specific retained native schema produces.
     * Raw response grids and spatial links are not identities, tags or ratings. */
    private fun recognitionInitial(body:JSONObject):List<String>? {
        val identity=body.optJSONObject("identification")?:return null
        if(body.opt("canonical_write")!=false||body.opt("empiricalAcceptance")!="pending"||
            identity.opt("status")!="deferred-review"||identity.opt("identity")!=JSONObject.NULL||
            identity.opt("probability")!=JSONObject.NULL)return null
        return buildList{
            add("Identity undecided · independent calibration and canonical comparison still required")
            val source=body.optJSONObject("source")
            val hash=source?.opt("sha256") as? String
            val pixels=body.optJSONObject("pixels")
            val exact=hash!=null&&NexusCorpusProtocol.sha.matches(hash)&&pixels!=null&&pixels.opt("sourceSha256")==hash
            if(exact&&pixels?.opt("originalResourcePreserved")==true) {
                val shape=observationExtent(pixels.optJSONArray("shape"))
                if(shape!=null&&shape[1]==4)add("Exact original · "+shape[3]+" × "+shape[2])
            }
            val mask=body.optJSONObject("observations")?.optJSONObject("mask_logits")
            val shape=observationExtent(mask?.optJSONArray("shape"))
            val values=mask?.optJSONArray("values")
            if(shape!=null&&values!=null&&exact){
                val area=shape[2].toLong()*shape[3]
                if(values.length().toLong()%area==0L&&values.length().toLong()/area==shape[1].toLong()){
                    val state=if(body.optJSONObject("calibrations")?.opt("mask_calibration")==JSONObject.NULL)
                        "uncalibrated" else "not a verified identity"
                    add("${shape[1]} mask responses · ${shape[3]} × ${shape[2]} grid · $state")
                }
            }
            if(exact&&body.optJSONObject("measurements")?.optJSONObject("relational")!=null)
                add("Relational evidence retained · not a canonical scene label")
            add("No canonical tags or rating were issued")
        }
    }

    fun summary(body:JSONObject):List<String> = buildList{
        if(body.opt("schema")=="asterion.initial-recognition-observation/1"){
            val observed=recognitionInitial(body)
            if(observed==null){
                add("This E08 evidence record could not be shown safely.")
                return@buildList
            }
            addAll(observed)
        }
        when(body.opt("interpretationState")){
            "grounded-interpretation"->add("One grounded reading · not independently confirmed")
            "ambiguous-interpretation"->add("Multiple possible readings · unresolved")
            "unresolved-interpretation"->add("No unique reading")
            else->if(body.opt("type")=="foreground-localization")add("Foreground only · no classification")
        }
        val sets=listOf("interpretations" to "readings","regionSubjects" to "region subjects",
            "subjects" to "resolved groups","identifications" to "identification records","scene_relations" to "scene links")
        val counts=sets.mapNotNull{(key,label)->body.optJSONArray(key)?.let{"${it.length()} $label"}}
        if(counts.isNotEmpty())add(counts.joinToString(" · "))
        val taxonomy=body.optJSONObject("taxonomy")?.opt("revision") as? String
        if(taxonomy!=null&&NexusCorpusProtocol.sha.matches(taxonomy))add("Taxonomy revision "+taxonomy.take(12))
        else if(body.optJSONObject("ownedDefault")!=null)add("Embedded taxonomy · no linked K07")
        body.optJSONObject("appearanceComparison")?.optJSONArray("comparisons")?.let{
            add("${it.length()} Character comparisons")
        }
        if(isEmpty())add("No interpretation summary in this record.")
    }

    data class Details(val lines:List<String>,val next:Boolean)
    private const val WINDOW=14
    private fun visible(value:String)=if(value.length<=280)value else value.take(280)+"…"
    private fun labels(array:JSONArray):String=buildString{
        for(i in 0 until array.length()){
            if(length>280){append("…");break}
            if(i>0)append(", ")
            append(visible(array.getString(i)))
        }
    }

    /** Bound view residency, not access to later rows. Parse off the UI
     * thread so malformed or partial comparisons cannot crash composition. */
    fun details(body:JSONObject,page:Int,cancel:()->Unit={}):Details{
        require(page in 0..Int.MAX_VALUE/WINDOW)
        val evidence=body.optJSONObject("appearanceComparison")?:return Details(emptyList(),false)
        require(evidence.get("canonicalWrite")==false&&evidence.get("requiresIndependentIdentification")==true)
        val rows=evidence.getJSONArray("comparisons")
        val result=sequence{
            for(r in 0 until rows.length()){
                cancel()
                val row=rows.getJSONObject(r)
                yield(visible(row.getString("candidate"))+" · uncalibrated comparison")
                val regions=row.getJSONArray("regions")
                yield("${regions.length()} corresponding regions · ${row.getJSONArray("missing").length()} unresolved")
                row.optJSONObject("geometry")?.takeIf{it.optString("schema")=="asterion.region-prediction/1"}?.let{g->
                    yield("Landmark predictions · ${g.getInt("direct")} direct · ${g.getInt("reflected")} reflected · ${g.getInt("disagreements")} disagree")
                    val trials=g.getJSONArray("trials")
                    for(i in 0 until trials.length()){
                        cancel()
                        val trial=trials.getJSONObject(i)
                        val state=trial.getString("state")
                        if(state!="direct")yield("Region ${trial.getInt("region")+1} · "+visible(state))
                    }
                    yield("Missing or nonreciprocal regions · ${g.getJSONArray("nonReciprocalOrMissing").length()}. Visibility remains uncertain.")
                }
                yield("${row.getInt("preservedContacts")} preserved contacts · ${row.getInt("disruptedContacts")} disrupted")
                for(i in 0 until regions.length()){
                    cancel()
                    val match=regions.getJSONObject(i)
                    val delta=match.getDouble("colorDistance")
                    val spread=match.getDouble("observedSpread")
                    require(delta.isFinite()&&spread.isFinite())
                    yield("Region ${match.getInt("region")+1} · "+String.format("RGB distance %.3f · source variation %.3f",delta,spread))
                }
                row.optString("coverage").takeIf{it.isNotBlank()}?.let{
                    yield(visible(it).replace('-',' ')+" · ${row.optInt("outsideMedianSpread")} beyond the median source distance")
                }
                val auth=row.optJSONObject("taxonomy")?:continue
                yield("K07 · "+auth.getString("revision").take(12)+" · "+visible(auth.getString("association")))
                auth.optJSONArray("conflicts")?.takeIf{it.length()>0}?.let{yield("Disputed families · "+labels(it))}
                auth.optJSONObject("canonicalAttributes")?.let{yield("Evidence-backed canonical families · ${it.length()}. These describe the candidate only.")}
                val families=auth.optJSONObject("supportedFamilies")?:continue
                yield("Unknown · ${auth.getJSONArray("unknown").length()}   Inapplicable · ${auth.getJSONArray("inapplicable").length()}")
                val distinctions=row.optJSONArray("nextObservations")?:continue
                for(i in 0 until distinctions.length()){
                    cancel()
                    val alt=distinctions.getJSONObject(i)
                    val checks=alt.getJSONArray("check")
                    yield("Compared with "+visible(alt.getString("other"))+" · ${checks.length()} distinct families, "+
                        "${alt.getJSONArray("overlap").length()} overlapping, ${alt.getJSONArray("incomparable").length()} unresolved")
                    for(j in 0 until checks.length()){
                        cancel()
                        val family=checks.getString(j);val v=families.getJSONObject(family)
                        val interval=v.optJSONObject("range")?.let{range->
                            " ${range.getDouble("lower")}–${range.getDouble("upper")} ${visible(range.getString("unit"))} · ${visible(range.getString("frame"))}"
                        }.orEmpty()
                        yield("Check "+visible(family)+" · "+labels(v.getJSONArray("values"))+interval+" · ${v.getInt("evidenceCount")} evidence entries")
                    }
                }
            }
        }.drop(page*WINDOW).take(WINDOW+1).toList()
        return Details(result.take(WINDOW),result.size>WINDOW)
    }
}

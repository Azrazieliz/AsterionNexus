package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusPersonalUnderstanding as Understanding

/** The download engine consumes the authoritative personal understanding.
 * Catalogue facts are query descriptors, not ratings. No external likes,
 * ownership, automatic acquisition or model predictions train this layer. */
internal object NexusDownloadV11Preference {
    const val SCHEMA="asterion.nexus.acquisition-preference/1"
    data class Topics(val prefer:List<String>,val avoid:List<String>)
    private fun json(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
    private fun hash(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).joinToString(""){"%02x".format(it)}
    private fun clean(raw:String)=Normalizer.normalize(raw,Normalizer.Form.NFKC).trim().takeIf{
        it.isNotBlank()&&!it.contains("://")&&!it.contains("magnet:",true)&&it.none(Char::isISOControl)
    }
    fun cohort(module:String,identity:String,memberId:String?=null)= "download-group:"+hash(module.lowercase(Locale.ROOT)+"\u0000"+identity+
        (memberId?.let{"\u0000"+it}?:""))
    private val keys=mapOf("tags" to "tag","tag" to "tag","genres" to "genre","genre" to "genre",
        "creator" to "creator","creators" to "creator","artist" to "artist","artists" to "artist",
        "author" to "author","authors" to "author","series" to "series","character" to "character",
        "characters" to "character","theme" to "theme","studio" to "studio","performer" to "performer",
        "creditedNames" to "performer","franchise" to "franchise","style" to "style","materials" to "material",
        "material" to "material","attribute" to "attribute","attributes" to "attribute","situation" to "situation",
        "relationship" to "relationship","composition" to "composition","title" to "title",
        "arrangement" to "arrangement","narrativePerspective" to "narrativePerspective",
        "bookKind" to "bookKind","bookFormat" to "bookFormat","form" to "form","language" to "language")
    /** Exact scope of publisher metadata parsed below. A corrected retained
     * source can remove a formerly supplied field without discarding other
     * independent evidence or treating the omission as a dislike. */
    internal fun descriptorFacetKeys():Set<Pair<String,String>> =
        keys.values.map{canonical->(if(canonical in setOf("character","series"))"subject"else "observed") to canonical.lowercase(Locale.ROOT)}.toSet()
    fun facets(raw:String):List<Understanding.Facet>{
        val metadata=json(raw)
        return keys.flatMap{(key,canonical)->when(val item=metadata.opt(key)){
            is String->listOf(item)
            is JSONArray->List(item.length()){i->item.opt(i) as? String}.filterNotNull()
            else->emptyList()
        }.mapNotNull(::clean).map{Understanding.Facet(if(canonical in setOf("character","series"))"subject"else "observed",canonical,it)}}.distinct()
    }
    fun descriptor(w:Work,m:Member?=null,verifiedSha:String?=null):Understanding.Work{
        val module=m?.destinationModule?:w.module
        val raw=json(m?.metadata?:w.metadata)
        if(m==null&&!raw.has("title"))raw.put("title",w.title)
        val members=if(m!=null)listOf(m)else w.members
        val digest=(verifiedSha?:members.singleOrNull()?.sha256)?.lowercase(Locale.ROOT)?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}
        return Understanding.Work(module,digest?.let{"sha:"+it}
            ?:"download:"+hash(w.sourceId+"\u0000"+w.identity+"\u0000"+w.edition+"\u0000"+m?.id.orEmpty()),
            cohort(module,w.identity,m?.id),facets(raw.toString()))
    }
    private fun bytes(members:List<Member>):Long?{
        if(members.isEmpty()||members.any{it.bytes==null||it.bytes<=0})return null
        return runCatching{members.fold(0L){sum,m->Math.addExact(sum,m.bytes!!)}}.getOrNull()
    }
    private val predictionFields=listOf("preferenceMatched","preferenceAvoided","personalRating","suggestedRating",
        "suggestedRatingConfidence","suggestedRatingRawConfidence","suggestedRatingRevision","suggestedRatingSupport","suggestedRatingReason",
        "suggestedRatingFamily","suggestedRatingEvidenceReferences","preferenceFamiliarSubject","preferenceFamiliarCreator","preferenceFamiliarSeries",
        "preferenceCalibrationToken","preferenceCalibrationCohorts","preferenceCalibrationRecentCohorts","preferenceCalibrationFactor")
    fun unknown(w:Work):Work{
        fun clear(raw:String)=json(raw).apply{
            (predictionFields+listOf("preferenceFingerprint","preferenceIdentity","preferenceCohort","preferenceDependencies"))
                .forEach(::remove)
            put("preferenceProjection",SCHEMA);put("preferenceEligible",false);put("preferenceDecision","UNKNOWN")
        }.toString()
        return w.copy(metadata=clear(w.metadata),members=if(w.module=="Torrents"||w.kind=="torrent")
            w.members.map{it.copy(metadata=clear(it.metadata))}else w.members)
    }
    private fun storedEstimate(data:JSONObject):Understanding.Estimate?{
        if(!data.has("suggestedRating"))return null
        fun known(key:String)=data.opt(key) as? Boolean
        val refs=data.optJSONArray("suggestedRatingEvidenceReferences")
        return Understanding.Estimate(data.getInt("suggestedRating"),
            data.optDouble("suggestedRatingRawConfidence",data.getDouble("suggestedRatingConfidence")),
            data.getLong("suggestedRatingRevision"),data.getInt("suggestedRatingSupport"),data.optString("suggestedRatingReason"),
            refs?.let{a->List(a.length()){a.getString(it)}}.orEmpty(),
            familiarSubject=known("preferenceFamiliarSubject"),familiarCreator=known("preferenceFamiliarCreator"),
            familiarSeries=known("preferenceFamiliarSeries"),family=data.optString("suggestedRatingFamily").takeUnless{it.isBlank()||it=="null"})
    }
    fun projection(c:Context,w:Work,typical:(String)->Long?,followRelevance:(Member?)->Boolean={false},
                   verifiedDigest:(Member?)->String?={null}):Work{
        val revisions=mutableMapOf<String,Long>()
        fun calibrationRevision(domain:String)=revisions.getOrPut(domain){NexusPreferencePredictionJournal.revision(c,domain)}
        if(w.module=="Torrents"||w.kind=="torrent"){
            return w.copy(members=w.members.map{m->
                if(m.destinationModule==null)m else m.copy(metadata=project(c,w,m,typical(m.destinationModule),verifiedDigest(m),followRelevance(m),::calibrationRevision))
            })
        }
        if(w.module=="Unassigned")return w
        return w.copy(metadata=project(c,w,null,typical(w.module),verifiedDigest(null),followRelevance(null),::calibrationRevision))
    }
    private fun project(c:Context,w:Work,m:Member?,typical:Long?,verifiedSha:String?,follow:Boolean,
                        calibrationRevision:(String)->Long):String{
        val d=descriptor(w,m,verifiedSha);val metadata=json(m?.metadata?:w.metadata)
        val size=bytes(if(m!=null)listOf(m)else w.members)
        val revision=Understanding.dependencyRevision(c,d)
        val fingerprint=hash(d.toString()+"\u0000"+revision+"\u0000"+size+"\u0000"+typical+"\u0000"+follow+"\u0000"+w.completeInventory)
        val sameInput=metadata.optString("preferenceProjection")==SCHEMA&&metadata.optString("preferenceFingerprint")==fingerprint&&
            metadata.optJSONArray("preferenceDependencies")!=null
        val reusable=sameInput&&(!metadata.has("suggestedRating")||
            metadata.has("suggestedRatingRawConfidence")&&metadata.has("suggestedRatingFamily")&&metadata.has("suggestedRatingEvidenceReferences"))
        val dependencies=if(reusable)metadata.getJSONArray("preferenceDependencies").let{a->List(a.length()){a.getString(it)}}
            else Understanding.dependencyTerms(c,d).sorted()
        val actual=if(reusable)metadata.optInt("personalRating",-1).takeIf{it in 0..100}else Understanding.ownerRating(c,d)
        val estimate=if(actual!=null)null else if(reusable)storedEstimate(metadata)else Understanding.predict(c,d)
        val adjustment=estimate?.takeIf{it.family!=null&&it.familiarSubject!=null}?.let{
            runCatching{NexusPreferencePredictionJournal.attenuation(c,d.domain,it,calibrationRevision(d.domain))}.getOrNull()
        }
        // Calibration changes only the uncertainty of the prior estimate.
        // An unchanged model input reuses the actual original forecast and
        // does not repeat inference merely because other feedback arrived.
        val calibrationToken=adjustment?.let{"${it.factor}:${it.cohorts}:${it.recentCohorts}"}?:"unattenuated"
        if(reusable&&metadata.optString("preferenceCalibrationToken")==calibrationToken)return metadata.toString()
        val effectiveConfidence=estimate?.confidence?.times(adjustment?.factor?:1.0)
        val value=actual?.let{NexusDownloadPreferenceChoice.Value(it,1.0,true)}
            ?:estimate?.let{NexusDownloadPreferenceChoice.Value(it.rating,checkNotNull(effectiveConfidence))}
        val choice=NexusDownloadPreferenceChoice.evaluate(NexusDownloadPreferenceChoice.Opportunity(value,size,typical,follow))
        predictionFields.forEach(metadata::remove)
        metadata.put("preferenceCalibrationToken",calibrationToken)
        if(actual!=null)metadata.put("personalRating",actual)
        if(estimate!=null)metadata.put("suggestedRating",estimate.rating).put("suggestedRatingConfidence",effectiveConfidence!!)
            .put("suggestedRatingRawConfidence",estimate.confidence)
            .put("suggestedRatingRevision",estimate.revision).put("suggestedRatingSupport",estimate.support)
            .put("suggestedRatingReason",estimate.reason).put("suggestedRatingFamily",estimate.family?:JSONObject.NULL)
            .put("suggestedRatingEvidenceReferences",JSONArray(estimate.evidenceReferences))
            .put("preferenceFamiliarSubject",estimate.familiarSubject?:JSONObject.NULL)
            .put("preferenceFamiliarCreator",estimate.familiarCreator?:JSONObject.NULL)
            .put("preferenceFamiliarSeries",estimate.familiarSeries?:JSONObject.NULL)
        if(adjustment!=null)metadata.put("preferenceCalibrationCohorts",adjustment.cohorts)
            .put("preferenceCalibrationRecentCohorts",adjustment.recentCohorts).put("preferenceCalibrationFactor",adjustment.factor)
        return metadata.put("preferenceProjection",SCHEMA).put("preferenceFingerprint",fingerprint)
            .put("preferenceIdentity",d.identity).put("preferenceCohort",d.cohort)
            .put("preferenceDependencies",JSONArray(dependencies))
            .put("preferenceEligible",w.completeInventory&&choice==NexusDownloadPreferenceChoice.Result.ACQUIRE)
            .put("preferenceDecision",choice.name).toString()
    }
    private fun readTopics(p:android.content.SharedPreferences,module:String):Topics{
        fun list(k:String)=runCatching{val a=JSONArray(p.getString("$module:$k","[]"));List(a.length()){a.getString(it)}}.getOrDefault(emptyList())
        return Topics(list("prefer"),list("avoid"))
    }
    /** Topics are learned discovery directions only; no topic list can
     * authorize a transfer. Refresh one bounded conclusion page at a time
     * rather than rescanning the entire rated Library. */
    fun current(c:Context,module:String):Topics{
        val p=c.getSharedPreferences("nexus-v11-shared-preference-topics",Context.MODE_PRIVATE)
        val revision=Understanding.revision(c)
        val changed=p.getLong("$module:revision",-1L)!=revision
        val from=if(changed)0 else p.getInt("$module:offset",0)
        if(from<0&&!changed)return readTopics(p,module)
        val batch=Understanding.snapshot(c,module,offset=from,limit=12)
        val arr=batch.optJSONArray("conclusions")?:JSONArray()
        val old=if(changed)Topics(emptyList(),emptyList())else readTopics(p,module)
        val yes=old.prefer.toMutableList();val no=old.avoid.toMutableList()
        for(i in 0 until arr.length()){
            val v=arr.optJSONObject(i)?:continue
            val word=clean(v.optString("value"))?:continue
            // A conditional contrast/comparison is not an unscoped topic.
            // These still affect the actual per-work contextual estimate.
            if(v.optString("key")=="title"||v.optString("role")=="owner-quality-dimension"||
                v.optString("kind") in setOf("matched-context-contrast","owner-comparison")||
                (v.optJSONObject("context")?.length()?:0)>0||
                (v.optJSONArray("relationships")?.length()?:0)>0)continue
            val strength=v.optDouble("strength",0.0);val confidence=v.optDouble("confidence",0.0)
            if(confidence>0.0&&strength>0)yes.add(word)
            if(confidence>0.0&&strength<0)no.add(word)
        }
        val topics=Topics(yes.distinctBy{it.lowercase()},no.distinctBy{it.lowercase()})
        p.edit().putLong("$module:revision",revision).putInt("$module:offset",batch.optInt("nextOffset",-1))
            .putString("$module:prefer",JSONArray(topics.prefer).toString()).putString("$module:avoid",JSONArray(topics.avoid).toString()).apply()
        return topics
    }
    /** Prefer a genuinely unfamiliar subject or creator, measured against
     * independent owner-rated works, rather than merely an absent keyword.
     * This is a catalogue discovery direction, not acquisition permission. */
    fun explorationFacets(c:Context,w:Work,known:Set<String>):List<String>{
        val d=descriptor(w);val facts=d.facets.filter{it.key!="title"&&it.value.lowercase(Locale.ROOT) !in known}
        val familiarity=runCatching{Understanding.familiarity(c,d)}.getOrNull()
        val novel=facts.filter{f->when(f.key){
            "character","subject","identity"->familiarity?.subject==false
            "creator","artist","author","performer","studio"->familiarity?.creator==false
            "series","franchise"->familiarity?.series==false
            else->false
        }}
        return (if(novel.isNotEmpty())novel else facts).map{it.value}.distinctBy{it.lowercase(Locale.ROOT)}
    }
    fun recordDisplayed(c:Context,w:Work,m:Member?=null){
        val data=json(m?.metadata?:w.metadata)
        if(data.optString("preferenceProjection")!=SCHEMA||!data.has("suggestedRating")||data.has("personalRating"))return
        val base=descriptor(w,m)
        val d=base.copy(identity=data.optString("preferenceIdentity").ifBlank{base.identity},
            cohort=data.optString("preferenceCohort").ifBlank{base.cohort})
        val estimate=storedEstimate(data)?:return
        NexusPreferencePredictionJournal.remember(c,d,estimate)
    }
    fun recordUsed(c:Context,w:Work){
        val items=if(w.module=="Torrents"||w.kind=="torrent")w.members.filter{it.destinationModule!=null}.map{it as Member?}else listOf(null)
        for(m in items){
            if(json(m?.metadata?:w.metadata).optBoolean("preferenceEligible"))recordDisplayed(c,w,m)
        }
    }
}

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
    const val SCHEMA="asterion.nexus.acquisition-preference/signed-rating-2"
    data class Topics(val prefer:List<String>,val avoid:List<String>,val established:List<String> = emptyList(),
                      val strength:Map<String,Double> = emptyMap())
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
        // A provider-declared expected checksum helps verify retrieval, not
        // prove the owner has rated these bytes. Only the exact publication
        // binding supplied by the owning Store may select a Library identity.
        // Before verification, retain the stable source-scoped observation.
        val digest=verifiedSha?.lowercase(Locale.ROOT)?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}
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
        "preferenceCalibrationToken","preferenceCalibrationCohorts","preferenceCalibrationRecentCohorts","preferenceCalibrationFactor",
        "preferenceExplorationPotential","preferenceExplorationAuthorized","preferenceExplorationAuthority","preferenceExplorationContrast","preferenceExplorationHistory")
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
                   explorationSelected:Boolean=false,typicalMember:(String)->Long?=typical,verifiedDigest:(Member?)->String?={null}):Work{
        val revisions=mutableMapOf<String,Long>()
        fun calibrationRevision(domain:String)=revisions.getOrPut(domain){NexusPreferencePredictionJournal.revision(c,domain)}
        if(w.module=="Torrents"||w.kind=="torrent"){
            return w.copy(members=w.members.map{m->
                if(m.destinationModule==null)m else m.copy(metadata=project(c,w,m,typicalMember(m.destinationModule),verifiedDigest(m),followRelevance(m),::calibrationRevision,false))
            })
        }
        if(w.module=="Unassigned")return w
        return w.copy(metadata=project(c,w,null,typical(w.module),verifiedDigest(null),followRelevance(null),::calibrationRevision,explorationSelected))
    }
    private fun project(c:Context,w:Work,m:Member?,typical:Long?,verifiedSha:String?,follow:Boolean,
                        calibrationRevision:(String)->Long,explorationSelected:Boolean):String{
        val d=descriptor(w,m,verifiedSha);val metadata=json(m?.metadata?:w.metadata)
        val size=bytes(if(m!=null)listOf(m)else w.members)
        val exploration=m==null&&metadata.optBoolean("preferenceExploration")
        val revision=Understanding.dependencyRevision(c,d,exploration||explorationSelected)
        val authority=Understanding.authorityState(c).getString("knowledgeAuthority")
        val fingerprint=hash("projection-policy-5\u0000"+Understanding.PREDICTION_GENERATION+"\u0000"+authority+"\u0000"+d+"\u0000"+revision+"\u0000"+size+"\u0000"+typical+
            "\u0000"+follow+"\u0000"+w.completeInventory+"\u0000"+exploration+"\u0000"+explorationSelected)
        val sameInput=metadata.optString("preferenceProjection")==SCHEMA&&metadata.optString("preferenceFingerprint")==fingerprint&&
            metadata.optJSONArray("preferenceDependencies")!=null
        val reusable=sameInput&&(!metadata.optBoolean("preferenceExplorationAuthorized")||explorationSelected)&&(!metadata.has("suggestedRating")||
            metadata.has("suggestedRatingRawConfidence")&&metadata.has("suggestedRatingFamily")&&metadata.has("suggestedRatingEvidenceReferences"))
        val dependencies=if(reusable)metadata.getJSONArray("preferenceDependencies").let{a->List(a.length()){a.getString(it)}}
            else Understanding.dependencyTerms(c,d,exploration||explorationSelected).sorted()
        val actual=if(reusable)metadata.optInt("personalRating",-101).takeIf{it in -100..100}else Understanding.ownerRating(c,d)
        val estimate=if(actual!=null)null else if(reusable)storedEstimate(metadata)else Understanding.predict(c,d)
        val adjustment=estimate?.takeIf{it.family!=null}?.let{
            runCatching{NexusPreferencePredictionJournal.attenuation(c,d.domain,it,calibrationRevision(d.domain),d)}.getOrNull()
        }
        // Calibration changes only the uncertainty of the prior estimate.
        // An unchanged model input reuses the actual original forecast and
        // does not repeat inference merely because other feedback arrived.
        val calibrationToken=(adjustment?.let{"${it.factor}:${it.cohorts}:${it.recentCohorts}"}?:"unattenuated")+
            if(exploration||explorationSelected)":exploration:${calibrationRevision(d.domain)}"else ""
        if(reusable&&metadata.optString("preferenceCalibrationToken")==calibrationToken)return metadata.toString()
        val effectiveConfidence=estimate?.confidence?.times(adjustment?.factor?:1.0)
        val value=actual?.let{NexusDownloadPreferenceChoice.Value(it,1.0,true)}
            ?:estimate?.let{NexusDownloadPreferenceChoice.Value(it.rating,checkNotNull(effectiveConfidence))}
        val opportunity=NexusDownloadPreferenceChoice.Opportunity(value,size,typical,follow)
        val choice=NexusDownloadPreferenceChoice.evaluate(opportunity)
        var contrast:NexusPreferenceExplorationEvidence.Contrast?=null
        var history:NexusPreferenceExplorationEvidence.History?=null
        val prospective=if((exploration||explorationSelected)&&choice==NexusDownloadPreferenceChoice.Result.EXPLORE&&w.completeInventory){
            // First apply the existing cost and genuine unfamiliarity gate.
            // Only those affordable alternatives need the bounded study of
            // actual independent semantic contrasts. A later owner response
            // may inform the missing cell; acquiring it never does.
            val familiarity=Understanding.familiarity(c,d)
            val unfamiliar=listOf(familiarity.subject,familiarity.creator,familiarity.series).any{it==false}
            // Affordability is independent of whether the subject itself
            // is new. An unfamiliar combination of familiar attributes may
            // be more informative than another generic unseen subject.
            val affordable=NexusDownloadPreferenceChoice.explorationValue(opportunity,true)
            if(affordable!=null){
                contrast=Understanding.explorationContrast(c,d)
                if(contrast!=null&&estimate!=null)history=NexusPreferencePredictionJournal.explorationHistory(c,d.domain,estimate,calibrationRevision(d.domain))
                NexusDownloadPreferenceChoice.explorationValue(opportunity,unfamiliar,contrast,history)
            }else null
        }else null
        val authorized=explorationSelected&&prospective!=null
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
        contrast?.let{x->metadata.put("preferenceExplorationContrast",JSONObject().put("firstAxis",x.axes.first.key).put("secondAxis",x.axes.second.key)
            .put("values",JSONArray(listOf(x.values.first,x.values.second))).put("alternatives",JSONArray(listOf(x.alternatives.first,x.alternatives.second)))
            .put("support",x.support).put("targetCohorts",x.presentTargetCohorts).put("lowerObservedContrast",x.magnitude).put("evidenceReferences",JSONArray(x.references)))}
        history?.let{x->metadata.put("preferenceExplorationHistory",JSONObject().put("cohorts",x.cohorts).put("recentCohorts",x.recentCohorts)
            .put("conservativeSurprise",x.conservativeSurprise))}
        if(adjustment!=null)metadata.put("preferenceCalibrationCohorts",adjustment.cohorts)
            .put("preferenceCalibrationRecentCohorts",adjustment.recentCohorts).put("preferenceCalibrationFactor",adjustment.factor)
        return metadata.put("preferenceProjection",SCHEMA).put("preferenceFingerprint",fingerprint)
            .put("preferenceIdentity",d.identity).put("preferenceCohort",d.cohort)
            .put("preferenceDependencies",JSONArray(dependencies))
            .apply{if(prospective!=null)put("preferenceExplorationPotential",prospective);if(authorized)put("preferenceExplorationAuthorized",true).put("preferenceExplorationAuthority",authority)}
            .put("preferenceEligible",w.completeInventory&&(choice==NexusDownloadPreferenceChoice.Result.ACQUIRE||authorized))
            .put("preferenceDecision",if(authorized)"EXPLORATORY_ACQUIRE" else choice.name).toString()
    }
    private fun readTopics(p:android.content.SharedPreferences,module:String):Topics{
        fun list(k:String)=runCatching{val a=JSONArray(p.getString("$module:$k","[]"));List(a.length()){a.getString(it)}}.getOrDefault(emptyList())
        val strengths=runCatching{JSONObject(p.getString("$module:strength","{}"))}.getOrDefault(JSONObject())
        val signals=strengths.keys().asSequence().mapNotNull{key->strengths.optDouble(key,Double.NaN)
            .takeIf{it.isFinite()&&it in 0.0..1.0}?.let{key to it}}.toMap()
        return Topics(list("prefer"),list("avoid"),list("established"),signals)
    }
    /** Topics are discovery directions only; no topic list can authorize a
     * transfer. Traverse a bounded page even if unrelated/new feedback moves
     * the global revision. A later pass refreshes changed conclusions.
     * Only scoped, supported conclusions count as established topics. */
    fun current(c:Context,module:String):Topics{
        val p=c.getSharedPreferences("nexus-v11-shared-preference-topics",Context.MODE_PRIVATE)
        val state=Understanding.authorityState(c);val revision=state.getLong("revision");val authority=state.getString("knowledgeAuthority")
        val sameAuthority=p.getString("$module:authority",null)==authority&&p.contains("$module:strength")
        val offset=p.getInt("$module:offset",-1)
        val scanStart=p.getLong("$module:scan-start",-1L)
        val completed=p.getLong("$module:revision",-1L)
        if(sameAuthority&&offset<0&&completed==revision)return readTopics(p,module)
        val continuing=sameAuthority&&offset>=0&&scanStart>=0
        val from=if(continuing)offset else 0
        val batch=Understanding.snapshot(c,module,offset=from,limit=12)
        if(batch.getString("knowledgeAuthority")!=authority)
            return Topics(emptyList(),emptyList())
        // Snapshot owns its verified current revision. Do not lose a page
        // merely because an unrelated judgement arrived during consultation.
        val actual=batch.getLong("revision");val start=if(continuing)scanStart else actual
        val arr=batch.optJSONArray("conclusions")?:JSONArray()
        val old=if(continuing)readTopics(p,module)else Topics(emptyList(),emptyList())
        val yes=old.prefer.toMutableList();val no=old.avoid.toMutableList();val established=old.established.toMutableList()
        val strengths=old.strength.toMutableMap()
        for(i in 0 until arr.length()){
            val v=arr.optJSONObject(i)?:continue
            val word=clean(v.optString("value"))?:continue
            // Conditional/ordinal and qualitative propositions must not
            // become global good/bad discovery labels. Keep actual item
            // predictions responsible for discretionary acquisition.
            if(v.optString("key") in setOf("title","catalogue-work")||v.optString("role") in setOf("owner-quality-dimension","selection")||
                v.optString("kind") in setOf("matched-context-contrast","owner-comparison")||
                (v.optJSONObject("context")?.length()?:0)>0||
                (v.optJSONArray("relationships")?.length()?:0)>0)continue
            val strength=v.optDouble("strength",0.0);val confidence=v.optDouble("confidence",0.0)
            if(confidence.isFinite()&&strength.isFinite()&&confidence>0.0&&strength>0){
                yes.add(word)
                val folded=word.lowercase(Locale.ROOT)
                strengths[folded]=maxOf(strengths[folded]?:0.0,(strength*confidence).coerceIn(0.0,1.0))
            }
            if(confidence>0.0&&strength<0)no.add(word)
            if(NexusDownloadPreferenceChoice.establishedTopic(strength,confidence,v.optInt("support"),v.optInt("contradiction")))
                established.add(word)
        }
        val topics=Topics(yes.distinctBy{it.lowercase(Locale.ROOT)},no.distinctBy{it.lowercase(Locale.ROOT)},
            established.distinctBy{it.lowercase(Locale.ROOT)},strengths.toMap())
        val next=batch.optInt("nextOffset",-1)
        p.edit().putString("$module:authority",authority).putLong("$module:scan-start",start)
            .putLong("$module:revision",if(next<0&&start==actual)actual else start).putInt("$module:offset",next)
            .putString("$module:prefer",JSONArray(topics.prefer).toString()).putString("$module:avoid",JSONArray(topics.avoid).toString())
            .putString("$module:established",JSONArray(topics.established).toString())
            .putString("$module:strength",JSONObject(topics.strength).toString()).apply()
        return topics
    }
    /** Prefer a genuinely unfamiliar subject or creator, measured against
     * independent owner-rated works, rather than merely an absent keyword.
     * This is a catalogue discovery direction, not acquisition permission. */
    data class ExplorationDirection(val term:String,val information:Double)
    fun explorationDirections(c:Context,w:Work,known:Set<String>):List<ExplorationDirection>{
        val d=descriptor(w)
        val facts=d.facets.filter{it.key!="title"}
        val familiarity=runCatching{Understanding.familiarity(c,d)}.getOrNull()
        val contrast=if(listOf(familiarity?.subject,familiarity?.creator,familiarity?.series).none{it==false}&&facts.size>=2)
            runCatching{Understanding.explorationContrast(c,d)}.getOrNull()else null
        val contrastTerms=contrast?.let{listOf(it.values.first,it.values.second).map{v->v.lowercase(Locale.ROOT)}.toSet()}.orEmpty()
        val acquisition=runCatching{Understanding.acquisitionChoiceSupport(c,d)}.getOrNull()
        val selectedCohorts=acquisition?.optInt("sampledIndependentCohorts",0)?.coerceAtLeast(0)?:0
        val choiceRelevance=if(acquisition?.optBoolean("sameSelectionCohort")==true)1.0
            else selectedCohorts.toDouble()/(1.0+selectedCohorts)
        return facts.mapNotNull{f->
            val unfamiliar=when(f.key){
                "character","subject","identity"->familiarity?.subject
                "creator","artist","author","performer","studio"->familiarity?.creator
                "series","franchise"->familiarity?.series
                else->null
            }
            val term=f.value.lowercase(Locale.ROOT)
            val contextual=if(term in contrastTerms)(contrast?.magnitude?:0.0)/200.0 else 0.0
            val information=maxOf(contextual.coerceIn(0.0,1.0),
                if(unfamiliar==false)1.0 else if(unfamiliar==null&&term !in known)1.0/kotlin.math.sqrt(1.0+known.size) else 0.0)
            // Genuine deliberate selections can help prioritize a
            // meaningful direction, but do not turn a familiar/no-evidence
            // direction into an acquisition or a rating.
            if(information<=0.0)null else ExplorationDirection(f.value,
                information+choiceRelevance*(1.0-information))
        }.groupBy{it.term.lowercase(Locale.ROOT)}.values.map{it.maxBy(ExplorationDirection::information)}
            .sortedWith(compareByDescending<ExplorationDirection>{it.information}.thenBy{it.term})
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

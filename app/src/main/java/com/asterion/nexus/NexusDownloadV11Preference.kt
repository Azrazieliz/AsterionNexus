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
    fun cohort(module:String,identity:String)= "download-group:"+hash(module.lowercase(Locale.ROOT)+"\u0000"+identity)
    private val keys=mapOf("tags" to "tag","tag" to "tag","genres" to "genre","genre" to "genre",
        "creator" to "creator","creators" to "creator","artist" to "artist","artists" to "artist",
        "author" to "author","authors" to "author","series" to "series","character" to "character",
        "characters" to "character","theme" to "theme","studio" to "studio","performer" to "performer",
        "creditedNames" to "performer","franchise" to "franchise","style" to "style","materials" to "material",
        "material" to "material","attribute" to "attribute","attributes" to "attribute","situation" to "situation",
        "relationship" to "relationship","composition" to "composition","title" to "title",
        "arrangement" to "arrangement","narrativePerspective" to "narrativePerspective",
        "bookKind" to "bookKind","bookFormat" to "bookFormat","form" to "form","language" to "language")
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
            cohort(module,w.identity),facets(raw.toString()))
    }
    private fun bytes(members:List<Member>):Long?{
        if(members.isEmpty()||members.any{it.bytes==null||it.bytes<=0})return null
        return runCatching{members.fold(0L){sum,m->Math.addExact(sum,m.bytes!!)}}.getOrNull()
    }
    fun unknown(w:Work):Work{
        fun clear(raw:String)=json(raw).apply{
            listOf("preferenceFingerprint","preferenceIdentity","preferenceCohort","preferenceMatched","preferenceAvoided",
                "personalRating","suggestedRating","suggestedRatingConfidence","suggestedRatingRevision","suggestedRatingSupport","suggestedRatingReason")
                .forEach(::remove)
            put("preferenceProjection",SCHEMA);put("preferenceEligible",false);put("preferenceDecision","UNKNOWN")
        }.toString()
        return w.copy(metadata=clear(w.metadata),members=if(w.module=="Torrents"||w.kind=="torrent")
            w.members.map{it.copy(metadata=clear(it.metadata))}else w.members)
    }
    fun projection(c:Context,w:Work,typical:(String)->Long?,verifiedDigest:(Member?)->String?={null}):Work{
        if(w.module=="Torrents"||w.kind=="torrent"){
            return w.copy(members=w.members.map{m->
                if(m.destinationModule==null)m else m.copy(metadata=project(c,w,m,typical(m.destinationModule),verifiedDigest(m)))
            })
        }
        if(w.module=="Unassigned")return w
        return w.copy(metadata=project(c,w,null,typical(w.module),verifiedDigest(null)))
    }
    private fun project(c:Context,w:Work,m:Member?,typical:Long?,verifiedSha:String?):String{
        val d=descriptor(w,m,verifiedSha);val metadata=json(m?.metadata?:w.metadata)
        val size=bytes(if(m!=null)listOf(m)else w.members)
        val follow=m==null&&w.module=="Audio"&&w.followed
        val revision=Understanding.dependencyRevision(c,d)
        val fingerprint=hash(d.toString()+"\u0000"+revision+"\u0000"+size+"\u0000"+typical+"\u0000"+follow+"\u0000"+w.completeInventory)
        if(metadata.optString("preferenceProjection")==SCHEMA&&metadata.optString("preferenceFingerprint")==fingerprint)return metadata.toString()
        val actual=Understanding.ownerRating(c,d)
        val estimate=if(actual==null)Understanding.predict(c,d)else null
        val value=actual?.let{NexusDownloadPreferenceChoice.Value(it,1.0,true)}
            ?:estimate?.let{NexusDownloadPreferenceChoice.Value(it.rating,it.confidence)}
        val choice=NexusDownloadPreferenceChoice.evaluate(NexusDownloadPreferenceChoice.Opportunity(value,size,typical,follow))
        listOf("preferenceMatched","preferenceAvoided","personalRating","suggestedRating","suggestedRatingConfidence",
            "suggestedRatingRevision","suggestedRatingSupport","suggestedRatingReason").forEach(metadata::remove)
        if(actual!=null)metadata.put("personalRating",actual)
        if(estimate!=null)metadata.put("suggestedRating",estimate.rating).put("suggestedRatingConfidence",estimate.confidence)
            .put("suggestedRatingRevision",estimate.revision).put("suggestedRatingSupport",estimate.support)
            .put("suggestedRatingReason",estimate.reason)
        return metadata.put("preferenceProjection",SCHEMA).put("preferenceFingerprint",fingerprint)
            .put("preferenceIdentity",d.identity).put("preferenceCohort",d.cohort)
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
    fun recordDisplayed(c:Context,w:Work,m:Member?=null){
        val data=json(m?.metadata?:w.metadata)
        if(data.optString("preferenceProjection")!=SCHEMA||!data.has("suggestedRating")||data.has("personalRating"))return
        val base=descriptor(w,m)
        val d=base.copy(identity=data.optString("preferenceIdentity").ifBlank{base.identity},
            cohort=data.optString("preferenceCohort").ifBlank{base.cohort})
        val estimate=Understanding.Estimate(data.getInt("suggestedRating"),data.getDouble("suggestedRatingConfidence"),
            data.getLong("suggestedRatingRevision"),data.getInt("suggestedRatingSupport"),data.optString("suggestedRatingReason"))
        NexusPreferencePredictionJournal.remember(c,d,estimate)
    }
    fun recordUsed(c:Context,w:Work){
        val items=if(w.module=="Torrents"||w.kind=="torrent")w.members.filter{it.destinationModule!=null}.map{it as Member?}else listOf(null)
        for(m in items){
            if(json(m?.metadata?:w.metadata).optBoolean("preferenceEligible"))recordDisplayed(c,w,m)
        }
    }
}

package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.*
import android.view.View
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine
import com.asterion.nexus.NexusOriginalStore
import com.asterion.nexus.NexusPersonalUnderstanding
import com.asterion.nexus.NexusPreferenceEvidence
import com.asterion.nexus.NexusDownloadV11Preference
import com.asterion.nexus.NexusDownloadV11Store
import com.asterion.nexus.NexusPreferencePredictionJournal
import com.asterion.nexus.NexusDecisionPreference
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import kotlin.concurrent.thread

/** Local, explainable recommendations across every indexed module and saved video query. */
object AsterionContentSuggestions {
    // Defer Android color-resource initialization until a real Activity renders UI.
    // Pure recommendation ranking must remain executable in local JVM tests.
    private val ui by lazy { NocturneDesign }
    private val areas=listOf("ALL","ARTWORK","VIDEOS","X","COSPLAY","CREATORS",
        "KOIKATSU","BOOKS","COMICS","GAMES","ASSETS")
    data class Pick(val title:String,val url:String,val preview:String?,val area:String,
        val kind:String,val source:String,val reason:String,val relevance:Int,
        val origin:String=source,val filename:String?=null,val creators:List<String> = emptyList(),
        val requestArea:String=area,val observation:IndexedItem?=null)

    // A presentation group is not the permission scope. Adaptive resolvers
    // need the precise registration, not the page which supplied the image.
    private fun IndexedItem.pick(reason:String,score:Int)=Pick(
        title,url,preview,suggestionArea(area),kind,providerName?:source,reason,score,
        if(AdaptiveProviderActions.isItem(kind))source else referer?:source,filename,creators,area,this)
    private val noise=setOf("the","and","for","with","from","video","videos",
        "games","game","artist","model","comics","book","books","adult","all","pixiv")
    internal fun suggestionArea(sourceArea:String):String=when(sourceArea){
        "ADULT","HENTAI","VIDEOS"->"VIDEOS"
        else->sourceArea
    }
    private fun words(raw:String):Set<String> =
        CreatorNameTokens.words(Normalizer.normalize(raw,Normalizer.Form.NFKC))
            .filterNot{it in noise}.toSet()
    internal fun relevance(interests:List<String>,title:String):Pair<Int,String>{
        return relevanceWords(interests.asSequence().flatMap{words(it).asSequence()}.toSet(),title)
    }
    private fun relevanceWords(interests:Set<String>,title:String)=relevanceWords(interests,words(title))
    private fun relevanceWords(interests:Set<String>,target:Set<String>):Pair<Int,String>{
        val matches=if(interests.size<=target.size)interests.filter{it in target}
            else target.filter{it in interests}
        if(matches.isEmpty())return 0 to ""
        return (matches.size*14+if(matches.size>1)8 else 0) to
            "Related: "+matches.take(3).joinToString(", ")
    }
    internal data class DiscoveryPage(val picks:List<Pick>,val next:DiscoveryCursor?,val scanned:Int){
        val hasMore get()=next!=null
    }
    internal data class DiscoveryCursor(val through:Long,val asOf:Long,val area:String,val query:String,
        val terms:List<Pair<String,Int>>,val position:SourceIndexDb.DiscoveryPosition?,
        val floor:Long?=null,val localOnly:Boolean=false){
        /** Finish the exact ranked row range first. A sparse/empty range can
         * advance without inventing a rank or skipping a lower rowid. */
        fun nextRange():DiscoveryCursor?=floor?.takeIf{it>0L&&it<through}?.let{
            copy(through=it,position=null,floor=null)
        }
    }
    internal data class Choice(val identity:String,val title:String,val accepted:Boolean,val updatedAt:Long)

    // Keep explicitly local interests out of the old creator-search field:
    // that field may be used in a later external search. This separate key
    // is read only by the local Home/Suggestions ranking pass.
    internal const val INTEREST_DRAFT_LIMIT=240*122
    internal data class Interests(val text:String,val revision:String)
    internal class InvalidInterests(val reason:String):IllegalArgumentException(reason)
    internal fun interestTerms(raw:String):List<String>{
        if(raw.length>INTEREST_DRAFT_LIMIT)
            throw InvalidInterests("Choose up to 240 interests of 120 characters each.")
        val unique=linkedMapOf<String,String>()
        for((index,part) in raw.split('\n','\r',',',';').withIndex()){
            if(part.isBlank())continue
            val name=Normalizer.normalize(part.trim(),Normalizer.Form.NFKC).removePrefix("@").trim()
            if(name.length>120||name.any{it in "\n\r,;"}||!Charsets.UTF_8.newEncoder().canEncode(name)||
                !AsterionSearchHub.publicDraft(name)||preferenceTitle(name)!=name||words(name).isEmpty())
                throw InvalidInterests("Check interest "+(index+1)+". Use a specific name or phrase up to 120 characters, not a link.")
            val key=name.lowercase(Locale.ROOT).replace('ς','σ')
            unique.putIfAbsent(key,name)
            if(unique.size>240)throw InvalidInterests("Choose up to 240 distinct interests.")
        }
        return unique.values.toList()
    }
    @Synchronized internal fun interests(context:Context):Interests{
        val prefs=context.getSharedPreferences("asterion_recommendations",Context.MODE_PRIVATE)
        return Interests(prefs.getString("private_suggestion_terms","").orEmpty(),
            prefs.getString("private_suggestion_revision","").orEmpty())
    }
    @Synchronized internal fun updateInterests(context:Context,prior:Interests,raw:String):Boolean{
        val text=interestTerms(raw).joinToString("\n")
        if(prior!=interests(context))return false
        val prefs=context.getSharedPreferences("asterion_recommendations",Context.MODE_PRIVATE)
        val revision=java.util.UUID.randomUUID().toString()
        val at=System.currentTimeMillis()
        val priorAt=prefs.getLong("private_suggestion_observed_at",0)
        val change=JSONObject().put("priorText",prior.text).put("priorRevision",prior.revision).put("priorAt",priorAt)
            .put("nextText",text).put("nextRevision",revision).put("nextAt",at)
        check(prefs.edit().putString("private_suggestion_terms",text)
            .putString("private_suggestion_revision",revision).putLong("private_suggestion_observed_at",at)
            .putString("authority-interest-event:"+revision,change.toString()).commit())
        NexusPreferenceEvidence.nudge(context)
        return true
    }

    private fun feedback(context:Context)=context.getSharedPreferences("nexus_discovery_feedback",Context.MODE_PRIVATE)
    private const val AUTHORITY_EVENT="authority-event:"
    private const val AUTHORITY_HISTORY="authority-history-recovered"
    private fun stagedFeedback(edit:android.content.SharedPreferences.Editor,key:String,prior:String?,next:String?){
        val id=java.util.UUID.randomUUID().toString()
        edit.putString(AUTHORITY_EVENT+id,JSONObject().put("key",key)
            .put("prior",prior?:JSONObject.NULL).put("next",next?:JSONObject.NULL)
            .put("at",System.currentTimeMillis()).toString())
    }

    /** Explicit recommendation relevance is about this candidate in the
     * recommendation context, not proven enjoyment of the actual work. */
    private fun authorityChoice(context:Context,key:String,raw:String):String?{
        val row=runCatching{JSONObject(raw)}.getOrNull()?:return null
        if(row.optString("evidence")!="owner_preference")return null
        val choice=retainedChoice(raw)?.takeIf{it.identity==key}?:return null
        val revision=row.optString("revision").takeIf{it.isNotBlank()}?:return null
        if(choice.updatedAt<=0)return null
        val event="suggestion-relevance:$key:$revision"
        val title=choice.title.takeIf(String::isNotBlank)?:"candidate"
        NexusPersonalUnderstanding.recordStatement(context,"Recommendations",
            NexusPersonalUnderstanding.Facet("recommendation-relevance","candidate",title),
            if(choice.accepted)100 else -100,mapOf("purpose" to "local suggestions","candidate" to key),
            event,choice.updatedAt)
        return event
    }

    /** The existing local interest editor is explicit presentation intent.
     * Removing a phrase withdraws its prior statement; it does not create an
     * artificial negative rating for a work, creator or topic. */
    private fun interestStatement(context:Context,title:String,revision:String,at:Long):String?{
        if(revision.isBlank()||title.isBlank())return null
        val id=(if(at==0L)"legacy:" else "")+"local-interest:$revision:"+NexusOriginalStore.sourceKey(title.lowercase(Locale.ROOT))
        NexusPersonalUnderstanding.recordStatement(context,"Recommendations",
            NexusPersonalUnderstanding.Facet("presentation-interest","phrase",title),100,
            mapOf("purpose" to "local suggestions"),id,at)
        return id
    }
    private fun advanceInterestEvidence(context:Context,stop:()->Boolean):Boolean {
        val prefs=context.getSharedPreferences("asterion_recommendations",Context.MODE_PRIVATE)
        val pending=prefs.all.entries.mapNotNull{(name,raw)->
            if(!name.startsWith("authority-interest-event:")||raw !is String)null else
                runCatching{Triple(name,raw,JSONObject(raw))}.getOrNull()
        }.sortedBy{it.third.optLong("nextAt")}.take(4)
        var progress=false
        for((name,raw,row) in pending){
            if(stop())return progress
            try {
                for(phrase in interestTerms(row.getString("priorText"))){
                    interestStatement(context,phrase,row.getString("priorRevision"),row.getLong("priorAt"))
                        ?.let{NexusPersonalUnderstanding.retract(context,it)}
                }
                for(phrase in interestTerms(row.getString("nextText")))
                    interestStatement(context,phrase,row.getString("nextRevision"),row.getLong("nextAt"))
                if(prefs.getString(name,null)==raw)check(prefs.edit().remove(name).commit())
                progress=true
            }catch(error:Exception){android.util.Log.w("NexusPreferenceEvidence","Local presentation interests retained for retry",error)}
        }
        if(!stop()&&pending.isEmpty()&&!prefs.getBoolean("authority-interest-recovered",false)){
            val previous=interests(context)
            val stamp=prefs.getLong("private_suggestion_observed_at",0)
            for(phrase in interestTerms(previous.text))interestStatement(context,phrase,previous.revision,stamp)
            if(previous==interests(context))check(prefs.edit().putBoolean("authority-interest-recovered",true).commit())
            progress=true
        }
        return progress
    }

    /** Resume exact save/Undo transitions. Legacy rows from acquisition are
     * never imported; only explicit owner evidence survives recovery. */
    internal fun advancePreferenceEvidence(context:Context,stop:()->Boolean):Boolean{
        val prefs=feedback(context)
        var progress=false
        val pending=prefs.all.entries.mapNotNull{(name,raw)->
            if(!name.startsWith(AUTHORITY_EVENT)||raw !is String)null else
                runCatching{Triple(name,raw,JSONObject(raw))}.getOrNull()
        }.sortedBy{it.third.optLong("at")}.take(24)
        for((name,raw,row) in pending){
            if(stop())return progress
            try {
                val key=row.getString("key")
                val prior=if(row.isNull("prior"))null else row.getString("prior")
                val next=if(row.isNull("next"))null else row.getString("next")
                prior?.let{authorityChoice(context,key,it)}?.let{NexusPersonalUnderstanding.retract(context,it)}
                next?.let{authorityChoice(context,key,it)}
                if(prefs.getString(name,null)==raw)check(prefs.edit().remove(name).commit())
                progress=true
            }catch(error:Exception){android.util.Log.w("NexusPreferenceEvidence","Recommendation feedback retained for retry",error)}
        }
        if(stop())return progress
        // Historical explicit decisions are owner actions, unlike arbitrary
        // provider likes or a visit to a recommendation.
        if(!prefs.getBoolean(AUTHORITY_HISTORY,false)){
            for((key,value) in prefs.all){
                if(stop())return progress
                if(key.matches(Regex("[0-9a-f]{64}"))&&value is String)authorityChoice(context,key,value)
            }
            check(prefs.edit().putBoolean(AUTHORITY_HISTORY,true).commit())
            progress=true
        }
        return if(stop())progress else advanceInterestEvidence(context,stop)||progress
    }


    internal data class PreferenceUndo(val key:String,val installed:String,val previous:String?)

    // A provider can supply the full request in place of a title. Do not
    // save that request (or use its tokens as interests) even on dismissal.
    private val requestField=Regex("""(?i)(?:[?&][^\s=?&]+|(?:^|\s)(?:token|access_token|sig|signature|x-amz-[\w-]+))=""")
    internal fun preferenceTitle(title:String):String{
        val clean=title.trim()
        if(clean.isBlank()||clean.startsWith("/")||clean.contains("://")||
            clean.contains("magnet:",true)||requestField.containsMatchIn(clean))return ""
        return clean.take(240).trimEnd{it.isHighSurrogate()}
    }

    /** Only explicit preference actions may train this ranking. Acquisition
     * submission, retry, failure and receipt collection are separate events. */
    @Synchronized
    internal fun noteRecommendation(context:Context,url:String,title:String,accepted:Boolean,
                                    confirm:Boolean=false):PreferenceUndo?{
        val identity=SearchRanking.discoveryKey(url)
        val caption=preferenceTitle(title).takeUnless{it==url.trim()}.orEmpty()
        if(identity.isBlank()||accepted&&words(caption).isEmpty())return null
        // Preferences need equality, never a replayable URL or signed query.
        val key=NexusOriginalStore.sourceKey(identity)
        val row=JSONObject().put("identity_hash",key).put("title",caption)
            .put("accepted",accepted).put("evidence","owner_preference")
            .put("revision",java.util.UUID.randomUUID().toString()).put("updated",System.currentTimeMillis()).toString()
        val prefs=feedback(context)
        val previous=prefs.getString(key,null)
        val edit=prefs.edit().putString(key,row)
        stagedFeedback(edit,key,previous,row)
        check(edit.commit())
        NexusPreferenceEvidence.nudge(context)
        return PreferenceUndo(key,row,previous)
    }

    /** Undo never overwrites a newer choice from another suggestion surface. */
    @Synchronized
    internal fun undoRecommendation(context:Context,change:PreferenceUndo,confirm:Boolean=false):Boolean{
        val prefs=feedback(context)
        if(prefs.getString(change.key,null)!=change.installed)return false
        val edit=prefs.edit()
        val previous=change.previous?.let{raw->runCatching{JSONObject(raw)}.getOrNull()?.let{row->
            if(row.optString("evidence")=="owner_preference")
                row.put("revision",java.util.UUID.randomUUID().toString()).put("updated",System.currentTimeMillis()).toString()
            else raw
        }?:raw}
        if(previous==null)edit.remove(change.key) else edit.putString(change.key,previous)
        stagedFeedback(edit,change.key,change.installed,previous)
        check(edit.commit())
        NexusPreferenceEvidence.nudge(context)
        return true
    }

    internal fun retainedChoice(raw:String):Choice?=runCatching{
        val row=JSONObject(raw)
        val accepted=row.getBoolean("accepted")
        // Older positive rows could be created merely by opening acquisition;
        // keep them on disk, but do not use them as a preference.
        if(accepted&&row.optString("evidence")!="owner_preference")return@runCatching null
        val key=if(row.has("identity_hash")){
            row.getString("identity_hash").also{value->
                require(value.length==64&&value.all{it in 'a'..'f'||it in '0'..'9'})
            }
        }else NexusOriginalStore.sourceKey(row.getString("identity").also{require(it.isNotBlank())})
        val title=preferenceTitle(row.getString("title"))
        if(accepted&&title.isBlank())return@runCatching null
        Choice(key,title,accepted,row.getLong("updated"))
    }.getOrNull()

    private fun choices(context:Context):List<Choice> = feedback(context).all.mapNotNull { (key,raw) ->
        if(raw !is String)return@mapNotNull null
        retainedChoice(raw)?.takeIf{it.identity==key}
    }

    private fun isDismissed(keys:Set<String>,url:String):Boolean =
        keys.isNotEmpty()&&NexusOriginalStore.sourceKey(SearchRanking.discoveryKey(url)) in keys

    private data class ExactInterest(val label:String,val phrase:List<String>,val evidence:Set<String>)

    /** Compile owner evidence once per page rather than once per scan
     * chunk and again on the final candidates. Never conflate an explicit
     * preference with a Library rating, creator identity or public watch. */
    private class Profile(interests:List<String>,coreTerms:List<String>,libraryTerms:List<String>,
                          feedback:List<Choice>,personal:List<String>,coreAvoid:List<String> = emptyList()){
        private val avoided=coreAvoid.map{SearchExactness.terms(it)}.filter{it.isNotEmpty()}.distinct()
        fun avoidance(fields:List<String>):Int{
            if(avoided.isEmpty())return 0
            val tokens=fields.map{SearchExactness.terms(it)}
            return avoided.count{phrase->tokens.any{field->
                field.indices.any{start->phrase.size<=field.size-start&&phrase.indices.all{phrase[it]==field[start+it]}}
            }}
        }
        private val local=personal.map{ExactInterest(it,SearchExactness.terms(it),words(it))}
            .filter{it.phrase.isNotEmpty()&&it.evidence.isNotEmpty()}.groupBy{it.phrase.first()}
        val follow=interests.flatMap{words(it)}.toSet()

        // Each declared name/phrase must occur in one real displayed field.
        // Two separate creator credits are never one creator's name.
        fun privateMatches(fields:List<String>):Set<ExactInterest>{
            if(local.isEmpty())return emptySet()
            return buildSet{
                for(field in fields){
                    val candidate=SearchExactness.terms(field)
                    for((start,word) in candidate.withIndex()){
                        for(topic in local[word].orEmpty()){
                            if(topic.phrase.size<=candidate.size-start&&
                                topic.phrase.indices.all{topic.phrase[it]==candidate[start+it]})add(topic)
                        }
                    }
                }
            }
        }
        val core=coreTerms.flatMap{words(it)}.toSet()
        val activity=libraryTerms.flatMap{words(it)}.toSet()
        val chosen=feedback.asSequence().filter{it.accepted}.sortedByDescending{it.updatedAt}
            .take(120).flatMap{words(it.title).asSequence()}.toSet()
        val library=activity+chosen
        val dismissed=feedback.asSequence().filter{!it.accepted}.map{it.identity}.toSet()
        val acceptedWords=feedback.asSequence().filter{it.accepted}.flatMap{words(it.title).asSequence()}
            .groupingBy{it}.eachCount()
        val rejectedWords=feedback.asSequence().filter{!it.accepted}.flatMap{words(it.title).asSequence()}
            .groupingBy{it}.eachCount()
    }

    internal fun rankDiscovery(items:List<IndexedItem>,interests:List<String>,coreTerms:List<String>,
        libraryTerms:List<String> = emptyList(),feedback:List<Choice> = emptyList(),
        personal:List<String> = emptyList()):List<Pick> =
        scored(items,Profile(interests,coreTerms,libraryTerms,feedback,personal))
            .distinctBy{SearchRanking.discoveryKey(it.url)}

    private fun scored(items:List<IndexedItem>,profile:Profile):List<Pick> = with(profile){
        items.asSequence().filter{!it.queued&&!isDismissed(dismissed,it.url)}.map{x->
            val fields=listOf(x.title)+x.creators
            val terms=fields.flatMap{words(it)}.toSet()
            val personal=privateMatches(fields)
            val confirmedFollow=follow+personal.flatMap{it.evidence}
            val (followScore,followReason)=relevanceWords(confirmedFollow,terms)
            val (coreScore,coreReason)=relevanceWords(core,terms)
            val libraryScore=relevanceWords(library,terms).first
            val search=x.discoveryQuery?.takeIf(AsterionSearchHub::watchable)
            val publicScore=search?.let{
                val score=relevanceWords(words(it),terms).first
                // A short title (e.g. "AI") can be an exact saved query
                // even though it is not a suitable general preference token.
                if(score==0&&SearchExactness.catalogueMatches(it,x.title,x.filename,x.creators))1 else score
            }?:0
            val reason=listOf(if(personal.isNotEmpty())"Your interests: "+personal.take(3).joinToString(", "){it.label}
                    else followReason.takeIf{followScore>0},
                coreReason.takeIf{coreScore>0}?.replace("Related: ","Core preferences: "),
                "Related to your library activity".takeIf{terms.any(activity::contains)},
                "Related to a suggestion you preferred".takeIf{terms.any(chosen::contains)},
                search?.let{"Related to your search: "+it}?.takeIf{publicScore>0})
                .filterNotNull().joinToString(" · ")
            // Repeated negative feedback downranks similar titles without banning a
            // character, series or creator merely because one work was dismissed.
            val penalty=words(x.title).sumOf{ term ->
                val difference=(rejectedWords[term]?:0)-(acceptedWords[term]?:0)
                if(term in confirmedFollow || term in core || difference<2) 0 else minOf(difference*4,16)
            }.coerceAtMost(32)
            // Learned negative signals can reduce automatic suggestions,
            // but never overrule a deliberate followed or declared interest.
            val ratingPenalty=if(followScore>0||personal.isNotEmpty())0 else (avoidance(fields)*8).coerceAtMost(24)
            x.pick(reason,(followScore+coreScore+libraryScore+publicScore-penalty-ratingPenalty).coerceAtLeast(0))
        }.sortedWith(compareByDescending<Pick>{it.relevance}.thenByDescending{it.preview!=null}.thenBy{it.url})
            .toList()
    }

    private fun areas(mode:String)=when(mode){
        "ALL"->emptyList()
        "VIDEOS"->listOf("VIDEOS","ADULT","HENTAI")
        else->listOf(mode)
    }

    /** Local candidate discovery, not a second view of previously downloaded previews.
     * The queued flags are evidence of submission, not proof of acquisition. */
    internal fun discoveryPage(a:Context,mode:String,query:String,after:DiscoveryCursor?,
                              pageSize:Int=40,includeConnected:Boolean=false,
                              signal:android.os.CancellationSignal?=null,localOnly:Boolean=false,budgetMs:Long=6000L):DiscoveryPage{
        require(pageSize in 1..80&&(after==null||after.area==mode&&after.query==query&&after.localOnly==localOnly))
        require(budgetMs>0L)
        val deadline=android.os.SystemClock.elapsedRealtime()+budgetMs
        signal?.throwIfCanceled()
        val areas=areas(mode)
        // A recommendation page consults the same personal Knowledge as
        // Download and Library; no donor ownership/follow history is taste.
        val evidence=preferenceEvidence(a,mode,query,after!=null||localOnly)
        signal?.throwIfCanceled()
        val terms=after?.terms?:catalogueTerms(evidence)
        val candidates=ArrayList<IndexedItem>(pageSize)
        val unique=HashSet<String>()
        var inspected=0
        SourceIndexDb(a).use{db->
            val asOf=after?.asOf?:System.currentTimeMillis()
            val through=after?.through?:db.titleCandidateEnd()
            var position=after?.position
            val floor=after?.floor?:db.discoveryFloor(through,signal)
            val range=DiscoveryCursor(through,asOf,mode,query,terms,position,floor,localOnly)
            fun finishRange()=DiscoveryPage(ranked(candidates,evidence,signal),range.nextRange(),inspected)
            // Short foreground scan with a reusable exact cursor. Excluded
            // candidates do not occupy the display quota or exhaust later pages.
            val scanLimit=512
            while(inspected<scanLimit&&candidates.size<pageSize){
                // Return already checked matches rather than having the UI
                // timeout discard an entire page while searching for more.
                if(inspected>0&&android.os.SystemClock.elapsedRealtime()>=deadline)
                    return DiscoveryPage(ranked(candidates,evidence,signal),position?.let{range.copy(position=it)},inspected)
                val extent=minOf(if(localOnly)32 else 64,scanLimit-inspected)
                val rows=db.discoveryRows(areas,through,asOf,position,extent+1,terms,
                    includeConnected=includeConnected,floor=floor,signal=signal)
                if(rows.isEmpty())return finishRange()
                // Only open donor queues for plausible matches. An unrelated
                // video database must not disable book and artwork suggestions.
                val scoped=rows.take(extent).map{it.item}.filter{
                    SearchExactness.catalogueMatches(query,it.title,it.filename,it.creators)
                }
                val rankedUrls=scoped.filter{!it.queued&&!isDismissed(evidence.dismissed,it.url)}.map{it.url}
                signal?.throwIfCanceled()
                val relevant=SuggestionCandidates.select(rankedUrls,SearchRanking::discoveryKey){positive->
                    available(a,mode,scoped.filter{it.url in positive},signal).mapTo(hashSetOf()){it.url}
                }
                for((index,row)in rows.take(extent).withIndex()){
                    if(Thread.currentThread().isInterrupted)throw InterruptedException("Recommendation lookup stopped")
                    inspected++;position=row.position
                    if(row.item.url in relevant&&unique.add(SearchRanking.discoveryKey(row.item.url)))candidates.add(row.item)
                    if(candidates.size==pageSize){
                        val next=if(index+1<rows.size)range.copy(position=row.position) else range.nextRange()
                        return DiscoveryPage(ranked(candidates,evidence,signal),next,inspected)
                    }
                }
                if(rows.size<=extent)return finishRange()
            }
            return DiscoveryPage(ranked(candidates,evidence,signal),
                position?.let{range.copy(position=it)},inspected)
        }
    }

    /** One exact publisher observation. No assumed visual attributes or
     * creator roles beyond actually credited names; no URL as a feature. */
    private fun recommendationDomain(area:String):String?=when(area){
        "ARTWORK","X"->"Artworks";"COSPLAY"->"Cosplays";
        "ADULT"->"Porn";"HENTAI"->"Hentai";
        "BOOKS","COMICS"->"Books";"GAMES"->"Games";"ASSETS","KOIKATSU"->"3D Assets"
        "AUDIO","MUSIC","SOUND"->"Audio";else->null
    }
    private fun recommendationDescriptor(c:Context,x:IndexedItem):NexusPersonalUnderstanding.Work?{
        val domain=recommendationDomain(x.area)?:return null
        val key=SearchRanking.discoveryKey(x.url).takeIf{it.isNotBlank()}?:return null
        val sha=NexusOriginalStore.sourceKey(key)
        val facts=buildList{
            val observed=consult{NexusDownloadV11Store(c).use{it.suggestionCatalogueFacts(domain,x.url,x.source)}}
            if(observed!=null)addAll(NexusDownloadV11Preference.facets(observed))
            preferenceTitle(x.title).takeIf{it.isNotBlank()}?.let{add(NexusPersonalUnderstanding.Facet("observed","title",it))}
            x.creators.map(::preferenceTitle).filter{it.isNotBlank()}.distinct().forEach{
                add(NexusPersonalUnderstanding.Facet("observed","creator",it))
            }
        }
        // No guessed alias to a verified original or catalogue edition.
        return NexusPersonalUnderstanding.Work(domain,"recommendation:$sha","recommendation-group:$sha",facts.distinct())
    }
    private data class Evidence(val app:Context,val query:String,val personal:List<String>,val feedback:List<Choice>,val topics:List<String>){
        val dismissed=feedback.filter{!it.accepted}.mapTo(hashSetOf()){it.identity}
        val accepted=feedback.filter{it.accepted}.mapTo(hashSetOf()){it.identity}
        val profile=Profile(emptyList(),emptyList(),emptyList(),emptyList(),personal)
    }
    private inline fun <T> consult(block:()->T):T?=try{block()}
        catch(stop:InterruptedException){throw stop}catch(stop:android.os.OperationCanceledException){throw stop}
        catch(stop:kotlinx.coroutines.CancellationException){throw stop}catch(_:Exception){null}
    private fun ranked(items:List<IndexedItem>,evidence:Evidence,signal:android.os.CancellationSignal?):List<Pick>{
        val c=evidence.app
        return items.asSequence().filter{!it.queued&&!isDismissed(evidence.dismissed,it.url)}.map{x->
            signal?.throwIfCanceled()
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Recommendation lookup stopped")
            val work=recommendationDescriptor(c,x)
            val owner=work?.let{consult{NexusPersonalUnderstanding.ownerRating(c,it)}}
            val estimate=if(owner!=null)null else work?.let{consult{NexusPersonalUnderstanding.predict(c,it)}}
            val calibration=estimate?.let{e->work?.let{w->consult{
                NexusPreferencePredictionJournal.attenuation(c,w.domain,e,NexusPreferencePredictionJournal.revision(c,w.domain),w)?.factor
            }}}
            val confidence=estimate?.confidence?.times(calibration?:1.0)
            val selected=work?.let{consult{NexusPersonalUnderstanding.acquisitionChoiceSupport(c,it)}}
            val local=evidence.profile.privateMatches(listOf(x.title)+x.creators).map{it.label}.sorted()
            val exactAccepted=NexusOriginalStore.sourceKey(SearchRanking.discoveryKey(x.url)) in evidence.accepted
            val exactSearch=evidence.query.isNotBlank()&&SearchExactness.catalogueMatches(evidence.query,x.title,x.filename,x.creators)
            val savedSearch=x.discoveryQuery?.takeIf{AsterionSearchHub.watchable(it)&&SearchExactness.catalogueMatches(it,x.title,x.filename,x.creators)}
            val decision=NexusDecisionPreference.recommendation(owner,estimate?.rating,confidence,
                exactSearch||savedSearch!=null,local.isNotEmpty(),exactAccepted,
                selected?.optInt("sampledIndependentCohorts",0)?:0)
            val reason=listOfNotNull(decision.reason,
                local.takeIf{it.isNotEmpty()}?.let{"Your stated interests: "+it.joinToString(", ")},
                savedSearch?.let{"Related to your search: $it"}).joinToString(" · ")
            x.pick(reason,decision.priority)
        }.sortedWith(compareByDescending<Pick>{it.relevance}.thenByDescending{it.preview!=null}.thenBy{it.url})
            .distinctBy{SearchRanking.discoveryKey(it.url)}.toList()
    }
    private fun preferenceEvidence(a:Context,mode:String,query:String,continuing:Boolean):Evidence{
        val domains=if(mode=="ALL")listOf("Artworks","Cosplays","Porn","Hentai","Books","Games","Audio","3D Assets")
            else if(mode=="VIDEOS")listOf("Porn","Hentai")else listOfNotNull(recommendationDomain(mode))
        // These are only a local candidate-ordering index, not independent
        // judgments. The exact candidate above uses current model inference.
        val topics=if(continuing)emptyList()else domains.flatMap{domain->
            consult{NexusDownloadV11Preference.current(a,domain).prefer}.orEmpty()
        }.distinct()
        return Evidence(a,query,interestTerms(interests(a).text),choices(a),topics)
    }

    /** Input comes only from discoveryRows. A missing discovery query means
     * the SQL exact active-registration check passed, never a public result. */
    internal fun eligible(item:IndexedItem,mode:String,registered:Set<String>):Boolean{
        if(item.queued||item.title.isBlank()||preferenceTitle(item.title).isBlank()||
            ProviderRetirement.isRetired(item.url)||ProviderRetirement.isRetired(item.source)||
            ProviderRetirement.isRetired(item.referer.orEmpty()))return false
        if(item.discoveryQuery!=null){
            if(!AsterionSearchHub.watchable(item.discoveryQuery)||
                NexusSourceScope.covered(registered,item.url,item.source,item.referer))return false
        }else if(!SourceIndexParser.safe(item.url)||
            !(AdaptiveProviderActions.isItem(item.kind)||SourceIndexParser.autoOriginal(item)||
                IndexedMediaQuality.isMedia(item.url,item.title,item.preview,item.area)))return false
        if((RegistrationMedia.videoArea(mode)||item.kind in setOf("video","provider_video"))&&
            (RegistrationMedia.pictureResult(item.url,item.kind,item.source)||
                RegistrationMedia.pictureOnlyPublisher(item.referer)))return false
        return true
    }

    private fun available(a:Context,mode:String,indexed:List<IndexedItem>,
                          signal:android.os.CancellationSignal?=null):List<IndexedItem>{
        if(indexed.isEmpty())return emptyList()
        val registered=if(indexed.any{it.discoveryQuery!=null})NexusSourceScope.registeredHosts(a) else emptySet()
        val placements=areas(mode)
        val connected=if(indexed.any{it.discoveryQuery==null})SourceIndexDb(a).use{db->
            db.sources().asSequence().filter{site->
                site.enabled&&site.adapter!=AdaptiveProviderActions.PENDING&&
                    (placements.isEmpty()||site.moduleArea in placements)&&
                    (!RegistrationMedia.videoArea(mode)||RegistrationMedia.videoCatalogue(site))
            }.mapTo(hashSetOf()){it.url}
        }else emptySet()
        val eligibleRows=indexed.filter{(it.discoveryQuery!=null||it.source in connected)&&eligible(it,mode,registered)}
        fun libraryRequest(row:IndexedItem)=com.asterion.nexus.NexusLibraryOwnership.Request(row.area,row.url,row.filename.orEmpty(),row.title)
        val ownership=com.asterion.nexus.NexusLibraryOwnership.states(a,eligibleRows.map(::libraryRequest),signal)
        val admissible=eligibleRows.filterNot{ownership[libraryRequest(it)]==com.asterion.nexus.NexusLibraryOwnership.State.OWNED}
        if(admissible.isEmpty())return emptyList()
        val checked=SearchResultsDb(a).use{saved->
            val submitted=saved.queuedKeys(admissible.map{it.url},signal)
            admissible.filterNot{SearchRanking.canonicalKey(it.url) in submitted}
        }
        fun video(x:IndexedItem)=x.kind in setOf("video","provider_video")
        if(checked.none(::video))return checked
        return try{
            VideoDb(a).use{videos->checked.filter{!video(it)||!videos.hasVideo(it.url)}}
        }catch(e:android.database.sqlite.SQLiteException){
            checked.filterNot(::video).ifEmpty{throw e}
        }
    }

    /** Re-resolve the exact displayed entry before dispatch. A changed
     * registration, changed original, queued item or dismissal is not a
     * request to acquire the nearest current substitute. */
    internal fun currentOriginal(a:Activity,mode:String,url:String,includeConnected:Boolean):IndexedItem?{
        val row=SourceIndexDb(a).use{db->
            db.discoveryRows(areas(mode),Long.MAX_VALUE,System.currentTimeMillis(),null,1,
                emptyList(),includeConnected=includeConnected,selected=url).singleOrNull()?.item
        }?:return null
        if(isDismissed(choices(a).filterNot{it.accepted}.mapTo(hashSetOf()){it.identity},url))return null
        return available(a,mode,listOf(row)).singleOrNull()
    }

    /** Balanced, bounded evidence for catalogue-wide ordering. Private
     * preference terms remain local; external requests use approved topics. */
    internal fun catalogueTerms(core:List<String>,follows:List<String>,library:List<String>,
                                accepted:List<String>):List<Pair<String,Int>>{
        val evidence=listOf(core to 32,follows to 36,library to 22,accepted to 30)
        val selected=linkedMapOf<String,Int>()
        // Each evidence family gets an opportunity, rather than allowing a
        // large followed-creator list to crowd out the entire learned profile.
        for((values,weight) in evidence){
            val terms=values.asSequence().map{it.trim().lowercase(Locale.ROOT)}
                .filter{it.length in 2..120&&words(it).isNotEmpty()}
                .distinct().take(3)
            for(term in terms)selected[term]=maxOf(selected[term]?:0,weight)
        }
        if(selected.size<12){
            for((values,weight) in evidence){
                for(term in values.asSequence().flatMap{words(it).asSequence()}.distinct().take(6)){
                    if(selected.size>=12)break
                    selected.putIfAbsent(term,weight/2)
                }
            }
        }
        return selected.entries.map{it.key to it.value}.take(12)
    }
    private fun catalogueTerms(evidence:Evidence)=catalogueTerms(evidence.topics,evidence.personal,emptyList(),emptyList())

    /** Home uses the global public ordering. The connected Suggestions
     * surface ranks consecutive bounded ranges of that same ledger. */
    fun homeRecommendations(a:Activity):List<Pick> =
        discoveryPage(a,"ALL","",null,12).picks

    fun picks(a:Activity,mode:String="ALL"):List<Pick> =
        discoveryPage(a,mode,"",null,60,includeConnected=true).picks
    fun render(a:Activity,parent:LinearLayout,refresh:()->Unit){
        val pref=a.getSharedPreferences("asterion_recommendations",0)
        val selected=pref.getString("content_filter","ALL").orEmpty().takeIf{it in areas}?:"ALL"
        val section=ui.card(a)
        section.addView(ui.text(a,"Recommended content",18f,ui.white,true))
        section.addView(ui.text(a,
            "Indexed recommendations informed by your learned preferences, with unfamiliar works available for exploration.",
            12f,ui.secondary),ui.lp(a,4))
        val row=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
        for(area in areas){
            row.addView(ui.chip(a,area,area==selected){
                pref.edit().putString("content_filter",area).apply()
                refresh()
            },LinearLayout.LayoutParams(-2,-2).apply{rightMargin=ui.px(a,7)})
        }
        section.addView(HorizontalScrollView(a).apply{
            isHorizontalScrollBarEnabled=false;addView(row)
        },ui.lp(a,10))
        val content=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        content.addView(ui.text(a,"Loading suggestions…",12f,ui.secondary),ui.lp(a,10))
        section.addView(content,ui.lp(a,10))
        parent.addView(section,ui.lp(a,11))
        val lookup=LatestSuggestionWork()
        section.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(view:View){}
            override fun onViewDetachedFromWindow(view:View){lookup.close()}
        })
        fun draw(items:List<Pick>){
        content.removeAllViews()
        if(items.isEmpty()){
            content.addView(ui.text(a,"No matching content yet. Add interests above and "+
                "let source syncing index real previews.",12f,ui.secondary),ui.lp(a,10))
        }else{
            val track=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
            for(item in items){
                val tile=LinearLayout(a).apply{
                    orientation=LinearLayout.VERTICAL
                    setPadding(ui.px(a,7),ui.px(a,7),ui.px(a,7),ui.px(a,7))
                    background=ui.shape(a,ui.raised,12)
                    setOnClickListener{show(a,item)}
                }
                val cover=ImageView(a).apply{
                    scaleType=ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(ui.surface)
                    contentDescription=item.title+" · "+item.area
                }
                tile.addView(cover,LinearLayout.LayoutParams(-1,ui.px(a,130)))
                if(item.preview!=null)
                    RemoteImageLoader.load(a,cover,item.preview,item.source)
                tile.addView(ui.text(a,item.title.take(50),12f,ui.white,true),ui.lp(a,7))
                tile.addView(ui.text(a,item.reason,11f,ui.secondary),ui.lp(a,4))
                track.addView(tile,LinearLayout.LayoutParams(ui.px(a,156),-2)
                    .apply{rightMargin=ui.px(a,8)})
            }
            content.addView(HorizontalScrollView(a).apply{
                isHorizontalScrollBarEnabled=false;addView(track)
            },ui.lp(a,11))
        }
        }
        lookup.submit({picks(a,selected)}){token,result->
            a.runOnUiThread{
                if(!lookup.isCurrent(token)||a.isFinishing||a.isDestroyed)return@runOnUiThread
                result.onSuccess(::draw).onFailure{
                    content.removeAllViews()
                    content.addView(ui.text(a,"Some saved sources are unavailable.",12f,ui.secondary),ui.lp(a,8))
                    content.addView(ui.action(a,"Retry",true){refresh()},ui.lp(a,8))
                }
            }
        }
    }
    internal fun show(a:Activity,item:Pick){
        AlertDialog.Builder(a).setTitle(item.title)
            .setMessage(item.reason+"\n"+item.area+" · "+item.kind)
            .setItems(arrayOf("Download accessible original","Open item page")){_,which->
                if(which==1){
                    a.startActivity(Intent(a,
                        com.azrael.galleryflow.ProviderWebActivity::class.java)
                        .putExtra(com.azrael.galleryflow.ProviderWebActivity.EXTRA_URL,
                            if(item.kind=="xphoto")item.source else item.url))
                }else when(item.kind){
                    "xphoto"->{
                        val handle=Uri.parse(item.source).pathSegments.firstOrNull()
                        a.startActivity(Intent(a,XMediaCaptureActivity::class.java)
                            .putExtra(XMediaCaptureActivity.EXTRA_HANDLE,handle))
                    }
                    "pixiv"->{
                        if(!SessionStore.isLoggedIn(a)){
                            Toast.makeText(a,"Connect Pixiv in Kuroha first",
                                Toast.LENGTH_LONG).show()
                        }else{
                            val userId=item.source.substringAfterLast('/')
                            val workId=item.url.substringAfterLast('/')
                            a.startForegroundService(Intent(a,
                                SyncForegroundService::class.java)
                                .setAction(SyncForegroundService.ACTION_START)
                                .putExtra(SyncForegroundService.EXTRA_MODE,
                                    SyncMode.DIRECT.name)
                                .putExtra(SyncForegroundService.EXTRA_TARGET_ARTIST_ID,
                                    userId)
                                .putExtra(SyncForegroundService.EXTRA_TARGET_ARTWORK_ID,
                                    workId))
                        }
                    }
                    "koikatsu"->{
                        a.startActivity(Intent(a,KoikatsuCardActivity::class.java))
                    }
                    "gallery"->{
                        a.startActivity(Intent(a,
                            com.azrael.galleryflow.ProviderWebActivity::class.java)
                            .putExtra(com.azrael.galleryflow.ProviderWebActivity.EXTRA_URL,
                                item.url))
                    }
                    "video"->{
                        val added=VideoDb(a).use{it.addVideo(item.url,item.title)}
                        if(added)VideoEngine.launch(a,false)
                    }
                    "epub"->ResourceDownloads.downloadFile(a,item.url,"Books",
                        item.url.substringBefore('?').substringAfterLast('/'))
                    "model","archive","apk","image","torrent"->
                        ResourceDownloads.route(a,item.url,
                            when{
                                item.area=="COMICS"->"Comics"
                                item.area=="GAMES" || item.kind in setOf("torrent","apk")->"Games"
                                item.area=="ASSETS" || item.kind=="model"->"Assets"
                                else->"Images"
                            })
                    else->Toast.makeText(a,
                        "This result is metadata. Open the item to select its original file.",
                        Toast.LENGTH_LONG).show()
                }
            }.setNegativeButton("Close",null).show()
    }
}

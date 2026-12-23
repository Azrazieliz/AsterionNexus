package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.concurrent.thread
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoEngine

/** SepiaSearch returns genuine PeerTube watch pages, whose short /w/<id>
 * routes are not covered by generic video-host URL heuristics. Only apply
 * this exception to the independent PeerTube search API results.
 */
internal object PeerTubeResultPolicy {
    internal fun peerTubeSearchUrl(term:String,page:Int):String {
        require(page>=0){"Negative search page"}
        return "https://sepiasearch.org/api/v1/search/videos?search="+
            URLEncoder.encode(term,"UTF-8")+"&count=30&start="+(page.toLong()*30L)
    }
    fun isVideoWatch(raw:String):Boolean {
        if(!SearchRanking.validUrl(raw) ||
            ProviderRetirement.isRetired(raw))return false
        val uri=runCatching{java.net.URI(raw)}.getOrNull()?:return false
        if(uri.scheme!="https" || uri.port!=-1 ||
            uri.fragment!=null || !uri.rawQuery.isNullOrEmpty())return false
        // SepiaSearch is a PeerTube index; return only PeerTube's exact
        // selected-watch routes. The generic "/videos" heuristic also
        // admits category/listing pages and must not classify them as media.
        return Regex("""^/(?:w|videos/watch)/[A-Za-z0-9_-]{10,100}/?$""")
            .matches(uri.path.orEmpty())
    }
}

/** Exact content-type searches with downloadable-result previews, not site-launch buttons. */
object AsterionSearchHub {
    internal const val COMICS=5
    internal const val MODELS=6
    private val ui by lazy { NocturneDesign }
    private val modes=listOf("All videos","Porn","Hentai videos","Games / visual novels","EPUB books")
    private val addressPrefix=Regex("^(?:[a-z][a-z0-9+.-]*://|www\\.|magnet:\\?)", RegexOption.IGNORE_CASE)
    internal fun isDirectAddress(value:String):Boolean=addressPrefix.containsMatchIn(value.trim())
    private val privateLocator=Regex("""(?i)(?:://|www\.|magnet:\?|(?:^|[?&\s])(?:token|(?:access|refresh|auth)[_-]token|authorization|cookie|secret|password|passcode|session(?:[_-]?id)?|credential|api[_-]?key|sig|signature|x-(?:amz|goog)-[\w-]+)\s*=)""")
    private val escape=Regex("""%([0-9a-fA-F]{2})""")
    // Sharing text from a browser often adds a caption before the URL.
    // A non-address prefix is not permission to send that link to every
    // index, store it as a search draft or keep an unattended watch.
    internal fun publicDraft(text:String)=text.length<=180&&publicText(text)
    internal fun publicText(text:String):Boolean{
        var inspected=text
        repeat(3){
            if(privateLocator.containsMatchIn(inspected)||inspected.any{it.isISOControl()})return false
            if('%' !in inspected)return true
            val decoded=escape.replace(inspected){match->
                val code=match.groupValues[1].toInt(16)
                if(code<128)code.toChar().toString() else match.value
            }
            if(decoded==inspected)return true
            inspected=decoded
        }
        // Check the final decoded value too, and do not accept a fourth
        // pending ASCII layer. Literal '%' and encoded Unicode stay usable.
        return !privateLocator.containsMatchIn(inspected)&&!inspected.any{it.isISOControl()}&&
            escape.findAll(inspected).none{it.groupValues[1].toInt(16)<128}
    }
    /** A single letter or ideograph can be a meaningful manually submitted
     * Public web query. Do not use this one-shot rule for provider watches. */
    internal fun publicWebQuery(term:String)=term==term.trim()&&publicDraft(term)&&
        (term.length>=2||term.singleOrNull()?.isLetterOrDigit()==true)

    internal fun watchable(term:String)=term==term.trim()&&term.length in 2..180&&publicDraft(term)

    internal data class Found(val title:String,val url:String,val source:String,
                             val thumbnail:String="",val filename:String="",val detail:String="",val kind:String="",
                             val referer:String="",val creators:List<String> = emptyList(),
                             val sources:List<String> = listOf(source),val videoEvidence:Boolean=false)
    private data class Reply(val results:List<Found>,val errors:List<String>,val searched:Int,
                             val hasMore:Boolean=results.isNotEmpty(),
                             val routePages:List<SearchRoutePage> = emptyList(),val totalHits:Int?=null,
                             val watch:SourceIndexDb.DiscoverySeed?=null)
    private fun preferences(a:Activity)=a.getSharedPreferences("asterion_unified_search",0)
    private fun previousQuery(a:Activity,mode:Int)=preferences(a).getString("query_"+mode,"").orEmpty()
        .trim().takeIf(::watchable).orEmpty()
    private fun stored(a:Activity,mode:Int):List<Found> = runCatching{
        val prefs=preferences(a)
        val array=JSONArray(prefs.getString("results_"+mode,"[]"))
        val persistedTerm=previousQuery(a,mode)
        if(persistedTerm.isBlank())return@runCatching emptyList<Found>()
        (0 until minOf(1200,array.length())).mapNotNull{i->
            val x=array.optJSONObject(i)?:return@mapNotNull null
            val url=x.optString("url")
            if(!SearchRanking.validUrl(url) && !url.startsWith("magnet:?"))return@mapNotNull null
            // Older versions saved unordered word-bag matches. Do not
            // resurrect those same unrelated videos after an app restart,
            // tab change or a SEARCH NEXT WEB PAGE accumulation.
            if(mode<=2 && persistedTerm.isNotBlank() &&
                !SearchExactness.mediaMatches(persistedTerm,x.optString("title")))
                return@mapNotNull null
            val hit=retainedResult(restoreResult(x),mode)?:return@mapNotNull null
            if(mode<=2&&!videoCandidate(hit))return@mapNotNull null
            hit
        }
    }.getOrDefault(emptyList())
    private data class LegacyPage(val reply:Reply,val rows:List<Found>,val added:Int,val cache:String,val positions:String)
    /** Fold and sanitize on the provider worker. Only the current request
     * may publish this cache and its matching page number on return. */
    private fun legacyPage(mode:Int,reply:Reply,previous:List<Found> = emptyList(),
                           cursor:SearchIndexCursor=SearchIndexCursor()):LegacyPage{
        if(Thread.currentThread().isInterrupted)throw InterruptedException()
        val keys=previous.mapTo(hashSetOf()){SearchRanking.discoveryKey(it.url)}
        val fresh=if(previous.isEmpty())reply.results else reply.results.filter{keys.add(SearchRanking.discoveryKey(it.url))}
        val results=previous+fresh
        val data=JSONArray()
        for(hit in results.takeLast(1200)){
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            retainedResult(hit,mode)?.let{data.put(storeResult(it))}
        }
        val positions=SearchIndexCursor.encode(cursor.after(reply.routePages))
        return LegacyPage(reply,results,fresh.size,data.toString(),positions.toString())
    }
    private fun save(a:Activity,mode:Int,term:String,page:Int,result:LegacyPage){
        require(watchable(term))
        preferences(a).edit().putString("results_"+mode,result.cache).putInt("index_page_"+mode,page)
            .putString("index_positions_"+mode,result.positions)
            .putString("query_"+mode,term).apply()
    }
    /** Saved discovery must preserve the same original resolver inputs after a restart. */
    internal fun storeResult(hit:Found):JSONObject = JSONObject().apply{
        put("title",hit.title);put("url",hit.url);put("source",hit.source)
        put("thumbnail",hit.thumbnail);put("filename",hit.filename);put("detail",hit.detail);put("kind",hit.kind)
        put("referer",hit.referer);put("creators",JSONArray(hit.creators))
        put("sources",JSONArray(hit.sources));put("video_evidence",hit.videoEvidence)
    }
    internal fun restoreResult(row:JSONObject):Found{
        val creators=row.optJSONArray("creators")
        val names=if(creators==null)emptyList() else (0 until minOf(creators.length(),100))
            .map{creators.optString(it)}.filter{it.isNotBlank()}.distinct()
        val source=row.optString("source")
        val evidence=row.optJSONArray("sources")
        val sources=if(evidence==null)listOf(source) else (0 until minOf(evidence.length(),100))
            .map{evidence.optString(it)}.filter{it.isNotBlank()}.distinct()
        return Found(row.optString("title"),row.optString("url"),source,
            row.optString("thumbnail"),row.optString("filename"),row.optString("detail"),
            row.optString("kind"),row.optString("referer"),names,sources,row.optBoolean("video_evidence"))
    }
    private fun videoCandidate(hit:Found):Boolean = !RegistrationMedia.pictureResult(hit.url,hit.kind,hit.referer)&&(
        PeerTubeResultPolicy.isVideoWatch(hit.url)&&hit.source=="PeerTube" ||
            SearchRanking.videoDiscoveryCandidate(RankedHit(hit.title,hit.url,hit.source,
                hit.detail,thumbnail=hit.thumbnail,videoEvidence=hit.videoEvidence)))

    private fun peertube(context:Context,term:String,page:Int):List<Found> {
        val json=KeywordSources.peerTubePage(context,term,page).getJSONArray("data")
        return (0 until minOf(json.length(),30)).mapNotNull{i->
            val hit=json.optJSONObject(i)?:return@mapNotNull null
            val link=hit.optString("url")
            if(!PeerTubeResultPolicy.isVideoWatch(link))return@mapNotNull null
            Found(hit.optString("name"),link,"PeerTube",hit.optString("thumbnailUrl"),
                videoEvidence=true)
        }
    }
    private fun search(context:Context,term:String,mode:Int,indexPage:Int=0,pagedCatalog:Boolean=false,
        saveManualHistory:Boolean=true,externalOnly:Boolean=false,session:String?=null,
        engine:NexusPublicSearchJournal.Engine?=null,cursor:SearchIndexCursor=engine?.cursor?:SearchIndexCursor(),
        onFound:((List<Found>)->Unit)?=null):Reply {
        require(watchable(term)) { "Use 2–180 characters of search text. Open a link separately in Add a link." }
        val ctx=context.applicationContext
        if(mode==COMICS){
            val titles=MangaDexChapters.searchTitles(term,indexPage)
            return Reply(titles.titles.map{Found(it.title,it.url,"MangaDex",it.cover,
                detail=it.creators.joinToString(", "),kind="comic_series",creators=it.creators)},
                emptyList(),1,titles.hasMore)
        }
        if(mode==MODELS){
            fun model(it:OpenWebModelSearch.Candidate)=Found(it.title,it.url,it.host,it.thumbnail.orEmpty(),
                CatalogDiscovery.safeFilename(it.title,it.format),it.format.uppercase(java.util.Locale.ROOT),
                "model",it.referer.orEmpty(),sources=it.sources.ifEmpty{listOf(it.host)})
            val models=OpenWebModelSearch.findPage(term,indexPage){hits->onFound?.invoke(hits.map(::model))}
            val results=models.candidates.map(::model)
            return Reply(results,models.errors,models.successful,
                models.routePages.any{it.paged&&it.count>0},models.routePages)
        }
        if(mode>=3){
            val catalog=if(pagedCatalog)CatalogDiscovery.searchPage(term,mode==3,indexPage,session,engine)
                else CatalogDiscovery.search(term,mode==3)
            val results=if(mode==3)catalog.hits.filter{
                (it.kind==CatalogKind.TORRENT || it.kind==CatalogKind.GAME_ARCHIVE ||
                    it.kind==CatalogKind.APK) && !GameTorrentPolicy.clearlyNonGameTitle(it.title)
            }else catalog.hits.filter{it.kind==CatalogKind.EPUB}
            return Reply(results.map{Found(it.title,it.url,it.source,it.coverUrl,
                it.filename,it.details,it.kind.name.lowercase(java.util.Locale.ROOT))},catalog.failures,catalog.successful,
                catalog.hasMore,catalog.routePages,catalog.totalHits)
        }
        val areas=when(mode){
            1->listOf(VideoSearchArea.PORN)
            2->listOf(VideoSearchArea.HENTAI)
            // All videos includes independent general internet results.
            // Adult/Hentai enrich but never gate the web-index search.
            else->listOf(VideoSearchArea.GENERAL,
                VideoSearchArea.PORN,VideoSearchArea.HENTAI)
        }
        val errors=ArrayList<String>();val items=ArrayList<RankedHit>()
        val routePages=ArrayList<SearchRoutePage>()
        var checked=0
        // PeerTube is a separate general-web source. Never add its possible
        // 18-second socket wait AFTER the main 32-second search deadline.
        val sharedDeadline=System.nanoTime()+
            java.util.concurrent.TimeUnit.SECONDS.toNanos(32)
        val workers=java.util.concurrent.Executors.newFixedThreadPool(
            areas.size+if(mode==0)1 else 0)
        var peerFuture:java.util.concurrent.Future<List<Found>>?=null
        var peerResults:List<Found> = emptyList()
        var peerCompleted=0
        try{
            if(mode==0)
                peerFuture=workers.submit(java.util.concurrent.Callable{
                    peertube(ctx,term,indexPage)
                })
            val completion=java.util.concurrent.ExecutorCompletionService<
                Triple<VideoSearchArea,SearchOutcome?,String?>>(workers)
            for(area in areas)completion.submit(java.util.concurrent.Callable{
                runCatching{KeywordSources.searchDetailed(ctx,term,area,indexPage,externalOnly,cursor){partial->
                    val rows=partial.map{Found(it.title,it.url,it.source,it.thumbnail.orEmpty(),"",it.description,
                        sources=it.sources,videoEvidence=it.videoEvidence)}
                        .filter{videoCandidate(it)&&SearchExactness.mediaMatches(term,it.title)&&
                            IndexedMediaQuality.visibleVideoTitle(it.title,it.url,it.videoEvidence)}
                    if(rows.isNotEmpty())onFound?.invoke(rows)
                }}
                    .fold({Triple(area,it,null)},{
                        Triple(area,null,(it.message?:it.javaClass.simpleName).take(130))
                    })
            })
            // One overall 35s budget for combined category search. Waiting
            // 35s per future in order could stall All for 70 seconds and
            // discard the fast category when another provider was blocked.
            var finished=0
            while(finished<areas.size){
                val remaining=sharedDeadline-System.nanoTime()
                if(remaining<=0L)break
                val ready=completion.poll(remaining,
                    java.util.concurrent.TimeUnit.NANOSECONDS)?:break
                finished++
                val (area,outcome,error)=ready.get()
                if(outcome!=null){
                    items+=outcome.hits
                    errors+=outcome.failures
                    checked+=outcome.successful
                    routePages+=outcome.routePages
                }
                if(error!=null)errors+=area.name+": "+error
            }
            if(finished<areas.size)
                errors+=(areas.size-finished).toString()+
                    " search categories exceeded the combined deadline"
            peerFuture?.let{future->
                val remaining=(sharedDeadline-System.nanoTime())
                    .coerceAtLeast(0L)
                try{
                    peerResults=future.get(remaining,
                        java.util.concurrent.TimeUnit.NANOSECONDS)
                    peerCompleted=1
                    routePages+=SearchRoutePage.observed("PeerTube",true,peerResults.map{it.url})
                }catch(ex:java.util.concurrent.TimeoutException){
                    errors+="PeerTube exceeded the shared web deadline"
                }catch(ex:Exception){
                    // An inaccessible peer index is an unavailable source,
                    // not a successful empty search or completed route.
                    val cause=(ex as? java.util.concurrent.ExecutionException)
                        ?.cause?:ex
                    errors+="PeerTube: "+(cause.message?:cause.javaClass.simpleName)
                        .take(130)
                }
            }
        }finally{
            workers.shutdownNow()
        }
        val ranked=SearchRanking.deduplicateDiscovery(term,items).map{
            Found(it.title,it.url,it.source,it.thumbnail.orEmpty(),"",it.description,
                sources=it.sources,videoEvidence=it.videoEvidence)
        }
        val all=ranked+peerResults
        // Names are ordered identities: "Bella Alice" must not include
        // "Barbara Bella and Alice Marshall" merely because both tokens
        // appeared in unrelated parts of a title. Descriptive torrent/game
        // searches keep their existing broader word matching elsewhere.
        val unique=linkedMapOf<String,Found>()
        all.filter{
            videoCandidate(it) && SearchExactness.mediaMatches(term,it.title) &&
                IndexedMediaQuality.visibleVideoTitle(it.title,it.url,it.videoEvidence)
        }.forEach{hit->
            val key=SearchRanking.discoveryKey(hit.url)
            val previous=unique[key]
            unique[key]=if(previous==null)hit else previous.copy(
                thumbnail=previous.thumbnail.ifBlank{hit.thumbnail},
                creators=(previous.creators+hit.creators).distinct(),
                sources=(previous.sources+hit.sources+previous.source+hit.source).distinct(),
                videoEvidence=previous.videoEvidence||hit.videoEvidence)
        }
        val ordered=unique.values.sortedWith(compareByDescending<Found>{
            SearchExactness.matchesPhrase(term,it.title)
        }.thenByDescending{SearchRanking.relevance(term,it.title,it.detail)})
        if(indexPage==0&&saveManualHistory)SearchResultsDb(ctx).use{db->
            db.save("SEARCH:"+mode+":"+term,items.filter(SearchRanking::videoDiscoveryCandidate)
                .filter{SearchExactness.mediaMatches(term,it.title)&&stablePublicLink(it.url)&&
                    publicText(it.title)&&publicLabel(it.source)}
                .map{it.copy(thumbnail=it.thumbnail?.takeIf(::stablePublicLink))})
        }
        return Reply(ordered,errors,checked+peerCompleted,
            routePages.any{it.paged&&(it.count>0||it.index?.next!=null)},routePages)
    }
    private val publicDiscoveryBusy=java.util.concurrent.atomic.AtomicBoolean(false)
    internal fun modeArea(mode:Int)=when(mode){
        0->"VIDEOS";1->"ADULT";2->"HENTAI";3->"GAMES";4->"BOOKS";COMICS->"COMICS";MODELS->"ASSETS"
        else->error("Unsupported public category")
    }

    private fun externalResults(context:Context,answer:Reply):Reply{
        val hosts=NexusSourceScope.registeredHosts(context)
        return answer.copy(results=answer.results.filterNot{
            NexusSourceScope.covered(hosts,it.url,it.referer)
        })
    }

    internal fun stablePublicLink(url:String)=SourceIndexParser.safe(url)&&
        com.azrael.galleryflow.GalleryListing.retainable(url)&&publicText(url.substringAfter('?',""))

    private fun publicLabel(value:String)=publicText(value)||stablePublicLink(value)

    // Keep an exact public magnet or leave it in the transient result only.
    // Never strip a private tracker token and silently substitute a new route.
    private fun publicMagnet(url:String):Boolean{
        if(!url.startsWith("magnet:?xt=urn:btih:",true)||CloudTorrentPolicy.infoHash(url)==null)return false
        return url.substringAfter('?').split('&').all{pair->
            val value=runCatching{java.net.URLDecoder.decode(pair.substringAfter('=',""),"UTF-8")}
                .getOrNull()?:return@all false
            when(pair.substringBefore('=').lowercase(java.util.Locale.ROOT)){
                "xt"->value.count{it==':'}==2 // exactly one BTIH, verified above
                "dn"->publicText(value)
                "xl"->value.toLongOrNull()?.let{it>0L}==true
                "tr"->{
                    val tracker=runCatching{java.net.URI(value)}.getOrNull()?:return@all false
                    tracker.scheme in setOf("https","http","udp")&&!tracker.host.isNullOrBlank()&&
                        tracker.userInfo==null&&tracker.rawQuery==null&&tracker.rawFragment==null&&
                        tracker.rawPath.orEmpty() in setOf("","/","/announce","/announce/","/announce.php")
                }
                else->false
            }
        }
    }

    internal fun retainedResult(hit:Found,mode:Int):Found?{
        val url=hit.url
        if(mode<=2&&RegistrationMedia.pictureResult(url,hit.kind,hit.referer))return null
        if(!stablePublicLink(url)&&!(mode==3&&publicMagnet(url)))return null
        if(hit.title.isBlank()||!publicText(hit.title)||!publicText(hit.filename)||!publicLabel(hit.source)||
            ProviderRetirement.isRetired(url)||ProviderRetirement.isRetired(hit.referer)||
            hit.referer.isNotEmpty()&&!stablePublicLink(hit.referer))return null
        return hit.copy(thumbnail=hit.thumbnail.takeIf(::stablePublicLink).orEmpty(),
            detail=hit.detail.takeIf(::publicText).orEmpty(),creators=hit.creators.filter(::publicText),
            sources=hit.sources.filter(::publicLabel))
    }

    /** A temporary original can be selected in the live result, but cannot be
     * kept in the durable public catalogue or become a different selection on reopen. */
    internal fun savedMatch(hit:Found,term:String,mode:Int,now:Long):IndexedItem?{
        val kept=retainedResult(hit,mode)?:return null
        val referer=kept.referer.takeIf{it.isNotEmpty()}
        return IndexedItem(kept.url,kept.title.take(220),kept.thumbnail.takeIf{it.isNotEmpty()},
            referer?:kept.url,modeArea(mode),kept.kind.ifBlank{"video"},now,false,
            kept.filename.takeIf{it.isNotBlank()},referer,kept.source,term,kept.creators)
    }

    private fun saveDiscovery(context:Context,term:String,mode:Int,answer:Reply):Int{
        val now=System.currentTimeMillis()
        val items=answer.results.mapNotNull{savedMatch(it,term,mode,now)}.distinctBy{it.url}
        return SourceIndexDb(context).use{
            if(answer.watch==null)it.upsertDiscovery(items) else it.upsertDiscovery(items,answer.watch)
        }
    }

    /** Continue explicitly WATCHED external topics in the existing source job.
     * Private library contents, ratings, inferred character names and local
     * Core terms are not disclosed to public providers. No result here
     * submits an acquisition or claims that the original is available. */
    internal fun refreshPublicDiscovery(context:Context,area:String,force:Boolean,
        selected:SourceIndexDb.DiscoverySeed?=null,stop:()->Boolean):Pair<Int,Int>{
        if(!AppPower.enabled(context)||stop()||!publicDiscoveryBusy.compareAndSet(false,true))return 0 to 0
        try{
            val modes=when(area){
                "ALL"->(0..MODELS).toList()
                "VIDEOS"->listOf(0,1,2)
                "ADULT"->listOf(1);"HENTAI"->listOf(2)
                "GAMES"->listOf(3);"BOOKS"->listOf(4);"COMICS"->listOf(COMICS);"ASSETS"->listOf(MODELS)
                else->emptyList()
            }
            // A manual check of one watch is not authority to run unrelated
            // watches, even in the same category, or a replacement consent.
            val seeds=SourceIndexDb(context).use{db->
                if(selected==null)db.dueDiscoverySeeds(modes,if(force)2 else 1,force)
                else listOfNotNull(db.currentWatch(selected)?.takeIf{
                    force&&it.mode in modes&&it.checked<=System.currentTimeMillis()-60_000L
                })
            }
            var checked=0;var failed=0
            for(seed in seeds){
                if(stop()||Thread.currentThread().isInterrupted||!AppPower.enabled(context))break
                try{
                    if(!watchable(seed.term)||!SourceIndexDb(context).use{it.stillWatching(seed)})continue
                    val answer=(if(seed.externalOnly)
                        externalResults(context,search(context,seed.term,seed.mode,saveManualHistory=false,externalOnly=true))
                    else search(context,seed.term,seed.mode,saveManualHistory=false,externalOnly=false)).copy(watch=seed)
                    if(stop()||Thread.currentThread().isInterrupted||!AppPower.enabled(context))break
                    if(!SourceIndexDb(context).use{it.stillWatching(seed)})continue
                    saveDiscovery(context,seed.term,seed.mode,answer)
                    val success=answer.searched>0&&answer.errors.isEmpty()
                    SourceIndexDb(context).use{it.finishDiscoverySeed(seed,success)}
                    if(success)checked++ else failed++
                }catch(interrupted:InterruptedException){
                    Thread.currentThread().interrupt();break
                }catch(error:Exception){
                    if(stop()||Thread.currentThread().isInterrupted)break
                    SourceIndexDb(context).use{it.finishDiscoverySeed(seed,false)}
                    failed++
                }
            }
            return checked to failed
        }finally{publicDiscoveryBusy.set(false)}
    }
    /** An explicit search is one-shot. Its local page receipts may be
     * reopened or retried but are not scheduled watches. Do not remove live
     * items merely because part of their publisher has been indexed. */
    @JvmStatic
    fun searchForNexus(a:Activity,term:String,mode:Int,page:Int=0,session:String?=null):JSONObject =
        searchForNexusProgress(a,term,mode,page,session,null)

    internal fun searchForNexusProgress(a:Activity,term:String,mode:Int,page:Int,session:String?,
                                        onPartial:((JSONArray)->Unit)?):JSONObject {
        val requested=term.trim()
        require(requested.length in 2..180) { "Search query must contain 2–180 characters" }
        require(mode in 0..MODELS && page >= 0) { "Unsupported source search mode/page" }
        fun encode(results:List<Found>):JSONArray{
        val rows=JSONArray()
        for(hit in results){
            if(ProviderRetirement.isRetired(hit.url)||ProviderRetirement.isRetired(hit.referer))continue
            rows.put(JSONObject().put("title",hit.title)
                .put("url",hit.url).put("source",hit.source)
                .put("thumbnail",hit.thumbnail).put("filename",hit.filename)
                .put("detail",hit.detail).put("kind",hit.kind)
                .put("referer",hit.referer).put("creators",JSONArray(hit.creators))
                .put("sources",JSONArray(hit.sources)))
        }
        return rows
        }
        fun execute(engine:NexusPublicSearchJournal.Engine?):JSONObject{
        // A public query can use both independent web indexes and the
        // owner's approved registered providers; it never includes private
        // Library text. Results are delivered as individual routes finish.
        val answer=search(a,requested,mode,page,pagedCatalog=true,saveManualHistory=false,
            externalOnly=false,session=session,engine=engine,onFound={partial->
                if(!Thread.currentThread().isInterrupted)onPartial?.invoke(encode(partial))
            })
        if(Thread.currentThread().isInterrupted)throw InterruptedException("Public search stopped")
        val rows=encode(answer.results)
        val errors=JSONArray()
        for(error in answer.errors)errors.put(error)
        return JSONObject().put("query",requested)
            .put("mode",mode).put("page",page)
            .put("items",rows).put("errors",errors)
            .put("searched",answer.searched)
            .put("has_more",answer.hasMore)
            .put(SearchIndexCursor.FIELD,SearchIndexCursor.encode(
                (engine?.cursor?:SearchIndexCursor()).after(answer.routePages)))
            .put("route_pages",JSONArray(answer.routePages.map{route->
                JSONObject().put("id",route.id).put("label",route.label).put("paged",route.paged)
                    .put("count",route.count).put("fingerprint",route.fingerprint)
            }))
            .put("provenance","public_provider_index").also{result->answer.totalHits?.let{result.put("total_hits",it)}}
        }
        return if(session==null)execute(null) else NexusPublicSearchJournal.request(a.applicationContext,session,requested,mode,page){engine->execute(engine)}
    }

    fun render(a:Activity,p:LinearLayout,refresh:()->Unit,
               addSource:()->Unit={}){
        p.addView(ui.text(a,"Search",23f,ui.white,true),ui.lp(a,14))
        p.addView(ui.text(a,
            "Searches the public indexed web, including sites not configured "+
                "as providers. Search hits are candidates, not verified originals.",
            12f,ui.secondary),ui.lp(a,4))

        val prefs=preferences(a)
        var selected=prefs.getInt("mode",0).coerceIn(0,modes.lastIndex)
        val picker=Spinner(a)
        picker.adapter=ArrayAdapter(a,android.R.layout.simple_spinner_dropdown_item,modes)
        picker.setSelection(selected)
        p.addView(picker,ui.lp(a,9))
        val box=ui.card(a)
        val field=CreatorNames.input(a,
            "Title, artist, creator URL, or site URL","ALL")
        field.isSaveEnabled=false
        field.setText(previousQuery(a,selected))
        box.addView(field,ui.lp(a,0))
        val status=ui.text(a,"",12f,ui.secondary)
        val results=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
        val siteFilters=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
        val liveFilter=mutableMapOf<Int,String>()
        val searchVersion=java.util.concurrent.atomic.AtomicLong()
        var searchWorker:Thread?=null
        fun invalidateSearch():Long {
            val version=searchVersion.incrementAndGet()
            searchWorker?.interrupt()
            searchWorker=null
            return version
        }
        val cancelSearch=ui.action(a,"STOP SEARCH",false){
            invalidateSearch()
            status.text="Search stopped · previous results retained"
        }.apply{visibility=android.view.View.GONE}
        results.addOnAttachStateChangeListener(object:android.view.View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(v:android.view.View){}
            override fun onViewDetachedFromWindow(v:android.view.View){
                invalidateSearch()
                cancelSearch.visibility=android.view.View.GONE
            }
        })
        fun draw(found:List<Found>){
            results.removeAllViews()
            siteFilters.removeAllViews()
            val available=listOf("ALL")+found.map{it.source}.distinct().sorted()
            val requested=liveFilter[selected]?:prefs.getString("site_filter_"+selected,"ALL").orEmpty()
                .takeIf(::publicLabel).orEmpty()
            val chosen=if(requested in available)requested else "ALL"
            if(available.size>2){
                for(name in available){
                    val chip=ui.chip(a,if(name=="ALL")"All sites" else name.take(22),
                        chosen==name){
                        liveFilter[selected]=name
                        if(publicLabel(name))prefs.edit().putString("site_filter_"+selected,name).apply()
                        draw(found)
                    }
                    siteFilters.addView(chip,LinearLayout.LayoutParams(-2,-2).apply{
                        rightMargin=ui.px(a,6)
                    })
                }
            }
            val matching=found.filter{
                (chosen=="ALL" || it.source==chosen) &&
                    (if(selected<=2)IndexedMediaQuality.visibleVideoTitle(it.title,it.url,it.videoEvidence)
                     else !IndexedMediaQuality.navigationTitle(it.title))
            }
            // Mixed discovery is not a single website's gallery.
            // Round-robin actual independent publishers and keep original
            // provider identity. Never invent a result to fill empty sites.
            val bySource=matching.groupBy{it.source}.values.map{it.iterator()}
            val filtered=ArrayList<Found>()
            val visibleLimit=prefs.getInt("visible_result_count_"+selected,75)
                .coerceAtLeast(25)
            while(filtered.size<visibleLimit){
                var advanced=false
                for(cursor in bySource){
                    if(cursor.hasNext() && filtered.size<visibleLimit){
                        filtered+=cursor.next()
                        advanced=true
                    }
                }
                if(!advanced)break
            }
            fun saveHit(hit:Found){
                when(selected){
                    3->ResourceDownloads.route(a,hit.url,"Games")
                    4->ResourceDownloads.downloadFile(a,hit.url,"Books",
                        hit.filename.ifBlank{
                            CatalogDiscovery.safeFilename(hit.title,"epub")
                        })
                    else->{
                        // A HentaiHaven /watch/<series> landing page is NOT
                        // a file. Show its publisher's actual episode list,
                        // rather than queuing a doomed series HTML response.
                        if(com.asterion.videoflow.HentaiHavenEpisodeSource
                                .isSeries(hit.url)){
                            SelectedVideoRouter.request(a,hit.url,hit.title,"HENTAI")
                        }else{
                            val added=VideoDb(a).use{
                                it.addVideo(hit.url,hit.title,origin="user")
                            }
                            if(added)VideoEngine.launch(a,false)
                            Toast.makeText(a,
                                if(added)"Resolving selected original in Downloads"
                                else "Already in Downloads · check its status",
                                Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            // Previously all sources lacking pre-indexed thumbnail URLs
            // were relegated to text rows: the exact selected-page publisher
            // poster resolver was NEVER invoked. This made video search look
            // like empty placeholders even for pages publishing real OG art.
            // Attempt a bounded set of exact-page posters asynchronously;
            // keep the remainder available as text, without inventing art
            // or loading hundreds of player pages at once.
            val indexed=filtered.filter{SearchRanking.validUrl(it.thumbnail)}
            val missing=filtered.filterNot{SearchRanking.validUrl(it.thumbnail)}
            val withPreviews=(indexed+missing.take(30))
                .distinctBy{SearchRanking.discoveryKey(it.url)}
            val withoutPreviews=missing.drop(30)
            // Result ownership is explicit. Never mix random thumbnails from
            // unrelated websites into a single apparently continuous gallery.
            val grouped=withPreviews.groupBy{
                it.source.removePrefix("Aloha · ").trim()
            }.toSortedMap()
            for((provider,media) in grouped){
                results.addView(ui.text(a,provider+" · "+media.size+" results",
                    14f,ui.white,true),ui.lp(a,9))
            for(chunk in media.chunked(2)){
                val row=ui.row(a).apply{gravity=android.view.Gravity.TOP}
                for(hit in chunk){
                    val tile=ui.card(a,7).apply{
                        background=ui.touch(a,ui.surface,14)
                        isClickable=true
                        isFocusable=true
                        contentDescription="Download "+hit.title
                        setOnClickListener{saveHit(hit)}
                    }
                    val preview=ImageView(a).apply{
                        scaleType=ImageView.ScaleType.CENTER_CROP
                        contentDescription="Preview for "+hit.title
                    }
                    tile.addView(preview,LinearLayout.LayoutParams(
                        -1,ui.px(a,170)))
                    VideoSearchPreviews.display(a,preview,hit.thumbnail,hit.url)
                    tile.addView(ui.text(a,hit.title.take(100),12f,ui.white,true)
                        .apply{
                            maxLines=2
                            ellipsize=android.text.TextUtils.TruncateAt.END
                        },ui.lp(a,7))
                    tile.addView(ui.text(a,hit.source.take(42),
                        11f,ui.secondary).apply{maxLines=1},ui.lp(a,4))
                    row.addView(tile,LinearLayout.LayoutParams(0,-2,1f)
                        .apply{rightMargin=ui.px(a,7)})
                }
                if(chunk.size==1)row.addView(android.view.View(a),
                    LinearLayout.LayoutParams(0,1,1f))
                results.addView(row,ui.lp(a,7))
            }
            }
            // No fake globe/card thumbnails: clearly identify unpreviewed
            // candidates as text-only results with a separate file action.
            // Unpreviewed genuine publisher links are useful results too.
            // Previously they were hidden by default, leaving the impression
            // that every result came from the one site with thumbnail URLs.
            val showTextOnly=prefs.getBoolean("show_text_results_"+selected,true)
            if(withoutPreviews.isNotEmpty()){
                results.addView(ui.action(a,
                    if(showTextOnly)"HIDE UNPREVIEWED RESULTS" else
                    "SHOW "+withoutPreviews.size+" UNPREVIEWED FILES",false){
                    prefs.edit().putBoolean("show_text_results_"+selected,
                        !showTextOnly).apply()
                    draw(found)
                },ui.lp(a,8))
            }
            if(showTextOnly)for(hit in withoutPreviews){
                val row=ui.row(a).apply{
                    background=ui.touch(a,ui.surface,13)
                    setPadding(ui.px(a,10),ui.px(a,10),
                        ui.px(a,10),ui.px(a,10))
                }
                // A search index lacking a poster is not proof the
                // SELECTED publisher page lacks one. Recover only that
                // page's genuine og:image/video[poster] asynchronously,
                // without mixing images from another search hit.
                if(com.asterion.videoflow.VideoSiteProfiles.isVideoPage(hit.url)){
                    val poster=ImageView(a).apply{
                        scaleType=ImageView.ScaleType.CENTER_CROP
                        contentDescription="Publisher poster for "+hit.title
                    }
                    row.addView(poster,LinearLayout.LayoutParams(
                        ui.px(a,82),ui.px(a,82)).apply{
                            rightMargin=ui.px(a,8)
                        })
                    VideoSearchPreviews.display(a,poster,null,hit.url)
                }
                val content=LinearLayout(a).apply{
                    orientation=LinearLayout.VERTICAL
                }
                content.addView(ui.text(a,hit.title.take(110),13f,ui.white,true)
                    .apply{
                        maxLines=2
                        ellipsize=android.text.TextUtils.TruncateAt.END
                    })
                content.addView(ui.text(a,
                    hit.source.removePrefix("Aloha · ").take(45)+
                        " · Publisher poster checked only on selected page",
                    11f,ui.secondary),ui.lp(a,3))
                row.addView(content,LinearLayout.LayoutParams(0,-2,1f))
                row.addView(ui.action(a,"DOWNLOAD",false){saveHit(hit)},
                    LinearLayout.LayoutParams(-2,-2).apply{
                        leftMargin=ui.px(a,8)
                    })
                results.addView(row,ui.lp(a,6))
            }
            if(filtered.size<matching.size) {
                results.addView(ui.action(a,
                    "SHOW MORE RESULTS · "+(matching.size-filtered.size)+" REMAINING",false){
                    prefs.edit().putInt("visible_result_count_"+selected,
                        visibleLimit+50).apply()
                    draw(found)
                },ui.lp(a,9))
            }
            if(selected<=2 && previousQuery(a,selected).isNotBlank()){
                val displayedTerm=previousQuery(a,selected)
                val displayedPage=prefs.getInt("index_page_"+selected,0)
                val positions=prefs.getString("index_positions_"+selected,null)
                // A display-only SHOW MORE button reuses the SAME 50 index
                // hits. This runs an actual second internet search with Bing
                // and DuckDuckGo page offsets, and appends unique publisher
                // pages without requiring any configured provider.
                results.addView(ui.action(a,"SEARCH NEXT WEB PAGE",false){
                    val requestedMode=selected
                    val requestedTerm=previousQuery(a,requestedMode)
                    if(requestedTerm!=displayedTerm||prefs.getInt("index_page_"+requestedMode,0)!=displayedPage||
                        prefs.getString("index_positions_"+requestedMode,null)!=positions){
                        status.text="Search changed. Open the latest results before continuing."
                        return@action
                    }
                    val nextPage=displayedPage.coerceAtLeast(0)+1
                    val version=invalidateSearch()
                    status.text="Searching more of the internet · page "+
                        (nextPage+1)+" (original results preserved)"
                    cancelSearch.visibility=android.view.View.VISIBLE
                    searchWorker=thread(name="asterion-web-search-next-page"){
                        val answer=runCatching{
                            val cursor=SearchIndexCursor(SearchIndexCursor.decode(positions?.let{JSONObject(it)}))
                            val answer=search(a,requestedTerm,requestedMode,nextPage,cursor=cursor)
                            legacyPage(requestedMode,answer,found,cursor)
                        }
                        a.runOnUiThread{
                            if(a.isFinishing || a.isDestroyed ||
                                searchVersion.get()!=version)return@runOnUiThread
                            cancelSearch.visibility=android.view.View.GONE
                            answer.onSuccess{batch->
                                val reply=batch.reply
                                if(reply.searched==0 && reply.results.isEmpty()){
                                    status.text=if(reply.errors.isNotEmpty())"Search routes unavailable · same page can be retried"
                                        else "No additional verified search pages"
                                    return@onSuccess
                                }
                                save(a,requestedMode,requestedTerm,nextPage,batch)
                                if(selected==requestedMode)draw(batch.rows)
                                status.text=batch.added.toString()+
                                    " new results from web page "+(nextPage+1)+
                                    " · "+batch.rows.size+" in this search"+
                                    if(reply.errors.isEmpty())"" else
                                        " · "+reply.errors.size+
                                        " index routes unavailable"
                            }.onFailure{
                                status.text="Internet paging failed: "+
                                    it.message.orEmpty().take(160)
                            }
                        }
                    }
                },ui.lp(a,9))
            }
            if(filtered.isEmpty())
                results.addView(ui.text(a,
                    "No matching pages found in this search. Try a different title.",
                    13f,ui.secondary),ui.lp(a,13))
        }
        picker.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
            override fun onNothingSelected(parent:android.widget.AdapterView<*>?){}
            override fun onItemSelected(parent:android.widget.AdapterView<*>?,v:android.view.View?,index:Int,id:Long){
                if(selected==index)return
                invalidateSearch()
                cancelSearch.visibility=android.view.View.GONE
                selected=index;prefs.edit().putInt("mode",index).apply()
                field.setText(previousQuery(a,index))
                draw(stored(a,index))
                status.text=""
            }
        }
        val submit=ui.action(a,"SEARCH",true){
            val term=field.text.toString().trim()
            if(SearchRanking.validUrl(term) ||
                term.startsWith("magnet:?xt=urn:",true)){
                invalidateSearch()
                cancelSearch.visibility=android.view.View.GONE
                AsterionSmartAdd.enrollFromSearch(a,term,status){}
                return@action
            }
            val selectedAtStart=selected
            if(!watchable(term)){status.text="Use search text only. Open a link separately in Add a link.";return@action}
            val version=invalidateSearch()
            status.text="Searching "+modes[selectedAtStart]+
                " · previous results remain visible"
            cancelSearch.visibility=android.view.View.VISIBLE
            searchWorker=thread(name="asterion-federated-search"){
                val found=runCatching{
                    val answer=search(a,term,selectedAtStart)
                    if(searchVersion.get()!=version||Thread.currentThread().isInterrupted)throw InterruptedException()
                    runCatching{
                        saveDiscovery(a.applicationContext,term,selectedAtStart,answer)
                    }.onFailure{android.util.Log.w("NexusDiscovery","Public search could not be indexed")}
                    legacyPage(selectedAtStart,answer)
                }
                a.runOnUiThread{
                    if(a.isFinishing||a.isDestroyed ||
                        searchVersion.get()!=version)return@runOnUiThread
                    cancelSearch.visibility=android.view.View.GONE
                    found.onSuccess{batch->
                        val reply=batch.reply
                        if(reply.searched==0 && reply.errors.isNotEmpty() && reply.results.isEmpty()){
                            status.text="Search routes unavailable · previous results retained"
                            return@onSuccess
                        }
                        save(a,selectedAtStart,term,0,batch)
                        if(selected!=selectedAtStart)return@onSuccess
                        draw(reply.results)
                        status.text=reply.results.size.toString()+" matching web results · "+
                            reply.searched+" completed search routes"+
                            if(reply.errors.isEmpty())"" else
                                "\nUnavailable sources ("+reply.errors.size+"): "+
                                    reply.errors.take(3).joinToString("; ")
                                        .take(350)
                    }.onFailure{status.text=it.message?:"Search failed"}
                }
            }
        }
        field.addTextChangedListener(object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){
                submit.text=if(SearchRanking.validUrl(s.toString()) ||
                    s.toString().startsWith("magnet:?xt=urn:",true))
                    "ADD SOURCE" else "SEARCH"
            }
            override fun afterTextChanged(s:android.text.Editable?){}
        })
        box.addView(submit,ui.lp(a,8))
        box.addView(cancelSearch,ui.lp(a,4))
        box.addView(status,ui.lp(a,7))
        p.addView(box,ui.lp(a,9))
        p.addView(HorizontalScrollView(a).apply{
            isHorizontalScrollBarEnabled=false
            addView(siteFilters)
        },ui.lp(a,8))
        p.addView(results,ui.lp(a,9))
        draw(stored(a,selected))
    }
}

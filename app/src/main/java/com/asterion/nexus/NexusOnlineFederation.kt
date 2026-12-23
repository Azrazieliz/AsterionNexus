package com.asterion.nexus

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.azrael.pixivdumpsync.AsterionSearchHub
import com.azrael.pixivdumpsync.NexusPublicSearchJournal
import com.azrael.pixivdumpsync.RegistrationMedia
import com.azrael.pixivdumpsync.SearchPageCoverage
import com.azrael.pixivdumpsync.SearchIndexCursor
import com.azrael.pixivdumpsync.SearchRanking
import com.azrael.pixivdumpsync.SearchRoutePage
import com.azrael.pixivdumpsync.SourceIndex
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

/** All content uses the actual existing independent public search adapters.
 * Registered website catalogue matches are local evidence, never sent to
 * a publisher as a private source list, note, or account credential. */
internal object NexusOnlineFederationPolicy{
    const val ALL=7
    fun modes(mode:Int):List<Int>{
        require(mode in 0..ALL)
        return if(mode==ALL)listOf(0,3,4,AsterionSearchHub.COMICS,AsterionSearchHub.MODELS)else listOf(mode)
    }
    fun label(mode:Int)=when(mode){
        0->"Videos";1->"Porn";2->"Animation videos";3->"Games";4->"Books"
        AsterionSearchHub.COMICS->"Comics";AsterionSearchHub.MODELS->"3D assets";else->"All content"
    }
    fun area(mode:Int)=when(mode){
        1->"ADULT";2->"HENTAI";3->"GAMES";4->"BOOKS"
        AsterionSearchHub.COMICS->"COMICS";AsterionSearchHub.MODELS->"ASSETS";else->"VIDEOS"
    }
    fun retainedModules(mode:Int):Set<String>?=when(mode){
        ALL->null
        0->setOf("VIDEOS","ADULT","HENTAI")
        AsterionSearchHub.MODELS->setOf("ASSETS","KOIKATSU","STUDIO","LIVE2D","ANIMATION","MODS")
        else->setOf(area(mode))
    }
    fun accepts(mode:Int,area:String):Boolean=retainedModules(mode)?.contains(area)?:true

    // A formerly missing earlier route may prove that an opaque latest page
    // repeated. Books report global provider cursors and games a snapshot
    // size; an older comic page alone cannot advance the newest page.
    fun hasMore(mode:Int,page:Int,last:Int,previous:Boolean,result:JSONObject,
                pages:Map<Int,List<SearchRoutePage>>):Boolean=when{
        mode<=2||mode==AsterionSearchHub.MODELS->SearchPageCoverage.hasMore(pages,last)
        mode==3&&result.has("total_hits")->(last+1L)*30L<result.getInt("total_hits")
        mode==4||last==page->result.optBoolean("has_more")
        else->previous
    }

    fun nextPage(previous:Int,requested:Int,successful:Boolean):Int{
        require(requested>=0&&previous>=-1)
        return if(successful)maxOf(previous,requested)else previous
    }
    // Only completed successful empty categories disappear from the default
    // result view. Failed, stopped, incomplete, and explicitly selected
    // categories keep their recovery actions and never masquerade as empty.
    internal fun showInOverview(matches:Int,busy:Boolean,more:Boolean,
        stopped:Boolean,problem:Boolean,ready:Boolean):Boolean =
        matches>0||busy||more||stopped||problem||!ready

    // Stopping local receipt replay is not a failed online request. Restore
    // the local journal first, never initiate a provider search on retry.
    fun needsReceiptRetry(restored:Boolean,busy:Boolean,stopped:Boolean,error:String):Boolean =
        !restored&&!busy&&(stopped||error.isNotBlank())

    fun coverageInterrupted(stopped:Boolean,problem:String,failedPages:Boolean=false):Boolean =
        stopped||problem.isNotBlank()||failedPages

    /** A failed page has a retry, not a second "more" button for the
     * same request. A partial response may still prove the NEXT page.
     * Persisted queries with no issued page can be started explicitly. */
    fun continuation(restored:Boolean,busy:Boolean,last:Int,more:Boolean,failed:Set<Int>):Int?{
        if(!restored||busy||!more||last !in -1 until 1000)return null
        return (last+1).takeUnless{it in failed}
    }

    /** A category can prove a next page even if every card on the
     * previous page was filtered out or merged into a different category.
     * Don't start an unissued search or revive a stopped one in the batch. */
    fun missingRowNext(visible:Int,stopped:Boolean,restored:Boolean,busy:Boolean,
        last:Int,more:Boolean,failed:Set<Int>):Int?{
        if(visible!=0||stopped||last<0)return null
        return continuation(restored,busy,last,more,failed)
    }

    /** Short reason for the recovery sheet. Never echo a URL or query here. */
    fun failureHint(problems:List<String>):String {
        val notes=problems.map{it.lowercase(java.util.Locale.ROOT)}
        return when{
            notes.any{it=="search deadline reached. retry this exact page."}->"Search wait timed out"
            notes.any{it=="search workers are occupied. retry this exact page."}->"Search workers busy"
            notes.any{"unknownhostexception" in it||"unable to resolve host" in it||
                "no address associated with hostname" in it}->"Address lookup failed"
            notes.any{"timed out" in it||"timeout" in it||"deadline" in it}->"Provider timed out"
            notes.any{"no provider responded" in it}->"No provider responded"
            else->"Incomplete"
        }
    }

    /** Limit retries to the affected category and page. A partial page
     * can contain successful routes; their receipts must survive the retry. */
    fun retryPlan(failures:Map<Int,Set<Int>>):Map<Int,List<Int>> =
        failures.mapValues{(_,pages)->pages.filter{it in 0..1000}.sorted()}.filterValues{it.isNotEmpty()}

    fun video(row:NexusUnifiedEntry):Boolean {
        // A module is not a MIME type. Keep gallery cards out of video
        // presentation, including retained rows with the old ADULT area.
        if(RegistrationMedia.pictureOnlyPublisher(row.indexedPublisher)||
            RegistrationMedia.pictureResult(row.web.orEmpty(),row.kind,row.origin))return false
        if(row.kind=="video"||row.kind=="provider_video")return true
        return row.area in setOf("VIDEOS","ADULT","HENTAI")&&
            RegistrationMedia.pictureWebsiteModule(row.origin)==null
    }
    // Provider labels may themselves be a URL; never put userinfo, request
    // arguments, magnet payloads or signed paths on the result surface.
    private val requestField=Regex("""(?i)(?:[?&][^\s=?&]+|(?:^|\s)(?:token|access_token|sig|signature|x-amz-[\w-]+))=""")
    private fun NexusUnifiedEntry.plain(value:String?)=value?.trim()?.takeIf{
        it.isNotBlank()&&it!=web?.trim()&&!it.startsWith("/")&&!it.contains("://")&&!it.contains("magnet:",true)&&
            !requestField.containsMatchIn(it)
    }
    private fun host(value:String?)=runCatching{java.net.URI(value.orEmpty()).host}.getOrNull()
        ?.lowercase(java.util.Locale.ROOT)?.removePrefix("www.")?.takeIf{it.isNotBlank()}

    // A credit filter selects a full display label, not a creator account.
    // Keep the first published spelling for the menu. Don't use these keys
    // for subscriptions, URLs, source identity, or merging result rows.
    fun creditLabelKey(label:String):String=java.text.Normalizer.normalize(
        label.trim(),java.text.Normalizer.Form.NFC).lowercase(java.util.Locale.ROOT)

    fun displayCredits(row:NexusUnifiedEntry):List<String> = row.creators
        .mapNotNull{row.plain(it)?.takeIf(AsterionSearchHub::publicText)}
        .distinctBy(::creditLabelKey)

    fun videoIdentity(row:NexusUnifiedEntry):Pair<String,String>{
        val title=row.plain(row.title)?:row.plain(row.filename)?:"Untitled video"
        return title to (host(row.web)?:row.plain(row.source)?:"External")
    }

    fun displayTitle(row:NexusUnifiedEntry):String=
        row.plain(row.title)?:row.plain(row.filename)?:if(video(row))"Untitled video" else "Untitled result"

    // Retained receipts can use the entire request URL as a missing title,
    // a source label or a detail. Keep the original only in the action target.
    fun sourceDetails(row:NexusUnifiedEntry):Pair<String,List<String>>{
        val title=if(video(row))videoIdentity(row).first else row.plain(row.title)?:row.plain(row.filename)?:"Untitled result"
        val labels=buildList{
            val origin=host(row.web)
            origin?.let{add(it)}
            val sources=row.sources.mapNotNull{row.plain(it)?:host(it)}.distinct().filterNot{it==origin}
            if(sources.isNotEmpty())add("Found through: "+sources.joinToString(", "))
            val creators=displayCredits(row)
            if(creators.isNotEmpty())add(creators.joinToString(", "))
            row.plain(row.filename)?.takeUnless{it==title}?.let{add(it)}
            row.plain(row.detail)?.takeUnless{it==title}?.let{add(it)}
        }
        return title to labels.distinct()
    }

    fun merge(old:List<NexusUnifiedEntry>,incoming:List<NexusUnifiedEntry>):List<NexusUnifiedEntry>{
        val byKey=old.associateByTo(linkedMapOf()){SearchRanking.discoveryKey(requireNotNull(it.web))}
        append(byKey,incoming)
        return byKey.values.toList()
    }

    internal fun append(byKey:MutableMap<String,NexusUnifiedEntry>,incoming:List<NexusUnifiedEntry>){
        for(row in incoming){
            val key=SearchRanking.discoveryKey(requireNotNull(row.web));val prior=byKey[key]
            byKey[key]=prior?.copy(preview=prior.preview?:row.preview,
                creators=(prior.creators+row.creators).distinct(),sources=(prior.sources+row.sources).distinct())?:row
        }
    }
    /** SQLite's retained keyset is newest first, followed by BINARY URL.
     * A null end means exhaustion, not a cursor at the first page. */
    fun refreshCovered(old:SourceIndex.NexusCatalogueCursor?,next:SourceIndex.NexusCatalogueCursor?):Boolean{
        if(next==null)return true
        if(old==null)return false
        if(next.discoveredAt!=old.discoveredAt)return next.discoveredAt<old.discoveredAt
        // Kotlin compares UTF-16 code units; SQLite compares UTF-8 bytes.
        // Match it even for a supplementary character in a publisher URL.
        var left=0;var right=0
        while(left<next.url.length&&right<old.url.length){
            val a=next.url.codePointAt(left);val b=old.url.codePointAt(right)
            if(a!=b)return a>b
            left+=Character.charCount(a);right+=Character.charCount(b)
        }
        return right==old.url.length
    }

    /** Collapse only exact canonical URLs. The indexed selection retains
     * its original resolver, module, queue state and exact publisher URL.
     * Live-only matches stay visible even for partially indexed hosts. */
    internal fun union(registered:List<NexusUnifiedEntry>,public:Map<Int,List<NexusUnifiedEntry>>):
            Map<Int,List<NexusUnifiedEntry>>{
        val rows=linkedMapOf<String,NexusUnifiedEntry>()
        val owners=hashMapOf<String,Int>()
        val groups=linkedMapOf<Int,MutableList<NexusUnifiedEntry>>()
        fun include(mode:Int,entries:List<NexusUnifiedEntry>){
            groups[mode]=mutableListOf()
            for(entry in entries){
                val url=entry.web?:continue
                if(com.azrael.pixivdumpsync.ProviderRetirement.isRetired(url)||
                    com.azrael.pixivdumpsync.ProviderRetirement.isRetired(entry.origin))continue
                val key=SearchRanking.discoveryKey(url)
                val existing=rows[key]
                if(existing==null){rows[key]=entry;owners[key]=mode}
                else rows[key]=existing.copy(preview=existing.preview?:entry.preview,
                    sources=(existing.sources+entry.sources).distinct(),
                    creators=(existing.creators+entry.creators).distinct())
            }
        }
        include(-1,registered)
        for((mode,entries)in public)include(mode,entries)
        for((key,entry)in rows)groups.getValue(owners.getValue(key)).add(entry)
        return groups
    }

    /** A one-shot decision is about visible cards, not all the raw hits
     * behind their category. The union may collapse a distinct publisher
     * route or enrich a card with another source's preview/credits. Save
     * only the untouched observation which actually owns the visible card. */
    fun displayedSuggestionObservations(live:Map<Int,List<NexusUnifiedEntry>>,
        displayed:Map<Int,List<NexusUnifiedEntry>>):Map<Int,List<NexusUnifiedEntry>> =
        live.mapValues{(category,observations)->
            val shown=displayed[category].orEmpty().associateBy{it.web}
            observations.filter{row->
                !row.queued&&row.web!=null&&shown[row.web]?.copy(preview=row.preview,
                    creators=row.creators,sources=row.sources)==row
            }.distinctBy{it.web}
        }.filterValues{it.isNotEmpty()}

    fun decode(mode:Int,row:JSONObject):NexusUnifiedEntry?{
        val url=row.optString("url")
        if(mode<=2&&RegistrationMedia.pictureResult(url,row.optString("kind"),row.optString("referer")))return null
        if(com.azrael.pixivdumpsync.ProviderRetirement.isRetired(url)||
            com.azrael.pixivdumpsync.ProviderRetirement.isRetired(row.optString("referer")))return null
        if(!url.startsWith("https://")&&!url.startsWith("magnet:?xt=urn:btih:",true))return null
        fun strings(name:String):List<String>{
            val values=row.optJSONArray(name)?:JSONArray()
            return (0 until values.length()).map{values.optString(it)}.filter{it.isNotBlank()}.distinct()
        }
        return NexusUnifiedEntry(row.optString("title",url),row.optString("detail"),row.optString("source","Web"),
            web=url,preview=row.optString("thumbnail").takeIf{it.isNotBlank()},area=area(mode),
            kind=row.optString("kind").ifBlank{if(mode<=2)"video" else ""},origin=row.optString("referer"),
            filename=row.optString("filename").takeIf{it.isNotBlank()},creators=strings("creators"),
            sources=strings("sources").ifEmpty{listOf(row.optString("source","Web"))})
    }
}
/** Fold the live response and the durable replay identically, off main.
 * The UI receives one snapshot only after the whole read succeeds. */
internal class NexusPublicResults(private val mode:Int,private val query:String,prior:View=View()){
    data class View(val hits:List<NexusUnifiedEntry> = emptyList(),val last:Int=-1,val more:Boolean=true,
        val errors:Map<Int,List<String>> = emptyMap(),val pages:Map<Int,List<SearchRoutePage>> = emptyMap(),
        val responded:Int=0,val empty:Boolean=true,val interrupted:Boolean=false)
    private val byKey=prior.hits.associateByTo(linkedMapOf()){SearchRanking.discoveryKey(requireNotNull(it.web))}
    private var last=prior.last
    private var more=prior.more
    private val errors=prior.errors.toMutableMap()
    private val pages=prior.pages.toMutableMap()
    private var responded=prior.responded
    private var empty=prior.empty
    private var interrupted=false
    private fun note(raw:String,fallback:String):String=raw.trim()
        .takeIf{it.isNotBlank()&&AsterionSearchHub.publicDraft(it)}?:fallback

    fun replay(record:NexusPublicSearchJournal.Page){
        empty=false
        record.response?.let{accept(it,record.number)}
        if(record.state!="RECEIVED"){
            val problem=note(record.problem,"Provider request incomplete. Retry this page.")
            errors[record.number]=(errors[record.number].orEmpty()+problem).distinct()
        }
        if(record.state=="PENDING")interrupted=true
    }
    fun accept(result:JSONObject,page:Int){
        check(result.optString("query")==query&&result.optInt("mode")==mode&&result.optInt("page")==page){
            "Search response belongs to a different request"
        }
        empty=false
        val count=result.optInt("searched")
        val problems=result.optJSONArray("errors")?:JSONArray()
        val reported=(0 until problems.length()).map{
            note(problems.optString(it),"Provider unavailable. Retry this page.")
        }.distinct()
        val rows=result.optJSONArray("items")?:JSONArray()
        val incoming=(0 until rows.length()).mapNotNull{index->
            if(index%32==0&&Thread.currentThread().isInterrupted)throw InterruptedException()
            rows.optJSONObject(index)?.let{row->NexusOnlineFederationPolicy.decode(mode,row)}
        }
        val routes=result.optJSONArray("route_pages")?:JSONArray()
        val positions=SearchIndexCursor.decode(result.optJSONObject(SearchIndexCursor.FIELD))
        val observed=(0 until routes.length()).mapNotNull{i->
            val row=routes.optJSONObject(i)?:return@mapNotNull null
            val id=row.optString("id");val fingerprint=row.optString("fingerprint")
            if(id.isBlank()||fingerprint.isBlank())null else SearchRoutePage(id,row.optBoolean("paged"),
                row.optInt("count"),fingerprint,note(row.optString("label",id),"Public provider"),positions[id])
        }
        pages[page]=(pages[page].orEmpty()+observed).associateBy{it.id}.values.toList()
        if(reported.isNotEmpty()||count==0)errors[page]=reported.ifEmpty{listOf("No provider responded")}
        else errors.remove(page)
        responded=maxOf(responded,count)
        if(count>0||incoming.isNotEmpty()){
            NexusOnlineFederationPolicy.append(byKey,incoming)
            last=NexusOnlineFederationPolicy.nextPage(last,page,true)
            if(mode>2&&mode!=AsterionSearchHub.MODELS)
                more=NexusOnlineFederationPolicy.hasMore(mode,page,last,more,result,pages)
        }
    }
    fun view():View{
        // Old retries can explain repeated rows from an opaque route.
        // Compute that after folding, not once per earlier page.
        val continuation=if(last>=0&&(mode<=2||mode==AsterionSearchHub.MODELS))
            SearchPageCoverage.hasMore(pages,last) else more
        return View(byKey.values.toList(),last,continuation,errors.toMap(),pages.toMap(),responded,empty,interrupted)
    }
}

/** Transport failure is evidence about one attempted page, never a new
 * empty response or permission to advance any provider's cursor. */
internal fun NexusPublicResults.View.failed(page:Int,problem:String):NexusPublicResults.View{
    require(page in 0..1000)
    val safe=problem.takeIf(AsterionSearchHub::publicDraft)?:"Search incomplete. Retry this exact page."
    return copy(errors=errors+(page to (errors[page].orEmpty()+safe).distinct()))
}

private class OnlinePages(val mode:Int,private val activity:Activity,private val query:String,
    private val scope:CoroutineScope,private val lanes:Semaphore,private val searchSession:String){
    private var snapshot by mutableStateOf(NexusPublicResults.View())
    val hits get()=snapshot.hits
    val last get()=snapshot.last
    val more get()=snapshot.more
    val errors get()=snapshot.errors
    val pages get()=snapshot.pages
    val responded get()=snapshot.responded
    var busy by mutableStateOf(false);private set
    var stopped by mutableStateOf(false);private set
    private var job:Job?=null
    private var epoch=0L
    var restoreError by mutableStateOf("");private set
    var restored by mutableStateOf(false);private set
    val continuation get()=NexusOnlineFederationPolicy.continuation(restored,busy,last,more,errors.keys)
    fun initialize(autoStart:Boolean=false){
        if(busy||restored)return
        busy=true;stopped=false;restoreError=""
        val token=++epoch
        job=scope.launch{
            var start=false
            try{
                val result=lanes.withPermit{
                    NexusRetainedRead.await(5000L){
                        val folded=NexusPublicResults(mode,query)
                        NexusPublicSearchJournal.replay(activity.applicationContext,searchSession,query,mode,folded::replay)
                        folded.view()
                    }
                }
                if(token!=epoch)return@launch
                if(result==null){
                    restoreError="Saved results took too long to read. Restore them to retry."
                    return@launch
                }
                snapshot=result
                restored=true
                start=autoStart&&result.empty
                stopped=result.interrupted
            }catch(e:CancellationException){if(token==epoch)stopped=true;throw e}
            catch(e:Exception){if(token==epoch)restoreError="Retained search unavailable"}
            finally{if(token==epoch)busy=false}
            if(start&&token==epoch)advance()
        }
    }
    fun advance(){continuation?.let{request(listOf(it))}}
    fun retry(pages:List<Int>){
        if(!busy&&restored)request(pages.filter{it in errors}.distinct().sorted())
    }
    /** Sequential within an exact journal, bounded across categories.
     * Each response is published independently. Stop keeps completed
     * retries and does not issue the remaining pages in the snapshot. */
    private fun request(requested:List<Int>){
        if(busy||!restored||requested.isEmpty())return
        busy=true;stopped=false
        val token=++epoch
        job=scope.launch{
            try{
                for(page in requested){
                    ensureActive()
                    if(token!=epoch)return@launch
                    val previous=snapshot
                    val result=try{
                        NexusSearchTasks.categories.await(40_000L){
                            val response=AsterionSearchHub.searchForNexus(activity,query,mode,page,searchSession)
                            NexusPublicResults(mode,query,previous).apply{accept(response,page)}.view()
                        }?:previous.failed(page,"Search deadline reached. Retry this exact page.")
                    }catch(e:CancellationException){throw e}
                    catch(_:java.util.concurrent.RejectedExecutionException){
                        previous.failed(page,"Search workers are occupied. Retry this exact page.")
                    }catch(_:Exception){previous.failed(page,"Provider search unavailable. Retry this exact page.")}
                    if(token!=epoch)return@launch
                    snapshot=result
                }
            }catch(e:CancellationException){if(token==epoch)stopped=true;throw e}
            finally{if(token==epoch)busy=false}
        }
    }
    fun stop(){
        if(busy){epoch++;job?.cancel();busy=false;stopped=true}
    }
}
private class RetainedWebsitePages(private val activity:Activity,private val query:String,private val mode:Int,
    private val scope:CoroutineScope){
    var rows by mutableStateOf<List<NexusUnifiedEntry>>(emptyList());private set
    var scanned by mutableLongStateOf(0L);private set
    var incomplete by mutableIntStateOf(0);private set
    var coverageKnown by mutableStateOf(false);private set
    var busy by mutableStateOf(false);private set
    var more by mutableStateOf(true);private set
    var problem by mutableStateOf("");private set
    var stopped by mutableStateOf(false);private set
    var refreshing by mutableStateOf(false);private set
    var refreshScanned by mutableLongStateOf(0L);private set
    private var refreshCursor:SourceIndex.NexusCatalogueCursor?=null
    private var refreshRows=emptyList<NexusUnifiedEntry>()
    private var cursor:SourceIndex.NexusCatalogueCursor?=null
    private var job:Job?=null
    private var epoch=0L
    fun load(reset:Boolean=false){
        if(busy||!more&&!reset&&!refreshing)return
        if(reset){
            refreshCursor=null;refreshScanned=0L;refreshRows=emptyList()
            refreshing=rows.isNotEmpty()
            if(!refreshing){cursor=null;scanned=0L}
            more=true
        }
        val replacing=refreshing
        var old=if(replacing)refreshCursor else cursor
        busy=true;problem="";stopped=false
        val token=++epoch
        job=scope.launch{
            val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(8L)
            fun remaining()=java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime()).coerceAtLeast(1L)
            try{
                val modules=NexusOnlineFederationPolicy.retainedModules(mode)
                val videoOnly=mode<=2
                val partial=try{
                    NexusRetainedRead.await(minOf(3000L,remaining())){
                        SourceIndex.status(activity.applicationContext,"ALL").count{
                            (modules==null||it.moduleArea in modules)&&(!videoOnly||RegistrationMedia.videoCatalogue(it))&&
                                (!it.historyComplete||!it.error.isNullOrBlank())
                        }
                    }
                }catch(e:CancellationException){throw e}
                catch(_:Exception){null}
                if(token!=epoch)return@launch
                coverageKnown=partial!=null
                incomplete=partial?:0
                // A short scan is not evidence that a source is exhausted.
                // Continue from the exact last inspected row on the next tap.
                var prior=if(replacing)refreshRows else rows
                var inspected=if(replacing)refreshScanned else scanned
                var windows=0
                do{
                    ensureActive()
                    val edge=old
                    val cancel=android.os.CancellationSignal()
                    val answer=NexusRetainedRead.await(remaining(),cancel::cancel){
                        val page=SourceIndex.retainedWebsiteSlice(activity.applicationContext,query,modules,edge,64,
                            videoOnly=videoOnly,signal=cancel)
                        check(page.next==null||page.next!=edge&&page.scanned>0&&
                            (edge==null||NexusOnlineFederationPolicy.refreshCovered(edge,page.next))){
                            "Website catalogue cursor did not advance"
                        }
                        page to if(page.entries.isEmpty())prior else NexusOnlineFederationPolicy.merge(
                            prior,page.entries.map{it.nexusEntry()})
                    }
                    if(token!=epoch)return@launch
                    if(answer==null){problem="Local search took too long. Retry this catalogue page.";return@launch}
                    val (slice,merged)=answer
                    inspected+=slice.scanned
                    old=slice.next
                    val found=merged.size>prior.size
                    if(!replacing||rows.isEmpty()||NexusOnlineFederationPolicy.refreshCovered(cursor,old)){
                        rows=merged;scanned=inspected
                        cursor=old;more=cursor!=null
                        refreshing=false;refreshCursor=null;refreshScanned=0L;refreshRows=emptyList()
                        if(replacing||found)break
                    }else{
                        // Do not discard any published page after merely
                        // finding a new first match. Keep the candidate and
                        // retry the exact unread keyset if a later read fails.
                        refreshRows=merged;refreshCursor=old;refreshScanned=inspected
                    }
                    prior=merged
                    windows++
                }while(old!=null&&windows<4&&System.nanoTime()<deadline)
            }catch(e:CancellationException){if(token==epoch)stopped=true;throw e}
            catch(e:Exception){if(token==epoch)problem="Retained website catalogue unavailable. Retry this page."}
            finally{if(token==epoch)busy=false}
        }
    }
    fun stop(){if(busy){epoch++;job?.cancel();busy=false;stopped=true}}
}
@Composable
internal fun NexusOnlineFederation(query:String,mode:Int,session:String,startNew:Boolean,stopEpoch:Int,
    onLaunchConsumed:()->Unit,onBusy:(Boolean)->Unit,onLibraryRefresh:()->Unit,watchRevision:Int=0,
    onRoute:(String)->Unit,onPublicWeb:((String,Int,String)->Unit)?=null,
    isCurrent:(String,Int)->Boolean){
    val activity=LocalContext.current as Activity
    val scope=rememberCoroutineScope()
    val notifyBusy by rememberUpdatedState(onBusy)
    val refresh by rememberUpdatedState(onLibraryRefresh)
    val consumeLaunch by rememberUpdatedState(onLaunchConsumed)
    val lanes=remember{Semaphore(2)}
    val websites=remember(query,mode,session){RetainedWebsitePages(activity,query,mode,scope)}
    val public=remember(query,mode,session){NexusOnlineFederationPolicy.modes(mode).map{OnlinePages(it,activity,query,scope,lanes,session)}}
    var filter by rememberSaveable(query,mode,session){mutableStateOf("All sources")}
    val admission=rememberOriginalAdmission(activity)
    // Only an opaque display token survives rotation. Never save selected
    // URLs or reuse a notice for a different query, category or source.
    val admissionId=rememberSaveable(session,mode,filter){java.util.UUID.randomUUID().toString()}
    var filterMenu by remember{mutableStateOf(false)}
    var showSources by remember(query,mode,session){mutableStateOf(false)}
    var details by remember(query,mode,session){mutableStateOf<OnlinePages?>(null)}
    val busy=websites.busy||public.any{it.busy}
    val publicOverview=public.filter{
        NexusOnlineFederationPolicy.showInOverview(it.hits.size,it.busy,it.more,it.stopped,
            it.errors.isNotEmpty()||it.restoreError.isNotBlank(),it.restored)
    }.sortedByDescending{it.hits.isNotEmpty()}
    val showWebsiteOverview=NexusOnlineFederationPolicy.showInOverview(
        websites.rows.size,websites.busy,websites.more,websites.stopped,websites.problem.isNotBlank(),true)||
        websites.incomplete>0
    val scopedPublic=public.filter{filter=="All sources"||filter==NexusOnlineFederationPolicy.label(it.mode)}
    val includesRetained=filter=="All sources"||filter=="Connected websites"
    val live=scopedPublic.associate{it.mode to it.hits}
    val union=remember(live,websites.rows,includesRetained){
        NexusOnlineFederationPolicy.union(if(includesRetained)websites.rows else emptyList(),live)
    }
    val displayed by rememberUpdatedState(union)
    val displayedId by rememberUpdatedState(admissionId)
    val retainedRows=union[-1].orEmpty()
    val keepable=remember(live,union){NexusOnlineFederationPolicy.displayedSuggestionObservations(live,union)}
    val resultCount=union.values.sumOf{it.size}
    val retainedInterrupted=includesRetained&&NexusOnlineFederationPolicy.coverageInterrupted(
        websites.stopped,websites.problem)
    // Local history, receipt replay and live requests have different remedies.
    // Never count a partial local index as a failed public category.
    val searching=includesRetained&&websites.busy||scopedPublic.any{it.busy||
        (!it.restored&&!it.stopped&&it.restoreError.isBlank())}
    val coverageFailures=scopedPublic.count{it.errors.isNotEmpty()}
    val receiptErrors=scopedPublic.count{it.restoreError.isNotBlank()}
    val stopped=scopedPublic.count{it.stopped}
    val retryPlan=NexusOnlineFederationPolicy.retryPlan(scopedPublic.filter{it.restored&&!it.busy}
        .associate{it.mode to it.errors.keys})
    val failedPages=retryPlan.values.sumOf{it.size}
    val hiddenNext=scopedPublic.mapNotNull{group->
        NexusOnlineFederationPolicy.missingRowNext(union[group.mode].orEmpty().size,
            group.stopped,group.restored,group.busy,group.last,group.more,group.errors.keys)
            ?.let{page->group to page}
    }
    val localNext=includesRetained&&retainedRows.isEmpty()&&!websites.busy&&
        (retainedInterrupted||websites.more)
    val summary=buildList<String>{
        if(coverageFailures>0)add(if(coverageFailures==1)"1 online category incomplete"
            else "$coverageFailures online categories incomplete")
        if(receiptErrors>0)add("Saved results unavailable: $receiptErrors")
        if(stopped>0)add("Stopped: $stopped")
        if(includesRetained)when{
            retainedInterrupted->add(if(websites.stopped)"Local search stopped" else "Local search unavailable")
            websites.incomplete>0->add("Partial local history: ${websites.incomplete} sites")
            !websites.coverageKnown&&!websites.busy->add("Local coverage unknown")
            else->Unit
        }
    }
    DisposableEffect(websites,public){
        websites.load();public.forEach{it.initialize(startNew)}
        consumeLaunch()
        onDispose{websites.stop();public.forEach{it.stop()};notifyBusy(false)}
    }
    LaunchedEffect(busy){notifyBusy(busy)}
    var observedStop by remember{mutableIntStateOf(stopEpoch)}
    LaunchedEffect(stopEpoch){
        if(stopEpoch!=observedStop){observedStop=stopEpoch;websites.stop();public.forEach{it.stop()}}
    }
    fun acquire(category:Int,item:NexusUnifiedEntry){
        admission.submit(scope,activity,NexusOriginalAdmission.Surface.Search,item,searchId=admissionId,
            stillCurrent={isCurrent(session,mode)&&displayedId==admissionId&&
                displayed[category]?.contains(item)==true}){refresh()}
    }
    Column(Modifier.fillMaxSize()){
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal=12.dp).height(2.dp))
        Row(Modifier.fillMaxWidth().padding(start=12.dp,end=8.dp,top=4.dp,bottom=4.dp),
            verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text(when{
                    resultCount==0&&searching->"Searching…"
                    resultCount==0&&coverageFailures>0&&scopedPublic.all{it.responded==0&&it.errors.isNotEmpty()}->
                        "Search unavailable"
                    resultCount==0&&summary.isNotEmpty()->"Search incomplete"
                    resultCount==0->"No results"
                    resultCount==1->"1 result"
                    else->"$resultCount results"
                },fontWeight=FontWeight.SemiBold,fontSize=16.sp)
                if(summary.isNotEmpty())Text(if(stopped>0)"Search paused" else "Some sources are incomplete",
                    fontSize=12.sp,color=NexusVisual.muted,maxLines=1)
            }
            Box{
                TextButton(onClick={filterMenu=true}){Text(if(filter=="All sources")"All results ▾" else "$filter ▾",
                    maxLines=1,fontSize=12.sp)}
                DropdownMenu(filterMenu,{filterMenu=false}){
                    (listOf("All sources")+listOf("Connected websites").filter{showWebsiteOverview||filter==it}+
                        public.filter{it in publicOverview||filter==NexusOnlineFederationPolicy.label(it.mode)}
                            .map{NexusOnlineFederationPolicy.label(it.mode)}).forEach{choice->
                        DropdownMenuItem(text={Text(choice)},onClick={filter=choice;filterMenu=false})
                    }
                }
            }
            TextButton(onClick={showSources=true}){Text("Sources",fontSize=12.sp)}
        }
        NexusOriginalNotice(admission,NexusOriginalAdmission.Surface.Search,onRoute,admissionId)
        LazyVerticalStaggeredGrid(columns=StaggeredGridCells.Adaptive(156.dp),modifier=Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement=Arrangement.spacedBy(10.dp),verticalItemSpacing=10.dp,
            contentPadding=PaddingValues(start=12.dp,end=12.dp,top=8.dp,bottom=36.dp)){
            if(retainedRows.isNotEmpty()){
                item(key="retained-heading",span=StaggeredGridItemSpan.FullLine){
                    Text("Connected websites",modifier=Modifier.padding(vertical=4.dp),fontWeight=FontWeight.Medium,color=NexusVisual.muted,fontSize=13.sp)
                }
                items(retainedRows,key={"retained:"+it.web},span={if(NexusOnlineFederationPolicy.video(it))StaggeredGridItemSpan.FullLine else StaggeredGridItemSpan.SingleLane}){item->
                    NexusExternalSearchTile(item){acquire(-1,item)}
                }
                if(websites.more||retainedInterrupted)item(key="retained-more",span=StaggeredGridItemSpan.FullLine){
                    TextButton(onClick={websites.load()},enabled=!websites.busy){Text(when{
                        websites.problem.isNotBlank()->"Retry this catalogue page"
                        websites.stopped->"Resume local search"
                        websites.refreshing->"Continue local refresh"
                        else->"More connected website results"
                    })}
                }
            }
            if(resultCount==0&&!searching&&failedPages==0&&hiddenNext.isEmpty()&&!localNext)item(
                key="all-categories-empty",span=StaggeredGridItemSpan.FullLine){
                Text(when{
                    retainedInterrupted||stopped>0||receiptErrors>0->"Open Sources to resume or restore your search."
                    coverageFailures>0->"Open Sources to see which pages failed or retry one page."
                    scopedPublic.any{it.continuation!=null}||includesRetained&&websites.more->
                        "Open Sources to search more pages."
                    else->"Try another title or a shorter search."
                },modifier=Modifier.padding(12.dp),color=NexusVisual.muted,fontSize=13.sp)
            }
            for(group in scopedPublic){
                val label=NexusOnlineFederationPolicy.label(group.mode)
                val visible=union[group.mode].orEmpty()
                if(visible.isEmpty())continue
                item(key="public-heading:"+group.mode,span=StaggeredGridItemSpan.FullLine){
                    Text(label,modifier=Modifier.padding(vertical=4.dp),fontWeight=FontWeight.Medium,color=NexusVisual.muted,fontSize=13.sp)
                }
                items(visible,key={"public:"+group.mode+":"+it.web},span={if(group.mode<=2||NexusOnlineFederationPolicy.video(it))StaggeredGridItemSpan.FullLine else StaggeredGridItemSpan.SingleLane}){item->
                    NexusExternalSearchTile(item){acquire(group.mode,item)}
                }
                if(group.continuation!=null)item(key="public-more:"+group.mode,span=StaggeredGridItemSpan.FullLine){
                    TextButton(onClick={group.advance()}){Text("More "+label.lowercase()+" results")}
                }
            }
            // Recovery belongs in the scrolling results, not in fixed chrome
            // that can push the whole results area off a short screen.
            if(failedPages>0||hiddenNext.isNotEmpty()||localNext)item(
                key="search-recovery",span=StaggeredGridItemSpan.FullLine){
                Column(Modifier.fillMaxWidth().padding(horizontal=8.dp)){
                    if(hiddenNext.isNotEmpty()){
                        TextButton(onClick={
                            if(isCurrent(session,mode))for((group,page) in hiddenNext){
                                if(!group.stopped&&group.continuation==page)group.advance()
                            }
                        }){
                            Text(if(hiddenNext.size==1)"More "+NexusOnlineFederationPolicy.label(
                                hiddenNext.first().first.mode).lowercase()+" results"
                                else "Continue "+hiddenNext.size+" categories with more pages")
                        }
                    }
                    if(localNext)TextButton(onClick={
                        if(isCurrent(session,mode)&&!websites.busy)websites.load()
                    }){Text(if(retainedInterrupted)"Resume local search" else "More local matches")}
                    if(failedPages>0){
                        if(resultCount==0&&!searching){
                            if(onPublicWeb!=null&&!busy&&AsterionSearchHub.watchable(query)){
                                TextButton(onClick={if(isCurrent(session,mode))onPublicWeb(session,mode,query)}){
                                    Text("Search Public web once")
                                }
                                Text("Sends this search to a separate web index. No watch or download.",
                                    color=NexusVisual.muted,fontSize=12.sp)
                            }
                            for(group in scopedPublic){
                                val first=retryPlan[group.mode]?.firstOrNull()?:continue
                                val hint=NexusOnlineFederationPolicy.failureHint(group.errors[first].orEmpty())
                                TextButton(onClick={showSources=true;details=group}){
                                    Text(NexusOnlineFederationPolicy.label(group.mode)+" · "+hint+" · Details")
                                }
                            }
                        }
                        TextButton(onClick={
                            if(isCurrent(session,mode))for(group in scopedPublic)
                                retryPlan[group.mode]?.let{group.retry(it)}
                        }){Text(if(failedPages==1)"Retry 1 incomplete online page" else "Retry $failedPages incomplete online pages")}
                    }
                }
            }
            if(resultCount>0)item(key="search-watch",span=StaggeredGridItemSpan.FullLine){
                Row(Modifier.fillMaxWidth().padding(vertical=10.dp),horizontalArrangement=Arrangement.Center){
                    key(session,query,mode){
                        SearchWatchAction(query,mode,watchRevision,public.associate{it.mode to it.hits},keepable,
                            incomplete=searching||coverageFailures>0||receiptErrors>0||stopped>0){onRoute("Suggestions")}
                    }
                }
            }
        }
    }
    if(showSources&&details==null){
        AlertDialog(onDismissRequest={showSources=false},title={Text("Search sources")},
            text={androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=420.dp)){
                if(includesRetained)item(key="catalogue"){
                    Text("Connected websites · local",fontWeight=FontWeight.Medium)
                    Text("${websites.scanned} saved entries checked · ${websites.rows.size} matches",
                        fontSize=12.sp,color=NexusVisual.muted)
                    if(websites.refreshing)Text("Refreshing saved matches · ${websites.refreshScanned} entries checked. Previous matches are retained.",
                        fontSize=12.sp,color=NexusVisual.muted)
                    if(websites.incomplete>0)Text(
                        "History is incomplete for ${websites.incomplete} sites. This searches the saved index, not those sites live.",
                        fontSize=12.sp,color=NexusVisual.muted)
                    else if(!websites.coverageKnown&&!websites.busy)Text("Index coverage unavailable.",fontSize=12.sp)
                    when{
                        websites.busy->Row(verticalAlignment=Alignment.CenterVertically){
                            Text("Searching local index…",fontSize=12.sp,modifier=Modifier.weight(1f))
                            TextButton(onClick={websites.stop()}){Text("Stop local search")}
                        }
                        websites.problem.isNotBlank()->Text(websites.problem,fontSize=12.sp,color=MaterialTheme.colorScheme.error)
                        websites.stopped->Text("Local search stopped",fontSize=12.sp)
                    }
                    if(!websites.busy){
                        if(retainedInterrupted||websites.more)TextButton(onClick={websites.load();showSources=false}){
                            Text(when{
                                websites.problem.isNotBlank()->"Retry local search"
                                websites.stopped->"Resume local search"
                                websites.refreshing->"Continue local refresh"
                                else->"More local matches"
                            })
                        }
                        if(!retainedInterrupted&&!websites.refreshing)TextButton(onClick={websites.load(true);showSources=false}){
                            Text("Refresh local search")
                        }
                    }
                }
                if(scopedPublic.isNotEmpty())item(key="online"){
                    Text("Category providers · online",fontWeight=FontWeight.Medium,modifier=Modifier.padding(top=8.dp))
                    Text("Shared results are shown once. Open Details for providers and incomplete pages.",
                        fontSize=12.sp,color=NexusVisual.muted)
                }
                for(group in scopedPublic)item(key="category:${group.mode}"){
                    val label=NexusOnlineFederationPolicy.label(group.mode)
                    val next=group.continuation
                    val status=when{
                        group.busy->if(group.restored)"Searching…" else "Restoring saved results…"
                        group.restoreError.isNotBlank()->group.restoreError
                        group.stopped->"Stopped"
                        group.errors.isNotEmpty()->"Incomplete"
                        group.last<0->"Not searched"
                        group.hits.isEmpty()->"No matches on loaded pages"
                        else->"${group.hits.size} matches"
                    }
                    Text("$label · $status",modifier=Modifier.padding(top=10.dp),fontWeight=FontWeight.Medium)
                    if(group.errors.isNotEmpty()){
                        val first=group.errors.keys.minOrNull()?:0
                        Text("Page "+(first+1)+" incomplete"+if(group.errors.size>1)" · "+(group.errors.size-1)+" others" else "",
                            fontSize=12.sp,color=MaterialTheme.colorScheme.error)
                    }
                    if(group.busy)TextButton(onClick={group.stop()}){
                        Text(if(group.restored)"Stop this category" else "Stop saved-result restore")
                    }
                    if(NexusOnlineFederationPolicy.needsReceiptRetry(group.restored,group.busy,group.stopped,group.restoreError)){
                        TextButton(onClick={group.initialize(autoStart=false)}){Text("Restore saved results")}
                    }else{
                        if(group.pages.isNotEmpty()||group.errors.isNotEmpty())
                            TextButton(onClick={details=group}){Text(if(group.errors.isEmpty())"Details" else "Details and retry")}
                        if(next!=null)TextButton(onClick={group.advance();showSources=false}){
                            Text(if(next==0)"Search "+label.lowercase() else "Search page "+(next+1))
                        }
                        else if(!group.busy&&group.last==1000&&group.more)
                            Text("End of saved page range. Narrow the search.",fontSize=12.sp)
                    }
                }
            }},confirmButton={TextButton(onClick={showSources=false}){Text("Close")}})
    }
    details?.let{group->
        AlertDialog(onDismissRequest={details=null},title={Text(NexusOnlineFederationPolicy.label(group.mode)+" sources")},
            text={androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=420.dp)){
                item{Text(group.responded.toString()+" routes responded on the most covered page")}
                group.pages.toSortedMap().forEach{(page,rows)->
                    item{Text("Page "+(page+1),fontWeight=FontWeight.Medium,modifier=Modifier.padding(top=10.dp))}
                    rows.forEach{route->item{Text(route.label+" · "+route.count+" candidates"+if(route.paged)"" else " · single or final page",fontSize=12.sp,color=NexusVisual.muted)}}
                }
                group.errors.toSortedMap().forEach{(page,errors)->
                    item(key="retry:$page"){
                        TextButton(enabled=group.restored&&!group.busy,onClick={
                            details=null;showSources=false;group.retry(listOf(page))
                        }){
                            Text("Retry page "+(page+1))
                        }
                    }
                    errors.forEach{problem->item{
                        Text("Page "+(page+1)+": "+problem,color=MaterialTheme.colorScheme.error,
                            fontSize=12.sp,modifier=Modifier.padding(vertical=4.dp))
                    }}
                }
            }},confirmButton={TextButton(onClick={details=null}){Text("Back to sources")}})
    }
}

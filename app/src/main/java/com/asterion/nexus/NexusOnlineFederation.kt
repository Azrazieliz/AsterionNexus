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

    // A formerly missing earlier route may prove the latest page is a
    // repeat. Books report global provider cursors and games a snapshot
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

    fun video(row:NexusUnifiedEntry):Boolean {
        // A module is not a MIME type. Keep gallery cards out of video
        // presentation, including retained rows with the old ADULT area.
        if(RegistrationMedia.pictureResult(row.web.orEmpty(),row.kind))return false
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
            val creators=row.creators.mapNotNull{row.plain(it)}.distinct()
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

    fun decode(mode:Int,row:JSONObject):NexusUnifiedEntry?{
        val url=row.optString("url")
        if(mode<=2&&RegistrationMedia.pictureResult(url,row.optString("kind")))return null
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
        // Old retries can prove that the newest video/model page repeated.
        // Compute that after folding, not once per earlier page.
        val continuation=if(last>=0&&(mode<=2||mode==AsterionSearchHub.MODELS))
            SearchPageCoverage.hasMore(pages,last) else more
        return View(byKey.values.toList(),last,continuation,errors.toMap(),pages.toMap(),responded,empty,interrupted)
    }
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
    fun initialize(autoStart:Boolean=false){
        if(busy||restored)return
        busy=true;stopped=false;restoreError=""
        val token=++epoch
        job=scope.launch{
            var start=false
            try{
                val result=lanes.withPermit{
                    runInterruptible(Dispatchers.IO){
                        val folded=NexusPublicResults(mode,query)
                        NexusPublicSearchJournal.replay(activity.applicationContext,searchSession,query,mode,folded::replay)
                        folded.view()
                    }
                }
                if(token!=epoch)return@launch
                snapshot=result
                restored=true
                start=autoStart&&result.empty
                stopped=result.interrupted
            }catch(e:CancellationException){if(token==epoch)stopped=true;throw e}
            catch(e:Exception){if(token==epoch)restoreError="Retained search unavailable"}
            finally{if(token==epoch)busy=false}
            if(start&&token==epoch)load(0)
        }
    }
    fun load(page:Int=last+1){
        if(busy||page<0)return
        if(!restored){initialize();return}
        busy=true;stopped=false
        val previous=snapshot
        val token=++epoch
        job=scope.launch{
            try{
                val result=lanes.withPermit{
                    runInterruptible(Dispatchers.IO){
                        val response=AsterionSearchHub.searchForNexus(activity,query,mode,page,searchSession)
                        NexusPublicResults(mode,query,previous).apply{accept(response,page)}.view()
                    }
                }
                if(token!=epoch)return@launch
                snapshot=result
            }catch(e:CancellationException){if(token==epoch)stopped=true;throw e}
            catch(e:Exception){if(token==epoch)snapshot=previous.copy(
                errors=previous.errors+(page to listOf("Provider search unavailable")))}
            finally{if(token==epoch)busy=false}
        }
    }
    fun retry(page:Int){
        if(!restored){initialize();return}
        if(page in errors)load(page)
    }
    fun stop(){
        if(busy){epoch++;job?.cancel();busy=false;stopped=true}
    }
}
private class RetainedWebsitePages(private val activity:Activity,private val query:String,private val mode:Int,
    private val scope:CoroutineScope){
    var rows by mutableStateOf<List<NexusUnifiedEntry>>(emptyList());private set
    var scanned by mutableIntStateOf(0);private set
    var incomplete by mutableIntStateOf(0);private set
    var busy by mutableStateOf(false);private set
    var more by mutableStateOf(true);private set
    var problem by mutableStateOf("");private set
    var stopped by mutableStateOf(false);private set
    private var cursor:SourceIndex.NexusCatalogueCursor?=null
    private var job:Job?=null
    private var epoch=0L
    fun load(reset:Boolean=false){
        if(busy||!more&&!reset)return
        val old=if(reset)null else cursor
        busy=true;problem="";stopped=false
        val token=++epoch
        job=scope.launch{
            try{
                val (slice,partial)=runInterruptible(Dispatchers.IO){
                    val modules=NexusOnlineFederationPolicy.retainedModules(mode)
                    val videoOnly=mode<=2
                    val page=SourceIndex.retainedWebsiteSlice(activity.applicationContext,query,modules,old,64,
                        videoOnly=videoOnly)
                    val count=SourceIndex.status(activity.applicationContext,"ALL").count{
                        (modules==null||it.moduleArea in modules)&&(!videoOnly||RegistrationMedia.videoCatalogue(it))&&
                            (!it.historyComplete||!it.error.isNullOrBlank())
                    }
                    page to count
                }
                if(token!=epoch)return@launch
                incomplete=partial
                check(slice.next==null||slice.next!=old){"Website catalogue cursor did not advance"}
                val incoming=slice.entries.map{it.nexusEntry()}
                rows=NexusOnlineFederationPolicy.merge(if(reset)emptyList()else rows,incoming)
                scanned=(if(reset)0 else scanned)+slice.scanned
                cursor=slice.next;more=cursor!=null
            }catch(e:CancellationException){if(token==epoch)stopped=true;throw e}
            catch(e:Exception){if(token==epoch)problem="Retained website catalogue unavailable"}
            finally{if(token==epoch)busy=false}
        }
    }
    fun stop(){if(busy){epoch++;job?.cancel();busy=false;stopped=true}}
}
@Composable
internal fun NexusOnlineFederation(query:String,mode:Int,session:String,startNew:Boolean,stopEpoch:Int,
    onLaunchConsumed:()->Unit,onBusy:(Boolean)->Unit,onLibraryRefresh:()->Unit,watchRevision:Int=0,
    onSuggestions:()->Unit){
    val activity=LocalContext.current as Activity
    val scope=rememberCoroutineScope()
    val notifyBusy by rememberUpdatedState(onBusy)
    val refresh by rememberUpdatedState(onLibraryRefresh)
    val consumeLaunch by rememberUpdatedState(onLaunchConsumed)
    val lanes=remember{Semaphore(2)}
    val websites=remember(query,mode){RetainedWebsitePages(activity,query,mode,scope)}
    val public=remember(query,mode,session){NexusOnlineFederationPolicy.modes(mode).map{OnlinePages(it,activity,query,scope,lanes,session)}}
    var acquisition by remember{mutableStateOf("")}
    var acquiring by remember{mutableStateOf(false)}
    var filter by rememberSaveable(query,mode,session){mutableStateOf("All sources")}
    var filterMenu by remember{mutableStateOf(false)}
    var details by remember{mutableStateOf<OnlinePages?>(null)}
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
    val retainedRows=union[-1].orEmpty()
    val resultCount=union.values.sumOf{it.size}
    val retainedInterrupted=includesRetained&&NexusOnlineFederationPolicy.coverageInterrupted(
        websites.stopped,websites.problem,websites.incomplete>0)
    val coverageFailures=scopedPublic.count{
        NexusOnlineFederationPolicy.coverageInterrupted(it.stopped,it.restoreError,it.errors.isNotEmpty())
    }+(if(retainedInterrupted)1 else 0)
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
    fun acquire(item:NexusUnifiedEntry){
        if(acquiring)return
        acquiring=true;acquisition="Resolving selected original"
        scope.launch{
            try{acquisition=withContext(Dispatchers.IO){acquireNexusEntry(activity,item)};refresh()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){acquisition=e.message?:"Selected acquisition unavailable"}
            finally{acquiring=false}
        }
    }
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
            Box{
                TextButton(onClick={filterMenu=true}){Text(filter)}
                DropdownMenu(filterMenu,{filterMenu=false}){
                    (listOf("All sources")+listOf("Connected websites").filter{showWebsiteOverview||filter==it}+
                        public.filter{it in publicOverview||filter==NexusOnlineFederationPolicy.label(it.mode)}
                            .map{NexusOnlineFederationPolicy.label(it.mode)}).forEach{choice->
                        DropdownMenuItem(text={Text(choice)},onClick={filter=choice;filterMenu=false})
                    }
                }
            }
            Text(if(resultCount==1)"1 candidate loaded" else "$resultCount candidates loaded",
                fontSize=12.sp,color=NexusVisual.muted,modifier=Modifier.weight(1f))
            // Take only the current session's independent public responses,
            // never the merged catalogue cards or a previous search.
            key(session,query,mode){
                SearchWatchAction(query,mode,watchRevision,public.associate{it.mode to it.hits},live.keys,onSuggestions)
            }
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        if(coverageFailures>0)Text(if(coverageFailures==1)"1 category incomplete · see affected results"
            else "$coverageFailures categories incomplete · see affected results",
            modifier=Modifier.padding(horizontal=8.dp,vertical=3.dp),fontSize=12.sp,color=MaterialTheme.colorScheme.error)
        if(acquisition.isNotBlank())Text(acquisition,modifier=Modifier.padding(8.dp),fontSize=12.sp)
        LazyVerticalStaggeredGrid(columns=StaggeredGridCells.Fixed(2),modifier=Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement=Arrangement.spacedBy(4.dp),verticalItemSpacing=4.dp,contentPadding=PaddingValues(start=6.dp,end=6.dp,bottom=72.dp)){
            if(filter=="Connected websites"||filter=="All sources"&&showWebsiteOverview){
                item(key="retained-heading",span=StaggeredGridItemSpan.FullLine){
                    Column(Modifier.fillMaxWidth().padding(8.dp)){
                        Text("Connected websites · "+retainedRows.size,fontWeight=FontWeight.Medium)
                        Text("Retained catalogue · "+websites.scanned+" entries inspected",fontSize=12.sp,color=NexusVisual.muted)
                        if(websites.incomplete>0)Text("${websites.incomplete} registrations have incomplete history. Live results may include titles not indexed here.",
                            fontSize=12.sp,color=NexusVisual.muted)
                        if(websites.busy)Text("Searching retained catalogue",fontSize=12.sp,color=NexusVisual.muted)
                        if(websites.stopped)Text("Search stopped; matches retained",fontSize=12.sp,color=NexusVisual.muted)
                        if(websites.problem.isNotBlank())Text(websites.problem,color=MaterialTheme.colorScheme.error,fontSize=12.sp)
                        if(!showWebsiteOverview)Text("No matching indexed items",fontSize=12.sp,color=NexusVisual.muted)
                        TextButton(enabled=!websites.busy,onClick={websites.load(true)}){Text("Refresh catalogue search")}
                    }
                }
                items(retainedRows,key={"retained:"+it.web},span={if(NexusOnlineFederationPolicy.video(it))StaggeredGridItemSpan.FullLine else StaggeredGridItemSpan.SingleLane}){item->
                    NexusExternalSearchTile(item){acquire(item)}
                }
                if(websites.more)item(key="retained-more",span=StaggeredGridItemSpan.FullLine){
                    TextButton(onClick={websites.load()},enabled=!websites.busy){Text(if(websites.problem.isNotBlank())"Retry catalogue page" else "More connected website results")}
                }
            }
            if(filter=="All sources"&&!showWebsiteOverview&&publicOverview.isEmpty())item(
                key="all-categories-empty",span=StaggeredGridItemSpan.FullLine){
                Text("No matching candidates in the completed source pages.",
                    modifier=Modifier.padding(12.dp),color=NexusVisual.muted,fontSize=13.sp)
            }
            val displayedPublic=if(filter=="All sources")publicOverview else public
            for(group in displayedPublic){
                val label=NexusOnlineFederationPolicy.label(group.mode)
                if(filter!="All sources"&&filter!=label)continue
                val visible=union[group.mode].orEmpty()
                item(key="public-heading:"+group.mode,span=StaggeredGridItemSpan.FullLine){
                    Column(Modifier.fillMaxWidth().padding(8.dp)){
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Text(label+" · "+visible.size,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
                            if(group.responded>0||group.errors.isNotEmpty())TextButton(onClick={details=group}){Text("Sources")}
                        }
                        if(visible.size<group.hits.size)Text("Shared matches are shown once above.",fontSize=12.sp,color=NexusVisual.muted)
                        if(group.restoreError.isNotBlank())Text(group.restoreError,color=MaterialTheme.colorScheme.error,fontSize=12.sp)
                        else if(group.busy)Text(if(group.restored)"Searching providers" else "Restoring provider receipts",color=NexusVisual.muted,fontSize=12.sp)
                        else if(group.errors.isNotEmpty()){
                            val first=group.errors.keys.minOrNull()?:0
                            Text("Page "+(first+1)+" incomplete"+if(group.errors.size>1)" · "+(group.errors.size-1)+" more affected" else "",
                                color=MaterialTheme.colorScheme.error,fontSize=12.sp)
                        }
                        else if(group.stopped)Text("Search stopped; matches retained",color=NexusVisual.muted,fontSize=12.sp)
                        else if(group.hits.isEmpty()&&!group.more)Text("No matching candidates",color=NexusVisual.muted,fontSize=12.sp)
                        if(NexusOnlineFederationPolicy.needsReceiptRetry(group.restored,group.busy,group.stopped,group.restoreError))
                            TextButton(onClick={group.initialize(autoStart=false)}){Text("Retry retained search")}
                        else if(group.errors.isNotEmpty()){
                            val only=group.errors.keys.singleOrNull()
                            TextButton(enabled=!group.busy,onClick={
                                if(only==null)details=group else group.retry(only)
                            }){Text(if(only==null)"Choose a page to retry" else "Retry incomplete source page")}
                        }
                    }
                }
                items(visible,key={"public:"+group.mode+":"+it.web},span={if(group.mode<=2||NexusOnlineFederationPolicy.video(it))StaggeredGridItemSpan.FullLine else StaggeredGridItemSpan.SingleLane}){item->
                    NexusExternalSearchTile(item){acquire(item)}
                }
                if(group.restored&&group.more)item(key="public-more:"+group.mode,span=StaggeredGridItemSpan.FullLine){
                    TextButton(enabled=!group.busy,onClick={group.load()}){Text(if(group.last<0)"Start or continue "+label.lowercase()+" search" else "More "+label.lowercase()+" results")}
                }
            }
        }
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
                        TextButton(enabled=group.restored&&!group.busy,onClick={details=null;group.retry(page)}){
                            Text("Retry page "+(page+1))
                        }
                    }
                    errors.forEach{problem->item{
                        Text("Page "+(page+1)+": "+problem,color=MaterialTheme.colorScheme.error,
                            fontSize=12.sp,modifier=Modifier.padding(vertical=4.dp))
                    }}
                }
            }},confirmButton={TextButton(onClick={details=null}){Text("Close")}})
    }
}

package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.widget.LinearLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.azrael.pixivdumpsync.*
import com.azrael.galleryflow.GalleryDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Directory of the actual retained following stores. Source-specific account,
 * subscription and backfill commands appear only when requested. */
@Composable
internal fun NexusFollowingPane(area:String,onManageSpecialist:((String)->Unit)?=null,onBack:()->Unit){
    val a=LocalContext.current as Activity
    val scope=rememberCoroutineScope()
    val providers=linkedMapOf("ARTWORK" to "Pixiv","X" to "X","COMICS" to "Comic series",
        "COSPLAY" to "Gallery creators","CREATORS" to "Creator archives","PERFORMERS" to "Tracked names and profiles","KOIKATSU" to "Character assets")
    var refresh by remember{mutableIntStateOf(0)}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)refresh++
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    var message by remember{mutableStateOf("")}
    var search by rememberSaveable{mutableStateOf("")}
    var selectedProvider by rememberSaveable(area){mutableStateOf(if(area=="ALL")"ALL" else area)}
    var specialist by rememberSaveable(area){mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var loading by remember{mutableStateOf(true)}
    var options by remember{mutableStateOf(false)}
    var sourceTools by rememberSaveable{mutableStateOf(false)}
    var add by remember{mutableStateOf(false)}
    var addProvider by remember{mutableStateOf("ARTWORK")}
    var query by remember{mutableStateOf("")}
    data class Subscription(val key:String,val title:String,val detail:String,val provider:String,val live:Boolean?,
        val toggle:((Boolean)->Unit)?=null,val backfill:(()->Unit)?=null,val directoryVisible:Boolean=true)
    var rows by remember{mutableStateOf<List<Subscription>>(emptyList())}
    var selectedKey by rememberSaveable{mutableStateOf<String?>(null)}
    val selected=rows.firstOrNull{it.key==selectedKey}
    fun runAction(action:()->Unit){
        if(busy)return
        busy=true
        scope.launch{
            try{
                withContext(Dispatchers.IO){action()}
                refresh++;message="Request accepted. See acquisition activity for progress."
            }catch(cancelled:CancellationException){throw cancelled}
            catch(e:Exception){message=e.message.orEmpty().take(160)}
            finally{busy=false}
        }
    }
    fun pixivSync(mode:SyncMode,id:String?=null){
        check(AppPower.enabled(a)){"Resume downloads first"}
        check(SessionStore.isLoggedIn(a)){"Connect your Pixiv account first"}
        val intent=Intent(a,SyncForegroundService::class.java).setAction(SyncForegroundService.ACTION_START)
            .putExtra(SyncForegroundService.EXTRA_MODE,mode.name)
            .putExtra(SyncForegroundService.EXTRA_SELECTED_ONLY,id==null)
        if(id!=null)intent.putExtra(SyncForegroundService.EXTRA_TARGET_ARTIST_ID,id)
        a.startForegroundService(intent)
    }
    fun read(provider:String):List<Subscription> = when(provider){
        "ARTWORK"->AppDb(a).use{it.listArtists()}.map{artist->
            Subscription("pixiv:"+artist.userId,artist.label?:("Artist "+artist.userId),
                artist.lastError?:artist.archiveStatus,provider,artist.selected&&artist.liveEnabled,
                {enabled->AppDb(a).use{db->db.setArtistSelected(artist.userId,enabled);db.setArtistLiveEnabled(artist.userId,enabled)};if(enabled)Scheduler.ensure(a)},
                {pixivSync(SyncMode.BACKFILL,artist.userId)})
        }
        "X"->XPhotoQueue(a).use{it.allSources()}.map{source->
            Subscription("x:"+source.url,"@"+source.handle,source.error?:source.state,provider,source.enabled&&source.liveEnabled,
                {enabled->XPhotoQueue(a).use{it.setMode(source.url,"live_enabled",enabled)};XPhotoScheduler.ensure(a)},
                {check(AppPower.enabled(a)){"Resume downloads first"};XPhotoEngine.startSourceBackfill(a,source.url)})
        }
        "COMICS"->ChapterQueue(a).use{it.list()}.map{job->
            Subscription("comic:"+job.id,job.title,job.error?:job.state,provider,job.syncEnabled,
                {enabled->ChapterQueue(a).use{it.setSync(job.id,enabled)};if(enabled)ChapterRecovery.ensure(a)},
                {check(AppPower.enabled(a)){"Resume downloads first"};ChapterQueue(a).use{it.retry(job.id)};ChapterArchives.start(a)})
        }
        // A provider site/selected album is not a followed creator.
        // Preserve those records in the gallery specialist; don't project them
        // into this directory. Search history is likewise not a follow.
        "COSPLAY"->GalleryDb(a).use{it.listEntities()}.filter{entity->
            entity.selected && !CosplayGalleryVisibility.hasGalleryCards(entity.kind) &&
                !ProviderRetirement.isRetired(entity.canonicalUrl)
        }.map{entity->
            Subscription("gallery:"+entity.source+":"+entity.entityId,entity.displayName,"Gallery creator",provider,entity.liveEnabled)
        }
        "CREATORS"->CreatorArchiveStore.list(a).map{creator->
            Subscription("archive:"+creator.url,creator.name.ifBlank{creator.id},
                "Saved creator archive",provider,null)
        }
        "PERFORMERS"->NameWatchDb(a).use{it.list()}
            .distinctBy{it.name.trim().lowercase(java.util.Locale.ROOT) to it.source}.map{watch->
                Subscription("tracked:"+watch.id,watch.name,
                    if(watch.source.isBlank())"Name matches · unverified" else "Saved profile · verify attribution in its specialist",
                    provider,null,directoryVisible=false)
            }
        "KOIKATSU"->KoikatsuFollowDb(a).use{it.follows()}.map{follow->
            Subscription("asset:"+follow.name,follow.name,"Character asset creator",provider,follow.enabled)
        }
        else->emptyList()
    }
    LaunchedEffect(refresh,area,specialist){
        if(specialist.isNotEmpty())return@LaunchedEffect
        loading=true
        try{
            val result=withContext(Dispatchers.IO){
                val failures=mutableListOf<String>()
                val choices=if(area=="ALL")providers.keys.toList() else listOf(area)
                val entries=choices.flatMap{provider->
                    runCatching{read(provider)}.getOrElse{failures.add(providers[provider]?:provider);emptyList()}
                }.distinctBy{it.key}.sortedBy{it.title.lowercase(java.util.Locale.ROOT)}
                entries to failures
            }
            rows=result.first
            if(result.second.isNotEmpty())message="Unavailable: "+result.second.joinToString(", ")
        }catch(e:CancellationException){throw e}
        catch(e:Exception){message="Following unavailable"}
        finally{loading=false}
    }
    fun back(){
        if(specialist.isNotEmpty()){specialist="";refresh++}
        else onBack()
    }
    BackHandler{back()}
    fun manage(provider:String){
        selectedKey=null
        when(provider){
            "COSPLAY"->if(onManageSpecialist!=null)onManageSpecialist(AcquisitionModule.Cosplay.route)
                else specialist=provider
            "CREATORS"->specialist=provider
            "KOIKATSU"->if(onManageSpecialist!=null)onManageSpecialist(AcquisitionModule.Assets.route) else specialist=provider
            "PERFORMERS"->if(onManageSpecialist!=null)onManageSpecialist(AcquisitionModule.Models.route) else specialist=provider
            "ARTWORK"->a.startActivity(Intent(a,LoginActivity::class.java))
            "X"->a.startActivity(Intent(a,com.azrael.galleryflow.SiteLoginActivity::class.java)
                .putExtra(com.azrael.galleryflow.SiteLoginActivity.EXTRA_URL,"https://x.com/"))
        }
    }
    if(specialist.isNotEmpty()){
        Column(Modifier.fillMaxSize()){
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                IconButton(onClick={back()}){NexusActionMark("Back",NexusVisual.silver,20,"Back to follows")}
                Text(providers[specialist]?:specialist,modifier=Modifier.weight(1f),color=NexusVisual.text)
                if(specialist in setOf("COSPLAY","CREATORS"))
                    IconButton(onClick={refresh++}){NexusActionMark("More",NexusVisual.silver,20,"Refresh provider")}
            }
            Box(Modifier.weight(1f).fillMaxWidth()){
                key(specialist,refresh){
                    when(specialist){
                        "PERFORMERS"->NexusAcquisitionModule(AcquisitionModule.Models)
                        "KOIKATSU"->NexusAcquisitionModule(AcquisitionModule.Assets)
                        else->AndroidView(factory={context->LinearLayout(context).apply{
                            orientation=LinearLayout.VERTICAL
                            if(specialist=="COSPLAY")AsterionUnifiedFollowing.kyora(a,this,{refresh++},true)
                            else CreatorArchiveUi.render(a,this)
                        }},modifier=Modifier.fillMaxSize().verticalScroll(rememberScrollState()))
                    }
                }
            }
        }
        return
    }
    val shown=rows.filter{if(selectedProvider=="ALL")it.directoryVisible else it.provider==selectedProvider}
        .filter{search.isBlank()||it.title.contains(search.trim(),true)}
    Column(Modifier.fillMaxSize().padding(horizontal=12.dp,vertical=4.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick={back()}){NexusActionMark("Back",NexusVisual.silver,20,"Back")}
            OutlinedTextField(search,{search=it},placeholder={Text("Filter followed creators")},singleLine=true,
                modifier=Modifier.weight(1f),shape=RoundedCornerShape(24.dp))
            IconButton(onClick={options=true}){NexusActionMark("More",NexusVisual.silver,20,"Creator directory options")}
            DropdownMenu(expanded=options,onDismissRequest={options=false}){
                DropdownMenuItem(text={Text("Follow creator or series")},onClick={options=false;query="";addProvider=if(selectedProvider in setOf("ARTWORK","X","COMICS"))selectedProvider else "ARTWORK";add=true})
                if(area=="ALL")DropdownMenuItem(text={Text("All followed creators")},onClick={options=false;selectedProvider="ALL"})
                if(area=="ALL")providers.forEach{(id,label)->
                    DropdownMenuItem(text={Text("Show "+label)},onClick={options=false;selectedProvider=id})
                }
                HorizontalDivider()
                DropdownMenuItem(text={Text("Source tools")},onClick={options=false;sourceTools=true})
                DropdownMenuItem(text={Text("Refresh")},onClick={options=false;refresh++})
            }
        }
        if(loading||busy)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        if(message.isNotEmpty())Text(message,style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(vertical=4.dp))
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(vertical=8.dp)){
            items(shown,key={it.key}){row->
                Row(Modifier.fillMaxWidth().clickable{selectedKey=row.key}.padding(vertical=13.dp,horizontal=6.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(row.title,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(if(row.provider=="PERFORMERS")row.detail else providers[row.provider]?:row.provider,
                            color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                        if(row.live!=null)Text(if(row.live)"Following · automatic sync" else "Following · sync paused",
                            color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                    }
                    NexusActionMark("Chevron",NexusVisual.muted,14)
                }
                HorizontalDivider(color=NexusVisual.border.copy(alpha=.45f))
            }
            if(shown.isEmpty()&&!loading)item{
                Column(Modifier.fillMaxWidth().padding(12.dp)){
                    Text(if(search.isNotBlank())"No matching followed creators"
                        else if(selectedProvider=="PERFORMERS")"No saved names or profiles"
                        else "No followed creators in this scope",color=NexusVisual.muted)
                    if(search.isNotBlank())TextButton(onClick={search=""}){Text("Clear filter")}
                    else TextButton(onClick={query="";addProvider=if(selectedProvider in providers)selectedProvider else "ARTWORK";add=true}){
                        Text("Find or follow a creator")
                    }
                }
            }
        }
    }
    if(sourceTools){
        fun open(action:()->Unit){sourceTools=false;action()}
        AlertDialog(onDismissRequest={sourceTools=false},title={Text("Source tools")},
            text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){
                Text("Accounts and specialist workflows are separate from followed creators.",
                    color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                TextButton(onClick={open{manage("ARTWORK")}}){Text("Pixiv account")}
                // Reuse the authorized, cancellable account-list importer.
                // This does not start image acquisition or replace old follows.
                AndroidView(factory={context->LinearLayout(context).apply{
                    orientation=LinearLayout.VERTICAL
                    PixivUnifiedFeatures.importControl(a,this){refresh++}
                }},modifier=Modifier.fillMaxWidth())
                TextButton(enabled=!busy,onClick={open{runAction{pixivSync(SyncMode.LIVE)}}}){
                    Text("Sync new Pixiv works")
                }
                TextButton(enabled=!busy,onClick={open{runAction{pixivSync(SyncMode.BACKFILL)}}}){
                    Text("Backfill Pixiv follows")
                }
                TextButton(onClick={open{manage("X")}}){Text("X account")}
                TextButton(onClick={open{a.startActivity(Intent(a,XFollowingImportActivity::class.java))}}){
                    Text("Import X follows")
                }
                TextButton(enabled=!busy,onClick={open{runAction{
                    check(AppPower.enabled(a)){"Resume downloads first"}
                    XPhotoScheduler.ensure(a);XPhotoEngine.start(a)
                }}}){Text("Sync new X photos")}
                TextButton(onClick={open{manage("COSPLAY")}}){Text("Gallery source settings")}
                TextButton(onClick={open{manage("CREATORS")}}){Text("Creator archive search")}
                TextButton(onClick={open{manage("PERFORMERS")}}){Text("Tracked names and profiles")}
                TextButton(onClick={open{manage("KOIKATSU")}}){Text("Character asset settings")}
            }},confirmButton={TextButton(onClick={sourceTools=false}){Text("Close")}})
    }
    selected?.let{row->
        AlertDialog(onDismissRequest={selectedKey=null},title={Text(row.title,maxLines=2)},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(providers[row.provider]?:row.provider,color=NexusVisual.muted)
                if(row.detail.isNotBlank())Text(row.detail)
                if(row.toggle!=null&&row.live!=null)Row(verticalAlignment=Alignment.CenterVertically){
                    Text("Automatic live sync",modifier=Modifier.weight(1f))
                    Switch(checked=row.live,enabled=!busy,onCheckedChange={enabled->runAction{row.toggle.invoke(enabled)}})
                }
                if(row.backfill!=null)TextButton(enabled=!busy,onClick={
                    runAction{check(NexusCloudPublication.canPublish(a)){"Connect TeraBox first"};row.backfill.invoke()}
                }){Text("Backfill existing works")}
                if(row.provider in setOf("COSPLAY","CREATORS","KOIKATSU","PERFORMERS"))
                    TextButton(onClick={manage(row.provider)}){Text("Manage following")}
            }},confirmButton={TextButton(onClick={selectedKey=null}){Text("Close")}})
    }
    if(add){
        var sourceMenu by remember{mutableStateOf(false)}
        AlertDialog(onDismissRequest={add=false},title={Text("Follow creator or series")},
            text={Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
                Box{
                    TextButton(onClick={sourceMenu=true}){Text(providers[addProvider]?:addProvider)}
                    DropdownMenu(expanded=sourceMenu,onDismissRequest={sourceMenu=false}){
                        providers.forEach{(id,label)->DropdownMenuItem(text={Text(label)},onClick={
                            sourceMenu=false;addProvider=id
                        })}
                    }
                }
                if(addProvider in setOf("ARTWORK","X","COMICS"))OutlinedTextField(query,{query=it},
                    label={Text(when(addProvider){"ARTWORK"->"Artist ID / profile";"X"->"Handle / profile";else->"Complete comic series URL"})},
                    modifier=Modifier.fillMaxWidth(),singleLine=true)
                else Text("Use the existing provider's creator search and follow controls.")
            }},confirmButton={TextButton(enabled=!busy&&(query.isNotBlank()||addProvider !in setOf("ARTWORK","X","COMICS")),onClick={
                val provider=addProvider
                val value=query.trim()
                add=false
                if(provider !in setOf("ARTWORK","X","COMICS"))manage(provider)
                else runAction{
                    check(AppPower.enabled(a)){"Resume downloads first"}
                    check(NexusCloudPublication.canPublish(a)){"Connect TeraBox first"}
                    when(provider){
                        "ARTWORK"->{val ids=InputParser.parseUserIds(value);require(ids.isNotEmpty()){"Enter a valid artist ID"};AppDb(a).use{db->ids.forEach{db.addArtist(it)}}}
                        "X"->{val url=if(value.startsWith("@"))"https://x.com/"+value.drop(1) else if(value.matches(Regex("[A-Za-z0-9_]{1,15}")))"https://x.com/"+value else value;check(XPhotoQueue(a).use{it.addSource(url)}){"Invalid or already followed account"};XPhotoScheduler.ensure(a)}
                        else->{require(SourceIndexParser.safe(value)&&!ChapterScraper.isSingleChapter(value)){"Select the complete series"};val title=android.net.Uri.parse(value).lastPathSegment.orEmpty().replace('-',' ').ifBlank{"Comic"};check(ChapterQueue(a).use{it.enqueue(value,title)}){"Already followed"};ChapterArchives.start(a)}
                    }
                }
            }){Text(if(addProvider in setOf("ARTWORK","X","COMICS"))"Follow" else "Continue")}},
            dismissButton={TextButton(onClick={add=false}){Text("Cancel")}})
    }
}

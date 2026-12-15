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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Rebind the visible directory and creator tiles on an actual preference
 * transition, including changes while a panel remains attached. */
@Composable
internal fun nexusCreatorPreviewsEnabled():Boolean {
    val app=LocalContext.current.applicationContext
    val settings=remember(app){app.getSharedPreferences("asterion_display",0)}
    var enabled by remember(app){mutableStateOf(NocturneDesign.showPreviews(app))}
    DisposableEffect(settings){
        val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener{_,key->
            if(key==null||key=="previews")enabled=NocturneDesign.showPreviews(app)
        }
        settings.registerOnSharedPreferenceChangeListener(listener)
        enabled=NocturneDesign.showPreviews(app)
        onDispose{settings.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    return enabled
}

/** Directory of the actual retained following stores. Source-specific account,
 * subscription and backfill commands appear only when requested. */
@Composable
internal fun NexusFollowingPane(area:String,onManageSpecialist:((String)->Unit)?=null,onBack:()->Unit){
    val a=LocalContext.current as Activity
    val previewsEnabled=nexusCreatorPreviewsEnabled()
    val scope=rememberCoroutineScope()
    val providers=linkedMapOf("ARTWORK" to "Pixiv","X" to "X","COMICS" to "Comic series",
        "COSPLAY" to "Gallery accounts","PERFORMERS" to "Models","KOIKATSU" to "Character assets")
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
    var xAccount by rememberSaveable(area){mutableStateOf<String?>(null)}
    var exactLocalWatch by rememberSaveable(area){mutableStateOf<String?>(null)}
    var xAccounts by remember{mutableStateOf<List<XRetainedFollowingAccount>>(emptyList())}
    var xObservation by remember{mutableStateOf<XRetainedFollowingAccount?>(null)}
    var busy by remember{mutableStateOf(false)}
    var loading by remember{mutableStateOf(true)}
    var options by remember{mutableStateOf(false)}
    var sourceTools by rememberSaveable{mutableStateOf(false)}
    var add by rememberSaveable(area){mutableStateOf(false)}
    var addProvider by rememberSaveable(area){mutableStateOf(if(area in providers)area else "ARTWORK")}
    var query by rememberSaveable(area){mutableStateOf("")}
    val sources=remember(a){NexusFollowingSources(a.applicationContext)}
    var markerTitle by rememberSaveable(selectedProvider,search,xAccount,exactLocalWatch){mutableStateOf("")}
    var markerKey by rememberSaveable(selectedProvider,search,xAccount,exactLocalWatch){mutableStateOf("")}
    var backwards by rememberSaveable(selectedProvider,search,xAccount,exactLocalWatch){mutableStateOf(false)}
    val edge=if(markerKey.isEmpty())null else NexusFollowingWindow.Key(markerTitle,markerKey)
    var page by remember(selectedProvider,search,xAccount,exactLocalWatch,edge,backwards){
        mutableStateOf<NexusFollowingWindow.Page<NexusFollowRow>?>(null)
    }
    var unavailable by remember{mutableStateOf("")}
    var selectedKey by rememberSaveable{mutableStateOf<String?>(null)}
    val selected=page?.rows?.firstOrNull{it.key==selectedKey}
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
    val listState=androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(selectedProvider,search,xAccount,edge,backwards,exactLocalWatch){
        listState.scrollToItem(0)
    }
    LaunchedEffect(refresh,area,specialist,xAccount,selectedProvider,search,edge,backwards,previewsEnabled,exactLocalWatch){
        if(specialist.isNotEmpty())return@LaunchedEffect
        loading=true
        unavailable=""
        val account=xAccount
        val chosen=selectedProvider
        val term=search
        val reverse=backwards
        val target=exactLocalWatch?.takeIf{chosen=="X"&&account==null}
        try{
            if(term.isNotEmpty())kotlinx.coroutines.delay(180L)
            val result=withContext(Dispatchers.IO){
                val job=coroutineContext
                val failures=mutableListOf<String>()
                val window=NexusFollowingWindow<NexusFollowRow>(term,edge,reverse)
                val choices=if(chosen=="ALL")providers.keys.filterNot{it=="PERFORMERS"} else listOf(chosen)
                for(provider in choices){
                    job.ensureActive()
                    try{
                        val candidate=NexusFollowingWindow<NexusFollowRow>(term,edge,reverse)
                        sources.read(provider,candidate,account,target){job.ensureActive()}
                        window.merge(candidate)
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){failures.add(providers[provider]?:provider)}
                }
                val accounts=if(area=="ALL"||area=="X")try{
                    XPhotoQueue(a).use{it.retainedFollowingAccounts()}
                }catch(_:Exception){failures.add("X account observations");emptyList()}else emptyList()
                val visible=window.page()
                val hydrated=if(!previewsEnabled||visible.rows.none{it.artist!=null})visible else
                    AppDb(a).use{db->
                        visible.copy(rows=visible.rows.map{row->
                            job.ensureActive()
                            val artist=row.artist
                            if(artist==null)row else{
                                check(SessionStore.verifiedAccount(a)==artist.pixivAccount)
                                val full=checkNotNull(db.artist(artist.userId))
                                check(full.pixivAccount==artist.pixivAccount)
                                row.copy(artist=full)
                            }
                        })
                    }
                Triple(hydrated,failures,accounts)
            }
            if(edge!=null&&result.first.rows.isEmpty()&&result.first.total>0){
                markerKey="";markerTitle="";backwards=false
                return@LaunchedEffect
            }
            page=result.first
            xAccounts=result.third
            xObservation=result.third.firstOrNull{it.id==account}
            if(result.second.isNotEmpty())unavailable="Unavailable: "+result.second.joinToString(", ")
        }catch(e:CancellationException){throw e}
        catch(_:Exception){page=null;unavailable="Following changed or is unavailable. Refresh to try again."}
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
                if(specialist=="COSPLAY")
                    IconButton(onClick={refresh++}){NexusActionMark("More",NexusVisual.silver,20,"Refresh provider")}
            }
            Box(Modifier.weight(1f).fillMaxWidth()){
                key(specialist,refresh){
                    when(specialist){
                        "ARTWORK"->NexusAcquisitionModule(AcquisitionModule.Pixiv)
                        "PERFORMERS"->NexusAcquisitionModule(AcquisitionModule.Models)
                        "KOIKATSU"->NexusAcquisitionModule(AcquisitionModule.Assets)
                        else->AndroidView(factory={context->LinearLayout(context).apply{
                            orientation=LinearLayout.VERTICAL
                            AsterionUnifiedFollowing.kyora(a,this,{refresh++},true)
                        }},modifier=Modifier.fillMaxSize().verticalScroll(rememberScrollState()))
                    }
                }
            }
        }
        return
    }
    fun follow(){
        query=""
        // A scoped Models, Gallery or Asset action must use its own editor,
        // not the Pixiv account fallback of the general-purpose form.
        if(selectedProvider in setOf("PERFORMERS","COSPLAY","KOIKATSU"))manage(selectedProvider)
        else{
            addProvider=if(selectedProvider in providers)selectedProvider else "ARTWORK"
            add=true
        }
    }
    val shown=page?.rows.orEmpty()
    fun move(row:NexusFollowRow,previous:Boolean){
        val key=NexusFollowingWindow.Key.of(row.title,row.key)
        selectedKey=null
        markerTitle=key.folded;markerKey=key.identity;backwards=previous
    }
    Column(Modifier.fillMaxSize().padding(horizontal=12.dp,vertical=4.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick={back()}){NexusActionMark("Back",NexusVisual.silver,20,"Back")}
            OutlinedTextField(search,{selectedKey=null;exactLocalWatch=null;search=it},placeholder={Text("Filter following")},singleLine=true,
                modifier=Modifier.weight(1f),shape=RoundedCornerShape(24.dp))
            IconButton(onClick={options=true}){NexusActionMark("More",NexusVisual.silver,20,"Following options")}
            DropdownMenu(expanded=options,onDismissRequest={options=false}){
                DropdownMenuItem(text={Text(when(selectedProvider){
                    "PERFORMERS"->"Track a model or profile"
                    "COSPLAY"->"Follow a gallery"
                    "KOIKATSU"->"Follow character assets"
                    else->"Follow account or series"
                })},onClick={options=false;follow()})
                if(area=="ALL")DropdownMenuItem(text={Text("All following")},onClick={options=false;selectedKey=null;exactLocalWatch=null;selectedProvider="ALL";xAccount=null})
                if(area=="ALL")providers.forEach{(id,label)->
                    DropdownMenuItem(text={Text(if(id=="X")"Local X tracking" else "Show "+label)},onClick={options=false;selectedKey=null;exactLocalWatch=null;selectedProvider=id;xAccount=null})
                }
                if(area=="X"||area=="ALL"){
                    if(area=="X")DropdownMenuItem(text={Text("Local X tracking")},onClick={options=false;selectedKey=null;exactLocalWatch=null;xAccount=null})
                    xAccounts.forEach{account->
                        DropdownMenuItem(text={Text("@"+account.handle+" · retained Following ("+account.observed+")")},onClick={
                            options=false;exactLocalWatch=null;selectedProvider="X";selectedKey=null;xAccount=account.id
                        })
                    }
                }
                HorizontalDivider()
                DropdownMenuItem(text={Text("Source tools")},onClick={options=false;sourceTools=true})
                DropdownMenuItem(text={Text("Refresh")},onClick={options=false;refresh++})
            }
        }
        if(loading||busy)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        if(selectedProvider=="X"&&xAccount!=null)xObservation?.takeIf{it.id==xAccount}?.let{observed->
            Text("@"+observed.handle+" · "+observed.observed+(observed.total?.let{" / "+it}?:"")+" observed · "+
                (if(observed.inProgress)"Import in progress" else if(observed.complete)"Retained complete import" else "Incomplete retained import"),
                style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted,modifier=Modifier.padding(vertical=4.dp))
        }
        if(message.isNotEmpty())Text(message,style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(vertical=4.dp))
        if(unavailable.isNotBlank())Row(verticalAlignment=Alignment.CenterVertically){
            Text(unavailable,modifier=Modifier.weight(1f),color=NexusVisual.muted)
            TextButton(onClick={refresh++}){Text("Retry")}
        }
        if(exactLocalWatch!=null)TextButton(onClick={selectedKey=null;exactLocalWatch=null}){Text("All local X watches")}
        page?.takeIf{it.rows.isNotEmpty()&&(it.previous||it.next)}?.let{current->
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                TextButton(enabled=current.previous&&!loading&&!busy,onClick={move(shown.first(),true)}){Text("Previous")}
                Text("${current.preceding+1}–${current.preceding+shown.size} of ${current.total}"+
                    if(unavailable.isBlank())"" else " available",color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                TextButton(enabled=current.next&&!loading&&!busy,onClick={move(shown.last(),false)}){Text("Next")}
            }
        }
        LazyColumn(Modifier.weight(1f),state=listState,contentPadding=PaddingValues(vertical=8.dp)){
            items(shown,key={it.key}){row->
                Column(Modifier.fillMaxWidth().padding(vertical=10.dp,horizontal=6.dp)){
                    Column(Modifier.fillMaxWidth().clickable{selectedKey=row.key}.padding(vertical=3.dp)){
                        Text(row.title,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(if(row.provider=="PERFORMERS"||row.legacyArtist!=null||row.xMember!=null||row.provider=="X")row.detail else providers[row.provider]?:row.provider,
                            color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                        if(row.live!=null)Text(if(row.live)"Following · automatic sync" else "Following · sync paused",
                            color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                    }
                    if(!previewsEnabled && (row.artist!=null||row.xSource!=null)){
                        Text("Previews hidden",color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                    }else{
                        row.artist?.let{artist->
                            key(artist.pixivAccount,artist.userId,artist.previewJson){
                                AndroidView(factory={context->LinearLayout(context).apply{
                                    orientation=LinearLayout.VERTICAL
                                    PixivUnifiedFeatures.artworkStrip(a,this,artist)
                                }},modifier=Modifier.fillMaxWidth())
                            }
                        }
                        row.xSource?.let{NexusXFollowingArtwork(a,it)}
                    }
                }
                HorizontalDivider(color=NexusVisual.border.copy(alpha=.45f))
            }
            if(shown.isEmpty()&&!loading&&unavailable.isBlank())item{
                Column(Modifier.fillMaxWidth().padding(12.dp)){
                    Text(if(search.isNotBlank())"No matching accounts or series"
                        else if(selectedProvider=="PERFORMERS")"No saved names or profiles"
                        else "Nothing followed in this source",color=NexusVisual.muted)
                    if(search.isNotBlank())TextButton(onClick={search=""}){Text("Clear filter")}
                    else TextButton(onClick={follow()}){
                        Text("Find or follow an account")
                    }
                }
            }
        }
    }
    if(sourceTools){
        fun open(action:()->Unit){sourceTools=false;action()}
        var toolsFor by rememberSaveable(selectedProvider){mutableStateOf(selectedProvider)}
        AlertDialog(onDismissRequest={sourceTools=false},title={Text(providers[toolsFor]?:"Source tools")},
            text={Column(Modifier.heightIn(max=400.dp).verticalScroll(rememberScrollState())){
                if(toolsFor=="ALL"){
                    providers.forEach{(id,title)->
                        TextButton(onClick={toolsFor=id}){Text(title)}
                    }
                }else{
                    if(selectedProvider=="ALL")TextButton(onClick={toolsFor="ALL"}){Text("‹  All sources")}
                    when(toolsFor){
                        "ARTWORK"->{
                            val connected=SessionStore.verifiedAccount(a)
                            TextButton(onClick={open{manage("ARTWORK")}}){
                                Text(if(connected==null)"Connect Pixiv" else "Manage account")
                            }
                            if(connected!=null){
                                TextButton(onClick={open{
                                    if(onManageSpecialist!=null)onManageSpecialist(AcquisitionModule.Pixiv.route)
                                    else specialist="ARTWORK"
                                }}){Text("Artists, artwork and sync settings")}
                                // Import only subscriptions, not original images.
                                key(connected){
                                    AndroidView(factory={context->LinearLayout(context).apply{
                                        orientation=LinearLayout.VERTICAL
                                        PixivUnifiedFeatures.importControl(a,this){refresh++}
                                    }},modifier=Modifier.fillMaxWidth())
                                }
                                HorizontalDivider()
                                TextButton(enabled=!busy,onClick={open{runAction{sources.pixivSync(SyncMode.LIVE,expectedOwner=connected)}}}){
                                    Text("Sync new Pixiv works")
                                }
                                TextButton(enabled=!busy,onClick={open{runAction{sources.pixivSync(SyncMode.BACKFILL,expectedOwner=connected)}}}){
                                    Text("Backfill Pixiv follows")
                                }
                                TextButton(enabled=!busy,onClick={open{runAction{
                                    check(AppPower.enabled(a)){"Resume downloads first"}
                                    check(SessionStore.verifiedAccount(a)==connected){"Reconnect the original Pixiv account first"}
                                    a.startForegroundService(Intent(a,SyncForegroundService::class.java)
                                        .setAction(SyncForegroundService.ACTION_RECOVER_BACKFILLS)
                                        .putExtra(SyncForegroundService.EXTRA_PIXIV_ACCOUNT,connected))
                                }}}){Text("Resume retained Pixiv backfills")}
                            }else Text("Reconnect the original account to import follows or resume an archive.")
                        }
                        "X"->{
                            TextButton(onClick={open{manage("X")}}){Text("X account")}
                            TextButton(onClick={open{a.startActivity(Intent(a,XFollowingImportActivity::class.java))}}){
                                Text("Import X follows")
                            }
                            TextButton(enabled=!busy,onClick={open{runAction{
                                check(AppPower.enabled(a)){"Resume downloads first"}
                                XPhotoScheduler.ensure(a);XPhotoEngine.start(a)
                            }}}){Text("Sync local public X watches")}
                        }
                        "COMICS"->TextButton(onClick={open{query="";addProvider="COMICS";add=true}}){Text("Follow a series")}
                        "COSPLAY"->TextButton(onClick={open{manage("COSPLAY")}}){Text("Gallery source settings")}
                        "PERFORMERS"->TextButton(onClick={open{manage("PERFORMERS")}}){Text("Tracked names and profiles")}
                        "KOIKATSU"->TextButton(onClick={open{manage("KOIKATSU")}}){Text("Character asset settings")}
                    }
                }
            }},confirmButton={TextButton(onClick={sourceTools=false}){Text("Close")}})
    }
    selected?.let{row->
        AlertDialog(onDismissRequest={selectedKey=null},title={Text(row.title,maxLines=2)},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(providers[row.provider]?:row.provider,color=NexusVisual.muted)
                if(row.detail.isNotBlank())Text(row.detail)
                row.legacyArtist?.let{legacy->
                    Text("Attach this retained subscription to the connected Pixiv account. Sync remains paused.")
                    TextButton(enabled=!busy&&SessionStore.verifiedAccount(a)!=null,onClick={
                        val owner=SessionStore.verifiedAccount(a)
                        selectedKey=null;runAction{PixivProfileAdmission.save(a,owner,listOf(legacy.userId),PixivProfileAdmission.Mode.ADOPT_PAUSED)}
                    }){Text("Attach to connected account")}
                }
                row.xMember?.let{member->
                    Text("This is an observed Following identity. Public photo tracking is a separate device-local subscription.")
                    TextButton(enabled=!busy,onClick={
                        val observed=member
                        scope.launch{
                            busy=true
                            try{
                                val local=withContext(Dispatchers.IO){XPhotoQueue(a).use{it.preparePublicWatch(observed)}}
                                search="";xAccount=null;selectedProvider="X";exactLocalWatch=local
                                selectedKey="x:"+local;refresh++
                            }catch(cancelled:CancellationException){throw cancelled}
                            catch(e:Exception){message=e.message.orEmpty().take(160)}
                            finally{busy=false}
                        }
                    }){Text(if(member.localSource==null)"Create paused public watch" else "Open local public tracking")}
                }
                if(row.toggle!=null&&row.live!=null)Row(verticalAlignment=Alignment.CenterVertically){
                    Text(if(row.provider=="X")"Local public live sync" else "Automatic live sync",modifier=Modifier.weight(1f))
                    Switch(checked=row.live,enabled=!busy,onCheckedChange={enabled->runAction{row.toggle.invoke(enabled)}})
                }
                if(row.backfill!=null)TextButton(enabled=!busy,onClick={
                    runAction{check(NexusCloudPublication.canPublish(a)){"Connect TeraBox first"};row.backfill.invoke()}
                }){Text("Backfill existing works")}
                if(row.provider in setOf("COSPLAY","KOIKATSU","PERFORMERS"))
                    TextButton(onClick={manage(row.provider)}){Text("Manage following")}
            }},confirmButton={TextButton(onClick={selectedKey=null}){Text("Close")}})
    }
    if(add){
        var sourceMenu by remember{mutableStateOf(false)}
        AlertDialog(onDismissRequest={add=false},title={Text("Follow account or series")},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Box{
                    TextButton(onClick={sourceMenu=true}){Text(providers[addProvider]?:addProvider)}
                    DropdownMenu(expanded=sourceMenu,onDismissRequest={sourceMenu=false}){
                        providers.forEach{(id,label)->DropdownMenuItem(text={Text(label)},onClick={
                            sourceMenu=false;if(addProvider!=id)query="";addProvider=id
                        })}
                    }
                }
                if(addProvider in setOf("ARTWORK","X","COMICS"))OutlinedTextField(query,{query=it},
                    label={Text(when(addProvider){"ARTWORK"->"Artist ID / profile";"X"->"Handle / profile";else->"Complete comic series URL"})},
                    modifier=Modifier.fillMaxWidth(),singleLine=true)
                else Text("Use the selected source's search and follow controls.")
                if(addProvider=="ARTWORK")Text("Check profiles with Pixiv. New artists start paused.",color=NexusVisual.muted)
                if(addProvider=="X")Text("Verify the public X profile. New watches start paused.",color=NexusVisual.muted)
            }},confirmButton={TextButton(enabled=!busy&&(query.isNotBlank()||addProvider !in setOf("ARTWORK","X","COMICS")),onClick={
                val provider=addProvider
                val owner=if(provider=="ARTWORK")SessionStore.verifiedAccount(a) else null
                val value=query.trim()
                add=false
                if(provider !in setOf("ARTWORK","X","COMICS"))manage(provider)
                else runAction{
                    when(provider){
                        "ARTWORK"->{val ids=InputParser.parseUserIds(value);require(ids.isNotEmpty()){"Enter a valid artist ID"};PixivProfileAdmission.save(a,owner,ids)}
                        "X"->{val url=if(value.startsWith("@"))"https://x.com/"+value.drop(1) else if(value.matches(Regex("[A-Za-z0-9_]{1,15}")))"https://x.com/"+value else value;XProfileAdmission.save(a,url,false,false)}
                        else->{check(AppPower.enabled(a)){"Resume downloads first"};check(NexusCloudPublication.canPublish(a)){"Connect TeraBox first"};require(SourceIndexParser.safe(value)&&BookEntryPolicy.series(value)){"Select the complete series"};val title=android.net.Uri.parse(value).lastPathSegment.orEmpty().replace('-',' ').ifBlank{"Comic"};check(ChapterQueue(a).use{it.enqueue(value,title,follow=true)}){"Already followed or unavailable"};ChapterRecovery.ensure(a);ChapterArchives.start(a)}
                    }
                }
            }){Text(if(addProvider in setOf("ARTWORK","X","COMICS"))"Follow" else "Continue")}},
            dismissButton={TextButton(onClick={add=false}){Text("Cancel")}})
    }
}

// This is attached only to a currently composed account row. Numeric
// subscriptions share the identity-bound cache with the specialist screen.
@Composable
private fun NexusXFollowingArtwork(a:Activity,source:XSourceRecord){
    var profile by remember(source.url,source.handle,source.userId){mutableStateOf<XCreatorProfiles.Profile?>(null)}
    DisposableEffect(source.url,source.handle,source.userId){
        var attached=true
        XCreatorProfiles.load(a,source.handle,source.userId){if(attached)profile=it}
        onDispose{attached=false}
    }
    val observed=profile
    if(observed==null){
        Text("Loading account artwork",color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
    }else if(observed.photos.isEmpty()){
        Text(if(observed.error!=null)"Artwork previews unavailable" else "No accessible artwork",
            color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
    }else{
        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp),
            contentPadding=PaddingValues(vertical=6.dp)){
            items(observed.photos,key={it}){url->
                var state by remember(url){mutableStateOf(RemotePreviewState.LOADING)}
                Box(Modifier.width(104.dp).height(126.dp),contentAlignment=Alignment.Center){
                    AndroidView(factory={context->android.widget.ImageView(context).apply{
                        scaleType=android.widget.ImageView.ScaleType.FIT_CENTER
                        contentDescription="Artwork from @"+source.handle
                        RemoteImageLoader.load(a,this,url,"https://x.com/"+source.handle){state=it}
                        setOnClickListener{
                            runCatching{a.startActivity(Intent(Intent.ACTION_VIEW,android.net.Uri.parse(
                                source.userId?.let{"https://x.com/i/user/"+it}?:source.url)))}
                        }
                    }},modifier=Modifier.fillMaxSize())
                    if(state!=RemotePreviewState.READY)Text(
                        if(state==RemotePreviewState.UNAVAILABLE)"Preview unavailable" else "Loading preview",
                        color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

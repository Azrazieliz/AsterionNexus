package com.asterion.nexus

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URI

@Composable internal fun NexusDownloadSettingRow(label:String,detail:String="",action:()->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(onClick=action).padding(vertical=11.dp),
        verticalAlignment=Alignment.CenterVertically){
        Text(label,Modifier.weight(1f),color=NexusVisual.text,fontSize=15.sp)
        Text(detail.ifBlank{"›"},color=NexusVisual.muted,fontSize=13.sp)
    }
}
@Composable internal fun NexusDownloadPlainField(value:String,change:(String)->Unit,hint:String,enabled:Boolean=true){
    BasicTextField(value,change,Modifier.fillMaxWidth().padding(vertical=12.dp),enabled=enabled,singleLine=true,
        textStyle=TextStyle(color=NexusVisual.text,fontSize=16.sp),cursorBrush=SolidColor(NexusVisual.accent),
        decorationBox={field->Box{if(value.isBlank())Text(hint,color=NexusVisual.muted,fontSize=15.sp);field()}})
    Box(Modifier.fillMaxWidth().height(0.5.dp).background(NexusVisual.border))
}

/** Contextual full contrast overlay rather than a dashboard or stacked dock. */
@Composable internal fun NexusDownloadFlatOverlay(title:String,close:()->Unit,content:@Composable ColumnScope.()->Unit){
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)){
        Column(Modifier.fillMaxWidth().fillMaxHeight(.82f).background(NexusVisual.canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal=20.dp,vertical=10.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text(title,Modifier.weight(1f),color=NexusVisual.text,fontSize=20.sp,fontWeight=FontWeight.SemiBold)
                NexusFloatingAction("Close","Close "+title,close)
            }
            androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxWidth()){
                Column(Modifier.fillMaxSize().then(Modifier.nexusDownloadScrollable()),content=content)
            }
        }
    }
}
@Composable private fun Modifier.nexusDownloadScrollable():Modifier =
    verticalScroll(rememberScrollState())
@Composable internal fun NexusDownloadConfirm(title:String,body:String,close:()->Unit,yes:()->Unit){
    NexusDownloadFlatOverlay(title,close){
        Text(body,color=NexusVisual.muted,fontSize=15.sp,modifier=Modifier.padding(vertical=12.dp))
        NexusDownloadSettingRow("Confirm","✓",yes)
        NexusDownloadSettingRow("Cancel",action=close)
    }
}

@Composable internal fun NexusDownloadSettingsScreen(
    page:String,module:String?,modules:List<String>,sites:List<NexusDownloadV11Contract.Source>,
    onPage:(String)->Unit,onClose:()->Unit,onWebsite:(NexusDownloadV11Contract.Source)->Unit,onAll:()->Unit,
    onAdd:()->Unit,onConnect:(NexusDownloadV11Contract.Source)->Unit,onRemove:(NexusDownloadV11Contract.Source)->Unit,
    onDestination:(String)->Unit,onNewModule:()->Unit,onRequest:()->Unit
){
    val app=LocalContext.current.applicationContext
    val candidates=sites.filter{module==null||it.module==module}
    var editing by remember(page){mutableStateOf(false)}
    var expandedWebsite by rememberSaveable(page){mutableStateOf<String?>(null)}
    fun hostKey(source:NexusDownloadV11Contract.Source)=runCatching{URI(source.url).host.lowercase().removePrefix("www.")}.getOrDefault(source.url)
    val groups=candidates.groupBy(::hostKey)
    val connections by produceState<Map<String,Boolean>>(emptyMap(),page,candidates){
        if(page=="Connected accounts")value=withContext(Dispatchers.IO){
            groups.values.map{it.first()}.associate{source->
                hostKey(source) to runCatching{
                    if(NexusDownloadRoutes.sourceView(source)=="Pixiv")com.azrael.pixivdumpsync.SessionStore.verifiedAccount(app)!=null
                    else com.azrael.galleryflow.SiteSession.bound(app,source.url)
                }.getOrDefault(false)
            }
        }
    }
    val destinations by produceState<Map<String,String>>(emptyMap(),page,module,modules){
        if(page=="Destinations")value=withContext(Dispatchers.IO){NexusDownloadV11Store(app).use{store->
            modules.associateWith{store.destination(it,"default")?.path.orEmpty()}
        }}
    }
    Column(Modifier.fillMaxSize().background(NexusVisual.canvas).padding(horizontal=18.dp)){
        Row(Modifier.fillMaxWidth().height(54.dp),verticalAlignment=Alignment.CenterVertically){
            NexusFloatingAction("Back","Back"){if(page=="Download")onClose()else onPage("Download")}
            Text(page,Modifier.weight(1f),color=NexusVisual.text,fontWeight=FontWeight.SemiBold,fontSize=18.sp)
            NexusFloatingAction("Close","Close settings",onClose)
        }
        LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=78.dp)){
            when(page){
                "Websites"->{
                    if(module!=null)item{NexusDownloadSettingRow("All websites",action=onAll)}
                    items(groups.entries.toList(),key={it.key}){group->
                        val source=group.value.first()
                        Row(Modifier.fillMaxWidth().heightIn(min=58.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f).clickable{
                                if(group.value.size==1&&!editing)onWebsite(source)
                                else expandedWebsite=if(expandedWebsite==group.key)null else group.key
                            }.padding(vertical=12.dp)){
                                Text(source.title,color=NexusVisual.text,fontSize=15.sp)
                                if(module==null)Text(group.value.map{it.module}.distinct().joinToString(" · "),color=NexusVisual.muted,fontSize=12.sp)
                            }
                            if(editing&&group.value.size==1)NexusFloatingAction("Close","Remove "+source.title){onRemove(source)}
                            else NexusFloatingAction("Chevron","Open "+source.title){
                                if(group.value.size==1&&!editing)onWebsite(source)
                                else expandedWebsite=if(expandedWebsite==group.key)null else group.key
                            }
                        }
                        if(expandedWebsite==group.key)group.value.forEach{mapping->
                            Row(Modifier.fillMaxWidth().padding(start=16.dp),verticalAlignment=Alignment.CenterVertically){
                                Text(mapping.module,Modifier.weight(1f).clickable{onWebsite(mapping)}.padding(vertical=12.dp),color=NexusVisual.muted)
                                if(editing)NexusFloatingAction("Close","Remove "+mapping.module+" mapping"){onRemove(mapping)}
                            }
                        }
                    }
                    item{NexusDownloadSettingRow("Add website",action=onAdd)}
                    if(candidates.isNotEmpty())item{NexusDownloadSettingRow(if(editing)"Done" else "Manage registered websites",action={editing=!editing})}
                }
                "Connected accounts"->{
                    items(groups.values.map{it.first()},key={hostKey(it)}){source->
                        val connected=connections[hostKey(source)]
                        val available=com.azrael.galleryflow.SiteSession.validLoginUrl(source.url)
                        if(connected==true||!available){
                            Row(Modifier.fillMaxWidth().padding(vertical=14.dp),verticalAlignment=Alignment.CenterVertically){
                                Text(source.title,Modifier.weight(1f),color=NexusVisual.text)
                                Text(if(connected==true)"Connected" else "Public access",color=NexusVisual.muted,fontSize=13.sp)
                            }
                        }else if(connected==false)NexusDownloadSettingRow(source.title,"Connect"){onConnect(source)}
                        else Text(source.title,Modifier.padding(vertical=14.dp),color=NexusVisual.muted)
                    }
                    if(candidates.isEmpty())item{Text("No registered websites in this scope.",color=NexusVisual.muted)}
                }
                "Destinations"->items(modules.filter{module==null||it==module},key={it}){name->
                    Column(Modifier.fillMaxWidth().clickable{onDestination(name)}.padding(vertical=12.dp)){
                        Text(name,color=NexusVisual.text,fontSize=15.sp)
                        Text(destinations[name]?.ifBlank{"Choose an existing Library folder"}?:"",color=NexusVisual.muted,fontSize=12.sp)
                    }
                }
                else->{
                    item{NexusDownloadSettingRow("Websites"){onPage("Websites")}}
                    item{NexusDownloadSettingRow("Add website",action=onAdd)}
                    item{NexusDownloadSettingRow("Connected accounts"){onPage("Connected accounts")}}
                    item{NexusDownloadSettingRow("Destinations"){onPage("Destinations")}}
                    if(module==null)item{NexusDownloadSettingRow("New module",action=onNewModule)}
                    item{NexusDownloadSettingRow("Acquire a shared work",action=onRequest)}
                }
            }
        }
    }
}

private data class DownloadWebsiteObservation(val label:String,val address:String,val module:String?)
private fun websiteAddress(raw:String):String{
    var addr=raw.trim()
    if("://" !in addr)addr="https://"+addr
    val parsed=URI(addr)
    require(parsed.scheme=="https"||parsed.scheme=="http")
    require(parsed.host?.contains('.')==true&&parsed.userInfo==null&&com.azrael.pixivdumpsync.SearchRanking.validUrl(addr))
    require(!parsed.path.orEmpty().substringAfterLast('/').matches(Regex("(?i).+\\.(torrent|zip|jpg|png|mp4|mp3|epub|glb|apk)")))
    return parsed.toASCIIString()
}
/** Discovery is a read-only observation. Probes use the production adaptive
 * route; no source is registered until the owner applies the mappings. */
private fun observeWebsite(c:android.content.Context,raw:String):List<DownloadWebsiteObservation>{
    val address=websiteAddress(raw);val u=URI(address);val host=u.host.lowercase()
    if(host=="pixiv.net"||host.endsWith(".pixiv.net"))return listOf(DownloadWebsiteObservation("Pixiv illustrations",address,"Artworks"))
    if(host in setOf("x.com","www.x.com","twitter.com","www.twitter.com"))return listOf(DownloadWebsiteObservation("X media",address,"Artworks"))
    val root=URI(u.scheme,null,host,u.port,"/",null,null).toASCIIString()
    val probe=NexusDownloadV11Contract.Source(NexusCorpusProtocol.digest("website-preview:"+root),root,host,"Unassigned","adaptive",
        JSONObject().put("entryUrl",address).put("transient",true).toString())
    val page=NexusDownloadV11Web.discover(c,probe,NexusDownloadV11Contract.Scope.HISTORY,null,null){Thread.currentThread().isInterrupted}
    return page.works.mapNotNull{work->
        val shape=NexusDownloadObservedCatalogue.classify(work)?:return@mapNotNull null
        // Image-only evidence remains ambiguous between illustration and cosplay.
        val mod=shape.compatibleModule.takeUnless{shape.family.contains("image-publication")||shape.family.contains("illustration-or-photo")}
        DownloadWebsiteObservation(shape.family.replace('-',' ').replaceFirstChar{it.uppercase()},address,mod)
    }.distinctBy{it.label to it.module}
}
@Composable internal fun NexusDownloadWebsiteRegistration(module:String?,modules:List<String>,close:()->Unit,saved:()->Unit){
    val app=LocalContext.current.applicationContext;val scope=rememberCoroutineScope()
    var address by rememberSaveable{mutableStateOf("")}
    var observedAddress by rememberSaveable{mutableStateOf("")}
    var observations by remember{mutableStateOf<List<DownloadWebsiteObservation>>(emptyList())}
    val choices=remember{mutableStateMapOf<String,String>()}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var edit by remember{mutableStateOf<String?>(null)}
    NexusDownloadFlatOverlay("Add website",{if(!busy)close()}){
        Text("Website",color=NexusVisual.muted,fontSize=12.sp)
        NexusDownloadPlainField(address,{address=it;observations=emptyList();choices.clear();observedAddress=""},"Website address",!busy)
        NexusDownloadSettingRow(if(busy)"Inspecting…" else "Inspect website",action={
            if(!busy&&address.isNotBlank()){
                busy=true;error=null;scope.launch{
                    try{
                        val result=runInterruptible(Dispatchers.IO){observeWebsite(app,address)}
                        observations=result.ifEmpty{listOf(DownloadWebsiteObservation("Website catalogue",websiteAddress(address),module))}
                        choices.clear();observations.forEach{row->(row.module?:module)?.let{choices[row.label]=it}}
                        observedAddress=address
                    }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                    catch(_:Exception){error="Website could not be inspected now. You can choose its receiving module.";
                        observations=runCatching{listOf(DownloadWebsiteObservation("Website catalogue",websiteAddress(address),module))}.getOrDefault(emptyList())
                        if(observations.isNotEmpty()){if(module!=null)choices[observations.first().label]=module;observedAddress=address}
                    }
                    finally{busy=false}
                }
            }
        })
        if(observations.isNotEmpty())Text("Available sections",color=NexusVisual.muted,fontSize=12.sp,modifier=Modifier.padding(top=16.dp))
        observations.forEach{row->
            NexusDownloadSettingRow(row.label,choices[row.label]?:"Choose module"){if(!busy)edit=row.label}
            if(edit==row.label)modules.forEach{m->NexusDownloadSettingRow(m,if(choices[row.label]==m)"✓" else ""){choices[row.label]=m;edit=null}}
        }
        if(observations.isNotEmpty()&&!busy&&observedAddress==address&&choices.isNotEmpty())
            NexusDownloadSettingRow("Add website","✓"){
                busy=true;scope.launch{
                    try{
                        runInterruptible(Dispatchers.IO){
                            observations.mapNotNull{row->choices[row.label]?.let{row.address to it}}.distinct().forEach{(url,mod)->
                                NexusDownloadV11Runtime.register(app,url,mod)
                            }
                        }
                        saved()
                    }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                    catch(_:Exception){error="Website registration was not completed. Verified earlier registrations are preserved."}
                    finally{busy=false}
                }
            }
        error?.let{Text(it,color=NexusVisual.error,fontSize=13.sp)}
    }
}
@Composable internal fun NexusDownloadCreateModule(modules:List<String>,close:()->Unit,saved:(String)->Unit){
    val app=LocalContext.current.applicationContext;val scope=rememberCoroutineScope()
    var name by rememberSaveable{mutableStateOf("")};var address by rememberSaveable{mutableStateOf("")}
    var policy by rememberSaveable{mutableStateOf("selection")};var observation by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf<String?>(null)}
    NexusDownloadFlatOverlay("New module",{if(!busy)close()}){
        NexusDownloadPlainField(name,{name=it},"Module name",!busy)
        NexusDownloadPlainField(address,{address=it;observation=""},"Website address",!busy)
        NexusDownloadSettingRow("Inspect website",action={if(!busy&&address.isNotBlank()){
            busy=true;scope.launch{
                try{
                    val shapes=runInterruptible(Dispatchers.IO){observeWebsite(app,address)}
                    observation=shapes.joinToString { it.label }
                    val inferred=shapes.mapNotNull{it.module}.distinct().singleOrNull()
                    policy=when(inferred){"Artworks","Cosplays"->"exhaustive";"Audio","Books","Porn","Hentai"->"preference";"3D Assets"->"storage-aware";else->"selection"}
                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){error="The website could not be inspected now."}
                finally{busy=false}
            }
        }})
        if(observation.isNotBlank())Text(observation,color=NexusVisual.muted,fontSize=13.sp)
        NexusDownloadModulePolicy.labels.forEach{(key,label)->NexusDownloadSettingRow(label,if(key==policy)"✓" else ""){policy=key}}
        if(!busy&&name.isNotBlank()&&modules.none{it.equals(name.trim(),true)}&&address.isNotBlank())
            NexusDownloadSettingRow("Create module","✓"){
                busy=true;scope.launch{
                    try{
                        val label=name.trim()
                        runInterruptible(Dispatchers.IO){
                            val site=websiteAddress(address)
                            NexusDownloadV11Store(app).use{it.putModule(label,observation,policy)}
                            NexusDownloadV11Runtime.register(app,site,label)
                        }
                        saved(label)
                    }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                    catch(_:Exception){error="Could not create or register the complete module."}
                    finally{busy=false}
                }
            }
        error?.let{Text(it,color=NexusVisual.error,fontSize=13.sp)}
    }
}

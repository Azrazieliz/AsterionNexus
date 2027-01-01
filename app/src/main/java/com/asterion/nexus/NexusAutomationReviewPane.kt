package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.ailm.android.runtime.NexusImmersiveReview
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

private val REVIEW_QUEUES=linkedMapOf("identification" to "Identification","duplicates" to "Duplicates","junk" to "Junk","other" to "Filing and other")
private val REVIEW_ROSE=Color(0xFFDAB3BD)
private val REVIEW_GREEN=Color(0xFFB4DBCB)

internal data class ReviewMedia(val uri:Uri,val title:String,val mime:String,val verified:Boolean=true)
private sealed interface ReviewCard {
    val key:String
    val title:String
    val reason:String
    data class Core(val item:NexusImmersiveReview.Case):ReviewCard{
        override val key="core:"+item.id
        override val title=item.title
        override val reason=item.reason
    }
    data class Organization(val row:NexusRegistry.OrganizationReview):ReviewCard{
        override val key="cloud:"+row.account()+":"+row.fsId()+":"+NexusOriginalStore.sourceKey(row.path())
        override val title=row.path().substringAfterLast('/')
        override val reason=row.reason()
    }
    data class DecodedMedia(val row:NexusMediaDuplicateDiscovery.ReviewCase):ReviewCard{
        override val key="decoded:"+row.key
        override val title=row.firstName
        override val reason="Possible equivalent recording or video"
    }
    data class VideoJunk(val row:NexusVideoFrameAutomation.JunkSuggestion):ReviewCard{
        override val key="video:"+row.account+":"+row.fsId+":"+row.sha
        override val title=row.path.substringAfterLast('/')
        override val reason="Possible Junk · "+(row.observedFraction*100).toInt()+"% of presented frames observed"
    }
}
private data class ReviewSnapshot(val counts:Map<String,Long>,val position:Long,val card:ReviewCard?,val videosChecked:Boolean,val videoCount:Long=0)
private fun reviewAccounts(c:Context)=FgTeraboxClient.accounts(c).mapTo(linkedSetOf()){it.scope}

private fun readReview(c:Context,queue:String,position:Long,key:String,signal:CancellationSignal,includeVideos:Boolean):ReviewSnapshot{
    val registry=NexusRegistry(c);val accounts=reviewAccounts(c)
    val core=NexusImmersiveReview.counts()
    val duplicates=registry.organizationReviewCount(accounts,"duplicates")
    val decoded=NexusMediaDuplicateDiscovery.reviewCount(c,accounts)
    val others=registry.organizationReviewCount(accounts,"other")
    val naming=registry.organizationReviewCount(accounts,"identification")
    val coreTotal=core[queue]?:0
    val videoOffset=(position-coreTotal).coerceAtLeast(0)
    val videos=if(includeVideos)NexusVideoFrameAutomation.reviewSuggestionQueue(c,accounts,videoOffset,
        if(queue=="junk")1 else 0,signal,true,key.takeIf{queue=="junk"})else null
    val counts=core.toMutableMap().apply{
        put("duplicates",getValue("duplicates")+duplicates+decoded)
        put("other",getValue("other")+others)
        put("identification",getValue("identification")+naming)
        put("junk",getValue("junk")+(videos?.count?:0))
    }
    if(queue !in REVIEW_QUEUES)return ReviewSnapshot(counts,0,null,videos!=null,videos?.count?:0)
    val count=counts.getValue(queue)
    if(count==0L)return ReviewSnapshot(counts,0,null,videos!=null,videos?.count?:0)
    val anchor=key.removePrefix("core:").takeIf{key.startsWith("core:")}?.toLongOrNull()
    val index=position.coerceIn(0,count-1)
    if(anchor!=null&&coreTotal>0){
        val result=NexusImmersiveReview.at(queue,index,anchor)
        if(result.item?.id==anchor)return ReviewSnapshot(counts,result.position,ReviewCard.Core(checkNotNull(result.item)),videos!=null)
    }
    if(queue in setOf("duplicates","other","identification")&&key.startsWith("cloud:")){
        val account=accounts.firstOrNull{key.startsWith("cloud:$it:")}
        val id=account?.let{key.removePrefix("cloud:$it:").substringBefore(':').toLongOrNull()}
        if(account!=null&&id!=null){
            val row=registry.organizationReviewAnchor(accounts,queue,account,id)
            val card=row?.let{ReviewCard.Organization(it)}
            if(card?.key==key){
                val rank=registry.organizationReviewPosition(accounts,queue,checkNotNull(row))
                if(rank>=0)return ReviewSnapshot(counts,coreTotal+rank,card,videos!=null)
            }
        }
    }
    if(queue=="duplicates"&&key.startsWith("decoded:")){
        NexusMediaDuplicateDiscovery.reviewAnchor(c,accounts,key.removePrefix("decoded:"))?.let{(rank,row)->
            return ReviewSnapshot(counts,coreTotal+duplicates+rank,ReviewCard.DecodedMedia(row),videos!=null)
        }
    }
    if(queue=="junk"&&videos?.anchor!=null){
        val (rank,row)=videos.anchor
        return ReviewSnapshot(counts,coreTotal+rank,ReviewCard.VideoJunk(row),true)
    }
    if(index<coreTotal){
        val result=NexusImmersiveReview.at(queue,index,null)
        return ReviewSnapshot(counts,result.position,result.item?.let{ReviewCard.Core(it)},videos!=null)
    }
    val item=when(queue){
        "duplicates"->if(index-coreTotal<duplicates)registry.organizationReviews(accounts,1,index-coreTotal,queue).firstOrNull()?.let{ReviewCard.Organization(it)}
            else NexusMediaDuplicateDiscovery.reviewAt(c,accounts,index-coreTotal-duplicates)?.let{ReviewCard.DecodedMedia(it)}
        "other","identification"->registry.organizationReviews(accounts,1,index-coreTotal,queue).firstOrNull()?.let{ReviewCard.Organization(it)}
        "junk"->if(videoOffset==index-coreTotal)videos?.rows?.firstOrNull()?.let{ReviewCard.VideoJunk(it)}
            else NexusVideoFrameAutomation.reviewSuggestionQueue(c,accounts,index-coreTotal,1,signal,false).rows.firstOrNull()?.let{ReviewCard.VideoJunk(it)}
        else->null
    }
    return ReviewSnapshot(counts,index,item,videos!=null)
}

@Composable
internal fun NexusAutomationReviewPane(onCoreRoute:(String)->Unit){
    val c=LocalContext.current;val activity=c as Activity;val app=c.applicationContext
    val scope=rememberCoroutineScope()
    var queue by rememberSaveable{mutableStateOf("")}
    // Plain saveable JSON holds only selected queue IDs/ordinals. No media or
    // mutable review decision is serialized into UI state.
    var positions by rememberSaveable{mutableStateOf("{}")}
    var refresh by remember{mutableIntStateOf(0)}
    var snapshot by remember{mutableStateOf<ReviewSnapshot?>(null)}
    var busy by remember{mutableStateOf(false)}
    var problem by rememberSaveable{mutableStateOf("")}
    var history by rememberSaveable{mutableStateOf(false)}
    var past by remember{mutableStateOf<List<Map<String,Any>>>(emptyList())}
    var pastOrganization by remember{mutableStateOf<List<NexusRegistry.OrganizationReviewDecision>>(emptyList())}
    var pastDecoded by remember{mutableStateOf<List<NexusMediaDuplicateDiscovery.ReviewCase>>(emptyList())}
    var pastVideo by remember{mutableStateOf<List<Pair<NexusVideoFrameAutomation.JunkDecision,String?>>>(emptyList())}
    var choiceMenu by remember{mutableStateOf(false)}
    var moreMenu by remember{mutableStateOf(false)}
    var bootReady by remember{mutableStateOf(false)}
    val chrome=LocalNexusContextualChrome.current
    DisposableEffect(queue,history){chrome(queue.isNotBlank()||history);onDispose{chrome(false)}}
    BackHandler(enabled=queue.isNotBlank()||history){if(!busy){if(history)history=false else queue=""}}
    fun saved(category:String)=runCatching{JSONObject(positions).optJSONObject(category)}.getOrNull()
    fun retain(category:String,position:Long,id:String){
        positions=JSONObject(positions).put(category,JSONObject().put("position",position).put("key",id)).toString()
    }
    fun select(category:String){queue=category;snapshot=null;problem="";refresh++}
    LaunchedEffect(Unit){
        com.ailm.android.startup.AppBootstrap.initializeApplication(app)
        com.ailm.android.startup.AppBootstrap.awaitInitialization()
        bootReady=com.ailm.android.startup.AppBootstrap.isRuntimeInitialized()
        if(!bootReady)problem="Automation unavailable. Reopen Review to retry."
    }
    LaunchedEffect(bootReady,queue,refresh,history){
        if(!bootReady)return@LaunchedEffect
        val signal=CancellationSignal()
        try{
            if(history){
                val (core,files,videos)=withContext(Dispatchers.IO){
                    val accounts=reviewAccounts(app);val registry=NexusRegistry(app)
                    Triple(NexusImmersiveReview.history(),registry.organizationReviewDecisions(accounts,50),
                        NexusVideoFrameAutomation.recentJunkDecisions(app,accounts).map{decision->
                            decision to registry.remote(decision.account,decision.fsId)?.takeIf{it.sha256==decision.sha}?.path
                        })
                }
                past=core;pastOrganization=files;pastVideo=videos
                pastDecoded=withContext(Dispatchers.IO){NexusMediaDuplicateDiscovery.reviewHistory(app,reviewAccounts(app))}
                return@LaunchedEffect
            }
            val retained=saved(queue)
            val requested=retained?.optLong("position",0)?:0
            val key=retained?.optString("key").orEmpty()
            val result=runInterruptible(Dispatchers.IO){readReview(app,queue,requested,key,signal,queue.isBlank()||queue=="junk")}
            snapshot=result
            result.card?.let{retain(queue,result.position,it.key)}
        }catch(e:CancellationException){signal.cancel();throw e}
        catch(_:Exception){problem="Current Review cases could not be read. Retry."}
    }
    LaunchedEffect(bootReady,queue,history){
        if(!bootReady||queue.isNotBlank()||history)return@LaunchedEffect
        while(true){
            kotlinx.coroutines.delay(8_000L)
            val previous=snapshot?:continue
            val updated=runCatching{withContext(Dispatchers.IO){
                val accounts=reviewAccounts(app);val registry=NexusRegistry(app)
                val core=NexusImmersiveReview.counts().toMutableMap()
                // Video studies are independently reconciled by the initial
                // exact load/explicit refresh; don't rescan the entire model
                // population every time its companion queue count changes.
                core["junk"]=(core["junk"]?:0L)+previous.videoCount
                for(kind in listOf("identification","duplicates","other"))
                    core[kind]=(core[kind]?:0L)+registry.organizationReviewCount(accounts,kind)
                core["duplicates"]=(core["duplicates"]?:0L)+NexusMediaDuplicateDiscovery.reviewCount(app,accounts)
                core
            }}.getOrNull()
            if(updated!=null&&queue.isBlank()&&!history)snapshot=previous.copy(counts=updated)
        }
    }
    fun advance(stillPending:Boolean){
        val now=snapshot?:return;val count=now.counts[queue]?:0L
        retain(queue,NexusReviewAdvance.next(now.position,if(stillPending)count else (count-1).coerceAtLeast(0),stillPending),"")
        snapshot=null;refresh++
    }
    fun decide(operation:suspend ()->Boolean,stillPending:Boolean=false,stay:Boolean=false){
        if(busy)return
        busy=true;problem=""
        scope.launch{
            try{
                if(operation()){
                    if(stay){
                        val active=(snapshot?.card as? ReviewCard.Core)?.item
                        val now=if(active!=null)withContext(Dispatchers.IO){
                            NexusImmersiveReview.at(queue,snapshot?.position?:0,active.id)
                        }else null
                        // A partial identity correction stays on the same
                        // original. A complete accepted route advances now;
                        // actual filing continues independently.
                        if(active!=null&&(now?.item?.id!=active.id||now?.item?.reviewedRoute==true))
                            advance(now?.item?.id==active.id)
                        else{refresh++;problem="Decision saved."}
                    }else advance(stillPending)
                }else{problem="This decision could not be completed. The case is still open."}
            }catch(e:CancellationException){throw e}
            catch(e:Exception){problem=e.message?.takeIf{it.isNotBlank()}?:"Decision could not be completed. Original retained."}
            finally{busy=false}
        }
    }
    if(history){
        Column(Modifier.fillMaxSize().background(NexusVisual.canvas).padding(horizontal=18.dp)){
            Row(Modifier.fillMaxWidth().padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                ReviewAction("‹",!busy,{history=false});Text("Previous decisions",Modifier.weight(1f).padding(start=12.dp),fontSize=19.sp,color=NexusVisual.text)
            }
            if(problem.isNotBlank())Text(problem,color=NexusVisual.muted,fontSize=13.sp)
            LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(bottom=32.dp)){
                item { ReviewAction("File operation history",!busy,{NexusCloudTreeActions.history(activity){refresh++}}) }
                items(past,key={it["id"].toString()}){row->
                    Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(row["name"].toString().ifBlank{"Review decision"},color=NexusVisual.text)
                            Text(row["status"].toString().replaceFirstChar{it.uppercase()}+" · "+row["type"].toString().replace('_',' '),
                                color=NexusVisual.muted,fontSize=12.sp)
                        }
                        ReviewAction("Reopen",!busy,{
                            decide({withContext(Dispatchers.IO){NexusImmersiveReview.undo(row["id"].toString())}},stay=true)
                        })
                    }
                }
                items(pastOrganization,key={it.row().account()+":"+it.row().fsId()+":"+it.row().updatedAt()}){decision->
                    val row=decision.row()
                    Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(row.path().substringAfterLast('/'),color=NexusVisual.text)
                            Text(decision.decision()+" · "+row.reason(),color=NexusVisual.muted,fontSize=12.sp,maxLines=2)
                        }
                        ReviewAction("Reopen",!busy,{decide({withContext(Dispatchers.IO){
                            val actual=exactCloud(app,row.account(),row.path(),row.fsId(),row.bytes())?:return@withContext false
                            NexusCloudIdentity.selected(app,actual.uri).fsId==row.fsId()&&NexusRegistry(app).reopenOrganizationReview(decision)
                        }},stay=true)})
                    }
                }
                items(pastDecoded,key={"decoded:"+it.key}){row->
                    Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(row.firstName,color=NexusVisual.text)
                            Text(if(row.state=="related")"Related versions, both originals retained" else "Distinct originals retained",color=NexusVisual.muted,fontSize=12.sp)
                        }
                        ReviewAction("Reopen",!busy&&row.available,{decide({withContext(Dispatchers.IO){
                            NexusMediaDuplicateDiscovery.decideReview(app,row,"pending")
                        }},stay=true)})
                    }
                }
                items(pastVideo,key={it.first.event}){(decision,path)->
                    Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(path?.substringAfterLast('/')?:"Retained video judgement",color=NexusVisual.text)
                            Text(decision.judgement,color=NexusVisual.muted,fontSize=12.sp)
                        }
                        if(path!=null)ReviewAction("Withdraw",!busy,{decide({withContext(Dispatchers.IO){
                            NexusVideoFrameAutomation.withdrawJunkDecision(app,decision,CancellationSignal())
                        }},stay=true)})
                    }
                }
            }
        }
        return
    }
    if(queue.isBlank()){
        Box(Modifier.fillMaxSize().background(NexusVisual.canvas)){
            Column(Modifier.fillMaxWidth().padding(horizontal=22.dp).verticalScroll(rememberScrollState())){
                Text("Review",color=NexusVisual.text,fontSize=26.sp,fontWeight=FontWeight.Medium,modifier=Modifier.padding(top=22.dp,bottom=12.dp))
                Text("Only unresolved decisions require your attention.",color=NexusVisual.muted,fontSize=13.sp)
                for((id,title) in REVIEW_QUEUES){
                    Row(Modifier.fillMaxWidth().clickable(role=Role.Button){select(id)}.padding(vertical=22.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Text(title,Modifier.weight(1f),fontSize=19.sp,color=NexusVisual.text)
                        Text(snapshot?.counts?.get(id)?.toString()?:"…",color=NexusVisual.accent,fontSize=17.sp)
                        Text(" ›",color=NexusVisual.muted,fontSize=22.sp)
                    }
                }
                if(problem.isNotBlank()){Text(problem,color=NexusVisual.muted,fontSize=13.sp);ReviewAction("Retry",true,{refresh++})}
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    ReviewAction("Previous decisions",true,{history=true})
                    Box{
                        ReviewAction("More",true,{moreMenu=true})
                        DropdownMenu(moreMenu,{moreMenu=false}){
                            DropdownMenuItem(text={Text("Personal-rating exceptions")},onClick={moreMenu=false;onCoreRoute("Review:rating")})
                            DropdownMenuItem(text={Text("Knowledge research")},onClick={moreMenu=false;activity.startActivity(Intent(activity,NexusNativeResearchActivity::class.java))})
                            DropdownMenuItem(text={Text("Reference inbox")},onClick={moreMenu=false;activity.startActivity(Intent(activity,NexusNativeReferenceActivity::class.java))})
                            DropdownMenuItem(text={Text("Refresh")},onClick={moreMenu=false;refresh++})
                        }
                    }
                }
                Spacer(Modifier.height(96.dp))
            }
        }
        return
    }
    val current=snapshot?.card
    val count=snapshot?.counts?.get(queue)
    Box(Modifier.fillMaxSize().background(NexusVisual.canvas)){
        if(current!=null)key(current.key){
            when(current){
                is ReviewCard.Core->CoreReview(current.item,busy,
                    onDecision={work,pending,stay->decide(work,pending,stay)},
                    onLater={advance(true)},onDetails={onCoreRoute("Review:details")},onMessage={problem=it})
                is ReviewCard.Organization->OrganizationCase(current.row,queue,busy,
                    onDecision={work->decide(work)},onLater={advance(true)},onDetails={onCoreRoute("Review:rating")},onMessage={problem=it})
                is ReviewCard.DecodedMedia->DecodedMediaCase(current.row,busy,{work->decide(work)},{advance(true)},{problem=it})
                is ReviewCard.VideoJunk->VideoJunkCase(current.row,busy,{work->decide(work)},{advance(true)},{problem=it})
            }
        }else Box(Modifier.align(Alignment.Center).padding(24.dp),contentAlignment=Alignment.Center){
            Column(horizontalAlignment=Alignment.CenterHorizontally){
                Text(if(snapshot==null)"Reading saved cases…" else "No decisions waiting",color=NexusVisual.muted,fontSize=16.sp)
                if(problem.isNotBlank()){Text(problem,color=NexusVisual.muted,fontSize=13.sp);ReviewAction("Retry",!busy,{refresh++})}
            }
        }
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(NexusVisual.canvas.copy(alpha=.94f),Color.Transparent)))
            .padding(start=14.dp,end=18.dp,top=14.dp,bottom=28.dp),verticalAlignment=Alignment.CenterVertically){
            ReviewAction("‹",!busy,{queue=""})
            Box(Modifier.weight(1f)){
                ReviewAction((REVIEW_QUEUES[queue]?:"Review")+" ⌄",!busy,{choiceMenu=true})
                DropdownMenu(choiceMenu,{choiceMenu=false}){
                    for((id,label) in REVIEW_QUEUES)DropdownMenuItem(text={Text(label)},onClick={choiceMenu=false;select(id)})
                }
            }
            if(current!=null&&count!=null)Text("${(snapshot?.position?:0)+1} / $count",color=NexusVisual.text,fontSize=13.sp)
        }
        if(current!=null&&problem.isNotBlank())Text(problem,Modifier.align(Alignment.TopCenter).padding(top=64.dp,start=20.dp,end=20.dp)
            .background(NexusVisual.canvas.copy(alpha=.91f)),color=NexusVisual.muted,fontSize=12.sp)
        if(busy)Box(Modifier.align(Alignment.TopCenter).padding(top=58.dp).fillMaxWidth().height(1.dp).background(NexusVisual.accent))
    }
}

@Composable
private fun ReviewAction(label:String,enabled:Boolean,onClick:()->Unit,color:Color=NexusVisual.accent,modifier:Modifier=Modifier){
    Box(modifier.defaultMinSize(minHeight=48.dp).clickable(enabled=enabled,role=Role.Button,onClick=onClick)
        .padding(horizontal=10.dp,vertical=10.dp),contentAlignment=Alignment.Center){
        Text(label,color=color.copy(alpha=if(enabled)1f else .38f),fontWeight=FontWeight.Medium,fontSize=14.sp)
    }
}

@Composable
private fun ReviewOverlay(title:String,reason:String,content:@Composable ColumnScope.()->Unit){
    Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent,
        NexusVisual.canvas.copy(alpha=.86f),NexusVisual.canvas))).padding(start=18.dp,end=18.dp,top=50.dp,bottom=12.dp)){
        Text(title,color=NexusVisual.muted,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        Text(reason,color=NexusVisual.text,fontSize=19.sp,modifier=Modifier.padding(top=8.dp,bottom=8.dp))
        content()
    }
}

@Composable
private fun CoreReview(item:NexusImmersiveReview.Case,busy:Boolean,
    onDecision:(suspend ()->Boolean,Boolean,Boolean)->Unit,onLater:()->Unit,onDetails:()->Unit,onMessage:(String)->Unit){
    val c=LocalContext.current;val activity=c as Activity
    var source by remember(item.id,item.source){mutableStateOf<File?>(null)}
    var peer by remember(item.id,item.peer){mutableStateOf<File?>(null)}
    var failed by remember(item.id){mutableStateOf(false)}
    var peerFailed by remember(item.id){mutableStateOf(false)}
    var reference by rememberSaveable(item.id){mutableStateOf(false)}
    var retry by remember{mutableIntStateOf(0)}
    var subject by rememberSaveable(item.id){mutableStateOf<Int?>(null)}
    var alternative by rememberSaveable(item.id){mutableStateOf(false)}
    var compareIdentity by rememberSaveable(item.id){mutableStateOf(false)}
    var showFields by rememberSaveable(item.id){mutableStateOf(false)}
    var query by rememberSaveable(item.id){mutableStateOf("")}
    var seriesQuery by rememberSaveable(item.id){mutableStateOf("")}
    var found by remember(item.id,query,seriesQuery){mutableStateOf<List<NexusImmersiveReview.Candidate>?>(null)}
    var finding by remember{mutableStateOf(false)}
    var duplicateConfirm by rememberSaveable(item.id){mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val selectable=item.subjects
    LaunchedEffect(item.id,item.corrected,selectable){
        if(subject !in selectable||subject in item.corrected)subject=selectable.firstOrNull{it !in item.corrected}?:selectable.firstOrNull()
    }
    LaunchedEffect(item.id,item.source,retry){
        var owned:File?=null
        try{
            source=runInterruptible(Dispatchers.IO){NexusImmersiveReview.stage(item,false).also{owned=it}}
            failed=source==null
            if(source!=null)kotlinx.coroutines.awaitCancellation()
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failed=true}
        finally{source=null;withContext(NonCancellable+Dispatchers.IO){owned?.delete()}}
    }
    LaunchedEffect(item.id,item.peer,retry){
        if(item.peer==null)return@LaunchedEffect
        var owned:File?=null
        try{
            peer=runInterruptible(Dispatchers.IO){NexusImmersiveReview.stage(item,true).also{owned=it}}
            peerFailed=peer==null
            if(peer!=null)kotlinx.coroutines.awaitCancellation()
        }catch(e:CancellationException){throw e}
        catch(_:Exception){peerFailed=true}
        finally{peer=null;withContext(NonCancellable+Dispatchers.IO){owned?.delete()}}
    }
    val selectedGeometry by produceState<Pair<Int,Int>?>(null,source){
        value=source?.let{file->withContext(Dispatchers.IO){
            android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true;android.graphics.BitmapFactory.decodeFile(file.path,this)}
                .let{if(it.outWidth>0&&it.outHeight>0)it.outWidth to it.outHeight else null}
        }}
    }
    val peerGeometry by produceState<Pair<Int,Int>?>(null,peer){
        value=peer?.let{file->withContext(Dispatchers.IO){
            android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true;android.graphics.BitmapFactory.decodeFile(file.path,this)}
                .let{if(it.outWidth>0&&it.outHeight>0)it.outWidth to it.outHeight else null}
        }}
    }
    val ready=source!=null&&!busy&&selectedGeometry!=null
    fun correct(candidate:String,original:Boolean=false){
        val selection=subject
        onDecision({withContext(Dispatchers.IO){NexusImmersiveReview.identify(item,selection,candidate,original)}},
            true,true)
        alternative=false
    }
    Box(Modifier.fillMaxSize()){
        source?.let{file->NexusImageSurface(NexusGalleryItem("review:"+item.id,Uri.fromFile(file),"image/*",item.title),
            Modifier.fillMaxSize().alpha(if(reference&&peer!=null)0f else 1f).zIndex(if(reference&&peer!=null)0f else 1f),onTap={},feedbackVisible=false)}
        peer?.let{file->NexusImageSurface(NexusGalleryItem("review-peer:"+item.id,Uri.fromFile(file),"image/*",item.peer?.name?:"Reference"),
            Modifier.fillMaxSize().alpha(if(reference)1f else 0f).zIndex(if(reference)1f else 0f),onTap={},feedbackVisible=false)}
        if(source==null)Column(Modifier.align(Alignment.Center).padding(20.dp),horizontalAlignment=Alignment.CenterHorizontally){
            Text(if(failed)"Exact original unavailable" else "Opening exact original…",color=NexusVisual.muted)
            if(failed)ReviewAction("Retry",!busy,{failed=false;retry++})
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().zIndex(2f)){
            when(item.category){
                "identification"->ReviewOverlay(item.title,if(item.reviewedRoute)"Identity saved" else "Who is this?"){
                    if(item.reviewedRoute){
                        Text("The accepted identity is retained. Background filing continues.",color=NexusVisual.muted,fontSize=13.sp)
                        ReviewAction("Next",!busy,onLater)
                    }else{
                        if(selectable.size>1)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
                            for(index in selectable)ReviewAction((if(subject==index)"• " else "")+"Subject ${index+1}",!busy,{subject=index})
                        }
                        val candidates=item.candidates.filter{it.subject==subject&&(it.subject to it.id) !in item.rejectionIds}
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
                            candidates.take(2).forEach{candidate->
                                Column(Modifier.weight(1f).clickable(enabled=ready,role=Role.Button){correct(candidate.id)}
                                    .padding(vertical=6.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                    ReviewPortrait(candidate)
                                    Text(candidate.name,color=NexusVisual.accent.copy(alpha=if(ready)1f else .38f),
                                        maxLines=2,fontSize=14.sp,fontWeight=FontWeight.Medium)
                                }
                            }
                            ReviewAction("Other…",ready,{alternative=true},modifier=Modifier.weight(1f))
                        }
                        if(candidates.isEmpty())Text("No supported identity candidate. Search existing Character Knowledge or leave unresolved.",color=NexusVisual.muted,fontSize=12.sp)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                            ReviewAction("Later",!busy,onLater,NexusVisual.muted)
                            ReviewAction("Neither",ready&&candidates.isNotEmpty(),{
                                val index=subject?:return@ReviewAction
                                onDecision({withContext(Dispatchers.IO){NexusImmersiveReview.rejectIdentities(item,index)}},true,true)
                            },NexusVisual.text)
                            ReviewAction("Compare",ready,{compareIdentity=true})
                        }
                        if(NexusImmersiveReview.fields(item,subject).isNotEmpty())
                            ReviewAction("Review uncertain attributes",ready,{showFields=true})
                        if(item.type!="owner_analysis_review"||selectable.isEmpty())ReviewAction("Inspect correction",!busy,onDetails)
                    }
                }
                "duplicates"->ReviewOverlay(if(reference)item.peer?.name?:item.title else item.title,"Same illustration or a distinct version?"){
                    if(peer!=null)Text("Hold to see the reference original",color=NexusVisual.accent,fontSize=13.sp,
                        modifier=Modifier.fillMaxWidth().pointerInput(item.id){
                            awaitEachGesture{
                                awaitFirstDown(requireUnconsumed=false);reference=true
                                try{waitForUpOrCancellation()}finally{reference=false}
                            }
                        }.padding(vertical=12.dp))
                    if(peerFailed)Text("Reference original unavailable; no duplicate can be confirmed.",color=NexusVisual.muted,fontSize=12.sp)
                    val one=item.source?.pin?.bytes;val two=item.peer?.pin?.bytes
                    if(selectedGeometry!=null&&peerGeometry!=null)
                        Text("Selected ${selectedGeometry?.first} × ${selectedGeometry?.second} · Reference ${peerGeometry?.first} × ${peerGeometry?.second}",
                            color=NexusVisual.muted,fontSize=12.sp)
                    else if(one!=null&&two!=null)Text("Selected ${one/1024} KiB · Reference ${two/1024} KiB",color=NexusVisual.muted,fontSize=12.sp)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        ReviewAction("Keep both",ready&&peerGeometry!=null,{onDecision({withContext(Dispatchers.IO){NexusImmersiveReview.keepBoth(item)}},false,false)},NexusVisual.text)
                        ReviewAction("Later",!busy,onLater,NexusVisual.muted)
                        ReviewAction("Duplicate…",ready&&peerGeometry!=null,{duplicateConfirm=true},REVIEW_ROSE)
                    }
                }
                "junk"->ReviewOverlay(item.title,"Is this Junk?"){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        ReviewAction("Keep",ready&&item.type=="native_junk_candidate",{onDecision({withContext(Dispatchers.IO){NexusImmersiveReview.junk(item,false)}},false,false)},REVIEW_GREEN)
                        ReviewAction("Later",!busy,onLater,NexusVisual.muted)
                        ReviewAction("Confirm Junk",ready&&item.type=="native_junk_candidate",{onDecision({withContext(Dispatchers.IO){NexusImmersiveReview.junk(item,true)}},false,false)},REVIEW_ROSE)
                    }
                    if(item.type=="native_junk_candidate")ReviewAction("Delete original…",ready,{
                        if(!NexusImmersiveReview.deleteJunk(activity,item){onLater()})onMessage("Exact deletion action unavailable.")
                    }) else ReviewAction("Inspect case",!busy,onDetails)
                }
                else->ReviewOverlay(item.title,item.reason.ifBlank{"Review correction"}){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        ReviewAction("Keep",ready,{onDecision({withContext(Dispatchers.IO){NexusImmersiveReview.other(item,false)}},false,false)})
                        ReviewAction("Later",!busy,onLater,NexusVisual.muted)
                        ReviewAction("Confirm",ready,{onDecision({withContext(Dispatchers.IO){NexusImmersiveReview.other(item,true)}},false,false)})
                    }
                    ReviewAction("Inspect correction",!busy,onDetails)
                }
            }
        }
    }
    if(compareIdentity)AlertDialog(onDismissRequest={compareIdentity=false},title={Text("Compare existing identities")},text={
        Column(Modifier.verticalScroll(rememberScrollState())){
            val selected=subject
            val region by produceState<android.graphics.Bitmap?>(null,item.id,selected){
                if(selected!=null){
                    val signal=CancellationSignal()
                    try{value=runInterruptible(Dispatchers.IO){
                        NexusImmersiveReview.subjectFrame(item,selected,signal)?.takeIf{it.size==640*420}?.let{
                            android.graphics.Bitmap.createBitmap(it,640,420,android.graphics.Bitmap.Config.ARGB_8888)
                        }
                    }}catch(e:CancellationException){signal.cancel();throw e}catch(_:Exception){value=null}
                }
            }
            region?.let{Image(it.asImageBitmap(),"Recorded subject",Modifier.fillMaxWidth().height(170.dp),contentScale=ContentScale.Fit)}
            if(region==null)Text("Exact subject region unavailable. Full original remains available behind this comparison.",color=NexusVisual.muted,fontSize=12.sp)
            for(candidate in item.candidates.filter{it.subject==selected}){
                Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                    ReviewPortrait(candidate,84.dp)
                    Column(Modifier.weight(1f).padding(start=12.dp)){
                        Text(candidate.name,color=NexusVisual.text)
                        if(candidate.series.isNotBlank())Text(candidate.series,color=NexusVisual.muted,fontSize=12.sp)
                    }
                    ReviewAction("Choose",ready,{compareIdentity=false;correct(candidate.id)})
                }
            }
        }
    },confirmButton={TextButton(onClick={compareIdentity=false}){Text("Back")}})
    if(showFields)AlertDialog(onDismissRequest={showFields=false},title={Text("Review uncertain attributes")},text={
        Column(Modifier.verticalScroll(rememberScrollState())){
            for(field in NexusImmersiveReview.fields(item,subject)){
                Text(field.family+" · "+field.description,color=NexusVisual.muted,fontSize=12.sp,modifier=Modifier.padding(top=10.dp))
                for((term,label) in field.terms)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(label,Modifier.weight(1f),color=NexusVisual.text,fontSize=14.sp)
                    ReviewAction("Accept",ready,{onDecision({withContext(Dispatchers.IO){NexusImmersiveReview.tag(item,field,term,true)}},true,true)})
                    ReviewAction("Reject",ready,{onDecision({withContext(Dispatchers.IO){NexusImmersiveReview.tag(item,field,term,false)}},true,true)},REVIEW_ROSE)
                }
            }
        }
    },confirmButton={TextButton(onClick={showFields=false}){Text("Back")}})
    if(alternative)AlertDialog(onDismissRequest={alternative=false},title={Text("Find an existing identity")},text={
        Column{
            Text("Enter an exact Character Knowledge name, alias or ID. Ambiguous names cannot authorize an identity.")
            for(candidate in item.candidates.filter{it.subject==subject}.drop(2))ReviewAction(candidate.name,ready,{correct(candidate.id)})
            BasicTextField(query,{query=it},textStyle=TextStyle(color=NexusVisual.text,fontSize=17.sp),
                cursorBrush=SolidColor(NexusVisual.accent),singleLine=true,modifier=Modifier.fillMaxWidth().padding(vertical=18.dp),
                decorationBox={inner->Box{if(query.isBlank())Text("Character name",color=NexusVisual.muted);inner()}})
            BasicTextField(seriesQuery,{seriesQuery=it},textStyle=TextStyle(color=NexusVisual.text,fontSize=16.sp),
                cursorBrush=SolidColor(NexusVisual.accent),singleLine=true,modifier=Modifier.fillMaxWidth().padding(vertical=12.dp),
                decorationBox={inner->Box{if(seriesQuery.isBlank())Text("Series (optional, to distinguish namesakes)",color=NexusVisual.muted);inner()}})
            if(finding)Text("Searching existing identities…",color=NexusVisual.muted,fontSize=12.sp)
            found?.let{answers->
                if(answers.isEmpty())Text("No unique existing identity. Try its canonical ID or exact series.",color=NexusVisual.muted,fontSize=12.sp)
                Column(Modifier.heightIn(max=180.dp).verticalScroll(rememberScrollState())){
                    for(candidate in answers)ReviewAction(candidate.name+" · "+candidate.series,ready,{correct(candidate.id)})
                }
            }
            if(item.subjects.size==1)ReviewAction("Original Character",ready,{correct("",true)})
        }
    },confirmButton={TextButton(enabled=ready&&query.isNotBlank()&&!finding,onClick={
        val entered=query;val series=seriesQuery;val selected=subject?:0
        finding=true
        scope.launch{
            try{
                found=withContext(Dispatchers.IO){
                    val signal=CancellationSignal()
                    if(series.isNotBlank())NexusK07Transfer.characterLookup(c.applicationContext,entered,series,signal).map{row->
                        val identity=row.getJSONObject("character");val work=row.getJSONObject("series")
                        NexusImmersiveReview.Candidate(selected,identity.getString("canonicalId"),
                            identity.optString("canonicalName").ifBlank{identity.optString("name",entered)},
                            work.optString("canonicalName").ifBlank{work.optString("name",series)})
                    }.distinctBy{it.id}
                    else{
                        val engine=NexusCoreRecognitionNative(c.applicationContext)
                        val pinned=engine.selection() as? com.ailm.android.runtime.CoreOwnerArtworkAnalysis.Selection.Selected
                        pinned?.let{engine.reviewedIdentities(it.ref,listOf(entered))}?.map{
                            NexusImmersiveReview.Candidate(selected,it.id,it.name,it.seriesName)
                        }.orEmpty()
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){found=emptyList()}
            finally{finding=false}
        }
    }){Text("Find")}},dismissButton={TextButton(onClick={alternative=false}){Text("Cancel")}})
    if(duplicateConfirm)AlertDialog(onDismissRequest={duplicateConfirm=false},title={Text("Confirm duplicate")},text={
        Text(if(item.exactDuplicate)"Both exact bytes are independently verified again. Choose the primary original; existing metadata and reversible duplicate history are preserved."
        else "Visual similarity is not proof of equivalence. Confirming requests a complete verified comparison; both originals remain if equivalence or preservation cannot be established.")
    },confirmButton={
        if(item.exactDuplicate)Column(horizontalAlignment=Alignment.End){
            for(member in listOfNotNull(item.source,item.peer))TextButton(onClick={
                duplicateConfirm=false
                onDecision({withContext(Dispatchers.IO){
                    NexusImmersiveReview.consolidateExact(item,member.image){!Thread.currentThread().isInterrupted}
                }},false,false)
            }){Text("Keep "+member.name)}
        }else TextButton(onClick={
            duplicateConfirm=false
            onDecision({withContext(Dispatchers.IO){
                val first=item.source?.pin?:return@withContext false
                val second=item.peer?.pin?:return@withContext false
                NexusVisualDuplicateDiscovery.compareForReview(c.applicationContext,first,second){NexusImmersiveReview.stillCurrent(item)}&&
                    NexusImmersiveReview.closeVerifiedVariant(item)
            }},false,false)
        }){Text("Confirm")}
    },dismissButton={TextButton(onClick={duplicateConfirm=false}){Text("Cancel")}})
}

@Composable
internal fun ReviewOriginal(media:ReviewMedia?,title:String,modifier:Modifier=Modifier,onMessage:(String)->Unit){
    val c=LocalContext.current;val activity=c as Activity
    if(media==null){Box(modifier,contentAlignment=Alignment.Center){Text("Exact original unavailable",color=NexusVisual.muted)};return}
    val preview by produceState<android.graphics.Bitmap?>(null,media.uri){
        value=withContext(Dispatchers.IO){
            NexusMediaPreviews.cachedCloudDisk(c.applicationContext,media.uri,queueMissing=false)
        }
    }
    Box(modifier,contentAlignment=Alignment.Center){
        when{
            media.mime.startsWith("image/") -> NexusImageSurface(NexusGalleryItem(media.uri.toString(),media.uri,media.mime,title),
                Modifier.fillMaxSize(),preview,onTap={},feedbackVisible=false)
            media.mime.startsWith("video/") -> NexusVideoPage(media.title,media.uri,HomePreview(preview,false,false,{}),true,false,{},null,true){
                runCatching{check(NexusFileOpen.openForReview(activity,media.uri,media.mime,media.title,it))}.onFailure{onMessage("Playback unavailable")}
            }
            else -> Column(horizontalAlignment=Alignment.CenterHorizontally){
                preview?.let{Image(it.asImageBitmap(),media.title,Modifier.fillMaxWidth().weight(1f,false),contentScale=ContentScale.Fit)}
                ReviewAction("Open original",true,{
                    runCatching{check(NexusFileOpen.openForReview(activity,media.uri,media.mime,media.title,-1L))}.onFailure{onMessage("Original unavailable")}
                })
            }
        }
    }
}
private fun exactCloud(c:Context,account:String,path:String,id:Long,bytes:Long):ReviewMedia?{
    if(!FgTeraboxClient.retainedScopeActive(c,account))return null
    val metadata=com.openlocal.office.core.FgTeraboxSearchIndex.cachedPreviewMetadata(c,account,path,bytes)
        ?:return null
    if(metadata.objectId!=id.toString()||metadata.size!=bytes||metadata.modified<=0)return null
    val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(account,path,bytes,id.toString(),metadata.modified,metadata.checksum)
    val current=NexusCloudIdentity.selected(c,uri)
    if(current.fsId!=id||current.bytes!=bytes)return null
    return ReviewMedia(uri,path.substringAfterLast('/'),FgTeraboxClient.mime(path))
}

@Composable
private fun DecodedMediaCase(row:NexusMediaDuplicateDiscovery.ReviewCase,busy:Boolean,
    onDecision:(suspend ()->Boolean)->Unit,onLater:()->Unit,onMessage:(String)->Unit){
    val app=LocalContext.current.applicationContext
    val mimeA=FgTeraboxClient.mime(row.firstName);val mimeB=FgTeraboxClient.mime(row.secondName)
    val a=row.takeIf{it.available}?.let{ReviewMedia(it.firstUri,it.firstName,mimeA)}
    val b=row.takeIf{it.available}?.let{ReviewMedia(it.secondUri,it.secondName,mimeB)}
    var reference by rememberSaveable(row.key){mutableStateOf(false)}
    Box(Modifier.fillMaxSize()){
        // Switch actual viewers, rather than simultaneously playing two
        // overlaid audio/video originals. The ordinary viewer retains its
        // exact source progress and controls.
        key(reference){ReviewOriginal(if(reference)b else a,if(reference)row.secondName else row.firstName,Modifier.fillMaxSize(),onMessage)}
        Box(Modifier.align(Alignment.BottomCenter)){
            ReviewOverlay(if(reference)row.secondName else row.firstName,"Possible equivalent media"){
                if(!row.available)Text("An exact original is temporarily unavailable. No deletion is authorized.",color=NexusVisual.muted,fontSize=12.sp)
                else{
                    val w=row.witness
                    Text("Actual decoded evidence · "+w.optInt("visualFrames")+" visual frames · "+w.optInt("audioWindows")+" audio windows",color=NexusVisual.muted,fontSize=12.sp)
                    Text("Similarity is uncertain. Distinct cuts, performances, subtitles or treatments may remain.",color=NexusVisual.muted,fontSize=12.sp)
                    ReviewAction(if(reference)"Show first original" else "Show comparison original",!busy,{reference=!reference})
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    ReviewAction("Keep both",!busy&&row.available,{onDecision{withContext(Dispatchers.IO){NexusMediaDuplicateDiscovery.decideReview(app,row,"kept")}}},NexusVisual.text)
                    ReviewAction("Later",!busy,onLater,NexusVisual.muted)
                    ReviewAction("Related · retain",!busy&&row.available,{onDecision{withContext(Dispatchers.IO){NexusMediaDuplicateDiscovery.decideReview(app,row,"related")}}})
                }
                Text("Neither decision retires an original. Verified duplicate cleanup remains independent.",color=NexusVisual.muted,fontSize=12.sp)
            }
        }
    }
}

@Composable
private fun OrganizationCase(row:NexusRegistry.OrganizationReview,queue:String,busy:Boolean,
    onDecision:(suspend ()->Boolean)->Unit,onLater:()->Unit,onDetails:()->Unit,onMessage:(String)->Unit){
    val c=LocalContext.current;val app=c.applicationContext;val registry=remember{NexusRegistry(app)}
    val media by produceState<ReviewMedia?>(null,row){value=runCatching{withContext(Dispatchers.IO){exactCloud(app,row.account(),row.path(),row.fsId(),row.bytes())}}.getOrNull()}
    val pair by produceState<NexusLibraryDuplicateDiscovery.ReviewPair?>(null,row){
        if(queue=="duplicates")value=runCatching{withContext(Dispatchers.IO){NexusLibraryDuplicateDiscovery.reviewPair(app,row)}}.getOrNull()
    }
    var reference by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf(false)}
    var namingOpen by rememberSaveable{mutableStateOf(false)}
    val naming by produceState<NexusAcquiredOrganization.ReviewNaming?>(null,row,media){
        if(queue=="identification"&&media!=null)value=runCatching{withContext(Dispatchers.IO){
            NexusAcquiredOrganization.reviewNaming(app,checkNotNull(media).uri)
        }}.getOrNull()
    }
    var name by rememberSaveable{mutableStateOf("")}
    var detail by rememberSaveable{mutableStateOf("")}
    var objectModel by rememberSaveable{mutableStateOf(false)}
    val peer=pair?.let{ReviewMedia(it.keeperUri,it.keeperName,FgTeraboxClient.mime(it.keeperName))}
    Box(Modifier.fillMaxSize()){
        ReviewOriginal(media,row.path().substringAfterLast('/'),Modifier.fillMaxSize().alpha(if(reference&&peer!=null)0f else 1f).zIndex(if(reference)0f else 1f),onMessage)
        if(peer!=null)ReviewOriginal(peer,peer.title,Modifier.fillMaxSize().alpha(if(reference)1f else 0f).zIndex(if(reference)1f else 0f),onMessage)
        Box(Modifier.align(Alignment.BottomCenter).zIndex(2f)){
            ReviewOverlay(row.path().substringAfterLast('/'),if(queue=="duplicates")"Keep these originals separate?" else row.reason()){
                if(queue=="duplicates"&&pair!=null)Text("Hold to see the reference original",color=NexusVisual.accent,
                    modifier=Modifier.fillMaxWidth().pointerInput(row){
                        awaitEachGesture{awaitFirstDown(requireUnconsumed=false);reference=true
                            try{waitForUpOrCancellation()}finally{reference=false}}
                    }.padding(vertical=12.dp))
                if(row.proposedFolder().isNotBlank())Text("Proposed destination · "+row.proposedFolder(),color=NexusVisual.muted,fontSize=13.sp)
                if(queue=="identification")Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    ReviewAction("Later",!busy,onLater,NexusVisual.muted)
                    ReviewAction("Correct identity",!busy&&media!=null&&naming!=null,{
                        detail=naming?.performer.orEmpty();namingOpen=true
                    })
                }else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    ReviewAction(if(queue=="duplicates")"Keep both" else "Keep here",!busy&&media!=null,{
                        onDecision({withContext(Dispatchers.IO){
                            val exact=NexusCloudIdentity.selected(app,checkNotNull(media).uri)
                            exact.fsId==row.fsId()&&exact.bytes==row.bytes()&&registry.decideOrganizationReview(row,"dismissed")
                        }})
                    },NexusVisual.text)
                    ReviewAction("Later",!busy,onLater,NexusVisual.muted)
                    ReviewAction(if(queue=="duplicates")"Duplicate…" else "Confirm",!busy&&media!=null&&
                        (if(queue=="duplicates")pair!=null else row.proposedFolder().startsWith("/")),{confirm=true},if(queue=="duplicates")REVIEW_ROSE else NexusVisual.accent)
                }
                if(queue!="duplicates"&&row.proposedFolder().isBlank())ReviewAction("Inspect original",!busy&&media!=null,{
                    media?.let{NexusFileOpen.openForReview(c as Activity,it.uri,it.mime,it.title,-1L)}
                })
            }
        }
    }
    if(namingOpen&&naming!=null)AlertDialog(onDismissRequest={namingOpen=false},title={Text("Correct existing identity")},text={
        Column{
            if(naming?.kind=="character_model")ReviewAction(if(objectModel)"Object model · Change" else "Character model · Change",!busy,{objectModel=!objectModel})
            val hint=if(objectModel)"Object name" else "Canonical character name, alias or ID"
            BasicTextField(name,{name=it},textStyle=TextStyle(color=NexusVisual.text,fontSize=16.sp),singleLine=true,
                cursorBrush=SolidColor(NexusVisual.accent),modifier=Modifier.fillMaxWidth().padding(vertical=16.dp),
                decorationBox={inner->Box{if(name.isBlank())Text(hint,color=NexusVisual.muted);inner()}})
            if(!objectModel)BasicTextField(detail,{detail=it},textStyle=TextStyle(color=NexusVisual.text,fontSize=16.sp),singleLine=true,
                cursorBrush=SolidColor(NexusVisual.accent),modifier=Modifier.fillMaxWidth().padding(vertical=12.dp),
                decorationBox={inner->Box{if(detail.isBlank())Text(if(naming?.kind=="cosplay")"Cosplayer name" else "Transformation (if applicable)",color=NexusVisual.muted);inner()}})
            Text("No Character Knowledge is created from this file. The selected original and existing canonical identity must both be verified.",color=NexusVisual.muted,fontSize=12.sp)
        }
    },confirmButton={TextButton(enabled=!busy&&name.isNotBlank()&&(naming?.kind!="cosplay"||detail.isNotBlank()),onClick={
        val selected=checkNotNull(naming);val actual=checkNotNull(media);val entered=name;val extra=detail
        namingOpen=false
        onDecision({withContext(Dispatchers.IO){
            val live=NexusAcquiredOrganization.reviewNaming(app,actual.uri)?:return@withContext false
            if(live!=selected||!registry.pendingOrganizationReview(row))return@withContext false
            val identity=NexusCanonicalNaming.identity(app,if(objectModel)"object_model" else selected.kind,entered,
                if(objectModel)entered else extra,selected.album)
            val ok=NexusCanonicalNaming.recordReviewed(app,actual.uri,actual.title,actual.mime,identity){registry.pendingOrganizationReview(row)}
            // Only confirmed, retained exact identity leaves Review.
            ok&&(registry.decideOrganizationReview(row,"approved")||!registry.pendingOrganizationReview(row))
        }})
    }){Text("Apply")}},dismissButton={TextButton(onClick={namingOpen=false}){Text("Cancel")}})
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text(if(queue=="duplicates")"Confirm duplicate" else "Confirm filing")},text={
        Text(if(queue=="duplicates")"The original is removed only if the exact survivor and all preservation requirements are verified."
            else "Move this exact original into the proposed existing folder. No overwrites.")
    },confirmButton={TextButton(onClick={
        confirm=false
        onDecision({withContext(Dispatchers.IO){
            if(queue=="duplicates")NexusLibraryDuplicateDiscovery.confirmReviewPair(app,row,checkNotNull(pair)){!Thread.currentThread().isInterrupted}
            else{
                val exact=NexusCloudIdentity.selected(app,checkNotNull(media).uri)
                check(exact.fsId==row.fsId()&&exact.bytes==row.bytes()&&registry.pendingOrganizationReview(row))
                val cloud=FgTeraboxClient.forScope(app,row.account())
                val target=cloud.directoryIdentity(row.account(),row.proposedFolder())
                val moved=NexusCloudOperations.move(app,exact,row.proposedFolder(),row.path().substringAfterLast('/'),
                    expectedDestinationId=target,canProceed={registry.pendingOrganizationReview(row)})
                moved.state=="MOVED" // verified mover already reconciles exact pending review
            }
        }})
    }){Text("Confirm")}},dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
}

@Composable
private fun VideoJunkCase(row:NexusVideoFrameAutomation.JunkSuggestion,busy:Boolean,
    onDecision:(suspend ()->Boolean)->Unit,onLater:()->Unit,onMessage:(String)->Unit){
    val c=LocalContext.current;val app=c.applicationContext
    val media by produceState<ReviewMedia?>(null,row){value=runCatching{withContext(Dispatchers.IO){exactCloud(app,row.account,row.path,row.fsId,row.bytes)}}.getOrNull()}
    fun judge(value:String){
        onDecision({withContext(Dispatchers.IO){
            val signal=CancellationSignal()
            val target=NexusVideoFrameAutomation.prepareSuggestedJunkJudgement(app,row,signal)?:return@withContext false
            NexusVideoFrameAutomation.recordOwnerJunkJudgement(app,target,value,java.util.UUID.randomUUID().toString(),signal)
            // Recording is independent of deleting; removal is a separately
            // verified ordinary Automation operation, not a disappearance.
            true
        }})
    }
    Box(Modifier.fillMaxSize()){
        ReviewOriginal(media,row.path.substringAfterLast('/'),Modifier.fillMaxSize(),onMessage)
        Box(Modifier.align(Alignment.BottomCenter)){
            ReviewOverlay(row.path.substringAfterLast('/'),"Is this Junk?"){
                Text("Actual video · ${(row.observedFraction*100).toInt()}% observed",color=NexusVisual.muted,fontSize=13.sp)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    ReviewAction("Keep",!busy&&media!=null,{judge("not-junk")},REVIEW_GREEN)
                    ReviewAction("Later",!busy,onLater,NexusVisual.muted)
                    ReviewAction("Confirm Junk",!busy&&media!=null,{judge("junk")},REVIEW_ROSE)
                }
            }
        }
    }
}

/** Actual signed reference projection, not a crop of the reviewed image or
 * an identity inferred from Gallery material. Missing reference stays blank. */
@Composable
private fun ReviewPortrait(candidate:NexusImmersiveReview.Candidate,size:androidx.compose.ui.unit.Dp=44.dp){
    val app=LocalContext.current.applicationContext
    val portrait by produceState<android.graphics.Bitmap?>(null,candidate.id,candidate.series){
        if(!candidate.id.matches(Regex("CH[0-9]+"))||!candidate.series.matches(Regex("SE[0-9]+")))return@produceState
        val signal=CancellationSignal()
        try{
            value=runInterruptible(Dispatchers.IO){
                val indexed=NexusK07Transfer.characterLookup(app,candidate.id,candidate.series,signal,true)
                    .singleOrNull()?:return@runInterruptible null
                val character=indexed.getJSONObject("character")
                val link=NexusKnowledgeQuestions.characterLink(character)?:return@runInterruptible null
                val row=NexusKnowledgeFiles.resolveAssociatedCharacter(app,link,signal)?:return@runInterruptible null
                if(row.optString("canonicalIdentity")!=candidate.id)return@runInterruptible null
                NexusVisualKnowledge.read(app,NexusKnowledgeFiles.binding(row),signal){native->
                    val response=JSONObject(native.request(JSONObject().put("method","nativeInvoke")
                        .put("operation","character.observations").put("inputs",JSONObject()).toString()))
                    val source=response.optJSONObject("result")?.optJSONObject("observations")
                        ?.optJSONArray("originals")?.optJSONObject(0)?:return@read null
                    if(source.optString("canonicalResourceSha256")!=source.optString("sha256")||
                        !source.optString("sha256").matches(Regex("[0-9a-f]{64}")))return@read null
                    val detailed=source.optString("detailRgba")
                    val side=if(detailed.length==64*64*8)64 else 32
                    val hex=if(side==64)detailed else source.optString("rgba")
                    if(hex.length!=side*side*8)return@read null
                    val pixels=IntArray(side*side){i->
                        val offset=i*8
                        android.graphics.Color.argb(hex.substring(offset+6,offset+8).toInt(16),
                            hex.substring(offset,offset+2).toInt(16),hex.substring(offset+2,offset+4).toInt(16),
                            hex.substring(offset+4,offset+6).toInt(16))
                    }
                    android.graphics.Bitmap.createBitmap(pixels,side,side,android.graphics.Bitmap.Config.ARGB_8888)
                }
            }
        }catch(e:CancellationException){signal.cancel();throw e}
        catch(_:Exception){value=null}
    }
    portrait?.let{Image(it.asImageBitmap(),"Reference "+candidate.name,
        Modifier.size(size).clip(CircleShape),contentScale=ContentScale.Fit)}
}

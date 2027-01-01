package com.asterion.nexus

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ailm.android.ui.theme.AsterionHeadingFamily
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runInterruptible

/** Restrained colours for the actual aggregate's band, never for a rating
 * policy or Download selection. */
internal fun nexusTierColor(tier:String?)=when(tier){
    "EX"->Color(0xFFE9DDB8)
    "SS"->Color(0xFFD8CBE8)
    "S"->Color(0xFFC2DFEF)
    "A"->Color(0xFFAFD2C6)
    "B"->Color(0xFFBDC8D0)
    "C"->Color(0xFFB7BDBF)
    "D"->Color(0xFFD5C5AA)
    "E"->Color(0xFFD8B6AD)
    "F"->Color(0xFFDDA5AE)
    else->NexusVisual.muted
}

private const val TIER_PAGE=NexusTierPresentation.PAGE_SIZE

/** A preceding row accompanies every noninitial page so that group labels
 * remain correct even when reopening in the middle of a huge ranking. */
private data class NexusTierWindow(val start:Int,val entries:List<NexusPreferenceTiers.Ranked>){
    fun entry(index:Int)=entries.getOrNull(index-start)
}
private data class PreparedTierViewport(
    val before:Long,val after:Long,val count:Int,val target:Int,val windows:Map<Int,NexusTierWindow>
)
private class NexusTierViewport {
    var count by mutableStateOf<Int?>(null)
    var error by mutableStateOf(false)
    var generation by mutableIntStateOf(0)
    var appliedRevision by mutableStateOf<Long?>(null)
    val pages=mutableStateMapOf<Int,NexusTierWindow>()
    val failed=mutableStateMapOf<Int,Boolean>()
}
private suspend fun <T> tierQuery(block:()->T):Result<T> = runInterruptible(Dispatchers.IO){
    try{Result.success(block())}
    catch(cancellation:CancellationException){throw cancellation}
    catch(error:Exception){Result.failure(error)}
}

/** A read-only view over the evolving preference Knowledge projection. The
 * caller owns the top four Automation tabs and shared system chrome. */
@Composable
internal fun NexusAutomationTiersPane(modifier:Modifier=Modifier){
    val app=LocalContext.current.applicationContext
    val focus=LocalFocusManager.current
    val interaction by rememberUpdatedState(LocalNexusContentInteraction.current)
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,_->resumed=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)}
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }

    var category by rememberSaveable{mutableStateOf("")}
    var query by rememberSaveable{mutableStateOf("")}
    var searching by rememberSaveable{mutableStateOf(false)}
    var choosing by rememberSaveable{mutableStateOf(false)}
    var detailKey by rememberSaveable{mutableStateOf<String?>(null)}
    var detailCategory by rememberSaveable{mutableStateOf("")}
    var detailName by rememberSaveable{mutableStateOf("")}
    val listState=rememberLazyListState()
    var revision by remember{mutableStateOf<Long?>(null)}
    var categories by remember{mutableStateOf<List<NexusPreferenceTiers.Category>?>(null)}
    var categoryError by remember{mutableStateOf(false)}
    var reload by remember{mutableIntStateOf(0)}

    // A revision read is cheap; only actual retained evidence changes cause
    // queries to refresh. No synthetic observations or media operations.
    LaunchedEffect(app,resumed,reload){
        if(!resumed&&revision!=null)return@LaunchedEffect
        do{
            tierQuery{NexusPreferenceTiers.revision(app)}.onSuccess{revision=it}.onFailure{
                if(revision==null)categoryError=true
            }
            if(!resumed)break
            delay(3_000)
        }while(true)
    }
    LaunchedEffect(app,revision,reload){
        if(revision==null&&!categoryError)return@LaunchedEffect
        tierQuery{NexusPreferenceTiers.categories(app)}.onSuccess { next->
            categories=next
            categoryError=false
            if(next.none{it.id==category}){
                category=next.firstOrNull()?.id.orEmpty()
            }
        }.onFailure { categoryError=true }
    }

    val normalizedQuery=query.trim()
    val anchorScope="$category\u0000$normalizedQuery"
    var savedScope by rememberSaveable{mutableStateOf("")}
    var savedTerm by rememberSaveable{mutableStateOf<String?>(null)}
    var savedOffset by rememberSaveable{mutableIntStateOf(0)}
    // A changed authority revision does not discard the displayed viewport.
    // New ranking windows are staged off-main and swapped only when ready.
    val viewport=remember(app,category,normalizedQuery){NexusTierViewport()}
    LaunchedEffect(viewport,revision,reload){
        val announced=revision?:return@LaunchedEffect
        if(category.isEmpty())return@LaunchedEffect
        if(normalizedQuery.isNotEmpty()&&viewport.count==null)delay(160)
        while(true){
            snapshotFlow{listState.isScrollInProgress}.first{!it}
            val oldIndex=listState.firstVisibleItemIndex
            val oldOffset=listState.firstVisibleItemScrollOffset
            val visibleTerm=viewport.pages[oldIndex/TIER_PAGE]?.entry(oldIndex)?.term?.key
            val retainedKey=visibleTerm?:savedTerm.takeIf{savedScope==anchorScope}
            val retainedOffset=if(visibleTerm!=null)oldOffset else if(retainedKey!=null)savedOffset else oldOffset
            val outcome=tierQuery{
                val before=NexusPreferenceTiers.revision(app)
                val count=NexusPreferenceTiers.rowCount(app,category,normalizedQuery)
                val exact=retainedKey?.let{NexusPreferenceTiers.rowIndex(app,category,normalizedQuery,it)}
                val target=NexusTierPresentation.targetIndex(count,oldIndex,exact)
                val windows=NexusTierPresentation.nearbyPages(target,count).associateWith{page->
                    val range=NexusTierPresentation.pageRange(page)
                    NexusTierWindow(range.first,NexusPreferenceTiers.rows(app,category,normalizedQuery,
                        range.first,range.last-range.first+1))
                }
                PreparedTierViewport(before,NexusPreferenceTiers.revision(app),count,target,windows)
            }
            val next=outcome.getOrNull()
            if(next==null){
                viewport.error=true
                break
            }
            if(next.before!=next.after||next.after!=announced){
                // The backing authority moved during a paged read. Never
                // mix rank windows from different revisions.
                revision=next.after
                if(next.after!=announced)break
                continue
            }
            if(listState.isScrollInProgress||oldIndex!=listState.firstVisibleItemIndex||
                oldOffset!=listState.firstVisibleItemScrollOffset)continue
            val offset=retainedOffset.coerceAtLeast(0)
            if(next.count>0)listState.requestScrollToItem(next.target,offset)
            Snapshot.withMutableSnapshot{
                viewport.count=next.count
                viewport.pages.clear()
                viewport.pages.putAll(next.windows)
                viewport.failed.clear()
                viewport.error=false
                viewport.appliedRevision=next.after
                viewport.generation++
            }
            break
        }
    }
    val total=viewport.count
    val currentGeneration=viewport.generation
    val appliedRevision=viewport.appliedRevision
    // Keep only nearby ranked pages in memory. Long scroll jumps request
    // indexed windows. During revision replacement retain the old visible
    // pages; don't populate them with newer rank positions.
    LaunchedEffect(viewport,total,choosing,detailKey,currentGeneration,revision){
        if(total==null||total<=0||choosing||detailKey!=null||appliedRevision!=revision)return@LaunchedEffect
        snapshotFlow{
            listState.layoutInfo.visibleItemsInfo.map{it.index/TIER_PAGE}.distinct()
        }.collectLatest { visible->
            if(visible.isEmpty())return@collectLatest
            val last=(total-1)/TIER_PAGE
            val wanted=visible.flatMap{listOf(it,it+1,it-1)}.filter{it in 0..last}.distinct()
            for(page in wanted){
                if(viewport.pages.containsKey(page)||viewport.failed.containsKey(page))continue
                val range=NexusTierPresentation.pageRange(page)
                val start=range.first
                val size=range.last-range.first+1
                val result=tierQuery{
                    val before=NexusPreferenceTiers.revision(app)
                    val rows=if(before==appliedRevision)NexusPreferenceTiers.rows(app,category,normalizedQuery,start,size)
                        else emptyList()
                    Triple(before,NexusPreferenceTiers.revision(app),rows)
                }
                if(viewport.generation!=currentGeneration)return@collectLatest
                val pageResult=result.getOrNull()
                if(pageResult==null){viewport.failed[page]=true;continue}
                if(pageResult.first!=appliedRevision||pageResult.second!=appliedRevision){
                    revision=pageResult.second
                    return@collectLatest
                }
                viewport.pages[page]=NexusTierWindow(start,pageResult.third)
            }
            if(viewport.generation==currentGeneration){
                viewport.pages.keys.toList().filter{it !in wanted}.forEach{viewport.pages.remove(it)}
                viewport.failed.keys.toList().filter{it !in wanted}.forEach{viewport.failed.remove(it)}
            }
        }
    }
    LaunchedEffect(viewport,choosing,detailKey){
        if(choosing||detailKey!=null)return@LaunchedEffect
        snapshotFlow{
            val index=listState.firstVisibleItemIndex
            val key=viewport.pages[index/TIER_PAGE]?.entry(index)?.term?.key
            key?.let{it to listState.firstVisibleItemScrollOffset}
        }.collectLatest { position->
            if(position!=null){
                savedScope=anchorScope
                savedTerm=position.first
                savedOffset=position.second
            }
        }
    }

    fun resetPosition(){
        savedScope=""
        savedTerm=null
        savedOffset=0
        listState.requestScrollToItem(0)
    }
    fun closeSearch(){
        searching=false
        if(query.isNotEmpty()){query="";resetPosition()}
        focus.clearFocus()
    }
    BackHandler(enabled=detailKey!=null||choosing||searching){
        when{
            detailKey!=null->detailKey=null
            choosing->choosing=false
            else->closeSearch()
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().background(NexusVisual.canvas).padding(horizontal=22.dp)){
        val narrow=maxWidth<320.dp
        val bandWidth=if(narrow)38.dp else 47.dp
        val ratingsWidth=if(narrow)64.dp else 76.dp
        val scoreWidth=if(narrow)56.dp else 72.dp
        Column(Modifier.fillMaxSize()){
        when{
            choosing->NexusTierCategorySelector(
                categories=categories.orEmpty(),active=category,
                onClose={choosing=false},
                onChoose={chosen->
                    if(category!=chosen){category=chosen;query="";searching=false;resetPosition()}
                    choosing=false;interaction()
                }
            )
            detailKey!=null->NexusTierDetails(
                term=NexusPreferenceTiers.Term(detailCategory,detailKey.orEmpty(),detailName),
                categoryLabel=categories.orEmpty().firstOrNull{it.id==detailCategory}?.label.orEmpty(),
                revision=revision,onClose={detailKey=null}
            )
            else->{
                val categoryLabel=categories.orEmpty().firstOrNull{it.id==category}?.label?:"Tiers"
                Row(Modifier.fillMaxWidth().padding(top=8.dp,bottom=12.dp).heightIn(min=52.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Row(Modifier.weight(1f).clickable(role=Role.Button,enabled=categories?.isNotEmpty()==true){
                        focus.clearFocus();choosing=true;interaction()
                    },verticalAlignment=Alignment.CenterVertically){
                        Text(categoryLabel,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold,
                            modifier=Modifier.weight(1f,fill=false).padding(end=12.dp),color=NexusVisual.text)
                        NexusActionMark("Chevron",NexusVisual.accent,16,"Choose tier list")
                    }
                    NexusFloatingAction(if(searching)"Close" else "Search",if(searching)"Close category search" else "Search $categoryLabel"){
                        interaction()
                        if(searching)closeSearch() else searching=true
                    }
                }
                if(searching){
                    val requester=remember{FocusRequester()}
                    BasicTextField(
                        value=query,onValueChange={if(it!=query){query=it;resetPosition()}},
                        modifier=Modifier.fillMaxWidth().heightIn(min=46.dp).focusRequester(requester)
                            .padding(horizontal=2.dp,vertical=10.dp).semantics{contentDescription="Search $categoryLabel"},
                        singleLine=true,textStyle=MaterialTheme.typography.bodyLarge.copy(color=NexusVisual.text),
                        cursorBrush=SolidColor(NexusVisual.accent),
                        decorationBox={inner->
                            Box{
                                if(query.isEmpty())Text("Search $categoryLabel",color=NexusVisual.muted,
                                    style=MaterialTheme.typography.bodyLarge)
                                inner()
                            }
                        }
                    )
                    LaunchedEffect(Unit){requester.requestFocus()}
                    Spacer(Modifier.height(1.dp).fillMaxWidth().background(NexusVisual.border.copy(alpha=.45f)))
                }
                Row(Modifier.fillMaxWidth().padding(top=18.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically){
                    Spacer(Modifier.width(bandWidth))
                    Text(NexusTierPresentation.columnName(category),Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.muted)
                    Text("Ratings",Modifier.width(ratingsWidth),fontSize=12.sp,color=NexusVisual.muted,textAlign=TextAlign.End)
                    Text("Score",Modifier.width(scoreWidth),fontSize=12.sp,color=NexusVisual.muted,textAlign=TextAlign.End)
                }
                if(total!=null&&viewport.error){
                    Text("Refresh unavailable · Retry",Modifier.clickable(role=Role.Button){reload++}.padding(vertical=7.dp),
                        color=NexusVisual.accent,style=MaterialTheme.typography.bodySmall)
                }
                when{
                    (categoryError||viewport.error)&&total==null->NexusTierMessage("Preference evidence could not be read.","Retry"){reload++}
                    total==null->NexusTierMessage("Reading personal preference evidence…")
                    total==0->NexusTierMessage(if(normalizedQuery.isEmpty())
                        "No personal evaluations for this tier list yet." else "No ranked entries match this search.")
                    else->LazyColumn(
                        state=listState,
                        modifier=Modifier.weight(1f).fillMaxWidth(),
                        contentPadding=PaddingValues(top=2.dp,bottom=92.dp)
                    ){
                        items(total){index->
                            val page=index/TIER_PAGE
                            val loaded=viewport.pages[page]
                            val row=loaded?.entry(index)
                            if(row==null){
                                val visibleStart=maxOf(page*TIER_PAGE,listState.firstVisibleItemIndex)
                                Box(Modifier.fillMaxWidth().height(49.dp),contentAlignment=Alignment.CenterStart){
                                    if(index==visibleStart&&viewport.failed.containsKey(page)){
                                        Text("Could not load ranks · Retry",Modifier.clickable(role=Role.Button){reload++},
                                            color=NexusVisual.accent,style=MaterialTheme.typography.bodyMedium)
                                    }else if(index==visibleStart&&loaded==null){
                                        Text("Loading ranks…",color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                                    }else if(loaded!=null){
                                        // The projection changed during this read. Re-query
                                        // on the next authority revision, never invent a row.
                                        if(index==visibleStart)Text("Ranks changed · Refresh",Modifier.clickable{reload++},
                                            color=NexusVisual.accent,style=MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }else{
                                val band=row.score.tier
                                val startsBand=NexusTierPresentation.startsBand(
                                    band,loaded?.entry(index-1)?.score?.tier,index==0)
                                NexusTierRankRow(row,startsBand,index==0,bandWidth,ratingsWidth,scoreWidth){
                                    focus.clearFocus()
                                    detailCategory=row.term.category
                                    detailName=row.term.name
                                    detailKey=row.term.key
                                    interaction()
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun NexusTierRankRow(
    row:NexusPreferenceTiers.Ranked,startsBand:Boolean,first:Boolean,
    bandWidth:Dp,ratingsWidth:Dp,scoreWidth:Dp,onOpen:()->Unit
){
    val tier=row.score.tier
    val tone=nexusTierColor(tier)
    if(startsBand&&!first)Spacer(Modifier.height(17.dp))
    Row(Modifier.fillMaxWidth().heightIn(min=49.dp).clickable(role=Role.Button,onClick=onOpen),
        verticalAlignment=Alignment.CenterVertically){
        Text(if(startsBand)tier.orEmpty() else "",Modifier.width(bandWidth),fontSize=19.sp,
            fontWeight=FontWeight.Bold,fontFamily=AsterionHeadingFamily,color=tone)
        Text(row.term.name,Modifier.weight(1f).padding(end=8.dp,top=6.dp,bottom=6.dp),
            color=NexusVisual.text,fontWeight=FontWeight.Medium,style=MaterialTheme.typography.bodyMedium)
        Text(NexusTierPresentation.count(row.score.count),Modifier.width(ratingsWidth),color=NexusVisual.muted,
            fontSize=13.sp,textAlign=TextAlign.End)
        Text(NexusTierPresentation.signed(row.score.display),Modifier.width(scoreWidth),color=tone,
            fontSize=17.sp,fontWeight=FontWeight.Bold,textAlign=TextAlign.End)
    }
}

@Composable
private fun NexusTierCategorySelector(
    categories:List<NexusPreferenceTiers.Category>,active:String,onClose:()->Unit,onChoose:(String)->Unit
){
    var search by rememberSaveable{mutableStateOf("")}
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically){
        NexusFloatingAction("Back","Back to current tier list",onClose)
        Text("Tier lists",style=MaterialTheme.typography.titleLarge,color=NexusVisual.text)
    }
    BasicTextField(search,{search=it},Modifier.fillMaxWidth().padding(vertical=16.dp),
        singleLine=true,textStyle=MaterialTheme.typography.bodyLarge.copy(color=NexusVisual.text),
        cursorBrush=SolidColor(NexusVisual.accent),decorationBox={inner->
            Row(verticalAlignment=Alignment.CenterVertically){
                NexusActionMark("Search",NexusVisual.accent,20,"Search tier lists")
                Spacer(Modifier.width(14.dp))
                Box(Modifier.weight(1f)){
                    if(search.isEmpty())Text("Search tier lists",color=NexusVisual.muted,
                        style=MaterialTheme.typography.bodyLarge)
                    inner()
                }
            }
        })
    val matching=remember(categories,search){categories.filter{it.label.contains(search.trim(),ignoreCase=true)}}
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=96.dp)){
        items(matching.size,key={matching[it].id}){index->
            val entry=matching[index]
            Row(Modifier.fillMaxWidth().heightIn(min=54.dp).clickable(role=Role.Button){onChoose(entry.id)},
                verticalAlignment=Alignment.CenterVertically){
                Text(entry.label,Modifier.weight(1f),style=MaterialTheme.typography.bodyLarge,
                    color=if(entry.id==active)NexusVisual.accent else NexusVisual.text,
                    fontWeight=if(entry.id==active)FontWeight.Bold else FontWeight.Normal)
                if(entry.id==active)NexusActionMark("Review",NexusVisual.accent,20,"Selected")
            }
        }
    }
}

@Composable
private fun NexusTierDetails(
    term:NexusPreferenceTiers.Term,categoryLabel:String,revision:Long?,onClose:()->Unit
){
    val app=LocalContext.current.applicationContext
    var score by remember(term){mutableStateOf<NexusPreferenceTiers.Score?>(null)}
    var failed by remember(term){mutableStateOf(false)}
    var retry by remember{mutableIntStateOf(0)}
    LaunchedEffect(app,term,revision,retry){
        failed=false
        tierQuery{NexusPreferenceTiers.score(app,term)}
            .onSuccess{score=it}.onFailure{failed=true}
    }
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically){
        NexusFloatingAction("Back","Back to tier list",onClose)
        Text(term.name,Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,color=NexusVisual.text,
            fontWeight=FontWeight.Bold)
    }
    if(categoryLabel.isNotEmpty())Text(categoryLabel,color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall,
        modifier=Modifier.padding(start=48.dp))
    val current=score
    if(current!=null&&failed){
        Text("Refresh unavailable · Retry",Modifier.clickable(role=Role.Button){retry++}.padding(vertical=7.dp),
            color=NexusVisual.accent,style=MaterialTheme.typography.bodySmall)
    }
    when{
        failed&&current==null->NexusTierMessage("Evidence details could not be read.","Retry"){retry++}
        current==null->NexusTierMessage("Reading supporting evidence…")
        current.count==0L->NexusTierMessage("No remaining attributable personal evaluations.")
        else->LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(top=34.dp,bottom=96.dp)){
            item{
                val tone=nexusTierColor(current.tier)
                Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){
                    Text(NexusTierPresentation.signed(current.display),fontSize=48.sp,fontFamily=AsterionHeadingFamily,
                        fontWeight=FontWeight.Bold,color=tone)
                    Text("${current.tier.orEmpty()} · ${NexusTierPresentation.count(current.count)} evaluations",
                        color=tone,style=MaterialTheme.typography.bodyLarge)
                }
                Spacer(Modifier.height(52.dp))
                Text("Supporting evidence",style=MaterialTheme.typography.titleMedium,color=NexusVisual.text)
                Spacer(Modifier.height(16.dp))
                NexusTierDetailRow("Personal file ratings",NexusTierPresentation.count(current.fileCount))
                NexusTierDetailRow("Direct attributable evaluations",NexusTierPresentation.count(current.directCount))
                NexusTierDetailRow("Signed sum",if(current.sum>0)"+${NexusTierPresentation.count(current.sum)}"
                    else NexusTierPresentation.count(current.sum))
                NexusTierDetailRow("Evaluations",NexusTierPresentation.count(current.count))
                Spacer(Modifier.height(26.dp))
                Text("Aggregate = ${current.sum} / ${current.count}",style=MaterialTheme.typography.bodyLarge,color=NexusVisual.text)
                Text("Rounded for display only. Suggested ratings and autonomous choices are not personal evaluations.",
                    color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall,
                    modifier=Modifier.padding(top=10.dp))
            }
        }
    }
}
@Composable
private fun NexusTierDetailRow(name:String,value:String){
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
        Text(name,Modifier.weight(1f).padding(end=12.dp),color=NexusVisual.text,
            style=MaterialTheme.typography.bodyMedium)
        Text(value,color=NexusVisual.accent,style=MaterialTheme.typography.bodyLarge,textAlign=TextAlign.End)
    }
}
@Composable
private fun NexusTierMessage(message:String,action:String?=null,onAction:()->Unit={}){
    Column(Modifier.fillMaxWidth().padding(top=25.dp,bottom=30.dp)){
        Text(message,color=NexusVisual.muted,style=MaterialTheme.typography.bodyMedium)
        if(action!=null)Text(action,Modifier.clickable(role=Role.Button,onClick=onAction).padding(vertical=16.dp),
            color=NexusVisual.accent,style=MaterialTheme.typography.labelLarge)
    }
}

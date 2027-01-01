package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.ailm.android.runtime.PersonalRating
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONObject

/** All four optional investigations remain local to Laboratory; none is a
 * background processing control, acquisition rule, or second preference model. */
@Composable
internal fun NexusAutomationLabPane(modifier:Modifier=Modifier){
    val app=LocalContext.current.applicationContext
    val holder=rememberSaveableStateHolder()
    val pages=listOf("Relationships","Comparisons","Questions","Feature ratings")
    var page by rememberSaveable{mutableStateOf(pages.first())}
    var revision by remember{mutableLongStateOf(-1L)}
    LaunchedEffect(app){
        while(true){
            try{revision=runInterruptible(Dispatchers.IO){NexusPreferenceTiers.revision(app)}}
            catch(cancel:CancellationException){throw cancel}catch(_:Exception){}
            delay(2400)
        }
    }
    Column(modifier.fillMaxSize().background(NexusVisual.canvas)){
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),
            horizontalArrangement=Arrangement.spacedBy(20.dp)){
            for(label in pages){
                Column(Modifier.clickable{page=label}.padding(vertical=10.dp)){
                    Text(label,fontSize=13.sp,color=if(page==label)NexusVisual.accent else NexusVisual.muted,
                        fontWeight=if(page==label)FontWeight.SemiBold else FontWeight.Normal)
                    if(page==label)Canvas(Modifier.width(20.dp).height(5.dp).padding(top=3.dp)){
                        drawLine(NexusVisual.accent,Offset(0f,size.height/2),Offset(size.width,size.height/2),1.dp.toPx())
                    }
                }
            }
        }
        holder.SaveableStateProvider(page){
            Box(Modifier.weight(1f).fillMaxWidth()){
                when(page){
                    "Relationships"->NexusLabRelationships(revision)
                    "Comparisons"->NexusLabComparisons()
                    "Questions"->NexusLabQuestions()
                    "Feature ratings"->NexusLabFeatureRatings()
                }
            }
        }
    }
}

private fun signed(score:Int?)=NexusTierPresentation.signed(score)
private fun sampleLabel(count:Long)=if(count==1L)"1 evaluation" else "${NexusTierPresentation.count(count)} evaluations"
private fun scoreTint(tier:String?)=nexusTierColor(tier)
@Composable private fun LabAction(label:String,modifier:Modifier=Modifier,enabled:Boolean=true,onClick:()->Unit){
    Box(modifier.heightIn(min=44.dp).clickable(enabled=enabled,onClick=onClick).padding(horizontal=4.dp,vertical=10.dp),
        contentAlignment=Alignment.CenterStart){
        Text(label,color=if(enabled)NexusVisual.accent else NexusVisual.muted.copy(alpha=.65f),
            style=MaterialTheme.typography.bodyMedium)
    }
}
@Composable private fun LabSearch(query:String,onQuery:(String)->Unit,hint:String){
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=7.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            NexusActionMark("Search",NexusVisual.muted,20)
            Spacer(Modifier.width(12.dp))
            BasicTextField(query,onQuery,Modifier.weight(1f),singleLine=true,
                textStyle=MaterialTheme.typography.bodyMedium.copy(color=NexusVisual.text),
                cursorBrush=SolidColor(NexusVisual.accent),decorationBox={inner->
                    Box{if(query.isEmpty())Text(hint,color=NexusVisual.muted,style=MaterialTheme.typography.bodyMedium);inner()}
                })
            if(query.isNotEmpty())NexusFloatingAction("Close","Clear search"){onQuery("")}
        }
        Spacer(Modifier.height(6.dp))
        Canvas(Modifier.fillMaxWidth().height(1.dp)){drawLine(NexusVisual.border,Offset.Zero,Offset(size.width,0f),1.dp.toPx())}
    }
}
@Composable private fun LabSignedRail(score:Int?,enabled:Boolean,onScore:(Int)->Unit){
    Text(signed(score),fontSize=50.sp,fontWeight=FontWeight.Medium,color=NexusVisual.text)
    Text(if(score==null)"Choose your appreciation" else "Personal appreciation",color=NexusVisual.muted,fontSize=13.sp)
    AndroidView(factory={NexusRatingHairline(it).apply{max=PersonalRating.MAX-PersonalRating.MIN}},
        modifier=Modifier.fillMaxWidth().height(56.dp),update={rail->
            rail.isEnabled=enabled
            rail.contentDescription=if(score==null)"Personal appreciation, not yet judged" else "Personal appreciation ${signed(score)}"
            rail.onRatingChange={onScore(it+PersonalRating.MIN)}
            if(score==null)rail.clearValue() else rail.showValue(score-PersonalRating.MIN)
        })
    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.SpaceBetween){
        listOf("−100","0","+100").forEach{Text(it,color=NexusVisual.muted,fontSize=12.sp)}
    }
}
@Composable private fun SignedAggregateLine(score:NexusPreferenceTiers.Score,modifier:Modifier=Modifier){
    val tint=scoreTint(score.tier)
    Canvas(modifier.fillMaxWidth().height(8.dp)){
        val middle=size.width/2
        val y=size.height/2
        drawLine(NexusVisual.border,Offset(0f,y),Offset(size.width,y),1.dp.toPx())
        drawLine(NexusVisual.muted.copy(alpha=.65f),Offset(middle,0f),Offset(middle,size.height),1.dp.toPx())
        score.average?.let{mean->
            val at=middle+middle*(mean/100.0).toFloat().coerceIn(-1f,1f)
            if(mean==0.0)drawCircle(tint,2.dp.toPx(),Offset(middle,y))
            else drawLine(tint,Offset(middle,y),Offset(at,y),2.dp.toPx())
        }
    }
}
private fun encodeTerms(terms:List<NexusPreferenceTiers.Term>)=JSONArray(terms.map{
    JSONObject().put("category",it.category).put("key",it.key).put("name",it.name)
}).toString()
private fun decodeTerms(raw:String)=runCatching{JSONArray(raw).let{a->List(a.length()){i->
    a.getJSONObject(i).let{NexusPreferenceTiers.Term(it.getString("category"),it.getString("key"),it.getString("name"))}
}}.distinctBy{it.category to it.key}}.getOrDefault(emptyList())

@Composable
private fun NexusLabRelationships(revision:Long){
    val app=LocalContext.current.applicationContext
    // A view-selection checkpoint, not an evidence store. Kept off the
    // Android saved-state Binder so long combinations have no length ceiling.
    val state=remember(app){app.getSharedPreferences("nexus-laboratory-view",Context.MODE_PRIVATE)}
    var terms by remember{mutableStateOf(decodeTerms(state.getString("relationship",null)?:"[]"))}
    fun change(next:List<NexusPreferenceTiers.Term>){
        terms=next.distinctBy{it.category to it.key}
        state.edit().putString("relationship",encodeTerms(terms)).apply()
    }
    var picker by rememberSaveable{mutableStateOf(false)}
    var replacing by rememberSaveable{mutableIntStateOf(-1)}
    val viewport=rememberLazyListState()
    if(picker){
        BackHandler{picker=false}
        LabTermPicker(terms.filterIndexed{i,_->i!=replacing},onClose={picker=false}){term->
            val next=terms.toMutableList()
            if(replacing in next.indices)next[replacing]=term else next.add(term)
            change(next);picker=false
        }
        return
    }
    data class Result(val individual:List<NexusPreferenceTiers.Score>,val combined:NexusPreferenceTiers.Score)
    var result by remember(terms){mutableStateOf<Result?>(null)}
    var error by remember(terms){mutableStateOf<String?>(null)}
    var retry by remember{mutableIntStateOf(0)}
    LaunchedEffect(terms,revision,retry){
        if(terms.isEmpty()){result=null;return@LaunchedEffect}
        error=null
        try{
            result=runInterruptible(Dispatchers.IO){
                // The aggregate store owns the actual indexed intersection,
                // using only evaluations whose attributed work contains ALL
                // selected terms. No per-term score averaging occurs here.
                val (individual,combined)=NexusPreferenceTiers.relationship(app,terms)
                Result(individual,combined)
            }
        }catch(cancel:CancellationException){throw cancel}catch(problem:Exception){error=problem.message?:"Could not read the current preference evidence."}
    }
    val categories=remember(app){NexusPreferenceTiers.categories(app).associate{it.id to it.label}}
    LazyColumn(Modifier.fillMaxSize(),state=viewport,contentPadding=PaddingValues(horizontal=20.dp,vertical=18.dp)){
        item{
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("Test a relationship",style=MaterialTheme.typography.headlineSmall,color=NexusVisual.text)
                    Text("Match every selected element on the same evaluated work.",fontSize=13.sp,color=NexusVisual.muted,
                        modifier=Modifier.padding(top=6.dp))
                }
                if(terms.isNotEmpty())LabAction("Clear"){change(emptyList())}
            }
            Spacer(Modifier.height(24.dp))
            if(terms.isNotEmpty()){
                Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){
                    val combined=result?.combined
                    Text(signed(combined?.display),fontSize=64.sp,fontWeight=FontWeight.Medium,color=NexusVisual.text)
                    Text(when{
                        error!=null->"Could not load combined score"
                        combined==null->"Reading contributing evaluations…"
                        combined.count==0L->"No matching evaluations"
                        else->"${combined.tier} · ${sampleLabel(combined.count)}"
                    },color=scoreTint(combined?.tier),fontSize=15.sp)
                    if(combined!=null&&combined.count>0)SignedAggregateLine(combined,Modifier.padding(top=16.dp,bottom=6.dp))
                }
                Spacer(Modifier.height(20.dp))
            }else{
                Text("Choose elements to compare their actual individual and connected appreciation.",color=NexusVisual.muted,fontSize=15.sp)
                Spacer(Modifier.height(20.dp))
            }
        }
        items(terms.size,key={i->terms[i].category+":"+terms[i].key}){i->
            val term=terms[i];val score=result?.individual?.getOrNull(i)
            Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f).clickable{replacing=i;picker=true}.padding(vertical=4.dp)){
                    Text(term.name,color=NexusVisual.text,fontWeight=FontWeight.Medium,fontSize=16.sp)
                    Text(categories[term.category]?:term.category,color=NexusVisual.muted,fontSize=12.sp)
                }
                Column(horizontalAlignment=Alignment.End){
                    Text(listOfNotNull(score?.tier,score?.display?.let(::signed)).joinToString("  ").ifBlank{"—"},
                        color=scoreTint(score?.tier),fontWeight=FontWeight.Medium,fontSize=16.sp)
                    Text(score?.let{sampleLabel(it.count)}?:"Loading…",color=NexusVisual.muted,fontSize=11.sp)
                }
                Spacer(Modifier.width(8.dp))
                NexusFloatingAction("Close","Remove ${term.name}"){change(terms.filterIndexed{index,_->index!=i})}
            }
            score?.let{SignedAggregateLine(it)}
        }
        item{
            LabAction("+ Add another",Modifier.fillMaxWidth().padding(top=12.dp)){replacing=-1;picker=true}
            error?.let{Text(it,color=NexusVisual.error,fontSize=13.sp);LabAction("Retry"){retry++}}
            if(terms.size>1&&result!=null){
                Text("Combined score counts only personal whole-work evaluations containing all selected terms. Direct feature answers contribute to their own individual subjects.",
                    color=NexusVisual.muted,fontSize=12.sp,modifier=Modifier.padding(top=12.dp,bottom=16.dp))
            }
        }
    }
}

@Composable
private fun LabTermPicker(excluded:List<NexusPreferenceTiers.Term>,onClose:()->Unit,onSelect:(NexusPreferenceTiers.Term)->Unit){
    val app=LocalContext.current.applicationContext
    val categories=remember(app){NexusPreferenceTiers.categories(app)}
    var category by rememberSaveable{mutableStateOf(categories.firstOrNull()?.id.orEmpty())}
    var search by rememberSaveable{mutableStateOf("")}
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
            NexusFloatingAction("Back","Back to relationship",onClose)
            Text("Select an element",style=MaterialTheme.typography.titleLarge,color=NexusVisual.text)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(16.dp)){
            categories.forEach{cat->Text(cat.label,color=if(category==cat.id)NexusVisual.accent else NexusVisual.muted,
                modifier=Modifier.clickable{category=cat.id}.padding(vertical=12.dp),fontSize=14.sp)}
        }
        LabSearch(search,{search=it},"Search ${categories.find{it.id==category}?.label.orEmpty().lowercase()}")
        if(category.isBlank())return
        // Keep the viewport steady while the authority receives unrelated
        // background facts. Entering a new search/category reads fresh evidence.
        key(category,search){
            val rows=remember{mutableStateListOf<NexusPreferenceTiers.Ranked>()}
            val seen=remember{hashSetOf<String>()}
            var offset by remember{mutableIntStateOf(0)}
            var done by remember{mutableStateOf(false)}
            var error by remember{mutableStateOf<String?>(null)}
            var retry by remember{mutableIntStateOf(0)}
            LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(horizontal=20.dp,vertical=12.dp)){
                items(rows,key={it.term.category+":"+it.term.key}){row->
                    val disabled=excluded.any{it.category==row.term.category&&it.key==row.term.key}
                    Row(Modifier.fillMaxWidth().clickable(enabled=!disabled){onSelect(row.term)}.padding(vertical=14.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f)){
                            Text(row.term.name,color=if(disabled)NexusVisual.muted else NexusVisual.text,fontSize=16.sp)
                            Text(if(disabled)"Already selected" else sampleLabel(row.score.count),color=NexusVisual.muted,fontSize=12.sp)
                        }
                        Text("${row.score.tier.orEmpty()}  ${signed(row.score.display)}",color=scoreTint(row.score.tier),fontSize=14.sp)
                    }
                }
                if(!done)item("next-$offset"){
                    if(error==null){
                        LaunchedEffect(offset,retry){
                            try{
                                val page=runInterruptible(Dispatchers.IO){NexusPreferenceTiers.rows(app,category,search,offset,64)}
                                rows.addAll(page.filter{seen.add(it.term.key)})
                                if(page.size<64)done=true else offset=Math.addExact(offset,page.size)
                            }catch(cancel:CancellationException){throw cancel}catch(e:Exception){error=e.message?:"Could not read elements."}
                        }
                        Text("Reading preferences…",color=NexusVisual.muted,fontSize=12.sp,modifier=Modifier.padding(vertical=12.dp))
                    }else{Text(error.orEmpty(),color=NexusVisual.error);LabAction("Retry"){error=null;retry++}}
                }
                if(done&&rows.isEmpty())item{Text("No contributed preference evidence in this search.",color=NexusVisual.muted)}
            }
        }
    }
}

@Composable
private fun LabSourcePicker(onClose:()->Unit,onSelect:(String)->Unit){
    val app=LocalContext.current.applicationContext
    var search by rememberSaveable{mutableStateOf("")}
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            NexusFloatingAction("Back","Back to Laboratory",onClose)
            Text("Choose a Library work",style=MaterialTheme.typography.titleLarge,color=NexusVisual.text)
        }
        LabSearch(search,{search=it},"Filename")
        key(search){
            val rows=remember{mutableStateListOf<NexusLaboratoryEvidence.SourceRow>()}
            val seen=remember{hashSetOf<String>()}
            var next by remember{mutableStateOf<Int?>(0)}
            var error by remember{mutableStateOf<String?>(null)}
            var retry by remember{mutableIntStateOf(0)}
            LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(horizontal=20.dp,vertical=8.dp)){
                items(rows,key={it.sha}){row->
                    Column(Modifier.fillMaxWidth().clickable{onSelect(row.sha)}.padding(vertical=13.dp)){
                        Text(row.name,color=NexusVisual.text,fontSize=16.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(row.mime.substringBefore('/').replaceFirstChar{it.uppercase()},color=NexusVisual.muted,fontSize=12.sp)
                    }
                }
                next?.let{offset->item("source-$offset"){
                    if(error==null){
                        LaunchedEffect(offset,retry){
                            try{
                                val page=runInterruptible(Dispatchers.IO){NexusLaboratoryEvidence.sourcePage(app,search,offset)}
                                rows.addAll(page.rows.filter{seen.add(it.sha)});next=page.nextOffset
                            }catch(cancel:CancellationException){throw cancel}catch(e:Exception){error=e.message?:"Could not read Library works."}
                        }
                        Text("Reading registered originals…",color=NexusVisual.muted,fontSize=12.sp)
                    }else {Text(error.orEmpty(),color=NexusVisual.error);LabAction("Retry"){error=null;retry++}}
                }}
                if(next==null&&rows.isEmpty())item{Text("No indexed work matches this filename.",color=NexusVisual.muted)}
            }
        }
    }
}

/** Real original, exact source custody. Nonvisual works retain their
 * native reader/player entry; no fabricated waveform, art or screenshots. */
@Composable
private fun LabOriginal(original:NexusLaboratoryEvidence.Original,modifier:Modifier=Modifier){
    val context=LocalContext.current
    val activity=remember(context){
        var host=context
        while(host is android.content.ContextWrapper&&host !is Activity)host=host.baseContext
        host as? Activity
    }
    val source=original.source
    val open={
        activity?.let{host->
            // Same isolated inspection entry as operational Review. Opening
            // a work to evaluate a specific question is not voluntary
            // ordinary viewing/listening or an additional owner judgement.
            if(!NexusFileOpen.openForReview(host,source.uri,source.mime,source.name,-1L))
                android.widget.Toast.makeText(host,"Native inspection unavailable for this format",android.widget.Toast.LENGTH_SHORT).show()
        }
        Unit
    }
    Column(modifier){
        Box(Modifier.fillMaxWidth().heightIn(min=180.dp,max=320.dp),contentAlignment=Alignment.Center){
            if(source.mime.startsWith("image/")&&!NexusMediaPreviews.embeddedPackage(source.name)){
                val item=remember(source){NexusGalleryItem(original.sha,source.uri,source.mime,source.name)}
                NexusImageSurface(item,Modifier.fillMaxWidth().height(230.dp),onTap=open,feedbackVisible=false)
            }else{
                val bitmap by produceState<Bitmap?>(null,source){
                    value=NexusMediaPreviews.thumbnailOnly(context.applicationContext,source.uri)
                    if(value==null&&source.uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
                        NexusMediaPreviews.awaitPrepared(context.applicationContext,source.uri){value=it}
                }
                if(bitmap!=null)Image(bitmap!!.asImageBitmap(),source.name,Modifier.fillMaxWidth().height(210.dp).clickable(onClick=open),
                    contentScale=ContentScale.Fit)
                else Text("Open original",color=NexusVisual.accent,modifier=Modifier.clickable(onClick=open).padding(24.dp))
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
            Text(source.name,color=NexusVisual.text,fontSize=14.sp,modifier=Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis)
            NexusFloatingAction("More","Open original",open)
        }
    }
}

@Composable
private fun NexusLabQuestions(){
    val app=LocalContext.current.applicationContext
    val coroutine=rememberCoroutineScope()
    var encoded by rememberSaveable{mutableStateOf<String?>(null)}
    var score by rememberSaveable{mutableStateOf<Int?>(null)}
    var loaded by remember{mutableStateOf(false)}
    var request by remember{mutableIntStateOf(0)}
    var busy by remember{mutableStateOf(false)}
    var message by rememberSaveable{mutableStateOf<String?>(null)}
    var failure by remember{mutableStateOf<String?>(null)}
    val question=remember(encoded){encoded?.let{runCatching{NexusLaboratoryEvidence.decode(it)}.getOrNull()}}
    LaunchedEffect(request){
        if(question==null){
            loaded=false;failure=null
            try{
                encoded=runInterruptible(Dispatchers.IO){NexusLaboratoryEvidence.nextQuestion(app)?.encoded()}
            }catch(cancel:CancellationException){throw cancel}catch(e:Exception){failure=e.message?:"Could not get the current questions."}
            loaded=true
        }
    }
    fun complete(skip:Boolean){
        val q=question?:return
        val value=score
        if(busy||!skip&&value==null)return
        busy=true;failure=null
        coroutine.launch{
            try{
                val saved=runInterruptible(Dispatchers.IO){
                    if(skip){NexusLaboratoryEvidence.skip(app,q);NexusLaboratoryEvidence.Saved()}
                    else NexusLaboratoryEvidence.answer(app,q,checkNotNull(value))
                }
                message=if(skip)"Skipped · no judgement recorded" else if(saved.receiptConfirmed)"Answer saved" else "Answer saved · question receipt pending"
                encoded=null;score=null;request++
            }catch(cancel:CancellationException){throw cancel}catch(e:Exception){failure=e.message?:"Could not save your response."}
            finally{busy=false}
        }
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(20.dp)){
        item{
            Text("Questions",style=MaterialTheme.typography.headlineSmall,color=NexusVisual.text)
            Text("Optional clarifications from your existing preference evidence.",color=NexusVisual.muted,fontSize=13.sp,modifier=Modifier.padding(top=6.dp))
            Spacer(Modifier.height(30.dp))
            message?.let{Text(it,color=NexusVisual.accent,fontSize=12.sp);Spacer(Modifier.height(16.dp))}
            if(question!=null){
                Text(question.domain.replaceFirstChar{it.uppercase()},color=NexusVisual.muted,fontSize=13.sp)
                Text("How much do you appreciate ${question.facet.value}?",style=MaterialTheme.typography.headlineSmall,
                    color=NexusVisual.text,modifier=Modifier.padding(top=12.dp))
                Text(question.facet.key.replaceFirstChar{it.uppercase()},color=NexusVisual.muted,fontSize=14.sp)
                if(question.scope.isNotBlank())Text(question.scope,color=NexusVisual.muted,fontSize=12.sp,modifier=Modifier.padding(top=6.dp))
                Text("Your previous relevant evaluations differ. This answer concerns this feature and scope, not the overall rating of any work.",
                    color=NexusVisual.muted,fontSize=13.sp,modifier=Modifier.padding(top=16.dp))
                Column(Modifier.fillMaxWidth().padding(vertical=30.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    LabSignedRail(score,!busy){score=it}
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    LabAction("Skip",enabled=!busy){complete(true)}
                    LabAction("Save answer",enabled=!busy&&score!=null){complete(false)}
                }
            }else{
                Text(if(!loaded)"Reading prepared questions…" else "No current unresolved preference question.",color=NexusVisual.muted,fontSize=15.sp)
                LabAction("Check again"){request++;NexusPreferenceEvidence.nudge(app)}
            }
            failure?.let{
                Text(it,color=NexusVisual.error,fontSize=13.sp)
                LabAction("Refresh question",enabled=!busy){encoded=null;score=null;request++}
            }
        }
    }
}

@Composable
private fun NexusLabComparisons(){
    val app=LocalContext.current.applicationContext
    val coroutine=rememberCoroutineScope()
    var firstSha by rememberSaveable{mutableStateOf<String?>(null)}
    var secondSha by rememberSaveable{mutableStateOf<String?>(null)}
    var questionRaw by rememberSaveable{mutableStateOf<String?>(null)}
    var sourceSlot by rememberSaveable{mutableIntStateOf(0)}
    var loading by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var note by rememberSaveable{mutableStateOf<String?>(null)}
    var problem by remember{mutableStateOf<String?>(null)}
    var suggest by rememberSaveable{mutableIntStateOf(0)}
    var hasAutoOffer by rememberSaveable{mutableStateOf(false)}
    val q=remember(questionRaw){questionRaw?.let{runCatching{NexusLaboratoryEvidence.decode(it)}.getOrNull()}}
    var first by remember(firstSha){mutableStateOf<NexusLaboratoryEvidence.Original?>(null)}
    var second by remember(secondSha){mutableStateOf<NexusLaboratoryEvidence.Original?>(null)}
    LaunchedEffect(firstSha,secondSha){
        try{
            first=firstSha?.let{runInterruptible(Dispatchers.IO){NexusLaboratoryEvidence.original(app,it)}}
            second=secondSha?.let{runInterruptible(Dispatchers.IO){NexusLaboratoryEvidence.original(app,it)}}
            if(firstSha!=null&&first==null||secondSha!=null&&second==null)problem="One original is unavailable or not yet verified."
        }catch(cancel:CancellationException){throw cancel}catch(e:Exception){problem=e.message?:"Could not open the selected works."}
    }
    LaunchedEffect(suggest){
        if(!hasAutoOffer||suggest>0){
            if(firstSha==null&&secondSha==null){
                loading=true;problem=null
                try{
                    val pair=runInterruptible(Dispatchers.IO){NexusLaboratoryEvidence.nextComparison(app)}
                    if(pair!=null){
                        questionRaw=pair.question.encoded();firstSha=pair.first.sha;secondSha=pair.second.sha
                    }
                }catch(cancel:CancellationException){throw cancel}catch(e:Exception){problem=e.message?:"Could not prepare a comparison."}
                finally{loading=false;hasAutoOffer=true}
            }
        }
    }
    if(sourceSlot>0){
        BackHandler{sourceSlot=0}
        LabSourcePicker(onClose={sourceSlot=0}){sha->
            if(sourceSlot==1)firstSha=sha else secondSha=sha
            questionRaw=null;sourceSlot=0;problem=null
        }
        return
    }
    val canCompare=first!=null&&second!=null&&NexusLaboratoryEvidence.compatible(first!!,second!!)
    fun commit(choice:NexusLaboratoryEvidence.Choice){
        if(busy)return
        val a=first;val b=second
        if(choice!=NexusLaboratoryEvidence.Choice.SKIP&&!canCompare)return
        busy=true;problem=null
        coroutine.launch{
            try{
                val status=runInterruptible(Dispatchers.IO){
                    if(choice==NexusLaboratoryEvidence.Choice.SKIP){q?.let{NexusLaboratoryEvidence.skip(app,it)};NexusLaboratoryEvidence.Saved()}
                    else NexusLaboratoryEvidence.compare(app,checkNotNull(a),checkNotNull(b),choice,q)
                }
                note=when{
                    choice==NexusLaboratoryEvidence.Choice.SKIP->"Skipped · no judgement recorded"
                    !status.receiptConfirmed->"Comparison saved · question receipt pending"
                    else->"Comparison saved · whole-work ratings unchanged"
                }
                questionRaw=null;firstSha=null;secondSha=null;suggest++
            }catch(cancel:CancellationException){throw cancel}catch(e:Exception){problem=e.message?:"Could not save comparison."}
            finally{busy=false}
        }
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(20.dp)){
        item{
            Text("Which do you prefer?",style=MaterialTheme.typography.headlineSmall,color=NexusVisual.text)
            Text(q?.let{"Compare the actual treatments of ${it.facet.value}."}?: "Choose two distinct works in the same preference context.",
                color=NexusVisual.muted,fontSize=13.sp,modifier=Modifier.padding(top=6.dp,bottom=12.dp))
            note?.let{Text(it,color=NexusVisual.accent,fontSize=12.sp)}
            if(loading)Text("Preparing a relevant comparison…",color=NexusVisual.muted)
            if(first!=null||second!=null){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    Column(Modifier.weight(1f)){
                        first?.let{LabOriginal(it)}
                        LabAction(if(firstSha==null)"Choose first" else "Change first",enabled=!busy){sourceSlot=1}
                    }
                    Column(Modifier.weight(1f)){
                        second?.let{LabOriginal(it)}
                        LabAction(if(secondSha==null)"Choose second" else "Change second",enabled=!busy){sourceSlot=2}
                    }
                }
            }else{
                LabAction("Choose first original",enabled=!loading&&!busy){sourceSlot=1}
                LabAction("Choose second original",enabled=!loading&&!busy){sourceSlot=2}
                LabAction("Prepare a comparison",enabled=!loading&&!busy){suggest++}
            }
            if(first!=null&&second!=null&&!canCompare)Text("Choose different, independently retained works in the same domain.",color=NexusVisual.muted,fontSize=12.sp)
            if(firstSha!=null&&secondSha!=null){
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    LabAction("First",enabled=!busy&&canCompare){commit(NexusLaboratoryEvidence.Choice.FIRST)}
                    LabAction("Equal",enabled=!busy&&canCompare){commit(NexusLaboratoryEvidence.Choice.EQUAL)}
                    LabAction("Second",enabled=!busy&&canCompare){commit(NexusLaboratoryEvidence.Choice.SECOND)}
                }
            }
            if(q!=null||firstSha!=null||secondSha!=null)LabAction("Skip",enabled=!busy){commit(NexusLaboratoryEvidence.Choice.SKIP)}
            problem?.let{Text(it,color=NexusVisual.error,fontSize=13.sp)}
        }
    }
}

@Composable
private fun NexusLabFeatureRatings(){
    val app=LocalContext.current.applicationContext
    val coroutine=rememberCoroutineScope()
    var picker by rememberSaveable{mutableStateOf(false)}
    var sha by rememberSaveable{mutableStateOf<String?>(null)}
    var selected by rememberSaveable{mutableStateOf<String?>(null)}
    var described by rememberSaveable{mutableStateOf(false)}
    var description by rememberSaveable{mutableStateOf("")}
    var score by rememberSaveable{mutableStateOf<Int?>(null)}
    var message by rememberSaveable{mutableStateOf<String?>(null)}
    var failure by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    var original by remember(sha){mutableStateOf<NexusLaboratoryEvidence.Original?>(null)}
    var retry by remember{mutableIntStateOf(0)}
    LaunchedEffect(sha,retry){
        if(sha!=null){
            failure=null
            try{
                original=runInterruptible(Dispatchers.IO){NexusLaboratoryEvidence.original(app,checkNotNull(sha))}
                if(original==null)failure="This original is unavailable or not yet verified."
            }catch(cancel:CancellationException){throw cancel}catch(e:Exception){failure=e.message?:"Could not read the source."}
        }
    }
    if(picker){
        BackHandler{picker=false}
        LabSourcePicker(onClose={picker=false}){id->
            sha=id;selected=null;description="";described=false;score=null;picker=false;message=null
        }
        return
    }
    fun key(f:NexusPersonalUnderstanding.Facet)=JSONArray(listOf(f.role,f.key,f.value)).toString()
    val facets=original?.let(NexusLaboratoryEvidence::features).orEmpty()
    val verified=facets.find{key(it)==selected}
    val chosen=if(described&&description.trim().isNotEmpty()&&description.none(Char::isISOControl))
        NexusPersonalUnderstanding.Facet("observed","feature",description.trim()) else verified.takeUnless{described}
    val focused=selected!=null||described
    val viewport=rememberLazyListState()
    LaunchedEffect(focused){if(focused)viewport.scrollToItem(0)}
    BackHandler(enabled=focused&&!busy){selected=null;description="";described=false;score=null}
    fun commit(){
        val source=original?:return
        val feature=chosen?:return
        val value=score?:return
        busy=true;failure=null
        coroutine.launch{
            try{
                runInterruptible(Dispatchers.IO){NexusLaboratoryEvidence.feature(app,source,feature,value,described)}
                message="Feature judgement saved · whole-work rating unchanged";score=null;selected=null;described=false;description=""
            }catch(cancel:CancellationException){throw cancel}catch(e:Exception){failure=e.message?:"Feature judgement not saved."}
            finally{busy=false}
        }
    }
    LazyColumn(Modifier.fillMaxSize(),state=viewport,contentPadding=PaddingValues(20.dp)){
        item{
            Text("Rate a feature",style=MaterialTheme.typography.headlineSmall,color=NexusVisual.text)
            Text("Evaluate one characteristic independently of the complete work.",color=NexusVisual.muted,fontSize=13.sp,
                modifier=Modifier.padding(top=6.dp,bottom=14.dp))
            original?.let{LabOriginal(it)}
            LabAction(if(sha==null)"Choose a Library work" else "Change original",enabled=!busy){picker=true}
            if(message!=null)Text(message.orEmpty(),color=NexusVisual.accent,fontSize=12.sp)
            if(original!=null&&!focused)Text("Which feature?",color=NexusVisual.text,style=MaterialTheme.typography.titleMedium,modifier=Modifier.padding(vertical=10.dp))
        }
        if(original!=null){
            if(!focused)items(facets,key={key(it)}){facet->
                Row(Modifier.fillMaxWidth().clickable(enabled=!busy){described=false;selected=key(facet);score=null}.padding(vertical=10.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(facet.value,color=if(!described&&selected==key(facet))NexusVisual.accent else NexusVisual.text,fontSize=14.sp)
                        Text(if(facet in original?.contentFeatures.orEmpty())"Content label" else facet.key,color=NexusVisual.muted,fontSize=11.sp)
                    }
                    if(!described&&selected==key(facet))Text("✓",color=NexusVisual.accent)
                }
            }
            item{
                if(!focused)LabAction("Describe another feature",enabled=!busy){described=true;selected=null;score=null}
                else LabAction("Change feature",enabled=!busy){selected=null;described=false;description="";score=null}
                if(described)LabSearch(description,{description=it},"Specific characteristic")
                if(chosen!=null){
                    Text("Your appreciation of ${chosen.value}",color=NexusVisual.text,fontWeight=FontWeight.Medium,
                        modifier=Modifier.padding(top=20.dp))
                    Column(Modifier.fillMaxWidth().padding(vertical=18.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        LabSignedRail(score,!busy){score=it}
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        LabAction("Skip",enabled=!busy){score=null;selected=null;described=false;description="";message="Skipped · no judgement recorded"}
                        LabAction("Save feature",enabled=!busy&&score!=null){commit()}
                    }
                }
            }
        }
        failure?.let{problem->item{Text(problem,color=NexusVisual.error,fontSize=13.sp);LabAction("Retry source"){retry++}}}
    }
}

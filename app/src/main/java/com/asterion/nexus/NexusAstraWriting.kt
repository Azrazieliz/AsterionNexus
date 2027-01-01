package com.asterion.nexus

import android.app.Activity
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

@Composable internal fun AstraQuietLabel(label:String){
    Text(label.uppercase(java.util.Locale.ROOT),color=NexusVisual.muted,fontSize=11.sp,letterSpacing=1.6.sp)
}
@Composable internal fun AstraPlainAction(title:String,enabled:Boolean=true,primary:Boolean=false,onClick:()->Unit){
    Text(title,Modifier.heightIn(min=44.dp).clickable(enabled=enabled,onClick=onClick).padding(horizontal=6.dp,vertical=12.dp),
        color=if(!enabled)NexusVisual.muted.copy(alpha=.45f) else if(primary)NexusVisual.text else NexusVisual.accent,
        style=if(primary)MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium)
}
@Composable internal fun AstraPlainField(value:String,change:(String)->Unit,hint:String,modifier:Modifier=Modifier){
    BasicTextField(value,change,modifier=modifier.fillMaxWidth().padding(vertical=12.dp),
        textStyle=MaterialTheme.typography.bodyLarge.copy(color=NexusVisual.text),
        cursorBrush=SolidColor(NexusVisual.accent),singleLine=true,
        decorationBox={inner->Box(Modifier.fillMaxWidth()){if(value.isBlank())Text(hint,color=NexusVisual.muted);inner()}})
}
@Composable internal fun AstraLocalTabs(values:List<String>,selected:String,enabled:Boolean=true,choose:(String)->Unit){
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        for(value in values)Column(Modifier.clickable(enabled=enabled){choose(value)}.padding(vertical=10.dp)){
            Text(value,color=if(value==selected)NexusVisual.accent else NexusVisual.muted,style=MaterialTheme.typography.bodyMedium)
            if(value==selected)Text("·",color=NexusVisual.accent,fontSize=15.sp)
        }
    }
}

/** Contextual exact source selector. Index windows are presentation only;
 * every compatible result is reachable without an arbitrary total ceiling. */
@Composable internal fun AstraExactSelector(host:Activity,profile:String,media:Boolean=false,onClose:()->Unit,onSelect:(NexusResultIndex.Item)->Unit){
    val app=host.applicationContext
    var query by rememberSaveable{mutableStateOf("")}
    var rows by remember(query,profile,media){mutableStateOf<List<NexusResultIndex.Item>>(emptyList())}
    var next by remember(query,profile,media){mutableStateOf<NexusResultIndex.Cursor?>(null)}
    var more by remember(query,profile,media){mutableStateOf(true)}
    var page by remember(query,profile,media){mutableIntStateOf(0)}
    var loading by remember(query,profile,media){mutableStateOf(false)}
    var failure by remember(query,profile,media){mutableStateOf("")}
    val scope=rememberCoroutineScope()
    BackHandler{onClose()}
    LaunchedEffect(query,profile,media,page){
        loading=true
        try{
            val result=withContext(Dispatchers.IO){
                NexusResultIndex.page(app,NexusResultIndex.Filter(profile=profile,mediaOnly=media,knowledgeOnly=!media,query=query),next,48)
            }
            rows=(rows+result.items).distinctBy{it.ref.key}
            next=result.next;more=next!=null
        }catch(e:CancellationException){throw e}
        catch(e:Exception){failure=e.message?:"The exact file index is unavailable."}
        finally{loading=false}
    }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal=20.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(if(media)"Continue writing" else NexusInitialBaselines.profiles[profile]?:profile,
                Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,color=NexusVisual.text)
            AstraPlainAction("Close",onClick=onClose)
        }
        AstraPlainField(query,{query=it},"Search")
        failure.takeIf{it.isNotBlank()}?.let{Text(it,color=NexusVisual.error)}
        LazyColumn(Modifier.weight(1f).fillMaxWidth()){
            items(rows,key={it.ref.key}){row->
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f).clickable{
                        scope.launch{
                            try{
                                val exact=withContext(Dispatchers.IO){NexusResultIndex.resolve(app,row.ref)}
                                onSelect(exact)
                            }catch(e:CancellationException){throw e}
                            catch(e:Exception){failure=e.message?:"The selected exact file is unavailable."}
                        }
                    }.padding(vertical=13.dp)){
                        Text(row.ref.title,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Text(row.ref.revision.take(12),color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                    }
                    if(!media)AstraPlainAction("Inspect"){
                        scope.launch{
                            try{
                                val exact=withContext(Dispatchers.IO){NexusKnowledgeFiles.resolve(app,row.ref.id,row.ref.sha)}
                                host.startActivity(NexusKnowledgeFiles.opening(host,exact))
                            }catch(e:CancellationException){throw e}
                            catch(_:Exception){failure="That exact file cannot be reopened."}
                        }
                    }
                }
            }
            if(more)item(key="frontier"){
                LaunchedEffect(next,loading){if(!loading&&next!=null)page++}
                Text("Loading…",Modifier.padding(vertical=10.dp),color=NexusVisual.muted)
            }
            if(rows.isEmpty()&&!loading&&!more)item{Text("No compatible files are retained.",color=NexusVisual.muted)}
        }
        if(failure.isNotBlank())AstraPlainAction("Retry"){page++}
    }
}

@Composable
internal fun NexusAstraWriting(host:Activity,project:String="",onTraining:()->Unit,
                                selectedPin:NexusPrivateReviewSource.Binding?=null){
    val app=host.applicationContext
    val scope=rememberCoroutineScope()
    var wire by rememberSaveable{mutableStateOf(NexusWritingCreative.Kind.NOVEL.wire)}
    val kind=NexusWritingCreative.Kind.read(wire)
    var tab by rememberSaveable{mutableStateOf("Genres")}
    var genresWire by rememberSaveable{mutableStateOf("[]")}
    val genres=remember(genresWire){JSONArray(genresWire).let{a->List(a.length()){a.getString(it)}}}
    var sourcesWire by rememberSaveable{mutableStateOf("[]")}
    val sources=remember(sourcesWire){JSONArray(sourcesWire).let{a->List(a.length()){NexusWritingCreative.Source.read(a.getJSONObject(it))}}}
    var priorWire by rememberSaveable{mutableStateOf<String?>(null)}
    val prior=remember(priorWire){priorWire?.let{NexusWritingSequence.Parent.read(JSONObject(it))}}
    var priorTitle by rememberSaveable{mutableStateOf("")}
    var picker by rememberSaveable{mutableStateOf<String?>(null)}
    var revisionPicker by rememberSaveable{mutableStateOf(false)}
    var formStates by rememberSaveable{mutableStateOf("{}")}
    var output by rememberSaveable{mutableStateOf(false)}
    var addingGenre by rememberSaveable{mutableStateOf(false)}
    var newGenre by rememberSaveable{mutableStateOf("")}
    var draftWire by rememberSaveable{mutableStateOf<String?>(null)}
    var resultWire by rememberSaveable{mutableStateOf<String?>(null)}
    var delivered by remember{mutableStateOf<NexusRegistry.Item?>(null)}
    var status by rememberSaveable{mutableStateOf("")}
    var running by remember{mutableStateOf<CancellationSignal?>(null)}
    val busy=running!=null
    val active by rememberUpdatedState(running)
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    val contextualChrome=LocalNexusContextualChrome.current
    val contextual=picker!=null||revisionPicker||output||(tab=="Genres"&&addingGenre)
    DisposableEffect(contextual){contextualChrome(contextual);onDispose{contextualChrome(false)}}
    fun clearDraft(){draftWire=null;resultWire=null;delivered=null;status=""}
    fun switchForm(next:String){
        if(next==wire)return
        val saved=JSONObject(formStates).put(wire,JSONObject().put("genres",genresWire).put("sources",sourcesWire)
            .put("prior",priorWire?:JSONObject.NULL).put("priorTitle",priorTitle).put("draft",draftWire?:JSONObject.NULL)
            .put("result",resultWire?:JSONObject.NULL).put("status",status).put("tab",tab))
        formStates=saved.toString()
        val restored=saved.optJSONObject(next)?:JSONObject()
        fun optional(key:String)=restored.optString(key).takeIf{it.isNotBlank()&&it!="null"}
        wire=next;genresWire=restored.optString("genres","[]");sourcesWire=restored.optString("sources","[]")
        priorWire=optional("prior");priorTitle=restored.optString("priorTitle");draftWire=optional("draft");resultWire=optional("result")
        status=restored.optString("status");tab=restored.optString("tab","Genres");delivered=null
    }

    fun chooseGenre(genre:String){
        val value=genre.trim()
        if(value.isBlank())return
        genresWire=JSONArray(if(genres.any{it.equals(value,true)})genres.filterNot{it.equals(value,true)} else genres+value).toString()
        clearDraft()
    }
    fun publish(saved:NexusIntegratedResults.Saved,signal:CancellationSignal):NexusRegistry.Item?=
        NexusWritingLibrary.publish(app,NexusWritingLibrary.Pending(saved.id,saved.sha),signal)
    fun run(){
        if(busy)return
        val resumed=draftWire?.let{NexusAstraWritingPlanning.Draft.read(JSONObject(it))}
        val draft=resumed?:NexusAstraWritingPlanning.Draft(java.util.UUID.randomUUID().toString(),kind,genres,sources,prior)
        draftWire=draft.wire().toString()
        val signal=CancellationSignal();running=signal;status="Preparing Writing…"
        scope.launch{
            try{
                val outcome=withContext(Dispatchers.IO){
                    val pin=NexusAstraWritingPlanning.pinForDraft(app,draft,project,selectedPin,signal)
                    val request=NexusAstraWritingPlanning.request(app,pin,project,draft,signal){step->scope.launch{if(running===signal)status=step}}
                    val plan=NexusWritingCreativePlanning.prepare(app,pin,project,request,signal){step->scope.launch{if(running===signal)status=step}}
                    val receipt=NexusWritingSequence.runOriginal(app,pin,project,plan,signal){step->scope.launch{if(running===signal)status=step}}
                    val saved=NexusAstraWritingPlanning.saved(app,pin,receipt,signal)
                    Triple(saved,receipt.getBoolean("complete"),request.kind)
                }
                val saved=outcome.first
                resultWire=JSONObject().put("id",saved.id).put("file",saved.file).put("sha",saved.sha)
                    .put("complete",outcome.second).toString()
                status=if(outcome.second)"Publishing verified writing…" else "Draft retained. The native search did not complete."
                if(outcome.second){
                    delivered=withContext(Dispatchers.IO){publish(saved,signal)}
                    status=if(delivered!=null)"Ready in Gallery." else "Manuscript retained. Publication is not yet verified."
                }
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){status=if(signal.isCanceled)"Paused. Resume restores the same retained work." else e.message?:"Writing could not complete."}
            catch(_:LinkageError){status="The matching native Writing runtime is unavailable."}
            finally{if(running===signal)running=null}
        }
    }
    // A verified publication survives Activity/process recreation. Reopen
    // exact result identity, never a generic results browser.
    LaunchedEffect(resultWire){
        val record=resultWire?.let(::JSONObject)?:return@LaunchedEffect
        if(!record.optBoolean("complete")||busy)return@LaunchedEffect
        try{
            delivered=withContext(Dispatchers.IO){
                val uri=Uri.Builder().scheme("content").authority(app.packageName+".generated-content")
                    .appendPath("E07").appendPath(record.getString("id")).appendPath(record.getString("file")).build()
                val saved=NexusIntegratedResults.resolve(app,uri).first
                require(saved.sha==record.getString("sha"))
                publish(saved,CancellationSignal())
            }
            if(delivered!=null)status="Ready in Gallery."
        }catch(e:CancellationException){throw e}catch(_:Exception){}
    }
    if(revisionPicker){
        val chosen=prior
        if(chosen==null){revisionPicker=false}
        else {AstraWritingRevisionPicker(host,chosen){revisionPicker=false};return}
    }
    if(output){
        BackHandler{output=false}
        Column(Modifier.fillMaxSize().padding(20.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){Text(if(kind==NexusWritingCreative.Kind.NOVEL)"Book output" else "Writing output",
                Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall,color=NexusVisual.text);AstraPlainAction("Close"){output=false}}
            Spacer(Modifier.height(36.dp));AstraQuietLabel("Form");Spacer(Modifier.height(10.dp));Text(kind.title,style=MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(24.dp));AstraQuietLabel("Publication");Spacer(Modifier.height(10.dp))
            Text(if(kind==NexusWritingCreative.Kind.NOVEL)"EPUB" else "Text",style=MaterialTheme.typography.headlineSmall)
            Text(if(kind==NexusWritingCreative.Kind.NOVEL)"Publish the complete volume to Books when writing is complete." else "Retain the complete text in Gallery.",
                Modifier.padding(top=16.dp),color=NexusVisual.muted)
            Spacer(Modifier.weight(1f));Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){AstraPlainAction("Done",primary=true){output=false}}
        };return
    }
    picker?.let{profile->
        AstraExactSelector(host,profile,media=profile=="E07",onClose={picker=null}){item->
            try{
                if(profile=="E07"){
                    val saved=checkNotNull(item.media)
                    priorWire=NexusWritingSequence.Parent.from(saved).json().toString();priorTitle=item.ref.title
                }else{
                    scope.launch{
                        try{
                            val row=withContext(Dispatchers.IO){NexusKnowledgeFiles.resolve(app,item.ref.id,item.ref.sha)}
                            require(NexusVisualKnowledge.accepts(row,"E07"))
                            val chosen=NexusWritingCreative.Source.read(row)
                            sourcesWire=JSONArray((sources.filterNot{it.namespace==chosen.namespace}+chosen).map{it.wire()}).toString()
                            clearDraft()
                        }catch(e:CancellationException){throw e}catch(_:Exception){status="That exact Knowledge is not compatible with Writing."}
                    }
                }
                clearDraft();picker=null
            }catch(_:Exception){status="That exact source cannot be reopened."}
        };return
    }
    BackHandler(enabled=busy||addingGenre){if(busy)running?.cancel()else addingGenre=false}
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal=20.dp,vertical=10.dp)){
        AstraLocalTabs(listOf("Novel","Lyrics","Script","Dialogue"),when(kind){
            NexusWritingCreative.Kind.NOVEL->"Novel";NexusWritingCreative.Kind.LYRICS->"Lyrics";NexusWritingCreative.Kind.GAME->"Script";NexusWritingCreative.Kind.DIALOGUE->"Dialogue"
        },!busy){value->
            switchForm(when(value){"Novel"->NexusWritingCreative.Kind.NOVEL.wire;"Lyrics"->NexusWritingCreative.Kind.LYRICS.wire;"Script"->NexusWritingCreative.Kind.GAME.wire;else->NexusWritingCreative.Kind.DIALOGUE.wire})
        }
        Spacer(Modifier.height(32.dp));AstraQuietLabel("Form");Spacer(Modifier.height(10.dp))
        Text(kind.title,style=MaterialTheme.typography.headlineSmall,color=NexusVisual.text)
        Spacer(Modifier.height(36.dp));AstraLocalTabs(listOf("Genres","Characters","Continuity"),tab,!busy){tab=it}
        when(tab){
            "Genres"->{
                genres.forEach{genre->Row(verticalAlignment=Alignment.CenterVertically){
                    Text(genre,Modifier.weight(1f).padding(vertical=9.dp),color=NexusVisual.text)
                    AstraPlainAction("Remove",!busy){chooseGenre(genre)}
                }}
                AstraPlainAction(if(addingGenre)"Done" else "+  Genre",!busy){addingGenre=!addingGenre}
                if(addingGenre){
                    AstraPlainField(newGenre,{newGenre=it},"Genre")
                    AstraPlainAction("Add",newGenre.isNotBlank()){chooseGenre(newGenre);newGenre=""}
                    NexusWritingCreative.suggestedGenres.forEach{genre->AstraPlainAction(genre){chooseGenre(genre)}}
                }
            }
            "Characters"->{
                sources.filter{it.profile=="K01"}.forEach{source->AstraWritingSourceRow(host,source,!busy){
                    sourcesWire=JSONArray(sources.filterNot{it==source}.map{it.wire()}).toString();clearDraft()
                }}
                AstraPlainAction("+  Character",!busy){picker="K01"}
            }
            else->{
                prior?.let{Row(verticalAlignment=Alignment.CenterVertically){
                    Text(priorTitle.ifBlank{it.sha.take(12)},Modifier.weight(1f),color=NexusVisual.text);AstraPlainAction("Remove",!busy){priorWire=null;priorTitle="";clearDraft()}
                }}
                AstraPlainAction(if(prior==null)"Continue an existing manuscript" else "Change manuscript",!busy){picker="E07"}
                if(prior!=null)AstraPlainAction("Revise a passage",!busy){revisionPicker=true}
                sources.filter{it.profile!="K01"}.forEach{source->AstraWritingSourceRow(host,source,!busy){
                    sourcesWire=JSONArray(sources.filterNot{it==source}.map{it.wire()}).toString();clearDraft()
                }}
                AstraPlainAction("+  Methodology",!busy){picker="K02"}
                AstraPlainAction("+  Theme",!busy){picker="K03"}
            }
        }
        Spacer(Modifier.height(46.dp));AstraQuietLabel("Output")
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(if(kind==NexusWritingCreative.Kind.NOVEL)"EPUB · Complete volume" else "Text · Complete work",
                Modifier.weight(1f).clickable{output=true}.padding(vertical=15.dp),color=NexusVisual.accent,style=MaterialTheme.typography.titleMedium)
            NexusFloatingAction("Filter","Writing output"){output=true}
        }
        status.takeIf{it.isNotBlank()}?.let{Text(it,Modifier.padding(vertical=8.dp),color=if(busy)NexusVisual.muted else NexusVisual.text)}
        delivered?.let{item->AstraPlainAction("Open in Gallery",true,true){NexusFileOpen.open(host,NexusLibraryProvider.uriForItem(app,item),item.mime,item.displayName)}}
        resultWire?.let{raw->
            AstraPlainAction("Revise retained manuscript",!busy){
                val record=JSONObject(raw)
                scope.launch{
                    try{
                        val saved=withContext(Dispatchers.IO){
                            val uri=Uri.Builder().scheme("content").authority(app.packageName+".generated-content")
                                .appendPath("E07").appendPath(record.getString("id")).appendPath(record.getString("file")).build()
                            NexusIntegratedResults.resolve(app,uri).first.also{require(it.sha==record.getString("sha"))}
                        }
                        priorWire=NexusWritingSequence.Parent.from(saved).json().toString();priorTitle=saved.name;revisionPicker=true
                    }catch(e:CancellationException){throw e}catch(_:Exception){status="The exact manuscript revision is unavailable."}
                }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically){
            if(busy)AstraPlainAction("Pause"){running?.cancel()}
            else if(resultWire!=null&&(delivered!=null||!JSONObject(resultWire!!).optBoolean("complete")))AstraPlainAction("New work",primary=true){clearDraft()}
            else {
                if(draftWire!=null)AstraPlainAction("New work"){clearDraft()}
                AstraPlainAction(if(draftWire==null)"Write  →" else "Resume  →",primary=true,onClick=::run)
            }
        }
        Spacer(Modifier.height(22.dp))
    }
}

@Composable private fun AstraWritingSourceRow(host:Activity,source:NexusWritingCreative.Source,enabled:Boolean,remove:()->Unit){
    val row by produceState<JSONObject?>(null,source){
        value=runCatching{withContext(Dispatchers.IO){NexusKnowledgeFiles.resolve(host.applicationContext,source.namespace,source.sha)}}.getOrNull()
    }
    Row(verticalAlignment=Alignment.CenterVertically){
        Text(row?.optString("title")?.takeIf{it.isNotBlank()}?:source.profile+" · "+source.sha.take(10),
            Modifier.weight(1f).clickable(enabled=row!=null){row?.let{host.startActivity(NexusKnowledgeFiles.opening(host,it))}},color=NexusVisual.text)
        AstraPlainAction("Remove",enabled,onClick=remove)
    }
}


@Composable private fun AstraWritingRevisionPicker(host:Activity,ref:NexusWritingSequence.Parent,close:()->Unit){
    val app=host.applicationContext
    val scope=rememberCoroutineScope()
    var saved by remember{mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var sections by remember{mutableStateOf<List<E04Writing.Passage>>(emptyList())}
    var file by remember{mutableStateOf<java.io.File?>(null)}
    var problem by remember{mutableStateOf("")}
    BackHandler{close()}
    LaunchedEffect(ref){
        try{
            val actual=withContext(Dispatchers.IO){
                val uri=Uri.Builder().scheme("content").authority(app.packageName+".generated-content")
                    .appendPath("E07").appendPath(ref.id).appendPath(ref.file).build()
                val pair=NexusIntegratedResults.resolve(app,uri)
                require(NexusWritingSequence.Parent.from(pair.first)==ref)
                val detail=NexusCreativeMedia.examine(app,pair.first,pair.first.project.orEmpty(),CancellationSignal()).detail
                val rows=detail.getJSONObject("writing").getJSONArray("sections")
                Triple(pair.first,pair.second,List(rows.length()){E04Writing.Passage.read(rows.getJSONObject(it))})
            }
            saved=actual.first;file=actual.second;sections=actual.third
        }catch(e:CancellationException){throw e}catch(e:Exception){problem=e.message?:"The exact passages are unavailable."}
    }
    Column(Modifier.fillMaxSize().padding(20.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){Text("Revise a passage",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge);AstraPlainAction("Close",onClick=close)}
        if(problem.isNotBlank())Text(problem,color=NexusVisual.error)
        LazyColumn(Modifier.weight(1f)){
            items(sections,key={it.section}){part->
                val preview by produceState("",file,part.sha){
                    val source=file?:return@produceState
                    value=withContext(Dispatchers.IO){
                        java.io.RandomAccessFile(source,"r").use{r->
                            require(part.offset>=0&&part.bytes>0&&part.offset<=r.length()-part.bytes)
                            r.seek(part.offset);val count=minOf(part.bytes,400L).toInt()
                            val literal=ByteArray(count);r.readFully(literal);String(literal,Charsets.UTF_8)
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().clickable{
                    val exact=saved?:return@clickable
                    scope.launch{
                        try{
                            val intent=withContext(Dispatchers.IO){NexusWritingSequenceActivity.revise(app,exact,part.section,CancellationSignal())}
                            host.startActivity(intent)
                        }catch(e:CancellationException){throw e}catch(e:Exception){problem=e.message?:"The exact revision is unavailable."}
                    }
                }.padding(vertical=13.dp)){
                    Text("Passage "+part.section,color=NexusVisual.accent)
                    Text(preview,maxLines=3,overflow=TextOverflow.Ellipsis,color=NexusVisual.text)
                }
            }
        }
    }
}

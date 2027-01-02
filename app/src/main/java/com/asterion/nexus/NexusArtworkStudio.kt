package com.asterion.nexus

import android.app.Activity
import android.graphics.Bitmap
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import org.json.JSONArray
import java.util.UUID

private val artworkAccent=Color(0xFFC2DFEF)
private val artworkSecondary=Color(0xFFBDC8D0)
private fun artworkTitle(row:JSONObject)=row.optString("title").ifBlank{
    NexusInitialBaselines.profiles.getValue(row.getString("profile"))
}
private fun artworkRows(raw:String):List<JSONObject> = runCatching{JSONArray(raw).let{a->
    List(a.length()){a.getJSONObject(it)}
}}.getOrDefault(emptyList())

/** Ordinary creative entry. Exact retained file rows and committed output
 * options survive executable switching, rotation and process recreation.
 * Historical jobs still execute their own immutable requests. */
@Composable
internal fun NexusArtworkStudio(activity:Activity,project:String?,hostIdle:Boolean,profile:String="E01"){
    require(profile=="E01"||profile=="E02")
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    val prefs=remember(profile,project){app.getSharedPreferences("nexus-artwork-creation-"+profile+"-"+project.orEmpty(),0)}
    var selectionWire by rememberSaveable(profile,project){mutableStateOf(prefs.getString("selection","[]")?:"[]")}
    val selected=remember(selectionWire){artworkRows(selectionWire)}
    var width by rememberSaveable(profile,project){mutableIntStateOf(prefs.getInt("width",1536))}
    var height by rememberSaveable(profile,project){mutableIntStateOf(prefs.getInt("height",2048))}
    var linked by rememberSaveable(profile,project){mutableStateOf(prefs.getBoolean("linked",true))}
    var format by rememberSaveable(profile,project){mutableStateOf(prefs.getString("format","png")?:"png")}
    var integrationSteps by rememberSaveable(profile,project){mutableStateOf(prefs.getString("integrationSteps","").orEmpty())}
    var themeControlsWire by rememberSaveable(profile,project){mutableStateOf(prefs.getString("themeControls","{}")?:"{}")}
    var currentJob by remember(profile,project){mutableStateOf(prefs.getString("job",null))}
    var initialRecovery by remember(profile,project){mutableStateOf(prefs.getBoolean("opened",false))}
    var picker by rememberSaveable(profile,project){mutableStateOf<String?>(null)}
    var query by rememberSaveable(profile,project){mutableStateOf("")}
    var adjusting by rememberSaveable(profile,project){mutableStateOf(false)}
    var versions by remember{mutableStateOf<Map<String,List<NexusArtworkKnowledge.Version>>>(emptyMap())}
    var rows by remember{mutableStateOf<List<JSONObject>?>(null)}
    var status by remember{mutableStateOf("")}
    var missingEdition by rememberSaveable(profile,project){mutableStateOf(false)}
    var firstProduction by remember(profile,project){mutableStateOf<JSONObject?>(null)}
    LaunchedEffect(missingEdition,profile){
        if(!missingEdition){firstProduction=null;return@LaunchedEffect}
        while(true){
            val course=try{withContext(Dispatchers.IO){NexusSelfTraining.status(app,profile)}}catch(cancel:CancellationException){throw cancel}catch(_:Exception){null}
            if(course==null)break
            // Current real first-use evidence, not a fictional progress
            // indicator or a serving-edition assertion.
            firstProduction=course.optJSONObject("neutralVisualInitialProduction")
            status="No approved edition is ready. "+course.optString("message")
            if(course.optString("phase") in setOf("complete","paused","blocked"))break
            delay(1500L)
        }
    }
    var refresh by remember{mutableIntStateOf(0)}
    var jobEpoch by remember{mutableIntStateOf(0)}
    var jobState by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf<CancellationSignal?>(null)}
    var result by remember{mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var portrait by remember{mutableStateOf<Bitmap?>(null)}
    val running=jobState in setOf("queued","running")
    val idle=hostIdle&&!running&&busy==null&&initialRecovery&&(currentJob==null||jobState.isNotEmpty())
    val themes=selected.filter{it.optString("profile")=="K03"}
    val character=selected.firstOrNull{it.optString("profile")=="K01"}
    val themeControls=remember(themeControlsWire){JSONObject(themeControlsWire)}
    fun controls(row:JSONObject)=themeControls.optJSONObject(row.getString("sha256"))?:JSONObject()
    fun updateTheme(row:JSONObject,change:(JSONObject)->Unit){
        val all=JSONObject(themeControlsWire)
        val key=row.getString("sha256")
        val own=all.optJSONObject(key)?:JSONObject()
        change(own);all.put(key,own);themeControlsWire=all.toString()
    }
    fun saveSelection(next:List<JSONObject>){selectionWire=JSONArray(next).toString()}
    fun roleName(role:String)=when(role){"K01"->"Character";"K03"->"Theme";else->"Art style"}
    fun inspect(row:JSONObject){
        scope.launch{try{
            val intent=withContext(Dispatchers.IO){NexusKnowledgeFiles.opening(app,row)}
            activity.startActivity(intent)
        }catch(e:Exception){status=e.message?:"The exact Knowledge revision is unavailable"}}
    }
    LaunchedEffect(selectionWire,width,height,linked,format,themeControlsWire,integrationSteps){
        prefs.edit().putString("selection",selectionWire).putInt("width",width).putInt("height",height)
            .putBoolean("linked",linked).putString("format",format).putString("themeControls",themeControlsWire).putString("integrationSteps",integrationSteps).apply()
    }
    LaunchedEffect(refresh){
        val signal=CancellationSignal()
        try{rows=withContext(Dispatchers.IO){NexusKnowledgeFiles.entries(app,signal)
            .filter{it.optString("profile") in setOf("K01","K03","K04")&&NexusArtworkKnowledge.compatible(it)}
            .filter{it.optString("project").let{p->p.isEmpty()||p==project.orEmpty()}}
            .sortedBy{artworkTitle(it).lowercase(java.util.Locale.ROOT)}}}
        catch(e:CancellationException){signal.cancel();throw e}
        catch(e:Exception){status=e.message?:"Knowledge index unavailable";rows=null}
    }
    LaunchedEffect(selectionWire,refresh){
        val observed=linkedMapOf<String,List<NexusArtworkKnowledge.Version>>()
        for(theme in themes){
            val signal=CancellationSignal()
            try{
                val actual=withContext(Dispatchers.IO){NexusArtworkKnowledge.versions(app,theme,signal)}
                observed[theme.getString("sha256")]=actual
                val version=JSONObject(themeControlsWire).optJSONObject(theme.getString("sha256"))?.optString("version")?.takeIf{it.isNotBlank()}
                if(version==null){
                    val default=actual.firstOrNull{it.default}
                    if(default!=null)updateTheme(theme){it.put("version",default.id)}
                }else if(actual.none{it.id==version})status="The selected Theme version is no longer available for ${artworkTitle(theme)}. Choose its exact version."
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){status=e.message?:"Theme construction unavailable"}
        }
        versions=observed
    }
    LaunchedEffect(character?.optString("sha256")){
        portrait=null
        if(character!=null){
            val signal=CancellationSignal()
            try{portrait=withContext(Dispatchers.IO){
                val w=192;val h=256
                val wire=NexusVisualKnowledge.animationAnchor(app,character,w,h,signal).getString("rgba")
                require(wire.length==w*h*8)
                val pixels=IntArray(w*h){i->
                    val offset=i*8
                    val rgba=wire.substring(offset,offset+8).toLong(16)
                    (((rgba and 255L) shl 24) or (rgba shr 8)).toInt()
                }
                Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888)
            }}catch(e:CancellationException){signal.cancel();throw e}
            catch(_:Exception){/* Ordinary selector stays usable even if no canonical plate can be read. */}
        }
    }
    DisposableEffect(Unit){onDispose{busy?.cancel()}}
    LaunchedEffect(currentJob,jobEpoch){
        if(!initialRecovery&&currentJob==null){
            currentJob=withContext(Dispatchers.IO){NexusArtworkJobs.latest(app,project,profile)?.getString("id")}
            initialRecovery=true
            prefs.edit().putString("job",currentJob).putBoolean("opened",true).commit()
        }
        val id=currentJob?:return@LaunchedEffect
        while(true){
            val row=try{withContext(Dispatchers.IO){NexusArtworkJobs.read(app,id)}}catch(e:Exception){status=e.message?:"Retained job unavailable";null}
            if(row==null){jobState="blocked";if(status.isBlank())status="Retained artwork job unavailable";break}
            jobState=row.getString("state");status=row.optString("message")
            if(jobState in setOf("complete","paused","blocked")){
                if(jobState=="complete")try{result=withContext(Dispatchers.IO){NexusArtworkJobs.result(app,row)}}
                    catch(e:Exception){status=e.message?:"Completed artwork unavailable"}
                else result=null
                break
            }
            delay(700)
        }
    }
    val contextual=LocalNexusContextualChrome.current
    LaunchedEffect(adjusting,picker){contextual(adjusting||picker!=null)}
    DisposableEffect(Unit){onDispose{contextual(false)}}
    BackHandler(enabled=adjusting||picker!=null){if(adjusting)adjusting=false else picker=null}
    fun begin(){
        if(!idle)return
        val signal=CancellationSignal();busy=signal;missingEdition=false;status="Preparing artwork";result=null
        val exact=selected.toList()
        val out=NexusArtworkPlan.Format.fromWire(format)
        val seed=UUID.randomUUID().toString()
        scope.launch{
            try{
                val id=withContext(Dispatchers.IO){
                    NexusCanvasCapacity.pixels(width,height)
                    val configured=JSONObject(themeControlsWire)
                    val choices=exact.filter{it.optString("profile")=="K03"}.associate{row->
                        val own=configured.optJSONObject(row.getString("sha256"))?:JSONObject()
                        val scores=own.optJSONObject("scores")?:JSONObject()
                        val version=own.optString("version").takeIf{it.isNotBlank()}
                        val options=own.optJSONObject("choices")?:JSONObject()
                        row.getString("namespace") to NexusArtworkPlan.ThemeSelection(version,
                            scores.keys().asSequence().filter{scores.optString(it).isNotBlank()}.associateWith{
                                scores.getString(it).toDoubleOrNull()?:error("Invalid Theme control for ${artworkTitle(row)}: $it")
                            },options.keys().asSequence().associateWith{options.getString(it)})
                    }
                    val plan=NexusArtworkPlan(themeSelections=choices,outputFormat=out,analyticFoundation=profile!="E02",steps=NexusSpatialOutput.steps(integrationSteps))
                    exact.forEach{NexusKnowledgeFiles.requireStudySelection(app,it)}
                    val pin=NexusOrdinaryVisualEdition.open(app,profile,signal)
                    NexusArtworkJobs.enqueue(app,pin,exact,width,height,seed,project,plan,signal,unconditionedCreation=true).also{id->
                        prefs.edit().putString("job",id).putBoolean("opened",true).commit()
                    }
                }
                // Persist the job before the UI can leave creation. Recovery
                // also searches the actual durable job store on first entry.
                currentJob=id;jobState="queued";jobEpoch++
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:NexusOrdinaryVisualEdition.Unavailable){missingEdition=e.missing;status=e.message?:"Artwork edition unavailable"}
            catch(e:Exception){status=e.message?:"Artwork could not start"}
            catch(_:LinkageError){status="The native Artwork runtime is unavailable"}
            finally{if(busy===signal)busy=null}
        }
    }
    if(adjusting){
        ArtworkOutputAdjustment(profile,width,height,linked,format,integrationSteps,{adjusting=false}){w,h,l,f,steps->
            width=w;height=h;linked=l;format=f;integrationSteps=steps;adjusting=false
        }
        return
    }
    if(picker!=null){
        val role=picker!!
        Column(Modifier.fillMaxSize().padding(horizontal=20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(roleName(role),style=MaterialTheme.typography.headlineSmall)
                TextButton(onClick={picker=null}){Text("Done",color=artworkAccent)}
            }
            TextField(query,{query=it},Modifier.fillMaxWidth(),placeholder={Text("Search "+roleName(role))},singleLine=true,
                colors=TextFieldDefaults.colors(focusedContainerColor=Color.Transparent,unfocusedContainerColor=Color.Transparent))
            if(rows==null){Text("Finding compatible Knowledge",color=artworkSecondary);TextButton(onClick={refresh++}){Text("Retry")}}
            LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(12.dp)){
                val matching=rows.orEmpty().filter{it.optString("profile")==role&&artworkTitle(it).contains(query,true)}
                if(matching.isEmpty()&&rows!=null)item{Text("No matching Knowledge",color=artworkSecondary)}
                items(matching,key={it.getString("sha256")}){row->
                    val chosen=selected.any{it.getString("sha256")==row.getString("sha256")}
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Column(Modifier.weight(1f).clickable{
                            val prior=selected.filterNot{it.optString("profile")==role&&(role=="K04"||it.optString("namespace")==row.optString("namespace"))}
                            saveSelection(if(chosen)selected.filterNot{it.optString("sha256")==row.optString("sha256")}else prior+row)
                            if(role=="K04")picker=null
                        }.padding(vertical=10.dp)){
                            Text(artworkTitle(row),color=if(chosen)artworkAccent else MaterialTheme.colorScheme.onSurface)
                            Text(row.optString("revision"),style=MaterialTheme.typography.labelSmall,color=artworkSecondary)
                        }
                        if(chosen)Text("•",color=artworkAccent)
                        TextButton(onClick={inspect(row)}){Text("Inspect")}
                    }
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=20.dp),
        verticalArrangement=Arrangement.spacedBy(24.dp)){
        Text(profile,color=artworkAccent,style=MaterialTheme.typography.labelLarge)
        Text(if(profile=="E01")"Illustration" else "Realistic image",style=MaterialTheme.typography.headlineLarge)
        portrait?.let{bitmap->Image(bitmap.asImageBitmap(),character?.let(::artworkTitle),Modifier.fillMaxWidth().height(220.dp)
            .clickable{character?.let(::inspect)},contentScale=ContentScale.Fit)}
        for(role in listOf("K01","K03","K04")){
            val choices=selected.filter{it.optString("profile")==role}
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f).clickable(enabled=idle){picker=role;query=""}){
                    Text(roleName(role).uppercase(),style=MaterialTheme.typography.labelSmall,color=artworkSecondary)
                    Text(if(choices.isEmpty())"Choose" else choices.joinToString(" · "){artworkTitle(it)},style=MaterialTheme.typography.titleLarge,color=artworkAccent)
                }
                TextButton(enabled=idle,onClick={picker=role;query=""}){Text("+",color=artworkAccent)}
            }
            choices.forEach{row->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                    TextButton(onClick={inspect(row)}){Text("Inspect")}
                    TextButton(enabled=idle,onClick={
                        saveSelection(selected.filterNot{it.optString("sha256")==row.optString("sha256")})
                    }){Text("Remove")}
                }
            }
            if(role=="K03"){
                for(theme in choices){
                    val own=controls(theme)
                    val available=versions[theme.getString("sha256")].orEmpty()
                    val chosenVersion=own.optString("version")
                    val values=own.optJSONObject("scores")?:JSONObject()
                    if(available.isNotEmpty()){
                        Text(artworkTitle(theme),color=artworkSecondary,style=MaterialTheme.typography.labelMedium)
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(16.dp)){
                            available.forEach{version->Text(version.title,Modifier.clickable(enabled=idle){
                                updateTheme(theme){it.put("version",version.id).put("scores",JSONObject()).put("choices",JSONObject())}
                            }.padding(vertical=10.dp),color=if(chosenVersion==version.id)artworkAccent else artworkSecondary)}
                        }
                        for(score in available.firstOrNull{it.id==chosenVersion}?.scores.orEmpty()){
                            Row(verticalAlignment=Alignment.CenterVertically){
                                Text(score.label,Modifier.weight(1f))
                                BasicTextField(values.optString(score.path),{value->
                                    updateTheme(theme){own->own.put("scores",(own.optJSONObject("scores")?:JSONObject()).put(score.path,value))}
                                },Modifier.width(110.dp),enabled=idle,singleLine=true,
                                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),
                                    textStyle=MaterialTheme.typography.bodyLarge.copy(color=artworkAccent),cursorBrush=SolidColor(artworkAccent),
                                    decorationBox={inner->Box{if(values.optString(score.path).isEmpty())Text(score.default.toString(),color=artworkSecondary);inner()}})
                            }
                        }
                        val configuredChoices=own.optJSONObject("choices")?:JSONObject()
                        for(control in available.firstOrNull{it.id==chosenVersion}?.choices.orEmpty()){
                            Text(control.label,color=artworkSecondary)
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(14.dp)){
                                control.values.forEach{option->
                                    Text(option.label,Modifier.clickable(enabled=idle){
                                        updateTheme(theme){config->config.put("choices",(config.optJSONObject("choices")?:JSONObject()).put(control.path,option.literal))}
                                    }.padding(vertical=10.dp),color=if(configuredChoices.optString(control.path,control.default)==option.literal)artworkAccent else artworkSecondary)
                                }
                            }
                        }
                    }
                }
                if(choices.size>1)Text("Each Theme is retained. Their actual constructions are checked together before creation.",color=artworkSecondary)
            }
        }
        Text("OUTPUT",color=artworkSecondary,style=MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth().clickable(enabled=idle){adjusting=true},verticalAlignment=Alignment.CenterVertically){
            val output=NexusArtworkOutputControls(width,height,linked)
            Text("${output.orientation} · $width × $height · ${NexusArtworkPlan.Format.fromWire(format).title}${if(integrationSteps.isBlank())"" else " · $integrationSteps steps"}",
                Modifier.weight(1f),color=artworkAccent,style=MaterialTheme.typography.titleMedium)
            NexusActionMark("Filter",artworkAccent,24,"Adjust image output")
        }
        if(running||busy!=null){
            LinearProgressIndicator(Modifier.fillMaxWidth(),color=artworkAccent)
            TextButton(onClick={busy?.cancel();currentJob?.let{id->scope.launch(Dispatchers.IO){NexusArtworkJobs.pause(app,id)}}}){Text("Pause")}
        }else if(jobState in setOf("paused","blocked")&&currentJob!=null){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                TextButton(enabled=idle,onClick={prefs.edit().remove("job").putBoolean("opened",true).commit();currentJob=null;jobState="";result=null;status=""}){Text("New artwork")}
                TextButton(enabled=idle,onClick={
                    val id=currentJob?:return@TextButton
                    scope.launch{try{withContext(Dispatchers.IO){NexusArtworkJobs.resume(app,id)};jobState="queued";jobEpoch++}
                    catch(e:Exception){status=e.message?:"Resume unavailable"}}
                }){Text("Resume  →",color=artworkAccent,style=MaterialTheme.typography.titleLarge)}
            }
        }else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
            TextButton(enabled=idle,onClick=::begin){Text(if(jobState=="complete")"Create another  →" else "Create  →",
                color=artworkAccent,style=MaterialTheme.typography.titleLarge)}
        }
        if(status.isNotBlank())Text(status,color=artworkSecondary)
        firstProduction?.takeIf{missingEdition}?.let{proof->
            TextButton(enabled=idle,onClick={scope.launch{try{
                val uri=withContext(Dispatchers.IO){NexusInitialVisualProduction.reopen(app,profile,proof,CancellationSignal())}
                activity.startActivity(android.content.Intent(activity,NexusArtworkPrivateReviewImageActivity::class.java).setData(uri))
            }catch(cancel:CancellationException){throw cancel}catch(e:Exception){status=e.message?:"Private first production unavailable"}}}){
                Text("Inspect private first production",color=artworkAccent)
            }
        }
        result?.let{saved->
            val uri=NexusIntegratedResults.uri(app,saved)
            NexusSharedArtworkPreview(uri.toString(),saved.name,Modifier.fillMaxWidth().height(260.dp),ContentScale.Fit,true,null)
            TextButton(onClick={scope.launch{
                try{
                    val delivered=withContext(Dispatchers.IO){NexusArtworkLibrary.publishedItem(app,saved)}
                    if(delivered==null)error("The verified Gallery output is not available yet")
                    NexusFileOpen.openNative(activity,NexusLibraryProvider.uriForItem(app,delivered),delivered.mime,delivered.displayName,-1L)
                }catch(e:Exception){status=e.message?:"Gallery output unavailable"}
            }}){Text("Open artwork  →",color=artworkAccent)}
        }
        Spacer(Modifier.height(84.dp))
    }
}

/** One transactional surface. Width, height, linking, ratio and codec are
 * edited together; dismiss never touches the committed request. */
@Composable private fun ArtworkOutputAdjustment(profile:String,w:Int,h:Int,link:Boolean,codec:String,initialSteps:String,onCancel:()->Unit,
                                                onApply:(Int,Int,Boolean,String,String)->Unit){
    var width by rememberSaveable(profile){mutableStateOf(w.toString())}
    var height by rememberSaveable(profile){mutableStateOf(h.toString())}
    var linked by rememberSaveable(profile){mutableStateOf(link)}
    var format by rememberSaveable(profile){mutableStateOf(codec)}
    var steps by rememberSaveable(profile){mutableStateOf(initialSteps)}
    var ratioW by rememberSaveable(profile){mutableStateOf("")}
    var ratioH by rememberSaveable(profile){mutableStateOf("")}
    var issue by rememberSaveable(profile){mutableStateOf("")}
    var anchorW by rememberSaveable(profile){mutableIntStateOf(w)}
    var anchorH by rememberSaveable(profile){mutableIntStateOf(h)}
    fun extent()=NexusArtworkOutputControls(width.toIntOrNull()?:error("Enter a valid width"),height.toIntOrNull()?:error("Enter a valid height"),linked)
    fun edit(block:(NexusArtworkOutputControls)->NexusArtworkOutputControls){
        try{val next=block(extent());width=next.width.toString();height=next.height.toString()
            anchorW=next.width;anchorH=next.height;issue=""}
        catch(e:Exception){issue=e.message?:"Invalid pixel extent"}
    }
    fun change(value:String,horizontal:Boolean){
        if(horizontal)width=value else height=value
        if(value.isEmpty())return
        if(linked)try{
            val previous=NexusArtworkOutputControls(anchorW,anchorH,true)
            val next=if(horizontal)previous.width(value.toInt())else previous.height(value.toInt())
            if(horizontal)height=next.height.toString()else width=next.width.toString()
            issue=""
        }catch(e:Exception){issue=e.message?:"Invalid linked extent"}
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=20.dp),
        verticalArrangement=Arrangement.spacedBy(24.dp)){
        Text("Image output",style=MaterialTheme.typography.headlineLarge)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            for(option in listOf("Portrait","Square","Landscape"))Text(option,Modifier.clickable{edit{it.orientation(option)}}.padding(vertical=12.dp),
                color=if(runCatching{extent().orientation==option}.getOrDefault(false))artworkAccent else artworkSecondary)
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("WIDTH",color=artworkSecondary,style=MaterialTheme.typography.labelSmall)
                BasicTextField(width,{change(it,true)},textStyle=MaterialTheme.typography.headlineMedium.copy(color=artworkAccent),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true,cursorBrush=SolidColor(artworkAccent))
            }
            TextButton(onClick={
                if(!linked){runCatching{extent()}.getOrNull()?.let{anchorW=it.width;anchorH=it.height}}
                linked=!linked
            }){Text(if(linked)"Linked" else "Unlinked",color=artworkAccent)}
            Column(Modifier.weight(1f)){
                Text("HEIGHT",color=artworkSecondary,style=MaterialTheme.typography.labelSmall)
                BasicTextField(height,{change(it,false)},textStyle=MaterialTheme.typography.headlineMedium.copy(color=artworkAccent),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true,cursorBrush=SolidColor(artworkAccent))
            }
        }
        TextButton(onClick={edit{it.swap()}}){Text("Swap orientation")}
        val ratio=runCatching{extent().ratio}.getOrNull()
        Text("Aspect ratio   "+(ratio?.let{"${it.first} : ${it.second}"}?:"—"),color=artworkSecondary)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(16.dp)){
            for((a,b) in listOf(1 to 1,2 to 3,3 to 2,3 to 4,4 to 3,9 to 16,16 to 9)){
                Text("$a:$b",Modifier.clickable{edit{it.ratio(a,b)}}.padding(vertical=8.dp),
                    color=if(ratio==(a to b))artworkAccent else artworkSecondary)
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            TextField(ratioW,{ratioW=it},Modifier.weight(1f),placeholder={Text("Ratio width")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            TextField(ratioH,{ratioH=it},Modifier.weight(1f),placeholder={Text("Ratio height")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            TextButton(onClick={edit{it.ratio(ratioW.toInt(),ratioH.toInt())}}){Text("Set")}
        }
        NexusSpatialField("INTEGRATION STEPS · Automatic if blank",steps,{steps=it})
        Text("FORMAT",color=artworkSecondary,style=MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(18.dp)){
            NexusArtworkPlan.Format.entries.forEach{option->
                Text(if(option==NexusArtworkPlan.Format.JPEG)"JPEG" else option.title,Modifier.clickable{format=option.wire}.padding(vertical=12.dp),
                    color=if(format==option.wire)artworkAccent else artworkSecondary)
            }
        }
        Text(if(format=="jpeg")"JPEG renders transparent areas on a white matte." else "This format retains transparency.",color=artworkSecondary)
        if(issue.isNotBlank())Text(issue,color=MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            TextButton(onClick=onCancel){Text("Cancel",color=artworkSecondary)}
            TextButton(onClick={
                try{val e=extent();NexusCanvasCapacity.pixels(e.width,e.height);NexusArtworkPlan.Format.fromWire(format)
                    NexusSpatialOutput.steps(steps)
                    onApply(e.width,e.height,linked,format,steps)}
                catch(e:Exception){issue=e.message?:"Invalid image output"}
            }){Text("Apply",color=artworkAccent,style=MaterialTheme.typography.titleLarge)}
        }
        Spacer(Modifier.height(70.dp))
    }
}

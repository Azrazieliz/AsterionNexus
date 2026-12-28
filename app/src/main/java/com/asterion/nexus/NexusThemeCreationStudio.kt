package com.asterion.nexus

import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

/** The text-first Theme methodology: controls, independent roulette, native
 * molecular drafts, explicit selection and one retained K03 result. */
@Composable
internal fun NexusThemeCreationStudio(activity:NexusKnowledgeCreationActivity,producer:NexusPrivateReviewSource.Binding?,
                                     project:String,onBack:()->Unit){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    var methods by remember{mutableStateOf<List<JSONObject>>(emptyList())}
    var history by remember{mutableStateOf<List<String>>(emptyList())}
    var method by remember{mutableStateOf<JSONObject?>(null)}
    var choosing by remember{mutableStateOf(false)}
    var circumstances by remember{mutableStateOf<List<NexusThemeCreation.Circumstance>>(emptyList())}
    var circumstanceSelection by remember{mutableStateOf<Map<String,Int>>(emptyMap())}
    var circumstanceMenu by remember{mutableStateOf<String?>(null)}
    var circumstanceLoading by remember{mutableStateOf(false)}
    var scoreB by rememberSaveable{mutableStateOf("")}
    var scoreE by rememberSaveable{mutableStateOf("")}
    var scoreD by rememberSaveable{mutableStateOf("")}
    var atomCount by rememberSaveable{mutableStateOf("3")}
    var population by rememberSaveable{mutableStateOf("5")}
    var interpretations by rememberSaveable{mutableStateOf("1")}
    var keywords by rememberSaveable{mutableStateOf("")}
    var state by remember{mutableStateOf<JSONObject?>(null)}
    var status by remember{mutableStateOf("")}
    var running by remember{mutableStateOf<CancellationSignal?>(null)}
    var current by remember{mutableIntStateOf(-1)}
    val active by rememberUpdatedState(running)
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    BackHandler{if(running!=null)running?.cancel()else onBack()}
    LaunchedEffect(Unit){
        try{
            withContext(Dispatchers.IO){
                val signal=CancellationSignal()
                NexusKnowledgeFiles.entries(app,signal).filter{it.optString("profile")=="K02"&&!it.optBoolean("incomplete")} to
                    NexusThemeCreation.stored(app,project)
            }.let{(rows,ids)->
                methods=rows;history=ids
                method=rows.singleOrNull{it.optString("title").trim().equals("Theme Creation",true)}
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){status=e.message?:"Saved Methodologies unavailable."}
    }
    LaunchedEffect(method?.optString("sha256")){
        circumstances=emptyList();circumstanceSelection=emptyMap();circumstanceMenu=null
        val selected=method?:return@LaunchedEffect
        val signal=CancellationSignal()
        circumstanceLoading=true
        try{
            circumstances=withContext(Dispatchers.IO){NexusThemeCreation.circumstances(app,selected,signal)}
        }catch(e:CancellationException){signal.cancel();throw e}
        catch(e:Exception){status=e.message?:"Authored Theme circumstances unavailable."}
        finally{circumstanceLoading=false}
    }
    fun launchWork(action:suspend(CancellationSignal)->Unit){
        if(running!=null)return
        val signal=CancellationSignal();running=signal
        scope.launch{
            try{action(signal)}
            catch(stop:CancellationException){signal.cancel();throw stop}
            catch(_:OperationCanceledException){status="Stopped. Frozen selections and completed drafts were kept."}
            catch(e:Exception){status=e.message?:"Theme Creation is temporarily unavailable."}
            finally{running=null;current=-1}
        }
    }
    fun generate(existing:JSONObject){
        launchWork{signal->
            val count=existing.getJSONObject("plan").getInt("population")
            for(index in 0 until count){
                signal.throwIfCanceled()
                if(existing.getJSONObject("drafts").has(index.toString()))continue
                current=index;status="Developing Theme "+(index+1)+" of "+count
                try{
                    val next=withContext(Dispatchers.IO){NexusThemeCreation.draft(app,JSONObject(existing.toString()),index,signal)}
                    existing.put("drafts",next.getJSONObject("drafts")).put("failures",next.getJSONObject("failures"))
                    next.optJSONObject("requests")?.let{existing.put("requests",it)}
                    state=JSONObject(existing.toString())
                }catch(stop:CancellationException){throw stop}
                catch(_:OperationCanceledException){signal.throwIfCanceled();throw OperationCanceledException()}
                catch(e:Exception){
                    signal.throwIfCanceled()
                    if(NexusResidentBudget.retryablePressure(e))throw e
                    withContext(Dispatchers.IO){NexusThemeCreation.load(app,project,existing.getString("id"))}
                        ?.optJSONObject("requests")?.let{existing.put("requests",it)}
                    existing.getJSONObject("failures").put(index.toString(),e.message?.take(220)?:"The construction was incomplete.")
                    withContext(Dispatchers.IO){NexusThemeCreation.retain(app,existing)}
                    state=JSONObject(existing.toString())
                }
            }
            val drafts=existing.getJSONObject("drafts")
            val distinct=drafts.keys().asSequence().count{drafts.getJSONObject(it).optString("interpretationState")=="distinct-relationship-interpretation"}
            status="${drafts.length()} of $count complete native text drafts."+
                (if(existing.getJSONObject("plan").optInt("interpretationsPerSelection",1)>1)" $distinct distinct coherent relation interpretations measured." else "")+
                " Select a Theme to save."
        }
    }
    if(choosing)AlertDialog(onDismissRequest={choosing=false},title={Text("Theme Creation Methodology")},text={
        Column(Modifier.fillMaxWidth().heightIn(max=360.dp).verticalScroll(rememberScrollState())){
            if(methods.isEmpty())Text("Create or import your Theme Creation Methodology first.")
            for(row in methods)TextButton(onClick={method=row;choosing=false}){
                Text(row.optString("title").ifBlank{"Saved Methodology"})
            }
        }
    },confirmButton={TextButton(onClick={choosing=false}){Text("Close")}})
    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={if(running!=null)running?.cancel()else onBack()}){Text("‹ Back")}
            Text("Theme Creation",style=MaterialTheme.typography.headlineSmall)
            val actual=state
            if(actual==null){
                Text("Choose the authored atom pool, then develop independent textual themes.")
                OutlinedButton(enabled=running==null,onClick={choosing=true}){Text(method?.optString("title")?.ifBlank{"Methodology"}?:"Choose Methodology")}
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    OutlinedTextField(scoreB,{scoreB=it},label={Text("Badassness")},placeholder={Text("X")},modifier=Modifier.weight(1f),singleLine=true,enabled=running==null)
                    OutlinedTextField(scoreE,{scoreE=it},label={Text("Eroticism")},placeholder={Text("X")},modifier=Modifier.weight(1f),singleLine=true,enabled=running==null)
                    OutlinedTextField(scoreD,{scoreD=it},label={Text("Dynamism")},placeholder={Text("X")},modifier=Modifier.weight(1f),singleLine=true,enabled=running==null)
                }
                Text("X = autonomous · −100 to +100 = signed expression · 0 = neutral",style=MaterialTheme.typography.bodySmall)
                OutlinedTextField(keywords,{keywords=it},label={Text("Binding keywords (optional)")},modifier=Modifier.fillMaxWidth(),enabled=running==null)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    OutlinedTextField(atomCount,{atomCount=it},label={Text("Atoms per Theme")},modifier=Modifier.weight(1f),singleLine=true,enabled=running==null)
                    OutlinedTextField(population,{population=it},label={Text("Themes")},modifier=Modifier.weight(1f),singleLine=true,enabled=running==null)
                }
                OutlinedTextField(interpretations,{interpretations=it},label={Text("Interpretations per atom set")},
                    modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=running==null)
                if(circumstances.isNotEmpty()){
                    Text("Circumstances",style=MaterialTheme.typography.titleSmall)
                    for(field in circumstances){
                        Box{
                            val chosen=circumstanceSelection[field.id]?.let{field.options.getOrNull(it)}
                            OutlinedButton(enabled=running==null,onClick={circumstanceMenu=field.id}){
                                Text(field.label+": "+(chosen?.label?:"Unspecified"))
                            }
                            DropdownMenu(expanded=circumstanceMenu==field.id,onDismissRequest={circumstanceMenu=null}){
                                DropdownMenuItem(text={Text("Unspecified")},onClick={circumstanceSelection=circumstanceSelection-field.id;circumstanceMenu=null})
                                field.options.forEachIndexed{index,choice->
                                    DropdownMenuItem(text={Text(choice.label)},onClick={circumstanceSelection=circumstanceSelection+(field.id to index);circumstanceMenu=null})
                                }
                            }
                        }
                    }
                }
                val numeric=mapOf("B" to scoreB,"E" to scoreE,"D" to scoreD)
                val valid=numeric.values.all(NexusThemeCreation::scoreValid)&&
                    atomCount.toIntOrNull()?.let{it>0}==true&&population.toIntOrNull()?.let{it>0}==true&&interpretations.toIntOrNull()?.let{it>0}==true
                Button(enabled=method!=null&&valid&&running==null&&!circumstanceLoading,onClick={
                    val selected=checkNotNull(method);val scores=NexusThemeCreation.scoreValues(numeric)
                    val constraints=JSONObject()
                    circumstances.forEach{field->circumstanceSelection[field.id]?.let{index->constraints.put(field.id,field.options[index].value)}}
                    val seed=java.security.SecureRandom().nextLong().ushr(12)
                    launchWork{signal->
                        status="Drawing independently from the Methodology…"
                        state=withContext(Dispatchers.IO){NexusThemeCreation.plan(app,selected,producer,project,seed,
                            atomCount.toInt(),population.toInt(),scores,keywords.split(',').map(String::trim).filter(String::isNotEmpty),signal,interpretations.toInt(),constraints)}
                        history=withContext(Dispatchers.IO){NexusThemeCreation.stored(app,project)}
                        status="Atomic selections frozen. Develop the textual themes without changing the source atoms."
                    }
                }){Text("Draw atoms")}
                if(history.isNotEmpty()){
                    Text("Retained Theme work",style=MaterialTheme.typography.titleMedium)
                    for(id in history)TextButton(enabled=running==null,onClick={launchWork{signal->
                        state=withContext(Dispatchers.IO){signal.throwIfCanceled();NexusThemeCreation.load(app,project,id)}
                        status="Retained selections and draft proposals reopened."
                    }}){Text("Open "+id.take(12))}
                }
            }else{
                val plan=actual.getJSONObject("plan")
                val candidates=plan.getJSONArray("candidates")
                val retainedScores=plan.getJSONObject("scores")
                val scoreKeys=if(plan.optString("scorePolicy")==NexusThemeCreation.SCORE_POLICY)listOf("B","E","D") else retainedScores.keys().asSequence().toList()
                if(scoreKeys.isNotEmpty())Text(scoreKeys.joinToString(" · "){key->key+": "+(if(retainedScores.has(key))retainedScores.get(key).toString() else "X")})
                Text("Frozen atom sets · "+plan.optInt("atomicPopulation",candidates.length())+" · interpretations "+candidates.length())
                plan.optJSONArray("interpretationDiagnostics")?.let{diagnostics->
                    if(diagnostics.length()>0)Text("Some atom sets have fewer authored relation constructions than requested. Additional learned interpretations may elaborate a feasible required graph without changing it.")
                }
                Button(enabled=running==null&&actual.getJSONObject("drafts").length()<candidates.length(),onClick={generate(JSONObject(actual.toString()))}){
                    Text(if(actual.getJSONObject("drafts").length()==0)"Develop themes" else "Continue development")
                }
                for(index in 0 until candidates.length()){
                    val candidate=candidates.getJSONObject(index)
                    val selection=candidate.getJSONObject("selection")
                    val atoms=selection.getJSONObject("atoms")
                    val draft=actual.getJSONObject("drafts").optJSONObject(index.toString())
                    val failure=actual.getJSONObject("failures").optString(index.toString())
                    val published=actual.getJSONObject("published").optJSONObject(index.toString())
                    HorizontalDivider()
                    Text(draft?.optString("title")?.ifBlank{"Theme "+(index+1)}?:"Theme "+(index+1),style=MaterialTheme.typography.titleMedium)
                    Text(atoms.keys().asSequence().map{atoms.getJSONObject(it).getString("name")}.joinToString(" · "))
                    if(plan.optInt("interpretationsPerSelection",1)>1)Text("Atom set "+(candidate.optInt("selectionIndex",index)+1)+
                        " · interpretation "+(candidate.optInt("interpretationIndex",0)+1))
                    if(candidate.optJSONObject("interpretation")?.optBoolean("learnedElaborationRequested")==true)
                        Text("Additional learned interpretation · preserves authored construction")
                    if(draft!=null){
                        when(draft.optString("interpretationState")){
                            "distinct-relationship-interpretation"->Text(if(draft.optJSONObject("interpretationWitness")?.optJSONObject("operationalInterpretation")?.optBoolean("operationalCoherent")==true)
                                "Distinct effective relationship interpretation" else "Structurally distinct relationship interpretation")
                            "repeated-interpretation"->Text("Repeats an earlier relationship interpretation")
                            "structural-distinction-unverified"->Text("Distinct relationship interpretation not verified")
                        }
                        draft.optString("description").takeIf{it.isNotBlank()}?.let{Text(it)}
                        val composition=draft.getJSONObject("composition")
                        val heavy=composition.optJSONObject("heavyAtoms")
                        if(heavy!=null&&heavy.length()>0)Text("Heavy atoms: "+heavy.keys().asSequence().joinToString(" · "))
                        val components=composition.getJSONObject("molecule").getJSONArray("components")
                        Text("Molecule: "+(0 until components.length()).joinToString(" · "){components.getString(it)})
                        fun labels(name:String):String{val rows=draft.getJSONArray(name);return (0 until rows.length()).joinToString(" · "){rows.getString(it)}}
                        Text("Systems: "+labels("systems"));Text("Relationships: "+labels("relations"))
                        if(published==null)Button(enabled=running==null,onClick={launchWork{signal->
                            status="Saving the exact selected Theme…"
                            val result=withContext(Dispatchers.IO){NexusThemeCreation.publish(app,actual,index,signal)}
                            state=JSONObject(actual.toString());activity.startActivity(NexusKnowledgeFiles.opening(activity,result))
                            status="Theme saved."
                        }}){Text("Save this Theme")}
                        else TextButton(enabled=running==null,onClick={launchWork{signal->
                            val row=withContext(Dispatchers.IO){signal.throwIfCanceled();NexusKnowledgeFiles.resolve(app,published.getString("namespace"),published.getString("sha256"))}
                            activity.startActivity(NexusKnowledgeFiles.opening(activity,row))
                        }}){Text("Open saved Theme")}
                    }else if(failure.isNotBlank())Text(failure,style=MaterialTheme.typography.bodySmall)
                }
                TextButton(enabled=running==null,onClick={state=null;status=""}){Text("Start a new Theme population")}
            }
            if(running!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={running?.cancel()}){Text("Stop")}}
            if(status.isNotBlank())Text(status)
        }
    }
}

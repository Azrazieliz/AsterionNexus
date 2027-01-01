package com.asterion.nexus

import android.os.CancellationSignal
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
                                     project:String,exactMethod:NexusPrivateReviewSource.Binding?=null,onBack:()->Unit){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    var methods by remember{mutableStateOf<List<JSONObject>>(emptyList())}
    var history by remember{mutableStateOf<List<String>>(emptyList())}
    var method by remember{mutableStateOf<JSONObject?>(null)}
    var choosing by remember{mutableStateOf(false)}
    var policyLoading by remember{mutableStateOf(false)}
    var drawPolicy by remember{mutableStateOf<JSONObject?>(null)}
    var reference by rememberSaveable{mutableStateOf<String?>(null)}
    var scoreControls by remember{mutableStateOf<List<NexusThemeCreation.ScoreControl>>(emptyList())}
    var scoreInputs by remember{mutableStateOf<Map<String,String>>(emptyMap())}
    var keywords by rememberSaveable{mutableStateOf("")}
    var state by remember{mutableStateOf<JSONObject?>(null)}
    var status by remember{mutableStateOf("")}
    var running by remember{mutableStateOf<CancellationSignal?>(null)}
    var current by remember{mutableIntStateOf(-1)}
    val referencePicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&uri.scheme=="content"&&running==null){
            runCatching{NexusRetainedRead.retain(app,uri)}
            reference=uri.toString()
        }
    }
    val active by rememberUpdatedState(running)
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    BackHandler{if(running!=null)running?.cancel()else onBack()}
    LaunchedEffect(Unit){
        try{
            withContext(Dispatchers.IO){
                val signal=CancellationSignal()
                try{NexusBundledMethodologies.ensure(app,signal)}catch(e:OperationCanceledException){throw e}
                catch(_:Exception){signal.throwIfCanceled()}
                val rows=if(exactMethod==null)NexusKnowledgeFiles.entries(app,signal)else listOf(NexusKnowledgeFiles.resolve(app,exactMethod.namespace,exactMethod.sha))
                rows.filter{it.optString("profile")=="K02"&&!it.optBoolean("incomplete")}.filter{row->
                    try{(exactMethod==null||NexusKnowledgeFiles.binding(row)==exactMethod)&&NexusThemeCreation.automaticDraw(app,row,signal)!=null}
                    catch(e:OperationCanceledException){throw e}
                    catch(_:Exception){false}
                } to NexusThemeCreation.stored(app,project)
            }.let{(rows,ids)->
                methods=rows;history=ids
                // There may be multiple independently authored files.
                // A unique signed compatible method is the natural default.
                method=rows.singleOrNull()
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){status=e.message?:"Saved Methodologies unavailable."}
    }
    LaunchedEffect(method?.optString("sha256")){
        drawPolicy=null;scoreControls=emptyList();scoreInputs=emptyMap()
        val selected=method?:return@LaunchedEffect
        val signal=CancellationSignal()
        policyLoading=true
        try{
            val authored=withContext(Dispatchers.IO){NexusThemeCreation.automaticDraw(app,selected,signal) to NexusThemeCreation.scoreControls(app,selected,signal)}
            drawPolicy=authored.first;scoreControls=authored.second
        }catch(e:CancellationException){signal.cancel();throw e}
        catch(e:Exception){status=e.message?:"Authored Theme circumstances unavailable."}
        finally{policyLoading=false}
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
    suspend fun develop(existing:JSONObject,signal:CancellationSignal){
            val count=existing.getJSONObject("plan").getInt("population")
            for(index in 0 until count){
                signal.throwIfCanceled()
                if(existing.getJSONObject("published").has(index.toString()))continue
                current=index;status="Developing Theme "+(index+1)+" of "+count
                try{
                    if(!existing.getJSONObject("drafts").has(index.toString())){
                        val next=withContext(Dispatchers.IO){NexusThemeCreation.draft(app,JSONObject(existing.toString()),index,signal)}
                        existing.put("drafts",next.getJSONObject("drafts")).put("failures",next.getJSONObject("failures"))
                        next.optJSONObject("requests")?.let{existing.put("requests",it)}
                        state=JSONObject(existing.toString())
                    }
                    // A K03 receipt is retained without an independent Save
                    // campaign. The exact creation journal reuses a complete
                    // candidate after interruption, even after publication.
                    withContext(Dispatchers.IO){NexusThemeCreation.publish(app,existing,index,signal)}
                    existing.getJSONObject("failures").remove(index.toString())
                    withContext(Dispatchers.IO){NexusThemeCreation.retain(app,existing)}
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
            status="${existing.getJSONObject("published").length()} of $count written Themes saved." +
                (if(existing.getJSONObject("plan").optInt("interpretationsPerSelection",1)>1)" $distinct distinct coherent relation interpretations measured." else "")+
                ""
    }
    fun generate(existing:JSONObject){launchWork{signal->develop(existing,signal)}}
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
                for(field in scoreControls){
                    OutlinedTextField(scoreInputs[field.id].orEmpty(),{scoreInputs=scoreInputs+(field.id to it)},
                        label={Text(field.label)},placeholder={Text("X")},modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=running==null)
                }
                if(scoreControls.isNotEmpty())Text("X = autonomous. Scores use the selected Methodology's authored ranges.",style=MaterialTheme.typography.bodySmall)
                OutlinedTextField(keywords,{keywords=it},label={Text("Binding keywords (optional)")},modifier=Modifier.fillMaxWidth(),enabled=running==null)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    OutlinedButton(enabled=running==null,onClick={referencePicker.launch(arrayOf("image/*"))}){
                        Text(if(reference==null)"Reference artwork (optional)" else "Change reference")
                    }
                    if(reference!=null)TextButton(enabled=running==null,onClick={reference=null}){Text("Remove")}
                }
                Text(if(reference==null)"Directed creation" else "Combined creation",style=MaterialTheme.typography.bodySmall)
                val numeric=scoreControls.associate{it.id to scoreInputs[it.id].orEmpty()}
                val valid=scoreControls.all{it.valid(numeric.getValue(it.id))}&&
                    runCatching{NexusThemeCreation.explicitFemaleCount(keywords.split(','))}.isSuccess
                Button(enabled=method!=null&&drawPolicy!=null&&valid&&running==null&&!policyLoading,onClick={
                    val selected=checkNotNull(method);val scores=NexusThemeCreation.scoreValues(numeric,scoreControls)
                    val input=keywords.split(',').map(String::trim).filter(String::isNotEmpty)
                    val image=reference?.let(Uri::parse)
                    val seed=java.security.SecureRandom().nextLong().ushr(12)
                    launchWork{signal->
                        status="Preparing independent frozen atom sets…"
                        val created=withContext(Dispatchers.IO){NexusThemeCreation.plan(app,selected,producer,project,seed,
                            scores,input,signal,image)}
                        state=created
                        history=withContext(Dispatchers.IO){NexusThemeCreation.stored(app,project)}
                        develop(created,signal)
                    }
                }){Text("Create")}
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
                Button(enabled=running==null&&actual.getJSONObject("published").length()<candidates.length(),onClick={generate(JSONObject(actual.toString()))}){
                    Text("Resume creation")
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
                        if(published==null)Text(if(failure.isBlank())"Written Theme pending verified retention." else failure)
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

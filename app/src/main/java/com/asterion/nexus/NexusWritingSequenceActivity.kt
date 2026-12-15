package com.asterion.nexus

import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

class NexusWritingSequenceActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}.getOrNull()
        if(pin==null||pin.profile!="E07"||pin.kind!="integrated"){finish();return}
        setContent{NexusSkin{ComposeDocument(pin,intent.getStringExtra("project").orEmpty())}}
    }
    @Composable private fun ComposeDocument(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        var brief by remember{mutableStateOf("")}
        var sections by remember{mutableStateOf("")}
        var revise by remember{mutableStateOf("")}
        var correction by remember{mutableStateOf("")}
        var through by remember{mutableStateOf("")}
        var allowCarry by remember{mutableStateOf(false)}
        var carryToEnd by remember{mutableStateOf(false)}
        var status by remember{mutableStateOf("")}
        var job by remember{mutableStateOf<CancellationSignal?>(null)}
        var ready by remember{mutableStateOf(false)}
        val idle=ready&&job==null
        DisposableEffect(Unit){onDispose{job?.cancel()}}
        suspend fun restore(key:String?){
            ready=false
            try{
                val last=withContext(Dispatchers.IO){
                    if(key==null)NexusWritingSequence.latest(applicationContext,pin,project)
                    else NexusWritingSequence.plan(applicationContext,pin,project,key)
                }
                if(last!=null){
                    brief=last.brief;sections=last.directions.joinToString("\n")
                    revise=last.section?.toString().orEmpty();correction=last.correction
                    through=if(permit==null)last.through?.toString().orEmpty() else ""
                    carryToEnd=allowCarry&&last.through==last.directions.size+1&&
                        last.section!=null&&last.section<last.directions.size
                    status=if(key==null)"Last plan restored. Matching completed sections will be reused."
                        else "Previous directions restored. Check the revision fields. Only matching sections and dependencies can be reused."
                }
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){status="The previous writing plan could not be verified."}
            finally{ready=true}
        }
        LaunchedEffect(pin.sha,project,permit){
            if(permit!=null)try{
                allowCarry=withContext(Dispatchers.IO){
                    NexusMeasuredProduction.current(applicationContext,pin,permit)?.carriedWriting==true
                }
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){status="This reviewed route changed. Reopen Writing.";return@LaunchedEffect}
            if(intent.hasExtra(NexusControlAssetWork.EXTRA))ready=true else restore(null)
        }
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)){
                TextButton(onClick={finish()}){Text("‹  Workspace")}
                Text("Write in sections",style=MaterialTheme.typography.headlineSmall)
                if(permit==null)NexusAssetBriefPanel(this@NexusWritingSequenceActivity,pin,idle,
                    useDirection=if(brief.isBlank())({text:String->brief=text})else null,
                    usePrevious=if(brief.isBlank()&&sections.isBlank()&&revise.isBlank()&&correction.isBlank())
                        ({prior:NexusControlAssets.Selected->
                            scope.launch{restore(prior.output.detail.getJSONObject("writing").getString("plan"))}
                            Unit
                        })else null)
                Text("Writing · "+pin.revision.take(12)+" · "+if(project.isBlank())"Independent" else "Selected project",
                    style=MaterialTheme.typography.labelMedium)
                if(permit!=null)Text("Reviewed route · chronological reports only. Ask for one standalone A < B assertion per section, then first < last in the conclusion. Add at least two continuations. Revise a non-closing passage by inserting an event and retaining a specified phrase. Not a factual or literary judgement.")
                Text("The brief produces section 1. Add one direction per line for later sections. Each uses the brief and excerpts from the opening and previous section. Only pinned Knowledge is used.")
                OutlinedTextField(brief,{brief=it},enabled=idle,label={Text("Opening brief")},minLines=2,modifier=Modifier.fillMaxWidth())
                OutlinedTextField(sections,{sections=it},enabled=idle,label={Text("Continue the document")},minLines=4,modifier=Modifier.fillMaxWidth())
                HorizontalDivider()
                Text("Revise a section",style=MaterialTheme.typography.titleMedium)
                Text("The whole chosen section must fit. Other sections stay byte-for-byte unless you select a later revision. Clear the revision fields to save the first draft.")
                OutlinedTextField(revise,{if(it.all(Char::isDigit)){revise=it;if(it.isBlank()){through="";carryToEnd=false}}},
                    enabled=idle,label={Text("Section number")},singleLine=true)
                OutlinedTextField(correction,{correction=it},enabled=idle,label={Text("What should change?")},modifier=Modifier.fillMaxWidth())
                if(permit==null){
                    OutlinedTextField(through,{if(it.all(Char::isDigit))through=it},enabled=idle&&revise.isNotBlank(),
                        label={Text("Carry into later sections through (optional)")},singleLine=true)
                    if(through.isNotBlank())Text("Writing will revisit the intervening sections using the actual revised passage. This is a new draft, not verified continuity.")
                }
                if(permit!=null&&allowCarry){
                    Text("Carry the change through the conclusion · at least two later sections")
                    Switch(checked=carryToEnd,onCheckedChange={carryToEnd=it},enabled=idle&&revise.isNotBlank())
                    if(carryToEnd)Text(NexusWritingConsequences.FORMAT+" The result still needs your review.")
                }
                if(status.isNotBlank())Text(status,color=MaterialTheme.colorScheme.primary)
                if(job!=null)TextButton(onClick={job?.cancel()}){Text("Stop and keep sections")}
                else Button(enabled=idle&&brief.isNotBlank()&&sections.isNotBlank(),onClick={
                    val signal=CancellationSignal()
                    val plan=NexusWritingSequence.Plan(brief.trim(),sections.lines().map(String::trim).filter(String::isNotEmpty),
                        if(revise.isBlank())null else revise.toIntOrNull()?:0,correction.trim(),
                        if(permit!=null&&allowCarry&&carryToEnd)sections.lineSequence().count{it.isNotBlank()}+1
                        else if(permit!=null||through.isBlank())null else through.toIntOrNull()?:0)
                    job=signal
                    scope.launch{
                        try{
                            status=withContext(Dispatchers.IO){
                                NexusWritingSequence.run(applicationContext,pin,project,plan,signal,permit){progress->
                                    scope.launch{if(job===signal)status=progress}
                                }
                            }
                        }catch(cancel:CancellationException){throw cancel}
                        catch(e:Exception){status=if(signal.isCanceled)"Stopped. Resume the same plan to reuse completed sections." else e.message?:"Could not complete the document."}
                        catch(_:LinkageError){status="The matching native Writing runtime is required."}
                        finally{job=null}
                    }
                }){Text("Write or resume")}
                TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusWritingSequenceActivity,"E07",project))}){
                    Text("Writing results and export")
                }
            }
        }
    }
}

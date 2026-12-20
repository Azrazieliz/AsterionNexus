package com.asterion.nexus

import android.content.Context
import android.content.Intent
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
import org.json.JSONObject

class NexusWritingSequenceActivity:ComponentActivity(){
    companion object{
        private const val PRIOR="nexus.local.writing.original"
        private const val SECTION="nexus.local.writing.section"

        internal fun revise(c:Context,item:NexusIntegratedResults.Saved,section:Int,signal:CancellationSignal):Intent{
            val project=checkNotNull(item.project)
            val pin=NexusControlAssetWork.general(c,"E07")
            checkRevision(c,item,pin,section,signal)
            return Intent(c,NexusWritingSequenceActivity::class.java).setData(NexusPrivateReviewSource.uri(c,pin))
                .putExtra("project",project).putExtra(PRIOR,NexusWritingSequence.Parent.from(item).json().toString())
                .putExtra(SECTION,section)
        }

        private fun checkRevision(c:Context,item:NexusIntegratedResults.Saved,pin:NexusPrivateReviewSource.Binding,
                                  section:Int,signal:CancellationSignal):String{
            require(pin.sha==item.producer&&pin.revision==item.revision&&pin.namespace==item.namespace)
            val selected=NexusCreativeMedia.examine(c,item,checkNotNull(item.project),signal).detail.getJSONObject("writing")
            require(section in 1..selected.getJSONArray("sections").length())
            return selected.getString("plan")
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}.getOrNull()
        if(pin==null||pin.profile!="E07"||pin.kind!="integrated"){finish();return}
        val project=intent.getStringExtra("project").orEmpty()
        if(intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)){
            if(intent.hasExtra(NexusMeasuredProduction.EXTRA)||intent.hasExtra(PRIOR)||intent.hasExtra(NexusControlAssetWork.EXTRA)){finish();return}
            setContent{NexusSkin{SignedDocument(pin,project)}}
        }else setContent{NexusSkin{ComposeDocument(pin,project)}}
    }
    @Composable private fun SignedDocument(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        var reload by remember(pin,project){mutableIntStateOf(0)}
        var options by remember(pin,project){mutableStateOf<NexusSignedTaskReader.Choices<NexusSignedWriting.Task>?>(null)}
        var chosen by remember(pin,project,reload){mutableStateOf<NexusSignedWriting.Task?>(null)}
        var saved by remember(pin,project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
        var status by remember(pin,project){mutableStateOf("")}
        var active by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
        DisposableEffect(pin,project){onDispose{active?.cancel()}}
        LaunchedEffect(pin,project,reload){
            val scan=CancellationSignal()
            options=null
            try{options=runInterruptible(Dispatchers.IO){NexusSignedWriting.choices(applicationContext,project,scan)}}
            catch(stop:CancellationException){throw stop}
            catch(_:Exception){status="Could not read the approved writing tasks."}
            catch(_:LinkageError){status="The admitted native runtime is not available."}
            finally{scan.cancel()}
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("‹  Workspace")}
            Text("Create writing",style=MaterialTheme.typography.headlineSmall)
            val listing=options
            if(listing==null&&status.isBlank())Text("Checking signed Knowledge…")
            else if(listing!=null && listing.tasks.isEmpty())Text("No signed E07 writing instruction was found. A source passage by itself is not a request.")
            if((listing?.unavailable?:0)>0)Text("Some retained files could not be used. No text source or instruction was substituted.")
            for(task in listing?.tasks.orEmpty()){
                val title=task.title+(task.correction?.let{" · Revise section "+it.section}.orEmpty())+" · "+task.pin.revision.take(10)
                OutlinedButton(enabled=active==null,onClick={chosen=task;saved=null;status=""}){
                    Text(if(chosen==task)"Selected: "+title else title)
                }
            }
            Button(enabled=chosen!=null && active==null,onClick={
                val selected=chosen?:return@Button
                if(active!=null)return@Button
                val signal=CancellationSignal();active=signal;saved=null;status="Writing…"
                scope.launch{
                    try{
                        val result=withContext(Dispatchers.IO){NexusSignedWriting.run(applicationContext,pin,project,selected,signal)}
                        signal.throwIfCanceled();saved=result;status="Document saved. Review the wording in the saved result."
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed sections are retained." else e.message?:"Could not create this document."}
                    catch(_:LinkageError){status="The admitted native runtime is not available."}
                    finally{if(active===signal)active=null}
                }
            }){Text("Run")}
            if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
            if(status.isNotBlank())Text(status)
            saved?.let{result->Button(onClick={startActivity(NexusExecutableResultsActivity.focus(
                this@NexusWritingSequenceActivity,NexusResultIndex.media(result)))}){Text("Open saved document")}}
            TextButton(enabled=active==null,onClick={status="";reload++}){Text("Refresh Knowledge")}
            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusWritingSequenceActivity,pin.profile,project))}){Text("Saved documents")}
        }
    }

    @Composable private fun ComposeDocument(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        val simpleTask=permit==null&&intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)
        var details by remember { mutableStateOf(false) }
        val showDetails=!simpleTask||details
        var brief by remember{mutableStateOf("")}
        var sections by remember{mutableStateOf("")}
        var revise by remember{mutableStateOf("")}
        var correction by remember{mutableStateOf("")}
        var through by remember{mutableStateOf("")}
        var earlier by remember{mutableStateOf("")}
        var parent by remember{mutableStateOf<NexusWritingSequence.Parent?>(null)}
        var exactPassage by remember{mutableStateOf<NexusWritingSequence.ExactPassage?>(null)}
        val selectedSection=exactPassage?.section
        var allowCarry by remember{mutableStateOf(false)}
        var allowRecall by remember{mutableStateOf(false)}
        var recall by remember{mutableStateOf(false)}
        var carryToEnd by remember{mutableStateOf(false)}
        var status by remember{mutableStateOf("")}
        var job by remember{mutableStateOf<CancellationSignal?>(null)}
        var ready by remember{mutableStateOf(false)}
        val idle=ready&&job==null
        DisposableEffect(Unit){onDispose{job?.cancel()}}
        suspend fun restore(key:String?,base:NexusWritingSequence.Parent?=null,target:Int?=null,requested:String?=null){
            ready=false
            var restored=false
            try{
                val last=withContext(Dispatchers.IO){
                    if(key==null)NexusWritingSequence.latest(applicationContext,pin,project)
                    else NexusWritingSequence.plan(applicationContext,pin,project,key)
                }
                require(last!=null||target==null)
                if(last!=null){
                    val selected=target?.let{NexusWritingSequence.ExactPassage(checkNotNull(base),last,it)}
                    brief=last.brief;sections=last.directions.joinToString("\n")
                    parent=base?:last.parent;exactPassage=selected
                    earlier=last.earlier.joinToString(", ")
                    recall=allowRecall&&NexusWritingContinuity.supports(last)
                    revise=if(base==null)last.section?.toString().orEmpty() else target?.toString().orEmpty()
                    correction=if(base==null)last.correction else requested.orEmpty()
                    through=if(permit==null&&base==null)last.through?.toString().orEmpty() else ""
                    carryToEnd=selected==null&&allowCarry&&last.through==last.directions.size+1&&
                        last.section!=null&&last.section<last.directions.size
                    status=if(key==null)"Last plan restored. Matching completed sections will be reused."
                        else "The exact previous document is selected. Review the proposed edit. Unselected passages will be copied from the earlier output."
                }
                restored=true
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){status=if(target==null)"The previous writing plan could not be verified."
                else "This document is not available for exact revision. Return to Results."}
            finally{ready=target==null||restored}
        }
        LaunchedEffect(pin.sha,project,permit){
            if(permit!=null)try{
                val permission=withContext(Dispatchers.IO){
                    checkNotNull(NexusMeasuredProduction.current(applicationContext,pin,permit))
                }
                allowCarry=permission.carriedWriting
                allowRecall=permission.earlierWriting
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){status="This reviewed route changed. Reopen Writing.";return@LaunchedEffect}
            if(intent.hasExtra(NexusControlAssetWork.EXTRA))ready=true
            else if(intent.hasExtra(PRIOR)&&permit==null){
                val checking=CancellationSignal()
                try{
                    val exact=JSONObject(requireNotNull(intent.getStringExtra(PRIOR)))
                    val ref=NexusWritingSequence.Parent.read(exact)
                    val target=intent.getIntExtra(SECTION,0)
                    val digest=runInterruptible(Dispatchers.IO){
                        val stub=NexusIntegratedResults.Saved(ref.id,"E07","","text/plain",ref.file,ref.bytes,ref.sha,0L)
                        val item=NexusIntegratedResults.resolve(applicationContext,NexusIntegratedResults.uri(applicationContext,stub)).first
                        require(NexusWritingSequence.Parent.from(item)==ref&&item.project==project&&item.producer==pin.sha)
                        require(NexusControlAssetWork.general(applicationContext,"E07")==pin)
                        checkRevision(applicationContext,item,pin,target,checking)
                    }
                    restore(digest,ref,target)
                }catch(cancel:CancellationException){throw cancel}
                catch(_:Exception){status="This document is not available for exact revision. Return to Results."}
                finally{checking.cancel()}
            }else restore(null)
        }
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)){
                TextButton(onClick={finish()}){Text("‹  Workspace")}
                Text(if(simpleTask)"Create writing" else "Write in sections",style=MaterialTheme.typography.headlineSmall)
                if(permit==null)NexusAssetBriefPanel(this@NexusWritingSequenceActivity,pin,idle,
                    useDirection=if(brief.isBlank())({text:String->brief=text})else null,
                    reviseWriting=if(brief.isBlank()&&sections.isBlank()&&revise.isBlank()&&correction.isBlank())
                        ({prior:NexusControlAssets.Selected,target:Int?,requested:String?->
                            scope.launch{
                                restore(prior.output.detail.getJSONObject("writing").getString("plan"),
                                    NexusWritingSequence.Parent.from(prior.saved),target,requested)
                            }
                            Unit
                        })else null)
                if(showDetails)Text("Writing · "+pin.revision.take(12)+" · "+if(project.isBlank())"Independent" else "Selected project",
                    style=MaterialTheme.typography.labelMedium)
                if(permit!=null)Text("Reviewed route · chronological reports only. Ask for one standalone A < B assertion per section, then first < last in the conclusion. Add at least two continuations. Revise a non-closing passage by inserting an event and retaining a specified phrase. Not a factual or literary judgement.")
                Text(if(simpleTask)"Describe the opening, then what should come next. Use a new line for each later part."
                    else "The brief produces section 1. Add one direction per line for later sections. Each uses the brief and excerpts from the opening and previous section. Only pinned Knowledge is used.")
                parent?.let{Text(if(showDetails)"Revising exact retained document · "+it.sha.take(16) else "Revising a saved document")}
                OutlinedTextField(brief,{brief=it},enabled=idle&&parent==null,
                    label={Text(if(simpleTask)"What should the opening say?" else "Opening brief")},minLines=2,modifier=Modifier.fillMaxWidth())
                OutlinedTextField(sections,{sections=it},enabled=idle&&parent==null,
                    label={Text(if(simpleTask)"What comes next?" else "Continue the document")},minLines=4,modifier=Modifier.fillMaxWidth())
                if(simpleTask)TextButton(onClick={details=!details},enabled=idle){
                    Text(if(details)"Hide revision options" else "Revision options")
                }
                val ordered=if(earlier.isBlank())emptyList()else earlier.split(',').mapNotNull{it.trim().toIntOrNull()}
                val validEarlier=earlier.isBlank()||ordered.size==earlier.split(',').size&&ordered==ordered.distinct().sorted()&&
                    ordered.all{it in 2 until sections.lineSequence().count{line->line.isNotBlank()}}
                if(showDetails&&permit==null&&selectedSection==null){
                    OutlinedTextField(earlier,{if(it.all{c->c.isDigit()||c==','||c==' '})earlier=it},
                        enabled=idle,label={Text("Earlier passages to remember, optional")},
                        isError=!validEarlier,supportingText={Text("Use ascending section numbers, such as 2, 4. A passage is used only when it is earlier than the previous section. The opening and previous passage are already included.")})
                }
                val continuations=sections.lineSequence().count{it.isNotBlank()}
                if(permit!=null&&allowRecall){
                    Text("Recall the third-to-last section in the conclusion · at least four sections, without an edit")
                    Switch(checked=recall,onCheckedChange={recall=it},
                        enabled=idle&&revise.isBlank()&&correction.isBlank()&&!carryToEnd)
                    if(recall)Text(if(continuations>=3)"The conclusion can use a verified excerpt of section "+(continuations-1)+". Ask for one line beginning with Recall: and the exact phrase. Check the returned wording."
                        else "Add enough continuations to separate the earlier passage from the opening and previous section.")
                }
                if(showDetails) {
                    HorizontalDivider()
                    Text("Revise a section",style=MaterialTheme.typography.titleMedium)
                    Text(if(selectedSection!=null)"Only section $selectedSection will change in the new draft. All other passages stay byte-for-byte."
                        else "The whole chosen section must fit. Other sections stay byte-for-byte unless you select a later revision. Clear the revision fields to save the first draft.")
                    OutlinedTextField(revise,{if(it.all(Char::isDigit)){revise=it;if(it.isBlank()){through="";carryToEnd=false}}},
                        enabled=idle&&!recall&&selectedSection==null,label={Text("Section number")},singleLine=true)
                    OutlinedTextField(correction,{correction=it},enabled=idle&&!recall,label={Text("What should change?")},modifier=Modifier.fillMaxWidth())
                    if(permit==null&&selectedSection==null){
                        OutlinedTextField(through,{if(it.all(Char::isDigit))through=it},enabled=idle&&revise.isNotBlank(),
                            label={Text("Carry into later sections through (optional)")},singleLine=true)
                        if(through.isNotBlank())Text("Writing will revisit the intervening sections using the actual revised passage. This is a new draft, not verified continuity.")
                    }
                    if(permit!=null&&allowCarry){
                        Text("Carry the change through the conclusion · at least two later sections")
                        Switch(checked=carryToEnd,onCheckedChange={carryToEnd=it},enabled=idle&&revise.isNotBlank())
                        if(carryToEnd)Text(NexusWritingConsequences.FORMAT+" The result still needs your review.")
                    }
                }
                if(status.isNotBlank())Text(status,color=MaterialTheme.colorScheme.primary)
                if(job!=null)TextButton(onClick={job?.cancel()}){Text("Stop and keep sections")}
                else Button(enabled=idle&&brief.isNotBlank()&&(sections.isNotBlank() || selectedSection==1 && parent!=null)&&(permit!=null||validEarlier)&&(!recall||continuations>=3)&&(parent==null||revise.isNotBlank()&&correction.isNotBlank()),onClick={
                    val signal=CancellationSignal()
                    val plan=exactPassage?.revision(correction.trim())?:
                        NexusWritingSequence.Plan(brief.trim(),sections.lines().map(String::trim).filter(String::isNotEmpty),
                            if(revise.isBlank())null else revise.toIntOrNull()?:0,correction.trim(),
                            if(permit!=null&&allowCarry&&carryToEnd)sections.lineSequence().count{it.isNotBlank()}+1
                            else if(permit!=null||through.isBlank())null else through.toIntOrNull()?:0,parent,
                            if(permit==null)ordered else if(allowRecall&&recall)listOf(continuations-1) else emptyList())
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
                }){Text(if(!simpleTask)"Write or resume" else if(revise.isNotBlank())"Resume revision" else "Create writing")}
                TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusWritingSequenceActivity,"E07",project))}){
                    Text("Writing results and export")
                }
            }
        }
    }
}

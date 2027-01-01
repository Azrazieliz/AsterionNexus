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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

class NexusWritingSequenceActivity:ComponentActivity(){
    companion object{
        private const val PRIOR="nexus.local.writing.original"
        private const val SECTION="nexus.local.writing.section"

        internal fun revise(c:Context,item:NexusIntegratedResults.Saved,section:Int,signal:CancellationSignal):Intent{
            val project=item.project.orEmpty()
            val pin=exactProducer(c,item,signal)
            checkRevision(c,item,pin,section,signal)
            return Intent(c,NexusWritingSequenceActivity::class.java).setData(NexusPrivateReviewSource.uri(c,pin))
                .putExtra("project",project).putExtra(PRIOR,NexusWritingSequence.Parent.from(item).json().toString())
                .putExtra(SECTION,section)
        }

        /** A local revision belongs to its actual historical producer,
         * never to a different currently selected or measured-only edition. */
        private fun exactProducer(c:Context,item:NexusIntegratedResults.Saved,signal:CancellationSignal):NexusPrivateReviewSource.Binding {
            require(item.profile=="E07"&&NexusCorpusProtocol.sha.matches(item.producer))
            signal.throwIfCanceled()
            val exact=NexusIntegratedExecutables.retainedBinding(c,"E07",item.producer)
            require(exact.sha==item.producer&&exact.revision==item.revision&&exact.namespace==item.namespace)
            require(!NexusIntegratedExecutables.retained(c,exact).candidate)
            require(NexusMeasuredProduction.current(c,exact,null)==null)
            NexusIntegratedExecutables.file(c,exact,signal)
            return exact
        }

        private fun checkRevision(c:Context,item:NexusIntegratedResults.Saved,pin:NexusPrivateReviewSource.Binding,
                                  section:Int,signal:CancellationSignal):String{
            require(pin.sha==item.producer&&pin.revision==item.revision&&pin.namespace==item.namespace)
            val selected=NexusCreativeMedia.examine(c,item,item.project.orEmpty(),signal).detail.getJSONObject("writing")
            require(section in 1..selected.getJSONArray("sections").length())
            return selected.getString("plan")
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}.getOrNull()
        if(pin==null||pin.profile!="E07"||pin.kind!="integrated"){finish();return}
        val project=intent.getStringExtra("project").orEmpty()
        val ordinary=intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)
        if(ordinary&&(intent.hasExtra(NexusMeasuredProduction.EXTRA)||intent.hasExtra(PRIOR)||intent.hasExtra(NexusControlAssetWork.EXTRA))){
            finish();return
        }
        setContent{NexusSkin{
            if(ordinary){
                NexusWritingStudio(this@NexusWritingSequenceActivity,pin,project){}
            }else ComposeDocument(pin,project)
        }}
    }
    @Composable private fun ComposeDocument(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        val simpleTask=false // Ordinary tasks never enter the editor.
        var details by remember { mutableStateOf(false) }
        val showDetails=!simpleTask||details
        var brief by remember{mutableStateOf("")}
        var sections by remember{mutableStateOf("")}
        var revise by remember{mutableStateOf("")}
        var correction by rememberSaveable{mutableStateOf("")}
        var through by remember{mutableStateOf("")}
        var earlier by remember{mutableStateOf("")}
        var parent by remember{mutableStateOf<NexusWritingSequence.Parent?>(null)}
        var exactPassage by remember{mutableStateOf<NexusWritingSequence.ExactPassage?>(null)}
        var propagateCreative by rememberSaveable{mutableStateOf(false)}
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
                    if(base==null)correction=last.correction else if(correction.isBlank())correction=requested.orEmpty()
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
                        require(NexusWritingSequence.Parent.from(item)==ref&&item.project.orEmpty()==project&&item.producer==pin.sha)
                        require(exactProducer(applicationContext,item,checking)==pin)
                        checkRevision(applicationContext,item,pin,target,checking)
                    }
                    restore(digest,ref,target)
                }catch(cancel:CancellationException){throw cancel}
                catch(_:Exception){status="This exact manuscript or its producing revision is unavailable. No substitute was opened."}
                finally{checking.cancel()}
            }else restore(null)
        }
        if(intent.hasExtra(PRIOR)&&permit==null){
            // Exact local revisions are contextual editing material, never
            // an ordinary prompt or another generic writing workspace.
            var delivered by remember{mutableStateOf<NexusRegistry.Item?>(null)}
            Surface(Modifier.fillMaxSize(),color=NexusVisual.canvas){
                Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(20.dp)){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        Text("Revise passage",style=MaterialTheme.typography.headlineSmall,color=NexusVisual.text)
                        AstraPlainAction("Close",job==null){finish()}
                    }
                    val chosen=exactPassage
                    if(chosen!=null){
                        Text("Passage "+chosen.section,color=NexusVisual.accent,style=MaterialTheme.typography.titleMedium)
                        Text("The exact original is retained. Other passages remain unchanged unless you request continuity repair.",
                            Modifier.padding(vertical=12.dp),color=NexusVisual.muted)
                        androidx.compose.foundation.text.BasicTextField(correction,{correction=it},enabled=idle,
                            modifier=Modifier.fillMaxWidth().padding(vertical=16.dp),
                            textStyle=MaterialTheme.typography.bodyLarge.copy(color=NexusVisual.text),
                            cursorBrush=androidx.compose.ui.graphics.SolidColor(NexusVisual.accent),
                            decorationBox={inner->Box(Modifier.fillMaxWidth()){if(correction.isBlank())Text("Requested change to this passage",color=NexusVisual.muted);inner()}})
                        if(chosen.canCarry)AstraPlainAction(if(propagateCreative)"Check downstream consequences · On" else "Check downstream consequences",idle){
                            propagateCreative=!propagateCreative
                        }
                        if(job!=null)AstraPlainAction("Pause"){job?.cancel()}
                        else AstraPlainAction("Revise  →",idle&&correction.isNotBlank(),true){
                            val signal=CancellationSignal();job=signal
                            val plan=chosen.revision(correction.trim(),propagateCreative)
                            scope.launch{
                                try{
                                    status=withContext(Dispatchers.IO){
                                        if(plan.creative==null)NexusWritingSequence.run(applicationContext,pin,project,plan,signal){step->
                                            scope.launch{if(job===signal)status=step}
                                        }else{
                                            val result=NexusWritingSequence.runOriginal(applicationContext,pin,project,plan,signal){step->
                                                scope.launch{if(job===signal)status=step}
                                            }
                                            val saved=NexusAstraWritingPlanning.saved(applicationContext,pin,result,signal)
                                            if(!result.getBoolean("complete"))"The revised draft is retained but incomplete."
                                            else {
                                                val item=NexusWritingLibrary.publish(applicationContext,NexusWritingLibrary.Pending(saved.id,saved.sha),signal)
                                                withContext(Dispatchers.Main){delivered=item}
                                                if(item!=null)"Revised work ready in Gallery." else "Revision saved; publication is pending."
                                            }
                                        }
                                    }
                                }catch(e:CancellationException){signal.cancel();throw e}
                                catch(e:Exception){status=if(signal.isCanceled)"Paused. The previous revision is retained." else e.message?:"Revision could not complete."}
                                finally{if(job===signal)job=null}
                            }
                        }
                    }
                    if(status.isNotBlank())Text(status,Modifier.padding(vertical=12.dp),color=NexusVisual.muted)
                    delivered?.let{item->AstraPlainAction("Open in Gallery",true,true){
                        NexusFileOpen.open(this@NexusWritingSequenceActivity,NexusLibraryProvider.uriForItem(applicationContext,item),item.mime,item.displayName)
                    }}
                }
            }
            return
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
                    Text(if(selectedSection!=null)if(propagateCreative)"Revise section $selectedSection and check later passages against the change. Unresolved passages remain intact." else "Only section $selectedSection will change in the new draft. All other passages stay byte-for-byte."
                        else "The whole chosen section must fit. Other sections stay byte-for-byte unless you select a later revision. Clear the revision fields to save the first draft.")
                    OutlinedTextField(revise,{if(it.all(Char::isDigit)){revise=it;if(it.isBlank()){through="";carryToEnd=false}}},
                        enabled=idle&&!recall&&selectedSection==null,label={Text("Section number")},singleLine=true)
                    OutlinedTextField(correction,{correction=it},enabled=idle&&!recall,label={Text("What should change?")},modifier=Modifier.fillMaxWidth())
                    if(exactPassage?.canCarry==true){
                        Row{Checkbox(checked=propagateCreative,onCheckedChange={propagateCreative=it},enabled=idle);Text("Check downstream consequences; preserve unaffected passages.")}
                    }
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
                else Button(enabled=idle&&brief.isNotBlank()&&(sections.isNotBlank()||exactPassage!=null)&&(permit!=null||validEarlier)&&(!recall||continuations>=3)&&(parent==null||revise.isNotBlank()&&correction.isNotBlank()),onClick={
                    val signal=CancellationSignal()
                    val plan=exactPassage?.revision(correction.trim(),propagateCreative)?:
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

package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** Ordinary cloud Library resume, not a second training engine. This screen
 * never uses a browser connection to create or repair teaching authority. */
@Composable
internal fun NexusLibraryNativeTrainingChoice(host:Activity,account:String,onClose:()->Unit){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    var closed by remember(host,account){mutableStateOf(false)}
    var epoch by remember(host,account){mutableIntStateOf(0)}
    var problem by remember(host,account){mutableStateOf("")}
    var reviews by remember(host,account){mutableStateOf<List<NexusLibraryNativeTraining.Review>?>(null)}
    var saved by remember(host,account){mutableStateOf<List<NexusLibraryNativeTraining.SavedRun>>(emptyList())}
    var preparation by remember(host,account){mutableStateOf<NexusLibraryNativeTraining.Preparation?>(null)}
    var preparing by remember(host,account){mutableStateOf<Job?>(null)}
    var preparedNote by remember(host,account){mutableStateOf("")}
    var picked by remember(host,account){mutableStateOf<NexusLibraryNativeTraining.Review?>(null)}
    var pending by remember(host,account){mutableStateOf<CancellationSignal?>(null)}
    fun active()=!closed&&!host.isFinishing&&!host.isDestroyed&&
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    fun close(){
        if(closed)return
        closed=true
        pending?.cancel()
        preparing?.cancel()
        onClose()
    }
    DisposableEffect(host,account,lifecycle){
        val watch=LifecycleEventObserver{_,event->
            when(event){
                Lifecycle.Event.ON_STOP->{pending?.cancel();preparing?.cancel();preparation=null;picked=null;reviews=null;saved=emptyList()}
                Lifecycle.Event.ON_RESUME->epoch++
                else->Unit
            }
        }
        lifecycle.addObserver(watch)
        onDispose{
            closed=true
            pending?.cancel()
            preparing?.cancel()
            lifecycle.removeObserver(watch)
        }
    }
    LaunchedEffect(host,account,epoch){
        if(!active())return@LaunchedEffect
        val read=CancellationSignal()
        try{
            problem=""
            preparation=null
            saved=emptyList()
            val ready=runInterruptible(Dispatchers.IO){NexusLibraryNativeTraining.available(host.applicationContext,account,read)}
            if(active()){
                reviews=ready.choices
                saved=ready.saved
                preparation=ready.preparation
                problem=when(ready.missing){
                    NexusLibraryNativeTraining.Missing.ACCOUNT->"The exact saved TeraBox account is unavailable. Reopen that account in Library; another account cannot be used."
                    NexusLibraryNativeTraining.Missing.CATALOGUE->"No verified, completed catalogue for this TeraBox connection is available. The saved source inventory must finish or be recovered first."
                    NexusLibraryNativeTraining.Missing.RETAINED_REVIEW->"The saved training is still here. Review what’s missing before continuing."
                    NexusLibraryNativeTraining.Missing.REVIEWABLE_GRANT->"No paused or interrupted training request was verified for this account and catalogue. Starting a new run requires a live owner grant for the exact originals and separate evaluation populations. Library browsing permission is not a training grant."
                    null->""
                }
            }
        }catch(e:CancellationException){throw e}
        catch(_:OperationCanceledException){if(active())reviews=emptyList()}
        catch(_:Exception){if(active()){reviews=emptyList();problem="Couldn’t read this Library’s saved training."}}
        finally{read.cancel()}
    }
    fun prepare(shown:NexusLibraryNativeTraining.Preparation){
        if(!active()||pending!=null||preparing!=null||preparation!==shown)return
        preparedNote=""
        preparing=scope.launch{
            try{
                val message=runInterruptible(Dispatchers.IO){
                    NexusLibraryNativeTraining.prepare(host.applicationContext,shown)
                }
                if(active()){preparedNote=message;epoch++}
            }catch(e:CancellationException){throw e}
            catch(_:OperationCanceledException){/* Existing durable metadata cursor is kept. */}
            catch(_:Exception){if(active()){
                preparedNote="Couldn’t continue that exact catalogue. No other Library was selected."
                epoch++
            }}
            finally{preparing=null}
        }
    }
    fun resume(review:NexusLibraryNativeTraining.Review){
        if(!active()||pending!=null||picked!==review||reviews?.any{it===review}!=true)return
        val signal=CancellationSignal()
        pending=signal
        scope.launch{
            try{
                withContext(Dispatchers.IO){NexusNativeAcquisitionJobs.resumeFromCloudLibrary(host.applicationContext,review,signal)}
                if(active()&&pending===signal){
                    host.startActivity(Intent(host,NexusNativeAcquisitionActivity::class.java)
                        .putExtra(NexusNativeAcquisitionActivity.EXTRA_FOCUS_JOB,review.job.id))
                    close()
                }
            }catch(e:CancellationException){throw e}
            catch(_:OperationCanceledException){/* Foreground review was cancelled; no retargeting. */}
            catch(_:Exception){
                if(active()&&pending===signal){
                    picked=null
                    problem="Couldn’t continue the reviewed training. Reopen Train or check saved work."
                }
            }finally{if(pending===signal)pending=null}
        }
    }
    fun openSaved(entry:NexusLibraryNativeTraining.SavedRun){
        if(!active()||pending!=null||preparing!=null||saved.none{it===entry})return
        val signal=CancellationSignal()
        pending=signal
        scope.launch{
            try{
                val id=withContext(Dispatchers.IO){
                    NexusLibraryNativeTraining.requireSavedCurrent(host.applicationContext,entry,signal)
                }
                if(active()&&pending===signal&&saved.any{it===entry}){
                    host.startActivity(Intent(host,NexusNativeAcquisitionActivity::class.java)
                        .putExtra(NexusNativeAcquisitionActivity.EXTRA_FOCUS_JOB,id))
                    close()
                }
            }catch(e:CancellationException){throw e}
            catch(_:OperationCanceledException){/* The exact progress view was dismissed. */}
            catch(_:Exception){if(active()&&pending===signal)problem="Couldn’t open this exact run. Check Train again."}
            finally{if(pending===signal)pending=null}
        }
    }
    val confirmation=picked
    AlertDialog(
        onDismissRequest={if(pending==null){if(confirmation!=null)picked=null else close()}},
        title={Text(if(confirmation==null)"Train from TeraBox" else if(confirmation.job.start)"Retry the approved start?" else "Continue this training?")},
        text={
            if(confirmation!=null){
                Text((if(confirmation.job.start)"Reopen the approved start for " else "Continue ")+confirmation.job.name+" with the same "+confirmation.originals+
                    " verified originals. "+(if(confirmation.retained)"This is its previously approved catalogue, not the current Library view. " else "")+
                    "The existing approval and independent review requirements stay in place.")
            }else Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Continue an existing authorized run for this Library. Reviewing this list does not read or train on any originals.")
                if(problem.isNotBlank())Text(problem)
                if(preparedNote.isNotBlank())Text(preparedNote)
                preparation?.let{shown->
                    Text("Preparing the catalogue reads names and file details only. It does not start training.")
                    OutlinedButton(enabled=preparing==null,onClick={prepare(shown)}){
                        Text(if(preparing==null)"Prepare catalogue" else "Preparing catalogue…")
                    }
                }
                val entries=reviews
                when {
                    entries==null -> Text("Checking saved training…")
                    entries.isEmpty() && saved.isEmpty() && problem.isEmpty() -> Text("No existing authorized training run matches this Cloud Library catalogue.")
                    (entries.isNotEmpty()||saved.isNotEmpty()) -> LazyColumn(verticalArrangement=Arrangement.spacedBy(6.dp)){
                        items(entries,key={it.job.id}){entry->
                            OutlinedButton(onClick={if(active()&&pending==null)picked=entry},
                                modifier=Modifier.fillMaxWidth()){
                                Text(entry.job.name+" · "+entry.originals+" verified originals"+if(entry.retained)" · saved catalogue" else "")
                            }
                        }
                        items(saved,key={it.job.id}){entry->
                            Column{
                                Text(entry.job.name+" · "+when(entry.blocker){
                                    NexusLibraryNativeTraining.Blocker.ORIGINAL_CONNECTION->"The original TeraBox connection needs review."
                                    NexusLibraryNativeTraining.Blocker.TEACHING_APPROVAL->"The saved teaching approval needs review."
                                    NexusLibraryNativeTraining.Blocker.ORIGINAL_CATALOGUE->"The approved catalogue can’t be reopened."
                                    NexusLibraryNativeTraining.Blocker.INDEPENDENT_REVIEW->"The separate evaluation sources need review."
                                    NexusLibraryNativeTraining.Blocker.DOCUMENT_ACCESS->"The saved training documents or review need attention."
                                })
                                TextButton(enabled=pending==null&&preparing==null,onClick={openSaved(entry)}){
                                    Text("Open saved progress")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton={
            if(confirmation!=null)TextButton(onClick={resume(confirmation)},enabled=pending==null){Text(if(confirmation.job.start)"Retry approved start" else "Continue training")}
            else if(problem.isNotBlank())TextButton(enabled=preparing==null,onClick={epoch++;reviews=null;saved=emptyList()}){Text("Check again")}
        },
        dismissButton={TextButton(enabled=pending==null,onClick={if(confirmation==null)close() else picked=null}){Text("Cancel")}}
    )
}

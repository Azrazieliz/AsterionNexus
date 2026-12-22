package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ailm.android.runtime.NexusMetadataRead
import com.openlocal.office.core.FgTeraboxClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** Ordinary cloud Library review and start/resume, not a second training engine. This screen
 * never uses a browser connection to create or repair teaching authority. */
@Composable
internal fun NexusLibraryNativeTrainingChoice(host:Activity,account:String,onClose:()->Unit){
    NexusLibraryNativeTrainingSelection(host,account,null,onClose)
}

@Composable
internal fun NexusLibraryNativeTrainingChoice(host:Activity,account:String,profile:String,onClose:()->Unit){
    require(NexusExecutableTraining.supports(profile))
    NexusLibraryNativeTrainingSelection(host,account,profile,onClose)
}

@Composable
private fun NexusLibraryNativeTrainingSelection(host:Activity,account:String,profile:String?,onClose:()->Unit){
    var selected by rememberSaveable(account,profile){mutableStateOf("")}
    val title=NexusExecutableTraining.title(profile)
    key(profile){
        when{
            // A caller already viewing an exact account cannot silently retarget it.
            account.isNotBlank()->NexusLibraryNativeTrainingReview(host,account,onClose,profile=profile)
            selected.isNotBlank()->NexusLibraryNativeTrainingReview(host,selected,onClose,onBackToAccounts={selected=""},profile=profile)
            else->NexusTrainingAccountChoice(host,title,onClose){selected=it}
        }
    }
}

@Composable
private fun NexusTrainingAccountChoice(host:Activity,title:String,onClose:()->Unit,onAccount:(String)->Unit){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var epoch by remember(host,lifecycle){mutableIntStateOf(0)}
    var accounts by remember(host,lifecycle){mutableStateOf<List<FgTeraboxClient.Account>?>(null)}
    var failed by remember(host,lifecycle){mutableStateOf(false)}
    var finished by remember(host,lifecycle){mutableStateOf(false)}
    fun active()=!finished&&!host.isFinishing&&!host.isDestroyed&&
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    DisposableEffect(host,lifecycle){
        val observer=LifecycleEventObserver{_,event->
            when(event){
                Lifecycle.Event.ON_PAUSE->{accounts=null;failed=false}
                Lifecycle.Event.ON_RESUME->epoch++
                else->Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose{finished=true;lifecycle.removeObserver(observer)}
    }
    LaunchedEffect(host,lifecycle,epoch){
        if(!active())return@LaunchedEffect
        val shownEpoch=epoch
        try{
            val entries=NexusMetadataRead.read{
                val app=host.applicationContext
                val directory=FgTeraboxClient.accounts(app)
                val readable=FgTeraboxClient.independentlyReadableScopes(app)
                // Use only exact readable scopes, not a primary/default account. An
                // incomplete neighbour does not hide an independently readable slot.
                directory.groupBy{it.scope}.values.mapNotNull{it.singleOrNull()}
                    .filter{it.scope in readable&&NexusCorpusProtocol.uuid.matches(it.scope)}
            }
            if(active()&&epoch==shownEpoch)accounts=entries
        }catch(e:CancellationException){throw e}
        catch(_:Exception){if(active()&&epoch==shownEpoch)failed=true}
    }
    fun close(){if(!finished){finished=true;onClose()}}
    AlertDialog(
        onDismissRequest=::close,
        title={Text(title)},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Choose the TeraBox account containing your originals. You can prepare its catalogue or open approved training for that account.")
                val shown=accounts
                when{
                    failed->Text("Couldn’t read your saved TeraBox connections. Check the accounts in Library or try again.")
                    shown==null->Text("Checking saved TeraBox connections…")
                    shown.isEmpty()->Text("No readable TeraBox connection is saved. Open or reconnect the original account in Library.")
                    else->LazyColumn(Modifier.heightIn(max=300.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        items(shown,key={it.scope}){entry->
                            val label=entry.label.trim()
                            OutlinedButton(modifier=Modifier.fillMaxWidth(),enabled=!finished,onClick={
                                if(active()&&accounts===shown){finished=true;onAccount(entry.scope)}
                            }){
                                Text(if(shown.count{it.label.trim()==label}>1)label+" · "+entry.scope.takeLast(8) else label)
                            }
                        }
                    }
                }
            }
        },
        confirmButton={if(failed)TextButton(onClick={failed=false;epoch++}){Text("Try again")}},
        dismissButton={TextButton(onClick=::close){Text("Cancel")}}
    )
}

@Composable
private fun NexusLibraryNativeTrainingReview(
    host:Activity,account:String,onClose:()->Unit,onBackToAccounts:(()->Unit)?=null,profile:String?=null
){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    var closed by remember(host,account){mutableStateOf(false)}
    var epoch by remember(host,account){mutableIntStateOf(0)}
    var problem by remember(host,account){mutableStateOf("")}
    var reviews by remember(host,account){mutableStateOf<List<NexusLibraryNativeTraining.Review>?>(null)}
    var saved by remember(host,account){mutableStateOf<List<NexusLibraryNativeTraining.SavedRun>>(emptyList())}
    var started by remember(host,account){mutableStateOf<List<NexusLibraryNativeTraining.StartedRun>>(emptyList())}
    var prepared by remember(host,account){mutableStateOf<List<NexusLibraryPreparedTraining.Choice>>(emptyList())}
    var preparedNeedsReview by remember(host,account){mutableStateOf(false)}
    var pickedPrepared by remember(host,account){mutableStateOf<NexusLibraryPreparedTraining.Choice?>(null)}
    var preparation by remember(host,account){mutableStateOf<NexusLibraryNativeTraining.Preparation?>(null)}
    var preparing by remember(host,account){mutableStateOf<Job?>(null)}
    var preparedNote by remember(host,account){mutableStateOf("")}
    var picked by remember(host,account){mutableStateOf<NexusLibraryNativeTraining.Review?>(null)}
    var pending by remember(host,account){mutableStateOf<CancellationSignal?>(null)}
    fun active()=!closed&&!host.isFinishing&&!host.isDestroyed&&
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    fun openExactProgress(id:String){
        host.startActivity(Intent(host,NexusNativeAcquisitionActivity::class.java)
            .putExtra(NexusNativeAcquisitionActivity.EXTRA_FOCUS_JOB,id)
            .putExtra(NexusNativeAcquisitionActivity.EXTRA_LIBRARY_TRAINING_PROGRESS,true))
    }
    fun close(notify:()->Unit=onClose){
        if(closed)return
        closed=true
        pending?.cancel()
        preparing?.cancel()
        notify()
    }
    DisposableEffect(host,account,lifecycle){
        val watch=LifecycleEventObserver{_,event->
            when(event){
                Lifecycle.Event.ON_PAUSE->{
                    pending?.cancel();preparing?.cancel();preparation=null;picked=null;pickedPrepared=null
                    reviews=null;saved=emptyList();started=emptyList();prepared=emptyList();preparedNeedsReview=false
                }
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
        val shownEpoch=epoch
        try{
            problem=""
            preparation=null
            saved=emptyList()
            started=emptyList()
            prepared=emptyList()
            preparedNeedsReview=false
            val ready=runInterruptible(Dispatchers.IO){NexusLibraryNativeTraining.available(host.applicationContext,account,read,profile)}
            if(active()&&epoch==shownEpoch){
                reviews=ready.choices
                saved=ready.saved
                started=ready.started
                prepared=ready.prepared
                preparedNeedsReview=ready.preparedNeedsReview
                preparation=ready.preparation
                problem=when(ready.missing){
                    NexusLibraryNativeTraining.Missing.ACCOUNT->"The exact saved TeraBox account is unavailable. Reopen that account in Library; another account cannot be used."
                    NexusLibraryNativeTraining.Missing.CATALOGUE->if(ready.preparation?.target?.state=="READY")
                        "This account has a saved browsing index, but no completed training catalogue. Recover it here without changing your index."
                        else "This account’s training catalogue is not ready. Training has not started."
                    NexusLibraryNativeTraining.Missing.RETAINED_REVIEW->"Saved training is still here. Open its progress to see what’s needed before it can continue."
                    NexusLibraryNativeTraining.Missing.REVIEWABLE_GRANT->if(profile==null)
                        "Catalogue ready. No owner-approved training setup matches this exact catalogue. Browsing access does not authorize training."
                        else "No approved TeraBox training scope for ${NexusInitialBaselines.profiles.getValue(profile)} in this account. Browsing and generation Knowledge do not authorize training. Nothing was started."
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
        val shownEpoch=epoch
        preparing=scope.launch{
            try{
                val message=runInterruptible(Dispatchers.IO){
                    NexusLibraryNativeTraining.prepare(host.applicationContext,shown)
                }
                if(active()&&epoch==shownEpoch&&preparation===shown){preparedNote=message;epoch++}
            }catch(e:CancellationException){throw e}
            catch(_:OperationCanceledException){/* Existing durable metadata cursor is kept. */}
            catch(_:Exception){if(active()&&epoch==shownEpoch&&preparation===shown){
                preparedNote="Couldn’t prepare this account’s catalogue. Check the same TeraBox connection and try again."
                epoch++
            }}
            finally{preparing=null}
        }
    }
    fun resume(review:NexusLibraryNativeTraining.Review){
        if(!active()||pending!=null||preparing!=null||picked!==review||reviews?.any{it===review}!=true||
            !NexusExecutableTraining.matches(profile,review.job.derivative))return
        val signal=CancellationSignal()
        pending=signal
        scope.launch{
            try{
                withContext(Dispatchers.IO){NexusNativeAcquisitionJobs.resumeFromCloudLibrary(host.applicationContext,review,signal)}
                if(active()&&pending===signal){
                    openExactProgress(review.job.id)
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
    fun startPrepared(shown:NexusLibraryPreparedTraining.Choice){
        if(!active()||pending!=null||preparing!=null||pickedPrepared!==shown||prepared.none{it===shown}||
            !NexusExecutableTraining.matches(profile,shown.derivative))return
        val signal=CancellationSignal()
        val shownEpoch=epoch
        pending=signal
        scope.launch{
            try{
                val id=withContext(Dispatchers.IO){
                    NexusLibraryPreparedTraining.dispatch(host.applicationContext,shown,signal)
                }
                if(active()&&pending===signal&&epoch==shownEpoch&&pickedPrepared===shown){
                    openExactProgress(id)
                    close()
                }
            }catch(e:CancellationException){throw e}
            catch(_:OperationCanceledException){/* Foreground confirmation was revoked. */}
            catch(_:Exception){if(active()&&pending===signal&&epoch==shownEpoch){
                pickedPrepared=null
                problem="This prepared setup could not start. Check its exact approval and Library catalogue, or open saved work if already started."
            }}finally{if(pending===signal)pending=null}
        }
    }
    fun openRecorded(stillShown:()->Boolean,verify:(CancellationSignal)->String){
        if(!active()||pending!=null||preparing!=null||!stillShown())return
        val signal=CancellationSignal()
        pending=signal
        scope.launch{
            try{
                val id=withContext(Dispatchers.IO){verify(signal)}
                if(active()&&pending===signal&&stillShown()){
                    openExactProgress(id)
                    close()
                }
            }catch(e:CancellationException){throw e}
            catch(_:OperationCanceledException){/* The exact progress view was dismissed. */}
            catch(_:Exception){if(active()&&pending===signal)problem="Couldn’t open this exact run. Check Train again."}
            finally{if(pending===signal)pending=null}
        }
    }
    fun openSaved(entry:NexusLibraryNativeTraining.SavedRun)=
        openRecorded({saved.any{it===entry}}){signal->
            NexusLibraryNativeTraining.requireSavedCurrent(host.applicationContext,entry,signal)
        }
    fun openStarted(entry:NexusLibraryNativeTraining.StartedRun)=
        openRecorded({started.any{it===entry}}){signal->
            NexusLibraryNativeTraining.requireStartedCurrent(host.applicationContext,entry,signal)
        }
    val confirmation=picked
    val start=pickedPrepared
    fun dismissReview(){
        if(start!=null)pickedPrepared=null else if(confirmation!=null)picked=null
        else close(onBackToAccounts?:onClose)
    }
    AlertDialog(
        onDismissRequest={if(pending==null)dismissReview()},
        title={Text(when{
            start!=null->"Start this prepared training?"
            confirmation==null->NexusExecutableTraining.title(profile)
            confirmation.job.start->"Retry the approved start?"
            else->"Continue this training?"
        })},
        text={
            if(start!=null){
                Text("Train "+start.name+" on "+start.originals+" verified originals. Separate review uses "+
                    start.roster.development+" development and "+start.roster.sealed+
                    " held-out entries. Training runs on this phone; no result is published automatically.")
            }else if(confirmation!=null){
                Text((if(confirmation.job.start)"Reopen the approved start for " else "Continue ")+confirmation.job.name+" with the same "+confirmation.originals+
                    " verified originals. "+(if(confirmation.retained)"This is its previously approved catalogue, not the current Library view. " else "")+
                    "The existing approval and independent review requirements stay in place.")
            }else Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(if(profile==null)"Prepare this account’s catalogue, or open training already approved for this account."
                    else "Choose training already approved for this executable in this TeraBox account.")
                if(problem.isNotBlank())Text(problem)
                if(preparedNeedsReview)
                    Text("A saved setup no longer matches this catalogue or its recorded access. The setup was kept and nothing was started.")
                if(preparedNote.isNotBlank())Text(preparedNote)
                if(preparation!=null)
                    Text("Catalogue preparation saves names and file details only. It does not download originals or start training.")
                val entries=reviews
                when {
                    entries==null -> Text("Checking saved training…")
                    entries.isEmpty() && saved.isEmpty() && prepared.isEmpty() && started.isEmpty() && problem.isEmpty() -> Text("No authorized training matches this Library catalogue.")
                    (entries.isNotEmpty()||saved.isNotEmpty()||prepared.isNotEmpty()||started.isNotEmpty()) -> LazyColumn(verticalArrangement=Arrangement.spacedBy(6.dp)){
                        items(started,key={"run/"+it.id}){entry->
                            val label=when(entry.state){
                                "queued"->"Queued"
                                "running"->"In progress"
                                else->"Saved outcome"
                            }
                            OutlinedButton(enabled=pending==null&&preparing==null,modifier=Modifier.fillMaxWidth(),
                                onClick={openStarted(entry)}){
                                Text("Open "+entry.title+" · "+label)
                            }
                        }
                        items(prepared,key={"prepared/"+it.id}){entry->
                            OutlinedButton(enabled=pending==null&&preparing==null,modifier=Modifier.fillMaxWidth(),
                                onClick={if(active()&&prepared.any{it===entry})pickedPrepared=entry}){
                                Text("Review "+entry.name+" · "+entry.originals+" verified originals")
                            }
                        }
                        items(entries,key={it.job.id}){entry->
                            OutlinedButton(enabled=pending==null&&preparing==null,onClick={if(active()&&pending==null&&preparing==null)picked=entry},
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
            if(start!=null)TextButton(onClick={startPrepared(start)},enabled=pending==null){Text("Start training")}
            else if(confirmation!=null)TextButton(onClick={resume(confirmation)},enabled=pending==null){Text(if(confirmation.job.start)"Retry approved start" else "Continue training")}
            else if(preparation!=null){
                val shown=checkNotNull(preparation)
                TextButton(enabled=pending==null&&preparing==null,onClick={prepare(shown)}){
                    Text(if(preparing!=null)"Preparing catalogue…" else shown.label)
                }
            }else if(problem.isNotBlank()||preparedNeedsReview)TextButton(enabled=pending==null&&preparing==null,onClick={
                epoch++;reviews=null;saved=emptyList();started=emptyList();prepared=emptyList();preparedNeedsReview=false
            }){Text("Check again")}
        },
        dismissButton={TextButton(enabled=pending==null,onClick=::dismissReview){
            Text(if(start==null&&confirmation==null&&onBackToAccounts!=null)"Accounts" else "Cancel")
        }}
    )
}

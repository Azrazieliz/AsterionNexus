package com.asterion.nexus

import android.app.Activity
import android.os.CancellationSignal
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.azrael.pixivdumpsync.AppPower
import com.azrael.pixivdumpsync.DownloadLiveRate
import com.azrael.pixivdumpsync.NduCloudQueue
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NduUploadWireMeter
import com.azrael.pixivdumpsync.UnifiedDownloadsUi
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

private data class SavingWindow(
    val page:NduCloudQueue.PublicationPage,
    val visible:List<Pair<NduCloudQueue.NexusPublication,UnifiedDownloadsUi.NexusQueueEntry>> = emptyList(),
    val positions:Map<Long,NduCloudQueue.TransferPosition> = emptyMap(),
    val automatic:Boolean?=null,
    val powered:Boolean?=null,
    val authority:NexusCloudAccess.Snapshot?=null
){
    val choice get()=authority?.uploadChoice()
}

private class UploadDirectoryChanged:Exception()

/** This view is the account-bound Nexus Library outbox only, not an
 * additional transfer queue or a second count of downloaded originals. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NexusPublicationHistory(activity:Activity,openOnly:Boolean=false,exact:String?=null){
    val targeted=exact!=null
    val link=remember(exact){exact?.let{NexusUploadRequestLink.read(it)}}
    val missing=remember{NduCloudQueue.PublicationPage(emptyList(),null,null)}
    val filters=remember{linkedMapOf("ALL" to "All","OPEN" to "Unfinished","ISSUES" to "Problems","PENDING" to "Pending",
        "VERIFY_PENDING" to "Checks","PAUSED" to "Paused","CANCELLED" to "Cancelled","VERIFIED" to "Receipts")}
    var group by rememberSaveable{mutableStateOf(if(openOnly)"OPEN" else "ALL")}
    var draft by rememberSaveable{mutableStateOf("")}
    var rejected by rememberSaveable{mutableStateOf(false)}
    var search by rememberSaveable{mutableStateOf("")}
    var anchor by rememberSaveable(group,search){mutableLongStateOf(0L)}
    var newer by rememberSaveable(group,search){mutableStateOf(false)}
    val edge=anchor.takeIf{it>0L}?.let{NduCloudQueue.PublicationEdge(it,newer)}
    val scope=rememberCoroutineScope()
    val list=rememberLazyListState()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var present by remember{mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    var generation by remember{mutableLongStateOf(0L)}
    var epoch by remember{mutableIntStateOf(0)}
    var busy by remember{mutableStateOf<String?>(null)}
    var problem by remember{mutableStateOf<String?>(null)}
    var changedByOwner by remember(exact){mutableStateOf<String?>(null)}
    var pending by remember{mutableStateOf<UnifiedDownloadsUi.NexusQueueEntry?>(null)}
    var renewRequest by remember{mutableStateOf<UnifiedDownloadsUi.NexusQueueEntry?>(null)}
    var connecting by remember{mutableStateOf(false)}
    var accountNotice by remember{mutableStateOf("")}
    renewRequest?.let{row->NexusPublicationReconnect(activity,row){
        renewRequest=null;problem=null;epoch++
    }}
    val directory=remember(activity){NexusCloudAccess(activity.applicationContext,true)}
    // Only the local rows may survive an unsuccessful refresh. Never
    // retain account controls, transfer progress, or a command callback.
    var priorPage by remember(group,search,edge,present){mutableStateOf<NduCloudQueue.PublicationPage?>(null)}
    var window by remember(group,search,edge,epoch,present){mutableStateOf<SavingWindow?>(null)}
    var failed by remember(group,search,edge,epoch,present){mutableStateOf(false)}
    val date=remember{DateFormat.getDateTimeInstance(DateFormat.MEDIUM,DateFormat.SHORT)}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->
            present=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if(event==Lifecycle.Event.ON_PAUSE){
                generation++;pending=null;renewRequest=null;connecting=false;accountNotice=""
            }
            if(event==Lifecycle.Event.ON_RESUME)epoch++
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    // Cancel SQLite itself, not just the coroutine awaiting a long sparse
    // name search. A changed filter or hidden board never needs that scan.
    val readSignal=remember(group,search,edge,epoch,present){CancellationSignal()}
    DisposableEffect(readSignal){onDispose{readSignal.cancel()}}
    LaunchedEffect(readSignal){
        if(!present)return@LaunchedEffect
        val state=group.takeUnless{it=="ALL"}
        val term=search
        // Refresh this bounded page in place. Never replace a dialog's
        // selected command or consult the provider during a history poll.
        while(true){
            if(busy==null&&pending==null&&renewRequest==null&&!connecting)try{
                val next=runInterruptible(Dispatchers.IO){
                    val (page,positions)=NduCloudQueue(activity).use{queue->
                        val page=if(!targeted)queue.publicationPage(state,edge,term,readSignal) else{
                            // Never reinterpret an expired link as a filename
                            // search or an invitation to show the latest page.
                            val saved=link?.let{queue.publication(it.ledger)}
                            val selected=saved?.takeIf{row->
                                link?.matches(row,NduSettings.browserForReceipt(activity,row.scope))==true
                            }
                            if(selected==null)missing else missing.copy(rows=listOf(selected))
                        }
                        readSignal.throwIfCanceled()
                        // A position is optional evidence, not authority.
                        // Its absence must not hide a durable request.
                        val measured:Map<Long,NduCloudQueue.TransferPosition> = try{queue.transferPositions(page.rows)}
                        catch(cancel:CancellationException){throw cancel}
                        catch(_:Exception){emptyMap()}
                        page to measured
                    }
                    readSignal.throwIfCanceled()
                    try{
                        val access=directory.read()
                        val entries=UnifiedDownloadsUi.publicationEntries(activity,page.rows)
                        check(entries.size==page.rows.size&&access.sameDownloadSettings(directory.read()))
                        val browser=entries.singleOrNull()?.publicationBrowser
                        val selected=page.rows.singleOrNull()
                        if(targeted&&(browser==null||selected==null||access.uploadScopes[browser]!=selected.scope||
                                link?.matches(selected,browser)!=true))
                            SavingWindow(missing,authority=access)
                        else SavingWindow(page,page.rows.zip(entries),positions,access.automatic,AppPower.enabled(activity),access)
                    }catch(cancel:CancellationException){throw cancel}
                    catch(_:Exception){SavingWindow(if(targeted)missing else page)}
                }
                if(next.choice==null){
                    priorPage=next.page;window=next;pending=null;renewRequest=null
                    if(busy==null){connecting=false;accountNotice=""}
                    break
                }
                if(busy==null&&pending==null&&renewRequest==null&&!connecting){
                    priorPage=next.page
                    window=next
                    if(next.powered!=true||next.page.rows.none{!NduCloudQueue.reviewRequired(it.error)&&
                            (it.state=="PENDING"||it.state=="VERIFY_PENDING")})break
                }
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){
                failed=true;window=null;pending=null;renewRequest=null
                if(busy==null){connecting=false;accountNotice=""}
                break
            }
            delay(3000L)
        }
    }
    fun move(to:NduCloudQueue.PublicationEdge?){
        anchor=to?.id?:0L;newer=to?.newer==true
        problem=null;pending=null;epoch++
        scope.launch{list.scrollToItem(0)}
    }
    fun find(){
        if(busy!=null||rejected)return
        search=draft.trim()
        move(null)
    }
    val uploadFromPhone=rememberPhoneUploadPicker(activity){
        // A fresh upload may not belong to this page or search. Refresh
        // this existing board even after an interrupted, partial batch.
        group="ALL";draft="";rejected=false;search="";move(null)
    }
    fun chooseFolder(){
        if(!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)||failed)return
        NexusMixedStorageActions.chooseCloudFolder(activity){owner,path,id->uploadFromPhone(owner,path,id)}
    }
    if(connecting)ConnectNexusAccount("Primary",false,busy!=null,accountNotice,
        dismiss={connecting=false;accountNotice="";epoch++}){name,session,_->
        val shown=window?.authority
        if(busy==null&&present&&shown!=null&&shown.uploadChoice()==NexusCloudAccess.UploadChoice.CONNECT_FIRST){
            val displayed=generation
            busy="enrollment";accountNotice="Checking account access…"
            scope.launch{
                try{
                    runInterruptible(Dispatchers.IO){
                        check(AppPower.enabled(activity))
                        val fresh=try{directory.read()}catch(cancel:CancellationException){throw cancel}
                            catch(_:Exception){throw UploadDirectoryChanged()}
                        if(!shown.sameDownloadSettings(fresh))throw UploadDirectoryChanged()
                        NexusCloudPublication.addAccount(activity.applicationContext,name,session,firstOnly=true)
                    }
                    connecting=false;accountNotice="";epoch++
                    // Connecting is not a request to start sending files.
                    // A fresh destination and final review are still required.
                    if(displayed==generation)chooseFolder()
                }catch(cancel:CancellationException){throw cancel}
                catch(_:UploadDirectoryChanged){
                    connecting=false;accountNotice=""
                    problem="Account settings changed or couldn’t be read. Nothing was connected. Refresh before choosing again."
                    epoch++
                }
                catch(_:Exception){accountNotice="Couldn’t confirm access. Check TeraBox → Sources before trying again."}
                finally{busy=null}
            }
        }
    }
    fun act(row:UnifiedDownloadsUi.NexusQueueEntry,operation:NexusPublicationSelection.Operation){
        val access=window?.authority?:return
        if(busy!=null||!present||failed||row.publicationBrowser?.let{it in access.available}!=true)return
        val displayed=generation
        fun current()=generation==displayed&&!failed&&window?.choice!=null&&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        busy=row.key;problem=null
        scope.launch{
            try{
                val valid=runInterruptible(Dispatchers.IO){access.sameDownloadSettings(directory.read())}
                if(!valid)throw UploadDirectoryChanged()
                NexusPublicationSelection.apply(activity,row,operation,::current)
                if(targeted&&current())changedByOwner=when(operation){
                    NexusPublicationSelection.Operation.PAUSE->"Saving paused."
                    NexusPublicationSelection.Operation.CANCEL->"Saving cancelled. Originals were not deleted."
                    NexusPublicationSelection.Operation.PRIMARY->when(row.actionLabel){
                        "Pause saving"->"Saving paused."
                        "Resume saving"->"Resume requested."
                        "Upload once","Approve retry"->"Upload approval updated."
                        "Retry this name"->"Retry requested for this filename."
                        else->null
                    }
                    NexusPublicationSelection.Operation.OPEN->null
                }
            }
            catch(cancel:CancellationException){throw cancel}
            catch(_:UploadDirectoryChanged){
                if(current())problem="Saving settings changed. Check the refreshed request before trying again."
            }catch(_:Exception){
                if(current())problem=if(operation==NexusPublicationSelection.Operation.OPEN)
                    "Could not verify the saved TeraBox copy. Reconnect the original account or refresh its folder."
                else "This request changed or is unavailable. Recheck it before trying again."
            }finally{busy=null;epoch++}
        }
    }
    val observed=window
    val archive=observed?.page?:priorPage.takeUnless{targeted}
    val now=System.currentTimeMillis()
    val canBrowse=busy==null&&present&&!connecting
    val canAct=canBrowse&&!failed&&observed?.choice!=null
    // Sample one local, ephemeral wire reading. This never polls SQLite
    // or the provider, so a stopped send expires even during a slow page read.
    val watchWire=canAct&&pending==null&&renewRequest==null&&observed?.let{seen->
        seen.powered==true&&seen.page.rows.any{it.obligationKey.startsWith("phone-upload:")&&
            !NduCloudQueue.reviewRequired(it.error)&&it.state in setOf("PENDING","VERIFY_PENDING")}
    }==true
    var wire by remember(readSignal){mutableStateOf<NduUploadWireMeter.Reading?>(null)}
    LaunchedEffect(readSignal,watchWire){
        wire=null
        if(!watchWire)return@LaunchedEffect
        while(true){
            wire=try{runInterruptible(Dispatchers.IO){NduUploadWireMeter.live.reading()}}
            catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){null}
            delay(1_000L)
        }
    }
    LazyColumn(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),state=list,
        contentPadding=PaddingValues(horizontal=20.dp,vertical=16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        item{
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(if(targeted)"Upload request" else "Saving to TeraBox",Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall)
                TextButton(onClick={activity.finish()}){Text("Back")}
            }
            if(targeted){
                Text("Only the selected request is shown.",
                    style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
                TextButton(enabled=canBrowse,onClick={problem=null;epoch++}){Text("Refresh request")}
            }else{
                Text("One request for each Library original and destination, newest request first. These are separate from downloads.",
                    style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(value=draft,onValueChange={
                    rejected=!NexusNavigationFrame.validQuery(it)
                    if(!rejected)draft=it
                },label={Text("Find a filename")},isError=rejected,
                    modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=canBrowse,
                    keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={find()}),
                    trailingIcon={TextButton(enabled=canBrowse,onClick={
                        if(rejected){draft="";rejected=false}else find()
                    }){Text(if(rejected)"Clear" else "Find")}})
                if(rejected)Text("Use a shorter filename without invalid characters. The previous search is unchanged.",
                    color=NexusVisual.error,style=MaterialTheme.typography.bodySmall)
                if(search.isNotEmpty())Row(verticalAlignment=Alignment.CenterVertically){
                    Text("Matching “"+search+"”",Modifier.weight(1f),style=MaterialTheme.typography.labelMedium)
                    TextButton(onClick={draft="";rejected=false;find()},enabled=canBrowse){Text("Clear")}
                }
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    filters.forEach{(key,label)->
                        FilterChip(selected=group==key,enabled=canBrowse,onClick={group=key;move(null)},label={Text(label)})
                    }
                }
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button(enabled=canAct&&observed?.powered==true&&(observed.choice!=NexusCloudAccess.UploadChoice.REVIEW_SOURCES||
                        observed.authority?.reusableSingleBrowser()==true),onClick={
                        when(window?.choice){
                            NexusCloudAccess.UploadChoice.CONNECT_FIRST->{accountNotice="";connecting=true}
                            NexusCloudAccess.UploadChoice.CHOOSE_FOLDER->chooseFolder()
                            else->if(window?.authority?.reusableSingleBrowser()==true)chooseFolder() else Unit
                        }
                    }){Text("Upload from phone")}
                    TextButton(enabled=canBrowse,onClick={problem=null;epoch++}){Text("Refresh")}
                    if(edge!=null)TextButton(enabled=canBrowse,onClick={move(null)}){Text("Latest")}
                    archive?.before?.let{before->
                        TextButton(enabled=canBrowse,onClick={move(before)}){Text("Newer requests")}
                    }
                }
                if(observed?.choice==NexusCloudAccess.UploadChoice.REVIEW_SOURCES&&observed.authority?.reusableSingleBrowser()!=true)
                    Text("No upload account is available. Check Manage TeraBox → Sources, then refresh here. Browsing alone cannot send files.",
                        style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
            }
            if(observed?.powered==false)Text("Nexus is off. Upload requests are retained.",
                style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
            else if(observed?.automatic==false)Text("Automatic saving is off. Approved one-time uploads can run while Nexus is on. Other requests stay held.",
                style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
            problem?.let{Text(it,color=NexusVisual.error)}
            when{
                failed->Text(if(archive==null)"Saving history is unavailable. Refresh to try again."
                    else "Could not refresh. Showing the previous page read-only.",color=NexusVisual.error)
                observed==null->LinearProgressIndicator(Modifier.fillMaxWidth())
                observed.choice==null->Text(if(targeted)"Could not verify access. Refresh to check this request."
                    else "Could not verify saving settings. These records are read-only. Refresh to check access.",
                    color=NexusVisual.error)
                targeted&&observed.visible.isEmpty()->Text((changedByOwner?:"This request changed or is no longer available.")+
                    " Check the current entry in Upload history.")
                observed.visible.isEmpty()->Text(if(edge==null)"No matching requests." else "This page changed. Return to Latest.")
            }
        }
        if(observed?.authority!=null){
            items(observed.visible,key={it.first.ledgerId}){(saved,entry)->
                HorizontalDivider(color=NexusVisual.border)
                Spacer(Modifier.height(10.dp))
                val sending=wire?.takeIf{watchWire&&entry.state!="HELD"&&it.row.id==saved.ledgerId&&
                    it.row.revision==saved.revision&&it.row.epoch==saved.oneOffEpoch&&
                    saved.state in setOf("PENDING","VERIFY_PENDING")}
                val label=when{
                    entry.state=="DONE"->"Saved"
                    saved.state=="CANCELLED"->"Cancelled"
                    saved.state=="PAUSED"->"Paused"
                    entry.state=="HELD"->"On hold"
                    sending!=null->"Sending from phone"
                    entry.state=="FAILED"->"Saving failed"
                    saved.state=="VERIFY_PENDING"->"Check pending"
                    observed.positions.containsKey(saved.ledgerId)->"Upload not yet verified"
                    else->"Waiting to save"
                }
                Text(entry.source+" · "+label,style=MaterialTheme.typography.labelMedium,
                    color=if(entry.state=="FAILED"&&sending==null)NexusVisual.error else NexusVisual.muted)
                Text(NexusCloudTreeActions.literal(entry.title),style=MaterialTheme.typography.titleMedium)
                entry.destination?.let{Text("To "+NexusCloudTreeActions.literal(it),style=MaterialTheme.typography.bodyMedium)}
                if(sending==null)Text(entry.detail,style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
                if(sending!=null){
                    val coverage=sending.accepted+sending.sent
                    val eta=DownloadLiveRate.etaSeconds(coverage,sending.extent,sending.rate)
                    Text(NexusDownloadMeter.size(sending.accepted)+" accepted · "+
                        NexusDownloadMeter.size(sending.sent)+" / "+NexusDownloadMeter.size(sending.partBytes)+" sent in this part",
                        style=MaterialTheme.typography.labelMedium)
                    LinearProgressIndicator(progress={coverage.toFloat()/sending.extent.toFloat()},
                        modifier=Modifier.fillMaxWidth())
                    val facts=listOfNotNull(sending.rate?.let{NexusDownloadMeter.size(it)+"/s"},
                        eta?.let{"~"+DownloadLiveRate.etaLabel(it)+" to send"}, "Receipt not yet verified")
                    Text(facts.joinToString(" · "),style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
                }else observed.positions[saved.ledgerId]?.let{position->
                    val phase=when(position.phase){
                        NduCloudQueue.TransferPhase.SOURCE->"Local file check"
                        NduCloudQueue.TransferPhase.PARTS->"Historical processing position"
                        NduCloudQueue.TransferPhase.ACCEPTED->"Last accepted by TeraBox"
                        NduCloudQueue.TransferPhase.STAGE->"Temporary copy readback"
                        NduCloudQueue.TransferPhase.FINAL->"Final copy readback"
                    }
                    Text(phase+" · "+NexusDownloadMeter.size(position.bytes)+" / "+NexusDownloadMeter.size(position.extent),
                        style=MaterialTheme.typography.labelMedium)
                    LinearProgressIndicator(progress={position.bytes.toFloat()/position.extent.toFloat()},
                        modifier=Modifier.fillMaxWidth())
                    Text("Last report "+date.format(Date(position.at))+" · not yet verified",
                        style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
                }
                val time=when{
                    saved.receiptValid&&saved.verifiedAt>0L->"Last checked "+date.format(Date(saved.verifiedAt))
                    !NduCloudQueue.reviewRequired(saved.error)&&saved.state in setOf("PENDING","VERIFY_PENDING")&&saved.retryAt>now->
                        "Retry no earlier than "+date.format(Date(saved.retryAt))
                    else->null
                }
                val facts=listOfNotNull(saved.size.takeIf{it>0L}?.let{NexusDownloadMeter.size(it)},time,
                    saved.attempts.takeIf{it>0}?.let{"Failed attempts: "+it})
                if(facts.isNotEmpty())Text(facts.joinToString(" · "),style=MaterialTheme.typography.labelMedium)
                if(busy==entry.key)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(entry.publicationBrowser?.let{it in observed.authority.available}!=true){
                    Text("Read-only · saved account unavailable. Check TeraBox → Sources and refresh.",
                        style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
                }else FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    if(entry.reconnectPublication)
                        TextButton(enabled=canAct,onClick={renewRequest=entry}){Text("Check TeraBox access")}
                    if(entry.canOpenPublication)
                        TextButton(enabled=canAct,onClick={act(entry,NexusPublicationSelection.Operation.OPEN)}){Text("Open")}
                    entry.actionLabel?.let{labelText->
                        TextButton(enabled=canAct,onClick={act(entry,NexusPublicationSelection.Operation.PRIMARY)}){Text(labelText)}
                    }
                    val browser=entry.publicationBrowser
                    if(saved.error==NduCloudQueue.PHONE_NAME_HOLD&&observed.powered==true&&
                        saved.providerHold<=now&&browser!=null&&observed.authority.uploadScopes[browser]==saved.scope){
                        if(saved.editionLocation!=null)
                            TextButton(enabled=canAct,onClick={
                                NexusPhoneUploadActions.renameHeld(activity,saved,browser,observed.authority)
                            }){Text("Choose new name")}
                        else if(saved.destination!=null&&saved.folderId!=null)
                            TextButton(enabled=canAct,onClick={
                                uploadFromPhone(browser,saved.destination,saved.folderId)
                            }){Text("Reselect and rename")}
                    }
                    if(saved.state in setOf("PENDING","VERIFY_PENDING")&&entry.actionLabel!="Pause saving"&&
                        saved.error!=NduCloudQueue.PHONE_NAME_HOLD)
                        TextButton(enabled=canAct,onClick={act(entry,NexusPublicationSelection.Operation.PAUSE)}){Text("Pause saving")}
                    if(entry.remove!=null)TextButton(enabled=canAct,onClick={pending=entry}){Text("Cancel saving")}
                }
            }
        }else if(archive!=null){
            items(archive.rows,key={it.ledgerId}){saved->
                HorizontalDivider(color=NexusVisual.border)
                Text(NexusCloudTreeActions.literal(saved.name),style=MaterialTheme.typography.titleMedium)
                Text("Recorded status · "+when(saved.state){
                    "CANCELLED"->"Cancelled"
                    "PAUSED"->"Paused"
                    "VERIFIED"->if(saved.receiptValid)"Receipt retained" else "Needs verification"
                    "VERIFY_PENDING"->"Check pending"
                    else->if(saved.error!=null)"Needs attention" else "Pending"
                },style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
            }
        }
        archive?.after?.let{after->item{
            TextButton(enabled=canBrowse,onClick={move(after)}){Text("Older requests")}
        }}
    }
    pending?.let{row->
        AlertDialog(onDismissRequest={pending=null},title={Text("Cancel this saving request?")},
            text={Text(listOfNotNull(NexusCloudTreeActions.literal(row.title),row.destination?.let{NexusCloudTreeActions.literal(it)},
                "This stops retries for this destination. Local originals and existing TeraBox files are not deleted.").joinToString("\n\n"))},
            confirmButton={TextButton(enabled=canAct,onClick={pending=null;act(row,NexusPublicationSelection.Operation.CANCEL)}){Text("Cancel saving")}},
            dismissButton={TextButton(onClick={pending=null}){Text("Keep request")}})
    }
}

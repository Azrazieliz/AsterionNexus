package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgProviderRateGate
import com.openlocal.office.core.FgSavedBrowseAccess
import com.azrael.pixivdumpsync.NduSettings
import com.azrael.pixivdumpsync.NduTeraboxClient
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject

/** A baseline is not renewed by checking one folder. Unknown timestamps stay
 * unknown. All times originate in this account's retained scanner state. */
internal data class BrowseCoverage(
    val baseline:Long=0, val root:Long=0, val retry:Long=0, val pending:Long=0, val blocked:Long=0
){
    fun update(json:JSONObject)=BrowseCoverage(
        json.optLong("baseline_at_ms",baseline),json.optLong("root_checked_at_ms",root),
        json.optLong("retry_at_ms",retry),json.optLong("pending_pages",pending),
        json.optLong("blocked_pages",blocked))
    enum class SearchGap(val explanation:String){
        BLOCKED("Some folder checks are blocked. Showing saved matches."),
        PENDING("Some folder checks are pending. Showing saved matches."),
        NO_BASELINE("No verified account-wide index yet. Showing saved matches.")
    }

    /** A successful SQL query or a completed folder check is not proof
     * that the selected account's retained index covers all folders. */
    fun searchGap(now:Long=System.currentTimeMillis()):SearchGap?=when{
        blocked>0L->SearchGap.BLOCKED
        pending>0L->SearchGap.PENDING
        baseline !in 1L..now->SearchGap.NO_BASELINE
        else->null
    }

    fun caption(now:Long=System.currentTimeMillis()):String{
        fun date(ms:Long)=DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(ms))
        return buildList<String>{
            add(if(baseline in 1L..now)"Index baseline "+date(baseline) else "Partial index · no verified baseline")
            if(root in 1L..now&&root!=baseline)add("Root checked "+date(root))
            if(pending>0)add("$pending pending")
            if(blocked>0)add("$blocked blocked")
            if(retry>now)add("Retry after "+date(retry))
        }.joinToString(" · ")
    }
    companion object{
        // Old persisted provider diagnostics and current responses share this
        // code. A live-verified inaccessible folder is not an expired session.
        fun needsSession(message:String):Boolean=
            listOf(-6,-9,2).any{code->message.startsWith("TeraBox directory listing error code $code (")}
    }
}

@Composable
internal fun RecheckBrowseAccess(searches:List<ScopedFolderSearch>){
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,searches){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)searches.forEach{it.recheckAccess()}
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
}

/** Shared, account-scoped display evidence. Cached folders and provider
 * outages never create a disconnect, nor does the presence of a saved slot. */
@Composable
internal fun rememberTeraBoxSessions(scopes:Set<String> = emptySet()):Map<String,FgSavedBrowseAccess.Observation>{
    val app=LocalContext.current.applicationContext
    val updates=remember{callbackFlow<Map<String,FgSavedBrowseAccess.Observation>>{
        val changed=Runnable{trySend(FgSavedBrowseAccess.snapshot())}
        FgSavedBrowseAccess.addListener(changed)
        changed.run()
        awaitClose{FgSavedBrowseAccess.removeListener(changed)}
    }}
    LaunchedEffect(app,scopes){
        for(scope in scopes){
            runInterruptible(Dispatchers.IO){
                if(FgSavedBrowseAccess.claimInitialCheck(scope))try{
                    FgTeraboxClient.forScope(app,scope).checkSavedBrowseRoot(scope)
                }catch(failure:Exception){
                    if(failure is CancellationException||failure is InterruptedException||
                        Thread.currentThread().isInterrupted)throw failure
                    // The client records only a positive root proof or a
                    // known session rejection. No retry loop on this probe.
                }
            }
        }
    }
    return updates.collectAsState(initial=FgSavedBrowseAccess.snapshot()).value
}

internal fun Map<String,FgSavedBrowseAccess.Observation>.disconnected(scope:String?):Boolean =
    scope!=null&&get(scope)?.state==FgSavedBrowseAccess.State.DISCONNECTED

/** Existing access only. A publication slot offers explicit same-account
 * renewal; a read-only slot can never acquire upload authority here. */
@Composable
internal fun BrowseReconnectAction(
    accounts: List<FgTeraboxClient.Account>,
    enabled: Boolean = true,
    connected: (String, FgTeraboxClient.Account) -> Unit
) {
    // Do not choose the first of two conflicting records for a retained slot.
    val unique = accounts.filter { item -> accounts.count { it.scope==item.scope }==1 }
    val sessions=rememberTeraBoxSessions(unique.map{it.scope}.toSet())
    val choices=unique.filter{sessions.disconnected(it.scope)}
    val keys = unique.map { it.scope }
    var choose by remember(keys) { mutableStateOf(false) }
    var selected by remember(keys) { mutableStateOf<String?>(null) }
    if(choices.isNotEmpty())TextButton(enabled=enabled, onClick={
        if (choices.size == 1) selected = choices.single().scope else choose = true
    }) { Text("Reconnect TeraBox") }
    if (choose&&choices.isNotEmpty()) AlertDialog(
        title={ Text("Which TeraBox account?") },
        onDismissRequest={ choose=false },
        text={
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                choices.forEachIndexed { index, account ->
                    val name=account.label.ifBlank { "Account" }
                    val suffix=if (choices.count { it.label==account.label }>1) " · "+(index+1) else ""
                    TextButton(onClick={ choose=false; selected=account.scope }) { Text(name+suffix) }
                }
            }
        },
        confirmButton={ TextButton(onClick={ choose=false }) { Text("Cancel") } }
    )
    // Keep an already-open form alive until its single validation callback
    // completes; the list of visible buttons updates independently.
    unique.singleOrNull { it.scope==selected }?.let { target ->
        BrowseReconnect(target,{ selected=null }) { verified ->
            selected=null
            connected(target.scope, verified)
        }
    }
}

/** This route never enrolls an account or changes which account/folder is used.
 * A complete local directory is required even if just one slot seems usable. */
internal enum class NexusSavedReconnectStep {
    READING, RETRY, EMPTY, VERIFY_ONLY_ACCOUNT, CHOOSE_ACCOUNT;

    companion object {
        fun from(scopes:List<String>?,failed:Boolean):NexusSavedReconnectStep=when{
            failed->RETRY
            scopes==null->READING
            scopes.any{it.isBlank()}||scopes.distinct().size!=scopes.size->RETRY
            scopes.isEmpty()->EMPTY
            scopes.size==1->VERIFY_ONLY_ACCOUNT
            else->CHOOSE_ACCOUNT
        }
    }
}

@Composable
internal fun NexusSavedReconnectDialog(close:()->Unit,renewed:()->Unit){
    val app=LocalContext.current.applicationContext
    val directory=remember(app){NexusCloudAccess(app,controls=false)}
    var attempt by remember{mutableIntStateOf(0)}
    var accounts by remember{mutableStateOf<List<FgTeraboxClient.Account>?>(null)}
    var failed by remember{mutableStateOf(false)}
    var selected by remember(attempt){mutableStateOf<String?>(null)}
    val sessions=rememberTeraBoxSessions()
    LaunchedEffect(directory,attempt){
        try{accounts=directory.checked().accounts.filter{sessions.disconnected(it.scope)}}
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){accounts=null;failed=true}
    }
    val observed=accounts.orEmpty()
    val step=NexusSavedReconnectStep.from(accounts?.map{it.scope},failed)
    val target=when(step){
        NexusSavedReconnectStep.VERIFY_ONLY_ACCOUNT->observed.single()
        NexusSavedReconnectStep.CHOOSE_ACCOUNT->observed.singleOrNull{it.scope==selected}
        else->null
    }
    if(target!=null){
        BrowseReconnect(target,{
            if(step==NexusSavedReconnectStep.CHOOSE_ACCOUNT)selected=null else close()
        }){
            check(it.scope==target.scope)
            renewed()
        }
        return
    }
    AlertDialog(onDismissRequest=close,title={Text("Reconnect TeraBox")},text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            when(step){
                NexusSavedReconnectStep.READING->{
                    Text("Reading saved TeraBox accounts…")
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                NexusSavedReconnectStep.RETRY->Text("Saved TeraBox accounts couldn’t be confirmed. Retry before reconnecting.")
                NexusSavedReconnectStep.EMPTY->Text("No saved TeraBox account currently needs reconnecting.")
                NexusSavedReconnectStep.CHOOSE_ACCOUNT->{
                    Text("Choose the original account to renew its NDUS session. Your folders and settings stay the same.")
                    observed.forEachIndexed{index,slot->
                        val suffix=if(observed.count{it.label==slot.label}>1)" · "+(index+1) else ""
                        TextButton(onClick={selected=slot.scope},modifier=Modifier.fillMaxWidth()){
                            Text(NexusCloudTreeActions.literal(slot.label)+suffix)
                        }
                    }
                }
                NexusSavedReconnectStep.VERIFY_ONLY_ACCOUNT->Unit
            }
        }
    },confirmButton={
        if(step==NexusSavedReconnectStep.RETRY)TextButton(onClick={
            accounts=null;failed=false;attempt++
        }){Text("Retry")}
    },dismissButton={TextButton(onClick=close){Text("Close")}})
}

@Composable
internal fun BrowseReconnect(account:FgTeraboxClient.Account,dismiss:()->Unit,
                             recheck:()->Unit={},requireSavingProof:Boolean=false,
                             connected:(FgTeraboxClient.Account)->Unit){
    val context=LocalContext.current.applicationContext
    val directory=remember(context){NexusCloudAccess(context,controls=false)}
    fun role():String{
        val accounts=directory.read().accounts
        check(accounts.any{
            it.scope==account.scope&&it.primary==account.primary&&it.label==account.label
        })
        return NduSettings.checkedUploadDirectory(context,accounts.map{it.scope}).byBrowser[account.scope].orEmpty()
    }
    // Directory reads allocate fresh Account objects. A refresh of the same
    // slot must not discard the input or restart a pending confirmation.
    var retry by remember(account.scope,account.primary,account.label){mutableIntStateOf(0)}
    val read by key(account.scope,account.primary,account.label,retry){
        produceState<Result<String>?>(null){
            value=try{Result.success(runInterruptible(Dispatchers.IO){role()})}
                catch(cancelled:CancellationException){throw cancelled}
                catch(failure:Exception){Result.failure(failure)}
        }
    }
    val expected=read?.getOrNull()
    if(expected==null){
        AlertDialog(onDismissRequest=dismiss,title={Text("Reconnect TeraBox")},text={
            if(read==null)LinearProgressIndicator(Modifier.fillMaxWidth())
            else Text("This saved account is unavailable or changed. Retry or close and refresh the account list.")
        },confirmButton={if(read!=null)TextButton(onClick={retry++}){Text("Retry")}},
            dismissButton={TextButton(onClick=dismiss){Text("Cancel")}})
        return
    }
    val publication=expected.isNotEmpty()
    val tasks=rememberCoroutineScope()
    // Never save or log a session, including across recreation.
    var input by remember(account.scope){mutableStateOf("")}
    var busy by remember(account.scope){mutableStateOf(false)}
    var problem by remember(account.scope){mutableStateOf("")}
    val sessions=rememberTeraBoxSessions()
    var delivered by remember(account.scope){mutableStateOf(false)}
    fun finish(verified:FgTeraboxClient.Account){
        if(!delivered){delivered=true;connected(verified)}
    }
    LaunchedEffect(account.scope,sessions[account.scope]?.state,busy){
        if(!busy&&!requireSavingProof&&sessions[account.scope]?.state==FgSavedBrowseAccess.State.CONNECTED)
            finish(account)
    }
    AlertDialog(onDismissRequest={if(!busy){input="";dismiss()}},
        title={Text("Reconnect TeraBox · "+account.label)},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(if(publication)"Renew access for this saved account. Its folders stay the same. This won’t turn on automatic saving or restart paused and cancelled requests."
                    else "Renew browsing only. This doesn’t select a download account.")
                Text("Leave blank to check the saved session, or paste the NDUS value or Cookie line from the same signed-in account.")
                OutlinedTextField(input,{input=it},enabled=!busy,singleLine=true,label={Text("TeraBox session (ndus)")},
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
                    visualTransformation=PasswordVisualTransformation())
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(problem.isNotEmpty())Text(problem,color=MaterialTheme.colorScheme.error)
            }
        },
        confirmButton={TextButton(enabled=!busy,onClick={
            if(busy)return@TextButton
            val supplied=input
            input="";busy=true;problem=""
            tasks.launch{
                if(!FgSavedBrowseAccess.beginRenewal(account.scope)){busy=false;return@launch}
                try{
                    val result=runInterruptible(Dispatchers.IO){
                        recheck()
                        if(role()!=expected)throw ChangedRole()
                        val verified=NexusCloudPublication.renewAccount(context,account.scope,supplied,expected,requireSavingProof)
                        runCatching{NexusBookCloudReplay.afterReconnect(context,verified.scope)}
                        verified
                    }
                    finish(result)
                }catch(cancelled:CancellationException){throw cancelled}
                catch(_:ChangedPublication){
                    problem="The selected request changed. Close this dialog and refresh the saving history."
                }
                catch(_:ChangedRole){
                    problem="Upload access changed. Cancel and reopen this account before continuing."
                }
                catch(_:NexusSavedOriginal.Changed){
                    problem="This saved original or its account changed. Close the dialog and reopen the saved record."
                }
                catch(_:NduSettings.InvalidSessionFormat){
                    problem="Paste one NDUS value or one Cookie line. Don’t include other HTTP headers."
                }
                catch(_:FgTeraboxClient.AccountUnproved){
                    problem="TeraBox didn’t prove this is the original account. Saved transfers and folders are unchanged. Reconnect with the original account only."
                }
                catch(_:SavedTeraBoxBindingChanged){
                    problem="The saved browsing and download accounts don’t match. Nothing was moved or retried. Review this account in TeraBox → Sources."
                }
                catch(e:FgTeraboxClient.MetadataFailure){
                    problem=if(e.sessionExpired)"TeraBox rejected this session. Paste a fresh NDUS value from the original account."
                        else "TeraBox couldn’t verify access (code ${e.providerCode}). Try again later."
                }
                catch(e:NduTeraboxClient.SessionRejected){
                    problem=if(e.code in setOf(-6,-9,2))"TeraBox rejected this upload session. Paste a fresh NDUS value from the original account."
                        else "TeraBox rejected upload access (code ${e.code}). The saved account was not replaced."
                }
                catch(e:FgProviderRateGate.RateLimitedException){
                    val whenReady=DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(e.retryAtMs))
                    problem="TeraBox is limiting requests. Try again after "+whenReady+"."
                }
                catch(_:Exception){problem=if(supplied.isBlank())"Saved access couldn’t be verified. Check your connection or paste a fresh session."
                    else "Couldn’t verify and save renewed access. Check the connection and try again."}
                finally{FgSavedBrowseAccess.endRenewal(account.scope);busy=false}
            }
        }){Text("Verify access")}},
        dismissButton={TextButton(enabled=!busy,onClick={input="";dismiss()}){Text("Cancel")}}
    )
}

/** Shared by Cloud and Add a link. Session input is never saved into
 * navigation, the Activity bundle, or a retained link request. */
@Composable
internal fun ConnectNexusAccount(initialName:String,selectForDownloads:Boolean,busy:Boolean,
                                 notice:String,dismiss:()->Unit,offerAutomatic:Boolean=false,
                                 submit:(String,String,Boolean)->Unit){
    var label by remember{mutableStateOf(initialName)}
    var session by remember{mutableStateOf("")}
    var enable by remember{mutableStateOf(false)}
    val automatic=selectForDownloads||offerAutomatic&&enable
    fun cancel(){if(!busy){session="";dismiss()}}
    AlertDialog(onDismissRequest={cancel()},title={Text("Connect TeraBox")},text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            if(offerAutomatic&&!selectForDownloads){
                Row(Modifier.fillMaxWidth().toggleable(value=enable,enabled=!busy,role=Role.Checkbox,onValueChange={enable=it}),
                    verticalAlignment=Alignment.CenterVertically){
                    Checkbox(checked=enable,onCheckedChange=null,enabled=!busy)
                    Text("Also use this account for automatic saving",Modifier.padding(8.dp))
                }
            }
            Text(if(automatic)"Turn on automatic saving for downloads and resume eligible requests. Existing destinations won’t change."
                else "Connect for browsing and uploads you choose. This won’t turn on automatic saving or change the download destination.")
            OutlinedTextField(label,{label=it},enabled=!busy,singleLine=true,label={Text("Account name")})
            OutlinedTextField(session,{session=it},enabled=!busy,singleLine=true,label={Text("Session (ndus)")},
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
                visualTransformation=PasswordVisualTransformation())
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(notice.isNotBlank())Text(notice,style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={TextButton(enabled=!busy&&label.isNotBlank()&&session.trim().length>=12,onClick={
        val token=session.trim()
        session=""
        submit(label.trim(),token,automatic)
    }){Text(if(automatic)"Connect for downloads" else "Connect")}},
        dismissButton={TextButton(enabled=!busy,onClick={cancel()}){Text("Cancel")}})
}

private class DownloadAccounts(val saved:NexusCloudAccess.Snapshot){
    val slots=saved.accounts
    val active=saved.publicationScope
    val publishers=saved.available
    val canEnroll=saved.uploadChoice()==NexusCloudAccess.UploadChoice.CONNECT_FIRST
}

/** Repair access without closing the in-memory link draft. Reconnecting
 * renews the same slot only; selecting a destination is a separate choice.
 * No acquisition, replay or reassignment is initiated by this sheet. */
@Composable
internal fun NexusDownloadAccess(dismiss:()->Unit,ready:()->Unit){
    val app=LocalContext.current.applicationContext
    val directory=remember(app){NexusCloudAccess(app,controls=true)}
    val tasks=rememberCoroutineScope()
    var tick by remember{mutableIntStateOf(0)}
    var listing by remember{mutableStateOf<DownloadAccounts?>(null)}
    var renew by remember{mutableStateOf<FgTeraboxClient.Account?>(null)}
    var requestedSetup by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    LaunchedEffect(tick){
        try{
            listing=runInterruptible(Dispatchers.IO){DownloadAccounts(directory.read())}
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){notice="Couldn’t load the saved accounts. Refresh before choosing a destination."}
    }
    fun reload(){requestedSetup=false;listing=null;tick++}
    fun confirm(shown:DownloadAccounts,select:(()->String)?=null){
        if(busy||listing!==shown)return
        busy=true;notice="Checking account access…"
        tasks.launch{
            try{
                runInterruptible(Dispatchers.IO){
                    val before=directory.read()
                    check(shown.saved.sameDownloadSettings(before))
                    if(select==null){
                        // Keep is a local check, not another selection or upload wake.
                        check(before.activeFor(shown.active))
                    }else{
                        val browser=select()
                        if(before.reusableSingleBrowser()&&before.accounts.single().scope==browser)
                            NexusCloudPublication.reuseSingleBrowserForUpload(app,before)
                        // First-account setup can span a connection check.
                        // Never override an intervening pause or selection.
                        val pending=directory.read()
                        check(before.epoch==pending.epoch&&before.automatic==pending.automatic&&
                            before.publicationScope==pending.publicationScope&&browser in pending.available)
                        NexusCloudPublication.selectAccount(app,browser,shown.active,before.epoch)
                        check(directory.read().activeFor(browser))
                    }
                }
                ready()
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){
                notice="Couldn’t confirm the download account. Check the connection or reconnect the saved account."
                reload()
            }finally{busy=false}
        }
    }
    val observed=listing
    val sessions=rememberTeraBoxSessions(observed?.slots.orEmpty().map{it.scope}.toSet())
    val account=renew
    if(account!=null){
        BrowseReconnect(account,{renew=null}){
            renew=null
            notice="Account verified. Download destinations and saving settings are unchanged."
            reload()
        }
        return
    }
    if(observed!=null&&observed.canEnroll&&(tick==0||requestedSetup)){
        ConnectNexusAccount("Primary",true,busy,notice,dismiss){name,session,_->
            confirm(observed){NexusCloudPublication.addAccount(app,name,session,firstOnly=true).scope}
        }
        return
    }
    AlertDialog(onDismissRequest={if(!busy)dismiss()},title={Text("Download account")},text={
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(observed!=null&&observed.slots.isEmpty()){
                if(observed.canEnroll){
                    Text("No saved account. Connect one to use TeraBox for downloads.")
                    TextButton(enabled=!busy,onClick={requestedSetup=true;notice=""}){Text("Connect TeraBox")}
                }else{
                    Text("A previous upload setup is still recorded. Check TeraBox → Sources before choosing a download account.")
                    TextButton(enabled=!busy,onClick={notice="";reload()}){Text("Refresh")}
                }
            }else if(observed!=null){
                Text("Choosing a destination turns on automatic saving for downloads and resumes eligible requests. Existing requests keep their original accounts and folders.")
                observed.slots.forEachIndexed{index,slot->
                    val active=observed.saved.activeFor(slot.scope)
                    val suffix=if(observed.slots.count{it.label==slot.label}>1)" · "+(index+1) else ""
                    Text(slot.label+suffix+(if(active)" · Active" else ""),style=MaterialTheme.typography.titleMedium)
                    if(slot.scope in observed.publishers||observed.saved.reusableSingleBrowser()){
                        if(!active)OutlinedButton(enabled=!busy,onClick={confirm(observed){slot.scope}}){
                            Text("Use for downloads")
                        }
                    }else Text("Browsing only. Reconnecting doesn’t choose this account for downloads.")
                    // An existing browser-only slot can be renewed without
                    // selecting it or granting upload authority.
                    if(sessions.disconnected(slot.scope))
                        TextButton(enabled=!busy,onClick={renew=slot}){Text("Reconnect TeraBox")}
                }
            }
            if(busy||observed==null&&notice.isBlank())LinearProgressIndicator(Modifier.fillMaxWidth())
            if(notice.isNotBlank())Text(notice,style=MaterialTheme.typography.bodySmall)
            if(observed==null&&!busy&&notice.isNotBlank())TextButton(onClick={notice="";reload()}){Text("Refresh")}
        }
    },confirmButton={
        if(observed!=null&&observed.saved.activeFor(observed.active))
            TextButton(enabled=!busy,onClick={confirm(observed)}){Text("Keep active account")}
    },dismissButton={TextButton(enabled=!busy,onClick=dismiss){Text("Cancel")}})
}

/** A saved upload hold may outlive the actual rejection. First validate
 * the existing account, without asking the owner for a new credential. A
 * true, current read/write login rejection is the only prompt for renewal. */
@Composable
private fun CheckTeraBoxSavingAccess(account:FgTeraboxClient.Account,close:()->Unit,
                                   recheck:()->Unit,connected:()->Unit){
    val app=LocalContext.current.applicationContext
    val currentRecheck by rememberUpdatedState(recheck)
    val currentConnected by rememberUpdatedState(connected)
    val result by produceState<Result<Unit>?>(null,account.scope){
        try{
            runInterruptible(Dispatchers.IO){
                currentRecheck()
                if(!FgSavedBrowseAccess.beginRenewal(account.scope))
                    throw IllegalStateException("A connection check is already running")
                try{
                    val role=NduSettings.checkedUploadDirectory(app,listOf(account.scope))
                        .byBrowser[account.scope]?:throw SavedTeraBoxBindingChanged()
                    NexusCloudPublication.renewAccount(app,account.scope,"",role,requireSavingProof=true)
                }finally{FgSavedBrowseAccess.endRenewal(account.scope)}
            }
            value=Result.success(Unit)
        }catch(cancelled:CancellationException){throw cancelled}
        catch(failed:Exception){value=Result.failure(failed)}
    }
    val outcome=result
    val failure=outcome?.exceptionOrNull()
    val disconnected=(failure is FgTeraboxClient.MetadataFailure&&failure.sessionExpired&&
        failure.operation in setOf("directory listing","login"))||
        (failure is NduTeraboxClient.SessionRejected&&failure.code in setOf(-6,-9,2))
    if(disconnected)BrowseReconnect(account,close,recheck,requireSavingProof=true){currentConnected()}
    else if(outcome?.isSuccess==true)LaunchedEffect(outcome){currentConnected()}
    else AlertDialog(onDismissRequest=close,title={Text("Check TeraBox access")},text={
        if(outcome==null)LinearProgressIndicator(Modifier.fillMaxWidth())
        else Text("Couldn’t confirm saving access right now. Your account is unchanged. Check again from Downloads.")
    },confirmButton={TextButton(onClick=close){Text(if(outcome==null)"Cancel" else "Close")}})
}

/** The held import names the existing account; never use the default slot
 * or open an unscoped account picker from this row. */
internal fun showRemoteImportReconnect(owner:android.app.Activity,
        shown:com.azrael.pixivdumpsync.TeraBoxRemoteQueue.Display,expectedBrowser:String){
    owner.runOnUiThread{
        if(owner.isFinishing||owner.isDestroyed)return@runOnUiThread
        val app=owner.applicationContext
        fun target():FgTeraboxClient.Account{
            if(!com.azrael.pixivdumpsync.TeraBoxRemoteQueue(app).use{it.loginHoldIsCurrent(shown)}||
                NduSettings.browserForReceipt(app,shown.accountScope)!=expectedBrowser)throw ChangedPublication()
            return FgTeraboxClient.accounts(app).singleOrNull{it.scope==expectedBrowser}
                ?:throw ChangedPublication()
        }
        val sheet=androidx.activity.ComponentDialog(owner).apply{setOwnerActivity(owner)}
        sheet.setContentView(androidx.compose.ui.platform.ComposeView(owner).apply{
            setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent{NexusSkin{
                val resolved by produceState<Result<FgTeraboxClient.Account>?>(null){
                    value=try{Result.success(runInterruptible(Dispatchers.IO){target()})}
                        catch(cancelled:CancellationException){throw cancelled}
                        catch(failed:Exception){Result.failure(failed)}
                }
                val account=resolved?.getOrNull()
                if(account!=null)CheckTeraBoxSavingAccess(account,{sheet.dismiss()},recheck={target();Unit}){
                    sheet.dismiss()
                }else AlertDialog(onDismissRequest={sheet.dismiss()},title={Text("Check TeraBox access")},text={
                    if(resolved==null)LinearProgressIndicator(Modifier.fillMaxWidth())
                    else Text("This import or its original account changed. Refresh Downloads.")
                },confirmButton={TextButton(onClick={sheet.dismiss()}){Text("Close")}})
            }}
        })
        sheet.show()
    }
}

/** Existing owner consent and folder stay in the Gallery ledger. This
 * sheet only renews that exact account; Retry is a separate owner action. */
internal fun showGalleryAccountAccess(owner:android.app.Activity,shown:com.azrael.galleryflow.GalleryRequestLedger.Request){
    val app=owner.applicationContext
    val pin=shown.destination?:return
    showSavedDownloadAccountAccess(owner,target={
        if(!com.azrael.galleryflow.GalleryRequestLedger.accountHoldCurrent(app,shown)||
            NduSettings.browserForReceipt(app,pin.upload)!=pin.browser)throw ChangedPublication()
        FgTeraboxClient.accounts(app).singleOrNull{it.scope==pin.browser}?:throw ChangedPublication()
    },retry={
        com.azrael.galleryflow.GalleryRequestLedger.retryAccountHold(app,shown)
        null
    })
}

/** An exact, previously unbound video can open the same download account
 * controls as the board. Merely opening or confirming this sheet never
 * retries this video; the owner returns to the exact row for a separate tap. */
internal fun showVideoDownloadDestination(owner:android.app.Activity,shown:com.asterion.videoflow.Video){
    if(owner.isFinishing||owner.isDestroyed)return
    val app=owner.applicationContext
    val sheet=androidx.activity.ComponentDialog(owner).apply{setOwnerActivity(owner)}
    sheet.setContentView(androidx.compose.ui.platform.ComposeView(owner).apply{
        setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent{NexusSkin{
            val current by produceState<Boolean?>(null,shown){
                value=try{runInterruptible(Dispatchers.IO){
                    !com.azrael.pixivdumpsync.ProviderRetirement.isRetired(shown.url)&&
                        com.asterion.videoflow.VideoDb(app).use{
                            com.asterion.videoflow.VideoPublication.mayChooseDestination(app,it,shown)
                        }
                }}catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){false}
            }
            if(current==true)NexusDownloadAccess({sheet.dismiss()}){
                com.azrael.pixivdumpsync.DownloadStateSignals.changed(app)
                android.widget.Toast.makeText(owner,"Download account verified. Return to this video to retry it.",
                    android.widget.Toast.LENGTH_LONG).show()
                sheet.dismiss()
            }
            else AlertDialog(onDismissRequest={sheet.dismiss()},title={Text("Download destination")},
                text={if(current==null)LinearProgressIndicator()
                    else Text("This request changed or already has a saved destination. Nothing was reassigned.")},
                confirmButton={TextButton(onClick={sheet.dismiss()}){Text("Close")}})
        }}
    })
    sheet.show()
}

/** A pre-publication VideoFlow hold still owns the original locator,
 * request, upload slot and optional folder object. No chooser or enrollment. */
internal fun showVideoAccountAccess(owner:android.app.Activity,shown:com.asterion.videoflow.Video,
                                   pin:com.asterion.videoflow.VideoPublication.Target){
    val app=owner.applicationContext
    val browser=pin.browser?:return
    showSavedDownloadAccountAccess(owner,target={
        val live=com.asterion.videoflow.VideoDb(app).use{com.asterion.videoflow.VideoPublication.reconnectHold(it,shown)}
        if(live!=pin||NduSettings.browserForReceipt(app,pin.scope)!=browser||
            com.azrael.pixivdumpsync.ProviderRetirement.isRetired(shown.url))throw ChangedPublication()
        FgTeraboxClient.accounts(app).singleOrNull{it.scope==browser}?:throw ChangedPublication()
    },retry={
        when(com.asterion.videoflow.VideoEngine.retrySelectedVideo(app,shown)){
            com.asterion.videoflow.VideoEngine.RetryResult.UNCHANGED->throw ChangedPublication()
            com.asterion.videoflow.VideoEngine.RetryResult.QUEUED->"Original queued. Check download power."
            com.asterion.videoflow.VideoEngine.RetryResult.REQUESTED->null
        }
    })
}

private fun showSavedDownloadAccountAccess(owner:android.app.Activity,
        target:()->FgTeraboxClient.Account,retry:()->String?){
    owner.runOnUiThread{
        if(owner.isFinishing||owner.isDestroyed)return@runOnUiThread
        val sheet=androidx.activity.ComponentDialog(owner).apply{setOwnerActivity(owner)}
        sheet.setContentView(androidx.compose.ui.platform.ComposeView(owner).apply{
            setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent{NexusSkin{
                var reconnect by remember{mutableStateOf(false)}
                var reconnected by remember{mutableStateOf(false)}
                var retrying by remember{mutableStateOf(false)}
                var note by remember{mutableStateOf("")}
                val tasks=rememberCoroutineScope()
                val resolved by produceState<Result<FgTeraboxClient.Account>?>(null){
                    value=try{Result.success(runInterruptible(Dispatchers.IO){target()})}
                        catch(cancelled:CancellationException){throw cancelled}
                        catch(failed:Exception){Result.failure(failed)}
                }
                val account=resolved?.getOrNull()
                val sessions=rememberTeraBoxSessions(setOfNotNull(account?.scope))
                if(reconnect&&account!=null)CheckTeraBoxSavingAccess(account,{reconnect=false},recheck={target();Unit}){
                    reconnect=false
                    reconnected=true
                    note="Original account verified. Choose Retry original when ready."
                }else AlertDialog(onDismissRequest={if(!retrying)sheet.dismiss()},
                    title={Text("Resume selected original")},text={
                        Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                            if(resolved==null)LinearProgressIndicator(Modifier.fillMaxWidth())
                            else if(account==null)Text("This request or its original saved account changed. No other account will be used.")
                            else Text("Reconnect the original account if needed, then retry. Saved bytes and the original folder stay in place.")
                            if(note.isNotEmpty())Text(note)
                        }
                    },confirmButton={
                        if(account!=null){
                            if(!reconnected)TextButton(enabled=!retrying,onClick={reconnect=true}){
                                Text(if(sessions.disconnected(account.scope))"Reconnect TeraBox" else "Check account")
                            }
                            TextButton(enabled=!retrying,onClick={
                                retrying=true
                                tasks.launch{
                                    try{
                                        val status=runInterruptible(Dispatchers.IO){target();retry()}
                                        status?.let{android.widget.Toast.makeText(owner,it,android.widget.Toast.LENGTH_LONG).show()}
                                        sheet.dismiss()
                                    }catch(cancelled:CancellationException){throw cancelled}
                                    catch(_:Exception){note="Could not confirm retry. Check Downloads; the original request is kept."}
                                    finally{retrying=false}
                                }
                            }){Text("Retry original")}
                        }
                    },dismissButton={TextButton(enabled=!retrying,onClick={sheet.dismiss()}){Text("Close")}})
            }}
        })
        sheet.show()
    }
}

private class ChangedPublication:Exception()
private class ChangedRole:Exception()

/** The receipt, not the current default account, determines what may be
 * renewed from a failed saving request. There is deliberately no fallback
 * to enrollment or to a generic account chooser. */
@Composable
internal fun NexusPublicationReconnect(activity:android.app.Activity,
        shown:com.azrael.pixivdumpsync.UnifiedDownloadsUi.NexusQueueEntry,close:()->Unit){
    var target by remember(shown){mutableStateOf<FgTeraboxClient.Account?>(null)}
    var changed by remember(shown){mutableStateOf(false)}
    LaunchedEffect(shown){
        try{
            target=runInterruptible(Dispatchers.IO){NexusPublicationSelection.reconnectTarget(activity,shown)}
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){changed=true}
    }
    val account=target
    if(account==null){
        AlertDialog(onDismissRequest=close,title={Text("Check TeraBox access")},text={
            if(changed)Text("This request or its saved account changed. Refresh the saving history.")
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        },confirmButton={TextButton(onClick=close){Text(if(changed)"Refresh" else "Cancel")}})
    }else CheckTeraBoxSavingAccess(account,close,recheck={
        try{check(NexusPublicationSelection.reconnectTarget(activity,shown).scope==account.scope)}
        catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){throw ChangedPublication()}
    }){close()}
}

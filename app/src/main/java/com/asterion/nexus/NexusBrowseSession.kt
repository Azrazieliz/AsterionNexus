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
        if(scopes.isNotEmpty())runInterruptible(Dispatchers.IO){
            val owner=com.openlocal.office.core.FgPermanentStorage.current(app)
            if(owner!=null&&owner.expired&&owner.browser in scopes)FgSavedBrowseAccess.restoreExpired(owner.browser)
        }
    }
    return updates.collectAsState(initial=FgSavedBrowseAccess.snapshot()).value
}

internal fun Map<String,FgSavedBrowseAccess.Observation>.disconnected(scope:String?):Boolean =
    scope!=null&&get(scope)?.state==FgSavedBrowseAccess.State.DISCONNECTED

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
internal fun BrowseReconnectAction(accounts:List<FgTeraboxClient.Account>,enabled:Boolean=true,
                                   connected:(String,FgTeraboxClient.Account)->Unit){
    val owner=accounts.singleOrNull()?:return
    val sessions=rememberTeraBoxSessions(setOf(owner.scope))
    var open by remember(owner.scope){mutableStateOf(false)}
    if(open)BrowseReconnect(owner,{open=false}){open=false;connected(owner.scope,it)}
    else if(sessions.disconnected(owner.scope))TextButton(enabled=enabled,onClick={open=true}){Text("Reconnect")}
}

@Composable
internal fun NexusSavedReconnectDialog(close:()->Unit,renewed:()->Unit)=
    FilesystemConnection(close,connected={renewed()})

@Composable
internal fun BrowseReconnect(account:FgTeraboxClient.Account,dismiss:()->Unit,
                             recheck:()->Unit={},connected:(FgTeraboxClient.Account)->Unit)=
    FilesystemConnection(dismiss,account.scope,recheck,connected)

/** One form for all surfaces. Credentials are never saved in instance state.
 * Opening a queued item can neither rebind that item nor change the owner. */
@Composable
internal fun FilesystemConnection(dismiss:()->Unit,expected:String?=null,recheck:()->Unit={},
                                  connected:(FgTeraboxClient.Account)->Unit){
    val app=LocalContext.current.applicationContext
    val tasks=rememberCoroutineScope()
    var input by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var attempt by remember{mutableIntStateOf(0)}
    val directory by produceState<Result<List<FgTeraboxClient.Account>>?>(null,attempt){
        value=try{Result.success(runInterruptible(Dispatchers.IO){
            recheck()
            FgTeraboxClient.checkedAccounts(app).also{if(expected!=null)check(it.single().scope==expected)}
        })}catch(c:CancellationException){throw c}catch(e:Exception){Result.failure(e)}
    }
    val entries=directory?.getOrNull()
    val owner=entries?.singleOrNull()
    val ready by rememberUpdatedState(connected)
    val existing=owner!=null&&!NduSettings.expired(app)
    if(existing&&!busy){
        LaunchedEffect(owner){ready(checkNotNull(owner))}
        return
    }
    fun close(){if(!busy){input="";dismiss()}}
    AlertDialog(onDismissRequest=::close,title={Text(if(owner!=null)"Reconnect" else "Connect")},text={
        Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
            when{
                directory==null->LinearProgressIndicator(Modifier.fillMaxWidth())
                entries==null->Text("Saved storage unavailable. Files and pending work are unchanged.")
                else->OutlinedTextField(input,{input=it},enabled=!busy,singleLine=true,label={Text("NDUS")},
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
                    visualTransformation=PasswordVisualTransformation())
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(error.isNotBlank())Text(error)
        }
    },confirmButton={
        if(directory?.isFailure==true)TextButton(onClick={attempt++}){Text("Retry")}
        else TextButton(enabled=entries!=null&&!busy&&input.isNotBlank(),onClick={
            val supplied=input
            input="";busy=true;error=""
            tasks.launch{
                try{
                    val verified=runInterruptible(Dispatchers.IO){
                        recheck()
                        check(FgTeraboxClient.checkedAccounts(app).singleOrNull()?.scope==owner?.scope)
                        NexusCloudPublication.connect(app,supplied)
                    }
                    ready(verified)
                }catch(c:CancellationException){throw c}
                catch(_:FgTeraboxClient.AccountUnproved){error="Couldn’t verify the original account. Saved files are unchanged."}
                catch(_:NduSettings.InvalidSessionFormat){error="Paste a valid NDUS value."}
                catch(_:FgProviderRateGate.RateLimitedException){error="Too many requests. Try again later."}
                catch(_:FgTeraboxClient.MetadataFailure){error="Access wasn’t confirmed. Check the NDUS value and try again."}
                catch(_:Exception){error="Couldn’t connect. Check your connection and try again."}
                finally{busy=false}
            }
        }){Text(if(owner==null)"Connect" else "Reconnect")}
    },dismissButton={TextButton(enabled=!busy,onClick=::close){Text("Cancel")}})
}

@Composable
internal fun NexusDownloadAccess(dismiss:()->Unit,ready:()->Unit)=FilesystemConnection(dismiss,connected={ready()})

internal fun showFilesystemConnection(owner:android.app.Activity,expected:String?=null,
                                      recheck:()->Unit={},ready:()->Unit={}){
    owner.runOnUiThread{
        if(owner.isFinishing||owner.isDestroyed)return@runOnUiThread
        val sheet=androidx.activity.ComponentDialog(owner).apply{setOwnerActivity(owner)}
        sheet.setContentView(androidx.compose.ui.platform.ComposeView(owner).apply{
            setViewCompositionStrategy(androidx.compose.ui.platform.ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent{NexusSkin{
                FilesystemConnection({sheet.dismiss()},expected,recheck){sheet.dismiss();ready()}
            }}
        })
        sheet.show()
    }
}

internal fun showRemoteImportReconnect(owner:android.app.Activity,
        shown:com.azrael.pixivdumpsync.TeraBoxRemoteQueue.Display,expectedBrowser:String){
    showFilesystemConnection(owner,expectedBrowser,recheck={
        check(com.azrael.pixivdumpsync.TeraBoxRemoteQueue(owner).use{it.loginHoldIsCurrent(shown)}&&
            NduSettings.browserForReceipt(owner,shown.accountScope)==expectedBrowser)
    }){NexusCloudPublication.restoreAsync(owner)}
}

internal fun showGalleryAccountAccess(owner:android.app.Activity,shown:com.azrael.galleryflow.GalleryRequestLedger.Request){
    val pin=shown.destination?:return
    showFilesystemConnection(owner,pin.browser,recheck={
        check(com.azrael.galleryflow.GalleryRequestLedger.accountHoldCurrent(owner,shown)&&
            NduSettings.browserForReceipt(owner,pin.upload)==pin.browser)
    }){NexusCloudPublication.restoreAsync(owner)}
}

internal fun showVideoDownloadDestination(owner:android.app.Activity,shown:com.asterion.videoflow.Video){
    showFilesystemConnection(owner,recheck={
        check(!com.azrael.pixivdumpsync.ProviderRetirement.isRetired(shown.url)&&
            com.asterion.videoflow.VideoDb(owner).use{com.asterion.videoflow.VideoPublication.mayChooseDestination(owner,it,shown)})
    }){com.azrael.pixivdumpsync.DownloadStateSignals.changed(owner)}
}

internal fun showVideoAccountAccess(owner:android.app.Activity,shown:com.asterion.videoflow.Video,
                                   pin:com.asterion.videoflow.VideoPublication.Target){
    val browser=pin.browser?:return
    showFilesystemConnection(owner,browser,recheck={
        check(com.asterion.videoflow.VideoDb(owner).use{com.asterion.videoflow.VideoPublication.reconnectHold(it,shown)}==pin&&
            NduSettings.browserForReceipt(owner,pin.scope)==browser&&!com.azrael.pixivdumpsync.ProviderRetirement.isRetired(shown.url))
    }){NexusCloudPublication.restoreAsync(owner)}
}

@Composable
internal fun NexusPublicationReconnect(activity:android.app.Activity,
        shown:com.azrael.pixivdumpsync.UnifiedDownloadsUi.NexusQueueEntry,close:()->Unit){
    FilesystemConnection(close,shown.publicationBrowser,recheck={
        check(NexusPublicationSelection.reconnectTarget(activity,shown).scope==shown.publicationBrowser)
    }){close()}
}

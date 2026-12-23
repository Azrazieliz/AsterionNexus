package com.asterion.nexus

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openlocal.office.core.FgProviderRateGate
import com.openlocal.office.core.FgTeraboxClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** A completed receipt has a read/reconnect path, not a transfer retry.
 * Shared by Downloads, paged Video history and the Gallery archive. */
internal object NexusSavedOriginalAccess {
    fun show(owner:Activity,title:String,mime:String,openLocalWith:((Uri)->Unit)?=null,
             current:()->NexusSavedOriginal.Evidence){
        if(owner.isFinishing||owner.isDestroyed)return
        val sheet=ComponentDialog(owner).apply{setOwnerActivity(owner)}
        sheet.setContentView(ComposeView(owner).apply{
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent{
                NexusSkin{
                    Review(owner,title,openLocalWith!=null,current,{sheet.dismiss()}){uri->
                        if(sheet.isShowing){
                            if(openLocalWith==null)NexusFileOpen.openSaved(owner,uri,mime,title) else openLocalWith(uri)
                            sheet.dismiss()
                        }
                    }
                }
            }
        })
        sheet.show()
        val metrics=owner.resources.displayMetrics
        sheet.window?.setLayout(minOf((metrics.widthPixels*.92f).toInt(),(metrics.density*480).toInt()),
            ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** Inline checks belong to just the settled gallery page. A quick
     * local open should not flash a reconnect sheet between every swipe. */
    @Composable fun GallerySelection(owner:Activity,title:String,current:()->NexusSavedOriginal.Evidence,
                                     close:()->Unit,accept:(Uri)->Unit){
        Review(owner,title,false,current,close,inlineReview=true,accept=accept)
    }

    @Composable private fun Review(owner:Activity,title:String,localOnly:Boolean,
                                    current:()->NexusSavedOriginal.Evidence,close:()->Unit,
                                    inlineReview:Boolean=false,accept:(Uri)->Unit){
        val app=owner.applicationContext
        var check by remember{mutableIntStateOf(1)}
        var busy by remember{mutableStateOf(true)}
        var message by remember{mutableStateOf("Checking the selected original…")}
        var account by remember{mutableStateOf<FgTeraboxClient.Account?>(null)}
        var renewal by remember{mutableStateOf<NexusSavedOriginal.Binding?>(null)}
        var reconnect by remember{mutableStateOf(false)}
        val sessions=rememberTeraBoxSessions(setOfNotNull(account?.scope))
        val signal=remember(check){CancellationSignal()}
        var interrupted by remember(check){mutableStateOf(false)}
        var explain by remember(check){mutableStateOf(!inlineReview)}
        LaunchedEffect(check){if(inlineReview){kotlinx.coroutines.delay(240L);explain=true}}
        // A ComponentDialog can stay attached while its owner is in the
        // background. Observe the actual Activity (including plain Activity
        // donors), not the sheet lifecycle. Never re-open on Resume.
        DisposableEffect(owner,signal){
            val observer=object:Application.ActivityLifecycleCallbacks{
                override fun onActivityPaused(activity:Activity){
                    if(activity!==owner)return
                    reconnect=false
                    if(!busy)return
                    interrupted=true;busy=false;explain=true
                    signal.cancel()
                }
                override fun onActivityDestroyed(activity:Activity){
                    if(activity===owner&&!inlineReview)close()
                }
                override fun onActivityCreated(activity:Activity,state:Bundle?)=Unit
                override fun onActivityStarted(activity:Activity)=Unit
                override fun onActivityResumed(activity:Activity)=Unit
                override fun onActivityStopped(activity:Activity)=Unit
                override fun onActivitySaveInstanceState(activity:Activity,state:Bundle)=Unit
            }
            owner.registerActivityLifecycleCallbacks(observer)
            onDispose{
                owner.unregisterActivityLifecycleCallbacks(observer)
                signal.cancel()
            }
        }
        LaunchedEffect(check,interrupted){
            if(interrupted||signal.isCanceled)return@LaunchedEffect
            try{
                val evidence=runInterruptible(Dispatchers.IO){current()}
                signal.throwIfCanceled()
                // An existing explicit local Open with… is not permission
                // to send a cloud document URI or a file path to another app.
                if(localOnly&&(evidence.state!=NexusSavedOriginal.State.ON_DEVICE||
                    evidence.local?.uri?.scheme!="content"))throw NexusSavedOriginal.Changed()
                val slot=evidence.binding
                account=if(slot==null)null else runInterruptible(Dispatchers.IO){
                    FgTeraboxClient.accounts(app).singleOrNull{it.scope==slot.browser}
                }
                signal.throwIfCanceled()
                renewal=slot
                message=evidence.detail
                if(evidence.openable){
                    val uri=runInterruptible(Dispatchers.IO){NexusSavedOriginal.checkedUri(app,evidence,signal,current)}
                    if(!owner.isFinishing&&!owner.isDestroyed&&!signal.isCanceled)accept(uri)
                }
            }catch(cancel:CancellationException){throw cancel}
            catch(_:NexusSavedOriginal.Changed){
                account=null;renewal=null
                message="The saved selection changed. Close this check and reopen its record. Nothing was removed."
            }catch(e:FgTeraboxClient.MetadataFailure){
                val browser=renewal?.browser
                if(e.sessionExpired&&browser!=null){
                    runInterruptible(Dispatchers.IO){
                        try{FgTeraboxClient.forScope(app,browser).checkSavedBrowseRoot(browser)}
                        catch(cancelled:CancellationException){throw cancelled}
                        catch(failed:Exception){if(Thread.currentThread().isInterrupted)throw failed}
                    }
                }
                message="TeraBox could not check this copy (code ${e.providerCode}). Receipt kept."
            }catch(_:FgProviderRateGate.RateLimitedException){
                message="TeraBox is limiting checks. Try again later. Receipt kept."
            }catch(_:Exception){
                message=if(renewal!=null)"Could not read the exact TeraBox copy. Retry the original check. Receipt kept."
                    else "Could not read the exact saved original. No other copy was opened. Receipt kept."
            }finally{if(!signal.isCanceled)busy=false}
        }
        if(busy&&!explain)return
        Surface(shape=MaterialTheme.shapes.large){
            Column(Modifier.fillMaxWidth().heightIn(max=480.dp).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                Text("Saved original",style=MaterialTheme.typography.titleLarge)
                Text(title,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleMedium)
                Text(if(interrupted)"Check paused when you left. Check again to open this original." else message,
                    style=MaterialTheme.typography.bodyMedium)
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(!busy)Text("Checking access does not download the publisher original again.",
                    style=MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    TextButton(onClick=close){Text(if(busy)"Cancel" else "Close")}
                    if(!busy)TextButton(onClick={
                        busy=true;account=null;renewal=null;message="Checking the selected original…";check++
                    }){Text("Check again")}
                }
                if(!busy&&!interrupted&&renewal!=null&&sessions.disconnected(account?.scope))OutlinedButton(onClick={reconnect=true}){Text("Reconnect original TeraBox account")}
            }
        }
        if(reconnect){
            val selected=checkNotNull(account)
            val expected=checkNotNull(renewal)
            BrowseReconnect(selected,{reconnect=false},recheck={
                if(current().binding!=expected||selected.scope!=expected.browser)throw NexusSavedOriginal.Changed()
            }){
                reconnect=false
                // Continue the explicit, exact open the owner started.
                // This only rechecks the saved copy, not its remote source.
                busy=true
                message="Account verified. Reopening this saved original…"
                check++
            }
        }
    }
}

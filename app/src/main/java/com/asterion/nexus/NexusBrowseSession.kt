package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.azrael.pixivdumpsync.NduSettings
import com.openlocal.office.core.FgTeraboxClient
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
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

@Composable
internal fun BrowseReconnect(account:FgTeraboxClient.Account,dismiss:()->Unit,connected:(FgTeraboxClient.Account)->Unit){
    val context=LocalContext.current.applicationContext
    val tasks=rememberCoroutineScope()
    // Never save or log a session, including across recreation.
    var input by remember(account.scope){mutableStateOf("")}
    var busy by remember(account.scope){mutableStateOf(false)}
    var problem by remember(account.scope){mutableStateOf(false)}
    AlertDialog(onDismissRequest={if(!busy){input="";dismiss()}},
        title={Text("Sign in for browsing")},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(account.label+" keeps its saved results. An unrecognized session opens a separate browsing account. Your upload destination and queued files will not change.")
                OutlinedTextField(input,{input=it},enabled=!busy,singleLine=true,label={Text("TeraBox session (ndus)")},
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
                    visualTransformation=PasswordVisualTransformation())
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(problem)Text("Unable to verify this session. Check access and retry.",color=MaterialTheme.colorScheme.error)
            }
        },
        confirmButton={TextButton(enabled=!busy&&input.isNotBlank(),onClick={
            val supplied=input
            input="";busy=true;problem=false
            tasks.launch{
                try{
                    val result=runInterruptible(Dispatchers.IO){
                        FgTeraboxClient.reconnectForBrowsing(context,account.scope,
                            account.label.take(42)+" · browsing",NduSettings.parseNdus(supplied))
                    }
                    connected(result)
                }catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){problem=true}
                finally{busy=false}
            }
        }){Text("Verify and open")}},
        dismissButton={TextButton(enabled=!busy,onClick={input="";dismiss()}){Text("Cancel")}}
    )
}

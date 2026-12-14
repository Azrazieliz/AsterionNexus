package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** The staging permission never doubles as the cutover permission. Inspect
 * the independent attestation first, then authorize just one transition. */
@Composable internal fun NexusK07TransferControls(
    file:File,g:NexusNativeMigration.Grant,signing:Uri,live:JSONObject,busy:Boolean,
    archive:JSONObject?,installed:JSONObject?,
    launch:(suspend(CancellationSignal)->Unit)->Unit,
    operation:((File,NexusNativeMigration.Grant,Uri,CancellationSignal)->JSONObject)->Unit
){
    val c=LocalContext.current.applicationContext
    val revision=live.getString("revision")
    val active=live.optJSONObject("nativeMigration")
    val mode=active?.optString("mode")
    val ready=live.optJSONObject("pending")?.optString("phase")=="ready"&&active==null
    if(!ready&&active==null)return
    var approved by remember(file,g,signing,revision,archive,installed){mutableStateOf<NexusK07Review.Approval?>(null)}
    var recovery by remember(file,g,signing,revision){mutableStateOf<NexusK07Recovery.Approval?>(null)}
    var confirm by remember(file,g,signing,revision){mutableStateOf<String?>(null)}
    var binding by remember(g,archive,installed){mutableStateOf<JSONObject?>(null)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&ready)launch{signal->
            approved=null
            approved=withContext(Dispatchers.IO){NexusK07Review.inspect(c,file,g,signing,signal,revision,uri)}
        }
    }
    val recoveryPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&mode in setOf("recovery-read-only","rollback-read-only"))launch{signal->
            recovery=null
            recovery=withContext(Dispatchers.IO){NexusK07Recovery.inspect(c,file,g,signing,signal,revision,uri)}
        }
    }
    Text("Canonical authority",style=MaterialTheme.typography.titleMedium)
    if(g.reviewAuthority==null){
        Text("This grant covers staging only. Select an owner grant with a separate enrolled review authority to transfer or recover K07.")
        return
    }
    if(ready){
        Text("The signed stage is ready. Transferring requires an independent reconciliation of both exact captures.")
        Text("Reviewer: "+g.reviewAuthority,style=MaterialTheme.typography.bodySmall)
        if(archive!=null&&installed!=null){
            OutlinedButton(enabled=!busy,onClick={
                launch{signal->
                    binding=withContext(Dispatchers.IO){
                        val inputs=NexusK07Review.inputs(c,g,signal,JSONObject())
                        NexusK07Review.ready(g,live,revision,inputs.binding)
                        inputs.binding
                    }
                }
            }){Text("Inspect exact review bindings")}
            binding?.let{NexusNativeReceiptDetails(it,"Source and writer fingerprints")}
            OutlinedButton(enabled=!busy,onClick={
                approved=null
                picker.launch(arrayOf("application/json","text/plain"))
            }){Text("Check signed independent review")}
            approved?.let{checked->
                Text("Independent review verified. No change to writers yet.")
                NexusNativeReceiptDetails(checked.proof,"Verified review")
                Button(enabled=!busy,onClick={confirm="activate"}){Text("Review transfer to K07")}
            }
        }else Text("Retain the complete original and installed captures above before review.")
        Text("If a transfer stopped before publication, resume it with the same review or release only its unfinished protection.")
        TextButton(enabled=!busy,onClick={confirm="release"}){Text("Recover an unpublished freeze")}
    }else{
        Text(when(mode){
            "local-k07"->"K07 is the signed authority. Legacy canonical sources remain read-only."
            "recovery-read-only"->"Native edits are paused at the latest decisions. Legacy catalogs remain protected."
            "rollback-read-only"->"The prior signed view has been restored. Neither writer is enabled."
            else->"Signed authority suspended. Check the exact native recovery state."
        })
        val authority=active?.optJSONObject("activation")?:active
        NexusNativeReceiptDetails(JSONObject().put("revision",revision).put("mode",mode)
            .put("activationParent",authority?.optString("activationParent"))
            .put("reviewDigest",authority?.optJSONObject("installedReview")?.optString("reviewDigest"))
            .put("latestReconciliation",authority?.optJSONObject("lastRecovery")?.optString("reconciliationReceipt")),
            "Signed authority proof")
        if(mode in setOf("local-k07","recovery-read-only","rollback-read-only")){
            OutlinedButton(enabled=!busy,onClick={operation{f,grant,k,s->
                NexusK07Transfer.recover(c,f,grant,k,s,revision)
            }}){Text("Verify writer protection and reopen")}
        }
        if(mode=="local-k07"){
            OutlinedButton(enabled=!busy,onClick={confirm="pause-native"}){Text("Pause K07 edits here")}
            TextButton(enabled=!busy,onClick={confirm="rollback"}){Text("Review immediate rollback")}
        }else if(mode=="recovery-read-only"||mode=="rollback-read-only"){
            val details=remember(live){runCatching{NexusK07Recovery.binding(live)}.getOrNull()}
            if(details!=null){
                Text("Only a new independent review of this stopped revision can restore editing. The original transfer review cannot be reused.")
                NexusNativeReceiptDetails(details,"Recovery review bindings")
                OutlinedButton(enabled=!busy,onClick={
                    recovery=null
                    recoveryPicker.launch(arrayOf("application/json","text/plain"))
                }){Text("Check signed recovery review")}
                recovery?.let{checked->
                    NexusNativeReceiptDetails(checked.proof,"Independent recovery verified")
                    Button(enabled=!busy,onClick={confirm=checked.proof.getString("operation")}){
                        Text(if(mode=="recovery-read-only")"Review resuming edits" else "Review restoring K07")
                    }
                }
            }else Text("The exact independent review or retained revision is unavailable. Both writers must remain stopped.")
        }
    }
    confirm?.let{action->
        val (title,details,verb)=when(action){
            "activate"->Triple("Transfer canonical authority?",
                "This protects both legacy catalogs, checks the complete installed inventory again and switches the signed K07 head. Originals, ratings and decisions are retained. Cancellation can leave the catalogs read-only until recovery.",
                "Protect and transfer")
            "pause-native"->Triple("Pause native edits?",
                "Keep every signed decision and stop new canonical edits. Restoring them requires a new independent review of this hold. Legacy catalogs stay read-only.","Pause edits")
            "resume-native"->Triple("Resume K07 edits?",
                "Keep the held decisions and restore editing only on this independently reviewed K07. The legacy catalogs stay read-only.","Resume edits")
            "reactivate"->Triple("Restore the reviewed K07?",
                "Reopen the exact signed activation from before the immediate rollback, including its decisions. Restore only the native writer.","Restore K07")
            "rollback"->Triple("Restore the prior signed view?",
                "Only the unchanged immediate activation can be restored. Both legacy and native edits will stay disabled. Nothing is deleted.","Restore read-only")
            else->Triple("Release an unfinished freeze?",
                "Only if this exact stage is still unactivated, remove the protections added by that attempt. Never release a published authority.","Release if unpublished")
        }
        AlertDialog(onDismissRequest={confirm=null},title={Text(title)},text={Text(details+"\n\nRevision "+revision)},
            dismissButton={TextButton(onClick={confirm=null}){Text("Cancel")}},
            confirmButton={TextButton(enabled=!busy&&when(action){
                "activate"->approved!=null
                "resume-native","reactivate"->recovery?.proof?.optString("operation")==action
                else->true
            },onClick={
                val checked=approved
                val verified=recovery
                confirm=null;approved=null;recovery=null
                operation{f,grant,k,s->when(action){
                    "activate"->NexusK07Transfer.activate(c,f,grant,k,s,requireNotNull(checked))
                    "pause-native"->NexusK07Transfer.transition(c,f,grant,k,s,revision,null)
                    "resume-native","reactivate"->NexusK07Transfer.transition(c,f,grant,k,s,revision,requireNotNull(verified))
                    "rollback"->NexusK07Transfer.rollback(c,f,grant,k,s,revision)
                    "release"->NexusK07Transfer.release(c,f,grant,k,s,revision)
                    else->error("Unsupported canonical authority transition")
                }}
            }){Text(verb)}})
    }
}

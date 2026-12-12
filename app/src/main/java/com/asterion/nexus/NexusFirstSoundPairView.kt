package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Actual private preview from two explicitly selected signed journals.
 * No signing credential, package writer, external plan or learning grant. */
@Composable
internal fun NexusFirstSoundPairEntry()=NexusFirstPairedEntry("E05")

@Composable
internal fun NexusFirstPairedEntry(profile:String,protect:((Uri)->Unit)?=null,onIssued:()->Unit={}){
    if(!NexusGenesisPair.canPreview(profile)||!NexusGenesisJobs.pairAvailable(true))return
    val name=NexusInitialBaselines.profiles.getValue(profile)
    var show by remember(profile){mutableStateOf(false)}
    OutlinedButton(onClick={show=true},modifier=Modifier.fillMaxWidth()){Text("Pair $name with Writing")}
    if(show)NexusFirstPairedPreview(profile,name,protect,onIssued){show=false}
}

@Composable
private fun NexusFirstPairedPreview(profile:String,name:String,protect:((Uri)->Unit)?,onIssued:()->Unit,close:()->Unit){
    val app=LocalContext.current.applicationContext
    val owner=LocalLifecycleOwner.current
    val scope=rememberCoroutineScope()
    var sources by remember{mutableStateOf<List<NexusGenesisJobs.SoundPairSource>>(emptyList())}
    var sound by remember{mutableStateOf<NexusGenesisJobs.SoundPairSource?>(null)}
    var writing by remember{mutableStateOf<NexusGenesisJobs.SoundPairSource?>(null)}
    var operator by remember{mutableStateOf<String?>(null)}
    var holdouts by remember{mutableStateOf("")}
    var status by remember{mutableStateOf("")}
    var inFlight by remember{mutableStateOf<CancellationSignal?>(null)}
    var review by remember{mutableStateOf<String?>(null)}
    var preview by remember{mutableStateOf<NexusGenesisSound.Summary?>(null)}
    var signedScope by remember{mutableStateOf<NexusGenesisJobs.SignedPairReview?>(null)}
    val p=NexusCorpusProtocol

    DisposableEffect(owner){
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)inFlight?.cancel()}
        owner.lifecycle.addObserver(observer)
        onDispose{owner.lifecycle.removeObserver(observer);inFlight?.cancel()}
    }

    fun clear(){review=null;preview=null;signedScope=null;status=""}
    fun <T> work(label:String,error:String,action:(CancellationSignal)->T,done:(T)->Unit){
        if(inFlight!=null)return
        val signal=CancellationSignal()
        inFlight=signal
        status=label
        scope.launch{
            try{
                val result=withContext(Dispatchers.IO){signal.throwIfCanceled();action(signal)}
                signal.throwIfCanceled()
                status=""
                done(result)
            }catch(cancel:CancellationException){throw cancel}
            catch(_:OperationCanceledException){status="Stopped. Nothing was issued."}
            catch(_:Exception){status=error}
            catch(_:LinkageError){status="This build could not open the Files runtime."}
            finally{inFlight=null}
        }
    }

    fun refresh(){
        work("Checking recent private acquisitions…","Could not read the recent private acquisitions.",{signal->
            NexusGenesisJobs.operator(app,false) to NexusGenesisJobs.pairCandidates(app,profile,signal)
        }){(key,rows)->clear();operator=key;sources=rows;sound=null;writing=null}
    }

    LaunchedEffect(Unit){refresh()}
    val active=inFlight==null
    val raw=review
    val result=preview
    AlertDialog(
        onDismissRequest={if(active)close() else inFlight?.cancel()},
        title={Text("$name + Writing")},
        text={
            Column(Modifier.fillMaxWidth().heightIn(max=450.dp).verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Choose two separate acquisitions. The Writing run interprets requests; the selected $name run supplies the learned specialist.")
                if(sources.none{it.member.profile==profile})Text("No complete $name run in the most recent 32 acquisitions.")
                if(sources.none{it.member.profile=="E07"})Text("No complete Writing run in the most recent 32 acquisitions.")
                for(row in sources){
                    val specialist=row.member.profile==profile
                    val selected=if(specialist)sound==row else writing==row
                    OutlinedButton(enabled=active,onClick={clear();if(specialist)sound=row else writing=row},
                        modifier=Modifier.fillMaxWidth()){
                        Text((if(selected)"Selected · " else "")+(if(specialist)"$name " else "Writing ")+
                            row.member.job.take(8)+" · "+row.member.checkpoint.take(12))
                    }
                }
                if(operator==null&&sound!=null&&writing!=null)TextButton(enabled=active,onClick={
                    work("Enrolling local operator…","Could not enroll the device operator.",
                        {NexusGenesisJobs.operator(app,true)}){operator=it;clear()}
                }){Text("Enroll device operator")}
                if(sound!=null&&writing!=null)OutlinedTextField(value=holdouts,onValueChange={
                    if(it.length<=4096){holdouts=it;clear()}
                },enabled=active,label={Text("Protected source SHA-256 values (if assigned)")},
                    modifier=Modifier.fillMaxWidth())
                if(raw!=null){
                    Text("Review: local preview only · 64 MiB source limit · expires in 30 minutes")
                    Text("Scope SHA-256: "+p.digest(raw),style=MaterialTheme.typography.bodySmall)
                    Text("Preparing or issuing an edition requires separate approval.",style=MaterialTheme.typography.bodySmall)
                }
                if(result!=null){
                    Text("Native preview derived from both selected runs. No file was retained or issued.")
                    Text("${result.chunks} chunks · ${result.sourceBytes} bytes")
                    Text("Plan SHA-256: "+result.planSha256,style=MaterialTheme.typography.bodySmall)
                    val exact=signedScope
                    if(profile=="E05"&&exact!=null&&protect!=null&&exact.sha256==result.scopeSha256){
                        NexusFirstSoundEditionEntry(exact,result,protect){onIssued();close()}
                    }
                }
                if(status.isNotBlank())Text(status)
            }
        },
        confirmButton={
            Button(enabled=active&&operator!=null&&sound!=null&&writing!=null&&result==null,onClick={
                if(raw!=null){
                    work("Running the native paired preview…","Preview refused. Check the two selections and scope expiry.",{signal->
                        val approved=p.digest(raw)
                        val signed=NexusGenesisJobs.signPreviewReview(app,p.utf8(raw),approved,signal)
                        signed to NexusGenesisJobs.previewPair(app,signed.bytes(),signed.signature(),signed.sha256,signal)
                    }){(signed,summary)->signedScope=if(profile=="E05")signed else null;preview=summary}
                }else{
                    val target=checkNotNull(sound)
                    val resolver=checkNotNull(writing)
                    val pin=checkNotNull(operator)
                    try{
                        require(target.evidenceSigner==resolver.evidenceSigner)
                        val held=holdouts.split(Regex("[,\\s]+")).filter{it.isNotBlank()}
                        require(held.distinct().size==held.size)
                        val now=System.currentTimeMillis()
                        review=NexusGenesisPair.previewReview(target.member,resolver.member,target.evidenceSigner,
                            pin,UUID.randomUUID().toString(),0,64L shl 20,held.toSet(),now,now+30L*60*1000,now)
                        status=""
                    }catch(_:Exception){status="Choose runs from the same evidence enrollment and check the protected hashes."}
                }
            }){Text(if(raw==null)"Review pair" else "Verify private preview")}
        },
        dismissButton={TextButton(onClick={if(active)close() else inFlight?.cancel()}){Text(if(active)"Close" else "Stop")}}
    )
}

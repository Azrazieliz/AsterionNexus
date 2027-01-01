package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/** Every native-transfer decision is made on Nexus, before exposing a token.
 * The Control brief never selects or executes a native revision. */
@Composable internal fun ControlPortableRevisionConsent(app:Context,close:()->Unit,grant:suspend (NexusControlSources.Pin)->Unit){
    val scope=rememberCoroutineScope()
    var profile by remember{mutableStateOf("K02")};var query by remember{mutableStateOf("")};var applied by remember{mutableStateOf("")}
    var cursor by remember{mutableStateOf<NexusResultIndex.Cursor?>(null)};var next by remember{mutableStateOf<NexusResultIndex.Cursor?>(null)}
    var offset by remember{mutableIntStateOf(0)};var exhausted by remember{mutableStateOf(false)};var selection by remember{mutableStateOf<NexusPrivateReviewSource.Binding?>(null)}
    var rows by remember{mutableStateOf<List<Pair<NexusPrivateReviewSource.Binding,String>>>(emptyList())}
    var prepared by remember{mutableStateOf<NexusControlPortableRevision.Offer?>(null)};var signal by remember{mutableStateOf<CancellationSignal?>(null)}
    var busy by remember{mutableStateOf(false)};var error by remember{mutableStateOf("")};var confirm by remember{mutableStateOf(false)}
    val pending=remember{AtomicReference<NexusControlSources.Pin?>(null)}
    val active by rememberUpdatedState(signal)
    fun discard(){pending.getAndSet(null)?.let{NexusControlPortableRevision.abandon(app.noBackupFilesDir,it)};prepared=null}
    DisposableEffect(Unit){onDispose{active?.cancel();pending.getAndSet(null)?.let{NexusControlPortableRevision.abandon(app.noBackupFilesDir,it)}}}
    BackHandler{if(busy)signal?.cancel()else close()}
    val pageSize=24
    LaunchedEffect(profile,applied,cursor,offset){
        busy=true;error="";rows=emptyList();selection=null;discard()
        try{
            if(profile.startsWith("K")){
                val page=withContext(Dispatchers.IO){NexusResultIndex.page(app,NexusResultIndex.Filter(profile=profile,query=applied,knowledgeOnly=true),cursor,pageSize)}
                rows=withContext(Dispatchers.IO){page.items.mapNotNull{item->runCatching{val row=NexusKnowledgeFiles.resolve(app,item.ref.id,item.ref.sha);NexusKnowledgeFiles.binding(row) to item.ref.title}.getOrNull()}}
                next=page.next;exhausted=next==null
            }else{
                val list=withContext(Dispatchers.IO){NexusIntegratedExecutables.portableRevisions(app,profile,offset,pageSize)}
                rows=list.first.map{it to (NexusInitialBaselines.profiles[it.profile].orEmpty()+" · "+it.revision.take(12))};exhausted=!list.second
            }
        }catch(e:CancellationException){throw e}catch(_:Exception){error="The exact retained revision index is unavailable."}finally{busy=false}
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("Share one exact native revision",style=MaterialTheme.typography.headlineSmall)
        Text("Only the selected signed revision's portable closure. No prior physical editions, Nexus paths, production grants, or unrelated files. Control receives read-only access for 15 minutes.")
        for(group in NexusControlPortableRevision.profiles.sorted().chunked(4))Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            group.forEach{role->TextButton(enabled=!busy,onClick={profile=role;cursor=null;offset=0;applied="";query=""}){Text(if(role==profile)"✓ $role" else role)}}}
        if(profile.startsWith("K")){
            OutlinedTextField(query,{query=it},label={Text("Name or revision")},modifier=Modifier.fillMaxWidth(),singleLine=true,enabled=!busy)
            TextButton(enabled=!busy,onClick={cursor=null;applied=query.trim()}){Text("Find retained Knowledge")}
        }
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        if(busy)Text("Checking…")
        rows.forEach{(pin,title)->OutlinedButton(enabled=!busy,onClick={discard();selection=pin},modifier=Modifier.fillMaxWidth()){
            Text((if(selection==pin)"Selected · " else "")+ControlApprovalDetails.label(title)+"\n"+pin.revision.take(16)+" · "+pin.bytes+" bytes")}}
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(enabled=!busy&&(cursor!=null||offset>0),onClick={cursor=null;offset=0}){Text("First page")}
            TextButton(enabled=!busy&&!exhausted,onClick={if(profile.startsWith("K"))cursor=next else offset+=pageSize}){Text("Next revisions")}
        }
        selection?.let{pin->
            Text("Exact source revision: "+pin.revision+"\nSHA-256: "+pin.sha)
            Text(if(pin.profile.startsWith("E"))"This portable executable may include trained parameters and signed reachable dependencies. It is not a request to run or train the executable." else "The portable Knowledge may include its signed observations and source evidence. Review the content you intend to share.")
            Button(enabled=!busy&&prepared==null,onClick={val stop=CancellationSignal();signal=stop;busy=true;error="";scope.launch{
                val untransferred=AtomicReference<NexusControlSources.Pin?>(null)
                try{val result=withContext(Dispatchers.IO){NexusControlPortableRevision.prepare(app,pin,stop).also{untransferred.set(it.pin)}}
                    stop.throwIfCanceled();pending.set(result.pin);untransferred.set(null);prepared=result
                }catch(e:CancellationException){throw e}catch(_:Exception){error="The exact signed revision could not be materialized and independently reopened within available resources."}
                catch(_:LinkageError){error="The matching native runtime is unavailable."}
                finally{untransferred.getAndSet(null)?.let{NexusControlPortableRevision.abandon(app.noBackupFilesDir,it)};busy=false;signal=null}
            }}){Text("Prepare exact portable revision")}
        }
        prepared?.let{offer->
            Text("Portable revision verified",style=MaterialTheme.typography.titleLarge)
            Text("Signed manifest "+offer.summary.manifest+"\nClosure "+offer.summary.closure+"\n"+offer.summary.chunks+" chunks · "+offer.summary.evidence+" evidence roots · "+offer.summary.exports+" exports\nPortable SHA-256 "+offer.pin.sha256+"\n"+offer.pin.bytes+" bytes")
            Button(enabled=!busy,onClick={confirm=true}){Text("Review read permission")}
            TextButton(enabled=!busy,onClick={discard()}){Text("Discard prepared file")}
        }
        if(busy&&signal!=null)TextButton(onClick={signal?.cancel()}){Text("Stop preparation")}
        TextButton(onClick={close()}){Text("Cancel")}
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Allow this exact portable revision?")},text={Text("Only the displayed signed portable file. Control may read and independently inspect it, but Nexus grants no compute, editing, training, or other Library access.")},confirmButton={TextButton(onClick={
        val offer=checkNotNull(prepared);confirm=false;busy=true;scope.launch{
            try{grant(offer.pin);pending.compareAndSet(offer.pin,null)}catch(e:CancellationException){throw e}catch(_:Exception){error="No scope was granted. Review the exact revision again."}finally{busy=false}
        }
    }){Text("Allow read access")}},dismissButton={TextButton(onClick={confirm=false}){Text("Back")}})
}

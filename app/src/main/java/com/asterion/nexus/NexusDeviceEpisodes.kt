package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*

/** A folder selection isn't permission to import, render or publish. The
 * review grants one local intake, then the existing order/track chooser
 * still needs a separate decision. No SAF URI or grant travels to a Worker. */
internal object NexusDeviceEpisodes {
    const val KIND="device-episode"
    private val localAuthorities=setOf("com.android.externalstorage.documents","com.android.providers.media.documents")
    fun local(tree:Uri)=tree.scheme=="content" && tree.encodedAuthority in localAuthorities &&
        tree.fragment==null && tree.query==null && DocumentsContract.isTreeUri(tree)
    fun eligible(row:DeviceChild)=!row.folder && row.size>0 && row.modified>0 &&
        row.resolved.startsWith("video/") && '*' !in row.resolved &&
        row.name.length<=256 && row.name==row.name.trim() && NexusDeviceOrganization.validName(row.name) &&
        !NexusAsterionPackage.supports(row.name,row.mime)

    data class Cost(val total:Long,val needed:Long,val available:Long){
        val fits get()=needed<=available
    }
    internal fun cost(lengths:List<Long>,local:Set<Int>,available:Long):Cost {
        require(lengths.size>=2 && lengths.all{it>0L} && local.all{it in lengths.indices})
        var total=0L;var needed=0L
        lengths.forEachIndexed{i,n->
            total=Math.addExact(total,n)
            if(i !in local)needed=Math.addExact(needed,n)
        }
        return Cost(total,needed,available)
    }
    internal fun requireLocal(item:NexusRegistry.Item,present:Boolean,temporary:Boolean) {
        check(item.sourceKind==KIND && item.accountKey=="device" && item.locationId>0 &&
            item.length>0 && item.mime.startsWith("video/") && present && !temporary){
            "A saved device episode is unavailable. Open its device folder and save it again."
        }
    }

    class ShortStorage:IOException()
    class Duplicate:IOException()
    class Changed:IOException()
    data class Step(val index:Int,val phase:String,val bytes:Long=0)
    class Input(private val app:Context,private val tree:Uri,private val epoch:String,selection:List<DeviceChild>){
        val rows=selection.toList()
        val count=AtomicInteger()
        private val registry by lazy { NexusRegistry(app) }
        private val grants by lazy { NexusSourceRegistry(app) }
        private var grantSince:Long?=null
        private fun active(){
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
        }
        private fun grant(){
            active()
            if(!local(tree)||!NexusSourceRegistry.sameConnection(epoch,grants.connections()[tree]))throw SecurityException()
            val persisted=app.contentResolver.persistedUriPermissions.singleOrNull{it.uri==tree&&it.isReadPermission}
                ?.persistedTime?.takeIf{it>0L}?:throw SecurityException()
            if(grantSince!=null && grantSince!=persisted)throw SecurityException()
            grantSince=persisted
        }
        private fun verify(row:DeviceChild){
            grant()
            if(!eligible(row)||row.uri!=NexusDeviceOrganization.uri(tree,row.id)||
                row.version!=NexusDeviceChoice.key(row.uri.toString(),row.name,row.mime,row.size,row.modified))throw Changed()
            val current=NexusDeviceOrganization.document(app,tree,row.id)
            if(current.pick!=NexusDeviceOrganization.Pick(row.id,row.name,row.mime,row.size,row.modified))throw Changed()
            grant()
        }
        // A new connection, even to the same tree, must be reviewed afresh.
        private fun original(row:DeviceChild)="episode-v1:"+epoch+":"+row.version
        private fun existing(row:DeviceChild):NexusRegistry.Item?=
            registry.findSourceIdentity(KIND,"device",original(row))?.takeIf{
                it.length==row.size && it.displayName==row.name && it.mime==row.resolved &&
                    registry.localPresent(it)&&!registry.isPublicationStaging(it.sha256)
            }
        fun inspect():Cost{
            require(rows.size>=2 && rows.distinctBy{it.uri}.size==rows.size)
            NexusEpisodeResources.rows(rows.size,1024L,"Selected device episode admission")
            val retained=mutableSetOf<Int>()
            rows.forEachIndexed{i,row->verify(row);if(existing(row)!=null)retained+=i}
            grant()
            return cost(rows.map{it.size},retained,NexusPhoneBudget.spendable(app.filesDir))
        }
        private fun exact(row:DeviceChild,item:NexusRegistry.Item):NexusRegistry.Item {
            val current=registry.findLocation(item.locationId,item.sha256)?:throw Changed()
            requireLocal(current,registry.localPresent(current),registry.isPublicationStaging(current.sha256))
            if(current.displayName!=row.name || current.mime!=row.resolved || current.length!=row.size ||
                current.registeredSelectionKey()!=item.registeredSelectionKey())throw Changed()
            return current
        }

        fun save(review:Cost,report:(Step)->Unit):List<NexusRegistry.Item>{
            check(review.fits && count.get()==0)
            if(!inspect().fits)throw ShortStorage()
            val saved=ArrayList<NexusRegistry.Item>()
            val seen=hashSetOf<String>()
            for((i,row) in rows.withIndex()){
                fun phase(label:String,n:Long=0){active();report(Step(i,label,n))}
                fun room(n:Long){
                    if(row.size-n>NexusPhoneBudget.spendable(app.filesDir))throw ShortStorage()
                }
                fun open()=checkNotNull(app.contentResolver.openInputStream(row.uri)).buffered().also{
                    try{if(NexusAsterionPackage.wire(it)!=null)throw Changed()}
                    catch(error:Throwable){it.close();throw error}
                }
                // Rehash the selected local document even on retry. A
                // matching name, timestamp and extent do not prove bytes.
                phase("Checking original")
                verify(row)
                val sha=open().use{source->
                    val exact=NexusReaderBooks.Bounded(source,row.size,::active,
                        {phase("Checking original",it)},{verify(row)})
                    NexusTranslationCheckpoint.sha(exact){Thread.currentThread().isInterrupted}
                }
                if(!seen.add(sha))throw Duplicate()
                val old=existing(row)?.takeIf{it.sha256==sha}
                val retained=if(old!=null){
                    phase("Checking Library copy")
                    check(NexusOriginalStore.matches(registry.original(old),row.size,sha){phase("Checking Library copy",it)})
                    old
                }else{
                    room(0)
                    phase("Saving private copy")
                    verify(row)
                    open().use{source->
                        val exact=NexusReaderBooks.Bounded(source,row.size,::active,
                            {room(it);phase("Saving private copy",it)},{
                                verify(row);phase("Verifying saved copy")
                            })
                        // Same atomic, readback-verified intake as Library
                        // import, never a staging or publication request.
                        registry.ingest(exact,row.name,row.resolved,KIND,"device",original(row),row.size,sha)
                    }
                }
                check(retained.sha256==sha)
                count.incrementAndGet()
                verify(row)
                saved.add(exact(row,retained))
            }
            phaseCheck(saved,report)
            return saved
        }
        private fun phaseCheck(saved:List<NexusRegistry.Item>,report:(Step)->Unit){
            check(saved.size==rows.size && saved.distinctBy{it.sha256}.size==rows.size)
            rows.forEachIndexed{i,row->
                report(Step(i,"Checking selection"))
                verify(row)
                exact(row,saved[i])
            }
            grant()
        }
    }
}

@Composable
internal fun NexusDeviceEpisodeDialog(activity:Activity,tree:Uri,epoch:String,path:String,rows:List<DeviceChild>,
                                      current:()->Boolean,close:()->Unit){
    val input=remember(activity,tree,epoch,rows){NexusDeviceEpisodes.Input(activity.applicationContext,tree,epoch,rows)}
    val active by rememberUpdatedState(current)
    val scope=rememberCoroutineScope()
    var review by remember(input){mutableStateOf<NexusDeviceEpisodes.Cost?>(null)}
    var job by remember(input){mutableStateOf<Job?>(null)}
    var stopping by remember(input){mutableStateOf(false)}
    var note by remember(input){mutableStateOf("")}
    var progress by remember(input){mutableStateOf<NexusDeviceEpisodes.Step?>(null)}
    val running=job!=null
    fun size(n:Long)=Formatter.formatFileSize(activity,n)
    fun stop(){
        stopping=true
        job?.cancel()
    }
    LaunchedEffect(input){
        try{review=runInterruptible(Dispatchers.IO){input.inspect()}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){note="The folder or selection changed. Check access and choose the videos again."}
    }
    fun save(cost:NexusDeviceEpisodes.Cost){
        if(job!=null || !active())return
        job=scope.launch(start=CoroutineStart.UNDISPATCHED){
            try{
                val saved=runInterruptible(Dispatchers.IO){
                    var last=0L;var step:NexusDeviceEpisodes.Step?=null
                    input.save(cost){next->
                        val now=android.os.SystemClock.elapsedRealtime()
                        if(step?.index!=next.index||step?.phase!=next.phase||now-last>=250){
                            last=now;step=next
                            scope.launch{if(job!=null)progress=next}
                        }
                    }
                }
                ensureActive()
                if(!active()||activity.isFinishing||activity.isDestroyed){
                    note="Selection closed. Choose the saved episodes in Library to review their order."
                }else{
                    close()
                    NexusVideoCloudEdit.openRegisteredAssembly(activity,saved)
                }
            }catch(e:Exception){
                note=when(e){
                    is CancellationException,is InterruptedIOException->"Stopped."
                    is NexusDeviceEpisodes.ShortStorage->"Not enough storage after the phone reserve."
                    is NexusDeviceEpisodes.Duplicate->"Two selected videos have identical contents. Choose one copy of each."
                    is SecurityException,is NexusDeviceEpisodes.Changed->"Folder access or a selected original changed. Select the videos again."
                    else->"Could not verify this selection. Check storage and folder access, then retry."
                }
            }finally{job=null}
        }
    }
    val cost=review
    AlertDialog(onDismissRequest={if(!running)close()},
        title={Text(if(running)"Saving episodes" else if(note.isNotEmpty())"Episode copies" else "Save videos before assembly?")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            when{
                running->{
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    val step=progress
                    if(step!=null){
                        val item=rows[step.index]
                        Text("${step.index+1} of ${rows.size} · ${item.name}")
                        Text(if(stopping)"Stopping…" else step.phase)
                        if(step.bytes>0)Text(size(step.bytes)+" of "+size(item.size))
                    }
                    Text("Verified copies stay in Library if stopped.")
                }
                note.isNotEmpty()->{
                    Text(note)
                    Text("${input.count.get()} of ${rows.size} saved or verified in Library. No assembly was started.")
                    Text("Keep this selection to retry. Already saved copies will be checked, not duplicated.")
                }
                cost==null->{LinearProgressIndicator(Modifier.fillMaxWidth());Text("Checking folder access and sizes…")}
                else->{
                    Text("${rows.size} videos · up to ${size(cost.total)} (${cost.total} bytes) in private Library storage.")
                    Text(size(cost.available)+" available after the phone reserve. The finished MP4 needs additional space.")
                    if(cost.needed<cost.total)Text("Matching Library copies are reused only after checking both files.")
                    if(!cost.fits)Text("Not enough room. Choose fewer videos or free storage before copying.")
                    Text("The originals stay in place. Nothing is uploaded. Review the order and tracks next, before starting assembly.")
                    Text(path)
                    val date=remember{java.text.DateFormat.getDateTimeInstance()}
                    for((index,item) in rows.withIndex()){
                        Text("${index+1}. ${item.name}\n${size(item.size)} · "+date.format(java.util.Date(item.modified))+
                            " · "+item.version.takeLast(10))
                    }
                }
            }
        }},
        confirmButton={
            if(!running && cost!=null && note.isEmpty() && cost.fits)
                TextButton(onClick={save(cost)}){Text("Save & review order")}
        },
        dismissButton={
            if(running)TextButton(enabled=!stopping,onClick={stop()}){Text("Stop")}
            else TextButton(onClick=close){Text(if(note.isNotEmpty())"Close" else "Cancel")}
        })
}

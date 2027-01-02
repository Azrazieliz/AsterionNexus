package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** Editorial consent is independent of the immutable artifact, learning
 * authority, measured competence, publication and cross-application sharing. */
internal object NexusWritingEditorial{
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.writing-editorial/1"
    private const val BYTES=2048L
    private val mutex=Any()

    data class Page(val text:String,val section:Int,val part:Long,val parts:Long)
    data class Status(val sections:Set<Int>,val accepted:Boolean)
    data class Earlier(val section:Int,val source:String,val bytes:Long)
    internal fun earlier(record:JSONObject,index:Int):List<Earlier>{
        val rows=record.optJSONArray("earlierContinuity")?:return emptyList()
        var last=1
        return List(rows.length()){i->
            val row=rows.getJSONObject(i)
            val section=row.getInt("section")
            val source=row.getString("sourceSha256")
            val bytes=row.getLong("bytes")
            require(section>last&&section<index&&bytes>0L&&p.sha.matches(source)&&p.sha.matches(row.getString("excerptSha256")))
            last=section
            Earlier(section,source,bytes)
        }
    }

    class Draft internal constructor(val saved:NexusIntegratedResults.Saved,private val file:File,
                                     val sections:List<E04Writing.Passage>,val scope:String,val memory:List<List<Earlier>> = emptyList(),
                                     private val observations:List<JSONObject?> = emptyList(),
                                     private val proposals:Map<Int,JSONObject> = emptyMap(),private val proposalBase:File?=null){
        fun hasProposal(section:Int)=proposals[section]!=null
        fun proposal(section:Int,signal:CancellationSignal):NexusWritingProposal.Retained{
            signal.throwIfCanceled();current()
            val retained=NexusWritingProposal.open(checkNotNull(proposalBase),checkNotNull(proposals[section]),signal::throwIfCanceled)
            current();return retained
        }
        private val stamp=file.lastModified()
        private fun current(){
            require(file.canonicalFile==file&&file.isFile&&file.length()==saved.bytes&&file.lastModified()==stamp){
                "This exact retained draft changed."
            }
        }
        fun page(section:Int,part:Long,signal:CancellationSignal):Page{
            val row=sections[section]
            val nominal=(row.bytes-1)/BYTES+1
            signal.throwIfCanceled();current()
            val displayed=RandomAccessFile(file,"r").use{source->
                // Both adjacent pages use the same aligned byte boundary.
                // No character disappears or appears twice at page edges.
                fun edge(wanted:Long):Long{
                    var offset=minOf(wanted,row.bytes)
                    while(offset<row.bytes){
                        source.seek(Math.addExact(row.offset,offset))
                        val ch=source.readUnsignedByte()
                        if((ch and 0xc0)!=0x80)break
                        offset++
                    }
                    require(offset-minOf(wanted,row.bytes)<=3L)
                    return offset
                }
                val parts=if(nominal>1&&edge(Math.multiplyExact(nominal-1L,BYTES))==row.bytes)nominal-1L else nominal
                require(part in 0 until parts)
                val first=edge(Math.multiplyExact(part,BYTES))
                val last=edge(Math.multiplyExact(part+1L,BYTES))
                val count=Math.toIntExact(last-first)
                require(count in 1..(BYTES+3).toInt())
                val raw=ByteArray(count)
                source.seek(Math.addExact(row.offset,first));source.readFully(raw)
                Page(NexusGenesisInput.exact(raw,(BYTES+3).toInt()),section,part,parts)
            }
            signal.throwIfCanceled();current()
            return displayed
        }
        /** The actual acquired semantic observation is usable for an editorial
         * comparison only after its complete literal and individual claimed
         * scalar offsets have been bound to this exact private draft. */
        internal fun observedNarrative(section:Int,signal:CancellationSignal):JSONObject?{
            val row=observations.getOrNull(section)?:return null
            signal.throwIfCanceled();current()
            val passage=sections[section]
            require(row.getString("schema")=="asterion.writing-narrative-observation/1"&&
                row.getString("literalSha256")==passage.sha&&p.sha.matches(row.getString("parserProgramDigest"))&&
                !row.getBoolean("canonicalWrite")&&!row.getBoolean("independentAcceptance"))
            val claims=row.getJSONArray("claims")
            NexusOriginalStoryState.verified(file,passage,(0 until claims.length()).map(claims::getJSONObject),signal)
            current();signal.throwIfCanceled()
            return p.copy(row)
        }
        fun verify(signal:CancellationSignal){
            current()
            NexusIntegratedResults.verify(file,saved,signal)
            current();signal.throwIfCanceled()
        }
    }

    fun open(c:Context,item:NexusIntegratedResults.Saved,signal:CancellationSignal):Draft{
        val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,item))
        require(saved==item&&saved.profile=="E07"&&saved.mime=="text/plain")
        val receipt=File(file.parentFile,"receipt.json")
        require(receipt.isFile&&receipt.canonicalFile==receipt&&receipt.length() in 1..minOf(8L shl 20,Runtime.getRuntime().maxMemory()/48))
        val record=JSONObject(receipt.readText()).getJSONObject("nativeResult")
        val index=NexusAnimationWriting.index(record,saved)
        val sections=index.getJSONArray("sections")
        val scope=p.digest(JSONObject().put("namespace",saved.namespace).put("producer",saved.producer)
            .put("revision",saved.revision).put("locator",saved.locator).put("project",saved.project)
            .put("sha256",saved.sha).put("index",index))
        val effective=NexusWritingSequence.effectiveSections(record)
        val memory=effective.mapIndexed{index,row->earlier(row,index)}
        val proposals=NexusWritingProposal.sources(record)
        require(proposals.keys.all{it in effective.indices})
        val proposalBase=saved.project?.let{project->File(c.noBackupFilesDir.canonicalFile,"writing-"+p.digest(saved.producer+"/"+project))}
        return Draft(saved,file,List(sections.length()){E04Writing.Passage.read(sections.getJSONObject(it))},scope,memory,
            effective.map{it.optJSONObject("narrativeObservation")},proposals,proposalBase)
            .also{it.verify(signal)}
    }

    private fun store(c:Context,draft:Draft)=File(c.noBackupFilesDir.canonicalFile,"nexus-writing-editorial").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }.let{base->File(base,draft.scope+".signed").also{require(it.canonicalFile==it)}}

    private fun parse(value:JSONObject,draft:Draft):Status{
        require(value.getString("schema")==SCHEMA&&value.getString("draft")==draft.scope)
        val choices=value.getJSONObject("sections")
        val accepted=choices.keys().asSequence().map{key->
            val order=checkNotNull(key.toIntOrNull())
            require(order in draft.sections.indices&&key==order.toString())
            val section=draft.sections[order]
            require(section.complete&&choices.getString(key)==section.sha)
            order
        }.toSet()
        val document=value.getBoolean("accepted")
        require(!document||accepted.size==draft.sections.size)
        return Status(accepted,document)
    }

    fun status(c:Context,draft:Draft):Status=synchronized(mutex){
        NexusPhoneReview.load(AtomicFile(store(c,draft)))?.let{parse(it,draft)}?:Status(emptySet(),false)
    }

    enum class Action{ACCEPT_SECTION,REOPEN_SECTION,ACCEPT_DRAFT,WITHDRAW_DRAFT}
    internal fun transition(status:Status,sections:List<E04Writing.Passage>,section:Int,action:Action):Status {
        require(section in sections.indices&&status.sections.all{it in sections.indices&&sections[it].complete})
        return when(action){
            Action.ACCEPT_SECTION->{
                require(sections[section].complete){"This section came from an incomplete search; revise it before acceptance."}
                if(section in status.sections)status else Status(status.sections+section,false)
            }
            Action.REOPEN_SECTION->Status(status.sections-section,false)
            Action.ACCEPT_DRAFT->{
                require(status.sections.size==sections.size){"Review and accept every section first."}
                status.copy(accepted=true)
            }
            Action.WITHDRAW_DRAFT->status.copy(accepted=false)
        }
    }
    fun save(c:Context,draft:Draft,section:Int,action:Action,signal:CancellationSignal):Status{
        require(section in draft.sections.indices)
        draft.verify(signal)
        return synchronized(mutex){
            val file=store(c,draft)
            val lock=File(file.parentFile,file.name+".lock").also{require(it.canonicalFile==it)}
            RandomAccessFile(lock,"rw").use{opened->
                checkNotNull(opened.channel.tryLock()){"Another Writing review is saving."}.use{
                    val target=AtomicFile(file)
                    val previous=NexusPhoneReview.load(target)
                    val status=previous?.let{parse(it,draft)}?:Status(emptySet(),false)
                    val next=transition(status,draft.sections,section,action)
                    val choices=JSONObject().apply{for(i in next.sections.sorted())put(i.toString(),draft.sections[i].sha)}
                    val row=JSONObject().put("schema",SCHEMA).put("draft",draft.scope)
                        .put("sections",choices).put("accepted",next.accepted)
                        .put("generation",Math.addExact(previous?.getLong("generation")?:0L,1))
                    require(parse(row,draft)==next)
                    signal.throwIfCanceled()
                    NexusPhoneReview.save(target,row)
                    require(p.same(row,checkNotNull(NexusPhoneReview.load(target))))
                    next
                }
            }
        }
    }
}

@Composable internal fun NexusWritingEditorialReview(file:NexusIntegratedResults.Saved){
    val owner=LocalContext.current
    val context=owner.applicationContext
    val scope=rememberCoroutineScope()
    var visible by remember(file.locator,file.sha){mutableStateOf(false)}
    var section by remember(file.locator,file.sha){mutableIntStateOf(0)}
    var part by remember(file.locator,file.sha){mutableLongStateOf(0)}
    var book by remember(file.locator,file.sha){mutableStateOf<NexusWritingEditorial.Draft?>(null)}
    var page by remember(file.locator,file.sha){mutableStateOf<NexusWritingEditorial.Page?>(null)}
    var status by remember(file.locator,file.sha){mutableStateOf<NexusWritingEditorial.Status?>(null)}
    var busy by remember(file.locator,file.sha){mutableStateOf(false)}
    var problem by remember(file.locator,file.sha){mutableStateOf("")}
    val signal=remember(file.locator,file.sha,visible){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    TextButton(enabled=!busy,onClick={visible=!visible}){Text(if(visible)"Close editorial review" else "Review wording by section")}
    if(!visible)return
    LaunchedEffect(signal,section,part){
        page=null;problem=""
        try {
            val draft=book?:readResultWindow{NexusWritingEditorial.open(context,file,signal)}.also{book=it}
            page=readResultWindow{draft.page(section,part,signal)}
            status=readResultWindow{NexusWritingEditorial.status(context,draft)}
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){problem="The exact retained section could not be opened for review."}
    }
    val draft=book
    val shown=page
    val current=status
    fun apply(action:NexusWritingEditorial.Action){
        val visiblePage=shown?:return
        if(draft==null||busy||visiblePage.section!=section||visiblePage.part!=part)return
        val exactSection=visiblePage.section
        busy=true;problem=""
        scope.launch{
            try{status=readResultWindow{NexusWritingEditorial.save(context,draft,exactSection,action,signal)}}
            catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){problem=e.message?.take(160)?:"Could not save this decision."}
            finally{busy=false}
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(draft!=null&&shown!=null&&shown.section==section&&shown.part==part&&current!=null){
            val selected=draft.sections[section]
            Text("Section ${section+1} of ${draft.sections.size} · ${shown.part+1}/${shown.parts}",
                style=MaterialTheme.typography.titleSmall)
            Text(shown.text)
            if(draft.hasProposal(section)){
                var compare by remember(file.sha,section){mutableStateOf(false)}
                var proposalPart by remember(file.sha,section){mutableLongStateOf(0)}
                var retained by remember(file.sha,section){mutableStateOf<NexusWritingProposal.Retained?>(null)}
                var proposed by remember(file.sha,section){mutableStateOf<NexusWritingProposal.Page?>(null)}
                var proposalError by remember(file.sha,section){mutableStateOf("")}
                TextButton(onClick={compare=!compare}){Text(if(compare)"Hide retained proposal" else "Inspect unresolved continuity proposal")}
                LaunchedEffect(signal,compare,proposalPart){
                    if(!compare)return@LaunchedEffect
                    proposed=null;proposalError=""
                    try{
                        val exact=retained?:readResultWindow{draft.proposal(section,signal)}.also{retained=it}
                        proposed=readResultWindow{exact.read(proposalPart,signal::throwIfCanceled)}
                    }catch(cancel:CancellationException){throw cancel}
                    catch(_:Exception){proposalError="The verified proposal bytes are unavailable. The original section is unchanged."}
                }
                if(compare){
                    Text("Unverified proposal · not applied to the document",style=MaterialTheme.typography.bodySmall)
                    proposed?.let{candidate->
                        Text(candidate.text)
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            TextButton(enabled=proposalPart>0,onClick={proposalPart--}){Text("Previous proposal page")}
                            TextButton(enabled=proposalPart+1<candidate.parts,onClick={proposalPart++}){Text("Next proposal page")}
                        }
                    }
                    if(proposalError.isNotBlank())Text(proposalError,style=MaterialTheme.typography.bodySmall)
                }
            }
            val citations=draft.memory.getOrNull(section).orEmpty()
            if(citations.isNotEmpty()){
                var inspect by remember(shown.section,file.sha){mutableStateOf(false)}
                TextButton(onClick={inspect=!inspect}){
                    Text(if(inspect)"Hide earlier context used" else "Earlier context used · "+citations.size)
                }
                if(inspect)for(witness in citations){
                    val currentSource=draft.sections[witness.section-1].sha==witness.source
                    Text("Section ${witness.section} · ${witness.bytes} captured bytes · "+witness.source.take(12)+
                        if(currentSource)"" else " · from before a later revision",style=MaterialTheme.typography.bodySmall)
                }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TextButton(enabled=!busy&&(part>0||section>0),onClick={
                    if(part>0)part-- else {section--;part=0}
                }){Text("Previous")}
                TextButton(enabled=!busy&&(shown.part+1<shown.parts||section+1<draft.sections.size),onClick={
                    if(shown.part+1<shown.parts)part++ else{section++;part=0}
                }){Text("Next")}
            }
            Text(if(current.accepted)"Editorially accepted by you"
                else "${current.sections.size} of ${draft.sections.size} sections accepted · Draft",
                style=MaterialTheme.typography.bodySmall)
            if(!selected.complete)Text("This section came from an incomplete search; it remains a draft.")
            else if(section in current.sections)TextButton(enabled=!busy,onClick={apply(NexusWritingEditorial.Action.REOPEN_SECTION)}){
                Text("Reopen this section")
            }else if(shown.part+1==shown.parts)TextButton(enabled=!busy,onClick={apply(NexusWritingEditorial.Action.ACCEPT_SECTION)}){
                Text("Accept this section")
            }
            if(file.project!=null)OutlinedButton(enabled=!busy,onClick={
                val target=section+1
                busy=true;problem=""
                scope.launch{
                    try{
                        val intent=readResultWindow{NexusWritingSequenceActivity.revise(context,file,target,signal)}
                        owner.startActivity(intent)
                    }catch(cancel:CancellationException){throw cancel}
                    catch(_:Exception){problem="This document needs its original general Writing edition and saved project to revise."}
                    finally{busy=false}
                }
            }){Text("Revise this section in a separate draft")}
            if(current.accepted)TextButton(enabled=!busy,onClick={apply(NexusWritingEditorial.Action.WITHDRAW_DRAFT)}){
                Text("Withdraw draft acceptance")
            }else if(current.sections.size==draft.sections.size)OutlinedButton(enabled=!busy,onClick={apply(NexusWritingEditorial.Action.ACCEPT_DRAFT)}){
                Text("Accept this exact draft")
            }
            Text("This does not train Writing, qualify its output or share the document.",style=MaterialTheme.typography.bodySmall)
        }else if(problem.isBlank())LinearProgressIndicator()
        if(problem.isNotBlank())Text(problem,color=MaterialTheme.colorScheme.error)
    }
}

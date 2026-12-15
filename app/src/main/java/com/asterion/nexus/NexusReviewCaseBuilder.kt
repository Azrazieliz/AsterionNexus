package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import kotlinx.coroutines.*
import java.security.MessageDigest

/** Private and volatile by default. No saved-state Bundle, public
 * cache, persistent document permission, or learning journal. An approved
 * encrypted preparation restores only completed labels and fingerprints. */
internal class NexusReviewDraft : ViewModel(){
    data class Source(val name:String,val uri:Uri,val sha:String)
    data class Case(val mode:String,val answers:Map<String,String>,val sources:Map<String,Source>,val row:String){
        val bytes=NexusReviewIntake.bytes(row)
        val columns=row.count{it=='\t'}.toLong()
    }
    data class Submission(val cases:List<Case>,val files:List<Uri>,val digests:Map<String,String>)
    var edition by mutableStateOf(false)
    var expanded by mutableStateOf(false)
    var bulk by mutableStateOf(false)
    var cases by mutableStateOf(emptyList<Case>())
        private set
    var mode by mutableStateOf("")
    var answers by mutableStateOf(emptyMap<String,String>())
    var sources by mutableStateOf(emptyMap<String,Source>())
    var editing by mutableStateOf<Int?>(null)
    var page by mutableIntStateOf(0)
    var shot by mutableIntStateOf(1)
    var notice by mutableStateOf("")
    var pending by mutableStateOf<String?>(null)
    val changing get()=editing!=null||answers.isNotEmpty()||sources.isNotEmpty()||pending!=null
    val missing get()=cases.flatMap{it.sources.values}.filter{it.uri==Uri.EMPTY}
    fun submission():Submission{
        val media=cases.flatMap{it.sources.values}
        return Submission(cases,media.filter{it.uri!=Uri.EMPTY}.map{it.uri},media.associate{it.name to it.sha})
    }
    fun open(snapshot:NexusReviewDraftVault.Saved){
        require(!changing&&cases.isEmpty()&&!bulk)
        reset()
        edition=snapshot.edition
        cases=snapshot.cases
        page=0;expanded=false
        notice="Private labels restored. No evaluation was approved."
    }
    fun reconnect(choices:List<Source>){
        val prior=missing.associateBy{it.name}
        val selected=choices.associateBy{it.name}
        require(selected.isNotEmpty()&&selected.size==choices.size&&selected.all{(name,row)->
            row.uri!=Uri.EMPTY&&prior[name]?.sha==row.sha
        }){"Choose only missing originals with their exact saved names and contents. Edit an unused case separately to change its reference."}
        cases=cases.map{case->case.copy(sources=case.sources.mapValues{(_,source)->selected[source.name]?:source})}
    }
    fun reset(){
        editing=null;answers=emptyMap();sources=emptyMap();mode="";shot=1;notice="";pending=null
    }
    fun wipe(){
        cases=emptyList();page=0;reset();expanded=false
    }
    fun add(form:NexusReviewQuestionnaire,variant:String){
        val data=answers+sources.mapValues{it.value.name}
        val row=form.encode(variant,data).joinToString("\t")
        val next=Case(variant,answers,sources,row)
        val index=editing?:cases.size
        val copy=cases.toMutableList()
        if(index==copy.size)copy.add(next)else copy[index]=next
        val media=copy.flatMap{it.sources.values}
        require(media.distinctBy{it.name}.size==media.size&&media.distinctBy{it.sha}.size==media.size){
            "Use distinct references with unique filenames for every case."
        }
        require(copy.distinctBy{it.row}.size==copy.size){"This case is already listed."}
        if(form.profile=="E09"&&form.edition&&variant==NexusCreatorReview.PROPOSAL_MODE){
            val name=answers.getValue("proposalAnchor").trim()
            val kind=answers.getValue("kind")
            val linked=copy.singleOrNull{it.sources["after"]?.name==name}
            require(linked!=null&&linked.answers.getValue("family").trim()==answers.getValue("family").trim()){
                "Choose the same family and target filename as the composition study."
            }
            require(copy.count{it.answers["proposalAnchor"]?.trim()==name&&it.answers["kind"]==kind}==1){
                "There is already a "+kind+" check for this study. Edit that entry instead."
            }
        }
        NexusReviewIntake.check(copy.sumOf{it.bytes}+copy.size-1,copy.sumOf{it.columns},copy.size.toLong())
        cases=copy;page=index;reset()
        notice="Case "+(index+1)+" saved to this draft. Nothing is frozen yet."
    }
    fun change(){
        val saved=cases[page]
        mode=saved.mode;answers=saved.answers;sources=saved.sources;editing=page;shot=1;notice=""
    }
    fun remove(){
        cases=cases.filterIndexed{index,_->page!=index}
        page=page.coerceAtMost(cases.lastIndex.coerceAtLeast(0));reset()
    }
    companion object{
        suspend fun choose(c:Context,uri:Uri,signal:CancellationSignal):Source=withContext(Dispatchers.IO){
            val name=NexusSealedCases.documentName(c,uri)
            require(name.none{it=='\t'||it=='\n'||it=='\r'}){"Choose a reference with a single-line filename"}
            val digest=MessageDigest.getInstance("SHA-256")
            var size=0L
            checkNotNull(c.contentResolver.openInputStream(uri)).use{input->
                val block=ByteArray(65536)
                while(true){
                    ensureActive()
                    signal.throwIfCanceled()
                    val n=input.read(block)
                    if(n<0)break
                    require(n>0){"No progress reading the reference."}
                    size=Math.addExact(size,n.toLong())
                    digest.update(block,0,n)
                }
            }
            require(size>0){"Choose a nonempty original"}
            Source(name,uri,NexusCorpusProtocol.hex(digest.digest()))
        }
    }
}

@Composable
internal fun rememberNexusReviewDraft(pin:NexusPrivateReviewSource.Binding):NexusReviewDraft{
    val owner=LocalContext.current as? ViewModelStoreOwner
    return remember(owner,pin.sha){
        owner?.let{ViewModelProvider(it)["review:"+pin.sha,NexusReviewDraft::class.java]}?:NexusReviewDraft()
    }
}

@Composable
private fun Choices(title:String,options:List<String>,selected:String?,enabled:Boolean,choose:(String)->Unit){
    Text(title,style=MaterialTheme.typography.labelLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        for(option in options)FilterChip(selected==option,{choose(option)},label={Text(option)},enabled=enabled)
    }
}

@Composable
internal fun NexusReviewCaseBuilder(profile:String,draft:NexusReviewDraft,idle:Boolean){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val form=remember(profile,draft.edition){NexusReviewQuestionnaire(profile,draft.edition)}
    var loading by remember(draft){mutableStateOf<CancellationSignal?>(null)}
    var remove by remember(draft){mutableStateOf(false)}
    val enabled=idle&&draft.pending==null
    val main=MaterialTheme.typography
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val key=draft.pending
        if(uri==null||key==null||!idle)draft.pending=null
        else {
            val signal=CancellationSignal()
            loading=signal
            scope.launch{
                try{
                    val choice=NexusReviewDraft.choose(c,uri,signal)
                    if(key==draft.pending){
                        // Disclosure is per selected sequence. Replacing
                        // that sequence cannot carry the old consent chip.
                        if(draft.mode==NexusAnimationReview.PAIR&&key=="after")
                            draft.answers=draft.answers-"disclosure"
                        draft.sources=draft.sources+(key to choice)
                        draft.notice="Reference selected. Its bytes will be checked again at freeze."
                    }
                }catch(cancel:CancellationException){throw cancel}
                catch(problem:Exception){draft.notice=if(signal.isCanceled)"Selection cancelled." else problem.message?:"Could not read this file."}
                finally{if(loading===signal){loading=null;draft.pending=null}}
            }
        }
    }
    val studies=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){files->
        if(files.isEmpty()||draft.pending!="studies"||!idle)draft.pending=null
        else {
            val signal=CancellationSignal()
            loading=signal
            scope.launch{
                try{
                    require(files.size>=3){"Choose three or more original works."}
                    val subjects=files.mapIndexed{i,uri->
                        draft.notice="Checking study original "+(i+1)+" of "+files.size
                        ("study"+i) to NexusReviewDraft.choose(c,uri,signal)
                    }.toMap()
                    if(draft.pending=="studies"){
                        draft.sources=draft.sources.filterKeys{!it.startsWith("study")}+subjects
                        draft.notice="Study originals selected. Their bytes will be rechecked before sealing."
                    }
                }catch(cancel:CancellationException){throw cancel}
                catch(problem:Exception){draft.notice=if(signal.isCanceled)"Selection cancelled." else problem.message?:"Could not read these works."}
                finally{if(loading===signal){loading=null;draft.pending=null}}
            }
        }
    }
    val reconnect=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){files->
        if(files.isEmpty()||draft.pending!="reconnect"||!idle)draft.pending=null
        else{
            val signal=CancellationSignal()
            loading=signal
            scope.launch{
                try{
                    val choices=files.mapIndexed{i,uri->
                        draft.notice="Checking original "+(i+1)+" of "+files.size
                        NexusReviewDraft.choose(c,uri,signal)
                    }
                    if(draft.pending=="reconnect"){
                        draft.reconnect(choices)
                        draft.notice="Reattached "+choices.size+" matching originals. No files were replaced."
                    }
                }catch(cancel:CancellationException){throw cancel}
                catch(problem:Exception){draft.notice=if(signal.isCanceled)"Selection cancelled." else problem.message?:"Could not reattach original files."}
                finally{if(loading===signal){loading=null;draft.pending=null}}
            }
        }
    }
    DisposableEffect(draft){onDispose{loading?.cancel();if(loading!=null)draft.pending=null}}
    if(profile=="E09"&&draft.edition){
        val checks=draft.cases.count{it.mode==NexusCreatorReview.PROPOSAL_MODE}
        Text("Composition studies · "+(draft.cases.size-checks)+" · proposal checks · "+checks,style=main.titleMedium)
    }else Text("Independent cases · "+draft.cases.size,style=main.titleMedium)
    Text("Edits stay in memory unless you save a private draft. Use only fresh, permitted references. Neither edition supplies the answers.")
    val missing=remember(draft.cases){draft.missing}
    if(missing.isNotEmpty()){
        Text("Reattach "+missing.size+" original files · "+missing.joinToString(limit=5){it.name})
        OutlinedButton(enabled=enabled&&!draft.changing,onClick={
            draft.pending="reconnect"
            try{reconnect.launch(arrayOf("*/*"))}
            catch(_:Exception){draft.pending=null;draft.notice="The Android document picker is unavailable."}
        }){Text("Match originals by name and contents")}
        if(draft.pending=="reconnect")TextButton(onClick={loading?.cancel();draft.pending=null}){Text("Cancel matching")}
    }
    if(draft.cases.isNotEmpty()){
        val selected=draft.cases[draft.page]
        Text("Case "+(draft.page+1)+" of "+draft.cases.size+" · "+selected.mode+" · "+selected.answers.getValue("family"))
        if(profile=="E09"&&draft.edition&&!draft.expanded){
            val anchor=selected.sources["after"]?.name?:selected.answers["proposalAnchor"]?.trim()
            val study=anchor?.let{name->draft.cases.firstOrNull{it.sources["after"]?.name==name}}
            if(study!=null){
                val present=draft.cases.filter{it.answers["proposalAnchor"]?.trim()==anchor}.mapNotNull{it.answers["kind"]}.toSet()
                val remaining=NexusCreatorReview.kinds.filterNot(present::contains)
                Text(if(remaining.isEmpty())"All seven proposal checks listed for "+anchor
                    else "Still needed for succession · "+anchor+": "+remaining.joinToString(),style=main.bodySmall)
                if(remaining.isNotEmpty())OutlinedButton(enabled=enabled&&!draft.changing,onClick={
                    draft.reset();draft.mode=NexusCreatorReview.PROPOSAL_MODE
                    draft.answers=mapOf("family" to study.answers.getValue("family"),
                        "proposalAnchor" to study.sources.getValue("after").name,"kind" to remaining.first())
                    draft.expanded=true
                }){Text("Add "+remaining.first()+" check to this study")}
            }else Text("The linked study is missing. Restore the study or edit this check before sealing.")
        }
        Row(Modifier.horizontalScroll(rememberScrollState())){
            TextButton(enabled=enabled&&!draft.changing&&draft.page>0,onClick={draft.page--}){Text("Previous")}
            TextButton(enabled=enabled&&!draft.changing&&draft.page<draft.cases.lastIndex,onClick={draft.page++}){Text("Next")}
            TextButton(enabled=enabled&&!draft.changing,onClick={draft.change();draft.expanded=true}){Text("Review or edit")}
            TextButton(enabled=enabled&&!draft.changing,onClick={remove=true}){Text("Remove")}
        }
        if(remove)AlertDialog(onDismissRequest={remove=false},title={Text("Remove this draft case?")},
            text={Text("Only this unsubmitted entry is removed. The original stays in place.")},
            confirmButton={TextButton(onClick={remove=false;draft.remove()}){Text("Remove entry")}},
            dismissButton={TextButton(onClick={remove=false}){Text("Keep")}})
    }
    if(!draft.expanded){
        OutlinedButton(onClick={draft.expanded=true},enabled=enabled){Text("Add an independent case")}
    }else{
        val variant=form.variants.singleOrNull()?:draft.mode
        Text(if(draft.editing==null)"New case" else "Editing case "+(draft.page+1),style=main.titleMedium)
        if(form.variants.size>1)Choices("Condition",form.variants,variant,enabled&&!draft.changing){draft.mode=it}
        if(variant in form.variants){
            val count=form.shotCount(variant,draft.answers)
            val shot=draft.shot.coerceIn(1,count)
            for(field in form.fields(variant,draft.answers,shot)){
                val key=field.key
                if(variant=="Cuts"&&key=="frames"+shot)Row{
                    TextButton(enabled=enabled&&shot>1,onClick={draft.shot=shot-1}){Text("Previous shot")}
                    TextButton(enabled=enabled&&shot<count,onClick={draft.shot=shot+1}){Text("Next shot · "+shot+" / "+count)}
                }
                when{
                    field.file->{
                        val source=draft.sources[key]
                        OutlinedButton(enabled=enabled,onClick={
                            draft.pending=key
                            try{
                                val type=when(profile){"E03"->"model/gltf-binary";"E05","E06"->"audio/*";else->"image/*"}
                                picker.launch(arrayOf(type,"application/octet-stream"))
                            }catch(_:Exception){draft.pending=null;draft.notice="The Android document picker is unavailable."}
                        }){Text((if(source==null)"Choose " else "Replace ")+field.title)}
                        if(source!=null)Text(source.name+" · "+source.sha.take(12),style=main.bodySmall)
                    }
                    field.options.isNotEmpty()->Choices(field.title,field.options,draft.answers[key],
                        enabled&&(key!="disclosure"||draft.sources["after"]!=null)){value->
                        draft.answers=draft.answers+(key to value)
                    }
                    else->OutlinedTextField(value=draft.answers[key].orEmpty(),onValueChange={value->
                        if(value.length<=1048576)draft.answers=draft.answers+(key to value)
                    },modifier=Modifier.fillMaxWidth(),label={Text(field.title)},enabled=enabled,
                        singleLine=!field.multiline,minLines=if(field.multiline)2 else 1,maxLines=if(field.multiline)6 else 1)
                }
            }
            if(profile=="E09"&&draft.edition&&variant!=NexusCreatorReview.PROPOSAL_MODE){
                val subjects=draft.sources.filterKeys{it.startsWith("study")}.values
                OutlinedButton(enabled=enabled,onClick={
                    draft.pending="studies"
                    try{studies.launch(arrayOf("image/*"))}
                    catch(_:Exception){draft.pending=null;draft.notice="The Android document picker is unavailable."}
                }){Text("Choose study originals · "+subjects.size+" selected")}
                Text(subjects.joinToString(limit=4){it.name},style=main.bodySmall)
            }
            Button(enabled=enabled,onClick={
                try{draft.add(form,variant);draft.expanded=false}
                catch(problem:Exception){draft.notice=problem.message?.takeIf{it.isNotBlank()}?:"Check the required fields and independent observations."}
            }){Text(if(draft.editing==null)"Add case to draft" else "Save changes to this case")}
        }
        TextButton(enabled=enabled,onClick={draft.reset();draft.expanded=false}){Text("Cancel entry")}
        if(loading!=null)TextButton(onClick={loading?.cancel()}){Text("Stop reading reference")}
    }
    if(draft.notice.isNotBlank())Text(draft.notice)
}

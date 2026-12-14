package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject

/** A bounded local-only view over the existing immutable result projection.
 * Never expose the search, counts, inactive candidates or unavailable reasons
 * to Control. Reopening a historical result does not select it for production. */
@Composable internal fun ControlLibraryKnowledgePicker(enabled:Boolean,prepare:(NexusResultIndex.Ref)->Unit){
    val app=LocalContext.current.applicationContext
    var open by remember{mutableStateOf(false)}
    var search by remember{mutableStateOf("")}
    var query by remember{mutableStateOf("")}
    var after by remember{mutableStateOf<NexusResultIndex.Cursor?>(null)}
    var snapshot by remember{mutableIntStateOf(0)}
    var selection by remember{mutableStateOf<NexusResultIndex.Ref?>(null)}
    TextButton(enabled=enabled,onClick={open=!open}){
        Text(if(open)"Close Creator history" else "Choose a Library revision from Creator")
    }
    if(!open)return
    Text("Current and earlier K01 results. Preparing one makes a temporary portable copy of that signed revision for your review. It does not grant access or change the active version.")
    OutlinedTextField(search,{search=it.take(96)},Modifier.fillMaxWidth(),label={Text("Character or revision")},singleLine=true,enabled=enabled)
    Row{
        TextButton(enabled=enabled,onClick={query=search;after=null;snapshot++}){Text("Search")}
        TextButton(enabled=enabled,onClick={search="";query="";after=null;snapshot++}){Text("Latest")}
    }
    var result by remember(query,after,snapshot){mutableStateOf<NexusResultIndex.Page?>(null)}
    var hints by remember(query,after,snapshot){mutableStateOf<Map<String,String>>(emptyMap())}
    var error by remember(query,after,snapshot){mutableStateOf(false)}
    LaunchedEffect(query,after,snapshot){
        try{
            val cursor=after
            val filter=NexusResultIndex.Filter(profile="K01",query=query)
            val (page,limits)=withContext(Dispatchers.IO){
                val page=NexusResultIndex.page(app,filter,cursor,6)
                val notes=mutableMapOf<String,String>()
                for(item in page.items){
                    ensureActive()
                    val ref=item.ref
                    notes[ref.key]=try{
                        val row=NexusKnowledgeFiles.resolve(app,ref.id,ref.asset)
                        require(ref.knowledge&&NexusResultIndex.knowledge(row)==ref)
                        knowledgeLimit(row,ref.bytes)
                    }catch(stop:CancellationException){throw stop}
                    catch(_:Exception){"Unavailable revision"}
                }
                page to notes
            }
            hints=limits;result=page
        }catch(stop:CancellationException){throw stop}
        catch(_:Exception){error=true}
    }
    if(error)Text("Library history unavailable. Retry with Latest.",color=MaterialTheme.colorScheme.error)
    else if(result==null)Text("Reading Creator results…")
    result?.let{page->
        if(page.incomplete)Text("Some Library revisions could not be checked. Refresh to recover.")
        if(page.items.isEmpty()&&!page.incomplete)Text("No retained Creator Character on this page.")
        for(item in page.items){
            val ref=item.ref
            val hint=hints.getValue(ref.key)
            OutlinedButton(enabled=enabled&&hint.isEmpty(),modifier=Modifier.fillMaxWidth(),onClick={selection=ref}){
                Text(ControlApprovalDetails.label(ref.title)+" · "+ref.revision.take(12)+" · "+ref.bytes+" bytes")
            }
            if(hint.isNotEmpty())Text(hint,style=MaterialTheme.typography.bodySmall)
        }
        page.next?.let{next->TextButton(enabled=enabled,onClick={after=next}){Text("Older revisions")}}
    }
    selection?.let{ref->
        AlertDialog(onDismissRequest={selection=null},title={Text("Prepare this Character?")},text={
            Text(ControlApprovalDetails.label(ref.title)+"\n"+ref.id+"\nRevision "+ref.revision+
                "\nRetained source "+ref.sha+"\n\nNexus will check this file and prepare the current signed content and reachable evidence without prior physical versions. Voice samples, private drafts and unresolved dependencies are not eligible. You will see the result before deciding whether to share.")
        },confirmButton={TextButton(enabled=enabled,onClick={selection=null;prepare(ref)}){Text("Prepare privately")}},
            dismissButton={TextButton(onClick={selection=null}){Text("Cancel")}})
    }
}

internal fun knowledgeLimit(row:JSONObject,bytes:Long):String=when{
    bytes !in 200L..NexusControlSources.MAX_BYTES -> "Outside the read allowance for this route"
    row.optBoolean("vocalEvidence")->"Vocal evidence requires separate authorization"
    row.optBoolean("visual")->"A visual study can carry additional source observations"
    row.optJSONArray("pins")?.length()!=0->"This revision has additional dependencies"
    !row.has("producerSha256")||!row.has("manifestChunk")->"Missing exact generation receipt"
    else->""
}

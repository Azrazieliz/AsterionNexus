package com.asterion.nexus

import android.content.Intent
import android.os.CancellationSignal
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

/** Pick an approved literary beat, not an instruction to another app.
 * Every input passage is inspectable before it is linked to this cut. */
@Composable internal fun AnimationWritingEditor(take:E04Take,selected:Int,enabled:Boolean,update:(E04Shot)->Unit){
    val shot=take.shots[selected]
    val active=shot.writing
    var expanded by remember{mutableStateOf(false)}
    OutlinedButton(enabled=enabled,onClick={expanded=!expanded}){
        Text(if(expanded)"Hide script" else if(active==null)"Draw on a Writing section" else "Script · section "+active.section+" of "+active.count)
    }
    if(!expanded)return
    val host=LocalContext.current
    val app=host.applicationContext
    val scope=rememberCoroutineScope()
    val available by rememberUpdatedState(enabled)
    var current by remember{mutableStateOf<NexusAnimationWriting.Book?>(null)}
    var message by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var section by remember{mutableIntStateOf(1)}
    val signal=remember{CancellationSignal()}
    DisposableEffect(Unit){onDispose{signal.cancel()}}
    fun choose(item:NexusIntegratedResults.Saved,n:Int){
        if(busy||!available)return
        busy=true;message="";current=null
        scope.launch{
            try{
                val book=withContext(Dispatchers.IO){NexusAnimationWriting.book(app,item,take.project,signal)}
                if(available){
                    section=n.coerceIn(1,book.count)
                    current=book
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){message="Choose an intact, sectioned Writing document from this project."}
            catch(_:OutOfMemoryError){message="Not enough memory to check this document."}
            finally{busy=false}
        }
    }
    fun reopen(source:E04Writing,n:Int)=choose(NexusIntegratedResults.Saved(source.result,"E07","","text/plain",
        source.file,source.bytes,source.sha,0L),n)
    Text("Animation uses your direction, the selected section and, when different, the opening and the previous section. The text stays in Writing. No automatic speech, acting, continuity or quality guarantee.")
    val idle=enabled&&!busy
    if(active!=null){
        Text("Current · "+active.sha.take(12)+" · section "+active.section,style=MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState())){
            TextButton(onClick={reopen(active,active.section)},enabled=idle){Text("Check passages")}
            TextButton(enabled=idle,onClick={update(shot.copy(writing=null))}){Text("Unlink from shot")}
        }
    }
    val last=take.shots.getOrNull(selected-1)?.writing
    if(last!=null&&last.section<last.count){
        TextButton(enabled=idle,onClick={reopen(last,last.section+1)}){Text("Continue the previous shot’s script")}
    }
    TextButton(enabled=idle,onClick={
        busy=true;message=""
        scope.launch{
            try{
                val pin=withContext(Dispatchers.IO){
                    val store=NexusIntegratedExecutables
                    val head=checkNotNull(store.current(app,"E07",signal))
                    val general=store.generalUse(app,head,signal)
                    require(!general.candidate&&general.binding.profile=="E07"&&general.binding.kind=="integrated")
                    general.binding
                }
                signal.throwIfCanceled()
                if(available)host.startActivity(Intent(host,NexusWritingSequenceActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(app,pin)).putExtra("project",take.project))
            }catch(e:CancellationException){throw e}
            catch(_:LinkageError){message="Writing needs the matching native runtime."}
            catch(_:Exception){message="Open Writing in Astra and acquire an edition first."}
            finally{busy=false}
        }
    }){Text("Write or revise in this project")}
    if(busy)Text("Checking the document…")
    if(message.isNotEmpty())Text(message,color=MaterialTheme.colorScheme.error)
    val book=current
    if(book==null){
        CreativeResultPicker(listOf("E07"),"text/plain",idle,take.project,personalRelevance=true){choose(it,1)}
        return
    }
    var entry by remember(book,section){mutableStateOf(section.toString())}
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        OutlinedTextField(entry,{entry=it.filter{c->c in '0'..'9'}.take(10)},Modifier.weight(1f),
            enabled=idle,label={Text("Section of "+book.count)},singleLine=true)
        val next=entry.toIntOrNull()
        TextButton(enabled=idle&&next!=null&&next in 1..book.count,onClick={section=checkNotNull(next)}){Text("Go")}
        TextButton(enabled=idle,onClick={current=null}){Text("Other script")}
    }
    val selectedBeat=remember(book,section){book.select(section)}
    var preview by remember(book,section){mutableStateOf<JSONObject?>(null)}
    var problem by remember(book,section){mutableStateOf(false)}
    val reading=remember(book,section){CancellationSignal()}
    DisposableEffect(reading){onDispose{reading.cancel()}}
    LaunchedEffect(reading){
        try{preview=withContext(Dispatchers.IO){book.read(selectedBeat,reading)}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){problem=true}
        catch(_:OutOfMemoryError){problem=true}
    }
    if(problem)Text("Cannot reopen these exact passages within the current allowance.",color=MaterialTheme.colorScheme.error)
    else if(preview==null)Text("Reading the selected passages…")
    preview?.let{doc->
        for((i,passage) in selectedBeat.passages.withIndex()){
            val content=doc.getJSONArray("passages").getJSONObject(i).getString("text")
            Text((if(passage.section==section)"This beat" else if(passage.section==1)"Opening" else "Prior beat")+
                " · "+passage.section+(if(!passage.complete)" · incomplete draft" else ""),style=MaterialTheme.typography.labelLarge)
            var at by remember(selectedBeat,passage){mutableIntStateOf(0)}
            val stop=minOf(content.length,at+600)
            val end=if(stop<content.length&&content[stop-1].isHighSurrogate())stop-1 else stop
            Text(content.substring(at,end))
            if(at>0||end<content.length)Row{
                TextButton(enabled=at>0,onClick={at=0}){Text("Beginning")}
                TextButton(enabled=end<content.length,onClick={at=end}){Text("Read further")}
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState())){
            TextButton(enabled=idle&&section>1,onClick={section--}){Text("Previous")}
            Button(enabled=idle&&selectedBeat!=active,onClick={update(shot.copy(writing=selectedBeat))}){Text("Use in this shot")}
            TextButton(enabled=idle&&section<book.count,onClick={section++}){Text("Next")}
        }
    }
}

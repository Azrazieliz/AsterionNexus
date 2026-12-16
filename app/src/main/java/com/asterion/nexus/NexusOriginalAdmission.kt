package com.asterion.nexus

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.*

/** Read-only display of the last explicit tile action, never a second queue.
 * Keep the response visible across a catalogue reload or rotation. The work
 * itself still belongs to the visible screen: losing it never replays a tap. */
internal class NexusOriginalAdmission:ViewModel(){
    enum class Surface{Home,Search,Suggestions,Catalogue}
    data class Result(val detail:String,val cloud:Boolean=false)
    data class Notice(val surface:Surface,val title:String,val result:Result?=null,val searchId:String?=null){
        fun belongsTo(target:Surface,session:String?)=surface==target&&searchId==session
    }
    private var current by mutableStateOf<Notice?>(null)
    val pending get()=current?.let{it.result==null}==true
    fun at(surface:Surface,searchId:String?)=current?.takeIf{it.belongsTo(surface,searchId)}
    fun close(notice:Notice){
        if(current===notice&&notice.result!=null)current=null
    }

    fun submit(scope:CoroutineScope,owner:Activity,surface:Surface,entry:NexusUnifiedEntry,
               suggestionArea:String?=null,searchId:String?=null,stillCurrent:()->Boolean={true},
               onResponse:()->Unit):Boolean{
        if(pending||!scope.isActive||owner.isDestroyed||owner.isFinishing||!stillCurrent())return false
        if(surface==Surface.Search&&searchId.isNullOrBlank())return false
        val request=Notice(surface,NexusOnlineFederationPolicy.displayTitle(entry),searchId=searchId)
        current=request
        fun publish(outcome:Result):Boolean{
            if(current!==request)return false
            if(!stillCurrent()){current=null;return false}
            current=request.copy(result=outcome)
            return true
        }
        scope.launch(start=CoroutineStart.UNDISPATCHED){
            val result=try{
                withContext(Dispatchers.IO){
                    if(surface==Surface.Suggestions||surface==Surface.Home)
                        acquireSuggestion(owner,suggestionArea?:"ALL",entry)
                    else acquireNexusEntry(owner,entry)
                }
            }catch(cancelled:CancellationException){
                publish(Result("Interrupted. Check Downloads before trying again."))
                throw cancelled
            }catch(problem:Exception){
                publish(failure(problem))
                return@launch
            }
            if(publish(response(result))&&!owner.isDestroyed&&!owner.isFinishing)onResponse()
        }
        return true
    }

    companion object{
        internal suspend fun acquireSuggestion(owner:Activity,
            pick:com.azrael.pixivdumpsync.AsterionContentSuggestions.Pick):String{
            val current=com.azrael.pixivdumpsync.AsterionContentSuggestions.currentOriginal(owner,pick)
            check(current!=null){"Suggestion changed"}
            currentCoroutineContext().ensureActive()
            return acquireNexusEntry(owner,current.nexusEntry())
        }
        /** The rendered tile is a selection, never durable acquisition
         * authority. Recheck exact identity and current source eligibility
         * immediately before dispatch, including Home's optional shelf. */
        internal suspend fun acquireSuggestion(owner:Activity,area:String,entry:NexusUnifiedEntry):String{
            val current=com.azrael.pixivdumpsync.AsterionContentSuggestions.currentOriginal(
                owner,area,requireNotNull(entry.web))
            check(sameSuggestion(entry,current?.nexusEntry())){"Suggestion changed"}
            currentCoroutineContext().ensureActive()
            return acquireNexusEntry(owner,entry)
        }
        internal fun sameSuggestion(selected:NexusUnifiedEntry,current:NexusUnifiedEntry?):Boolean=
            current!=null&&current.copy(detail=selected.detail)==selected

        // Never copy an exception, signed path or provider payload into
        // remembered UI. Only local, known decisions carry specific guidance.
        fun failure(problem:Exception):Result{
            NexusDownloadRecovery.requirement(problem)?.let{reason->
                return Result(reason.guidance,cloud=reason==NexusDownloadRequirement.ACCOUNT)
            }
            val detail=when(problem.message){
                "Publisher selection changed. Refresh the catalogue and choose the file again."->
                    "Publisher selection changed. Refresh the catalogue and choose the file again."
                "This edition changed or is already being submitted. Check Downloads."->
                    "This edition changed or is already being submitted. Check Downloads."
                "Suggestion changed"->"This suggestion changed or was already queued. Refresh before choosing again."
                "Resume downloads first"->"Downloads are paused. Resume them before selecting again."
                "The provider is no longer registered",
                "The selected original is not registered in this provider's module",
                "The item belongs to a different provider"->"Source changed. Refresh its catalogue and select the item again."
                "Select the complete comic series, not one chapter"->"Select the complete comic series, not one chapter."
                "Choose the exact publisher gallery, not a preview"->"Choose the publisher’s original gallery, not a preview."
                "No original source selected","Only HTTPS or supported torrent originals",
                "A valid HTTPS original is required","Invalid video source"->"Select an HTTPS original or a supported torrent."
                "Selected series is unavailable","Selected video is unavailable"->"That selection is unavailable. Refresh the source."
                else->"Couldn’t confirm submission. Check Downloads before trying again."
            }
            return Result(detail)
        }
        fun response(result:String):Result{
            // A gallery may append its remote label. The action title already
            // identifies the selection, so don't repeat untrusted suffixes.
            val safe=if(result.startsWith("Selected photo album queued · "))"Selected photo album queued"
                else result.trim()
            return Result(safe.takeIf{it.isNotEmpty()&&it.length<=180&&
                !it.contains("://")&&!it.contains("magnet:",true)&&!it.contains('=')&&it.none(Char::isISOControl)}
                ?:"Check Downloads for the submission status.")
        }
    }
}

@Composable
internal fun rememberOriginalAdmission(owner:Activity):NexusOriginalAdmission=remember(owner){
    ViewModelProvider(owner as ComponentActivity)[NexusOriginalAdmission::class.java]
}

@Composable
internal fun NexusOriginalNotice(admission:NexusOriginalAdmission,surface:NexusOriginalAdmission.Surface,
                                onRoute:((String)->Unit)?,searchId:String?=null){
    val notice=admission.at(surface,searchId)
    if(notice==null){
        if(admission.pending)Text("Another submission is in progress.",fontSize=12.sp,
            modifier=Modifier.padding(horizontal=10.dp),color=NexusVisual.muted)
        return
    }
    val result=notice.result
    Row(Modifier.fillMaxWidth().padding(start=10.dp,end=4.dp,top=3.dp,bottom=3.dp),
        verticalAlignment=Alignment.CenterVertically){
        Column(Modifier.weight(1f).semantics{liveRegion=LiveRegionMode.Polite}){
            if(notice.surface==surface)Text(notice.title,color=NexusVisual.silver,fontSize=12.sp,
                maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(result?.detail?:"Resolving selected original…",color=NexusVisual.text,fontSize=12.sp)
        }
        if(result!=null){
            if(onRoute!=null)Column{
                TextButton(onClick={onRoute("Transfers")}){Text("Downloads")}
                if(result.cloud)TextButton(onClick={onRoute("CloudConnect")}){Text("Connect")}
            }
            NexusFloatingAction("Close","Close submission message"){admission.close(notice)}
        }
    }
}

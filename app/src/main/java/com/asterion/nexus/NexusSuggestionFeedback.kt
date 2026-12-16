package com.asterion.nexus

import android.app.Activity
import android.content.Context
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.azrael.pixivdumpsync.AsterionContentSuggestions
import kotlinx.coroutines.*

internal fun AsterionContentSuggestions.Pick.suggestionEntry()=NexusUnifiedEntry(
    title,reason,source,web=url,preview=preview,area=requestArea,kind=kind,origin=origin,
    filename=filename,creators=creators)

/** Home and Suggestions share just the latest explicit choice. A rotation
 * must not interrupt a local write, lose its Undo or submit it twice. No
 * selected address or revision gets copied into saved-instance state. */
internal class NexusSuggestionFeedback:ViewModel(){
    private val tasks=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var undo by mutableStateOf<AsterionContentSuggestions.PreferenceUndo?>(null)
    var message by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var revision by mutableIntStateOf(0)
        private set
    val canUndo get()=undo!=null&&!busy

    override fun onCleared(){tasks.cancel()}
    fun close(){if(!busy){message="";undo=null}}

    private fun update(label:String,operation:suspend ()->Unit){
        if(busy)return
        busy=true
        message=label
        tasks.launch{
            try{operation()}
            catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){
                undo=null
                message="Couldn’t confirm the preference. Check phone storage, then reopen Suggestions."
            }finally{busy=false}
        }
    }

    fun choose(context:Context,url:String,title:String,accepted:Boolean){
        val app=context.applicationContext
        update("Saving suggestion preference…"){
            val confirmed=withContext(Dispatchers.IO){
                AsterionContentSuggestions.noteRecommendation(app,url,title,accepted)
            }
            undo=confirmed
            if(confirmed==null){
                message="No usable title or item identity. Preference not saved."
            }else{
                message=if(accepted)"Saved for future suggestions" else "Suggestion dismissed"
                revision++
            }
        }
    }

    fun undo(context:Context){
        val latest=undo?:return
        val app=context.applicationContext
        update("Undoing suggestion preference…"){
            val restored=withContext(Dispatchers.IO){
                AsterionContentSuggestions.undoRecommendation(app,latest)
            }
            undo=null
            message=if(restored)"Preference undone" else "Preference changed elsewhere. Nothing overwritten."
            revision++
        }
    }
}

@Composable
internal fun rememberSuggestionFeedback(activity:Activity):NexusSuggestionFeedback=remember(activity){
    ViewModelProvider(activity as ComponentActivity)[NexusSuggestionFeedback::class.java]
}

@Composable
internal fun NexusSuggestionNotice(activity:Activity,feedback:NexusSuggestionFeedback){
    if(feedback.message.isBlank())return
    Row(Modifier.fillMaxWidth().padding(start=10.dp,end=4.dp),verticalAlignment=Alignment.CenterVertically){
        Text(feedback.message,color=NexusVisual.text,fontSize=12.sp,
            modifier=Modifier.weight(1f).semantics{liveRegion=LiveRegionMode.Polite})
        if(feedback.canUndo)TextButton(onClick={feedback.undo(activity)}){Text("Undo")}
        if(!feedback.busy)NexusFloatingAction("Close","Close preference message"){feedback.close()}
    }
}

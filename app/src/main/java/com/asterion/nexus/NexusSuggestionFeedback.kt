package com.asterion.nexus

import android.app.Activity
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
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
    filename=filename,creators=creators,publisherBook=publisherBook,reviewCurrentPost=reviewCurrentPost,
    sourceRegistration=registration)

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

    data class Editor(val prior:AsterionContentSuggestions.Interests?=null,val draft:String="",
                      val problem:String="",val loading:Boolean=false,val saving:Boolean=false,
                      val needsReload:Boolean=false)
    var editor by mutableStateOf<Editor?>(null)
        private set

    override fun onCleared(){tasks.cancel()}
    fun close(){if(!busy){message="";undo=null}}

    fun loadInterests(context:Context){
        if(busy||editor?.saving==true||editor?.loading==true)return
        val app=context.applicationContext
        val reading=Editor(loading=true)
        editor=reading
        tasks.launch{
            val loaded=try{
                val prior=withContext(Dispatchers.IO){AsterionContentSuggestions.interests(app)}
                Editor(prior,prior.text)
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){Editor(problem="Couldn’t read local interests.",needsReload=true)}
            if(editor===reading)editor=loaded
        }
    }

    fun closeInterests(){if(editor?.saving!=true)editor=null}
    fun typeInterests(raw:String){
        val prior=editor?:return
        if(prior.saving||prior.loading||prior.needsReload)return
        editor=if(raw.length>AsterionContentSuggestions.INTEREST_DRAFT_LIMIT)
            prior.copy(problem="Paste a shorter list. No part of that edit was applied.")
        else prior.copy(draft=raw,problem="")
    }
    fun saveInterests(context:Context){
        val input=editor?:return
        val prior=input.prior?:return
        if(input.saving||input.loading||input.needsReload||input.problem.isNotBlank())return
        val app=context.applicationContext
        editor=input.copy(saving=true)
        tasks.launch{
            try{
                val saved=withContext(Dispatchers.IO){
                    AsterionContentSuggestions.updateInterests(app,prior,input.draft)
                }
                if(saved){
                    revision++
                    editor=null
                }else editor=input.copy(needsReload=true,problem="Interests changed elsewhere. Reload before editing.")
            }catch(cancelled:CancellationException){throw cancelled}
            catch(invalid:AsterionContentSuggestions.InvalidInterests){
                editor=input.copy(problem=invalid.reason)
            }catch(_:Exception){
                editor=input.copy(needsReload=true,problem="Couldn’t confirm the save. Check phone storage and reload.")
            }
        }
    }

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
                AsterionContentSuggestions.noteRecommendation(app,url,title,accepted,confirm=true)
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
                AsterionContentSuggestions.undoRecommendation(app,latest,confirm=true)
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
internal fun NexusInterestEditor(activity:Activity,feedback:NexusSuggestionFeedback){
    val editor=feedback.editor?:return
    AlertDialog(onDismissRequest=feedback::closeInterests,title={Text("My interests")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("These phrases rank results already saved on this phone. They don’t start searches, follow creators or download anything.")
            if(editor.loading||editor.saving)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(editor.prior!=null){
                OutlinedTextField(value=editor.draft,onValueChange=feedback::typeInterests,
                    modifier=Modifier.fillMaxWidth(),enabled=!editor.saving&&!editor.needsReload,
                    label={Text("One interest per line")},minLines=3,maxLines=8)
                Text("Up to 240 names or phrases. Commas and semicolons also separate interests. Matching spellings count once.",
                    color=NexusVisual.muted,fontSize=12.sp)
                if(editor.draft.isNotBlank())TextButton(enabled=!editor.saving&&!editor.needsReload,
                    onClick={feedback.typeInterests("")}){Text("Clear list")}
            }
            if(editor.problem.isNotBlank())Text(editor.problem,color=NexusVisual.error,
                modifier=Modifier.semantics{liveRegion=LiveRegionMode.Polite})
        }},confirmButton={
            if(editor.needsReload)TextButton(onClick={feedback.loadInterests(activity)}){Text("Reload")}
            else TextButton(enabled=editor.prior!=null&&editor.prior.text!=editor.draft&&
                !editor.saving&&editor.problem.isBlank(),onClick={feedback.saveInterests(activity)}){
                Text(if(editor.draft.isBlank()&&editor.prior?.text?.isNotBlank()==true)"Save empty list" else "Save")
            }
        },dismissButton={TextButton(enabled=!editor.saving,onClick=feedback::closeInterests){Text("Cancel")}})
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

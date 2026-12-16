package com.asterion.nexus

import android.app.Activity
import android.os.CancellationSignal
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Rejoin only the ordered selection after a sort or interrupted listing.
 * A matching SHA at another location never satisfies a missing choice.
 * Nothing is added, removed, uploaded or assembled by lookup alone. */
@Composable
internal fun NexusRegisteredSelectionBar(
    selection:NexusFolderSelectionState,loadedVersions:Map<String,NexusRegistry.Item>,
    indexComplete:Boolean,indexFailure:Boolean,loading:Boolean,reload:()->Unit,
    handoff:NexusHomeHandoff,details:(NexusRegistry.Item)->Unit
){
    val activity=LocalContext.current as Activity
    var selected by selection
    val expected=selected
    if(expected.isEmpty())return
    val loaded=remember(expected,loadedVersions){expected.mapNotNull{loadedVersions[it]}}
    var lookup by remember(selection.menuKey,loadedVersions,indexFailure){mutableStateOf<CancellationSignal?>(null)}
    var lookupFailed by remember(selection.menuKey,loadedVersions,indexFailure){mutableStateOf(false)}
    var recovery by remember(loadedVersions,indexFailure){
        mutableStateOf<Pair<List<String>,List<NexusRegistry.Item>>?>(null)
    }
    LaunchedEffect(expected){if(recovery?.first!=expected)recovery=null}
    lookup?.let{attempt->
        DisposableEffect(attempt){onDispose{attempt.cancel()}}
        LaunchedEffect(attempt){
            try{
                val matches=withContext(Dispatchers.IO){
                    NexusRegistry(activity.applicationContext).recoverDeviceSelection(expected,attempt)
                }
                if(lookup===attempt&&!attempt.isCanceled&&selected==expected)recovery=expected to matches
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){if(lookup===attempt&&!attempt.isCanceled&&selected==expected)lookupFailed=true}
            finally{if(lookup===attempt)lookup=null}
        }
    }
    val recovered=recovery?.takeIf{it.first==expected}?.second
    val chosen=recovered?:loaded
    val exact=chosen.size==expected.size
    val resolved=indexComplete||recovered!=null
    fun cancelLookup(){lookup?.cancel();lookup=null}
    fun clear(){
        if(selected!=expected)return
        cancelLookup()
        selected=emptyList()
    }
    val collection=NexusSelectionAction("Add to collection",exact&&!loading&&!indexFailure){
        if(selected==expected){
            handoff.cancel()
            NexusCollectionActions.addRegistered(activity,chosen,::clear)
        }
    }
    val primary=when{
        lookup!=null->NexusSelectionAction("Cancel check",run=::cancelLookup)
        indexFailure->NexusSelectionAction("Retry",!loading,reload)
        exact&&chosen.size==1->NexusSelectionAction("File actions"){
            if(selected==expected)details(chosen.single())
        }
        exact->collection
        !resolved->NexusSelectionAction(if(lookupFailed)"Retry selection" else "Find selected",!loading){
            if(selected==expected&&lookup==null){
                lookupFailed=false
                lookup=CancellationSignal()
            }
        }
        chosen.isEmpty()->NexusSelectionAction("Clear",run=::clear)
        else->NexusSelectionAction("Keep ${chosen.size}"){
            if(selected==expected){
                selected=chosen.map{it.registeredSelectionKey()}
                if(recovered!=null)recovery=selected to chosen
            }
        }
    }
    val caption=when{
        lookup!=null->"Checking ${expected.size} selected…"
        lookupFailed->"Selection check failed"
        exact->"${expected.size} selected"
        resolved->"${expected.size-chosen.size} changed or missing"
        else->"${chosen.size} of ${expected.size} loaded"
    }
    NexusSelectionBar(selection.menuKey+":"+primary.label,caption,
        Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),primary,
        options=buildList{
            if(lookup==null&&!indexFailure){
                if(exact&&chosen.size==1)add(collection)
                if(exact&&chosen.any(NexusPhoneUpload::libraryCandidate))
                    add(NexusSelectionAction("Upload to TeraBox",!loading){
                        if(selected==expected){
                            handoff.cancel()
                            NexusPhoneUploadActions.offerLibraryBatch(activity,chosen)
                        }
                    })
                if(loadedVersions.isNotEmpty())add(NexusSelectionAction("Select all loaded files"){
                    if(selected==expected)selected=(expected+loadedVersions.keys).distinct()
                })
                if(exact&&chosen.size>1&&chosen.all{it.mime.startsWith("video/")})
                    add(NexusSelectionAction("Assemble episodes",!loading){
                        if(selected==expected)NexusVideoCloudEdit.openRegisteredAssembly(activity,chosen)
                    })
            }
        },onClear=::clear)
}

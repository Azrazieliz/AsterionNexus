package com.ailm.android.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ailm.android.startup.AppBootstrap
import com.ailm.android.runtime.StandaloneRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import com.ailm.android.ui.navigation.AppDestination
import com.ailm.android.ui.viewmodel.AppViewModel

/** Directly reuse the complete Core ViewModel and native content screens.
 * Nexus owns the only permanent navigation; no donor Activity or NavHost.
 */
@Composable
fun NexusCorePane(section:String,onRoute:(String)->Unit){
    val context=LocalContext.current
    val root=when(section){
        "CoreGallery"->AppDestination.LibraryBrowser
        "Collections","Preference suggestions"->AppDestination.Collections
        "Taxonomy"->AppDestination.Tags
        "Review"->AppDestination.ReviewQueue
        "Intelligence"->AppDestination.PluginManager
        else->if(section.startsWith("Core:"))AppDestination.valueOf(section.substringAfter(":")) else AppDestination.Automation
    }
    var active by rememberSaveable(section){mutableStateOf(root.name)}
    var attempt by remember { mutableIntStateOf(0) }
    var bootReady by remember{mutableStateOf(AppBootstrap.isInitializationCompleted())}
    LaunchedEffect(attempt){
        AppBootstrap.initializeApplication(context.applicationContext)
        AppBootstrap.awaitInitialization()
        bootReady=true
    }
    if(!bootReady||!AppBootstrap.isRuntimeInitialized()){
        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if(!bootReady) {
                    CircularProgressIndicator()
                    Text("Opening the artwork catalog", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text("The artwork catalog could not be opened", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = {
                        bootReady = false
                        AppBootstrap.retryInitialization(context.applicationContext)
                        attempt++
                    }) { Text("Retry") }
                }
            }
        }
        return
    }
    val vm:AppViewModel=viewModel()
    val screen=AppDestination.valueOf(active)
    BackHandler(enabled=screen!=root){active=root.name}
    fun navigate(next:AppDestination){
        when(next){
            AppDestination.Dashboard,AppDestination.LibraryBrowser->onRoute("Core:LibraryBrowser")
            AppDestination.Collections->onRoute("Collections")
            AppDestination.Automation->onRoute("Activity")
            AppDestination.ReviewQueue->onRoute("Review")
            AppDestination.Tags->onRoute("Taxonomy")
            AppDestination.KnowledgePacks->active=AppDestination.FusionDatabase.name
            AppDestination.Downloads->onRoute("Cloud")
            // Existing Core specialist views are contextual, not new global tabs.
            else->active=next.name
        }
    }
    ScreenScaffold(destination=screen,onNavigate=::navigate,appViewModel=vm,
        artworkSuggestionsOnly=section=="Preference suggestions"&&screen==root)
}

/** Native Core metadata, corrections and learned ratings for the exact opened
 * original. No new taxonomy, recognizer, rating store or donor Activity. */
@Composable
fun NexusCoreArtworkMetadata(imageId:Int,revision:Int,onClose:()->Unit){
    val vm:AppViewModel=viewModel()
    var ready by remember(imageId,revision){mutableStateOf(false)}
    var error by remember(imageId,revision){mutableStateOf<String?>(null)}
    var retry by remember{mutableIntStateOf(0)}
    LaunchedEffect(imageId,revision,retry){
        ready=false;error=null
        try{
            val row=withContext(Dispatchers.IO){StandaloneRuntime.searchByImageId(imageId)}
                ?:throw IllegalStateException("The selected artwork is not indexed")
            vm.setActiveViewerContext(listOf(row))
            vm.selectImage(row)
            ready=true
        }catch(cancelled:CancellationException){throw cancelled}
        catch(failure:Exception){error=failure.message?:"Artwork metadata unavailable"}
    }
    if(ready){
        ScreenScaffold(AppDestination.ImageViewer,{onClose()},vm,artworkMetadataOnly=true)
    }else Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
        if(error==null)CircularProgressIndicator()
        else Column(horizontalAlignment=Alignment.CenterHorizontally){
            Text(error.orEmpty())
            TextButton(onClick={retry++}){Text("Retry")}
        }
    }
}

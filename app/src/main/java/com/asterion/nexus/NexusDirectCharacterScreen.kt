package com.asterion.nexus

import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable internal fun NexusDirectCharacterScreen(activity:NexusKnowledgeCreationActivity,pin:NexusPrivateReviewSource.Binding?,project:String,
    initialName:String="",initialSeries:String="",canonicalId:String?=null,onBack:()->Unit){
    var name by rememberSaveable{mutableStateOf(initialName)}
    var series by rememberSaveable{mutableStateOf(initialSeries)}
    var originalConcept by rememberSaveable{mutableStateOf("")}
    var selectedIdentity by rememberSaveable{mutableStateOf(canonicalId)}
    var running by remember{mutableStateOf<CancellationSignal?>(null)}
    var matches by remember{mutableStateOf<List<NexusDirectCharacterLookup.Member>>(emptyList())}
    var message by remember{mutableStateOf("")}
    var selected by remember{mutableStateOf<NexusDirectCharacterLookup.Member?>(null)}
    selected?.let{member->NexusDirectReferenceCreatorScreen(activity,"K01",pin,project,member){selected=null};return}
    val scope=rememberCoroutineScope()
    val active by rememberUpdatedState(running)
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    BackHandler{if(running!=null)running?.cancel()else onBack()}
    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={if(running!=null)running?.cancel()else onBack()}){Text("‹  Back")}
            Text("Create a Character",style=MaterialTheme.typography.headlineSmall)
            OutlinedTextField(name,{name=it;selectedIdentity=null;matches=emptyList()},label={Text("Character name")},enabled=running==null,modifier=Modifier.fillMaxWidth(),singleLine=true)
            OutlinedTextField(series,{series=it;selectedIdentity=null;matches=emptyList()},label={Text("Series")},enabled=running==null,modifier=Modifier.fillMaxWidth(),singleLine=true)
            Button(enabled=running==null&&name.isNotBlank()&&series.isNotBlank(),onClick={
                val requestedName=name.trim();val work=series.trim();val exactIdentity=selectedIdentity;val signal=CancellationSignal()
                running=signal;matches=emptyList();message="Checking the living index and original identity…"
                scope.launch{
                    try{
                        val result=withContext(Dispatchers.IO){NexusDirectCharacterLookup.find(activity.applicationContext,requestedName,work,signal,exactIdentity)}
                        matches=result.matches
                        message=if(matches.isEmpty())"No verified match in the selected series." else "Verified identity matches"
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(_:OperationCanceledException){message="Search stopped."}
                    catch(e:NexusK07Wikidata.Ambiguous){message="More than one source matches that series. Enter its exact title."}
                    catch(_:Exception){message="The current index or public source could not be reached. Retry without changing any Knowledge."}
                    finally{if(running===signal)running=null}
                }
            }){Text("Find Character")}
            // Original authorship is a separate operation. It never uses a
            // catalog lookup or an unidentified downloaded image as identity.
            if(canonicalId==null){
                OutlinedTextField(originalConcept,{originalConcept=it},label={Text("Original character concept (optional)")},
                    enabled=running==null,modifier=Modifier.fillMaxWidth())
                TextButton(enabled=running==null&&(name.isNotBlank()||originalConcept.isNotBlank()),onClick={
                    val identity=name.trim();val brief=originalConcept;val signal=CancellationSignal()
                    running=signal;matches=emptyList()
                    scope.launch{
                        try{
                            withContext(Dispatchers.IO){NexusOriginalInitiative.enqueueAuthoredCharacter(activity.applicationContext,identity,brief,project,signal)}
                            message="Original character design scheduled. Its verified authored result will build the Character Knowledge automatically."
                        }catch(stop:CancellationException){signal.cancel();throw stop}
                        catch(_:OperationCanceledException){message="Original character creation stopped."}
                        catch(e:Exception){message=e.message.orEmpty().ifBlank{"The required native character producer is unavailable."}}
                        finally{if(running===signal)running=null}
                    }
                }){Text("Create original character")}
            }
            if(running!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={running?.cancel()}){Text("Stop")}}
            if(message.isNotBlank())Text(message)
            matches.forEach{item->
                Text(item.name+" · "+item.series,style=MaterialTheme.typography.titleMedium)
                val saved=item.saved
                if(saved!=null)Button(onClick={activity.startActivity(NexusKnowledgeFiles.opening(activity,saved))}){Text("Open Character")}
                else {
                    Button(onClick={selected=item}){Text("Create Character")}
                    if(item.researchSetup!=null)TextButton(onClick={activity.startActivity(NexusNativeResearchActivity.characterReferences(activity,item.researchSetup,item.name,item.series))}){
                        Text("Continue retained research")
                    }
                }
            }
        }
    }
}

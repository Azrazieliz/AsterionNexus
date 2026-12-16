package com.ailm.android.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ailm.android.runtime.FusionDuplicateConsolidation
import com.ailm.android.runtime.StandaloneRuntime
import kotlinx.coroutines.*

@Composable
internal fun DuplicateComparison(
    reviewId:Long, busy:Boolean, onOpen:(Int)->Unit, onChanged:()->Unit,
) {
    var show by remember(reviewId){mutableStateOf(false)}
    TextButton(onClick={show=true},enabled=!busy){Text("Compare and choose a survivor")}
    if(!show)return
    DuplicateComparisonSheet(reviewId,busy,onOpen){changed->
        show=false
        if(changed)onChanged()
    }
}

@Composable
internal fun DuplicateComparisonSheet(
    reviewId:Long,busy:Boolean,onOpen:(Int)->Unit,
    openPinned:(suspend (Int,String,StandaloneRuntime.NexusRatingSource)->Unit)?=null,onClosed:(Boolean)->Unit,
){
    val scope=rememberCoroutineScope()
    var plan by remember(reviewId){mutableStateOf<FusionDuplicateConsolidation.PairReview?>(null)}
    var keeper by remember(reviewId){mutableStateOf(0)}
    var saving by remember(reviewId){mutableStateOf(false)}
    var opening by remember(reviewId){mutableStateOf(false)}
    var showAll by remember(reviewId){mutableStateOf(false)}
    var failure by remember(reviewId){mutableStateOf(false)}
    var receipt by remember(reviewId){mutableStateOf<Long?>(null)}
    LaunchedEffect(reviewId){
        try {
            plan=withContext(Dispatchers.IO){StandaloneRuntime.compareDuplicate(reviewId)}
        } catch(e:CancellationException){throw e}
        catch(_:Exception){failure=true}
    }
    fun close()=onClosed(receipt!=null)
    AlertDialog(
        title={Text("Choose the primary artwork")},
        onDismissRequest={if(!saving)close()},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                val pair=plan
                when {
                    receipt!=null -> Text("Metadata combined · receipt #$receipt. Both originals retained. Open Duplicate decisions to undo or release an eligible offline copy.")
                    failure -> Text("This comparison could not be verified. Check access and refresh both originals. No storage was released.",
                        color=MaterialTheme.colorScheme.error)
                    pair==null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> {
                        Text("Both records have the same saved fingerprint. On confirmation, Nexus reads both full originals again, including any cloud copy.")
                        for (item in listOf(pair.first,pair.second)){
                            val origin=if(item.source.account==null)"Library" else "TeraBox"
                            Row(Modifier.fillMaxWidth()) {
                                RadioButton(selected=keeper==item.id,enabled=!saving&&!opening,onClick={keeper=item.id})
                                Column(Modifier.weight(1f)) {
                                    Text(item.name,style=MaterialTheme.typography.titleSmall)
                                    Text("$origin · #${item.id} · "+if(item.rating<0)"Unrated" else "${item.rating}/100")
                                    item.source.path?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
                                    if(item.personalTags.isNotBlank())Text(item.personalTags.replace("|",", "),style=MaterialTheme.typography.bodySmall)
                                    TextButton(enabled=!saving&&!opening,onClick={
                                        opening=true
                                        scope.launch{
                                            try{
                                                check(withContext(Dispatchers.IO){StandaloneRuntime.compareDuplicate(reviewId)}==pair)
                                                if(openPinned==null)onOpen(item.id)
                                                else openPinned(item.id,item.name,item.source)
                                            }catch(e:CancellationException){throw e}
                                            catch(_:Exception){failure=true}
                                            finally{opening=false}
                                        }
                                    }){Text("Open original")}
                                }
                            }
                        }
                        if(keeper>0){
                            val target=pair.selected(keeper)
                            val additions=pair.newMemberships(keeper)
                            Text("Keep #$keeper · ${target.name}",style=MaterialTheme.typography.titleMedium)
                            Text("Combined labels: "+pair.newLabels(keeper).replace("|",", ").ifBlank{"None"})
                            if(!target.favorite && pair.other(keeper).favorite)Text("Also mark the primary artwork as a favourite.")
                            if(additions.isNotEmpty()){
                                Text("Add to ${additions.size} manual collections:")
                                Text((if(showAll)additions else additions.take(10)).joinToString(", "){it.name})
                                if(additions.size>10)TextButton(onClick={showAll=!showAll}){
                                    Text(if(showAll)"Show fewer" else "Show all ${additions.size}")
                                }
                            }
                            Text("Ratings, subject corrections and source records stay separate. This does not release storage.")
                        }
                        if(saving){
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text("Checking both originals…")
                        }
                    }
                }
            }
        },
        confirmButton={
            if(receipt==null&&!failure)Button(enabled=keeper>0&&!busy&&!saving&&!opening,onClick={
                val selected=plan ?: return@Button
                saving=true
                scope.launch {
                    try {
                        receipt=withContext(Dispatchers.IO){
                            val job=currentCoroutineContext()
                            StandaloneRuntime.consolidateDuplicate(selected,keeper){job.isActive}
                        }
                    } catch(e:CancellationException){throw e}
                    catch(_:Exception){failure=true}
                    finally{saving=false}
                }
            }) { Text("Verify and combine") }
        },
        dismissButton={TextButton(onClick={close()}){Text(if(saving)"Stop" else "Close")}}
    )
}

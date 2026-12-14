package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

private data class ProposalReview(val summary:NexusCreatorObservation.Summary,val origin:String?,val count:Int)

@Composable
internal fun NexusProposalReview(file:NexusIntegratedResults.Saved){
    var open by rememberSaveable(file.locator,file.sha){mutableStateOf(false)}
    TextButton(onClick={open=!open}){Text(if(open)"Hide construction" else "Inspect proposal and linked Knowledge")}
    if(!open)return
    val context=LocalContext.current.applicationContext
    var page by rememberSaveable(file.locator,file.sha){mutableIntStateOf(0)}
    var attempt by remember(file){mutableIntStateOf(0)}
    val signal=remember(file,attempt){CancellationSignal()}
    var pages by remember(file,attempt){mutableStateOf<NexusIntegratedResults.ObservationPages?>(null)}
    var current by remember(file,attempt,page){mutableStateOf<ProposalReview?>(null)}
    var failure by remember(file,attempt,page){mutableStateOf<String?>(null)}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(file,attempt,page){
        val index=page
        try{
            val source=pages?:runInterruptible(Dispatchers.IO){
                NexusIntegratedResults.observations(context,file,signal)
            }.also{pages=it}
            current=runInterruptible(Dispatchers.IO){
                val verified=source.verified(if(source.count==1)0 else index,signal)
                val rows=verified.records
                val record=rows.getJSONObject(if(source.count==1)index else 0)
                val summary=NexusCreatorObservation.inspect(record.optJSONObject("payload")?:record)
                signal.throwIfCanceled()
                ProposalReview(summary,verified.origin,if(source.count==1)rows.length() else source.count)
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(_:OutOfMemoryError){failure="Not enough memory for this record. The saved original is unchanged."}
        catch(_:Exception){failure="This record could not be verified. No issue link was inferred."}
    }
    val error=failure
    val shown=current
    when{
        error!=null->{
            Text(error,color=NexusVisual.error)
            TextButton(onClick={attempt++}){Text("Retry verification")}
            if(page>0)TextButton(onClick={page=0}){Text("First record")}
        }
        shown==null->Text("Verifying the retained construction…")
        else->{
            if(shown.count>1)Row(verticalAlignment=Alignment.CenterVertically){
                TextButton(enabled=page>0,onClick={page--}){Text("Previous")}
                Text("Record ${page+1} of ${shown.count}",style=MaterialTheme.typography.labelMedium)
                TextButton(enabled=page+1<shown.count,onClick={page++}){Text("Next")}
            }
            Text(shown.summary.title,style=MaterialTheme.typography.titleMedium)
            for(line in shown.summary.lines)Text(line,style=MaterialTheme.typography.bodyMedium)
            Text("A proposal is not issued Knowledge or a quality verdict.",style=MaterialTheme.typography.bodySmall)
            if(shown.summary.candidate){
                if(shown.origin==null)Text("No exact issue link recorded. Browse retained revisions in Knowledge.",
                    style=MaterialTheme.typography.bodySmall)
                else NexusRetainedWorkShelf(NexusResultIndex.Filter(knowledgeOnly=true,proposal=shown.origin),
                    "Knowledge from this proposal")
            }
        }
    }
}

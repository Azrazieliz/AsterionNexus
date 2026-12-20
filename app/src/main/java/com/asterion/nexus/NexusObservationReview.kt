package com.asterion.nexus

import android.graphics.Bitmap
import android.os.CancellationSignal
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

/** A record is read and projected on the IO worker. No JSON tree, complete
 * image tensor, native handle or admission secret is held in composition. */
private data class ReviewedRecord(
    val count:Int,val lines:List<String>,
    val proposal:NexusCreatorObservation.Summary?=null,val origin:String?=null,
    val plane:NexusIdentificationStudy.Plane?=null,val bitmap:Bitmap?=null,
    val details:NexusIdentificationStudy.Details?=null
)

private fun projectObservation(source:NexusIntegratedResults.ObservationPages,index:Int,creator:Boolean,
                               channel:Int,section:Int,signal:CancellationSignal):ReviewedRecord{
    val verified=if(creator&&source.creator!=null)source.verifiedCreator(index,signal)
        else source.verified(if(source.count==1)0 else index,signal)
    val rows=verified.records
    val count=if(source.count==1)rows.length() else source.count
    val record=rows.getJSONObject(if(source.count==1)index else 0)
    val body=record.optJSONObject("payload")?:record
    if(creator){
        val summary=NexusCreatorObservation.inspect(body)
        return ReviewedRecord(count,summary.lines,summary,verified.origin)
    }
    val lines=NexusIdentificationStudy.summary(body).toMutableList()
    val plane=try{NexusIdentificationStudy.plane(body,channel,signal::throwIfCanceled)}
    catch(_:Exception){signal.throwIfCanceled();lines.add("Response grid unavailable.");null}
    val bitmap=plane?.let{Bitmap.createBitmap(it.colors,it.width,it.height,Bitmap.Config.ARGB_8888)}
    val details=try{NexusIdentificationStudy.details(body,section,signal::throwIfCanceled)}
    catch(_:Exception){signal.throwIfCanceled();lines.add("Character comparisons are incomplete or incompatible.");null}
    signal.throwIfCanceled()
    return ReviewedRecord(count,lines,plane=plane,bitmap=bitmap,details=details)
}

@Composable
private fun ObservationStep(label:String,previous:(()->Unit)?,next:(()->Unit)?){
    Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
        TextButton(enabled=previous!=null,onClick={previous?.invoke()}){Text("Previous")}
        Text(label,style=MaterialTheme.typography.labelMedium)
        TextButton(enabled=next!=null,onClick={next?.invoke()}){Text("Next")}
    }
}

@Composable
internal fun NexusObservationReview(file:NexusIntegratedResults.Saved,openSimilarity:Boolean=false,
                                    openCreatorProposal:Boolean=false){
    val creator=file.profile=="E09"
    var open by rememberSaveable(file.locator,file.sha,openSimilarity,openCreatorProposal){
        mutableStateOf(openSimilarity||openCreatorProposal)
    }
    TextButton(onClick={open=!open}){Text(when{
        open->"Close evidence"
        creator->"Review saved File Creator record"
        else->"Explore regions and Character comparisons"
    })}
    if(!open)return
    val context=LocalContext.current.applicationContext
    var page by rememberSaveable(file.locator,file.sha){mutableIntStateOf(-1)}
    var plane by rememberSaveable(file.locator,file.sha,page){mutableIntStateOf(0)}
    var section by rememberSaveable(file.locator,file.sha,page){mutableIntStateOf(0)}
    var attempt by remember(file){mutableIntStateOf(0)}
    val signal=remember(file,attempt){CancellationSignal()}
    var pages by remember(file,attempt){mutableStateOf<NexusIntegratedResults.ObservationPages?>(null)}
    var current by remember(file,attempt,page,plane,section){mutableStateOf<ReviewedRecord?>(null)}
    var failure by remember(file,attempt,page,plane,section){mutableStateOf<String?>(null)}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(file,attempt,page,plane,section,openCreatorProposal){
        val index=page;val channel=plane;val details=section
        try{
            val source=pages?:readResultWindow{NexusIntegratedResults.observations(context,file,signal)}
            require(!openCreatorProposal||source.creator!=null){"The exact reviewed Creator proposal is unavailable."}
            val checked=readResultWindow{projectObservation(source,if(index<0)source.firstPage else index,creator,channel,details,signal)}
            signal.throwIfCanceled()
            if(pages==null)pages=source
            current=checked
        }catch(cancel:CancellationException){throw cancel}
        catch(_:OutOfMemoryError){failure="Not enough memory for this record. The saved original is unchanged."}
        catch(_:StackOverflowError){failure="This record is too deeply nested to preview."}
        catch(_:Exception){failure="This record could not be verified. The saved original is unchanged."}
    }
    val error=failure
    val shown=current
    val count=shown?.count?:pages?.count?:0
    val displayed=page.takeIf{it>=0}?:pages?.firstPage?:0
    val exactCreator=pages?.creator
    if(exactCreator!=null&&error==null&&shown!=null){
        val proposal=displayed==exactCreator.page
        TextButton(onClick={page=if(proposal)1-exactCreator.page else exactCreator.page}){
            Text(if(proposal)"Inspect linked construction" else "Back to this exact proposal")
        }
    }else if(exactCreator==null&&count>1)ObservationStep("Record ${displayed+1} of $count",
        if(displayed>0)({page=displayed-1}) else null,if(displayed+1<count)({page=displayed+1}) else null)
    when{
        error!=null->{
            Text(error,color=NexusVisual.error)
            TextButton(onClick={attempt++}){Text("Retry verification")}
            if(page>=0)TextButton(onClick={page=-1}){Text("Default record")}
        }
        shown==null->Text("Verifying the retained record…")
        else->{
            shown.proposal?.let{Text(it.title,style=MaterialTheme.typography.titleMedium)}
            for(line in shown.lines)Text(line,style=MaterialTheme.typography.bodyMedium)
            if(creator){
                Text("A proposal is not issued Knowledge or a quality verdict.",style=MaterialTheme.typography.bodySmall)
                if(shown.proposal?.candidate==true){
                    if(shown.origin==null)Text("No exact issue link recorded. Browse retained revisions in Knowledge.",
                        style=MaterialTheme.typography.bodySmall)
                    else NexusRetainedWorkShelf(NexusResultIndex.Filter(knowledgeOnly=true,proposal=shown.origin),
                        "Knowledge from this proposal")
                }
            }else{
                NexusNativeImageMatches(file,openSimilarity)
                val grid=shown.plane
                if(grid!=null&&shown.bitmap!=null){
                    if(grid.count>1)ObservationStep("Plane ${plane+1} of ${grid.count}",
                        if(plane>0)({plane-=1}) else null,if(plane+1<grid.count)({plane+=1}) else null)
                    Image(shown.bitmap.asImageBitmap(),grid.description,contentScale=ContentScale.Fit,
                        modifier=Modifier.fillMaxWidth().heightIn(min=96.dp,max=340.dp).background(NexusVisual.imageBackdrop))
                    Text("Lighter areas show a stronger response · ${grid.sourceWidth} × ${grid.sourceHeight} grid",
                        style=MaterialTheme.typography.bodySmall)
                }
                val details=shown.details
                if(details!=null){
                    if(section>0||details.next)ObservationStep("Comparisons · page ${section+1}",
                        if(section>0)({section-=1}) else null,if(details.next)({section+=1}) else null)
                    if(details.lines.isEmpty())Text("No Character comparison in this record.")
                    for(line in details.lines)Text(line,style=MaterialTheme.typography.bodyMedium)
                }
                Text("No identity decision or taxonomy change follows from this review.",style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}

package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

/** Present actual native values without converting host receipts into native
 * acceptance. Detailed identities and nested proof fields stay contextual. */
@Composable internal fun NexusNativeReceiptCard(value:JSONObject){
    val actual=value.optJSONObject("lastNative")?.optJSONObject("receipt")
        ?:value.optJSONObject("receipt")?:value
    val task=actual.optJSONObject("task")
    val phase=actual.optString("phase",actual.optString("status",task?.optString("status").orEmpty()))
    if(phase.isNotBlank())Text(NexusNativeReviewPresentation.label(phase),style=MaterialTheme.typography.titleMedium)
    if(actual.optString("protocol")=="asterion.action-task/1"&&task!=null){
        Text("Native stage "+task.optLong("stage")+" · "+actual.optJSONObject("checkpoint")?.optString("phase").orEmpty())
        Text("Native completion does not establish independent acceptance or publication.")
    }
    if(actual.optBoolean("constructionQueueRetained"))
        Text("Native signed construction queue retained; Character construction and independent admission remain separate.")
    if(actual.optString("protocol")=="asterion.nexus-acquisition-index-frontier/1"){
        Text("Preparing native source index — acquisition has not advanced")
        val rows=actual.optJSONArray("indexes")
        if(rows==null)Text("Index progress unavailable. Reopen the journal.")
        else for(i in 0 until rows.length()){
            val row=rows.optJSONObject(i)
            val count=row?.optLong("count",-1L)?:-1L
            val next=row?.optLong("nextOrdinal",-1L)?:-1L
            val name=row?.opt("corpus") as? String
            if(name.isNullOrBlank()||next<0||next>count){
                Text("Index "+(i+1)+" · progress unavailable")
                continue
            }
            Text(name+" · "+next+" / "+count+" indexed locations")
            if(count>0)LinearProgressIndicator(progress={ (next.toDouble()/count).toFloat().coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
        }
    }
    val audit=actual.optJSONObject("hostPartitionAudit")
    audit?.optJSONObject("locationCounts")?.let{counts->
        for(role in listOf("construction","development","sealed"))
            if(counts.has(role))Text(NexusNativeReviewPresentation.label(role)+" · "+
                (counts.optLong(role,-1L).takeIf{it>=0}?.let{"$it admitted locations"}?:"count unavailable"))
        Text("Partition separation is not evaluation or competence.")
    }
    for(field in listOf("candidateReady","candidateMaterialized","accepted","qualityVerified","canonicalWrite","published","publicationReadbackVerified","evaluationExecuted")){
        if(actual.has(field))Text(NexusNativeReviewPresentation.label(field)+" · "+NexusNativeReviewPresentation.display(actual.opt(field)))
    }
    if(value.optBoolean("authoritativeLiveState",true)==false)Text("Historical receipt — not live native state")
    NexusNativeReceiptDetails(value,"Inspect evidence")
}
@Composable internal fun NexusNativeReceiptDetails(value:JSONObject,label:String){
    var open by remember(value){mutableStateOf(false)}
    TextButton(onClick={open=true}){Text(label)}
    if(open){
        var trail by remember(value){mutableStateOf(listOf<Pair<String,Any?>>(label to value))}
        var offset by remember(value){mutableIntStateOf(0)}
        val current=trail.last()
        val rows=remember(current){
            when(val item=current.second){
                is JSONObject->item.keys().asSequence().sorted().map{it to item.opt(it)}.toList()
                is JSONArray->(0 until item.length()).map{(it+1).toString() to item.opt(it)}
                else->listOf("Value" to item)
            }
        }
        AlertDialog(onDismissRequest={open=false},title={Text(current.first)},text={
            Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(4.dp)){
                if(trail.size>1)TextButton(onClick={trail=trail.dropLast(1);offset=0}){Text("Back")}
                for((key,child) in rows.drop(offset).take(20)){
                    val name=NexusNativeReviewPresentation.label(key)
                    if(child is JSONObject||child is JSONArray)TextButton(onClick={trail=trail+(name to child);offset=0}){
                        Text(name+" · "+NexusNativeReviewPresentation.display(child))
                    }else Text(name+" · "+NexusNativeReviewPresentation.display(child))
                }
                Row{
                    if(offset>0)TextButton(onClick={offset=maxOf(0,offset-20)}){Text("Previous")}
                    if(offset+20<rows.size)TextButton(onClick={offset+=20}){Text("Next")}
                }
            }
        },confirmButton={TextButton(onClick={open=false}){Text("Close")}})
    }
}

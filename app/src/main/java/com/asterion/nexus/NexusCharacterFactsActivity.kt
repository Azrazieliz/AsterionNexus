package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject

/** Ordinary, read-only inspection of an exact signed Character's native
 * textual knowledge. Neither the selected head nor any asset is modified. */
internal object NexusCharacterFacts {
    data class Page(val state:String,val identity:String,val records:List<JSONObject>,val next:Long?)
    fun page(c:Context,pin:NexusPrivateReviewSource.Binding,role:String,evidence:String,offset:Long,signal:CancellationSignal):Page {
        require(pin.kind=="knowledge"&&pin.profile=="K01")
        val row=NexusKnowledgeFiles.metadata(c,pin)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val manifest=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
                .put("namespace",pin.namespace).put("revision",pin.revision).put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K01"&&manifest.getString("namespace")==pin.namespace&&
                manifest.getString("revision")==pin.revision&&manifest.getString("manifestChunk")==row.getString("manifestChunk"))
            val objectId=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            val request=JSONObject().put("method","nativeQuery").put("operation","characterIdentityFacts").put("namespace",pin.namespace)
                .put("revision",pin.revision).put("id",objectId).put("evidenceState",evidence).put("offset",offset).put("limit",16)
            if(role.isNotEmpty())request.put("role",role)
            val result=JSONObject(native.request(request.toString()))
            signal.throwIfCanceled()
            require(result.getString("schema")=="asterion.native-character-identity-facts/1"&&result.getString("namespace")==pin.namespace&&
                result.getString("revision")==pin.revision&&result.getString("object")==objectId&&!result.getBoolean("canonicalMutation"))
            val records=result.getJSONArray("records")
            val next=if(result.has("nextOffset")&&!result.isNull("nextOffset"))result.getLong("nextOffset").also{require(it>offset)} else null
            Page(result.getString("state"),result.opt("identity") as? String?:NexusCharacterReceipt.identity(row).orEmpty(),
                List(records.length()){records.getJSONObject(it)},next)
        }
    }

    fun endpoint(row:JSONObject,side:String):String {
        (row.opt(side+"Label") as? String)?.takeIf{it.isNotBlank()}?.let{return it}
        val endpoint=row.optJSONObject(side)?:return "Unknown"
        return when(endpoint.optString("kind")){
            "local-source-mention"->endpoint.optJSONObject("anchor")?.optString("literal")?.takeIf{it.isNotBlank()}
            "pinned-correspondence","proposed-correspondence"->endpoint.optString("id").takeIf{it.isNotBlank()}
            "exact-literal","pinned-typed-value"->endpoint.opt("value")?.let{if(it==JSONObject.NULL)null else it.toString()}
            else->null
        }?:"Unknown"
    }
}

class NexusCharacterFactsActivity:ComponentActivity(){
    companion object{
        internal fun intent(c:Context,row:JSONObject):Intent {
            return intent(c,NexusKnowledgeFiles.binding(row))
        }
        internal fun intent(c:Context,pin:NexusPrivateReviewSource.Binding):Intent {
            require(pin.kind=="knowledge"&&pin.profile=="K01")
            return Intent(c,NexusCharacterFactsActivity::class.java).setData(NexusPrivateReviewSource.uri(c,pin))
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}
            .getOrNull()?.takeIf{it.kind=="knowledge"&&it.profile=="K01"}?:run{finish();return}
        setContent{NexusSkin{Facts(pin)}}
    }
    @Composable private fun Facts(pin:NexusPrivateReviewSource.Binding){
        var role by rememberSaveable{mutableStateOf("")}
        var evidence by rememberSaveable{mutableStateOf("attributed")}
        var offset by rememberSaveable{mutableLongStateOf(0L)}
        var retry by remember{mutableIntStateOf(0)}
        var page by remember(role,evidence,offset,retry){mutableStateOf<NexusCharacterFacts.Page?>(null)}
        var error by remember(role,evidence,offset,retry){mutableStateOf("")}
        val signal=remember(role,evidence,offset,retry){CancellationSignal()}
        DisposableEffect(signal){onDispose{signal.cancel()}}
        LaunchedEffect(signal){
            try{
                page=runInterruptible(Dispatchers.IO){NexusCharacterFacts.page(applicationContext,pin,role,evidence,offset,signal)}
            }catch(cancel:CancellationException){signal.cancel();throw cancel}
            catch(_:Exception){error="The exact retained identity facts could not be opened."}
            catch(_:LinkageError){error="The matching native runtime is not installed."}
        }
        val roles=listOf("" to "All","biography" to "Biography","personality" to "Personality","species" to "Species",
            "occupation" to "Occupation","ability" to "Abilities","relationship" to "Relationships")
        Column(Modifier.fillMaxSize().safeDrawingPadding()){
            Row(Modifier.fillMaxWidth().padding(8.dp)){
                TextButton(onClick={finish()}){Text("Back")}
                Text("Character facts",style=MaterialTheme.typography.titleLarge,modifier=Modifier.weight(1f).padding(top=8.dp))
                TextButton(onClick={retry++}){Text("Refresh")}
            }
            Text("Exact revision "+pin.revision.take(16),Modifier.padding(horizontal=16.dp),style=MaterialTheme.typography.bodySmall)
            page?.identity?.takeIf{it.isNotBlank()}?.let{Text(it,Modifier.padding(horizontal=16.dp))}
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                for((id,title) in roles)FilterChip(selected=role==id,onClick={role=id;offset=0},label={Text(title)})
            }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                for((id,title) in listOf("attributed" to "Attributed","conflicted" to "Conflicts","unbound" to "Unresolved")){
                    FilterChip(selected=evidence==id,onClick={evidence=id;offset=0},label={Text(title)})
                }
            }
            if(error.isNotBlank())Text(error,Modifier.padding(16.dp),color=MaterialTheme.colorScheme.error)
            if(page==null&&error.isBlank())LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                page?.let{loaded->
                    if(loaded.records.isEmpty())item{
                        Text(if(loaded.state=="unavailable")"No retained source facts exist for this exact revision." else "No matching retained assertions.")
                    }
                    itemsIndexed(loaded.records){_,row->
                        Text(row.optString("role","Source assertion"),style=MaterialTheme.typography.labelLarge)
                        SelectionContainer{Text(NexusCharacterFacts.endpoint(row,"subject")+" → "+NexusCharacterFacts.endpoint(row,"object"),
                            style=MaterialTheme.typography.titleMedium)}
                        val assertion=row.optJSONObject("sourceAssertion")
                        if(assertion!=null)Text(assertion.optString("commitment")+" · "+assertion.optString("polarity"),style=MaterialTheme.typography.bodySmall)
                        (row.opt("sourceSha256") as? String)?.let{SelectionContainer{Text("Original SHA-256: "+it,style=MaterialTheme.typography.bodySmall)}}
                        val anchor=row.optJSONObject("anchor")
                        if(anchor?.has("startScalar")==true&&anchor.has("endScalar"))Text("Source span "+anchor.optLong("startScalar")+"–"+anchor.optLong("endScalar"))
                        HorizontalDivider()
                    }
                    item{
                        Row{
                            if(offset>0)TextButton(onClick={offset=0}){Text("Start")}
                            loaded.next?.let{next->TextButton(onClick={offset=next}){Text("Next assertions")}}
                        }
                    }
                }
            }
        }
    }
}

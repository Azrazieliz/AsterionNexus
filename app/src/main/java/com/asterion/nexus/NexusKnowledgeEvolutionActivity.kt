package com.asterion.nexus

import android.os.Bundle
import android.os.CancellationSignal
import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** Ordinary Knowledge development. The controls come from the selected
 * file's signed schema, not a JSON editor or an E09 research objective. */
class NexusKnowledgeEvolutionActivity:ComponentActivity(){
    companion object{
        internal fun intent(c:Context,row:JSONObject)=Intent(c,NexusKnowledgeEvolutionActivity::class.java)
            .setData(NexusPrivateReviewSource.uri(c,NexusKnowledgeFiles.binding(row)))
    }
    private var running:CancellationSignal?=null
    override fun onDestroy(){running?.cancel();super.onDestroy()}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,checkNotNull(intent.data))}.getOrNull()
        if(pin==null||pin.kind!="knowledge"||pin.profile=="K07"){finish();return}
        setContent{NexusSkin{Pane(pin)}}
    }
    @Composable private fun Pane(pin:NexusPrivateReviewSource.Binding){
        val scope=rememberCoroutineScope()
        val app=applicationContext
        var row by remember{mutableStateOf<JSONObject?>(null)}
        var fields by remember{mutableStateOf<JSONObject?>(null)}
        var chosen by remember{mutableStateOf("")}
        var originalName by rememberSaveable{mutableStateOf("")}
        var text by remember{mutableStateOf("")}
        var numericValues by remember{mutableStateOf<List<String>>(emptyList())}
        var status by remember{mutableStateOf("")}
        var busy by remember{mutableStateOf(false)}
        var signerAvailable by remember{mutableStateOf(false)}
        var menu by remember{mutableStateOf(false)}
        fun execute(block:suspend(CancellationSignal)->Unit){
            if(busy)return
            busy=true;status=""
            val signal=CancellationSignal();running=signal
            scope.launch{
                try{block(signal)}
                catch(e:CancellationException){signal.cancel();throw e}
                catch(e:Exception){status=e.message?:"Knowledge could not evolve"}
                finally{if(running===signal)running=null;busy=false}
            }
        }
        suspend fun refresh(signal:CancellationSignal){
            val current=withContext(Dispatchers.IO){checkNotNull(NexusKnowledgeFiles.current(app,pin.namespace))}
            row=current
            signerAvailable=NexusKnowledgeFiles.canEvolveLocally(app,current)
            // Signed original naming is an owner identity action, not an
            // optional learned edit law. Missing generic reconstruction
            // controls must not disable this dedicated operation.
            val result=try{withContext(Dispatchers.IO){NexusKnowledgeEvolution.describe(app,current,signal)}}
                catch(cancel:CancellationException){throw cancel}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(problem:Exception){
                    if(current.optJSONObject("originalProjectIdentity")?.optBoolean("unnamedOriginal")!=true)throw problem
                    JSONObject().put("fields",JSONObject())
                }
            fields=result
            val choices=result.getJSONObject("fields")
            if(!choices.has(chosen)){chosen="";text=""}
        }
        val evolutionVersion=NexusPhoneBudget.version(pin.profile)
        LaunchedEffect(pin,evolutionVersion){execute{signal->refresh(signal)}}
        val key=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null&&row!=null)execute{signal->
                withContext(Dispatchers.IO){signal.throwIfCanceled();NexusKnowledgeEvolution.rememberSigner(app,checkNotNull(row),uri)}
                signerAvailable=true;status="Local signing document retained for future Knowledge revisions."
            }
        }
        var pendingTrialSource by remember{mutableStateOf<Pair<String,String>?>(null)}
        val trialOriginal=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            val selected=pendingTrialSource;pendingTrialSource=null
            if(uri!=null&&selected!=null&&row!=null)execute{signal->
                withContext(Dispatchers.IO){
                    NexusNonvisualMethodologyTrials.attach(app,checkNotNull(row),selected.first,selected.second,uri,signal)
                }
                status="Verified independent control retained; the next matching observation can measure the signed alternatives."
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text("Develop "+NexusInitialBaselines.profiles.getValue(pin.profile),style=MaterialTheme.typography.titleLarge)
                TextButton(onClick={finish()}){Text("Done")}
            }
            Text(row?.optString("title").orEmpty())
            Text("Changes run the selected file's own reconstruction and validation operations. Earlier revisions remain available.")
            if(!signerAvailable)OutlinedButton(enabled=!busy&&row!=null,onClick={key.launch(arrayOf("*/*"))}){Text("Connect this file's signing document once")}
            else Text("Local evolution enabled",style=MaterialTheme.typography.bodySmall)
            val measurable=fields?.optJSONObject("fields")?.let{catalog->
                catalog.keys().asSequence().any{id->catalog.getJSONObject(id).optJSONObject("measurementLearning")
                    ?.optString("reportPointer")?.startsWith("/") == true}
            }==true
            row?.takeIf{it.optBoolean("visual")||pin.profile=="K01"||measurable}?.let{selected->
                OutlinedButton(enabled=!busy&&signerAvailable,onClick={startActivity(NexusKnowledgeCreationActivity.develop(this@NexusKnowledgeEvolutionActivity,selected))}){
                    Text("Learn from new source evidence")
                }
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(status.isNotBlank())Text(status)
            if(row?.optJSONObject("originalProjectIdentity")?.optBoolean("unnamedOriginal")==true&&row?.optString("authoredOriginalName").orEmpty().isBlank()){
                OutlinedTextField(originalName,{originalName=it},label={Text("Name this original Character")},singleLine=true,enabled=!busy)
                Button(enabled=!busy&&signerAvailable&&originalName.isNotBlank(),onClick={execute{signal->
                    withContext(Dispatchers.IO){NexusKnowledgeFiles.nameAuthoredOriginal(app,checkNotNull(row),originalName,signal)}
                    originalName="";refresh(signal);status="Original Character named. The same signed identity remains; K07 association can now proceed."
                }}){Text("Save name")}
            }
            val choices=fields?.optJSONObject("fields")
            if(choices!=null&&choices.length()==0){
                Text("This edition does not yet expose a native reconciled edit field. Its existing knowledge remains usable; a missing update law is not a successful evolution.")
            }
            if(choices!=null&&choices.length()>0){
                fun title(id:String)=choices.getJSONObject(id).optString("label").ifBlank{id}
                Box{
                    OutlinedButton(enabled=!busy,onClick={menu=true}){Text(if(chosen.isBlank())"Choose what to develop" else title(chosen))}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        for(id in choices.keys().asSequence().sorted()){
                            DropdownMenuItem(text={Text(title(id))},onClick={
                                chosen=id;menu=false
                                val value=choices.getJSONObject(id).get("value")
                                numericValues=if(value is JSONArray&&(0 until value.length()).all{value.opt(it) is Number})
                                    (0 until value.length()).map{value.get(it).toString()} else emptyList()
                                text=if(value is JSONArray&&(0 until value.length()).all{value.opt(it) is String})(0 until value.length()).joinToString("\n"){value.getString(it)}
                                    else if(value is JSONArray||value is JSONObject||value==JSONObject.NULL)"" else value.toString()
                            })
                        }
                    }
                }
                val field=choices.optJSONObject(chosen)
                if(field!=null){
                    if(pin.profile=="K02")NexusNonvisualMethodologyTrials.policy(field)?.let{policy->
                        Text("Independent procedure Laboratory",style=MaterialTheme.typography.titleMedium)
                        Text("Only the existing signed alternatives and exact independent controls will be compared.")
                        val cases=policy.getJSONArray("cases")
                        for(i in 0 until cases.length()){
                            val study=cases.getJSONObject(i)
                            Text(study.getString("work"),style=MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                OutlinedButton(enabled=!busy&&signerAvailable,onClick={
                                    pendingTrialSource=chosen to study.getString("inputSha256");trialOriginal.launch(arrayOf("*/*"))
                                }){Text("Attach input")}
                                OutlinedButton(enabled=!busy&&signerAvailable,onClick={
                                    pendingTrialSource=chosen to study.getString("controlSha256");trialOriginal.launch(arrayOf("*/*"))
                                }){Text("Attach control")}
                            }
                        }
                    }
                    val schema=field.optJSONObject("schema")?:JSONObject()
                    val type=schema.optString("type")
                    val values=schema.optJSONArray("enum")
                    val strings=type=="array"&&schema.optJSONObject("items")?.optString("type")=="string"
                    val numericVector=pin.profile=="K03"&&chosen.startsWith("physical/")&&type=="array"&&
                        schema.optJSONObject("items")?.optString("type")=="number"&&numericValues.isNotEmpty()&&
                        schema.optInt("minItems",-1)==numericValues.size&&schema.optInt("maxItems",-1)==numericValues.size
                    val editable=type in setOf("string","number","integer","boolean")||strings||values!=null||numericVector
                    if(numericVector)Text("Current authored values"+field.optString("unit").takeIf{it.isNotBlank()}?.let{" ($it)"}.orEmpty())
                    else if(editable)Text("Current value: "+text.take(500))
                    else Text("Current retained structured knowledge")
                    if(values!=null){
                        for(i in 0 until values.length()){
                            val value=values.get(i)
                            FilterChip(selected=text==value.toString(),onClick={text=value.toString()},label={Text(value.toString())})
                        }
                    }else if(type=="boolean"){
                        Row{RadioButton(selected=text=="true",onClick={text="true"});Text("Yes")
                            RadioButton(selected=text=="false",onClick={text="false"});Text("No")}
                    }else if(numericVector){
                        val position=field.optString("pointer").let{it.endsWith("/position")||it.endsWith("/target")||it.endsWith("/up")}
                        for(i in numericValues.indices)OutlinedTextField(numericValues[i],{v->numericValues=numericValues.mapIndexed{j,old->if(j==i)v else old}},
                            label={Text(if(position&&numericValues.size==3)listOf("X","Y","Z")[i] else "Spectral sample ${i+1}")},singleLine=true)
                    }else if(editable)OutlinedTextField(text,{text=it},label={Text(if(strings)"New values, one per line" else "New value")},singleLine=!strings)
                    else Text("This structured field is developed through its file-owned native observation or construction operation.")
                    fun pendingChange():JSONObject{
                        val replacement:Any=when{
                            values!=null->(0 until values.length()).map{values.get(it)}.first{it.toString()==text}
                            numericVector->JSONArray(numericValues.map{it.trim().toDouble().also{n->require(n.isFinite())}})
                            type=="integer"->text.trim().toLong()
                            type=="number"->text.trim().toDouble().also{require(it.isFinite())}
                            type=="boolean"->text=="true"
                            strings->JSONArray(text.lines().map(String::trim).filter(String::isNotEmpty))
                            else->text
                        }
                        return JSONObject().put("field",chosen).put("expected",field.get("value")).put("replacement",replacement)
                    }
                    fun impactMessage(result:JSONObject):String{
                        val impact=result.optJSONObject("themeImpact")?:return ""
                        if(impact.optString("state")!="computed")return " Inheritance impact was not evaluated: "+impact.optString("reason")
                        val rows=impact.optJSONArray("versions")?:JSONArray()
                        if(rows.length()==0)return " No effective Theme version changed."
                        val titles=(0 until rows.length()).map{index->rows.getJSONObject(index).run{
                            val title=optString("title").takeIf{it.isNotBlank()&&it!="null"}?:getString("version")
                            title+if(optInt("unresolvedConflicts")>0)" (unresolved relationships)" else ""
                        }}
                        return " Affected Theme versions: "+titles.joinToString(", ")+"."
                    }
                    if(editable&&pin.profile=="K03")TextButton(enabled=!busy&&signerAvailable,onClick={execute{signal->
                        val change=pendingChange()
                        val result=withContext(Dispatchers.IO){NexusKnowledgeEvolution.apply(app,checkNotNull(row),
                            JSONObject().put("operation","preview").put("changes",JSONArray().put(change)),signal)}
                        require(result.optString("state")=="reconciled-preview"&&!result.optBoolean("published"))
                        status="Preview only. No revision saved."+impactMessage(result)
                    }}){Text("Preview inherited changes")}
                    if(editable)Button(enabled=!busy&&signerAvailable,onClick={execute{signal->
                        val change=pendingChange()
                        val result=withContext(Dispatchers.IO){
                            val current=checkNotNull(row)
                            if(!chosen.startsWith("physical/")&&fields?.optJSONObject("evolutionOperations")?.has("confirmed-corrections")==true){
                                val observation=JSONObject().put("schema","asterion.knowledge-owner-correction/1")
                                    .put("namespace",current.getString("namespace")).put("corrections",JSONArray().put(change))
                                NexusKnowledgeEvolution.learn(app,current,"confirmed-corrections",observation,
                                    NexusCorpusProtocol.digest(observation),signal)
                            }else NexusKnowledgeEvolution.apply(app,current,
                                JSONObject().put("operation","apply").put("changes",JSONArray().put(change)),signal)
                        }
                        require(result.optString("state")=="evolved")
                        chosen="";text="";refresh(signal);status="New reconciled Knowledge revision saved."+impactMessage(result)
                    }}){Text("Apply and evolve")}
                }
            }
            fields?.optJSONObject("evolutionOperations")?.let{operations->
                Text(if(operations.length()>0)"File-owned observation learning laws: "+operations.length()
                    else "No automatic observation learning law exposed by this edition.",style=MaterialTheme.typography.bodySmall)
            }
            TextButton(enabled=!busy,onClick={execute{refresh(it)}}){Text("Refresh current revision")}
        }
    }
}

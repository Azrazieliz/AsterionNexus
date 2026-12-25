package com.asterion.nexus

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Owner-operated local data source. This UI grants I/O, not intelligence
 * or a second canonical editor. The actual runtime is embedded in this APK. */
class NexusEmbeddedDataActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        setContent{NexusSkin{DataPane()}}
    }
    @Composable private fun DataPane(){
        val host=remember{NexusEmbeddedCorpus(applicationContext)}
        val owner=remember{NexusPartnerBridge.embeddedOwner(applicationContext)}
        val jobs=rememberCoroutineScope()
        var busy by remember{mutableStateOf(false)}
        var error by remember{mutableStateOf("")}
        var scopes by remember{mutableStateOf<List<NexusCorpusConsent.Scope>>(emptyList())}
        var preparations by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        var pins by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        var nativeJobs by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        var chooseSource by remember{mutableStateOf<NexusNativePreparation.SourceReview?>(null)}
        var reviewSourceTicket by remember{mutableStateOf<Any?>(null)}
        var selectedTypes by remember{mutableStateOf(emptySet<String>())}
        var inventoryReports by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        var reconciledInventory by remember{mutableStateOf<JSONObject?>(null)}
        var evidenceFile by remember{mutableStateOf<android.net.Uri?>(null)}
        var importingEvidence by remember{mutableStateOf(false)}
        val selectEvidence=androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.OpenDocument()){uri->evidenceFile=uri}
        evidenceFile?.let{uri->
            AlertDialog(onDismissRequest={evidenceFile=null},title={Text("Import source evidence and memory rights")},
                text={Text("Import an owner-verified UTF-8 JSON Lines manifest. Each record must identify an exact asset, revision and SHA-256. Only supply actual provenance, grouping evidence and retention or learning rights you are authorized to grant. An ordinary Library read does not grant these rights. Existing classifications will not be modified.")},
                confirmButton={TextButton(enabled=!importingEvidence,onClick={
                    evidenceFile=null; importingEvidence=true
                    jobs.launch{
                        try{
                            val count=withContext(Dispatchers.IO){
                                val job=kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
                                contentResolver.openInputStream(uri)?.use{input->
                                    NexusCorpusEvidence.importOwnerManifest(applicationContext,input){job?.isCancelled==true}
                                }?:throw java.io.IOException("Selected evidence manifest unavailable")
                            }
                            error="Imported "+count+" exact source evidence records. No acquisition started."
                        }catch(e:Exception){error=e.message?:"Evidence import failed"}
                        finally{importingEvidence=false}
                    }
                }){Text("Confirm authorized evidence import")}},
                dismissButton={TextButton(onClick={evidenceFile=null}){Text("Cancel")}})
        }
        val mediaTypes=linkedMapOf("image/*" to "Images","video/*" to "Video",
            "audio/*" to "Audio","model/*" to "3D models","application/*" to "Packages and documents","text/*" to "Text",
            "font/*" to "Fonts","chemical/*" to "Chemical resources","message/*" to "Messages","multipart/*" to "Compound resources")
        selectedTypes.filter{it !in mediaTypes}.forEach{mediaTypes[it]=it}
        LaunchedEffect(Unit){
            while(true){
                nativeJobs=withContext(Dispatchers.IO){NexusNativePreparation.records(applicationContext)}
                delay(2000)
            }
        }
        chooseSource?.let{review->
            AlertDialog(onDismissRequest={chooseSource=null},
                title={Text("Prepare acquisition evidence")},
                text={
                    Column{
                        Text("Ordinary Library reading does not require this preparation. This explicitly prepares a verified evidence population for future native acquisition; it does not train or run intelligence.")
                        Text(if(review.observation!=null)"Uses the exact retained inventory reviewed for this source."
                            else "No retained inventory was selected. This prepares the checked source without borrowing another inventory.")
                        mediaTypes.forEach{(mime,label)->
                            Row{
                                Checkbox(checked=mime in selectedTypes,onCheckedChange={checked->
                                    selectedTypes=if(checked)selectedTypes+mime else selectedTypes-mime
                                })
                                Text(label,Modifier.padding(top=12.dp))
                            }
                        }
                    }
                },
                confirmButton={TextButton(enabled=selectedTypes.isNotEmpty()&&!busy,onClick={
                    if(chooseSource!==review||busy)return@TextButton
                    val policy=selectedTypes.toList()
                    chooseSource=null
                    jobs.launch{
                        busy=true;error=""
                        try{
                            kotlinx.coroutines.runInterruptible(Dispatchers.IO){NexusNativePreparation.start(applicationContext,review,policy)}
                            nativeJobs=withContext(Dispatchers.IO){NexusNativePreparation.records(applicationContext)}
                        }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
                        catch(e:Exception){error=e.message?:"Acquisition preparation unavailable"}
                        finally{busy=false}
                    }
                }){Text("Prepare")}},
                dismissButton={TextButton(onClick={chooseSource=null}){Text("Cancel")}})
        }
        suspend fun refresh(){
            val result=withContext(Dispatchers.IO){
                val rows=host.call("preparations",JSONObject()).getJSONArray("preparations")
                NexusCorpusConsent.scopes(applicationContext,owner) to (0 until rows.length()).map{rows.getJSONObject(it)}
            }
            scopes=result.first;preparations=result.second
            val inventories=withContext(Dispatchers.IO){
                NexusLibraryInventory.reports(applicationContext) to NexusLibraryInventory.reconciliation(applicationContext)
            }
            inventoryReports=inventories.first;reconciledInventory=inventories.second
        }
        fun work(block: suspend ()->Unit){jobs.launch{
            busy=true;error=""
            try{block();refresh()}catch(e:NexusCorpusProtocol.Denied){
                error=if(e.code=="PENDING")"Preparation scheduled. Refresh or reopen to inspect retained progress." else e.safeReason
                runCatching{refresh()}
            }catch(e:Exception){error=e.message?:"Local source unavailable"}
            finally{busy=false}
        }}
        LaunchedEffect(Unit){work{}}
        Column(Modifier.fillMaxSize().padding(12.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text("Asterion data",style=MaterialTheme.typography.headlineSmall)
                TextButton(onClick={finish()}){Text("Done")}
            }
            Text("Asterion has read access to the entire connected Nexus Library, including original content, metadata and personal ratings. Fusion remains a migration source.")
                OutlinedButton(onClick={
                    startActivity(android.content.Intent(this@NexusEmbeddedDataActivity,NexusControlLibraryManageActivity::class.java))
                }){Text("Control Library access")}
            Row(Modifier.fillMaxWidth()){
                TextButton(modifier=Modifier.weight(1f),onClick={work{}},enabled=!busy){Text("Refresh")}
                TextButton(modifier=Modifier.weight(1f),enabled=!busy&&!importingEvidence,onClick={selectEvidence.launch(arrayOf("application/json","application/octet-stream","text/*"))}){Text("Import source evidence")}
            }
            Row(Modifier.fillMaxWidth()){
                TextButton(modifier=Modifier.weight(1f),enabled=!busy,onClick={startActivity(android.content.Intent(this@NexusEmbeddedDataActivity,NexusNativeMigrationActivity::class.java))}){Text("Identification (K07)")}
                TextButton(modifier=Modifier.weight(1f),enabled=!busy,onClick={startActivity(android.content.Intent(this@NexusEmbeddedDataActivity,NexusNativeAcquisitionActivity::class.java))}){Text("E09 acquisition")}
            }
            TextButton(enabled=!busy,modifier=Modifier.fillMaxWidth(),onClick={
                startActivity(android.content.Intent(this@NexusEmbeddedDataActivity,NexusNativeResearchActivity::class.java))
            }){Text("E09 series and character research")}
            TextButton(enabled=!busy,modifier=Modifier.fillMaxWidth(),onClick={
                startActivity(android.content.Intent(this@NexusEmbeddedDataActivity,NexusNativeReferenceActivity::class.java))
            }){Text("Independent portrait reference review")}
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){
                item{Text("Authorized sources",style=MaterialTheme.typography.titleMedium)}
                if(scopes.isEmpty())item{Text("No connected library sources.")}
                item{
                    TextButton(enabled=!busy,onClick={work{
                        withContext(Dispatchers.IO){NexusLibraryInventory.begin(applicationContext)}
                    }}){Text("Inventory entire connected Library (metadata only)")}
                    Text("Counts are observed locations, not automation candidates or unique images. No originals are downloaded.")
                }
                reconciledInventory?.let{whole->
                    item{
                        Text("Reconciled retained inventory",style=MaterialTheme.typography.titleMedium)
                        Text(whole.getInt("assessedSourceCount").toString()+" / "+whole.getInt("authorizedSourceCount")+" authorized sources fully assessed")
                        Text(whole.getLong("observedSourceLocations").toString()+" observed source locations")
                        Text(whole.getLong("distinctKnownContentHashes").toString()+" distinct known SHA-256 contents · "+whole.getLong("knownHashesPresentInMultipleSources")+" present in multiple sources")
                        Text(whole.getLong("locationsWithUnresolvedContentHash").toString()+" locations with unresolved hashes · "+whole.getLong("distinctVerifiedContentHashes")+" distinct contents verified in these inventories")
                        Text(if(whole.getBoolean("retainedCoverageComplete"))"Retained source coverage complete; not a current live byte audit." else "Incomplete retained coverage; counts are not whole-Library totals.")
                        val dims=whole.getJSONObject("dimensions")
                        for(key in listOf("modality","availability","integrity","provenance","acquisitionEligibility")){
                            val counts=dims.getJSONObject(key)
                            Text(key+": "+counts.keys().asSequence().joinToString(" · "){label->label+" "+counts.getLong(label)})
                        }
                    }
                }
                items(inventoryReports,key={it.getString("collectionId")}){report->
                    Column(Modifier.fillMaxWidth().padding(8.dp)){
                        Text(report.optString("sourceLabel"),style=MaterialTheme.typography.titleMedium)
                        val actual=report.optJSONObject("report")
                        if(actual==null)Text(report.optString("error","Waiting for enumeration"))
                        else{
                            val inv=actual.getJSONObject("inventory")
                            Text(inv.getString("state")+" · "+inv.getLong("observedAssetCount")+" observed · "+actual.getLong("factCount")+" assessed")
                            Text(if(actual.getBoolean("complete"))"Observed enumeration complete" else "Incomplete; refresh for retained progress")
                            actual.optJSONObject("capture")?.takeIf{it.optString("method")=="retained-terabox-catalogue"}?.let{capture->
                                Text("Retained TeraBox catalogue revision "+capture.getLong("revision")+" · no new remote enumeration")
                            }
                            if(!actual.optBoolean("factsCurrent",true))Text("Updating retained evidence assessment; displayed breakdowns may reflect earlier observations.")
                            val dimensions=actual.getJSONObject("dimensions")
                            for(key in listOf("modality","availability","integrity","provenance","acquisitionEligibility")){
                                val counts=dimensions.getJSONObject(key)
                                Text(key+": "+counts.keys().asSequence().joinToString(" · "){label->label+" "+counts.getLong(label)})
                            }
                            actual.optJSONObject("delta")?.let{delta->
                                Text("Retained catalogue changes: "+delta.getLong("added")+" added · "+
                                    delta.getLong("updated")+" updated · "+delta.getLong("removed")+" removed · "+
                                    delta.getLong("unchanged")+" unchanged")
                            }
                            Text("Known distinct content in this source: "+actual.getLong("distinctKnownContentHashesWithinSource")+
                                " · Locations with unresolved hash: "+actual.getLong("unknownContentHashLocations"))
                            if(inv.getString("state") in setOf("READY","FAILED"))TextButton(enabled=!busy,onClick={work{
                                withContext(Dispatchers.IO){NexusLibraryInventory.refreshSource(applicationContext,report.getString("collectionId"))}
                            }}){Text("Capture current source metadata")}
                            if(inv.getString("state")=="FAILED"&&inv.optString("errorCode") in setOf("RESOURCE","UNAVAILABLE"))
                                TextButton(enabled=!busy,onClick={work{
                                    withContext(Dispatchers.IO){NexusCorpusInventory.resume(applicationContext,owner,inv.getString("inventoryId"))}
                                }}){Text("Resume retained enumeration")}
                        }
                    }
                }
                items(scopes,key={it.id}){s->
                    Card(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(10.dp)){
                            Text(when(s.kind){"registry-all"->"Nexus registered originals";"terabox"->"TeraBox Library";else->s.root},style=MaterialTheme.typography.titleMedium)
                            Text("Inherited read-only access")
                            if(s.kind in setOf("terabox","device-tree","registry-all"))TextButton(enabled=!busy,onClick={
                                val ticket=Any()
                                reviewSourceTicket=ticket
                                jobs.launch{
                                    try{
                                        val reviewed=withContext(Dispatchers.IO){NexusNativePreparation.review(applicationContext,s)}
                                        if(reviewSourceTicket!==ticket)return@launch
                                        selectedTypes=(reviewed.observation?.mediaTypes?:mediaTypes.keys.toList()).toSet()
                                        chooseSource=reviewed
                                    }catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
                                    catch(e:Exception){if(reviewSourceTicket===ticket)error=e.message?:"Retained inventory unavailable"}
                                    finally{if(reviewSourceTicket===ticket)reviewSourceTicket=null}
                                }
                            }){Text("Prepare native acquisition evidence")}
                            TextButton(enabled=!busy,onClick={work{
                                val pin=withContext(Dispatchers.IO){host.call("begin",JSONObject()
                                    .put("query",JSONObject().put("collectionId",s.id).put("verifiedOnly",true))
                                    .put("purposes",JSONArray(s.purposes))).getJSONObject("snapshot")}
                                pins=(pins.filterNot{it.getString("id")==pin.getString("id")}+pin)
                            }}){Text("Prepare or recover verified snapshot")}
                            if(s.canonicalRead)TextButton(enabled=!busy,onClick={work{
                                val pin=withContext(Dispatchers.IO){host.call("begin",JSONObject()
                                    .put("query",JSONObject().put("collectionId",s.id).put("verifiedOnly",true).put("legacyMigration",true))
                                    .put("purposes",JSONArray(s.purposes))).getJSONObject("snapshot")}
                                pins=(pins.filterNot{it.getString("id")==pin.getString("id")}+pin)
                            }}){Text("Prepare or recover legacy Knowledge migration source")}
                        }
                    }
                }
                if(nativeJobs.isNotEmpty())item{Text("Native acquisition evidence",style=MaterialTheme.typography.titleMedium)}
                items(nativeJobs,key={it.getString("id")}){job->
                    Card(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(10.dp)){
                            val state=job.getString("state")
                            val source=scopes.firstOrNull{it.id==job.getString("collection")}
                            Text((source?.let{if(it.kind=="terabox")"TeraBox Library" else it.root}
                                ?: "Disconnected source")+" · "+state+job.optString("artworkPartitionRole").takeIf{it.isNotBlank()}?.let{" · Artwork $it"}.orEmpty())
                            Text(job.getJSONArray("mimes").toString())
                            job.optJSONObject("frontier")?.let{frontier->
                                Text(frontier.optString("stage"))
                                val inventory=frontier.optJSONObject("inventory")
                                if(inventory!=null){
                                    Text("Observed: "+inventory.optLong("nextOrdinal"))
                                    val counts=inventory.optJSONObject("counts")
                                    if(counts!=null)Text("Verified: "+counts.optLong("verified")+
                                        " · Pending: "+counts.optLong("pending")+
                                        " · Failed: "+counts.optLong("failed")+
                                        " · Unavailable: "+counts.optLong("unavailable"))
                                }
                                if(frontier.optBoolean("complete")){
                                    Text("Evidence selection admitted by native runtime. No intelligence executed.")
                                    job.optString("artworkPartitionRole").takeIf{it.isNotBlank()}?.let{Text("$it · ${frontier.optJSONObject("admission")?.optLong("count")?:0} original images")}
                                    val admission=frontier.optJSONObject("admission")
                                    if(state=="prepared"&&inventory!=null&&admission!=null)TextButton(onClick={
                                        // Expose only the immutable admission reference.
                                        // The owner supplies learning rights separately.
                                        val binding=JSONObject().put("jobId",job.getString("id"))
                                            .put("inventoryId",inventory.getString("inventoryId"))
                                            .put("snapshotId",frontier.getString("snapshotId"))
                                            .put("selectionDigest",admission.getString("digest"))
                                            .put("selectionCount",admission.getLong("count"))
                                            .put("snapshotRevision",admission.getString("revision"))
                                        val clipboard=getSystemService(android.content.ClipboardManager::class.java)
                                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Native evidence binding",binding.toString()))
                                        android.widget.Toast.makeText(this@NexusEmbeddedDataActivity,"Exact evidence binding copied; no learning rights granted",android.widget.Toast.LENGTH_SHORT).show()
                                    }){Text("Copy exact evidence binding")}
                                }
                            }
                            if(job.optString("error").isNotBlank())Text(job.optString("error"),color=MaterialTheme.colorScheme.error)
                            if(state in setOf("queued","running"))TextButton(onClick={work{
                                withContext(Dispatchers.IO){NexusNativePreparation.pause(applicationContext,job.getString("id"))}
                                nativeJobs=withContext(Dispatchers.IO){NexusNativePreparation.records(applicationContext)}
                            }}){Text("Pause native preparation")}
                            if(state=="blocked"&&job.optJSONObject("frontier")?.optString("stage")=="inventory-blocked")
                                TextButton(enabled=!busy,onClick={work{
                                    val count=withContext(Dispatchers.IO){
                                        NexusNativePreparation.retryFailed(applicationContext,job.getString("id"))
                                    }
                                    error="Scheduled "+count+" exact transient original retries"
                                    nativeJobs=withContext(Dispatchers.IO){NexusNativePreparation.records(applicationContext)}
                                }}){Text("Retry failed originals")}
                            if(state in setOf("paused","blocked","queued","running"))TextButton(onClick={work{
                                withContext(Dispatchers.IO){NexusNativePreparation.resume(applicationContext,job.getString("id"))}
                                nativeJobs=withContext(Dispatchers.IO){NexusNativePreparation.records(applicationContext)}
                            }}){Text("Resume exact preparation")}
                        }
                    }
                }
                item{Text("Retained preparation jobs",style=MaterialTheme.typography.titleMedium)}
                items(preparations,key={it.getString("id")}){j->
                    Card(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(10.dp)){
                            Text(j.getString("state")+" · "+j.getString("collectionId").take(12))
                            if(j.optString("errorCode").isNotBlank())Text(j.getString("errorCode"))
                            if(j.getString("state") in setOf("PENDING","BUILDING","FAILED"))TextButton(enabled=!busy,onClick={work{
                                withContext(Dispatchers.IO){host.call("cancelPreparation",JSONObject().put("snapshotId",j.getString("id")))}
                            }}){Text("Cancel preparation")}
                        }
                    }
                }
                items(pins,key={it.getString("id")}){pin->
                    Card(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(10.dp)){
                            if(pin.has("migrationRevision"))Text("Legacy source records: "+pin.getLong("migrationCount")+" (not yet migrated)")
                            else Text("Pinned "+pin.getLong("assetCount")+" verified originals")
                            Text("Revision "+pin.getString("revision").take(16))
                            TextButton(enabled=!busy,onClick={work{
                                withContext(Dispatchers.IO){host.call("release",JSONObject().put("snapshot",pin))}
                                pins=pins.filterNot{it.getString("id")==pin.getString("id")}
                            }}){Text("Release snapshot")}
                        }
                    }
                }
            }
        }
    }
}

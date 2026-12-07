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
        var permissions by remember{mutableStateOf(false)}
        var busy by remember{mutableStateOf(false)}
        var error by remember{mutableStateOf("")}
        var scopes by remember{mutableStateOf<List<NexusCorpusConsent.Scope>>(emptyList())}
        var preparations by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        var pins by remember{mutableStateOf<List<JSONObject>>(emptyList())}
        suspend fun refresh(){
            val result=withContext(Dispatchers.IO){
                val rows=host.call("preparations",JSONObject()).getJSONArray("preparations")
                NexusCorpusConsent.scopes(applicationContext,owner) to (0 until rows.length()).map{rows.getJSONObject(it)}
            }
            scopes=result.first;preparations=result.second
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
            Text("Local embedded runtime. Media and existing knowledge are authorized by collection. Fusion is a migration source, not the final taxonomy authority.")
            Row{
                TextButton(onClick={permissions=true},enabled=!busy){Text("Data permissions")}
                TextButton(onClick={work{}},enabled=!busy){Text("Refresh")}
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)){
                item{Text("Authorized sources",style=MaterialTheme.typography.titleMedium)}
                if(scopes.isEmpty())item{Text("No collection permissions granted.")}
                items(scopes,key={it.id}){s->
                    Card(Modifier.fillMaxWidth()){
                        Column(Modifier.padding(10.dp)){
                            Text(s.root,style=MaterialTheme.typography.titleMedium)
                            Text(s.kind+" · "+s.purposes.joinToString())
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
        if(permissions)NexusCorpusConsentDialog(owner){permissions=false;work{}}
    }
}

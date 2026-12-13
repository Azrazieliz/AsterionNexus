package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import java.security.MessageDigest

class NexusExecutableResultsActivity:ComponentActivity(){
    companion object{
        private const val PROFILE="nexus.results.profile"
        fun intent(c:Context,profile:String):Intent{
            require(profile in NexusIntegratedExecutables.profiles)
            return Intent(c,NexusExecutableResultsActivity::class.java).putExtra(PROFILE,profile)
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val profile=intent.getStringExtra(PROFILE)?.takeIf{it in NexusIntegratedExecutables.profiles}?:run{finish();return}
        setContent{MaterialTheme{
            val scope=rememberCoroutineScope()
            var files by remember{mutableStateOf<List<NexusIntegratedResults.Saved>?>(null)}
            var candidates by remember{mutableStateOf<List<NexusIntegratedExecutables.Revision>>(emptyList())}
            var knowledge by remember{mutableStateOf<List<org.json.JSONObject>>(emptyList())}
            var selectedKnowledge by remember{mutableStateOf<org.json.JSONObject?>(null)}
            var selected by remember{mutableStateOf<NexusIntegratedResults.Saved?>(null)}
            var busy by remember{mutableStateOf(false)}
            var message by remember{mutableStateOf("")}
            LaunchedEffect(profile){
                try{
                    files=withContext(Dispatchers.IO){NexusIntegratedResults.list(applicationContext,profile)}
                    candidates=withContext(Dispatchers.IO){NexusIntegratedExecutables.candidates(applicationContext,profile)}
                    if(profile=="E09")knowledge=withContext(Dispatchers.IO){NexusKnowledgeFiles.history(applicationContext)}
                }
                catch(problem:Exception){message=problem.message?:"Results unavailable";files=emptyList()}
            }
            val destination=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
                val file=selected;selected=null
                val knowledgeFile=selectedKnowledge;selectedKnowledge=null
                val uri=result.data?.data
                if(result.resultCode==RESULT_OK&&(file!=null||knowledgeFile!=null)&&uri!=null){
                    busy=true
                    scope.launch{
                        try{withContext(Dispatchers.IO){
                            if(knowledgeFile!=null){
                                NexusKnowledgeFiles.export(applicationContext,knowledgeFile,uri)
                            }else{
                            val media=checkNotNull(file)
                            val source=NexusIntegratedResults.resolve(applicationContext,NexusIntegratedResults.uri(applicationContext,media)).second
                            NexusIntegratedResults.verify(source,media)
                            contentResolver.openOutputStream(uri,"wt").use{out->
                                checkNotNull(out){"Export destination unavailable"}
                                source.inputStream().use{it.copyTo(out,65536)}
                            }
                            val hash=MessageDigest.getInstance("SHA-256");var size=0L
                            checkNotNull(contentResolver.openInputStream(uri)).use{input->
                                val block=ByteArray(65536)
                                while(true){val count=input.read(block);if(count<0)break
                                    size+=count;require(size<=media.bytes);hash.update(block,0,count)}
                            }
                            require(size==media.bytes&&NexusCorpusProtocol.hex(hash.digest())==media.sha){"Export readback differs"}
                            }
                        };message="Exported and read back"}
                        catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                        catch(problem:Exception){message="Export could not be verified: "+problem.message}
                        finally{busy=false}
                    }
                }
            }
            Surface(Modifier.fillMaxSize()){
                LazyColumn(Modifier.fillMaxSize().safeDrawingPadding(),contentPadding=PaddingValues(18.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp)){
                    item{
                        TextButton(onClick={finish()}){Text("‹  Workspace")}
                        Text("Retained results",style=MaterialTheme.typography.headlineSmall)
                        Text(NexusInitialBaselines.profiles.getValue(profile))
                        if(message.isNotEmpty())Text(message)
                        if(files==null||busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                        if(files?.isEmpty()==true&&knowledge.isEmpty()&&candidates.isEmpty())Text("No generated results retained yet.")
                    }
                    items(candidates,key={it.binding.sha}){candidate->
                        HorizontalDivider()
                        Text("Learned candidate",style=MaterialTheme.typography.titleMedium)
                        NexusTrialDecision(candidate){
                            candidates=withContext(Dispatchers.IO){NexusIntegratedExecutables.candidates(applicationContext,profile)}
                        }
                        Text("The operational revision remains selected. Trial outputs do not establish improvement.",style=MaterialTheme.typography.bodySmall)
                        TextButton(enabled=!busy,onClick={
                            startActivity(Intent(this@NexusExecutableResultsActivity,NexusNativeAsterionActivity::class.java)
                                .setData(NexusPrivateReviewSource.uri(this@NexusExecutableResultsActivity,candidate.binding))
                                .putExtra("title","Trial "+NexusInitialBaselines.profiles.getValue(profile)))
                        }){Text("Try learned candidate")}
                    }
                    items(knowledge,key={it.getString("namespace")+it.getString("revision")}){row->
                        HorizontalDivider()
                        Text(NexusInitialBaselines.profiles.getValue(row.getString("profile"))+" Knowledge",
                            style=MaterialTheme.typography.titleMedium)
                        Text(NexusVisualKnowledge.label(row))
                        val digest=row.getString("sha256")
                        val pins=row.optJSONArray("pins")
                        if(pins!=null)for(i in 0 until pins.length()){
                            val parent=pins.getJSONObject(i)
                            Text("Uses "+parent.getString("profile")+" · "+parent.getString("revision").take(12))
                        }
                        val consumers=knowledge.filter{candidate->
                            val used=candidate.optJSONArray("pins")
                            used!=null&&(0 until used.length()).any{used.getJSONObject(it).getString("sha256")==digest}
                        }
                        if(consumers.isNotEmpty())Text("Pinned by "+consumers.joinToString{NexusVisualKnowledge.label(it)})
                        if(row.getBoolean("selected"))Text("Selected · quality pending review")
                        else{
                            val successor=row.optString("previousSha").isNotEmpty()&&row.optString("previousSha")==row.getString("activeSha")
                            Text(if(successor)"Successor awaiting selection" else "Retained revision")
                            Text("Switching preserves other revisions and their exact dependencies.")
                            OutlinedButton(enabled=!busy,onClick={
                                busy=true
                                scope.launch{
                                    try{
                                        knowledge=withContext(Dispatchers.IO){
                                            NexusKnowledgeFiles.select(applicationContext,row,row.getString("activeSha"),android.os.CancellationSignal())
                                            NexusKnowledgeFiles.history(applicationContext)
                                        }
                                        message="Selected revision "+row.getString("revision").take(12)
                                    }catch(e:Exception){message=e.message?:"Cannot select revision"}
                                    catch(_:LinkageError){message="Native runtime unavailable"}
                                    finally{busy=false}
                                }
                            }){Text(if(successor)"Use successor" else "Restore this revision")}
                        }
                        TextButton(onClick={startActivity(NexusKnowledgeFiles.opening(this@NexusExecutableResultsActivity,row))}){
                            Text("Open and operate Knowledge")
                        }
                        TextButton(enabled=!busy&&selected==null&&selectedKnowledge==null,onClick={
                            selectedKnowledge=row
                            destination.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE,row.getString("profile")+"-"+row.getString("namespace")+".asterion")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
                        }){Text("Export native Knowledge")}
                    }
                    items(files.orEmpty(),key={it.id+it.file}){file->
                        HorizontalDivider()
                        Text(file.name,style=MaterialTheme.typography.titleMedium)
                        Text(file.mime+" · "+file.bytes+" bytes",style=MaterialTheme.typography.bodySmall)
                        Row{
                            TextButton(enabled=!busy&&selected==null&&selectedKnowledge==null,onClick={
                                val uri=NexusIntegratedResults.uri(this@NexusExecutableResultsActivity,file)
                                NexusFileOpen.open(this@NexusExecutableResultsActivity,uri,
                                    if(file.mime=="application/json")"text/plain"else file.mime,file.name+"."+file.file.substringAfterLast('.'))
                            }){Text("Open")}
                            TextButton(enabled=!busy&&selected==null&&selectedKnowledge==null,onClick={
                                selected=file
                                destination.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                    .setType(file.mime).putExtra(Intent.EXTRA_TITLE,file.name+"."+file.file.substringAfterLast('.'))
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
                            }){Text("Export")}
                        }
                    }
                }
            }
        }}
    }
}

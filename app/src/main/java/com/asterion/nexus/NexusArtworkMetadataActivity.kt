package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ailm.android.ui.screens.NexusCoreArtworkMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Contextual metadata of the exact selected artwork. The Gallery stays in its
 * original task beneath this screen, and all edits use the native Core runtime. */
class NexusArtworkMetadataActivity:ComponentActivity(){
    companion object{
        fun open(activity:Activity,uri:Uri,mime:String,title:String){
            activity.startActivity(Intent(activity,NexusArtworkMetadataActivity::class.java)
                .setDataAndType(uri,mime).putExtra("title",title))
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val uri=intent.data?:run{finish();return}
        val mime=intent.type?:"image/*"
        val title=intent.getStringExtra("title")?:"Artwork"
        if(!mime.startsWith("image/")){finish();return}
        window.statusBarColor=0xff0e1013.toInt()
        window.navigationBarColor=0xff0e1013.toInt()
        setContent{
            NexusSkin{
                var retry by remember{mutableIntStateOf(0)}
                var revision by remember{mutableIntStateOf(0)}
                var id by remember{mutableIntStateOf(0)}
                var error by remember{mutableStateOf<String?>(null)}
                var status by remember{mutableStateOf("")}
                var analysing by remember{mutableStateOf(false)}
                val scope=rememberCoroutineScope()
                LaunchedEffect(retry){
                    id=0;error=null
                    try{
                        id=withContext(Dispatchers.IO){
                            val host=this@NexusArtworkMetadataActivity
                            val registered=NexusArtworkAnalysis.register(host,uri,mime,title)
                            NexusFileDetails.readImageGeometry(host,uri)?.let{(width,height)->
                                com.ailm.android.runtime.StandaloneRuntime.nexusRecordImageGeometry(
                                    registered,uri.toString(),width,height)
                            }
                            registered
                        }
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(failure:Exception){error=failure.message?:"Artwork metadata unavailable"}
                }
                Column(Modifier.fillMaxSize()){
                    Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically){
                        TextButton(onClick={finish()}){NexusActionMark("Back",NexusVisual.silver,22,"Return to artwork")}
                        Text(title,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                        TextButton(enabled=id>0&&!analysing,onClick={
                            analysing=true;status="Analysing original"
                            scope.launch{
                                try{
                                    status=withContext(Dispatchers.IO){NexusArtworkAnalysis.analyze(this@NexusArtworkMetadataActivity,uri,mime,title)}
                                    revision++
                                }catch(cancelled:CancellationException){throw cancelled}
                                catch(failure:Exception){status=failure.message?:"Analysis unavailable"}
                                finally{analysing=false}
                            }
                        }){Text("Analyse")}
                    }
                    if(analysing)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                    if(status.isNotBlank())Text(status,Modifier.padding(horizontal=12.dp,vertical=5.dp),
                        style=MaterialTheme.typography.bodySmall)
                    Box(Modifier.weight(1f).fillMaxWidth()){
                        if(id>0)NexusCoreArtworkMetadata(id,revision){finish()}
                        else Column(Modifier.align(Alignment.Center),horizontalAlignment=Alignment.CenterHorizontally){
                            if(error==null)CircularProgressIndicator()
                            else{
                                Text(error.orEmpty(),Modifier.padding(16.dp))
                                TextButton(onClick={retry++}){Text("Retry")}
                            }
                        }
                    }
                }
            }
        }
    }
}

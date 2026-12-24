package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.CancellationSignal
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** The E01-specific Intelligence surface walks the exact signed profile's
 * linked studies. It never substitutes generated thumbnails, guessed anatomy
 * labels, a generic dashboard or unrelated example images. */
private object ArtworkStudies {
    data class Artifact(val objectId:String,val label:String,val projected:Boolean)
    data class Study(val id:String,val title:String,val competencies:List<String>,val status:String,val artifacts:List<Artifact>,val independentWitness:Boolean)
    private fun query(pin:NexusPrivateReviewSource.Binding,operation:String)=JSONObject().put("method","nativeQuery").put("namespace",pin.namespace).put("revision",pin.revision).put("operation",operation)
    private fun record(pin:NexusPrivateReviewSource.Binding,native:NativePackage,id:String):JSONObject{
        val rows=JSONObject(native.request(query(pin,"get").put("kind","objects").put("id",id).put("limit",1).toString())).getJSONArray("records")
        require(rows.length()==1&&rows.getJSONObject(0).getString("id")==id)
        return rows.getJSONObject(0)
    }
    fun catalogue(c:Context,edition:NexusIntegratedExecutables.Revision,signal:CancellationSignal):List<Study>{
        val pin=edition.binding
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val manifest=JSONObject(native.request(query(pin,"manifestMetadata").put("manifestChunk",edition.manifest).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")==pin.profile&&pin.profile in setOf("E01","E02")&&manifest.getString("revision")==pin.revision)
            val profile=record(pin,native,manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")).getJSONObject("payload")
            val links=profile.getJSONObject("content").optJSONArray("executable.mechanisms")?:return@read emptyList()
            (0 until links.length()).mapNotNull{i->
                signal.throwIfCanceled();val id=links.getString(i);val row=record(pin,native,id)
                if(row.optString("type")!="owned:mechanism-study")return@mapNotNull null
                val study=row.getJSONObject("payload");val artifacts=linkedMapOf<String,Artifact>()
                fun append(value:Any?,label:String){
                    val ref=value as? JSONObject;val objectId=(value as? String)?:ref?.optString("object")?.takeIf{it.isNotBlank()}?:return
                    val path=ref?.optString("nativePath").orEmpty();val key=objectId+"/"+path
                    artifacts.putIfAbsent(key,Artifact(objectId,ref?.optString("label")?.takeIf{it.isNotBlank()}?:label,path.isNotBlank()))
                }
                study.optJSONArray("demonstrations")?.let{a->for(j in 0 until a.length())append(a.opt(j),"Demonstration ${j+1}")}
                for(field in listOf("comparisons","renderPasses","boundaryComparisons"))study.optJSONArray(field)?.let{a->
                    for(j in 0 until a.length()){val pair=a.optJSONObject(j)?:continue
                        append(pair.opt("reference")?:pair.opt("before"),"Reference ${j+1}")
                        append(pair.opt("generated")?:pair.opt("after"),"Observed result ${j+1}")
                    }
                }
                val competency=study.optJSONArray("competencies")
                Study(id,study.optString("title").ifBlank{"Native visual study"},
                    if(competency==null)emptyList()else (0 until competency.length()).mapNotNull{j->(competency.opt(j) as? String)?.takeIf{it.isNotBlank()}},
                    study.optString("status"),artifacts.values.toList(),study.has("acceptanceWitness")&&!study.isNull("acceptanceWitness"))
            }
        }
    }
    fun image(c:Context,pin:NexusPrivateReviewSource.Binding,artifact:Artifact,signal:CancellationSignal):Bitmap?{
        // A whole-image preview cannot be represented as an exact native
        // layer/path isolation. Those selections open in the native viewer.
        if(artifact.projected)return null
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val representation=record(pin,native,artifact.objectId)
            val payload=representation.getJSONObject("payload")
            val resourceId=if(representation.optString("type")=="native:resource")artifact.objectId else payload.optString("resource").takeIf{it.isNotBlank()}?:return@read null
            val resource=record(pin,native,resourceId).getJSONObject("payload")
            val mime=resource.optString("mime");if(mime !in setOf("image/png","image/jpeg","image/webp"))return@read null
            val bytes=resource.getLong("size");val sha=resource.getString("sha256")
            require(bytes>0&&NexusCorpusProtocol.sha.matches(sha));if(payload.has("sha256"))require(payload.getString("sha256")==sha)
            require(bytes<c.cacheDir.usableSpace){"Not enough temporary space to inspect this original"}
            val file=File.createTempFile("e01-native-study-", ".image",c.cacheDir)
            try{
                val hash=MessageDigest.getInstance("SHA-256")
                file.outputStream().use{output->var offset=0L;while(offset<bytes){signal.throwIfCanceled()
                    val end=minOf(bytes,offset+(1L shl 20));val block=native.range(resourceId,offset,end)
                    require(block.size.toLong()==end-offset);hash.update(block);output.write(block);offset=end
                }}
                require(NexusCorpusProtocol.hex(hash.digest())==sha&&file.length()==bytes)
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeFile(file.path,bounds)
                require(bounds.outWidth>0&&bounds.outHeight>0);var sample=1
                while(maxOf(bounds.outWidth,bounds.outHeight)/sample>1152)sample*=2
                BitmapFactory.decodeFile(file.path,BitmapFactory.Options().apply{inSampleSize=sample;inScaled=false})
            }finally{file.delete()}
        }
    }
}

@Composable internal fun NexusArtworkStudies(activity:Activity,edition:NexusIntegratedExecutables.Revision){
    val app=activity.applicationContext
    var studies by remember(edition){mutableStateOf<List<ArtworkStudies.Study>?>(null)}
    var selected by remember(edition){mutableStateOf<String?>(null)}
    var problem by remember(edition){mutableStateOf("")}
    var artifactIndex by remember(selected){mutableIntStateOf(0)}
    val signal=remember(edition){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(edition){try{
        studies=withContext(Dispatchers.IO){ArtworkStudies.catalogue(app,edition,signal)}
        selected=studies?.firstOrNull()?.id
    }catch(cancel:CancellationException){throw cancel}catch(e:Exception){problem=e.message?:"No accessible native visual study"}}
    val rows=studies
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        if(problem.isNotBlank()){Text(problem);return@Column}
        if(rows==null){LinearProgressIndicator(Modifier.fillMaxWidth());return@Column}
        if(rows.isEmpty()){Text("This acquired edition has no linked visual studies yet.");return@Column}
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            for(study in rows)FilterChip(selected=study.id==selected,onClick={selected=study.id},label={Text(study.title)})
        }
        val study=rows.firstOrNull{it.id==selected}?:return@Column
        if(study.competencies.isNotEmpty())Text(study.competencies.joinToString(" · "),style=MaterialTheme.typography.titleSmall)
        Text(if(study.independentWitness)"Independent witness retained" else "Actual construction evidence · independent artistic review not established",style=MaterialTheme.typography.labelMedium)
        val artifact=study.artifacts.getOrNull(artifactIndex)
        if(study.artifacts.isNotEmpty())Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            for((i,ref) in study.artifacts.withIndex())FilterChip(selected=i==artifactIndex,onClick={artifactIndex=i},label={Text(ref.label)})
        }
        if(artifact!=null){
            var status by remember(artifact){mutableStateOf("Opening actual study image")}
            val bitmap by produceState<Bitmap?>(null,artifact){
                val cancel=CancellationSignal()
                try{value=withContext(Dispatchers.IO){ArtworkStudies.image(app,edition.binding,artifact,cancel)}
                    status=if(value==null)"This is a native construction or layer; inspect its exact selection in the native viewer." else "Verified original study image"
                }catch(e:CancellationException){cancel.cancel();throw e}catch(e:Exception){status=e.message?:"This study artifact is not available"}
            }
            bitmap?.let{Image(it.asImageBitmap(),artifact.label,Modifier.fillMaxWidth().height(315.dp),contentScale=ContentScale.Fit)}
            Text(status,style=MaterialTheme.typography.bodySmall)
        }else Text("Select the native study viewer to inspect this operative mechanism.",style=MaterialTheme.typography.bodySmall)
    }
}

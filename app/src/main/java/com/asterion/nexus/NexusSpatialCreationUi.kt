package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** The ordinary spatial studios retain only exact input choices in their
 * own private creation draft, separate from project browsing and results. */
internal class NexusSpatialDraft(context:Context,profile:String,project:String?){
    private val prefs=context.getSharedPreferences("nexus_spatial_creation",Context.MODE_PRIVATE)
    private val slot=profile+":"+NexusCorpusProtocol.digest(project.orEmpty())
    private var row by mutableStateOf(runCatching{JSONObject(prefs.getString(slot,"{}").orEmpty())}.getOrDefault(JSONObject()))
    fun text(key:String,default:String="")=row.optString(key,default)
    fun bool(key:String)=row.optBoolean(key)
    fun array(key:String)=row.optJSONArray(key)?:JSONArray()
    fun objectValue(key:String)=row.optJSONObject(key)
    fun put(key:String,value:Any?)=putAll(key to value)
    fun putAll(vararg values:Pair<String,Any?>){
        val next=JSONObject(row.toString())
        values.forEach{(key,value)->if(value==null)next.remove(key) else next.put(key,value)}
        row=next;prefs.edit().putString(slot,next.toString()).apply()
    }
    fun themeControl(source:JSONObject)=objectValue("themeControls")?.optJSONObject(source.getString("sha256"))?:JSONObject()
    fun changeTheme(source:JSONObject,change:(JSONObject)->Unit){
        val all=JSONObject(objectValue("themeControls")?.toString()?:"{}")
        val key=source.getString("sha256");val owned=all.optJSONObject(key)?:JSONObject()
        change(owned);all.put(key,owned);put("themeControls",all)
    }
    fun themeSelections(sources:List<JSONObject>):Map<String,NexusArtworkPlan.ThemeSelection> = sources.filter{it.optString("profile")=="K03"}.associate{row->
        val own=themeControl(row);val scores=own.optJSONObject("scores")?:JSONObject();val choices=own.optJSONObject("choices")?:JSONObject()
        row.getString("namespace") to NexusArtworkPlan.ThemeSelection(own.optString("version").takeIf{it.isNotBlank()},
            scores.keys().asSequence().filter{scores.optString(it).isNotBlank()}.associateWith{key->scores.getString(key).toDoubleOrNull()?:error("Invalid Theme score: $key")},
            choices.keys().asSequence().associateWith{choices.getString(it)})
    }
    fun choices()=array("knowledge").let{a->List(a.length()){a.getJSONObject(it)}}
    fun choose(rows:List<JSONObject>){
        put("knowledge",JSONArray(rows.map{source->
            JSONObject().put("namespace",source.getString("namespace")).put("sha256",source.getString("sha256"))
                .put("profile",source.getString("profile")).put("title",source.optString("title"))
        }))
    }
}

internal data class NexusSpatialSelection(val available:List<JSONObject>,val missing:List<Pair<JSONObject,String>>)
internal fun NexusSpatialDraft.restoreKnowledge(c:Context,signal:CancellationSignal):NexusSpatialSelection {
    val available=ArrayList<JSONObject>();val missing=ArrayList<Pair<JSONObject,String>>()
    for(choice in choices()){
        signal.throwIfCanceled()
        try{
            // Never replace a missing prior revision with the active edition.
            val actual=NexusKnowledgeFiles.resolve(c,choice.getString("namespace"),choice.getString("sha256"))
            NexusKnowledgeFiles.requireStudySelection(c,actual)
            available.add(actual)
        }catch(e:android.os.OperationCanceledException){throw e}
        catch(e:Exception){missing.add(choice to (e.message?:"Exact revision unavailable"))}
    }
    return NexusSpatialSelection(available,missing)
}

@Composable internal fun NexusSpatialAction(label:String,value:String="",enabled:Boolean=true,action:()->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(enabled=enabled,onClick=action),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
        Text(label,Modifier.weight(1f),fontSize=15.sp,color=if(enabled)NexusVisual.text else NexusVisual.muted)
        if(value.isNotEmpty())Text(value,fontSize=13.sp,color=NexusVisual.muted)
        Spacer(Modifier.width(10.dp));Text("›",fontSize=24.sp,color=NexusVisual.muted)
    }
}

@Composable internal fun NexusSpatialPrimary(label:String,enabled:Boolean=true,action:()->Unit){
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp),horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically){
        Row(Modifier.clickable(enabled=enabled,onClick=action).padding(horizontal=14.dp,vertical=12.dp),
            verticalAlignment=Alignment.CenterVertically){
            Text(label,color=if(enabled)NexusVisual.text else NexusVisual.muted,fontSize=18.sp)
            Spacer(Modifier.width(12.dp));Text("→",fontSize=24.sp,color=NexusVisual.accent)
        }
    }
}

@Composable internal fun NexusSpatialField(label:String,value:String,onChange:(String)->Unit,modifier:Modifier=Modifier){
    Column(modifier.padding(vertical=12.dp)){
        Text(label,color=NexusVisual.muted,fontSize=11.sp,letterSpacing=1.sp)
        Spacer(Modifier.height(6.dp))
        BasicTextField(value,onChange,singleLine=true,textStyle=TextStyle(color=NexusVisual.text,fontSize=21.sp),
            cursorBrush=SolidColor(NexusVisual.accent),modifier=Modifier.fillMaxWidth().heightIn(min=36.dp))
    }
}

@Composable internal fun NexusSpatialKnowledgePicker(activity:Activity,role:String,title:String,rows:List<JSONObject>?,
    selected:List<JSONObject>,onSelect:(JSONObject)->Unit,close:()->Unit){
    var query by androidx.compose.runtime.saveable.rememberSaveable(role){mutableStateOf("")}
    var previous by remember(role){mutableStateOf<List<JSONObject>>(emptyList())}
    var issue by remember(role){mutableStateOf("")}
    val scope=rememberCoroutineScope()
    BackHandler(onBack=close)
    Column(Modifier.fillMaxSize().padding(horizontal=24.dp,vertical=12.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){Text(title,fontSize=24.sp,color=NexusVisual.text,modifier=Modifier.weight(1f))
            NexusFloatingAction("Close","Close selection",close)}
        NexusSpatialField("Find "+title,query,{query=it})
        val filtered=(rows.orEmpty()+selected+previous).distinctBy{it.optString("sha256")}.filter{it.optString("profile")==role&&it.optString("title").contains(query,true)}
        if(issue.isNotBlank())Text(issue,color=NexusVisual.error)
        if(filtered.isEmpty())Text(if(rows==null)"Loading…" else "No compatible saved Knowledge",color=NexusVisual.muted)
        LazyColumn(Modifier.weight(1f)){
            items(filtered,key={it.getString("namespace")+":"+it.getString("sha256")}){row->
                val active=selected.any{it.optString("sha256")==row.optString("sha256")}
                Row(Modifier.fillMaxWidth().heightIn(min=62.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f).clickable{onSelect(row)}){
                        Text(row.optString("title").ifBlank{title},color=if(active)NexusVisual.accent else NexusVisual.text,fontSize=17.sp)
                        Text("Revision "+row.optString("revision").take(8),fontSize=11.sp,color=NexusVisual.muted)
                    }
                    if(active)NexusActionMark("Review",NexusVisual.accent,18)
                    NexusFloatingAction("Info","Inspect exact Knowledge"){
                        runCatching{activity.startActivity(NexusKnowledgeFiles.opening(activity,row))}.onFailure{
                            android.widget.Toast.makeText(activity,it.message?:"Exact Knowledge is unavailable",android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
                val earlier=row.optString("previousSha")
                if(NexusCorpusProtocol.sha.matches(earlier)&&filtered.none{it.optString("sha256")==earlier}){
                    Text("Previous version",Modifier.clickable{
                        scope.launch{
                            try{
                                val prior=withContext(Dispatchers.IO){NexusKnowledgeFiles.resolve(activity,row.getString("namespace"),earlier)}
                                previous=(previous+prior).distinctBy{it.optString("sha256")}
                            }catch(e:Exception){issue=e.message?:"Previous version unavailable"}
                        }
                    }.padding(bottom=12.dp),fontSize=12.sp,color=NexusVisual.accent)
                }
            }
        }
        NexusSpatialPrimary("Done",action=close)
    }
}

/** Native, file-specific controls. Draft edits are keyed by exact file hash,
 * and admitted requests retain the resolved choices even after later edits. */
@Composable internal fun NexusSpatialThemeControls(app:Context,draft:NexusSpatialDraft,theme:JSONObject,enabled:Boolean){
    val source=theme.getString("sha256")
    var versions by remember(source){mutableStateOf<List<NexusArtworkKnowledge.Version>>(emptyList())}
    var issue by remember(source){mutableStateOf("")}
    var retry by remember(source){mutableIntStateOf(0)}
    val signal=remember(source,retry){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        try{versions=withContext(Dispatchers.IO){NexusArtworkKnowledge.versions(app,theme,signal)};issue=""}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){issue=e.message?:"Exact Theme controls are unavailable"}
    }
    if(issue.isNotBlank())NexusSpatialAction(issue,"Retry",enabled){retry++}
    if(versions.isEmpty())return
    val current=draft.themeControl(theme)
    val exact=current.optString("version").ifBlank{versions.firstOrNull{it.default}?.id?:versions.first().id}
    Text(theme.optString("title").ifBlank{"Theme"},fontSize=12.sp,color=NexusVisual.muted)
    versions.forEach{version->NexusSpatialAction(version.title,if(version.id==exact)"Selected" else "",enabled){
        draft.changeTheme(theme){it.put("version",version.id).put("scores",JSONObject()).put("choices",JSONObject())}
    }}
    val version=versions.firstOrNull{it.id==exact}?:return
    val values=current.optJSONObject("scores")?:JSONObject()
    version.scores.forEach{control->NexusSpatialField(control.label+" (default ${control.default})",values.optString(control.path),{value->
        if(enabled)draft.changeTheme(theme){own->own.put("version",version.id).put("scores",(own.optJSONObject("scores")?:JSONObject()).put(control.path,value))}
    })}
    val choices=current.optJSONObject("choices")?:JSONObject()
    version.choices.forEach{control->
        Text(control.label,fontSize=12.sp,color=NexusVisual.muted)
        control.values.forEach{option->NexusSpatialAction(option.label,if(choices.optString(control.path,control.default)==option.literal)"Selected" else "",enabled){
            draft.changeTheme(theme){own->own.put("version",version.id).put("choices",(own.optJSONObject("choices")?:JSONObject()).put(control.path,option.literal))}
        }}
    }
}

@Composable internal fun NexusSpatialOriginalPreview(app:Context,original:E04Original?,modifier:Modifier=Modifier){
    var issue by remember(original?.sha){mutableStateOf("")}
    var retry by remember(original?.sha){mutableIntStateOf(0)}
    val bitmap by produceState<Bitmap?>(null,original?.sha,retry){
        value=null;issue=""
        val source=original?:return@produceState
        val signal=CancellationSignal()
        try{
            value=withContext(Dispatchers.IO){
                val file=NexusRasterSurvey.original(app,source.sha,signal)
                require(file.length()==source.bytes)
                val opt=BitmapFactory.Options().apply{
                    inSampleSize=1
                    while(maxOf(source.width,source.height)/inSampleSize>1200)inSampleSize*=2
                }
                BitmapFactory.decodeFile(file.path,opt)?:error("The exact illustration cannot be decoded")
            }
            awaitDispose{signal.cancel()}
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){issue=e.message?:"Retained illustration unavailable"}
        finally{signal.cancel()}
    }
    if(issue.isNotBlank()){
        Text(issue,fontSize=12.sp,color=NexusVisual.muted)
        NexusSpatialAction("Retry exact illustration"){retry++}
    }
    val activity=androidx.compose.ui.platform.LocalContext.current as? Activity
    val scope=rememberCoroutineScope()
    bitmap?.let{Image(it.asImageBitmap(),contentDescription="Selected illustration, inspect original",contentScale=ContentScale.Fit,
        modifier=modifier.clickable(enabled=activity!=null&&original!=null){
            val owner=activity?:return@clickable
            val source=original?:return@clickable
            scope.launch{
                val signal=CancellationSignal()
                try{
                    val file=withContext(Dispatchers.IO){NexusRasterSurvey.original(app,source.sha,signal).also{require(it.length()==source.bytes)}}
                    check(NexusFileOpen.openForReview(owner,android.net.Uri.fromFile(file),source.mime,"Selected illustration",-1L))
                }catch(e:Exception){android.widget.Toast.makeText(owner,e.message?:"Exact illustration unavailable",android.widget.Toast.LENGTH_LONG).show()}
                finally{signal.cancel()}
            }
        })}
}

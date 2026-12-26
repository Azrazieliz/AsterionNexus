package com.asterion.nexus

import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class NexusRegionComparisonActivity:ComponentActivity(){
    private data class Study(val source:File,val survey:JSONObject,val rows:JSONArray)
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))
        require(pin.kind=="integrated"&&pin.profile=="E08")
        setContent{NexusSkin{Compare(pin)}}
    }
    private fun study(pin:NexusPrivateReviewSource.Binding,rows:List<JSONObject>,uri:Uri,
                      signal:CancellationSignal,progress:(String)->Unit):Study{
        val roster=NexusVisualKnowledge.production(this,"E08",rows,signal)
        val file=NexusRasterSurvey.capture(this,uri,signal)
        val view=NexusVisualKnowledge.projection(this,Uri.fromFile(file),signal,true)
        return NexusVisualKnowledge.read(this,pin,signal){session->
            val survey=NexusRasterSurvey.collect(this,file,session,pin.revision,signal,true,progress)
            require(view.getString("sha256")==survey.getString("sha256"))
            val q=JSONObject().put("method","nativeRegionalComparison").put("expected",pin.revision)
                .put("survey",survey).put("roster",roster).put("media",NexusVisualKnowledge.tensor(view.getString("detailRgba"),64))
            val response=JSONObject(session.request(q.toString()))
            require(response.getString("revision")==pin.revision&&response.getString("original")==file.nameWithoutExtension&&
                response.getString("coverageDigest")==survey.getString("coverageDigest")&&!response.getBoolean("canonicalWrite"))
            Study(file,survey,response.getJSONArray("comparisons"))
        }
    }

    @Suppress("DEPRECATION")
    @Composable private fun Detail(s:Study,i:Int){
        val w=s.survey.getInt("width");val h=s.survey.getInt("height")
        fun edge(k:Int,n:Int)=(k*n+3)/4
        val rect=Rect(edge(i%4,w),edge(i/4,h),edge(i%4+1,w),edge(i/4+1,h))
        val image by produceState<android.graphics.Bitmap?>(null,s,i){
            value=null
            value=withContext(Dispatchers.IO){
                runCatching{
                    val decoder=checkNotNull(BitmapRegionDecoder.newInstance(s.source.path,false))
                    try{
                        val options=BitmapFactory.Options().apply{
                            inSampleSize=1;inScaled=false
                            while(maxOf(rect.width(),rect.height())/inSampleSize>768)inSampleSize*=2
                        }
                        decoder.decodeRegion(rect,options)
                    }finally{decoder.recycle()}
                }.getOrNull()
            }
        }
        Text("Original region · "+rect.flattenToString())
        image?.let{Image(it.asImageBitmap(),"Selected comparison region",Modifier.fillMaxWidth().heightIn(max=300.dp))}
    }

    @Composable private fun Compare(pin:NexusPrivateReviewSource.Binding){
        var available by remember{mutableStateOf(emptyList<JSONObject>())}
        var selected by remember{mutableStateOf(emptyList<JSONObject>())}
        var result by remember{mutableStateOf<Study?>(null)}
        var cell by remember{mutableStateOf(0)}
        var status by remember{mutableStateOf("")}
        var work by remember{mutableStateOf<CancellationSignal?>(null)}
        val scope=rememberCoroutineScope()
        DisposableEffect(Unit){onDispose{work?.cancel()}}
        var reload by remember{mutableIntStateOf(0)}
        var unavailable by remember{mutableStateOf(false)}
        LaunchedEffect(reload){
            val signal=CancellationSignal()
            work=signal;unavailable=false;status="Opening exact Knowledge revisions"
            try{
                available=withContext(Dispatchers.IO){NexusVisualKnowledge.list(applicationContext,"E08",signal)}
                status=if(available.none{it.optString("profile")=="K01"})"No compatible Characters retained." else ""
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                unavailable=true
                status=if(signal.isCanceled)"Opening stopped." else e.message?:"Could not verify retained Knowledge."
            }finally{if(work===signal)work=null}
        }
        val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null){
                val signal=CancellationSignal()
                work=signal;result=null;status="Opening exact revisions"
                scope.launch{
                    try{
                        val report=withContext(Dispatchers.IO){study(pin,selected,uri,signal){step->
                            scope.launch(Dispatchers.Main){if(work===signal)status=step}
                        }}
                        result=report
                        val focus=report.survey.getJSONArray("focus")
                        cell=4*(4*focus.getInt(1)/report.survey.getInt("height"))+4*focus.getInt(0)/report.survey.getInt("width")
                        status="Compared all ${report.survey.getLong("covered")} pixels. Regional evidence is uncalibrated."
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){status=if(signal.isCanceled)"Stopped" else e.message?:"Comparison incomplete"}
                    finally{work=null}
                }
            }
        }
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement=Arrangement.spacedBy(8.dp)){
                TextButton(onClick={finish()}){Text("‹  Workspace")}
                Text("Regional comparison",style=MaterialTheme.typography.headlineSmall)
                Text("Choose Characters and optionally one taxonomy. Use similar framing. A difference may reflect pose, medium or background. Identity remains unresolved.")
                if(unavailable&&work==null)TextButton(onClick={reload++}){Text("Reopen Knowledge")}
                for(r in available)Row{
                    Checkbox(r in selected,{on->result=null;selected=if(on)selected+r else selected-r},enabled=work==null)
                    Text(NexusVisualKnowledge.label(r))
                }
                if(work==null)Button(enabled=selected.any{it.getString("profile")=="K01"}&&selected.count{it.getString("profile")=="K07"}<=1,
                    onClick={picker.launch(arrayOf("image/*"))}){Text("Compare an original")}
                else TextButton(onClick={work?.cancel()}){Text("Stop")}
                Text(status)
                result?.let{s->
                    for(y in 0..3)Row{for(x in 0..3){
                        val j=4*y+x
                        TextButton(onClick={cell=j},modifier=Modifier.weight(1f)){Text(if(cell==j)"● ${j+1}" else "${j+1}")}
                    }}
                    Detail(s,cell)
                    for(idx in 0 until s.rows.length()){
                        val row=s.rows.getJSONObject(idx)
                        Text(row.getString("candidate")+" · "+row.getString("coverage"),style=MaterialTheme.typography.titleMedium)
                        InspectionPlan(row){cell=it}
                        NexusRegionGeometry(row)
                        Text("Preserved contacts ${row.getInt("preservedContacts")} · disrupted ${row.getInt("disruptedContacts")}")
                        row.optJSONObject("taxonomy")?.let{Text("K07 association · "+it.getString("association"))}
                        Text(row.getString("regionalStatus"))
                        row.optJSONObject("hypothesis")?.let{h->
                            Text(h.getString("state")+" · favored over "+h.getInt("favors")+" · opposed by "+
                                h.getInt("opposes")+" · no identity assignment")
                        }
                        if(row.has("outsideRegionalIntervals"))Text("${row.getInt("outsideRegionalIntervals")} of 144 measurements outside the observed intervals")
                        row.optJSONObject("alignment")?.let{registration->
                            val hits=registration.getJSONArray("aligned")
                            if(registration.has("within"))Text("${registration.getInt("within")} relative lengths in range · ${registration.getInt("outside")} outside · ${registration.getInt("rigidPairs")} low-variation pairs")
                            Text("${hits.length()} of ${registration.getInt("recurring")} recurring points share a spatial transform")
                            registration.optString("reference").takeIf{it.isNotBlank()&&it!="null"}?.let{Text("Reference · "+it.take(12))}
                            val w=s.survey.getInt("width")
                            val h=s.survey.getInt("height")
                            registration.optJSONObject("affineEvidence")?.let{affine->
                                val observed=affine.optJSONArray("aligned")
                                if(affine.optString("state")=="resource-pending")Text("Alternate viewpoint comparison needs more available work")
                                else if(observed!=null&&observed.length()>0){
                                    Text("${observed.length()} recurring points support an alternate projected viewpoint; not an identity decision.")
                                    for(j in 0 until observed.length()){
                                        val point=observed.getJSONObject(j)
                                        val z=point.getJSONArray("observed");val x=z.getInt(0);val y=z.getInt(1)
                                        if(4*(4*y/h)+4*x/w==cell){val a=point.getJSONArray("reference")
                                            Text("Alternate view · (${a.getInt(0)}, ${a.getInt(1)}) → ($x, $y)")}
                                    }
                                }
                            }
                            for(j in 0 until hits.length()){
                                val point=hits.getJSONObject(j)
                                val a=point.getJSONArray("reference")
                                val z=point.getJSONArray("observed")
                                val x=z.getInt(0);val y=z.getInt(1)
                                if(4*(4*y/h)+4*x/w==cell)
                                    Text("(${a.getInt(0)}, ${a.getInt(1)}) → ($x, $y) · ${point.getInt("differentBits")} of 64 local contrasts differ")
                            }
                        }
                        val pairs=row.optJSONArray("contrasts")?:continue
                        for(j in 0 until pairs.length()){
                            val other=pairs.getJSONObject(j)
                            val regions=other.getJSONArray("regions")
                            val r=(0 until regions.length()).map{regions.getJSONObject(it)}.find{it.getInt("cell")==cell}
                            Text("Compared with "+other.getString("alternative"))
                            if(r==null)Text("No separating evidence here")
                            else for((k,name) in listOf("supports" to "Supports this view","opposes" to "Supports the alternative","outsideBoth" to "Outside both")){
                                val a=r.getJSONArray(k)
                                if(a.length()>0)Text(name+" · "+(0 until a.length()).joinToString{a.getString(it)})
                            }
                        }
                    }
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
internal fun NexusRegionGeometry(row:org.json.JSONObject){
    val g=row.optJSONObject("geometry")?:return
    if(g.optString("schema")!="asterion.region-prediction/1")return
    val comparisons=g.getJSONArray("trials")
    Text("Region predictions from other landmarks · ${g.getInt("direct")} direct · ${g.getInt("reflected")} reflected · ${g.getInt("disagreements")} disagree")
    for(i in 0 until comparisons.length()){
        val trial=comparisons.getJSONObject(i)
        val state=trial.getString("state")
        if(state!="direct")Text("Region ${trial.getInt("region")+1} · $state")
    }
    Text("Missing or nonreciprocal regions · ${g.getJSONArray("nonReciprocalOrMissing").length()}. Visibility and identity remain uncertain.")
}

/** These are review shortcuts into the original raster. A missing contrast
 * never removes a candidate or supplies a canonical attribute. */
@Composable
private fun InspectionPlan(row:JSONObject,inspect:(Int)->Unit){
    val plan=row.optJSONObject("inspection")?:return
    if(plan.optString("schema")!="asterion.character-inspection/1"||
        plan.getBoolean("identityAssigned")||plan.getBoolean("canonicalWrite"))return
    fun labels(a:JSONArray)=(0 until a.length()).joinToString{a.getString(it)}
    Text("Checks for the available distinctions",style=MaterialTheme.typography.titleSmall)
    for((key,title) in listOf("opposing" to "Contrasts against this view",
        "supporting" to "Contrasts supporting this view","canonical" to "K07 distinctions to inspect")){
        val group=plan.optJSONObject(key)?:continue
        val checks=group.getJSONArray("checks")
        Text(title+" · ${group.getInt("covered")} alternatives · "+
            (if(group.optBoolean("minimumProven",true))"minimum set" else "complete coverage plan"))
        for(i in 0 until checks.length()){
            val item=checks.getJSONObject(i)
            val others=labels(item.getJSONArray("alternatives"))
            if(key=="canonical"){
                val family=item.getString("key")
                val expected=row.getJSONObject("taxonomy").getJSONObject("supportedFamilies").getJSONObject(family)
                val interval=expected.optJSONObject("range")?.let{r->
                    " ${r.getDouble("lower")}–${r.getDouble("upper")} ${r.getString("unit")} · ${r.getString("frame")}"
                }.orEmpty()
                Text("$family · "+labels(expected.getJSONArray("values"))+interval+" · differs from $others")
            }else{
                val target=item.getInt("key")
                TextButton(onClick={inspect(target)}){Text("Inspect region ${target+1} · $others")}
            }
        }
        val unresolved=group.getJSONArray("unresolved")
        if(unresolved.length()>0)Text("No such distinction for "+labels(unresolved))
    }
    if(plan.has("canonical")&&!plan.isNull("canonical"))
        Text("K07 describes the enrolled Character. Visibility in this image still needs review.")
}

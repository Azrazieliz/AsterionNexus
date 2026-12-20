package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.PriorityQueue
import kotlin.math.sqrt

/** Compare the same learned visual response, not filenames, K07 labels,
 * proposal JSON, mask rows of different instances or identity confidence.
 * This does not call the producer again or load the optional Fusion model. */
internal object NexusIdentificationSimilarity{
    private val p=NexusCorpusProtocol
    private const val RESULT_WINDOW=12
    internal data class Descriptor(val source:String,val context:String,val shape:List<Int>,val unit:DoubleArray)
    data class Match(val file:NexusIntegratedResults.Saved,val source:String,val score:Double)
    data class Result(val compared:Int,val unavailable:Int,val partialCatalogue:Boolean,val matches:List<Match>)

    internal fun descriptor(body:JSONObject,revision:String,check:()->Unit={}):Descriptor?{
        if(body.optString("schema")!="asterion.initial-recognition-observation/1"||
            body.optString("source_revision")!=revision||body.optString("observationRole")!="native-observation"||
            body.opt("canonical_write")!=false)return null
        val source=body.optJSONObject("source")?.optString("sha256")?.takeIf{p.sha.matches(it)}?:return null
        val brief=body.opt("briefTokens")?:return null
        if(brief !is JSONArray&&brief !is JSONObject)return null
        val tensor=body.optJSONObject("observations")?.optJSONObject("features")?:return null
        val shape=tensor.optJSONArray("shape")?:return null
        val values=tensor.optJSONArray("values")?:return null
        if(shape.length()!=3||axis(shape,0)!=1)return null
        val count=axis(shape,1);val width=axis(shape,2)
        if(count<=0||width<=0||count.toLong()*width!=values.length().toLong())return null
        // Keep both average and variation across headed query slots instead
        // of equating one slot's label with another image's slot. The
        // coordinate basis and observation brief must still match exactly.
        val scratch=Math.multiplyExact(width,2)
        NexusJournalWire.admit(Math.multiplyExact(scratch,8),NexusJournalWire.progress,4)
        val mean=DoubleArray(width)
        val variation=DoubleArray(width)
        for(row in 0 until count){
            check()
            for(k in 0 until width){
                val value=(values.opt(row*width+k) as? Number)?.toDouble()?.takeIf{it.isFinite()}?:return null
                val delta=value-mean[k]
                mean[k]+=delta/(row+1)
                variation[k]+=delta*(value-mean[k])
            }
        }
        val vector=DoubleArray(scratch){i->if(i<width)mean[i] else sqrt((variation[i-width]/count).coerceAtLeast(0.0))}
        var length=0.0
        for(x in vector){if(!x.isFinite())return null;length=Math.hypot(length,x)}
        if(!length.isFinite()||length<=0.0)return null
        for(i in vector.indices)vector[i]/=length
        return Descriptor(source,p.digest(p.canonical(brief)),listOf(1,count,width),vector)
    }

    private fun axis(shape:JSONArray,i:Int):Int=when(val n=shape.opt(i)){
        is Int->n
        is Long->if(n in 1..Int.MAX_VALUE.toLong())n.toInt() else 0
        else->0
    }

    internal fun score(a:Descriptor,b:Descriptor):Double?{
        if(a.source==b.source||a.context!=b.context||a.shape!=b.shape||a.unit.size!=b.unit.size)return null
        var result=0.0
        for(i in a.unit.indices)result+=a.unit[i]*b.unit[i]
        return result.takeIf{it.isFinite()}?.coerceIn(-1.0,1.0)
    }

    private fun read(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):Descriptor?{
        val pages=NexusIntegratedResults.observations(c,saved,signal)
        // The native route declares one public result even when its
        // construction is also retained. Never guess on other routes.
        if(pages.identification==null&&pages.count!=1)return null
        val rows=pages.verified(pages.firstPage,signal).records
        if(rows.length()!=1)return null
        val row=rows.getJSONObject(0)
        if(row.optString("type")!="owned:E08-result")return null
        return descriptor(row.optJSONObject("payload")?:return null,saved.revision,signal::throwIfCanceled)
    }

    internal fun forOriginal(c:Context,original:String,signal:CancellationSignal,after:NexusResultIndex.Cursor?=null):
        Pair<List<NexusIntegratedResults.Saved>,NexusResultIndex.Cursor?>{
        require(p.sha.matches(original))
        signal.throwIfCanceled()
        val page=NexusResultIndex.page(c,NexusResultIndex.Filter(profile="E08",mediaOnly=true,
            mime="application/json",observedInput=original),after,12)
        val eligible=page.items.mapNotNull{item->
            signal.throwIfCanceled()
            val saved=item.media?:return@mapNotNull null
            val query=try{read(c,saved,signal)}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){null}
            saved.takeIf{saved.project!=null&&query?.source==original}
        }
        signal.throwIfCanceled()
        return eligible to page.next
    }

    internal fun checkOriginal(c:Context,saved:NexusIntegratedResults.Saved,sha:String,signal:CancellationSignal){
        require(p.sha.matches(sha)&&saved.profile=="E08"&&saved.project!=null)
        require(read(c,saved,signal)?.source==sha){"The exact source observation is no longer eligible."}
    }

    suspend fun compare(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):Result{
        require(saved.profile=="E08"&&saved.mime=="application/json"&&saved.project!=null)
        val query=checkNotNull(readResultWindow{read(c,saved,signal)}){"This observation has no comparable learned visual response."}
        val filter=NexusResultIndex.Filter(project=saved.project,profile="E08",mediaOnly=true,mime="application/json")
        val order=compareBy<Match>{it.score}.thenByDescending{it.file.locator}
        val best=PriorityQueue(RESULT_WINDOW,order)
        var cursor:NexusResultIndex.Cursor?=null
        var compared=0;var unavailable=0;var incomplete=false
        do{
            val page=withContext(Dispatchers.IO){
                NexusPhoneBudget.ready(c,signal)
                NexusResultIndex.page(c,filter,cursor,16)
            }
            incomplete=incomplete||page.incomplete
            for(item in page.items){
                signal.throwIfCanceled()
                val candidate=item.media?:continue
                // Exact producer also fixes the native numerical graph and
                // interpreter, not merely a profile, ID or version label.
                if(candidate.locator==saved.locator||candidate.producer!=saved.producer||
                    candidate.namespace!=saved.namespace||candidate.revision!=saved.revision)continue
                val observation=try{readResultWindow{read(c,candidate,signal)}}
                catch(cancel:CancellationException){throw cancel}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(e:Exception){NexusResidentBudget.preserveJournal(e);null}
                if(observation==null){unavailable=Math.addExact(unavailable,1);continue}
                val strength=score(query,observation)?:continue
                val match=Match(candidate,observation.source,strength)
                compared=Math.addExact(compared,1)
                val prior=best.firstOrNull{it.source==observation.source}
                if(prior!=null){
                    if(order.compare(match,prior)>0){best.remove(prior);best.add(match)}
                }else if(best.size<RESULT_WINDOW)best.add(match)
                else if(order.compare(match,best.peek())>0){best.poll();best.add(match)}
            }
            check(cursor==null||page.next!=cursor){"The retained comparison catalogue changed. Try again."}
            cursor=page.next
        }while(cursor!=null)
        signal.throwIfCanceled()
        return Result(compared,unavailable,incomplete,best.toList().sortedWith(order.reversed()))
    }
}

@Composable
internal fun NexusNativeImageMatches(file:NexusIntegratedResults.Saved,openInitially:Boolean=false){
    if(file.profile!="E08"||file.project==null)return
    val host=LocalContext.current
    val context=host.applicationContext
    var shown by androidx.compose.runtime.saveable.rememberSaveable(file.locator,file.sha){mutableStateOf(openInitially)}
    var attempt by remember(file.locator,file.sha){mutableIntStateOf(0)}
    var result by remember(file.locator,file.sha){mutableStateOf<NexusIdentificationSimilarity.Result?>(null)}
    var problem by remember(file.locator,file.sha){mutableStateOf("")}
    var openProblem by remember(file.locator,file.sha){mutableStateOf(false)}
    val signal=remember(shown,attempt,file.locator,file.sha){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    TextButton(onClick={shown=!shown}){
        Text(if(shown)"Close image comparison" else if(file.project.isNullOrEmpty())
            "Find similar images in retained independent work" else "Find similar observed images in this project")
    }
    if(!shown)return
    LaunchedEffect(signal){
        result=null;problem="";openProblem=false
        try{result=NexusIdentificationSimilarity.compare(context,file,signal)}
        catch(cancel:CancellationException){throw cancel}
        catch(_:OutOfMemoryError){problem="Not enough memory to verify an observation. The original is unchanged."}
        catch(e:Exception){problem=e.message?.take(160)?:"Could not verify the retained image comparisons."}
    }
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        result?.let{page->
            Text("${page.compared} matching-edition observations compared. This is learned visual similarity, not an identity decision.",
                style=MaterialTheme.typography.bodySmall)
            if(page.unavailable>0||page.partialCatalogue)Text("Some saved observations could not be included.",
                style=MaterialTheme.typography.bodySmall)
            if(page.matches.isEmpty())Text("No other observed original has the same compatible learned response and brief.")
            for(match in page.matches){
                val item=match.file
                TextButton(onClick={
                    openProblem=runCatching{
                        host.startActivity(NexusExecutableResultsActivity.focus(host,NexusResultIndex.media(item)))
                    }.isFailure
                }){
                    Text(item.name+" · "+String.format(java.util.Locale.ROOT,"%.3f",match.score)
                        +" · original "+match.source.take(10),style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        if(result==null&&problem.isBlank()){
            LinearProgressIndicator()
            TextButton(onClick={shown=false}){Text("Stop comparing")}
        }
        if(openProblem)Text("The selected retained observation could not be reopened.",color=MaterialTheme.colorScheme.error)
        if(problem.isNotBlank()){
            Text(problem,color=MaterialTheme.colorScheme.error)
            TextButton(onClick={attempt++}){Text("Try again")}
        }
    }
}

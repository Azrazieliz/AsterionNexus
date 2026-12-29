package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating

import android.content.Context
import android.os.CancellationSignal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Personal quality/usefulness is independent of factual confidence,
 * content classification and candidate qualification. Use Nexus's existing
 * exact content rating store, not a second notion of a star rating.
 * A successor never inherits the rating of its predecessor. */
internal object NexusKnowledgeRatings {
    private val p=NexusCorpusProtocol
    fun get(c:Context,pin:NexusPrivateReviewSource.Binding):Int{
        require(pin.profile.matches(Regex("K0[1-7]"))&&pin.kind in setOf("knowledge","first"))
        return NexusRegistry(c).fileRating(pin.sha)
    }
    fun set(c:Context,pin:NexusPrivateReviewSource.Binding,score:Int,s:CancellationSignal){
        require(PersonalRating.isInput(score))
        require(pin.profile.matches(Regex("K0[1-7]"))&&pin.kind in setOf("knowledge","first"))
        // The user rates the displayed signed revision, not the current
        // mutable head or a same-named successor. Working K07 is an
        // append-only history whose exact prefix is independently pinned.
        val row=if(pin.kind=="knowledge")NexusKnowledgeFiles.metadata(c,pin)
            else if(pin.profile=="K07")NexusK07Transfer.resolve(c,pin.namespace,pin.sha)
            else NexusFirstFiles.receipt(c,pin.key)
        val actual=if(pin.kind=="knowledge")NexusKnowledgeFiles.binding(row) else NexusFirstFiles.binding(row)
        require(actual==pin)
        val file=if(row.optBoolean("workingK07"))NexusK07Transfer.working(c,row,s)else NexusPrivateReviewSource.file(c,pin)
        if(row.optBoolean("workingK07")){
            val admission=NexusNativeTaskOptions.parse(row.getJSONObject("opening").toString())
            val opts=p.copy(admission.trust).put("compute",false).put("edit",false).put("revision",pin.revision)
                .put("canonicalRead",JSONObject().put("mode","prefix").put("sha256",pin.sha).put("bytes",pin.bytes))
            NexusNativeTaskOptions.applyOpeningGrant(opts,admission);NexusNativeHost.initialize(c)
            org.asterion.runtime.NativePackage.openEmbedded(file,opts.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
                s.setOnCancelListener(native::cancel)
                try{
                    val cap=JSONObject(native.request("{\"method\":\"capabilities\"}"))
                    require(cap.getString("revision")==pin.revision&&cap.getString("namespace")==pin.namespace&&cap.getString("authority")=="Authorized")
                    s.throwIfCanceled()
                }finally{s.setOnCancelListener(null)}
            }
        }else require(NexusOriginalStore.matches(file,pin.bytes,pin.sha){s.throwIfCanceled()}){"This exact Knowledge file changed."}
        s.throwIfCanceled()
        NexusRegistry(c).setKnowledgeRating(pin.sha,score)
        require(get(c,pin)==score)
        if(PersonalRating.isScore(score))runCatching{NexusCreatorLabFeedback.enqueue(c,pin)}
    }
    data class Rated(val pin:NexusPrivateReviewSource.Binding,val score:Int,val producer:String?,val title:String)
    /** Reopen exact rated revisions from the existing retention store.
     * E09 can study a rated construction; the rating is never its truth label. */
    fun rated(c:Context,s:CancellationSignal):List<Rated>{
        val registry=NexusRegistry(c)
        return NexusKnowledgeFiles.history(c).mapNotNull{row->
            s.throwIfCanceled()
            val pin=NexusKnowledgeFiles.binding(row)
            val score=registry.fileRating(pin.sha)
            if(!PersonalRating.isScore(score))null else Rated(pin,score,row.optString("producerSha256").takeIf(p.sha::matches),row.optString("title"))
        }.sortedWith(compareByDescending<Rated>{it.score}.thenBy{it.pin.profile}.thenBy{it.pin.sha})
    }
    /** A direct rating and an actual result rating are separate observations.
     * Read them afresh at enrollment; changing/clearing a rating cannot leave
     * an additional stale contribution or turn a predicted score into a rating. */
    fun feedback(c:Context,receipt:JSONObject,saved:NexusIntegratedResults.Saved):JSONObject{
        val registry=NexusRegistry(c)
        val refs=NexusKnowledgeObservationQueue.references(receipt)
        val direct=JSONArray()
        for(ref in refs){
            val exact=runCatching{NexusKnowledgeFiles.resolve(c,ref.namespace,ref.sha)}.getOrNull()?:continue
            val pin=NexusKnowledgeFiles.binding(exact)
            if(pin.revision!=ref.revision||pin.profile!=ref.profile)continue
            val score=registry.fileRating(ref.sha)
            direct.put(JSONObject().put("profile",ref.profile).put("namespace",ref.namespace).put("revision",ref.revision)
                .put("sha256",ref.sha).put("ownerRating",if(PersonalRating.isScore(score))score else JSONObject.NULL))
        }
        val ratingSha=if(saved.profile in setOf("E01","E02"))
            runCatching{NexusArtworkLibrary.ratingIdentity(c,saved,receipt.optJSONObject("nativeResult"))}.getOrDefault(saved.sha)
            else saved.sha
        val score=registry.fileRating(ratingSha)
        return JSONObject().put("schema","nexus.knowledge-training-feedback/2").put("ratingScale",PersonalRating.SCHEMA).put("profile",saved.profile)
            .put("producer",saved.producer).put("outputSha256",saved.sha)
            .put("outputRating",if(PersonalRating.isScore(score))score else JSONObject.NULL).put("knowledge",direct)
            .put("factualAcceptance",false).put("evaluationAcceptance",false)
    }
    internal fun preference(feedback:JSONObject):Double{
        val values=mutableListOf<Double>()
        val output=feedback.opt("outputRating")
        require(feedback.optString("ratingScale")==PersonalRating.SCHEMA)
        if(output is Number&&PersonalRating.isScore(output.toInt()))values.add(output.toDouble())
        val refs=feedback.optJSONArray("knowledge")?:JSONArray()
        val knowledge=(0 until refs.length()).mapNotNull{(refs.getJSONObject(it).opt("ownerRating") as? Number)?.takeIf{value->PersonalRating.isScore(value.toInt())}?.toDouble()}
        if(knowledge.isNotEmpty())values.add(knowledge.average())
        // This is an internal non-negative study-priority weight, not a personal rating.
        // Missing judgments get neutral scheduling only; signed dislike downweights and signed appreciation upweights.
        return if(values.isEmpty())50.0 else (values.average()+100.0)/2.0
    }
}

@Composable
internal fun NexusKnowledgeRatingButton(c:Context,pin:NexusPrivateReviewSource.Binding,enabled:Boolean=true){
    var current by remember(pin){mutableIntStateOf(PersonalRating.UNRATED)}
    var show by remember(pin){mutableStateOf(false)}
    var value by remember(pin){mutableFloatStateOf(0f)}
    var working by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    val scope=rememberCoroutineScope()
    LaunchedEffect(pin){current=withContext(Dispatchers.IO){NexusKnowledgeRatings.get(c,pin)}}
    TextButton(enabled=enabled&&!working,onClick={value=if(PersonalRating.isScore(current))current.toFloat()else 0f;error="";show=true}){
        Text(if(!PersonalRating.isScore(current))"Rate Knowledge" else "Rating $current/100")
    }
    if(show)AlertDialog(onDismissRequest={if(!working)show=false},title={Text("Rate this revision")},
        text={
            androidx.compose.foundation.layout.Column {
                Text("Personal quality and usefulness · "+value.toInt()+"/100")
                Slider(value=value,onValueChange={value=it},valueRange=PersonalRating.MIN.toFloat()..PersonalRating.MAX.toFloat(),enabled=!working)
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={
            TextButton(enabled=!working,onClick={
                working=true
                scope.launch{
                    try{val chosen=value.toInt();withContext(Dispatchers.IO){NexusKnowledgeRatings.set(c,pin,chosen,CancellationSignal())};current=chosen;show=false}
                    catch(e:Exception){error=e.message?:"Could not save this rating"}finally{working=false}
                }
            }){Text("Save")}
        },dismissButton={
            TextButton(enabled=!working,onClick={
                if(!PersonalRating.isScore(current)){show=false;return@TextButton}
                working=true
                scope.launch{
                    try{withContext(Dispatchers.IO){NexusKnowledgeRatings.set(c,pin,PersonalRating.UNRATED,CancellationSignal())};current=PersonalRating.UNRATED;show=false}
                    catch(e:Exception){error=e.message?:"Could not clear rating"}finally{working=false}
                }
            }){Text(if(!PersonalRating.isScore(current))"Cancel" else "Clear rating")}
        })
}

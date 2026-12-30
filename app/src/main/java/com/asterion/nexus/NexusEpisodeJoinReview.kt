package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.util.AtomicFile
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Reuse the codec/remux journal that actually issued these Library bytes.
 * Do not derive a join position from the original unedited episode lengths. */
internal object NexusEpisodeJoinReview {
    data class Interval(val sha:String,val from:Long,val until:Long?,val start:Long,val end:Long,
                        val track:Int,val firstFrame:Long?,val lastFrame:Long?)
    data class Review(val output:NexusRegistry.Item,val clips:List<Interval>,
                      val originals:Map<String,NexusRegistry.Item?>,val encoded:Boolean,
                      val pins:Map<String,Pair<Long,String>> = emptyMap()) {
        val muted get()=clips.none{it.track>=0}
    }

    /** A historical SHA alone can identify a sole local copy. It cannot
     * select between multiple locations or grant a remote account read. */
    internal fun original(app:Context,registry:NexusRegistry,sha:String,pin:Pair<Long,String>?):NexusRegistry.Item? {
        if(pin!=null)return NexusSavedEpisodes.present(app,registry,sha,pin)
        val location=registry.retainedResultIndex().use{helper->
            helper.readableDatabase.rawQuery("SELECT min(id) FROM locations WHERE sha256=? GROUP BY sha256 HAVING count(*)=1",
                arrayOf(sha)).use{c->if(c.moveToFirst())c.getLong(0) else null}
        }?:return null
        return registry.findLocation(location,sha)?.takeIf{it.sourceKind!="cloud-verified" &&
            it.mime.startsWith("video/") && registry.localPresent(it)}
    }

    /** A worker or remux must still prove episode order. Only the history
     * of an exact, issued edit list can play cuts out of source order,
     * repeat a source or select different tracks for different cuts. */
    fun intervals(row:JSONObject,encoded:Boolean):List<Interval> =
        parseIntervals(row,encoded,savedEdit=false)

    internal fun savedEdit(row:JSONObject,id:String,origin:String):List<Interval>{
        require(row.getString("validation")=="track, duration and representative decode" &&
            NexusSavedEpisodes.editId(row)==id && NexusOriginalStore.sourceKey("video-edl-v2:"+id)==origin)
        return parseIntervals(row,encoded=true,savedEdit=true)
    }

    private fun parseIntervals(row:JSONObject,encoded:Boolean,savedEdit:Boolean):List<Interval>{
        val spans=ArrayList<Interval>()
        val duration:Long
        if(encoded) {
            val clips=row.getJSONArray("clips")
            val observed=if(savedEdit && clips.length()==1){
                // NexusVideoExport validates a single output, but there is
                // no join to decode. Never invent frame observations.
                require(!row.has("join_validation") && !row.has("reopened_intervals"))
                null
            }else{
                require(row.optString("join_validation")==NexusEpisodeJoinReadback.METHOD)
                row.getJSONArray("reopened_intervals").also{
                    require(clips.length()>=2 && it.length()==clips.length())
                }
            }
            duration=Math.multiplyExact(row.getLong("duration_ms"),1000L)
            require(duration in 1L..Int.MAX_VALUE*1000L)
            for(i in 0 until clips.length()){
                val clip=clips.getJSONObject(i)
                val frame=observed?.getJSONObject(i)
                val from=Math.multiplyExact(clip.getLong("start_ms"),1000L)
                val until=Math.multiplyExact(clip.getLong("end_ms"),1000L)
                val start=frame?.getLong("output_from_us")?:0L
                val end=frame?.getLong("output_until_us")?:duration
                val first=frame?.getLong("first_frame_us")
                val last=frame?.getLong("last_frame_us")
                require(from>=0 && until>from && start>=0 && end>start && until-from==end-start)
                if(frame!=null)require(first!=null && last!=null && first>=start && first<=last && last<end)
                val track=clip.getInt("audio_track")
                // A manual timeline can retain sound on one episode and
                // explicitly silence another. Global mute never permits audio.
                require(track>=-1 && (!row.getBoolean("mute") || track<0))
                spans.add(Interval(clip.getString("sha256"),from,until,start,end,track,first,last))
            }
        } else {
            require(row.optString("join_validation")=="exact-av-boundary-pts/1")
            duration=row.getLong("duration_us")
            val sources=row.getJSONArray("sources")
            require(sources.length()>=2)
            for(i in 0 until sources.length()){
                val source=sources.getJSONObject(i)
                val kept=source.getJSONArray("source_keep_ranges_us")
                require(kept.length() in 1..3)
                for(k in 0 until kept.length()){
                    val range=kept.getJSONObject(k)
                    val until=if(range.isNull("until_us"))null else range.getLong("until_us")
                    val start=range.getLong("output_from_us")
                    val end=range.getLong("output_until_us")
                    if(k==0)require(start==source.getLong("start_us"))
                    if(k==kept.length()-1)require(end==source.getLong("end_us"))
                    spans.add(Interval(source.getString("sha256"),range.getLong("from_us"),until,
                        start,end,source.getInt("audio_track"),null,null))
                }
            }
        }
        var previous=0L
        val visited=mutableSetOf<String>()
        var prior:Interval?=null
        for(span in spans) {
            require(NexusAssemblyRequest.HEX.matches(span.sha) && span.from>=0 && span.track>=-1 &&
                (span.until==null || span.until>span.from) && span.start==previous && span.end>span.start)
            if(!savedEdit){
                val last=prior
                if(last!=null && last.sha==span.sha){
                    require(last.until!=null && last.until<=span.from && last.track==span.track)
                }else require(visited.add(span.sha)){"A source reappears outside its ordered episode."}
                prior=span
            }
            previous=span.end
        }
        require(previous==duration)
        return spans
    }

    /** Remux journals retain playback order; transcode journals store
     * source pins in SHA order. Compare the relation, not array offsets. */
    fun requireLocations(row:JSONObject,ids:List<String>,locations:List<Long>,encoded:Boolean){
        val pins=row.optJSONArray("source_locations")
        if(locations.isEmpty()){
            require(pins==null || pins.length()==0)
            return
        }
        requireNotNull(pins)
        require(ids.size==locations.size && pins.length()==ids.size)
        val expected=ids.zip(locations).let{if(encoded)it.sortedBy{pair->pair.first} else it}
        expected.forEachIndexed{index,(sha,location)->
            val source=pins.getJSONObject(index)
            require(location>0 && source.getString("sha256")==sha && source.getLong("location")==location)
        }
    }

    fun read(app:Context,id:String,encoded:Boolean,issued:NexusRegistry.Item,order:NexusAssemblyRequest,
             locations:List<Long>,binding:String?):Review {
        val output=issued.sha256
        require(NexusAssemblyRequest.HEX.matches(id) && NexusAssemblyRequest.HEX.matches(output))
        val parent=File(app.filesDir,if(encoded)"nexus-video-projects" else "nexus-assemblies")
        val row=AtomicFile(File(parent,id+".json")).openRead().use {
            JSONObject(String(NexusEpisodeResources.readReceipt(it,"Episode join journal"),Charsets.UTF_8))
        }
        require(row.getString("state")=="INDEXED" && row.getString("title")==order.title)
        val spans=intervals(row,encoded)
        val ids=spans.map{it.sha}.distinct()
        require(ids.size==order.count && (order.ids.isEmpty() || order.ids==ids))
        // New jobs carry no roster in WorkData. Recover the exact location
        // sequence from the same verified renderer journal and validate it
        // against the hash-bound ordered source/output commitment. Legacy
        // jobs with explicit arrays still have to match those exact pins.
        val resolved=if(binding!=null&&locations.isEmpty()){
            val rows=row.getJSONArray("source_locations")
            require(rows.length()==ids.size)
            val bySha=linkedMapOf<String,Long>()
            for(i in 0 until rows.length()){
                val pin=rows.getJSONObject(i)
                require(bySha.put(pin.getString("sha256"),pin.getLong("location"))==null)
            }
            require(bySha.keys==ids.toSet())
            ids.map{bySha.getValue(it)}
        }else locations
        if(binding!=null) {
            require(order.locations.isEmpty() || order.locations==resolved)
            require(binding==NexusAssemblyAdmission.joinBinding(order.pin(),
                ids,resolved,output,id,encoded))
        } else {
            // Pre-location SHA manifests still identify their exact bytes.
            // Cloud names and counts alone never establish the resolved SHA.
            require(order.ids==ids && order.locations.isEmpty() && resolved.isEmpty())
        }
        requireLocations(row,ids,resolved,encoded)
        val identity=if(encoded)"video-edl-v2:"+id else {
            val value=NexusEpisodeAssembly.identity(order.title,ids,row.optJSONArray("source_locations"))
            require(row.getString("project_id")==id && NexusOriginalStore.sourceKey(value)==id)
            value
        }
        val registry=NexusRegistry(app)
        val item=requireNotNull(registry.findSourceIdentity(
            if(encoded)"nexus-video-edit" else "nexus-assembly","device",identity))
        val proof=NexusMediaOutputProof.read(row)
        require(item.locationId==issued.locationId && item.sha256==output && proof.sha256()==output &&
            proof.bytes()==item.length && item.length==issued.length)
        val pins=linkedMapOf<String,Pair<Long,String>>()
        if(resolved.isNotEmpty()){
            val all=row.getJSONArray("source_locations")
            for(i in ids.indices){
                val source=all.getJSONObject(i)
                val pin=source.getLong("location") to NexusCorpusProtocol.canonical(source)
                require(pins.put(source.getString("sha256"),pin)==null)
            }
            require(pins.keys==ids.toSet())
        }
        val originals=ids.associateWith{sha->original(app,registry,sha,pins[sha])}
        return Review(item,spans,originals,encoded,pins)
    }
}

private fun joinTime(micros:Long):String {
    val ms=micros/1000
    return String.format(Locale.ROOT,"%d:%02d:%02d.%03d",ms/3600000,ms/60000%60,ms/1000%60,ms%1000)
}

@Composable internal fun NexusEpisodeJoinPanel(id:String,encoded:Boolean,issued:NexusRegistry.Item,order:NexusAssemblyRequest,
        locations:List<Long>,binding:String?) {
    val activity=LocalContext.current as Activity
    val app=activity.applicationContext
    var result by remember(id,issued,order,locations,binding){mutableStateOf<NexusEpisodeJoinReview.Review?>(null)}
    var unavailable by remember(id,issued,order,locations,binding){mutableStateOf(false)}
    LaunchedEffect(id,issued,order,locations,binding) {
        try { result=runInterruptible(Dispatchers.IO){NexusEpisodeJoinReview.read(app,id,encoded,issued,order,locations,binding)} }
        catch(e:CancellationException){throw e}
        catch(_:Exception){unavailable=true}
    }
    val review=result
    if(review==null){
        if(unavailable)Text("Per-join timing isn’t available for this output. Inspect the video directly.",
            style=MaterialTheme.typography.bodySmall)
        return
    }
    NexusEpisodeJoinActions(review)
}

@Composable internal fun NexusEpisodeJoinActions(review:NexusEpisodeJoinReview.Review,
        recheck:(NexusRegistry.Item)->Unit={}) {
    var open by rememberSaveable(review.output.locationId,review.output.sha256){mutableStateOf(false)}
    var position by rememberSaveable(review.output.locationId,review.output.sha256){mutableIntStateOf(1)}
    val audio=when{
        review.muted->"No audio in this MP4"
        review.clips.any{it.track<0}->"One main audio track with silent sections"
        else->"One main audio track"
    }
    Text(audio+". Alternate tracks and subtitles stay with the originals.",style=MaterialTheme.typography.bodyMedium)
    val last=review.clips.lastIndex
    if(last==0){
        val cut=review.clips.single()
        val source=review.originals[cut.sha]
        var preview by remember(review){mutableStateOf<NexusJoinClip?>(null)}
        preview?.let{clip->NexusReviewJoinClip(review,clip,recheck){preview=null}}
        Text(source?.displayName?:"Original unavailable",style=MaterialTheme.typography.titleMedium)
        Text("Original selection · "+joinTime(cut.from)+" to "+joinTime(requireNotNull(cut.until)))
        Text("Compare the start and end without changing Continue or your play queue.",
            style=MaterialTheme.typography.bodySmall)
        TextButton(onClick={preview=NexusJoinClip.single(review,rendered=true)}){
            Text("Preview saved MP4")
        }
        TextButton(enabled=source!=null,onClick={preview=NexusJoinClip.single(review,rendered=false)}){
            Text("Preview original selection")
        }
        return
    }
    TextButton(onClick={open=true}){Text("Review joins · "+last)}
    if(!open)return
    val index=position.coerceIn(1,last)
    val before=review.clips[index-1];val after=review.clips[index]
    var preview by remember(review,index){mutableStateOf<NexusJoinClip?>(null)}
    preview?.let{clip->NexusReviewJoinClip(review,clip,recheck){preview=null}}
    AlertDialog(onDismissRequest={open=false},title={Text("Join "+index+" of "+last)},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(if(review.encoded)"Output interval edges decoded. Compare the edit with both originals."
                else "Output packet times checked. Compare the edit with both originals.")
            Text("MP4 · "+joinTime(after.start),style=MaterialTheme.typography.titleMedium)
            if(review.encoded)Text("Frame timestamps: "+joinTime(requireNotNull(before.lastFrame))+
                " → "+joinTime(requireNotNull(after.firstFrame)),style=MaterialTheme.typography.bodySmall)
            Text("Preview up to four seconds on each side without changing Continue or your play queue.",
                style=MaterialTheme.typography.bodySmall)
            Button(onClick={preview=NexusJoinClip.output(review,before,after)}){
                Text("Preview across this join")
            }
            val left=review.originals[before.sha]
            val right=review.originals[after.sha]
            Text("Before · "+(left?.displayName?:"Original unavailable"))
            TextButton(enabled=left!=null,onClick={preview=NexusJoinClip.outgoing(requireNotNull(left),before)}){
                Text("Check outgoing original")
            }
            Text("After · "+(right?.displayName?:"Original unavailable"))
            TextButton(enabled=right!=null,onClick={preview=NexusJoinClip.incoming(requireNotNull(right),after)}){
                Text("Check incoming original · "+joinTime(after.from))
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                verticalAlignment=Alignment.CenterVertically) {
                TextButton(enabled=index>1,onClick={position=index-1}) { Text("Previous") }
                TextButton(enabled=index<last,onClick={position=index+1}) { Text("Next") }
            }
        }
    },confirmButton={TextButton(onClick={open=false}){Text("Close")}})
}

package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Optional fresh initialization from an accepted compatible numerical donor.
 * Ordinary Train may choose an exactly same-width donor unless the owner
 * chooses independence. Explicit selection may choose a different width.
 * No runtime dependency is installed; signed target requests fix continuation. */
internal object NexusTextFoundationEnrollment {
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-text-foundation-approval",Context.MODE_PRIVATE)
    private fun copy(q:JSONObject)=NexusCorpusProtocol.copy(q)
    fun pending(c:Context,target:String):JSONObject?=prefs(c).getString(target,null)?.let(::JSONObject)
    fun pendingFor(c:Context,target:String,job:String):JSONObject?=pending(c,target)?.takeIf{!it.has("targetJob")||it.getString("targetJob")==job}
    private fun untouched(c:Context,target:String):Boolean=NexusIntegratedExecutables.acquisition(c,target)==null&&!NexusIntegratedExecutables.hasRetainedState(c,target)&&
        (target!="E07"||!NexusArtworkPartitions.hasWritingFoundation(c))
    fun available(c:Context,target:String,s:CancellationSignal):JSONObject?{
        if(target !in setOf("E07","E09")||!untouched(c,target))return null
        if(target=="E09"&&NexusSelfTraining.status(c,target)!=null)return null
        val donor=NexusCreatorTraining.textFoundationCandidate(c,target,s)?:return null
        val width=donor.getInt("width");val maximum=NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir);val working=NexusResidentBudget.capacity(c)
        if(target=="E07"){
            val graph=writing(width);if(graph.storageEstimate>maximum||graph.minimumWorkingEstimate>working)return null
        }else{val graph=creator(width,maximum,working);if(graph.storageEstimate>maximum||graph.minimumWorkingEstimate>working)return null}
        return donor
    }
    @Synchronized fun approve(c:Context,target:String,candidate:JSONObject,s:CancellationSignal){
        val actual=checkNotNull(available(c,target,s)){"A compatible fresh acquisition is no longer available."}
        require(NexusCorpusProtocol.same(candidate,actual)){"Selected foundation changed."}
        require(pending(c,target)?.has("targetJob")!=true){"A target journal is already reserved; keep the original selection."}
        check(prefs(c).edit().putString(target,copy(actual).toString()).remove("independent-$target").commit())
    }
    @Synchronized fun clear(c:Context,target:String){
        // Removing the prospective selection cannot rewrite an enrolled
        // signed job, whose exact donor remains in its signed request.
        check(prefs(c).edit().remove(target).putBoolean("independent-$target",true).commit())
    }
    fun automaticAllowed(c:Context,target:String):Boolean=target in setOf("E07","E09")&&untouched(c,target)&&
        pending(c,target)==null&&!prefs(c).getBoolean("independent-$target",false)
    @Synchronized fun enableAutomatic(c:Context,target:String){
        require(target in setOf("E07","E09")&&pending(c,target)==null&&untouched(c,target))
        check(prefs(c).edit().remove("independent-$target").commit())
    }
    @Synchronized fun claim(c:Context,target:String,job:String):JSONObject?{
        val selected=pendingFor(c,target,job)?:return null
        if(!untouched(c,target))error("The target already has acquired state; do not replace it with a new foundation.")
        return selected
    }
    @Synchronized fun reserve(c:Context,target:String,job:String,selected:JSONObject){
        val current=checkNotNull(pendingFor(c,target,job)){"The optional foundation authorization was withdrawn."}
        require(NexusCorpusProtocol.same(current,selected)){"The selected foundation changed before enrollment."}
        if(!current.has("targetJob")){current.put("targetJob",job);check(prefs(c).edit().putString(target,current.toString()).commit())}
    }
    fun visiblePending(c:Context,target:String):JSONObject?=pending(c,target)?.takeIf{untouched(c,target)}
    fun writing(width:Int)=when(width){512->NexusWritingGraphProfiles.FRONTIER;768->NexusWritingGraphProfiles.DEEP_LITERARY;1024->NexusWritingGraphProfiles.SPECIALIST_LITERARY;else->error("Unknown compatible Writing foundation")}
    fun creator(width:Int)=when(width){512->NexusCreatorIntake.Graph.LARGE_CONSTRUCTION;768->NexusCreatorIntake.Graph.FRONTIER;1024->NexusCreatorIntake.Graph.DEEP_CONSTRUCTION;else->error("Unknown compatible Creator foundation")}
    private fun creator(width:Int,maximum:Long,working:Long):NexusCreatorIntake.Graph{
        if(width==1024)for(candidate in listOf(NexusCreatorIntake.Graph.STUDIO_CONSTRUCTION,NexusCreatorIntake.Graph.SPECIALIST_FOUNDATION))
            if(candidate.storageEstimate<=maximum&&candidate.minimumWorkingEstimate<=working)return candidate
        return creator(width)
    }
    fun writing(c:Context,maximum:Long):NexusWritingGraphProfiles?{
        val choice=pending(c,"E07")?:return null
        if(!untouched(c,"E07"))return null
        val width=choice.getInt("width")
        val studio=NexusWritingGraphProfiles.STUDIO_LITERARY
        val graph=if(width==1024&&studio.storageEstimate<=maximum&&studio.minimumWorkingEstimate<=NexusResidentBudget.capacity(c))studio else writing(width)
        require(graph.storageEstimate<=maximum&&graph.minimumWorkingEstimate<=NexusResidentBudget.capacity(c)){"The optional shared foundation requires a larger actual device grant; independent Training is still available."}
        return graph
    }
    fun creator(c:Context,maximum:Long):NexusCreatorIntake.Graph?{
        val choice=pending(c,"E09")?:return null
        if(!untouched(c,"E09"))return null
        val graph=creator(choice.getInt("width"),maximum,NexusResidentBudget.capacity(c))
        require(graph.storageEstimate<=maximum&&graph.minimumWorkingEstimate<=NexusResidentBudget.capacity(c)){"The optional shared foundation requires a larger actual device grant; independent Training is still available."}
        return graph
    }
    fun validate(request:JSONObject):Boolean{
        val auth=request.getJSONObject("authority");val source=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val marker=auth.optJSONObject("textFoundationTransfer");if(marker==null){require(!source.has("textFoundationInitialization"));return false}
        require(NexusCorpusProtocol.same(marker,source.getJSONObject("textFoundationInitialization"))&&marker.keys().asSequence().toSet()==setOf("schema","sourceProfile","targetProfile","job","requestSha256","checkpointSha256"))
        require(marker.getString("schema")=="asterion.owner-text-foundation-grant/1"&&marker.getString("targetProfile")==request.getString("profile")&&
            setOf(marker.getString("sourceProfile"),marker.getString("targetProfile"))==setOf("E07","E09")&&marker.getString("job")!=request.getString("job")&&
            !auth.has("adapterFocus")&&!auth.has("refinementFocus"))
        NexusGenesisInput.hash(marker.getString("requestSha256"));NexusGenesisInput.hash(marker.getString("checkpointSha256"))
        return true
    }
    fun verify(request:JSONObject,row:JSONObject){
        if(!validate(request))return
        val chosen=request.getJSONObject("authority").getJSONObject("textFoundationTransfer")
        val inherited=row.getJSONObject("refinementBase");val migration=inherited.getJSONObject("capacityMigration")
        require(migration.getString("schema")=="asterion.text-foundation-transfer/1"&&NexusCorpusProtocol.same(migration.getJSONObject("source"),chosen)&&
            inherited.getString("requestSha256")==chosen.getString("requestSha256")&&inherited.getString("checkpointSha256")==chosen.getString("checkpointSha256")&&
            inherited.getString("optimizerRestart")=="cross-profile-foundation-new-moments/1"&&migration.getString("targetOptimizer")=="fresh-target-moments/1"&&
            migration.getJSONArray("transferred").length()==33&&!migration.getBoolean("dependencyInstalled")&&!migration.getBoolean("qualityEvaluated"))
        val lineage=inherited.getJSONObject("parameters");val transferred=migration.getJSONArray("transferred")
        for(i in 0 until transferred.length()){
            val origin=lineage.getJSONObject(transferred.getString(i));require(origin.getLong("priorUpdates")>0&&origin.getLong("step")==0L&&origin.getJSONObject("acquisition").getLong("updates")==0L)
        }
    }
}

/** A single optional advanced control, visible only with a compatible
 * completed donor and a truly fresh full target. Nothing starts on tap. */
@Composable internal fun NexusTextFoundationChoice(profile:String){
    if(profile !in setOf("E07","E09"))return
    val c=LocalContext.current.applicationContext
    var refresh by remember(profile){mutableIntStateOf(0)};var show by remember{mutableStateOf(false)};var error by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf(false)}
    var intent by remember{mutableStateOf<Int?>(null)}
    val state by produceState<Triple<JSONObject?,JSONObject?,Boolean>>(Triple(null,null,false),profile,refresh){value=withContext(Dispatchers.IO){
        Triple(runCatching{NexusTextFoundationEnrollment.available(c,profile,CancellationSignal())}.getOrNull(),
            runCatching{NexusTextFoundationEnrollment.visiblePending(c,profile)}.getOrNull(),
            runCatching{NexusTextFoundationEnrollment.automaticAllowed(c,profile)}.getOrDefault(false))
    }}
    val candidate=state.first;val selected=state.second;val automatic=state.third
    LaunchedEffect(intent){val action=intent?:return@LaunchedEffect;busy=true;try{
        withContext(Dispatchers.IO){when(action){
            0->NexusTextFoundationEnrollment.clear(c,profile)
            2->NexusTextFoundationEnrollment.enableAutomatic(c,profile)
            else->NexusTextFoundationEnrollment.approve(c,profile,checkNotNull(candidate),CancellationSignal())
        }}
        refresh++;error="";show=false
    }catch(e:Exception){error=e.message?:"Foundation selection unavailable"}finally{busy=false;intent=null}}
    if(candidate!=null||selected!=null){
        if(selected!=null){Text(if(selected.has("targetJob"))"Shared foundation reserved for this full training." else "Shared foundation selected for the next fresh full training.",style=MaterialTheme.typography.bodySmall)
            TextButton(enabled=!busy,onClick={intent=0}){Text(if(selected.has("targetJob"))"Clear future choice (signed training unchanged)" else "Start independently instead")}
        }else if(candidate!=null){
            if(automatic){
                Text("Fresh Training can reuse an exactly compatible accepted text foundation without changing architecture size.",style=MaterialTheme.typography.bodySmall)
                TextButton(enabled=!busy,onClick={intent=0}){Text("Start independently instead")}
            }else TextButton(enabled=!busy,onClick={intent=2}){Text("Allow automatic compatible foundation reuse")}
            TextButton(enabled=!busy,onClick={show=true}){Text("Choose this exact foundation")}
        }
    }
    if(show&&candidate!=null)AlertDialog(onDismissRequest={if(!busy)show=false},title={Text("Reuse the learned text foundation?")},
        text={Text("Reuse the compatible ${candidate!!.getInt("width")}-wide learned representation from your existing ${if(profile=="E07")"Creator" else "Writer"}. Only 33 numerical tensors transfer. This does not copy documents, link the applications or replace the new executable’s own learning. Its optimizer starts fresh. This is the next fresh full training only.")},
        confirmButton={TextButton(enabled=!busy,onClick={intent=1}){Text("Use this foundation")}},dismissButton={TextButton(enabled=!busy,onClick={show=false}){Text("Cancel")}})
    if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
}

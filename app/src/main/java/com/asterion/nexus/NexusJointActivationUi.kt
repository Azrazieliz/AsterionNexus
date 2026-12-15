package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The approval goes into the same prospective suite the learning request
 * signs. No editable manifest, signer path or evaluator JSON is exposed. */
@Composable
internal fun NexusJointActivationUi(profile:String,spec:JSONObject,idle:Boolean,
                                  persist:((CancellationSignal)->JSONObject)->Unit){
    if(profile=="E09"){NexusCompositionControlUi(spec,idle,persist);return}
    val c=LocalContext.current.applicationContext
    val binding=spec.optJSONObject("jointKnowledge")
    fun pins(side:String):Map<String,String>{
        val vector=binding?.optJSONObject(side)?:return emptyMap()
        return vector.keys().asSequence().associateWith{vector.getString(it)}
    }
    val original=pins("before")
    val proposed=pins("after")
    var show by remember(profile,spec){mutableStateOf(false)}
    val flexible=NexusJointActivation.changesAllowed(profile)
    if(original.isNotEmpty()||proposed.isNotEmpty()){
        Text("Default Knowledge if independently qualified",style=MaterialTheme.typography.titleSmall)
        for(role in (original.keys+proposed.keys).sorted()){
            Text(role.substringBefore(':')+" · "+(original[role]?.take(12)?:"absent")+" → "+(proposed[role]?.take(12)?:"absent"))
        }
        Text("Applies to compatible direct production forms only. The Library and other tools keep their own editions.")
    }
    if(profile=="E08"&&original.isEmpty()&&proposed.isEmpty()){
        Text("No Character roster selected. For production review, use Spatial cases: one subject, groups and empty frames.")
    }
    if(spec.optBoolean("automatic"))return
    TextButton(enabled=idle,onClick={show=!show}){Text(if(show)"Close Knowledge selection" else "Bind Knowledge to this comparison")}
    if(!show)return
    var candidates by remember(spec){mutableStateOf<List<JSONObject>?>(null)}
    var error by remember(spec){mutableStateOf("")}
    var before by remember(spec){mutableStateOf(original)}
    var after by remember(spec){mutableStateOf(proposed)}
    var page by remember(spec){mutableIntStateOf(0)}
    LaunchedEffect(profile,spec){
        try{
            val (available,active)=withContext(Dispatchers.IO){
                val installed=if(flexible){
                    val current=checkNotNull(NexusIntegratedExecutables.current(c,profile,android.os.CancellationSignal())).binding
                    require(current.sha==spec.getString("baseline"))
                    NexusIntegratedExecutables.productionKnowledge(c,current)?:JSONObject()
                }else null
                NexusJointActivation.proposals(c,profile) to installed
            }
            if(active!=null)before=active.keys().asSequence().associateWith{active.getString(it)}
            candidates=available
        }
        catch(cancel:CancellationException){throw cancel}
        catch(e:Exception){error=e.message?:"Retained Knowledge is unavailable"}
    }
    if(profile=="E08")Text("For appearance review, keep every current Character and select at least two distinct Characters. Leave taxonomy unchanged. With no roster on either side, review spatial evidence only.")
    if(flexible)Text("The previous producer keeps its actual defaults. Adding or removing a file compares both producers with and without that file. Changes are qualified as one set.")
    else Text("Choose the exact revisions to compare. The baseline uses the existing binding or the selected Library edition. The new edition must be independently measured with this producer and its embedded interpreter. A local probe alone cannot authorize it.")
    if(error.isNotEmpty())Text(error)
    val rows=candidates
    if(rows!=null){
        val heads=rows.filter{it.optBoolean("selected")}.associate{NexusJointActivation.key(it) to it.getString("sha256")}
        if(rows.isEmpty())Text("No compatible Knowledge yet.")
        if(page>0)TextButton(onClick={page--}){Text("Previous editions")}
        for(row in rows.drop(page*8).take(8)){
            val role=NexusJointActivation.key(row)
            val sha=row.getString("sha256")
            val baseline=original[role]?:heads[role]
            val chosen=after[role]==sha
            TextButton(enabled=idle&&(flexible||baseline!=null),onClick={
                if(flexible)after=if(chosen)after-role else after+(role to sha)
                else if(chosen){before=before-role;after=after-role}
                else{before=before+(role to checkNotNull(baseline));after=after+(role to sha)}
            }){Text((if(chosen)"Remove · " else "Use · ")+NexusVisualKnowledge.label(row)+" · "+sha.take(12))}
        }
        if((page+1)*8<rows.size)TextButton(onClick={page++}){Text("More editions")}
        if(after.isNotEmpty())TextButton(enabled=idle,onClick={if(!flexible)before=emptyMap();after=emptyMap()}){Text("Clear proposed defaults")}
        if(before!=original||after!=proposed)Text("Unsaved selections are not included when freezing cases.")
        OutlinedButton(enabled=idle&&(before!=original||after!=proposed),onClick={
            val old=JSONObject(before);val next=JSONObject(after)
            persist{signal->NexusJointActivation.propose(c,profile,spec,old,next,signal)}
        }){Text("Save selection before freezing")}
    }
}

@Composable
private fun NexusCompositionControlUi(spec:JSONObject,idle:Boolean,persist:((CancellationSignal)->JSONObject)->Unit){
    val c=LocalContext.current.applicationContext
    val marker=spec.optJSONObject(NexusCreatorReview.FIELD)
    var show by remember(spec){mutableStateOf(false)}
    var error by remember(spec){mutableStateOf("")}
    var consumer by remember(spec){mutableStateOf<NexusPrivateReviewSource.Binding?>(null)}
    var rows by remember(spec){mutableStateOf<List<JSONObject>?>(null)}
    var selected by remember(spec){mutableStateOf<JSONObject?>(null)}
    var page by remember(spec){mutableIntStateOf(0)}
    Text("Private Composition review",style=MaterialTheme.typography.titleSmall)
    if(marker!=null){
        Text("Illustration "+marker.getJSONObject("consumer").getString("sha256").take(12)+
            " · competing Composition "+marker.getJSONObject("competing").getString("sha256").take(12))
        Text("Both editions use the same Illustration file with no rule, the competing rule and the newly issued rule. No test file enters your Library.")
    }
    if(spec.optBoolean("automatic"))return
    TextButton(enabled=idle,onClick={show=!show}){Text(if(show)"Close controls" else "Choose Illustration and a competing Composition")}
    if(!show)return
    LaunchedEffect(spec){
        val signal=CancellationSignal()
        try{
            val (fixed,available)=withContext(Dispatchers.IO){
                NexusCreatorReview.current(c,signal) to NexusKnowledgeFiles.history(c).filter{
                    it.optString("profile")=="K03"&&it.optBoolean("visual")
                }
            }
            consumer=fixed;rows=available
        }catch(cancel:CancellationException){throw cancel}
        catch(problem:Exception){error=problem.message?:"Could not open the retained comparisons."}
        finally{signal.cancel()}
    }
    if(error.isNotEmpty())Text(error)
    if(marker!=null)TextButton(enabled=idle,onClick={persist{NexusCreatorReview.propose(c,spec,null,null,it)}}){Text("Remove private issuance permission")}
    val fixed=consumer?:return
    Text("Keep Illustration "+fixed.sha.take(12)+" and its interpreter fixed throughout. Choose an independent rule whose sources do not overlap your new checks.")
    val available=rows?:return
    if(available.isEmpty())Text("Retain an independent Composition in File Creator first.")
    if(page>0)TextButton(onClick={page--}){Text("Previous")}
    for(row in available.drop(8*page).take(8)){
        TextButton(enabled=idle,onClick={selected=row}){
            Text((if(selected===row)"Selected: " else "")+NexusVisualKnowledge.label(row)+" · "+row.getString("sha256").take(12))
        }
    }
    if((page+1)*8<available.size)TextButton(onClick={page++}){Text("More")}
    Text("Each arm makes a real signed Composition in private evaluator storage, reopens it and compares Illustration outputs. Nothing is published or used for learning. Only ordinary first-edition studies are covered, not arbitrary Knowledge or artistic quality.")
    val rival=selected
    OutlinedButton(enabled=idle&&rival!=null,onClick={persist{NexusCreatorReview.propose(c,spec,fixed,checkNotNull(rival),it)}}){
        Text("Approve private issuance and these controls before learning")
    }
}

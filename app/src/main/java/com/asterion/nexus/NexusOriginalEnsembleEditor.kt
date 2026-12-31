package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

/** One original brief, one run. No saved directions or manual mixing. */
@Composable internal fun NexusOriginalEnsembleEditor(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,onListen:((NexusRegistry.Item)->Unit)?=null,onClose:()->Unit){
    val scope=rememberCoroutineScope()
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    var brief by remember{mutableStateOf("")}
    var roles by remember{mutableStateOf("")}
    var lyrics by remember{mutableStateOf("")}
    var vocalArtist by remember{mutableStateOf(false)}
    var tempo by remember{mutableStateOf("120")}
    var beats by remember{mutableStateOf("4")}
    var bars by remember{mutableStateOf("8")}
    var seed by remember{mutableStateOf("1")}
    var artists by remember{mutableStateOf(emptyList<JSONObject>())}
    var artist by remember{mutableStateOf<String?>(null)}
    var influences by remember{mutableStateOf<List<String>>(emptyList())}
    var choose by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf("")}
    var saved by remember{mutableStateOf<NexusLayeredSound.Result?>(null)}
    val current by rememberUpdatedState(active)
    DisposableEffect(Unit){onDispose{current?.cancel()}}
    LaunchedEffect(pin,project){
        try{
            val data=withContext(Dispatchers.IO){
                NexusOriginalEnsemble.resume(c,pin,project) to NexusVisualKnowledge.list(c,"E05").filter{
                    it.optString("project").let{v->v.isBlank()||v==project}
                }
            }
            artists=data.second
            data.first?.let{plan->brief=plan.brief;roles=plan.roles.joinToString("\n");tempo=plan.bpm.toString()
                beats=plan.beats.toString();bars=plan.bars.toString();seed=plan.seed;artist=plan.artistSha;lyrics=plan.lyrics.orEmpty();vocalArtist=plan.vocalArtist;influences=plan.additionalArtistShas}
        }catch(e:CancellationException){throw e}catch(e:Exception){status=e.message?:"Could not reopen previous ensemble direction."}
    }
    TextButton(enabled=active==null,onClick=onClose){Text("‹  Creation")}
    Text(if(lyrics.isBlank())"Create original ensemble" else "Create original song",style=MaterialTheme.typography.headlineSmall)
    Text("Describe the complete piece. Sound develops the arrangement and performance on one clock, retaining private working material and the finished recording. You can optionally name your desired instruments or roles.")
    OutlinedTextField(brief,{brief=it},enabled=active==null,modifier=Modifier.fillMaxWidth(),minLines=3,label={Text("Original brief")})
    OutlinedTextField(lyrics,{lyrics=it;if(it.isBlank())vocalArtist=false},enabled=active==null,modifier=Modifier.fillMaxWidth(),minLines=3,
        label={Text("Original lyrics (optional)")},placeholder={Text("Leave empty for instrumental creation")})
    if(lyrics.isNotBlank())Text("Voice plans and sings your original lyrics; Sound builds backing parts on the performed phrase and rest clock.")
    OutlinedTextField(roles,{roles=it},enabled=active==null,modifier=Modifier.fillMaxWidth(),minLines=2,
        label={Text("Arrangement roles (one per line)")},placeholder={Text("Optional for a song; otherwise describe the parts of this arrangement")})
    if(lyrics.isBlank())Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        OutlinedTextField(tempo,{tempo=it},modifier=Modifier.weight(1f),enabled=active==null,label={Text("BPM")})
        OutlinedTextField(beats,{beats=it},modifier=Modifier.weight(1f),enabled=active==null,label={Text("Beats")})
        OutlinedTextField(bars,{bars=it},modifier=Modifier.weight(1f),enabled=active==null,label={Text("Bars")})
    }
    OutlinedTextField(seed,{seed=it},enabled=active==null,label={Text("Seed")})
    OutlinedButton(enabled=active==null,onClick={choose=true}){Text(artist?.let{sha->artists.singleOrNull{it.optString("sha256")==sha}?.let(NexusVisualKnowledge::label)?:"Choose replacement Artist"}?:"Independent Sound Knowledge")}
    if(influences.isNotEmpty())Text("Additional acoustic influences: "+influences.size)
    if(choose)AlertDialog(onDismissRequest={choose=false},title={Text("Artist influences")},text={
        Column{
            TextButton(onClick={artist=null;influences=emptyList();vocalArtist=false}){Text("Independent")}
            for(row in artists){
                val sha=row.getString("sha256")
                val selected=artist==sha||sha in influences
                val compatible=NexusArtistReferenceDynamics.accepts(row)||row.optBoolean("artistAcquiredDescriptions")
                Row{
                    Checkbox(selected,{checked->
                        if(checked){if(artist==null)artist=sha else if(sha!=artist&&compatible)influences=influences+sha}
                        else if(artist==sha){artist=influences.firstOrNull();influences=influences.drop(1);vocalArtist=false}
                        else influences=influences-sha
                    },enabled=selected||artist==null||compatible)
                    Text(NexusVisualKnowledge.label(row))
                }
            }
        }
    },confirmButton={TextButton(onClick={choose=false}){Text("Close")}})
    val selectedVocal=artists.singleOrNull{it.optString("sha256")==artist&&NexusVoiceArtists.accepts(it,project)}
    if(lyrics.isNotBlank()&&(selectedVocal!=null||vocalArtist))Row{
        Checkbox(vocalArtist,{vocalArtist=it},enabled=active==null)
        Text(if(selectedVocal!=null)"Use the selected Artist’s authorized compatible voice package"
            else "Selected voice package unavailable. Choose it again or explicitly select independent voice.")
    }
    val parts=roles.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        .ifEmpty{if(lyrics.isNotBlank())listOf("Develop the accompaniment from the authored brief and performed vocal clock")else emptyList()}
    if(lyrics.isBlank()&&parts.size<2)Text("For one automatically developed instrumental work, return to Create sound; this page is also available for custom arrangement roles and complete songs.")
    val plan=runCatching{NexusOriginalEnsemble.Plan(brief,parts,tempo.toInt(),beats.toInt(),bars.toInt(),seed,artist,lyrics=lyrics.takeIf{it.isNotBlank()},vocalArtist=lyrics.isNotBlank()&&vocalArtist,additionalArtistShas=influences)}.getOrNull()
    if(active==null)Button(enabled=plan!=null&&(artist==null||artists.any{it.optString("sha256")==artist})&&influences.all{sha->artists.any{it.optString("sha256")==sha}}&&(!vocalArtist||selectedVocal!=null),onClick={
        val proposal=checkNotNull(plan);val signal=CancellationSignal();active=signal;saved=null
        scope.launch{
            try{
                saved=withContext(Dispatchers.IO){NexusOriginalEnsemble.run(c,pin,project,proposal,signal,verifyOriginalMaster=true){message->
                    scope.launch(Dispatchers.Main){if(active===signal)status=message}
                }}
                status="Finished original recording retained in Gallery."
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){status=if(signal.isCanceled)"Stopped. Use the same direction to resume." else e.message?:"Ensemble rendering incomplete."}
            finally{if(active===signal)active=null}
        }
    }){Text(if(lyrics.isBlank())"Create / resume ensemble" else "Create / resume song")}
    else TextButton(onClick={active?.cancel()}){Text("Stop")}
    if(status.isNotBlank())Text(status)
    saved?.let{result->onListen?.let{listen->Button(onClick={listen(result.mix.item)}){Text("Listen to finished recording")}}}
}

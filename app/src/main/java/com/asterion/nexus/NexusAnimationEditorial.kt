package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** A private owner's opinion of the delivered take, distinct from a model
 * benchmark, qualification, editing authority or Control export grant. */
internal object NexusAnimationEditorial{
    private const val SCHEMA="nexus.e04-editorial/1"
    private val p=NexusCorpusProtocol
    private val mutex=Any()
    data class View(val shot:Int,val frames:Int,val displayed:Int,val apng:String,val timedSound:Boolean)
    data class Cut(val id:String,val frames:Int)
    data class Take(val file:NexusIntegratedResults.Saved,val cuts:List<Cut>,val scope:String,val sound:Boolean)
    data class Status(val decisions:Map<Int,View>,val accepted:Boolean)
    enum class Action{ACCEPT_CUT,REOPEN_CUT,ACCEPT_TAKE,WITHDRAW_TAKE}

    fun open(c:Context,pin:NexusPrivateReviewSource.Binding,plan:String,claimed:NexusIntegratedResults.Saved,
             signal:CancellationSignal,verifyMedia:Boolean=true,expected:NexusDirectorResultOpen.Selection?=null):Take{
        val saved=NexusIntegratedResults.sequence(c,pin,plan)
        require(saved.saved==claimed)
        expected?.requireExact(saved)
        if(verifyMedia)NexusIntegratedResults.verify(saved.file,claimed,signal)
        val movie=if(saved.take.cues.isEmpty())"" else {
            if(verifyMedia)NexusAnimationMovie.verified(NexusAnimationTakes.base(c,pin),saved,signal)
            saved.record.getJSONObject("movie").getString("sha256").also{require(p.sha.matches(it))}
        }
        val shots=saved.take.shots.map{Cut(it.id,it.frames)}
        val scope=p.digest(JSONObject().put("plan",plan).put("producer",pin.sha).put("revision",pin.revision)
            .put("namespace",pin.namespace).put("apngSha256",claimed.sha).put("movieSha256",movie)
            .put("clock",saved.take.fps).put("cuts",JSONArray(shots.map{listOf(it.id,it.frames)})))
        signal.throwIfCanceled()
        return Take(claimed,shots,scope,movie.isNotEmpty())
    }

    private fun authority(c:Context,take:Take):File=File(c.noBackupFilesDir.canonicalFile,"nexus-e04-editorial").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }.let{root->File(root,take.scope+".signed").also{require(it.canonicalFile==it)}}

    private fun View.matches(take:Take,index:Int)=
        shot==index&&take.cuts.getOrNull(index)?.frames==frames&&displayed in 1..frames&&
            apng==take.file.sha&&timedSound==take.sound

    private fun state(row:JSONObject,take:Take):Status{
        require(row.getString("schema")==SCHEMA&&row.getString("scope")==take.scope)
        val choices=row.getJSONObject("cuts")
        val decisions=choices.keys().asSequence().associate{key->
            val index=checkNotNull(key.toIntOrNull())
            val choice=choices.getJSONObject(key)
            val view=View(index,choice.getInt("frames"),choice.getInt("displayed"),take.file.sha,choice.getBoolean("timedSound"))
            require(key==index.toString()&&view.matches(take,index)&&choice.getString("shot")==take.cuts[index].id)
            index to view
        }
        val accepted=row.getBoolean("accepted")
        require(!accepted||decisions.size==take.cuts.size)
        return Status(decisions,accepted)
    }

    fun status(c:Context,take:Take):Status=synchronized(mutex){
        NexusPhoneReview.load(AtomicFile(authority(c,take)))?.let{state(it,take)}?:Status(emptyMap(),false)
    }

    internal fun transition(take:Take,prior:Status,index:Int,view:View?,action:Action):Status{
        require(index in take.cuts.indices&&prior.decisions.all{(shot,past)->past.matches(take,shot)})
        return when(action){
            Action.ACCEPT_CUT->{
                require(view!=null&&view.matches(take,index)){"Play this exact saved shot before accepting it."}
                if(prior.decisions[index]==view)prior else Status(prior.decisions+(index to view),false)
            }
            Action.REOPEN_CUT->Status(prior.decisions-index,false)
            Action.ACCEPT_TAKE->{
                require(prior.decisions.size==take.cuts.size){"Review every saved cut before accepting this take."}
                prior.copy(accepted=true)
            }
            Action.WITHDRAW_TAKE->prior.copy(accepted=false)
        }
    }

    fun save(c:Context,pin:NexusPrivateReviewSource.Binding,plan:String,take:Take,index:Int,view:View?,
             action:Action,signal:CancellationSignal):Status{
        // Playback already verified the exact APNG and associated MOV for
        // this shot. Reopen its metadata and only rehash all media when
        // committing a whole-take decision.
        require(open(c,pin,plan,take.file,signal,verifyMedia=action==Action.ACCEPT_TAKE)==take){
            "The verified take no longer matches this review."
        }
        return synchronized(mutex){
            val path=authority(c,take)
            val lock=File(path.parentFile,path.name+".lock").also{require(it.canonicalFile==it)}
            RandomAccessFile(lock,"rw").use{file->
                checkNotNull(file.channel.tryLock()){"Another review of this take is saving."}.use{
                    val target=AtomicFile(path)
                    val previous=NexusPhoneReview.load(target)
                    val prior=previous?.let{state(it,take)}?:Status(emptyMap(),false)
                    val next=transition(take,prior,index,view,action)
                    val decisions=JSONObject().apply{for((shot,seen) in next.decisions.toSortedMap())
                        put(shot.toString(),JSONObject().put("shot",take.cuts[shot].id).put("frames",seen.frames)
                            .put("displayed",seen.displayed).put("timedSound",seen.timedSound))
                    }
                    val row=JSONObject().put("schema",SCHEMA).put("scope",take.scope)
                        .put("cuts",decisions).put("accepted",next.accepted)
                        .put("generation",Math.addExact(previous?.getLong("generation")?:0L,1))
                    require(state(row,take)==next)
                    signal.throwIfCanceled()
                    NexusPhoneReview.save(target,row)
                    require(p.same(row,checkNotNull(NexusPhoneReview.load(target))))
                    next
                }
            }
        }
    }
}

@Composable internal fun NexusAnimationEditorialPanel(pin:NexusPrivateReviewSource.Binding,plan:String,selection:NexusDirectorResultOpen.Selection){
    val artifact=selection.saved
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val signal=remember(pin,plan,selection){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    var take by remember(signal){mutableStateOf<NexusAnimationEditorial.Take?>(null)}
    var status by remember(signal){mutableStateOf<NexusAnimationEditorial.Status?>(null)}
    var cut by remember(signal){mutableIntStateOf(0)}
    var view by remember(signal,cut){mutableStateOf<NexusAnimationEditorial.View?>(null)}
    var problem by remember(signal){mutableStateOf("")}
    var busy by remember(signal){mutableStateOf(false)}
    LaunchedEffect(signal){
        try{
            val opened=readResultWindow{NexusAnimationEditorial.open(context,pin,plan,artifact,signal,expected=selection)}
            status=readResultWindow{NexusAnimationEditorial.status(context,opened)}
            take=opened
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){problem="The exact saved take could not be verified."}
    }
    val current=take
    val decisions=status
    fun apply(action:NexusAnimationEditorial.Action){
        if(current==null||decisions==null||busy)return
        val index=cut
        val reviewed=view
        busy=true;problem=""
        scope.launch{
            try{status=readResultWindow{NexusAnimationEditorial.save(context,pin,plan,current,index,reviewed,action,signal)}}
            catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){problem=e.message?.take(160)?:"Could not save this cut review."}
            finally{busy=false}
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
        if(current!=null&&decisions!=null){
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TextButton(enabled=!busy&&cut>0,onClick={cut--}){Text("Previous cut")}
                Text("Cut ${cut+1} / ${current.cuts.size}",style=MaterialTheme.typography.titleSmall)
                TextButton(enabled=!busy&&cut+1<current.cuts.size,onClick={cut++}){Text("Next cut")}
            }
            key(cut){
                AnimationPlayback(pin,plan,cut,!busy,expectedSaved=artifact,expectedSelection=selection,onVerifiedShot={proof->if(proof.shot==cut)view=proof})
            }
            view?.let{seen->Text("Displayed ${seen.displayed} of ${seen.frames} checked frames.",
                style=MaterialTheme.typography.bodySmall)}
            Text(if(decisions.accepted)"Privately accepted by you" else
                "${decisions.decisions.size} of ${current.cuts.size} cuts accepted · Draft",
                style=MaterialTheme.typography.bodySmall)
            if(cut in decisions.decisions)TextButton(enabled=!busy,onClick={apply(NexusAnimationEditorial.Action.REOPEN_CUT)}){
                Text("Reopen this cut")
            }else TextButton(enabled=!busy&&view?.shot==cut,onClick={apply(NexusAnimationEditorial.Action.ACCEPT_CUT)}){
                Text("Accept this cut")
            }
            if(decisions.accepted)TextButton(enabled=!busy,onClick={apply(NexusAnimationEditorial.Action.WITHDRAW_TAKE)}){
                Text("Withdraw take acceptance")
            }else if(decisions.decisions.size==current.cuts.size)OutlinedButton(enabled=!busy,
                onClick={apply(NexusAnimationEditorial.Action.ACCEPT_TAKE)}){Text("Accept this exact take")}
            AnimationContinuityPanel(pin,plan,current,cut,busy){busy=it}
            Text("Your review stays in Nexus. It does not qualify Animation, modify the movie or share it.",
                style=MaterialTheme.typography.bodySmall)
        }else if(problem.isBlank())LinearProgressIndicator()
        if(problem.isNotBlank())Text(problem,color=MaterialTheme.colorScheme.error)
    }
}

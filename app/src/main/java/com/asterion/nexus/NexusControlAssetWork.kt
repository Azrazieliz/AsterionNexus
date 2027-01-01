package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File
import org.json.JSONObject

/** A private note, not a production request, project link, delivery, or
 * grant. Only the consent screen launches an explicit non-exported workspace.
 * No external text, URIs or component names enter its Intent. */
internal object NexusControlAssetWork {
    const val EXTRA="nexus.private.asset_note"
    private val projects=NexusControlAnimation
    private val assets=NexusControlAssets
    private val p=NexusCorpusProtocol
    data class Note(val request:NexusControlAssets.Request,val previous:NexusControlAssets.Selected?)
    data class Score(val brief:String,val parts:String,val bpm:Int?,val beats:Int?,val bars:Int?,val durationUs:Long?=null)

    fun score(c:Context,note:Note,local:String,signal:CancellationSignal):Score{
        val selection=checkNotNull(note.previous).saved
        require(note.request.profile=="E05"&&selection.project==local)
        val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,selection))
        require(saved==selection)
        NexusIntegratedResults.verify(file,saved,signal)
        val path=File(file.parentFile,"receipt.json")
        require(path.canonicalFile==path&&path.length() in 1..8L*1024*1024)
        val root=JSONObject(path.readText())
        require(root.getString("id")==saved.id&&root.getString("project")==local&&root.getString("profile")=="E05")
        return readScore(root.getJSONObject("nativeResult"),saved.revision,saved.producer)
    }

    internal fun readScore(record:JSONObject,revision:String,producer:String):Score{
        require(record.getString("schema")=="nexus.sound-arrangement/3"&&record.getString("revision")==revision&&
            record.getString("executable")==producer&&!record.has("measuredProduction"))
        val choices=record.getJSONArray("choices")
        require(choices.length()>0)
        val parts=List(choices.length()){choices.get(it) as String}
        require(parts.all{it.isNotBlank()&&it.none(Char::isISOControl)})
        val brief=record.getString("brief")
        require(brief.isNotBlank())
        if(record.optString("clock")=="elapsed-sample/1"){
            val duration=record.getLong("durationUsPerSection")
            require(NexusSampleClock.elapsedEnds(record.getInt("sampleRate"),choices.length(),duration).last()==record.getLong("frames"))
            return Score(brief,parts.joinToString("\n"),null,null,null,duration)
        }
        val bars=record.getInt("bars")
        val beats=record.getInt("beats")
        val bpm=record.getInt("bpm")
        require(bars>0&&bars%choices.length()==0&&bpm>0&&beats>0)
        val frames=NexusSampleClock.musicalFrame(bars.toLong(),record.getInt("sampleRate"),bpm,beats)
        require(frames>=choices.length()&&frames==record.getLong("frames")){"The retained arrangement's actual musical clock differs."}
        return Score(brief,parts.joinToString("\n"),bpm,beats,bars/choices.length())
    }

    internal fun binding(q:NexusControlAssets.Request,local:String,pin:NexusPrivateReviewSource.Binding):JSONObject{
        NexusPrivateReviewSource.validate(pin)
        require(local.isNotBlank()&&pin.kind=="integrated"&&q.profile==pin.profile)
        return JSONObject().put("schema","nexus.private.asset-note/1")
            .put("project",local).put("brief",q.digest).put("issuer",q.key).put("slot",q.slot)
            .put("profile",q.profile).put("producer",pin.sha).put("revision",pin.revision)
            .put("namespace",pin.namespace).put("bytes",pin.bytes)
    }
    private fun verify(c:Context,offer:NexusControlAssets.Offer,local:String):NexusPrivateReviewSource.Binding{
        require(offer.fixed==null&&offer.local.count{it.first==local}==1)
        return general(c,offer.request.profile)
    }
    fun general(c:Context,profile:String):NexusPrivateReviewSource.Binding{
        // Read the existing routing decision, never install, roll back or
        // acquire an edition merely because an external brief was opened.
        val store=NexusIntegratedExecutables
        val head=checkNotNull(store.preparationHead(c,profile))
        val split=store.measuredRoute(c,head.profile)
        val pin=if(split==null)head else{
            require(split.pin==head)
            store.retainedBinding(c,head.profile,split.general)
        }
        require(store.file(c,pin).isFile&&NexusMeasuredProduction.current(c,pin,null)==null)
        return pin
    }
    fun prepare(c:Context,principal:ControlPrincipal,wire:String,expected:NexusControlAssets.Offer,local:String):Intent{
        require(principal==NexusControlGrants.OWNER)
        val offer=assets.inspect(c,principal,wire)
        require(offer.request.digest==expected.request.digest&&offer.request.key==expected.request.key)
        val pin=verify(c,offer,local)
        val target=when(pin.profile){
            "E01","E02"->NexusCanvasActivity::class.java
            "E03"->if(offer.request.body.getJSONObject("constraints").opt("skin")==true)
                NexusMeasuredGeometryActivity::class.java else NexusStereoActivity::class.java
            "E04"->NexusAnimationSequenceActivity::class.java
            "E05","E06"->NexusArrangementActivity::class.java
            "E07"->NexusWritingSequenceActivity::class.java
            else->error("No private workspace for this role")
        }
        val row=binding(offer.request,local,pin)
        val id=p.digest(row)
        val path=projects.at(c,"private-notes",id)
        if(!path.exists())projects.write(path,JSONObject().put("binding",row).put("wire",wire))
        require(p.same(projects.load(path).getJSONObject("binding"),row))
        return Intent(c,target).setData(NexusPrivateReviewSource.uri(c,pin))
            .putExtra("project",local).putExtra(EXTRA,id)
    }
    fun open(c:Context,pin:NexusPrivateReviewSource.Binding,local:String,id:String,signal:CancellationSignal):Note{
        val note=projects.load(projects.at(c,"private-notes",id))
        val offer=assets.inspect(c,NexusControlGrants.OWNER,note.getString("wire"))
        val q=offer.request
        val row=binding(q,local,pin)
        require(p.digest(row)==id&&p.same(row,note.getJSONObject("binding"))&&verify(c,offer,local)==pin)
        signal.throwIfCanceled()
        return Note(q,assets.predecessor(c,q,local,signal))
    }
}

@Composable internal fun NexusAssetBriefPanel(
    activity:ComponentActivity,pin:NexusPrivateReviewSource.Binding,enabled:Boolean,
    useDirection:((String)->Unit)?=null,useSize:((Int,Int)->Unit)?=null,
    usePrevious:((NexusControlAssets.Selected)->Unit)?=null,
    reviseImage:((NexusControlAssets.Selected,NexusCanvasCrop,String)->Unit)?=null,
    useScore:((NexusControlAssetWork.Score)->Unit)?=null,
    reviseWriting:((NexusControlAssets.Selected,Int?,String?)->Unit)?=null,
    allowScopedVoice:Boolean=false,
    voiceBusyChanged:(Boolean)->Unit={},
    allowScopedSound:Boolean=false,
    soundBusyChanged:(Boolean)->Unit={}
){
    val task=NexusControlAssetWork
    val id=activity.intent.getStringExtra(task.EXTRA)?:return
    val local=activity.intent.getStringExtra("project").orEmpty()
    var note by remember(id){mutableStateOf<NexusControlAssetWork.Note?>(null)}
    var status by remember(id){mutableStateOf("Checking the signed request…")}
    var preview by remember(id){mutableStateOf(false)}
    var opening by remember(id){mutableStateOf(false)}
    var voiceChoices by remember(id){mutableStateOf(false)}
    var voiceDonor by remember(id){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var soundChoices by remember(id){mutableStateOf(false)}
    var soundDonor by remember(id){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var actionInfo by remember(id){mutableStateOf("")}
    val scope=rememberCoroutineScope()
    val signal=remember(id){CancellationSignal()}
    DisposableEffect(signal){
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        activity.window.decorView.filterTouchesWhenObscured=true
        onDispose{signal.cancel()}
    }
    LaunchedEffect(id){
        try{
            note=withContext(Dispatchers.IO){task.open(activity.applicationContext,pin,local,id,signal)}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){status="Request, project, edition or earlier delivery unavailable. No brief applied."}
    }
    OutlinedCard(Modifier.fillMaxWidth()){
        Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            val loaded=note
            if(loaded==null)Text(status)
            else{
                val q=loaded.request
                val b=q.body
                val constraints=b.getJSONObject("constraints")
                val direction=b.getString("direction")
                Text(q.project+"  /  "+b.getString("name")+" · revision "+b.getInt("revision"),
                    style=MaterialTheme.typography.titleMedium)
                Text("Control request · private reference only. Nothing is shared or learned here.")
                Text(b.getString("engine")+" "+b.getString("engineVersion")+" · "+b.getString("target"))
                Text("Use: "+b.getString("usage")+"\nLicense: "+b.getString("license"))
                Text("Direction: "+direction+"\nAcceptance: "+b.getString("acceptance"))
                Text(constraints.toString(2),style=MaterialTheme.typography.bodySmall)
                if(NexusControlRigClip.requested(b)){
                    Text("Open the requested shot in an existing sequence, retain the full updated shot and prepare its rig clip. The request expects the same model, shot, frame count and clock. The preview shows the original sequence, not a GLB import.")
                }
                if(useDirection!=null)OutlinedButton(enabled=enabled,onClick={useDirection(direction)}){
                    Text("Copy direction into the empty brief")
                }
                if(useSize!=null){
                    val width=constraints.opt("width") as? Int
                    val height=constraints.opt("height") as? Int
                    if(width!=null&&height!=null&&runCatching{NexusCanvasCapacity.pixels(width,height)}.isSuccess)
                        OutlinedButton(enabled=enabled,onClick={useSize(width,height)}){Text("Use requested size")}
                }
                q.feedback?.let{f->
                    val prior=checkNotNull(loaded.previous)
                    Text("Previous delivery · "+prior.output.sha.take(16)+"\n"+f.getString("diagnostics")+
                        "\nObserved: "+f.getString("observed")+"\nViolated: "+f.getString("violated")+
                        "\nRequested correction: "+f.getString("correction"))
                    TextButton(enabled=enabled,onClick={preview=!preview}){
                        Text(if(preview)"Hide previous result" else "Review previous result")
                    }
                    if(preview)NexusResultPreview(prior.saved,compact=true)
                    if(useScore!=null&&pin.profile=="E05")OutlinedButton(enabled=enabled&&!opening,onClick={
                        opening=true;actionInfo=""
                        scope.launch{
                            try{
                                val score=runInterruptible(Dispatchers.IO){task.score(activity.applicationContext,loaded,local,signal)}
                                useScore(score)
                            }catch(e:CancellationException){throw e}
                            catch(_:Exception){actionInfo="A verified editable general-edition score is not available."}
                            finally{opening=false}
                        }
                    }){Text(if(opening)"Checking earlier score…" else "Reopen score and clock without changing the original")}
                    val imageEdit=f.optJSONObject("imageEdit")
                    if(imageEdit!=null){
                        val crop=NexusCanvasEditEvidence.crop(imageEdit,constraints.getInt("width"),constraints.getInt("height"))
                        Text("Signed edit: ${crop.coordinates}. Pixels outside these edges must remain exact.")
                        if(reviseImage!=null)OutlinedButton(enabled=enabled,onClick={reviseImage(prior,crop,f.getString("correction"))}){
                            Text("Open the earlier image at this edit area")
                        }
                    }
                    val soundTarget=f.optJSONObject("soundEdit")?.getInt("section")?.minus(1)
                    if(allowScopedSound&&pin.profile=="E05"&&soundTarget!=null){
                        Text("Only score section ${soundTarget+1} may change. The other samples and the exact score clock are protected.")
                        if(prior.saved.producer!=pin.sha)Text("The previous arrangement needs its original general Sound edition.")
                        else{
                            TextButton(enabled=enabled,onClick={soundChoices=!soundChoices;if(!soundChoices)soundDonor=null}){
                                Text(if(soundChoices)"Close replacement arrangements" else "Choose a saved replacement arrangement")
                            }
                            if(soundChoices){
                                CreativeResultPicker(listOf("E05"),"audio/wav",enabled,local,
                                    eligible={it!=prior.saved&&it.producer==prior.saved.producer&&it.revision==prior.saved.revision}){
                                    soundDonor=it
                                }
                                soundDonor?.let{donor->
                                    Text("Replacement arrangement · "+donor.sha.take(16))
                                    key(prior.saved.id,donor.id){
                                        NexusSoundRetakePanel(prior.saved,donor,soundTarget,enabled,soundBusyChanged)
                                    }
                                }
                            }
                        }
                    }
                    val voiceTarget=f.optJSONObject("voiceEdit")?.getInt("phrase")?.minus(1)
                    if(allowScopedVoice&&pin.profile=="E06"&&voiceTarget!=null){
                        Text("Brief limits revision to phrase ${voiceTarget+1}. Original pauses and all other phrases must remain unchanged.")
                        if(prior.saved.producer!=pin.sha)Text("The earlier Voice edition differs from this workspace. A new render here cannot replace only that phrase.")
                        else{
                            TextButton(enabled=enabled,onClick={voiceChoices=!voiceChoices;if(!voiceChoices)voiceDonor=null}){
                                Text(if(voiceChoices)"Close replacement recordings" else "Choose a saved replacement recording")
                            }
                            if(voiceChoices){
                                CreativeResultPicker(listOf("E06"),"audio/wav",enabled,local,
                                    eligible={it!=prior.saved&&it.producer==prior.saved.producer&&it.revision==prior.saved.revision}){
                                    voiceDonor=it
                                }
                                voiceDonor?.let{donor->
                                    Text("Replacement recording · "+donor.sha.take(16))
                                    key(prior.saved.id,donor.id){
                                        NexusVoiceRetakePanel(prior.saved,donor,voiceTarget,enabled,voiceBusyChanged)
                                    }
                                }
                            }
                        }
                    }
                    val section=f.optJSONObject("writingEdit")?.getInt("section")
                    if(section!=null)Text("Only section $section may change. The other exact passages are checked before delivery.")
                    if(pin.profile=="E07"&&prior.saved.producer==pin.sha&&prior.output.detail.has("writing")&&reviseWriting!=null){
                        OutlinedButton(enabled=enabled,onClick={reviseWriting(prior,section,if(section==null)null else f.getString("correction"))}){
                            Text(if(section==null)"Revise the exact previous document" else "Open requested section for revision")
                        }
                    }
                    if(actionInfo.isNotEmpty())Text(actionInfo)
                    val action=when{
                        pin.profile in setOf("E01","E02")&&imageEdit==null->"Edit the previous image"
                        prior.saved.producer!=pin.sha->null
                        pin.profile=="E04"->"Open the previous sequence"
                        pin.profile=="E07"&&prior.output.detail.has("writing")->"Open the previous section plan"
                        else->null
                    }
                    if(usePrevious!=null&&action!=null)OutlinedButton(enabled=enabled,onClick={usePrevious(prior)}){Text(action)}
                }
                Text("Return to the request to select a saved result. Delivery needs a separate review.")
            }
        }
    }
}

package com.asterion.nexus

import android.content.Intent
import android.os.CancellationSignal
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

/** Artist vocal identity is the actual K05 voice operation, not a spectral
 * profile or the instrument-articulation role. The native cooperation
 * studio remains authoritative for admissibility and source-owner grants. */
internal object NexusVoiceArtists {
    const val EXTRA="nexus.selected-artist-voice"
    fun accepts(row:JSONObject,project:String)=NexusArtistKnowledgeStatus.hasOperator(row)&&
        row.optString("project").let{it.isBlank()||it==project}
    /** The same signed E06 cooperation slot accepts K01 and K05. Keep the
     * existing policy identifier because retained signed controllers bind it.
     * A K01 listed by an acoustic envelope alone is not an owned vocal law. */
    internal fun ordinaryOperation(profile:String):String?=when(profile){
        "K01"->"character.voice"
        "K05"->"artist.voice"
        else->null
    }
    fun acceptsOrdinary(row:JSONObject,project:String):Boolean{
        if(!row.optString("project").let{it.isBlank()||it==project})return false
        if(row.optString("profile")=="K05")return accepts(row,project)
        if(row.optString("profile")!="K01"||!NexusKnowledgeCapabilities.current(row))return false
        val exports=row.getJSONObject("signedCapabilities").optJSONArray("exports")?:return false
        return (0 until exports.length()).any{exports.optString(it)=="character.voice"}
    }
    /** Distinguish an acoustic reference from an independently usable law. */
    fun ordinaryLabel(row:JSONObject,project:String):String=
        if(acceptsOrdinary(row,project))"Native vocal law · requires compatible retained grant"
        else "Acoustic reference only · not acquired voice identity"
    const val OWNED_POLICY="asterion.voice-owned-artist-articulation/1"
    /** Open the exact retained K01/K05 dependency and restore only its existing
     * signed source-owner clip. Selecting the source never creates a grant.
     * The ordinary native bridge checks the actual compatible offer. */
    fun ordinarySelection(c:android.content.Context,row:JSONObject,project:String,signal:CancellationSignal):JSONObject{
        val pin=exactOrdinary(c,row,project,signal)
        val source=NexusAudioTaskContract.Source(pin.profile,pin.namespace,pin.revision,pin.sha,pin.bytes,row.getString("manifestChunk"))
        return JSONObject().put("policy",OWNED_POLICY).put("source",source.json())
    }
    fun <T> ordinaryRead(c:android.content.Context,receiver:NexusPrivateReviewSource.Binding,source:JSONObject,signal:CancellationSignal,
                         block:(org.asterion.runtime.NativePackage)->T):T{
        val exact=NexusAudioTaskContract.Source.read(source.getJSONObject("source"));require(ordinaryOperation(exact.profile)!=null&&source.getString("policy")==OWNED_POLICY)
        val row=NexusKnowledgeFiles.entries(c,signal).singleOrNull{it.optString("sha256")==exact.sha&&
            it.optString("revision")==exact.revision&&it.optString("namespace")==exact.namespace}
            ?:error("The exact retained vocal source is no longer available.")
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        require(pin.bytes==exact.bytes&&row.getString("manifestChunk")==exact.manifest)
        val uri=NexusPrivateReviewSource.uri(c,pin)
        return NexusNativeDocumentSession.open(c,NexusPrivateReviewSource.uri(c,receiver),null,receiver.revision,
            signal,dependencies=listOf(uri),ownedArtistVoice=true).use{session->
            val native=session.runtime
            signal.setOnCancelListener(native::cancel)
            try{
                val inspection=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect")
                    .put("expected",receiver.revision).put("ownedVocalArticulation",source).toString()))
                require(inspection.getString("revision")==receiver.revision&&inspection.getString("ownedVocalArticulationPolicy")==OWNED_POLICY&&
                    inspection.getBoolean("ownedVocalArticulationActive")&&NexusCorpusProtocol.same(inspection.getJSONObject("ownedVocalArticulationSource"),source.getJSONObject("source")))
                block(native)
            }finally{signal.setOnCancelListener(null)}
        }
    }
    fun verifyOrdinary(row:JSONObject,selection:JSONObject,rate:Int,frames:Int){
        val proof=row.getJSONObject("ownedVocalArticulation")
        require(proof.getString("policy")==OWNED_POLICY&&NexusCorpusProtocol.same(proof.getJSONObject("source"),selection.getJSONObject("source"))&&
            proof.getString("operation")==ordinaryOperation(selection.getJSONObject("source").getString("profile"))&&proof.getString("mode")=="articulatory-source-filter"&&
            proof.getInt("sampleRate")==rate&&proof.getInt("frames")==frames&&proof.getString("wavSha256")==row.getString("wavSha256")&&
            proof.getBoolean("boundNativeInvocation")&&!proof.getBoolean("sourceWaveformReplayed")&&!proof.getBoolean("claimsIdentity")&&
            !proof.getBoolean("claimsIntelligibility")&&!proof.getBoolean("claimsIndependentQuality"))
    }
    internal fun supportsArtistVoice(card:JSONObject):Boolean=supportsOrdinaryVoice(card,"K05")
    internal fun supportsOrdinaryVoice(card:JSONObject,profile:String):Boolean{
        val operation=ordinaryOperation(profile)?:return false
        val slots=card.optJSONArray("cooperationSlots")?:return false
        return (0 until slots.length()).any{i->
            val slot=slots.getJSONObject(i)
            val choices=slot.optJSONArray("requiredAlternatives")
            slot.optString("semanticRole")=="asterion:voice/performance"&&choices!=null&&
                (0 until choices.length()).any{j->choices.getJSONObject(j).let{it.optString("profile")==profile&&it.optString("operation")==operation}}
        }
    }
    fun exact(c:android.content.Context,row:JSONObject,project:String,signal:CancellationSignal):NexusPrivateReviewSource.Binding{
        require(accepts(row,project))
        return exactOrdinary(c,row,project,signal)
    }
    internal fun exactOrdinary(c:android.content.Context,row:JSONObject,project:String,signal:CancellationSignal):NexusPrivateReviewSource.Binding{
        require(acceptsOrdinary(row,project))
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        val operation=checkNotNull(ordinaryOperation(pin.profile))
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")==pin.profile&&manifest.getString("revision")==pin.revision&&
                manifest.getString("namespace")==pin.namespace&&manifest.getString("manifestChunk")==row.getString("manifestChunk")&&
                manifest.getJSONObject("exports").has(operation)){"The actual Knowledge edition has no owned vocal operation."}
            val status=JSONObject(native.request("""{"method":"derivativeValidate"}"""))
            require(status.getString("profile")==pin.profile&&status.getString("revision")==pin.revision&&
                status.getString("state")=="structurally-admissible"&&status.getJSONObject("vocalAvailability").getBoolean("identityRealizationAvailable")){
                "This Knowledge preserves recordings but has no verified identity-realization operation."
            }
            val id=manifest.getJSONObject("exports").getJSONObject(operation).getString("object")
            val answer=JSONObject(native.request(query("get").put("kind","mechanisms").put("id",id).put("limit",1).toString()))
            require(answer.getBoolean("complete"));val records=answer.getJSONArray("records");require(records.length()==1)
            val record=records.getJSONObject(0);require(record.getString("id")==id)
            val contract=record.getJSONObject("payload").getJSONObject("contract")
            require(contract.getJSONObject("inputs").getJSONObject("performance").getString("semantic_id")=="asterion:voice/performance"&&
                contract.getJSONObject("outputs").getJSONObject("vocalState").getString("semantic_id")=="asterion:voice/realization")
            pin
        }
    }
    /** Read actual signed production-interface cards. A narrow acquired
     * phrase edition may not expose the generic vocal cooperation receiver. */
    fun compatible(c:android.content.Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,profile:String="K05"):Boolean{
        require(pin.kind=="integrated"&&pin.profile=="E06")
        val kept=NexusIntegratedExecutables.retained(c,pin);require(!kept.candidate)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun q(op:String)=JSONObject().put("method","nativeQuery").put("operation",op).put("namespace",pin.namespace).put("revision",pin.revision)
            val meta=JSONObject(native.request(q("manifestMetadata").put("manifestChunk",kept.manifest).toString()))
            require(meta.getBoolean("complete")&&meta.getString("namespace")==pin.namespace&&meta.getString("profile")=="E06"&&
                meta.getString("revision")==pin.revision&&meta.getString("manifestChunk")==kept.manifest)
            fun record(id:String,type:String):JSONObject{
                signal.throwIfCanceled()
                val r=JSONObject(native.request(q("get").put("kind","objects").put("id",id).put("limit",1).toString()))
                require(r.getBoolean("complete"));val rows=r.getJSONArray("records");require(rows.length()==1)
                val entry=rows.getJSONObject(0);require(entry.getString("id")==id&&entry.getString("type")==type)
                return entry.getJSONObject("payload")
            }
            val root=record(meta.getJSONObject("exports").getJSONObject("asterion.profile").getString("object"),"asterion:profile")
            val cards=root.getJSONObject("content").getJSONArray("executable.production")
            (0 until cards.length()).any{i->supportsOrdinaryVoice(record(cards.getString(i),"owned:production-interface"),profile)}
        }
    }
    fun earlier(c:android.content.Context,current:NexusPrivateReviewSource.Binding,signal:CancellationSignal,profile:String="K05"):NexusPrivateReviewSource.Binding?{
        for(edition in NexusIntegratedExecutables.editions(c,"E06")){
            signal.throwIfCanceled();if(edition.sha==current.sha||edition.revision.isBlank())continue
            val pin=try{NexusIntegratedExecutables.retainedBinding(c,"E06",edition.sha).takeIf{it.revision==edition.revision}}
            catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}?:continue
            val matches=try{compatible(c,pin,signal,profile)}catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();false}
            if(matches)return pin
        }
        return null
    }
}
@Composable internal fun NexusVoiceArtistPicker(activity:NexusArrangementActivity,pin:NexusPrivateReviewSource.Binding,
                                                project:String,enabled:Boolean){
    val scope=rememberCoroutineScope();val c=activity.applicationContext
    var open by remember{mutableStateOf(false)};var busy by remember{mutableStateOf<CancellationSignal?>(null)}
    var rows by remember{mutableStateOf(emptyList<JSONObject>())};var selected by remember{mutableStateOf<JSONObject?>(null)}
    var status by remember{mutableStateOf("")};var alternate by remember{mutableStateOf<NexusPrivateReviewSource.Binding?>(null)};val active by rememberUpdatedState(busy)
    DisposableEffect(pin,project){onDispose{active?.cancel()}}
    fun launch(row:JSONObject,produce:Boolean,producer:NexusPrivateReviewSource.Binding=pin){
        val signal=CancellationSignal();busy=signal;status=""
        scope.launch {
            try{
                val intent=withContext(Dispatchers.IO){
                    val artist=NexusVoiceArtists.exactOrdinary(c,row,project,signal)
                    if(produce&&!NexusVoiceArtists.compatible(c,producer,signal,artist.profile))null
                    else if(produce)Intent(activity,NexusNativeAsterionActivity::class.java)
                        .setData(NexusPrivateReviewSource.uri(c,producer))
                        .putExtra(NexusVoiceArtists.EXTRA,NexusPrivateReviewSource.uri(c,artist).toString())
                        .putExtra("title","Voice · "+row.optString("title"))
                    else NexusKnowledgeFiles.opening(c,row)
                }?.putExtra("project",project)
                signal.throwIfCanceled()
                if(open&&intent==null){
                    alternate=withContext(Dispatchers.IO){NexusVoiceArtists.earlier(c,pin,signal,row.getString("profile"))}
                    status=if(alternate==null)"No retained Voice edition declares this vocal cooperation role. You can inspect the selected Knowledge's actual voice package." else "The current edition does not declare this role. Select the compatible earlier edition explicitly."
                }else if(open&&intent!=null){open=false;activity.startActivity(intent)}
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){status=e.message?:"Native Knowledge voice unavailable."}
            finally{if(busy===signal)busy=null}
        }
    }
    OutlinedButton(enabled=enabled&&busy==null,onClick={
        open=true;selected=null;alternate=null;rows=emptyList();status="";val signal=CancellationSignal();busy=signal
        scope.launch{
            try{rows=withContext(Dispatchers.IO){NexusKnowledgeFiles.entries(c,signal).filter{NexusVoiceArtists.acceptsOrdinary(it,project)}}}
            catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){status=e.message?:"Vocal Knowledge unavailable."}
            finally{if(busy===signal)busy=null}
        }
    }){Text("Character / Artist voice")}
    if(open)AlertDialog(onDismissRequest={busy?.cancel();open=false},title={Text("Select a native Knowledge voice")},text={
        Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())){
            if(busy!=null)LinearProgressIndicator(Modifier.fillMaxWidth())
            if(status.isNotBlank())Text(status,color=MaterialTheme.colorScheme.error)
            if(rows.isEmpty()&&busy==null)Text("No retained Character or Artist with an owned vocal operation is available.")
            val choice=selected
            if(choice==null)for(row in rows)TextButton(enabled=busy==null,onClick={selected=row}){Text(NexusVisualKnowledge.label(row))}
            else{
                Text(NexusVisualKnowledge.label(choice))
                Text("The native Voice workspace checks whether this edition can cooperate with the selected vocal operation.")
                Button(enabled=busy==null,onClick={launch(choice,true)}){Text("Open Voice workspace")}
                alternate?.let{earlier->OutlinedButton(enabled=busy==null,onClick={launch(choice,true,earlier)}){Text("Use compatible edition · "+earlier.revision.take(10))}}
                TextButton(enabled=busy==null,onClick={launch(choice,false)}){Text("Inspect Knowledge voice package")}
                TextButton(enabled=busy==null,onClick={selected=null;alternate=null;status=""}){Text("Choose another")}
            }
        }
    },confirmButton={TextButton(onClick={busy?.cancel();open=false}){Text("Close")}})
}

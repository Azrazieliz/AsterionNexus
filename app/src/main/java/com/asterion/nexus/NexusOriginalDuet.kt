package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.log2

/** Alternating original duet, never a parallel copied score. The full native
 * E07 role-labelled words and arrangement are independently authored once.
 * One native E06 cumulative original form owns the disjoint performed
 * phrase/score events, each assigned to an exact existing local K05. */
internal object NexusOriginalDuet {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.original-alternating-duet/1"
    const val QUALIFIED="nexus.original-alternating-duet-use/1"
    const val SCORE="nexus.original-alternating-duet-score/1"
    private fun array(a:JSONArray)=List(a.length(),a::getJSONObject)
    private fun labels()=listOf("Voice A","Voice B")
    fun cast(scene:JSONObject):List<JSONObject>{
        NexusOriginalSceneDialogue.validate(scene)
        val actors=array(scene.getJSONArray("actors"));require(actors.size==2)
        return actors.mapIndexed{i,actor->JSONObject().put("role",labels()[i]).put("actor",actor)}
    }
    fun request(scene:JSONObject):String{
        val roles=cast(scene)
        return buildString{
            append(NexusOriginalMusicDirection.REQUEST).append("\nCreate one new original alternating-voice call-and-response song, with distinct lyrical turns and one coherent expressive musical direction. Include the following exact role labels as separate lines: Voice A: [original sung words], Voice B: [original sung words]. The roles must respond to each other; no unlabelled lyrics, no copied melodies or lyrics, no simultaneous harmony. Preserve fictional identities as inspiration only; do not copy any dialogue. ")
            for(role in roles){val d=role.getJSONObject("actor").getJSONObject("definition");append(role.getString("role")).append(" is the established fictional vocalist ").append(d.getJSONObject("character").getString("name")).append(" (project-local voice ").append(d.getString("identity")).append("). ")}
            append("Earlier independently authored scene as creative context, not lyrics: ").append(NexusOriginalSceneDialogue.script(scene))
        }
    }
    internal fun assigned(literal:String):List<NexusVoiceDialoguePlan.Turn>{
        require(NexusOriginalMusicDirection.parse(literal)!=null)
        val controls=setOf("musical identity","identity character","tempo bpm","beats per bar","bars","part")
        val authored=literal.lineSequence().filter{it.isNotBlank()}.toList()
        require(authored.all{line->line.startsWith("Voice A:")||line.startsWith("Voice B:")||
            (':' in line&&line.substringBefore(':').trim().lowercase(java.util.Locale.ROOT) in controls)}){
            "Unassigned original words cannot silently disappear from the role score"
        }
        val lines=authored.filter{it.startsWith("Voice A:")||it.startsWith("Voice B:")}
        require(lines.isNotEmpty())
        val turns=NexusVoiceDialoguePlan.parse(lines.joinToString("\n"))
        require(turns.all{it.speaker in labels()}&&turns.map{it.speaker}.toSet()==labels().toSet()&&
            turns.zipWithNext().any{(a,b)->a.speaker!=b.speaker})
        val texts=turns.groupBy{it.speaker}.values.map{rows->rows.map{it.text}.toSet()}
        require(texts.size==2&&texts[0]!=texts[1]){"Distinct original vocal roles cannot reproduce an identical complete lyric part"}
        return turns
    }
    fun proof(scene:JSONObject,writer:JSONObject,pin:NexusPrivateReviewSource.Binding):JSONObject{
        require(pin.profile=="E07"&&writer.getString("schema")=="asterion.writing-section/1"&&writer.getString("revision")==pin.revision&&
            writer.getString("namespace")==pin.namespace&&writer.getBoolean("complete")&&!writer.getBoolean("canonicalWrite")&&!writer.getBoolean("qualityAccepted")&&
            p.sha.matches(writer.getString("operationDigest"))&&p.sha.matches(writer.getString("capturedSha256")))
        val literal=writer.getString("text");require(p.digest(literal)==writer.getString("literalSha256"))
        val turns=assigned(literal)
        return JSONObject().put("schema",SCHEMA).put("project",scene.getString("project")).put("scene",scene)
            .put("roles",JSONArray(cast(scene))).put("writer",JSONObject().put("receipt",writer).put("producer",pin.sha))
            .put("lyrics",turns.joinToString("\n"){it.text}).put("script",turns.joinToString("\n"){it.speaker+": "+it.text})
            .put("simultaneousHarmony",false).put("independentQualityAccepted",false).put("ownerAccepted",false).also(::validate)
    }
    fun validate(value:JSONObject){
        val scene=value.getJSONObject("scene");require(value.getString("schema")==SCHEMA&&value.getString("project")==scene.getString("project")&&
            p.canonical(value.getJSONArray("roles"))==p.canonical(JSONArray(cast(scene)))&&value.get("simultaneousHarmony")==false&&
            value.get("independentQualityAccepted")==false&&value.get("ownerAccepted")==false)
        val writer=value.getJSONObject("writer");val receipt=writer.getJSONObject("receipt");val literal=receipt.getString("text")
        require(p.sha.matches(writer.getString("producer"))&&receipt.getString("schema")=="asterion.writing-section/1"&&receipt.getBoolean("complete")&&
            !receipt.getBoolean("canonicalWrite")&&!receipt.getBoolean("qualityAccepted")&&p.digest(literal)==receipt.getString("literalSha256")&&
            p.sha.matches(receipt.getString("revision"))&&p.uuid.matches(receipt.getString("namespace"))&&p.sha.matches(receipt.getString("operationDigest"))&&p.sha.matches(receipt.getString("capturedSha256")))
        val parts=assigned(literal);require(value.getString("lyrics")==parts.joinToString("\n"){it.text}&&value.getString("script")==parts.joinToString("\n"){it.speaker+": "+it.text})
    }
    fun voices(c:Context,value:JSONObject,signal:CancellationSignal):Map<String,JSONObject?>{
        validate(value);val current=NexusOriginalSceneDialogue.currentVoices(c,value.getJSONObject("scene"),signal)
        return array(value.getJSONArray("roles")).associate{role->val actor=role.getJSONObject("actor").getJSONObject("definition")
            role.getString("role") to checkNotNull(current[actor.getJSONObject("character").getString("name")])}
    }
    fun instruction(value:JSONObject,line:Int):String{
        val parts=NexusVoiceDialoguePlan.parse(value.getString("script"));val turn=parts[line]
        val arrangement=checkNotNull(NexusOriginalMusicDirection.parse(value.getJSONObject("writer").getJSONObject("receipt").getString("text")))
        return "Original alternating song, ${turn.speaker}, ${arrangement.character}; shared form ${arrangement.name}; develop the current call or response in sequence."
    }
    fun binding(value:JSONObject,line:Int,request:JSONObject,entry:JSONObject):JSONObject{
        val turn=NexusVoiceDialoguePlan.parse(value.getString("script"))[line]
        val actor=array(value.getJSONArray("roles")).single{it.getString("role")==turn.speaker}.getJSONObject("actor")
        require(request.getString("instruction")==instruction(value,line))
        return JSONObject().put("turn",line).put("role",turn.speaker).put("voice",actor.getJSONObject("definition").getString("identity"))
            .put("requestDigest",p.digest(request)).put("entryDigest",p.digest(entry)).put("instructionDigest",p.digest(instruction(value,line)))
    }
    /** The native whole original score must retain actual cumulative-form
     * proof and an exact role assignment for every jointly planned phrase.
     * Rest-separated slices all belong to the same original native phrase. */
    data class Score(val plan:NexusOriginalSingingPlan.Plan,val parts:List<NexusVoiceDialoguePlan.Fragment>,val phraseRoles:List<JSONObject>)
    fun score(value:JSONObject,raw:String,pin:NexusPrivateReviewSource.Binding):Score{
        validate(value);val wire=JSONObject(raw)
        require(wire.getString("duetPolicy")==SCORE&&wire.getString("duetSource")==p.digest(value)&&wire.has("originalFormPolicy"))
        val plan=NexusOriginalSingingPlan.read(raw,value.getString("lyrics"),pin.sha,pin.revision)
        val turns=NexusVoiceDialoguePlan.parse(value.getString("script"))
        val nativeParts=NexusVoiceDialoguePlan.expand(turns,plan.literalPhrases.joinToString("\n"))
        val entries=wire.getJSONArray("phrases");val bindings=array(wire.getJSONArray("duetRoleBindings"))
        require(entries.length()==nativeParts.size&&bindings.size==nativeParts.size)
        for(i in bindings.indices){val part=nativeParts[i];val role=bindings[i];val actor=array(value.getJSONArray("roles")).single{it.getString("role")==part.speaker}.getJSONObject("actor")
            val entry=entries.getJSONObject(i);val form=entry.getJSONObject("originalForm")
            val request=JSONObject().put("method","nativeVoicePhrase").put("expected",pin.revision).put("mode","plan-singing").put("text",part.text)
                .put("instruction",instruction(value,part.turn)).put("originalForm",JSONObject().put("policy",form.getString("policy"))
                    .put("ordinal",i).put("previous",form.get("previous")))
            require(role.getInt("turn")==part.turn&&role.getString("role")==part.speaker&&role.getString("voice")==actor.getJSONObject("definition").getString("identity")&&
                role.getString("entryDigest")==p.digest(entry)&&role.getString("instructionDigest")==p.digest(instruction(value,part.turn))&&role.getString("requestDigest")==p.digest(request))}
        var phrase=-1;val parts=plan.rows.mapIndexed{i,line->
            if(plan.phraseBoundary[i])phrase++
            val part=nativeParts[phrase]
            require(line.getString("text")==part.text&&line.has("originalSingingSource")) {"No exact acquired source-score performance route"}
            NexusVoiceDialoguePlan.Fragment(part.turn,part.speaker,part.text,!plan.phraseBoundary[i]||part.continued)
        }
        require(phrase+1==nativeParts.size)
        return Score(plan,parts,bindings)
    }
    /** Require actual native performed source-score, selected actor envelope,
     * every authored note's PCM and supported measured pitch per role. No
     * synthetic pitch from score or artistic-quality claim. */
    fun qualify(value:JSONObject,score:Score,sources:Map<String,JSONObject?>,knowledge:Map<String,JSONArray>,read:(Int)->JSONObject,
                wave:File,rate:Int,channels:Int,frames:Long,chain:String,waveSha:String,signal:CancellationSignal):JSONObject{
        validate(value);val plan=score.plan;require(plan.rows.size==score.parts.size&&frames>0L&&p.sha.matches(chain)&&p.sha.matches(waveSha))
        val sourceNotes=ArrayList<NexusSingingDeliverySelection.Span>();val pitchSupport=linkedMapOf<String,Int>();val models=linkedMapOf<String,String>();val spans=JSONArray();var cursor=0L;var phrase=-1
        var lastTurn=-1;var firstTurn=0L;var fragments=0
        fun finish(){if(lastTurn>=0){val turn=NexusVoiceDialoguePlan.parse(value.getString("script"))[lastTurn];spans.put(JSONObject().put("turn",lastTurn).put("role",turn.speaker)
            .put("literalSha256",p.digest(turn.text)).put("first",firstTurn).put("end",cursor).put("fragments",fragments))}}
        for(i in plan.rows.indices){
            signal.throwIfCanceled();if(plan.phraseBoundary[i])phrase++
            val part=score.parts[i];val row=read(i);val evidence=plan.evidence[i];val start=row.getLong("startFrame")
            require(row.getInt("turn")==part.turn&&row.getString("speaker")==part.speaker&&start==Math.addExact(cursor,plan.pause(i,0))&&
                row.getString("scoreConditioningPolicy")=="asterion.voice-source-score-conditioned-performance/1"&&p.sha.matches(row.getString("scoreConditioningDigest"))&&
                p.same(row.getJSONObject("originalSingingPlan"),evidence))
            val proof=checkNotNull(NexusVoiceArtistEnvelope.verify(row,checkNotNull(sources.getValue(part.speaker)),knowledge.getValue(part.speaker)))
            require(proof.getBoolean("verifiedPositiveUse")&&!proof.getBoolean("diagnosticFailure"));val model=proof.getString("modelDigest")
            require(models[part.speaker].let{it==null||it==model});models[part.speaker]=model
            if(part.turn!=lastTurn){finish();require(part.turn==lastTurn+1);lastTurn=part.turn;firstTurn=start;fragments=0}
            fragments++
            val source=evidence.optJSONObject("sourcePlan")?:evidence;val offset=evidence.optInt("segmentStart",0)
            val authored=source.getJSONObject("alignment").getJSONArray("segments");val notes=plan.rows[i].getJSONArray("notes")
            val timeline=row.getJSONObject("timeline");val segments=timeline.getJSONArray("segments");val observed=row.optJSONArray("noteObservations")
            require(segments.length()==notes.length()&&offset+notes.length()<=authored.length()&&(observed==null||observed.length()==notes.length()))
            var local=0L
            for(j in 0 until notes.length()){
                val note=notes.getJSONObject(j);val segment=segments.getJSONObject(j);val a=segment.getLong("start");val z=segment.getLong("end")
                require(a==local&&z==Math.addExact(a,note.getLong("samples")));local=z
                val id="$phrase/"+authored.getJSONObject(offset+j).getString("note_id");val first=start+a;val end=start+z
                val prior=sourceNotes.lastOrNull();if(prior!=null&&prior.note==id&&prior.end==first)sourceNotes[sourceNotes.lastIndex]=prior.copy(end=end)
                else sourceNotes+=NexusSingingDeliverySelection.Span(id,first,end)
                val pitch=observed?.getJSONObject(j)
                if(pitch!=null&&pitch.optString("state")=="periodic"&&!pitch.isNull("observedHz")){
                    val hz=pitch.getDouble("observedHz");val target=note.getDouble("frequency_hz");val x=pitch.getLong("start");val n=pitch.getLong("frames")
                    require(hz.isFinite()&&hz>0&&pitch.getDouble("targetHz")==target&&x>=a&&n>0&&Math.addExact(x,n)<=z)
                    // Existing native Voice mismatch criterion. Unmeasured
                    // phones are not guessed but every role needs support.
                    require(abs(1200.0*log2(hz/target))<=50.0){"Actual selected role has unresolved pitch-centre error"}
                    pitchSupport[part.speaker]=(pitchSupport[part.speaker]?:0)+1
                }
            }
            require(local==timeline.getLong("end"));cursor=Math.addExact(start,local)
        }
        finish();require(cursor==frames&&spans.length()==NexusVoiceDialoguePlan.parse(value.getString("script")).size&&models.keys==labels().toSet()&&models.values.toSet().size==2&&pitchSupport.keys==labels().toSet())
        val pcm=RandomAccessFile(wave,"r").use{NexusSingingDeliverySelection.observePcm(it,channels,frames,sourceNotes,signal::throwIfCanceled)}
        require(pcm.all{it.nonzero>0&&it.clipped==0L})
        return JSONObject().put("schema",QUALIFIED).put("duet",p.digest(value)).put("score",plan.digest).put("waveSha256",waveSha).put("chain",chain)
            .put("frames",frames).put("sampleRate",rate).put("channels",channels).put("turns",spans).put("actualDistinctActorModels",JSONObject(models))
            .put("actualPitchSegmentsByRole",JSONObject(pitchSupport)).put("observedNotes",pcm.size)
            .put("notePcmDigest",p.digest(JSONObject().put("notes",JSONArray(pcm.map{it.wire()}))))
            .put("simultaneousHarmony",false).put("independentQualityAccepted",false)
    }
    fun verified(record:JSONObject,value:JSONObject):JSONObject{
        validate(value);val q=record.getJSONObject("originalDuetQualification")
        require(record.getString("schema")==NexusVoiceDialoguePlan.POLICY&&p.same(record.getJSONObject("originalDuet"),value)&&p.uuid.matches(record.getString("originalInitiative"))&&
            q.getString("schema")==QUALIFIED&&q.getString("duet")==p.digest(value)&&q.getString("score")==record.getString("originalSingingPlanDigest")&&
            q.getString("waveSha256")==record.getString("waveSha256")&&q.getString("chain")==record.getString("chain")&&q.getLong("frames")==record.getLong("frames")&&
            q.getInt("sampleRate")==record.getInt("sampleRate")&&q.getInt("channels")==record.getInt("channels")&&q.get("simultaneousHarmony")==false&&q.get("independentQualityAccepted")==false)
        require(record.getString("scriptDigest")==p.digest(value.getString("script"))&&record.getInt("speakers")==2)
        val actualActors=array(record.getJSONArray("actors"));val roles=array(value.getJSONArray("roles"));require(actualActors.size==roles.size)
        for(role in roles){val actor=role.getJSONObject("actor");val source=actualActors.single{it.getString("name")==role.getString("role")}.getJSONObject("source")
            require(source.getString("profile")=="K05"&&source.getString("sha256")==actor.getString("sha256")&&source.getString("manifestChunk")==actor.getString("manifest"))}
        val words=NexusVoiceDialoguePlan.parse(value.getString("script"));val actual=array(q.getJSONArray("turns"));require(actual.size==words.size&&record.getInt("turns")==words.size)
        var end=0L;for(i in words.indices){val turn=actual[i];require(turn.getInt("turn")==i&&turn.getString("role")==words[i].speaker&&
            turn.getString("literalSha256")==p.digest(words[i].text)&&turn.getLong("first")>=end&&turn.getLong("end")>turn.getLong("first")&&turn.getInt("fragments")>0);end=turn.getLong("end")}
        require(end==record.getLong("frames"))
        val models=q.getJSONObject("actualDistinctActorModels");val pitch=q.getJSONObject("actualPitchSegmentsByRole")
        require(models.keys().asSequence().toSet()==labels().toSet()&&models.keys().asSequence().map(models::getString).toSet().size==2&&pitch.keys().asSequence().toSet()==labels().toSet()&&labels().all{pitch.getInt(it)>0}&&q.getInt("observedNotes")>0&&p.sha.matches(q.getString("notePcmDigest")))
        return q
    }
}

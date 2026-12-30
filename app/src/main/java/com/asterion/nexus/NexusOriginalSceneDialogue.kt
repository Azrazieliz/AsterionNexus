package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Group only exact independently authored, already performed utterances
 * in one native narrative scene. Native source envelopes, not arbitrary
 * labels or speaker similarity, authorize scoped fictional voice reuse. */
internal object NexusOriginalSceneDialogue {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.original-scene-dialogue/1"
    const val QUALIFIED="nexus.original-scene-dialogue-use/1"
    fun sceneKey(narrative:JSONObject):String{
        NexusOriginalNarrativeSpeaker.validate(narrative)
        val actor=narrative.getJSONObject("character")
        return p.digest(JSONObject().put("project",narrative.getString("project")).put("story",narrative.getString("storyWork"))
            .put("original",narrative.getJSONObject("source").getString("sha")).put("section",narrative.getInt("section"))
            .put("scope",actor.getString("scope")).put("parser",actor.getString("parser")))
    }
    private fun saved(c:Context,source:JSONObject):Pair<NexusIntegratedResults.Saved,File>{
        require(source.getString("profile")=="E06"&&source.getString("mime")=="audio/wav")
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E06")
            .appendPath(source.getString("id")).appendPath(source.getString("file")).build()
        val result=NexusIntegratedResults.resolve(c,uri);val item=result.first
        require(item.sha==source.getString("sha")&&item.bytes==source.getLong("bytes")&&item.project!=null&&
            item.producer==source.getString("producer")&&item.namespace==source.getString("namespace")&&item.revision==source.getString("revision"))
        return result
    }
    /** A concrete prior Voice delivered exactly this attributed utterance.
     * Do not turn a source intent or a silent render into an actor example. */
    fun observed(c:Context,narrative:JSONObject,work:String,source:JSONObject,signal:CancellationSignal):JSONObject{
        NexusOriginalNarrativeSpeaker.validate(narrative)
        val (item,_)=saved(c,source);require(item.project==narrative.getString("project"))
        val take=NexusVoiceRetake.inspect(c,item,signal);val record=take.data
        require(record.getString("originalInitiative")==work&&NexusVoiceAutoJoins.sourceMatches(record,narrative.getString("literalSha256"))&&
            !record.has("nativeRetakeSources")&&!record.has("originalSingingPlanDigest")&&!record.has("signedTask"))
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,item.id));val digest=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
        require(p.same(NexusIntegratedResults.evolutionReceipt(c,item.id,digest,signal).getJSONObject("nativeResult"),record))
        for(phrase in take.phrases){
            val m=NexusOriginalVoiceCorrection.measure(take.wave,Math.addExact(phrase.offset,3L*take.channels*phrase.pause),phrase.frames.toLong(),take.channels,signal::throwIfCanceled)
            require(m.nonzero>0&&m.clipped==0L)
        }
        return JSONObject().put("narrative",narrative).put("work",work).put("source",source).put("receiptSha256",digest)
            .put("voiceDefinition",NexusOriginalArtistVoice.characterIdentity(item.project!!,narrative)).put("frames",take.frames)
            .put("independentIdentityAccepted",false)
    }
    fun actor(c:Context,definition:JSONObject,row:JSONObject):JSONObject{
        require(definition.has("character"));NexusOriginalArtistVoice.validateIdentity(definition)
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        require(pin.profile=="K05"&&row.getString("directReferenceIdentity")==definition.getString("identity"))
        return JSONObject().put("definition",definition).put("uri",NexusPrivateReviewSource.uri(c,pin).toString())
            .put("sha256",pin.sha).put("manifest",row.getString("manifestChunk"))
    }
    private fun array(rows:JSONArray)=List(rows.length(),rows::getJSONObject)
    private fun sourceKey(scene:String,turns:List<JSONObject>)=p.digest(JSONObject().put("scene",scene)
        .put("sources",JSONArray(turns.map{it.getJSONObject("narrative").getString("utteranceKey")})))
    fun keyFor(narratives:List<JSONObject>):String{
        require(narratives.isNotEmpty());val rows=narratives.sortedBy{it.getJSONObject("quote").getJSONArray("span").getLong(0)}
        val scene=sceneKey(rows.first());require(rows.all{sceneKey(it)==scene})
        return p.digest(JSONObject().put("scene",scene).put("sources",JSONArray(rows.map{it.getString("utteranceKey")})))
    }
    fun currentTurn(c:Context,turn:JSONObject){
        val narrative=turn.getJSONObject("narrative");NexusOriginalNarrativeSpeaker.current(c,narrative)
        val (item,_)=saved(c,turn.getJSONObject("source"));require(item.project==narrative.getString("project"))
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,item.id))
        require(p.hex(MessageDigest.getInstance("SHA-256").digest(raw))==turn.getString("receiptSha256"))
    }
    fun make(turns:List<JSONObject>,actors:List<JSONObject>):JSONObject{
        require(turns.isNotEmpty());val chronological=turns.sortedBy{it.getJSONObject("narrative").getJSONObject("quote").getJSONArray("span").getLong(0)}
        val first=chronological.first().getJSONObject("narrative");val scene=sceneKey(first)
        return JSONObject().put("schema",SCHEMA).put("project",first.getString("project")).put("scene",scene)
            .put("key",sourceKey(scene,chronological)).put("turns",JSONArray(chronological)).put("actors",JSONArray(actors.sortedBy{it.getJSONObject("definition").getString("identity")}))
            .put("completeSceneClaim",false).put("ownerAccepted",false).put("independentIdentityAccepted",false).also(::validate)
    }
    fun validate(scene:JSONObject){
        val project=scene.getString("project");val key=scene.getString("scene")
        require(scene.getString("schema")==SCHEMA&&p.uuid.matches(project)&&p.sha.matches(key)&&scene.get("completeSceneClaim")==false&&
            scene.get("ownerAccepted")==false&&scene.get("independentIdentityAccepted")==false)
        val turns=array(scene.getJSONArray("turns"));val actors=array(scene.getJSONArray("actors"));require(turns.size>=2&&actors.size>=2)
        val names=hashSetOf<String>();val identities=hashSetOf<String>();val voices=hashSetOf<String>()
        for(actor in actors){
            val definition=actor.getJSONObject("definition");NexusOriginalArtistVoice.validateIdentity(definition)
            require(definition.has("character")&&definition.getString("project")==project&&actor.getString("uri").isNotBlank()&&
                p.sha.matches(actor.getString("sha256"))&&p.sha.matches(actor.getString("manifest"))&&
                names.add(definition.getJSONObject("character").getString("name"))&&identities.add(definition.getString("identity"))&&voices.add(actor.getString("sha256")))
        }
        val used=hashSetOf<String>();val utterances=hashSetOf<String>();val works=hashSetOf<String>();var end=0L
        for(turn in turns){
            val narrative=turn.getJSONObject("narrative");NexusOriginalNarrativeSpeaker.validate(narrative)
            val definition=turn.getJSONObject("voiceDefinition")
            require(p.same(definition,NexusOriginalArtistVoice.characterIdentity(project,narrative))&&sceneKey(narrative)==key&&
                actors.any{p.same(it.getJSONObject("definition"),definition)}&&utterances.add(narrative.getString("utteranceKey"))&&works.add(turn.getString("work"))&&
                p.uuid.matches(turn.getString("work"))&&p.sha.matches(turn.getString("receiptSha256"))&&turn.getLong("frames")>0&&turn.get("independentIdentityAccepted")==false&&
                turn.getJSONObject("source").getString("profile")=="E06"&&p.sha.matches(turn.getJSONObject("source").getString("sha")))
            val range=narrative.getJSONObject("quote").getJSONArray("span");require(range.getLong(0)>=end&&range.getLong(1)>range.getLong(0));end=range.getLong(1)
            used.add(definition.getString("identity"))
        }
        require(used==identities&&scene.getString("key")==sourceKey(key,turns))
        // Explicit Voice syntax is a serialization of verified native speaker
        // attribution, never a choice of identities from free text labels.
        val literal=scriptUnchecked(turns)
        val parsed=NexusVoiceDialoguePlan.parse(literal)
        require(parsed.size==turns.size&&parsed.indices.all{i->parsed[i].speaker==turns[i].getJSONObject("narrative").getJSONObject("character").getString("speaker")&&
            parsed[i].text==turns[i].getJSONObject("narrative").getString("literal")})
    }
    private fun scriptUnchecked(turns:List<JSONObject>)=turns.joinToString("\n"){turn->val n=turn.getJSONObject("narrative");n.getJSONObject("character").getString("speaker")+": "+n.getString("literal")}
    fun script(scene:JSONObject):String{validate(scene);return scriptUnchecked(array(scene.getJSONArray("turns")))}
    fun currentVoices(c:Context,scene:JSONObject,signal:CancellationSignal):Map<String,JSONObject?>{
        validate(scene);val project=scene.getString("project")
        return array(scene.getJSONArray("actors")).associate{actor->
            val definition=actor.getJSONObject("definition");val pin=NexusPrivateReviewSource.parse(c,Uri.parse(actor.getString("uri")))
            require(pin.profile=="K05"&&pin.sha==actor.getString("sha256"))
            val row=NexusKnowledgeFiles.metadata(c,pin);require(row.getString("manifestChunk")==actor.getString("manifest"))
            definition.getJSONObject("character").getString("name") to checkNotNull(NexusOriginalArtistVoice.selection(c,definition,row,signal))
        }
    }
    /** The ordinary native dialogue renderer supplies exact fragment/turn
     * journals and actual final PCM. Require native K05 envelope measured
     * support for *every* fragment and a non-silent unclipped delivered turn. */
    fun qualify(scene:JSONObject,parts:List<NexusVoiceDialoguePlan.Fragment>,sources:Map<String,JSONObject?>,knowledge:Map<String,JSONArray>,
                read:(Int)->JSONObject,wave:File,rate:Int,channels:Int,frames:Long,chain:String,waveSha:String,signal:CancellationSignal):JSONObject{
        validate(scene);require(parts.isNotEmpty()&&p.sha.matches(chain)&&p.sha.matches(waveSha)&&frames>0)
        require(NexusVoiceDialoguePlan.expand(NexusVoiceDialoguePlan.parse(script(scene)),parts.joinToString("\n"){it.text})==parts)
        val models=linkedMapOf<String,String>()
        val turns=array(scene.getJSONArray("turns"));val spans=JSONArray();var priorEnd=0L;var current=-1;var first=0L;var end=0L;var count=0;var nonzero=0L
        fun finish(){if(current<0)return
            val original=turns[current];val narrative=original.getJSONObject("narrative")
            require(count>0&&nonzero>0L&&end>first)
            spans.put(JSONObject().put("turn",current).put("speaker",narrative.getJSONObject("character").getString("speaker"))
                .put("identity",original.getJSONObject("voiceDefinition").getString("identity")).put("literalSha256",narrative.getString("literalSha256"))
                .put("first",first).put("end",end).put("fragments",count).put("nonzeroSamples",nonzero))
        }
        for(i in parts.indices){
            signal.throwIfCanceled();val part=parts[i];val row=read(i);val start=row.getLong("startFrame");val n=row.getJSONObject("timeline").getLong("end")
            require(part.turn in turns.indices&&row.getInt("turn")==part.turn&&row.getString("speaker")==part.speaker&&start>=priorEnd&&n>0)
            val source=checkNotNull(sources.getValue(part.speaker));require(source.getString("profile")=="K05")
            val proof=checkNotNull(NexusVoiceArtistEnvelope.verify(row,source,knowledge.getValue(part.speaker)))
            require(proof.getBoolean("verifiedPositiveUse")&&!proof.getBoolean("diagnosticFailure"))
            val model=proof.getString("modelDigest");require(p.sha.matches(model)&&models[part.speaker].let{it==null||it==model})
            models[part.speaker]=model
            val m=NexusOriginalVoiceCorrection.measure(wave,Math.addExact(44L,Math.multiplyExact(start,3L*channels)),n,channels,signal::throwIfCanceled)
            require(m.nonzero>0&&m.clipped==0L)
            if(part.turn!=current){finish();require(part.turn==current+1&&!part.continued);current=part.turn;first=start;nonzero=0L;count=0}
            count++;nonzero=Math.addExact(nonzero,m.nonzero);end=Math.addExact(start,n);priorEnd=end
        }
        finish();require(spans.length()==turns.size&&end==frames&&models.size==scene.getJSONArray("actors").length()&&models.values.toSet().size==models.size)
        return JSONObject().put("schema",QUALIFIED).put("scene",p.digest(scene)).put("scriptDigest",p.digest(script(scene))).put("waveSha256",waveSha)
            .put("timelineChain",chain).put("frames",frames).put("sampleRate",rate).put("channels",channels).put("observedTurns",spans)
            .put("actualDistinctActorModels",JSONObject(models)).put("allNativeEnvelopeFragments",true).put("allPcmTurnsAudible",true).put("independentIdentityAccepted",false).put("independentQualityAccepted",false)
    }
    fun verified(record:JSONObject,scene:JSONObject):JSONObject{
        validate(scene);val q=record.getJSONObject("originalSceneQualification")
        require(record.getString("schema")==NexusVoiceDialoguePlan.POLICY&&p.uuid.matches(record.getString("originalInitiative"))&&p.same(record.getJSONObject("originalScene"),scene)&&
            record.getString("scriptDigest")==p.digest(script(scene))&&q.getString("schema")==QUALIFIED&&q.getString("scene")==p.digest(scene)&&
            q.getString("scriptDigest")==record.getString("scriptDigest")&&q.getString("waveSha256")==record.getString("waveSha256")&&
            q.getString("timelineChain")==record.getString("chain")&&q.getLong("frames")==record.getLong("frames")&&
            q.getInt("sampleRate")==record.getInt("sampleRate")&&q.getInt("channels")==record.getInt("channels")&&
            q.getBoolean("allNativeEnvelopeFragments")&&q.getBoolean("allPcmTurnsAudible")&&!q.getBoolean("independentIdentityAccepted")&&!q.getBoolean("independentQualityAccepted"))
        val actualActors=array(record.getJSONArray("actors"));val expectedActors=array(scene.getJSONArray("actors"))
        val models=q.getJSONObject("actualDistinctActorModels")
        require(record.getInt("speakers")==expectedActors.size&&actualActors.size==expectedActors.size&&models.length()==expectedActors.size&&
            models.keys().asSequence().map(models::getString).toSet().let{it.size==expectedActors.size&&it.all(p.sha::matches)})
        for(actor in expectedActors){val definition=actor.getJSONObject("definition");val name=definition.getJSONObject("character").getString("name")
            val source=actualActors.single{it.getString("name")==name}.getJSONObject("source")
            require(models.has(name)&&source.getString("profile")=="K05"&&source.getString("sha256")==actor.getString("sha256")&&source.getString("manifestChunk")==actor.getString("manifest"))}
        val turns=array(scene.getJSONArray("turns"));val observed=array(q.getJSONArray("observedTurns"));require(turns.size==observed.size&&record.getInt("turns")==turns.size)
        var end=0L
        for(i in turns.indices){val turn=turns[i];val row=observed[i];val n=turn.getJSONObject("narrative")
            require(row.getInt("turn")==i&&row.getString("speaker")==n.getJSONObject("character").getString("speaker")&&
                row.getString("identity")==turn.getJSONObject("voiceDefinition").getString("identity")&&row.getString("literalSha256")==n.getString("literalSha256")&&
                row.getLong("first")>=end&&row.getLong("end")>row.getLong("first")&&row.getInt("fragments")>0&&row.getLong("nonzeroSamples")>0);end=row.getLong("end")}
        require(end==record.getLong("frames"));return q
    }
}

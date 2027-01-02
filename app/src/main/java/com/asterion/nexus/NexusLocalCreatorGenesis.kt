package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import org.json.JSONArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** Locally authored, reproducible native exercises for the actual eight-role
 * E09 acquisition. This uses synthetic neutral raster/geometry/signal data,
 * never impersonates an owner-created personal lesson or consumes a held-out
 * user work. The existing typed teacher calculates all geometry and operator
 * observations from known exact marks. No imported configuration or weights. */
internal class NexusLocalCreatorGenesis private constructor(private val population:JSONObject,
    private val prepared:NexusCreatorPersonalLesson.Prepared,private val approval:NexusCreatorApproval,
    private val pin:NexusCreatorIntake.Pin):NexusForegroundIntake{
    override val profile="E09"
    override val job=pin.job
    override val binding=pin.binding
    override val maximumStorageBytes=approval.maximumStorageBytes
    override fun continuation()=JSONObject().put("schema","nexus.local-creator-laboratory/1")
        .put("job",job).put("binding",binding).put("population",population)
    override fun recheck(c:Context,signal:CancellationSignal){
        signal.throwIfCanceled()
        if(population.optBoolean("freshVerifiedSourceCourse"))require(NexusSelfTraining.creatorFreshSourceStillUnacquired(c)){
            "The Creator identity has acquired a different parent; retain this exact source for a new independently bound course."
        }
        val actual=restore(population,signal)
        require(actual.job==job&&actual.binding==binding&&actual.approval.sheetSha==approval.sheetSha)
    }
    private fun request(c:Context,signal:CancellationSignal,
                        graph:NexusCreatorIntake.Graph=NexusCreatorIntake.Graph.frozen(population)):JSONObject{
        recheck(c,signal)
        val raw=c.assets.open(graph.asset).use{it.readBytes()}
        if(graph==approval.graph)return NexusCreatorIntake.request(raw,prepared.media,approval,pin)
        // Recovering an older trained topology may require a different
        // graph for the exact same separately frozen held-out work. Do
        // not modify its teaching permission or feed it to acquisition.
        require(population.getBoolean("heldOut"))
        val recipe=NexusCreatorPersonalLesson.Recipe.read(population.getJSONObject("recipe"))
        require(graph.side==approval.graph.side&&graph.audioSamples==approval.graph.audioSamples){
            "A different observation topology requires its own independent retained holdout."
        }
        val evidence=fixture(population.getString("id"),true,graph)
        val owner=population.getString("owner")
        val operator=NexusExecutableKeys.retainedOperator().encoded
        require(hash(operator)==owner)
        val resealed=lesson.prepare(recipe,evidence.frames,evidence.audio,owner,true,population.optJSONObject("fullPair"),graph)
        val envelope=resealed.envelope(operator,NexusExecutableKeys.sign(p.utf8(resealed.signed)))
        val exact=NexusCreatorApproval.read(envelope,owner,System.currentTimeMillis(),envelopeCapacity())
        return NexusCreatorIntake.request(raw,resealed.media,exact,NexusCreatorIntake.inspect(resealed.media,exact))
    }
    override fun prepare(c:Context,signal:CancellationSignal):JSONObject{
        require(!population.getBoolean("heldOut")){"Sealed Creator exercises are never optimizer inputs."}
        return request(c,signal).also{request->
            exactSourceCourse()?.let{focus->
                val route=checkNotNull(NexusFullAcquisition.route("E09"))
                require(focus.getString("schema")=="nexus.creator-exact-source-course/1"&&
                    focus.getString("role")=="native-construction"&&
                    focus.getString("sourceSha256")==population.getJSONObject("fullPair").getString("sourceSha256")&&
                    p.sha.matches(focus.getString("parentRequest"))&&p.uuid.matches(focus.getString("parentJob"))&&
                    !population.has("correctiveFocus"))
                NexusCreatorLearningPriority.apply(request,"native-construction",route.roles,route.steps)
            }
            population.optJSONObject("correctiveFocus")?.let{focus->
                val role=focus.getString("role")
                require(focus.getString("comparisonSha256").let(p.sha::matches))
                val route=checkNotNull(NexusFullAcquisition.route("E09"))
                if(focus.has("plan"))NexusCreatorLearningPriority.schedule(request,role,route.roles,route.steps)
                else NexusCreatorLearningPriority.apply(request,role,route.roles,route.steps)
            }
        }
    }
    internal fun correctiveFocus():JSONObject?=population.optJSONObject("correctiveFocus")
    internal fun exactSourceCourse():JSONObject?=population.optJSONObject("exactSourceCourse")
    fun heldout(c:Context,signal:CancellationSignal,
                graph:NexusCreatorIntake.Graph=NexusCreatorIntake.Graph.frozen(population)):JSONObject{
        require(population.getBoolean("heldOut"))
        val source=request(c,signal,graph)
        val samples=source.getJSONArray("samples");source.remove("samples")
        val authority=source.getJSONObject("authority").put("partition","sealed").put("learningAllowed",false).put("sealedTruth",true)
        return JSONObject().put("schema","asterion.local-laboratory-holdout/1").put("profile","E09")
            .put("authority",p.copy(authority)).put("sourceRequest",source).put("samples",samples)
    }
    companion object{
        private val p=NexusCorpusProtocol
        private val lesson=NexusCreatorPersonalLesson
        private fun hash(raw:ByteArray)=NexusCreatorIntake.hash(raw)
        // The local full curriculum is not an imported short exercise.
        // Match the native signed request transport derived from the actual
        // process heap; native validates the model and exact working grant.
        fun envelopeCapacity():Int=NexusJournalWire.request
        private fun imageBytes(frame:IntArray):ByteArray=ByteBuffer.allocate(frame.size*4).order(ByteOrder.LITTLE_ENDIAN).apply{
            frame.forEach{putInt(it)}
        }.array()
        private data class Fixture(val frames:List<IntArray>,val audio:ByteArray,val points:List<NexusCreatorPersonalLesson.Point>,val cycles:Int,val amplitude:Double)
        private fun fixture(seed:String,sealed:Boolean,graph:NexusCreatorIntake.Graph):Fixture{
            val number=p.digest(seed+if(sealed)"/sealed" else "/construction")
            val side=graph.side;val marker=if(side==8)1 else 5
            // Preserve the exact old eight-pixel exercises for old signed
            // journals. Fresh detail acquisition uses the actual larger
            // native spatial/acoustic windows and more observed pixels.
            val y=if(side==8)number.take(2).toInt(16)%6+1
                else number.take(2).toInt(16)%(side-marker-1)+1
            val start=if(side==8)number.substring(2,4).toInt(16)%3
                else number.substring(2,4).toInt(16)%(side-marker-3)
            val color=0xff000000.toInt() or (number.substring(4,10).toInt(16) and 0xffffff) or 0x404040
            val bg=0xff000000.toInt()
            val points=(0 until 4).map{i->NexusCreatorPersonalLesson.Point(if(sealed)side-marker-start-i else start+i,y)}
            val frames=points.map{mark->IntArray(side*side){i->
                if(i%side in mark.x until mark.x+marker&&i/side in mark.y until mark.y+marker)color else bg}}
            val cycles=number.substring(10,12).toInt(16)%5+2
            val amplitude=0.15+number.substring(12,14).toInt(16)/1024.0
            val phase=number.substring(14,16).toInt(16)/256.0*2*PI
            val audio=ByteBuffer.allocate(NexusCreatorIntake.bytes(1,graph)).order(ByteOrder.LITTLE_ENDIAN).apply{
                for(channel in 0..1)for(i in 0 until graph.audioSamples)putFloat((amplitude*sin(2*PI*cycles*i/graph.audioSamples.toDouble()+phase)).toFloat())
            }.array()
            return Fixture(frames,audio,points,cycles,amplitude)
        }
        fun freeze(id:String,at:Long,maximum:Long,signal:CancellationSignal,heldOut:Boolean=false,fullPair:JSONObject?=null,
                   graph:NexusCreatorIntake.Graph=NexusCreatorIntake.Graph.LEGACY,measureEnvelope:Boolean=false):JSONObject{
            signal.throwIfCanceled();require(p.uuid.matches(id));NexusCreatorSpans.range(maximum)
            val actual=fixture(id,heldOut,graph);val held=fixture(id,!heldOut,graph)
            val roots=actual.frames.map{hash(imageBytes(it))}+hash(actual.audio)
            val reserved=hash(lesson.planes(held.frames,graph.side))
            require(reserved !in roots&&roots.distinct().size==5)
            val mark="dot-"+p.digest(id).take(6);val direction=if(heldOut)"left" else "right"
            val first=actual.points.first()
            val color=String.format(java.util.Locale.ROOT,"%06x",actual.frames.first()[first.y*graph.side+first.x] and 0xffffff)
            val recipe=NexusCreatorPersonalLesson.Recipe(roots.map{p.digest("local-analytic:$id:$it")},roots,reserved,
                graph.side,graph.side,actual.points,8,0,8000,NexusCreatorPersonalLesson.Basis.START,mark,
                "Track $mark from the first frame",if(graph.side==8)"One #$color dot at (${first.x},${first.y}) on black"
                    else "One #$color 5x5 marker at (${first.x},${first.y}) on black",
                "Stereo tone, ${actual.cycles} cycles in ${graph.audioSamples} samples, amplitude ${actual.amplitude}",
                "$mark moves one pixel $direction per frame on row ${first.y}",at,maximum,p.digest("local-creator-genesis:$id"))
            val operator=NexusExecutableKeys.operator().encoded;val owner=hash(operator)
            val prepared=lesson.prepare(recipe,actual.frames,actual.audio,owner,analyticLaboratory=true,fullPair=fullPair,graph=graph)
            if(measureEnvelope){
                // P-256 DER signatures occupy at most 72 bytes. Size the real
                // escaped signed envelope, including all six pairs and their
                // lineage, without requesting a signature or starting work.
                val envelopeBytes=prepared.envelope(operator,ByteArray(72)).size
                return JSONObject().put("envelopeBytes",envelopeBytes)
            }
            val envelope=prepared.envelope(operator,NexusExecutableKeys.sign(p.utf8(prepared.signed)))
            val frozen=JSONObject().put("schema","nexus.local-creator-laboratory/1").put("id",id)
                .put("recipe",recipe.wire()).put("owner",owner).put("heldOut",heldOut).put("envelope",envelope.toString(Charsets.UTF_8))
                .put("graphProfile",graph.id)
            fullPair?.let{frozen.put("fullPair",it)}
            restore(frozen,signal)
            return frozen
        }
        fun restore(population:JSONObject,signal:CancellationSignal):NexusLocalCreatorGenesis{
            signal.throwIfCanceled()
            require(population.getString("schema")=="nexus.local-creator-laboratory/1")
            val graph=NexusCreatorIntake.Graph.frozen(population)
            val id=population.getString("id");require(p.uuid.matches(id))
            val recipe=NexusCreatorPersonalLesson.Recipe.read(population.getJSONObject("recipe"))
            val heldOut=population.getBoolean("heldOut");val actual=fixture(id,heldOut,graph);val held=fixture(id,!heldOut,graph)
            require(recipe.roots==actual.frames.map{hash(imageBytes(it))}+hash(actual.audio)&&recipe.points==actual.points&&
                recipe.reserved==hash(lesson.planes(held.frames,graph.side)))
            val owner=population.getString("owner")
            require(hash(NexusExecutableKeys.retainedOperator().encoded)==owner){"Local Creator approval key changed."}
            val approval=NexusCreatorApproval.read(p.utf8(population.getString("envelope")),owner,System.currentTimeMillis(),envelopeCapacity())
            val prepared=lesson.prepare(recipe,actual.frames,actual.audio,owner,analyticLaboratory=true,fullPair=population.optJSONObject("fullPair"),graph=graph,
                checkpoint=approval.checkpoint)
            require(p.digest(prepared.signed)==approval.scopeSha&&approval.graph==graph)
            val pin=NexusCreatorIntake.inspect(prepared.media,approval)
            return NexusLocalCreatorGenesis(population,prepared,approval,pin)
        }
    }
}

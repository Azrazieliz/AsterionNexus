package com.asterion.nexus

import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln1p

/**
 * Narrow on-phone authoring for an owner's digital motion example. The
 * owner supplies the four frames, the landmark in each, the relationship,
 * timing, captions, instruction and sound. The projection below only
 * transcribes those observations to the existing fixed E09 curriculum.
 * It is not a K06 truth set, decoder, evaluation or issuer.
 */
internal object NexusCreatorPersonalLesson {
    private val p = NexusCorpusProtocol
    const val COUNT = 5 // Four consecutive frames, then one stereo recording.
    const val HOURS = 24
    const val DECLARATION = "I own these originals and annotations. The four frames are in order. The reserved original is from a different work and is not a teaching example."
    const val LIMITS = "Private digital Motion only. Four marked regions, sound excerpt, written instruction and annotations. No physical motion, voice identity, evaluation, publication or automatic approval."
    enum class Basis(val description:String) {
        START("Position relative to the first frame"),
        PREVIOUS("Movement since the previous frame")
    }
    data class Point(val x:Int,val y:Int)

    enum class Note(val title:String,val maximum:Int) {
        MARK("Moving detail",14),REQUEST("Request",90),IMAGE("Picture",150),
        SOUND("Sound",150),MOTION("Movement",150);

        fun problem(value:String):String? {
            if(value.isBlank())return "Add a short description for "+title.lowercase()+"."
            val bytes=p.utf8(value)
            if(bytes.size>maximum)return "Shorten this description ("+bytes.size+" of "+maximum+" bytes)."
            if(value!=value.trim() || bytes.toString(Charsets.UTF_8)!=value ||
                value.any { it.isISOControl() || Character.getType(it)==Character.FORMAT.toInt() })
                return "Use one line without hidden characters."
            return null
        }
    }

    /** No filenames, thumbnail, path or bytes of the excluded work. */
    data class Recipe(
        val addresses:List<String>, val roots:List<String>, val reserved:String, val width:Int, val height:Int,
        val points:List<Point>, val fps:Int, val audioMs:Long, val rate:Int, val basis:Basis, val marker:String,
        val instruction:String, val image:String, val sound:String, val motion:String,
        val start:Long, val maximum:Long, val origin:String
    ) {
        val end get() = Math.addExact(start,HOURS * 60L * 60 * 1000)
        init {
            require(addresses.size == COUNT && roots.size == COUNT && addresses.distinct() == addresses &&
                roots.distinct() == roots && reserved !in roots)
            require((addresses+roots+reserved+origin).all { p.sha.matches(it) && it.any { digit -> digit!='0' } })
            require(width >= 8 && height >= 8 && width.toLong()*height <= Int.MAX_VALUE/4L)
            require(points.size == 4 && points.all { it.x in 0 until width && it.y in 0 until height })
            if(points.distinct().size < 2) throw NexusCreatorLessonSet.Problem("Mark a point that moves between frames.")
            require(fps in 1..240 && audioMs in 0..134217727L && rate in 8000..192000)
            require(start > 0L && end < 9_007_199_254_740_991L)
            NexusCreatorSpans.range(maximum)
            for ((kind,s) in listOf(Note.MARK to marker,Note.REQUEST to instruction,
                Note.IMAGE to image,Note.SOUND to sound,Note.MOTION to motion)) {
                kind.problem(s)?.let{throw NexusCreatorLessonSet.Problem(kind.title+": "+it)}
            }
        }
        fun wire():JSONObject = JSONObject().put("schema","nexus.creator-personal-motion/1")
            .put("addresses",JSONArray(addresses)).put("originals",JSONArray(roots)).put("reserved",reserved)
            .put("width",width).put("height",height)
            .put("points",JSONArray().apply { points.forEach { put(JSONArray().put(it.x).put(it.y)) } })
            .put("fps",fps).put("audioMs",audioMs).put("rate",rate).put("basis",basis.name)
            .put("marker",marker).put("instruction",instruction).put("image",image).put("sound",sound)
            .put("motion",motion).put("start",start).put("maximum",maximum).put("origin",origin).put("declaration",DECLARATION)
        companion object {
            fun read(o:JSONObject):Recipe {
                fun texts(key:String) = List(COUNT) { o.getJSONArray(key).getString(it) }
                val rows=o.getJSONArray("points")
                val result=Recipe(texts("addresses"),texts("originals"),o.getString("reserved"),o.getInt("width"),
                    o.getInt("height"),List(4){ Point(rows.getJSONArray(it).getInt(0),rows.getJSONArray(it).getInt(1)) },
                    o.getInt("fps"),o.getLong("audioMs"),o.getInt("rate"),Basis.valueOf(o.getString("basis")),
                    o.getString("marker"),o.getString("instruction"),o.getString("image"),o.getString("sound"),
                    o.getString("motion"),o.getLong("start"),o.getLong("maximum"),o.getString("origin"))
                require(p.same(o,result.wire()))
                return result
            }
        }

        private fun origin(i:Int) = points[if (i==0 || basis==Basis.START) 0 else i-1]
        fun movement() = points.indices.drop(1).map { i ->
            Point(points[i].x-origin(i).x,points[i].y-origin(i).y)
        }

        /** Literal, ordered mark locations and observed time, in screen
         * coordinates only. No pose, depth, physical contact or calibration. */
        internal fun geometry(side:Int=8):String {
            val label=listOf(1)+p.utf8(marker).map { (it.toInt() and 255)+8 }+2
            val labels=JSONArray()
            val fields=JSONArray()
            val adjacency=JSONArray()
            for ((i,at) in points.withIndex()) {
                (label+List(16-label.size){0}).forEach { labels.put(it) }
                val left=(at.x-side/2).coerceIn(0,width-side)
                val top=(at.y-side/2).coerceIn(0,height-side)
                val from=origin(i)
                for(value in listOf(at.x,at.y,width,height,from.x,from.y,at.x-from.x,at.y-from.y,
                    left,top,left+side,top+side,at.x-left,at.y-top,i,fps)) fields.put(value)
                for(j in points.indices)adjacency.put(if(j==i-1 || j==i+1) 1 else 0)
            }
            return literal(JSONObject().put("labels",labels).put("fields",fields).put("adjacency",adjacency)
                .put("valid",JSONArray(listOf(1,1,1,1))))
        }
    }

    internal fun literal(o:JSONObject)=Json.parseToJsonElement(p.canonical(o)).toString()
    private fun sha(bytes:ByteArray)=NexusCreatorIntake.hash(bytes)

    /** An attached native observation window, not a resized picture or
     * feature vector. Pixels have the exact signed graph window extent. */
    internal fun planes(frames:List<IntArray>,side:Int=8):ByteArray {
        require(frames.size==1 || frames.size==4)
        val area=Math.multiplyExact(side,side)
        require(frames.all { it.size==area && it.all { argb -> argb ushr 24 == 255 } })
        return ByteBuffer.allocate(Math.multiplyExact(frames.size*16,area)).order(ByteOrder.LITTLE_ENDIAN).apply {
            for(shift in listOf(16,8,0,24)) for(frame in frames) for(pixel in frame)
                putFloat(((pixel ushr shift and 255)/127.5-1.0).toFloat())
        }.array()
    }

    private fun construction(name:String):JSONObject {
        fun scalar(i:Int,value:String)=JSONObject().put("id",i).put("kind","string").put("value",value)
        val root=JSONObject().put("id",0).put("kind","object").put("entries",JSONArray()
            .put(JSONObject().put("key","derivative").put("value",1))
            .put(JSONObject().put("key","name").put("value",2)))
        return JSONObject().put("derivative","K06").put("root",0)
            .put("nodes",JSONArray().put(root).put(scalar(1,"K06")).put(scalar(2,name)))
    }

    /** One observed operation on two 3×2 coordinate arrays. Project the
     * first four structural obligations and actual byte counts in the
     * established operator convention. There are no parameter slots. */
    private fun induction(answer:String):JSONObject {
        val count=p.utf8(answer).size+1
        require(count in 2..256)
        val family=NexusCreatorOperator.observedSubtractionFamily()
        fun labels(row:List<Number>)=JSONArray().apply {
            for(i in 0 until 256)for(value in row)put(if(i<count)value else 0)
        }
        val bytes=3*2*4.0
        return JSONObject().put("family",JSONArray(List(256){if(it<count)family else -100}))
            .put("obligations",labels(listOf(1,0,0,1)))
            .put("parameters",labels(List(8){0}))
            .put("resource_prediction",labels(listOf(ln1p(bytes*2),ln1p(bytes),0)))
    }

    /** The same literal assembly runs at review and on every authorized
     * reopen. No external JSON, teacher, parameter or truth enters it. */
    class Prepared(val signed:String,val media:List<NexusCreatorIntake.Source>) {
        fun envelope(publicKey:ByteArray,proof:ByteArray):ByteArray = p.utf8(literal(JSONObject()
            .put("schema","nexus.initial-creator-approval/1").put("signed",signed)
            .put("ownerSpkiHex",p.hex(publicKey)).put("signatureDerHex",p.hex(proof))))
    }

    internal fun prepare(r:Recipe, frames:List<IntArray>, audio:ByteArray, owner:String, analyticLaboratory:Boolean=false,
                         fullPair:JSONObject?=null,graph:NexusCreatorIntake.Graph=NexusCreatorIntake.Graph.LEGACY,
                         checkpoint:Int=if(graph.detailObservation)1 else 4):Prepared {
        require(checkpoint==4||checkpoint==1&&graph.detailObservation)
        require(fullPair==null||analyticLaboratory)
        require(frames.size==4 && audio.size==NexusCreatorIntake.bytes(1,graph)&&r.width>=graph.side&&r.height>=graph.side)
        require(p.sha.matches(owner))
        val roots=r.roots
        val raw=listOf(planes(listOf(frames.first()),graph.side),audio,planes(frames,graph.side))
        val scene=r.geometry(graph.side)
        val work=p.digest(JSONObject().put("frames",JSONArray(roots.take(4))).put("clock",r.fps))
        val identity=p.digest(JSONObject().put("work",work).put("mark",r.marker))
        val receipt=if(analyticLaboratory)p.digest(JSONObject().put("kind","asterion-developed-analytic-motion-exercise")
            .put("work",work).put("identity",identity).put("originals",JSONArray(roots)).put("reserved",r.reserved).put("owner",owner))
            else p.digest(r.wire().put("owner",owner))
        val literals=linkedMapOf<String,String>()
        val topics=listOf("K06:"+r.instruction,"Measure "+r.marker+" in pixels",
            "First frame: "+r.marker,"Sound for "+r.marker,"Motion of "+r.marker,
            "Track "+r.marker,r.instruction,"Playback for "+r.marker)
        val movement=JSONArray().apply { r.movement().forEach { put(JSONArray().put(it.x).put(it.y)) } }
        val answers=listOf(construction(r.marker),
            JSONObject().put("op","sub").put("basis",r.basis.name).put("deltaPx",movement),
            JSONObject().put("image",r.image),JSONObject().put("sound",r.sound),
            JSONObject().put("motion",r.motion),
            JSONObject().put("landmark",r.marker).put("screenPx",
                JSONArray().apply { r.points.forEach { put(JSONArray().put(it.x).put(it.y)) } }),
            JSONObject().put("intent",r.motion),
            JSONObject().put("reference",r.basis.name).put("operator","sub").put("frames",r.points.size)
                .put("fps",r.fps).put("space","screen-pixels").put("mark",r.marker))
        for((i,role) in NexusCreatorIntake.roles.withIndex()){
            if(i==0&&fullPair?.has("pairs")==true){
                val pairs=JSONArray()
                NexusCreatorFullPair.rows(fullPair).forEach{row->
                    val pair=Json.parseToJsonElement(row.getString("pair")) as kotlinx.serialization.json.JsonObject
                    require((pair.getValue("schema") as kotlinx.serialization.json.JsonPrimitive).content=="asterion.creator-construction-pair/1")
                    pairs.put(JSONObject().put("brief",pair.getValue("context").toString())
                        .put("answer",pair.getValue("tree").toString()).put("sourceSha256",row.getString("sourceSha256"))
                        .put("workSha256",row.getString("workSha256")).put("receiptSha256",row.getString("receiptSha256")))
                }
                literals[role]=literal(JSONObject().put("schema",NexusCreatorFullPair.BUNDLE).put("role",role).put("pairs",pairs))
                continue
            }
            if(i==0&&fullPair!=null){
                val pair=Json.parseToJsonElement(fullPair.getString("pair")).let{it as kotlinx.serialization.json.JsonObject}
                val schema=(pair.getValue("schema") as kotlinx.serialization.json.JsonPrimitive).content
                require(schema in setOf("asterion.creator-construction-pair/1",NexusCreatorScopedFeedback.PAIR))
                // Preserve exact scalar type (including integral-valued f64)
                // and Unicode. Native code performs its own canonical encode.
                val lesson=JSONObject().put("schema",if(schema==NexusCreatorScopedFeedback.PAIR)NexusCreatorScopedFeedback.LESSON else "asterion.creator-full-construction-lesson/2").put("role",role)
                    .put("brief",pair.getValue("context").toString()).put("answer",pair.getValue("tree").toString())
                if(schema==NexusCreatorScopedFeedback.PAIR)lesson.put("scope",pair.getValue("scope").toString())
                literals[role]=literal(lesson)
                continue
            }
            val answer=literal(answers[i])
            if (p.utf8(answer).size>=256) throw NexusCreatorLessonSet.Problem("Shorten the description for "+role+".")
            val lesson=JSONObject().put("schema","asterion.creator-lesson/1").put("role",role)
                .put("brief",topics[i]).put("answer",answer)
            when(i) {
                1->lesson.put("induction",induction(answer))
                in 2..4->lesson.put("source",NexusCreatorIntake.mediaDescription(i-2,raw[i-2],graph))
                5->lesson.put("source",scene)
            }
            literals[role]=literal(lesson)
        }
        val media=NexusCreatorIntake.media.mapIndexed { i,role ->
            val reference=when(i){0->r.addresses.first();1->r.addresses.last();else->p.digest(JSONArray(r.addresses.take(4)).toString())}
            NexusCreatorIntake.Source("nexus.private-motion:$role:$reference",raw[i])
        }
        val selection=JSONArray()
        fun observe(role:String,digest:String,lineage:List<String>) {
            val sources=lineage.distinct()
            selection.put(JSONObject().put("role",role).put("sha256",digest)
                .put("source",sources.firstOrNull() ?: digest).put("identity",identity).put("work",work)
                .put("lineage",JSONArray(sources.filterNot { it==digest })).put("rightsReceipt",receipt))
        }
        val sourceHashes=raw.map(::sha)+listOf(p.digest(scene),p.digest(r.instruction))
        for((i,role) in NexusCreatorIntake.roles.withIndex()){
            val lineage=when(i){
                0,6->listOf(sourceHashes[4])
                2->listOf(roots.first(),sourceHashes[0])
                3->listOf(roots.last(),sourceHashes[1])
                4->roots.take(4)+sourceHashes[2]
                else->roots.take(4)+sourceHashes[3]
            }
            if(i==0&&fullPair!=null){
                val pairRoot=fullPair.getString("sourceSha256");val pairWork=fullPair.getString("workSha256")
                require(p.sha.matches(pairRoot)&&p.sha.matches(pairWork))
                val digest=p.digest(literals.getValue(role))
                selection.put(JSONObject().put("role",role).put("sha256",digest).put("source",pairRoot)
                    .put("identity",pairRoot).put("work",pairWork)
                    .put("lineage",if(fullPair.has("pairs"))JSONArray((listOf(pairRoot)+NexusCreatorFullPair.rows(fullPair).flatMap{
                        listOf(it.getString("sourceSha256"),it.getString("workSha256"))
                    }).distinct()) else JSONArray().put(pairRoot)).put("rightsReceipt",fullPair.getString("receiptSha256")))
            }else observe(role,p.digest(literals.getValue(role)),lineage)
        }
        observe("image",sourceHashes[0],listOf(roots.first()))
        observe("audio",sourceHashes[1],listOf(roots.last()))
        observe("video",sourceHashes[2],roots.take(4))
        observe("geometry",sourceHashes[3],roots.take(4))
        observe("text",sourceHashes[4],emptyList())
        val held=JSONObject().put("sha256",r.reserved).put("source",r.reserved)
            .put("identity",r.reserved).put("work",r.reserved).put("lineage",JSONArray()).put("rightsReceipt",receipt)
        val request=JSONObject().put("schema","nexus.initial-creator-selection/1").put("profile","E09")
            .put("ownerSpkiPin",owner).put("scope","unsealed-private-creator-construction-and-study-retention")
            .put("template",graph.sha).put("selection",selection).put("lessons",JSONObject(literals))
            .put("heldOut",JSONArray().put(held)).put("notBeforeUtcMs",r.start).put("expiresAtUtcMs",r.end)
            .put("boundaries",if(analyticLaboratory)"Independently authored analytic motion warm-up; exact generated raster, signal and coordinate observations. No general Creator quality established." else LIMITS).put("steps",16).put("checkpoint",checkpoint).put("maximumStorageBytes",r.maximum)
        return Prepared(literal(request),media)
    }
}

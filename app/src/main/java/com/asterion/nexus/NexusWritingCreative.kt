package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Owner-selected creative dimensions. Genre is not a quality grade or a
 * methodology score. These inputs are retained with the actual manuscript. */
internal object NexusWritingCreative {
    enum class Kind(val wire:String,val title:String,val defaultSections:Int,val direction:String){
        NOVEL("light-novel","Light novel",8,"Write literary prose with a coherent narrative, distinct character voices and scene development."),
        LYRICS("lyrics","Lyrics",1,"Write original song lyrics with expressive language and coherent verse/chorus structure where appropriate; output words only."),
        GAME("game-script","Game script",4,"Write an actionable game scene script, with distinct speakers, dialogue, scene direction and narrative consequences."),
        DIALOGUE("dialogue","Dialogue",1,"Write original expressive dialogue with distinct speakers, continuity, intention and response; use the language appropriate to the work.");
        companion object { fun read(wire:String)=entries.single{it.wire==wire} }
    }
    val suggestedGenres=listOf("Fantasy","Adventure","Romance","Mystery","Comedy","Drama","Horror","Science fiction","Action","Slice of life","Tragedy","Thriller")
    private val fields=listOf("profile","namespace","revision","sha256","bytes","manifestChunk")
    fun source(row:JSONObject)=JSONObject().also{pin->fields.forEach{pin.put(it,row.get(it))};require(pin.getString("profile") in setOf("K01","K02","K03"))}
    data class Source(val profile:String,val namespace:String,val revision:String,val sha:String,val bytes:Long,val manifest:String){
        init{require(profile in setOf("K01","K02","K03")&&NexusCorpusProtocol.uuid.matches(namespace)&&
            listOf(revision,sha,manifest).all{NexusCorpusProtocol.sha.matches(it)}&&bytes>0L)}
        fun wire()=JSONObject().put("profile",profile).put("namespace",namespace).put("revision",revision).put("sha256",sha).put("bytes",bytes).put("manifestChunk",manifest)
        companion object{fun read(row:JSONObject)=Source(row.getString("profile"),row.getString("namespace"),row.getString("revision"),row.getString("sha256"),row.getLong("bytes"),row.getString("manifestChunk"))}
    }
    data class Request(val kind:Kind,val genres:List<String>,val idea:String,val sections:Int,val sources:List<Source>,
                       val creation:String?=null,val authoredTitle:String?=null,val continuity:NexusWritingSequence.Parent?=null){
        init{
            require(sections>0&&genres.all{it.isNotBlank()&&it==it.trim()}&&genres.map{it.lowercase(java.util.Locale.ROOT)}.distinct().size==genres.size)
            require(sources.map{it.namespace}.distinct().size==sources.size)
            require(creation==null||NexusCorpusProtocol.uuid.matches(creation))
            require(authoredTitle==null||authoredTitle.isNotBlank())
        }
        fun wire()=JSONObject().put("schema","nexus.writing-creative/1").put("kind",kind.wire).put("genres",JSONArray(genres))
            .put("idea",idea).put("sections",sections).put("sources",JSONArray(sources.map{it.wire()})).apply{
                creation?.let{put("creation",it)};authoredTitle?.let{put("authoredTitle",it)};continuity?.let{put("continuity",it.json())}
            }
        fun brief()=buildString{
            append(kind.direction)
            if(genres.isNotEmpty())append("\nGenres: ").append(genres.joinToString(", "))
            if(idea.isNotBlank())append("\nCreative intent: ").append(idea)
        }
        fun opening()=brief()+"\nBegin the actual work."
        fun outlineBrief()=brief()+"\nPlan the work, with $sections ordered writing sections; output a concise direction for the opening section, not the finished prose or lyrics."
        fun outlineDirection(number:Int)= "Plan section $number of $sections. Develop the preceding plan, retain established details, and give the next distinct section's direction only."+(if(number==sections)" Bring the planned work to an appropriate conclusion." else "")
        companion object{fun read(row:JSONObject):Request{
            require(row.getString("schema")=="nexus.writing-creative/1")
            val genres=row.getJSONArray("genres");val sources=row.getJSONArray("sources")
            return Request(Kind.read(row.getString("kind")),List(genres.length()){genres.getString(it)},row.getString("idea"),row.getInt("sections"),List(sources.length()){Source.read(sources.getJSONObject(it))},
                row.optString("creation").takeIf{it.isNotBlank()},row.optString("authoredTitle").takeIf{it.isNotBlank()},row.optJSONObject("continuity")?.let{NexusWritingSequence.Parent.read(it)})
        }}
    }
    data class Outline(val literal:String,val operation:String,val captured:String,val digest:String,val complete:Boolean,
                       val earlier:List<NexusWritingMemory.Excerpt> = emptyList(),val textSpecialistReceipt:String?=null,
                       val narrativeObservation:String?=null,val narrativeAgenda:String?=null,val planningPolicy:String?=null){
        init{require(literal.isNotBlank()&&NexusCorpusProtocol.digest(literal)==digest&&listOf(operation,captured,digest).all{NexusCorpusProtocol.sha.matches(it)}&&
            earlier.map{it.section}==earlier.map{it.section}.distinct().sorted())
            require(planningPolicy==null||planningPolicy in setOf("acquired-outline-context/2","acquired-outline-context/3","acquired-outline-context/4"))
            narrativeObservation?.let{raw->
                val actual=JSONObject(raw)
                require(planningPolicy!=null&&actual.getString("schema")=="asterion.writing-narrative-observation/1"&&actual.getString("literalSha256")==digest&&
                    !actual.getBoolean("canonicalWrite")&&!actual.getBoolean("independentAcceptance"))
            }
        }
        fun wire()=JSONObject().put("literal",literal).put("operationDigest",operation).put("capturedSha256",captured).put("literalSha256",digest).put("complete",complete).apply{
            if(earlier.isNotEmpty())put("earlierContinuity",JSONArray(earlier.map{pin->JSONObject().put("section",pin.section).put("sourceSha256",pin.sourceSha256)
                .put("startByte",pin.startByte).put("bytes",pin.bytes).put("excerptSha256",pin.excerptSha256)}))
            textSpecialistReceipt?.let{put("textSpecialistRouting",JSONObject(it))}
            narrativeObservation?.let{put("narrativeObservation",JSONObject(it))}
            narrativeAgenda?.let{put("narrativeAgenda",JSONObject(it))}
            planningPolicy?.let{put("planningPolicy",it)}
        }
        fun verifyEarlier(previous:List<Outline>){
            earlier.forEach{pin->
                require(pin.section in 2 until previous.size)
                val source=previous[pin.section-1];pin.verify(source.literal,source.digest)
            }
        }
        companion object{
            fun excerpts(rows:JSONArray?):List<NexusWritingMemory.Excerpt> = if(rows==null)emptyList()else List(rows.length()){i->
                val pin=rows.getJSONObject(i);NexusWritingMemory.Excerpt(pin.getInt("section"),pin.getString("sourceSha256"),
                    pin.getInt("startByte"),pin.getInt("bytes"),pin.getString("excerptSha256"))
            }
            fun read(row:JSONObject)=Outline(row.getString("literal"),row.getString("operationDigest"),row.getString("capturedSha256"),row.getString("literalSha256"),row.getBoolean("complete"),excerpts(row.optJSONArray("earlierContinuity")),row.optJSONObject("textSpecialistRouting")?.let(NexusCorpusProtocol::canonical),
                row.optJSONObject("narrativeObservation")?.let(NexusCorpusProtocol::canonical),row.optJSONObject("narrativeAgenda")?.let(NexusCorpusProtocol::canonical),
                row.optString("planningPolicy").takeIf{it.isNotBlank()})
        }
    }
    fun genres(raw:String)=raw.split(',','\n').map(String::trim).filter(String::isNotEmpty).distinctBy{it.lowercase(java.util.Locale.ROOT)}
    fun productionBrief(request:Request,outline:List<Outline>):String {
        require(outline.size==request.sections||request.sections==1&&outline.isEmpty())
        return request.opening()+(outline.firstOrNull()?.let{"\nOpening plan: ${it.literal}"}?:"")
    }
}

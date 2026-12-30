package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/** Scope is an authored fictional original musical project, never a claim
 * about a real performer, vocal identity, protected score or owner taste. */
internal object NexusOriginalMusicDirection {
    private val p=NexusCorpusProtocol
    const val POLICY="nexus.original-musical-identity/1"
    data class Arrangement(val name:String,val character:String,val bpm:Int,val beats:Int,val bars:Int,val roles:List<String>)
    const val REQUEST="Supply only independently authored private arrangement-control metadata for the intended original work, not its lyrics, artistic prose or a language requirement. Use these internal field labels; values, roles and names may use any language:  Musical identity: [invented name], Identity character: [broad expressive direction], Tempo BPM: [integer 30–300], Beats per bar: [integer 1–16], Bars: [positive integer], and one Part: [independent acoustic role] line for each of at least two parts. No existing artist, recording or melody."
    /** These controls are authored, not guessed from a few matching words.
     * Missing or conflicting values mean that exact clock is not established. */
    fun parse(text:String):Arrangement?{
        val fields=linkedMapOf<String,MutableList<String>>()
        val accepted=setOf("musical identity","identity character","tempo bpm","beats per bar","bars","part")
        for(line in text.lineSequence()){
            val key=line.substringBefore(':').trim().lowercase(java.util.Locale.ROOT)
            if(key !in accepted||':' !in line)continue
            val value=line.substringAfter(':').trim();if(value.isBlank())return null
            fields.getOrPut(key){mutableListOf()}.add(value)
        }
        fun one(key:String)=fields[key]?.singleOrNull()
        fun number(key:String)=one(key)?.takeIf{it.all(Char::isDigit)}?.toIntOrNull()
        val name=one("musical identity")?:return null;val character=one("identity character")?:return null
        val bpm=number("tempo bpm")?.takeIf{it in 30..300}?:return null
        val beats=number("beats per bar")?.takeIf{it in 1..16}?:return null
        val bars=number("bars")?.takeIf{it>0}?:return null
        val roles=fields["part"]?.toList()?:return null
        if(roles.size<2||roles.map{it.lowercase(java.util.Locale.ROOT)}.distinct().size!=roles.size)return null
        return Arrangement(name,character,bpm,beats,bars,roles)
    }
    fun definition(project:String,work:String,brief:String,arrangement:Arrangement,authoredLiteral:String=brief):JSONObject{
        val body=JSONObject().put("policy",POLICY).put("project",project).put("originWork",work)
            .put("name",arrangement.name).put("character",arrangement.character).put("briefSha256",p.digest(brief)).put("authorshipSha256",p.digest(authoredLiteral))
            .put("authoredOriginal",true).put("independentlyRecognizedArtist",false)
        return body.put("id",p.digest(body))
    }
    fun context(definition:JSONObject,previous:JSONObject?=null):JSONObject{
        val body=p.copy(definition).apply{remove("id")}
        require(body.keys().asSequence().toSet()==setOf("policy","project","originWork","name","character","briefSha256","authorshipSha256","authoredOriginal","independentlyRecognizedArtist")&&
            definition.getString("id")==p.digest(body)&&body.getString("policy")==POLICY&&body.getBoolean("authoredOriginal")&&
            !body.getBoolean("independentlyRecognizedArtist")&&body.getString("name").isNotBlank()&&body.getString("character").isNotBlank()&&
            p.sha.matches(body.getString("briefSha256"))&&p.sha.matches(body.getString("authorshipSha256")))
        previous?.let{validateObservation(it)}
        return JSONObject().put("policy",POLICY).put("definition",definition).apply{previous?.let{put("previous",it)}}
    }
    fun checkContext(row:JSONObject):JSONObject{
        require(row.getString("policy")==POLICY)
        require(p.same(row,context(row.getJSONObject("definition"),row.optJSONObject("previous"))))
        return row
    }
    /** Only aggregate noninvertible measurements made from exact generated
     * ensemble role observations. Never include a note, waveform, ordered
     * event series, copied text, or the previous arrangement's score. */
    fun observe(rows:JSONArray,ends:LongArray,mix:String,plan:String):JSONObject{
        require(rows.length()==ends.size&&ends.isNotEmpty()&&p.sha.matches(mix)&&p.sha.matches(plan))
        var first=0L;var energy=0.0;var low=Double.POSITIVE_INFINITY;var high=0.0;val bands=DoubleArray(3);var mass=0.0
        val sources=JSONArray()
        for(i in ends.indices){
            val row=rows.getJSONObject(i);val count=ends[i]-first;first=ends[i]
            val e=row.getDouble("occupiedEnergy");require(row.getInt("section")==i&&count>0&&e.isFinite()&&e>=0.0)
            val rms=sqrt(e);low=minOf(low,rms);high=maxOf(high,rms);energy+=count*e
            val source=row.getString("evidenceDigest");require(p.sha.matches(source));sources.put(source)
            row.optJSONArray("bandOccupancy")?.let{v->
                require(v.length()==3);val weight=e*count
                for(n in bands.indices){val x=v.getDouble(n);require(x.isFinite()&&x in 0.0..1.0);bands[n]+=weight*x}
                mass+=weight
            }
        }
        val body=JSONObject().put("schema","nexus.original-musical-observation/1").put("mixSha256",mix).put("planSha256",plan)
            .put("sourceReceiptDigest",p.digest(JSONObject().put("sources",sources))).put("frames",ends.last())
            .put("roleEnergyRms",sqrt(energy/ends.last())).put("relativeContrast",if(high>0)(high-low)/high else 0.0)
            .put("independentIdentityAccepted",false).put("orderedAudioRetained",false)
        if(mass>0.0)body.put("bandOccupancy",JSONArray(bands.map{(it/mass).coerceIn(0.0,1.0)}))
        return body.put("digest",p.digest(body))
    }
    fun validateObservation(row:JSONObject){
        val body=p.copy(row).apply{remove("digest")}
        val fields=setOf("schema","mixSha256","planSha256","sourceReceiptDigest","frames","roleEnergyRms","relativeContrast","independentIdentityAccepted","orderedAudioRetained")
        require(body.keys().asSequence().toSet()==fields+(if(body.has("bandOccupancy"))setOf("bandOccupancy")else emptySet())&&
            row.getString("digest")==p.digest(body)&&row.getString("schema")=="nexus.original-musical-observation/1"&&
            listOf("mixSha256","planSha256","sourceReceiptDigest").all{p.sha.matches(row.getString(it))}&&row.getLong("frames")>0&&
            row.getDouble("roleEnergyRms").let{it.isFinite()&&it>=0.0}&&row.getDouble("relativeContrast").let{it in 0.0..1.0}&&
            !row.getBoolean("independentIdentityAccepted")&&!row.getBoolean("orderedAudioRetained"))
        row.optJSONArray("bandOccupancy")?.let{require(it.length()==3&&(0 until 3).all{n->it.getDouble(n) in 0.0..1.0})}
    }
    fun guidance(row:JSONObject):String{
        checkContext(row)
        val definition=row.getJSONObject("definition")
        return buildString{
            append("\nOriginal project musical character: ").append(definition.getString("character"))
            row.optJSONObject("previous")?.let{source->
                append(". Earlier original ensemble aggregate contrast ").append(String.format(java.util.Locale.ROOT,"%.2f",source.getDouble("relativeContrast")))
                source.optJSONArray("bandOccupancy")?.let{a->
                    append(", low/middle/high relative band energy ").append((0 until 3).joinToString("/"){String.format(java.util.Locale.ROOT,"%.2f",a.getDouble(it))})
                }
                append("; develop fresh independent music, do not reproduce the earlier score or recording")
            }
        }
    }
}

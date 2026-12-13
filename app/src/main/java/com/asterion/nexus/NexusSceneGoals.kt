package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** The text encoder receives only the natural language brief. Named swatches
 * bind observable parts to explicit spatial and artistic requirements. */
internal object NexusSceneGoals {
    const val help="Optional lines after the brief, e.g.\n@part arch aa2233 ring\n@part moon ffeebb any\n@moon inside arch\nShapes: any, tall, wide, solid, ring. Relations: left, above, inside, touch, larger, focus, or @a bridge b c (b joins a to c). Use distinct RGB swatches. Part matches are visual hypotheses."
    fun parse(brief:String):JSONObject{
        val lines=brief.lines().map{it.trim()}
        val words=lines.filter{it.startsWith("@")}.map{it.drop(1).split(Regex("\\s+"))}
        val text=if(words.isEmpty())brief else lines.filterNot{it.startsWith("@")}.joinToString("\n").trim()
        require(text.isNotBlank()&&words.size<=44)
        val names=mutableListOf<String>()
        val parts=JSONArray()
        for(row in words.filter{it.first()=="part"}){
            require(row.size==4&&row[1].matches(Regex("[a-zA-Z0-9_-]{1,32}"))&&row[1]!="part"&&row[1] !in names&&
                row[2].matches(Regex("[a-fA-F0-9]{6}"))&&row[3] in setOf("any","tall","wide","solid","ring")){help}
            names.add(row[1])
            parts.put(JSONObject().put("name",row[1]).put("rgb",row[2]).put("shape",row[3]))
        }
        val links=JSONArray()
        for(row in words.filterNot{it.first()=="part"}){
            require(row.size>=3&&row[1] in setOf("left","above","inside","touch","larger","focus","bridge")&&
                row.size==(if(row[1]=="bridge")4 else 3)){help}
            val ids=row.filterIndexed{i,_->i!=1}.map{names.indexOf(it)}
            require(-1 !in ids&&ids.distinct()==ids){help}
            val link=JSONArray().put(ids[0]).put(row[1]).put(ids[1])
            if(ids.size==3)link.put(ids[2])
            links.put(link)
        }
        require(parts.length()<=12&&links.length()<=32)
        // Reject inconsistent strict orders, including transitive cycles.
        for(kind in listOf("left","above","larger","inside","focus")){
            val reach=Array(names.size){BooleanArray(names.size)}
            for(i in 0 until links.length()){
                val e=links.getJSONArray(i)
                if(e.getString(1)==kind)reach[e.getInt(0)][e.getInt(2)]=true
            }
            for(k in names.indices)for(i in names.indices)for(j in names.indices)
                if(reach[i][k]&&reach[k][j])reach[i][j]=true
            require(names.indices.none{reach[it][it]}){"Contradictory $kind relationships"}
        }
        return JSONObject().put("parts",parts).put("links",links).put("text",text)
    }
    fun changes(a:JSONObject,z:JSONObject):JSONObject{
        val old=a.getJSONObject("errors");val next=z.getJSONObject("errors")
        val wins=JSONArray();val losses=JSONArray()
        for(k in (old.keys().asSequence().toSet()+next.keys().asSequence().toSet()).sorted()){
            // A disappearing part has its own hard absence error. Never
            // award a gain for its now unobservable attributes.
            if(!old.has(k)||!next.has(k))continue
            val d=old.getDouble(k)-next.getDouble(k)
            val band=when(k.substringBefore('/')){"absent"->0.0;"swatch"->0.012;else->0.025}
            if(d>band)wins.put(k)
            if(d< -band)losses.put(k)
        }
        if(z.getDouble("saturationBoundary")>a.getDouble("saturationBoundary")+0.03)losses.put("clipping risk")
        if(z.getJSONArray("ambiguous").length()>a.getJSONArray("ambiguous").length())losses.put("ambiguous supports")
        for(i in 0..2)if(a.getJSONArray("scales").getDouble(i)>0.025&&
            z.getJSONArray("scales").getDouble(i)<0.45*a.getJSONArray("scales").getDouble(i))losses.put("scale collapse/$i")
        return JSONObject().put("gains",wins).put("losses",losses)
            .put("prefer",wins.length()>0&&losses.length()==0&&z.getJSONArray("ambiguous").length()==0)
    }
    fun summary(r:JSONObject):String{
        val errors=r.getJSONObject("errors")
        val findings=errors.keys().asSequence().filter{errors.getDouble(it)>0.025}.sorted().map{
            it+" "+String.format(java.util.Locale.ROOT,"%.3f",errors.getDouble(it))
        }.joinToString(", ")
        return "Part indices start at 0. Ambiguous "+r.getJSONArray("ambiguous")+
            " · residuals "+findings.ifEmpty{"none above 0.025"}+
            "\nFine to broad contrast "+r.getJSONArray("scales")+"\nAnatomy, meaning and artistic merit need review."
    }
}

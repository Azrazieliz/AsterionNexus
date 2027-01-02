package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*

/** The text encoder receives only the natural language brief. Named swatches
 * bind observable parts to explicit spatial and artistic requirements. */
internal object NexusSceneGoals {
    const val help="Optional lines after the brief, e.g.\n@part arch aa2233 ring\n@part moon ffeebb any\n@moon inside arch\nShapes: any, tall, wide, solid, ring. Relations: left, above, inside, touch, larger, focus, complement, @a bridge b c (b joins a to c), @a hinge b c (two arms meet at b), or @a path b c (decreasing emphasis). Use distinct RGB swatches. Matching signed Knowledge can add observed relations by part name. Part matches are visual hypotheses."
    fun parse(brief:String,independent:Boolean=false):JSONObject{
        val lines=brief.lines().map{it.trim()}
        val words=lines.filter{it.startsWith("@")}.map{it.drop(1).split(Regex("\\s+"))}
        val text=if(words.isEmpty())brief else lines.filterNot{it.startsWith("@")}.joinToString("\n").trim()
        require((text.isNotBlank()||independent&&words.isEmpty())&&words.size<=44)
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
            require(row.size>=3&&row[1] in setOf("left","above","inside","touch","larger","focus","bridge","path","complement","hinge")&&
                row.size==(if(row[1] in setOf("bridge","path","hinge"))4 else 3)){help}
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
                if(kind=="focus"&&e.getString(1)=="path"){
                    reach[e.getInt(0)][e.getInt(2)]=true
                    reach[e.getInt(2)][e.getInt(3)]=true
                }
            }
            for(k in names.indices)for(i in names.indices)for(j in names.indices)
                if(reach[i][k]&&reach[k][j])reach[i][j]=true
            require(names.indices.none{reach[it][it]}){"Contradictory $kind relationships"}
        }
        return JSONObject().put("parts",parts).put("links",links).put("text",text)
    }
    // Resolve only against explicit visible part bindings, after the exact
    // dependency closure has been reopened. A role gets one vote per edge.
    fun compose(scene:JSONObject,rules:JSONArray){
        val parts=scene.getJSONArray("parts")
        if(parts.length()==0)return
        val names=(0 until parts.length()).map{parts.getJSONObject(it).getString("name")}
        // Caption relations use case-folded role labels. A caption cannot
        // select between two otherwise distinct names that fold identically.
        val roleNames=names.withIndex().groupBy{it.value.lowercase(java.util.Locale.ROOT)}
        fun role(term:String)=roleNames[term.lowercase(java.util.Locale.ROOT)]?.singleOrNull()?.index ?: -1
        val links=scene.getJSONArray("links")
        val evidence=JSONArray()
        val proposals=linkedMapOf<Triple<Int,String,Int>,MutableList<String>>()
        val contradicted=mutableSetOf<Triple<Int,String,Int>>()
        for(i in 0 until rules.length()){
            val rule=rules.getJSONObject(i)
            val relations=rule.optJSONObject("relations")?:continue
            val geometry=relations.optJSONObject("geometry")?:continue
            require(!geometry.getBoolean("canonical")&&!relations.getBoolean("canonical"))
            val count=NexusObservedSources.population(relations)
            for(status in listOf("active","unresolved")){
                val group=geometry.getJSONArray(status)
                for(j in 0 until group.length()){
                    val row=group.getJSONObject(j)
                    val terms=row.getJSONArray("terms")
                    val contrary=NexusObservedSources.opposed(row,count,status=="active")
                    val a=role(terms.getString(0));val z=role(terms.getString(2))
                    if(a<0||z<0)continue
                    val op=terms.getString(1)
                    require(a!=z&&op in setOf("left","above","inside","larger","touch","focus"))
                    val key=Triple(a,op,z)
                    if(status=="active"){
                        proposals.getOrPut(key){mutableListOf()}.add(rule.getString("revision"))
                    }
                    if(contrary){
                        contradicted.add(key)
                        proposals.getOrPut(key){mutableListOf()}
                    }
                    evidence.put(JSONObject().put("terms",terms).put("status",status).put("revision",rule.getString("revision"))
                        .put("sourceCount",count).put("support",row.get("support")).put("opposing",row.get("opposing"))
                        .put("unconfirmed",row.get("unconfirmed")))
                }
            }
        }
        val unresolved=JSONArray()
        val explicit=(0 until links.length()).map{
            val e=links.getJSONArray(it)
            Triple(e.getInt(0),e.getString(1),e.getInt(2))
        }.toSet()
        val pathEdges=mutableSetOf<Triple<Int,String,Int>>()
        for(i in 0 until links.length()){
            val e=links.getJSONArray(i)
            if(e.getString(1)=="path"){
                pathEdges.add(Triple(e.getInt(0),"focus",e.getInt(2)))
                pathEdges.add(Triple(e.getInt(2),"focus",e.getInt(3)))
            }
        }
        val resolved=(explicit+pathEdges).toMutableSet()
        for((key,origin) in proposals){
            val (a,kind,z)=key
            if(key in explicit)continue
            val inverse=Triple(z,kind,a)
            if(key in contradicted || origin.isEmpty() || (kind!="touch"&&(inverse in explicit||inverse in proposals))){
                unresolved.put(JSONArray(listOf(a,kind,z)))
                continue
            }
            resolved.add(key)
        }
        // Eliminate every learned edge in an order cycle simultaneously.
        val additions=resolved-explicit-pathEdges
        for((a,kind,z) in additions){
            val reachable=mutableSetOf(z)
            if(kind!="touch")repeat(names.size){
                for((i,op,j) in resolved)if(op==kind&&i in reachable)reachable.add(j)
            }
            val edge=JSONArray(listOf(a,kind,z))
            if(a in reachable||links.length()>=32)unresolved.put(edge)else links.put(edge)
        }
        scene.put("knowledgeWitnesses",evidence).put("withheld",unresolved)
    }
    fun changes(a:JSONObject,z:JSONObject,preserveIdentityEvidence:Boolean=false):JSONObject{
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
        if(preserveIdentityEvidence)NexusArtworkCoherence.appendIdentityLosses(a,z,losses)
        if(z.getDouble("saturationBoundary")>a.getDouble("saturationBoundary")+0.03)losses.put("clipping risk")
        if(z.getJSONArray("ambiguous").length()>a.getJSONArray("ambiguous").length())losses.put("ambiguous supports")
        // The fine radius is one observed pixel. Different observation
        // resolutions cannot establish its loss; the other two radii are
        // relative to the frame and remain meaningful across resolutions.
        val oldResolution=a.optJSONArray("observedResolution")
        val sameResolution=oldResolution!=null&&oldResolution.toString()==z.optJSONArray("observedResolution")?.toString()
        for(i in 0..2)if((i>0||sameResolution)&&a.getJSONArray("scales").getDouble(i)>0.025&&
            z.getJSONArray("scales").getDouble(i)<0.45*a.getJSONArray("scales").getDouble(i))losses.put("scale collapse/$i")
        return JSONObject().put("gains",wins).put("losses",losses)
            .put("prefer",wins.length()>0&&losses.length()==0&&z.getJSONArray("ambiguous").length()==0)
    }
    fun summary(r:JSONObject):String{
        val errors=r.getJSONObject("errors")
        val findings=errors.keys().asSequence().filter{errors.getDouble(it)>0.025}.sorted().map{
            it+" "+String.format(java.util.Locale.ROOT,"%.3f",errors.getDouble(it))
        }.joinToString(", ")
        return "Links "+r.optJSONArray("appliedLinks")+" · withheld "+r.optJSONArray("withheld")+"\nPart indices start at 0. Ambiguous "+r.getJSONArray("ambiguous")+
            " · residuals "+findings.ifEmpty{"none above 0.025"}+
            "\nObserved "+r.optJSONArray("observedResolution")+" · fine to broad contrast "+r.getJSONArray("scales")+
            (r.optJSONObject("regime")?.takeIf{it.optString("kind")=="selective-transformation"}?.let{
                "\nSource pixels "+it.optString("pixelPreservation","partially observed")+" · "+it.optLong("coveredPixels",0L)+" covered"
            }?:"")+"\nAnatomy, meaning and artistic merit need review."
    }
}

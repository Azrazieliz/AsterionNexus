package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Reusable spatial law from two separately produced interpretations of the
 * same exact authored passage, not a copied image or external acquisition. */
internal object NexusProjectCompositionReference {
    private val p=NexusCorpusProtocol
    fun scene(context:JSONObject):String{
        val source=context.getJSONObject("source")
        require(source.getString("profile")=="E07"&&p.sha.matches(source.getString("sha"))&&
            context.getInt("section")>0&&context.getLong("page")>=0&&context.getString("excerpt").isNotBlank()&&
            p.digest(context.getString("excerpt"))==context.getString("excerptSha"))
        return p.digest(JSONObject().put("project",context.getString("project")).put("story",context.getString("id"))
            .put("source",source).put("section",context.getInt("section")).put("page",context.getLong("page")).put("excerpt",context.getString("excerptSha")))
    }
    fun create(context:JSONObject,a:JSONObject,b:JSONObject):JSONObject{
        val pair=listOf(a,b).sortedBy{it.getString("work")}
        return JSONObject().put("schema","nexus.project-composition-reference/1").put("project",context.getString("project"))
            .put("scene",scene(context)).put("context",context).put("references",JSONArray(pair))
            .put("ownerSelected",false).put("externalAcquisition",false).put("independentQualityAccepted",false).also(::validate)
    }
    fun references(row:JSONObject):List<JSONObject>{
        val refs=row.getJSONArray("references");return (0 until refs.length()).map(refs::getJSONObject)
    }
    fun validate(row:JSONObject){
        require(row.getString("schema")=="nexus.project-composition-reference/1"&&row.get("ownerSelected")==false&&
            row.get("externalAcquisition")==false&&row.get("independentQualityAccepted")==false)
        val context=row.getJSONObject("context")
        require(row.getString("project")==context.getString("project")&&row.getString("scene")==scene(context))
        val refs=references(row);require(refs.size==2)
        refs.forEach{NexusProjectVisualReference.validate(it);require(it.getString("project")==row.getString("project"))}
        for(k in listOf("work","job","nativeReceiptSha","brief"))require(refs.map{it.getString(k)}.distinct().size==2)
        require(refs.map{it.getJSONObject("output").getString("sha")}.distinct().size==2&&
            refs.map{it.getJSONObject("output").getString("profile")}.toSet()==setOf("E01","E02"))
        require(refs.map{it.getString("work")}==refs.map{it.getString("work")}.sorted())
    }
    fun roots(row:JSONObject):Map<String,String>{
        validate(row);return references(row).associate{it.getJSONObject("output").getString("sha") to p.digest(it.getString("work"))}
    }
    fun key(row:JSONObject):String = candidateKey(row.getString("scene"),roots(row))
    fun candidateKey(scene:String,roots:Map<String,String>):String{
        require(p.sha.matches(scene)&&roots.size==2&&roots.keys.all(p.sha::matches)&&roots.values.distinct().size==2&&roots.values.all(p.sha::matches))
        return p.digest(JSONObject().put("scene",scene).put("roots",JSONObject(roots)))
    }
    fun direction(row:JSONObject):String{
        validate(row)
        return "Develop a new original interpretation of this retained fictional scene, using only spatial and relational laws verified across its separately produced artwork and realistic interpretations. Preserve continuity without reproducing either image or inferring unobserved identity.\n"+row.getJSONObject("context").getString("excerpt")
    }
}

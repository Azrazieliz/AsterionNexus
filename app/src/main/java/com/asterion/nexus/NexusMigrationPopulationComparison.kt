package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Exact source identity population comparison. No normalization, alias
 * expansion, suffix stripping, semantic match or authority selection. */
internal class NexusMigrationPopulationComparison {
    private data class Presence(val archive:MutableList<JSONObject> = ArrayList(),
                                val fusion:MutableList<JSONObject> = ArrayList(),
                                val knowledge:MutableList<JSONObject> = ArrayList())
    private val values=java.util.TreeMap<String,Presence>()
    private var memberships=0L
    private fun admit(){require(++memberships<=2_000_000L){"Identity membership comparison exceeds working budget"}}
    private fun entry(id:String):Presence {
        require(id.isNotBlank()&&id.length<=4096&&!id.contains('\u0000')){"Invalid exact source identity"}
        if(!values.containsKey(id))require(values.size<250_000){"Identity comparison exceeds working budget"}
        return values.getOrPut(id){Presence()}
    }
    fun archive(id:String,member:String,pointer:String,role:String,container:String="original-zip"){
        require(container in setOf("original-zip","correction-file"))
        admit()
        entry(id).archive.add(JSONObject().put("member",member).put("pointer",pointer).put("role",role).put("container",container))
    }
    fun installed(record:JSONObject){
        if(record.optString("kind")!="row")return
        val table=record.getString("table")
        val key=when(table){
            "fusion_franchises"->"franchise_id"
            "fusion_series","knowledge_series"->"series_code"
            "fusion_characters","knowledge_characters"->"character_id"
            "fusion_tags","knowledge_tags"->"tag_id"
            "fusion_outfits"->"outfit_id"
            "fusion_weapons"->"weapon_id"
            "fusion_artists"->"artist_id"
            else->return
        }
        val value=record.getJSONObject("values").getJSONObject(key)
        require(value.getString("type")=="text"&&!value.optBoolean("chunked")){"Installed primary identity is not exact text"}
        val id=value.getString("value")
        val row=JSONObject().put("table",table).put("ordinal",record.getLong("tableOrdinal")).put("key",record.getJSONArray("key"))
        admit()
        when(record.getString("source")){
            "Fusion"->entry(id).fusion.add(row)
            "ImportedKnowledge"->entry(id).knowledge.add(row)
            else->error("Unexpected installed source")
        }
    }
    fun compare(emit:(JSONObject)->Unit):JSONObject{
        var archiveOnly=0L;var installedOnly=0L;var both=0L
        var fusionOnly=0L;var knowledgeOnly=0L;var bothInstalled=0L
        var repeatedArchive=0L;var repeatedInstalled=0L
        for((id,p) in values){
            val a=p.archive.isNotEmpty();val f=p.fusion.isNotEmpty();val k=p.knowledge.isNotEmpty()
            if(a&&(f||k))both++ else if(a)archiveOnly++ else installedOnly++
            if(f&&k)bothInstalled++ else if(f)fusionOnly++ else if(k)knowledgeOnly++
            if(p.archive.size>1)repeatedArchive++
            if(p.fusion.size>1||p.knowledge.size>1)repeatedInstalled++
            emit(JSONObject().put("id",id)
                .put("archive",JSONArray(p.archive)).put("fusion",JSONArray(p.fusion)).put("importedKnowledge",JSONArray(p.knowledge))
                .put("membership",if(a&&(f||k))"both" else if(a)"archive-only" else "installed-only")
                .put("semanticEquivalence",JSONObject.NULL))
        }
        return JSONObject().put("uniqueExactIds",values.size).put("archiveOnly",archiveOnly)
            .put("installedOnly",installedOnly).put("both",both)
            .put("fusionOnly",fusionOnly).put("knowledgeOnly",knowledgeOnly).put("bothInstalled",bothInstalled)
            .put("repeatedArchiveIds",repeatedArchive).put("repeatedInstalledIdsWithinSource",repeatedInstalled)
            .put("comparisonUnit","exact literal ID; namespaces/table locations retained; no semantic equivalence")
    }
    companion object{
        /** RFC 6901 traversal over the owner-pinned population layout. */
        fun pointer(value:Any,path:String):Any{
            if(path.isEmpty())return value
            require(path.startsWith("/")&&path.length<=2048)
            var cursor=value
            for(part in path.substring(1).split('/')){
                require(!Regex("~(?![01])").containsMatchIn(part)){"Invalid JSON pointer escape"}
                val key=part.replace("~1","/").replace("~0","~")
                cursor=when(val node=cursor){
                    is JSONObject->node.get(key)
                    is JSONArray->{
                        require(key.matches(Regex("0|[1-9][0-9]*")))
                        node.get(key.toInt())
                    }
                    else->error("Population pointer enters scalar")
                }
            }
            return cursor
        }
        fun enumerate(member:String,manifest:JSONObject,document:Any,accept:(String,String,String)->Unit):Long{
            val role=manifest.getString("role")
            if(role=="supporting-evidence"){
                require(!manifest.has("populations"));return 0
            }
            require(role in setOf("original","owner-correction","legacy-retained"))
            val groups=manifest.getJSONArray("populations");require(groups.length() in 1..1024)
            val seen=HashSet<String>();var count=0L
            for(i in 0 until groups.length()){
                val group=groups.getJSONObject(i);val path=group.getString("pointer");val field=group.getString("idField")
                require(seen.add(path)&&field.isNotBlank()&&field.length<=256)
                val selected=pointer(document,path)
                fun record(row:JSONObject,locator:String){
                    val id=row.get(field);require(id is String&&id.isNotBlank()){"Original record has no exact text ID"}
                    accept(id,locator,role);count=Math.addExact(count,1L)
                }
                when(group.getString("kind")){
                    "array"->{require(selected is JSONArray&&selected.length().toLong()==group.getLong("count")){"Pinned population count changed: "+member}
                        for(j in 0 until selected.length())record(selected.getJSONObject(j),path+"/"+j)}
                    "object"->{require(selected is JSONObject&&group.getLong("count")==1L);record(selected,path)}
                    else->error("Unsupported owner-pinned population layout")
                }
            }
            return count
        }
    }
}

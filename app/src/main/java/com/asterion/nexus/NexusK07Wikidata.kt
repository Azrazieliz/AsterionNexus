package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Direct structured public roster acquisition. Wikidata's structured
 * statements are CC0. We retain only actual membership statements and labels,
 * never infer a person, image, character attribute or complete roster from
 * a matching name. No E09 research, model or private Library access. */
internal object NexusK07Wikidata {
    private const val API="https://www.wikidata.org/w/api.php"
    private const val QUERY="https://query.wikidata.org/sparql"
    private val idPattern=Regex("Q[1-9][0-9]{0,19}")
    private val languagePattern=Regex("[a-z]{2,3}(?:-[a-zA-Z0-9]{2,8}){0,3}")
    data class Source(val json:JSONObject,val sha:String)
    data class Work(val id:String,val name:String,val aliases:List<String>,val evidence:JSONObject)
    data class Membership(val id:String,val relation:String,val sha:String)
    data class Member(val id:String,val name:String,val aliases:List<String>,val source:JSONObject)
    data class Roster(val members:List<Member>,val ambiguous:Int,val unlabeled:Int,val alreadyKnown:Int)
    class Ambiguous(val choices:List<Pair<String,String>>):Exception("Choose the exact series source: "+choices.joinToString { it.first+" "+it.second })
    internal fun normalized(text:String)=Normalizer.normalize(text,Normalizer.Form.NFKC).trim().replace(Regex("\\s+")," ").lowercase(Locale.ROOT)
    private fun lang(value:String)=value.takeIf{languagePattern.matches(it)}?:"en"
    private fun checkedId(value:String)=value.also{require(idPattern.matches(it)){"Invalid Wikidata item"}}
    private fun label(value:String)=value.trim().takeIf{it.isNotEmpty()&&it.length<=2048&&it.none(Char::isISOControl)}
    private fun encode(s:String)=URLEncoder.encode(s,"UTF-8")
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-k07-public-evidence").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun call(c:Context,endpoint:String,parameters:Map<String,String>,signal:CancellationSignal):Source{
        require(endpoint==API||endpoint==QUERY)
        signal.throwIfCanceled()
        val url=URL(endpoint+"?"+parameters.entries.joinToString("&"){encode(it.key)+"="+encode(it.value)})
        val connection=url.openConnection() as HttpURLConnection
        connection.instanceFollowRedirects=false
        connection.connectTimeout=20000;connection.readTimeout=25000
        connection.setRequestProperty("Accept","application/json")
        connection.setRequestProperty("User-Agent","AsterionNexus/1.0 (owner-selected public character roster; https://github.com/Azrazieliz/AsterionNexus)")
        signal.setOnCancelListener{connection.disconnect()}
        try{
            require(connection.responseCode==200){"Wikidata roster service returned HTTP ${connection.responseCode}; retry later"}
            val buffer=ByteArray(32*1024);val output=ByteArrayOutputStream()
            connection.inputStream.use{input->while(true){
                signal.throwIfCanceled()
                val count=input.read(buffer);if(count<0)break
                require(count>0&&output.size().toLong()+count<=16L*1024*1024){"Wikidata response needs a smaller page"}
                output.write(buffer,0,count)
            }}
            val bytes=output.toByteArray()
            val document=JSONObject(bytes.toString(Charsets.UTF_8))
            require(!document.has("error")){"Public source did not return roster data"}
            val sha=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
            val file=File(root(c),sha+".json")
            require(file.canonicalFile==file)
            if(!file.exists()){
                val atomic=AtomicFile(file);val stream=atomic.startWrite()
                try{stream.write(bytes);atomic.finishWrite(stream)}catch(e:Throwable){atomic.failWrite(stream);throw e}
            }
            return Source(document,sha)
        }finally{signal.setOnCancelListener(null);connection.disconnect()}
    }
    private fun api(c:Context,parameters:Map<String,String>,signal:CancellationSignal)=
        call(c,API,parameters+mapOf("format" to "json","maxlag" to "5"),signal)
    internal fun exactSearch(document:JSONObject,terms:Set<String>):List<Pair<String,String>>{
        val rows=document.getJSONArray("search")
        val wanted=terms.map(::normalized).toSet()
        return (0 until rows.length()).mapNotNull{index->
            val row=rows.getJSONObject(index);val id=row.optString("id")
            val name=label(row.optString("label"))?:return@mapNotNull null
            val matched=row.optJSONObject("match")?.optString("text").orEmpty()
            if(!idPattern.matches(id)||wanted.none{it==normalized(name)||it==normalized(matched)})null else id to name
        }.distinctBy{it.first}
    }
    private fun entity(c:Context,ids:List<String>,locale:String,signal:CancellationSignal):Source{
        require(ids.isNotEmpty()&&ids.size<=50)
        return api(c,mapOf("action" to "wbgetentities","ids" to ids.map(::checkedId).joinToString("|"),
            "props" to "labels|aliases|info","languages" to listOf(lang(locale),"en","ja").distinct().joinToString("|")),signal)
    }
    internal fun names(row:JSONObject,locale:String):Pair<String,List<String>>?{
        val labels=row.optJSONObject("labels")?:return null
        val languages=listOf(lang(locale),"en","ja").distinct()
        val name=languages.firstNotNullOfOrNull{label(labels.optJSONObject(it)?.optString("value").orEmpty())}?:return null
        val all=linkedSetOf<String>()
        for(language in languages){
            label(labels.optJSONObject(language)?.optString("value").orEmpty())?.let{all.add(it)}
            val entries=row.optJSONObject("aliases")?.optJSONArray(language)?:continue
            for(i in 0 until entries.length())label(entries.getJSONObject(i).optString("value"))?.let{all.add(it)}
        }
        all.remove(name)
        return name to all.take(64)
    }
    fun work(c:Context,terms:Set<String>,locale:String,pinned:String?,signal:CancellationSignal):Work{
        val id=if(!pinned.isNullOrBlank())checkedId(pinned)else{
            val hits=linkedMapOf<String,String>()
            for(term in terms.filter{!it.isBlank()}.distinct().take(12)){
                for(language in listOf(lang(locale),"en").distinct()){
                    val result=api(c,mapOf("action" to "wbsearchentities","search" to term,"language" to language,"uselang" to language,
                        "type" to "item","limit" to "50"),signal)
                    for((item,name)in exactSearch(result.json,terms))hits[item]=name
                }
            }
            require(hits.isNotEmpty()){"No exact Wikidata series item found. Add its source item if known."}
            if(hits.size!=1)throw Ambiguous(hits.toList())
            hits.keys.single()
        }
        val exact=entity(c,listOf(id),locale,signal)
        val row=exact.json.getJSONObject("entities").getJSONObject(id)
        require(row.optString("id")==id&&!row.has("missing")){"Wikidata work is unavailable"}
        val (name,aliases)=checkNotNull(names(row,locale)){"Selected work has no usable source label"}
        return Work(id,name,aliases,JSONObject().put("provider","wikidata").put("work",id)
            .put("workLabel",name).put("responseSha256",exact.sha).put("workRevision",row.optLong("lastrevid")))
    }
    internal fun membershipPage(document:JSONObject,sha:String):List<Membership>{
        val rows=document.getJSONObject("results").getJSONArray("bindings")
        return (0 until rows.length()).map{index->
            val row=rows.getJSONObject(index)
            val uri=row.getJSONObject("character").getString("value")
            require(uri.startsWith("http://www.wikidata.org/entity/")||uri.startsWith("https://www.wikidata.org/entity/"))
            val id=checkedId(uri.substringAfterLast('/'))
            val relation=row.getJSONObject("claim").getString("value")
            require(relation=="P674"||relation=="P1441")
            Membership(id,relation,sha)
        }
    }
    /** Point discovery: verify the exact character label and a membership
     * statement, without walking a potentially enormous series roster. */
    fun findCharacter(c:Context,work:Work,name:String,locale:String,signal:CancellationSignal):List<Member>{
        val hits=linkedSetOf<String>()
        for(language in listOf(lang(locale),"en").distinct()){
            val result=api(c,mapOf("action" to "wbsearchentities","search" to name,"language" to language,
                "uselang" to language,"type" to "item","limit" to "50"),signal)
            exactSearch(result.json,setOf(name)).forEach{hits.add(checkedId(it.first))}
        }
        if(hits.isEmpty())return emptyList()
        val actual=linkedMapOf<String,Membership>()
        for(batch in hits.chunked(50)){
            val ids=batch.joinToString(" "){ "wd:"+checkedId(it) }
            val workId=checkedId(work.id)
            val sparql="SELECT DISTINCT ?character ?claim WHERE { VALUES ?character { $ids } { wd:$workId wdt:P674 ?character . BIND(\"P674\" AS ?claim) } UNION { ?character wdt:P1441 wd:$workId . BIND(\"P1441\" AS ?claim) } }"
            val reply=call(c,QUERY,mapOf("query" to sparql,"format" to "json"),signal)
            membershipPage(reply.json,reply.sha).filter{it.id in hits}.forEach{actual.putIfAbsent(it.id,it)}
        }
        return actual.keys.chunked(50).flatMap{batch->
            val result=entity(c,batch,locale,signal);val records=result.json.getJSONObject("entities")
            batch.mapNotNull{id->
                val row=records.optJSONObject(id)?.takeIf{it.optString("id")==id}?:return@mapNotNull null
                val named=names(row,locale)?:return@mapNotNull null
                val member=actual.getValue(id)
                Member(id,named.first,named.second,JSONObject().put("provider","wikidata").put("work",work.id)
                    .put("workLabel",work.name).put("character",id).put("relationship",member.relation)
                    .put("responseSha256",member.sha).put("labelSha256",result.sha).put("characterRevision",row.optLong("lastrevid")))
            }
        }
    }

    fun roster(c:Context,work:Work,locale:String,signal:CancellationSignal,known:(String)->Boolean={false}):Roster{
        val id=checkedId(work.id)
        val actual=linkedMapOf<String,Membership>()
        var offset=0
        while(true){
            val sparql="""SELECT DISTINCT ?character ?claim WHERE {
                { wd:$id wdt:P674 ?character . BIND("P674" AS ?claim) }
                UNION { ?character wdt:P1441 wd:$id . BIND("P1441" AS ?claim) }
                } ORDER BY ?character ?claim LIMIT 250 OFFSET $offset""".trimIndent()
            val reply=call(c,QUERY,mapOf("query" to sparql,"format" to "json"),signal)
            val page=membershipPage(reply.json,reply.sha)
            for(row in page)actual.putIfAbsent(row.id,row)
            if(page.size<250)break
            offset=Math.addExact(offset,page.size)
        }
        val newIds=actual.keys.filterNot(known)
        val alreadyKnown=actual.size-newIds.size
        val members=ArrayList<Member>();var unlabeled=0
        for(batch in newIds.chunked(50)){
            signal.throwIfCanceled()
            val response=entity(c,batch,locale,signal)
            val records=response.json.getJSONObject("entities")
            for(character in batch){
                val row=records.optJSONObject(character)
                val names=row?.let{names(it,locale)}
                if(row==null||row.optString("id")!=character||names==null){unlabeled++;continue}
                val member=checkNotNull(actual[character])
                val source=JSONObject().put("provider","wikidata").put("work",work.id).put("workLabel",work.name)
                    .put("character",character).put("relationship",member.relation).put("responseSha256",member.sha)
                    .put("labelSha256",response.sha).put("characterRevision",row.optLong("lastrevid"))
                members.add(Member(character,names.first,names.second,source))
            }
        }
        // Ambiguous names/aliases across different source identities cannot
        // be silently merged into one CH. Preserve every other candidate.
        val collision=linkedMapOf<String,MutableSet<String>>()
        for(member in members)for(name in listOf(member.name)+member.aliases)
            collision.getOrPut(normalized(name)){linkedSetOf()}.add(member.id)
        val ambiguous=collision.values.filter{it.size>1}.flatten().toSet()
        return Roster(members.filter{it.id !in ambiguous},ambiguous.size,unlabeled,alreadyKnown)
    }
}

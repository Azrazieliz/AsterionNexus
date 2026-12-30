package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.json.JSONObject
import org.json.JSONArray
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
    private const val COMMONS="https://commons.wikimedia.org/w/api.php"
    private val idPattern=Regex("Q[1-9][0-9]{0,19}")
    private val languagePattern=Regex("[a-z]{2,3}(?:-[a-zA-Z0-9]{2,8}){0,3}")
    data class Source(val json:JSONObject,val sha:String,val raw:ByteArray?=null)
    data class Work(val id:String,val name:String,val aliases:List<String>,val evidence:JSONObject,val directMembers:List<Membership> = emptyList())
    data class Membership(val id:String,val relation:String,val sha:String)
    data class Member(val id:String,val name:String,val aliases:List<String>,val source:JSONObject)
    data class Roster(val members:List<Member>,val ambiguous:Int,val unlabeled:Int,val alreadyKnown:Int,val reverseCoverageComplete:Boolean=true)
    class Ambiguous(val choices:List<Pair<String,String>>):Exception("Choose the exact series source: "+choices.joinToString { it.first+" "+it.second })
    internal fun normalized(text:String)=Normalizer.normalize(text,Normalizer.Form.NFKC).trim().replace(Regex("\\s+")," ").lowercase(Locale.ROOT)
    private fun lang(value:String)=value.takeIf{languagePattern.matches(it)}?:"en"
    private fun searchLanguages(locale:String,term:String):List<String>{
        val scripts=term.codePoints().toArray().map{Character.UnicodeScript.of(it)}.toSet()
        return (listOf(lang(locale),"en")+
            (if(Character.UnicodeScript.HAN in scripts||Character.UnicodeScript.HIRAGANA in scripts||Character.UnicodeScript.KATAKANA in scripts)listOf("ja")else emptyList())+
            (if(Character.UnicodeScript.HAN in scripts)listOf("zh")else emptyList())+
            (if(Character.UnicodeScript.HANGUL in scripts)listOf("ko")else emptyList())).distinct()
    }
    private fun checkedId(value:String)=value.also{require(idPattern.matches(it)){"Invalid Wikidata item"}}
    private fun label(value:String)=value.trim().takeIf{it.isNotEmpty()&&it.length<=2048&&it.none(Char::isISOControl)}
    private fun encode(s:String)=URLEncoder.encode(s,"UTF-8")
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-k07-public-evidence").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
    }
    private fun call(c:Context,endpoint:String,parameters:Map<String,String>,signal:CancellationSignal):Source{
        require(endpoint==API||endpoint==QUERY||endpoint==COMMONS)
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
            return Source(document,sha,bytes)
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
    private fun entity(c:Context,ids:List<String>,locale:String,signal:CancellationSignal,includeClaims:Boolean=false):Source{
        require(ids.isNotEmpty()&&ids.size<=50)
        return api(c,mapOf("action" to "wbgetentities","ids" to ids.map(::checkedId).joinToString("|"),
            "props" to (if(includeClaims)"labels|aliases|info|claims" else "labels|aliases|info"),"languages" to listOf(lang(locale),"en","ja","ko","zh").distinct().joinToString("|")),signal)
    }
    internal fun names(row:JSONObject,locale:String):Pair<String,List<String>>?{
        val labels=row.optJSONObject("labels")?:return null
        val languages=listOf(lang(locale),"en","ja","ko","zh").distinct()
        val name=languages.firstNotNullOfOrNull{label(labels.optJSONObject(it)?.optString("value").orEmpty())}?:return null
        val all=linkedSetOf<String>()
        for(language in languages){
            label(labels.optJSONObject(language)?.optString("value").orEmpty())?.let{all.add(it)}
            val entries=row.optJSONObject("aliases")?.optJSONArray(language)?:continue
            for(i in 0 until entries.length())label(entries.getJSONObject(i).optString("value"))?.let{all.add(it)}
        }
        all.remove(name)
        return name to all.toList()
    }
    /** Recover the exact signed work even for older canonical roster
     * entries which predate livingRosterSource. Never search a potentially
     * different work merely because the owner changed a display label. */
    internal fun signedWork(row:JSONObject):String?{
        val current=row.optJSONObject("livingRosterSource")
        if(current!=null){
            require(current.optString("provider")=="wikidata")
            return checkedId(current.getString("work"))
        }
        val evidence=row.optJSONObject("provenance")?.optJSONArray("evidence")?:return null
        val ids=(0 until evidence.length()).mapNotNull{j->
            evidence.optString(j).takeIf{it.startsWith("https://www.wikidata.org/wiki/")}
                ?.removePrefix("https://www.wikidata.org/wiki/")?.takeIf(idPattern::matches)
        }.distinct()
        require(ids.size<=1){"Several signed work identities require source reconciliation"}
        return ids.singleOrNull()
    }

    fun work(c:Context,terms:Set<String>,locale:String,pinned:String?,signal:CancellationSignal):Work{
        val id=if(!pinned.isNullOrBlank())checkedId(pinned)else{
            val hits=linkedMapOf<String,String>()
            for(term in terms.filter{!it.isBlank()}.distinctBy(::normalized)){
                for(language in searchLanguages(locale,term)){
                    var next:Int?=null
                    do{
                        signal.throwIfCanceled()
                        val parameters=linkedMapOf("action" to "wbsearchentities","search" to term,"language" to language,
                            "uselang" to language,"type" to "item","limit" to "50")
                        next?.let{parameters["continue"]=it.toString()}
                        val result=api(c,parameters,signal)
                        for((item,name)in exactSearch(result.json,terms))hits[item]=name
                        // Do not certify uniqueness from the first search
                        // response or discard aliases beyond a fixed count.
                        // Provider continuation is authoritative and every
                        // complete page is charged to the actual request.
                        val previous=next?:-1
                        next=if(result.json.has("search-continue"))result.json.getInt("search-continue").also{
                            require(it>previous){"Public series search continuation did not advance"}
                        }else null
                    }while(next!=null)
                }
            }
            require(hits.isNotEmpty()){"No exact Wikidata series item found. Add its source item if known."}
            if(hits.size!=1)throw Ambiguous(hits.toList())
            hits.keys.single()
        }
        val exact=entity(c,listOf(id),locale,signal,includeClaims=true)
        val row=exact.json.getJSONObject("entities").getJSONObject(id)
        require(row.optString("id")==id&&!row.has("missing")){"Wikidata work is unavailable"}
        val (name,aliases)=checkNotNull(names(row,locale)){"Selected work has no usable source label"}
        return Work(id,name,aliases,JSONObject().put("provider","wikidata").put("work",id)
            .put("workLabel",name).put("responseSha256",exact.sha).put("workRevision",row.optLong("lastrevid")),directMemberships(row,exact.sha))
    }
    /** Direct first-party entity statements arrive before the asynchronous
     * SPARQL index catches up. Preserve each exact response digest, skip
     * deprecated/non-value statements, never infer franchise membership. */
    internal fun directMemberships(row:JSONObject,sha:String):List<Membership>{
        require(NexusCorpusProtocol.sha.matches(sha))
        val claims=row.optJSONObject("claims")?.optJSONArray("P674")?:return emptyList()
        return (0 until claims.length()).mapNotNull{j->
            val statement=claims.optJSONObject(j)?:return@mapNotNull null
            if(statement.optString("rank") !in setOf("normal","preferred"))return@mapNotNull null
            val snak=statement.optJSONObject("mainsnak")?:return@mapNotNull null
            if(snak.optString("property")!="P674"||snak.optString("snaktype")!="value")return@mapNotNull null
            val data=snak.optJSONObject("datavalue")?:return@mapNotNull null
            if(data.optString("type")!="wikibase-entityid")return@mapNotNull null
            val value=data.optJSONObject("value")?:return@mapNotNull null
            val id=value.optString("id")
            if(value.optString("entity-type")!="item"||!idPattern.matches(id))return@mapNotNull null
            Membership(id,"P674",sha)
        }.distinctBy{it.id}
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
    /** Complete exact character name/alias hits once. The result is only
     * a public candidate roster, never a canonical K07 identification. */
    fun characterIds(c:Context,terms:Set<String>,locale:String,signal:CancellationSignal):Set<String>{
        val hits=linkedSetOf<String>()
        for(term in terms.filter{it.isNotBlank()}.distinctBy(::normalized)){
            for(language in searchLanguages(locale,term)){
                var next:Int?=null
                do{
                    signal.throwIfCanceled()
                    val parameters=linkedMapOf("action" to "wbsearchentities","search" to term,"language" to language,
                        "uselang" to language,"type" to "item","limit" to "50")
                    next?.let{parameters["continue"]=it.toString()}
                    val result=api(c,parameters,signal)
                    exactSearch(result.json,terms).forEach{hits.add(checkedId(it.first))}
                    val previous=next?:-1
                    next=if(result.json.has("search-continue"))result.json.getInt("search-continue").also{
                        require(it>previous){"Public character search continuation did not advance"}
                    }else null
                }while(next!=null)
            }
        }
        return hits
    }
    fun findCharacter(c:Context,work:Work,name:String,locale:String,signal:CancellationSignal):List<Member> =
        findCharacter(c,work,characterIds(c,setOf(name),locale,signal),locale,signal)
    /** Reuse one complete candidate roster across possible exact works.
     * Each public candidate needs actual declared membership in that work. */
    fun findCharacter(c:Context,work:Work,hits:Set<String>,locale:String,signal:CancellationSignal):List<Member>{
        if(hits.isEmpty())return emptyList()
        val actual=linkedMapOf<String,Membership>()
        work.directMembers.filter{it.id in hits}.forEach{actual[it.id]=it}
        for(batch in hits.filter{it !in actual}.chunked(50)){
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

    /** A complete independent provider membership population can support a
     * canonical research lead only when one exact work/Character pair remains.
     * Duplicate responses do not multiply identity evidence; competing work
     * or Character identifiers remain ambiguous. */
    internal class ResearchSelection(seriesTerms:Set<String>,characterTerms:Set<String>,private val signedWork:String?){
        private val series=seriesTerms.map(::normalized).toSet()
        private val character=characterTerms.map(::normalized).toSet()
        private val pairs=linkedSetOf<Pair<String,String>>()
        fun offer(work:Work,member:Member){
            if(signedWork!=null&&signedWork!=work.id||signedWork==null&&(listOf(work.name)+work.aliases).none{normalized(it) in series})return
            if((listOf(member.name)+member.aliases).none{normalized(it) in character})return
            val source=member.source
            if(source.optString("provider")!="wikidata"||source.optString("work")!=work.id||source.optString("character")!=member.id||
                source.optString("relationship") !in setOf("P674","P1441")||
                !NexusCorpusProtocol.sha.matches(source.optString("responseSha256"))||
                !NexusCorpusProtocol.sha.matches(source.optString("labelSha256")))return
            pairs.add(work.id to member.id)
        }
        fun unique():Pair<String,String>?=pairs.singleOrNull()
    }

    /** Exact structured subject lookup for a previously signed provider
     * binding. No label search or inferred visual attribution is involved. */
    data class PinnedCharacter(val member:Member,val sources:List<Source>,val work:Work)
    internal fun reverseMembership(row:JSONObject,work:String):Boolean {
        val claims=row.optJSONObject("claims")?.optJSONArray("P1441")?:return false
        return (0 until claims.length()).any{i->
            val statement=claims.optJSONObject(i)?:return@any false
            if(statement.optString("rank") !in setOf("normal","preferred"))return@any false
            val snak=statement.optJSONObject("mainsnak")?:return@any false
            val data=snak.optJSONObject("datavalue")?:return@any false
            val value=data.optJSONObject("value")?:return@any false
            snak.optString("property")=="P1441"&&snak.optString("snaktype")=="value"&&
                data.optString("type")=="wikibase-entityid"&&value.optString("entity-type")=="item"&&value.optString("id")==work
        }
    }
    internal fun exactMembership(document:JSONObject,sha:String,work:String,character:String,relation:String):Boolean{
        val entities=document.optJSONObject("entities")
        if(entities==null)return membershipPage(document,sha).any{it.id==character&&it.relation==relation}
        return when(relation){
            "P674"->entities.optJSONObject(work)?.takeIf{it.optString("id")==work}?.let{directMemberships(it,sha).any{m->m.id==character}}==true
            "P1441"->entities.optJSONObject(character)?.takeIf{it.optString("id")==character}?.let{reverseMembership(it,work)}==true
            else->false
        }
    }
    fun pinnedCharacter(c:Context,workId:String,characterId:String,locale:String,signal:CancellationSignal):PinnedCharacter?{
        val work=work(c,emptySet(),locale,checkedId(workId),signal)
        val claims=entity(c,listOf(checkedId(characterId)),locale,signal,includeClaims=true)
        val row=claims.json.getJSONObject("entities").optJSONObject(characterId)?.takeIf{it.optString("id")==characterId&&!it.has("missing")}?:return null
        val named=names(row,locale)?:return null
        val member=work.directMembers.singleOrNull{it.id==characterId}
        val membership=if(member!=null){
            val sha=member.sha
            val file=File(root(c),sha+".json")
            require(file.canonicalFile==file&&file.isFile)
            val bytes=file.readBytes();require(NexusCreatorIntake.hash(bytes)==sha)
            Source(JSONObject(bytes.toString(Charsets.UTF_8)),sha,bytes)
        }else if(reverseMembership(row,workId))claims else return null
        val relation=if(member!=null)"P674" else "P1441"
        require(exactMembership(membership.json,membership.sha,workId,characterId,relation))
        val source=JSONObject().put("provider","wikidata").put("work",workId).put("workLabel",work.name)
            .put("character",characterId).put("relationship",relation).put("responseSha256",membership.sha)
            .put("labelSha256",claims.sha).put("characterRevision",row.optLong("lastrevid"))
        return PinnedCharacter(Member(characterId,named.first,named.second,source),listOf(membership,claims),work)
    }

    /** New automatic public leads never identify actual persons. Require
     * an explicit current public instance-of fictional-character statement
     * for this newly discovered item, not an asserted publisher type alone. */
    internal fun fictionalCharacter(character:PinnedCharacter):Boolean{
        val row=character.sources.lastOrNull()?.json?.optJSONObject("entities")?.optJSONObject(character.member.id)?:return false
        val claims=row.optJSONObject("claims")?.optJSONArray("P31")?:return false
        return (0 until claims.length()).any{i->
            val statement=claims.optJSONObject(i)?:return@any false
            val snak=statement.optJSONObject("mainsnak")?:return@any false
            val value=snak.optJSONObject("datavalue")?:return@any false
            statement.optString("rank") in setOf("normal","preferred")&&snak.optString("property")=="P31"&&
                snak.optString("snaktype")=="value"&&value.optString("type")=="wikibase-entityid"&&
                value.optJSONObject("value")?.let{it.optString("entity-type")=="item"&&it.optString("id")=="Q95074"}==true
        }
    }

    /** Reopen exact public membership/label receipts and acquire the actual
     * attributed claims for the selected character, not a generated biography. */
    fun characterSources(c:Context,member:Member,locale:String,signal:CancellationSignal):List<Source>{
        require(member.source.getString("character")==checkedId(member.id))
        val sources=listOf("responseSha256","labelSha256").map{field->
            signal.throwIfCanceled()
            val sha=member.source.getString(field);require(NexusCorpusProtocol.sha.matches(sha))
            val file=File(root(c),sha+".json");require(file.canonicalFile==file&&file.isFile)
            val bytes=file.readBytes();require(NexusCreatorIntake.hash(bytes)==sha)
            Source(JSONObject(bytes.toString(Charsets.UTF_8)),sha,bytes)
        }
        require(exactMembership(sources[0].json,sources[0].sha,checkedId(member.source.getString("work")),member.id,
            member.source.getString("relationship")))
        val labels=sources[1].json.getJSONObject("entities").getJSONObject(member.id)
        require(names(labels,locale)?.first==member.name)
        val claims=api(c,mapOf("action" to "wbgetentities","ids" to checkedId(member.id),
            "props" to "labels|aliases|descriptions|claims|info","languages" to listOf(lang(locale),"en","ja","ko","zh").distinct().joinToString("|")),signal)
        require(claims.json.getJSONObject("entities").getJSONObject(member.id).optString("id")==member.id)
        return sources+claims
    }

    data class ImageSource(val url:String,val title:String,val mime:String,val size:Long,val metadata:Source,val sha1:String,
                           val depiction:Source?=null,val depictionEntity:String?=null)
    /** A P18 identifies a concrete attributed source; a search result or
     * unrelated visual similarity never establishes Character identity. Only
     * actual Commons file metadata is retained with the original. */
    /** A search hit is not a verified depiction. The actual current
     * Commons MediaInfo statement must name the exact canonical Wikidata
     * character and no competing depicted entity. No caption/name matching. */
    internal fun exactDepiction(row:JSONObject,entity:String,character:String):Boolean{
        if(row.optString("id")!=entity||row.optString("type")!="mediainfo"||row.has("missing"))return false
        val statements=(row.optJSONObject("statements")?:row.optJSONObject("claims"))?.optJSONArray("P180")?:return false
        val depicted=linkedSetOf<String>()
        for(i in 0 until statements.length()){
            val statement=statements.optJSONObject(i)?:return false
            if(statement.optString("rank")=="deprecated")continue
            if(statement.optString("rank") !in setOf("normal","preferred"))return false
            val snak=statement.optJSONObject("mainsnak")?:return false
            val data=snak.optJSONObject("datavalue")?:return false
            val value=data.optJSONObject("value")?:return false
            if(snak.optString("property")!="P180"||snak.optString("snaktype")!="value"||
                data.optString("type")!="wikibase-entityid"||value.optString("entity-type")!="item")return false
            val item=value.optString("id")
            if(!idPattern.matches(item))return false
            depicted.add(item)
        }
        return depicted.singleOrNull()==character
    }
    private fun licensedImage(page:JSONObject,response:Source,depiction:Source?=null,entity:String?=null):ImageSource?{
        val info=page.optJSONArray("imageinfo")?.optJSONObject(0)?:return null
        val license=info.optJSONObject("extmetadata")?:return null
        val short=license.optJSONObject("LicenseShortName")?.optString("value").orEmpty().lowercase(Locale.ROOT)
        val link=license.optJSONObject("LicenseUrl")?.optString("value").orEmpty()
        val free=short=="public domain"||short=="cc0"||short.startsWith("cc by ")||short.startsWith("cc by-sa ")
        if(!free||short!="public domain"&&!link.startsWith("https://creativecommons.org/")&&!link.startsWith("http://creativecommons.org/"))return null
        val url=info.optString("url");val parsed=runCatching{URL(url)}.getOrNull()?:return null
        val mime=info.optString("mime");val size=info.optLong("size")
        if(parsed.protocol!="https"||parsed.host!="upload.wikimedia.org"||parsed.userInfo!=null||
            !parsed.path.startsWith("/wikipedia/commons/")||!mime.startsWith("image/")||size<=0)return null
        val sha1=info.optString("sha1").lowercase(Locale.ROOT)
        if(!NexusPublicCharacterEvidence.validProviderSha1(sha1))return null
        return ImageSource(url,page.getString("title"),mime,size,response,sha1,depiction,entity)
    }
    fun characterImages(c:Context,member:Member,claims:Source,signal:CancellationSignal,forceDepictions:Boolean=false):List<ImageSource>{
        val character=checkedId(member.id)
        val row=claims.json.getJSONObject("entities").getJSONObject(character)
        require(row.optString("id")==character)
        val statements=row.optJSONObject("claims")?.optJSONArray("P18")?:JSONArray()
        val direct=(0 until statements.length()).mapNotNull{index->
            val statement=statements.getJSONObject(index)
            if(statement.optString("rank") !in setOf("normal","preferred"))return@mapNotNull null
            val snak=statement.optJSONObject("mainsnak")?:return@mapNotNull null
            if(snak.optString("property")!="P18"||snak.optString("snaktype")!="value")return@mapNotNull null
            val filename=snak.optJSONObject("datavalue")?.opt("value") as? String?:return@mapNotNull null
            val response=call(c,COMMONS,mapOf("action" to "query","titles" to "File:"+filename,
                "prop" to "imageinfo","iiprop" to "url|size|mime|sha1|extmetadata","format" to "json","formatversion" to "2"),signal)
            val pages=response.json.getJSONObject("query").getJSONArray("pages")
            if(pages.length()!=1)return@mapNotNull null
            val page=pages.getJSONObject(0)
            if(!normalized(page.optString("title")).replace('_',' ').equals(normalized("File:"+filename).replace('_',' ')))return@mapNotNull null
            licensedImage(page,response)
        }.distinctBy{it.sha1}
        if(direct.size>=2&&!forceDepictions)return direct
        // A narrowly scoped structured-media lookup, not a generic web
        // crawler. Many fictional characters lack P18 but have licensed
        // explicit P180 depictions. Independently reopen actual statements.
        val result=direct.associateByTo(linkedMapOf()){it.sha1}
        val seen=hashSetOf<Long>();val continuations=hashSetOf<String>()
        var continuation:Map<String,String> = emptyMap()
        do{
            signal.throwIfCanceled()
            val response=call(c,COMMONS,mapOf("action" to "query","generator" to "search",
                "gsrsearch" to "haswbstatement:P180=$character","gsrnamespace" to "6","gsrlimit" to "24",
                "prop" to "imageinfo","iiprop" to "url|size|mime|sha1|extmetadata","format" to "json","formatversion" to "2")+continuation,signal)
            val pages=response.json.optJSONObject("query")?.optJSONArray("pages")?:JSONArray()
            val candidates=(0 until pages.length()).mapNotNull{index->
                val page=pages.optJSONObject(index)?:return@mapNotNull null
                val id=page.optLong("pageid")
                if(id<=0||page.optInt("ns")!=6||licensedImage(page,response)==null||!seen.add(id))null else "M$id" to page
            }
            if(candidates.isNotEmpty()){
                val attribution=call(c,COMMONS,mapOf("action" to "wbgetentities","ids" to candidates.joinToString("|"){it.first},
                    "format" to "json"),signal)
                val entities=attribution.json.optJSONObject("entities")?:JSONObject()
                val exactCandidates=candidates.filter{(id,_)->entities.optJSONObject(id)?.let{exactDepiction(it,id,character)}==true}
                if(exactCandidates.isNotEmpty()){
                    // Bind the actual original revision observed on both
                    // sides of the independent depiction statement read.
                    val confirmed=call(c,COMMONS,mapOf("action" to "query",
                        "pageids" to exactCandidates.joinToString("|"){it.first.removePrefix("M")},
                        "prop" to "imageinfo","iiprop" to "url|size|mime|sha1|extmetadata","format" to "json","formatversion" to "2"),signal)
                    val after=confirmed.json.optJSONObject("query")?.optJSONArray("pages")?:JSONArray()
                    val current=(0 until after.length()).mapNotNull{after.optJSONObject(it)}.associateBy{it.optLong("pageid")}
                    for((id,page) in exactCandidates){
                        signal.throwIfCanceled()
                        val earlier=licensedImage(page,response)?:continue
                        val reopened=current[page.optLong("pageid")]?.let{licensedImage(it,confirmed,attribution,id)}?:continue
                        if(reopened.sha1==earlier.sha1&&reopened.size==earlier.size&&reopened.url==earlier.url&&
                            reopened.mime==earlier.mime&&reopened.title==earlier.title)result.putIfAbsent(reopened.sha1,reopened)
                    }
                }
            }
            val next=response.json.optJSONObject("continue")
            continuation=if(next==null)emptyMap() else listOf("continue","gsroffset","iicontinue").mapNotNull{field->
                next.opt(field)?.takeIf{it is String||it is Number}?.toString()?.let{field to it}
            }.toMap()
            require(next==null||continuation.isNotEmpty()&&continuations.add(NexusCorpusProtocol.canonical(next))){"Public depiction inventory continuation changed"}
        }while(continuation.isNotEmpty())
        return result.values.toList()
    }

    fun roster(c:Context,work:Work,locale:String,signal:CancellationSignal,blocked:(String)->Boolean={false},knownRevision:(String)->Long={0L}):Roster{
        val id=checkedId(work.id)
        val actual=linkedMapOf<String,Membership>()
        work.directMembers.forEach{actual[it.id]=it}
        var reverseCoverageComplete=true
        var offset=0
        try{while(true){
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
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(failure:Exception){signal.throwIfCanceled();if(actual.isEmpty())throw failure;reverseCoverageComplete=false}
        val newIds=ArrayList<String>()
        val unresolved=actual.keys.filter(blocked).toSet()
        val available=actual.keys.filter{it !in unresolved}
        val retained=available.filter{knownRevision(it)>0L}
        newIds.addAll(available.filter{knownRevision(it)<=0L})
        // Cheap source revision observation, not a second media acquisition.
        // Pull complete labels/aliases only for new or changed actual items.
        for(batch in retained.chunked(50)){
            signal.throwIfCanceled()
            val info=api(c,mapOf("action" to "wbgetentities","ids" to batch.joinToString("|"),"props" to "info"),signal).json.getJSONObject("entities")
            for(character in batch){
                val row=info.optJSONObject(character)
                val revision=row?.optLong("lastrevid")?:0L
                if(row?.optString("id")!=character||revision<=0L||revision!=knownRevision(character))newIds.add(character)
            }
        }
        val alreadyKnown=available.size-newIds.size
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
        return Roster(members.filter{it.id !in ambiguous},ambiguous.size+unresolved.size,unlabeled,alreadyKnown,reverseCoverageComplete)
    }
}

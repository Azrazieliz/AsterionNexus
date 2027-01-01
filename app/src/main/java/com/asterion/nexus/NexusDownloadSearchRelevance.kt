package com.asterion.nexus

import java.text.Normalizer
import java.util.Locale
import java.net.URI
import java.net.URLDecoder
import org.json.JSONArray
import org.json.JSONObject

/** Search evidence is positive entity correspondence, not index insertion
 * order. Never infer ownership, equivalence or appreciation from its score. */
internal object NexusDownloadSearchRelevance {
    private val words = Regex("[\\p{L}\\p{N}\\p{M}]+")
    fun normalize(value:String):String = Normalizer.normalize(value,Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
    private fun tokens(value:String) = words.findAll(normalize(value)).map{it.value}.toList()
    private fun compact(value:String)=tokens(value).joinToString("")
    private fun urlEvidence(value:String):String = runCatching {
        val uri=URI(value)
        URLDecoder.decode(uri.rawPath.orEmpty().replace("+","%2B"),"UTF-8")+" "+
            URLDecoder.decode(uri.rawQuery.orEmpty(),"UTF-8")
    }.getOrDefault("")
    /**
     * Local catalogue terms can independently qualify a complete media work
     * only through its indexed semantic descriptors. Latin prefixes are
     * discovery candidates, not positive correspondence ("Marmalades" is
     * not the named creator "Marmalade"). Preserve Unicode-width/spelling
     * variants and the established unsegmented CJK-name prefix behavior;
     * opaque locators need an observed exact result, not FTS URL tokens.
     */
    fun observedCatalogueFts(query:String):String? {
        if(isLocator(query.trim()))return null
        val original=words.findAll(query.trim()).map{it.value}.toList()
        val normalized=tokens(query)
        if(normalized.isEmpty())return null
        val alternatives=listOf(original,normalized,normalized.takeIf{it.size>1}?.joinToString("")?.let(::listOf).orEmpty())
            .filter{it.isNotEmpty()}.distinct()
        val cjkScripts=setOf(Character.UnicodeScript.HAN,Character.UnicodeScript.HIRAGANA,Character.UnicodeScript.KATAKANA)
        return alternatives.joinToString(" OR "){parts->
            parts.joinToString(" "){word->
                val prefix=word.any{Character.UnicodeScript.of(it.code) in cjkScripts}
                "\""+word+(if(prefix)"*" else "")+"\""
            }.let{if(alternatives.size>1&&parts.size>1)"($it)"else it}
        }
    }
    fun correspondence(query:String, fields:Iterable<String>):Int {
        val q=tokens(query)
        if(q.isEmpty())return 0
        val compactQuery=q.joinToString("")
        val normalized=fields.map(::tokens).filter{it.isNotEmpty()}
        if(normalized.any{it==q})return 100
        if(normalized.any{it.joinToString("")==compactQuery})return 95
        if(normalized.any{f->f.windowed(q.size).any{it==q}})return 90
        // Japanese / Chinese unsegmented names can be embedded in titles.
        // Do not match arbitrary Latin prefixes inside unrelated product names.
        val cjk=compactQuery.any{Character.UnicodeScript.of(it.code) in setOf(
            Character.UnicodeScript.HAN,Character.UnicodeScript.HIRAGANA,Character.UnicodeScript.KATAKANA)}
        if(cjk&&normalized.any{it.joinToString("").contains(compactQuery)})return 85
        if(normalized.any{f->
            // Exact adjacent lexical components also match a username
            // split by spaces, punctuation or width variants.
            f.indices.any{from->
                var joined=""
                var i=from
                while(i<f.size&&joined.length<compactQuery.length){joined+=f[i];i++}
                joined==compactQuery
            }
        })return 80
        if(q.size>1&&normalized.flatten().containsAll(q))return 60
        return 0
    }
    fun publisher(query:String,title:String,description:String?,url:String):Int=
        correspondence(query,listOf(title,description.orEmpty(),urlEvidence(url)))
    private fun exactUrl(query:String,url:String):Boolean = runCatching {
        val a=URI(query.trim()).normalize()
        val b=URI(url.trim()).normalize()
        a.scheme?.lowercase(Locale.ROOT) in setOf("http","https")&&
            a.scheme.equals(b.scheme,true)&&a.host!=null&&a.host.equals(b.host,true)&&a.port==b.port&&
            a.rawPath.orEmpty().trimEnd('/')==b.rawPath.orEmpty().trimEnd('/')&&a.rawQuery==b.rawQuery
    }.getOrDefault(false)
    private fun isLocator(value:String)=value.startsWith("http://",true)||value.startsWith("https://",true)||value.startsWith("magnet:",true)
    fun work(query:String,title:String,fields:Iterable<String>,url:String):Int=
        if(exactUrl(query,url))100 else if(isLocator(query.trim()))0 else
            correspondence(query,(listOf(title)+fields).filterNot(::isLocator))

    /** Typed entity descriptors only. Arbitrary provenance, URLs, serialized
     * transport fields, and JSON object keys cannot qualify a work. */
    fun workFields(row:JSONObject):List<String> = buildList{
        fun values(value:Any?){
            when(value){
                is String->if(!isLocator(value.trim()))add(value)
                is JSONArray->for(i in 0 until value.length())values(value.opt(i))
            }
        }
        for(key in listOf("title","originalTitle","translatedTitle","alternativeTitle","alternativeNames","aliases",
            "searchIdentityAliases","publisherCreatorHandles","creator","creditedNames","artist","artistName","author","authors","performer",
            "performers","character","characterName","series","seriesName","bookTitle","recordingTitle",
            "username","handle","artistId","postId","episode","tags","genre","genres","gameTitle","releaseRole","gameVersion","releaseVersion","version","platform"))values(row.opt(key))
    }

    /** A returned post needs actual provider identity. A search hit naming
     * an account does not authorize unrelated quoted/replied media. */
    fun providerSelection(url:String,row:JSONObject):Boolean = runCatching {
        val uri=URI(url);val host=uri.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.")
        if(!uri.scheme.equals("https",true)||uri.userInfo!=null||uri.port !in setOf(-1,443))return@runCatching false
        val parts=uri.path.orEmpty().trim('/').split('/').filter(String::isNotBlank)
        when(host){
            "pixiv.net"->{
                // Pixiv's actual public profiles and posts are frequently
                // published under /en, /ja or /zh-cn. The locale is not a
                // different creator or publication and must not defeat an
                // exact ID match. Do not equate another account's roster
                // or an unrelated quoted post with this selected identity.
                val path=if(parts.firstOrNull()?.matches(Regex("[a-z]{2}(?:-[a-z]{2})?",RegexOption.IGNORE_CASE))==true)parts.drop(1)else parts
                row.optString("site")=="Pixiv"&&path.size>=2&&path[1].matches(Regex("[1-9][0-9]*"))&&when(path[0]){
                    "users"->row.optString("artistId")==path[1]&&(path.size==2||path.size==3&&path[2] in setOf("artworks","illustrations","manga"))
                    "artworks"->row.optString("postId")==path[1]&&path.size==2
                    else->false
                }
            }
            "x.com","twitter.com"->row.optString("site")=="X"&&when {
                parts.size==1->row.optString("artist").equals(parts[0],true)&&parts[0].matches(Regex("[A-Za-z0-9_]{1,15}"))
                parts.size>=3&&parts[parts.lastIndex-1]=="status"->row.optString("postId")==parts.last()&&parts.last().matches(Regex("[1-9][0-9]*"))
                else->false
            }
            else->false
        }
    }.getOrDefault(false)

    fun qualifiedWork(query:String,title:String,row:JSONObject,memberUrls:List<String>):Boolean =
        work(query,title,workFields(row),row.optString("workUrl"))>0||
            providerSelection(query,row)||memberUrls.any{exactUrl(query,it)}

    fun publisherBoundWork(query:String,hitTitle:String,hitUrl:String,title:String,row:JSONObject,memberUrls:List<String>):Boolean=
        qualifiedWork(query,title,row,memberUrls)||
            correspondence(query,listOf(hitTitle))>0&&
                (providerSelection(hitUrl,row)||memberUrls.size==1&&
                    exactUrl(hitUrl,row.optString("workUrl"))&&exactUrl(hitUrl,memberUrls.single()))
    /** Only lexical forms of the same requested spelling. No speculative
     * unrelated interests or fixed per-site name lists. */
    fun normalizedVariants(query:String):List<String>{
        if(isLocator(query.trim())||query.trim().startsWith("www.",true)||query.contains("://"))return emptyList()
        val n=normalize(query).trim()
        return listOf(n,tokens(query).joinToString(" "),compact(query))
            .filter{it.isNotBlank()&&it!=query.trim()}.distinct()
    }
    /** Alternative retrieval wording for an index that returned no
     * positively corresponding publishers or qualified media. The identity
     * term remains unchanged when evaluating a discovered work. No site,
     * creator, language of content, or unobserved alias is presumed. */
    data class MediaProbe(val retrieval:String,val qualification:String)
    fun mediaProbeVariants(query:String,module:String?):List<MediaProbe>{
        val identity=query.trim()
        if(identity.isEmpty()||isLocator(identity)||identity.startsWith("www.",true)||identity.contains("://")||
            tokens(identity).isEmpty())return emptyList()
        val literal=identity.replace('\\',' ').replace('"',' ').trim().replace(Regex("\\s+")," ")
        if(literal.isEmpty())return emptyList()
        val quoted='"'+literal+'"'
        val hints=when(module){
            "Artworks"->listOf("illustrator artwork","イラスト")
            "Cosplays"->listOf("cosplay photography")
            "Books"->listOf("novel manga","chapters")
            "Audio"->listOf("music recording","artist")
            "3D Assets"->listOf("3D model","character model")
            "Games"->listOf("game release")
            "Torrents"->listOf("torrent")
            "Hentai"->listOf("animation episodes")
            "Porn"->listOf("performer video")
            else->listOf("creator gallery","original media")
        }
        // The Bing public-query interface already enforces a 180-character
        // privacy/transport extent. Longer hints are omitted, not truncated
        // into a different owner identity.
        return (listOf(quoted)+hints.map{"$quoted $it"}).distinct()
            .filter{it!=identity&&it.length<=180}.map{MediaProbe(it,identity)}
    }
    /** The path of an actual selected creator profile is identity evidence,
     * unlike an arbitrary transport or media URL. The caller must pass the
     * source's typed author/creator URL or a unique rel=author link. */
    fun creatorProfileHandle(workUrl:String,profileUrl:String):String?=runCatching {
        val work=URI(workUrl);val profile=URI(profileUrl)
        if(profile.scheme?.lowercase(Locale.ROOT) !in setOf("http","https")||
            profile.host.isNullOrBlank()||!profile.host.equals(work.host,true)||
            profile.rawUserInfo!=null||profile.rawQuery!=null||profile.rawFragment!=null)return@runCatching null
        val path=profile.rawPath.orEmpty().trimEnd('/')
        if(path.isBlank()||path==work.rawPath.orEmpty().trimEnd('/'))return@runCatching null
        selectedProfileHandle(profileUrl)
    }.getOrNull()
    /** The caller already proved this actual publisher profile or blog
     * selection; obtain only its positive non-generic path handle. */
    fun selectedProfileHandle(profileUrl:String):String?=runCatching{
        val profile=URI(profileUrl)
        if(profile.scheme?.lowercase(Locale.ROOT) !in setOf("http","https")||profile.host.isNullOrBlank()||
            profile.rawUserInfo!=null||profile.rawQuery!=null||profile.rawFragment!=null)return@runCatching null
        val path=profile.rawPath.orEmpty().trimEnd('/')
        val last=URLDecoder.decode(path.substringAfterLast('/').replace("+","%2B"),"UTF-8").removePrefix("@")
        if(last.isBlank()||last.lowercase(Locale.ROOT) in setOf("author","authors","creator","creators","profile","profiles","user","users","about","index","index.html")||
            !last.matches(Regex("[\\p{L}\\p{N}\\p{M}_.-]+"))||
            last.endsWith(".html",true)||last.endsWith(".php",true))null else last
    }.getOrNull()
    /** Aliases must be attached to a single selected publisher identity.
     * A matched title or tag does not authorize exploring an unrelated
     * creator simply because both appear on the same work. */
    fun qualifiedAliasVariants(query:String,groups:List<List<String>>):List<String> =
        groups.filter{correspondence(query,it)>0}.flatten().map(String::trim)
            .filter{it.isNotBlank()&&it!=query.trim()}.distinct()
}

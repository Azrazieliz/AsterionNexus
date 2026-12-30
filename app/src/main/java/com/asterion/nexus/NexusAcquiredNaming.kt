package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import java.security.MessageDigest

/** Publisher-specific identity facts remain separate from visual guesses,
 * generic uploader names, and preference descriptors. */
internal object NexusAcquiredNaming {
    private const val FIELD="publisherNaming"
    fun label(value:String):String?=Normalizer.normalize(value.trim(),Normalizer.Form.NFC)
        .takeIf{it.isNotBlank()&&it!="."&&it!=".."&&it.none{c->c=='/'||c=='\\'||c.isISOControl()}&&it.toByteArray(Charsets.UTF_8).size<=255}
    private fun fold(value:String)=Normalizer.normalize(value,Normalizer.Form.NFC).lowercase(Locale.ROOT)
    private fun names(value:Any?):List<String>?{
        if(value==null||value==JSONObject.NULL)return null
        return when(value){
            is String->label(value)?.let(::listOf)
            is JSONObject->label(value.optString("name"))?.let(::listOf)
            is JSONArray->{
                val all=ArrayList<String>()
                for(i in 0 until value.length())all.addAll(names(value.opt(i))?:return null)
                all.takeIf{it.isNotEmpty()}
            }
            else->null
        }
    }
    private fun canonical(values:List<String>):List<String> = values.distinctBy(::fold).sortedBy(::fold)
    /** Display names are never the identity of a typed Person. A
     * publisher-declared stable profile or explicitly scoped person ID
     * remains unchanged when that person is credited under another label. */
    data class Actress(val name:String,val identity:String?,val sourceIdentity:String?=null){
        internal val key:String get()=identity?:"legacy-name:"+fold(name)
    }
    private fun digest(raw:String)=MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        .joinToString(""){"%02x".format(it)}
    private fun origin(page:String?):String? {
        return runCatching{
            val uri=java.net.URI(page?:return null)
            val scheme=uri.scheme?.lowercase(Locale.ROOT);val host=uri.host?.lowercase(Locale.ROOT)
            if(scheme !in setOf("http","https")||host==null||uri.userInfo!=null)return null
            scheme+"://"+host+(if(uri.port>=0)":"+uri.port else "")
        }.getOrNull()
    }
    private fun text(value:Any?):String?=when(value){
        is String->value.trim().takeIf{it.isNotBlank()&&it.none(Char::isISOControl)}
        is Int,is Long->value.toString()
        else->null
    }
    private fun profile(raw:String,page:String?):String? {
        return runCatching{
            if(raw.startsWith("#"))return null
            val parsed=java.net.URI(raw)
            val uri=(if(parsed.isAbsolute)parsed else java.net.URI(page?:return null).resolve(parsed)).normalize()
            if(uri.scheme.equals("urn",true))return "urn:"+uri.rawSchemeSpecificPart
            val scope=origin(uri.toString())?:return null
            val path=uri.rawPath.orEmpty().ifEmpty{"/"}
            if(path=="/"&&uri.rawQuery==null&&uri.rawFragment==null)return null
            if(uri.rawQuery?.split('&')?.any{it.substringBefore('=').lowercase(Locale.ROOT) in
                    setOf("token","access_token","auth","authorization","signature","session","password","secret","key")}==true)return null
            val result=scope+path+(uri.rawQuery?.let{"?"+it}?:"")+(uri.rawFragment?.let{"#"+it}?:"")
            val publication=page?.let{java.net.URI(it).normalize()}
            if(publication!=null&&origin(page)==scope&&publication.rawPath==uri.rawPath&&publication.rawQuery==uri.rawQuery)return null
            result
        }.getOrNull()
    }
    private fun personIdentity(person:JSONObject,page:String?):Pair<String,String>?{
        fun bound(kind:String,source:String)=(kind+":"+digest(source)) to source
        // Prefer a stable declared Person ID over an alias/display URL.
        // Work-local JSON-LD anchors never identify a person across works.
        val explicit=text(person.opt("@id"))
        if(explicit!=null&&!explicit.matches(Regex("[A-Za-z0-9._-]+")))
            profile(explicit,page)?.let{return bound("person-profile",it)}
        val publisher=origin(page)
        if(publisher!=null){
            val identifier=person.opt("identifier");val typed=identifier as? JSONObject
            val raw=text(typed?.opt("value")?:identifier)
            if(raw!=null){
                val namespace=text(typed?.opt("propertyID")).orEmpty()
                return bound("publisher-person-id",JSONArray(listOf(publisher,"identifier",namespace,raw)).toString())
            }
            text(person.opt("id"))?.let{return bound("publisher-person-id",JSONArray(listOf(publisher,"id",it)).toString())}
            explicit?.takeIf{it.matches(Regex("[A-Za-z0-9._-]+"))}?.let{
                return bound("publisher-person-id",JSONArray(listOf(publisher,"@id",it)).toString())
            }
        }
        // A positive exact profile URI can be globally linked by the
        // publisher; unrelated raw IDs/names on other sites cannot.
        text(person.opt("url"))?.let{profile(it,page)?.let{return bound("person-profile",it)}}
        return null
    }
    private fun people(value:Any?,page:String?):List<Actress>? {
        return when(value){
            is String->label(value)?.let{listOf(Actress(it,null))}
            is JSONObject->label(value.optString("name"))?.let{name->
                val identity=personIdentity(value,page)
                listOf(Actress(name,identity?.first,identity?.second))
            }
            is JSONArray->{
                val all=ArrayList<Actress>()
                for(i in 0 until value.length())all.addAll(people(value.opt(i),page)?:return null)
                all.takeIf{it.isNotEmpty()}
            }
            else->null
        }
    }
    private fun canonicalPeople(values:List<Actress>):List<Actress> = values.groupBy{it.key}
        .values.map{group->group.sortedWith(compareBy<Actress>({fold(it.name)},{it.name})).first()}.sortedBy{it.key}
    private fun labels(values:List<Actress>)=values.map{fold(it.name)}.distinct().sorted()
    /** Reconcile only positive typed identity sets. A name-only field may
     * corroborate their displayed labels but cannot merge different IDs. */
    private fun reconcile(values:List<List<Actress>>):List<Actress>?{
        if(values.isEmpty())return null
        val canonical=values.map(::canonicalPeople)
        val strongest=canonical.filter{it.any{person->person.identity!=null}}
        val selected=(strongest.firstOrNull()?:canonical.first())
        if(canonical.any{other->
            if(other.any{it.identity!=null}&&selected.map{it.key}!=other.map{it.key})true
            else if(other.none{it.identity!=null}&&labels(selected)!=labels(other))true
            else false
        })return null
        return selected
    }
    /** A cast list with unspecified gender/roles is not an actress roster.
     * Explicit actress-only credits, or a full typed cast whose entries each
     * have a declared gender, can establish the exact unordered combination. */
    fun extract(row:JSONObject,publisherPage:String?=null):JSONObject{
        val out=JSONObject()
        val explicit=listOf("actresses","actress").mapNotNull{people(row.opt(it),publisherPage)}
        fun typedCast(field:String):List<Actress>?{
            val cast:List<JSONObject?> = when(val value=row.opt(field)){
                is JSONArray->List(value.length()){value.optJSONObject(it)}
                is JSONObject->listOf(value)
                else->emptyList()
            }
            fun gender(person:JSONObject)=person.optString("gender").substringAfterLast('/').substringAfterLast('#').lowercase(Locale.ROOT)
            if(cast.isEmpty()||cast.any{person->person==null||people(person,publisherPage)==null||gender(person) !in setOf("female","male","woman","man")})return null
            return cast.filterNotNull().filter{gender(it) in setOf("female","woman")}.flatMap{checkNotNull(people(it,publisherPage))}
        }
        val typed=listOfNotNull(typedCast("actor"),typedCast("performer"))
        val actress=reconcile(explicit+typed)
        if(actress!=null&&actress.isNotEmpty()){
            out.put("actresses",JSONArray(actress.map{it.name}))
            out.put("actressIdentities",JSONArray(actress.map{person->JSONObject().put("name",person.name).apply{
                person.identity?.let{id->put("identity",id).put("sourceIdentity",checkNotNull(person.sourceIdentity))}
            }}))
        }
        val typedModel=row.optJSONObject("model")?.takeIf{it.optString("@type").substringAfterLast('/').substringAfterLast('#')=="Person"}
        val cosplay=listOfNotNull(names(row.opt("cosplayer"))?.let(::canonical),names(typedModel)?.let(::canonical)).distinct().singleOrNull()
        val performer=names(row.opt("performer"))?.let(::canonical)
        if(cosplay!=null)cosplay.singleOrNull()?.let{out.put("cosplayer",it)}
        else performer?.singleOrNull()?.let{out.put("singlePerformer",it)}
        names(row.opt("character"))?.let(::canonical)?.singleOrNull()?.let{out.put("character",it)}
        names(row.opt("transformation"))?.singleOrNull()?.let{out.put("transformation",it)}
        names(row.opt("objectName"))?.singleOrNull()?.let{out.put("object",it)}
        return out
    }
    fun retained(facts:JSONObject):JSONObject=facts.optJSONObject(FIELD)?:JSONObject()
    fun actressRoster(facts:JSONObject):List<Actress>?{
        val row=retained(facts)
        val typed=row.optJSONArray("actressIdentities")?.let{list->
            val result=ArrayList<Actress>()
            for(i in 0 until list.length()){
                val person=list.optJSONObject(i)?:return null
                val name=label(person.optString("name"))?:return null
                val id=person.optString("identity").takeIf{it.isNotBlank()}
                val source=text(person.opt("sourceIdentity"))
                if(id!=null&&(!id.matches(Regex("(?:person-profile|publisher-person-id):[a-f0-9]{64}"))||
                    source==null||id.substringAfter(':')!=digest(source)))return null
                if(id==null&&source!=null)return null
                result.add(Actress(name,id,source))
            }
            result.takeIf{it.isNotEmpty()}
        }
        val nested=names(row.opt("actresses"))?.map{Actress(it,null)}
        val page=text(facts.opt("workUrl"))
        val legacy=listOf("actresses","actress").mapNotNull{people(facts.opt(it),page)}
        return reconcile(listOfNotNull(typed,nested)+legacy)?.takeIf{it.isNotEmpty()}
    }
    fun displayNames(roster:List<Actress>):List<String> = roster.sortedWith(compareBy<Actress>({fold(it.name)},{it.key})).map{it.name}
    fun actresses(facts:JSONObject):List<String>?=actressRoster(facts)?.let(::displayNames)
    /** Legacy name-only hash stays stable for historical provisional
     * allocations. Typed rosters use separate exact unordered IDs. */
    fun combination(names:List<String>):String {
        require(names.isNotEmpty());return digest(JSONArray(canonical(names).map(::fold)).toString())
    }
    fun rosterCombination(roster:List<Actress>):String{
        require(roster.isNotEmpty())
        return if(roster.none{it.identity!=null})combination(roster.map{it.name})
        else digest(JSONArray(canonicalPeople(roster).map{it.key}).toString())
    }
    /** Only an exact retained member with unique matching displayed names
     * can witness a later positive ID for an old name-only allocation.
     * This is not a global alias between two name/ID groups. */
    fun retainedContinuity(current:List<Actress>,retained:List<Actress>):Boolean=
        current.all{it.identity!=null}&&retained.all{it.identity==null}&&current.size==retained.size&&
            labels(current).size==current.size&&labels(current)==labels(retained)
    fun performer(facts:JSONObject):String?=retained(facts).let{row->
        val model=facts.optJSONObject("model")?.takeIf{it.optString("@type").substringAfterLast('/').substringAfterLast('#')=="Person"}
        val candidates=listOfNotNull(label(row.optString("cosplayer")),label(row.optString("singlePerformer")),
            names(facts.opt("cosplayer"))?.singleOrNull(),names(model)?.singleOrNull())
        candidates.distinct().singleOrNull()
    }
    fun character(facts:JSONObject):String?=(listOfNotNull(label(retained(facts).optString("character")))+
        names(facts.opt("character")).orEmpty()).distinct().singleOrNull()
    data class Model(val character:String?,val objectName:String?,val transformation:String?)
    fun model(facts:JSONObject):Model?{
        val nested=retained(facts)
        val characters=(listOfNotNull(label(nested.optString("character")))+names(facts.opt("character")).orEmpty()).distinct()
        val objects=(listOfNotNull(label(nested.optString("object")))+names(facts.opt("objectName")).orEmpty()).distinct()
        val forms=(listOfNotNull(label(nested.optString("transformation")))+names(facts.opt("transformation")).orEmpty()).distinct()
        if(characters.size>1||objects.size>1||forms.size>1||characters.isNotEmpty()==objects.isNotEmpty()||
            objects.isNotEmpty()&&forms.isNotEmpty())return null
        return Model(characters.singleOrNull(),objects.singleOrNull(),forms.singleOrNull())
    }
    /** The publisher's exact selected title may itself explicitly state a
     * numbered episode. Do not recover a number from an arbitrary filename,
     * loose numeral, translated nickname, or incomplete series marker. */
    fun episode(facts:JSONObject,title:String=""):Pair<String,Long>?{
        val series=names(facts.opt("series"))?.singleOrNull()
        val number=facts.optString("episode").toLongOrNull()?.takeIf{it>0}
        val explicit=Regex("^(.+?)\\s+(?:[-–—:]\\s*)?(?:episode|ep\\.)\\s+([0-9]+)$",RegexOption.IGNORE_CASE)
            .matchEntire(title.trim())?.let{match->
                val stated=label(match.groupValues[1].trim().trimEnd('-',':','–','—'))?:return@let null
                val n=match.groupValues[2].toLongOrNull()?.takeIf{it>0}?:return@let null
                stated to n
            }
        if(explicit!=null&&(series!=null&&!series.equals(explicit.first,true)||number!=null&&number!=explicit.second))return null
        if(series!=null&&number!=null)return series to number
        if(explicit!=null)return (series?:explicit.first) to (number?:explicit.second)
        return null
    }
    fun filename(stem:String,extension:String,number:Long?=null):String?{
        val exact=label(stem)?:return null
        require(extension.matches(Regex("[a-z0-9]+(?:\\.[a-z0-9]+)*")))
        return (exact+(number?.let{" $it"}?:"")+"."+extension).takeIf{it.toByteArray(Charsets.UTF_8).size<=255}
    }
}

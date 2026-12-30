package com.asterion.nexus

import org.json.JSONObject
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusDownloadV11Contract.Output

/** A catalogue language label is not an attestation of every selected
 * payload. Keep exact source-linked declarations separate from descriptive
 * work, site, interface, title and prior prediction metadata. */
internal object NexusDownloadV11BookLanguage {
    private const val memberSchema="nexus.book-member-language/1"
    private const val editionSchema="nexus.book-edition-language/1"
    fun language(raw:String?):String?{
        val value=raw?.trim()?.lowercase(java.util.Locale.ROOT)?.takeIf{it.isNotBlank()}?:return null
        // Actual publisher language fields frequently contain full names
        // rather than ISO codes. Treat these explicit declarations exactly
        // as their equivalent codes, never infer from the website UI.
        when(value){
            "english","eng","英語","영어","英语"->return "en"
            "japanese","日本語","日语","일본어"->return "ja"
            "korean","한국어","조선말","韓国語","韩语","韓語"->return "ko"
            "chinese","simplified chinese","traditional chinese","mandarin","中文","漢語","汉语","简体中文","簡體中文","繁体中文","繁體中文","中国語","중국어"->return "zh"
        }
        if(!value.matches(Regex("[a-z]{2,3}(-[a-z0-9]{2,8})*")))return null
        return value.substringBefore('-').let{when(it){"eng"->"en";"jpn"->"ja";"zho","chi"->"zh";"kor"->"ko";"fra","fre"->"fr";"deu","ger"->"de";"spa"->"es";"por"->"pt";"rus"->"ru";"und","mul","zxx","mis"->null;else->it}}
    }
    private fun json(raw:String)=JSONObject(raw)
    private fun roster(members:List<Member>):String{
        val state=java.security.MessageDigest.getInstance("SHA-256")
        members.forEachIndexed{index,member->
            if(index>0)state.update(10.toByte())
            val meta=json(member.metadata)
            state.update(JSONObject().put("id",member.id).put("url",member.url).put("method",member.method)
                .put("key",meta.optString("memberKey")).put("sourcePage",meta.optString("sourcePage"))
                .put("sha",member.sha256?:JSONObject.NULL).put("bytes",member.bytes?:JSONObject.NULL).toString().toByteArray(Charsets.UTF_8))
        }
        return state.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    fun memberEvidence(id:String,url:String,key:String,sourcePage:String,raw:String?,conflict:Boolean):JSONObject?{
        val normalized=language(raw)
        if(normalized==null&&!conflict)return null
        return JSONObject().put("schema",memberSchema).put("memberId",id).put("sourceUrl",url)
            .put("memberKey",key).put("sourcePage",sourcePage).put("language",normalized?:JSONObject.NULL)
            .put("conflict",conflict).put("authority","publisher-explicit-member")
    }
    private fun bound(member:Member):JSONObject?{
        val meta=json(member.metadata);val row=meta.optJSONObject("sourceLanguageEvidence")?:return null
        return row.takeIf{it.optString("schema")==memberSchema&&it.optString("authority") in setOf("publisher-explicit-member","publisher-exact-single-edition-roster")&&
            it.optString("memberId")==member.id&&it.optString("sourceUrl")==member.url&&
            it.optString("memberKey").isNotBlank()&&it.optString("memberKey")==meta.optString("memberKey")&&
            it.optString("sourcePage").isNotBlank()&&it.optString("sourcePage")==meta.optString("sourcePage")&&
            (it.optString("authority")=="publisher-explicit-member"||it.optJSONObject("sourceEdition")?.let{proof->
                proof.optString("schema")==editionSchema&&proof.optString("authority")=="publisher-selected-complete-typed-roster"&&
                proof.optInt("members")==1&&proof.optString("sourceWorkUrl")==it.optString("sourcePage")&&
                proof.optString("language")==it.optString("language")&&it.optString("sourceMemberId").isNotBlank()&&
                proof.optString("roster")==roster(listOf(member.copy(id=it.getString("sourceMemberId"))))
            }==true)}
    }
    fun editionEvidence(address:String,members:List<Member>,raw:String):JSONObject?{
        val declared=language(raw)?:return null
        if(members.isEmpty()||members.any{member->bound(member)?.let{it.optBoolean("conflict")||language(it.optString("language"))?.let{it!=declared}==true}==true})return null
        return JSONObject().put("schema",editionSchema).put("authority","publisher-selected-complete-typed-roster")
            .put("sourceWorkUrl",address).put("language",declared).put("members",members.size).put("roster",roster(members))
    }
    private fun exactEdition(meta:JSONObject,members:List<Member>):JSONObject?=meta.optJSONObject("sourceEditionLanguageEvidence")?.takeIf{row->
        row.optString("schema")==editionSchema&&row.optString("authority")=="publisher-selected-complete-typed-roster"&&
            row.optString("sourceWorkUrl")==meta.optString("workUrl")&&row.optInt("members")==members.size&&row.optString("roster")==roster(members)
    }
    /** A verified single-volume typed attachment may carry its exact
     * source edition declaration when embedded in an independently ordered
     * parent roster. Do not copy the parent series language to its leaves. */
    fun singleVolumeEvidence(work:Work,member:Member):Member{
        if(!work.completeInventory||work.members!=listOf(member)||bound(member)!=null)return member
        val proof=exactEdition(json(work.metadata),work.members)?:return member
        val meta=json(member.metadata)
        if(meta.optString("sourcePage")!=proof.optString("sourceWorkUrl")||meta.optString("memberKey").isBlank())return member
        val row=memberEvidence(member.id,member.url,meta.getString("memberKey"),meta.getString("sourcePage"),proof.optString("language"),false)?:return member
        return member.copy(metadata=meta.put("sourceLanguageEvidence",row.put("authority","publisher-exact-single-edition-roster")
            .put("sourceEdition",proof).put("sourceMemberId",member.id)).toString())
    }
    fun rekey(member:Member,newId:String):Member{
        val meta=json(member.metadata)
        val evidence=bound(member)
        if(evidence!=null)meta.put("sourceLanguageEvidence",evidence.put("memberId",newId))
        else meta.remove("sourceLanguageEvidence")
        return member.copy(id=newId,metadata=meta.toString())
    }
    data class Assessment(val sourceHint:String,val provenance:JSONObject)
    fun assess(work:Work,output:Output,derived:Set<String>):Assessment{
        val byId=work.members.associateBy(Member::id)
        require(byId.size==work.members.size)
        val selected=output.memberIds.map(byId::get)
        require(selected.isNotEmpty()&&selected.none{it==null}&&output.memberIds.distinct().size==output.memberIds.size)
        val members=selected.filterNotNull()
        val actual=members.map{member->if(member.id in derived)null else bound(member)}
        val explicit=actual.map{row->row?.let{language(it.optString("language"))}}
        val known=explicit.filterNotNull().toSet()
        val conflict=actual.any{it?.optBoolean("conflict")==true}
        val workMeta=json(work.metadata)
        // A broad source label can apply only to the same complete,
        // publisher-selected typed roster. A related edition, generated
        // chapter, custom/torrent subset or retained translated derivative
        // cannot inherit this claim merely through copied work metadata.
        val full=work.completeInventory&&derived.none{it in output.memberIds}&&members.size==work.members.size&&
            members.map(Member::id).toSet()==byId.keys
        val variant=workMeta.optJSONObject("englishSourceVariant")
        val variantMeta=variant?.takeIf{route->
            route.optString("schema")=="nexus.english-source-variant/1"&&
                route.optJSONObject("origin")?.optString("workUrl")==workMeta.optString("workUrl")&&
                route.optJSONObject("workMetadata")?.let{actual->route.optString("sourceUrl")==actual.optString("workUrl")&&
                    route.optJSONObject("declared")?.let{claim->NexusDownloadV11Specialist.matchingEnglishVariant(route.getJSONObject("origin"),claim,actual)}==true}==true
        }?.optJSONObject("workMetadata")
        val sourceMeta=if(full)NexusDownloadV11BookCoverage.originalOnlyMetadata(work)else null
        val edition=if(full)exactEdition(sourceMeta?:variantMeta?:workMeta,work.members)else null
        val editionLanguage=edition?.let{language(it.optString("language"))}
        val contradictory=conflict||known.size>1||editionLanguage!=null&&known.any{it!=editionLanguage}
        val attested=if(contradictory)null else if(editionLanguage!=null)editionLanguage else known.singleOrNull()?.takeIf{explicit.all{lang->lang==it}}
        return Assessment(if(contradictory||members.any{it.method=="novel-text"})"mul" else attested.orEmpty(),JSONObject().put("schema","nexus.book-source-language-assessment/1")
            .put("state",when{contradictory->"mixed-or-conflicting";members.any{it.method=="novel-text"}->"unqualified-generated-projection";attested!=null->"source-attested";known.isNotEmpty()->"partial-source-attestation";else->"unknown"})
            .put("attestedLanguage",attested?.takeUnless{members.any{it.method=="novel-text"}}?:JSONObject.NULL).put("selectedRoster",roster(members))
            .put("memberCount",members.size).put("exactDeclaredMemberCount",explicit.count{it!=null})
            .put("derivedMemberCount",members.count{it.id in derived}).put("editionAuthority",edition?:JSONObject.NULL)
            .put("declaredLanguages",org.json.JSONArray(known.sorted())).put("independentlyIdentified",false))
    }
}

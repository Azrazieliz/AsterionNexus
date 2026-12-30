package com.asterion.nexus

import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.asterion.nexus.NexusDownloadV11Contract.Work
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/** Compare an actual complete original publisher chapter inventory with a
 * separately observed, reciprocal exact-English-edition inventory. Neither
 * a complete local English catalogue nor a compressed display ordinal is
 * evidence that all original chapters have an English counterpart. */
internal object NexusDownloadV11BookCoverage{
    private const val schema="nexus.english-source-composition/2"
    private const val marker="englishVariantMember"
    private val chapter=Regex("(?i)\\b(?:chapter|chapitre|ch[.]?)\\s*[-_:#.]?\\s*([0-9]+(?:[._][0-9]+)?)")
    private val volume=Regex("(?i)\\b(?:volume|vol[.]?)\\s*[-_:#.]?\\s*([0-9]+(?:[._][0-9]+)?)")
    private fun json(raw:String)=JSONObject(raw)
    private fun text(o:JSONObject,k:String)=o.optString(k).takeIf{it.isNotBlank()&&it!="null"}
    private fun decimal(raw:String?):String?=raw?.replace('_','.')?.toBigDecimalOrNull()?.takeIf{it.signum()>=0}
        ?.stripTrailingZeros()?.toPlainString()
    private fun number(meta:JSONObject):String?=decimal(text(meta,"number"))
        ?:decimal(chapter.find(meta.optString("chapterTitle"))?.groupValues?.get(1))
    private fun volumeLabel(meta:JSONObject):String?=decimal(text(meta,"originalVolumeLabel"))
        ?:decimal(volume.find(meta.optString("chapterTitle"))?.groupValues?.get(1))
    private fun image(m:Member)=m.mime.startsWith("image/")||m.name.substringAfterLast('.',"").lowercase() in setOf("jpg","jpeg","png","webp","gif","avif","bmp")
    data class Unit(val key:String,val members:List<Member>,val chapterOrdinal:Int,val volumeOrdinal:Int,val pageCount:Int)
    data class Plan(val members:List<Member>,val coverage:JSONObject,val englishUnits:Int,val originalUnits:Int,
                    val donorIds:Set<String>)
    private fun units(work:Work,format:String):List<Unit>?{
        val data=json(work.metadata)
        if(!work.completeInventory||work.members.isEmpty()||data.optString("inventorySource")!="exact-publisher-title"||
            data.optString("bookFormat")!=format||work.members.map{it.id}.distinct().size!=work.members.size)return null
        val grouped=linkedMapOf<Pair<Int,Int>,MutableList<Member>>()
        for(member in work.members){
            val m=json(member.metadata)
            val ch=m.optInt("chapterOrdinal",0)
            val vol=m.optInt("volumeOrdinal",1)
            if(ch<=0||vol<=0||!GalleryListing.retainable(member.url))return null
            if(format=="written"){
                if(member.method!="novel-chapter"||m.optString("role")!="written-chapter")return null
            }else if(!image(member)||member.method!="direct"||m.optString("role")!="book-page")return null
            grouped.getOrPut(vol to ch){mutableListOf()}.add(member)
        }
        val groups=grouped.entries.toList()
        if(groups.map{it.key}!=groups.map{it.key}.sortedWith(compareBy<Pair<Int,Int>>{it.first}.thenBy{it.second}))return null
        if(groups.groupBy{it.key.first}.values.any{g->g.map{it.key.second}!=(1..g.size).toList()})return null
        if(groups.map{it.key.first}.distinct()!=(1..groups.map{it.key.first}.distinct().size).toList())return null
        val labels=groups.map{volumeLabel(json(it.value.first().metadata))}
        if(labels.any{it!=null}&&labels.any{it==null})return null
        val out=mutableListOf<Unit>()
        for((index,entry) in groups.withIndex()){
            val (ordinal,members)=entry
            val first=json(members.first().metadata)
            val n=number(first)?:return null
            val v=labels[index]
            if(members.any{number(json(it.metadata))!=n||volumeLabel(json(it.metadata))!=v})return null
            if(v==null&&ordinal.first!=1)return null
            if(format=="written"&&members.size!=1)return null
            if(format=="illustrated"){
                val address=first.optString("chapterUrl")
                if(!GalleryListing.retainable(address)||members.any{!AdaptiveProviderUrl.sameSelection(address,json(it.metadata).optString("chapterUrl"))}||
                    members.map{json(it.metadata).optInt("pageOrdinal")}!=(1..members.size).toList())return null
            }
            out+=Unit((v?: "single")+":"+n,members.toList(),ordinal.second,ordinal.first,members.size)
        }
        if(out.map{it.key}.distinct().size!=out.size)return null
        return out
    }
    /** The positive publisher attachment roster is only the intake
     * authority. Two whole archives must be acquired as private inputs
     * before their actual reading rosters can be compared. */
    private fun archivePlan(origin:Work,english:Work,format:String):Plan?{
        if(!origin.completeInventory||!english.completeInventory||origin.members.isEmpty()||english.members.isEmpty()||
            json(english.metadata).optString("bookFormat")!=format)return null
        val types=if(format=="written")setOf("epub")else setOf("zip","cbz")
        if((origin.members+english.members).any{it.method !in setOf("direct","web-refresh","browser-blob")||
            it.name.substringAfterLast('.',"").lowercase() !in types||!GalleryListing.retainable(it.url)})return null
        if((origin.members+english.members).map(Member::id).distinct().size!=origin.members.size+english.members.size)return null
        fun roster(work:Work):List<Pair<String,Member>>?{
            if(json(work.metadata).optString("inventorySource")!="typed-complete-publisher-volume-roster")return null
            val rows=work.members.mapIndexed{i,m->
                val facts=json(m.metadata)
                if(facts.optInt("volumeOrdinal")!=i+1||!GalleryListing.retainable(facts.optString("volumeSource"))||
                    facts.optString("volumeIdentity").isBlank()||facts.optString("volumeEdition").isBlank())return null
                val label=decimal(text(facts,"originalVolumeLabel"))?:return null
                label to m
            }
            if(rows.map{it.first}.distinct().size!=rows.size||
                rows.map{it.first.toBigDecimal()}!=rows.map{it.first.toBigDecimal()}.sorted())return null
            return rows
        }
        val a=roster(origin);val b=roster(english)
        val single=a==null&&b==null&&origin.members.size==1&&english.members.size==1&&
            json(origin.members.single().metadata).optString("originalVolumeLabel").isBlank()&&
            json(english.members.single().metadata).optString("originalVolumeLabel").isBlank()
        val originalRows=if(single)listOf("single" to origin.members.single())else a?:return null
        val englishRows=if(single)listOf("single" to english.members.single())else b
        val originalLabels=originalRows.map{it.first};val donors=englishRows.orEmpty().toMap()
        val comparable=englishRows!=null&&englishRows.all{it.first in originalLabels}&&
            originalLabels.filter{it in donors}==englishRows.map{it.first}
        val chosen=if(comparable)donors else emptyMap()
        val selected=mutableListOf<Member>();val donorIds=linkedSetOf<String>()
        val volumes=JSONArray()
        for((i,row) in originalRows.withIndex()){
            val (label,member)=row;val donor=chosen[label]
            selected+=member
            donor?.let{selected+=it;donorIds.add(it.id)}
            volumes.put(JSONObject().put("volumeOrdinal",i+1).put("originalVolumeLabel",label)
                .put("originalArchiveMember",member.id).put("englishArchiveMember",donor?.id?:JSONObject.NULL)
                .put("originalArchiveUrl",member.url).put("englishArchiveUrl",donor?.url?:JSONObject.NULL))
        }
        val proof=JSONObject().put("schema",schema).put("format",format)
            .put("archiveComparisonRequired",true).put("originalPublisherInventoryComplete",true)
            .put("englishPublisherInventoryComplete",true).put("englishChapterInventoryComparable",false)
            .put("volumeLabelsComparable",comparable).put("archiveVolumes",volumes)
            .put("alignmentAuthority",if(single)"reciprocal-edition-paired-archive-intake"else "reciprocal-edition-complete-numbered-volume-rosters")
            .put("independentSemanticEquivalence",false)
        if(single)proof.put("originalArchiveMember",originalRows.single().second.id)
            .put("englishArchiveMember",checkNotNull(englishRows).single().second.id).apply{
                remove("archiveVolumes");remove("volumeLabelsComparable")
            }
        return Plan(selected,proof,0,0,donorIds)
    }
    private fun pageClaim(m:Member):Boolean{
        val data=json(m.metadata)
        return data.has("pageTranslationEvidence")||data.optBoolean("pageTranslationEvidenceUnresolved")
    }
    private fun exactPage(member:Member,unit:Unit):Boolean{
        val m=json(member.metadata);val proof=m.optJSONObject("publisherPageRoster")?:return false
        return proof.optString("schema")=="nexus.illustrated-original-roster/1"&&proof.optBoolean("explicitOriginal")&&
            proof.optLong("pageOrdinal")==m.optLong("pageOrdinal")&&proof.optLong("pageTotal")==unit.pageCount.toLong()&&
            AdaptiveProviderUrl.sameSelection(m.optString("chapterUrl"),proof.optString("chapterUrl"))
    }
    /** Match individual available English pages to the actual original
     * roster, not to compressed donor positions. Ambiguous, malformed,
     * duplicate or contradictory claims cannot replace an original. */
    private fun explicitPages(original:Unit,donor:Unit):Map<String,Member>{
        val byOrdinal=original.members.associateBy{json(it.metadata).optLong("pageOrdinal")}
        val candidates=linkedMapOf<String,MutableList<Member>>()
        for(m in donor.members){
            val data=json(m.metadata);val evidence=data.optJSONObject("pageTranslationEvidence")?:continue
            if(data.optBoolean("pageTranslationEvidenceUnresolved")||!exactPage(m,donor)||
                evidence.optString("schema")!="nexus.illustrated-page-translation/1"||
                !AdaptiveProviderUrl.sameSelection(m.url,evidence.optString("donorPageUrl"))||
                !AdaptiveProviderUrl.sameSelection(data.optString("chapterUrl"),evidence.optString("donorChapterUrl"))||
                evidence.optLong("donorPageOrdinal")!=data.optLong("pageOrdinal"))continue
            val actual=byOrdinal[evidence.optLong("ordinal")]?:continue
            val facts=json(actual.metadata)
            if(!exactPage(actual,original)||!AdaptiveProviderUrl.sameSelection(facts.optString("chapterUrl"),evidence.optString("chapterUrl"))||
                !AdaptiveProviderUrl.sameSelection(actual.url,evidence.optString("pageUrl")))continue
            val sha=text(evidence,"sha256");val bytes=evidence.optLong("bytes",-1L).takeIf{it>0}
            // A further asserted digest or extent must agree with
            // independently declared original payload facts, never
            // convert the donor claim itself into original authority.
            if(sha!=null&&actual.sha256?.equals(sha,true)!=true||bytes!=null&&actual.bytes!=bytes)continue
            candidates.getOrPut(actual.id){mutableListOf()}.add(m)
        }
        return candidates.mapNotNull{(id,rows)->rows.singleOrNull()?.let{id to it}}.toMap()
    }
    /** Exact same edition and ordered chapter positions are the positive
     * source roster authority. They do not independently establish that
     * two translations have identical semantic content. For illustrated
     * chapters, unequal actual page rosters are never spliced by position:
     * only explicit, exact original-page correspondence permits partial
     * reuse, otherwise acquire the original chapter. */
    fun plan(origin:Work,english:Work):Plan?{
        val format=json(origin.metadata).optString("bookFormat")
        if(format !in setOf("written","illustrated"))return null
        val original=units(origin,format)?:return archivePlan(origin,english,format)
        if(!english.completeInventory)return null
        val donor=units(english,format)
        val expected=original.associateBy(Unit::key);val candidates=donor.orEmpty().associateBy(Unit::key)
        val comparable=donor!=null&&donor.all{it.key in expected}&&
            original.filter{it.key in candidates}.map(Unit::key)==donor.map(Unit::key)
        // Without a positive comparable English roster, the exact complete
        // original still provides the usable reading source. Never guess
        // an English chapter alignment from names, offsets or partial data.
        val byKey=if(comparable)candidates else emptyMap()
        val result=mutableListOf<Member>()
        val proof=JSONArray();var covered=0
        val donorIds=linkedSetOf<String>()
        for(slot in original){
            val candidate=byKey[slot.key]
            val explicit=format=="illustrated"&&candidate?.members?.any(::pageClaim)==true
            val mapped=if(explicit)explicitPages(slot,checkNotNull(candidate))else emptyMap()
            val useWhole=!explicit&&candidate!=null&&(format=="written"||slot.pageCount==candidate.pageCount)
            fun donorMember(member:Member,originalPage:Member?=null):Member{
                val actual=json(member.metadata)
                val relation=JSONObject().put("schema",schema).put("slot",slot.key)
                    .put("sourceChapterOrdinal",actual.getInt("chapterOrdinal"))
                    .put("sourceVolumeOrdinal",actual.opt("volumeOrdinal")?:JSONObject.NULL)
                actual.put(marker,relation).put("chapterOrdinal",slot.chapterOrdinal)
                if(format=="illustrated")actual.put("volumeOrdinal",slot.volumeOrdinal)
                if(originalPage!=null){
                    val originalFacts=json(originalPage.metadata)
                    relation.put("sourcePageOrdinal",actual.getLong("pageOrdinal")).put("originalPageMemberId",originalPage.id)
                        .put("originalPageUrl",originalPage.url).put("originalPageOrdinal",originalFacts.getLong("pageOrdinal"))
                        .put("pageCorrespondence","explicit-publisher-original-page-relation")
                    actual.put("pageOrdinal",originalFacts.getLong("pageOrdinal"))
                }
                donorIds+=member.id
                return member.copy(metadata=actual.toString())
            }
            val chosen=when{
                useWhole->checkNotNull(candidate).members.map{donorMember(it)}
                explicit->slot.members.map{sourcePage->mapped[sourcePage.id]?.let{donorMember(it,sourcePage)}?:sourcePage}
                else->slot.members
            }
            val fullEnglish=useWhole||explicit&&mapped.size==slot.members.size
            if(fullEnglish)covered++
            result+=chosen
            val row=JSONObject().put("slot",slot.key).put("chapterOrdinal",slot.chapterOrdinal).put("volumeOrdinal",slot.volumeOrdinal)
                .put("originalMembers",JSONArray(slot.members.map(Member::id))).put("originalPageCount",slot.pageCount)
                .put("englishObservedMembers",JSONArray(candidate?.members?.map(Member::id).orEmpty()))
                .put("englishPageCount",candidate?.pageCount?:JSONObject.NULL)
                .put("selectedMembers",JSONArray(chosen.map(Member::id))).put("selection",when{
                    fullEnglish->"existing-english"
                    explicit&&mapped.isNotEmpty()->"mixed-explicit-pages"
                    else->"original-translation"
                })
            if(explicit)row.put("pageSelections",JSONArray(slot.members.mapIndexed{i,sourcePage->
                JSONObject().put("originalMemberId",sourcePage.id).put("originalPageOrdinal",json(sourcePage.metadata).getLong("pageOrdinal"))
                    .put("selectedMemberId",chosen[i].id).put("authority",if(mapped.containsKey(sourcePage.id))
                        "explicit-publisher-original-page-relation" else "actual-original-page")
            }))
            proof.put(row)
        }
        if(result.map{it.id}.distinct().size!=result.size)return null
        val coverage=JSONObject().put("schema",schema).put("originalPublisherInventoryComplete",true)
            .put("englishPublisherInventoryComplete",true).put("englishChapterInventoryComparable",comparable)
            .put("alignmentAuthority",if(comparable)"reciprocal-edition-exact-numbered-chapter-roster"else "original-only-no-positive-english-slot-correspondence")
            .put("independentSemanticEquivalence",false).put("originalUnits",original.size).put("englishUnits",covered)
            .put("originalTranslationUnits",original.size-covered).put("format",format).put("orderedSlots",proof)
        return Plan(result,coverage,covered,original.size,donorIds)
    }
    /** A selected translation may be incomplete or lack a reciprocal
     * donor relationship. The exact original publisher's explicit reverse
     * source relationship can still admit only its entire verified roster.
     * None of the English donor bytes replace an original in this route. */
    fun originalOnlyPlan(origin:Work,english:Work):Plan?{
        val data=json(origin.metadata);val donor=json(english.metadata);val format=data.optString("bookFormat")
        if(!origin.completeInventory||origin.members.isEmpty()||format !in setOf("written","illustrated")||
            donor.optString("bookFormat")!=format||origin.members.any{!GalleryListing.retainable(it.url)}||
            origin.members.map(Member::id).distinct().size!=origin.members.size)return null
        val chapters=units(origin,format)
        val count=chapters?.size?:origin.members.size
        val roster=JSONArray(origin.members.map{m->JSONObject().put("id",m.id).put("url",m.url)
            .put("sha256",m.sha256?:JSONObject.NULL).put("bytes",m.bytes?:JSONObject.NULL)})
        val coverage=JSONObject().put("schema",schema).put("format",format)
            .put("originalSourceOnly",true).put("originalPublisherInventoryComplete",true)
            .put("englishPublisherInventoryComplete",english.completeInventory).put("englishChapterInventoryComparable",false)
            .put("alignmentAuthority","publisher-declared-reverse-origin-only-no-donor-reuse")
            .put("originalUnitsKind",if(chapters!=null)"publisher-numbered-chapter-slots"else "complete-publisher-source-members")
            .put("originalUnits",count).put("englishUnits",0).put("originalTranslationUnits",count)
            .put("independentSemanticEquivalence",false).put("originalOrderedMembers",roster)
        return Plan(origin.members,coverage,0,count,emptySet())
    }

    private fun wire(m:Member)=JSONObject().put("id",m.id).put("url",m.url).put("name",m.name).put("mime",m.mime)
        .put("bytes",m.bytes?:JSONObject.NULL).put("sha",m.sha256?:JSONObject.NULL).put("method",m.method)
        .put("metadata",m.metadata).put("relativePath",m.relativePath).put("destinationModule",m.destinationModule?:JSONObject.NULL)
    private fun read(row:JSONObject)=Member(row.getString("id"),row.getString("url"),row.getString("name"),row.getString("mime"),
        row.optLong("bytes",-1L).takeIf{it>0},text(row,"sha"),row.getString("method"),row.getString("metadata"),
        row.getString("relativePath"),text(row,"destinationModule"))
    private fun members(a:JSONArray)=List(a.length()){read(a.getJSONObject(it))}
    private fun sourceWire(source:Source)=JSONObject().put("id",source.id).put("url",source.url)
        .put("title",source.title).put("module",source.module).put("method",source.method).put("metadata",source.metadata).put("enabled",source.enabled)
    private fun sourceRead(row:JSONObject)=Source(row.getString("id"),row.getString("url"),row.getString("title"),
        row.getString("module"),row.getString("method"),row.getString("metadata"),row.optBoolean("enabled",true))
    private fun workWire(work:Work)=JSONObject().put("id",work.id).put("sourceId",work.sourceId).put("title",work.title)
        .put("identity",work.identity).put("edition",work.edition).put("metadata",json(work.metadata)).put("completeInventory",work.completeInventory)
        .put("members",JSONArray(work.members.map(::wire)))
    private fun workRead(base:Work,row:JSONObject)=base.copy(id=row.getString("id"),sourceId=row.getString("sourceId"),
        title=row.getString("title"),identity=row.getString("identity"),edition=row.getString("edition"),
        members=members(row.getJSONArray("members")),metadata=row.getJSONObject("metadata").toString(),
        completeInventory=row.optBoolean("completeInventory",true))
    /** Keep the selected title's established durable identity, including a
     * registered English source selected directly. Each represented source
     * work, publisher session and exact chapter roster remains independent. */
    private fun identityBound(plan:Plan,claim:JSONObject):Plan{
        if(claim.optString("relation")!="independently-matched-translation")return plan
        val coverage=JSONObject(plan.coverage.toString())
        coverage.put("editionIdentityAuthority","independent-selected-work-original-title-author-language-edition")
        coverage.put("alignmentAuthority",coverage.optString("alignmentAuthority").replace("reciprocal-edition","independently-matched-edition"))
        return plan.copy(coverage=coverage)
    }
    fun compose(base:Work,baseSource:Source,origin:Work,originalSource:Source,english:Work,englishSource:Source,
                declared:JSONObject,unboundPlan:Plan):Work{
        val plan=identityBound(unboundPlan,declared)
        val originMeta=json(origin.metadata);val donorMeta=json(english.metadata)
        require(if(plan.coverage.optBoolean("originalSourceOnly"))
            NexusDownloadV11Specialist.matchingOriginalReverse(originMeta,declared,donorMeta)&&plan.donorIds.isEmpty()
            else NexusDownloadV11Specialist.matchingEnglishVariant(originMeta,declared,donorMeta))
        require(base.sourceId==baseSource.id&&origin.sourceId==originalSource.id&&english.sourceId==englishSource.id&&
            (base.id==origin.id&&baseSource.id==originalSource.id||base.id==english.id&&baseSource.id==englishSource.id))
        val route=JSONObject().put("schema",schema).put("selectedSource",sourceWire(baseSource))
            .put("selectedWorkUrl",json(base.metadata).getString("workUrl")).put("declared",JSONObject(declared.toString()))
            .put("originalSource",sourceWire(originalSource)).put("englishSource",sourceWire(englishSource))
            .put("originalWork",workWire(origin)).put("englishWork",workWire(english)).put("coverage",plan.coverage)
        val data=json(base.metadata).put("englishSourceVariant",route)
            .put("originalChapterCoverage",plan.coverage).put("sourceLanguage",originMeta.optString("language"))
            .put("language",if(plan.coverage.optBoolean("originalSourceOnly"))originMeta.optString("language")
                else if(plan.originalUnits>0&&plan.englishUnits==plan.originalUnits)"en"else "mul")
            .put("inventorySource","original-anchored-english-chapter-composition")
        data.remove("sourceEditionLanguageEvidence")
        if(plan.coverage.optBoolean("originalSourceOnly"))data.put("bookPublisherOriginAudit","verified-reverse-original-source-only")
        return base.copy(members=plan.members,metadata=data.toString(),completeInventory=true)
    }
    data class Routed(val source:Source,val work:Work,val member:Member)
    private data class Opened(val origin:Work,val originalSource:Source,val donor:Work,val donorSource:Source,val selectedSource:Source,val donorIds:Set<String>,
                              val originalById:Map<String,Member>,val donorById:Map<String,Member>)
    // A module's exact work claim can contain thousands of chapter/page
    // members. Decode and validate the shared source roster once per lane,
    // not once for each original. The cache ends with the worker thread.
    private val cache=ThreadLocal<Pair<Work,Opened?>>()
    private fun validate(work:Work,current:JSONObject,route:JSONObject):Opened{
        require(work.module=="Books"&&work.completeInventory&&route.optString("schema")==schema){
            "English source requires a current complete original chapter inventory comparison"
        }
        val originalSource=sourceRead(route.getJSONObject("originalSource"))
        val donorSource=sourceRead(route.getJSONObject("englishSource"))
        val selectedSource=sourceRead(route.getJSONObject("selectedSource"))
        val original=workRead(work,route.getJSONObject("originalWork"))
        val donor=workRead(work,route.getJSONObject("englishWork"))
        val originMeta=json(original.metadata);val donorMeta=json(donor.metadata)
        val originUrl=originMeta.getString("workUrl");val donorUrl=donorMeta.getString("workUrl")
        val sourceOnly=route.getJSONObject("coverage").optBoolean("originalSourceOnly")
        require(selectedSource.id==work.sourceId&&route.getString("selectedWorkUrl")==current.optString("workUrl")&&
            original.sourceId==originalSource.id&&donor.sourceId==donorSource.id&&
            originalSource.module=="Books"&&donorSource.module=="Books"&&GalleryListing.retainable(originUrl)&&GalleryListing.retainable(donorUrl)&&
            (if(sourceOnly)NexusDownloadV11Specialist.matchingOriginalReverse(originMeta,route.getJSONObject("declared"),donorMeta)
                else NexusDownloadV11Specialist.matchingEnglishVariant(originMeta,route.getJSONObject("declared"),donorMeta)))
        if(work.id==original.id){
            require(selectedSource.id==originalSource.id&&current.optString("workUrl")==originUrl&&
                donorSource.id==NexusCorpusProtocol.digest("book-english-origin\u0000"+donorUrl)&&
                AdaptiveProviderUrl.sameSelection(donorSource.url,donorUrl))
        }else{
            require(work.id==donor.id&&selectedSource.id==donorSource.id&&current.optString("workUrl")==donorUrl&&
                originalSource.id==NexusCorpusProtocol.digest("book-original-origin\u0000"+originUrl)&&
                AdaptiveProviderUrl.sameSelection(originalSource.url,originUrl))
        }
        val proof=identityBound((if(sourceOnly)originalOnlyPlan(original,donor)else plan(original,donor))?:error("Original chapter alignment is no longer exact"),route.getJSONObject("declared"))
        require(proof.members==work.members&&NexusCorpusProtocol.same(proof.coverage,route.getJSONObject("coverage"))&&
            NexusCorpusProtocol.same(proof.coverage,current.getJSONObject("originalChapterCoverage")))
        return Opened(original,originalSource,donor,donorSource,selectedSource,proof.donorIds,
            original.members.associateBy(Member::id),donor.members.associateBy(Member::id))
    }
    private fun open(source:Source,work:Work):Opened?{
        val current=json(work.metadata)
        val route=current.optJSONObject("englishSourceVariant")?:return null
        require(source.module=="Books"&&source.id==work.sourceId)
        return validate(work,current,route)
    }
    /** Even a retained private stage must cross the new source-completeness
     * boundary. Old v1 English-only selections cannot become a new
     * certified publication simply because their bytes survived a restart. */
    fun requireCompleteComparison(work:Work){
        val current=json(work.metadata)
        val route=current.optJSONObject("englishSourceVariant")?:run{
            require(work.module!="Books"||!NexusDownloadV11BookOrigin.declaredEnglish(current)||NexusDownloadV11BookOrigin.originalEnglish(current)){
                "English publisher source lacks independently observed original chapter inventory or positive original-English authority"
            }
            return
        }
        val retained=cache.get()
        if(retained!=null&&retained.first===work&&retained.second!=null)return
        cache.set(work to validate(work,current,route))
    }
    /** Source language authority belongs to the actual archived roster,
     * not the selected foreign/English catalogue entry. Exact original-only
     * composition retains the source roster unchanged. */
    fun originalOnlyMetadata(work:Work):JSONObject?{
        val current=json(work.metadata);val route=current.optJSONObject("englishSourceVariant")?:return null
        if(route.optJSONObject("coverage")?.optBoolean("originalSourceOnly")!=true)return null
        requireCompleteComparison(work)
        val opened=checkNotNull(cache.get()?.second)
        require(opened.donorIds.isEmpty()&&opened.origin.members==work.members)
        return json(opened.origin.metadata)
    }
    fun route(source:Source,work:Work,member:Member):Routed?{
        val retained=cache.get()
        val opened=if(retained!=null&&retained.first===work)retained.second else{
            if(!work.metadata.contains("\"englishSourceVariant\""))return null
            val actual=open(source,work)?:return null
            cache.set(work to actual);actual
        }
        if(opened==null)return null
        require(member in work.members&&source.id==opened.selectedSource.id&&source.url==opened.selectedSource.url)
        val donorSource=if(source.id==opened.donorSource.id)source else opened.donorSource
        val originalSource=if(source.id==opened.originalSource.id)source else opened.originalSource
        return if(member.id in opened.donorIds)Routed(donorSource,opened.donor,opened.donorById.getValue(member.id))
        else Routed(originalSource,opened.origin,opened.originalById.getValue(member.id))
    }
}

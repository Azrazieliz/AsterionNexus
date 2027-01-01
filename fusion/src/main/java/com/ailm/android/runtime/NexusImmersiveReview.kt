package com.ailm.android.runtime

import org.json.JSONObject
import java.io.File

/**
 * Typed read/decision adapter for the Nexus full-screen Review. The existing
 * E08/K07 authority, reviewed route, duplicate and native Junk transactions
 * stay authoritative; this class does not create review rows or train.
 */
object NexusImmersiveReview {
    val categories=listOf("identification","duplicates","junk","other")

    data class Candidate(val subject:Int,val id:String,val name:String,val series:String)
    data class Source(val image:Int,val pin:StandaloneRuntime.NexusRatingSource,val name:String)
    data class Case(val id:Long,val category:String,val type:String,val title:String,val reason:String,
                    val source:Source?,val peer:Source?,val analysisKey:String?,val candidates:List<Candidate>,
                    val subjects:List<Int>,val corrected:Set<Int>,val reviewedRoute:Boolean,val exactDuplicate:Boolean,
                    val rejectionIds:Set<Pair<Int,String>>,val payload:String,val tags:String)
    data class Positioned(val position:Long,val count:Long,val item:Case?)

    fun counts():Map<String,Long> = categories.associateWith(StandaloneRuntime::immersiveReviewCount)

    fun at(category:String,position:Long,retainedId:Long?):Positioned {
        require(category in categories)
        val count=StandaloneRuntime.immersiveReviewCount(category)
        if(count==0L)return Positioned(0,0,null)
        val anchor=retainedId?.let{StandaloneRuntime.immersiveReviewPosition(category,it)}
        val selected=(anchor?:position).coerceIn(0,count-1)
        val row=if(anchor!=null)StandaloneRuntime.immersiveReviewCase(category,0,retainedId)
            else StandaloneRuntime.immersiveReviewCase(category,selected)
        return Positioned(selected,count,row?.let{decode(category,it)})
    }

    private fun decode(category:String,row:Map<String,Any>):Case {
        val raw=row["payload_json"]?.toString().orEmpty()
        val payload=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
        val correction=runCatching{JSONObject(row["correction_json"]?.toString().orEmpty())}.getOrDefault(JSONObject())
        val type=row["review_type"].toString()
        val image=(row["image_id"] as? Number)?.toInt()?:0
        val title=row["filename"]?.toString()?.takeIf{it.isNotBlank()}?:"Original"
        val id=row["id"].toString().toLong()
        fun source(id:Int,name:String):Source?=id.takeIf{it>0}?.let{actual->
            StandaloneRuntime.nexusRatingSource(actual)?.takeIf{it.uri.isNotBlank()}?.let{pin->
                Source(actual,pin,name.ifBlank{pin.path?.substringAfterLast('/')?:"Reference original"})
            }
        }
        val native=runCatching{JSONObject(payload.optString("native_recognition"))}.getOrNull()
        val array=native?.optJSONArray("subjects")
        val proposed=buildList{
            if(array!=null)for(i in 0 until array.length()){
                val members=array.optJSONObject(i)?.optJSONArray("members")?:continue
                for(j in 0 until members.length()){
                    val member=members.getJSONObject(j);val rank=member.optJSONObject("rankSummary")
                    for(c in listOfNotNull(rank?.optJSONObject("best"),rank?.optJSONObject("runner"),member.optJSONObject("alternateViewReview"))){
                        val identity=c.optString("identity").takeIf{it.matches(Regex("CH[0-9]+"))}?:continue
                        add(Candidate(i,identity,c.optString("canonicalName").ifBlank{identity},c.optString("seriesCode")))
                    }
                }
            }else{
                val old=payload.optJSONArray("subjects")
                for(i in 0 until (old?.length()?:0)){
                    val subject=old!!.optJSONObject(i)?:continue
                    val index=subject.optInt("subject_index",-1);if(index<0)continue
                    val candidates=subject.optJSONArray("candidates")?:continue
                    for(j in 0 until candidates.length()){
                        val c=candidates.optJSONObject(j)?:continue
                        val identity=c.optString("character_id").takeIf{it.isNotBlank()}?:continue
                        add(Candidate(index,identity,c.optString("canonical_name").ifBlank{identity},c.optString("series_code")))
                    }
                }
            }
        }.distinctBy{it.subject to it.id}
        val live=runCatching{org.json.JSONArray(row["live_subjects_json"]?.toString().orEmpty())}.getOrNull()
        val indices=buildList{for(i in 0 until (live?.length()?:0))live!!.optJSONObject(i)?.optInt("subject_index",-1)?.takeIf{it>=0}?.let(::add)}
        val corrected=buildSet{for(i in 0 until (live?.length()?:0)){
            val subject=live!!.optJSONObject(i)?:continue
            if(subject.optString("status")=="corrected"&&subject.optString("character_id").isNotBlank())add(subject.optInt("subject_index",-1))
        }}
        val rejected=correction.optJSONObject("rejected_native_identities")
        val slots=native?.optJSONArray("nativeSubjectSlots")
        val excluded=buildSet{for(i in 0 until (slots?.length()?:0)){
            val group=slots!!.optJSONObject(i)?.optString("group")?:continue
            val ids=rejected?.optJSONArray(group)?:continue
            for(j in 0 until ids.length())add(i to ids.optString(j))
        }}
        return Case(id,category,type,title,row["reason"]?.toString().orEmpty(),source(image,title),
            source(payload.optInt("duplicate_of_image_id"),""),payload.optString("analysis_key").takeIf{it.isNotBlank()},
            proposed,indices.ifEmpty{proposed.map{it.subject}.distinct()}.sorted(),corrected,
            payload.optString("analysis_key").let{it.isNotBlank()&&correction.optJSONObject("reviewed_route")?.optString("key")==it},
            type=="duplicate_candidate"&&payload.optString("duplicate_kind")=="exact",excluded,raw,row["canonical_tags"]?.toString().orEmpty())
    }

    private fun ticket(item:Case)=item.analysisKey?.let{key->item.source?.let{StandaloneRuntime.OwnerReviewTicket(item.id,it.image,key)}}

    private fun current(s:Source?)=s!=null&&StandaloneRuntime.nexusRatingSource(s.image)==s.pin
    fun stillCurrent(item:Case)=StandaloneRuntime.immersiveReviewPending(item.id)&&current(item.source)&&
        (item.peer==null||current(item.peer))

    fun stage(item:Case,reference:Boolean):File? {
        val source=(if(reference)item.peer else item.source)?:return null
        if(!stillCurrent(item))return null
        val file=if(!reference&&item.type in setOf("owner_analysis_review","native_junk_candidate"))
            ticket(item)?.let(StandaloneRuntime::stageOwnerReviewOriginal)
        else StandaloneRuntime.immersiveReviewStage(source.image,source.pin)
        if(file==null)return null
        if(!stillCurrent(item)){file.delete();return null}
        return file
    }

    /** Return true only if the existing exact action committed. Multi-subject
     * identity corrections can be partial; the UI reopens that same case. */
    fun identify(item:Case,subject:Int?,identity:String,original:Boolean=false):Boolean {
        if(item.type!="owner_analysis_review"||!stillCurrent(item)||item.analysisKey==null)return false
        if(!original&&identity.isBlank())return false
        val fields=buildMap<String,Any>{
            if(original)put("original_character",true)else put("character_id",identity)
            if(subject!=null)put("subject_index",subject)
        }
        return StandaloneRuntime.updateReview(item.id.toString(),"correct",mapOf("analysis_key" to item.analysisKey,"correction" to fields))
    }
    fun subjectFrame(item:Case,subject:Int,signal:android.os.CancellationSignal):IntArray?{
        if(!stillCurrent(item))return null
        return ticket(item)?.let{StandaloneRuntime.ownerReviewSubjectFrame(it,subject,signal)}
    }
    data class Field(val subject:Int?,val family:String,val description:String,val terms:List<Pair<String,String>>)
    /** Only actually retained native characterization fields are editable.
     * An uncertainty with no recorded value is never assigned a tag. */
    fun fields(item:Case,subject:Int?):List<Field> = runCatching{
        val native=JSONObject(JSONObject(item.payload).optString("native_recognition"))
        if(native.optString("schema")!="nexus.core-native-recognition/1")return@runCatching emptyList()
        val accepted=native.optJSONArray("acceptedTags")
        val names=(0 until (accepted?.length()?:0)).mapNotNull{accepted!!.optJSONObject(it)}
            .associate{it.optString("term") to it.optString("name")}
        buildList {
            fun read(traversal:JSONObject?,index:Int?){
                val rows=traversal?.optJSONArray("rows")?:return
                for(i in 0 until rows.length()){
                    val row=rows.getJSONObject(i);val family=row.getString("family")
                    if(family in setOf("CH","SE"))continue
                    val observation=row.optJSONObject("observation")?:continue
                    val uncertain=observation.optString("status")!="accepted"||
                        observation.optString("visibility")!="visible"||observation.optString("applicability")!="applicable"
                    if(!uncertain)continue
                    val values=observation.optJSONArray("values")
                    val terms=buildList {
                        for(j in 0 until (values?.length()?:0)){
                            val term=values!!.optString(j)
                            if(term.startsWith(family)&&term.matches(Regex("[A-Za-z][A-Za-z0-9._:-]*")))add(term to names[term].orEmpty().ifBlank{term})
                        }
                    }.distinct()
                    val reason=listOf(observation.optString("status"),observation.optString("visibility"),observation.optString("reason"))
                        .filter{it.isNotBlank()}.joinToString(" · ")
                    if(terms.isNotEmpty())add(Field(index,family,reason,terms))
                }
            }
            read(native.optJSONObject("scene"),null)
            if(subject!=null){
                val members=native.optJSONArray("subjects")?.optJSONObject(subject)?.optJSONArray("members")
                for(i in 0 until (members?.length()?:0))read(members!!.getJSONObject(i).optJSONObject("characterization"),subject)
            }
        }.distinct()
    }.getOrDefault(emptyList())
    fun tag(item:Case,field:Field,term:String,include:Boolean):Boolean{
        if(!stillCurrent(item)||term !in field.terms.map{it.first}||
            field !in fields(item,field.subject))return false
        return ticket(item)?.let{StandaloneRuntime.correctOwnerReviewTag(it,term,include,field.subject)}==true
    }

    fun rejectIdentities(item:Case,subject:Int):Boolean {
        if(item.type!="owner_analysis_review"||!stillCurrent(item))return false
        val ticket=ticket(item)?:return false
        val candidates=item.candidates.filter{it.subject==subject&&(it.subject to it.id) !in item.rejectionIds}
        if(candidates.isEmpty())return false
        for(candidate in candidates)if(!StandaloneRuntime.rejectOwnerReviewIdentity(ticket,subject,candidate.id))return false
        return true
    }
    fun junk(item:Case,confirm:Boolean):Boolean {
        if(item.type!="native_junk_candidate"||item.analysisKey==null||!stillCurrent(item))return false
        return StandaloneRuntime.updateReview(item.id.toString(),if(confirm)"approve" else "reject",
            mapOf("analysis_key" to item.analysisKey))
    }
    fun deleteJunk(activity:android.app.Activity,item:Case,changed:()->Unit):Boolean{
        if(item.type!="native_junk_candidate")return false
        val ticket=ticket(item)?:return false
        return StandaloneRuntime.requestNativeJunkDeletion(activity,ticket){
            if(!StandaloneRuntime.immersiveReviewPending(item.id))changed()
        }
    }
    /** The caller must pass the host's independently verified survivor
     * departure; the approval only closes the retained variant notice. */
    fun closeVerifiedVariant(item:Case):Boolean =
        item.type=="visual_variant"&&(StandaloneRuntime.immersiveReviewStatus(item.id)=="auto_resolved"||
            StandaloneRuntime.updateReview(item.id.toString(),"approve"))
    fun keepBoth(item:Case):Boolean {
        if(item.category!="duplicates"||item.peer==null||!stillCurrent(item))return false
        val selected=item.source?:return false
        return StandaloneRuntime.immersiveKeepPair(item.id,selected.image,selected.pin,item.peer.image,item.peer.pin)
    }
    fun consolidateExact(item:Case,keeper:Int,active:()->Boolean):Boolean {
        if(!item.exactDuplicate||!stillCurrent(item))return false
        val pair=StandaloneRuntime.compareDuplicate(item.id)
        if(pair.first.source!=item.source?.pin||pair.second.source!=item.peer?.pin)return false
        return StandaloneRuntime.consolidateDuplicate(pair,keeper,active)>0
    }
    fun other(item:Case,accept:Boolean):Boolean {
        if(item.category!="other"||!stillCurrent(item)||!ReviewProcessing.bulkAllowed(item.type))return false
        return StandaloneRuntime.updateReview(item.id.toString(),if(accept)"approve" else "reject")
    }
    fun history():List<Map<String,Any>> = StandaloneRuntime.immersiveReviewHistory()
    fun undo(id:String)=StandaloneRuntime.updateReview(id,"undo")
}

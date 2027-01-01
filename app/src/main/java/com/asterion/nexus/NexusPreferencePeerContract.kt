package com.asterion.nexus

import org.json.JSONObject
import java.util.UUID

/** Narrow cross-app preference protocol, separate from raw Library grants.
 * No caller-supplied path, query language, media bytes or arbitrary execution.
 * The signed companion remains responsible for confirming the real owner's
 * intent, including quoted/hypothetical statements, before posting a change. */
internal object NexusPreferencePeerContract {
    const val SCHEMA="asterion.control.preference/1"
    const val SNAPSHOT="asterion.control.preference.v1.snapshot"
    const val EVIDENCE="asterion.control.preference.v1.evidence"
    const val STATEMENT="asterion.control.preference.v1.statement"
    const val RETRACT="asterion.control.preference.v1.retract"
    const val CALIBRATION="asterion.control.preference.v1.calibration"
    const val USAGE_AGENDA="asterion.control.preference.v1.usage_agenda"
    const val USAGE_RECEIPT="asterion.control.preference.v1.usage_receipt"
    const val CALIBRATION_AGENDA="asterion.control.preference.v1.calibration_agenda"
    const val CALIBRATION_RECEIPT="asterion.control.preference.v1.calibration_receipt"
    const val OBJECTIVE_QUERY="asterion.control.preference.v1.objective_query"
    const val OBJECTIVE_MUTATE="asterion.control.preference.v1.objective_mutate"
    const val MAINTENANCE_QUERY="asterion.control.preference.v1.maintenance_query"
    const val UNKNOWN_SUBJECT_QUERY="asterion.control.preference.v1.unknown_subject_query"
    const val IMPROVEMENT_QUERY="asterion.control.preference.v1.improvement_query"
    const val COMPARISON="asterion.control.preference.v1.comparison"
    const val WORK_ASSESSMENT="asterion.control.preference.v1.work_assessment"
    const val WORK_COMPARISON="asterion.control.preference.v1.work_comparison"
    const val WORK_FEATURE_RATING="asterion.control.preference.v1.work_feature_rating"
    const val PROPOSITION="asterion.control.preference.v1.proposition"
    const val CONSUMPTION="asterion.control.preference.v1.consumption_purpose"
    const val CREATIVE_AMBITION="asterion.control.preference.v1.creative_ambition"
    const val IMPROVEMENT_RECEIPT="asterion.control.preference.v1.improvement_receipt"
    val operations=setOf(SNAPSHOT,EVIDENCE,STATEMENT,RETRACT,CALIBRATION,CALIBRATION_AGENDA,USAGE_AGENDA,USAGE_RECEIPT,CALIBRATION_RECEIPT,OBJECTIVE_QUERY,OBJECTIVE_MUTATE,MAINTENANCE_QUERY,UNKNOWN_SUBJECT_QUERY,IMPROVEMENT_QUERY,COMPARISON,WORK_COMPARISON,WORK_ASSESSMENT,WORK_FEATURE_RATING,PROPOSITION,CONSUMPTION,CREATIVE_AMBITION,IMPROVEMENT_RECEIPT)
    private const val REQUEST_BYTES=32*1024
    const val RESPONSE_BYTES=96*1024
    private fun keys(row:JSONObject)=row.keys().asSequence().toSet()
    private fun expect(row:JSONObject,required:Set<String>,optional:Set<String> = emptySet()){
        require(keys(row).containsAll(required)&&keys(row).all{it in required||it in optional})
    }
    private fun text(row:JSONObject,k:String,max:Int=REQUEST_BYTES):String{
        val v=row.get(k);require(v is String&&v.isNotBlank()&&v.length<=max&&v.none{it.code<32});return v
    }
    /** A literal owner conclusion or creative direction is bounded by the
     * actual request transport, not by an arbitrary per-field word count. */
    private fun literal(row:JSONObject,k:String):String{
        val value=row.get(k);require(value is String&&value.isNotBlank()&&value.none{it.code<32&&it !in "\t\n\r"})
        return value
    }
    private fun integer(row:JSONObject,k:String,min:Long,max:Long):Long{
        val v=row.get(k);require(v is Int||v is Long);return (v as Number).toLong().also{require(it in min..max)}
    }
    private fun context(row:JSONObject):Map<String,String>{
        if(!row.has("context"))return emptyMap()
        val o=row.getJSONObject("context")
        val supplied=keys(o)
        require(supplied.map{it.trim().lowercase(java.util.Locale.ROOT)}.distinct().size==supplied.size)
        return supplied.associateWith{key->require(key.isNotBlank()&&key.none{it.code<32});text(o,key)}
    }
    data class Scope(val domain:String,val context:Map<String,String>,val offset:Int,val limit:Int,
        val expectedAuthority:String?=null,val expectedRevision:Long?=null)
    data class EvidenceRequest(val scope:Scope,val ids:List<String>?)
    data class CalibrationRequest(val scope:Scope,val voluntary:Boolean)
    data class AgendaKey(val domain:String,val term:String,val scope:String="{}")
    data class AgendaRequest(val authority:String?,val revision:Long?,val after:AgendaKey?,val limit:Int)
    data class UsagePosition(val last:Long,val sha:String){
        fun wire()=JSONObject().put("last",last).put("sha256",sha)
    }
    data class UsageQuery(val authority:String?,val revision:Long?,val limit:Int,val after:UsagePosition?=null)
    data class UsageReceipt(val authority:String,val sha:String,val revision:Long,val observedAt:Long,val disposition:String)
    data class Statement(val eventId:String,val scope:Scope,val role:String,val key:String,val value:String,val score:Int,val observedAt:Long,val expected:Long,val expectedAuthority:String?=null)
    data class Proposition(val eventId:String,val scope:Scope,val role:String,val key:String,val value:String,val affirmed:Boolean,val observedAt:Long,val expected:Long,val expectedAuthority:String)
    data class Consumption(val eventId:String,val scope:Scope,val sha:String,val action:String,val purpose:String,val reason:String?,val observedAt:Long,val expected:Long,val authority:String)
    data class CreativeAmbition(val eventId:String,val occasion:String,val spec:NexusAmbitionInterests.Spec,val affirmed:Boolean,val observedAt:Long,val expected:Long,val authority:String)
    data class Retraction(val eventId:String,val expected:Long,val expectedAuthority:String?=null)
    data class Comparison(val eventId:String,val scope:Scope,val preferred:String,val other:String,val observedAt:Long,val expected:Long,val expectedAuthority:String?=null,val equal:Boolean=false)
    data class WorkAssessment(val scope:Scope,val shas:List<String>)
    data class WorkComparison(val eventId:String,val scope:Scope,val preferredSha:String,val otherSha:String,val observedAt:Long,val expected:Long,val expectedAuthority:String,val equal:Boolean=false)
    data class WorkFeatureRating(val eventId:String,val scope:Scope,val sha:String,val role:String,val key:String,val value:String,
        val featureSource:String,val score:Int?,val observedAt:Long,val expected:Long,val expectedAuthority:String)
    data class ImprovementQuery(val profile:String,val offset:Int,val limit:Int)
    data class ImprovementReceipt(val profile:String,val reportId:String,val disposition:String,val result:JSONObject?=null,val receiptSha:String?=null)
    data class Receipt(val candidateId:String,val scope:Scope,val disposition:String,val revision:Long)
    fun parse(raw:String):JSONObject{
        require(raw.toByteArray(Charsets.UTF_8).size in 1..REQUEST_BYTES)
        return JSONObject(raw).also{require(it.getString("schema")==SCHEMA)}
    }
    private fun scope(row:JSONObject,paged:Boolean):Scope=Scope(text(row,"domain",100),context(row),
        if(paged&&row.has("offset"))integer(row,"offset",0,(Int.MAX_VALUE-100).toLong()).toInt() else 0,
        if(paged&&row.has("limit"))integer(row,"limit",1,50).toInt() else 20)
    private val readFence=setOf("expectedAuthority","expectedRevision")
    private fun authority(row:JSONObject):String?=if(row.has("expectedAuthority"))text(row,"expectedAuthority",36).also{require(UUID.fromString(it).toString()==it)} else null
    private fun fenced(row:JSONObject,scope:Scope):Scope {
        val authority=authority(row)
        val revision=if(row.has("expectedRevision"))integer(row,"expectedRevision",0,Long.MAX_VALUE)else null
        return scope.copy(expectedAuthority=authority,expectedRevision=revision)
    }
    fun read(row:JSONObject):Scope{
        expect(row,setOf("schema","domain"),setOf("context","offset","limit")+readFence);return fenced(row,scope(row,true))
    }
    /** Read only locally prepared proposals. Pagination is transport
     * bounded, never a ceiling on the number of evidence axes examined. */
    fun agenda(row:JSONObject):AgendaRequest{
        expect(row,setOf("schema"),setOf("expectedAuthority","expectedRevision","after","limit"))
        val a=authority(row)
        val r=if(row.has("expectedRevision"))integer(row,"expectedRevision",0,Long.MAX_VALUE)else null
        val after=if(row.has("after"))row.getJSONObject("after").let{cursor->
            expect(cursor,setOf("domain","term"),setOf("context"));require(a!=null&&r!=null)
            val context=JSONObject(context(cursor).toSortedMap()).toString()
            AgendaKey(text(cursor,"domain",100),text(cursor,"term"),context)
        }else null
        return AgendaRequest(a,r,after,if(row.has("limit"))integer(row,"limit",1,50).toInt()else 10)
    }
    fun usageQuery(row:JSONObject):UsageQuery{
        expect(row,setOf("schema"),setOf("expectedAuthority","expectedRevision","limit","after"))
        val a=authority(row);val r=if(row.has("expectedRevision"))integer(row,"expectedRevision",0,Long.MAX_VALUE)else null
        val after=if(row.has("after"))row.getJSONObject("after").let{cursor->
            require(a!=null&&r!=null);expect(cursor,setOf("last","sha256"))
            UsagePosition(integer(cursor,"last",1,Long.MAX_VALUE),text(cursor,"sha256",64).also{require(it.matches(Regex("[a-f0-9]{64}")))})
        }else null
        return UsageQuery(a,r,if(row.has("limit"))integer(row,"limit",1,50).toInt()else 10,after)
    }
    fun usageReceipt(row:JSONObject):UsageReceipt{
        expect(row,setOf("schema","expectedAuthority","sha256","revision","observedAt","disposition"))
        val sha=text(row,"sha256",64).also{require(it.matches(Regex("[a-f0-9]{64}")))}
        val disposition=text(row,"disposition",20).also{require(it in setOf("presented","dismissed","skipped"))}
        return UsageReceipt(checkNotNull(authority(row)),sha,integer(row,"revision",0,Long.MAX_VALUE),
            integer(row,"observedAt",1,Long.MAX_VALUE),disposition)
    }
    /** Legacy calibration reads are unsolicited offers. Only a signed peer
     * explicitly confirming a current owner request may reopen questions as
     * voluntary read-only consultations. No receipt or judgement is implied. */
    fun calibration(row:JSONObject):CalibrationRequest{
        if(!row.has("voluntary")&&!row.has("ownerConfirmed"))return CalibrationRequest(read(row),false)
        expect(row,setOf("schema","domain","voluntary","ownerConfirmed","expectedAuthority"),
            setOf("context","offset","limit","expectedRevision"))
        require(row.get("voluntary")==true)
        owner(row)
        return CalibrationRequest(fenced(row,scope(row,true)),true)
    }
    /** A continuation or exact evidence lookup may pin the authority/revision
     * returned by a previous consultation. Never splice pages from different
     * authorities or silently present a stale revision as current. */
    fun validateCurrent(scope:Scope,response:JSONObject,currentRevision:Long,currentAuthority:String):JSONObject {
        val authority=response.getString("knowledgeAuthority")
        require(UUID.fromString(authority).toString()==authority)
        require(response.getString("knowledgeSchema").isNotBlank())
        val revision=integer(response,"revision",0,Long.MAX_VALUE)
        check(authority==currentAuthority&&(scope.expectedAuthority==null||scope.expectedAuthority==authority)){"PREFERENCE_AUTHORITY_CONFLICT"}
        check(scope.expectedRevision==null||scope.expectedRevision==revision){"PREFERENCE_REVISION_CONFLICT"}
        check(revision==currentRevision){"PREFERENCE_REVISION_CONFLICT"}
        return response
    }
    /** Exact already-registered Library identities only; an assessment
     * does not supply media access, acquisition authority, or a new vote. */
    fun workAssessment(row:JSONObject):WorkAssessment {
        expect(row,setOf("schema","domain","workSha256s","expectedAuthority","expectedRevision"),setOf("context"))
        val scope=fenced(row,scope(row,false))
        val values=row.getJSONArray("workSha256s");require(values.length() in 1..8)
        val shas=(0 until values.length()).map{i->
            val sha=values.get(i);require(sha is String&&sha.matches(Regex("[a-f0-9]{64}")));sha
        }
        require(shas.distinct().size==shas.size)
        return WorkAssessment(scope,shas)
    }

    fun evidence(row:JSONObject):EvidenceRequest{
        if(!row.has("evidenceIds"))return EvidenceRequest(read(row),null)
        expect(row,setOf("schema","domain","evidenceIds"),setOf("context")+readFence)
        val ids=row.getJSONArray("evidenceIds");require(ids.length() in 1..50)
        val exact=(0 until ids.length()).map{i->
            val id=ids.get(i);require(id is String&&id.isNotBlank()&&id.length<=256&&id.none{it.code<32});id
        }
        require(exact.distinct().size==exact.size)
        return EvidenceRequest(fenced(row,scope(row,false)),exact)
    }
    private fun id(row:JSONObject):String=text(row,"eventId",36).also{require(UUID.fromString(it).toString()==it)}
    private fun owner(row:JSONObject){require(row.get("ownerConfirmed")==true)}
    fun statement(row:JSONObject,now:Long):Statement{
        expect(row,setOf("schema","domain","eventId","ownerConfirmed","facet","score","ratingScale","observedAt","expectedRevision"),setOf("context","expectedAuthority"))
        owner(row);require(row.getString("ratingScale")==com.ailm.android.runtime.PersonalRating.SCHEMA);val f=row.getJSONObject("facet");expect(f,setOf("role","key","value"))
        return Statement(id(row),scope(row,false),text(f,"role"),text(f,"key"),literal(f,"value"),
            integer(row,"score",-100,100).toInt(),integer(row,"observedAt",1,Math.addExact(now,300_000)),integer(row,"expectedRevision",0,Long.MAX_VALUE),authority(row))
    }
    /** Qualitative owner-confirmed fact or stance, never a taste score,
     * an inferred behaviour, a raw transcript or a request to execute. The
     * new mutation has no legacy clients and always pins authority identity. */
    fun proposition(row:JSONObject,now:Long):Proposition{
        expect(row,setOf("schema","domain","eventId","ownerConfirmed","facet","affirmed","observedAt","expectedRevision","expectedAuthority"),setOf("context"))
        owner(row);val f=row.getJSONObject("facet");expect(f,setOf("role","key","value"))
        val affirmed=row.get("affirmed");require(affirmed is Boolean)
        return Proposition(id(row),scope(row,false),text(f,"role"),text(f,"key"),literal(f,"value"),affirmed,
            integer(row,"observedAt",1,Math.addExact(now,300_000)),integer(row,"expectedRevision",0,Long.MAX_VALUE),checkNotNull(authority(row)))
    }
    fun consumption(row:JSONObject,now:Long):Consumption {
        expect(row,setOf("schema","domain","eventId","ownerConfirmed","sha256","action","purpose","observedAt","expectedRevision","expectedAuthority"),setOf("context","reason"))
        owner(row);val sha=text(row,"sha256",64).also{require(it.matches(Regex("[a-f0-9]{64}")))}
        val action=text(row,"action",32).also{require(it in NexusConsumptionPreference.actions)}
        val purpose=text(row,"purpose",32).also{require(it in NexusConsumptionPreference.purposes)}
        return Consumption(id(row),scope(row,false),sha,action,purpose,if(row.has("reason"))literal(row,"reason")else null,
            integer(row,"observedAt",1,Math.addExact(now,300_000)),integer(row,"expectedRevision",0,Long.MAX_VALUE),checkNotNull(authority(row)))
    }
    fun creativeAmbition(row:JSONObject,now:Long):CreativeAmbition {
        expect(row,setOf("schema","eventId","occasionId","ownerConfirmed","profile","direction","affirmed","context","observedAt","expectedRevision","expectedAuthority"),setOf("project"))
        owner(row);val occasion=text(row,"occasionId",36).also{require(UUID.fromString(it).toString()==it)}
        require(id(row)!=occasion&&context(row)==mapOf("recipient" to "nexus","purpose" to "creation","horizon" to "ongoing"))
        val spec=NexusAmbitionInterests.Spec(text(row,"profile",3),literal(row,"direction").trim(),if(row.has("project"))text(row,"project",36)else null)
        val affirmed=row.get("affirmed");require(affirmed is Boolean)
        return CreativeAmbition(id(row),occasion,spec,affirmed,integer(row,"observedAt",1,Math.addExact(now,300_000)),integer(row,"expectedRevision",0,Long.MAX_VALUE),checkNotNull(authority(row)))
    }
    fun retract(row:JSONObject):Retraction{
        expect(row,setOf("schema","eventId","ownerConfirmed","expectedRevision"),setOf("expectedAuthority"));owner(row)
        return Retraction(id(row),integer(row,"expectedRevision",0,Long.MAX_VALUE),authority(row))
    }
    fun comparison(row:JSONObject,now:Long):Comparison{
        expect(row,setOf("schema","domain","eventId","ownerConfirmed","preferredEventId","otherEventId","observedAt","expectedRevision"),setOf("context","expectedAuthority","equal"))
        owner(row);if(row.has("equal"))require(row.get("equal") is Boolean)
        val first=text(row,"preferredEventId",256);val second=text(row,"otherEventId",256);require(first!=second)
        return Comparison(id(row),scope(row,false),first,second,integer(row,"observedAt",1,Math.addExact(now,300_000)),integer(row,"expectedRevision",0,Long.MAX_VALUE),authority(row),row.optBoolean("equal"))
    }
    /** Exact, deliberate personal comparison of two already-owned originals.
     * Technical suitability, automatic selections and mere viewing do not
     * qualify. Neither original requires a prior numeric rating. */
    fun workComparison(row:JSONObject,now:Long):WorkComparison{
        expect(row,setOf("schema","domain","eventId","ownerConfirmed","judgement","preferredSha256","otherSha256","observedAt","expectedRevision","expectedAuthority"),setOf("context","equal"))
        owner(row);require(row.getString("judgement")=="personal-appreciation");if(row.has("equal"))require(row.get("equal") is Boolean)
        fun exact(key:String)=text(row,key,64).also{require(it.matches(Regex("[0-9a-f]{64}")))}
        val first=exact("preferredSha256");val other=exact("otherSha256");require(first!=other)
        return WorkComparison(id(row),scope(row,false),first,other,
            integer(row,"observedAt",1,Math.addExact(now,300_000)),integer(row,"expectedRevision",0,Long.MAX_VALUE),checkNotNull(authority(row)),row.optBoolean("equal"))
    }
    /** Exact subjective feature response, not a whole-work rating. The
     * companion confirms the owner's actual judgement, including whether
     * the feature was explicitly described by the owner rather than inferred. */
    fun workFeatureRating(row:JSONObject,now:Long):WorkFeatureRating{
        expect(row,setOf("schema","domain","eventId","ownerConfirmed","judgement","sha256","facet","featureSource","score","ratingScale","observedAt","expectedRevision","expectedAuthority"),setOf("context"))
        owner(row);require(row.getString("judgement")=="personal-appreciation")
        val sha=text(row,"sha256",64).also{require(it.matches(Regex("[0-9a-f]{64}")))}
        val f=row.getJSONObject("facet");expect(f,setOf("role","key","value"))
        val role=text(f,"role");val key=text(f,"key");val value=literal(f,"value")
        val featureSource=text(row,"featureSource",32).also{require(it in setOf("verified-facet","owner-described"))}
        require(NexusPersonalUnderstanding.appreciationFeature(NexusPersonalUnderstanding.Facet(role,key,value)))
        require(row.getString("ratingScale")==com.ailm.android.runtime.PersonalRating.SCHEMA)
        val score=if(row.isNull("score"))null else integer(row,"score",-100,100).toInt()
        return WorkFeatureRating(id(row),scope(row,false),sha,role,key,value,featureSource,score,
            integer(row,"observedAt",1,Math.addExact(now,300_000)),integer(row,"expectedRevision",0,Long.MAX_VALUE),checkNotNull(authority(row)))
    }
    /** Bounded consultation of source-bound unresolved recurrence only;
     * neither identity assignment nor a request to acquire a reference. */
    data class UnknownSubjectQuery(val limit:Int,val continuation:UnknownSubjectContinuation?)
    data class UnknownSubjectContinuation(val edition:String,val authority:Long,val remaining:Int,
        val groupsComplete:Boolean,val afterGroup:NexusUnknownSubjectPagination.GroupKey?,val beforePair:Long?,val acceptedGroups:List<String>){
        fun wire()=JSONObject().put("edition",edition).put("authority",authority).put("remaining",remaining)
            .put("groupsComplete",groupsComplete).put("acceptedGroups",org.json.JSONArray(acceptedGroups)).also{row->
                afterGroup?.let{row.put("afterCount",it.count).put("afterGroup",it.id)}
                beforePair?.let{row.put("beforePair",it)}
            }
    }
    fun unknownSubjects(row:JSONObject):UnknownSubjectQuery{
        expect(row,setOf("schema"),setOf("limit","continuation"))
        val limit=if(row.has("limit"))integer(row,"limit",1,50).toInt()else 10
        if(!row.has("continuation"))return UnknownSubjectQuery(limit,null)
        val cursor=row.getJSONObject("continuation")
        expect(cursor,setOf("edition","authority","remaining","groupsComplete","acceptedGroups"),setOf("afterCount","afterGroup","beforePair"))
        fun hash(key:String)=text(cursor,key,64).also{require(it.matches(Regex("[a-f0-9]{64}")))}
        val groupsComplete=cursor.get("groupsComplete").also{require(it is Boolean)} as Boolean
        val remaining=integer(cursor,"remaining",1,limit.toLong()).toInt()
        val accepted=cursor.getJSONArray("acceptedGroups");require(accepted.length()<=limit-remaining)
        val ids=(0 until accepted.length()).map{i->accepted.get(i).also{require(it is String&&it.matches(Regex("[a-f0-9]{64}")))} as String}
        require(ids.distinct().size==ids.size)
        require(cursor.has("afterCount")==cursor.has("afterGroup"))
        val after=if(cursor.has("afterCount"))NexusUnknownSubjectPagination.GroupKey(integer(cursor,"afterCount",3,Long.MAX_VALUE),hash("afterGroup"))else null
        val before=if(cursor.has("beforePair"))integer(cursor,"beforePair",Long.MIN_VALUE,Long.MAX_VALUE)else null
        require(if(groupsComplete)after==null else after!=null&&before==null)
        return UnknownSubjectQuery(limit,UnknownSubjectContinuation(hash("edition"),integer(cursor,"authority",1,Long.MAX_VALUE),remaining,groupsComplete,after,before,ids))
    }
    // Existing callers that only inspect the result count remain compatible.
    fun unknownSubjectLimit(row:JSONObject):Int=unknownSubjects(row).limit
    fun improvement(row:JSONObject):ImprovementQuery{
        expect(row,setOf("schema","profile"),setOf("offset","limit"))
        val profile=text(row,"profile",3).also{require(it.matches(Regex("E0[1-9]")))}
        return ImprovementQuery(profile,if(row.has("offset"))integer(row,"offset",0,(Int.MAX_VALUE-50).toLong()).toInt()else 0,
            if(row.has("limit"))integer(row,"limit",1,50).toInt()else 20)
    }
    fun improvementReceipt(row:JSONObject):ImprovementReceipt {
        val profile=text(row,"profile",3).also{require(it.matches(Regex("E0[1-9]")))}
        val id=text(row,"reportId",64).also{require(it.matches(Regex("[0-9a-f]{64}")))}
        val disposition=text(row,"disposition",24)
        if(disposition in setOf("presented","dismissed")){
            expect(row,setOf("schema","profile","reportId","disposition"))
            return ImprovementReceipt(profile,id,disposition)
        }
        require(disposition=="investigation-result")
        expect(row,setOf("schema","profile","reportId","disposition","result","receiptSha256"))
        val result=row.getJSONObject("result")
        expect(result,setOf("schema","profile","reportId","project","repositoryId","repositoryRevision","sourceSnapshotDigest","indexTaskId",
            "authorizationId","jobId","resultDigest","resultState","outcome","ownerConfirmed","sourceModified","publicationAuthorized","behaviorQualified"),
            setOf("candidateDigest","qualificationReceiptDigest","hostObservationJson"))
        val version=result.getString("schema")
        require(version in setOf("asterion.control.nexus-improvement-result/1","asterion.control.nexus-improvement-result/2")&&result.getString("profile")==profile&&result.getString("reportId")==id)
        for(key in listOf("project","repositoryId","repositoryRevision"))text(result,key,512)
        fun hash(key:String)=text(result,key,64).also{require(it.matches(Regex("[0-9a-f]{64}")))}
        hash("sourceSnapshotDigest");hash("resultDigest")
        for(key in listOf("indexTaskId","jobId"))text(result,key,200).also{require(it.matches(Regex("[A-Za-z0-9._:-]+")))}
        text(result,"authorizationId",36).also{require(UUID.fromString(it).toString()==it)}
        require(result.getString("indexTaskId")!=result.getString("jobId"))
        text(result,"resultState",128).also{require(it.matches(Regex("[a-z0-9_-]+"))&&it !in setOf("queued","running","accepted","pending","in_progress"))}
        val outcome=text(result,"outcome",40)
        require(result.get("ownerConfirmed")==true&&result.get("publicationAuthorized")==false)
        if(version.endsWith("/1")){
            require(!result.has("qualificationReceiptDigest")&&!result.has("hostObservationJson"))
            require(outcome in setOf("investigation-unresolved","isolated-candidate-verified"))
            require(result.has("candidateDigest")== (outcome=="isolated-candidate-verified"))
            if(result.has("candidateDigest"))hash("candidateDigest")
            require(result.get("sourceModified")==false&&result.get("behaviorQualified")==false)
        }else{
            hash("candidateDigest");val digest=hash("qualificationReceiptDigest");val raw=literal(result,"hostObservationJson")
            require(NexusCorpusProtocol.digest(raw)==digest)
            val host=JSONObject(raw)
            val common=setOf("schema","profile","reportId","authorizationId","jobId","resultDigest","candidateDigest","phase","sequence",
                "approvalDigest","packageDigest","sourceSnapshotDigest","repositoryId","baselineCommit","branch","sourceModified","behaviorQualified",
                "publicationAuthorized","installed")
            for(key in listOf("profile","reportId","authorizationId","jobId","resultDigest","candidateDigest","sourceSnapshotDigest","repositoryId"))
                require(host.getString(key)==result.getString(key))
            val sha=NexusCorpusProtocol.sha
            for(key in listOf("approvalDigest","packageDigest"))require(sha.matches(text(host,key,64)))
            val baseline=text(host,"baselineCommit",40)
            require(baseline.matches(Regex("[0-9a-f]{40}"))&&baseline==result.getString("repositoryRevision"))
            val branch=text(host,"branch");require(branch.startsWith("refs/heads/")&&!branch.contains(".."))
            val phase=text(host,"phase",24)
            if(phase=="qualification-failed"){
                expect(host,common+setOf("failedStage","failedTest"))
                require(host.getString("schema")=="asterion.control.nexus-repair-failure/1"&&integer(host,"sequence",1,1)==1L&&
                    outcome=="independent-qualification-failed"&&host.get("sourceModified")==false&&result.get("sourceModified")==false&&
                    host.get("behaviorQualified")==false&&result.get("behaviorQualified")==false&&host.get("publicationAuthorized")==false&&host.get("installed")==false)
                val stage=text(host,"failedStage",32);require(stage in setOf("targetBaseline","regressionBaseline","targetCandidate","regressionCandidate"))
                val test=host.getJSONObject("failedTest")
                expect(test,setOf("tree","exitCode","testReceipt","runner","witness","expectedExitCode","witnessObserved"))
                require(text(test,"tree",40).matches(Regex("[0-9a-f]{40}"))&&sha.matches(text(test,"testReceipt",64))&&text(test,"runner",24) in setOf("isolated_container","isolated_vm"))
                // Interrupted or rejected qualification is not a successful behavioral observation.
                val code=integer(test,"exitCode",-255,255);val expected=integer(test,"expectedExitCode",0,255)
                require((if(stage=="targetBaseline")expected in setOf(1L,101L)else expected==0L)&&test.get("witnessObserved") is Boolean&&
                    (code!=expected||test.get("witnessObserved")==false))
                literal(test,"witness")
            }else{
            expect(host,common+setOf("candidateCommit","candidateTree","targetBaseline","regressionBaseline","targetCandidate","regressionCandidate"))
            require(host.getString("schema")=="asterion.control.nexus-repair-observation/1")
            val candidate=text(host,"candidateCommit",40);val tree=text(host,"candidateTree",40)
            require(listOf(candidate,tree).all{it.matches(Regex("[0-9a-f]{40}"))}&&baseline!=candidate)
            val expected=when(phase){
                "qualified"->1 to "independent-source-qualified"
                "activated"->2 to "reviewed-source-activated"
                "rolled-back"->3 to "reviewed-source-rolled-back"
                else->throw IllegalArgumentException("Unrecognized repair phase")
            }
            require(integer(host,"sequence",1,3).toInt()==expected.first&&outcome==expected.second)
            require(host.get("sourceModified")== (phase=="activated")&&result.get("sourceModified")==host.get("sourceModified")&&
                host.get("behaviorQualified")==true&&result.get("behaviorQualified")==true&&host.get("publicationAuthorized")==false&&host.get("installed")==false)
            fun run(key:String,expectedExit:Int?,expectedTree:String?):String{
                val test=host.getJSONObject(key);expect(test,setOf("tree","exitCode","testReceipt","runner","witness"))
                val testTree=text(test,"tree",40);require(testTree.matches(Regex("[0-9a-f]{40}"))&&(expectedTree==null||testTree==expectedTree))
                val code=integer(test,"exitCode",0,255).toInt();require(if(expectedExit==null)code in setOf(1,101)else code==expectedExit)
                require(sha.matches(text(test,"testReceipt",64))&&text(test,"runner",24) in setOf("isolated_container","isolated_vm"))
                literal(test,"witness");return testTree
            }
            val originalTree=run("targetBaseline",null,null)
            require(originalTree!=tree)
            run("regressionBaseline",0,originalTree);run("targetCandidate",0,tree);run("regressionCandidate",0,tree)
            require(listOf("targetBaseline","regressionBaseline","targetCandidate","regressionCandidate").map{host.getJSONObject(it).getString("testReceipt")}.distinct().size==4)
            }
        }
        val receiptSha=text(row,"receiptSha256",64)
        require(receiptSha==NexusCorpusProtocol.digest(result))
        return ImprovementReceipt(profile,id,disposition,result,receiptSha)
    }
    fun receipt(row:JSONObject):Receipt{
        expect(row,setOf("schema","candidateId","domain","disposition","revision"),setOf("context","expectedAuthority"))
        val id=text(row,"candidateId",200)
        val result=text(row,"disposition",20).also{require(it in setOf("presented","dismissed","skipped"))}
        return Receipt(id,fenced(row,scope(row,false)),result,integer(row,"revision",0,Long.MAX_VALUE))
    }
}

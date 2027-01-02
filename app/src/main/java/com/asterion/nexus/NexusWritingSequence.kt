package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Reopen exact literals, never re-generate protected work during a selected
 * correction. A writing draft is not a review witness or canonical memory. */
internal object NexusWritingSequence {
    const val SCHEMA="nexus.writing-sequence/1"
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    data class Parent(val id:String,val file:String,val bytes:Long,val sha:String){
        init{require(p.uuid.matches(id)&&file.matches(Regex("output-[0-9]+[.]txt"))&&bytes>0&&p.sha.matches(sha))}
        fun json()=JSONObject().put("id",id).put("file",file).put("bytes",bytes).put("sha256",sha)
        companion object{
            fun read(row:JSONObject)=Parent(row.getString("id"),row.getString("file"),row.getLong("bytes"),row.getString("sha256"))
            fun from(s:NexusIntegratedResults.Saved)=Parent(s.id,s.file,s.bytes,s.sha)
        }
    }
    data class Plan(val brief:String,val directions:List<String>,val section:Int?,val correction:String,val through:Int?=null,
                    val parent:Parent?=null,val earlier:List<Int> = emptyList(),
                    val creative:NexusWritingCreative.Request?=null,val outline:List<NexusWritingCreative.Outline> = emptyList()){
        fun body(allowSingle:Boolean=false):JSONObject{
            require(brief.isNotBlank()&&(allowSingle||creative!=null||directions.isNotEmpty())&&directions.none{it.isBlank()}){"Add a brief and at least one continuation"}
            require(if(section==null)correction.isBlank() else section in 1..directions.size+1&&correction.isNotBlank()){
                "Provide a valid section number and its correction together"
            }
            if(through!=null)require(section!=null&&through in (section+1)..(directions.size+1)){
                "Choose the last later section to carry this revision into."
            }
            require(earlier==earlier.distinct().sorted()&&earlier.all{it in 2 until directions.size}){
                "Choose distinct middle-section numbers before the final two sections."
            }
            creative?.let{request->
                require(request.sections==directions.size+1&&brief==NexusWritingCreative.productionBrief(request,outline)&&
                    directions==outline.drop(1).map{it.literal})
                outline.forEachIndexed{index,row->row.verifyEarlier(outline.subList(0,index))}
            }?:require(outline.isEmpty())
            return JSONObject().put("brief",brief).put("directions",JSONArray(directions))
                .put("section",section).put("correction",correction)
                .apply{if(through!=null)put("carryThrough",through);if(parent!=null)put("parentResult",parent.json())
                    if(earlier.isNotEmpty())put("earlierContinuity",JSONArray(earlier))
                    creative?.let{put("creative",it.wire());put("outline",JSONArray(outline.map{row->row.wire()}))}}
        }
    }
    /** The caller already verified the retained parent and its selected
     * passage. Form controls cannot redirect this exact edit or propagate it. */
    class ExactPassage(val parent:Parent,private val previous:Plan,val section:Int){
        init{require(section in 1..previous.directions.size+1)}
        fun revision(correction:String,carry:Boolean=false)=previous.copy(section=section,correction=correction,
            through=if(carry&&previous.creative!=null&&section<previous.directions.size+1)previous.directions.size+1 else null,parent=parent)
        val canCarry get()=previous.creative!=null&&section<previous.directions.size+1
        fun approvedRevision(correction:String)=revision(correction).copy(earlier=emptyList())
    }
    private fun location(c:Context,pin:NexusPrivateReviewSource.Binding,project:String):File{
        require(pin.profile=="E07"&&pin.kind=="integrated")
        val dir=File(c.noBackupFilesDir.canonicalFile,"writing-"+p.digest(pin.sha+"/"+project))
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdir()))
        return dir
    }
    private const val POINTER="nexus.writing-sequence.latest/1"
    private fun planLimit()=NexusJournalWire.residentLimit(12)
    private fun loadPlan(file:AtomicFile)=NexusPhoneReview.load(file,planLimit().toLong()+512,checkCapacity=true)
    private fun planFile(base:File,id:String):AtomicFile{
        require(p.sha.matches(id))
        return AtomicFile(File(base,"plan-"+id).also{require(it.canonicalFile==it)})
    }
    private fun archive(base:File,id:String,owner:JSONObject){
        val file=planFile(base,id)
        val retained=loadPlan(file)
        if(retained==null){
            val rawBytes=NexusJournalWire.utf8Extent(p.canonical(owner))
            require(rawBytes<=planLimit()&&NexusPhoneBudget.spendable(base)>=rawBytes+4096L){"Free working memory and storage to preserve this exact plan"}
            NexusPhoneReview.save(file,owner,maximumBytes=planLimit())
        }else require(p.same(retained,owner))
    }
    private fun remember(base:File,id:String,owner:JSONObject){
        val current=AtomicFile(File(base,"latest"))
        // Carry the last signed legacy row forward before replacing it.
        val previous=loadPlan(current)
        if(previous?.optString("schema")==SCHEMA)archive(base,p.digest(previous),previous)
        archive(base,id,owner)
        NexusPhoneReview.save(current,JSONObject().put("schema",POINTER).put("plan",id))
    }
    fun latest(c:Context,pin:NexusPrivateReviewSource.Binding,project:String):Plan?{
        val base=location(c,pin,project)
        val latest=loadPlan(AtomicFile(File(base,"latest")))?:return null
        return if(latest.getString("schema")==POINTER)plan(c,pin,project,latest.getString("plan"))
            else decode(latest,pin,project)
    }
    fun plan(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,id:String):Plan{
        val base=location(c,pin,project)
        val owner=loadPlan(planFile(base,id))
            ?:checkNotNull(loadPlan(AtomicFile(File(base,"latest"))))
        require(p.digest(owner)==id){"The exact saved plan is unavailable"}
        return decode(owner,pin,project)
    }
    private fun decode(latest:JSONObject,pin:NexusPrivateReviewSource.Binding,project:String):Plan{
        require(latest.getString("schema")==SCHEMA&&latest.getString("project")==project&&
            latest.getString("executable")==pin.sha&&latest.getString("revision")==pin.revision)
        val values=latest.getJSONArray("directions")
        return Plan(latest.getString("brief"),List(values.length()){values.getString(it)},
            if(latest.has("section"))latest.getInt("section")else null,latest.getString("correction"),
            if(latest.has("carryThrough"))latest.getInt("carryThrough")else null,
            latest.optJSONObject("parentResult")?.let{Parent.read(it)},
            latest.optJSONArray("earlierContinuity")?.let{rows->List(rows.length()){rows.get(it) as Int}}?:emptyList(),
            latest.optJSONObject("creative")?.let{NexusWritingCreative.Request.read(it)},
            latest.optJSONArray("outline")?.let{rows->List(rows.length()){NexusWritingCreative.Outline.read(rows.getJSONObject(it))}}?:emptyList())
            .also{it.body(allowSingle=latest.optJSONObject("signedTask")?.get("schema")=="nexus.retained-signed-task/1")}
    }
    /** Downstream readers must consume the effective literal, not treat
     * an optional continuity revision as merely annotations on old text. */
    internal fun effectiveSections(receipt:JSONObject):List<JSONObject>{
        val originals=receipt.getJSONArray("sections")
        val output=MutableList(originals.length()){originals.getJSONObject(it)}
        val revised=receipt.optInt("revisedSection",0)
        require(output.isNotEmpty()&&(revised==0||revised in 1..output.size)&&
            (revised!=0)==receipt.has("revisionResult"))
        if(revised!=0)output[revised-1]=receipt.getJSONObject("revisionResult")
        receipt.optJSONArray("propagatedSections")?.let{changes->
            require(revised in 1 until output.size&&changes.length() in 1..(output.size-revised))
            val change=output[revised-1].getString("literalSha256")
            for(i in 0 until changes.length()){
                val row=changes.getJSONObject(i)
                val position=revised+i
                require(row.getInt("section")==position+1&&row.getString("changeSha256")==change&&
                    row.getString("originalSha256")==originals.getJSONObject(position).getString("literalSha256")&&
                    row.getString("priorEffectiveSha256")==output[position-1].getString("literalSha256"))
                val impact=row.optJSONObject("impact")
                if(impact?.optString("schema")=="nexus.writing-impact/2"){
                    require(impact.getString("decision")=="unresolved"&&!impact.getBoolean("independentlyVerified")&&
                        p.same(row.getJSONObject("result"),originals.getJSONObject(position)))
                    if(row.has("pendingDraft"))require(impact.getBoolean("draftEligible")&&
                        p.sha.matches(row.getJSONObject("pendingDraft").getString("literalSha256")))
                }
                output[position]=row.getJSONObject("result")
            }
        }
        return output
    }

    private data class Span(val file:File,val offset:Long,val bytes:Long){
        fun open(fileReader:(RandomAccessFile)->Unit){
            RandomAccessFile(file,"r").use{reader->
                require(offset>=0L&&bytes>0L&&offset<=reader.length()-bytes)
                reader.seek(offset)
                fileReader(reader)
            }
        }
    }
    private data class Prior(val rows:List<JSONObject>,val spans:Map<Pair<String,Long>,Span>,val textSpecialistRoute:JSONObject?)

    private data class RetainedParent(val file:File,val saved:NexusIntegratedResults.Saved,val native:JSONObject,val index:JSONObject)

    private fun retainedParent(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,ref:Parent):RetainedParent{
        val requested=NexusIntegratedResults.Saved(ref.id,"E07","","text/plain",ref.file,ref.bytes,ref.sha,0L)
        val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,requested))
        require(Parent.from(saved)==ref&&saved.producer==pin.sha&&saved.revision==pin.revision&&
            saved.namespace==pin.namespace&&saved.project.orEmpty()==project){
            "This prior Writing document does not belong to the exact approved edition or workspace."
        }
        val path=File(file.parentFile,"receipt.json")
        require(path.isFile&&path.canonicalFile==path&&NexusJournalWire.admitLocal(path.length(),12))
        val root=JSONObject(path.readText())
        val native=root.getJSONObject("nativeResult")
        require(root.getString("id")==saved.id&&!native.has("measuredProduction"))
        return RetainedParent(file,saved,native,NexusAnimationWriting.index(native,saved))
    }

    private fun signedRevision(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,
                               requested:NexusSignedWritingContract.PriorPassage,correction:String,signal:CancellationSignal):Plan{
        signal.throwIfCanceled()
        val ref=Parent(requested.id,requested.file,requested.bytes,requested.sha)
        val retained=retainedParent(c,pin,project,ref)
        val previous=plan(c,pin,project,retained.index.getString("plan"))
        require(retained.index.getJSONArray("sections").length()==previous.directions.size+1)
        signal.throwIfCanceled()
        // Never reuse a previous correction, propagation or recalled sections.
        return ExactPassage(ref,previous,requested.section).approvedRevision(correction)
    }

    private fun openParent(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,ref:Parent,plan:Plan,
                           closure:JSONArray,signal:CancellationSignal,signed:Boolean=false):Prior{
        require((signed||project.isNotBlank()||plan.creative!=null)&&plan.section!=null)
        val (file,saved,native,planIndex)=retainedParent(c,pin,project,ref)
        require(p.canonical(native.getJSONArray("knowledge"))==p.canonical(closure)){
            "Use the original general edition and its exact approved Knowledge."
        }
        val index=planIndex.getJSONArray("sections")
        val before=this.plan(c,pin,project,planIndex.getString("plan"))
        require(before.brief==plan.brief&&before.directions==plan.directions&&before.creative==plan.creative&&before.outline==plan.outline&&index.length()==plan.directions.size+1){
            "Keep the earlier brief and ordered sections when revising an exact retained document."
        }
        NexusIntegratedResults.verify(file,saved,signal)
        val spans=LinkedHashMap<Pair<String,Long>,Span>()
        for(i in 0 until index.length()){
            val part=E04Writing.Passage.read(index.getJSONObject(i))
            spans[part.sha to part.bytes]=Span(file,part.offset,part.bytes)
        }
        return Prior(effectiveSections(native),spans,native.optJSONObject("textSpecialistRoute"))
    }

    internal fun verifyProtected(before:NexusControlAssets.Selected,after:NexusCreativeMedia.Asset,
                                target:Int,signal:CancellationSignal){
        val root=File(after.file.parentFile,"receipt.json")
        require(root.isFile&&root.canonicalFile==root&&NexusJournalWire.admitLocal(root.length(),12))
        val result=JSONObject(root.readText()).getJSONObject("nativeResult")
        require(result.getString("parentResult")==before.saved.sha&&result.getInt("revisedSection")==target&&
            !result.has("propagatedSections")&&!result.has("measuredProduction"))
        val first=before.output.detail;val second=after.detail
        require(p.same(first.getJSONObject("producer"),second.getJSONObject("producer"))&&
            p.canonical(first.getJSONArray("knowledge"))==p.canonical(second.getJSONArray("knowledge")))
        val old=first.getJSONObject("writing").getJSONArray("sections")
        val updated=second.getJSONObject("writing").getJSONArray("sections")
        require(old.length()==updated.length()&&target in 1..old.length())
        val x=ByteArray(32768);val y=ByteArray(x.size)
        RandomAccessFile(before.output.file,"r").use{a->RandomAccessFile(after.file,"r").use{b->
            for(i in 0 until old.length()){
                signal.throwIfCanceled()
                val left=E04Writing.Passage.read(old.getJSONObject(i))
                val right=E04Writing.Passage.read(updated.getJSONObject(i))
                require(left.section==i+1&&right.section==i+1)
                if(i+1==target){require(left.sha!=right.sha);continue}
                require(left.bytes==right.bytes&&left.sha==right.sha&&left.offset<=a.length()-left.bytes&&
                    right.offset<=b.length()-right.bytes&&left.complete==right.complete)
                var remaining=left.bytes
                val digest=MessageDigest.getInstance("SHA-256")
                a.seek(left.offset);b.seek(right.offset)
                while(remaining>0){
                    signal.throwIfCanceled()
                    val n=minOf(x.size.toLong(),remaining).toInt()
                    a.readFully(x,0,n);b.readFully(y,0,n)
                    require(java.util.Arrays.equals(x,0,n,y,0,n)){"A passage outside the requested scope changed."}
                    digest.update(x,0,n);remaining-=n
                }
                require(p.hex(digest.digest())==left.sha)
            }
        }}
    }

    data class SignedResult(val saved:NexusIntegratedResults.Saved,val notice:String)
    private class SignedRun(val accepted:NexusSignedWritingContract.Accepted,val check:()->Unit,
                            val readback:(NativePackage?)->Unit,val saved:(NexusIntegratedResults.Saved)->Unit)

    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,plan:Plan,signal:CancellationSignal,
            permit:String?=null,progress:(String)->Unit):String=runInternal(c,pin,project,plan,signal,permit,null,null,progress)

    internal fun runSigned(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,
        task:NexusSignedWritingContract.Accepted,signal:CancellationSignal,check:()->Unit,
        readback:(NativePackage?)->Unit,progress:(String)->Unit):SignedResult{
        var saved:NexusIntegratedResults.Saved?=null
        val plan=task.revision?.let{signedRevision(c,pin,project,it,task.opening,signal)}
            ?:Plan(task.opening,task.continuations,null,"")
        val notice=runInternal(c,pin,project,plan,signal,null,SignedRun(task,check,readback){saved=it},null,progress)
        return SignedResult(checkNotNull(saved){"The exact Writing result could not be reopened."},notice)
    }

    /** Exact ordinary native result, for the persistent original initiative.
     * This observes the existing result rather than creating another output. */
    internal fun runOriginal(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,plan:Plan,
                             signal:CancellationSignal,progress:(String)->Unit):JSONObject {
        require(plan.creative!=null)
        var record:JSONObject?=null
        runInternal(c,pin,project,plan,signal,null,null,{record=p.copy(it)},progress)
        return checkNotNull(record){"Native manuscript was not retained"}
    }
    private fun runInternal(c:Context,pin:NexusPrivateReviewSource.Binding,project:String,plan:Plan,signal:CancellationSignal,
            permit:String?,signed:SignedRun?,retainedOriginal:((JSONObject)->Unit)?,progress:(String)->Unit):String=NexusPhoneBudget.exclusive(c,signal){
        val route=NexusMeasuredProduction.current(c,pin,permit)
        if(route!=null){
            require(plan.parent==null&&(plan.earlier.isEmpty()||route.earlierWriting&&NexusWritingContinuity.supports(plan))){
                "Recall needs its own review, at least four sections and no simultaneous revision."
            }
            require(plan.directions.size>=2&&(plan.section==null||plan.section in 1..plan.directions.size)){
                "Use at least three chronological sections and revise a non-closing passage."
            }
            if(plan.through!=null)require(route.carriedWriting&&plan.through==plan.directions.size+1&&
                plan.section!=null&&plan.section<plan.directions.size){
                "This operation needs a carried-revision certificate and at least two later sections through the conclusion."
            }
        }
        val base=location(c,pin,project)
        val selected=if(plan.creative==null)store.productionKnowledge(c,pin) else null
        val knowledge=if(plan.creative!=null){
            require(route==null)
            NexusVisualKnowledge.production(c,"E07",NexusWritingCreativePlanning.rows(c,plan.creative,project,plan.parent==null),signal)
        }else if(selected!=null&&selected.length()>0)NexusJointActivation.production(c,pin,selected,signal) else JSONArray()
        val closure=JSONArray()
        for(i in 0 until knowledge.length()){
            val source=knowledge.getJSONObject(i)
            closure.put(JSONObject().apply{
                for(k in listOf("profile","namespace","revision","sha256","manifestChunk"))put(k,source.getString(k))
            })
        }
        val provenance=signed?.accepted?.provenance()
        if(signed!=null){
            require(route==null&&plan.through==null&&plan.earlier.isEmpty())
            val exact=signed.accepted.revision
            if(exact==null){require(plan.parent==null&&plan.section==null)}
            else require(plan.parent==Parent(exact.id,exact.file,exact.bytes,exact.sha)&&
                plan.section==exact.section&&plan.correction==signed.accepted.opening)
            val sources=List(closure.length()){i->
                val role=closure.getJSONObject(i)
                val row=NexusKnowledgeFiles.resolve(c,role.getString("namespace"),role.getString("sha256"))
                val exact=NexusSignedWritingContract.carrier(row)
                require(role.keys().asSequence().all{role.get(it)==exact.get(it)})
                exact.put("role","conditioning")
            }
            signed.accepted.requireSources(sources)
        }
        fun current(){
            signal.throwIfCanceled()
            route?.check(c)
            signed?.check?.invoke()
            if(plan.creative!=null)NexusWritingCreativePlanning.rows(c,plan.creative,project,plan.parent==null)
            else require(p.same(store.productionKnowledge(c,pin)?:JSONObject(),selected?:JSONObject())){
                "The signed writing dependencies changed. Reopen the workspace."
            }
        }
        val max=minOf(NexusCreatorSpans.STORAGE_LIMIT,
            NexusNativeTaskOptions.positiveInteger(store.retained(c,pin).admission.resources,"output_bytes"))
        val owner=plan.body(allowSingle=signed!=null).put("schema",SCHEMA).put("project",project).put("executable",pin.sha)
            .put("revision",pin.revision).put("knowledge",closure).apply{if(provenance!=null)put("signedTask",provenance)}
        require(NexusJournalWire.admitLocal(NexusJournalWire.utf8Extent(owner.toString()),12)){"The exact plan exceeds current working memory"}
        val id=p.digest(owner)
        fun assemblyFile(digest:String)=AtomicFile(File(base,"$digest.assembly"))
        fun savedMessage(result:JSONObject):String{
            val rows=result.getJSONArray("sections")
            val methods=(0 until rows.length()).count{rows.optJSONObject(it)?.has("writtenMethodologyEvidence")==true}
            return "Saved "+rows.length()+" sections in Writing results."+
            (if(methods>0)" Authored Methodology checks retained for $methods sections." else "")+
            (if(result.optInt("remainingObservedScopedContradictions",0)>0)
                " ${result.getInt("remainingObservedScopedContradictions")} explicit source-bound continuity discrepancies remain in the native draft." else "")+
            if(result.optInt("unresolvedContinuity",0)>0)" ${result.getInt("unresolvedContinuity")} downstream passages need continuity review; their original wording was retained."
            else if(result.getBoolean("complete"))" The wording still needs your review." else " This draft came from an incomplete search."
        }
        val receipt=JSONObject().put("schema",SCHEMA).put("plan",id).put("project",project)
            .put("executable",pin.sha).put("revision",pin.revision).put("maximumTextBytes",max).put("knowledge",closure)
            .put("qualityAccepted",false).put("canonicalWrite",false)
            .apply{if(provenance!=null)put("signedTask",provenance);plan.creative?.let{put("creative",it.wire());put("outline",JSONArray(plan.outline.map{row->row.wire()}))}}
        fun saved(result:JSONObject){
            if(signed!=null)signed.saved(NexusIntegratedResults.savedSignedWriting(c,pin,result,signal))
            else if(plan.creative!=null){
                val resultId=java.util.UUID.nameUUIDFromBytes(p.utf8("E07/"+pin.sha+"/"+result.getString("plan"))).toString()
                NexusWritingLibrary.enqueue(c,resultId)
            }
            retainedOriginal?.invoke(result)
        }
        route?.mark(receipt)
        val specialistJournal=if(signed!=null||route!=null)null else (plan.creative?.let{NexusTextSpecialistRouting.creative(c,pin,project,it)}
            ?:AtomicFile(File(base,"$id.text-route")))
        specialistJournal?.let{NexusTextSpecialistRouting.retained(it,pin)}?.let{receipt.put("textSpecialistRoute",it)}
        plan.parent?.let{receipt.put("parentResult",it.sha)}
        current()
        // Reopened child results still require checking the exact retained
        // parent bytes. An old child does not approve an unavailable parent.
        val signedParent=if(signed==null)null else plan.parent?.let{openParent(c,pin,project,it,plan,closure,signal,signed=true)}
        val visible=NexusIntegratedResults.reopenWritingCapture(c,pin,receipt,signal){retained,extent->
            val seal=NexusPhoneReview.load(assemblyFile(NexusWritingRetainedCapture.basis(retained)))
            NexusWritingRetainedCapture.matchSeal(seal,retained,extent)
        }
        if(visible!=null){
            current()
            NexusWritingAssemblyJournal.retire(base,NexusWritingRetainedCapture.basis(visible))
            saved(visible)
            return@exclusive savedMessage(visible)
        }
        val previous=signedParent?:plan.parent?.let{openParent(c,pin,project,it,plan,closure,signal)}
        val olderPlan=planFile(base,id).baseFile.exists()
        // Alternative controls were not a member of older exact section
        // requests. Freeze their authority before starting a fresh plan;
        // never alter an existing plan's native grant merely on upgrade.
        val procedureAlternativeFile=AtomicFile(File(base,"$id.procedure-alternatives-policy"))
        val alternativeRoster=JSONArray()
        for(i in 0 until knowledge.length()){
            val row=knowledge.getJSONObject(i)
            row.optJSONArray("procedureAlternatives")?.takeIf{it.length()>0}?.let{entries->
                alternativeRoster.put(JSONObject().put("namespace",row.getString("namespace")).put("revision",row.getString("revision"))
                    .put("sha256",row.getString("sha256")).put("digest",p.digest(JSONObject().put("alternatives",entries))))
            }
        }
        val alternativePolicy=JSONObject().put("schema","nexus.writing-procedure-alternatives/1").put("plan",id)
            .put("executable",pin.sha).put("revision",pin.revision).put("selections",alternativeRoster)
        val priorAlternatives=NexusPhoneReview.load(procedureAlternativeFile)
        if(priorAlternatives!=null)require(p.same(priorAlternatives,alternativePolicy))
        else if(!olderPlan&&alternativeRoster.length()>0){current();NexusPhoneReview.save(procedureAlternativeFile,alternativePolicy)}
        else if(olderPlan)for(i in 0 until knowledge.length())knowledge.getJSONObject(i).remove("procedureAlternatives")

        // Never recalculate protected earlier-section requests under a new
        // recall algorithm. Fresh creative manuscripts freeze their policy
        // before any section starts; pre-existing plans keep lexical recall.
        val semanticRecall=if(signed==null&&plan.creative!=null){
            val file=AtomicFile(File(base,"$id.recall-policy"))
            val expected=JSONObject().put("schema","nexus.writing-semantic-recall/1").put("plan",id).put("executable",pin.sha).put("revision",pin.revision)
            val retained=NexusPhoneReview.load(file)
            if(retained!=null){require(p.same(retained,expected));true}
            else if(!olderPlan){current();NexusPhoneReview.save(file,expected);true}else false
        }else false
        // A new plan may also recall genuine acquired contextual states
        // even when a literal relation couldn't be parsed. Freeze before any
        // actual section. Old manifests and signed task replays stay exact.
        val learnedRecallPolicy=if(semanticRecall&&signed==null&&route==null&&plan.creative!=null){
            val file=AtomicFile(File(base,"$id.learned-recall-policy"))
            fun expected(policy:String)=JSONObject().put("schema","nexus.writing-learned-recall/1").put("policy",policy)
                .put("plan",id).put("executable",pin.sha).put("revision",pin.revision)
            val retained=NexusPhoneReview.load(file)
            if(retained!=null){
                val policy=retained.getString("policy")
                require(policy in setOf(NexusWritingLearnedRecall.POLICY,NexusWritingLearnedRecall.SPAN_POLICY,NexusWritingLearnedRecall.RANGED_POLICY)&&p.same(retained,expected(policy)))
                policy
            }else if(!olderPlan){current();NexusPhoneReview.save(file,expected(NexusWritingLearnedRecall.RANGED_POLICY));NexusWritingLearnedRecall.RANGED_POLICY}else null
        }else null
        // A separate frozen policy preserves old plans and journals exactly.
        val literalContextRecall=if(semanticRecall&&signed==null&&route==null&&plan.creative!=null){
            val file=AtomicFile(File(base,"$id.literal-context-policy"))
            val expected=JSONObject().put("schema",NexusWritingContextualRecall.POLICY)
                .put("plan",id).put("executable",pin.sha).put("revision",pin.revision)
            val retained=NexusPhoneReview.load(file)
            if(retained!=null){require(p.same(retained,expected));true}
            else if(!olderPlan){current();NexusPhoneReview.save(file,expected);true}else false
        }else false
        // Freeze verified native Methodology retakes before the first
        // ordinary creative section. Existing/signed plans keep their exact
        // historical requests, and a missing scratch replay must reproduce
        // the immutable retained attempt receipt rather than retry differently.
        val adaptiveMethodology=if(signed==null&&route==null&&plan.creative!=null&&
            (0 until knowledge.length()).any{knowledge.getJSONObject(it).has("writtenPolicy")}){
            val file=AtomicFile(File(base,"$id.methodology-revision-policy"))
            fun expected(version:String)=JSONObject().put("schema","nexus.writing-methodology-revision/$version")
                .put("plan",id).put("executable",pin.sha).put("revision",pin.revision)
            val retained=NexusPhoneReview.load(file)
            if(retained!=null){
                val version=retained.getString("schema").substringAfterLast("/").also{require(it in setOf("1","2","3","4","5","6","7"))}
                require(p.same(retained,expected(version)));"native-verified/$version"
            }
            else if(!olderPlan){current();NexusPhoneReview.save(file,expected("7"));"native-verified/7"}else null
        }else null
        val sourceProcedureExecution=if(adaptiveMethodology!=null&&
            (0 until knowledge.length()).any{knowledge.getJSONObject(it).optJSONObject("authoredProcedureIntent")?.optString("schema")=="asterion.creator-authored-procedure-synthesis/3"}){
            val file=AtomicFile(File(base,"$id.source-procedure-policy"))
            val expected=JSONObject().put("schema","nexus.writing-source-procedure/1").put("plan",id)
                .put("executable",pin.sha).put("revision",pin.revision)
            val retained=NexusPhoneReview.load(file)
            if(retained!=null){require(p.same(retained,expected));true}
            else if(!olderPlan){current();NexusPhoneReview.save(file,expected);true}else false
        }else false
        val adaptiveReceiptSchema=adaptiveMethodology?.substringAfterLast('/')?.let{version->
            "asterion.writing-methodology-revision/"+if(version in setOf("3","4","5"))"3" else version
        }
        val narrativeTrajectories=if(signed==null&&route==null&&plan.creative!=null){
            val file=AtomicFile(File(base,"$id.narrative-trajectory-policy"))
            val expected=JSONObject().put("schema","nexus.writing-narrative-trajectory/1")
                .put("plan",id).put("executable",pin.sha).put("revision",pin.revision)
            val retained=NexusPhoneReview.load(file)
            if(retained!=null){require(p.same(retained,expected));true}
            else if(!olderPlan){current();NexusPhoneReview.save(file,expected);true}else false
        }else false
        val narrativeAgenda=if(signed==null&&route==null&&plan.creative!=null){
            val file=AtomicFile(File(base,"$id.narrative-agenda-policy"))
            fun expected(version:String)=JSONObject().put("schema","nexus.writing-narrative-agenda/$version")
                .put("plan",id).put("executable",pin.sha).put("revision",pin.revision)
            val retained=NexusPhoneReview.load(file)
            if(retained!=null){
                val version=retained.getString("schema").substringAfterLast("/").also{require(it in setOf("1","2","3","4","5","6","7"))}
                require(p.same(retained,expected(version)))
                when(version){"1"->"same-scope-questions/1";"2"->"attributed-perspectives/2";"3"->"scoped-event-dependencies/3";"4"->"focused-event-recall/4";"5"->"character-objective-recall/5";"6"->"character-information-access/6";else->"open-relational-recall/7"}
            }else if(!olderPlan){current();NexusPhoneReview.save(file,expected("7"));"open-relational-recall/7"}else null
        }else null
        val temporalFrontier=if(signed==null&&route==null&&plan.creative!=null&&adaptiveMethodology==null){
            val file=AtomicFile(File(base,"$id.temporal-frontier-policy"))
            fun expected(version:String)=JSONObject().put("schema","nexus.writing-temporal-frontier/$version").put("plan",id).put("executable",pin.sha).put("revision",pin.revision)
            val retained=NexusPhoneReview.load(file)
            if(retained!=null){
                val version=retained.getString("schema").substringAfterLast("/").also{require(it in setOf("1","2"))}
                require(p.same(retained,expected(version)));if(version=="1")"scoped-transitive-repair/1" else "scoped-relational-frontier/2"
            }else if(!olderPlan){current();NexusPhoneReview.save(file,expected("2"));"scoped-relational-frontier/2"}else null
        }else null
        var causalSelection:JSONObject?=null
        val causalRetake=if(signed==null&&route==null&&plan.creative!=null){
            val file=AtomicFile(File(base,"$id.causal-retake-policy"))
            fun expected(version:String)=JSONObject().put("schema","nexus.writing-causal-retake/$version").put("plan",id).put("executable",pin.sha).put("revision",pin.revision)
            val retained=NexusPhoneReview.load(file)
            if(retained!=null){
                val version=retained.getString("schema").substringAfterLast("/").also{require(it in setOf("1","2","3","4","5"))}
                if(version=="4"||version=="5"&&retained.has("selection")){
                    causalSelection=checkNotNull(NexusNonvisualMethodologyTrials.causalSelection(knowledge,pin))
                    require(p.same(retained,expected(version).put("selection",causalSelection)))
                }else require(p.same(retained,expected(version)))
                "scoped-causal-temporal-repair/$version"
            }else if(!olderPlan){
                current();causalSelection=NexusNonvisualMethodologyTrials.causalSelection(knowledge,pin)
                val policy=expected("5").apply{causalSelection?.let{put("selection",it)}}
                NexusPhoneReview.save(file,policy);"scoped-causal-temporal-repair/5"
            }else null
        }else null
        // Exact older grants do not acquire a different state roster merely
        // because a newer engine became available.
        val stateHistoryPolicy=if(signed==null&&route==null&&plan.creative!=null){
            val file=AtomicFile(File(base,"$id.character-state-policy"))
            fun expected(policy:String)=JSONObject().put("schema","nexus.writing-character-state/1").put("policy",policy)
                .put("plan",id).put("producer",pin.sha).put("revision",pin.revision)
            val old=NexusPhoneReview.load(file)
            if(old!=null){val policy=old.getString("policy")
                require(policy in setOf(NexusWritingStateFrontier.POLICY,NexusWritingStateFrontier.RELATIONAL_POLICY,NexusWritingStateFrontier.SCOPED_EVENT_POLICY)&&p.same(old,expected(policy)));policy}
            else if(!olderPlan){current();val policy=NexusWritingStateFrontier.SCOPED_EVENT_POLICY
                NexusPhoneReview.save(file,expected(policy));policy}else null
        }else null
        if(signed==null)remember(base,id,owner) else archive(base,id,owner)
        val original=JSONArray()
        val vm=Runtime.getRuntime()
        fun admit(bytes:Long){
            val free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
            require(bytes in 1..minOf(max,free/12)){"A section exceeds current working memory or the signed output grant"}
        }
        fun sectionSpan(row:JSONObject):Span {
            val sha=row.getString("literalSha256")
            require(p.sha.matches(sha))
            val extent=row.getLong("bytes")
            previous?.spans?.get(sha to extent)?.let{return it}
            val file=NexusWritingSectionScratch.location(base,sha)
            require(file.isFile&&file.length()==extent&&extent>0)
            return Span(file,0L,extent)
        }
        fun literal(row:JSONObject):String{
            val span=sectionSpan(row)
            admit(span.bytes)
            val bytes=ByteArray(Math.toIntExact(span.bytes))
            span.open{reader->
                var offset=0
                while(offset<bytes.size){
                    signal.throwIfCanceled()
                    val n=minOf(65536,bytes.size-offset)
                    reader.readFully(bytes,offset,n);offset+=n
                }
            }
            val text=String(bytes,Charsets.UTF_8)
            require(p.utf8(text).contentEquals(bytes)&&p.digest(text)==row.getString("literalSha256")){
                "A protected section changed"
            }
            return text
        }
        // Exact source range without materializing a potentially enormous
        // preceding section. Compute complete section SHA independently
        // while retaining at most the requested bounded UTF-8 aperture.
        fun rangeBytes(row:JSONObject,start:Int,count:Int):ByteArray{
            val span=sectionSpan(row);require(start>=0&&count>0&&start.toLong()+count<=span.bytes)
            require(NexusJournalWire.admitLocal(count.toLong(),4))
            val digest=MessageDigest.getInstance("SHA-256");val out=ByteArray(count)
            span.open{reader->
                val block=ByteArray(65536);var at=0L;var copied=0
                val end=start.toLong()+count
                while(at<span.bytes){
                    signal.throwIfCanceled()
                    val n=minOf(block.size.toLong(),span.bytes-at).toInt();reader.readFully(block,0,n)
                    digest.update(block,0,n)
                    val high=at+n
                    if(start.toLong()<high&&end>at){
                        val a=(maxOf(at,start.toLong())-at).toInt();val z=(minOf(high,end)-at).toInt()
                        block.copyInto(out,copied,a,z);copied+=z-a
                    }
                    at=high
                }
                require(copied==count)
            }
            require(p.hex(digest.digest())==row.getString("literalSha256")){"A protected earlier section changed"}
            return out
        }
        fun sourceRegion(row:JSONObject,start:Int,capacity:Int):NexusWritingLearnedRecall.Companion.Region{
            val extent=row.getLong("bytes")
            require(start>=0&&start.toLong()<extent&&capacity>=4&&extent<=Int.MAX_VALUE)
            val length=minOf(extent-start,capacity.toLong()+4).toInt()
            val bytes=rangeBytes(row,start,length)
            val local=NexusWritingLearnedRecall.region(bytes,0,capacity)
            return NexusWritingLearnedRecall.Companion.Region(start,Math.addExact(start,local.end),local.text)
        }
        fun exactFocus(row:JSONObject,focus:NexusWritingLearnedRecall.Companion.Focus):String{
            val bytes=rangeBytes(row,focus.start,focus.end-focus.start)
            val literal=String(bytes,Charsets.UTF_8)
            require(p.utf8(literal).contentEquals(bytes)&&p.digest(literal)==focus.sha&&!focus.blank&&!literal.isBlank())
            return literal
        }
        val memoryProfiles=NexusWritingMemory.Cache{vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())}
        fun earlier(index:Int,direction:String,preceding:String,resolved:(Int)->JSONObject,
                    learnedRecall:NexusWritingLearnedRecall?):JSONArray=JSONArray().apply{
            val free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
            var remaining=minOf(max,free/24)
            val automatic=signed==null&&plan.creative!=null&&plan.earlier.isEmpty()
            val focused=mutableMapOf<Int,NexusWritingLearnedRecall.Companion.Focus>()
            val ranged=mutableSetOf<Int>()
            val rangePolicy=learnedRecallPolicy==NexusWritingLearnedRecall.RANGED_POLICY
            // Within this exact continuation, a proved source aperture can
            // serve selection, frozen roster and live request. The native
            // descriptor still independently verifies full source custody.
            val verifiedRanges=HashMap<Triple<String,Int,Int>,String>()
            fun checkedFocus(row:JSONObject,focus:NexusWritingLearnedRecall.Companion.Focus):String{
                val key=Triple(row.getString("literalSha256"),focus.start,focus.end)
                val cached=verifiedRanges[key]
                if(cached!=null){require(p.digest(cached)==focus.sha&&!focus.blank&&!cached.isBlank());return cached}
                return exactFocus(row,focus).also{verifiedRanges[key]=it}
            }
            val numbers=if(automatic&&index>=3){
                // Freeze the exact recalled roster per actual continuation
                // and effective prior section revisions. A resumed partial
                // manuscript must not regenerate an already retained section
                // simply because current memory pressure changed rankings.
                val candidates=(2 until index).map{number->
                    signal.throwIfCanceled();number to resolved(number)
                }
                fun source(number:Int,row:JSONObject)=NexusWritingSemanticRecall.Source(number,row.getString("literalSha256"),row.optJSONObject("narrativeObservation"))
                fun select():List<Int>{
                    val query=NexusWritingMemory.profile(direction+"\n"+preceding)
                    val passages=candidates.mapNotNull{(number,row)->
                        signal.throwIfCanceled();val sha=row.getString("literalSha256");val bytes=row.getLong("bytes")
                        if(bytes in 1..remaining)NexusWritingMemory.Passage(number,sha,bytes,
                            NexusWritingMemory.matching(memoryProfiles.acquire(sha){literal(row)},query))
                        else if(rangePolicy&&bytes in 1..Int.MAX_VALUE.toLong())
                            NexusWritingMemory.Passage(number,sha,bytes,NexusWritingMemory.Profile(emptyMap(),0))
                        else null
                    }
                    val typed=if(semanticRecall){
                        // Even a passage too large to carry can contribute a
                        // provisional retrieval edge through its already
                        // retained parser observations. The v3 range route
                        // carries a selected exact acquired span instead of
                        // mistaking it for a complete narrative source.
                        val eligible=passages.mapTo(hashSetOf()){it.section}
                        NexusWritingSemanticRecall.evidence(query,source(index,resolved(index)),source(1,resolved(1)),
                            candidates.asSequence().map{(number,row)->source(number,row)}.asIterable(),free/16,trajectoryAware=narrativeTrajectories,perspectiveAware=narrativeAgenda in setOf("character-information-access/6","open-relational-recall/7"),relationalAware=narrativeAgenda=="open-relational-recall/7").filterKeys{it in eligible}
                    }else emptyMap()
                    val learned=if(learnedRecallPolicy==NexusWritingLearnedRecall.SPAN_POLICY||rangePolicy){
                        val reader:((NexusWritingMemory.Passage,Int,Int)->NexusWritingLearnedRecall.Companion.Region)?=if(rangePolicy)
                            {candidate,start,capacity->sourceRegion(resolved(candidate.section),start,capacity).also{region->
                                verifiedRanges[Triple(candidate.sha,region.start,region.end)]=region.text
                            }} else null
                        val match=learnedRecall?.focusedEvidence(direction,preceding,passages,typed,sourceRegion=reader){candidate->literal(resolved(candidate.section))}
                        match?.let{focused.putAll(it.focus)}
                        match?.scores.orEmpty()
                    }else learnedRecall?.evidence(direction+"\n"+preceding,passages,typed){candidate->literal(resolved(candidate.section))}.orEmpty()
                    val eligible=if(!rangePolicy)passages else passages.mapNotNull{passage->
                        if(passage.bytes<=remaining)passage
                        else focused[passage.section]?.let{focus->
                            val bytes=(focus.end-focus.start).toLong()+512L
                            if(bytes<=remaining)passage.copy(bytes=bytes)else null
                        }
                    }
                    val contextual=if(literalContextRecall){
                        val admitted=eligible.asSequence().filter{resolved(it.section).getLong("bytes")<=minOf(remaining,free/32)}
                        NexusWritingContextualRecall.evidence(direction+"\n"+preceding,admitted.map{candidate->
                            NexusWritingContextualRecall.Source(candidate.section,literal(resolved(candidate.section)))
                        },free/32){signal.throwIfCanceled()}
                    }else emptyMap()
                    return NexusWritingMemory.select(query,eligible,remaining,typed,learned,contextual).map{it.section}.also{chosen->
                        if(rangePolicy)for(number in chosen)if(resolved(number).getLong("bytes")>remaining)ranged+=number
                    }
                }
                if(!semanticRecall)select() else{
                    val roster=MessageDigest.getInstance("SHA-256")
                    fun observationPin(row:JSONObject)=row.optJSONObject("narrativeObservation")?.let{p.digest(it)}.orEmpty()
                    fun sourcePin(number:Int,row:JSONObject){signal.throwIfCanceled();roster.update(p.utf8("$number:${row.getString("literalSha256")}:${row.getLong("bytes")}:${observationPin(row)}\n"))}
                    sourcePin(1,resolved(1));for((number,row)in candidates)sourcePin(number,row);sourcePin(index,resolved(index))
                    val descriptor=p.digest(JSONObject().put("plan",id).put("section",index+1).put("direction",direction).put("preceding",p.digest(preceding)).put("priorRoster",p.hex(roster.digest()))
                        .apply{if(narrativeTrajectories)put("trajectoryPolicy","source-state-trajectories/1");if(narrativeAgenda in setOf("character-information-access/6","open-relational-recall/7"))put("perspectivePolicy",narrativeAgenda)
                            learnedRecallPolicy?.let{put("learnedPolicy",it)};if(literalContextRecall)put("literalContextPolicy",NexusWritingContextualRecall.POLICY)})
                    val journal=AtomicFile(File(base,"$id.$index.$descriptor.recall"))
                    fun journalBudget()=((vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))/12).coerceIn(1,Int.MAX_VALUE.toLong()).toInt()
                    val saved=NexusPhoneReview.load(journal,(journalBudget().toLong()+512).coerceAtMost(Int.MAX_VALUE.toLong()),checkCapacity=true)
                    if(saved!=null){
                        require(saved.getString("schema")=="nexus.writing-recall-selection/1"&&saved.getString("descriptor")==descriptor)
                        val rows=saved.getJSONArray("sections");val restored=ArrayList<Int>(rows.length())
                        for(i in 0 until rows.length()){
                            val pin=rows.getJSONObject(i);val number=pin.getInt("section")
                            require(number in 2 until index&&(restored.isEmpty()||number>restored.last()))
                            val actual=resolved(number);require(actual.getString("literalSha256")==pin.getString("sha256")&&actual.getLong("bytes")==pin.getLong("bytes"))
                            if(learnedRecallPolicy==NexusWritingLearnedRecall.SPAN_POLICY||rangePolicy)pin.optJSONObject("focus")?.let{
                                val focus=NexusWritingLearnedRecall.Companion.Focus.read(it)
                                if(pin.optBoolean("ranged")){
                                    require(rangePolicy);checkedFocus(actual,focus);ranged+=number
                                }else focus.verify(literal(actual))
                                focused[number]=focus
                            }
                            require(!pin.optBoolean("ranged")||number in ranged)
                            restored+=number
                        }
                        restored
                    }else{
                        val chosen=select();val rows=JSONArray()
                        for(number in chosen){val row=resolved(number);rows.put(JSONObject().put("section",number).put("sha256",row.getString("literalSha256")).put("bytes",row.getLong("bytes"))
                            .apply{focused[number]?.let{focus->
                                if(number in ranged){checkedFocus(row,focus);put("ranged",true)}else focus.verify(literal(row))
                                put("focus",focus.wire())
                            }})}
                        current();NexusPhoneReview.save(journal,JSONObject().put("schema","nexus.writing-recall-selection/1").put("descriptor",descriptor).put("sections",rows),maximumBytes=journalBudget())
                        chosen
                    }
                }
            }else plan.earlier
            for(number in numbers){
                if(number>=index)break
                val row=resolved(number)
                val bytes=row.getLong("bytes")
                if(number in ranged){
                    val focus=checkNotNull(focused[number]);val n=(focus.end-focus.start).toLong()+512L
                    require(rangePolicy&&n in 1..remaining)
                    remaining-=n
                    put(JSONObject().put("section",number).put("sha256",row.getString("literalSha256"))
                        .put("text",checkedFocus(row,focus)).put("sourceBytes",bytes)
                        .put("sourceRange",focus.wire()))
                }else{
                    require(bytes in 1..remaining){"The selected earlier passages exceed current working memory or the signed budget."}
                    remaining-=bytes
                    val text=literal(row)
                    put(JSONObject().put("section",number).put("sha256",row.getString("literalSha256"))
                        .put("text",text).apply{focused[number]?.let{focus->focus.verify(text);put("focus",focus.wire())}})
                }
            }
        }
        fun checkEarlier(receipt:JSONObject,expected:JSONArray?,automatic:Boolean){
            val rows=receipt.optJSONArray("earlierContinuity")
            val count=expected?.length()?:0
            if(count==0){require(rows==null);return}
            if(automatic&&rows==null)return // optional retrieved evidence did not fit the signed context
            require(rows?.length()==count)
            for(i in 0 until count){
                val observed=checkNotNull(rows).getJSONObject(i)
                val input=checkNotNull(expected).getJSONObject(i)
                val original=p.utf8(input.getString("text"))
                val n=observed.getInt("bytes")
                require(observed.getInt("section")==input.getInt("section")&&observed.get("sourceSha256")==input.get("sha256")&&
                    n in 1..original.size)
                val hash=MessageDigest.getInstance("SHA-256")
                val range=input.optJSONObject("sourceRange")
                val start=if(range!=null){
                    require(automatic&&observed.getBoolean("completeSourceStreamVerified")&&
                        p.same(observed.getJSONObject("sourceRange"),range)&&observed.getLong("sourceBytes")==input.getLong("sourceBytes"))
                    Math.toIntExact(observed.getLong("startByte")-range.getLong("startByte"))
                }else if(automatic)observed.optInt("startByte",original.size-n)else original.size-n
                require(start in 0..original.size-n)
                input.optJSONObject("focus")?.let{f->
                    val focus=NexusWritingLearnedRecall.Companion.Focus.read(f)
                    require(start<focus.end&&start+n>focus.start){"The acquired earlier focus was not carried."}
                }
                hash.update(original,start,n)
                require(p.hex(hash.digest())==observed.getString("excerptSha256")){"Writing returned different earlier evidence."}
            }
        }
        NexusVisualKnowledge.read(c,pin,signal){native->
            signed?.readback?.invoke(native)
            val learnedRecall=if(learnedRecallPolicy!=null)try{
                NexusWritingLearnedRecall(c,base,pin,native,signal){vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())}
            }catch(stop:android.os.OperationCanceledException){throw stop}catch(_:Exception){signal.throwIfCanceled();null}else null
            val specialistRoute=specialistJournal?.let{journal->NexusTextSpecialistRouting.freeze(journal,pin,olderPlan&&previous==null){
                if(previous!=null)previous.textSpecialistRoute else NexusTextSpecialistRouting.plan(native,pin)
            }}
            if(previous!=null&&specialistJournal!=null)require(p.canonical(specialistRoute)==p.canonical(previous.textSpecialistRoute)){"The retained manuscript uses a different acquired specialist route."}
            specialistRoute?.let{NexusTextSpecialistRouting.check(it,pin);receipt.put("textSpecialistRoute",it)}
            // The learned outline is a provisional future plan, never
            // narrator truth. Retain an exact admitted roster per section so
            // a resumed manuscript cannot silently change its foreshadowing
            // context because current memory availability changed.
            fun futureOutline(index:Int):JSONArray{
                if(signed!=null||plan.creative==null||plan.outline.isEmpty()||
                    plan.outline.any{it.planningPolicy !in setOf("acquired-outline-context/2","acquired-outline-context/3","acquired-outline-context/4")}||index>=plan.outline.lastIndex)return JSONArray()
                val journal=AtomicFile(File(base,"$id.$index.future-outline"))
                fun source(number:Int):NexusWritingSemanticRecall.Source{
                    val row=plan.outline[number-1]
                    return NexusWritingSemanticRecall.Source(number,row.digest,row.narrativeObservation?.let(::JSONObject))
                }
                fun wire(number:Int):JSONObject{
                    val row=plan.outline[number-1]
                    return JSONObject().put("section",number).put("literal",row.literal).put("literalSha256",row.digest)
                        .put("provisionalPlan",true).put("operationDigest",row.operation).put("capturedSha256",row.captured)
                        .put("complete",row.complete).apply{row.narrativeObservation?.let{put("observation",JSONObject(it))}}
                }
                val frozen=NexusPhoneReview.load(journal)
                val roster=if(frozen!=null){
                    require(frozen.getString("schema")=="nexus.writing-future-outline/1"&&frozen.getString("plan")==id&&frozen.getInt("section")==index+1)
                    val rows=frozen.getJSONArray("sources")
                    (0 until rows.length()).map{i->rows.getJSONObject(i).let{row->
                        val number=row.getInt("section");require(number in index+2..plan.outline.size&&row.getString("sha256")==plan.outline[number-1].digest)
                        number
                    }}.also{require(it==it.distinct().sorted())}
                }else{
                    val free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
                    var allowance=minOf(max/16,free/24).coerceAtLeast(0L)
                    val eligible=(index+2..plan.outline.size)
                    val query=NexusWritingMemory.profile(plan.outline[index].literal)
                    val candidates=eligible.mapNotNull{number->
                        signal.throwIfCanceled()
                        val row=plan.outline[number-1]
                        val bytes=p.utf8(row.literal).size.toLong()+(row.narrativeObservation?.let{p.utf8(it).size.toLong()}?:0L)+512L
                        if(bytes !in 1..allowance)null else NexusWritingMemory.Passage(number,row.digest,bytes,
                            NexusWritingMemory.matching(memoryProfiles.acquire(row.digest){row.literal},query))
                    }
                    val typed=NexusWritingSemanticRecall.evidence(query,source(index+1),source(1),
                        eligible.asSequence().map(::source).asIterable(),free/16,trajectoryAware=true,perspectiveAware=narrativeAgenda in setOf("character-information-access/6","open-relational-recall/7"),relationalAware=narrativeAgenda=="open-relational-recall/7")
                    val ranked=NexusWritingMemory.select(query,candidates,allowance,typed).map{it.section}
                    val selected=mutableSetOf<Int>()
                    val bySection=candidates.associateBy{it.section}
                    for(number in (listOf(index+2,plan.outline.size)+ranked).distinct()){
                        val count=bySection[number]?.bytes?:continue
                        if(count<=allowance){allowance-=count;selected+=number}
                    }
                    selected.sorted().also{numbers->
                        current()
                        NexusPhoneReview.save(journal,JSONObject().put("schema","nexus.writing-future-outline/1").put("plan",id)
                            .put("section",index+1).put("sources",JSONArray(numbers.map{number->JSONObject().put("section",number).put("sha256",plan.outline[number-1].digest)})))
                    }
                }
                return JSONArray(roster.map(::wire))
            }
            fun render(mode:String,index:Int,direction:String?,opening:String?,previousText:String?,draft:String?,change:String?=null,
                       earlier:JSONArray?=null,semantic:JSONArray?=null,stateHistory:JSONArray?=null,rangeSource:((Int)->JSONObject)?=null):JSONObject{
                NexusPhoneBudget.ready(c,signal)
                val request=JSONObject().put("method","nativeWritingSection").put("mode",mode).put("expected",pin.revision)
                    .put("brief",plan.brief).put("direction",direction).put("opening",opening)
                    .put("previous",previousText).put("draft",draft).put("knowledge",knowledge).apply{
                        if(change!=null)put("change",change)
                        if((0 until knowledge.length()).any{knowledge.getJSONObject(it).has("writtenPolicy")})
                            put("writingContext",NexusWritingMethodologyCooperation.context(plan.creative,
                                if(mode.startsWith("revise"))"revision" else "production",index+1,plan.directions.size+1))
                        if(signed==null&&plan.creative!=null){
                            put("retainNarrativeSemantic",true)
                            if(semantic!=null&&semantic.length()>0)put("manuscriptSemantic",semantic).put("sectionOrdinal",index+1)
                        }
                        if(earlier!=null&&earlier.length()>0){
                            val full=JSONArray();val ranges=JSONArray()
                            for(i in 0 until earlier.length()){
                                val row=earlier.getJSONObject(i)
                                if(row.has("sourceRange"))ranges.put(row)else full.put(row)
                            }
                            put("sectionOrdinal",index+1)
                            if(full.length()>0)put("earlierContinuity",full)
                            if(ranges.length()>0){require(learnedRecallPolicy==NexusWritingLearnedRecall.RANGED_POLICY&&rangeSource!=null)
                                put("earlierSourceRanges",ranges)}
                            if(signed==null&&plan.creative!=null&&plan.earlier.isEmpty()){
                                put("retrievalContinuity",true)
                                if(learnedRecallPolicy in setOf(NexusWritingLearnedRecall.SPAN_POLICY,NexusWritingLearnedRecall.RANGED_POLICY)&&
                                    (0 until earlier.length()).any{earlier.getJSONObject(it).has("focus")||earlier.getJSONObject(it).has("sourceRange")})
                                    put("acquiredSpanContinuity",learnedRecallPolicy)
                            }
                        }
                    }
                if(stateHistoryPolicy!=null&&(mode=="continue"||mode=="revise-context"&&stateHistoryPolicy!=NexusWritingStateFrontier.POLICY)){
                    request.put("characterStatePolicy",stateHistoryPolicy)
                    if(stateHistory!=null&&stateHistory.length()>0)request.put("characterStateHistory",stateHistory).put("sectionOrdinal",index+1)
                }
                if(mode=="open"||mode=="continue"){
                    val future=futureOutline(index)
                    if(future.length()>0)request.put("plannedFuturePolicy","actual-outline-intent/1").put("plannedFuture",future)
                        .put("sectionOrdinal",index+1)
                }
                specialistRoute?.let{request.put("textSpecialistRoute",it)}
                if(adaptiveMethodology!=null)request.put("methodologyAdaptiveRevision",adaptiveMethodology)
                if(sourceProcedureExecution)request.put("sourceProcedureExecution","observed-native/1")
                if(narrativeTrajectories)request.put("manuscriptTrajectoryPolicy","source-state-trajectories/1")
                if(narrativeAgenda!=null)request.put("manuscriptAgendaPolicy",narrativeAgenda)
                if(temporalFrontier!=null&&mode=="continue")request.put("temporalFrontierPolicy",temporalFrontier)
                if(causalRetake!=null&&(mode=="continue"||mode=="revise-context"&&causalRetake=="scoped-causal-temporal-repair/5")){
                    request.put("causalRetakePolicy",causalRetake)
                    causalSelection?.let{request.put("causalRetakeSelection",it)}
                }
                fun grantKey()=p.digest(JSONObject().put("schema",SCHEMA).put("section",index).put("request",request)
                    .apply{if(provenance!=null)put("signedTask",provenance)})
                var key=grantKey()
                // A partially generated manuscript may predate semantic
                // carry. Reuse its exact older section grant when no actual
                // semantic observation is being supplied, rather than
                // regenerating a previously retained literal after upgrade.
                if(request.optBoolean("retainNarrativeSemantic")&&!request.has("manuscriptSemantic")&&
                    !File(base,"$key.signed").exists()){
                    request.remove("retainNarrativeSemantic");val prior=grantKey()
                    if(File(base,"$prior.signed").exists())key=prior else request.put("retainNarrativeSemantic",true)
                }
                val grant=AtomicFile(File(base,"$key.signed"))
                val existing=NexusPhoneReview.load(grant)
                if(existing!=null){
                    require(existing.getString("owner")==pin.sha&&existing.getString("sectionKey")==key&&
                        existing.getString("namespace")==pin.namespace&&existing.getString("revision")==pin.revision&&
                        existing.getString("schema")=="asterion.writing-section/1"&&
                        existing.get("qualityAccepted")==false&&existing.get("canonicalWrite")==false)
                    if(mode=="revise-context")require(existing.getInt("revisedContextBytes")>0)
                    checkEarlier(existing,earlier,request.optBoolean("retrievalContinuity"))
                    NexusTextSpecialistRouting.writingReceipt(specialistRoute,existing)
                    val span=existing.getString("literalSha256") to p.integer(existing,"bytes",1L,max)
                    if(previous?.spans?.containsKey(span)==true){
                        literal(existing) // immutable retained parent, never repaired
                        return existing
                    }
                    if(NexusWritingSectionScratch.retained(base,existing,signal::throwIfCanceled))return existing
                    progress("Recovering the exact native Writing section "+(index+1))
                }
                if(adaptiveMethodology!=null&&existing!=null){
                    val replay=checkNotNull(existing.optJSONObject("methodologyAdaptiveEvidence")){
                        "The retained native Methodology revision receipt is missing."
                    }
                    require(replay.getString("schema")==adaptiveReceiptSchema&&
                        replay.getString("selectedCaptureSha256")==(existing.optJSONObject("causalRetakeEvidence")?.getString("baseCaptureSha256")?:existing.getString("capturedSha256")))
                    request.put("methodologyAdaptiveReplay",replay)
                }
                if(sourceProcedureExecution&&existing!=null)request.put("sourceProcedureReplay",checkNotNull(existing.optJSONObject("sourceProcedureExecution")))
                if(sourceProcedureExecution&&existing?.has("sourceProcedurePreparation")==true)
                    request.put("sourceProcedurePreparationReplay",checkNotNull(existing).get("sourceProcedurePreparation"))
                if(request.has("temporalFrontierPolicy")&&existing!=null){
                    request.put("temporalFrontierReplay",checkNotNull(existing.optJSONObject("temporalFrontierSelection")))
                }
                if(request.has("causalRetakePolicy")&&existing!=null){
                    request.put("causalRetakeReplay",checkNotNull(existing.optJSONObject("causalRetakeEvidence")))
                }
                if(request.has("characterStatePolicy"))existing?.optJSONObject("characterStateContext")?.let{request.put("characterStateReplay",it)}
                val fds=ArrayList<android.os.ParcelFileDescriptor>()
                val observed=try{
                    // FD numbers are process-local, never part of the
                    // stable section grant, replay key or retained request.
                    val live=JSONObject(request.toString())
                    live.optJSONArray("earlierSourceRanges")?.let{ranges->
                        val resolver=checkNotNull(rangeSource)
                        for(i in 0 until ranges.length()){
                            signal.throwIfCanceled()
                            val row=ranges.getJSONObject(i);val original=resolver(row.getInt("section"))
                            val span=sectionSpan(original)
                            require(original.getString("literalSha256")==row.getString("sha256")&&span.bytes==row.getLong("sourceBytes"))
                            val fd=android.os.ParcelFileDescriptor.open(span.file,android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                            fds.add(fd);row.put("sourceFd",fd.fd).put("sourceFileOffset",span.offset)
                        }
                    }
                    val wire=live.toString();admit(p.utf8(wire).size.toLong());current()
                    JSONObject(native.request(wire))
                }finally{for(fd in fds)runCatching{fd.close()}}
                require(observed.getString("schema")=="asterion.writing-section/1"&&observed.getString("namespace")==pin.namespace&&
                    observed.getString("revision")==pin.revision&&!observed.getBoolean("qualityAccepted")&&!observed.getBoolean("canonicalWrite"))
                if(mode=="revise-context")require(observed.getInt("revisedContextBytes")>0){
                    "The native Writing result did not use the revised context"
                }
                checkEarlier(observed,earlier,request.optBoolean("retrievalContinuity"))
                if(observed.has("characterStateContext")){
                    require(request.has("characterStatePolicy"))
                    val state=observed.getJSONObject("characterStateContext")
                    require(state.getString("schema")== (when(stateHistoryPolicy){
                        NexusWritingStateFrontier.SCOPED_EVENT_POLICY->"asterion.writing-character-state-context/3"
                        NexusWritingStateFrontier.RELATIONAL_POLICY->"asterion.writing-character-state-context/2"
                        else->"asterion.writing-character-state-context/1"})&&
                        !state.getBoolean("qualityAccepted")&&!state.getBoolean("canonicalWrite"))
                }
                if(existing!=null&&request.has("characterStatePolicy"))require(p.canonical(existing.optJSONObject("characterStateContext"))==p.canonical(observed.optJSONObject("characterStateContext")))
                NexusTextSpecialistRouting.writingReceipt(specialistRoute,observed)
                if(adaptiveMethodology!=null){
                    val revision=observed.getJSONObject("methodologyAdaptiveEvidence")
                    require(revision.getString("schema")==adaptiveReceiptSchema&&
                        revision.getString("selectedCaptureSha256")== (observed.optJSONObject("causalRetakeEvidence")?.getString("baseCaptureSha256")?:observed.getString("capturedSha256"))&&
                        !revision.getBoolean("qualityAccepted")&&!revision.getBoolean("canonicalWrite"))
                    existing?.optJSONObject("methodologyAdaptiveEvidence")?.let{prior->require(p.same(prior,revision)){
                        "The native Methodology attempt sequence did not reproduce."
                    }}
                }
                if(sourceProcedureExecution){
                    val receipt=observed.getJSONObject("sourceProcedureExecution")
                    require(receipt.getString("schema")=="asterion.writing-source-procedure-execution/1"&&
                        !receipt.getBoolean("qualityAccepted")&&!receipt.getBoolean("canonicalWrite"))
                    existing?.optJSONObject("sourceProcedureExecution")?.let{require(p.same(it,receipt))}
                }
                if(request.has("temporalFrontierPolicy")){
                    val receipt=observed.getJSONObject("temporalFrontierSelection")
                    require(receipt.getString("schema")=="asterion.writing-temporal-frontier/"+request.getString("temporalFrontierPolicy").substringAfterLast("/")&&!receipt.getBoolean("qualityAccepted")&&!receipt.getBoolean("canonicalWrite"))
                    existing?.optJSONObject("temporalFrontierSelection")?.let{require(p.same(it,receipt))}
                }
                if(request.has("causalRetakePolicy")){
                    val receipt=observed.getJSONObject("causalRetakeEvidence")
                    require(receipt.getString("schema")=="asterion.writing-causal-retake/"+request.getString("causalRetakePolicy").substringAfterLast("/")&&
                        receipt.getString("selectedCaptureSha256")==observed.getString("capturedSha256")&&
                        !receipt.getBoolean("qualityAccepted")&&!receipt.getBoolean("canonicalWrite"))
                    existing?.optJSONObject("causalRetakeEvidence")?.let{require(p.same(it,receipt))}
                }
                val text=observed.remove("text") as String
                val bytes=p.utf8(text);val digest=observed.getString("literalSha256")
                require(p.digest(text)==digest&&text.isNotBlank())
                admit(bytes.size.toLong())
                observed.put("bytes",bytes.size).put("sectionKey",key).put("owner",pin.sha)
                if(existing!=null){
                    // Auxiliary actual rule evidence can be deferred by a
                    // smaller real grant. If the exact producer operation,
                    // capture and literal are identical, retain the original
                    // immutable observation instead of silently replacing it.
                    val before=existing.optJSONObject("writtenMethodologyEvidence")
                    val after=observed.optJSONObject("writtenMethodologyEvidence")
                    if(before!=null&&after!=null&&(before.optString("state")=="resource-pending"||after.optString("state")=="resource-pending")&&
                        listOf("operationDigest","capturedSha256","literalSha256").all{existing.get(it)==observed.get(it)}&&
                        before.getString("literalSha256")==digest&&after.getString("literalSha256")==digest){
                        observed.put("writtenMethodologyEvidence",before)
                    }
                    NexusWritingSectionScratch.requireReproduction(existing,observed)
                }
                current()
                NexusWritingSectionScratch.store(base,observed,bytes,signal::throwIfCanceled,
                    admit={extent->
                        require(NexusPhoneBudget.spendable(base)>=extent){"Free storage and resume the same plan"}
                    },replacePrivate={file->
                        require(android.system.Os.lstat(file.path).st_nlink.toLong()==1L)
                    },syncDirectory={
                        val fd=android.system.Os.open(base.path,android.system.OsConstants.O_RDONLY,0)
                        try{android.system.Os.fsync(fd)}finally{android.system.Os.close(fd)}
                    })
                if(existing==null){
                    current()
                    NexusPhoneReview.save(grant,observed)
                }
                return existing?:observed
            }
            fun semantic(index:Int,earlier:JSONArray?,resolved:(Int)->JSONObject):JSONArray=JSONArray().apply{
                if(signed!=null||plan.creative==null||index==0)return@apply
                val selected=(listOf(1,index)+(0 until (earlier?.length()?:0)).mapNotNull{val row=checkNotNull(earlier).getJSONObject(it);if(row.has("sourceRange"))null else row.getInt("section")}).distinct().sorted()
                for(section in selected){
                    val source=resolved(section)
                    source.optJSONObject("narrativeObservation")?.let{observation->
                        require(observation.getString("literalSha256")==source.getString("literalSha256")&&
                            !observation.getBoolean("canonicalWrite")&&!observation.getBoolean("independentAcceptance"))
                        put(JSONObject().put("section",section).put("observation",observation))
                    }
                }
            }
            val stateFrontier=NexusWritingStateFrontier(stateHistoryPolicy?:NexusWritingStateFrontier.POLICY){
                vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())}
            fun stateHistory(index:Int,earlier:JSONArray?,resolved:(Int)->JSONObject):JSONArray{
                if(stateHistoryPolicy==null||index<=1)return JSONArray()
                val included=(listOf(1,index)+(0 until (earlier?.length()?:0)).mapNotNull{val row=checkNotNull(earlier).getJSONObject(it);if(row.has("sourceRange"))null else row.getInt("section")}).toSet()
                val roster=MessageDigest.getInstance("SHA-256")
                val pins=linkedMapOf<Int,String>()
                for(number in 1..index){
                    signal.throwIfCanceled();val row=resolved(number)
                    val pin=row.getString("literalSha256")+":"+row.optJSONObject("narrativeObservation")?.let{p.digest(it)}.orEmpty()
                    pins[number]=pin;roster.update(p.utf8("$number:$pin\n"))
                }
                val key=p.digest(JSONObject().put("plan",id).put("section",index+1).put("roster",p.hex(roster.digest()))
                    .put("alreadyIncluded",JSONArray(included.sorted())).apply{
                        if(stateHistoryPolicy!=NexusWritingStateFrontier.POLICY)put("policy",stateHistoryPolicy)
                    })
                val file=AtomicFile(File(base,"$id.$index.$key.character-state-history"))
                val frozen=NexusPhoneReview.load(file)
                val numbers=if(frozen!=null){
                    require(frozen.getString("schema")==stateHistoryPolicy&&frozen.getString("key")==key)
                    val rows=frozen.getJSONArray("sources")
                    (0 until rows.length()).map{i->val row=rows.getJSONObject(i);val section=row.getInt("section")
                        require(section in 1..index&&section !in included&&row.getString("sha256")==resolved(section).getString("literalSha256"));section}
                        .also{require(it==it.distinct().sorted())}
                }else{
                    val free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
                    val grant=minOf(max/8,free/24).coerceAtLeast(0L)
                    stateFrontier.select(index,resolved,included,grant,pins).also{chosen->
                        current();NexusPhoneReview.save(file,JSONObject().put("schema",stateHistoryPolicy).put("key",key)
                            .put("sources",JSONArray(chosen.map{JSONObject().put("section",it).put("sha256",resolved(it).getString("literalSha256"))})))
                    }
                }
                val history=JSONArray()
                for(number in numbers){
                    signal.throwIfCanceled();val row=resolved(number);val text=literal(row)
                    val observation=checkNotNull(row.optJSONObject("narrativeObservation"))
                    require(observation.getString("literalSha256")==row.getString("literalSha256")&&
                        !observation.getBoolean("canonicalWrite")&&!observation.getBoolean("independentAcceptance"))
                    history.put(JSONObject().put("section",number).put("literal",text).put("observation",observation))
                }
                return history
            }
            if(previous!=null)previous.rows.forEach{original.put(it)}
            else for(i in 0..plan.directions.size){
                progress("Writing section "+(i+1)+" of "+(plan.directions.size+1))
                val row=if(i==0)render("open",0,null,null,null,null)
                else {
                    val preceding=literal(original.getJSONObject(i-1))
                    val resolved:(Int)->JSONObject={original.getJSONObject(it-1)}
                    val memory=earlier(i,plan.directions[i-1],preceding,resolved,learnedRecall)
                    render("continue",i,plan.directions[i-1],literal(original.getJSONObject(0)),preceding,null,
                        earlier=memory,semantic=semantic(i,memory,resolved),stateHistory=stateHistory(i,memory,resolved),rangeSource=resolved)
                }
                original.put(row)
            }
            plan.section?.let{section->
                progress("Revising section $section and checking the untouched passages")
                val draft=original.getJSONObject(section-1)
                val revision=render("revise",section-1,plan.correction,null,null,literal(draft))
                require(revision.getString("literalSha256")!=draft.getString("literalSha256")){"Writing returned the unchanged section. The draft is preserved."}
                receipt.put("revisedSection",section).put("revisionResult",revision)
                plan.through?.let{last->
                    val changes=JSONArray()
                    val effective=mutableMapOf(section to revision)
                    var previous=revision
                    // An independent observation must name the exact signed
                    // producer; a previous Writer's performance does not
                    // grant authority to a newly acquired revision.
                    val discrimination=NexusWritingImpact.discrimination(
                        NexusSelfTraining.status(c,"E07")?.optJSONObject("neutralWriterObservation"),pin.revision)
                    val opening=if(section==1)revision else original.getJSONObject(0)
                    for(number in section+1..last){
                        progress("Rechecking continuity in section $number of ${original.length()}")
                        val before=original.getJSONObject(number-1)
                        val direction=NexusWritingConsequences.direction(plan.correction,plan.directions[number-2])
                        // Compare the actual old and revised premises against
                        // the identical downstream statement via E07's acquired
                        // entailment head. If its context is too small or it
                        // cannot establish a relationship, retain exact bytes.
                        val impact=if(plan.creative==null)null else {
                            fun predict(premise:String,preceding:String):NexusWritingImpact.Prediction?{
                                current()
                                return try{
                                    val q=JSONObject().put("method","nativeRoutedEntailment").put("expected",pin.revision)
                                        .put("case",JSONObject().put("brief",premise).put("argument",preceding).put("statement",literal(before)))
                                    NexusWritingImpact.Prediction.fromNative(JSONObject(native.request(q.toString())),pin.revision)
                                }catch(e:Exception){signal.throwIfCanceled();if(e.message.orEmpty().contains("E_CAPACITY")||e.message.orEmpty().contains("E_BUDGET"))null else throw e}
                            }
                            NexusWritingImpact.evidence(predict(literal(draft),literal(original.getJSONObject(number-2))),predict(literal(revision),literal(previous)),discrimination)
                        }
                        val candidate=if(impact==null||impact.optBoolean("draftEligible")){
                            val preceding=literal(previous)
                            val resolved:(Int)->JSONObject={effective[it]?:original.getJSONObject(it-1)}
                            val memory=earlier(number-1,direction,preceding,resolved,learnedRecall)
                            render("revise-context",number-1,direction,literal(opening),preceding,
                                literal(before),literal(revision),earlier=memory,semantic=semantic(number-1,memory,resolved),
                                stateHistory=if(stateHistoryPolicy!=null&&stateHistoryPolicy!=NexusWritingStateFrontier.POLICY)stateHistory(number-1,memory,resolved)else null,rangeSource=resolved)
                        }else null
                        // The explicit structured qualification route keeps
                        // its existing carried-consequence execution. A
                        // model-only prose proposal is retained as a private
                        // draft and cannot replace the original section.
                        val changed=if(impact==null)checkNotNull(candidate)else before
                        effective[number]=changed
                        changes.put(JSONObject().put("section",number).put("result",changed)
                            .put("originalSha256",before.getString("literalSha256"))
                            .put("changeSha256",revision.getString("literalSha256"))
                            .put("priorEffectiveSha256",previous.getString("literalSha256"))
                            .apply{if(impact!=null){put("impact",impact);if(candidate!=null)put("pendingDraft",candidate)}})
                        previous=changed
                    }
                    receipt.put("propagatedSections",changes)
                }
            }
        }
        signed?.readback?.invoke(null)
        current()
        receipt.put("sections",original)
        val effective=effectiveSections(receipt)
        val unresolved=receipt.optJSONArray("propagatedSections")?.let{rows->(0 until rows.length()).count{rows.getJSONObject(it).optJSONObject("impact")?.optString("decision")=="unresolved"}}?:0
        if(plan.creative!=null&&plan.through!=null)receipt.put("unresolvedContinuity",unresolved)
        // Actual native-selected wording is retained even when a supported
        // repair could not fit. Do not equate complete document coverage
        // with independently coherent narrative or an unobserved zero.
        val scoped=effective.mapNotNull{row->row.optJSONObject("causalRetakeEvidence")?.takeIf{
            it.optString("schema")=="asterion.writing-causal-retake/5"}}
        if(scoped.isNotEmpty()){
            val observed=scoped.mapNotNull{if(it.isNull("remainingExplicitScopedContradictions"))null else it.optInt("remainingExplicitScopedContradictions").takeIf{n->n>=0}}
            receipt.put("remainingObservedScopedContradictions",observed.sum())
                .put("scopedContinuityMeasuredSections",observed.size)
                .put("scopedContinuityUnmeasuredSections",scoped.size-observed.size)
        }
        val complete=effective.all{it.getBoolean("complete")}&&plan.outline.all{it.complete}&&unresolved==0
        receipt.put("complete",complete)
        val message=savedMessage(receipt)
        val assemblyKey=NexusWritingRetainedCapture.basis(receipt)
        val assembly=assemblyFile(assemblyKey)
        val prior=NexusPhoneReview.load(assembly)
        if(prior!=null){
            require(prior.getString("schema")==NexusWritingRetainedCapture.ASSEMBLY&&prior.getString("basis")==assemblyKey&&
                p.sha.matches(prior.getString("sha256")))
            current()
            val verified=p.copy(receipt).put("literalSha256",prior.getString("sha256"))
            if(NexusIntegratedResults.recoverWritingCapture(c,pin,verified,prior.getLong("bytes"),signal)){
                NexusWritingAssemblyJournal.retire(base,assemblyKey)
                saved(verified)
                return@exclusive message
            }
        }
        val assembled=NexusWritingAssemblyJournal(base,assemblyKey,effective,max,signal,::current,prior).use{journal->
            journal.assemble{section,from,copy->
                sectionSpan(section).open{input->
                    input.seek(Math.addExact(input.filePointer,from));copy(input)
                }
            }
        }
        val outputSha=assembled.sha;val extent=assembled.bytes
        if(prior!=null)require(prior.getString("sha256")==outputSha&&prior.getLong("bytes")==extent){
            "The exact ordered document differs from its signed capture"
        }
        receipt.put("literalSha256",outputSha)
        current()
        if(prior==null)NexusPhoneReview.save(assembly,JSONObject().put("schema",NexusWritingRetainedCapture.ASSEMBLY)
            .put("basis",assemblyKey).put("sha256",outputSha).put("bytes",extent))
        NexusIntegratedResults.retainWriting(c,pin,assembled.file,receipt,signal)
        NexusWritingAssemblyJournal.retire(base,assemblyKey)
        saved(receipt)
        message
    }
}

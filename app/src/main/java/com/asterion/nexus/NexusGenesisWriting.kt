package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Host-side selection and ordinal checks for the in-app E07 composer only.
 * Never reinterpret the existing single-study cadence or skip native checks. */
internal object NexusGenesisWriting {
    const val STEPS=28
    const val SLICE=4
    private val p=NexusCorpusProtocol
    private val roles=listOf("discourse-plan","discourse-revision","language-realization","document-revision",
        "semantic-repair","duplex-semantic-parser","semantic-entailment")
    val focuses=listOf("planning","revision","language-realization","duplex-semantic-parser","semantic-entailment")
    private val stages=roles.indices.map{"stage-"+it}
    private val studies=listOf("language","narrative","continuity","revision")
    private val rootsByStage=listOf(listOf(1),listOf(1),listOf(0,1),listOf(1,3),
        listOf(1,2,3),listOf(0,1),listOf(1,2))
    private fun JSONArray.texts()=(0 until length()).map{get(it) as String}
    private fun keys(q:JSONObject)=q.keys().asSequence().toSet()
    private fun source(q:JSONObject)=q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
    fun approval(q:JSONObject)=NexusGenesisInput.hash(source(q).getString("approvalBinding"))

    fun terminal(request:JSONObject):Int{
        val samples=request.getJSONArray("samples")
        require(samples.length()>0&&samples.length()%roles.size==0)
        val records=samples.length()/roles.size
        val expected=NexusWritingIntake.courseSteps(records)
        require(p.integer(request.getJSONObject("proposal").getJSONObject("acquisition"),"steps",1,10_000_000).toInt()==expected)
        return expected
    }
    fun admit(request:JSONObject,stored:Boolean):String {
        val id=request.getString("job")
        val uuid=UUID.fromString(id)
        require(uuid.toString()==id&&uuid.version()==4&&uuid.variant()==2)
        require(keys(request)==setOf("schema","profile","job","authority","proposal","samples"))
        require(request.get("profile")=="E07"&&request.get("schema")==
            (if(stored)NexusCreatorSpans.SCHEMA else "asterion.initial-native-acquisition/1"))
        val auth=request.getJSONObject("authority")
        NexusLearningExperiment.validate(auth)
        NexusMatrixDeviceCheck.validatePlan(request)
        require(keys(auth)==setOf("partition","learningAllowed","sealedTruth","originals")+
            (if(stored||auth.has("maximumStorageBytes"))setOf("maximumStorageBytes")else emptySet())+
            (if(auth.has("maximumSliceWork"))setOf("maximumSliceWork")else emptySet())+
            (if(auth.has("optimizerInvestigation"))setOf("optimizerInvestigation")else emptySet())+
            (if(auth.has(NexusMatrixDeviceCheck.FIELD))setOf(NexusMatrixDeviceCheck.FIELD)else emptySet())+
            (if(auth.has(NexusTrainingAcceleration.FIELD))setOf(NexusTrainingAcceleration.FIELD)else emptySet())+
            (if(auth.has("adapterFocus"))setOf("adapterFocus")else emptySet())+
            (if(auth.has("refinementFocus"))setOf("refinementFocus")else emptySet())+
            (if(NexusTextFoundationEnrollment.validate(request))setOf("textFoundationTransfer")else emptySet()))
        if(auth.has("adapterFocus"))require(auth.getString("adapterFocus") in setOf("adapter-only/1","new-components-only/1")&&!auth.has("refinementFocus"))
        if(auth.has("refinementFocus"))require(auth.getString("refinementFocus") in focuses)
        require(auth.get("partition")=="construction"&&auth.get("learningAllowed")==true&&auth.get("sealedTruth")==false)
        if(stored)NexusCreatorSpans.maximum(request)else NexusCreatorSpans.approvedMaximum(request)
        val proposal=request.getJSONObject("proposal")
        val arch=proposal.getJSONObject("architecture")
        val source=source(request)
        require(arch.get("profile")=="E07"&&source.get("author")=="asterion-developed"&&
            source.get("purpose")=="initial-owned-acquisition")
        val binding=approval(request)
        // The composer derives the exact job from the first 128 bits of
        // consent, retaining UUIDv4 version and variant bits only.
        val exact=id.replace("-","")
        require(exact.indices.all { i -> when(i) {
            12 -> true
            16 -> (exact[i].digitToInt(16) and 3)==(binding[i].digitToInt(16) and 3)
            else -> exact[i]==binding[i]
        } })
        source.getJSONObject("ownedArchitecture")
        source.getJSONObject("parameterNames")
        val initial=source.getJSONObject("ownedAssets").getJSONObject("initialWriting")
        require(initial.getJSONArray("declaredBoundaries").texts().single().isNotBlank())
        val content=initial.getJSONObject("studies")
        require(keys(content)==studies.toSet())
        val boundaries=initial.getJSONArray("declaredBoundaries").getString(0)
        val derived=source.optJSONObject("libraryDerivedWriting")
        if(NexusWritingNarrativeLesson.maskedBoundary(boundaries))
            require(NexusWritingNarrativeLesson.boundary(derived?.getString("schema"))?.let{boundaries.startsWith(it)}==true)
        derived?.let{proof->
            val expected=NexusWritingLibraryTeacher.verify(proof)
            require(studies.map{content.getString(it)}==expected&&boundaries.endsWith(p.digest(proof)))
            require(NexusWritingNarrativeLesson.masked(proof.getString("schema"))==NexusWritingNarrativeLesson.maskedBoundary(boundaries))
        }
        val originals=auth.getJSONArray("originals").texts()
        require(originals.toSet().size==4&&originals==studies.map{p.digest(content.get(it) as String)})
        val recipe=proposal.getJSONObject("acquisition")
        val terminal=terminal(request)
        p.integer(recipe,"checkpoint_every",SLICE.toLong(),SLICE.toLong())
        val schedule=recipe.getJSONArray("stages")
        val components=source.getJSONArray("acquisitionComponents")
        require(schedule.length()==roles.size&&components.length()==roles.size)
        val sparse=NexusTextSpecialistSchedule.derive(request,roles,terminal)
        val exactWeights=NexusTextSpecialistSchedule.weights(request)
        require(exactWeights==List(roles.size){1}||sparse!=null&&exactWeights==sparse.weights)
        for((i,role)in roles.withIndex()){
            val stage=schedule.getJSONObject(i)
            require(stage.get("corpus")==role&&stage.get("entry")==role&&components.getJSONObject(i).get("component")==role)
            p.integer(stage,"weight",exactWeights[i].toLong(),exactWeights[i].toLong())
        }
        val rows=request.getJSONArray("samples")
        val records=rows.length()/roles.size
        require(records>0&&rows.length()==records*roles.size)
        if(records>4)require(exactWeights==List(roles.size){1}){"Every extended course must visit all records of every role."}
        for(i in 0 until rows.length()){
            val sample=rows.getJSONObject(i)
            val stage=sample.getString("stage")
            val roots=sample.getJSONArray("evidence").texts()
            val ordinal=i/records
            require(stage==stages[ordinal]&&roots==rootsByStage[ordinal].map{originals[it]}.sorted())
            if(stored){
                require(!sample.has("fields"))
                NexusGenesisInput.hash(sample.getString("sampleSha256"))
            }else{
                val fields=sample.getJSONObject("fields")
                if(ordinal==5&&NexusWritingNarrativeLesson.masked(derived?.getString("schema"))){
                    val literal=content.getString("language").split('\n')[(i%records)*2+1]
                    val expected=p.utf8(NexusWritingNarrativeLesson.parserPrefix(literal)).map{(it.toInt() and 255)+8}
                    val values=fields.getJSONObject("targets").getJSONArray("values")
                    require(values.length()>=256&&(0 until values.length()).all{j->values.getInt(j)==(expected.getOrNull(j)?:-100)})
                }
            }
        }
        return id
    }

    /** Re-selecting the same name is insufficient. Verify exact authority,
     * topology, signed public limits, sample order and every byte identity.
     * No sample files are recreated to repair a mismatched checkpoint. */
    fun same(stored:JSONObject,reviewed:JSONObject,check:()->Unit={}){
        require(admit(stored,true)==admit(reviewed,false))
        val bounded=p.copy(reviewed.getJSONObject("authority")).put("maximumStorageBytes",NexusCreatorSpans.approvedMaximum(reviewed))
        require(p.same(bounded,stored.getJSONObject("authority"))&&
            p.same(reviewed.getJSONObject("proposal"),stored.getJSONObject("proposal")))
        val rows=reviewed.getJSONArray("samples")
        val selected=stored.getJSONArray("samples")
        require(rows.length()==selected.length())
        for(i in 0 until rows.length()){
            val original=rows.getJSONObject(i)
            val pin=selected.getJSONObject(i)
            val data=NexusSymbolicRequest.sample(reviewed,original,check=check)
            require(pin.get("stage")==original.get("stage")&&
                p.canonical(pin.getJSONArray("evidence"))==p.canonical(original.getJSONArray("evidence"))&&
                pin.getLong("sampleBytes")==data.bytes.toLong()&&pin.get("sampleSha256")==data.sha)
        }
    }

    /** Equal weights, seven distinct ordered programs. Bind the latest
     * reported observation to its stage-local cursor, not the global step. */
    internal fun cursors(step:Int,terminal:Int=STEPS):List<Int>{
        require(step in SLICE..terminal&&step%SLICE==0)
        return roles.indices.map{(step+roles.lastIndex-it)/roles.size}
    }
    fun checkpoint(q:JSONObject,row:JSONObject,step:Int,requestSha:String,signer:String,prior:String?,
                   matrices:NexusMatrixDeviceCheck.Ledger=NexusMatrixDeviceCheck.Ledger()){
        val terminal=terminal(q)
        require(step in SLICE..terminal&&step%SLICE==0)
        val schedule=q.getJSONObject("proposal").optJSONObject("acquisition")?.let{
            NexusTextSpecialistSchedule.cursor(NexusTextSpecialistSchedule.weights(q),step)
        }
        val counts=schedule?.counts?:cursors(step,terminal)
        require(row.get("schema")=="asterion.initial-native-progress/2"&&row.get("storage")=="native-spans"&&
            row.get("phase")=="private-component-acquisition"&&row.get("profile")=="E07"&&row.get("job")==q.get("job")&&
            row.getLong("maximumStorageBytes")==NexusCreatorSpans.maximum(q)&&row.get("acquisitionPerformed")==true&&
            row.get("complete")== (step==terminal)&&row.get("signerSha256")==signer&&row.get("requestSha256")==requestSha&&
            row.get("sourceRevision")==requestSha&&row.get("previousSha256")== (prior?:JSONObject.NULL))
        for(field in listOf("qualityVerified","packageCreated","accepted","canonicalWrite","sealedTruthConsumed"))
            require(row.get(field)==false)
        NexusTextFoundationEnrollment.verify(q,row)
        matrices.observe(q,row)
        val checkpoint=row.getJSONObject("checkpoint")
        val cursors=checkpoint.getJSONObject("cursors")
        val last=row.getJSONObject("last")
        p.integer(last,"step",step.toLong(),step.toLong())
        p.integer(checkpoint,"step",step.toLong(),step.toLong())
        require(checkpoint.get("sourceRevision")==requestSha&&keys(cursors)==stages.toSet())
        for(i in stages.indices)p.integer(cursors,stages[i],counts[i].toLong(),counts[i].toLong())
        val index=schedule?.index?:(step-1)%roles.size
        val samples=q.getJSONArray("samples")
        val stageRows=(0 until samples.length()).map{samples.getJSONObject(it)}.filter{it.get("stage")==stages[index]}
        require(stageRows.isNotEmpty())
        val ordinal=(counts[index]-1)%stageRows.size
        p.integer(last,"sample",ordinal.toLong(),ordinal.toLong())
        require(last.get("stage")==stages[index]&&last.getDouble("loss").isFinite()&&last.getDouble("gradientNorm").isFinite()&&
            p.canonical(last.getJSONArray("evidence"))==p.canonical(stageRows[ordinal].getJSONArray("evidence")))
        val names=keys(q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("parameters"))
        val moved=row.getJSONArray("movedParameters").texts()
        val tensor=row.getJSONObject("tensorSha256")
        require(names.isNotEmpty()&&keys(checkpoint.getJSONObject("parameters"))==names&&keys(tensor)==names&&
            names.all{p.sha.matches(tensor.getString(it))}&&moved.all{it in names}&&
            row.getJSONArray("changedParameters").texts().all{it in names}&&row.get("gradientMovement")==moved.isNotEmpty())
        NexusTextSpecialistSchedule.derive(q,roles,terminal)?.let{
            NexusTextSpecialistSchedule.verifyReadback(it,row,index,step==terminal)
        }
    }
}

package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Exact foreground routes only. Writing and the historical single-component
 * study keep their own schedules and verification. No document can select
 * the cadence, substitute an objective, or reinterpret an earlier journal. */
internal object NexusFullAcquisition {
    private val p = NexusCorpusProtocol
    data class Route(val profile: String, val steps: Int, val slice: Int, val roles: List<String>)
    private fun route(id: String, steps: Int, slice: Int, vararg roles: String) = Route(id, steps, slice, roles.toList())
    private val routes = listOf(
        route("E01",12,1,"codec","image-flow","analytic-drawing","native-conditioning","edit-localization"),
        route("E02",12,1,"codec","realistic-image-flow","native-conditioning","radiometric-construction",
            "radiometric-inverse","edit-localization"),
        route("E03",16,4,"geometry","reference-reconstruction","native-surface","solid-depth-construction",
            "reference-correspondence","native-conditioning","surface-codec","surface-flow"),
        route("E04",16,4,"temporal-codec","temporal-flow","native-conditioning","spatial-motion","spatial-construction",
            "artwork-correspondence","edit-localization"),
        route("E05",16,4,"sound-structure","long-form-sound","audio-codec","audio-flow","audio-continuation","native-conditioning"),
        route("E06",16,4,"phonology","singing-score","singing-alignment","vocal-identity-construction",
            "speech-transcription","acoustic-alignment","performance","waveform-codec","waveform-flow"),
        route("E08",16,4,"perception","native-observation","native-conditioning","observation-correction"),
        route("E09",16,4,*NexusCreatorIntake.roles.toTypedArray())
    ).associateBy { it.profile }
    fun route(profile: String): Route? = routes[profile]
    fun terminal(request:JSONObject,route:Route):Int=if(route.profile=="E06")NexusVoiceSupervisedCorrection.selected(request)?.steps?:route.steps else route.steps
    /** Old signed four-step DETAIL journals remain readable. Fresh DETAIL
     * courses use one-step durable checkpoints; the total and stage weights
     * are unchanged. Only the exact owned graph admits the new cadence. */
    fun cadence(request:JSONObject,route:Route):Int{
        val proposal=request.getJSONObject("proposal")
        val plan=proposal.getJSONObject("acquisition")
        val slice=p.integer(plan,"checkpoint_every",1,route.slice.toLong()).toInt()
        val detail=route.profile=="E09"&&proposal.getJSONObject("architecture").getJSONObject("source")
            .optJSONObject("creatorProfile")?.optString("id") in NexusCreatorIntake.Graph.entries.filter{it.detailObservation}.map{it.id}
        require(slice==route.slice||detail&&slice==1){"Incompatible exact signed checkpoint cadence"}
        return slice
    }
    private fun keys(obj: JSONObject) = obj.keys().asSequence().toSet()
    private fun JSONArray.texts() = (0 until length()).map { get(it) as String }
    private fun hash(id: String) = id.also { require(p.sha.matches(id) && id.any { c -> c != '0' }) }
    private fun digest(raw: ByteArray) = p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    private fun integer(obj: JSONObject, field: String, n: Int) = p.integer(obj, field, n.toLong(), n.toLong())

    internal fun sampleCounts(request:JSONObject,route:Route):List<Int>{
        if(route.profile=="E08")return List(route.roles.size){
            request.getJSONObject("authority").getJSONArray("originals").length().also{require(it in 1..4)}}
        if(route.profile=="E09"){
            val raw=request.getJSONObject("proposal").getJSONObject("architecture").optJSONObject("source")
                ?.optJSONObject("ownedAssets")?.optJSONObject("initialCreator")?.optJSONObject("lessons")?.optString("native-construction")
            if(!raw.isNullOrBlank()){
                val lesson=NexusCreatorApproval.document(raw)
                if(lesson.getString("schema")==NexusCreatorFullPair.BUNDLE){
                    val count=lesson.getJSONArray("pairs").length()
                    require(count==NexusCreatorFullPair.profiles.size)
                    return listOf(count)+List(route.roles.size-1){1}
                }
            }
        }
        return List(route.roles.size){1}
    }

    fun admit(request: JSONObject, route: Route, job: String, stored: Boolean, binding: String? = null) {
        require(routes[route.profile] == route && request.get("job") == job && request.get("profile") == route.profile)
        val uuid = UUID.fromString(job)
        require(uuid.toString() == job && uuid.version() == 4 && uuid.variant() == 2)
        require(keys(request) == setOf("schema","job","profile","proposal","authority","samples") &&
            request.get("schema") == if (stored) NexusCreatorSpans.SCHEMA else "asterion.initial-native-acquisition/1")
        val auth = request.getJSONObject("authority")
        val fields=mutableSetOf("partition","learningAllowed","sealedTruth","originals")
        if(stored||auth.has("maximumStorageBytes"))fields.add("maximumStorageBytes")
        NexusLearningExperiment.validate(auth)
        NexusMatrixDeviceCheck.validatePlan(request)
        if(auth.has(NexusMatrixDeviceCheck.FIELD))fields.add(NexusMatrixDeviceCheck.FIELD)
        if(auth.has(NexusTrainingAcceleration.FIELD)){
            fields.add(NexusTrainingAcceleration.FIELD)
            require(request.getJSONObject("proposal").getJSONObject("acquisition").getString("device")=="native")
        }
        if(auth.has("maximumSliceWork"))fields.add("maximumSliceWork")
        if(auth.has("optimizerInvestigation"))fields.add("optimizerInvestigation")
        if(auth.has("adapterFocus")){
            require(auth.getString("adapterFocus") in setOf("adapter-only/1","new-components-only/1")&&!auth.has("refinementFocus"))
            fields.add("adapterFocus")
        }
        if(auth.has("refinementFocus")){
            require(auth.getString("refinementFocus") in route.roles)
            fields.add("refinementFocus")
        }
        if(NexusTextFoundationEnrollment.validate(request))fields.add("textFoundationTransfer")
        require(keys(auth)==fields)
        require(auth.get("partition") == "construction" && auth.get("sealedTruth") == false && auth.get("learningAllowed") == true)
        if (stored) NexusCreatorSpans.maximum(request) else NexusCreatorSpans.approvedMaximum(request)
        val originals = auth.getJSONArray("originals").texts()
        require(originals.size in 1..16 && originals.distinct() == originals)
        originals.forEach { hash(it) }
        val proposal = request.getJSONObject("proposal")
        val architecture = proposal.getJSONObject("architecture")
        val source = architecture.getJSONObject("source")
        val selected = hash(source.get("approvalBinding") as String)
        require(binding == null || selected == binding)
        val exact = job.replace("-","")
        require(exact.indices.all { i -> when(i) {
            12 -> true
            16 -> (exact[i].digitToInt(16) and 3) == (selected[i].digitToInt(16) and 3)
            else -> exact[i] == selected[i]
        } })
        require(architecture.get("profile") == route.profile && source.get("author") == "asterion-developed" &&
            source.get("purpose") == "initial-owned-acquisition" &&
            source.getJSONObject("ownedArchitecture").get("profile") == route.profile)
        if (route.profile == "E01" || route.profile == "E02") {
            val visual = source.getJSONObject("imageProfile")
            require(visual.get("originalProjection") == "asterion.initial-image-originals/1" &&
                visual.get("flowProjection") == NexusVisualIntake.FLOW &&
                p.digest(source.getJSONObject("ownedAssets").get("initialImageSupervision") as String) in originals)
        }
        val plan = proposal.getJSONObject("acquisition")
        val terminal=terminal(request,route)
        integer(plan,"steps",terminal)
        cadence(request,route)
        val stages = plan.getJSONArray("stages")
        val components = source.getJSONArray("acquisitionComponents")
        val samples = request.getJSONArray("samples")
        val counts=sampleCounts(request,route)
        require(stages.length()==route.roles.size&&components.length()==stages.length()&&samples.length()==counts.sum())
        val creator = if (route.profile == "E09") {
            val owned = source.getJSONObject("ownedAssets")
            require(originals.size == 13 && owned.getJSONObject("tokenizer").getJSONArray("merges").length() == 0)
            owned.getJSONObject("initialCreator").getJSONObject("lessons").also {
                require(keys(it) == route.roles.toSet())
            }
        } else null
        val blueprint=creator?.let{it.getString("native-construction")}
            ?.let{NexusCreatorApproval.document(it).getString("schema") in setOf("asterion.creator-full-construction-lesson/2",NexusCreatorScopedFeedback.LESSON,NexusCreatorFullPair.BUNDLE)}==true
        val growthFocus=if(route.profile=="E09"&&auth.optString("adapterFocus") in setOf("adapter-only/1","new-components-only/1")){
            source.optJSONObject("nativeEvolution")?.optJSONObject("plan")?.optJSONArray("components")?.let{rows->
                (0 until rows.length()).map{rows.getJSONObject(it).getString("graph")}.distinct().singleOrNull()
            }?.takeIf{it in route.roles}
        }else null
        val focus=auth.optString("refinementFocus").takeIf{route.profile=="E09"&&it in route.roles}?:growthFocus
        val sparse=NexusTextSpecialistSchedule.derive(request,route.roles,route.steps)
        val standard=route.roles.mapIndexed{i,_->if(blueprint&&i==0)route.steps-(route.roles.size-1) else 1}
        val exactWeights=(0 until stages.length()).map{stages.getJSONObject(it).getInt("weight")}
        val voiceCorrection=if(route.profile=="E06")NexusVoiceSupervisedCorrection.selected(request)else null
        if(voiceCorrection!=null)require(exactWeights==voiceCorrection.weights)
        else require(exactWeights==standard||focus!=null&&exactWeights==NexusCreatorLearningPriority.weights(route.roles,route.steps,focus)||sparse!=null&&exactWeights==sparse.weights)
        val observed = mutableSetOf<String>()
        for ((i, role) in route.roles.withIndex()) {
            val stage = stages.getJSONObject(i)
            require(stage.get("entry")==role&&stage.get("corpus")==role&&components.getJSONObject(i).get("component")==role)
            integer(stage,"weight",exactWeights[i])
            for(j in 0 until counts[i]){
            val row=samples.getJSONObject(counts.take(i).sum()+j)
            require(row.get("stage")=="stage-$i")
            val evidence=row.getJSONArray("evidence").texts()
            if(route.profile=="E08")require(evidence==listOf(originals[j]))
            require(evidence.isNotEmpty() && evidence == evidence.distinct() && originals.containsAll(evidence))
            if (creator != null) {
                val lesson = creator.get(role) as String
                require(evidence.size == (if (i in 2..6) 2 else 1) &&
                    evidence[if (i == 6) 1 else 0] == p.digest(lesson))
                val original = NexusCreatorApproval.document(lesson)
                val fullPair=role=="native-construction"&&(original.getString("schema") in setOf("asterion.creator-full-construction-lesson/1","asterion.creator-full-construction-lesson/2",NexusCreatorScopedFeedback.LESSON,NexusCreatorFullPair.BUNDLE))
                require(original.get("role") == role && (fullPair||original.get("schema") == "asterion.creator-lesson/1"))
                if(fullPair&&!stored){
                    val fields=row.getJSONObject("fields")
                    if(original.getString("schema")==NexusCreatorFullPair.BUNDLE)
                        require(keys(fields)==setOf("constructorOrdinal")&&fields.getInt("constructorOrdinal")==j)
                    else require(fields.length()==0)
                }
                when (i) {
                    in 2..4 -> require(original.getJSONObject("source").get("sha256") == evidence.last())
                    5 -> require(p.digest(original.get("source") as String) == evidence.last())
                    6 -> require(p.digest(original.get("brief") as String) == evidence.first())
                }
                if (!stored) {
                    require(keys(row) == setOf("stage","evidence","fields") +
                        if (i == 6) setOf("creatorText") else emptySet())
                    if (i == 6) require(row.get("creatorText") == original.get("brief") &&
                        keys(row.getJSONObject("fields")) == setOf("tokens","targets"))
                }
            }
            observed.addAll(evidence)
            if (stored) {
                require(keys(row) == setOf("stage","evidence","sampleBytes","sampleSha256"))
                hash(row.getString("sampleSha256"))
                p.integer(row,"sampleBytes",1,NexusJournalWire.SAMPLE.toLong())
            } else if (route.profile == "E06" && (i == 4 || i == 5 || i == 7)) {
                voiceObservation(row, evidence, i == 7)
            } else {
                require(!row.has("voice"))
                if (route.profile == "E06") require(keys(row) == setOf("stage","evidence","fields"))
                row.getJSONObject("fields")
            }
            }
        }
        require(observed == originals.toSet())
    }

    /** The measured Voice ports are projected by Files, never provided
     * as caller-authored tensors. Bind raw WAVE first and annotation second. */
    internal fun voiceObservation(row: JSONObject, evidence: List<String>, codec: Boolean) {
        require(keys(row) == setOf("stage", "evidence", "voice") && evidence.size == if (codec) 1 else 2)
        val observation = row.getJSONObject("voice")
        require(keys(observation) == if (codec) setOf("waveHex") else setOf("waveHex", "annotationUtf8"))
        val wave = observation.get("waveHex")
        require(wave is String && wave.length in 2..(1 shl 20) && wave.length % 2 == 0 &&
            wave.all { it in "0123456789abcdef" })
        val raw = ByteArray(wave.length / 2) { i ->
            ((wave[i * 2].digitToInt(16) shl 4) or wave[i * 2 + 1].digitToInt(16)).toByte()
        }
        require(digest(raw) == evidence[0])
        if (!codec) {
            val label = observation.get("annotationUtf8")
            require(label is String && p.utf8(label).size in 1..65536 && p.digest(label) == evidence[1])
        }
    }

    /** Rebuild the exact signed manifest without creating a missing sample or
     * replacing a changed one on resume. Never copy a graph via JSONObject.toString:
     * that loses integral floats from operator attributes. */
    fun manifest(reviewed: JSONObject,check:()->Unit={}): ByteArray {
        val refs = JSONArray()
        val rows = reviewed.getJSONArray("samples")
        val maximum = NexusCreatorSpans.approvedMaximum(reviewed)
        var remaining = maximum
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val pin=NexusSymbolicRequest.sample(reviewed,row,remaining,check=check)
            remaining-=pin.bytes
            refs.put(JSONObject().put("stage",row.get("stage")).put("evidence",row.getJSONArray("evidence"))
                .put("sampleSha256",pin.sha).put("sampleBytes",pin.bytes))
        }
        return NexusSymbolicRequest.encode(JSONObject().put("schema",NexusCreatorSpans.SCHEMA)
            .put("profile",reviewed.get("profile")).put("job",reviewed.get("job"))
            .put("authority",p.copy(reviewed.getJSONObject("authority")).put("maximumStorageBytes",maximum))
            .put("proposal",reviewed.getJSONObject("proposal")).put("samples",refs))
    }

    /** Every port has one ordered observation. A global optimizer step or a
     * graph-node traversal counter cannot substitute for its local ordinal. */
    internal data class Schedule(val index:Int,val counts:List<Int>)
    internal fun schedule(weights:List<Int>,step:Int):Schedule{
        require(weights.isNotEmpty()&&weights.all{it>0}&&step>0)
        val total=weights.fold(0,Math::addExact)
        val position=(step-1)%total
        var start=0
        var selected=-1
        val counts=weights.mapIndexed{i,weight->
            if(position in start until start+weight)selected=i
            val consumed=(step/total)*weight+(step%total-start).coerceIn(0,weight)
            start+=weight
            consumed
        }
        check(selected>=0);return Schedule(selected,counts)
    }

    fun checkpoint(route: Route, request: JSONObject, row: JSONObject, step: Int,
                   requestSha: String, signer: String, previous: String?,
                   matrices: NexusMatrixDeviceCheck.Ledger = NexusMatrixDeviceCheck.Ledger()) {
        val slice=if(request.getJSONObject("proposal").has("acquisition"))cadence(request,route) else route.slice
        val terminal=terminal(request,route)
        require(step in slice..terminal && step % slice == 0)
        require(row.get("schema") == "asterion.initial-native-progress/2" && row.get("storage") == "native-spans" &&
            row.get("phase") == "private-component-acquisition" && row.get("job") == request.get("job") &&
            row.get("profile") == route.profile && row.get("signerSha256") == signer &&
            row.get("requestSha256") == requestSha && row.get("sourceRevision") == requestSha &&
            row.get("previousSha256") == (previous ?: JSONObject.NULL) && row.get("complete") == (step == terminal) &&
            row.get("acquisitionPerformed") == true)
        val maximum = NexusCreatorSpans.maximum(request)
        p.integer(row,"maximumStorageBytes",maximum,maximum)
        for (flag in listOf("qualityVerified","packageCreated","accepted","canonicalWrite","sealedTruthConsumed"))
            require(row.get(flag) == false)
        val acousticParent=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").optJSONObject("acousticInitialization")
        if(acousticParent!=null){
            require(route.profile=="E06")
            val inherited=row.getJSONObject("refinementBase")
            require(inherited.getString("requestSha256")==acousticParent.getString("requestSha256")&&
                inherited.getString("checkpointSha256")==acousticParent.getString("checkpointSha256")&&
                inherited.getJSONObject("capacityMigration").getString("schema")=="asterion.e06-acoustic-bootstrap-transfer/1"){
                "The actual full Voice optimizer did not initialize from the selected acoustic foundation."
            }
        }
        val visualParent=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").optJSONObject("visualInitialization")
        if(visualParent!=null){
            require(route.profile=="E08")
            val inherited=row.getJSONObject("refinementBase")
            require(inherited.getString("requestSha256")==visualParent.getString("requestSha256")&&
                inherited.getString("checkpointSha256")==visualParent.getString("checkpointSha256")&&
                inherited.getJSONObject("capacityMigration").getString("schema")=="asterion.e08-masked-visual-transfer/1"){
                "The full E08 optimizer did not initialize from the selected visual foundation."
            }
        }
        NexusTextFoundationEnrollment.verify(request,row)
        matrices.observe(request,row)
        val checked = row.getJSONObject("checkpoint")
        val last = row.getJSONObject("last")
        integer(checked,"step",step)
        integer(last,"step",step)
        val declared=request.getJSONObject("proposal").optJSONObject("acquisition")?.getJSONArray("stages")
        val weights=if(declared==null)List(route.roles.size){1} // historical synthetic cursor fixtures
            else List(route.roles.size){declared.getJSONObject(it).getInt("weight")}
        val schedule=schedule(weights,step)
        val index=schedule.index
        val counts=sampleCounts(request,route)
        val consumed=schedule.counts[index]
        val ordinal=(consumed-1)%counts[index]
        integer(last,"sample",ordinal)
        val expected=request.getJSONArray("samples").getJSONObject(counts.take(index).sum()+ordinal)
        require(checked.get("sourceRevision") == requestSha && last.get("stage") == expected.get("stage") &&
            last.getJSONArray("evidence").texts() == expected.getJSONArray("evidence").texts() &&
            (last.get("loss") as Number).toDouble().isFinite() && (last.get("gradientNorm") as Number).toDouble().isFinite())
        val cursors = checked.getJSONObject("cursors")
        require(cursors.length() == route.roles.size)
        for (i in route.roles.indices) integer(cursors,"stage-$i",schedule.counts[i])
        val names = keys(request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("parameters"))
        val moved = row.getJSONArray("movedParameters").texts()
        val changed = row.getJSONArray("changedParameters").texts()
        val tensor = row.getJSONObject("tensorSha256")
        require(names.isNotEmpty() && keys(checked.getJSONObject("parameters")) == names && keys(tensor) == names &&
            names.all { p.sha.matches(tensor.getString(it)) } && moved.distinct() == moved && changed.distinct() == changed &&
            names.containsAll(moved) && names.containsAll(changed) && row.get("gradientMovement") == moved.isNotEmpty())
        if (step == terminal) require(moved.isNotEmpty() && changed.toSet() == names)
        if(request.getJSONObject("authority").optString("adapterFocus") in setOf("adapter-only/1","new-components-only/1")){
            val growth=row.getJSONObject("refinementBase").getJSONObject("capacityMigration")
            val fresh=growth.getJSONArray("newParameters").texts().toSet()
            val actual=row.getJSONArray("refinementMovedParameters").texts().toSet()
            require(fresh.isNotEmpty()&&fresh.containsAll(actual))
            if(step==terminal)require(actual.isNotEmpty()){"The selected new component did not learn"}
        }
        NexusTextSpecialistSchedule.derive(request,route.roles,route.steps)?.let{
            NexusTextSpecialistSchedule.verifyReadback(it,row,index,step==terminal)
        }
        if(route.profile=="E06")NexusVoiceSupervisedCorrection.selected(request)?.let{course->
            val marker=checkNotNull(NexusVoiceSupervisedCorrection.marker(request));val proof=row.getJSONObject("refinementBase")
            require(proof.getString("requestSha256")==marker.getString("parentRequest")&&proof.getString("checkpointSha256")==marker.getString("parentCheckpoint"))
            val graphs=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("programs")
            fun bank(roles:List<Int>)=roles.flatMap{i->graphs.getJSONObject(route.roles[i]).getJSONObject("parameters").keys().asSequence().toList()}.toSet()
            val selected=bank(course.active)-bank(route.roles.indices.filter{it !in course.active})
            val base=proof.getJSONObject("parameters");val changedNames=row.getJSONArray("refinementMovedParameters").texts().toSet()
            require(selected.isNotEmpty()&&selected.containsAll(changedNames)&&last.optBoolean("optimizerSkipped")== (index !in course.active))
            for(name in names-selected){val old=base.getJSONObject(name);val now=checked.getJSONObject("parameters").getJSONObject(name)
                require(old.getString("tensorSha256")==tensor.getString(name)&&old.getString("firstSha256")==now.getJSONObject("first").getString("sha256")&&
                    old.getString("secondSha256")==now.getJSONObject("second").getString("sha256"))}
            if(step==terminal)require(changedNames.isNotEmpty()){"The selected Voice role did not change"}
        }
        val focus=request.getJSONObject("authority").optString("refinementFocus")
        if(focus.isNotEmpty()){
            val base=row.getJSONObject("refinementBase").getJSONObject("parameters")
            require((route.roles[index]!=focus)==last.optBoolean("optimizerSkipped"))
            val selected=row.getJSONArray("refinementMovedParameters").texts().toSet()
            require(selected==names.filter{base.getJSONObject(it).getString("tensorSha256")!=tensor.getString(it)}.toSet())
            if(step==terminal)require(selected.isNotEmpty()){"The selected component did not change"}
        }
    }
}

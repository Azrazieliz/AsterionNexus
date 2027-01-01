package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.serialization.json.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Ordinary local authoring: the user's selection and Create action supply
 * the complete UTF-8 original. No external plan, trust document, hand-made
 * source roster or prescribed authoring syntax is requested. The acquired
 * E09 must actually construct an independent executable Methodology. */
internal object NexusDirectWrittenCreator {
    private val p=NexusCorpusProtocol
    const val OPERATION="construct/file/K02/main"
    data class Source(val name:String,val text:String,val sha:String,val originalReceipt:String?=null)
    internal fun contract(profile:String):JSONObject{
        val code=profile.lowercase(java.util.Locale.ROOT)
        val role=JSONObject().put("semantic_id","asterion:$code/native").put("native_type","$code:native")
            .put("schema_revision","asterion.native/1").put("shape",JSONArray()).put("unit",JSONObject.NULL)
            .put("frame",JSONObject.NULL).put("orientation",JSONObject.NULL)
            .put("range",JSONObject().put("lower",JSONObject.NULL).put("upper",JSONObject.NULL))
            .put("statuses",JSONArray(listOf("known","unknown","conflicted","inapplicable")))
        return JSONObject().put("id","asterion.$code.profile/1").put("version",1).put("owner_revision","self")
            .put("inputs",JSONObject()).put("outputs",JSONObject().put("native",role)).put("effects",JSONArray())
            .put("preconditions",JSONArray()).put("postconditions",JSONArray()).put("numeric_policy","strict-reference-v1")
            .put("fidelity",JSONObject()).put("reference_checks",JSONArray()).put("applicability","owned-$code-profile")
    }
    /** The same actual-raster contract guides concept-only and exact
     * image-reference Themes; neither path fabricates source-bound regions. */
    internal fun themeArtworkObservation():JSONObject=
        JSONObject()
            .put("schema","asterion.theme-raster-observation/1")
            .put("location","actual solved native scene artworkObservation")
            .put("regions","exact IDs/normalized image-plane bounds from actual construction; optionally actual visible swatch and authored tolerance, or explicit image-plane scope for lighting/focus")
            .put("relations","exact authored region endpoint IDs; left, above, larger, touch, inside-bounds, focus and light-ratio are independently observable in supported raster evidence")
            .put("lightRatio","actual intended raster luminance ratio interval; do not confuse with physical scene illuminance")
            .put("swatchInvariant","true only if the authored color is itself part of the Theme meaning across styles")
            .put("styleRegion","Optional exact authored rolePath and regionLabel from a compatible Style region vocabulary, only if explicit source supplies them. Do not infer a binding from a title.")
            .put("deriveFromActualConstructionOnly",true)
    private fun hash(raw:ByteArray)=NexusCreatorIntake.hash(raw)
    internal fun chunkHash(raw:ByteArray):String{
        val domain=p.utf8("chunk/v1/")+byteArrayOf(6,0)
        val preamble=ByteBuffer.allocate(16+domain.size).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(domain.size.toLong()).put(domain).putLong(raw.size.toLong()).array()
        val h=MessageDigest.getInstance("SHA-256")
        h.update(p.utf8("ASTERION\u0000SHA256\u0000"));h.update(preamble);h.update(raw)
        return p.hex(h.digest())
    }
    private fun bytes(row:JSONObject):ByteArray{
        val value=row.get("bytes")
        val n=when(value){is JSONArray->value;is JSONObject->value.getJSONArray("nativeBytes");else->error("Native original bytes absent")}
        return ByteArray(n.length()){i->n.getInt(i).also{require(it in 0..255)}.toByte()}
    }
    internal fun chunkRow(raw:ByteArray)=JSONObject().put("kind",6).put("bytes",JSONArray(raw.map{it.toInt() and 255}))
        .put("expectedSha256",hash(raw)).put("expectedDigest",chunkHash(raw))
    internal fun assemble(candidate:JsonObject,source:Source,profile:String="K02"):JsonObject=
        assembleEvidence(candidate,profile,listOf(chunkRow(p.utf8(source.text).also{require(hash(it)==source.sha)})),emptyList())

    internal fun assembleEvidence(candidate:JsonObject,profile:String,inlineEvidence:List<JSONObject>,stagedRoots:List<String>):JsonObject{
        val native=JSONObject(candidate.toString())
        require(native.getBoolean("portableClosure")&&native.getString("derivative")==profile)
        require(native.getJSONArray("assetTransfers").length()==0){"Complete source-dependent Knowledge resources are not yet constructed."}
        val declared=native.getJSONArray("ownedRoots")
        val roots=(0 until declared.length()).map(declared::getString).toMutableSet()
        val chunks=JSONArray()
        val originals=native.getJSONArray("chunks")
        for(i in 0 until originals.length()){
            val row=originals.getJSONObject(i);require(row.getInt("kind")==6)
            val raw=bytes(row);val digest=chunkHash(raw)
            require(hash(raw)==row.getString("expectedSha256")&&digest in roots)
            if(row.has("expectedDigest"))require(row.getString("expectedDigest")==digest)
            chunks.put(chunkRow(raw))
        }
        val existing=native.optJSONArray("evidenceRoots")?:JSONArray()
        val evidence=(0 until existing.length()).map(existing::getString).toMutableSet()
        for(original in inlineEvidence){
            val originalRoot=original.getString("expectedDigest")
            if(roots.add(originalRoot))chunks.put(original)
            evidence+=originalRoot
        }
        for(root in stagedRoots){require(p.sha.matches(root));roots.add(root);evidence.add(root)}
        require(roots.containsAll(evidence))
        require((native.optJSONArray("dependencies")?.length()?:0)==0)
        // Keep the native program's original exact numeric literals.
        return JsonObject(candidate.toMutableMap().apply{
            put("chunks",Json.parseToJsonElement(chunks.toString()))
            put("ownedRoots",Json.parseToJsonElement(JSONArray(roots.toList()).toString()))
            put("evidenceRoots",Json.parseToJsonElement(JSONArray(evidence.toList()).toString()))
            put("dependencies",JsonArray(emptyList()))
        })
    }
    fun run(c:Context,uri:Uri,selected:NexusPrivateReviewSource.Binding?,project:String,signal:CancellationSignal):JSONObject=
        NexusIntegratedExecutables.learningLease(c,"E09"){
            NexusPhoneBudget.exclusive(c,signal){
                val pin=NexusApprovedCreateEdition.open(c,"E09",selected,signal)
                val edition=NexusIntegratedExecutables.retained(c,pin)
                val selection=NexusWrittenMethodologySource.select(c,uri,signal)
                val exact=NexusWrittenStudyAllowance.open(c,edition.admission,JSONArray(),JSONArray(),signal).append(c,uri,signal)
                val source=Source(selection.name,exact.getString("text"),exact.getString("sha256"))
                require(source.sha==selection.sha256&&p.utf8(source.text).size.toLong()==selection.bytes){"The selected document changed."}
                val mime=if(c.contentResolver.getType(uri)=="text/markdown"||selection.name.endsWith(".md",true))"text/markdown" else "text/plain"
                construct(c,pin,source,mime,"K02",project,signal)
            }
        }

    fun concept(c:Context,profile:String,title:String,description:String,selected:NexusPrivateReviewSource.Binding?,
                project:String,signal:CancellationSignal):JSONObject=
        NexusIntegratedExecutables.learningLease(c,"E09"){
            NexusPhoneBudget.exclusive(c,signal){
                require(profile in setOf("K03","K06")&&title.isNotBlank()&&description.isNotBlank())
                val pin=NexusApprovedCreateEdition.open(c,"E09",selected,signal)
                val allowance=NexusWrittenStudyAllowance.open(c,NexusIntegratedExecutables.retained(c,pin).admission,
                    JSONArray(),JSONArray(),signal)
                val raw=p.utf8(description)
                val source=Source(title,description,hash(raw))
                allowance.recordExact(source.sha,raw.size)
                construct(c,pin,source,"text/plain",profile,project,signal)
            }
        }

    /** A generated project proposal is a source with its own exact
     * provenance; it never becomes a personal approval or owner brief. */
    fun fromAutonomousOriginal(c:Context,profile:String,title:String,description:String,project:String,
                               conceptId:String,signal:CancellationSignal):JSONObject=
        NexusIntegratedExecutables.learningLease(c,"E09"){
            NexusPhoneBudget.exclusive(c,signal){
                require(profile in setOf("K03","K06")&&title.isNotBlank()&&description.isNotBlank())
                val receipt=NexusOriginalInitiative.conceptReceipt(c,project,conceptId,title,description,signal)
                val digest=p.digest(receipt)
                fun current(){
                    signal.throwIfCanceled()
                    require(p.digest(NexusOriginalInitiative.conceptReceipt(c,project,conceptId,title,description,signal))==digest)
                }
                val pin=NexusApprovedCreateEdition.open(c,"E09",null,signal)
                val allowance=NexusWrittenStudyAllowance.open(c,NexusIntegratedExecutables.retained(c,pin).admission,
                    JSONArray(),JSONArray(),signal)
                val bytes=p.utf8(description)
                val source=Source(title,description,hash(bytes),digest)
                allowance.recordExact(source.sha,bytes.size)
                current()
                construct(c,pin,source,"text/plain",profile,project,signal,beforeCommit=::current)
            }
        }

    /** A Theme Creation draft is the real complete native K03 proposal. It
     * is retained privately until the owner selects it, then materialized
     * from the same journal without rerunning the constructor. */
    fun theme(c:Context,plan:JSONObject,selected:NexusPrivateReviewSource.Binding?,project:String,
              signal:CancellationSignal,publish:Boolean=false,expectedResult:String?=null):JSONObject=
        NexusIntegratedExecutables.learningLease(c,"E09"){
            NexusPhoneBudget.exclusive(c,signal){
                require(plan.getString("schema")=="asterion.theme-creation-draft/1")
                val pin=NexusApprovedCreateEdition.open(c,"E09",selected,signal)
                val allowance=NexusWrittenStudyAllowance.open(c,NexusIntegratedExecutables.retained(c,pin).admission,
                    JSONArray(),JSONArray(),signal)
                val text=p.canonical(plan);val raw=p.utf8(text)
                val source=Source("Theme "+(plan.getInt("index")+1),text,hash(raw))
                allowance.recordExact(source.sha,raw.size)
                construct(c,pin,source,"text/plain","K03",project,signal,plan,!publish,expectedResult)
            }
        }

    private fun themeVersions(candidate:JsonObject,plan:JSONObject):JSONObject{
        val value=JSONObject(candidate.toString())
        val profile=value.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
        val theme=value.getJSONObject("records").getJSONObject("objects").getJSONObject(profile)
            .getJSONObject("payload").getJSONObject("data").getJSONObject("theme")
        val versions=theme.getJSONObject("versions")
        require(versions.length()>0){"Complete native Theme versions are required."}
        for(id in versions.keys()){
            val version=versions.getJSONObject(id)
            val composition=version.getJSONObject("composition")
            require(p.same(composition.getJSONObject("atoms"),plan.getJSONObject("selection").getJSONObject("atoms"))&&
                p.same(composition.getJSONObject("scores"),plan.getJSONObject("scores"))){
                "The proposed Theme changed the frozen atoms or owner scores."
            }
            val constraints=plan.optJSONObject("constraints")
            if(constraints?.has("explicitFemaleCount")==true){
                val expected=constraints.getInt("explicitFemaleCount")
                val cast=composition.getJSONObject("cast")
                require(cast.keys().asSequence().count{key->cast.getJSONObject(key).optString("sex")=="female"}==expected){
                    "The proposed Theme did not preserve the explicitly specified participant count."
                }
            }
        }
        plan.optJSONObject("interpretation")?.optJSONObject("sceneRealization")?.let{expected->
            val chosen=theme.optString("defaultVersion").takeIf{versions.has(it)}?:versions.keys().next()
            require(p.same(versions.getJSONObject(chosen).getJSONObject("composition").getJSONObject("sceneRealization"),expected)){
                "The proposed Theme lost its exact authored scene effects."
            }
        }
        return theme
    }
    private fun themeSummary(actual:JsonObject,plan:JSONObject,receipt:String):JSONObject{
        val theme=themeVersions(actual,plan)
        val versions=theme.getJSONObject("versions")
        val id=theme.optString("defaultVersion").takeIf{versions.has(it)}?:versions.keys().next()
        val version=versions.getJSONObject(id)
        val identity=version.getJSONObject("identity")
        val composition=version.getJSONObject("composition")
        return JSONObject().put("index",plan.getInt("index")).put("receipt",receipt)
            .put("title",identity.optString("title").ifBlank{id})
            .put("description",identity.optString("description",identity.optString("text","")))
            .put("composition",composition).put("version",id)
            .put("systems",(version.optJSONObject("systems")?.keys()?.asSequence()?.toList().orEmpty()+
                theme.optJSONObject("systems")?.keys()?.asSequence()?.toList().orEmpty()).distinct().let{JSONArray(it)})
            .put("relations",(version.optJSONObject("relations")?.keys()?.asSequence()?.toList().orEmpty()+
                theme.optJSONObject("relations")?.keys()?.asSequence()?.toList().orEmpty()).distinct().let{JSONArray(it)})
            .put("qualityVerified",false)
    }
    private fun construct(c:Context,pin:NexusPrivateReviewSource.Binding,source:Source,mime:String,profile:String,
                          project:String,signal:CancellationSignal,themePlan:JSONObject?=null,
                          preview:Boolean=false,expectedResult:String?=null,beforeCommit:()->Unit={}):JSONObject{
                val bytes=p.utf8(source.text).size.toLong()
                val journal=NexusDirectCreationJournal.open(c,pin,profile,project,JSONObject().put("name",source.name)
                    .put("sourceSha256",source.sha).put("mime",mime).apply{source.originalReceipt?.let{put("generatedReceipt",it)}},signal)
                journal.completed(c,pin,profile,project,signal)?.let{
                    if(expectedResult!=null)require(it.getString("creationResultSha256")==expectedResult)
                    return it
                }
                val namespace=journal.namespace
                val seed=journal.seed
                val approval=JSONObject().put("schema","nexus.local-written-authoring/1").put("sourceSha256",source.sha)
                    .put("producer",pin.namespace).put("revision",pin.revision).put("target",namespace)
                    .put("purpose","private-knowledge-construction")
                    .apply{source.originalReceipt?.let{put("generatedReceipt",it).put("personalApproval",false)}}
                val signature=p.hex(NexusExecutableKeys.sign(p.utf8(p.canonical(approval))))
                val native=JSONObject().put("observations",JSONArray().put(JSONObject().put("selection",JSONObject().put("text",source.text)
                        .put("start",0).put("end",source.text.codePointCount(0,source.text.length)).put("units","Unicode scalar positions"))))
                    .put("epistemic","inferred-from-observed-source")
                    .put("perception",JSONObject().put("modality","text").put("mode","verified-original-byte-projection"))
                    .put("claimsCanonicalTruth",false)
                themePlan?.let{native.put("themeCreation",p.copy(it))}
                if(profile=="K02")native.put("authoredWriting",JSONObject().put("schema","asterion.authored-methodology-source/1")
                    .put("observation",0).put("sha256",source.sha).put("bytes",bytes).put("mime",mime)
                    .put("encoding","UTF-8").put("offsetUnit","original-byte"))
                val evidence=JSONObject().put("root",source.sha).put("sha256",source.sha).put("mime",mime).put("bytes",bytes)
                    .put("rightsReceipt",signature).put("groups",JSONArray().put(source.sha))
                    .put("provenance",JSONObject().put("kind",if(profile=="K02")"user-selected-local-document" else if(source.originalReceipt!=null)"native-autonomous-concept" else "owner-authored-concept").put("receipt",approval)).put("native",native)
                val goals=if(profile=="K02")JSONObject().put("writtenMethodology",true).put("authoredDocumentSha256",source.sha)
                    else JSONObject().put("authoredConceptSha256",source.sha)
                        .put(if(profile=="K03")"textualTheme" else "motionDescription",true)
                // A written Theme Creation Methodology can enroll its
                // actual typed relation affordances when the authored source
                // contains them. This is optional; ordinary writing and
                // lexical-only atom pools remain usable without those data.
                if(profile=="K02")goals.put("optionalThemeInterpretationAuthority",JSONObject()
                    .put("location","data.methodology.themeInterpretation")
                    .put("schema","asterion.theme-interpretation-authority/1")
                    .put("relations","owner-authored relation IDs, each with type, semantic, port role predicates against native atom fragment pointers, and optional orders")
                    .put("portPredicates","ports[role].requires maps exact native-atom JSON pointers to authored values")
                    .put("optionalSharedAffordances","Only where the selected Methodology explicitly establishes a reusable category property, declare taxonomy.nodes[branch].inheritableAffordances with exact semantic atom field pointers and source-supported values. Direct leaf facts override, branch null withholds, conflicting independent parents remain unresolved; never inherit identity or scene bindings.")
                    .put("orderAxes",JSONArray(listOf("time","horizontal","vertical","depth")))
                    .put("orderedRoles","orders entries name axis, before and after role; causal/spatial orders are authored")
                    .put("requiredRelations","only explicitly required authored relation IDs")
                    .put("optionalSceneEffect","asterion.theme-scene-effect/1: exact kind (left, above, inside-bounds, larger, touch, focus, light-ratio, align-x, align-y, mirror-x, mirror-y, interpolate-x, interpolate-y), from/to authored role names, minimum or luminance ratio, optional touchAxis for directional contact, explicit maximumOffset for alignment/reflection and axisPosition for mirror placement, or a third at role and explicit fraction/maximumOffset for interpolation (normalized image-plane center constraints, not physical reflection), optional strength")
                    .put("sceneBinding","An atom may retain native.sceneBinding with exact regionId and boundsPath in the actual solved scene; scope visible-region/image-plane; optional actual swatchPath, swatchInvariant, characterIdentityPath. layout free-image-plane only when independently authored, never canonical identity geometry.")
                    .put("acquireOnlyFromSource",true))
                if(profile=="K02")goals.put("optionalAuthoredProcedureSynthesis",JSONObject()
                    .put("roles","Optional exact jointly acquired procedure, before and after literal roles; do not merge distinct procedure occurrences or conditional exceptions.")
                    .put("operation","Use authored procedure dependency edges and source spans to construct executable writtenPolicy procedure rules only when supported by the original document. Acyclic frontiers guide independent step scheduling, not invented total ordering.")
                    .put("operationBindings","Acquire exact jointly anchored procedure, step and operation literals naming a real signed native operation, not a guessed action. Optional separate records share the same exact procedure/step/operation source occurrences. Arguments: port, from (fact or literal), selector (exact observed fact key or authored JSON literal). Observations: field, resultPointer. Completion: completionPointer, completionOperator (eq, ne, gt, ge, lt, le, present), completionValue (exact authored literal). Every field requires unanimous exact source-byte spans. Missing or conflicting mappings remain unresolved; never synthesize arguments or a successful result.")
                    .put("deriveFromActualSourceOnly",true))
                if(profile=="K02")goals.put("optionalWritingObservationVocabulary",JSONObject()
                    .put("case","/writing/kind, /writing/phase, /writing/sectionOrdinal, /writing/sections, /writing/genreFlags/<exact owner genre>")
                    .put("native","/writing/text, /writing/metrics/wordCount, /writing/metrics/lineCount, /writing/metrics/paragraphCount, /writing/metrics/graphemes, /writing/metrics/utf8Bytes")
                    .put("scope","Use only when the exact authored document supports these factual writing predicates. No invented narrative observations or scores."))
                if(profile=="K06")goals.put("optionalMotionClockSynthesis",JSONObject()
                    .put("scope","Exact source-bound dimensional relationships, never invented timing or target identity.")
                    .put("roles","target, period, frequency, duration and cycleCount are optional exact acquired joint literals; preserve explicit units and source alternatives.")
                    .put("operation","When exact source hypotheses agree, use normalized rational period seconds; period = reciprocal of frequency or explicit total duration divided by explicit cycle count. Preserve conflicts and unresolved values.")
                    .put("deriveFromActualSourceOnly",true))
                if(profile=="K06")goals.put("optionalExactAuthoredFiniteMotion",JSONObject()
                    .put("spatialPolicy","parent-local-translation/1")
                    .put("roles","target, frame, units, effect, interpolation, time, x, y; additionally z and parent for an authored 3D joint trajectory. Acquire only explicit jointly anchored source keyframes.")
                    .put("supportedLaw","Explicit finite linear displacement in normalised-screen-xy-down, frame-fraction units and exact screen/row/column target; or finite linear translation-displacement in parent-local-xyz, m units and exact joint/name target with explicitly named parent. Keep the receiver-bind requirement: no inferred skeleton, parent axes or pose. To establish an exact bind description, additionally acquire only explicit restX/restY/restZ in metres, restQx/restQy/restQz/restQw (unit local quaternion xyzw) and optional complete restSx/restSy/restSz; parent literal <none> means no parent. If missing, retain the signed trajectory but leave its receiver binding unresolved. No wrap or extrapolation. Time values in s or ms.")
                    .put("operation","Preserve the exact supported finite source keys; a source-bound native timeline is distinct from observed physical motion and earns independent review."))
                if(profile=="K03")goals.put("optionalArtworkObservation",themeArtworkObservation())
                themePlan?.let{plan->
                    goals.put("themeCreation",p.copy(plan))
                    plan.optJSONObject("interpretation")?.optJSONObject("sceneRealization")?.let{
                        goals.put("exactAuthoredSceneRealization",p.copy(it))
                    }
                }
                val objective=JSONObject().put("namespace",namespace).put("identity",source.name).put("profile_contract",contract(profile))
                    .put("export_policy",JSONObject().put("scope","private").put("publication",false))
                    .put("goals",goals).put("constraints",JSONObject())
                val inputs=JSONObject().put("evidence",JSONArray().put(evidence)).put("objective",objective)
                    .put("seed",seed).put("revision",pin.revision).put("deterministic",true)
                    .put("mediaAssets",JSONObject()).put("acquiredAssets",JSONObject()).put("acquiredGraphs",JSONObject())
                    .put("fittedKnowledge",JSONObject()).put("reconstruction",JSONObject()).put("retainedVocalKnowledge",JSONObject())
                fun validate(result:String):JsonObject{
                    val output=Json.parseToJsonElement(result).jsonObject.getValue("result").jsonObject
                    val out=JSONObject(output.toString())
                    NexusTextSpecialistRouting.creatorReceipt(journal.retainedTextSpecialistRoute(),out)
                    require(out.getString("state")=="unaccepted-native-closure"&&out.getString("sourceRevision")==pin.revision&&
                        !out.getBoolean("canonicalWrite")&&out.getString("derivative")==profile)
                    return output.getValue("nativeCandidate").jsonObject.also{
                        require(it.getValue("namespace").jsonPrimitive.content==namespace)
                        themePlan?.let{plan->themeVersions(it,plan)}
                    }
                }
                val result=journal.result(signal,{NexusVisualKnowledge.read(c,pin,signal){reader->
                    val specialistRoute=journal.textSpecialistRoute(pin){NexusTextSpecialistRouting.plan(reader,pin)}
                    specialistRoute?.let{inputs.put("textSpecialistRoute",it)}
                    NexusDirectCreatorPerception.open(c,pin,signal,reader,specialistRoute)?.let{perception->
                        native.put("learnedInterpretation",perception.text(source.sha,source.text))
                    }
                    val raw=reader.request(JSONObject().put("method","nativeInvoke").put("operation","construct/file/$profile/main")
                        .put("revision",pin.revision).put("seed",seed).put("inputs",inputs).toString())
                    if(themePlan!=null){
                        val theme=themeVersions(validate(raw),themePlan)
                        val versions=theme.getJSONObject("versions")
                        val chosen=theme.optString("defaultVersion").takeIf{versions.has(it)}?:versions.keys().next()
                        for(id in versions.keys()){
                            signal.throwIfCanceled()
                            val checked=JSONObject(reader.request(JSONObject().put("method","themeCompositionValidate")
                                .put("composition",versions.getJSONObject(id).getJSONObject("composition"))
                                .put("selection",themePlan.getJSONObject("selection")).put("scores",themePlan.getJSONObject("scores")).apply{
                                    // Only the selected interpretation must
                                    // realize its planned relation graph. Other
                                    // legitimate versions still preserve the
                                    // frozen atoms and may refine relationships.
                                    if(id==chosen)themePlan.optJSONObject("interpretation")?.let{put("interpretation",it)}
                                }.toString()))
                            require(checked.getBoolean("validated")&&checked.getBoolean("frozenAtomsPreserved")&&checked.getBoolean("scoresPreserved"))
                        }
                    }
                    raw
                }},{validate(it)})
                val actual=validate(result)
                if(expectedResult!=null)require(p.digest(result)==expectedResult){"The approved Theme draft changed."}
                if(preview){
                    val plan=checkNotNull(themePlan)
                    val summary=themeSummary(actual,plan,p.digest(result))
                    plan.optJSONObject("interpretation")?.let{interpretation->
                        val witness=NexusVisualKnowledge.read(c,pin,signal){reader->
                            JSONObject(reader.request(JSONObject().put("method","themeCompositionValidate")
                                .put("composition",summary.getJSONObject("composition")).put("selection",plan.getJSONObject("selection"))
                                .put("scores",plan.getJSONObject("scores")).put("interpretation",interpretation).toString()))
                                .getJSONObject("interpretationWitness")
                        }
                        require(!witness.getBoolean("artisticQualityVerified"))
                        summary.put("interpretationWitness",witness)
                    }
                    return summary
                }
                val assembled=assemble(actual,source,profile)
                return NexusKnowledgeFiles.materialize(c,pin,assembled,result,signal,
                    delivery=NexusIntegratedResults.Delivery(pin,project),
                    writtenSource=source.takeIf{profile=="K02"},conceptSource=source.takeIf{profile!="K02"},beforeCommit=beforeCommit).also(journal::finish)
    }
}

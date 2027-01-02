package com.asterion.nexus

import org.json.JSONObject
import org.json.JSONArray
import kotlin.math.abs

/** The owner-approved continuous Artwork protocol. Solver steps describe
 * internal numerical work. A legacy candidate field is retained for reading
 * old Kotlin call sites and has no ordinary creation or wire authority. */
internal const val SHARED_INDEPENDENT_DETAIL="asterion.artwork-shared-independent-detail/1"
internal const val INDEPENDENT_DETAIL_FLOW="exact-original-independent-detail-flow/1"
internal const val LATENT_DETAIL="exact-original-latent-subpixel-decoder/1"
internal data class NexusArtworkPlan(val candidates:Int=1,val steps:Int?=null,val themeVersion:String?=null,val themeScores:Map<String,Double> = emptyMap(),val preference:JSONObject?=null,val renderingProtocol:String="coverage-native/2",val outputFormat:Format=Format.PNG,val frameFit:String="aspect-native/1",val subjectReconciliation:Boolean=true,val observeLatentPreference:Boolean=true,val globalContextFusion:Boolean=true,val overlapEvidence:Boolean=true,val textureCodecAlternative:Boolean=true,val sharedFoundationLattice:Boolean=true,val analyticFoundation:Boolean=true,val activeSpecialists:Set<String>?=null,val localReferenceAssessment:Boolean=true,val jointFineEvidence:Boolean=true,val physicalFoundation:Boolean=true,val physicalSurfaceVisibility:Boolean=true,val sceneRegistration:Boolean=true,val originalReferenceProjection:Boolean=true,val coarseMatchedStyleDetail:Boolean=true,val localReferenceGeometry:Boolean=true,val themeRelativeLight:Boolean=true,val lateGlobalRefinement:Boolean=true,val transparentPointLight:Boolean=true,val transparentAreaLight:Boolean=true,val localPerspectiveGeometry:Boolean=true,val localOverlapSupport:Boolean=true,val sceneAxisLayout:Boolean=true,val physicalPackedResidual:Boolean=true,val physicalPlanarRefraction:Boolean=true,val physicalCharacterInstances:Boolean=true,val physicalParentContext:Boolean=true,val trainedTextureInput:Boolean=true,val physicalSubjectGeometry:Boolean=true,val globalBandVelocity:Boolean=true,val relationalContext:Boolean=true,val scopedAppearanceContext:Boolean=true,val anisotropicSurface:Boolean=true,val thinFilm:Boolean=true,val foundationSubjectContext:Boolean=true,val foundationGlobalBand:Boolean=true,val latentDetailDecode:Boolean=true,val independentDetailFlow:Boolean=true,val sharedIndependentDetail:Boolean=true,val parentSharedDetail:Boolean=true,val hybridSubjectContext:Boolean=true,val localizerAreaProjection:Boolean=true,val sharedStructuralRefinement:Boolean=true,val completeDirection:Boolean=true,val regionalFineEvidence:Boolean=true,val identityGlobalComposition:Boolean=true,val physicalGlobalComposition:Boolean=true,private val historicalCandidateCount:Int?=null,val themeSelections:Map<String,ThemeSelection> = emptyMap()){
    init { require(candidates>0 && (historicalCandidateCount==null||historicalCandidateCount>0) && (steps==null||steps>0)&&themeScores.values.all{it.isFinite()}&&renderingProtocol in setOf("legacy/1","coverage-native/2")&&frameFit in setOf("stretch/legacy","aspect-native/1")&&(activeSpecialists==null||activeSpecialists.all{it.matches(Regex("[A-Za-z0-9._-]{1,128}"))})) }
    data class ThemeSelection(val version:String?,val scores:Map<String,Double> = emptyMap(),
                              val choices:Map<String,String> = emptyMap()){
        init {require(version==null||version.isNotBlank());require(scores.values.all{it.isFinite()})}
        fun wire()=JSONObject().put("version",version?:JSONObject.NULL).put("scores",JSONObject(scores.toSortedMap()))
            .also{if(choices.isNotEmpty())it.put("choices",JSONObject(choices.toSortedMap()))}
        companion object {
            fun fromWire(raw:JSONObject):ThemeSelection{
                val scores=raw.getJSONObject("scores")
                return ThemeSelection(raw.opt("version") as? String,scores.keys().asSequence().associateWith{scores.getDouble(it)},
                    raw.optJSONObject("choices")?.let{values->values.keys().asSequence().associateWith{values.getString(it)}}?:emptyMap())
            }
        }
    }
    enum class Format(val wire:String,val mime:String,val extension:String,val title:String){
        PNG("png","image/png","png","PNG"), WEBP("webp-lossless","image/webp","webp","WebP lossless"),
        JPEG("jpeg","image/jpeg","jpg","JPEG (white matte)");
        companion object {
            fun fromWire(wire:String):Format = entries.single { it.wire==wire }
        }
    }
    enum class Phase(val wire:String,val label:String){
        FOUNDATION("foundation","Foundation"),
        IDENTITY_GEOMETRY("identity-geometry","Identity and geometry"),
        MATERIAL_LIGHT("material-light","Materials and light"),
        FINE_CONSTRUCTION("fine-construction","Fine construction"),
        FINAL_COHERENCE("final-coherence","Final coherence")
    }
    /** Historical read-back retains its exact legacy request identity. New
     * work always explicitly uses continuousWire(), never the old roster. */
    fun wire():JSONObject=continuousWire().also{wire->historicalCandidateCount?.let{count->wire.remove("creationProtocol");wire.put("candidates",count)}}
    fun continuousWire()=JSONObject().put("schema","nexus.artwork-five-phases/1")
        .put("creationProtocol","continuous/1").put("steps",steps?:JSONObject.NULL)
        .put("themeVersion",themeVersion?:JSONObject.NULL).put("themeScores",JSONObject(themeScores.toSortedMap()))
        .also{wire->if(themeSelections.isNotEmpty())wire.put("themeSelections",JSONObject().apply{themeSelections.toSortedMap().forEach{(key,value)->put(key,value.wire())}})}
        .put("preference",preference?:JSONObject.NULL).also{if(renderingProtocol!="legacy/1")it.put("renderingProtocol",renderingProtocol)}
        .also{if(outputFormat!=Format.PNG)it.put("outputFormat",outputFormat.wire)}
        .also{if(frameFit!="stretch/legacy")it.put("frameFit",frameFit)}
        .also{if(subjectReconciliation)it.put("subjectReconciliation","localized-native/1")}
        .also{if(observeLatentPreference)it.put("preferenceObservation","native-encoder/1")}
        .also{if(globalContextFusion)it.put("globalContextFusion","same-state-local-global/1")}
        .also{if(overlapEvidence)it.put("overlapEvidence","actual-window/1")}
        .also{if(textureCodecAlternative)it.put("textureCodecAlternative","same-original-acquired/1")}
        .also{if(sharedFoundationLattice)it.put("sharedFoundationLattice","shared-heun/1")}
        .also{if(analyticFoundation)it.put("analyticFoundation","acquired-analytic/1")}
        .also{plan->activeSpecialists?.let{plan.put("activeSpecialists",JSONArray(it.sorted()))}}
        .also{if(localReferenceAssessment)it.put("localReferenceAssessment","independent-local-appearance/1")}
        .also{if(jointFineEvidence)it.put("jointFineEvidence",NexusArtworkPhysicalReference.PARTITION)}
        .also{if(physicalFoundation)it.put("physicalFoundation",NexusArtworkPhysicalReference.FOUNDATION)}
        .also{if(physicalSurfaceVisibility)it.put("physicalSurfaceVisibility",NexusArtworkPhysicalReference.VISIBILITY)}
        .also{if(sceneRegistration)it.put("sceneRegistration",NexusArtworkGlobalField.REGISTRATION)}
        .also{if(originalReferenceProjection)it.put("originalReferenceProjection",NexusArtworkIdentityReference.ORIGINAL_PROJECTION)}
        .also{if(coarseMatchedStyleDetail)it.put("coarseMatchedStyleDetail","asterion.k04-coarse-matched-detail/1")}
        .also{if(localReferenceGeometry)it.put("localReferenceGeometry","asterion.artwork-k01-local-affine-recovery/1")}
        .also{if(themeRelativeLight)it.put("themeRelativeLight",NexusArtworkGlobalField.LIGHT_FIELD)}
        .also{if(lateGlobalRefinement)it.put("lateGlobalRefinement","asterion.artwork-late-global-field/1")}
        .also{if(transparentPointLight)it.put("transparentPointLight",NexusArtworkPhysicalReference.POINT_VISIBILITY)}
        .also{if(transparentAreaLight)it.put("transparentAreaLight",NexusArtworkPhysicalReference.AREA_VISIBILITY)}
        .also{if(localPerspectiveGeometry)it.put("localPerspectiveGeometry","asterion.artwork-k01-local-perspective-recovery/1")}
        .also{if(localOverlapSupport)it.put("localOverlapSupport",NexusArtworkIdentityReference.OVERLAP)}
        .also{if(sceneAxisLayout)it.put("sceneAxisLayout",NexusArtworkGlobalField.AXIS_LAYOUT)}
        .also{if(physicalPackedResidual)it.put("physicalPackedResidual",NexusArtworkPhysicalReference.PACKED_RESIDUAL)}
        .also{if(physicalPlanarRefraction)it.put("physicalPlanarRefraction",NexusArtworkPhysicalReference.PLANAR_REFRACTION)}
        .also{if(physicalCharacterInstances)it.put("physicalCharacterInstances",NexusArtworkPhysicalReference.CHARACTER_INSTANCES)}
        .also{if(physicalParentContext)it.put("physicalParentContext",NexusArtworkPhysicalReference.PARENT_CONTEXT)}
        .also{if(trainedTextureInput)it.put("trainedTextureInput",NexusArtworkPhysicalReference.TRAINED_TEXTURE)}
        .also{if(physicalSubjectGeometry)it.put("physicalSubjectGeometry",NexusArtworkPhysicalReference.SUBJECT_GEOMETRY)}
        .also{if(globalBandVelocity)it.put("globalBandVelocity",NexusArtworkGlobalField.BAND)}
        .also{if(relationalContext)it.put("relationalContext",NexusArtworkGlobalField.RELATIONAL_CONTEXT)}
        .also{if(scopedAppearanceContext)it.put("scopedAppearanceContext",NexusArtworkGlobalField.SCOPED_CONTEXT)}
        .also{if(anisotropicSurface)it.put("anisotropicSurface",NexusArtworkPhysicalReference.ANISOTROPIC_SURFACE)}
        .also{if(thinFilm)it.put("thinFilm",NexusArtworkPhysicalReference.THIN_FILM)}
        .also{if(foundationSubjectContext)it.put("foundationSubjectContext",NexusArtworkGlobalField.FOUNDATION_SUBJECT_CONTEXT)}
        .also{if(foundationGlobalBand)it.put("foundationGlobalBand",NexusArtworkLattice.GLOBAL_BAND)}
        .also{if(latentDetailDecode)it.put("latentDetailDecode",LATENT_DETAIL)}
        .also{if(independentDetailFlow)it.put("independentDetailFlow",INDEPENDENT_DETAIL_FLOW)}
        .also{if(sharedIndependentDetail)it.put("sharedIndependentDetail",SHARED_INDEPENDENT_DETAIL)}
        .also{if(parentSharedDetail)it.put("parentSharedDetail",NexusArtworkParentDetail.SCHEMA)}
        .also{if(hybridSubjectContext)it.put("hybridSubjectContext",NexusArtworkGlobalField.HYBRID_SUBJECT_CONTEXT)}
        .also{if(localizerAreaProjection)it.put("localizerAreaProjection",NexusArtworkGlobalField.LOCALIZER_AREA_PROJECTION)}
        .also{if(sharedStructuralRefinement)it.put("sharedStructuralRefinement",NexusArtworkStructuralLattice.SCHEMA)}
        .also{if(completeDirection)it.put("completeDirection",NexusArtworkDirection.SCHEMA)}
        .also{if(regionalFineEvidence)it.put("regionalFineEvidence",NexusArtworkRegionalTexture.SCHEMA)}
        .also{if(identityGlobalComposition)it.put("identityGlobalComposition",NexusArtworkGlobalField.IDENTITY_COMPOSITION)}
        .also{if(physicalGlobalComposition)it.put("physicalGlobalComposition",NexusArtworkGlobalField.PHYSICAL_COMPOSITION)}
    /** Candidate paths share one immutable parent. Quality ordering uses
     * actual technical observations, not the strength of saturation or detail
     * as a proxy for taste. Prefer structural fidelity before local changes. */
    fun compare(phase:Phase,a:JSONObject,b:JSONObject,preserveIdentityEvidence:Boolean=false):Boolean{
        if(preserveIdentityEvidence&&NexusArtworkCoherence.lostIdentitySupport(a,b).isNotEmpty())return false
        fun error(r:JSONObject,prefix:String):Double {
            val e=r.getJSONObject("errors")
            return e.keys().asSequence().filter{it.startsWith(prefix)}.sumOf{e.getDouble(it)}
        }
        fun compareMetric(x:Double,y:Double):Int=if(abs(x-y)<=1e-8)0 else x.compareTo(y)
        val priorities=if(renderingProtocol=="legacy/1")listOf("absent/","identity/","relation/","shape/","fragmentation/") else when(phase){
            Phase.FOUNDATION->listOf("absent/","relation/","identity/","shape/","fragmentation/")
            Phase.IDENTITY_GEOMETRY->listOf("absent/","identity/","shape/","relation/","fragmentation/")
            Phase.MATERIAL_LIGHT->listOf("absent/","relation/","identity/","shape/","swatch/","fragmentation/")
            Phase.FINE_CONSTRUCTION->listOf("absent/","identity/","relation/","shape/","fragmentation/","swatch/")
            Phase.FINAL_COHERENCE->listOf("absent/","relation/","identity/","shape/","fragmentation/","swatch/")
        }
        for(prefix in priorities){
            val c=if(preserveIdentityEvidence&&prefix=="identity/"){
                val (before,after)=NexusArtworkCoherence.comparableIdentityError(a,b)
                compareMetric(before,after)
            }else compareMetric(error(a,prefix),error(b,prefix))
            if(c!=0)return c>0
        }
        val uncertainty=a.getJSONArray("ambiguous").length().compareTo(b.getJSONArray("ambiguous").length())
        if(uncertainty!=0)return uncertainty>0
        val clip=compareMetric(a.getDouble("saturationBoundary"),b.getDouble("saturationBoundary"))
        // Clipping is a technical risk, not proof of superior artistry. For
        // local fine construction preserve the observed hierarchy and avoid
        // rewarding indiscriminate sharpening or contrast increases.
        if(clip!=0 && (phase==Phase.FINAL_COHERENCE || abs(a.getDouble("saturationBoundary")-b.getDouble("saturationBoundary"))>0.03))return clip>0
        // Compare genuinely observed explicit ordinary composition controls
        // only after required identity, geometry, material and existing
        // defect criteria are tied. A technical match is not artistry.
        return NexusArtworkCompositionControls.prefers(a,b)
    }
    fun improvesObservedIdentity(before:JSONObject,after:JSONObject,preserveIdentityEvidence:Boolean=false):Boolean{
        fun residuals(row:JSONObject):Map<String,Double>{
            val errors=row.getJSONObject("errors")
            return errors.keys().asSequence().filter{it.startsWith("identity/")}.associateWith{errors.getDouble(it)}
        }
        val old=residuals(before);val next=residuals(after)
        // Missing observations are never an improvement. Nor can a gain
        // for one Character purchase a regression for another Character.
        if(old.isEmpty()||old.keys!=next.keys||old.any{(k,v)->next.getValue(k)>v+1e-8})return false
        val losses=NexusSceneGoals.changes(before,after,preserveIdentityEvidence).getJSONArray("losses")
        if((0 until losses.length()).any{losses.getString(it).startsWith("scale collapse/")})return false
        return next.values.sum()+1e-8<old.values.sum()&&
            !preserveParent(Phase.IDENTITY_GEOMETRY,before,after,preserveIdentityEvidence)&&defects(after).isEmpty()
    }
    /** A phase is a controlled artistic alternative, not a requirement that
     * every descriptive statistic simultaneously improves. Keep the actual
     * prior construction when it loses protected structures. Permit observed
     * geometry and lighting tradeoffs in their own passes, rather than making
     * a shift in colour a blanket veto of an improved subject. */
    fun preserveParent(phase:Phase,parent:JSONObject,candidate:JSONObject,preserveIdentityEvidence:Boolean=false):Boolean{
        val changes=NexusSceneGoals.changes(parent,candidate,preserveIdentityEvidence).getJSONArray("losses")
        if(renderingProtocol=="legacy/1")return changes.length()!=0
        val losses=(0 until changes.length()).map{changes.getString(it)}
        if(losses.any{it.startsWith("absent/")||it.startsWith("relation/")||it=="ambiguous supports"||it=="clipping risk"||
                preserveIdentityEvidence&&it.startsWith("identity/unlocalized/")})return true
        if(phase!=Phase.IDENTITY_GEOMETRY&&losses.any{it.startsWith("identity/")||it.startsWith("shape/")||it.startsWith("fragmentation/")})return true
        return compare(phase,candidate,parent,preserveIdentityEvidence)
    }
    /** A raster with no variation, an explicitly missing construction part,
     * is not a finished production. Unknown
     * aesthetic quality remains unknown, even when these checks pass. */
    fun defects(r:JSONObject):List<String>{
        val errors=r.getJSONObject("errors")
        val result=mutableListOf<String>()
        if((0..2).all{r.getJSONArray("scales").getDouble(it)<=1e-10})result.add("No visible spatial construction")
        errors.keys().asSequence().filter{it.startsWith("absent/")&&errors.getDouble(it)>=1.0}.forEach{result.add("Required region ${it.substringAfter('/')} is missing")}
        return result
    }
}

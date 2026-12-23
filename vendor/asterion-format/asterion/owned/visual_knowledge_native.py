"""Pinned native Knowledge cooperation for independently owned image production.

The existing Character, Theme and Style exports retain their authority. This
module lowers a contextual selection into actual scoped calls and carries the
returned native constructions to the receiver. It is not a second resolver,
a new model, an adapter-training mechanism or a specialist Methodology.
"""
from __future__ import annotations

from ..knowledge_providers import (
    C, V, G, Q, R, L, T, At, List, Call, Map, Filter, Len, Merge, Both,
    Either, Require, ordinary_contract,
)
from .production_native import scoped_request


def visual_knowledge_defaults():
    return {"characterSources": [], "characterSelections": [], "themeSource": None,
        "themeSelection": None, "styleKnowledgeSource": None, "styleSelection": None}


def visual_knowledge_slots():
    """Only these existing exact source contracts are offered for cooperation."""
    character = ordinary_contract("character", "correspondence", ["feature", "representation"],
        ["feature", "correspondences", "receiverModified", "authority"], nullable=["representation"])
    theme = ordinary_contract("theme", "construct",
        ["version", "context", "seed", "maximumBranches", "maximumSolutions", "maximumFrontierStates"],
        ["version", "solutions", "unresolved", "rejected", "explored", "remainingBranches", "completeDiscreteSearch",
         "requestedSolutionsReached", "globalContinuousInfeasibilityProved", "state", "source", "receiverModified",
         "resourceLimit", "continuation", "requiredAcceptance"])
    style = ordinary_contract("style", "apply", ["native", "protectedFeatures", "seed"],
        ["native", "protectedFeatures", "receiverModified"], nullable=["seed"])
    return [
        {"id": "characterSources", "label": "Character identity and features", "semanticRole": "asterion:character/feature",
         "multiple": True, "required": False, "requiredContract": character},
        {"id": "themeSource", "label": "Theme construction", "semanticRole": "asterion:theme/version",
         "multiple": False, "required": False, "requiredContract": theme},
        {"id": "styleKnowledgeSource", "label": "Art Style construction", "semanticRole": "asterion:style/native",
         "multiple": False, "required": False, "requiredContract": style},
    ]


def visual_knowledge_controls():
    return {
        "characterSelections": {"input": "characterSelections", "sourceSlot": "characterSources",
            "selection": "exact pinned Character feature object and optional representation",
            "fields": ["namespace", "revision", "feature", "representation", "conditioningPaths"],
            "multiple": True, "promptRequired": False},
        "themeSelection": {"input": "themeSelection", "sourceSlot": "themeSource",
            "selection": "complete Theme version and actual feasible construction",
            "fields": ["version", "context", "maximumBranches", "maximumSolutions", "maximumFrontierStates",
                       "solutionIndex", "conditioningPaths", "directRealization"],
            "directRealizationChoices": ["conditioning", "drawing", "physical-scene"],
            "promptRequired": False},
        "styleSelection": {"input": "styleSelection", "sourceSlot": "styleKnowledgeSource",
            "selection": "actual existing native subject or constructed Theme state and protected features",
            "fields": ["subject", "subjectPath", "protectedFeatures", "conditioningPaths", "directRealization"],
            "directRealizationChoices": ["conditioning", "drawing", "physical-scene"],
            "promptRequired": False},
    }


def production_theme_controls():
    """Reuse the ordinary visual version picker; this route consumes native
    construction fields only, never drawing or physical-scene shortcuts."""
    slot=next(slot for slot in visual_knowledge_slots() if slot["id"]=="themeSource")
    return ({**slot,"requiredProfile":"K03","requiredOperation":"theme.construct","requiresQuery":True},
            {"themeSelection":{**visual_knowledge_controls()["themeSelection"],
                "directRealizationChoices":["conditioning"]}})


def production_theme_functions():
    """Bind the selected K03 once. Preserve that very result for temporal
    checkpoints and localized corrections instead of re-running a creative
    operation with the correction's seed or accepting a caller's solution."""
    visual=visual_knowledge_functions(strict_theme=True)
    functions={name:visual[name] for name in ("visual.knowledge.project","visual.knowledge.theme")}
    request,prior=V("request"),V("prior")
    handle=G(request,"/themeSource",C(None))
    choice=G(request,"/themeSelection",C(None))
    absent=Both(Q("eq",handle,C(None)),Q("eq",choice,C(None)))
    fresh=L([
        ("scope",Require(Both(V("allowed"),Q("ne",handle,C(None)),Q("ne",choice,C(None)),
            Q("eq",G(handle,"/operation"),C("theme.construct")),Q("ne",G(handle,"/revision"),C("self")),
            Q("eq",G(choice,"/directRealization",C("conditioning")),C("conditioning")),
            Q("eq",G(choice,"/conditioningPaths",C([])),C([]))),
            C(True),"selected-complete-native-Theme-needs-an-active-creative-construction")),
        ("actual",Call("visual.knowledge.theme",handle,choice,request,C([]))),
        ("selected",G(V("actual"),"/constructionEvidence/selected")),
        ("origin",G(V("actual"),"/constructionEvidence/source")),
        ("version",Require(Both(Q("eq",G(V("origin"),"/revision"),G(handle,"/revision")),
            Q("eq",G(V("origin"),"/version"),G(choice,"/version")),
            Q("ne",G(V("actual"),"/native"),C(None))),
            G(choice,"/version"),"selected-Theme-version-belongs-to-the-signed-constructed-state")),
    ],R(source=handle,selection=choice,base=G(request,"/nativeConstruction",C(None)),
        invocation=G(V("actual"),"/invocation"),solutionIndex=G(V("actual"),"/solutionIndex"),
        constructionEvidence=G(V("actual"),"/constructionEvidence"),
        theme=R(native=G(V("actual"),"/native"),constraints=G(V("actual"),"/verification"),
            retainedBindings=G(V("selected"),"/bindings"),nativeInputs=G(V("selected"),"/nativeInputs"),
            support=G(V("selected"),"/support"),authority=G(V("actual"),"/authority"),
            source=R(namespace=G(handle,"/namespace"),revision=G(handle,"/revision"),
                version=V("version"),operation=G(handle,"/operation"),
                mandatoryRules=G(V("origin"),"/mandatoryRules")))))
    retain=Require(Either(absent,Both(Q("eq",handle,G(prior,"/source")),Q("eq",choice,G(prior,"/selection")))),
        prior,"correction-cannot-reselect-the-original-Theme")
    functions["construction.resolve-theme"]={"parameters":["request","allowed","prior"],
        "body":T(Q("ne",prior,C(None)),retain,T(absent,C(None),fresh))}
    binding=V("binding")
    # Match the Theme-owned producer's native state, keeping proof of
    # invocation and lease credentials outside the learned field encoder.
    base=G(binding,"/base")
    combined=T(Q("eq",base,C(None)),G(binding,"/theme"),R(base=base,theme=G(binding,"/theme")))
    supplied=G(request,"/nativeConstruction",C(None))
    functions["construction.themed-input"]={"parameters":["request","binding"],
        "body":T(Q("eq",binding,C(None)),request,L([("design",combined)],
            Require(Either(Q("eq",supplied,C(None)),Q("eq",supplied,base),Q("eq",supplied,V("design"))),
                Merge(request,R(nativeConstruction=V("design"))),
                "immutable-Theme-binding-cannot-hide-a-replacement-design")))}
    return functions


def visual_knowledge_functions(*,strict_theme=False,direct_theme=None):
    if direct_theme not in (None,"drawing","physical-scene"):
        raise ValueError("unsupported Theme realization medium")
    source = V("source")
    request = V("request")
    def invoke(handle, contract, inputs):
        if strict_theme and contract=="asterion.theme.construct/1":
            slot,_=production_theme_controls()
            actual={"op":"native.invoke","request":scoped_request(handle,
                operation=C("theme.construct"),expectedProfile=C("K03"),
                expectedRequiredContract=C(slot["requiredContract"]),inputs=inputs)}
            return L([("invoked",actual)],Require(same(V("invoked"),handle),V("invoked"),
                "exact-independent-Theme-owner-revision"))
        return {"op": "native.invoke", "request": scoped_request(handle,
            operation=G(handle, "/operation"), expectedContract=C(contract), inputs=inputs)}
    def same(a,b):
        return Both(Q("eq", G(a,"/namespace"), G(b,"/namespace")),
                    Q("eq", G(a,"/revision"), G(b,"/revision")))
    def all_(rows, predicate, name="item"):
        return Q("eq", Len(Filter(rows,predicate,name)), Len(rows))
    def receipt(reply, handle, contract):
        return R(source=handle, contract=C(contract), receipt=G(reply,"/receipt"),
                 dependencies=G(reply,"/dependencies",C([])))
    def direct(selection):
        return Require(Q("in",G(selection,"/directRealization",C("conditioning")),
                       C(["conditioning","drawing","physical-scene"])),
                       G(selection,"/directRealization",C("conditioning")),"actual-visual-native-realization-role")
    # Explicit projections choose complete actual source fields. A projection
    # never silently truncates a tree to fit the receiver's field budget.
    project = L([("paths",G(V("selection"),"/conditioningPaths",C([]))),
        ("unique",Require(Q("eq",Len({"op":"unique","value":V("paths")}),Len(V("paths"))),V("paths"),
            "distinct-exact-native-conditioning-paths"))],
        T(Q("eq",Len(V("paths")),C(0)),
          T(Q("eq",G(V("selection"),"/directRealization",C("conditioning")),C("conditioning")),V("native"),C(None)),
          Map(V("paths"),R(path=V("path"),value=G(V("native"),V("path"))),"path")))
    functions={"visual.knowledge.project":{"parameters":["native","selection"],"body":project}}
    character = L([
        ("sources",Filter(V("sources"),same(V("item"),V("selection")))),
        ("source",At(Require(Q("eq",Len(V("sources")),C(1)),V("sources"),
            "exact-one-selected-Character-clip-per-feature"),C(0))),
        ("reply",invoke(source,"asterion.character.correspondence/1",
            R(feature=G(V("selection"),"/feature"),representation=G(V("selection"),"/representation",C(None))))),
        ("result",Require(Both(Q("eq",G(V("reply"),"/result/receiverModified"),C(False)),
            Q("ne",G(V("reply"),"/result/feature"),C(None))),
            G(V("reply"),"/result"),"actual-Character-feature-correspondence")),
        ("native",R(feature=G(V("result"),"/feature"),correspondences=G(V("result"),"/correspondences"),
            authority=G(V("result"),"/authority")))],
        R(native=V("native"),conditioning=Call("visual.knowledge.project",V("native"),V("selection")),
          invocation=receipt(V("reply"),source,"asterion.character.correspondence/1")))
    functions["visual.knowledge.character"]={"parameters":["sources","selection"],"body":character}
    # Only the owning version can opt into this default. An edition's
    # renderer selects a medium; a caller does not need to name that medium
    # or copy native construction state to make the Theme operate.
    own_medium = G(V("solution"),"/nativeRealization",C(None))
    theme_direct = direct(V("selection"))
    if direct_theme is not None:
        theme_direct = T(Both(Q("eq",G(V("selection"),"/directRealization",C(None)),C(None)),
            Q("ne",own_medium,C(None))), Require(Both(Q("eq",own_medium,C(direct_theme)),
            Q("eq",G(V("selection"),"/conditioningPaths",C([])),C([]))),
            own_medium,"selected-Theme-version-needs-compatible-native-realization"),theme_direct)
    theme = L([
        ("reply",invoke(source,"asterion.theme.construct/1",R(version=G(V("selection"),"/version"),
            context=Merge(G(V("selection"),"/context",C({})),R(characterKnowledge=V("characters"))),
            seed=G(request,"/seed"),maximumBranches=G(V("selection"),"/maximumBranches"),
            maximumSolutions=G(V("selection"),"/maximumSolutions"),maximumFrontierStates=G(V("selection"),"/maximumFrontierStates")))),
        ("result",Require(same(V("reply"),source),G(V("reply"),"/result"),
            "exact-independent-Theme-owner-revision")),
        ("index",G(V("selection"),"/solutionIndex",C(0))),
        ("solution",At(Require(Both(Q("eq",G(V("result"),"/receiverModified"),C(False)),
            Q("eq",G(V("result"),"/version"),G(V("selection"),"/version")),
            Q("ge",V("index"),C(0)),Q("lt",V("index"),Len(G(V("result"),"/solutions")))),
            G(V("result"),"/solutions"),"selected-actual-feasible-Theme-solution"),V("index"))),
        ("native",Require(Both(Q("eq",G(V("solution"),"/state"),C("native-hard-obligations-satisfied")),
            G(V("solution"),"/verification/hardValid"),G(V("solution"),"/support/valid"),
            G(V("solution"),"/authority/accepted")),G(V("solution"),"/native"),
            "Theme-mandatory-obligations-and-independent-Character-authority")),
        ("realization",theme_direct)],
        R(native=V("native"),conditioning=Call("visual.knowledge.project",V("native"),
              Merge(V("selection"),R(directRealization=V("realization")))),
          direct=V("realization"),solutionIndex=V("index"),
          verification=G(V("solution"),"/verification"),authority=G(V("solution"),"/authority"),
          constructionEvidence=R(rejected=G(V("result"),"/rejected",C([])),unresolved=G(V("result"),"/unresolved",C([])),
              explored=G(V("result"),"/explored"),source=G(V("result"),"/source"),
              selected=R(bindings=G(V("solution"),"/bindings",C({})),
                  nativeInputs=G(V("solution"),"/nativeInputs",C({})),support=G(V("solution"),"/support"))),
          invocation=receipt(V("reply"),source,"asterion.theme.construct/1")))
    functions["visual.knowledge.theme"]={"parameters":["source","selection","request","characters"],"body":theme}
    # The Style operator receives actual native depiction. It cannot satisfy
    # this route by returning a prompt, model label or a source receipt alone.
    style=L([
        ("subject",G(V("selection"),"/subject",C(None))),
        ("subject",T(Q("ne",V("subject"),C(None)),V("subject"),T(Q("ne",V("theme"),C(None)),
            G(V("theme"),"/native"),V("base")))),
        ("path",G(V("selection"),"/subjectPath",C(""))),
        ("subject",Require(Q("ne",V("subject"),C(None)),G(V("subject"),V("path")),"actual-native-subject-for-Art-Style")),
        ("protected",G(V("selection"),"/protectedFeatures",C([]))),
        ("reply",invoke(source,"asterion.style.apply/1",R(native=V("subject"),protectedFeatures=V("protected"),seed=G(request,"/seed")))),
        ("native",Require(Both(Q("eq",G(V("reply"),"/result/receiverModified"),C(False)),
            Q("eq",G(V("reply"),"/result/protectedFeatures"),V("protected")),
            Q("ne",G(V("reply"),"/result/native"),C(None))),G(V("reply"),"/result/native"),
            "actual-identity-preserving-Art-Style-native-result"))],
        R(native=V("native"),conditioning=Call("visual.knowledge.project",V("native"),V("selection")),
          direct=direct(V("selection")),invocation=receipt(V("reply"),source,"asterion.style.apply/1")))
    functions["visual.knowledge.style"]={"parameters":["source","selection","request","theme","base"],"body":style}
    selected_sources=G(request,"/characterSources",C([]))
    selections=G(request,"/characterSelections",C([]))
    theme_source=G(request,"/themeSource",C(None))
    theme_selection=G(request,"/themeSelection",C(None))
    style_source=G(request,"/styleKnowledgeSource",C(None))
    style_selection=G(request,"/styleSelection",C(None))
    actual_direct=lambda row,role:Both(Q("ne",row,C(None)),Q("eq",G(row,"/direct",C(None)),C(role)))
    body=L([
        ("sources",selected_sources),("selections",selections),
        ("admission",Require(Both(
            Q("eq",Len({"op":"unique","value":Map(V("sources"),R(namespace=G(V("item"),"/namespace"),revision=G(V("item"),"/revision")))}),Len(V("sources"))),
            all_(V("sources"),Q("gt",Len(Filter(V("selections"),same(V("item"),V("selected")))),C(0)),"selected"),
            Q("eq",Q("eq",theme_source,C(None)),Q("eq",theme_selection,C(None))),
            Q("eq",Q("eq",style_source,C(None)),Q("eq",style_selection,C(None)))),C(True),"complete-pinned-visual-Knowledge-selection")),
        ("base",G(request,"/nativeConstruction",C(None))),
        ("characters",Map(V("selections"),Call("visual.knowledge.character",V("sources"),V("item")))),
        ("theme",T(Q("eq",theme_source,C(None)),C(None),Call("visual.knowledge.theme",theme_source,theme_selection,request,
            Map(V("characters"),G(V("item"),"/native"))))),
        ("style",T(Q("eq",style_source,C(None)),C(None),Call("visual.knowledge.style",style_source,style_selection,request,V("theme"),V("base")))),
        ("directAdmission",Require(Either(Q("eq",V("theme"),C(None)),Q("eq",V("style"),C(None)),
            Q("eq",G(V("theme"),"/direct"),C("conditioning"))),
            C(True),"one-authoritative-direct-realization-state; compose-Style-and-Theme-before-direct-selection")),
        ("active",Either(Q("gt",Len(V("characters")),C(0)),Q("ne",V("theme"),C(None)),Q("ne",V("style"),C(None))))],
        R(native=T(V("active"),R(base=V("base"),characters=Map(V("characters"),G(V("item"),"/conditioning")),
            theme=T(Q("eq",V("theme"),C(None)),C(None),G(V("theme"),"/conditioning")),
            style=T(Q("eq",V("style"),C(None)),C(None),G(V("style"),"/conditioning"))),V("base")),
          drawing=T(actual_direct(V("style"),"drawing"),G(V("style"),"/native"),
            T(actual_direct(V("theme"),"drawing"),G(V("theme"),"/native"),C(None))),
          physical=T(actual_direct(V("style"),"physical-scene"),G(V("style"),"/native"),
            T(actual_direct(V("theme"),"physical-scene"),G(V("theme"),"/native"),C(None))),
          retained=R(characters=V("characters"),theme=V("theme"),style=V("style"),
            receiverTrainingRequired=C(False),canonicalMutation=C(False))))
    functions["visual.knowledge"]={"parameters":["request"],"body":body}
    return functions


CLINICAL_READ = "character.surface.read-retained-reconstructed-semantics"


def clinical_morphology_contract():
    return ordinary_contract("character","surface-read-retained-reconstructed-semantics",["request"],
        ["state","matches","correspondence","nativeGeometry","source","receiverTrainingRequired","canonicalMutation"],
        nullable=["correspondence","nativeGeometry","source"])


def clinical_morphology_slot():
    return {"id":"clinicalMorphologySource","label":"Measured Character morphology for clinical drawing",
        "semanticRole":clinical_morphology_contract()["inputs"]["request"]["semantic_id"],
        "multiple":False,"required":False,"requiredProfile":"K01","requiredOperation":CLINICAL_READ,
        "requiredContract":clinical_morphology_contract()}


def clinical_morphology_functions(namespace):
    request=V("request");source=V("source");spec=V("spec");record=V("clinical")
    auto=V("auto")
    from ..knowledge_character_semantic_publication import (GENESIS_CLINICAL_READ,GENESIS_CLINICAL_STATE,creator_clinical_contract)
    read=G(source,"/operation")
    creator_observation=Q("eq",read,C(GENESIS_CLINICAL_READ))
    manual_features=G(spec,"/features");manual_character=G(spec,"/character")
    selected=V("selected");pinned=V("pinned")
    lookup={"op":"native.invoke","request":scoped_request(source,operation=read,
        expectedProfile=C("K01"),expectedRequiredContract=T(creator_observation,C(creator_clinical_contract()),C(clinical_morphology_contract())),
        inputs=R(request=T(auto,R(mode=C("clinical-morphology-auto"),purpose=C("nonsexual-clinical-anatomical-study")),
            R(mode=C("clinical-morphology"),purpose=G(spec,"/purpose"),semanticDigest=G(spec,"/semanticDigest"),
              character=manual_character,features=manual_features))))}
    result=G(V("reply"),"/result")
    keys=("characterForm","registeredPoseSha256","bareConfigurationSha256","frame")
    bound=L([("admission",Require(Both(Q("ne",G(source,"/namespace"),C(namespace)),
        Q("ne",G(source,"/revision"),C("self")),Q("in",read,C([CLINICAL_READ,GENESIS_CLINICAL_READ])),
        T(creator_observation,auto,C(True)),T(auto,C(True),Both(Q("eq",G(spec,"/schema"),C("asterion.native-clinical-morphology-selection/1")),
           Q("eq",G(spec,"/purpose"),C("nonsexual-clinical-anatomical-study")),Q("eq",Len(G(spec,"/semanticDigest")),C(64))))),
        C(True),"actual-pinned-clinical-morphology-selection")),
        ("reply",lookup),("clinical",At(Require(Both(
            Q("eq",G(V("reply"),"/namespace"),G(source,"/namespace")),Q("eq",G(V("reply"),"/revision"),G(source,"/revision")),
            Q("eq",G(result,"/state"),T(creator_observation,C(GENESIS_CLINICAL_STATE),C("retained-original-bound-correspondence"))),
            Q("eq",G(result,"/receiverTrainingRequired"),C(False)),Q("eq",G(result,"/canonicalMutation"),C(False)),
            Q("eq",G(result,"/nativeGeometry"),C(None)),
            Q("eq",Len(G(result,"/matches")),C(1))),G(result,"/matches"),"actual-read-only-K01-clinical-witness"),C(0))),
        ("pinned",T(auto,G(record,"/character"),manual_character)),
        ("selected",T(auto,Map(G(record,"/landmarks"),G(V("item"),"/feature")),manual_features)),
        ("semanticDigest",T(auto,G(result,"/source/digest"),G(spec,"/semanticDigest"))),
    ],Require(Both(Q("eq",G(record,"/schema"),C("asterion.native-clinical-morphology-conditioning/1")),
        Q("eq",G(record,"/units"),C("m")),Q("eq",G(record,"/frame"),G(pinned,"/frame")),
        Q("eq",G(record,"/semanticDigest"),V("semanticDigest")),
        Q("eq",G(result,"/source/digest"),V("semanticDigest")),Q("eq",Len(V("semanticDigest")),C(64)),
        Q("eq",Len(G(pinned,"/bareConfigurationSha256")),C(64)),Q("eq",Len(G(pinned,"/registeredPoseSha256")),C(64)),
        Q("ge",Len(selected),C(2)),Q("le",Len(selected),C(8)),Q("eq",Len({"op":"unique","value":selected}),Len(selected)),
        Q("eq",Map(G(record,"/landmarks"),G(V("item"),"/feature")),selected),
        Q("eq",G(record,"/independentSourcePixelsIncluded"),C(False)),Q("eq",G(record,"/exactLandmarkPointAsserted"),C(False)),
        *[Q("eq",G(record,"/character/"+key),G(pinned,"/"+key)) for key in keys]),
        R(source=R(namespace=G(source,"/namespace"),revision=G(source,"/revision"),operation=G(source,"/operation")),
          receipt=G(V("reply"),"/receipt"),actualMorphology=record,
          conditioning=R(units=C("m"),frame=G(record,"/frame"),landmarks=Map(G(record,"/landmarks"),
            R(feature=G(V("landmark"),"/feature"),
              triangleMetres=R(units=C("m"),coordinates=G(V("landmark"),"/triangleMetres")),
              barycentricEnclosure=R(units=C("1"),bounds=G(V("landmark"),"/barycentricEnclosure"))),"landmark")),
          selectionAuthority=T(creator_observation,C("exact-unaccepted-creator-original-observation"),
            T(auto,C("exact-retained-K01-eligible-original-roster"),C("explicit-Character-scope"))),
          independentlyOriginatedArtworkVerified=C(False)), "K01-clinical-uncertain-landmarks-not-a-raster-or-a-mesh"))
    view=V("view");pair=G(record,"/creatorClinicalCameras",C(None))
    camera=G(V("camera"),"/projection")
    def select_view(value):
        return L([("clinical",G(value,"/actualMorphology")),
            ("camera",T(Q("eq",view,C("fit")),G(pair,"/fit"),G(pair,"/heldout")))],
            Require(Both(Q("eq",G(pair,"/schema"),C("asterion.native-clinical-camera-pair/1")),
                Q("eq",G(pair,"/sourcePixelsIncluded"),C(False)),Q("eq",G(pair,"/anatomicalViewLabelsAsserted"),C(False)),
                Q("gt",G(pair,"/minimumObservedRaySeparationSine"),C(0)),
                Q("ne",G(pair,"/fit/capture"),G(pair,"/heldout/capture")),
                Q("eq",Len(camera),C(3)),Q("eq",Len(G(V("camera"),"/sensorExtent")),C(2))),
                Merge(value,R(conditioning=Merge(G(value,"/conditioning"),
                    R(calibratedPerspective=R(matrix=camera,sensorExtent=G(V("camera"),"/sensorExtent")))),
                    cameraProvenance=R(schema=G(pair,"/schema"),view=view,capture=G(V("camera"),"/capture"),
                        minimumObservedRaySeparationSine=G(pair,"/minimumObservedRaySeparationSine"),
                        sensorExtent=G(V("camera"),"/sensorExtent"),projection=camera,
                        anatomicalViewLabelsAsserted=C(False))),
                "actual-character-calibrated-original-camera-only-perspective")))
    # Select from the metric original receipt, not from caller matrix data.
    body=L([("source",G(request,"/clinicalMorphologySource",C(None))),("spec",G(request,"/clinicalMorphology",C(None))),
        ("view",G(request,"/clinicalMorphologyView",C(None))),
        ("auto",T(Q("eq",G(request,"/clinicalMorphologyAuto",C(None)),C(None)),C(False),G(request,"/clinicalMorphologyAuto"))),
        ("pair",Require(Both(Q("in",auto,C([False,True])),T(auto,
            Both(Q("ne",source,C(None)),Q("eq",spec,C(None))),
            Q("eq",Q("eq",source,C(None)),Q("eq",spec,C(None)))),
            T(Q("eq",view,C(None)),C(True),Both(Q("in",view,C(["fit","heldout"])),creator_observation,auto))),
            C(True),"complete-clinical-morphology-cooperation"))],
        T(Q("eq",source,C(None)),C(None),T(Q("eq",view,C(None)),bound,
            L([("bound",bound)],select_view(V("bound"))))))
    return {"visual.clinical.morphology":{"parameters":["request"],"body":body}}


def clinical_decoder_binding(namespace, mechanism, clinical, inputs, reply):
    """Retain the actual local decoder binding, not a quality certificate."""
    digest = lambda domain, value: {"op":"digest","domain":domain,"value":value}
    return T(Q("eq",clinical,C(None)),C(None),Require(Both(
        Q("eq",G(reply,"/namespace"),C(namespace)),Q("eq",G(reply,"/mechanism"),C(mechanism)),
        Q("eq",Len(G(reply,"/revision")),C(64)),Q("ne",G(reply,"/receipt",C(None)),C(None))),
        R(namespace=G(reply,"/namespace"),revision=G(reply,"/revision"),mechanism=G(reply,"/mechanism"),
            encodedInputDigest=digest("E01-clinical-typed-drawing-input/v1",inputs),
            decoderReceiptDigest=digest("E01-clinical-drawing-receipt/v1",G(reply,"/receipt")),
            proposalsDigest=digest("E01-clinical-drawing-native-proposals/v1",G(reply,"/result/values")),
            independentArtworkAcceptance=C("pending")),"actual-local-owned-drawing-decoder-for-clinical-materialization"))


def visual_knowledge_bindings(inputs):
    return [("visual_knowledge",Call("visual.knowledge",inputs))]

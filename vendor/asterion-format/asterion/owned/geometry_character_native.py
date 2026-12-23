"""Direct K01 native Character body and selected element reuse by the E03 producer."""
from __future__ import annotations

from ..knowledge_providers import Both,C,Call,G,I,L,Len,Merge,Program,Q,R,Require,T,V
from .geometry_surface_native import surface_policy
from .motion_native import (character_element_selection_set_function,character_scene_function,
    character_scene_supplement_function,editable_character_scene_function,retained_character_element_functions)
from .production_native import native_invocation,native_result,scoped_request,uuid_functions


def character_geometry_slots():
    """Compatible inputs share the exact K01 provider contracts with E04."""
    from .character_scene_cooperation import character_slot
    return [character_slot(),character_slot(frozen=True)]


def inherited_character_geometry_program(namespace,plan,operations):
    entries={key:operations[name] for key,name in plan["entries"].items()}
    limits=plan["surface_limits"]
    f=uuid_functions()
    # Pure portable terms shared with E04, with no E04 file/runtime dependency.
    from .character_scene_cooperation import character_diffuse_view_contract,invoke_character_cooperation
    f["motion.invoke-native-character-scene"]=invoke_character_cooperation()
    f["motion.invoke-editable-character-scene"]=invoke_character_cooperation(frozen=True)
    f["motion.read-native-character-scene"]=character_scene_function()
    f["motion.read-editable-character-scene"]=editable_character_scene_function()
    f["motion.compose-character-supplement"]=character_scene_supplement_function(limits)
    f.update(retained_character_element_functions())
    f["motion.compose-character-element-set"]=character_element_selection_set_function(limits["components"])
    def invoke(ident, **inputs):
        return G(native_invocation(namespace,entries[ident],R(**inputs)),"/result")
    rigged=I("/nativeCharacterScene");frozen=I("/nativeEditableCharacterScene");elements=I("/nativeCharacterElements")
    requested=G(I(""),"/nativeCharacterPortableView",C(None))
    chosen=V("character")
    source=G(chosen,"/nativeCharacterSource")
    signed_default=G(source,"/defaultConventionalDiffuseView",C(None))
    offered=T(Q("ne",requested,C(None)),requested,T(Q("eq",elements,C(None)),signed_default,C(None)))
    projection=Q("ne",offered,C(None))
    # The projected GLB is intentionally not an authoritative replacement
    # for E03's exact editable native mesh. Only the K01 owner's same signed
    # candidate may supply the separately verified conventional view.
    portable=V("portable")
    view=G(portable,"/result")
    signed=G(view,"/source")
    validator=T(Q("ne",signed_default,C(None)),C("character.surface.export-measured-frozen-diffuse"),
        T(Q("eq",G(source,"/ownerAdjustedFrozenGeometry"),C(True)),
        C("character.surface.export-adjusted-reconstruction"),C("character.surface.export-editable-reconstruction")))
    portable_view=L([
        ("projectionScope",Require(Both(Q("eq",rigged,C(None)),Q("eq",elements,C(None)),
            Q("eq",G(offered,"/namespace"),G(source,"/namespace")),Q("eq",G(offered,"/revision"),G(source,"/revision")),
            Q("ne",G(offered,"/revision"),C("self")),Q("eq",G(offered,"/operation"),validator)),
            C(True),"bounded diffuse export choice must belong to the same frozen K01 and original or adjusted scene")),
        ("portable",{"op":"native.invoke","request":scoped_request(offered,operation=validator,
            expectedProfile=C("K01"),expectedRequiredContract=C(character_diffuse_view_contract()),
            inputs=R(request=R(candidateDigest=G(source,"/candidateDigest"))))}),
    ],Require(Both(Q("eq",G(portable,"/namespace"),G(source,"/namespace")),
        Q("eq",G(portable,"/revision"),G(source,"/revision")),
        Q("eq",G(view,"/state"),C("conventional-diffuse-view-independently-reopened")),
        Q("eq",G(view,"/nativeExactBodyChanged"),C(False)),Q("eq",G(view,"/canonicalMutation"),C(False)),
        Q("eq",G(view,"/empiricalAcceptance"),C("pending")),
        Q("eq",G(signed,"/candidateDigest"),G(source,"/candidateDigest")),
        Q("eq",G(signed,"/bindingGeometryDigest"),G(source,"/bindingGeometryDigest")),
        Q("eq",G(signed,"/attachmentCorrespondenceDigest"),G(source,"/attachmentCorrespondenceDigest")),
        Q("eq",G(view,"/artifact/mime"),C("model/gltf-binary")),
        Q("eq",G(view,"/verification/decodedDerivedMeshIsNotAuthoritativeGeometry"),C(True))),
        R(encoded=G(view,"/artifact"),proof=G(view,"/verification"),source=signed),
        "exact owner-granted projection is independently reopened and bounded for this unchanged native candidate"))
    policy=C(surface_policy(plan["surface_preparation"]))
    allowed_elements=["asterion.e04-k01-native-element-selection/1","asterion.e04-k01-native-element-selection-set/1"]
    def result_for(preview):
        settings={**plan,"kind":"native-character-diffuse-view"} if preview else plan
        return native_result("E03",namespace,settings,payload=Merge(V("asset"),R(nativeStateRetained=C(True),
                conventionalPurpose=C("bounded-unlit-diffuse-preview" if preview else "editable-interchange"),
                reconstructionStatus=C("direct-editable-Character-source"),independentGeometryVerification=C("pending-qualification"))),
            construction=R(asset=V("asset"),surfaceSourceAsset=V("original"),surfaceProducer=C(plan["operation"]),
                surfacePreparation=R(state=C("native-source-retained-without-conventional-UV-reparameterization"))
                    if preview else G(V("prepared"),"/observations"),
                surfaceRequirements=V("requirements"),exportVerification=V("observed"),
                openDepthEvidence=G(V("original"),"/originalOpenDepthEvidence",C(None)),
                rigRequirements=C({"components":[],"jointAnchors":[],"poses":[]}),nativeCharacterSource=source,
                nativeCharacterSupplements=G(chosen,"/nativeCharacterSupplements",C([])),depthSources=C([]),
                receiverTrainingRequired=C(False),canonicalMutation=C(False),learnedProposalUsed=C(False),
                epistemic=C("direct native Character inheritance; original authority remains with K01"),empiricalAcceptance=C("pending")),
            encoded=V("encoded"),format_="glb",medium="media:mesh",acquisition_state=C("direct_native_Character_candidate"))
    body=L([
        ("select",Require(Q("ne",Q("eq",rigged,C(None)),Q("eq",frozen,C(None))),C(True),
            "select exactly one independent measured-rig or frozen K01 source")),
        ("body",T(Q("ne",rigged,C(None)),Call("motion.read-native-character-scene",rigged),
            Call("motion.read-editable-character-scene",frozen))),
        ("character",T(Q("eq",elements,C(None)),V("body"),
            Call("motion.compose-character-element-set",V("body"),Require(Q("in",G(elements,"/schema"),C(allowed_elements)),
                elements,"selected independent owner-bound Character elements, not raw replacement geometry")))),
        ("exact",Require(Both(Q("ne",G(source,"/namespace"),C(namespace)),Q("eq",G(source,"/receiverTrainingRequired"),C(False)),
            Q("gt",Len(G(chosen,"/components")),C(0)),
            Q("le",Len(G(chosen,"/components")),C(limits["components"])),
            Q("le",Len(G(chosen,"/joints")),C(limits["joints"])),
            Q("le",Len(G(chosen,"/materials")),C(limits["materials"]))),C(True),
            "actual immutable K01 native geometry, surface appearance and articulation are directly consumable by E03")),
        ("original",Merge(chosen,R(lengthUnit=C("m")))),
        ("prepared",T(projection,C(None),{"op":"geometry.prepare-retained-surface","asset":V("original"),"policy":policy})),
        ("asset",T(projection,V("original"),Require(Both(Q("eq",G(V("prepared"),"/state"),C("prepared")),
            Q("eq",G(V("prepared"),"/ownedGeometryRefitted"),C(False))),G(V("prepared"),"/asset"),
            "actual Character geometry must reopen without remeshing, skin replacement or receiver fitting"))),
        ("requirements",T(projection,G(V("original"),"/surfaceConstruction",C(None)),G(V("prepared"),"/requirements"))),
        ("projection",T(projection,portable_view,C(None))),
        ("encoded",T(projection,G(V("projection"),"/encoded"),invoke("export",media=V("asset")))),
        ("decoded",invoke("export_decode",bytes=G(V("encoded"),"/bytes"))),
        ("pinned",Require(Q("eq",G(V("encoded"),"/sha256"),G(V("decoded"),"/sourceSha256")),C(True),
            "exact conventional bytes of the direct K01 native result")),
        ("observed",T(projection,Require(Both(
            Q("eq",Len(G(V("decoded"),"/parts")),Len(G(V("asset"),"/components"))),
            Q("eq",Len(G(V("decoded"),"/skins")),C(0)),
            Q("eq",Len(G(V("decoded"),"/animations")),C(0)),
            Q("eq",G(V("decoded"),"/document/extras/asterionViewScope"),
                C("static unlit linear diffuse only; see original-bound face evidence"))),
            R(state=C("verified-independent-source-face-projection"),sourceSha256=G(V("decoded"),"/sourceSha256"),
                source=G(V("projection"),"/source"),scope=G(V("projection"),"/proof"),
                conventionalMeshEqualsNativeEditableTopology=C(False),nativeEditableStateRetained=C(True)),
            "reopen the exact conventional owner projection rather than calling it edit-equivalent"),
            L([("verification",{"op":"geometry.verify-export","asset":V("asset"),"decoded":V("decoded"),
                "requirements":V("requirements"),"policy":policy,
                "openDepthEvidence":G(V("original"),"/originalOpenDepthEvidence",C(None))})],
                Require(Q("eq",G(V("verification"),"/state"),C("verified-structure")),
                    V("verification"),"actual inherited editable structure and rig must survive independent conventional reopening")))),
    ],T(projection,result_for(True),result_for(False)))
    return Program(body,f)

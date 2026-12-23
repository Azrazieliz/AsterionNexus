"""Port independently admitted K01 elements without generating ownership tags."""
from ..knowledge_providers import (At, Both, C, Call, Entries, Filter, G, I, L, Len, List, Map, Merge, Obj, Q, R, Require, T, V,
    Z, fail, ordinary_contract, Program)
from .knowledge_reconstruction_native import All, G as optional_get
from .construction_native import kind_is
from .production_native import scoped_request
from .resolver_native import const, get

OPERATION="character.element.measured"
STANDALONE_OPERATION="character.element.standalone-clothing"
STANDALONE_CATALOG="/payload/data/character/standaloneClothingAcquisition/independentElements"
ROLES=("clothing","weapons","equipment")


def element_contract():
    return ordinary_contract("character","measured-element",["element","dimension"],
        ["native","source","bodyRequired","receiverTrainingRequired","canonicalMutation","spatiallySelectable","rigAcquisition"],
        nullable=["rigAcquisition"])


def standalone_element_contract():
    return ordinary_contract("character","standalone-clothing-element",["element","dimension"],
        ["native","source","bodyRequired","receiverTrainingRequired","canonicalMutation","spatiallySelectable","rigAcquisition"],
        nullable=["rigAcquisition"])


def prepare_plate_bitmap_rows(rows,authorized,occupied,register,remaining,*,slot_schema="asterion.original-equipment-plate-png-slot/1"):
    if type(remaining) is not int or not 0<=remaining<=64<<20:
        fail("unscoped_creator_element_bitmaps","Use an explicit bounded aggregate original plate bitmap grant")
    if not isinstance(rows,list) or not 1<=len(rows)<=128:
        fail("unscoped_creator_element_bitmaps","Each externally stored bitmap must have one signed independent authored layer slot")
    prepared=[];layers=set()
    required_fields={"layer","evidenceRoot","sha256","encodedBytes","width","height","source"}
    handle_fields=("namespace","revision","object")
    flags=("lease","lease_epoch","generation","selector","binding")
    for row in rows:
        if not isinstance(row,dict) or set(row)!=required_fields:
            fail("unscoped_creator_element_bitmaps","Each bitmap needs exact source, immutable SHA-256, extent, ownership and size")
        root,sha,layer,size=(row[k] for k in ("evidenceRoot","sha256","layer","encodedBytes"))
        handle=row["source"]
        if (not isinstance(layer,str) or not 1<=len(layer)<=256 or layer in layers
                or not isinstance(root,str) or root not in authorized or root in occupied
                or not isinstance(sha,str) or len(sha)!=64 or any(c not in "0123456789abcdef" for c in sha) or sha in occupied
                or type(size) is not int or not 24<=size<=remaining
                or any(type(row[k]) is not int or not 1<=row[k]<=16384 for k in ("width","height"))
                or row["width"]*row["height"]>67108864
                or not isinstance(handle,dict) or set(handle)-set(handle_fields+flags)
                or any(not isinstance(handle.get(k),str) or not handle[k] for k in handle_fields)
                or handle["revision"]=="self" or not handle["object"].startswith(handle["namespace"]+":")):
            fail("unscoped_creator_element_bitmaps","Bitmap must be a distinct admitted original and fit the aggregate byte grant")
        lane=tuple(handle[k] for k in handle_fields)
        if lane in occupied:
            fail("unscoped_creator_element_bitmaps","A plate backing image cannot reuse another acquisition evidence lane")
        remaining-=size;layers.add(layer);occupied.update((root,sha,lane))
        register(handle,sha,root)
        slot={k:row[k] for k in required_fields-{"layer","source"}}
        slot["schema"]=slot_schema
        prepared.append({"layer":layer,"handle":{k:handle[k] for k in handle_fields+flags if handle.get(k) is not None},
            "slot":slot})
    return prepared,remaining


def prepare_elements(raw,scope,authorized,occupied,register,maximum_bitmap_bytes=0):
    if raw is None:
        return []
    if not isinstance(raw,dict) or not raw or len(raw)>256:
        fail("unscoped_creator_elements","Choose existing independently observed Character elements")
    pose=scope["registeredPose"]
    if len(pose)!=64 or any(ch not in "0123456789abcdef" for ch in pose):
        fail("unscoped_creator_elements","An independently observed element must bind the exact signed Character rest pose")
    required={"evidenceRoot","candidateDigest","source","pointer"}
    def pin(row):
        root,sha=row["evidenceRoot"],row["candidateDigest"]
        if (not isinstance(root,str) or root not in authorized or root in occupied
                or not isinstance(sha,str) or len(sha)!=64 or any(c not in "0123456789abcdef" for c in sha) or sha in occupied):
            fail("unscoped_creator_elements","Use distinct previously authorized element sources with exact result digests")
        handle=row["source"]
        keys=("namespace","revision","object")
        flags=("lease","lease_epoch","generation","selector","binding")
        if (not isinstance(handle,dict) or any(not isinstance(handle.get(k),str) or not handle[k] for k in keys)
                or handle["revision"]=="self" or not handle["object"].startswith(handle["namespace"]+":")):
            fail("unscoped_creator_elements","An independently observed element's immutable source handle is required")
        lane=tuple(handle[k] for k in keys)
        if lane in occupied:
            fail("unscoped_creator_elements","An element source witness cannot fill another evidence lane")
        pointer=row["pointer"]
        if not isinstance(pointer,str) or not 8<=len(pointer.encode("utf-8"))<=512 or not (pointer=="/payload" or pointer.startswith("/payload/")):
            fail("unscoped_creator_elements","Read the actually retained independent extraction result from the source payload")
        occupied.update((root,sha,lane))
        register(handle)
        return {"source":{k:handle[k] for k in keys+flags if handle.get(k) is not None},
            "pointer":pointer,"evidenceRoot":root,"candidateDigest":sha}
    remaining=maximum_bitmap_bytes
    result=[]
    for owner,row in raw.items():
        if (not isinstance(owner,str) or not 1<=len(owner)<=256 or not isinstance(row,dict)
                or set(row)-{"illustration"}!=(required|{"role"}) or row["role"] not in ROLES):
            fail("unscoped_creator_elements","Independent elements need an exact signed identity and owner-assigned Character role")
        source=pin(row)
        illustration=row.get("illustration")
        if "illustration" in row:
            if not isinstance(illustration,dict) or set(illustration)-{"originalBitmapLayers"}!=required:
                fail("unscoped_creator_elements","An optional independent illustration must have its own exact original evidence pin")
            declared=illustration.get("originalBitmapLayers")
            if "originalBitmapLayers" in illustration and declared is None:
                fail("unscoped_creator_element_bitmaps","An admitted bitmap list cannot be null")
            illustration=pin(illustration)
            if declared is not None:
                illustration["originalBitmapLayers"],remaining=prepare_plate_bitmap_rows(declared,authorized,occupied,register,remaining)
        result.append(dict(source,owner=owner,role=row["role"],illustration=illustration))
    return result


def _query_pinned_element(grant):
    handle=G(grant,"/source")
    return {"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
        id=get(handle,"/object"),pointer=G(grant,"/pointer"))}


def _single_element_record(page, code):
    return G(At(Require(Both(Q("eq",G(page,"/complete"),C(True)),
        Q("eq",Len(G(page,"/records")),C(1))),G(page,"/records"),code),C(0)),"/value")


def materialize_plate_bitmaps(plate,grant):
    """Exact signed replacement of enrolled external slots, never a vector rerender."""
    selected=V("bitmapLanes")
    layer=V("authoredLayer")
    config=V("bitmapConfig")
    slot=G(config,"/slot")
    pin=G(config,"/handle")
    size=G(slot,"/encodedBytes")
    entry=V("bitmapEntry")
    original=V("bitmapOriginal")
    bitmap=V("bitmapBytes")
    layer_match=lambda source: Q("eq",optional_get(source,"/id",None),G(config,"/layer"))
    native_layers=optional_get(plate,"/layers",[])
    lookup=Filter(V("verifiedBitmapLanes"),Q("eq",G(V("item"),"/layer"),optional_get(layer,"/id",None)))
    unchanged_vector_fields=Obj(Filter(Entries(layer),Q("ne",At(V("item"),C(0)),C("registeredBitmapSource"))))
    insert_bitmap=L([("bitmapEntry",At(V("matchingBitmaps"),C(0)))],
        Merge(unchanged_vector_fields,R(registeredBitmap=G(entry,"/bitmap"))))
    replaced=L([("matchingBitmaps",lookup)],T(Q("eq",Len(V("matchingBitmaps")),C(0)),layer,insert_bitmap))
    verification=L([
        ("layerMatches",Filter(native_layers,layer_match(layer),"authoredLayer")),
        ("authored",At(Require(Q("eq",Len(V("layerMatches")),C(1)),V("layerMatches"),
            "exact-signed-independent-bitmap-layer-identity"),C(0))),
        ("permission",Require(Both(Q("eq",G(V("authored"),"/registeredBitmapSource"),slot),
            Q("eq",optional_get(V("authored"),"/registeredBitmap",None),C(None))),
            C(True),"exact-authored-original-bitmap-slot-not-a-replacement-for-native-art")),
        ("info",G({"op":"native.query","request":scoped_request(pin,operation=const("resourceInfo"),
            id=get(pin,"/object"))},"/info")),
        ("bounded",Require(Both(Q("eq",G(V("info"),"/size"),size),Q("eq",G(V("info"),"/mime"),C("image/png")),
            Q("eq",G(V("info"),"/sha256"),G(slot,"/sha256"))),C(True),"enrolled-original-bitmap-mime-size-and-digest-before-read")),
        ("bitmapOriginal",Call("read_bounded_animation_original",pin,size)),
        ("bitmapBytes",G(original,"/bytes")),
    ],Require(Both(Q("eq",G(original,"/metadata/size"),size),Q("eq",G(original,"/metadata/mime"),C("image/png")),
        Q("eq",G(original,"/resourcePin/sha256"),G(slot,"/sha256")),
        Q("eq",{"op":"bytes.sha256","bytes":bitmap},G(slot,"/sha256"))),
        R(layer=G(config,"/layer"),bitmap=R(schema=C("asterion.registered-original-plate-png/1"),mime=C("image/png"),
            bytes=G(bitmap,"/nativeBytes"),sha256=G(slot,"/sha256"),width=G(slot,"/width"),height=G(slot,"/height")),
            provenance=R(layer=G(config,"/layer"),source=G(original,"/resourcePin"),evidenceRoot=G(slot,"/evidenceRoot"),
                originalEncodedBytes=size,originalSha256=G(slot,"/sha256"),reencoded=C(False))),
        "complete-exact-private-png-resource-bytes"))
    return L([("bitmapLanes",optional_get(grant,"/originalBitmapLayers",[]))],T(Q("eq",Len(selected),C(0)),
        R(native=plate,provenance=C([])),L([("verifiedBitmapLanes",Map(selected,verification,"bitmapConfig"))],
            R(native=Merge(plate,R(layers=Map(native_layers,replaced,"authoredLayer"))),
                provenance=Map(V("verifiedBitmapLanes"),G(V("item"),"/provenance"))))))


def _element_plate(grant, owner, scope, mesh, mesh_digest):
    # The independent exact original retains its editable vectors, optional
    # embedded signed still-PNG layer, palette and legend. Arbitrary external
    # media refs and a raster-only substitute for the plate are rejected.
    evidence=V("plate_record")
    original=G(evidence,"/illustration")
    materialized=V("materializedPlate")
    native=V("verifiedPlate")
    predicate=Both(
        Q("eq",G(evidence,"/schema"),C("asterion.character-independent-element-illustration/1")),
        Q("eq",G(evidence,"/elementIdentity"),owner),
        Q("eq",G(evidence,"/characterForm"),G(scope,"/canonicalForm")),
        Q("eq",G(evidence,"/registeredPoseSha256"),G(scope,"/registeredPose")),
        Q("eq",G(evidence,"/sourceKind"),C("independently-authored-native-illustration")),
        Q("eq",G(evidence,"/bodyGeometryIncluded"),C(False)),
        Q("eq",G(evidence,"/canonicalMutation"),C(False)),
        Q("eq",G(grant,"/candidateDigest"),{"op":"digest","domain":"K01-retained-independent-element-illustration/v1","value":evidence}))
    registration=optional_get(evidence,"/measuredRegistration",None)
    links=T(Q("eq",registration,C(None)),C([]),Require(
        Q("eq",G(registration,"/meshCandidateDigest"),mesh_digest),
        {"op":"geometry.observe-independent-element-links","mesh":mesh,"plate":native,"request":registration},
        "exact-measured-element-plate-links-authorized-for-same-3D-source"))
    return L([("plate_page",_query_pinned_element(grant)),
        ("plate_record",_single_element_record(V("plate_page"),"one-actual-independently-retained-element-illustration")),
        ("validatedPlate",Require(predicate,original,"exact-independent-element-illustration-identity-form-and-rest-pose")),
        ("materializedPlate",materialize_plate_bitmaps(V("validatedPlate"),grant)),
        ("verifiedPlate",{"op":"media.verify-independent-element-plate","native":G(materialized,"/native")})],
        R(native=native,links=links,originalBitmapProvenance=G(materialized,"/provenance"),
            nativeDigest={"op":"digest","domain":"K01-verified-portable-element-plate/v1","value":native},
            source=R(**{key:G(grant,"/source/"+key) for key in ("namespace","revision","object")}),
            originalEvidenceRoot=G(grant,"/evidenceRoot"),
            originalCandidateDigest=G(grant,"/candidateDigest")))


def native_element_selectable(native, detached=False):
    world=Both(Q("in",G(native,"/space"),C(["world","rig-bind-world"])),
        Q("in",optional_get(native,"/transform",None),C([None,[[1,0,0,0],[0,1,0,0],[0,0,1,0],[0,0,0,1]]])))
    no_unproved_skin=T(detached,Q("eq",Len(optional_get(native,"/weights",[])),C(0)),C(True))
    catalog=optional_get(native,"/materials",[])
    own_material=optional_get(native,"/material",None)
    inline=kind_is(own_material,"object")
    count=Z("add",Len(catalog),T(inline,C(1),C(0)))
    slot=lambda v:T(kind_is(v,"integer"),Both(Q("ge",v,C(0)),Q("lt",v,count)),C(False))
    faces=optional_get(native,"/faceMaterials",[])
    use_material=Both(Q("gt",count,C(0)),T(Q("gt",Len(faces),C(0)),
        Both(Q("eq",Len(faces),Len(G(native,"/faces"))),All(faces,slot(V("item")))),
        T(inline,C(True),slot(own_material))))
    return Both(world,no_unproved_skin,use_material)


def standalone_material_signature(mesh):
    """Compare actual per-face material records, not fragile local ordinals.

    Isolating a garment can compact its material table. The original fabric,
    texture and physical material records must still be identical on each
    face even when the local slot number changes.
    """
    digest=lambda value:{"op":"digest","domain":"K01-standalone-garment-material/v1","value":value}
    material=optional_get(mesh,"/material",None)
    entries=Map(optional_get(mesh,"/materials",[]),
        R(name=optional_get(V("item"),"/id",optional_get(V("item"),"/name",None)),digest=digest(V("item"))))
    slots=Concat(entries,T(kind_is(material,"object"),List(R(name=C(None),digest=digest(material))),C([])))
    def at_slot(value):
        matching=Filter(V("garmentSlots"),Q("eq",G(V("candidate"),"/name"),value),"candidate")
        return T(kind_is(value,"integer"),G(At(V("garmentSlots"),value),"/digest"),
            T(kind_is(value,"string"),G(At(Require(Q("eq",Len(matching),C(1)),matching,
                "actual-named-garment-material-slot"),C(0)),"/digest"),
                T(kind_is(value,"object"),digest(value),C(None))))
    assignments=optional_get(mesh,"/faceMaterials",[])
    return L([("garmentSlots",slots),("garmentAssignments",assignments)],
        T(Q("gt",Len(V("garmentAssignments")),C(0)),Map(V("garmentAssignments"),at_slot(V("item"))),
            List(at_slot(material))))


def acquire_measured_elements(raw,prepared,bare_key,authorized,occupied,register,depth_policy,existing,*,retain_candidate=False,measured_body=False):
    """Compile the existing controlled-pair acquisition before the final Character exists.

    The narrowly enrolled body case uses the same original readers and native
    membership machinery, not a converted guessed body or an existing K01.
    """
    if raw is None:
        return [],{}
    if measured_body:
        if not isinstance(raw,dict) or set(raw)!={"equippedMetricScope","controlledMembership","minimumDepth"} or retain_candidate:
            fail("unscoped_creator_measured_body","Select exactly one separate fitted original equipped surface and measured body policy")
        raw={"measured-body":raw}
    if not isinstance(raw,dict) or not raw or len(raw)>256:
        fail("unscoped_creator_elements","Bind each named independent element to its own measured source configuration")
    from ..knowledge_character_metric_surface import compile_metric_surface, creator_metric_roster
    from ..knowledge_character_membership import prepare_membership, membership_program_functions
    bare=prepared[bare_key]["scope"]
    grants, functions=[],{}
    known={row["owner"] for row in existing}
    for ordinal,(owner,row) in enumerate(raw.items()):
        if not measured_body and (not isinstance(owner,str) or not 1<=len(owner)<=256 or owner in known or not isinstance(row,dict)
                or set(row)!={"role","equippedMetricScope","controlledMembership","minimumDepth"} or row["role"] not in ROLES):
            fail("unscoped_creator_elements","Use one existing named element and an explicit measured evidence contract")
        if not isinstance(row["equippedMetricScope"],str) or row["equippedMetricScope"] not in prepared or row["equippedMetricScope"]==bare_key:
            fail("unscoped_creator_elements","Use a separate equipped original metric scope, not the bare mesh")
        equipped=prepared[row["equippedMetricScope"]]
        state=equipped["scope"]
        if any(state[key]!=bare[key] for key in ("canonicalIdentity","canonicalForm","component","frame","registeredPose")):
            fail("unscoped_creator_elements","Bare and equipped measurements must have the same registered Character pose and frame")
        # The owner-specified name is not a new identity allocation. The signed
        # original paired witness and optional detached source must name it.
        membership=row["controlledMembership"]
        if not isinstance(membership,dict):
            fail("unscoped_creator_elements","Actual controlled same-pose membership policy is required")
        body_policy=membership.get("independentBody")
        if measured_body and (not isinstance(body_policy,dict) or any(body_policy.get(key) is not None
                for key in ("rigBinding","retainedAppearance","glb","localAttachmentGlb"))
                or any(prepared[source]["request"]["components"][0].get("retainObservedCharacterPatch") is not True
                       for source in (bare_key,row["equippedMetricScope"]))):
            fail("unscoped_creator_measured_body","Genesis admits only separately reopened original open surfaces and measured geometry composition")
        if measured_body:
            incompatible_mode=membership.get("element") is not None or membership.get("independentEquipment") is not None
        else:
            incompatible_mode=(membership.get("element")!={"kind":row["role"],"name":owner}
                or not membership.get("independentEquipment") or body_policy is not None or membership.get("bareCounterpart") is not None)
        if (incompatible_mode or membership.get("registeredPoseSha256")!=bare["registeredPose"]
                or membership.get("component")!=bare["component"]
                or membership.get("bareConfigurationSha256")!=bare.get("registeredConfigurationSha256")
                or membership.get("equippedConfigurationSha256")!=state.get("registeredConfigurationSha256")):
            fail("unscoped_creator_elements","Controlled pairs must bind this exact named element and distinct bare/equipped configurations")
        from ..knowledge_providers import finite
        near=finite(row["minimumDepth"])
        if not 0<near:
            fail("unscoped_creator_elements","Exact calibrated original first-hit plane is required")
        identity={"identity":{"canonicalForm":bare["canonicalForm"]}}
        if not measured_body:
            identity[row["role"]]={owner:{"elementIdentity":owner}}
        p,pairs,_,_=prepare_membership(membership,identity,authorized,{v for v in occupied if isinstance(v,str)}, {})
        p["creatorMetricMinimumDepth"]=near
        detached=(p.get("independentEquipment") or {}).get("detachedOriginal")
        def enroll(handle,*roots,sha=None):
            key=tuple(handle[k] for k in ("namespace","revision","object"))
            if key in occupied or any(root in occupied for root in roots):
                fail("unscoped_creator_elements","Equipped, bare, rig, appearance and measurement sources must remain independent")
            occupied.add(key)
            occupied.update(roots)
            register(handle,sha)
        for original in equipped["originals"]:
            enroll(original,original["sha256"],original["evidenceRoot"],sha=original["sha256"])
        equipped_roster,_=creator_metric_roster(equipped)
        original_handles={tuple(row[k] for k in ("namespace","revision","object")) for row in equipped["originals"]}
        for pin in equipped_roster:
            if tuple(pin["handle"][k] for k in ("namespace","revision","object")) in original_handles:
                continue
            roots=tuple(pin[k] for k in ("evidenceRoot","sha256") if pin.get(k) is not None)
            enroll(pin["handle"],*roots,sha=pin.get("sha256"))
        used_world=set()
        for original in equipped["originals"]:
            for root,anchor in original.get("frameRegistration",{}).get("worldCaptures",{}).items():
                exact=(root,anchor["sourceMediaSha256"],*(anchor[k] for k in ("namespace","revision","object")))
                if exact in used_world:
                    continue
                if root in occupied or anchor["sourceMediaSha256"] in occupied:
                    fail("unscoped_creator_elements","Equipped calibration originals cannot be reused in another acquisition lane")
                occupied.update((root,anchor["sourceMediaSha256"]));used_world.add(exact)
        for pair in pairs:
            enroll(pair["witness"],pair["evidenceRoot"])
            for key in ("bare","equipped"):
                source=pair[key]
                enroll(source,source["sourceRoot"],source["captureRoot"],source["sha256"],sha=source["sha256"])
        if detached:
            enroll(detached["witness"],detached["evidenceRoot"],detached["sourceMediaSha256"],detached["nativeElementSha256"])
        # All geometry functions are identical to the already emitted
        # bare metric solver. Inline only the equipped solver body with
        # its explicit (not caller-selectable) scope.
        operation, namespace, poisson=depth_policy
        eq_key=row["equippedMetricScope"]
        equipped_program=compile_metric_surface(namespace,operation,{eq_key:equipped},poisson,
            allow_fit_face_study=False,request_scope=C(eq_key))
        lane="body" if measured_body else "equipment"
        names={k:f"creator.{lane}.{ordinal}.{k}" for k in membership_program_functions(p,pairs)}
        def bind_names(value):
            if isinstance(value,dict):
                return {k:names.get(v,v) if k=="name" and value.get("op")=="call" and isinstance(v,str) else bind_names(v) for k,v in value.items()}
            if isinstance(value,list):
                return [bind_names(v) for v in value]
            return value
        readers=membership_program_functions(p,pairs)
        functions.update({names[key]:bind_names(value) for key,value in readers.items()})
        fit_pair=next(pair for pair in pairs if pair["partition"]=="fit")
        req=R(frame=C(bare["frame"]),component=C(bare["component"]))
        fitted=V("measuredElement")
        native=G(fitted,"/native")
        request=Merge(req,R(composeIndependentEquipment=C(not measured_body),composeIndependentBody=C(measured_body),
            reconstructBareBodyCounterpart=C(measured_body and "bareCounterpart" in p),
            membershipPairs=Call(names["hull.membership.all"],req),
            reuseDetachedEquipment=C(detached is not None),detachedEquipmentOriginal=Call(names["hull.membership.detached"],req) if detached else C(None)))
        if measured_body:
            output=fitted
        elif retain_candidate:
            output=R(candidate=fitted,candidateDigest={"op":"digest","domain":"K01-retained-independent-element/v1","value":fitted},
                empiricalAcceptance=C("pending"),canonicalMutation=C(False))
        else:
            output=R(element=C(owner),role=C(row["role"]),native=native,source=C(fit_pair["witness"]),evidenceRoot=C(fit_pair["evidenceRoot"]),
              sourceDigest={"op":"digest","domain":"K01-creator-controlled-element/v1","value":fitted},
              acquisition=Merge(fitted,R(native=C(None))),canonicalMutation=C(False),independent2DAcquired=C(False),
              illustration=C(None),appliedToCharacterBody=C(False),e04Selectable=native_element_selectable(native,C(bool(detached))))
        grants.append(L([("equippedCandidate",equipped_program["body"]),
            ("measuredElement",{"op":"geometry.extract-character-metric-equipment","bare":V("metric"),
                "equipped":V("equippedCandidate"),"request":request,"policy":C(p)})],output))
    return grants,functions


def prepare_element_skin(raw,bare,authorized,occupied,register,body_policy,known):
    """Enroll garment pose measurements without substituting body evidence."""
    if raw is None:
        return []
    if (not isinstance(raw,dict) or not raw or len(raw)>256 or body_policy is None):
        fail("unscoped_creator_elements","Independently articulated elements require the actual signed measured Character rig")
    specs=[]
    for owner,row in raw.items():
        if (owner not in known or not isinstance(row,dict)
                or set(row)-{"partialSurface","observedRigidRegions","jointSupport"}!={"restElementDigest","equippedConfigurationSha256","captures"}):
            fail("unscoped_creator_elements","An exact independent existing element must be selected for separately measured deformation")
        def sha(value):
            if not isinstance(value,str) or len(value)!=64 or any(c not in "0123456789abcdef" for c in value):
                fail("unscoped_creator_elements","Pose captures require exact original and control digests")
            return value
        rest=sha(row["restElementDigest"]);config=sha(row["equippedConfigurationSha256"])
        if config==bare["registeredConfigurationSha256"]:
            fail("unscoped_creator_elements","Do not relabel observed clothing poses as original bare anatomy")
        palettes=row.get("jointSupport")
        if (("jointSupport" in row or "observedRigidRegions" not in row) and
                (not isinstance(palettes,(dict,list)) or not palettes or
                 isinstance(palettes,dict) and "jointSupportSearch" not in body_policy)):
            fail("unscoped_creator_elements","Bound palette candidates for the separately observed element")
        captures=row["captures"]
        if not isinstance(captures,list) or not 3<=len(captures)<=16:
            fail("unscoped_creator_elements","Enroll actual separate fit and held-out moving garment originals")
        views=[];pins={};poses=set()
        for capture in captures:
            if (not isinstance(capture,dict) or set(capture)-{"controlDigest"}!={"evidenceRoot","sourceMediaSha256","registeredPoseSha256","partition","witness"}
                    or capture["partition"] not in ("fit","heldout") or not isinstance(capture["evidenceRoot"],str)
                    or capture["evidenceRoot"] not in authorized):
                fail("unscoped_creator_elements","Each actual garment pose needs an authorized immutable independent original witness")
            names=("namespace","revision","object")
            witness=capture["witness"]
            if (not isinstance(witness,dict) or any(not isinstance(witness.get(k),str) or not witness[k] for k in names)
                    or witness["revision"]=="self" or not witness["object"].startswith(witness["namespace"]+":")):
                fail("unscoped_creator_elements","Pin the actual original garment observation record")
            key=tuple(witness[k] for k in names)
            pose=sha(capture["registeredPoseSha256"])
            control=sha(capture["controlDigest"]) if "controlDigest" in capture else None
            root=capture["evidenceRoot"];source=sha(capture["sourceMediaSha256"])
            source_pose=[p for p in body_policy["posePins"].values() if p["registeredPoseSha256"]==pose]
            if (pose in poses or len(source_pose)!=1 or source_pose[0]["role"]!=capture["partition"]
                    or any(v in occupied for v in (key,root,source))):
                fail("unscoped_creator_elements","Garment may use only an actual same-role Character pose and distinct original captures")
            occupied.update((key,root,source));poses.add(pose)
            register(witness)
            pins[root]={"sourceMediaSha256":source,"registeredPoseSha256":pose,"controlDigest":control,"partition":capture["partition"]}
            views.append({"handle":witness,"root":root})
        if sum(pin["partition"]=="fit" for pin in pins.values())<2 or not any(pin["partition"]=="heldout" for pin in pins.values()):
            fail("unscoped_creator_elements","Actual independent garment residual proof requires separate fit and held-out sources")
        partial=row.get("partialSurface")
        if "partialSurface" in row and (not isinstance(partial,dict) or set(partial)!={"schema","minimumQualifiedFaces","minimumQualifiedFractionPpm"}
                or partial.get("schema")!="asterion.character-observed-partial-element-skin/1"
                or type(partial.get("minimumQualifiedFaces")) is not int or not 1<=partial["minimumQualifiedFaces"]<=1048576
                or type(partial.get("minimumQualifiedFractionPpm")) is not int or not 1<=partial["minimumQualifiedFractionPpm"]<=1000000):
            fail("unscoped_creator_elements","Explicitly bound the eligible observed garment region before allowing partial articulation")
        rigid=row.get("observedRigidRegions")
        if "observedRigidRegions" in row:
            names={"schema","regions","maximumRegionFaces","minimumRestAnchorTwiceAreaSquareMetres",
                   "maximumObservedFaceRadiusMetres"}
            if (partial is None or not isinstance(rigid,dict) or set(rigid)!=names
                    or rigid["schema"]!="asterion.character-observed-rigid-element-regions/1"
                    or not isinstance(rigid["regions"],dict) or not 1<=len(rigid["regions"])<=128
                    or type(rigid["maximumRegionFaces"]) is not int or not 1<=rigid["maximumRegionFaces"]<=65536):
                fail("unscoped_creator_elements","Bound exact original garment panels and the independently supported rigid observation scope")
            for field,maximum in (("minimumRestAnchorTwiceAreaSquareMetres",4),("maximumObservedFaceRadiusMetres",2)):
                if type(rigid[field]) not in (int,float) or not 0<rigid[field]<=maximum:
                    fail("unscoped_creator_elements","An exact physical support extent is required for sparse calibrated garment observations")
            faces=set()
            for region,definition in rigid["regions"].items():
                if (not isinstance(region,str) or not region or len(region)>256
                        or not isinstance(definition,dict) or set(definition)!={"originalFaces","candidateJoints"}
                        or not isinstance(definition["originalFaces"],list)
                        or not 1<=len(definition["originalFaces"])<=rigid["maximumRegionFaces"]
                        or not isinstance(definition["candidateJoints"],list) or not 1<=len(definition["candidateJoints"])<=64
                        or any(type(j) is not int or not 0<=j<=65535 for j in definition["candidateJoints"])
                        or len(set(definition["candidateJoints"]))!=len(definition["candidateJoints"])):
                    fail("unscoped_creator_elements","Pin each independently measured garment region to exact scoped original triangles and candidate rig joints")
                for face in definition["originalFaces"]:
                    if type(face) is not int or not 0<=face<1048576 or face in faces:
                        fail("unscoped_creator_elements","A retained original triangle may be enrolled only once in sparse garment articulation")
                    faces.add(face)
                    if len(faces)>rigid["maximumRegionFaces"]:
                        fail("unscoped_creator_elements","Aggregate regional face grant exceeded")
        specs.append({"element":owner,"sources":views,"policy":{
            "schema":"asterion.character-independently-measured-element-rig/1","elementIdentity":owner,"elementRole":known[owner],
            "characterForm":bare["canonicalForm"],"registeredRestPoseSha256":bare["registeredPose"],
            "equippedConfigurationSha256":config,"restElementDigest":rest,"bodyGeometryDigest":body_policy["bindingGeometryDigest"],
            "bodyRigCatalogDigest":body_policy["rigCatalogDigest"],"jointSupport":palettes,"captures":pins,"fitting":body_policy,
            **({"partialSurface":partial} if partial is not None else {}),
            **({"observedRigidRegions":rigid} if rigid is not None else {})}})
    return specs


def measured_element_skin_function(specs):
    item=V("item");chosen=V("chosen");source=V("source");body=V("body");fitted=V("fitted");value=V("value")
    matches=Filter(C(specs),Q("eq",G(V("item"),"/element"),G(V("element"),"/element")))
    read=lambda pin: {"op":"native.query","request":scoped_request(G(pin,"/handle"),operation=const("get"),kind=const("objects"),
        id=get(G(pin,"/handle"),"/object"),pointer=C("/payload"))}
    read_all=Map(G(chosen,"/sources"),L([("reply",read(source)),("value",_single_element_record(V("reply"),"actual-signed-original-garment-pose-record"))],
         Require(Q("eq",G(value,"/evidenceRoot"),G(source,"/root")),value,"exact-frozen-garment-pose-root")),"source")
    native=G(fitted,"/native")
    partial=optional_get(fitted,"/partialNative",None)
    complete=Q("eq",G(fitted,"/state"),C("independently-observed-portable-element-skin"))
    ready=Q("eq",optional_get(body,"/state",None),C("exact-body-rig-bound-to-independently-measured-alternate-poses"))
    fit=L([("chosen",At(Require(Q("eq",Len(V("selected")),C(1)),V("selected"),"one-independent-skin-policy-per-retained-element"),C(0))),
           ("fitted",{"op":"geometry.bind-character-element-rig","element":V("element"),"body":body,
               "records":read_all,"policy":G(chosen,"/policy")})],
        Merge(V("element"),R(native=native,rigAcquisition=Merge(fitted,R(native=C(None),partialNative=C(None))),
            originalUnriggedRestNative=T(complete,G(V("element"),"/native"),C(None)),
            originalUnriggedRestSelectable=T(complete,G(V("element"),"/e04Selectable"),C(False)),
            observedArticulationNative=partial,
            observedArticulationSelectable=T(Q("eq",partial,C(None)),C(False),native_element_selectable(partial,C(False))),
            e04Selectable=T(complete,native_element_selectable(native,C(False)),G(V("element"),"/e04Selectable")))))
    return {"parameters":["element","body"],"body":L([("selected",matches)],T(Q("eq",Len(V("selected")),C(0)),V("element"),
        T(ready,fit,Merge(V("element"),R(rigAcquisition=R(
            state=C("unresolved-receiving-Character-rig-not-independently-supported"),
            originalRestPreserved=C(True),wholeBodyCollisionQualified=C(False),canonicalMutation=C(False)))))))}


def element_acquisition_function():
    grant,scope=V("grant"),V("scope")
    handle=G(grant,"/source")
    owner=G(grant,"/owner")
    record=V("observed")
    native=V("native")
    controlled=Q("eq",G(record,"/schema"),C("asterion.character-controlled-metric-element-acquisition/1"))
    # A separately authored, enrolled standalone garment is an independent
    # object in its own right. Reuse its exact native mesh without requiring
    # a worn/bare Character reconstruction or pretending a fit was observed.
    # The existing measured worn-element and detached correspondence paths
    # below retain their original semantics.
    standalone=Q("eq",G(record,"/schema"),C("asterion.character-detached-element-original/1"))
    pick=T(standalone,G(record,"/nativeElement"),T(controlled,G(record,"/native"),G(record,"/nativeEquipment")))
    geometry={"op":"geometry.isolate-element","native":pick,"owner":owner}
    detached=Q("eq",G(record,"/schema"),C("asterion.character-detached-element-reuse/1"))
    detached_or_original=T(standalone,C(True),detached)
    original_admission=Both(
        Q("eq",G(grant,"/role"),C("clothing")),Q("eq",G(record,"/elementIdentity"),owner),
        Q("eq",G(record,"/evidenceRoot"),G(grant,"/evidenceRoot")),
        Q("eq",G(record,"/nativeElementSha256"),{"op":"digest","domain":"K01-detached-element-native/1","value":pick}),
        Q("eq",G(pick,"/frame"),G(scope,"/frame")),Q("eq",G(pick,"/units"),C("m")),
        Q("eq",G(pick,"/space"),C("world")),Q("eq",G(pick,"/deformation"),C("final")),
        Q("eq",optional_get(pick,"/transform",None),C(None)))
    admitted=T(standalone,original_admission,T(controlled,Both(Q("eq",G(record,"/state"),C("independently-measured-character-element")),
        Q("eq",G(record,"/elementIdentity"),owner),Q("eq",G(record,"/elementRole"),G(grant,"/role")),
        Q("eq",G(record,"/exactNativeElementIsolationReopened"),C(True)),
        Q("eq",G(record,"/wholeElementCoverageCertified"),C(False)),Q("eq",G(record,"/unobservedCapsAdded"),C(False))),
        T(detached,Both(Q("eq",G(record,"/state"),C("independent-original-with-registered-worn-correspondence")),
            Q("eq",G(record,"/elementIdentity"),owner),Q("eq",G(record,"/originalNativeAttributesRetained"),C(True))),
        Both(Q("eq",G(record,"/schema"),C("asterion.character-independent-equipment-representation/1")),
            Q("eq",G(record,"/state"),C("independently-verified-observed-element-geometry")),
            Q("eq",G(record,"/existingEquipmentIdentity"),owner),Q("eq",G(record,"/exactNativeElementIsolationReopened"),C(True)),
            Q("eq",G(record,"/unobservedCapsAdded"),C(False))))))
    admitted=T(Q("eq",optional_get(grant,"/standaloneOnly",False),C(True)),
        Both(standalone,original_admission),admitted)
    original_faces=T(Q("eq",optional_get(pick,"/faces",None),C(None)),G(pick,"/triangles"),G(pick,"/faces"))
    return {"parameters":["grant","scope"],"body":L([
        ("page",_query_pinned_element(grant)),
        ("observed",_single_element_record(V("page"),"one-actual-independently-retained-element-extraction")),
        ("native",Require(Both(admitted,Q("eq",T(standalone,optional_get(record,"/canonicalMutation",False),G(record,"/canonicalMutation")),C(False)),
            Q("eq",G(record,"/characterForm"),G(scope,"/canonicalForm")),
            Q("eq",G(record,"/registeredPoseSha256"),G(scope,"/registeredPose")),
            Q("eq",G(grant,"/candidateDigest"),{"op":"digest","domain":"K01-retained-independent-element/v1","value":record})),
            geometry,"exact-independent-element-result-identity-form-and-rest-pose")),
        ("same",Require(Both(Q("eq",G(native,"/vertices"),G(pick,"/vertices")),
            Q("eq",G(native,"/faces"),T(standalone,original_faces,G(pick,"/faces"))),
            Q("eq",G(native,"/faceOwnership"),G(pick,"/faceOwnership")),
            Q("eq",optional_get(native,"/sourceFaces",None),optional_get(pick,"/sourceFaces",None)),
            Q("eq",optional_get(native,"/sourceVertexWeights",None),optional_get(pick,"/sourceVertexWeights",None)),
            Q("eq",optional_get(native,"/sourceVertexAuthorityDenominator",None),optional_get(pick,"/sourceVertexAuthorityDenominator",None)),
            Q("eq",optional_get(native,"/sourceFaceAuthority",None),optional_get(pick,"/sourceFaceAuthority",None)),
            Q("eq",G(native,"/isolation/bodyGeometryIncluded"),C(False)),
            Q("eq",G(native,"/isolation/owner"),owner),Q("eq",G(native,"/units"),C("m")),
            Q("eq",G(native,"/frame"),G(scope,"/frame"))),C(True),"element-reopen-excludes-foreign-geometry-and-preserves-original-buffer")),
        ("appearance",Require(T(standalone,Both(
            *[Q("eq",optional_get(native,"/"+field,None),optional_get(pick,"/"+field,None))
                for field in ("normals","tangents","uv","uvSets","texcoords","colors")],
            Q("eq",standalone_material_signature(native),standalone_material_signature(pick))),C(True)),
            C(True),"standalone-garment-original-appearance-preserved-across-material-slot-remap")),
        ("plate",T(Q("ne",G(grant,"/illustration"),C(None)),_element_plate(G(grant,"/illustration"),owner,scope,native,G(grant,"/candidateDigest")),C(None)))],
        R(element=owner,role=G(grant,"/role"),native=native,source=handle,evidenceRoot=G(grant,"/evidenceRoot"),
            sourceDigest=G(grant,"/candidateDigest"),canonicalMutation=C(False),
            independent2DAcquired=Q("ne",V("plate"),C(None)), illustration=V("plate"),appliedToCharacterBody=C(False),
            acquiredStandaloneOriginal=standalone,
            originalAppearancePreserved=T(standalone,V("appearance"),C(None)),
            wornCorrespondenceVerified=T(standalone,C(False),detached),
            e04Selectable=native_element_selectable(native,detached_or_original)))}


def portable_element_program(catalog_path="/payload/data/character/measuredMetricAcquisition/independentElements"):
    # The constructed closure binds the profile ID and the selected element
    # representation object. Both are in the new K01, not the E09 producer.
    profile=C({"nativeRef":"$profile"})
    return Program(L([
        ("profile",{"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),
            id=profile,pointer=C(catalog_path))}),
        ("catalog",G(At(Require(Both(Q("eq",G(V("profile"),"/complete"),C(True)),
            Q("eq",Len(G(V("profile"),"/records")),C(1))),G(V("profile"),"/records"),"actual-K01-measured-element-catalog"),C(0)),"/value")),
        ("choice",Filter(V("catalog"),Q("eq",G(V("item"),"/element"),I("/element")))),
        ("selected",At(Require(Both(Q("in",I("/dimension"),C(["2d","3d","3d-articulated-observed","3d-rest-original"])),Q("eq",Len(V("choice")),C(1))),
            V("choice"),"exact-independent-measured-element-selection"),C(0))),
        ("planar",Q("eq",I("/dimension"),C("2d"))),
        ("originalRest",Q("eq",I("/dimension"),C("3d-rest-original"))),
        # A partial fit keeps the complete original as the ordinary native
        # element. It does not duplicate that buffer in the signed catalogue.
        ("separateRest",optional_get(V("selected"),"/originalUnriggedRest",None)),
        ("alreadyFullRest",Both(
            Q("in",optional_get(V("selected"),"/rigAcquisition/state",None),
                C(["independently-observed-partial-element-skin","unresolved-insufficient-independent-element-surface-skin"])),
            Q("eq",optional_get(V("selected"),"/rigAcquisition/observedSurfaceScope/fullOriginalAvailable",False),C(True)),
            Q("eq",optional_get(V("selected"),"/rigAcquisition/canonicalMutation",None),C(False)),
            Q("eq",optional_get(V("selected"),"/rigAcquisition/bodyGeometryIncluded",None),C(False)))),
        ("observedArticulation",Q("eq",I("/dimension"),C("3d-articulated-observed"))),
        ("representation",T(V("planar"),Require(Q("eq",G(V("selected"),"/independent2DAcquired"),C(True)),
            G(V("selected"),"/illustration/object"),"independent-element-illustration-not-available"),
            T(V("observedArticulation"),Require(Both(Q("ne",optional_get(V("selected"),"/observedArticulation",None),C(None)),
                Q("eq",G(V("selected"),"/rigAcquisition/state"),C("independently-observed-partial-element-skin"))),
                G(V("selected"),"/observedArticulation/object"),"explicitly-selected-independently-observed-element-skin-subregion"),
                T(V("originalRest"),T(Q("ne",V("separateRest"),C(None)),G(V("separateRest"),"/object"),
                    Require(V("alreadyFullRest"),G(V("selected"),"/object"),"separately-admitted-original-unrigged-element-rest")),
                    G(V("selected"),"/object"))))),
        ("page",{"op":"native.query","request":R(operation=C("get"),kind=C("objects"),revision=C("self"),
            id=V("representation"),pointer=C("/payload"))}),
        ("original",G(At(Require(Both(Q("eq",G(V("page"),"/complete"),C(True)),
            Q("eq",Len(G(V("page"),"/records")),C(1))),G(V("page"),"/records"),"actual-independent-element-buffer"),C(0)),"/value")),
        # Construction already ran the actual raster and sealed the verified
        # vector digest. Reopening its exact signed closure needs a byte
        # identity check, never whole-canvas allocation on every clip.
        ("observedCorrespondence",T(V("observedArticulation"),G(V("original"),"/originalArticulationCorrespondence"),C(None))),
        ("observedAcquisition",T(V("observedArticulation"),Require(Both(
            Q("eq",G(V("selected"),"/observedArticulation/nativeDigest"),
                {"op":"digest","domain":"K01-independent-observed-element-articulation/v1",
                 "value":Obj(Filter(Entries(V("original")),Q("ne",At(V("item"),C(0)),C("semanticBindings"))))}),
            Q("eq",G(V("observedCorrespondence"),"/schema"),C("asterion.character-observed-element-articulation-correspondence/1")),
            Q("eq",G(V("observedCorrespondence"),"/originalRestElementDigest"),G(V("selected"),"/rigAcquisition/originalRestElementDigest")),
            Q("eq",G(V("observedCorrespondence"),"/originalTriangleWindingPreserved"),C(True)),
            Q("eq",Len(G(V("observedCorrespondence"),"/originalFaces")),Len(G(V("original"),"/faces"))),
            Q("eq",Len(G(V("observedCorrespondence"),"/originalVertices")),Len(G(V("original"),"/vertices"))),
            Q("eq",G(V("observedCorrespondence"),"/originalFaces"),G(V("selected"),"/rigAcquisition/observedSurfaceScope/originalFaces")),
            Q("eq",{"op":"digest","domain":"K01-observed-element-original-correspondence/v1","value":V("observedCorrespondence")},
                G(V("selected"),"/rigAcquisition/observedSurfaceScope/originalCorrespondenceDigest"))),
            C(True),"exact-signed-independently-observed-partial-element-skin"),C(True))),
        ("exactAcquisition",T(V("planar"),C(True),T(V("observedArticulation"),V("observedAcquisition"),
            T(V("originalRest"),L([
                ("separate",Q("ne",V("separateRest"),C(None))),
                # The ordinary catalogue object can have a view-only semantic
                # decoration. The native fitter hashed the isolated buffer
                # without this decoration, never without geometry/materials.
                ("restBytes",T(V("separate"),V("original"),Obj(Filter(Entries(V("original")),
                    Q("ne",At(V("item"),C(0)),C("semanticBindings")))))),
                ("restDigest",{"op":"digest","domain":"K01-independent-isolated-element-rig-rest/v1","value":V("restBytes")}),
            ],Require(Both(
                Q("eq",G(V("selected"),"/rigAcquisition/originalRestElementDigest"),V("restDigest")),
                T(V("separate"),Q("eq",G(V("selected"),"/originalUnriggedRest/nativeDigest"),V("restDigest")),V("alreadyFullRest")),
                Q("eq",Len(G(V("original"),"/weights",C([]))),C(0)),
                Q("eq",Len(G(V("original"),"/joint_indices",C([]))),C(0))),C(True),
                "exact-independent-element-unrigged-rest-buffer-and-original-topology")),
            T(Q("ne",optional_get(V("selected"),"/rigGeometryDigest",None),C(None)),
            Require(Q("eq",G(V("selected"),"/rigGeometryDigest"),
                {"op":"digest","domain":"K01-creator-controlled-element-rigged-native/v1",
                 "value":Merge(V("original"),R(semanticBindings=C(None)))}),C(True),"exact-portable-garment-skin-and-original-materials"),
            T(Q("ne",optional_get(V("selected"),"/geometryDigest",None),C(None)),
                Require(Q("eq",G(V("selected"),"/geometryDigest"),
                    {"op":"digest","domain":"K01-creator-controlled-element-native/v1","value":Obj(Filter(Entries(V("original")),Q("ne",At(V("item"),C(0)),C("semanticBindings"))))}),
                    C(True),"exact-portable-native-equipment-from-controlled-originals"),C(True))))))),
        ("native",T(V("planar"),Require(Q("eq",G(V("selected"),"/illustration/nativeDigest"),
            {"op":"digest","domain":"K01-verified-portable-element-plate/v1","value":V("original")}),
            V("original"),"actual-verified-element-illustration-content-identity"),
            {"op":"geometry.isolate-element","native":V("original"),"owner":I("/element")})),
    ],Require(T(V("planar"),Q("eq",V("native"),V("original")),Both(Q("eq",G(V("native"),"/faces"),G(V("original"),"/faces")),
        Q("eq",G(V("native"),"/vertices"),G(V("original"),"/vertices")),
        Q("eq",G(V("native"),"/isolation/bodyGeometryIncluded"),C(False)))),
        R(native=T(V("planar"),V("native"),Merge(V("native"),
            R(semanticBindings=optional_get(V("original"),"/semanticBindings",[])),
            T(V("observedArticulation"),R(originalArticulationCorrespondence=V("observedCorrespondence")),C({})))),
            source=Merge(R(namespace=G(V("page"),"/namespace"),revision=G(V("page"),"/revision"),
            object=V("representation"),originalElementEvidenceRoot=optional_get(V("selected"),"/originalEvidenceRoot",None),
            originalElementCandidateDigest=optional_get(V("selected"),"/originalCandidateDigest",None),
            originalBitmapProvenance=T(V("planar"),
                optional_get(V("selected"),"/illustration/originalBitmapProvenance",[]),C([]))),
            T(V("observedArticulation"),R(originalElementObject=G(V("selected"),"/object"),
                originalRestElementDigest=G(V("observedCorrespondence"),"/originalRestElementDigest")),C({}))),bodyRequired=C(False),receiverTrainingRequired=C(False),canonicalMutation=C(False),
            spatiallySelectable=T(V("planar"),C(False),T(V("observedArticulation"),
                G(V("selected"),"/observedArticulation/spatiallySelectable"),
                T(Both(V("originalRest"),Q("ne",V("separateRest"),C(None))),
                    G(V("selected"),"/originalUnriggedRest/spatiallySelectable"),G(V("selected"),"/e04Selectable")))),
            rigAcquisition=T(Both(Q("eq",V("planar"),C(False)),Q("eq",V("originalRest"),C(False))),
                optional_get(V("selected"),"/rigAcquisition",None),C(None))),
            "actual-independent-measured-K01-element-reopened-without-body")))

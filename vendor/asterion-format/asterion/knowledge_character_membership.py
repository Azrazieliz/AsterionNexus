"""Enroll original captured paired-state K01 body/element membership evidence."""
from .knowledge_character_body_appearance import prepare_body_appearance
from .knowledge_character_body_rig import prepare_body_rig
from .knowledge_providers import (At, Both, C, Call, Fold, G, L, Len, Map, Merge, Q, R, Require, V, Z, fail, finite)
from .owned.production_native import scoped_request
from .owned.resolver_native import const, get


_SCHEMA = "asterion.character-controlled-body-equipment-policy/1"


def prepare_membership(raw, character, authorized, hull_roots, hull_assets):
    if raw is None:
        return None, None, None, None
    if not isinstance(raw, dict) or raw.get("schema") != _SCHEMA:
        fail("unscoped_character_membership", "Body and equipped membership need actual independently observed controlled pairs")

    def natural(key, lowest, highest):
        value = raw.get(key)
        if type(value) is not int or not lowest <= value <= highest:
            fail("invalid_character_membership", "Controlled membership needs exact support and resource limits", field=key)
        return value

    def real(key, highest):
        value = finite(raw.get(key))
        if not 0 < value <= highest:
            fail("invalid_character_membership", "Controlled membership requires calibrated positive metric and optical bounds", field=key)
        return value

    def label(value):
        if not isinstance(value, str) or not 1 <= len(value) <= 256:
            fail("unscoped_character_membership", "Require actual scoped Character and source identities")
        return value

    def sha(value):
        if not isinstance(value, str) or len(value) != 64 or any(c not in "0123456789abcdef" for c in value):
            fail("unscoped_character_membership", "Each actual pose, configuration and source needs its exact digest")
        return value

    pose = sha(raw.get("registeredPoseSha256"))
    bare = sha(raw.get("bareConfigurationSha256"))
    equipped = sha(raw.get("equippedConfigurationSha256"))
    if len({pose, bare, equipped}) != 3:
        fail("unscoped_character_membership", "Both independently observed configurations must differ while keeping one registered pose")
    form = label(character.get("identity", {}).get("canonicalForm"))
    component = label(raw.get("component"))
    element = raw.get("element")
    asset = None
    if element is not None:
        if not isinstance(element, dict) or element.get("kind") not in ("clothing", "weapons", "equipment"):
            fail("unscoped_character_membership", "Name an existing protected Character element or leave its identity unresolved")
        name, kind = label(element.get("name")), element["kind"]
        retained = character.get(kind, {}).get(name)
        if not isinstance(retained, dict):
            fail("unscoped_character_membership", "No new canonical equipment identity can be guessed from pair geometry")
        asset = {"kind": kind, "name": name, "elementIdentity": label(retained.get("elementIdentity"))}

    encoded_limit=natural("maximumAggregateEncodedBytes", 4, 128 << 20)
    extended="maximumPairCaptures" in raw
    pair_limit=natural("maximumPairCaptures",2,encoded_limit//2) if extended else 16
    partition_limit=pair_limit-1 if extended else 8
    policy = {
        "schema": _SCHEMA, "characterForm": form, "component": component, "existingEquipment": asset,
        "registeredPoseSha256": pose, "bareConfigurationSha256": bare, "equippedConfigurationSha256": equipped,
        "maximumPixelsPerPair": natural("maximumPixelsPerPair", 1, 16_777_216),
        "maximumAggregatePairPixels": natural("maximumAggregatePairPixels", 2, 67_108_864),
        "maximumAggregateEncodedBytes": encoded_limit,
        "maximumRegions": natural("maximumRegions", 1, 16384),
        "maximumRowsPerTraceBand": natural("maximumRowsPerTraceBand", 1, 256),
        "coverageSubdivisions": natural("coverageSubdivisions", 2, 10),
        "minimumSamplesPerCell": natural("minimumSamplesPerCell", 1, 16),
        "minimumFitPairs": natural("minimumFitPairs", 1, partition_limit),
        "minimumHeldoutPairs": natural("minimumHeldoutPairs", 1, partition_limit),
        "maximumPixelLocalizationError": real("maximumPixelLocalizationError", 0.499),
        "maximumShellDepthMismatchMetres": real("maximumShellDepthMismatchMetres", 0.05),
        "maximumFirstHitDepthIntervalMetres": real("maximumFirstHitDepthIntervalMetres", 0.05),
        "maximumSameSurfaceSeparationMetres": real("maximumSameSurfaceSeparationMetres", 0.05),
        "minimumEquipmentDepthDifferenceMetres": real("minimumEquipmentDepthDifferenceMetres", 1.),
    }
    if policy["minimumFitPairs"]+policy["minimumHeldoutPairs"]>pair_limit:
        fail("invalid_character_membership", "The signed capture roster must support both independent evidence partitions")
    if extended:
        policy["maximumPairCaptures"]=pair_limit
    complementary=raw.get("allowComplementaryIndependentPairCoverage",False)
    if type(complementary) is not bool:
        fail("invalid_character_membership", "Complementary controlled pair coverage requires an explicit boolean grant")
    whole_face=policy["coverageSubdivisions"]**2 * policy["minimumSamplesPerCell"]
    total=whole_face*(policy["minimumFitPairs"]+policy["minimumHeldoutPairs"])
    if (policy["minimumEquipmentDepthDifferenceMetres"] <= policy["maximumSameSurfaceSeparationMetres"]
            or not complementary and whole_face > policy["maximumPixelsPerPair"]
            or complementary and (policy["minimumSamplesPerCell"]>policy["maximumPixelsPerPair"]
                                  or total>policy["maximumAggregatePairPixels"])):
        fail("invalid_character_membership", "Leave a real metric uncertainty interval and admit the actual independently measured pair support")
    if complementary:
        policy["allowComplementaryIndependentPairCoverage"]=True
    if "maximumMixedFacetSubcells" in raw:
        if policy["coverageSubdivisions"] not in (2, 4, 8):
            fail("invalid_character_membership", "Exact native mixed-facet subdivision needs a dyadic measured chart")
        policy["maximumMixedFacetSubcells"]=natural("maximumMixedFacetSubcells",1,65_536)

    seen = {*hull_roots, *hull_assets, *[pin["sha256"] for pin in hull_assets.values()], pose, bare, equipped}
    handles = set()

    def authorize(value, is_root):
        identifier = label(value) if is_root else sha(value)
        if identifier in seen or is_root and identifier not in authorized:
            fail("unscoped_character_membership", "Hull construction, fit and held-out pairs must not reuse enrolled evidence or original bytes")
        seen.add(identifier)
        return identifier

    def exact_handle(value):
        fields = ("namespace", "revision", "object")
        optional = ("lease", "lease_epoch", "generation", "selector", "binding")
        if (not isinstance(value, dict) or any(not isinstance(value.get(key), str) or not value[key] for key in fields)
                or value["revision"] == "self" or not value["object"].startswith(value["namespace"]+":")):
            fail("unscoped_character_membership", "Need exact immutable signed pair and original depth capability handles")
        identity = tuple(value[key] for key in fields)
        if identity in handles:
            fail("unscoped_character_membership", "Do not reuse any actual pair or original locator")
        handles.add(identity)
        return {key: value[key] for key in fields+optional if value.get(key) is not None}

    pairs = raw.get("pairs")
    if not isinstance(pairs, list) or not 2 <= len(pairs) <= pair_limit:
        fail("unscoped_character_membership", "Separate fitting and held-out original paired-state registrations are required")
    specs, pins, counts, encoded = [], {}, {"fit": 0, "heldout": 0}, 0
    for pair in pairs:
        if not isinstance(pair, dict) or pair.get("partition") not in counts:
            fail("unscoped_character_membership", "Pin each independently observed pair explicitly to fitting or held-out registration")
        root = authorize(pair.get("evidenceRoot"), True)
        partition = pair["partition"]
        counts[partition] += 1
        spec = {"evidenceRoot": root, "partition": partition, "witness": exact_handle(pair.get("witness"))}
        pin = {"partition": partition}
        for state in ("bare", "equipped"):
            view = pair.get(state)
            if not isinstance(view, dict):
                fail("unscoped_character_membership", "Pair must independently observe the bare and equipped metric first hits")
            media = authorize(view.get("sourceRoot"), True)
            capture = authorize(view.get("captureRoot"), True)
            sha256 = authorize(view.get("sha256"), False)
            size = view.get("encodedBytes")
            if type(size) is not int or not 1 <= size <= 64 << 20:
                fail("invalid_character_membership", "Each captured native depth original needs a bounded exact byte extent")
            encoded += size
            pin[state] = {"sourceRoot": media, "captureRoot": capture, "sha256": sha256, "encodedBytes": size}
            spec[state] = {**pin[state], **exact_handle(view.get("handle"))}
        specs.append(spec)
        pins[root] = pin
    if (encoded > policy["maximumAggregateEncodedBytes"] or counts["fit"] < policy["minimumFitPairs"]
            or counts["heldout"] < policy["minimumHeldoutPairs"]):
        fail("unscoped_character_membership", "Admit separate actual pair partitions within aggregate original bytes before any reads")
    counterpart=raw.get("bareCounterpart")
    if counterpart is not None:
        if not isinstance(counterpart,dict) or counterpart.get("schema")!="asterion.character-measured-bare-counterpart-policy/1":
            fail("unscoped_character_membership", "Bare counterpart geometry needs correctly enrolled original paired support")
        primary=counterpart.get("primaryFitPair")
        if not isinstance(primary,str) or pins.get(primary,{}).get("partition")!="fit":
            fail("unscoped_character_membership", "Only the enrolled fit capture may seed actual bare-body topology")
        spec={"schema":counterpart["schema"], "primaryFitPair":primary}
        alternates=counterpart.get("alternateFitPairs")
        if alternates is not None:
            if (not isinstance(alternates,list) or not 1<=len(alternates)<counts["fit"]
                    or any(not isinstance(root,str) or root==primary or pins.get(root,{}).get("partition")!="fit"
                        for root in alternates) or len(set(alternates))!=len(alternates)):
                fail("unscoped_character_membership", "Alternate hidden geometry may use only distinct separately enrolled fit originals")
            comparisons=counterpart.get("maximumSupplementalPatchComparisons")
            gap=finite(counterpart.get("minimumSupplementalSeparationMetres"))
            if type(comparisons) is not int or not 1<=comparisons<=1_048_576 or not 0<gap<=0.1:
                fail("invalid_character_membership", "Bound spatial separation work and strictly positive calibrated independent hidden-patch separation")
            spec.update(alternateFitPairs=alternates,maximumSupplementalPatchComparisons=comparisons,
                minimumSupplementalSeparationMetres=gap)
            triangle_pairs=counterpart.get("maximumSupplementalTrianglePairs")
            if triangle_pairs is not None:
                if type(triangle_pairs) is not int or not 1<=triangle_pairs<=4_194_304:
                    fail("invalid_character_membership", "Bound independently compared triangle pairs for overlapping spatial envelopes")
                spec["maximumSupplementalTrianglePairs"]=triangle_pairs
        partial=counterpart.get("exactPartialSupport",False)
        if type(partial) is not bool or partial and (not alternates or "maximumSupplementalTrianglePairs" not in spec):
            fail("invalid_character_membership", "Exact chart joining requires signed alternate originals and a triangle proof grant")
        if partial:
            spec["exactPartialSupport"]=True
        overlay=counterpart.get("maximumExactPlanarOverlaySteps")
        if overlay is not None:
            if (not partial or type(overlay) is not int
                    or not 1<=overlay<=min(1_048_576,spec["maximumSupplementalTrianglePairs"])):
                fail("invalid_character_membership", "Exact measured common refinement must fit the signed chart proof grant")
            spec["maximumExactPlanarOverlaySteps"]=overlay
        if "maximumExactPlanarProjectionErrorMetres" in counterpart:
            projection=finite(counterpart["maximumExactPlanarProjectionErrorMetres"])
            if overlay is None or not 0<projection<=1e-6:
                fail("invalid_character_membership","Rational measured charts require explicit bounded portable metric projection")
            spec["maximumExactPlanarProjectionErrorMetres"]=projection
        near=counterpart.get("crossViewNearSupport")
        if near is not None:
            if not alternates or not isinstance(near,dict):
                fail("unscoped_character_membership", "Cross-view near support requires separately enrolled fit originals")
            distance=finite(near.get("maximumMetricVertexDifferenceMetres"))
            if not 0<distance<=0.01:
                fail("invalid_character_membership", "Require a positive local correspondence limit inside independently measured depth uncertainty")
            near_scope={"maximumMetricVertexDifferenceMetres":distance}
            for name,hi in (("maximumPatchPairs",65536),("maximumVertexPairs",4_194_304)):
                value=near.get(name)
                if type(value) is not int or not 1<=value<=hi:
                    fail("invalid_character_membership", "Bound exact reciprocal near-support pair and correspondence work",field=name)
                near_scope[name]=value
            rebind=near.get("allowBoundedSeamRebind",False)
            if type(rebind) is not bool or rebind and not partial:
                fail("invalid_character_membership","Actual measured seam rebinding requires explicit partial chart authority")
            if rebind:
                near_scope["allowBoundedSeamRebind"]=True
            spec["crossViewNearSupport"]=near_scope
        if alternates is None and counterpart.get("maximumSupplementalTrianglePairs") is not None:
            fail("unscoped_character_membership", "A supplemental triangle proof requires enrolled alternate originals")
        for name,lo,hi in (
            ("sampleStridePixels",2,32),("maximumWitnessRaysPerView",8,500_000),("maximumCandidateVertices",4,262_144),
            ("maximumCandidateFaces",2,524_288),("maximumIntersectionPairs",1,16_777_216),
            ("minimumFitPixelsPerFace",1,1024),("minimumHeldoutPixelsPerFace",1,1024),("minimumHeldoutPairs",1,8),
        ):
            value=counterpart.get(name)
            if type(value) is not int or not lo<=value<=hi:
                fail("invalid_character_membership", "Measured bare-body expansion requires exact geometry and memory limits", field=name)
            spec[name]=value
        for name,hi in (("maximumCellAxialSpanMetres",0.5),("maximumEdgeMetres",1.),("maximumVertexUncertaintyMetres",0.05),
            ("maximumFirstHitDisagreementMetres",0.05)):
            value=finite(counterpart.get(name))
            if not 0<value<=hi:
                fail("invalid_character_membership", "Require calibrated reprojection and cell continuity bounds", field=name)
            spec[name]=value
        if spec["minimumHeldoutPairs"]>counts["heldout"]:
            fail("unscoped_character_membership", "Require real independent heldout capture support for the bare body")
        policy["bareCounterpart"]=spec
    equipment=raw.get("independentEquipment")
    if equipment is not None:
        if asset is None or not isinstance(equipment,dict) or equipment.get("schema")!="asterion.character-independent-equipment-composition-policy/1":
            fail("unscoped_character_membership", "Equipment reuse must preserve an existing independently enrolled element identity")
        composed={"schema":equipment["schema"]}
        for name,hi in (
            ("maximumSourceParts",16_384),("maximumSourceVertices",524_288),("maximumSourceFaces",1_048_576),
            ("maximumOutputParts",16_384),("maximumCrossIntersectionPairs",16_777_216),("maximumConflictPairs",65_536),
        ):
            value=equipment.get(name)
            if type(value) is not int or not 1<=value<=hi:
                fail("invalid_character_membership", "Equipment geometry needs original-domain and independent verification resource bounds",field=name)
            composed[name]=value
        if equipment.get("glb") is not None:
            glb=equipment["glb"]
            if not isinstance(glb,dict):
                fail("invalid_character_membership", "Admit actual independent equipment geometry conversion")
            precision=finite(glb.get("maximumCoordinateShiftMetres"))
            pairs=glb.get("maximumReopenedIntersectionPairs")
            encoded=glb.get("maximumEncodedBytes")
            if not 0<precision<=0.01 or type(pairs) is not int or not 1<=pairs<=16_777_216 or type(encoded) is not int or not 1<=encoded<=64<<20:
                fail("invalid_character_membership", "Bound all reread conventional equipment geometry and original-coordinate error")
            composed["glb"]={"maximumCoordinateShiftMetres":precision,"maximumReopenedIntersectionPairs":pairs,"maximumEncodedBytes":encoded}
        detached=equipment.get("detachedOriginal")
        if detached is not None:
            if not isinstance(detached,dict) or detached.get("schema")!="asterion.character-detached-element-original-policy/1":
                fail("unscoped_character_membership", "Require independent signed detached native original")
            uncertainty=finite(detached.get("maximumRegistrationUncertaintyMetres"))
            pairs=detached.get("maximumCorrespondencePairs")
            if not 0<uncertainty<=0.05 or type(pairs) is not int or not 1<=pairs<=16_777_216:
                fail("invalid_character_membership", "Detached original requires bounded registration uncertainty and exact correspondence work")
            composed["detachedOriginal"]={
                "schema":detached["schema"], "evidenceRoot":authorize(detached.get("evidenceRoot"),True),
                "sourceMediaSha256":authorize(detached.get("sourceMediaSha256"),False),
                "nativeElementSha256":authorize(detached.get("nativeElementSha256"),False),
                "witness":exact_handle(detached.get("witness")),
                "maximumRegistrationUncertaintyMetres":uncertainty,"maximumCorrespondencePairs":pairs,
            }
        policy["independentEquipment"]=composed
    body=raw.get("independentBody")
    rig_sources=None
    appearance_sources=None
    if body is not None:
        if not isinstance(body,dict) or body.get("schema")!="asterion.character-independent-body-composition-policy/1":
            fail("unscoped_character_membership", "Body reuse must reference actually reconstructed and held-out qualified geometry")
        composed={"schema":body["schema"]}
        for name,hi in (
            ("maximumSourceParts",16_384),("maximumSourceVertices",524_288),("maximumSourceFaces",1_048_576),
            ("maximumOutputParts",16_384),("maximumCrossIntersectionPairs",16_777_216),("maximumConflictPairs",65_536),
        ):
            value=body.get(name)
            if type(value) is not int or not 1<=value<=hi:
                fail("invalid_character_membership", "Native independent body composition needs complete source and geometric conflict limits", field=name)
            composed[name]=value
        seam=body.get("exactSeamJoining")
        if seam is not None:
            if not isinstance(seam,dict):
                fail("invalid_character_membership", "Require an explicit grant for exact measured body seam assembly")
            limits={}
            for name,hi in (("maximumSeamEdges",262_144),("maximumVerificationPairs",16_777_216)):
                value=seam.get(name)
                if type(value) is not int or not 1<=value<=hi:
                    fail("invalid_character_membership","Bound actual measured seam incidence and independent exact verification",field=name)
                limits[name]=value
            if "maximumBoundaryRefinementPairs" in seam:
                value=seam["maximumBoundaryRefinementPairs"]
                if type(value) is not int or not 1<=value<=16_777_216:
                    fail("invalid_character_membership","Bound exact measured cross-region seam refinement comparisons",
                         field="maximumBoundaryRefinementPairs")
                limits["maximumBoundaryRefinementPairs"]=value
            composed["exactSeamJoining"]=limits
        if body.get("glb") is not None:
            glb=body["glb"]
            if not isinstance(glb,dict):
                fail("invalid_character_membership", "Admit the actual geometry-only GLB coordinate conversion and reopen grant")
            precision=finite(glb.get("maximumCoordinateShiftMetres"))
            pairs=glb.get("maximumReopenedIntersectionPairs")
            encoded=glb.get("maximumEncodedBytes")
            if not 0<precision<=0.01 or type(pairs) is not int or not 1<=pairs<=16_777_216 or type(encoded) is not int or not 1<=encoded<=64<<20:
                fail("invalid_character_membership", "Bound all reread conventional geometry and exact source evidence requirements")
            composed["glb"]={"maximumCoordinateShiftMetres":precision,"maximumReopenedIntersectionPairs":pairs,"maximumEncodedBytes":encoded}
        if body.get("localAttachmentGlb") is not None:
            selector=body["localAttachmentGlb"]
            if not isinstance(selector,dict) or "glb" not in composed or "maximumMixedFacetSubcells" not in policy:
                fail("unscoped_character_membership","Local measured body export needs its own selected geometry and an enrolled conventional conversion")
            index=selector.get("measuredAttachmentRegion")
            if type(index) is not int or not 0<=index<policy["maximumMixedFacetSubcells"]:
                fail("unscoped_character_membership","Select one bounded original measured body attachment for export")
            composed["localAttachmentGlb"]={"measuredAttachmentRegion":index,
                "measuredAttachmentGeometrySha256":sha(selector.get("measuredAttachmentGeometrySha256"))}
        binding,rig_sources=prepare_body_rig(body.get("rigBinding"),policy,authorized,seen)
        if binding is not None:
            composed["rigBinding"]=binding
        appearance,appearance_sources=prepare_body_appearance(body.get("retainedAppearance"),policy,authorized,seen)
        if appearance is not None:
            target=body["retainedAppearance"].get("bodySurface","unstitched-independently-observed")
            if target not in ("unstitched-independently-observed","exact-measured-seam","local-measured-attachment"):
                fail("invalid_character_membership","Choose the exact independently measured body representation for appearance")
            if target=="exact-measured-seam" and "exactSeamJoining" not in composed:
                fail("unscoped_character_membership","Appearance on stitched body geometry requires authorized exact measured seam assembly")
            if target=="local-measured-attachment":
                selector=body["retainedAppearance"]
                index=selector.get("measuredAttachmentRegion")
                if ("maximumMixedFacetSubcells" not in policy or type(index) is not int
                        or not 0<=index<policy["maximumMixedFacetSubcells"]
                        or appearance.get("produceFieldEvidenceRoot") is not None):
                    fail("unscoped_character_membership","Local body appearance requires one measured patch and either fresh originals or its retained field")
                appearance["measuredAttachmentRegion"]=index
                appearance["measuredAttachmentGeometrySha256"]=sha(selector.get("measuredAttachmentGeometrySha256"))
            appearance["bodySurface"]=target
            composed["retainedAppearance"]=appearance
        policy["independentBody"]=composed
    return {**policy, "pairPins": pins}, specs, rig_sources, appearance_sources


def membership_program_functions(policy, specs):
    def lookup(handle, operation, **extra):
        return {"op": "native.query", "request": scoped_request(handle, operation=const(operation), id=get(handle, "/object"), **extra)}

    pin, info, read = map(V, ("membershipPin", "membershipInfo", "membershipRead"))
    source_reader = L([
        ("membershipInfo", G(lookup(pin, "resourceInfo"), "/info")),
        ("membershipExtent", Require(Both(Q("eq", G(info, "/sha256"), G(pin, "/sha256")),
            Q("eq", G(info, "/size"), G(pin, "/encodedBytes"))), C(True), "exact-controlled-pair-depth-size-before-read")),
        ("membershipRead", Call("read_animation_original", pin)),
    ], Require(Both(Q("eq", G(read, "/resourcePin/sha256"), G(pin, "/sha256")),
        Q("eq", {"op": "bytes.sha256", "bytes": G(read, "/bytes")}, G(pin, "/sha256")),
        Q("eq", G(read, "/metadata/size"), G(pin, "/encodedBytes"))), G(read, "/bytes"), "actual-paired-depth-original-byte-pin"))

    spec, req, pair = map(V, ("membershipSpec", "membershipRequest", "membershipRecord"))
    pin_matches = [Q("eq", G(pair, f"/{state}/nativeDepth/{key}", C(None)), G(spec, f"/{state}/{key}"))
        for state in ("bare", "equipped") for key in ("sourceRoot", "captureRoot", "sha256", "encodedBytes")]
    no_embedded_originals = [Q("eq", G(pair, f"/{state}/nativeDepthInput", C(None)), C(None)) for state in ("bare", "equipped")]
    dims = G(pair, "/extent")
    scoping = L([
        ("membershipReply", lookup(G(spec, "/witness"), "get", kind=const("objects"), pointer=const("/payload"))),
        ("membershipRecord", G(At(Require(Both(G(V("membershipReply"), "/complete"),
            Q("eq", Len(G(V("membershipReply"), "/records")), C(1))), G(V("membershipReply"), "/records"),
            "exact-authorized-original-controlled-pair-record"), C(0)), "/value")),
    ], Require(Both(
        Q("eq", G(pair, "/schema", C(None)), C("asterion.character-controlled-depth-pair/1")),
        Q("eq", G(pair, "/evidenceRoot", C(None)), G(spec, "/evidenceRoot")),
        Q("eq", G(pair, "/partition", C(None)), G(spec, "/partition")),
        Q("eq", G(pair, "/frame", C(None)), G(req, "/frame")),
        Q("eq", G(pair, "/component", C(None)), G(req, "/component")),
        Q("eq", G(pair, "/component", C(None)), C(policy["component"])),
        Q("eq", G(pair, "/characterForm", C(None)), C(policy["characterForm"])),
        Q("eq", G(pair, "/registeredPoseSha256", C(None)), C(policy["registeredPoseSha256"])),
        Q("eq", G(pair, "/bareConfigurationSha256", C(None)), C(policy["bareConfigurationSha256"])),
        Q("eq", G(pair, "/equippedConfigurationSha256", C(None)), C(policy["equippedConfigurationSha256"])),
        Q("eq", G(pair, "/elementIdentity", C(None)), C((policy["existingEquipment"] or {}).get("elementIdentity"))),
        Q("eq", G(pair, "/controlledChange", C(None)), C("single-removable-element-other-surface-state-held")),
        Q("eq", G(pair, "/bareScene", C(None)), C("body-only-reference")),
        Q("eq", G(pair, "/depthSupport", C(None)), C("outward-first-hit-over-registered-pixel-localization")),
        Q("eq", Len(dims), C(2)), Q("ge", At(dims,C(0)), C(1)), Q("ge", At(dims,C(1)), C(1)),
        Q("le", Z("mul",At(dims,C(0)),At(dims,C(1))), C(policy["maximumPixelsPerPair"])),
        *pin_matches, *no_embedded_originals), R(record=pair, spec=spec), "actual-signed-same-pose-controlled-pair-originals"))

    resolved = V("resolvedPair")
    def add_bytes(state):
        return Merge(G(resolved, f"/record/{state}"), R(nativeDepthInput=Call("hull.membership.read", G(resolved, f"/spec/{state}"))))
    read_pair = Merge(G(resolved, "/record"), R(signedPairPin=G(resolved, "/spec/witness"), bare=add_bytes("bare"), equipped=add_bytes("equipped")))
    pairs = V("membershipPairs")
    extent = G(V("item"), "/record/extent")
    pixels = Fold(pairs, C(0), Z("add", V("acc"), Z("mul", At(extent,C(0)), At(extent,C(1)))))
    all_pairs = L([
        ("membershipPairs", Map(C(specs), Call("hull.membership.scope", V("item"), req))),
        ("membershipAggregate", Require(Q("le", pixels, C(policy["maximumAggregatePairPixels"])), C(True),
            "all-controlled-pair-pixels-admitted-before-original-depth-reads")),
    ], Map(pairs, Call("hull.membership.pair", V("item"))))
    functions = {
        "hull.membership.read": {"parameters": ["membershipPin"], "body": source_reader},
        "hull.membership.scope": {"parameters": ["membershipSpec", "membershipRequest"], "body": scoping},
        "hull.membership.pair": {"parameters": ["resolvedPair"], "body": read_pair},
        "hull.membership.all": {"parameters": ["membershipRequest"], "body": all_pairs},
    }
    detached=policy.get("independentEquipment",{}).get("detachedOriginal")
    if detached is not None:
        record=V("detachedRecord")
        functions["hull.membership.detached"]={"parameters":["membershipRequest"],"body":L([
            ("detachedReply",lookup(C(detached["witness"]),"get",kind=const("objects"),pointer=const("/payload"))),
            ("detachedRecord",G(At(Require(Both(G(V("detachedReply"),"/complete"),
                Q("eq",Len(G(V("detachedReply"),"/records")),C(1))),
                G(V("detachedReply"),"/records"),"exact-authorized-detached-original-record"),C(0)),"/value")),
        ],Require(Both(
            Q("eq",G(record,"/schema",C(None)),C("asterion.character-detached-element-original/1")),
            Q("eq",G(record,"/evidenceRoot",C(None)),C(detached["evidenceRoot"])),
            Q("eq",G(record,"/sourceMediaSha256",C(None)),C(detached["sourceMediaSha256"])),
            Q("eq",G(record,"/nativeElementSha256",C(None)),C(detached["nativeElementSha256"])),
            Q("eq",G(record,"/frame",C(None)),G(req,"/frame")),
            Q("eq",G(record,"/units",C(None)),C("m")),
            Q("eq",G(record,"/characterForm",C(None)),C(policy["characterForm"])),
            Q("eq",G(record,"/registeredPoseSha256",C(None)),C(policy["registeredPoseSha256"])),
            Q("eq",G(record,"/elementIdentity",C(None)),C(policy["existingEquipment"]["elementIdentity"])),
        ),record,"actual-signed-independent-detached-original"))}
    return functions


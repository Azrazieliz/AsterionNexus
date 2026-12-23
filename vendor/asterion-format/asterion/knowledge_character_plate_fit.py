"""Fit independently authored 2-D Character contours to pinned observations.

The source is a planar construction with native region IDs, explicit curve
incidence, per-observation support and material roles. No mesh, projection
render, original-image crop or raster resource enters this operation.
"""
from __future__ import annotations

from copy import deepcopy
from .knowledge_providers import (A, At, Both, C, Call, Concat, Filter, Fold, G, I, L, Len, List, Map,
    Merge, Program, Q, R, Range, Require, T, V, Z, at_pointer, digest, finite, fail, ordinary_contract)


def plate_policy(source, allowed):
    if not isinstance(source, dict) or source.get("schema") != "asterion.character-plate-acquisition/1":
        fail("invalid_character_plate_fit", "The plate construction needs a native acquisition policy")
    result = {"evidence": list(source["evidence"])}
    if not result["evidence"] or not set(result["evidence"]) <= set(allowed):
        fail("unscoped_character_plate_fit", "Plate fitting needs authorized evidence pins")
    for key in ("maximumRegions", "maximumSegments", "maximumSamples"):
        if type(source.get(key)) is not int or source[key] <= 0:
            fail("invalid_character_plate_fit", "The plate contour domain needs explicit work bounds")
        result[key] = source[key]
    result["minimumNormalDeterminant"] = finite(source["minimumNormalDeterminant"])
    result["maximumHoldoutError"] = finite(source["maximumHoldoutError"])
    if min(result["minimumNormalDeterminant"], result["maximumHoldoutError"]) <= 0:
        fail("invalid_character_plate_fit", "The plate fit needs explicit positive numerical and evidence tolerances")
    raster = ("maximumRasterSources", "maximumRasterBytes", "maximumRasterPixels", "maximumProbeCells",
              "alphaThreshold", "minimumAlphaContrast", "minimumSigmaPixels")
    if any(key in source for key in raster):
        for key in raster[:4]:
            if type(source.get(key)) is not int or source[key] <= 0:
                fail("invalid_character_plate_fit", "Raster contour acquisition needs explicit source and probe bounds")
            result[key] = source[key]
        for key in raster[4:]:
            result[key] = finite(source[key])
        if not (0 < result["alphaThreshold"] < 255 and 0 < result["minimumAlphaContrast"] <= 255
                and 0 < result["minimumSigmaPixels"]):
            fail("invalid_character_plate_fit", "Raster contour evidence needs calibrated alpha and uncertainty limits")
    chromatic=("minimumChromaticContrast","maximumChromaticMixtureResidual","maximumChromaticTransitionPixels")
    if any(key in source for key in chromatic):
        if not all(key in result for key in raster):
            fail("invalid_character_plate_fit", "Opaque chromatic observations require the registered raster policy")
        for key in chromatic:
            result[key]=finite(source[key])
        if not (0 < result[chromatic[0]] <= 3**0.5 and 0 < result[chromatic[1]] < result[chromatic[0]]/2
                and 0 < result[chromatic[2]]):
            fail("invalid_character_plate_fit", "Opaque chromatic mixtures need calibrated linear RGB contrast and residual")
    pigment=("maximumPaintProbeRadius","minimumPaintAlpha","maximumPaintVariation","maximumPaintError")
    if any(key in source for key in pigment):
        if not all(key in result for key in raster):
            fail("invalid_character_plate_fit", "Paint observations need the bounded registered raster policy")
        for key in pigment:
            if type(source.get(key)) is not int or not (0 <= source[key] <= 255) or key in pigment[:2] and source[key]==0:
                fail("invalid_character_plate_fit", "Paint observations need admitted patch and color bounds")
            result[key]=source[key]
    discovery=source.get("regionDiscovery")
    if discovery is not None:
        if not isinstance(discovery,dict) or not all(key in result for key in raster):
            fail("invalid_character_plate_fit","Seeded visible regions require registered raster authority")
        limits={}
        for key in ("maximumSeeds","maximumSpans","minimumRegionAlpha"):
            if type(discovery.get(key)) is not int or discovery[key]<=0:
                fail("invalid_character_plate_fit","Actual region seeds and spans require positive bounds")
            limits[key]=discovery[key]
        if limits["minimumRegionAlpha"]>255:
            fail("invalid_character_plate_fit","Region opacity threshold must be a code value")
        for key in ("maximumLinearColorDistance","minimumLinearColorMargin"):
            limits[key]=finite(discovery[key])
            if not 0<limits[key]<=3**0.5:
                fail("invalid_character_plate_fit","Seeded visible region distances require calibrated linear RGB bounds")
        unseeded=discovery.get("unseeded")
        if unseeded is not None:
            if not isinstance(unseeded,dict):
                fail("invalid_character_plate_fit","Unseeded segmentation needs its owned color boundary profile")
            opened={"minimumRegionAlpha":limits["minimumRegionAlpha"],"maximumSpans":limits["maximumSpans"]}
            for key in ("maximumComponents","minimumPixels"):
                if type(unseeded.get(key)) is not int or unseeded[key]<=0:
                    fail("invalid_character_plate_fit","Unseeded visible components need bounded geometric support")
                opened[key]=unseeded[key]
            opened["maximumNeighbourDistance"]=finite(unseeded.get("maximumNeighbourDistance"))
            if not 0<opened["maximumNeighbourDistance"]<=3**0.5:
                fail("invalid_character_plate_fit","Unseeded separation needs an actual linear RGB edge bound")
            limits["unseeded"]=opened
        tracing=discovery.get("vectorContours")
        if tracing is not None:
            if not isinstance(tracing,dict) or tracing.get("schema")!="asterion.character-visible-region-tracing-policy/1":
                fail("invalid_character_plate_fit","Editable traced regions need an owned exact native outline profile")
            traced={}
            for key in ("maximumRegions","maximumSourceSpans","maximumBoundaryEdges","maximumLoops"):
                value=tracing.get(key)
                if type(value) is not int or not 0<value<=2**63-1:
                    fail("invalid_character_plate_fit","Vector tracing needs explicit aggregate source and output allowances")
                traced[key]=value
            limits["vectorContours"]=traced
        result["regionDiscovery"]=limits
    return result


def _calibrated_registration(spec, allowed, *, source, prototype, frame, extent, form, prototype_digest):
    if spec is None:
        return None
    if not isinstance(spec,dict) or spec.get("schema")!="asterion.character-calibrated-plate-registration/1":
        fail("unscoped_character_plate_features","Cross-frame matching requires an exact signed geometric calibration policy")
    grant=spec.get("calibrationWitness")
    evidence=spec.get("calibrationEvidence")
    required=("namespace","revision","object")
    optional=("lease","lease_epoch","generation","selector","binding")
    target=spec.get("targetExtent")
    target_frame=spec.get("targetFrame")
    if (not isinstance(grant,dict) or not isinstance(evidence,str) or evidence not in allowed or evidence in (source,prototype)
            or any(not isinstance(grant.get(key),str) or not grant[key] for key in required)
            or grant["revision"]=="self" or not grant["object"].startswith(grant["namespace"]+":")
            or not isinstance(target,list) or len(target)!=2 or any(type(v) is not int or not 1<=v<=2**31 for v in target)
            or not isinstance(target_frame,str) or not 0<len(target_frame)<=256):
        fail("unscoped_character_plate_features","Use exact immutable independent calibration evidence and its actual target pixel frame")
    fit=spec.get("fitEvidence")
    heldout=spec.get("heldoutEvidence")
    if (not isinstance(fit,list) or not isinstance(heldout,list) or not fit or not heldout
            or any(not isinstance(v,str) or v not in allowed or v in (source,prototype,evidence) for v in fit+heldout)
            or len(set(fit))!=len(fit) or len(set(heldout))!=len(heldout) or set(fit)&set(heldout)):
        fail("unscoped_character_plate_features","Actual landmark checking must be distinct from fitting, target raster and prototype source")
    maximum=spec.get("maximumLandmarks")
    padding=spec.get("maximumRasterPaddingPixels")
    if type(maximum) is not int or not 6<=maximum<=128 or max(len(fit),len(heldout))>maximum or type(padding) is not int or not 1<=padding<=32:
        fail("invalid_character_plate_features","Signed registration and conservative uncertainty footprints require explicit bounded sizes")
    mode=spec.get("mode","bounded-positive-scale-plus-translation")
    if mode not in ("bounded-positive-scale-plus-translation","bounded-proper-planar-similarity","bounded-proper-planar-affine",
                    "bounded-proper-planar-projective"):
        fail("invalid_character_plate_features","Enroll the exact positive Character plate transformation class")
    approved={"mode":mode,"targetFrame":target_frame,"targetExtent":target,
        "prototypeFrame":frame,"prototypeExtent":extent,"prototypeDigest":prototype_digest,"form":form,
        "calibrationEvidence":evidence,"fitEvidence":fit,"heldoutEvidence":heldout,
        "maximumLandmarks":maximum,"maximumRasterPaddingPixels":padding}
    for key in ("minimumScale","maximumScale","maximumFitErrorPixels","maximumHeldoutErrorPixels","minimumNormalizedLandmarkSpread"):
        value=finite(spec.get(key))
        if not 0<value<=32 or key=="minimumNormalizedLandmarkSpread" and value>=.25:
            fail("invalid_character_plate_features","Real calibration limits must be finite within the registered pixel profile",field=key)
        approved[key]=value
    if mode in ("bounded-proper-planar-similarity","bounded-proper-planar-affine","bounded-proper-planar-projective"):
        rotation=finite(spec.get("maximumRotationRadians"))
        if not 0<rotation<=3.141592653589793:
            fail("invalid_character_plate_features","Proper planar similarity needs a positive signed principal rotation bound")
        approved["maximumRotationRadians"]=rotation
    elif spec.get("maximumRotationRadians") is not None:
        fail("invalid_character_plate_features","A rotation limit does not authorize a rotation in a translation-only registration")
    if mode in ("bounded-proper-planar-affine","bounded-proper-planar-projective"):
        ratio=finite(spec.get("maximumPrincipalStretchRatio"))
        if ratio<1:
            fail("invalid_character_plate_features","Proper affine calibration must bound the actual stretch ratio from one upwards")
        approved["maximumPrincipalStretchRatio"]=ratio
    elif spec.get("maximumPrincipalStretchRatio") is not None:
        fail("invalid_character_plate_features","A stretch ratio is only meaningful with separately signed affine registration")
    if mode=="bounded-proper-planar-projective":
        pivot=finite(spec.get("minimumProjectivePivotRatio"))
        denominator=finite(spec.get("minimumProjectiveDenominator"))
        if not 0<pivot<1 or not 0<denominator<=1 or maximum<7:
            fail("invalid_character_plate_features","Projective registration needs signed source-rank and normalized denominator bounds")
        approved.update(minimumProjectivePivotRatio=pivot,minimumProjectiveDenominator=denominator)
        verification=spec.get("projectiveVerification")
        if verification is not None:
            if (not isinstance(verification,dict) or set(verification)!={"schema","maximumCells","maximumDepth"}
                    or verification.get("schema")!="asterion.character-projective-jacobian-verification/1"
                    or type(verification.get("maximumDepth")) is not int or not 0<=verification["maximumDepth"]<=48
                    or type(verification.get("maximumCells")) is not int or verification["maximumCells"]<=0):
                fail("invalid_character_plate_features","Adaptive verified projective hull needs a signed finite subdivision grant")
            approved["projectiveVerification"]=deepcopy(verification)
        curve=spec.get("projectiveCurveApproximation")
        if curve is not None:
            if (not isinstance(curve,dict) or set(curve)!={"schema","maximumProjectionErrorPixels","maximumSubdivisionDepth","maximumProjectedSegments"}
                    or curve.get("schema")!="asterion.character-projective-curve-approximation/1"
                    or type(curve.get("maximumSubdivisionDepth")) is not int or not 1<=curve["maximumSubdivisionDepth"]<=48
                    or type(curve.get("maximumProjectedSegments")) is not int or curve["maximumProjectedSegments"]<=0
                    or finite(curve.get("maximumProjectionErrorPixels"))<=0):
                fail("invalid_character_plate_features","Rational projective curves need signed pixel and subdivision budgets")
            approved["projectiveCurveApproximation"]=deepcopy(curve)
    elif any(spec.get(key) is not None for key in ("minimumProjectivePivotRatio","minimumProjectiveDenominator","projectiveCurveApproximation","projectiveVerification")):
        fail("invalid_character_plate_features","Projective bounds cannot silently authorize a different registration")
    if approved["minimumScale"]>approved["maximumScale"]:
        fail("invalid_character_plate_features","Contradictory physical scale limits in calibration policy")
    return {"handle":{key:grant[key] for key in required+optional if grant.get(key) is not None},"policy":approved}


def _occlusion_registration(spec, allowed, catalog, plate_policy):
    """Keep immutable foreground evidence out of the caller's region request."""
    if spec is None:
        return None
    if not isinstance(spec,dict) or spec.get("schema")!="asterion.character-authorized-plate-occlusion/1":
        fail("unscoped_character_plate_occlusion","Select an independently authorized, exact foreground-order and mask registration")
    witness,mask=spec.get("foregroundWitness"),spec.get("maskResource")
    evidence,mask_sha=spec.get("foregroundEvidence"),spec.get("maskSha256")
    fields=("namespace","revision","object")
    optional=("lease","lease_epoch","generation","selector","binding")
    calibration=catalog.get("geometricRegistration",{})
    distinct=(catalog["source"],catalog["prototypeEvidence"],calibration.get("calibrationEvidence"),
              *calibration.get("fitEvidence",()),*calibration.get("heldoutEvidence",()))
    if (not isinstance(evidence,str) or not isinstance(mask_sha,str) or len(mask_sha)!=64 or any(v not in "0123456789abcdef" for v in mask_sha)
            or evidence not in allowed or mask_sha not in allowed or evidence in distinct or mask_sha in distinct or evidence==mask_sha):
        fail("unscoped_character_plate_occlusion","Original occultation mask and foreground depth evidence must be separately authorized and independent of the target and prototype")
    for handle in (witness,mask):
        if (not isinstance(handle,dict) or any(not isinstance(handle.get(key),str) or not handle[key] for key in fields)
                or handle["revision"]=="self" or not handle["object"].startswith(handle["namespace"]+":")):
            fail("unscoped_character_plate_occlusion","Exact signed immutable foreground evidence and mask resource handles are required")
    approved={"foregroundEvidence":evidence,"maskSha256":mask_sha}
    for key,minimum,maximum in (
        ("encodedMaskBytes",1,plate_policy["maximumRasterBytes"]),("maximumDepthChecks",2,1024),
        ("minimumDepthChecksPerOccluder",2,128),("maximumOccluderComponents",1,256),
        ("minimumVisibleIntersectionPixels",4,plate_policy["maximumRasterPixels"]),
        ("minimumVisiblePrototypeFractionPpm",1,1000000),("minimumVisibleRegionFractionPpm",1,1000000),
        ("minimumSupportedQuadrants",2,4)):
        value=spec.get(key)
        if type(value) is not int or not minimum<=value<=maximum:
            fail("invalid_character_plate_occlusion","Conservative occultation coverage and uncertainty policies must be explicitly bounded",field=key)
        approved[key]=value
    if approved["minimumDepthChecksPerOccluder"]>approved["maximumDepthChecks"]:
        fail("invalid_character_plate_occlusion","Independent front-order support exceeds its measurement grant")
    separation=finite(spec.get("minimumFrontSeparationMetres"))
    if not 0<separation<=1000.:
        fail("invalid_character_plate_occlusion","An exact positive foreground separation is required")
    approved["minimumFrontSeparationMetres"]=separation
    pick=lambda handle:{key:handle[key] for key in fields+optional if handle.get(key) is not None}
    return {"foregroundHandle":pick(witness),"maskHandle":pick(mask),"occlusionPolicy":approved}


def _observed_contour_policy(spec, plate_policy):
    if spec is None:
        return None
    if not isinstance(spec,dict) or spec.get("schema")!="asterion.character-visible-feature-contour-policy/1":
        fail("unscoped_character_plate_contour","A visible feature contour must use its enrolled actual pixel-interface procedure")
    bound={"schema":spec["schema"]}
    for key,minimum,maximum in (
        ("maximumBoundaryEdges",4,4*plate_policy["maximumRasterPixels"]),
        ("maximumPaths",1,4*plate_policy["maximumRasterPixels"]),
        ("minimumOpaqueAlpha",1,255),("minimumObservedPathEdges",1,4*plate_policy["maximumRasterPixels"])):
        value=spec.get(key)
        if type(value) is not int or not minimum<=value<=maximum:
            fail("invalid_character_plate_contour","Actual visible geometry requires explicit work and support limits",field=key)
        bound[key]=value
    if bound["maximumPaths"]>bound["maximumBoundaryEdges"] or bound["minimumObservedPathEdges"]>bound["maximumBoundaryEdges"]:
        fail("invalid_character_plate_contour","Actual contour path limits must fit the independently observed edge budget")
    contrast=finite(spec.get("minimumAdjacentLinearRgbContrast"))
    if not 0<contrast<=3**0.5:
        fail("invalid_character_plate_contour","A visible internal contour needs a positive calibrated adjacent-pixel contrast")
    bound["minimumAdjacentLinearRgbContrast"]=contrast
    refinement=spec.get("curveRefit")
    if refinement is not None:
        if not isinstance(refinement,dict) or refinement.get("schema")!="asterion.character-observed-contour-refit-policy/1":
            fail("invalid_character_plate_contour","Curve refinement needs its signed measured-contour-only verification profile")
        fitted={"schema":refinement["schema"]}
        for key,minimum,maximum in (("edgesPerCurve",5,64),("maximumCurvedCommands",1,1024),
                ("maximumRasterPixels",1,plate_policy["maximumRasterPixels"]),("maximumRasterDisplacementPixels",0,3),
                ("maximumGeometryPairs",1,1024*1024)):
            value=refinement.get(key)
            if type(value) is not int or not minimum<=value<=maximum:
                fail("invalid_character_plate_contour","Curve refinement and independent verification need bounded discrete work",field=key)
            fitted[key]=value
        holdout=finite(refinement.get("maximumHeldbackSampleErrorPixels"))
        if not 0<holdout<=1:
            fail("invalid_character_plate_contour","Actual lattice resampling may not claim arbitrary or exact subpixel accuracy")
        fitted["maximumHeldbackSampleErrorPixels"]=holdout
        bound["curveRefit"]=fitted
    return bound


def _feature_match_catalog(source, policy, assembly, character, evidence, representations, feature_ids):
    requested = source.get("registeredFeatureMatching")
    if requested is None:
        return {}
    if (not isinstance(requested,dict) or requested.get("schema")!="asterion.character-plate-feature-correspondence/1"
            or not policy.get("regionDiscovery",{}).get("unseeded")):
        fail("unscoped_character_plate_features","Automatic semantic correspondence requires enrolled unseeded acquisition with actual registered native paths")
    registry = requested.get("registrations")
    if not isinstance(registry,list) or not registry or len(registry)>policy["maximumRasterSources"]:
        fail("invalid_character_plate_features","Actual source-specific Character registration extent is required")
    numeric={}
    for key in ("minimumOverlapPpm","minimumSeparationPpm"):
        value=requested.get(key)
        if type(value) is not int or not 1<=value<=1000000:
            fail("invalid_character_plate_features","Signed feature overlap and separation must be integral parts per million")
        numeric[key]=value
    form = character["identity"]["canonicalForm"]
    allowed=set(evidence)
    catalog={}
    for row in registry:
        if not isinstance(row,dict) or not isinstance(row.get("representation"),str):
            fail("invalid_character_plate_features","Every source registration must address an exact Character plate")
        root, prototype, name = (row.get(key) for key in ("sourceEvidence","prototypeEvidence","representation"))
        registration=row.get("registration")
        if (row.get("form")!=form or not isinstance(root,str) or not isinstance(prototype,str) or root==prototype
                or root not in allowed or prototype not in allowed or root in catalog or not isinstance(registration,str) or not registration):
            fail("unscoped_character_plate_features","A registration needs exact distinct evidence and the existing signed K01 form")
        identity=representations.get(name,name)
        representation=assembly.records["objects"].get(identity,{})
        native=representation.get("payload",{})
        if (prototype not in representation.get("evidence",()) or native.get("units")!="px" or not native.get("frame")
                or type(native.get("width")) is not int or type(native.get("height")) is not int
                or native["width"]<=0 or native["height"]<=0):
            fail("unscoped_character_plate_features","Registered prototype needs actual independently evidenced native plate geometry")
        entries=row.get("features")
        if not isinstance(entries,list) or not 1<=len(entries)<=policy["maximumRegions"]:
            fail("invalid_character_plate_features","Registered feature geometry needs a bounded actual native domain")
        features=[];seen=set()
        for entry in entries:
            if not isinstance(entry,dict) or not isinstance(entry.get("feature"),str):
                fail("invalid_character_plate_features","Every registration needs its actual native feature identity")
            feature=feature_ids.get(entry["feature"],entry["feature"])
            pointer=entry.get("path")
            if feature in seen or feature not in character["features"] or not isinstance(pointer,str) or not (
                    pointer.startswith("/paths/") or pointer.startswith("/layers/") and "/paths/" in pointer):
                fail("unscoped_character_plate_features","A feature needs a distinct exact existing native region locator")
            seen.add(feature)
            atoms=pointer.split("/")[1:]
            if not (len(atoms)==2 and atoms[0]=="paths" and atoms[1].isdigit() or
                    len(atoms)==4 and atoms[0]=="layers" and atoms[1].isdigit() and atoms[2]=="paths" and atoms[3].isdigit()):
                fail("unscoped_character_plate_features","Only exact native path slots may enter a signed feature registration")
            register_keys={"viewBox","viewbox","transform","clip","clipPath","mask","opacity","translation","translationPixels",
                           "scale","rotate","rotation","reflected","flipX","flipY","flip","offset","localFrame","localTransform"}
            if register_keys.intersection(native):
                fail("unscoped_character_plate_features","A source-view transform or clip needs exact independent registration, not isolated path copying")
            if len(atoms)==4:
                layer=at_pointer(native,"/layers/"+atoms[1])
                # Keep only inheritance-free native layers in this route.
                # Whole-scene transform and clipping need a distinct observer.
                plain_fields={"id","name","role","label","paths","visible","description"}
                if not isinstance(layer,dict) or set(layer)-plain_fields or layer.get("visible",True) is not True:
                    fail("unscoped_character_plate_features","A feature in a transformed, clipped or hidden layer is not an isolated world-frame path")
            supports=[edge for edge in character["correspondences"] if edge["feature"]==feature and edge["representation"]==identity
                and edge.get("frame")==native["frame"] and edge.get("locator",{}).get("path")==pointer and prototype in edge.get("evidence",())]
            path=at_pointer(native,pointer)
            if len(supports)!=1 or not isinstance(path,dict) or not path.get("id") or path.get("closed") is not True:
                fail("unscoped_character_plate_features","A feature needs its actual independent native K01 path correspondence")
            if register_keys.intersection(set(path)-{"opacity"}) or path.get("visible",True) is not True:
                fail("unscoped_character_plate_features","A transformed, masked or hidden prototype path cannot be treated as an isolated registered outline")
            features.append({"feature":feature,"path":deepcopy(path)})
        native_extent=[native["width"],native["height"]];prototype_digest=digest(native)
        calibration=_calibrated_registration(row.get("geometricRegistration"),allowed,source=root,prototype=prototype,
            frame=native["frame"],extent=native_extent,form=form,prototype_digest=prototype_digest)
        geometric=calibration["policy"] if calibration is not None else None
        regional_specs=row.get("featureRegistrations")
        regional={}
        target_scope=None
        if regional_specs is not None:
            if geometric is not None or not isinstance(regional_specs,dict) or not regional_specs or len(regional_specs)!=len(features):
                fail("unscoped_character_plate_features","Enroll one bounded same-frame transform per competing feature, not a global fallback")
            identity_set={entry["feature"] for entry in features}
            registrations=set()
            for feature, spec in regional_specs.items():
                actual=feature_ids.get(feature,feature)
                label=spec.get("registration") if isinstance(spec,dict) else None
                if actual not in identity_set or actual in regional or not isinstance(label,str) or not label or label in registrations:
                    fail("unscoped_character_plate_features","A regional registration needs its exact unique feature and signed registration name")
                selected=_calibrated_registration(spec,allowed,source=root,prototype=prototype,
                    frame=native["frame"],extent=native_extent,form=form,prototype_digest=prototype_digest)
                geom=selected["policy"]
                scope=(geom["targetFrame"],geom["targetExtent"])
                if target_scope is not None and scope!=target_scope:
                    fail("unscoped_character_plate_features","Regional hypotheses must compete in the same actual target canvas")
                target_scope=scope
                registrations.add(label)
                regional[actual]={"feature":actual,"registration":label,"calibrationHandle":selected["handle"],
                    "geometricRegistration":geom}
        catalog[root]={"schema":"asterion.character-plate-feature-correspondence/1","source":root,"prototypeEvidence":prototype,
            "representation":identity,"prototypeDigest":prototype_digest,"form":form,"registration":registration,
            "extent":geometric["targetExtent"] if geometric is not None else native_extent,
            "frame":geometric["targetFrame"] if geometric is not None else native["frame"],"features":features,**numeric}
        if calibration is not None:
            catalog[root].update(calibrationHandle=calibration["handle"],geometricRegistration=geometric)
        if regional:
            catalog[root].update(featureRegistrations=regional,frame=target_scope[0],extent=target_scope[1])
        occlusion=_occlusion_registration(row.get("occlusionEvidence"),allowed,catalog[root],policy)
        if occlusion is not None:
            catalog[root].update(occlusion)
        contour=_observed_contour_policy(row.get("observedContourConstruction"),policy)
        if contour is not None:
            catalog[root]["observedContourConstruction"]=contour
    return catalog


def compile_plate_fit(policy, matching=None):
    functions = {}
    P = lambda key: G(V("policy"),"/"+key)
    define = lambda name, args, body: functions.update({"plate."+name: {"parameters": args, "body": body}})
    call = lambda name, *args: Call("plate."+name, *args)
    sq = lambda value: A("mul", value, value)
    total = lambda values: G({"op":"numeric.sum","values":values}, "/value")
    s = V("s")
    t = G(s,"/parameter")
    one = A("sub",C(1.),t)
    basis = List(A("mul",one,one,one), A("mul",C(3.),one,one,t),
                 A("mul",C(3.),one,t,t), A("mul",t,t,t))
    define("basis", ["s"], basis)
    sample_valid = Both(Q("in",G(s,"/evidence"),P("evidence")),
        Q("in",G(s,"/partition"),C(["fit","check"])), Q("ge",t,C(0.)), Q("le",t,C(1.)),
        Q("gt",G(s,"/sigma"),C(0.)), Q("eq",Len(G(s,"/point")),C(2)),
        Q("eq",G(s,"/frame"),V("frame")))
    observed = Filter(V("samples"),Q("eq",G(V("item"),"/visibility"),C("visible")))
    define("row", ["s","segment"], L([("basis",call("basis",s))],R(
        x=List(At(V("basis"),C(1)),At(V("basis"),C(2))),
        y=Map(C([0,1]), A("sub",At(G(s,"/point"),V("axis")),
            A("add",A("mul",At(V("basis"),C(0)),At(G(V("segment"),"/start"),V("axis"))),
                     A("mul",At(V("basis"),C(3)),At(G(V("segment"),"/end"),V("axis"))))),"axis"),
        weight=A("div",C(1.),sq(G(s,"/sigma"))))))
    def cross(a,b):
        return total(Map(V("fitRows"),A("mul",G(V("item"),"/weight"),
            At(G(V("item"),"/x"),C(a)),At(G(V("item"),"/x"),C(b)))))
    matrix = List(List(cross(0,0),cross(0,1)),List(cross(0,1),cross(1,1)))
    def rhs(i):
        return total(Map(V("fitRows"),A("mul",G(V("item"),"/weight"),
            At(G(V("item"),"/x"),C(i)),At(G(V("item"),"/y"),V("axis")))))
    prediction = Map(C([0,1]),total(List(*[
        A("mul",At(V("basis"),C(i)),At(point,V("axis"))) for i,point in enumerate(
            (G(V("segment"),"/start"),V("control1"),V("control2"),G(V("segment"),"/end")))])),"axis")
    error_axis = sq(A("sub",At(V("predicted"),V("axis")),At(G(s,"/point"),V("axis"))))
    error = L([("basis",call("basis",s)),("predicted",prediction)], R(
        evidence=G(s,"/evidence"),method=G(s,"/observationMethod",C("supplied-native-observation")),
        parameter=t,error=A("sqrt",total(Map(C([0,1]),error_axis,"axis")))))
    solved = L([
        ("axes",Map(C([0,1]),{"op":"linear.solve","matrix":V("matrix"),"right":List(rhs(0),rhs(1))},"axis")),
        ("control1",Map(V("axes"),At(V("item"),C(0)))),
        ("control2",Map(V("axes"),At(V("item"),C(1)))),
        ("errors",Map(V("check"),error,"s")),
        ("verified",Q("eq",Len(Filter(V("errors"),Q("le",G(V("item"),"/error"),P("maximumHoldoutError")))),Len(V("check")))),
    ],R(valid=V("verified"),state=T(V("verified"),C("fitted-independent-contour"),C("heldout-disagreement")),
        command=T(V("verified"),R(op=C("cubic"),control1=V("control1"),control2=V("control2"),point=G(V("segment"),"/end")),C(None)),
        verification=V("errors"),endpointObservation=T(V("observedRaster"),R(start=G(V("segment"),"/startObservation",C(None)),
            end=G(V("segment"),"/endObservation",C(None))),C(None)),fitEvidence=Map(V("fit"),R(evidence=G(s,"/evidence"),
            method=G(s,"/observationMethod",C("supplied-native-observation")),parameter=G(s,"/parameter")),"s"),
        unobservedSamples=V("unobserved")))
    solve = L([("fitRows",Map(V("fit"),call("row",V("item"),V("segment")))),("matrix",matrix),
        ("determinant",A("sub",A("mul",At(At(V("matrix"),C(0)),C(0)),At(At(V("matrix"),C(1)),C(1))),sq(At(At(V("matrix"),C(0)),C(1)))))],
        T(Q("ge",V("determinant"),P("minimumNormalDeterminant")), solved,
            R(valid=C(False),state=C("unidentified-contour"),unobservedSamples=V("unobserved"))))
    # Reuse the identical anchored least-squares solve. Lattice handling
    # supplies disjoint sample positions from one actual original; unlike
    # the normal Segment entry, it never labels these independent captures.
    define("fit-observed-lattice-cubic",["segment","fit","check","policy"],
        L([("unobserved",C([])),("observedRaster",C(False))],solve))
    reused = Filter(V("check"),Q("in",G(V("item"),"/evidence"),V("fitEvidence")))
    define("segment",["segment","frame","policy","observedRaster"], L([("samples",G(V("segment"),"/samples")),("observed",observed),
        ("fit",Filter(V("observed"),Q("eq",G(V("item"),"/partition"),C("fit")))),
        ("check",Filter(V("observed"),Q("eq",G(V("item"),"/partition"),C("check")))),
        ("unobserved",Filter(V("samples"),Q("ne",G(V("item"),"/visibility"),C("visible")))),
        ("fitEvidence",Map(V("fit"),G(V("item"),"/evidence"))),
    ],Require(Both(Q("le",Len(V("samples")),P("maximumSamples")),
        Q("eq",Len(Filter(V("observed"),sample_valid,"s")),Len(V("observed"))),
        Q("eq",Len(G(V("segment"),"/start")),C(2)),Q("eq",Len(G(V("segment"),"/end")),C(2)),
        Q("in",G(V("segment"),"/startEvidence"),P("evidence")),
        Q("in",G(V("segment"),"/endEvidence"),P("evidence")),
        Q("eq",Len(reused),C(0))),
        T(Both(Q("ge",Len(V("fit")),C(2)),Q("gt",Len(V("check")),C(0)),
              *[T(Q("eq",G(V("segment"),"/"+key+"Probe",C(None)),C(None)),C(True),
                  Both(V("observedRaster"),Q("eq",G(V("segment"),"/"+key+"Observation/state",C(None)),C("observed")))) for key in ("start","end")]),
            solve,R(valid=C(False),state=C("missing-independent-contour-evidence"),unobservedSamples=V("unobserved"))),
        "actual-independent-contour-evidence-scope")))
    connected = Map(Range(C(1),Len(V("segments"))),Q("eq",G(At(V("segments"),V("item")),"/start"),
        G(At(V("segments"),Z("sub",V("item"),C(1))),"/end")))
    region = V("region")
    contour = R(id=G(region,"/id"),role=G(region,"/role"),fill=G(region,"/fill"),
        commands=Concat(List(R(op=C("move"),point=G(At(V("segments"),C(0)),"/start"))),
            Map(V("fitted"),G(V("item"),"/command")),T(V("closed"),List(R(op=C("close"))),C([]))))
    define("region",["region","frame","policy","extent","observedRaster"],L([("segments",G(region,"/segments"))],
        Require(Both(Q("gt",Len(V("segments")),C(0)),Q("le",Len(V("segments")),P("maximumSegments"))),
        L([("connected",connected),
           ("closed",Q("eq",G(At(V("segments"),C(0)),"/start"),G(At(V("segments"),Z("sub",Len(V("segments")),C(1))),"/end"))),
           ("fitted",Map(V("segments"),call("segment",V("item"),V("frame"),V("policy"),V("observedRaster")))),
           ("geometry",Both(Q("eq",Len(Filter(V("fitted"),G(V("item"),"/valid"))),Len(V("segments"))),
               Q("eq",Len(Filter(V("connected"),Q("eq",V("item"),C(True)))),Len(V("connected"))),
               Q("eq",G(region,"/closed"),V("closed")))),
           ("contour",T(V("geometry"),contour,C(None))),
           ("wantsPaint",Q("ne",G(region,"/appearanceProbes",C(None)),C(None))),
           ("paint",T(V("wantsPaint"),T(V("observedRaster"),G(region,"/appearanceFit",C({})),C({})),C(None))),
           ("coverage",T(Both(V("geometry"),V("wantsPaint"),Q("eq",G(V("paint"),"/state",C(None)),C("heldout-flat-pigment-fit"))),
               {"op":"media.verify-plate-coverage","request":R(path=V("contour"),width=G(V("extent"),"/width"),
                   height=G(V("extent"),"/height"),witnesses=G(V("paint"),"/witnesses"))},R(complete=C(False)))),
           ("valid",Both(V("geometry"),T(V("wantsPaint"),G(V("coverage"),"/complete"),C(True))))],
           R(valid=V("valid"),region=G(region,"/id"),checks=V("fitted"),appearance=V("paint"),appearanceCoverage=V("coverage"),
             contour=T(V("valid"),T(V("wantsPaint"),Merge(V("contour"),R(appearanceFit=V("paint"))),V("contour")),C(None)))),
        "bounded-independent-character-contour")))
    request=V("request")
    policy_guard = Both(Q("gt",P("maximumRegions"),C(0)),Q("gt",P("maximumSegments"),C(0)),
        Q("gt",P("maximumSamples"),C(0)),Q("gt",P("minimumNormalDeterminant"),C(0.)),
        Q("gt",P("maximumHoldoutError"),C(0.)),Q("gt",Len(P("evidence")),C(0)))
    from .owned.production_native import resource_functions, scoped_request
    from .owned.resolver_native import const, get
    from .knowledge_providers import Entries, Obj
    functions.update(resource_functions())
    item=V("item")
    enrolled=At(item,C(1))
    handle=V("handle")
    accepted=G(request,"/unseededRegionSources",C([]))
    binding=V("registrationBinding")
    calibrated=L([("handle",G(binding,"/calibrationHandle")),
        ("query",{"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
            id=get(handle,"/object"),pointer=const("/payload"))}),
        ("only",At(Require(Both(G(V("query"),"/complete"),Q("eq",Len(G(V("query"),"/records")),C(1))),
            G(V("query"),"/records"),"actual-exact-signed-Character-landmark-registration"),C(0))),
    ],Merge(binding,R(verifiedCalibration=G(V("only"),"/value"))))
    define("registered-witness",["registrationBinding"],calibrated)
    region=V("regionalCalibration")
    regional=T(Q("eq",G(enrolled,"/featureRegistrations",C(None)),C(None)),enrolled,
        Merge(enrolled,R(featureRegistrations=Obj(Map(Entries(G(enrolled,"/featureRegistrations")),
            List(At(region,C(0)),call("registered-witness",At(region,C(1)))),"regionalCalibration")))))
    current=V("registered")
    foreground=V("foreground")
    mask=V("mask")
    expected=G(current,"/occlusionPolicy/encodedMaskBytes")
    occulted=L([("foreground",G(current,"/foregroundHandle")),
        ("mask",G(current,"/maskHandle")),
        ("query",{"op":"native.query","request":scoped_request(foreground,operation=const("get"),kind=const("objects"),
            id=get(foreground,"/object"),pointer=const("/payload"))}),
        ("only",At(Require(Both(G(V("query"),"/complete"),Q("eq",Len(G(V("query"),"/records")),C(1))),
            G(V("query"),"/records"),"actual-exact-signed-Character-foreground-order"),C(0))),
        ("info",G({"op":"native.query","request":scoped_request(mask,operation=const("resourceInfo"),
            id=get(mask,"/object"))},"/info")),
        ("admission",Require(Both(Q("eq",G(V("info"),"/size"),expected),
            Q("eq",G(V("info"),"/sha256"),G(current,"/occlusionPolicy/maskSha256"))),
            C(True),"actual-authorized-original-occluder-mask-byte-pin")),
        ("original",Call("read_bounded_animation_original",mask,expected)),
        ("verified",Require(Both(Q("eq",G(V("original"),"/metadata/size"),expected),
            Q("eq",G(V("original"),"/resourcePin/sha256"),G(current,"/occlusionPolicy/maskSha256")),
            Q("eq",{"op":"bytes.sha256","bytes":G(V("original"),"/bytes")},G(current,"/occlusionPolicy/maskSha256"))),
            G(V("original"),"/bytes"),"verified-original-Character-occultation-mask-bytes")),
    ],Merge(current,R(verifiedForegroundOrder=G(V("only"),"/value"),verifiedOcclusionImage=V("verified"))))
    chosen_catalog=Filter(Entries(C(matching or {})),Q("in",At(item,C(0)),accepted))
    match_catalog=L([("chosenCatalog",chosen_catalog),
        ("occlusionAllocation",Require(Q("le",Fold(V("chosenCatalog"),C(0),Z("add",V("acc"),
            G(At(item,C(1)),"/occlusionPolicy/encodedMaskBytes",C(0)))),P("maximumRasterBytes")),
            C(True),"aggregate-original-Character-occluder-byte-admission-before-reads"))],
        Obj(Map(V("chosenCatalog"),L([
            ("registered",T(Q("eq",G(enrolled,"/calibrationHandle",C(None)),C(None)),regional,call("registered-witness",enrolled))),
        ],List(At(item,C(0)),T(Q("eq",G(current,"/foregroundHandle",C(None)),C(None)),current,occulted))))))
    point_index=V("pointIndex")
    source_path=V("sourcePath")
    curve=V("curve")
    plate_policy=V("platePolicy")
    old_points=G(source_path,"/points")
    define("lattice-point",["sourcePath","pointIndex"],
        At(old_points,T(Both(Q("eq",G(source_path,"/closed"),C(True)),Q("eq",point_index,Len(old_points))),C(0),point_index)))
    sample_ids=Range(Z("add",V("start"),C(1)),V("end"))
    consecutive_sample=lambda index:R(point=call("lattice-point",source_path,index),
        parameter=A("div",A("sub",index,V("start")),A("sub",V("end"),V("start"))),
        sigma=C(1.),evidence=V("original"),observationMethod=C("exact-original-native-raster-lattice-interface"))
    separate=lambda parity: Map(Filter(sample_ids,Q("eq",Z("rem",Z("sub",V("item"),V("start")),C(2)),C(parity))),
        consecutive_sample(V("item")))
    lines=Map(Range(Z("add",V("start"),C(1)),V("end")),
        R(op=C("line"),point=call("lattice-point",source_path,V("item"))))
    unchanged_chunk=Concat(lines,List(R(op=C("line"),point=V("last"))))
    define("refit-lattice-chunk",["sourcePath","curve","platePolicy","original","edgeCount","chunk"],L([
        ("start",Z("mul",V("chunk"),G(curve,"/edgesPerCurve"))),
        ("proposedEnd",Z("add",V("start"),G(curve,"/edgesPerCurve"))),
        ("end",T(Q("lt",V("proposedEnd"),V("edgeCount")),V("proposedEnd"),V("edgeCount"))),
        ("first",call("lattice-point",source_path,V("start"))),("last",call("lattice-point",source_path,V("end"))),
        ("fitSamples",separate(0)),("checkSamples",separate(1)),
        ("proposal",T(Both(Q("ne",V("first"),V("last")),Q("ge",Len(V("fitSamples")),C(2)),Q("ge",Len(V("checkSamples")),C(1))),
            call("fit-observed-lattice-cubic",R(start=V("first"),end=V("last")),V("fitSamples"),V("checkSamples"),
                Merge(plate_policy,R(maximumHoldoutError=G(curve,"/maximumHeldbackSampleErrorPixels")))),
            R(valid=C(False)))),
    ],T(Q("eq",G(V("proposal"),"/valid"),C(True)),List(G(V("proposal"),"/command")),unchanged_chunk)))

    define("refit-visible-path",["sourcePath","curve","platePolicy","original","extent"],L([
        ("count",Len(old_points)),("edgeCount",T(Q("eq",G(source_path,"/closed"),C(True)),V("count"),Z("sub",V("count"),C(1)))),
        ("chunks",Z("div",Z("add",V("edgeCount"),Z("sub",G(curve,"/edgesPerCurve"),C(1))),G(curve,"/edgesPerCurve"))),
    ],T(Both(Q("ge",V("edgeCount"),C(5)),Q("le",V("edgeCount"),G(curve,"/maximumCurvedCommands")),
        Q("le",Z("mul",G(V("extent"),"/width"),G(V("extent"),"/height")),G(curve,"/maximumRasterPixels"))),
        L([("commands",Fold(Range(C(0),V("chunks")),List(R(op=C("move"),point=At(old_points,C(0)))),
                Concat(V("acc"),call("refit-lattice-chunk",source_path,curve,plate_policy,V("original"),V("edgeCount"),V("item"))))),
            ("candidate",R(id=G(source_path,"/id"),closed=G(source_path,"/closed"),stroke=G(source_path,"/stroke"),
                strokeWidth=G(source_path,"/strokeWidth"),commands=V("commands"))),
            ("hasCurve",Q("gt",Len(Filter(V("commands"),Q("eq",G(V("item"),"/op"),C("cubic")))),C(0))),
            ("gate",T(V("hasCurve"),{"op":"media.verify-plate-coverage","request":R(width=G(V("extent"),"/width"),
                height=G(V("extent"),"/height"),observedBoundaryRefit=R(baseline=source_path,candidate=V("candidate"),
                    policy=curve,actualSourceSha256=V("original")))},R(complete=C(False),state=C("no-supported-cubic-proposal")))),
        ],T(G(V("gate"),"/complete"),Merge(V("candidate"),R(curveRefit=Merge(V("gate"),R(
            verifiedObservedFallback=source_path,sameOriginalSpatialHoldout=C(True),newIndependentCapture=C(False),
            hiddenOrAdditionalContour=C(None))))),Merge(source_path,R(curveRefit=V("gate"))))),
        source_path)))

    geometry=V("geometry")
    measured_extent=R(width=G(geometry,"/width"),height=G(geometry,"/height"))
    measured_paths=Map(G(geometry,"/paths"),call("refit-visible-path",V("item"),curve,plate_policy,
        G(V("candidate"),"/actualSourceSha256"),measured_extent))
    refitted_candidate=Merge(V("candidate"),R(representation=Merge(geometry,R(paths=measured_paths))))
    define("refit-observed-candidate",["candidate","curve","platePolicy"],
        L([("geometry",G(V("candidate"),"/representation",C(None)))],
            T(Q("eq",geometry,C(None)),V("candidate"),refitted_candidate)))
    source_row=V("sourceRow")
    matching_curves=C({key:row.get("observedContourConstruction",{}).get("curveRefit") for key,row in (matching or {}).items()})
    matching_scope=Filter(Entries(matching_curves),Q("eq",At(V("item"),C(0)),G(source_row,"/source",C(None))))
    original_candidate=G(V("item"),"/observedContourCandidate",C(None))
    updated=Merge(V("item"),R(observedContourCandidate=call("refit-observed-candidate",original_candidate,V("scope"),plate_policy)))
    updated_assignments=Map(G(V("correspondence"),"/assignments"),
        T(Q("eq",original_candidate,C(None)),V("item"),updated))
    refitted_source=Merge(source_row,R(featureCorrespondence=Merge(V("correspondence"),R(assignments=updated_assignments))))
    define("refit-observed-source",["sourceRow","platePolicy"],L([
        ("matchingScope",matching_scope),
        ("scope",T(Q("eq",Len(V("matchingScope")),C(1)),At(At(V("matchingScope"),C(0)),C(1)),C(None))),
        ("correspondence",G(source_row,"/featureCorrespondence",C(None))),
    ],T(Both(Q("ne",V("scope"),C(None)),Q("ne",V("correspondence"),C(None))),refitted_source,source_row)))
    output=L([("admission",Require(policy_guard,C(True),"actual-native-plate-construction-policy")),
        ("observedRaster",Q("ne",G(request,"/rasterEvidence",C(None)),C(None))),
        ("vectorPolicy",Require(T(Q("eq",G(request,"/traceObservedRegions",C(False)),C(True)),
            Both(V("observedRaster"),Q("ne",G(V("policy"),"/regionDiscovery/vectorContours",C(None)),C(None))),
            C(True)),C(True),"actual-owned-independent-plate-vector-tracing")),
        ("source",T(V("observedRaster"),{"op":"media.observe-plate-contours",
            "request":Merge(request,R(featureMatchCatalog=match_catalog)),"policy":V("policy")},request)),
        ("frame",G(V("source"),"/frame")),("regions",G(V("source"),"/regions")),
        ("regionObservations",Map(G(V("source"),"/regionObservations",C([])),call("refit-observed-source",V("item"),V("policy")))),
        ("fitted",T(Both(Q("eq",Len(V("regions")),C(0)),Q("gt",Len(V("regionObservations")),C(0))),C([]),
            Require(Both(Q("gt",Len(V("regions")),C(0)),Q("le",Len(V("regions")),P("maximumRegions")),
             Q("gt",Len(V("frame")),C(0)),Q("gt",Len(G(V("source"),"/units")),C(0)),
             Q("gt",G(V("source"),"/width"),C(0)),Q("gt",G(V("source"),"/height"),C(0)),
             Q("gt",Len(G(V("source"),"/palette")),C(0)),Q("gt",Len(G(V("source"),"/legend")),C(0)),
             Q("eq",Len({"op":"unique","value":Map(V("regions"),G(V("item"),"/id"))}),Len(V("regions")))),
             Map(V("regions"),call("region",V("item"),V("frame"),V("policy"),R(width=G(V("source"),"/width"),height=G(V("source"),"/height")),
                 V("observedRaster"))),"bounded-independent-character-plate"))),
        ("usable",Filter(V("fitted"),G(V("item"),"/valid"))),
    ],R(representation=T(Both(Q("gt",Len(V("regions")),C(0)),Q("eq",Len(V("usable")),Len(V("regions")))),
        R(kind=C("native-illustration"),frame=V("frame"),units=G(V("source"),"/units"),
          width=G(V("source"),"/width"),height=G(V("source"),"/height"),
          paths=Map(V("usable"),G(V("item"),"/contour")),palette=G(V("source"),"/palette"),
          legend=G(V("source"),"/legend"),authority=C("independently-fit-candidate")),C(None)),
        diagnostics=V("fitted"),regionObservations=V("regionObservations"),canonicalMutation=C(False)))
    define("fit",["request","policy"],output)
    return Program(call("fit",I("/request"),C(policy)),functions)


def install_plate_fit(assembly, character, evidence, representations, feature_ids):
    source=character.get("nativePlateAcquisition")
    if source is not None:
        policy=plate_policy(source,evidence)
        matching=_feature_match_catalog(source,policy,assembly,character,evidence,representations,feature_ids)
        assembly.program("character.plate.construct",compile_plate_fit(policy,matching),
            ordinary_contract("character","plate-construct",["request"],["representation","diagnostics","regionObservations","canonicalMutation"]),
            dependencies=sorted({row["representation"] for row in matching.values()}))
        from .knowledge_character_plate_backing import install as install_original_backing
        install_original_backing(assembly,source.get("registeredOriginalBackings"),character,set(evidence),representations,feature_ids)


def plate_assembly_functions():
    """Lower acquired K01 plate requests into newly prepared neutral objects.

    The E09 caller supplies exact task-granted evidence roots. Existing plates
    are untouched; repair/promotion from a different authority is a separate
    transaction, not a way to replace authorized native media.
    """
    from .knowledge_providers import Obj
    from .owned.construction_native import kind_is
    from .owned.production_native import scoped_request
    from .owned.resolver_native import const, get

    functions = compile_plate_fit(None)["functions"]
    define = lambda name, args, body: functions.update({"plate."+name: {"parameters": args, "body": body}})
    request, policy, evidence, root, row = map(V, ("request","policy","evidence","rasterRoot","item"))
    selected = V("rasterRoots")
    row_pin = G(row,"/native/nativeResource/source",C(None))
    row_descriptor = G(row,"/native/nativeResource/descriptor",C({}))
    exact_png = Both(Q("eq",G(row,"/root"),root),Q("eq",G(row,"/sha256",C(None)),root),
        Q("eq",G(row,"/mime",C(None)),C("image/png")),Q("ne",row_pin,C(None)),
        Q("eq",row_pin,G(row,"/source",C(None))),Q("eq",G(row_descriptor,"/sha256",C(None)),root),
        Q("eq",G(row_descriptor,"/mime",C(None)),C("image/png")),
        kind_is(G(row_descriptor,"/size",C(None)),"integer"),Q("gt",G(row_descriptor,"/size",C(0)),C(0)),
        Q("eq",G(row_descriptor,"/size",C(None)),G(row,"/bytes",C(None))))
    select_original = L([
        ("matches",Filter(evidence,exact_png)),
        ("original",At(Require(Q("eq",Len(V("matches")),C(1)),V("matches"),
            "exact-admitted-original-Character-raster-evidence"),C(0))),
    ],R(root=root,handle=G(V("original"),"/native/nativeResource/source"),
        size=G(V("original"),"/native/nativeResource/descriptor/size")))
    pinned = Map(selected,select_original,"rasterRoot")
    define("raster-evidence-plan",["request","policy","evidence"],L([
        ("rasterRoots",Require(kind_is(G(request,"/rasterEvidenceRoots"),"array"),
            G(request,"/rasterEvidenceRoots"),"exact-Character-raster-root-list")),
        ("scope",Require(Both(Q("gt",Len(selected),C(0)),Q("eq",Len(selected),Len({"op":"unique","value":selected})),
            Q("le",Len(selected),G(policy,"/maximumRasterSources")),
            Q("eq",G(request,"/rasterEvidence",C(None)),C(None)),
            Q("eq",Len(Filter(selected,Q("in",V("item"),G(policy,"/evidence")))),Len(selected))),
            C(True),"bounded-Character-raster-roster-from-signed-policy")),
        ("rasterPlan",pinned),
    ],Require(Q("le",Fold(V("rasterPlan"),C(0),Z("add",V("acc"),G(row,"/size"))),
        G(policy,"/maximumRasterBytes")),V("rasterPlan"),"aggregate-original-Character-raster-bytes-before-reads")))

    plan_row, handle = V("rasterPlanRow"), V("handle")
    observed_original = L([
        ("handle",G(plan_row,"/handle")),
        ("description",{"op":"native.query","request":scoped_request(handle,operation=const("resourceInfo"),
            id=get(handle,"/object"))}),
        ("matched",Require(Both(Q("eq",G(V("description"),"/info/sha256"),G(plan_row,"/root")),
            Q("eq",G(V("description"),"/info/size"),G(plan_row,"/size")),
            Q("eq",G(V("description"),"/info/mime"),C("image/png"))),C(True),
            "unchanged-enrolled-original-Character-raster")),
        ("read",Call("resource.read-identified-original",handle,G(plan_row,"/size"),V("description"))),
    ],R(root=G(plan_row,"/root"),bytes=G(V("read"),"/bytes"),pin=G(V("read"),"/resourcePin")))
    open_originals = L([
        ("rasterPlan",Call("plate.raster-evidence-plan",request,policy,evidence)),
        ("rasterOriginals",Map(V("rasterPlan"),observed_original,"rasterPlanRow")),
    ],R(request=Merge(request,R(rasterEvidence=Obj(Map(V("rasterOriginals"),
        List(G(row,"/root"),G(row,"/bytes")))))),
        sourcePins=Map(V("rasterOriginals"),G(row,"/pin"))))
    define("bind-original-rasters",["request","policy","evidence"],
        T(Q("eq",G(request,"/rasterEvidenceRoots",C(None)),C(None)),
            R(request=request,sourcePins=C([])),open_originals))

    # Only the landmark guide reads metric semantics. Independent native
    # shape and painting still come from the separate planar fit above.
    # This route uses the observed original sensor cell, never a body render
    # or a reprojection substituted for an independently recorded mark.
    clinical_scope, anchor_spec, semantic = map(V,("clinicalScope","anchorSpec","semantic"))
    feature=G(anchor_spec,"/feature")
    raw=G(anchor_spec,"/originalSha256")
    shrink=lambda rows,predicate:At(Require(Q("eq",Len(rows),C(1)),rows,predicate),C(0))
    choose_region=Filter(G(semantic,"/matches",C([])),Q("eq",G(row,"/feature"),feature))
    anchor=G(V("registeredRegion"),"/independent2DTo3DAnchor",C({}))
    body=G(anchor,"/nativeBodyLocator",C({}))
    source_pins=V("sourcePins")
    raw_observation=lambda row:Both(Q("eq",G(row,"/sourceMediaSha256",C(None)),raw),
        Q("eq",G(row,"/evidenceRoot",C(None)),G(anchor_spec,"/originalEvidenceRoot")))
    chosen_pix=Filter(G(anchor,"/fitOriginals",C([])),raw_observation(row))
    independent=Filter(G(anchor,"/heldoutOriginals",C([])),Both(
        kind_is(G(row,"/sourceMediaSha256",C(None)),"string"),
        Q("eq",Len(G(row,"/sourceMediaSha256",C(""))),C(64)),
        Q("ne",G(row,"/sourceMediaSha256"),raw),
        Q("ne",G(row,"/evidenceRoot",C(None)),G(anchor_spec,"/originalEvidenceRoot")),
        Q("eq",Len(Filter(source_pins,Q("eq",G(V("sourcePin"),"/sha256"),G(row,"/sourceMediaSha256")),"sourcePin")),C(0))))
    integer_cell=lambda v:Both(kind_is(v,"integer"),Q("ge",v,C(0)))
    selected_pin=Filter(source_pins,Q("eq",G(row,"/sha256"),raw))
    define("clinical-landmark-observation",["semantic","anchorSpec","sourcePins"],L([
        ("rasterSource",shrink(selected_pin,"exact-original-PNG-opened-for-this-clinical-study")),
        ("registeredRegion",shrink(choose_region,"one-native-Character-semantic-region-per-landmark")),
        ("authorization",Require(Both(Q("eq",G(semantic,"/state"),C("retained-original-bound-correspondence")),
            Q("eq",G(semantic,"/canonicalMutation"),C(False)),Q("eq",G(semantic,"/receiverTrainingRequired"),C(False)),
            Q("eq",Len(G(semantic,"/source/digest")),C(64)),
            Q("eq",G(anchor,"/state",C(None)),C("source-localized-feature-anchor-with-independent-heldout-containment")),
            Q("eq",G(anchor,"/feature",C(None)),feature),Q("eq",G(anchor,"/canonicalMutation",C(None)),C(False)),
            Q("eq",G(anchor,"/nominalPointSubstituted",C(None)),C(False)),
            Q("gt",Len(G(body,"/component",C(""))),C(0)),integer_cell(G(body,"/triangle",C(None))),
            Q("eq",Len(G(anchor,"/barycentricEnclosure",C([]))),C(3)),Q("gt",Len(independent),C(0))),
            C(True),"actual-original-Character-mark-and-distinct-heldout-body-correspondence")),
        ("original",shrink(chosen_pix,"one-calibrated-original-sensor-cell-for-the-clinical-mark")),
        ("pixel",G(V("original"),"/ray/pixel")),
    ],Require(Both(Q("eq",Len(V("pixel")),C(2)),integer_cell(At(V("pixel"),C(0))),
        integer_cell(At(V("pixel"),C(1)))),R(feature=feature,sensorCell=V("pixel"),rasterSource=V("rasterSource"),
        heldoutOriginals=Map(independent,R(evidenceRoot=G(row,"/evidenceRoot"),sha256=G(row,"/sourceMediaSha256"))),
        nativeBodyLocator=body,barycentricEnclosure=G(anchor,"/barycentricEnclosure"),
        semanticRecord=G(semantic,"/source"),receiverMutation=C(False),
        originalSensorObservationNotBodyProjection=C(True)),"actual-Character-original-integer-sensor-cell")))
    source=V("clinicalSemanticSource")
    semantic_operation="character.surface.read-retained-reconstructed-semantics"
    reply={"op":"native.invoke","request":scoped_request(source,operation=const(semantic_operation),
        inputs=R(request=R(mode=C("feature"),feature=feature)))}
    point=G(V("measurement"),"/sensorCell")
    actual=V("actual")
    x,y,r=V("x"),V("y"),V("radiusPx")
    command=lambda op,a,b:R(op=C(op),point=List(a,b))
    marker=L([
        ("reply",reply),
        ("semantic",Require(Both(Q("eq",G(V("reply"),"/namespace"),G(source,"/namespace")),
            Q("eq",G(V("reply"),"/revision"),G(source,"/revision"))),G(V("reply"),"/result"),
            "immutable-K01-metric-semantic-source-for-the-clinical-guide")),
        ("measurement",Call("plate.clinical-landmark-observation",semantic,anchor_spec,source_pins)),
        ("x",A("add",At(point,C(0)),C(.5))),("y",A("add",At(point,C(1)),C(.5))),
        ("radiusPx",G(anchor_spec,"/radiusPixels")),
        ("extent",Require(Both(Q("gt",r,C(0.)),Q("ge",A("sub",x,r),C(0.)),Q("ge",A("sub",y,r),C(0.)),
            Q("lt",A("add",x,r),G(actual,"/width")),Q("lt",A("add",y,r),G(actual,"/height"))),
            C(True),"signed-editable-clinical-mark-inside-its-observed-image-frame")),
    ],R(path=R(id=Concat(C("clinical-evidence-mark/"),feature),role=C("clinical-observed-landmark-guide"),
        strokeColor=G(V("clinicalSwatch"),"/hex"),strokeWidth=G(clinical_scope,"/strokeWidthPixels"),
        commands=List(command("move",A("sub",x,r),y),command("line",A("add",x,r),y),
            command("move",x,A("sub",y,r)),command("line",x,A("add",y,r)))),
        observation=Merge(V("measurement"),R(studyPoint=List(x,y),
            epistemic=C("original-sensor-cell-centre-is-editing-guide-not-an-exact-landmark")))))
    outline=G(actual,"/palette")
    swatches=T(kind_is(outline,"array"),outline,G(outline,"/swatches",C([])))
    swatch=Filter(swatches,Both(Q("eq",G(row,"/id",C(None)),G(clinical_scope,"/annotationSwatch")),
        Q("eq",G(row,"/role",C(None)),C("clinical-neutral-annotation")),
        kind_is(G(row,"/hex",C(None)),"string")))
    anchors=G(clinical_scope,"/anchors")
    selected_features=Map(anchors,G(row,"/feature"))
    define("clinical-guide",["actual","clinicalScope","sourcePins","policy"],L([
        ("clinicalSemanticSource",G(clinical_scope,"/semanticSource")),
        ("policyBind",Require(Both(Q("eq",G(clinical_scope,"/schema"),C("asterion.native-clinical-landmark-guide/1")),
            Q("eq",G(clinical_scope,"/purpose"),C("nonsexual-clinical-anatomical-study")),
            Q("eq",G(actual,"/units"),C("px")),Q("eq",G(actual,"/frame"),G(clinical_scope,"/plateFrame")),
            Q("gt",Len(source_pins),C(0)),Q("gt",Len(G(actual,"/paths",C([]))),C(0)),
            Q("gt",Len(anchors),C(0)),Q("le",Len(anchors),G(policy,"/maximumRegions")),
            Q("eq",Len(anchors),Len({"op":"unique","value":selected_features})),
            Q("eq",G(source,"/operation"),C(semantic_operation)),Q("eq",Len(G(source,"/revision")),C(64)),
            Q("gt",G(clinical_scope,"/strokeWidthPixels"),C(0.))),
            C(True),"bounded-opted-in-independent-clinical-guide-not-a-standalone-anatomical-plate")),
        ("clinicalSwatch",shrink(swatch,"own-separate-neutral-clinical-annotation-palette")),
        ("landmarks",Map(anchors,marker,"anchorSpec")),
    ],R(plate=Merge(actual,R(layers=Concat(G(actual,"/layers",C([])),List(
        R(id=C("clinical-observed-landmark-guide"),role=C("separate-nonsexual-clinical-annotation"),
            paths=Map(V("landmarks"),G(row,"/path"))))))),
        observation=R(state=C("measured-editable-clinical-landmark-guide"),
            landmarks=Map(V("landmarks"),G(row,"/observation")),independentArtworkVerified=C(False),
            hiddenAnatomyInferred=C(False),canonicalMutation=C(False)))))
    belongs = Filter(V("work"),Q("eq",G(V("item"),"/object"),G(V("object"),"/id")))
    role_ids = Concat(G(V("content"),"/character.canonical",C([])),
        G(V("content"),"/character.clinical",C([])),G(V("content"),"/character.details",C([])))
    patch = L([
        ("payload",G(V("object"),"/payload")),
        ("blank",Require(Both(Q("in",G(V("object"),"/id"),V("plateIds")),
            Q("eq",G(V("payload"),"/resource",C(None)),C(None)),
            Q("eq",G(V("payload"),"/pixels",C(None)),C(None)),
            Q("eq",G(V("payload"),"/retainedObject",C(None)),C(None)),
            Q("eq",G(V("payload"),"/nativeBytes",C(None)),C(None)),
            Q("eq",Len(G(V("payload"),"/paths",C([]))),C(0)),
            Q("eq",Len(G(V("payload"),"/layers",C([]))),C(0))),C(True),"initial-plate-fit-cannot-overwrite-independent-content")),
        ("request",G(At(V("matches"),C(0)),"/request")),
        ("originals",Call("plate.bind-original-rasters",V("request"),V("policy"),V("evidence"))),
        ("fit",Call("plate.fit",G(V("originals"),"/request"),V("policy"))),
        ("actual",Require(Q("ne",G(V("fit"),"/representation"),C(None)),
            G(V("fit"),"/representation"),"unresolved-native-plate-construction")),
        ("clinicalScope",G(V("request"),"/clinicalLandmarkGuide",C(None))),
        ("study",T(Q("eq",V("clinicalScope"),C(None)),R(plate=V("actual"),observation=C(None)),
            Require(Q("in",G(V("object"),"/id"),V("clinicalIds")),
                Call("plate.clinical-guide",V("actual"),V("clinicalScope"),G(V("originals"),"/sourcePins"),V("policy")),
                "neutral-anatomical-landmark-guide-is-specific-to-the-clinical-role"))),
    ],Merge(V("object"),R(payload=Merge(V("payload"),G(V("study"),"/plate"),R(independentPlateFit=R(
        diagnostics=G(V("fit"),"/diagnostics"),regionObservations=G(V("fit"),"/regionObservations"),
        admittedOriginalRasterPins=G(V("originals"),"/sourcePins"),
        observedClinicalLandmarkGuide=G(V("study"),"/observation"),
        scope=C("independent-planar-evidence"),canonicalWrite=C(False)))))))
    define("materialize-object",["object","work","plateIds","clinicalIds","policy","evidence"],L([("matches",belongs)],
        Require(Q("le",Len(V("matches")),C(1)),T(Q("eq",Len(V("matches")),C(1)),patch,V("object")),
            "native-plate-construction-object-scope")))
    all_objects = Map(V("objects"),G(V("item"),"/id"))
    invalid_work = Filter(V("work"),{"op":"not","value":Both(Q("in",G(V("item"),"/object"),V("plateIds")),
        Q("in",G(V("item"),"/object"),V("objectIds")))})
    define("materialize",["objects","content","data","roots","evidence"],L([
        ("work",G(V("data"),"/character/nativePlateRequests",C([]))),
        ("acquisition",G(V("data"),"/character/nativePlateAcquisition",C({}))),
    ],T(Q("eq",Len(V("work")),C(0)),V("objects"),L([
        ("plateIds",role_ids),("clinicalIds",G(V("content"),"/character.clinical",C([]))),("objectIds",all_objects),
        ("validated",Require(Both(Q("eq",Len(invalid_work),C(0)),
            Q("le",Len(V("work")),Len(V("plateIds"))),
            Q("eq",Len(Filter(G(V("acquisition"),"/evidence"),Q("in",V("item"),V("roots")))),
                  Len(G(V("acquisition"),"/evidence")))),C(True),"native-plate-acquisition-evidence-and-targets")),
    ],Map(V("objects"),Call("plate.materialize-object",V("item"),V("work"),V("plateIds"),V("clinicalIds"),
        V("acquisition"),V("evidence")))))))
    return functions

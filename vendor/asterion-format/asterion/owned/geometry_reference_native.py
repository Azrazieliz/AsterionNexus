"""Owned sparse visual correspondence, measured pixel support and cameras.

The acquired decoder proposes semantic correspondence against the actual
editable asset. Literal image measurements and independent numeric holdouts
then constrain that proposal. Neither a proposed camera nor unobserved surface
geometry becomes a canonical fact or an empirical acceptance certificate.
"""
from __future__ import annotations

import math
from .contracts import OwnedFault
from .resolver_native import const,var,record,array,get,at,bind,call,compare,branch,map_,concat,merge,require,function,schema_object
from .production_native import length,integer,arithmetic,native_invocation
from .construction_native import and_,or_,fold,range_,flat,kind_is
from .identification_native import filter_,all_,keys,object_


def reference_policy(value):
    integer_names=("maximum_anchors","patch_radius","anchor_holdout_stride","surface_holdout_stride","maximum_label_bytes")
    real_names=("minimum_patch_energy","minimum_confidence","sigma_floor_pixels","maximum_patch_spread")
    if not isinstance(value,dict) or any(type(value.get(name)) is not int or value[name]<=0 for name in integer_names) or any(
            type(value.get(name)) not in (int,float) or not math.isfinite(value[name]) or value[name]<=0 for name in real_names):
        raise OwnedFault("invalid_resource_profile","Visual camera acquisition requires its complete actual observation and numeric bounds")
    if value["anchor_holdout_stride"]<2 or value["surface_holdout_stride"]<3 or value["minimum_confidence"]>1:
        raise OwnedFault("invalid_calibration","Camera/geometry partitions and source confidence must remain explicit")
    if not isinstance(value.get("camera"),dict) or not isinstance(value.get("surface"),dict):
        raise OwnedFault("invalid_resource_profile","Camera acquisition and surface fitting require their own complete solver policies")
    def bounded(policy,integers,reals):
        return isinstance(policy,dict) and all(type(policy.get(name)) is int and policy[name]>0 for name in integers) and all(
            type(policy.get(name)) in (int,float) and math.isfinite(policy[name]) and policy[name]>0 for name in reals)
    camera=value["camera"];surface=value["surface"];affine=camera.get("affine",{})
    if not bounded(camera,("minimumFitAnchors","minimumHeldoutAnchors","iterations","eigenSweeps"),
            ("maximumFitRmsSigma","maximumHeldoutRmsSigma","minimumDepth","huberSigma","eigenTolerance","rankTolerance")) or camera["minimumFitAnchors"]<6 or camera["eigenTolerance"]>=1 or camera["rankTolerance"]>=1:
        raise OwnedFault("invalid_resource_profile","Camera acquisition needs bounded actual projective and independent residual policies")
    if not bounded(affine,("minimum_fit_anchors","minimum_heldout_anchors"),
            ("minimum_covariance_determinant","maximum_fit_rms","minimum_axis_separation")) or affine["minimum_fit_anchors"]<4 or affine["minimum_axis_separation"]>=1:
        raise OwnedFault("invalid_resource_profile","Affine camera acquisition needs actual nondegeneracy and support bounds")
    if not bounded(surface,("iterations","backtracking"),("edgeWeight","priorWeight","huberSigma","minimumDepth","minimumDoubleArea",
            "maximumStep","maximumDisplacement","gradientTolerance","maximumFitRmsSigma","maximumHeldoutRmsSigma")) or any(not isinstance(surface.get(name),list) for name in ("protected","seams")):
        raise OwnedFault("invalid_resource_profile","Automatic editable fitting needs complete actual preservation and solver bounds")
    bundle=value.get("bundle_adjustment")
    if bundle is not None:
        counts=("maximumSweeps","maximumAnchorsPerCamera")
        magnitudes=("minimumFixedCameraBaselineMetres","minimumRobustImprovement","maximumUpdatePixels")
        if (not isinstance(bundle,dict) or set(bundle)!={"schema",*counts,*magnitudes}
                or bundle.get("schema")!="asterion.native-locked-gauge-bundle-fit/1"
                or not bounded(bundle,counts,magnitudes)
                or bundle["maximumSweeps"]>surface["iterations"]
                or not camera["minimumFitAnchors"]<=bundle["maximumAnchorsPerCamera"]<=value["maximum_anchors"]):
            raise OwnedFault("invalid_camera_bundle","Joint reconstruction requires a bounded robust fitted-camera domain and fixed metric gauge")
    if not isinstance(value.get("decode_policy"),str) or not value["decode_policy"]:
        raise OwnedFault("invalid_resource_profile","Reference observation uses its actual acquired decode policy")
    if value["maximum_anchors"]<value["camera"]["minimumFitAnchors"]+value["camera"]["minimumHeldoutAnchors"]:
        raise OwnedFault("invalid_resource_profile","Reference profile cannot hold its independent camera support")
    if not isinstance(value.get("calibration"),dict) or not value["calibration"].get("revision") or not value["calibration"].get("evidence") or value["calibration"].get("independent") is not True:
        raise OwnedFault("unavailable_calibration","Reference confidence/uncertainty needs actual held-out acquisition provenance")
    confidence=value["calibration"].get("confidence",{})
    if type(confidence.get("temperature")) not in (int,float) or not math.isfinite(confidence["temperature"]) or confidence["temperature"]<=0 or type(confidence.get("offset")) not in (int,float) or not math.isfinite(confidence["offset"]):
        raise OwnedFault("unavailable_calibration","Reference confidence needs its acquired actual numerical calibration")
    return value


def schema_function(policy):
    bounded={"type":"number","minimum":0,"maximum":1,"maxDigits":20}
    label={"type":"string","minLength":1,"maxLength":policy["maximum_label_bytes"]}
    endpoint=map_(get(var("asset"),"/components"),"component",schema_object({
        "component":record(enum=array(get(var("component"),"/id"))),
        "vertex":record(type=const("integer"),minimum=const(0),maximum=integer("sub",length(get(var("component"),"/vertices")),const(1)),maxDigits=const(20)),
        "visibility":const({"enum":["visible","occluded","outside","unsupported"]}),
        "feature":const({"enum":["edge","corner","alpha-boundary"]}),
        "image":const({"type":"array","items":bounded,"minItems":2,"maxItems":2}),
        "sigma":const({"type":"array","items":{**bounded,"minimum":1e-12},"minItems":2,"maxItems":2}),
        "confidence":const(bounded),"reason":const(label)}))
    view=schema_object({"view":record(type=const("integer"),minimum=const(0),maximum=integer("sub",var("views"),const(1)),maxDigits=const(20)),
        "model":const({"enum":["perspective","affine"]}),
        "anchors":record(type=const("array"),minItems=const(0),maxItems=const(policy["maximum_anchors"]),items=record(oneOf=endpoint))})
    return function(["asset","views"],schema_object({"views":record(type=const("array"),minItems=var("views"),maxItems=var("views"),items=view)}))


def functions(policy):
    policy=reference_policy(policy);f={"reference.schema":schema_function(policy)}
    def total(value):return {"op":"numeric.sum","value":value}
    def floor(value):return get({"op":"rational","value":arithmetic("floor",value)},"/numerator")
    def maximum(a,b):return branch(compare("gt",a,b),a,b)
    def minimum(a,b):return branch(compare("lt",a,b),a,b)
    def pixels(value):return get(value,"/pixels")
    confidence=policy["calibration"]["confidence"]
    f["reference.probability"]=function(["p"],bind([
        ("p",maximum(const(1e-12),minimum(const(1-1e-12),var("p")))),
        ("logit",arithmetic("div",arithmetic("add",arithmetic("log",arithmetic("div",var("p"),arithmetic("sub",const(1),var("p")))),const(confidence["offset"])),const(confidence["temperature"]))),
        ("logit",maximum(const(-700),minimum(const(700),var("logit")))),
    ],arithmetic("div",const(1),arithmetic("add",const(1),arithmetic("exp",arithmetic("mul",const(-1),var("logit")))))))
    f["reference.pixel"]=function(["pixels","x","y","channel"],at(get(var("pixels"),"/values"),integer("add",
        integer("mul",var("channel"),integer("mul",get(var("pixels"),"/shape/2"),get(var("pixels"),"/shape/3"))),
        integer("add",integer("mul",var("y"),get(var("pixels"),"/shape/3")),var("x")))))
    f["reference.intensity"]=function(["pixels","x","y","alpha"],branch(var("alpha"),call("reference.pixel",var("pixels"),var("x"),var("y"),const(3)),
        total(map_(const([0,1,2]),"channel",arithmetic("mul",at(const([.2126,.7152,.0722]),var("channel")),call("reference.pixel",var("pixels"),var("x"),var("y"),var("channel")))))))
    f["reference.gradient"]=function(["pixels","x","y","alpha"],bind([
        ("gx",arithmetic("mul",const(.5),arithmetic("sub",call("reference.intensity",var("pixels"),integer("add",var("x"),const(1)),var("y"),var("alpha")),call("reference.intensity",var("pixels"),integer("sub",var("x"),const(1)),var("y"),var("alpha"))))),
        ("gy",arithmetic("mul",const(.5),arithmetic("sub",call("reference.intensity",var("pixels"),var("x"),integer("add",var("y"),const(1)),var("alpha")),call("reference.intensity",var("pixels"),var("x"),integer("sub",var("y"),const(1)),var("alpha"))))),
    ],record(x=var("x"),y=var("y"),gx=var("gx"),gy=var("gy"),weight=arithmetic("add",arithmetic("mul",var("gx"),var("gx")),arithmetic("mul",var("gy"),var("gy"))))))
    original_scale=array(arithmetic("div",get(var("view"),"/reference/native/width"),var("width")),arithmetic("div",get(var("view"),"/reference/native/height"),var("height")))
    f["reference.measure"]=function(["view","anchor"],bind([
        ("pixels",pixels(var("view"))),("height",get(var("pixels"),"/shape/2")),("width",get(var("pixels"),"/shape/3")),
        ("alpha",compare("eq",get(var("anchor"),"/feature"),const("alpha-boundary"))),
        ("probability",call("reference.probability",get(var("anchor"),"/confidence"))),
        ("supported",and_(compare("eq",get(var("anchor"),"/visibility"),const("visible")),compare("ge",var("probability"),const(policy["minimum_confidence"])),
            or_(compare("eq",var("alpha"),const(False)),compare("eq",get(var("pixels"),"/shape/1"),const(4))))),
        ("cx",arithmetic("sub",arithmetic("mul",at(get(var("anchor"),"/image"),const(0)),var("width")),const(.5))),
        ("cy",arithmetic("sub",arithmetic("mul",at(get(var("anchor"),"/image"),const(1)),var("height")),const(.5))),
        ("left",maximum(const(1),integer("sub",floor(var("cx")),const(policy["patch_radius"])))),
        ("right",minimum(integer("sub",var("width"),const(1)),integer("add",floor(var("cx")),const(policy["patch_radius"]+2)))),
        ("top",maximum(const(1),integer("sub",floor(var("cy")),const(policy["patch_radius"])))),
        ("bottom",minimum(integer("sub",var("height"),const(1)),integer("add",floor(var("cy")),const(policy["patch_radius"]+2)))),
    ],branch(and_(var("supported"),compare("gt",var("right"),var("left")),compare("gt",var("bottom"),var("top"))),bind([
        ("rows",flat(map_({"op":"range","start":var("top"),"end":var("bottom")},"y",map_({"op":"range","start":var("left"),"end":var("right")},"x",call("reference.gradient",var("pixels"),var("x"),var("y"),var("alpha")))))),
        ("energy",total(map_(var("rows"),"row",get(var("row"),"/weight")))),
        ("xx",total(map_(var("rows"),"row",arithmetic("mul",get(var("row"),"/gx"),get(var("row"),"/gx"))))),
        ("yy",total(map_(var("rows"),"row",arithmetic("mul",get(var("row"),"/gy"),get(var("row"),"/gy"))))),
        ("xy",total(map_(var("rows"),"row",arithmetic("mul",get(var("row"),"/gx"),get(var("row"),"/gy"))))),
        ("difference",arithmetic("sub",var("xx"),var("yy"))),
        ("strength",branch(compare("eq",get(var("anchor"),"/feature"),const("corner")),arithmetic("mul",const(.5),arithmetic("sub",var("energy"),
            arithmetic("sqrt",arithmetic("add",arithmetic("mul",var("difference"),var("difference")),arithmetic("mul",const(4),var("xy"),var("xy")))))),var("energy"))),
    ],branch(compare("ge",var("strength"),const(policy["minimum_patch_energy"])),bind([
        ("center",map_(const(["x","y"]),"axis",arithmetic("div",total(map_(var("rows"),"row",arithmetic("mul",get(var("row"),"/weight"),at(var("row"),var("axis"))))),var("energy")))),
        ("variance",map_(const(["x","y"]),"axis",arithmetic("div",total(map_(var("rows"),"row",bind([
            ("delta",arithmetic("sub",at(var("row"),var("axis")),at(var("center"),branch(compare("eq",var("axis"),const("x")),const(0),const(1))))),
        ],arithmetic("mul",get(var("row"),"/weight"),var("delta"),var("delta"))))),var("energy")))),
        ("spread",arithmetic("sqrt",total(var("variance")))),("scale",original_scale),
    ],branch(compare("le",var("spread"),const(policy["maximum_patch_spread"])),record(state=const("measured-image-support"),
        image=map_(range_(const(2)),"axis",arithmetic("sub",arithmetic("mul",arithmetic("add",at(var("center"),var("axis")),const(.5)),at(var("scale"),var("axis"))),const(.5))),
        sigma=map_(range_(const(2)),"axis",maximum(const(policy["sigma_floor_pixels"]),arithmetic("mul",at(var("scale"),var("axis")),
            arithmetic("sqrt",arithmetic("add",at(var("variance"),var("axis")),arithmetic("mul",
                arithmetic("mul",at(get(var("anchor"),"/sigma"),var("axis")),at(array(var("width"),var("height")),var("axis"))),
                arithmetic("mul",at(get(var("anchor"),"/sigma"),var("axis")),at(array(var("width"),var("height")),var("axis"))))))))),
        signalEnergy=var("energy"),featureStrength=var("strength"),correspondenceProbability=var("probability"),pixelWindow=array(var("left"),var("top"),var("right"),var("bottom")),
        source=get(var("view"),"/reference"),semanticCorrespondence=const("owned-inferred"),canonicalFact=const(False)),
        record(state=const("uncertain"),reason=const("image-support-is-not-localized")))),record(state=const("unsupported"),reason=const("insufficient-actual-image-signal")))),
        record(state=branch(compare("ne",get(var("anchor"),"/visibility"),const("visible")),get(var("anchor"),"/visibility"),
            branch(compare("lt",var("probability"),const(policy["minimum_confidence"])),const("uncertain"),const("unsupported"))),
            reason=const("visibility-or-calibrated-confidence-does-not-support-measurement")))))
    f["reference.anchor"]=function(["asset","view","anchor"],bind([
        ("components",filter_(get(var("asset"),"/components"),"component",compare("eq",get(var("component"),"/id"),get(var("anchor"),"/component")))),
        ("component",at(require(compare("eq",length(var("components")),const(1)),var("components"),"actual-reference-component-identity"),const(0))),
        ("vertex",get(var("anchor"),"/vertex")),
        ("vertex",require(and_(kind_is(var("vertex"),"integer"),compare("ge",var("vertex"),const(0)),compare("lt",var("vertex"),length(get(var("component"),"/vertices")))),var("vertex"),"actual-reference-vertex-identity")),
        ("measured",call("reference.measure",var("view"),var("anchor"))),
    ],merge(var("measured"),record(component=get(var("component"),"/id"),vertex=var("vertex"),point=at(get(var("component"),"/vertices"),var("vertex")),proposal=var("anchor")))))
    f["reference.view"]=function(["asset","view","proposal","override"],bind([
        ("identities",map_(get(var("proposal"),"/anchors"),"anchor",array(get(var("anchor"),"/component"),get(var("anchor"),"/vertex")))),
        ("unique",require(compare("eq",length(var("identities")),length({"op":"unique","value":var("identities")})),const(True),"unique-actual-reference-correspondences")),
        ("measurements",map_(get(var("proposal"),"/anchors"),"anchor",call("reference.anchor",var("asset"),var("view"),var("anchor")))),
        ("rows",{"op":"sort","value":filter_(var("measurements"),"row",compare("eq",get(var("row"),"/state"),const("measured-image-support"))),
            "key":array(get(var("item"),"/component"),get(var("item"),"/vertex"))}),
        ("fit",filter_(var("rows"),"row",compare("ne",integer("rem",var("index"),const(policy["anchor_holdout_stride"])),const(0)))),
        ("heldout",filter_(var("rows"),"row",compare("eq",integer("rem",var("index"),const(policy["anchor_holdout_stride"])),const(0)))),
        ("camera",branch(compare("eq",var("override"),const(None)),{"op":"geometry.fit-camera","fit":var("fit"),"heldout":var("heldout"),"model":get(var("proposal"),"/model"),"policy":const(policy["camera"])},
            require(compare("eq",get(var("override"),"/source"),get(var("view"),"/reference/handle")),
                require(and_(kind_is(get(var("override"),"/matrix"),"array"),compare("eq",length(get(var("override"),"/matrix")),const(3)),
                    all_(get(var("override"),"/matrix"),"row",and_(kind_is(var("row"),"array"),compare("eq",length(var("row")),const(4)),
                        all_(var("row"),"scalar",or_(kind_is(var("scalar"),"number"),kind_is(var("scalar"),"integer")))))),
                    merge(var("override"),record(state=const("fitted"),origin=const("explicit-source-calibration"),epistemic=const("owner-supplied-camera"),calibrationEstablished=const(False))),
                    "actual-finite-source-camera-matrix-required"),"calibrated-camera-must-name-the-actual-original"))),
    ],record(view=get(var("proposal"),"/view"),camera=merge(var("camera"),record(source=get(var("view"),"/reference/handle"))),
        measurements=var("measurements"),observations=var("rows"),
        cameraIndependentAnchorRows=branch(compare("eq",var("override"),const(None)),var("heldout"),var("rows")),
        source=get(var("view"),"/reference"),cameraFitCount=length(var("fit")),cameraHeldoutCount=length(var("heldout")))))
    f["reference.acquire"]=function(["asset","views","proposal","overrides"],bind([
        ("rows",get(var("proposal"),"/views")),("ids",map_(var("rows"),"row",get(var("row"),"/view"))),
        ("scope",require(and_(compare("eq",length(var("rows")),length(var("views"))),compare("eq",length(var("ids")),length({"op":"unique","value":var("ids")})),
            all_(var("ids"),"id",and_(kind_is(var("id"),"integer"),compare("ge",var("id"),const(0)),compare("lt",var("id"),length(var("views"))))),
            or_(compare("eq",length(var("overrides")),const(0)),compare("eq",length(var("overrides")),length(var("views"))))),const(True),"complete-pinned-reference-view-domain")),
        ("rows",{"op":"sort","value":var("rows"),"order":"numeric","key":get(var("item"),"/view")}),
        ("acquired",map_(var("rows"),"row",call("reference.view",var("asset"),at(var("views"),get(var("row"),"/view")),var("row"),
            branch(compare("eq",length(var("overrides")),const(0)),const(None),at(var("overrides"),get(var("row"),"/view")))))),
        ("cameras",map_(var("acquired"),"row",get(var("row"),"/camera"))),
        ("cameras_resolved",all_(var("cameras"),"camera",compare("eq",get(var("camera"),"/state"),const("fitted")))),
        ("observations",flat(map_(var("acquired"),"view",bind([
            ("heldout_view",compare("eq",integer("rem",get(var("view"),"/view"),const(policy["surface_holdout_stride"])),
                const(policy["surface_holdout_stride"]-1))),
        ],map_(branch(var("heldout_view"),get(var("view"),"/cameraIndependentAnchorRows"),get(var("view"),"/observations")),"row",
            merge(var("row"),record(view=get(var("view"),"/view"),partition=branch(var("heldout_view"),const("heldout"),const("fit")),
                cameraCalibrationScope=branch(compare("eq",get(var("view"),"/camera/origin",None),const("explicit-source-calibration")),
                    const("pinned-source-calibration"),branch(var("heldout_view"),const("unseen-camera-anchor-pixels"),const("fitting-view")))))))))),
        ("heldout_eligible",compare("gt",length(filter_(var("observations"),"row",compare("eq",get(var("row"),"/partition"),const("heldout")))),const(0))),
    ],record(state=branch(var("cameras_resolved"),branch(var("heldout_eligible"),const("ready-for-independent-surface-fit"),
            const("camera-inferred-insufficient-independent-surface-views")),const("unresolved-correspondence-or-camera")),
        cameras=var("cameras"),observations=var("observations"),views=var("acquired"),calibration=const(policy["calibration"]),
        heldoutCameraFitPixelsUsedAsSurfaceTruth=const(False),
        canonicalWrite=const(False),unobservedGeometry=const("owned-inferred"),releaseAcceptance=const("pending-independent-geometry-verification"))))
    return f

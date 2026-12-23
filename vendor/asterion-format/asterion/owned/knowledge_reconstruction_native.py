"""Portable, source-bound Knowledge fitting owned by the general File Creator.

Every fit is computed from an actually admitted observation, never from the
constructor's generated proposal. Source-work partitions, inferred semantics,
unresolved systems and numerical convergence survive the transfer into a new
file. The neutral compiler substitutes exact fitted values into actual native
mechanisms; a descriptive acquisition receipt alone is not a consumer.
"""
from __future__ import annotations

from copy import deepcopy

from ..knowledge_providers import (
    C,V,I,G as _G,A,Z,Q,R,L,T,At,List,Call,Map,Filter,Fold,Len,Merge,Concat,Both,Either,
    Require,Range,Entries,Obj,Program,ordinary_contract,finite,fail,
)

INPUTS = ("evidence", "objective", "seed", "revision")
OUTPUTS = ("fittedKnowledge", "derivative", "evidence", "uncertainty", "state",
    "sourceRevision", "canonicalWrite", "acquisitionPerformed")


def G(value, path, default=...):
    """Native get with an explicit expression or literal fallback."""
    if default is ...:
        return _G(value,path)
    return _G(value,path,default if isinstance(default,dict) and "op" in default else C(default))


def reconstruction_contract(derivative):
    return ordinary_contract("creator", "native-reconstruction/"+derivative, INPUTS, OUTPUTS)


def reconstruction_policy(value, derivative):
    if not isinstance(value, dict):
        fail("unacquired_reconstruction", "Actual native Knowledge fitting requires its acquired numerical and evidence policy", derivative=derivative)
    policy = deepcopy(value)
    if derivative=="K03":
        # Theme uses actual observed context distributions, not a reused
        # Style regression calibration or invented aesthetic thresholds.
        for field in ("maximumSources","maximumObservations","maximumSystems"):
            if type(policy.get(field)) is not int or policy[field]<=0:
                fail("invalid_reconstruction_policy","Theme observation uses an existing positive work grant",field=field)
        return policy
    for field in ("maximumSources", "maximumObservations", "maximumSystems", "maximumDimensions", "maximumBasis",
            "maximumIterations", "maximumCoordinateSweeps", "minimumFitWorks", "minimumSelectionWorks"):
        if type(policy.get(field)) is not int or policy[field] <= 0:
            fail("invalid_reconstruction_policy", "Native fitting needs an actual positive resource/evidence bound", field=field)
    for field in ("huberThreshold", "pivotTolerance", "coefficientTolerance", "kktTolerance", "lossTolerance", "maximumSelectionRms"):
        if finite(policy[field]) <= 0:
            fail("invalid_reconstruction_policy", "Native fitting needs its finite positive numerical tolerance", field=field)
    if policy["pivotTolerance"] >= 1:
        fail("invalid_reconstruction_policy","Relative native rank tolerance must distinguish actual positive pivots")
    calibration = policy.get("calibration", {})
    if calibration.get("independent") is not True or not calibration.get("revision") or not calibration.get("evidence"):
        fail("unacquired_reconstruction_calibration", "Actual held-out numerical calibration is required before native fitting is enrolled")
    if derivative == "K06":
        for field in ("periodGrid", "harmonics", "minimumTrackSamples", "maximumWarpCells", "maximumWarpBand", "maximumNativeSourceBytes", "maximumPixelsPerObservation"):
            if type(policy.get(field)) is not int or policy[field] <= 0:
                fail("invalid_motion_acquisition", "Native periodic fitting needs its actual bounded search/alignment extent", field=field)
        if not 0 < finite(policy["minimumPeriod"]) < finite(policy["maximumPeriod"]) or policy["periodGrid"] < 2:
            fail("invalid_motion_acquisition", "Native periodic fitting requires an ordered observed period search domain")
        numerics=policy.get("observationNumerics")
        if not isinstance(numerics,dict) or set(numerics)!={"maximumExpressionNodes","maximumExpressionDepth","continuous"}:
            fail("invalid_motion_acquisition","Source trajectory observation needs its bounded owned numerical policy")
        for field in ("maximumExpressionNodes","maximumExpressionDepth"):
            if type(numerics.get(field)) is not int or numerics[field]<=0:
                fail("invalid_motion_acquisition","Source observer expression bounds must be positive",field=field)
        angular=policy.get("angularSource")
        if angular is not None:
            names={"maximumQuaternionNormError","maximumPerpendicularQuaternion","maximumPerpendicularTangent","maximumUnaliasedAnglePerKnot"}
            if (not isinstance(angular,dict) or set(angular)!=names or any(finite(angular[k])<=0 for k in names)
                    or angular["maximumQuaternionNormError"]>=1. or angular["maximumPerpendicularQuaternion"]>=1.
                    or angular["maximumUnaliasedAnglePerKnot"]>=3.141592653589793):
                fail("invalid_motion_acquisition","Original angular Motion sources require bounded observable hinge charts")
        stereo=policy.get("stereoHingeSource")
        if stereo is not None:
            numeric={"maximumRayGapMetres","maximumReprojectionPixels","maximumArmErrorMetres","minimumTriangulationSine",
                     "maximumUnaliasedAnglePerKnot","maximumAngularSigmaRad","minimumBaselineMetres"}
            if (not isinstance(stereo,dict) or set(stereo)!=numeric or any(finite(stereo[k])<=0 for k in numeric)
                    or stereo["minimumTriangulationSine"]>=1. or stereo["maximumUnaliasedAnglePerKnot"]>=3.141592653589793
                    or stereo["maximumAngularSigmaRad"]>=stereo["maximumUnaliasedAnglePerKnot"]*.5):
                fail("invalid_motion_acquisition","Original stereo hinge requires finite metric, reprojection, temporal and uncertainty grants")
        stereo_orientation=policy.get("stereoOrientationSource")
        if stereo_orientation is not None:
            numeric={"maximumRayGapMetres","maximumReprojectionPixels","maximumArmErrorMetres","minimumTriangulationSine",
                     "maximumAngularSigmaRad","minimumBaselineMetres"}
            if (not isinstance(stereo_orientation,dict) or set(stereo_orientation)-{"maximumCameraViews"}!=numeric
                    or type(stereo_orientation.get("maximumCameraViews",2)) is not int
                    or not 2<=stereo_orientation.get("maximumCameraViews",2)<=min(16,policy["maximumSources"])
                    or any(finite(stereo_orientation[key])<=0 for key in numeric)
                    or stereo_orientation["minimumTriangulationSine"]>=1.
                    or stereo_orientation["maximumAngularSigmaRad"]>=3.141592653589793
                    or policy["maximumDimensions"]<4):
                fail("invalid_motion_acquisition","Original articulated stereo needs two rigid local marker bases and a bounded unit quaternion domain")
        texture=policy.get("originalTextureTracking")
        if texture is not None:
            numeric={"patchRadius","maximumStepPixels","maximumSecondDifferencePixels","maximumReappearanceFrames","pixelSubdivisions"}
            real={"minimumMeanSquaredContrast","maximumMeanSquaredPatchError","minimumDistinctMatchSeparation","minimumAlpha"}
            calibration_pin=texture.get("independentCalibration") if isinstance(texture,dict) else None
            automatic_seed=texture.get("automaticSeed") if isinstance(texture,dict) else None
            if (not isinstance(texture,dict) or set(texture)-{"automaticSeed"}!=numeric|real|{"independentCalibration"}
                or automatic_seed is not None and (not isinstance(automatic_seed,dict)
                    or set(automatic_seed)!={"maximumCenters","maximumAlternatives"}
                    or any(type(n) is not int for n in automatic_seed.values())
                    or not 1<=automatic_seed["maximumAlternatives"]<=automatic_seed["maximumCenters"])
                or any(type(texture[k]) is not int or texture[k]<0 for k in numeric)
                or min(texture["patchRadius"],texture["maximumStepPixels"],texture["pixelSubdivisions"])<=0
                or texture["pixelSubdivisions"]&(texture["pixelSubdivisions"]-1)
                or (texture["patchRadius"]*2+1)**2>policy["maximumPixelsPerObservation"]
                or any(finite(texture[k])<=0 for k in real-{"minimumAlpha"}) or not 0<=finite(texture["minimumAlpha"])<=1
                or not isinstance(calibration_pin,dict) or set(calibration_pin)!={"partition","revision","evidenceRoot","mediaSha256"}
                or calibration_pin["partition"]!="protected-independent" or calibration_pin["revision"]!=calibration["revision"]
                or calibration_pin["evidenceRoot"] not in calibration["evidence"]
                or not isinstance(calibration_pin["mediaSha256"],str) or len(calibration_pin["mediaSha256"])!=64
                or any(symbol not in "0123456789abcdef" for symbol in calibration_pin["mediaSha256"])):
                fail("invalid_motion_acquisition","Original natural texture tracking needs signed independent appearance and work bounds")
        world_stereo=policy.get("stereoWorldPointSource")
        if world_stereo is not None:
            numeric={"maximumRayGapMetres","maximumReprojectionPixels","minimumTriangulationSine","minimumBaselineMetres",
                     "maximumPositionSigmaMetres"}
            if (not isinstance(world_stereo,dict) or set(world_stereo)!=numeric or any(finite(world_stereo[k])<=0 for k in numeric)
                    or world_stereo["minimumTriangulationSine"]>=1.
                    or world_stereo["maximumPositionSigmaMetres"]<world_stereo["maximumRayGapMetres"]):
                fail("invalid_motion_acquisition","Original world-point stereo needs signed positioning and independent camera bounds")
        continuous=numerics["continuous"]
        if (type(continuous.get("maximumIntervals")) is not int or continuous["maximumIntervals"]<=0
                or type(continuous.get("maximumDepth")) is not int or not 1<=continuous["maximumDepth"]<=53
                or not 0<finite(continuous["minimumParameterWidth"])<=1 or finite(continuous["scaledTolerance"])<=0):
            fail("invalid_motion_acquisition","Source event and flow enclosure needs bounded independent precision")
    if derivative == "K05" and policy.get("acoustics") is not None:
        acoustic=policy["acoustics"]
        for field in ("maximumObservations","maximumPartials","maximumSamples","maximumSourceBytes","maximumIterations","minimumFitWorks","minimumSelectionWorks"):
            if type(acoustic.get(field)) is not int or acoustic[field]<=0:
                fail("invalid_acoustic_acquisition","Actual acoustic fit needs positive original-source, topology and work bounds",field=field)
        for field in ("rankTolerance","lossTolerance","maximumSelectionRms","maximumSelectionAmplitudeRms"):
            if finite(acoustic[field])<=0:
                fail("invalid_acoustic_acquisition","Acoustic identification requires finite positive independent numerical tolerances",field=field)
        if acoustic["rankTolerance"]>=1:
            fail("invalid_acoustic_acquisition","The acoustic rank tolerance must distinguish actual positive pivots")
    return policy


def Not(value): return {"op":"not", "value":value}
def Unique(value): return {"op":"unique", "value":value}
def Flat(value): return Fold(value,C([]),Concat(V("acc"),V("item")))
def All(value, predicate, name="item"): return Q("eq",Len(Filter(value,predicate,name)),Len(value))
def Sum(value): return Fold(value,C(0.0),A("add",V("acc"),V("item")))
def Max(value): return Fold(value,C(0.0),A("max",V("acc"),V("item")))
def Set(vector, index, value): return Map(Range(C(0),Len(vector)),T(Q("eq",V("coordinate"),index),value,At(vector,V("coordinate"))),"coordinate")


def common_functions(policy, derivative):
    functions = {}
    def define(name, args, body): functions[name] = {"parameters":args,"body":body}
    define("fit.dot", ["a","b"], Require(Q("eq",Len(V("a")),Len(V("b"))),
        Sum(Map(Range(C(0),Len(V("a"))),A("mul",At(V("a"),V("item")),At(V("b"),V("item"))))),"actual-fit-vector-extent"))
    define("fit.roots", ["rows"], Unique(Flat(Map(V("rows"),G(V("item"),"/sourceRoots")))))
    define("fit.source-roots",["source"],Unique(Concat(List(G(V("source"),"/root")),G(G(V("source"),"/provenance",{}),"/sources",[]))))
    define("fit.works", ["rows"], Unique(Map(V("rows"),G(V("item"),"/sourceWork"))))
    define("fit.scope", ["rows"], R(sourceRoots=Call("fit.roots",V("rows")), sourceWorks=Call("fit.works",V("rows")),
        extractorRevisions=Unique(Map(V("rows"),G(V("item"),"/extractorRevision"))),
        observationStates=Unique(Map(V("rows"),G(V("item"),"/epistemic"))), independentAcceptance=C(False)))
    # Native records may contain independently measured data. Learned source
    # observations remain explicitly inferred, with the original byte identity
    # and acquired observer revision retained by the actual host invocation.
    native_payload = G(G(V("source"),"/native",{}),"/payload",G(V("source"),"/native",{}))
    prepared_revision={"op":"digest","domain":"actual-native-preparation-scope","value":R(root=G(V("source"),"/root"),
        preparation=G(G(V("source"),"/provenance",{}),"/preparation",{}))}
    wrappers = Concat(List(R(native=native_payload,epistemic=G(V("source"),"/epistemic","prepared-native-evidence"),
            sourceRevision=G(G(V("source"),"/source",{}),"/revision",prepared_revision),claimsCanonicalTruth=C(False))),
        G(G(V("source"),"/native",{}),"/observations",[]))
    define("fit.packages",["source"],Map(Filter(wrappers,
        Both(Q("ne",G(G(V("observation"),"/native",{}),"/reconstructionEvidence",False),C(False)),
            Q("eq",G(G(G(V("observation"),"/native",{}),"/reconstructionEvidence",{}),"/derivative",False),C(derivative))),"observation"),
        L([("package",G(G(V("observation"),"/native"),"/reconstructionEvidence"))],Require(Both(
            Q("eq",G(V("package"),"/schema"),C("asterion.native-reconstruction-evidence/1")),
            Q("eq",G(V("package"),"/derivative"),C(derivative)), Q("eq",G(V("observation"),"/claimsCanonicalTruth",False),C(False)),
            Q("le",Len(G(V("package"),"/observations")),C(policy["maximumObservations"]))),
            R(package=V("package"),source=V("source"),epistemic=G(V("observation"),"/epistemic"),
                extractorRevision=G(V("observation"),"/sourceRevision")),"actual-source-bound-reconstruction-package")),"observation"))
    row=V("row")
    define("fit.rows",["packages","roots"],L([("rows",Flat(Map(V("packages"),Map(G(G(V("package"),"/package"),"/observations"),
        Require(Both(Q("gt",Len(G(row,"/id")),C(0)),Q("gt",Len(G(row,"/sourceWork")),C(0)),
            Q("in",G(row,"/partition"),C(["fit","selection"])),
            Q("gt",Len(G(row,"/sourceRoots")),C(0)), All(G(row,"/sourceRoots"),Q("in",V("item"),V("roots"))),
            Q("gt",Len(Filter(G(row,"/sourceRoots"),Q("in",V("item"),Call("fit.source-roots",G(V("package"),"/source"))))),C(0)),
            Q("in",G(row,"/sourceWork"),G(G(V("package"),"/source"),"/groups",G(G(G(V("package"),"/source"),"/provenance",{}),"/groups",[])))),
            Merge(row,R(sourceRoots=Unique(Concat(G(row,"/sourceRoots"),List(G(G(V("package"),"/source"),"/root")))),
                sourceMeasurementRoot=G(G(V("package"),"/source"),"/root"),
                extractorRevision=G(V("package"),"/extractorRevision"),epistemic=G(V("package"),"/epistemic"))),
            "actual-observation-source-and-work-partition"),"row"),"package")))],
        Require(Both(Q("le",Len(V("rows")),C(policy["maximumObservations"])),
            Q("eq",Len(Unique(Map(V("rows"),G(V("item"),"/id")))),Len(V("rows"))),
            All(Call("fit.works",V("rows")),Q("eq",Len(Unique(Map(Filter(V("rows"),Q("eq",G(V("row"),"/sourceWork"),V("work")),"row"),
                G(V("item"),"/partition")))),C(1)),"work"),
            Call("music.source-splits",V("rows")) if derivative=="K05" else C(True)),V("rows"),"source-work-separated-native-measurements")))
    define("fit.envelope",["rows","kind","value","uncertainty"],R(schema=C("asterion.native-fitted-knowledge/1"),derivative=C(derivative),
        kind=V("kind"),value=V("value"),sourceScope=Call("fit.scope",V("rows")),uncertainty=V("uncertainty"),independentlyAccepted=C(False)))
    define("fit.missing",["system","reason"],R(scope=V("system"),status=C("incomplete"),missingObligations=List(V("reason")),
        sourceRevision=I("/revision"),independentlyAccepted=C(False)))
    return functions


def regression_functions(policy):
    """Source-balanced Huber IRLS with an actual bounded coordinate solve.

    Every accepted iteration carries box-KKT and loss/convergence witnesses.
    Rank is checked on the actual unregularized normal matrix by a bounded
    positive-definite factorization. A deficient design or exhausted work
    slice does not acquire a rule.
    """
    f={}
    def define(name,args,body): f[name]={"parameters":args,"body":body}
    define("reg.residual",["row","beta"],Map(Range(C(0),Len(V("beta"))),
        A("sub",Call("fit.dot",G(V("row"),"/x"),At(V("beta"),V("output"))),At(G(V("row"),"/y"),V("output"))),"output"))
    define("reg.distance",["row","beta"],A("div",A("sqrt",Sum(Map(Call("reg.residual",V("row"),V("beta")),A("mul",V("item"),V("item"))))),G(V("row"),"/sigma")))
    define("reg.weights",["rows","beta"],Map(V("rows"),L([("distance",Call("reg.distance",V("row"),V("beta"))),
        ("count",Len(Filter(V("rows"),Q("eq",G(V("item"),"/sourceWork"),G(V("row"),"/sourceWork")))))],
        A("div",T(Q("le",V("distance"),C(policy["huberThreshold"])),C(1.0),A("div",C(policy["huberThreshold"]),V("distance"))),
            A("mul",V("count"),G(V("row"),"/sigma"),G(V("row"),"/sigma")))),"row"))
    define("reg.loss",["rows","beta"],Sum(Map(V("rows"),L([("distance",Call("reg.distance",V("row"),V("beta"))),
        ("count",Len(Filter(V("rows"),Q("eq",G(V("item"),"/sourceWork"),G(V("row"),"/sourceWork")))))],
        A("div",T(Q("le",V("distance"),C(policy["huberThreshold"])),A("mul",C(.5),V("distance"),V("distance")),
            A("mul",C(policy["huberThreshold"]),A("sub",V("distance"),C(.5*policy["huberThreshold"])))),V("count"))),"row")))
    define("reg.gram",["rows","weights","width"],Map(Range(C(0),V("width")),Map(Range(C(0),V("width")),
        Sum(Map(Range(C(0),Len(V("rows"))),A("mul",At(V("weights"),V("i")),At(G(At(V("rows"),V("i")),"/x"),V("a")),
            At(G(At(V("rows"),V("i")),"/x"),V("b"))),"i")),"b"),"a"))
    define("reg.right",["rows","weights","width","output"],Map(Range(C(0),V("width")),
        Sum(Map(Range(C(0),Len(V("rows"))),A("mul",At(V("weights"),V("i")),At(G(At(V("rows"),V("i")),"/x"),V("a")),
            At(G(At(V("rows"),V("i")),"/y"),V("output"))),"i")),"a"))
    gradient=A("sub",Call("fit.dot",At(V("matrix"),V("j")),V("coefficients")),At(V("right"),V("j")))
    coordinate=L([("gradient",gradient),("diagonal",At(At(V("matrix"),V("j")),V("j"))),
        ("next",Require(Q("gt",V("diagonal"),C(policy["pivotTolerance"])),
            A("max",At(At(V("bounds"),V("j")),C(0)),A("min",At(At(V("bounds"),V("j")),C(1)),
                A("sub",At(V("coefficients"),V("j")),A("div",V("gradient"),V("diagonal"))))),"identified-native-fit-coordinate"))],
        Set(V("coefficients"),V("j"),V("next")))
    violation=L([("g",gradient),("x",At(V("coefficients"),V("j"))),("interval",At(V("bounds"),V("j")))],
        T(Q("eq",At(V("interval"),C(0)),At(V("interval"),C(1))),C(0.0),
          T(Q("le",V("x"),At(V("interval"),C(0))),A("max",C(0.0),A("neg",V("g"))),
            T(Q("ge",V("x"),At(V("interval"),C(1))),A("max",C(0.0),V("g")),A("abs",V("g"))))))
    define("reg.kkt",["matrix","right","bounds","coefficients"],Max(Map(Range(C(0),Len(V("right"))),violation,"j")))
    # A pure positive-definite factorization gives an explicit owned
    # underidentification predicate before a numerical failure can abort other
    # independently reconstructable systems. Cancellation/resource failures
    # still propagate and cannot be caught as a rejected scientific model.
    product=Sum(Map(Range(C(0),V("j")),A("mul",At(V("column"),V("k")),
        T(Q("eq",V("i"),V("j")),At(V("column"),V("k")),At(At(V("lower"),V("j")),V("k")))),"k"))
    factor=L([("remainder",A("sub",At(At(V("matrix"),V("i")),V("j")),product))],
        T(Q("eq",V("i"),V("j")),Require(Q("gt",V("remainder"),A("mul",C(policy["pivotTolerance"]),V("scale"))),
            A("sqrt",V("remainder")),"underidentified-native-regression-design"),
            A("div",V("remainder"),At(At(V("lower"),V("j")),V("j")))))
    define("reg.rank",["matrix"],L([("scale",Max(Map(Range(C(0),Len(V("matrix"))),At(At(V("matrix"),V("item")),V("item")))))],
        Fold(Range(C(0),Len(V("matrix"))),C([]),Concat(V("lower"),List(Fold(Range(C(0),Z("add",V("i"),C(1))),C([]),
            Concat(V("column"),List(factor)),"j","column"))),"i","lower")))
    define("reg.coordinate",["matrix","right","bounds","initial"],L([
        ("rankWitness",Call("reg.rank",V("matrix"))),
        ("state",Fold(C(list(range(policy["maximumCoordinateSweeps"]))),R(coefficients=V("initial"),done=C(False),kkt=C(False)),
            T(G(V("acc"),"/done"),V("acc"),L([("coefficients",Fold(Range(C(0),Len(V("right"))),G(V("acc"),"/coefficients"),coordinate,"j","coefficients")),
                ("kkt",Call("reg.kkt",V("matrix"),V("right"),V("bounds"),V("coefficients")))],R(coefficients=V("coefficients"),
                    done=Q("le",V("kkt"),C(policy["kktTolerance"])),kkt=V("kkt")))))),
    ],Require(G(V("state"),"/done"),V("state"),"bounded-native-fit-needs-more-coordinate-work")))
    coefficient_delta=Max(Map(Range(C(0),Len(V("beta"))),
        Max(Map(Range(C(0),Len(At(V("beta"),V("a")))),
            A("abs",A("sub",At(At(V("beta"),V("a")),V("b")),At(At(V("next"),V("a")),V("b")))),"b")),"a"))
    step=L([("beta",G(V("acc"),"/beta")),("weights",Call("reg.weights",V("rows"),V("beta"))),
        ("matrix",Call("reg.gram",V("rows"),V("weights"),Len(G(At(V("rows"),C(0)),"/x")))),
        ("solves",Map(Range(C(0),Len(V("beta"))),Call("reg.coordinate",V("matrix"),
            Call("reg.right",V("rows"),V("weights"),Len(At(V("beta"),V("output"))),V("output")),At(V("bounds"),V("output")),At(V("beta"),V("output"))),"output")),
        ("next",Map(V("solves"),G(V("item"),"/coefficients"))),
        ("loss",Call("reg.loss",V("rows"),V("next"))),
        ("delta",coefficient_delta),
        ("improvement",A("sub",G(V("acc"),"/loss"),V("loss"))),
        ("monotone",Require(Q("ge",V("improvement"),A("neg",A("mul",C(policy["lossTolerance"]),A("max",C(1.0),G(V("acc"),"/loss"))))),C(True),"native-robust-loss-monotone"))],
        R(beta=V("next"),loss=V("loss"),done=Both(Q("le",V("delta"),C(policy["coefficientTolerance"])),
            Q("le",A("abs",V("improvement")),A("mul",C(policy["lossTolerance"]),A("max",C(1.0),G(V("acc"),"/loss"))))),
            kkt=Map(V("solves"),G(V("item"),"/kkt")),iterations=Z("add",G(V("acc"),"/iterations"),C(1))))
    define("reg.fit",["rows","bounds","initial"],L([("state",Fold(C(list(range(policy["maximumIterations"]))),
        R(beta=V("initial"),loss=Call("reg.loss",V("rows"),V("initial")),done=C(False),iterations=C(0)),
        T(G(V("acc"),"/done"),V("acc"),step)))],Require(G(V("state"),"/done"),V("state"),"bounded-native-robust-fit-needs-more-work")))
    return f


def compile_reconstruction(namespace, plan, operations):
    derivative=plan["derivative"]
    policy=reconstruction_policy(plan["reconstruction_policy"],derivative)
    functions=common_functions(policy,derivative)
    if derivative == "K03":
        from ..knowledge_theme_native_fit import theme_functions
        functions.update(theme_functions(policy))
    elif derivative == "K04":
        from ..knowledge_style_native_fit import style_functions
        from ..knowledge_style_native_evidence import style_source_functions
        functions.update(style_functions(policy))
        functions.update(style_source_functions(namespace,plan,operations))
    elif derivative == "K05":
        from ..knowledge_music_native_fit import music_functions, music_source_functions
        functions.update(music_functions(policy))
        functions.update(music_source_functions(namespace,plan,operations))
    elif derivative == "K06":
        from ..knowledge_motion_native_fit import motion_functions
        from ..knowledge_motion_native_evidence import motion_source_functions
        functions.update(motion_functions(policy))
        functions.update(motion_source_functions(namespace,plan,operations))
    else:
        fail("unacquired_reconstruction", "No native reconstruction implementation was enrolled for this derivative", derivative=derivative)
    body=L([("sources",Require(Q("le",Len(I("/evidence")),C(policy["maximumSources"])),I("/evidence"),"bounded-native-reconstruction-sources")),
        ("roots",Map(V("sources"),G(V("item"),"/root"))),
        ("uniqueRoots",Require(Q("eq",Len(Unique(V("roots"))),Len(V("roots"))),C(True),"distinct-native-reconstruction-roots")),
        ("packages",Flat(Map(V("sources"),Call("fit.packages",V("item"))))),
        ("scopeRoots",Unique(Flat(Map(V("sources"),Call("fit.source-roots",V("item")))))),
        ("rows",Map(Call("fit.rows",V("packages"),V("scopeRoots")),Call("music.prepare-source",V("item")))
            if derivative=="K05" and policy.get("acoustics") is not None else
            Call("motion.source.prepare",Call("fit.rows",V("packages"),V("scopeRoots"))) if derivative=="K06" else Call("fit.rows",V("packages"),V("scopeRoots"))),
        ("systems",Unique(Map(V("rows"),G(V("item"),"/system")))),
        ("bounded",Require(Q("le",Len(V("systems")),C(policy["maximumSystems"])),C(True),"bounded-native-reconstruction-systems")),
        ("results",Map(V("systems"),Call("fit.system",V("system"),Filter(V("rows"),Q("eq",G(V("item"),"/system"),V("system")))),"system")),
        ("successful",Filter(V("results"),Q("eq",G(V("item"),"/state"),C("fitted")))),
        ("unresolved",Filter(V("results"),Q("ne",G(V("item"),"/state"),C("fitted"))))],
        R(fittedKnowledge=Obj(Map(V("successful"),List(G(V("item"),"/system"),G(V("item"),"/fit")))),
            derivative=C(derivative),evidence=V("roots"),uncertainty=Concat(Map(V("unresolved"),G(V("item"),"/uncertainty")),
                T(Q("eq",Len(V("systems")),C(0)),List(Call("fit.missing",C(derivative),C("No actual supported native reconstruction observations are available"))),C([]))),
            state=T(Q("gt",Len(V("successful")),C(0)),C("fitted-unaccepted-native-knowledge"),C("missing-independent-native-evidence")),
            sourceRevision=I("/revision"),canonicalWrite=C(False),acquisitionPerformed=C(False)))
    if derivative=="K05" and plan.get("vocal_policy") is not None:
        from .character_reconstruction_native import compile_character_reconstruction
        voice=compile_character_reconstruction(namespace,plan,operations)
        functions.update(voice["functions"])
        body=L([("musical",body),("vocal",voice["body"]),
            ("fits",Merge(G(V("musical"),"/fittedKnowledge"),G(V("vocal"),"/fittedKnowledge")))],
            Merge(V("musical"),R(fittedKnowledge=V("fits"),
                uncertainty=Concat(G(V("musical"),"/uncertainty"),G(V("vocal"),"/uncertainty")),
                state=T(Q("gt",Len(Entries(V("fits"))),C(0)),C("fitted-unaccepted-native-knowledge"),G(V("musical"),"/state")))))
    return Program(body,functions)

"""Original finite K06 angular observations on the actual editable E01 hinge."""
from math import isfinite
from ..knowledge_motion import _rational
from ..knowledge_motion_native_finite import OPERATION,contract
from ..knowledge_providers import A,At,Both,C,Filter,Fold,G,L,Len,Map,Q,R,Require,T,V
from .contracts import OwnedFault
from .production_native import scoped_request

CLIP="finiteVectorMotionSource"
SYSTEM="finiteVectorMotionSystem"
START="finiteVectorMotionStartMillis"


def clip_slot():
    return {"id":CLIP,"label":"Observed 2D hinge Motion","semanticRole":"asterion:motion/system","multiple":False,
            "required":False,"operation":OPERATION,"requiredProfile":"K06","requiredContract":contract()}


def defaults():
    return {CLIP:None,SYSTEM:"",START:0}


def controls():
    return [{"id":START,"label":"Observed Motion start","type":"integer","minimum":0,
             "maximum":86_400_000,"units":"ms","default":0}]


def enroll(asset,actual,extent):
    if asset is None:
        return []
    if (not isinstance(asset,dict) or set(asset)!={"schema","evidence"}
            or asset["schema"]!="asterion.native-vector-hinge-acquisition/1" or not isinstance(asset["evidence"],list)
            or not 1<=len(asset["evidence"])<=64 or any(not isinstance(k,str) for k in asset["evidence"])
            or len(set(asset["evidence"]))!=len(asset["evidence"])):
        raise OwnedFault("invalid_vector_hinge_acquisition","The exact independently enrolled vector hinge roster is required")
    _,height,width=extent
    def vector(value,n):
        return isinstance(value,list) and len(value)==n and all(type(v) in (int,float) and isfinite(v) for v in value)
    def label(value):
        return isinstance(value,str) and 1<=len(value.encode())<=256 and value!="self"
    def sha(value):
        return isinstance(value,str) and len(value)==64 and all(v in "0123456789abcdef" for v in value)
    rows=[];seen=set()
    for root in asset["evidence"]:
        rec=actual.get(root)
        if not isinstance(rec,dict) or not isinstance(rec.get("native"),dict) or not isinstance(rec.get("source"),dict):
            raise OwnedFault("invalid_vector_hinge_acquisition","No actual admitted evidence for this vector hinge")
        row=rec["native"].get("directVectorHingeCalibration")
        if (not isinstance(row,dict) or set(row)!={"schema","partition","drawingDigest","layer","drawingFrame",
                "pivotPx","right","down","motion","domain"}
                or row["schema"]!="asterion.native-original-vector-hinge-calibration/1" or row["partition"]!="protected-independent"
                or not sha(rec.get("sha256")) or not sha(row["drawingDigest"])
                or any(not label(row[k]) for k in ("layer","drawingFrame"))
                or not vector(row["pivotPx"],2) or not 0<=row["pivotPx"][0]<width or not 0<=row["pivotPx"][1]<height
                or any(not vector(row[k],3) for k in ("right","down"))
                or not isinstance(row["motion"],dict) or set(row["motion"])!={"namespace","revision","frame"}
                or any(not label(v) for v in row["motion"].values())
                or not label(rec["source"].get("namespace")) or not label(rec["source"].get("revision"))
                or rec["source"]["namespace"]==row["motion"]["namespace"]
                or not isinstance(row["domain"],dict) or row["domain"].get("quantity")!="component-hinge-angle"
                or not vector(row["domain"].get("axis"),3) or not vector(row["domain"].get("pivot"),3)):
            raise OwnedFault("invalid_vector_hinge_acquisition","Vector hinge needs real orthographic axes and an independently identified original pivot/domain")
        dot=lambda a,b:sum(x*y for x,y in zip(a,b))
        a,b=row["right"],row["down"]; z=row["domain"]["axis"]
        cross=[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]]
        sign=dot(cross,z)
        if (max(abs(dot(a,a)-1),abs(dot(b,b)-1),abs(dot(z,z)-1),abs(dot(a,b)),abs(dot(a,z)),abs(dot(b,z)))>1e-9
                or abs(abs(sign)-1)>1e-9):
            raise OwnedFault("invalid_vector_hinge_acquisition","An arbitrary tilted or perspective hinge does not have the same native 2D angular law")
        key=(row["drawingDigest"],row["motion"]["namespace"],row["motion"]["revision"],row["layer"])
        if key in seen:
            raise OwnedFault("invalid_vector_hinge_acquisition","Duplicate calibrated vector hinge binding")
        seen.add(key)
        rows.append({**row,"sign":1 if sign>0 else -1,
            "evidence":{"root":root,"source":rec["source"],"sha256":rec["sha256"]}})
    return rows


def functions(policy):
    if not policy:
        return {}
    raw,source,pin,times,duration=(V(v) for v in ("raw","source","pin","times","duration"))
    clip=G(raw,"/"+CLIP,C(None))
    start=V("start")
    admitted=V("admitted")
    source_times=Map(times,_rational(V("item"),offset=start))
    cal=V("cal")
    result=G(V("reply"),"/result")
    match=Filter(C(policy),Both(Q("eq",G(V("item"),"/drawingDigest"),G(pin,"/sourceDigest")),
        Q("eq",G(V("item"),"/drawingFrame"),G(source,"/frame")),
        Q("eq",G(V("item"),"/motion/namespace"),G(clip,"/namespace")),
        Q("eq",G(V("item"),"/motion/revision"),G(clip,"/revision")),
        Q("eq",G(V("item"),"/domain"),G(result,"/domain"))))
    layer=At(Require(Q("eq",Len(V("layers")),C(1)),V("layers"),"one-independent-original-vector-hinge-layer"),C(0))
    right=G(V("item"),"/derivativeFromRight",C(None))
    measured=G(V("item"),"/value")
    samples=Map(G(admitted,"/samples"),R(originalTime=G(V("item"),"/time"),
        value=Map(measured,A("mul",G(cal,"/sign"),V("angle")),"angle"),
        derivative=Map(T(Q("eq",right,C(None)),G(V("item"),"/derivativeFromLeft"),right),
            A("mul",G(cal,"/sign"),V("angle")),"angle")))
    end=_rational(duration,offset=start)
    support=G(admitted,"/supportedSegments")
    overlap=Filter(support,Both(Q("lt",G(V("item"),"/start"),end),Q("gt",G(V("item"),"/end"),start)))
    coverage=Fold(overlap,R(last=start,valid=C(True)),R(last=G(V("item"),"/end"),
        valid=Both(G(V("acc"),"/valid"),Q("le",G(V("item"),"/start"),G(V("acc"),"/last")),
            Q("gt",G(V("item"),"/end"),G(V("acc"),"/last")))))
    samples_good=Filter(samples,Both(Q("eq",Len(G(V("item"),"/value")),C(1)),Q("eq",Len(G(V("item"),"/derivative")),C(1))))
    body=T(Q("eq",clip,C(None)),C([]),L([
        ("start",Require(Both(Q("ge",G(raw,"/"+START),C(0)),Q("ne",G(clip,"/revision"),C("self"))),
            _rational(G(raw,"/"+START),scale=C({"numerator":1,"denominator":1000})),"exact-nonnegative-observed-hinge-clock")),
        ("reply",{"op":"native.invoke","request":scoped_request(clip,operation=C(OPERATION),expectedProfile=C("K06"),
            expectedRequiredContract=C(contract()),inputs=R(system=G(raw,"/"+SYSTEM),times=source_times))}),
        ("cal",At(Require(Q("eq",Len(match),C(1)),match,"original-vector-pivot-needs-one-signed-orthographic-calibration"),C(0))),
        ("layers",Filter(G(source,"/layers"),Both(Q("eq",G(V("item"),"/id"),G(cal,"/layer")),
            Q("eq",G(V("item"),"/independentPlanar",C(False)),C(True))))),
        ("layer",layer),
        ("admitted",Require(Both(Q("eq",G(V("reply"),"/namespace"),G(clip,"/namespace")),
            Q("eq",G(V("reply"),"/revision"),G(clip,"/revision")),Q("eq",G(result,"/state"),C("native-finite-observation")),
            Q("eq",G(result,"/wrap"),C(False)),Q("eq",G(result,"/receiverModified"),C(False)),
            Q("eq",G(result,"/clockUnits"),C("s")),Q("eq",G(result,"/frame"),G(cal,"/motion/frame")),
            Q("eq",G(result,"/domain"),G(cal,"/domain")),Q("in",G(result,"/units"),C(["rad",["rad"]])),
            Q("eq",Map(G(result,"/samples"),G(V("item"),"/time")),source_times),
            Q("eq",Len(Filter(G(result,"/samples"),Q("eq",G(V("item"),"/state"),C("supported-finite-observation")))),Len(times))),
            result,"actual-source-owned-finite-vector-hinge-field-at-the-exact-original-clock")),
        ("coverage",coverage),
        ("samples",samples),
    ],Require(Both(G(V("coverage"),"/valid"),Q("ge",G(V("coverage"),"/last"),end),
        Q("eq",Len(samples_good),Len(times))),
        {"op":"array","items":[R(layer=G(V("layer"),"/id"),effect=C("observed-hinge"),composition=C("exclusive"),
            pivot=G(cal,"/pivotPx"),samples=V("samples"),source=R(namespace=G(clip,"/namespace"),revision=G(clip,"/revision"),
                operation=C(OPERATION),system=G(admitted,"/system")),
            driver=G(admitted,"/system"),nativeLawDigest={"op":"digest","domain":"E04-native-original-vector-hinge-law/v1",
                "value":R(calibration=cal,system=G(admitted,"/system"),interval=G(admitted,"/sourceInterval"),
                    support=G(admitted,"/supportedSegments"),start=start,duration=duration)},
            hingeCalibration=G(cal,"/evidence"),correspondenceDigest=G(cal,"/evidence/sha256"),
            period=C(None),periodChoice=R(valid=C(False)))]},
        "continuous-original-finite-hinge-support-cannot-fill-gaps-or-wrap")))
    return {"vector.motion.finite-hinge":{"parameters":["raw","source","pin","times","duration"],"body":body}}

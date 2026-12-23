"""Normal D01 direct K01→E01 qualification through authorized signed native clips."""
from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
import math

from .checkpoint19_worked_fixtures import compile_worked_fixture
from .checkpoint19_wp04_scenarios import bind_worked_request
from .conformance import NativeIndependentInstrument
from .contracts import OwnedFault
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .native_experiments import exact_pointer
from .wp04_depth_observation import dot, vec

SCHEMA="asterion.wp04.d01-qualification/1"
OUTPUT="wp04-worked-observation"
ROOT="/conventional/"+OUTPUT
ATTR="/result/objects/1/payload/nativeCharacterAttribution"
CAMERA="/result/objects/1/payload/native/camera"
ARTIFACT="/result/artifacts/0"
FLASH=("geometry","deform","correspondence")
WORKED={"native_deformation":"held_out_geometry","independent_study_correspondence":"independent_plates",
        "posed_visibility":"orientation","pixel_palette_attribution":"correspondence","immutable_receiver":"provenance"}
METRICS={key:"G02/D01/"+key for key in WORKED.values()}
EQUATIONS=("D01/anchor_metres","D01/posed_anchor_metres")
_OPERATION_PREFIX="produce/drawing/"


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture","D01 direct native K01 use: "+detail)


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(char in "0123456789abcdef" for char in value)


def _ref(step,pointer):
    return {"observedStep":step,"pointer":pointer}


def _scope(sources):
    if not isinstance(sources,dict) or set(sources)!={"character","artwork"}:
        _fail("exact independent K01 and E01 authority pins are required")
    base={"namespace","revision","signedManifestChunk","closureDigest"}
    for role,record in sources.items():
        fields=base|({"mesh","feature","study","lease"} if role=="character" else {"operation","mechanism"})
        if (not isinstance(record,dict) or set(record)!=fields or any(not isinstance(value,str) or not value for value in record.values())
                or not all(_sha(record[key]) for key in base-{"namespace"})
                or (role=="character" and not all(record[key].startswith(record["namespace"]+":") for key in ("mesh","feature","study")))
                or (role=="artwork" and not (record["operation"].startswith(_OPERATION_PREFIX)
                        and len(record["operation"])>len(_OPERATION_PREFIX) and record["mechanism"].startswith(record["namespace"]+":")))):
            _fail("signed source file or actual operative closure was not pinned")
    if len({record["namespace"] for record in sources.values()})!=2:
        _fail("actual E01 receiver and unfamiliar Character require separate owner authorities")


def _assert(actual,relation,*,truth=None,literal=None):
    return {"actual":actual,"relation":relation,**({"truth":truth} if truth is not None else {"literal":literal})}


def _metric(observable,checks,policy,max_input_bytes):
    identity=METRICS[observable]
    descriptor={"operation":"evaluation.measure/"+identity,"export_policy":deepcopy(policy),"max_input_bytes":max_input_bytes,
        "specification":{"schema":"asterion.independent-measurement/1","metric":identity,"measure":"assertions","kind":"exact",
            "actual":ROOT,"truth":"/wp04D01Enrollment","maximumElements":4096,"maximumChecks":len(checks),"maximumLoss":0,
            "checks":checks,"observationScope":"D01 independently authorized unfamiliar K01, real E01 visible and cropped artwork"}}
    compile_instrument(descriptor)
    return descriptor


def _camera(value):
    if not isinstance(value,list) or len(value)!=3:
        _fail("each real output needs a separately calibrated projective matrix")
    return tuple(vec(row,4) for row in value)


def _colour(rgba):
    if not isinstance(rgba,list) or len(rgba)!=4 or any(type(value) is not int or not 0<=value<=255 for value in rgba):
        _fail("independently authored source palette needs an exact RGBA witness")


def _attribution_fields(extra):
    return {key:ATTR+"/"+key for key in ("source","feature","material","visibility","mesh",*extra)}


def compile_d01_qualification(*,sources,clip_attachment,draw_settings,cropped_principal_point,calibration,readers,
                              equation_tolerances,export_policy,max_input_bytes):
    _scope(sources)
    character,artwork=sources["character"],sources["artwork"]
    if (not isinstance(clip_attachment,dict) or set(clip_attachment)!={"method","namespace","revision","manifestChunk","policy"}
            or clip_attachment["method"]!="clipAttach" or clip_attachment["manifestChunk"]!=character["signedManifestChunk"]
            or any(clip_attachment[key]!=character[key] for key in ("namespace","revision"))
            or not isinstance(clip_attachment["policy"],dict) or clip_attachment["policy"].get("activeLease")!=character["lease"]):
        _fail("an actual owner-issued exact native K01 clip for this E01 receiver is required")
    if (not isinstance(draw_settings,dict) or {"instruction","seed","nativeDrawing"}-set(draw_settings)
            or set(draw_settings)&{"nativeCharacterMark","revision","styleSource","authorityChecks"}
            or not isinstance(draw_settings["nativeDrawing"],dict) or not isinstance(draw_settings["nativeDrawing"].get("camera"),dict)):
        _fail("same actual ordinary E01 analytic scene and seed must be admitted for the paired render, without outside style claims")
    if not isinstance(cropped_principal_point,list) or len(cropped_principal_point)!=2 or any(
            type(value) not in (int,float) or not math.isfinite(value) for value in cropped_principal_point):
        _fail("the exact authored crop move must shift only the camera principal point")
    if (not isinstance(calibration,dict) or set(calibration)!={"frame","restTriangle","studyPath","studyPointPixels","palette","rgba",
            "camera","croppedCamera","maximumErrorMetres","transforms","studyTolerancePixels"}
            or not isinstance(calibration["frame"],str) or not calibration["frame"]
            or not isinstance(calibration["studyPath"],str) or not calibration["studyPath"]
            or not isinstance(calibration["palette"],str) or not calibration["palette"]
            or not isinstance(calibration["transforms"],list) or not calibration["transforms"]
            or type(calibration["restTriangle"]) is not int or calibration["restTriangle"]<0):
        _fail("missing independently calibrated source correspondence, pose and output witnesses")
    for field in ("maximumErrorMetres","studyTolerancePixels"):
        if type(calibration[field]) not in (int,float) or not math.isfinite(calibration[field]) or calibration[field]<=0:
            _fail("independent tolerances must use finite exact scope")
    _colour(calibration["rgba"])
    vec(calibration["studyPointPixels"],2)
    _camera(calibration["camera"])
    _camera(calibration["croppedCamera"])
    if calibration["camera"]==calibration["croppedCamera"]:
        _fail("the two independently calibrated cameras must distinguish real crop visibility")
    attachment="d01-attach-character"
    mesh=_ref("geometry","/result/mesh")
    feature=_ref("marking","/records/0/id")
    def query(identity):
        return [{"request":{"method":"nativeQuery","operation":"get","kind":"objects","id":identity,"pointer":"/payload","limit":1}}]
    def invoke(operation,**inputs):
        return [{"request":{"method":"nativeInvoke","operation":operation,"inputs":inputs}}]
    marks={"source":{key:_ref(attachment,"/"+key) for key in ("namespace","revision","lease","lease_epoch","generation")},
           "mesh":mesh,"feature":feature,"markingObject":feature,"transforms":deepcopy(calibration["transforms"]),
           "frame":calibration["frame"]}
    visible=deepcopy(draw_settings)|{"nativeCharacterMark":marks,"revision":artwork["revision"],"deterministic":True}
    cropped=deepcopy(visible)
    point=[{"constant":value} for value in cropped_principal_point]
    if cropped["nativeDrawing"]["camera"].get("principalPoint")==point:
        _fail("same view cannot be relabeled as an independently adverse crop")
    cropped["nativeDrawing"]["camera"]["principalPoint"]=point
    stages={"geometry":invoke("character.geometry",mesh=character["mesh"]),
            "marking":query(character["feature"]),"study":query(character["study"]),
            "correspondence":invoke("character.correspondence",feature=feature,representation=None),
            "probe":invoke("character.deform",mesh=mesh,transforms=deepcopy(calibration["transforms"]),frame=calibration["frame"]),
            "visible":invoke(artwork["operation"],**visible),"cropped":invoke(artwork["operation"],**cropped)}
    request=bind_worked_request("D01",stages=stages,exports={f"{kind}-png":{"pointer":ARTIFACT,"kind":"inline-codec"}
                               for kind in ("visible","cropped")},readers=readers,d01_attachment=clip_attachment)
    request["wp04Qualification"]=SCHEMA
    witness={"geometry":"/result","marking":{"semanticMark":"/records/0/value/canonicalLabel",
        "anatomicalSide":"/records/0/value/anatomicalSide","orientation":"/records/0/value/orientation",
        "paletteId":"/records/0/value/paletteId","paletteLabel":"/records/0/value/paletteLabel",
        "feature":"/records/0/id","rgba":"/records/0/value/rgba"},
        "correspondence":"/result","study":{"id":"/records/0/id","viewOrientation":"/records/0/value/viewOrientation",
        "paths":"/records/0/value/paths"},"probe":"/result",
        "visible":_attribution_fields(("pixel","rgba")),"cropped":_attribution_fields(("occlusionCause",)),
        "camera":deepcopy(calibration["camera"]),"maximumErrorMetres":calibration["maximumErrorMetres"]}
    paint_scope={"schema":"asterion.character-oriented-face-paint/1","mesh":character["mesh"],
                 "triangle":calibration["restTriangle"],"feature":character["feature"],"paletteId":calibration["palette"]}
    enrollment={"sources":deepcopy(sources),"calibration":deepcopy(calibration),"expectedPaletteRGBA":deepcopy(calibration["rgba"]),
                "expectedStudyPath":calibration["studyPath"],"expectedFeature":character["feature"],"signedPaintScope":paint_scope}
    checks={
        "held_out_geometry":[_assert("/nativeOriginalTriangle","equal",truth="/calibration/restTriangle"),
                             _assert("/actualReadAnatomicalMark","equal",literal="m4"),
                             _assert("/actualReadMarkLocalOrientation","equal",literal="positive")],
        "independent_plates":[_assert("/actualIndependentStudyPath","equal",truth="/expectedStudyPath"),
                              _assert("/actualStudyCorrespondenceFeature","equal",truth="/expectedFeature")],
        "orientation":[_assert("/actualCropOcclusion","equal",literal=True),
                       _assert("/actualVisibleOnSourceAnatomicalSide","equal",literal="left"),
                       _assert("/actualCroppedAnchorOutsideByPixels","greater-or-equal",literal=1)],
        "correspondence":[_assert("/actualPaletteRGBA","equal",truth="/expectedPaletteRGBA"),
                          _assert("/actualCounterfactualWithoutK01FragmentRGBA","different",truth="/expectedPaletteRGBA"),
                          _assert("/actualReopenedPaintScope","equal",truth="/signedPaintScope")],
        "provenance":[_assert("/receiverUnchanged","equal",literal=True),
                      _assert("/actualObservedAuthorityPins","equal",truth="/scope"),
                      _assert("/actualRecordedScopedOperations","equal",literal=sorted(("get",*["character."+s for s in FLASH])))],
    }
    enrollment["scope"]=[{key:sources[role][key] for key in ("namespace","revision","signedManifestChunk","closureDigest")}
                         for role in ("character","artwork")]
    measures=[_metric(key,rows,export_policy,max_input_bytes) for key,rows in checks.items()]
    equations=compile_worked_fixture("D01",selectors={"anchor_metres":ROOT+"/actualRestAnchorMetres",
                                    "posed_anchor_metres":ROOT+"/actualPosedAnchorMetres"},tolerances=equation_tolerances,
                                    export_policy=export_policy,max_input_bytes=max_input_bytes,maximum_elements=64,maximum_checks=2)
    return {"schema":SCHEMA,"request":request,"truth":{"wp04UnfamiliarCharacter":witness,"wp04D01Enrollment":enrollment,
            **equations["protectedTruth"]},"independent_measurements":[*measures,*equations["independent_measurements"]]}


def _viewport(camera,world):
    """Independently project the reopened posed anchor through actual E01 camera axes."""
    origin=vec(camera["origin"],3)
    rel=tuple(coord-o for coord,o in zip(world,origin,strict=True))
    depth=dot(rel,vec(camera["forward"],3))
    if not Fraction(camera["near"])<=depth<=Fraction(camera["far"]):
        _fail("cropped visible-pose comparison cannot substitute a near/far clipping event")
    if camera["projection"]=="perspective":
        factor=Fraction(camera["focalPixels"])/depth
    elif camera["projection"]=="orthographic":
        factor=Fraction(camera["pixelsPerUnit"])
    else:
        _fail("artist camera has no independently admissible projection")
    cx,cy=vec(camera["principalPoint"],2)
    return (cx+factor*dot(rel,vec(camera["right"],3)),cy-factor*dot(rel,vec(camera["up"],3)))


def _study_locator(study,locator):
    """Read the actual editable polyline point or a cubic control segment."""
    if not isinstance(locator,dict) or not isinstance(locator.get("path"),str) or not locator["path"].startswith("/paths/"):
        _fail("study registration must address a genuine independently edited drawing path")
    path=exact_pointer(study,locator["path"])
    if path.get("id")!=locator["id"]:
        _fail("study locator no longer reaches its actual original editable path")
    kind=locator["kind"]
    if kind=="path-point" and isinstance(path.get("points"),list):
        index=locator.get("index")
        points=path["points"]
        if type(index) is not int or not 0<=index<len(points):
            _fail("editable path point is absent")
        return vec(points[index],2)
    if kind=="bezier-parameter":
        index=locator.get("segment")
        t=locator.get("parameter")
        if type(index) is not int or not isinstance(path.get("segments"),list) or not 0<=index<len(path["segments"]):
            _fail("editable Bezier segment is absent")
        points=path["segments"][index]
        if not isinstance(points,list) or len(points)!=4 or type(t) not in (int,float) or not 0<=t<=1:
            _fail("actual editable Bezier segment has no normalized cubic parameter")
        t=Fraction(t)
        controls=[vec(row,2) for row in points]
        weights=((1-t)**3,3*t*(1-t)**2,3*t*t*(1-t),t**3)
        return tuple(dot(weights,axis) for axis in zip(*controls,strict=True))
    _fail("D01 independent fixture requires an explicit evaluated point or cubic; omitted typed study geometry is not evidence")


def _frame(record,name,receiver):
    frames=record.get("decoded",{}).get("frames")
    if (record.get("namespace")!=receiver["namespace"] or record.get("revision")!=receiver["revision"]
            or not _sha(record.get("sha256")) or not isinstance(frames,list) or len(frames)!=1):
        _fail("the actual "+name+" artwork must independently reopen one conventional PNG from this E01 revision")
    return frames[0]


def observe_d01_enrollment(native,records,report,enrollment,budget):
    sources=enrollment["sources"]
    _scope(sources)
    character,receiver=sources["character"],sources["artwork"]
    pins=[]
    for role,expected in sources.items():
        closure=native["receiversBefore"][role]
        pin={key:closure[key] for key in ("namespace","revision","signedManifestChunk","closureDigest")}
        if (any(pin[key]!=expected[key] for key in pin) or closure.get("authority")!="authorized-for-observation"
                or closure.get("materialized") is not True):
            _fail("read-only actual source and receiver signed closures did not open at the enrolled pins")
        pins.append(pin)
    # Use the fixed order independent of the order in authenticated JSON.
    pins=sorted(pins,key=lambda form:0 if form["namespace"]==character["namespace"] else 1)
    steps=native["steps"]
    clip=steps["d01-attach-character"]
    attached=clip["result"]
    if (clip["observation"].get("operation")!="clipAttach" or attached.get("attached") is not True
            or attached.get("receiverUnchanged") is not True or attached.get("lease")!=character["lease"]
            or attached.get("recipient")!={key:receiver[key] for key in ("namespace","revision")}
            or any(attached.get(key)!=character[key] for key in ("namespace","revision"))):
        _fail("the actual signed clip operation did not grant the exact unfamiliar Character and immutable E01 closure")
    original_edge=None
    correspondence=steps["correspondence"]["result"]["result"]
    native_feature=correspondence.get("feature")
    if not isinstance(native_feature,dict) or native_feature.get("id")!=character["feature"]:
        _fail("signed typed original character correspondence no longer addresses this marking")
    study=exact_pointer(steps["study"]["result"],"/records/0")
    mark=exact_pointer(steps["marking"]["result"],"/records/0")
    if (study.get("id")!=character["study"] or mark.get("id")!=character["feature"]
            or mark.get("value",{}).get("paletteId")!=enrollment["calibration"]["palette"]
            or mark["value"].get("paintScope")!=enrollment["signedPaintScope"]):
        _fail("independently reopened study or marking did not reach the frozen original native identity")
    matches=[]
    for edge in correspondence["correspondences"]:
        budget.charge(work=64)
        if edge["representation"]==character["study"]:
            matches.append(edge["locator"])
        elif edge["representation"]==character["mesh"] and edge["locator"].get("kind")=="triangle-barycentric":
            if original_edge is not None:
                _fail("multiple source-authoritative positions for one exact feature")
            original_edge=edge
    if len(matches)!=1 or original_edge is None or original_edge["locator"]["triangle"]!=enrollment["calibration"]["restTriangle"]:
        _fail("actual direct use did not preserve the precise independent study and posed source geometry")
    study_point=_study_locator(study["value"],matches[0])
    independent_study=vec(enrollment["calibration"]["studyPointPixels"],2)
    limit=Fraction(enrollment["calibration"]["studyTolerancePixels"])
    if sum((a-x)**2 for a,x in zip(study_point,independent_study,strict=True))>limit*limit:
        _fail("actual independently editable path escaped its own frozen contour tolerance")
    expected_artifact={key:receiver[key] for key in ("namespace","revision")}
    exact_ops={"get",*["character."+s for s in FLASH]}
    world=vec(report["actualPosedAnchorMetres"],3)
    padding_distance=None
    color_removal=None
    native_side=None
    observed_operations={}
    projected_triangles={}
    for kind,calibration in (("visible","camera"),("cropped","croppedCamera")):
        name=kind+"-png"
        result=steps[kind]["result"]
        budget.charge(work=256)
        if (steps[kind]["observation"].get("operation")!="nativeInvoke" or result.get("mechanism")!=receiver["mechanism"]
                or any(result.get(key)!=receiver[key] for key in ("namespace","revision"))):
            _fail("paired candidate does not come from the exact authored ordinary E01 mechanism")
        deps=result.get("dependencies")
        if not isinstance(deps,list):
            _fail("actual E01 operation did not expose native cross-file consumption receipts")
        operations=set()
        for row in deps:
            budget.charge(work=48)
            if (not isinstance(row,dict) or row.get("namespace")!=character["namespace"]
                    or row.get("revision")!=character["revision"] or row.get("lease")!=character["lease"]
                    or row.get("caller")!=receiver["namespace"] or row.get("consumerRevision")!=receiver["revision"]
                    or row.get("generation")!=attached["generation"] or row.get("lease_epoch")!=attached["lease_epoch"]):
                _fail("an actual E01 dependency used another authority or the wrong admitted native lease")
            op=row.get("operation")
            if op=="get" and (row.get("object")!=character["feature"] or row.get("selector")!="/payload"):
                _fail("raster marking source did not read the actual signed selected feature payload")
            operations.add(op)
        if (operations!=exact_ops or any(op is None for op in operations)):
            _fail("E01 did not actually consume its bound K01 geometry, deform, correspondence and signed mark closures")
        observed_operations[kind]=sorted(operations)
        rendered=records[name]
        frame=_frame(rendered,kind,expected_artifact)
        attribution=exact_pointer(result,ATTR)
        if (attribution["originalCorrespondence"]!=original_edge or attribution["sourceAnatomicalSide"]!="left"
                or attribution["pose"]!=report["actualPosedAnchorMetres"] or attribution["mesh"]!=character["mesh"]
                or attribution.get("sourcePaintScope")!=mark["value"]["paintScope"]):
            _fail("E01 paint or crop used a proxy pose instead of exact K01 correspondence on the admitted surface")
        scene=exact_pointer(result,"/result/objects/1/payload/native")
        budget.charge(work=len(scene["parts"])*16)
        parts=[part for part in scene["parts"] if part["id"]==attribution.get("mountedPart")]
        if len(parts)!=1 or parts[0].get("feature")!=character["feature"] or parts[0].get("faces")!=[[0,1,2]]:
            _fail("real native planar producer did not mount the admitted oriented Character fragment")
        posed=steps["probe"]["result"]["result"]["native"]
        triangle=posed["faces"][enrollment["calibration"]["restTriangle"]]
        face=[posed["vertices"][i] for i in triangle]
        if (parts[0]["vertices"]!=face or len(parts[0]["faceSemantics"])!=1
                or parts[0]["faceSemantics"][0]["material"]!=enrollment["calibration"]["palette"]):
            _fail("exact admitted intrinsic skin coordinates and pigment must enter actual E01 scene geometry")
        face_points=[vec(vertex,3) for vertex in face]
        actual_camera=exact_pointer(result,CAMERA)
        actual_pixel=_viewport(actual_camera,world)
        matrix=_camera(enrollment["calibration"][calibration])
        q=[dot(row,(*world,Fraction(1))) for row in matrix]
        if not q[2]>0 or any(abs(actual-q[i]/q[2])>Fraction(".00001") for i,actual in enumerate(actual_pixel)):
            _fail("reopened native camera and independent calibrated physical camera disagree")
        corners=[_viewport(actual_camera,corner) for corner in face_points]
        projected_triangles[kind]=[list(map(float,corner)) for corner in corners]
        if kind=="visible":
            # Make the independently checked raster pixel belong to the
            # authored triangle interior, not an unrelated same-colour point.
            pixel=tuple(map(Fraction,report["actualVisiblePixel"]))
            def cross(a,b,c):
                return (b[0]-a[0])*(c[1]-a[1])-(b[1]-a[1])*(c[0]-a[0])
            wedges=[cross(corners[index],corners[(index+1)%3],pixel) for index in range(3)]
            if not (all(x>0 for x in wedges) or all(x<0 for x in wedges)):
                _fail("actual E01 conventional pixel must lie inside the authored oriented projected Character face")
            if (list(map(round,actual_pixel))!=report["actualVisiblePixel"] or attribution.get("sameBuffersUsedForFeatureAndSkin") is not True
                    or attribution.get("independentlyDecodedPngSha256")!=rendered["sha256"]
                    or attribution.get("withoutOwnedFragment")==report["actualPaletteRGBA"]):
                _fail("actual visible pixel was not attributable to the exact owned native Character fragment")
            _colour(attribution.get("withoutOwnedFragment"))
            color_removal=attribution["withoutOwnedFragment"]
            native_side=attribution["sourceAnatomicalSide"]
        else:
            width,height=frame["width"],frame["height"]
            # Require the admitted whole triangular stroke footprint to miss
            # one viewport halfspace for this isolated crop witness.
            distance=max(-max(v[0] for v in corners),min(v[0] for v in corners)-width,
                         -max(v[1] for v in corners),min(v[1] for v in corners)-height)
            if distance<1 or attribution.get("pixel") is not None or records["visible-png"]["sha256"]==rendered["sha256"]:
                _fail("the actual changed conventional output must crop rather than silently mirror or erase the marking")
            padding_distance=float(distance)
    return report|{"actualObservedAuthorityPins":pins,"actualRecordedScopedOperations":observed_operations["visible"],
                   "actualCroppedScopedOperations":observed_operations["cropped"],
                   "actualIndependentProjectedTriangles":projected_triangles,
                   "actualReadAnatomicalMark":mark["value"]["canonicalLabel"],
                   "actualReadMarkLocalOrientation":mark["value"]["orientation"],
                   "actualVisibleOnSourceAnatomicalSide":native_side,"actualCroppedAnchorOutsideByPixels":padding_distance,
                   "actualCounterfactualWithoutK01FragmentRGBA":color_removal,
                   "actualReopenedPaintScope":mark["value"]["paintScope"],
                   "actualIndependentStudyPointPixels":list(map(float,study_point))}


def seal_d01_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    metrics=set(METRICS.values())|set(EQUATIONS)
    if (compiled.get("schema")!=SCHEMA or not evidence or
            not all(isinstance(value,str) and value for value in (identity,independent_group,stratum))
            or set(instruments)!=metrics):
        _fail("independently owned signed instruments and exact original cohort are required")
    def binding(identity):
        instance=instruments[identity]
        if not isinstance(instance,NativeIndependentInstrument) or instance.metric!=identity:
            _fail("the exact independent signed native measurement must actually reopen")
        return {"identity":identity,"owner":instance.owner,"revision":instance.revision,"kind":"exact"}
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    task=dict(identity=identity,evidence=evidence,independent_group=independent_group,stratum=stratum,profile="E01",
              request=seal_verified_wp04_request(compiled,instruments,budget),truth=compiled["truth"])
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G02",fixtures=["D01"],observables=list(METRICS),workedObservations={"D01":dict(WORKED)},
               workedEquations=list(EQUATIONS),annexClauses=list(annex_clauses),
               instruments={key:binding(instrument) for key,instrument in (METRICS|{eq:eq for eq in EQUATIONS}).items()},
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def d01_measurement_input(task,frozen,observed):
    if (frozen["profile"]!="E01" or frozen["gate"]!="G02" or frozen.get("fixtures")!=["D01"]
            or frozen.get("workedObservations")!={"D01":WORKED} or frozen.get("workedEquations")!=list(EQUATIONS)
            or set(frozen.get("observables",()))!=set(METRICS)
            or any(frozen["instruments"].get(key,{}).get("identity")!=metric or frozen["instruments"][key]["kind"]!="exact"
                   for key,metric in (METRICS|{eq:eq for eq in EQUATIONS}).items())):
        _fail("a compact D01 direct-use instrument cannot imply unobserved G02 strata")
    report=observed.conventional.get(OUTPUT)
    if not isinstance(report,dict) or not report.get("actualObservedAuthorityPins") or report.get("actualCroppedAnchorOutsideByPixels",0)<1:
        _fail("actual output of the signed ordinary E01 two-camera pilot was not observed")
    scoped={**task,"request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],
                             "fullTruthDigest":frozen["truthDigest"]},
            "truth":{key:task["truth"][key] for key in ("worked","wp04D01Enrollment")}}
    compact=replace(observed,native_state={key:observed.native_state[key] for key in ("files","experiment")},
                    conventional={OUTPUT:report})
    return scoped,compact

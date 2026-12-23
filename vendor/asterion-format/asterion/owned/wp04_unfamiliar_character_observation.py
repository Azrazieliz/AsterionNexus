"""Independent D01 observations across original K01 and actual E01 output."""
from fractions import Fraction
import math
from .contracts import OwnedFault
from .native_experiments import exact_pointer
from .wp04_depth_observation import vec, dot


def fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def _close(actual, expected, tolerance, detail):
    if (not isinstance(actual,list) or len(actual)!=len(expected)
            or any(type(x) not in (int,float) or not math.isfinite(x) or abs(x-y)>tolerance
                   for x,y in zip(actual,expected,strict=True))):
        fail("D01 actual independent Character observation disagrees", detail=detail)


def _clip_record(native,step,path):
    record=exact_pointer(native["steps"][step]["result"],path)
    if not isinstance(record,dict):
        fail("D01 actual pinned E01 observation is not a native record", step=step)
    return record

def _scoped_fields(native,step,bindings,fields):
    # The independent fixture selects actual runtime fields. No additional
    # producer record format or manufactured intermediary is required.
    if not isinstance(bindings,dict) or set(bindings)!=set(fields):
        fail("D01 independent observation selectors must identify distinct actual runtime fields",step=step)
    if any(not isinstance(path,str) or not path.startswith("/") for path in bindings.values()):
        fail("D01 each observation needs an exact native output pointer",step=step)
    return {key:exact_pointer(native["steps"][step]["result"],path) for key,path in bindings.items()}


def observe_unfamiliar_character(native,decoded,truth,budget):
    fields={"geometry","marking","correspondence","study","probe","visible","cropped","camera","maximumErrorMetres"}
    if not isinstance(truth,dict) or set(truth)!=fields:
        fail("D01 needs independently frozen K01 buffers, marking, study, projection and rendered witnesses")
    files=native["files"]
    character,receiver=files["character"],files["artwork"]
    if (character["profile"]!="K01" or receiver["profile"]!="E01" or character["namespace"]==receiver["namespace"]
            or native.get("receiverUnchanged") is not True or native["receiversBefore"]!=native["receiversAfter"]
            or not {"character","artwork"}<=native["receiversBefore"].keys()):
        fail("D01 receiver or independently clipped Character authority changed")
    epsilon=truth["maximumErrorMetres"]
    if type(epsilon) not in (int,float) or not math.isfinite(epsilon) or not 0<epsilon<.001:
        fail("D01 original and posed anchors require an independent precision bound")
    geometry=_clip_record(native,"geometry",truth["geometry"])
    mark=_scoped_fields(native,"marking",truth["marking"],("semanticMark","anatomicalSide","orientation","paletteId","paletteLabel","feature","rgba"))
    corr=_clip_record(native,"correspondence",truth["correspondence"])
    study=_scoped_fields(native,"study",truth["study"],("id","viewOrientation","paths"))
    posed=_clip_record(native,"probe",truth["probe"])
    source=geometry.get("source",{})
    if (any(source.get(k)!=character[k] for k in ("namespace","revision"))
            or geometry.get("canonicalMutation") is not False or source.get("object")!=geometry.get("mesh")):
        fail("D01 original head geometry does not resolve from the exact Character-owned mesh")
    if (mark.get("semanticMark")!="m4" or mark.get("anatomicalSide")!="left" or mark.get("orientation")!="positive"
            or not isinstance(mark.get("paletteId"),str) or not mark["paletteId"] or mark.get("paletteLabel")!="violet"):
        fail("D01 left-temple marking authority and positive local tangent were not retained")
    where=mark.get("feature")
    bound=corr.get("feature")
    feature_id=bound.get("id") if isinstance(bound,dict) else bound
    if not isinstance(where,str) or not where or feature_id!=where or corr.get("receiverModified") is not False:
        fail("D01 actual native correspondence does not identify the original semantic feature")
    edges=corr.get("correspondences")
    if not isinstance(edges,list) or not edges:
        fail("D01 Character has no nonempty scoped independent correlations")
    original_edge=None
    study_edge=None
    for edge in edges:
        budget.charge(work=16)
        if not isinstance(edge,dict) or edge.get("feature")!=where:
            fail("D01 actual correspondence changed the original semantic feature")
        locator=edge.get("locator",{})
        if edge.get("representation")==geometry["mesh"] and locator.get("kind")=="triangle-barycentric":
            if original_edge is not None:
                fail("D01 expected exactly one original mesh anchor for the independent mark")
            original_edge=edge
        if edge.get("representation")==study.get("id") and locator.get("kind") in ("path-point","path-segment","bezier-parameter"):
            if study_edge is not None:
                fail("D01 expected exactly one independently authored study path anchor")
            study_edge=edge
    if (original_edge is None or study_edge is None or study.get("viewOrientation")!="right-facing"
            or not isinstance(study.get("paths"),list)):
        fail("D01 original independently editable right-facing study remains distinct from body-left anatomy")
    study_address=study_edge["locator"].get("id")
    if not isinstance(study_address,str) or not study_address or sum(row.get("id")==study_address for row in study["paths"])!=1:
        fail("D01 the independent study correspondence does not address an actual editable path")
    locator=original_edge["locator"]
    index=locator.get("triangle")
    original=geometry.get("native",{})
    if (original.get("units")!="m" or not isinstance(original.get("faces"),list)
            or type(index) is not int or not 0<=index<len(original["faces"])):
        fail("D01 actual native head surface does not contain the enrolled original oriented triangle")
    face=original["faces"][index]
    verts=original.get("vertices")
    if (not isinstance(face,list) or len(face)!=3 or not isinstance(verts,list)
            or any(type(i) is not int or not 0<=i<len(verts) for i in face) or len(set(face))!=3):
        fail("D01 invalid original native feature incidence")
    _close(locator.get("barycentric"),(.25,.50,.25),epsilon,"actual baked K01 triangle weights")
    target_vertices=((-0.08,.14,.02),(-.04,.14,.02),(-.08,.20,.02))
    for k,target in zip(face,target_vertices,strict=True):
        budget.charge(work=64)
        _close(verts[k],target,epsilon,"actual original K01 rest vertices")
    expected_pose=[(.05+x[2],x[1],-x[0]) for x in target_vertices]
    actual_pose=posed.get("native",{})
    if (posed.get("mesh")!=geometry["mesh"] or posed.get("receiverModified") is not False
            or actual_pose.get("deformation",{}).get("sourceRevision")!=character["revision"]
            or actual_pose.get("faces")!=original["faces"] or not isinstance(actual_pose.get("vertices"),list)
            or len(actual_pose["vertices"])!=len(verts)):
        fail("D01 actual Character-owned deformation did not retain the same admitted native mesh buffer")
    for k,target in zip(face,expected_pose,strict=True):
        _close(actual_pose["vertices"][k],target,epsilon,"actual owned transformed vertices")
    anchors=posed.get("anchors")
    if not isinstance(anchors,list):
        fail("D01 actual posed Character result has no semantic feature anchors")
    budget.charge(work=len(anchors)+3)
    actual=[row for row in anchors if isinstance(row,dict) and row.get("feature")==where and row.get("source")==original_edge]
    if len(actual)!=1:
        fail("D01 actual transformed anchor failed to preserve the original semantic correspondence")
    p=tuple(sum(w*v[axis] for w,v in zip(locator["barycentric"],[verts[k] for k in face],strict=True)) for axis in range(3))
    _close(list(p),(-.06,.155,.02),epsilon,"independent actual barycentric rest anchor")
    target=(p[2]+.05,p[1],-p[0])
    _close(actual[0].get("position"),target,epsilon,"actual posed semantic marking position")
    camera=truth["camera"]
    if not isinstance(camera,list) or len(camera)!=3:
        fail("D01 independent raster witnesses require actual frozen projection calibration")
    world=(*map(Fraction,actual[0]["position"]),Fraction(1))
    projected=tuple(dot(vec(row,4),world) for row in camera)
    if projected[2]<=0:
        fail("D01 visible marking does not project in front of the independently frozen view")
    px,py=(round(projected[i]/projected[2]) for i in (0,1))
    conventional=decoded.get("visible-png",{}).get("decoded",{}).get("frames")
    if not isinstance(conventional,list) or len(conventional)!=1:
        fail("D01 actual E01 output has no independent conventional PNG readback")
    frame=conventional[0]
    if not 0<=px<frame["width"] or not 0<=py<frame["height"]:
        fail("D01 actual target marking lies outside the independently visible PNG crop")
    index_rgba=4*(py*frame["width"]+px)
    pixel=list(frame["rgba"][index_rgba:index_rgba+4])
    for step,flag in (("visible","visible"),("cropped","occluded")):
        common=("source","feature","material","visibility","mesh")
        record=_scoped_fields(native,step,truth[step],common+(("pixel","rgba") if step=="visible" else ("occlusionCause",)))
        pin=record.get("source",{})
        if (any(pin.get(k)!=character[k] for k in ("namespace","revision"))
                or record.get("feature")!=where or record.get("material")!=mark["paletteId"]
                or record.get("visibility")!=flag or record.get("mesh")!=geometry["mesh"]):
            fail("D01 actual E01 attribution did not retain K01 role/palette/pose and independent crop state", step=step)
        if step=="visible" and (record.get("pixel")!=[px,py] or record.get("rgba")!=pixel or pixel!=mark.get("rgba")):
            fail("D01 actual exported pixel is not attributable to the independently enrolled violet material")
        if step=="cropped" and record.get("occlusionCause")!="outside-frame":
            fail("D01 actual crop omission was not explicitly represented as native visibility evidence")
    return {"actualRestAnchorMetres":list(p),"actualPosedAnchorMetres":actual[0]["position"],
            "actualIndependentStudyPath":study_address,"actualStudyCorrespondenceFeature":feature_id,
            "actualVisiblePixel":[px,py],"nativeOriginalTriangle":index,"leftTempleSourceVerified":True,
            "actualPaletteRGBA":pixel,"actualCropOcclusion":True,"receiverUnchanged":True}

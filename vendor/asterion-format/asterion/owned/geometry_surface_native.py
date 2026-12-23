"""E03-owned explicit remeshing, UV recovery and conventional asset inspection.

The learned native-surface decoder supplies actual role boundaries and topology
requirements. Generic bounded mesh operations execute them on the proposed or
fitted coordinates. The final GLB is decoded and inspected before publication;
its structural checks never stand in for independent visual or rig acceptance.
"""
from __future__ import annotations

from copy import deepcopy
import math
from .contracts import OwnedFault
from .resolver import object_schema
from .resolver_native import const,var,record,get,at,bind,call,compare,branch,map_,filter_,concat,merge,function
from .construction_native import flat
from .production_native import length


def surface_policy(value):
    counts=("maximumVertices","maximumFaces","maximumComponents","maximumOperations","maximumSweeps","maximumCharts",
        "maximumChartFaces","maximumPairChecks","maximumConstraintEdges","maximumVertexSources","maximumFaceSources",
        "maximumSkinInfluences","maximumSolverIterations","maximumOutputVertices","maximumLabelBytes","maximumEditTrials")
    positive=("minimumDoubleArea","splitRatio","collapseRatio","uvTolerance","uvSolverTolerance","maximumConformalStretch",
        "maximumAreaRatio","exportEditRatio")
    nonnegative=("maximumSurfaceDeviation","maximumSkinWeightChange","minimumFlipImprovement","maximumSeamLength","atlasPadding",
        "maximumExportCoordinateError","maximumExportNormalError","maximumExportUVError","maximumExportWeightError")
    cosine=("minimumFaceNormalCosine","creaseCosine")
    flags=("requireTargetBand","requireUniqueUV","requirePositiveUV")
    if not isinstance(value,dict) or set(value)!=set(counts+positive+nonnegative+cosine+flags)|{"maximumSeamEdges"}:
        raise OwnedFault("invalid_resource_profile","Editable surface preparation needs every actual topology, seam, solver and export bound")
    if any(type(value[key]) is not int or value[key]<=0 for key in counts) or type(value["maximumSeamEdges"]) is not int or value["maximumSeamEdges"]<0:
        raise OwnedFault("invalid_resource_profile","Actual surface counts must be explicit bounded integers")
    for fields,minimum,strict in ((positive,0,True),(nonnegative,0,False),(cosine,-1,False)):
        if any(type(value[key]) not in (int,float) or not math.isfinite(value[key]) or (value[key]<=minimum if strict else value[key]<minimum) for key in fields):
            raise OwnedFault("invalid_resource_profile","Actual finite geometric and conversion tolerances are required")
    if any(type(value[key]) is not bool for key in flags) or value["splitRatio"]<=1 or value["collapseRatio"]>=1 or not 0<=value["minimumFaceNormalCosine"]<=1 or value["creaseCosine"]>1:
        raise OwnedFault("invalid_resource_profile","Surface operations require a coherent scale and orientation policy")
    if value["maximumSkinWeightChange"]>2 or value["maximumConformalStretch"]<1 or value["maximumAreaRatio"]<1 or value["atlasPadding"]>=.25 or value["exportEditRatio"]>.1:
        raise OwnedFault("invalid_resource_profile","Actual atlas, skin and editing acceptance domains")
    return deepcopy(value)


def surface_schema(base,policy,limits):
    p=surface_policy(policy)
    label={"type":"string","minLength":1,"maxLength":min(p["maximumLabelBytes"],limits["label_bytes"])}
    integer={"type":"integer","minimum":0,"maxDigits":20}
    vertex={**integer,"maximum":limits["vertices"]-1}
    array=lambda item,n,minimum=0:{"type":"array","items":item,"minItems":minimum,"maxItems":n}
    optional_count={"oneOf":[{"type":"null"},integer]}
    feature=object_schema({"vertices":array(vertex,2,2),"kind":{"enum":["seam","joint-loop","label-boundary","hard-edge","attachment"]}})
    feature["properties"]["allowExactEdgeSubdivision"]={"type":"boolean"}
    component=object_schema({"component":label,"faceLabels":array(label,limits["faces"],1),
        "protectedVertices":array(vertex,limits["vertices"]),"featureEdges":array(feature,p["maximumConstraintEdges"]),
        "targetEdgeLength":{"type":"number","exclusiveMinimum":0,"maxDigits":24},"connectedComponents":{**integer,"minimum":1},
        "boundaryLoops":optional_count,"genusSum":optional_count,"uvMode":{"enum":["recover","preserve"]}})
    component["properties"]["solidBoundary"]={"const":"alternating-material-nesting"}
    result=deepcopy(base)
    result["properties"]["surfaceConstruction"]=object_schema({"components":array(component,limits["components"],1)})
    scalar={"type":"number","maxDigits":24}
    radial=object_schema({"outerComponent":label,"innerComponent":label,"axisOriginMetres":array(scalar,3,3),
        "axisDirection":array(scalar,3,3),"minimumRadialClearanceMetres":{**scalar,"exclusiveMinimum":0}})
    loop=object_schema({"firstFaceLabel":label,"secondFaceLabel":label})
    positive_scalar={**scalar,"exclusiveMinimum":0}
    radial["properties"]["axisFromSeamRings"]=object_schema({
        "rings":array(loop,3,3),"maximumRingResidualMetres":positive_scalar,
        "minimumCentreSeparationMetres":positive_scalar,"maximumAxisNormalSine":{**positive_scalar,"exclusiveMaximum":1}})
    radial["properties"]["bindHinge"]=object_schema({"joint":label,"localAxis":{"enum":["x","y","z"]},
        "maximumPivotShiftMetres":positive_scalar})
    radial["properties"]["bindHinge"]["properties"].update(
        maximumReopenedPivotDistanceMetres=positive_scalar,maximumReopenedAxisSine={**positive_scalar,"exclusiveMaximum":1})
    result["properties"]["surfaceConstruction"]["properties"]["radialInterfaces"]=array(radial,p["maximumPairChecks"])
    result["required"]=sorted([*result["required"],"surfaceConstruction"])
    return result


def surface_functions():
    """Keep every observed/protected source vertex through actual retopology.

    The multiview fitter uses literal vertex IDs. Retopology cannot delete or
    move those points after they passed their independent image constraints.
    New UV vertices remain explicitly linked to their actual geometry IDs.
    """
    protected=concat(get(var("fit"),"/observations",[]),get(var("fit"),"/protected",[]),flat(get(var("fit"),"/seams",[])))
    authored=filter_(get(var("asset"),"/surfaceConstruction/components",[]),"authored",
        compare("eq",get(var("authored"),"/component"),get(var("component"),"/component")))
    original_mode=branch(compare("eq",length(authored),const(1)),
        get(at(authored,const(0)),"/solidBoundary",None),const(None))
    protection=record(protectedVertices={"op":"unique","value":concat(get(var("component"),"/protectedVertices"),
        map_(filter_(var("protected"),"point",compare("eq",get(var("point"),"/component"),get(var("component"),"/component"))),
            "point",get(var("point"),"/vertex")))})
    current=bind([("solid",original_mode)],merge(var("component"),protection,
        branch(compare("ne",var("solid"),const(None)),record(solidBoundary=var("solid")),record())))
    return {"surface.requirements":function(["asset","override","fit"],bind([
        ("requirements",branch(compare("eq",var("override"),const(None)),get(var("asset"),"/surfaceConstruction"),var("override"))),
        ("protected",protected),
    ],merge(var("requirements"),record(components=map_(get(var("requirements"),"/components"),"component",current)))))}

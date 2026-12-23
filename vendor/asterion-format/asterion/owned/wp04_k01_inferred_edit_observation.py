"""Independent original-ray and conventional topology evidence for a frozen K01 edit."""
from collections import Counter
from fractions import Fraction
import math
import struct

from .conformance import reserved
from .contracts import OwnedFault
from .independent_glb import IndependentGLB
from .wp04_depth_observation import _pixel, intersect, projection, vec


def require(good,message):
    if not good:
        raise OwnedFault("independent_inferred_character_edit",message)


def _parts(asset):
    parts=asset["components"]
    result={row["id"]:row for row in parts}
    require(bool(parts) and len(result)==len(parts),"Actual Character native component identities must be distinct")
    return result


def _normal(corners):
    a,b,c=corners
    u=tuple(x-y for x,y in zip(b,a,strict=True));v=tuple(x-y for x,y in zip(c,a,strict=True))
    return (u[1]*v[2]-u[2]*v[1],u[2]*v[0]-u[0]*v[2],u[0]*v[1]-u[1]*v[0])


def _scaled(original,changed,declared,budget):
    baseline,edited=_parts(original),_parts(changed)
    component, region=declared["component"],declared["region"]
    before,after=baseline.get(component),edited.get(component)
    require(before is not None and after is not None and baseline.keys()==edited.keys(),
        "Actual inferred adjustment must preserve the original native component roster")
    require(original["joints"]==changed["joints"]==[] and original["materials"]==changed["materials"],
        "Adjusted frozen native shape must neither acquire the original rig nor replace retained appearance")
    require(original["surfaceConstruction"]==changed["surfaceConstruction"],
        "Owner-adjusted geometry cannot replace actual protected topology declarations")
    for name in baseline.keys()-{component}:
        require(baseline[name]==edited[name],"An unrelated Character component actually changed")
    require({k:v for k,v in before.items() if k not in ("vertices","normals","sourceAuthority")}==
            {k:v for k,v in after.items() if k not in ("vertices","normals","sourceAuthority")},
        "Actual adjustment changed face incidence, semantic labels, UV, material or component authority")
    p=[vec(row,3) for row in before["vertices"]];q=[vec(row,3) for row in after["vertices"]]
    require(len(p)==len(q),"Actual native vertex roster changed")
    faces,labels=before["triangles"],before["faceLabels"]
    require(len(faces)==len(labels) and all(len(row)==3 and all(type(i) is int and 0<=i<len(p) for i in row) for row in faces),
        "Actual native labelled triangles need bounded admissible incidence")
    locked={i for row in original["surfaceConstruction"]["components"]
            if row["component"]==component for i in row["protectedVertices"]}
    # Determine protected incidence independently from the returned edit receipt.
    locked.update(i for tri,label in zip(faces,labels,strict=True) if label!=region for i in tri)
    require(bool(locked),"The future case needs actually fixed measured vertices and untargeted boundaries")
    delta=vec(declared["displacementMetres"],3)
    squared=sum(x*x for x in delta)
    min_move=float(declared["minimumDisplacementMetres"])
    epsilon=float(declared["maximumOrthogonalResidualMetres"])
    require(squared>0 and 0<epsilon<min_move,"Independent displacement scope must have actual distinct movement")
    touched=set()
    maximum=0.
    for i,(u,v) in enumerate(zip(p,q,strict=True)):
        budget.charge(work=32)
        if u==v:continue
        require(i not in locked,"An original measured or untargeted vertex was displaced")
        shift=tuple(a-b for a,b in zip(v,u,strict=True))
        scale=sum(a*b for a,b in zip(shift,delta,strict=True))/squared
        require(0<float(scale)<=1.+epsilon and
                math.dist(tuple(float(x) for x in shift),tuple(float(x*scale) for x in delta))<=epsilon,
                "Actual displacement does not remain in the selected signed direction and metric magnitude")
        maximum=max(maximum,math.dist(u,v))
        touched.add(i)
    require(bool(touched) and maximum>=min_move,"The inferred edit did not realize distinct geometrical motion")
    _coordinate_authority(before,after,touched,p,q,budget)
    for ids in faces:
        budget.charge(work=64)
        if not touched.intersection(ids):continue
        a=_normal(tuple(p[i] for i in ids));b=_normal(tuple(q[i] for i in ids))
        require(sum(x*y for x,y in zip(a,b,strict=True))>0,"An actual adjusted triangle reversed or collapsed")
    return touched



def _coordinate_authority(before,after,touched,p,q,budget):
    """Keep immutable rational atoms exact; newly adjusted atoms are not original observations."""
    left=before.get("sourceAuthority",{})
    right=after.get("sourceAuthority",{})
    original=left.get("rationalRefinement")
    if original is None:
        require(left==right,"Unrelated geometry source authority changed during the edit")
        return
    current=right.get("rationalRefinement")
    require(isinstance(current,dict) and current["schema"]==original["schema"] and
            len(original["exactVertices"])==len(current["exactVertices"])==len(p),
        "Actual adjusted component loses original exact point incidence")
    old_authority={k:v for k,v in left.items() if k not in ("rationalRefinement","reopenedMeasuredClosure")}
    new_authority={k:v for k,v in right.items() if k not in ("rationalRefinement","preAdjustmentMeasuredClosure")}
    require(old_authority==new_authority and right.get("preAdjustmentMeasuredClosure")==left.get("reopenedMeasuredClosure"),
        "An edited shape must retain original measured closure only as historical evidence")
    require({k:v for k,v in original.items() if k not in ("exactVertices","coordinateDerivation")}==
            {k:v for k,v in current.items() if k not in ("exactVertices","coordinateDerivation")},
        "Actual reference representation or completed rational check changed scope")
    def rational(record):
        fields=[*record["numerators"],record["denominator"]]
        extent=sum(len(str(v)) for v in fields)
        require(extent<=1600 and all(isinstance(v,str) for v in fields),"Independent rational coordinate grant exceeded")
        budget.charge(work=extent*32+1)
        values=tuple(int(v) for v in fields)
        require(values[3]>0 and math.gcd(*values)==1,"Adjusted exact atom is not canonical homogeneous geometry")
        return tuple(Fraction(v,values[3]) for v in values[:3])
    for i,(old,new) in enumerate(zip(original["exactVertices"],current["exactVertices"],strict=True)):
        budget.charge(work=16)
        if i not in touched:
            require(old==new,"A protected rational vertex no longer matches its exact original cell")
            continue
        require(old!=new and tuple(map(float,rational(old)))==tuple(map(float,p[i])) and rational(new)==q[i],
            "Changed inferred coordinates must be newly derived exact dyadics, not stale original geometry")

def _triangles(asset,active,touched):
    for part in asset["components"]:
        vertices=[vec(v,3) for v in part["vertices"]]
        for indices in part["triangles"]:
            yield part["id"]==active and bool(touched.intersection(indices)),tuple(vertices[i] for i in indices)


def _observe_depth(original,adjusted,touched,captures,policy,budget):
    """Separate exact ray caster over actual native positions and real raw camera samples."""
    left=list(_triangles(original,policy["edit"]["component"],touched))
    right=list(_triangles(adjusted,policy["edit"]["component"],touched))
    orientations=set();rays=constrained=counter=0
    max_error=0.
    for camera,raw in captures:
        require(raw.get("schema")=="asterion.depth-observations/1" and raw.get("frame")==original["frame"] and
                raw.get("lengthUnit")=="m" and raw.get("depthConvention")=="projective-denominator" and
                raw.get("imageOrigin")=="top-left-pixel-centers" and raw.get("measurementState")=="source-asserted-measured" and
                raw.get("independentPartition",{}).get("role")=="heldout" and bool(raw.get("calibration")),
            "Independent original depth must be a held-out calibrated exact camera in the native metric frame")
        center,inverse,_=projection(raw["projection"])
        orientations.add(center)
        local={tuple(mark["pixel"]) for mark in camera["rays"]}
        require(len(local)==len(camera["rays"]) and len(local)>=2,"Camera evidence needs distinct actual fixed original rays")
        for mark in camera["rays"]:
            depth,sigma=_pixel(raw,mark["pixel"],camera["maximumPixels"])
            direction=inverse((*mark["pixel"],1))
            counter+=len(left)+len(right)
            require(counter<=policy["maximumRayTests"],"The independently bounded Character ray scope is exhausted")
            observed=[]
            for triangles in (left,right):
                fixed=hidden=None
                for moving,face in triangles:
                    budget.charge(work=512)
                    hit=intersect(center,direction,face)
                    if hit is not None:
                        if moving:hidden=hit if hidden is None else min(hit,hidden)
                        else:fixed=hit if fixed is None else min(hit,fixed)
                require(fixed is not None and (hidden is None or hidden>fixed),
                    "A protected original ray no longer sees original foreground ahead of the inferred surface")
                residual=float(abs(depth-fixed)/sigma)
                require(residual<=policy["maximumDepthSigmas"],"A reopened native shape disagrees with held-out measured foreground")
                max_error=max(max_error,residual)
                if mark["behind"]:
                    require(hidden is not None and float(hidden-fixed)>=policy["minimumHiddenClearanceMetres"],
                        "The selected moved hidden region needs actual far-depth intersection behind the measured foreground")
                observed.append(fixed)
            require(observed[0]==observed[1],"The actual measured first-hit position moved under an inferred edit")
            rays+=1
            constrained+=int(mark["behind"])
    require(len(orientations)>=2 and len(orientations)==len(captures) and constrained>=2,
        "An independent inferred edit case needs distinct original viewpoints and actual hidden-intersection witnesses")
    return {"originalRays":rays,"actualHiddenIntersections":constrained,"maximumHeldOutDepthSigmas":max_error}


def _oriented(a,b,c):
    return min((a,b,c),(b,c,a),(c,a,b))


def _wire(point):
    return struct.unpack("<3f",struct.pack("<3f",*point))


def _verify_export(raw,asset,policy,budget):
    """Reopen conventional positions/incidence, not E03's own verification summary."""
    parts=_parts(asset)
    expected=Counter()
    nonconstant=0
    for label,row in parts.items():
        for face,(a,b,c) in enumerate(row["triangles"]):
            budget.charge(work=64)
            material=row["faceMaterials"][face]
            law=asset["materials"][material]["nativeDiffuseReflectance"]
            if law["schema"]=="asterion.native-lambertian-reflectance/1":
                expected_colors=[_wire(law["linearRGB"])]*3
            else:
                require(law["schema"]=="asterion.native-triangular-bernstein-diffuse/1" and law["degree"]==1
                    and len(law["controlsLinearRGB"])==3,"Exact conventional case needs enrolled constant/affine native material")
                expected_colors=[_wire(v) for v in reversed(law["controlsLinearRGB"])]
                nonconstant+=int(len(set(expected_colors))>1)
            points=list(map(_wire,(row["vertices"][a],row["vertices"][b],row["vertices"][c])))
            expected[label,material,_oriented(*zip(points,expected_colors,strict=True))]+=1
    require(nonconstant>0,"The real qualification scene needs actual nonuniform independently retained diffuse")
    observed=Counter()
    with IndependentGLB(raw,budget,**policy["glbReaderLimits"]) as reader:
        decoded=reader.pose(include_geometry=True)
        require(not reader.document.get("skins"),"Conventional frozen-body output must not acquire the independently owned original rig")
        for primitive in decoded["primitives"]:
            name=reader.document["nodes"][primitive["node"]]["name"]
            points=primitive["actualPositions"]
            ids=primitive["actualIndices"]
            node=reader.document["nodes"][primitive["node"]]
            material=primitive["material"]
            wire=reader.document["meshes"][node["mesh"]]["primitives"][primitive["primitive"]]
            require(name in parts and primitive["mode"]==4 and bool(primitive["actualTextureCoordinates"])
                and "COLOR_0" in wire["attributes"],"Conventional output needs actual editable named native triangles, UVs and colors")
            colors=reader.accessor(wire["attributes"]["COLOR_0"])
            require(len(colors)==len(points) and all(len(color)==4 and color[3]==1 for color in colors)
                and reader.document["materials"][material]["pbrMetallicRoughness"]["baseColorFactor"]==[1.,1.,1.,1.],
                "Actual conventional linear albedo incorrectly changes range, opacity or base modulation")
            for i in range(0,len(ids),3):
                budget.charge(work=48)
                observed[name,material,_oriented(*((tuple(points[index]),colors[index][:3]) for index in ids[i:i+3]))]+=1
    require(observed==expected and bool(observed),"Edited native geometry differs from independently reopened GLB oriented world surface")
    return sum(observed.values())


def observe_adjusted_k01(original,adjusted,conventional,captures,policy,budget):
    """Authoritative original evidence constrains only what the cameras could see."""
    require(policy["maximumDepthSigmas"]>0 and policy["minimumHiddenClearanceMetres"]>0,
            "Frozen signed original camera tolerances must be positive")
    face_count=sum(len(component["triangles"]) for component in original["components"])
    vertex_count=sum(len(component["vertices"]) for component in original["components"])
    require(face_count<=policy["glbReaderLimits"]["maximum_triangles"] and
        vertex_count<=policy["glbReaderLimits"]["maximum_vertices"],"Independent native geometry exceeds its frozen observer extent")
    with reserved(budget,face_count*4096+vertex_count*2048+16384):
        touched=_scaled(original,adjusted,policy["edit"],budget)
        result=_observe_depth(original,adjusted,touched,captures,policy,budget)
        result.update(actualMovedNativeVertices=len(touched),
                      actualConventionalTriangles=_verify_export(conventional,adjusted,policy,budget),
                      reconstructedShapeValidatedAsNewOriginal=False)
        return result

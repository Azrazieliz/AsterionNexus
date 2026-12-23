"""Independent G02 held-out Character views, not producer self-evaluation."""
from contextlib import contextmanager
from fractions import Fraction
from hashlib import sha256
import math

from .contracts import OwnedFault
from .conformance import reserved
from .native_experiments import exact_pointer
from .wp04_depth_observation import cross,dot,number,projection,sub,vec
from .wp04_motion_fit_observation import intersect_stereo


def fail(message):
    raise OwnedFault("incomplete_character_cohort","G02 ordinary Character body: "+message)


def _translation(value):
    return tuple(map(float,value))


def _mean(values):
    return math.fsum(values)/len(values) if values else 0.


def _project(matrix,point):
    rows=[dot(vec(row,4),(*point,1)) for row in matrix]
    if rows[2]<=0:
        fail("actual ordinary landmark lies behind an observed calibrated camera")
    return rows[0]/rows[2],rows[1]/rows[2]


def _marker(record,definition,budget,*,visible):
    frames=record["decoded"]["frames"]
    if len(frames)!=1 or record.get("mediaType")!="image/png":
        fail("held-out independent view is not an actual decoded single calibrated PNG")
    frame=frames[0]
    width,height=frame["width"],frame["height"]
    rgba=frame.get("rgba")
    x0,y0,x1,y1=definition["rectangle"]
    if (not isinstance(rgba,bytes) or len(rgba)!=width*height*4 or not 0<=x0<x1<=width or not 0<=y0<y1<=height):
        fail("independent marker search is out of bound or lacks actual raw pixel bytes")
    colors=definition["rgba"]
    sx=sy=count=0
    for y in range(y0,y1):
        budget.charge(work=(x1-x0)*12)
        for x in range(x0,x1):
            at=(y*width+x)*4
            if all(low<=byte<=high for (low,high),byte in zip(colors,rgba[at:at+4],strict=True)):
                sx+=x
                sy+=y
                count+=1
    if not visible:
        if count:
            fail("independently designated real occlusion contains the allegedly absent color marker")
        return None
    if not definition["minimumPixels"]<=count<=definition["maximumPixels"]:
        fail("raw held-out image lacks a distinct bounded observed feature marker")
    return Fraction(2*sx+count,2*count),Fraction(2*sy+count,2*count)


def _triangulate(rows,policy,budget):
    if len(rows)<2:
        fail("independent semantic landmark requires multiple original view rays")
    candidates=[]
    for i,(_,a,d) in enumerate(rows):
        for _,b,e in rows[i+1:]:
            budget.charge(work=64)
            if a==b:
                continue
            normal=cross(d,e)
            sine_sq=dot(normal,normal)/(dot(d,d)*dot(e,e))
            if sine_sq<=Fraction(policy["minimumSquaredStereoSine"]):
                continue
            candidate=intersect_stereo((a,d),(b,e),policy["maximumRayAgreementMetres"])
            candidates.append(candidate)
    if not candidates:
        fail("held-out landmark stereo constraints are rank-deficient or coincident")
    n=len(candidates)
    point=tuple(sum(row[k] for row in candidates)/n for k in range(3))
    if any(math.dist(_translation(row),_translation(point))>policy["maximumRayAgreementMetres"] for row in candidates):
        fail("distinct original stereo pairs disagree about the actual metric landmark")
    for uv,origin,direction in rows:
        ray_depth=dot(sub(point,origin),direction)/dot(direction,direction)
        if ray_depth<=0:
            fail("independently recovered anchor is behind a valid original camera")
    return point


def _aabb(triangle):
    return tuple(min(row[i] for row in triangle) for i in range(3)),tuple(max(row[i] for row in triangle) for i in range(3))


def _bounds(rows):
    return tuple(min(item[1][k] for item in rows) for k in range(3)),tuple(max(item[2][k] for item in rows) for k in range(3))


def _tree(rows,budget):
    low,high=_bounds(rows)
    budget.charge(work=len(rows)*8)
    if len(rows)<=16:
        return low,high,None,rows
    axis=max(range(3),key=lambda q:high[q]-low[q])
    budget.charge(work=len(rows)*max(1,len(rows).bit_length())*16)
    rows.sort(key=lambda row:(row[1][axis]+row[2][axis],row[0]))
    middle=len(rows)//2
    return low,high,(_tree(rows[:middle],budget),_tree(rows[middle:],budget)),None


def _box(origin,direction,first,bound):
    lo,hi=Fraction(0),first
    low,high=bound
    for start,rate,a,b in zip(origin,direction,low,high,strict=True):
        if rate==0:
            if not a<=start<=b:
                return None
            continue
        entry,leave=sorted(((a-start)/rate,(b-start)/rate))
        lo=max(lo,entry)
        hi=leave if hi is None else min(hi,leave)
        if lo>hi:
            return None
    return lo


def _hit(origin,direction,corners):
    a,b,c=corners
    v1,v2=sub(b,a),sub(c,a)
    p=cross(direction,v2)
    d=dot(v1,p)
    if not d:
        return None
    origin_delta=sub(origin,a)
    u=dot(origin_delta,p)/d
    if not 0<=u<=1:
        return None
    normal=cross(origin_delta,v1)
    v=dot(direction,normal)/d
    if not 0<=v or u+v>1:
        return None
    t=dot(v2,normal)/d
    return t if t>0 else None


def _first(tree,origin,direction,triangles,budget):
    nearest=None
    faces=set()
    todo=[tree]
    while todo:
        node=todo.pop()
        budget.charge(work=128)
        low,high,children,leaf=node
        if _box(origin,direction,nearest,(low,high)) is None:
            continue
        if children:
            ordered=[(hit,child) for child in children if (hit:=_box(origin,direction,nearest,child[:2])) is not None]
            todo.extend(child for _,child in sorted(ordered,key=lambda row:row[0],reverse=True))
            continue
        for index,*_ in leaf:
            budget.charge(work=256)
            depth=_hit(origin,direction,triangles[index])
            if depth is None:
                continue
            if nearest is None or depth<nearest:
                nearest=depth
                faces={index}
            elif depth==nearest:
                faces.add(index)
    return nearest,faces


def _check_envelope(native,step,owner,operation):
    result=native["steps"][step]["result"]
    expect=owner["operations"][operation]
    if (result.get("namespace")!=owner["namespace"] or result.get("revision")!=owner["revision"]
            or result.get("mechanism")!=expect or result.get("dependencies")!=[] or result.get("validatedPure") is not True):
        fail("actual native Character closure invoked a different authority or foreign inference")
    return result["result"]


def _pos(native,scope,semantic,budget,*,rest,transforms,result):
    features=scope["features"]
    frames=scope["frame"]
    if (result.get("mesh")!=scope["mesh"] or result.get("receiverModified") is not False
            or result["native"].get("frame")!=frames or result["native"].get("units")!="m"
            or result["native"].get("faces")!=rest["faces"]
            or result["native"].get("deformation",{}).get("transforms")!=transforms):
        fail("actual ordinary deformation must preserve source triangle, frame and exact authored pose scope")
    vertices=result["native"]["vertices"]
    faces=result["native"]["faces"]
    if len(vertices)!=len(rest["vertices"]):
        fail("actual deformation loses authoritative geometry indices")
    anchors=result["anchors"]
    observed={}
    face_ids={}
    for role,feature in features.items():
        budget.charge(work=256)
        signed=_check_envelope(native,"correspondence:"+scope["role"]+":"+role,scope,"character.correspondence")
        if (signed.get("receiverModified") is not False or signed.get("authority")!=scope["namespace"]
                or signed.get("feature",{}).get("id")!=feature
                or signed["feature"].get("role")!=semantic[role]["role"]
                or signed["feature"].get("anatomicalSide",signed["feature"].get("side","centre"))!=semantic[role]["side"]):
            fail("actual independent signed semantic role or anatomical orientation was substituted")
        matched=[item for item in anchors if item.get("feature")==feature]
        if len(matched)!=1:
            fail("signed native plan must observe exactly one actual selected anatomical surface anchor")
        anchor=matched[0]
        if anchor.get("source") not in signed["correspondences"] or anchor.get("frame")!=frames:
            fail("actual posed anchor could not trace the original signed native surface authority")
        locator=anchor["source"]["locator"]
        index=locator["triangle"]
        if type(index) is not int or not 0<=index<len(faces):
            fail("actual anatomical landmark leaves its authoritative mesh incidence")
        face=faces[index]
        weights=vec(locator["barycentric"],3)
        if min(weights)<=0 or abs(sum(weights)-1)>Fraction(1,10**8):
            fail("ambiguous surface-edge feature does not establish an independent interior observation")
        corners=tuple(vec(vertices[i],3) for i in face)
        point=tuple(dot(weights,axis) for axis in zip(*corners,strict=True))
        if math.dist(_translation(point),_translation(vec(anchor["position"],3)))>1e-8:
            fail("signed posed result emitted an anchor not reproduced by independent barycentric reconstruction")
        observed[role]=point
        face_ids[role]=index
    return observed,face_ids


def _signed_scope(native,sources):
    if (native.get("receiverUnchanged") is not True or
            set(native["files"])!=set(sources) or
            set(native["receiversBefore"])!=set(sources) or native["receiversBefore"]!=native["receiversAfter"]):
        fail("actual ordinary body and rival closures must remain immutable")
    report={}
    for role,source in sources.items():
        closure=native["receiversBefore"][role]
        pin={key:closure[key] for key in ("namespace","revision","signedManifestChunk","closureDigest")}
        if (any(pin[k]!=source[k] for k in pin) or closure.get("materialized") is not True
                or closure.get("authority")!="authorized-for-observation"):
            fail("actual owning Character or raw independent portrait package has changed")
        report[role]=pin
    return report


def _rays(rendered,targets,measured,cameras,policy,budget):
    vertices=[vec(row,3) for row in rendered["native"]["vertices"]]
    triangles=[]
    bounds=[]
    for i,face in enumerate(rendered["native"]["faces"]):
        budget.charge(work=64)
        if (not isinstance(face,list) or len(face)!=3 or len(set(face))!=3 or
                any(type(ii) is not int or not 0<=ii<len(vertices) for ii in face)):
            fail("ordinary signed posture contains invalid authoritative triangle incidence")
        triangle=tuple(vertices[j] for j in face)
        if not any(cross(sub(triangle[1],triangle[0]),sub(triangle[2],triangle[0]))):
            fail("collapsed ordinary native tissue cannot supply trusted held-out orientation")
        triangles.append(triangle)
        bounds.append((i,*_aabb(triangle)))
    if not triangles:
        fail("actual signed body has no independently inspectable posed surface")
    tree=_tree(bounds,budget)
    visible=0
    occluded=0
    for camera in cameras:
        origin,_,_=projection(camera["projection"])
        for role,(_,visible_in_original) in camera["observations"].items():
            point,face=targets[role]
            direction=sub(point,origin)
            hit,owners=_first(tree,origin,direction,triangles,budget)
            if hit is None:
                fail("independent camera ray did not intersect actual authoritative body surface")
            if visible_in_original:
                if abs(float(hit-1))*math.hypot(*_translation(direction))>policy["maximumSurfaceTraceMetres"] or face not in owners:
                    fail("visible held-out original marker is not a first hit of its actual native source triangle")
                visible+=1
            else:
                clearance=Fraction(policy["minimumOccludingClearanceMetres"])
                if hit>=1 or face in owners or (1-hit)**2*dot(direction,direction)<clearance**2:
                    fail("independently hidden held-out anchor is not actually behind the ordinary posed geometry")
                # The feature location was measured from the other calibrated
                # views of this physical pose. Trace that independently
                # triangulated ray as well: an allowed point error must not
                # let the candidate move its own anchor behind a thin cover
                # and pass on a different physical line of sight.
                measured_direction=sub(measured[role],origin)
                measured_hit,measured_owners=_first(tree,origin,measured_direction,triangles,budget)
                if (measured_hit is None or measured_hit>=1 or face in measured_owners or
                        (1-measured_hit)**2*dot(measured_direction,measured_direction)<clearance**2):
                    fail("actual ordinary posed geometry leaves the independently measured hidden sightline unoccluded")
                occluded+=1
    return visible,occluded


def _current_mesh(native,source):
    response=_check_envelope(native,"rest:"+source["role"],source,"character.geometry")
    signed=response.get("source",{})
    if (response.get("canonicalMutation") is not False or response.get("mesh")!=source["mesh"]
            or signed.get("object")!=source["mesh"] or signed.get("revision")!=source["revision"]
            or response["native"].get("frame")!=source["frame"] or response["native"].get("units")!="m"):
        fail("ordinary Character geometry did not read its own signed original metric mesh")
    return response["native"]


def observe_g02_geometry_cohort(native,records,truth,budget):
    sources=truth["sources"]
    enrolled=_signed_scope(native,sources)
    semantic=truth["semantics"]
    policy=truth["policy"]
    images=[]
    result=[]
    seen_works=set()
    candidates={}
    positive={role:{**sources[role],"role":role} for role in ("character","rival")}
    construction=set()
    for role,source in positive.items():
        page=native["steps"]["identity:"+role]["result"]
        if (exact_pointer(page,"/records/0/id")!=source["profileObject"] or
                exact_pointer(page,"/records/0/payload/data/character/identity/canonicalForm")!=source["canonicalForm"]):
            fail("actual ordinary K01 candidate/rival was not the independently enrolled canonical form")
        evidence=native["steps"]["evidence:"+role]["result"]
        if (evidence.get("revision")!=source["revision"] or evidence.get("namespace")!=source["namespace"]
                or evidence.get("complete") is not True or evidence.get("next") is not None
                or not isinstance(evidence.get("records"),list) or not evidence["records"]):
            fail("actual signed construction-evidence roster was incomplete or changed before hold-out")
        for record in evidence["records"]:
            budget.charge(work=64)
            body=record.get("payload",{})
            lexical=body.get("sha256")
            if (record.get("type")!="evidence:source" or not isinstance(lexical,str) or len(lexical)!=64 or
                    any(char not in "0123456789abcdef" for char in lexical) or
                    not all(body.get("pin",{}).get(k) for k in ("source","revision","rights"))):
                fail("one actual signed construction source has no original-byte or provenance authority")
            construction.add(lexical)
    if construction!=set(truth["constructionEvidence"]):
        fail("protected held-out enrollment omitted or changed actual signed construction-source digests")
    rest={role:_current_mesh(native,source) for role,source in positive.items()}
    for pose in truth["poses"]:
        label=pose["id"]
        cameras=[]
        markers={role:[] for role in semantic}
        for camera in pose["views"]:
            stage="capture:"+label+":"+camera["id"]
            original=records[stage]
            src=sources["original"]
            if ((original["namespace"],original["revision"],original["sha256"])!=(src["namespace"],src["revision"],camera["sha256"])
                    or exact_pointer(native["steps"][stage]["result"],"/records/0/id")!=camera["object"] or
                    exact_pointer(native["steps"][stage]["result"],"/records/0/payload/resource")!=camera["resource"]):
                fail("actual held-out raw original is not the independent pre-enrolled source resource")
            if original["sha256"] in images:
                fail("same raw capture cannot stand in for independently configured physical camera or pose")
            images.append(original["sha256"])
            frame=original["decoded"]["frames"][0]
            fingerprint=frame.get("g02FullRasterSha256")
            if fingerprint is None:
                budget.charge(work=len(frame["rgba"]))
                fingerprint=sha256(frame["rgba"]).hexdigest()
            seen_works.add(fingerprint)
            origin,invert,_=projection(camera["projection"])
            observations={}
            for role,calibration in camera["markers"].items():
                visible=calibration["visible"]
                projected=frame.get("g02ActualMarkers")
                if isinstance(projected,dict):
                    if role not in projected or (projected[role] is not None)!=visible:
                        fail("independent decoded projection lost one selected original feature")
                    pairs=projected[role]
                    if visible and (not isinstance(pairs,list) or len(pairs)!=2 or any(
                            not isinstance(pair,list) or len(pair)!=2 or any(type(value) is not int or value.bit_length()>128 for value in pair)
                            or pair[1]<=0 for pair in pairs)):
                        fail("independent decoded marker did not retain exactly two finite calibrated rational coordinates")
                    observed=tuple(Fraction(*pair) for pair in pairs) if visible else None
                else:
                    observed=_marker(original,calibration,budget,visible=visible)
                if visible:
                    markers[role].append((observed,origin,invert((*observed,1)),camera["projection"]))
                observations[role]=(observed,visible)
            cameras.append({**camera,"observations":observations})
        measured={}
        for name,rows in markers.items():
            raw=[entry[:3] for entry in rows]
            recovered=_triangulate(raw,policy,budget)
            for uv,_,_,matrix in rows:
                if math.dist(_translation(uv),_translation(_project(matrix,recovered)))>policy["maximumReprojectionPixels"]:
                    fail("held-out recovered anchor cannot reproduce the actual separately decoded raw observation")
            measured[name]=recovered
        actual={}
        face_ids={}
        wanted={}
        for role,source in positive.items():
            posed=_check_envelope(native,"pose:"+role+":"+label,source,"character.deform")
            wanted[role]=posed
            coords,owners=_pos(native,source,semantic,budget,rest=rest[role],transforms=pose["transforms"][role],result=posed)
            actual[role],face_ids[role]=coords,owners
        matches=actual["character"]
        errors={role:{name:math.dist(_translation(point),_translation(measured[name])) for name,point in rows.items()}
                for role,rows in actual.items()}
        max_error=max(errors["character"].values())
        separation=_mean(errors["rival"].values())-_mean(errors["character"].values())
        if max_error>policy["maximumBodyAnchorErrorMetres"] or separation<policy["minimumRivalDistanceMarginMetres"]:
            fail("held-out independently recorded Character geometry does not resolve its included role and rival identity")
        for orientation in truth["orientation"]:
            a,b=orientation["negative"],orientation["positive"]
            axis=vec(orientation["axis"],3)
            minimum=Fraction(orientation["minimumMetres"])
            if dot(sub(matches[b],matches[a]),axis)<minimum or dot(sub(measured[b],measured[a]),axis)<minimum:
                fail("actual Character and held-out anatomy disagree on independent oriented left/right feature ordering")
        for camera in cameras:
            for name,(observed,is_visible) in camera["observations"].items():
                if is_visible and math.dist(_translation(observed),_translation(_project(camera["projection"],matches[name])))>policy["maximumReprojectionPixels"]:
                    fail("actual posed source geometry cannot reproduce independent authored portrait marker coordinates")
        # Fractions for all coordinates, intersections, AABB records and
        # construction stacks coexist. Reserve before expanding native arrays.
        current=wanted["character"]["native"]
        with reserved(budget,32768+3072*len(current["vertices"])+6144*len(current["faces"])):
            visible,occluded=_rays(wanted["character"],{k:(p,face_ids["character"][k]) for k,p in matches.items()},
                                    measured,cameras,policy,budget)
        candidates[label]=(matches,measured)
        result.append({"pose":label,"actualCanonicalRoleCount":len(semantic),"actualDistinctViewCount":len(cameras),
                       "actualMaximumAnchorErrorMetres":max_error,"actualRivalDistanceMarginMetres":separation,
                       "actualVisibleSourceTriangleRays":visible,"actualOccludedSourceTriangleRays":occluded})
    if len(seen_works)!=len(images) or set(images)&set(truth["constructionEvidence"]):
        fail("held-out source evidence is duplicated or not disjoint from authorized acquisition cohort")
    if not any(row["actualOccludedSourceTriangleRays"] for row in result):
        fail("actual independent calibrated cohort does not test any hidden source feature")
    first,*other=list(candidates.values())
    if not any(any(math.dist(_translation(row[0][name]),_translation(first[0][name]))>=policy["minimumMeasuredPoseTravelMetres"]
                       and math.dist(_translation(row[1][name]),_translation(first[1][name]))>=policy["minimumMeasuredPoseTravelMetres"]
                       for name in semantic) for row in other):
        fail("native and held-out sample sequence do not exercise actual independently recorded nontrivial articulation")
    return {"actualSignedScope":enrolled,"actualConstructionEvidence":sorted(construction),"actualPoseCount":len(result),
            "actualOrientedPoseChecks":len(result),"actualIndependentlyDecodedCaptureCount":len(images),
            "actualDistinctNativeRoles":sorted(semantic),"actualMaximumAnchorErrorMetres":max(row["actualMaximumAnchorErrorMetres"] for row in result),
            "actualMinimumRivalMarginMetres":min(row["actualRivalDistanceMarginMetres"] for row in result),
            "actualOccludedSourceTriangleRays":sum(row["actualOccludedSourceTriangleRays"] for row in result),
            "actualVisibleSourceTriangleRays":sum(row["actualVisibleSourceTriangleRays"] for row in result),
            "poses":result}


def g02_frame_projection(truth,budget):
    """Retain measured landmarks and actual raster digest, not dozens of frames."""
    selected={"capture:"+pose["id"]+":"+row["id"]:row for pose in truth["poses"] for row in pose["views"]}
    @contextmanager
    def view(identity):
        camera=selected[identity]
        with reserved(budget,4096+len(camera["markers"])*512):
            def capture(index,frame):
                if index!=0:
                    fail("held-out independent source requires one actual calibrated camera observation")
                rgba=frame.get("rgba")
                if not isinstance(rgba,bytes):
                    fail("decoder did not provide the actual independent raw raster")
                compact={key:value for key,value in frame.items() if key!="rgba"}
                actual={}
                raw={"decoded":{"frames":[frame]},"mediaType":"image/png"}
                for role,definition in camera["markers"].items():
                    marker=_marker(raw,definition,budget,visible=definition["visible"])
                    actual[role]=[[value.numerator,value.denominator] for value in marker] if marker is not None else None
                budget.charge(work=len(rgba))
                return compact|{"g02FullRasterSha256":sha256(rgba).hexdigest(),"g02ActualMarkers":actual}
            yield capture
    def select(identity,previous):
        if identity not in selected:
            fail("unallocated raw cohort capture escaped its independently frozen role")
        return view(identity)
    return select

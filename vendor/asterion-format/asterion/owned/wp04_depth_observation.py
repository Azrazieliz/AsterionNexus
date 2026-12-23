"""Independent original calibrated depth-to-conventional-geometry readback."""
from contextlib import ExitStack, contextmanager
from fractions import Fraction
from hashlib import sha256
import math
from .contracts import OwnedFault, canonical
from .conformance import Artifact, strict_json, reserved
from .native_experiments import exact_pointer


def fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def number(value):
    if (type(value) not in (int,float) or (type(value) is int and value.bit_length()>128)
            or not math.isfinite(value)):
        fail("D09 calibrated depth contains a nonfinite or oversized numeric value")
    return Fraction(value)


def sub(a,b):
    return tuple(x-y for x,y in zip(a,b,strict=True))


def dot(a,b):
    return sum(x*y for x,y in zip(a,b,strict=True))


def cross(a,b):
    return a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]


def vec(value,n):
    if not isinstance(value,list) or len(value)!=n:
        fail("D09 calibrated native vector has the wrong dimensionality")
    return tuple(map(number,value))


def projection(value):
    if not isinstance(value,list) or len(value)!=3:
        fail("D09 independent depth requires actual calibrated projective matrix rows")
    full=tuple(vec(row,4) for row in value)
    a,b,c=(row[:3] for row in full)
    columns=(cross(b,c),cross(c,a),cross(a,b))
    denominator=dot(a,columns[0])
    if not denominator:
        fail("D09 real original depth projection is rank deficient")
    def inverse(rhs):
        return tuple(sum(column[k]*v for column,v in zip(columns,rhs,strict=True))/denominator for k in range(3))
    return inverse(tuple(-row[-1] for row in full)),inverse,c


def intersect(origin,direction,corners):
    a,b,c=corners
    e1,e2=sub(b,a),sub(c,a)
    plane=cross(e1,e2)
    if not any(plane):
        fail("D09 reconstructed actual GLB contains a collapsed metric triangle")
    p=cross(direction,e2)
    den=dot(e1,p)
    t=sub(origin,a)
    if not den:
        # A ray in the plane may overlap an edge or region. This instrument
        # refuses to silently count it as evidence of a different first hit.
        if not dot(t,plane):
            fail("D09 original independent depth ray is coplanar with actual reconstructed geometry")
        return None
    u=dot(t,p)/den
    if not 0<=u<=1:
        return None
    q=cross(t,e1)
    v=dot(direction,q)/den
    if v<0 or u+v>1:
        return None
    z=dot(e2,q)/den
    return z if z>0 else None


def _pixel(row,pixel,maximum_pixels):
    width,height=row.get("width"),row.get("height")
    if (type(width) is not int or type(height) is not int or not 0<width*height<=maximum_pixels or min(width,height)<=0
            or not isinstance(pixel,list) or len(pixel)!=2 or any(type(v) is not int for v in pixel)
            or not 0<=pixel[0]<width or not 0<=pixel[1]<height):
        fail("D09 selected original camera ray is outside the actual bounded capture")
    index=pixel[1]*width+pixel[0]
    for key in ("depth","valid","sigma"):
        if not isinstance(row.get(key),list) or len(row[key])!=width*height:
            fail("D09 actual original raster lacks complete per-pixel depth and uncertainty", field=key)
    if row["valid"][index] is not True:
        fail("D09 selected original depth sample is explicitly unavailable")
    depth,sigma=number(row["depth"][index]),number(row["sigma"][index])
    if depth<=0 or sigma<=0:
        fail("D09 calibrated observed depth and uncertainty must be positive")
    return depth,sigma


def _free_depth(row,pixel,maximum_pixels,sigma_margin):
    """Use only the original sensor's metric certified free-depth channel."""
    depth,sigma=_pixel(row,pixel,maximum_pixels)
    depths=row.get("freeDepth")
    if not isinstance(depths,list) or len(depths)!=row["width"]*row["height"]:
        fail("D09 free-space replay requires the exact original dense free-depth channel")
    stop=depths[pixel[1]*row["width"]+pixel[0]]
    if stop is None:
        fail("D09 originally unobserved clearance cannot be promoted to measured free space")
    stop=number(stop)
    if stop<=0 or stop>depth-sigma_margin*sigma:
        fail("D09 original free-depth interval reaches its uncertain return")
    return stop


def _oriented_shells(part,budget):
    """Independently recover exact position-welded oriented GLB shell incidence."""
    edges={}
    for index,face in part:
        budget.charge(work=192)
        if len(set(face))!=3:
            fail("D09 independent cavity shell contains a collapsed triangle")
        for a,b in zip(face,(*face[1:],face[0]),strict=True):
            left,right=sorted((a,b))
            entries=edges.setdefault((left,right),[])
            entries.append((index,1 if a==left else -1))
            if len(entries)>2:
                fail("D09 actual cavity shell contains a non-manifold welded edge")
    links={i:[] for i,_ in part}
    for entries in edges.values():
        budget.charge(work=64)
        if len(entries)!=2 or entries[0][1]==entries[1][1]:
            fail("D09 actual cavity shell is open or unoriented after GLB reopening")
        left,right=entries[0][0],entries[1][0]
        links[left].append(right)
        links[right].append(left)
    lookup=dict(part)
    component={}
    shells={}
    for index in sorted(links):
        budget.charge(work=32)
        if index in component:
            continue
        queue=[index]
        component[index]=index
        volume=Fraction(0)
        members=[]
        for i in queue:
            budget.charge(work=192)
            triangle=lookup[i]
            volume+=dot(triangle[0],cross(triangle[1],triangle[2]))
            members.append(triangle)
            for other in links[i]:
                if other not in component:
                    component[other]=index
                    queue.append(other)
        if volume==0:
            fail("D09 actual reopened cavity shell has zero oriented volume")
        shells[index]=(1 if volume>0 else -1,members)
    return component,shells


_CAVITY_DIRECTIONS=((1,3,7),(5,13,2),(11,4,19),(23,7,3),(3,17,29))


def _exact_finite_crossing(origin,heading,triangle):
    a,b,c=triangle
    e1,e2=sub(b,a),sub(c,a)
    p=cross(heading,e2)
    den=dot(e1,p)
    t=sub(origin,a)
    if not den:
        return (None,False) if dot(t,cross(e1,e2)) else (None,True)
    u=dot(t,p)/den
    if u<0 or u>1:
        return None,False
    q=cross(t,e1)
    v=dot(heading,q)/den
    if v<0 or u+v>1:
        return None,False
    z=dot(e2,q)/den
    return (None,False) if z<0 else (z,z==0 or u==0 or v==0 or u+v==1)


def _free_segment_enters_triangle(origin,heading,stop,triangle):
    """Exact closed segment/triangle test; parallel overlap is not ignored."""
    a,b,c=triangle
    normal=cross(sub(b,a),sub(c,a))
    if not any(normal):
        fail("D09 certified original free space meets degenerate decoded geometry")
    if dot(normal,heading):
        hit,_=_exact_finite_crossing(origin,heading,triangle)
        return hit is not None and hit<=stop
    if dot(normal,sub(origin,a)):
        return False
    drop=max(range(3),key=lambda k:abs(normal[k]))
    kept=tuple(i for i in range(3) if i!=drop)
    project=lambda value:tuple(value[k] for k in kept)
    points=tuple(map(project,triangle))
    start,trend=project(origin),project(heading)
    orient=lambda u,v:u[0]*v[1]-u[1]*v[0]
    sign=1 if orient(sub(points[1],points[0]),sub(points[2],points[0]))>0 else -1
    lower,upper=Fraction(0),stop
    for u,v in zip(points,(*points[1:],points[0]),strict=True):
        edge=sub(v,u)
        intercept=sign*orient(edge,sub(start,u))
        slope=sign*orient(edge,trend)
        if slope==0:
            if intercept<0:
                return False
            continue
        crossing=-intercept/slope
        if slope>0:
            lower=max(lower,crossing)
        else:
            upper=min(upper,crossing)
        if lower>upper:
            return False
    return True


def _original_free_space_origin(origin,shells,charge):
    return sum(sign for sign,triangles in shells.values() if _inside_shell(origin,triangles,charge))==0


def _inside_shell(origin,triangles,charge):
    # Edge/coplanar rays are not counted as either contained or free. Try a
    # finite roster of independent fixed directions and fail closed.
    for heading in _CAVITY_DIRECTIONS:
        hits=set()
        unresolved=False
        for triangle in triangles:
            charge()
            hit,uncertain=_exact_finite_crossing(origin,heading,triangle)
            if uncertain or hit in hits:
                unresolved=True
                break
            if hit is not None:
                hits.add(hit)
        if not unresolved:
            return len(hits)%2==1
    fail("D09 original cavity camera has no exact nondegenerate independent shell witness")


def _original_topology_digest(label,value):
    domain=label.encode("ascii")
    payload=canonical(value)
    return sha256(b"ASTERION/request/v1\0"+len(domain).to_bytes(8,"little")+domain+
                  len(payload).to_bytes(8,"little")+payload).hexdigest()


def _laminar_shell_forest(shells,charge,budget):
    """Derive ancestry, orientation parity and genus from actual reopened shell faces."""
    with ExitStack() as live:
        containing={}
        parents={}
        hashes={}
        children={i:[] for i in shells}
        for shell,(_,faces) in shells.items():
            vertex=faces[0][0]
            ancestors={i for i,(_,triangles) in shells.items() if shell!=i and _inside_shell(vertex,triangles,charge)}
            live.enter_context(reserved(budget,192+96*len(ancestors)))
            containing[shell]=ancestors
        for shell,ancestors in containing.items():
            budget.charge(work=64+16*len(ancestors))
            depth=len(ancestors)
            sign=shells[shell][0]
            if sign!=(1 if depth%2==0 else -1):
                fail("D09 actual reopened shell orientation does not alternate through containment")
            parent=None
            if ancestors:
                near=[i for i in ancestors if len(containing[i])==depth-1]
                if len(near)!=1 or containing[near[0]]!=ancestors-{near[0]}:
                    fail("D09 actual reopened shell ancestry does not form a strict laminar forest")
                parent=near[0]
                children[parent].append(shell)
            parents[shell]=parent
        for shell in sorted(shells,key=lambda i:-len(containing[i])):
            _,faces=shells[shell]
            vertices=set()
            for face in faces:
                budget.charge(work=32)
                vertices.update(face)
            double_genus=2-(len(vertices)-(3*len(faces)//2)+len(faces))
            if double_genus<0 or double_genus%2:
                fail("D09 actual reopened closed shell has invalid Euler genus")
            hashes[shell]=_original_topology_digest("K01-measured-laminar-topology-node/v1",
                {"genus":double_genus//2,"children":sorted(hashes[i] for i in children[shell])})
        roots=sorted(hashes[i] for i in shells if parents[i] is None)
        if not roots:
            fail("D09 actual reopened hierarchy has no material exterior")
        return parents,_original_topology_digest("K01-measured-laminar-topology-forest/v1",roots)


def _cavity_first_hit(origin,heading,target,geometry,component,shells,charge,role="negative-cavity",parents=None):
    contained={shell for shell,(_,faces) in shells.items() if _inside_shell(origin,faces,charge)}
    if not any(shells[shell][0]>0 for shell in contained) or sum(shells[shell][0] for shell in contained)!=0:
        fail("D09 claimed original cavity camera is not in a bounded material-free region")
    nearest=None
    hits=set()
    for index,(name,triangle) in enumerate(geometry):
        charge()
        hit,uncertain=_exact_finite_crossing(origin,heading,triangle)
        if uncertain:
            fail("D09 held-out cavity ray is coplanar with or strikes an unresolved reopened feature boundary")
        if hit is None:
            continue
        if nearest is None or hit<nearest:
            nearest=hit
            hits={(name,component.get(index))}
        elif hit==nearest:
            hits.add((name,component.get(index)))
    if nearest is None or len(hits)!=1:
        fail("D09 original cavity ray does not first hit an exact reopened shell")
    name,shell=next(iter(hits))
    if name!=target or shell not in shells:
        fail("D09 actual original nested first hit addresses the wrong reopened shell")
    if role=="negative-cavity":
        if shell not in contained or shells[shell][0]>=0:
            fail("D09 actual original cavity first hit is not its independently containing negative boundary")
    elif role=="positive-material-island":
        parent=(parents or {}).get(shell)
        if shell in contained or shells[shell][0]<=0 or parent not in contained or shells[parent][0]>=0:
            fail("D09 actual original island first hit must be from its independently containing adjacent void")
    else:
        fail("D09 missing exact original nested boundary role")
    return shell,nearest


def protected_depth_roster(scenario, truth, occlusion, charts, mixed):
    """Only the exact original handles consumed by _original_capture."""
    roster = {}
    def add(name, role, resource, size, sha, limit):
        value = (role, resource, size, sha)
        if (type(size) is not int or type(limit) is not int or not 0 < size <= limit <= 2**31
                or not isinstance(resource, str) or roster.setdefault(name, value) != value):
            fail("G06 metric original is ambiguous or exceeds its signed read scope")
    if scenario is not None and scenario["fixture"] == "D09":
        depth = truth["wp04DepthReconstruction"]
        bearing = truth.get("wp04D09BearingOriginals", {})
        for rows,grant in ((depth["captures"], depth), (bearing.get("originals", {}).values(), bearing)):
            for row in rows:
                if "originalResource" in row:
                    add(row["step"],"original",row["originalResource"],row["originalBytes"],
                        row["sha256"],grant["maximumBytes"])
    for scope, key, prefix, role in (
            (occlusion, "withheld", "protected-depth-", "original"),
            (charts, "originalDepth", "heldout-depth-", "original"),
            (mixed, "constructionOriginals", "depth:acquisition-", "acquisition"),
            (mixed, "heldOutOriginals", "depth:original-", "original")):
        if scope is not None:
            for i,row in enumerate(scope[key]):
                add(prefix+str(i),role,row["resource"],row["bytes"],row["sha256"],scope["maximumOriginalBytes"])
    return roster


def _protected_depth_handles(outcome, experiment, roster, budget):
    from .contracts import digest
    steps = {row["id"]: row for row in experiment["steps"]}
    native = outcome.native_state
    handles = {}
    for name,(role,resource,size,sha) in roster.items():
        budget.charge(work=128)
        source, step = native["files"][role], steps.get(name, {})
        namespace, revision = source["namespace"], source["revision"]
        request = step.get("request", {})
        dispatch = native["steps"].get(name, {})
        result, receipt = dispatch.get("result", {}), dispatch.get("observation", {})
        info = result.get("info", {})
        if (name in outcome.outputs or step.get("file") != role or request.get("method") != "nativeQuery"
                or request.get("operation") != "resourceInfo" or request.get("id") != resource
                or request.get("namespace",namespace) != namespace or request.get("revision") != revision
                or not resource.startswith(namespace+":") or receipt.get("operation") != "nativeQuery"
                or receipt.get("requestDigest") != digest(request) or receipt.get("resultDigest") != digest(result)
                or (result.get("namespace"),result.get("revision")) != (namespace,revision)
                or (info.get("mime"),info.get("size"),info.get("sha256")) != ("application/json",size,sha)):
            fail("G06 requires the actual protected original query, exact role and signed content address")
        handles[name] = Artifact(name,"application/json",sha,size,namespace,revision,resource=resource)
    return handles


def retain_protected_depth(session, outcome, experiment, roster, deadline, store, budget):
    # Metadata-only resourceInfo is not a replayable original. Stream and
    # authenticate the bytes while the granting sessions and clock are live.
    from .conformance import ActualArtifacts
    from .native_experiments import MeteredExperimentResources
    from .retained_trial import RetainedTrial
    handles = _protected_depth_handles(outcome, experiment, roster, budget)
    readers = {(a.namespace,a.revision): MeteredExperimentResources(session,roster[k][0],deadline)
               for k,a in handles.items()}
    source = RetainedTrial(outcome.profile,{"experiment":outcome.native_state["experiment"]},
                           handles,[],ActualArtifacts(sessions=readers))
    return store.capture(source,experiment,budget)


def reopen_protected_depth(outcome, experiment, roster, store, budget, owner):
    from dataclasses import replace
    from .retained_trial import CombinedSources
    # Keep withheld originals out of the product artifact/reviewer roster.
    saved = outcome.native_state.get("wp04DepthOriginals")
    if not roster:
        if saved is not None:
            fail("Unenrolled protected depth cannot be supplied by a product trial")
        return outcome
    original = store.restore(saved,experiment,budget,owner)
    if original.profile != outcome.profile or original.outputs != _protected_depth_handles(outcome,experiment,roster,budget):
        fail("Retained G06 evidence is not the complete independently enrolled original roster")
    return replace(outcome,sources=CombinedSources(original.sources,outcome.sources))


@contextmanager
def _original_capture(native, item, maximum, budget, sources, *, file_role="original"):
    step=native["steps"].get(item["step"])
    if not isinstance(step,dict) or not isinstance(step.get("result"),dict):
        fail("D09 independent fixture needs its actual pinned original resource dispatch")
    result=step["result"]
    observed=step.get("observation",{}).get("operation")
    if "originalResource" in item or "originalBytes" in item:
        file=native.get("files",{}).get(file_role)
        asset=item.get("originalResource")
        size=item.get("originalBytes")
        if (sources is None or observed not in {"nativeQuery","query"} or not isinstance(file,dict)
                or item["pointer"]!="/info" or not isinstance(asset,str) or not isinstance(file.get("namespace"),str)
                or not asset.startswith(file["namespace"]+":") or type(size) is not int or not 0<size<=maximum
                or result.get("namespace")!=file["namespace"] or result.get("revision")!=file.get("revision")):
            fail("D09 streaming must reopen the actual frozen signed original owner and exact resource")
        info=exact_pointer(result,item["pointer"])
        if (not isinstance(info,dict) or info.get("sha256")!=item["sha256"]
                or info.get("size")!=size or info.get("mime")!="application/json"):
            fail("D09 actual original metadata changed its digest, extent or media scope")
        artifact=Artifact(item["step"],info["mime"],item["sha256"],size,file["namespace"],file["revision"],resource=asset)
        # One verified source is parsed at a time; the experiment retains
        # only metadata for each capture, never a concatenated octet array.
        # Reserve the retained parsed projection after strict_json releases
        # its parsing workspace, before taking any derived evidence.
        with sources.read(artifact,budget) as raw:
            row=strict_json(raw,budget)
            with reserved(budget,32*size+8192):
                yield row
        return
    if observed!="nativeResourceRead":
        fail("D09 independent fixture needs actual original native resource bytes")
    octets=exact_pointer(result,item["pointer"])
    if not isinstance(octets,list) or not 0<len(octets)<=maximum:
        fail("D09 actual original depth bytes exceed the independent grant")
    with reserved(budget,64*len(octets)+4096):
        budget.charge(work=len(octets)*2)
        if any(type(n) is not int or not 0<=n<=255 for n in octets):
            fail("D09 original resource read did not return typed byte values")
        raw=bytes(octets)
        if sha256(raw).hexdigest()!=item["sha256"]:
            fail("D09 original calibrated depth bytes changed")
        yield strict_json(raw,budget)


def observe_depth_reconstruction(native,decoded,reference,budget,*,sources=None):
    """Reuse independently hashed originals and nearest-hit actual GLB geometry."""
    keys={"frame","captures","maximumBytes","maximumPixels","maximumTriangles","maximumRayTests","sigmaLimit"}
    if (not isinstance(reference,dict) or not keys<=reference.keys()<=keys|{"freeSpaceSigmaMargin","laminarComponents"}
            or not isinstance(reference["frame"],str) or not reference["frame"]):
        fail("D09 needs separately frozen original depth and calibrated held-out first-hit authority")
    bounds={key:reference[key] for key in keys if key.startswith("maximum")}
    if any(type(n) is not int or not 0<n<=2**31 for n in bounds.values()):
        fail("D09 independent conventional depth replay lacks finite byte and work bounds")
    multiplier=number(reference["sigmaLimit"])
    if multiplier<=0:
        fail("D09 calibrated held-out depth needs an independent positive acceptance scale")
    captures=reference["captures"]
    free_margin=number(reference["freeSpaceSigmaMargin"]) if "freeSpaceSigmaMargin" in reference else None
    if free_margin is not None and free_margin<=0:
        fail("D09 independently frozen original free-space uncertainty margin must be positive")
    laminar=reference.get("laminarComponents",[])
    if (not isinstance(laminar,list) or len(laminar)>bounds["maximumTriangles"]
            or any(not isinstance(n,str) or not n or len(n)>4096 for n in laminar)
            or len(set(laminar))!=len(laminar)):
        fail("D09 independent laminar components need an exact finite distinct roster")
    if not isinstance(captures,list) or len(captures)<2 or len(captures)>bounds["maximumRayTests"]:
        fail("D09 requires at least one original fit and one independent held-out depth view")
    fit_axes=[]
    heldout_axes=[]
    seen=set()
    verified_heldout=set()
    identities={}
    fit_case=None
    heldout_rays=fit_rays=tested=0
    free_rays=free_heldout=0
    minimum_certified_free_depth=None
    observed_cavities={}
    def charge_cavity_ray():
        nonlocal tested
        tested+=1
        if tested>bounds["maximumRayTests"]:
            fail("D09 actual independent cavity ray work exceeds the frozen grant")
        budget.charge(work=512)
    worst=Fraction(0)
    worst_fit=Fraction(0)
    pose=decoded["poses"][0]
    primitives=pose["primitives"]
    nodes=decoded["document"]["nodes"]
    face_count=sum(len(row["actualIndices"])//3 for row in primitives)
    if not 0<face_count<=bounds["maximumTriangles"]:
        fail("D09 actual reopened triangle roster exceeds the independent observation grant")
    with reserved(budget,face_count*4096+len(captures)*1536), ExitStack() as witness_memory:
        geometry=[]
        cavity_shell_cache={}
        for row in primitives:
            indices,points=row["actualIndices"],row["actualPositions"]
            if row.get("mode")!=4 or len(indices)%3:
                fail("D09 actual opened solid contains nontriangle active primitive geometry")
            if type(row.get("node")) is not int or not 0<=row["node"]<len(nodes):
                fail("D09 actual reopened triangle lacks its native owning instance")
            name=nodes[row["node"]].get("name")
            for i in range(0,len(indices),3):
                budget.charge(work=64)
                corners=tuple(vec(points[j],3) for j in indices[i:i+3])
                geometry.append((name,corners))
        def actual_laminar(target):
            if target not in cavity_shell_cache:
                budget.charge(work=len(geometry)*4)
                part=[(i,face) for i,(name,face) in enumerate(geometry) if name==target]
                if not part:
                    fail("D09 requested original nested topology has no actual reopened part")
                components,shells=_oriented_shells(part,budget)
                parents,digest=_laminar_shell_forest(shells,charge_cavity_ray,budget)
                cavity_shell_cache[target]=components,shells,parents,digest
            return cavity_shell_cache[target]
        # Reopen the complete closed member set before accepting any free
        # segment; authority cannot depend on the ordering of original views.
        for target in laminar:
            actual_laminar(target)
        for item in captures:
            rows=item.get("cavityInteriorRays") if isinstance(item,dict) else None
            if isinstance(rows,list):
                if len(rows)>bounds["maximumRayTests"]:
                    fail("D09 cavity nomination exceeds the frozen source grant")
                for sample in rows:
                    budget.charge(work=64)
                    target=sample.get("component") if isinstance(sample,dict) else None
                    if not isinstance(target,str) or not target:
                        fail("D09 cavity nomination must address an actual reopened closed part")
                    actual_laminar(target)
        for item in captures:
            budget.charge(work=64)
            if (not isinstance(item,dict) or not {"step","pointer","sha256","role","rays"}<=item.keys()<={"step","pointer","sha256","role","rays","freeSpacePixels","cavityInteriorRays","originalResource","originalBytes"}
                    or not isinstance(item["step"],str) or not (item["step"]=="depth" or item["step"].startswith("depth:"))
                    or not isinstance(item["sha256"],str) or len(item["sha256"])!=64 or item["sha256"] in seen
                    or item["role"] not in ("fit","heldout") or not isinstance(item["rays"],list)
                    or len(item["rays"])>bounds["maximumRayTests"]
                    or not (item["rays"] or item.get("freeSpacePixels") or item.get("cavityInteriorRays"))):
                fail("D09 independently admitted original depth capture identity or role is invalid")
            seen.add(item["sha256"])
            with _original_capture(native,item,bounds["maximumBytes"],budget,sources) as row:
                if (not isinstance(row,dict) or row.get("schema")!="asterion.depth-observations/1"
                        or row.get("imageOrigin")!="top-left-pixel-centers" or row.get("depthConvention")!="projective-denominator"
                        or row.get("lengthUnit")!="m" or row.get("frame")!=reference["frame"]
                        or row.get("measurementState")!="source-asserted-measured" or not row.get("calibration")):
                    fail("D09 original view does not carry its actual calibrated metric observation")
                partition=row.get("independentPartition")
                lineage=partition.get("captureLineage") if isinstance(partition,dict) else None
                if (not isinstance(lineage,list) or not lineage or partition.get("role")!=item["role"]):
                    fail("D09 actual view cannot change its independent original fit or held-out role")
                for identity in (row.get("sourceGroup"),partition.get("sourceWork"),*lineage):
                    budget.charge(work=1)
                    if not isinstance(identity,str) or not identity:
                        fail("D09 actual original depth has no disjoint source-work identity")
                    # Different aliases within one view can coincide, but no
                    # original source-work/capture lineage can cross views.
                    if identity in identities and identities[identity]!=item["role"]:
                        fail("D09 independently selected fit and held-out depth views share original source-work lineage")
                    identities[identity]=item["role"]
                origin,inverse,forward=projection(row.get("projection"))
                if "cavityInteriorRays" in item:
                    rays=item["cavityInteriorRays"]
                    if (item["role"]!="heldout" or not isinstance(rays,list) or not rays
                            or len(rays)>bounds["maximumRayTests"]):
                        fail("D09 cavity first-hit rays must be independently held out and finitely nominated")
                    visited=set()
                    scope=set((row["sourceGroup"],partition["sourceWork"],*lineage))
                    with reserved(budget,len(rays)*128):
                        for sample in rays:
                            budget.charge(work=128)
                            if (not isinstance(sample,dict) or not {"pixel","component"}<=sample.keys()<={"pixel","component","boundaryRole"}
                                    or not isinstance(sample["component"],str) or not sample["component"]):
                                fail("D09 cavity ray must select an actual original pixel and exact reconstructed part")
                            target,pixel=sample["component"],sample["pixel"]
                            role=sample.get("boundaryRole","negative-cavity")
                            if role not in ("negative-cavity","positive-material-island"):
                                fail("D09 independent nested original selected an unsupported boundary role")
                            depth,sigma=_pixel(row,pixel,bounds["maximumPixels"])
                            if tuple(pixel) in visited:
                                fail("D09 repeated original cavity pixels cannot add an independent view")
                            visited.add(tuple(pixel))
                            component,shells,parents,_=actual_laminar(target)
                            shell,observed=_cavity_first_hit(origin,inverse((*pixel,1)),target,geometry,component,
                                shells,charge_cavity_ray,role=role,parents=parents)
                            if abs(observed-depth)>multiplier*sigma:
                                fail("D09 actual original cavity first hit differs from its calibrated return")
                            previous=observed_cavities.setdefault((target,shell,role),{})
                            if item["sha256"] not in previous:
                                witness_memory.enter_context(reserved(budget,832+96*len(scope)))
                                previous[item["sha256"]]=(origin,scope)
                if "freeSpacePixels" in item:
                    pixels=item["freeSpacePixels"]
                    if (free_margin is None or not isinstance(pixels,list) or not pixels
                            or len(pixels)>bounds["maximumRayTests"]):
                        fail("D09 free-space rays need a separate frozen calibration margin and finite sample grant")
                    visited=set()
                    free_origins=set()
                    with reserved(budget,len(pixels)*128):
                        for pixel in pixels:
                            budget.charge(work=128)
                            stop=_free_depth(row,pixel,bounds["maximumPixels"],free_margin)
                            if tuple(pixel) in visited:
                                fail("D09 repeated free-space pixels cannot add independent original coverage")
                            visited.add(tuple(pixel))
                            heading=inverse((*pixel,1))
                            tested+=len(geometry)
                            if tested>bounds["maximumRayTests"]:
                                fail("D09 actual independent held-out ray work exceeds the frozen grant")
                            for name,triangle in geometry:
                                budget.charge(work=512)
                                if _free_segment_enters_triangle(origin,heading,stop,triangle):
                                    fail("D09 independently reopened geometry occupies certified original free space",component=name,pixel=pixel)
                            # Once per actual camera/member, exclude a segment
                            # wholly inside a nominated closed material shell.
                            for name in sorted(cavity_shell_cache):
                                if name not in free_origins:
                                    if not _original_free_space_origin(origin,cavity_shell_cache[name][1],charge_cavity_ray):
                                        fail("D09 certified original free-space origin is inside actual reopened solid material",component=name)
                                    free_origins.add(name)
                            minimum_certified_free_depth=(stop if minimum_certified_free_depth is None
                                                          else min(stop,minimum_certified_free_depth))
                            free_rays+=1
                            free_heldout+=item["role"]=="heldout"
                if item["rays"] or item.get("cavityInteriorRays"):
                    if item["role"]=="fit":
                        fit_axes.append(forward)
                    else:
                        heldout_axes.append(forward)
                for sample in item["rays"]:
                    budget.charge(work=128)
                    if not isinstance(sample,dict) or set(sample)!={"pixel","component"}:
                        fail("D09 frozen independent depth ray lacks original pixel and target part")
                    pixel=sample["pixel"]
                    target=sample["component"]
                    depth,sigma=_pixel(row,pixel,bounds["maximumPixels"])
                    heading=inverse((*pixel,1))
                    if item["role"]=="fit":
                        if pixel==[372,240]:
                            point=tuple(o+depth*d for o,d in zip(origin,heading,strict=True))
                            if (abs(depth-Fraction(4,5))>sigma*multiplier or any(abs(actual-want)>Fraction(1,10**8)
                                    for actual,want in zip(point,(Fraction(13,125),Fraction(0),Fraction(4,5)),strict=True))):
                                fail("D09 original calibrated worked pixel does not produce the actual metric back-projection")
                            fit_case=list(map(float,point))
                    if not isinstance(target,str) or not target:
                        fail("D09 original observer ray must address an independently identified reconstructed component")
                    if item["role"]=="fit":
                        fit_rays+=1
                    else:
                        heldout_rays+=1
                    tested+=len(geometry)
                    if tested>bounds["maximumRayTests"]:
                        fail("D09 actual independent held-out ray work exceeds the frozen grant")
                    nearest=None
                    names=set()
                    for name,triangle in geometry:
                        budget.charge(work=512)
                        z=intersect(origin,heading,triangle)
                        if z is None:
                            continue
                        if nearest is None or z<nearest:
                            nearest=z
                            names={name}
                        elif z==nearest:
                            names.add(name)
                    if nearest is None or names!={target}:
                        fail("D09 independently replayed original ray does not first hit the actual required reconstructed part", component=target)
                    residual=abs(nearest-depth)/sigma
                    if residual>multiplier:
                        fail("D09 actual reconstructed GLB first hit disagrees with measured original depth", component=target)
                    if item["role"]=="fit":
                        worst_fit=max(worst_fit,residual)
                    else:
                        worst=max(worst,residual)
                if item["role"]=="heldout":
                    verified_heldout.add(item["sha256"])
        if fit_case is None or not heldout_rays or not any(dot(a,b)<0 for a in fit_axes for b in heldout_axes):
            fail("D09 reconstruction lacks both the worked original pixel and opposite-direction held-out ray evidence")
        independently_observed_cavities=[]
        independently_observed_islands=[]
        for (name,shell,role),views in sorted(observed_cavities.items()):
            chosen=None
            items=list(views.items())
            for i,(a,(camera,scope)) in enumerate(items):
                for z,(other,other_scope) in items[i+1:]:
                    budget.charge(work=32)
                    if camera!=other and scope.isdisjoint(other_scope):
                        chosen=[a,z]
                        break
                if chosen:
                    break
            if not chosen:
                fail("D09 actual reopened cavity needs two suitably independent original interior origins",component=name)
            row={"component":name,"decodedShellId":shell,"originals":chosen}
            if role=="negative-cavity":
                independently_observed_cavities.append(row)
            else:
                independently_observed_islands.append(row)
        if free_margin is not None and not free_heldout:
            fail("D09 requested original free-space replay lacks independently held-out certified rays")
        return {"actualWorkedBackProjectionMetres":fit_case,"heldoutFirstHits":heldout_rays,"fitFirstHits":fit_rays,
                "maximumHeldoutResidualSigma":float(worst),"maximumFitResidualSigma":float(worst_fit),
                "originalDepthCaptureCount":len(seen),"originalFreeSpaceRays":free_rays,"originalHeldoutFreeSpaceRays":free_heldout,
                 "minimumOriginalCertifiedFreeDepth":None if minimum_certified_free_depth is None else float(minimum_certified_free_depth),
                "independentlyObservedCavityShells":independently_observed_cavities,
                "independentlyObservedMaterialIslands":independently_observed_islands,
                "independentlyVerifiedHeldoutOriginals":sorted(verified_heldout),
                "independentlyDecodedLaminarTopology":{name:value[3] for name,value in cavity_shell_cache.items()}}


def observe_hidden_alternatives(native,reference,captures,budget,*,depth_report=None):
    """Distinguish a real provisional shape from a selected bounded alternative."""
    fields={"provisionalStep","provisional","resolved","component"}
    if not isinstance(reference,dict) or set(reference)!=fields or not isinstance(captures,list):
        fail("D09 hidden geometry needs an independently frozen provisional and resolved comparison")
    step=reference["provisionalStep"]
    if not isinstance(step,str) or not step.startswith("reconstruct:"):
        fail("D09 hidden comparison must select the actual earlier provisional reconstruction")
    provisional=exact_pointer(native["steps"][step]["result"],reference["provisional"])
    resolved=exact_pointer(native["steps"]["reconstruct"]["result"],reference["resolved"])
    component=reference["component"]
    if (not isinstance(component,str) or not component or not isinstance(provisional,dict)
            or provisional.get("exportAvailable") is not False
            or provisional.get("reconstructionStatus")!="provisional-hidden-completion"):
        fail("D09 unresolved alternative was not retained as an actual provisional non-exportable native result")
    modes={
        "local-hidden-wall-offset-with-fixed-measured-faces":("candidateOffsets","offsetMetres","selectedOffsetMetres"),
        "generated-harmonic-hidden-continuation":("candidateAlternatives","id","selectedCandidate"),
        "local-vector-hidden-displacement-with-fixed-measured-faces":("candidateAlternatives","id","selectedCandidate"),
        "local-hidden-topology-patches-with-fixed-measured-faces":("candidateAlternatives","id","selectedCandidate"),
    }
    def select(data):
        studies=data.get("hiddenCompletionStudies") if isinstance(data,dict) else None
        if not isinstance(studies,list) or not studies:
            fail("D09 actual reconstruction has no native hidden-completion study")
        match=None
        for row in studies:
            budget.charge(work=8)
            if isinstance(row,dict) and row.get("component")==component:
                if match is not None:
                    fail("D09 actual hidden-completion study is ambiguous for the frozen editable component")
                match=row.get("study")
        if (not isinstance(match,dict) or not isinstance(match.get("mode"),str)
                or match["mode"] not in modes or match.get("canonicalFact") is not False):
            fail("D09 actual hidden candidate must remain a bounded noncanonical reconstruction")
        return match
    old,new=map(select,(provisional,resolved))
    if old["mode"]!=new["mode"]:
        fail("D09 actual selection substituted the reconstruction family")
    entries_key,id_key,selection_key=modes[old["mode"]]
    if (old.get("selectionAuthority")!="unresolved" or old.get(selection_key) is not None
            or old.get("selectionCaptures")!=[]
            or new.get("selectionAuthority")!="bounded-original-selection-comparison"):
        fail("D09 original candidate was selected before actual independent interior observations were admitted")
    state_set={"compatible","incompatible-topology-or-base-originals","incompatible-base-originals",
               "incompatible-selection-originals","unresolved-original-comparison"}
    harmonic=old["mode"]=="generated-harmonic-hidden-continuation"
    if harmonic:
        state_set.add("duplicate-realized-geometry")
    is_topology="topology-patches" in old["mode"]
    if is_topology:
        state_set.update(("compatible-awaiting-independent-cavity-originals","compatible-awaiting-independent-nested-originals"))
    if id_key=="id":
        for candidate in (old,new):
            if not isinstance(candidate.get("recipe"),dict):
                fail("D09 explicit named alternative family lacks its original declared recipe")
        # A later independently captured selection can expand the observation
        # partition, but not change the finite primitive hypothesis itself.
        optional_selection={"selectionDepthSources"}
        old_recipe={k:v for k,v in old["recipe"].items() if k not in optional_selection}
        new_recipe={k:v for k,v in new["recipe"].items() if k not in optional_selection}
        if old_recipe!=new_recipe:
            fail("D09 actual selection changed original frozen hypothesis geometry")
        channel=old_recipe.get("schema")=="asterion.hidden-solid-channel-families/1"
        if harmonic or channel:
            if old_recipe.get("schema")!=("asterion.hidden-solid-harmonic-families/1" if harmonic else "asterion.hidden-solid-channel-families/1"):
                fail("D09 actual generator did not match the signed hypothesis family")
            a,b=old.get("producer"),new.get("producer")
            if not isinstance(a,dict) or a!=b or a.get("selectionOriginalsUsedForProposal") is not False:
                fail("D09 held-out captures may select but must not generate the hidden candidates")
            if type(new.get("unresolvedOriginalComparisons")) is not int or new["unresolvedOriginalComparisons"]!=0:
                fail("D09 generated shape cannot be selected while an original comparison is unresolved")
            if harmonic:
                iterations=old_recipe.get("maximumIterations")
                if (type(iterations) is not int or not 1<=iterations<2**63 or
                        a.get("completedIterations")!=iterations or a.get("topologyChange") is not False or
                        a.get("method")!="fixed-collar-underrelaxed-discrete-harmonic-continuation" or
                        any(type(a.get(k)) is not int or a[k]<=0 for k in ("activeUnobservedVertices","retainedMeasuredNeighbourVertices"))):
                    fail("D09 generated displacement did not retain the actual measured collar and bounded search")
                schedule={0,iterations}|{1<<i for i in range(iterations.bit_length()) if (1<<i)<iterations}
            else:
                collar=a.get("originalCollarVertices")
                if (a.get("method")!="oriented-two-rim-inset-and-cyclic-minimum-cost-zipper" or a.get("actualCandidates")!=2 or
                        not isinstance(collar,list) or len(collar)!=2 or any(type(n) is not int or n<3 for n in collar)):
                    fail("D09 generated channel did not preserve the two actual source collar rings")
    def identifier(value):
        if id_key=="offsetMetres":
            return number(value)
        if not isinstance(value,str) or not value or len(value)>4096:
            fail("D09 named hidden candidate lacks its bounded original identity")
        return value
    def hypotheses(study):
        entries=study.get(entries_key)
        if not isinstance(entries,list) or len(entries)<2:
            fail("D09 native study did not retain multiple actual hidden alternatives")
        result={}
        for row in entries:
            budget.charge(work=24)
            if not isinstance(row,dict):
                fail("D09 actual candidate description is malformed")
            key=identifier(row.get(id_key))
            state=row.get("state")
            if harmonic and (type(row.get("iterations")) is not int or row["iterations"] not in schedule
                             or key!=f"harmonic:{row['iterations']}"):
                fail("D09 candidate identity disagrees with its exact scheduled native continuation")
            if key in result or not isinstance(state,str) or state not in state_set:
                fail("D09 native study has duplicate or malformed hidden hypotheses")
            signature=None
            if is_topology and state!="incompatible-topology-or-base-originals":
                topology=row.get("topology")
                cavities=row.get("cavityCount")
                if (not isinstance(topology,list) or len(topology)!=3 or any(type(n) is not int or n<0 for n in topology)
                        or type(cavities) is not int or cavities<0):
                    fail("D09 topology candidate lacks its observed topology and void signature")
                islands=row.get("materialIslandCount",0)
                forest=row.get("laminarTopologyDigest")
                if (type(islands) is not int or islands<0 or (islands and not forest)
                        or (forest is not None and (not isinstance(forest,str) or len(forest)!=64 or any(c not in "0123456789abcdef" for c in forest)))):
                    fail("D09 named hidden candidate has an invalid laminar shell signature")
                signature=(*topology,cavities,islands,forest)
            result[key]=(state,signature)
        if harmonic and len(result)!=len(schedule):
            fail("D09 generated search omitted part of its signed continuation schedule")
        if id_key=="id" and channel and set(result)!={"preserved-caps","native-channel"}:
            fail("D09 generated channel must compare the exact retained caps and the generated tunnel")
        return result
    old_alts,new_alts=map(hypotheses,(old,new))
    before={n for n,(s,_) in old_alts.items() if s.startswith("compatible")}
    after={n for n,(s,_) in new_alts.items() if s.startswith("compatible")}
    selected=identifier(new.get(selection_key))
    if (old_alts.keys()!=new_alts.keys() or len(before)!=old.get("compatibleCount") or len(before)<2
            or len(after)!=new.get("compatibleCount") or after!={selected}
            or not after<before or new_alts[selected][0]!="compatible"
            or any(new_alts[n][0]!="incompatible-selection-originals" for n in before-after)
            or any(old_alts[n][1]!=new_alts[n][1] for n in before)):
        fail("D09 actual held-out interior did not resolve exactly one member of the same original candidate family")
    if harmonic and (type(new.get("originallyContradictedAlternatives")) is not int or
                     new["originallyContradictedAlternatives"]<len(before-after)):
        fail("D09 original rays did not positively contradict the competing generated displacement")
    topology=new_alts[selected][1] if is_topology else None
    if topology is not None and not any(old_alts[name][1]!=topology for name in before-after):
        fail("D09 topology selection did not disprove a genuinely distinct original topology")
    verified={row["sha256"] for row in captures if row.get("role")=="heldout"}
    if depth_report is not None and "independentlyVerifiedHeldoutOriginals" in depth_report:
        verified.intersection_update(depth_report["independentlyVerifiedHeldoutOriginals"])
    selection=new.get("selectionCaptures")
    if not isinstance(selection,list) or not selection:
        fail("D09 resolved hidden geometry has no actual held-out interior capture")
    pins=set()
    for item in selection:
        budget.charge(work=32)
        pin=item.get("sha256") if isinstance(item,dict) else None
        if not isinstance(pin,str) or pin not in verified or pin in pins or item.get("partition")!="heldout":
            fail("D09 selected interior original did not participate in independent conventional depth replay")
        pins.add(pin)
    if topology is not None and (topology[3] or topology[4]):
        if len(pins)<2:
            fail("D09 selected nested shells require more than one independently pinned original witness")
        if depth_report is not None:
            for field,count in (("independentlyObservedCavityShells",topology[3]),
                                ("independentlyObservedMaterialIslands",topology[4])):
                rows=depth_report.get(field,[])
                if not isinstance(rows,list):
                    fail("D09 selected topology lacks an independent reopened nested observation")
                seen=set()
                for row in rows:
                    budget.charge(work=64)
                    if row.get("component")!=component:
                        continue
                    shell=row.get("decodedShellId")
                    pair=row.get("originals")
                    if (type(shell) is not int or shell in seen or not isinstance(pair,list) or len(pair)!=2
                            or len(set(pair))!=2 or not set(pair)<=pins):
                        fail("D09 independent actual nested shell uses a different original selection partition")
                    seen.add(shell)
                if len(seen)!=count:
                    fail("D09 selecting nested geometry requires independently reopening every actual signed boundary")
    if topology is not None and topology[5] is not None and depth_report is not None:
        forest=depth_report.get("independentlyDecodedLaminarTopology",{})
        if not isinstance(forest,dict) or forest.get(component)!=topology[5]:
            fail("D09 actual independently decoded laminar shell forest differs from its selected original topology")
    report={"actualCompatibleBefore":len(before),"actualCompatibleAfter":len(after),
            "heldoutInteriorCaptureCount":len(pins),"unobservedGeometryPromotedToCanonical":False}
    if id_key=="offsetMetres":
        report["selectedBoundedOffsetMetres"]=float(selected)
    else:
        report["selectedBoundedCandidate"]=selected
    if topology is not None:
        report["observedCandidateTopology"]=list(topology[:3])
        report["observedCandidateCavityCount"]=topology[3]
        report["observedCandidateMaterialIslandCount"]=topology[4]
        report["observedCandidateLaminarTopology"]=topology[5]
    return report

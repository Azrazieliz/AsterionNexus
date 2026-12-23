"""Independent D24 readback of actual native image-plane sources and motion.

The frozen observer inputs never flow to production. Geometry and timing come
from the actual E04 retained result, enrolled identities from the host, and
plate and feature evidence from independent conventional decoding.
"""
from fractions import Fraction
from itertools import chain
import math
import re

from .conformance import rational, reserved
from .contracts import OwnedFault
from .native_experiments import exact_pointer

_ROLES = {"hair": (2, 6), "ribbon": (3, 4)}
_COUNT = 120
_DT = Fraction(1, 20)


def fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def _mapping(value, name):
    if not isinstance(value, dict):
        fail("D24 needs an actual typed native record", field=name)
    return value


def _integer(value):
    return type(value) is int


def _sha(value):
    return isinstance(value, str) and re.fullmatch(r"[a-f0-9]{64}", value) is not None


def _vector(value, context):
    if (not isinstance(value, list) or len(value) != 2 or
            any(type(n) not in (float, int) or abs(n) > 1e12 or not math.isfinite(n) for n in value)):
        fail("D24 needs finite actual image-plane coordinates", field=context)
    return value


def _agree(values, expected, tolerance, role, frame, quantity):
    if any(abs(a-b) > tolerance for a,b in zip(values,expected,strict=True)):
        fail("D24 native geometry differs from independent Motion prediction",
             role=role, frame=frame, quantity=quantity)


def _clock(clock, budget, name):
    if not isinstance(clock, list) or len(clock) != _COUNT+1:
        fail("D24 native trajectory needs exactly the playback ticks and a separate terminal key", field=name)
    for k,item in enumerate(clock):
        budget.charge(work=1)
        if rational(item) != k*_DT:
            fail("D24 native source or solved clock disagrees with independent playback", frame=k, field=name)


def _region_catalog(artwork, budget):
    regions = artwork.get("regions")
    if not isinstance(regions, list) or not regions:
        fail("D24 actual native artwork does not expose planar geometry")
    catalog = {}
    count = 0
    for area in regions:
        budget.charge(work=1)
        area = _mapping(area,"region")
        points,faces,anchors = (area.get(key) for key in ("points","faces","anchors"))
        identifier,layer,opacity = (area.get(key) for key in ("id","layer","opacity"))
        if (not isinstance(identifier,str) or not identifier or identifier in catalog or
                not _integer(layer) or not 0 <= layer < 2**64 or type(opacity) not in (float,int)
                or not 0<=opacity<=1 or not _integer(area.get("pointOffset")) or area["pointOffset"] != count
                or area.get("units")!="px" or area.get("velocityUnits")!="px/s" or area.get("frame") != artwork["frame"]
                or not isinstance(points,list) or len(points)<3 or not isinstance(faces,list) or not faces
                or not isinstance(anchors,list)):
            fail("D24 native layer geometry does not preserve exact two-dimensional ownership")
        budget.charge(work=len(points)+len(faces)+len(anchors))
        for point in points:
            _vector(_mapping(point,"point").get("position"),"original point")
        if any(not _integer(i) or not 0<=i<len(points) for i in anchors):
            fail("D24 actual original anchors are outside their native region")
        for face in faces:
            if (not isinstance(face,list) or len(face)!=3 or
                    any(not _integer(i) or not 0<=i<len(points) for i in face) or len(set(face))!=3):
                fail("D24 actual two-dimensional source cell incidence is invalid")
        count += len(points)
        catalog[identifier] = area
    return catalog,count


def _observe_driver_samples(raw, field, area, tip, axis, period, amplitude, position_tol, velocity_tol, role, budget):
    driver = _mapping(field.get("nativeDriver"),"actual displacement driver")
    kind = _mapping(driver.get("retarget"),"typed retarget rule").get("valueKind")
    if kind=="regional-offset":
        locators = _mapping(field.get("transfer"),"regional transfer").get("targetLocators")
        if not isinstance(locators,list) or len(locators)>len(area["points"]):
            fail("D24 raw K06 regional displacement has no actual transferred points",role=role)
        budget.charge(work=len(locators))
        targets=[]
        for locator in locators:
            locator = _mapping(locator,"actual transferred point")
            if locator.get("kind")!="point":
                fail("D24 actual transferred regional target is not a native point",role=role)
            targets.append(locator.get("index"))
    else:
        targets = field["mapping"].get("targetPoints")
        if targets==[]:
            targets=range(len(area["points"]))
    if (not isinstance(targets,(list,range)) or not 1<=len(targets)<=len(area["points"])):
        fail("D24 actual selected native displacement has no point roster",role=role)
    budget.charge(work=len(targets))
    with reserved(budget,512+144*len(targets)):
        if (any(not _integer(i) or not 0<=i<len(area["points"]) for i in targets)
                or len(set(targets))!=len(targets) or tip not in targets):
            fail("D24 actual selected native displacement omits the independently selected tip",role=role)
        tip_index=targets.index(tip)
    source_samples,projected_samples = raw.get("samples"),field.get("samples")
    if (not isinstance(source_samples,list) or not isinstance(projected_samples,list)
            or len(source_samples)!=_COUNT+1 or len(projected_samples)!=_COUNT+1):
        fail("D24 native source values and consumed values must cover all actual times",role=role)
    for k,(source,projected) in enumerate(zip(source_samples,projected_samples,strict=True)):
        source,projected = _mapping(source,"owned sample"),_mapping(projected,"consumed sample")
        if any(rational(v.get("time"))!=k*_DT for v in (source,projected)):
            fail("D24 native displacement sample was rephased outside the frozen fixture",role=role,frame=k)
        omega=math.tau/period
        phase=omega*float(k*_DT)
        for key,expected,tol in (("value",amplitude*math.sin(phase),position_tol),
                                 ("derivative",amplitude*omega*math.cos(phase),velocity_tol)):
            raw_vector,used_vector = source.get(key),projected.get(key)
            if (not isinstance(raw_vector,list) or not isinstance(used_vector,list)
                    or len(raw_vector) not in (2,2*len(targets)) or len(used_vector)!=len(raw_vector)):
                fail("D24 actual K06 source displacement/velocity extent is invalid",role=role,frame=k)
            budget.charge(work=2*len(raw_vector))
            if any(type(n) not in (float,int) or abs(n)>1e12 or not math.isfinite(n) for n in chain(raw_vector,used_vector)):
                fail("D24 actual K06 displacement sample has a nonnumeric or nonfinite channel",role=role,frame=k)
            if raw_vector!=used_vector:
                fail("D24 E04 substituted another Motion sample after K06 invocation",role=role,frame=k)
            offset=0 if len(raw_vector)==2 else 2*tip_index
            _agree(raw_vector[offset:offset+2],[expected*x for x in axis],tol,role,k,key)


def _inside(point, corners):
    # Independent exact dyadic arithmetic from received binary64 positions.
    products = [(b[0]-a[0])*(point[1]-a[1])-(b[1]-a[1])*(point[0]-a[0])
                for a,b in zip(corners, corners[1:]+corners[:1], strict=True)]
    return ((all(v >= 0 for v in products) or all(v <= 0 for v in products)) and any(products))


def _ray(catalog, point, posed, budget):
    ray = {}
    point = tuple(map(Fraction,point))
    for ident,area in catalog.items():
        budget.charge(work=1)
        if not area["opacity"]:
            continue
        def location(ix):
            return area["points"][ix]["position"] if posed is None else posed[area["pointOffset"]+ix]
        for face in area["faces"]:
            budget.charge(work=192)
            corners = [tuple(map(Fraction,location(ix))) for ix in face]
            if not _inside(point,corners):
                continue
            depth = area["layer"]
            if depth in ray and ray[depth] != ident:
                fail("D24 actual independent ray has conflicting same-depth material owners")
            ray[depth] = ident
            break
    return [ray[depth] for depth in sorted(ray)]


def observe_flat_motion_execution(native, edited_sha, probes, truth, budget):
    if (not isinstance(truth,dict) or set(truth) != {"motion","roles","pixelTolerance","velocityTolerance"}
            or not isinstance(truth["motion"],str) or not truth["motion"].startswith("/")
            or not isinstance(truth["roles"],dict) or truth["roles"].keys() != _ROLES.keys()):
        fail("D24 needs independently enrolled planar driver, anchor and unit-tip selectors")
    position_tol, velocity_tol = truth["pixelTolerance"],truth["velocityTolerance"]
    if any(type(n) not in (float,int) or not 0 < n <= cap
           for n,cap in zip((position_tol,velocity_tol),(0.125,0.125),strict=True)):
        fail("D24 independent tolerances cannot hide a moved anchor, missed phase or wrong endpoint slope")
    files = _mapping(native.get("files"),"host file enrollment")
    steps = _mapping(native.get("steps"),"host captured steps")
    for role,profile in (("hair","K06"),("ribbon","K06"),("animation","E04")):
        row = _mapping(files.get(role),"host file")
        if (row.get("profile")!=profile or not isinstance(row.get("namespace"),str)
                or not row["namespace"] or not _sha(row.get("revision"))):
            fail("D24 selected improper native derivative or immutable revision", role=role)
    if files["hair"]["namespace"]==files["ribbon"]["namespace"]:
        fail("D24 selected only one native Motion authority")
    for row in files.values():
        budget.charge(work=1)
        if _mapping(row,"native file").get("profile")=="E03":
            fail("D24 native 2D experiment must not enroll a 3D specialist")
    before = _mapping(native.get("receiversBefore"),"pre-operation immutable file observations")
    after = _mapping(native.get("receiversAfter"),"post-operation immutable file observations")
    if native.get("receiverUnchanged") is not True:
        fail("D24 read-only producer and Knowledge enrollment changed")
    for role in ("hair","ribbon","animation"):
        if (not isinstance(before.get(role),dict) or before[role]!=after.get(role)
                or any(before[role].get(k)!=files[role][k] for k in ("namespace","revision"))
                or not _sha(before[role].get("closureDigest"))):
            fail("D24 missing matching immutable receiver/Knowledge closure", role=role)

    stage = _mapping(steps.get("animate"),"E04 actual native production")
    motion = _mapping(exact_pointer(stage.get("result"),truth["motion"]),"retained Motion construction")
    artwork = _mapping(motion.get("artwork"),"artwork")
    sampled = _mapping(motion.get("sampled"),"native K06 sampling")
    solved = _mapping(motion.get("solved"),"actual 2D solve")
    if (not _sha(edited_sha) or artwork.get("sourceSha256")!=edited_sha
            or not isinstance(artwork.get("frame"),str) or not artwork["frame"].startswith("artwork:")
            or artwork.get("originalPixelsUnchanged") is not True or solved.get("converged") is not True
            or solved.get("endpointIsObservation") is not True or sampled.get("duplicatePlaybackEndpoint") is not False
            or not _integer(sampled.get("frameCount")) or sampled["frameCount"] != _COUNT or rational(sampled.get("duration"))!=6):
        fail("D24 actual E04 construction does not consume the same accepted 2D plate and exact six-second solve")
    _clock(sampled.get("times"),budget,"sampling")
    _clock(solved.get("sourceClock"),budget,"solved trajectory")

    roster = artwork.get("regions")
    if not isinstance(roster,list):
        fail("D24 needs actual independently inspected planar regions")
    with reserved(budget,4096+512*len(roster)):
        return _observe_paths(artwork,sampled,solved,files,edited_sha,probes,truth,position_tol,velocity_tol,budget)


def _observe_paths(artwork,sampled,solved,files,edited_sha,probes,truth,position_tol,velocity_tol,budget):
    regions,count = _region_catalog(artwork,budget)
    calls, fields = sampled.get("calls"), sampled.get("fields")
    if not isinstance(calls,list) or len(calls)!=2 or not isinstance(fields,list) or len(fields)!=2:
        fail("D24 actual paired K06 invocation and projected field populations are incomplete")
    observed = {}
    channels = {}
    for role,(period,amplitude) in _ROLES.items():
        budget.charge(work=32)
        selection = _mapping(truth["roles"][role],"independent Motion selection")
        if (selection.keys()!={"operation","driver","region","anchorPoint","tipPoint"}
                or any(not isinstance(selection[k],str) or not selection[k] for k in ("operation","driver","region"))):
            fail("D24 needs exact independently frozen native Motion operation and local geometry",role=role)
        match = [(i,call) for i,call in enumerate(calls)
                 if all(_mapping(_mapping(call,"Motion call").get("pin"),"Motion pin").get(k)==files[role][k]
                        for k in ("namespace","revision"))]
        if len(match)!=1:
            fail("D24 actual E04 result substitutes or duplicates a selected K06 source",role=role)
        index,call = match[0]
        pin = call["pin"]
        selected = _mapping(call.get("source"),"runtime Motion source")
        invocation = _mapping(_mapping(call.get("invocation"),"runtime Motion invocation").get("result"),"invocation result")
        if (not _integer(call.get("sampleCallIndex")) or call["sampleCallIndex"]!=index
                or any(selected.get(k)!=files[role][k] for k in ("namespace","revision"))
                or selected.get("operation")!=selection["operation"] or invocation.get("source")!=pin
                or invocation.get("state")!="native-sampled-fields"
                or not isinstance(pin.get("object"),str) or not pin["object"]):
            fail("D24 actual Motion sampler did not use the exact enrolled source and operation",role=role)
        _clock(_mapping(invocation.get("clock"),"invocation clock").get("times"),budget,role)
        choice,source_fields = call.get("choices"),invocation.get("fields")
        if (not isinstance(choice,list) or len(choice)!=1 or not isinstance(source_fields,list) or len(source_fields)!=1
                or _mapping(choice[0],"driver choice").get("driver")!=selection["driver"]
                or rational(_mapping(choice[0].get("choice"),"period choice").get("period"))!=period
                or _mapping(source_fields[0],"raw Motion field").get("id")!=selection["driver"]
                or source_fields[0].get("source")!=pin):
            fail("D24 actual native source selected another driver or period",role=role)
        field = _mapping(fields[index],"projected Motion field")
        if (field.get("sampleCallIndex")!=index or field.get("source")!=pin or field.get("id")!=selection["driver"]
                or field.get("effect")!="displacement" or field.get("units")!="px" or field.get("frame")!=artwork["frame"]
                or _mapping(field.get("mapping"),"planar correspondence").get("region")!=selection["region"]):
            fail("D24 actual retargeted Motion does not drive its independently enrolled native layer",role=role)
        area = _mapping(regions.get(selection["region"]),"actual driven region")
        anchor,tip = selection["anchorPoint"],selection["tipPoint"]
        if (not _integer(anchor) or anchor not in area["anchors"] or not _integer(tip) or
                not 0<=tip<len(area["points"]) or tip in area["anchors"]):
            fail("D24 measured fixed root and moving unit tip are not distinct native points",role=role)
        reference = _mapping(probes.get(role),"independently decoded feature calibration")
        _agree(area["points"][anchor]["position"],_vector(reference.get("anchor"),"anchor"),position_tol,role,0,"original anchor")
        _agree(area["points"][tip]["position"],_vector(reference.get("tip"),"tip"),position_tol,role,0,"original tip")
        axis = _vector(reference.get("axis"),"independent driver axis")
        if not math.isclose(math.hypot(*axis),1.,rel_tol=0.,abs_tol=1e-12):
            fail("D24 independent unit tip direction is invalid",role=role)
        _observe_driver_samples(source_fields[0],field,area,tip,axis,period,amplitude,position_tol,velocity_tol,role,budget)
        channels[role] = (area["pointOffset"]+anchor,area["pointOffset"]+tip,reference["anchor"],reference["tip"],axis,period,amplitude)
        observed[role] = {"namespace":pin["namespace"],"revision":pin["revision"],"operation":selection["operation"],
                          "driver":selection["driver"],"region":selection["region"],"periodSeconds":period}
    hair,ribbon = (observed[role]["region"] for role in _ROLES)
    if hair==ribbon:
        fail("D24 both K06 sources cannot alias the same physical native layer")

    frames = solved.get("frames")
    if not isinstance(frames,list) or len(frames)!=_COUNT+1:
        fail("D24 actual native solve is missing its exact pose sequence")
    with reserved(budget,4096):
        for k,frame in enumerate(frames):
            frame = _mapping(frame,"solved frame")
            points,coordinates,velocity = (frame.get(n) for n in ("points","coordinates","velocity"))
            if (not all(isinstance(n,list) for n in (points,coordinates,velocity)) or len(points)!=count
                    or len(coordinates)!=2*count or len(velocity)!=2*count):
                fail("D24 native solved coordinates are not complete planar positions and velocities",frame=k)
            budget.charge(work=count*12)
            for i,point in enumerate(points):
                point = _vector(point,"posed point")
                if _vector(coordinates[2*i:2*i+2],"solved coordinate")!=point:
                    fail("D24 solver and raster disagree on their actual planar coordinates",frame=k)
                _vector(velocity[2*i:2*i+2],"pose velocity")
            for role,(a,z,anchor,tip,axis,period,amplitude) in channels.items():
                omega = math.tau/period
                phase = omega*float(k*_DT)
                offset,rate = amplitude*math.sin(phase),amplitude*omega*math.cos(phase)
                _agree(points[a],anchor,position_tol,role,k,"fixed root")
                _agree(velocity[2*a:2*a+2],(0.,0.),velocity_tol,role,k,"fixed root velocity")
                _agree(points[z],[v+offset*i for v,i in zip(tip,axis,strict=True)],position_tol,role,k,"unit tip")
                _agree(velocity[2*z:2*z+2],[rate*i for i in axis],velocity_tol,role,k,"unit tip velocity")
        start,end = frames[0],frames[-1]
        budget.charge(work=count*4)
        for i in range(count):
            _agree(start["points"][i],end["points"][i],position_tol,"both",_COUNT,"native position seam")
            _agree(start["velocity"][2*i:2*i+2],end["velocity"][2*i:2*i+2],velocity_tol,"both",_COUNT,"native velocity seam")
        reveal = _mapping(probes.get("reveal"),"independent reveal")
        k,point = reveal.get("frame"),reveal.get("point")
        if not _integer(k) or not 0<k<_COUNT or not isinstance(point,list) or len(point)!=2 or any(not _integer(q) for q in point):
            fail("D24 independent occlusion ray is not a real playback frame and pixel")
        original_ray = _ray(regions,point,None,budget)
        opening_ray = _ray(regions,point,start["points"],budget)
        posed_ray = _ray(regions,point,frames[k]["points"],budget)
        if (original_ray[-2:]!=[ribbon,hair] or opening_ray[-2:]!=[ribbon,hair]
                or posed_ray[-1:]!=[ribbon]):
            fail("D24 decoded disocclusion does not match independently intersected original and posed layer order")

    return {"actualPlanarMotionSources":observed,"observedPlaybackTicks":_COUNT,"observedSeparateSeam":True,
            "actualOriginalAndPosedOcclusionRays":[original_ray,opening_ray,posed_ray],
            "actualNative2DSourceSha256":edited_sha,"enrolled3DSpecialist":False,
            "scope":"frozen image-plane geometry and admitted package roster; not a whole-host dependency trace"}

"""Future D24 E04 half: real signed outputs and separate format readback.

Two completed authorized E04 revisions (APNG and Ugoira) must originate from
the same accepted flat plate, exact Motion sources and requested conditions.
The fixture never substitutes an image, a precomputed trajectory or an
owner success flag for the actual native source state.
"""
from __future__ import annotations

import json
import math
import os
import struct
import tempfile
import zipfile
import zlib
from fractions import Fraction
from hashlib import sha256
from pathlib import Path

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault
from test_wp04_planar_correction_qualification import _value


SIZE=(1600,2400)
PLAYBACK_COUNT=120
FRAME_DURATION=Fraction(1,20)


def pinned_bytes_to_file(session, pin, path, maximum):
    revision=pin["revision"]
    identity=pin["resource"]
    descriptor=session.request({"method":"nativeQuery","operation":"resourceInfo","id":identity,"revision":revision})
    assert descriptor["revision"]==revision and descriptor["namespace"]==pin["namespace"]
    info=descriptor["info"];extent=info["size"]
    assert isinstance(maximum,int) and 0<extent<=maximum and info["sha256"]==pin["sha256"]
    digest=sha256()
    with path.open("xb") as output:
        for first in range(0,extent,1<<16):
            end=min(first+(1<<16),extent)
            result=session.request({"method":"nativeResourceRead","id":identity,"revision":revision,"start":first,"end":end})
            assert (result["namespace"],result["revision"],result["resource"],result["start"],result["end"],result["sha256"])==(
                pin["namespace"],revision,identity,first,end,pin["sha256"])
            value=result["bytes"]
            raw=bytes(value["nativeBytes"] if isinstance(value,dict) else value)
            assert len(raw)==end-first
            digest.update(raw);output.write(raw)
    assert digest.hexdigest()==pin["sha256"]


def independent_apng_clock(file, *, size=SIZE, frame_count=PLAYBACK_COUNT, delay=FRAME_DURATION, plays=0):
    """Read the actual Portable Network Graphics chunk stream incrementally."""
    expected_extent=size
    durations=[];seen_control=None;sequence=0;dimensions=None
    with file.open("rb") as stream:
        assert stream.read(8)==b"\x89PNG\r\n\x1a\n"
        ended=False
        while not ended:
            size_kind=stream.read(8)
            assert len(size_kind)==8
            size,kind=struct.unpack(">I4s",size_kind)
            checksum=zlib.crc32(kind);remaining=size;small=b""
            while remaining:
                block=stream.read(min(remaining,1<<16))
                assert block
                if kind in (b"IHDR",b"fcTL",b"fdAT",b"acTL") and not small:
                    small=block[:26]
                checksum=zlib.crc32(block,checksum);remaining-=len(block)
            actual=stream.read(4)
            assert len(actual)==4 and struct.unpack(">I",actual)[0]==checksum&0xffffffff
            if kind==b"IHDR":
                assert size==13 and dimensions is None
                dimensions=struct.unpack(">II",small[:8])
            elif kind==b"acTL":
                assert size==8 and seen_control is None
                seen_control=struct.unpack(">II",small)
            elif kind==b"fcTL":
                assert size==26 and seen_control is not None
                assert struct.unpack(">I",small[:4])[0]==sequence
                n,d=struct.unpack(">HH",small[20:24])
                durations.append(Fraction(n,d or 100));sequence+=1
            elif kind==b"fdAT":
                assert size>4 and struct.unpack(">I",small[:4])[0]==sequence
                sequence+=1
            elif kind==b"IEND":
                assert size==0 and not stream.read(1)
                ended=True
    assert dimensions==expected_extent and seen_control==(frame_count,plays)
    assert durations==[delay]*frame_count


def qtime(value):
    return Fraction(value["numerator"],value["denominator"])


def compare_vec(actual,expected,atol):
    assert len(actual)==len(expected)
    assert all(math.isclose(x,y,rel_tol=0.,abs_tol=atol) for x,y in zip(actual,expected,strict=True))


def _exact_hermite(a,z,va,vz,duration):
    a,z,va,vz=map(Fraction,(a,z,va,vz))
    return (a,duration*va,3*(z-a)-duration*(2*va+vz),2*(a-z)+duration*(va+vz))


def _difference(a,z):
    return tuple(x-y for x,y in zip(a,z,strict=True))


def _power_product(a,z):
    output=[Fraction(0)]*(len(a)+len(z)-1)
    for i,x in enumerate(a):
        for j,y in enumerate(z):
            output[i+j]+=x*y
    return tuple(output)


def _positive_exact_polynomial(power,minimum=Fraction(0),maximum_depth=14,maximum_cells=2048):
    from math import comb
    degree=len(power)-1
    controls=[sum(power[j]*Fraction(comb(i,j),comb(degree,j)) for j in range(i+1)) for i in range(degree+1)]
    stack=[(controls,0)]
    visited=0
    while stack:
        row,depth=stack.pop()
        visited+=1
        if visited>maximum_cells:
            return False
        if min(row)>minimum:
            continue
        if max(row)<=minimum or depth==maximum_depth:
            return False
        left=[row[0]];right=[row[-1]]
        while len(row)>1:
            row=[(a+z)/2 for a,z in zip(row,row[1:])]
            left.append(row[0]);right.append(row[-1])
        stack.append((right[::-1],depth+1));stack.append((left,depth+1))
    return True


def independently_observe_planar_geometry(artwork,solved,knots,case):
    frames=solved["frames"]
    ordered=[];original=[];anchors=[]
    for region in artwork["regions"]:
        base=len(original)
        assert region["pointOffset"]==base
        original.extend(tuple(map(Fraction,row["position"])) for row in region["points"])
        ordered.extend(tuple(base+index for index in face) for face in region["faces"])
        anchors.extend(base+index for index in region["anchors"])
    assert ordered and anchors and len(knots)==len(frames)
    minimum=Fraction(case.get("minimumOriginalDoubleAreaPixelsSquared",0))
    maximum_depth=case.get("maximumIndependentFacetSubdivisionDepth",14)
    maximum_cells=case.get("maximumIndependentFacetCells",2048)
    assert minimum>=0 and type(maximum_depth) is int and 1<=maximum_depth<=30
    assert type(maximum_cells) is int and maximum_cells>0
    anchor_allowance=Fraction(case["anchorTolerancePixels"])
    signs=[]
    for a,y,z in ordered:
        pa,pb,pc=original[a],original[y],original[z]
        (bx,by),(cx,cy)=_difference(pb,pa),_difference(pc,pa)
        area=bx*cy-by*cx
        assert area
        signs.append(1 if area>0 else -1)
    native=solved["continuousContacts"]
    assert native["passed"] and len(native["intervals"])==len(knots)-1
    for i,left in enumerate(frames[:-1]):
        end=frames[i+1];duration=knots[i+1]-knots[i]
        assert duration>0 and len(left["coordinates"])==len(left["velocity"])==2*len(original)
        assert len(end["coordinates"])==len(end["velocity"])==2*len(original)
        curves=[_exact_hermite(a,z,va,vz,duration) for a,z,va,vz in zip(
            left["coordinates"],end["coordinates"],left["velocity"],end["velocity"],strict=True)]
        for vertex in anchors:
            for k in (0,1):
                a,b,c,d=curves[2*vertex+k]
                controls=(a,a+b/3,a+(2*b+c)/3,a+b+c+d)
                assert max(abs(value-original[vertex][k]) for value in controls)<=anchor_allowance
        for (a,y,z),sign in zip(ordered,signs,strict=True):
            x1,y1=(_difference(curves[2*y+k],curves[2*a+k]) for k in (0,1))
            x2,y2=(_difference(curves[2*z+k],curves[2*a+k]) for k in (0,1))
            area=_difference(_power_product(x1,y2),_power_product(y1,x2))
            assert _positive_exact_polynomial(tuple(sign*value for value in area),minimum,maximum_depth,maximum_cells)
        claimed=native["intervals"][i]
        assert qtime(claimed["start"])==knots[i] and qtime(claimed["end"])==knots[i+1]
        assert claimed["passed"] and claimed["topology"]["totalFacets"]==len(ordered)
        assert claimed["topology"]["provedFacets"]==len(ordered)


def test_future_d24_independent_geometry_observer_rejects_only_interior_fold():
    # Endpoints are both valid; the independent determinant detects a fold.
    assert _positive_exact_polynomial((Fraction(1),Fraction(0)))
    assert not _positive_exact_polynomial((Fraction(1),Fraction(-8),Fraction(8)))


def _point_face_weights(point, triple):
    a, b, c = triple
    ab, ac, ap = _difference(b, a), _difference(c, a), _difference(point, a)
    cross = lambda left, right: left[0]*right[1]-left[1]*right[0]
    determinant = cross(ab, ac)
    assert determinant != 0
    v, w = cross(ap, ac)/determinant, cross(ab, ap)/determinant
    return (1-v-w, v, w)


def decoded_inferred_rgba(witness, original):
    # Independent native-to-RGBA8 arithmetic. D24's motion fixture does
    # not apply pigment effects to the newly revealed ribbon material.
    native=list(map(Fraction,witness["completionSample"]))
    assert len(native) in (3,4) and all(-1<=v<=1 for v in native)
    assert witness["pigmentOperationCount"]==0
    foreground=[(v+1)/2 for v in native]
    if len(foreground)==3:
        foreground.append(Fraction(1))
    surface_opacity=Fraction(witness["surfaceOpacity"])
    # The D24 worked ribbon contributes opaque paint. Other translucent
    # layered cases must provide an independent lower-layer instrument,
    # not treat a producer's composite-background sample as truth.
    calibrated_foreground_alpha=surface_opacity*foreground[3]
    assert witness.get("compositeBackgroundSample") is None or calibrated_foreground_alpha==1
    underlying=foreground if witness["usesGeneratedBackground"] else [Fraction(v,255) for v in original]
    assert 0<=surface_opacity<=1
    alpha=surface_opacity*foreground[3]
    fill=underlying[3]*(1-alpha)
    denominator=alpha+fill
    result=[Fraction(0)]*3 if not denominator else [
        (foreground[k]*alpha+underlying[k]*fill)/denominator for k in range(3)]
    return tuple(round(v*255) for v in [*result,denominator])


def _ordered_artwork(regions, points, sample):
    # Independently intersect all geometry, not only the nearest surface.
    # An ambiguity at a hidden depth is still an invalid ordered ray.
    found={}
    for region in regions:
        base=region["pointOffset"]
        for face in region["faces"]:
            indices=tuple(base+i for i in face)
            weights=_point_face_weights(sample,tuple(points[i] for i in indices))
            if min(weights)>=0:
                layer=region["layer"]
                previous=found.get(layer)
                assert previous is None or previous[1]["id"]==region["id"]
                if previous is None:
                    found[layer]=(layer,region,indices,weights)
    return [found[layer] for layer in sorted(found)]


def _foremost_artwork(regions, points, sample):
    ray=_ordered_artwork(regions,points,sample)
    return ray[-1] if ray else None


def independent_source_layer_rgba(motion, frame, pixel, original):
    """Observe actual separated source footprints and recompute the full ray.

    Work from independently decoded original pixels and the retained native
    solved mesh/field state, never the producer's composite or inferred flag.
    Return no result where a transmitting source layer or the uncovered
    background is not observable. This instrument's independently measured
    color domain is unpigmented source paint; pigment acceptance uses its
    separate material-calibration instrument.
    """
    regions=motion["artwork"]["regions"]
    rest=[tuple(map(Fraction,row["position"])) for region in regions for row in region["points"]]
    posed=[tuple(map(Fraction,row)) for row in motion["solved"]["frames"][frame]["points"]]
    point=tuple(map(Fraction,pixel))
    width,height=original.size
    assert 0<=pixel[0]<width and 0<=pixel[1]<height
    initial=_ordered_artwork(regions,rest,point)
    current=_ordered_artwork(regions,posed,point)
    base=None if initial else tuple(Fraction(v,255) for v in original.getpixel(pixel))
    # Keep premultiplied unit colors throughout the independent calculation.
    stack=None if base is None else ([base[i]*base[3] for i in range(3)],base[3],[])
    for _,region,face,weights in current:
        opacity=Fraction(region["opacity"])
        coordinate=[sum(rest[index][axis]*weight for index,weight in zip(face,weights,strict=True))
                    for axis in (0,1)]
        for field in motion["sampled"]["fields"]:
            if field["mapping"]["region"]!=region["id"]:
                continue
            if field["effect"]=="flow":
                assert field["units"]=="px"
                coordinate=[q+Fraction(d) for q,d in zip(coordinate,field["samples"][frame]["value"],strict=True)]
            elif field["effect"]=="opacity":
                (value,)=field["samples"][frame]["value"]
                opacity*=Fraction(value)
            elif field["effect"]=="pigment":
                # Do not silently call a pigment-bearing layer unpigmented.
                raise OwnedFault("unacquired_acceptance_case","Use the independent pigment-calibration instrument for this ray")
        assert 0<=opacity<=1
        if not opacity:
            continue
        x,y=coordinate
        if not (0<=x<=width-1 and 0<=y<=height-1):
            stack=None
            continue
        x0,y0=math.floor(x),math.floor(y)
        taps=[]
        for yy,wy in ((y0,1-(y-y0)),(min(y0+1,height-1),y-y0)):
            for xx,wx in ((x0,1-(x-x0)),(min(x0+1,width-1),x-x0)):
                weight=wx*wy
                if weight:
                    taps.append(((xx,yy),weight))
        assert sum(weight for _,weight in taps)==1
        source=[]
        for tap,weight in taps:
            source_ray=_ordered_artwork(regions,rest,tuple(map(Fraction,tap)))
            if len(source_ray)!=1 or source_ray[0][1]["id"]!=region["id"] or Fraction(source_ray[0][1]["opacity"])!=1:
                source=[]
                break
            source.append((tuple(Fraction(v,255) for v in original.getpixel(tap)),weight))
        if not source:
            stack=None
            continue
        coverage=sum(color[3]*weight for color,weight in source)*opacity
        premult=[sum(color[k]*color[3]*weight for color,weight in source)*opacity for k in range(3)]
        if not coverage:
            continue
        if coverage==1:
            stack=(premult,coverage,[region["id"]])
        elif stack is not None:
            behind,alpha,members=stack
            stack=([a+(1-coverage)*z for a,z in zip(premult,behind,strict=True)],
                   coverage+(1-coverage)*alpha,[*members,region["id"]])
    if stack is None:
        return None
    premult,alpha,members=stack
    rgb=[v/alpha for v in premult] if alpha else [Fraction(0)]*3
    return tuple(round(v*255) for v in [*rgb,alpha]),members


def independent_revealed_material(motion, frame, receipt, case):
    regions=motion["artwork"]["regions"]
    original_points=[tuple(map(Fraction,row["position"])) for region in regions for row in region["points"]]
    current_points=[tuple(map(Fraction,row)) for row in motion["solved"]["frames"][frame]["points"]]


    offset=receipt["pixelIndex"]
    x,y=offset%SIZE[0],offset//SIZE[0]
    assert 0<=y<SIZE[1]
    result=_foremost_artwork(regions,current_points,(Fraction(x),Fraction(y)))
    assert result is not None
    layer,region,face,weights=result
    assert region["id"]==receipt["region"] and layer==receipt["currentLayer"]
    coordinates=tuple(sum(original_points[i][k]*w for i,w in zip(face,weights,strict=True)) for k in (0,1))
    # Include any typed native flow on this region on the exact sampled
    # source frame. No generator pixel or inferred provenance is used.
    for field in motion["sampled"]["fields"]:
        if field["effect"]=="flow" and field["mapping"]["region"]==region["id"]:
            vector=field["samples"][frame]["value"]
            assert field["units"]=="px"
            coordinates=tuple(q+Fraction(d) for q,d in zip(coordinates,vector,strict=True))
    compare_vec(coordinates,receipt["sourceCoordinate"],case["anchorTolerancePixels"])
    prior=_foremost_artwork(regions,original_points,coordinates)
    assert prior is not None
    observed_layer,occluder,_,_=prior
    assert observed_layer>layer and observed_layer==receipt["sourceCoverLayer"]
    assert occluder["opacity"]==1 and occluder["id"]==receipt["originalOccluder"]
    assert receipt["completionWasGenerated"] is True
    assert receipt["usesGeneratedBackground"]==(_foremost_artwork(regions,original_points,(Fraction(x),Fraction(y))) is not None)
    return (x,y),region["id"],occluder["id"],receipt


def observe_motion(motion, observer, case, original_sha):
    assert observer["complete"] and observer["coherent"]
    before=motion["sampled"];actual=motion["solved"]
    assert motion["artwork"]["sourceSha256"]==original_sha and not motion["artwork"].get("dynamics")
    domain=b"owned-artwork-frame/v1"
    exact_source_frames=set()
    for channels in (3,4):
        canonical=json.dumps({"extent":[1,channels,SIZE[1],SIZE[0]],"source":original_sha},
            sort_keys=True,separators=(",",":")).encode()
        name=sha256(b"ASTERION/request/v1\x00"+len(domain).to_bytes(8,"little")+domain+
            len(canonical).to_bytes(8,"little")+canonical).hexdigest()
        exact_source_frames.add("artwork:"+name)
    assert motion["artwork"]["frame"] in exact_source_frames
    assert all(region["frame"]==motion["artwork"]["frame"] and region["units"]=="px" for region in motion["artwork"]["regions"])
    assert before["duplicatePlaybackEndpoint"] is False and before["frameCount"]==PLAYBACK_COUNT
    knots=list(map(qtime,before["times"]))
    assert knots==[i*FRAME_DURATION for i in range(PLAYBACK_COUNT+1)]
    assert len(actual["frames"])==len(knots) and actual["converged"]
    independently_observe_planar_geometry(motion["artwork"],actual,knots,case)
    calls=before["calls"]
    assert len(calls)==2 and calls[0]["pin"]!=calls[1]["pin"]
    assert len(case["motionOwners"])==2
    assert {r["role"] for r in case["motionOwners"]}=={"hair","ribbon"}
    for expected in case["motionOwners"]:
        matches=[call for call in calls if all(call["pin"][k]==expected[k] for k in ("namespace","revision"))]
        assert len(matches)==1
        assert matches[0]["invocation"]["result"]["source"]==matches[0]["pin"]
        assert len(matches[0]["choices"])==1
        assert Fraction(*matches[0]["choices"][0]["choice"]["period"])==(2 if expected["role"]=="hair" else 3)
    assert len(case["requiredIndependentAnchors"])>=2
    for landmark in case["requiredIndependentAnchors"]:
        # Independent fixture anchors are mapped against the actual native
        # region, not guessed from a point number in the generated package.
        (region,)=tuple(r for r in motion["artwork"]["regions"] if r["id"]==landmark["region"])
        point=region["pointOffset"]+landmark["nativePointOrdinal"]
        before_point=region["points"][landmark["nativePointOrdinal"]]["position"]
        for frame in actual["frames"]:
            compare_vec(frame["points"][point],before_point,case["anchorTolerancePixels"])
    beginning,end=actual["frames"][0],actual["frames"][-1]
    for a,z in zip(beginning["points"],end["points"],strict=True):
        compare_vec(a,z,case["seamTolerancePixels"])
    for a,z in zip(beginning["velocity"],end["velocity"],strict=True):
        assert math.isclose(a,z,rel_tol=0.,abs_tol=case["seamTolerancePixelsPerSecond"])
    # D24's enrolled design fixes those explanatory reference controls.
    # The output must contain actual corresponding moved tip positions.
    for tip,current_frame,displacement in ((case["hairTip"],10,6.),(case["ribbonTip"],15,4.)):
        (region,)=tuple(r for r in motion["artwork"]["regions"] if r["id"]==tip["region"])
        at=region["pointOffset"]+tip["nativePointOrdinal"]
        axis=tip["xAxis"]
        assert axis in (0,1)
        start=beginning["points"][at][axis];quarter=actual["frames"][current_frame]["points"][at][axis]
        assert math.isclose(quarter-start,displacement,rel_tol=0.,abs_tol=case["analyticTipTolerancePixels"])


def _check_left_eye_role(motion, samples, enrollment):
    """Match authored points to the foremost native geometry independently."""
    regions=motion["artwork"]["regions"]
    assert sum(r["id"]==enrollment["region"] for r in regions)==1
    rest=[tuple(map(Fraction,row["position"])) for region in regions for row in region["points"]]
    observations=[rest]+[list(map(lambda row:tuple(map(Fraction,row)),f["points"]))
                         for f in motion["solved"]["frames"]]
    for points in observations:
        for point in samples:
            chart=_foremost_artwork(regions,points,tuple(map(Fraction,point)))
            assert chart is not None and chart[1]["id"]==enrollment["region"]
            assert chart[1]["opacity"]==1.0

def qualified_source(library, constructed, target, maximum, input_sha, case, *, semantic_samples=()):
    with library.open(constructed["package"],**constructed["openOptions"]) as session:
        pinned_bytes_to_file(session,constructed,target,maximum)
        source=_value(session,constructed,"/payload/animationSourceState")
        assert source["schema"]=="asterion.native-planar-animation-source/1" and source["motionBound"]
        assert source["sourceSha256"]==input_sha and source["frameCount"]==PLAYBACK_COUNT
        assert tuple(reversed(source["extent"]))==SIZE and qtime(source["delay"])==FRAME_DURATION
        motion=_value(session,constructed,"/payload/motionConstruction")
        observer=_value(session,constructed,"/payload/motionVerification")
        observe_motion(motion,observer,case,input_sha)
        if semantic_samples:
            _check_left_eye_role(motion,semantic_samples,case["leftEyeMark"])
        provenance=[row for window in source["nativeWindows"] for row in window["artworkFrameProvenance"]]
        assert [item["frame"] for item in provenance]==list(range(PLAYBACK_COUNT))
        assert all(row["schema"]=="asterion.native-artwork-frame-provenance/1" and not row["completionIsCanonicalObservation"]
                   and row["protectedConflicts"]==0 for row in provenance)
        independently_revealed={}
        for row in provenance:
            if row["newlyRevealedMaterialPixels"]>0:
                witnesses=row["revealedMaterialWitnesses"]
                assert witnesses and row["firstRevealedMaterial"]==witnesses[0]
                verified=[independent_revealed_material(motion,row["frame"],receipt,case) for receipt in witnesses]
                assert len({(region,occluder) for _,region,occluder,_ in verified})==len(witnesses)
                assert len(witnesses)<=row["newlyRevealedMaterialPixels"]
                independently_revealed[row["frame"]]=verified
            else:
                assert row["firstRevealedMaterial"] is None and row["revealedMaterialWitnesses"]==[]
        return provenance,independently_revealed


def test_d24_preserves_original_pixels_and_exact_clock_in_actual_apng_and_ugoira():
    from PIL import Image,ImageChops,ImageOps
    filename=os.environ.get("ASTERION_WP04_D24_READBACK_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case","Freeze the actual D24 original plate/mask and both signed E04 outputs")
    case=json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema")!="asterion.e04-d24-native-artwork-readback/2" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","D24 needs the independently authorized case with its original semantic mark witness")
    mark=case.get("leftEyeMark")
    if (not isinstance(mark,dict) or mark.get("role")!="left-eye-mark" or not mark.get("region") or not mark.get("evidenceWork")
            or not mark.get("originalPosePixelSamples") or not mark.get("maskResource")):
        raise OwnedFault("unacquired_acceptance_case","Freeze the independent semantic left-eye mark mask and native geometry correspondences")
    library=NativeLibrary(case["nativeLibrary"])
    with tempfile.TemporaryDirectory() as parent:
        root=Path(parent);plate=root/"original.png";mask_file=root/"authority.png";apng=root/"playback.apng";ugo=root/"playback.zip"
        for path,resource in ((plate,case["original"]), (mask_file,case["editableMask"])):
            with library.open(resource["package"],**resource["openOptions"]) as session:
                pinned_bytes_to_file(session,resource,path,case["maximumSourceBytes"])
        mark_mask=root/"independent-left-eye-mark.png"
        with library.open(mark["maskResource"]["package"],**mark["maskResource"]["openOptions"]) as session:
            pinned_bytes_to_file(session,mark["maskResource"],mark_mask,case["maximumSourceBytes"])
        with Image.open(mark_mask) as authored:
            assert authored.size==SIZE and authored.mode=="L"
            bins=authored.histogram()
            assert 0<bins[255]<SIZE[0]*SIZE[1] and bins[0]+bins[255]==SIZE[0]*SIZE[1]
            semantic_mask=authored.copy()
        semantic_samples=tuple(tuple(row) for row in mark["originalPosePixelSamples"])
        assert len(set(semantic_samples))==len(semantic_samples)
        assert all(len(p)==2 and all(type(v) is int for v in p) and 0<=p[0]<SIZE[0] and 0<=p[1]<SIZE[1]
                   and semantic_mask.getpixel(p)==255 for p in semantic_samples)
        expected,material_witnesses=qualified_source(library,case["apng"],apng,case["maximumEncodedBytes"],
            case["original"]["sha256"],case,semantic_samples=semantic_samples)
        assert (expected,material_witnesses)==qualified_source(library,case["ugoira"],ugo,case["maximumEncodedBytes"],
            case["original"]["sha256"],case,semantic_samples=semantic_samples)
        independent_apng_clock(apng)
        with Image.open(plate) as raw,Image.open(mask_file) as mask:
            assert raw.size==mask.size==SIZE and mask.mode=="L"
            assert mask.histogram()[0]+mask.histogram()[255]==SIZE[0]*SIZE[1]
            original=raw.convert("RGBA")
            authorized=mask.copy()
        protect=ImageOps.invert(authorized)
        assert ImageChops.multiply(authorized,semantic_mask).getbbox() is None
        # The independent semantic mask must describe actually visible
        # source paint and mark color, not an arbitrary transparent region.
        assert ImageChops.multiply(ImageOps.invert(original.getchannel("A")),semantic_mask).getbbox() is None
        anchor=tuple(mark["anchorPixel"])
        assert original.getpixel(anchor)==tuple(mark["anchorRgba"])
        assert semantic_mask.getpixel(anchor)==255
        neighbors=mark["contrastingNeighborPixels"]
        floor=mark["minimumLocalContrast"]
        assert neighbors and type(floor) is int and 0<floor<=255
        color=original.getpixel(anchor)
        for row in neighbors:
            point=tuple(row)
            assert len(point)==2 and 0<=point[0]<SIZE[0] and 0<=point[1]<SIZE[1]
            assert semantic_mask.getpixel(point)==0
            adjacent=original.getpixel(point)
            assert adjacent[3]==255 and max(abs(a-z) for a,z in zip(color[:3],adjacent[:3],strict=True))>=floor
        assert protect.getpixel((400,600))==255 and original.getpixel((400,600))==(28,44,72,255)
        names=[f"{i:08}.png" for i in range(PLAYBACK_COUNT)];proved_ribbon_material=False
        with zipfile.ZipFile(ugo) as archive,Image.open(apng) as animated:
            assert animated.size==SIZE and animated.n_frames==PLAYBACK_COUNT
            assert archive.namelist()==[*names,"animation.json"]
            timing=archive.getinfo("animation.json")
            assert 0<timing.file_size<=32768
            manifest=json.loads(archive.read(timing))
            assert manifest=={"frames":[{"file":name,"delay":50} for name in names]}
            for i,name in enumerate(names):
                info=archive.getinfo(name)
                assert 0<info.file_size<=case["maximumEncodedFrameBytes"]
                animated.seek(i)
                frame=animated.convert("RGBA")
                with archive.open(info) as entry,Image.open(entry) as image:
                    assert image.size==SIZE and image.n_frames==1
                    counterpart=image.convert("RGBA")
                assert all(layer.getbbox() is None for layer in ImageChops.difference(frame,counterpart).split())
                difference=ImageChops.difference(frame,original)
                assert all(ImageChops.multiply(layer,protect).getbbox() is None for layer in difference.split())
                row=expected[i]
                if row["newlyUncoveredPixels"]>0:
                    index=row["firstNewlyUncovered"]
                    x,y=index%SIZE[0],index//SIZE[0]
                    assert 0<=y<SIZE[1] and authorized.getpixel((x,y))==255
                else:
                    assert row["firstNewlyUncovered"] is None
                for point,region,occluder,witness in material_witnesses.get(i,[]):
                    assert authorized.getpixel(point)==255
                    if region==case["ribbonTip"]["region"] and occluder==case["hairTip"]["region"]:
                        expected_pixel=decoded_inferred_rgba(witness,original.getpixel(point))
                        assert frame.getpixel(point)==expected_pixel
                        assert counterpart.getpixel(point)==expected_pixel
                        proved_ribbon_material|=expected_pixel!=original.getpixel(point)
        assert proved_ribbon_material


def test_dynamic_source_observed_layers_in_actual_apng_and_ugoira():
    """Future independent readback of noncoincident source-observed motion.

    The independent case selects actual held-out rays before execution; it
    does not populate them from producer success flags or expected pixels.
    """
    from PIL import Image
    filename=os.environ.get("ASTERION_WP04_D24_OBSERVED_LAYER_CASE")
    if not filename:
        raise OwnedFault("unacquired_acceptance_case","Freeze actual original, native dynamic layer revisions and held-out ray coordinates")
    case=json.loads(Path(filename).read_text("utf-8"))
    if case.get("schema")!="asterion.e04-source-observed-layer-readback/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","Source-observed dynamic layer readback needs authorized independent enrollment")
    width,height=case["size"]
    count=case["frameCount"]
    delay=qtime(case["delay"])
    assert width>0 and height>0 and count>0 and delay>0
    witnesses=case["independentRays"]
    assert witnesses
    selected={}
    for witness in witnesses:
        frame=witness["frame"];point=tuple(witness["pixel"]);members=witness["orderedContributingRegions"]
        assert type(frame) is int and 0<=frame<count and len(point)==2
        assert all(type(v) is int and 0<=v<n for v,n in zip(point,(width,height),strict=True))
        assert len(members)>=2 and len(members)==len(set(members))
        assert (frame,point) not in selected
        selected[(frame,point)]=members
    library=NativeLibrary(case["nativeLibrary"])
    with tempfile.TemporaryDirectory() as parent:
        root=Path(parent);plate=root/"original.png";apng=root/"actual.apng";ugo=root/"actual.zip"
        pin=case["original"]
        with library.open(pin["package"],**pin["openOptions"]) as session:
            pinned_bytes_to_file(session,pin,plate,case["maximumSourceBytes"])
        with Image.open(plate) as raw:
            assert raw.size==(width,height)
            original=raw.convert("RGBA")
        independent={}
        for name,path in (("apng",apng),("ugoira",ugo)):
            constructed=case[name]
            with library.open(constructed["package"],**constructed["openOptions"]) as session:
                pinned_bytes_to_file(session,constructed,path,case["maximumEncodedBytes"])
                source=_value(session,constructed,"/payload/animationSourceState")
                motion=_value(session,constructed,"/payload/motionConstruction")
                observer=_value(session,constructed,"/payload/motionVerification")
                assert source["schema"]=="asterion.native-planar-animation-source/1" and source["motionBound"]
                assert source["sourceSha256"]==pin["sha256"] and source["frameCount"]==count
                assert tuple(reversed(source["extent"]))==(width,height) and qtime(source["delay"])==delay
                assert motion["artwork"]["sourceSha256"]==pin["sha256"]
                assert observer["complete"] and observer["coherent"] and motion["solved"]["converged"]
                knots=list(map(qtime,motion["sampled"]["times"]))
                assert knots==[i*delay for i in range(count+1)]
                assert len(motion["solved"]["frames"])==len(knots)
                independently_observe_planar_geometry(motion["artwork"],motion["solved"],knots,case)
                actual={}
                for (frame,point),members in selected.items():
                    result=independent_source_layer_rgba(motion,frame,point,original)
                    assert result is not None
                    expected,observed_members=result
                    assert observed_members==members
                    actual[(frame,point)]=expected
                independent[name]=actual
        assert independent["apng"]==independent["ugoira"]
        independent_apng_clock(apng,size=(width,height),frame_count=count,delay=delay)
        names=[f"{i:08}.png" for i in range(count)]
        with Image.open(apng) as animated,zipfile.ZipFile(ugo) as archive:
            assert animated.size==(width,height) and animated.n_frames==count
            assert archive.namelist()==[*names,"animation.json"]
            timing=archive.getinfo("animation.json")
            assert 0<timing.file_size<=case["maximumEncodedManifestBytes"]
            manifest=json.loads(archive.read(timing))
            assert len(manifest["frames"])==count
            for i,row in enumerate(manifest["frames"]):
                assert row["file"]==names[i] and Fraction(row["delay"],1000)==delay
            for i in sorted({frame for frame,_ in selected}):
                animated.seek(i)
                actual=animated.convert("RGBA")
                info=archive.getinfo(names[i])
                assert 0<info.file_size<=case["maximumEncodedFrameBytes"]
                with archive.open(info) as entry,Image.open(entry) as image:
                    assert image.size==(width,height) and image.n_frames==1
                    counterpart=image.convert("RGBA")
                for (frame,point),expected in independent["apng"].items():
                    if frame==i:
                        # Independent exact source-over arithmetic followed
                        # by conventional 8-bit encoding; not a producer claim.
                        assert actual.getpixel(point)==expected
                        assert counterpart.getpixel(point)==expected

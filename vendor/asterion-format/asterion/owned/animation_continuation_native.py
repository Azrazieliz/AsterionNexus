"""Native 2D animation with an authenticated global window clock."""
from __future__ import annotations

import math
from ..knowledge_providers import (A, At, Both, C, Call, Concat, Either, Filter, Fold, G, I, L, Len, List, Map, Merge, Program, Q, R, Range, Require, T, V, Z)
from .artwork_motion_native import artwork_plan
from .artwork_free_actions import PORT as FREE_ACTIONS
from .contracts import OwnedFault
from .production_native import native_invocation, native_result, scoped_request, bounded_artwork_original
from .visual_tiling_native import _request


def _material_digest(value):
    return isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value)


def _check_material_charts(charts,extent,*,cross_occluder=False):
    _,height,width=extent
    chart_fields={"chartId","region","originalOccluder","artworkSha256","sourceBounds","maximumCoordinateDistance",
        "maximumSourceGradient","independentCalibration"}
    if not isinstance(charts,list) or not 1<=len(charts)<=1024:
        raise OwnedFault("invalid_material_charts","Independently enrolled material chart population is absent or unbounded")
    seen=set()
    for chart in charts:
        if (not isinstance(chart,dict) or set(chart)!=chart_fields
                or any(not isinstance(chart[k],str) or not 0<len(chart[k].encode("utf-8"))<=256
                    for k in ("chartId","region"))
                or chart["chartId"] in seen or not _material_digest(chart["artworkSha256"])):
            raise OwnedFault("invalid_material_charts","Each chart needs a unique exact identity, original artwork and distinct region roles")
        scope=chart["originalOccluder"]
        admitted=(isinstance(scope,str) and 0<len(scope.encode("utf-8"))<=256 and scope!=chart["region"])
        if cross_occluder and isinstance(scope,list):
            admitted=(2<=len(scope)<=64 and all(isinstance(role,str) and 0<len(role.encode("utf-8"))<=256
                    and role!=chart["region"] for role in scope) and scope==sorted(set(scope)))
        if not admitted:
            raise OwnedFault("invalid_material_charts","A material chart needs distinct calibrated original occluder identities")
        seen.add(chart["chartId"])
        box=chart["sourceBounds"]
        if (not isinstance(box,list) or len(box)!=4 or any(type(v) not in (int,float) or not math.isfinite(v) for v in box)
                or not 0<=box[0]<=box[2]<=width-1 or not 0<=box[1]<=box[3]<=height-1 or box[:2]==box[2:]
                or type(chart["maximumCoordinateDistance"]) not in (int,float) or not 0<chart["maximumCoordinateDistance"]<=max(width,height)
                or type(chart["maximumSourceGradient"]) not in (int,float) or not math.isfinite(chart["maximumSourceGradient"])
                or chart["maximumSourceGradient"]<0):
            raise OwnedFault("invalid_material_charts","A valid original chart needs signed local spatial and gradient bounds")
        pin=chart["independentCalibration"]
        if (not isinstance(pin,dict) or set(pin)!={"evidenceRoot","revision","mediaSha256","partition"}
                or pin["partition"]!="protected-independent" or not _material_digest(pin["mediaSha256"])
                or pin["mediaSha256"]==chart["artworkSha256"]
                or any(not isinstance(pin[k],str) or not pin[k] or pin[k]=="self" for k in ("revision","evidenceRoot"))):
            raise OwnedFault("unacquired_material_charts","The spatial envelope must pin authorized independent original calibration")


def _check_isolated_backings(rows,extent,limit,subpixel=False):
    _,height,width=extent
    if not isinstance(rows,list) or not 1<=len(rows)<=1024 or type(limit) is not int or not 1<=limit<=1_048_576:
        raise OwnedFault("invalid_layer_backings","Isolated layer backing requires a bounded separately observed raster population")
    fields={"backingId","frontRegion","region","originalOccluder","artworkSha256",
        "sourceRect","channels","samples","independentCalibration"}
    if subpixel:
        fields.add("sampling")
    seen=set()
    total=0
    for row in rows:
        if (not isinstance(row,dict) or set(row)!=fields or not _material_digest(row["artworkSha256"])
                or any(not isinstance(row[k],str) or not 1<=len(row[k].encode("utf-8"))<=256
                    for k in ("backingId","frontRegion","region","originalOccluder"))
                or row["region"] in (row["frontRegion"],row["originalOccluder"]) or row["backingId"] in seen
                or type(row["channels"]) is not int or row["channels"] not in (3,4)):
            raise OwnedFault("invalid_layer_backings","Each isolated backing needs its own bound lower region and original occluder")
        seen.add(row["backingId"])
        rect=row["sourceRect"]
        if (not isinstance(rect,list) or len(rect)!=4 or any(type(v) is not int for v in rect)
                or rect[0]<0 or rect[1]<0 or rect[2]<=0 or rect[3]<=0
                or rect[0]+rect[2]>width or rect[1]+rect[3]>height):
            raise OwnedFault("invalid_layer_backings","An isolated backing must occupy an exact measured source raster rectangle")
        count=rect[2]*rect[3]*row["channels"]
        total+=count
        if (total>limit or not isinstance(row["samples"],list) or len(row["samples"])!=count
                or any(type(v) not in (int,float) or not math.isfinite(v) or not -1<=v<=1 for v in row["samples"])):
            raise OwnedFault("invalid_layer_backings","Isolated backing requires complete, bounded measured planar channel values")
        if subpixel:
            sampling=row["sampling"]
            if (not isinstance(sampling,dict) or set(sampling)!={"mode","maximumTapPremultipliedDifference"}
                    or sampling["mode"]!="bounded-premultiplied-bilinear/1"
                    or type(sampling["maximumTapPremultipliedDifference"]) not in (int,float)
                    or not 0<=sampling["maximumTapPremultipliedDifference"]<=2):
                raise OwnedFault("invalid_layer_backings","Subpixel backing needs a signed observed-footprint premultiplied contrast limit")
        pin=row["independentCalibration"]
        keys={"evidenceRoot","revision","mediaSha256","partition"}
        registration=pin.get("registrationCalibration") if isinstance(pin,dict) else None
        if registration is not None:
            keys.add("registrationCalibration")
            fields={"evidenceRoot","mediaSha256","revision"}
            if isinstance(registration,dict) and "sourceLattice" in registration:
                fields.add("sourceLattice")
                _check_source_lattice_registration(registration["sourceLattice"],rect)
            if (not isinstance(registration,dict) or set(registration)!=fields
                    or not _material_digest(registration["mediaSha256"])
                    or registration["mediaSha256"] in (pin.get("mediaSha256"),row["artworkSha256"])
                    or any(not isinstance(registration[k],str) or not registration[k] or registration[k]=="self"
                           for k in ("revision","evidenceRoot")) or registration["evidenceRoot"]==pin.get("evidenceRoot")):
                raise OwnedFault("unacquired_layer_backings","An admitted raw source needs independent exact registration evidence")
        if (not isinstance(pin,dict) or set(pin)!=keys
                or pin["partition"]!="protected-independent" or not _material_digest(pin["mediaSha256"])
                or pin["mediaSha256"]==row["artworkSha256"]
                or any(not isinstance(pin[k],str) or not pin[k] or pin[k]=="self" for k in ("revision","evidenceRoot"))):
            raise OwnedFault("unacquired_layer_backings","A separately observed layer cannot treat the animated composite as its direct evidence")


def _check_source_lattice_registration(lattice,rect):
    fields={"matrix","offset","captureBounds","maximumResamplingError"}
    projective=isinstance(lattice,dict) and "denominator" in lattice
    if projective:
        fields.add("denominator")
    if (not isinstance(lattice,dict) or set(lattice)!=fields
            or type(lattice["maximumResamplingError"]) is not int or lattice["maximumResamplingError"]!=0):
        raise OwnedFault("invalid_layer_backings","Exact registration cannot relabel uncertain resampling as an observed original")
    matrix,offset,crop=(lattice[key] for key in ("matrix","offset","captureBounds"))
    integral=lambda row,n:isinstance(row,list) and len(row)==n and all(type(v) is int and -(2**31)<=v<2**31 for v in row)
    denominator=lattice.get("denominator",[0,0,1])
    if (not isinstance(matrix,list) or len(matrix)!=2 or not all(integral(row,2) for row in matrix)
            or not integral(offset,2) or not integral(crop,4) or min(crop)<0 or min(crop[2:])==0
            or not integral(denominator,3) or projective and not any(denominator[:2])):
        raise OwnedFault("invalid_layer_backings","Exact original registration needs bounded integral calibration coefficients")
    (a,b),(c,d)=matrix
    u,v=offset
    f,g,e=denominator
    if a*(d*e-v*g)-b*(c*e-v*f)+u*(c*g-d*f)==0:
        raise OwnedFault("invalid_layer_backings","Exact original registration must preserve distinct measured texels")
    x,y,w,h=rect
    for px,py in ((x,y),(x+w-1,y),(x,y+h-1),(x+w-1,y+h-1)):
        divisor=f*px+g*py+e
        if divisor<=0:
            raise OwnedFault("invalid_layer_backings","Original capture cannot register across a projective pole")
        for i in range(2):
            position,unmeasured=divmod(matrix[i][0]*px+matrix[i][1]*py+offset[i],divisor)
            if unmeasured or not crop[i]<=position<crop[i]+crop[i+2]:
                raise OwnedFault("invalid_layer_backings","A registered corner leaves the actually measured capture lattice")


def _check_registered_backing_consensus(material):
    agreement=material["registeredBackingConsensus"]
    fields={"schema","minimumViews","maximumViews","maximumPremultipliedDisagreement"}
    if (not isinstance(agreement,dict) or set(agreement)!=fields
            or agreement["schema"]!="asterion.native-registered-backing-consensus/1"
            or any(type(agreement[k]) is not int for k in ("minimumViews","maximumViews"))
            or not 2<=agreement["minimumViews"]<=agreement["maximumViews"]<=8
            or type(agreement["maximumPremultipliedDisagreement"]) not in (int,float)
            or not 0<agreement["maximumPremultipliedDisagreement"]<=0.25):
        raise OwnedFault("invalid_layer_backing_consensus",
            "Registered original layer views need a signed bounded premultiplied agreement and distinct-view population")
    pins=[row["independentCalibration"] for row in material["isolatedBackings"]]
    if (len(pins)<agreement["minimumViews"] or any(len({pin[key] for pin in pins})!=len(pins)
            for key in ("evidenceRoot","mediaSha256"))):
        raise OwnedFault("invalid_layer_backing_consensus",
            "Each declared consensus tile must be its own independently registered original view, not a crop alias")


def _check_held_out_rays(rows,extent,maximum_frames,maximum_layers):
    _,height,width=extent
    if not isinstance(rows,list) or not 1<=len(rows)<=4096:
        raise OwnedFault("invalid_held_out_artwork_rays","Bounded, independently measured solved-artwork ray population required")
    fields={"id","artworkSha256","totalFrames","frameDelay","frame","pixel","layers","requireVerifiedStack",
        "independentCalibration"}
    seen=set()
    for row in rows:
        if (not isinstance(row,dict) or set(row)!=fields or not isinstance(row["id"],str)
                or not 0<len(row["id"].encode("utf-8"))<=256 or row["id"] in seen or not _material_digest(row["artworkSha256"])
                or type(row["totalFrames"]) is not int or not 1<=row["totalFrames"]<=maximum_frames
                or type(row["frame"]) is not int or not 0<=row["frame"]<row["totalFrames"]
                or type(row["requireVerifiedStack"]) is not bool):
            raise OwnedFault("invalid_held_out_artwork_rays","Each held-out ray needs exact original source, sequence and frame identity")
        seen.add(row["id"])
        clock=row["frameDelay"]
        pixel=row["pixel"]
        if (not isinstance(clock,dict) or set(clock)!={"numerator","denominator"}
                or any(type(v) is not int for v in clock.values()) or not 0<clock["numerator"]<2**63
                or not 0<clock["denominator"]<2**64 or math.gcd(clock["numerator"],clock["denominator"])!=1
                or not isinstance(pixel,list) or len(pixel)!=2 or any(type(v) is not int for v in pixel)
                or not 0<=pixel[0]<width or not 0<=pixel[1]<height):
            raise OwnedFault("invalid_held_out_artwork_rays","Held-out geometry observations cannot guess playback clock or output incidence")
        layers=row["layers"]
        if (not isinstance(layers,list) or not 1<=len(layers)<=maximum_layers+1
                or row["requireVerifiedStack"] and len(layers)<2):
            raise OwnedFault("invalid_held_out_artwork_rays","Held-out rays require a nonempty ordered complete layer roster")
        prior=-1
        for layer in layers:
            if (not isinstance(layer,dict) or set(layer)!={"layer","region","materialCoordinate","maximumSourceCoordinateError","opacityInterval"}
                    or not isinstance(layer["region"],str) or not 0<len(layer["region"].encode("utf-8"))<=256
                    or type(layer["layer"]) is not int or not prior<layer["layer"]<2**64):
                raise OwnedFault("invalid_held_out_artwork_rays","Distinct physical layer observations must be ordered far to near")
            prior=layer["layer"]
            material=layer["materialCoordinate"]
            opacity=layer["opacityInterval"]
            error=layer["maximumSourceCoordinateError"]
            if (not isinstance(material,list) or len(material)!=2 or any(type(v) not in (int,float) or not math.isfinite(v) for v in material)
                    or not 0<=material[0]<=width-1 or not 0<=material[1]<=height-1
                    or not isinstance(opacity,list) or len(opacity)!=2 or any(type(v) not in (int,float) for v in opacity)
                    or not 0<=opacity[0]<=opacity[1]<=1 or type(error) not in (int,float) or not 0<=error<=max(width,height)):
                raise OwnedFault("invalid_held_out_artwork_rays","Material coordinate and opacity need actual independently bounded observations")
        pin=row["independentCalibration"]
        if (not isinstance(pin,dict) or set(pin)!={"evidenceRoot","revision","mediaSha256","partition"}
                or pin["partition"]!="protected-independent" or not _material_digest(pin["mediaSha256"])
                or pin["mediaSha256"]==row["artworkSha256"]
                or any(not isinstance(pin[k],str) or not pin[k] or pin[k]=="self" for k in ("revision","evidenceRoot"))):
            raise OwnedFault("unacquired_held_out_artwork_rays","Held-out geometry is not the animated source itself")


def _discover_registered_material(value, actual, authorized, budget, registrations):
    """Populate an E04 method from the exact records it is permitted to use.

    Selection admits registered observations, not arbitrary candidate images.
    The immutable normalized result is still subject to the same chart, stack
    and held-out verification as explicitly supplied evidence.
    """
    if not isinstance(value,dict) or "registeredMaterialRoster" not in value:
        return value
    charge=(lambda n:budget.charge(work=n)) if budget is not None else (lambda n:None)
    charge(1)
    limits=value["registeredMaterialRoster"]
    material=value.get("revealedMaterialContinuity")
    version=limits.get("schema") if isinstance(limits,dict) else None
    inferred=version=="asterion.native-registered-material-roster/3"
    raw=inferred or version=="asterion.native-registered-material-roster/2"
    fields={"schema","maximumEvidenceRoots","maximumCalibrationRows"}
    if raw:
        fields|={"maximumOriginalBytes","maximumCapturePixels"}
    atlas=limits.get("inferredAtlas") if isinstance(limits,dict) and inferred else None
    probe_pixels=limits.get("retainPaintProvenancePixels") if isinstance(limits,dict) and inferred else None
    if inferred:
        fields.add("maximumInferredViewSamples")
        if probe_pixels is not None:
            fields.add("retainPaintProvenancePixels")
            if (not isinstance(probe_pixels,list) or not 1<=len(probe_pixels)<=128
                    or any(type(v) is not int or v<0 for v in probe_pixels) or probe_pixels!=sorted(set(probe_pixels))):
                raise OwnedFault("invalid_registered_material_roster","Retained paint inspection needs bounded original pixel locators")
        if atlas is not None:
            from .animation_material_atlas import validate_atlas_policy
            fields.add("inferredAtlas")
            validate_atlas_policy(atlas)
    if (not isinstance(limits,dict) or set(limits)!=fields
            or version not in ("asterion.native-registered-material-roster/1","asterion.native-registered-material-roster/2",
                               "asterion.native-registered-material-roster/3")
            or inferred and (type(limits["maximumInferredViewSamples"]) is not int
                             or not 1<=limits["maximumInferredViewSamples"]<=1_048_576)
            or raw and (budget is None or registrations is None
                or type(limits["maximumOriginalBytes"]) is not int or not 33<=limits["maximumOriginalBytes"]<=32<<20
                or type(limits["maximumCapturePixels"]) is not int or not 4<=limits["maximumCapturePixels"]<=1_048_576)
            or type(limits["maximumEvidenceRoots"]) is not int or not 1<=limits["maximumEvidenceRoots"]<=4096
            or type(limits["maximumCalibrationRows"]) is not int or not 1<=limits["maximumCalibrationRows"]<=2048
            or not isinstance(material,dict)
            or material.get("schema")!="asterion.native-revealed-material-continuity-policy/11"
            or material.get("coordinateCharts")!=[] or material.get("isolatedBackings")!=[]):
        raise OwnedFault("invalid_registered_material_roster",
            "Discovery needs the signed mixed-source E04 policy and cannot replace explicitly named observations")
    if (not isinstance(actual,dict) or not isinstance(authorized,(list,tuple,set,frozenset))
            or len(authorized)>limits["maximumEvidenceRoots"]
            or any(not isinstance(root,str) or not root or root not in actual for root in authorized)
            or len(set(authorized))!=len(authorized)):
        raise OwnedFault("unacquired_registered_material_roster",
            "Discovery requires a bounded nonduplicated roster of already authorized and admitted evidence")
    # These are protected independent evaluation records, not construction
    # candidates. Exclude both their root and alternate roots of identical media
    # before examining any original for a usable calibration.
    reserved=material.get("heldOutRayTraces")
    if not isinstance(reserved,list) or len(reserved)>4096:
        raise OwnedFault("invalid_registered_material_roster","Discovery requires the existing protected evaluation roster")
    charge(len(authorized)*max(1,len(authorized).bit_length())+len(reserved))
    pins=[]
    for row in reserved:
        charge(1)
        pin=row.get("independentCalibration") if isinstance(row,dict) else None
        if not isinstance(pin,dict) or not isinstance(pin.get("evidenceRoot"),str) or not _material_digest(pin.get("mediaSha256")):
            raise OwnedFault("invalid_registered_material_roster","Protected evaluation evidence is not pinned")
        pins.append(pin)
    learned=value.get("learnedLayerCompletion")
    if isinstance(learned,dict):
        pin=learned.get("independentCalibration")
        if isinstance(pin,dict) and isinstance(pin.get("evidenceRoot"),str) and _material_digest(pin.get("mediaSha256")):
            pins.append(pin)
    reserved_roots={pin["evidenceRoot"] for pin in pins}
    reserved_media={pin["mediaSha256"] for pin in pins}

    sample_limit=material.get("maximumIsolatedBackingSamples")
    if type(sample_limit) is not int or not 1<=sample_limit<=1_048_576:
        raise OwnedFault("invalid_registered_material_roster","Discovery needs an admitted complete original sample budget")
    selected={"coordinateCharts":{},"isolatedBackings":{}}
    total=sample_work=0
    inferred_tiles={}
    if inferred:
        from .animation_material_registration_native import calibrated_paint_pins, infer_material_paint
        inference_work=0
        evaluation_pins=tuple(pins)
        available=[]
        for root in sorted(authorized):
            charge(1)
            rec=actual[root]
            native=rec.get("native") if isinstance(rec,dict) else None
            if (not isinstance(native,dict) or "inferredMaterialViewCalibration" not in native
                    or root in reserved_roots or (_material_digest(rec.get("sha256")) and rec["sha256"] in reserved_media)):
                continue
            total+=1
            if total>limits["maximumCalibrationRows"]:
                raise OwnedFault("invalid_registered_material_roster","Inferred view calibration exceeds its complete roster bound")
            admission=calibrated_paint_pins(rec,actual,authorized,evaluation_pins)
            independent=admission[3]["heldOut"]
            reserved_roots.add(independent["evidenceRoot"])
            reserved_media.add(independent["mediaSha256"])
            available.append(admission)
        for admission in available:
            if any(pin["evidenceRoot"] in reserved_roots or pin["mediaSha256"] in reserved_media
                   for role,pin in admission[3].items() if role!="heldOut"):
                raise OwnedFault("invalid_registered_material_roster","Held-out color is also used as another chart's construction evidence")
            name=admission[0]["chartId"]
            if name in inferred_tiles:
                raise OwnedFault("ambiguous_registered_material_roster","Inferred material chart identity collides")
            tile=infer_material_paint(admission,maximum_bytes=limits["maximumOriginalBytes"],
                maximum_pixels=limits["maximumCapturePixels"],
                maximum_samples=limits["maximumInferredViewSamples"]-inference_work,budget=budget)
            inferred_tiles[name]=tile
            registrations[("inferred",name)]=tile
            inference_work+=len(tile["values"])+len(tile["support"])
    for root in sorted(authorized):
        charge(1)
        record=actual[root]
        if root in reserved_roots or not isinstance(record,dict):
            continue
        media=record.get("sha256")
        if not _material_digest(media) or media in reserved_media:
            continue
        source=record.get("source")
        native=record.get("native")
        if not isinstance(native,dict) or not isinstance(source,dict):
            continue
        revision=source.get("revision")
        for key, field, schema, roster, id_key in (
                ("coordinateCharts","revealedMaterialChartCalibration","asterion.native-material-chart-calibration/1","charts","chartId"),
                ("isolatedBackings","isolatedMaterialBackingCalibration","asterion.native-isolated-material-backing-calibration/1","backings","backingId")):
            measurement=native.get(field)
            if (not isinstance(measurement,dict) or measurement.get("schema")!=schema
                    or measurement.get("partition")!="protected-independent" or measurement.get("derivative")!="E04"):
                continue
            if key=="isolatedBackings" and measurement.get("observationKind")!="direct-isolated-layer-original":
                continue
            rows=measurement.get(roster)
            if (not isinstance(rows,list) or total+len(rows)>limits["maximumCalibrationRows"]
                    or not isinstance(revision,str) or not revision or revision=="self"):
                raise OwnedFault("invalid_registered_material_roster",
                    "An admitted calibration record is malformed or exceeds the complete roster bound",root=root)
            total+=len(rows)
            pin={"evidenceRoot":root,"revision":revision,"mediaSha256":media,"partition":"protected-independent"}
            for row in rows:
                charge(1)
                if (not isinstance(row,dict) or "independentCalibration" in row
                        or not isinstance(row.get(id_key),str) or not row[id_key]
                        or not _material_digest(row.get("artworkSha256"))):
                    raise OwnedFault("invalid_registered_material_roster",
                        "An original calibration does not identify any exact target chart",root=root)
                if key=="coordinateCharts" and measurement.get("spatialEnvelopeKind")!=(
                        "certified-cross-occluder-same-chart-linf" if isinstance(row.get("originalOccluder"),list)
                        else "certified-same-chart-linf"):
                    continue
                if key=="isolatedBackings":
                    samples=row.get("samples")
                    if not isinstance(samples,list) or sample_work+len(samples)>sample_limit:
                        raise OwnedFault("invalid_registered_material_roster",
                            "The complete examined original backing sample population exceeds its budget",root=root)
                    charge(len(samples))
                    sample_work+=len(samples)
                found=selected[key].get(row[id_key])
                candidate={**row,"independentCalibration":pin}
                if found is not None:
                    # Identical local aliases of the same original are not
                    # additional observations. Two distinct claims with one
                    # ID cannot be chosen by enumeration order.
                    old_pin=found["independentCalibration"]
                    if (old_pin["mediaSha256"]!=media or old_pin["revision"]!=revision
                            or {k:v for k,v in found.items() if k!="independentCalibration"}!=row):
                        raise OwnedFault("ambiguous_registered_material_roster",
                            "Independent originals use the same material calibration identity",calibration=row[id_key])
                    continue
                selected[key][row[id_key]]=candidate
        if raw and isinstance(native.get("isolatedMaterialLatticeCalibration"),dict):
            witness=native["isolatedMaterialLatticeCalibration"]
            candidate_pin=witness.get("captureOriginal")
            if isinstance(candidate_pin,dict) and (isinstance(candidate_pin.get("evidenceRoot"),str)
                    and candidate_pin["evidenceRoot"] in reserved_roots or isinstance(candidate_pin.get("mediaSha256"),str)
                    and candidate_pin["mediaSha256"] in reserved_media):
                continue
            total+=1
            if total>limits["maximumCalibrationRows"]:
                raise OwnedFault("invalid_registered_material_roster","Raw registration exceeds the complete roster bound")
            from .animation_material_registration_native import enroll_lattice_backing
            backing=enroll_lattice_backing(record,actual,authorized,maximum_bytes=limits["maximumOriginalBytes"],
                maximum_pixels=limits["maximumCapturePixels"],maximum_samples=sample_limit-sample_work,budget=budget)
            identity=backing["backingId"]
            if not isinstance(identity,str) or not identity or identity in selected["isolatedBackings"]:
                budget.release(len(backing["samples"])*40)
                raise OwnedFault("ambiguous_registered_material_roster","Original backing identity collides with another capture")
            registrations[identity]=backing
            selected["isolatedBackings"][identity]=backing
            sample_work+=len(backing["samples"])
    result={k:v for k,v in value.items() if k!="registeredMaterialRoster"}
    result["revealedMaterialContinuity"]={**material,**{key:[rows[id] for id in sorted(rows)] for key,rows in selected.items()}}
    if inferred_tiles:
        tiles=[inferred_tiles[id] for id in sorted(inferred_tiles)]
        if atlas is not None:
            from .animation_material_atlas import assemble_inferred_atlas
            tiles=assemble_inferred_atlas(tiles,atlas,budget)
            retained_ids={tile["chartId"] for tile in tiles}
            released=sum(registered_paint_occupancy(registrations.pop(("inferred",name)))
                         for name in inferred_tiles if name not in retained_ids)
            inferred_tiles.clear()
            budget.release(released)
            for tile in tiles:
                registrations[("inferred",tile["chartId"])]=tile
        result["registeredInferredPaint"]={"schema":"asterion.native-registered-inferred-paint/1","tiles":tiles}
        if probe_pixels is not None:
            result["registeredInferredPaint"]["retainProvenancePixels"]=probe_pixels
        distinct={pin["evidenceRoot"]:pin for tile in tiles for pin in tile["pins"].values()}
        result["revealedMaterialContinuity"]["inferredMaterialViewPins"]=[distinct[p] for p in sorted(distinct)]
    return result


def pin_material_charts(policy,actual,authorized, *, registrations=None):
    # The policy was structurally checked with the actual artwork extent.
    for chart in policy.get("revealedMaterialContinuity",{}).get("coordinateCharts",()):
        pin=chart["independentCalibration"]
        root=pin["evidenceRoot"]
        record=actual.get(root)
        source=None if not isinstance(record,dict) else record.get("source")
        native=None if not isinstance(record,dict) else record.get("native")
        measurements=native.get("revealedMaterialChartCalibration") if isinstance(native,dict) else None
        row={key:value for key,value in chart.items() if key!="independentCalibration"}
        if (root not in authorized or not isinstance(source,dict) or not isinstance(measurements,dict)
                or record["sha256"]!=pin["mediaSha256"] or source.get("revision")!=pin["revision"]
                or measurements.get("schema")!="asterion.native-material-chart-calibration/1"
                or measurements.get("partition")!="protected-independent" or measurements.get("derivative")!="E04"
                or measurements.get("spatialEnvelopeKind")!=("certified-cross-occluder-same-chart-linf"
                    if isinstance(chart["originalOccluder"],list) else "certified-same-chart-linf")
                or not isinstance(measurements.get("charts"),list) or row not in measurements["charts"]):
            raise OwnedFault("unacquired_material_charts","No authorized independent original certifies this exact material chart",
                chart=chart["chartId"])


    for backing in policy.get("revealedMaterialContinuity",{}).get("isolatedBackings",()):
        pin=backing["independentCalibration"]
        root=pin["evidenceRoot"]
        record=actual.get(root)
        source=None if not isinstance(record,dict) else record.get("source")
        if "registrationCalibration" in pin:
            calibration=pin["registrationCalibration"]
            calibration_record=actual.get(calibration["evidenceRoot"])
            calibration_source=calibration_record.get("source") if isinstance(calibration_record,dict) else None
            if (root not in authorized or calibration["evidenceRoot"] not in authorized
                    or not isinstance(source,dict) or record.get("sha256")!=pin["mediaSha256"]
                    or source.get("revision")!=pin["revision"] or not isinstance(calibration_source,dict)
                    or calibration_record.get("sha256")!=calibration["mediaSha256"]
                    or calibration_source.get("revision")!=calibration["revision"] or registrations is None
                    or registrations.get(backing["backingId"])!=backing):
                raise OwnedFault("unacquired_layer_backings","Raw tile is not the measured registration produced for this construction")
            continue
        native=None if not isinstance(record,dict) else record.get("native")
        samples=native.get("isolatedMaterialBackingCalibration") if isinstance(native,dict) else None
        row={key:value for key,value in backing.items() if key!="independentCalibration"}
        if (root not in authorized or not isinstance(source,dict) or not isinstance(samples,dict)
                or record["sha256"]!=pin["mediaSha256"] or source.get("revision")!=pin["revision"]
                or samples.get("schema")!="asterion.native-isolated-material-backing-calibration/1"
                or samples.get("partition")!="protected-independent" or samples.get("derivative")!="E04"
                or samples.get("observationKind")!="direct-isolated-layer-original"
                or not isinstance(samples.get("backings"),list) or row not in samples["backings"]):
            raise OwnedFault("unacquired_layer_backings","No authorized independently observed layer supplies this exact lower backing",
                backing=backing["backingId"])


    material=policy.get("revealedMaterialContinuity",{})
    inferred=policy.get("registeredInferredPaint")
    for row in inferred.get("tiles",()) if inferred is not None else ():
        if registrations is None or registrations.get(("inferred",row["chartId"]))!=row:
            raise OwnedFault("unacquired_layer_backings","Inferred paint must come from this construction's original readback")
        for pin in row["pins"].values():
            root=pin["evidenceRoot"]
            record=actual.get(root)
            if (root not in authorized or not isinstance(record,dict) or record.get("sha256")!=pin["mediaSha256"]
                    or record.get("source",{}).get("revision")!=pin["revision"]):
                raise OwnedFault("unacquired_layer_backings","Inferred paint source or holdout changed before construction")
    used_calibrations=[row["independentCalibration"] for key in ("isolatedBackings","coordinateCharts") for row in material.get(key,())]
    if "learnedLayerCompletion" in policy:
        used_calibrations.append(policy["learnedLayerCompletion"]["independentCalibration"])
    used_calibrations.extend([pin["registrationCalibration"] for pin in used_calibrations if "registrationCalibration" in pin])
    used_calibrations.extend(material.get("inferredMaterialViewPins",()))
    roots={pin["evidenceRoot"] for pin in used_calibrations}
    media={pin["mediaSha256"] for pin in used_calibrations}
    for ray in material.get("heldOutRayTraces",()):
        pin=ray["independentCalibration"]
        root=pin["evidenceRoot"]
        record=actual.get(root)
        source=None if not isinstance(record,dict) else record.get("source")
        native=None if not isinstance(record,dict) else record.get("native")
        capture=native.get("heldOutSolvedArtworkRayCalibration") if isinstance(native,dict) else None
        row={key:value for key,value in ray.items() if key!="independentCalibration"}
        if (root not in authorized or root in roots or pin["mediaSha256"] in media
                or not isinstance(source,dict) or not isinstance(capture,dict) or record["sha256"]!=pin["mediaSha256"]
                or source.get("revision")!=pin["revision"] or capture.get("schema")!="asterion.native-held-out-solved-artwork-ray/1"
                or capture.get("partition")!="protected-independent" or capture.get("derivative")!="E04"
                or capture.get("observationKind")!="direct-registered-layer-ray"
                or not isinstance(capture.get("rays"),list) or row not in capture["rays"]):
            raise OwnedFault("unacquired_held_out_artwork_rays","Ray calibration must reopen an authorized registered original independent of render inputs",
                ray=ray["id"])


def pin_learned_layers(policy,actual,authorized):
    layer=policy.get("learnedLayerCompletion")
    if layer is None:
        return
    pin=layer["independentCalibration"]
    root=pin["evidenceRoot"]; record=actual.get(root)
    source=record.get("source") if isinstance(record,dict) else None
    native=record.get("native") if isinstance(record,dict) else None
    check=native.get("planarLayerCompletionCalibration") if isinstance(native,dict) else None
    if (root not in authorized or not isinstance(source,dict) or not isinstance(check,dict)
            or record.get("sha256")!=pin["mediaSha256"] or source.get("revision")!=pin["revision"]
            or check.get("schema")!="asterion.native-planar-layer-completion-calibration/1"
            or check.get("derivative")!="E04" or check.get("partition")!="protected-independent"
            or check.get("method")!=("owned-reference-conditioned-rest-material-anchor"
                if layer["schema"].endswith("/2") else "owned-reference-conditioned-temporal-rest-material"
                if layer["schema"].endswith("/3") else "owned-reference-conditioned-per-region-flow")
            or check.get("contract")!={k:v for k,v in layer.items() if k!="independentCalibration"}):
        raise OwnedFault("unacquired_planar_layer_completion","No authorized independent original calibrates the exact enrolled learned layer mode")



def pin_temporal_material_change(policy):
    layer=policy.get("learnedLayerCompletion",{})
    if not layer.get("schema","").endswith("/3"):
        return
    change=layer["independentVisibleChange"]
    flow=next((v for v in policy.get("heldOutTemporalFlow",()) if v["id"]==change["witness"]),None)
    rows={} if flow is None else {v["id"]:v for v in flow.get("reappearingPaint",())}
    early,late=rows.get(change["earlier"]),rows.get(change["later"])
    if (flow is None or "resource" not in flow["original"] or early is None or late is None
            or early["frame"]>=late["frame"] or early["region"]!=change["materialRegion"]
            or late["region"]!=change["materialRegion"]
            or change["minimumColorChange"]<=sum(v["maximumVisibleRgbaError"] for v in (early,late))):
        raise OwnedFault("unacquired_planar_layer_completion",
            "Independent raw visible intervals must establish a color change outside both registered measurement tolerances")


def animation_window_policy(value, extent, factor, *, actual=None, authorized=(), budget=None, registrations=None):
    if isinstance(value,dict) and "registeredInferredPaint" in value:
        raise OwnedFault("invalid_registered_material_roster","Inferred paint is derived from actual original views, not supplied as profile constants")
    state={} if registrations is None else registrations
    start=set(state)
    try:
        return _validated_window_policy(_discover_registered_material(value,actual,authorized,budget,registrations),extent,factor)
    except BaseException:
        for key in state.keys()-start:
            budget.release(registered_paint_occupancy(state.pop(key)))
        raise


def registered_paint_occupancy(row):
    return 40*(len(row["samples"]) if "samples" in row else
        len(row["values"])+len(row["support"])+len(row.get("membership",())))


def _validated_window_policy(value,extent,factor):
    sizes = ("maximumFrames","overlapFrames","maximumEncodedFrameBytes")
    errors = ("maximumOverlapRms","maximumOverlapAbsolute")
    transitions=("maximumOverlapTransitionRms","maximumOverlapTransitionAbsolute")
    join=("maximumCommittedJoinRateChangeRmsPerSecond","maximumCommittedJoinRateChangeAbsolutePerSecond")
    sequence=("maximumCommittedSequenceRateChangeRmsPerSecond","maximumCommittedSequenceRateChangeAbsolutePerSecond")
    required=set(sizes+errors)
    optional=set(transitions+join+sequence+("committedFeatureTracking","revealedMaterialContinuity","learnedLayerCompletion",
                                             "registeredInferredPaint","sourceChartFallback","heldOutTemporalFlow"))
    if (not isinstance(value,dict) or not required<=set(value) or not set(value)<=(required|optional)
            or any(bool(set(group)&set(value)) and not set(group)<=set(value) for group in (transitions,join,sequence))
            or any(type(value[k]) is not int or value[k]<=0 for k in sizes)):
        raise OwnedFault("invalid_resource_profile","Long planar animation needs actual window, overlap and output limits")
    if (value["maximumFrames"]<extent[0] or value["maximumFrames"]>=2**32-1
            or not 0<value["overlapFrames"]<extent[0] or any(n%factor for n in (extent[0],value["overlapFrames"]))):
        raise OwnedFault("invalid_resource_profile","The temporal overlap must coincide with the owned codec's latent clock")
    if any(type(value[k]) not in (int,float) or not math.isfinite(value[k]) or not 0<=value[k]<=2 for k in errors):
        raise OwnedFault("invalid_resource_profile","Actual frame overlap error needs calibrated signed-unit bounds")
    if transitions[0] in value and (value["overlapFrames"]<2 or
            any(type(value[k]) not in (int,float) or not math.isfinite(value[k]) or not 0<=value[k]<=4 for k in transitions)):
        raise OwnedFault("invalid_resource_profile","Actual adjacent shared frames need both calibrated motion consistency bounds")
    if join[0] in value and (value["overlapFrames"]<2 or
            any(type(value[k]) not in (int,float) or not math.isfinite(value[k]) or value[k]<=0 for k in join)):
        raise OwnedFault("invalid_resource_profile","A committed animation join needs two shared frames and both calibrated per-second rate-change bounds")
    if sequence[0] in value and (value["overlapFrames"]<2 or
            any(type(value[k]) not in (int,float) or not math.isfinite(value[k]) or value[k]<=0 for k in sequence)):
        raise OwnedFault("invalid_resource_profile","Every committed raster transition needs two real retained samples and calibrated per-second bounds")
    out=dict(value)
    if "sourceChartFallback" in out:
        chart=out["sourceChartFallback"]
        chart_fields={"schema","radiusPx","maximumPremultipliedDisagreement","maximumCandidatesPerFrame"}
        if isinstance(chart,dict) and "pattern" in chart:
            chart_fields.add("pattern")
            pattern=chart["pattern"]
            if (not isinstance(pattern,dict) or set(pattern)!={"schema","patchRadiusPx","maximumDonorSearchSites",
                    "minimumPremultipliedTextureContrast","maximumPremultipliedPatchResidual"}
                    or pattern["schema"]!="asterion.native-registered-source-pattern-policy/1"
                    or type(pattern["patchRadiusPx"]) is not int or not 1<=pattern["patchRadiusPx"]<=4
                    or type(pattern["maximumDonorSearchSites"]) is not int or not 16<=pattern["maximumDonorSearchSites"]<=1089
                    or any(type(pattern[k]) not in (int,float) or not 0<pattern[k]<=0.25 for k in (
                        "minimumPremultipliedTextureContrast","maximumPremultipliedPatchResidual"))):
                raise OwnedFault("invalid_planar_layer_completion","Patterned paint needs measured same-chart donor and independent residual limits")
        if (not isinstance(chart,dict) or set(chart)!=chart_fields
                or chart["schema"]!="asterion.native-planar-source-chart-candidate-policy/1"
                or type(chart["radiusPx"]) is not int or not 1<=chart["radiusPx"]<=16
                or type(chart["maximumPremultipliedDisagreement"]) not in (int,float)
                or not 0<chart["maximumPremultipliedDisagreement"]<=2
                or type(chart["maximumCandidatesPerFrame"]) is not int or not 1<=chart["maximumCandidatesPerFrame"]<=65536
                or not isinstance(out.get("revealedMaterialContinuity"),dict)
                or out["revealedMaterialContinuity"].get("schema")!="asterion.native-revealed-material-continuity-policy/11"):
            raise OwnedFault("invalid_planar_layer_completion",
                "Native same-chart fallback needs bounded local paint authority within the verified layer compositor")
    if "revealedMaterialContinuity" in out:
        material=out["revealedMaterialContinuity"]
        common={"schema","maximumAtlasSamples","maximumWindowSamples","maximumAppearanceDifference"}
        composite=common|{"minimumEffectiveOpacity","maximumSourceUncertainty","maximumPigmentLawsPerSample"}
        linear=composite|{"maximumLinearOutputError","maximumLinearSearchNodes"}
        alpha=linear|{"maximumAlphaSearchNodes"}
        local=alpha|{"coordinateCharts","maximumNeighbourCandidates"}
        backing=local|{"isolatedBackings","maximumIsolatedBackingSamples"}
        stacks=backing|{"maximumBackedLayersPerRay","maximumBackedRayCellsPerWindow"}
        schemas={"asterion.native-revealed-material-continuity-policy/1":common,
            "asterion.native-revealed-material-continuity-policy/2":composite,
            "asterion.native-revealed-material-continuity-policy/3":linear,
            "asterion.native-revealed-material-continuity-policy/4":alpha,
            "asterion.native-revealed-material-continuity-policy/5":local,
            "asterion.native-revealed-material-continuity-policy/6":backing,
            "asterion.native-revealed-material-continuity-policy/7":backing,
            "asterion.native-revealed-material-continuity-policy/8":stacks,
            "asterion.native-revealed-material-continuity-policy/9":stacks|{"heldOutRayTraces"},
            "asterion.native-revealed-material-continuity-policy/10":stacks|{"heldOutRayTraces"},
            "asterion.native-revealed-material-continuity-policy/11":stacks|{"heldOutRayTraces"}}
        registered=isinstance(material,dict) and "registeredBackingConsensus" in material
        inferred=out.get("registeredInferredPaint")
        if inferred is not None:
            rows=inferred.get("tiles")
            if (inferred.get("schema")!="asterion.native-registered-inferred-paint/1" or not isinstance(rows,list)
                    or not 1<=len(rows)<=1024 or any(row["sourceRect"][0]+row["sourceRect"][2]>extent[2]
                        or row["sourceRect"][1]+row["sourceRect"][3]>extent[1] for row in rows)
                    or any(i>=extent[2]*extent[1] for i in inferred.get("retainProvenancePixels",()))):
                raise OwnedFault("invalid_registered_material_roster","Inferred paint does not fit the active original artwork lattice")
            schemas["asterion.native-revealed-material-continuity-policy/11"]|={"inferredMaterialViewPins"}
        if registered:
            schemas["asterion.native-revealed-material-continuity-policy/11"]|={"registeredBackingConsensus"}
        if (not isinstance(material,dict) or not isinstance(material.get("schema"),str)
                or set(material)!=schemas.get(material["schema"]) or registered and not material["schema"].endswith("/11")
                or any(type(material[k]) is not int or not 1<=material[k]<=1_048_576 for k in ("maximumAtlasSamples","maximumWindowSamples"))
                or type(material["maximumAppearanceDifference"]) not in (int,float)
                or not math.isfinite(material["maximumAppearanceDifference"]) or not 0<=material["maximumAppearanceDifference"]<=2):
            raise OwnedFault("invalid_resource_profile","Disoccluded material continuity needs independently calibrated appearance bounds and retained sample limits")
        if not material["schema"].endswith("/1") and (any(type(material[k]) not in (int,float) or not math.isfinite(material[k])
                or not 0<material[k]<=1 for k in ("minimumEffectiveOpacity","maximumSourceUncertainty"))
                or type(material["maximumPigmentLawsPerSample"]) is not int or not 1<=material["maximumPigmentLawsPerSample"]<=1024):
            raise OwnedFault("invalid_resource_profile","Composited revealed material needs calibrated observability and bounded pigment evaluation")
        if material["schema"].endswith(("/3","/4","/5","/6","/7","/8","/9","/10","/11")) and (
                type(material["maximumLinearOutputError"]) not in (int,float) or not math.isfinite(material["maximumLinearOutputError"])
                or not 0<material["maximumLinearOutputError"]<=0.01 or type(material["maximumLinearSearchNodes"]) is not int
                or not 32<=material["maximumLinearSearchNodes"]<=4096):
            raise OwnedFault("invalid_resource_profile","Linear-light material comparison needs a calibrated compositor tolerance and bounded inverse search")
        if material["schema"].endswith(("/4","/5","/6","/7","/8","/9","/10","/11")) and (type(material["maximumAlphaSearchNodes"]) is not int
                or not 32<=material["maximumAlphaSearchNodes"]<=4096):
            raise OwnedFault("invalid_resource_profile","Independent RGBA continuity needs a bounded source-alpha inverse search")
        if material["schema"].endswith(("/5","/6","/7","/8","/9","/10","/11")):
            if type(material["maximumNeighbourCandidates"]) is not int or not 1<=material["maximumNeighbourCandidates"]<=65536:
                raise OwnedFault("invalid_material_charts","Noncoincident material checks need bounded neighbourhood search authority")
            if material["coordinateCharts"]!=[] or material["schema"].endswith("/5"):
                _check_material_charts(material["coordinateCharts"],extent,cross_occluder=material["schema"].endswith(("/10","/11")))
        if (material["schema"].endswith(("/6","/7","/8","/9","/10","/11"))
                and not (inferred is not None and not registered and material["isolatedBackings"]==[])):
            _check_isolated_backings(material["isolatedBackings"],extent,material["maximumIsolatedBackingSamples"],
                subpixel=material["schema"].endswith(("/7","/8","/9","/10","/11")))
        if registered:
            _check_registered_backing_consensus(material)
        if material["schema"].endswith(("/8","/9","/10","/11")) and (
                type(material["maximumBackedLayersPerRay"]) is not int or not 1<=material["maximumBackedLayersPerRay"]<=1024
                or type(material["maximumBackedRayCellsPerWindow"]) is not int or not 1<=material["maximumBackedRayCellsPerWindow"]<=1_048_576):
            raise OwnedFault("invalid_layer_backings","Measured backing stacks need bounded ordered ray and actual triangle populations")
        if material["schema"].endswith(("/9","/10","/11")):
            _check_held_out_rays(material["heldOutRayTraces"],extent,value["maximumFrames"],material["maximumBackedLayersPerRay"])
        if material["schema"].endswith("/11") and "sourceChartFallback" not in out:
            # Ordinary tiled E04 already applies this non-canonical same-chart
            # solver. Enrolling richer material verification must not turn it
            # off for every region outside the admitted alternate-view set.
            out["sourceChartFallback"]={"schema":"asterion.native-planar-source-chart-candidate-policy/1",
                "radiusPx":8,"maximumPremultipliedDisagreement":0.035,
                "maximumCandidatesPerFrame":min(material["maximumWindowSamples"],extent[1]*extent[2],65536)}
    if "learnedLayerCompletion" in out:
        layer=out["learnedLayerCompletion"]
        fields={"schema","maximumRegions","overlapProbePixels","maximumLayerOverlapRms","maximumLayerOverlapAbsolute","independentCalibration"}
        versions={"asterion.native-planar-learned-layer-policy/1":fields,
            "asterion.native-planar-learned-layer-policy/2":fields|{"materialCoordinateDomain","retainedAppearance"},
            "asterion.native-planar-learned-layer-policy/3":fields|{"materialCoordinateDomain","retainedAppearance","independentVisibleChange"}}
        if (not isinstance(layer,dict) or not isinstance(layer.get("schema"),str) or set(layer)!=versions.get(layer["schema"])
                or type(layer["maximumRegions"]) is not int or not 1<=layer["maximumRegions"]<=64):
            raise OwnedFault("invalid_planar_layer_completion","Layer completion requires an explicit owner-bounded real region population")
        _,height,width=extent
        version=layer["schema"][-1]
        if version in {"2","3"} and (layer["materialCoordinateDomain"]!="original-rest-canvas" or
                layer["retainedAppearance"]!=("first-reference-conditioned-phase" if version=="2" else "signed-temporal-per-region-flow")):
            raise OwnedFault("invalid_planar_layer_completion","Learned paint needs its exact original chart and material law")
        if version=="3":
            change=layer["independentVisibleChange"]
            if (not isinstance(change,dict) or set(change)!={"witness","earlier","later","materialRegion","restPixel","minimumColorChange"}
                    or any(not isinstance(change[k],str) or not 1<=len(change[k].encode("utf-8"))<=256
                           for k in ("witness","earlier","later","materialRegion"))
                    or change["earlier"]==change["later"] or type(change["minimumColorChange"]) is not int
                    or not 1<=change["minimumColorChange"]<=255
                    or not isinstance(change["restPixel"],list) or len(change["restPixel"])!=2
                    or any(type(v) is not int for v in change["restPixel"])
                    or not 0<=change["restPixel"][0]<width or not 0<=change["restPixel"][1]<height
                    or "revealedMaterialContinuity" in out):
                raise OwnedFault("invalid_planar_layer_completion",
                    "Temporal material requires two visible raw observations of the same rest-chart pixel and the native tiled renderer")
        pixels=layer["overlapProbePixels"]
        if (not isinstance(pixels,list) or not 1<=len(pixels)<=1024
                or any(not isinstance(p,list) or len(p)!=2 or any(type(v) is not int for v in p)
                    or not 0<=p[0]<width or not 0<=p[1]<height for p in pixels)
                or pixels!=[list(p) for p in sorted({tuple(p) for p in pixels},key=lambda p:(p[1],p[0]))]
                or any(type(layer[k]) not in (int,float) or not math.isfinite(layer[k]) or not 0<=layer[k]<=2
                    for k in ("maximumLayerOverlapRms","maximumLayerOverlapAbsolute"))):
            raise OwnedFault("invalid_planar_layer_completion","Layer overlap needs independently calibrated bounds and ordered probe pixels")
        pin=layer["independentCalibration"]
        if (not isinstance(pin,dict) or set(pin)!={"evidenceRoot","revision","mediaSha256","partition"}
                or pin["partition"]!="protected-independent" or not _material_digest(pin["mediaSha256"])
                or any(not isinstance(pin[k],str) or not pin[k] or pin[k]=="self" for k in ("revision","evidenceRoot"))):
            raise OwnedFault("unacquired_planar_layer_completion","Layer completion requires exact independent calibration source and revision")
    if "committedFeatureTracking" in out:
        from .animation_feature_tracking_native import checked_feature_tracks
        out["committedFeatureTracking"]=checked_feature_tracks(out["committedFeatureTracking"], extent)
    return out


def window_program(namespace, plan, entries, functions):
    from .animation_exports import admitted_ugoira_task_clock
    phased=plan.get("phase_candidate") is not None
    required={"context","source_decode","source_codec","edit_localization","flow","flow_source","codec","retain_animation_window",
        "project_animation_window_frame","export_animation_windows","export_animation_windows_mov","export_animation_windows_ugoira",
        "artwork_cycle_stage","animation_latent_decode","animation_sample_decode"}
    if phased:
        required.update(("phase_window","phase_bands"))
    if not required<=entries.keys():
        raise OwnedFault("incomplete_plan","Long planar animation needs learned temporal, reference retention and actual conventional codecs")
    ctx, state = V("taskContext"),V("state")
    captured=I("/request")
    prior=G(ctx,"/continuation",C(None))
    first=Q("eq",prior,C(None))
    request=Merge(C(plan["request_defaults"]),captured)
    policy=plan["animation_windows"];factor=plan["codec_factor"]
    learned_layer_policy=policy.get("learnedLayerCompletion")
    demand_layers=bool(plan.get("windowed_rest_material_demand") and not phased)
    if demand_layers and "artwork_material_demand_window" not in entries:
        raise OwnedFault("incomplete_plan","Windowed learned material needs the actual bounded native reveal demand mechanism")
    layer_version=learned_layer_policy["schema"][-1] if learned_layer_policy is not None else "1"
    material_anchor=layer_version=="2"
    temporal_material=layer_version=="3"
    visible_change=learned_layer_policy["independentVisibleChange"] if temporal_material else None
    layer_bank_schema=C("asterion.native-planar-learned-layer-bank/"+layer_version)
    layer_probe_schema=C("asterion.native-planar-learned-layer-probes/"+layer_version)
    chart_authority=({"materialCoordinateDomain":C("original-rest-canvas"),"anchorFrame":C(0)} if material_anchor else
        {"materialCoordinateDomain":C("original-rest-canvas")} if temporal_material else {})
    frames,height,width=plan["extent"]
    channels=plan["artwork_profile"]["channels"]
    area=width*height
    latent=plan["latent_shape"];overlap=policy["overlapFrames"]
    phase_plan=plan.get("phase_candidate",{})
    feature_enrollment=phase_plan.get("calibratedFeatures")
    terminal_lead=phase_plan.get("terminalLead",0)
    if phased and (terminal_lead==overlap or terminal_lead<factor or terminal_lead+factor>frames
                   or terminal_lead%factor or frames-overlap<factor):
        raise OwnedFault("invalid_planar_phase_task","Two distinct exact-context boundary probe windows must both cover one real latent cell")
    state_schema=C("asterion.planar-phase-window-state/2" if phased else
        "asterion.planar-window-state/9" if learned_layer_policy is not None else "asterion.planar-window-state/8")
    if phased:
        from .animation_phase_replay_native import signed_replay_descriptor
        replay_operation=phase_plan["replayOperation"]
        replay_index=signed_replay_descriptor(G(state,"/journal"),G(state,"/total"),G(state,"/delay"),
            width=width,height=height,operation=replay_operation)
        replay_action={"nativePhaseReplay":R(operation=C(replay_operation),sourcePointer=C("/payload/phaseRasterReplay"),
            modes=C(["render","observe-cut"]),exactRationalSeek=C(True),conventionalRepeatAuthorized=C(False))}
    else:
        replay_index=C(None)
        replay_action={}
    # One fallback lead is sufficient: only one exact time can reproduce
    # the last emitted window's context, and the initial context is already
    # excluded by construction. Avoid falsely treating that same invocation
    # at a different unwrapped origin as an independent boundary witness.
    lead_candidates=sorted({n for n in (terminal_lead,overlap-factor,overlap+factor,overlap-2*factor,overlap+2*factor)
        if n!=overlap and factor<=n<=frames-factor},key=lambda n:(abs(n-overlap),n)) if phased else []
    invoke=lambda name,values:G(native_invocation(namespace,entries[name],values),"/result")
    define=lambda name,args,body:functions.update({"planarTask."+name:{"parameters":args,"body":body}})
    call=lambda name,*args:Call("planarTask."+name,*args)
    scope={"op":"digest","domain":"owned-planar-animation-task/v1","value":R(entry=G(ctx,"/entry"),request=request,
        context=G(ctx,"/context"),pins=G(ctx,"/pins"),dependencies=G(ctx,"/dependencyFingerprints"),
        numericPolicy=G(ctx,"/numericPolicy"),policy=C(policy))}
    defer=V("captured")
    declared_flow=G(defer,"/temporalFlowWitness",C(visible_change["witness"] if temporal_material else "none"))
    flow_choice=T(Either(Q("eq",declared_flow,C("none")),Q("eq",declared_flow,C(None))),C(None),declared_flow)
    flow_preflight=C([] if phased else [{**{k:row[k] for k in ("id","conditioningSha256","frameCount","frameDelay","original")},
            "transitionCount":len(row["witnesses"]),
            "reappearanceAddresses":[{key:p[key] for key in ("frame","pixelIndex")} for p in row.get("reappearingPaint",())]}
        for row in policy.get("heldOutTemporalFlow",[])])
    from .animation_temporal_flow import capture_program, observation_expression
    flow_enrollment=V("flowEnrollment")
    flow_resource=G(flow_enrollment,"/original/resource",C(None))
    flow_track=G(flow_enrollment,"/original/track",C(None))
    flow_access=R(namespace=G(flow_enrollment,"/original/namespace"),revision=G(flow_enrollment,"/original/revision"),
        object=flow_resource)
    flow_raw_capture=(T(Q("eq",flow_resource,C(None)),C(None),
        observation_expression(capture_program(policy,width,height,plan["max_input_bytes"]),plan["max_input_bytes"],
            flow_enrollment,flow_access,flow_track)) if "observe_temporal_capture" in entries and not phased else C(None))
    progressive=G(state,"/checkpointFrameProjection",C(False))
    pending_projection=G(state,"/pendingProjection",C(None))
    subframe=phase_plan.get("subframe")
    subframe_construction={}
    if subframe is not None:
        from .animation_phase_subframe_native import signed_subframe_source
        subframe_construction["phaseLearnedSubframe"]=signed_subframe_source(state,defer,producer_operation=plan["operation"],
            capability=subframe,width=width,height=height,codec_factor=factor)
        replay_action["nativeLearnedSubframe"]=R(operation=C(subframe["operation"]),sourcePointer=C("/payload/phaseLearnedSubframe"),
            exactFractionalSample=C(True),highRateTaskOperation=C(subframe["highRateOperation"]),
            learnedContinuousTrajectoryProved=C(False),conventionalRepeatAuthorized=C(False))
    mov=Q("eq",G(defer,"/outputFormat"),C("mov"))
    ugoira=Q("eq",G(defer,"/outputFormat"),C("ugoira"))
    single_pass=Q("ne",G(defer,"/outputFormat"),C("apng"))
    clock_max=T(mov,C(2**32-1),C(65535))
    shape=C([height,width])
    maximum_latent_bytes=math.prod(latent)*32+512
    samples_per_block=4096
    blocks_per_frame=channels*((area+samples_per_block-1)//samples_per_block)
    maximum_index_bytes=frames*blocks_per_frame*320+512
    maximum_sample_page_bytes=samples_per_block*32
    native_region=G(V("edit"),"/region")
    all_pixels=Map(Range(C(0),C(area)),C(True))
    define("appearance-permissions",["artwork","protection"],T(Q("ne",V("artwork"),C(None)),
        G(V("artwork"),"/locality/editable"),T(Q("eq",V("protection"),C(None)),all_pixels,
        Require(Both(Q("eq",G(V("protection"),"/shape"),shape),
            Q("eq",Len(G(V("protection"),"/values")),C(area))),
            Map(G(V("protection"),"/values"),{"op":"not","value":V("item")}),
            "actual-native-appearance-protection-mask"))))
    exact_planes_supported=bool(not phased and learned_layer_policy is None and
        any(row["observedRenderPlanes"] for row in plan.get("observedArtworkLayers",())))
    define("prior-sequence",["edit","total","delay","artwork","currentEditable","liveMotion","submittedActions","ownerRevision","overlapMode","overlapFirstWeight"],L([
        ("history",Call("animation.source-state",V("edit"))),
        ("authoredActions",G(V("history"),"/ownerPlanarActions",C([]))),
        ("hasMotion",Either(V("liveMotion"),Q("gt",Len(V("authoredActions")),C(0)))),
        ("authoredReplay",Require(Either(Q("eq",Len(V("submittedActions")),C(0)),
            Q("eq",V("submittedActions"),V("authoredActions"))),C(True),
            "keep-the-signed-owner-action-timeline-through-selective-window-correction")),
        ("shape",Require(Both(Q("eq",G(V("history"),"/schema"),C("asterion.native-planar-animation-source/1")),
            Q("eq",G(V("history"),"/operation"),C(plan["operation"])),
            Q("eq",G(V("history"),"/motionBound"),V("hasMotion")),
            Q("eq",G(V("history"),"/motionOverlapMode",C("source")),V("overlapMode")),
            T(Q("eq",V("overlapMode"),C("joint-blend")),
                Both(Q("le",G(V("history"),"/motionOverlapFirstWeight",C(.5)),V("overlapFirstWeight")),
                    Q("ge",G(V("history"),"/motionOverlapFirstWeight",C(.5)),V("overlapFirstWeight"))),C(True)),
            Q("eq",V("hasMotion"),Q("gt",Len(G(V("edit"),"/kinematicTargets",C([]))),C(0))),
            T(V("hasMotion"),Either(Q("eq",G(V("history"),"/replayableFromLatent",C(True)),C(True)),
                Both(C(exact_planes_supported),Q("ne",G(V("history"),"/originalRecomposition",C(None)),C(None)))),C(True)),
            Q("eq",G(V("history"),"/frameCount"),V("total")),Q("eq",G(V("history"),"/delay"),V("delay")),
            Q("eq",G(V("history"),"/extent"),shape),
            Q("eq",G(V("history"),"/sourceSha256",C(None)),G(V("artwork"),"/sourceSha256",C(None))),
            Q("eq",G(V("history"),"/originalResourcePin",C(None)),G(V("artwork"),"/resourcePin",C(None))),
            Q("eq",G(native_region,"/shape"),shape),Q("eq",Len(G(native_region,"/values")),C(area)),
            Q("ge",G(V("edit"),"/firstFrame"),C(0)),Q("le",G(V("edit"),"/lastFrameExclusive"),V("total")),
            Q("lt",G(V("edit"),"/firstFrame"),G(V("edit"),"/lastFrameExclusive")),
            Q("eq",Z("rem",G(V("edit"),"/firstFrame"),C(1)),C(0)),
            Q("eq",Z("rem",G(V("edit"),"/lastFrameExclusive"),C(1)),C(0))),
            C(True),"signed-long-planar-parent-with-exact-canvas-clock-source-and-compatible-latent-replay")),
        ("motion",T(V("hasMotion"),Call("animation.source-motion",V("edit")),C(None))),
        ("originalRecomposition",G(V("history"),"/originalRecomposition",C(None))),
        ("originalReplayAuthority",Require(T(Q("ne",V("originalRecomposition"),C(None)),Both(
            V("hasMotion"),C(exact_planes_supported),Q("eq",G(V("history"),"/replayableFromLatent"),C(False)),
            Q("eq",V("originalRecomposition"),Call("artwork.original-recomposition",V("artwork"),G(V("motion"),"/artwork")))),
            C(True)),C(True),"signed-long-original-layer-recomposition-recovers-the-exact-basis-and-source-pins")),
        ("previousLayerCompletion",G(V("history"),"/learnedLayerCompletionSource",C(None))),
        ("layerAuthority",Require(T(Both(V("hasMotion"),C(learned_layer_policy is not None)),Both(
            Q("eq",G(V("previousLayerCompletion"),"/schema",C(None)),C("asterion.native-planar-layer-source/1")),
            Q("eq",G(V("previousLayerCompletion"),"/sourceSha256",C(None)),G(V("artwork"),"/sourceSha256")),
            Q("eq",G(V("previousLayerCompletion"),"/policy",C(None)),C(learned_layer_policy)),
            Q("eq",G(V("previousLayerCompletion"),"/ownerRevision",C(None)),V("ownerRevision"))),
            Q("eq",V("previousLayerCompletion"),C(None))), C(True),
            "exact-signed-layer-completion-seed-context-and-owner-policy-for-kinematic-replay")),

        ("motionScope",Require(T(V("hasMotion"),Both(Q("ne",V("artwork"),C(None)),Q("ne",V("motion"),C(None)),
            G(V("motion"),"/solved/converged"),Q("eq",Len(G(V("motion"),"/solved/frames")),Z("add",V("total"),C(1)))),C(True)),
            C(True),"actual-source-and-complete-signed-Motion-trajectory-for-kinematic-edit")),
        ("basisEditable",G(V("history"),"/basisEditable",C(None))),
        # No missing legacy mask can authorize an extra pixel.
        ("earlierEditable",G(V("history"),"/editable",C([]))),
        ("permittedExtent",Require(Both(Q("eq",Len(V("earlierEditable")),C(area)),
            T(Q("eq",V("artwork"),C(None)),C(True),Q("eq",Len(V("basisEditable")),C(area)))),
            C(True),"complete-actual-long-appearance-protection-domain")),
        ("windows",G(V("history"),"/nativeWindows")),
        ("replayLatent",G(V("history"),"/replayableFromLatent",C(True))),
        ("end",Fold(V("windows"),C(0),Require(Both(Q("eq",G(V("window"),"/firstFrame"),V("acc")),
            Q("gt",G(V("window"),"/frameCount"),C(0)),Q("le",G(V("window"),"/frameCount"),C(frames)),
            Q("ne",G(V("window"),"/id",C(None)),C(None)),Q("ne",G(V("window"),"/sampleDigest",C(None)),C(None)),
            T(Q("ne",V("originalRecomposition"),C(None)),Both(
                Q("eq",G(V("window"),"/originalRecomposition"),V("originalRecomposition")),
                Q("eq",G(V("window"),"/latentClock",C(None)),C(None))),
                Q("ne",G(V("window"),"/latentClock/byteRange",C(None)),C(None))),
            T(V("replayLatent"),C(True),Q("ne",G(V("window"),"/sampleClock/byteRange",C(None)),C(None)))),
            Z("add",V("acc"),G(V("window"),"/frameCount")),"complete-contiguous-native-parent-window-chain"),"window")),
        ("coverage",Require(Q("eq",V("end"),V("total")),C(True),"complete-signed-parent-window-coverage")),
    ],R(source=G(V("edit"),"/source"),themeBinding=G(V("history"),"/themeBinding",C(None)),oldBoundary=T(V("hasMotion"),
            Call("animation.motion-boundary",V("motion"),G(V("history"),"/sourceSha256")),C(None)),
        oldSolved=T(V("hasMotion"),R(converged=C(True),frames=Map(G(V("motion"),"/solved/frames"),
            R(points=G(V("item"),"/points"),velocity=G(V("item"),"/velocity")))),C(None)),
        physical=Q("ne",G(V("motion"),"/solved/nativeMechanicalCycle",C(None)),C(None)),
        physicalLoads=G(V("motion"),"/solved/physicalCorrection/loads",C(None)),artwork=G(V("motion"),"/artwork",C(None)),
        kinematicControls=G(V("history"),"/kinematicControls",C([])),basisEditable=V("basisEditable"),
        learnedLayerCompletion=V("previousLayerCompletion"),originalRecomposition=V("originalRecomposition"),
        authoredActions=V("authoredActions"),
        editable=Map(Range(C(0),C(area)),Both(At(V("earlierEditable"),V("item")),
            At(V("currentEditable"),V("item")))),windows=V("windows"),replayableFromLatent=V("replayLatent"))))

    parent=V("predecessor")
    window=V("window")
    pinned=G(parent,"/source")
    resource=G(window,"/id")
    request_at=lambda operation,**fields: {"op":"native.query","request":scoped_request(pinned,operation=C(operation),id=resource,**fields)}
    define("retained-window-latent",["predecessor","window","origin"],L([
        ("info",G(request_at("resourceInfo"),"/info")),
        ("byteRange",G(window,"/latentClock/byteRange")),
        ("start",At(V("byteRange"),C(0))),("end",At(V("byteRange"),C(1))),
        ("extent",Require(Both(Q("eq",G(V("info"),"/sha256"),G(window,"/sha256")),
            Q("eq",G(V("info"),"/mime"),C("application/json")),
            Q("eq",Len(V("byteRange")),C(2)),Q("ge",V("start"),C(0)),Q("lt",V("start"),V("end")),
            Q("le",V("end"),G(V("info"),"/size")),
            Q("le",Z("sub",V("end"),V("start")),C(maximum_latent_bytes)),
            Q("eq",G(window,"/latentClock/originFrame"),V("origin")),Q("eq",G(window,"/latentClock/codecFactor"),C(factor)),
            Q("eq",G(window,"/latentClock/shape"),C(latent))),
            Z("sub",V("end"),V("start")),"actual-pinned-native-latent-range-and-codec-clock")),
        ("chunks",Z("div",Z("add",V("extent"),C((1<<16)-1)),C(1<<16))),
        ("bytes",Fold(Range(C(0),V("chunks")),C({"nativeBytes":[]}),L([
            ("low",Z("add",V("start"),Z("mul",V("chunk"),C(1<<16)))),
            ("limit",Z("add",V("low"),C(1<<16))),
            ("high",T(Q("lt",V("limit"),V("end")),V("limit"),V("end"))),
            ("page",request_at("readResource",start=V("low"),end=V("high"))),
            ("checked",Require(Both(Q("eq",G(V("page"),"/resource"),resource),Q("eq",G(V("page"),"/sha256"),G(window,"/sha256")),
                Q("eq",G(V("page"),"/revision"),G(pinned,"/revision")),Q("eq",G(V("page"),"/namespace"),G(pinned,"/namespace")),
                Q("eq",G(V("page"),"/start"),V("low")),Q("eq",G(V("page"),"/end"),V("high")),
                Q("eq",{"op":"bytes.length","bytes":G(V("page"),"/bytes")},Z("sub",V("high"),V("low")))),
                G(V("page"),"/bytes"),"verified-exact-native-latent-page")),
        ],{"op":"bytes.concat","args":[V("acc"),V("checked")]}),"chunk")),
        ("latent",G(invoke("animation_latent_decode",R(bytes=V("bytes"))),"/value"))
    ],Require(Both(Q("eq",G(V("latent"),"/schema"),C("asterion.animation-window-latent/1")),
        Q("eq",G(V("latent"),"/originFrame"),V("origin")),Q("eq",G(V("latent"),"/codecFactor"),C(factor)),
        Q("eq",G(V("latent"),"/shape"),C(latent)),Q("eq",Len(G(V("latent"),"/values")),C(math.prod(latent)))),
        R(shape=C(latent),values=G(V("latent"),"/values")),"decoded-production-latent-belongs-to-the-signed-window")))
    # Prior sample replay uses the same scoped immutable resource reader.
    # Avoid flattening large arrays in the portable interpreter: return
    # independently admitted blocks for one native scatter/check operation.
    define("replay-byte-range",["predecessor","window","start","end","maximum","size"],L([
        ("extent",Require(Both(Q("ge",V("start"),C(0)),Q("lt",V("start"),V("end")),Q("le",V("end"),V("size")),
            Q("le",Z("sub",V("end"),V("start")),V("maximum"))),
            Z("sub",V("end"),V("start")),"bounded-native-sample-resource-range")),
        ("chunks",Z("div",Z("add",V("extent"),C((1<<16)-1)),C(1<<16))),
    ],Fold(Range(C(0),V("chunks")),C({"nativeBytes":[]}),L([
        ("low",Z("add",V("start"),Z("mul",V("chunk"),C(1<<16)))),
        ("limit",Z("add",V("low"),C(1<<16))),
        ("high",T(Q("lt",V("limit"),V("end")),V("limit"),V("end"))),
        ("page",request_at("readResource",start=V("low"),end=V("high"))),
        ("verified",Require(Both(Q("eq",G(V("page"),"/resource"),resource),Q("eq",G(V("page"),"/sha256"),G(window,"/sha256")),
            Q("eq",G(V("page"),"/revision"),G(pinned,"/revision")),Q("eq",G(V("page"),"/namespace"),G(pinned,"/namespace")),
            Q("eq",G(V("page"),"/start"),V("low")),Q("eq",G(V("page"),"/end"),V("high")),
            Q("eq",{"op":"bytes.length","bytes":G(V("page"),"/bytes")},Z("sub",V("high"),V("low")))),
            G(V("page"),"/bytes"),"verified-exact-native-sample-page")),
    ],{"op":"bytes.concat","args":[V("acc"),V("verified")]}),"chunk")))
    block=V("sampleBlock")
    define("replay-sample-block",["predecessor","window","sampleBlock","size"],L([
        ("bound",Require(Both(Q("ge",G(block,"/start"),G(window,"/sampleClock/samplesStart")),
            Q("le",G(block,"/end"),G(window,"/sampleClock/samplesEnd")),
            Q("gt",G(block,"/count"),C(0)),Q("le",G(block,"/count"),C(samples_per_block)),
            Q("ge",G(block,"/frame"),G(window,"/firstFrame")),
            Q("lt",G(block,"/frame"),Z("add",G(window,"/firstFrame"),G(window,"/frameCount")))),
            C(True),"selected-signed-sample-block-address-is-within-actual-native-window")),
        ("numberBytes",call("replay-byte-range",parent,window,G(block,"/start"),G(block,"/end"),C(maximum_sample_page_bytes),V("size"))),
        ("values",G(invoke("animation_sample_decode",R(bytes={"op":"bytes.concat","args":[
            C({"nativeBytes":[91]}),V("numberBytes"),C({"nativeBytes":[93]})]})),"/value"))],
    Require(Q("eq",Len(V("values")),G(block,"/count")),
        R(channel=G(block,"/channel"),frame=G(block,"/frame"),firstPixel=G(block,"/firstPixel"),digest=G(block,"/digest"),values=V("values")),
        "actual-native-sample-block-extent")))
    define("replay-sample-group",["predecessor","window","origin","end"],L([
        ("info",G(request_at("resourceInfo"),"/info")),
        ("size",Require(Both(Q("eq",G(V("info"),"/sha256"),G(window,"/sha256")),
            Q("eq",G(V("info"),"/mime"),C("application/json"))),G(V("info"),"/size"),"actual-pinned-native-sample-resource")),
        ("range",G(window,"/sampleClock/byteRange")),
        ("indexBytes",Require(Both(Q("eq",Len(V("range")),C(2)),
            Q("eq",G(window,"/sampleClock/blockSize"),C(samples_per_block)),
            Q("eq",G(window,"/sampleClock/blockCount"),Z("mul",G(window,"/frameCount"),C(blocks_per_frame))),
            Q("gt",G(window,"/sampleClock/samplesStart"),C(0)),
            Q("lt",G(window,"/sampleClock/samplesStart"),G(window,"/sampleClock/samplesEnd")),
            Q("lt",G(window,"/sampleClock/samplesEnd"),At(V("range"),C(0)))),
            call("replay-byte-range",parent,window,At(V("range"),C(0)),At(V("range"),C(1)),C(maximum_index_bytes),V("size")),
            "complete-native-sample-index-incidence-and-range")),
        ("index",G(invoke("animation_sample_decode",R(bytes=V("indexBytes"))),"/value")),
        ("rows",Require(Both(Q("eq",G(V("index"),"/schema"),C("asterion.animation-native-sample-index/1")),
            Q("eq",G(V("index"),"/width"),C(width)),Q("eq",G(V("index"),"/height"),C(height)),
            Q("eq",G(V("index"),"/channels"),C(channels)),
            Q("eq",G(V("index"),"/firstFrame"),G(window,"/firstFrame")),Q("eq",G(V("index"),"/frameCount"),G(window,"/frameCount")),
            Q("eq",G(V("index"),"/blockSize"),C(samples_per_block)),
            Q("eq",Len(G(V("index"),"/blocks")),G(window,"/sampleClock/blockCount"))),
            Filter(G(V("index"),"/blocks"),Both(Q("ge",G(V("item"),"/frame"),V("origin")),Q("lt",G(V("item"),"/frame"),V("end")))),
            "decoded-signed-sample-index-belongs-to-the-parent-window"))],
    Map(V("rows"),call("replay-sample-block",parent,window,block,V("size")),"sampleBlock")))
    define("replay-native-samples",["predecessor","origin","total"],L([
        ("windowEnd",Z("add",V("origin"),C(frames))),
        ("end",T(Q("lt",V("windowEnd"),V("total")),V("windowEnd"),V("total"))),
        ("windows",Filter(G(parent,"/windows"),Both(Q("lt",G(V("item"),"/firstFrame"),V("end")),
            Q("gt",Z("add",G(V("item"),"/firstFrame"),G(V("item"),"/frameCount")),V("origin")))))],
    Map(V("windows"),call("replay-sample-group",parent,window,V("origin"),V("end")),"window")))

    phase_request=invoke("phase_window",R(instruction=G(defer,"/instruction"),seed=G(defer,"/seed"),
        periodFrames=G(state,"/total"),originFrame=V("origin"),nativeConstruction=G(defer,"/nativeConstruction",C(None)))) if phased else C(None)
    define("phase-run-window",["state","captured","origin"],L([
        ("produced",phase_request),
    ],Require(Both(Q("eq",G(V("produced"),"/schema"),C("asterion.planar-phase-conditioned-window/1")),
        Q("eq",G(V("produced"),"/state"),C("unaccepted-phase-conditioned-candidate")),
        G(V("produced"),"/operatorEvidenceAcquired"),Q("eq",G(V("produced"),"/productionRepeatAuthorized"),C(False)),
        Q("eq",G(V("produced"),"/phase/periodFrames"),G(state,"/total")),
        Q("eq",G(V("produced"),"/phase/strideFrames"),C(factor)),
        Q("eq",G(V("produced"),"/latent/shape"),C(latent)),
        Q("eq",G(V("produced"),"/media/shape"),C([1,channels,frames,height,width]))),
        R(latent=G(V("produced"),"/latent"),media=G(V("produced"),"/media"),
            phase=G(V("produced"),"/phase"),authority=R(baseModelRevision=G(V("produced"),"/nativeModelRevision"),
                lift=G(V("produced"),"/liftPin"),calibration=G(V("produced"),"/calibrationPin"))),
        "actual-sealed-phase-lift-produces-a-compatible-native-window")))
    phase_bands=lambda request:invoke("phase_bands",R(request=request)) if phased else C(None)
    define("phase-band",["media","start"],G(phase_bands(R(action=C("extract"),media=V("media"),start=V("start"))),"/band"))
    define("observe-phase-cut",["state","captured"],L([
        ("native",G(state,"/nativeWindows")),
        ("last",At(V("native"),Z("sub",Len(V("native")),C(1)))),
        ("lead",G(state,"/phaseWitnessLead")),
        ("origin",Z("sub",G(state,"/total"),V("lead"))),
        ("sample",call("phase-run-window",state,defer,V("origin"))),
        ("authority",Require(Both(Q("eq",G(V("sample"),"/authority"),G(state,"/phaseAuthority")),
            Q("ne",G(V("sample"),"/phase/frameResidues"),G(state,"/phaseFirstResidues")),
            Q("ne",V("origin"),G(V("last"),"/latentClock/originFrame")),
            Q("eq",At(G(V("sample"),"/phase/frameResidues"),Z("div",V("lead"),C(factor))),C(0))),
            C(True),"same-signed-phase-operator-and-actually-different-boundary-context")),
        ("measurement",phase_bands(R(action=C("compare-cut"),media=G(V("sample"),"/media"),start=V("lead"),
            entry=G(state,"/phaseEntry"),exit=G(state,"/phaseExit"),
            featureCut=R(period=G(state,"/total"),
                first=G(At(V("native"),C(0)),"/committedLocalFeatureObservation"),
                last=G(V("last"),"/committedLocalFeatureObservation")) if feature_enrollment is not None else C(None)))),
        ("before",G(V("measurement"),"/preTerminal")),
        ("after",G(V("measurement"),"/postTerminal")),
        ("receipt",R(schema=C("asterion.planar-sampled-cyclic-cut-observation/1"),
            terminalOrigin=V("origin"),terminalContextResidues=G(V("sample"),"/phase/frameResidues"),firstContextResidues=G(state,"/phaseFirstResidues"),
            exitContextOrigin=G(V("last"),"/latentClock/originFrame"),
            terminalFrameIsEmitted=C(False),sampledMetricScope=C("actual-unquantized-native-raster-compare-on-both-sides-of-period"),
            phaseAuthority=G(state,"/phaseAuthority"),sampleFramesPerSide=C(factor),
            terminalTime={"op":"rational","value":G(state,"/delay"),"scale":G(state,"/total")},
            entryWindow=G(At(V("native"),C(0)),"/sampleDigest"),
            exitWindow=G(V("last"),"/sampleDigest"),
            preTerminalComparison=V("before"),postTerminalComparison=V("after"),
            independentPhaseFeatureEnrollment=C({k:v for k,v in feature_enrollment.items() if k!="tracks"} if feature_enrollment is not None else None),
            sampledSemanticFeatureCut=G(V("after"),"/sampledFeatureCut",C(None)),continuousDecodedVisibleStateProved=C(False),
            productionRepeatAuthorized=C(False))),
    ],Merge(state,R(phaseSeam=V("receipt"),phaseEntry=C(None),phaseExit=C(None),
        mechanicalFailure=T(Both(G(V("before"),"/passed"),G(V("after"),"/passed")),C(None),
            R(state=C("unresolved-sampled-planar-cyclic-cut"),observation=V("receipt"),published=C(False)))))))

    define("initialize",["captured"],L([
        ("phaseAdmission",T(C(phased),Require(Both(
            Q("ge",G(defer,"/frameCount"),C(phase_plan.get("minimumFrames",0))),
            Q("le",G(defer,"/frameCount"),C(phase_plan.get("maximumFrames",0))),
            Q("eq",G(defer,"/frameCount"),C(feature_enrollment["periodFrames"])) if feature_enrollment is not None else C(True),
            Q("eq",Z("rem",G(defer,"/frameCount"),C(factor)),C(0)),
            Q("eq",Len(G(defer,"/nativeInputs/source",C([]))),C(0)),Q("eq",Len(G(defer,"/motionSources",C([]))),C(0)),
            Q("eq",Len(G(defer,"/nativeMotionPlacements",C([]))),C(0)),
            Q("eq",G(defer,"/nativeArtwork",C(None)),C(None)),Q("eq",G(defer,"/nativeProtection",C(None)),C(None)),
            Q("eq",G(defer,"/nativeAnimationCorrection",C(None)),C(None)),
            Q("ne",G(defer,"/playback",C("once")),C("repeat"))),C(True),
            "standalone-phase-candidate-requires-an-exact-owned-clock-and-nonrepeating-playback"),C(True))),
        ("total",Require(Both(Q("gt",G(defer,"/frameCount"),C(0)),Q("le",G(defer,"/frameCount"),C(policy["maximumFrames"])),
            Q("in",G(defer,"/outputFormat"),C(["apng","ugoira","mov"])),
            T(ugoira,Q("le",G(defer,"/frameCount"),C(65533)),C(True)),
            Q("in",G(defer,"/playback",C("auto")),C(["auto","once","repeat"])),
            T(Q("eq",G(defer,"/playback",C("auto")),C("repeat")),Both(Q("eq",single_pass,C(False)),
                Q("gt",Len(G(defer,"/motionSources",C([]))),C(0))),C(True))),
            G(defer,"/frameCount"),"bounded-planar-export-and-explicit-repeat-requires-APNG-with-Motion-evidence")),
        ("phaseWitnessLead",T(C(phased),L([
            ("lastOrigin",Z("sub",Z("mul",Z("div",Z("sub",V("total"),C(1)),C(frames-overlap)),C(frames-overlap)),C(overlap))),
            ("leads",Filter(C(lead_candidates),Q("ne",Z("sub",V("total"),V("item")),V("lastOrigin")))),
        ],At(Require(Q("gt",Len(V("leads")),C(0)),V("leads"),
            "a-distinct-actual-terminal-context-must-fit-this-phase-lattice"),C(0))),C(None))),
        ("delay",{"op":"rational","value":G(defer,"/duration"),"scale":R(numerator=C(1),denominator=V("total"))}),
        ("time",Require(Both(Q("gt",G(V("delay"),"/numerator"),C(0)),
            T(ugoira,admitted_ugoira_task_clock(V("delay"),G(defer,"/duration"),plan.get("ugoira_clock","exact")),Both(Q("le",G(V("delay"),"/numerator"),clock_max),
                Q("le",G(V("delay"),"/denominator"),clock_max)))),V("delay"),"exact-admitted-animation-frame-interval")),
        ("checkpointProjection",Require(G({"op":"match","value":G(defer,"/checkpointFrameProjection",C(False)),
            "pattern":{"$var":"mode","$type":"boolean"}},"/matched"),G(defer,"/checkpointFrameProjection",C(False)),
            "explicit-durable-projection-mode")),
        ("encoded",T(C(phased),C(None),invoke("context",R(text=G(defer,"/instruction"))))),
        ("sources",G(defer,"/nativeInputs/source",C([]))),
        ("artwork",T(Q("eq",Len(V("sources")),C(0)),C(None),L([
            ("handle",At(Require(Q("eq",Len(V("sources")),C(1)),V("sources"),"one-original-planar-animation-source"),C(0))),
            ("resource",bounded_artwork_original(V("handle"),plan)),
            ("decoded",G(V("resource"),"/decoded")),
            ("resourcePin",G(V("resource"),"/resourcePin")),
            ("local",G(invoke("edit_localization",R(image=G(V("decoded"),"/pixels"),native=G(V("encoded"),"/context"),
                native_mask=G(V("encoded"),"/mask"))),"/outputs")),
            ("locality",Call("visual.locality",V("local"),G(defer,"/nativeProtection",C(None))))],
            R(pixels=G(V("decoded"),"/pixels"),sha256=G(V("decoded"),"/sourceSha256"),locality=V("locality"),source=V("handle"),
                handle=V("handle"),resourcePin=V("resourcePin"),sourceSha256=G(V("decoded"),"/sourceSha256"))))),
        ("flowEnrollment",T(Q("eq",flow_choice,C(None)),C(None),L([
            ("flowEligible",Filter(flow_preflight,Both(Q("eq",G(V("item"),"/id"),flow_choice),
                Q("eq",G(V("item"),"/conditioningSha256"),G(V("artwork"),"/sourceSha256",C(None))),
                Q("eq",G(V("item"),"/frameCount"),V("total")),Q("eq",G(V("item"),"/frameDelay"),V("time"))))),
        ],At(Require(Q("eq",Len(V("flowEligible")),C(1)),V("flowEligible"),
            "independent-temporal-flow-comparison-requires-the-enrolled-original-and-exact-frame-clock"),C(0))))),
        ("temporalMaterialAdmission",Require(T(C(temporal_material),Both(
            Q("eq",flow_choice,C(visible_change["witness"] if temporal_material else None)),
            Q("ne",flow_resource,C(None)),Q("ne",G(defer,"/playback",C("auto")),C("repeat"))),C(True)),
            C(True),"temporal-rest-material-needs-exact-protected-original-and-nonrepeating-clock")),
        ("flowReadback",T(Q("eq",flow_enrollment,C(None)),C(None),flow_raw_capture)),
        ("flowWitness",G(flow_enrollment,"/id",C(None))),
        ("edit",G(defer,"/nativeAnimationCorrection",C(None))),
        ("liveMotion",Q("gt",Len(G(defer,"/motionSources",C([]))),C(0))),
        ("submittedActions",Call("artwork.free.request",defer,V("total"))),
        ("authoredPhaseScope",Require(T(C(phased),Q("eq",Len(V("submittedActions")),C(0)),C(True)),
            C(True),"standalone-acquired-phase-cannot-substitute-owner-authored-clock-controls")),
        ("placedMotionSources",Require(T(V("liveMotion"),C(True),
            Q("eq",Len(G(defer,"/nativeMotionPlacements",C([]))),C(0))),C(True),
            "every-planar-Motion-placement-needs-a-live-selected-source")),
        ("currentEditable",call("appearance-permissions",V("artwork"),G(defer,"/nativeProtection",C(None)))),
        ("predecessor",T(Q("eq",V("edit"),C(None)),C(None),
            call("prior-sequence",V("edit"),V("total"),V("time"),V("artwork"),V("currentEditable"),
                V("liveMotion"),V("submittedActions"),G(defer,"/revision"),G(defer,"/motionOverlapMode",C("source")),
                G(defer,"/motionOverlapFirstWeight",C(.5))))),
        ("themeBinding",Call("construction.resolve-theme",defer,Q("eq",parent,C(None)),G(parent,"/themeBinding",C(None)))),
        ("captured",Call("construction.themed-input",defer,V("themeBinding"))),
        ("authoredActions",T(Q("eq",parent,C(None)),V("submittedActions"),G(parent,"/authoredActions"))),
        ("hasMotion",Either(V("liveMotion"),Q("gt",Len(V("authoredActions")),C(0)))),
        ("basisEditable",T(Q("eq",parent,C(None)),G(V("artwork"),"/locality/editable",C(None)),G(parent,"/basisEditable"))),
        ("temporalMaterialMotionAdmission",Require(T(C(temporal_material),V("hasMotion"),C(True)),
            C(True),"original-chart-temporal-material-requires-a-moved-native-artwork-region")),
        ("pendingMotion",T(V("hasMotion"),L([
            ("source_state",Require(Q("ne",V("artwork"),C(None)),V("artwork"),"actual-source-artwork-for-long-native-animation")),
            ("original_encoded",V("encoded")),
            ("request",Merge(defer,R(**{FREE_ACTIONS:V("authoredActions")}))),
            ("motionRequest",T(Q("eq",parent,C(None)),V("request"),Merge(V("request"),R(nativeArtwork=G(parent,"/artwork"))))),
        ],artwork_plan(namespace,plan,entries,V("motionRequest"),G(parent,"/kinematicControls",C([])))),C(None))),
        ("availableOriginalRecomposition",T(Both(V("hasMotion"),C(exact_planes_supported)),
            Call("artwork.original-recomposition",V("artwork"),G(V("pendingMotion"),"/artwork")),C(None))),
        ("originalRecomposition",T(Q("eq",parent,C(None)),V("availableOriginalRecomposition"),
            T(Q("eq",G(parent,"/originalRecomposition",C(None)),C(None)),C(None),
                Require(Q("eq",V("availableOriginalRecomposition"),G(parent,"/originalRecomposition")),
                    V("availableOriginalRecomposition"),"kinematic-continuation-cannot-switch-the-pinned-original-appearance-route")))),
        ("physical",G(V("pendingMotion"),"/physical",C(False))),
        ("targetScope",T(Q("eq",parent,C(None)),C(True),
            Require(Both(Q("eq",V("physical"),G(parent,"/physical")),
                T(V("physical"),Q("eq",Q("eq",Len(G(parent,"/kinematicControls")),C(0)),
                    Q("eq",G(parent,"/physicalLoads"),C(None))),C(True))),C(True),
                "same-native-physical-path-and-complete-signed-prior-actuator-loads"))),
        ("targets",T(Both(Q("ne",parent,C(None)),V("hasMotion")),
            Call("artwork.correction-targets",G(V("pendingMotion"),"/artwork"),G(V("pendingMotion"),"/sampled"),
                G(V("pendingMotion"),"/controls"),V("edit"),G(parent,"/kinematicControls")),C([]))),
        ("inverse",T(Both(V("physical"),Q("ne",parent,C(None))),L([
            ("updated",Call("artwork.admit-targets",G(V("pendingMotion"),"/artwork"),G(V("pendingMotion"),"/sampled"),
                G(V("edit"),"/kinematicTargets"),V("edit"))),
            ("oldMetric",Call("artwork.physical-target-measurements",G(V("pendingMotion"),"/artwork"),V("targets"),G(parent,"/oldSolved"))),
        ],R(updated=V("updated"),best=G(parent,"/oldSolved"),bestLoads=G(parent,"/physicalLoads"),
            bestScore=G(V("oldMetric"),"/score"),gainIndex=C(0),history=C([]))),C(None))),
        ("physicalPlan",T(Both(V("physical"),Q("eq",V("inverse"),C(None))),
            Call("artwork.dynamic-plan-with-loads",G(V("pendingMotion"),"/artwork"),G(V("pendingMotion"),"/sampled"),
                G(V("pendingMotion"),"/receiver"),C(None)),C(None))),
    ],R(schema=state_schema,total=V("total"),offset=C(0),delay=V("time"),themeBinding=V("themeBinding"),
        encoded=V("encoded"),artwork=V("artwork"),motion=C(None),basisEditable=V("basisEditable"),currentEditable=V("currentEditable"),
        temporalFlowWitness=V("flowWitness"),temporalFlowReadback=V("flowReadback"),
        reappearanceAddresses=G(flow_enrollment,"/reappearanceAddresses",C([])),
        originalRecomposition=V("originalRecomposition"),ownerPlanarActions=V("authoredActions"),
        learnedLayerCompletion=T(Both(V("hasMotion"),C(learned_layer_policy is not None)),
            T(Q("ne",parent,C(None)),G(parent,"/learnedLayerCompletion"),
                R(schema=C("asterion.native-planar-layer-source/1"),sourceSha256=G(V("artwork"),"/sourceSha256"),
                    seed=G(defer,"/seed"),ownerRevision=G(defer,"/revision"),policy=C(learned_layer_policy),
                    **({"preferLocalChartMaterial":C(True)} if demand_layers else {}),
                    context=G(V("encoded"),"/context"),mask=G(V("encoded"),"/mask"))),C(None)),
        predecessor=parent,edit=V("edit"),targets=V("targets"),
        pendingMotion=V("pendingMotion"),physicalPlan=V("physicalPlan"),inverse=V("inverse"),shooting=C(None),
        solveFrames=C([]),mechanicalFailure=C(None),
        initialCompletion=C(None),initialInspection=C(None),phaseAuthority=C(None),phaseFirstResidues=C(None),
        **({"learnedRestBank":C(None)} if demand_layers else {}),
        phaseEntry=C(None),phaseExit=C(None),phaseSeam=C(None),phaseWitnessLead=V("phaseWitnessLead"),
        anchor=C(None),nativeTail=C(None),journal=C([]),nativeWindows=C([]),overlaps=C([]),corrections=C([]),
        checkpointFrameProjection=V("checkpointProjection"),pendingProjection=C(None))))
    def commit_planar_solve(solved):
        pending=G(state,"/pendingMotion")
        return T(G(solved,"/converged"),L([
            ("qualified",Call("artwork.attach-feedback-envelope",G(pending,"/sampled"),solved)),
            ("nextMotion",Call("artwork.finish-setup",pending,V("qualified"),G(defer,"/nativeConstruction",C(None)),G(state,"/encoded"))),
            ("boundary",T(Q("eq",G(state,"/predecessor"),C(None)),C(True),
                Call("animation.check-kinematic",Call("animation.motion-boundary",V("nextMotion"),G(state,"/artwork/sourceSha256")),
                    G(state,"/predecessor/oldBoundary"),G(state,"/edit")))),
            ("parent",G(state,"/predecessor")),
            ("retainedParent",T(Q("eq",V("parent"),C(None)),C(None),R(source=G(V("parent"),"/source"),
                oldSolved=G(V("parent"),"/oldSolved"),editable=G(V("parent"),"/editable"),windows=G(V("parent"),"/windows"),
                replayableFromLatent=G(V("parent"),"/replayableFromLatent",C(True)),
                originalRecomposition=G(V("parent"),"/originalRecomposition",C(None))))),
        ],Merge(state,R(pendingMotion=C(None),physicalPlan=C(None),inverse=C(None),shooting=C(None),solveFrames=C([]),targets=C([]),
            motion=V("nextMotion"),predecessor=V("retainedParent")))),
            Merge(state,R(mechanicalFailure=R(state=C("unclosed-planar-trajectory"),result=solved))))
    # Bounded preconditioned residual search, not an inverse/Jacobian
    # certificate. Every attempted load is checked before invoking the real
    # nonlinear, periodic/contact-constrained solver. A full closed replay
    # must decrease the measured error and preserve the signed exterior.
    gains=C([1.0,0.5,0.25,0.125])
    attempt_limit=C(12)
    inverse=G(state,"/inverse")
    pending=G(state,"/pendingMotion")
    inverse_gain=At(gains,G(inverse,"/gainIndex"))
    def trace(status,score=C(None)):
        return Concat(G(inverse,"/history"),List(R(gain=inverse_gain,state=status,measuredScore=score,
            replayedLoadDigest=T(Q("eq",G(state,"/physicalPlan"),C(None)),C(None),
                {"op":"digest","domain":"owned-planar-physical-command/v1","value":G(state,"/physicalPlan/loads")}))))
    def unresolved_inverse(reason):
        return Merge(state,R(mechanicalFailure=R(state=C("unresolved-bounded-planar-inverse-correction"),
            reason=C(reason),bestMeasuredScore=G(inverse,"/bestScore"),trials=G(inverse,"/history"),published=C(False))))
    def compact(actual):
        return R(frames=Map(G(actual,"/frames"),R(points=G(V("item"),"/points"),velocity=G(V("item"),"/velocity"))))
    define("continue-inverse",["state","status","measurement","actual","adopt"],L([
        ("score",G(V("measurement"),"/score",C(None))),
    ],Merge(state,R(shooting=C(None),physicalPlan=C(None),inverse=Merge(inverse,R(
        gainIndex=T(V("adopt"),C(0),Z("add",G(inverse,"/gainIndex"),C(1))),
        best=T(V("adopt"),compact(V("actual")),G(inverse,"/best")),
        bestLoads=T(V("adopt"),G(state,"/physicalPlan/loads"),G(inverse,"/bestLoads")),
        bestScore=T(V("adopt"),V("score"),G(inverse,"/bestScore")),history=trace(V("status"),V("score"))))))))
    define("plan-inverse-trial",["state"],T(Both(Q("lt",Len(G(inverse,"/history")),attempt_limit),
        Q("lt",G(inverse,"/gainIndex"),Len(gains)),Q("gt",G(inverse,"/bestScore"),C(0.0))),L([
        ("direction",Call("artwork.propose-correction-direction",G(pending,"/artwork"),G(pending,"/sampled"),G(inverse,"/updated"),
            G(state,"/edit"),G(inverse,"/best"),inverse_gain)),
    ],T(G(V("direction"),"/compatible"),L([
        ("candidate",Call("artwork.combined-physical-correction-candidate",G(pending,"/artwork"),G(pending,"/sampled"),
            G(state,"/targets"),G(inverse,"/bestLoads"),G(V("direction"),"/loads"))),
    ],T(G(V("candidate"),"/admitted"),
        Merge(state,R(physicalPlan=Call("artwork.dynamic-plan-with-loads",G(pending,"/artwork"),
            G(pending,"/sampled"),G(pending,"/receiver"),G(V("candidate"),"/loads")))),
        call("continue-inverse",state,C("outside-enrolled-actuator-envelope"),C(None),C(None),C(False)))),
        unresolved_inverse("incompatible-exact-kinematic-knots-or-closed-cut"))),
        unresolved_inverse("no-nonempty-admissible-measured-descent-within-bounded-search")))
    define("finish-inverse-trial",["state","captured","actual"],T(G(V("actual"),"/converged"),L([
        ("motion",Merge(pending,R(solved=V("actual")))),
        ("inScope",Call("animation.kinematic-scope",Call("animation.motion-boundary",V("motion"),G(state,"/artwork/sourceSha256")),
            G(state,"/predecessor/oldBoundary"),G(state,"/edit"))),
        ("measurement",Call("artwork.physical-target-measurements",G(pending,"/artwork"),G(state,"/targets"),V("actual"))),
        ("better",Both(V("inScope"),Q("lt",G(V("measurement"),"/score"),G(inverse,"/bestScore")))),
    ],T(Both(V("better"),G(V("measurement"),"/passed")),L([
        ("verified",Call("artwork.verify-physical-correction",G(pending,"/artwork"),G(state,"/targets"),
            V("actual"),G(state,"/physicalPlan/loads"))),
        ("solved",Merge(V("verified"),R(physicalCorrection=Merge(G(V("verified"),"/physicalCorrection"),
            R(inverseSearch=R(method=C("bounded-diagonal-residual-descent-with-full-native-replay"),
                completedTrials=trace(C("accepted-after-complete-actual-replay"),G(V("measurement"),"/score")),
                exactSignedExteriorObserved=C(True),nonlinearConvergenceGuaranteed=C(False),
                signedPriorLoadDigest={"op":"digest","domain":"owned-planar-physical-command/v1",
                    "value":G(state,"/predecessor/physicalLoads")}))))))],
        commit_planar_solve(V("solved"))),
        call("continue-inverse",state,T(V("inScope"),T(V("better"),C("improved-but-unresolved"),C("no-measured-descent")),
            C("signed-exterior-or-cut-changed")),V("measurement"),V("actual"),V("better")))),
        call("continue-inverse",state,C("native-mechanics-or-contact-unresolved"),C(None),C(None),C(False))))
    define("prepare-next-physical-stage",["state","captured"],T(Q("eq",G(state,"/physicalPlan"),C(None)),
        call("plan-inverse-trial",state),L([
            ("setup",G(state,"/physicalPlan")),
            ("trial",invoke("artwork_cycle_stage",Merge(G(V("setup"),"/cycleInput"),R(frontier=G(state,"/shooting")))))],
            T(Q("eq",G(V("trial"),"/state"),C("completed")),L([
                ("actual",Call("artwork.dynamic-realize",G(pending,"/artwork"),G(pending,"/sampled"),
                    G(V("setup"),"/constraints"),G(V("trial"),"/solution"),G(V("setup"),"/loads"),
                    G(V("setup"),"/externalForceWindow",C(None)),G(V("setup"),"/cycleInput/steps/0/forceExpressions"))),
            ],T(Q("eq",inverse,C(None)),commit_planar_solve(V("actual")),call("finish-inverse-trial",state,defer,V("actual")))),
            Merge(state,R(shooting=G(V("trial"),"/frontier")))))))
    define("prepare-next-motion-frame",["state","captured"],L([
        ("pending",G(state,"/pendingMotion")),
        ("frontier",G(state,"/solveFrames")),
        ("index",Len(V("frontier"))),
        ("clocks",G(V("pending"),"/sampled/times"))],
        T(Q("eq",V("index"),Len(V("clocks"))),L([
            ("solved",Call("artwork.finish-frames",G(V("pending"),"/artwork"),G(V("pending"),"/sampled"),V("frontier"),G(state,"/targets")))],
            commit_planar_solve(V("solved"))),
            L([("frame",Call("artwork.frame-with-targets",G(V("pending"),"/artwork"),G(V("pending"),"/sampled/fields"),V("index"),G(state,"/targets")))],
                Merge(state,R(solveFrames=Concat(V("frontier"),List(V("frame"))),
                    mechanicalFailure=T(G(V("frame"),"/converged"),C(None),
                        R(state=C("unresolved-planar-motion-frame"),index=V("index"),result=V("frame")))))))))
    motion=G(state,"/motion")
    has_motion=Q("ne",motion,C(None))
    def first_frame_of(tensor):
        return R(shape=C([1,channels,1,height,width]),values=Map(Range(C(0),C(channels*area)),
            At(G(tensor,"/values"),Z("add",Z("mul",Z("div",V("item"),C(area)),C(frames*area)),Z("rem",V("item"),C(area))))))
    exact_planes=Q("ne",G(state,"/originalRecomposition",C(None)),C(None))
    initial_bank=G(V("frameCompletion"),"/layerBank",C(None))
    first_completion=T(exact_planes,Call("artwork.original-completion-input",C(1)),
        Merge(first_frame_of(V("frameCompletion")),R(layerBank=C(None) if demand_layers else initial_bank if material_anchor else T(
        Q("eq",initial_bank,C(None)),C(None),R(schema=layer_bank_schema,**chart_authority,
          regions=Map(G(initial_bank,"/regions"),
              Merge(V("slot"),R(media=first_frame_of(G(V("slot"),"/media")))),"slot"))))))
    if learned_layer_policy is not None:
        from .animation_layer_completion_native import layer_bank_functions
        functions.update(layer_bank_functions(namespace,plan,entries,learned_layer_policy,policy["maximumFrames"],factor))
        first_bank=Call("planarLayer.bank",G(state,"/motion/artwork"),G(state,"/artwork"),G(state,"/learnedLayerCompletion"),
            V("origin"),G(state,"/delay"),G(state,"/total"),C(None),C(None))
        retained_bank=G(state,"/initialCompletion/layerBank",C(None))
        define("complete-layer-window",["state","origin"],T(Q("eq",G(state,"/offset"),C(0)),
            first_bank,Require(Both(Q("eq",G(retained_bank,"/schema",C(None)),layer_bank_schema),
                Q("eq",G(retained_bank,"/anchorFrame",C(None)),C(0))),retained_bank,
                "actual-first-region-material-anchor-must-survive-every-durable-visibility-transition")) if material_anchor else first_bank)
    if demand_layers:
        roster=lambda bank:Map(G(bank,"/regions",C([])),R(region=G(V("item"),"/region"),layer=G(V("item"),"/layer")))
        observation=V("demandObservation")
        needed=G(observation,"/layers")
        parent_material=V("parentMaterialRoster")
        prior=V("priorBank")
        requested=V("requested")
        # Only the actual native interval about to render is traced. Its
        # terminal pose is added to the final window, not to an extra
        # exported frame. The learned generator still runs at rest origin
        # zero so the first appearance of a region cannot shift its chart.
        remaining=Z("sub",G(state,"/total"),V("origin"))
        count=T(Q("le",remaining,C(frames)),Z("add",remaining,C(1)),C(frames))
        define("admit-demand-layer-window",["state","renderSource","origin","parentWindow"],L([
            ("count",count),
            ("demandObservation",Call("artwork.material-reveal-window",G(state,"/motion/artwork"),
                G(state,"/motion/sampled"),G(state,"/motion/solved"),V("renderSource"),V("origin"),V("count"))),
            ("observationScope",Require(Both(Q("eq",G(observation,"/schema"),C("asterion.native-planar-reveal-demand/1")),
                Q("eq",G(observation,"/origin"),V("origin")),Q("eq",G(observation,"/checkedFrames"),V("count")),
                Q("eq",G(observation,"/sourceSha256"),G(state,"/artwork/sourceSha256")),
                Q("eq",G(observation,"/constructedMedia"),C(False))),C(True),"actual bounded original and posed material demand")),
            ("priorBank",G(state,"/learnedRestBank")),
            ("already",roster(prior)),
            ("parentMaterialRoster",G(V("parentWindow"),"/learnedRestMaterialRoster",C(None))),
            ("legacy",Both(Q("ne",V("parentWindow"),C(None)),Q("eq",parent_material,C(None)))),
            ("requested",{"op":"unique","value":Concat(needed,T(Q("eq",parent_material,C(None)),C([]),parent_material))}),
            ("needed",Filter(requested,{"op":"not","value":Q("in",V("item"),V("already"))})),
            ("newBank",T(Both(V("legacy"),Q("eq",prior,C(None))),
                Call("planarLayer.bank",G(state,"/motion/artwork"),G(state,"/artwork"),G(state,"/learnedLayerCompletion"),
                    C(0),G(state,"/delay"),G(state,"/total"),C(None),C(None)),
                T(Q("eq",Len(V("needed")),C(0)),C(None),
                    Call("planarLayer.bank",G(state,"/motion/artwork"),G(state,"/artwork"),G(state,"/learnedLayerCompletion"),
                        C(0),G(state,"/delay"),G(state,"/total"),C(None),V("needed"))))),
            ("bank",T(Q("eq",prior,C(None)),V("newBank"),T(Q("eq",V("newBank"),C(None)),prior,
                Merge(prior,R(regions=Concat(G(prior,"/regions"),G(V("newBank"),"/regions"))))))),
            ("members",roster(V("bank"))),
            ("retainedScope",Require(Both(Q("le",Len(V("members")),C(learned_layer_policy["maximumRegions"])),
                Q("eq",Len(Filter(requested,Q("in",V("item"),V("members")))),Len(requested))),
                C(True),"append-only previously authenticated rest layers and newly necessary occurrences")),
        ],R(bank=V("bank"),roster=V("members"),observed=needed,new=roster(V("newBank")),
            checkedFrames=V("count"),demandOrigin=V("origin"))))
    if temporal_material:
        terminal_index=Z("rem",G(state,"/total"),C(factor))
        component_offset=Z("add",Z("mul",Z("div",V("item"),C(area)),C(frames)),terminal_index)
        value_offset=Z("add",Z("mul",component_offset,C(area)),Z("rem",V("item"),C(area)))
        terminal_values=Map(Range(C(0),C(channels*area)),At(G(V("member"),"/media/values"),value_offset))
        terminal_member=Merge(V("member"),R(media=R(shape=C([1,channels,1,height,width]),values=terminal_values)))
        terminal_bank=Merge(V("bank"),R(regions=Map(G(V("bank"),"/regions"),terminal_member,"member")))
        define("temporal-layer-terminal",["state"],L([
            ("origin",Z("sub",G(state,"/total"),terminal_index)),
            ("bank",call("complete-layer-window",state,V("origin"))),
        ],Merge(G(state,"/initialCompletion"),R(layerBank=terminal_bank))))
    if learned_layer_policy is not None:
        probe_pixels=[y*width+x for x,y in learned_layer_policy["overlapProbePixels"]]
        nprobe=len(probe_pixels)
        element=V("probeElement")
        offset=Z("add",Z("mul",Z("div",element,C(nprobe)),C(area)),
                 At(C(probe_pixels),Z("rem",element,C(nprobe))))
        per_region=R(region=G(V("member"),"/region"),layer=G(V("member"),"/layer"),
            conditionDigest=G(V("member"),"/conditionDigest"),
            samples=Map(Range(C(0),C(channels*(1 if material_anchor else frames)*nprobe)),
                At(G(V("member"),"/media/values"),offset),"probeElement"))
        define("sample-layer-probes",["completion","origin"],R(schema=layer_probe_schema,
            firstFrame=V("origin"),regions=Map(G(V("completion"),"/layerBank/regions",C([])),per_region,"member"),
            **({"windowDemandRoster":C(True)} if demand_layers else {}),**chart_authority))
    projected=V("projected")
    define("frame-artifact",["projected","captured","scope","construction"],L([
        ("name",Concat(C("planar-frame-"),{"op":"digest","domain":"owned-planar-frame-journal-key/v1",
            "value":R(scope=V("scope"),index=G(projected,"/index"))})),
        ("artifact",Call("identity",C(namespace),G(defer,"/seed"),R(scope=V("scope"),name=V("name")))),
        ("journalName",Concat(C(namespace),C("@"),G(defer,"/revision"),C("/"),V("artifact")))],
        R(index=G(projected,"/index"),name=V("journalName"),id=V("artifact"),bytes=G(projected,"/bytes"),construction=V("construction"),
            mime=G(projected,"/mime"),sha256=G(projected,"/sha256"),filename=Concat(V("name"),C(".png")),taskArtifactName=V("journalName"))))
    def journal_row(artifact,proof=C(None)):
        return R(index=G(artifact,"/index"),name=G(artifact,"/name"),sha256=G(artifact,"/sha256"),duration=G(state,"/delay"),
            projection=proof,**({"resource":G(artifact,"/id")} if phased else {}))
    define("step",["state","captured","scope"],L([
        ("first",Q("eq",G(state,"/offset"),C(0))),
        ("origin",T(Both(V("first"),C(not phased)),C(0),Z("sub",G(state,"/offset"),C(overlap)))),
        ("phaseCandidate",T(C(phased),call("phase-run-window",state,defer,V("origin")),C(None))),
        ("phaseAuthority",T(C(phased),Require(T(V("first"),C(True),
            Q("eq",G(state,"/phaseAuthority"),G(V("phaseCandidate"),"/authority"))),
            G(V("phaseCandidate"),"/authority"),"same-sealed-model-and-phase-lift-throughout-all-retained-windows"),C(None))),
        ("predecessor",G(state,"/predecessor")),
        ("correcting",Q("ne",parent,C(None))),
        ("parentWindow",T(V("correcting"),L([
            ("matching",Filter(G(parent,"/windows"),Q("eq",G(V("item"),"/firstFrame"),G(state,"/offset"))))],
            At(Require(Q("eq",Len(V("matching")),C(1)),V("matching"),"exact-native-parent-window-at-frontier"),C(0))),C(None))),
        ("appearanceEdit",Both(V("correcting"),Q("eq",has_motion,C(False)))),
        ("replaySigned",Both(V("appearanceEdit"),Q("eq",G(parent,"/replayableFromLatent",C(True)),C(False)))),
        ("editIntersectsProposal",T(V("correcting"),Both(Q("lt",V("origin"),G(state,"/edit/lastFrameExclusive")),
            Q("gt",Z("add",V("origin"),C(frames)),G(state,"/edit/firstFrame"))),C(True))),
        ("renderSource",T(Q("eq",G(state,"/artwork"),C(None)),C(None),Merge(G(state,"/artwork"),
            R(locality=Merge(G(state,"/artwork/locality"),R(editable=G(state,"/basisEditable"))),
              materialClock=R(totalFrames=G(state,"/total"),frameDelay=G(state,"/delay")),
              preferLocalChartMaterial=G(state,"/learnedLayerCompletion/preferLocalChartMaterial",C(False)),
              reappearanceProbes=G(state,"/reappearanceAddresses",C([])))))),
        ("priorLatent",T(Both(V("correcting"),Q("eq",exact_planes,C(False)),
            Q("eq",Both(V("replaySigned"),V("editIntersectsProposal")),C(False))),
            call("retained-window-latent",parent,V("parentWindow"),V("origin")),C(None))),
        ("priorCoverage",T(Both(V("appearanceEdit"),Q("eq",V("replaySigned"),C(False))),L([
            ("previousDecoded",G(invoke("codec",R(latent=V("priorLatent"))),"/outputs/media"))],
            T(Q("eq",V("renderSource"),C(None)),V("previousDecoded"),Call("visual.preserve",V("previousDecoded"),V("renderSource")))),C(None))),
        ("spatialAnchor",T(Both(V("appearanceEdit"),V("first"),V("editIntersectsProposal"),Q("eq",V("replaySigned"),C(False))),R(shape=C([1,channels,height,width]),
            values=Map(Range(C(0),C(channels*area)),
                At(G(V("priorCoverage"),"/values"),Z("add",Z("mul",Z("div",V("item"),C(area)),C(frames*area)),Z("rem",V("item"),C(area)))))),C(None))),
        ("newInferenceRequired",T(V("correcting"),Both(V("appearanceEdit"),V("editIntersectsProposal")),C(True))),
        ("latent",T(exact_planes,C(None),T(C(phased),G(V("phaseCandidate"),"/latent"),T(V("newInferenceRequired"),L([
            ("condition",Call("construction.context",Merge(R(nativeConstruction=G(defer,"/nativeConstruction",C(None)),
                temporalWindow=R(origin=V("origin"),total=G(state,"/total"),window=C(frames),overlap=C(overlap),
                    delay=G(state,"/delay"),first=V("first"),source=G(state,"/artwork/sha256",C(None)),
                    motionConstruction=G(state,"/motion/nativeState",C(None)),
                    retainedAnchorDigest={"op":"digest","domain":"owned-planar-temporal-anchor/v1","value":G(state,"/anchor")})),
                T(V("appearanceEdit"),R(appearanceCorrection=R(firstFrame=G(state,"/edit/firstFrame"),
                    lastFrameExclusive=G(state,"/edit/lastFrameExclusive"),
                    selectionDigest={"op":"digest","domain":"owned-standalone-long-appearance-mask/v1",
                        "value":G(state,"/edit/region")})),R())),
                    T(has_motion,G(motion,"/context"),G(state,"/encoded/context")),
                    T(has_motion,G(motion,"/mask"),G(state,"/encoded/mask")))),
            ("noise",{"op":"random","seed":G(defer,"/seed"),"stream":"owned-global-planar-sequence-latent","distribution":"normal","shape":C(latent),
                "origin":List(C(0),C(0),Z("div",V("origin"),C(factor)),C(0),C(0)),
                "globalShape":C([*latent[:2],math.ceil((policy["maximumFrames"]+frames)/factor),*latent[3:]])}),
            ("reference",T(V("first"),T(Q("ne",V("spatialAnchor"),C(None)),V("spatialAnchor"),G(state,"/artwork/pixels",C(None))),G(state,"/anchor"))),
            ("flow",R(state=V("noise"),native=G(V("condition"),"/context"),native_mask=G(V("condition"),"/mask"),time=C({"shape":[1],"values":[0.]}))),
            ("generated",T(Q("eq",V("reference"),C(None)),invoke("flow",V("flow")),
                invoke("flow_source",Merge(V("flow"),R(source=G(invoke("source_codec",R(media=V("reference"))),"/outputs/latent")))))),
        ],G(V("generated"),"/outputs/state")),V("priorLatent"))))),
        ("covered",T(exact_planes,Call("artwork.original-completion-input",C(frames)),
            T(C(phased),G(V("phaseCandidate"),"/media"),
            T(Both(Q("ne",V("priorCoverage"),C(None)),Q("eq",V("newInferenceRequired"),C(False))),V("priorCoverage"),L([
            ("decoded",G(invoke("codec",R(latent=V("latent"))),"/outputs/media"))],
            T(Q("eq",V("renderSource"),C(None)),V("decoded"),Call("visual.preserve",V("decoded"),V("renderSource")))))))),
        *([("demandedLayers",T(has_motion,call("admit-demand-layer-window",state,V("renderSource"),V("origin"),V("parentWindow")),C(None)))]
            if demand_layers else []),
        ("frameCompletion",T(has_motion,Merge(V("covered"),R(layerBank=(
            G(V("demandedLayers"),"/bank") if demand_layers else call("complete-layer-window",state,V("origin"))),
            **({"ownedLayerDemand":C(True)} if demand_layers else {}))),V("covered"))
            if learned_layer_policy is not None else V("covered")),
        ("olderRaster",T(V("correcting"),T(V("appearanceEdit"),R(media=V("priorCoverage")),
            Call("artwork.render-window",G(motion,"/artwork"),G(motion,"/sampled"),
                G(parent,"/oldSolved"),V("renderSource"),V("frameCompletion"),V("origin"))),C(None))),
        ("rendered",T(has_motion,T(V("editIntersectsProposal"),Call("artwork.render-window",G(motion,"/artwork"),G(motion,"/sampled"),
            G(motion,"/solved"),V("renderSource"),V("frameCompletion"),V("origin")),V("olderRaster")),C(None))),
        ("correction",T(V("correcting"),R(priorProposal=T(V("replaySigned"),C(None),G(V("olderRaster"),"/media")),
            priorBlocks=T(V("replaySigned"),call("replay-native-samples",parent,V("origin"),G(state,"/total")),C(None)),
            mode=T(V("appearanceEdit"),C("standalone-appearance-splice"),C("observe")),
            firstFrame=G(state,"/edit/firstFrame"),lastFrameExclusive=G(state,"/edit/lastFrameExclusive"),
            region=G(state,"/edit/region"),editable=G(parent,"/editable"),
            windowFirstFrame=G(V("parentWindow"),"/firstFrame"),windowFrameCount=G(V("parentWindow"),"/frameCount"),
            priorSampleDigest=G(V("parentWindow"),"/sampleDigest"),
            **({"priorLearnedLayerRoster":G(V("parentWindow"),"/learnedRestMaterialRoster",C(None))} if demand_layers else {}),
            priorLearnedLayerProbeSha256=G(V("parentWindow"),"/committedLearnedLayerOverlap/committedProbeSha256",C(None))),C(None))),
        ("retained",invoke("retain_animation_window",R(media=R(proposal=T(has_motion,G(V("rendered"),"/media"),V("covered")),priorTail=G(state,"/nativeTail"),
            offset=G(state,"/offset"),totalFrames=G(state,"/total"),frameDelay=G(state,"/delay"),
            latent=V("latent"),correction=V("correction"),
            temporalFlowWitness=G(state,"/temporalFlowWitness",C(None)),conditioningSha256=G(state,"/artwork/sourceSha256",C(None)),
            originalReappearanceReadback=T(Q("gt",Len(G(state,"/reappearanceAddresses",C([]))),C(0)),
                G(state,"/temporalFlowReadback"),C(None)),
            artworkReappearanceFrames=T(Q("gt",Len(G(state,"/reappearanceAddresses",C([]))),C(0)),
                Map(Filter(G(V("rendered"),"/frameProvenance",C([])),Both(
                    Q("ge",G(V("item"),"/frame"),G(state,"/offset")),
                    Q("lt",G(V("item"),"/frame"),G(state,"/total")))),
                    R(frame=G(V("item"),"/frame"),reappearanceProbes=G(V("item"),"/reappearanceProbes",C([])))),C(None)),
            originalRecomposition=G(state,"/originalRecomposition",C(None)),
            originalRecompositionFrames=T(exact_planes,G(V("rendered"),"/frameProvenance"),C(None)),
            learnedLayerProbes=T(has_motion,call("sample-layer-probes",V("frameCompletion"),V("origin")),C(None))
                if learned_layer_policy is not None else C(None),
            artworkMaterialSamples=T(Both(has_motion,C("revealedMaterialContinuity" in policy)),
                Require(Q("ne",G(V("rendered"),"/materialSamples",C(None)),C(None)),
                    G(V("rendered"),"/materialSamples"),"actual-enrolled-complete-material-correspondence-roster"),C(None)),
            originalArtworkPixels=T(Both(has_motion,C(policy.get("revealedMaterialContinuity",{}).get("schema","").endswith(("/2","/3","/4","/5","/6","/7","/8","/9","/10","/11")))),
                G(V("renderSource"),"/pixels"),C(None)),
            deferFrameProjection=progressive)))),
        ("phaseExit",T(Both(C(phased),Q("eq",G(V("retained"),"/nextIndex"),G(state,"/total"))),
            Require(Q("ge",G(V("retained"),"/nativeWindow/frameCount"),C(factor)),
                call("phase-band",V("covered"),Z("sub",Z("sub",G(state,"/total"),V("origin")),C(factor))),
                "last-real-native-window-covers-the-exact-emitted-preterminal-band"),G(state,"/phaseExit"))),
        ("construction",Call("identity",C(namespace),G(defer,"/seed"),R(role=C("construction"),
            scope=R(operation=C(plan["operation"]),revision=G(defer,"/revision"),input=defer)))),
        ("outputs",Map(G(V("retained"),"/retained"),call("frame-artifact",V("item"),defer,V("scope"),V("construction")))),
        ("native",G(V("retained"),"/nativeWindow")),
        ("nativeName",Concat(C("planar-native-window-"),{"op":"digest","domain":"owned-planar-native-window-key/v1",
            "value":R(scope=V("scope"),first=G(V("native"),"/firstFrame"))})),
        ("nativeId",Call("identity",C(namespace),G(defer,"/seed"),R(scope=V("scope"),name=V("nativeName")))),
        ("nativeJournalName",Concat(C(namespace),C("@"),G(defer,"/revision"),C("/"),V("nativeId"))),
        ("nativeArtifact",R(id=V("nativeId"),construction=V("construction"),filename=Concat(V("nativeName"),C(".json")),
            taskArtifactName=V("nativeJournalName"),bytes=G(V("native"),"/bytes"),mime=G(V("native"),"/mime"),sha256=G(V("native"),"/sha256"))),
        ("retainedArtworkProvenance",T(
            Both(has_motion,Q("eq",V("correcting"),C(False))),
            L([
                ("firstRetained",G(V("native"),"/firstFrame")),
                ("stopRetained",Z("add",V("firstRetained"),G(V("native"),"/frameCount"))),
                ("kept",Filter(G(V("rendered"),"/frameProvenance"),Both(
                    Q("ge",G(V("item"),"/frame"),V("firstRetained")),
                    Q("lt",G(V("item"),"/frame"),V("stopRetained"))))),
            ],Require(Q("eq",Map(V("kept"),G(V("item"),"/frame")),Range(V("firstRetained"),V("stopRetained"))),
                V("kept"),"actual-completion-provenance-of-every-retained-artwork-frame-without-overlap-or-padding")),
            C(None))),
        ("windowRecord",Merge(R(id=V("nativeId"),taskArtifactName=V("nativeJournalName"),
            firstFrame=G(V("native"),"/firstFrame"),frameCount=G(V("native"),"/frameCount"),sha256=G(V("native"),"/sha256"),
            sampleDigest=G(V("native"),"/sampleDigest"),latentClock=G(V("native"),"/latentClock"),sampleClock=G(V("native"),"/sampleClock"),
            originalRecomposition=G(V("native"),"/originalRecomposition",C(None))),
            T(Q("eq",V("retainedArtworkProvenance"),C(None)),R(),R(artworkFrameProvenance=V("retainedArtworkProvenance"))),
            T(Q("eq",G(V("native"),"/committedLocalFeatureObservation",C(None)),C(None)),R(),
                R(committedLocalFeatureObservation=G(V("native"),"/committedLocalFeatureObservation"))),
            T(Q("eq",G(V("native"),"/committedOriginalReappearanceObservation",C(None)),C(None)),R(),
                R(committedOriginalReappearanceObservation=G(V("native"),"/committedOriginalReappearanceObservation"))),
            T(Q("eq",G(V("native"),"/committedMaterialContinuityObservation",C(None)),C(None)),R(),
                R(committedMaterialContinuityObservation=G(V("native"),"/committedMaterialContinuityObservation"))),
            *([T(has_motion,R(learnedRestMaterialRoster=G(V("demandedLayers"),"/roster"),
                learnedRestMaterialDemand=R(origin=G(V("demandedLayers"),"/demandOrigin"),checkedFrames=G(V("demandedLayers"),"/checkedFrames"),
                    required=G(V("demandedLayers"),"/observed"),introduced=G(V("demandedLayers"),"/new"))),R())] if demand_layers else []),
            T(Q("eq",G(V("native"),"/committedLearnedLayerOverlap",C(None)),C(None)),R(),
                R(committedLearnedLayerOverlap=G(V("native"),"/committedLearnedLayerOverlap"))),
            T(Q("eq",G(V("native"),"/committedSequenceObservation",C(None)),C(None)),R(),
                R(committedSequenceObservation=G(V("native"),"/committedSequenceObservation"))))),
        ("projection",T(progressive,Require(Both(Q("eq",Len(V("outputs")),C(0)),
            Q("eq",G(V("windowRecord"),"/firstFrame"),G(state,"/offset")),
            Q("gt",G(V("windowRecord"),"/frameCount"),C(0)),
            Q("eq",G(V("retained"),"/nextIndex"),Z("add",G(state,"/offset"),G(V("windowRecord"),"/frameCount"))),
            Q("eq",Len(G(V("native"),"/frameProjection")),G(V("windowRecord"),"/frameCount"))),
            R(window=V("windowRecord"),construction=V("construction"),locators=G(V("native"),"/frameProjection"),
                stop=G(V("retained"),"/nextIndex")),"accepted-native-window-checkpointed-before-any-conventional-frames"),C(None))),
    ],R(state=Merge(state,R(offset=T(progressive,G(state,"/offset"),G(V("retained"),"/nextIndex")),
        pendingProjection=V("projection"),nativeTail=G(V("retained"),"/nativeTail"),
        initialCompletion=T(Both(has_motion,V("first")),first_completion,G(state,"/initialCompletion")),
        **({"learnedRestBank":G(V("demandedLayers"),"/bank",C(None))} if demand_layers else {}),
        initialInspection=T(Both(has_motion,V("first")),G(V("rendered"),"/inspection"),G(state,"/initialInspection")),
        phaseAuthority=V("phaseAuthority"),phaseExit=V("phaseExit"),
        phaseEntry=T(Both(C(phased),V("first")),call("phase-band",V("covered"),C(overlap)),G(state,"/phaseEntry")),
        phaseFirstResidues=T(Both(C(phased),V("first")),G(V("phaseCandidate"),"/phase/frameResidues"),G(state,"/phaseFirstResidues")),
        anchor=G(V("retained"),"/anchor"),journal=Concat(G(state,"/journal"),Map(V("outputs"),journal_row(V("item")))),
        nativeWindows=Concat(G(state,"/nativeWindows"),List(V("windowRecord"))),
        overlaps=Concat(G(state,"/overlaps"),List(G(V("retained"),"/overlapObservation"))),
        corrections=T(V("correcting"),Concat(G(state,"/corrections"),List(G(V("retained"),"/correctionObservation"))),G(state,"/corrections")))),
        artifacts=Concat(V("outputs"),List(V("nativeArtifact"))))))
    handles=G(ctx,"/artifacts/artifacts")
    prior_artifacts=G(ctx,"/nativeState/artifacts",C([]))
    define("project-frame",["state","captured","scope","taskContext"],L([
        ("pending",pending_projection),
        ("window",G(V("pending"),"/window")),
        ("index",G(state,"/offset")),
        ("local",Z("sub",V("index"),G(V("window"),"/firstFrame"))),
        ("inputs",Filter(handles,Both(Q("eq",G(V("item"),"/name"),G(V("window"),"/taskArtifactName")),
            Q("eq",G(V("item"),"/sha256"),G(V("window"),"/sha256"))))),
        ("handle",At(Require(Both(Q("eq",Len(V("inputs")),C(1)),Q("ge",V("local"),C(0)),
            Q("lt",V("local"),G(V("window"),"/frameCount")),
            Q("eq",Len(G(V("pending"),"/locators")),G(V("window"),"/frameCount"))),V("inputs"),
            "one-actual-authenticated-native-window-for-the-next-projected-frame"),C(0))),
        ("projected",invoke("project_animation_window_frame",R(index=V("index"),window=V("window"),retained=V("handle"),
            locator=At(G(V("pending"),"/locators"),V("local"))))),
        ("checked",Require(Both(Q("eq",G(projected,"/index"),V("index")),Q("eq",G(projected,"/windowSha256"),G(V("window"),"/sha256")),
            Q("eq",G(projected,"/verifiedBlocks"),C(blocks_per_frame))),C(True),"complete-actual-native-window-binary64-frame-projection")),
        ("artifact",call("frame-artifact",projected,defer,V("scope"),G(V("pending"),"/construction"))),
        ("journal",Concat(G(state,"/journal"),List(journal_row(V("artifact"),R(windowSha256=G(V("window"),"/sha256"),
            verifiedBlocks=G(projected,"/verifiedBlocks")))))),
        ("next",Z("add",V("index"),C(1))),
    ],R(state=Merge(state,R(offset=V("next"),pendingProjection=T(Q("eq",V("next"),G(V("pending"),"/stop")),C(None),V("pending")),
        journal=V("journal"))),artifacts=List(V("artifact")))))
    # Resolve exact journal identities in the native encoder once, rather
    # than repeatedly copying and scanning the entire checkpoint inventory.
    bound=R(index=G(V("frame"),"/index"),duration=G(V("frame"),"/duration"),
        journal=R(name=G(V("frame"),"/name"),sha256=G(V("frame"),"/sha256")))
    corrected=Q("ne",G(state,"/predecessor"),C(None))
    composed=Both(corrected,Q("eq",has_motion,C(False)))
    result=native_result("E04",namespace,plan,payload=R(width=C(width),height=C(height),frameCount=G(state,"/total"),
        native2D=C(True),complete=C(True),loop=G(V("loop"),"/repeat"),**replay_action),
        construction=R(frameJournal=G(state,"/journal"),nativeWindows=G(state,"/nativeWindows"),overlaps=G(state,"/overlaps"),
            independentOriginalTemporalMotion=T(Q("eq",V("temporalRelease"),C(None)),C(None),
                Merge(V("temporalRelease"),R(conventionalReappearancePlayback=V("reappearancePlaybackReadback")))),
            **({"independentOriginalTemporalMaterial":Merge(V("temporalMaterialRelease"),
                R(conventionalPlayback=V("temporalPlaybackReadback")))} if temporal_material else {}),
            **({"phaseRasterReplay":replay_index} if phased else {}),
            **subframe_construction,
            extent=C([width,height]),delay=G(state,"/delay"),
            originalArtwork=G(state,"/artwork/source",C(None)),motionConstruction=motion,motionVerification=V("verified"),
            nativeRasterInspection=V("inspection"),acquisition=C(plan["acquisition"]),conventionalEncoding=G(V("encoded"),"/metadata"),
            standalonePhaseCandidate=T(C(phased),R(authority=G(state,"/phaseAuthority"),
                sampledCyclicCut=G(state,"/phaseSeam"),repeatingOutput=C(False),
                continuousDecodedVisibleState=C("not-independently-bound")),C(None)),
            animationSourceState=R(schema=C("asterion.native-planar-animation-source/1"),operation=C(plan["operation"]),motionBound=has_motion,
                themeBinding=G(state,"/themeBinding",C(None)),
                frameCount=G(state,"/total"),delay=G(state,"/delay"),extent=shape,sourceSha256=G(state,"/artwork/sourceSha256",C(None)),
                originalResourcePin=G(state,"/artwork/resourcePin",C(None)),
                learnedLayerCompletionSource=G(state,"/learnedLayerCompletion",C(None)),
                basisEditable=G(state,"/basisEditable"),editable=T(corrected,G(state,"/predecessor/editable"),G(state,"/currentEditable")),
                replayableFromLatent=Both(Q("eq",composed,C(False)),Q("eq",exact_planes,C(False))),
                originalRecomposition=G(state,"/originalRecomposition",C(None)),
                ownerPlanarActions=G(state,"/ownerPlanarActions",C([])),
                nativeWindows=G(state,"/nativeWindows"),kinematicControls=G(motion,"/kinematicControls",C([])),
                motionOverlapMode=G(defer,"/motionOverlapMode",C("source")),
                motionOverlapFirstWeight=G(defer,"/motionOverlapFirstWeight",C(.5)),
                correction=T(Q("eq",G(state,"/predecessor"),C(None)),C(None),R(source=G(state,"/predecessor/source"),
                    firstFrame=G(state,"/edit/firstFrame"),lastFrameExclusive=G(state,"/edit/lastFrameExclusive"),
                    regionDigest={"op":"digest","domain":"owned-planar-correction-region/v1","value":G(state,"/edit/region")},
                    observations=G(state,"/corrections"),nativeLatentsReused=Both(Q("eq",composed,C(False)),Q("eq",exact_planes,C(False))),
                    priorLatentsReopened=G(state,"/predecessor/replayableFromLatent",C(True)),
                    priorAppearanceAuthority=T(exact_planes,C("signed-original-plane-and-prior-motion-recomposition"),
                        T(Q("eq",G(state,"/predecessor/replayableFromLatent",C(True)),C(False)),
                            C("signed-native-sample-blocks-with-exact-overlap"),C("prior-latent-rerender"))),
                    mode=T(composed,C("standalone-appearance-splice"),C("native-Motion-retarget"))))),
            bounds=C(policy),temporalAcceptance=C("pending"),playback=V("loop"),checkpointedFrameProjection=progressive),
        encoded=V("encoded"),format_=G(V("encoded"),"/format"),medium="media:animation")
    # Reconcile the actual native receipts over the whole recoverable result.
    # A frame digest or a successful export alone is not held-out evidence.
    flow_id=G(state,"/temporalFlowWitness",C(None))
    flow_readback=G(state,"/temporalFlowReadback",C(None))
    retained_flow_source=G(flow_readback,"/sourcePin",C(None))
    flow_receipts=G(V("item"),"/committedLocalFeatureObservation/heldOutTemporalFlow",C(None))
    paint_receipts=G(V("item"),"/committedOriginalReappearanceObservation",C(None))
    define("finish",["state","captured","taskContext"],L([
        ("temporalRelease",T(Q("eq",flow_id,C(None)),C(None),L([
            ("flowPins",Filter(flow_preflight,Q("eq",G(V("item"),"/id"),flow_id))),
            ("flowPin",At(Require(Q("eq",Len(V("flowPins")),C(1)),V("flowPins"),
                "same-immutable-original-motion-selection-at-release"),C(0))),
            ("hasRawCapture",Q("ne",G(V("flowPin"),"/original/resource",C(None)),C(None))),
            ("rawCaptureRelease",T(V("hasRawCapture"),L([
                # Recheck live read permission and exact original at release;
                # resumption needs no second pass over the same video bytes.
                ("flowLive",{"op":"native.query","request":scoped_request(retained_flow_source,operation=C("resourceInfo"),
                    id=G(retained_flow_source,"/object"))}),
            ],Require(Both(Q("eq",G(V("flowLive"),"/namespace"),G(V("flowPin"),"/original/namespace")),
                Q("eq",G(V("flowLive"),"/revision"),G(V("flowPin"),"/original/revision")),
                Q("eq",G(retained_flow_source,"/object"),G(V("flowPin"),"/original/resource")),
                Q("eq",G(V("flowLive"),"/info/sha256"),G(V("flowPin"),"/original/mediaSha256")),
                Q("eq",G(flow_readback,"/independentEvidenceRoot"),G(V("flowPin"),"/original/evidenceRoot")),
                Q("eq",G(flow_readback,"/observation/sourceSha256"),G(V("flowPin"),"/original/mediaSha256")),
                Q("eq",G(flow_readback,"/observation/witnessId"),flow_id),
                Q("eq",G(flow_readback,"/observation/actualSourceEndpointObservation/observedTransitions"),G(V("flowPin"),"/transitionCount"))),
                flow_readback,"reopen-live-authority-for-the-previously-pixel-verified-original-motion-source")),C(None))),
            ("allWindows",G(state,"/nativeWindows")),
            ("sameWitness",Filter(V("allWindows"),Both(
                Q("eq",G(flow_receipts,"/id",C(None)),flow_id),
                Q("eq",G(flow_receipts,"/original",C(None)),G(V("flowPin"),"/original")),
                Q("eq",G(flow_receipts,"/conditioningSha256",C(None)),G(V("flowPin"),"/conditioningSha256")),
                Q("eq",G(flow_receipts,"/expectedTransitions",C(None)),G(flow_receipts,"/observedTransitions",C(None)))))),
            ("reappearingPaintRelease",T(Q("eq",Len(G(V("flowPin"),"/reappearanceAddresses")),C(0)),C(None),L([
                ("paintWindows",Filter(V("allWindows"),Both(Q("eq",G(paint_receipts,"/witnessId",C(None)),flow_id),
                    Q("eq",G(paint_receipts,"/sourceSha256",C(None)),G(V("flowPin"),"/original/mediaSha256")),
                    Q("eq",G(paint_receipts,"/grantsUnseenAppearanceAuthority",C(None)),C(False))))),
                ("paintChecks",Fold(V("paintWindows"),C([]),Concat(V("acc"),G(paint_receipts,"/verified")))),
            ],Require(Both(Q("eq",Len(V("paintWindows")),Len(V("allWindows"))),
                Q("eq",Map(V("paintChecks"),R(frame=G(V("item"),"/frame"),pixelIndex=G(V("item"),"/pixelIndex"))),
                    G(V("flowPin"),"/reappearanceAddresses"))),
                R(independentOriginalSha256=G(V("flowPin"),"/original/mediaSha256"),
                    actualVerifiedReappearances=V("paintChecks"),unseenMaterialRecovered=C(False),canonicalAuthorityCreated=C(False)),
                "entire-independently-read-original-visible-paint-roster-must-match-real-retained-pixels")))),
            ("transitionCounts",Map(V("sameWitness"),G(flow_receipts,"/observedTransitions"))),
            ("transitionComparison",{"op":"numeric.compare-sums","left":V("transitionCounts"),
                "right":List(G(V("flowPin"),"/transitionCount"))}),
        ],Require(Both(Q("gt",Len(V("allWindows")),C(0)),Q("eq",Len(V("sameWitness")),Len(V("allWindows"))),
                Q("eq",V("transitionComparison"),C(0))),
            R(id=flow_id,original=G(V("flowPin"),"/original"),conditioningSha256=G(V("flowPin"),"/conditioningSha256"),
                observedTransitions=G(V("flowPin"),"/transitionCount"),observedWindows=Len(V("sameWitness")),
                originalCaptureReadback=V("rawCaptureRelease"),reappearingPaint=V("reappearingPaintRelease"),
                sourceEvidenceKind=T(V("hasRawCapture"),C("raw-pixels-reobserved"),C("legacy-signed-calibration-only")),
                scope=C("exact signed sparse original local displacement across all retained windows; not empirical qualification")),
            "all-enrolled-original-transitions-covered-by-the-actual-signed-native-windows")))),
        *([("temporalMaterialRelease",L([
            ("visibleChecks",G(V("temporalRelease"),"/reappearingPaint/actualVerifiedReappearances")),
            ("earlier",At(Filter(V("visibleChecks"),Q("eq",G(V("item"),"/id"),C(visible_change["earlier"]))),C(0))),
            ("later",At(Filter(V("visibleChecks"),Q("eq",G(V("item"),"/id"),C(visible_change["later"]))),C(0))),
            ("distinctOriginal",Filter(C([0,1,2]),Either(
                Q("ge",A("sub",At(G(V("later"),"/independentVisibleRgba"),V("item")),
                               At(G(V("earlier"),"/independentVisibleRgba"),V("item"))),C(visible_change["minimumColorChange"])),
                Q("ge",A("sub",At(G(V("earlier"),"/independentVisibleRgba"),V("item")),
                               At(G(V("later"),"/independentVisibleRgba"),V("item"))),C(visible_change["minimumColorChange"]))))),
        ],Require(Both(Q("gt",Len(V("distinctOriginal")),C(0)),
            *[Both(G(V(which),"/temporalRestMaterial"),Q("eq",G(V(which),"/region"),C(visible_change["materialRegion"])),
              Q("eq",G(V(which),"/actualRestPixel"),C(visible_change["restPixel"]))) for which in ("earlier","later")]),
            R(schema=C("asterion.native-playback-temporal-paint/1"),witnessId=flow_id,
                materialRegion=C(visible_change["materialRegion"]),restPixel=C(visible_change["restPixel"]),
                minimumOriginalColorChange=C(visible_change["minimumColorChange"]),
                earlier=V("earlier"),later=V("later"),independentSourceSha256=G(V("temporalRelease"),"/original/mediaSha256"),
                acquiresUnseenAppearance=C(False),changesLockedOriginal=C(False)),
            "two-independently-visible-intervals-must-demonstrate-actual-pigment-change-in-the-same-original-chart")))] if temporal_material else []),
        ("projectionCoverage",T(progressive,Require(Both(Q("eq",pending_projection,C(None)),
            Q("eq",Len(Filter(G(state,"/journal"),Q("eq",G(V("item"),"/projection/verifiedBlocks",C(None)),C(blocks_per_frame)))),
                G(state,"/total"))),C(True),"exact-verified-projection-for-every-output-frame"),C(True))),
        ("correctionCoverage",T(Q("eq",G(state,"/predecessor"),C(None)),C(True),
            Require(Q("eq",Len(G(state,"/corrections")),Len(G(state,"/nativeWindows"))),C(True),
                "every-published-native-window-is-checked-against-its-signed-parent"))),
        ("nonemptyAppearance",T(composed,Require(Q("gt",G({"op":"numeric.sum","values":Map(G(state,"/corrections"),
            G(V("item"),"/changedSignedUnitSamples"))},"/value"),C(0)),C(True),"actual-standalone-scoped-appearance-changed"),C(True))),
        ("inspection",T(has_motion,R(start=G(state,"/initialInspection"),
            end=Call("artwork.render-terminal",G(motion,"/artwork"),G(motion,"/sampled"),G(motion,"/solved"),
                Merge(G(state,"/artwork"),R(locality=Merge(G(state,"/artwork/locality"),R(editable=G(state,"/basisEditable"))),
                    preferLocalChartMaterial=G(state,"/learnedLayerCompletion/preferLocalChartMaterial",C(False)))),
                call("temporal-layer-terminal",state) if temporal_material else
                    Merge(G(state,"/initialCompletion"),R(layerBank=G(state,"/learnedRestBank"),ownedLayerDemand=C(True))) if demand_layers else G(state,"/initialCompletion")),
            endpointIsPlaybackFrame=C(False)),C(None))),
        ("terminalOriginalAuthority",Require(T(exact_planes,Both(G(V("inspection"),"/end/completeOriginalLayerDomain"),
            Q("eq",G(V("inspection"),"/end/inferredPixels"),C(0))),C(True)),C(True),
            "complete-original-planar-terminal-rerender-without-generated-occlusion")),
        ("verified",T(has_motion,Call("motion.verify.artwork",motion,
            R(inspection=V("inspection"),frameJournal=G(state,"/journal")),
            R(namespace=C(namespace),revision=G(defer,"/revision"),operation=C(plan["operation"]))),C(None))),
        ("motionChecks",Require(T(has_motion,Both(G(V("verified"),"/complete"),G(V("verified"),"/coherent")),C(True)),
            C(True),"every-selected-Motion-verifies-the-actual-assembled-planar-trajectory")),
        ("closing",T(has_motion,L([
            ("states",G(motion,"/solved/frames")),
            ("initial",At(V("states"),C(0))),
            ("terminal",At(V("states"),Z("sub",Len(V("states")),C(1))))],
            Both(Call("artwork.placed-physical-seam",motion),
                 G(motion,"/sampled/authoredPlayback/proposedClosedEnd",C(True)),
                 Q("eq",G(V("initial"),"/points"),G(V("terminal"),"/points")),
                 Q("eq",G(V("initial"),"/velocity"),G(V("terminal"),"/velocity")),
                 Q("eq",G(V("inspection"),"/start/inferredPixels"),C(0)),
                 Q("eq",G(V("inspection"),"/end/inferredPixels"),C(0)),
                 Q("eq",G(V("inspection"),"/start/protectedConflicts"),C(0)),
                 Q("eq",G(V("inspection"),"/end/protectedConflicts"),C(0)),
                 T(Q("ne",G(V("inspection"),"/start/rasterDigest",C(None)),C(None)),
                     Both(Q("eq",G(V("inspection"),"/start/digestCodec"),G(V("inspection"),"/end/digestCodec")),
                         Q("eq",G(V("inspection"),"/start/rasterDigest"),G(V("inspection"),"/end/rasterDigest"))),
                     Q("eq",Map(G(V("inspection"),"/start/pixels"),G(V("item"),"/values")),
                         Map(G(V("inspection"),"/end/pixels"),G(V("item"),"/values")))))),C(False))),
        ("phaseRelease",T(C(phased),Require(Both(Q("ne",G(state,"/phaseSeam"),C(None)),
            G(state,"/phaseSeam/preTerminalComparison/passed"),G(state,"/phaseSeam/postTerminalComparison/passed")),
            C(True),"standalone-phase-candidate-must-pass-its-actual-two-sided-sampled-cut-before-assembly"),C(True))),
        ("loop",Call("animation.loop",T(C(phased or temporal_material),C("once"),T(single_pass,C("once"),G(defer,"/playback",C("auto")))),V("closing"))),
        ("originalReappearances",G(V("temporalRelease"),"/reappearingPaint",C(None))),
        ("temporalPaintManifest",T(Q("eq",V("originalReappearances"),C(None)),
            V("temporalMaterialRelease") if temporal_material else C(None),
            R(schema=C("asterion.native-playback-paint-envelope/1"),
                temporalPaint=V("temporalMaterialRelease") if temporal_material else C(None),
                originalReappearances=R(schema=C("asterion.native-playback-original-reappearances/1"),
                    witnessId=flow_id,independentSourceSha256=G(V("originalReappearances"),"/independentOriginalSha256"),
                    probes=G(V("originalReappearances"),"/actualVerifiedReappearances"))))),
        ("frameManifest",R(media=R(schema=C("asterion.native-animation-frames/1"),width=C(width),height=C(height),
            frames=Map(G(state,"/journal"),bound,"frame"),plays=T(G(V("loop"),"/repeat"),C(0),C(1)),
            temporalPaintComparison=V("temporalPaintManifest")))),
        ("encoded",T(mov,invoke("export_animation_windows_mov",V("frameManifest")),
            T(ugoira,invoke("export_animation_windows_ugoira",V("frameManifest")),invoke("export_animation_windows",V("frameManifest"))))),
        ("reappearancePlaybackReadback",T(Q("eq",V("originalReappearances"),C(None)),C(None),L([
            ("reopened",G(V("encoded"),"/metadata/byteObservation/temporalPaint/originalReappearances")),
            ("accepted",G(V("originalReappearances"),"/actualVerifiedReappearances")),
            ("reopenedProbes",G(V("reopened"),"/actualPaintProbes")),
        ],Require(Both(Q("eq",G(V("reopened"),"/schema"),C("asterion.native-conventional-original-reappearance-observation/1")),
            Q("eq",G(V("reopened"),"/witnessId"),flow_id),
            Q("eq",G(V("reopened"),"/independentSourceSha256"),G(V("originalReappearances"),"/independentOriginalSha256")),
            Q("eq",Map(V("reopenedProbes"),R(id=G(V("item"),"/id"),frame=G(V("item"),"/frame"),pixelIndex=G(V("item"),"/pixelIndex"),
                region=G(V("item"),"/region"),originalOccluder=G(V("item"),"/originalOccluder"),rgba=G(V("item"),"/reopenedRgba"))),
                Map(V("accepted"),R(id=G(V("item"),"/id"),frame=G(V("item"),"/frame"),pixelIndex=G(V("item"),"/pixelIndex"),
                region=G(V("item"),"/region"),originalOccluder=G(V("item"),"/originalOccluder"),rgba=G(V("item"),"/actualRgba"))))),
            V("reopened"),"conventional-playback-must-rebind-each-independently-observed-original-reappearance")))),
        *([("temporalPlaybackReadback",L([
            ("receipt",G(V("encoded"),"/metadata/byteObservation/temporalPaint")),
            ("proof",V("temporalMaterialRelease")),
        ],Require(Both(
            Q("eq",G(V("receipt"),"/schema"),C("asterion.native-conventional-playback-paint-observation/1")),
            Q("eq",G(V("receipt"),"/witnessId"),G(V("proof"),"/witnessId")),
            Q("eq",G(V("receipt"),"/independentSourceSha256"),G(V("proof"),"/independentSourceSha256")),
            Q("eq",G(V("receipt"),"/materialRegion"),G(V("proof"),"/materialRegion")),
            Q("eq",G(V("receipt"),"/restPixel"),G(V("proof"),"/restPixel")),
            Q("gt",G(V("receipt"),"/reopenedColorChange"),C(0)),
            Q("eq",Len(G(V("receipt"),"/actualPaintProbes")),C(2)),
            *[Both(*[Q("eq",G(At(G(V("receipt"),"/actualPaintProbes"),C(i)),"/"+field),
                            G(G(V("proof"),"/"+phase),"/"+("actualRgba" if field=="reopenedRgba" else field)))
                      for field in ("id","frame","pixelIndex","reopenedRgba")]) for i,phase in enumerate(("earlier","later"))]),
            V("receipt"),"actual-conventional-playback-paint-must-bind-both-independently-measured-phases")))] if temporal_material else []),
        ("final",_request(result,defer)),
    ],Merge(V("final"),R(artifacts=Concat(G(V("final"),"/artifacts"),prior_artifacts)))))
    next_state=G(V("step"),"/state")
    saved=G(prior,"/planar")
    saved_projection=G(saved,"/pendingProjection",C(None))
    saved_windows=G(saved,"/nativeWindows")
    stage=L([("scope",scope),("captured",request),
        ("state",T(first,call("initialize",defer),Require(Both(Q("eq",G(prior,"/schema"),C("asterion.planar-animation-continuation/1")),
            Q("eq",G(prior,"/scope"),V("scope")),Q("eq",G(prior,"/planar/schema"),state_schema),
            Q("eq",G(prior,"/planar/offset"),Len(G(prior,"/planar/journal"))),
            Q("eq",G(saved,"/checkpointFrameProjection",C(False)),G(defer,"/checkpointFrameProjection",C(False))),
            T(Q("eq",saved_projection,C(None)),C(True),
                Both(G(saved,"/checkpointFrameProjection"),Q("eq",G(saved,"/pendingMotion"),C(None)),
                    Q("gt",Len(saved_windows),C(0)),
                    Q("eq",G(saved_projection,"/window"),At(saved_windows,Z("sub",Len(saved_windows),C(1)))),
                    Q("eq",G(saved_projection,"/stop"),Z("add",G(saved_projection,"/window/firstFrame"),G(saved_projection,"/window/frameCount"))),
                    Q("le",G(saved_projection,"/stop"),G(saved,"/total")),
                    Q("ge",G(saved,"/offset"),G(saved_projection,"/window/firstFrame")),
                    Q("lt",G(saved,"/offset"),G(saved_projection,"/stop")))),
            T(Q("eq",G(prior,"/planar/pendingMotion"),C(None)),Q("eq",Len(G(prior,"/planar/solveFrames")),C(0)),
                Both(Q("eq",G(prior,"/planar/offset"),C(0)),
                    Q("le",Len(G(prior,"/planar/solveFrames")),Len(G(prior,"/planar/pendingMotion/sampled/times")))))),
            G(prior,"/planar"),"actual-authenticated-planar-animation-lineage"))),
        ("captured",Call("construction.themed-input",defer,G(state,"/themeBinding",C(None)))),
        ("pendingProjection",Q("ne",pending_projection,C(None))),
        ("done",Both(Q("eq",G(state,"/offset"),G(state,"/total")),Q("eq",V("pendingProjection"),C(False)))),
        ("phaseCutPending",Both(C(phased),V("done"),Q("eq",G(state,"/phaseSeam"),C(None)))),
        ("publishReady",Both(V("done"),Q("eq",V("phaseCutPending"),C(False)))),
        ("preflight",Q("ne",G(state,"/pendingMotion"),C(None))),
        ("physical",G(state,"/pendingMotion/physical",C(False))),
        ("step",T(first,R(state=state,artifacts=C([])),T(V("phaseCutPending"),
            R(state=call("observe-phase-cut",state,defer),artifacts=C([])),T(V("publishReady"),R(state=state,artifacts=C([])),
            T(V("preflight"),R(state=T(V("physical"),call("prepare-next-physical-stage",state,defer),
                call("prepare-next-motion-frame",state,defer)),artifacts=C([])),
                T(V("pendingProjection"),call("project-frame",state,defer,V("scope"),ctx),
                    call("step",state,defer,V("scope")))))))),
        ("failure",G(next_state,"/mechanicalFailure")),
        ("result",T(V("publishReady"),call("finish",state,defer,ctx),R(
            state=T(Q("eq",V("failure"),C(None)),C("planar-animation-in-progress"),
                T(C(phased),C("planar-phase-candidate-unresolved"),C("planar-motion-unresolved"))),
            mechanicalFailure=V("failure"),completedFrames=G(next_state,"/offset"),totalFrames=G(state,"/total"),
            sampledPhaseCut=G(next_state,"/phaseSeam"),
            completedMotionFrames=T(Q("eq",G(next_state,"/pendingMotion"),C(None)),Len(G(next_state,"/motion/solved/frames",C([]))),
                Len(G(next_state,"/shooting/replay/frames",G(next_state,"/solveFrames")))),
            completedShootingIterations=Len(G(next_state,"/shooting/trace",G(next_state,"/motion/solved/nativeMechanicalCycle/trace",C([])))),
            completedInverseTrials=Len(G(next_state,"/inverse/history",G(next_state,"/motion/solved/physicalCorrection/inverseSearch/completedTrials",C([])))),
            stagedWindowProjection=G(next_state,"/pendingProjection/window",C(None)),
            artifacts=Concat(prior_artifacts,G(V("step"),"/artifacts")),outputs=C([]),objects=C([]))))],
        R(protocol=C("asterion.continuation/1"),status=T(Q("ne",V("failure"),C(None)),C("failed"),T(V("publishReady"),C("completed"),C("yielded"))),
            phase=T(V("publishReady"),T(mov,C("assembled-planar-MOV"),T(ugoira,C("assembled-planar-Ugoira"),C("assembled-planar-APNG"))),T(first,C("retained-source-artwork-and-clock"),
                T(V("phaseCutPending"),C("observed-distinct-sampled-cyclic-cut"),
                T(V("preflight"),T(Q("eq",G(next_state,"/pendingMotion"),C(None)),C("retained-planar-Motion-trajectory"),
                    T(V("physical"),T(Q("eq",G(next_state,"/physicalPlan"),C(None)),C("retained-native-planar-inverse-decision"),
                        T(Q("eq",G(next_state,"/shooting/replay",C(None)),C(None)),C("retained-native-planar-shooting-iterate"),
                            C("retained-native-planar-verified-interval"))),C("retained-native-planar-motion-frame"))),
                    T(V("pendingProjection"),C("retained-one-projective-frame-from-native-window"),
                        T(progressive,C("checkpointed-native-window-before-frame-projection"),C("retained-native-temporal-window"))))))),
            nativeState=V("result"),continuation=T(Both(Q("eq",V("failure"),C(None)),Q("eq",V("publishReady"),C(False))),
                R(schema=C("asterion.planar-animation-continuation/1"),scope=V("scope"),planar=next_state),C(None)),
            retainedArtifacts=Map(handles,G(V("item"),"/artifact"))))
    authentic=Both(Q("eq",I("/protocol"),C("asterion.continuation/1")),Q("eq",G(ctx,"/protocol"),C("asterion.task-context/1")),
        Q("eq",G(ctx,"/authenticated"),C(True)),Q("eq",G(ctx,"/entry/mechanism"),C(plan["mechanism_identity"])),
        Q("eq",G(ctx,"/entry/namespace"),C(namespace)),Q("eq",G(ctx,"/entry/revision"),G(captured,"/revision")),
        Q("eq",G(ctx,"/request"),captured),Q("eq",G(ctx,"/context"),I("/context")),
        *[Q("eq",G(ctx,"/task/"+key),I("/task/"+key)) for key in ("id","stage","idempotenceKey")])
    return Program(L([("taskContext",{"op":"native.query","request":C({"operation":"taskContext"})})],
        Require(authentic,stage,"live-host-authenticated-planar-animation-task")),functions)
